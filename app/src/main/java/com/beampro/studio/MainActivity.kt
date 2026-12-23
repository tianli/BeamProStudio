package com.beampro.studio

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.beampro.studio.ui.SbsGalleryScreen
import com.beampro.studio.ui.SettingsScreen
import com.beampro.studio.ui.StudioScreen
import com.beampro.studio.ui.StudioViewModel
import com.beampro.studio.ui.ThemeMode
import org.opencv.android.OpenCVLoader

private enum class ActiveScreen {
    STUDIO,
    GALLERY,
    SETTINGS,
}

private val BeamProDarkColors = darkColorScheme(
    primary = Color(0xFF3B82F6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1D4ED8),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF082F49),
    background = Color(0xFF09090B),
    onBackground = Color(0xFFFAFAFA),
    surface = Color(0xFF141418),
    onSurface = Color(0xFFFAFAFA),
    surfaceVariant = Color(0xFF27272A),
    onSurfaceVariant = Color(0xFFA1A1AA),
    surfaceContainer = Color(0xFF1A1A20),
    surfaceContainerHighest = Color(0xFF27272A),
    outline = Color(0xFF3F3F46),
)

private val BeamProLightColors = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = Color(0xFF0284C7),
    onSecondary = Color.White,
    background = Color(0xFFF3F4F6),
    onBackground = Color(0xFF111827),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF111827),
    surfaceVariant = Color(0xFFE5E7EB),
    onSurfaceVariant = Color(0xFF52525B),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFE4E4E7),
    outline = Color(0xFFD4D4D8),
)

class MainActivity : ComponentActivity() {

    private val viewModel: StudioViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        OpenCVLoader.initLocal()

        val initialUri = extractIncomingImageUri(intent)

        setContent {
            val state by viewModel.uiState.collectAsState()
            val isDark = when (state.settings.themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }

            val view = LocalView.current
            SideEffect {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !isDark
                controller.isAppearanceLightNavigationBars = !isDark
            }

            MaterialTheme(colorScheme = if (isDark) BeamProDarkColors else BeamProLightColors) {
                var activeScreen by remember { mutableStateOf(ActiveScreen.STUDIO) }

                BackHandler(enabled = activeScreen != ActiveScreen.STUDIO) {
                    activeScreen = ActiveScreen.STUDIO
                }

                val picker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.PickVisualMedia()
                ) { uri ->
                    if (uri != null) {
                        activeScreen = ActiveScreen.STUDIO
                        viewModel.openPhoto(uri)
                    }
                }

                val legacyPicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.GetContent()
                ) { uri ->
                    if (uri != null) {
                        activeScreen = ActiveScreen.STUDIO
                        viewModel.openPhoto(uri)
                    }
                }

                val launchSystemPicker: () -> Unit = {
                    if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(this)) {
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    } else {
                        legacyPicker.launch("image/*")
                    }
                }

                LaunchedEffect(initialUri) {
                    if (initialUri != null && state.photoUri == null) {
                        viewModel.openPhoto(initialUri)
                    }
                }

                when (activeScreen) {
                    ActiveScreen.GALLERY -> {
                        SbsGalleryScreen(
                            onSelectPhoto = { uri ->
                                activeScreen = ActiveScreen.STUDIO
                                viewModel.openPhoto(uri)
                            },
                            onLaunchSystemPicker = launchSystemPicker,
                            onBack = { activeScreen = ActiveScreen.STUDIO },
                        )
                    }
                    ActiveScreen.SETTINGS -> {
                        SettingsScreen(
                            settings = state.settings,
                            onUpdateSettings = viewModel::updateSettings,
                            onBack = { activeScreen = ActiveScreen.STUDIO },
                        )
                    }
                    ActiveScreen.STUDIO -> {
                        StudioScreen(
                            state = state,
                            glRenderer = viewModel.glRenderer,
                            onPickPhoto = { activeScreen = ActiveScreen.GALLERY },
                            onTapFocus = viewModel::setFocusPoint,
                            onViewMode = viewModel::setViewMode,
                            onDepthMode = viewModel::setDepthMode,
                            onLensPreset = viewModel::setLensPreset,
                            onPhysicalOptics = viewModel::setPhysicalOptics,
                            onFStop = viewModel::setFStop,
                            onManualBlur = viewModel::setManualBlur,
                            onBokehStyle = viewModel::setBokehStyle,
                            onFocusBand = viewModel::setFocusBand,
                            onHighlightPop = viewModel::setHighlightPop,
                            onSubjectPop = viewModel::setSubjectPop,
                            onColorProfile = viewModel::setColorProfile,
                            onHdrStrength = viewModel::setHdrStrength,
                            onMicroContrast = viewModel::setMicroContrast,
                            onVibrance = viewModel::setVibrance,
                            onExport = viewModel::export,
                            onOpenSettings = { activeScreen = ActiveScreen.SETTINGS },
                        )
                    }
                }
            }
        }
    }

    private fun extractIncomingImageUri(intent: Intent?): Uri? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
            }
            else -> null
        }
    }
}
