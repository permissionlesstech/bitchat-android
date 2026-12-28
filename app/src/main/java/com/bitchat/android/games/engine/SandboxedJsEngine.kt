package com.bitchat.android.games.engine

import com.bitchat.android.games.GameHashUtil
import com.bitchat.android.games.GameUiBlock
import com.bitchat.android.games.GameUiScreen
import com.bitchat.android.games.GridCell
import com.bitchat.android.games.CardItem
import com.bitchat.android.games.DieFace
import com.bitchat.android.games.ProximityBand
import com.bitchat.android.games.RadarTarget
import com.bitchat.android.games.StatItem
import com.bitchat.android.games.SvgPathSanitizer
import com.bitchat.android.games.UiAction
import com.bitchat.android.games.UiActionStyle
import com.bitchat.android.games.UiBanner
import com.bitchat.android.games.UiTone
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * Runtime contract for `bitchat-js-v1` deterministic game scripts.
 *
 * Implementations must isolate untrusted script code from networking, storage,
 * wall clocks, non-deterministic RNG, and platform APIs, while enforcing strict
 * CPU step, call-stack depth, and allocation ceilings.
 */
interface GameScriptRuntime {
    fun validateSyntax(scriptSource: String): Result<Unit>
    fun init(scriptSource: String, ctxJson: String, seedHex: String): Result<String>
    fun reduce(scriptSource: String, stateJson: String, eventJson: String, ctxJson: String, seedHex: String): Result<ReduceOutcome>
    fun render(scriptSource: String, stateJson: String, ctxJson: String, seedHex: String): Result<GameUiScreen>
}

data class ReduceOutcome(
    val stateJson: String,
    val effects: List<Map<String, Any?>> = emptyList()
)

class SandboxBudgetException(message: String) : RuntimeException(message)
class JsSyntaxException(message: String) : RuntimeException(message)
class JsRuntimeException(message: String) : RuntimeException(message)

/**
 * Deterministic SHA-256 counter-mode PRNG exposed as `ctx.rng`.
 * Identical seed + call sequence yields identical outputs across Android and iOS.
 */
class DeterministicRng(seedHex: String) {
    private val seedBytes = GameHashUtil.sha256(seedHex.toByteArray(Charsets.UTF_8))
    private var counter: Long = 0L

    fun nextUInt32(): Long {
        val input = ByteArray(seedBytes.size + 8)
        seedBytes.copyInto(input, 0)
        ByteBuffer.wrap(input, seedBytes.size, 8).order(ByteOrder.BIG_ENDIAN).putLong(counter++)
        val digest = GameHashUtil.sha256(input)
        val raw = ByteBuffer.wrap(digest, 0, 4).order(ByteOrder.BIG_ENDIAN).int
        return raw.toLong() and 0xFFFF_FFFFL
    }

    fun nextInt(bound: Int): Int {
        if (bound <= 0) return 0
        return (nextUInt32() % bound.toLong()).toInt()
    }

    fun nextFloat(): Double = nextUInt32().toDouble() / 4294967296.0
}

/**
 * Zero-dependency, memory-safe pure-Kotlin deterministic ES2020-subset JS sandbox.
 *
 * Designed for BitChat's reproducible-build and fail-closed security invariants:
 * - Zero native C/JNI memory-safety surface
 * - Exact instruction step metering (`maxSteps`)
 * - Bounded call stack (`maxCallDepth`) and heap allocations (`maxAllocations`, `maxStringBytes`)
 * - Zero access to JVM classes, reflection, I/O, network, timers, `eval`, `Function`, `Date.now`, or `Math.random`
 */
class SandboxedJsEngine(
    private val maxSteps: Int = 250_000,
    private val maxCallDepth: Int = 64,
    private val maxAllocations: Int = 16_384,
    private val maxStringBytes: Int = 512 * 1024
) : GameScriptRuntime {

    private val gson = GsonBuilder().serializeNulls().create()

    override fun validateSyntax(scriptSource: String): Result<Unit> = runCatching {
        if (scriptSource.toByteArray(Charsets.UTF_8).size > 65_536) {
            throw JsSyntaxException("Script exceeds 64 KiB limit")
        }
        val program = JsParser(JsLexer(scriptSource).tokenize()).parseProgram()
        val decls = program.statements.filterIsInstance<Stmt.FuncDecl>().map { it.name }.toSet()
        if ("init" !in decls || "reduce" !in decls || "render" !in decls) {
            throw JsSyntaxException("Script must define top-level functions init(ctx), reduce(state, event, ctx), and render(state, ctx)")
        }
    }

    override fun init(scriptSource: String, ctxJson: String, seedHex: String): Result<String> = runCatching {
        val vm = createVm(scriptSource, seedHex)
        val ctxVal = buildCtxValue(vm, ctxJson, seedHex)
        val res = vm.invokeGlobal("init", listOf(ctxVal))
        jsToJsonString(res)
    }

    override fun reduce(
        scriptSource: String,
        stateJson: String,
        eventJson: String,
        ctxJson: String,
        seedHex: String
    ): Result<ReduceOutcome> = runCatching {
        val vm = createVm(scriptSource, seedHex)
        val stateVal = jsonStringToJs(vm, stateJson)
        val eventVal = jsonStringToJs(vm, eventJson)
        val ctxVal = buildCtxValue(vm, ctxJson, seedHex)
        val res = vm.invokeGlobal("reduce", listOf(stateVal, eventVal, ctxVal))
        if (res is JsVal.Obj && res.props.containsKey("state")) {
            val nextState = jsToJsonString(res.props["state"] ?: JsVal.Null)
            val effectsVal = res.props["effects"]
            val effects = if (effectsVal is JsVal.Arr) {
                effectsVal.items.mapNotNull { item ->
                    (jsToPlain(item) as? Map<*, *>)?.entries
                        ?.associate { (k, v) -> k.toString() to v }
                }
            } else {
                emptyList()
            }
            ReduceOutcome(nextState, effects)
        } else {
            ReduceOutcome(jsToJsonString(res), emptyList())
        }
    }

    override fun render(
        scriptSource: String,
        stateJson: String,
        ctxJson: String,
        seedHex: String
    ): Result<GameUiScreen> = runCatching {
        val vm = createVm(scriptSource, seedHex)
        val stateVal = jsonStringToJs(vm, stateJson)
        val ctxVal = buildCtxValue(vm, ctxJson, seedHex)
        val res = vm.invokeGlobal("render", listOf(stateVal, ctxVal))
        parseUiScreen(res)
    }

    private fun createVm(scriptSource: String, seedHex: String): JsVm {
        val program = JsParser(JsLexer(scriptSource).tokenize()).parseProgram()
        val vm = JsVm(maxSteps, maxCallDepth, maxAllocations, maxStringBytes, DeterministicRng(seedHex))
        vm.execProgram(program)
        return vm
    }

    private fun buildCtxValue(vm: JsVm, ctxJson: String, seedHex: String): JsVal.Obj {
        val base = (jsonStringToJs(vm, ctxJson) as? JsVal.Obj) ?: vm.allocObj()
        val rng = DeterministicRng(seedHex)
        val rngObj = vm.allocObj()
        rngObj.props["nextInt"] = JsVal.NativeFn("nextInt") { args ->
            val bound = args.firstOrNull()?.toInt32() ?: 1
            JsVal.Num(rng.nextInt(bound).toDouble())
        }
        rngObj.props["nextFloat"] = JsVal.NativeFn("nextFloat") { _ ->
            JsVal.Num(rng.nextFloat())
        }
        base.props["rng"] = rngObj
        return base
    }

    private fun jsonStringToJs(vm: JsVm, json: String): JsVal {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) return vm.allocObj()
        val el = JsonParser.parseString(trimmed)
        return jsonElementToJs(vm, el)
    }

    private fun jsonElementToJs(vm: JsVm, el: JsonElement): JsVal = when {
        el.isJsonNull -> JsVal.Null
        el.isJsonPrimitive -> {
            val p = el.asJsonPrimitive
            when {
                p.isBoolean -> JsVal.Bool(p.asBoolean)
                p.isNumber -> JsVal.Num(p.asDouble)
                else -> vm.allocStr(p.asString)
            }
        }
        el.isJsonArray -> {
            val arr = vm.allocArr()
            el.asJsonArray.forEach { arr.items.add(jsonElementToJs(vm, it)) }
            arr
        }
        el.isJsonObject -> {
            val obj = vm.allocObj()
            el.asJsonObject.entrySet().forEach { (k, v) -> obj.props[k] = jsonElementToJs(vm, v) }
            obj
        }
        else -> JsVal.Null
    }

    private fun jsToJsonElement(v: JsVal, depth: Int = 0): JsonElement {
        if (depth > 32) throw SandboxBudgetException("JSON serialization depth exceeded")
        return when (v) {
            JsVal.Undefined, JsVal.Null -> JsonNull.INSTANCE
            is JsVal.Bool -> JsonPrimitive(v.value)
            is JsVal.Num -> {
                if (!v.value.isFinite()) JsonNull.INSTANCE
                else if (v.value == floor(v.value) && abs(v.value) < 9e15) JsonPrimitive(v.value.toLong())
                else JsonPrimitive(v.value)
            }
            is JsVal.Str -> JsonPrimitive(v.value)
            is JsVal.Arr -> JsonArray().apply {
                v.items.forEach { add(jsToJsonElement(it, depth + 1)) }
            }
            is JsVal.Obj -> JsonObject().apply {
                v.props.forEach { (k, prop) ->
                    if (prop !is JsVal.Undefined && prop !is JsVal.Fn && prop !is JsVal.NativeFn) {
                        add(k, jsToJsonElement(prop, depth + 1))
                    }
                }
            }
            is JsVal.Fn, is JsVal.NativeFn -> JsonNull.INSTANCE
        }
    }

    private fun jsToJsonString(v: JsVal): String = gson.toJson(jsToJsonElement(v))

    private fun jsToPlain(v: JsVal, depth: Int = 0): Any? {
        if (depth > 32) return null
        return when (v) {
            JsVal.Undefined, JsVal.Null -> null
            is JsVal.Bool -> v.value
            is JsVal.Num -> v.value
            is JsVal.Str -> v.value
            is JsVal.Arr -> v.items.map { jsToPlain(it, depth + 1) }
            is JsVal.Obj -> v.props.mapValues { (_, prop) -> jsToPlain(prop, depth + 1) }
            is JsVal.Fn, is JsVal.NativeFn -> null
        }
    }

    private fun parseUiScreen(root: JsVal): GameUiScreen {
        val obj = root as? JsVal.Obj ?: throw JsRuntimeException("render() must return an object")
        val header = obj.props["header"] as? JsVal.Obj
        val title = sanitizeText(header?.str("title") ?: obj.str("title") ?: "Game", 64)
        val subtitle = sanitizeText(header?.str("subtitle").orEmpty(), 120)
        val status = sanitizeText(header?.str("status").orEmpty(), 64)
        val turnBadge = sanitizeText(header?.str("turnBadge").orEmpty(), 48)

        val banners = (obj.props["banners"] as? JsVal.Arr)?.items.orEmpty().take(4).mapNotNull { item ->
            val b = item as? JsVal.Obj ?: return@mapNotNull null
            val text = sanitizeText(b.str("text").orEmpty(), 160)
            if (text.isEmpty()) null else UiBanner(text, parseTone(b.str("tone")))
        }

        val blocks = (obj.props["blocks"] as? JsVal.Arr)?.items.orEmpty().take(24).mapNotNull { item ->
            parseBlock(item as? JsVal.Obj ?: return@mapNotNull null)
        }

        val actions = (obj.props["actions"] as? JsVal.Arr)?.items.orEmpty().take(12).mapNotNull { item ->
            parseAction(item as? JsVal.Obj ?: return@mapNotNull null)
        }

        val log = (obj.props["log"] as? JsVal.Arr)?.items.orEmpty().take(40).mapNotNull { item ->
            sanitizeText(item.toJsString(), 120).takeIf { it.isNotEmpty() }
        }

        return GameUiScreen(
            headerTitle = title,
            headerSubtitle = subtitle,
            statusText = status,
            turnBadge = turnBadge,
            banners = banners,
            blocks = blocks,
            actions = actions,
            log = log
        )
    }

    private fun parseBlock(obj: JsVal.Obj): GameUiBlock? {
        return when (obj.str("type")?.lowercase()) {
            "grid_board" -> {
                val rows = (obj.num("rows") ?: 0).coerceIn(1, 12)
                val cols = (obj.num("cols") ?: 0).coerceIn(1, 12)
                val checkered = obj.bool("checkered")
                val cells = (obj.props["cells"] as? JsVal.Arr)?.items.orEmpty().take(rows * cols).mapNotNull { c ->
                    val co = c as? JsVal.Obj ?: return@mapNotNull null
                    val r = (co.num("row") ?: return@mapNotNull null).coerceIn(0, rows - 1)
                    val col = (co.num("col") ?: return@mapNotNull null).coerceIn(0, cols - 1)
                    val actionVal = co.props["action"]
                    GridCell(
                        row = r,
                        col = col,
                        text = sanitizeText(co.str("text").orEmpty(), 12),
                        piece = co.str("piece")?.let { sanitizeText(it, 16) },
                        sublabel = co.str("sublabel")?.let { sanitizeText(it, 8) },
                        tone = parseTone(co.str("tone")),
                        selected = co.bool("selected"),
                        highlighted = co.bool("highlighted"),
                        actionPayloadJson = if (actionVal != null && actionVal !is JsVal.Null && actionVal !is JsVal.Undefined) {
                            jsToJsonString(actionVal)
                        } else null
                    )
                }
                GameUiBlock.GridBoard(rows, cols, checkered, cells)
            }
            "dice_tray" -> {
                val label = sanitizeText(obj.str("label").orEmpty(), 64)
                val verified = obj.bool("verifiedCommitReveal")
                val dice = (obj.props["dice"] as? JsVal.Arr)?.items.orEmpty().take(12).mapNotNull { d ->
                    when (d) {
                        is JsVal.Num -> DieFace(d.toInt32().coerceIn(0, 6))
                        is JsVal.Obj -> DieFace(
                            value = (d.num("value") ?: 0).coerceIn(0, 6),
                            hidden = d.bool("hidden"),
                            highlighted = d.bool("highlighted")
                        )
                        else -> null
                    }
                }
                GameUiBlock.DiceTray(label, dice, verified)
            }
            "card_hand" -> {
                val label = sanitizeText(obj.str("label").orEmpty(), 64)
                val cards = (obj.props["cards"] as? JsVal.Arr)?.items.orEmpty().take(16).mapNotNull { c ->
                    val co = c as? JsVal.Obj ?: return@mapNotNull null
                    val actionVal = co.props["action"]
                    CardItem(
                        id = sanitizeText(co.str("id").orEmpty(), 32),
                        rank = sanitizeText(co.str("rank").orEmpty(), 6),
                        suit = sanitizeText(co.str("suit").orEmpty(), 6),
                        faceDown = co.bool("faceDown"),
                        selected = co.bool("selected"),
                        actionPayloadJson = if (actionVal != null && actionVal !is JsVal.Null && actionVal !is JsVal.Undefined) {
                            jsToJsonString(actionVal)
                        } else null
                    )
                }
                GameUiBlock.CardHand(label, cards)
            }
            "proximity_radar" -> {
                val title = sanitizeText(obj.str("title") ?: "Proximity", 64)
                val subtitle = sanitizeText(obj.str("subtitle").orEmpty(), 120)
                val targets = (obj.props["targets"] as? JsVal.Arr)?.items.orEmpty().take(8).mapNotNull { t ->
                    val to = t as? JsVal.Obj ?: return@mapNotNull null
                    val band = ProximityBand.entries.find { it.wireId == to.str("band")?.lowercase() }
                        ?: ProximityBand.UNKNOWN
                    RadarTarget(
                        label = sanitizeText(to.str("label") ?: "Player", 24),
                        band = band,
                        hops = to.num("hops"),
                        angleDeg = ((to.props["angleDeg"] as? JsVal.Num)?.value ?: 0.0).toFloat(),
                        isPrimary = to.bool("isPrimary")
                    )
                }
                GameUiBlock.ProximityRadar(title, subtitle, targets)
            }
            "stat_row" -> {
                val items = (obj.props["items"] as? JsVal.Arr)?.items.orEmpty().take(6).mapNotNull { s ->
                    val so = s as? JsVal.Obj ?: return@mapNotNull null
                    StatItem(
                        label = sanitizeText(so.str("label").orEmpty(), 32),
                        value = sanitizeText(so.str("value").orEmpty(), 32),
                        tone = parseTone(so.str("tone"))
                    )
                }
                GameUiBlock.StatRow(items)
            }
            "text" -> {
                val body = sanitizeText(obj.str("body").orEmpty(), 400)
                if (body.isEmpty()) null else GameUiBlock.TextCard(
                    title = obj.str("title")?.let { sanitizeText(it, 64) },
                    body = body,
                    monospace = obj.bool("monospace")
                )
            }
            "button_row" -> {
                val buttons = (obj.props["buttons"] as? JsVal.Arr)?.items.orEmpty().take(6)
                    .mapNotNull { parseAction(it as? JsVal.Obj ?: return@mapNotNull null) }
                if (buttons.isEmpty()) null else GameUiBlock.ButtonRow(buttons)
            }
            "svg_sprite" -> {
                val vb = ((obj.props["viewBox"] as? JsVal.Num)?.value ?: 64.0).toFloat()
                val rawPaths = (obj.props["paths"] as? JsVal.Arr)?.items.orEmpty().map { it.toJsString() }
                val sanitized = SvgPathSanitizer.sanitize(vb, rawPaths) ?: return null
                GameUiBlock.SvgSprite(
                    viewBoxSize = sanitized.first,
                    paths = sanitized.second,
                    label = sanitizeText(obj.str("label").orEmpty(), 48)
                )
            }
            else -> null
        }
    }

    private fun parseAction(obj: JsVal.Obj): UiAction? {
        val label = sanitizeText(obj.str("label").orEmpty(), 40)
        if (label.isEmpty()) return null
        val id = sanitizeText(obj.str("id") ?: label, 48)
        val payloadVal = obj.props["action"] ?: obj.props["payload"]
        val payloadJson = if (payloadVal != null && payloadVal !is JsVal.Null && payloadVal !is JsVal.Undefined) {
            jsToJsonString(payloadVal)
        } else "{}"
        val style = when (obj.str("style")?.lowercase()) {
            "primary" -> UiActionStyle.PRIMARY
            "tonal" -> UiActionStyle.TONAL
            "destructive" -> UiActionStyle.DESTRUCTIVE
            else -> UiActionStyle.SECONDARY
        }
        val enabled = if (obj.props.containsKey("enabled")) obj.bool("enabled") else true
        return UiAction(id, label, payloadJson, style, enabled)
    }

    private fun parseTone(raw: String?): UiTone = when (raw?.lowercase()) {
        "accent" -> UiTone.ACCENT
        "success" -> UiTone.SUCCESS
        "warning" -> UiTone.WARNING
        "danger" -> UiTone.DANGER
        "muted" -> UiTone.MUTED
        else -> UiTone.DEFAULT
    }

    private fun sanitizeText(raw: String, maxLen: Int): String =
        raw.filter { it >= ' ' || it == '\n' }.take(maxLen).trim()
}

