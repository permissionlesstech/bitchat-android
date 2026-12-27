#!/usr/bin/env python3
"""Static and structural CI guardrails derived from historical bitchat-android regressions.

Zero external dependencies so Gradle strict dependency locking and reproducible builds stay
untouched. Every rule targets a concrete, recurring breakage class with low false-positive risk.

Inline opt-out for rare justified cases:
    // guardrail-allow: BC-RULE-ID - <brief justification>
"""

from __future__ import annotations

import argparse
import os
import pathlib
import re
import sys
from dataclasses import dataclass
from typing import Iterable


PROD_ROOTS = (
    "app/src/main",
    "wear/src/main",
    "core/domain/src/main",
    "core/designsystem/src/main",
    "core/tor/src/main",
    "core/mesh/src/main",
)

TEST_ROOTS = (
    "app/src/test",
    "wear/src/test",
    "core/domain/src/test",
    "core/designsystem/src/test",
    "core/tor/src/test",
    "core/mesh/src/test",
)

ALLOW_RE = re.compile(r"guardrail-allow:\s*([A-Z0-9-]+)\s*-\s*\S+")


@dataclass(frozen=True)
class Violation:
    rule_id: str
    path: str
    line: int
    message: str

    def format(self) -> str:
        return f"[{self.rule_id}] {self.path}:{self.line}: {self.message}"


def strip_kotlin_comments_and_strings(source: str) -> str:
    """Replace Kotlin comments and string/char literals with spaces while preserving line count."""
    out: list[str] = []
    i = 0
    n = len(source)
    while i < n:
        c = source[i]
        if c == "/" and i + 1 < n and source[i + 1] == "/":
            while i < n and source[i] != "\n":
                out.append(" ")
                i += 1
        elif c == "/" and i + 1 < n and source[i + 1] == "*":
            out.append("  ")
            i += 2
            depth = 1
            while i < n and depth > 0:
                if i + 1 < n and source[i] == "/" and source[i + 1] == "*":
                    depth += 1
                    out.append("  ")
                    i += 2
                elif i + 1 < n and source[i] == "*" and source[i + 1] == "/":
                    depth -= 1
                    out.append("  ")
                    i += 2
                else:
                    out.append("\n" if source[i] == "\n" else " ")
                    i += 1
        elif source[i : i + 3] == '"""':
            out.append("   ")
            i += 3
            while i < n:
                if source[i : i + 3] == '"""':
                    out.append("   ")
                    i += 3
                    break
                out.append("\n" if source[i] == "\n" else " ")
                i += 1
        elif c == '"':
            out.append(" ")
            i += 1
            while i < n and source[i] != '"' and source[i] != "\n":
                if source[i] == "\\" and i + 1 < n:
                    out.append("  ")
                    i += 2
                else:
                    out.append(" ")
                    i += 1
            if i < n and source[i] == '"':
                out.append(" ")
                i += 1
        elif c == "'":
            out.append(" ")
            i += 1
            while i < n and source[i] != "'" and source[i] != "\n":
                if source[i] == "\\" and i + 1 < n:
                    out.append("  ")
                    i += 2
                else:
                    out.append(" ")
                    i += 1
            if i < n and source[i] == "'":
                out.append(" ")
                i += 1
        else:
            out.append(c)
            i += 1
    return "".join(out)


def strip_kotlin_comments_only(source: str) -> str:
    """Strip comments while preserving string literals (needed for literal checks like \"system\")."""
    out: list[str] = []
    i = 0
    n = len(source)
    while i < n:
        c = source[i]
        if c == "/" and i + 1 < n and source[i + 1] == "/":
            while i < n and source[i] != "\n":
                out.append(" ")
                i += 1
        elif c == "/" and i + 1 < n and source[i + 1] == "*":
            out.append("  ")
            i += 2
            depth = 1
            while i < n and depth > 0:
                if i + 1 < n and source[i] == "/" and source[i + 1] == "*":
                    depth += 1
                    out.append("  ")
                    i += 2
                elif i + 1 < n and source[i] == "*" and source[i + 1] == "/":
                    depth -= 1
                    out.append("  ")
                    i += 2
                else:
                    out.append("\n" if source[i] == "\n" else " ")
                    i += 1
        elif source[i : i + 3] == '"""':
            out.append('"""')
            i += 3
            while i < n:
                if source[i : i + 3] == '"""':
                    out.append('"""')
                    i += 3
                    break
                out.append(source[i])
                i += 1
        elif c == '"':
            out.append('"')
            i += 1
            while i < n and source[i] != '"' and source[i] != "\n":
                if source[i] == "\\" and i + 1 < n:
                    out.append(source[i : i + 2])
                    i += 2
                else:
                    out.append(source[i])
                    i += 1
            if i < n and source[i] == '"':
                out.append('"')
                i += 1
        else:
            out.append(c)
            i += 1
    return "".join(out)


def is_allowed(raw_lines: list[str], line_no: int, rule_id: str) -> bool:
    """Check if rule_id is explicitly suppressed on this line or the immediately preceding line."""
    for idx in (line_no - 1, line_no - 2):
        if 0 <= idx < len(raw_lines):
            for m in ALLOW_RE.finditer(raw_lines[idx]):
                if m.group(1) == rule_id:
                    return True
    return False


def find_matching_delim(text: str, open_idx: int, open_ch: str, close_ch: str) -> int:
    depth = 0
    i = open_idx
    n = len(text)
    while i < n:
        ch = text[i]
        if ch == open_ch:
            depth += 1
        elif ch == close_ch:
            depth -= 1
            if depth == 0:
                return i
        i += 1
    return n - 1


def find_matching_brace(text: str, open_idx: int) -> int:
    return find_matching_delim(text, open_idx, "{", "}")


def find_matching_paren(text: str, open_idx: int) -> int:
    return find_matching_delim(text, open_idx, "(", ")")


