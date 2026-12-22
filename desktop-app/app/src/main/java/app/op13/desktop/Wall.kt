package app.op13.desktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.View
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.sin
import kotlin.random.Random

/** Desktop backgrounds. Stored as text: "art:NAME", "color:RRGGBB", "image:PATH", "slides:FOLDER" or "phone". */
object Wall {
    class Art(val id: String, val name: String, val scene: Int, val dark: IntArray, val light: IntArray)
    private fun c(vararg v: Long) = IntArray(v.size) { v[it].toInt() }
    // colours: background inside, background outside, then the scene from far to near
    val ARTS = listOf(
        Art("bloom", "Bloom", 0, c(0xFF0A1530, 0xFF02060F, 0xFF0B3FA8, 0xFF04194F, 0xFF5CC2FF, 0xFF0A55D6), c(0xFFDCEBFA, 0xFFA9C8E8, 0xFF2A78E0, 0xFF0A3C9A, 0xFF5CC2FF, 0xFF0A55D6)),
        Art("orchid", "Orchid", 0, c(0xFF25102E, 0xFF0A040F, 0xFF7B2B97, 0xFF35104A, 0xFFFF8FD0, 0xFFC03A9A), c(0xFFFCE8F6, 0xFFE3BFE0, 0xFFB65BC9, 0xFF7A2F92, 0xFFFFA6DA, 0xFFD24FAE)),
        Art("ember", "Ember", 0, c(0xFF2B120A, 0xFF0D0402, 0xFFA33A12, 0xFF4A1405, 0xFFFFC15C, 0xFFE8671A), c(0xFFFFF0E0, 0xFFF1CDAA, 0xFFE07A35, 0xFFA84411, 0xFFFFD07A, 0xFFF0802C)),
        Art("fern", "Fern", 0, c(0xFF0B2219, 0xFF030B07, 0xFF17694A, 0xFF062C1F, 0xFF9BF0B0, 0xFF1FA06B), c(0xFFE4F6EA, 0xFFB5DCC4, 0xFF3C9E74, 0xFF1C6A4A, 0xFFA8F0BC, 0xFF2DB27B)),
        Art("dunes", "Dunes", 1, c(0xFF33204A, 0xFF120A22, 0xFF6B3A63, 0xFF8E4A5C, 0xFFB8604A, 0xFF4A2340), c(0xFFFFE3C2, 0xFFFAB98A, 0xFFF2A071, 0xFFE58760, 0xFFD06D55, 0xFFA94F4E)),
        Art("ocean", "Ocean", 1, c(0xFF0B2A3F, 0xFF04101C, 0xFF0F4A66, 0xFF0C5C78, 0xFF0A6F86, 0xFF063246), c(0xFFDDF4FA, 0xFFA8DCEB, 0xFF7CC8DD, 0xFF4FB0CC, 0xFF2C93B5, 0xFF17708F)),
        Art("peaks", "Peaks", 2, c(0xFF1C2A4A, 0xFF070C1A, 0xFF2A3B63, 0xFF1F2D50, 0xFF15203C, 0xFF0B1226), c(0xFFFFE9D6, 0xFF9FC3E6, 0xFF9FB4D2, 0xFF7890B5, 0xFF546E96, 0xFF344C72)),
        Art("glow", "Glow", 3, c(0xFF14121F, 0xFF08070E, 0xFF5B2EE5, 0xFF0E8FB8, 0xFFD6336C, 0xFF1F6FEB), c(0xFFF7F5FF, 0xFFE8EEFF, 0xFFB9A5FF, 0xFF9BE3F5, 0xFFFFB3CC, 0xFFA9CBFF)),
        Art("stars", "Night sky", 4, c(0xFF16203F, 0xFF03050C, 0xFFFFFFFF, 0xFFBFD4FF, 0xFFFFE9C7, 0xFF0A0F1F), c(0xFF44609B, 0xFF16264F, 0xFFFFFFFF, 0xFFD6E4FF, 0xFFFFF0D6, 0xFF16264F)))
    val COLORS = listOf("000000", "1B1B1F", "3A3F47", "0A4A8A", "0E6E6E", "1E6B3A", "6B3FA0", "9B2C5E", "A33A1E", "C28A1A", "E8E3DA", "F5F5F7")
    val FITS = listOf("Fill", "Fit", "Stretch", "Tile", "Center")

    fun paper(p: Prefs): String = p.wall ?: if (p.phoneWallpaper) "phone" else "art:bloom"
    fun set(c: Context, w: String) { Prefs(c).wall = w; refresh() }
    fun refresh() { DesktopService.session?.wallChanged(); DesktopService.notifyUi() }

    /** Network pictures are copied, because the desktop must be able to show them without the network. */
    fun useImage(c: Context, path: String, failed: (String) -> Unit) {
        if (!Fs.net(path)) { set(c, "image:$path"); return }
        val main = Handler(Looper.getMainLooper())
        io.execute { try { val f = File(c.filesDir, "wallpaper-${System.currentTimeMillis()}"); Fs.input(path).use { a -> f.outputStream().use { a.copyTo(it) } }
            c.filesDir.listFiles()?.filter { it.name.startsWith("wallpaper-") && it != f }?.forEach { it.delete() }; main.post { set(c, "image:${f.path}") } } catch (e: Exception) { main.post { failed("Could not copy the picture: ${e.message}") } } }
    }