private fun JsVal.Obj.str(key: String): String? = when (val v = props[key]) {
    is JsVal.Str -> v.value
    is JsVal.Num -> v.toJsString()
    else -> null
}

private fun JsVal.Obj.num(key: String): Int? = (props[key] as? JsVal.Num)?.toInt32()
private fun JsVal.Obj.bool(key: String): Boolean = props[key]?.isTruthy() == true

// =================================================================================================
// Pure-Kotlin Metered ES2020-Subset Lexer, Parser & Evaluator
// =================================================================================================

internal sealed class JsVal {
    data object Undefined : JsVal()
    data object Null : JsVal()
    data class Bool(val value: Boolean) : JsVal()
    data class Num(val value: Double) : JsVal()
    data class Str(val value: String) : JsVal()
    class Obj(val props: LinkedHashMap<String, JsVal> = LinkedHashMap()) : JsVal()
    class Arr(val items: ArrayList<JsVal> = ArrayList()) : JsVal()
    class Fn(
        val name: String?,
        val params: List<ParamDef>,
        val body: List<Stmt>,
        val closure: JsEnv
    ) : JsVal()
    class NativeFn(val name: String, val impl: (List<JsVal>) -> JsVal) : JsVal()

    fun isTruthy(): Boolean = when (this) {
        Undefined, Null -> false
        is Bool -> value
        is Num -> value != 0.0 && !value.isNaN()
        is Str -> value.isNotEmpty()
        is Obj, is Arr, is Fn, is NativeFn -> true
    }

    fun toNumber(): Double = when (this) {
        Undefined -> Double.NaN
        Null -> 0.0
        is Bool -> if (value) 1.0 else 0.0
        is Num -> value
        is Str -> value.trim().let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() ?: Double.NaN }
        else -> Double.NaN
    }

    fun toInt32(): Int {
        val d = toNumber()
        return if (!d.isFinite()) 0 else d.toLong().toInt()
    }

    fun toJsString(): String = when (this) {
        Undefined -> "undefined"
        Null -> "null"
        is Bool -> if (value) "true" else "false"
        is Num -> when {
            value.isNaN() -> "NaN"
            value == Double.POSITIVE_INFINITY -> "Infinity"
            value == Double.NEGATIVE_INFINITY -> "-Infinity"
            value == 0.0 -> "0"
            value == floor(value) && abs(value) < 1e15 -> value.toLong().toString()
            else -> value.toString()
        }
        is Str -> value
        is Arr -> items.joinToString(",") { if (it is Null || it is Undefined) "" else it.toJsString() }
        is Obj -> "[object Object]"
        is Fn -> "[Function ${name ?: "anonymous"}]"
        is NativeFn -> "[Function $name]"
    }
}

internal data class ParamDef(val pattern: Pattern, val defaultExpr: Expr? = null, val isRest: Boolean = false)

internal enum class TokType {
    NUMBER, STRING, TEMPLATE_RAW, IDENT,
    LPAREN, RPAREN, LBRACE, RBRACE, LBRACKET, RBRACKET,
    COMMA, DOT, SEMI, COLON, QUESTION, QUESTION_DOT, QUESTION_QUESTION,
    ARROW, SPREAD,
    PLUS, MINUS, STAR, STAR_STAR, SLASH, PERCENT,
    PLUS_PLUS, MINUS_MINUS,
    BANG, TILDE,
    LT, LTE, GT, GTE, EQ_EQ, BANG_EQ, EQ_EQ_EQ, BANG_EQ_EQ,
    AMP, PIPE, CARET, AMP_AMP, PIPE_PIPE,
    SHL, SHR, USHR,
    EQ, PLUS_EQ, MINUS_EQ, STAR_EQ, SLASH_EQ, PERCENT_EQ,
    EOF
}

