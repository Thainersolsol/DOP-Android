package app.op13.desktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.ThumbnailUtils
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.webkit.MimeTypeMap
import android.widget.ImageView
import java.io.File
import java.util.concurrent.Executors

/** File types: names, colours, icons and thumbnails. */
object FileArt {
    private val IMG = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "dng", "avif")
    private val VID = setOf("mp4", "mkv", "mov", "webm", "avi", "3gp", "m4v", "ts")
    private val AUD = setOf("mp3", "flac", "wav", "m4a", "ogg", "opus", "aac", "amr", "wma")
    private val TXT = setOf("txt", "log", "md", "json", "xml", "csv", "ini", "conf", "cfg", "yml", "yaml", "html", "htm", "css", "js", "py", "kt", "java", "sh", "bat", "srt", "properties", "toml", "sql")
    fun image(i: Item) = i.ext in IMG
    fun video(i: Item) = i.ext in VID
    fun text(i: Item) = i.ext in TXT
    fun mime(name: String): String = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

    fun type(i: Item): String = when {
        i.note == "Shared folder" -> "Shared folder"
        i.dir -> "File folder"
        i.ext in IMG -> "${i.ext.uppercase()} image"; i.ext in VID -> "${i.ext.uppercase()} video"; i.ext in AUD -> "${i.ext.uppercase()} audio"
        i.ext == "txt" -> "Text document"; i.ext == "pdf" -> "PDF document"; i.ext == "zip" -> "Compressed (zipped) folder"; i.ext == "apk" -> "Android app"
        i.ext.startsWith("doc") -> "Word document"; i.ext.startsWith("xls") -> "Excel spreadsheet"; i.ext.startsWith("ppt") -> "PowerPoint presentation"
        i.ext.isEmpty() -> "File"
        else -> "${i.ext.uppercase()} file"
    }

    private fun color(e: String): Int = (when {
        e in IMG -> 0xFF2AA198; e in VID -> 0xFF8E44AD; e in AUD -> 0xFFE0478C; e == "pdf" -> 0xFFD93025; e.startsWith("doc") || e in TXT -> 0xFF2B6CD4
        e.startsWith("xls") || e == "csv" -> 0xFF1E8E4E; e.startsWith("ppt") -> 0xFFD35230; e in setOf("zip", "rar", "7z", "gz", "tar") -> 0xFFC58B00; e == "apk" -> 0xFF3DAA5C
        else -> 0xFF7A8696
    }).toInt()

    private class Art(private val kind: Int, private val label: String, private val tint: Int) : Drawable() { // 0 folder, 1 file, 2 drive, 3 share
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: Canvas) {
            val s = minOf(bounds.width(), bounds.height()) / 48f
            c.save(); c.translate(bounds.exactCenterX() - 24 * s, bounds.exactCenterY() - 24 * s); c.scale(s, s)
            when (kind) {
                0, 3 -> {
                    p.color = 0xFFE8A317.toInt(); c.drawPath(Path().apply { addRoundRect(RectF(3f, 9f, 22f, 24f), 3f, 3f, Path.Direction.CW); addRoundRect(RectF(3f, 13f, 45f, 30f), 3f, 3f, Path.Direction.CW) }, p)
                    p.color = 0xFFFFD257.toInt(); c.drawRoundRect(3f, 17f, 45f, 40f, 3f, 3f, p)
                    if (kind == 3) { p.color = 0xFF1F86E0.toInt(); c.drawRoundRect(12f, 36f, 36f, 40f, 2f, 2f, p); c.drawRect(22f, 32f, 26f, 38f, p) }
                }
                1 -> {
                    p.color = 0xFFB4BDC9.toInt(); c.drawPath(sheet(0f), p); p.color = 0xFFFBFCFE.toInt(); c.drawPath(sheet(.8f), p)
                    p.color = 0xFFD3DAE4.toInt(); c.drawPath(Path().apply { moveTo(29f, 4f); lineTo(39f, 14f); lineTo(29f, 14f); close() }, p)
                    p.color = tint; c.drawRoundRect(5f, 25f, 34f, 37f, 2.5f, 2.5f, p)
                    p.color = 0xFFFFFFFF.toInt(); p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.CENTER; p.textSize = if (label.length > 4) 7f else 9f
                    c.drawText(label.take(5), 19.5f, 34.2f, p)
                }
                2 -> {
                    p.color = 0xFF8C97A6.toInt(); c.drawRoundRect(4f, 14f, 44f, 35f, 3f, 3f, p); p.color = 0xFFDDE3EB.toInt(); c.drawRoundRect(4f, 14f, 44f, 28f, 3f, 3f, p)
                    p.color = 0xFF4CD07D.toInt(); c.drawCircle(38f, 31.5f, 1.6f, p)
                }
            }
            c.restore()
        }
        private fun sheet(i: Float) = Path().apply { moveTo(9f + i, 4f + i); lineTo(29f, 4f + i); lineTo(39f - i, 14f); lineTo(39f - i, 44f - i); lineTo(9f + i, 44f - i); close() }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(f: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    fun icon(i: Item): Drawable = when {
        i.note == "Shared folder" || Fs.net(i.path) && Net.parts(i.path).size <= 2 -> Art(3, "", 0)
        Fs.volumes().any { it.path == i.path } -> Art(2, "", 0)
        i.dir -> Art(0, "", 0)
        else -> Art(1, i.ext.uppercase(), color(i.ext))
    }

    private val cache = object : LruCache<String, Bitmap>(48 * 1024) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount / 1024 }
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    /** Shows the type icon at once and swaps in a thumbnail when there is one. */
    fun into(v: ImageView, i: Item, px: Int) {
        val want = if (px <= 64) 96 else if (px <= 200) 256 else 768
        val key = "${i.path}|${i.time}|$want"
        v.tag = key
        cache.get(key)?.let { v.setImageDrawable(BitmapDrawable(v.resources, it)); return }
        v.setImageDrawable(icon(i))
        if (i.dir || Fs.net(i.path) || !(i.ext in IMG || i.ext in VID || i.ext == "apk")) return
        pool.execute {
            if (v.tag != key) return@execute
            val b = try {
                val f = File(i.path)
                when { i.ext in IMG -> ThumbnailUtils.createImageThumbnail(f, Size(want, want), null); i.ext in VID -> ThumbnailUtils.createVideoThumbnail(f, Size(want, want), null); else -> apk(v.context, i.path) }
            } catch (_: Throwable) { null } ?: return@execute
            cache.put(key, b)
            main.post { if (v.tag == key) v.setImageDrawable(BitmapDrawable(v.resources, b)) }
        }
    }

    private fun apk(c: Context, p: String): Bitmap? {
        val ai = c.packageManager.getPackageArchiveInfo(p, 0)?.applicationInfo ?: return null
        ai.sourceDir = p; ai.publicSourceDir = p
        val d = ai.loadIcon(c.packageManager)
        return Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888).also { d.setBounds(0, 0, 192, 192); d.draw(Canvas(it)) }
    }
}
