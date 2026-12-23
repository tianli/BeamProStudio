package com.beampro.studio.engine

import android.content.Context
import android.util.Log
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer

class DepthAnythingRunner(private val context: Context) {

    companion object {
        private const val TAG = "DepthAnythingRunner"
        private const val ASSET_NAME = "depth_anything_v2_small_fp16.onnx"
        // Exact 4:3 multiples of 14 (matches Beam Pro 3840x2880 aspect ratio cleanly!)
        const val INPUT_WIDTH = 518
        const val INPUT_HEIGHT = 392
        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)
    }

    private var ortEnv: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var initialized = false
    var isAvailable: Boolean = false
        private set

    private fun ensureInitialized() {
        if (initialized) return
        initialized = true
        try {
            val modelFile = copyAssetToCache(ASSET_NAME)
            val env = OrtEnvironment.getEnvironment()
            ortEnv = env

            // Try NNAPI first for Snapdragon Hexagon NPU / Adreno acceleration; fall back cleanly to multi-threaded CPU/XNNPACK
            session = try {
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(4)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    addNnapi()
                }
                env.createSession(modelFile.absolutePath, opts).also {
                    Log.i(TAG, "DA2-Small ONNX loaded with NNAPI delegate")
                }
            } catch (e: Throwable) {
                Log.w(TAG, "NNAPI unavailable for DA2-Small, falling back to CPU/XNNPACK: ${e.message}")
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(4)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                env.createSession(modelFile.absolutePath, opts)
            }
            isAvailable = true
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to initialize DepthAnythingRunner", e)
            isAvailable = false
        }
    }

    private fun copyAssetToCache(assetName: String): File {
        val outFile = File(context.cacheDir, assetName)
        if (outFile.exists() && outFile.length() > 1_000_000L) {
            return outFile
        }
        context.assets.open(assetName).use { input ->
            outFile.outputStream().use { output ->
                input.copyTo(output, bufferSize = 65536)
            }
        }
        return outFile
    }

    /**
     * Runs Depth Anything V2 Small on an RGB uint8 array of size INPUT_WIDTH * INPUT_HEIGHT * 3.
     * Returns normalized relative inverse depth [0..1] of size INPUT_WIDTH * INPUT_HEIGHT (closer = larger).
     */
    fun inferNormalizedInverseDepth(rgbBytes: ByteArray): FloatArray? {
        ensureInitialized()
        val env = ortEnv ?: return null
        val sess = session ?: return null

        val hw = INPUT_WIDTH * INPUT_HEIGHT
        val chw = FloatArray(3 * hw)
        val inv255 = 1f / 255f
        for (i in 0 until hw) {
            val base = i * 3
            val r = (rgbBytes[base].toInt() and 0xFF) * inv255
            val g = (rgbBytes[base + 1].toInt() and 0xFF) * inv255
            val b = (rgbBytes[base + 2].toInt() and 0xFF) * inv255
            chw[i] = (r - MEAN[0]) / STD[0]
            chw[hw + i] = (g - MEAN[1]) / STD[1]
            chw[2 * hw + i] = (b - MEAN[2]) / STD[2]
        }

        val shape = longArrayOf(1L, 3L, INPUT_HEIGHT.toLong(), INPUT_WIDTH.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), shape).use { inputTensor ->
            sess.run(mapOf("pixel_values" to inputTensor)).use { results ->
                val rawObj = results[0].value
                val flat = flattenDepthOutput(rawObj, hw) ?: return null
                // Robust percentile normalization [1%, 99%] -> [0..1]
                val sampleStep = maxOf(1, flat.size / 4096)
                val samples = FloatArray((flat.size + sampleStep - 1) / sampleStep)
                var sIdx = 0
                var i = 0
                while (i < flat.size && sIdx < samples.size) {
                    samples[sIdx++] = flat[i]
                    i += sampleStep
                }
                samples.sort(0, sIdx)
                val lo = samples[(sIdx * 0.01f).toInt().coerceIn(0, sIdx - 1)]
                val hi = samples[(sIdx * 0.99f).toInt().coerceIn(0, sIdx - 1)]
                val span = maxOf(1e-5f, hi - lo)
                for (k in flat.indices) {
                    flat[k] = ((flat[k] - lo) / span).coerceIn(0f, 1f)
                }
                return flat
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun flattenDepthOutput(value: Any?, expectedSize: Int): FloatArray? {
        return when (value) {
            is Array<*> -> {
                val first = value.firstOrNull()
                if (first is Array<*>) {
                    // [1][H][W]
                    val rows = first as Array<FloatArray>
                    val out = FloatArray(expectedSize)
                    var pos = 0
                    for (row in rows) {
                        val copyLen = minOf(row.size, out.size - pos)
                        if (copyLen > 0) {
                            System.arraycopy(row, 0, out, pos, copyLen)
                            pos += copyLen
                        }
                    }
                    out
                } else {
                    null
                }
            }
            is FloatArray -> value
            else -> null
        }
    }

    fun close() {
        try {
            session?.close()
        } catch (_: Throwable) {
        }
        session = null
    }
}
