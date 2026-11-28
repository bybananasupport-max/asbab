package com.bybanana.asbab

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.bybanana.asbab.core.Bubble
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Floating moon button over other apps (Phase 4). A round glass button with the real lunar phase:
 * drag it, it snaps to the nearest edge; drag it to the bottom to hide it. Tap: it turns into a
 * vertical glass rail whose icons appear one by one. Tap outside to collapse.
 * Shortcuts only open things for Amin (Asbab pages, camera, flashlight, lock screen); nothing acts in other apps.
 */
@SuppressLint("StaticFieldLeak")
object Overlay {
    private val main = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var ctx: Context? = null
    private var bubble: MoonView? = null
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var railRoot: FrameLayout? = null
    @Volatile private var appVisible = false
    private var torchOn = false
    private var torchWatched = false

    private fun dp(c: Context, v: Float) = v * c.resources.displayMetrics.density

    /** Called by MainActivity when Asbab opens or goes to the background. */
    @JvmStatic
    fun setAppVisible(context: Context, visible: Boolean) {
        appVisible = visible
        sync(context)
    }

    /** Shows or removes the button to match: setting on, permission granted, not hidden, app not open. */
    @JvmStatic
    fun sync(context: Context) = main.post {
        val app = context.applicationContext
        val repo = Repo(app)
        // Phase 7.4: one moon everywhere. Inside Asbab the native moon is used whenever drawing over apps is
        // allowed (the web moon is only a fallback); outside Asbab only when Amin switched it on.
        val want = Settings.canDrawOverlays(app) && repo.db.get("_bubble:hidden") != "1" && (appVisible || repo.settings().bubble)
        if (want) show(app) else remove()
    }

    fun remove() {
        closeRail(immediate = true)
        bubble?.let { v -> try { wm?.removeView(v) } catch (e: Exception) {} }
        bubble = null
    }

