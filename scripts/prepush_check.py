#!/usr/bin/env python3
"""
Deterministic Pre-Push Static Scanner for Android / Kotlin / Compose / Media3 & General Repos.
Hardened against 63+ real GitHub Actions CI failures + adversarial audits.

What this catches deterministically (offline, zero kotlinc/Gradle):
1. Cross-file symbol & contract checks (package/import-scoped to avoid false positives):
   - Unresolved repo-internal `import` statements (referencing deleted/renamed repo symbols)
   - Unresolved enum constants (`EnumName.MISSING`) on uniquely named repo enums
   - Unknown named arguments AND omitted required (non-defaulted) parameters on same-package or
     repo-imported data classes and top-level composables/functions (excluding third-party & local shadows)
   - Non-exhaustive `when` blocks over repo-defined `sealed class`/`sealed interface` hierarchies
   - Duplicate non-private top-level declarations in the same package keyed by normalized parameter types
     (allowing valid Kotlin same-arity overloads and `expect`/`actual` pairs)
2. Kotlin structural syntax traps: stray text before `package`/`import`, imports after code,
   stray markdown fences, `try { ... }` missing `catch`/`finally`, unbalanced `{}()[]`,
   unescaped quotes, `!!`, `TODO`/`FIXME`.
3. Android Lint & D8/Dex blockers:
   - Media3 `@androidx.annotation.OptIn(UnstableApi::class)` vs `kotlin.OptIn` (`UnsafeOptInUsageError`)
   - `MediaExtractor.SAMPLE_FLAG_*` / `sampleFlags` in `MediaCodec.queueInputBuffer` (`WrongConstant`)
   - Brace-balanced D8 `$NON_LOCAL_RETURN$` check for bare `return` (excluding `return@label`)
     inside nested inline lambdas (`forEach`, `let`, `apply`, `map`, `filter`, `with`, etc.) in `@Composable` files
   - Internal `import androidx.compose.foundation.layout.weight`
   - Brace-balanced non-`@Composable` check (`Canvas`, `onClick`, `onValueChange`, `pointerInput`,
     `launch`, `drawBehind`, `drawWithContent`, `drawWithCache`) catching `MaterialTheme.*`,
     `Local*.current`, `remember*`, `LaunchedEffect`, resource helpers, and repo `@Composable` calls
   - `NewApi` (`minSdk 26`) unguarded API 27-33+ calls
4. Kotlin 1.9.24 (K1) / Compose BOM 2024.06.00 (Material3 1.2.1) version guard & coroutine/Compose traps.
5. Native, JNI & Gradle packaging checks: 16 KB ELF page alignment flags in `CMakeLists.txt`,
   `sherpa-onnx` AAR + `arm64-v8a` packaging, and Kotlin `external fun` <-> C++ `Java_*` arity sync.
6. Archive/model/persistence safety, full Android resource & manifest parity, secret-leak scanning,
   and GitHub Actions workflow shell/security hygiene.

Offline ceiling (still requires manual review + GitHub Actions):
- Full Kotlin type/nullability inference mismatches and runtime unit-test assertions.
"""

import argparse
import re
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict
from pathlib import Path

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"

# Material3 1.2.1 (Compose BOM 2024.06.00) experimental composables requiring @OptIn(ExperimentalMaterial3Api::class)
MATERIAL3_EXPERIMENTAL = {
    "TopAppBar",
    "CenterAlignedTopAppBar",
    "MediumTopAppBar",
    "LargeTopAppBar",
    "ModalBottomSheet",
    "BottomSheetScaffold",
    "SearchBar",
    "DockedSearchBar",
    "DatePicker",
    "DatePickerDialog",
    "TimePicker",
    "SegmentedButton",
    "SingleChoiceSegmentedButtonRow",
    "MultiChoiceSegmentedButtonRow",
    "BasicAlertDialog",
    "TooltipBox",
    "PlainTooltip",
    "RichTooltip",
    "ExposedDropdownMenuBox",
    "SwipeToDismissBox",
}

# APIs that do NOT exist in Compose BOM 2024.06.00 (Material3 1.2.1) or Kotlin 1.9.24 (K1)
VERSION_MISMATCH_PATTERNS = [
    (r"\bPullToRefreshBox\s*\(", "PullToRefreshBox requires Material3 1.3.0+ (not in Compose BOM 2024.06.00 / Material3 1.2.1)"),
    (r"\brememberPullToRefreshState\s*\(", "Verify Material3 1.2.1 vs 1.3.0 PullToRefresh API signature in Compose BOM 2024.06.00"),
]

# Common Android APIs requiring API > 26 (minSdk 26 NewApi Lint errors if unguarded)
NEW_API_PATTERNS = [
    (r"\bMediaStore\.MediaColumns\.RELATIVE_PATH\b", 29, "RELATIVE_PATH requires API 29 (Q)"),
    (r"\bMediaStore\.MediaColumns\.IS_PENDING\b", 29, "IS_PENDING requires API 29 (Q)"),
    (r"\bMediaStore\.Downloads\b", 29, "MediaStore.Downloads requires API 29 (Q)"),
    (r"\bgetScaledFrameAtTime\s*\(", 27, "MediaMetadataRetriever.getScaledFrameAtTime requires API 27"),
    (r"\bgetFrameAtIndex\s*\(", 28, "MediaMetadataRetriever.getFrameAtIndex requires API 28"),
    (r"\bRECEIVER_NOT_EXPORTED\b", 33, "Context.RECEIVER_NOT_EXPORTED requires API 33 (or ContextCompat)"),
    (r"\bRECEIVER_EXPORTED\b", 33, "Context.RECEIVER_EXPORTED requires API 33 (or ContextCompat)"),
    (r"\bgetParcelableExtra\s*\([^,]+,\s*[^)]+::class\.java\)", 33, "Typed getParcelableExtra requires API 33 (or IntentCompat)"),
    (r"\bgetSerializableExtra\s*\([^,]+,\s*[^)]+::class\.java\)", 33, "Typed getSerializableExtra requires API 33 (or IntentCompat)"),
    (r"\bImageDecoder\b", 28, "ImageDecoder requires API 28"),
    (r"\bWindowInsetsController\b", 30, "WindowInsetsController requires API 30 (or WindowInsetsControllerCompat)"),
]

# Kotlin operator / delegate imports used implicitly without their identifier appearing in code
IMPLICIT_KOTLIN_IMPORTS = {
    "getValue",
    "setValue",
    "provideDelegate",
    "plus",
    "minus",
    "times",
    "div",
    "rem",
    "unaryMinus",
    "unaryPlus",
    "rangeTo",
    "contains",
    "get",
    "set",
    "invoke",
    "iterator",
    "component1",
    "component2",
    "component3",
    "component4",
    "component5",
}

ENUM_BUILTINS = {"entries", "values", "valueOf", "Companion"}

INLINE_LAMBDA_NAMES = (
    "forEach",
    "forEachIndexed",
    "let",
    "also",
    "run",
    "apply",
    "map",
    "filter",
    "with",
    "repeat",
    "takeIf",
    "takeUnless",
)

NON_COMPOSABLE_CALLBACKS = re.compile(
    r"\b(?:Canvas\s*\([^)]*\)\s*|onClick\s*=\s*|onValueChange\s*=\s*|pointerInput\s*\([^)]*\)\s*|launch\s*(?:\([^)]*\)\s*)?|drawBehind\s*|drawWithContent\s*|drawWithCache\s*)\{"
)

SECRET_PATTERNS = [
    ("AWS_ACCESS_KEY", r"\b(?:AKIA|ASIA)[0-9A-Z]{16}\b"),
    ("GCP_API_KEY", r"\bAIza[0-9A-Za-z_\-]{35}\b"),
    ("GH_PAT_CLASSIC", r"\bghp_[A-Za-z0-9]{36}\b"),
    ("GH_PAT_FINEGRAINED", r"\bgithub_pat_[A-Za-z0-9_]{82}\b"),
    ("STRIPE_LIVE_KEY", r"\bsk_live_[0-9A-Za-z]{24,}\b"),
    ("SLACK_TOKEN", r"\bxox[abpors]-[0-9A-Za-z\-]{10,48}\b"),
    ("ANTHROPIC_API_KEY", r"\bsk-ant-(?:api03|admin01)-[A-Za-z0-9_\-]{93,}\b"),
    ("OPENAI_API_KEY", r"\bsk-(?:proj-)?[A-Za-z0-9_\-]{20,}T3BlbkFJ[A-Za-z0-9_\-]{20,}\b"),
    ("PRIVATE_KEY_HEADER", r"-----BEGIN (?:RSA |EC |OPENSSH |DSA |PGP )?PRIVATE KEY-----"),
    ("NPM_TOKEN", r"\bnpm_[A-Za-z0-9]{36}\b"),
]

