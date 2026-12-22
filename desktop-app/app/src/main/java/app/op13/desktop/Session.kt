package app.op13.desktop

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date

class Win(val id: Int, val pkg: String?, val visible: Boolean, val focused: Boolean, val mode: Int, val bounds: Rect, val title: String? = null, val lightBar: Boolean = true)

/** Everything shown on one monitor: taskbar, Start, flyouts and window control. */
@SuppressLint("ClickableViewAccessibility")
class Session(private val app: Context, val display: Display) {
    private val prefs = Prefs(app)
    private val ctx: Context = app.createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var ui = Ui(ctx, prefs.dark, prefs.accent)
    private val main = Handler(Looper.getMainLooper())
    val apps = Apps(app, prefs) { rebuild() }

    private val marks = Marks(ctx, wm) { areas, done -> HelperLink.slow({ it.barColors(display.displayId, areas.flatMap { a -> listOf(a.left, a.top, a.right, a.bottom) }.toIntArray()) }) { done(it) } }
    /** Follows a press on a title bar, so that letting go at a screen edge snaps the window. */
    private var grabbed: Win? = null; private var zone = 0; private var ghost: View? = null
    fun pointer(down: Boolean, x: Float, y: Float) {
        marks.pointer(down)
        if (down) { grabbed = at(x, y)?.takeIf { y < it.bounds.top + ui.dp(42) && x < it.bounds.right - ui.dp(132) && it.mode == FREEFORM }; zone = 0 }
        else { val g = grabbed; val z = zone; grabbed = null; edge(0); if (g != null && z != 0) main.postDelayed({ wins.firstOrNull { it.id == g.id }?.let { snap(it, z) } }, 90); soon() }
    }
    private fun at(x: Float, y: Float) = wins.firstOrNull { it.visible && it.bounds.contains(x.toInt(), y.toInt()) }
    fun edge(z: Int) {
        if (z == zone && (z == 0) == (ghost == null)) return
        zone = z; ghost?.let { ghost = null; try { wm.removeViewImmediate(it) } catch (_: Exception) {} }
        if (z == 0 || grabbed == null || !prefs.snapEdge) { if (!prefs.snapEdge) zone = 0; return }
        val r = area(work(), z); val v = View(ctx).apply { background = android.graphics.drawable.GradientDrawable().apply { setColor((ui.accent and 0xFFFFFF) or (0x40 shl 24)); cornerRadius = ui.dp(8).toFloat(); setStroke(ui.dp(2), (ui.accent and 0xFFFFFF) or (0xB0 shl 24)) } }
        val g = ui.dp(6); wm.addView(v, params(r.width() - 2 * g, r.height() - 2 * g, false).apply { flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE; gravity = Gravity.TOP or Gravity.START; this.x = r.left + g; this.y = r.top + g; alpha = .79f; title = "DOP snap" }); ghost = v
    }
    fun rest(x: Float, y: Float) {
        if (!prefs.snapHover || panel != null || ghost != null) return
        val w = at(x, y) ?: return; if (w.mode != FREEFORM) return
        val r = w.bounds.right - ui.dp(65); if (kotlin.math.abs(x - r) < ui.dp(21) && y < w.bounds.top + ui.dp(40)) { if (pop == null || popKind == "layouts" && popFor != w.id) layouts(w, r.toFloat(), w.bounds.top + ui.dp(42).toFloat()) } else if (popKind == "layouts" && !popAt.contains(x.toInt(), y.toInt())) closePop()
    }

    /** Asks for the windows often for a moment, so that the taskbar and the window buttons react at once. */
    private fun hurry() { for (t in longArrayOf(90, 160, 230, 300, 380, 470, 600, 800)) main.postDelayed({ if (alive) { main.removeCallbacks(poll); poll.run() } }, t) }
    private fun soon() { main.removeCallbacks(poll); main.postDelayed(poll, 60) }

    private var bar: FrameLayout? = null
    private lateinit var center: LinearLayout
    private lateinit var clock: TextView
    private lateinit var netIcon: ImageView
    private lateinit var cellIcon: ImageView; private lateinit var btIcon: ImageView; private lateinit var alarmIcon: ImageView; private lateinit var muteIcon: ImageView; private lateinit var volIcon: ImageView
    private lateinit var battery: TextView; private lateinit var bolt: ImageView; private var bell: View? = null
    private var badge: TextView? = null
    private var panel: View? = null
    private var panelName = ""
    private var closedName = ""
    private var closedAt = 0L
    private var wins: List<Win> = emptyList()
    private var barKey = ""
    private var cascade = 0
    private var alive = false
    private var size = screen()
    private var hiddenByShowDesktop: List<Int> = emptyList()

    private fun screen(): Rect = Rect(wm.maximumWindowMetrics.bounds)
    /** Free area for windows. ColorOS never places a window above the status bar strip, so it is left out. */
    private fun work(): Rect = screen().apply {
        top += wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        bottom -= ui.dp(BAR_DP)
    }
    private val last = HashMap<Int, Rect>()
    private val normal = HashMap<Int, Rect>()
    private val attempts = HashMap<Int, Int>()
    private val fullscreen = HashMap<Int, Boolean>() // chosen in the menu; true once the window has got there
    private var immersive = false
    private var peekUntil = 0L
    private var edge: View? = null

    /** In full screen the taskbar hides, and comes back when the pointer touches the bottom edge. */
    private fun showBar() {
        val visible = !immersive || panel != null || pop != null || SystemClock.uptimeMillis() < peekUntil
        bar?.visibility = if (visible) View.VISIBLE else View.GONE
        if (immersive && edge == null) {
            val v = View(ctx)
            val reveal = { peekUntil = SystemClock.uptimeMillis() + 4000; showBar() }
            v.setOnHoverListener { _, _ -> reveal(); true }
            v.setOnTouchListener { _, _ -> reveal(); true }
            edge = v
            wm.addView(v, params(Ui.MATCH, ui.dp(3), false).apply { gravity = Gravity.BOTTOM or Gravity.START; title = "DOP edge" })
        } else if (!immersive) edge?.let { edge = null; try { wm.removeViewImmediate(it) } catch (_: Exception) {} }
    }

    private fun goFullscreen(w: Win) { fullscreen[w.id] = false; need { it.fullscreen(w.id); it.focus(w.id, display.displayId) } }

    // ---------- lifecycle ----------

