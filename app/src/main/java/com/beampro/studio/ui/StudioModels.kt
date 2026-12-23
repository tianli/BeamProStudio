package com.beampro.studio.ui

import android.net.Uri

enum class LensPreset(val label: String, val focalMm: Float, val fStop: Float) {
    FX_18_F28("18mm f/2.8", 18f, 2.8f),
    FX_18_F18("18mm f/1.8", 18f, 1.8f),
    FX_18_F08("18mm f/0.8", 18f, 0.8f),
}

enum class BokehStyle(val label: String, val shaderId: Int) {
    CREAMY_NATURAL("Creamy Natural", 0),
    CLASSIC_CIRCULAR("Classic Circular", 1),
    SEVEN_BLADE("7-Blade Prime", 2),
}

enum class ColorProfile(
    val label: String,
    val nativeId: Int,
    val defaultHdr: Float,
    val defaultContrast: Float,
    val defaultVibrance: Float,
) {
    NATURAL_FLAGSHIP("Natural", 0, 0.65f, 0.14f, 0.14f),
    ORIGINAL_NEUTRAL("Original", 4, 0.00f, 0.00f, 0.00f),
    WARM_FILM("Warm Film", 1, 0.55f, 0.10f, 0.10f),
    CRISP_DAYLIGHT("Crisp", 2, 0.70f, 0.20f, 0.22f),
    CLEAN_NIGHT("Night", 3, 0.75f, 0.12f, 0.12f),
}

enum class ViewMode(val label: String, val shaderId: Int) {
    FINAL("Final", 0),
    SPLIT("Split", 1),
    ORIGINAL("Orig L", 2),
    HDR_TONE("HDR", 3),
    DEPTH("Depth", 4),
}

enum class DepthMode(val label: String) {
    SGBM_DA2("SGBM + DA2-Small"),
    SGBM_ONLY("SGBM Only"),
}

enum class ExportKind(val label: String, val suffix: String) {
    PRO_2D("2D Pro JPEG (3840x2880)", "_pro2d.jpg"),
    GOOGLE_PORTRAIT_GDEPTH("Google Portrait (GDepth XMP)", "_portrait_gdepth.jpg"),
    ENHANCED_3D_SBS("Enhanced 3D SBS (7680x2880)", "_pro3d_sbs.jpg"),
}

data class FocusPoint(val x: Float, val y: Float)

data class RenderParams(
    val viewMode: Int = 0,
    val physicalMode: Boolean = true,
    val focalMm: Float = 18f,
    val fStop: Float = 2.8f,
    val manualBlurPx: Float = 6f,
    val bokehStyle: Int = 0,
    val focusLo: Float = 10f,
    val focusHi: Float = 14f,
    val dispMin: Float = 0f,
    val dispRange: Float = 100f,
    val dispP02: Float = 0f,
    val dispP98: Float = 50f,
    val highlightPop: Float = 1.1f,
    val subjectPop: Float = 0.06f,
    val splitPos: Float = 0.5f,
)

data class StudioUiState(
    val photoUri: Uri? = null,
    val photoName: String = "",
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
    val isLoading: Boolean = false,
    val isUpdating: Boolean = false,
    val updatingLabel: String? = null,
    val isExporting: Boolean = false,
    val statusText: String = "Pick an XREAL Beam Pro SBS photo to start",
    val da2Available: Boolean = true,
    val viewMode: ViewMode = ViewMode.FINAL,
    val depthMode: DepthMode = DepthMode.SGBM_DA2,
    val physicalOptics: Boolean = true,
    val lensPreset: LensPreset = LensPreset.FX_18_F28,
    val focalMm: Float = 18f,
    val fStop: Float = 2.8f,
    val manualBlurPx: Float = 6f,
    val focusBandFrac: Float = 0.05f,
    val bokehStyle: BokehStyle = BokehStyle.CREAMY_NATURAL,
    val highlightPop: Float = 1.1f,
    val subjectPop: Float = 0.06f,
    val colorProfile: ColorProfile = ColorProfile.NATURAL_FLAGSHIP,
    val hdrStrength: Float = 0.65f,
    val microContrast: Float = 0.14f,
    val vibrance: Float = 0.14f,
    val focusPoints: List<FocusPoint> = listOf(FocusPoint(0.5f, 0.5f)),
    val renderParams: RenderParams = RenderParams(),
    val textureVersion: Int = 0,
    val activeMaxBlurPx: Float = 0f,
    val lastExportMessage: String? = null,
    val settings: AppSettings = AppSettings(),
)
