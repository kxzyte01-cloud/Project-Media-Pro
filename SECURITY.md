<div align="center">

<img src="assets/brand/pmp_security_banner.svg" alt="Project Media Pro — Security Policy & Air-Gapped Vault" width="100%" />

<br />

### `// SECURITY PROTOCOL 01 — ZERO-TRUST AIR-GAPPED FORGE`

**No cloud. No accounts. No telemetry. No silent downloads.**  
*Every frame, voiceover, and model checksum stays locked on your silicon.*

![Branch: Rebuilt 1.0.x](https://img.shields.io/badge/TRACK-REBUILT%201.0.x-DC2626?style=for-the-badge)
![Platform: Android 8–16](https://img.shields.io/badge/HOST-ANDROID%208--16%20(API%2026--36)-0F172A?style=for-the-badge&logo=android&logoColor=38BDF8)
![Network: Air-Gapped](https://img.shields.io/badge/NETWORK-OFFLINE%20FIRST-059669?style=for-the-badge)
![Checksums: SHA-256 Pinned](https://img.shields.io/badge/MODELS-SHA--256%20PINNED-7C3AED?style=for-the-badge)

</div>

---

## 01 // SECURITY DOCTRINE

```text
LOCK 01 :: ZERO TELEMETRY          -> No accounts, analytics, crash beacons, or background sockets.
LOCK 02 :: HTTPS + PINNED SHA-256  -> Opt-in ML models verify checksums before touching live storage.
LOCK 03 :: PRIVATE STORAGE ONLY    -> Cloud backup & Android 12+ D2D transfer explicitly disabled.
LOCK 04 :: UNTRUSTED INPUT GUARDS  -> Zip-Slip path checks & byte caps on all archives and captions.
```

---

## 02 // LIVE DEFENSE ARCHITECTURE

<div align="center">
  <img src="assets/brand/pmp_security_vault.svg" alt="Air-Gap Gate, SHA-256 Staging, and Local Vault Architecture" width="100%" />
</div>

---

## 03 // SUPPORTED TARGETS

Security patches ship exclusively on the rebuilt `1.0.x` architecture (`arm64-v8a`).

| Track / Branch | Host OS Range | Native ML Runtime | Security Status |
| :--- | :--- | :--- | :--- |
| **`1.0.x`** (`kxzyte01-cloud-mode-rebuilt`) | Android 8.0 – 16 (`API 26 – 36`) | `whisper.cpp v1.7.5` + `sherpa-onnx v2.0.2` | **SUPPORTED** |
| **Pre-rebuild `main` builds** | Legacy archive | Deprecated | **UNSUPPORTED** |

---

## 04 // PRIVATE DISCLOSURE CHANNEL

> **Never post a live exploit or security bug in a public GitHub issue.**  
> Route all vulnerability reports through GitHub's private advisory channel so a verified patch can ship first.

<div align="center">

[![Report a Vulnerability Privately](https://img.shields.io/badge/OPEN%20PRIVATE%20ADVISORY-GITHUB%20SECURITY-DC2626?style=for-the-badge&logo=github)](https://github.com/kxzyte01-cloud/Project-Media-Pro/security/advisories/new)

</div>

1. Submit a private report via **[GitHub Security Advisories](https://github.com/kxzyte01-cloud/Project-Media-Pro/security/advisories/new)**.
2. Include the branch/commit, Android version and device, clear reproduction steps, and any minimal PoC file or crash trace.
3. **Project Media Pro** is maintained independently on a best-effort basis—please give reasonable time for triage and a fix before any public write-up.

<details>
<summary><b>04.1 // VULNERABILITY REPORT TEMPLATE (Click to Expand)</b></summary>

<br>

```text
TITLE           :: [Short summary of the vulnerability]
BRANCH / COMMIT :: kxzyte01-cloud-mode-rebuilt @ <commit-or-version>
HOST DEVICE     :: [Device model, Android version / API level]
SUBSYSTEM       :: [Model Downloader / .pmp.zip Import / JNI Bridge / Renderer]
SEVERITY IMPACT :: [Path traversal, arbitrary overwrite, native crash, unexpected traffic]

REPRODUCTION STEPS:
1. ...
2. ...
3. ...

PROOF OF CONCEPT / STACK TRACE:
[Attach minimal PoC file or paste logcat / crash output]
```

</details>

---

## 05 // HARDENED SUBSYSTEM MATRIX

Every guarantee below is enforced directly in code—not just policy text.

| Subsystem | Codename | Active Enforcement |
| :--- | :--- | :--- |
| **Network Lock** | `AIR_GAP_GATE` | `android:usesCleartextTraffic="false"` app-wide; `ACCESS_NETWORK_STATE` stripped from merged manifest via `tools:node="remove"`. Zero network calls unless you tap **Download** in Settings. |
| **Model Integrity** | `SHA256_STAGING` | Opt-in `whisper.cpp` / `sherpa-onnx` downloads enforce HTTPS-only (blocking HTTP & HTTPS→HTTP downgrades), verify pinned **SHA-256** hashes in a staging folder before atomic promotion, and wipe mismatches immediately. |
| **Storage & Backups** | `LOCAL_VAULT` | All imported clips, voiceovers, projects, fonts, and models stay in app-private storage. `android:allowBackup="false"` + `android:dataExtractionRules="@xml/data_extraction_rules"` block both cloud backup and Android 12+ D2D transfers. |
| **Permission Surface** | `LEAST_PRIVILEGE` | `RECORD_AUDIO` is requested at runtime only when recording a Voiceover. Gallery saves and sharing run through Android `MediaStore` and the system share sheet. |
| **Import Defense** | `ARCHIVE_SHIELD` | `.pmp.zip` backups, template packs, model archives, and `.lrc` / `.srt` caption files enforce canonical path checks (Zip-Slip protection) and strict extraction/size bounds. |
| **Binary Packaging** | `16KB_ALIGN_BUILD` | Native deps fetched via pinned `scripts/fetch_native_deps.sh`, packaged uncompressed (`useLegacyPackaging = false`) for Android 15/16 16 KB ELF alignment, with R8 minification & resource shrinking on release builds. |

---

## 06 // ENGAGEMENT SCOPE

| In Scope | Out of Scope |
| :--- | :--- |
| **Archive / Parser Exploits:** Zip-Slip path traversal, symlink escape, or unbounded disk/RAM exhaustion in `.pmp.zip`, template pack, model archive, or `.lrc` / `.srt` imports. | **Compromised Host:** Attacks requiring an unlocked physical device, root/ADB access, or a tampered Android OS. |
| **Model Supply-Chain Bypasses:** Downgrading HTTPS or bypassing pinned SHA-256 checks in the Whisper or ONNX model downloaders. | **Upstream Native Bugs:** Defects inside upstream Media3, `whisper.cpp`, `sherpa-onnx`, or ONNX Runtime unrelated to our configuration (still welcome as heads-ups to bump pinned versions). |
| **Data & Network Leaks:** Unexpected outbound traffic, leaks outside app-private storage, or Android backup / D2D rule regressions. | **Incomplete Builds:** Stub debug APKs compiled without running `scripts/fetch_native_deps.sh`. |
| **Native / Renderer Safety:** Memory-safety flaws or crashes triggered by untrusted media/audio in JNI adapters or custom renderers. | **External Channels:** Social engineering, phishing, or unofficial third-party APK re-uploads. |

---

<div align="center">

**Related Policies:** [`PRIVACY_POLICY.md`](PRIVACY_POLICY.md) · [`README.md`](README.md) · [`LICENSE (GNU GPL v3.0)`](LICENSE)

</div>
