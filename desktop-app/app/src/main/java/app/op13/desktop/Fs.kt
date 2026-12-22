package app.op13.desktop

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class Item(val path: String, val name: String, val dir: Boolean, val size: Long, val time: Long, val hidden: Boolean = false, val note: String? = null) {
    val ext: String get() = if (dir) "" else name.substringAfterLast('.', "").lowercase()
}

class Volume(val path: String, val name: String, val removable: Boolean)

/** One way to look at phone storage, USB drives, network shares and the special places. */
object Fs {
    const val HOME = "dop:home"; const val PC = "dop:pc"; const val NET = "dop:network"; const val BIN = "dop:bin"
    lateinit var app: Context
    val root: String get() = Environment.getExternalStorageDirectory().path

    fun init(c: Context) { app = c.applicationContext; Net.init(app) }
    fun net(p: String) = p.startsWith("\\\\")
    fun special(p: String) = p.startsWith("dop:")
    fun real(p: String) = !special(p) && !(net(p) && Net.parts(p).size < 2)
    private fun sep(p: String) = if (net(p)) '\\' else '/'
    fun child(p: String, n: String) = p.trimEnd(sep(p)) + sep(p) + n
    fun name(p: String): String = when (p) {
        HOME -> "Home"; PC -> "This PC"; NET -> "Network"; BIN -> "Recycle Bin"
        else -> volumes().firstOrNull { it.path == p }?.name ?: p.trimEnd(sep(p)).substringAfterLast(sep(p))
    }
    fun parent(p: String): String? = when {
        p == HOME || p == PC || p == NET || p == BIN -> null
        net(p) -> if (Net.parts(p).size <= 1) NET else p.trimEnd('\\').substringBeforeLast('\\')
        volumes().any { it.path == p } -> PC
        else -> File(p).parent ?: PC
    }

    fun volumes(): List<Volume> = app.getSystemService(StorageManager::class.java).storageVolumes.mapNotNull { v ->
        v.directory?.takeIf { v.state == Environment.MEDIA_MOUNTED }?.let { Volume(it.path, if (v.isPrimary) "Internal storage" else v.getDescription(app), !v.isPrimary) }
    }
    fun volumeOf(p: String): String = if (net(p)) "\\\\" + Net.parts(p).take(2).joinToString("\\").lowercase() else volumes().map { it.path }.filter { p == it || p.startsWith("$it/") }.maxByOrNull { it.length } ?: "/"

    /** Used and free space, for the drive list and the status bar. */
    fun space(p: String): Pair<Long, Long>? = if (net(p)) Net.space(p) else try { StatFs(p).let { it.totalBytes to it.availableBytes } } catch (_: Exception) { null }

    fun item(f: File) = Item(f.path, f.name, f.isDirectory, if (f.isDirectory) 0 else f.length(), f.lastModified(), f.name.startsWith("."))

    fun list(p: String): List<Item> = when {
        p == BIN -> Bin.list()
        net(p) -> Net.list(p)
        else -> (File(p).listFiles() ?: throw IOException(if (File(p).exists()) "Android does not let apps open this folder" else "$p is not available")).map(::item)
    }

    fun stat(p: String): Item? = if (net(p)) Net.stat(p) else File(p).let { if (it.exists()) item(it) else null }
    fun mkdir(p: String) { if (net(p)) Net.mkdir(p) else if (!File(p).mkdir()) throw IOException("Could not create the folder ${name(p)}") }
    fun input(p: String): InputStream = if (net(p)) Net.input(p) else File(p).inputStream()
    fun output(p: String): OutputStream = if (net(p)) Net.output(p) else File(p).outputStream()

