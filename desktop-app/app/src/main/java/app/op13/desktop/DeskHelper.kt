package app.op13.desktop

import android.app.ActivityManager
import android.content.AttributionSource
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import java.lang.reflect.Method
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Runs with ADB shell rights: started by Shizuku, or from a computer with start-helper.sh.
 * It exposes a fixed list of window actions, only to this app, and never runs caller-supplied commands.
 */
class DeskHelper : IDeskHelper.Stub() {
    private val appUid: Int = run("pm", "list", "packages", "-U", PKG).lines()
        .firstOrNull { it.startsWith("package:$PKG ") }?.substringAfter("uid:")?.trim()?.toIntOrNull() ?: -1

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        val uid = Binder.getCallingUid()
        val system = uid == 0 || uid == 2000 || uid == Process.myUid()
        if (uid != appUid && !system) throw SecurityException("uid $uid not allowed")
        return super.onTransact(code, data, reply, flags)
    }

    private val atm: Any by lazy {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
    }

    private fun method(target: Any, name: String, vararg count: Int): Method =
        target.javaClass.methods.filter { it.name == name && (count.isEmpty() || it.parameterCount in count) }
            .maxByOrNull { it.parameterCount } ?: throw NoSuchMethodException(name)

    private fun field(o: Any, name: String): Any? {
        var c: Class<*>? = o.javaClass
        while (c != null) {
            try { return c.getDeclaredField(name).apply { isAccessible = true }.get(o) } catch (_: NoSuchFieldException) { c = c.superclass }
        }
        return null
    }

    private fun <T> asShell(block: () -> T): T {
        val id = Binder.clearCallingIdentity()
        try { return block() } catch (e: Throwable) {
            val root = generateSequence(e) { it.cause }.last()
            Log.w(TAG, "helper call failed", root)
            throw IllegalStateException(root.toString())
        } finally { Binder.restoreCallingIdentity(id) }
    }

    private fun rawTasks(): List<ActivityManager.RunningTaskInfo> {
        val m = method(atm, "getTasks")
        val args = m.parameterTypes.mapIndexed { i, t ->
            when { i == 0 -> 100; t == Boolean::class.javaPrimitiveType -> false; else -> -1 }
        }.toTypedArray()
        @Suppress("UNCHECKED_CAST")
        return m.invoke(atm, *args) as List<ActivityManager.RunningTaskInfo>
    }

    private fun winConfig(t: Any): Any? = (field(t, "configuration") as? Configuration)?.let { field(it, "windowConfiguration") }

    /** Task ids from front to back. getTasks alone is ordered by last use, which is not always what is on top. */
    private fun stacking(displayId: Int): List<Int> = try {
        val m = method(atm, "getAllRootTaskInfosOnDisplay", 1)
        (m.invoke(atm, displayId) as List<*>).filterNotNull().flatMap { r -> (field(r, "childTaskIds") as? IntArray)?.reversed()?.plus(field(r, "taskId") as Int) ?: listOf(field(r, "taskId") as Int) }
    } catch (e: Throwable) { Log.w(TAG, "stacking: $e"); emptyList() }

    override fun tasks(displayId: Int): MutableList<Bundle> = asShell {
        val order = stacking(displayId)
        rawTasks().filter { field(it, "displayId") == displayId }.sortedBy { t -> order.indexOf(t.taskId).let { if (it < 0) 999 else it } }.mapNotNull { t ->
            val wc = winConfig(t) ?: return@mapNotNull null
            if (wc.javaClass.getMethod("getActivityType").invoke(wc) != 1) return@mapNotNull null
            Bundle().apply {
                putInt("id", t.taskId)
                putString("pkg", (t.baseActivity ?: t.topActivity)?.packageName)
                (field(t, "taskDescription") as? ActivityManager.TaskDescription)?.let { d ->
                    putString("title", d.label)
                    // The bar has the app's status bar colour. When that is see-through, the app says itself whether it needs dark symbols.
                    val c = d.statusBarColor; val look = (try { d.javaClass.getMethod("getSystemBarsAppearance").invoke(d) as Int } catch (_: Exception) { 0 }) or (field(t, "topActivitySystemBarsAppearance") as? Int ?: 0)
                    putBoolean("light", if (android.graphics.Color.alpha(c) > 200) android.graphics.Color.luminance(c) > .4f else if (look and 8 != 0) true else android.graphics.Color.alpha(d.backgroundColor) > 200 && android.graphics.Color.luminance(d.backgroundColor) > .4f)
                }
                putString("cls", t.baseActivity?.className)
                putBoolean("visible", field(t, "isVisible") as? Boolean ?: true)
                putBoolean("focused", field(t, "isFocused") as? Boolean ?: false)
                putInt("mode", wc.javaClass.getMethod("getWindowingMode").invoke(wc) as Int)
                putParcelable("bounds", Rect(wc.javaClass.getMethod("getBounds").invoke(wc) as Rect))
            }
        }.toMutableList()
    }

    /** Applies a window change to one task through the system's own window organizer. */
    private fun change(taskId: Int, animated: Boolean = false, type: Int = 6, edit: (wct: Any, token: Any) -> Unit) {
        val task = rawTasks().firstOrNull { it.taskId == taskId } ?: return
        val token = field(task, "token")!!
        val wctC = Class.forName("android.window.WindowContainerTransaction")
        val wct = wctC.getConstructor().newInstance()
        edit(wct, token)
        val org = Class.forName("android.window.WindowOrganizer")
        val o = org.getConstructor().newInstance()
        // 6 is TRANSIT_CHANGE. A mode change has to be a transition, or the visible frame is left behind.
        if (animated) org.getMethod("startNewTransition", Int::class.javaPrimitiveType, wctC).invoke(o, type, wct)
        else org.getMethod("applyTransaction", wctC).invoke(o, wct)
    }

    private fun wctCall(wct: Any, name: String, token: Any, type: Class<*>, value: Any) {
        val tokenC = Class.forName("android.window.WindowContainerToken")
        wct.javaClass.getMethod(name, tokenC, type).invoke(wct, token, value)
    }

    override fun focus(taskId: Int, displayId: Int) = asShell {
        // 3 is TRANSIT_TO_FRONT. Without a transition the window gets the focus but can stay drawn behind another one.
        change(taskId, true, 3) { w, t -> wctCall(w, "reorder", t, Boolean::class.javaPrimitiveType!!, true) }
        method(atm, "setFocusedTask", 1).invoke(atm, taskId); Unit
    }

    override fun minimize(taskId: Int) = asShell {
        change(taskId) { w, t -> wctCall(w, "reorder", t, Boolean::class.javaPrimitiveType!!, false) }
    }

    /** resizeTask runs as a proper system transition. A plain transaction would leave the visible frame at its old size. */
    override fun setBounds(taskId: Int, bounds: Rect) = asShell {
        val wc = rawTasks().firstOrNull { it.taskId == taskId }?.let(::winConfig)
        if (wc != null && wc.javaClass.getMethod("getWindowingMode").invoke(wc) != 5)
            change(taskId, true) { w, t -> wctCall(w, "setWindowingMode", t, Int::class.javaPrimitiveType!!, 5); wctCall(w, "setBounds", t, Rect::class.java, bounds) }
        else method(atm, "resizeTask", 3).invoke(atm, taskId, bounds, 0); Unit
    }

    override fun fullscreen(taskId: Int) = asShell {
        change(taskId, true) { w, t -> wctCall(w, "setWindowingMode", t, Int::class.javaPrimitiveType!!, 1); wctCall(w, "setBounds", t, Rect::class.java, Rect()) }
    }

    override fun close(taskId: Int) = asShell { method(atm, "removeTask", 1).invoke(atm, taskId); Unit }

    override fun canHostApps(displayId: Int): Boolean = asShell {
        run("cmd", "display", "get-displays").lines().firstOrNull { it.contains("Display id $displayId:") }?.contains("canHostTasks true") == true
    }

    // ---------- virtual screen, for monitors that Android only mirrors to ----------

    private var screen: VirtualDisplay? = null

    /** The system checks that the caller's package matches the shell uid, so present as the shell. */
    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName() = "com.android.shell"
        override fun getOpPackageName() = "com.android.shell"
        override fun getApplicationContext(): Context = this
        override fun getAttributionSource(): AttributionSource = AttributionSource.Builder(Process.myUid()).setPackageName("com.android.shell").build()
    }

    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val task = FutureTask(block)
        Handler(Looper.getMainLooper()).post(task)
        return task.get(5, TimeUnit.SECONDS)
    }

    private val displays: DisplayManager by lazy {
        val at = Class.forName("android.app.ActivityThread")
        val thread = at.getMethod("currentActivityThread").invoke(null) ?: onMain { at.getMethod("systemMain").invoke(null) }
        val sys = at.getMethod("getSystemContext").invoke(thread) as Context
        DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(ShellContext(sys))
    }

    override fun createScreen(surface: Surface, width: Int, height: Int, dpi: Int): Int = asShell { open(SCREEN_NAME, surface, width, height, dpi) }

    private fun open(name: String, surface: Surface, width: Int, height: Int, dpi: Int): Int {
        screen?.release()
        keys.reset(); lastInput = SystemClock.uptimeMillis(); mouse.resize(width, height)
        // public, presentation, own content, touch, remove apps with it, trusted, own focus. No system decorations:
        // those would add the phone's status bar, and the taskbar shows the clock and status itself.
        // Deliberately not "always unlocked": the desktop locks together with the phone.
        var flags = 1 or 2 or 8 or (1 shl 6) or (1 shl 8) or (1 shl 10) or (1 shl 14)
        // On a monitor the phone keeps the focus, because it captures the mouse and keyboard there.
        if (name == SCREEN_NAME) flags = flags or (1 shl 16)
        val v = displays.createVirtualDisplay(VirtualDisplayConfig.Builder(name, width, height, dpi).setFlags(flags).setSurface(surface).setRequestedRefreshRate(hz.toFloat()).build())
        screen = v
        return v?.display?.displayId ?: -1
    }

    override fun releaseScreen() = asShell { screen?.release(); screen = null; phone?.release(); phone = null; raw.set(false) }
    override fun setScreen(surface: Surface?, width: Int, height: Int, dpi: Int) = asShell {
        screen?.let { v -> v.resize(width, height, dpi); if (surface != null) v.surface = surface; mouse.resize(width, height) }; Unit
    }
    override fun viewerSize(width: Int, height: Int, dpi: Int) = viewer.size(width, height, dpi)

    private val input: Any by lazy { Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null)!! }
    private val injectM by lazy { input.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType) }
    private val setDisplay by lazy { InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType) }
    private val setButton by lazy { MotionEvent::class.java.getMethod("setActionButton", Int::class.javaPrimitiveType) }

    /** Input only ever goes to the screen this helper created, never to the phone's own screen. */
    private fun inject(e: InputEvent, displayId: Int) {
        if (screen?.display?.displayId != displayId) return
        lastInput = SystemClock.uptimeMillis()
        if (e is MotionEvent && (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL))
            try { events?.pointer(e.actionMasked == MotionEvent.ACTION_DOWN, e.x, e.y) } catch (_: Exception) {}
        val id = Binder.clearCallingIdentity()
        try { setDisplay.invoke(e, displayId); injectM.invoke(input, e, 0) } catch (t: Throwable) { Log.w(TAG, "input failed", t) } finally { Binder.restoreCallingIdentity(id) }
    }

    override fun motion(e: MotionEvent, displayId: Int) = inject(e, displayId)
    override fun press(e: MotionEvent, displayId: Int, button: Int) { if (button != 0) setButton.invoke(e, button); inject(e, displayId) }
    override fun key(e: KeyEvent, displayId: Int) { if (keys.handle(e)) lastInput = SystemClock.uptimeMillis() else inject(e, displayId) }

    @Volatile private var lastInput = 0L
    override fun idleMs(): Long = if (screen == null) -1 else SystemClock.uptimeMillis() - lastInput

    private var events: IDeskEvents? = null
    override fun listen(e: IDeskEvents?) { events = e }
    private fun tell(block: (IDeskEvents) -> Unit) { try { events?.let(block) } catch (e: Exception) { Log.w(TAG, "event: $e") } }
    private val keys = Shortcuts({ name -> tell { it.shortcut(name) } }, { c -> tell { it.recorded(c) } })
    private val mouse: Mouse = Mouse({ e, b -> screen?.display?.displayId?.let { press(e, it, b) } }, { x, y -> tell { it.cursor(x, y) } }, { n -> tell { it.shortcut(n) } }, { z -> tell { it.edge(z) } }, { x, y -> tell { it.rest(x, y) } })
    private val raw = RawInput(mouse, { e -> screen?.display?.displayId?.let { key(e, it) } }, { n -> tell { it.inputs(n) } })
    @Volatile private var hz = 60

    override fun pointerMove(dx: Float, dy: Float) = mouse.move(dx, dy)
    override fun pointerButton(button: Int, down: Boolean) = mouse.button(button, down)
    override fun pointerScroll(h: Float, v: Float) = mouse.scroll(h, v)
    override fun record(on: Boolean) { keys.recording = on }
    override fun grab(on: Boolean) = raw.set(on)
    override fun configure(b: Bundle) { keys.configure(b); mouse.configure(b); raw.configure(b); hz = b.getInt("hz", 60).coerceIn(30, 120) }

    // ---------- display, sound and apps ----------

    override fun monitorMode(displayId: Int, width: Int, height: Int, rate: Float) = asShell {
        require(displayId != 0) { "never changes the phone's own screen" }
        if (width <= 0) run("cmd", "display", "clear-user-preferred-display-mode", "$displayId") else run("cmd", "display", "set-user-preferred-display-mode", "$width", "$height", "$rate", "$displayId", "false")
        Unit
    }

    private var routed = false; private var before: Any? = null
    /** Sends media sound to one output. Type 0 gives the choice back to Android. */
    override fun audioRoute(type: Int, address: String?): Boolean = asShell {
        displays
        val at = Class.forName("android.app.ActivityThread"); val sys = at.getMethod("getSystemContext").invoke(at.getMethod("currentActivityThread").invoke(null)) as Context
        val am = AudioManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(ShellContext(sys))
        val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val all = AudioManager::class.java.getMethod("getAudioProductStrategies").invoke(null) as List<*>
        val st = all.first { it!!.javaClass.getMethod("supportsAudioAttributes", AudioAttributes::class.java).invoke(it, media) as Boolean }!!
        val dc = Class.forName("android.media.AudioDeviceAttributes")
        if (type == 0) { // back to what Android had chosen before DOP changed it
            if (routed) { routed = false; val b = before; before = null
                if (b != null) AudioManager::class.java.getMethod("setPreferredDeviceForStrategy", st.javaClass, dc).invoke(am, st, b) else AudioManager::class.java.getMethod("removePreferredDeviceForStrategy", st.javaClass).invoke(am, st) }
            true
        } else {
            if (!routed) { before = AudioManager::class.java.getMethod("getPreferredDeviceForStrategy", st.javaClass).invoke(am, st); routed = true }
            val dev = dc.getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java).newInstance(2, type, address ?: "") // 2 is ROLE_OUTPUT
            AudioManager::class.java.getMethod("setPreferredDeviceForStrategy", st.javaClass, dc).invoke(am, st, dev) as Boolean
        }
    }

    private val systemContext: Context by lazy { displays; val at = Class.forName("android.app.ActivityThread"); at.getMethod("getSystemContext").invoke(at.getMethod("currentActivityThread").invoke(null)) as Context }
    private fun service(name: String) = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, name) as IBinder?

    /** The most common colour in each area, as it is on the screen right now. Nothing is stored. */
    override fun barColors(displayId: Int, rects: IntArray): IntArray = asShell {
        require(displayId != 0) { "only the desktop's own screen" }
        val sc = Class.forName("android.window.ScreenCaptureInternal"); val ac = Class.forName("android.window.ScreenCaptureInternal\$CaptureArgs"); val bc = Class.forName("android.window.ScreenCaptureInternal\$CaptureArgs\$Builder")
        val wm = Class.forName("android.view.IWindowManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, service("window"))!!
        IntArray(rects.size / 4) { i ->
            val b = bc.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            bc.getMethod("setSourceCrop", Rect::class.java).invoke(b, Rect(rects[i * 4], rects[i * 4 + 1], rects[i * 4 + 2], rects[i * 4 + 3]))
            val l = sc.getMethod("createSyncCaptureListener").invoke(null)!!
            method(wm, "captureDisplay", 3).invoke(wm, displayId, ac.cast(bc.getMethod("build").invoke(b)), l)
            val shot = l.javaClass.getMethod("getBuffer").apply { isAccessible = true }.invoke(l) ?: return@IntArray 0
            val hard = shot.javaClass.getMethod("asBitmap").apply { isAccessible = true }.invoke(shot) as android.graphics.Bitmap
            val m = hard.copy(android.graphics.Bitmap.Config.ARGB_8888, false); hard.recycle()
            val px = IntArray(m.width * m.height); m.getPixels(px, 0, m.width, 0, 0, m.width, m.height)
            val sorted = px.sortedBy { android.graphics.Color.luminance(it) }; m.recycle()
            sorted[sorted.size / 2] or (255 shl 24)
        }
    }

    /** A small picture of a window, for Task view and snap assist. Windows that forbid screenshots have none. */
    override fun snapshot(taskId: Int, width: Int): android.graphics.Bitmap? = asShell {
        val tsm = method(atm, "getTaskSnapshotManager", 0).invoke(atm)!!; val m = method(tsm, "takeTaskSnapshot")
        val snap = m.invoke(tsm, *m.parameterTypes.mapIndexed { i, _ -> if (i == 0) taskId else false }.toTypedArray()) ?: return@asShell null
        if (snap.javaClass.getMethod("isRealSnapshot").invoke(snap) != true) return@asShell null
        val hard = (try { snap.javaClass.getMethod("wrapToBitmap").invoke(snap) } catch (_: NoSuchMethodException) {
            android.graphics.Bitmap.wrapHardwareBuffer(snap.javaClass.getMethod("getHardwareBuffer").invoke(snap) as android.hardware.HardwareBuffer, null) }) as android.graphics.Bitmap? ?: return@asShell null
        val soft = hard.copy(android.graphics.Bitmap.Config.ARGB_8888, false); val w = width.coerceIn(64, 640)
        android.graphics.Bitmap.createScaledBitmap(soft, w, (w.toLong() * soft.height / soft.width).toInt().coerceIn(1, 1200), true)
    }

    private val tether: Any by lazy {
        val c = Class.forName("android.net.TetheringManager"); val ctx = ShellContext(systemContext)
        c.declaredConstructors.first { it.parameterCount == 2 }.apply { isAccessible = true }.newInstance(ctx, java.util.function.Supplier { service("tethering") })
    }
    override fun hotspot(on: Boolean): Boolean = asShell {
        val c = tether.javaClass
        if (!on) c.getMethod("stopTethering", Int::class.javaPrimitiveType).invoke(tether, 0) else {
            val cb = Class.forName("android.net.TetheringManager\$StartTetheringCallback"); val done = java.util.concurrent.CountDownLatch(1); var error = 0
            val proxy = java.lang.reflect.Proxy.newProxyInstance(cb.classLoader, arrayOf(cb)) { _, m, a -> when (m.name) { "onTetheringFailed" -> { error = a[0] as Int; done.countDown() }; "onTetheringStarted" -> done.countDown(); "hashCode" -> return@newProxyInstance 1; "equals" -> return@newProxyInstance false; "toString" -> return@newProxyInstance "cb" }; null }
            val rq = Class.forName("android.net.TetheringManager\$TetheringRequest"); val b = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder").getConstructor(Int::class.javaPrimitiveType).newInstance(0) // 0 is Wi-Fi
            c.getMethod("startTethering", rq, java.util.concurrent.Executor::class.java, cb).invoke(tether, b.javaClass.getMethod("build").invoke(b), java.util.concurrent.Executor { it.run() }, proxy)
            done.await(8, TimeUnit.SECONDS); if (error != 0) throw IllegalStateException("hotspot error $error")
        }
        true
    }
    override fun hotspotOn(): Boolean = asShell { run("dumpsys", "tethering").lines().any { Regex("\\s*(wlan|ap|swlan|softap)\\w* - TetheredState - .*").matches(it) } }
    override fun dnd(on: Boolean) = asShell { run("cmd", "notification", "set_dnd", if (on) "priority" else "off"); Unit }

    /** Temperatures, processor, memory and running apps. */
    override fun stats(): Bundle = asShell {
        val b = Bundle()
        val th = run("dumpsys", "thermalservice").substringAfter("Current temperatures from HAL", "").substringBefore("Current cooling")
        val t = Regex("mValue=([-0-9.]+), mType=(\\d+), mName=([^,}]+)").findAll(th).map { Triple(it.groupValues[1].toFloat(), it.groupValues[2].toInt(), it.groupValues[3]) }.filter { it.first in 1f..130f }.toList()
        fun max(vararg type: Int) = t.filter { it.second in type }.maxOfOrNull { it.first } ?: 0f
        b.putFloat("cpu", max(0)); b.putFloat("gpu", max(1)); b.putFloat("battery", max(2)); b.putFloat("skin", max(3)); b.putFloat("usb", max(4))
        val mem = java.io.File("/proc/meminfo").readLines().associate { it.substringBefore(':') to (Regex("\\d+").find(it.substringAfter(':'))?.value?.toLong() ?: 0L) }
        b.putLong("memTotal", mem["MemTotal"] ?: 0); b.putLong("memFree", mem["MemAvailable"] ?: 0)
        val out = run("top", "-b", "-n", "2", "-d", "1", "-o", "USER,%CPU,RES,PID").substringAfterLast("Tasks:").lines()
        val cpu = out.firstOrNull { "%idle" in it }; val all = Regex("(\\d+)%cpu").find(cpu ?: "")?.groupValues?.get(1)?.toFloat() ?: 800f; val idle = Regex("(\\d+)%idle").find(cpu ?: "")?.groupValues?.get(1)?.toFloat() ?: all
        b.putFloat("load", (1 - idle / all).coerceIn(0f, 1f) * 100)
        val use = HashMap<Int, FloatArray>()
        out.forEach { l -> val p = l.trim().split(Regex("\\s+")); val m = Regex("u0_a(\\d+)").matchEntire(p[0]); if (m != null && p.size >= 4) {
            val a = use.getOrPut(10000 + m.groupValues[1].toInt()) { FloatArray(2) }; a[0] += (p[1].toFloatOrNull() ?: 0f) * 100 / all
            a[1] += p[2].let { r -> (r.dropLast(1).toFloatOrNull() ?: 0f) * when (r.last()) { 'G' -> 1024f; 'M' -> 1f; 'K' -> 1 / 1024f; else -> 1 / 1048576f } } } }
        val top = use.entries.sortedByDescending { it.value[1] }.take(60)
        b.putIntArray("uids", top.map { it.key }.toIntArray()); b.putFloatArray("appCpu", top.map { it.value[0] }.toFloatArray()); b.putFloatArray("appMem", top.map { it.value[1] }.toFloatArray())
        b
    }

    override fun forceStop(pkg: String) = asShell { require(Regex("[A-Za-z0-9_.]+").matches(pkg) && pkg != PKG); run("am", "force-stop", pkg); Unit }

    // ---------- the phone's own screen in a window ----------

    private var phone: VirtualDisplay? = null
    override fun mirrorPhone(surface: Surface?, width: Int, height: Int): Boolean = asShell {
        phone?.release(); phone = null
        if (surface != null) { displays; phone = DisplayManager::class.java.getMethod("createVirtualDisplay", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Surface::class.java)
            .invoke(null, PHONE_NAME, width, height, 0, surface) as VirtualDisplay? }
        phone != null
    }
    /** The phone's own screen only takes input while its window is open on the desktop. */
    private fun toPhone(e: InputEvent) {
        if (phone == null) return
        val id = Binder.clearCallingIdentity()
        try { setDisplay.invoke(e, 0); injectM.invoke(input, e, 0) } catch (t: Throwable) { Log.w(TAG, "phone input", t) } finally { Binder.restoreCallingIdentity(id) }
    }
    override fun phoneMotion(e: MotionEvent) = toPhone(e)
    override fun phoneKey(e: KeyEvent) = toPhone(e)

    /** Shows the desktop in a window on a computer. The server only answers connections made through ADB. */
    private val viewer: ViewerServer = ViewerServer(
        open = { s, w, h, dpi -> asShell { if (screen != null) -1 else open(WINDOW_NAME, s, w, h, dpi).also { hideKeyboard(it) } } },
        resize = { s, w, h, dpi -> setScreen(s, w, h, dpi) },
        close = { releaseScreen() }, mouse = mouse, hz = { hz },
        key = { e -> screen?.display?.displayId?.let { key(e, it) } }, paste = ::pasteText).also { it.start() }

    private val clipboard: ClipboardManager by lazy {
        displays // creates the system context
        val at = Class.forName("android.app.ActivityThread"); val sys = at.getMethod("getSystemContext").invoke(at.getMethod("currentActivityThread").invoke(null)) as Context
        ClipboardManager::class.java.getDeclaredConstructor(Context::class.java, Handler::class.java).apply { isAccessible = true }.newInstance(ShellContext(sys), Handler(Looper.getMainLooper()))
    }

    /** Letters that have no key on Android's virtual keyboard are pasted, and the clipboard is put back afterwards. */
    private fun pasteText(t: String) {
        val id = screen?.display?.displayId ?: return
        try {
            val before = clipboard.primaryClip
            fun quiet(c: ClipData) = c.apply { description.extras = android.os.PersistableBundle().apply { putBoolean("com.android.systemui.SUPPRESS_CLIPBOARD_OVERLAY", true) } }
            clipboard.setPrimaryClip(quiet(ClipData.newPlainText("", t)))
            for (a in 0..1) { val now = SystemClock.uptimeMillis(); inject(KeyEvent(now, now, a, KeyEvent.KEYCODE_PASTE, 0, 0, -1, 0, 0, android.view.InputDevice.SOURCE_KEYBOARD), id) }
            Thread.sleep(120)
            if (before != null) clipboard.setPrimaryClip(quiet(before)) else clipboard.clearPrimaryClip()
        } catch (e: Throwable) { Log.w(TAG, "paste failed", e) }
    }

    /** The computer's own keyboard is used, so the phone keyboard must not pop up. 2 is DISPLAY_IME_POLICY_HIDE. */
    private fun hideKeyboard(displayId: Int) {
        try {
            val wm = Class.forName("android.view.IWindowManager\$Stub").getMethod("asInterface", IBinder::class.java)
                .invoke(null, Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "window"))!!
            method(wm, "setDisplayImePolicy", 2).invoke(wm, displayId, 2)
        } catch (e: Throwable) { Log.w(TAG, "keyboard policy", e) }
    }

    override fun nightMode(on: Boolean) = asShell { run("cmd", "uimode", "night", if (on) "yes" else "no"); Unit }

    override fun setDensity(displayId: Int, dpi: Int) = asShell {
        require(displayId != 0) { "never changes the phone's own screen" }
        if (dpi <= 0) run("wm", "density", "reset", "-d", "$displayId")
        else run("wm", "density", "${dpi.coerceIn(100, 480)}", "-d", "$displayId")
        Unit
    }

    override fun radio(which: String, on: Boolean) = asShell {
        when (which) {
            "wifi" -> run("svc", "wifi", if (on) "enable" else "disable")
            "bluetooth" -> run("svc", "bluetooth", if (on) "enable" else "disable")
        }
        Unit
    }

    override fun lockPhone() = asShell { run("input", "keyevent", "KEYCODE_SLEEP"); Unit }

    private var life: IBinder? = null // must stay referenced, or the death notice is lost

    override fun bindLife(token: IBinder) { life = token; token.linkToDeath({ exitProcess(0) }, 0) }

    override fun destroy() { exitProcess(0) }

    companion object {
        const val PKG = "app.op13.desktop"
        const val TAG = "DeskHelper"
        const val SCREEN_NAME = "DOP screen"
        const val WINDOW_NAME = "DOP window"
        const val PHONE_NAME = "DOP phone"

        private fun run(vararg cmd: String): String {
            val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            return out
        }

        /** Entry point for app_process when Shizuku is not used. Hands the binder to the app's provider. */
        @JvmStatic
        fun main(args: Array<String>) {
            @Suppress("DEPRECATION") Looper.prepareMainLooper()
            val helper = DeskHelper()
            val am = ActivityManager::class.java.getMethod("getService").invoke(null)!!
            val get = am.javaClass.methods.first { it.name == "getContentProviderExternal" }
            val holder = get.invoke(am, "$PKG.helper", 0, Binder(), null) ?: error("app provider not found")
            val provider = holder.javaClass.getField("provider").get(holder)!!
            val src = AttributionSource.Builder(Process.myUid()).setPackageName("com.android.shell").build()
            val extras = Bundle().apply { putBinder("binder", helper) }
            provider.javaClass.methods.first { it.name == "call" && it.parameterCount == 5 }
                .invoke(provider, src, "$PKG.helper", "attach", null, extras)
            println("Helper connected to DOP")
            Looper.loop()
        }
    }
}
