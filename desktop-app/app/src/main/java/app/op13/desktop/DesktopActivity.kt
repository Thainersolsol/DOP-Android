package app.op13.desktop

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout

/** The desktop background with its icons. Lives below every app window on the monitor. */
class DesktopActivity : Activity() {
    private val refresh = { build() }
    private var root0: View? = null
    private var lastRows = 8
    private var wall: WallView? = null; private var wallKey = ""

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (display?.displayId == 0) { finish(); return }
        window.setDecorFitsSystemWindows(false)
        DesktopService.uiListeners += refresh
        live = this
        build()
    }

    companion object {
        /** Saved places first; an icon without one, or whose place is not on this screen, takes the first free cell, column by column. */
        private fun place(p: Prefs, keys: List<String>, cols: Int, rows: Int): Map<String, Pair<Int, Int>> {
            val saved = p.list("grid")?.mapNotNull { l -> l.split("|").takeIf { it.size == 3 }?.let { it[0] to ((it[1].toIntOrNull() ?: -1) to (it[2].toIntOrNull() ?: -1)) } }?.toMap() ?: emptyMap()
            val out = LinkedHashMap<String, Pair<Int, Int>>(); val used = HashSet<Pair<Int, Int>>()
            keys.forEach { k -> saved[k]?.takeIf { it.first in 0 until cols && it.second in 0 until rows && used.add(it) }?.let { out[k] = it } }
            val free = (0 until cols).asSequence().flatMap { c -> (0 until rows).asSequence().map { c to it } }.filter { it !in used }.iterator()
            keys.forEach { k -> if (k !in out && free.hasNext()) out[k] = free.next() }
            return out
        }
        fun sort(c: android.content.Context, items: List<AppItem>) { // straight down the left side, in columns
            val rows = maxOf(1, live?.lastRows ?: 8)
            Prefs(c).save("grid", items.sortedBy { it.label.lowercase() }.mapIndexed { i, a -> "${a.key}|${i / rows}|${i % rows}" }); DesktopService.notifyUi()
        }
        private var live: DesktopActivity? = null
        fun on(displayId: Int) = live?.display?.displayId == displayId
        /** Android brings a window to the front when it is clicked. The desktop must stay behind the others, so it only takes focus when it is alone. */
        fun alone(yes: Boolean) { live?.window?.let { w -> val f = android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE; if ((w.attributes.flags and f == 0) != yes) { if (yes) w.clearFlags(f) else w.addFlags(f) } } }
    }

    override fun onDestroy() { if (live === this) live = null; DesktopService.uiListeners -= refresh; super.onDestroy() }

    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        window.insetsController?.apply {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsets.Type.systemBars())
        }
    }

    @Deprecated("Deprecated in Java") override fun onBackPressed() {}

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        // Typing on the empty desktop opens Start and searches, as Windows does.
        val ch = e.unicodeChar
        if (ch > 32 && !e.isCtrlPressed && !e.isAltPressed) { DesktopService.session?.openStart(ch.toChar().toString()); return true }
        return super.onKeyDown(code, e)
    }

    private fun build() {
        val prefs = Prefs(this)
        val ui = Ui(this, prefs.dark, prefs.accent)
        val root = FrameLayout(this)
        val s = DesktopService.session
        val paper = s?.wallNow() ?: Wall.paper(prefs)
        // Drawn here too: a window that shows the system wallpaper is faded to black by Android whenever an app opens.
        run {
            val key = "$paper|${prefs.dark}|${prefs.fit}"
            val w = wall?.takeIf { wallKey == key } ?: WallView(this, paper, prefs.dark, prefs.fit).also { wall = it; wallKey = key }
            (w.parent as? ViewGroup)?.removeView(w); root.addView(w, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        }
        val pic = prefs.iconPx; val cellH = pic + 52; val dark = Wall.bright(prefs)
        val cw = ui.dp(maxOf(88, pic + 24)); val ch = ui.dp(cellH); val x0 = ui.dp(8); val y0 = ui.dp(12)
        val cols = maxOf(1, (resources.displayMetrics.widthPixels - x0) / cw); val rows = maxOf(1, (resources.displayMetrics.heightPixels - y0 - ui.dp(Session.BAR_DP)) / ch)
        ui.onContext(root) { x, y -> DesktopService.session?.desktopMenu(x, y) }
        root.setOnClickListener { DesktopService.session?.closePanel() }
        lastRows = rows
        val shown = s?.apps?.takeIf { prefs.showIcons }?.pins("desktop") ?: emptyList()
        val spots = place(prefs, shown.map { it.key }, cols, rows)
        shown.forEach { a ->
            val cell = ui.col().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(ui.dp(4), ui.dp(8), ui.dp(4), 0) }
            cell.addView(ui.icon(R.drawable.ic_app, null).apply { setImageDrawable(a.freshIcon()) }, ui.lp(pic, pic))
            val darkText = dark
            cell.addView(ui.label(a.label, 12f, if (darkText) 0xFF10203A.toInt() else 0xFFFFFFFF.toInt(), lines = 2).apply {
                gravity = Gravity.CENTER; if (!darkText) setShadowLayer(4f, 0f, 1f, 0xCC000000.toInt())
            }, ui.lp(Ui.WRAP, Ui.WRAP, t = 4))
            ui.clickable(cell)
            cell.setOnClickListener { s?.launch(a) }
            val home = spots[a.key] ?: return@forEach
            var dx = 0f; var dy = 0f; var moving = false
            ui.onContext(cell, touch = { e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; moving = false; false }
                    MotionEvent.ACTION_MOVE -> {
                        if (!moving && kotlin.math.abs(e.rawX - dx) + kotlin.math.abs(e.rawY - dy) > ui.dp(8)) { moving = true; cell.cancelLongPress(); cell.isPressed = false; cell.bringToFront(); cell.alpha = .75f }
                        if (moving) { cell.translationX = e.rawX - dx; cell.translationY = e.rawY - dy }
                        moving
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (moving) {
                            cell.alpha = 1f
                            val c2 = ((cell.x + cw / 2f - x0) / cw).toInt().coerceIn(0, cols - 1); val r2 = ((cell.y + ch / 2f - y0) / ch).toInt().coerceIn(0, rows - 1)
                            // Dropped on another icon, the two change places.
                            val all = HashMap(spots); all.entries.firstOrNull { it.value == (c2 to r2) }?.setValue(home); all[a.key] = c2 to r2
                            prefs.save("grid", all.map { (k, v) -> "$k|${v.first}|${v.second}" }); cell.post { build() }
                        }
                        moving
                    }
                    else -> false
                }
            }) { x, y -> s?.appMenu(a, x, y) }
            root.addView(cell, FrameLayout.LayoutParams(cw, ch).apply { leftMargin = x0 + home.first * cw; topMargin = y0 + home.second * ch })
        }
        // Lies exactly under the taskbar, and only shows when Android hides it because of one of its protected pages.
        val strip = ui.row().apply { setBackgroundColor(ui.bar or (255 shl 24)); setPadding(ui.dp(16), 0, ui.dp(12), 0); isClickable = true }
        strip.addView(ui.label("Android hides the taskbar and menus while a protected page is open.", 13f), ui.lp(0, Ui.WRAP, 1f))
        strip.addView(ui.button("Close that page", true) { DesktopService.session?.closeProtected() }, ui.lp(Ui.WRAP, 34))
        root.addView(strip, FrameLayout.LayoutParams(Ui.MATCH, ui.dp(Session.BAR_DP), android.view.Gravity.BOTTOM))
        // Added to the window itself, so the desktop does not jump when the status bar appears.
        (root0?.parent as? ViewGroup)?.removeView(root0)
        root0 = root
        (window.decorView as ViewGroup).addView(root, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        window.insetsController?.setSystemBarsAppearance(if (dark) 8 else 0, 8) // 8: dark clock and icons
    }
}
