package app.op13.desktop

import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

class Prefs(c: Context) {
    val sp: SharedPreferences = c.getSharedPreferences("desk", Context.MODE_PRIVATE)
    var enabled by Bool("enabled", true)
    var dark by Bool("dark", true)
    var phoneWallpaper by Bool("phoneWallpaper", false)
    var centered by Bool("centered", true)
    /** 0 circle, 1 rounded square, 2 as the app made it */
    var iconShape by Num("iconShape", 0)
    var marks by Bool("marks", true)
    var snapAssist by Bool("snapAssist", true); var snapEdge by Bool("snapEdge", true); var snapHover by Bool("snapHover", true); var snapBar by Bool("snapBar", true); var taskButton by Bool("taskButton", true)
    // display
    var res by Str("res", ""); var monitorMode by Str("monitorMode", ""); var rotation by Num("rotation", 0); var hz by Num("hz", 60); var scale by Num("scale", 100)
    fun size(): Pair<Int, Int>? = res.split("x").mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 }?.let { it[0] to it[1] }
    // mouse and keyboard
    var route by Str("route", "") // sound output, "type|address"
    var padSpeed by Num("padSpeed", 100); var cursorSize by Num("cursorSize", 1); var cursorBlack by Bool("cursorBlack", false)
    fun input() = android.os.Bundle().apply { sp.all.forEach { (k, v) -> if (k.startsWith("mouse") || k.startsWith("wheel") || k.startsWith("key") || k == "hz" || k == "winStart") when (v) { is Int -> putInt(k, v); is Boolean -> putBoolean(k, v); is String -> putString(k, v) } } }
    var darkApps by Bool("darkApps", false)
    var nightTaken by Bool("nightTaken", false) // the phone was light before DOP switched it
    var showIcons by Bool("showIcons", true)
    var accent by Num("accent", 0) // 0 picks the standard colour for the mode
    var fit by Num("fit", 0)
    var slideMin by Num("slideMin", 10)
    var iconPx: Int get() = sp.getInt("iconPx", intArrayOf(32, 44, 64)[sp.getInt("iconSize", 1).coerceIn(0, 2)]); set(v) = sp.edit().putInt("iconPx", v.coerceIn(24, 112)).apply()
    var startLogo by Str("startLogo", "nine")
    var startCols by Num("startCols", 4); var startRows by Num("startRows", 4); var startRecent by Bool("startRecent", false)
    // date and time
    var timeStyle by Str("timeStyle", ""); var dateStyle by Str("dateStyle", ""); var seconds by Bool("seconds", false); var showDate by Bool("showDate", true)
    var weeks by Bool("weeks", true); var weekInBar by Bool("weekInBar", false); var firstDay by Num("firstDay", 0)
    var padAuto by Bool("padAuto", true) // the phone turns into a touchpad when a monitor is connected
    var saverMin by Num("saverMin", 5)
    var wall: String? get() = sp.getString("wall", null); set(v) = sp.edit().putString("wall", v).apply()
    var saver: String get() = sp.getString("saver", "none")!!; set(v) = sp.edit().putString("saver", v).apply()
    var saverFolder: String get() = sp.getString("saverFolder", null) ?: "${android.os.Environment.getExternalStorageDirectory().path}/Pictures"; set(v) = sp.edit().putString("saverFolder", v).apply()
    fun list(k: String): List<String>? = sp.getString(k, null)?.split("\n")?.filter { it.isNotEmpty() }
    fun save(k: String, v: List<String>) = sp.edit().putString(k, v.joinToString("\n")).apply()
    inner class Str(private val k: String, private val d: String) {
        operator fun getValue(t: Any?, p: kotlin.reflect.KProperty<*>) = sp.getString(k, d)!!
        operator fun setValue(t: Any?, p: kotlin.reflect.KProperty<*>, v: String) = sp.edit().putString(k, v).apply()
    }
    inner class Num(private val k: String, private val d: Int) {
        operator fun getValue(t: Any?, p: kotlin.reflect.KProperty<*>) = sp.getInt(k, d)
        operator fun setValue(t: Any?, p: kotlin.reflect.KProperty<*>, v: Int) = sp.edit().putInt(k, v).apply()
    }
    inner class Bool(private val k: String, private val d: Boolean) {
        operator fun getValue(t: Any?, p: kotlin.reflect.KProperty<*>) = sp.getBoolean(k, d)
        operator fun setValue(t: Any?, p: kotlin.reflect.KProperty<*>, v: Boolean) = sp.edit().putBoolean(k, v).apply()
    }
}

