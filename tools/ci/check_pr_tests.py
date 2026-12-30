#!/usr/bin/env python3
"""Enforce that non-trivial core logic PR changes include accompanying Kotlin/Java tests.

Aligns CI with docs/testing-conventions.md ("A fixed bug must retain its smallest reproducing
input as a regression test") without requiring external coverage dependencies.
"""

from __future__ import annotations

import argparse
import pathlib
import re
import subprocess
import sys


CORE_LOGIC_PREFIXES = (
    "core/domain/src/main/",
    "core/mesh/src/main/",
    "core/tor/src/main/",
    "app/src/main/java/com/bitchat/android/bridge/",
    "app/src/main/java/com/bitchat/android/crypto/",
    "app/src/main/java/com/bitchat/android/features/",
    "app/src/main/java/com/bitchat/android/geohash/",
    "app/src/main/java/com/bitchat/android/groups/",
    "app/src/main/java/com/bitchat/android/hotspot/",
    "app/src/main/java/com/bitchat/android/mesh/",
    "app/src/main/java/com/bitchat/android/nostr/",
    "app/src/main/java/com/bitchat/android/panic/",
    "app/src/main/java/com/bitchat/android/service/",
    "app/src/main/java/com/bitchat/android/services/",
    "app/src/main/java/com/bitchat/android/ui/session/",
    "app/src/main/java/com/bitchat/android/util/",
    "app/src/main/java/com/bitchat/android/wifiaware/",
    "wear/src/main/java/com/bitchat/watch/groups/",
    "wear/src/main/java/com/bitchat/watch/mesh/",
    "wear/src/main/java/com/bitchat/watch/notification/",
    "wear/src/main/java/com/bitchat/watch/service/",
)

CORE_LOGIC_FILES = {
    "app/src/main/java/com/bitchat/android/ui/ChatViewModel.kt",
    "app/src/main/java/com/bitchat/android/ui/CommandProcessor.kt",
    "app/src/main/java/com/bitchat/android/ui/MediaSendingManager.kt",
    "app/src/main/java/com/bitchat/android/ui/MessageManager.kt",
    "app/src/main/java/com/bitchat/android/ui/PrivateChatManager.kt",
    "app/src/main/java/com/bitchat/android/ui/VerificationHandler.kt",
}

JVM_TEST_PATH_RE = re.compile(
    r"(?:^|/)src/(?:test|androidTest|composerAndroidTest|testFixtures)/.*\.(?:kt|java)$"
)

SKIP_TRAILER_RE = re.compile(r"^[ \t]*Skip-Test-Check:[ \t]*\S+", re.MULTILINE | re.IGNORECASE)


def is_core_logic_file(path: str) -> bool:
    if not path.endswith((".kt", ".java")):
        return False
    return path in CORE_LOGIC_FILES or path.startswith(CORE_LOGIC_PREFIXES)


def is_jvm_test_file(path: str) -> bool:
    return bool(JVM_TEST_PATH_RE.search(path))


def is_code_line(line: str) -> bool:
    s = line.strip()
    if not s:
        return False
    if s.startswith(("//", "/*", "*", "*/", "import ", "package ")):
        return False
    if re.fullmatch(r"[{}()\[\];,]+", s):
        return False
    return True


def analyze_diff(diff_text: str) -> tuple[dict[str, int], dict[str, int]]:
    """Return (core_logic_added_lines, jvm_test_added_lines) by file from a unified=0 git diff."""
    core_counts: dict[str, int] = {}
    test_counts: dict[str, int] = {}
    current_path: str | None = None

    for raw in diff_text.splitlines():
        if raw.startswith("+++ b/"):
            current_path = raw[6:]
            continue
        if raw.startswith("+++ /dev/null"):
            current_path = None
            continue
        if current_path is None:
            continue
        if raw.startswith("+") and not raw.startswith("+++"):
            if not is_code_line(raw[1:]):
                continue
            if is_core_logic_file(current_path):
                core_counts[current_path] = core_counts.get(current_path, 0) + 1
            elif is_jvm_test_file(current_path):
                test_counts[current_path] = test_counts.get(current_path, 0) + 1

    return core_counts, test_counts


def evaluate(
    diff_text: str,
    commit_messages: str = "",
    min_lines: int = 10,
) -> tuple[bool, str]:
    if SKIP_TRAILER_RE.search(commit_messages):
        return True, "Skipped via explicit Skip-Test-Check trailer."

    core_counts, test_counts = analyze_diff(diff_text)
    total_core = sum(core_counts.values())
    if total_core < min_lines:
        return True, f"Core logic diff has {total_core} added executable line(s) (< {min_lines}); test check passed."
    if test_counts:
        total_test = sum(test_counts.values())
        return (
            True,
            f"Core logic diff ({total_core} lines) is accompanied by {len(test_counts)} Kotlin/Java test file(s) (+{total_test} lines).",
        )

    files_summary = ", ".join(f"{p} (+{n})" for p, n in sorted(core_counts.items())[:8])
    return (
        False,
        f"Modified {total_core} executable core-logic line(s) without accompanying Kotlin/Java test additions: {files_summary}. "
        "Add unit/contract tests (or document a justified `Skip-Test-Check: <reason>` trailer).",
    )


def resolve_base_ref(base: str, head: str, cwd: pathlib.Path | None = None) -> str:
    """Resolve effective diff base.

    In GitHub Actions pull_request checkouts, HEAD is a synthetic merge commit whose first parent
    (HEAD^1) is current main and whose second parent (HEAD^2) is the PR head, while
    github.event.pull_request.base.sha can lag behind main. Using HEAD^1 when HEAD is a merge
    commit whose first parent descends from `base` guarantees we inspect only the PR's own changes.
    """
    if base != "auto":
        return base
    has_second_parent = subprocess.run(
        ["git", "rev-parse", "--verify", "-q", f"{head}^2"],
        cwd=cwd,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    ).returncode == 0
    if has_second_parent:
        return f"{head}^1"
    raise SystemExit("--base=auto requires a PR merge commit with two parents; pass --base <ref> explicitly.")


def run_git_check(
    base: str,
    head: str = "HEAD",
    min_lines: int = 10,
    cwd: pathlib.Path | None = None,
) -> tuple[bool, str]:
    effective_base = resolve_base_ref(base, head, cwd=cwd)
    # Include renames (AMR) with rename detection so renamed files with added logic lines are checked
    # without counting unchanged moved lines.
    diff_text = subprocess.check_output(
        ["git", "diff", "--unified=0", "-M", "--diff-filter=AMR", f"{effective_base}...{head}"],
        cwd=cwd,
        text=True,
        errors="replace",
    )
    commit_messages = subprocess.check_output(
        ["git", "log", "--format=%B", f"{effective_base}..{head}"],
        cwd=cwd,
        text=True,
        errors="replace",
    )
    return evaluate(diff_text, commit_messages, min_lines=min_lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Require tests for non-trivial core logic PR changes.")
    parser.add_argument("--base", required=True, help="Git base ref/SHA (or 'auto' for PR merge commit HEAD^1)")
    parser.add_argument("--head", default="HEAD", help="Git head ref or SHA (default: HEAD)")
    parser.add_argument("--min-lines", type=int, default=10, help="Minimum added core-logic lines requiring tests")
    args = parser.parse_args(argv)

    ok, message = run_git_check(args.base, args.head, min_lines=args.min_lines)
    stream = sys.stdout if ok else sys.stderr
    print(message, file=stream)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
