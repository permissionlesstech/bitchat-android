package com.bitchat.android.testhook

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.system.Os
import android.util.Log
import com.bitchat.android.cashu.CashuNearbyWire
import com.bitchat.android.cashu.CashuPayments
import com.bitchat.android.cashu.CashuPayments.Asking
import com.bitchat.android.cashu.CashuPayments.Offer
import com.bitchat.android.cashu.CashuPayments.Paying
import com.bitchat.android.cashu.CashuPayments.Step
import com.bitchat.android.cashu.CashuWallet
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.service.MeshServiceHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Proxy

/**
 * Debug-only ADB hook for the Cashu wallet, so payments can be driven from host scripts:
 *
 *   adb shell am broadcast -n com.bitchat.droid/com.bitchat.android.testhook.CashuDebugReceiver \
 *     --es script "'mint=https://…;fund=2100;wallet;nearbypay=300,alice'"
 *
 * Steps run in order; progress is logged under the CASHUDBG tag. `--es preview <state>` opens the
 * wallet on a made-up state for screenshots: no radio, no money.
 */
class CashuDebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        intent.getStringExtra("preview")?.let { return preview(it) }
        val script = intent.getStringExtra("script") ?: return
        val app = context.applicationContext
        // Not goAsync: a script outlasts the broadcast deadline, and the app is in the foreground while it is tested.
        CoroutineScope(Dispatchers.IO).launch {
            var check = "match"
            for (step in script.split(";")) {
                val argument = step.substringAfter("=", "")
                log("step ${step.take(80)}")
                try {
                    val payments = CashuPayments.instance
                    when (step.substringBefore("=")) {
                        // Whether a request by Tor's SOCKS port, the one the mint probe and the wallet library use, leaves through Tor.
                        "tor" -> {
                            val socks = ArtiTorManager.getInstance().currentSocksAddress()
                            val client = OkHttpClient.Builder().apply { if (socks != null) proxy(Proxy(Proxy.Type.SOCKS, socks)) }.build()
                            val answer = runCatching {
                                client.newCall(Request.Builder().url("https://check.torproject.org/api/ip").build()).execute().use { JSONObject(it.body.string()).opt("IsTor") }
                            }.getOrElse { it.message }
                            log("tor socks=${socks?.port} library=${Os.getenv("ALL_PROXY")} isTor=$answer")
                        }
                        "probe" -> {
                            val start = android.os.SystemClock.elapsedRealtime()
                            log("probe reachable=${CashuWallet.reachable(CashuWallet.mints(app).firstOrNull().orEmpty())} ${android.os.SystemClock.elapsedRealtime() - start}ms")
                        }
                        "mint" -> CashuWallet.useMint(app, argument)
                        "addmint" -> log("added ${CashuWallet.addMint(app, argument)}")
                        "token" -> log("token ${CashuWallet.createToken(app, argument.toLong())}")
                        "claim" -> log("claimed ${CashuWallet.receiveToken(app, argument)}")
                        // The words themselves stay out of the log; a fingerprint shows whether the phrase is still the same one.
                        "phrase" -> {
                            val words = CashuWallet.recoveryPhrase(app)
                            val print = java.security.MessageDigest.getInstance("SHA-256").digest(words.joinToString(" ").toByteArray()).take(3).joinToString("") { byte -> "%02x".format(byte) }
                            log("phrase words=${words.size} print=$print")
                        }
                        "restore" -> log("restore found ${CashuWallet.restore(app, CashuWallet.recoveryPhrase(app).joinToString(" "))} ${CashuWallet.summary(app)}")
                        "scrub" -> {
                            CashuWallet.scrub(app)
                            log("scrubbed history=${CashuWallet.history(app).size} ${CashuWallet.summary(app)}")
                        }
                        "history" -> CashuWallet.history(app).take(12).forEach { log("history ${it.kind} ${it.amount} ${it.peer ?: ""} ${android.net.Uri.parse(it.mint).host}") }
                        "fund" -> {
                            CashuWallet.fundingInvoice(app, argument.toLong())
                            var minted = 0L
                            repeat(30) { if (minted == 0L) { delay(1000); minted = runCatching { CashuWallet.claimFunding(app) }.getOrDefault(0) } }
                            log("minted $minted")
                        }
                        "wallet" -> {
                            payments?.sync()
                            log("summary ${CashuWallet.summary(app)}")
                        }
                        "pay" -> {
                            val mesh = MeshServiceHolder.getUnifiedOrCreate(app)
                            var target: String? = null
                            repeat(90) {
                                if (target == null) {
                                    target = mesh.getPeerNicknames().keys.firstOrNull {
                                        mesh.getPeerInfo(it)?.capabilities?.contains(PeerCapabilities.CASHU_NEARBY) == true
                                    }
                                    target?.let { if (!mesh.hasEstablishedSession(it)) { mesh.initiateNoiseHandshake(it); target = null } }
                                    if (target == null) delay(1000)
                                }
                            }
                            val peer = target
                            if (peer == null || payments == null) log(if (peer == null) "no capable peer" else "app not running") else {
                                log("paying $argument to $peer")
                                payments.pay(argument.toLong(), peer) { log("peer takes a token only") }
                                // The engine prints the result line.
                                withTimeoutOrNull(60_000) { payments.paying.first { it?.peer == peer && it.outcome != null } }
                            }
                        }
                        "nearby" -> if (argument == "off") payments?.stopAsking() else payments?.ask(argument.toLong().takeIf { it > 0 })
                        "nearbylist" -> repeat(argument.toIntOrNull() ?: 1) {
                            log("nearby list " + payments?.offers?.value.orEmpty().map { "${it.name}|${it.id}|${it.amount ?: "any"}|${it.mints}" })
                            delay(2000)
                        }
                        "nearbycheck" -> check = argument.ifEmpty { "match" }
                        "nearbypay" -> if (payments == null) log("app not running") else {
                            val part = argument.substringAfter(",", "")
                            val offer = withTimeoutOrNull(40_000) {
                                payments.offers.first { list -> list.any { part in it.name } }.first { part in it.name }
                            }
                            if (offer == null) log("nearby pay result=failed:no request amount=0 takenBack=false") else {
                                payments.select(offer.id)
                                // The engine prints the result line; the script only answers as the user would.
                                withTimeoutOrNull(90_000) {
                                    // An earlier payment of the same request still shows its outcome.
                                    payments.paying.first { it?.id == offer.id && it.outcome == null }
                                    payments.paying.first { it?.id == offer.id && (it.step == Step.CHECK || it.outcome != null) }
                                    if (payments.paying.value?.step == Step.CHECK) {
                                        delay(4000)
                                        // The emojis of a new handshake come with its offer: "they match" waits for them.
                                        if (check != "stop") payments.paying.first { it?.step != Step.CHECK || it.emojis.isNotEmpty() }
                                        if (check == "stop") payments.stop() else payments.confirm()
                                    }
                                    payments.paying.first { it?.id == offer.id && (it.step == Step.AMOUNT || it.outcome != null) }
                                    if (payments.paying.value?.step == Step.AMOUNT) payments.send(argument.substringBefore(",").toLong())
                                    payments.paying.first { it?.id == offer.id && it.outcome != null }
                                }
                            }
                        }
                        "peers" -> {
                            val mesh = MeshServiceHolder.getUnifiedOrCreate(app)
                            repeat(argument.toIntOrNull() ?: 1) {
                                log("peers " + mesh.getPeerNicknames().map { (id, nick) ->
                                    "$id $nick caps=${mesh.getPeerInfo(id)?.capabilities?.rawValue} session=${mesh.hasEstablishedSession(id)}"
                                })
                                delay(3000)
                            }
                        }
                        "sleep" -> delay(argument.toLong() * 1000)
                        else -> log("unknown step")
                    }
                } catch (e: Exception) {
                    log("step ${step.take(40)} failed: $e")
                }
            }
            log("script done")
        }
    }

    /** Puts a made-up state into the engine and opens the wallet on the sheet that shows it. */
    private fun preview(state: String) {
        val payments = CashuPayments.instance ?: run { log("app not running"); return }
        val emojis = CashuNearbyWire.emojis(ByteArray(32) { it.toByte() }, "req-1", "11".repeat(32), "22".repeat(32))
        val alice = Paying("0f1e2d3c4b5a6978", "", "alice", 2100, direct = false)
        payments.asking.value = when (state) {
            "receive-visible" -> Asking("0f1e2d3c4b5a6978", null, visible = true)
            "receive-unreachable" -> Asking("0f1e2d3c4b5a6978", null, hidden = "mint")
            "receive-check" -> Asking("0f1e2d3c4b5a6978", 2100, visible = true, payer = "alice", emojis = emojis)
            "receive-connected" -> Asking("0f1e2d3c4b5a6978", null, visible = true, payer = "alice")
            "receive-matched" -> Asking("0f1e2d3c4b5a6978", null, visible = true, payer = "alice", matched = true)
            "receive-settling" -> Asking("0f1e2d3c4b5a6978", null, visible = true, payer = "alice", settling = true)
            else -> null
        }
        payments.offers.value = if (state == "send-list") listOf(
            Offer("0f1e2d3c4b5a6978", "", "alice", 2100, 1), Offer("1a2b3c4d5e6f7081", "", "bob", null, 1), Offer("2b3c4d5e6f708192", "", "carol", null, 0)
        ) else emptyList()
        payments.paying.value = when (state) {
            "send-check" -> alice.copy(step = Step.CHECK, emojis = emojis)
            "send-amount" -> alice.copy(name = "bob", amount = null, step = Step.AMOUNT)
            "send-connecting" -> alice.copy(name = "bob", amount = null)
            "send-sending" -> alice.copy(name = "bob", amount = null, step = Step.SENDING)
            else -> null
        }
        CashuPayments.preview.value = if (state.startsWith("receive")) "receive" else "send"
        log("preview $state")
    }

    private fun log(message: String) = Log.i("CASHUDBG", message)
}
