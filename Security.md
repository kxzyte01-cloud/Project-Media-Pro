&lt;div align=&quot;center&quot;&gt;

&lt;img src=&quot;assets/brand/pmp_hero_banner.svg&quot; alt=&quot;Project Media Pro — Air-Gapped Security Doctrine&quot; width=&quot;100%&quot; /&gt;

&lt;br /&gt;

### `// SECURITY PROTOCOL 01 — ZERO-TRUST AIR-GAPPED FORGE`

**No cloud. No accounts. No telemetry. No silent downloads.**  
*Every frame, voiceover, and model checksum stays locked on your silicon.*






&lt;/div&gt;

---

## 01 // SECURITY DOCTRINE

```text
LOCK 01 :: ZERO TELEMETRY          -> No accounts, analytics, crash beacons, or background sockets.
LOCK 02 :: HTTPS + PINNED SHA-256  -> Opt-in ML models verify checksums before touching live storage.
LOCK 03 :: PRIVATE STORAGE ONLY    -> Cloud backup & Android 12+ D2D transfer explicitly disabled.
LOCK 04 :: UNTRUSTED INPUT GUARDS  -> Zip-Slip path checks & byte caps on all archives and captions.
```

---

## 02 // SUPPORTED TARGETS

Security patches ship exclusively on the rebuilt `1.0.x` architecture (`arm64-v8a`).

| Track / Branch | Host OS Range | Native ML Runtime | Security Status |
| :--- | :--- | :--- | :--- |
| **`1.0.x`** (`kxzyte01-cloud-mode-rebuilt`) | Android 8.0 – 16 (`API 26 – 36`) | `whisper.cpp v1.7.5` + `sherpa-onnx v2.0.2` | **SUPPORTED** |
| **Pre-rebuild `main` builds** | Legacy archive | Deprecated | **UNSUPPORTED** |

---

## 03 // PRIVATE DISCLOSURE CHANNEL

> **Never post a live exploit or security bug in a public GitHub issue.**  
> Route all vulnerability reports through GitHub's private advisory channel so a verified patch can ship first.

&lt;div align=&quot;center&quot;&gt;

[Report a Vulnerability Privately](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2Fkxzyte01-cloud%2FProject-Media-Pro%2Fsecurity%2Fadvisories%2Fnew)

&lt;/div&gt;

1. Submit a private report via **[GitHub Security Advisories](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2Fkxzyte01-cloud%2FProject-Media-Pro%2Fsecurity%2Fadvisories%2Fnew)**.
2. Include the branch/commit, Android version and device, clear reproduction steps, and any minimal PoC file or crash trace.
3. **Project Media Pro** is maintained independently on a best-effort basis—please give reasonable time for triage and a fix before any public write-up.

&lt;details&gt;
&lt;summary&gt;&lt;b&gt;03.1 // VULNERABILITY REPORT TEMPLATE (Click to Expand)&lt;/b&gt;&lt;/summary&gt;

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

&lt;/details&gt;

---

## 04 // HARDENED SUBSYSTEM MATRIX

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

## 05 // ENGAGEMENT SCOPE

| In Scope | Out of Scope |
| :--- | :--- |
| **Archive / Parser Exploits:** Zip-Slip path traversal, symlink escape, or unbounded disk/RAM exhaustion in `.pmp.zip`, template pack, model archive, or `.lrc` / `.srt` imports. | **Compromised Host:** Attacks requiring an unlocked physical device, root/ADB access, or a tampered Android OS. |
| **Model Supply-Chain Bypasses:** Downgrading HTTPS or bypassing pinned SHA-256 checks in the Whisper or ONNX model downloaders. | **Upstream Native Bugs:** Defects inside upstream Media3, `whisper.cpp`, `sherpa-onnx`, or ONNX Runtime unrelated to our configuration (still welcome as heads-ups to bump pinned versions). |
| **Data & Network Leaks:** Unexpected outbound traffic, leaks outside app-private storage, or Android backup / D2D rule regressions. | **Incomplete Builds:** Stub debug APKs compiled without running `scripts/fetch_native_deps.sh`. |
| **Native / Renderer Safety:** Memory-safety flaws or crashes triggered by untrusted media/audio in JNI adapters or custom renderers. | **External Channels:** Social engineering, phishing, or unofficial third-party APK re-uploads. |

---

&lt;div align=&quot;center&quot;&gt;

**Related Policies:** [PRIVACY\_POLICY.md](https://www.google.com/search?q=PRIVACY_POLICY.md) · [README.md](https://www.google.com/search?q=README.md) · [LICENSE (GNU GPL v3.0)](https://www.google.com/search?q=LICENSE)

&lt;/div&gt;