COMPILED_SECRETS = [(name, re.compile(rx)) for name, rx in SECRET_PATTERNS]
SKIP_DIRS = {".git", "build", ".gradle", "node_modules", "__pycache__", ".venv", "venv", "dist", "whisper.cpp"}


def strip_comments_and_strings(text: str) -> str:
    """
    Single-pass lexer that strips // and /* */ comments and blanks string/char literal
    bodies while preserving exact line count. Handles comment-like sequences inside
    strings (e.g. "text/*") without corrupting subsequent code.
    """
    out: list[str] = []
    i = 0
    n = len(text)
    in_line_comment = False
    block_depth = 0
    in_triple = False
    in_str = False
    in_char = False

    while i < n:
        ch = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        tri = text[i : i + 3]

        if in_line_comment:
            if ch == "\n":
                in_line_comment = False
                out.append("\n")
            i += 1
            continue

        if block_depth > 0:
            if ch == "/" and nxt == "*":
                block_depth += 1
                i += 2
            elif ch == "*" and nxt == "/":
                block_depth -= 1
                i += 2
            else:
                if ch == "\n":
                    out.append("\n")
                i += 1
            continue

        if in_triple:
            if tri == '"""':
                in_triple = False
                out.append('"""')
                i += 3
            else:
                if ch == "\n":
                    out.append("\n")
                i += 1
            continue

        if in_str:
            if ch == "\\":
                if nxt == "\n":
                    out.append("\n")
                i += 2
                continue
            if ch == '"':
                in_str = False
                out.append('"')
                i += 1
                continue
            if ch == "\n":
                in_str = False
                out.append("\n")
            i += 1
            continue

        if in_char:
            if ch == "\\":
                i += 2
                continue
            if ch == "'":
                in_char = False
                out.append("'")
                i += 1
                continue
            if ch == "\n":
                in_char = False
                out.append("\n")
            i += 1
            continue

        if ch == "/" and nxt == "/":
            in_line_comment = True
            i += 2
            continue
        if ch == "/" and nxt == "*":
            block_depth = 1
            i += 2
            continue
        if tri == '"""':
            in_triple = True
            out.append('"""')
            i += 3
            continue
        if ch == '"':
            in_str = True
            out.append('"')
            i += 1
            continue
        if ch == "'":
            in_char = True
            out.append("'")
            i += 1
            continue

        out.append(ch)
        i += 1

    return "".join(out)


def find_matching_delim(text: str, open_idx: int, open_ch: str, close_ch: str) -> int:
    """Return index of matching close_ch starting at open_idx, or -1 if unmatched."""
    depth = 0
    i = open_idx
    n = len(text)
    in_str = False
    in_triple = False
    in_char = False
    while i < n:
        ch = text[i]
        tri = text[i : i + 3]
        if in_triple:
            if tri == '"""':
                in_triple = False
                i += 3
                continue
            i += 1
            continue
        if in_str:
            if ch == "\\":
                i += 2
                continue
            if ch == '"':
                in_str = False
            i += 1
            continue
        if in_char:
            if ch == "\\":
                i += 2
                continue
            if ch == "'":
                in_char = False
            i += 1
            continue
        if tri == '"""':
            in_triple = True
            i += 3
            continue
        if ch == '"':
            in_str = True
            i += 1
            continue
        if ch == "'":
            in_char = True
            i += 1
            continue
        if ch == open_ch:
            depth += 1
        elif ch == close_ch:
            depth -= 1
            if depth == 0:
                return i
        i += 1
    return -1


def extract_when_branch_lhs(wbody: str) -> list[str]:
    """
    Extract top-level branch LHS patterns (text before `->` at nesting depth 0)
    from a `when (...) { ... }` body, ignoring branch RHS bodies.
    """
    branches: list[str] = []
    depth_b = depth_p = depth_k = 0
    line_buf: list[str] = []
    i = 0
    n = len(wbody)
    while i < n:
        ch = wbody[i]
        nxt = wbody[i + 1] if i + 1 < n else ""
        if depth_b == 0 and depth_p == 0 and depth_k == 0 and ch == "-" and nxt == ">":
            lhs = "".join(line_buf).strip()
            if lhs:
                branches.append(lhs)
            line_buf = []
            # Advance past `->` and skip the RHS statement/block
            i += 2
            while i < n and wbody[i] in " \t\n":
                i += 1
            if i < n and wbody[i] == "{":
                close_b = find_matching_delim(wbody, i, "{", "}")
                i = (close_b + 1) if close_b != -1 else n
            else:
                # Skip single-expression RHS until newline at depth 0
                rd_b = rd_p = rd_k = 0
                while i < n:
                    c2 = wbody[i]
                    if c2 == "{":
                        rd_b += 1
                    elif c2 == "}":
                        rd_b = max(0, rd_b - 1)
                    elif c2 == "(":
                        rd_p += 1
                    elif c2 == ")":
                        rd_p = max(0, rd_p - 1)
                    elif c2 == "[":
                        rd_k += 1
                    elif c2 == "]":
                        rd_k = max(0, rd_k - 1)
                    elif c2 == "\n" and rd_b == 0 and rd_p == 0 and rd_k == 0:
                        i += 1
                        break
                    i += 1
            continue
        if ch == "{":
            depth_b += 1
        elif ch == "}":
            depth_b = max(0, depth_b - 1)
        elif ch == "(":
            depth_p += 1
        elif ch == ")":
            depth_p = max(0, depth_p - 1)
        elif ch == "[":
            depth_k += 1
        elif ch == "]":
            depth_k = max(0, depth_k - 1)
        if depth_b == 0 and depth_p == 0 and depth_k == 0:
            line_buf.append(ch)
        i += 1
    return branches


def split_top_level_commas(text: str) -> list[str]:
    """Split text on commas at nesting depth 0 across <>, (), {}, []."""
    parts: list[str] = []
    buf: list[str] = []
    da = dp = db = dk = 0
    for ch in text:
        if ch == "<":
            da += 1
        elif ch == ">":
            da = max(0, da - 1)
        elif ch == "(":
            dp += 1
        elif ch == ")":
            dp = max(0, dp - 1)
        elif ch == "{":
            db += 1
        elif ch == "}":
            db = max(0, db - 1)
        elif ch == "[":
            dk += 1
        elif ch == "]":
            dk = max(0, dk - 1)
        if ch == "," and da == 0 and dp == 0 and db == 0 and dk == 0:
            parts.append("".join(buf))
            buf = []
        else:
            buf.append(ch)
    if buf:
        parts.append("".join(buf))
    return [p for p in parts if p.strip()]


def parse_params(param_block: str) -> list[tuple[str, str, bool]]:
    """
    Parse Kotlin parameter list into [(name, normalized_type, is_required), ...].
    A parameter is required if it has no top-level '=' default value and is not vararg.
    """
    result: list[tuple[str, str, bool]] = []
    for raw in split_top_level_commas(param_block):
        p = re.sub(r"@[A-Za-z0-9_.]+(?:\s*\([^)]*\))?", "", raw).strip()
        is_vararg = bool(re.search(r"\bvararg\b", p))
        m = re.match(r"^(?:(?:val|var|vararg|noinline|crossinline)\s+)*([A-Za-z_][A-Za-z0-9_]*)\s*:(.*)$", p, re.S)
        if not m:
            continue
        pname = m.group(1)
        rest = m.group(2).strip()
        da = dp = db = 0
        eq_idx = -1
        for i, ch in enumerate(rest):
            if ch == "<":
                da += 1
            elif ch == ">":
                da = max(0, da - 1)
            elif ch == "(":
                dp += 1
            elif ch == ")":
                dp = max(0, dp - 1)
            elif ch == "{":
                db += 1
            elif ch == "}":
                db = max(0, db - 1)
            elif ch == "=" and da == 0 and dp == 0 and db == 0:
                eq_idx = i
                break
        has_default = eq_idx != -1
        type_str = rest[:eq_idx].strip() if has_default else rest
        norm_type = re.sub(r"\s+", "", type_str)
        result.append((pname, norm_type, (not has_default) and (not is_vararg)))
    return result


