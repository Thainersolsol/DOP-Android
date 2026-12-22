package app.op13.desktop

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * Used when Android only mirrors the phone to a monitor. Covers the monitor with a virtual screen that can run app
 * windows and draws a mouse pointer on it. The desktop can have another resolution than the monitor, or be turned.
 */
class VirtualScreen(private val app: Context, val monitor: Display, private val ready: (Int) -> Unit) {
    private val ctx = app.createDisplayContext(monitor).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val prefs = Prefs(app)
    private val root = FrameLayout(ctx)
    private var stage = FrameLayout(ctx); private var cursor = Cursor(ctx); private var k = 1f
    private var x = 0f; private var y = 0f
    @Volatile private var id = 0; private var asked = false
    private var shape = ""
    private lateinit var lp: WindowManager.LayoutParams
    private val bounds get() = wm.maximumWindowMetrics.bounds

    fun show() {
        root.setBackgroundColor(Color.BLACK)
        // If Android does deliver mouse input straight to the monitor, use it as is.
        root.setOnGenericMotionListener { _, e -> if (id != 0 && e.isFromSource(InputDevice.SOURCE_MOUSE)) direct(e); true }
        @SuppressLint("ClickableViewAccessibility")
        root.setOnTouchListener { _, e -> if (id != 0) direct(e); true }
        lp = WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.OPAQUE).apply {
            gravity = Gravity.TOP or Gravity.START; setFitInsetsTypes(0); title = "DOP screen"
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        mode(); wm.addView(root, lp); apply()
    }

    /** Asks the monitor for the chosen resolution and frame rate. */
    private fun mode() {
        val want = prefs.monitorMode; val m = monitor.supportedModes.firstOrNull { name(it) == want }
        lp.preferredDisplayModeId = m?.modeId ?: 0
        val d = monitor.displayId; HelperLink.call({ if (m != null) it.monitorMode(d, m.physicalWidth, m.physicalHeight, m.refreshRate) else it.monitorMode(d, 0, 0, 0f) })
    }
    fun modeChanged() { mode(); try { wm.updateViewLayout(root, lp) } catch (_: Exception) {}; apply() }

