package com.bybanana.asbab.core

import org.json.JSONArray
import org.json.JSONObject

/*
 * Second brain with several AI providers (Phase 5.1).
 *
 * Everything here is pure (no network, no Android) so it is unit tested: how each provider's request
 * looks, how its streamed answer is read, how its model list is read and which model is picked by default,
 * how its errors are explained in Malay, and the fallback order.
 *
 * To add a provider later: write one object that implements ProviderSpec, add it to Providers.ALL, and add a
 * matching entry to PROVIDERS in app/www/ai.js. Nothing else needs to change.
 */

/**
 * A provider error explained in Malay. limited = quota, rate limit or timeout (try the next provider).
 * detail = what the provider actually said (e.g. "HTTP 403 PERMISSION_DENIED: ..."), shown in the app.
 */
data class AiError(val message: String, val status: Int, val limited: Boolean, val detail: String = "")

/** The provider's own words: HTTP status, error status/code and message (Google, OpenAI and Anthropic shapes). */
fun rawDetail(status: Int, body: String): String {
    val head = if (status > 0) "HTTP $status" else "Tiada jawapan HTTP"
    if (body.isBlank()) return head
    return try {
        val e = JSONObject(body).opt("error")
        when (e) {
            is JSONObject -> listOf(head, e.optString("status").ifBlank { e.optString("type").ifBlank { e.optString("code") } })
                .filter { it.isNotBlank() }.joinToString(" ") + ": " + e.optString("message").take(300)
            is String -> "$head: ${e.take(300)}"
            else -> "$head: ${body.take(300)}"
        }
    } catch (ex: Exception) {
        "$head: ${body.replace(Regex("\\s+"), " ").take(300)}"
    }
}

/** One attachment sent with a prompt (Phase 6.2): base64 data, already compressed on the phone. */
data class Part(val mime: String, val data: String, val name: String = "") {
    val kind: String get() = when {
        mime.startsWith("image/") -> "image"
        mime.startsWith("video/") -> "video"
        mime.startsWith("audio/") -> "audio"
        mime == "application/pdf" -> "pdf"
        else -> "other"
    }
}

/** One HTTP request, built without touching the network. */
data class HttpCall(val method: String, val url: String, val headers: Map<String, String>, val body: String?)

interface ProviderSpec {
    val id: String
    val label: String
    /** Default models before the list is loaded ("" = must load the list first). */
    val fallbackChat: String
    val fallbackCoding: String

    fun generate(key: String, model: String, system: String, prompt: String, maxTokens: Int, stream: Boolean, parts: List<Part> = emptyList()): HttpCall
    /** Attachment kinds this provider reads ("image", "pdf", "video"). */
    val reads: Set<String>
    fun supports(parts: List<Part>) = parts.all { it.kind in reads }
    /** Text added by one streamed line ("data: ..."), "" for nothing, null when the stream says it is done. */
    fun streamText(line: String): String?
    /** Error carried inside a streamed line, if any. */
    fun streamError(line: String): AiError? = null
    fun completeText(body: String): String
    fun listModels(key: String): HttpCall
    fun parseModels(body: String): List<String>
    fun pickDefault(models: List<String>, role: String): String?
    fun error(status: Int, body: String): AiError

    /** Phase 7.5: tokens used, from one parsed response or stream chunk: [input, output] (-1 = not in this chunk). */
    fun usage(o: JSONObject): IntArray? = null
    /** Phase 7.5: web search through the provider's own search feature (one request, not streamed). */
    fun searchCall(key: String, model: String, system: String, prompt: String, maxTokens: Int): HttpCall? = null
    /** Answer text and sources (title, url) of a search reply. */
    fun parseSearch(body: String): Pair<String, List<Pair<String, String>>> = completeText(body) to emptyList()
}

object Providers {
    val ALL: List<ProviderSpec> = listOf(GeminiSpec, ClaudeSpec, OpenAiSpec, CompatSpec)
    fun byId(id: String): ProviderSpec? = ALL.firstOrNull { it.id == id }
    val IDS get() = ALL.map { it.id }
}

/* ---------- shared helpers ---------- */

private fun dataOf(line: String): JSONObject? {
    val t = line.trim()
    if (!t.startsWith("data:")) return null
    val payload = t.substring(5).trim()
    if (payload.isEmpty() || payload == "[DONE]") return null
    return try { JSONObject(payload) } catch (e: Exception) { null }
}

private fun apiMessage(body: String): String = try {
    val e = JSONObject(body).opt("error")
    when (e) {
        is JSONObject -> e.optString("message").ifBlank { e.optString("type") }
        is String -> e
        else -> body
    }
} catch (ex: Exception) {
    body
}.take(200)

/** Version numbers inside a model id, for "newest first" sorting: "gemini-3.5-flash" -> [3, 5]. */
fun versionOf(id: String): List<Int> =
    Regex("(\\d+(?:[.-]\\d+)*)").find(id.substringAfter('-'))?.value?.split('.', '-')?.mapNotNull { it.toIntOrNull() }?.take(3) ?: emptyList()