def find_matching_angle(text: str, open_idx: int) -> int:
    return find_matching_delim(text, open_idx, "<", ">")


def find_function_block_body(code: str, fun_kw_start: int) -> tuple[int, int] | None:
    """Given the index of `fun`, return (open_brace, close_brace) if it has a block body.

    Properly skips generic type parameters `<...>`, balanced parameter lists `(...)` (including
    default argument values containing `=`), return types, and `where` clauses, and returns
    `None` for bodiless interface/abstract declarations or expression-body `= ...` functions.
    """
    n = len(code)
    i = fun_kw_start + 3  # after "fun"
    # Skip whitespace
    while i < n and code[i].isspace():
        i += 1
    # Optional generic type parameters: fun <T : Foo> ...
    if i < n and code[i] == "<":
        i = find_matching_angle(code, i) + 1
    # Scan receiver/function name up to opening '(' of parameter list
    while i < n and code[i] not in "({=\n":
        if code[i] == "<":
            i = find_matching_angle(code, i) + 1
        else:
            i += 1
    if i >= n or code[i] != "(":
        return None
    # Skip full parameter list including default values with `=` or nested parens
    i = find_matching_paren(code, i) + 1
    # Scan return type / where clause to find `{`, `=`, or end of bodiless declaration
    while i < n:
        ch = code[i]
        if ch == "{":
            return (i, find_matching_brace(code, i))
        if ch == "=":
            return None
        if ch == "(":
            i = find_matching_paren(code, i) + 1
            continue
        if ch == "<":
            i = find_matching_angle(code, i) + 1
            continue
        if ch == "\n":
            # Look ahead to see if next non-blank line continues signature (where / : / {) or starts a new declaration
            j = i + 1
            while j < n and code[j] in " \t\r":
                j += 1
            if j >= n:
                return None
            rest = code[j:]
            if rest.startswith(("{", ":", "where ", "where\n")):
                i = j
                continue
            if rest.startswith("=") or rest.startswith((
                "fun ", "val ", "var ", "override ", "private ", "internal ", "public ",
                "protected ", "suspend ", "class ", "interface ", "object ", "abstract ",
                "open ", "data ", "companion ", "operator ", "inline ", "sealed ", "enum ",
                "value ", "inner ", "annotation ", "tailrec ", "external ", "expect ",
                "actual ", "final ", "const ", "typealias ", "lateinit ", "import ",
                "package ", "@", "}",
            )):
                return None
        i += 1
    return None


def strip_nested_coroutine_builders(text: str) -> str:
    """Remove bodies of nested launch/async lambdas (handling nested parens in args)."""
    out = list(text)
    n = len(text)
    for m in re.finditer(r"\b(?:launch|async)\b", text):
        i = m.end()
        while i < n and text[i].isspace():
            i += 1
        if i < n and text[i] == "(":
            i = find_matching_paren(text, i) + 1
            while i < n and text[i].isspace():
                i += 1
        if i < n and text[i] == "{":
            close_b = find_matching_brace(text, i)
            for idx in range(i + 1, close_b):
                if out[idx] != "\n":
                    out[idx] = " "
    return "".join(out)


def line_number_at(text: str, offset: int) -> int:
    return text.count("\n", 0, offset) + 1


# ---------------------------------------------------------------------------
# Kotlin Source Guardrails
# ---------------------------------------------------------------------------

# Unambiguous suspending primitives that actually suspend:
# - Excludes non-suspending ensureActive/Thread.join
# - Requires 0-arg await() / receive() to exclude CountDownLatch.await(t, u) & DatagramSocket.receive(p)
SUSPEND_BLOCKING_RE = re.compile(
    r"\b(?:delay|withContext|setForeground|collect|collectLatest|emit|"
    r"yield|suspendCancellableCoroutine|withTimeout|withTimeoutOrNull)\s*[({]"
    r"|\b(?:await|receive)\s*\(\s*\)"
    r"|(?:Actor|Channel|effect|_effect|events|queue)\.send\s*\("
)

TRY_BLOCK_RE = re.compile(r"\btry\s*\{")

DIRECT_NET_RE = re.compile(
    r"(?:\bOkHttpClient(?:\.Builder)?\s*\(\s*\)"
    r"|\bHttps?URLConnection\b"
    r"|\.openConnection\s*\("
    r"|\.openStream\s*\("
    r"|\bURL\s*\([^)]*\)\s*\.readText\s*\("
    r"|\bSocketChannel\.open\s*\("
    r"|\bjava\.net\.Socket\s*\("
    r"|\bimport\s+java\.net\.Socket\b)"
)

JAVA_NET_IMPORT_RE = re.compile(r"\bimport\s+java\.net\.(?:\*|Socket)\b")
BARE_SOCKET_CTOR_RE = re.compile(r"(?<![A-Za-z0-9_.])Socket\s*\(")

SPOOFABLE_SYSTEM_RE = re.compile(
    r"\.sender\s*(?:==|!=)\s*\"system\"|\.sender\.equals\(\s*\"system\""
)

LOG_CALL_START_RE = re.compile(r"\bLog\.[dviwe]\s*\(")
SENSITIVE_VAR_IN_LOG_RE = re.compile(
    r"(?:\$\{?\s*|\+\s*)"
    r"(?:privateKey|secretKey|nsec|sharedSecret|sessionKey|passphrase|mnemonic|"
    r"staticPrivateKey|localStaticPrivateKey|subscriptionId)\b"
    r"(?![.\w]*\.(?:size|length|isEmpty|isNotEmpty|take\())"
)

NON_CRYPTO_RANDOM_RE = re.compile(
    r"\b(?:kotlin\.random\.Random|java\.util\.Random)\b|\bMath\.random\s*\("
)
JAVA_UTIL_WILDCARD_RE = re.compile(r"\bimport\s+java\.util\.\*")
BARE_RANDOM_CTOR_RE = re.compile(r"(?<![A-Za-z0-9_.])Random\s*\(")

