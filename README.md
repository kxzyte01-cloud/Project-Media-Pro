<div align="center">

<a href="assets/brand/pmp_app_icon.svg">
  <img src="assets/brand/pmp_hero_banner.svg" alt="Project Media Pro — Unit PMP-01 Air-Gapped Signal Forge" width="100%" />
</a>

<br/>

[![License: GPL v3](https://img.shields.io/badge/LICENSE-GPL--3.0-FF2D3A?style=for-the-badge)](LICENSE)
[![Host: Android 8-16](https://img.shields.io/badge/HOST-ANDROID%208--16%20(API%2026--36)-0B1120?style=for-the-badge&logo=android&logoColor=38BDF8)](app/build.gradle.kts)
[![Core: Kotlin + Compose](https://img.shields.io/badge/CORE-KOTLIN%20%2B%20COMPOSE-0F172A?style=for-the-badge&logo=kotlin&logoColor=A855F7)](app/src/main/kotlin/com/projectmediapro)
[![Engines: 31 Kinetic Rigs](https://img.shields.io/badge/ENGINES-31%20KINETIC%20RIGS-111827?style=for-the-badge&logo=youtube&logoColor=FF2D3A)](app/src/main/kotlin/com/projectmediapro/feature/captions)
[![Network: Offline First](https://img.shields.io/badge/NETWORK-AIR--GAPPED-059669?style=for-the-badge)](#03--operating-doctrine)

</div>

---

## 01 // RECOVERED DOSSIER

> **LOG 03:12:04** — *An air-gapped pocket darkroom was recovered on local silicon. Zero cloud hooks. Zero subscriptions. Zero telemetry packets detected.*

Feed it raw frames and soundwaves. **Unit PMP-01** strips audio on-device, transcribes every syllable locally without touching a server, locks typography and 3D cameras to microsecond speed ramps, bends light across rain-soaked glass shaders, and burns the final cut straight to disk.

Turn on Airplane Mode. Walk into a concrete bunker. **It doesn't even notice.**

---

## 02 // SUBSYSTEM MATRIX

| Subsystem | Module | Capability |
| :--- | :--- | :--- |
| **Timeline Core** | [`core/model`](core/model/src/main/kotlin/com/projectmediapro/core/model) | Center-locked playhead, trim, split, copy, freeze-frame, PiP overlays, chroma key, and microsecond speed-ramp math. |
| **Typography Reactor** | [`feature/captions`](app/src/main/kotlin/com/projectmediapro/feature/captions) | **31 lyric & caption engines** — 20 studio kinetic styles + 11 art-directed cinematic rigs (3D follow-cam IDE terminals, crimson duotone cutouts, editorial collage, grunge flash, misty Tetris stacks, RGB monitor walls, matte windows, and a `28×20` fisheye dome with backlit rain). |
| **Temporal Sync Lock** | [`EditorCaptionRemap.kt`](app/src/main/kotlin/com/projectmediapro/app/editor/EditorCaptionRemap.kt) | Speed-coupled and offset-locked animations (`-50ms` / `+50ms` nudges + **Melodic / Speech / Fast** cadence). Live preview and Media3 export render identical frames. |
| **Offline Ear** | [`WhisperTranscriptionEngine.kt`](app/src/main/kotlin/com/projectmediapro/feature/captions/WhisperTranscriptionEngine.kt) | On-device speech-to-text via native `whisper.cpp` (`v1.7.5`, 16 KB ELF aligned), instant script alignment, and `.srt` import. |
| **Optics & Shaders** | [`playback/effects`](app/src/main/kotlin/com/projectmediapro/app/playback/effects) | OpenGL ES color LUTs, beat-reactive glow, and refractive Raindrop Glass composited behind or over lyrics via ping-pong `BitmapOverlay`. |
| **Acoustic Rig** | [`playback/dsp`](app/src/main/kotlin/com/projectmediapro/app/playback/dsp) | Real-time biquad EQ presets, muffled sweep envelopes, soft-knee limiter, silence-cut scanner, voiceover capture, and speed-ramped beat detection. |

---

## 03 // OPERATING DOCTRINE

```text
[01] AIR-GAPPED BY DEFAULT  -> Footage and audio never leave your phone.
[02] ZERO-GC HOT PATHS      -> Pre-allocated paints, meshes, and ping-pong buffers.
[03] PREVIEW == EXPORT      -> Shared Canvas renderer, shared clock, deterministic seeks.
[04] COPYLEFT PACT          -> GPL-3.0 forever. Paywall a fork and you owe the world the code.
```

---

## 04 // PLAYABLE MINI-GAME: `SIGNAL BREACH`

> **MISSION:** A rogue cloud-telemetry daemon is trying to hijack your `03:12 AM` export at frame `1,150`. Cut the signal cleanly before the render finishes. **Click a terminal command below to play directly inside this README:**

<details>
<summary><b>▶ BOOT TERMINAL // START SIGNAL BREACH</b></summary>

<br/>

```text
[ALERT] UNKNOWN PACKET DETECTED ON EXPORT PIPELINE
[PLAYHEAD] 00:01.150  |  SPEED: 1.50x  |  DRIFT: +50ms
Choose your countermeasure:
```

<details>
<summary><b>[A] Slice the timeline at 00:01.150 and engage Air-Gap Kill Switch</b></summary>

<br/>

```text
> CUTTING TRACK... CLEAN FRAME LOCK.
> CLOUD DAEMON ISOLATED IN BUFFER 0.
> FINAL GATE: The daemon is spoofing your caption timing by +50ms.
```

<details>
<summary><b>[A1] Nudge Sync Offset -50ms + switch cadence to FAST</b></summary>

<br/>

```text
╔══════════════════════════════════════════════════════════════╗
║  SIGNAL SECURED // RANK: S+  (GHOST IN THE TIMELINE)        ║
║  0 dropped frames • 0ms drift • 0 bytes sent to cloud       ║
║  EXPORT COMPLETE -> ProjectMediaPro_Master.mp4              ║
╚══════════════════════════════════════════════════════════════╝
```
*You beat `SIGNAL BREACH` cleanly. Star the repo to log your callsign.*

</details>

<details>
<summary><b>[A2] Ignore the drift and hit Export anyway</b></summary>

<br/>

```text
[WARN] RENDER FINISHED... BUT THE LYRICS ARE 50ms LATE.
[RANK: C]  The video feels sloppy. Collapse and retry [A1]!
```

</details>

</details>

<details>
<summary><b>[B] Upload the project to a random cloud editor to "fix it"</b></summary>

<br/>

```text
[FATAL] RULE 01 VIOLATED.
> Your footage was compressed to 720p, watermarked, and locked behind a $19.99/mo paywall.
[GAME OVER]  Collapse this branch and choose [A] to stay air-gapped.
```

</details>

</details>

---

<details>
<summary><b>05 // DECLASSIFIED ARCHITECTURE & BUILD SPECS (Engineers & Recruiters)</b></summary>

<br/>

**Project Media Pro** is a native, offline-first Android video editor architected across `:app`, `:core:model`, and `:core:designsystem` with strict preview/export rendering parity.

- **Stack:** Kotlin `1.9.24`, Jetpack Compose (`BOM 2024.06.00`, Material 3), `StateFlow` unidirectional architecture
- **Media Engine:** AndroidX Media3 `1.4.1` (`ExoPlayer`, `Transformer`, `OverlayEffect`, ping-pong `BitmapOverlay`), OpenGL ES shaders, custom software/hardware-safe `Canvas` renderers
- **Native ASR:** `whisper.cpp` `v1.7.5` (16 KB ELF page-aligned for Android 15/16)
- **SDK & Build:** `minSdk = 26` → `compileSdk / targetSdk = 36` | AGP `8.9.1` | Gradle `8.11.1` | JDK `17`

```bash
git clone https://github.com/kxzyte01-cloud/Project-Media-Pro.git
cd Project-Media-Pro
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

</details>

---

## 06 // LICENSE & SIGNAL PACT

Licensed under the **[GNU General Public License v3.0](LICENSE)**.  
Fork it, dissect it, build wilder shaders on top of it—**just keep every distributed modification open under GPL-3.0.**

<div align="center">

`// END OF TRANSMISSION`

</div>
