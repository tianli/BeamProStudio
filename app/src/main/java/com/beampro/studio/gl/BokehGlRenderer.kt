package com.beampro.studio.gl

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import com.beampro.studio.ui.RenderParams
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class BokehGlRenderer : GLSurfaceView.Renderer {

    private var program = 0
    private val texIds = IntArray(3) // 0=orig, 1=polished, 2=dispRG8
    private var viewW = 1
    private var viewH = 1
    private var imgW = 0
    private var imgH = 0
    private var hasTextures = false

    private val lock = Any()
    private var pendingW = 0
    private var pendingH = 0
    private var pendingOrig: ByteBuffer? = null
    private var pendingPolished: ByteBuffer? = null
    private var pendingDisp: ByteBuffer? = null
    private var texturesDirty = false

    @Volatile
    private var params: RenderParams = RenderParams()

    @Volatile
    private var bgRgb: FloatArray = floatArrayOf(0.035f, 0.035f, 0.043f)

    fun updateBackgroundColor(r: Float, g: Float, b: Float) {
        bgRgb = floatArrayOf(r, g, b)
    }

    // Quad vertices: (x, y, u, v) with OpenGL Y-flip so top-left of image is UV (0,0)
    private val quadBuf: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(floatArrayOf(
                -1f, -1f, 0f, 1f,
                 1f, -1f, 1f, 1f,
                -1f,  1f, 0f, 0f,
                 1f,  1f, 1f, 0f,
            ))
            position(0)
        }

    // Base aspect-fit scale of the image inside the GLSurfaceView at zoom = 1.0
    @Volatile
    var baseScaleX: Float = 1f
        private set

    @Volatile
    var baseScaleY: Float = 1f
        private set

    @Volatile
    var zoom: Float = 1f
        private set

    @Volatile
    var panX: Float = 0f
        private set

    @Volatile
    var panY: Float = 0f
        private set

    fun clampZoomPan(newZoom: Float, newPanX: Float, newPanY: Float): Triple<Float, Float, Float> {
        val z = newZoom.coerceIn(1f, 6f)
        val sx = maxOf(0.001f, baseScaleX * z)
        val sy = maxOf(0.001f, baseScaleY * z)
        val maxPanX = maxOf(0f, 0.5f - 0.5f / sx)
        val maxPanY = maxOf(0f, 0.5f - 0.5f / sy)
        return Triple(z, newPanX.coerceIn(-maxPanX, maxPanX), newPanY.coerceIn(-maxPanY, maxPanY))
    }

    fun updateZoomPan(newZoom: Float, newPanX: Float, newPanY: Float): Triple<Float, Float, Float> {
        val (z, px, py) = clampZoomPan(newZoom, newPanX, newPanY)
        zoom = z
        panX = px
        panY = py
        return Triple(z, px, py)
    }

    /** Maps a normalized view coordinate (vx, vy in [0..1]) to normalized image UV (u, v), or null if outside image. */
    fun viewToImageUv(vx: Float, vy: Float): Pair<Float, Float>? {
        val sx = maxOf(0.001f, baseScaleX * zoom)
        val sy = maxOf(0.001f, baseScaleY * zoom)
        val u = 0.5f + panX + (vx - 0.5f) / sx
        val v = 0.5f + panY + (vy - 0.5f) / sy
        if (u !in 0f..1f || v !in 0f..1f) return null
        return u to v
    }

    /** Maps normalized image UV (u, v) to normalized view coordinates (vx, vy) for drawing reticles while zoomed. */
    fun imageUvToView(u: Float, v: Float): Pair<Float, Float>? {
        val sx = maxOf(0.001f, baseScaleX * zoom)
        val sy = maxOf(0.001f, baseScaleY * zoom)
        val vx = 0.5f + (u - 0.5f - panX) * sx
        val vy = 0.5f + (v - 0.5f - panY) * sy
        if (vx !in 0f..1f || vy !in 0f..1f) return null
        return vx to vy
    }

    fun updateTextures(width: Int, height: Int, origRgba: ByteBuffer, polishedRgba: ByteBuffer, dispRg8: ByteBuffer) {
        synchronized(lock) {
            pendingW = width
            pendingH = height
            pendingOrig = origRgba
            pendingPolished = polishedRgba
            pendingDisp = dispRg8
            texturesDirty = true
        }
    }

    fun updateParams(newParams: RenderParams) {
        params = newParams
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        val bg = bgRgb
        GLES30.glClearColor(bg[0], bg[1], bg[2], 1f)
        program = BokehShaders.compileProgram()
        GLES30.glGenTextures(3, texIds, 0)
        for (id in texIds) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        }
        synchronized(lock) {
            if (pendingOrig != null) texturesDirty = true
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = maxOf(1, width)
        viewH = maxOf(1, height)
        GLES30.glViewport(0, 0, viewW, viewH)
    }

    override fun onDrawFrame(gl: GL10?) {
        val bg = bgRgb
        GLES30.glClearColor(bg[0], bg[1], bg[2], 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        synchronized(lock) {
            if (texturesDirty && pendingOrig != null && pendingPolished != null && pendingDisp != null) {
                imgW = pendingW
                imgH = pendingH
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)

                pendingOrig!!.rewind()
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[0])
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, imgW, imgH, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pendingOrig)

                pendingPolished!!.rewind()
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[1])
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, imgW, imgH, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pendingPolished)

                pendingDisp!!.rewind()
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[2])
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RG8, imgW, imgH, 0, GLES30.GL_RG, GLES30.GL_UNSIGNED_BYTE, pendingDisp)

                hasTextures = true
                texturesDirty = false
            }
        }

        if (!hasTextures || imgW <= 0 || imgH <= 0) return

        // Base aspect-fit scale at zoom = 1.0; as zoom increases, the photo expands smoothly to fill the ENTIRE GLSurfaceView!
        val viewAspect = viewW.toFloat() / viewH.toFloat()
        val imgAspect = imgW.toFloat() / imgH.toFloat()
        val bSx: Float
        val bSy: Float
        if (imgAspect > viewAspect) {
            bSx = 1f
            bSy = viewAspect / imgAspect
        } else {
            bSx = imgAspect / viewAspect
            bSy = 1f
        }
        baseScaleX = bSx
        baseScaleY = bSy

        // Re-clamp pan cleanly (e.g. after portrait <-> landscape rotation!)
        val (cz, cpx, cpy) = updateZoomPan(zoom, panX, panY)
        val scaleX = maxOf(0.001f, bSx * cz)
        val scaleY = maxOf(0.001f, bSy * cz)
        val uvScaleX = 1f / scaleX
        val uvScaleY = 1f / scaleY
        val uvOffX = 0.5f + cpx - 0.5f * uvScaleX
        val uvOffY = 0.5f + cpy - 0.5f * uvScaleY

        val p = params
        GLES30.glUseProgram(program)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[0])
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uTexOrig"), 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[1])
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uTexPolished"), 1)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[2])
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uTexDisp"), 2)

        // Draw full-viewport quad [-1, 1] so zooming uses 100% of available screen area!
        GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "uScale"), 1f, 1f)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "uUvOffset"), uvOffX, uvOffY)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "uUvScale"), uvScaleX, uvScaleY)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "uTexSize"), imgW.toFloat(), imgH.toFloat())
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uViewMode"), p.viewMode)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uPhysicalMode"), if (p.physicalMode) 1 else 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uFocalMm"), p.focalMm)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uFStop"), p.fStop)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uManualBlurPx"), p.manualBlurPx)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uBokehStyle"), p.bokehStyle)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uFocusLo"), p.focusLo)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uFocusHi"), p.focusHi)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uDispMin"), p.dispMin)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uDispRange"), p.dispRange)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uDispP02"), p.dispP02)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uDispP98"), p.dispP98)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uHighlightPop"), p.highlightPop)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uSubjectPop"), p.subjectPop)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uSplitPos"), p.splitPos)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(program, "uBgColor"), bg[0], bg[1], bg[2])

        quadBuf.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, quadBuf)
        quadBuf.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, quadBuf)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }
}
