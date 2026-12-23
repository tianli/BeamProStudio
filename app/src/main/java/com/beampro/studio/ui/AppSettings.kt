package com.beampro.studio.ui

import android.content.Context

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    DARK("Dark"),
    LIGHT("Light"),
}

enum class PreviewResolution(val label: String, val widthPx: Int) {
    FAST_1280("1280x960 (Fast)", 1280),
    SHARP_1920("1920x1440 (Sharp)", 1920),
    ULTRA_2560("2560x1920 (Ultra)", 2560),
}

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val previewResolution: PreviewResolution = PreviewResolution.SHARP_1920,
    val defaultDepthMode: DepthMode = DepthMode.SGBM_DA2,
    val defaultLensPreset: LensPreset = LensPreset.FX_18_F28,
    val defaultBokehStyle: BokehStyle = BokehStyle.CREAMY_NATURAL,
    val defaultColorProfile: ColorProfile = ColorProfile.NATURAL_FLAGSHIP,
    val jpegQuality: Int = 95,
    val preserveExif: Boolean = true,
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("beampro_studio_settings", Context.MODE_PRIVATE)

    fun load(): AppSettings {
        val theme = ThemeMode.entries.getOrElse(prefs.getInt("theme_mode", ThemeMode.SYSTEM.ordinal)) { ThemeMode.SYSTEM }
        val res = PreviewResolution.entries.getOrElse(prefs.getInt("preview_res", PreviewResolution.SHARP_1920.ordinal)) { PreviewResolution.SHARP_1920 }
        val depth = DepthMode.entries.getOrElse(prefs.getInt("default_depth", DepthMode.SGBM_DA2.ordinal)) { DepthMode.SGBM_DA2 }
        val lens = LensPreset.entries.getOrElse(prefs.getInt("default_lens", LensPreset.FX_18_F28.ordinal)) { LensPreset.FX_18_F28 }
        val bokeh = BokehStyle.entries.getOrElse(prefs.getInt("default_bokeh", BokehStyle.CREAMY_NATURAL.ordinal)) { BokehStyle.CREAMY_NATURAL }
        val profile = ColorProfile.entries.getOrElse(prefs.getInt("default_profile", ColorProfile.NATURAL_FLAGSHIP.ordinal)) { ColorProfile.NATURAL_FLAGSHIP }
        val quality = prefs.getInt("jpeg_quality", 95).coerceIn(80, 100)
        val exif = prefs.getBoolean("preserve_exif", true)
        return AppSettings(
            themeMode = theme,
            previewResolution = res,
            defaultDepthMode = depth,
            defaultLensPreset = lens,
            defaultBokehStyle = bokeh,
            defaultColorProfile = profile,
            jpegQuality = quality,
            preserveExif = exif,
        )
    }

    fun save(s: AppSettings) {
        prefs.edit()
            .putInt("theme_mode", s.themeMode.ordinal)
            .putInt("preview_res", s.previewResolution.ordinal)
            .putInt("default_depth", s.defaultDepthMode.ordinal)
            .putInt("default_lens", s.defaultLensPreset.ordinal)
            .putInt("default_bokeh", s.defaultBokehStyle.ordinal)
            .putInt("default_profile", s.defaultColorProfile.ordinal)
            .putInt("jpeg_quality", s.jpegQuality)
            .putBoolean("preserve_exif", s.preserveExif)
            .apply()
    }
}
