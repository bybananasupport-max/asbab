package com.bybanana.asbab

import android.content.Context
import com.bybanana.asbab.core.AiConfig
import com.bybanana.asbab.core.AiError
import com.bybanana.asbab.core.GeminiRetry
import com.bybanana.asbab.core.GeminiSpec
import com.bybanana.asbab.core.Health
import com.bybanana.asbab.core.Quick
import com.bybanana.asbab.core.Part
import com.bybanana.asbab.core.HttpCall
import com.bybanana.asbab.core.ProviderSpec
import com.bybanana.asbab.core.Providers
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class AiFailure(val error: AiError) : Exception(error.message)

/** Network side of a provider: sends the requests that core/Ai.kt describes. */
object AiClient {
    /** Time limits (ms). Short for listing models and "Uji sambungan", longer for real answers. */
    const val CONNECT_MS = 10_000
    const val LIST_MS = 20_000
    const val TEST_MS = 25_000
    const val ANSWER_MS = 90_000

    private fun open(call: HttpCall, readTimeoutMs: Int): HttpURLConnection =
        (URL(call.url).openConnection() as HttpURLConnection).apply {
            requestMethod = call.method
            connectTimeout = CONNECT_MS
            readTimeout = readTimeoutMs
            for ((k, v) in call.headers) setRequestProperty(k, v)
            if (call.body != null) doOutput = true
        }

    private fun fail(spec: ProviderSpec, c: HttpURLConnection): Nothing {
        val status = c.responseCode
        val raw = try { c.errorStream?.bufferedReader()?.readText() ?: "" } catch (e: IOException) { "" }
        throw AiFailure(spec.error(status, raw))
    }

    /** Turns a network exception into a plain-Malay error that still shows what really happened. */
    fun network(spec: ProviderSpec, e: Throwable, timeoutMs: Int): AiFailure {
        val detail = "${e.javaClass.simpleName}: ${e.message ?: ""}".take(300)
        return AiFailure(when (e) {
            is java.net.SocketTimeoutException ->
                AiError("${spec.label}: tiada jawapan dalam ${timeoutMs / 1000} saat (timeout). Model mungkin terlalu perlahan atau internet lemah.", 0, true, detail)
            is java.net.UnknownHostException ->
                AiError("${spec.label}: alamat pelayan tak dijumpai. Semak internet atau DNS telefon.", 0, true, detail)
            is javax.net.ssl.SSLException ->
                AiError("${spec.label}: sambungan selamat (SSL) gagal. Semak tarikh dan masa telefon, atau rangkaian Wi-Fi.", 0, true, detail)
            is IOException -> spec.error(0, "").copy(detail = detail)
            else -> AiError("${spec.label}: ralat tak dijangka.", 0, true, detail)
        })
    }

    private inline fun <T> guarded(spec: ProviderSpec, timeoutMs: Int, block: () -> T): T = try {
        block()
    } catch (e: AiFailure) {
        throw e
    } catch (e: Exception) {
        throw network(spec, e, timeoutMs)
    }

    /** quick: a patch from Quick.options (least thinking or reasoning for normal chat), or null. */
    private fun build(spec: ProviderSpec, key: String, model: String, system: String, prompt: String, maxTokens: Int, stream: Boolean, parts: List<Part>, quick: JSONObject?): HttpCall =
        Quick.apply(spec.generate(key, model, system, prompt, maxTokens, stream, parts), quick)

    fun complete(spec: ProviderSpec, key: String, model: String, system: String, prompt: String, maxTokens: Int, timeoutMs: Int = ANSWER_MS, parts: List<Part> = emptyList(), quick: JSONObject? = null): String =
        guarded(spec, timeoutMs) {
            val call = build(spec, key, model, system, prompt, maxTokens, false, parts, quick)
            val c = open(call, timeoutMs)
            try {
                call.body?.let { b -> c.outputStream.use { it.write(b.toByteArray()) } }
                if (c.responseCode !in 200..299) fail(spec, c)
                val body = c.inputStream.bufferedReader().readText()
                lastUsage.set(intArrayOf(0, 0)); track(spec, body)
                spec.completeText(body)
            } finally {
                c.disconnect()
            }
        }