    fun pictures(folder: String): List<String> = try { Fs.list(folder).filter { FileArt.image(it) && !it.hidden }.map { it.path }.sorted().take(2000) } catch (_: Exception) { emptyList() }

    /** Decodes no larger than needed, so a 50 MP photo does not fill the memory. */
    fun decode(path: String, w: Int, h: Int): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(File(path))) { d, i, _ ->
            val s = maxOf(w.toFloat() / i.size.width, h.toFloat() / i.size.height).coerceAtMost(1f)
            d.setTargetSize((i.size.width * s).toInt().coerceAtLeast(1), (i.size.height * s).toInt().coerceAtLeast(1)); d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (_: Throwable) { null }

    /** The phone's wallpaper. Android allows reading it to apps with access to all files. */
    fun phone(c: Context, w: Int, h: Int): Bitmap? = try {
        @android.annotation.SuppressLint("MissingPermission") val d = android.app.WallpaperManager.getInstance(c).getDrawable() ?: return null
        val s = maxOf(w.toFloat() / d.intrinsicWidth, h.toFloat() / d.intrinsicHeight).coerceAtMost(1f); val bw = (d.intrinsicWidth * s).toInt(); val bh = (d.intrinsicHeight * s).toInt()
        Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { d.setBounds(0, 0, bw, bh); d.draw(Canvas(it)) }
    } catch (_: Exception) { null }

    private val io = Executors.newSingleThreadExecutor()
    fun later(work: () -> Unit) = io.execute(work)

    /** Text on the desktop is dark only on backgrounds known to be bright. */
    fun bright(p: Prefs): Boolean { val w = paper(p); return when { w.startsWith("art:") -> !p.dark && w != "art:stars" && w != "art:peaks"
        w.startsWith("color:") -> { val v = w.substring(6).toInt(16); ((v shr 16 and 255) * 3 + (v shr 8 and 255) * 6 + (v and 255)) / 10 > 150 }; else -> false } }
}