/** Colours and small view builders shared by every panel. */
class Ui(val c: Context, val dark: Boolean, val custom: Int = 0) {
    val bar = if (dark) 0xFF1C1F26.toInt() else 0xFFEEF2F9.toInt()
    val panel = if (dark) 0xFA242831.toInt() else 0xFAF3F5FA.toInt()
    val card = if (dark) 0xFF2F343E.toInt() else 0xFFFFFFFF.toInt()
    val line = if (dark) 0x24FFFFFF else 0x1F000000
    val text = if (dark) 0xFFFFFFFF.toInt() else 0xFF1A1A1A.toInt()
    val sub = if (dark) 0xFFB9BFCA.toInt() else 0xFF5A5F69.toInt()
    val accent = if (custom != 0) custom else if (dark) 0xFF60CDFF.toInt() else 0xFF0067C0.toInt()
    val onAccent = if (Color.luminance(accent) > .32f) Color.BLACK else Color.WHITE
    val page = if (dark) 0xFF1A1C21.toInt() else 0xFFFBFCFE.toInt()
    val strip = if (dark) 0xFF22252C.toInt() else 0xFFEFF2F7.toInt()
    private val hover = if (dark) 0x1FFFFFFF else 0x14000000

    private val density = c.resources.displayMetrics.density
    fun dp(v: Int) = (v * density + 0.5f).toInt()

    fun round(color: Int, r: Int, stroke: Boolean = false) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(r).toFloat(); if (stroke) setStroke(maxOf(1, dp(1)), line)
    }

    fun clickable(v: View, r: Int = 6, rest: Int = Color.TRANSPARENT) {
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_hovered), round(hover, r))
            addState(intArrayOf(android.R.attr.state_focused), round(hover, r))
            addState(intArrayOf(), round(Color.TRANSPARENT, r))
        }
        val base = android.graphics.drawable.LayerDrawable(arrayOf<Drawable>(round(rest, r), states))
        v.background = RippleDrawable(ColorStateList.valueOf(hover), base, round(Color.WHITE, r))
        v.isClickable = true
        v.isFocusable = true
    }

    fun label(s: CharSequence, size: Float = 13f, color: Int = text, bold: Boolean = false, lines: Int = 1) = TextView(c).apply {
        text = s; textSize = size; setTextColor(color); maxLines = lines; ellipsize = TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun icon(res: Int, tint: Int? = text) = ImageView(c).apply {
        setImageResource(res); if (tint != null) imageTintList = ColorStateList.valueOf(tint)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    fun row(gravity: Int = Gravity.CENTER_VERTICAL) = LinearLayout(c).apply { this.gravity = gravity }
    fun col() = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }

    fun lp(w: Int, h: Int, weight: Float = 0f, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) =
        LinearLayout.LayoutParams(size(w), size(h), weight).apply { setMargins(dp(l), dp(t), dp(r), dp(b)) }

    private fun size(v: Int) = if (v < 0) v else dp(v)

    fun button(s: String, primary: Boolean = false, act: () -> Unit) = label(s, 13f, if (primary) onAccent else text).apply {
        gravity = Gravity.CENTER; setPadding(dp(14), dp(7), dp(14), dp(7))
        clickable(this, 5, if (primary) accent else card); setOnClickListener { act() }
    }

    fun input(hintText: String) = android.widget.EditText(c).apply {
        hint = hintText; textSize = 13f; setTextColor(this@Ui.text); setHintTextColor(sub); isSingleLine = true; background = round(card, 5, true); setPadding(dp(10), 0, dp(10), 0)
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; highlightColor = (accent and 0xFFFFFF) or (0x66 shl 24)
    }

    /** Opens on a right click with a mouse or on a long press with a finger. */
    fun onContext(v: View, touch: (MotionEvent) -> Boolean = { false }, act: (x: Float, y: Float) -> Unit) {
        val at = floatArrayOf(0f, 0f)
        v.setOnTouchListener { _, e -> at[0] = e.rawX; at[1] = e.rawY; touch(e) }
        v.setOnGenericMotionListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_BUTTON_PRESS && e.actionButton == MotionEvent.BUTTON_SECONDARY) {
                at[0] = e.rawX; at[1] = e.rawY
            }
            false
        }
        v.setOnContextClickListener { act(at[0], at[1]); true }
        v.setOnLongClickListener { act(at[0], at[1]); true }
    }

    fun clip(v: View, r: Int) {
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, o: Outline) = o.setRoundRect(0, 0, view.width, view.height, dp(r).toFloat())
        }
        v.clipToOutline = true
    }

    companion object { const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT; const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT }
}