private val newestFirst = Comparator<String> { a, b ->
    val x = versionOf(a); val y = versionOf(b)
    for (i in 0 until maxOf(x.size, y.size)) {
        val c = (y.getOrElse(i) { 0 }).compareTo(x.getOrElse(i) { 0 })
        if (c != 0) return@Comparator c
    }
    a.compareTo(b)
}

/** Shared plain-Malay explanation; providers add their own special cases first. */
private fun genericError(label: String, status: Int, msg: String): AiError {
    val m = msg.lowercase()
    return when {
        status == 0 -> AiError("$label: tak dapat dihubungi. Semak internet telefon.", 0, false)
        status == 401 || status == 403 -> AiError("$label: key salah, tamat tempoh atau tiada kebenaran. Simpan semula key dalam Sambungan & API.", status, false)
        status == 404 || (m.contains("model") && (m.contains("not found") || m.contains("does not exist"))) ->
            AiError("$label: nama model tak dijumpai. Tekan \"Muat senarai model\" dan pilih semula.", status, false)
        status == 429 -> AiError("$label: had penggunaan penyedia dah capai. Cuba lagi nanti.", 429, true)
        status >= 500 -> AiError("$label: pelayan sibuk atau ada masalah. Cuba lagi sekejap.", status, true)
        else -> AiError("$label: ralat $status. ${msg.take(140)}", status, false)
    }
}

/**
 * Gemini busy (503 "high demand") or rate limited (429): wait a little longer each time and try again, then move
 * down to a lighter model: Pro -> Flash -> Flash-Lite (Flash -> Flash-Lite). Pure logic, unit tested.
 */
object GeminiRetry {
    /** Statuses worth retrying: rate limit and the server being busy or briefly broken. */
    val BUSY = setOf(429, 500, 502, 503, 504)
    /** Waits before each retry in the app (Amin is waiting on screen): 3 retries. */
    val APP_DELAYS_MS = listOf(2_000L, 4_000L, 8_000L)

    private val SKIP = Regex("(image|tts|audio|live|embed|vision|aqa|learnlm|robotics|computer|native)", RegexOption.IGNORE_CASE)
    private fun stable(m: String) = !m.contains("preview") && !m.contains("exp") && !m.contains("latest") && !SKIP.containsMatchIn(m)

    /** 0 = Pro (or anything else), 1 = Flash, 2 = Flash-Lite. Fallbacks only go to a lighter tier. */
    fun tier(model: String): Int = when {
        model.contains("flash-lite") -> 2
        model.contains("flash") -> 1
        else -> 0
    }

    /** Models to try in order: the chosen one, then the newest stable Flash and Flash-Lite that are lighter. */
    fun chain(model: String, models: List<String>): List<String> {
        val names = models.map { it.removePrefix("models/") }.filter { it.startsWith("gemini") && stable(it) }
        val flash = names.filter { tier(it) == 1 }.sortedWith(newestFirst).firstOrNull()
        val lite = names.filter { tier(it) == 2 }.sortedWith(newestFirst).firstOrNull()
        val t = tier(model)
        return (listOf(model) + listOfNotNull(flash?.takeIf { t < 1 }, lite?.takeIf { t < 2 })).distinct()
    }

    data class Result<T>(val value: T, val model: String, val switches: List<String>)

    /**
     * Calls [call] with [first]; on a busy status retries after each delay, then tries each model from
     * [fallbacks] (asked only when needed) the same way. [statusOf] gives the HTTP status of a failure (null when
     * it is not an HTTP failure). [canRetry] false (text already shown, or "Berhenti" pressed) stops retrying.
     * Other errors are thrown at once; when every model stays busy, the last error is thrown.
     */
    fun <T> run(
        first: String, fallbacks: () -> List<String>, delays: List<Long>, sleep: (Long) -> Unit,
        statusOf: (Throwable) -> Int?, canRetry: () -> Boolean = { true }, call: (String) -> T,
    ): Result<T> {
        val models = mutableListOf(first)
        val switches = mutableListOf<String>()
        var last: Throwable? = null
        var i = 0
        while (i < models.size) {
            val m = models[i]
            var attempt = 0
            while (true) {
                try {
                    return Result(call(m), m, switches)
                } catch (e: Throwable) {
                    val s = statusOf(e)
                    if (s == null || s !in BUSY || !canRetry()) throw e
                    last = e
                    if (attempt < delays.size) { sleep(delays[attempt]); attempt++; continue }
                    switches += "$m sibuk (HTTP $s)"
                    break
                }
            }
            if (i == 0) models += try { fallbacks().filter { it !in models } } catch (e: Exception) { emptyList() }
            i++
        }
        throw last ?: IllegalStateException("no model")
    }