/** Paints any background except the phone's own wallpaper, which shows through the window instead. */
class WallView(c: Context, private val paper: String, private val dark: Boolean, private val fit: Int) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var art: Bitmap? = null; private var picture: Bitmap? = null
    private var ready = false

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (w <= 0 || h <= 0) return
        art = null; ready = false
        if (paper == "phone") Wall.later { val b = Wall.phone(context, w, h); post { picture = b; ready = true; invalidate() } }
        if (paper.startsWith("image:")) { val path = paper.substring(6); Wall.later { val b = Wall.decode(path, w, h); post { picture = b; ready = true; invalidate() } } }
    }

    override fun onDraw(cv: Canvas) {
        when {
            paper.startsWith("color:") -> cv.drawColor(paper.substring(6).toInt(16) or (255 shl 24))
            paper.startsWith("image:") || paper == "phone" -> { cv.drawColor(0xFF000000.toInt()); val b = picture; if (b != null) image(cv, b) else if (ready) scene(cv, Wall.ARTS[0]) }
            else -> scene(cv, Wall.ARTS.firstOrNull { "art:${it.id}" == paper } ?: Wall.ARTS[0])
        }
    }

    private fun image(cv: Canvas, b: Bitmap) {
        val w = width.toFloat(); val h = height.toFloat()
        if (fit == 3) { p.shader = BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT); cv.drawRect(0f, 0f, w, h, p); p.shader = null; return }
        val s = when (fit) { 1 -> minOf(w / b.width, h / b.height); 4 -> 1f; else -> maxOf(w / b.width, h / b.height) }
        val r = if (fit == 2) RectF(0f, 0f, w, h) else RectF((w - b.width * s) / 2, (h - b.height * s) / 2, (w + b.width * s) / 2, (h + b.height * s) / 2)
        cv.drawBitmap(b, null, r, p)
    }

    /** Drawn once into a bitmap: the desktop is repainted often, the scene never changes. */
    private fun scene(cv: Canvas, a: Wall.Art) {
        val b = art ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { art = it; paint(Canvas(it), a, width.toFloat(), height.toFloat()) }
        cv.drawBitmap(b, 0f, 0f, null)
    }

    private fun paint(cv: Canvas, a: Wall.Art, w: Float, h: Float) {
        val k = if (dark) a.dark else a.light; val q = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        q.shader = if (a.scene == 0 || a.scene == 3) RadialGradient(w * .5f, h * .6f, w * .7f, k[0], k[1], Shader.TileMode.CLAMP) else LinearGradient(0f, 0f, 0f, h, k[1], k[0], Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, w, h, q)
        when (a.scene) { 0 -> bloom(cv, k, w, h, q); 1 -> waves(cv, k, w, h, q); 2 -> peaks(cv, k, w, h, q); 3 -> glow(cv, k, w, h, q); 4 -> stars(cv, k, w, h, q) }
    }

    private fun bloom(cv: Canvas, k: IntArray, w: Float, h: Float, q: Paint) {
        val r = h * .62f
        val petal = Path().apply { moveTo(0f, 0f); cubicTo(-r * .62f, -r * .25f, -r * .52f, -r * .95f, 0f, -r); cubicTo(r * .20f, -r * .78f, r * .34f, -r * .30f, 0f, 0f); close() }
        cv.save(); cv.translate(w * .5f, h * .74f)
        val order = floatArrayOf(-100f, 100f, -72f, 72f, -46f, 46f, -20f, 22f, 0f)
        order.forEachIndexed { i, a ->
            val t = i / (order.size - 1f); val top = mix(k[2], k[4], t); val low = mix(k[3], k[5], t)
            q.shader = LinearGradient(-r * .4f, -r, r * .3f, 0f, intArrayOf(top, low, mix(low, 0xFF000000.toInt(), .35f)), floatArrayOf(0f, .6f, 1f), Shader.TileMode.CLAMP)
            q.setShadowLayer(r * .07f, 0f, r * .015f, 0x99000820.toInt())
            cv.drawPath(Path(petal).apply { transform(Matrix().apply { setScale(1f - .02f * i, 1f - .035f * i); postRotate(a) }) }, q)
        }
        q.clearShadowLayer(); cv.restore()
    }

    private fun waves(cv: Canvas, k: IntArray, w: Float, h: Float, q: Paint) {
        q.shader = RadialGradient(w * .72f, h * .30f, h * .5f, intArrayOf(0x66FFFFFF, 0x11FFFFFF, 0), floatArrayOf(0f, .25f, 1f), Shader.TileMode.CLAMP); cv.drawRect(0f, 0f, w, h, q)
        for (i in 0..4) {
            val y = h * (.46f + i * .115f); val c1 = k[2 + minOf(i, 3)]; val amp = h * (.05f + i * .012f)
            val path = Path().apply { moveTo(0f, h); for (x in 0..80) { val t = x / 80f; lineTo(t * w, y + sin(t * (4.2f + i * .7f) + i * 1.9f) * amp + sin(t * 9f + i) * amp * .22f) }; lineTo(w, h); close() }
            q.shader = LinearGradient(0f, y - amp, 0f, h, mix(c1, 0xFFFFFFFF.toInt(), .12f), mix(c1, 0xFF000000.toInt(), .25f), Shader.TileMode.CLAMP); cv.drawPath(path, q)
        }
    }

    private fun peaks(cv: Canvas, k: IntArray, w: Float, h: Float, q: Paint) {
        q.shader = null; q.color = if (dark) 0xFFE9EDF8.toInt() else 0xFFFFF6E6.toInt(); cv.drawCircle(w * .70f, h * .24f, h * .055f, q)
        val rnd = Random(7)
        for (i in 0..3) {
            val base = h * (.50f + i * .13f); val path = Path().apply { moveTo(0f, h); lineTo(0f, base); var x = 0f; while (x < w) { val d = w * (.05f + rnd.nextFloat() * .06f); lineTo(x + d, base - h * (.07f + rnd.nextFloat() * (.17f - i * .025f))); lineTo(x + d * 2, base + h * rnd.nextFloat() * .03f); x += d * 2 }; lineTo(w, h); close() }
            q.shader = LinearGradient(0f, base - h * .2f, 0f, base + h * .3f, k[2 + i], mix(k[2 + i], k[0], .35f), Shader.TileMode.CLAMP); cv.drawPath(path, q)
        }
    }

    private fun glow(cv: Canvas, k: IntArray, w: Float, h: Float, q: Paint) {
        listOf(.18f to .25f, .82f to .30f, .30f to .85f, .75f to .80f).forEachIndexed { i, (x, y) ->
            val c1 = k[2 + i]; q.shader = RadialGradient(w * x, h * y, w * .42f, intArrayOf((c1 and 0xFFFFFF) or (0xB0 shl 24), (c1 and 0xFFFFFF) or (0x40 shl 24), c1 and 0xFFFFFF), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP); cv.drawRect(0f, 0f, w, h, q) }
    }

    private fun stars(cv: Canvas, k: IntArray, w: Float, h: Float, q: Paint) {
        val rnd = Random(11); q.shader = null
        repeat(700) { q.color = k[2 + rnd.nextInt(3)]; q.alpha = 60 + rnd.nextInt(196); val band = (rnd.nextFloat() < .45f); val x = rnd.nextFloat() * w
            val y = if (band) h * .75f - x / w * h * .5f + (rnd.nextFloat() - .5f) * h * .28f else rnd.nextFloat() * h
            cv.drawCircle(x, y, (.5f + rnd.nextFloat() * rnd.nextFloat() * 2.2f) * h / 1080f, q) }
        q.alpha = 255
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a ushr s) and 255) * (1 - t) + ((b ushr s) and 255) * t).toInt() shl s
        return ch(24) or ch(16) or ch(8) or ch(0)
    }
}
