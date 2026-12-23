package com.beampro.studio.engine

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import com.beampro.studio.gl.OffscreenBokehExporter
import com.beampro.studio.ui.ExportKind
import com.beampro.studio.ui.FocusPoint
import com.beampro.studio.ui.RenderParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class LoadedPreview(
    val previewW: Int,
    val previewH: Int,
    val fullW: Int,
    val fullH: Int,
    val origRgba: ByteBuffer,
    val polishedRgba: ByteBuffer,
    val dispRg8: ByteBuffer,
    val dispMin: Float,
    val dispRange: Float,
    val dispP02: Float,
    val dispP98: Float,
    val da2Used: Boolean,
    val loadTimeSec: Float,
)

class StereoPipelineRepository(private val context: Context) {

    private val native = NativeStereoEngine()
    private val da2 = DepthAnythingRunner(context)
    private var sessionPtr: Long = native.nativeCreateSession()
    private var lastJpegBytes: ByteArray? = null
    private var lastSourceUri: Uri? = null
    private var previewW: Int = 0
    private var previewH: Int = 0
    private var fullW: Int = 0
    private var fullH: Int = 0

    // Reusable direct buffers for OpenGL upload
    private var origBuf: ByteBuffer? = null
    private var polishedBuf: ByteBuffer? = null
    private var dispBuf: ByteBuffer? = null

    fun queryDisplayName(uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: "beampro_photo.jpg"
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "beampro_photo.jpg"
    }

    suspend fun loadPhoto(
        uri: Uri,
        useAiDepth: Boolean,
        profileId: Int,
        hdrStrength: Float,
        microContrast: Float,
        vibrance: Float,
        previewWidth: Int = 1920,
    ): LoadedPreview = withContext(Dispatchers.Default) {
        val t0 = System.nanoTime()
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Unable to read selected image")
        lastJpegBytes = bytes
        lastSourceUri = uri

        val dims = native.nativeLoadAndProcessPreview(sessionPtr, bytes, previewWidth.coerceIn(960, 2560))
        if (dims.size < 4 || dims[0] <= 0 || dims[1] <= 0) {
            throw IllegalStateException("Failed to decode SBS stereo photo (expected side-by-side JPEG)")
        }
        previewW = dims[0]
        previewH = dims[1]
        fullW = dims[2]
        fullH = dims[3]

        var da2Ok = false
        if (useAiDepth) {
            val rgbForAi = native.nativeGetLeftRgb(sessionPtr, DepthAnythingRunner.INPUT_WIDTH, DepthAnythingRunner.INPUT_HEIGHT)
            val aiNorm = da2.inferNormalizedInverseDepth(rgbForAi)
            if (aiNorm != null) {
                native.nativeFuseAiDepth(sessionPtr, aiNorm, DepthAnythingRunner.INPUT_WIDTH, DepthAnythingRunner.INPUT_HEIGHT)
                da2Ok = true
            }
        }

        native.nativeApplyToneAndProfile(sessionPtr, profileId, hdrStrength, microContrast, vibrance)
        val meta = copyBuffers(da2Ok)
        val dtSec = (System.nanoTime() - t0) / 1e9f

        LoadedPreview(
            previewW = previewW,
            previewH = previewH,
            fullW = fullW,
            fullH = fullH,
            origRgba = origBuf!!,
            polishedRgba = polishedBuf!!,
            dispRg8 = dispBuf!!,
            dispMin = meta[0],
            dispRange = meta[1],
            dispP02 = meta[2],
            dispP98 = meta[3],
            da2Used = da2Ok,
            loadTimeSec = dtSec,
        )
    }

    suspend fun updateToneAndBuffers(
        useAiDepth: Boolean,
        profileId: Int,
        hdrStrength: Float,
        microContrast: Float,
        vibrance: Float,
    ): FloatArray = withContext(Dispatchers.Default) {
        native.nativeApplyToneAndProfile(sessionPtr, profileId, hdrStrength, microContrast, vibrance)
        copyBuffers(useAiDepth)
    }

    suspend fun refreshDepthBuffers(useAiDepth: Boolean): FloatArray = withContext(Dispatchers.Default) {
        copyBuffers(useAiDepth)
    }

    fun getBuffers(): Triple<ByteBuffer, ByteBuffer, ByteBuffer>? {
        val o = origBuf ?: return null
        val p = polishedBuf ?: return null
        val d = dispBuf ?: return null
        return Triple(o, p, d)
    }

    fun sampleFocusDisparity(useAiDepth: Boolean, nx: Float, ny: Float): Float {
        if (previewW <= 0) return 0f
        return native.nativeSampleFocusDisparity(sessionPtr, useAiDepth, nx, ny)
    }

    private fun copyBuffers(useAiDepth: Boolean): FloatArray {
        val rgbaSize = previewW * previewH * 4
        val rg8Size = previewW * previewH * 2
        if (origBuf == null || origBuf!!.capacity() < rgbaSize) {
            origBuf = ByteBuffer.allocateDirect(rgbaSize).order(ByteOrder.nativeOrder())
            polishedBuf = ByteBuffer.allocateDirect(rgbaSize).order(ByteOrder.nativeOrder())
            dispBuf = ByteBuffer.allocateDirect(rg8Size).order(ByteOrder.nativeOrder())
        }
        origBuf!!.clear()
        polishedBuf!!.clear()
        dispBuf!!.clear()
        return native.nativeCopyPreviewBuffers(sessionPtr, useAiDepth, origBuf!!, polishedBuf!!, dispBuf!!)
    }

