package app.neokit.ui

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import app.neokit.R

/** Launcher mode: simple app grid so the radio's other apps stay reachable. */
class AppsActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    override fun render() {
        val col = ui.page(getString(R.string.btn_apps))
        val pm = packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != packageName }
            .sortedBy { it.loadLabel(pm).toString().lowercase() }
        val perRow = maxOf(3, resources.displayMetrics.widthPixels / ui.dp(150))
        var row: LinearLayout? = null
        apps.forEachIndexed { i, ri ->
            if (i % perRow == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(10) })
            }
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = Glass.panel(ui.level, ui.dpf(18))
                setPadding(ui.dp(6), ui.dp(10), ui.dp(6), ui.dp(10))
                setOnClickListener {
                    startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .setClassName(ri.activityInfo.packageName, ri.activityInfo.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            cell.addView(ImageView(this).apply { setImageDrawable(ri.loadIcon(pm)) }, LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)))
            cell.addView(ui.text(ri.loadLabel(pm), 14f).apply { gravity = Gravity.CENTER; maxLines = 2 })
            row!!.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i % perRow > 0) leftMargin = ui.dp(10) })
        }
        // pad last row so cells keep their width
        val rest = (perRow - apps.size % perRow) % perRow
        repeat(rest) { row?.addView(android.view.View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = ui.dp(10) }) }
    }
}
