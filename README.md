# BeamPro Studio

An Android computational photography app built specifically for **XREAL Beam Pro** synchronized 3D side-by-side (SBS) photos (`7680×2880` JPEG = `2 × 3840×2880`, 50 mm stereo baseline, ~18 mm full-frame equivalent).

BeamPro Studio rectifies and fuses both stereo views into a cleaner, higher-detail 2D photograph with physically based thin-lens optical bokeh, log-luminance tone mapping, and full-resolution GPU export.

## Features

- **Stereo Rectification & Metric Depth (`C++20` + OpenCV 4.12 + ONNX Runtime)**
  - ORB + RANSAC + IRLS 3-DOF fine rectification and LUT exposure/color alignment between left and right cameras.
  - Bidirectional `StereoSGBM` with left-right consistency (LRC) check and background-favoring hole fill.
  - Confidence-weighted RGB-guided residual fusion combining metric stereo disparity with **Depth Anything V2 Small (FP16)** for crisp foreground boundaries.
- **Occlusion-Aware Stereo Fusion & Tone Engine**
  - 4-level Laplacian pyramid occlusion-aware stereo fusion + lateral chromatic aberration cleanup.
  - Log-luminance guided tone & color engine with black-anchored shadow lift, smooth highlight roll-off, chroma-preserving luminance scaling, and skin-tone-protected vibrance (`Natural`, `Original`, `Warm Film`, `Crisp`, `Night`).
- **Real-Time OpenGL ES 3.0 Optical Bokeh**
  - Physically scaled thin-lens bokeh calibrated to the Beam Pro's 50 mm baseline (`18mm f/2.8`, `18mm f/1.8`, `18mm f/0.8`, plus continuous aperture `f/0.8–f/8.0` and manual blur mode).
  - Three bokeh aperture profiles: `Creamy Natural`, `Classic Circular`, and `7-Blade Prime`.
  - Tap-to-focus, long-press for dual-point focus depth range, and full-viewport pinch-to-zoom (`1×–6×`) with pan and double-tap zoom.
- **Beam Pro-Friendly UX**
  - Built-in **Left-Eye 3D SBS Photo Browser** using `BitmapRegionDecoder` to preview only the left eye (no center-seam crop) with auto-filtering for 3D SBS photos.
  - Adaptive Portrait & Landscape layouts, Light / Dark / System UI theme, and configurable live preview resolution (`1280×960`, `1920×1440`, `2560×1920`).
- **Full-Resolution Export (`3840×2880` / `7680×2880`)**
  - **2D Pro JPEG (`3840×2880`)** rendered via headless EGL14 2×2 tiled GPU pipeline matching the live preview.
  - **Google Portrait (GDepth XMP)** with embedded depth metadata.
  - **Enhanced 3D SBS (`7680×2880`)** with stereo color matching and tone enhancement.
  - Configurable JPEG quality (`80–100%`) and original EXIF metadata preservation.

## Project Structure

```text
app/src/main/
├── cpp/
│   ├── CMakeLists.txt
│   └── stereo_engine.cpp           # Rectification, SGBM, DA2 fusion, Laplacian fusion, Tone engine
├── java/com/beampro/studio/
│   ├── MainActivity.kt             # Edge-to-edge theming & navigation (Studio / Gallery / Settings)
│   ├── engine/
│   │   ├── NativeStereoEngine.kt   # JNI bridge to libbeampro_stereo.so
│   │   ├── DepthAnythingRunner.kt  # ONNX Runtime runner for Depth Anything V2 Small FP16
│   │   ├── GDepthWriter.kt         # Google GDepth XMP injector
│   │   └── StereoPipelineRepository.kt
│   ├── gl/
│   │   ├── BokehShaders.kt         # OpenGL ES 3.0 thin-lens bokeh & visualization shaders
│   │   ├── BokehGlRenderer.kt      # Live GLSurfaceView renderer with full-viewport zoom/pan
│   │   └── OffscreenBokehExporter.kt # Headless EGL14 2x2 tiled full-res GPU exporter
│   └── ui/
│       ├── AppSettings.kt          # SharedPreferences-backed settings store
│       ├── SbsGalleryScreen.kt     # Left-eye BitmapRegionDecoder 3D SBS photo browser
│       ├── SettingsScreen.kt       # Theme, preview resolution, defaults & export settings
│       ├── StudioModels.kt
│       ├── StudioScreen.kt         # Adaptive portrait/landscape studio editor
│       └── StudioViewModel.kt
└── assets/
    └── depth_anything_v2_small_fp16.onnx  # Download separately (see below)
```

## Building from Source

### Prerequisites
- Android Studio (JDK 17+ / JBR 21)
- Android SDK `35`, NDK `26.3.11579264`, CMake `3.22.1`

### 1. Download the Depth Anything V2 ONNX Model
The 47.3 MB ONNX model is excluded from Git to keep the repository lightweight. Download `model_fp16.onnx` from Hugging Face (`onnx-community/depth-anything-v2-small`) and place it at `app/src/main/assets/depth_anything_v2_small_fp16.onnx`:

```bash
mkdir -p app/src/main/assets
curl -L -o app/src/main/assets/depth_anything_v2_small_fp16.onnx \
  https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/main/onnx/model_fp16.onnx
```

*(If the model file is omitted, the app still builds and falls back automatically to `SGBM Only` depth mode.)*

### 2. Build Debug APK
```bash
./gradlew assembleDebug
```

### 3. Build Signed Release APK (Optional)
Create a `keystore.properties` file in the project root pointing to your Android signing keystore:
```properties
storeFile=keystore/your-release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=YOUR_KEY_ALIAS
keyPassword=YOUR_KEY_PASSWORD
```
Then run:
```bash
./gradlew assembleRelease
```

## Prebuilt APK
Download the latest signed APK from the [Releases](https://github.com/tianli/BeamProStudio/releases) page and install it directly on your XREAL Beam Pro.
