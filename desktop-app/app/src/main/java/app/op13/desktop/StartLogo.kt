package app.op13.desktop

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** The Start button's logo: nine squares, four squares, or a dot in a ring. Black on a light taskbar, white on a dark one. */
class StartLogo(private val kind: String, private val color: Int) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(c: Canvas) {
        val s = minOf(bounds.width(), bounds.height()).toFloat(); val x = bounds.exactCenterX() - s / 2; val y = bounds.exactCenterY() - s / 2; val u = s / 24
        p.color = color; p.style = Paint.Style.FILL
        fun squares(n: Int, size: Float, gap: Float, r: Float) {
            val a = (24 - n * size - (n - 1) * gap) / 2
            for (i in 0 until n) for (j in 0 until n) { val l = x + (a + i * (size + gap)) * u; val t = y + (a + j * (size + gap)) * u; c.drawRoundRect(l, t, l + size * u, t + size * u, r * u, r * u, p) }
        }
        when (kind) {
            "four" -> squares(2, 8.2f, 2.2f, 1.2f)
            "ring" -> { val cx = x + s / 2; val cy = y + s / 2; c.drawCircle(cx, cy, 5f * u, p); p.style = Paint.Style.STROKE; p.strokeWidth = 2.2f * u; c.drawCircle(cx, cy, 8.9f * u, p) }
            else -> squares(3, 5f, 2f, .9f)
        }
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    companion object { val ALL = listOf("nine" to "Nine squares", "four" to "Four squares", "ring" to "Circle") }
}
