package com.bybanana.asbab.core

import org.json.JSONArray
import kotlin.math.cos

/** Floating moon button: menu configuration and the real lunar phase. Pure Kotlin, unit tested. */
object Bubble {
    /** Every item the rail can show, in the default order (Tetapan > Butang Terapung can reorder/hide). */
    val ALL = listOf(
        "tutup", "suara", "chat", "hari", "project", "catatan", "pemisah", "projek", "cincin", "tetapan",
        "kamera", "lampu", "kunci",
    )
    val DEFAULT_ON = ALL.toSet()

    /**
     * Ordered list of items to show from the saved setting `bubbleItems`
     * ([{"id":"chat","on":true}, ...]). Unknown ids are ignored, missing ones are appended (on),
     * and "tutup" is always present so the rail can be closed.
     */
    fun items(raw: JSONArray?): List<String> {
        val seen = LinkedHashMap<String, Boolean>()
        if (raw != null) for (i in 0 until raw.length()) {
            val o = raw.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id in ALL && id !in seen) seen[id] = o.optBoolean("on", true)
        }
        for (id in ALL) if (id !in seen) seen[id] = id in DEFAULT_ON
        seen["tutup"] = true
        return seen.filterValues { it }.keys.toList()
    }

    /* ---------- Phase 7.4: shortcuts (same rules as app/www/shortcuts.js) ---------- */
    data class Shortcut(val jenis: String, val id: String, val label: String, val teks: String = "", val pkg: String = "", val projectId: String = "", val subjectId: String = "") {
        val key get() = "$jenis:$id"
    }
    const val MAX = 10
    val PAGES = linkedMapOf("chat" to "Chat", "hari" to "Hari Ini", "project" to "Project", "catatan" to "Catatan", "tetapan" to "Tetapan", "belanja" to "Belanja", "cari" to "Carian")
    val PHONE = linkedMapOf("suara" to "Arahan suara", "tangkap" to "Tangkap skrin", "kamera" to "Kamera", "lampu" to "Lampu suluh", "kunci" to "Kunci skrin", "rakam" to "Rakam suara")
    private val DEFAULT = listOf("telefon" to "suara", "halaman" to "chat", "halaman" to "hari", "halaman" to "project", "halaman" to "catatan", "telefon" to "tangkap", "telefon" to "kamera", "telefon" to "lampu", "telefon" to "kunci", "halaman" to "tetapan")
    private val JENIS = setOf("halaman", "project", "subjek", "telefon", "arahan", "app")
    private fun page(id: String) = Shortcut("halaman", id, PAGES[id]!!)
    private fun phone(id: String) = Shortcut("telefon", id, PHONE[id]!!)
    fun defaults() = DEFAULT.map { (j, id) -> if (j == "halaman") page(id) else phone(id) }

    /** Saved `bubbleItems` -> at most 10 valid, unique shortcuts. Old Phase 4 lists ([{id, on}]) are converted. */
    fun shortcuts(raw: JSONArray?): List<Shortcut> {
        if (raw == null || raw.length() == 0) return defaults()
        val objs = (0 until raw.length()).mapNotNull { raw.optJSONObject(it) }
        val out = LinkedHashMap<String, Shortcut>()
        val push = { s: Shortcut -> if (s.key !in out && out.size < MAX) out[s.key] = s }
        val old = objs.isNotEmpty() && objs.all { it.has("id") && !it.has("jenis") }
        if (old) {
            for (o in objs) {
                if (!o.optBoolean("on", true)) continue
                val id = o.optString("id")
                if (id in PAGES) push(page(id)) else if (id in PHONE) push(phone(id))
            }
            return if (out.isEmpty()) defaults() else out.values.toList()
        }
        for (o in objs) {
            val j = o.optString("jenis"); val id = o.optString("id").take(120)
            if (j !in JENIS || id.isBlank()) continue
            if (j == "halaman" && id !in PAGES) continue
            if (j == "telefon" && id !in PHONE) continue
            val label = o.optString("label").ifBlank { PAGES[id] ?: PHONE[id] ?: id }.take(40)
            push(Shortcut(j, id, label, o.optString("teks").take(200), o.optString("pkg").take(120), o.optString("projectId"), o.optString("subjectId")))
        }
        return out.values.toList()
    }

    /** Route inside Asbab for pages, projects and subjects (null for phone actions, phrases and apps). */
    fun route(s: Shortcut): String? = when (s.jenis) {
        "halaman" -> mapOf("chat" to "#/chat/utama", "hari" to "#/hari-ini", "project" to "#/project", "catatan" to "#/catatan", "tetapan" to "#/tetapan", "belanja" to "#/belanja", "cari" to "#/cari")[s.id]
        "project" -> "#/project/${s.id}"
        "subjek" -> "#/project/${s.projectId}/subjek/${s.subjectId}"
        else -> null
    }

    /** Which rail item matches the page Asbab last showed (e.g. "#/hari-ini" -> "hari"). */
    fun current(route: String?): String? {
        val page = route?.removePrefix("#/")?.substringBefore('/') ?: return null
        return mapOf("chat" to "chat", "hari-ini" to "hari", "project" to "project", "catatan" to "catatan", "tetapan" to "tetapan")[page]
    }

    /** Moon phase 0..1 (0 = new moon, 0.5 = full), same formula as app/www/scene.js. */
    fun moonPhase(epochMs: Long): Double {
        val synodic = 29.530588853
        val ref = 947182440000.0 / 86_400_000.0 // 2000-01-06 18:14 UTC, a known new moon
        val days = epochMs / 86_400_000.0 - ref
        return (((days % synodic) + synodic) % synodic) / synodic
    }

    /** Lit fraction of the disc (0 new .. 1 full). */
    fun illumination(phase: Double) = (1 - cos(2 * Math.PI * phase)) / 2

    /** Side of the screen to snap to after a drag: true = left edge. */
    fun snapLeft(centerX: Float, screenWidth: Int) = centerX < screenWidth / 2f

    /** Dragged into the bottom strip -> hide the button. */
    fun shouldHide(centerY: Float, screenHeight: Int, stripPx: Float) = centerY > screenHeight - stripPx

    /** Rail opens upward when the button sits in the lower half of the screen. */
    fun opensUp(centerY: Float, screenHeight: Int) = centerY > screenHeight / 2f
}
