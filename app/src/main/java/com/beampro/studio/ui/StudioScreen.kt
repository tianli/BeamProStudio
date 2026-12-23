package com.beampro.studio.ui

import android.opengl.GLSurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.beampro.studio.gl.BokehGlRenderer

private enum class SimpleTab(val label: String) {
    LENS("Lens"),
    LOOK("Look"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioScreen(
    state: StudioUiState,
    glRenderer: BokehGlRenderer,
    onPickPhoto: () -> Unit,
    onTapFocus: (Float, Float, Boolean) -> Unit,
    onViewMode: (ViewMode) -> Unit,
    onDepthMode: (DepthMode) -> Unit,
    onLensPreset: (LensPreset) -> Unit,
    onPhysicalOptics: (Boolean) -> Unit,
    onFStop: (Float) -> Unit,
    onManualBlur: (Float) -> Unit,
    onBokehStyle: (BokehStyle) -> Unit,
    onFocusBand: (Float) -> Unit,
    onHighlightPop: (Float) -> Unit,
    onSubjectPop: (Float) -> Unit,
    onColorProfile: (ColorProfile) -> Unit,
    onHdrStrength: (Float) -> Unit,
    onMicroContrast: (Float) -> Unit,
    onVibrance: (Float) -> Unit,
    onExport: (ExportKind) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val successGreen = if (cs.background.luminance() < 0.5f) Color(0xFF4ADE80) else Color(0xFF15803D)

    var activeTab by remember { mutableStateOf(SimpleTab.LENS) }
    var showAdvanced by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }
    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }

    val canvasBg = cs.background
    LaunchedEffect(canvasBg, glViewRef) {
        glRenderer.updateBackgroundColor(canvasBg.red, canvasBg.green, canvasBg.blue)
        glViewRef?.requestRender()
    }

    LaunchedEffect(state.photoUri) {
        zoom = 1f
        panX = 0f
        panY = 0f
        glRenderer.updateZoomPan(1f, 0f, 0f)
    }

    LaunchedEffect(state.renderParams, state.textureVersion, zoom, panX, panY) {
        glRenderer.updateZoomPan(zoom, panX, panY)
        glViewRef?.requestRender()
    }