    suspend fun exportFullRes(
        baseName: String,
        kind: ExportKind,
        useAiDepth: Boolean,
        profileId: Int,
        hdrStrength: Float,
        microContrast: Float,
        vibrance: Float,
        focusPoints: List<FocusPoint>,
        focusBandFrac: Float,
        baseRenderParams: RenderParams,
        jpegQuality: Int = 95,
        preserveExif: Boolean = true,
    ): String = withContext(Dispatchers.Default) {
        val bytes = lastJpegBytes ?: throw IllegalStateException("No photo loaded")
        val stem = baseName.substringBeforeLast('.')
        val outName = "$stem${kind.suffix}"
        val q = jpegQuality.coerceIn(80, 100)

        if (kind == ExportKind.ENHANCED_3D_SBS) {
            val sbsJpeg = native.nativeExportEnhancedSbsJpeg(
                sessionPtr, bytes, profileId, hdrStrength, microContrast, vibrance, q
            )
            saveJpegToMediaStore(outName, sbsJpeg, preserveExif)
            return@withContext outName
        }

        // Full-res 2D Pro or Google Portrait GDepth using headless EGL14 GPU Bokeh (exact match to preview!)
        val w = fullW
        val h = fullH
        val fullRgba = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        val fullDisp = ByteBuffer.allocateDirect(w * h * 2).order(ByteOrder.nativeOrder())

        val meta = native.nativePrepareFullResExport(
            sessionPtr, bytes, useAiDepth, profileId, hdrStrength, microContrast, vibrance, fullRgba, fullDisp
        )
        val dispMin = meta[2]
        val dispRange = meta[3]
        val dispP02 = meta[4]
        val dispP98 = meta[5]

        // Scale focus disparity & manual blur proportionally from preview width -> full width (e.g. 1280 -> 3840)
        val scale = w.toFloat() / maxOf(1, previewW).toFloat()
        val fVals = focusPoints.map { pt ->
            native.nativeSampleFocusDisparity(sessionPtr, useAiDepth, pt.x, pt.y) * scale
        }
        val dSpan = maxOf(8f, dispP98 - dispP02)
        val band = focusBandFrac * dSpan
        val fLo = (fVals.minOrNull() ?: dispP02) - band
        val fHi = (fVals.maxOrNull() ?: dispP02) + band

        val exportParams = baseRenderParams.copy(
            viewMode = 0,
            manualBlurPx = baseRenderParams.manualBlurPx * scale,
            focusLo = fLo,
            focusHi = fHi,
            dispMin = dispMin,
            dispRange = dispRange,
            dispP02 = dispP02,
            dispP98 = dispP98,
        )

        val bmp = OffscreenBokehExporter.renderFullResBitmap(w, h, fullRgba, fullDisp, exportParams)
        val jpegOut = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, q, jpegOut)
        bmp.recycle()

        var outBytes = jpegOut.toByteArray()
        if (kind == ExportKind.GOOGLE_PORTRAIT_GDEPTH) {
            outBytes = GDepthWriter.injectGDepthXmp(outBytes, fullDisp, w, h)
        }
        saveJpegToMediaStore(outName, outBytes, preserveExif)
        outName
    }

    private fun saveJpegToMediaStore(displayName: String, jpegBytes: ByteArray, preserveExif: Boolean) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/BeamProStudio")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Failed to create MediaStore entry")
        resolver.openOutputStream(uri)?.use { it.write(jpegBytes) }
            ?: throw IllegalStateException("Failed to open output stream")

        if (preserveExif) {
            copyExifMetadata(lastSourceUri, uri)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
    }

    private fun copyExifMetadata(srcUri: Uri?, dstUri: Uri) {
        if (srcUri == null) return
        runCatching {
            val resolver = context.contentResolver
            val srcExif = resolver.openInputStream(srcUri)?.use { ExifInterface(it) } ?: return
            val tags = listOf(
                ExifInterface.TAG_DATETIME,
                ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_DATETIME_DIGITIZED,
                ExifInterface.TAG_SUBSEC_TIME,
                ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
                ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
                ExifInterface.TAG_OFFSET_TIME,
                ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
                ExifInterface.TAG_MAKE,
                ExifInterface.TAG_MODEL,
                ExifInterface.TAG_EXPOSURE_TIME,
                ExifInterface.TAG_F_NUMBER,
                ExifInterface.TAG_ISO_SPEED_RATINGS,
                ExifInterface.TAG_FOCAL_LENGTH,
                ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
                ExifInterface.TAG_WHITE_BALANCE,
                ExifInterface.TAG_GPS_LATITUDE,
                ExifInterface.TAG_GPS_LATITUDE_REF,
                ExifInterface.TAG_GPS_LONGITUDE,
                ExifInterface.TAG_GPS_LONGITUDE_REF,
                ExifInterface.TAG_GPS_ALTITUDE,
                ExifInterface.TAG_GPS_ALTITUDE_REF,
                ExifInterface.TAG_GPS_TIMESTAMP,
                ExifInterface.TAG_GPS_DATESTAMP,
            )
            resolver.openFileDescriptor(dstUri, "rw")?.use { pfd ->
                val dstExif = ExifInterface(pfd.fileDescriptor)
                var anyCopied = false
                for (tag in tags) {
                    val v = srcExif.getAttribute(tag)
                    if (!v.isNullOrEmpty()) {
                        dstExif.setAttribute(tag, v)
                        anyCopied = true
                    }
                }
                dstExif.setAttribute(ExifInterface.TAG_SOFTWARE, "BeamPro Studio")
                if (anyCopied) {
                    dstExif.saveAttributes()
                }
            }
        }
    }

    fun release() {
        da2.close()
        if (sessionPtr != 0L) {
            native.nativeReleaseSession(sessionPtr)
            sessionPtr = 0L
        }
    }
}
