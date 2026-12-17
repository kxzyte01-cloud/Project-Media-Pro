# Security Policy

Project Media Pro is an offline-first Android video editor designed to keep all user media, voiceovers, projects, and machine-learning inference strictly on-device.

---

## Supported Versions

Security fixes are released on the active `1.0.x` codebase (`arm64-v8a`).

| Version / Branch | Android Support | Native ML Runtime | Security Support |
| :--- | :--- | :--- | :--- |
| **`1.0.x`** (`Project-Media-Pro---Application-Code`) | Android 8.0 – 16 (`API 26 – 36`) | `whisper.cpp v1.7.5` + `sherpa-onnx v2.0.2` | **Supported** |
| Pre-rebuild legacy `main` builds | Legacy | Deprecated | Not supported |

---

## Reporting a Vulnerability

**Please do not report security vulnerabilities in public GitHub issues.**

1. Open a private report via **[GitHub Security Advisories](https://github.com/kxzyte01-cloud/Project-Media-Pro/security/advisories/new)**.
2. Include the affected branch or commit SHA, Android version/device, reproduction steps, and a minimal proof-of-concept file or crash trace.
3. Project Media Pro is maintained independently on a best-effort basis. Please allow reasonable time for triage and a verified patch before public disclosure.

<details>
<summary>Recommended Report Template</summary>

```text
Summary:          [Brief description of the issue]
Branch / Commit:  Project-Media-Pro---Application-Code @ <commit-or-version>
Device / OS:      [Device model, Android version / API level]
Component:        [Model Downloader / .pmp.zip Import / JNI Bridge / Renderer]
Impact:           [Path traversal, native crash, unexpected network traffic, etc.]

Reproduction Steps:
1. ...
2. ...

Proof of Concept / Stack Trace:
[Attach minimal PoC or paste logcat output]
```

</details>

---

## Security Architecture & Enforced Controls

The following controls are enforced in code and verified by automated CI gates on every commit:

| Area | Enforced Control |
| :--- | :--- |
| **Network Isolation** | `android:usesCleartextTraffic="false"` app-wide; `ACCESS_NETWORK_STATE` removed from merged manifest (`tools:node="remove"`). Automated CI scans verify no analytics, telemetry, or unauthorized HTTP clients exist. |
| **Model Download Integrity** | Opt-in Whisper and `sherpa-onnx` model downloads enforce HTTPS-only (rejecting plain HTTP and HTTPS-to-HTTP downgrades), verify pinned **SHA-256** checksums in an isolated staging directory before atomic promotion, and delete mismatched files immediately. |
| **Local Storage & Backups** | All clips, projects, fonts, voiceovers, and models are stored in app-private storage. `android:allowBackup="false"` and `@xml/data_extraction_rules` disable cloud backups and Android 12+ device-to-device transfers. |
| **Least-Privilege Permissions** | `RECORD_AUDIO` is requested at runtime only when recording a voiceover. Gallery saves and exports use Android `MediaStore` and the system share sheet. |
| **Untrusted Input Validation** | `.pmp.zip` backups, template packs, model archives, and `.lrc` / `.srt` caption files enforce canonical path validation (Zip-Slip protection), filename sanitization, and strict size/entry bounds. |
| **Native & Release Hardening** | JNI bridges guard native handles against double-free/use-after-free and trap C++ exceptions at the JNI boundary. Release builds enable R8 minification, resource shrinking, and CI-verified 16 KB (`0x4000`) ELF page alignment. |

---

## Scope

| In Scope | Out of Scope |
| :--- | :--- |
| Zip-Slip path traversal, symlink escapes, or resource exhaustion in `.pmp.zip`, model archive, or `.lrc` / `.srt` parsing. | Attacks requiring physical access to an unlocked device, root/ADB privileges, or a compromised OS. |
| HTTPS downgrade or SHA-256 verification bypasses in the Whisper or ONNX model downloaders. | Upstream defects in AndroidX Media3, `whisper.cpp`, `sherpa-onnx`, or ONNX Runtime unrelated to our configuration (reports to trigger version bumps are still welcome). |
| Unexpected outbound network activity, leaks outside app-private storage, or backup-exclusion regressions. | Stub debug builds compiled without running `scripts/fetch_native_deps.sh`. |
| Memory-safety flaws or native crashes triggered by malformed media or audio in JNI bridges or custom renderers. | Social engineering, phishing, or unofficial third-party APK redistributions. |

---

**Related Documents:** [`PRIVACY_POLICY.md`](PRIVACY_POLICY.md) · [`README.md`](README.md) · [`LICENSE`](LICENSE)
