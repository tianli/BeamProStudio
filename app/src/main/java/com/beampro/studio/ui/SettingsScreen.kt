package com.beampro.studio.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    onUpdateSettings: (AppSettings) -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Appearance Section
            SettingsCard(title = "Appearance") {
                Text(
                    "UI Theme",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { onUpdateSettings(settings.copy(themeMode = mode)) },
                            label = { Text(mode.label, fontSize = 13.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Preview & Depth Processing Section
            SettingsCard(title = "Processing & Preview") {
                Text(
                    "Live Preview Resolution",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    "Higher resolution gives sharper pinch-to-zoom detail (takes effect on next photo load).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PreviewResolution.entries.forEach { res ->
                        FilterChip(
                            selected = settings.previewResolution == res,
                            onClick = { onUpdateSettings(settings.copy(previewResolution = res)) },
                            label = { Text(res.label, fontSize = 12.sp) }
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    "Default Depth Engine",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DepthMode.entries.forEach { dm ->
                        FilterChip(
                            selected = settings.defaultDepthMode == dm,
                            onClick = { onUpdateSettings(settings.copy(defaultDepthMode = dm)) },
                            label = { Text(dm.label, fontSize = 12.sp) }
                        )
                    }
                }
            }

            // Defaults Section
            SettingsCard(title = "Editor Defaults") {
                Text(
                    "Default Lens Preset",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LensPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = settings.defaultLensPreset == preset,
                            onClick = { onUpdateSettings(settings.copy(defaultLensPreset = preset)) },
                            label = { Text(preset.label, fontSize = 12.sp) }
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    "Default Bokeh Character",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    BokehStyle.entries.forEach { st ->
                        FilterChip(
                            selected = settings.defaultBokehStyle == st,
                            onClick = { onUpdateSettings(settings.copy(defaultBokehStyle = st)) },
                            label = { Text(st.label, fontSize = 12.sp) }
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text(
                    "Default Color Look",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ColorProfile.entries.forEach { prof ->
                        FilterChip(
                            selected = settings.defaultColorProfile == prof,
                            onClick = { onUpdateSettings(settings.copy(defaultColorProfile = prof)) },
                            label = { Text(prof.label, fontSize = 12.sp) }
                        )
                    }
                }
            }

            // Export Section
            SettingsCard(title = "Export") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("JPEG Quality", style = MaterialTheme.typography.bodyMedium)
                    Text("${settings.jpegQuality}%", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
                Slider(
                    value = settings.jpegQuality.toFloat(),
                    onValueChange = { onUpdateSettings(settings.copy(jpegQuality = it.toInt().coerceIn(80, 100))) },
                    valueRange = 80f..100f,
                    steps = 19,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Preserve Original EXIF", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Copy capture timestamp and camera metadata to exported photos.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = settings.preserveExif,
                        onCheckedChange = { onUpdateSettings(settings.copy(preserveExif = it)) }
                    )
                }

                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                Text(
                    "Output folder: Pictures/BeamProStudio",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "BeamPro Studio v1.0.0 · 50mm Stereo Optics Engine",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}
