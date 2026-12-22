package app.op13.desktop

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.DragEvent
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/** DOP's file explorer. Every window is its own copy of this activity, with any number of tabs. */
@SuppressLint("ClickableViewAccessibility", "SetTextI18n")
class FilesActivity : Activity() {
    enum class Look(val label: String) { XL("Extra large icons"), LARGE("Large icons"), MEDIUM("Medium icons"), SMALL("Small icons"), LIST("List"), DETAILS("Details"), TILES("Tiles"), CONTENT("Content") }

    class Tab(var path: String) {
        val back = ArrayList<String>(); val fwd = ArrayList<String>()
        var all: List<Item> = emptyList(); var shown: List<Item> = emptyList()
        val sel = LinkedHashSet<String>(); var cursor = -1; var anchor = -1
        var query = ""; var error: String? = null; var loading = false; var ticket = 0; var top = 0; var want: String? = null
    }

    private lateinit var ui: Ui
    private lateinit var prefs: Prefs
    private lateinit var root: FrameLayout
    private lateinit var tabsRow: LinearLayout; private lateinit var address: FrameLayout; private lateinit var search: EditText
    private lateinit var side: LinearLayout; private lateinit var info: LinearLayout; private lateinit var head: LinearLayout
    private lateinit var grid: Grid; private lateinit var empty: TextView; private lateinit var pane: LinearLayout; private lateinit var status: TextView
    private lateinit var statusRight: TextView
    private val commands = HashMap<String, View>()
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool()
    private val tabs = ArrayList<Tab>(); private var cur = 0
    private val tab get() = tabs[cur]
    private var watcher: FileObserver? = null
    private var dialog: View? = null; private lateinit var under: LinearLayout
    private var typed = ""; private var typedAt = 0L
    private var wide = true
    private var found: List<Item> = emptyList()
    private var picker: Picker? = null
    private var look: Look get() = Look.entries[prefs.sp.getInt("fx_look", Look.DETAILS.ordinal).coerceIn(0, 7)]
        set(v) { prefs.sp.edit().putInt("fx_look", v.ordinal).apply(); relook() }
    private var sort: String get() = prefs.sp.getString("fx_sort", "name")!!; set(v) { prefs.sp.edit().putString("fx_sort", v).apply() }
    private var desc: Boolean get() = prefs.sp.getBoolean("fx_desc", false); set(v) { prefs.sp.edit().putBoolean("fx_desc", v).apply() }
    private var hiddenFiles: Boolean get() = prefs.sp.getBoolean("fx_hidden", false); set(v) { prefs.sp.edit().putBoolean("fx_hidden", v).apply() }
    private var extensions: Boolean get() = prefs.sp.getBoolean("fx_ext", true); set(v) { prefs.sp.edit().putBoolean("fx_ext", v).apply() }
    private var details: Boolean get() = prefs.sp.getBoolean("fx_pane", false); set(v) { prefs.sp.edit().putBoolean("fx_pane", v).apply() }
    private val rebuilt: () -> Unit = { if (prefs.dark != ui.dark || prefs.accent != ui.custom) { build(); show() } }

