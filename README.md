<div align="center">

<img src="assets/brand/pmp_logo_2048.png" alt="Project Media Pro" width="96" />

# Project Media Pro

**A free, 100% offline-first native Android video editor with on-device vocal isolation, synced lyrics, and OpenGL ES shaders.**  
No cloud uploads. No subscriptions. No watermarks. No telemetry.

[![License: GPL v3](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)
[![Android 8–16](https://img.shields.io/badge/Android-8.0--16%20(API%2026--36)-3DDC84?logo=android&logoColor=white)](app/build.gradle.kts)
[![Kotlin + Compose](https://img.shields.io/badge/Kotlin%20%2B%20Compose-1.9.24-7F52FF?logo=kotlin&logoColor=white)](app/build.gradle.kts)
[![100% Offline](https://img.shields.io/badge/Network-100%25%20Offline--First-10B981)](PRIVACY_POLICY.md)

[Download APK (Releases)](https://github.com/kxzyte01-cloud/Project-Media-Pro/releases) · [Security Policy](SECURITY.md) · [Privacy Policy](PRIVACY_POLICY.md)

</div>

---

## Why Project Media Pro?

Most mobile video editors lock auto-captions behind subscriptions, upload your private footage to cloud servers, and struggle on budget hardware. **Project Media Pro** is built from the ground up to run entirely on your device:

- **100% Local Processing:** Video decoding, vocal separation, speech recognition, lyric alignment, OpenGL shaders, and Media3 hardware export all run locally on your phone—even in Airplane Mode.
- **Engineered for 4 GB RAM Android Phones:** Chunked ONNX inference, disk-spooled stereo extraction, and strict native memory lifecycles keep peak RAM bounded on entry-level `arm64-v8a` devices.
- **Deterministic Preview = Export:** Live playback and final Media3 export share the exact same clock, layout math, and renderer—what you see in the editor is what you get in the exported MP4.
- **Free & Open Source Forever:** Licensed under [GNU GPL v3.0](LICENSE) with zero ads, zero analytics, and zero watermarks.

---

## Key Features

### Multi-Track Video & Audio Editor
- Center-locked timeline with trim, split, duplicate, freeze-frame, snapshots, PiP overlays, chroma key, and microsecond-precision speed ramps.
- Built-in audio DSP chain: biquad EQ presets, muffled sweep envelopes, soft-knee limiter, automatic silence cutting, voiceover recording, and onset beat detection.
- Portable `.pmp.zip` project backups stored only where you choose.

### On-Device Auto-Captions & Vocal-Isolated Lyrics
- **Offline Vocal Isolation (Opt-In):** Separates vocals from dense music mixes on-device using **Spleeter 2-Stem (FP16)** or **UVR MDX-Net 9482** with overlapped chunk crossfading, reflection edge padding, gain compensation, and optional Studio Quality polarity-denoise / shift passes.
- **Two-Mode Offline AI:**
  - **Captions Mode:** Powered by `whisper.cpp v1.7.5` with streaming chunked decoding and anti-hallucination filtering.
  - **Lyrics Mode:** Powered by `sherpa-onnx` (Parakeet / SenseVoice / Omnilingual CTC), Silero-VAD instrumental solo masking, and forced word alignment.
- **Caption & Lyric Import:** Instant `.lrc` (including enhanced `<mm:ss.xx>` word-level timestamps) and `.srt` import, plus `±50 ms` / `±0.5 s` live sync nudging.

### 41 Kinetic & 3D Lyric Engines + Broadcast Graphics
- **41 Lyric & Caption Styles:** 20 kinetic studio templates + 21 art-directed and 3D rigs (Sing Scroll, Code IDE follow-cam, duotone cutouts, editorial collage, cassette J-cards, split-flap boards, analog tape reels, vinyl turntables, matte windows, and fisheye rain domes).
- **OpenGL ES Shaders & News Studio:** Color grading LUTs, beat-reactive FX, GPU optical-flow slow motion, refractive Raindrop Glass overlays, and animated broadcast lower-thirds / tickers.

---

## Privacy & Security

Project Media Pro collects **zero user data**:
- `android:usesCleartextTraffic="false"` app-wide and `ACCESS_NETWORK_STATE` stripped from the merged manifest.
- `android:allowBackup="false"` with explicit Android 12+ cloud/D2D exclusion rules.
- The **only** optional network activity is downloading user-selected offline ML models from Hugging Face in **Settings**—strictly over HTTPS with pinned **SHA-256** verification before installation.

See [`SECURITY.md`](SECURITY.md) and [`PRIVACY_POLICY.md`](PRIVACY_POLICY.md) for full details.

---

## Architecture & Tech Stack

| Layer | Implementation |
| :--- | :--- |
| **Modules** | `:app`, `:core:model`, `:core:designsystem` |
| **Language & UI** | Kotlin `1.9.24`, Jetpack Compose (`BOM 2024.06.00`, Material 3), `StateFlow` |
| **Media & Export** | AndroidX Media3 `1.4.1` (`ExoPlayer`, `Transformer`, `OverlayEffect`), OpenGL ES 3.0 |
| **Native Offline ML** | `whisper.cpp v1.7.5` + `sherpa-onnx v2.0.2` (`arm64-v8a`, ONNX Runtime `1.28.2`) |
| **Android Targets** | `minSdk = 26` (Android 8.0) → `compileSdk / targetSdk = 36` (Android 16) |
| **Binary Packaging** | Uncompressed 16 KB (`0x4000`) ELF page-aligned `.so` libraries + R8 release minification |
| **Build Toolchain** | AGP `8.9.1`, Gradle `8.11.1`, JDK `17` |

---

## Building from Source

Native ML dependencies (`whisper.cpp v1.7.5` and `sherpa-onnx v2.0.2` for `arm64-v8a`) are fetched via a pinned bootstrap script prior to building:

```bash
git clone -b Project-Media-Pro---Application-Code https://github.com/kxzyte01-cloud/Project-Media-Pro.git
cd Project-Media-Pro
bash scripts/fetch_native_deps.sh
./gradlew assembleDebug
```

> **Note:** Running `./gradlew assembleDebug` without running `scripts/fetch_native_deps.sh` first produces a stub APK without native Whisper transcription.

---

## License

Project Media Pro is licensed under the **GNU General Public License v3.0**. See [`LICENSE`](LICENSE) for full terms.
