package de.quadview

import android.app.Activity
import android.app.ActivityOptions
import android.app.AlertDialog
import android.app.Dialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.net.Uri
import android.Manifest
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * Quadview – 4 gleich große Fenster, jedes mit einem "+" zum Wählen einer App.
 *
 * Android erlaubt nicht, fremde Apps direkt in die eigene App einzubetten.
 * Quadview startet die gewählten Apps deshalb als freie Fenster ("Freeform")
 * und legt jedes genau in sein Viertel des Bildschirms.
 */
class MainActivity : Activity() {

    private data class AppEntry(val label: String, val component: ComponentName, val icon: Drawable)

    private val prefs by lazy { getSharedPreferences("quadview", Context.MODE_PRIVATE) }
    private val tiles = arrayOfNulls<FrameLayout>(4)
    private val tileColors = intArrayOf(0xFF4FC3F7.toInt(), 0xFF81C784.toInt(), 0xFFFFB74D.toInt(), 0xFFE57373.toInt())
    private var allApps: List<AppEntry>? = null
    private lateinit var tileArea: QuadLayout
    private lateinit var layoutButton: Button
    private lateinit var mainButton: TextView
    private lateinit var statusText: TextView
    private lateinit var freeformHint: View

    // Einstellungen
    private val isRotateMode get() = prefs.getString("mode", "rotate") == "rotate"
    /** Feste Aufteilung: 2 oder 4 Apps */
    private val windowCount get() = if (prefs.getString("mode", "rotate") == "windows2") 2 else 4
    private val presetKey get() = if (windowCount == 2) "preset2" else "preset"
    /** Welche Fenster (0–3) mitrotieren; Standard: alle */
    private val rotateSlots: Set<Int> get() = RotationService.rotateSlots(prefs)
    private val intervalSec get() = prefs.getInt("interval_sec", 30)

    /** Ein Layout = 4 Rechtecke als Anteile des Bildschirms (links, oben, rechts, unten von 0 bis 1). */
    private class Preset(val name: String, val rects: List<RectF>, val custom: Boolean = false, val customIndex: Int = -1)

    private val builtInPresets = listOf(
        Preset("Raster 2 × 2", listOf(
            RectF(0f, 0f, .5f, .5f), RectF(.5f, 0f, 1f, .5f),
            RectF(0f, .5f, .5f, 1f), RectF(.5f, .5f, 1f, 1f))),
        Preset("4 Zeilen untereinander", listOf(
            RectF(0f, 0f, 1f, .25f), RectF(0f, .25f, 1f, .5f),
            RectF(0f, .5f, 1f, .75f), RectF(0f, .75f, 1f, 1f))),
        Preset("4 Spalten nebeneinander (quer)", listOf(
            RectF(0f, 0f, .25f, 1f), RectF(.25f, 0f, .5f, 1f),
            RectF(.5f, 0f, .75f, 1f), RectF(.75f, 0f, 1f, 1f))),
        Preset("1 groß oben, 3 klein unten", listOf(
            RectF(0f, 0f, 1f, .6f), RectF(0f, .6f, .333f, 1f),
            RectF(.333f, .6f, .667f, 1f), RectF(.667f, .6f, 1f, 1f))),
        Preset("1 groß links, 3 rechts", listOf(
            RectF(0f, 0f, .6f, 1f), RectF(.6f, 0f, 1f, .333f),
            RectF(.6f, .333f, 1f, .667f), RectF(.6f, .667f, 1f, 1f))),
        Preset("Breit – 2 Mitte – breit", listOf(
            RectF(0f, 0f, 1f, .3f), RectF(0f, .3f, .5f, .7f),
            RectF(.5f, .3f, 1f, .7f), RectF(0f, .7f, 1f, 1f))),
        Preset("2 groß oben, 2 klein unten", listOf(
            RectF(0f, 0f, .5f, .65f), RectF(.5f, 0f, 1f, .65f),
            RectF(0f, .65f, .5f, 1f), RectF(.5f, .65f, 1f, 1f))),
        // ---- Varianten mit 2 Apps ----
        Preset("2 Apps übereinander", listOf(
            RectF(0f, 0f, 1f, .5f), RectF(0f, .5f, 1f, 1f))),
        Preset("2 Apps nebeneinander (quer)", listOf(
            RectF(0f, 0f, .5f, 1f), RectF(.5f, 0f, 1f, 1f))),
        Preset("1 groß oben, 1 klein unten", listOf(
            RectF(0f, 0f, 1f, .65f), RectF(0f, .65f, 1f, 1f))),
    )