    /**
     * Quick chat (Phase 7.6): the least "thinking" the model allows, so the first words come sooner.
     * Gemini 3 and newer: thinkingLevel "low". Gemini 2.5 Flash / Flash-Lite: no thinking. 2.5 Pro: the minimum (128).
     * Older or unknown models: null (the request is left as it is). Mod Fikir dalam never uses this.
     */
    fun quickThinking(model: String): JSONObject? {
        val m = model.removePrefix("models/")
        val v = versionOf(m)
        val major = v.getOrElse(0) { 0 }
        val minor = v.getOrElse(1) { 0 }
        return when {
            !m.startsWith("gemini") -> null
            major >= 3 -> JSONObject().put("thinkingLevel", "low")
            major == 2 && minor >= 5 && m.contains("flash") -> JSONObject().put("thinkingBudget", 0)
            major == 2 && minor >= 5 && m.contains("pro") -> JSONObject().put("thinkingBudget", 128)
            else -> null
        }
    }

    /** The same Gemini request with [quickThinking] added to generationConfig (unchanged when null). */
    fun quick(call: HttpCall, model: String): HttpCall {
        val t = quickThinking(model) ?: return call
        val body = JSONObject(call.body ?: return call)
        val gc = body.optJSONObject("generationConfig") ?: JSONObject()
        gc.put("thinkingConfig", t)
        body.put("generationConfig", gc)
        return call.copy(body = body.toString())
    }

    /** A 400 that complains about the thinking settings: try again without them. */
    fun thinkingRejected(status: Int, text: String): Boolean = status == 400 && text.lowercase().contains("thinking")

    /** Plain-Malay note for the chat when a lighter model answered. */
    fun note(switches: List<String>, used: String): String =
        if (switches.isEmpty()) "" else "Gemini ${switches.joinToString(", ")}, jadi jawapan ini guna $used."
}

/* ---------- Gemini (Google AI Studio API) ---------- */

object GeminiSpec : ProviderSpec {
    override val id = "gemini"
    override val label = "Gemini"
    override val fallbackChat = ""
    override val fallbackCoding = ""
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"

    // The key goes in a header, never in the URL (so it cannot end up in logs).
    private fun headers(key: String) = mapOf("x-goog-api-key" to key, "content-type" to "application/json")

    override val reads = setOf("image", "pdf", "video", "audio")

    override fun generate(key: String, model: String, system: String, prompt: String, maxTokens: Int, stream: Boolean, parts: List<Part>): HttpCall {
        val m = model.removePrefix("models/")
        val url = if (stream) "$BASE/models/$m:streamGenerateContent?alt=sse" else "$BASE/models/$m:generateContent"
        val body = JSONObject().apply {
            if (system.isNotBlank()) put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            val ps = JSONArray()
            for (a in parts) ps.put(JSONObject().put("inline_data", JSONObject().put("mime_type", a.mime).put("data", a.data)))
            ps.put(JSONObject().put("text", prompt))
            put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", ps)))
            put("generationConfig", JSONObject().put("maxOutputTokens", maxTokens.coerceIn(16, 65_536)))
        }
        return HttpCall("POST", url, headers(key), body.toString())
    }

    private fun textOf(o: JSONObject): String {
        val parts = o.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
        return (0 until parts.length()).mapNotNull { parts.optJSONObject(it) }
            .filter { !it.optBoolean("thought", false) } // skip hidden "thinking" parts
            .joinToString("") { it.optString("text") }
    }

    override fun streamText(line: String): String? {
        val o = dataOf(line) ?: return ""
        return textOf(o)
    }

    override fun streamError(line: String): AiError? {
        val o = dataOf(line) ?: return null
        val e = o.optJSONObject("error") ?: return null
        return error(e.optInt("code", 500), o.toString())
    }

    override fun completeText(body: String): String = textOf(JSONObject(body))

    override fun listModels(key: String) = HttpCall("GET", "$BASE/models?pageSize=1000", headers(key), null)

    override fun parseModels(body: String): List<String> {
        val a = JSONObject(body).optJSONArray("models") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .filter { m ->
                val methods = m.optJSONArray("supportedGenerationMethods")
                methods == null || (0 until methods.length()).any { methods.optString(it) == "generateContent" }
            }
            .map { it.optString("name").removePrefix("models/") }
            .filter { it.startsWith("gemini") }
    }

    private val SKIP = Regex("(image|tts|audio|live|embed|vision|aqa|learnlm|robotics|computer|native)", RegexOption.IGNORE_CASE)

    /** Newest stable Flash-Lite model: the fastest, used when Flash is too slow. */
    fun pickLite(models: List<String>): String? {
        val lite = models.filter { it.contains("flash-lite") && !SKIP.containsMatchIn(it) }
        return lite.filter { !it.contains("preview") && !it.contains("exp") }.sortedWith(newestFirst).firstOrNull()
            ?: lite.sortedWith(newestFirst).firstOrNull()
    }

