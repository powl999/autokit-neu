package app.neokit.glassdrive

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.neokit.glassdrive.GdModes
import app.neokit.logic.GdMode
import app.neokit.core.AppLog
import app.neokit.ui.BaseActivity
import app.neokit.ui.Glass
import app.neokit.ui.MainActivity
import app.neokit.ui.modeOptions

/**
 * GlassDrive receiver page: the phone's picture full screen, a calm status card while there is no
 * picture, a radio menu (pull down from the top edge, or Back) and the diagnostics overlay.
 */
class GlassDriveActivity : BaseActivity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var gd: GdView
    private lateinit var card: LinearLayout
    private lateinit var title: TextView
    private lateinit var detail: TextView
    private lateinit var codeText: TextView
    private lateinit var diag: TextView
    private var menuOpen = false
    private var showDiag = false
    private var unobserve: (() -> Unit)? = null
    private var modeMark: ((String) -> Unit)? = null

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.action == android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED) GdService.instance?.usbAttached()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showDiag = intent.getBooleanExtra("diag", false)
        root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        gd = GdView(this) { menuOpen = true; update() }
        root.addView(gd, FrameLayout.LayoutParams(-1, -1))
        diag = ui.text("", 13f, mono = true).apply {
            setBackgroundColor(0xB0000000.toInt()); setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8)); visibility = View.GONE
        }
        root.addView(diag, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(ui.dp(8), ui.dp(8), 0, 0) })
        card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(card, FrameLayout.LayoutParams(minOf(resources.displayMetrics.widthPixels - ui.dp(48), ui.dp(560)), -2, Gravity.CENTER))
        setContentView(root)
        render()
        askPermissions()
        // only start when GlassDrive really is the wanted picture (GdModes owns that decision)
        if (GdModes.receiver(this)) GdService.start(this) else GdModes.apply(this, GdMode.GLASSDRIVE)
    }

    override fun render() {
        card.removeAllViews()
        card.background = Glass.panel(ui.level, ui.dpf(28))
        card.setPadding(ui.dp(28), ui.dp(22), ui.dp(28), ui.dp(22))
        card.addView(ui.text("GlassDrive", 15f, bold = true, dim = true))
        title = ui.text("", 28f, bold = true); card.addView(title)
        detail = ui.text("", 16f, dim = true); card.addView(detail, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(6) })
        codeText = ui.text("", 16f); card.addView(codeText, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(10) })
        ui.buttonRow(card, "Zurück zum Bild" to { menuOpen = false; update() }, "Diagnose" to { showDiag = !showDiag; update() })
        ui.buttonRow(card, "Startseite" to { menuOpen = false; startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_PAGE, 1)) })
        modeMark = ui.segmented(card, modeOptions(), GdMode.shown(app.settings.gdMode, app.settings.phoneKind)) { m ->
            if (GdMode.glassdrive(m) || m == GdMode.AUTO) { AppLog.i("gd", "mode: ${GdModes.apply(this, m)}"); update() } else switchTo(m)
        }
        update()
    }

    private fun switchTo(mode: String) {
        val r = GdModes.apply(this, mode)
        AppLog.i("gd", "switch to $mode: $r")
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_PAGE, 0))
        finish()
    }

    private fun update() {
        if (!::title.isInitialized) return
        modeMark?.invoke(GdMode.shown(app.settings.gdMode, app.settings.phoneKind))
        val svc = GdService.instance
        val st = svc?.state ?: GdService.State.OFF
        val streaming = st == GdService.State.STREAMING
        card.visibility = if (!streaming || menuOpen) View.VISIBLE else View.GONE
        title.text = when (st) {
            GdService.State.OFF -> "Startet …"
            GdService.State.WAITING -> "Wartet auf das Handy"
            GdService.State.HANDSHAKE -> "Verbindet …"
            GdService.State.STREAMING -> "Verbunden"
        }
        detail.text = svc?.detail ?: ""
        val code = app.settings.gdCode
        codeText.text = if (code.isNotEmpty()) "Kopplungscode: ${PairCode.display(code)}\nWi-Fi Direct: ${svc?.groupState ?: "–"}" else ""
        keepScreenOn(streaming)
        diag.visibility = if (showDiag) View.VISIBLE else View.GONE
        if (showDiag && svc != null) diag.text = svc.stats.summary().joinToString("\n")
    }

    private val ticker = object : Runnable {
        override fun run() { update(); main.postDelayed(this, 500) }
    }

    override fun onStart() {
        super.onStart()
        main.post { gd.reattach() }
        main.post(ticker)
        main.postDelayed({ unobserve = GdService.instance?.observe { update() } ; gd.reattach() }, 300)
    }

    override fun onStop() {
        main.removeCallbacks(ticker)
        unobserve?.invoke(); unobserve = null
        super.onStop()
    }

    private fun askPermissions() {
        val p = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(p), 5)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == 5 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) { GdService.stop(this); main.postDelayed({ GdService.start(this) }, 500) }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (GdService.instance?.state == GdService.State.STREAMING && !menuOpen) { menuOpen = true; update(); return true }
            if (menuOpen && GdService.instance?.state == GdService.State.STREAMING) { menuOpen = false; update(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }
}
