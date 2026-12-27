#!/usr/bin/env python3
"""Unit tests for tools/ci/check_guardrails.py covering every static & structural rule."""

from __future__ import annotations

import pathlib
import tempfile
import unittest

from tools.ci import check_guardrails as cg


class GuardrailChecksTest(unittest.TestCase):
    def test_coroutine_swallowed_cancellation_exception_is_flagged(self) -> None:
        bad = """
        suspend fun sync() {
            try {
                withContext(Dispatchers.IO) { doWork() }
            } catch (e: Exception) {
                Log.w(TAG, "failed")
            }
        }
        """
        violations = cg.check_kotlin_prod_file("app/src/main/java/Foo.kt", bad)
        self.assertEqual([v.rule_id for v in violations], ["BC-COROUTINE-001"])

    def test_coroutine_rethrown_cancellation_exception_passes(self) -> None:
        good_if = """
        suspend fun sync() {
            try {
                delay(100)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "failed")
            }
        }
        """
        good_prior = """
        suspend fun sync() {
            try {
                delay(100)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "failed")
            }
        }
        """
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/Foo.kt", good_if), [])
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/Foo.kt", good_prior), [])

    def test_runcatching_suspend_and_concurrency_and_locale_case_fold(self) -> None:
        bad_rc = "suspend fun fetch() = runCatching { withContext(Dispatchers.IO) { 1 } }.getOrNull()"
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/A.kt", bad_rc)], ["BC-COROUTINE-004"])

        bad_sync = "suspend fun work() { synchronized(lock) { delay(10) } }"
        bad_sleep = "suspend fun work() { Thread.sleep(10) }"
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/A.kt", bad_sync)], ["BC-CONCURRENCY-001"])
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/A.kt", bad_sleep)], ["BC-CONCURRENCY-001"])

        bad_case = "fun norm(s: String) = s.lowercase()"
        good_case = "fun norm(s: String) = s.lowercase(Locale.ROOT)"
        proto_path = "core/domain/src/main/java/com/bitchat/android/model/Id.kt"
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file(proto_path, bad_case)], ["BC-PROTO-002"])
        self.assertEqual(cg.check_kotlin_prod_file(proto_path, good_case), [])

    def test_nested_launch_inside_sync_try_does_not_false_positive(self) -> None:
        code = """
        fun init() {
            try {
                scope.launch {
                    flow.collect { }
                }
            } catch (e: Exception) {
                Log.e(TAG, "init failed")
            }
        }
        """
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/Foo.kt", code), [])

    def test_global_scope_and_ui_run_blocking_are_flagged(self) -> None:
        code = """
        fun load() {
            GlobalScope.launch { }
            runBlocking { }
        }
        """
        violations = cg.check_kotlin_prod_file("app/src/main/java/com/bitchat/android/ui/ChatScreen.kt", code)
        self.assertEqual(sorted(v.rule_id for v in violations), ["BC-COROUTINE-002", "BC-COROUTINE-003"])

    def test_direct_okhttp_or_socket_bypassing_tor_is_flagged(self) -> None:
        bad = "val client = OkHttpClient.Builder().build()"
        v_app = cg.check_kotlin_prod_file("app/src/main/java/com/bitchat/android/nostr/Fetcher.kt", bad)
        self.assertEqual([v.rule_id for v in v_app], ["BC-TOR-001"])
        # OkHttpProvider itself is allowed
        v_tor = cg.check_kotlin_prod_file("core/tor/src/main/java/com/bitchat/android/net/OkHttpProvider.kt", bad)
        self.assertEqual(v_tor, [])
        # Local LAN Wi-Fi Aware sockets are allowed
        v_lan = cg.check_kotlin_prod_file("app/src/main/java/com/bitchat/android/wifiaware/Link.kt", "val s = java.net.Socket()")
        self.assertEqual(v_lan, [])

    def test_spoofable_system_sender_check_is_flagged(self) -> None:
        bad = 'if (msg.sender == "system") renderNotice()'
        violations = cg.check_kotlin_prod_file("app/src/main/java/com/bitchat/android/ui/Row.kt", bad)
        self.assertEqual([v.rule_id for v in violations], ["BC-IDENTITY-001"])
        # Comments are ignored
        commented = '// Previously checked msg.sender == "system"'
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/com/bitchat/android/ui/Row.kt", commented), [])

    def test_sensitive_logging_is_flagged_but_redacted_length_passes(self) -> None:
        bad = 'Log.d(TAG, "key=$privateKey")'
        good = 'Log.d(TAG, "keyLen=${privateKey.size}")'
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/Foo.kt", bad)], ["BC-SEC-001"])
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/Foo.kt", good), [])

    def test_non_crypto_random_is_flagged_in_protocol_paths(self) -> None:
        bad = "import kotlin.random.Random\nval x = Random.nextInt()"
        v = cg.check_kotlin_prod_file("core/mesh/src/main/java/com/bitchat/android/mesh/Relay.kt", bad)
        self.assertEqual([x.rule_id for x in v], ["BC-SEC-002"])
        # Visual-only globe starfield is outside CSPRNG paths
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/com/bitchat/android/ui/globe/GlobeView.kt", bad), [])

    def test_webview_and_plain_secret_shared_prefs_are_flagged(self) -> None:
        bad = 'val p = context.getSharedPreferences("bitchat_private_key", 0)\nval w: WebView? = null'
        v = cg.check_kotlin_prod_file("app/src/main/java/Foo.kt", bad)
        self.assertEqual([x.rule_id for x in v], ["BC-SEC-003", "BC-SEC-003"])

    def test_signed_byte_sign_extension_is_flagged_and_masked_passes(self) -> None:
        bad = "val length = bytes[off + 1].toInt()"
        good_mask = "val length = bytes[off + 1].toInt() and 0xFF"
        good_submask = "val frames = packet[1].toInt() and 0x3F"
        good_helper = "val length = bytes[off + 1].toUnsignedInt()"
        path = "core/mesh/src/main/java/com/bitchat/android/protocol/Decoder.kt"
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file(path, bad)], ["BC-PROTO-001"])
        self.assertEqual(cg.check_kotlin_prod_file(path, good_mask), [])
        self.assertEqual(cg.check_kotlin_prod_file(path, good_submask), [])
        self.assertEqual(cg.check_kotlin_prod_file(path, good_helper), [])

    def test_pending_intent_mutability_and_compose_bitmap_decode_and_start_foreground(self) -> None:
        bad_pi = "val pi = PendingIntent.getActivity(ctx, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT)"
        good_pi = "val pi = PendingIntent.getActivity(ctx, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)"
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/A.kt", bad_pi)], ["BC-ANDROID-001"])
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/A.kt", good_pi), [])

        bad_bmp = "@Composable fun Photo(p: String) { val b = BitmapFactory.decodeFile(p) }"
        good_bmp = "@Composable fun Photo(p: String) { LaunchedEffect(p) { withContext(Dispatchers.IO) { BitmapFactory.decodeFile(p) } } }"
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/A.kt", bad_bmp)], ["BC-ANDROID-001"])
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/A.kt", good_bmp), [])

        bad_fgs = "fun onStart() { startForeground(1, notif) }"
        good_fgs = "fun onStart() { try { startForeground(1, notif) } catch (_: Exception) {} }"
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/MyService.kt", bad_fgs)], ["BC-ANDROID-001"])
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/MyService.kt", good_fgs), [])

    def test_raw_material_icons_and_bare_ignore(self) -> None:
        bad_icon = "val i = Icons.Default.Close"
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/ui/A.kt", bad_icon)], ["BC-UI-001"])
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/ui/PaperIcons.kt", bad_icon), [])

        bad_ui = "Divider()\nval c = Color(0xFF00FF00)"
        self.assertEqual(
            [v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/com/bitchat/android/onboarding/Step.kt", bad_ui)],
            ["BC-UI-002", "BC-UI-002"],
        )
        self.assertEqual(
            cg.check_kotlin_prod_file("app/src/main/java/com/bitchat/android/onboarding/Step.kt", "HorizontalDivider()"),
            [],
        )

        self.assertEqual([v.rule_id for v in cg.check_kotlin_test_file("app/src/test/java/A.kt", "@Ignore\n@Test fun x() {}")], ["BC-TEST-001"])
        self.assertEqual(cg.check_kotlin_test_file("app/src/test/java/A.kt", '@Ignore("Tracked in #42")\n@Test fun x() {}'), [])

    def test_inline_allow_with_reason_suppresses_matching_rule_only(self) -> None:
        code = """
        // guardrail-allow: BC-COROUTINE-002 - justified test fixture
        fun a() { GlobalScope.launch { } }
        """
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/A.kt", code), [])

    def test_r8_gson_rule_catches_unprotected_model_class(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            (root / "app").mkdir()
            (root / "app/proguard-rules.pro").write_text(
                "\n".join(
                    [
                        "-keepclassmembers class * { @com.google.gson.annotations.SerializedName <fields>; }",
                        "-keepclassmembers class * extends androidx.room.RoomDatabase { <init>(); }",
                        "-keepclassmembers class * implements com.google.firebase.components.ComponentRegistrar { public <init>(); }",
                        "-keepclassmembers class * implements android.location.LocationListener { public <methods>; }",
                        "-keep class info.guardianproject.arti.** { *; }",
                    ]
                ),
                encoding="utf-8",
            )
            bad_src = """
            package com.bitchat.android.ui.notices
            class NoticeMemory {
                private class Saved(val seen: Map<String, Long>?)
                fun read(s: String) = gson.fromJson(s, Saved::class.java)
            }
            """
            v = cg.check_r8_gson_rules(root, [("app/src/main/java/NoticeMemory.kt", bad_src)])
            self.assertEqual([x.rule_id for x in v], ["BC-R8-001"])

            good_src = bad_src.replace("val seen:", '@SerializedName("seen") val seen:')
            self.assertEqual(cg.check_r8_gson_rules(root, [("app/src/main/java/NoticeMemory.kt", good_src)]), [])


if __name__ == "__main__":
    unittest.main()