    /** Newest stable "flash" model (not lite) for both roles: flash models are the ones usually on the free tier. */
    override fun pickDefault(models: List<String>, role: String): String? {
        val usable = models.filter { !SKIP.containsMatchIn(it) }
        val stable = usable.filter { !it.contains("preview") && !it.contains("exp") && !it.contains("latest") }
        fun best(list: List<String>) =
            list.filter { it.contains("flash") && !it.contains("lite") }.sortedWith(newestFirst).firstOrNull()
                ?: list.filter { it.contains("flash") }.sortedWith(newestFirst).firstOrNull()
        return best(stable) ?: best(usable) ?: usable.sortedWith(newestFirst).firstOrNull()
    }

    override fun error(status: Int, body: String): AiError = geminiError(status, body).copy(detail = rawDetail(status, body))

    private fun geminiError(status: Int, body: String): AiError {
        val msg = apiMessage(body)
        val m = (msg + body).lowercase()
        return when {
            m.contains("api key not valid") || m.contains("api_key_invalid") ->
                AiError("Gemini: key salah. Salin semula key dari aistudio.google.com.", status, false)
            status in GeminiRetry.BUSY && status != 429 ->
                AiError("Gemini: sedang sibuk (permintaan tinggi, HTTP $status). Cuba sebentar lagi.", status, true)
            status == 429 || m.contains("resource_exhausted") || m.contains("quota") ->
                AiError("Gemini: kuota habis (tier percuma ada had sehari). Cuba lagi esok atau guna penyedia lain.", 429, true)
            m.contains("location") && m.contains("not supported") ->
                AiError("Gemini: tak tersedia di lokasi ini.", status, false)
            status == 403 && (m.contains("has not been used") || m.contains("disabled") || m.contains("service_disabled")) ->
                AiError("Gemini: API belum dihidupkan untuk projek key ini. Buat key baharu di aistudio.google.com.", status, false)
            else -> genericError(label, status, msg)
        }
    }

    override fun usage(o: JSONObject): IntArray? = o.optJSONObject("usageMetadata")?.let {
        intArrayOf(it.optInt("promptTokenCount", -1), it.optInt("candidatesTokenCount", 0) + it.optInt("thoughtsTokenCount", 0))
    }

    // Google Search grounding: the answer comes with the web pages it used.
    override fun searchCall(key: String, model: String, system: String, prompt: String, maxTokens: Int): HttpCall {
        val g = generate(key, model, system, prompt, maxTokens, false)
        val body = JSONObject(g.body!!).put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        return g.copy(body = body.toString())
    }

    override fun parseSearch(body: String): Pair<String, List<Pair<String, String>>> {
        val o = JSONObject(body)
        val chunks = o.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")
        val src = (0 until (chunks?.length() ?: 0)).mapNotNull { i -> chunks!!.optJSONObject(i)?.optJSONObject("web")?.let { it.optString("title") to it.optString("uri") } }
        return textOf(o) to src.distinctBy { it.second }.take(8)
    }
}

/* ---------- Claude (Anthropic API) ---------- */

object ClaudeSpec : ProviderSpec {
    override val id = "claude"
    override val label = "Claude"
    override val fallbackChat = "claude-haiku-5-5"
    override val fallbackCoding = "claude-sonnet-5-5"
    private const val BASE = "https://api.anthropic.com/v1"

    private fun headers(key: String) = mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01", "content-type" to "application/json")

    override val reads = setOf("image", "pdf")

    override fun generate(key: String, model: String, system: String, prompt: String, maxTokens: Int, stream: Boolean, parts: List<Part>): HttpCall {
        val body = JSONObject().apply {
            put("model", model)
            put("max_tokens", maxTokens.coerceIn(16, 32_000))
            if (stream) put("stream", true)
            if (system.isNotBlank()) put("system", JSONArray().put(JSONObject().apply {
                put("type", "text"); put("text", system); put("cache_control", JSONObject().put("type", "ephemeral"))
            }))
            val content: Any = if (parts.isEmpty()) prompt else JSONArray().apply {
                for (a in parts) put(JSONObject()
                    .put("type", if (a.kind == "pdf") "document" else "image")
                    .put("source", JSONObject().put("type", "base64").put("media_type", a.mime).put("data", a.data)))
                put(JSONObject().put("type", "text").put("text", prompt))
            }
            put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        }
        return HttpCall("POST", "$BASE/messages", headers(key), body.toString())
    }

    override fun streamText(line: String): String? {
        val o = dataOf(line) ?: return ""
        return when (o.optString("type")) {
            "content_block_delta" -> o.optJSONObject("delta")?.takeIf { it.optString("type") == "text_delta" }?.optString("text") ?: ""
            "message_stop" -> null
            else -> ""
        }
    }

    override fun streamError(line: String): AiError? {
        val o = dataOf(line) ?: return null
        if (o.optString("type") != "error") return null
        val m = o.optJSONObject("error")?.optString("message").orEmpty()
        return AiError("Claude: ${if (m.contains("overload", true)) "pelayan sibuk sekarang" else m.take(120)}.", 529, true)
    }