    private fun overlayType() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    @SuppressLint("ClickableViewAccessibility")
    private fun show(app: Context) {
        if (bubble != null) { bubble?.invalidate(); return }
        ctx = app
        val w = app.getSystemService(WindowManager::class.java).also { wm = it }
        val size = dp(app, 60f).toInt()
        val dm = app.resources.displayMetrics
        val pos = try { JSONObject(Repo(app).db.get("_bubble:pos") ?: "{}") } catch (e: Exception) { JSONObject() }
        val lp = WindowManager.LayoutParams(
            size, size, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = pos.optInt("x", dm.widthPixels - size - dp(app, 12f).toInt())
            y = pos.optInt("y", (dm.heightPixels * 0.55).toInt())
        }
        val v = MoonView(app)
        val slop = ViewConfiguration.get(app).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; dragging = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && hypot(dx, dy) > slop) dragging = true
                    if (dragging) { lp.x = startX + dx.toInt(); lp.y = startY + dy.toInt(); safeUpdate(v, lp) }
                }
                MotionEvent.ACTION_UP -> if (!dragging) openRail(app) else release(app, v, lp, size)
            }
            true
        }
        v.contentDescription = "Asbab: buka menu"
        try { w.addView(v, lp) } catch (e: Exception) { return }
        bubble = v; bubbleLp = lp
    }

    private fun safeUpdate(v: View, lp: WindowManager.LayoutParams) {
        try { wm?.updateViewLayout(v, lp) } catch (e: Exception) {}
    }

    private fun release(app: Context, v: View, lp: WindowManager.LayoutParams, size: Int) {
        val dm = app.resources.displayMetrics
        val cx = lp.x + size / 2f; val cy = lp.y + size / 2f
        if (Bubble.shouldHide(cy, dm.heightPixels, dp(app, 110f))) {
            Repo(app).db.put("_bubble:hidden", "1")
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            remove()
            Toast.makeText(app, "Butang bulan tidur. Tunjuk semula dalam Asbab > Tetapan > Butang bulan terapung.", Toast.LENGTH_LONG).show()
            return
        }
        val margin = dp(app, 12f).toInt()
        val targetX = if (Bubble.snapLeft(cx, dm.widthPixels)) margin else dm.widthPixels - size - margin
        lp.y = lp.y.coerceIn(dp(app, 24f).toInt(), dm.heightPixels - size - dp(app, 24f).toInt())
        ValueAnimator.ofInt(lp.x, targetX).apply {
            duration = 260
            interpolator = DecelerateInterpolator()
            addUpdateListener { lp.x = it.animatedValue as Int; safeUpdate(v, lp) }
            start()
        }
        Repo(app).db.put("_bubble:pos", JSONObject().put("x", targetX).put("y", lp.y).toString())
    }

    /* ---------- the rail (Phase 7.4: shortcuts from settings, slide to read names, Tangkap) ---------- */

    private var railRail: LinearLayout? = null
    private var label: TextView? = null
    private val actions = mutableListOf<Triple<View, String, () -> Unit>>() // view, label, action
    private var longAction: Pair<View, () -> Unit>? = null

    /**
     * Closes in reverse order: last icon first, then the rail folds back. The moon always comes back,
     * even if the rail is opened again while it is closing (the cause of the old "stuck icon" bug).
     */
    private fun closeRail(immediate: Boolean = false) {
        val r = railRoot
        if (r == null) { bubble?.visibility = View.VISIBLE; bubble?.alpha = 1f; return }
        railRoot = null
        val rail = railRail
        railRail = null
        label = null
        if (rail != null && !immediate) {
            val n = rail.childCount
            for (i in 0 until n) rail.getChildAt(i).let { v ->
                v.animate().cancel()
                if (v is MoonView) v.animate().rotation(0f).scaleX(1f).scaleY(1f).setDuration(400).start()
                else v.animate().alpha(0f).scaleX(0.4f).scaleY(0.4f).setStartDelay((n - 1 - i) * 16L).setDuration(220).start()
            }
            (rail.tag as? ValueAnimator)?.cancel()
            val from = (rail.getTag(R_GROW) as? Float) ?: 1f
            ValueAnimator.ofFloat(from, 0f).apply {
                startDelay = 80; duration = 420; interpolator = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)
                addUpdateListener { rail.setTag(R_GROW, it.animatedValue as Float); rail.invalidateOutline() }
                start()
            }
        }
        (r.background as? android.graphics.drawable.ColorDrawable)?.let { bg ->
            ValueAnimator.ofInt(bg.alpha, 0).apply { duration = 300; addUpdateListener { bg.alpha = it.animatedValue as Int }; start() }
        }
        main.postDelayed({
            try { wm?.removeViewImmediate(r) } catch (e: Exception) {}
            if (railRoot == null) { bubble?.visibility = View.VISIBLE; bubble?.alpha = 1f }
        }, if (immediate) 0L else 520L)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun openRail(app: Context) {
        if (railRoot != null) { closeRail(); return }
        val w = wm ?: return
        val lp0 = bubbleLp ?: return
        val repo = Repo(app)
        val dm = app.resources.displayMetrics
        val size = dp(app, 60f).toInt()
        val up = Bubble.opensUp(lp0.y + size / 2f, dm.heightPixels)
        val onLeft = Bubble.snapLeft(lp0.x + size / 2f, dm.widthPixels)
        val shortcuts = Bubble.shortcuts(try { JSONObject(repo.db.get("settings") ?: "{}").optJSONArray("bubbleItems") } catch (e: Exception) { null })
        val current = repo.db.get("_ui:route")

        val root = FrameLayout(app)
        root.background = android.graphics.drawable.ColorDrawable(Color.BLACK).apply { alpha = 0 }
        ValueAnimator.ofInt(0, 64).apply { duration = 350; addUpdateListener { (root.background as android.graphics.drawable.ColorDrawable).alpha = it.animatedValue as Int }; start() }
        root.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) closeRail(); true }
        val tc = themeColours(app)
        val rail = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = dp(app, 5f).toInt()
            setPadding(0, pad, 0, pad)
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
                Color.argb(215, Color.red(tc[3]), Color.green(tc[3]), Color.blue(tc[3])),
                Color.argb(195, Color.red(tc[3]), Color.green(tc[3]), Color.blue(tc[3])),
            )).apply {
                cornerRadius = dp(app, 32f)
                setStroke(dp(app, 1.5f).toInt(), Color.argb(200, Color.red(tc[1]), Color.green(tc[1]), Color.blue(tc[1])))
            }
            elevation = dp(app, 14f)
        }
        actions.clear(); longAction = null
        val big = dp(app, 44f).toInt()
        val gap = dp(app, 3f).toInt()
        fun lp() = LinearLayout.LayoutParams(big, big).apply { topMargin = gap; bottomMargin = gap }
        val views = mutableListOf<View>()
        val moon = MoonView(app, bare = true).apply { layoutParams = lp(); contentDescription = "Tutup" }
        actions += Triple(moon, "Tutup", { closeRail() })
        for (sc in shortcuts) {
            val v = shortcutView(app, sc, Bubble.route(sc)?.let { r -> current != null && (current == r || (sc.id != "chat" && current.startsWith(r))) } == true).apply { layoutParams = lp(); contentDescription = sc.label }
            actions += Triple(v, sc.label, actionFor(app, sc))
            if (sc.jenis == "telefon" && sc.id == "tangkap") longAction = v to { closeRail(); Tangkapan.lama(app) }
            views += v
        }
        // Moon at the end the rail grows towards (bottom when opening up, top when opening down).
        if (up) { views.add(moon) } else { views.add(0, moon) }
        val ordered = if (up) views else views
        for (v in ordered) rail.addView(v)
        railRail = rail

        val railW = dp(app, 60f).toInt()
        val left = (lp0.x - (railW - size) / 2).coerceIn(dp(app, 4f).toInt(), dm.widthPixels - railW - dp(app, 4f).toInt())
        val params = FrameLayout.LayoutParams(railW, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = if (up) Gravity.BOTTOM or Gravity.START else Gravity.TOP or Gravity.START
            leftMargin = left
            if (up) bottomMargin = (dm.heightPixels - lp0.y - size).coerceAtLeast(dp(app, 8f).toInt())
            else topMargin = lp0.y.coerceAtLeast(dp(app, 8f).toInt())
        }
        root.addView(rail, params)
        // Name of the shortcut under the finger, shown beside the rail.
        val tag = TextView(app).apply {
            setTextColor(Color.WHITE); textSize = 14f; visibility = View.INVISIBLE
            val p = dp(app, 10f).toInt(); setPadding(p, p / 2, p, p / 2)
            background = GradientDrawable().apply { cornerRadius = dp(app, 14f); setColor(Color.argb(230, 20, 24, 40)) }
            elevation = dp(app, 16f)
        }
        root.addView(tag, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        label = tag
        installScrub(app, rail, tag, onLeft, left, railW)

        val rootLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        try { w.addView(root, rootLp) } catch (e: Exception) { bubble?.visibility = View.VISIBLE; return }
        railRoot = root
        bubble?.visibility = View.INVISIBLE

        // The glass grows out of the moon with a soft overshoot; the moon turns; icons appear 28 ms apart.
        val radius = dp(app, 32f)
        rail.setTag(R_GROW, 0f)
        rail.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) {
                val f = (v.getTag(R_GROW) as? Float) ?: 1f
                val hgt = (size + (v.height - size) * f).toInt().coerceIn(size, v.height.coerceAtLeast(size))
                if (up) o.setRoundRect(0, v.height - hgt, v.width, v.height, radius) else o.setRoundRect(0, 0, v.width, hgt, radius)
            }
        }
        rail.clipToOutline = true
        val grow = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 500; interpolator = android.view.animation.PathInterpolator(0.2f, 0.9f, 0.25f, 1.12f)
            addUpdateListener { rail.setTag(R_GROW, (it.animatedValue as Float).coerceAtMost(1f)); rail.invalidateOutline() }
        }
        rail.tag = grow
        rail.post { grow.start() }
        val n = ordered.size
        ordered.forEachIndexed { i, v ->
            if (v is MoonView) {
                v.animate().rotation(-200f).scaleX(0.82f).scaleY(0.82f).setDuration(450).setInterpolator(android.view.animation.PathInterpolator(0.2f, 0.9f, 0.25f, 1.2f)).start()
            } else {
                v.alpha = 0f; v.scaleX = 0.4f; v.scaleY = 0.4f; v.translationY = dp(app, 8f) * (if (up) -1 else 1)
                val order = if (up) n - 1 - i else i
                v.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f).setStartDelay(order * 28L).setDuration(350)
                    .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0.9f, 0.25f, 1.3f)).start()
            }
        }
    }

    /**
     * Press and slide along the rail: the icon under the finger grows, its name shows beside the rail and the
     * phone ticks softly at each change. Let go on an icon to open it; slide away from the rail to cancel.
     * A normal tap still works. Holding on Tangkap starts the long capture.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun installScrub(app: Context, rail: LinearLayout, tag: TextView, onLeft: Boolean, railLeft: Int, railW: Int) {
        var cur: View? = null
        var cancelled = false
        val hold = Runnable {
            val la = longAction ?: return@Runnable
            if (cur === la.first && !cancelled) { rail.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); cancelled = true; la.second() }
        }
        fun pick(v: View?) {
            if (v === cur) return
            cur?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(120)?.start()
            cur = v
            main.removeCallbacks(hold)
            if (v == null) { tag.visibility = View.INVISIBLE; return }
            v.animate().scaleX(1.28f).scaleY(1.28f).setDuration(120).start()
            rail.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            tag.text = actions.firstOrNull { it.first === v }?.second ?: ""
            tag.measure(0, 0)
            val loc = IntArray(2); v.getLocationOnScreen(loc)
            val gapPx = dp(app, 10f).toInt()
            tag.x = if (onLeft) (railLeft + railW + gapPx).toFloat() else (railLeft - tag.measuredWidth - gapPx).toFloat()
            tag.y = loc[1] + v.height / 2f - tag.measuredHeight / 2f - (railRoot?.let { r -> IntArray(2).also { r.getLocationOnScreen(it) }[1] } ?: 0)
            tag.visibility = View.VISIBLE
            if (longAction?.first === v) main.postDelayed(hold, 650)
        }
        fun childAt(rawX: Float, rawY: Float): View? {
            for (i in 0 until rail.childCount) {
                val c = rail.getChildAt(i)
                val loc = IntArray(2); c.getLocationOnScreen(loc)
                if (rawY >= loc[1] - dp(app, 3f) && rawY <= loc[1] + c.height + dp(app, 3f)) return c
            }
            return null
        }
        rail.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { cancelled = false; pick(childAt(e.rawX, e.rawY)) }
                MotionEvent.ACTION_MOVE -> {
                    val loc = IntArray(2); rail.getLocationOnScreen(loc)
                    val away = e.rawX < loc[0] - dp(app, 60f) || e.rawX > loc[0] + rail.width + dp(app, 60f)
                    if (away) { cancelled = true; pick(null) } else if (!cancelled) pick(childAt(e.rawX, e.rawY))
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(hold)
                    val v = cur
                    pick(null)
                    if (!cancelled && v != null) actions.firstOrNull { it.first === v }?.third?.invoke()
                }
                MotionEvent.ACTION_CANCEL -> { main.removeCallbacks(hold); pick(null) }
            }
            true
        }
    }

    private fun shortcutView(app: Context, sc: Bubble.Shortcut, active: Boolean): View = when (sc.jenis) {
        "halaman" -> IconView(app, sc.id, active)
        "telefon" -> IconView(app, if (sc.id == "suara") "mic" else sc.id, false)
        "project", "subjek" -> DotView(app, projectColour(sc.label), false)
        "arahan" -> IconView(app, "cmd", false)
        "app" -> AppIconView(app, sc.pkg)
        else -> IconView(app, "chat", false)
    }
    private fun projectColour(name: String): Int {
        val c = intArrayOf(Color.rgb(139, 124, 240), Color.rgb(95, 211, 192), Color.rgb(245, 197, 66), Color.rgb(240, 122, 114), Color.rgb(76, 194, 255))
        return c[Math.abs(name.hashCode()) % c.size]
    }

    private fun actionFor(app: Context, sc: Bubble.Shortcut): () -> Unit = {
        val route = Bubble.route(sc)
        when {
            route != null -> go(app, route)
            sc.jenis == "telefon" -> when (sc.id) {
                "suara" -> { closeRail(); start(app, Intent(app, VoiceActivity::class.java)) }
                "tangkap" -> { closeRail(); main.postDelayed({ Tangkapan.sekali(app) }, 450) }
                "kamera" -> { closeRail(); start(app, Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)) }
                "lampu" -> toggleTorch(app)
                "kunci" -> { closeRail(); lock(app) }
                "rakam" -> go(app, "#/rakam")
                else -> closeRail()
            }
            sc.jenis == "arahan" -> {
                closeRail()
                start(app, Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "#/chat/utama").putExtra(MainActivity.EXTRA_VOICE, sc.teks.ifBlank { sc.label })
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            }
            sc.jenis == "app" -> {
                closeRail()
                val i = app.packageManager.getLaunchIntentForPackage(sc.pkg)
                if (i != null) start(app, i) else Toast.makeText(app, "${sc.label} tak dijumpai.", Toast.LENGTH_SHORT).show()
            }
            else -> closeRail()
        }
    }

    /** App icon from the phone for "App lain" shortcuts. */
    class AppIconView(c: Context, pkg: String) : View(c) {
        private val icon = try { c.packageManager.getApplicationIcon(pkg) } catch (e: Exception) { null }
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(22, 255, 255, 255) }
        override fun onDraw(canvas: Canvas) {
            val s = minOf(width, height)
            canvas.drawCircle(width / 2f, height / 2f, s / 2f, bg)
            val pad = (s * 0.2f).toInt()
            icon?.setBounds(pad, pad, s - pad, s - pad)
            icon?.draw(canvas)
        }
    }

    private data class Proj(val id: String, val name: String, val color: Int, val alert: Boolean)

    /** The 3 latest active projects; red dot when a proposal waits for approval or the website is down. */
    private fun recentProjects(repo: Repo): List<Proj> = try {
        val a = JSONArray(repo.db.get("projects") ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }.filter { !it.optBoolean("archived") }
            .sortedByDescending { it.optLong("createdAt") }.take(3)
            .map { Proj(it.optString("id"), it.optString("name"), if (it.optString("type") == "kod") Color.rgb(111, 194, 176) else Color.rgb(169, 155, 224), it.optBoolean("pending") || it.optString("status") == "down") }
    } catch (e: Exception) {
        emptyList()
    }

    private fun go(app: Context, route: String) {
        closeRail()
        start(app, Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, route)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP))
    }

    private fun start(app: Context, i: Intent) {
        try { app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (e: Exception) { Toast.makeText(app, "Tak dapat dibuka dalam telefon ini.", Toast.LENGTH_SHORT).show() }
    }

    private fun lock(app: Context) {
        val reader = ScreenReader.instance
        if (reader != null && reader.lockScreen()) return
        Toast.makeText(app, "Untuk kunci skrin, hidupkan \"Asbab: baca teks skrin\" dalam Kebolehcapaian. Asbab tak akan baca skrin selagi suis Baca isi skrin app ditutup.", Toast.LENGTH_LONG).show()
        start(app, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun toggleTorch(app: Context) {
        val cm = app.getSystemService(CameraManager::class.java)
        try {
            if (!torchWatched) {
                cm.registerTorchCallback(object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) { torchOn = enabled }
                }, main)
                torchWatched = true
            }
            val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                ?: return Toast.makeText(app, "Telefon ini tiada lampu suluh.", Toast.LENGTH_SHORT).show()
            torchOn = !torchOn
            cm.setTorchMode(id, torchOn)
        } catch (e: Exception) {
            Toast.makeText(app, "Lampu suluh sedang digunakan oleh app lain.", Toast.LENGTH_SHORT).show()
        }
    }

    /* ---------- drawing ---------- */

    private val MOON = Color.rgb(237, 230, 207)

    /** Theme colours chosen in the app (Wallpaper & Rupa), shared through the database. */
    private fun themeColours(c: Context): IntArray = try {
        val o = JSONObject(Repo(c).db.get("_ui:theme") ?: "{}")
        intArrayOf(Color.parseColor(o.optString("glow1", "#8b7cf0")), Color.parseColor(o.optString("aksen", "#5fd3c0")), Color.parseColor(o.optString("glow2", "#2e9c8f")), Color.parseColor(o.optString("bg", "#0b1022")))
    } catch (e: Exception) {
        intArrayOf(Color.rgb(139, 124, 240), Color.rgb(95, 211, 192), Color.rgb(46, 156, 143), Color.rgb(11, 16, 34))
    }

    /** View tag key for how far the rail has grown (0 = just the moon, 1 = fully open). */
    private val R_GROW = R.id.asbab_grow

    /** See-through glass circle with a slowly turning gradient frame in the theme colours, and a softly glowing moon. */
    class MoonView(c: Context, private val bare: Boolean = false) : View(c) {
        private val glass = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
        private val colours = themeColours(c)
        private var angle = 0f
        private val spin = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 8000; repeatCount = ValueAnimator.INFINITE; interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { angle = it.animatedValue as Float; invalidate() }
        }
        override fun onAttachedToWindow() { super.onAttachedToWindow(); spin.start() }
        override fun onDetachedFromWindow() { spin.cancel(); super.onDetachedFromWindow() }
        private val dark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 237, 230, 207) }
        private val lit = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MOON }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val cx = w / 2; val cy = height / 2f
            val r = minOf(w, height.toFloat()) / 2 - 2
            if (!bare) {
                val bg = colours[3]
                glass.shader = android.graphics.LinearGradient(0f, 0f, w * 0.6f, height.toFloat(),
                    Color.argb(205, (Color.red(bg) + 56).coerceAtMost(255), (Color.green(bg) + 56).coerceAtMost(255), (Color.blue(bg) + 56).coerceAtMost(255)),
                    Color.argb(190, Color.red(bg), Color.green(bg), Color.blue(bg)), android.graphics.Shader.TileMode.CLAMP)
                canvas.drawCircle(cx, cy, r, glass)
                rim.strokeWidth = r * 0.055f
                rim.shader = android.graphics.SweepGradient(cx, cy, intArrayOf(colours[1], colours[0], colours[2], colours[1]), null).apply {
                    setLocalMatrix(android.graphics.Matrix().apply { setRotate(angle, cx, cy) })
                }
                canvas.drawCircle(cx, cy, r - rim.strokeWidth / 2, rim)
            }
            val mr = r * 0.52f
            halo.shader = android.graphics.RadialGradient(cx, cy, mr * 1.6f, Color.argb(70, 255, 240, 200), Color.TRANSPARENT, android.graphics.Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, mr * 1.6f, halo)
            canvas.drawCircle(cx, cy, mr, dark)
            canvas.drawPath(litPath(Bubble.moonPhase(System.currentTimeMillis()), cx, cy, mr), lit)
        }

        private fun litPath(p: Double, cx: Float, cy: Float, r: Float): Path {
            val f = cos(2 * Math.PI * p).toFloat()
            val rx = maxOf(0.5f, abs(f) * r)
            val circle = RectF(cx - r, cy - r, cx + r, cy + r)
            val ellipse = RectF(cx - rx, cy - r, cx + rx, cy + r)
            val waxing = p < 0.5
            return Path().apply {
                arcTo(circle, -90f, if (waxing) 180f else -180f, true)
                arcTo(ellipse, 90f, if (waxing) (if (f > 0) -180f else 180f) else (if (f > 0) 180f else -180f), false)
                close()
            }
        }
    }

    /** Round glass button with a line icon; the current page is a white circle. */
    class IconView(c: Context, private val name: String, private val active: Boolean) : View(c) {
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

        override fun onDraw(canvas: Canvas) {
            val s = minOf(width, height).toFloat()
            bg.color = if (active) Color.WHITE else Color.argb(22, 255, 255, 255)
            canvas.drawCircle(width / 2f, height / 2f, s / 2, bg)
            stroke.color = if (active) Color.rgb(7, 11, 26) else MOON
            val k = s * 0.44f / 24f
            stroke.strokeWidth = 1.8f
            canvas.save()
            canvas.translate(width / 2f - 12 * k, height / 2f - 12 * k)
            canvas.scale(k, k)
            Icons.draw(canvas, name, stroke)
            canvas.restore()
        }
    }

    class ProfileView(c: Context, private val letter: String, private val active: Boolean) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val s = minOf(width, height).toFloat()
            p.shader = android.graphics.LinearGradient(0f, 0f, s, s, Color.rgb(242, 176, 156), Color.rgb(232, 131, 107), android.graphics.Shader.TileMode.CLAMP)
            canvas.drawCircle(width / 2f, height / 2f, s / 2, p)
            if (active) {
                val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = s * 0.06f }
                canvas.drawCircle(width / 2f, height / 2f, s / 2 - ring.strokeWidth, ring)
            }
            val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(59, 29, 18); textSize = s * 0.38f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
            canvas.drawText(letter, width / 2f, height / 2f - (t.descent() + t.ascent()) / 2, t)
        }
    }

    class DotView(c: Context, private val color: Int, private val alert: Boolean) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val s = minOf(width, height).toFloat()
            p.color = color
            canvas.drawCircle(width / 2f, height / 2f, s * 0.18f, p)
            if (alert) { p.color = Color.rgb(232, 112, 106); canvas.drawCircle(width / 2f + s * 0.22f, height / 2f - s * 0.22f, s * 0.12f, p) }
        }
    }

    /** AI usage today as a ring, with the count in the middle. */
    class RingView(c: Context, private val used: Int, private val cap: Int) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        override fun onDraw(canvas: Canvas) {
            val s = minOf(width, height).toFloat()
            val r = s * 0.36f
            val box = RectF(width / 2f - r, height / 2f - r, width / 2f + r, height / 2f + r)
            p.strokeWidth = s * 0.07f
            p.color = Color.argb(40, 255, 255, 255)
            canvas.drawCircle(width / 2f, height / 2f, r, p)
            p.color = Color.rgb(242, 176, 156)
            canvas.drawArc(box, -90f, 360f * minOf(1f, used.toFloat() / maxOf(1, cap)), false, p)
            val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MOON; textSize = s * 0.26f; textAlign = Paint.Align.CENTER }
            canvas.drawText(used.toString(), width / 2f, height / 2f - (t.descent() + t.ascent()) / 2, t)
        }
    }
}

