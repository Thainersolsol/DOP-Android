package app.op13.desktop

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.concurrent.thread

/** Turns simple pointer actions into a proper mouse event stream. */
class Pointer(private val send: (MotionEvent, Int) -> Unit) {
    var x = 0f; var y = 0f
    private var buttons = 0
    private var downTime = 0L

    private fun emit(action: Int, button: Int = 0, scrollX: Float = 0f, scrollY: Float = 0f) {
        val now = SystemClock.uptimeMillis()
        val p = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val c = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = this@Pointer.x; this.y = this@Pointer.y; pressure = if (buttons != 0) 1f else 0f; size = 1f
            setAxisValue(MotionEvent.AXIS_HSCROLL, scrollX); setAxisValue(MotionEvent.AXIS_VSCROLL, scrollY)
        })
        send(MotionEvent.obtain(if (downTime != 0L) downTime else now, now, action, 1, p, c, meta, buttons, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0), button)
    }

    /** Ctrl, Shift and Alt as currently held, so Ctrl+click works. */
    @Volatile var meta = 0

    fun moveTo(nx: Float, ny: Float) { x = nx; y = ny; emit(if (buttons != 0) MotionEvent.ACTION_MOVE else MotionEvent.ACTION_HOVER_MOVE) }

    fun button(b: Int, down: Boolean) {
        if (down) {
            if (buttons and b != 0) return
            val first = buttons == 0; buttons = buttons or b
            if (first) { downTime = SystemClock.uptimeMillis(); emit(MotionEvent.ACTION_DOWN) }
            emit(MotionEvent.ACTION_BUTTON_PRESS, b)
        } else {
            if (buttons and b == 0) return
            buttons = buttons and b.inv()
            emit(MotionEvent.ACTION_BUTTON_RELEASE, b)
            if (buttons == 0) { emit(MotionEvent.ACTION_UP); downTime = 0L }
        }
    }

    fun scroll(h: Float, v: Float) = emit(MotionEvent.ACTION_SCROLL, scrollX = h, scrollY = v)
    fun releaseAll() { listOf(MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_SECONDARY, MotionEvent.BUTTON_TERTIARY).forEach { button(it, false) } }
}

/**
 * Streams the desktop as H.264 to the "DOP Viewer" window on a computer and takes its mouse and keyboard.
 * It listens on a local socket. Only ADB (shell) or root may connect, never another app on the phone.
 */
