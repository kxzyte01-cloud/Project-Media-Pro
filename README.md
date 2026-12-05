<div align="center">

```text
  ██████╗ ███╗   ███╗██████╗        ██████╗  ██╗
  ██╔══██╗████╗ ████║██╔══██╗      ██╔═████╗███║
  ██████╔╝██╔████╔██║██████╔╝█████╗██║██╔██║╚██║
  ██╔═══╝ ██║╚██╔╝██║██╔═══╝ ╚════╝████╔╝██║ ██║
  ██║     ██║ ╚═╝ ██║██║           ╚██████╔╝ ██║
  ╚═╝     ╚═╝     ╚═╝╚═╝            ╚═════╝  ╚═╝
```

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

You feed it raw moving pictures and soundwaves. It pulls the audio apart on-device, transcribes every syllable without touching the internet, maps beats and speed ramps in microseconds, bends typography across 3D cameras and rain-soaked glass, and burns the final signal straight back to disk.

Everything happens locally. If you turn on Airplane Mode and walk into a bunker, **Unit PMP-01 doesn't even notice.**

---

## 02 // SUBSYSTEM MANIFEST

| Subsystem | Codename | What It Actually Does |
| :--- | :--- | :--- |
| **Multi-Track Deck** | `TIMELINE_CORE` | Center-locked playhead, trim, split, copy, freeze-frame, snapshots, PiP overlays, chroma key, and microsecond-precision speed ramps. |
| **Typography Reactor** | `31_KINETIC_ENGINES` | **31 lyric & caption engines** — 20 kinetic studio styles + 11 art-directed cinematic rigs (3D follow-cam IDE terminals, crimson duotone cutouts, editorial collage, grunge flash, misty Tetris stacks, RGB monitor walls, matte windows, and a 28x20 fisheye dome with backlit rain). |
| **Temporal Lock** | `SYNC_COUPLED_CLOCK` | Animations don't drift when you shift timing (`-50ms` / `+50ms`), change clip speed, or switch cadence (**Melodic / Speech / Fast**). Preview and export render the exact same frame. |
| **Offline Ear** | `WHISPER_CPP_LOCAL` | On-device speech-to-text via native `whisper.cpp` (16 KB ELF aligned) plus instant offline script alignment and `.srt` import. |
| **Optics & Atmosphere** | `GL_SHADER_PIPE` | OpenGL ES color grading LUTs, beat-reactive FX, and refractive Raindrop Glass rendered behind or over typography via double-buffered Media3 overlays. |
| **Acoustic Rig** | `AUDIO_DSP_CHAIN` | Live biquad EQ presets, muffled sweep envelopes, soft-knee limiter, silence-cut scanner, voiceover recording, and speed-ramped onset beat detection. |

---

## 03 // OPERATING DOCTRINE

```text
RULE 01 :: ZERO CLOUD DEPENDENCY   -> Your footage never leaves your device.
RULE 02 :: ZERO PER-FRAME GARBAGE  -> Pre-allocated paints, meshes, and ping-pong buffers.
RULE 03 :: PREVIEW == EXPORT       -> Same Canvas renderer, same clock, same math.
RULE 04 :: FREE FOREVER            -> Copyleft under GPL-3.0. Paywall it and you owe the world the code.
```

---

<details>
<summary><b>04 // DECLASSIFIED ARCHITECTURE & BUILD SPECS (For Engineers & Recruiters)</b></summary>

<br>

**Project Media Pro** is a native, offline-first Android video editor architected from the ground up with clean module separation (`:app`, `:core:model`, `:core:designsystem`) and deterministic rendering across live playback and Media3 export.

- **Language & UI:** Kotlin `1.9.24`, Jetpack Compose (`BOM 2024.06.00`, Material 3), lifecycle-aware `StateFlow` architecture
- **Media & Export Pipeline:** AndroidX Media3 `1.4.1` (`ExoPlayer`, `Transformer`, `OverlayEffect`, ping-pong `BitmapOverlay`), OpenGL ES shaders, custom software/hardware-parity `Canvas` compositing
- **Native Offline ASR:** `whisper.cpp` `v1.7.5` compiled with 16 KB ELF page alignment for Android 15/16 readiness
- **SDK Targets:** `minSdk = 26` (Android 8.0) → `compileSdk / targetSdk = 36` (Android 16)
- **Toolchain:** AGP `8.9.1`, Gradle `8.11.1`, JDK `17`

### Build Locally

```bash
git clone https://github.com/kxzyte01-cloud/Project-Media-Pro.git
cd Project-Media-Pro
./gradlew assembleDebug
```

### Run Unit Tests

```bash
./gradlew testDebugUnitTest
```

</details>

---

## 05 // LICENSE & SIGNAL PACT

Released under the **[GNU General Public License v3.0](LICENSE)**.

Take it apart. Study it. Fork it. Build wilder shaders and faster timelines on top of it.  
Just remember the pact: **if you ship a modified version, you share the source under GPL-3.0 too.**

<div align="center">

`// END OF TRANSMISSION`

</div>