    /** Eingebaute Layouts + eigene, gespeicherte Layouts */
    private val presets: List<Preset> get() =
        (builtInPresets + loadCustomPresets()).filter { it.rects.size == windowCount }

    private val currentPreset: Preset get() {
        val all = presets
        return all[prefs.getInt(presetKey, 0).coerceIn(0, all.size - 1)]
    }

    private fun loadCustomPresets(): List<Preset> {
        val arr = try { JSONArray(prefs.getString("custom_layouts", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val r = o.getJSONArray("rects")
            Preset(o.getString("name"), (0 until r.length()).map { k ->
                val a = r.getJSONArray(k)
                RectF(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat(), a.getDouble(3).toFloat())
            }, custom = true, customIndex = i)
        }
    }

    private fun saveCustomPresets(list: List<Preset>) {
        val arr = JSONArray()
        list.forEach { p ->
            val r = JSONArray()
            p.rects.forEach { f -> r.put(JSONArray().put(f.left.toDouble()).put(f.top.toDouble()).put(f.right.toDouble()).put(f.bottom.toDouble())) }
            arr.put(JSONObject().put("name", p.name).put("rects", r))
        }
        prefs.edit().putString("custom_layouts", arr.toString()).apply()
    }

    private fun applyPreset(index: Int) {
        val p = presets[index]
        prefs.edit().putInt(presetKey, index).apply()
        if (!isRotateMode) tileArea.rects = p.rects
        layoutButton.text = "Layout: ${p.name}"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        refreshMode()
    }

    override fun onResume() {
        super.onResume()
        refreshMode()
    }

    /** Oberfläche an den gewählten Modus anpassen */
    private fun refreshMode() {
        val rotate = isRotateMode
        tileArea.rects = if (rotate) builtInPresets[0].rects else currentPreset.rects
        layoutButton.visibility = if (rotate) View.GONE else View.VISIBLE
        layoutButton.text = "Layout: ${currentPreset.name}"
        freeformHint.visibility = if (!rotate && !isFreeformEnabled()) View.VISIBLE else View.GONE
        val active = rotateSlots.count { loadSlot(it) != null }
        statusText.text = when {
            rotate && RotationService.running -> "Rotation läuft · $active Apps · alle ${formatInterval(intervalSec)}"
            rotate -> "Vollbild-Rotation · $active Apps · alle ${formatInterval(intervalSec)}  –  ▶ links zum Starten"
            else -> "Feste Aufteilung · $windowCount Apps  –  ▶ links öffnet alle"
        }
        refreshTiles()
    }

    private fun formatInterval(sec: Int) =
        if (sec >= 60 && sec % 60 == 0) "${sec / 60} min" else "$sec s"


    // ---------- Oberfläche ----------

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun buildUi(): View {
        // Ganz außen: Seitenleiste links + Inhalt rechts
        val outer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        // ---- Seitenleiste am linken Rand ----
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), dp(16), dp(6), dp(16))
            setBackgroundColor(0xFF182028.toInt())
        }
        fun sideButton(symbol: String, desc: String, action: () -> Unit) = TextView(this).apply {
            text = symbol
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rounded(0x33FFFFFF)
            contentDescription = desc
            setOnClickListener { action() }
        }
        mainButton = sideButton("▶", "Starten") { if (isRotateMode) startRotation() else launchAll() }
        side.addView(mainButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        // ⚙ in der Mitte des Bildschirms – gut mit dem Daumen erreichbar
        side.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        side.addView(sideButton("⚙", "Einstellungen") { showSettings() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        side.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        side.addView(View(this), LinearLayout.LayoutParams(dp(48), dp(48))) // Gegengewicht zu ▶, damit ⚙ genau mittig sitzt
        outer.addView(side, LinearLayout.LayoutParams(-2, -1))

        // ---- Inhalt ----
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        root.addView(TextView(this).apply {
            text = "Quadview"
            setTextColor(Color.WHITE)
            textSize = 24f
            setPadding(dp(4), 0, 0, dp(2))
        })
        statusText = TextView(this).apply {
            setTextColor(0xAAFFFFFF.toInt())
            textSize = 13f
            setPadding(dp(4), 0, 0, dp(8))
        }
        root.addView(statusText)

        freeformHint = TextView(this).apply {
            text = "⚠ Freie Fenster sind aus. Ohne sie öffnen sich Apps im Vollbild.\n" +
                    "Tippe hier für die Anleitung."
            setTextColor(0xFFFFE082.toInt())
            textSize = 13f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = rounded(0x33FFB74D)
            setOnClickListener { showFreeformHelp() }
        }
        root.addView(freeformHint, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        // Kachelbereich – Anordnung folgt dem gewählten Layout
        tileArea = QuadLayout(this)
        for (index in 0..3) {
            val tile = FrameLayout(this).apply {
                setOnClickListener { onTileClick(index) }
                setOnLongClickListener { onTileLongClick(index); true }
            }
            tiles[index] = tile
            tileArea.addView(tile)
        }
        tileArea.rects = currentPreset.rects
        root.addView(tileArea, LinearLayout.LayoutParams(-1, 0, 1f))

        // Vorauswahl-Button für das Layout (nur Fenster-Modus)
        layoutButton = Button(this).apply {
            text = "Layout: ${currentPreset.name}"
            setOnClickListener { pickLayout() }
        }
        root.addView(layoutButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        outer.addView(root, LinearLayout.LayoutParams(0, -1, 1f))
        return outer
    }

    private fun rounded(color: Int, stroke: Int? = null) = GradientDrawable().apply {
        cornerRadius = dp(16).toFloat()
        setColor(color)
        if (stroke != null) setStroke(dp(2), stroke)
    }

    private fun refreshTiles() {
        for (i in 0..3) {
            val tile = tiles[i] ?: continue
            tile.removeAllViews()
            val app = loadSlot(i)
            if (app == null) {
                tile.background = rounded(0x22FFFFFF, tileColors[i])
                tile.addView(TextView(this).apply {
                    text = "+"
                    textSize = 64f
                    setTextColor(tileColors[i])
                    gravity = Gravity.CENTER
                }, FrameLayout.LayoutParams(-1, -1))
            } else {
                tile.background = rounded(0x33FFFFFF, tileColors[i])
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                }
                box.addView(ImageView(this).apply { setImageDrawable(app.icon) },
                    LinearLayout.LayoutParams(dp(56), dp(56)))
                box.addView(TextView(this).apply {
                    text = app.label
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setPadding(dp(4), dp(8), dp(4), 0)
                    maxLines = 2
                })
                box.addView(TextView(this).apply {
                    text = "Antippen: öffnen · Halten: ändern"
                    setTextColor(0x99FFFFFF.toInt())
                    textSize = 10f
                    gravity = Gravity.CENTER
                    setPadding(0, dp(4), 0, 0)
                })
                tile.addView(box, FrameLayout.LayoutParams(-1, -1))
            }
            // Im Rotationsmodus: Kacheln, die nicht mitrotieren, abdunkeln
            tile.alpha = if (isRotateMode && i !in rotateSlots) 0.3f else 1f
        }
    }

    // ---------- Bedienung ----------

    private fun onTileClick(index: Int) {
        if (loadSlot(index) == null) pickApp(index) else openSlot(index)
    }

    private fun onTileLongClick(index: Int) {
        if (loadSlot(index) == null) { pickApp(index); return }
        AlertDialog.Builder(this)
            .setTitle("Fenster ${index + 1}")
            .setItems(arrayOf("Andere App wählen", "Fenster leeren")) { _, which ->
                if (which == 0) pickApp(index) else {
                    prefs.edit().remove("slot$index").apply()
                    refreshTiles()
                }
            }
            .show()
    }

    private fun pickApp(index: Int) {
        val apps = installedApps()
        val list = ListView(this)
        list.adapter = object : BaseAdapter() {
            override fun getCount() = apps.size
            override fun getItem(p: Int) = apps[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convertView: View?, parent: ViewGroup?): View {
                val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    addView(ImageView(context), LinearLayout.LayoutParams(dp(36), dp(36)))
                    addView(TextView(context).apply {
                        textSize = 16f
                        setPadding(dp(16), 0, 0, 0)
                    })
                }
                (row.getChildAt(0) as ImageView).setImageDrawable(apps[p].icon)
                (row.getChildAt(1) as TextView).text = apps[p].label
                return row
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("App für Fenster ${index + 1}")
            .setView(list)
            .setNegativeButton("Abbrechen", null)
            .create()
        list.setOnItemClickListener { _, _, pos, _ ->
            val edit = prefs.edit().putString("slot$index", apps[pos].component.flattenToString())
            // neu gewählte App rotiert automatisch mit
            if (prefs.contains("rotate_slots")) {
                edit.putString("rotate_slots", (rotateSlots + index).sorted().joinToString(","))
            }
            edit.apply()
            dialog.dismiss()
            refreshTiles()
            startInBackground(index)
        }
        dialog.show()
    }

    // ---------- Apps finden und speichern ----------

    private fun installedApps(): List<AppEntry> {
        allApps?.let { return it }
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val result = packageManager.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName != packageName }
            .map {
                AppEntry(
                    it.loadLabel(packageManager).toString(),
                    ComponentName(it.activityInfo.packageName, it.activityInfo.name),
                    it.loadIcon(packageManager)
                )
            }
            .sortedBy { it.label.lowercase() }
        allApps = result
        return result
    }

    private fun loadSlot(index: Int): AppEntry? {
        val raw = prefs.getString("slot$index", null) ?: return null
        val cn = ComponentName.unflattenFromString(raw) ?: return null
        return try {
            val info = packageManager.getActivityInfo(cn, 0)
            AppEntry(info.loadLabel(packageManager).toString(), cn, info.loadIcon(packageManager))
        } catch (e: PackageManager.NameNotFoundException) {
            null // App wurde deinstalliert
        }
    }

    // ---------- Starten im passenden Viertel ----------

    private fun quadrantBounds(index: Int): Rect {
        val full: Rect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.maximumWindowMetrics.bounds
        } else {
            val dm = resources.displayMetrics
            Rect(0, 0, dm.widthPixels, dm.heightPixels)
        }
        // Platz für Statusleiste oben und Navigationsleiste unten lassen
        val top = full.top + dp(28)
        val bottom = full.bottom - dp(48)
        val w = full.width()
        val h = bottom - top
        val f = currentPreset.rects[index]
        val gap = dp(2)
        return Rect(
            full.left + (f.left * w).toInt() + gap,
            top + (f.top * h).toInt() + gap,
            full.left + (f.right * w).toInt() - gap,
            top + (f.bottom * h).toInt() - gap
        )
    }

    private fun launchSlot(index: Int) {
        val app = loadSlot(index) ?: return
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            component = app.component
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        }
        val options = ActivityOptions.makeBasic().setLaunchBounds(quadrantBounds(index))
        try {
            startActivity(intent, options.toBundle())
        } catch (e: Exception) {
            Toast.makeText(this, "${app.label} konnte nicht gestartet werden", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Startet die gewählte App, holt Quadview aber gleich wieder nach vorne.
     * Die App läuft dann im Hintergrund, die Auswahlfenster bleiben sichtbar.
     */
    private fun startInBackground(index: Int) {
        val app = loadSlot(index) ?: return
        val wm = applicationContext.getSystemService(WINDOW_SERVICE) as android.view.WindowManager
        // Unsichtbarer 1-Pixel-Anker: erlaubt Quadview, sich aus dem Hintergrund zurückzuholen
        var anchor: View? = null
        if (Settings.canDrawOverlays(this)) {
            try {
                val v = View(applicationContext)
                wm.addView(v, android.view.WindowManager.LayoutParams(
                    1, 1, android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    android.graphics.PixelFormat.TRANSLUCENT))
                anchor = v
            } catch (_: Exception) {}
        }
        try {
            startActivity(Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = app.component
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (e: Exception) {
            Toast.makeText(this, "${app.label} konnte nicht gestartet werden", Toast.LENGTH_SHORT).show()
            anchor?.let { try { wm.removeView(it) } catch (_: Exception) {} }
            return
        }
        val ctx = applicationContext
        window.decorView.postDelayed({
            ctx.startActivity(Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            anchor?.let { try { wm.removeView(it) } catch (_: Exception) {} }
            Toast.makeText(ctx, "${app.label} läuft im Hintergrund", Toast.LENGTH_SHORT).show()
        }, 1200)
    }

    /** Öffnet eine App passend zum Modus: Vollbild (Rotation) oder in ihrem Fensterbereich */
    private fun openSlot(index: Int) {
        if (!isRotateMode) { launchSlot(index); return }
        val app = loadSlot(index) ?: return
        try {
            startActivity(Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = app.component
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            })
        } catch (e: Exception) {
            Toast.makeText(this, "${app.label} konnte nicht gestartet werden", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- Rotation ----------

    private fun startRotation() {
        if (rotateSlots.none { loadSlot(it) != null }) {
            Toast.makeText(this, "Wähle Apps aus und hake sie unter ⚙ zum Rotieren an", Toast.LENGTH_SHORT).show()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("Eine Erlaubnis fehlt")
                .setMessage("Damit Quadview die Apps wechseln und die Wischleiste zeigen kann, " +
                        "braucht es „Über anderen Apps anzeigen“.\n\n" +
                        "Im nächsten Bildschirm Quadview erlauben und dann zurückkommen.")
                .setPositiveButton("Erlauben") { _, _ ->
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")))
                }
                .setNegativeButton("Abbrechen", null)
                .show()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (!RotationService.hasUsageAccess(this) && !prefs.getBoolean("usage_asked", false)) {
            prefs.edit().putBoolean("usage_asked", true).apply()
            AlertDialog.Builder(this)
                .setTitle("Wischleiste automatisch ausblenden?")
                .setMessage("Damit die Wischleiste verschwindet, sobald du eine andere App öffnest, " +
                        "braucht Quadview „Zugriff auf Nutzungsdaten“.\n\n" +
                        "Quadview erlauben, zurückkommen und ▶ erneut tippen.")
                .setPositiveButton("Erlauben") { _, _ ->
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                }
                .setNegativeButton("Ohne starten") { _, _ -> startRotation() }
                .show()
            return
        }
        val intent = Intent(this, RotationService::class.java).setAction(RotationService.ACTION_START)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }

    // ---------- Einstellungen (Popup) ----------

    private fun showSettings() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        fun header(t: String) = TextView(this).apply {
            text = t
            textSize = 15f
            paint.isFakeBoldText = true
            setPadding(0, dp(14), 0, dp(4))
        }

        // Modus
        box.addView(header("Modus"))
        val modeGroup = RadioGroup(this)
        val rbRotate = RadioButton(this).apply { text = "Vollbild – Apps wechseln durch"; id = View.generateViewId() }
        val rbWindows2 = RadioButton(this).apply { text = "Feste Aufteilung – 2 Apps"; id = View.generateViewId() }
        val rbWindows = RadioButton(this).apply { text = "Feste Aufteilung – 4 Apps"; id = View.generateViewId() }
        modeGroup.addView(rbRotate); modeGroup.addView(rbWindows2); modeGroup.addView(rbWindows)
        modeGroup.check(when {
            isRotateMode -> rbRotate.id
            windowCount == 2 -> rbWindows2.id
            else -> rbWindows.id
        })
        box.addView(modeGroup)

        // Welche Apps rotieren
        box.addView(header("Welche Apps rotieren?"))
        val checks = (0..3).map { i ->
            val app = loadSlot(i)
            android.widget.CheckBox(this).apply {
                text = "Fenster ${i + 1}: " + (app?.label ?: "– leer –")
                isEnabled = app != null
                isChecked = app != null && i in rotateSlots
            }.also { box.addView(it) }
        }
        // Zeitraum
        box.addView(header("Wechsel alle"))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val useMinutes = intervalSec >= 60 && intervalSec % 60 == 0
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText((if (useMinutes) intervalSec / 60 else intervalSec).toString())
            gravity = Gravity.CENTER
        }
        row.addView(input, LinearLayout.LayoutParams(dp(80), -2))
        val unitGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbSec = RadioButton(this).apply { text = "Sekunden"; id = View.generateViewId() }
        val rbMin = RadioButton(this).apply { text = "Minuten"; id = View.generateViewId() }
        unitGroup.addView(rbSec); unitGroup.addView(rbMin)
        unitGroup.check(if (useMinutes) rbMin.id else rbSec.id)
        row.addView(unitGroup)
        box.addView(row)

        box.addView(TextView(this).apply {
            text = "Während der Rotation: Bildschirm berühren hält den automatischen Wechsel an. " +
                    "Dann auf der Leiste unten nach links/rechts wischen. " +
                    "Leiste antippen = Auto wieder an, lange drücken = beenden."
            textSize = 12f
            alpha = 0.7f
            setPadding(0, dp(14), 0, 0)
        })

        AlertDialog.Builder(this)
            .setTitle("Einstellungen")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Speichern") { _, _ ->
                val value = input.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 30
                val seconds = (if (unitGroup.checkedRadioButtonId == rbMin.id) value * 60 else value).coerceAtLeast(3)
                prefs.edit()
                    .putString("mode", when (modeGroup.checkedRadioButtonId) {
                        rbRotate.id -> "rotate"
                        rbWindows2.id -> "windows2"
                        else -> "windows"
                    })
                    .putString("rotate_slots", checks.indices.filter { checks[it].isChecked }.joinToString(","))
                    .putInt("interval_sec", seconds)
                    .apply()
                refreshMode()
                // läuft die Rotation schon, gelten die neuen Einstellungen sofort
                if (RotationService.running && isRotateMode) startRotation()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun launchAll() {
        val filled = (0 until windowCount).filter { loadSlot(it) != null }
        if (filled.isEmpty()) {
            Toast.makeText(this, "Tippe zuerst auf ein + und wähle eine App", Toast.LENGTH_SHORT).show()
            return
        }
        // Kurz nacheinander starten, damit Android jedes Fenster sauber platziert
        filled.forEachIndexed { n, slot ->
            window.decorView.postDelayed({ launchSlot(slot) }, n * 700L)
        }
    }

    // ---------- Layout-Vorauswahl ----------

    private fun pickLayout() {
        val all = presets
        val selected = prefs.getInt(presetKey, 0)
        val list = ListView(this)
        // Position 0 = "Eigenes Layout erstellen", danach alle Layouts
        list.adapter = object : BaseAdapter() {
            override fun getCount() = all.size + 1
            override fun getItem(p: Int) = p
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convertView: View?, parent: ViewGroup?): View {
                val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    addView(PresetPreview(context), LinearLayout.LayoutParams(dp(44), dp(72)))
                    addView(TextView(context).apply {
                        textSize = 16f
                        setPadding(dp(16), 0, 0, 0)
                    })
                }
                val preview = row.getChildAt(0) as PresetPreview
                val label = row.getChildAt(1) as TextView
                if (p == 0) {
                    preview.rects = emptyList()
                    preview.plus = true
                    label.text = "Eigenes Layout erstellen…"
                } else {
                    val preset = all[p - 1]
                    preview.plus = false
                    preview.rects = preset.rects
                    label.text = (if (p - 1 == selected) "✓ " else "") + preset.name +
                            (if (preset.custom) "  (eigenes – halten zum Löschen)" else "")
                }
                return row
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Layout wählen ($windowCount Apps)")
            .setView(list)
            .setNegativeButton("Abbrechen", null)
            .create()
        list.setOnItemClickListener { _, _, pos, _ ->
            dialog.dismiss()
            if (pos == 0) openLayoutEditor() else applyPreset(pos - 1)
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            if (pos == 0 || !all[pos - 1].custom) return@setOnItemLongClickListener false
            val target = all[pos - 1]
            AlertDialog.Builder(this)
                .setTitle("„${target.name}“ löschen?")
                .setPositiveButton("Löschen") { _, _ ->
                    saveCustomPresets(loadCustomPresets().filter { it.customIndex != target.customIndex })
                    if (selected >= pos - 1) applyPreset(if (selected == pos - 1) 0 else selected - 1)
                    dialog.dismiss()
                }
                .setNegativeButton("Abbrechen", null)
                .show()
            true
        }
        dialog.show()
    }

    // ---------- Eigenes Layout erstellen ----------

    private fun openLayoutEditor() {
        val dialog = Dialog(this, android.R.style.Theme_Material_NoActionBar)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF101418.toInt())
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val editor = LayoutEditor(this, currentPreset.rects)

        root.addView(TextView(this).apply {
            text = "Fenster wählen, dann mit dem Finger seinen Bereich aufziehen."
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(dp(4), 0, 0, dp(8))
        })

        // Auswahl der Fenster
        val selector = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val selButtons = (0 until editor.count).map { i ->
            TextView(this).apply {
                text = "${i + 1}"
                textSize = 18f
                gravity = Gravity.CENTER
                setTextColor(Color.BLACK)
                setOnClickListener { editor.selected = i }
            }.also {
                selector.addView(it, LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
            }
        }
        fun updateSelector() {
            selButtons.forEachIndexed { i, b ->
                b.background = rounded(tileColors[i], if (i == editor.selected) Color.WHITE else null)
                b.alpha = if (i == editor.selected) 1f else 0.5f
            }
        }
        editor.onSelectionChanged = { updateSelector() }
        updateSelector()
        root.addView(selector)

        root.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(0, dp(10), 0, dp(10)) })

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(Button(this).apply {
            text = "Abbrechen"
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(Button(this).apply {
            text = "Speichern"
            setOnClickListener {
                val input = EditText(this@MainActivity).apply {
                    hint = "Name des Layouts"
                    setText("Mein Layout ${loadCustomPresets().size + 1}")
                    selectAll()
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Layout speichern")
                    .setView(input)
                    .setPositiveButton("Speichern") { _, _ ->
                        val name = input.text.toString().trim().ifEmpty { "Mein Layout" }
                        val customs = loadCustomPresets() + Preset(name, editor.fractions(), custom = true)
                        saveCustomPresets(customs)
                        applyPreset(presets.size - 1)
                        dialog.dismiss()
                    }
                    .setNegativeButton("Abbrechen", null)
                    .show()
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(buttons)

        dialog.setContentView(root)
        dialog.show()
    }

    /** Raster-Editor: Bereich eines Fensters per Finger aufziehen (rastet auf 6 × 8 Feldern ein). */
    private inner class LayoutEditor(ctx: Context, start: List<RectF>) : View(ctx) {
        private val cols = 6
        private val rows = 8
        // Zellen pro Fenster: links, oben, rechts (exklusiv), unten (exklusiv)
        private val cells = start.map { f ->
            Rect(
                Math.round(f.left * cols), Math.round(f.top * rows),
                Math.round(f.right * cols).coerceAtLeast(Math.round(f.left * cols) + 1),
                Math.round(f.bottom * rows).coerceAtLeast(Math.round(f.top * rows) + 1)
            )
        }.toMutableList()
        val count get() = cells.size
        var selected = 0
            set(v) { field = v; onSelectionChanged?.invoke(); invalidate() }
        var onSelectionChanged: (() -> Unit)? = null
        private var startCol = 0
        private var startRow = 0
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textAlign = Paint.Align.CENTER
            textSize = dp(28).toFloat()
            isFakeBoldText = true
        }

        fun fractions() = cells.map {
            RectF(it.left / cols.toFloat(), it.top / rows.toFloat(), it.right / cols.toFloat(), it.bottom / rows.toFloat())
        }

        private fun col(x: Float) = (x / width * cols).toInt().coerceIn(0, cols - 1)
        private fun row(y: Float) = (y / height * rows).toInt().coerceIn(0, rows - 1)

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startCol = col(e.x); startRow = row(e.y)
                    update(e)
                }
                MotionEvent.ACTION_MOVE -> update(e)
                MotionEvent.ACTION_UP -> {
                    update(e)
                    selected = (selected + 1) % count // automatisch zum nächsten Fenster
                }
            }
            return true
        }

        private fun update(e: MotionEvent) {
            val c = col(e.x); val r = row(e.y)
            cells[selected] = Rect(minOf(startCol, c), minOf(startRow, r), maxOf(startCol, c) + 1, maxOf(startRow, r) + 1)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val cw = width / cols.toFloat()
            val ch = height / rows.toFloat()
            // Raster
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f
            paint.color = 0x33FFFFFF
            for (i in 0..cols) canvas.drawLine(i * cw, 0f, i * cw, height.toFloat(), paint)
            for (j in 0..rows) canvas.drawLine(0f, j * ch, width.toFloat(), j * ch, paint)
            // Fenster (das gewählte zuletzt, damit es oben liegt)
            val order = (0 until count).filter { it != selected } + selected
            val g = dp(3).toFloat()
            for (i in order) {
                val c = cells[i]
                val l = c.left * cw + g; val t = c.top * ch + g
                val r = c.right * cw - g; val b = c.bottom * ch - g
                paint.style = Paint.Style.FILL
                paint.color = tileColors[i]
                paint.alpha = if (i == selected) 230 else 140
                canvas.drawRoundRect(l, t, r, b, g * 3, g * 3, paint)
                if (i == selected) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = dp(3).toFloat()
                    paint.color = Color.WHITE
                    canvas.drawRoundRect(l, t, r, b, g * 3, g * 3, paint)
                }
                canvas.drawText("${i + 1}", (l + r) / 2, (t + b) / 2 + textPaint.textSize / 3, textPaint)
            }
        }
    }

    /** Ordnet die 4 Kacheln nach den Anteilen des Layouts an. */
    private inner class QuadLayout(ctx: Context) : ViewGroup(ctx) {
        var rects: List<RectF> = builtInPresets[0].rects
            set(v) {
                field = v
                // Kacheln, die im Layout nicht vorkommen (z. B. bei 2 Apps), ausblenden
                for (i in 0 until childCount) getChildAt(i).visibility = if (i < v.size) View.VISIBLE else View.GONE
                requestLayout()
            }

        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val w = MeasureSpec.getSize(wSpec)
            val h = MeasureSpec.getSize(hSpec)
            val m = dp(5)
            for (i in 0 until minOf(childCount, rects.size)) {
                val r = rects[i]
                val cw = ((r.right - r.left) * w).toInt() - 2 * m
                val ch = ((r.bottom - r.top) * h).toInt() - 2 * m
                getChildAt(i).measure(
                    MeasureSpec.makeMeasureSpec(cw.coerceAtLeast(0), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(ch.coerceAtLeast(0), MeasureSpec.EXACTLY))
            }
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val h = b - t
            val m = dp(5)
            for (i in 0 until minOf(childCount, rects.size)) {
                val f = rects[i]
                getChildAt(i).layout(
                    (f.left * w).toInt() + m, (f.top * h).toInt() + m,
                    (f.right * w).toInt() - m, (f.bottom * h).toInt() - m)
            }
        }
    }

    /** Kleine Vorschau eines Layouts in der Auswahlliste. */
    private inner class PresetPreview(ctx: Context) : View(ctx) {
        var rects: List<RectF> = emptyList()
            set(v) { field = v; invalidate() }
        var plus = false
            set(v) { field = v; invalidate() }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val g = dp(1).toFloat()
            if (plus) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(2).toFloat()
                paint.color = 0xFF4FC3F7.toInt()
                canvas.drawRoundRect(g, g, w - g, h - g, g * 4, g * 4, paint)
                canvas.drawLine(w / 2, h * .3f, w / 2, h * .7f, paint)
                canvas.drawLine(w * .25f, h / 2, w * .75f, h / 2, paint)
                return
            }
            paint.style = Paint.Style.FILL
            rects.forEachIndexed { i, f ->
                paint.color = tileColors[i]
                canvas.drawRoundRect(f.left * w + g, f.top * h + g, f.right * w - g, f.bottom * h - g, g * 2, g * 2, paint)
            }
        }
    }

    // ---------- Freie Fenster prüfen ----------

    private fun isFreeformEnabled(): Boolean {
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)) return true
        return try {
            Settings.Global.getInt(contentResolver, "enable_freeform_support", 0) == 1 ||
                    Settings.Global.getInt(contentResolver, "force_resizable_activities", 0) == 1
        } catch (e: Exception) {
            false
        }
    }

    private fun showFreeformHelp() {
        AlertDialog.Builder(this)
            .setTitle("Freie Fenster einschalten")
            .setMessage(
                "1. Einstellungen → Über das Telefon → 7× auf „Build-Nummer“ tippen.\n\n" +
                "2. Einstellungen → System → Entwickleroptionen.\n\n" +
                "3. Einschalten:\n" +
                "   • „Freiform-Fenster aktivieren“\n" +
                "   • „Größenanpassung aller Aktivitäten erzwingen“\n" +
                "   (je nach Handy auch „Desktop-Modus“)\n\n" +
                "4. Handy neu starten."
            )
            .setPositiveButton("Entwickleroptionen öffnen") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
            .setNegativeButton("Schließen", null)
            .show()
    }
}
