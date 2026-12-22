package app.op13.desktop

import android.os.Bundle
import android.os.FileObserver
import android.os.SystemClock
import android.system.Os
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.hypot

/** Everything a shortcut or a mouse button can do, with its standard keys. A combination is modifiers shl 16 or key code. */
object Actions {
    const val CTRL = 1; const val SHIFT = 2; const val ALT = 4; const val WIN = 8
    class A(val id: String, val label: String, val combo: Int)
    private fun k(m: Int, c: Int) = (m shl 16) or c
    val ALL = listOf(
        A("start", "Open Start", k(CTRL, KeyEvent.KEYCODE_ESCAPE)), A("search", "Search", k(WIN, KeyEvent.KEYCODE_S)), A("files", "File Explorer", k(WIN, KeyEvent.KEYCODE_E)),
        A("settings", "DOP Settings", k(WIN, KeyEvent.KEYCODE_I)), A("phone", "Phone window", k(WIN, KeyEvent.KEYCODE_P)), A("desktop", "Show desktop", k(WIN, KeyEvent.KEYCODE_D)),
        A("tasks", "Task view", k(WIN, KeyEvent.KEYCODE_TAB)), A("close", "Close window", k(ALT, KeyEvent.KEYCODE_F4)), A("fullscreen", "Full screen", k(0, KeyEvent.KEYCODE_F11)),
        A("snap_left", "Snap window left", k(WIN, KeyEvent.KEYCODE_DPAD_LEFT)), A("snap_right", "Snap window right", k(WIN, KeyEvent.KEYCODE_DPAD_RIGHT)),
        A("snap_up", "Maximize window", k(WIN, KeyEvent.KEYCODE_DPAD_UP)), A("snap_down", "Restore or minimize window", k(WIN, KeyEvent.KEYCODE_DPAD_DOWN)),
        A("layouts", "Snap layouts", k(WIN, KeyEvent.KEYCODE_Z)), A("minimize_all", "Minimize all windows", k(WIN, KeyEvent.KEYCODE_M)), A("quick", "Quick settings", k(WIN, KeyEvent.KEYCODE_A)), A("notif", "Notifications", k(WIN, KeyEvent.KEYCODE_N)), A("calendar", "Calendar", k(WIN, KeyEvent.KEYCODE_C)),
        A("saver", "Start the screen saver", k(WIN or SHIFT, KeyEvent.KEYCODE_L)), A("lock", "Lock the phone", k(WIN, KeyEvent.KEYCODE_L)))
    /** Only for mouse buttons. */
    val MOUSE = listOf("default" to "Normal", "none" to "Nothing", "start" to "Open Start", "tasks" to "Task view", "desktop" to "Show desktop", "close" to "Close window", "files" to "File Explorer", "phone" to "Phone window")

    fun mods(meta: Int, win: Boolean) = (if (meta and KeyEvent.META_CTRL_ON != 0) CTRL else 0) or (if (meta and KeyEvent.META_SHIFT_ON != 0) SHIFT else 0) or (if (meta and KeyEvent.META_ALT_ON != 0) ALT else 0) or (if (win) WIN else 0)
    fun text(c: Int): String {
        if (c == 0) return "Off"
        val m = c ushr 16; val key = c and 0xFFFF
        val n = when (key) { KeyEvent.KEYCODE_DPAD_LEFT -> "Left"; KeyEvent.KEYCODE_DPAD_RIGHT -> "Right"; KeyEvent.KEYCODE_DPAD_UP -> "Up"; KeyEvent.KEYCODE_DPAD_DOWN -> "Down"; KeyEvent.KEYCODE_ESCAPE -> "Esc"; KeyEvent.KEYCODE_FORWARD_DEL -> "Delete"; KeyEvent.KEYCODE_DEL -> "Backspace"
            else -> KeyEvent.keyCodeToString(key).removePrefix("KEYCODE_").replace('_', ' ').let { if (it.length > 1 && it[0] != 'F') it.lowercase().replaceFirstChar(Char::uppercase) else it } }
        return listOfNotNull("Win".takeIf { m and WIN != 0 }, "Ctrl".takeIf { m and CTRL != 0 }, "Alt".takeIf { m and ALT != 0 }, "Shift".takeIf { m and SHIFT != 0 }, n).joinToString(" + ")
    }
}