    override fun completeText(body: String): String {
        val parts = JSONObject(body).optJSONArray("content") ?: return ""
        return (0 until parts.length()).mapNotNull { parts.optJSONObject(it) }.filter { it.optString("type") == "text" }.joinToString("") { it.optString("text") }
    }

    override fun listModels(key: String) = HttpCall("GET", "$BASE/models?limit=100", headers(key), null)

    override fun parseModels(body: String): List<String> {
        val a = JSONObject(body).optJSONArray("data") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("id") }.filter { it.startsWith("claude") }
    }

    /** Chat: newest Haiku (cheap, fast). Coding: newest Sonnet. */
    override fun pickDefault(models: List<String>, role: String): String? {
        val family = if (role == "coding") "sonnet" else "haiku"
        return models.filter { it.contains(family) }.sortedWith(newestFirst).firstOrNull()
            ?: models.sortedWith(newestFirst).firstOrNull()
    }

    override fun error(status: Int, body: String): AiError = claudeError(status, body).copy(detail = rawDetail(status, body))

    private fun claudeError(status: Int, body: String): AiError {
        val msg = apiMessage(body)
        val m = msg.lowercase()
        return when {
            m.contains("credit") || m.contains("billing") || m.contains("balance") ->
                AiError("Claude: kredit API habis. Tambah kredit di console.anthropic.com > Billing.", status, true)
            status == 529 || m.contains("overload") -> AiError("Claude: pelayan sibuk sekarang.", status, true)
            else -> genericError(label, status, msg)
        }
    }

    override fun usage(o: JSONObject): IntArray? = when (o.optString("type")) {
        "message_start" -> o.optJSONObject("message")?.optJSONObject("usage")?.let { intArrayOf(it.optInt("input_tokens", -1), it.optInt("output_tokens", 0)) }
        "message_delta" -> o.optJSONObject("usage")?.let { intArrayOf(-1, it.optInt("output_tokens", 0)) }
        else -> o.optJSONObject("usage")?.let { intArrayOf(it.optInt("input_tokens", -1), it.optInt("output_tokens", 0)) }
    }

    // Claude's own web search tool; citations on the text blocks become the sources.
    override fun searchCall(key: String, model: String, system: String, prompt: String, maxTokens: Int): HttpCall {
        val g = generate(key, model, system, prompt, maxTokens, false)
        val body = JSONObject(g.body!!).put("tools", JSONArray().put(JSONObject().put("type", "web_search_20250305").put("name", "web_search").put("max_uses", 3)))
        return g.copy(body = body.toString())
    }

    override fun parseSearch(body: String): Pair<String, List<Pair<String, String>>> {
        val a = JSONObject(body).optJSONArray("content") ?: return "" to emptyList()
        val text = StringBuilder()
        val src = mutableListOf<Pair<String, String>>()
        for (i in 0 until a.length()) {
            val b = a.optJSONObject(i) ?: continue
            if (b.optString("type") == "text") {
                text.append(b.optString("text"))
                val c = b.optJSONArray("citations")
                for (j in 0 until (c?.length() ?: 0)) c!!.optJSONObject(j)?.let { src += it.optString("title") to it.optString("url") }
            }
        }
        return text.toString().trim() to src.filter { it.second.isNotBlank() }.distinctBy { it.second }.take(8)
    }
}

/* ---------- OpenAI (OpenAI API) ---------- */

/** OpenAI and any "OpenAI-compatible" service share this code (Phase 7.5); only the address differs. */
open class OpenAiLike(override val id: String, override val label: String) : ProviderSpec {
    override val fallbackChat = ""
    override val fallbackCoding = ""
    open val base: String get() = "https://api.openai.com/v1"
    private val BASE get() = base

    private fun headers(key: String) = mapOf("authorization" to "Bearer $key", "content-type" to "application/json")

    override val reads = setOf("image", "pdf")