def check_balanced_delimiters(text: str, rel_path: str) -> list[str]:
    """Check balanced {}, (), [] ignoring comments, strings, and char literals."""
    errors = []
    stack = []
    pairs = {"}": "{", ")": "(", "]": "["}
    i = 0
    n = len(text)
    line = 1
    in_line_comment = False
    block_depth = 0
    in_triple_str = False
    in_str = False
    in_char = False

    while i < n:
        ch = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        tri = text[i : i + 3]

        if ch == "\n":
            line += 1
            in_line_comment = False
            i += 1
            continue

        if in_line_comment:
            i += 1
            continue
        if block_depth > 0:
            if ch == "/" and nxt == "*":
                block_depth += 1
                i += 2
            elif ch == "*" and nxt == "/":
                block_depth -= 1
                i += 2
            else:
                i += 1
            continue
        if in_triple_str:
            if tri == '"""':
                in_triple_str = False
                i += 3
            else:
                i += 1
            continue
        if in_str:
            if ch == "\\":
                i += 2
                continue
            if ch == '"':
                in_str = False
            i += 1
            continue
        if in_char:
            if ch == "\\":
                i += 2
                continue
            if ch == "'":
                in_char = False
            i += 1
            continue

        if ch == "/" and nxt == "/":
            in_line_comment = True
            i += 2
            continue
        if ch == "/" and nxt == "*":
            block_depth = 1
            i += 2
            continue
        if tri == '"""':
            in_triple_str = True
            i += 3
            continue
        if ch == '"':
            in_str = True
            i += 1
            continue
        if ch == "'":
            in_char = True
            i += 1
            continue

        if ch in "{([":
            stack.append((ch, line))
        elif ch in "})]":
            if not stack or stack[-1][0] != pairs[ch]:
                errors.append(f"[ERROR] {rel_path}:{line} Unmatched closing delimiter '{ch}'")
                return errors
            stack.pop()
        i += 1

    if in_str:
        errors.append(f"[ERROR] {rel_path}:{line} Unterminated double-quoted string literal")
    if in_triple_str:
        errors.append(f"[ERROR] {rel_path}:{line} Unterminated triple-quoted string literal")
    if stack:
        ch, lno = stack[-1]
        errors.append(f"[ERROR] {rel_path}:{lno} Unclosed delimiter '{ch}'")
    return errors


def check_file_header_and_try_blocks(clean: str, rel_path: str) -> list[str]:
    """Catch stray prose/text before package/import, imports after declarations, and try without catch/finally."""
    issues: list[str] = []
    lines = clean.splitlines()
    seen_declaration = False
    for idx, raw in enumerate(lines, 1):
        s = raw.strip()
        if not s:
            continue
        if s.startswith("```"):
            issues.append(f"[ERROR] {rel_path}:{idx} Stray Markdown code fence '```' inside Kotlin file")
            continue
        if re.match(r"^import\s+[A-Za-z0-9_.*]+", s):
            if seen_declaration:
                issues.append(f"[ERROR] {rel_path}:{idx} Import statement appears after code/declarations (check for corrupt file header)")
            continue
        if re.match(r"^(@file:|package\s+)", s):
            continue
        if not seen_declaration:
            if not re.match(
                r"^(@[A-Za-z_]|(?:public|private|internal|protected|abstract|open|sealed|data|enum|annotation|value|inline|expect|actual|const|lateinit|suspend|override|operator|infix|tailrec|external|final)\b|(?:class|interface|object|fun|val|var|typealias)\b)",
                s,
            ):
                issues.append(f"[ERROR] {rel_path}:{idx} Invalid top-level syntax near file start: '{s[:60]}'")
            seen_declaration = True

    for m in re.finditer(r"\btry\s*\{", clean):
        brace_open = m.end() - 1
        brace_close = find_matching_delim(clean, brace_open, "{", "}")
        if brace_close == -1:
            continue
        after = clean[brace_close + 1 :].lstrip()
        if not re.match(r"^(?:catch\s*\(|finally\s*\{)", after):
            lno = clean[: m.start()].count("\n") + 1
            issues.append(f"[ERROR] {rel_path}:{lno} 'try' block is missing a following 'catch' or 'finally' clause")
    return issues