CSPRNG_PATHS = (
    "/crypto/",
    "/noise/",
    "/security/",
    "/protocol/",
    "/mesh/",
    "/nostr/",
    "/bridge/",
    "/model/FragmentPayload.kt",
)

# Match getSharedPreferences("<name>", ...) and check segment tokens in Python (linear-time, no backtracking).
SHARED_PREFS_NAME_RE = re.compile(r'\bgetSharedPreferences\s*\(\s*"([^"]+)"')
SECRET_PREF_SEGMENTS = {"key", "keys", "secret", "private", "nsec", "seed", "identity", "crypto"}

WEBVIEW_RE = re.compile(r"\b(?:android\.webkit\.)?WebView\b")

SIGNED_BYTE_TO_INT_RE = re.compile(
    r"(?:\b(?:byte|b|tag|typeByte|lenByte|lengthByte|flagsByte|headerByte)\b"
    r"|\b(?:bytes|data|payload|buf|buffer|frame|tlv|packet)\s*\[[^\]\n]+\])"
    r"\.toInt\(\)(?!\s*(?:and\s+(?:0x[0-9a-fA-F]+|255|[A-Z][A-Z0-9_]*)\b|==\s*[01]\b|!=\s*[01]\b))"
)
BINARY_DECODER_PATHS = (
    "/protocol/",
    "/crypto/",
    "/noise/",
    "/model/BitchatFilePacket.kt",
    "/model/FragmentPayload.kt",
    "/services/VerificationService.kt",
    "/features/video/",
    "/features/voice/",
)

LOCALE_SAFE_PROTOCOL_PATHS = (
    "core/domain/src/main/java/com/bitchat/android/model/",
    "core/mesh/src/main/java/com/bitchat/android/protocol/",
    "core/mesh/src/main/java/com/bitchat/android/crypto/",
    "core/mesh/src/main/java/com/bitchat/android/noise/",
)

BARE_CASE_FOLD_RE = re.compile(r"\.(?:lowercase|uppercase)\s*\(\s*\)")

PENDING_INTENT_CALL_RE = re.compile(
    r"\bPendingIntent\.(?:getActivity|getBroadcast|getService|getForegroundService)\s*\("
)
PENDING_INTENT_FLAG_RE = re.compile(r"\bFLAG_IMMUTABLE\b|\bFLAG_MUTABLE\b")

MAIN_THREAD_IO_IN_COMPOSE_RE = re.compile(r"\bBitmapFactory\.decode\w*\s*\(|\.readBytes\s*\(\s*\)")

RAW_MATERIAL_NON_FILLED_ICONS_RE = re.compile(
    r"\bIcons\.(?:Default|Outlined|Rounded|Sharp|AutoMirrored)\.\w+"
)

DEPRECATED_DIVIDER_RE = re.compile(r"(?<![A-Za-z0-9_])Divider\s*\(")
HARDCODED_HEX_COLOR_RE = re.compile(r"\bColor\s*\(\s*0x[0-9A-Fa-f]{6,8}\s*\)")

UI_RUN_BLOCKING_PATHS = ("/ui/", "/onboarding/")
UI_RUN_BLOCKING_SUFFIXES = ("Activity.kt", "ViewModel.kt", "Sheet.kt", "Screen.kt")

START_FOREGROUND_RE = re.compile(r"(?<!fun\s)\bstartForeground\s*\(")

BARE_IGNORE_RE = re.compile(r"@Ignore\b(?!\s*\(\s*\"[^\"]+\"\s*\))")


def split_top_level_args(args_text: str) -> list[str]:
    """Split a comma-separated argument list at top-level parenthesis/brace/bracket depth."""
    args: list[str] = []
    depth_p = depth_b = depth_k = 0
    start = 0
    for idx, ch in enumerate(args_text):
        if ch == "(":
            depth_p += 1
        elif ch == ")":
            depth_p -= 1
        elif ch == "{":
            depth_b += 1
        elif ch == "}":
            depth_b -= 1
        elif ch == "[":
            depth_k += 1
        elif ch == "]":
            depth_k -= 1
        elif ch == "," and depth_p == 0 and depth_b == 0 and depth_k == 0:
            args.append(args_text[start:idx].strip())
            start = idx + 1
    tail = args_text[start:].strip()
    if tail:
        args.append(tail)
    return args


