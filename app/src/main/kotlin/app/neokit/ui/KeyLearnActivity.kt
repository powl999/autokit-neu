package app.neokit.ui

import android.app.AlertDialog
import android.os.Bundle
import android.widget.LinearLayout
import app.neokit.R
import app.neokit.input.KeyRouter
import app.neokit.protocol.KeyAction
import app.neokit.protocol.KeyMap
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Learn mode: shows every key/media button/vendor broadcast that arrives; tap one to assign an action. */
class KeyLearnActivity : BaseActivity() {
    private val seen = ArrayList<KeyRouter.Seen>()
    private var seenBox: LinearLayout? = null
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    override fun onResume() {
        super.onResume()
        KeyRouter.setLearning { s -> seen.add(0, s); if (seen.size > 30) seen.removeAt(seen.size - 1); fillSeen() }
    }

    override fun onPause() {
        KeyRouter.setLearning(null)
        KeyRouter.reloadMap(this)
        super.onPause()
    }

    override fun render() {
        val col = ui.page(getString(R.string.title_keys))
        col.addView(ui.text(getString(R.string.hint_learn), 15f, dim = true))
        seenBox = ui.card(col, getString(R.string.sec_seen))
        fillSeen()
        val mc = ui.card(col, getString(R.string.sec_mapping))
        val map = app.settings.keyMap()
        map.entries().forEach { (src, action) ->
            ui.row(mc, src, actionLabel(action)).also { v ->
                (v.parent as android.view.View).setOnClickListener { assign(src, "") }
            }
        }
        ui.buttonRow(col, getString(R.string.btn_add_broadcast) to {
            ui.ask(getString(R.string.btn_add_broadcast), "") { a ->
                if (a.isNotEmpty()) {
                    val cur = app.settings.prefs.getString("extraKeyActions", "") ?: ""
                    app.settings.prefs.edit().putString("extraKeyActions", (cur + "\n" + a).trim()).apply()
                }
            }
        }, getString(R.string.btn_defaults) to {
            ui.confirm(getString(R.string.btn_defaults), getString(R.string.confirm_defaults)) { app.settings.saveKeyMap(KeyMap()); render() }
        })
    }

    private fun fillSeen() {
        val box = seenBox ?: return
        while (box.childCount > 1) box.removeViewAt(1)
        if (seen.isEmpty()) box.addView(ui.text(getString(R.string.learn_waiting), dim = true))
        seen.forEach { s ->
            val v = ui.row(box, "${fmt.format(Date(s.atMs))}  ${s.source}", "${s.detail.take(40)} → ${actionLabel(s.action)}")
            (v.parent as android.view.View).setOnClickListener { assign(s.source, s.detail) }
        }
    }

    private fun assign(source: String, detail: String) {
        val actions = KeyAction.values()
        AlertDialog.Builder(this).setTitle("$source\n$detail".trim())
            .setItems(actions.map { actionLabel(it) }.toTypedArray()) { _, which ->
                val m = app.settings.keyMap()
                m[source] = actions[which]
                app.settings.saveKeyMap(m)
                render()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun actionLabel(a: KeyAction): String {
        val names = resources.getStringArray(R.array.key_actions)
        return names.getOrNull(a.ordinal) ?: a.name
    }
}
