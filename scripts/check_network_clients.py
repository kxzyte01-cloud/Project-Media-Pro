#!/usr/bin/env python3
"""Deterministic repo-wide runtime network-client allowlist audit (AGENTS.md Rule 2)."""
import re
import sys
import tempfile
from pathlib import Path

ALLOWED_FILES = {
    "app/src/main/kotlin/com/projectmediapro/feature/captions/WhisperModelDownloader.kt",
    "app/src/main/kotlin/com/projectmediapro/feature/captions/WhisperModelManager.kt",
    "app/src/main/kotlin/com/projectmediapro/feature/captions/WhisperModelVariant.kt",
    "app/src/main/kotlin/com/projectmediapro/feature/captions/OnnxModelManager.kt",
}

NETWORK_PATTERNS = [
    ("HttpURLConnection", re.compile(r"\bHttpURLConnection\b")),
    ("HttpsURLConnection", re.compile(r"\bHttpsURLConnection\b")),
    ("URL.openConnection", re.compile(r"\.openConnection\s*\(")),
    ("URL.openStream", re.compile(r"\.openStream\s*\(")),
    ("URLConnection", re.compile(r"\bURLConnection\b")),
    ("JavaNetURL", re.compile(r"\bjava\.net\.URL\b")),
    ("JavaNetWildcardImport", re.compile(r"\bimport\s+java\.net\.\*")),
    ("URL.readTextOrBytes", re.compile(r"\bURL\s*\([^)]*\)\s*\.\s*read(?:Text|Bytes)\s*\(")),
    ("OkHttp", re.compile(r"\b(OkHttpClient|okhttp3)\b")),
    ("Retrofit", re.compile(r"\b(Retrofit|retrofit2)\b")),
    ("KtorClient", re.compile(r"\bio\.ktor\.client\b")),
    ("Volley", re.compile(r"\bcom\.android\.volley\b")),
    ("Media3HttpDataSource", re.compile(r"\b(DefaultHttpDataSource|CronetDataSource|OkHttpDataSource)\b")),
    ("DownloadManager", re.compile(r"\bandroid\.app\.DownloadManager\b|\bDownloadManager\.Request\b")),
    ("JavaNioSocket", re.compile(r"\b(SocketChannel|ServerSocketChannel|DatagramChannel|AsynchronousSocketChannel)\b")),
    ("JavaNetSocket", re.compile(r"\b(java\.net\.(Socket|ServerSocket|DatagramSocket|http\.HttpClient)|(Socket|ServerSocket|DatagramSocket)\s*\()")),
    ("WebViewLoadUrl", re.compile(r"\bWebView\b.*loadUrl|\.loadUrl\s*\(")),
]

BUILD_DEPENDENCY_PATTERNS = [
    ("okhttp", re.compile(r"okhttp3|com\.squareup\.okhttp3", re.IGNORECASE)),
    ("retrofit", re.compile(r"retrofit2|com\.squareup\.retrofit2", re.IGNORECASE)),
    ("ktor-client", re.compile(r"ktor-client", re.IGNORECASE)),
    ("volley", re.compile(r"com\.android\.volley", re.IGNORECASE)),
    ("firebase-analytics", re.compile(r"firebase-analytics|firebase-crashlytics", re.IGNORECASE)),
]


_COMMENT_OR_STRING_RE = re.compile(
    r'"""[\s\S]*?"""'
    r'|"(?:\\.|[^"\\])*"'
    r"|'(?:\\.|[^'\\])*'"
    r"|/\*[\s\S]*?\*/"
    r"|//[^\n]*",
)


def _strip_comments_preserve_lines(source: str) -> str:
    """Replace // and /* ... */ comments with spaces while keeping line numbers and string literals intact."""
    def _replace(match: re.Match[str]) -> str:
        tok = match.group(0)
        if tok.startswith("//") or tok.startswith("/*"):
            return "".join("\n" if ch == "\n" else " " for ch in tok)
        return tok
    return _COMMENT_OR_STRING_RE.sub(_replace, source)