    override fun generate(key: String, model: String, system: String, prompt: String, maxTokens: Int, stream: Boolean, parts: List<Part>): HttpCall {
        val body = JSONObject().apply {
            put("model", model)
            val msgs = JSONArray()
            if (system.isNotBlank()) msgs.put(JSONObject().put("role", "system").put("content", system))
            val content: Any = if (parts.isEmpty()) prompt else JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", prompt))
                for (a in parts) {
                    val url = "data:${a.mime};base64,${a.data}"
                    if (a.kind == "pdf") put(JSONObject().put("type", "file").put("file", JSONObject().put("filename", a.name.ifBlank { "fail.pdf" }).put("file_data", url)))
                    else put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url)))
                }
            }
            msgs.put(JSONObject().put("role", "user").put("content", content))
            put("messages", msgs)
            put("max_completion_tokens", maxTokens.coerceIn(16, 64_000))
            if (stream) { put("stream", true); put("stream_options", JSONObject().put("include_usage", true)) }
        }
        return HttpCall("POST", "$BASE/chat/completions", headers(key), body.toString())
    }

    override fun streamText(line: String): String? {
        val t = line.trim()
        if (t == "data: [DONE]" || t == "data:[DONE]") return null
        val o = dataOf(line) ?: return ""
        return o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")?.optString("content", "") ?: ""
    }

    override fun streamError(line: String): AiError? {
        val o = dataOf(line) ?: return null
        if (!o.has("error")) return null
        return error(500, o.toString())
    }

    override fun completeText(body: String): String =
        JSONObject(body).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content", "") ?: ""

    override fun listModels(key: String) = HttpCall("GET", "$BASE/models", headers(key), null)

    override fun parseModels(body: String): List<String> {
        val a = JSONObject(body).optJSONArray("data") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("id") }
    }

    private val SKIP = Regex("(audio|realtime|search|transcribe|tts|image|embedding|moderation|instruct|vision|codex)", RegexOption.IGNORE_CASE)
    private val DATED = Regex("-\\d{4}-\\d{2}-\\d{2}$")

    /** Chat: newest "gpt-…-mini". Coding: newest full "gpt-…". Dated snapshots and special-purpose models are skipped. */
    override fun pickDefault(models: List<String>, role: String): String? {
        val usable = models.filter { it.startsWith("gpt-") && !SKIP.containsMatchIn(it) && !DATED.containsMatchIn(it) }
        val mini = usable.filter { Regex("^gpt-[\\d.]+-mini$").matches(it) }
        val full = usable.filter { Regex("^gpt-[\\d.]+$").matches(it) }
        val pick = if (role == "coding") full.ifEmpty { usable } else mini.ifEmpty { usable }
        return pick.sortedWith(newestFirst).firstOrNull()
    }

    override fun error(status: Int, body: String): AiError = openAiError(status, body).copy(detail = rawDetail(status, body))

    override fun usage(o: JSONObject): IntArray? = o.optJSONObject("usage")?.let {
        intArrayOf(it.optInt("prompt_tokens", it.optInt("input_tokens", -1)), it.optInt("completion_tokens", it.optInt("output_tokens", 0)))
    }

    // OpenAI's web search runs through the Responses API; url citations become the sources.
    override fun searchCall(key: String, model: String, system: String, prompt: String, maxTokens: Int): HttpCall? {
        if (id != "openai") return null
        val body = JSONObject().put("model", model).put("instructions", system).put("input", prompt)
            .put("max_output_tokens", maxTokens.coerceIn(16, 64_000)).put("tools", JSONArray().put(JSONObject().put("type", "web_search")))
        return HttpCall("POST", "$BASE/responses", headers(key), body.toString())
    }

    override fun parseSearch(body: String): Pair<String, List<Pair<String, String>>> {
        val out = JSONObject(body).optJSONArray("output") ?: return "" to emptyList()
        val text = StringBuilder()
        val src = mutableListOf<Pair<String, String>>()
        for (i in 0 until out.length()) {
            val item = out.optJSONObject(i) ?: continue
            if (item.optString("type") != "message") continue
            val c = item.optJSONArray("content") ?: continue
            for (j in 0 until c.length()) {
                val part = c.optJSONObject(j) ?: continue
                if (part.optString("type") != "output_text") continue
                text.append(part.optString("text"))
                val ann = part.optJSONArray("annotations")
                for (k in 0 until (ann?.length() ?: 0)) ann!!.optJSONObject(k)?.takeIf { it.optString("type") == "url_citation" }?.let { src += it.optString("title") to it.optString("url") }
            }
        }
        return text.toString().trim() to src.distinctBy { it.second }.take(8)
    }

    private fun openAiError(status: Int, body: String): AiError {
        val msg = apiMessage(body)
        val m = (msg + body).lowercase()
        return when {
            m.contains("insufficient_quota") || m.contains("exceeded your current quota") ->
                AiError("OpenAI: kredit atau kuota habis. Tambah kredit di platform.openai.com > Billing.", 429, true)
            m.contains("invalid_api_key") || m.contains("incorrect api key") ->
                AiError("OpenAI: key salah. Salin semula key dari platform.openai.com.", 401, false)
            else -> genericError(label, status, msg)
        }
    }
}

object OpenAiSpec : OpenAiLike("openai", "OpenAI")

/**
 * Phase 7.5: any service that speaks the OpenAI chat API (address, key and model set by Amin).
 * The address is read from settings before each request (AiRouter.config).
 */
object CompatSpec : OpenAiLike("serasi", "Serasi OpenAI") {
    @Volatile var url: String = ""
    override val base: String get() = url.trim().trimEnd('/')
    override val reads = setOf("image")
    override fun pickDefault(models: List<String>, role: String): String? = models.firstOrNull()
}

/* ---------- settings, usage and fallback order ---------- */

