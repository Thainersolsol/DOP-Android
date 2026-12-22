package app.op13.desktop

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Hands single files to other apps. Only files the person opened, shared or dragged get an address here. */
class ShareProvider : ContentProvider() {
    override fun onCreate() = true
    private fun file(u: Uri): File = files[u.pathSegments.firstOrNull() ?: ""]?.let(::File) ?: throw FileNotFoundException("unknown file")
    override fun openFile(u: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(file(u), ParcelFileDescriptor.parseMode(mode))
    override fun getType(u: Uri): String = FileArt.mime(u.lastPathSegment ?: "")
    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = MatrixCursor(p ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
        val f = file(u); addRow(columnNames.map { when (it) { OpenableColumns.DISPLAY_NAME -> f.name; OpenableColumns.SIZE -> f.length(); else -> null } })
    }
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0

    companion object {
        private val files = ConcurrentHashMap<String, String>()
        fun uri(c: Context, path: String): Uri {
            val id = files.entries.firstOrNull { it.value == path }?.key ?: UUID.randomUUID().toString().also { files[it] = path }
            return Uri.Builder().scheme("content").authority("${c.packageName}.files").appendPath(id).appendPath(File(path).name).build()
        }
        fun view(c: Context, path: String): Intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri(c, path), FileArt.mime(path))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        fun send(c: Context, paths: List<String>): Intent {
            val uris = ArrayList(paths.map { uri(c, it) }); val types = paths.map { FileArt.mime(it) }.distinct()
            val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            i.type = types.singleOrNull() ?: "*/*"
            i.clipData = android.content.ClipData.newRawUri("", uris[0]).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
            return i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
