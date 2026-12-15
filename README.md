<div align="center">

<img src="assets/brand/pmp_hero_banner.svg" alt="Project Media Pro — Air-Gapped Signal Forge" width="100%" />

<br />

### `// TRANSMISSION 03:12 AM — AIR-GAPPED SIGNAL FORGE`

**No cloud. No subscription. No telemetry. No permission to phone home.**  
*Just silicon, shaders, and raw frames bent to your will.*

![License: GPL v3](https://img.shields.io/badge/LICENSE-GPL--3.0-DC2626?style=for-the-badge)
![Platform: Android](https://img.shields.io/badge/HOST-ANDROID%208--16%20(API%2026--36)-0F172A?style=for-the-badge&logo=android&logoColor=38BDF8)
![Engine: Kotlin + Compose](https://img.shields.io/badge/CORE-KOTLIN%20%2B%20COMPOSE-1E293B?style=for-the-badge&logo=kotlin&logoColor=A855F7)
![Status: Air-Gapped](https://img.shields.io/badge/NETWORK-OFFLINE%20FIRST-059669?style=for-the-badge)

</div>

---

## 01 // WHAT WAS RECOVERED

Someone built a pocket-sized darkroom that refuses to ask a server for permission.

You feed it raw moving pictures and soundwaves. It pulls the audio apart on-device, isolates vocals and aligns every syllable without touching the internet, maps beats and speed ramps in microseconds, bends typography across 3D cameras and rain-soaked glass, and burns the final signal straight back to disk.

Everything happens locally. If you turn on Airplane Mode and walk into a bunker, **Unit PMP-01 doesn't even notice.**

---

## 02 // LIVE SUBSYSTEM TELEMETRY

<div align="center">
  <img src="assets/brand/pmp_feature_timeline.svg" alt="Multi-Track Timeline and Speed Ramps" width="100%" />
  <br /><br />
  <img src="assets/brand/pmp_feature_lyrics_ai.svg" alt="Two-Mode Offline Captions and Lyrics AI" width="100%" />
  <br /><br />
  <img src="assets/brand/pmp_feature_shaders.svg" alt="41 Kinetic Lyric Engines and OpenGL ES Shaders" width="100%" />
</div>

---

## 03 // SUBSYSTEM MANIFEST

| Subsystem | Codename | What It Actually Does |
| :--- | :--- | :--- |
| **Multi-Track Deck** | `TIMELINE_CORE` | Center-locked playhead, trim, split, copy, freeze-frame, snapshots, PiP overlays, chroma key, and microsecond-precision speed ramps. |
| **Typography Reactor** | `41_KINETIC_ENGINES` | **41 lyric & caption engines** — 20 kinetic studio styles + 21 art-directed & 3D cinematic rigs (Apple Music Sing Scroll, 3D follow-cam IDE terminals, crimson duotone cutouts, editorial collage, grunge flash, misty Tetris stacks, transparent RGB monitor walls, Sculta 3D hardware rigs including cassette J-cards, split-flap boards, analog tape reels, transit LED gantries, matte windows, vinyl turntables, chrome monoliths, clockwork gears, and a 28×20 fisheye dome with backlit rain). |
| **Temporal Lock** | `SYNC_COUPLED_CLOCK` | Animations never drift when you shift timing (`±50ms` / `±0.5s` instant sync over `±10s`), change clip speed, or switch cadence (**Melodic / Speech / Fast**). Preview and export render the exact same frame. |
| **Offline Ear** | `TWO_MODE_LOCAL_AI` | On-device **Captions Mode** (`whisper.cpp v1.7.5` with anti-hallucination filtering) + **Lyrics Mode** (`sherpa-onnx` vocal isolation, Silero-VAD solo masking, forced alignment, and multilingual CTC), plus instant `.lrc` (including enhanced `<mm:ss.xx>` word tags) and `.srt` import. |
| **Optics & Atmosphere** | `GL_SHADER_PIPE` | OpenGL ES color grading LUTs, beat-reactive FX, GPU optical-flow slow-mo, and refractive Raindrop Glass rendered behind or over typography via double-buffered Media3 overlays. |
| **Acoustic Rig** | `AUDIO_DSP_CHAIN` | Live biquad EQ presets, muffled sweep envelopes, soft-knee limiter, silence-cut scanner, voiceover recording, and speed-ramped onset beat detection. |

---

## 04 // OPERATING DOCTRINE

```text
RULE 01 :: ZERO CLOUD DEPENDENCY   -> Your footage never leaves your device.
RULE 02 :: ZERO PER-FRAME GARBAGE  -> Pre-allocated paints, meshes, and ping-pong buffers.
RULE 03 :: PREVIEW == EXPORT       -> Same Canvas renderer, same clock, same math.
RULE 04 :: FREE FOREVER            -> Copyleft under GPL-3.0. Paywall it and you owe the world the code.
```

---

<details>
<summary><b>05 // DECLASSIFIED ARCHITECTURE &amp; BUILD SPECS (For Engineers &amp; Recruiters)</b></summary>

<br>

**Project Media Pro** is a native, offline-first Android video editor architected from the ground up with clean module separation (`:app`, `:core:model`, `:core:designsystem`) and deterministic rendering across live playback and Media3 export.

- **Language & UI:** Kotlin `1.9.24`, Jetpack Compose (`BOM 2024.06.00`, Material 3), lifecycle-aware `StateFlow` architecture
- **Media & Export Pipeline:** AndroidX Media3 `1.4.1` (`ExoPlayer`, `Transformer`, `OverlayEffect`, ping-pong `BitmapOverlay`), OpenGL ES shaders, custom software/hardware-parity `Canvas` compositing
- **Native Offline ML:** `whisper.cpp v1.7.5` + `sherpa-onnx v2.0.2` (`arm64-v8a`, Apache-2.0, ONNX Runtime 1.28.2) verified with automated CI 16 KB (`0x4000`) ELF page-alignment gates for Android 15/16 readiness
- **SDK Targets:** `minSdk = 26` (Android 8.0) → `compileSdk / targetSdk = 36` (Android 16)
- **Toolchain:** AGP `8.9.1`, Gradle `8.11.1`, JDK `17`

### Build Locally

Native offline ML (`whisper.cpp v1.7.5` + `sherpa-onnx v2.0.2`, `arm64-v8a` only) is fetched via the pinned bootstrap script before building. Running `./gradlew assembleDebug` without running the bootstrap script first builds a reduced stub APK without native Whisper or `sherpa-onnx`.

```bash
git clone -b Project-Media-Pro---Application-Code https://github.com/kxzyte01-cloud/Project-Media-Pro.git
cd Project-Media-Pro
bash scripts/fetch_native_deps.sh
./gradlew assembleDebug
```

</details>

---

<div align="center">

**GNU General Public License v3.0** — See [`LICENSE`](LICENSE) for full copyleft terms.

</div>