class ViewerServer(private val open: (Surface, Int, Int, Int) -> Int, private val resize: (Surface, Int, Int, Int) -> Unit, private val close: () -> Unit,
                   private val mouse: Mouse, private val hz: () -> Int, private val key: (KeyEvent) -> Unit, private val paste: (String) -> Unit) {
    fun start() = thread(isDaemon = true, name = "viewer") {
        var server: LocalServerSocket? = null
        for (i in 0 until 20) { try { server = LocalServerSocket("dop_viewer"); break } catch (e: Exception) { Thread.sleep(500) } }
        if (server == null) { Log.w(TAG, "viewer socket is in use"); return@thread }
        while (true) {
            val s = try { server.accept() } catch (e: Exception) { Log.w(TAG, "accept", e); break }
            val uid = s.peerCredentials.uid
            if (uid != 0 && uid != 2000) { Log.w(TAG, "refused uid $uid"); s.close(); continue }
            thread(isDaemon = true) { try { serve(s) } catch (e: Throwable) { Log.w(TAG, "viewer ended: $e") } finally { try { s.close() } catch (_: Exception) {} } }
        }
    }

    private fun serve(s: LocalSocket) {
        val inp = DataInputStream(s.inputStream.buffered()); val out = DataOutputStream(s.outputStream.buffered(1 shl 16))
        if (inp.readInt() != MAGIC) return
        val w = inp.readInt().coerceIn(640, 3840) and 1.inv(); val h = inp.readInt().coerceIn(480, 2160) and 1.inv(); val dpi = inp.readInt().coerceIn(100, 480)
        var (codec, surface) = encoder(w, h)
        val id = open(surface, w, h, dpi)
        out.writeInt(if (id > 0) 0 else 1); out.flush()
        if (id <= 0) { codec.release(); surface.release(); return }
        Log.i(TAG, "viewer connected, ${w}x$h on display $id")
        try {
            val video = thread(isDaemon = true, name = "video") {
                try {
                    while (true) {
                        pump(codec, out)
                        val n = next ?: break; next = null // the desktop got another size: same screen, new encoder
                        val old = codec; val oldSurface = surface; val e = encoder(n[0], n[1]); codec = e.first; surface = e.second
                        out.writeInt(-1); out.writeInt(n[0]); out.writeInt(n[1]); out.flush()
                        resize(surface, n[0], n[1], n[2])
                        try { old.stop() } catch (_: Exception) {}; old.release(); oldSurface.release()
                    }
                } catch (e: Throwable) { Log.i(TAG, "video stopped: $e") } finally { try { s.close() } catch (_: Exception) {} }
            }
            try { input(inp) } catch (e: java.io.IOException) { Log.i(TAG, "viewer disconnected") }
            s.close(); video.join(1000)
        } finally { next = null; close(); try { codec.stop() } catch (_: Exception) {}; codec.release(); surface.release() }
    }

    @Volatile private var next: IntArray? = null
    fun size(w: Int, h: Int, dpi: Int) { next = intArrayOf(w and 1.inv(), h and 1.inv(), dpi) }

    private fun encoder(w: Int, h: Int): Pair<MediaCodec, Surface> {
        val rate = hz(); val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, (w.toLong() * h * 10).coerceIn(8_000_000, 50_000_000).toInt()); setInteger(MediaFormat.KEY_FRAME_RATE, rate); setInteger(MediaFormat.KEY_OPERATING_RATE, rate)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10); setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            setInteger(MediaFormat.KEY_PRIORITY, 0); setInteger(MediaFormat.KEY_LATENCY, 0)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED); setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val s = codec.createInputSurface(); codec.start()
        return codec to s
    }

    private fun pump(codec: MediaCodec, out: DataOutputStream) {
        val info = MediaCodec.BufferInfo(); var buf = ByteArray(1 shl 18)
        while (next == null) {
            val i = codec.dequeueOutputBuffer(info, 200_000)
            if (i < 0) continue
            val b = codec.getOutputBuffer(i)!!
            if (buf.size < info.size) buf = ByteArray(info.size * 2)
            b.position(info.offset); b.get(buf, 0, info.size)
            codec.releaseOutputBuffer(i, false)
            out.writeInt(info.size); out.write(buf, 0, info.size); out.flush()
        }
    }

    private fun input(inp: DataInputStream) {
        val downs = HashMap<Int, Long>()
        val chars = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
        while (true) when (inp.readByte().toInt()) {
            1 -> mouse.at(inp.readFloat(), inp.readFloat())
            2 -> { val b = inp.readInt(); mouse.button(b, inp.readBoolean()) }
            3 -> mouse.scroll(inp.readFloat(), inp.readFloat())
            4 -> {
                val code = inp.readInt(); val down = inp.readBoolean(); val meta = inp.readInt(); val repeat = inp.readInt(); val now = SystemClock.uptimeMillis()
                mouse.meta = meta
                val since = if (down) downs.getOrPut(code) { now } else downs.remove(code) ?: now
                key(KeyEvent(since, now, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code, repeat, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
            }
            5 -> {
                val text = inp.readUTF()
                var at = 0
                while (at < text.length) {
                    val ev = chars.getEvents(charArrayOf(text[at]))
                    if (ev != null) { ev.forEach { key(KeyEvent(it.downTime, it.eventTime, it.action, it.keyCode, 0, it.metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)) }; at++; continue }
                    var to = at + 1; while (to < text.length && chars.getEvents(charArrayOf(text[to])) == null) to++
                    paste(text.substring(at, to)); at = to
                }
            }
            else -> throw java.io.IOException("bad message")
        }
    }

    companion object { const val TAG = "DeskHelper"; const val MAGIC = 0x444F5031 }
}
