package app.op13.desktop

import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

/** The app's side of the connection to [DeskHelper]. All calls run off the main thread. */
object HelperLink {
    enum class State { NOT_INSTALLED, NOT_RUNNING, NEEDS_PERMISSION, CONNECTING, CONNECTED }

    @Volatile var helper: IDeskHelper? = null
        private set
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val life = Binder()
    /** Waits for the next key combination, for the shortcut settings. */
    var onRecorded: ((Int) -> Unit)? = null
    lateinit var settings: () -> Bundle
    fun configure() { val b = settings(); call({ it.configure(b) }) }
    val listeners = LinkedHashSet<() -> Unit>()
    private var started = false

    private val events = object : IDeskEvents.Stub() {
        override fun shortcut(name: String) { main.post { DesktopService.session?.shortcut(name) } }
        override fun cursor(x: Float, y: Float) { main.post { DesktopService.screen?.at(x, y) } }
        override fun recorded(combo: Int) { main.post { onRecorded?.invoke(combo); onRecorded = null } }
        override fun inputs(names: MutableList<String>?) { main.post { DesktopService.inputs = names ?: emptyList(); DesktopService.notifyUi() } }
        override fun pointer(down: Boolean, x: Float, y: Float) { main.post { DesktopService.session?.pointer(down, x, y) } }
        override fun edge(zone: Int) { main.post { DesktopService.session?.edge(zone) } }
        override fun rest(x: Float, y: Float) { main.post { DesktopService.session?.rest(x, y) } }
    }

    fun <T> call(block: (IDeskHelper) -> T, done: (T?) -> Unit = {}) {
        io.execute {
            val r = try { helper?.let(block) } catch (e: Exception) { Log.w("HelperLink", "call failed: $e"); null }
            main.post { done(r) }
        }
    }

    private val pool = Executors.newCachedThreadPool()
    /** For calls that take a while, so that window control never waits for them. */
    fun <T> slow(block: (IDeskHelper) -> T, done: (T?) -> Unit = {}) {
        pool.execute { val r = try { helper?.let(block) } catch (e: Exception) { Log.w("HelperLink", "call failed: $e"); null }; main.post { done(r) } }
    }

    /** Fire and forget, straight from the UI thread. The calls are one-way, so they never block. */
    fun send(block: (IDeskHelper) -> Unit) { try { helper?.let(block) } catch (e: Exception) { Log.w("HelperLink", "send failed: $e") } }

    fun attach(b: IBinder?) {
        val h = b?.let { IDeskHelper.Stub.asInterface(it) }
        helper = h
        if (h != null) {
            try { b.linkToDeath({ if (helper === h) { helper = null; changed() } }, 0) } catch (_: Exception) { helper = null }
            call({ it.bindLife(life); it.listen(events); it.configure(settings()) })
        }
        changed()
    }

    private fun changed() = main.post { listeners.toList().forEach { it() } }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) = attach(b)
        override fun onServiceDisconnected(n: ComponentName?) = attach(null)
    }

    fun start() {
        if (started) return
        started = true
        Shizuku.addBinderReceivedListenerSticky { bind(); changed() }
        Shizuku.addBinderDeadListener { changed() }
        Shizuku.addRequestPermissionResultListener { _, _ -> bind(); changed() }
    }

    private fun granted() = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) { false }

    private val args by lazy {
        Shizuku.UserServiceArgs(ComponentName(DeskHelper.PKG, DeskHelper::class.java.name)).daemon(false).processNameSuffix("helper").version(6)
    }
    private var tries = 0
    private val retry = Runnable {
        if (helper == null && tries < 6) {
            // Clears a start that Shizuku gave up on, which would otherwise block new ones.
            try { Shizuku.unbindUserService(args, conn, true) } catch (e: Exception) { Log.w("HelperLink", "unbind: $e") }
            tryBind()
        }
    }

    fun bind() { tries = 0; tryBind() }

    private fun tryBind() {
        main.removeCallbacks(retry)
        if (helper != null || !granted()) return
        tries++
        try { Shizuku.bindUserService(args, conn) } catch (e: Exception) { Log.w("HelperLink", "bind failed", e) }
        main.postDelayed(retry, 10_000)
    }

    fun requestPermission() { try { Shizuku.requestPermission(1) } catch (e: Exception) { Log.w("HelperLink", "$e") } }

    fun state(c: Context): State = when {
        helper != null -> State.CONNECTED
        try { Shizuku.pingBinder() } catch (_: Exception) { false } -> if (granted()) State.CONNECTING else State.NEEDS_PERMISSION
        c.packageManager.getLaunchIntentForPackage(SHIZUKU) != null -> State.NOT_RUNNING
        else -> State.NOT_INSTALLED
    }

    const val SHIZUKU = "moe.shizuku.privileged.api"
}

/** Receives the helper's binder when it was started over ADB. Only root and shell may call it. */
class HelperProvider : ContentProvider() {
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val uid = Binder.getCallingUid()
        if (uid != 0 && uid != 2000) throw SecurityException("shell only")
        if (method == "attach") HelperLink.attach(extras?.getBinder("binder"))
        return Bundle()
    }
    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}