def check_kotlin_prod_file(rel_path: str, source: str) -> list[Violation]:
    violations: list[Violation] = []
    raw_lines = source.splitlines()
    code_only = strip_kotlin_comments_and_strings(source)
    code_with_strings = strip_kotlin_comments_only(source)

    def report(rule_id: str, line_no: int, message: str) -> None:
        if not is_allowed(raw_lines, line_no, rule_id):
            violations.append(Violation(rule_id, rel_path, line_no, message))

    # Precompute all `try { ... }` brace spans for accurate nesting checks
    try_spans: list[tuple[int, int]] = []
    for try_m in TRY_BLOCK_RE.finditer(code_only):
        try_open = try_m.end() - 1
        try_close = find_matching_brace(code_only, try_open)
        try_spans.append((try_open, try_close))

        # BC-COROUTINE-001: Swallowed CancellationException when catching Exception/Throwable around suspend calls
        try_body = strip_nested_coroutine_builders(code_only[try_open : try_close + 1])
        if not SUSPEND_BLOCKING_RE.search(try_body):
            continue
        cursor = try_close + 1
        saw_cancellation_catch = False
        while cursor < len(code_only):
            ws_m = re.match(r"\s*", code_only[cursor:])
            cursor += ws_m.end() if ws_m else 0
            if not code_only[cursor:].startswith("catch"):
                break
            c_head = re.match(r"catch\s*\(\s*(\w+)\s*:\s*([^)]+)\)\s*\{", code_only[cursor:])
            if not c_head:
                break
            c_type = c_head.group(2).strip()
            c_open = cursor + c_head.end() - 1
            c_close = find_matching_brace(code_only, c_open)
            c_body = code_only[c_open : c_close + 1]
            if "CancellationException" in c_type and "TimeoutCancellationException" not in c_type:
                saw_cancellation_catch = True
            elif c_type in ("Exception", "Throwable", "java.lang.Exception", "java.lang.Throwable"):
                if not saw_cancellation_catch:
                    if "CancellationException" not in c_body and not re.search(r"\bthrow\b", c_body):
                        report(
                            "BC-COROUTINE-001",
                            line_number_at(code_only, cursor),
                            "Catching Exception/Throwable around suspending calls swallows CancellationException; "
                            "rethrow CancellationException (catch TimeoutCancellationException first if using withTimeout).",
                        )
            cursor = c_close + 1

    # BC-COROUTINE-004: runCatching around suspending calls swallows CancellationException
    for rc_m in re.finditer(r"\brunCatching\s*\{", code_only):
        rc_open = rc_m.end() - 1
        rc_close = find_matching_brace(code_only, rc_open)
        rc_body = strip_nested_coroutine_builders(code_only[rc_open : rc_close + 1])
        if not SUSPEND_BLOCKING_RE.search(rc_body):
            continue
        if "runBlocking" in rc_body:
            continue
        after = code_only[rc_close : rc_close + 200]
        if "CancellationException" not in after:
            report(
                "BC-COROUTINE-004",
                line_number_at(code_only, rc_m.start()),
                "runCatching around suspending calls swallows CancellationException; use try/catch and rethrow CancellationException.",
            )

    # BC-CONCURRENCY-001: No suspending calls inside synchronized(...) and no Thread.sleep inside suspend fun
    for syn_m in re.finditer(r"\bsynchronized\s*\(", code_only):
        close_p = find_matching_paren(code_only, syn_m.end() - 1)
        j = close_p + 1
        while j < len(code_only) and code_only[j].isspace():
            j += 1
        if j >= len(code_only) or code_only[j] != "{":
            continue
        syn_close = find_matching_brace(code_only, j)
        syn_body = strip_nested_coroutine_builders(code_only[j : syn_close + 1])
        if SUSPEND_BLOCKING_RE.search(syn_body):
            report(
                "BC-CONCURRENCY-001",
                line_number_at(code_only, syn_m.start()),
                "Do not invoke suspending calls while holding a synchronized monitor lock (deadlock risk); use Mutex or release lock first.",
            )

    for sf_m in re.finditer(r"\bsuspend\s+fun\b", code_only):
        fun_idx = sf_m.end() - 3
        span = find_function_block_body(code_only, fun_idx)
        if span is None:
            continue
        sf_open, sf_close = span
        sf_body = code_only[sf_open : sf_close + 1]
        for sleep_m in re.finditer(r"\bThread\.sleep\s*\(", sf_body):
            report(
                "BC-CONCURRENCY-001",
                line_number_at(code_only, sf_open + sleep_m.start()),
                "Do not call Thread.sleep() inside a suspend function; use kotlinx.coroutines.delay().",
            )

    # BC-PROTO-002: Locale-safe case folding in core protocol/crypto/noise/domain models
    if any(rel_path.startswith(prefix) for prefix in LOCALE_SAFE_PROTOCOL_PATHS):
        for cf_m in BARE_CASE_FOLD_RE.finditer(code_only):
            report(
                "BC-PROTO-002",
                line_number_at(code_only, cf_m.start()),
                "Use `.lowercaseAscii()` / `.lowercase(Locale.ROOT)` in protocol/model/crypto code to avoid regional locale corruption.",
            )

    # BC-COROUTINE-002: No GlobalScope
    for m in re.finditer(r"\bGlobalScope\b", code_only):
        report(
            "BC-COROUTINE-002",
            line_number_at(code_only, m.start()),
            "GlobalScope is forbidden; use a structured, lifecycle-bound CoroutineScope.",
        )

    # BC-COROUTINE-003: No runBlocking in UI / Activity / ViewModel / Compose
    if any(seg in rel_path for seg in UI_RUN_BLOCKING_PATHS) or rel_path.endswith(UI_RUN_BLOCKING_SUFFIXES):
        for m in re.finditer(r"\brunBlocking\b", code_only):
            report(
                "BC-COROUTINE-003",
                line_number_at(code_only, m.start()),
                "runBlocking in UI/Activity/ViewModel code risks main-thread ANRs; use structured coroutines.",
            )

    # BC-TOR-001: No direct network clients bypassing OkHttpProvider / Tor
    is_tor_owner = rel_path.endswith((
        "core/tor/src/main/java/com/bitchat/android/net/OkHttpProvider.kt",
        "core/tor/src/main/java/com/bitchat/android/net/ArtiTorManager.kt",
    ))
    is_local_lan = "/wifiaware/" in rel_path or "/hotspot/" in rel_path
    if not is_tor_owner and not is_local_lan:
        for m in DIRECT_NET_RE.finditer(code_only):
            report(
                "BC-TOR-001",
                line_number_at(code_only, m.start()),
                "Direct HTTP/Socket client bypasses Tor routing; use OkHttpProvider instead.",
            )
        if JAVA_NET_IMPORT_RE.search(code_only):
            for m in BARE_SOCKET_CTOR_RE.finditer(code_only):
                report(
                    "BC-TOR-001",
                    line_number_at(code_only, m.start()),
                    "Direct java.net.Socket bypasses Tor routing; use OkHttpProvider instead.",
                )

    # BC-IDENTITY-001: No spoofable string-based identity checks
    for m in SPOOFABLE_SYSTEM_RE.finditer(code_with_strings):
        report(
            "BC-IDENTITY-001",
            line_number_at(code_with_strings, m.start()),
            'Do not identify system notices by sender == "system"; use MessageAuthor / isAppNotice.',
        )

    # BC-SEC-001: No logging sensitive cryptographic variables
    # Match balanced parentheses on string-stripped `code_only` (identical offsets) so parens
    # inside string literals (e.g. `"step 1) key=$privateKey"` or `"hello ("`) never confuse bounds.
    for m in LOG_CALL_START_RE.finditer(code_only):
        open_p = m.end() - 1
        close_p = find_matching_paren(code_only, open_p)
        log_expr = code_with_strings[open_p : close_p + 1]
        if SENSITIVE_VAR_IN_LOG_RE.search(log_expr):
            report(
                "BC-SEC-001",
                line_number_at(code_only, m.start()),
                "Potential secret/key/subscriptionId logged directly; redact or omit sensitive material.",
            )

    # BC-SEC-002: Use SecureRandom (CSPRNG) in crypto/protocol/mesh/nostr/bridge
    if any(seg in rel_path for seg in CSPRNG_PATHS):
        for m in NON_CRYPTO_RANDOM_RE.finditer(code_only):
            report(
                "BC-SEC-002",
                line_number_at(code_only, m.start()),
                "Use java.security.SecureRandom instead of non-cryptographic Random in protocol/mesh/nostr/crypto code.",
            )
        if JAVA_UTIL_WILDCARD_RE.search(code_only):
            for m in BARE_RANDOM_CTOR_RE.finditer(code_only):
                report(
                    "BC-SEC-002",
                    line_number_at(code_only, m.start()),
                    "Use java.security.SecureRandom instead of java.util.Random in protocol/mesh/nostr/crypto code.",
                )

    # BC-SEC-003: No WebView and no plain SharedPreferences for key/secret/identity storage
    for m in WEBVIEW_RE.finditer(code_only):
        report(
            "BC-SEC-003",
            line_number_at(code_only, m.start()),
            "WebView is disallowed without security hardening review; use native Compose components.",
        )
    for m in SHARED_PREFS_NAME_RE.finditer(code_with_strings):
        pref_name = m.group(1)
        segments = {seg.lower() for seg in re.split(r"[^A-Za-z0-9]+", pref_name) if seg}
        if segments & SECRET_PREF_SEGMENTS:
            report(
                "BC-SEC-003",
                line_number_at(code_with_strings, m.start()),
                "Do not store keys/secrets/identities in plain SharedPreferences; use EncryptedSharedPreferences.",
            )

    # BC-PROTO-001: Unsigned byte sign-extension check in binary/TLV/protocol parsers
    if any(seg in rel_path for seg in BINARY_DECODER_PATHS):
        for m in SIGNED_BYTE_TO_INT_RE.finditer(code_only):
            line_no = line_number_at(code_only, m.start())
            line_text = code_only.splitlines()[line_no - 1]
            # Allow explicit sign checks like `b.toInt() < 0` or `b.toInt() >= 0` outside length/shift math
            if re.search(r"\.toInt\(\)\s*(?:<|>=)\s*0\b", line_text) and not re.search(
                r"(?:shl|shr|ushr|\bor\b|\b(?:len|length|type|tag|size|offset|count)\s*=)", line_text
            ):
                continue
            if re.search(r"(?:shl|shr|ushr|\bor\b|[+\-*<>]=?|\b(?:len|length|type|tag|size|offset|count)\s*=)", line_text):
                report(
                    "BC-PROTO-001",
                    line_no,
                    "Raw Byte.toInt() sign-extends 0x80..0xFF to negative values; use `.toUnsignedInt()` or `.toInt() and 0xFF`.",
                )

    # BC-ANDROID-001: PendingIntent mutability, off-main Compose media decode, guarded startForeground
    for m in PENDING_INTENT_CALL_RE.finditer(code_only):
        open_p = m.end() - 1
        close_p = find_matching_paren(code_only, open_p)
        call_expr = code_only[m.start() : close_p + 1]
        if PENDING_INTENT_FLAG_RE.search(call_expr):
            continue
        # Resolve flags argument (positional 4th arg or named `flags = ...`) against definitions
        # inside the enclosing function (never leaking across unrelated earlier functions).
        args = split_top_level_args(code_only[open_p + 1 : close_p])
        flags_arg = ""
        for arg in args:
            if re.match(r"flags\s*=", arg):
                flags_arg = arg.split("=", 1)[1].strip()
                break
        if not flags_arg and len(args) >= 4:
            flags_arg = args[3]
        ident_tokens = [
            tok for tok in re.findall(r"\b[A-Za-z_][A-Za-z0-9_]*\b", flags_arg)
            if tok not in {"or", "and", "PendingIntent"} and not tok.startswith("FLAG_")
        ]
        # Narrow scope to the enclosing function body (last `fun ` before this call)
        last_fun = code_only.rfind("fun ", 0, m.start())
        scope_text = code_only[last_fun if last_fun != -1 else 0 : m.start()]
        resolved = False
        for ident in ident_tokens:
            var_def = re.search(
                rf"\b(?:val|var)\s+{re.escape(ident)}\b[^=]*=([\s\S]{{0,240}}?)(?:\n\s*(?:val|var|fun|return|if|when|for|while|PendingIntent\.(?:getActivity|getBroadcast|getService|getForegroundService))\b|$)",
                scope_text,
            )
            if var_def and PENDING_INTENT_FLAG_RE.search(var_def.group(1)):
                resolved = True
                break
        if resolved:
            continue
        report(
            "BC-ANDROID-001",
            line_number_at(code_only, m.start()),
            "PendingIntent must explicitly specify FLAG_IMMUTABLE or FLAG_MUTABLE.",
        )

    # Check BitmapFactory.decode* / .readBytes() directly inside @Composable functions (handles default args)
    for comp_m in re.finditer(r"@Composable\b", code_only):
        fun_m = re.search(r"\bfun\b", code_only[comp_m.end() : comp_m.end() + 250])
        if not fun_m:
            continue
        # Skip @Composable lambda parameter types like `content: @Composable () -> Unit`
        between = code_only[comp_m.end() : comp_m.end() + fun_m.start()]
        if any(tok in between for tok in ("(", ")", "{", "}", ";", ",")):
            continue
        span = find_function_block_body(code_only, comp_m.end() + fun_m.start())
        if span is None:
            continue
        f_open, f_close = span
        f_body = code_only[f_open : f_close + 1]
        for io_m in MAIN_THREAD_IO_IN_COMPOSE_RE.finditer(f_body):
            prefix = f_body[max(0, io_m.start() - 250) : io_m.start()]
            if "Dispatchers.IO" in prefix or "Dispatchers.Default" in prefix:
                continue
            report(
                "BC-ANDROID-001",
                line_number_at(code_only, f_open + io_m.start()),
                "Blocking BitmapFactory.decode*/readBytes() inside @Composable stalls the main thread; move to Dispatchers.IO/Default.",
            )

    # Check Service.startForeground(id, notification, ...) calls (2+ args) are inside an actual try { ... } block
    if rel_path.endswith("Service.kt"):
        for sf_m in START_FOREGROUND_RE.finditer(code_only):
            open_p = sf_m.end() - 1
            close_p = find_matching_paren(code_only, open_p)
            args = split_top_level_args(code_only[open_p + 1 : close_p])
            if len(args) < 2:
                continue
            pos = sf_m.start()
            if not any(t_open < pos < t_close for t_open, t_close in try_spans):
                report(
                    "BC-ANDROID-001",
                    line_number_at(code_only, pos),
                    "startForeground() must be guarded inside a try/catch block for ForegroundServiceStartNotAllowedException/SecurityException.",
                )

    # BC-UI-001: No raw non-filled Material Icons (use PaperIcons / WearGlyphs)
    is_icon_adapter = rel_path.endswith(("PaperIcons.kt", "WearIcons.kt", "WearGlyphs.kt"))
    if not is_icon_adapter:
        for m in RAW_MATERIAL_NON_FILLED_ICONS_RE.finditer(code_only):
            report(
                "BC-UI-001",
                line_number_at(code_only, m.start()),
                "Use PaperIcons / WearGlyphs instead of stock Material Icons.* for unified Soft Paper iconography.",
            )

    # BC-UI-002: No deprecated Material Divider() and no hardcoded Color(0x...) in onboarding screens
    for m in DEPRECATED_DIVIDER_RE.finditer(code_only):
        report(
            "BC-UI-002",
            line_number_at(code_only, m.start()),
            "Use HorizontalDivider or PaperHairline instead of deprecated Divider().",
        )
    if "/onboarding/" in rel_path:
        for m in HARDCODED_HEX_COLOR_RE.finditer(code_only):
            report(
                "BC-UI-002",
                line_number_at(code_only, m.start()),
                "Use LocalPaperPalette / MaterialTheme tokens instead of hardcoded Color(0x...) in onboarding screens.",
            )

    return violations