    private val BAD = Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]")
    fun check(n: String) {
        if (n.isBlank() || n == "." || n == "..") throw IOException("Type a name")
        if (BAD.containsMatchIn(n)) throw IOException("A name can't contain any of these: \\ / : * ? \" < > |")
        if (n.endsWith(" ") || n.endsWith(".")) throw IOException("A name can't end with a space or a dot")
        if (n.toByteArray().size > 250) throw IOException("The name is too long")
    }

    /** Renames within one drive or share. Never replaces an existing file unless [replace] is set. */
    fun rename(from: String, to: String, replace: Boolean = false) {
        if (net(from)) { Net.rename(from, to, replace); return }
        val a = File(from); val b = File(to)
        val caseOnly = a.path.equals(b.path, true)
        if (!replace && !caseOnly && b.exists()) throw IOException("There is already a file or folder called ${b.name}")
        if (!a.renameTo(b)) throw IOException("Could not rename ${a.name}")
        scan(from, to)
    }

    /** Deletes for good, folders with everything in them. */
    fun delete(p: String, job: Job? = null) {
        job?.check()
        if (net(p)) { val i = Net.stat(p) ?: return; if (i.dir) Net.list(p).forEach { delete(it.path, job) }; Net.delete(p, i.dir); return }
        val f = File(p)
        if (f.isDirectory) f.listFiles()?.forEach { delete(it.path, job) }
        if (!f.delete() && f.exists()) throw IOException("Could not delete ${f.name}")
        scan(p)
    }

    /** Keeps the phone's gallery and other apps up to date. */
    fun scan(vararg p: String) { val l = p.filter { it.startsWith("/storage/") && "/." !in it }; if (l.isNotEmpty()) MediaScannerConnection.scanFile(app, l.toTypedArray(), null, null) }

    fun free(folder: String, n: String, dir: Boolean = false): String {
        if (stat(child(folder, n)) == null) return n
        val dot = if (dir) -1 else n.lastIndexOf('.')
        val base = if (dot > 0) n.substring(0, dot) else n; val ext = if (dot > 0) n.substring(dot) else ""
        var i = 2; while (stat(child(folder, "$base ($i)$ext")) != null) i++
        return "$base ($i)$ext"
    }

    fun size(b: Long): String {
        if (b < 1024) return "$b bytes"
        var v = b / 1024.0; var u = 0; val n = listOf("KB", "MB", "GB", "TB")
        while (v >= 1000 && u < 3) { v /= 1024; u++ }
        return (if (v >= 100 || u == 0) "%,.0f" else "%.1f").format(v) + " " + n[u]
    }
}

/** A long file operation with progress, pause-free cancel and questions about files that already exist. */
class Job(val title: String) {
    enum class Answer { REPLACE, SKIP, BOTH, CANCEL }
    class Cancelled : IOException("Cancelled")
    private val stop = AtomicBoolean(false)
    @Volatile var total = 0L; @Volatile var done = 0L; @Volatile var count = 0; @Volatile var at = 0; @Volatile var now = ""
    /** Asks the person; called on the job's thread. */
    var ask: (existing: Item, new: Item) -> Pair<Answer, Boolean> = { _, _ -> Answer.SKIP to true }
    private var forAll: Answer? = null
    var skipped = 0

    fun cancel() = stop.set(true)
    fun check() { if (stop.get()) throw Cancelled() }

    private fun answer(old: Item, new: Item): Answer {
        forAll?.let { return it }
        val (a, all) = ask(old, new)
        if (a == Answer.CANCEL) throw Cancelled()
        if (all) forAll = a
        return a
    }

    private fun measure(i: Item) { check(); if (i.dir) Fs.list(i.path).forEach(::measure) else { total += i.size; count++ } }

