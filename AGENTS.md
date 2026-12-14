# AI Governance Rules for Project Media Pro


## 1. Branch lock
All active work happens on `Project-Media-Pro---Application-Code`. Never commit to or modify `main`. Do not push
unless explicitly instructed. Every change lands on `Project-Media-Pro---Application-Code`
(including patch ZIPs unpacked by `.github/workflows/apply-patch-zip.yml`) and is verified by CI.


## 2. Offline-first is the product, not a setting
Project Media Pro is a **100% offline-first** editor. All editing, playback, effects,
captions, transcription, and export run entirely on-device.


**The sole permitted runtime network paths** are optional, user-initiated **HTTPS**
downloads of offline transcription/alignment models (Open Whisper and `sherpa-onnx`) in
Settings, implemented only in:
- `feature/captions/WhisperModelDownloader.kt`
- `feature/captions/WhisperModelManager.kt`
- `feature/captions/WhisperModelVariant.kt`
- `feature/captions/OnnxModelManager.kt`


There is **no analytics, no telemetry, no crash reporting, no ads, and no background
networking** of any kind. Adding any other runtime network client is a build-breaking
policy violation — CI runs `scripts/check_network_clients.py` (scanning Kotlin, Java, and first-party native C/C++ sources under `app/src/main/cpp/`) on every push.


`android.permission.RECORD_AUDIO` is strictly for user-initiated voiceover recording.
`android.permission.ACCESS_NETWORK_STATE` must stay removed via `tools:node="remove"`.
The only permissions allowed in the built APK are `INTERNET`, `RECORD_AUDIO`, and
`com.projectmediapro.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (aapt2 CI gate).


## 3. Model download integrity
Every download specification — built-in Whisper, user-supplied Whisper, or built-in
`sherpa-onnx` — MUST pin a verified 64-hex SHA-256. A mismatched, truncated, or
structurally invalid file/archive is deleted, never installed. Redirects are HTTPS-only,
capped at exactly 5 hops, and the live socket must be disconnectable mid-hop.


## 4. Native deletion / transcription safety
`WhisperNativeBridge` holds one shared native monitor for the whole native transcription.
Model deletion MUST request a lock-free native abort and then acquire that **same** monitor
via `withNativeLock { ... }` on `Dispatchers.IO`. Never delete a model on the main thread,
and never use a separate manager mutex in place of the native lock. A genuine two-thread
concurrency unit test guards this invariant.


## 5. Atomic file persistence
Every project, template, caption, draft, backup, and marker write uses fsync + atomic
replace (`AtomicFileStore`). No half-written files may ever be observable.


## 6. Synchronized A/V speed
Speed changes use unified Media3 speed APIs so audio and video never drift, and positioned
audio `startTimeMs` is authoritative in both preview and export.


## 7. Test proof
Every change ships with unit tests. The full gate is: `:core:model:lintDebug`,
`:core:designsystem:lintDebug`, `:app:lintDebug`, `:core:model:testDebugUnitTest`,
`:core:designsystem:testDebugUnitTest`, `:app:testDebugUnitTest`, `:app:assembleDebug`,
`:app:assembleRelease`, plus the aapt2 permission check on both APKs.


## 8. No secrets
Never commit keystores, `local.properties`, or any credential material. CI fails on sight.
