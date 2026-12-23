package com.beampro.studio.engine

import java.nio.ByteBuffer

class NativeStereoEngine {

    companion object {
        init {
            System.loadLibrary("beampro_stereo")
        }
    }

    external fun nativeCreateSession(): Long
    external fun nativeReleaseSession(sessionPtr: Long)

    /**
     * Decodes SBS JPEG bytes, rectifies R -> L, computes bidirectional SGBM + LRC,
     * runs 4-level Laplacian-pyramid stereo fusion + lateral CA suppression.
     * Returns IntArray: [previewW, previewH, fullW, fullH]
     */
    external fun nativeLoadAndProcessPreview(
        sessionPtr: Long,
        jpegBytes: ByteArray,
        targetPreviewWidth: Int
    ): IntArray

    /** Returns RGB uint8 bytes (width * height * 3) of Left preview resized for DA2 ONNX. */
    external fun nativeGetLeftRgb(sessionPtr: Long, outWidth: Int, outHeight: Int): ByteArray

    /**
     * Runs confidence-weighted, edge-aware RGB-guided residual fusion anchoring DA2 inverse depth
     * onto physical 50mm SGBM disparity.
     * Returns FloatArray: [p02, p98]
     */
    external fun nativeFuseAiDepth(
        sessionPtr: Long,
        aiDepth: FloatArray,
        aiW: Int,
        aiH: Int
    ): FloatArray

    /** Runs 5-level Mertens Synthetic HDR + Color Profile on the cached fused preview. */
    external fun nativeApplyToneAndProfile(
        sessionPtr: Long,
        profileId: Int,
        hdrStrength: Float,
        microContrast: Float,
        vibrance: Float
    ): Boolean

    /**
     * Copies preview buffers for OpenGL ES upload:
     * - outOrigRgba: w*h*4
     * - outPolishedRgba: w*h*4
     * - outDispRg8: w*h*2 (16-bit normalized RG8 packing!)
     * Returns FloatArray: [dispMin, dispRange, dispP02, dispP98]
     */
    external fun nativeCopyPreviewBuffers(
        sessionPtr: Long,
        useAiDepth: Boolean,
        outOrigRgba: ByteBuffer,
        outPolishedRgba: ByteBuffer,
        outDispRg8: ByteBuffer
    ): FloatArray

    /** Samples median metric disparity (in preview pixel units) around normalized (nx, ny). */
    external fun nativeSampleFocusDisparity(
        sessionPtr: Long,
        useAiDepth: Boolean,
        normX: Float,
        normY: Float
    ): Float

    /**
     * Prepares full-resolution (3840x2880) polished RGBA + 16-bit RG8 upsampled metric disparity
     * reusing cached rectification geometry and AI-fused depth from the preview session.
     * Returns FloatArray: [fullW, fullH, dispMin, dispRange, dispP02, dispP98]
     */
    external fun nativePrepareFullResExport(
        sessionPtr: Long,
        jpegBytes: ByteArray,
        useAiDepth: Boolean,
        profileId: Int,
        hdrStrength: Float,
        microContrast: Float,
        vibrance: Float,
        outPolishedRgba: ByteBuffer,
        outDispRg8: ByteBuffer
    ): FloatArray

    /** Exports full-res 7680x2880 Enhanced 3D SBS JPEG (rectified + CA fix + Mertens HDR + Color Profile on both eyes). */
    external fun nativeExportEnhancedSbsJpeg(
        sessionPtr: Long,
        jpegBytes: ByteArray,
        profileId: Int,
        hdrStrength: Float,
        microContrast: Float,
        vibrance: Float,
        jpegQuality: Int
    ): ByteArray
}
