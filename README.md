<div align="center">

<img src="assets/brand/pmp_logo_2048.png" alt="Project Media Pro" width="96" />

# Project Media Pro

**A free, 100% offline-first native Android video editor with on-device AI cutout, 2.5D depth parallax, neural voice denoising, vocal isolation, synced lyrics, native C++17 DSP/ink engines, and OpenGL ES 3.0 shaders.**  
No cloud uploads. No subscriptions. No watermarks. No telemetry.

[![License: GPL v3](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)
[![Android 8–16](https://img.shields.io/badge/Android-8.0--16%20(API%2026--36)-3DDC84?logo=android&logoColor=white)](app/build.gradle.kts)
[![Kotlin + Compose](https://img.shields.io/badge/Kotlin%20%2B%20Compose-1.9.24-7F52FF?logo=kotlin&logoColor=white)](app/build.gradle.kts)
[![100% Offline](https://img.shields.io/badge/Network-100%25%20Offline--First-10B981)](PRIVACY_POLICY.md)

[Live Landing Site](https://kxzyte01-cloud.github.io/Project-Media-Pro/) · [Download APK (Releases)](https://github.com/kxzyte01-cloud/Project-Media-Pro/releases) · [Design System](DESIGN.md) · [Architecture](docs/ARCHITECTURE.md) · [Security Policy](SECURITY.md) · [Privacy Policy](PRIVACY_POLICY.md)

</div>

---

## Why Project Media Pro?

Most mobile video editors lock auto-captions, subject cutout, and voice denoising behind cloud subscriptions and struggle on budget hardware. **Project Media Pro** runs everything locally on your device:

- **100% Local Processing:** Video decoding, AI subject cutout, monocular depth estimation, neural voice denoising, vocal separation, speech recognition, lyric alignment, OpenGL ES 3.0 shaders, and Media3 hardware export all run locally—even in Airplane Mode.
- **Engineered for 4 GB RAM Android Phones:** A 3-tier `DeviceMemoryBudget` (`LOW` / `MID` / `HIGH`) scales AI thread counts, chunked ONNX inference, and GPU shader resolution automatically on `arm64-v8a` devices.
- **Deterministic Preview = Export:** Live playback and final Media3 export share the same microsecond clock, layout math, `AudioDspChain`, and GPU shader stack—what you see in the editor is what you get in the exported MP4.
- **Free & Open Source Forever:** Licensed under [GNU GPL v3.0](LICENSE) with zero ads, zero analytics, and zero watermarks.

---

## Key Features

### Multi-Track Video & Audio Editor
- Center-locked multi-track timeline with a categorized dark-studio toolbar (`Cut`, `FX`, `Frame`, `Audio`, `Studio`), trim, split, duplicate, freeze-frame, PNG snapshots, PiP overlays, stackable shape masks, keyframe animation with **draggable Bézier curves**, multi-range batch export, and microsecond-precision speed ramps.
- **27 Active Clip & GL Transitions (+ None):** Fade Black/White, Zoom In/Out, Whip Left/Right, Slide Up/Down, Spin CW/CCW, Flash Zoom, Dream Blur, Glitch Whip, optical-flow **Morph Cut**, Luma Burn, Swirl Twist, Ripple Wave, Pixel Mosaic, Prism Split, plus 8 GL transition modes (`Radial Wipe`, `Circle Iris`, `Diamond Grid`, `Doorway Split`, `Barrel Warp`, `Glitch Slices`, `Kaleido Spin`, `Hex Dissolve`).
- **Creative Vector & Drawing Tools:** Morphing vector shapes (`androidx.graphics:graphics-shapes`) and **Smooth Brush / Ink Strokes** (Marker, Calligraphy, Highlighter, Neon Glow) with arc-length draw-on animation and exact preview/export parity.
- **Universal Templates & Custom Fonts:** Save any project as a reusable template preserving video slots, optional replaceable overlays/audio, `newsOverlays`, and auto-extracted `{{variable}}` tokens. Export/import hardened `.pmptemplate.zip` packs offline, and import custom `.ttf` / `.otf` fonts for both captions and text overlays.

### On-Device Offline AI Vision & Audio (Opt-In, SHA-256 Pinned)
- **Offline AI Auto Cutout (`U-2-Netp`, ~4.5 MB, Apache-2.0):** Remove backgrounds without a green screen via `AutoCutoutGlEffect` using the native `libonnxruntime.so` C API v17.
- **Offline Depth Blur & 2.5D Parallax (`Depth Anything V2 Small`, ~95 MB, Apache-2.0):** Monocular depth estimation powering cinematic depth-of-field bokeh and smooth 2.5D camera parallax via `DepthBlurGlEffect`.
- **Real-Time Neural Voice Denoise (`GTCRN`, ~0.5 MB):** 16 kHz neural speech denoiser wired identically into both live preview and Media3 export alongside the C++17 Wiener denoiser.
- **Offline Vocal Isolation:** Separates vocals on-device using **Spleeter 2-Stem (FP16, ~34 MB)** or **UVR MDX-Net 9482 (~28 MB)** with overlapped chunk crossfading, reflection edge padding, and gain compensation.
- **3 Offline ASR Engines (`sherpa-onnx v2.0.2`):**
  - **SenseVoice Small Int8 (~156 MB, Apache-2.0):** Fast lightweight multilingual speech & lyrics for EN, ZH, JA, KO, and Cantonese with automatic punctuation.
  - **Parakeet TDT 0.6B v2 Int8 (~460 MB, CC-BY-4.0):** Highest-accuracy offline English speech & lyrics transcription with streaming extraction progress.
  - **Omnilingual 300M CTC (~279 MB, Apache-2.0):** Offline multilingual recognition covering 1,600+ languages.
  - **Silero VAD (~0.6 MB) + Forced Alignment:** Instrumental solo masking, automatic silence cutting (with Morph Cut seams), and word-locked lyric sync from pasted scripts.
- **Caption & Lyric Import:** Instant `.lrc` (including enhanced `<mm:ss.xx>` word-level timestamps) and `.srt` import, plus `±50 ms` / `±0.5 s` live sync nudging.

### Native C++17 / JNI Engines (`libmediapro_whisper.so`)
All native engines compile with `-O3` and 16 KB (`0x4000`) ELF page alignment for Android 15/16 compatibility:
- **Offline Spectral Voice Denoising:** Self-contained C++17 Ephraim-Malah / Wiener adaptive minimum-statistics denoiser wired into both preview and export `AudioDspChain`.
- **Pitch-Preserving Speed & Pitch Shift:** 75%-overlap phase-locked STFT formant-preserving pitch shifter powering `Clip.preservePitch` and independent semitone shifting.
- **Smooth Brush / Ink Stroke Modeling:** Spring-mass + time-weighted `WobbleSmoother` physics engine with an identical pure-JVM fallback for unit tests.

### Kinetic & 3D Lyric Engines, GPU Shaders & News Studio
- **47 Kinetic & 3D Lyric Styles + Custom Motion Packs:** Curved-path motion lyrics, editable `motion.json` colors, 3-phase lyric presets, and art-directed/3D rigs (Sing Scroll, Code IDE follow-cam, duotone cutouts, editorial collage, cassette J-cards, split-flap boards, analog tape reels, vinyl turntables, matte windows, and fisheye rain domes).
- **OpenGL ES 3.0 Shaders:** `.cube` 3D LUT import & grading (plus bundled CC0 LUT pack), animated 35mm film grain, cinema halation, comic/risograph halftone, periodic flow-noise, **Pro Chroma Key**, selective color, CRT & slit-scan, **4-point CornerPin** perspective warp, **Raindrop Glass Refraction**, highlight bloom/glow, directional motion blur, and **Morph Cut** seam blending.
- **Broadcast News Studio:** Lower-thirds, stat cards, live clocks, callout annotators, scrolling tickers, and **4 one-tap Broadcast Packages** (`Breaking Desk`, `Prime Studio`, `Markets Data`, `Investigative`) stamped in a single undoable step.

---

## Privacy & Security

Project Media Pro collects **zero user data**:
- `android:usesCleartextTraffic="false"` app-wide, enforced by automated CI network-client auditing (`scripts/check_network_clients.py`).
- `android:allowBackup="false"` with explicit Android 12+ cloud/D2D exclusion rules (`data_extraction_rules.xml`).
- Untrusted `.pmptemplate.zip` imports enforce ZIP-slip canonical-path validation, entry/size caps, strict media extension allowlists, and strip external `customFontPath` and local `imageUri`/`logoUri` fields.
- Atomic project persistence via `AtomicFileStore` with `schemaVersion = 1` backward compatibility.
- The **only** optional network activity is downloading user-selected offline ML models over HTTPS in **Settings**, verified against **pinned 64-hex SHA-256 digests** with fail-closed staging cleanup before installation.

See [`SECURITY.md`](SECURITY.md) and [`PRIVACY_POLICY.md`](PRIVACY_POLICY.md) for full details.

---

## Architecture & Tech Stack

| Layer | Implementation |
| :--- | :--- |
| **Modules** | `:app`, `:core:model`, `:core:designsystem` |
| **Language & UI** | Kotlin `1.9.24`, Jetpack Compose (`BOM 2024.06.00`, Material 3), `StateFlow`, `MotionTokens.kt` |
| **Media & Export** | AndroidX Media3 `1.4.1` (`ExoPlayer`, `Transformer`, `OverlayEffect`), OpenGL ES 3.0 |
| **Native Offline ML & DSP** | `sherpa-onnx v2.0.2` + ONNX Runtime C API v17 (`arm64-v8a`) + C++17 JNI (`libmediapro_whisper.so`) |
| **Android Targets** | `minSdk = 26` (Android 8.0) → `compileSdk / targetSdk = 36` (Android 16) |
| **Binary Packaging** | Uncompressed 16 KB (`0x4000`) ELF page-aligned `.so` libraries + R8 release minification |
| **Build Toolchain** | AGP `8.9.1`, Gradle `8.11.1`, JDK `17` |

---

## Building from Source

Native ML dependencies (`sherpa-onnx v2.0.2` and ONNX Runtime for `arm64-v8a`) are fetched via a pinned bootstrap script prior to building:

```bash
git clone -b Project-Media-Pro---Application-Code https://github.com/kxzyte01-cloud/Project-Media-Pro.git
cd Project-Media-Pro
bash scripts/fetch_native_deps.sh
./gradlew assembleDebug
```

---

## License

Project Media Pro is licensed under the **GNU General Public License v3.0**. See [`LICENSE`](LICENSE) for full terms.