    /** Streams an answer; [onText] gets the text so far. A broken stream after some text returns that text. */
    /** Tokens seen in the last request on this thread: [input, output] (Phase 7.5). */
    val lastUsage = ThreadLocal<IntArray>()
    private fun track(spec: ProviderSpec, json: String) {
        val u = try { spec.usage(JSONObject(json)) } catch (e: Exception) { null } ?: return
        val cur = lastUsage.get() ?: intArrayOf(0, 0)
        lastUsage.set(intArrayOf(if (u[0] >= 0) maxOf(cur[0], u[0]) else cur[0], maxOf(cur[1], u[1])))
    }

    fun stream(spec: ProviderSpec, key: String, model: String, system: String, prompt: String, maxTokens: Int, onText: (String) -> Unit, parts: List<Part> = emptyList(), stopped: () -> Boolean = { false }, quick: JSONObject? = null): String {
        val out = StringBuilder()
        lastUsage.set(intArrayOf(0, 0))
        return try {
            guarded(spec, ANSWER_MS) {
                val call = build(spec, key, model, system, prompt, maxTokens, true, parts, quick)
                val c = open(call, ANSWER_MS)
                try {
                    call.body?.let { b -> c.outputStream.use { it.write(b.toByteArray()) } }
                    if (c.responseCode !in 200..299) fail(spec, c)
                    var last = 0L
                    c.inputStream.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            // "Berhenti" pressed: keep what has arrived and close the connection.
                            if (stopped()) break
                            spec.streamError(line)?.let { if (out.isEmpty()) throw AiFailure(it) }
                            if (line.startsWith("data:")) track(spec, line.removePrefix("data:").trim())
                            val piece = spec.streamText(line) ?: break
                            if (piece.isEmpty()) continue
                            out.append(piece)
                            val now = System.currentTimeMillis()
                            if (now - last > 60) { onText(out.toString()); last = now }
                        }
                    }
                    onText(out.toString())
                    if (out.isEmpty() && stopped()) return@guarded ""
                    if (out.isEmpty()) throw AiFailure(AiError("${spec.label}: jawapan kosong.", 200, true, "Pelayan membalas tanpa teks."))
                    out.toString()
                } finally {
                    c.disconnect()
                }
            }
        } catch (e: AiFailure) {
            if (out.isNotEmpty() && e.error.status == 0) out.toString() else throw e
        }
    }

    /** Web search through the provider's own feature (Phase 7.5). */
    fun search(spec: ProviderSpec, key: String, model: String, system: String, prompt: String, maxTokens: Int): Pair<String, List<Pair<String, String>>> =
        guarded(spec, ANSWER_MS) {
            val call = spec.searchCall(key, model, system, prompt, maxTokens) ?: throw AiFailure(AiError("${spec.label}: carian web tak disokong.", 0, true))
            val c = open(call, ANSWER_MS)
            try {
                call.body?.let { b -> c.outputStream.use { it.write(b.toByteArray()) } }
                if (c.responseCode !in 200..299) fail(spec, c)
                val body = c.inputStream.bufferedReader().readText()
                lastUsage.set(intArrayOf(0, 0)); track(spec, body)
                spec.parseSearch(body)
            } finally {
                c.disconnect()
            }
        }

    fun listModels(spec: ProviderSpec, key: String): List<String> = guarded(spec, LIST_MS) {
        val call = spec.listModels(key)
        val c = open(call, LIST_MS)
        try {
            if (c.responseCode !in 200..299) fail(spec, c)
            spec.parseModels(c.inputStream.bufferedReader().readText())
        } finally {
            c.disconnect()
        }
    }
}

/**
 * Picks a provider for a role ("chat" or "coding") and falls back through Amin's order when one fails or is
 * out of quota. Counts usage per provider. Returns null-safe results so callers can fall back to the own brain.
 */