def build_repo_symbol_index(kt_files: list[Path], root: Path) -> dict:
    """
    Build a fast package-aware symbol index across all repo .kt files:
    - repo_packages: set of all package prefixes declared in the repo
    - exported_fqns: set of all declared FQNs (`pkg.Symbol`, `pkg.Outer.Inner`)
    - enums: unique EnumName -> set of entry names
    - callables_by_pkg: (pkg, name) -> list[(all_params_set, required_params_set)]
    - composables: set of repo-defined @Composable function names
    - sealed_subtypes: SealedName -> set of subtype names
    - top_level_decls: (pkg, sig_key) -> list[(rel_path, line)] for true duplicate detection
    """
    repo_packages: set[str] = set()
    exported_fqns: set[str] = set()
    enum_defs: dict[str, list[set[str]]] = defaultdict(list)
    callables_by_pkg: dict[tuple[str, str], list[tuple[set[str], set[str]]]] = defaultdict(list)
    composables: set[str] = set()
    sealed_subtypes: dict[str, set[str]] = defaultdict(set)
    top_level_decls: dict[tuple[str, str], list[tuple[str, int]]] = defaultdict(list)

    for path in kt_files:
        rel = str(path.relative_to(root))
        try:
            text = path.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        clean = strip_comments_and_strings(text)
        pkg_m = re.search(r"^\s*package\s+([A-Za-z0-9_.]+)", clean, re.M)
        pkg = pkg_m.group(1) if pkg_m else ""
        if pkg:
            repo_packages.add(pkg)

        # 1. Enum classes
        for m in re.finditer(r"\benum\s+class\s+([A-Z][A-Za-z0-9_]*)[^{]*\{", clean):
            enum_name = m.group(1)
            if pkg:
                exported_fqns.add(f"{pkg}.{enum_name}")
            open_idx = m.end() - 1
            close_idx = find_matching_delim(clean, open_idx, "{", "}")
            if close_idx == -1:
                continue
            entries_part = clean[open_idx + 1 : close_idx].split(";", 1)[0]
            entries: set[str] = set()
            for chunk in split_top_level_commas(entries_part):
                c = re.sub(r"@[A-Za-z0-9_.]+", "", chunk).strip()
                em = re.match(r"^([A-Za-z_][A-Za-z0-9_]*)\b", c)
                if em:
                    entries.add(em.group(1))
                    if pkg:
                        exported_fqns.add(f"{pkg}.{enum_name}.{em.group(1)}")
            if entries:
                enum_defs[enum_name].append(entries)

        # 2. Sealed classes / interfaces & their nested/top-level subtypes
        for m in re.finditer(r"\bsealed\s+(?:class|interface)\s+([A-Z][A-Za-z0-9_]*)\b", clean):
            sname = m.group(1)
            if pkg:
                exported_fqns.add(f"{pkg}.{sname}")
            brace_open = clean.find("{", m.end())
            between = clean[m.end() : brace_open] if brace_open != -1 else ""
            if brace_open != -1 and "\n\n" not in between and "class " not in between:
                brace_close = find_matching_delim(clean, brace_open, "{", "}")
                if brace_close != -1:
                    sbody = clean[brace_open + 1 : brace_close]
                    for sm in re.finditer(r"\b(?:data\s+)?(?:class|object)\s+([A-Z][A-Za-z0-9_]*)\b", sbody):
                        sub = sm.group(1)
                        if sub != "Companion":
                            sealed_subtypes[sname].add(sub)
                            if pkg:
                                exported_fqns.add(f"{pkg}.{sname}.{sub}")
            # Top-level subtypes in same file extending `: SealedName` (skip primary constructor parens!)
            for sm in re.finditer(r"\b(?:data\s+)?(?:class|object)\s+([A-Z][A-Za-z0-9_]*)\b", clean):
                sub = sm.group(1)
                if sub == sname or sub == "Companion":
                    continue
                pos = sm.end()
                while pos < len(clean) and clean[pos] in " \t\n":
                    pos += 1
                if pos < len(clean) and clean[pos] == "<":
                    end_a = find_matching_delim(clean, pos, "<", ">")
                    pos = (end_a + 1) if end_a != -1 else pos
                while pos < len(clean) and clean[pos] in " \t\n":
                    pos += 1
                if pos < len(clean) and clean[pos] == "(":
                    end_p = find_matching_delim(clean, pos, "(", ")")
                    pos = (end_p + 1) if end_p != -1 else pos
                header_tail = clean[pos : clean.find("\n", pos) if clean.find("\n", pos) != -1 else len(clean)]
                header_tail = header_tail.split("{", 1)[0]
                if re.search(rf":\s*[^{{]*\b{re.escape(sname)}\b", header_tail):
                    sealed_subtypes[sname].add(sub)
                    if pkg:
                        exported_fqns.add(f"{pkg}.{sub}")

        # 3. Data classes (primary constructor params & required params)
        for m in re.finditer(r"\bdata\s+class\s+([A-Z][A-Za-z0-9_]*)\s*(?:<[^>]*>\s*)?\(", clean):
            cls_name = m.group(1)
            if pkg:
                exported_fqns.add(f"{pkg}.{cls_name}")
            open_idx = m.end() - 1
            close_idx = find_matching_delim(clean, open_idx, "(", ")")
            if close_idx == -1:
                continue
            parsed = parse_params(clean[open_idx + 1 : close_idx])
            if parsed:
                all_p = {n for n, _, _ in parsed}
                req_p = {n for n, _, req in parsed if req}
                callables_by_pkg[(pkg, cls_name)].append((all_p, req_p))

        # 4. Top-level & direct-nested declarations (track enclosing type for `pkg.Outer.Inner`)
        lines = clean.splitlines()
        line_offsets: list[int] = []
        off = 0
        for l in lines:
            line_offsets.append(off)
            off += len(l) + 1

        depth = 0
        paren_depth = 0
        prev_was_composable = False
        type_stack: list[tuple[int, str]] = []  # (brace_depth_entered, type_name)
        pending_type: str | None = None
        for line_idx, line in enumerate(lines, 1):
            stripped = line.strip()
            if "@Composable" in stripped:
                prev_was_composable = True
            if depth == 0:
                is_private = bool(re.match(r"^\s*private\b", line))
                is_expect_actual = bool(re.match(r"^\s*(?:expect|actual)\b", line))
                fm = re.match(
                    r"^\s*(?:@[A-Za-z0-9_.]+(?:\([^)]*\))?\s+)*(?:(?:public|internal|private|inline|suspend|override|operator|infix|expect|actual)\s+)*fun\s+(?!interface\b)(?:<[^>]*>\s+)?(?:[A-Za-z0-9_<>.,?\s]+\.)?([A-Za-z_][A-Za-z0-9_]*)\s*\(",
                    line,
                )
                if fm:
                    pending_type = None
                    fn_name = fm.group(1)
                    is_ext = bool(
                        re.match(
                            r"^\s*(?:@[A-Za-z0-9_.]+(?:\([^)]*\))?\s+)*(?:(?:public|internal|private|inline|suspend|override|operator|infix|expect|actual)\s+)*fun\s+(?:<[^>]*>\s+)?[A-Za-z0-9_<>?]+\.",
                            line,
                        )
                    )
                    if pkg:
                        exported_fqns.add(f"{pkg}.{fn_name}")
                    if prev_was_composable:
                        composables.add(fn_name)
                    paren_open = clean.find("(", line_offsets[line_idx - 1])
                    if paren_open != -1:
                        paren_close = find_matching_delim(clean, paren_open, "(", ")")
                        if paren_close != -1:
                            parsed = parse_params(clean[paren_open + 1 : paren_close])
                            if parsed and not is_ext:
                                all_p = {n for n, _, _ in parsed}
                                req_p = {n for n, _, req in parsed if req}
                                callables_by_pkg[(pkg, fn_name)].append((all_p, req_p))
                            if not is_private and not is_ext and not is_expect_actual and "/test/" not in rel.replace("\\", "/"):
                                sig = ",".join(t for _, t, _ in parsed)
                                top_level_decls[(pkg, f"fun:{fn_name}({sig})")].append((rel, line_idx))
                    prev_was_composable = False
                else:
                    cm = re.match(
                        r"^\s*(?:(?:public|internal|private|sealed|data|enum|abstract|open|value|annotation|expect|actual|fun)\s+)*(class|interface|object|typealias)\s+([A-Z][A-Za-z0-9_]*)\b",
                        line,
                    )
                    if cm:
                        tname = cm.group(2)
                        pending_type = tname if cm.group(1) != "typealias" else None
                        if pkg:
                            exported_fqns.add(f"{pkg}.{tname}")
                        if not is_private and not is_expect_actual and "/test/" not in rel.replace("\\", "/"):
                            top_level_decls[(pkg, f"type:{tname}")].append((rel, line_idx))
                    vm = re.match(
                        r"^\s*(?:(?:public|internal|private|const|lateinit)\s+)*(?:val|var)\s+([A-Za-z_][A-Za-z0-9_]*)\b",
                        line,
                    )
                    if vm and paren_depth == 0:
                        pending_type = None
                        if pkg:
                            exported_fqns.add(f"{pkg}.{vm.group(1)}")
                    if stripped and not stripped.startswith("@"):
                        prev_was_composable = False
            elif type_stack and pkg:
                prefix_fqn = ".".join([pkg] + [t for _, t in type_stack])
                nested_cm = re.match(
                    r"^\s*(?:(?:public|internal|private|sealed|data|enum|abstract|open|value|annotation|inner|fun)\s+)*(class|interface|object|typealias)\s+([A-Z][A-Za-z0-9_]*)\b",
                    line,
                )
                if nested_cm:
                    ntname = nested_cm.group(2)
                    exported_fqns.add(f"{prefix_fqn}.{ntname}")
                    if nested_cm.group(1) != "typealias":
                        pending_type = ntname
                else:
                    nested_fm = re.match(
                        r"^\s*(?:@[A-Za-z0-9_.]+(?:\([^)]*\))?\s+)*(?:(?:public|internal|private|inline|suspend|override|operator|infix)\s+)*fun\s+(?!interface\b)(?:<[^>]*>\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*\(",
                        line,
                    )
                    if nested_fm:
                        exported_fqns.add(f"{prefix_fqn}.{nested_fm.group(1)}")
                    else:
                        nested_vm = re.match(
                            r"^\s*(?:(?:public|internal|private|const|lateinit|override)\s+)*(?:val|var)\s+([A-Za-z_][A-Za-z0-9_]*)\b",
                            line,
                        )
                        if nested_vm:
                            exported_fqns.add(f"{prefix_fqn}.{nested_vm.group(1)}")

            opens = line.count("{")
            closes = line.count("}")
            if opens > 0 and pending_type is not None:
                type_stack.append((depth + 1, pending_type))
                pending_type = None
            depth = max(0, depth + opens - closes)
            paren_depth = max(0, paren_depth + line.count("(") - line.count(")"))
            while type_stack and depth < type_stack[-1][0]:
                type_stack.pop()

    unique_enums = {k: v[0] for k, v in enum_defs.items() if len(v) == 1}
    repo_root_prefixes = {".".join(p.split(".")[:2]) for p in repo_packages if len(p.split(".")) >= 2}

    return {
        "repo_packages": repo_packages,
        "repo_root_prefixes": repo_root_prefixes,
        "exported_fqns": exported_fqns,
        "enums": unique_enums,
        "callables_by_pkg": callables_by_pkg,
        "composables": composables,
        "sealed_subtypes": {k: v for k, v in sealed_subtypes.items() if len(v) >= 2},
        "top_level_decls": top_level_decls,
    }


