package app.op13.desktop

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class AppItem(val comp: ComponentName, val label: String, private val icon: Bitmap, val installed: Long, val own: Boolean = false) {
    /** Groups windows on the taskbar. DOP's own tools each count as an app of their own. */
    val pkg: String get() = if (own) group(comp.className) else comp.packageName
    val key: String get() = comp.flattenToShortString()
    fun freshIcon(): Drawable = BitmapDrawable(Resources.getSystem(), icon)
    companion object { fun group(cls: String) = "dop:" + cls.substringAfterLast('.') }
}

class Apps(private val c: Context, private val prefs: Prefs, private val changed: () -> Unit) {
    private val la = c.getSystemService(LauncherApps::class.java)
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    var all: List<AppItem> = emptyList(); private set
    @Volatile private var missing = false
    private var retries = 0

    private val cb = object : LauncherApps.Callback() {
        override fun onPackageAdded(p: String, u: UserHandle) = load()
        override fun onPackageRemoved(p: String, u: UserHandle) = load()
        override fun onPackageChanged(p: String, u: UserHandle) = load()
        override fun onPackagesAvailable(p: Array<String>, u: UserHandle, r: Boolean) = load()
        override fun onPackagesUnavailable(p: Array<String>, u: UserHandle, r: Boolean) = load()
    }

    fun start() { la.registerCallback(cb, main); load() }
    fun stop() { la.unregisterCallback(cb); io.shutdown() }

    fun reload() = load()

    private fun load() {
        if (io.isShutdown) return
        io.execute {
            missing = false
            val list = la.getActivityList(null, Process.myUserHandle())
                .filter { it.applicationInfo.packageName != c.packageName }
                .map { AppItem(it.componentName, it.label.toString(), shape(icon(it)), it.firstInstallTime) }
                .plus(own.map { (k, n, b) -> AppItem(ComponentName(c, k), n, shape(b), 0, true) })
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
            main.post { all = list; changed() }
            if (missing && retries++ < 4) main.postDelayed({ load() }, 2500)
        }
    }

    private val own by lazy {
        listOf(Triple(FilesActivity::class.java, "File Explorer", R.drawable.ic_files), Triple(PhoneActivity::class.java, "Phone", R.drawable.ic_phone), Triple(PersonalizeActivity::class.java, "DOP Settings", R.drawable.ic_settings))
            .map { (k, n, i) -> Triple(k, n, bitmap(c.getDrawable(i)!!)) }
    }
    /** Not in Start, because it opens from a text file, but its windows need a name and an icon. */
    private val hidden by lazy { listOf(AppItem(ComponentName(c, NotepadActivity::class.java), "Notepad", shape(bitmap(c.getDrawable(R.drawable.ic_notepad)!!)), 0, true)) }