/** Windows-style shortcuts that belong to the desktop and not to the app in front. */
class Shortcuts(private val fire: (String) -> Unit, private val recorded: (Int) -> Unit) {
    private var win = false; private var winAlone = false; private var cycling = false
    private val eaten = HashSet<Int>()
    @Volatile private var map: Map<Int, String> = Actions.ALL.associate { it.combo to it.id }
    @Volatile private var winOpens = true
    @Volatile var recording = false

    fun configure(b: Bundle) {
        map = Actions.ALL.mapNotNull { a -> b.getInt("key_${a.id}", a.combo).takeIf { it != 0 }?.let { it to a.id } }.toMap()
        winOpens = b.getBoolean("winStart", true)
    }
    fun reset() { win = false; winAlone = false; cycling = false; eaten.clear() }

    /** True when the key was used here and must not reach an app. */
    fun handle(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN; val k = e.keyCode
        if (k == KeyEvent.KEYCODE_META_LEFT || k == KeyEvent.KEYCODE_META_RIGHT) {
            if (down) { if (e.repeatCount == 0) { win = true; winAlone = true } } else { if (winAlone && winOpens && !recording) fire("start"); win = false; winAlone = false }
            return true
        }
        if (!down && cycling && (k == KeyEvent.KEYCODE_ALT_LEFT || k == KeyEvent.KEYCODE_ALT_RIGHT)) { cycling = false; fire("switch_done") }
        if (!down) return eaten.remove(k)
        if (win) winAlone = false
        if (KeyEvent.isModifierKey(k)) return false
        val combo = (Actions.mods(e.metaState, win) shl 16) or k
        if (recording) { recording = false; eaten += k; recorded(combo); return true }
        val name = map[combo] ?: when {
            e.isAltPressed && k == KeyEvent.KEYCODE_TAB -> { cycling = true; if (e.isShiftPressed) "switch_back" else "switch" }
            win && k in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> "app_${k - KeyEvent.KEYCODE_1}"
            win -> "none"
            else -> return false
        }
        eaten += k
        if (name != "none" && (e.repeatCount == 0 || name.startsWith("switch"))) fire(name)
        return true
    }
}

/** The desktop's mouse pointer. All settings for speed, buttons and wheel are applied here, whichever device moves it. */
class Mouse(private val send: (MotionEvent, Int) -> Unit, private val moved: (Float, Float) -> Unit, private val fire: (String) -> Unit, private val edge: (Int) -> Unit = {}, private val rest: (Float, Float) -> Unit = { _, _ -> }) {
    private val p = Pointer(send)
    @Volatile var width = 1920; @Volatile var height = 1080
    private var speed = 1f; private var accel = true; private var wheel = 1f; private var natural = false; private var swap = false
    private var middle = "default"; private var back = "default"; private var forward = "default"
    var meta: Int get() = p.meta; set(v) { p.meta = v }

    fun configure(b: Bundle) {
        speed = b.getInt("mouseSpeed", 100) / 100f; accel = b.getBoolean("mouseAccel", true); wheel = b.getInt("wheelSpeed", 100) / 100f; natural = b.getBoolean("wheelNatural", false); swap = b.getBoolean("mouseSwap", false)
        middle = b.getString("mouseMiddle") ?: "default"; back = b.getString("mouseBack") ?: "default"; forward = b.getString("mouseForward") ?: "default"
    }
    fun resize(w: Int, h: Int) { width = w; height = h; p.x = w / 2f; p.y = h / 2f; moved(p.x, p.y) }