def scan_repo(repo_root: Path) -> tuple[list[str], int]:
    app_main = repo_root / "app/src/main"
    if not app_main.is_dir():
        raise RuntimeError(f"Expected app/src/main directory not found under {repo_root}")
    violations: list[str] = []
    scanned_files = 0
    for src_root in (
        app_main,
        repo_root / "core/model/src/main",
        repo_root / "core/designsystem/src/main",
    ):
        if not src_root.is_dir():
            continue
        for file_path in sorted(src_root.rglob("*")):
            if not file_path.is_file() or file_path.suffix not in (".kt", ".java"):
                continue
            scanned_files += 1
            rel = file_path.relative_to(repo_root).as_posix()
            if rel in ALLOWED_FILES:
                continue
            text = file_path.read_text(encoding="utf-8", errors="replace")
            cleaned = _strip_comments_preserve_lines(text)
            for lineno, line in enumerate(cleaned.splitlines(), start=1):
                stripped = line.strip()
                if not stripped:
                    continue
                for label, pattern in NETWORK_PATTERNS:
                    if pattern.search(line):
                        violations.append(f"{rel}:{lineno}: unapproved network client ({label}): {stripped}")

    for build_file in list(repo_root.glob("**/build.gradle.kts")) + list(repo_root.glob("gradle/libs.versions.toml")):
        if not build_file.is_file():
            continue
        rel = build_file.relative_to(repo_root).as_posix()
        text = build_file.read_text(encoding="utf-8", errors="replace")
        for lineno, line in enumerate(text.splitlines(), start=1):
            stripped = line.strip()
            if stripped.startswith("//") or stripped.startswith("#"):
                continue
            for label, pattern in BUILD_DEPENDENCY_PATTERNS:
                if pattern.search(line):
                    violations.append(f"{rel}:{lineno}: unapproved network dependency ({label}): {stripped}")
    if scanned_files == 0:
        raise RuntimeError(f"Scanned 0 Kotlin/Java files under {repo_root}; check repository root.")
    return violations, scanned_files


def run_self_test() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        bad = root / "app/src/main/kotlin/com/projectmediapro/app/BadClient.kt"
        bad.parent.mkdir(parents=True, exist_ok=True)
        bad.write_text("import java.net.HttpURLConnection\nclass BadClient { fun f(c: HttpURLConnection) = c }\n", encoding="utf-8")
        found, _ = scan_repo(root)
        if not found:
            raise AssertionError("Self-test failed: unapproved HttpURLConnection was not detected!")
        bad.write_text("import androidx.media3.datasource.DefaultHttpDataSource\nclass BadMedia3 { val f = DefaultHttpDataSource.Factory() }\n", encoding="utf-8")
        found_m3, _ = scan_repo(root)
        if not found_m3:
            raise AssertionError("Self-test failed: unapproved DefaultHttpDataSource was not detected!")
        bad.write_text("/* block comment\n*/ val c = java.net.URL(\"https://example.com\").readText()\n", encoding="utf-8")
        found_comment_bypass, _ = scan_repo(root)
        if not found_comment_bypass:
            raise AssertionError("Self-test failed: closing-comment / URL.readText() bypass was not detected!")
        bad.unlink()
        allowed = root / "app/src/main/kotlin/com/projectmediapro/feature/captions/OnnxModelManager.kt"
        allowed.parent.mkdir(parents=True, exist_ok=True)
        allowed.write_text("import java.net.HttpURLConnection\nclass OnnxModelManager { fun f(c: HttpURLConnection) = c }\n", encoding="utf-8")
        found_allowed, _ = scan_repo(root)
        if found_allowed:
            raise AssertionError(f"Self-test failed: allowlisted file was flagged: {found_allowed}")
    print("Self-test PASS: scanner rejects unapproved network clients and permits allowlisted downloaders.")


def main() -> int:
    if "--self-test" in sys.argv:
        run_self_test()
    repo_root = Path(__file__).resolve().parent.parent
    violations, scanned_files = scan_repo(repo_root)
    if violations:
        print("FAIL: Unapproved runtime network clients or dependencies detected:")
        for v in violations:
            print(f"  - {v}")
        return 1
    print(f"PASS: Repo-wide network-client audit clean ({scanned_files} source files scanned; {len(ALLOWED_FILES)} allowlisted model-downloader files).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