object AiRouter {
    /**
     * Timing (Phase 7.6): failed = time lost on each provider that failed first; firstMs/doneMs = the provider that
     * answered, from its start to the first words and to the end.
     */
    data class Answer(val text: String, val provider: String, val label: String, val model: String, val fallback: Boolean, val failures: List<String>, val note: String = "",
        val tokensIn: Int = 0, val tokensOut: Int = 0, val sources: List<Pair<String, String>> = emptyList(),
        val failed: List<Pair<String, Long>> = emptyList(), val firstMs: Long = 0, val doneMs: Long = 0)

    // Provider health: saved so a provider that just failed is not tried first in Auto (red light in Tetapan).
    private fun healthRaw(context: Context): String? = try { AsbabDb.get(context).get("aiHealth") } catch (e: Exception) { null }
    fun isDown(context: Context, id: String) = Health.isDown(healthRaw(context), id, System.currentTimeMillis())
    fun markHealth(context: Context, id: String, ok: Boolean, why: String = "") {
        try { synchronized(this) { AsbabDb.get(context).put("aiHealth", Health.mark(healthRaw(context), id, ok, System.currentTimeMillis(), why)) } } catch (e: Exception) { /* not important */ }
    }
    fun health(context: Context): String = healthRaw(context) ?: "{}"

    fun config(context: Context): AiConfig = AiConfig.from(try { JSONObject(AsbabDb.get(context).get("settings") ?: "{}") } catch (e: Exception) { null })
        .also { com.bybanana.asbab.core.CompatSpec.url = it.providers["serasi"]?.baseUrl.orEmpty() }

    /** Phase 7.5: a provider that reached its monthly RM limit is skipped (the next one, or the own brain, answers). */
    private fun monthSpent(context: Context, id: String, p: com.bybanana.asbab.core.ProviderConfig): Double {
        if (p.priceIn <= 0 && p.priceOut <= 0) return 0.0
        val db = AsbabDb.get(context)
        val month = Repo.today().take(7)
        return com.bybanana.asbab.core.Cost.monthRM(db.keys("token:$month").map { db.get(it) }, id, p.priceIn, p.priceOut)
    }
    fun overMonthly(context: Context, id: String): Boolean {
        val p = config(context).providers[id] ?: return false
        return p.monthlyRM > 0 && monthSpent(context, id, p) >= p.monthlyRM
    }

    /** Records tokens and warns once at 50%, 80% and 100% of a monthly limit. */
    private fun record(context: Context, id: String, label: String) {
        val u = AiClient.lastUsage.get() ?: return
        val db = AsbabDb.get(context)
        db.update("token:${Repo.today()}") { raw -> com.bybanana.asbab.core.Cost.bump(raw, id, u[0], u[1]) }
        val p = config(context).providers[id] ?: return
        val lvl = com.bybanana.asbab.core.Cost.level(monthSpent(context, id, p), p.monthlyRM)
        if (lvl == 0) return
        val key = "_kos:amaran:${Repo.today().take(7)}:$id:$lvl"
        if (db.get(key) != null) return
        db.put(key, "1")
        val msg = if (lvl >= 100) "$label dah capai had bulanan RM%.2f. Asbab guna penyedia seterusnya atau otak sendiri sehingga bulan depan.".format(p.monthlyRM)
            else "$label dah guna $lvl%% daripada had bulanan RM%.2f.".format(p.monthlyRM)
        Notifier.showGeneral(context, "kos:$id", "Kos otak kedua", msg, "#/tetapan/otak")
    }

    fun hasKey(context: Context, id: String) = SecretStore.has(context, id)

    /** Message shown when nothing worked; the own brain answers instead. */
    // Which quick setting each model accepted ("provider/model" -> index into Quick.options).
    private val quickPick = java.util.concurrent.ConcurrentHashMap<String, Int>()

    // Gemini model list, fetched only when a model is busy and a lighter one is needed (kept for 6 hours).
    @Volatile private var geminiModels: Pair<Long, List<String>>? = null

    private fun geminiModels(spec: ProviderSpec, key: String): List<String> {
        val now = System.currentTimeMillis()
        geminiModels?.let { (at, list) -> if (now - at < 6 * 3_600_000L && list.isNotEmpty()) return list }
        return AiClient.listModels(spec, key).also { geminiModels = now to it }
    }

