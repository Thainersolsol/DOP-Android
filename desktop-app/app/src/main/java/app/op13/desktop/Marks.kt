package app.op13.desktop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * Makes the title bar buttons visible. ColorOS draws them at 20% strength, white on white for some apps, because it
 * never learns which window is active. The title bar itself stays Android's and handles every click and drag; this only
 * paints the three symbols over it, and is hidden while a mouse button is down, so it can never lag behind a window.
 */
class Marks(private val ctx: Context, private val wm: WindowManager, private val look: (List<Rect>, (IntArray?) -> Unit) -> Unit) {
    private val density get() = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = (v * density + .5f).toInt()
    private val main = Handler(Looper.getMainLooper())
    private val views = HashMap<Int, Mark>()
    private var held = false
    private var wins: List<Win> = emptyList(); private var last: Map<Int, Rect> = emptyMap()
    private var work = Rect()
    private val light = HashMap<Int, Boolean>() // measured on the screen, because apps often report a wrong colour
    private var lookedAt = 0L; private var looking = false; private var lookedFor = ""; private var changedAt = 0L

    /** Reads the colour behind the buttons when something changed, and every two seconds for apps that change by themselves. */
    private fun measure(areas: List<Pair<Int, Rect>>) {
        val now = android.os.SystemClock.uptimeMillis(); val key = areas.joinToString { "${it.first}${it.second}" }
        if (areas.isEmpty() || looking || key == lookedFor && now - lookedAt < (if (now - changedAt < 1500) 350 else 2000)) return
        if (key != lookedFor) changedAt = now
        looking = true; lookedAt = now; lookedFor = key
        look(areas.map { it.second }) { c -> looking = false; if (c != null && c.size == areas.size && !held) { areas.forEachIndexed { i, (id, _) -> if (c[i] != 0) light[id] = Color.luminance(c[i]) > .22f }; paint(false) } }
    }

    /** [front] first. A window only gets its symbols once it has stood still for one round. */
    fun update(front: List<Win>, area: Rect) {
        wins = front.filter { it.visible && it.mode == Session.FREEFORM }; work = area
        light.keys.retainAll(wins.map { it.id }.toSet())
        if (!held) paint(true)
        last = wins.associate { it.id to it.bounds }
    }

    fun pointer(down: Boolean) {
        main.removeCallbacksAndMessages(null)
        if (down) { held = true; hideAll() } else main.postDelayed({ held = false }, 60)
    }
    /** For changes made from the keyboard or the taskbar. */
    fun pause() { hideAll(); last = emptyMap() }
    fun clear() { main.removeCallbacksAndMessages(null); views.values.forEach { try { wm.removeViewImmediate(it) } catch (_: Exception) {} }; views.clear() }
    private fun hideAll() = views.values.forEach { it.visibility = View.GONE }

    private fun paint(check: Boolean) {
        val seen = HashSet<Int>(); val areas = ArrayList<Pair<Int, Rect>>()
        wins.forEachIndexed { i, w ->
            val b = w.bounds; val r = Rect(b.right - dp(W), b.top, b.right, b.top + dp(H))
            if (last[w.id] != b || b.width() < dp(W + 40) || wins.take(i).any { Rect.intersects(it.bounds, r) } || r.right > work.right + 1 || r.bottom > work.bottom) return@forEachIndexed
            seen += w.id; areas += w.id to r
            val v = views[w.id]
            if (v == null) { val n = Mark(); n.set(w, i == 0); views[w.id] = n; try { wm.addView(n, params(r)) } catch (_: Exception) { views.remove(w.id) } }
            else { v.set(w, i == 0); val l = v.layoutParams as WindowManager.LayoutParams; if (l.x != r.left || l.y != r.top || l.width != r.width() || l.height != r.height()) { l.x = r.left; l.y = r.top; l.width = r.width(); l.height = r.height(); wm.updateViewLayout(v, l) }; v.visibility = View.VISIBLE }
        }
        if (check) measure(areas)
        views.filterKeys { it !in seen }.forEach { (id, v) -> v.visibility = View.GONE; if (wins.none { it.id == id }) { views.remove(id); try { wm.removeViewImmediate(v) } catch (_: Exception) {} } }
    }

    private fun params(r: Rect) = WindowManager.LayoutParams(r.width(), r.height(), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START; x = r.left; y = r.top; setFitInsetsTypes(0); windowAnimations = 0; title = "DOP buttons"
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        alpha = .79f // clicks pass through to the real buttons only below 80%
    }

    private inner class Mark : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private var color = 0
        fun set(w: Win, active: Boolean) { val c = if (light[w.id] ?: w.lightBar) Color.BLACK else Color.WHITE; val n = if (active) c else (c and 0xFFFFFF) or (0x80 shl 24); if (n != color) { color = n; invalidate() } }
        override fun onDraw(c: Canvas) {
            p.color = color; p.strokeWidth = 1.9f * density; val y = height / 2f; val r = 6f * density
            fun x(k: Int) = width - (22f + 43.5f * k) * density
            x(0).let { c.drawLine(it - r, y - r, it + r, y + r, p); c.drawLine(it - r, y + r, it + r, y - r, p) }
            x(1).let { c.drawRect(it - r, y - r, it + r, y + r, p) }
            x(2).let { c.drawLine(it - r, y + r * .75f, it + r, y + r * .75f, p) }
        }
    }

    private companion object { const val W = 132f; const val H = 42f }
}