def check_kotlin_test_file(rel_path: str, source: str) -> list[Violation]:
    violations: list[Violation] = []
    raw_lines = source.splitlines()
    code_with_strings = strip_kotlin_comments_only(source)
    for m in BARE_IGNORE_RE.finditer(code_with_strings):
        line_no = line_number_at(code_with_strings, m.start())
        if not is_allowed(raw_lines, line_no, "BC-TEST-001"):
            violations.append(
                Violation(
                    "BC-TEST-001",
                    rel_path,
                    line_no,
                    '@Ignore must include an explicit reason/issue string (e.g. @Ignore("Tracked in #123")).',
                )
            )
    return violations


# ---------------------------------------------------------------------------
# Repository-Wide Structural Guardrails (R8/Gson, Build, Repro, Manifest)
# ---------------------------------------------------------------------------

GSON_CLASS_REF_RE = re.compile(
    r"(?:\b[A-Za-z0-9_]*[Gg]son|\bGson\s*\(\s*\))\s*\.fromJson\s*\([^,\n]+,\s*([A-Za-z0-9_.]+)::class\.java"
)
GSON_TYPE_TOKEN_RE = re.compile(r"\bTypeToken\s*<\s*([^>\n]+)\s*>")
STD_GSON_TYPES = {
    "Map", "MutableMap", "List", "MutableList", "Set", "MutableSet", "Collection",
    "String", "Any", "Int", "Long", "Double", "Float", "Boolean", "Number",
    "JsonElement", "JsonObject", "JsonArray", "JsonPrimitive",
}


