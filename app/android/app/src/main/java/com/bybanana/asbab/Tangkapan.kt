package com.bybanana.asbab

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.bybanana.asbab.core.NewNote
import com.bybanana.asbab.core.Privacy
import com.bybanana.asbab.core.Tangkap
import org.json.JSONArray
import org.json.JSONObject

/**
 * Phase 7.4 "Tangkap" from the moon button.
 * - Tap: read the current screen now (accessibility text first; a screenshot read on the phone as fallback).
 * - Long press: keep reading for up to 30 seconds while Amin scrolls (red indicator with a timer), repeats removed.
 * Then Asbab looks for schedule, deadlines, spending and ideas, sends a card to the main chat with quotes and
 * ✓ Betul / ✕ Salah / ✎ Ubah, and shows a heads-up notification with Betul and Ubah.
 * Banking, e-wallet, password and OTP content is never read or kept; only the essence is saved.
 * The text goes to a second brain only when a provider allows personal data; otherwise the own brain works.
 */
@SuppressLint("StaticFieldLeak")
object Tangkapan {
    const val ACTION_BETUL = "com.bybanana.asbab.TANGKAP_BETUL"
    private val main = Handler(Looper.getMainLooper())
    private var indicator: TextView? = null
    private var running = false

    private fun reader(context: Context): ScreenReader? {
        val r = ScreenReader.instance
        if (r == null) {
            Toast.makeText(context, "Untuk Tangkap, hidupkan \"Asbab: baca teks skrin\" dalam Kebolehcapaian.", Toast.LENGTH_LONG).show()
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        return r
    }

    private fun appLabel(c: Context, pkg: String) = try { c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString() } catch (e: Exception) { pkg }

    /** One tap: read the screen once. */
    fun sekali(context: Context) {
        val app = context.applicationContext
        val r = reader(app) ?: return
        val read = r.readNow()
        if (read?.denied == true) return Toast.makeText(app, "Tangkap tak dibenarkan dalam app bank, e-wallet, password atau OTP.", Toast.LENGTH_LONG).show()
        val text = Tangkap.merge(listOf(read?.text.orEmpty()))
        if (text.length >= 20) return analyse(app, appLabel(app, read?.pkg.orEmpty()), text)
        r.screenshotText { ocr ->
            val t = Tangkap.merge(listOf(ocr.orEmpty()))
            if (t.length < 10) Toast.makeText(app, "Tiada teks yang dapat dibaca pada skrin ini.", Toast.LENGTH_SHORT).show()
            else analyse(app, appLabel(app, read?.pkg.orEmpty()), t)
        }
    }

    /** Long press: keep reading while Amin scrolls, 30 seconds at most, with a red timer to stop early. */
    fun lama(context: Context, seconds: Int = 30) {
        if (running) return stop(context)
        val app = context.applicationContext
        val r = reader(app) ?: return
        running = true
        val reads = mutableListOf<String>()
        var pkg = ""
        val t0 = System.currentTimeMillis()
        showIndicator(app)
        val tick = object : Runnable {
            override fun run() {
                if (!running) return
                val read = r.readNow()
                if (read?.denied == true) { stop(app); Toast.makeText(app, "Tangkap dihentikan: app ini dalam senarai larangan.", Toast.LENGTH_LONG).show(); return }
                if (read != null && read.text.isNotBlank() && read.pkg != app.packageName) { reads += read.text; pkg = read.pkg }
                val s = ((System.currentTimeMillis() - t0) / 1000).toInt()
                indicator?.text = "●  %02d:%02d  tekan untuk berhenti".format(s / 60, s % 60)
                if (s >= seconds) stop(app) else main.postDelayed(this, 800)
            }
        }
        finish = {
            val text = Tangkap.merge(reads)
            if (text.length < 20) Toast.makeText(app, "Tiada teks yang dapat dibaca.", Toast.LENGTH_SHORT).show()
            else analyse(app, appLabel(app, pkg), text)
        }
        main.post(tick)
    }

    private var finish: (() -> Unit)? = null

    fun stop(context: Context) {
        if (!running) return
        running = false
        indicator?.let { v -> try { context.applicationContext.getSystemService(WindowManager::class.java).removeView(v) } catch (e: Exception) {} }
        indicator = null
        finish?.invoke(); finish = null
    }

    private fun showIndicator(app: Context) {
        if (!Settings.canDrawOverlays(app)) return
        val d = app.resources.displayMetrics.density
        val v = TextView(app).apply {
            text = "●  00:00  tekan untuk berhenti"
            setTextColor(Color.WHITE); textSize = 13f
            setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
            background = GradientDrawable().apply { cornerRadius = 40 * d; setColor(Color.argb(235, 214, 69, 65)) }
            elevation = 8 * d
            setOnClickListener { stop(app) }
        }
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (36 * d).toInt() }
        try { app.getSystemService(WindowManager::class.java).addView(v, lp); indicator = v } catch (e: Exception) {}
    }