    /**
     * One provider call. For Gemini: when busy (503) or rate limited (429), wait and retry 3 times, then try a
     * lighter model (Pro -> Flash -> Flash-Lite). Other providers: a single call, as before.
     */
    private fun <T> retrying(spec: ProviderSpec, key: String, model: String, canRetry: () -> Boolean, call: (String) -> T): GeminiRetry.Result<T> =
        if (spec !is GeminiSpec) GeminiRetry.Result(call(model), model, emptyList())
        else GeminiRetry.run(
            first = model,
            fallbacks = { GeminiRetry.chain(model, geminiModels(spec, key)).drop(1) },
            delays = GeminiRetry.APP_DELAYS_MS,
            sleep = { Thread.sleep(it) },
            statusOf = { (it as? AiFailure)?.error?.status },
            canRetry = canRetry,
            call = call,
        )

    fun allFailedMessage(failures: List<String>): String =
        if (failures.isEmpty()) "Tiada otak kedua yang hidup dan ada key sekarang (atau had harian semua penyedia dah habis). Aku jawab dari catatan aku sendiri."
        else "Semua otak kedua tak dapat dihubungi sekarang (${failures.joinToString("; ")}). Aku jawab dari catatan aku sendiri."

    /**
     * Runs the request through the fallback chain. personal = the prompt contains data read from other apps
     * (only providers with "Hantar notifikasi peribadi kepada AI" switched on may receive it).
     */
    fun run(
        context: Context, role: String, personal: Boolean, system: String, prompt: String, maxTokens: Int,
        onText: ((String) -> Unit)?, prefer: String? = null,
        parts: List<Part> = emptyList(), stopped: () -> Boolean = { false }, quick: Boolean = false,
    ): Answer {
        val repo = Repo(context)
        val cfg = config(context)
        val chainRole = if (role == "fikir") "chat" else role
        val (chain0, switchedFrom) = if (parts.isEmpty()) cfg.chainPrefer(chainRole, personal, prefer, { hasKey(context, it) }, { repo.usageFor(it) }, { isDown(context, it) }) to null
            else cfg.chainFor(chainRole, prefer, parts, { hasKey(context, it) }, { repo.usageFor(it) }, { isDown(context, it) })
        val chain = chain0.filter { !overMonthly(context, it) }
        if (parts.isNotEmpty() && chain.isEmpty()) throw AiFailure(AiError(
            "Tiada otak kedua yang aktif boleh membaca lampiran ini (${parts.map { it.kind }.distinct().joinToString()}). Hidupkan penyedia yang menyokongnya dalam Tetapan > Sambungan dan API.", 0, true))
        val failures = mutableListOf<String>()
        val lost = mutableListOf<Pair<String, Long>>()
        for ((i, id) in chain.withIndex()) {
            val spec = Providers.byId(id) ?: continue
            val key = SecretStore.get(context, id) ?: continue
            val model = cfg.providers[id]?.model(role).orEmpty()
            if (model.isBlank()) { failures += "${spec.label}: model belum dipilih"; continue }
            val t0 = System.currentTimeMillis()
            var firstAt = 0L
            try {
                onText?.invoke("")
                // Retry only while nothing has been shown yet, so a sentence never appears twice.
                val shown = java.util.concurrent.atomic.AtomicBoolean(false)
                val onShown: ((String) -> Unit)? = onText?.let { f -> { t: String -> if (t.isNotEmpty()) { if (firstAt == 0L) firstAt = System.currentTimeMillis(); shown.set(true) }; f(t) } }
                val r = retrying(spec, key, model, { !shown.get() && !stopped() }) { m ->
                    // Normal chat: the least thinking/reasoning the model accepts. A refused setting is replaced by the
                    // next one (then none) and remembered for this model.
                    val opts = if (quick) Quick.options(id, m) else emptyList()
                    val k = "$id/$m"
                    var idx = quickPick[k] ?: 0
                    fun ask(patch: JSONObject?) = if (onShown != null) AiClient.stream(spec, key, m, system, prompt, maxTokens, onShown, parts, stopped, patch)
                        else AiClient.complete(spec, key, m, system, prompt, maxTokens, parts = parts, quick = patch)
                    var out: String? = null
                    while (out == null) {
                        val patch = opts.getOrNull(idx)
                        try { out = ask(patch) } catch (e: AiFailure) {
                            if (patch == null || !Quick.rejected(e.error.status, e.error.message + " " + e.error.detail)) throw e
                            idx++; quickPick[k] = idx
                        }
                    }
                    out
                }
                repo.bumpUsage(id)
                markHealth(context, id, true)
                val done = System.currentTimeMillis()
                val used = AiClient.lastUsage.get() ?: intArrayOf(0, 0)
                record(context, id, spec.label)
                val note = listOfNotNull(
                    switchedFrom?.let { from -> "${Providers.byId(from)?.label ?: from} tak dapat membaca lampiran ini, jadi ${spec.label} digunakan." },
                    GeminiRetry.note(r.switches, r.model).ifBlank { null },
                ).joinToString(" ")
                return Answer(r.value, id, spec.label, r.model, i > 0 || switchedFrom != null || r.switches.isNotEmpty(), failures, note, used[0], used[1],
                    failed = lost.toList(), firstMs = if (firstAt > 0) firstAt - t0 else done - t0, doneMs = done - t0)
            } catch (e: AiFailure) {
                failures += e.error.message + if (e.error.detail.isNotBlank()) " [${e.error.detail}]" else ""
                lost += spec.label to (System.currentTimeMillis() - t0)
                if (!stopped()) markHealth(context, id, false, e.error.message)
            } catch (e: Exception) {
                failures += "${spec.label}: ralat tak dijangka [${e.javaClass.simpleName}: ${e.message ?: ""}]"
                lost += spec.label to (System.currentTimeMillis() - t0)
                if (!stopped()) markHealth(context, id, false, e.javaClass.simpleName)
            }
        }
        throw AiFailure(AiError(allFailedMessage(failures), 0, true))
    }