def check_r8_gson_rules(repo_root: pathlib.Path, prod_files: list[tuple[str, str]]) -> list[Violation]:
    violations: list[Violation] = []
    proguard_files = [
        repo_root / "app/proguard-rules.pro",
        repo_root / "wear/proguard-rules.pro",
        repo_root / "core/mesh/consumer-rules.pro",
    ]
    proguard_text = "\n".join(p.read_text(encoding="utf-8") for p in proguard_files if p.is_file())

    app_pro = (repo_root / "app/proguard-rules.pro").read_text(encoding="utf-8")
    required_app_rules = [
        ("@com.google.gson.annotations.SerializedName", "Keep @SerializedName fields for Gson reflection under R8"),
        ("androidx.room.RoomDatabase", "Keep RoomDatabase no-arg constructor for WorkManager under R8 full mode"),
        ("com.google.firebase.components.ComponentRegistrar", "Keep ML Kit ComponentRegistrar no-arg constructor under R8 full mode"),
        ("android.location.LocationListener", "Keep LocationListener methods for API < 29"),
        ("info.guardianproject.arti.**", "Keep Arti JNI classes"),
    ]
    for needle, desc in required_app_rules:
        if needle not in app_pro:
            violations.append(Violation("BC-R8-001", "app/proguard-rules.pro", 1, f"Missing required R8 rule ({desc}): `{needle}`"))

    kept_packages = [
        m.group(1)
        for m in re.finditer(r"-keep\s+class\s+([A-Za-z0-9_.]+)\.\*\*", proguard_text)
    ]
    kept_classes = set(
        re.findall(r"-keep\s+class\s+([A-Za-z0-9_.$]+)", proguard_text)
    )

    def check_model_ref(rel_path: str, source: str, code: str, raw_lines: list[str], pkg: str, cls_ref: str, line_no: int) -> None:
        simple = cls_ref.split(".")[-1].rstrip("?")
        if not simple or simple in STD_GSON_TYPES or not simple[0].isupper():
            return
        if is_allowed(raw_lines, line_no, "BC-R8-001"):
            return
        in_kept_pkg = any(pkg == kp or pkg.startswith(kp + ".") for kp in kept_packages)
        in_kept_cls = any(
            kc.endswith("." + simple) or kc.endswith("$" + simple) or (kc.endswith("$*") and pkg in kc)
            for kc in kept_classes
        )
        has_serialized_name = "@SerializedName" in source and re.search(rf"\bclass\s+{re.escape(simple)}\b", code) is not None
        if not (in_kept_pkg or in_kept_cls or has_serialized_name):
            violations.append(
                Violation(
                    "BC-R8-001",
                    rel_path,
                    line_no,
                    f"Gson reflection target `{cls_ref}` has neither @SerializedName annotations nor a ProGuard -keep rule; "
                    "R8 release builds will obfuscate its field names and break JSON persistence/wire compatibility.",
                )
            )

    for rel_path, source in prod_files:
        raw_lines = source.splitlines()
        code = strip_kotlin_comments_and_strings(source)
        pkg_m = re.search(r"^\s*package\s+([A-Za-z0-9_.]+)", code, re.MULTILINE)
        pkg = pkg_m.group(1) if pkg_m else ""
        for m in GSON_CLASS_REF_RE.finditer(code):
            check_model_ref(rel_path, source, code, raw_lines, pkg, m.group(1), line_number_at(code, m.start()))
        for m in GSON_TYPE_TOKEN_RE.finditer(code):
            line_no = line_number_at(code, m.start())
            for token in re.findall(r"[A-Za-z0-9_.]+", m.group(1)):
                check_model_ref(rel_path, source, code, raw_lines, pkg, token, line_no)
    return violations


