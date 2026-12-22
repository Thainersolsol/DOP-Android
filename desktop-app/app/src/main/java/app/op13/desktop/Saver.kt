package app.op13.desktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Animated screen savers. [photos] is the folder for the photo show. */
class SaverView(c: Context, private val kind: String, private val photos: String?) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rnd = Random(SystemClock.uptimeMillis())
    private var last = 0L; private var t = 0f
    private var floats = FloatArray(0)
    private val trail = ArrayDeque<FloatArray>()
    private var files: List<String> = emptyList(); private var a: Bitmap? = null; private var b: Bitmap? = null; private var since = 0L; private var busy = false; private var at = 0

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val u = minOf(w, h).toFloat(); trail.clear()
        floats = when (kind) {
            "bubbles" -> FloatArray(16 * 6) { val i = it / 6; val r = u * (.05f + (i % 5) * .014f); when (it % 6) { 0 -> r + rnd.nextFloat() * (w - 2 * r); 1 -> r + rnd.nextFloat() * (h - 2 * r); 2 -> (rnd.nextFloat() - .5f) * u * .28f; 3 -> (rnd.nextFloat() - .5f) * u * .28f; 4 -> r; else -> rnd.nextFloat() * 360 } }
            "stars" -> FloatArray(500 * 3) { when (it % 3) { 0, 1 -> rnd.nextFloat() * 2 - 1; else -> .05f + rnd.nextFloat() } }
            "mystify" -> FloatArray(16) { when (it % 4) { 0 -> rnd.nextFloat() * w; 1 -> rnd.nextFloat() * h; else -> (if (rnd.nextBoolean()) 1 else -1) * u * (.12f + rnd.nextFloat() * .16f) } }
            else -> FloatArray(0)
        }
        if (kind == "photos" && photos != null) Wall.later { val l = Wall.pictures(photos).shuffled(); post { files = l; next() } }
    }

    private fun next() {
        if (files.isEmpty() || busy || !isAttachedToWindow) return
        busy = true; val f = files[at++ % files.size]; val w = width; val h = height
        Wall.later { val n = Wall.decode(f, w, h); post { busy = false; if (n != null) { a = b; b = n; since = SystemClock.uptimeMillis() } } }
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis(); val dt = if (last == 0L) .016f else ((now - last) / 1000f).coerceAtMost(.1f); last = now; t += dt
        c.drawColor(Color.BLACK)
        val w = width.toFloat(); val h = height.toFloat(); val u = minOf(w, h); p.shader = null; p.style = Paint.Style.FILL; p.alpha = 255
        when (kind) {
            "bubbles" -> bubbles(c, w, h, dt)
            "stars" -> { val f = floats; for (i in 0 until f.size / 3) { val z0 = f[i * 3 + 2]; val z = z0 - dt * .22f; if (z <= .02f) { f[i * 3] = rnd.nextFloat() * 2 - 1; f[i * 3 + 1] = rnd.nextFloat() * 2 - 1; f[i * 3 + 2] = 1f; continue }
                f[i * 3 + 2] = z; val x = w / 2 + f[i * 3] / z * w / 3; val y = h / 2 + f[i * 3 + 1] / z * w / 3; p.color = Color.WHITE; p.alpha = ((1 - z) * 255).toInt().coerceIn(30, 255); p.strokeWidth = u / 1080 * (1 + (1 - z) * 2.5f)
                c.drawLine(x, y, w / 2 + f[i * 3] / z0 * w / 3, h / 2 + f[i * 3 + 1] / z0 * w / 3, p); c.drawCircle(x, y, p.strokeWidth / 2, p) } }
            "mystify" -> { val f = floats; for (i in 0..3) { val o = i * 4; f[o] += f[o + 2] * dt; f[o + 1] += f[o + 3] * dt; if (f[o] < 0 || f[o] > w) { f[o + 2] = -f[o + 2]; f[o] = f[o].coerceIn(0f, w) }; if (f[o + 1] < 0 || f[o + 1] > h) { f[o + 3] = -f[o + 3]; f[o + 1] = f[o + 1].coerceIn(0f, h) } }
                trail += FloatArray(8) { f[it / 2 * 4 + it % 2] }; while (trail.size > 70) trail.removeFirst()
                p.style = Paint.Style.STROKE; p.strokeWidth = u / 540
                trail.forEachIndexed { n, q -> if (n % 5 == trail.size % 5 || n == trail.size - 1) { p.color = Color.HSVToColor(floatArrayOf((t * 14 + n * 1.2f) % 360, .75f, 1f)); p.alpha = 30 + 225 * n / trail.size
                    c.drawPath(Path().apply { moveTo(q[0], q[1]); lineTo(q[2], q[3]); lineTo(q[4], q[5]); lineTo(q[6], q[7]); close() }, p) } } }
            "ribbons" -> { p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
                for (r in 0..4) for (l in 0..13) { val g = l / 13f; p.color = Color.HSVToColor(floatArrayOf((t * 9 + r * 55 + g * 40) % 360, .7f, 1f)); p.alpha = (22 + 120 * sin(g * 3.14f)).toInt(); p.strokeWidth = u / 300
                    val path = Path(); for (s in 0..48) { val x = s / 48f; val y = h * (.5f + .30f * sin(x * (3f + r * .4f) + t * (.23f + r * .05f) + r * 1.7f) * cos(t * .11f + r) + (g - .5f) * .16f * sin(x * 5 + t * .5f + r * 2)); if (s == 0) path.moveTo(0f, y) else path.lineTo(x * w, y) }; c.drawPath(path, p) } }
            "clock" -> { val d = Date(); val x = w / 2 + sin(t * .021f) * w * .22f; val y = h / 2 + cos(t * .017f) * h * .24f; p.textAlign = Paint.Align.CENTER; p.color = 0xFFE8ECF4.toInt(); p.typeface = android.graphics.Typeface.create("sans-serif-light", 0); p.textSize = u * .2f
                c.drawText(DateFormat.getTimeInstance(DateFormat.SHORT).format(d), x, y, p); p.textSize = u * .038f; p.color = 0xFF97A1B3.toInt(); c.drawText(DateFormat.getDateInstance(DateFormat.FULL).format(d), x, y + u * .075f, p) }
            "photos" -> { val age = (now - since) / 1000f; val f = (age / 1.5f).coerceIn(0f, 1f); a?.let { photo(c, it, age + 8, 1f) }; b?.let { photo(c, it, age, f) }
                if (files.isEmpty()) { p.color = 0xFF8A93A3.toInt(); p.textAlign = Paint.Align.CENTER; p.textSize = u * .03f; c.drawText("No pictures in the chosen folder", w / 2, h / 2, p) }; if (age > 8) next() }
        }
        if (kind != "blank") postInvalidateOnAnimation()
    }

    private fun photo(c: Canvas, m: Bitmap, age: Float, alpha: Float) {
        val s = maxOf(width / m.width.toFloat(), height / m.height.toFloat()) * (1.02f + age * .006f); val w = m.width * s; val h = m.height * s
        p.alpha = (alpha * 255).toInt(); c.drawBitmap(m, null, RectF((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2), p); p.alpha = 255
    }

    private fun bubbles(c: Canvas, w: Float, h: Float, dt: Float) {
        val f = floats; val n = f.size / 6
        for (i in 0 until n) { val o = i * 6; val r = f[o + 4]; f[o] += f[o + 2] * dt; f[o + 1] += f[o + 3] * dt
            if (f[o] < r || f[o] > w - r) { f[o + 2] = abs(f[o + 2]) * if (f[o] < r) 1 else -1; f[o] = f[o].coerceIn(r, w - r) }; if (f[o + 1] < r || f[o + 1] > h - r) { f[o + 3] = abs(f[o + 3]) * if (f[o + 1] < r) 1 else -1; f[o + 1] = f[o + 1].coerceIn(r, h - r) } }
        for (i in 0 until n) for (j in i + 1 until n) { val a = i * 6; val b = j * 6; val dx = f[b] - f[a]; val dy = f[b + 1] - f[a + 1]; val d = kotlin.math.sqrt(dx * dx + dy * dy); if (d < f[a + 4] + f[b + 4] && d > 0) { val nx = dx / d; val ny = dy / d; val v = (f[a + 2] - f[b + 2]) * nx + (f[a + 3] - f[b + 3]) * ny; if (v > 0) { f[a + 2] -= v * nx; f[a + 3] -= v * ny; f[b + 2] += v * nx; f[b + 3] += v * ny } } }
        for (i in 0 until n) { val o = i * 6; val r = f[o + 4]; val x = f[o]; val y = f[o + 1]; val col = Color.HSVToColor(floatArrayOf((f[o + 5] + t * 10) % 360, .55f, 1f)); val k = col and 0xFFFFFF
            p.style = Paint.Style.FILL; p.shader = RadialGradient(x, y, r, intArrayOf(k or (0x08 shl 24), k or (0x22 shl 24), k or (0xB0 shl 24)), floatArrayOf(0f, .72f, 1f), Shader.TileMode.CLAMP); c.drawCircle(x, y, r, p)
            p.shader = RadialGradient(x - r * .38f, y - r * .42f, r * .38f, 0xCCFFFFFF.toInt(), 0x00FFFFFF, Shader.TileMode.CLAMP); c.drawCircle(x - r * .38f, y - r * .42f, r * .38f, p); p.shader = null }
    }

    companion object { val ALL = listOf("none" to "None", "bubbles" to "Bubbles", "mystify" to "Mystify", "ribbons" to "Ribbons", "stars" to "Starfield", "clock" to "Clock", "photos" to "Photos", "blank" to "Blank") }
}
