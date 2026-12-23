package com.beampro.studio.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.beampro.studio.engine.StereoPipelineRepository
import com.beampro.studio.gl.BokehGlRenderer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val repo = StereoPipelineRepository(application)
    private val settingsStore = SettingsStore(application)
    val glRenderer = BokehGlRenderer()

    private val _uiState = MutableStateFlow(buildInitialState(settingsStore.load()))
    val uiState: StateFlow<StudioUiState> = _uiState.asStateFlow()

    private var toneJob: Job? = null
    private var gpuPulseJob: Job? = null
    private var toneSeq: Int = 0

    private fun buildInitialState(s: AppSettings): StudioUiState = StudioUiState(
        depthMode = s.defaultDepthMode,
        lensPreset = s.defaultLensPreset,
        focalMm = s.defaultLensPreset.focalMm,
        fStop = s.defaultLensPreset.fStop,
        bokehStyle = s.defaultBokehStyle,
        colorProfile = s.defaultColorProfile,
        hdrStrength = s.defaultColorProfile.defaultHdr,
        microContrast = s.defaultColorProfile.defaultContrast,
        vibrance = s.defaultColorProfile.defaultVibrance,
        settings = s,
    )

    fun updateSettings(newSettings: AppSettings) {
        settingsStore.save(newSettings)
        _uiState.update { cur ->
            if (cur.photoUri == null) {
                cur.copy(
                    depthMode = newSettings.defaultDepthMode,
                    lensPreset = newSettings.defaultLensPreset,
                    focalMm = newSettings.defaultLensPreset.focalMm,
                    fStop = newSettings.defaultLensPreset.fStop,
                    bokehStyle = newSettings.defaultBokehStyle,
                    colorProfile = newSettings.defaultColorProfile,
                    hdrStrength = newSettings.defaultColorProfile.defaultHdr,
                    microContrast = newSettings.defaultColorProfile.defaultContrast,
                    vibrance = newSettings.defaultColorProfile.defaultVibrance,
                    settings = newSettings,
                )
            } else {
                cur.copy(settings = newSettings)
            }
        }
    }

    fun openPhoto(uri: Uri) {
        val name = repo.queryDisplayName(uri)
        _uiState.update {
            it.copy(
                photoUri = uri,
                photoName = name,
                isLoading = true,
                statusText = "Rectifying, SGBM + DA2-Small & Stereo Fusion...",
                lastExportMessage = null,
            )
        }
        viewModelScope.launch {
            try {
                val cur = _uiState.value
                val res = repo.loadPhoto(
                    uri = uri,
                    useAiDepth = cur.depthMode == DepthMode.SGBM_DA2,
                    profileId = cur.colorProfile.nativeId,
                    hdrStrength = cur.hdrStrength,
                    microContrast = cur.microContrast,
                    vibrance = cur.vibrance,
                    previewWidth = cur.settings.previewResolution.widthPx,
                )
                glRenderer.updateTextures(res.previewW, res.previewH, res.origRgba, res.polishedRgba, res.dispRg8)

                val focusPts = listOf(FocusPoint(0.5f, 0.5f))
                val updated = _uiState.value.copy(
                    imageWidth = res.previewW,
                    imageHeight = res.previewH,
                    isLoading = false,
                    da2Available = res.da2Used,
                    focusPoints = focusPts,
                    statusText = String.format("Loaded in %.2fs (%dx%d -> %dx%d) · Tap to focus", res.loadTimeSec, res.fullW, res.fullH, res.previewW, res.previewH),
                    textureVersion = _uiState.value.textureVersion + 1,
                )
                pushRenderParams(updated, res.dispMin, res.dispRange, res.dispP02, res.dispP98)
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(isLoading = false, statusText = "Load failed: ${e.message}")
                }
            }
        }
    }

    fun setFocusPoint(nx: Float, ny: Float, addSecond: Boolean) {
        val s = _uiState.value
        if (s.imageWidth <= 0 || s.isLoading) return
        val pt = FocusPoint(nx.coerceIn(0.02f, 0.98f), ny.coerceIn(0.02f, 0.98f))
        val newPts = if (addSecond && s.focusPoints.isNotEmpty()) {
            listOf(s.focusPoints.first(), pt)
        } else {
            listOf(pt)
        }
        val next = s.copy(focusPoints = newPts)
        pushRenderParams(next, s.renderParams.dispMin, s.renderParams.dispRange, s.renderParams.dispP02, s.renderParams.dispP98)
    }

    fun setViewMode(mode: ViewMode) {
        val next = _uiState.value.copy(viewMode = mode)
        syncParamsImmediate(next)
    }

    fun setDepthMode(mode: DepthMode) {
        val s = _uiState.value
        if (s.depthMode == mode) return
        _uiState.update { it.copy(depthMode = mode) }
        if (s.imageWidth <= 0) return
        viewModelScope.launch {
            _uiState.update { it.copy(isUpdating = true, updatingLabel = "Updating depth...") }
            try {
                val useAi = mode == DepthMode.SGBM_DA2 && _uiState.value.da2Available
                val meta = repo.refreshDepthBuffers(useAi)
                val bufs = repo.getBuffers() ?: return@launch
                glRenderer.updateTextures(s.imageWidth, s.imageHeight, bufs.first, bufs.second, bufs.third)
                val next = _uiState.value.copy(
                    textureVersion = _uiState.value.textureVersion + 1,
                    isUpdating = false,
                    updatingLabel = null,
                )
                pushRenderParams(next, meta[0], meta[1], meta[2], meta[3])
            } finally {
                _uiState.update { it.copy(isUpdating = false, updatingLabel = null) }
            }
        }
    }

    fun setLensPreset(preset: LensPreset) {
        val next = _uiState.value.copy(
            lensPreset = preset,
            focalMm = preset.focalMm,
            fStop = preset.fStop,
            physicalOptics = true,
        )
        syncParamsImmediate(next)
        triggerGpuRenderPulse("Rendering ${preset.label}...")
    }

    fun setPhysicalOptics(enabled: Boolean) {
        syncParamsImmediate(_uiState.value.copy(physicalOptics = enabled))
    }

    fun setFStop(fStop: Float) {
        syncParamsImmediate(_uiState.value.copy(fStop = fStop))
    }

    fun setManualBlur(px: Float) {
        syncParamsImmediate(_uiState.value.copy(manualBlurPx = px))
    }

    fun setBokehStyle(style: BokehStyle) {
        syncParamsImmediate(_uiState.value.copy(bokehStyle = style))
        triggerGpuRenderPulse("Rendering ${style.label}...")
    }

    private fun triggerGpuRenderPulse(label: String) {
        if (_uiState.value.imageWidth <= 0 || _uiState.value.isLoading) return
        gpuPulseJob?.cancel()
        gpuPulseJob = viewModelScope.launch {
            _uiState.update { it.copy(isUpdating = true, updatingLabel = label) }
            delay(280)
            _uiState.update {
                if (it.updatingLabel == label) it.copy(isUpdating = false, updatingLabel = null) else it
            }
        }
    }

    fun setFocusBand(frac: Float) {
        val s = _uiState.value
        pushRenderParams(s.copy(focusBandFrac = frac), s.renderParams.dispMin, s.renderParams.dispRange, s.renderParams.dispP02, s.renderParams.dispP98)
    }

    fun setHighlightPop(pop: Float) {
        syncParamsImmediate(_uiState.value.copy(highlightPop = pop))
    }

    fun setSubjectPop(pop: Float) {
        syncParamsImmediate(_uiState.value.copy(subjectPop = pop))
    }

    fun setColorProfile(profile: ColorProfile) {
        _uiState.update {
            it.copy(
                colorProfile = profile,
                hdrStrength = profile.defaultHdr,
                microContrast = profile.defaultContrast,
                vibrance = profile.defaultVibrance,
            )
        }
        scheduleToneUpdate()
    }

    fun setHdrStrength(v: Float) {
        _uiState.update { it.copy(hdrStrength = v) }
        scheduleToneUpdate()
    }

    fun setMicroContrast(v: Float) {
        _uiState.update { it.copy(microContrast = v) }
        scheduleToneUpdate()
    }

    fun setVibrance(v: Float) {
        _uiState.update { it.copy(vibrance = v) }
        scheduleToneUpdate()
    }

    private fun scheduleToneUpdate() {
        val s = _uiState.value
        if (s.imageWidth <= 0 || s.isLoading) return
        toneJob?.cancel()
        val seq = ++toneSeq
        toneJob = viewModelScope.launch {
            _uiState.update { it.copy(isUpdating = true, updatingLabel = "Updating look...") }
            try {
                delay(80)
                val cur = _uiState.value
                val useAi = cur.depthMode == DepthMode.SGBM_DA2 && cur.da2Available
                val meta = repo.updateToneAndBuffers(useAi, cur.colorProfile.nativeId, cur.hdrStrength, cur.microContrast, cur.vibrance)
                val bufs = repo.getBuffers() ?: return@launch
                glRenderer.updateTextures(cur.imageWidth, cur.imageHeight, bufs.first, bufs.second, bufs.third)
                val next = cur.copy(
                    textureVersion = cur.textureVersion + 1,
                    isUpdating = false,
                    updatingLabel = null,
                )
                pushRenderParams(next, meta[0], meta[1], meta[2], meta[3])
            } finally {
                if (toneSeq == seq) {
                    _uiState.update { it.copy(isUpdating = false, updatingLabel = null) }
                }
            }
        }
    }

    private fun syncParamsImmediate(next: StudioUiState) {
        val rp = next.renderParams
        pushRenderParams(next, rp.dispMin, rp.dispRange, rp.dispP02, rp.dispP98)
    }

    private fun pushRenderParams(state: StudioUiState, dispMin: Float, dispRange: Float, dispP02: Float, dispP98: Float) {
        val useAi = state.depthMode == DepthMode.SGBM_DA2 && state.da2Available
        val fVals = if (state.imageWidth > 0) {
            state.focusPoints.map { repo.sampleFocusDisparity(useAi, it.x, it.y) }
        } else {
            listOf(10f)
        }
        val dSpan = maxOf(8f, dispP98 - dispP02)
        val band = state.focusBandFrac * dSpan
        val fLo = (fVals.minOrNull() ?: dispP02) - band
        val fHi = (fVals.maxOrNull() ?: dispP02) + band

        val maxBlurEst = if (state.physicalOptics) {
            val kOpt = (state.focalMm / maxOf(0.6f, state.fStop)) / 100f
            val bgMax = maxOf(0f, fLo - dispP02)
            val fgMax = maxOf(0f, dispP98 - fHi)
            maxOf(kOpt * bgMax, kOpt * fgMax)
        } else {
            state.manualBlurPx
        }

        val rp = RenderParams(
            viewMode = state.viewMode.shaderId,
            physicalMode = state.physicalOptics,
            focalMm = state.focalMm,
            fStop = state.fStop,
            manualBlurPx = state.manualBlurPx,
            bokehStyle = state.bokehStyle.shaderId,
            focusLo = fLo,
            focusHi = fHi,
            dispMin = dispMin,
            dispRange = maxOf(1e-3f, dispRange),
            dispP02 = dispP02,
            dispP98 = dispP98,
            highlightPop = state.highlightPop,
            subjectPop = state.subjectPop,
            splitPos = 0.5f,
        )
        glRenderer.updateParams(rp)
        _uiState.value = state.copy(renderParams = rp, activeMaxBlurPx = maxBlurEst)
    }

    fun export(kind: ExportKind) {
        val s = _uiState.value
        if (s.photoUri == null || s.isExporting || s.isLoading) return
        _uiState.update { it.copy(isExporting = true, statusText = "Exporting ${kind.label}...", lastExportMessage = null) }
        viewModelScope.launch {
            val t0 = System.nanoTime()
            try {
                val savedName = repo.exportFullRes(
                    baseName = s.photoName,
                    kind = kind,
                    useAiDepth = s.depthMode == DepthMode.SGBM_DA2 && s.da2Available,
                    profileId = s.colorProfile.nativeId,
                    hdrStrength = s.hdrStrength,
                    microContrast = s.microContrast,
                    vibrance = s.vibrance,
                    focusPoints = s.focusPoints,
                    focusBandFrac = s.focusBandFrac,
                    baseRenderParams = s.renderParams,
                    jpegQuality = s.settings.jpegQuality,
                    preserveExif = s.settings.preserveExif,
                )
                val dt = (System.nanoTime() - t0) / 1e9f
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        statusText = String.format("Saved %s in %.1fs", savedName, dt),
                        lastExportMessage = "Saved to Pictures/BeamProStudio/$savedName",
                    )
                }
            } catch (e: Throwable) {
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        statusText = "Export failed: ${e.message}",
                        lastExportMessage = "Export failed: ${e.message}",
                    )
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        repo.release()
    }
}