def parse_heap_mb(raw_text: str) -> int | None:
    m = re.search(r'maxHeapSize\s*=\s*"(\d+)([gGmM])"', raw_text)
    if not m:
        return None
    amount = int(m.group(1))
    unit = m.group(2).lower()
    return amount * 1024 if unit == "g" else amount


def check_build_and_manifest_invariants(repo_root: pathlib.Path) -> list[Violation]:
    violations: list[Violation] = []

    def read_code(rel: str, strip_comments: bool = True) -> str | None:
        p = repo_root / rel
        if not p.is_file():
            violations.append(Violation("BC-BUILD-001", rel, 1, f"Expected file missing: {rel}"))
            return None
        text = p.read_text(encoding="utf-8")
        return strip_kotlin_comments_only(text) if strip_comments else text

    def check_contains(rel: str, needle: str, msg: str, rule_id: str = "BC-BUILD-001", strip_comments: bool = True) -> None:
        text = read_code(rel, strip_comments=strip_comments)
        if text is not None and needle not in text:
            violations.append(Violation(rule_id, rel, 1, msg))

    # Lint abortOnError = true across every module (comment-stripped so commented-out lines cannot pass)
    for rel in (
        "app/build.gradle.kts",
        "wear/build.gradle.kts",
        "build-logic/convention/src/main/kotlin/AndroidLibraryConventionPlugin.kt",
    ):
        check_contains(rel, "abortOnError = true", "Android Lint must keep `abortOnError = true`.")
        check_contains(rel, "lint.xml", "Android Lint must reference the shared root `lint.xml`.")

    # Deterministic Compose mapping disabled for reproducible R8 builds
    for rel in (
        "app/build.gradle.kts",
        "wear/build.gradle.kts",
        "build-logic/convention/src/main/kotlin/AndroidLibraryComposeConventionPlugin.kt",
    ):
        check_contains(
            rel,
            "includeComposeMappingFile.set(false)",
            "Compose group-key mapping must stay disabled (`includeComposeMappingFile.set(false)`) for byte-for-byte reproducible builds.",
        )

    # 16 KB page-size alignment for Android 15+ / Google Play
    check_contains(
        "app/build.gradle.kts",
        "useLegacyPackaging = false",
        "jniLibs `useLegacyPackaging = false` is required for 16 KB page-size alignment.",
    )

    # Reproducible & privacy-preserving APK/AAB metadata exclusions
    for rel in ("app/build.gradle.kts", "wear/build.gradle.kts"):
        check_contains(rel, "includeInApk = false", "dependenciesInfo.includeInApk must stay false.")
        check_contains(rel, "includeInBundle = false", "dependenciesInfo.includeInBundle must stay false.")
        check_contains(rel, "include = false", "release vcsInfo.include must stay false for reproducible builds.")

    # Root build.gradle.kts: strict dependency locking, ArtProfile disabled, targetSdk >= 36 guard
    root_build = read_code("build.gradle.kts")
    if root_build is not None:
        if "LockMode.STRICT" not in root_build:
            violations.append(Violation("BC-BUILD-001", "build.gradle.kts", 1, "Root build must keep strict Gradle dependency locking (`LockMode.STRICT`)."))
        if 'name.contains("ArtProfile")' not in root_build:
            violations.append(Violation("BC-BUILD-001", "build.gradle.kts", 1, "ArtProfile tasks must remain disabled for reproducible builds."))
        target_guard = re.search(r"targetSdk\s*\?:\s*0\)\s*>=\s*(\d+)", root_build)
        if not target_guard or int(target_guard.group(1)) < 36:
            violations.append(Violation("BC-BUILD-001", "build.gradle.kts", 1, "Root build must enforce targetSdk >= 36 for Google Play compliance."))

    # Every Gradle module must maintain a gradle.lockfile
    for mod in ("app", "wear", "core/domain", "core/designsystem", "core/tor", "core/mesh"):
        lf = repo_root / mod / "gradle.lockfile"
        if not lf.is_file():
            violations.append(Violation("BC-BUILD-001", f"{mod}/gradle.lockfile", 1, "Missing Gradle dependency lockfile."))

    # Wear module invariants (API 33+ Bluetooth permissions without location; shared shipped app ID)
    wear_build = read_code("wear/build.gradle.kts")
    if wear_build is not None:
        if 'applicationId = "com.bitchat.droid"' not in wear_build:
            violations.append(Violation("BC-BUILD-001", "wear/build.gradle.kts", 1, "Wear must keep shipped applicationId `com.bitchat.droid`."))
        min_sdk_m = re.search(r"\bminSdk\s*=\s*(\d+)", wear_build)
        if not min_sdk_m or int(min_sdk_m.group(1)) < 33:
            violations.append(Violation("BC-BUILD-001", "wear/build.gradle.kts", 1, "Wear minSdk must remain >= 33 so BLE scanning never requires location."))

    # App unit test heap guard (prevents Robolectric OOM; accepts >= 2g or >= 2048m)
    app_build = read_code("app/build.gradle.kts")
    if app_build is not None:
        heap_mb = parse_heap_mb(app_build)
        if heap_mb is None or heap_mb < 2048:
            violations.append(Violation("BC-BUILD-001", "app/build.gradle.kts", 1, "App unit tests need maxHeapSize >= 2g for multi-SDK Robolectric sandboxes."))

    # Manifest RTL & security invariants
    check_contains("app/src/main/AndroidManifest.xml", 'android:supportsRtl="true"', "App manifest must keep `android:supportsRtl=\"true\"`.", rule_id="BC-UI-001", strip_comments=False)
    check_contains("app/src/main/java/com/bitchat/android/ui/AnimatedCount.kt", "softWrap = false", "AnimatedCount must keep `softWrap = false` so header counts never wrap vertically.", rule_id="BC-UI-002")
    check_contains("app/src/main/AndroidManifest.xml", 'android:allowBackup="false"', "App manifest must keep `android:allowBackup=\"false\"`.", rule_id="BC-SEC-003", strip_comments=False)
    check_contains("wear/src/main/AndroidManifest.xml", 'android:allowBackup="false"', "Wear manifest must keep `android:allowBackup=\"false\"`.", rule_id="BC-SEC-003", strip_comments=False)

    # MainActivity recents screenshot protection and history-launch guard
    check_contains("app/src/main/java/com/bitchat/android/MainActivity.kt", "setRecentsScreenshotEnabled(false)", "MainActivity must keep recents screenshot protection.", rule_id="BC-SEC-003")
    check_contains("app/src/main/java/com/bitchat/android/MainActivity.kt", "FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY", "MainActivity must guard against replaying intents launched from Recents history.", rule_id="BC-ANDROID-001")

    # Panic StartupWipe gating on entry points
    for rel in (
        "app/src/main/java/com/bitchat/android/MainActivity.kt",
        "app/src/main/java/com/bitchat/android/service/MeshForegroundService.kt",
        "app/src/main/java/com/bitchat/android/service/BootCompletedReceiver.kt",
        "app/src/main/java/com/bitchat/android/service/ConversationNotificationReceiver.kt",
    ):
        check_contains(rel, "StartupWipe.isIncompleteOnLaunch", f"{rel} must gate on `StartupWipe.isIncompleteOnLaunch` so incomplete panic wipes fail closed.", rule_id="BC-PANIC-001")

    return violations