    private val tick = object : Runnable {
        override fun run() { if (alive) { status(); rest(); main.postDelayed(this, 5000) } }
    }
    private val second = object : Runnable {
        override fun run() { if (!alive) return; if (bar != null) clock.text = Clock.bar(app, prefs); main.postDelayed(this, if (prefs.seconds) 1000 - System.currentTimeMillis() % 1000 else 5000) }
    }
    private val poll = object : Runnable {
        override fun run() {
            if (!alive) return
            HelperLink.call({ h -> h.tasks(display.displayId).map(::toWin) }) { r ->
                if (alive) { if (r != null) onWindows(r); main.removeCallbacks(this); main.postDelayed(this, if (r == null) 2000 else if (wins.any { it.visible }) 200 else 600) }
            }
        }
    }
    private val rx = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = status() }

    fun start() {
        alive = true; dpi = ctx.resources.configuration.densityDpi
        Fs.init(app); wallChanged()
        if (prefs.darkApps) darkApps(true)
        if (prefs.scale != 100) applyScale()
        prefs.route.takeIf { it.isNotEmpty() }?.let { k -> // the chosen sound output, if it is there
            val t = k.substringBefore('|').toIntOrNull() ?: 0; val a = k.substringAfter('|', "")
            if (app.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == t && it.address == a }) HelperLink.call({ it.audioRoute(t, a) }) }
        apps.start()
        buildBar()
        app.registerReceiver(rx, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK); addAction(Intent.ACTION_BATTERY_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }, Context.RECEIVER_NOT_EXPORTED)
        main.post(tick); main.post(poll); main.post(second)
        // The taskbar window must be visible first: Android then lets the app open its desktop from the background.
        main.postDelayed({ if (alive) openDesktop() }, 400)
        for (t in longArrayOf(2000, 4000, 8000)) main.postDelayed({ if (alive && !DesktopActivity.on(display.displayId)) { Log.w("OPDesktop", "desktop missing, starting it again"); openDesktop() } }, t)
    }

    fun stop() {
        alive = false
        main.removeCallbacksAndMessages(null)
        closePanel()
        bar?.let { try { wm.removeViewImmediate(it) } catch (_: Exception) {} }
        bar = null
        immersive = false; showBar()
        try { app.unregisterReceiver(rx) } catch (_: Exception) {}
        apps.stop()
        stopSaver()
        restoreNight(app); marks.clear()
        if (prefs.route.isNotEmpty()) HelperLink.call({ it.audioRoute(0, "") }) // the phone chooses again
    }

    private fun openDesktop() {
        try {
            app.startActivity(Intent(app, DesktopActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                ActivityOptions.makeBasic().setLaunchDisplayId(display.displayId).toBundle())
        } catch (e: Exception) { Log.w("OPDesktop", "desktop not started", e) }
    }

    private var dpi = 0
    /** After the screen became smaller, no window may hang out of it. */
    private fun pullIn() {
        val f = work(); wins.filter { it.mode == FREEFORM }.forEach { w ->
            val b = w.bounds; if (f.contains(b)) return@forEach
            val ww = minOf(b.width(), f.width()); val hh = minOf(b.height(), f.height()); val x = b.left.coerceIn(f.left, f.right - ww); val y = b.top.coerceIn(f.top, f.bottom - hh)
            HelperLink.call({ it.setBounds(w.id, Rect(x, y, x + ww, y + hh)) })
        }
        soon()
    }

    /** Goes back by itself, in case the monitor can't show the new picture. */
    fun keepDisplay(back: () -> Unit) {
        var left = 15; var open = true
        val col = ui.col().apply { setPadding(ui.dp(24), ui.dp(20), ui.dp(24), ui.dp(20)) }
        val t = ui.label("", 13f, ui.sub, lines = 2); col.addView(ui.label("Keep these display settings?", 17f, bold = true)); col.addView(t, ui.lp(Ui.MATCH, Ui.WRAP, t = 8, b = 18))
        val row = ui.row(Gravity.END); fun end(keep: Boolean) { if (!open) return; open = false; closePanel(); if (!keep) back() }
        row.addView(ui.button("Keep changes", true) { end(true) }, ui.lp(Ui.WRAP, 34, r = 8)); row.addView(ui.button("Go back") { end(false) }, ui.lp(Ui.WRAP, 34)); col.addView(row, ui.lp(Ui.MATCH, Ui.WRAP))
        lateinit var tick: Runnable
        tick = Runnable { if (!alive || !open) return@Runnable; if (panelName != "keep") { (col.parent as? android.view.ViewGroup)?.removeView(col); show("keep", col, ui.dp(400), Ui.WRAP, false) { gravity = Gravity.CENTER } }
            t.text = "Going back to the previous settings in $left seconds."; if (left-- <= 0) end(false) else main.postDelayed(tick, 1000) }
        main.postDelayed(tick, 1500)
    }
    fun sizeMaybeChanged() { val s = screen(); val d = ctx.resources.configuration.densityDpi; if (s != size || d != dpi) { val other = s != size; size = s; dpi = d; marks.clear(); rebuild(); if (other) main.postDelayed({ if (alive) pullIn() }, 900); main.postDelayed({ if (alive && (screen() != size || ctx.resources.configuration.densityDpi != dpi)) sizeMaybeChanged() }, 500) } }

    fun rebuild() {
        if (!alive) return
        ui = Ui(ctx, prefs.dark, prefs.accent)
        buildBar()
        DesktopService.notifyUi()
    }

    // ---------- windows ----------

    private fun toWin(b: Bundle) = Win(b.getInt("id"), b.getString("pkg").let { if (it == app.packageName) AppItem.group(b.getString("cls") ?: "") else it }, b.getBoolean("visible"), b.getBoolean("focused"),
        b.getInt("mode"), b.getParcelable("bounds", Rect::class.java) ?: Rect(), b.getString("title"), b.getBoolean("light", true))

    private fun onWindows(r: List<Win>) {
        wins = r.filter { it.pkg != "dop:DesktopActivity" && it.pkg != "dop:ControlActivity" && it.pkg != "dop:MainActivity" }
        val free = work()
        wins.forEach { w ->
            if (w.mode == FREEFORM) {
                if (fullscreen[w.id] == true) fullscreen.remove(w.id)
                attempts.remove(w.id)
                last[w.id] = w.bounds
                if (w.bounds != free) normal[w.id] = w.bounds
            } else if (w.mode == 1 && fullscreen.containsKey(w.id)) fullscreen[w.id] = true
            else if (w.mode == 1 && w.visible && (attempts[w.id] ?: 0) < 3) {
                // The title bar's maximize button hides the taskbar. Fill the free area instead, or restore on the second click.
                attempts[w.id] = (attempts[w.id] ?: 0) + 1
                val to = if (last[w.id] == free) normal[w.id] ?: nextBounds() else free
                HelperLink.call({ it.setBounds(w.id, to) })
            }
        }
        val ids = wins.map { it.id }.toSet()
        listOf(last, normal, attempts, fullscreen, shots).forEach { it.keys.retainAll(ids) }
        val front = wins.firstOrNull { it.visible }
        immersive = front != null && front.mode == 1 && (fullscreen.containsKey(front.id) || (attempts[front.id] ?: 0) >= 3)
        DesktopActivity.alone(wins.none { it.visible })
        showBar()
        if (prefs.marks && !immersive) marks.update(wins, screen()) else marks.pause()
        fillCenter()
        if (panelName == "tasks") showTasks(true)
    }

    /** ColorOS darkens the whole screen behind a window while its opening animation plays, so windows open without one. */
    private val still = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION
    private fun window(): ActivityOptions { hurry(); return ActivityOptions.makeBasic().setLaunchDisplayId(display.displayId) }

    fun launch(a: AppItem, newBounds: Rect? = null) {
        closePanel()
        val open = wins.firstOrNull { it.pkg == a.pkg }
        if (open != null && newBounds == null) { focus(open); return }
        if (a.own) { when (a.pkg) { "dop:FilesActivity" -> FilesActivity.open(app); "dop:PhoneActivity" -> PhoneActivity.open(app); else -> PersonalizeActivity.open(app, "display") }; return }
        val o = window()
        o.launchBounds = newBounds ?: nextBounds()
        val opts = o.toBundle().apply { putInt("android.activity.windowingMode", FREEFORM) }
        try {
            app.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(a.comp)
                .addFlags(still or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED), opts)
        } catch (e: Exception) { toast("Could not open ${a.label}"); Log.w("OPDesktop", "launch", e) }
    }

    /** Opens an activity as a window on this desktop. */
    fun phoneBounds(): Rect { val f = work(); val h = (f.height() * .94f).toInt(); val w = ((h - ui.dp(80)) * 1080 / 2376f).toInt(); return Rect(f.right - w - ui.dp(40), f.top + (f.height() - h) / 2, f.right - ui.dp(40), f.top + (f.height() + h) / 2) }

    fun openIntent(from: Context, i: Intent, at: Rect? = null) {
        val o = window().apply { launchBounds = at ?: nextBounds() }
        from.startActivity(i.addFlags(still), o.toBundle().apply { putInt("android.activity.windowingMode", FREEFORM) })
    }

    private fun open(i: Intent) {
        closePanel()
        val o = window().apply { launchBounds = nextBounds() }
        try {
            app.startActivity(i.addFlags(still), o.toBundle().apply { putInt("android.activity.windowingMode", FREEFORM) })
        } catch (e: Exception) { toast("Not available on this phone") }
    }

    private fun nextBounds(): Rect {
        val f = work()
        val w = (f.width() * .58f).toInt(); val h = (f.height() * .76f).toInt()
        val step = ui.dp(32) * (cascade++ % 5)
        val x = (f.width() - w) / 2 - ui.dp(64) + step; val y = f.top + ui.dp(24) + step
        return Rect(x, y, x + w, minOf(y + h, f.bottom - ui.dp(8)))
    }

    private fun focus(w: Win) = need { it.focus(w.id, display.displayId) }

    private fun need(block: (IDeskHelper) -> Unit) {
        if (HelperLink.helper == null) { toast("Start Shizuku on the phone to control windows"); return }
        marks.pause()
        HelperLink.call({ block(it); true }) { ok -> if (ok == null) toast("The system refused that window action") ; soon() }
    }

    fun snap(w: Win, where: Int, plan: List<Int>? = null) {
        val r = area(work(), where)
        need { it.setBounds(w.id, r); it.focus(w.id, display.displayId) }
        if (where != MAX && prefs.snapAssist) { val p = plan ?: if (where in 3..6) PLANS.last() else PLANS.first { where in it }; main.postDelayed({ if (alive) assist(p, setOf(w.id), where) }, 350) }
    }

    /** Offers the other open windows for the next free part of the layout. [placed] are the windows already in it. */
    private fun assist(plan: List<Int>, placed: Set<Int>, just: Int) {
        val f = work(); val here = HashMap<Int, Int>() // which window already fills which part
        plan.forEach { z -> val a = area(f, z); (wins.firstOrNull { it.visible && z != just && near(it.bounds, a) && it.id !in placed })?.let { here[z] = it.id } }
        val done = assisted + just + here.keys; val next = plan.firstOrNull { it !in done }
        val rest = wins.filter { it.id !in placed && it.id !in here.values }
        if (next == null || rest.isEmpty()) { assisted = emptySet(); return }
        val a = area(f, next); val g = ui.dp(10)
        val col = ui.col().apply { gravity = Gravity.CENTER; setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16)) }
        col.addView(ui.label("Choose a window for this space", 14f, ui.sub).apply { gravity = Gravity.CENTER }, ui.lp(Ui.MATCH, Ui.WRAP, b = 12))
        val cols = ((a.width() - ui.dp(60)) / ui.dp(232)).coerceIn(1, minOf(4, rest.size))
        val grid = GridLayout(ctx).apply { columnCount = cols }
        rest.forEach { w -> grid.addView(windowCard(w, false) { closePanel(); assisted = done; val r = area(work(), next); need { it.setBounds(w.id, r); it.focus(w.id, display.displayId) }; main.postDelayed({ if (alive) assist(plan, placed + w.id, next) }, 350) }, GridLayout.LayoutParams().apply { width = ui.dp(220); setMargins(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6)) }) }
        col.addView(ScrollView(ctx).apply { addView(FrameLayout(ctx).apply { addView(grid, FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.CENTER)) }) }, ui.lp(Ui.MATCH, Ui.WRAP))
        show("assist", FrameLayout(ctx).apply { addView(col, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.CENTER)) }, a.width() - 2 * g, a.height() - 2 * g) { gravity = Gravity.TOP or Gravity.START; x = a.left + g; y = a.top + g }
    }
    private var assisted: Set<Int> = emptySet()
    private fun near(a: Rect, b: Rect): Boolean { val t = ui.dp(6); return kotlin.math.abs(a.left - b.left) < t && kotlin.math.abs(a.top - b.top) < t && kotlin.math.abs(a.right - b.right) < t && kotlin.math.abs(a.bottom - b.bottom) < t }

    /** The layouts Windows shows over the maximize button. */
    private fun layouts(w: Win, x: Float, y: Float, keys: Boolean = false) {
        val grid = GridLayout(ctx).apply { columnCount = 3; setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8)) }; val cw = ui.dp(84); val ch = ui.dp(54); val f = Rect(0, 0, 1200, 1200)
        PLANS.forEach { plan ->
            val box = FrameLayout(ctx)
            plan.forEach { z -> val a = area(f, z); val m = ui.dp(2)
                box.addView(View(ctx).apply { background = ui.round(ui.line, 3); ui.clickable(this, 3, (ui.sub and 0xFFFFFF) or (0x55 shl 24)); contentDescription = "Snap layout part"; setOnHoverListener { v, e -> if (e.actionMasked == MotionEvent.ACTION_HOVER_ENTER) ui.clickable(v, 3, ui.accent) else if (e.actionMasked == MotionEvent.ACTION_HOVER_EXIT) ui.clickable(v, 3, (ui.sub and 0xFFFFFF) or (0x55 shl 24)); false }; setOnClickListener { closePop(); assisted = emptySet(); snap(w, z, plan) } },
                    FrameLayout.LayoutParams(a.width() * cw / 1200 - 2 * m, a.height() * ch / 1200 - 2 * m).apply { leftMargin = a.left * cw / 1200 + m; topMargin = a.top * ch / 1200 + m }) }
            grid.addView(box, GridLayout.LayoutParams().apply { width = cw; height = ch; setMargins(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5)) })
        }
        popup(grid, x - (3 * 94 + 16) * ctx.resources.displayMetrics.density / 2, y, (3 * 94 + 16), keys); popKind = "layouts"; popFor = w.id
    }

    private fun showDesktop() {
        closePanel()
        val vis = wins.filter { it.visible }
        if (vis.isNotEmpty()) { hiddenByShowDesktop = vis.map { it.id }; need { h -> vis.forEach { h.minimize(it.id) } } }
        else { val back = hiddenByShowDesktop.filter { id -> wins.any { it.id == id } }.reversed(); hiddenByShowDesktop = emptyList()
            if (back.isNotEmpty()) need { h -> back.forEach { h.focus(it, display.displayId) } } }
    }

    private var cycle: List<Win> = emptyList()
    private var cycleAt = 0

    /** Desktop shortcuts, already recognised by [Shortcuts]. */
    fun shortcut(name: String) {
        if (name != "saver") stopSaver()
        if (panelName == "assist") { closePanel(); assisted = emptySet() }
        if (name in setOf("start", "search", "tasks", "quick", "notif", "calendar") && leaveProtected { shortcut(name) }) return
        val front = wins.firstOrNull { it.visible }
        when (name) {
            "search" -> { closePanel(); showStart("") }
            "phone" -> PhoneActivity.open(app)
            "saver" -> startSaver()
            "start" -> toggle("start") { showStart("") }
            "tasks" -> toggle("tasks") { showTasks(false) }
            "quick" -> toggle("quick") { showQuick() }
            "notif" -> toggle("notif") { showNotifications() }
            "calendar" -> toggle("calendar") { showCalendar() }
            "desktop" -> showDesktop()
            "files" -> FilesActivity.open(app)
            "minimize_all" -> { val v = wins.filter { it.visible }; if (v.isNotEmpty()) need { h -> v.forEach { h.minimize(it.id) } } }
            "settings" -> PersonalizeActivity.open(app, "display")
            "lock" -> need { it.lockPhone() }
            "close" -> front?.let { w -> need { it.close(w.id) } }
            "fullscreen" -> front?.let { if (it.mode == 1) { fullscreen.remove(it.id); snap(it, MAX) } else goFullscreen(it) }
            "layouts" -> front?.let { layouts(it, it.bounds.right - ui.dp(65).toFloat(), it.bounds.top + ui.dp(42).toFloat(), true) }
            "snap_left" -> front?.let { snap(it, LEFT) }
            "snap_right" -> front?.let { snap(it, RIGHT) }
            "snap_up" -> front?.let { snap(it, MAX) }
            "snap_down" -> front?.let { w -> if (w.bounds == work()) need { it.setBounds(w.id, normal[w.id] ?: nextBounds()) } else need { it.minimize(w.id) } }
            "switch", "switch_back" -> {
                if (cycle.isEmpty()) { cycle = wins; cycleAt = 0 }
                if (cycle.isNotEmpty()) { cycleAt = Math.floorMod(cycleAt + if (name == "switch") 1 else -1, cycle.size); focus(cycle[cycleAt]) }
            }
            "switch_done" -> cycle = emptyList()
            else -> if (name.startsWith("app_")) apps.pins("bar").getOrNull(name.substring(4).toInt())?.let { launch(it) }
        }
    }

    /** Android hides the taskbar and menus while one of its protected pages is open. Puts those pages away first. */
    private fun protectedPages() = wins.filter { w -> w.visible && (w.pkg == "com.android.settings" || w.pkg?.contains("permissioncontroller") == true || w.pkg?.contains("packageinstaller") == true) }
    private fun leaveProtected(then: () -> Unit): Boolean {
        val p = protectedPages(); if (p.isEmpty()) return false
        need { h -> p.forEach { h.minimize(it.id) } }; main.postDelayed({ if (protectedPages().isEmpty()) then() }, 700); return true
    }
    /** For the strip that shows through when the taskbar is hidden. */
    fun closeProtected() { val p = protectedPages(); if (p.isNotEmpty()) need { h -> p.forEach { h.close(it.id) } } else phoneHome() }

    private fun phoneHome() { try { app.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), ActivityOptions.makeBasic().setLaunchDisplayId(0).toBundle()) } catch (_: Exception) {} }

    private fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()

    // ---------- taskbar ----------

    private fun params(w: Int, h: Int, focusable: Boolean) = WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT).apply {
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    private fun buildBar() {
        val old = bar
        val root = FrameLayout(ctx).apply { setBackgroundColor(ui.bar) }
        root.addView(View(ctx).apply { setBackgroundColor(ui.line) }, FrameLayout.LayoutParams(Ui.MATCH, maxOf(1, ui.dp(1)), Gravity.TOP))
        center = ui.row()
        root.addView(center, FrameLayout.LayoutParams(Ui.WRAP, Ui.MATCH, if (prefs.centered) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL))

        val tray = ui.row()
        val quick = ui.row().apply { setPadding(ui.dp(8), 0, ui.dp(8), 0) }
        fun stat(res: Int) = ui.icon(res).also { quick.addView(it, ui.lp(16, 16, r = 9)) }
        alarmIcon = stat(R.drawable.ic_alarm); muteIcon = stat(R.drawable.ic_mute); btIcon = stat(R.drawable.ic_bluetooth)
        cellIcon = stat(R.drawable.ic_wifi); netIcon = stat(R.drawable.ic_wifi); volIcon = stat(R.drawable.ic_volume)
        cellIcon.imageTintList = null; netIcon.imageTintList = null
        quick.addView(ui.icon(R.drawable.ic_battery).apply { rotation = 90f }, ui.lp(16, 16, r = 4))
        battery = ui.label("", 12f); quick.addView(battery)
        bolt = ui.icon(R.drawable.ic_bolt); quick.addView(bolt, ui.lp(13, 13, l = 3))
        ui.clickable(quick); quick.setOnClickListener { toggle("quick") { showQuick() } }
        tray.addView(quick, ui.lp(Ui.WRAP, 40))

        val notes = ui.row(Gravity.CENTER).apply { setPadding(ui.dp(8), 0, ui.dp(8), 0); contentDescription = "Notifications"; tooltipText = "Notifications" }
        notes.addView(ui.icon(R.drawable.ic_bell), ui.lp(17, 17))
        badge = ui.label("", 10f, ui.onAccent).apply { gravity = Gravity.CENTER; background = ui.round(ui.accent, 8); minWidth = ui.dp(16); visibility = View.GONE }
        notes.addView(badge, ui.lp(Ui.WRAP, 16, l = 5))
        ui.clickable(notes); notes.setOnClickListener { toggle("notif") { showNotifications() } }
        tray.addView(notes, ui.lp(Ui.WRAP, 40)); bell = notes

        val time = ui.row().apply { setPadding(ui.dp(8), 0, ui.dp(8), 0); tooltipText = "Calendar" }
        clock = ui.label(Clock.bar(app, prefs), 12f, lines = 2).apply { gravity = Gravity.END }
        time.addView(clock)
        ui.clickable(time); time.setOnClickListener { toggle("calendar") { showCalendar() } }
        ui.onContext(time) { x, _ -> menu(x, screen().bottom - ui.dp(BAR_DP).toFloat(), listOf("Date and time settings" to { PersonalizeActivity.open(app, "time") })) }
        tray.addView(time, ui.lp(Ui.WRAP, 40))

        val peek = FrameLayout(ctx).apply { addView(View(ctx).apply { setBackgroundColor(ui.line) }, FrameLayout.LayoutParams(ui.dp(1), ui.dp(16), Gravity.CENTER)) }
        ui.clickable(peek, 0); peek.contentDescription = "Show desktop"; peek.setOnClickListener { showDesktop() }
        tray.addView(peek, ui.lp(12, Ui.MATCH))
        root.addView(tray, FrameLayout.LayoutParams(Ui.WRAP, Ui.MATCH, Gravity.END or Gravity.CENTER_VERTICAL))
        ui.onContext(root) { x, _ -> barMenu(x) }

        bar = root
        barKey = "?" // differs from an empty taskbar, so Start is always painted
        fillCenter()
        wm.addView(root, params(Ui.MATCH, ui.dp(BAR_DP), false).apply { gravity = Gravity.BOTTOM or Gravity.START; title = "DOP taskbar" })
        old?.let { try { wm.removeViewImmediate(it) } catch (_: Exception) {} }
        status(); notificationsChanged()
    }

    private fun fillCenter() {
        val pins = apps.pins("bar")
        val open = wins.filter { it.pkg != null }.distinctBy { it.pkg }
        val extra = open.filter { w -> pins.none { it.pkg == w.pkg } }.sortedBy { it.id }.mapNotNull { apps.byPkg(it.pkg) }
        val front = wins.firstOrNull { it.visible }?.pkg
        val key = (pins + extra).joinToString { a -> a.key + open.any { it.pkg == a.pkg } + (a.pkg == front) } + panelName
        if (key == barKey) return
        barKey = key
        center.removeAllViews()
        fun btn(res: Int, name: String, tint: Int?, act: () -> Unit) {
            val f = FrameLayout(ctx).apply { contentDescription = name; tooltipText = name }
            f.addView(ui.icon(res, tint), FrameLayout.LayoutParams(ui.dp(24), ui.dp(24), Gravity.CENTER))
            ui.clickable(f); f.setOnClickListener { act() }
            center.addView(f, ui.lp(42, 42, l = 1, r = 1))
        }
        btn(R.drawable.ic_taskview, "Start", null) { toggle("start") { showStart("") } }
        ((center.getChildAt(0) as FrameLayout).getChildAt(0) as ImageView).setImageDrawable(StartLogo(prefs.startLogo, ui.text))
        if (prefs.taskButton) btn(R.drawable.ic_taskview, "Task view", ui.text) { toggle("tasks") { showTasks(false) } }
        (pins + extra).forEach { a ->
            val running = open.any { it.pkg == a.pkg }
            val active = running && a.pkg == front
            val f = FrameLayout(ctx).apply { contentDescription = a.label; tooltipText = a.label }
            f.addView(ImageView(ctx).apply { setImageDrawable(a.freshIcon()) }, FrameLayout.LayoutParams(ui.dp(26), ui.dp(26), Gravity.CENTER))
            if (running) f.addView(View(ctx).apply { background = ui.round(if (active) ui.accent else ui.sub, 2) },
                FrameLayout.LayoutParams(ui.dp(if (active) 16 else 6), ui.dp(3), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = ui.dp(1) })
            ui.clickable(f, 6, if (active) ui.line else 0)
            f.setOnClickListener {
                val all = wins.filter { it.pkg == a.pkg }
                if (all.size > 1) { val at = IntArray(2); f.getLocationOnScreen(at)
                    menu(at[0].toFloat(), screen().bottom - ui.dp(BAR_DP).toFloat(), all.sortedBy { it.id }.map { w -> (w.title ?: a.label) to { focus(w) } } + listOf(null, "Close all ${all.size} windows" to { need { h -> all.forEach { h.close(it.id) } } })); return@setOnClickListener }
                val w = all.firstOrNull()
                if (w != null && w.visible && wins.firstOrNull { it.visible }?.id == w.id) { closePanel(); need { it.minimize(w.id) } } else launch(a)
            }
            ui.onContext(f) { x, _ -> appMenu(a, x, screen().bottom - ui.dp(BAR_DP).toFloat()) }
            center.addView(f, ui.lp(42, 42, l = 1, r = 1))
        }
    }

    private fun status() {
        if (bar == null) return
        val bm = app.getSystemService(BatteryManager::class.java)
        battery.text = "${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%"; bolt.visibility = if (bm.isCharging) View.VISIBLE else View.GONE
        battery.tooltipText = if (bm.isCharging) "Charging" else "On battery"
        fun show(v: ImageView, on: Boolean, tip: String) { v.visibility = if (on) View.VISIBLE else View.GONE; v.tooltipText = tip; v.contentDescription = tip }
        val alarm = app.getSystemService(android.app.AlarmManager::class.java).nextAlarmClock
        show(alarmIcon, alarm != null, alarm?.let { "Next alarm: " + java.text.SimpleDateFormat("EEE ", java.util.Locale.getDefault()).format(Date(it.triggerTime)) + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.triggerTime)) } ?: "")
        val am = app.getSystemService(AudioManager::class.java); val quiet = dndOn(); muteIcon.setImageResource(if (quiet) R.drawable.ic_dnd else R.drawable.ic_mute)
        if (quiet) show(muteIcon, true, "Do Not Disturb is on") else show(muteIcon, am.ringerMode != AudioManager.RINGER_MODE_NORMAL, if (am.ringerMode == AudioManager.RINGER_MODE_VIBRATE) "Phone is on vibrate" else "Phone is silent")
        val volume = am.getStreamVolume(AudioManager.STREAM_MUSIC); volIcon.alpha = if (volume == 0) .35f else 1f; volIcon.tooltipText = "Volume ${volume * 100 / am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)}%"
        show(btIcon, app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true, "Bluetooth is on")
        val cm = app.getSystemService(ConnectivityManager::class.java); val net = cm.getNetworkCapabilities(cm.activeNetwork)
        val wifi = Settings.Global.getInt(app.contentResolver, "wifi_on", 0) != 0
        @Suppress("DEPRECATION") val wm2 = app.getSystemService(android.net.wifi.WifiManager::class.java)
        @Suppress("DEPRECATION") val level = if (!wifi) -1 else try { wm2.connectionInfo?.takeIf { it.networkId != -1 || it.rssi > -127 }?.let { wm2.calculateSignalLevel(it.rssi) * 4 / wm2.maxSignalLevel.coerceAtLeast(1) } ?: 0 } catch (_: Exception) { if (net?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) 4 else 0 }
        show(netIcon, wifi || net?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true, if (net?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) (if (online()) "Wi-Fi connected" else "Wi-Fi, no internet") else "Wi-Fi is on, not connected")
        netIcon.setImageDrawable(Signal(true, maxOf(0, level), ui.text, ui.dp(16)))
        val cell = try { app.getSystemService(android.telephony.TelephonyManager::class.java).signalStrength?.level } catch (_: Exception) { null }
        show(cellIcon, cell != null && Settings.Global.getInt(app.contentResolver, "airplane_mode_on", 0) == 0, "Mobile signal")
        cellIcon.setImageDrawable(Signal(false, cell ?: 0, ui.text, ui.dp(16)))
    }

    private fun dndOn() = app.getSystemService(android.app.NotificationManager::class.java).currentInterruptionFilter.let { it != 0 && it != android.app.NotificationManager.INTERRUPTION_FILTER_ALL }

    private fun online(): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    fun notificationsChanged() = main.post {
        if (!alive) return@post
        val n = NotifListener.items().size
        badge?.apply { text = if (n > 99) "99" else "$n"; visibility = if (n > 0) View.VISIBLE else View.GONE }
        if (panelName == "notif") showNotifications()
    }.let { }

    // ---------- panels ----------

    private fun toggle(name: String, show: () -> Unit) {
        val justClosed = closedName == name && SystemClock.uptimeMillis() - closedAt < 350
        if (panelName == name) closePanel() else if (!justClosed) show()
    }

    private var startAgain: (() -> Unit)? = null // paints Start again after a pin changed

    fun closePanel() {
        closePop()
        val p = panel ?: return
        closedName = panelName; closedAt = SystemClock.uptimeMillis()
        panel = null; panelName = ""; startAgain = null
        try { wm.removeViewImmediate(p) } catch (_: Exception) {}
        if (alive) fillCenter()
    }

    /** Shows [content] as the single open flyout. It closes on an outside click or Escape. */
    private fun show(name: String, content: View, w: Int, h: Int, animate: Boolean = true, place: WindowManager.LayoutParams.() -> Unit) {
        closePanel()
        val root = object : FrameLayout(ctx) {
            override fun dispatchKeyEvent(e: KeyEvent): Boolean {
                if (e.keyCode == KeyEvent.KEYCODE_ESCAPE || e.keyCode == KeyEvent.KEYCODE_BACK) { if (e.action == KeyEvent.ACTION_UP) closePanel(); return true }
                return super.dispatchKeyEvent(e)
            }
            override fun dispatchTouchEvent(e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) { if (pop == null && SystemClock.uptimeMillis() - popClosed > 80) closePanel(); return true } // a click in the menu on top is not "outside"
                return super.dispatchTouchEvent(e)
            }
        }
        root.background = ui.round(ui.panel, 9, true); ui.clip(root, 9)
        root.addView(content, FrameLayout.LayoutParams(Ui.MATCH, if (h == Ui.WRAP) Ui.WRAP else Ui.MATCH))
        val lp = params(w, h, true).apply { title = "DOP $name"; softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING; place() }
        panel = root; panelName = name
        wm.addView(root, lp)
        if (animate) { content.translationY = ui.dp(28).toFloat(); content.alpha = 0f; content.animate().translationY(0f).alpha(1f).setDuration(160).start() }
        fillCenter()
    }

    private fun aboveBar(g: Int): WindowManager.LayoutParams.() -> Unit = { gravity = Gravity.BOTTOM or g; y = ui.dp(BAR_DP + 12); if (g != Gravity.CENTER_HORIZONTAL) x = ui.dp(12) }

    fun openStart(seed: String) = showStart(seed)

    private fun appCell(a: AppItem): View {
        val cell = ui.col().apply { gravity = Gravity.CENTER; setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(6)) }
        cell.addView(ImageView(ctx).apply { setImageDrawable(a.freshIcon()) }, ui.lp(36, 36))
        cell.addView(ui.label(a.label, 12f).apply { gravity = Gravity.CENTER }, ui.lp(Ui.MATCH, Ui.WRAP, t = 6))
        ui.clickable(cell); cell.setOnClickListener { launch(a) }
        return cell
    }

    /** The pinned apps. Drag one to another place and the rest move up. */
    private fun startGrid(cols: Int, cw: Int, ch: Int): View {
        val items = apps.pins("start").toMutableList(); val grid = FrameLayout(ctx).apply { clipChildren = false }; val cells = HashMap<String, View>()
        fun spot(i: Int) = (i % cols * cw).toFloat() to (i / cols * ch).toFloat()
        items.forEachIndexed { i, a ->
            val cell = appCell(a); cells[a.key] = cell; val (x0, y0) = spot(i); cell.translationX = x0; cell.translationY = y0
            var dx = 0f; var dy = 0f; var ox = 0f; var oy = 0f; var moving = false
            ui.onContext(cell, touch = { e -> when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; ox = cell.translationX; oy = cell.translationY; moving = false; false }
                MotionEvent.ACTION_MOVE -> {
                    if (!moving && kotlin.math.abs(e.rawX - dx) + kotlin.math.abs(e.rawY - dy) > ui.dp(8)) { moving = true; cell.parent.requestDisallowInterceptTouchEvent(true); cell.cancelLongPress(); cell.isPressed = false; cell.bringToFront(); cell.alpha = .8f }
                    if (moving) {
                        cell.translationX = ox + e.rawX - dx; cell.translationY = oy + e.rawY - dy
                        val c = ((cell.translationX + cw / 2) / cw).toInt().coerceIn(0, cols - 1); val r = ((cell.translationY + ch / 2) / ch).toInt().coerceAtLeast(0); val to = (r * cols + c).coerceIn(0, items.size - 1); val from = items.indexOf(a)
                        if (to != from) { items.removeAt(from); items.add(to, a); items.forEachIndexed { n, b -> if (b !== a) { val (x, y) = spot(n); cells[b.key]?.animate()?.translationX(x)?.translationY(y)?.setDuration(130)?.start() } } }
                    }
                    moving
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { if (moving) { cell.alpha = 1f; val (x, y) = spot(items.indexOf(a)); cell.animate().translationX(x).translationY(y).setDuration(130).start(); prefs.save("pins_start", items.map { it.key }) }; moving }
                else -> false } }) { x, y -> appMenu(a, x, y) }
            grid.addView(cell, FrameLayout.LayoutParams(cw, ch))
        }
        grid.minimumHeight = (items.size + cols - 1) / cols * ch
        return grid
    }

    private fun appRow(a: AppItem, note: String? = null): View {
        val r = ui.row().apply { setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6)) }
        r.addView(ImageView(ctx).apply { setImageDrawable(a.freshIcon()) }, ui.lp(28, 28, r = 12))
        val t = ui.col(); t.addView(ui.label(a.label)); if (note != null) t.addView(ui.label(note, 11f, ui.sub)); r.addView(t, ui.lp(0, Ui.WRAP, 1f))
        ui.clickable(r); r.setOnClickListener { launch(a) }
        ui.onContext(r) { x, y -> appMenu(a, x, y) }
        return r
    }

    private fun showStart(seed: String) {
        val cols = prefs.startCols.coerceIn(3, 6); val rows = prefs.startRows.coerceIn(3, 5)
        val w = minOf(ui.dp(cols * 92 + 44), screen().width() - ui.dp(24)); val cw = (w - ui.dp(44)) / cols; val ch = ui.dp(88)
        val h = minOf(ui.dp(76 + 48 + 14 + 56 + if (prefs.startRecent) 178 else 0) + rows * ch, work().height() - ui.dp(24))
        val col = ui.col()
        val search = EditText(ctx).apply {
            hint = "Search apps"; textSize = 13f; setTextColor(ui.text); setHintTextColor(ui.sub); isSingleLine = true
            background = ui.round(ui.card, 18, true); setPadding(ui.dp(40), 0, ui.dp(16), 0); imeOptions = EditorInfo.IME_ACTION_GO
        }
        val sf = FrameLayout(ctx); sf.addView(search, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        sf.addView(ui.icon(R.drawable.ic_search, ui.sub), FrameLayout.LayoutParams(ui.dp(18), ui.dp(18), Gravity.CENTER_VERTICAL).apply { leftMargin = ui.dp(13) })
        col.addView(sf, ui.lp(Ui.MATCH, 36, l = 22, t = 22, r = 22, b = 12))
        val body = ui.col().apply { setPadding(ui.dp(22), 0, ui.dp(22), ui.dp(12)) }
        val scroll = ScrollView(ctx).apply { addView(body); isVerticalScrollBarEnabled = true }
        col.addView(scroll, ui.lp(Ui.MATCH, 0, 1f))

        fun head(t: String, btn: String?, act: () -> Unit) {
            val r = ui.row(); r.addView(ui.label(t, 14f, bold = true), ui.lp(0, Ui.WRAP, 1f, l = 6)); if (btn != null) r.addView(ui.button(btn) { act() })
            body.addView(r, ui.lp(Ui.MATCH, 40, t = 4))
        }
        lateinit var home: () -> Unit
        var inAll = false
        val heads = HashMap<Char, View>()
        lateinit var letters: () -> Unit
        fun allApps(jump: Char? = null) {
            inAll = true; heads.clear(); body.removeAllViews(); head("All apps", "‹  Back") { home() }
            var letter = ' '
            apps.all.forEach { a ->
                val l = a.label.firstOrNull()?.uppercaseChar()?.let { if (it.isLetter()) it else '#' } ?: '#'
                if (l != letter) { letter = l; val v = ui.label("$l", 13f, ui.accent, true).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(12), 0, 0, 0); ui.clickable(this, 5); contentDescription = "Letter $l, choose another letter"; tooltipText = "Choose a letter"; setOnClickListener { letters() } }; heads[l] = v; body.addView(v, ui.lp(Ui.MATCH, 32, t = 6)) }
                body.addView(appRow(a), ui.lp(Ui.MATCH, Ui.WRAP))
            }
            if (jump != null) scroll.post { heads[jump]?.let { scroll.scrollTo(0, it.top) } } else scroll.scrollTo(0, 0)
        }
        // Like the alphabet on Windows: click a letter in the list, then the letter to go to.
        letters = {
            val have = apps.all.map { a -> a.label.firstOrNull()?.uppercaseChar()?.let { if (it.isLetter()) it else '#' } ?: '#' }.toSet()
            body.removeAllViews(); scroll.scrollTo(0, 0); head("Go to letter", "‹  Back") { allApps() }
            val g = GridLayout(ctx).apply { columnCount = 6 }
            (listOf('#') + ('A'..'Z') + have.filter { it != '#' && it !in 'A'..'Z' }.sorted()).forEach { l ->
                val on = l in have
                g.addView(ui.label("$l", 16f, if (on) ui.text else (ui.sub and 0xFFFFFF) or (0x55 shl 24), true).apply { gravity = Gravity.CENTER; if (on) { ui.clickable(this, 6, ui.card); setOnClickListener { allApps(l) } } },
                    GridLayout.LayoutParams().apply { width = (w - ui.dp(44)) / 6 - ui.dp(6); height = ui.dp(44); setMargins(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3)) })
            }
            body.addView(g)
        }
        home = {
            inAll = false; body.removeAllViews(); head("Pinned", "All apps  ›") { allApps() }
            scroll.scrollTo(0, 0); body.addView(startGrid(cols, cw, ch), ui.lp(Ui.MATCH, Ui.WRAP))
            if (prefs.startRecent) {
                head("Recently installed", null) {}
                val rec = GridLayout(ctx).apply { columnCount = 2 }
                apps.all.sortedByDescending { it.installed }.take(6).forEach { a -> rec.addView(appRow(a, DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(a.installed))), GridLayout.LayoutParams().apply { width = (w - ui.dp(44)) / 2 }) }
                body.addView(rec)
            }
        }
        fun matches(q: String) = apps.all.filter { it.label.contains(q, true) }.sortedBy { !it.label.startsWith(q, true) }
        fun results(q: String) {
            body.removeAllViews(); head("Apps", null) {}
            matches(q).take(12).forEach { body.addView(appRow(it), ui.lp(Ui.MATCH, Ui.WRAP)) }
            if (matches(q).isEmpty()) body.addView(ui.label("No app called “$q”", 13f, ui.sub).apply { gravity = Gravity.CENTER }, ui.lp(Ui.MATCH, 60))
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) { val q = e.toString().trim(); if (q.isEmpty()) home() else results(q) }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        search.setOnEditorActionListener { _, _, e ->
            if (e == null || e.action == KeyEvent.ACTION_DOWN) { val q = search.text.toString().trim(); if (q.isNotEmpty()) matches(q).firstOrNull()?.let { launch(it) } }
            true
        }
        home()

        val foot = ui.row().apply { setBackgroundColor(ui.line); setPadding(ui.dp(26), 0, ui.dp(20), 0) }
        foot.addView(ui.label(Build.MODEL.let { if (it == "CPH2653") "OnePlus 13" else it }, 13f), ui.lp(0, Ui.WRAP, 1f))
        foot.addView(FrameLayout(ctx).apply {
            addView(ui.icon(R.drawable.ic_power), FrameLayout.LayoutParams(ui.dp(18), ui.dp(18), Gravity.CENTER)); contentDescription = "Power"
            ui.clickable(this); setOnClickListener { v ->
                val at = IntArray(2); v.getLocationOnScreen(at)
                menu(at[0].toFloat(), at[1].toFloat(), listOf("Lock phone" to { need { it.lockPhone() } }, "Close all windows" to { closeAll() }, "Turn desktop off" to { turnOff() }))
            }
        }, ui.lp(40, 40))
        col.addView(foot, ui.lp(Ui.MATCH, 56))

        show("start", col, w, h, place = aboveBar(if (prefs.centered) Gravity.CENTER_HORIZONTAL else Gravity.START))
        startAgain = { val q = search.text.toString().trim(); if (q.isEmpty()) { if (inAll) allApps() else home() } else results(q) }
        search.requestFocus()
        if (seed.isNotEmpty()) { search.setText(seed); search.setSelection(seed.length) }
    }

    private fun closeAll() { val ids = wins.map { it.id }; if (ids.isNotEmpty()) need { h -> ids.forEach { h.close(it) } } }
    private fun turnOff() { prefs.enabled = false; main.post { DesktopService.stop(app) } }

    private var hotspot = false
    private fun showQuick() {
        val col = ui.col().apply { setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(12)) }
        var tiles = ui.row(Gravity.TOP)
        fun tile(res: Int, name: String, on: Boolean, act: (Boolean) -> Unit) {
            var state = on
            val t = ui.col().apply { gravity = Gravity.CENTER_HORIZONTAL }
            val b = FrameLayout(ctx).apply { contentDescription = name }
            fun paint() {
                b.removeAllViews(); b.addView(ui.icon(res, if (state) ui.onAccent else ui.text), FrameLayout.LayoutParams(ui.dp(18), ui.dp(18), Gravity.CENTER))
                ui.clickable(b, 5, if (state) ui.accent else ui.card)
            }
            paint(); b.setOnClickListener { state = !state; paint(); act(state) }
            t.addView(b, ui.lp(Ui.MATCH, 44)); t.addView(ui.label(name, 12f), ui.lp(Ui.WRAP, Ui.WRAP, t = 6))
            tiles.addView(t, ui.lp(0, Ui.WRAP, 1f, l = 4, r = 4))
        }
        val wifiOn = Settings.Global.getInt(app.contentResolver, "wifi_on", 0) != 0
        val btOn = app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        tile(R.drawable.ic_wifi, "Wi-Fi", wifiOn) { on -> need { it.radio("wifi", on) } }
        tile(R.drawable.ic_bluetooth, "Bluetooth", btOn) { on -> need { it.radio("bluetooth", on) } }
        col.addView(tiles, ui.lp(Ui.MATCH, Ui.WRAP, b = 12)); tiles = ui.row(Gravity.TOP)
        tile(R.drawable.ic_hotspot, "Hotspot", hotspot) { on -> hotspot = on; HelperLink.slow({ it.hotspot(on) }) { ok -> if (ok != true) { hotspot = !on; toast("The hotspot could not be switched"); if (panelName == "quick") showQuick() } } }
        HelperLink.slow({ it.hotspotOn() }) { on -> if (on != null && on != hotspot) { hotspot = on; if (panelName == "quick") showQuick() } }
        tile(R.drawable.ic_dnd, "Do Not Disturb", dndOn()) { on -> HelperLink.call({ it.dnd(on) }) { status() } }
        col.addView(tiles, ui.lp(Ui.MATCH, Ui.WRAP, b = 18))
        val am = app.getSystemService(AudioManager::class.java)
        val vol = ui.row(); vol.addView(ui.icon(R.drawable.ic_volume), ui.lp(20, 20, l = 8, r = 8))
        vol.addView(SeekBar(ctx).apply {
            max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC); progress = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            progressTintList = android.content.res.ColorStateList.valueOf(ui.accent); thumbTintList = progressTintList
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, user: Boolean) { if (user) try { am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) } catch (_: SecurityException) {} }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }, ui.lp(0, 36, 1f))
        col.addView(vol, ui.lp(Ui.MATCH, Ui.WRAP, b = 10))
        val foot = ui.row(); foot.addView(ui.label("Battery ${battery.text}", 12f, ui.sub), ui.lp(Ui.WRAP, Ui.WRAP, l = 8)); if (bolt.visibility == View.VISIBLE) foot.addView(ui.icon(R.drawable.ic_bolt, ui.sub), ui.lp(12, 12, l = 3)); foot.addView(View(ctx), ui.lp(0, 1, 1f))
        foot.addView(ui.button("Sound output") { PersonalizeActivity.open(app, "sound") }, ui.lp(Ui.WRAP, Ui.WRAP, r = 6)); foot.addView(ui.button("DOP Settings") { closePanel(); PersonalizeActivity.open(app, "display") }); col.addView(foot)
        show("quick", col, ui.dp(360), Ui.WRAP, place = aboveBar(Gravity.END))
    }

    private fun showNotifications() {
        val again = panelName == "notif"
        val col = ui.col().apply { setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12)) }
        val items = NotifListener.items()
        val head = ui.row(); head.addView(ui.label("Notifications", 14f, bold = true), ui.lp(0, Ui.WRAP, 1f, l = 8))
        if (items.isNotEmpty()) head.addView(ui.button("Clear all") { NotifListener.live?.cancelAllNotifications() })
        col.addView(head, ui.lp(Ui.MATCH, 40))
        val list = ui.col()
        if (NotifListener.live == null) {
            list.addView(ui.label("Allow notification access on the phone to see your notifications here.", 13f, ui.sub, lines = 3), ui.lp(Ui.MATCH, Ui.WRAP, l = 8, t = 8, r = 8, b = 10))
        } else if (items.isEmpty()) list.addView(ui.label("No new notifications", 13f, ui.sub).apply { gravity = Gravity.CENTER }, ui.lp(Ui.MATCH, 80))
        items.take(30).forEach { n ->
            val e = n.notification.extras
            val card = ui.col().apply { setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9)) }
            val top = ui.row(); apps.byPkg(n.packageName)?.let { top.addView(ImageView(ctx).apply { setImageDrawable(it.freshIcon()) }, ui.lp(16, 16, r = 8)); top.addView(ui.label(it.label, 11f, ui.sub), ui.lp(0, Ui.WRAP, 1f)) }
                ?: top.addView(View(ctx), ui.lp(0, 1, 1f))
            top.addView(ui.icon(R.drawable.ic_close, ui.sub).apply { setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4)); contentDescription = "Dismiss"; ui.clickable(this); setOnClickListener { NotifListener.live?.cancelNotification(n.key) } }, ui.lp(22, 22))
            card.addView(top)
            e.getCharSequence("android.title")?.let { card.addView(ui.label(it, 13f, bold = true), ui.lp(Ui.MATCH, Ui.WRAP, t = 4)) }
            e.getCharSequence("android.text")?.let { card.addView(ui.label(it, 12f, ui.sub, lines = 3)) }
            ui.clickable(card, 6, ui.card); card.setOnClickListener { n.notification.contentIntent?.let(::openPending) }
            list.addView(card, ui.lp(Ui.MATCH, Ui.WRAP, b = 6))
        }
        col.addView(ScrollView(ctx).apply { addView(list) }, ui.lp(Ui.MATCH, 0, 1f))
        show("notif", col, ui.dp(360), minOf(ui.dp(if (items.isEmpty()) 170 else 560), work().height() - ui.dp(24)), !again, aboveBar(Gravity.END))
    }

    private fun showCalendar() {
        val col = ui.col().apply { setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(10)) }
        val big = ui.col().apply { setPadding(ui.dp(8), 0, 0, 0) }
        val t = ui.label(Clock.time(app, prefs), 26f); big.addView(t)
        val today = java.time.LocalDate.now()
        big.addView(ui.label(java.text.DateFormat.getDateInstance(java.text.DateFormat.FULL).format(Date()) + if (prefs.weeks) "  ·  week ${Clock.week(today)}" else "", 12.5f, ui.sub), ui.lp(Ui.WRAP, Ui.WRAP, t = 2)); col.addView(big, ui.lp(Ui.MATCH, Ui.WRAP, b = 10))
        col.addView(MonthView(ui, prefs) { d ->
            val ms = d.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            open(Intent(Intent.ACTION_VIEW, Uri.parse("content://com.android.calendar/time/$ms")))
        })
        val foot = ui.row(Gravity.END); foot.addView(ui.button("Date and time settings") { closePanel(); PersonalizeActivity.open(app, "time") }); col.addView(foot, ui.lp(Ui.MATCH, Ui.WRAP, t = 8))
        show("calendar", col, ui.dp(350), Ui.WRAP, place = aboveBar(Gravity.END))
        val run = object : Runnable { override fun run() { if (panelName == "calendar") { t.text = Clock.time(app, prefs); main.postDelayed(this, 1000) } } }; main.post(run)
    }

    private fun openPending(p: PendingIntent) {
        closePanel()
        val o = window().apply {
            launchBounds = nextBounds()
            @Suppress("DEPRECATION") setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        }
        try { p.send(ctx, 0, null, null, null, null, o.toBundle().apply { putInt("android.activity.windowingMode", FREEFORM) }) } catch (e: Exception) { toast("Could not open that") }
    }

    private var tasksKey = ""
    private fun showTasks(refresh: Boolean) {
        val key = wins.joinToString { "${it.id}" }
        if (refresh && key == tasksKey) return
        tasksKey = key
        val col = ui.col().apply { setPadding(ui.dp(24), ui.dp(22), ui.dp(24), ui.dp(22)) }
        col.addView(ui.label(if (wins.isEmpty()) "No open windows" else "Open windows", 16f, bold = true).apply { gravity = Gravity.CENTER }, ui.lp(Ui.MATCH, Ui.WRAP, b = if (wins.isEmpty()) 0 else 16))
        val cols = minOf(4, maxOf(1, wins.size), ((screen().width() - ui.dp(96)) / ui.dp(272)).coerceAtLeast(1))
        val grid = GridLayout(ctx).apply { columnCount = cols }
        wins.forEach { w -> grid.addView(windowCard(w, true) { closePanel(); focus(w) }, GridLayout.LayoutParams().apply { width = ui.dp(260); setMargins(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6)) }) }
        if (wins.isNotEmpty()) col.addView(ScrollView(ctx).apply { addView(FrameLayout(ctx).apply { addView(grid, FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.CENTER)) }) }, ui.lp(Ui.MATCH, Ui.WRAP))
        show("tasks", col, ui.dp(maxOf(300, cols * 272 + 48)), Ui.WRAP, !refresh) { gravity = Gravity.CENTER }
    }

    private val shots = HashMap<Int, android.graphics.Bitmap>()
    /** A window as a card, with a live picture of it when Android gives one. */
    private fun windowCard(w: Win, close: Boolean, act: () -> Unit): View {
        val a = apps.byPkg(w.pkg); val card = ui.col()
        val top = ui.row().apply { setPadding(ui.dp(10), ui.dp(4), ui.dp(4), ui.dp(4)) }
        a?.let { top.addView(ImageView(ctx).apply { setImageDrawable(it.freshIcon()) }, ui.lp(18, 18, r = 8)) }
        top.addView(ui.label(w.title?.takeIf { it.isNotBlank() } ?: a?.label ?: "App", 12f), ui.lp(0, Ui.WRAP, 1f))
        top.addView(ui.icon(R.drawable.ic_close).apply { setPadding(ui.dp(7), ui.dp(7), ui.dp(7), ui.dp(7)); contentDescription = "Close"; if (close) { ui.clickable(this); setOnClickListener { need { it.close(w.id) } } } else visibility = View.INVISIBLE }, ui.lp(28, 28))
        card.addView(top)
        val pic = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_INSIDE; setPadding(ui.dp(8), 0, ui.dp(8), ui.dp(8)) }
        fun picture(b: android.graphics.Bitmap) { pic.scaleType = ImageView.ScaleType.FIT_CENTER; pic.setImageBitmap(b) }
        shots[w.id]?.let { picture(it) } ?: pic.setImageDrawable(a?.let { x -> android.graphics.drawable.InsetDrawable(x.freshIcon(), ui.dp(46)) })
        HelperLink.slow({ it.snapshot(w.id, 480) }) { b -> if (b != null) { shots[w.id] = b; picture(b) } }
        card.addView(pic, ui.lp(Ui.MATCH, 140))
        ui.clickable(card, 8, ui.card); card.setOnClickListener { act() }
        if (a != null) ui.onContext(card) { x, y -> appMenu(a, x, y, w) }
        return card
    }

    // ---------- context menus ----------

    private fun menu(x: Float, y: Float, items: List<Pair<String, () -> Unit>?>, snapFor: Win? = null) {
        val col = ui.col().apply { setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4)) }
        if (snapFor != null && prefs.snapBar) {
            val r = ui.row()
            listOf("◧" to LEFT, "◨" to RIGHT, "◰" to TOP_LEFT, "◳" to TOP_RIGHT, "◱" to BOTTOM_LEFT, "◲" to BOTTOM_RIGHT, "■" to MAX).forEach { (s, where) ->
                r.addView(ui.label(s, 20f).apply { gravity = Gravity.CENTER; ui.clickable(this); setOnClickListener { closePop(); closePanel(); snap(snapFor, where) } }, ui.lp(0, 36, 1f))
            }
            col.addView(r, ui.lp(Ui.MATCH, Ui.WRAP)); col.addView(View(ctx).apply { setBackgroundColor(ui.line) }, ui.lp(Ui.MATCH, 1, t = 4, b = 4))
        }
        items.forEach { it2 ->
            if (it2 == null) col.addView(View(ctx).apply { setBackgroundColor(ui.line) }, ui.lp(Ui.MATCH, 1, t = 4, b = 4))
            else col.addView(ui.label(it2.first).apply {
                setPadding(ui.dp(12), 0, ui.dp(12), 0); gravity = Gravity.CENTER_VERTICAL; ui.clickable(this, 5); setOnClickListener { closePop(); it2.second(); if (panelName == "start") startAgain?.invoke() }
            }, ui.lp(Ui.MATCH, 32))
        }
        popup(col, x, y, 250, true)
    }
    private fun popup(col: View, x: Float, y: Float, wide: Int, keys: Boolean) {
        val w = ui.dp(wide)
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val s = screen(); closePop()
        if (panelName != "start" && panelName != "tasks") closePanel() // from Start and Task view the menu opens on top
        val root = object : FrameLayout(ctx) {
            override fun dispatchKeyEvent(e: KeyEvent): Boolean { if (e.keyCode == KeyEvent.KEYCODE_ESCAPE || e.keyCode == KeyEvent.KEYCODE_BACK) { if (e.action == KeyEvent.ACTION_UP) closePop(); return true }; return super.dispatchKeyEvent(e) }
            override fun dispatchTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) { closePop(); return true }; return super.dispatchTouchEvent(e) }
        }
        root.background = ui.round(ui.panel, 9, true); ui.clip(root, 9); root.addView(col, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        pop = root; popKind = "menu"
        wm.addView(root, params(w, Ui.WRAP, keys).apply {
            title = "DOP menu"; gravity = Gravity.TOP or Gravity.START
            this.x = x.toInt().coerceIn(ui.dp(4), maxOf(ui.dp(4), s.width() - w - ui.dp(4)))
            this.y = (if (y + col.measuredHeight > work().bottom - ui.dp(4)) y.toInt() - col.measuredHeight - ui.dp(6) else y.toInt()).coerceAtLeast(ui.dp(4))
            popAt.set(this.x - ui.dp(6), this.y - ui.dp(12), this.x + w + ui.dp(6), this.y + col.measuredHeight + ui.dp(6))
        })
    }
    private var popKind = ""; private var popFor = 0; private val popAt = Rect()
    private var pop: View? = null; private var popClosed = 0L
    private fun closePop() { val p = pop ?: return; pop = null; popKind = ""; popClosed = SystemClock.uptimeMillis(); try { wm.removeViewImmediate(p) } catch (_: Exception) {} }

    fun appMenu(a: AppItem, x: Float, y: Float, of: Win? = null) {
        val w = of ?: wins.firstOrNull { it.pkg == a.pkg }
        fun pin(where: String, name: String) = (if (apps.isPinned(where, a)) "Unpin from $name" else "Pin to $name") to {
            val off = apps.isPinned(where, a); apps.togglePin(where, a)
            if (off && where == "bar" && wins.any { it.pkg == a.pkg }) toast("${a.label} is unpinned. It leaves the taskbar when you close its window.")
        }
        val items = mutableListOf<Pair<String, () -> Unit>?>(
            (if (w == null) "Open" else "Bring to front") to { closePanel(); launch(a) },
            if (a.pkg == "dop:FilesActivity") "New window" to { FilesActivity.open(app) } else null, pin("bar", "taskbar"), pin("start", "Start"), pin("desktop", "desktop"), null,
            "App info" to { closePanel(); PersonalizeActivity.open(app, "app:${a.pkg}") },
            "Uninstall" to { closePanel(); open(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", a.pkg, null))) })
        if (a.own) { items.removeAt(items.size - 1); items.removeAt(items.size - 1); items.removeAt(items.size - 1) }
        if (a.pkg != "dop:FilesActivity") items.removeAt(1)
        if (w != null) { items += null; items += "Full screen" to { goFullscreen(w) }; items += "Minimize" to { need { it.minimize(w.id) } }; items += "Close window" to { need { it.close(w.id) } } }
        menu(x, y, items, w)
    }

    private fun barMenu(x: Float) = menu(x, screen().bottom - ui.dp(BAR_DP).toFloat(), listOf(
        "Task view" to { showTasks(false) }, "Show desktop" to { showDesktop() },
        null, "Taskbar settings" to { PersonalizeActivity.open(app, "taskbar") }))

    fun desktopMenu(x: Float, y: Float) = menu(x, y, listOf(
        "Refresh" to { DesktopService.notifyUi() }, "Next background picture".takeIf { slides.isNotEmpty() }?.let { it to { nextSlide() } }, null,
        "File Explorer" to { FilesActivity.open(app) }, (if (prefs.showIcons) "Hide desktop icons" else "Show desktop icons") to { prefs.showIcons = !prefs.showIcons; DesktopService.notifyUi() },
        "Sort icons by name" to { DesktopActivity.sort(app, apps.pins("desktop")) }, null,
        "Icon size  ›" to { iconMenu(x, y) }, null, "Display settings" to { PersonalizeActivity.open(app, "display") }, "Personalize" to { PersonalizeActivity.open(app, "background") }, "DOP Settings" to { PersonalizeActivity.open(app, "about") })
        .let { l -> if (slides.isEmpty()) l.filterIndexed { i, _ -> i != 1 } else l })

    // ---------- slideshow and screen saver ----------

    private var slides: List<String> = emptyList(); private var slide = 0; private var slideAt = 0L; private var slideFolder = ""
    private fun nextSlide() { slide++; slideAt = SystemClock.uptimeMillis(); DesktopService.notifyUi() }

    /** The background to paint now; a slideshow turns into its current picture. */
    fun wallNow(): String { val w = Wall.paper(prefs); return if (w.startsWith("slides:")) slides.getOrNull(slide % maxOf(1, slides.size))?.let { "image:$it" } ?: "art:bloom" else w }

    fun wallChanged() {
        val w = Wall.paper(prefs); val f = if (w.startsWith("slides:")) w.substring(7) else ""
        if (f == slideFolder) return
        slideFolder = f; slides = emptyList(); slide = 0
        if (f.isNotEmpty()) Wall.later { val l = Wall.pictures(f).shuffled(); main.post { if (alive && slideFolder == f) { slides = l; slideAt = SystemClock.uptimeMillis(); DesktopService.notifyUi() } } }
    }

    /** Many apps only get visible title bar buttons from ColorOS when they are dark. The phone's own setting comes back afterwards. */
    fun darkApps(on: Boolean) {
        val now = app.getSystemService(android.app.UiModeManager::class.java).nightMode
        if (on) {
            if (now == android.app.UiModeManager.MODE_NIGHT_YES) return
            if (now == android.app.UiModeManager.MODE_NIGHT_NO) { prefs.nightTaken = true; HelperLink.call({ it.nightMode(true) }) } // a schedule is left alone
        } else restoreNight(app)
    }

    private var saver: View? = null; private var saverAt = 0L
    fun startSaver() {
        if (saver != null || !alive) return
        closePanel()
        val v = object : FrameLayout(ctx) {
            private var x0 = -1f; private var y0 = 0f
            private fun moved(e: MotionEvent) { if (x0 < 0) { x0 = e.rawX; y0 = e.rawY } else if (kotlin.math.abs(e.rawX - x0) + kotlin.math.abs(e.rawY - y0) > ui.dp(12)) stopSaver() }
            override fun dispatchTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_DOWN && SystemClock.uptimeMillis() - saverAt > 500) stopSaver(); return true }
            override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean { if (SystemClock.uptimeMillis() - saverAt > 500) { if (e.actionMasked == MotionEvent.ACTION_SCROLL) stopSaver() else moved(e) }; return true }
            override fun dispatchKeyEvent(e: KeyEvent): Boolean { if (SystemClock.uptimeMillis() - saverAt > 500) stopSaver(); return true }
        }
        val kind = prefs.saver.let { if (it == "none") "bubbles" else it }
        v.addView(SaverView(ctx, kind, prefs.saverFolder), FrameLayout.LayoutParams(-1, -1)); v.isFocusable = true; v.isFocusableInTouchMode = true
        v.pointerIcon = android.view.PointerIcon.getSystemIcon(ctx, android.view.PointerIcon.TYPE_NULL)
        saver = v; saverAt = SystemClock.uptimeMillis()
        wm.addView(v, params(Ui.MATCH, Ui.MATCH, true).apply { title = "DOP screen saver" }); v.requestFocus()
    }
    fun stopSaver() { val v = saver ?: return; saver = null; try { wm.removeViewImmediate(v) } catch (_: Exception) {} }

    /** Runs every few seconds. */
    private fun rest() {
        if (slides.size > 1 && SystemClock.uptimeMillis() - slideAt > prefs.slideMin * 60_000L) nextSlide()
        if (prefs.saver == "none" && saver == null) return
        HelperLink.call({ it.idleMs() }) { ms ->
            if (!alive || ms == null || ms < 0) return@call
            if (saver == null && ms > prefs.saverMin * 60_000L && !app.getSystemService(AudioManager::class.java).isMusicActive) startSaver()
            else if (saver != null && ms < SystemClock.uptimeMillis() - saverAt - 1000 && SystemClock.uptimeMillis() - saverAt > 3000) stopSaver()
        }
    }

    private fun iconMenu(x: Float, y: Float) {
        fun size(v: Int): () -> Unit = { prefs.iconPx = v; DesktopService.notifyUi(); iconMenu(x, y) } // stays open, to click more than once
        menu(x, y, listOf("Bigger" to size(prefs.iconPx + 8), "Smaller" to size(prefs.iconPx - 8), null) + listOf("Small" to 32, "Medium" to 44, "Large" to 64, "Extra large" to 88).map { (n, v) -> (if (prefs.iconPx == v) "✓  $n" else n) to size(v) })
    }
    private var base = display.let { app.createDisplayContext(it).resources.configuration.densityDpi }
    fun applyScale() { val d = if (prefs.scale == 100) 0 else base * prefs.scale / 100; need { it.setDensity(display.displayId, d) } }
    /** The desktop got another resolution: its natural text size changes with it. */
    fun resized() { val b = wm.maximumWindowMetrics.bounds; main.postDelayed({ val m = wm.maximumWindowMetrics.bounds; base = (160 * minOf(m.width(), m.height()) / 1080).coerceIn(120, 400); if (prefs.scale != 100) applyScale(); sizeMaybeChanged() }, if (b == size) 600 else 100) }

    companion object {
        /** Also called at start-up, in case DOP was stopped before it could put the setting back. */
        fun restoreNight(c: Context) { val p = Prefs(c); if (p.nightTaken) HelperLink.call({ it.nightMode(false); true }) { if (it == true) p.nightTaken = false } }
        fun area(f: Rect, where: Int): Rect { val mx = f.centerX(); val my = f.centerY(); val a = f.left + f.width() / 3; val b = f.left + f.width() * 2 / 3; return when (where) {
            LEFT -> Rect(f.left, f.top, mx, f.bottom); RIGHT -> Rect(mx, f.top, f.right, f.bottom)
            TOP_LEFT -> Rect(f.left, f.top, mx, my); TOP_RIGHT -> Rect(mx, f.top, f.right, my); BOTTOM_LEFT -> Rect(f.left, my, mx, f.bottom); BOTTOM_RIGHT -> Rect(mx, my, f.right, f.bottom)
            WIDE_LEFT -> Rect(f.left, f.top, b, f.bottom); THIRD_RIGHT -> Rect(b, f.top, f.right, f.bottom); THIRD_LEFT -> Rect(f.left, f.top, a, f.bottom); THIRD_MID -> Rect(a, f.top, b, f.bottom); WIDE_RIGHT -> Rect(a, f.top, f.right, f.bottom)
            else -> f
        } }
        const val WIDE_LEFT = 8; const val THIRD_RIGHT = 9; const val THIRD_LEFT = 10; const val THIRD_MID = 11; const val WIDE_RIGHT = 12
        /** Complete layouts; the first one that has a part is used when that part is chosen on its own. */
        val PLANS by lazy { listOf(listOf(LEFT, RIGHT), listOf(WIDE_LEFT, THIRD_RIGHT), listOf(THIRD_LEFT, WIDE_RIGHT), listOf(THIRD_LEFT, THIRD_MID, THIRD_RIGHT), listOf(LEFT, TOP_RIGHT, BOTTOM_RIGHT), listOf(TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT)) }
        const val BAR_DP = 48; const val FREEFORM = 5
        const val LEFT = 1; const val RIGHT = 2; const val TOP_LEFT = 3; const val TOP_RIGHT = 4; const val BOTTOM_LEFT = 5; const val BOTTOM_RIGHT = 6; const val MAX = 7
    }
}

