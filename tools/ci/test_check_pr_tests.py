#!/usr/bin/env python3
"""Unit tests for tools/ci/check_pr_tests.py including stale-base merge-commit git scenarios."""

from __future__ import annotations

import pathlib
import subprocess
import tempfile
import unittest

from tools.ci import check_pr_tests as cpt


class PrTestsGateTest(unittest.TestCase):
    def _make_diff(self, path: str, added_lines: list[str]) -> str:
        body = "\n".join(f"+{line}" for line in added_lines)
        return f"diff --git a/{path} b/{path}\n--- a/{path}\n+++ b/{path}\n@@ -1,0 +1,{len(added_lines)} @@\n{body}\n"

    def _git(self, repo: pathlib.Path, *args: str) -> str:
        return subprocess.check_output(
            ["git", *args],
            cwd=repo,
            text=True,
            stderr=subprocess.STDOUT,
        ).strip()

    def _init_repo(self, repo: pathlib.Path) -> None:
        self._git(repo, "init", "-b", "main")
        self._git(repo, "config", "user.email", "test@example.invalid")
        self._git(repo, "config", "user.name", "Test User")
        (repo / "README.md").write_text("init\n", encoding="utf-8")
        self._git(repo, "add", ".")
        self._git(repo, "commit", "-m", "initial")

    def test_nontrivial_core_logic_change_without_tests_fails(self) -> None:
        diff = self._make_diff(
            "core/mesh/src/main/java/com/bitchat/android/mesh/Sync.kt",
            [f"val x{i} = {i}" for i in range(12)],
        )
        ok, msg = cpt.evaluate(diff, min_lines=10)
        self.assertFalse(ok)
        self.assertIn("without accompanying Kotlin/Java test additions", msg)

    def test_nontrivial_core_logic_change_with_jvm_tests_passes(self) -> None:
        diff = self._make_diff(
            "core/mesh/src/main/java/com/bitchat/android/mesh/Sync.kt",
            [f"val x{i} = {i}" for i in range(12)],
        ) + self._make_diff(
            "core/mesh/src/test/kotlin/com/bitchat/android/mesh/SyncTest.kt",
            ["@Test fun works() {}"],
        )
        ok, _ = cpt.evaluate(diff, min_lines=10)
        self.assertTrue(ok)

    def test_deleting_test_lines_or_python_comment_does_not_satisfy_jvm_gate(self) -> None:
        core_diff = self._make_diff(
            "core/mesh/src/main/java/com/bitchat/android/mesh/Sync.kt",
            [f"val x{i} = {i}" for i in range(12)],
        )
        del_test_diff = (
            "diff --git a/app/src/test/kotlin/FooTest.kt b/app/src/test/kotlin/FooTest.kt\n"
            "--- a/app/src/test/kotlin/FooTest.kt\n"
            "+++ b/app/src/test/kotlin/FooTest.kt\n"
            "@@ -1,2 +0,0 @@\n"
            "-@Test fun old() {}\n"
        )
        py_comment_diff = self._make_diff("tools/ci/test_check_guardrails.py", ["# comment"])
        brace_only_test = self._make_diff("app/src/test/kotlin/FooTest.kt", ["}"])
        ok1, _ = cpt.evaluate(core_diff + del_test_diff, min_lines=10)
        ok2, _ = cpt.evaluate(core_diff + py_comment_diff, min_lines=10)
        ok3, _ = cpt.evaluate(core_diff + brace_only_test, min_lines=10)
        self.assertFalse(ok1)
        self.assertFalse(ok2)
        self.assertFalse(ok3)

    def test_comment_and_import_only_edits_do_not_trigger(self) -> None:
        diff = self._make_diff(
            "app/src/main/java/com/bitchat/android/nostr/NostrRelayManager.kt",
            [f"// comment line {i}" for i in range(25)] + ["import java.util.Locale"],
        )
        ok, _ = cpt.evaluate(diff, min_lines=10)
        self.assertTrue(ok)

    def test_skip_trailer_requires_reason_on_same_line(self) -> None:
        diff = self._make_diff(
            "app/src/main/java/com/bitchat/android/nostr/NostrRelayManager.kt",
            [f"val x{i} = {i}" for i in range(15)],
        )
        ok_valid, _ = cpt.evaluate(diff, commit_messages="chore: refactor\n\nSkip-Test-Check: pure rename")
        ok_empty_newline, _ = cpt.evaluate(
            diff,
            commit_messages="chore: refactor\n\nSkip-Test-Check:\nSigned-off-by: Someone",
        )
        self.assertTrue(ok_valid)
        self.assertFalse(ok_empty_newline)

    def test_stale_base_merge_commit_ignores_main_commits_for_both_pass_and_fail(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = pathlib.Path(tmp)
            self._init_repo(repo)
            # 1. Docs-only PR branched from stale base while main later adds core logic (without tests)
            self._git(repo, "checkout", "-b", "docs-pr")
            (repo / "README.md").write_text("docs update\n", encoding="utf-8")
            self._git(repo, "add", ".")
            self._git(repo, "commit", "-m", "docs: update readme")
            docs_head = self._git(repo, "rev-parse", "HEAD")

            self._git(repo, "checkout", "main")
            core_file = repo / "core/mesh/src/main/java/com/bitchat/android/mesh/MainWork.kt"
            core_file.parent.mkdir(parents=True, exist_ok=True)
            core_file.write_text("\n".join(f"val m{i} = {i}" for i in range(15)) + "\n", encoding="utf-8")
            self._git(repo, "add", ".")
            self._git(repo, "commit", "-m", "main: core work")

            # Simulate GitHub Actions refs/pull/N/merge (first parent = main, second parent = PR head)
            self._git(repo, "checkout", "--detach", "main")
            self._git(repo, "merge", "--no-ff", docs_head, "-m", "Merge PR docs")
            ok_docs, msg_docs = cpt.run_git_check("auto", "HEAD", min_lines=10, cwd=repo)
            self.assertTrue(ok_docs, msg_docs)

            # 2. Untested core-logic PR must STILL FAIL even when main merged a test & Skip-Test-Check
            self._git(repo, "checkout", "-b", "untested-pr", "main~1")
            pr_core = repo / "core/mesh/src/main/java/com/bitchat/android/mesh/PrWork.kt"
            pr_core.parent.mkdir(parents=True, exist_ok=True)
            pr_core.write_text("\n".join(f"val p{i} = {i}" for i in range(15)) + "\n", encoding="utf-8")
            self._git(repo, "add", ".")
            self._git(repo, "commit", "-m", "feat: untested core work")
            pr_head = self._git(repo, "rev-parse", "HEAD")

            self._git(repo, "checkout", "main")
            main_test = repo / "core/mesh/src/test/kotlin/com/bitchat/android/mesh/MainTest.kt"
            main_test.parent.mkdir(parents=True, exist_ok=True)
            main_test.write_text("@Test fun mainTest() {}\n", encoding="utf-8")
            self._git(repo, "add", ".")
            self._git(repo, "commit", "-m", "main: add test\n\nSkip-Test-Check: main skip")

            self._git(repo, "checkout", "--detach", "main")
            self._git(repo, "merge", "--no-ff", pr_head, "-m", "Merge PR untested")
            ok_untested, msg_untested = cpt.run_git_check("auto", "HEAD", min_lines=10, cwd=repo)
            self.assertFalse(ok_untested, msg_untested)

    def test_renamed_core_file_with_new_logic_lines_is_caught(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = pathlib.Path(tmp)
            self._init_repo(repo)
            old_path = repo / "core/mesh/src/main/java/com/bitchat/android/mesh/OldName.kt"
            old_path.parent.mkdir(parents=True, exist_ok=True)
            base_lines = [f"val existing{i} = {i}" for i in range(40)]
            old_path.write_text("\n".join(base_lines) + "\n", encoding="utf-8")
            self._git(repo, "add", ".")
            self._git(repo, "commit", "-m", "add OldName")

            self._git(repo, "checkout", "-b", "rename-pr")
            new_path = repo / "core/mesh/src/main/java/com/bitchat/android/mesh/NewName.kt"
            old_path.rename(new_path)
            new_path.write_text(
                "\n".join(base_lines + [f"val added{i} = {i}" for i in range(12)]) + "\n",
                encoding="utf-8",
            )
            self._git(repo, "add", "-A")
            self._git(repo, "commit", "-m", "rename with added logic")

            ok, msg = cpt.run_git_check("main", "HEAD", min_lines=10, cwd=repo)
            self.assertFalse(ok, msg)


if __name__ == "__main__":
    unittest.main()
