package app.op13.desktop

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import android.view.Display

/** Waits for a monitor, then runs one [Session] on it until it is unplugged. */
class DesktopService : Service() {
    private lateinit var dm: DisplayManager
    private val main = Handler(Looper.getMainLooper())
    private val check = Runnable { evaluate() }
    private val helperChanged: () -> Unit = {
        if (HelperLink.helper == null && screen != null) endSession()
        if (HelperLink.helper != null && session == null) Session.restoreNight(this)
        schedule(200)
    }

    private val dl = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = schedule(if (dm.getDisplay(id)?.name == DeskHelper.WINDOW_NAME) 0 else 1200)
        override fun onDisplayRemoved(id: Int) { if (session?.display?.displayId == id || screen?.monitor?.displayId == id) endSession(); schedule(500) }
        override fun onDisplayChanged(id: Int) { if (session == null && id != 0) schedule(800) else if (session?.display?.displayId == id) session?.sizeMaybeChanged() else if (screen?.monitor?.displayId == id) screen?.apply() }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("desk", "Desktop", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(1, Notification.Builder(this, "desk").setSmallIcon(R.drawable.ic_taskview)
            .setContentTitle("DOP is ready").setContentText("Connect a monitor to start the desktop")
            .setContentIntent(open).build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        dm = getSystemService(DisplayManager::class.java)
        dm.registerDisplayListener(dl, main)
        val p = Prefs(this); HelperLink.settings = { p.input() }
        HelperLink.start()
        HelperLink.listeners += helperChanged
        schedule(0)
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int { schedule(0); return START_STICKY }

    private fun schedule(ms: Long) { main.removeCallbacks(check); main.postDelayed(check, ms) }

    private fun evaluate() {
        if (!Prefs(this).enabled) { stopSelf(); return }
        if (session != null || screen != null || !Settings.canDrawOverlays(this)) return
        dm.displays.firstOrNull { it.name == DeskHelper.WINDOW_NAME && it.isValid }?.let { begin(it); return }
        val d = monitor(dm) ?: return
        if (HelperLink.helper == null) { if (d.flags and SYSTEM_DECORATIONS != 0) begin(d); return }
        HelperLink.call({ it.canHostApps(d.displayId) }) { hosts ->
            if (hosts == null || session != null || screen != null || !d.isValid) return@call
            if (hosts) begin(d) else cover(d)
        }
    }

    /** The monitor only mirrors the phone, so put a virtual screen on top of the mirror image. */
    private fun cover(d: Display) {
        Log.i("OPDesktop", "display ${d.displayId} is mirror only, using a virtual screen")
        try {
            screen = VirtualScreen(this, d) { id ->
                val v = dm.getDisplay(id)
                if (v == null || screen == null) return@VirtualScreen
                begin(v)
                if (Prefs(this).padAuto) startActivity(Intent(this, ControlActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), ActivityOptions.makeBasic().setLaunchDisplayId(0).toBundle())
            }.also { it.show() }
        } catch (e: Exception) { Log.e("OPDesktop", "could not cover the monitor", e); endSession() }
    }

    private fun begin(d: Display) {
        Log.i("OPDesktop", "starting desktop on display ${d.displayId} ${d.name}")
        awake.acquire()
        if (d.name == DeskHelper.SCREEN_NAME) HelperLink.call({ it.grab(true) }) // the viewer window uses the computer's own mouse and keyboard
        try { session = Session(this, d).also { it.start() } } catch (e: Exception) { Log.e("OPDesktop", "could not start", e); endSession() }
        notifyUi()
        if (d.name == DeskHelper.WINDOW_NAME) PersonalizeActivity.viewerShape(Prefs(this), true)
    }

    /** Nothing else may keep the phone on while the desktop runs, and Android hides the taskbar once it locks. */
    @Suppress("DEPRECATION")
    private val awake by lazy { getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.SCREEN_DIM_WAKE_LOCK, "dop:viewer").apply { setReferenceCounted(false) } }

    private fun endSession() { if (awake.isHeld) awake.release(); val s = session; val v = screen; session = null; screen = null; inputs = emptyList(); s?.stop(); v?.hide(); notifyUi() }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        dm.unregisterDisplayListener(dl)
        HelperLink.listeners -= helperChanged
        endSession()
        super.onDestroy()
    }

    companion object {
        var session: Session? = null
        var screen: VirtualScreen? = null
        var inputs: List<String> = emptyList()
        private const val SYSTEM_DECORATIONS = 1 shl 6
        val uiListeners = LinkedHashSet<() -> Unit>()
        fun notifyUi() = uiListeners.toList().forEach { it() }

        fun monitor(dm: DisplayManager): Display? = dm.displays.firstOrNull {
            it.displayId != 0 && it.isValid && it.name != DeskHelper.SCREEN_NAME && it.name != DeskHelper.WINDOW_NAME && it.name != DeskHelper.PHONE_NAME && (it.flags and Display.FLAG_PRIVATE) == 0 && (it.flags and Display.FLAG_PRESENTATION) != 0
        }

        fun start(c: Context) = c.startForegroundService(Intent(c, DesktopService::class.java))
        fun stop(c: Context) = c.stopService(Intent(c, DesktopService::class.java))
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (Prefs(c).enabled && Settings.canDrawOverlays(c)) DesktopService.start(c)
    }
}

/** Optional: feeds the notification panel once the user allows it in Settings. */
class NotifListener : NotificationListenerService() {
    override fun onListenerConnected() { live = this; DesktopService.session?.notificationsChanged() }
    override fun onListenerDisconnected() { live = null }
    override fun onNotificationPosted(s: StatusBarNotification?) { DesktopService.session?.notificationsChanged() }
    override fun onNotificationRemoved(s: StatusBarNotification?) { DesktopService.session?.notificationsChanged() }

    companion object {
        var live: NotifListener? = null
        fun items(): List<StatusBarNotification> = try {
            live?.activeNotifications?.filter { it.isClearable && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
                ?.sortedByDescending { it.postTime } ?: emptyList()
        } catch (_: Exception) { emptyList() }
    }
}
