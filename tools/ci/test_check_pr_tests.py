#!/usr/bin/env python3
"""Unit tests for tools/ci/check_pr_tests.py."""

from __future__ import annotations

import unittest

from tools.ci import check_pr_tests as cpt


class PrTestsGateTest(unittest.TestCase):
    def _make_diff(self, path: str, added_lines: list[str]) -> str:
        body = "\n".join(f"+{line}" for line in added_lines)
        return f"diff --git a/{path} b/{path}\n--- a/{path}\n+++ b/{path}\n@@ -1,0 +1,{len(added_lines)} @@\n{body}\n"

    def test_nontrivial_core_logic_change_without_tests_fails(self) -> None:
        diff = self._make_diff(
            "core/mesh/src/main/java/com/bitchat/android/mesh/Sync.kt",
            [f"val x{i} = {i}" for i in range(12)],
        )
        ok, msg = cpt.evaluate(diff, min_lines=10)
        self.assertFalse(ok)
        self.assertIn("without accompanying test changes", msg)

    def test_nontrivial_core_logic_change_with_tests_passes(self) -> None:
        diff = self._make_diff(
            "core/mesh/src/main/java/com/bitchat/android/mesh/Sync.kt",
            [f"val x{i} = {i}" for i in range(12)],
        ) + self._make_diff(
            "core/mesh/src/test/kotlin/com/bitchat/android/mesh/SyncTest.kt",
            ["@Test fun works() {}"],
        )
        ok, _ = cpt.evaluate(diff, min_lines=10)
        self.assertTrue(ok)

    def test_comment_and_import_only_edits_do_not_trigger(self) -> None:
        diff = self._make_diff(
            "app/src/main/java/com/bitchat/android/nostr/NostrRelayManager.kt",
            [f"// comment line {i}" for i in range(25)] + ["import java.util.Locale"],
        )
        ok, _ = cpt.evaluate(diff, min_lines=10)
        self.assertTrue(ok)

    def test_skip_trailer_allows_explicitly_justified_pr(self) -> None:
        diff = self._make_diff(
            "app/src/main/java/com/bitchat/android/nostr/NostrRelayManager.kt",
            [f"val x{i} = {i}" for i in range(15)],
        )
        ok, _ = cpt.evaluate(diff, commit_messages="chore: refactor\n\nSkip-Test-Check: pure rename")
        self.assertTrue(ok)


if __name__ == "__main__":
    unittest.main()