internal data class Token(val type: TokType, val text: String, val pos: Int)

internal class JsLexer(private val src: String) {
    private var i = 0
    private val n = src.length

    fun tokenize(): List<Token> {
        val out = ArrayList<Token>()
        while (i < n) {
            val c = src[i]
            when {
                c.isWhitespace() -> i++
                c == '/' && i + 1 < n && src[i + 1] == '/' -> {
                    i += 2
                    while (i < n && src[i] != '\n') i++
                }
                c == '/' && i + 1 < n && src[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < n && !(src[i] == '*' && src[i + 1] == '/')) i++
                    i = (i + 2).coerceAtMost(n)
                }
                c == '\'' || c == '"' -> out.add(readString(c))
                c == '`' -> out.add(readTemplate())
                c.isDigit() || (c == '.' && i + 1 < n && src[i + 1].isDigit()) -> out.add(readNumber())
                isIdentStart(c) -> out.add(readIdent())
                else -> out.add(readOp())
            }
        }
        out.add(Token(TokType.EOF, "", i))
        return out
    }

    private fun isIdentStart(c: Char) = c.isLetter() || c == '_' || c == '$'
    private fun isIdentPart(c: Char) = c.isLetterOrDigit() || c == '_' || c == '$'

    private fun readString(quote: Char): Token {
        val start = i++
        val sb = StringBuilder()
        while (i < n && src[i] != quote) {
            val ch = src[i++]
            if (ch == '\\' && i < n) {
                val esc = src[i++]
                when (esc) {
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    '\\' -> sb.append('\\')
                    '\'' -> sb.append('\'')
                    '"' -> sb.append('"')
                    '`' -> sb.append('`')
                    'u' -> {
                        if (i + 4 <= n) {
                            val hex = src.substring(i, i + 4)
                            hex.toIntOrNull(16)?.let { sb.append(it.toChar()); i += 4 } ?: sb.append('u')
                        }
                    }
                    else -> sb.append(esc)
                }
            } else {
                sb.append(ch)
            }
        }
        if (i >= n) throw JsSyntaxException("Unterminated string at $start")
        i++
        return Token(TokType.STRING, sb.toString(), start)
    }

    private fun readTemplate(): Token {
        val start = i++
        val sb = StringBuilder()
        var depth = 0
        while (i < n) {
            val ch = src[i]
            if (ch == '`' && depth == 0) {
                i++
                return Token(TokType.TEMPLATE_RAW, sb.toString(), start)
            }
            if (ch == '\\' && i + 1 < n) {
                sb.append(ch)
                sb.append(src[i + 1])
                i += 2
                continue
            }
            if (ch == '$' && i + 1 < n && src[i + 1] == '{') {
                depth++
                sb.append("\${")
                i += 2
                continue
            }
            if (ch == '}' && depth > 0) {
                depth--
            }
            sb.append(ch)
            i++
        }
        throw JsSyntaxException("Unterminated template literal at $start")
    }

    private fun readNumber(): Token {
        val start = i
        if (src[i] == '0' && i + 1 < n && (src[i + 1] == 'x' || src[i + 1] == 'X')) {
            i += 2
            while (i < n && src[i].isHexDigit()) i++
            return Token(TokType.NUMBER, src.substring(start, i), start)
        }
        while (i < n && src[i].isDigit()) i++
        if (i < n && src[i] == '.') {
            i++
            while (i < n && src[i].isDigit()) i++
        }
        if (i < n && (src[i] == 'e' || src[i] == 'E')) {
            i++
            if (i < n && (src[i] == '+' || src[i] == '-')) i++
            while (i < n && src[i].isDigit()) i++
        }
        return Token(TokType.NUMBER, src.substring(start, i), start)
    }

    private fun Char.isHexDigit() = isDigit() || this in 'a'..'f' || this in 'A'..'F'

    private fun readIdent(): Token {
        val start = i++
        while (i < n && isIdentPart(src[i])) i++
        return Token(TokType.IDENT, src.substring(start, i), start)
    }

    private fun readOp(): Token {
        val start = i
        fun match(s: String): Boolean {
            if (src.startsWith(s, i)) {
                i += s.length
                return true
            }
            return false
        }
        val type = when {
            match("===") -> TokType.EQ_EQ_EQ
            match("!==") -> TokType.BANG_EQ_EQ
            match(">>>") -> TokType.USHR
            match("...") -> TokType.SPREAD
            match("=>") -> TokType.ARROW
            match("==") -> TokType.EQ_EQ
            match("!=") -> TokType.BANG_EQ
            match("<=") -> TokType.LTE
            match(">=") -> TokType.GTE
            match("&&") -> TokType.AMP_AMP
            match("||") -> TokType.PIPE_PIPE
            match("??") -> TokType.QUESTION_QUESTION
            match("?.") -> TokType.QUESTION_DOT
            match("++") -> TokType.PLUS_PLUS
            match("--") -> TokType.MINUS_MINUS
            match("**") -> TokType.STAR_STAR
            match("<<") -> TokType.SHL
            match(">>") -> TokType.SHR
            match("+=") -> TokType.PLUS_EQ
            match("-=") -> TokType.MINUS_EQ
            match("*=") -> TokType.STAR_EQ
            match("/=") -> TokType.SLASH_EQ
            match("%=") -> TokType.PERCENT_EQ
            match("(") -> TokType.LPAREN
            match(")") -> TokType.RPAREN
            match("{") -> TokType.LBRACE
            match("}") -> TokType.RBRACE
            match("[") -> TokType.LBRACKET
            match("]") -> TokType.RBRACKET
            match(",") -> TokType.COMMA
            match(".") -> TokType.DOT
            match(";") -> TokType.SEMI
            match(":") -> TokType.COLON
            match("?") -> TokType.QUESTION
            match("+") -> TokType.PLUS
            match("-") -> TokType.MINUS
            match("*") -> TokType.STAR
            match("/") -> TokType.SLASH
            match("%") -> TokType.PERCENT
            match("!") -> TokType.BANG
            match("~") -> TokType.TILDE
            match("<") -> TokType.LT
            match(">") -> TokType.GT
            match("&") -> TokType.AMP
            match("|") -> TokType.PIPE
            match("^") -> TokType.CARET
            match("=") -> TokType.EQ
            else -> throw JsSyntaxException("Unexpected character '${src[i]}' at $i")
        }
        return Token(type, src.substring(start, i), start)
    }
}

internal data class Program(val statements: List<Stmt>)

internal sealed class Stmt {
    data class Block(val body: List<Stmt>) : Stmt()
    data class VarDecl(val kind: String, val pattern: Pattern, val init: Expr?) : Stmt()
    data class VarDeclList(val decls: List<VarDecl>) : Stmt()
    data class FuncDecl(val name: String, val params: List<ParamDef>, val body: List<Stmt>) : Stmt()
    data class ExprStmt(val expr: Expr) : Stmt()
    data class Return(val expr: Expr?) : Stmt()
    data class If(val cond: Expr, val thenBranch: Stmt, val elseBranch: Stmt?) : Stmt()
    data class While(val cond: Expr, val body: Stmt) : Stmt()
    data class DoWhile(val body: Stmt, val cond: Expr) : Stmt()
    data class For(val init: Stmt?, val cond: Expr?, val update: Expr?, val body: Stmt) : Stmt()
    data class ForEach(val isOf: Boolean, val pattern: Pattern, val iterable: Expr, val body: Stmt) : Stmt()
    data class Switch(val disc: Expr, val cases: List<SwitchCase>) : Stmt()
    data class Try(val tryBlock: List<Stmt>, val catchParam: String?, val catchBlock: List<Stmt>?, val finallyBlock: List<Stmt>?) : Stmt()
    data class Throw(val expr: Expr) : Stmt()
    data object Break : Stmt()
    data object Continue : Stmt()
}

internal data class SwitchCase(val test: Expr?, val body: List<Stmt>)

internal sealed class Pattern {
    data class Ident(val name: String) : Pattern()
    data class Arr(val items: List<Pattern?>) : Pattern()
    data class Obj(val entries: List<Pair<String, Pattern>>) : Pattern()
}

internal sealed class Expr {
    data class Lit(val value: JsVal) : Expr()
    data class Ident(val name: String) : Expr()
    data class Template(val parts: List<Expr>) : Expr()
    data class ArrayLit(val items: List<Pair<Boolean, Expr>>) : Expr() // isSpread to expr
    data class ObjectLit(val entries: List<ObjEntry>) : Expr()
    data class FuncExpr(val name: String?, val params: List<ParamDef>, val body: List<Stmt>) : Expr()
    data class Unary(val op: String, val arg: Expr) : Expr()
    data class Update(val op: String, val target: Expr, val prefix: Boolean) : Expr()
    data class Binary(val op: String, val left: Expr, val right: Expr) : Expr()
    data class Logical(val op: String, val left: Expr, val right: Expr) : Expr()
    data class Conditional(val test: Expr, val consequent: Expr, val alternate: Expr) : Expr()
    data class Assign(val op: String, val target: Expr, val value: Expr) : Expr()
    data class Member(val obj: Expr, val prop: Expr, val computed: Boolean, val optional: Boolean) : Expr()
    data class Call(val callee: Expr, val args: List<Pair<Boolean, Expr>>, val optional: Boolean) : Expr()
}

internal sealed class ObjEntry {
    data class Prop(val key: Expr, val value: Expr, val computed: Boolean) : ObjEntry()
    data class Spread(val expr: Expr) : ObjEntry()
}

internal class JsParser(private val tokens: List<Token>) {
    private var idx = 0

    private fun peek(offset: Int = 0): Token = tokens.getOrElse(idx + offset) { tokens.last() }
    private fun next(): Token = tokens[idx++]
    private fun match(type: TokType): Boolean = if (peek().type == type) { idx++; true } else false
    private fun matchKeyword(kw: String): Boolean =
        if (peek().type == TokType.IDENT && peek().text == kw) { idx++; true } else false
    private fun isKeyword(kw: String, offset: Int = 0): Boolean =
        peek(offset).type == TokType.IDENT && peek(offset).text == kw
    private fun expect(type: TokType): Token {
        val t = peek()
        if (t.type != type) throw JsSyntaxException("Expected $type but got ${t.type} ('${t.text}') at ${t.pos}")
        return next()
    }

    fun parseProgram(): Program {
        val stmts = ArrayList<Stmt>()
        while (peek().type != TokType.EOF) {
            if (match(TokType.SEMI)) continue
            stmts.add(parseStmt())
        }
        return Program(stmts)
    }

    private fun parseStmt(): Stmt {
        return when {
            peek().type == TokType.LBRACE -> Stmt.Block(parseBlockStmts())
            isKeyword("function") -> parseFuncDecl()
            isKeyword("const") || isKeyword("let") || isKeyword("var") -> parseVarDeclStmt()
            isKeyword("return") -> {
                next()
                val expr = if (peek().type == TokType.SEMI || peek().type == TokType.RBRACE || peek().type == TokType.EOF) null else parseExpr()
                match(TokType.SEMI)
                Stmt.Return(expr)
            }
            isKeyword("if") -> parseIf()
            isKeyword("while") -> parseWhile()
            isKeyword("do") -> parseDoWhile()
            isKeyword("for") -> parseFor()
            isKeyword("switch") -> parseSwitch()
            isKeyword("try") -> parseTry()
            isKeyword("throw") -> {
                next()
                val e = parseExpr()
                match(TokType.SEMI)
                Stmt.Throw(e)
            }
            isKeyword("break") -> { next(); match(TokType.SEMI); Stmt.Break }
            isKeyword("continue") -> { next(); match(TokType.SEMI); Stmt.Continue }
            else -> {
                val e = parseExpr()
                match(TokType.SEMI)
                Stmt.ExprStmt(e)
            }
        }
    }

