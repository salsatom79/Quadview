package de.quadview

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.SharedPreferences
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/**
 * Wechselt die gewählten Apps im Vollbild durch.
 *
 * - Automatischer Wechsel im eingestellten Zeitabstand.
 * - Sobald der Bildschirm berührt wird, stoppt der automatische Wechsel.
 *   Dann wird nur noch per Wischen nach links/rechts über die Wischleiste gewechselt.
 * - Leiste kurz antippen: automatischer Wechsel läuft wieder.
 * - Leiste lange drücken: Rotation beenden und zurück zu Quadview.
 */
class RotationService : Service() {

    companion object {
        const val ACTION_START = "de.quadview.START"
        const val ACTION_STOP = "de.quadview.STOP"
        private const val CHANNEL = "rotation"
        private const val NOTIF_ID = 1

        @Volatile var running = false
            private set

        /** Welche Fenster (0–3) rotieren. Ohne Einstellung: alle. */
        fun rotateSlots(prefs: SharedPreferences): Set<Int> {
            val raw = prefs.getString("rotate_slots", null) ?: return setOf(0, 1, 2, 3)
            return raw.split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it in 0..3 }.toSet()
        }

        /** Darf Quadview sehen, welche App gerade vorne ist? */
        fun hasUsageAccess(ctx: Context): Boolean {
            val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= 29)
                ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), ctx.packageName)
            else @Suppress("DEPRECATION")
                ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), ctx.packageName)
            return mode == AppOpsManager.MODE_ALLOWED
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("quadview", Context.MODE_PRIVATE) }
    private val wm by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }

    private var bar: TextView? = null
    private var apps: List<ComponentName> = emptyList()
    private var current = 0
    private var auto = true
    private var intervalMs = 30_000L
    private var lastOwnLaunch = 0L
    private var barHidden = false

    /** Prüft jede Sekunde, welche App vorne ist, und blendet die Leiste bei fremden Apps aus */
    private val watcher = object : Runnable {
        override fun run() {
            checkForeground()
            handler.postDelayed(this, 1000)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (auto) {
                show(current + 1)
                handler.postDelayed(this, intervalMs)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopRotation(backToQuadview = false)
            return START_NOT_STICKY
        }
        startInForeground()

        // Einstellungen lesen
        intervalMs = prefs.getInt("interval_sec", 30).coerceAtLeast(3) * 1000L
        apps = rotateSlots(prefs).sorted().mapNotNull { i ->
            prefs.getString("slot$i", null)?.let { ComponentName.unflattenFromString(it) }
        }
        if (apps.isEmpty()) {
            Toast.makeText(this, "Keine Apps gewählt", Toast.LENGTH_SHORT).show()
            stopRotation(backToQuadview = false)
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Quadview braucht die Erlaubnis „Über anderen Apps anzeigen“", Toast.LENGTH_LONG).show()
            stopRotation(backToQuadview = true)
            return START_NOT_STICKY
        }

        running = true
        addBar()
        auto = true
        setBarHidden(false)
        handler.removeCallbacks(tick)
        show(0)
        handler.postDelayed(tick, intervalMs)
        handler.removeCallbacks(watcher)
        if (hasUsageAccess(this)) handler.postDelayed(watcher, 1500)
        return START_NOT_STICKY
    }

    // ---------- Apps anzeigen ----------

    private fun show(index: Int) {
        if (apps.isEmpty()) return
        current = ((index % apps.size) + apps.size) % apps.size
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            component = apps[current]
            // App wird nach vorne geholt; läuft sie schon, bleibt ihr Zustand erhalten
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        lastOwnLaunch = System.currentTimeMillis()
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "App ${current + 1} konnte nicht geöffnet werden", Toast.LENGTH_SHORT).show()
        }
        updateBar()
    }

    private fun pauseAuto() {
        if (!auto) return
        auto = false
        handler.removeCallbacks(tick)
        updateBar()
    }

    private fun resumeAuto() {
        auto = true
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, intervalMs)
        updateBar()
    }

    // ---------- Fremde App erkannt? ----------

    private fun checkForeground() {
        // kurz nach einem eigenen Wechsel nicht reagieren
        if (System.currentTimeMillis() - lastOwnLaunch < 2500) return
        val pkg = foregroundPackage() ?: return
        val ours = apps.any { it.packageName == pkg }
        if (!ours && !barHidden) {
            pauseAuto()          // nicht in eine andere App hineinwechseln
            setBarHidden(true)
        } else if (ours && barHidden) {
            setBarHidden(false)  // zurück in einer Rotations-App: Leiste wieder zeigen (Wischmodus)
        }
    }

    private fun foregroundPackage(): String? {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(now - 10_000, now)
        val e = UsageEvents.Event()
        var last: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            @Suppress("DEPRECATION")
            if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) last = e.packageName
        }
        return last
    }

    private fun setBarHidden(hidden: Boolean) {
        barHidden = hidden
        bar?.visibility = if (hidden) View.GONE else View.VISIBLE
        updateBar()
    }

    // ---------- Wischleiste (schwebt über allen Apps) ----------

    private fun addBar() {
        if (bar != null) return
        val view = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(0x66000000)
            }
        }

        val type = if (Build.VERSION.SDK_INT >= 26)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        val lp = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.8).toInt(), dp(44), type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    // meldet jede Berührung außerhalb der Leiste (= in der angezeigten App)
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(56)
        }

        var downX = 0f
        var downTime = 0L
        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                // Berührung irgendwo in der App → automatischen Wechsel anhalten
                MotionEvent.ACTION_OUTSIDE -> if (!barHidden) pauseAuto()
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downTime = System.currentTimeMillis() }
                MotionEvent.ACTION_UP -> {
                    val dx = e.rawX - downX
                    val held = System.currentTimeMillis() - downTime
                    when {
                        abs(dx) > dp(40) -> {
                            pauseAuto()
                            // nach links wischen = nächste App, nach rechts = vorherige
                            show(if (dx < 0) current + 1 else current - 1)
                        }
                        held > 700 -> stopRotation(backToQuadview = true)
                        else -> if (auto) pauseAuto() else resumeAuto()
                    }
                }
            }
            true
        }
        try {
            wm.addView(view, lp)
            bar = view
        } catch (e: Exception) {
            Toast.makeText(this, "Wischleiste konnte nicht angezeigt werden", Toast.LENGTH_LONG).show()
        }
    }

    private fun updateBar() {
        val b = bar ?: return
        val pos = "${current + 1}/${apps.size}"
        b.text = if (auto)
            "▶ Auto $pos · alle ${intervalMs / 1000}s"
        else
            "◀ wischen ▶  $pos · tippen = Auto"
    }

    private fun removeBar() {
        bar?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bar = null
    }

    // ---------- Start / Stopp ----------

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Rotation", NotificationManager.IMPORTANCE_LOW))
        }
        val stop = PendingIntent.getService(
            this, 0, Intent(this, RotationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

        val notif = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
                     else @Suppress("DEPRECATION") Notification.Builder(this))
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Quadview-Rotation läuft")
            .setContentText("Leiste lange drücken oder hier beenden")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Beenden", stop).build())
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun stopRotation(backToQuadview: Boolean) {
        running = false
        handler.removeCallbacks(tick)
        handler.removeCallbacks(watcher)
        // erst Quadview öffnen, solange die Leiste noch sichtbar ist (sonst blockiert Android den Start)
        if (backToQuadview) {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
        removeBar()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Quadview im Taskmanager weggewischt → alles beenden */
    override fun onTaskRemoved(rootIntent: Intent?) {
        stopRotation(backToQuadview = false)
        super.onTaskRemoved(rootIntent)
        // Prozess ganz beenden, damit nichts im Hintergrund weiterläuft
        handler.postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 300)
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(tick)
        handler.removeCallbacks(watcher)
        removeBar()
        super.onDestroy()
    }
}