/** Line icons drawn in a 24x24 box (same shapes as the in-app icons in app/www/app.js). */
object Icons {
    private fun circle(c: Canvas, x: Float, y: Float, r: Float, p: Paint) = c.drawCircle(x, y, r, p)
    private fun line(c: Canvas, p: Paint, vararg xy: Float) {
        var i = 0
        while (i + 3 < xy.size) { c.drawLine(xy[i], xy[i + 1], xy[i + 2], xy[i + 3], p); i += 4 }
    }
    private fun poly(c: Canvas, p: Paint, closed: Boolean, vararg xy: Float) {
        val path = Path().apply {
            moveTo(xy[0], xy[1])
            var i = 2
            while (i + 1 < xy.size) { lineTo(xy[i], xy[i + 1]); i += 2 }
            if (closed) close()
        }
        c.drawPath(path, p)
    }

    fun draw(c: Canvas, name: String, p: Paint) {
        when (name) {
            "chat" -> poly(c, p, true, 4f, 5f, 20f, 5f, 20f, 16f, 9f, 16f, 4f, 20f)
            "hari" -> {
                circle(c, 12f, 12f, 4f, p)
                line(c, p, 12f, 2f, 12f, 5f, 12f, 19f, 12f, 22f, 2f, 12f, 5f, 12f, 19f, 12f, 22f, 12f,
                    5f, 5f, 7f, 7f, 17f, 17f, 19f, 19f, 5f, 19f, 7f, 17f, 17f, 7f, 19f, 5f)
            }
            "project" -> {
                circle(c, 12f, 12f, 3f, p)
                c.save(); c.rotate(-25f, 12f, 12f); c.drawOval(RectF(2f, 8f, 22f, 16f), p); c.restore()
            }
            "catatan" -> {
                poly(c, p, true, 5f, 3f, 16f, 3f, 19f, 6f, 19f, 21f, 5f, 21f)
                line(c, p, 9f, 9f, 15f, 9f, 9f, 13f, 15f, 13f, 9f, 17f, 13f, 17f)
            }
            "mic" -> {
                c.drawRoundRect(RectF(9f, 3f, 15f, 14f), 3f, 3f, p)
                c.drawArc(RectF(5f, 4f, 19f, 18f), 0f, 180f, false, p)
                line(c, p, 12f, 18f, 12f, 21f)
            }
            "kamera" -> {
                c.drawRoundRect(RectF(3f, 7f, 21f, 20f), 2f, 2f, p)
                circle(c, 12f, 13.5f, 3.5f, p)
                poly(c, p, false, 8f, 7f, 9.5f, 4f, 14.5f, 4f, 16f, 7f)
            }
            "lampu" -> {
                poly(c, p, true, 8f, 2f, 16f, 2f, 16f, 7f, 14f, 10f, 14f, 22f, 10f, 22f, 10f, 10f, 8f, 7f)
                line(c, p, 12f, 13f, 12f, 15f)
            }
            "tetapan" -> {
                circle(c, 12f, 12f, 3f, p)
                line(c, p, 12f, 2f, 12f, 5f, 12f, 19f, 12f, 22f, 2f, 12f, 5f, 12f, 19f, 12f, 22f, 12f)
            }
            "belanja" -> { c.drawRoundRect(RectF(3f, 6f, 21f, 18f), 2f, 2f, p); line(c, p, 3f, 10f, 21f, 10f) }
            "cari" -> { circle(c, 11f, 11f, 6f, p); line(c, p, 15.5f, 15.5f, 20f, 20f) }
            "tangkap" -> {
                poly(c, p, false, 4f, 9f, 4f, 4f, 9f, 4f); poly(c, p, false, 15f, 4f, 20f, 4f, 20f, 9f)
                poly(c, p, false, 20f, 15f, 20f, 20f, 15f, 20f); poly(c, p, false, 9f, 20f, 4f, 20f, 4f, 15f)
                line(c, p, 8f, 10f, 16f, 10f, 8f, 14f, 14f, 14f)
            }
            "rakam" -> { circle(c, 12f, 12f, 5f, p); circle(c, 12f, 12f, 9f, p) }
            "cmd" -> { poly(c, p, false, 5f, 8f, 9f, 12f, 5f, 16f); line(c, p, 11f, 16f, 19f, 16f) }
            "kunci" -> {
                c.drawRoundRect(RectF(5f, 11f, 19f, 21f), 2f, 2f, p)
                c.drawArc(RectF(8f, 3f, 16f, 11f), 180f, 180f, false, p)
                line(c, p, 8f, 7f, 8f, 11f, 16f, 7f, 16f, 11f)
            }
        }
    }
}
