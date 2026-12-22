package app.op13.desktop

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowInsets
import android.widget.FrameLayout

/** The phone's own screen, live in a window on the desktop. Click, drag, scroll and type in it as on the phone. */
@SuppressLint("ClickableViewAccessibility")
class PhoneActivity : Activity() {
    private lateinit var view: SurfaceView; private lateinit var stage: FrameLayout
    private lateinit var dm: DisplayManager
    private val size = Point(1080, 2376); private var downTime = 0L
    private val main = Handler(Looper.getMainLooper())
    private val dl = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) { if (id == 0) { val p = real(); if (p != size) { size.set(p.x, p.y); fit(); view.holder.setFixedSize(size.x, size.y) } } }
    }
    @Suppress("DEPRECATION") private fun real() = Point().also { dm.getDisplay(0).getRealSize(it) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        dm = getSystemService(DisplayManager::class.java); real().let { size.set(it.x, it.y) }
        val p = Prefs(this); val ui = Ui(this, p.dark, p.accent)
        window.setDecorFitsSystemWindows(false)
        val col = ui.col().apply { setBackgroundColor(ui.page); setOnApplyWindowInsetsListener { v, i -> val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.captionBar()); v.setPadding(s.left, s.top, s.right, s.bottom); i } }
        stage = FrameLayout(this).apply { setBackgroundColor(ui.page); addOnLayoutChangeListener { _, l, t, r, bt, ol, ot, or, ob -> if (r - l != or - ol || bt - t != ob - ot) post { fit() } } }
        view = SurfaceView(this).apply { isFocusable = true; isFocusableInTouchMode = true; defaultFocusHighlightEnabled = false }
        view.holder.setFixedSize(size.x, size.y)
        view.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {}
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) { if (w == size.x && hh == size.y) HelperLink.call({ it.mirrorPhone(h.surface, w, hh) }) { ok -> if (ok == true) begin() else stage.addView(ui.label("The phone's screen could not be shown.", 14f, lines = 3).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)) } }
            override fun surfaceDestroyed(h: SurfaceHolder) { HelperLink.call({ it.mirrorPhone(null, 0, 0) }) }
        })
        view.setOnTouchListener { _, e -> touch(e); true }
        view.setOnGenericMotionListener { _, e -> other(e) }
        stage.addView(view, FrameLayout.LayoutParams(1, 1, Gravity.CENTER)); col.addView(stage, ui.lp(Ui.MATCH, 0, 1f))
        val bar = ui.row(Gravity.CENTER).apply { setBackgroundColor(ui.strip) }
        fun key(t: String, name: String, code: Int) = bar.addView(ui.label(t, 16f).apply { gravity = Gravity.CENTER; contentDescription = name; tooltipText = name; ui.clickable(this, 5); isFocusable = false; setOnClickListener { press(code) } }, ui.lp(0, 36, 1f))
        key("◁", "Back", KeyEvent.KEYCODE_BACK); key("○", "Home", KeyEvent.KEYCODE_HOME); key("▢", "Recent apps", KeyEvent.KEYCODE_APP_SWITCH); key("−", "Volume down", KeyEvent.KEYCODE_VOLUME_DOWN); key("+", "Volume up", KeyEvent.KEYCODE_VOLUME_UP); key("⏻", "Screen on", KeyEvent.KEYCODE_WAKEUP)
        col.addView(bar, ui.lp(Ui.MATCH, 38))
        setContentView(col); view.requestFocus()
        setTaskDescription(ActivityManager.TaskDescription.Builder().setLabel("Phone").setStatusBarColor(ui.strip).build())
        window.insetsController?.setSystemBarsAppearance(if (ui.dark) 0 else 8, 8)
        dm.registerDisplayListener(dl, main)
    }
    private var begun = false
    /** Once the picture runs: the phone only takes keys from then on. */
    private fun begin() {
        if (begun) return; begun = true
        press(KeyEvent.KEYCODE_WAKEUP)
        // The touchpad page would only show itself; with a real mouse connected the phone is free for other things.
        if (DesktopService.screen != null && DesktopService.inputs.isNotEmpty()) press(KeyEvent.KEYCODE_HOME)
    }
    override fun onDestroy() { dm.unregisterDisplayListener(dl); super.onDestroy() }

    private fun fit() {
        val s = minOf(stage.width / size.x.toFloat(), stage.height / size.y.toFloat()); if (s <= 0) return
        view.layoutParams = FrameLayout.LayoutParams((size.x * s).toInt(), (size.y * s).toInt(), Gravity.CENTER)
    }
    private fun press(code: Int) { val t = SystemClock.uptimeMillis(); for (a in 0..1) { val e = KeyEvent(t, t, a, code, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD); HelperLink.send { it.phoneKey(e) } } }

    private fun send(e: MotionEvent, action: Int, source: Int, v: Float = 0f) {
        val pw = size.x; val ph = size.y
        val p = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = if (source == InputDevice.SOURCE_MOUSE) MotionEvent.TOOL_TYPE_MOUSE else MotionEvent.TOOL_TYPE_FINGER })
        val c = arrayOf(MotionEvent.PointerCoords().apply { x = (e.x * pw / view.width).coerceIn(0f, pw - 1f); y = (e.y * ph / view.height).coerceIn(0f, ph - 1f); pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f; size = 1f; setAxisValue(MotionEvent.AXIS_VSCROLL, v) })
        val now = SystemClock.uptimeMillis(); val m = MotionEvent.obtain(if (downTime != 0L) downTime else now, now, action, 1, p, c, 0, 0, 1f, 1f, 0, 0, source, 0)
        HelperLink.send { it.phoneMotion(m) }
    }
    private fun touch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { view.requestFocus(); if (e.buttonState and MotionEvent.BUTTON_SECONDARY != 0) { press(KeyEvent.KEYCODE_BACK); return }; downTime = SystemClock.uptimeMillis(); send(e, MotionEvent.ACTION_DOWN, InputDevice.SOURCE_TOUCHSCREEN) }
            MotionEvent.ACTION_MOVE -> if (downTime != 0L) send(e, MotionEvent.ACTION_MOVE, InputDevice.SOURCE_TOUCHSCREEN)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (downTime != 0L) { send(e, if (e.actionMasked == MotionEvent.ACTION_UP) MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL, InputDevice.SOURCE_TOUCHSCREEN); downTime = 0L }
        }
    }
    private fun other(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_SCROLL) { send(e, MotionEvent.ACTION_SCROLL, InputDevice.SOURCE_MOUSE, e.getAxisValue(MotionEvent.AXIS_VSCROLL)); return true }; return false }
    override fun dispatchKeyEvent(e: KeyEvent): Boolean { val c = KeyEvent(e); if (c.keyCode == KeyEvent.KEYCODE_ESCAPE) { if (e.action == KeyEvent.ACTION_UP) press(KeyEvent.KEYCODE_BACK) } else HelperLink.send { it.phoneKey(c) }; return true }

    companion object { fun open(c: Context) { val i = Intent(c, PhoneActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); DesktopService.session?.let { it.openIntent(c, i, it.phoneBounds()) } ?: return } }
}