def check_cross_file_contracts(
    clean: str,
    rel: str,
    pkg: str,
    imports: list[tuple[int, str, str]],
    sym_index: dict,
) -> list[str]:
    """
    Package/import-scoped cross-file checks:
    1. Unresolved repo-internal imports.
    2. Unresolved Enum.CONSTANT references.
    3. Unknown named args & omitted required params on same-package or repo-imported symbols
       (ignoring third-party imports and local/member function shadows).
    4. Non-exhaustive `when` blocks over repo-defined sealed hierarchies & Kotlin 2.1 when-guards.
    """
    issues: list[str] = []
    repo_root_prefixes: set[str] = sym_index["repo_root_prefixes"]
    exported_fqns: set[str] = sym_index["exported_fqns"]
    enums: dict[str, set[str]] = sym_index["enums"]
    callables_by_pkg: dict[tuple[str, str], list[tuple[set[str], set[str]]]] = sym_index["callables_by_pkg"]
    sealed_subtypes: dict[str, set[str]] = sym_index["sealed_subtypes"]

    imported_fqn_by_leaf: dict[str, str] = {}
    for idx, imp, leaf in imports:
        if imp.endswith(".*"):
            continue
        imported_fqn_by_leaf[leaf] = imp
        if any(imp.startswith(pref + ".") for pref in repo_root_prefixes):
            if leaf in ("R", "BuildConfig") or ".R." in imp or imp.endswith(".R"):
                continue
            if imp not in exported_fqns:
                issues.append(f"[ERROR] {rel}:{idx} Unresolved repo-internal import '{imp}'")

    local_shadows: set[str] = set()
    for m in re.finditer(r"\b(?:fun|class|interface|object)\s+(?:<[^>]*>\s+)?([A-Za-z_][A-Za-z0-9_]*)\b", clean):
        local_shadows.add(m.group(1))

    # 2. Enum constant references: EnumName.MEMBER
    if enums:
        for m in re.finditer(r"\b([A-Z][A-Za-z0-9_]*)\.([A-Z][A-Z0-9_]+)\b", clean):
            ename, member = m.group(1), m.group(2)
            if ename in enums and member not in enums[ename] and member not in ENUM_BUILTINS:
                imp_fqn = imported_fqn_by_leaf.get(ename)
                if imp_fqn and not any(imp_fqn.startswith(pref + ".") for pref in repo_root_prefixes):
                    continue
                lno = clean[: m.start()].count("\n") + 1
                issues.append(
                    f"[ERROR] {rel}:{lno} Unresolved enum constant '{ename}.{member}' (valid: {sorted(enums[ename])[:6]})"
                )

    # 3. Package/import-scoped named-arg & required-param checks
    for m in re.finditer(r"(?<![.\w])([A-Za-z_][A-Za-z0-9_]*)\s*\(", clean):
        name = m.group(1)
        prefix = clean[max(0, m.start() - 25) : m.start()]
        if re.search(r"\b(?:fun|class|interface|object)\s+$", prefix):
            continue

        imp_fqn = imported_fqn_by_leaf.get(name)
        target_overloads: list[tuple[set[str], set[str]]] | None = None
        if imp_fqn:
            if not any(imp_fqn.startswith(pref + ".") for pref in repo_root_prefixes):
                continue
            target_pkg = imp_fqn.rsplit(".", 1)[0]
            target_overloads = callables_by_pkg.get((target_pkg, name))
        elif (pkg, name) in callables_by_pkg:
            target_overloads = callables_by_pkg.get((pkg, name))
        else:
            continue

        if not target_overloads:
            continue
        if imp_fqn and name in local_shadows:
            continue

        open_idx = m.end() - 1
        close_idx = find_matching_delim(clean, open_idx, "(", ")")
        if close_idx == -1:
            continue
        arg_block = clean[open_idx + 1 : close_idx]
        top_args = split_top_level_commas(arg_block)

        named_passed: set[str] = set()
        positional_count = 0
        for arg in top_args:
            nm = re.match(r"^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=(?!=)", arg)
            if nm:
                named_passed.add(nm.group(1))
            else:
                positional_count += 1

        after_paren = clean[close_idx + 1 :].lstrip()
        has_trailing_lambda = after_paren.startswith("{")
        total_args = len(top_args) + (1 if has_trailing_lambda else 0)

        union_all = set().union(*(all_p for all_p, _ in target_overloads))
        for pname in sorted(named_passed):
            if pname not in union_all:
                lno = clean[: m.start()].count("\n") + 1
                issues.append(
                    f"[ERROR] {rel}:{lno} Unknown named argument '{pname}=' in call to '{name}(...)' (expected one of {sorted(union_all)[:8]})"
                )

        if len(target_overloads) == 1 and positional_count == 0 and not has_trailing_lambda and named_passed:
            _, req_p = target_overloads[0]
            missing_req = sorted(req_p - named_passed)
            if missing_req:
                lno = clean[: m.start()].count("\n") + 1
                issues.append(
                    f"[ERROR] {rel}:{lno} Call to '{name}(...)' omits required parameter(s): {missing_req}"
                )
        elif len(target_overloads) == 1 and total_args < len(target_overloads[0][1]):
            lno = clean[: m.start()].count("\n") + 1
            issues.append(
                f"[ERROR] {rel}:{lno} Call to '{name}(...)' passes {total_args} arg(s), fewer than {len(target_overloads[0][1])} required parameter(s)"
            )

    # 4. `when (...) { ... }` top-level branch LHS checks: Kotlin 2.1 guards & sealed exhaustiveness
    for wm in re.finditer(r"\bwhen\s*\(", clean):
        paren_open = wm.end() - 1
        paren_close = find_matching_delim(clean, paren_open, "(", ")")
        if paren_close == -1:
            continue
        pos = paren_close + 1
        while pos < len(clean) and clean[pos] in " \t\n":
            pos += 1
        if pos >= len(clean) or clean[pos] != "{":
            continue
        open_idx = pos
        close_idx = find_matching_delim(clean, open_idx, "{", "}")
        if close_idx == -1:
            continue
        wbody = clean[open_idx + 1 : close_idx]
        branch_lhs_list = extract_when_branch_lhs(wbody)
        if not branch_lhs_list:
            continue
        lno = clean[: wm.start()].count("\n") + 1

        # 4a. Kotlin 2.1 guard condition on a branch LHS (e.g. `is Foo if x > 0 ->`)
        for lhs in branch_lhs_list:
            if re.search(r"\bif\b", lhs) and not lhs.lstrip().startswith("if"):
                issues.append(
                    f"[ERROR] {rel}:{lno} Kotlin 2.1+ guard condition in when-branch ('{lhs[:50]}') is unsupported on Kotlin 1.9.24 (K1)"
                )
                break

        # 4b. Non-exhaustive `when` over repo-defined sealed hierarchies (branch LHS only)
        if sealed_subtypes and not any(re.search(r"\belse\b", lhs) for lhs in branch_lhs_list):
            lhs_joined = "\n".join(branch_lhs_list)
            for sname, subtypes in sealed_subtypes.items():
                matched = {
                    sub
                    for sub in subtypes
                    if re.search(rf"(?:\bis\s+(?:{re.escape(sname)}\.)?{re.escape(sub)}\b|\b{re.escape(sname)}\.{re.escape(sub)}\b)", lhs_joined)
                }
                if len(matched) >= 2 and len(matched) < len(subtypes):
                    missing = sorted(subtypes - matched)
                    issues.append(
                        f"[ERROR] {rel}:{lno} Non-exhaustive 'when' over sealed '{sname}' (missing branch(es): {missing[:5]})"
                    )

    return issues


def check_d8_and_composable_blocks(clean: str, rel: str, composables: set[str]) -> list[str]:
    """
    Brace-balanced checks for:
    1. D8 `$NON_LOCAL_RETURN$` bare `return` inside inline lambdas in `@Composable` files.
    2. `@Composable` calls inside non-`@Composable` callbacks/draw blocks.
    """
    issues: list[str] = []

    if "@Composable" in clean:
        inline_rx = re.compile(rf"\b(?:{'|'.join(INLINE_LAMBDA_NAMES)})\s*(?:\([^)]*\)\s*)?\{{")
        for m in inline_rx.finditer(clean):
            open_idx = m.end() - 1
            close_idx = find_matching_delim(clean, open_idx, "{", "}")
            if close_idx == -1:
                continue
            block = clean[open_idx + 1 : close_idx]
            rm = re.search(r"\breturn\b(?!\s*@)", block)
            if rm:
                lno = clean[: open_idx + 1 + rm.start()].count("\n") + 1
                issues.append(
                    f"[WARN] {rel}:{lno} Non-local 'return' inside inline lambda in @Composable file can trigger D8 '$NON_LOCAL_RETURN$' dex failure (use labeled return@label or a for-loop)"
                )

    builtin_comp_rx = re.compile(
        r"\b(?:stringResource|colorResource|painterResource|pluralStringResource|LaunchedEffect|DisposableEffect|SideEffect|remember|rememberSaveable|rememberCoroutineScope)\s*\(|\bMaterialTheme\.|\bLocal[A-Z][A-Za-z0-9_]*\.current\b"
    )
    for m in NON_COMPOSABLE_CALLBACKS.finditer(clean):
        open_idx = m.end() - 1
        close_idx = find_matching_delim(clean, open_idx, "{", "}")
        if close_idx == -1:
            continue
        block = clean[open_idx + 1 : close_idx]
        hit = builtin_comp_rx.search(block)
        if hit:
            lno = clean[: open_idx + 1 + hit.start()].count("\n") + 1
            issues.append(
                f"[ERROR] {rel}:{lno} @Composable call '{hit.group(0).strip()}' inside non-@Composable callback/draw block"
            )
            continue
        for cname in composables:
            cm = re.search(rf"(?<![.\w]){re.escape(cname)}\s*\(", block)
            if cm:
                lno = clean[: open_idx + 1 + cm.start()].count("\n") + 1
                issues.append(
                    f"[ERROR] {rel}:{lno} Repo @Composable '{cname}(...)' invoked inside non-@Composable callback/draw block"
                )
                break

    return issues