    // ---------- life ----------

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Fs.init(this); prefs = Prefs(this)
        window.setDecorFitsSystemWindows(false)
        picker = pending?.takeIf { intent.getBooleanExtra("pick", false) }; pending = null
        val saved = b?.getStringArrayList("tabs")
        (saved ?: listOf(intent.getStringExtra("path") ?: Fs.HOME)).forEach { tabs += Tab(it) }
        cur = (b?.getInt("cur") ?: 0).coerceIn(0, tabs.size - 1)
        windows += this; DesktopService.uiListeners += rebuilt
        build()
        load()
    }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putStringArrayList("tabs", ArrayList(tabs.map { it.path })); o.putInt("cur", cur) }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); i.getStringExtra("path")?.let(::newTab) }
    override fun onResume() { super.onResume(); if (!Environment.isExternalStorageManager()) show() else if (tab.error == NEED) load() }
    override fun onDestroy() {
        windows -= this; DesktopService.uiListeners -= rebuilt; watcher?.stopWatching(); io.shutdown()
        if (isFinishing) picker?.done?.invoke(null)
        super.onDestroy()
    }
    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); build(); show() }
    @Deprecated("Deprecated in Java") override fun onBackPressed() { if (dialog != null) closeDialog() else goBack() }

    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun plain(e: Throwable): String {
        val chain = generateSequence(e) { it.cause }.take(8).toList()
        if (chain.any { it is com.hierynomus.protocol.transport.TransportException || it is java.net.SocketException || it is java.util.concurrent.TimeoutException }) return "The connection to the network location was lost."
        if (chain.any { it.message?.contains("ENOSPC") == true }) return "There is not enough free space."
        return e.message ?: e.javaClass.simpleName
    }

    /** Runs [work] away from the screen and hands the result, or a readable error, back. */
    private fun <T> bg(work: () -> T, fail: (Throwable) -> Unit = { problem(it) }, ok: (T) -> Unit) {
        if (io.isShutdown) return
        io.execute { val r = runCatching(work); main.post { if (!isDestroyed) r.fold(ok, fail) } }
    }

    private fun problem(e: Throwable) {
        if (e is Job.Cancelled) return
        if (e is NeedLogin) { signIn(e.host, e.wrong) { load() }; return }
        ask("Something went wrong", plain(e), listOf("OK" to { true }))
    }

    // ---------- building the window ----------

    private fun tool(res: Int, name: String, keys: String, turn: Float = 0f, act: (View) -> Unit) = FrameLayout(this).apply {
        addView(ui.icon(res).apply { rotation = turn }, FrameLayout.LayoutParams(ui.dp(17), ui.dp(17), Gravity.CENTER))
        contentDescription = name; tooltipText = if (keys.isEmpty()) name else "$name ($keys)"; ui.clickable(this, 5); isFocusable = false; setOnClickListener { act(it) }
    }
    private fun word(text: String, act: (View) -> Unit) = ui.label(text, 13f).apply { setPadding(ui.dp(10), 0, ui.dp(10), 0); gravity = Gravity.CENTER; ui.clickable(this, 5); isFocusable = false; setOnClickListener { act(it) } }
    private fun line(v: Boolean = false) = View(this).apply { setBackgroundColor(ui.line); layoutParams = if (v) ui.lp(1, 22, l = 5, r = 5) else ui.lp(Ui.MATCH, 1) }

    private fun build() {
        ui = Ui(this, prefs.dark, prefs.accent)
        val w = resources.configuration.screenWidthDp; wide = w >= 680
        commands.clear()
        root = FrameLayout(this).apply { setBackgroundColor(ui.page); isFocusable = true; isFocusableInTouchMode = true; defaultFocusHighlightEnabled = false }
        root.setOnApplyWindowInsetsListener { v, i -> val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.captionBar() or WindowInsets.Type.ime()); v.setPadding(s.left, s.top, s.right, s.bottom); i }
        val col = ui.col()

        tabsRow = ui.row(Gravity.BOTTOM).apply { setPadding(ui.dp(8), ui.dp(4), ui.dp(8), 0) }
        col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; setBackgroundColor(ui.strip); addView(tabsRow) }, ui.lp(Ui.MATCH, 38))

        val nav = ui.row().apply { setPadding(ui.dp(8), ui.dp(6), ui.dp(10), ui.dp(6)) }
        nav.addView(tool(R.drawable.ic_back, "Back", "Alt+Left") { goBack() }.also { commands["back"] = it }, ui.lp(34, 32))
        nav.addView(tool(R.drawable.ic_back, "Forward", "Alt+Right", 180f) { goForward() }.also { commands["fwd"] = it }, ui.lp(34, 32))
        nav.addView(tool(R.drawable.ic_back, "Up one level", "Alt+Up", 90f) { goUp() }.also { commands["up"] = it }, ui.lp(34, 32))
        nav.addView(tool(R.drawable.ic_refresh, "Refresh", "F5") { load() }, ui.lp(34, 32, r = 6))
        address = FrameLayout(this).apply { background = ui.round(ui.card, 5, true); setOnClickListener { editAddress() } }
        nav.addView(address, ui.lp(0, 32, 1f, r = 8))
        search = ui.input("Search").apply { setOnEditorActionListener { _, _, _ -> runSearch(text.toString()); true } }
        nav.addView(search, ui.lp(if (w > 560) 200 else 110, 32))
        col.addView(nav)

        val bar = ui.row().apply { setPadding(ui.dp(8), 0, ui.dp(8), 0) }
        bar.addView(word("＋  New  ⌄") { newMenu(it) }.also { commands["new"] = it }, ui.lp(Ui.WRAP, 34)); bar.addView(line(true))
        fun cmd(k: String, res: Int, name: String, keys: String, act: () -> Unit) = bar.addView(tool(res, name, keys) { act() }.also { commands[k] = it }, ui.lp(36, 34, r = 2))
        cmd("cut", R.drawable.ic_cut, "Cut", "Ctrl+X") { copy(true) }
        cmd("copy", R.drawable.ic_copy, "Copy", "Ctrl+C") { copy(false) }
        cmd("paste", R.drawable.ic_paste, "Paste", "Ctrl+V") { paste() }
        cmd("rename", R.drawable.ic_rename, "Rename", "F2") { rename() }
        cmd("share", R.drawable.ic_share, "Share", "") { share() }
        cmd("delete", R.drawable.ic_delete, "Delete", "Delete") { delete(false) }
        bar.addView(line(true))
        bar.addView(word("Sort  ⌄") { sortMenu(it) }, ui.lp(Ui.WRAP, 34)); bar.addView(word("View  ⌄") { viewMenu(it) }, ui.lp(Ui.WRAP, 34))
        bar.addView(word("⋯") { moreMenu(it) }.apply { contentDescription = "See more" }, ui.lp(Ui.WRAP, 34))
        bar.addView(View(this), ui.lp(0, 1, 1f))
        bar.addView(tool(R.drawable.ic_info, "Details pane", "Alt+P") { details = !details; paintPane() }, ui.lp(36, 34))
        col.addView(HorizontalScrollView(this).apply { isFillViewport = true; isHorizontalScrollBarEnabled = false; addView(bar, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP)) }, ui.lp(Ui.MATCH, 38))
        col.addView(line())

        val body = LinearLayout(this)
        side = ui.col().apply { setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(8)) }
        if (wide) { body.addView(ScrollView(this).apply { addView(side) }, ui.lp(196, Ui.MATCH)); body.addView(View(this).apply { setBackgroundColor(ui.line) }, ui.lp(1, Ui.MATCH)) }
        val mid = ui.col()
        info = ui.row().apply { setPadding(ui.dp(14), ui.dp(5), ui.dp(10), ui.dp(5)); setBackgroundColor(ui.strip) }; mid.addView(info, ui.lp(Ui.MATCH, Ui.WRAP))
        head = ui.row().apply { setPadding(ui.dp(14), 0, ui.dp(14), 0) }; mid.addView(head, ui.lp(Ui.MATCH, 28))
        grid = Grid(this); empty = ui.label("", 14f, ui.sub, lines = 5).apply { gravity = Gravity.CENTER; setPadding(ui.dp(30), 0, ui.dp(30), 0) }
        val area = FrameLayout(this); area.addView(grid, FrameLayout.LayoutParams(-1, -1)); area.addView(empty, FrameLayout.LayoutParams(-1, Ui.WRAP, Gravity.CENTER))
        mid.addView(area, ui.lp(Ui.MATCH, 0, 1f))
        body.addView(mid, ui.lp(0, Ui.MATCH, 1f))
        pane = ui.col().apply { setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16)) }
        body.addView(ScrollView(this).apply { addView(pane); setBackgroundColor(ui.strip) }, ui.lp(260, Ui.MATCH))
        col.addView(body, ui.lp(Ui.MATCH, 0, 1f))

        val foot = ui.row().apply { setPadding(ui.dp(14), 0, ui.dp(14), 0); setBackgroundColor(ui.strip) }
        status = ui.label("", 12f, ui.sub); statusRight = ui.label("", 12f, ui.sub)
        foot.addView(status, ui.lp(0, Ui.WRAP, 1f)); foot.addView(statusRight)
        col.addView(foot, ui.lp(Ui.MATCH, 26))
        root.addView(col, FrameLayout.LayoutParams(-1, -1)); under = col
        dialog = null
        setContentView(root)
        window.insetsController?.setSystemBarsAppearance(if (ui.dark) 0 else 8, 8)
        relook(); root.requestFocus()
    }

    // ---------- moving around ----------

    private fun go(p: String, history: Boolean = true) {
        val t = tab
        if (history && t.path != p) { t.back += t.path; t.fwd.clear() }
        t.path = p; t.sel.clear(); t.cursor = -1; t.anchor = -1; t.query = ""; t.top = 0; t.all = emptyList(); t.shown = emptyList()
        search.setText(""); load()
    }
    private fun goBack() { val t = tab; if (t.back.isEmpty()) return; val from = t.path; t.fwd += from; go(t.back.removeAt(t.back.size - 1), false); tab.want = from }
    private fun goForward() { val t = tab; if (t.fwd.isEmpty()) return; t.back += t.path; go(t.fwd.removeAt(t.fwd.size - 1), false) }
    private fun goUp() { val from = tab.path; Fs.parent(from)?.let { go(it); tab.want = from } }
    private fun newTab(p: String = Fs.HOME) { tab.top = grid.firstVisiblePosition; tabs.add(cur + 1, Tab(p)); cur++; search.setText(""); load() }
    private fun closeTab(i: Int) { if (tabs.size == 1) { finishAndRemoveTask(); return }; tabs.removeAt(i); if (cur > i || cur >= tabs.size) cur--; select(cur) }
    private fun select(i: Int) { cur = i; search.setText(tab.query); show(); load() }
    private fun newWindow(p: String) = open(this, p)

    private fun load() {
        val t = tab; val my = ++t.ticket; t.error = null
        if (t.query.isNotEmpty()) { runSearch(t.query); return }
        if (!Environment.isExternalStorageManager() && !Fs.net(t.path) && t.path != Fs.NET) { t.error = NEED; show(); return }
        t.loading = true; show()
        watch(t.path)
        bg({ when (t.path) { Fs.HOME -> home(); Fs.PC -> drives(); Fs.NET -> Net.places.map { Item(it, it, true, 0, 0, note = "Saved location") } + found; else -> Fs.list(t.path) } },
            { e ->
                if (t.ticket != my) return@bg
                t.loading = false; t.all = emptyList(); t.shown = emptyList(); t.error = plain(e); show()
                if (e is NeedLogin) { t.error = "Sign in to see this location."; show(); signIn(e.host, e.wrong) { load() } }
            }) { r -> if (t.ticket == my) { t.loading = false; t.all = r; if (t === tab) { arrange(); show() } } }
    }

    private fun home(): List<Item> {
        val pins = pins().mapNotNull { p -> if (Fs.net(p)) Item(p, Fs.name(p), true, 0, 0, note = p) else Fs.stat(p)?.let { Item(p, Fs.name(p), it.dir, it.size, it.time, note = "Quick access") } }
        val recent = ArrayList<Item>()
        val u = MediaStore.Files.getContentUri("external")
        val q = Bundle().apply {
            putString("android:query-arg-sql-selection", "${MediaStore.Files.FileColumns.MIME_TYPE} IS NOT NULL")
            putStringArray("android:query-arg-sort-columns", arrayOf(MediaStore.Files.FileColumns.DATE_MODIFIED)); putInt("android:query-arg-sort-direction", 1); putInt("android:query-arg-limit", 25)
        }
        contentResolver.query(u, arrayOf(MediaStore.Files.FileColumns.DATA), q, null)?.use { c -> while (c.moveToNext()) c.getString(0)?.let { File(it) }?.takeIf { it.isFile && !it.name.startsWith(".") }?.let { recent += Item(it.path, it.name, false, it.length(), it.lastModified(), note = "Recent  ·  ${Fs.name(it.parent ?: "/")}") } }
        return pins + recent
    }

    private fun drives() = Fs.volumes().map { v -> Item(v.path, v.name, true, 0, 0, note = Fs.space(v.path)?.let { (t, f) -> "${Fs.size(f)} free of ${Fs.size(t)}" }) } +
        Net.places.map { Item(it, "${Fs.name(it)} (${it.removeSuffix("\\" + Fs.name(it))})", true, 0, 0, note = "Network location") }

    private fun watch(p: String) {
        watcher?.stopWatching(); watcher = null
        if (Fs.special(p) || Fs.net(p)) return
        val again = Runnable { if (!isDestroyed && tab.path == p && dialog == null) load() }
        watcher = object : FileObserver(File(p), CREATE or DELETE or MOVED_FROM or MOVED_TO or CLOSE_WRITE) {
            override fun onEvent(e: Int, n: String?) { if (n?.startsWith(".dop-") == true) return; main.removeCallbacks(again); main.postDelayed(again, 500) }
        }.also { it.startWatching() }
    }

    private fun arrange() {
        val t = tab
        var l = t.all.filter { hiddenFiles || !it.hidden }
        if (t.path != Fs.HOME && t.path != Fs.PC || t.query.isNotEmpty()) {
            val by: Comparator<Item> = when (sort) { "date" -> compareBy { it.time }; "size" -> compareBy { it.size }; "type" -> compareBy<Item> { FileArt.type(it) }.thenComparing(NATURAL); else -> NATURAL }
            l = l.sortedWith(if (desc) by.reversed() else by)
            if (t.path != Fs.BIN) l = l.filter { it.dir } + l.filter { !it.dir }
        }
        t.shown = l
        val names = l.mapTo(HashSet()) { it.path }; t.sel.retainAll(names)
        t.want?.let { w -> t.want = null; val i = l.indexOfFirst { it.path.equals(w, true) }; if (i >= 0) { pickOnly(i, false); main.post { grid.setSelection(maxOf(0, i - 3)) } } }
        if (t.cursor >= l.size) t.cursor = l.size - 1
    }

    // ---------- painting ----------

    private fun show() {
        val t = tab
        tabsRow.removeAllViews()
        tabs.forEachIndexed { i, x ->
            val r = ui.row().apply { setPadding(ui.dp(12), 0, ui.dp(4), 0); background = ui.round(if (i == cur) ui.page else 0, 7); setOnClickListener { select(i) } }
            r.addView(ui.label(Fs.name(x.path), 12.5f, if (i == cur) ui.text else ui.sub), ui.lp(0, Ui.WRAP, 1f))
            r.addView(ui.icon(R.drawable.ic_close, ui.sub).apply { setPadding(ui.dp(5), ui.dp(5), ui.dp(5), ui.dp(5)); ui.clickable(this, 4); isFocusable = false; contentDescription = "Close tab"; tooltipText = "Close tab (Ctrl+W)"; setOnClickListener { closeTab(i) } }, ui.lp(24, 24))
            r.setOnGenericMotionListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_BUTTON_PRESS && e.actionButton == MotionEvent.BUTTON_TERTIARY) { closeTab(i); true } else false }
            tabsRow.addView(r, ui.lp(180, 32, r = 2))
        }
        tabsRow.addView(tool(R.drawable.ic_add, "New tab", "Ctrl+T") { newTab() }, ui.lp(32, 30))
        breadcrumbs(); paintSide(); paintInfo(); paintHead()
        grid.stamp()
        empty.text = when { t.error == NEED -> "DOP needs access to your files.\nClick here to allow it."; t.error != null -> t.error; t.loading && t.shown.isEmpty() -> "Loading…"
            t.shown.isEmpty() -> if (t.query.isNotEmpty()) "Nothing found for “${t.query}”" else if (t.path == Fs.NET) "No network locations yet.\nType a path such as \\\\server\\share in the address bar, or use the buttons above." else if (t.path == Fs.BIN) "The Recycle Bin is empty" else "This folder is empty"
            else -> "" }
        empty.visibility = if (empty.text.isEmpty()) View.GONE else View.VISIBLE
        empty.setOnClickListener(if (t.error == NEED) View.OnClickListener { allowFiles(this) } else null); empty.isClickable = t.error == NEED
        val name = Fs.name(t.path); title = name
        setTaskDescription(ActivityManager.TaskDescription.Builder().setLabel(name).setStatusBarColor(ui.strip).build())
        selectionChanged()
    }

    private fun selected(): List<Item> = tab.shown.filter { it.path in tab.sel }
    private fun canWrite() = Fs.real(tab.path) && tab.error == null

    private fun selectionChanged() {
        grid.repaint()
        val t = tab; val s = selected(); val real = s.isNotEmpty() && s.all { Fs.real(it.path) } && t.path != Fs.BIN && t.path != Fs.PC
        fun on(k: String, v: Boolean) { commands[k]?.apply { isEnabled = v; alpha = if (v) 1f else .35f } }
        on("back", t.back.isNotEmpty()); on("fwd", t.fwd.isNotEmpty()); on("up", Fs.parent(t.path) != null)
        on("new", canWrite()); on("paste", canWrite() && clip != null)
        listOf("cut", "copy", "rename").forEach { on(it, real) }; on("share", s.isNotEmpty() && s.none { it.dir } && t.path != Fs.BIN); on("delete", real || t.path == Fs.BIN && s.isNotEmpty())
        status.text = "${t.shown.size} item${if (t.shown.size == 1) "" else "s"}" + if (s.isEmpty()) "" else "     ${s.size} selected" + s.filter { !it.dir }.sumOf { it.size }.let { if (it > 0) "  ${Fs.size(it)}" else "" }
        paintPane()
    }

    private fun paintInfo() {
        info.removeAllViews()
        fun text(s: String) = info.addView(ui.label(s, 12.5f, ui.sub, lines = 2), ui.lp(0, Ui.WRAP, 1f))
        fun b(s: String, primary: Boolean = false, act: () -> Unit) = info.addView(ui.button(s, primary, act), ui.lp(Ui.WRAP, 30, l = 6))
        val p = picker
        when {
            p != null -> { text(if (p.folder) "Choose a folder with pictures" else "Choose a picture"); b("Cancel") { finishAndRemoveTask() }
                b(if (p.folder) "Use this folder" else "Use this picture", true) { if (p.folder) picked(tab.path) else selected().firstOrNull { FileArt.image(it) }?.let { picked(it.path) } ?: say("Select a picture first") } }
            tab.query.isNotEmpty() -> { text("Results for “${tab.query}” in ${Fs.name(tab.path)}"); b("Close search") { tab.query = ""; search.setText(""); load(); root.requestFocus() } }
            tab.path == Fs.BIN -> { text("Deleted files stay here until you empty the bin"); b("Restore selected") { restore() }; b("Empty Recycle Bin") { emptyBin() } }
            tab.path == Fs.NET -> { text("Shared folders on Windows PCs, Macs and NAS drives"); b("Add a network location") { addPlace() }; b("Find computers") { findComputers() } }
        }
        info.visibility = if (info.childCount == 0) View.GONE else View.VISIBLE
    }

    private fun picked(p: String) { if (!Fs.real(p)) { say("Open a real folder first"); return }; picker?.done?.invoke(p); picker = null; finishAndRemoveTask() }

    private val cols get() = if (resources.configuration.screenWidthDp - (if (wide) 196 else 0) - (if (details) 260 else 0) > 560) listOf("name" to 0, "date" to 140, "type" to 150, "size" to 86) else if (resources.configuration.screenWidthDp > 420) listOf("name" to 0, "date" to 130, "size" to 80) else listOf("name" to 0)
    private fun paintHead() {
        head.removeAllViews(); head.visibility = if (look == Look.DETAILS) View.VISIBLE else View.GONE
        cols.forEach { (k, w) ->
            val n = when (k) { "name" -> "Name"; "date" -> if (tab.path == Fs.BIN) "Date deleted" else "Date modified"; "type" -> if (tab.path == Fs.BIN) "Original location" else if (Fs.special(tab.path)) "Details" else "Type"; else -> "Size" }
            head.addView(ui.label(n + if (sort == k) (if (desc) "  ⌄" else "  ⌃") else "", 12f, ui.sub).apply {
                gravity = Gravity.CENTER_VERTICAL or if (k == "size") Gravity.END else Gravity.START; setPadding(ui.dp(if (k == "name") 26 else 6), 0, ui.dp(6), 0); ui.clickable(this, 0); isFocusable = false; setOnClickListener { sortBy(k) }
            }, ui.lp(w, Ui.MATCH, if (w == 0) 1f else 0f))
        }
    }
    private fun sortBy(k: String) { if (sort == k) desc = !desc else { sort = k; desc = k == "date" }; arrange(); show() }

    private fun pins(): List<String> = prefs.list("fx_pins") ?: listOf("Download", "Documents", "Pictures", "DCIM", "Music", "Movies").map { "${Fs.root}/$it" }.filter { File(it).isDirectory }
    private fun togglePin(p: String) { val l = pins(); prefs.save("fx_pins", if (p in l) l - p else l + p); windows.forEach { it.show(); if (it.tab.path == Fs.HOME) it.load() } }

    private fun paintSide() {
        if (!wide) return
        side.removeAllViews()
        fun entry(p: String, res: Int?, name: String) {
            val r = ui.row().apply { setPadding(ui.dp(10), 0, ui.dp(6), 0); contentDescription = name }
            r.addView(if (res != null) ui.icon(res, ui.accent) else ImageView(this).apply { setImageDrawable(FileArt.icon(Item(p, name, true, 0, 0))) }, ui.lp(18, 18, r = 10))
            r.addView(ui.label(name, 13f), ui.lp(0, Ui.WRAP, 1f))
            ui.clickable(r, 5, if (tab.path == p) ui.line else 0); r.isFocusable = false; r.setOnClickListener { go(p) }
            ui.onContext(r) { x, y -> popup(x, y, listOfNotNull(M("Open in new tab") { newTab(p) }, M("Open in new window") { newWindow(p) }, if (p in pins()) M("Unpin from Quick access") { togglePin(p) } else null,
                if (p in Net.places) M("Remove this location") { Net.removePlace(p); show(); load() } else null, if (p == Fs.BIN) M("Empty Recycle Bin") { emptyBin() } else null)) }
            if (Fs.real(p) || p == Fs.BIN) r.setOnDragListener { v, e -> dropOn(v, e, p) }
            side.addView(r, ui.lp(Ui.MATCH, 32))
        }
        fun gap() = side.addView(View(this).apply { setBackgroundColor(ui.line) }, ui.lp(Ui.MATCH, 1, l = 8, t = 6, r = 8, b = 6))
        entry(Fs.HOME, R.drawable.ic_home, "Home"); gap()
        pins().forEach { entry(it, null, Fs.name(it)) }; gap()
        entry(Fs.PC, R.drawable.ic_pc, "This PC"); Fs.volumes().forEach { entry(it.path, null, it.name) }
        entry(Fs.NET, R.drawable.ic_net, "Network"); Net.places.forEach { entry(it, null, it.trimStart('\\')) }; gap()
        entry(Fs.BIN, R.drawable.ic_delete, "Recycle Bin")
    }

    private fun paintPane() {
        (pane.parent as View).visibility = if (details && wide) View.VISIBLE else View.GONE
        if (!details || !wide) return
        pane.removeAllViews()
        val s = selected(); val i = s.singleOrNull()
        if (i == null) { pane.addView(ui.label(if (s.isEmpty()) Fs.name(tab.path) else "${s.size} items selected", 15f, bold = true, lines = 3)); pane.addView(ui.label(if (s.isEmpty()) "${tab.shown.size} items\n\nSelect a file to see its details." else Fs.size(s.sumOf { it.size }), 13f, ui.sub, lines = 5), ui.lp(Ui.MATCH, Ui.WRAP, t = 8)); return }
        pane.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; FileArt.into(this, i, 400) }, ui.lp(Ui.MATCH, 170, b = 14))
        pane.addView(ui.label(i.name, 15f, bold = true, lines = 4), ui.lp(Ui.MATCH, Ui.WRAP, b = 10))
        listOf("Type" to FileArt.type(i), "Size" to if (i.dir) "" else Fs.size(i.size), "Modified" to date(i.time), "Location" to (Fs.parent(i.path) ?: "")).filter { it.second.isNotEmpty() }.forEach { (a, b) ->
            pane.addView(ui.label(a, 11.5f, ui.sub)); pane.addView(ui.label(b, 13f, lines = 4), ui.lp(Ui.MATCH, Ui.WRAP, b = 8)) }
        pane.addView(ui.button("Properties") { properties() }, ui.lp(Ui.MATCH, 32, t = 6))
    }

    private val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
    private fun date(t: Long) = if (t <= 0) "" else fmt.format(Date(t))

    // ---------- address bar ----------

    private fun breadcrumbs() {
        address.removeAllViews()
        val r = ui.row().apply { setPadding(ui.dp(6), 0, ui.dp(24), 0) }
        val chain = ArrayList<String>(); var p: String? = tab.path
        while (p != null) { chain.add(0, p); p = Fs.parent(p) }
        chain.forEachIndexed { i, c ->
            if (i > 0) r.addView(ui.label("›", 14f, ui.sub), ui.lp(Ui.WRAP, Ui.WRAP, l = 2, r = 2))
            r.addView(ui.label(Fs.name(c), 13f).apply { setPadding(ui.dp(7), 0, ui.dp(7), 0); gravity = Gravity.CENTER; ui.clickable(this, 4); isFocusable = false; setOnClickListener { if (i == chain.size - 1) editAddress() else go(c) }
                if (Fs.real(c)) setOnDragListener { v, e -> dropOn(v, e, c) } }, ui.lp(Ui.WRAP, 26))
        }
        val s = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(r); setOnClickListener { editAddress() } }
        address.addView(s, FrameLayout.LayoutParams(Ui.WRAP, -1)); s.post { s.fullScroll(View.FOCUS_RIGHT) }
    }

    private fun editAddress() {
        address.removeAllViews()
        val e = ui.input("Type a path, such as \\\\server\\share").apply { background = null; setText(when (tab.path) { Fs.HOME -> "Home"; Fs.PC -> "This PC"; Fs.NET -> "Network"; Fs.BIN -> "Recycle Bin"; else -> tab.path }); selectAll() }
        e.setOnEditorActionListener { _, _, k -> if (k == null || k.action == KeyEvent.ACTION_DOWN) { val t = e.text.toString(); breadcrumbs(); root.requestFocus(); goTo(t) }; true }
        e.setOnFocusChangeListener { _, has -> if (!has) main.post { if (address.getChildAt(0) === e) breadcrumbs() } }
        address.addView(e, FrameLayout.LayoutParams(-1, -1)); e.requestFocus()
    }

    /** Understands phone paths, Windows network paths, smb:// addresses and the names of special places. */
    private fun goTo(raw: String) {
        val s = raw.trim().trim('"')
        when (s.lowercase()) { "" -> return; "home" -> return go(Fs.HOME); "this pc", "computer" -> return go(Fs.PC); "network" -> return go(Fs.NET); "recycle bin", "bin" -> return go(Fs.BIN)
            "downloads" -> return go("${Fs.root}/Download"); "documents", "pictures", "music", "movies", "dcim" -> return go("${Fs.root}/${s.lowercase().let { if (it == "dcim") "DCIM" else it.replaceFirstChar(Char::uppercase) }}") }
        val p = when {
            s.startsWith("smb://", true) -> "\\\\" + Uri.decode(s.substring(6)).substringAfter('@').trimEnd('/').replace('/', '\\')
            s.startsWith("\\\\") || s.startsWith("//") -> "\\\\" + s.trim('/', '\\').replace('/', '\\')
            s.startsWith("/") -> File(s).canonicalPath.let { if (it == "/storage/emulated") Fs.root else it } // /sdcard is another name for the internal storage
            else -> if (Fs.real(tab.path)) Fs.child(tab.path, s.replace('/', if (Fs.net(tab.path)) '\\' else '/')) else "${Fs.root}/$s"
        }
        if (Fs.net(p)) { if (Net.parts(p).isEmpty()) go(Fs.NET) else go(p); return }
        bg({ Fs.stat(p) }) { i -> if (i == null) ask("Can't find that", "“$s” doesn't exist. Check the spelling and try again.", listOf("OK" to { true })) else if (i.dir) go(p) else { go(Fs.parent(p)!!); tab.want = p; launch(i) } }
    }

    // ---------- search ----------

    private fun runSearch(q: String) {
        val t = tab; t.query = q.trim(); t.sel.clear()
        if (t.query.isEmpty()) { load(); return }
        val my = ++t.ticket; val from = when (t.path) { Fs.HOME, Fs.PC -> Fs.root; Fs.NET -> return; else -> t.path }
        val rx = if ('*' in t.query || '?' in t.query) Regex(t.query.map { if (it == '*') ".*" else if (it == '?') "." else Regex.escape("$it") }.joinToString(""), RegexOption.IGNORE_CASE) else null
        val hits = java.util.Collections.synchronizedList(ArrayList<Item>()); t.all = emptyList(); t.shown = emptyList(); t.loading = true; show(); root.requestFocus()
        fun publish(done: Boolean) = main.post { if (t.ticket == my && !isDestroyed) { t.all = synchronized(hits) { hits.toList() }; t.loading = !done; if (t === tab) { arrange(); show() } } }
        io.execute {
            var last = SystemClock.uptimeMillis(); val queue = ArrayDeque(listOf(from))
            while (queue.isNotEmpty() && t.ticket == my && hits.size < 3000 && !isDestroyed) {
                val l = try { Fs.list(queue.removeFirst()) } catch (_: Exception) { continue }
                l.forEach { if (!it.hidden || hiddenFiles) { if (rx?.matches(it.name) ?: it.name.contains(t.query, true)) hits += it; if (it.dir) queue += it.path } }
                if (hits.isNotEmpty() && SystemClock.uptimeMillis() - last > 700) { last = SystemClock.uptimeMillis(); publish(false) }
            }
            publish(true)
        }
    }

    // ---------- the file area ----------

    private fun relook() {
        val l = look
        grid.numColumns = when (l) { Look.DETAILS, Look.CONTENT -> 1; else -> GridView.AUTO_FIT }
        grid.columnWidth = ui.dp(when (l) { Look.XL -> 230; Look.LARGE -> 150; Look.MEDIUM -> 104; Look.SMALL, Look.LIST -> 220; Look.TILES -> 250; else -> 400 })
        grid.stretchMode = if (l == Look.DETAILS || l == Look.CONTENT) GridView.STRETCH_COLUMN_WIDTH else GridView.NO_STRETCH
        grid.adapter = grid.data; if (tabs.isNotEmpty()) paintHead()
    }

    private inner class Cell(c: Context, val kind: Look) : LinearLayout(c) {
        val pic = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val name = ui.label("", 13f); val extra = ui.label("", 12f, ui.sub); val cells = HashMap<String, TextView>()
        init {
            when (kind) {
                Look.XL, Look.LARGE, Look.MEDIUM -> { orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; val s = if (kind == Look.XL) 180 else if (kind == Look.LARGE) 100 else 56
                    setPadding(ui.dp(6), ui.dp(8), ui.dp(6), ui.dp(6)); addView(pic, ui.lp(Ui.MATCH, s)); name.apply { gravity = Gravity.CENTER; maxLines = 2; minLines = 2; textSize = 12.5f; gravity = Gravity.CENTER_HORIZONTAL }; addView(name, ui.lp(Ui.MATCH, Ui.WRAP, t = 5)) }
                Look.TILES, Look.CONTENT -> { gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(12), ui.dp(7), ui.dp(12), ui.dp(7)); addView(pic, ui.lp(42, 42, r = 12)); val c2 = ui.col(); c2.addView(name); c2.addView(extra); addView(c2, ui.lp(0, Ui.WRAP, 1f)) }
                Look.SMALL, Look.LIST -> { gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(8), 0, ui.dp(8), 0); minimumHeight = ui.dp(28); addView(pic, ui.lp(18, 18, r = 8)); addView(name, ui.lp(0, Ui.WRAP, 1f)) }
                Look.DETAILS -> { gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(14), 0, ui.dp(14), 0); minimumHeight = ui.dp(30); addView(pic, ui.lp(18, 18, r = 8)); addView(name, ui.lp(0, Ui.WRAP, 1f))
                    cols.drop(1).forEach { (k, w) -> val v = ui.label("", 12.5f, ui.sub).apply { setPadding(ui.dp(6), 0, ui.dp(6), 0); gravity = if (k == "size") Gravity.END else Gravity.START }; cells[k] = v; addView(v, ui.lp(w, Ui.WRAP)) } }
            }
        }
        fun bind(i: Item, pos: Int) {
            FileArt.into(pic, i, if (kind == Look.XL) 400 else if (kind == Look.LARGE) 150 else 60)
            name.text = if (extensions || i.dir || i.note != null && Fs.special(tab.path) || i.name.lastIndexOf('.') <= 0) i.name else i.name.substringBeforeLast('.')
            val d = i.note ?: FileArt.type(i)
            extra.text = if (kind == Look.CONTENT) listOf(d, date(i.time), if (i.dir) "" else Fs.size(i.size)).filter { it.isNotEmpty() }.joinToString("   ·   ") else d
            cells["date"]?.text = date(i.time); cells["type"]?.text = if (Fs.special(tab.path)) d else FileArt.type(i); cells["size"]?.text = if (i.dir) "" else Fs.size(i.size)
            contentDescription = i.name; mark(i, pos)
        }
        fun mark(i: Item, pos: Int) {
            val on = i.path in tab.sel
            background = when { grid.drop == pos -> ui.round((ui.accent and 0xFFFFFF) or (0x66 shl 24), 4); on -> ui.round((ui.accent and 0xFFFFFF) or (0x3A shl 24), 4); pos == grid.hover -> ui.round(ui.line, 4); else -> null }
            if (pos == tab.cursor && !on && grid.keys) background = ui.round(0, 4, true)
            pic.alpha = if (i.hidden || clip?.cut == true && clip!!.items.any { it.path == i.path }) .45f else 1f
        }
    }

    inner class Grid(c: Context) : GridView(c) {
        var hover = -1; var drop = -1; var keys = false
        private var downX = 0f; private var downY = 0f; private var downAt = -1; private var later = false; private var band: Rect? = null; private var before: Set<String> = emptySet()
        private var lastAt = -1; private var lastTime = 0L; private var mouse = false; private var pulled = false
        private val paint = Paint()
        val data = object : BaseAdapter() {
            override fun getCount() = if (tabs.isEmpty()) 0 else tab.shown.size
            override fun getItem(p: Int) = tab.shown[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, v: View?, g: ViewGroup): View = ((v as? Cell)?.takeIf { it.kind == look && it.cells.size == (if (look == Look.DETAILS) cols.size - 1 else 0) } ?: Cell(context, look)).also { it.bind(tab.shown[p], p) }
        }
        init {
            selector = android.graphics.drawable.ColorDrawable(0); isFocusable = false; clipToPadding = false; setPadding(0, ui.dp(2), 0, ui.dp(30)); isVerticalScrollBarEnabled = true
            setOnDragListener { _, e -> dropHere(e) }
        }
        fun stamp() = data.notifyDataSetChanged()
        fun repaint() { for (k in 0 until childCount) (getChildAt(k) as? Cell)?.let { val p = firstVisiblePosition + k; tab.shown.getOrNull(p)?.let { i -> it.mark(i, p) } } }

        override fun onHoverEvent(e: MotionEvent): Boolean { val p = if (e.actionMasked == MotionEvent.ACTION_HOVER_EXIT) -1 else pointToPosition(e.x.toInt(), e.y.toInt()); if (p != hover) { hover = p; repaint() }; return true }
        override fun onInterceptHoverEvent(e: MotionEvent) = true
        override fun onInterceptTouchEvent(e: MotionEvent) = true

        override fun onGenericMotionEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) {
                val p = pointToPosition(e.x.toInt(), e.y.toInt())
                when (e.actionButton) {
                    MotionEvent.BUTTON_SECONDARY -> { closeEditors(); if (p >= 0) { if (tab.shown[p].path !in tab.sel) pickOnly(p) } else clearSel(); itemMenu(e.rawX, e.rawY); return true }
                    MotionEvent.BUTTON_TERTIARY -> { if (p >= 0 && tab.shown[p].dir) newTab(tab.shown[p].path); return true }
                    MotionEvent.BUTTON_BACK -> { goBack(); return true }
                    MotionEvent.BUTTON_FORWARD -> { goForward(); return true }
                }
            }
            if (e.actionMasked == MotionEvent.ACTION_SCROLL && e.metaState and KeyEvent.META_CTRL_ON != 0) {
                val n = look.ordinal - if (e.getAxisValue(MotionEvent.AXIS_VSCROLL) > 0) 1 else -1
                look = Look.entries[n.coerceIn(0, 7)]; return true
            }
            return super.onGenericMotionEvent(e)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) mouse = e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE
            if (!mouse) super.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (mouse && e.buttonState and MotionEvent.BUTTON_PRIMARY == 0) return true
                    closeEditors(); keys = false; pulled = false; later = false
                    downX = e.x; downY = e.y
                    downAt = pointToPosition(e.x.toInt(), e.y.toInt())
                    val inGap = look == Look.DETAILS && e.x < ui.dp(12)
                    if (downAt < 0 || inGap) { downAt = -1; if (e.metaState and KeyEvent.META_CTRL_ON == 0) clearSel(); before = tab.sel.toSet(); return true }
                    val now = SystemClock.uptimeMillis(); val twice = downAt == lastAt && now - lastTime < 450; lastAt = downAt; lastTime = now
                    if (twice) { lastAt = -1; downAt = -2; openSelected(); return true }
                    val path = tab.shown[downAt].path
                    when { e.metaState and KeyEvent.META_SHIFT_ON != 0 -> range(downAt); e.metaState and KeyEvent.META_CTRL_ON != 0 -> toggle(downAt); path in tab.sel -> later = true; mouse -> pickOnly(downAt) }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!pulled && kotlin.math.abs(e.x - downX) + kotlin.math.abs(e.y - downY) < ui.dp(6)) return true
                    if (!mouse) { pulled = true; return true }
                    if (downAt >= 0) { if (!pulled) { pulled = true; later = false; if (tab.path != Fs.BIN) startDrag() } }
                    else if (downAt == -1) {
                        pulled = true
                        val b = Rect(minOf(downX, e.x).toInt(), minOf(downY, e.y).toInt(), maxOf(downX, e.x).toInt(), maxOf(downY, e.y).toInt()); band = b
                        tab.sel.clear(); tab.sel += before
                        val r = Rect(); for (k in 0 until childCount) { getChildAt(k).getHitRect(r); if (look == Look.DETAILS) r.left += ui.dp(14); if (Rect.intersects(r, b)) tab.shown.getOrNull(firstVisiblePosition + k)?.let { tab.sel += it.path } }
                        repaint(); invalidate()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (band != null) { band = null; invalidate(); selectionChanged() }
                    if (e.actionMasked == MotionEvent.ACTION_UP && !pulled && downAt >= 0 && (later || !mouse)) pickOnly(downAt)
                }
            }
            return true
        }
        override fun dispatchDraw(c: Canvas) {
            super.dispatchDraw(c)
            band?.let { paint.style = Paint.Style.FILL; paint.color = (ui.accent and 0xFFFFFF) or (0x30 shl 24); c.drawRect(it, paint); paint.style = Paint.Style.STROKE; paint.color = ui.accent; c.drawRect(it, paint) }
        }

        private fun startDrag() {
            val s = selected(); if (s.isEmpty() || s.any { !Fs.real(it.path) }) return
            dragged = s
            val local = s.filter { !it.dir && !Fs.net(it.path) }
            val cd = if (local.size == s.size) ClipData(ClipDescription("files", local.map { FileArt.mime(it.name) }.distinct().toTypedArray()), ClipData.Item(ShareProvider.uri(context, local[0].path))).apply { local.drop(1).forEach { addItem(ClipData.Item(ShareProvider.uri(context, it.path))) } }
            else ClipData.newPlainText("files", "")
            val tag = ui.label(if (s.size == 1) s[0].name else "${s.size} items", 13f).apply { background = ui.round(ui.panel, 6, true); setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8)); measure(0, 0); layout(0, 0, measuredWidth, measuredHeight) }
            startDragAndDrop(cd, DragShadowBuilder(tag), null, View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ)
        }
    }

    // ---------- drag and drop ----------

    private fun accept(e: DragEvent, to: String) {
        val mine = dragged
        if (mine != null) { dragged = null; if (to == Fs.BIN) trash(mine) else transfer(mine, to, !ctrlDown && Fs.volumeOf(mine[0].path) == Fs.volumeOf(to)); return }
        val c = e.clipData ?: return
        val uris = (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri }; if (uris.isEmpty() || to == Fs.BIN) return
        val ok = requestDragAndDropPermissions(e)
        work(Job("Copying from another app"), { job -> uris.forEach { u ->
            job.check()
            var n = "file"; contentResolver.query(u, arrayOf("_display_name"), null, null, null)?.use { if (it.moveToFirst()) n = it.getString(0) ?: n }
            n = n.replace(Regex("[\\\\/:*?\"<>|]"), "_"); job.now = n
            val out = Fs.child(to, Fs.free(to, n)); (contentResolver.openInputStream(u) ?: throw IOException("The app did not hand over the file")).use { a -> Fs.output(out).use { b -> a.copyTo(b) } }; Fs.scan(out)
        }; ok?.release() }) { load() }
    }
    private fun dropOn(v: View, e: DragEvent, to: String): Boolean {
        when (e.action) { DragEvent.ACTION_DRAG_ENTERED -> v.alpha = .55f; DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> v.alpha = 1f; DragEvent.ACTION_DROP -> { v.alpha = 1f; accept(e, to) } }
        return true
    }
    private fun dropHere(e: DragEvent): Boolean {
        fun at(): Int { val p = grid.pointToPosition(e.x.toInt(), e.y.toInt()); return if (p >= 0 && tab.shown[p].dir && tab.shown[p].path !in tab.sel) p else -1 }
        when (e.action) {
            DragEvent.ACTION_DRAG_LOCATION -> { val p = at(); if (p != grid.drop) { grid.drop = p; grid.repaint() } }
            DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> { grid.drop = -1; grid.repaint(); if (e.action == DragEvent.ACTION_DRAG_ENDED) main.postDelayed({ dragged = null }, 300) }
            DragEvent.ACTION_DROP -> { val p = at(); grid.drop = -1; val to = if (p >= 0) tab.shown[p].path else tab.path; if (Fs.real(to)) accept(e, to) }
        }
        return true
    }

    // ---------- selecting ----------

    private fun clearSel() { if (tab.sel.isNotEmpty()) { tab.sel.clear(); selectionChanged() }; tab.cursor = -1 }
    private fun pickOnly(i: Int, paint: Boolean = true) { val t = tab; t.sel.clear(); t.sel += t.shown[i].path; t.cursor = i; t.anchor = i; if (paint) selectionChanged() }
    private fun toggle(i: Int) { val t = tab; val p = t.shown[i].path; if (!t.sel.remove(p)) t.sel += p; t.cursor = i; t.anchor = i; selectionChanged() }
    private fun range(i: Int) { val t = tab; val a = if (t.anchor < 0) 0 else t.anchor; t.sel.clear(); for (k in minOf(a, i)..maxOf(a, i)) t.shown.getOrNull(k)?.let { t.sel += it.path }; t.cursor = i; selectionChanged() }
    private fun step(by: Int, e: KeyEvent) {
        val t = tab; if (t.shown.isEmpty()) return
        val i = if (t.cursor < 0) (if (by > 0) 0 else t.shown.size - 1) else (t.cursor + by).coerceIn(0, t.shown.size - 1)
        grid.keys = true
        if (e.isShiftPressed) range(i) else if (e.isCtrlPressed) { t.cursor = i; grid.repaint() } else pickOnly(i)
        val first = grid.firstVisiblePosition; val last = grid.lastVisiblePosition; val n = grid.numColumns.coerceAtLeast(1)
        if (i < first + n) grid.setSelection(i) else if (i > last - n) grid.setSelection(maxOf(0, i - (last - first) + n))
    }
    private fun closeEditors() { if (currentFocus is EditText) root.requestFocus() }

    // ---------- keyboard ----------

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        ctrlDown = e.isCtrlPressed
        if (dialog != null) { if (e.keyCode == KeyEvent.KEYCODE_ESCAPE) { if (e.action == KeyEvent.ACTION_UP) closeDialog(); return true }; return super.dispatchKeyEvent(e) }
        if (e.action != KeyEvent.ACTION_DOWN) return if (e.keyCode == KeyEvent.KEYCODE_ESCAPE) true else super.dispatchKeyEvent(e)
        val editing = currentFocus as? EditText; val c = e.isCtrlPressed; val s = e.isShiftPressed; val a = e.isAltPressed
        when (e.keyCode) { // work everywhere in the window
            KeyEvent.KEYCODE_ESCAPE -> { if (editing != null) { breadcrumbs(); root.requestFocus() } else if (tab.query.isNotEmpty()) { tab.query = ""; search.setText(""); load() } else clearSel(); return true }
            KeyEvent.KEYCODE_L -> if (c) { editAddress(); return true }
            KeyEvent.KEYCODE_D -> if (a) { editAddress(); return true }
            KeyEvent.KEYCODE_F4 -> if (!a) { editAddress(); return true }
            KeyEvent.KEYCODE_F, KeyEvent.KEYCODE_E -> if (c) { search.requestFocus(); search.selectAll(); return true }
            KeyEvent.KEYCODE_F3 -> { search.requestFocus(); search.selectAll(); return true }
            KeyEvent.KEYCODE_T -> if (c) { newTab(); return true }
            KeyEvent.KEYCODE_W -> if (c) { closeTab(cur); return true }
            KeyEvent.KEYCODE_TAB -> if (c) { select(Math.floorMod(cur + if (s) -1 else 1, tabs.size)); return true }
            KeyEvent.KEYCODE_F5 -> { load(); return true }
            KeyEvent.KEYCODE_P -> if (a) { details = !details; paintPane(); return true }
        }
        if (editing != null) return super.dispatchKeyEvent(e)
        val n = grid.numColumns.coerceAtLeast(1); val page = (grid.lastVisiblePosition - grid.firstVisiblePosition).coerceAtLeast(1)
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> if (a) goUp() else step(-n, e)
            KeyEvent.KEYCODE_DPAD_DOWN -> step(n, e)
            KeyEvent.KEYCODE_DPAD_LEFT -> if (a) goBack() else if (n > 1) step(-1, e)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (a) goForward() else if (n > 1) step(1, e)
            KeyEvent.KEYCODE_MOVE_HOME -> step(-tab.shown.size, e); KeyEvent.KEYCODE_MOVE_END -> step(tab.shown.size, e)
            KeyEvent.KEYCODE_PAGE_UP -> step(-page, e); KeyEvent.KEYCODE_PAGE_DOWN -> step(page, e)
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (a) properties() else if (c) selected().filter { it.dir }.forEach { newTab(it.path) } else openSelected()
            KeyEvent.KEYCODE_DEL -> goBack()
            KeyEvent.KEYCODE_FORWARD_DEL -> delete(s)
            KeyEvent.KEYCODE_F2 -> rename()
            KeyEvent.KEYCODE_MENU -> menuAtSelection()
            KeyEvent.KEYCODE_F10 -> if (s) menuAtSelection()
            KeyEvent.KEYCODE_SPACE -> if (c) { if (tab.cursor >= 0) toggle(tab.cursor) } else type(' ')
            else -> if (c) when (e.keyCode) {
                KeyEvent.KEYCODE_C -> if (s) copyPath() else copy(false)
                KeyEvent.KEYCODE_X -> copy(true); KeyEvent.KEYCODE_V -> paste(); KeyEvent.KEYCODE_D -> delete(false)
                KeyEvent.KEYCODE_A -> { tab.sel.clear(); tab.shown.forEach { tab.sel += it.path }; selectionChanged() }
                KeyEvent.KEYCODE_Z -> undo(); KeyEvent.KEYCODE_Y -> redo(); KeyEvent.KEYCODE_R -> load(); KeyEvent.KEYCODE_H -> { hiddenFiles = !hiddenFiles; arrange(); show() }
                KeyEvent.KEYCODE_N -> if (s) newFolder() else newWindow(tab.path)
                in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> { val k = e.keyCode - KeyEvent.KEYCODE_1; if (s) { if (k < 8) look = Look.entries[k] } else if (k < tabs.size) select(k) }
                else -> return super.dispatchKeyEvent(e)
            } else { val ch = e.unicodeChar; if (ch > 32 && !a) type(ch.toChar()) else return super.dispatchKeyEvent(e) }
        }
        return true
    }

    /** Typing jumps to the next name that starts with it. */
    private fun type(ch: Char) {
        val now = SystemClock.uptimeMillis(); typed = if (now - typedAt > 900) "$ch" else typed + ch; typedAt = now
        val t = tab; val from = if (typed.length == 1) t.cursor + 1 else maxOf(0, t.cursor)
        val i = t.shown.indices.map { (it + from) % t.shown.size }.firstOrNull { t.shown[it].name.startsWith(typed, true) } ?: return
        grid.keys = true; pickOnly(i); grid.setSelection(maxOf(0, i - 2))
    }

    // ---------- actions ----------

    private fun openSelected() {
        val s = selected(); if (s.isEmpty()) return
        if (tab.path == Fs.BIN) { properties(); return }
        if (s.size == 1) { val i = s[0]; if (i.dir) go(i.path) else if (picker != null && picker?.folder == false && FileArt.image(i)) picked(i.path) else launch(i) } else s.filter { !it.dir }.take(10).forEach(::launch)
    }

    /** Files on a network share are copied to the phone first, because other apps can't read shares. */
    private fun local(items: List<Item>, then: (List<String>) -> Unit) {
        if (items.none { Fs.net(it.path) }) { then(items.map { it.path }); return }
        val dir = File(cacheDir, "net").apply { deleteRecursively(); mkdirs() }; var out = emptyList<String>()
        work(Job("Getting files from the network"), { j -> j.transfer(items, dir.path, false); out = items.map { File(dir, it.name).path } }) { then(out) }
    }

    private fun launch(i: Item) {
        when { i.ext == "zip" -> { extract(i); return }; FileArt.text(i) && i.size < 3_000_000 -> { NotepadActivity.open(this, i.path); return } }
        local(listOf(i)) { p ->
            if (Fs.net(i.path)) say("Opened a copy. Changes are not saved back to the network.")
            start(ShareProvider.view(this, p[0]), "No app on this phone can open ${i.name}")
        }
    }
    private fun start(i: Intent, fail: String) {
        val s = DesktopService.session
        try { if (s != null && display?.displayId == s.display.displayId) s.openIntent(this, i) else startActivity(i) } catch (e: Exception) { ask("Can't open it", fail, listOf("OK" to { true })) }
    }
    private fun openWith() = local(selected().filter { !it.dir }.take(1)) { p -> p.firstOrNull()?.let { start(Intent.createChooser(ShareProvider.view(this, it), "Open with"), "No app can open this") } }
    private fun share() { val s = selected().filter { !it.dir }; if (s.isNotEmpty()) local(s) { p -> start(Intent.createChooser(ShareProvider.send(this, p), "Share"), "Nothing to share with") } }

    private fun copy(cut: Boolean) {
        val s = selected().filter { Fs.real(it.path) }; if (s.isEmpty() || tab.path == Fs.BIN || tab.path == Fs.PC) return
        clip = Clip(s, cut); windows.forEach { it.selectionChanged() }
    }
    private fun copyPath() { val s = selected(); if (s.isNotEmpty()) { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("path", s.joinToString("\n") { it.path })) } }
    private fun paste() { val c = clip ?: return; if (!canWrite()) return; if (c.cut) clip = null; transfer(c.items, tab.path, c.cut) }

    private fun transfer(items: List<Item>, to: String, move: Boolean) {
        var done: List<Pair<String, String>> = emptyList()
        work(Job(if (move) "Moving ${count(items)}" else "Copying ${count(items)}"), { done = it.transfer(items, to, move) }) {
            if (done.isNotEmpty()) push(if (move) Undo("move", { done.forEach { (a, b) -> if (Fs.volumeOf(a) == Fs.volumeOf(b)) Fs.rename(b, a) else Fs.stat(b)?.let { i -> Job("").transfer(listOf(i), Fs.parent(a)!!, true) } } }, { done.forEach { (a, _) -> Fs.stat(a)?.let { Job("").transfer(listOf(it), to, true) } } })
                else Undo("copy", { remove(done.map { it.second }) }, { Job("").transfer(items, to, false) }))
            tab.want = done.firstOrNull()?.second?.takeIf { Fs.parent(it) == tab.path }; refreshAll()
        }
    }
    private fun remove(p: List<String>) = p.mapNotNull { Fs.stat(it) }.forEach { if (Bin.covers(it.path)) Bin.put(it) else Fs.delete(it.path) }
    private fun count(l: List<Item>) = if (l.size == 1) l[0].name else "${l.size} items"

    private fun delete(forever: Boolean) {
        val s = selected(); if (s.isEmpty()) return
        if (tab.path == Fs.BIN) { sure("Delete permanently?", "${count(s)} will be deleted for good. This can't be undone.") { work(Job("Deleting"), { j -> s.forEach { j.now = it.name; Bin.erase(it.path, j) } }) { refreshAll() } }; return }
        if (s.any { !Fs.real(it.path) || Fs.volumes().any { v -> v.path == it.path } || Fs.net(it.path) && Net.parts(it.path).size < 3 }) return
        if (!forever && s.all { Bin.covers(it.path) }) { trash(s); return }
        val why = if (forever) "" else if (Fs.net(s[0].path)) " Network locations have no Recycle Bin." else " This drive has no Recycle Bin."
        sure("Delete permanently?", "${count(s)} will be deleted for good.$why This can't be undone.") { work(Job("Deleting ${count(s)}"), { it.delete(s) }) { refreshAll() } }
    }
    private fun trash(s: List<Item>) {
        if (!s.all { Bin.covers(it.path) }) { tab.sel.clear(); tab.sel += s.map { it.path }; delete(true); return }
        var ids: List<String> = emptyList(); var back: List<String> = emptyList()
        work(Job("Deleting ${count(s)}"), { ids = it.recycle(s) }) { push(Undo("delete", { back = ids.map { Bin.restore(it) } }, { ids = back.mapNotNull { Fs.stat(it) }.map { Bin.put(it) } })); refreshAll() }
    }
    private fun restore() { val s = selected().ifEmpty { return }; work(Job("Restoring"), { s.forEach { i -> Bin.restore(i.path) } }) { refreshAll() } }
    private fun emptyBin() = bg({ Bin.list() }) { l -> if (l.isEmpty()) say("The Recycle Bin is already empty") else sure("Empty the Recycle Bin?", "${l.size} item${if (l.size == 1) "" else "s"} will be deleted for good. This can't be undone.") { work(Job("Emptying the Recycle Bin"), { j -> l.forEach { Bin.erase(it.path, j) } }) { refreshAll() } } }

    private fun rename() {
        val s = selected().filter { Fs.real(it.path) }; if (s.isEmpty() || tab.path == Fs.BIN || tab.path == Fs.PC) return
        val first = s[0]
        prompt(if (s.size == 1) "Rename" else "Rename ${s.size} items", first.name, if (first.dir) first.name.length else first.name.lastIndexOf('.').let { if (it > 0) it else first.name.length }) { n ->
            Fs.check(n)
            val done = ArrayList<Pair<String, String>>()
            if (s.size == 1) { if (n != first.name) { val to = Fs.child(Fs.parent(first.path)!!, n); if (Fs.net(to) && !n.equals(first.name, true) && Fs.stat(to) != null) throw IOException("There is already a file or folder called $n"); Fs.rename(first.path, to); done += first.path to to } }
            else { val base = n.substringBeforeLast('.', n); s.forEachIndexed { k, i -> val dir = Fs.parent(i.path)!!; val to = Fs.child(dir, Fs.free(dir, "$base (${k + 1})" + if (i.ext.isEmpty()) "" else "." + i.name.substringAfterLast('.'), i.dir)); Fs.rename(i.path, to); done += i.path to to } }
            main.post { if (done.isNotEmpty()) { push(Undo("rename", { done.reversed().forEach { (a, b) -> Fs.rename(b, a) } }, { done.forEach { (a, b) -> Fs.rename(a, b) } })); tab.want = done[0].second }; refreshAll() }
        }
    }
    private fun newFolder() = create("New folder", "New folder", true)
    private fun create(title: String, name: String, dir: Boolean) {
        if (!canWrite()) return; val at = tab.path
        bg({ Fs.free(at, name, dir) }) { free -> prompt(title, free, if (dir) free.length else free.lastIndexOf('.')) { n ->
            Fs.check(n); val p = Fs.child(at, n); if (Fs.stat(p) != null) throw IOException("There is already a file or folder called $n")
            if (dir) Fs.mkdir(p) else { Fs.output(p).close(); Fs.scan(p) }
            main.post { push(Undo("new", { remove(listOf(p)) }, { if (dir) Fs.mkdir(p) else Fs.output(p).close() })); tab.want = p; refreshAll() }
        } }
    }
    private fun compress() { val s = selected(); if (s.isEmpty() || !canWrite()) return; val at = tab.path
        bg({ Fs.free(at, (if (s.size == 1) s[0].name.let { if (s[0].dir) it else it.substringBeforeLast('.', it) } else Fs.name(at)) + ".zip") }) { n -> val p = Fs.child(at, n); work(Job("Compressing ${count(s)}"), { it.zip(s, p) }) { tab.want = p; refreshAll() } } }
    private fun extract(i: Item) { val at = Fs.parent(i.path) ?: return
        ask("Extract ${i.name}", "The files will go into a new folder next to it.", listOf("Extract" to { bg({ Fs.child(at, Fs.free(at, i.name.substringBeforeLast('.'), true)) }) { f -> work(Job("Extracting ${i.name}"), { it.unzip(i, f) }) { if (tab.path == at) go(f) else refreshAll() } }; true }, "Cancel" to { true })) }

    private fun undo() { val u = undos.removeLastOrNull() ?: return; work(Job("Undoing ${u.name}"), { u.back() }) { redos += u; refreshAll() } }
    private fun redo() { val u = redos.removeLastOrNull() ?: return; work(Job("Redoing ${u.name}"), { u.again() }) { undos += u; refreshAll() } }
    private fun push(u: Undo) { undos += u; if (undos.size > 50) undos.removeAt(0); redos.clear() }
    private fun refreshAll() = windows.toList().forEach { it.load() }

    /** Runs a job; a progress box appears if it takes longer than a moment. */
    private fun work(job: Job, run: (Job) -> Unit, done: () -> Unit) {
        var over = false
        job.ask = { old, new -> val gate = CountDownLatch(1); var r = Job.Answer.CANCEL to true
            main.post { if (isDestroyed) gate.countDown() else conflict(old, new) { r = it; gate.countDown() } }; gate.await(); r }
        val box = ui.col(); val what = ui.label("", 13f, ui.sub, lines = 2); val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; progressTintList = android.content.res.ColorStateList.valueOf(ui.accent) }
        box.addView(what); box.addView(bar, ui.lp(Ui.MATCH, 20, t = 8)); var mine: View? = null
        val tick = object : Runnable { override fun run() {
            if (over || isDestroyed) return
            if (mine == null && dialog == null) mine = dialog(job.title, box, listOf("Cancel" to { job.cancel(); false }))
            what.text = job.now + if (job.total > 0) "\n${Fs.size(job.done)} of ${Fs.size(job.total)}" else ""
            bar.isIndeterminate = job.total <= 0; if (job.total > 0) bar.progress = (job.done * 1000 / job.total).toInt().coerceAtMost(1000)
            main.postDelayed(this, 150)
        } }
        main.postDelayed(tick, 500)
        fun end() { over = true; if (mine != null && dialog === mine) closeDialog() }
        bg({ run(job) }, { e -> end(); refreshAll(); if (job.at > 0 && e is Job.Cancelled) say("Cancelled. ${job.at} file${if (job.at == 1) " was" else "s were"} already finished.") else problem(e) }) { end(); done() }
    }

    private fun conflict(old: Item, new: Item, answer: (Pair<Job.Answer, Boolean>) -> Unit) {
        val box = ui.col(); val all = CheckBox(this).apply { text = "Do this for all conflicts"; setTextColor(ui.text) }
        box.addView(ui.label("There is already a file called “${old.name}” here.\n\nNew:  ${Fs.size(new.size)},  ${date(new.time)}\nExisting:  ${Fs.size(old.size)},  ${date(old.time)}", 13f, lines = 8)); box.addView(all, ui.lp(Ui.MATCH, Ui.WRAP, t = 10))
        var sent = false; val before = dialog
        fun send(a: Job.Answer): Boolean { if (!sent) { sent = true; answer(a to all.isChecked) }; if (before != null) { closeDialog(); root.addView(before, FrameLayout.LayoutParams(-1, -1)); dialog = before; return false }; return true }
        if (before != null) { root.removeView(before); dialog = null }
        dialog("Replace or skip?", box, listOf("Replace" to { send(Job.Answer.REPLACE) }, "Keep both" to { send(Job.Answer.BOTH) }, "Skip" to { send(Job.Answer.SKIP) }), null) { send(Job.Answer.CANCEL) }
    }

    private fun properties() {
        val s = selected().ifEmpty { if (Fs.real(tab.path)) listOf(Item(tab.path, Fs.name(tab.path), true, 0, 0)) else return }
        val box = ui.col(); val sizes = ui.label("Working it out…", 13f, lines = 2); val i = s[0]
        fun row(a: String, v: View) { val r = ui.row(Gravity.TOP); r.addView(ui.label(a, 13f, ui.sub), ui.lp(110, Ui.WRAP)); r.addView(v, ui.lp(0, Ui.WRAP, 1f)); box.addView(r, ui.lp(Ui.MATCH, Ui.WRAP, b = 9)) }
        if (s.size == 1) row("Name", ui.label(i.name, 13f, lines = 3).apply { setTextIsSelectable(true) })
        row("Type", ui.label(if (s.size == 1) FileArt.type(i) else "${s.size} items", 13f))
        row("Location", ui.label(i.note?.takeIf { tab.path == Fs.BIN } ?: Fs.parent(i.path) ?: "", 13f, lines = 4).apply { setTextIsSelectable(true) })
        row("Size", sizes)
        if (s.size == 1 && i.time > 0) row(if (tab.path == Fs.BIN) "Deleted" else "Modified", ui.label(DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.MEDIUM).format(Date(i.time)), 13f, lines = 2))
        if (s.size == 1 && FileArt.image(i) && !Fs.net(i.path)) bg({ android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true; android.graphics.BitmapFactory.decodeFile(i.path, this) } }, {}) { o -> if (o.outWidth > 0) row("Dimensions", ui.label("${o.outWidth} × ${o.outHeight}", 13f)) }
        Fs.space(i.path).takeIf { s.size == 1 && Fs.volumes().any { v -> v.path == i.path } }?.let { (t, f) -> row("Free space", ui.label("${Fs.size(f)} of ${Fs.size(t)}", 13f)) }
        var open = true
        dialog("Properties", box, listOf("OK" to { true }), null) { open = false; true }
        bg({ var b = 0L; var f = 0; var d = 0; fun add(x: Item) { if (!open) return; if (x.dir) { d++; try { Fs.list(x.path).forEach(::add) } catch (_: Exception) {} } else { b += x.size; f++ } }; s.forEach(::add)
            Fs.size(b) + " (%,d bytes)".format(b) + if (d > 0) "\n$f files, ${maxOf(0, d - s.count { it.dir })} folders" else "" }, { sizes.text = plain(it) }) { sizes.text = it }
    }

    // ---------- network ----------

    private fun signIn(host: String, wrong: Boolean, then: () -> Unit) {
        if (dialog != null) return
        val box = ui.col(); val u = ui.input("User name (or DOMAIN\\user)"); val p = ui.input("Password").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val keep = CheckBox(this).apply { text = "Remember me on this phone"; setTextColor(ui.text) }
        box.addView(ui.label(if (wrong) "The user name or password was not accepted." else "Enter the user name and password of an account on $host.", 13f, if (wrong) 0xFFE5534B.toInt() else ui.sub, lines = 3))
        listOf(u, p).forEach { box.addView(it, ui.lp(Ui.MATCH, 36, t = 10)) }; box.addView(keep, ui.lp(Ui.MATCH, Ui.WRAP, t = 8))
        val connect = { if (u.text.isBlank()) false else { val a = u.text.toString().trim(); val b = p.text.toString(); val k = keep.isChecked; bg({ Net.login(host, a, b, k) }) { then() }; true } }
        p.setOnEditorActionListener { _, _, k -> if ((k == null || k.action == KeyEvent.ACTION_DOWN) && connect()) { onClose = null; closeDialog() }; true }
        dialog("Sign in to $host", box, listOf("Connect" to connect, "Cancel" to { true }), u)
    }
    private fun addPlace() = prompt("Add a network location", "\\\\", 2) { raw ->
        val p = "\\\\" + raw.removePrefix("smb:").trim('/', '\\', ' ').replace('/', '\\')
        if (Net.parts(p).isEmpty()) throw IOException("Type a path such as \\\\server\\share")
        Net.addPlace(p); main.post { go(p) }
    }
    private fun findComputers() {
        val hits = java.util.Collections.synchronizedList(ArrayList<String>())
        work(Job("Looking for computers with file sharing"), { Net.scan { hits += it } }) { found = hits.sorted().map { Item("\\\\$it", it, true, 0, 0, note = "Found on this network") }; if (found.isEmpty()) say("No computers with file sharing answered"); load() }
    }

    // ---------- menus ----------

    class M(val text: String, val keys: String = "", val on: Boolean = true, val checked: Boolean = false, val act: () -> Unit)
    private fun popup(x: Float, y: Float, items: List<M?>) {
        val col = ui.col().apply { setPadding(ui.dp(4), ui.dp(5), ui.dp(4), ui.dp(5)); background = ui.round(ui.panel, 8, true) }
        lateinit var win: PopupWindow
        items.forEach { m ->
            if (m == null) { col.addView(View(this).apply { setBackgroundColor(ui.line) }, ui.lp(Ui.MATCH, 1, t = 4, b = 4)); return@forEach }
            val r = ui.row().apply { setPadding(ui.dp(8), 0, ui.dp(12), 0); alpha = if (m.on) 1f else .38f; contentDescription = m.text }
            r.addView(ui.label(if (m.checked) "✓" else "", 12f, ui.accent), ui.lp(20, Ui.WRAP)); r.addView(ui.label(m.text, 13f), ui.lp(0, Ui.WRAP, 1f)); if (m.keys.isNotEmpty()) r.addView(ui.label(m.keys, 12f, ui.sub), ui.lp(Ui.WRAP, Ui.WRAP, l = 18))
            if (m.on) { ui.clickable(r, 5); r.setOnClickListener { win.dismiss(); m.act() } }
            col.addView(r, ui.lp(Ui.MATCH, 31))
        }
        win = PopupWindow(ScrollView(this).apply { addView(col); isVerticalScrollBarEnabled = false }, ui.dp(272), Ui.WRAP, true).apply { elevation = ui.dp(8).toFloat() }
        val at = IntArray(2); root.getLocationOnScreen(at); win.showAtLocation(root, Gravity.TOP or Gravity.START, x.toInt() - at[0], y.toInt() - at[1])
    }
    private fun under(v: View, items: List<M?>) { val at = IntArray(2); v.getLocationOnScreen(at); popup(at[0].toFloat(), at[1] + v.height.toFloat(), items) }

    private fun newItems() = listOf(M("Folder", "Ctrl+Shift+N") { newFolder() }, M("Text document") { create("New text document", "New text document.txt", false) })
    private fun newMenu(v: View) = under(v, newItems())
    private fun sortItems() = listOf("name" to "Name", "date" to "Date modified", "type" to "Type", "size" to "Size").map { (k, n) -> M(n, checked = sort == k) { sort = k; arrange(); show() } } +
        listOf(null, M("Ascending", checked = !desc) { desc = false; arrange(); show() }, M("Descending", checked = desc) { desc = true; arrange(); show() })
    private fun sortMenu(v: View) = under(v, sortItems())
    private fun viewItems() = Look.entries.mapIndexed { i, l -> M(l.label, "Ctrl+Shift+${i + 1}", checked = look == l) { look = l } } +
        listOf(null, M("Details pane", "Alt+P", checked = details) { details = !details; paintPane() }, M("File name extensions", checked = extensions) { extensions = !extensions; grid.stamp() }, M("Hidden items", "Ctrl+H", checked = hiddenFiles) { hiddenFiles = !hiddenFiles; arrange(); show() })
    private fun viewMenu(v: View) = under(v, viewItems())
    private fun moreMenu(v: View) { val s = selected(); under(v, listOf(M("Undo", "Ctrl+Z", undos.isNotEmpty()) { undo() }, M("Redo", "Ctrl+Y", redos.isNotEmpty()) { redo() }, null,
        M("Compress to ZIP file", on = s.isNotEmpty() && canWrite()) { compress() }, M("Extract all", on = s.singleOrNull()?.ext == "zip") { extract(s[0]) }, null, M("Select all", "Ctrl+A") { tab.shown.forEach { tab.sel += it.path }; selectionChanged() },
        M("Select none") { clearSel() }, M("Invert selection") { val n = tab.shown.map { it.path } - tab.sel; tab.sel.clear(); tab.sel += n; selectionChanged() }, null, M("Properties", "Alt+Enter") { properties() }, M("Keyboard shortcuts") { shortcuts() })) }

    private fun menuAtSelection() { val v = if (tab.cursor >= 0) grid.getChildAt(tab.cursor - grid.firstVisiblePosition) else null; val at = IntArray(2); (v ?: grid).getLocationOnScreen(at); itemMenu(at[0] + ui.dp(60).toFloat(), at[1] + ui.dp(20).toFloat()) }
    private fun itemMenu(x: Float, y: Float) {
        val s = selected(); val one = s.singleOrNull(); val w = canWrite()
        if (tab.path == Fs.BIN) { popup(x, y, if (s.isEmpty()) listOf(M("Empty Recycle Bin") { emptyBin() }) else listOf(M("Restore") { restore() }, M("Delete permanently", "Delete") { delete(true) }, null, M("Properties", "Alt+Enter") { properties() })); return }
        if (s.isEmpty()) { popup(x, y, listOf(M("View: ${look.label}") { popup(x, y, viewItems()) }, M("Sort by") { popup(x, y, sortItems()) }, M("Refresh", "F5") { load() }, null, M("Paste", "Ctrl+V", w && clip != null) { paste() }, M("Undo", "Ctrl+Z", undos.isNotEmpty()) { undo() }, null,
            M("New folder", "Ctrl+Shift+N", w) { newFolder() }, M("New text document", on = w) { create("New text document", "New text document.txt", false) }, null, M("Properties", "Alt+Enter", Fs.real(tab.path)) { properties() })); return }
        val real = s.all { Fs.real(it.path) } && tab.path != Fs.PC
        popup(x, y, listOf<M?>(M("Open", "Enter") { openSelected() }) + (if (one?.dir == true) listOf(M("Open in new tab", "Ctrl+Enter") { newTab(one.path) }, M("Open in new window") { newWindow(one.path) }, M(if (one.path in pins()) "Unpin from Quick access" else "Pin to Quick access") { togglePin(one.path) }) else emptyList()) +
            (if (one != null && !one.dir) listOf(M("Open with…") { openWith() }) else emptyList()) + (if (one != null && (tab.query.isNotEmpty() || tab.path == Fs.HOME)) listOf(M("Open file location") { val p = one.path; go(Fs.parent(p) ?: Fs.PC); tab.want = p }) else emptyList()) +
            (if (one != null && FileArt.image(one)) listOf(M("Set as desktop background") { Wall.useImage(this, one.path) { say(it) } }) else emptyList()) + (if (one?.ext == "zip") listOf(M("Extract all…") { extract(one) }) else emptyList()) +
            (if (one != null && one.path in Net.places) listOf(M("Remove this location") { Net.removePlace(one.path); show(); load() }) else emptyList()) + (if (one != null && Fs.net(one.path)) listOf(M("Sign in as someone else") { Net.forget(Net.parts(one.path)[0]); signIn(Net.parts(one.path)[0], false) { load() } }) else emptyList()) +
            listOf(null, M("Cut", "Ctrl+X", real) { copy(true) }, M("Copy", "Ctrl+C", real) { copy(false) }, M("Copy as path", "Ctrl+Shift+C") { copyPath() }, M("Rename", "F2", real) { rename() }, M("Delete", "Delete", real) { delete(false) }, null,
                M("Share…", on = s.none { it.dir }) { share() }, M("Compress to ZIP file", on = w) { compress() }, null, M("Properties", "Alt+Enter") { properties() }))
    }

    private fun shortcuts() = dialog("Keyboard shortcuts", ScrollView(this).apply { addView(ui.label("""Ctrl+C, X, V   Copy, cut, paste
Ctrl+Z, Y   Undo, redo
Delete   Move to Recycle Bin
Shift+Delete   Delete permanently
F2   Rename
Ctrl+A   Select all
Ctrl+Shift+N   New folder
Ctrl+T, Ctrl+W   New tab, close tab
Ctrl+Tab   Next tab
Ctrl+N   New window
Alt+Left, Right, Up   Back, forward, up
Backspace   Back
Ctrl+L, Alt+D, F4   Address bar
Ctrl+F, Ctrl+E, F3   Search
F5   Refresh
Alt+Enter   Properties
Alt+P   Details pane
Ctrl+Shift+1 to 8   Change view
Ctrl+wheel   Bigger or smaller icons
Ctrl+H   Show hidden items
Ctrl+Shift+C   Copy as path
Shift+F10   Menu
Letters   Jump to a name""", 13f, lines = 40).apply { setLineSpacing(0f, 1.25f) }) }, listOf("OK" to { true }))

    // ---------- dialogs ----------

    private var onClose: (() -> Boolean)? = null
    private fun closeDialog() { val d = dialog ?: return; val f = onClose; onClose = null; dialog = null; root.removeView(d); under.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS; root.requestFocus(); f?.invoke() }
    private fun dialog(title: String, body: View, buttons: List<Pair<String, () -> Boolean>>, focus: View? = null, closed: () -> Boolean = { true }): View {
        if (dialog != null) closeDialog()
        val shade = FrameLayout(this).apply { setBackgroundColor(0x66000000); isClickable = true }
        val box = ui.col().apply { background = ui.round(ui.panel, 9, true); setPadding(ui.dp(22), ui.dp(20), ui.dp(22), ui.dp(18)); isClickable = true }
        box.addView(ui.label(title, 17f, bold = true, lines = 2), ui.lp(Ui.MATCH, Ui.WRAP, b = 12)); box.addView(body, ui.lp(Ui.MATCH, Ui.WRAP, if (body is ScrollView) 1f else 0f))
        val row = ui.row(Gravity.END); buttons.forEachIndexed { i, (t, act) -> row.addView(ui.button(t, i == 0) { if (act()) { onClose = null; closeDialog() } }.apply { minWidth = ui.dp(92) }, ui.lp(Ui.WRAP, 34, l = 8)) }
        box.addView(row, ui.lp(Ui.MATCH, Ui.WRAP, t = 18))
        shade.addView(box, FrameLayout.LayoutParams(minOf(ui.dp(440), resources.displayMetrics.widthPixels - ui.dp(32)), Ui.WRAP, Gravity.CENTER).apply { topMargin = ui.dp(12); bottomMargin = ui.dp(12) })
        // The keyboard must stay inside the box: nothing behind it may take the focus, and the root itself neither.
        under.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        root.addView(shade, FrameLayout.LayoutParams(-1, -1)); dialog = shade; onClose = closed
        val first = focus ?: row.getChildAt(0)
        first?.requestFocus(); shade.post { if (dialog === shade && first?.isFocused == false) first.requestFocus() }
        return shade
    }
    private fun ask(title: String, text: String, buttons: List<Pair<String, () -> Boolean>>) { dialog(title, ui.label(text, 13.5f, lines = 12), buttons) }
    private fun sure(title: String, text: String, yes: () -> Unit) = ask(title, text, listOf("Delete" to { main.post { yes() }; true }, "Cancel" to { true }))
    private fun prompt(title: String, value: String, select: Int, ok: (String) -> Unit) {
        val box = ui.col(); val e = ui.input(""); val err = ui.label("", 12.5f, 0xFFE5534B.toInt(), lines = 3)
        box.addView(e, ui.lp(Ui.MATCH, 36)); box.addView(err, ui.lp(Ui.MATCH, Ui.WRAP, t = 6))
        lateinit var me: View
        val go = { val v = e.text.toString().trim(); bg({ ok(v) }, { err.text = plain(it) }) { if (dialog === me) { onClose = null; closeDialog() } }; false }
        e.setOnEditorActionListener { _, _, k -> if (k == null || k.action == KeyEvent.ACTION_DOWN) go(); true }
        me = dialog(title, box, listOf("OK" to go, "Cancel" to { true }), e)
        e.setText(value); e.setSelection(if (value == "\\\\") 2 else 0, select.coerceIn(0, value.length))
    }

    private class Clip(val items: List<Item>, val cut: Boolean)
    private class Undo(val name: String, val back: () -> Unit, val again: () -> Unit)
    class Picker(val folder: Boolean, val done: (String?) -> Unit)

    companion object {
        private const val NEED = "need-access"
        private val windows = ArrayList<FilesActivity>()
        private var clip: Clip? = null; private var dragged: List<Item>? = null; private var ctrlDown = false
        private val undos = ArrayList<Undo>(); private val redos = ArrayList<Undo>()
        private var pending: Picker? = null
        /** Names in the order people expect: 2 before 10, capitals ignored. */
        private val NATURAL = Comparator<Item> { x, y ->
            val a = x.name.lowercase(); val b = y.name.lowercase(); var i = 0; var j = 0
            while (i < a.length && j < b.length) {
                if (a[i].isDigit() && b[j].isDigit()) {
                    var p = i; while (p < a.length && a[p].isDigit()) p++; var q = j; while (q < b.length && b[q].isDigit()) q++
                    val m = a.substring(i, p).trimStart('0'); val n = b.substring(j, q).trimStart('0')
                    if (m.length != n.length) return@Comparator m.length - n.length
                    val c = m.compareTo(n); if (c != 0) return@Comparator c
                    i = p; j = q
                } else { if (a[i] != b[j]) return@Comparator a[i].compareTo(b[j]); i++; j++ }
            }
            (a.length - i) - (b.length - j)
        }

        fun open(c: Context, path: String = Fs.HOME, pick: Picker? = null) {
            pending = pick
            val i = Intent(c, FilesActivity::class.java).putExtra("path", path).putExtra("pick", pick != null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            DesktopService.session?.openIntent(c, i) ?: c.startActivity(i)
        }
        fun allowFiles(c: Context) = c.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", c.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), ActivityOptions.makeBasic().setLaunchDisplayId(0).toBundle())
    }
}