data class ProviderConfig(
    val on: Boolean, val chatModel: String, val codingModel: String, val cap: Int, val personal: Boolean,
    // Phase 7.5: Amin's own prices (RM per 1 million tokens) and monthly limit in RM (0 = none).
    val priceIn: Double = 0.0, val priceOut: Double = 0.0, val monthlyRM: Double = 0.0, val baseUrl: String = "",
) {
    // "fikir" (Mod Fikir dalam) uses the stronger model chosen for coding.
    fun model(role: String) = if (role == "coding" || role == "fikir") codingModel else chatModel
}

data class AiConfig(
    val enabled: Boolean,
    val roles: Map<String, String>,
    val order: List<String>,
    val providers: Map<String, ProviderConfig>,
) {
    /**
     * Providers to try for a role, in order: the one chosen for the role first, then the fallback order.
     * Only providers that are switched on, have a key, are under their own daily cap, and (for data read from
     * other apps) allow personal notifications.
     */
    fun chain(role: String, personal: Boolean, hasKey: (String) -> Boolean, used: (String) -> Int): List<String> =
        chainPrefer(role, personal, null, hasKey, used)

    /**
     * isDown (Phase 7.6): providers that failed in the last minutes. In Auto they go to the end of the line, so
     * Asbab does not wait on them first; a provider Amin picked himself is always asked first.
     */
    fun chainPrefer(role: String, personal: Boolean, prefer: String?, hasKey: (String) -> Boolean, used: (String) -> Int, isDown: (String) -> Boolean = { false }): List<String> {
        if (!enabled) return emptyList()
        // A chat room can pick its own provider (Phase 5.2); "auto" or null = the role's provider.
        val chosen = prefer?.takeIf { Providers.byId(it) != null }
        val first = chosen ?: roles[role]
        val ids = (listOfNotNull(first) + order + Providers.IDS).distinct()
        val ok = ids.filter { id ->
            val p = providers[id] ?: return@filter false
            Providers.byId(id) != null && p.on && hasKey(id) && used(id) < p.cap && (!personal || p.personal)
        }
        val head = ok.filter { it == chosen }
        val rest = ok.filter { it != chosen }
        return head + rest.filter { !isDown(it) } + rest.filter { isDown(it) }
    }

    /**
     * Same chain, but only providers that can read every attachment (Phase 6.2). switchedFrom = the provider that
     * would have answered but cannot read the attachments, so Asbab can say which one it used instead.
     */
    fun chainFor(role: String, prefer: String?, parts: List<Part>, hasKey: (String) -> Boolean, used: (String) -> Int, isDown: (String) -> Boolean = { false }): Pair<List<String>, String?> {
        val all = chainPrefer(role, false, prefer, hasKey, used, isDown)
        if (parts.isEmpty()) return all to null
        val ok = all.filter { Providers.byId(it)?.supports(parts) == true }
        val first = all.firstOrNull()
        return ok to (if (first != null && first != ok.firstOrNull()) first else null)
    }

    /** Everything that could ever be used, ignoring today's usage (for "is a second brain connected?"). */
    fun anyReady(hasKey: (String) -> Boolean) = enabled && providers.any { (id, p) -> p.on && hasKey(id) }

    fun totalCap(hasKey: (String) -> Boolean) = providers.filter { (id, p) -> p.on && hasKey(id) }.values.sumOf { it.cap }

    companion object {
        val DEFAULT_ORDER = listOf("gemini", "claude", "openai")

        /**
         * Reads settings.ai (same shape as app/www/ai.js). Older settings without "ai" are migrated:
         * Claude keeps the model names and daily cap Amin set before.
         */
        fun from(settings: JSONObject?): AiConfig {
            val s = settings ?: JSONObject()
            val ai = s.optJSONObject("ai") ?: JSONObject()
            val legacyCap = s.optInt("aiDailyCap", 60)
            val provs = ai.optJSONObject("providers") ?: JSONObject()
            val map = Providers.ALL.associate { spec ->
                val o = provs.optJSONObject(spec.id) ?: JSONObject()
                val legacyChat = if (spec.id == "claude") s.optString("modelLight") else ""
                val legacyCoding = if (spec.id == "claude") s.optString("modelHeavy") else ""
                spec.id to ProviderConfig(
                    on = o.optBoolean("on", spec.id != "serasi"), // the OpenAI-compatible card starts off
                    chatModel = o.optString("chatModel").ifBlank { legacyChat.ifBlank { spec.fallbackChat } },
                    codingModel = o.optString("codingModel").ifBlank { legacyCoding.ifBlank { spec.fallbackCoding } },
                    cap = o.optInt("cap", if (spec.id == "gemini") 20 else legacyCap).coerceIn(0, 10_000),
                    personal = o.optBoolean("personal", false),
                    priceIn = o.optDouble("hargaMasuk", 0.0).takeIf { it.isFinite() && it >= 0 } ?: 0.0,
                    priceOut = o.optDouble("hargaKeluar", 0.0).takeIf { it.isFinite() && it >= 0 } ?: 0.0,
                    monthlyRM = o.optDouble("hadBulananRM", 0.0).takeIf { it.isFinite() && it >= 0 } ?: 0.0,
                    baseUrl = o.optString("baseUrl"),
                )
            }
            val rolesObj = ai.optJSONObject("roles")
            val roles = mapOf(
                "chat" to (rolesObj?.optString("chat")?.takeIf { Providers.byId(it) != null } ?: "gemini"),
                "coding" to (rolesObj?.optString("coding")?.takeIf { Providers.byId(it) != null } ?: "gemini"),
            )
            val orderArr = ai.optJSONArray("order")
            val order = ((if (orderArr != null) (0 until orderArr.length()).map { orderArr.optString(it) } else emptyList()) + DEFAULT_ORDER)
                .filter { Providers.byId(it) != null }.distinct()
            return AiConfig(s.optBoolean("aiEnabled", true), roles, order, map)
        }
    }
}