def collect_xml_resources(root: Path) -> tuple[set[str], set[str], set[str], set[str], list[str]]:
    """Collect string keys (all strings*.xml), drawables, xml resources, and style names from res/."""
    string_keys: set[str] = set()
    drawables: set[str] = set()
    xml_files: set[str] = set()
    styles: set[str] = set()
    issues: list[str] = []

    for xml_path in root.rglob("strings*.xml"):
        if any(p in SKIP_DIRS for p in xml_path.parts):
            continue
        try:
            tree = ET.parse(xml_path)
            seen = set()
            for elem in tree.getroot().findall("string"):
                name = elem.attrib.get("name")
                if name:
                    if name in seen:
                        issues.append(f"[ERROR] {xml_path.relative_to(root)} Duplicate string key '{name}'")
                    seen.add(name)
                    string_keys.add(name)
        except ET.ParseError as exc:
            issues.append(f"[ERROR] {xml_path.relative_to(root)} Invalid XML: {exc}")

    for res_dir in root.rglob("res"):
        if not res_dir.is_dir() or any(p in SKIP_DIRS for p in res_dir.parts):
            continue
        for sub in res_dir.iterdir():
            if not sub.is_dir():
                continue
            if sub.name.startswith("drawable") or sub.name.startswith("mipmap"):
                for asset in sub.iterdir():
                    if asset.is_file():
                        drawables.add(asset.stem)
            elif sub.name.startswith("xml"):
                for xf in sub.iterdir():
                    if xf.is_file():
                        xml_files.add(xf.stem)
            elif sub.name.startswith("values"):
                for vf in sub.glob("*.xml"):
                    try:
                        tree = ET.parse(vf)
                        for st in tree.getroot().findall("style"):
                            sname = st.attrib.get("name")
                            if sname:
                                styles.add(sname)
                    except ET.ParseError:
                        pass

    return string_keys, drawables, xml_files, styles, issues


def check_manifest(root: Path, allow_permissions: bool, xml_files: set[str], styles: set[str]) -> tuple[list[str], set[str]]:
    issues: list[str] = []
    declared_perms: set[str] = set()
    for manifest in root.rglob("AndroidManifest.xml"):
        if any(p in SKIP_DIRS for p in manifest.parts):
            continue
        rel = manifest.relative_to(root)
        try:
            tree = ET.parse(manifest)
            root_el = tree.getroot()
            for perm in root_el.findall("uses-permission"):
                if perm.attrib.get("{http://schemas.android.com/tools}node") == "remove":
                    continue
                name = perm.attrib.get(f"{ANDROID_NS}name", "unknown")
                declared_perms.add(name)
                if not allow_permissions:
                    issues.append(f"[WARN] {rel} Declares uses-permission '{name}'")

            raw_text = manifest.read_text(encoding="utf-8", errors="replace")
            for m in re.finditer(r"@xml/([A-Za-z0-9_]+)", raw_text):
                if m.group(1) not in xml_files:
                    issues.append(f"[ERROR] {rel} References missing @xml/{m.group(1)} resource")
            if styles:
                for m in re.finditer(r"@style/([A-Za-z0-9_.]+)", raw_text):
                    sname = m.group(1)
                    if not sname.startswith(("Theme.AppCompat", "Theme.Material", "Theme.DeviceDefault")) and sname not in styles:
                        issues.append(f"[ERROR] {rel} References missing @style/{sname} resource")

            app = root_el.find("application")
            if app is not None:
                if app.attrib.get(f"{ANDROID_NS}debuggable") == "true":
                    issues.append(f"[ERROR] {rel} Hardcoded android:debuggable=\"true\" in manifest")
                if app.attrib.get(f"{ANDROID_NS}usesCleartextTraffic") == "true":
                    issues.append(f"[WARN] {rel} Declares android:usesCleartextTraffic=\"true\"")

                for tag in ("activity", "service", "receiver", "provider"):
                    for comp in app.findall(tag):
                        exported = comp.attrib.get(f"{ANDROID_NS}exported")
                        perm = comp.attrib.get(f"{ANDROID_NS}permission")
                        comp_name = comp.attrib.get(f"{ANDROID_NS}name", tag)
                        is_launcher = any(
                            act.attrib.get(f"{ANDROID_NS}name") == "android.intent.action.MAIN"
                            for intent in comp.findall("intent-filter")
                            for act in intent.findall("action")
                        )
                        if exported == "true" and not perm and not is_launcher:
                            issues.append(
                                f"[WARN] {rel} Exported {tag} '{comp_name}' without android:permission guard"
                            )
        except ET.ParseError as exc:
            issues.append(f"[ERROR] {rel} Invalid XML: {exc}")
    return issues, declared_perms


def check_github_workflows(root: Path, declared_perms: set[str]) -> list[str]:
    issues = []
    wf_dir = root / ".github" / "workflows"
    if not wf_dir.is_dir():
        return issues
    for wf in list(wf_dir.glob("*.yml")) + list(wf_dir.glob("*.yaml")):
        rel = wf.relative_to(root)
        text = wf.read_text(encoding="utf-8", errors="replace")
        if "pull_request_target" in text and re.search(r"ref:\s*.*(?:pull_request\.head|head_ref)", text):
            issues.append(f"[ERROR] {rel}: pull_request_target checks out untrusted PR head code")
        for idx, line in enumerate(text.splitlines(), 1):
            if re.search(r"\$\{\{\s*github\.event\.(?:issue|pull_request|comment)\.(?:title|body)", line):
                issues.append(f"[WARN] {rel}:{idx} Direct shell interpolation of untrusted github.event text")
            if re.search(r"\bfind\b.*(?<!\\)\(\s*-name\b", line):
                issues.append(f"[ERROR] {rel}:{idx} Unescaped '(' in find command (use '\\(' and '\\)' in bash)")
        if "uses-permission" in text or "RECORD_AUDIO" in text or "INTERNET" in text:
            for perm in sorted(declared_perms):
                short = perm.split(".")[-1]
                if short not in ("INTERNET",) and short not in text and "allow" in text.lower():
                    issues.append(
                        f"[WARN] {rel}: Manifest declares '{perm}' which is not mentioned in workflow permission check"
                    )
    return issues


def check_native_and_jni_contracts(root: Path) -> list[str]:
    issues: list[str] = []

    for cmake in sorted(root.rglob("CMakeLists.txt")):
        if any(part in SKIP_DIRS for part in cmake.parts):
            continue
        rel = cmake.relative_to(root)
        txt = cmake.read_text(encoding="utf-8", errors="replace")
        if re.search(r"add_library\s*\([^)]*\bSHARED\b", txt):
            if "max-page-size=16384" not in txt or "common-page-size=16384" not in txt:
                issues.append(
                    f"[ERROR] {rel}: SHARED native library missing 16 KB ELF alignment flags "
                    "(-Wl,-z,max-page-size=16384 and -Wl,-z,common-page-size=16384)"
                )

    app_gradle = root / "app" / "build.gradle.kts"
    sherpa_adapter = root / "app" / "src" / "main" / "kotlin" / "com" / "projectmediapro" / "feature" / "captions" / "SherpaNativeBridgeAdapter.kt"
    if app_gradle.is_file() and sherpa_adapter.is_file():
        gtxt = app_gradle.read_text(encoding="utf-8", errors="replace")
        if "sherpa-onnx" not in gtxt:
            issues.append("[ERROR] app/build.gradle.kts: Missing sherpa-onnx AAR dependency while SherpaNativeBridgeAdapter.kt is present")
        if "arm64-v8a" not in gtxt:
            issues.append("[ERROR] app/build.gradle.kts: Missing arm64-v8a ABI packaging configuration")

    cpp_dir = root / "app" / "src" / "main" / "cpp"
    if cpp_dir.is_dir():
        jni_funcs: dict[str, int] = {}
        for cpp in sorted(cpp_dir.glob("*.cpp")) + sorted(cpp_dir.glob("*.c")):
            ctext = strip_comments_and_strings(cpp.read_text(encoding="utf-8", errors="replace"))
            for m in re.finditer(r"\b(Java_[A-Za-z0-9_]+)\s*\(([^)]*)\)", ctext, re.S):
                sym = m.group(1)
                params_raw = m.group(2).strip()
                pcount = 0 if not params_raw or params_raw == "void" else len([x for x in params_raw.split(",") if x.strip()])
                jni_funcs[sym] = pcount

        if jni_funcs:
            for kt in sorted((root / "app" / "src" / "main").rglob("*.kt")):
                ktext = strip_comments_and_strings(kt.read_text(encoding="utf-8", errors="replace"))
                if "external fun " not in ktext:
                    continue
                pkg_m = re.search(r"^\s*package\s+([A-Za-z0-9_.]+)", ktext, re.M)
                cls_m = re.search(r"\b(?:object|class)\s+([A-Za-z0-9_]+)", ktext)
                if not pkg_m or not cls_m:
                    continue
                pkg_jni = pkg_m.group(1).replace("_", "_1").replace(".", "_")
                cls_jni = cls_m.group(1).replace("_", "_1")
                prefix = f"Java_{pkg_jni}_{cls_jni}_"
                if not any(s.startswith(prefix) for s in jni_funcs):
                    continue
                rel_kt = kt.relative_to(root)
                for fm in re.finditer(r"\bexternal\s+fun\s+([A-Za-z0-9_]+)\s*\(([^)]*)\)", ktext, re.S):
                    fname = fm.group(1)
                    fparams = fm.group(2).strip()
                    kt_arity = 0 if not fparams else len([x for x in fparams.split(",") if x.strip()])
                    expected_sym = prefix + fname.replace("_", "_1")
                    lno = ktext[: fm.start()].count("\n") + 1
                    if expected_sym not in jni_funcs:
                        issues.append(
                            f"[ERROR] {rel_kt}:{lno} JNI drift: external fun '{fname}' has no matching '{expected_sym}' in app/src/main/cpp"
                        )
                    elif jni_funcs[expected_sym] != kt_arity + 2:
                        issues.append(
                            f"[ERROR] {rel_kt}:{lno} JNI arity mismatch for '{fname}': Kotlin has {kt_arity} param(s) (expecting {kt_arity + 2} C params), C++ has {jni_funcs[expected_sym]}"
                        )

    return issues