    private fun parseBlockStmts(): List<Stmt> {
        expect(TokType.LBRACE)
        val out = ArrayList<Stmt>()
        while (peek().type != TokType.RBRACE && peek().type != TokType.EOF) {
            if (match(TokType.SEMI)) continue
            out.add(parseStmt())
        }
        expect(TokType.RBRACE)
        return out
    }

    private fun parseFuncDecl(): Stmt.FuncDecl {
        next() // function
        val name = expect(TokType.IDENT).text
        val params = parseParamList()
        val body = parseBlockStmts()
        return Stmt.FuncDecl(name, params, body)
    }

    private fun parseParamList(): List<ParamDef> {
        expect(TokType.LPAREN)
        val params = ArrayList<ParamDef>()
        while (peek().type != TokType.RPAREN && peek().type != TokType.EOF) {
            val isRest = match(TokType.SPREAD)
            val pattern = if (isRest) Pattern.Ident(expect(TokType.IDENT).text) else parsePattern()
            val def = if (!isRest && match(TokType.EQ)) parseAssign() else null
            params.add(ParamDef(pattern, def, isRest))
            if (!match(TokType.COMMA)) break
        }
        expect(TokType.RPAREN)
        return params
    }

    private fun parseVarDeclStmt(consumeSemi: Boolean = true): Stmt {
        val kind = next().text
        val decls = ArrayList<Stmt.VarDecl>()
        while (true) {
            val pat = parsePattern()
            val init = if (match(TokType.EQ)) parseAssign() else null
            decls.add(Stmt.VarDecl(kind, pat, init))
            if (!match(TokType.COMMA)) break
        }
        if (consumeSemi) match(TokType.SEMI)
        return if (decls.size == 1) decls[0] else Stmt.VarDeclList(decls)
    }

    private fun parsePattern(): Pattern = when (peek().type) {
        TokType.LBRACKET -> {
            next()
            val items = ArrayList<Pattern?>()
            while (peek().type != TokType.RBRACKET && peek().type != TokType.EOF) {
                if (peek().type == TokType.COMMA) {
                    items.add(null)
                    next()
                } else {
                    items.add(parsePattern())
                    if (!match(TokType.COMMA)) break
                }
            }
            expect(TokType.RBRACKET)
            Pattern.Arr(items)
        }
        TokType.LBRACE -> {
            next()
            val entries = ArrayList<Pair<String, Pattern>>()
            while (peek().type != TokType.RBRACE && peek().type != TokType.EOF) {
                val key = expect(TokType.IDENT).text
                val target = if (match(TokType.COLON)) parsePattern() else Pattern.Ident(key)
                entries.add(key to target)
                if (!match(TokType.COMMA)) break
            }
            expect(TokType.RBRACE)
            Pattern.Obj(entries)
        }
        else -> Pattern.Ident(expect(TokType.IDENT).text)
    }

    private fun parseIf(): Stmt.If {
        next()
        expect(TokType.LPAREN)
        val cond = parseExpr()
        expect(TokType.RPAREN)
        val thenB = parseStmt()
        val elseB = if (matchKeyword("else")) parseStmt() else null
        return Stmt.If(cond, thenB, elseB)
    }

    private fun parseWhile(): Stmt.While {
        next()
        expect(TokType.LPAREN)
        val cond = parseExpr()
        expect(TokType.RPAREN)
        return Stmt.While(cond, parseStmt())
    }

    private fun parseDoWhile(): Stmt.DoWhile {
        next()
        val body = parseStmt()
        if (!matchKeyword("while")) throw JsSyntaxException("Expected 'while' after do block")
        expect(TokType.LPAREN)
        val cond = parseExpr()
        expect(TokType.RPAREN)
        match(TokType.SEMI)
        return Stmt.DoWhile(body, cond)
    }

    private fun parseFor(): Stmt {
        next()
        expect(TokType.LPAREN)
        if (isKeyword("const") || isKeyword("let") || isKeyword("var")) {
            val saved = idx
            next() // kind
            val pat = runCatching { parsePattern() }.getOrNull()
            if (pat != null && (isKeyword("of") || isKeyword("in"))) {
                val isOf = next().text == "of"
                val iterable = parseExpr()
                expect(TokType.RPAREN)
                return Stmt.ForEach(isOf, pat, iterable, parseStmt())
            }
            idx = saved
        }
        val init = when {
            peek().type == TokType.SEMI -> null
            isKeyword("const") || isKeyword("let") || isKeyword("var") -> parseVarDeclStmt(consumeSemi = false)
            else -> Stmt.ExprStmt(parseExpr())
        }
        expect(TokType.SEMI)
        val cond = if (peek().type == TokType.SEMI) null else parseExpr()
        expect(TokType.SEMI)
        val update = if (peek().type == TokType.RPAREN) null else parseExpr()
        expect(TokType.RPAREN)
        return Stmt.For(init, cond, update, parseStmt())
    }

    private fun parseSwitch(): Stmt.Switch {
        next()
        expect(TokType.LPAREN)
        val disc = parseExpr()
        expect(TokType.RPAREN)
        expect(TokType.LBRACE)
        val cases = ArrayList<SwitchCase>()
        while (peek().type != TokType.RBRACE && peek().type != TokType.EOF) {
            val test = when {
                matchKeyword("case") -> { val e = parseExpr(); expect(TokType.COLON); e }
                matchKeyword("default") -> { expect(TokType.COLON); null }
                else -> throw JsSyntaxException("Expected case or default in switch")
            }
            val body = ArrayList<Stmt>()
            while (peek().type != TokType.RBRACE && !isKeyword("case") && !isKeyword("default") && peek().type != TokType.EOF) {
                if (match(TokType.SEMI)) continue
                body.add(parseStmt())
            }
            cases.add(SwitchCase(test, body))
        }
        expect(TokType.RBRACE)
        return Stmt.Switch(disc, cases)
    }

    private fun parseTry(): Stmt.Try {
        next()
        val tryBlock = parseBlockStmts()
        var catchParam: String? = null
        var catchBlock: List<Stmt>? = null
        if (matchKeyword("catch")) {
            if (match(TokType.LPAREN)) {
                catchParam = expect(TokType.IDENT).text
                expect(TokType.RPAREN)
            }
            catchBlock = parseBlockStmts()
        }
        val finallyBlock = if (matchKeyword("finally")) parseBlockStmts() else null
        return Stmt.Try(tryBlock, catchParam, catchBlock, finallyBlock)
    }

    private fun parseExpr(): Expr = parseAssign()

    private fun parseAssign(): Expr {
        // Check arrow function: `x => ...` or `(a, b) => ...`
        tryParseArrow()?.let { return it }
        val left = parseConditional()
        val op = when (peek().type) {
            TokType.EQ -> "="
            TokType.PLUS_EQ -> "+="
            TokType.MINUS_EQ -> "-="
            TokType.STAR_EQ -> "*="
            TokType.SLASH_EQ -> "/="
            TokType.PERCENT_EQ -> "%="
            else -> null
        }
        if (op != null) {
            next()
            val right = parseAssign()
            return Expr.Assign(op, left, right)
        }
        return left
    }

    private fun tryParseArrow(): Expr.FuncExpr? {
        if (peek().type == TokType.IDENT && peek(1).type == TokType.ARROW) {
            val param = next().text
            next() // =>
            return Expr.FuncExpr(null, listOf(ParamDef(Pattern.Ident(param))), parseArrowBody())
        }
        if (peek().type == TokType.LPAREN) {
            val saved = idx
            val parsed = runCatching {
                val params = parseParamList()
                if (!match(TokType.ARROW)) return@runCatching null
                Expr.FuncExpr(null, params, parseArrowBody())
            }.getOrNull()
            if (parsed != null) return parsed
            idx = saved
        }
        return null
    }

    private fun parseArrowBody(): List<Stmt> =
        if (peek().type == TokType.LBRACE) parseBlockStmts() else listOf(Stmt.Return(parseAssign()))

    private fun parseConditional(): Expr {
        val cond = parseNullish()
        if (match(TokType.QUESTION)) {
            val t = parseAssign()
            expect(TokType.COLON)
            val f = parseAssign()
            return Expr.Conditional(cond, t, f)
        }
        return cond
    }

    private fun parseNullish(): Expr {
        var left = parseOr()
        while (match(TokType.QUESTION_QUESTION)) left = Expr.Logical("??", left, parseOr())
        return left
    }

    private fun parseOr(): Expr {
        var left = parseAnd()
        while (match(TokType.PIPE_PIPE)) left = Expr.Logical("||", left, parseAnd())
        return left
    }

    private fun parseAnd(): Expr {
        var left = parseBitOr()
        while (match(TokType.AMP_AMP)) left = Expr.Logical("&&", left, parseBitOr())
        return left
    }

    private fun parseBitOr(): Expr {
        var left = parseBitXor()
        while (match(TokType.PIPE)) left = Expr.Binary("|", left, parseBitXor())
        return left
    }

    private fun parseBitXor(): Expr {
        var left = parseBitAnd()
        while (match(TokType.CARET)) left = Expr.Binary("^", left, parseBitAnd())
        return left
    }

    private fun parseBitAnd(): Expr {
        var left = parseEquality()
        while (match(TokType.AMP)) left = Expr.Binary("&", left, parseEquality())
        return left
    }

    private fun parseEquality(): Expr {
        var left = parseRelational()
        while (true) {
            val op = when (peek().type) {
                TokType.EQ_EQ_EQ -> "==="
                TokType.BANG_EQ_EQ -> "!=="
                TokType.EQ_EQ -> "=="
                TokType.BANG_EQ -> "!="
                else -> break
            }
            next()
            left = Expr.Binary(op, left, parseRelational())
        }
        return left
    }

    private fun parseRelational(): Expr {
        var left = parseShift()
        while (true) {
            val op = when {
                peek().type == TokType.LT -> "<"
                peek().type == TokType.LTE -> "<="
                peek().type == TokType.GT -> ">"
                peek().type == TokType.GTE -> ">="
                isKeyword("in") -> "in"
                else -> break
            }
            next()
            left = Expr.Binary(op, left, parseShift())
        }
        return left
    }

    private fun parseShift(): Expr {
        var left = parseAdd()
        while (true) {
            val op = when (peek().type) {
                TokType.SHL -> "<<"
                TokType.SHR -> ">>"
                TokType.USHR -> ">>>"
                else -> break
            }
            next()
            left = Expr.Binary(op, left, parseAdd())
        }
        return left
    }

    private fun parseAdd(): Expr {
        var left = parseMul()
        while (peek().type == TokType.PLUS || peek().type == TokType.MINUS) {
            val op = next().text
            left = Expr.Binary(op, left, parseMul())
        }
        return left
    }

    private fun parseMul(): Expr {
        var left = parseExp()
        while (peek().type == TokType.STAR || peek().type == TokType.SLASH || peek().type == TokType.PERCENT) {
            val op = next().text
            left = Expr.Binary(op, left, parseExp())
        }
        return left
    }

    private fun parseExp(): Expr {
        val left = parseUnary()
        if (match(TokType.STAR_STAR)) return Expr.Binary("**", left, parseExp())
        return left
    }

