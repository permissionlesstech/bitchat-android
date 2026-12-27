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
        bad_sleep = "suspend fun work(timeoutMs: Long = 10L) { Thread.sleep(timeoutMs) }"
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/A.kt", bad_sync)], ["BC-CONCURRENCY-001"])
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/A.kt", bad_sleep)], ["BC-CONCURRENCY-001"])

        # Bodiless interface suspend fun must NOT bleed into any following declaration
        interface_then_worker = """
        interface Fetcher {
            suspend fun load(id: String = "x"): String
            suspend fun refresh()
        }
        sealed class Worker {
            companion object {
                fun runOnThread() { Thread.sleep(10) }
            }
        }
        """
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/A.kt", interface_then_worker), [])

        # DatagramSocket.receive(packet) (1-arg blocking I/O) is not Kotlin Channel.receive()
        datagram = """
        fun read(socket: DatagramSocket, packet: DatagramPacket) {
            try {
                socket.receive(packet)
            } catch (e: Exception) {
                Log.w(TAG, "closed")
            }
        }
        """
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/A.kt", datagram), [])

        bad_case = "fun norm(s: String) = s.lowercase()"
        good_case = "fun norm(s: String) = s.lowercase(Locale.ROOT)"
        proto_path = "core/domain/src/main/java/com/bitchat/android/model/Id.kt"
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file(proto_path, bad_case)], ["BC-PROTO-002"])
        self.assertEqual(cg.check_kotlin_prod_file(proto_path, good_case), [])

    def test_nested_launch_with_nested_parens_inside_sync_try_does_not_false_positive(self) -> None:
        code = """
        fun init() {
            try {
                scope.launch(Job() + Dispatchers.IO) {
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

    def test_direct_okhttp_url_and_socket_bypassing_tor_are_all_flagged(self) -> None:
        cases = [
            "val client = OkHttpClient.Builder().build()",
            'val conn = URL("https://example.invalid").openConnection() as HttpsURLConnection',
            'val stream = java.net.URL("https://example.invalid").openStream()',
            'val body = URL("https://example.invalid").readText()',
            "val ch = SocketChannel.open()",
            'import java.net.Socket\nval s = Socket("example.invalid", 80)',
            'val s = java.net.Socket("example.invalid", 80)',
        ]
        for bad in cases:
            v_app = cg.check_kotlin_prod_file("app/src/main/java/com/bitchat/android/nostr/Fetcher.kt", bad)
            self.assertTrue(any(v.rule_id == "BC-TOR-001" for v in v_app), f"Expected BC-TOR-001 for: {bad}")

        # OkHttpProvider & ArtiTorManager in :core:tor are allowed
        self.assertEqual(
            cg.check_kotlin_prod_file(
                "core/tor/src/main/java/com/bitchat/android/net/OkHttpProvider.kt",
                "val client = OkHttpClient.Builder().build()",
            ),
            [],
        )
        self.assertEqual(
            cg.check_kotlin_prod_file(
                "core/tor/src/main/java/com/bitchat/android/net/ArtiTorManager.kt",
                'import java.net.Socket\nval s = Socket("127.0.0.1", 9060)',
            ),
            [],
        )
        # Local LAN Wi-Fi Aware sockets are allowed
        self.assertEqual(
            cg.check_kotlin_prod_file(
                "app/src/main/java/com/bitchat/android/wifiaware/Link.kt",
                "val s = java.net.Socket()",
            ),
            [],
        )

    def test_spoofable_system_sender_check_is_flagged(self) -> None:
        bad = 'if (msg.sender == "system") renderNotice()'
        violations = cg.check_kotlin_prod_file("app/src/main/java/com/bitchat/android/ui/Row.kt", bad)
        self.assertEqual([v.rule_id for v in violations], ["BC-IDENTITY-001"])
        commented = '// Previously checked msg.sender == "system"'
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/com/bitchat/android/ui/Row.kt", commented), [])

    def test_sensitive_logging_caught_even_after_nested_parens(self) -> None:
        bad_simple = 'Log.d(TAG, "key=$privateKey")'
        bad_after_paren = 'Log.d(TAG, "peer=${peer.take(8)} key=$privateKey")'
        bad_paren_in_string = 'Log.d(TAG, "step 1) key=$privateKey")'
        good = 'Log.d(TAG, "keyLen=${privateKey.size}")'
        # Unclosed paren inside a log string must NOT bleed into subsequent functions
        good_open_paren_in_string = 'fun a() { Log.d(TAG, "hello (") }\nfun b(privateKey: String) { val x = "$privateKey" }'
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/Foo.kt", bad_simple)], ["BC-SEC-001"])
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/Foo.kt", bad_after_paren)], ["BC-SEC-001"])
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/Foo.kt", bad_paren_in_string)], ["BC-SEC-001"])
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/Foo.kt", good), [])
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/Foo.kt", good_open_paren_in_string), [])

    def test_non_crypto_random_forms_are_flagged_in_protocol_paths(self) -> None:
        proto = "core/mesh/src/main/java/com/bitchat/android/mesh/Relay.kt"
        for bad in (
            "import kotlin.random.Random\nval x = Random.nextInt()",
            "import java.util.*\nval r = Random()",
            "val x = Math.random()",
        ):
            v = cg.check_kotlin_prod_file(proto, bad)
            self.assertTrue(any(x.rule_id == "BC-SEC-002" for x in v), f"Expected BC-SEC-002 for: {bad}")
        # Visual-only globe starfield is outside CSPRNG paths
        self.assertEqual(
            cg.check_kotlin_prod_file(
                "app/src/main/java/com/bitchat/android/ui/globe/GlobeView.kt",
                "val rnd = kotlin.random.Random(42)",
            ),
            [],
        )

    def test_webview_and_secret_shared_prefs_segment_boundaries(self) -> None:
        bad = 'val p = context.getSharedPreferences("bitchat_private_key", 0)\nval w: WebView? = null'
        v = cg.check_kotlin_prod_file("app/src/main/java/Foo.kt", bad)
        self.assertEqual([x.rule_id for x in v], ["BC-SEC-003", "BC-SEC-003"])
        # Non-secret preference containing substring "key" in "keyboard" must NOT be flagged
        good = 'val p = context.getSharedPreferences("keyboard_height", 0)'
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/Foo.kt", good), [])

    def test_signed_byte_sign_extension_and_valid_masks(self) -> None:
        path = "core/mesh/src/main/java/com/bitchat/android/protocol/Decoder.kt"
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file(path, "val length = bytes[off + 1].toInt()")], ["BC-PROTO-001"])
        for good in (
            "val length = bytes[off + 1].toInt() and 0xFF",
            "val frames = packet[1].toInt() and 0x3F",
            "val length = bytes[off + 1].toInt() and 255",
            "val length = bytes[off + 1].toInt() and BYTE_MASK",
            "val neg = b.toInt() < 0",
            "val length = bytes[off + 1].toUnsignedInt()",
        ):
            self.assertEqual(cg.check_kotlin_prod_file(path, good), [], f"False positive on: {good}")

    def test_pending_intent_compose_default_args_and_start_foreground_nesting(self) -> None:
        bad_pi = "val pi = PendingIntent.getActivity(ctx, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT)"
        good_pi = "val pi = PendingIntent.getActivity(ctx, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)"
        good_pi_var = "fun f() {\nval flags = PendingIntent.FLAG_UPDATE_CURRENT or\n    PendingIntent.FLAG_IMMUTABLE\nval pi = PendingIntent.getActivity(ctx, 0, intent, flags = flags)\n}"
        good_pi_expr = "fun f() {\nval im = PendingIntent.FLAG_IMMUTABLE\nval pi = PendingIntent.getActivity(ctx, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or im)\n}"
        bad_pi_other_fn = "fun safe() { val fl = PendingIntent.FLAG_IMMUTABLE }\nfun unsafe() { val fl = PendingIntent.FLAG_UPDATE_CURRENT\nPendingIntent.getActivity(ctx, 0, intent, fl) }"
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/A.kt", bad_pi)], ["BC-ANDROID-001"])
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/A.kt", good_pi), [])
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/A.kt", good_pi_var), [])
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/A.kt", good_pi_expr), [])
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/A.kt", bad_pi_other_fn)], ["BC-ANDROID-001"])

        # Composable with default argument `=` must still be scanned
        bad_bmp = "@Composable fun Photo(p: String, size: Int = 120) { val b = BitmapFactory.decodeFile(p) }"
        good_bmp = "@Composable fun Photo(p: String, size: Int = 120) { LaunchedEffect(p) { withContext(Dispatchers.IO) { BitmapFactory.decodeFile(p) } } }"
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/A.kt", bad_bmp)], ["BC-ANDROID-001"])
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/A.kt", good_bmp), [])

        # Word "entry" before unguarded startForeground must NOT satisfy try-block check
        bad_fgs = "fun onStart(entry: String) { startForeground(1, notif) }"
        good_fgs = "fun onStart() { try { startForeground(1, notif) } catch (_: Exception) {} }"
        self.assertEqual([v.rule_id for v in cg.check_kotlin_prod_file("app/src/main/java/MyService.kt", bad_fgs)], ["BC-ANDROID-001"])
        self.assertEqual(cg.check_kotlin_prod_file("app/src/main/java/MyService.kt", good_fgs), [])

    def test_raw_material_icons_ui_and_bare_ignore(self) -> None:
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

    def test_r8_gson_rule_catches_default_gson_and_type_token(self) -> None:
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
                fun read(s: String) = defaultGson.fromJson(s, Saved::class.java)
                val tok = object : TypeToken<List<Saved>>() {}.type
            }
            """
            v = cg.check_r8_gson_rules(root, [("app/src/main/java/NoticeMemory.kt", bad_src)])
            self.assertEqual([x.rule_id for x in v], ["BC-R8-001", "BC-R8-001"])

            good_src = bad_src.replace("val seen:", '@SerializedName("seen") val seen:')
            self.assertEqual(cg.check_r8_gson_rules(root, [("app/src/main/java/NoticeMemory.kt", good_src)]), [])

    def test_build_invariants_parse_numbers_and_ignore_comments(self) -> None:
        self.assertEqual(cg.parse_heap_mb('maxHeapSize = "3g"'), 3072)
        self.assertEqual(cg.parse_heap_mb('maxHeapSize = "2048m"'), 2048)
        self.assertEqual(cg.parse_heap_mb('maxHeapSize = "1g"'), 1024)
        # Commented-out abortOnError must not be seen after stripping comments
        stripped = cg.strip_kotlin_comments_only("// abortOnError = true\nabortOnError = false")
        self.assertNotIn("abortOnError = true", stripped)


if __name__ == "__main__":
    unittest.main()
