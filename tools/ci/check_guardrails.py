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


def find_matching_brace(text: str, open_idx: int) -> int:
    depth = 0
    i = open_idx
    n = len(text)
    while i < n:
        ch = text[i]
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return i
        i += 1
    return n - 1


def find_matching_paren(text: str, open_idx: int) -> int:
    depth = 0
    i = open_idx
    n = len(text)
    while i < n:
        ch = text[i]
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return i
        i += 1
    return n - 1


def strip_nested_coroutine_builders(text: str) -> str:
    """Remove bodies of nested launch/async lambdas so outer non-suspending try blocks don't false-positive."""
    out = list(text)
    for m in re.finditer(r"\b(?:launch|async)\s*(?:\([^)]*\))?\s*\{", text):
        open_b = m.end() - 1
        close_b = find_matching_brace(text, open_b)
        for idx in range(open_b + 1, close_b):
            if out[idx] != "\n":
                out[idx] = " "
    return "".join(out)


def line_number_at(text: str, offset: int) -> int:
    return text.count("\n", 0, offset) + 1


# ---------------------------------------------------------------------------
# Kotlin Source Guardrails
# ---------------------------------------------------------------------------

# Unambiguous suspending primitives that actually suspend (excludes non-suspending ensureActive/Thread.join/CountDownLatch.await(t, u))
SUSPEND_BLOCKING_RE = re.compile(
    r"\b(?:delay|withContext|setForeground|collect|collectLatest|emit|"
    r"receive|yield|suspendCancellableCoroutine|withTimeout|withTimeoutOrNull)\s*[({]"
    r"|\bawait\s*\(\s*\)"
    r"|(?:Actor|Channel|effect|_effect|events|queue)\.send\s*\("
)

LOCALE_SAFE_PROTOCOL_PATHS = (
    "core/domain/src/main/java/com/bitchat/android/model/",
    "core/mesh/src/main/java/com/bitchat/android/protocol/",
    "core/mesh/src/main/java/com/bitchat/android/crypto/",
    "core/mesh/src/main/java/com/bitchat/android/noise/",
)

BARE_CASE_FOLD_RE = re.compile(r"\.(?:lowercase|uppercase)\s*\(\s*\)")

CATCH_BROAD_RE = re.compile(r"\bcatch\s*\(\s*(\w+)\s*:\s*(?:Exception|Throwable)\s*\)\s*\{")
TRY_BLOCK_RE = re.compile(r"\btry\s*\{")

DIRECT_NET_RE = re.compile(
    r"\b(?:OkHttpClient(?:\.Builder)?\s*\(\s*\)|HttpURLConnection\b|"
    r"\.openConnection\s*\(|java\.net\.Socket\s*\()"
)

SPOOFABLE_SYSTEM_RE = re.compile(
    r"\.sender\s*(?:==|!=)\s*\"system\"|\.sender\.equals\(\s*\"system\""
)

SENSITIVE_LOG_RE = re.compile(
    r"\bLog\.[dviwe]\s*\([^)\n]*"
    r"(?:\$\{?\s*(?:privateKey|secretKey|nsec|sharedSecret|sessionKey|passphrase|mnemonic|"
    r"staticPrivateKey|localStaticPrivateKey|subscriptionId)\b(?![.\w]*\.(?:size|length|isEmpty|isNotEmpty|take\())"
    r"|\+\s*(?:privateKey|secretKey|nsec|sharedSecret|sessionKey|passphrase|mnemonic|"
    r"staticPrivateKey|localStaticPrivateKey|subscriptionId)\b(?![.\w]*\.(?:size|length|isEmpty|isNotEmpty|take\()))"
)

NON_CRYPTO_RANDOM_RE = re.compile(r"\b(?:kotlin\.random\.Random|java\.util\.Random)\b")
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

PLAIN_SECRET_PREFS_RE = re.compile(
    r"\bgetSharedPreferences\s*\(\s*\"[^\"]*(?:key|secret|private|nsec|seed|identity|crypto)[^\"]*\"",
    re.IGNORECASE,
)

