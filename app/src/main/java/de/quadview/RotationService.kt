package de.quadview

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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
    }

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("quadview", Context.MODE_PRIVATE) }
    private val wm by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }

    private var bar: TextView? = null
    private var apps: List<ComponentName> = emptyList()
    private var current = 0
    private var auto = true
    private var intervalMs = 30_000L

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
        val count = prefs.getInt("rotate_count", 4).coerceIn(1, 4)
        intervalMs = prefs.getInt("interval_sec", 30).coerceAtLeast(3) * 1000L
        apps = (0 until count).mapNotNull { i ->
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
        updateBar()
        handler.removeCallbacks(tick)
        show(0)
        handler.postDelayed(tick, intervalMs)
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
                MotionEvent.ACTION_OUTSIDE -> pauseAuto()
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
        // erst Quadview öffnen, solange die Leiste noch sichtbar ist (sonst blockiert Android den Start)
        if (backToQuadview) {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
        removeBar()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(tick)
        removeBar()
        super.onDestroy()
    }
}