def scan_secrets(root: Path, scoped_files: list[Path] | None = None) -> list[str]:
    issues = []
    text_exts = {".kt", ".java", ".xml", ".json", ".yml", ".yaml", ".properties", ".gradle", ".kts", ".js", ".ts", ".py", ".env"}
    candidates = scoped_files if scoped_files is not None else list(root.rglob("*"))
    for path in candidates:
        if not path.is_file() or any(p in SKIP_DIRS for p in path.parts):
            continue
        if path.suffix.lower() not in text_exts and path.name != ".env":
            continue
        try:
            if path.stat().st_size > 2 * 1024 * 1024:
                continue
            text = path.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        rel = path.relative_to(root)
        for idx, line in enumerate(text.splitlines(), 1):
            for name, rx in COMPILED_SECRETS:
                if rx.search(line):
                    issues.append(f"[ERROR] {rel}:{idx} Possible hardcoded secret ({name}, value masked)")
    return issues


def scan_kotlin_file(
    path: Path,
    root: Path,
    string_keys: set[str],
    drawables: set[str],
    min_sdk: int,
    sym_index: dict,
) -> list[str]:
    rel = str(path.relative_to(root))
    text = path.read_text(encoding="utf-8", errors="replace")
    clean = strip_comments_and_strings(text)
    lines = text.splitlines()
    issues: list[str] = []

    pkg_m = re.search(r"^\s*package\s+([A-Za-z0-9_.]+)", clean, re.M)
    pkg = pkg_m.group(1) if pkg_m else ""

    issues.extend(check_balanced_delimiters(text, rel))
    issues.extend(check_file_header_and_try_blocks(clean, rel))
    for idx, line in enumerate(lines, 1):
        if re.search(r'(?<!")""[A-Za-z_][A-Za-z0-9_]*""(?!")', line):
            issues.append(f"[ERROR] {rel}:{idx} Likely unescaped double quotes inside string literal (script-generator bug)")

    imports: list[tuple[int, str, str]] = []
    seen_imports: set[str] = set()
    has_media3 = False
    has_androidx_optin_import = False
    non_import_lines: list[str] = []

    for idx, line in enumerate(lines, 1):
        m = re.match(r"^\s*import\s+([A-Za-z0-9_.*]+)(?:\s+as\s+([A-Za-z0-9_]+))?", line)
        if not m:
            non_import_lines.append(line)
            continue
        imp = m.group(1)
        alias = m.group(2)
        if imp == "androidx.compose.foundation.layout.weight":
            issues.append(
                f"[ERROR] {rel}:{idx} Do not import internal 'androidx.compose.foundation.layout.weight' (use RowScope/ColumnScope.weight directly)"
            )
        if imp.endswith(".*"):
            issues.append(f"[ERROR] {rel}:{idx} Wildcard import '{imp}' (use explicit imports)")
        if imp in seen_imports:
            issues.append(f"[ERROR] {rel}:{idx} Duplicate import '{imp}'")
        seen_imports.add(imp)
        leaf = alias if alias else imp.split(".")[-1]
        imports.append((idx, imp, leaf))
        if imp.startswith("androidx.media3."):
            has_media3 = True
        if imp == "androidx.annotation.OptIn":
            has_androidx_optin_import = True

    body_text = "\n".join(non_import_lines)
    for idx, imp, leaf in imports:
        if imp.endswith(".*") or leaf in IMPLICIT_KOTLIN_IMPORTS:
            continue
        if not re.search(rf"\b{re.escape(leaf)}\b", body_text):
            issues.append(f"[WARN] {rel}:{idx} Potentially unused import '{imp}'")

    if has_media3 or "androidx.media3." in text:
        has_androidx_optin_use = bool(
            re.search(r"@(?:file:)?androidx\.annotation\.OptIn\s*\([^)]*UnstableApi::class", text)
            or (has_androidx_optin_import and re.search(r"@(?:file:)?OptIn\s*\([^)]*UnstableApi::class", text))
            or re.search(r"@(?:androidx\.media3\.common\.util\.)?UnstableApi\b", text)
        )
        has_wrong_kotlin_optin = (
            not has_androidx_optin_import
            and bool(re.search(r"@(?:file:)?OptIn\s*\([^)]*UnstableApi::class", text))
        )
        if has_wrong_kotlin_optin:
            issues.append(
                f"[ERROR] {rel}: Uses kotlin.OptIn(UnstableApi::class) instead of androidx.annotation.OptIn(UnstableApi::class) -- fails Android Lint UnsafeOptInUsageError"
            )
        elif not has_androidx_optin_use:
            issues.append(
                f"[ERROR] {rel}: Imports androidx.media3.* without @androidx.annotation.OptIn(UnstableApi::class) -- high risk of Android Lint UnsafeOptInUsageError"
            )

    for m in re.finditer(r"\bqueueInputBuffer\s*\(([^)]+)\)", clean):
        if "SAMPLE_FLAG_" in m.group(1) or "sampleFlags" in m.group(1):
            lno = clean[: m.start()].count("\n") + 1
            issues.append(
                f"[ERROR] {rel}:{lno} Passing MediaExtractor sampleFlags/SAMPLE_FLAG_* to MediaCodec.queueInputBuffer fails Android Lint WrongConstant (map to MediaCodec.BUFFER_FLAG_*)"
            )

    issues.extend(check_d8_and_composable_blocks(clean, rel, sym_index["composables"]))

    used_exp_m3 = [sym for sym in MATERIAL3_EXPERIMENTAL if re.search(rf"\b{sym}\s*\(", clean)]
    if used_exp_m3 and "ExperimentalMaterial3Api" not in text:
        issues.append(
            f"[ERROR] {rel}: Uses experimental Material3 composable(s) {used_exp_m3[:3]} without @OptIn(ExperimentalMaterial3Api::class)"
        )

    if re.search(r"\bGlobalScope\s*\.\s*(?:launch|async)\b", clean):
        issues.append(f"[ERROR] {rel}: GlobalScope used (leaks across lifecycle; use viewModelScope or structured scope)")
    if re.search(r"\.\s*collectAsState\s*\(", clean) and "collectAsStateWithLifecycle" not in clean:
        issues.append(f"[WARN] {rel}: Uses collectAsState() instead of lifecycle-aware collectAsStateWithLifecycle()")
    if re.search(r"\bLazy(?:Column|Row)\b", clean):
        for m in re.finditer(r"\bitems\s*\(([^)]{1,120})\)", clean):
            arg_str = m.group(1)
            if "key" not in arg_str and not re.match(r"^\s*\d+\s*$", arg_str):
                issues.append(f"[WARN] {rel}: LazyColumn/LazyRow items(...) without explicit key parameter")
                break

    for pattern, msg in VERSION_MISMATCH_PATTERNS:
        if re.search(pattern, clean):
            issues.append(f"[ERROR] {rel}: {msg}")

    for idx, clean_line in enumerate(clean.splitlines(), 1):
        if "!!" in clean_line:
            issues.append(f"[ERROR] {rel}:{idx} Non-null assertion '!!' found")
    for idx, line in enumerate(lines, 1):
        if re.search(r"\b(TODO|FIXME)\b", line):
            issues.append(f"[ERROR] {rel}:{idx} Leftover TODO/FIXME found")

    if re.search(r"catch\s*\(\s*\w+\s*:\s*(?:Exception|Throwable)\s*\)", clean):
        if ("suspend " in clean or "launch" in clean or "async" in clean) and "CancellationException" not in clean:
            issues.append(
                f"[WARN] {rel}: Catches Exception/Throwable in coroutine context without rethrowing CancellationException"
            )

    def _enclosing_scope_slice(src: str, pos: int) -> str:
        # Walk backward to the nearest enclosing function declaration (or up to 60 lines)
        # and forward to the matching closing brace of that function/block.
        line_start = src.rfind("\n", 0, pos)
        prefix = src[:pos]
        fun_matches = list(re.finditer(r"\bfun\s+[A-Za-z0-9_<>.]+\s*\(", prefix))
        if fun_matches:
            scope_start = fun_matches[-1].start()
            # Walk up only through contiguous annotation / modifier / blank lines above the fun
            # so we pick up @RequiresApi without bleeding into a preceding function body.
            line_begin = src.rfind("\n", 0, scope_start) + 1
            scope_start = line_begin
            for _ in range(5):
                if scope_start == 0:
                    break
                prev_end = scope_start - 1
                prev_begin = src.rfind("\n", 0, prev_end) + 1
                prev_line = src[prev_begin:prev_end].strip()
                if prev_line == "" or prev_line.startswith("@"):
                    scope_start = prev_begin
                else:
                    break
        else:
            # Fallback to 30 lines before match.
            scope_start = line_start if line_start >= 0 else 0
            for _ in range(30):
                prev_nl = src.rfind("\n", 0, max(0, scope_start - 1))
                if prev_nl < 0:
                    scope_start = 0
                    break
                scope_start = prev_nl + 1
        brace_open = -1
        if fun_matches:
            # Skip past the function parameter list (...) so default-arg lambdas don't fool brace matching.
            p_depth = 1
            scan_i = fun_matches[-1].end()
            while scan_i < len(src) and p_depth > 0:
                if src[scan_i] == "(":
                    p_depth += 1
                elif src[scan_i] == ")":
                    p_depth -= 1
                scan_i += 1
            brace_open = src.find("{", scan_i)
        if brace_open >= 0 and brace_open <= pos:
            depth = 0
            scope_end = len(src)
            for idx_ch in range(brace_open, len(src)):
                ch = src[idx_ch]
                if ch == "{":
                    depth += 1
                elif ch == "}":
                    depth -= 1
                    if depth == 0:
                        scope_end = idx_ch + 1
                        break
            return src[scope_start:scope_end]
        return src[scope_start:min(len(src), pos + 400)]

    has_file_sdk_guard = "Build.VERSION.SDK_INT" in clean or "@RequiresApi" in clean
    for pattern, req_api, msg in NEW_API_PATTERNS:
        if req_api <= min_sdk:
            continue
        for m in re.finditer(pattern, clean):
            local_slice = _enclosing_scope_slice(clean, m.start())
            if "Build.VERSION.SDK_INT" in local_slice or "@RequiresApi" in local_slice:
                continue
            lno = clean[: m.start()].count("\n") + 1
            if not has_file_sdk_guard:
                issues.append(f"[ERROR] {rel}:{lno} {msg} without Build.VERSION.SDK_INT guard (minSdk={min_sdk})")
            else:
                issues.append(
                    f"[WARN] {rel}:{lno} {msg} lacks a local Build.VERSION.SDK_INT/@RequiresApi guard (guard only found elsewhere in file; minSdk={min_sdk})"
                )

    if string_keys:
        for m in re.finditer(r"\bR\.string\.([A-Za-z0-9_]+)\b", clean):
            key = m.group(1)
            if key not in string_keys:
                issues.append(f"[ERROR] {rel}: R.string.{key} not found in any strings*.xml")
    if drawables:
        for m in re.finditer(r"\bR\.drawable\.([A-Za-z0-9_]+)\b", clean):
            key = m.group(1)
            if key not in drawables:
                issues.append(f"[ERROR] {rel}: R.drawable.{key} not found in res/drawable*")

    is_test_file = "/test/" in rel.replace("\\", "/") or "/androidTest/" in rel.replace("\\", "/")
    if not is_test_file:
        if re.search(r"\bTrackType\b", clean) and "TrackType" not in sym_index["enums"]:
            issues.append(f"[ERROR] {rel}: Stale model reference 'TrackType' (use canonical Track.kind / TrackKind)")

        for zm in re.finditer(r"\bZipInputStream\s*\(", clean):
            z_scope = _enclosing_scope_slice(clean, zm.start())
            if "nextEntry" not in z_scope:
                continue
            zlno = clean[: zm.start()].count("\n") + 1
            has_zip_slip_guard = any(
                k in z_scope for k in ("canonicalPath", "canonicalFile", "isSafeEntryName", ".normalize()")
            )
            if not has_zip_slip_guard:
                issues.append(
                    f"[ERROR] {rel}:{zlno} ZipInputStream extraction missing path-traversal / ZIP-slip validation"
                )
            has_zip_cap = any(
                k in z_scope
                for k in ("MAX_", "maxBytes", "totalBytes", "copyBounded", "copyToBounded", "entryCount", "maxEntries")
            )
            if not has_zip_cap:
                issues.append(
                    f"[ERROR] {rel}:{zlno} ZipInputStream extraction missing decompressed byte/entry limit safeguards"
                )

        if path.name in ("OnnxModelManager.kt", "WhisperModelDownloader.kt"):
            if not any(k in text for k in ("SHA-256", "sha256", "MessageDigest")):
                issues.append(f"[ERROR] {rel}: Model installer/downloader missing SHA-256 integrity verification")

        if "variantDir(" in clean and ".deleteRecursively()" in clean and "withModelMutationLock" not in clean:
            issues.append(f"[ERROR] {rel}: variantDir(...).deleteRecursively() called without SherpaNativeLock.withModelMutationLock")

        if re.search(r"openInputStream\s*\([^)]*\)\s*(?:\?\.|\.)\s*bufferedReader\s*\(\)\s*(?:\?\.|\.)\s*use\s*\{[^}]*readText\s*\(\)", clean, re.S):
            issues.append(f"[WARN] {rel}: Unbounded contentResolver.openInputStream(...).bufferedReader().use {{ readText() }} (enforce max byte cap)")

        if "/data/project/" in rel.replace("\\", "/") and path.name not in ("AtomicFileStore.kt", "BackupArchiveIo.kt"):
            if ("FileOutputStream(" in clean or ".writeText(" in clean) and "AtomicFileStore" not in clean:
                issues.append(f"[WARN] {rel}: Direct project file write without AtomicFileStore transaction")

    issues.extend(check_cross_file_contracts(clean, rel, pkg, imports, sym_index))

    return issues