    /** Movement from a mouse, in counts. */
    @Synchronized fun raw(dx: Float, dy: Float) {
        val v = hypot(dx, dy); val f = speed * if (accel) (0.8f + (v / 20f).coerceAtMost(1f)) else 1f
        move(dx * f, dy * f)
    }
    @Synchronized fun move(dx: Float, dy: Float) { at((p.x + dx).coerceIn(0f, width - 1f), (p.y + dy).coerceIn(0f, height - 1f)); moved(p.x, p.y) }
    private var held = false; private var zone = 0; @Volatile private var last = 0L; private var told = 0L
    @Synchronized fun at(x: Float, y: Float) {
        p.moveTo(x, y); last = SystemClock.uptimeMillis()
        val z = if (!held) 0 else { val m = 6f; val low = y > height * .72f; val high = y < height * .28f
            when { x <= m -> if (high) Session.TOP_LEFT else if (low) Session.BOTTOM_LEFT else Session.LEFT; x >= width - 1 - m -> if (high) Session.TOP_RIGHT else if (low) Session.BOTTOM_RIGHT else Session.RIGHT; y <= 3f -> Session.MAX; else -> 0 } }
        if (z != zone) { zone = z; edge(z) }
    }
    init { thread(isDaemon = true, name = "rest") { while (true) { Thread.sleep(90); val l = last; if (l != told && !held && SystemClock.uptimeMillis() - l > 280) { told = l; rest(p.x, p.y) } } } }
    @Synchronized fun button(b0: Int, down: Boolean) {
        val b = if (!swap) b0 else when (b0) { MotionEvent.BUTTON_PRIMARY -> MotionEvent.BUTTON_SECONDARY; MotionEvent.BUTTON_SECONDARY -> MotionEvent.BUTTON_PRIMARY; else -> b0 }
        val act = when (b) { MotionEvent.BUTTON_TERTIARY -> middle; MotionEvent.BUTTON_BACK -> back; MotionEvent.BUTTON_FORWARD -> forward; else -> "default" }
        if (b == MotionEvent.BUTTON_PRIMARY) { held = down; if (!down) zone = 0 }
        if (act == "default") p.button(b, down) else if (down && act != "none") fire(act)
    }
    @Synchronized fun scroll(h: Float, v: Float) { val s = wheel * if (natural) -1 else 1; p.scroll(h * s, v * s) }
}

/**
 * Reads mice and keyboards straight from the kernel and keeps Android from using them on the phone. They then work on
 * the monitor whatever the phone itself shows. Android gets them back the moment this process or the desktop ends.
 */
