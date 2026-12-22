package app.op13.desktop

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.provider.Settings
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.SeekBar
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/** DOP Settings: display, sound, mouse, keyboard, apps, background, colours, themes, screen saver, taskbar and desktop icons. Every change shows at once. */
class PersonalizeActivity : Activity() {
    private lateinit var p: Prefs; private lateinit var ui: Ui
    private var page = "display"
    private var scrollY = 0; private var scroller: ScrollView? = null

    override fun onCreate(b: Bundle?) { super.onCreate(b); Fs.init(this); p = Prefs(this); page = b?.getString("page") ?: intent.getStringExtra("page") ?: "display"; window.setDecorFitsSystemWindows(false)
        setTaskDescription(ActivityManager.TaskDescription.Builder().setLabel("DOP Settings").build()); build() }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); i.getStringExtra("page")?.let { page = it; build() } }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putString("page", page) }
    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); build() }

    private val outside: () -> Unit = { if (page in setOf("mouse", "keyboard", "sound")) { scrollY = scroller?.scrollY ?: 0; build() } }
    override fun onStart() { super.onStart(); tasks?.start(); DesktopService.uiListeners += outside; getSystemService(AudioManager::class.java).registerAudioDeviceCallback(audio, null) }
    override fun onStop() { DesktopService.uiListeners -= outside; HelperLink.onRecorded = null; HelperLink.call({ it.record(false) }); tasks?.stop(); getSystemService(AudioManager::class.java).unregisterAudioDeviceCallback(audio); super.onStop() }
    private var known = -1; private var tasks: TaskManager? = null
    private val audio = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(a: Array<out AudioDeviceInfo>?) = see()
        override fun onAudioDevicesRemoved(a: Array<out AudioDeviceInfo>?) = see()
        private fun see() { val n = outputs().size; if (n != known) { known = n; if (page == "sound") build() } }
    }

    private fun changed(bar: Boolean = false) { scrollY = scroller?.scrollY ?: 0; if (bar) DesktopService.session?.rebuild(); Wall.refresh(); build() }

    private fun build() {
        ui = Ui(this, p.dark, p.accent)
        val root = LinearLayout(this).apply { setBackgroundColor(ui.page); setOnApplyWindowInsetsListener { v, i -> val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.captionBar()); v.setPadding(s.left, s.top, s.right, s.bottom); i } }
        val nav = ui.col().apply { setPadding(ui.dp(8), ui.dp(14), ui.dp(8), ui.dp(8)); setBackgroundColor(ui.strip) }
        nav.addView(ui.label("DOP Settings", 18f, bold = true), ui.lp(Ui.MATCH, Ui.WRAP, l = 10, b = 12))
        listOf("display" to "Display", "sound" to "Sound", "mouse" to "Mouse and touchpad", "keyboard" to "Keyboard and shortcuts", "time" to "Date and time", "" to "", "start" to "Start menu", "themes" to "Themes", "background" to "Background", "colors" to "Colors", "saver" to "Screen saver", "taskbar" to "Taskbar and windows", "icons" to "Icons", "" to "", "tasks" to "Task manager", "apps" to "Apps", "about" to "About").forEach { (k, n) ->
            if (k.isEmpty()) { nav.addView(View(this).apply { setBackgroundColor(ui.line) }, ui.lp(Ui.MATCH, 1, l = 10, t = 6, r = 10, b = 6)); return@forEach }
            val on = k == page || k == "apps" && page.startsWith("app:")
            nav.addView(ui.label(n, 13.5f, bold = on).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(12), 0, ui.dp(8), 0); ui.clickable(this, 5, if (on) ui.line else 0); setOnClickListener { page = k; scrollY = 0; build() } }, ui.lp(Ui.MATCH, 34, b = 2)) }
        val narrow = resources.configuration.screenWidthDp < 560
        root.addView(ScrollView(this).apply { addView(nav); setBackgroundColor(ui.strip); isVerticalScrollBarEnabled = false }, ui.lp(if (narrow) 150 else 210, Ui.MATCH))
        val body = ui.col().apply { setPadding(ui.dp(24), ui.dp(18), ui.dp(24), ui.dp(30)) }
        tasks?.stop(); tasks = null
        if (page.startsWith("app:")) app(body, page.substring(4)) else when (page) { "display" -> display(body); "sound" -> sound(body); "mouse" -> mouse(body); "keyboard" -> keyboard(body); "apps" -> appList(body); "time" -> time(body); "start" -> start(body); "tasks" -> TaskManager(this, ui).also { tasks = it; body.addView(it) }; "about" -> about(body); "background" -> background(body); "colors" -> colors(body); "saver" -> saver(body); "taskbar" -> taskbar(body); "icons" -> icons(body); else -> themes(body) }
        val s = ScrollView(this).apply { addView(body) }; scroller = s; root.addView(s, ui.lp(0, Ui.MATCH, 1f)); s.post { s.scrollTo(0, scrollY) }
        setTaskDescription(ActivityManager.TaskDescription.Builder().setLabel("DOP Settings").setStatusBarColor(ui.strip).build())
        setContentView(root); window.insetsController?.setSystemBarsAppearance(if (ui.dark) 0 else 8, 8)
    }

    private fun LinearLayout.head(s: String) = addView(ui.label(s, 15f, bold = true), ui.lp(Ui.MATCH, Ui.WRAP, t = 14, b = 10))
    private fun LinearLayout.note(s: String) = addView(ui.label(s, 12.5f, ui.sub, lines = 5), ui.lp(Ui.MATCH, Ui.WRAP, b = 10))
    private val per get() = ((resources.configuration.screenWidthDp - (if (resources.configuration.screenWidthDp < 560) 150 else 210) - 48) / 158).coerceIn(1, 6)
    private fun LinearLayout.tiles(n: List<Triple<String, View, Pair<Boolean, () -> Unit>>>) {
        val g = GridLayout(context).apply { columnCount = per }
        n.forEach { (name, v, a) ->
            val box = ui.col().apply { setPadding(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5)); contentDescription = name; ui.clickable(this, 8, if (a.first) (ui.accent and 0xFFFFFF) or (0x55 shl 24) else 0); setOnClickListener { a.second() } }
            box.addView(FrameLayout(context).apply { ui.clip(this, 6); addView(v, FrameLayout.LayoutParams(-1, -1)) }, ui.lp(Ui.MATCH, 78)); box.addView(ui.label((if (a.first) "✓ " else "") + name, 12.5f).apply { gravity = Gravity.CENTER }, ui.lp(Ui.MATCH, Ui.WRAP, t = 5))
            g.addView(box, GridLayout.LayoutParams().apply { width = ui.dp(148); setMargins(0, 0, ui.dp(8), ui.dp(8)) })
        }
        addView(g)
    }
    private fun LinearLayout.choices(l: List<Pair<String, Boolean>>, act: (Int) -> Unit) {
        val g = GridLayout(context).apply { columnCount = (per * 158 / 124).coerceAtLeast(2) }
        l.forEachIndexed { i, (n, on) -> g.addView(ui.button(n, on) { act(i) }, GridLayout.LayoutParams().apply { width = ui.dp(116); height = ui.dp(34); setMargins(0, 0, ui.dp(8), ui.dp(8)) }) }
        addView(g)
    }
    private fun LinearLayout.switch(n: String, on: Boolean, act: (Boolean) -> Unit) = addView(android.widget.Switch(context).apply { text = n; textSize = 13.5f; setTextColor(ui.text); isChecked = on; setPadding(ui.dp(14), 0, ui.dp(14), 0); background = ui.round(ui.card, 6, true); setOnCheckedChangeListener { _, v -> act(v) } }, ui.lp(Ui.MATCH, 48, b = 8))

    // ---------- pages ----------

    private fun LinearLayout.slider(n: String, now: Int, min: Int, max: Int, step: Int, unit: String, act: (Int) -> Unit) {
        val r = ui.row().apply { setPadding(ui.dp(14), 0, ui.dp(14), 0); background = ui.round(ui.card, 6, true) }
        val v = ui.label("$now$unit", 13f, ui.sub).apply { gravity = Gravity.END }
        r.addView(ui.label(n, 13.5f), ui.lp(190, Ui.WRAP))
        r.addView(SeekBar(context).apply { this.max = (max - min) / step; progress = (now - min) / step; progressTintList = android.content.res.ColorStateList.valueOf(ui.accent); thumbTintList = progressTintList; contentDescription = n
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p0: Int, user: Boolean) { val x = min + p0 * step; v.text = "$x$unit"; if (user) act(x) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {} }) }, ui.lp(0, 40, 1f))
        r.addView(v, ui.lp(64, Ui.WRAP)); addView(r, ui.lp(Ui.MATCH, 48, b = 8))
    }
    /** A setting with one value from a list. */
    private fun LinearLayout.pick(n: String, l: List<Pair<String, String>>, now: String, act: (String) -> Unit) {
        val r = ui.row().apply { setPadding(ui.dp(14), 0, ui.dp(8), 0); background = ui.round(ui.card, 6, true) }
        r.addView(ui.label(n, 13.5f), ui.lp(0, Ui.WRAP, 1f)); val i = l.indexOfFirst { it.first == now }.coerceAtLeast(0)
        r.addView(android.widget.Spinner(context, android.widget.Spinner.MODE_DROPDOWN).apply {
            contentDescription = n; setPopupBackgroundDrawable(ui.round(ui.panel, 8, true))
            adapter = object : android.widget.ArrayAdapter<String>(context, 0, l.map { it.second }) {
                private fun row(p: Int, h: Int) = ui.label(l[p].second, 13f).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(12), 0, ui.dp(24), 0); minHeight = ui.dp(h) }
                override fun getView(p: Int, v: View?, g: ViewGroup) = row(p, 34)
                override fun getDropDownView(p: Int, v: View?, g: ViewGroup) = row(p, 36)
            }
            setSelection(i, false); backgroundTintList = android.content.res.ColorStateList.valueOf(ui.sub)
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener { override fun onItemSelected(a: android.widget.AdapterView<*>?, v: View?, x: Int, id: Long) { if (x != i) act(l[x].first) }; override fun onNothingSelected(a: android.widget.AdapterView<*>?) {} }
        }, ui.lp(Ui.WRAP, 40)); r.isClickable = true; r.setOnClickListener { r.getChildAt(1).performClick() }; addView(r, ui.lp(Ui.MATCH, 48, b = 8))
    }

    private fun display(b: LinearLayout) {
        val s = DesktopService.session; val v = DesktopService.screen; val viewer = s != null && v == null
        if (v != null && s != null) {
            b.head("Monitor"); val m = v.monitor.supportedModes.sortedWith(compareByDescending<android.view.Display.Mode> { it.physicalWidth * it.physicalHeight }.thenByDescending { it.refreshRate }).map { VirtualScreen.name(it) }.distinct()
            b.pick("Resolution and frame rate", listOf("" to "Automatic") + m.map { it to it }, p.monitorMode) { val old = p.monitorMode; p.monitorMode = it; v.modeChanged(); s.keepDisplay { p.monitorMode = old; DesktopService.screen?.modeChanged(); if (!isDestroyed) build() } }
            b.note("These are the modes your monitor and cable offer. The picture may go black for a moment.")
        }
        b.head("Desktop")
        val sizes = listOf("" to (if (viewer) "Standard" else "Same as the monitor"), "1280x720" to "1280 × 720", "1600x900" to "1600 × 900", "1920x1080" to "1920 × 1080", "1920x1200" to "1920 × 1200", "2560x1440" to "2560 × 1440", "2560x1080" to "2560 × 1080 (ultrawide)", "3440x1440" to "3440 × 1440 (ultrawide)", "3840x2160" to "3840 × 2160 (4K)")
        b.pick("Desktop resolution", sizes, p.res) { val old = p.res; p.res = it; screenChanged(); if (v != null) s?.keepDisplay { p.res = old; screenChanged(); if (!isDestroyed) build() } }
        b.pick("Orientation", listOf("0" to "Landscape", "90" to "Portrait, turned right", "180" to "Landscape, upside down", "270" to "Portrait, turned left"), "${p.rotation}") { val old = p.rotation; p.rotation = it.toInt(); screenChanged(); if (v != null) s?.keepDisplay { p.rotation = old; screenChanged(); if (!isDestroyed) build() } }
        if (viewer) b.note("In the Mac window, portrait makes the window tall. The picture is only turned on a real monitor.")
        b.pick("Highest frame rate", listOf("30", "60", "90", "120").map { it to "$it Hz" }, "${p.hz}") { p.hz = it.toInt(); HelperLink.configure(); restartNote = true; build() }
        b.note(if (restartNote) "The new frame rate is used the next time the desktop starts." else "More than the monitor can show makes no difference and uses more power.")
        b.head("Size of text, apps and windows"); b.slider("Scale", p.scale, 60, 250, 5, "%") { p.scale = it; h.removeCallbacksAndMessages(null); h.postDelayed({ DesktopService.session?.applyScale() }, 500) }
        b.addView(ui.button("Reset display settings") { resetDisplay() }, ui.lp(Ui.WRAP, 34, t = 12))
    }
    private fun resetDisplay() { p.res = ""; p.monitorMode = ""; p.rotation = 0; p.hz = 60; p.scale = 100; HelperLink.configure(); DesktopService.screen?.modeChanged() ?: viewerShape(p); DesktopService.session?.applyScale(); build() }
    private var restartNote = false; private val h = android.os.Handler(android.os.Looper.getMainLooper())
    private fun screenChanged() {
        val v = DesktopService.screen
        if (v != null) v.apply() else viewerShape(p)
    }

    private fun outputs(): List<AudioDeviceInfo> = getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .filter { it.type !in setOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_TELEPHONY, AudioDeviceInfo.TYPE_REMOTE_SUBMIX, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE, AudioDeviceInfo.TYPE_BUS) }.distinctBy { it.type to it.address }
    private fun outName(d: AudioDeviceInfo) = when (d.type) { AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"; AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC, AudioDeviceInfo.TYPE_AUX_LINE -> "Monitor (${d.productName})"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_DOCK, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB: ${d.productName}"; AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headphones"; else -> "Bluetooth: ${d.productName}" }
    private fun sound(b: LinearLayout) {
        val am = getSystemService(AudioManager::class.java)
        b.head("Play sound on"); val outs = outputs(); known = outs.size
        b.pick("Output", listOf("" to "Automatic") + outs.map { "${it.type}|${it.address}" to outName(it) }, p.route) { k ->
            val t = k.substringBefore('|').toIntOrNull() ?: 0; val a = k.substringAfter('|', "")
            HelperLink.call({ it.audioRoute(t, a) }) { ok -> if (ok == true) p.route = k else android.widget.Toast.makeText(this, "Android refused that output", android.widget.Toast.LENGTH_SHORT).show(); if (!isDestroyed) build() } }
        b.note("For music, video and games. Calls keep their own choice. A monitor or headset shows up here once it is connected.")
        b.head("Volume")
        listOf("Media" to AudioManager.STREAM_MUSIC, "Ringtone" to AudioManager.STREAM_RING, "Notifications" to AudioManager.STREAM_NOTIFICATION, "Alarm" to AudioManager.STREAM_ALARM, "Calls" to AudioManager.STREAM_VOICE_CALL).forEach { (n, st) ->
            val min = am.getStreamMinVolume(st); b.slider(n, am.getStreamVolume(st), min, am.getStreamMaxVolume(st), 1, "") { try { am.setStreamVolume(st, it, 0) } catch (_: SecurityException) {} } }
    }

    private fun set(k: String, v: Any) { p.sp.edit().apply { when (v) { is Int -> putInt(k, v); is Boolean -> putBoolean(k, v); else -> putString(k, v.toString()) } }.apply(); HelperLink.configure() }
    private fun int(k: String, d: Int) = p.sp.getInt(k, d)
    private fun bool(k: String, d: Boolean) = p.sp.getBoolean(k, d)

    private fun mouse(b: LinearLayout) {
        b.head("Pointer"); b.slider("Pointer speed (DPI)", int("mouseSpeed", 100), 20, 400, 10, "%") { set("mouseSpeed", it) }
        b.switch("Move further when moved faster", bool("mouseAccel", true)) { set("mouseAccel", it) }
        b.pick("Pointer size", listOf("0" to "Small", "1" to "Normal", "2" to "Large", "3" to "Extra large"), "${p.cursorSize}") { p.cursorSize = it.toInt(); DesktopService.screen?.pointerLook() }
        b.switch("Black pointer", p.cursorBlack) { p.cursorBlack = it; DesktopService.screen?.pointerLook() }
        b.head("Buttons"); b.switch("Swap left and right buttons", bool("mouseSwap", false)) { set("mouseSwap", it) }
        listOf("mouseMiddle" to "Middle button (wheel click)", "mouseBack" to "Side button, back", "mouseForward" to "Side button, forward").forEach { (k, n) -> b.pick(n, Actions.MOUSE, p.sp.getString(k, "default")!!) { set(k, it) } }
        b.head("Wheel"); b.slider("Scroll speed", int("wheelSpeed", 100), 25, 400, 25, "%") { set("wheelSpeed", it) }
        b.switch("Reverse scroll direction", bool("wheelNatural", false)) { set("wheelNatural", it) }
        b.head("Phone as touchpad"); b.slider("Touchpad speed", p.padSpeed, 30, 300, 10, "%") { p.padSpeed = it }
        b.head("Connected"); devices(b)
        if (DesktopService.screen == null) b.note("In the Mac window the pointer is the Mac's own, so its speed and look come from macOS. Buttons and wheel settings do apply.")
        else b.note("Real DPI is set in the mouse itself. This multiplies it, from very slow to four times as fast.")
    }
    private fun devices(b: LinearLayout) = b.note(if (DesktopService.inputs.isEmpty()) "No mouse or keyboard is connected to the phone right now." else DesktopService.inputs.joinToString("\n") + "\n\nThey control the monitor only, so the phone can be used at the same time.")

    private var waiting = ""
    private fun keyboard(b: LinearLayout) {
        b.head("Shortcuts"); b.note("Click a shortcut, then press the new keys. Click ✕ to switch it off.")
        val used = Actions.ALL.groupBy { int("key_${it.id}", it.combo) }
        Actions.ALL.forEach { a ->
            val now = int("key_${a.id}", a.combo); val r = ui.row().apply { setPadding(ui.dp(14), 0, ui.dp(6), 0); background = ui.round(ui.card, 6, true) }
            r.addView(ui.label(a.label, 13.5f), ui.lp(0, Ui.WRAP, 1f))
            val listen = { waiting = a.id; HelperLink.onRecorded = { c -> waiting = ""; if (c != KeyEvent.KEYCODE_ESCAPE) set("key_${a.id}", c); changed() }; HelperLink.call({ it.record(true) }); changed() }
            val clash = now != 0 && used[now]!!.size > 1
            r.addView(ui.button(if (waiting == a.id) "Press the keys…" else Actions.text(now) + if (clash) "  (used twice)" else "", waiting == a.id) { listen() }, ui.lp(Ui.WRAP, 30))
            r.isClickable = true; r.setOnClickListener { listen() }
            r.addView(ui.label("✕", 13f, ui.sub).apply { gravity = Gravity.CENTER; contentDescription = "Switch off ${a.label}"; ui.clickable(this, 5); setOnClickListener { set("key_${a.id}", 0); changed() } }, ui.lp(32, 30, l = 4))
            b.addView(r, ui.lp(Ui.MATCH, 42, b = 5))
        }
        b.switch("The Windows key on its own opens Start", bool("winStart", true)) { set("winStart", it) }
        b.note("Fixed: Alt + Tab switches windows, Win + 1 to 9 opens an app from the taskbar. File Explorer has its own list under ⋯.")
        b.addView(ui.button("Put all shortcuts back to standard") { p.sp.edit().apply { Actions.ALL.forEach { remove("key_${it.id}") } }.apply(); HelperLink.configure(); changed() }, ui.lp(Ui.WRAP, 34, b = 8))
        b.head("Typing"); b.slider("Delay before a key repeats", int("keyDelay", 420), 150, 1000, 10, " ms") { set("keyDelay", it) }; b.slider("Repeat speed", int("keyRate", 30), 5, 60, 1, " / s") { set("keyRate", it) }
        b.addView(ui.button("Keyboard language and layout (opens on the phone)") { onPhone(Intent(Settings.ACTION_HARD_KEYBOARD_SETTINGS)) }, ui.lp(Ui.WRAP, 34, b = 8))
        b.head("Connected"); devices(b)
    }
    private fun onPhone(i: Intent) { try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), ActivityOptions.makeBasic().setLaunchDisplayId(0).toBundle()) } catch (_: Exception) { android.widget.Toast.makeText(this, "Not available on this phone", android.widget.Toast.LENGTH_SHORT).show() } }

    private fun appList(b: LinearLayout) {
        b.head("Apps"); val list = ui.col(); val all = DesktopService.session?.apps?.all?.filter { !it.own } ?: emptyList()
        fun fill(q: String) { list.removeAllViews(); all.filter { it.label.contains(q, true) }.forEach { a ->
            val r = ui.row().apply { setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6)); ui.clickable(this, 6); setOnClickListener { page = "app:${a.pkg}"; scrollY = 0; build() } }
            r.addView(ImageView(this).apply { setImageDrawable(a.freshIcon()) }, ui.lp(28, 28, r = 12)); r.addView(ui.label(a.label, 13.5f), ui.lp(0, Ui.WRAP, 1f)); r.addView(ui.label("›", 16f, ui.sub)); list.addView(r, ui.lp(Ui.MATCH, Ui.WRAP)) } }
        b.addView(ui.input("Search apps").apply { addTextChangedListener(object : android.text.TextWatcher { override fun afterTextChanged(e: android.text.Editable?) = fill(e.toString().trim()); override fun beforeTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) {}; override fun onTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) {} }) }, ui.lp(Ui.MATCH, 36, b = 10))
        b.addView(list); fill("")
    }

    private fun app(b: LinearLayout, pkg: String) {
        val a = DesktopService.session?.apps?.byPkg(pkg); val i = try { packageManager.getPackageInfo(pkg, 0) } catch (_: Exception) { b.note("This app is not installed any more."); return }
        val ai = i.applicationInfo!!; val top = ui.row()
        if (a != null) top.addView(ImageView(this).apply { setImageDrawable(a.freshIcon()) }, ui.lp(56, 56, r = 16))
        val t = ui.col(); t.addView(ui.label(a?.label ?: pkg, 18f, bold = true, lines = 2)); t.addView(ui.label("Version ${i.versionName ?: "?"}", 13f, ui.sub)); top.addView(t, ui.lp(0, Ui.WRAP, 1f)); b.addView(top, ui.lp(Ui.MATCH, Ui.WRAP, b = 16))
        val r = ui.row(); if (a != null) r.addView(ui.button("Open", true) { DesktopService.session?.launch(a) }, ui.lp(Ui.WRAP, 34, r = 8))
        r.addView(ui.button("Force stop") { HelperLink.call({ it.forceStop(pkg); true }) { ok -> android.widget.Toast.makeText(this, if (ok == true) "${a?.label ?: pkg} was stopped" else "Could not stop it", android.widget.Toast.LENGTH_SHORT).show() } }, ui.lp(Ui.WRAP, 34, r = 8))
        if (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM == 0) r.addView(ui.button("Uninstall…") { onPhone(Intent(Intent.ACTION_DELETE, android.net.Uri.fromParts("package", pkg, null))) }, ui.lp(Ui.WRAP, 34)); b.addView(r, ui.lp(Ui.MATCH, Ui.WRAP, b = 10))
        fun row(n: String, v: String) { val x = ui.row(); x.addView(ui.label(n, 13f, ui.sub), ui.lp(140, Ui.WRAP)); x.addView(ui.label(v, 13f, lines = 3).apply { setTextIsSelectable(true) }, ui.lp(0, Ui.WRAP, 1f)); b.addView(x, ui.lp(Ui.MATCH, Ui.WRAP, t = 5, b = 5)) }
        val d = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
        row("Installed", d.format(java.util.Date(i.firstInstallTime))); row("Updated", d.format(java.util.Date(i.lastUpdateTime))); row("App size", Fs.size(java.io.File(ai.sourceDir).length() + (ai.splitSourceDirs?.sumOf { java.io.File(it).length() } ?: 0L))); row("Package", pkg)
        b.head("Android's own pages"); b.note("Permissions, notifications, storage and battery open on the phone, because Android hides the taskbar while they are open. Uninstalling is confirmed there too.")
        b.addView(ui.button("Permissions, storage and battery (on the phone)") { onPhone(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", pkg, null))) }, ui.lp(Ui.WRAP, 34, b = 8))
        b.addView(ui.button("Notifications (on the phone)") { onPhone(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)) }, ui.lp(Ui.WRAP, 34))
    }

    private fun about(b: LinearLayout) {
        b.head("DOP ${packageManager.getPackageInfo(packageName, 0).versionName}"); b.note("A desktop for the OnePlus 13.")
        val v = DesktopService.screen; b.note("Shown on: " + (if (v != null) "${v.monitor.name}, ${VirtualScreen.name(v.monitor.mode)}" else if (DesktopService.session != null) "a window on a computer" else "nothing") + "\nDesktop: ${resources.displayMetrics.let { _ -> DesktopService.session?.display?.mode?.let { "${it.physicalWidth} × ${it.physicalHeight}" } ?: "-" }}\nWindow control: " + (if (HelperLink.helper != null) "connected" else "not connected"))
        b.addView(ui.button("Phone settings") { onPhone(Intent(Settings.ACTION_SETTINGS)) }, ui.lp(Ui.WRAP, 34, b = 8)); b.addView(ui.button("DOP permissions (on the phone)") { onPhone(Intent(this, MainActivity::class.java)) }, ui.lp(Ui.WRAP, 34))
    }

    private class Theme(val name: String, val dark: Boolean, val wall: String, val accent: Int)
    private fun themes(b: LinearLayout) {
        b.head("Choose a theme"); b.note("A theme sets the background, the accent color and light or dark mode together. You can fine-tune each one on the other pages.")
        val l = listOf(Theme("Windows (dark)", true, "art:bloom", 0), Theme("Windows (light)", false, "art:bloom", 0), Theme("Glow", true, "art:glow", 0xFFB18CFF.toInt()), Theme("Sunrise", false, "art:dunes", 0xFFC0532B.toInt()),
            Theme("Orchid", true, "art:orchid", 0xFFFF8FD0.toInt()), Theme("Forest", true, "art:fern", 0xFF6FD79A.toInt()), Theme("Ocean", false, "art:ocean", 0xFF0B7A99.toInt()), Theme("Night sky", true, "art:stars", 0xFF9DBBFF.toInt()))
        b.tiles(l.map { t -> Triple(t.name, WallView(this, t.wall, t.dark, 0) as View, (p.dark == t.dark && Wall.paper(p) == t.wall && p.accent == t.accent) to { p.dark = t.dark; p.wall = t.wall; p.accent = t.accent; changed(true) }) })
    }

    private fun background(b: LinearLayout) {
        val now = Wall.paper(p)
        b.head("Pictures"); b.tiles(Wall.ARTS.map { a -> Triple(a.name, WallView(this, "art:${a.id}", p.dark, 0) as View, (now == "art:${a.id}") to { p.wall = "art:${a.id}"; changed() }) })
        b.head("Your own"); val r = ui.row()
        r.addView(ui.button("Choose a picture", true) { need { FilesActivity.open(this, "${Fs.root}/Pictures".let { d -> if (java.io.File(d).isDirectory) d else Fs.root }, FilesActivity.Picker(false) { f -> if (f != null) Wall.useImage(applicationContext, f) {}; runOnUiThread { if (!isDestroyed) build() } }) } }, ui.lp(Ui.WRAP, 34, r = 8))
        r.addView(ui.button("Slideshow of a folder") { need { FilesActivity.open(this, Fs.root, FilesActivity.Picker(true) { f -> if (f != null) { p.wall = "slides:$f"; Wall.refresh() }; runOnUiThread { if (!isDestroyed) build() } }) } }, ui.lp(Ui.WRAP, 34, r = 8))
        r.addView(ui.button("Phone wallpaper", now == "phone") { p.wall = "phone"; changed() }, ui.lp(Ui.WRAP, 34)); b.addView(r)
        if (now.startsWith("image:") || now.startsWith("slides:")) { b.note(""); b.note("Now showing: " + now.substringAfter(':')); b.head("Fit"); b.choices(Wall.FITS.mapIndexed { i, n -> n to (p.fit == i) }) { p.fit = it; changed() } }
        if (now.startsWith("slides:")) { val m = listOf(1, 5, 10, 30, 60); b.head("Change picture every"); b.choices(m.map { (if (it == 1) "1 minute" else if (it == 60) "1 hour" else "$it minutes") to (p.slideMin == it) }) { p.slideMin = m[it]; changed() } }
        b.head("Solid colors"); b.swatches(Wall.COLORS.map { it.toInt(16) or (255 shl 24) }, { "color:%06X".format(it and 0xFFFFFF) == now }) { p.wall = "color:%06X".format(it and 0xFFFFFF); changed() }
    }
    private fun need(act: () -> Unit) { if (Environment.isExternalStorageManager()) act() else FilesActivity.allowFiles(this) }

    private fun LinearLayout.swatches(l: List<Int>, on: (Int) -> Boolean, act: (Int) -> Unit) {
        val g = GridLayout(context).apply { columnCount = (per * 158 / 48).coerceAtLeast(3) }
        l.forEach { v -> g.addView(ui.label(if (on(v)) "✓" else "", 18f, if (android.graphics.Color.luminance(v) > .45f) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()).apply { gravity = Gravity.CENTER; background = ui.round(v, 6, true); isClickable = true; isFocusable = true; contentDescription = "#%06X".format(v and 0xFFFFFF); setOnClickListener { act(v) } },
            GridLayout.LayoutParams().apply { width = ui.dp(40); height = ui.dp(40); setMargins(0, 0, ui.dp(8), ui.dp(8)) }) }
        addView(g)
    }

    private fun colors(b: LinearLayout) {
        b.head("Mode"); b.choices(listOf("Light" to !p.dark, "Dark" to p.dark)) { p.dark = it == 1; changed(true) }
        b.switch("Dark apps while the desktop is open", p.darkApps) { p.darkApps = it; DesktopService.session?.darkApps(it) }
        b.note("Android has one setting for the whole phone, so the phone turns dark too, and goes back when you disconnect.")
        b.head("Accent color"); b.choices(listOf("Automatic" to (p.accent == 0))) { p.accent = 0; changed(true) }
        b.swatches(listOf(0xFF0067C0, 0xFF60CDFF, 0xFF00838F, 0xFF107C10, 0xFF6FD79A, 0xFF7A5AF5, 0xFFB18CFF, 0xFFC239B3, 0xFFFF8FD0, 0xFFD13438, 0xFFE8671A, 0xFFF2B01E, 0xFF767676).map { it.toInt() }, { p.accent == it }) { p.accent = it; changed(true) }
    }
    private fun saver(b: LinearLayout) {
        b.head("Screen saver"); b.tiles(SaverView.ALL.map { (k, n) -> Triple(n, (if (k == "none") View(this).apply { setBackgroundColor(ui.card) } else SaverView(this, k, p.saverFolder)) as View, (p.saver == k) to { p.saver = k; changed() }) })
        val m = listOf(1, 3, 5, 10, 15, 30); b.head("Start after"); b.choices(m.map { (if (it == 1) "1 minute" else "$it minutes") to (p.saverMin == it) }) { p.saverMin = m[it]; changed() }
        if (p.saver == "photos") { b.head("Pictures from"); b.note(p.saverFolder); b.addView(ui.button("Choose a folder") { need { FilesActivity.open(this, Fs.root, FilesActivity.Picker(true) { f -> if (f != null) p.saverFolder = f; runOnUiThread { if (!isDestroyed) build() } }) } }, ui.lp(Ui.WRAP, 34, b = 8)) }
        if (p.saver != "none") b.addView(ui.button("Preview", true) { DesktopService.session?.startSaver() }, ui.lp(120, 34, t = 10, b = 10))
        b.note("It starts when the mouse and keyboard are not used, except while music or a video is playing. Move the mouse or press a key to come back.")
    }

    private fun start(b: LinearLayout) {
        b.head("Start button logo")
        b.tiles(StartLogo.ALL.map { (k, n) -> Triple(n, ImageView(this).apply { setBackgroundColor(ui.card); setPadding(0, ui.dp(19), 0, ui.dp(19)); setImageDrawable(StartLogo(k, ui.text)); scaleType = ImageView.ScaleType.FIT_XY } as View, (p.startLogo == k) to { p.startLogo = k; changed(true) }) })
        b.head("Size"); b.pick("Apps across", (3..6).map { "$it" to "$it" }, "${p.startCols}") { p.startCols = it.toInt(); changed() }
        b.pick("Rows", (3..5).map { "$it" to "$it" }, "${p.startRows}") { p.startRows = it.toInt(); changed() }
        b.note("With more pinned apps than fit, the menu scrolls.")
        b.head("Content"); b.switch("Show recently installed apps", p.startRecent) { p.startRecent = it }
        b.note("Drag apps in Start to rearrange them. Right-click an app to pin or unpin it. In All apps, click a letter to jump to another one.")
    }

    private fun time(b: LinearLayout) {
        b.head("Clock on the taskbar"); val redo = { DesktopService.session?.rebuild(); changed() }
        b.pick("Time", listOf("" to "Same as the phone", "24" to "24 hours (17:30)", "12" to "12 hours (5:30 PM)"), p.timeStyle) { p.timeStyle = it; redo() }
        b.switch("Show seconds", p.seconds) { p.seconds = it; redo() }; b.switch("Show the date", p.showDate) { p.showDate = it; redo() }
        b.pick("Date", Clock.DATES, p.dateStyle) { p.dateStyle = it; redo() }
        b.head("Calendar"); b.switch("Show week numbers", p.weeks) { p.weeks = it }; b.switch("Show the week number on the taskbar", p.weekInBar) { p.weekInBar = it; redo() }
        b.pick("First day of the week", listOf("0" to "Automatic", "1" to "Monday", "6" to "Saturday", "7" to "Sunday"), "${p.firstDay}") { p.firstDay = it.toInt() }
        b.note("Week numbers follow the European standard (ISO 8601).")
        b.head("Set the date and time"); b.note("Time zone: " + java.util.TimeZone.getDefault().let { "${it.id.replace('_', ' ')}, ${it.getDisplayName(it.inDaylightTime(java.util.Date()), java.util.TimeZone.LONG)}" })
        b.addView(ui.button("Change date, time or time zone (on the phone)") { onPhone(Intent(Settings.ACTION_DATE_SETTINGS)) }, ui.lp(Ui.WRAP, 34))
    }

    private fun taskbar(b: LinearLayout) {
        b.head("Taskbar"); b.choices(listOf("Center" to p.centered, "Left" to !p.centered)) { p.centered = it == 0; changed(true) }
        b.switch("Show the Task view button", p.taskButton) { p.taskButton = it; DesktopService.session?.rebuild() }
        b.head("Snapping"); b.switch("Snap assist: offer other windows for the free space", p.snapAssist) { p.snapAssist = it }
        b.switch("Snap a window by dragging it to a screen edge", p.snapEdge) { p.snapEdge = it }
        b.switch("Show layouts when the pointer rests on the maximize button", p.snapHover) { p.snapHover = it }
        b.switch("Show snap buttons in the taskbar's right-click menu", p.snapBar) { p.snapBar = it }
        b.head("Windows"); b.switch("Clear minimize, maximize and close buttons", p.marks) { p.marks = it }
        b.note("ColorOS draws these buttons very faint, and on some apps white on white. DOP paints them black or white on top.")
    }

    private fun icons(b: LinearLayout) {
        b.head("Shape of all app icons"); b.choices(listOf("Circle", "Rounded", "Original").mapIndexed { i, n -> n to (p.iconShape == i) }) { p.iconShape = it; DesktopService.session?.apps?.reload(); changed(true) }
        b.head("Desktop icons"); b.switch("Show desktop icons", p.showIcons) { p.showIcons = it; changed() }
        b.slider("Desktop icon size", p.iconPx, 24, 112, 8, "") { p.iconPx = it; DesktopService.notifyUi() }
        b.note("To add or remove an icon, right-click an app in Start and choose “Pin to desktop” or “Unpin from desktop”.")
    }

    companion object {
        /** The window on a computer follows the resolution and orientation chosen here. "Standard" is the size picked on the computer. */
        fun viewerShape(p: Prefs, start: Boolean = false) {
            if (DesktopService.session == null || start && p.res.isEmpty() && p.rotation % 180 == 0) return
            var (w, h) = p.size() ?: (1920 to 1080); if (p.rotation % 180 != 0) { val t = w; w = h; h = t }
            val dpi = (160 * minOf(w, h) / 1080).coerceIn(120, 400); HelperLink.call({ it.viewerSize(w, h, dpi) }) { DesktopService.session?.resized() }
        }
        fun open(c: Context, page: String = "display") { val i = Intent(c, PersonalizeActivity::class.java).putExtra("page", page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); DesktopService.session?.openIntent(c, i) ?: c.startActivity(i) } }
}