/** A small text editor, so that text files open in a window and save back to where they came from, network shares included. */
@SuppressLint("SetTextI18n")
class NotepadActivity : Activity() {
    private lateinit var edit: EditText; private lateinit var state: TextView; private lateinit var path: String
    private val io = Executors.newSingleThreadExecutor(); private val main = Handler(Looper.getMainLooper()); private var saved = ""; private var ready = false; private var asked = false; private var crlf = false
    private var charset = Charsets.UTF_8

    override fun onCreate(b: Bundle?) {
        super.onCreate(b); Fs.init(this); path = intent.getStringExtra("path") ?: run { finish(); return }
        window.setDecorFitsSystemWindows(false)
        val p = Prefs(this); val ui = Ui(this, p.dark, p.accent)
        val col = ui.col().apply { setBackgroundColor(ui.page); setOnApplyWindowInsetsListener { v, i -> val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.captionBar() or WindowInsets.Type.ime()); v.setPadding(s.left, s.top, s.right, s.bottom); i } }
        val bar = ui.row().apply { setPadding(ui.dp(10), ui.dp(5), ui.dp(10), ui.dp(5)); setBackgroundColor(ui.strip) }
        state = ui.label("Opening…", 12f, ui.sub); bar.addView(ui.button("Save") { save() }.apply { tooltipText = "Save (Ctrl+S)" }); bar.addView(state, ui.lp(0, Ui.WRAP, 1f, l = 12)); col.addView(bar)
        edit = EditText(this).apply { background = null; gravity = Gravity.TOP; setTextColor(ui.text); textSize = 14f; typeface = android.graphics.Typeface.MONOSPACE; isEnabled = false; setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        col.addView(edit, ui.lp(Ui.MATCH, 0, 1f)); setContentView(col); window.insetsController?.setSystemBarsAppearance(if (ui.dark) 0 else 8, 8)
        setTaskDescription(ActivityManager.TaskDescription.Builder().setLabel("${Fs.name(path)} - Notepad").setStatusBarColor(ui.strip).build())
        io.execute {
            val r = runCatching { Fs.input(path).use { it.readBytes() } }
            main.post { r.fold({ d ->
                // A file that is not UTF-8 is kept byte for byte in Latin-1, so saving never garbles it.
                charset = try { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(d)); Charsets.UTF_8 } catch (_: Exception) { Charsets.ISO_8859_1 }
                val t = String(d, charset); crlf = "\r\n" in t; saved = if (crlf) t.replace("\r\n", "\n") else t
                edit.setText(saved); edit.isEnabled = true; ready = true; state.text = path; edit.requestFocus() }, { state.text = "Could not open: ${it.message}" }) }
        }
    }
    private fun save(then: () -> Unit = {}) {
        if (!ready) return; val t = edit.text.toString(); state.text = "Saving…"
        io.execute {
            val r = runCatching {
                if (charset == Charsets.ISO_8859_1 && !Charsets.ISO_8859_1.newEncoder().canEncode(t)) charset = Charsets.UTF_8
                val part = Fs.child(Fs.parent(path)!!, ".dop-${System.nanoTime()}.part")
                try { Fs.output(part).use { it.write((if (crlf) t.replace("\n", "\r\n") else t).toByteArray(charset)) }; Fs.rename(part, path, true) } catch (e: Throwable) { try { Fs.delete(part) } catch (_: Exception) {}; throw e } }
            main.post { r.fold({ saved = t; state.text = "Saved  ·  $path"; then() }, { state.text = "Not saved: ${it.message}" }) }
        }
    }
    private fun leave() { if (ready && edit.text.toString() != saved && !asked) { asked = true; state.text = "Not saved yet. Press Ctrl+S to save, or Ctrl+W again to close without saving." } else finishAndRemoveTask() }
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_S) { if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) save(); return true }
        if (e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_W) { if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) leave(); return true }
        asked = false; return super.dispatchKeyEvent(e)
    }
    @Deprecated("Deprecated in Java") override fun onBackPressed() = leave()
    /** The title bar's close button can't ask first, so unsaved text goes into a copy next to the file. */
    override fun onDestroy() {
        if (ready && !asked && !isChangingConfigurations) { val t = edit.text.toString(); if (t != saved) io.execute { try { val dir = Fs.parent(path)!!; val n = Fs.name(path); val b = n.substringBeforeLast('.', n); val x = if ('.' in n) "." + n.substringAfterLast('.') else ""
            Fs.output(Fs.child(dir, Fs.free(dir, "$b (unsaved)$x"))).use { it.write(t.toByteArray()) } } catch (_: Exception) {} } }
        io.shutdown(); super.onDestroy()
    }
    companion object { fun open(c: Context, p: String) { val i = Intent(c, NotepadActivity::class.java).putExtra("path", p).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK); DesktopService.session?.openIntent(c, i) ?: c.startActivity(i) } }
}