def iter_kotlin_files(repo_root: pathlib.Path, roots: Iterable[str]) -> list[tuple[str, str]]:
    result: list[tuple[str, str]] = []
    for root in roots:
        base = repo_root / root
        if not base.is_dir():
            continue
        for dirpath, _, filenames in os.walk(base):
            for fn in sorted(filenames):
                if fn.endswith(".kt"):
                    full = pathlib.Path(dirpath) / fn
                    rel = full.relative_to(repo_root).as_posix()
                    result.append((rel, full.read_text(encoding="utf-8", errors="replace")))
    result.sort(key=lambda item: item[0])
    return result


def run_all_checks(repo_root: pathlib.Path) -> list[Violation]:
    violations: list[Violation] = []
    prod_files = iter_kotlin_files(repo_root, PROD_ROOTS)
    test_files = iter_kotlin_files(repo_root, TEST_ROOTS)

    for rel, src in prod_files:
        violations.extend(check_kotlin_prod_file(rel, src))
    for rel, src in test_files:
        violations.extend(check_kotlin_test_file(rel, src))

    violations.extend(check_r8_gson_rules(repo_root, prod_files))
    violations.extend(check_build_and_manifest_invariants(repo_root))
    violations.sort(key=lambda v: (v.rule_id, v.path, v.line))
    return violations


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Run bitchat-android static & structural CI guardrails.")
    parser.add_argument(
        "--root",
        type=pathlib.Path,
        default=pathlib.Path(__file__).resolve().parents[2],
        help="Repository root directory",
    )
    args = parser.parse_args(argv)
    repo_root = args.root.resolve()
    violations = run_all_checks(repo_root)
    if not violations:
        print("All static and structural CI guardrails passed.")
        return 0

    print(f"Found {len(violations)} CI guardrail violation(s):", file=sys.stderr)
    for v in violations:
        print(f"  {v.format()}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main())
