package app.op13.desktop

import android.content.Context
import android.net.ConnectivityManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ImpersonationLevel
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.session.Session as SmbSession
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.PipeShare
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The server wants a user name and password. */
class NeedLogin(val host: String, val wrong: Boolean) : IOException("Sign in to $host")

/** Windows shares (SMB 2 and 3). Paths look like \\server\share\folder. */
object Net {
    private lateinit var app: Context
    private val sp get() = app.getSharedPreferences("net", Context.MODE_PRIVATE)
    fun init(c: Context) { app = c.applicationContext }

    // ---------- saved places and passwords ----------

    val places: List<String> get() = sp.getString("places", "")!!.split("\n").filter { it.isNotEmpty() }
    fun addPlace(p: String) { val t = p.trimEnd('\\'); if (places.none { it.equals(t, true) }) sp.edit().putString("places", (places + t).joinToString("\n")).apply() }
    fun removePlace(p: String) = sp.edit().putString("places", places.filter { !it.equals(p, true) }.joinToString("\n")).apply()

    private class Login(val user: String, val pass: CharArray)
    private val logins = ConcurrentHashMap<String, Login>()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("dop_net", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("dop_net", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    /** Passwords are only stored when asked to, encrypted with a key that never leaves the phone's secure hardware. */
    fun login(host: String, user: String, pass: String, remember: Boolean) {
        val h = host.lowercase()
        logins[h] = Login(user, pass.toCharArray()); drop(h)
        if (remember) {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
            val data = c.iv + c.doFinal("$user\n$pass".toByteArray())
            sp.edit().putString("login_$h", Base64.encodeToString(data, Base64.NO_WRAP)).apply()
        } else sp.edit().remove("login_$h").apply()
    }

    fun forget(host: String) { val h = host.lowercase(); logins.remove(h); drop(h); sp.edit().remove("login_$h").apply() }

    private fun saved(h: String): Login? = logins[h] ?: try {
        sp.getString("login_$h", null)?.let {
            val d = Base64.decode(it, Base64.NO_WRAP)
            val t = String(Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, d, 0, 12)) }.doFinal(d, 12, d.size - 12))
            Login(t.substringBefore('\n'), t.substringAfter('\n').toCharArray()).also { l -> logins[h] = l }
        }
    } catch (_: Exception) { null }

    // ---------- connections ----------

    /** One client per server: a shared one would hand out a connection that is still being closed. */
    private fun client() = SMBClient(SmbConfig.builder().withTimeout(20, TimeUnit.SECONDS).withSoTimeout(30, TimeUnit.SECONDS).withDfsEnabled(false).withMultiProtocolNegotiate(true).withBufferSize(1 shl 20).build())
    private val sessions = HashMap<String, SmbSession>()

    private fun drop(h: String) { synchronized(sessions) { sessions.remove(h) }?.let { s -> Executors.newSingleThreadExecutor().apply { execute { try { s.connection.close(true) } catch (_: Exception) {} }; shutdown() } } }

    private fun session(host: String): SmbSession {
        val h = host.lowercase()
        synchronized(sessions) {
            sessions[h]?.let { if (it.connection.isConnected) return it; sessions.remove(h) }
            val port = h.substringAfter(':', "").toIntOrNull() ?: SMBClient.DEFAULT_PORT
            val con = try { client().connect(h.substringBefore(':'), port) } catch (e: Exception) { throw IOException("Could not reach $host. Check the name and that both devices are on the same network.") }
            val l = saved(h)
            try {
                val auth = if (l == null) AuthenticationContext.guest() else {
                    val domain = l.user.substringBefore('\\', ""); AuthenticationContext(l.user.substringAfter('\\'), l.pass, domain)
                }
                return con.authenticate(auth).also { sessions[h] = it }
            } catch (e: Exception) { try { con.close(true) } catch (_: Exception) {}; throw NeedLogin(host, l != null) }
        }
    }

    fun parts(p: String): List<String> = p.trim('\\').split('\\').filter { it.isNotEmpty() }
    private fun inner(p: String) = parts(p).drop(2).joinToString("\\")

    private fun <T> disk(p: String, block: (DiskShare, String) -> T): T {
        val a = parts(p); if (a.size < 2) throw IOException("Open a shared folder first")
        var again = true
        while (true) {
            try {
                val share = session(a[0]).connectShare(a[1]) as? DiskShare ?: throw IOException("${a[1]} is not a shared folder")
                return block(share, inner(p))
            } catch (e: SMBApiException) {
                val st = e.status.name; android.util.Log.i("OPDesktop", "smb $st")
                if (st == "STATUS_ACCESS_DENIED" || st == "STATUS_LOGON_FAILURE") {
                    if (saved(a[0].lowercase()) == null) { drop(a[0].lowercase()); throw NeedLogin(a[0], false) }
                    throw IOException("You don't have permission to do that on ${a[0]}")
                }
                if (again && (st == "STATUS_USER_SESSION_DELETED" || st == "STATUS_NETWORK_NAME_DELETED" || st == "STATUS_NETWORK_SESSION_EXPIRED")) { again = false; drop(a[0].lowercase()); continue }
                throw IOException(when (st) {
                    "STATUS_BAD_NETWORK_NAME" -> "There is no share called ${a[1]} on ${a[0]}"
                    "STATUS_OBJECT_NAME_NOT_FOUND", "STATUS_OBJECT_PATH_NOT_FOUND", "STATUS_NO_SUCH_FILE" -> "The file or folder no longer exists"
                    "STATUS_OBJECT_NAME_COLLISION" -> "That name is already used"
                    "STATUS_SHARING_VIOLATION" -> "The file is in use on ${a[0]}"
                    "STATUS_DISK_FULL" -> "There is no space left on ${a[0]}"
                    "STATUS_DIRECTORY_NOT_EMPTY" -> "The folder is not empty"
                    else -> "${a[0]} answered: $st"
                })
            } catch (e: com.hierynomus.protocol.transport.TransportException) {
                android.util.Log.w("OPDesktop", "smb transport", e)
                drop(a[0].lowercase()); if (again) { again = false; continue }; throw IOException("The connection to ${a[0]} was lost")
            }
        }
    }

    // ---------- files ----------

    private val ALL = EnumSet.allOf(SMB2ShareAccess::class.java)

    fun list(p: String): List<Item> {
        val a = parts(p)
        if (a.size == 1) return shares(a[0]).map { Item("\\\\${a[0]}\\$it", it, true, 0, 0, note = "Shared folder") }
        return disk(p) { s, dir ->
            s.list(dir).filter { it.fileName != "." && it.fileName != ".." }.map {
                val at = it.fileAttributes
                Item("${p.trimEnd('\\')}\\${it.fileName}", it.fileName, at and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L, it.endOfFile, it.lastWriteTime.toEpochMillis(),
                    hidden = at and FileAttributes.FILE_ATTRIBUTE_HIDDEN.value != 0L || it.fileName.startsWith("."))
            }
        }
    }

    fun stat(p: String): Item? {
        val a = parts(p)
        if (a.size <= 2) return Item(p, a.last(), true, 0, 0)
        return disk(p) { s, f ->
            try { val i = s.getFileInformation(f); Item(p, a.last(), i.standardInformation.isDirectory, i.standardInformation.endOfFile, i.basicInformation.lastWriteTime.toEpochMillis()) }
            catch (e: SMBApiException) { if (e.status.name.contains("NOT_FOUND") || e.status.name == "STATUS_NO_SUCH_FILE") null else throw e }
        }
    }

    fun mkdir(p: String) = disk(p) { s, f -> s.mkdir(f) }
    fun delete(p: String, dir: Boolean) = disk(p) { s, f -> if (dir) s.rmdir(f, false) else s.rm(f) }

    fun rename(from: String, to: String, replace: Boolean = false) = disk(from) { s, f ->
        s.open(f, EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ), null, ALL, SMB2CreateDisposition.FILE_OPEN, null).use { it.rename(inner(to), replace) }
    }

    fun input(p: String): InputStream = disk(p) { s, f ->
        val h = s.openFile(f, EnumSet.of(AccessMask.GENERIC_READ), null, ALL, SMB2CreateDisposition.FILE_OPEN, null)
        val size = h.fileInformation.standardInformation.endOfFile
        // Stops at the known length: some servers answer a read past the end with something unreadable.
        object : InputStream() {
            private var at = 0L
            override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 1) -1 else b[0].toInt() and 255 }
            override fun read(b: ByteArray, o: Int, n: Int): Int {
                if (n == 0) return 0
                val want = minOf(n.toLong(), size - at).toInt(); if (want <= 0) return -1
                val got = h.read(b, at, o, want); if (got > 0) at += got
                return got
            }
            override fun close() = h.close()
        }
    }

    fun output(p: String): OutputStream = disk(p) { s, f ->
        val h = s.openFile(f, EnumSet.of(AccessMask.GENERIC_WRITE), null, ALL, SMB2CreateDisposition.FILE_OVERWRITE_IF, null)
        object : FilterOutputStream(h.outputStream) {
            override fun write(b: ByteArray, o: Int, n: Int) = out.write(b, o, n)
            override fun close() { try { super.close() } finally { h.close() } }
        }
    }

    /** Total and free bytes. */
    fun space(p: String): Pair<Long, Long>? = try { disk(p) { s, _ -> s.shareInformation.let { it.totalSpace to it.freeSpace } } } catch (_: Exception) { null }

    // ---------- finding shares and computers ----------

    /** Asks the server for its shares: the NetShareEnum call of the Server Service, over its named pipe. */
    private fun shares(host: String): List<String> {
        val out: ByteArray = try {
            val pipe = session(host).connectShare("IPC$") as PipeShare
            pipe.open("srvsvc", SMB2ImpersonationLevel.Impersonation, EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE), null, ALL, SMB2CreateDisposition.FILE_OPEN, null).use { f ->
                fun packet(type: Int, call: Int, body: ByteArray): ByteArray = ByteBuffer.allocate(16 + body.size).order(ByteOrder.LITTLE_ENDIAN)
                    .put(5).put(0).put(type.toByte()).put(3).putInt(0x10).putShort((16 + body.size).toShort()).putShort(0).putInt(call).put(body).array()
                fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                f.transact(packet(11, 1, ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN).putShort(4280).putShort(4280).putInt(0).putInt(1).putShort(0).putShort(1)
                    .put(hex("c84f324b7016d30112785a47bf6ee188")).putInt(3).put(hex("045d888aeb1cc9119fe808002b104860")).putInt(2).array()))
                val name = "\\\\${host.substringBefore(':')}\u0000"
                val b = ByteBuffer.allocate(256 + name.length * 2).order(ByteOrder.LITTLE_ENDIAN)
                b.putInt(0).putShort(0).putShort(15)
                b.putInt(0x20000).putInt(name.length).putInt(0).putInt(name.length).put(name.toByteArray(Charsets.UTF_16LE))
                while ((b.position() - 8) % 4 != 0) b.put(0)
                b.putInt(1).putInt(1).putInt(0x20004).putInt(0).putInt(0).putInt(-1).putInt(0x20008).putInt(0)
                var r = f.transact(packet(0, 2, b.array().copyOf(b.position())))
                val all = java.io.ByteArrayOutputStream()
                while (true) {
                    val h = ByteBuffer.wrap(r).order(ByteOrder.LITTLE_ENDIAN)
                    if (r.size < 24 || r[2].toInt() != 2) throw IOException("$host did not list its shares")
                    val len = h.getShort(8).toInt() and 0xFFFF
                    while (r.size < len) { val more = ByteArray(len - r.size); val n = f.read(more); if (n <= 0) break; r += more.copyOf(n) }
                    all.write(r, 24, minOf(len, r.size) - 24)
                    if (r[3].toInt() and 2 != 0) break
                    val next = ByteArray(8192); val n = f.read(next); if (n <= 0) break; r = next.copyOf(n)
                }
                all.toByteArray()
            }
        } catch (e: SMBApiException) {
            if (saved(host.lowercase()) == null) { drop(host.lowercase()); throw NeedLogin(host, false) }
            throw IOException("$host does not list its shares. Type the full path, such as \\\\$host\\share.")
        }
        val b = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        b.position(12); val n = b.getInt(); if (b.getInt() == 0 || n !in 0..10000) return emptyList(); b.getInt()
        val types = IntArray(n) { b.getInt(); val t = b.getInt(); b.getInt(); t }
        fun str(): String { b.getInt(); b.getInt(); val len = b.getInt(); val raw = ByteArray(len * 2); b.get(raw); while (b.position() % 4 != 0 && b.hasRemaining()) b.get(); return String(raw, Charsets.UTF_16LE).trimEnd('\u0000') }
        return (0 until n).map { val name = str(); str(); name to types[it] }.filter { (name, t) -> t and 0xFFFF == 0 && !name.endsWith("$") }.map { it.first }.sortedBy { it.lowercase() }
    }

    /** Looks for computers with file sharing in the phone's own local network (at most 254 addresses). */
    fun scan(found: (String) -> Unit) {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val la = cm.allNetworks.mapNotNull { cm.getLinkProperties(it) }.filter { l -> l.interfaceName?.let { it.startsWith("wlan") || it.startsWith("eth") || it.startsWith("usb") } == true }
            .flatMap { it.linkAddresses }.firstOrNull { it.address is Inet4Address && it.address.isSiteLocalAddress } ?: throw IOException("Connect the phone to Wi-Fi or a wired network first")
        val me = la.address.address
        val pool = Executors.newFixedThreadPool(32)
        for (i in 1..254) {
            if (i == me[3].toInt() and 255) continue
            pool.execute {
                val a = java.net.InetAddress.getByAddress(byteArrayOf(me[0], me[1], me[2], i.toByte()))
                try { Socket().use { it.connect(InetSocketAddress(a, 445), 700) }; found(a.hostAddress!!) } catch (_: Exception) {}
            }
        }
        pool.shutdown(); pool.awaitTermination(15, TimeUnit.SECONDS)
    }
}