/** Wi-Fi arcs or mobile bars, filled up to [level] (0 to 4). */
private class Signal(private val wifi: Boolean, private val level: Int, private val color: Int, private val size: Int) : android.graphics.drawable.Drawable() {
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds; val u = b.width() / 16f; val x = b.left.toFloat(); val y = b.top.toFloat()
        fun tone(on: Boolean) { p.color = color; p.alpha = if (on) 255 else 75 }
        if (wifi) {
            tone(level >= 1); p.style = android.graphics.Paint.Style.FILL; c.drawCircle(x + 8 * u, y + 13 * u, 1.6f * u, p)
            p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 1.7f * u; p.strokeCap = android.graphics.Paint.Cap.ROUND
            for (i in 1..3) { tone(level > i); val r = (1.2f + i * 3.1f) * u; c.drawArc(x + 8 * u - r, y + 13 * u - r, x + 8 * u + r, y + 13 * u + r, 225f, 90f, false, p) }
        } else { p.style = android.graphics.Paint.Style.FILL; for (i in 0..3) { tone(level > i); c.drawRoundRect(x + (1 + i * 3.7f) * u, y + (11 - i * 2.8f) * u, x + (3.7f + i * 3.7f) * u, y + 14 * u, u * .7f, u * .7f, p) } }
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