    /** Phase 7.5: web search with sources, through the first provider in the chain that offers it. */
    fun search(context: Context, prefer: String?, system: String, prompt: String, maxTokens: Int): Answer {
        val repo = Repo(context)
        val cfg = config(context)
        val chain = cfg.chainPrefer("chat", false, prefer, { hasKey(context, it) }, { repo.usageFor(it) }, { isDown(context, it) }).filter { !overMonthly(context, it) }
        val failures = mutableListOf<String>()
        for ((i, id) in chain.withIndex()) {
            val spec = Providers.byId(id) ?: continue
            val key = SecretStore.get(context, id) ?: continue
            val model = cfg.providers[id]?.model("chat").orEmpty()
            if (model.isBlank() || spec.searchCall(key, model, system, prompt, maxTokens) == null) continue
            try {
                val r = retrying(spec, key, model, { true }) { m -> AiClient.search(spec, key, m, system, prompt, maxTokens) }
                val (text, src) = r.value
                repo.bumpUsage(id)
                markHealth(context, id, true)
                val used = AiClient.lastUsage.get() ?: intArrayOf(0, 0)
                record(context, id, spec.label)
                return Answer(text, id, spec.label, r.model, i > 0 || r.switches.isNotEmpty(), failures, GeminiRetry.note(r.switches, r.model), used[0], used[1], src)
            } catch (e: AiFailure) {
                failures += e.error.message
                markHealth(context, id, false, e.error.message)
            } catch (e: Exception) {
                failures += "${spec.label}: ralat tak dijangka [${e.javaClass.simpleName}]"
            }
        }
        throw AiFailure(AiError(if (failures.isEmpty()) "Tiada otak kedua yang aktif boleh mencari di web." else allFailedMessage(failures), 0, true))
    }

    /** Same as [run] but returns null instead of throwing (reminders and extraction). */
    fun tryComplete(context: Context, role: String, personal: Boolean, system: String, prompt: String, maxTokens: Int): Answer? =
        try { run(context, role, personal, system, prompt, maxTokens, null) } catch (e: Exception) { null }
}