    /** Builds the picture for the current settings. The desktop and its windows stay open. */
    fun apply() {
        val mw = bounds.width(); val mh = bounds.height(); val turn = prefs.rotation; val side = turn % 180 != 0
        var (w, h) = prefs.size() ?: (mw to mh).let { if (side) it.second to it.first else it }
        if (prefs.size() != null && side) { val t = w; w = h; h = t }
        w = w and 1.inv(); h = h and 1.inv()
        val key = "$mw $mh $w $h $turn"; if (key == shape) return
        shape = key
        root.removeAllViews(); stage = FrameLayout(ctx); cursor = Cursor(ctx)
        val fit = minOf(mw / (if (side) h else w).toFloat(), mh / (if (side) w else h).toFloat())
        val dpi = (160 * minOf(w, h) / 1080).coerceIn(120, 400)
        fun surface(s: Surface) {
            if (!asked) { asked = true; HelperLink.call({ it.createScreen(s, w, h, dpi) }) { r -> if (r != null && r > 0) { id = r; ready(r) } } }
            else HelperLink.call({ it.setScreen(s, w, h, dpi) }) { DesktopService.session?.resized() }
        }
        if (turn == 0) {
            val sv = SurfaceView(ctx); sv.holder.setFixedSize(w, h)
            sv.holder.addCallback(object : SurfaceHolder.Callback {
                private var done = false
                override fun surfaceCreated(h: SurfaceHolder) {}
                override fun surfaceChanged(hd: SurfaceHolder, f: Int, cw: Int, ch: Int) { if (!done && cw == w && ch == h) { done = true; surface(hd.surface) } }
                override fun surfaceDestroyed(h: SurfaceHolder) {}
            })
            stage.addView(sv, FrameLayout.LayoutParams(-1, -1)); k = fit
            root.addView(stage, FrameLayout.LayoutParams((w * fit).toInt(), (h * fit).toInt(), Gravity.CENTER))
        } else {
            // A turned picture has to go through the graphics chip as a texture.
            val tv = TextureView(ctx)
            tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(t: SurfaceTexture, a: Int, b: Int) { t.setDefaultBufferSize(w, h); surface(Surface(t)) }
                override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, a: Int, b: Int) { t.setDefaultBufferSize(w, h) }
                override fun onSurfaceTextureDestroyed(t: SurfaceTexture) = true
                override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
            }
            stage.addView(tv, FrameLayout.LayoutParams(-1, -1)); k = 1f
            stage.rotation = turn.toFloat(); stage.scaleX = fit; stage.scaleY = fit
            root.clipChildren = false
            root.addView(stage, FrameLayout.LayoutParams(w, h, Gravity.CENTER))
        }
        pointerLook()
    }

    fun pointerLook() {
        val h = minOf(stage.layoutParams.width, stage.layoutParams.height)
        val s = (24 * h / 1080f * floatArrayOf(.8f, 1f, 1.5f, 2.2f)[prefs.cursorSize.coerceIn(0, 3)]).toInt().coerceAtLeast(12)
        cursor.black = prefs.cursorBlack
        (cursor.parent as? ViewGroup)?.removeView(cursor); stage.addView(cursor, FrameLayout.LayoutParams(s, s)); place()
    }

    fun hide() {
        val d = monitor.displayId; id = 0
        HelperLink.call({ it.releaseScreen(); it.monitorMode(d, 0, 0, 0f) })
        try { wm.removeViewImmediate(root) } catch (_: Exception) {}
    }

    private fun direct(e: MotionEvent) { if (prefs.rotation != 0) return; val c = MotionEvent.obtain(e); c.offsetLocation(-stage.x, -stage.y); val m = Matrix().apply { setScale(1 / k, 1 / k) }; c.transform(m); at(c.x, c.y); HelperLink.send { it.motion(c, id) } }
    private fun place() { cursor.translationX = x * k; cursor.translationY = y * k }
    /** The helper moves the pointer; this only draws it. */
    fun at(nx: Float, ny: Float) { x = nx; y = ny; place() }

    fun move(dx: Float, dy: Float) = HelperLink.send { it.pointerMove(dx, dy) }
    fun button(b: Int, down: Boolean) = HelperLink.send { it.pointerButton(b, down) }
    fun click(b: Int) { button(b, true); button(b, false) }
    fun scroll(h: Float, v: Float) = HelperLink.send { it.pointerScroll(h, v) }
    fun key(e: KeyEvent) { val d = id; if (d != 0) HelperLink.send { it.key(e, d) } }
    fun releaseAll() = listOf(MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_SECONDARY, MotionEvent.BUTTON_TERTIARY).forEach { button(it, false) }

    private class Cursor(c: Context) : View(c) {
        var black = false; set(v) { field = v; invalidate() }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val arrow = Path().apply { moveTo(1f, 1f); lineTo(1f, 18.5f); lineTo(5.3f, 14.6f); lineTo(8.2f, 21.2f); lineTo(11.2f, 19.9f); lineTo(8.3f, 13.4f); lineTo(14f, 13f); close() }
        override fun onDraw(c: Canvas) {
            c.scale(width / 24f, height / 24f)
            p.style = Paint.Style.FILL; p.color = if (black) Color.BLACK else Color.WHITE; c.drawPath(arrow, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f; p.color = if (black) Color.WHITE else Color.BLACK; c.drawPath(arrow, p)
        }
    }
    companion object { fun name(m: Display.Mode) = "${m.physicalWidth} × ${m.physicalHeight}, ${Math.round(m.refreshRate)} Hz" }
}

/** Shown on the phone while the virtual screen is active: touchpad, and capture for a real mouse and keyboard. */
class ControlActivity : Activity() {
    private val screen get() = DesktopService.screen
    private lateinit var pad: View
    private val closeIfDone: () -> Unit = { if (screen == null) finish() }