    /** Copies or moves [from] into [to]. Returns the pairs that ended up at a fresh name, for undo. */
    fun transfer(from: List<Item>, to: String, move: Boolean): List<Pair<String, String>> {
        val moved = ArrayList<Pair<String, String>>()
        val slash = if (Fs.net(to)) "\\" else "/"
        from.forEach { if (it.dir && (to + slash).startsWith(it.path + slash, true)) throw IOException("The folder ${it.name} can't be put inside itself") }
        val quick = { i: Item -> move && Fs.volumeOf(i.path) == Fs.volumeOf(to) }
        from.filter { !quick(it) }.forEach(::measure)
        for (i in from) {
            check(); now = i.name
            val same = Fs.parent(i.path) == to
            if (same && move) continue
            val name = if (same) Fs.free(to, i.name.let { n -> if (i.dir) "$n - Copy" else n.substringBeforeLast('.', n) + " - Copy" + (if ('.' in n) "." + n.substringAfterLast('.') else "") }, i.dir) else i.name
            val dest = Fs.child(to, name)
            val old = Fs.stat(dest)
            if (old == null) {
                if (quick(i)) Fs.rename(i.path, dest) else { copy(i, dest); if (move) Fs.delete(i.path, this) }
                moved += i.path to dest
            } else merge(i, old, to, move)
        }
        return moved
    }

    private fun merge(i: Item, old: Item, to: String, move: Boolean) {
        if (i.dir && old.dir) { // same as Windows: the two folders are combined
            val before = skipped
            Fs.list(i.path).forEach { c -> check(); val o = Fs.stat(Fs.child(old.path, c.name)); if (o == null) { copy(c, Fs.child(old.path, c.name)); if (move) Fs.delete(c.path, this) } else merge(c, o, old.path, move) }
            if (move && skipped == before && Fs.list(i.path).isEmpty()) Fs.delete(i.path, this)
            return
        }
        when (answer(old, i)) {
            Answer.SKIP, Answer.CANCEL -> { skipped++; done += i.size }
            Answer.BOTH -> { copy(i, Fs.child(to, Fs.free(to, i.name, i.dir))); if (move) Fs.delete(i.path, this) }
            Answer.REPLACE -> {
                if (i.dir != old.dir) throw IOException("${i.name} is a file in one place and a folder in the other")
                copy(i, old.path); if (move) Fs.delete(i.path, this)
            }
        }
    }

    /** The data goes to a temporary name first, so a cancelled or failed copy never damages an existing file. */
    private fun copy(i: Item, dest: String) {
        check(); now = i.name
        if (i.dir) { Fs.mkdir(dest); Fs.list(i.path).forEach { copy(it, Fs.child(dest, it.name)) }; return }
        val part = Fs.child(Fs.parent(dest)!!, ".dop-${System.nanoTime()}.part")
        try {
            var n = 0L
            Fs.input(i.path).use { a -> Fs.output(part).use { b -> val buf = ByteArray(1 shl 20)
                while (true) { check(); val r = a.read(buf); if (r < 0) break; b.write(buf, 0, r); n += r; done += r } } }
            val now = Fs.stat(i.path)?.size
            if (now != null && now != n) throw IOException("${i.name} changed while it was being copied")
            if (!Fs.net(part)) java.io.File(part).setLastModified(i.time)
            Fs.rename(part, dest, true)
            at++
        } catch (e: Throwable) { try { Fs.delete(part) } catch (_: Exception) {}; throw e }
    }

    fun recycle(items: List<Item>): List<String> = items.map { check(); now = it.name; Bin.put(it) }
    fun delete(items: List<Item>) = items.forEach { now = it.name; Fs.delete(it.path, this) }

    fun zip(items: List<Item>, dest: String) {
        items.forEach(::measure)
        val part = Fs.child(Fs.parent(dest)!!, ".dop-${System.nanoTime()}.part")
        try {
            ZipOutputStream(Fs.output(part).buffered()).use { z ->
                fun add(i: Item, at: String) {
                    check(); now = i.name
                    if (i.dir) { z.putNextEntry(ZipEntry("$at${i.name}/")); z.closeEntry(); Fs.list(i.path).forEach { add(it, "$at${i.name}/") } }
                    else { z.putNextEntry(ZipEntry(at + i.name).apply { time = i.time }); pump(Fs.input(i.path), z); z.closeEntry() }
                }
                items.forEach { add(it, "") }
            }
            Fs.rename(part, dest)
        } catch (e: Throwable) { try { Fs.delete(part) } catch (_: Exception) {}; throw e }
    }

