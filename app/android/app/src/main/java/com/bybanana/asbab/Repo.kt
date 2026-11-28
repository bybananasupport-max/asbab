package com.bybanana.asbab

import android.content.Context
import com.bybanana.asbab.core.AiUsage
import com.bybanana.asbab.core.Ingested
import com.bybanana.asbab.core.Jakim
import com.bybanana.asbab.core.NewNote
import com.bybanana.asbab.core.MALAYSIA
import com.bybanana.asbab.core.Note
import com.bybanana.asbab.core.PrayerDay
import com.bybanana.asbab.core.Settings
import com.bybanana.asbab.core.parseNotes
import com.bybanana.asbab.core.parseSolatMarks
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.ZonedDateTime

/** Typed access to the records the reminders need. */
class Repo(context: Context) {
    val db = AsbabDb.get(context)

    fun settings() = Settings.fromJson(db.get("settings"))
    fun notes(): List<Note> = parseNotes(db.get("notes"))
    fun solatDone(date: String) = parseSolatMarks(db.get("solat:$date"))
    fun sentKeys(): Set<String> = db.keys("sent:").map { it.removePrefix("sent:") }.toSet()
    fun markSent(key: String) = db.put("sent:$key", System.currentTimeMillis().toString())
    fun proactiveCount(date: String) = db.get("proactive:$date")?.toIntOrNull() ?: 0
    fun bumpProactive(date: String) = db.update("proactive:$date") { ((it?.toIntOrNull() ?: 0) + 1).toString() }

    fun downSites(): List<String> = try {
        val a = JSONArray(db.get("projects") ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }
            .filter { it.optString("status") == "down" && !it.optBoolean("archived") }
            .map { it.optString("name") }
    } catch (e: Exception) {
        emptyList()
    }

    /** Marks a prayer as done (same format as the web UI: waktu -> timestamp). */
    fun markSolat(date: String, waktu: String) = db.update("solat:$date") { raw ->
        val o = try { JSONObject(raw ?: "{}") } catch (e: Exception) { JSONObject() }
        o.put(waktu, System.currentTimeMillis()).toString()
    }

    /** Adds a message that Asbab starts itself to the pinned main room "Asbab", and marks it unread. */
    /** Phase 7.4: extra = more fields on the message (e.g. the Tangkap card); returns the message id. */
    fun addProactiveMessage(text: String, roomId: String = "utama", roomName: String = "Asbab", extra: JSONObject? = null): String {
        val now = System.currentTimeMillis()
        val msgId = java.lang.Long.toString(now, 36) + (100..999).random()
        db.update("msgs:$roomId") { raw ->
            val list = try { JSONArray(raw ?: "[]") } catch (e: Exception) { JSONArray() }
            list.put(JSONObject().apply {
                put("id", msgId)
                put("ts", now)
                put("role", "asbab")
                put("text", text)
                put("ai", false)
                put("proactive", true)
                extra?.let { e -> for (k in e.keys()) put(k, e.get(k)) }
            })
            // Keep the last 500 messages, like the web version.
            val start = maxOf(0, list.length() - 500)
            JSONArray((start until list.length()).map { list.get(it) }).toString()
        }
        db.update("rooms") { raw ->
            val rooms = try { JSONArray(raw ?: "[]") } catch (e: Exception) { JSONArray() }
            var found = false
            for (i in 0 until rooms.length()) {
                val r = rooms.optJSONObject(i) ?: continue
                if (r.optString("id") == roomId) {
                    r.put("unread", r.optInt("unread", 0) + 1)
                    r.put("updatedAt", now)
                    found = true
                }
            }
            if (!found) {
                val main = JSONObject().apply {
                    put("id", roomId); put("name", roomName); put("pinned", roomId == "utama"); put("scene", "kampung")
                    put("createdAt", now); put("updatedAt", now); put("unread", 1)
                }
                val out = JSONArray().put(main)
                for (i in 0 until rooms.length()) out.put(rooms.get(i))
                return@update out.toString()
            }
            rooms.toString()
        }
        return msgId
    }

    /** Phase 7.4: changes one stored message (e.g. marks a Tangkap card as saved). */
    fun updateMessage(roomId: String, msgId: String, change: (JSONObject) -> Unit): JSONObject? {
        var found: JSONObject? = null
        db.update("msgs:$roomId") { raw ->
            val list = try { JSONArray(raw ?: "[]") } catch (e: Exception) { JSONArray() }
            for (i in 0 until list.length()) {
                val m = list.optJSONObject(i) ?: continue
                if (m.optString("id") == msgId) { change(m); found = m }
            }
            list.toString()
        }
        return found
    }

    fun prayer(zone: String, date: String): PrayerDay? = PrayerDay.fromJson(db.get("prayer:$zone:$date"))

