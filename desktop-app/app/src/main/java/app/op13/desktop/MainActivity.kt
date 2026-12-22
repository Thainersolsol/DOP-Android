package app.op13.desktop

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.InputDevice
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/** The DOP app on the phone, in the Material 3 baseline style with the phone's own colours. */
class MainActivity : Activity() {
    private val refresh: () -> Unit = { if (tab != 2) build() }
    private var tab = 0; private var tasks: TaskManager? = null; private val offsets = IntArray(4); private var scroll: ScrollView? = null
    private lateinit var p: Prefs; private lateinit var ui: Ui; private var dark = false
    private var top = 0; private var bottom = 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b); tab = b?.getInt("tab") ?: 0; p = Prefs(this)
        window.setDecorFitsSystemWindows(false); window.isNavigationBarContrastEnforced = false
        HelperLink.start()
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != 0) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putInt("tab", tab) }
    override fun onStart() { super.onStart(); HelperLink.listeners += refresh; DesktopService.uiListeners += refresh; tasks?.start() }
    override fun onStop() { HelperLink.listeners -= refresh; DesktopService.uiListeners -= refresh; tasks?.stop(); super.onStop() }
    override fun onResume() {
        super.onResume(); HelperLink.bind()
        if (p.enabled && Settings.canDrawOverlays(this)) DesktopService.start(this)
        build()
    }
    @Deprecated("Deprecated in Java") override fun onBackPressed() { if (tab != 0) { tab = 0; build() } else @Suppress("DEPRECATION") super.onBackPressed() }

    // ---------- Material 3 colours and parts ----------

    private fun c(light: Int, night: Int) = getColor(if (dark) night else light)
    private val primary get() = c(android.R.color.system_primary_light, android.R.color.system_primary_dark)
    private val onPrimary get() = c(android.R.color.system_on_primary_light, android.R.color.system_on_primary_dark)
    private val primaryBox get() = c(android.R.color.system_primary_container_light, android.R.color.system_primary_container_dark)
    private val onPrimaryBox get() = c(android.R.color.system_on_primary_container_light, android.R.color.system_on_primary_container_dark)
    private val chosen get() = c(android.R.color.system_secondary_container_light, android.R.color.system_secondary_container_dark)
    private val onChosen get() = c(android.R.color.system_on_secondary_container_light, android.R.color.system_on_secondary_container_dark)
    private val surface get() = c(android.R.color.system_surface_light, android.R.color.system_surface_dark)
    private val container get() = c(android.R.color.system_surface_container_light, android.R.color.system_surface_container_dark)
    private val high get() = c(android.R.color.system_surface_container_highest_light, android.R.color.system_surface_container_highest_dark)
    private val on get() = c(android.R.color.system_on_surface_light, android.R.color.system_on_surface_dark)
    private val onVar get() = c(android.R.color.system_on_surface_variant_light, android.R.color.system_on_surface_variant_dark)
    private val outline get() = c(android.R.color.system_outline_light, android.R.color.system_outline_dark)
    private val error get() = c(android.R.color.system_error_light, android.R.color.system_error_dark)
    private val good get() = if (dark) 0xFF7FD99A.toInt() else 0xFF1B7F3B.toInt()

    private fun shape(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = ui.dp(r).toFloat() }
    private fun ripple(v: View, base: Int, r: Int) { v.background = RippleDrawable(ColorStateList.valueOf((on and 0xFFFFFF) or (0x22 shl 24)), shape(base, r), shape(Color.WHITE, r)); v.isClickable = true; v.isFocusable = true }
    private fun card() = ui.col().apply { background = shape(container, 12); clipToOutline = true; setPadding(0, ui.dp(4), 0, ui.dp(4)) }
    private fun LinearLayout.title(s: String) = addView(ui.label(s, 14f, primary, true), ui.lp(Ui.MATCH, Ui.WRAP, l = 16, t = 20, b = 8))
    private fun LinearLayout.put(v: View) = addView(v, ui.lp(Ui.MATCH, Ui.WRAP, l = 16, r = 16))

    /** A Material list row: icon, title, supporting text and something at the end. */
    private fun row(icon: Int?, title: String, text: String?, end: View? = null, tint: Int = onVar, act: (() -> Unit)? = null): View {
        val r = ui.row().apply { minimumHeight = ui.dp(if (text == null) 56 else 72); setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8)) }
        if (icon != null) r.addView(ui.icon(icon, tint), ui.lp(24, 24, r = 16))
        val t = ui.col(); t.addView(ui.label(title, 16f, on, lines = 2)); if (text != null) t.addView(ui.label(text, 14f, onVar, lines = 4)); r.addView(t, ui.lp(0, Ui.WRAP, 1f))
        if (end != null) r.addView(end, ui.lp(Ui.WRAP, Ui.WRAP, l = 12))
        if (act != null) { ripple(r, Color.TRANSPARENT, 0); r.setOnClickListener { act() } }
        return r
    }
    /** The Material 3 switch, drawn here because ColorOS replaces the look of Android's own. */
    private inner class M3Switch(name: String, var isOn: Boolean, private val act: (Boolean) -> Unit) : View(this@MainActivity) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG); private var at = if (isOn) 1f else 0f; private val d = resources.displayMetrics.density
        init { contentDescription = name; isClickable = true; isFocusable = true; setOnClickListener { toggle() }; minimumWidth = (52 * d).toInt(); minimumHeight = (32 * d).toInt() }
        fun toggle() { isOn = !isOn; android.animation.ValueAnimator.ofFloat(at, if (isOn) 1f else 0f).apply { duration = 150; addUpdateListener { at = it.animatedValue as Float; invalidate() }; start() }; sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED); act(isOn) }
        override fun getAccessibilityClassName() = "android.widget.Switch"
        override fun onInitializeAccessibilityNodeInfo(i: android.view.accessibility.AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(i); i.isCheckable = true; @Suppress("DEPRECATION") i.setChecked(isOn) }
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((52 * d).toInt(), (32 * d).toInt())
        override fun onDraw(c: android.graphics.Canvas) {
            val w = 52 * d; val h = 32 * d; paint.style = android.graphics.Paint.Style.FILL
            paint.color = high; c.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, paint); paint.color = (primary and 0xFFFFFF) or ((at * 255).toInt() shl 24); c.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, paint)
            if (at < 1f) { paint.style = android.graphics.Paint.Style.STROKE; paint.strokeWidth = 2 * d; paint.color = (outline and 0xFFFFFF) or (((1 - at) * 255).toInt() shl 24); c.drawRoundRect(d, d, w - d, h - d, h / 2, h / 2, paint); paint.style = android.graphics.Paint.Style.FILL }
            paint.color = if (at > .5f) onPrimary else outline; c.drawCircle(16 * d + at * 20 * d, h / 2, (8 + 4 * at) * d, paint)
        }
    }
    private fun toggle(icon: Int, title: String, text: String, now: Boolean, act: (Boolean) -> Unit): View { val s = M3Switch(title, now, act); return row(icon, title, text, s) { s.toggle() } }
    private fun button(s: String, filled: Boolean, act: () -> Unit) = ui.label(s, 14f, if (filled) onPrimary else onChosen, true).apply { gravity = Gravity.CENTER; setPadding(ui.dp(24), 0, ui.dp(24), 0); minHeight = ui.dp(40); ripple(this, if (filled) primary else chosen, 20); setOnClickListener { act() } }
    private fun state(ok: Boolean, yes: String = "On", no: String = "Off") = ui.label(if (ok) yes else no, 13f, if (ok) good else error, true)

    // ---------- pages ----------

    private fun build() {
        scroll?.let { offsets[shown] = it.scrollY }; shown = tab; tasks?.stop(); tasks = null
        dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        ui = Ui(this, dark, primary)
        val root = ui.col().apply { setBackgroundColor(surface) }
        val head = ui.row().apply { setPadding(ui.dp(16), 0, ui.dp(16), 0) }
        head.addView(ui.label(listOf("DOP", "Devices", "Task manager", "Settings")[tab], 22f, on)); root.addView(head, ui.lp(Ui.MATCH, 64))
        val col = ui.col().apply { setPadding(0, 0, 0, ui.dp(24)) }
        when (tab) { 0 -> status(col); 1 -> devices(col); 2 -> col.addView(TaskManager(this, ui, Palette(on, onVar, container, primary, high, error, 12, false)).also { tasks = it }, ui.lp(Ui.MATCH, Ui.WRAP, l = 16, r = 16)); else -> settings(col) }
        val s = ScrollView(this).apply { addView(col); isVerticalScrollBarEnabled = false }; scroll = s; root.addView(s, ui.lp(Ui.MATCH, 0, 1f)); val y = offsets[tab]; s.post { s.scrollTo(0, y) }
        val nav = ui.row(Gravity.TOP).apply { setBackgroundColor(container); setPadding(0, ui.dp(12), 0, 0) }
        listOf(R.drawable.ic_home to "Home", R.drawable.ic_mouse to "Devices", R.drawable.ic_memory to "Tasks", R.drawable.ic_gear to "Settings").forEachIndexed { i, (ic, n) ->
            val b = ui.col().apply { gravity = Gravity.CENTER_HORIZONTAL; contentDescription = n; isClickable = true; isFocusable = true; setOnClickListener { if (tab != i) { tab = i; build() } } }
            val pill = FrameLayout(this).apply { if (i == tab) background = shape(chosen, 16); addView(ui.icon(ic, if (i == tab) onChosen else onVar), FrameLayout.LayoutParams(ui.dp(24), ui.dp(24), Gravity.CENTER)) }
            b.addView(pill, ui.lp(64, 32)); b.addView(ui.label(n, 12f, if (i == tab) on else onVar, true), ui.lp(Ui.WRAP, Ui.WRAP, t = 4)); nav.addView(b, ui.lp(0, 68, 1f)) }
        root.addView(nav)
        root.setOnApplyWindowInsetsListener { _, i -> val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()); top = b.top; bottom = b.bottom; root.setPadding(b.left, top, b.right, 0); nav.setPadding(0, ui.dp(12), 0, bottom); i }
        root.setPadding(0, top, 0, 0); nav.setPadding(0, ui.dp(12), 0, bottom)
        setContentView(root)
        val bars = 8 or 16 // dark clock and icons on a light page
        window.insetsController?.setSystemBarsAppearance(if (dark) 0 else bars, bars)
    }
    private var shown = 0

    private fun status(col: LinearLayout) {
        val overlay = Settings.canDrawOverlays(this); val st = HelperLink.state(this); val linked = st == HelperLink.State.CONNECTED; val s = DesktopService.session; val v = DesktopService.screen
        val (big, small) = when {
            !p.enabled -> "Desktop is off" to "Turn it on in Settings to use a monitor."
            !overlay || !linked -> "Needs your attention" to "Finish the steps marked below."
            v != null -> "Running on your monitor" to "${v.monitor.name}, ${VirtualScreen.name(v.monitor.mode)}"
            s != null -> "Running on your computer" to "The desktop is open in DOP Viewer."
            else -> "Ready" to "Connect a monitor and the desktop starts by itself."
        }
        val ok = p.enabled && overlay && linked
        val hero = ui.col().apply { background = shape(primaryBox, 16); setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(20)) }
        val h = ui.row(); h.addView(FrameLayout(this).apply { background = shape(primary, 24); addView(ui.icon(if (ok) R.drawable.ic_check else R.drawable.ic_info, onPrimary), FrameLayout.LayoutParams(ui.dp(26), ui.dp(26), Gravity.CENTER)) }, ui.lp(48, 48, r = 16))
        val t = ui.col(); t.addView(ui.label(big, 22f, onPrimaryBox, lines = 2)); t.addView(ui.label(small, 14f, onPrimaryBox, lines = 3), ui.lp(Ui.WRAP, Ui.WRAP, t = 2)); h.addView(t, ui.lp(0, Ui.WRAP, 1f)); hero.addView(h)
        if (v != null) hero.addView(button("Open touchpad", true) { startActivity(Intent(this, ControlActivity::class.java)) }, ui.lp(Ui.WRAP, 40, t = 16))
        col.put(hero)

        col.title("Is everything working?"); val a = card()
        a.addView(row(R.drawable.ic_pc, "Desktop", if (p.enabled) "Starts when a monitor is connected" else "Switched off", state(p.enabled)) { tab = 3; build() })
        a.addView(row(R.drawable.ic_taskview, "Taskbar and menus", if (overlay) "May show over other apps" else "Tap to allow “Show over other apps”", state(overlay, "Works", "Allow")) { overlayPage() })
        a.addView(row(R.drawable.ic_gear, "Window control", when (st) {
            HelperLink.State.NOT_INSTALLED -> "Install Shizuku from Google Play"; HelperLink.State.NOT_RUNNING -> "Start Shizuku with Wireless debugging. Needed after each restart."
            HelperLink.State.NEEDS_PERMISSION -> "Tap to allow DOP to use Shizuku"; HelperLink.State.CONNECTING -> "Connecting to Shizuku…"; HelperLink.State.CONNECTED -> "Connected through Shizuku" }, state(linked, "Works", "Fix")) { shizuku(st) })
        a.addView(row(R.drawable.ic_mouse, "Mouse and keyboard", if (v == null) "Used when a monitor is connected" else if (DesktopService.inputs.isEmpty()) "None connected. Use the touchpad." else DesktopService.inputs.joinToString(), if (v == null) null else state(DesktopService.inputs.isNotEmpty(), "Works", "None")) { tab = 1; build() })
        a.addView(row(R.drawable.ic_bell, "Notifications on the desktop", if (NotifListener.live != null) "Shown in the notification panel" else "Optional", state(NotifListener.live != null)) { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) })
        a.addView(row(R.drawable.ic_drive, "File Explorer", if (Environment.isExternalStorageManager()) "May open your files" else "Optional. Tap to allow access to files", state(Environment.isExternalStorageManager())) { FilesActivity.allowFiles(this) })
        col.put(a)
    }
    private fun overlayPage() = startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", packageName, null)))
    private fun shizuku(st: HelperLink.State) { when (st) {
        HelperLink.State.NOT_INSTALLED -> try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${HelperLink.SHIZUKU}"))) } catch (_: Exception) {}
        HelperLink.State.NEEDS_PERMISSION -> HelperLink.requestPermission()
        else -> packageManager.getLaunchIntentForPackage(HelperLink.SHIZUKU)?.let(::startActivity) } }

    private fun devices(col: LinearLayout) {
        col.title("Monitor"); val m = card(); val v = DesktopService.screen
        if (v != null) { val d = v.monitor; m.addView(row(R.drawable.ic_pc, d.name, "${VirtualScreen.name(d.mode)}\nOffers ${d.supportedModes.size} modes, up to ${d.supportedModes.maxOf { it.physicalWidth }} pixels wide and ${Math.round(d.supportedModes.maxOf { it.refreshRate })} Hz")) }
        else m.addView(row(R.drawable.ic_pc, if (DesktopService.session != null) "Window on a computer" else "No monitor", if (DesktopService.session != null) "Connected through DOP Viewer" else "Connect one with USB-C or a dock"))
        col.put(m)
        col.title("Mouse and keyboard"); val k = card()
        val devs = InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }.filter { it.isExternal && !it.isVirtual && (it.supportsSource(InputDevice.SOURCE_MOUSE) || it.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC || it.supportsSource(InputDevice.SOURCE_TOUCHPAD)) }.distinctBy { it.name }
        devs.forEach { d -> val kind = listOfNotNull("Mouse".takeIf { d.supportsSource(InputDevice.SOURCE_MOUSE) }, "Keyboard".takeIf { d.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC }, "Touchpad".takeIf { d.supportsSource(InputDevice.SOURCE_TOUCHPAD) }).joinToString(" and ")
            val used = d.name in DesktopService.inputs; k.addView(row(if (d.supportsSource(InputDevice.SOURCE_MOUSE)) R.drawable.ic_mouse else R.drawable.ic_gear, d.name, "$kind. ${if (used) "Controls the monitor" else "Controls the phone"}")) }
        if (devs.isEmpty()) k.addView(row(R.drawable.ic_mouse, "Nothing connected", "Connect a mouse or keyboard by USB or Bluetooth"))
        col.put(k)
        col.title("Sound"); val a = card(); val hide = setOf(AudioDeviceInfo.TYPE_TELEPHONY, AudioDeviceInfo.TYPE_REMOTE_SUBMIX, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BUS)
        getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type !in hide }.distinctBy { it.type to it.productName.toString() }.forEach {
            a.addView(row(R.drawable.ic_volume, if (it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) "Phone speaker" else it.productName.toString(), when (it.type) { AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Built in"; AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth"; AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_AUX_LINE -> "Monitor"; AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"; else -> "Connected" })) }
        col.put(a)
        val usb = getSystemService(UsbManager::class.java).deviceList.values
        if (usb.isNotEmpty()) { col.title("USB"); val u = card(); usb.forEach { u.addView(row(R.drawable.ic_net, it.productName ?: "USB device", listOfNotNull(it.manufacturerName, "%04x:%04x".format(it.vendorId, it.productId)).joinToString("  ·  "))) }; col.put(u) }
        col.title("Battery"); val b = card(); val i = registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)); val bm = getSystemService(BatteryManager::class.java)
        val plug = when (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)) { BatteryManager.BATTERY_PLUGGED_AC -> "Charging from the mains"; BatteryManager.BATTERY_PLUGGED_USB -> "Charging over USB"; BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Charging wirelessly"; BatteryManager.BATTERY_PLUGGED_DOCK -> "Charging from the dock"; else -> "Not charging" }
        b.addView(row(R.drawable.ic_battery, "${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%", "$plug, ${(i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f} °C")); col.put(b)
    }

    private fun settings(col: LinearLayout) {
        col.title("Desktop"); val d = card()
        d.addView(toggle(R.drawable.ic_pc, "Desktop", "Starts by itself when a monitor is connected", p.enabled) { p.enabled = it; if (it && Settings.canDrawOverlays(this)) DesktopService.start(this) else if (!it) DesktopService.stop(this); build() })
        d.addView(toggle(R.drawable.ic_mouse, "Touchpad", "Turn the phone into a touchpad when a monitor is connected", p.padAuto) { p.padAuto = it })
        d.addView(toggle(R.drawable.ic_moon, "Dark apps", "The phone and its apps turn dark while the desktop is open", p.darkApps) { p.darkApps = it; DesktopService.session?.darkApps(it) })
        col.put(d)
        col.title("Permissions"); val a = card(); val st = HelperLink.state(this)
        a.addView(row(R.drawable.ic_taskview, "Show over other apps", "Needed for the taskbar and Start", state(Settings.canDrawOverlays(this))) { overlayPage() })
        a.addView(row(R.drawable.ic_gear, "Shizuku", "Needed to control windows and run on a monitor", state(st == HelperLink.State.CONNECTED || st == HelperLink.State.CONNECTING)) { shizuku(st) })
        a.addView(row(R.drawable.ic_drive, "All files access", "For File Explorer and your own wallpapers", state(Environment.isExternalStorageManager())) { FilesActivity.allowFiles(this) })
        a.addView(row(R.drawable.ic_bell, "Read notifications", "For the desktop's notification panel", state(NotifListener.live != null)) { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) })
        a.addView(row(R.drawable.ic_info, "Send notifications", "Shows that DOP is ready", state(getSystemService(NotificationManager::class.java).areNotificationsEnabled())) { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) })
        col.put(a)
        col.title("About"); val b = card()
        b.addView(row(R.drawable.ic_info, "DOP ${packageManager.getPackageInfo(packageName, 0).versionName}", "Display, sound, mouse, shortcuts and looks are in DOP Settings on the desktop (Win + I)")); col.put(b)
    }
}
