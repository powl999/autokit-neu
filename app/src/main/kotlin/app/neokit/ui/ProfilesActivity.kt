package app.neokit.ui

import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import app.neokit.R
import app.neokit.core.AppLog
import app.neokit.core.DeviceInfo
import app.neokit.link.LinkService
import app.neokit.protocol.DisplayAdvisor
import app.neokit.protocol.Note
import app.neokit.protocol.VehicleProfile

/** Display/vehicle profiles + "Erkennen" (measure the radio display, propose profiles). */
class ProfilesActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    override fun render() {
        val st = app.settings
        val col = ui.page(getString(R.string.title_profiles), actions = listOf(getString(R.string.btn_detect) to { detect() }))
        val f = DeviceInfo.displayFacts(this, st.immersive)
        val c = ui.card(col, getString(R.string.sec_display))
        ui.row(c, getString(R.string.disp_size), "${f.widthPx} x ${f.heightPx} px")
        ui.row(c, getString(R.string.disp_density), "${f.densityDpi} dpi  (${maxOf(f.widthPx, f.heightPx) * 160 / f.densityDpi} x ${minOf(f.widthPx, f.heightPx) * 160 / f.densityDpi} dp)")
        ui.row(c, getString(R.string.disp_refresh), "%.0f Hz".format(f.refreshHz))
        ui.row(c, getString(R.string.disp_insets), "L${f.insetLeft} O${f.insetTop} R${f.insetRight} U${f.insetBottom}")
        ui.row(c, getString(R.string.disp_decoder_max), if (f.decoderMaxW > 0) "${f.decoderMaxW} x ${f.decoderMaxH}" else "?")
        ui.row(c, getString(R.string.disp_weak), ui.yes(f.weakDevice))

        val active = st.currentProfile()?.id
        for (p in st.profiles()) {
            val pc = ui.card(col, if (p.id == active) "★ " + p.name else p.name)
            ui.row(pc, getString(R.string.prof_video), "${p.width} x ${p.height} @ ${p.fps} fps")
            ui.row(pc, getString(R.string.prof_dpi), "${p.dpi} dpi = ${p.width * 160 / p.dpi} dp " + getString(R.string.prof_wide_dp))
            ui.row(pc, getString(R.string.prof_margins), "L${p.marginLeft} O${p.marginTop} R${p.marginRight} U${p.marginBottom}")
            if (p.aaWidth != null) ui.row(pc, getString(R.string.prof_aa_size), "${p.aaWidth} x ${p.aaHeight}")
            ui.buttonRow(pc,
                getString(R.string.btn_activate) to { st.activeProfile = p.id; restart(); render() },
                getString(R.string.btn_edit) to { edit(p) },
                getString(R.string.btn_delete) to { ui.confirm(getString(R.string.btn_delete), p.name) { st.saveProfiles(st.profiles().filter { it.id != p.id }); render() } })
        }
        ui.button(col, getString(R.string.btn_new_profile)) {
            edit(VehicleProfile("p" + System.currentTimeMillis(), getString(R.string.new_profile_name), 1280, 720, 30, 160))
        }
        col.addView(ui.text(getString(R.string.hint_profiles), 14f, dim = true).apply { setPadding(0, ui.dp(12), 0, 0) })
    }

    private fun restart() = LinkService.instance?.restartSession("profile")

    private fun detect() {
        val st = app.settings
        val facts = DeviceInfo.displayFacts(this, st.immersive)
        val sug = DisplayAdvisor.suggest(facts)
        AppLog.i("profiles", "detect: $facts -> ${sug.best} notes=${sug.notes}")
        val all = listOf(sug.best) + sug.alternatives
        val labels = all.mapIndexed { i, p ->
            (if (i == 0) getString(R.string.recommended) + ": " else "") + "${p.width}x${p.height} @${p.dpi} dpi (${p.width * 160 / p.dpi} dp) — ${profileNote(p.note)}"
        }
        val msg = TextView(this).apply {
            text = sug.notes.joinToString("\n• ", "• ") { noteText(it) }
            setPadding(ui.dp(24), ui.dp(8), ui.dp(24), 0)
        }
        AlertDialog.Builder(this).setTitle(getString(R.string.detect_title, facts.widthPx, facts.heightPx, facts.densityDpi))
            .setCustomTitle(null)
            .setItems(labels.toTypedArray()) { _, which ->
                val chosen = all[which].copy(id = "p" + System.currentTimeMillis(),
                    name = getString(R.string.detected_name, all[which].width, all[which].height, all[which].dpi))
                st.saveProfiles(st.profiles() + chosen)
                st.activeProfile = chosen.id
                restart()
                render()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setView(msg)
            .show()
    }

    private fun noteText(n: Note): String {
        val id = resources.getIdentifier("note_${n.code}", "string", packageName)
        return if (id == 0) n.code else getString(id, *n.args.toTypedArray())
    }

    private fun profileNote(code: String): String {
        val id = if (code.isEmpty()) 0 else resources.getIdentifier("pn_$code", "string", packageName)
        return if (id == 0) code else getString(id)
    }

    private fun edit(p: VehicleProfile) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0) }
        fun field(label: String, value: String, numeric: Boolean = true): EditText {
            box.addView(TextView(this).apply { text = label })
            val e = EditText(this).apply { setText(value); inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT }
            box.addView(e)
            return e
        }
        val name = field(getString(R.string.prof_name), p.name, numeric = false)
        val w = field(getString(R.string.prof_width), "${p.width}")
        val h = field(getString(R.string.prof_height), "${p.height}")
        val fps = field("FPS", "${p.fps}")
        val dpi = field("DPI", "${p.dpi}")
        val ml = field(getString(R.string.margin_left), "${p.marginLeft}")
        val mt = field(getString(R.string.margin_top), "${p.marginTop}")
        val mr = field(getString(R.string.margin_right), "${p.marginRight}")
        val mb = field(getString(R.string.margin_bottom), "${p.marginBottom}")
        val aw = field(getString(R.string.prof_aa_w), p.aaWidth?.toString() ?: "")
        val ah = field(getString(R.string.prof_aa_h), p.aaHeight?.toString() ?: "")
        val sv = android.widget.ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this).setTitle(R.string.btn_edit).setView(sv)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                fun n(e: EditText, d: Int) = e.text.toString().toIntOrNull() ?: d
                val np = p.copy(
                    name = name.text.toString().ifBlank { p.name },
                    width = n(w, p.width).coerceIn(320, 3840) and 1.inv(), height = n(h, p.height).coerceIn(240, 2160) and 1.inv(),
                    fps = n(fps, p.fps).coerceIn(10, 60), dpi = n(dpi, p.dpi).coerceIn(60, 480),
                    marginLeft = n(ml, 0), marginTop = n(mt, 0), marginRight = n(mr, 0), marginBottom = n(mb, 0),
                    aaWidth = aw.text.toString().toIntOrNull(), aaHeight = ah.text.toString().toIntOrNull(),
                )
                val list = app.settings.profiles().filter { it.id != p.id } + np
                app.settings.saveProfiles(list)
                if (app.settings.activeProfile == p.id || list.size == 1) { app.settings.activeProfile = np.id; restart() }
                render()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }
}