/** Daily usage record "usage:<date>": {"count": total, "by": {"gemini": 3, ...}}. */
object AiUsage {
    fun parse(raw: String?): Pair<Int, Map<String, Int>> = try {
        val o = JSONObject(raw ?: "{}")
        val by = o.optJSONObject("by")
        o.optInt("count", 0) to (by?.keys()?.asSequence()?.associateWith { by.optInt(it) } ?: emptyMap())
    } catch (e: Exception) {
        0 to emptyMap()
    }

    fun bump(raw: String?, provider: String): String {
        val o = try { JSONObject(raw ?: "{}") } catch (e: Exception) { JSONObject() }
        val by = o.optJSONObject("by") ?: JSONObject()
        by.put(provider, by.optInt(provider, 0) + 1)
        o.put("by", by)
        o.put("count", o.optInt("count", 0) + 1)
        return o.toString()
    }
}


/* ---------- Phase 7.6: fast normal chat and provider health ---------- */

/**
 * Ways to ask a model for its fastest answer in normal chat, best first. Each is a JSON patch for the request
 * body. When the provider refuses one (HTTP 400 about thinking/reasoning), the next one is tried, then none.
 * Mod Fikir dalam never uses these.
 */
object Quick {
    private val GPT = Regex("^gpt-(\\d+)(?:\\.(\\d+))?(-mini|-nano)?$")
    private val O_SERIES = Regex("^o\\d+(-mini|-pro)?$")

    /** OpenAI reasoning models think at "medium" by default, which can take half a minute before the first word. */
    fun openAiEffort(model: String): List<String> {
        GPT.matchEntire(model)?.let { m ->
            val major = m.groupValues[1].toInt()
            val minor = m.groupValues[2].ifBlank { "0" }.toInt()
            return when {
                major < 5 -> emptyList()                  // gpt-4.x: no reasoning at all
                major == 5 && minor == 0 -> listOf("minimal", "low")
                else -> listOf("none", "minimal", "low")  // newer: "none" where offered
            }
        }
        return if (O_SERIES.matches(model)) listOf("low") else emptyList()
    }

    fun options(providerId: String, model: String): List<JSONObject> = when (providerId) {
        "gemini" -> listOfNotNull(GeminiRetry.quickThinking(model)?.let { JSONObject().put("generationConfig", JSONObject().put("thinkingConfig", it)) })
        "openai" -> openAiEffort(model.removePrefix("models/")).map { JSONObject().put("reasoning_effort", it) }
        else -> emptyList()
    }

    /** The request with [patch] merged in (objects one level deep, e.g. generationConfig). */
    fun apply(call: HttpCall, patch: JSONObject?): HttpCall {
        if (patch == null || call.body == null) return call
        val body = JSONObject(call.body)
        for (k in patch.keys()) {
            val v = patch.get(k)
            val cur = body.optJSONObject(k)
            if (v is JSONObject && cur != null) { for (k2 in v.keys()) cur.put(k2, v.get(k2)) } else body.put(k, v)
        }
        return call.copy(body = body.toString())
    }

    fun rejected(status: Int, text: String): Boolean {
        val t = text.lowercase()
        return status == 400 && (t.contains("thinking") || t.contains("reasoning"))
    }
}

/**
 * Provider health (Phase 7.6): a provider that failed in the last [DOWN_MS] is "down" (red light) until it
 * answers again. Stored as JSON {"openai":{"ok":false,"at":123,"sebab":".."}}.
 */
object Health {
    const val DOWN_MS = 10 * 60_000L

    fun mark(raw: String?, id: String, ok: Boolean, now: Long, why: String = ""): String {
        val o = try { JSONObject(raw ?: "{}") } catch (e: Exception) { JSONObject() }
        o.put(id, JSONObject().put("ok", ok).put("at", now).put("sebab", why.take(200)))
        return o.toString()
    }

    fun isDown(raw: String?, id: String, now: Long): Boolean {
        val e = try { JSONObject(raw ?: "{}").optJSONObject(id) } catch (ex: Exception) { null } ?: return false
        return !e.optBoolean("ok", true) && now - e.optLong("at", 0) < DOWN_MS
    }
}