    private fun parseUnary(): Expr {
        return when {
            match(TokType.BANG) -> Expr.Unary("!", parseUnary())
            match(TokType.MINUS) -> Expr.Unary("-", parseUnary())
            match(TokType.PLUS) -> Expr.Unary("+", parseUnary())
            match(TokType.TILDE) -> Expr.Unary("~", parseUnary())
            match(TokType.PLUS_PLUS) -> Expr.Update("++", parseUnary(), prefix = true)
            match(TokType.MINUS_MINUS) -> Expr.Update("--", parseUnary(), prefix = true)
            matchKeyword("typeof") -> Expr.Unary("typeof", parseUnary())
            matchKeyword("void") -> Expr.Unary("void", parseUnary())
            else -> parsePostfix()
        }
    }

    private fun parsePostfix(): Expr {
        var expr = parseMemberCall()
        if (peek().type == TokType.PLUS_PLUS || peek().type == TokType.MINUS_MINUS) {
            expr = Expr.Update(next().text, expr, prefix = false)
        }
        return expr
    }

    private fun parseMemberCall(): Expr {
        var expr = parsePrimary()
        while (true) {
            when (peek().type) {
                TokType.DOT -> {
                    next()
                    val name = expect(TokType.IDENT).text
                    expr = Expr.Member(expr, Expr.Lit(JsVal.Str(name)), computed = false, optional = false)
                }
                TokType.QUESTION_DOT -> {
                    next()
                    when (peek().type) {
                        TokType.LBRACKET -> {
                            next()
                            val prop = parseExpr()
                            expect(TokType.RBRACKET)
                            expr = Expr.Member(expr, prop, computed = true, optional = true)
                        }
                        TokType.LPAREN -> {
                            val args = parseCallArgs()
                            expr = Expr.Call(expr, args, optional = true)
                        }
                        else -> {
                            val name = expect(TokType.IDENT).text
                            expr = Expr.Member(expr, Expr.Lit(JsVal.Str(name)), computed = false, optional = true)
                        }
                    }
                }
                TokType.LBRACKET -> {
                    next()
                    val prop = parseExpr()
                    expect(TokType.RBRACKET)
                    expr = Expr.Member(expr, prop, computed = true, optional = false)
                }
                TokType.LPAREN -> {
                    val args = parseCallArgs()
                    expr = Expr.Call(expr, args, optional = false)
                }
                else -> break
            }
        }
        return expr
    }

    private fun parseCallArgs(): List<Pair<Boolean, Expr>> {
        expect(TokType.LPAREN)
        val args = ArrayList<Pair<Boolean, Expr>>()
        while (peek().type != TokType.RPAREN && peek().type != TokType.EOF) {
            val spread = match(TokType.SPREAD)
            args.add(spread to parseAssign())
            if (!match(TokType.COMMA)) break
        }
        expect(TokType.RPAREN)
        return args
    }

    private fun parsePrimary(): Expr {
        val t = peek()
        return when {
            t.type == TokType.NUMBER -> {
                next()
                val num = if (t.text.startsWith("0x", ignoreCase = true)) {
                    t.text.substring(2).toLong(16).toDouble()
                } else {
                    t.text.toDouble()
                }
                Expr.Lit(JsVal.Num(num))
            }
            t.type == TokType.STRING -> { next(); Expr.Lit(JsVal.Str(t.text)) }
            t.type == TokType.TEMPLATE_RAW -> { next(); parseTemplateExpr(t.text) }
            isKeyword("true") -> { next(); Expr.Lit(JsVal.Bool(true)) }
            isKeyword("false") -> { next(); Expr.Lit(JsVal.Bool(false)) }
            isKeyword("null") -> { next(); Expr.Lit(JsVal.Null) }
            isKeyword("undefined") -> { next(); Expr.Lit(JsVal.Undefined) }
            isKeyword("function") -> {
                next()
                val name = if (peek().type == TokType.IDENT) next().text else null
                val params = parseParamList()
                val body = parseBlockStmts()
                Expr.FuncExpr(name, params, body)
            }
            t.type == TokType.IDENT -> { next(); Expr.Ident(t.text) }
            t.type == TokType.LPAREN -> {
                next()
                val e = parseExpr()
                expect(TokType.RPAREN)
                e
            }
            t.type == TokType.LBRACKET -> parseArrayLit()
            t.type == TokType.LBRACE -> parseObjectLit()
            else -> throw JsSyntaxException("Unexpected token ${t.type} ('${t.text}') at ${t.pos}")
        }
    }

    private fun parseTemplateExpr(raw: String): Expr.Template {
        val parts = ArrayList<Expr>()
        val lit = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                val esc = raw[i + 1]
                lit.append(when (esc) {
                    'n' -> '\n'; 'r' -> '\r'; 't' -> '\t'; else -> esc
                })
                i += 2
            } else if (ch == '$' && i + 1 < raw.length && raw[i + 1] == '{') {
                if (lit.isNotEmpty()) {
                    parts.add(Expr.Lit(JsVal.Str(lit.toString())))
                    lit.clear()
                }
                i += 2
                var depth = 1
                val exprStart = i
                while (i < raw.length && depth > 0) {
                    if (raw[i] == '{') depth++
                    else if (raw[i] == '}') depth--
                    if (depth > 0) i++
                }
                val inner = raw.substring(exprStart, i)
                i++ // skip closing }
                parts.add(JsParser(JsLexer(inner).tokenize()).parseExpr())
            } else {
                lit.append(ch)
                i++
            }
        }
        if (lit.isNotEmpty()) parts.add(Expr.Lit(JsVal.Str(lit.toString())))
        return Expr.Template(parts)
    }

    private fun parseArrayLit(): Expr.ArrayLit {
        expect(TokType.LBRACKET)
        val items = ArrayList<Pair<Boolean, Expr>>()
        while (peek().type != TokType.RBRACKET && peek().type != TokType.EOF) {
            val spread = match(TokType.SPREAD)
            items.add(spread to parseAssign())
            if (!match(TokType.COMMA)) break
        }
        expect(TokType.RBRACKET)
        return Expr.ArrayLit(items)
    }

    private fun parseObjectLit(): Expr.ObjectLit {
        expect(TokType.LBRACE)
        val entries = ArrayList<ObjEntry>()
        while (peek().type != TokType.RBRACE && peek().type != TokType.EOF) {
            if (match(TokType.SPREAD)) {
                entries.add(ObjEntry.Spread(parseAssign()))
            } else if (match(TokType.LBRACKET)) {
                val key = parseExpr()
                expect(TokType.RBRACKET)
                expect(TokType.COLON)
                entries.add(ObjEntry.Prop(key, parseAssign(), computed = true))
            } else {
                val keyTok = next()
                val keyName = when (keyTok.type) {
                    TokType.IDENT, TokType.STRING, TokType.NUMBER -> keyTok.text
                    else -> throw JsSyntaxException("Invalid object key ${keyTok.text}")
                }
                if (match(TokType.COLON)) {
                    entries.add(ObjEntry.Prop(Expr.Lit(JsVal.Str(keyName)), parseAssign(), computed = false))
                } else {
                    entries.add(ObjEntry.Prop(Expr.Lit(JsVal.Str(keyName)), Expr.Ident(keyName), computed = false))
                }
            }
            if (!match(TokType.COMMA)) break
        }
        expect(TokType.RBRACE)
        return Expr.ObjectLit(entries)
    }
}

internal class JsEnv(val parent: JsEnv? = null) {
    val values = HashMap<String, JsVal>()
    val constNames = HashSet<String>()

    fun define(name: String, value: JsVal, isConst: Boolean = false) {
        values[name] = value
        if (isConst) constNames.add(name)
    }

    fun get(name: String): JsVal {
        var cur: JsEnv? = this
        while (cur != null) {
            if (cur.values.containsKey(name)) return cur.values[name]!!
            cur = cur.parent
        }
        return JsVal.Undefined
    }

    fun set(name: String, value: JsVal) {
        var cur: JsEnv? = this
        while (cur != null) {
            if (cur.values.containsKey(name)) {
                if (name in cur.constNames) throw JsRuntimeException("Cannot reassign const '$name'")
                cur.values[name] = value
                return
            }
            cur = cur.parent
        }
        values[name] = value
    }
}

private sealed class Signal : RuntimeException() {
    class Return(val value: JsVal) : Signal()
    data object Break : Signal()
    data object Continue : Signal()
    class JsThrow(val value: JsVal) : Signal()
}

