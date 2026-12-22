package app.op13.desktop

import android.annotation.SuppressLint
import android.content.Context
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Colours the task manager needs, so that it fits both the desktop and the phone app. */
class Palette(val text: Int, val sub: Int, val card: Int, val accent: Int, val track: Int, val warn: Int, val radius: Int, val stroke: Boolean)

/** Temperatures, processor, memory and the apps that use them. Updates by itself while it is visible. */
@SuppressLint("ViewConstructor", "SetTextI18n")
class TaskManager(c: Context, private val ui: Ui, private val p: Palette = Palette(ui.text, ui.sub, ui.card, ui.accent, ui.line, 0xFFD9534F.toInt(), 6, true)) : LinearLayout(c) {
    private val main = Handler(Looper.getMainLooper()); private var on = false; private var byCpu = false; private var last: Bundle? = null
    private val meters = ui.row(Gravity.TOP); private val temps = ui.row(Gravity.TOP); private val list = ui.col(); private val note = ui.label("Measuring…", 13f, p.sub, lines = 3)
    private val la = c.packageManager; private val names = HashMap<Int, Triple<String, String, android.graphics.drawable.Drawable?>?>()
    private val again = Runnable { load() }

    init {
        orientation = VERTICAL
        head("Temperature"); addView(temps, ui.lp(Ui.MATCH, Ui.WRAP, b = 10)); head("Performance"); addView(meters, ui.lp(Ui.MATCH, Ui.WRAP, b = 10))
        val h = ui.row(); h.addView(ui.label("Running apps", 15f, p.text, true), ui.lp(0, Ui.WRAP, 1f))
        h.addView(ui.label("Sort: memory", 13f, p.accent, true).apply { gravity = Gravity.CENTER; setPadding(ui.dp(12), 0, ui.dp(12), 0); isClickable = true; setOnClickListener { byCpu = !byCpu; text = if (byCpu) "Sort: processor" else "Sort: memory"; last?.let(::paint) } }, ui.lp(Ui.WRAP, 40)); addView(h, ui.lp(Ui.MATCH, 44))
        addView(note, ui.lp(Ui.MATCH, Ui.WRAP, b = 8)); addView(list); start()
    }
    private fun head(s: String) = addView(ui.label(s, 15f, p.text, true), ui.lp(Ui.MATCH, Ui.WRAP, t = 12, b = 8))
    fun start() { if (!on) { on = true; load() } }
    fun stop() { on = false; main.removeCallbacks(again) }
    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }

    private fun load() {
        if (!on) return
        HelperLink.slow({ it.stats() }) { b -> if (!on) return@slow; if (b != null) { last = b; paint(b) } else note.text = "Connect Shizuku to see this."; main.removeCallbacks(again); main.postDelayed(again, 2500) }
    }

    private fun tile(row: LinearLayout, name: String, value: String, part: Float, warn: Boolean) {
        val t = ui.col().apply { background = ui.round(p.card, p.radius, p.stroke); setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(12)) }
        t.addView(ui.label(name, 12f, p.sub)); t.addView(ui.label(value, 18f, if (warn) p.warn else p.text, true), ui.lp(Ui.WRAP, Ui.WRAP, t = 2, b = 8))
        val bar = LinearLayout(context).apply { background = ui.round(p.track, 2) }; val x = part.coerceIn(.02f, 1f)
        bar.addView(View(context).apply { background = ui.round(if (warn) p.warn else p.accent, 2) }, LayoutParams(0, -1, x)); bar.addView(View(context), LayoutParams(0, -1, 1 - x)); t.addView(bar, ui.lp(Ui.MATCH, 4))
        row.addView(t, ui.lp(0, Ui.WRAP, 1f, l = if (row.childCount == 0) 0 else 8))
    }

    private fun paint(b: Bundle) {
        temps.removeAllViews(); meters.removeAllViews(); list.removeAllViews()
        fun temp(n: String, k: String, hot: Float) { val v = b.getFloat(k); if (v > 0) tile(temps, n, "%.0f °C".format(v), v / 100, v >= hot) }
        temp("Battery", "battery", 43f); temp("Surface", "skin", 45f); temp("Processor", "cpu", 95f); temp("Graphics", "gpu", 95f)
        val total = b.getLong("memTotal") / 1048576f; val used = total - b.getLong("memFree") / 1048576f
        tile(meters, "Processor", "%.0f%%".format(b.getFloat("load")), b.getFloat("load") / 100, b.getFloat("load") > 90)
        tile(meters, "Memory", "%.1f / %.0f GB".format(used, total), if (total > 0) used / total else 0f, used / total > .93f)
        val ids = b.getIntArray("uids") ?: IntArray(0); val cpu = b.getFloatArray("appCpu")!!; val mem = b.getFloatArray("appMem")!!
        val rows = ids.indices.filter { known(ids[it]) != null }.sortedByDescending { if (byCpu) cpu[it] else mem[it] }.take(25)
        note.text = "Memory is approximate, because apps share parts of it. Stopping an app closes it; Android may start it again."
        rows.forEach { i ->
            val (label, pkg, icon) = known(ids[i])!!; val r = ui.row().apply { background = ui.round(p.card, p.radius, p.stroke); setPadding(ui.dp(12), ui.dp(7), ui.dp(6), ui.dp(7)) }
            r.addView(ImageView(context).apply { setImageDrawable(icon) }, ui.lp(28, 28, r = 12))
            val t = ui.col(); t.addView(ui.label(label, 14f, p.text)); t.addView(ui.label("%.0f MB   ·   %.1f%% processor".format(mem[i], cpu[i]), 12f, p.sub)); r.addView(t, ui.lp(0, Ui.WRAP, 1f))
            if (pkg != context.packageName && pkg != HelperLink.SHIZUKU) r.addView(ui.label("Stop", 13f, p.accent, true).apply { gravity = Gravity.CENTER; setPadding(ui.dp(14), 0, ui.dp(14), 0); contentDescription = "Stop $label"; ui.clickable(this, 18); setOnClickListener { (this as TextView).text = "…"; HelperLink.slow({ it.forceStop(pkg); true }) { main.removeCallbacks(again); load() } } }, ui.lp(Ui.WRAP, 36))
            list.addView(r, ui.lp(Ui.MATCH, Ui.WRAP, b = 6))
        }
    }
    /** Only apps the person can open: stopping parts of the system would only cause trouble. */
    private fun known(uid: Int): Triple<String, String, android.graphics.drawable.Drawable?>? = names.getOrPut(uid) {
        val pkg = la.getPackagesForUid(uid)?.firstOrNull { la.getLaunchIntentForPackage(it) != null } ?: return@getOrPut null
        try { val ai = la.getApplicationInfo(pkg, 0); Triple(la.getApplicationLabel(ai).toString(), pkg, la.getApplicationIcon(ai)) } catch (_: Exception) { null }
    }
}