    /**
     * Prayer times for one day: from the database, or fetched from JAKIM (a week at a time) and cached.
     * Network work: never call on the main thread.
     */
    fun prayerOrFetch(zone: String, date: String): PrayerDay? {
        prayer(zone, date)?.let { return it }
        for (period in listOf("week", "month")) {
            val days = fetchJakim(zone, period)
            for (d in days) db.put("prayer:$zone:${d.date}", d.toJson().toString())
            days.firstOrNull { it.date == date }?.let { return it }
        }
        return null
    }

    private fun fetchJakim(zone: String, period: String): List<PrayerDay> = try {
        val c = URL(Jakim.url(zone, period)).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("Accept", "application/json")
        try {
            if (c.responseCode in 200..299) Jakim.parse(c.inputStream.bufferedReader().readText()) else emptyList()
        } finally {
            c.disconnect()
        }
    } catch (e: Exception) {
        emptyList()
    }

    /* ---------- Phase 3: AI usage, pause, captured data ---------- */

    /** AI requests today, all providers together. */
    fun usageToday(): Int = AiUsage.parse(db.get("usage:${today()}")).first

    /** AI requests today for one provider (each provider has its own daily cap). */
    fun usageFor(provider: String): Int = AiUsage.parse(db.get("usage:${today()}")).second[provider] ?: 0

    fun bumpUsage(provider: String) = db.update("usage:${today()}") { raw -> AiUsage.bump(raw, provider) }

    /** "Jeda Asbab": when true, nothing is read from other apps. */
    var paused: Boolean
        get() = db.get("_paused") == "true"
        set(v) { db.put("_paused", if (v) "true" else "false") }

    fun ingested(): List<Ingested> = Ingested.listFromJson(db.get("ingest"))

    /** Stores one captured item (keeps the newest 1000). Returns false for a duplicate. */
    fun addIngested(item: Ingested): Boolean {
        var added = false
        db.update("ingest") { raw ->
            val list = Ingested.listFromJson(raw).toMutableList()
            val dup = list.any { it.src == item.src && it.app == item.app && it.title == item.title && it.text == item.text && item.ts - it.ts < 6 * 3600_000L }
            if (!dup) { list += item; added = true }
            Ingested.listToJson(list.takeLast(1000))
        }
        return added
    }

    fun markIngestedDone(ids: Set<String>) = db.update("ingest") { raw ->
        Ingested.listToJson(Ingested.listFromJson(raw).map { if (it.id in ids) it.copy(done = true) else it })
    }

    fun clearIngested() = db.del("ingest")

    /** Adds notes to Catatan in the web UI's format. */
    fun addNotes(items: List<NewNote>, source: String, text: String = "") {
        if (items.isEmpty()) return
        db.update("notes") { raw ->
            val list = try { JSONArray(raw ?: "[]") } catch (e: Exception) { JSONArray() }
            for (n in items) {
                val now = System.currentTimeMillis()
                list.put(JSONObject().apply {
                    put("id", java.lang.Long.toString(now, 36) + (10000..99999).random())
                    put("ts", now); put("source", source); put("kind", n.kind); put("title", n.title)
                    put("text", text.take(2000)); put("date", n.date); put("time", n.time)
                    n.amount?.let { put("amount", it) }
                })
            }
            list.toString()
        }
    }

    fun devlog(text: String) = db.update("devlog") { raw ->
        val list = try { JSONArray(raw ?: "[]") } catch (e: Exception) { JSONArray() }
        val out = JSONArray().put(JSONObject().apply { put("ts", System.currentTimeMillis()); put("text", text) })
        for (i in 0 until minOf(list.length(), 299)) out.put(list.get(i))
        out.toString()
    }

    /** Removes old "sent:" markers and old prayer days so the database stays small. */
    fun prune(now: ZonedDateTime) {
        val keepRaw = now.toInstant().toEpochMilli() - settings().retentionDays * 86_400_000L
        db.update("ingest") { raw -> Ingested.listToJson(Ingested.listFromJson(raw).filter { it.ts >= keepRaw }) }
        val keepFrom = now.withZoneSameInstant(MALAYSIA).toLocalDate().minusDays(3).toString()
        for (k in db.keys("sent:")) if (k.removePrefix("sent:").take(10) < keepFrom) db.del(k)
        for (k in db.keys("prayer:")) if (k.takeLast(10) < keepFrom) db.del(k)
        for (k in db.keys("proactive:")) if (k.takeLast(10) < keepFrom) db.del(k)
    }

    companion object {
        fun today(now: ZonedDateTime = ZonedDateTime.now(MALAYSIA)): String = now.withZoneSameInstant(MALAYSIA).toLocalDate().toString()
        fun tomorrow(now: ZonedDateTime = ZonedDateTime.now(MALAYSIA)): String = LocalDate.parse(today(now)).plusDays(1).toString()
    }
}