internal class JsVm(
    private val maxSteps: Int,
    private val maxCallDepth: Int,
    private val maxAllocations: Int,
    private val maxStringBytes: Int,
    private val fallbackRng: DeterministicRng
) {
    private var steps = 0
    private var callDepth = 0
    private var allocations = 0
    private var stringBytes = 0
    val globalEnv = JsEnv()

    init {
        installStdlib()
    }

    private fun tick() {
        if (++steps > maxSteps) throw SandboxBudgetException("Script exceeded CPU step budget ($maxSteps)")
    }

    fun allocObj(): JsVal.Obj {
        if (++allocations > maxAllocations) throw SandboxBudgetException("Script exceeded allocation budget")
        return JsVal.Obj()
    }

    fun allocArr(): JsVal.Arr {
        if (++allocations > maxAllocations) throw SandboxBudgetException("Script exceeded allocation budget")
        return JsVal.Arr()
    }

    fun allocStr(s: String): JsVal.Str {
        stringBytes += s.length * 2
        if (stringBytes > maxStringBytes) throw SandboxBudgetException("Script exceeded string memory budget")
        return JsVal.Str(s)
    }

    fun execProgram(program: Program) {
        // Hoist top-level function declarations
        program.statements.filterIsInstance<Stmt.FuncDecl>().forEach { fn ->
            globalEnv.define(fn.name, JsVal.Fn(fn.name, fn.params, fn.body, globalEnv))
        }
        for (stmt in program.statements) {
            if (stmt !is Stmt.FuncDecl) execStmt(stmt, globalEnv)
        }
    }

    fun invokeGlobal(name: String, args: List<JsVal>): JsVal {
        val fn = globalEnv.get(name)
        return callValue(fn, args)
    }

    private fun execBlock(stmts: List<Stmt>, env: JsEnv) {
        stmts.filterIsInstance<Stmt.FuncDecl>().forEach { fn ->
            env.define(fn.name, JsVal.Fn(fn.name, fn.params, fn.body, env))
        }
        for (stmt in stmts) {
            if (stmt !is Stmt.FuncDecl) execStmt(stmt, env)
        }
    }

    private fun execStmt(stmt: Stmt, env: JsEnv) {
        tick()
        when (stmt) {
            is Stmt.Block -> execBlock(stmt.body, JsEnv(env))
            is Stmt.FuncDecl -> env.define(stmt.name, JsVal.Fn(stmt.name, stmt.params, stmt.body, env))
            is Stmt.VarDecl -> {
                val v = stmt.init?.let { evalExpr(it, env) } ?: JsVal.Undefined
                bindPattern(stmt.pattern, v, env, isConst = stmt.kind == "const")
            }
            is Stmt.VarDeclList -> {
                for (decl in stmt.decls) {
                    val v = decl.init?.let { evalExpr(it, env) } ?: JsVal.Undefined
                    bindPattern(decl.pattern, v, env, isConst = decl.kind == "const")
                }
            }
            is Stmt.ExprStmt -> evalExpr(stmt.expr, env)
            is Stmt.Return -> throw Signal.Return(stmt.expr?.let { evalExpr(it, env) } ?: JsVal.Undefined)
            is Stmt.Break -> throw Signal.Break
            is Stmt.Continue -> throw Signal.Continue
            is Stmt.Throw -> throw Signal.JsThrow(evalExpr(stmt.expr, env))
            is Stmt.If -> {
                if (evalExpr(stmt.cond, env).isTruthy()) execStmt(stmt.thenBranch, env)
                else stmt.elseBranch?.let { execStmt(it, env) }
            }
            is Stmt.While -> {
                while (evalExpr(stmt.cond, env).isTruthy()) {
                    tick()
                    try { execStmt(stmt.body, env) }
                    catch (_: Signal.Break) { break }
                    catch (_: Signal.Continue) { continue }
                }
            }
            is Stmt.DoWhile -> {
                do {
                    tick()
                    try { execStmt(stmt.body, env) }
                    catch (_: Signal.Break) { break }
                    catch (_: Signal.Continue) { /* continue to cond */ }
                } while (evalExpr(stmt.cond, env).isTruthy())
            }
            is Stmt.For -> {
                val loopEnv = JsEnv(env)
                stmt.init?.let { execStmt(it, loopEnv) }
                while (stmt.cond == null || evalExpr(stmt.cond, loopEnv).isTruthy()) {
                    tick()
                    try { execStmt(stmt.body, loopEnv) }
                    catch (_: Signal.Break) { break }
                    catch (_: Signal.Continue) { /* run update */ }
                    stmt.update?.let { evalExpr(it, loopEnv) }
                }
            }
            is Stmt.ForEach -> {
                val target = evalExpr(stmt.iterable, env)
                val elements: List<JsVal> = if (stmt.isOf) {
                    when (target) {
                        is JsVal.Arr -> target.items.toList()
                        is JsVal.Str -> target.value.map { allocStr(it.toString()) }
                        else -> emptyList()
                    }
                } else {
                    when (target) {
                        is JsVal.Obj -> target.props.keys.map { allocStr(it) }
                        is JsVal.Arr -> target.items.indices.map { allocStr(it.toString()) }
                        else -> emptyList()
                    }
                }
                for (el in elements) {
                    tick()
                    val iterEnv = JsEnv(env)
                    bindPattern(stmt.pattern, el, iterEnv, isConst = false)
                    try { execStmt(stmt.body, iterEnv) }
                    catch (_: Signal.Break) { break }
                    catch (_: Signal.Continue) { continue }
                }
            }
            is Stmt.Switch -> {
                val disc = evalExpr(stmt.disc, env)
                var matched = false
                var defaultIdx = -1
                try {
                    for (idx in stmt.cases.indices) {
                        val c = stmt.cases[idx]
                        if (c.test == null) {
                            defaultIdx = idx
                            if (matched) execBlock(c.body, env)
                        } else if (matched || strictEquals(disc, evalExpr(c.test, env))) {
                            matched = true
                            execBlock(c.body, env)
                        }
                    }
                    if (!matched && defaultIdx >= 0) {
                        for (idx in defaultIdx until stmt.cases.size) {
                            execBlock(stmt.cases[idx].body, env)
                        }
                    }
                } catch (_: Signal.Break) { }
            }
            is Stmt.Try -> {
                try {
                    execBlock(stmt.tryBlock, JsEnv(env))
                } catch (e: Signal.JsThrow) {
                    if (stmt.catchBlock != null) {
                        val cEnv = JsEnv(env)
                        stmt.catchParam?.let { cEnv.define(it, e.value) }
                        execBlock(stmt.catchBlock, cEnv)
                    } else throw e
                } catch (e: JsRuntimeException) {
                    if (stmt.catchBlock != null) {
                        val cEnv = JsEnv(env)
                        stmt.catchParam?.let { cEnv.define(it, allocStr(e.message ?: "Error")) }
                        execBlock(stmt.catchBlock, cEnv)
                    } else throw e
                } finally {
                    stmt.finallyBlock?.let { execBlock(it, JsEnv(env)) }
                }
            }
        }
    }

    private fun bindPattern(pattern: Pattern, value: JsVal, env: JsEnv, isConst: Boolean) {
        when (pattern) {
            is Pattern.Ident -> env.define(pattern.name, value, isConst)
            is Pattern.Arr -> {
                val arr = value as? JsVal.Arr
                pattern.items.forEachIndexed { idx, sub ->
                    if (sub != null) {
                        val v = arr?.items?.getOrNull(idx) ?: JsVal.Undefined
                        bindPattern(sub, v, env, isConst)
                    }
                }
            }
            is Pattern.Obj -> {
                val obj = value as? JsVal.Obj
                pattern.entries.forEach { (key, sub) ->
                    bindPattern(sub, obj?.props?.get(key) ?: JsVal.Undefined, env, isConst)
                }
            }
        }
    }

    private fun evalExpr(expr: Expr, env: JsEnv): JsVal {
        tick()
        return when (expr) {
            is Expr.Lit -> expr.value
            is Expr.Ident -> env.get(expr.name)
            is Expr.Template -> {
                val sb = StringBuilder()
                expr.parts.forEach { sb.append(evalExpr(it, env).toJsString()) }
                allocStr(sb.toString())
            }
            is Expr.ArrayLit -> {
                val arr = allocArr()
                for ((spread, item) in expr.items) {
                    val v = evalExpr(item, env)
                    if (spread) {
                        when (v) {
                            is JsVal.Arr -> arr.items.addAll(v.items)
                            is JsVal.Str -> v.value.forEach { arr.items.add(allocStr(it.toString())) }
                            else -> Unit
                        }
                    } else {
                        arr.items.add(v)
                    }
                }
                arr
            }
            is Expr.ObjectLit -> {
                val obj = allocObj()
                for (entry in expr.entries) {
                    when (entry) {
                        is ObjEntry.Spread -> {
                            val v = evalExpr(entry.expr, env)
                            if (v is JsVal.Obj) obj.props.putAll(v.props)
                        }
                        is ObjEntry.Prop -> {
                            val k = if (entry.computed) evalExpr(entry.key, env).toJsString()
                            else (entry.key as Expr.Lit).value.toJsString()
                            obj.props[k] = evalExpr(entry.value, env)
                        }
                    }
                }
                obj
            }
            is Expr.FuncExpr -> JsVal.Fn(expr.name, expr.params, expr.body, env)
            is Expr.Unary -> evalUnary(expr.op, evalExpr(expr.arg, env))
            is Expr.Update -> evalUpdate(expr, env)
            is Expr.Binary -> evalBinary(expr.op, evalExpr(expr.left, env), evalExpr(expr.right, env))
            is Expr.Logical -> {
                val left = evalExpr(expr.left, env)
                when (expr.op) {
                    "&&" -> if (left.isTruthy()) evalExpr(expr.right, env) else left
                    "||" -> if (left.isTruthy()) left else evalExpr(expr.right, env)
                    "??" -> if (left !is JsVal.Null && left !is JsVal.Undefined) left else evalExpr(expr.right, env)
                    else -> JsVal.Undefined
                }
            }
            is Expr.Conditional ->
                if (evalExpr(expr.test, env).isTruthy()) evalExpr(expr.consequent, env)
                else evalExpr(expr.alternate, env)
            is Expr.Assign -> evalAssign(expr, env)
            is Expr.Member -> evalMember(expr, env)
            is Expr.Call -> evalCall(expr, env)
        }
    }

    private fun evalUnary(op: String, v: JsVal): JsVal = when (op) {
        "!" -> JsVal.Bool(!v.isTruthy())
        "-" -> JsVal.Num(-v.toNumber())
        "+" -> JsVal.Num(v.toNumber())
        "~" -> JsVal.Num(v.toInt32().inv().toDouble())
        "void" -> JsVal.Undefined
        "typeof" -> allocStr(
            when (v) {
                JsVal.Undefined -> "undefined"
                JsVal.Null -> "object"
                is JsVal.Bool -> "boolean"
                is JsVal.Num -> "number"
                is JsVal.Str -> "string"
                is JsVal.Fn, is JsVal.NativeFn -> "function"
                is JsVal.Obj, is JsVal.Arr -> "object"
            }
        )
        else -> JsVal.Undefined
    }

    private fun evalUpdate(expr: Expr.Update, env: JsEnv): JsVal {
        val cur = evalExpr(expr.target, env).toNumber()
        val next = if (expr.op == "++") cur + 1.0 else cur - 1.0
        writeTarget(expr.target, JsVal.Num(next), env)
        return JsVal.Num(if (expr.prefix) next else cur)
    }

    private fun evalAssign(expr: Expr.Assign, env: JsEnv): JsVal {
        val rhs = evalExpr(expr.value, env)
        val finalVal = if (expr.op == "=") rhs else {
            val cur = evalExpr(expr.target, env)
            evalBinary(expr.op.removeSuffix("="), cur, rhs)
        }
        writeTarget(expr.target, finalVal, env)
        return finalVal
    }

    private fun writeTarget(target: Expr, value: JsVal, env: JsEnv) {
        when (target) {
            is Expr.Ident -> env.set(target.name, value)
            is Expr.Member -> {
                val obj = evalExpr(target.obj, env)
                val key = if (target.computed) evalExpr(target.prop, env) else (target.prop as Expr.Lit).value
                when (obj) {
                    is JsVal.Obj -> obj.props[key.toJsString()] = value
                    is JsVal.Arr -> {
                        val idx = key.toInt32()
                        if (idx >= 0 && idx < 16_384) {
                            while (obj.items.size <= idx) obj.items.add(JsVal.Undefined)
                            obj.items[idx] = value
                        }
                    }
                    else -> throw JsRuntimeException("Cannot set property on non-object")
                }
            }
            else -> throw JsRuntimeException("Invalid assignment target")
        }
    }

    private fun evalBinary(op: String, l: JsVal, r: JsVal): JsVal = when (op) {
        "+" -> if (l is JsVal.Str || r is JsVal.Str) allocStr(l.toJsString() + r.toJsString())
        else JsVal.Num(l.toNumber() + r.toNumber())
        "-" -> JsVal.Num(l.toNumber() - r.toNumber())
        "*" -> JsVal.Num(l.toNumber() * r.toNumber())
        "/" -> JsVal.Num(l.toNumber() / r.toNumber())
        "%" -> JsVal.Num(l.toNumber() % r.toNumber())
        "**" -> JsVal.Num(l.toNumber().pow(r.toNumber()))
        "&" -> JsVal.Num((l.toInt32() and r.toInt32()).toDouble())
        "|" -> JsVal.Num((l.toInt32() or r.toInt32()).toDouble())
        "^" -> JsVal.Num((l.toInt32() xor r.toInt32()).toDouble())
        "<<" -> JsVal.Num((l.toInt32() shl (r.toInt32() and 31)).toDouble())
        ">>" -> JsVal.Num((l.toInt32() shr (r.toInt32() and 31)).toDouble())
        ">>>" -> JsVal.Num((l.toInt32() ushr (r.toInt32() and 31)).toDouble())
        "===" -> JsVal.Bool(strictEquals(l, r))
        "!==" -> JsVal.Bool(!strictEquals(l, r))
        "==" -> JsVal.Bool(looseEquals(l, r))
        "!=" -> JsVal.Bool(!looseEquals(l, r))
        "<" -> JsVal.Bool(if (l is JsVal.Str && r is JsVal.Str) l.value < r.value else l.toNumber() < r.toNumber())
        "<=" -> JsVal.Bool(if (l is JsVal.Str && r is JsVal.Str) l.value <= r.value else l.toNumber() <= r.toNumber())
        ">" -> JsVal.Bool(if (l is JsVal.Str && r is JsVal.Str) l.value > r.value else l.toNumber() > r.toNumber())
        ">=" -> JsVal.Bool(if (l is JsVal.Str && r is JsVal.Str) l.value >= r.value else l.toNumber() >= r.toNumber())
        "in" -> JsVal.Bool(
            when (r) {
                is JsVal.Obj -> r.props.containsKey(l.toJsString())
                is JsVal.Arr -> l.toInt32() in r.items.indices
                else -> false
            }
        )
        else -> JsVal.Undefined
    }

    private fun strictEquals(a: JsVal, b: JsVal): Boolean = when {
        a === b -> a !is JsVal.Num || !a.value.isNaN()
        a is JsVal.Undefined && b is JsVal.Undefined -> true
        a is JsVal.Null && b is JsVal.Null -> true
        a is JsVal.Bool && b is JsVal.Bool -> a.value == b.value
        a is JsVal.Num && b is JsVal.Num -> a.value == b.value
        a is JsVal.Str && b is JsVal.Str -> a.value == b.value
        else -> false
    }

    private fun looseEquals(a: JsVal, b: JsVal): Boolean = when {
        strictEquals(a, b) -> true
        (a is JsVal.Null && b is JsVal.Undefined) || (a is JsVal.Undefined && b is JsVal.Null) -> true
        (a is JsVal.Num && b is JsVal.Str) || (a is JsVal.Str && b is JsVal.Num) -> a.toNumber() == b.toNumber()
        a is JsVal.Bool || b is JsVal.Bool -> a.toNumber() == b.toNumber()
        else -> false
    }

    private fun evalMember(expr: Expr.Member, env: JsEnv): JsVal {
        val target = evalExpr(expr.obj, env)
        if (target is JsVal.Null || target is JsVal.Undefined) {
            if (expr.optional) return JsVal.Undefined
            throw JsRuntimeException("Cannot read property of ${target.toJsString()}")
        }
        val keyVal = if (expr.computed) evalExpr(expr.prop, env) else (expr.prop as Expr.Lit).value
        return readProperty(target, keyVal)
    }

    private fun readProperty(target: JsVal, keyVal: JsVal): JsVal {
        val key = keyVal.toJsString()
        return when (target) {
            is JsVal.Obj -> target.props[key] ?: JsVal.Undefined
            is JsVal.Arr -> readArrayProp(target, key, keyVal)
            is JsVal.Str -> readStringProp(target, key, keyVal)
            else -> JsVal.Undefined
        }
    }

    private fun readArrayProp(arr: JsVal.Arr, key: String, keyVal: JsVal): JsVal {
        if (key == "length") return JsVal.Num(arr.items.size.toDouble())
        val index = key.toIntOrNull()
        if (index != null && index >= 0) return arr.items.getOrNull(index) ?: JsVal.Undefined
        return when (key) {
            "push" -> JsVal.NativeFn("push") { args ->
                args.forEach { arr.items.add(it) }
                JsVal.Num(arr.items.size.toDouble())
            }
            "pop" -> JsVal.NativeFn("pop") { _ ->
                if (arr.items.isEmpty()) JsVal.Undefined else arr.items.removeAt(arr.items.lastIndex)
            }
            "shift" -> JsVal.NativeFn("shift") { _ ->
                if (arr.items.isEmpty()) JsVal.Undefined else arr.items.removeAt(0)
            }
            "unshift" -> JsVal.NativeFn("unshift") { args ->
                arr.items.addAll(0, args)
                JsVal.Num(arr.items.size.toDouble())
            }
            "slice" -> JsVal.NativeFn("slice") { args ->
                val len = arr.items.size
                val start = resolveIndex(args.getOrNull(0)?.toInt32() ?: 0, len)
                val end = resolveIndex(args.getOrNull(1)?.toInt32() ?: len, len)
                val out = allocArr()
                if (start < end) out.items.addAll(arr.items.subList(start, end))
                out
            }
            "splice" -> JsVal.NativeFn("splice") { args ->
                val len = arr.items.size
                val start = resolveIndex(args.getOrNull(0)?.toInt32() ?: 0, len)
                val deleteCount = (args.getOrNull(1)?.toInt32() ?: (len - start)).coerceIn(0, len - start)
                val removed = allocArr()
                repeat(deleteCount) { removed.items.add(arr.items.removeAt(start)) }
                if (args.size > 2) arr.items.addAll(start, args.drop(2))
                removed
            }
            "concat" -> JsVal.NativeFn("concat") { args ->
                val out = allocArr()
                out.items.addAll(arr.items)
                args.forEach { if (it is JsVal.Arr) out.items.addAll(it.items) else out.items.add(it) }
                out
            }
            "join" -> JsVal.NativeFn("join") { args ->
                val sep = if (args.isEmpty() || args[0] is JsVal.Undefined) "," else args[0].toJsString()
                allocStr(arr.items.joinToString(sep) { if (it is JsVal.Null || it is JsVal.Undefined) "" else it.toJsString() })
            }
            "indexOf" -> JsVal.NativeFn("indexOf") { args ->
                val needle = args.firstOrNull() ?: JsVal.Undefined
                JsVal.Num(arr.items.indexOfFirst { strictEquals(it, needle) }.toDouble())
            }
            "includes" -> JsVal.NativeFn("includes") { args ->
                val needle = args.firstOrNull() ?: JsVal.Undefined
                JsVal.Bool(arr.items.any { strictEquals(it, needle) })
            }
            "map" -> JsVal.NativeFn("map") { args ->
                val fn = args.firstOrNull() ?: JsVal.Undefined
                val out = allocArr()
                arr.items.forEachIndexed { idx, el ->
                    out.items.add(callValue(fn, listOf(el, JsVal.Num(idx.toDouble()), arr)))
                }
                out
            }
            "filter" -> JsVal.NativeFn("filter") { args ->
                val fn = args.firstOrNull() ?: JsVal.Undefined
                val out = allocArr()
                arr.items.forEachIndexed { idx, el ->
                    if (callValue(fn, listOf(el, JsVal.Num(idx.toDouble()), arr)).isTruthy()) out.items.add(el)
                }
                out
            }
            "forEach" -> JsVal.NativeFn("forEach") { args ->
                val fn = args.firstOrNull() ?: JsVal.Undefined
                arr.items.forEachIndexed { idx, el ->
                    callValue(fn, listOf(el, JsVal.Num(idx.toDouble()), arr))
                }
                JsVal.Undefined
            }
            "reduce" -> JsVal.NativeFn("reduce") { args ->
                val fn = args.firstOrNull() ?: JsVal.Undefined
                var acc = if (args.size >= 2) args[1] else arr.items.firstOrNull() ?: JsVal.Undefined
                val startIdx = if (args.size >= 2) 0 else 1
                for (idx in startIdx until arr.items.size) {
                    acc = callValue(fn, listOf(acc, arr.items[idx], JsVal.Num(idx.toDouble()), arr))
                }
                acc
            }
            "find" -> JsVal.NativeFn("find") { args ->
                val fn = args.firstOrNull() ?: JsVal.Undefined
                for (idx in arr.items.indices) {
                    val el = arr.items[idx]
                    if (callValue(fn, listOf(el, JsVal.Num(idx.toDouble()), arr)).isTruthy()) return@NativeFn el
                }
                JsVal.Undefined
            }
            "findIndex" -> JsVal.NativeFn("findIndex") { args ->
                val fn = args.firstOrNull() ?: JsVal.Undefined
                for (idx in arr.items.indices) {
                    if (callValue(fn, listOf(arr.items[idx], JsVal.Num(idx.toDouble()), arr)).isTruthy()) {
                        return@NativeFn JsVal.Num(idx.toDouble())
                    }
                }
                JsVal.Num(-1.0)
            }
            "some" -> JsVal.NativeFn("some") { args ->
                val fn = args.firstOrNull() ?: JsVal.Undefined
                JsVal.Bool(arr.items.withIndex().any { (i, e) ->
                    callValue(fn, listOf(e, JsVal.Num(i.toDouble()), arr)).isTruthy()
                })
            }
            "every" -> JsVal.NativeFn("every") { args ->
                val fn = args.firstOrNull() ?: JsVal.Undefined
                JsVal.Bool(arr.items.withIndex().all { (i, e) ->
                    callValue(fn, listOf(e, JsVal.Num(i.toDouble()), arr)).isTruthy()
                })
            }
            "reverse" -> JsVal.NativeFn("reverse") { _ -> arr.items.reverse(); arr }
            "sort" -> JsVal.NativeFn("sort") { args ->
                val cmp = args.firstOrNull()
                arr.items.sortWith { a, b ->
                    if (cmp != null && (cmp is JsVal.Fn || cmp is JsVal.NativeFn)) {
                        sign(callValue(cmp, listOf(a, b)).toNumber()).toInt()
                    } else {
                        a.toJsString().compareTo(b.toJsString())
                    }
                }
                arr
            }
            "fill" -> JsVal.NativeFn("fill") { args ->
                val fillVal = args.firstOrNull() ?: JsVal.Undefined
                for (i in arr.items.indices) arr.items[i] = fillVal
                arr
            }
            "flat" -> JsVal.NativeFn("flat") { _ ->
                val out = allocArr()
                arr.items.forEach { if (it is JsVal.Arr) out.items.addAll(it.items) else out.items.add(it) }
                out
            }
            else -> JsVal.Undefined
        }
    }

    private fun readStringProp(str: JsVal.Str, key: String, keyVal: JsVal): JsVal {
        val s = str.value
        if (key == "length") return JsVal.Num(s.length.toDouble())
        val index = key.toIntOrNull()
        if (index != null && index in s.indices) return allocStr(s[index].toString())
        return when (key) {
            "slice" -> JsVal.NativeFn("slice") { args ->
                val start = resolveIndex(args.getOrNull(0)?.toInt32() ?: 0, s.length)
                val end = resolveIndex(args.getOrNull(1)?.toInt32() ?: s.length, s.length)
                allocStr(if (start < end) s.substring(start, end) else "")
            }
            "substring" -> JsVal.NativeFn("substring") { args ->
                var a = (args.getOrNull(0)?.toInt32() ?: 0).coerceIn(0, s.length)
                var b = (args.getOrNull(1)?.toInt32() ?: s.length).coerceIn(0, s.length)
                if (a > b) { val tmp = a; a = b; b = tmp }
                allocStr(s.substring(a, b))
            }
            "split" -> JsVal.NativeFn("split") { args ->
                val sep = args.getOrNull(0)?.toJsString()
                val out = allocArr()
                val parts = when {
                    sep == null -> listOf(s)
                    sep.isEmpty() -> s.map { it.toString() }
                    else -> s.split(sep)
                }
                parts.forEach { out.items.add(allocStr(it)) }
                out
            }
            "trim" -> JsVal.NativeFn("trim") { _ -> allocStr(s.trim()) }
            "toLowerCase" -> JsVal.NativeFn("toLowerCase") { _ -> allocStr(s.lowercase()) }
            "toUpperCase" -> JsVal.NativeFn("toUpperCase") { _ -> allocStr(s.uppercase()) }
            "startsWith" -> JsVal.NativeFn("startsWith") { args -> JsVal.Bool(s.startsWith(args.firstOrNull()?.toJsString().orEmpty())) }
            "endsWith" -> JsVal.NativeFn("endsWith") { args -> JsVal.Bool(s.endsWith(args.firstOrNull()?.toJsString().orEmpty())) }
            "includes" -> JsVal.NativeFn("includes") { args -> JsVal.Bool(s.contains(args.firstOrNull()?.toJsString().orEmpty())) }
            "indexOf" -> JsVal.NativeFn("indexOf") { args -> JsVal.Num(s.indexOf(args.firstOrNull()?.toJsString().orEmpty()).toDouble()) }
            "replace" -> JsVal.NativeFn("replace") { args ->
                allocStr(s.replaceFirst(args.getOrNull(0)?.toJsString().orEmpty(), args.getOrNull(1)?.toJsString().orEmpty()))
            }
            "replaceAll" -> JsVal.NativeFn("replaceAll") { args ->
                allocStr(s.replace(args.getOrNull(0)?.toJsString().orEmpty(), args.getOrNull(1)?.toJsString().orEmpty()))
            }
            "charAt" -> JsVal.NativeFn("charAt") { args ->
                val i = args.firstOrNull()?.toInt32() ?: 0
                allocStr(if (i in s.indices) s[i].toString() else "")
            }
            "charCodeAt" -> JsVal.NativeFn("charCodeAt") { args ->
                val i = args.firstOrNull()?.toInt32() ?: 0
                JsVal.Num(if (i in s.indices) s[i].code.toDouble() else Double.NaN)
            }
            "padStart" -> JsVal.NativeFn("padStart") { args ->
                val len = (args.getOrNull(0)?.toInt32() ?: 0).coerceIn(0, 256)
                val pad = args.getOrNull(1)?.toJsString()?.firstOrNull() ?: ' '
                allocStr(s.padStart(len, pad))
            }
            "repeat" -> JsVal.NativeFn("repeat") { args ->
                val count = (args.firstOrNull()?.toInt32() ?: 0).coerceIn(0, 256)
                allocStr(s.repeat(count))
            }
            else -> JsVal.Undefined
        }
    }

    private fun resolveIndex(i: Int, len: Int): Int =
        (if (i < 0) len + i else i).coerceIn(0, len)

    private fun evalCall(expr: Expr.Call, env: JsEnv): JsVal {
        val callee = evalExpr(expr.callee, env)
        if ((callee is JsVal.Null || callee is JsVal.Undefined) && expr.optional) return JsVal.Undefined
        val args = ArrayList<JsVal>()
        for ((spread, a) in expr.args) {
            val v = evalExpr(a, env)
            if (spread && v is JsVal.Arr) args.addAll(v.items) else args.add(v)
        }
        return callValue(callee, args)
    }

    private fun callValue(callee: JsVal, args: List<JsVal>): JsVal {
        tick()
        if (++callDepth > maxCallDepth) throw SandboxBudgetException("Script exceeded max call depth ($maxCallDepth)")
        try {
            return when (callee) {
                is JsVal.NativeFn -> callee.impl(args)
                is JsVal.Fn -> {
                    val fnEnv = JsEnv(callee.closure)
                    callee.params.forEachIndexed { i, param ->
                        if (param.isRest) {
                            val rest = allocArr()
                            if (i < args.size) rest.items.addAll(args.subList(i, args.size))
                            bindPattern(param.pattern, rest, fnEnv, isConst = false)
                        } else {
                            val provided = args.getOrNull(i)
                            val value = if (provided == null || provided is JsVal.Undefined) {
                                param.defaultExpr?.let { evalExpr(it, fnEnv) } ?: JsVal.Undefined
                            } else provided
                            bindPattern(param.pattern, value, fnEnv, isConst = false)
                        }
                    }
                    try {
                        execBlock(callee.body, fnEnv)
                        JsVal.Undefined
                    } catch (ret: Signal.Return) {
                        ret.value
                    }
                }
                else -> throw JsRuntimeException("Value is not callable: ${callee.toJsString()}")
            }
        } finally {
            callDepth--
        }
    }

    private fun installStdlib() {
        val mathObj = allocObj()
        mathObj.props["PI"] = JsVal.Num(Math.PI)
        mathObj.props["abs"] = JsVal.NativeFn("abs") { JsVal.Num(abs(it.firstOrNull()?.toNumber() ?: Double.NaN)) }
        mathObj.props["floor"] = JsVal.NativeFn("floor") { JsVal.Num(floor(it.firstOrNull()?.toNumber() ?: Double.NaN)) }
        mathObj.props["ceil"] = JsVal.NativeFn("ceil") { JsVal.Num(ceil(it.firstOrNull()?.toNumber() ?: Double.NaN)) }
        mathObj.props["round"] = JsVal.NativeFn("round") { JsVal.Num(round(it.firstOrNull()?.toNumber() ?: Double.NaN)) }
        mathObj.props["sqrt"] = JsVal.NativeFn("sqrt") { JsVal.Num(sqrt(it.firstOrNull()?.toNumber() ?: Double.NaN)) }
        mathObj.props["pow"] = JsVal.NativeFn("pow") {
            JsVal.Num((it.getOrNull(0)?.toNumber() ?: Double.NaN).pow(it.getOrNull(1)?.toNumber() ?: Double.NaN))
        }
        mathObj.props["min"] = JsVal.NativeFn("min") { args ->
            if (args.isEmpty()) JsVal.Num(Double.POSITIVE_INFINITY)
            else JsVal.Num(args.minOf { it.toNumber() })
        }
        mathObj.props["max"] = JsVal.NativeFn("max") { args ->
            if (args.isEmpty()) JsVal.Num(Double.NEGATIVE_INFINITY)
            else JsVal.Num(args.maxOf { it.toNumber() })
        }
        mathObj.props["sign"] = JsVal.NativeFn("sign") { JsVal.Num(sign(it.firstOrNull()?.toNumber() ?: 0.0)) }
        // Intentionally NO Math.random() — deterministic scripts must use ctx.rng
        globalEnv.define("Math", mathObj, isConst = true)

        val objStatic = allocObj()
        objStatic.props["keys"] = JsVal.NativeFn("keys") { args ->
            val out = allocArr()
            (args.firstOrNull() as? JsVal.Obj)?.props?.keys?.forEach { out.items.add(allocStr(it)) }
            out
        }
        objStatic.props["values"] = JsVal.NativeFn("values") { args ->
            val out = allocArr()
            (args.firstOrNull() as? JsVal.Obj)?.props?.values?.forEach { out.items.add(it) }
            out
        }
        objStatic.props["entries"] = JsVal.NativeFn("entries") { args ->
            val out = allocArr()
            (args.firstOrNull() as? JsVal.Obj)?.props?.forEach { (k, v) ->
                val pair = allocArr()
                pair.items.add(allocStr(k))
                pair.items.add(v)
                out.items.add(pair)
            }
            out
        }
        objStatic.props["assign"] = JsVal.NativeFn("assign") { args ->
            val target = (args.firstOrNull() as? JsVal.Obj) ?: allocObj()
            args.drop(1).forEach { src -> if (src is JsVal.Obj) target.props.putAll(src.props) }
            target
        }
        globalEnv.define("Object", objStatic, isConst = true)

        val arrStatic = allocObj()
        arrStatic.props["isArray"] = JsVal.NativeFn("isArray") { JsVal.Bool(it.firstOrNull() is JsVal.Arr) }
        arrStatic.props["from"] = JsVal.NativeFn("from") { args ->
            val src = args.firstOrNull()
            val mapFn = args.getOrNull(1)
            val out = allocArr()
            val items: List<JsVal> = when (src) {
                is JsVal.Arr -> src.items
                is JsVal.Str -> src.value.map { allocStr(it.toString()) }
                is JsVal.Obj -> {
                    val len = (src.props["length"]?.toInt32() ?: 0).coerceIn(0, 1024)
                    List(len) { JsVal.Undefined }
                }
                else -> emptyList()
            }
            items.forEachIndexed { idx, el ->
                out.items.add(
                    if (mapFn != null && (mapFn is JsVal.Fn || mapFn is JsVal.NativeFn)) {
                        callValue(mapFn, listOf(el, JsVal.Num(idx.toDouble())))
                    } else el
                )
            }
            out
        }
        globalEnv.define("Array", arrStatic, isConst = true)

        val strStatic = allocObj()
        strStatic.props["fromCharCode"] = JsVal.NativeFn("fromCharCode") { args ->
            allocStr(args.map { it.toInt32().toChar() }.joinToString(""))
        }
        globalEnv.define("String", JsVal.NativeFn("String") { allocStr(it.firstOrNull()?.toJsString().orEmpty()) }, isConst = true)
        globalEnv.define("Number", JsVal.NativeFn("Number") { JsVal.Num(it.firstOrNull()?.toNumber() ?: 0.0) }, isConst = true)
        globalEnv.define("Boolean", JsVal.NativeFn("Boolean") { JsVal.Bool(it.firstOrNull()?.isTruthy() == true) }, isConst = true)
        globalEnv.define("parseInt", JsVal.NativeFn("parseInt") { args ->
            val s = args.firstOrNull()?.toJsString()?.trim().orEmpty()
            val radix = (args.getOrNull(1)?.toInt32() ?: 10).coerceIn(2, 36)
            JsVal.Num(s.toLongOrNull(radix)?.toDouble() ?: Double.NaN)
        }, isConst = true)
        globalEnv.define("parseFloat", JsVal.NativeFn("parseFloat") { args ->
            JsVal.Num(args.firstOrNull()?.toJsString()?.trim()?.toDoubleOrNull() ?: Double.NaN)
        }, isConst = true)
        globalEnv.define("isNaN", JsVal.NativeFn("isNaN") { JsVal.Bool(it.firstOrNull()?.toNumber()?.isNaN() != false) }, isConst = true)
        globalEnv.define("isFinite", JsVal.NativeFn("isFinite") { JsVal.Bool(it.firstOrNull()?.toNumber()?.isFinite() == true) }, isConst = true)

        val jsonObj = allocObj()
        jsonObj.props["stringify"] = JsVal.NativeFn("stringify") { args ->
            val el = args.firstOrNull() ?: JsVal.Null
            allocStr(serializeSimpleJson(el))
        }
        jsonObj.props["parse"] = JsVal.NativeFn("parse") { args ->
            val text = args.firstOrNull()?.toJsString() ?: "null"
            parseSimpleJson(JsonParser.parseString(text))
        }
        globalEnv.define("JSON", jsonObj, isConst = true)
    }

    private fun serializeSimpleJson(v: JsVal, depth: Int = 0): String {
        if (depth > 24) throw SandboxBudgetException("JSON.stringify depth exceeded")
        return when (v) {
            JsVal.Undefined, JsVal.Null -> "null"
            is JsVal.Bool -> if (v.value) "true" else "false"
            is JsVal.Num -> if (v.value.isFinite()) v.toJsString() else "null"
            is JsVal.Str -> Gson().toJson(v.value)
            is JsVal.Arr -> v.items.joinToString(",", "[", "]") { serializeSimpleJson(it, depth + 1) }
            is JsVal.Obj -> v.props.entries
                .filter { it.value !is JsVal.Undefined && it.value !is JsVal.Fn && it.value !is JsVal.NativeFn }
                .joinToString(",", "{", "}") { (k, pv) ->
                    "${Gson().toJson(k)}:${serializeSimpleJson(pv, depth + 1)}"
                }
            is JsVal.Fn, is JsVal.NativeFn -> "null"
        }
    }

    private fun parseSimpleJson(el: JsonElement): JsVal = when {
        el.isJsonNull -> JsVal.Null
        el.isJsonPrimitive -> {
            val p = el.asJsonPrimitive
            when {
                p.isBoolean -> JsVal.Bool(p.asBoolean)
                p.isNumber -> JsVal.Num(p.asDouble)
                else -> allocStr(p.asString)
            }
        }
        el.isJsonArray -> allocArr().apply { el.asJsonArray.forEach { items.add(parseSimpleJson(it)) } }
        el.isJsonObject -> allocObj().apply {
            el.asJsonObject.entrySet().forEach { (k, v) -> props[k] = parseSimpleJson(v) }
        }
        else -> JsVal.Null
    }
}