    val updateZoomPan: (Float, Float, Float) -> Unit = { nz, nx, ny ->
        val (cz, cx, cy) = glRenderer.updateZoomPan(nz, nx, ny)
        zoom = cz
        panX = cx
        panY = cy
        glViewRef?.requestRender()
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .systemBarsPadding()
    ) {
        val isLandscape = maxWidth > maxHeight

        if (isLandscape) {
            // LANDSCAPE: Full-height giant preview on left (~70%), sleek scrollable control rail on right!
            Row(modifier = Modifier.fillMaxSize()) {
                PreviewCanvasArea(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    state = state,
                    glRenderer = glRenderer,
                    zoom = zoom,
                    panX = panX,
                    panY = panY,
                    onZoomPan = updateZoomPan,
                    onGlViewReady = { glViewRef = it },
                    onPickPhoto = onPickPhoto,
                    onOpenExport = { showExportSheet = true },
                    onOpenSettings = onOpenSettings,
                    onTapFocus = onTapFocus,
                    onViewMode = onViewMode,
                )

                Column(
                    modifier = Modifier
                        .width(276.dp)
                        .fillMaxHeight()
                        .background(cs.surface)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    ControlsPanel(
                        state = state,
                        activeTab = activeTab,
                        showAdvanced = showAdvanced,
                        onSelectTab = { activeTab = it },
                        onToggleAdvanced = { showAdvanced = !showAdvanced },
                        onLensPreset = onLensPreset,
                        onPhysicalOptics = onPhysicalOptics,
                        onFStop = onFStop,
                        onManualBlur = onManualBlur,
                        onBokehStyle = onBokehStyle,
                        onFocusBand = onFocusBand,
                        onHighlightPop = onHighlightPop,
                        onSubjectPop = onSubjectPop,
                        onDepthMode = onDepthMode,
                        onColorProfile = onColorProfile,
                        onHdrStrength = onHdrStrength,
                        onMicroContrast = onMicroContrast,
                        onVibrance = onVibrance,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        } else {
            // PORTRAIT: Huge ~72-78% edge-to-edge preview on top, clean compact bottom dock!
            Column(modifier = Modifier.fillMaxSize()) {
                PreviewCanvasArea(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    state = state,
                    glRenderer = glRenderer,
                    zoom = zoom,
                    panX = panX,
                    panY = panY,
                    onZoomPan = updateZoomPan,
                    onGlViewReady = { glViewRef = it },
                    onPickPhoto = onPickPhoto,
                    onOpenExport = { showExportSheet = true },
                    onOpenSettings = onOpenSettings,
                    onTapFocus = onTapFocus,
                    onViewMode = onViewMode,
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = if (showAdvanced) 320.dp else 172.dp)
                        .background(cs.surface)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    ControlsPanel(
                        state = state,
                        activeTab = activeTab,
                        showAdvanced = showAdvanced,
                        onSelectTab = { activeTab = it },
                        onToggleAdvanced = { showAdvanced = !showAdvanced },
                        onLensPreset = onLensPreset,
                        onPhysicalOptics = onPhysicalOptics,
                        onFStop = onFStop,
                        onManualBlur = onManualBlur,
                        onBokehStyle = onBokehStyle,
                        onFocusBand = onFocusBand,
                        onHighlightPop = onHighlightPop,
                        onSubjectPop = onSubjectPop,
                        onDepthMode = onDepthMode,
                        onColorProfile = onColorProfile,
                        onHdrStrength = onHdrStrength,
                        onMicroContrast = onMicroContrast,
                        onVibrance = onVibrance,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }

    // Clean Export Bottom Sheet (keeps main UI clutter-free!)
    if (showExportSheet) {
        ModalBottomSheet(
            onDismissRequest = { showExportSheet = false },
            containerColor = cs.surface,
            contentColor = cs.onSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 8.dp)
                    .navigationBarsPadding()
            ) {
                Text("Save Full-Resolution Photo", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = cs.onSurface)
                Spacer(Modifier.height(10.dp))
                ExportKind.entries.forEach { kind ->
                    Button(
                        onClick = {
                            showExportSheet = false
                            onExport(kind)
                        },
                        enabled = state.photoUri != null && !state.isExporting && !state.isLoading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(kind.label)
                    }
                }
                state.lastExportMessage?.let { msg ->
                    Spacer(Modifier.height(6.dp))
                    Text(msg, color = successGreen, fontSize = 12.sp)
                }
                Spacer(Modifier.height(14.dp))
            }
        }
    }
}

@Composable
private fun PreviewCanvasArea(
    modifier: Modifier,
    state: StudioUiState,
    glRenderer: BokehGlRenderer,
    zoom: Float,
    panX: Float,
    panY: Float,
    onZoomPan: (Float, Float, Float) -> Unit,
    onGlViewReady: (GLSurfaceView) -> Unit,
    onPickPhoto: () -> Unit,
    onOpenExport: () -> Unit,
    onOpenSettings: () -> Unit,
    onTapFocus: (Float, Float, Boolean) -> Unit,
    onViewMode: (ViewMode) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val pillBg = cs.surface.copy(alpha = 0.84f)
    val successGreen = if (cs.background.luminance() < 0.5f) Color(0xFF4ADE80) else Color(0xFF15803D)
    val curZoom by rememberUpdatedState(zoom)
    val curPanX by rememberUpdatedState(panX)
    val curPanY by rememberUpdatedState(panY)

    Box(
        modifier = modifier.background(cs.background)
    ) {
        if (state.photoUri != null) {
            AndroidView(
                factory = { ctx ->
                    GLSurfaceView(ctx).apply {
                        setEGLContextClientVersion(3)
                        setRenderer(glRenderer)
                        renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                        onGlViewReady(this)
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTransformGestures { centroid, pan, zoomChange, _ ->
                            val viewW = maxOf(1f, size.width.toFloat())
                            val viewH = maxOf(1f, size.height.toFloat())
                            val oldZ = curZoom
                            val newZ = (oldZ * zoomChange).coerceIn(1f, 6f)
                            if (newZ <= 1.005f && oldZ <= 1.005f) return@detectTransformGestures

                            // Exact full-viewport pinch-centroid anchoring (zero drift!)
                            val bSx = maxOf(0.001f, glRenderer.baseScaleX)
                            val bSy = maxOf(0.001f, glRenderer.baseScaleY)
                            val vx = centroid.x / viewW
                            val vy = centroid.y / viewH
                            val uAnchor = 0.5f + curPanX + (vx - 0.5f) / (bSx * oldZ)
                            val vAnchor = 0.5f + curPanY + (vy - 0.5f) / (bSy * oldZ)

                            val vxNew = (centroid.x + pan.x) / viewW
                            val vyNew = (centroid.y + pan.y) / viewH
                            val newPanX = uAnchor - 0.5f - (vxNew - 0.5f) / (bSx * newZ)
                            val newPanY = vAnchor - 0.5f - (vyNew - 0.5f) / (bSy * newZ)
                            onZoomPan(newZ, newPanX, newPanY)
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onDoubleTap = { offset ->
                                if (curZoom > 1.2f) {
                                    onZoomPan(1f, 0f, 0f)
                                } else {
                                    val vx = offset.x / maxOf(1f, size.width.toFloat())
                                    val vy = offset.y / maxOf(1f, size.height.toFloat())
                                    val uv = glRenderer.viewToImageUv(vx, vy)
                                    if (uv != null) {
                                        onZoomPan(2.5f, uv.first - 0.5f, uv.second - 0.5f)
                                    } else {
                                        onZoomPan(2.5f, 0f, 0f)
                                    }
                                }
                            },
                            onTap = { offset ->
                                val vx = offset.x / maxOf(1f, size.width.toFloat())
                                val vy = offset.y / maxOf(1f, size.height.toFloat())
                                glRenderer.viewToImageUv(vx, vy)?.let { (nx, ny) ->
                                    onTapFocus(nx, ny, false)
                                }
                            },
                            onLongPress = { offset ->
                                val vx = offset.x / maxOf(1f, size.width.toFloat())
                                val vy = offset.y / maxOf(1f, size.height.toFloat())
                                glRenderer.viewToImageUv(vx, vy)?.let { (nx, ny) ->
                                    onTapFocus(nx, ny, true)
                                }
                            }
                        )
                    }
            )

            // Focus Reticle Overlay (tracks zoom & pan!)
            Canvas(modifier = Modifier.fillMaxSize()) {
                // Reference zoom/pan so Canvas redraws on zoom/pan changes
                @Suppress("UNUSED_VARIABLE")
                val zSync = zoom + panX + panY
                state.focusPoints.forEachIndexed { idx, pt ->
                    glRenderer.imageUvToView(pt.x, pt.y)?.let { (vx, vy) ->
                        val cx = vx * size.width
                        val cy = vy * size.height
                        val color = if (idx == 0) Color(0xFF22C55E) else Color(0xFF38BDF8)
                        drawCircle(color = color, radius = 22f, center = Offset(cx, cy), style = Stroke(width = 2.6f))
                        drawLine(color, Offset(cx - 30f, cy), Offset(cx + 30f, cy), strokeWidth = 1.6f)
                        drawLine(color, Offset(cx, cy - 30f), Offset(cx, cy + 30f), strokeWidth = 1.6f)
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("BeamPro Studio", color = cs.onBackground, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                Spacer(Modifier.height(6.dp))
                Text("Tap Open to load a Beam Pro 3D SBS photo", color = cs.onSurfaceVariant, fontSize = 13.sp)
                Spacer(Modifier.height(14.dp))
                FilledTonalButton(onClick = onPickPhoto) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Open SBS Photo")
                }
            }
        }

        // Minimal Floating Top Overlay (Open + Compare + Save + Settings) — leaves full preview visible!
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(pillBg)
                    .clickable(onClick = onPickPhoto)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.PhotoLibrary, contentDescription = "Open", tint = cs.onSurface, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (state.photoName.isEmpty()) "Open" else state.photoName,
                    color = cs.onSurface,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp)
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (state.photoUri != null) {
                    // Quick cycle Compare button: Final -> Split -> Original -> Depth -> Final
                    val nextMode = when (state.viewMode) {
                        ViewMode.FINAL -> ViewMode.SPLIT
                        ViewMode.SPLIT -> ViewMode.ORIGINAL
                        ViewMode.ORIGINAL -> ViewMode.DEPTH
                        else -> ViewMode.FINAL
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(pillBg)
                            .clickable { onViewMode(nextMode) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Compare, contentDescription = "View", tint = cs.onSurface, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(state.viewMode.label, color = cs.onSurface, fontSize = 11.sp)
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(cs.primary.copy(alpha = 0.92f))
                            .clickable(enabled = !state.isLoading && !state.isExporting, onClick = onOpenExport)
                            .padding(horizontal = 11.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Save, contentDescription = "Save", tint = cs.onPrimary, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Save", color = cs.onPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(pillBg)
                        .clickable(onClick = onOpenSettings)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings", tint = cs.onSurface, modifier = Modifier.size(16.dp))
                }
            }
        }

        // Subtle Bottom-Left Lens/Status Pill (with live spinning indicator during updates!)
        if (state.photoUri != null && !state.isLoading && !state.isExporting) {
            val pillText = if (state.isUpdating && !state.updatingLabel.isNullOrEmpty()) {
                state.updatingLabel
            } else {
                state.lastExportMessage ?: if (state.physicalOptics) {
                    String.format("%.0fmm f/%.1f · %.1fpx · %s", state.focalMm, state.fStop, state.activeMaxBlurPx, state.colorProfile.label)
                } else {
                    String.format("Manual %.1fpx · %s", state.manualBlurPx, state.colorProfile.label)
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(pillBg)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                if (state.isUpdating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(11.dp),
                        strokeWidth = 1.8.dp,
                        color = cs.primary,
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    text = pillText,
                    color = when {
                        state.isUpdating -> cs.primary
                        state.lastExportMessage != null -> successGreen
                        else -> cs.onSurface
                    },
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Zoom Reset Pill (bottom-right, visible when zoomed in!)
        if (state.photoUri != null && zoom > 1.05f) {
            Text(
                text = String.format("%.1fx · Reset", zoom),
                color = cs.onSurface,
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(cs.surfaceContainerHighest.copy(alpha = 0.88f))
                    .clickable { onZoomPan(1f, 0f, 0f) }
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }

        if (state.isLoading || state.isExporting) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(cs.surface.copy(alpha = 0.92f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 18.dp, vertical = 12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(if (state.isExporting) "Saving full-res..." else "Processing stereo...", color = cs.onSurface, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun ControlsPanel(
    state: StudioUiState,
    activeTab: SimpleTab,
    showAdvanced: Boolean,
    onSelectTab: (SimpleTab) -> Unit,
    onToggleAdvanced: () -> Unit,
    onLensPreset: (LensPreset) -> Unit,
    onPhysicalOptics: (Boolean) -> Unit,
    onFStop: (Float) -> Unit,
    onManualBlur: (Float) -> Unit,
    onBokehStyle: (BokehStyle) -> Unit,
    onFocusBand: (Float) -> Unit,
    onHighlightPop: (Float) -> Unit,
    onSubjectPop: (Float) -> Unit,
    onDepthMode: (DepthMode) -> Unit,
    onColorProfile: (ColorProfile) -> Unit,
    onHdrStrength: (Float) -> Unit,
    onMicroContrast: (Float) -> Unit,
    onVibrance: (Float) -> Unit,
    modifier: Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Column(modifier = modifier) {
        // Compact Header: [Lens] [Look] .......... [Tune ▾]
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SimpleTab.entries.forEach { tab ->
                    val sel = activeTab == tab
                    Text(
                        text = tab.label,
                        color = if (sel) cs.onSurface else cs.onSurfaceVariant,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (sel) cs.surfaceContainerHighest else Color.Transparent)
                            .clickable { onSelectTab(tab) }
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onToggleAdvanced)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(if (showAdvanced) "Less" else "Tune", color = cs.onSurfaceVariant, fontSize = 12.sp)
                Icon(
                    imageVector = if (showAdvanced) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                    contentDescription = null,
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Spacer(Modifier.height(4.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            when (activeTab) {
                SimpleTab.LENS -> {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        LensPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = state.physicalOptics && state.lensPreset == preset,
                                onClick = { onLensPreset(preset) },
                                label = { Text(preset.label, fontSize = 11.sp) },
                                modifier = Modifier.height(30.dp)
                            )
                        }
                    }

                    if (state.physicalOptics) {
                        CompactSlider("Aperture", String.format("f/%.1f", state.fStop), state.fStop, 0.8f..8.0f, onFStop)
                    } else {
                        CompactSlider("Manual Blur", String.format("%.1f px", state.manualBlurPx), state.manualBlurPx, 0f..24f, onManualBlur)
                    }

                    AnimatedVisibility(visible = showAdvanced) {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Physical 50mm Optics", color = cs.onSurface, fontSize = 12.sp)
                                Switch(checked = state.physicalOptics, onCheckedChange = onPhysicalOptics)
                            }
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                BokehStyle.entries.forEach { st ->
                                    FilterChip(
                                        selected = state.bokehStyle == st,
                                        onClick = { onBokehStyle(st) },
                                        label = { Text(st.label, fontSize = 11.sp) },
                                        modifier = Modifier.height(28.dp)
                                    )
                                }
                            }
                            CompactSlider("Focus Band", String.format("%.2f", state.focusBandFrac), state.focusBandFrac, 0.01f..0.25f, onFocusBand)
                            CompactSlider("Highlight Pop", String.format("%.2f", state.highlightPop), state.highlightPop, 0f..2.5f, onHighlightPop)
                            CompactSlider("Subject Pop", String.format("%.2f", state.subjectPop), state.subjectPop, 0f..0.20f, onSubjectPop)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                DepthMode.entries.forEach { dm ->
                                    FilterChip(
                                        selected = state.depthMode == dm,
                                        onClick = { onDepthMode(dm) },
                                        label = { Text(dm.label, fontSize = 11.sp) },
                                        modifier = Modifier.height(28.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                SimpleTab.LOOK -> {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ColorProfile.entries.forEach { prof ->
                            FilterChip(
                                selected = state.colorProfile == prof,
                                onClick = { onColorProfile(prof) },
                                label = { Text(prof.label, fontSize = 11.sp) },
                                modifier = Modifier.height(30.dp)
                            )
                        }
                    }

                    CompactSlider("Tone Recovery", String.format("%.0f%%", state.hdrStrength * 100f), state.hdrStrength, 0f..1f, onHdrStrength)

                    AnimatedVisibility(visible = showAdvanced) {
                        Column {
                            CompactSlider("Contrast", String.format("%.2f", state.microContrast), state.microContrast, 0f..0.30f, onMicroContrast)
                            CompactSlider("Vibrance", String.format("%.2f", state.vibrance), state.vibrance, 0f..0.35f, onVibrance)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactSlider(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        val cs = MaterialTheme.colorScheme
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(title, color = cs.onSurface, fontSize = 11.sp)
            Text(valueText, color = cs.onSurfaceVariant, fontSize = 11.sp)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.height(28.dp)
        )
    }
}