WEBVIEW_RE = re.compile(r"\b(?:android\.webkit\.)?WebView\b")

SIGNED_BYTE_TO_INT_RE = re.compile(
    r"(?:\b(?:byte|b|tag|typeByte|lenByte|lengthByte|flagsByte|headerByte)\b"
    r"|\b(?:bytes|data|payload|buf|buffer|frame|tlv|packet)\s*\[[^\]\n]+\])"
    r"\.toInt\(\)(?!\s*(?:and\s+0x[0-9a-fA-F]+|==\s*[01]\b|!=\s*[01]\b))"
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


def check_kotlin_prod_file(rel_path: str, source: str) -> list[Violation]:
    violations: list[Violation] = []
    raw_lines = source.splitlines()
    code_only = strip_kotlin_comments_and_strings(source)
    code_with_strings = strip_kotlin_comments_only(source)

    def report(rule_id: str, line_no: int, message: str) -> None:
        if not is_allowed(raw_lines, line_no, rule_id):
            violations.append(Violation(rule_id, rel_path, line_no, message))

    # BC-COROUTINE-001: Swallowed CancellationException when catching Exception/Throwable around suspend calls
    for try_m in TRY_BLOCK_RE.finditer(code_only):
        try_open = try_m.end() - 1
        try_close = find_matching_brace(code_only, try_open)
        try_body = strip_nested_coroutine_builders(code_only[try_open : try_close + 1])
        if not SUSPEND_BLOCKING_RE.search(try_body):
            continue
        # Scan consecutive catch clauses right after this try block
        cursor = try_close + 1
        saw_cancellation_catch = False
        while cursor < len(code_only):
            rest = code_only[cursor:]
            ws_m = re.match(r"\s*", rest)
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
            if "CancellationException" in c_type:
                saw_cancellation_catch = True
            elif c_type in ("Exception", "Throwable", "java.lang.Exception", "java.lang.Throwable"):
                if not saw_cancellation_catch:
                    if "CancellationException" not in c_body and not re.search(r"\bthrow\b", c_body):
                        report(
                            "BC-COROUTINE-001",
                            line_number_at(code_only, cursor),
                            "Catching Exception/Throwable around suspending calls swallows CancellationException; "
                            "rethrow CancellationException (e.g. `if (e is CancellationException) throw e`).",
                        )
            cursor = c_close + 1

    # BC-COROUTINE-004: runCatching around suspending calls swallows CancellationException
    for rc_m in re.finditer(r"\brunCatching\s*\{", code_only):
        rc_open = rc_m.end() - 1
        rc_close = find_matching_brace(code_only, rc_open)
        rc_body = strip_nested_coroutine_builders(code_only[rc_open : rc_close + 1])
        if not SUSPEND_BLOCKING_RE.search(rc_body):
            continue
        # Exclude `runCatching { runBlocking { ... } }` (intentional blocking bridge)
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
    for syn_m in re.finditer(r"\bsynchronized\s*\([^)]*\)\s*\{", code_only):
        syn_open = syn_m.end() - 1
        syn_close = find_matching_brace(code_only, syn_open)
        syn_body = strip_nested_coroutine_builders(code_only[syn_open : syn_close + 1])
        if SUSPEND_BLOCKING_RE.search(syn_body):
            report(
                "BC-CONCURRENCY-001",
                line_number_at(code_only, syn_m.start()),
                "Do not invoke suspending calls while holding a synchronized monitor lock (deadlock risk); use Mutex or release lock first.",
            )
    for sf_m in re.finditer(r"\bsuspend\s+fun\b[^{=]*\{", code_only):
        sf_open = sf_m.end() - 1
        sf_close = find_matching_brace(code_only, sf_open)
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
    is_tor_owner = rel_path.endswith("core/tor/src/main/java/com/bitchat/android/net/OkHttpProvider.kt")
    is_local_lan = "/wifiaware/" in rel_path or "/hotspot/" in rel_path
    if not is_tor_owner and not is_local_lan:
        for m in DIRECT_NET_RE.finditer(code_only):
            report(
                "BC-TOR-001",
                line_number_at(code_only, m.start()),
                "Direct HTTP/Socket client bypasses Tor routing; use OkHttpProvider instead.",
            )

    # BC-IDENTITY-001: No spoofable string-based identity checks
    for m in SPOOFABLE_SYSTEM_RE.finditer(code_with_strings):
        report(
            "BC-IDENTITY-001",
            line_number_at(code_with_strings, m.start()),
            'Do not identify system notices by sender == "system"; use MessageAuthor / isAppNotice.',
        )

    # BC-SEC-001: No logging sensitive cryptographic variables
    for m in SENSITIVE_LOG_RE.finditer(code_with_strings):
        report(
            "BC-SEC-001",
            line_number_at(code_with_strings, m.start()),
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

    # BC-SEC-003: No WebView and no plain SharedPreferences for key/secret/identity storage
    for m in WEBVIEW_RE.finditer(code_only):
        report(
            "BC-SEC-003",
            line_number_at(code_only, m.start()),
            "WebView is disallowed without security hardening review; use native Compose components.",
        )
    for m in PLAIN_SECRET_PREFS_RE.finditer(code_with_strings):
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
            # Flag when used in arithmetic, shifts, comparisons, or length/type/size assignments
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
        if not PENDING_INTENT_FLAG_RE.search(call_expr):
            report(
                "BC-ANDROID-001",
                line_number_at(code_only, m.start()),
                "PendingIntent must explicitly specify FLAG_IMMUTABLE or FLAG_MUTABLE.",
            )

    # Check BitmapFactory.decode* / .readBytes() directly inside @Composable functions (outside Dispatchers.IO/Default)
    for comp_m in re.finditer(r"@Composable\b", code_only):
        fun_m = re.search(r"\bfun\s+[^{=]*\{", code_only[comp_m.end() : comp_m.end() + 400])
        if not fun_m:
            continue
        f_open = comp_m.end() + fun_m.end() - 1
        f_close = find_matching_brace(code_only, f_open)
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

    # Check Service.startForeground(id, notification, ...) calls (2+ args) are inside a try block
    if rel_path.endswith("Service.kt"):
        for sf_m in START_FOREGROUND_RE.finditer(code_only):
            open_p = sf_m.end() - 1
            close_p = find_matching_paren(code_only, open_p)
            args_text = code_only[open_p + 1 : close_p]
            if "," not in args_text:
                # 1-arg internal wrapper method (e.g., startForeground(activePeers))
                continue
            window = code_only[max(0, sf_m.start() - 900) : sf_m.start()]
            if "try" not in window:
                report(
                    "BC-ANDROID-001",
                    line_number_at(code_only, sf_m.start()),
                    "startForeground() must be guarded in a try/catch block for ForegroundServiceStartNotAllowedException/SecurityException.",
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

GSON_CLASS_REF_RE = re.compile(r"\bgson\.fromJson\s*\([^,\n]+,\s*([A-Za-z0-9_.]+)::class\.java")
STD_GSON_TYPES = {"Map", "List", "Set", "String", "Any", "JsonElement", "JsonObject", "JsonArray"}


def check_r8_gson_rules(repo_root: pathlib.Path, prod_files: list[tuple[str, str]]) -> list[Violation]:
    violations: list[Violation] = []
    proguard_files = [
        repo_root / "app/proguard-rules.pro",
        repo_root / "wear/proguard-rules.pro",
        repo_root / "core/mesh/consumer-rules.pro",
    ]
    proguard_text = "\n".join(p.read_text(encoding="utf-8") for p in proguard_files if p.is_file())

    # 1. Critical R8 rules must stay present in app/proguard-rules.pro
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

    # 2. Every class passed to gson.fromJson(..., Foo::class.java) must be kept via ProGuard or @SerializedName
    kept_packages = [
        m.group(1)
        for m in re.finditer(r"-keep\s+class\s+([A-Za-z0-9_.]+)\.\*\*", proguard_text)
    ]
    kept_classes = set(
        re.findall(r"-keep\s+class\s+([A-Za-z0-9_.$]+)", proguard_text)
    )

    for rel_path, source in prod_files:
        raw_lines = source.splitlines()
        code = strip_kotlin_comments_and_strings(source)
        pkg_m = re.search(r"^\s*package\s+([A-Za-z0-9_.]+)", code, re.MULTILINE)
        pkg = pkg_m.group(1) if pkg_m else ""
        for m in GSON_CLASS_REF_RE.finditer(code):
            cls_ref = m.group(1)
            simple = cls_ref.split(".")[-1]
            if simple in STD_GSON_TYPES:
                continue
            line_no = line_number_at(code, m.start())
            if is_allowed(raw_lines, line_no, "BC-R8-001"):
                continue
            # Check if package is wildcard-kept or class is explicitly kept
            in_kept_pkg = any(pkg == kp or pkg.startswith(kp + ".") for kp in kept_packages)
            in_kept_cls = any(kc.endswith("." + simple) or kc.endswith("$" + simple) or kc.endswith("$*") and pkg in kc for kc in kept_classes)
            # Or if the class declaration in the same file uses @SerializedName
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
    return violations


def check_build_and_manifest_invariants(repo_root: pathlib.Path) -> list[Violation]:
    violations: list[Violation] = []

    def check_contains(rel: str, needle: str, msg: str, rule_id: str = "BC-BUILD-001") -> None:
        p = repo_root / rel
        if not p.is_file():
            violations.append(Violation(rule_id, rel, 1, f"Expected file missing: {msg}"))
            return
        text = p.read_text(encoding="utf-8")
        if needle not in text:
            violations.append(Violation(rule_id, rel, 1, msg))

    # Lint abortOnError = true across every module (prevents silently neutering lint again)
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
    check_contains("build.gradle.kts", "LockMode.STRICT", "Root build must keep strict Gradle dependency locking (`LockMode.STRICT`).")
    check_contains("build.gradle.kts", 'name.contains("ArtProfile")', "ArtProfile tasks must remain disabled for reproducible builds.")
    check_contains("build.gradle.kts", "targetSdk ?: 0) >= 36", "Root build must keep Google Play targetSdk >= 36 guard.")

    # Every Gradle module must maintain a gradle.lockfile
    for mod in ("app", "wear", "core/domain", "core/designsystem", "core/tor", "core/mesh"):
        lf = repo_root / mod / "gradle.lockfile"
        if not lf.is_file():
            violations.append(Violation("BC-BUILD-001", f"{mod}/gradle.lockfile", 1, "Missing Gradle dependency lockfile."))

    # Wear module invariants (API 33+ Bluetooth permissions without location; shared shipped app ID)
    check_contains("wear/build.gradle.kts", 'applicationId = "com.bitchat.droid"', "Wear must keep shipped applicationId `com.bitchat.droid`.")
    check_contains("wear/build.gradle.kts", "minSdk = 33", "Wear minSdk must stay >= 33 so BLE scanning never requires location.")

    # App unit test heap guard (prevents Robolectric OOM)
    check_contains("app/build.gradle.kts", 'maxHeapSize = "2g"', "App unit tests need >= 2g heap for multi-SDK Robolectric sandboxes.")

    # Manifest RTL & security invariants
    check_contains("app/src/main/AndroidManifest.xml", 'android:supportsRtl="true"', "App manifest must keep `android:supportsRtl=\"true\"`.", rule_id="BC-UI-001")
    check_contains("app/src/main/java/com/bitchat/android/ui/AnimatedCount.kt", "softWrap = false", "AnimatedCount must keep `softWrap = false` so header counts never wrap vertically.", rule_id="BC-UI-002")
    check_contains("app/src/main/AndroidManifest.xml", 'android:allowBackup="false"', "App manifest must keep `android:allowBackup=\"false\"`.", rule_id="BC-SEC-003")
    check_contains("wear/src/main/AndroidManifest.xml", 'android:allowBackup="false"', "Wear manifest must keep `android:allowBackup=\"false\"`.", rule_id="BC-SEC-003")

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