    /** Finds what matters, posts the card to the main chat and the heads-up notification. */
    private fun analyse(app: Context, label: String, text: String) {
        Toast.makeText(app, "Asbab sedang menganalisis…", Toast.LENGTH_SHORT).show()
        Scheduler.async {
            val repo = Repo(app)
            val today = Repo.today()
            val s = repo.settings()
            if (Privacy.blocked(listOf(label), s.blocklist)) return@async
            // The second brain only if a provider allows personal data (Hantar notifikasi peribadi kepada AI).
            val cfg = AiRouter.config(app)
            val canAi = cfg.chain("chat", true, { AiRouter.hasKey(app, it) }, { repo.usageFor(it) }).isNotEmpty()
            val ai = if (canAi) AiRouter.tryComplete(app, "chat", true, Tangkap.system(today), Tangkap.prompt(label, text), 900) else null
            val items = if (ai != null) Tangkap.parse(ai.text, today) else Tangkap.ownBrain(text, today)
            val id = java.lang.Long.toString(System.currentTimeMillis(), 36)
            val card = Tangkap.toJson(id, label, items, ai != null, text.lines().take(4).joinToString(" · ").take(300))
            val msg = when {
                items.isEmpty() -> "Aku tangkap skrin $label tapi tak jumpa jadual, tarikh akhir atau belanja. Nak simpan sebagai nota?"
                items.size == 1 -> "Aku tangkap skrin $label dan jumpa satu perkara. Betul?"
                else -> "Aku tangkap skrin $label dan jumpa ${items.size} perkara. Tandakan yang betul."
            } + if (ai != null) "" else "\n(otak sendiri: tiada penyedia yang dibenarkan menerima data peribadi)"
            val msgId = repo.addProactiveMessage(msg, "utama", "Asbab", JSONObject().put("tangkap", card).put("ai", ai != null).also { if (ai != null) it.put("provider", ai.provider) })
            main.post { notify(app, msgId, msg, items) }
        }
    }

    private fun notify(app: Context, msgId: String, msg: String, items: List<Tangkap.Item>) {
        Notifier.ensureChannels(app)
        val code = msgId.hashCode()
        val betul = PendingIntent.getBroadcast(app, code, Intent(app, TangkapReceiver::class.java).setAction(ACTION_BETUL).putExtra("msg", msgId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(app, code + 1, Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "#/chat/utama")
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val body = if (items.isEmpty()) msg else items.joinToString("\n") { "• ${it.title}${if (it.date.isNotBlank()) " (${it.date}${if (it.time.isNotBlank()) " ${it.time}" else ""})" else ""}" }
        val n = NotificationCompat.Builder(app, Notifier.CH_REMIND)
            .setSmallIcon(R.drawable.ic_stat_moon)
            .setContentTitle(if (items.isEmpty()) "Tangkap: tiada apa dijumpai" else "Tangkap: ${items.size} perkara")
            .setContentText(body.lines().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, if (items.isEmpty()) "Simpan nota" else "Betul", betul)
            .addAction(0, "Ubah", open)
            .build()
        try { androidx.core.app.NotificationManagerCompat.from(app).notify(code, n) } catch (e: SecurityException) {}
    }

    /** Saves the items of a Tangkap card (all, or the chosen ones) and marks the card. */
    fun save(app: Context, msgId: String, pick: Set<Int>? = null): Int {
        val repo = Repo(app)
        var saved = 0
        repo.updateMessage("utama", msgId) { m ->
            val card = m.optJSONObject("tangkap") ?: return@updateMessage
            if (card.optString("status") != "menunggu") return@updateMessage
            val arr = card.optJSONArray("items") ?: JSONArray()
            val notes = mutableListOf<NewNote>()
            var quotes = ""
            for (i in 0 until arr.length()) {
                if (pick != null && i !in pick) continue
                val o = arr.getJSONObject(i)
                notes += NewNote(o.optString("kind"), o.optString("title"), o.optString("date"), o.optString("time"), if (o.has("amount")) o.optDouble("amount") else null)
                quotes = o.optString("petikan")
            }
            if (notes.isEmpty() && arr.length() == 0) notes += NewNote("nota", "Tangkap: ${card.optString("app")}", Repo.today(), "", null).also { quotes = card.optString("ringkas") }
            repo.addNotes(notes, "tangkap", quotes)
            saved = notes.size
            card.put("status", "disahkan")
        }
        if (saved > 0) Scheduler.async { Scheduler.reschedule(app) }
        return saved
    }
}

/** "Betul" / "Simpan nota" on the Tangkap notification: saves without opening Asbab. */
class TangkapReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("msg") ?: return
        val pending = goAsync()
        Thread {
            val n = Tangkapan.save(context.applicationContext, id)
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(context, if (n > 0) "Disimpan ($n)" else "Dah disimpan sebelum ini.", Toast.LENGTH_SHORT).show()
                androidx.core.app.NotificationManagerCompat.from(context).cancel(id.hashCode())
                pending.finish()
            }
        }.start()
    }
}
