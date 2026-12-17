package app.neokit.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import app.neokit.NeoKitApp
import app.neokit.R
import app.neokit.input.KeyRouter
import java.util.Locale

/** Language override: "de" (default), "en" or "system". */
object Lang {
    fun wrap(base: Context): Context {
        val lang = (base.applicationContext as? NeoKitApp)?.settings?.language
            ?: base.getSharedPreferences("neokit", Context.MODE_PRIVATE).getString("language", "de") ?: "de"
        if (lang == "system") return base
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(Locale(lang))
        return base.createConfigurationContext(cfg)
    }
}

/** Base for all screens: language, immersive mode, day/night repaint, hardware keys. */
abstract class BaseActivity : Activity() {
    val app get() = application as NeoKitApp
    lateinit var ui: UiBuilder
    /** Soft theme change: fade out a little, repaint, fade in. */
    private val nightListener: (Boolean) -> Unit = {
        val v = window.decorView
        v.animate().alpha(0.55f).setDuration(220).withEndAction { rerender(); v.animate().alpha(1f).setDuration(380).start() }.start()
    }
    private var langAtCreate = ""

    /** Rebuild after day/night switch, keeping the scroll position. */
    fun rerender() {
        val y = scrollView()?.scrollY ?: 0
        render()
        scrollView()?.let { sv -> sv.post { sv.scrollTo(0, y) } }
    }

    private fun scrollView(): ScrollView? {
        fun find(v: View): ScrollView? = when (v) {
            is ScrollView -> v
            is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        return find(window.decorView)
    }

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Lang.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = UiBuilder(this)
        langAtCreate = app.settings.language
        Night.addListener(nightListener)
    }

    override fun onResume() {
        super.onResume()
        // language changed in another screen: rebuild with the new resources
        if (app.settings.language != langAtCreate) { recreate(); return }
        applyImmersive()
        AutoDim.attach(this)
    }

    override fun onPause() { AutoDim.detach(this); super.onPause() }

    override fun onDestroy() {
        Night.removeListener(nightListener)
        super.onDestroy()
    }

    abstract fun render()

    fun applyImmersive() {
        if (!app.settings.immersive) return
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK && KeyRouter.handleKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        if (!Export.onResult(this, requestCode, resultCode, data)) super.onActivityResult(requestCode, resultCode, data)
    }

    fun keepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

/** Programmatic, allocation-light views (no AppCompat/Compose: fast start on weak radios). */
class UiBuilder(val act: Activity) {
    val level get() = Glass.level(act)
    val p get() = Glass.palette()
    fun dp(v: Int): Int = (v * act.resources.displayMetrics.density + 0.5f).toInt()
    fun dpf(v: Int): Float = v * act.resources.displayMetrics.density