def main() -> int:
    parser = argparse.ArgumentParser(description="Pre-push static error gate")
    parser.add_argument("target", nargs="?", default=".", help="Repository or folder to scan")
    parser.add_argument("--min-sdk", type=int, default=26, help="Android minSdk (default: 26)")
    parser.add_argument("--allow-permissions", action="store_true", help="Do not warn on AndroidManifest permissions")
    parser.add_argument("--files", nargs="*", help="Optional subset of file paths (relative to target) for Fast Lane scanning")
    args = parser.parse_args()

    root = Path(args.target).resolve()
    if not root.exists():
        print(f"[ERROR] Path not found: {root}")
        return 2

    string_keys, drawables, xml_files, styles, issues = collect_xml_resources(root)
    manifest_issues, declared_perms = check_manifest(root, args.allow_permissions, xml_files, styles)
    issues.extend(manifest_issues)
    issues.extend(check_github_workflows(root, declared_perms))
    issues.extend(check_native_and_jni_contracts(root))

    all_kt_files = sorted(
        p for p in root.rglob("*.kt") if not any(part in SKIP_DIRS for part in p.parts)
    )
    sym_index = build_repo_symbol_index(all_kt_files, root)

    for (pkg, key), locs in sym_index["top_level_decls"].items():
        if len(locs) > 1:
            loc_str = ", ".join(f"{r}:{l}" for r, l in locs[:4])
            issues.append(
                f"[ERROR] Duplicate top-level declaration '{key}' in package '{pkg}': {loc_str}"
            )

    scoped_paths = None
    if args.files:
        scoped_paths = [(root / f).resolve() for f in args.files if (root / f).exists()]
        kt_files = [p for p in scoped_paths if p.suffix == ".kt"]
    else:
        kt_files = all_kt_files

    issues.extend(scan_secrets(root, scoped_paths))
    for kt in kt_files:
        issues.extend(scan_kotlin_file(kt, root, string_keys, drawables, args.min_sdk, sym_index))

    errors = [i for i in issues if i.startswith("[ERROR]")]
    warns = [i for i in issues if i.startswith("[WARN]")]

    mode = f"Fast Lane ({len(kt_files)} scoped .kt / {len(all_kt_files)} indexed)" if args.files else f"Full ({len(kt_files)} .kt)"
    print(
        f"Scanned {mode} | {len(string_keys)} string keys | {len(drawables)} drawables "
        f"| {len(sym_index['enums'])} enums | {len(sym_index['sealed_subtypes'])} sealed types"
    )
    print(f"Summary: {len(errors)} error(s), {len(warns)} warning(s)")
    for item in errors + warns:
        print(item)

    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