    /**
     * Gives every icon the same outline. An icon that already fills the outline is cut to it; one with a shape of its
     * own (a folder, a letter) is put on a plate, so that nothing of it is cut off.
     */
    private fun shape(b: Bitmap): Bitmap {
        val kind = prefs.iconShape; if (kind == 2) return b
        val n = b.width; val px = IntArray(n * n); b.getPixels(px, 0, n, 0, 0, n, n)
        fun solid(x: Int, y: Int) = px[y * n + x] ushr 24 > 200
        var l = n; var t = n; var r = -1; var d = -1
        for (y in 0 until n) for (x in 0 until n) if (solid(x, y)) { if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > d) d = y }
        if (r <= l || d <= t) return b
        val w = r - l + 1; val h = d - t + 1; val cx = (l + r) / 2f; val cy = (t + d) / 2f; val R = minOf(w, h) / 2f * .95f
        val full = kotlin.math.abs(w - h) < n * .06f && (0 until 72).count { val a = it * Math.PI / 36; solid((cx + R * kotlin.math.cos(a)).toInt().coerceIn(0, n - 1), (cy + R * kotlin.math.sin(a)).toInt().coerceIn(0, n - 1)) } >= 70
        val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888); val cv = Canvas(out); val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val m = n * .02f; val box = RectF(m, m, n - m, n - m); val rad = if (kind == 0) box.width() / 2 else box.width() * .24f
        if (full) {
            val s = box.width() / minOf(w, h) * 1.05f // slightly larger, so the old edge and its shadow fall outside
            p.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(Matrix().apply { setTranslate(-cx, -cy); postScale(s, s); postTranslate(n / 2f, n / 2f) }) }
            if (kind == 1) { p.shader = null; p.color = edge(px, n, cx, cy, R); cv.drawRoundRect(box, rad, rad, p); cv.clipPath(Path().apply { addRoundRect(box, rad, rad, Path.Direction.CW) }); cv.drawBitmap(b, Matrix().apply { setTranslate(-cx, -cy); postScale(s, s); postTranslate(n / 2f, n / 2f) }, p) }
            else cv.drawRoundRect(box, rad, rad, p)
        } else {
            p.color = 0xFFF4F6FA.toInt(); cv.drawRoundRect(box, rad, rad, p)
            val s = n * .60f / maxOf(w, h); cv.drawBitmap(b, Matrix().apply { setTranslate(-cx, -cy); postScale(s, s); postTranslate(n / 2f, n / 2f) }, p)
        }
        return out
    }
    private fun edge(px: IntArray, n: Int, cx: Float, cy: Float, r: Float) = px[(cy - r * .9f).toInt().coerceIn(0, n - 1) * n + cx.toInt()] or (255 shl 24)

    // Themed ColorOS icons cannot be cloned as drawables, so each is painted once.
    private fun bitmap(d: Drawable) = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888).also { d.setBounds(0, 0, 144, 144); d.draw(Canvas(it)) }

    // The package manager applies the ColorOS icon theme; LauncherApps sometimes returns the generic icon instead.
    // Good icons are kept, and a generic one is never stored, only tried again a little later.
    private fun icon(i: LauncherActivityInfo): Bitmap {
        // The ColorOS icon theme only answers at the phone screen's density, not at the monitor's.
        val pm = c.createDisplayContext(c.getSystemService(DisplayManager::class.java).getDisplay(0)).packageManager
        val key = i.componentName.flattenToShortString() + try { pm.getPackageInfo(i.componentName.packageName, 0).lastUpdateTime } catch (_: Exception) { 0 }
        icons[key]?.let { return it }
        val generic = blank ?: bitmap(pm.defaultActivityIcon).also { blank = it }
        val first = try { bitmap(pm.getActivityIcon(i.componentName)) } catch (_: Exception) { generic }
        val b = if (first.sameAs(generic)) bitmap(i.getIcon(0)) else first
        if (b.sameAs(generic)) missing = true else icons[key] = b
        return b
    }

    fun byPkg(p: String?) = all.firstOrNull { it.pkg == p } ?: hidden.firstOrNull { it.pkg == p }
    fun byKey(k: String) = all.firstOrNull { it.key == k }

    private fun defaults(n: Int): List<String> {
        val want = listOf("dop:FilesActivity", "dop:PhoneActivity", "dop:PersonalizeActivity", "com.android.chrome", "org.mozilla.firefox", "com.coloros.filemanager", "com.oneplus.filemanager",
            "com.google.android.gm", "com.microsoft.office.outlook", "com.google.android.youtube", "com.spotify.music",
            "com.oneplus.gallery", "com.coloros.gallery3d", "com.whatsapp", "com.android.settings", "com.google.android.calendar",
            "com.google.android.apps.maps", "com.android.vending", "com.oneplus.calculator", "com.google.android.apps.photos", "com.google.android.apps.docs")
        return want.mapNotNull { byPkg(it)?.key }.take(n)
    }

    fun pins(where: String): List<AppItem> =
        (prefs.list("pins_$where") ?: defaults(if (where == "start") 16 else 7)).mapNotNull(::byKey)

    fun isPinned(where: String, a: AppItem) = pins(where).any { it.key == a.key }

    fun togglePin(where: String, a: AppItem) {
        val now = pins(where).map { it.key }
        prefs.save("pins_$where", if (a.key in now) now - a.key else now + a.key)
        changed()
    }

    companion object {
        private val icons = ConcurrentHashMap<String, Bitmap>()
        @Volatile private var blank: Bitmap? = null
    }
}