    /** Full screen page with background, optional title bar with back button, scrollable column. */
    fun page(title: String, back: Boolean = true, actions: List<Pair<String, () -> Unit>> = emptyList()): LinearLayout {
        val root = FrameLayout(act)
        root.background = Glass.background(level)
        if (level != Glass.Level.OFF) {
            val deco = FrameLayout(act)
            val a = View(act).apply { background = Glass.blob(p.blobA) }
            val b = View(act).apply { background = Glass.blob(p.blobB) }
            deco.addView(a, FrameLayout.LayoutParams(dp(520), dp(520)).apply { leftMargin = -dp(120); topMargin = -dp(160) })
            deco.addView(b, FrameLayout.LayoutParams(dp(560), dp(560), Gravity.END or Gravity.BOTTOM).apply { rightMargin = -dp(140); bottomMargin = -dp(200) })
            Glass.applyBlur(deco, level)
            root.addView(deco, FrameLayout.LayoutParams(-1, -1))
        }
        val outer = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(6))
        }
        if (back) bar.addView(pill("‹", small = true) { act.finish() }, LinearLayout.LayoutParams(dp(56), dp(48)).apply { rightMargin = dp(12) })
        bar.addView(text(title, 24f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        actions.forEach { (label, fn) -> bar.addView(pill(label, small = true, onClick = fn), LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(8) }) }
        outer.addView(bar)
        val scroll = ScrollView(act).apply { isFillViewport = true }
        val col = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }
        scroll.addView(col)
        outer.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(outer, FrameLayout.LayoutParams(-1, -1))
        act.setContentView(root)
        return col
    }

    fun text(s: CharSequence, sizeSp: Float = 17f, bold: Boolean = false, dim: Boolean = false, mono: Boolean = false): TextView =
        TextView(act).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(if (dim) p.textDim else p.text)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            if (mono) typeface = Typeface.MONOSPACE
        }

    fun card(parent: ViewGroup, title: String? = null): LinearLayout {
        val c = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = Glass.panel(level, dpf(20))
            setPadding(dp(18), dp(14), dp(18), dp(14))
            if (level == Glass.Level.FULL && Build.VERSION.SDK_INT >= 21) elevation = dpf(2)
        }
        if (title != null) c.addView(text(title, 15f, bold = true, dim = true), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        parent.addView(c, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        return c
    }

    fun pill(label: String, accent: Boolean = false, small: Boolean = false, onClick: () -> Unit): TextView =
        TextView(act).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (small) 16f else 18f)
            setTextColor(if (accent) p.accentText else p.text)
            typeface = Typeface.DEFAULT_BOLD
            background = Glass.panel(level, dpf(24), accent)
            setPadding(dp(20), dp(10), dp(20), dp(10))
            minHeight = dp(48)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    fun button(parent: ViewGroup, label: String, accent: Boolean = false, onClick: () -> Unit): TextView {
        val b = pill(label, accent, onClick = onClick)
        parent.addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        return b
    }

    fun buttonRow(parent: ViewGroup, vararg items: Pair<String, () -> Unit>) {
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        items.forEachIndexed { i, (label, fn) ->
            row.addView(pill(label, onClick = fn), LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = dp(8) })
        }
        parent.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    /** A row of pills, one selected (accent): a switch with more than two positions. */
    fun segmented(parent: ViewGroup, options: List<Pair<String, String>>, current: String, onChange: (String) -> Unit): (String) -> Unit {
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        val pills = ArrayList<TextView>()
        fun mark(sel: String) = options.forEachIndexed { i, (k, _) ->
            val on = k == sel
            pills[i].background = Glass.panel(level, dpf(24), on)
            pills[i].setTextColor(if (on) p.accentText else p.text)
        }
        options.forEachIndexed { i, (k, label) ->
            val b = pill(label, small = true) { mark(k); onChange(k) }
            b.setPadding(dp(8), dp(10), dp(8), dp(10))
            pills += b
            row.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = dp(6) })
        }
        mark(current)
        parent.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        return { sel -> mark(sel) }   // re-mark when the value changes elsewhere
    }

    fun row(parent: ViewGroup, label: String, value: String): TextView {
        val r = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(5), 0, dp(5)) }
        r.addView(text(label, dim = true), LinearLayout.LayoutParams(0, -2, 1f))
        val v = text(value).apply { gravity = Gravity.END }
        r.addView(v, LinearLayout.LayoutParams(0, -2, 1.4f))
        parent.addView(r)
        return v
    }

    fun switch(parent: ViewGroup, label: String, checked: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) {
        val r = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(52) }
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(label))
        if (hint != null) col.addView(text(hint, 14f, dim = true))
        r.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = Switch(act).apply { isChecked = checked; setOnCheckedChangeListener { _, b -> onChange(b) } }
        r.addView(sw)
        r.setOnClickListener { sw.toggle() }
        parent.addView(r)
    }

    /** Slider with live value label. [fmt] renders the value. */
    fun slider(parent: ViewGroup, label: String, min: Int, max: Int, value: Int, fmt: (Int) -> String, onChange: (Int) -> Unit) {
        val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        head.addView(text(label), LinearLayout.LayoutParams(0, -2, 1f))
        val v = text(fmt(value), bold = true)
        head.addView(v)
        parent.addView(head)
        val sb = SeekBar(act).apply {
            this.max = max - min
            progress = value - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, prog: Int, fromUser: Boolean) { v.text = fmt(prog + min); if (fromUser) onChange(prog + min) }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
            minimumHeight = dp(44)
        }
        parent.addView(sb, LinearLayout.LayoutParams(-1, dp(44)))
    }

    /** Row that opens a single-choice dialog. options: value -> label. */
    fun choice(parent: ViewGroup, label: String, options: List<Pair<String, String>>, current: String, onChange: (String) -> Unit) {
        val idx = options.indexOfFirst { it.first == current }.coerceAtLeast(0)
        val v = row(parent, label, options.getOrNull(idx)?.second ?: current)
        var cur = current
        (v.parent as View).apply {
            minimumHeight = dp(52)
            isClickable = true
            setOnClickListener {
                AlertDialog.Builder(act).setTitle(label)
                    .setSingleChoiceItems(options.map { it.second }.toTypedArray(), options.indexOfFirst { it.first == cur }) { d, which ->
                        d.dismiss()
                        cur = options[which].first
                        v.text = options[which].second
                        onChange(cur)
                    }.setNegativeButton(android.R.string.cancel, null).show()
            }
        }
    }

    fun ask(title: String, initial: String, numeric: Boolean = false, onOk: (String) -> Unit) {
        val et = EditText(act).apply {
            setText(initial)
            inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
            setSelection(text.length)
        }
        AlertDialog.Builder(act).setTitle(title).setView(et)
            .setPositiveButton(android.R.string.ok) { _, _ -> onOk(et.text.toString().trim()) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    fun confirm(title: String, msg: String, onOk: () -> Unit) {
        AlertDialog.Builder(act).setTitle(title).setMessage(msg)
            .setPositiveButton(android.R.string.ok) { _, _ -> onOk() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    fun s(id: Int, vararg args: Any): String = act.getString(id, *args)

    fun yes(b: Boolean) = act.getString(if (b) R.string.yes else R.string.no)
}