    fun unzip(i: Item, folder: String) {
        total = i.size
        Fs.mkdir(folder)
        ZipInputStream(Fs.input(i.path).buffered()).use { z ->
            val made = HashSet<String>()
            while (true) {
                check()
                val e = z.nextEntry ?: break
                // Names that try to leave the target folder are cleaned, so an archive can't write anywhere else.
                val parts = e.name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." && it != ".." }.map { it.replace(Regex("[:*?\"<>|\\u0000-\\u001f]"), "_") }
                if (parts.isEmpty()) continue
                var dir = folder
                (if (e.isDirectory) parts else parts.dropLast(1)).forEach { dir = Fs.child(dir, it); if (made.add(dir) && Fs.stat(dir) == null) Fs.mkdir(dir) }
                if (!e.isDirectory) { now = parts.last(); val out = Fs.child(dir, Fs.free(dir, parts.last())); Fs.output(out).use { o -> pumpOpen(z, o) }; Fs.scan(out) }
            }
        }
    }

    private fun pump(a: InputStream, b: OutputStream) = a.use { pumpOpen(it, b) }
    private fun pumpOpen(a: InputStream, b: OutputStream) { val buf = ByteArray(1 shl 16); while (true) { check(); val r = a.read(buf); if (r < 0) break; b.write(buf, 0, r); done += r } }
}

/** Deleted files from the phone's own storage wait here. USB drives and shares have no recycle bin, as on Windows. */
object Bin {
    private val dir get() = File(Fs.root, ".DOP-RecycleBin")
    private val index get() = File(dir, "index.json")
    fun covers(p: String) = !Fs.net(p) && p.startsWith(Fs.root + "/") && !p.startsWith(dir.path)

    @Synchronized private fun load(): JSONObject = try { JSONObject(index.readText()) } catch (_: Exception) { JSONObject() }
    @Synchronized private fun save(o: JSONObject) {
        dir.mkdirs(); File(dir, ".nomedia").createNewFile()
        val t = File(dir, "index.tmp"); t.writeText(o.toString()); if (!t.renameTo(index)) throw IOException("The recycle bin could not be updated")
    }

    @Synchronized fun put(i: Item): String {
        val o = load(); val id = System.currentTimeMillis().toString(36) + "-" + System.nanoTime().toString(36)
        o.put(id, JSONObject().put("from", i.path).put("at", System.currentTimeMillis()).put("size", i.size).put("dir", i.dir))
        save(o) // written first, so a file in the bin always has a way back
        if (!File(i.path).renameTo(File(dir, id))) { o.remove(id); save(o); throw IOException("Could not delete ${i.name}") }
        Fs.scan(i.path)
        return File(dir, id).path
    }

    @Synchronized fun list(): List<Item> { val o = load(); return o.keys().asSequence().filter { File(dir, it).exists() }.map { k ->
        val e = o.getJSONObject(k); val from = e.getString("from"); Item(File(dir, k).path, from.substringAfterLast('/'), e.getBoolean("dir"), e.getLong("size"), e.getLong("at"), note = from.substringBeforeLast('/').removePrefix(Fs.root).ifEmpty { "/" }.let { "Internal storage$it" }) }.toList() }

    /** Puts an item back and returns where it is now. */
    @Synchronized fun restore(path: String): String {
        val o = load(); val id = File(path).name; val e = o.optJSONObject(id) ?: throw IOException("That item is no longer in the recycle bin")
        val from = File(e.getString("from")); from.parentFile?.mkdirs()
        val to = File(from.parentFile, Fs.free(from.parent!!, from.name, e.getBoolean("dir")))
        if (!File(dir, id).renameTo(to)) throw IOException("Could not restore ${from.name}")
        o.remove(id); save(o); Fs.scan(to.path)
        return to.path
    }

    @Synchronized fun erase(path: String, job: Job? = null) { val o = load(); Fs.delete(path, job); o.remove(File(path).name); save(o) }
}