    private var lastX = 0f; private var lastY = 0f; private var moved = 0f; private var fingers = 0
    private var downAt = 0L; private var lastTap = 0L; private var dragging = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val ui = Ui(this, true)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); isFocusable = true; isFocusableInTouchMode = true; defaultFocusHighlightEnabled = false }
        val col = ui.col().apply { gravity = Gravity.CENTER; setPadding(ui.dp(32), 0, ui.dp(32), 0) }
        col.addView(ui.label("Touchpad", 22f, 0xFF8A93A3.toInt(), true))
        col.addView(ui.label("Slide to move, tap to click, tap with two fingers to right-click, slide two fingers to scroll. Tap twice and hold to drag.\n\nA connected mouse and keyboard work on the monitor on their own. Use this page when you have none.", 14f, 0xFF6B7382.toInt(), lines = 9)
            .apply { gravity = Gravity.CENTER }, ui.lp(Ui.WRAP, Ui.WRAP, t = 10))
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
        root.setOnTouchListener { _, e -> touch(e); true }
        root.setOnCapturedPointerListener { _, e -> captured(e); true }
        root.setOnClickListener { }
        pad = root
        setContentView(root)
        DesktopService.uiListeners += closeIfDone
        closeIfDone()
    }

    override fun onDestroy() { DesktopService.uiListeners -= closeIfDone; super.onDestroy() }

    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        if (has) {
            window.insetsController?.apply { systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; hide(WindowInsets.Type.systemBars()) }
            pad.requestFocus(); pad.requestPointerCapture()
        } else screen?.releaseAll()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val real = e.device?.let { !it.isVirtual && it.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC } == true
        if (!real || e.isSystem && e.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e)
        screen?.key(e); return true
    }

    private fun captured(e: MotionEvent) {
        val s = screen ?: return
        if (e.isFromSource(InputDevice.SOURCE_TOUCHPAD)) { touch(e); return }
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_HOVER_MOVE -> {
                var dx = e.x; var dy = e.y
                for (i in 0 until e.historySize) { dx += e.getHistoricalX(i); dy += e.getHistoricalY(i) }
                s.move(dx * 1.2f, dy * 1.2f)
            }
            MotionEvent.ACTION_BUTTON_PRESS -> s.button(e.actionButton, true)
            MotionEvent.ACTION_BUTTON_RELEASE -> s.button(e.actionButton, false)
            MotionEvent.ACTION_SCROLL -> s.scroll(e.getAxisValue(MotionEvent.AXIS_HSCROLL), e.getAxisValue(MotionEvent.AXIS_VSCROLL))
        }
    }

    private fun touch(e: MotionEvent) {
        val s = screen ?: return
        val now = SystemClock.uptimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = e.x; lastY = e.y; moved = 0f; fingers = 1; downAt = now
                if (now - lastTap < 260) { dragging = true; s.button(MotionEvent.BUTTON_PRIMARY, true) }
            }
            MotionEvent.ACTION_POINTER_DOWN -> { fingers = maxOf(fingers, e.pointerCount); lastX = e.x; lastY = e.y }
            MotionEvent.ACTION_POINTER_UP -> { val i = if (e.actionIndex == 0) 1 else 0; lastX = e.getX(i); lastY = e.getY(i) }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - lastX; val dy = e.y - lastY; lastX = e.x; lastY = e.y; moved += kotlin.math.abs(dx) + kotlin.math.abs(dy)
                if (fingers >= 2) { if (e.pointerCount >= 2) s.scroll(-dx / 60f, dy / 60f) } else { val f = 1.4f * Prefs(this).padSpeed / 100f; s.move(dx * f, dy * f) }
            }
            MotionEvent.ACTION_UP -> {
                val tap = moved < 24 && now - downAt < 260
                if (dragging) { dragging = false; s.button(MotionEvent.BUTTON_PRIMARY, false) }
                else if (tap && fingers >= 2) s.click(MotionEvent.BUTTON_SECONDARY)
                else if (tap) { s.click(MotionEvent.BUTTON_PRIMARY); lastTap = now }
            }
            MotionEvent.ACTION_CANCEL -> { dragging = false; s.releaseAll() }
        }
    }
}