class RawInput(private val mouse: Mouse, private val key: (KeyEvent) -> Unit, private val changed: (List<String>) -> Unit) {
    private class Dev(val path: String, val name: String, val id: Int, val stream: FileInputStream)
    private val devs = HashMap<String, Dev>()
    private var on = false
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "repeat").apply { isDaemon = true } }
    private var repeat: ScheduledFuture<*>? = null
    @Volatile private var delay = 420L; @Volatile private var rate = 33L
    private val watch = object : FileObserver(File("/dev/input"), CREATE or DELETE or ATTRIB) { override fun onEvent(e: Int, p: String?) { later(700) } }
    private var pending: ScheduledFuture<*>? = null

    fun configure(b: Bundle) { delay = b.getInt("keyDelay", 420).toLong(); rate = 1000L / b.getInt("keyRate", 30).coerceIn(5, 60) }
    @Synchronized private fun later(ms: Long) { pending?.cancel(false); pending = timer.schedule({ try { scan() } catch (e: Throwable) { Log.w(TAG, "input scan", e) } }, ms, TimeUnit.MILLISECONDS) }

    @Synchronized fun set(v: Boolean) {
        if (v == on) return
        on = v
        if (v) { watch.startWatching(); later(0) } else { watch.stopWatching(); stopRepeat(); devs.values.toList().forEach(::drop); changed(emptyList()) }
    }

    @Synchronized private fun drop(d: Dev) { devs.remove(d.path); try { d.stream.close() } catch (_: Exception) {} }

    private fun scan() {
        if (!on) return
        val dump = ProcessBuilder("dumpsys", "input").redirectErrorStream(true).start().inputStream.bufferedReader().readText()
        val hub = dump.substringAfter("Event Hub State", "").substringBefore("Input Reader State")
        // Android's own number for each device, so that apps use the right keyboard layout
        val ids = Regex("Device (\\d+): .*\\n\\s+EventHub Devices: \\[ ([\\d ]+)\\]").findAll(dump).flatMap { m -> m.groupValues[2].trim().split(" ").map { it to m.groupValues[1].toInt() } }.toMap()
        val found = Regex("\\n    (-?\\d+): (.*)\\n\\s+Classes: (.*)\\n\\s+Path: (\\S+)").findAll(hub).filter { m -> val c = m.groupValues[3]; "EXTERNAL" in c && "TOUCH" !in c && ("CURSOR" in c || "ALPHAKEY" in c) && m.groupValues[4].startsWith("/dev/input/") }
            .map { Triple(it.groupValues[4], it.groupValues[2], ids[it.groupValues[1]] ?: -1) }.toList()
        synchronized(this) {
            devs.values.filter { d -> found.none { it.first == d.path } }.forEach(::drop)
            found.filter { it.first !in devs }.forEach { (path, name, id) ->
                try {
                    val s = FileInputStream(path); val d = Dev(path, name, id, s)
                    ioctl(s.fd)
                    devs[path] = d; thread(isDaemon = true, name = "in-$path") { read(d) }
                    Log.i(TAG, "reading $name from $path")
                } catch (e: Exception) { Log.w(TAG, "cannot read $path: $e") }
            }
            changed(devs.values.map { it.name }.distinct())
        }
    }

    private fun read(d: Dev) {
        val buf = ByteArray(24 * 64); val b = ByteBuffer.wrap(buf).order(ByteOrder.nativeOrder())
        var dx = 0; var dy = 0; var v = 0f; var h = 0f; var fine = false
        try {
            while (true) {
                val n = d.stream.read(buf); if (n < 24) break
                for (i in 0 until n / 24) {
                    val type = b.getShort(i * 24 + 16).toInt(); val code = b.getShort(i * 24 + 18).toInt() and 0xFFFF; val value = b.getInt(i * 24 + 20)
                    when (type) {
                        2 -> when (code) { 0 -> dx += value; 1 -> dy += value; 0x0b -> { fine = true; v += value / 120f }; 0x0c -> { fine = true; h += value / 120f }; 8 -> if (!fine) v += value; 6 -> if (!fine) h += value }
                        1 -> if (value != 2) {
                            val m = when (code) { 0x110 -> MotionEvent.BUTTON_PRIMARY; 0x111 -> MotionEvent.BUTTON_SECONDARY; 0x112 -> MotionEvent.BUTTON_TERTIARY; 0x113, 0x116 -> MotionEvent.BUTTON_BACK; 0x114, 0x115 -> MotionEvent.BUTTON_FORWARD; else -> 0 }
                            if (m != 0) { if (dx != 0 || dy != 0) { mouse.raw(dx.toFloat(), dy.toFloat()); dx = 0; dy = 0 }; mouse.button(m, value == 1) } else press(d, code, value == 1)
                        }
                        0 -> { if (dx != 0 || dy != 0) { mouse.raw(dx.toFloat(), dy.toFloat()); dx = 0; dy = 0 }; if (v != 0f || h != 0f) { mouse.scroll(h, v); v = 0f; h = 0f } }
                    }
                }
            }
        } catch (_: Exception) {}
        synchronized(this) { if (devs[d.path] === d) { drop(d); later(300) } }
    }

    // ---------- keyboard ----------

    private var meta = 0; private var since = 0L; private val downs = HashMap<Int, Long>()
    private fun stopRepeat() { repeat?.cancel(false); repeat = null }

    @Synchronized private fun press(d: Dev, scan: Int, down: Boolean) {
        val k = KEYS[scan] ?: return
        val bit = when (k) { KeyEvent.KEYCODE_SHIFT_LEFT -> 0x41; KeyEvent.KEYCODE_SHIFT_RIGHT -> 0x81; KeyEvent.KEYCODE_ALT_LEFT -> 0x12; KeyEvent.KEYCODE_ALT_RIGHT -> 0x22
            KeyEvent.KEYCODE_CTRL_LEFT -> 0x3000; KeyEvent.KEYCODE_CTRL_RIGHT -> 0x5000; KeyEvent.KEYCODE_META_LEFT -> 0x30000; KeyEvent.KEYCODE_META_RIGHT -> 0x50000; else -> 0 }
        if (bit != 0) { meta = if (down) meta or bit else (meta and bit.inv()).let { m -> var r = m; if (m and 0xC0 != 0) r = r or 1; if (m and 0x30 != 0) r = r or 2; if (m and 0x6000 != 0) r = r or 0x1000; if (m and 0x60000 != 0) r = r or 0x10000; r } }
        if (down && k == KeyEvent.KEYCODE_CAPS_LOCK) meta = meta xor KeyEvent.META_CAPS_LOCK_ON
        if (down && k == KeyEvent.KEYCODE_NUM_LOCK) meta = meta xor KeyEvent.META_NUM_LOCK_ON
        mouse.meta = meta
        val now = SystemClock.uptimeMillis(); val t0 = if (down) now.also { downs[k] = now } else downs.remove(k) ?: now
        fun event(t: Long, action: Int, n: Int) = KeyEvent(t0, t, action, k, n, meta, d.id, scan, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD)
        stopRepeat()
        key(event(now, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, 0))
        if (down && !KeyEvent.isModifierKey(k)) { var n = 0; repeat = timer.scheduleAtFixedRate({ synchronized(this) { if (downs.containsKey(k)) key(event(SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN, ++n)) } }, delay, rate, TimeUnit.MILLISECONDS) }
    }

    private companion object {
        /** Asks the kernel to send this device's events only here. */
        fun ioctl(fd: java.io.FileDescriptor) { Os::class.java.getMethod("ioctlInt", java.io.FileDescriptor::class.java, Int::class.javaPrimitiveType).invoke(null, fd, EVIOCGRAB) }
        const val TAG = "DeskHelper"; const val EVIOCGRAB = 0x40044590
        /** Linux key numbers to Android key codes. The letters printed on the keys come from the layout chosen in Android. */
        val KEYS: Map<Int, Int> = HashMap<Int, Int>().apply {
            put(1, KeyEvent.KEYCODE_ESCAPE); for (i in 0..8) put(2 + i, KeyEvent.KEYCODE_1 + i); put(11, KeyEvent.KEYCODE_0); put(12, KeyEvent.KEYCODE_MINUS); put(13, KeyEvent.KEYCODE_EQUALS); put(14, KeyEvent.KEYCODE_DEL); put(15, KeyEvent.KEYCODE_TAB)
            fun row(first: Int, s: String) = s.forEachIndexed { i, c -> put(first + i, KeyEvent.KEYCODE_A + (c - 'a')) }
            row(16, "qwertyuiop"); put(26, KeyEvent.KEYCODE_LEFT_BRACKET); put(27, KeyEvent.KEYCODE_RIGHT_BRACKET); put(28, KeyEvent.KEYCODE_ENTER); put(29, KeyEvent.KEYCODE_CTRL_LEFT)
            row(30, "asdfghjkl"); put(39, KeyEvent.KEYCODE_SEMICOLON); put(40, KeyEvent.KEYCODE_APOSTROPHE); put(41, KeyEvent.KEYCODE_GRAVE); put(42, KeyEvent.KEYCODE_SHIFT_LEFT); put(43, KeyEvent.KEYCODE_BACKSLASH)
            row(44, "zxcvbnm"); put(51, KeyEvent.KEYCODE_COMMA); put(52, KeyEvent.KEYCODE_PERIOD); put(53, KeyEvent.KEYCODE_SLASH); put(54, KeyEvent.KEYCODE_SHIFT_RIGHT); put(55, KeyEvent.KEYCODE_NUMPAD_MULTIPLY); put(56, KeyEvent.KEYCODE_ALT_LEFT); put(57, KeyEvent.KEYCODE_SPACE); put(58, KeyEvent.KEYCODE_CAPS_LOCK)
            for (i in 0..9) put(59 + i, KeyEvent.KEYCODE_F1 + i); put(69, KeyEvent.KEYCODE_NUM_LOCK); put(70, KeyEvent.KEYCODE_SCROLL_LOCK)
            put(71, KeyEvent.KEYCODE_NUMPAD_7); put(72, KeyEvent.KEYCODE_NUMPAD_8); put(73, KeyEvent.KEYCODE_NUMPAD_9); put(74, KeyEvent.KEYCODE_NUMPAD_SUBTRACT); put(75, KeyEvent.KEYCODE_NUMPAD_4); put(76, KeyEvent.KEYCODE_NUMPAD_5); put(77, KeyEvent.KEYCODE_NUMPAD_6); put(78, KeyEvent.KEYCODE_NUMPAD_ADD)
            put(79, KeyEvent.KEYCODE_NUMPAD_1); put(80, KeyEvent.KEYCODE_NUMPAD_2); put(81, KeyEvent.KEYCODE_NUMPAD_3); put(82, KeyEvent.KEYCODE_NUMPAD_0); put(83, KeyEvent.KEYCODE_NUMPAD_DOT); put(86, KeyEvent.KEYCODE_BACKSLASH); put(87, KeyEvent.KEYCODE_F11); put(88, KeyEvent.KEYCODE_F12)
            put(96, KeyEvent.KEYCODE_NUMPAD_ENTER); put(97, KeyEvent.KEYCODE_CTRL_RIGHT); put(98, KeyEvent.KEYCODE_NUMPAD_DIVIDE); put(99, KeyEvent.KEYCODE_SYSRQ); put(100, KeyEvent.KEYCODE_ALT_RIGHT); put(102, KeyEvent.KEYCODE_MOVE_HOME); put(103, KeyEvent.KEYCODE_DPAD_UP); put(104, KeyEvent.KEYCODE_PAGE_UP); put(105, KeyEvent.KEYCODE_DPAD_LEFT); put(106, KeyEvent.KEYCODE_DPAD_RIGHT)
            put(107, KeyEvent.KEYCODE_MOVE_END); put(108, KeyEvent.KEYCODE_DPAD_DOWN); put(109, KeyEvent.KEYCODE_PAGE_DOWN); put(110, KeyEvent.KEYCODE_INSERT); put(111, KeyEvent.KEYCODE_FORWARD_DEL); put(113, KeyEvent.KEYCODE_VOLUME_MUTE); put(114, KeyEvent.KEYCODE_VOLUME_DOWN); put(115, KeyEvent.KEYCODE_VOLUME_UP)
            put(119, KeyEvent.KEYCODE_BREAK); put(125, KeyEvent.KEYCODE_META_LEFT); put(126, KeyEvent.KEYCODE_META_RIGHT); put(127, KeyEvent.KEYCODE_MENU); put(158, KeyEvent.KEYCODE_BACK); put(163, KeyEvent.KEYCODE_MEDIA_NEXT); put(164, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); put(165, KeyEvent.KEYCODE_MEDIA_PREVIOUS); put(166, KeyEvent.KEYCODE_MEDIA_STOP)
        }
    }
}
