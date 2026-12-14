package app.neokit.handy

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One plain screen: status, radio, pairing code, switches, transport test (readable for a photo), log export. */
class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var test: TextView
    private lateinit var log: TextView
    private lateinit var codeRow: LinearLayout
    private lateinit var radioBtn: Button
    private lateinit var autoInfo: TextView
    private var pingsLeft = 0
    private var dropAt = 0L

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(20), dp(16), dp(24)) }
        setContentView(ScrollView(this).apply { addView(col); setBackgroundColor(Color.rgb(18, 20, 28)) })
        // edge-to-edge (target 35+): keep the content out of status and navigation bar
        col.setOnApplyWindowInsetsListener { v, ins ->
            val top: Int; val bottom: Int
            if (Build.VERSION.SDK_INT >= 30) ins.getInsets(android.view.WindowInsets.Type.systemBars()).let { top = it.top; bottom = it.bottom }
            else { @Suppress("DEPRECATION") top = ins.systemWindowInsetTop; @Suppress("DEPRECATION") bottom = ins.systemWindowInsetBottom }
            v.setPadding(dp(16), top + dp(12), dp(16), bottom + dp(24)); ins
        }

        col.addView(text("Radio-Brücke", 24f, bold = true))
        col.addView(text("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL} · App 0.1.0", 13f, dim = true))

        section(col, "Status")
        status = text("", 16f).also { col.addView(it) }

        section(col, "Radio")
        radioBtn = button(col, "") { chooseRadio() }
        codeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val code = EditText(this).apply { hint = "Code vom Radio"; inputType = InputType.TYPE_CLASS_NUMBER; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); textSize = 22f }
        codeRow.addView(code, LinearLayout.LayoutParams(0, -2, 1f))
        codeRow.addView(Button(this).apply { text = "Koppeln"; setOnClickListener { BridgeService.instance?.client?.submitCode(code.text.toString().trim()); code.setText("") } })
        col.addView(codeRow)
        col.addView(text("Der 6-stellige Code steht am Radio unter Einstellungen › Handy-Brücke, sobald das Handy das erste Mal verbindet.", 13f, dim = true))
        button(col, "Kopplung vergessen") {
            confirm("Kopplung vergessen?", "Danach muss der Code vom Radio neu eingegeben werden.") { prefs.forgetPairing(); BridgeService.instance?.client?.dropForTest() }
        }

        section(col, "Funktionen")
        switch(col, "Brücke aktiv", prefs.enabled) { prefs.enabled = it; if (it) BridgeService.start(this, "Schalter") else BridgeService.stop(this) }
        switch(col, "Wetter fürs Radio abrufen (Open-Meteo)", prefs.weather) { prefs.weather = it }
        switch(col, "Internet fürs Radio teilen (mobile Daten)", prefs.shareNet) { prefs.shareNet = it; BridgeService.instance?.answerNet() }
        switch(col, "Notfalls Handy-Standort für das Wetter (grob)", prefs.phoneLocation) {
            prefs.phoneLocation = it
            if (it && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), 3)
        }

        section(col, "Automatischer Start")
        autoInfo = text("", 14f).also { col.addView(it) }
        button(col, "Radio als Begleitgerät registrieren") {
            if (prefs.radioAddress.isEmpty()) chooseRadio() else Presence.associate(this, prefs.radioAddress, 7)
        }
        button(col, "Akku-Optimierung für diese App ausschalten") { askBattery() }

        section(col, "Internet fürs Radio")
        col.addView(text("Bluetooth-Tethering einschalten, dann am Radio beim Handy „Internetzugriff“ aktivieren. Android leitet das Internet selbst weiter.", 13f, dim = true))
        button(col, "Bluetooth-Tethering öffnen") {
            runCatching { startActivity(Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings")) }
                .recoverCatching { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
        }

        section(col, "Transport-Test")
        test = text("", 15f, mono = true).also { col.addView(it) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(row)
        row.addView(Button(this).apply { text = "20× Ping"; setOnClickListener { pingsLeft = 20; BridgeService.instance?.client?.stats?.reset() } }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(Button(this).apply { text = "Trennen + neu"; setOnClickListener { dropAt = System.currentTimeMillis(); BridgeService.instance?.client?.dropForTest() } }, LinearLayout.LayoutParams(0, -2, 1f))
        button(col, "Testdaten senden") {
            val ok = BridgeService.instance?.sendTestData() == true
            toast(if (ok) "Testdaten gesendet" else "Nicht verbunden")
        }
        button(col, "Wetter jetzt abrufen") { BridgeService.instance?.let { s -> Thread { s.maybeFetch(true) }.start() } }

        section(col, "Log")
        log = text("", 12f, mono = true, dim = true).also { col.addView(it) }
        button(col, "Log exportieren") { exportLog() }
        col.addView(text("Wetterdaten: Open-Meteo.com (CC BY 4.0) · https://open-meteo.com/", 12f, dim = true).apply { setOnClickListener { open("https://open-meteo.com/") } })

        askPermissions()
        BridgeService.start(this, "App geöffnet")
    }

    override fun onResume() { super.onResume(); ui.post(refresh) }
    override fun onPause() { super.onPause(); ui.removeCallbacks(refresh) }

    private val refresh = object : Runnable {
        override fun run() {
            val s = BridgeService.instance
            val c = s?.client
            val st = c?.stats
            val f = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
            status.text = buildString {
                append("Zustand: ${c?.state ?: "Dienst aus"}\n")
                append("Gekoppelt (Code): ${if (prefs.paired()) "ja" else "nein"}\n")
                append("Letzte Nachricht: ${st?.lastType?.ifEmpty { "—" } ?: "—"}${st?.lastRxAt?.takeIf { it > 0 }?.let { " um " + f.format(Date(it)) } ?: ""}\n")
                append("Position vom Radio: ${s?.lastPositionAt?.takeIf { it > 0 }?.let { f.format(Date(it)) } ?: "—"}\n")
                append("Wetter: ${s?.weatherInfo ?: "—"}\n")
                append("Internet fürs Radio: ${when { s == null -> "—"; !prefs.shareNet -> "aus"; !s.radioWantsNet -> "Radio fragt nicht"; else -> "geteilt" }}")
                s?.relay?.let { r -> if (r.opened.get() > 0 || r.active > 0) append(" · ${r.active} offen · ↑${r.bytesUp.get() / 1024} KB ↓${r.bytesDown.get() / 1024} KB") }
            }
            radioBtn.text = if (prefs.radioAddress.isEmpty()) "Radio wählen …" else "Radio: ${prefs.radioName}  (ändern)"
            codeRow.visibility = if (c?.needCode == true) View.VISIBLE else View.GONE
            autoInfo.text = buildString {
                append("Begleitgerät-Funktion: ${if (Presence.cdmAvailable(this@MainActivity)) "vorhanden" else "fehlt"}\n")
                append("Radio registriert: ${if (Presence.associated(this@MainActivity)) "ja" else "nein"}\n")
                append("Letztes Ereignis: ${Presence.lastEvent}\n")
                append("Akku-Optimierung: ${if (getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) "aus (gut)" else "an – bitte ausschalten"}")
            }
            if (c != null && c.ready) {
                if (pingsLeft > 0) { pingsLeft--; c.link?.ping() }
                if (dropAt > 0 && st!!.readySince > dropAt) { BLog.i("Wiederverbindung nach ${st.readySince - dropAt} ms"); dropAt = 0 }
            }
            test.text = if (st == null) "Dienst läuft nicht" else buildString {
                append("Transport    RFCOMM (eigene UUID, gesichert)\n")
                append("Verbunden    ${if (st.readySince > 0) "seit " + fmt((System.currentTimeMillis() - st.readySince) / 1000) else "nein"}\n")
                append("Aufbau       ${if (st.lastSetupMs >= 0) "${st.lastSetupMs} ms" else "—"}\n")
                append("Verbindungen ${st.connects}   Abbrüche ${st.drops}\n")
                append("RTT          ${st.rttText()}\n")
                append("Heartbeats   ${st.heartbeats}   größte Lücke ${st.maxGapMs / 1000} s\n")
                append("Nachrichten  ↓${st.rx} (${st.rxBytes / 1024} KB)  ↑${st.tx} (${st.txBytes / 1024} KB)\n")
                append("Letzter Fehler ${st.lastError.ifEmpty { "—" }.take(60)}\n")
                append("Uhrzeit      ${f.format(Date())}")
            }
            log.text = BLog.last(12).joinToString("\n")
            ui.postDelayed(this, 1000)
        }
    }

    private fun fmt(s: Long) = "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)

    @SuppressLint("MissingPermission")
    private fun chooseRadio() {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) { askPermissions(); return }
        val devs = getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices?.toList().orEmpty().sortedBy { it.name ?: "" }
        if (devs.isEmpty()) { toast("Kein gekoppeltes Gerät. Radio zuerst in den Bluetooth-Einstellungen koppeln."); return }
        AlertDialog.Builder(this).setTitle("Radio wählen (in Android gekoppelt)")
            .setItems(devs.map { it.name ?: it.address }.toTypedArray()) { _, i ->
                prefs.radioAddress = devs[i].address; prefs.radioName = devs[i].name ?: devs[i].address
                BLog.i("Radio gewählt: ${prefs.radioName}")
                BridgeService.instance?.client?.wake()
            }.setNegativeButton("Abbrechen", null).show()
    }

    @Deprecated("plain Activity API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 7 || resultCode != RESULT_OK || data == null) return
        if (Build.VERSION.SDK_INT >= 33) {
            @Suppress("DEPRECATION") val info = data.getParcelableExtra<AssociationInfo>(CompanionDeviceManager.EXTRA_ASSOCIATION)
            info?.let { Presence.created(this, it.id) }
        } else Presence.created(this, -1)
    }

    private fun askPermissions() {
        val want = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) want += Manifest.permission.BLUETOOTH_CONNECT
        if (Build.VERSION.SDK_INT >= 33) want += Manifest.permission.POST_NOTIFICATIONS
        val missing = want.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        BridgeService.instance?.client?.wake()
    }

    @SuppressLint("BatteryLife")
    private fun askBattery() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) { toast("Schon ausgeschaltet"); return }
        runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
            .onFailure { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    private fun exportLog() {
        val s = BridgeService.instance?.client?.stats
        val text = "Radio-Brücke 0.1.0 · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MODEL}\n" +
            "RTT ${s?.rttText() ?: "—"} · Verbindungen ${s?.connects} · Abbrüche ${s?.drops}\n\n" + BLog.text()
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            .putExtra(Intent.EXTRA_SUBJECT, "Radio-Brücke Log"), "Log exportieren"))
    }

    // ---- tiny view helpers
    private fun text(s: String, size: Float, bold: Boolean = false, dim: Boolean = false, mono: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(if (dim) Color.rgb(150, 156, 175) else Color.rgb(235, 238, 245))
        typeface = if (mono) Typeface.MONOSPACE else if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        setPadding(0, dp(2), 0, dp(2))
    }
    private fun section(col: LinearLayout, title: String) {
        col.addView(text(title, 14f, bold = true).apply { setTextColor(Color.rgb(255, 150, 70)); setPadding(0, dp(18), 0, dp(4)) })
    }
    private fun button(col: LinearLayout, label: String, f: () -> Unit) = Button(this).apply { text = label; isAllCaps = false; setOnClickListener { f() } }.also { col.addView(it) }
    private fun switch(col: LinearLayout, label: String, on: Boolean, f: (Boolean) -> Unit) {
        col.addView(Switch(this).apply { text = label; isChecked = on; textSize = 16f; setTextColor(Color.WHITE); setPadding(0, dp(6), 0, dp(6)); setOnCheckedChangeListener { _, v -> f(v) } })
    }
    private fun confirm(title: String, msg: String, ok: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("OK") { _, _ -> ok() }.setNegativeButton("Abbrechen", null).show()
    }
    private fun toast(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show()
    private fun open(url: String) = runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}
