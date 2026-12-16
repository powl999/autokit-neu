package app.neokit.ui

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as SysSettings
import android.widget.TextView
import android.widget.Toast
import app.neokit.BuildConfigShim
import app.neokit.R
import app.neokit.audio.MicCapture
import app.neokit.audio.MicTest
import app.neokit.core.AppLog
import app.neokit.core.AppCatalog
import app.neokit.core.IconPack
import app.neokit.core.IconImport
import app.neokit.core.NetVpn
import android.view.View
import app.neokit.core.ObdManager
import app.neokit.logic.AppLists
import app.neokit.core.DeviceInfo
import app.neokit.core.WeatherCache
import app.neokit.core.BridgeService
import app.neokit.core.BtPick
import app.neokit.core.AndroidBtPair
import app.neokit.core.PairMemory
import app.neokit.core.PairRegistry
import app.neokit.core.PairStatus
import app.neokit.core.DirectLink
import app.neokit.glassdrive.GdModes
import app.neokit.logic.GdMode
import app.neokit.link.DongleState
import app.neokit.link.LinkService

class SettingsActivity : BaseActivity() {
    private var micLevelView: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    private fun pickWallpaper() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivityForResult(i, REQ_WALLPAPER) }
            .onFailure { Toast.makeText(this, R.string.export_no_picker, Toast.LENGTH_LONG).show() }
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == BtScanDialog.REQ) {
            val granted = permissions.filterIndexed { i, _ -> grantResults[i] == PackageManager.PERMISSION_GRANTED }
            val denied = permissions.filterIndexed { i, _ -> grantResults[i] != PackageManager.PERMISSION_GRANTED }
            AppLog.i("obdpair", "Berechtigungs-Dialog geschlossen: gewährt=$granted verweigert=$denied")
            if (BtScanDialog.missing(this).isEmpty()) BtScanDialog.open(this) { obdPicked(it) }
            else ui.confirm(tr("Berechtigung fehlt", "Permission missing"), tr(
                "Ohne diese Berechtigung kann NeoKit nicht suchen oder koppeln. Erschien der Dialog bei dir nicht (einige Radio-ROMs zeigen ihn nicht): Einstellungen → Apps → NeoKit → Berechtigungen und die Bluetooth-Berechtigung manuell erlauben. Alternative: Android-Geräteauswahl.",
                "Without it NeoKit can't search or pair. If the dialog never appeared (some radio ROMs hide it): Settings → Apps → NeoKit → Permissions, grant Bluetooth manually. Alternative: Android device chooser.")) {}
        } else rerender()
    }

    private fun obdPicked(addr: String) {
        val st = app.settings
        st.obdAddress = addr
        AppLog.i("obd", "Adapter gewählt")
        // pairing may still run (PIN dialog): start once it is bonded, ObdManager retries anyway
        if (st.obdEnabled) ObdManager.start()
        window.decorView.postDelayed({ rerender() }, 1500)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 42) { if (resultCode == RESULT_OK) BtPick.result(this, data)?.let { obdPicked(it) }; return }
        if (requestCode == 41) { if (resultCode == RESULT_OK) BridgeService.setNet(true); rerender(); return }
        if (requestCode == REQ_WALLPAPER && resultCode == RESULT_OK) data?.data?.let { u ->
            runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            app.settings.wallpaperUri = u.toString()
            Wallpaper.forget()
            rerender()
        }
    }

    companion object { private const val REQ_WALLPAPER = 4712 }

    private fun restart(reason: String) = LinkService.instance?.restartSession(reason)
    private fun audioChanged() = LinkService.instance?.applyAudioSettings()
    private fun pct(v: Int) = "$v %"

    override fun render() {
        val st = app.settings
        val col = ui.page(getString(R.string.title_settings))

        // GlassDrive: which picture runs. Only one at a time (GdModes), both pull the phone's Wi-Fi.
        var c = ui.card(col, getString(R.string.sec_glassdrive))
        // choice() relabels its own row; we only have to bring the radio into the new mode
        ui.choice(c, tr("Bild", "Picture"), listOf(
            GdMode.AA to tr("Android Auto (Dongle)", "Android Auto (dongle)"),
            GdMode.GLASSDRIVE to tr("GlassDrive (Handy-App)", "GlassDrive (phone app)")), st.gdMode) {
            AppLog.i("ui", "mode changed: ${GdModes.apply(this, it)}")
        }
        ui.text(tr("Beide gleichzeitig geht nicht: sie teilen sich das WLAN des Handys und der Funkchip " +
            "würden ständig den Kanal wechseln. Der Schalter trennt, bevor das andere startet.",
            "Not both at once: they share the phone's Wi-Fi and the radio chip would keep switching channels. " +
            "The switch separates them before the other one starts."), 14f, dim = true).also { c.addView(it) }

        // Connection
        c = ui.card(col, getString(R.string.sec_connection))
        ui.choice(c, getString(R.string.set_transport), listOf(
            "usb" to getString(R.string.tr_usb), "bridge" to getString(R.string.tr_bridge), "mock" to getString(R.string.tr_mock)),
            st.transport) { st.transport = it; restart("transport $it") }
        ui.switch(c, getString(R.string.set_wifi5g), st.wifi5g, getString(R.string.hint_restart)) { st.wifi5g = it; restart("wifi band") }
        ui.switch(c, getString(R.string.set_rhd), st.rightHandDrive) { st.rightHandDrive = it; restart("hand drive") }
        ui.choice(c, getString(R.string.set_phone_kind), listOf("auto" to getString(R.string.pk_auto), "carplay" to getString(R.string.pk_carplay)), st.phoneKind) {
            st.phoneKind = it; restart("phone kind $it")
        }
        ui.text(getString(R.string.hint_phone_kind), 14f, dim = true).also { c.addView(it) }
        val phones = listOf("" to getString(R.string.phone_auto)) + DongleState.pairedPhones.map { it.mac to "${it.name} (${it.type})" }
        ui.choice(c, getString(R.string.set_preferred_phone), phones, st.preferredPhone) { st.preferredPhone = it }
        ui.text(getString(R.string.hint_preferred_phone), 14f, dim = true).also { c.addView(it) }
        val nameRow = ui.row(c, getString(R.string.set_box_name), st.boxName)
        (nameRow.parent as android.view.View).setOnClickListener {
            ui.ask(getString(R.string.set_box_name), st.boxName) { v -> if (v.isNotEmpty()) { st.boxName = v.take(16); nameRow.text = st.boxName } }
        }
        // without dongle: the radio's own projection app (licensed by the radio maker)
        val zl = DirectLink.find(this, st)
        ui.choice(c, tr("Ohne Dongle: Radio-App (ZLink)", "Without dongle: radio app (ZLink)"), listOf(
            "off" to tr("Nicht anbieten", "Don't offer"), "button" to tr("Knopf anzeigen", "Show button"), "auto" to tr("Automatisch öffnen (1× pro Start)", "Open automatically (once per boot)")),
            st.zlinkMode) { st.zlinkMode = it }
        ui.row(c, tr("Gefundene App", "App found"), zl?.let { "${it.label} (${it.pkg})" } ?: tr("keine – ZLink nicht installiert", "none – ZLink not installed"))
        ui.text(tr("NeoKit startet nur die Radio-App; Android Auto/CarPlay ohne Dongle braucht deren Lizenz, die NeoKit nicht hat.",
            "NeoKit only starts the radio's app; Android Auto/CarPlay without dongle needs its licence, which NeoKit doesn't have."), 14f, dim = true).also { c.addView(it) }

        // Video
        c = ui.card(col, getString(R.string.sec_video))
        val decs = listOf("" to getString(R.string.decoder_auto)) + DeviceInfo.decoders().map { it.name to (it.name + if (it.hardware == false) " (SW)" else "") }
        ui.choice(c, getString(R.string.set_decoder), decs, st.decoderName) { st.decoderName = it; LinkService.instance?.applyVideoSettings() }
        ui.switch(c, getString(R.string.set_low_latency), st.lowLatency, getString(R.string.hint_low_latency)) { st.lowLatency = it; LinkService.instance?.applyVideoSettings() }
        ui.choice(c, getString(R.string.set_touch), listOf("single" to getString(R.string.touch_single), "multi" to getString(R.string.touch_multi)),
            if (st.touchMode == "multi") "multi" else "single") { st.touchMode = it }
        ui.button(c, getString(R.string.btn_profiles)) { startActivity(Intent(this, ProfilesActivity::class.java)) }

        // Audio
        c = ui.card(col, getString(R.string.sec_audio))
        ui.slider(c, getString(R.string.vol_media), 0, 100, (st.gainMedia * 100).toInt(), ::pct) { st.gainMedia = it / 100f; audioChanged() }
        ui.slider(c, getString(R.string.vol_navi), 0, 100, (st.gainNavi * 100).toInt(), ::pct) { st.gainNavi = it / 100f; audioChanged() }
        ui.slider(c, getString(R.string.vol_assistant), 0, 100, (st.gainAssistant * 100).toInt(), ::pct) { st.gainAssistant = it / 100f; audioChanged() }
        ui.slider(c, getString(R.string.vol_call), 0, 100, (st.gainCall * 100).toInt(), ::pct) { st.gainCall = it / 100f; audioChanged() }
        ui.slider(c, getString(R.string.vol_alert), 0, 100, (st.gainAlert * 100).toInt(), ::pct) { st.gainAlert = it / 100f; audioChanged() }
        ui.slider(c, getString(R.string.set_duck), 0, 100, (st.duckLevel * 100).toInt(), ::pct) { st.duckLevel = it / 100f; audioChanged() }
        ui.slider(c, getString(R.string.set_prebuffer), 40, 300, st.audioPrebufferMs, { "$it ms" }) { st.audioPrebufferMs = it; audioChanged() }
        ui.switch(c, getString(R.string.set_follow_dongle_vol), st.followDongleVolume, getString(R.string.hint_follow_dongle_vol)) { st.followDongleVolume = it; audioChanged() }
        ui.switch(c, getString(R.string.set_force_audiotrack), st.forceAudioTrack, getString(R.string.hint_force_audiotrack)) { st.forceAudioTrack = it; audioChanged() }

        // Microphone
        c = ui.card(col, getString(R.string.sec_mic))
        ui.choice(c, getString(R.string.set_mic_source), listOf("car" to getString(R.string.mic_car), "box" to getString(R.string.mic_box)), st.micSource) {
            st.micSource = it; restart("mic source")
        }
        ui.switch(c, getString(R.string.set_aec), st.micAec) { st.micAec = it }
        ui.switch(c, getString(R.string.set_ns), st.micNs) { st.micNs = it }
        ui.switch(c, getString(R.string.set_agc), st.micAgc) { st.micAgc = it }
        ui.slider(c, getString(R.string.set_mic_gain), 50, 400, (st.micGain * 100).toInt(), ::pct) { st.micGain = it / 100f }
        ui.row(c, getString(R.string.mic_effects_available), MicCapture.effectsAvailable())
        micLevelView = ui.row(c, getString(R.string.mic_level), "—")
        ui.button(c, getString(R.string.btn_mic_test)) {
            Toast.makeText(this, getString(R.string.mic_test_running), Toast.LENGTH_SHORT).show()
            MicTest(MicCapture.Options(st.micAec, st.micNs, st.micAgc, st.micGain),
                { lvl -> runOnUiThread { micLevelView?.text = bar(lvl) } },
                { fx -> runOnUiThread { Toast.makeText(this, getString(R.string.mic_test_done, fx), Toast.LENGTH_LONG).show() } }).run()
        }

        // Keys
        c = ui.card(col, getString(R.string.sec_keys))
        ui.button(c, getString(R.string.btn_key_learn)) { startActivity(Intent(this, KeyLearnActivity::class.java)) }
        ui.button(c, getString(R.string.btn_accessibility)) { startActivity(Intent(SysSettings.ACTION_ACCESSIBILITY_SETTINGS)) }
        c.addView(ui.text(getString(R.string.hint_accessibility), 14f, dim = true))

        // UI
        c = ui.card(col, getString(R.string.sec_ui))
        ui.choice(c, getString(R.string.set_language), listOf("de" to "Deutsch", "en" to "English", "system" to getString(R.string.lang_system)), st.language) {
            st.language = it; LinkService.instance?.refreshNotification(); recreate()
        }
        ui.choice(c, getString(R.string.set_theme), listOf("auto" to getString(R.string.theme_auto), "day" to getString(R.string.theme_day), "night" to getString(R.string.theme_night)), st.themeMode) {
            st.themeMode = it; Night.evaluate()
        }
        ui.choice(c, getString(R.string.set_night_source), listOf("auto" to getString(R.string.ns_auto), "sensor" to getString(R.string.ns_sensor),
            "time" to getString(R.string.ns_time), "system" to getString(R.string.ns_system)), st.nightSource) { st.nightSource = it; Night.evaluate() }
        timeRow(c, getString(R.string.set_day_start), st.dayStartMin) { st.dayStartMin = it; Night.evaluate() }
        timeRow(c, getString(R.string.set_night_start), st.nightStartMin) { st.nightStartMin = it; Night.evaluate() }
        ui.switch(c, getString(R.string.set_sync_night), st.syncNightToPhone) { st.syncNightToPhone = it }
        ui.choice(c, getString(R.string.set_effects), listOf("auto" to getString(R.string.fx_auto, getString(levelName(Glass.autoLevel(this)))),
            "off" to getString(R.string.fx_off), "reduced" to getString(R.string.fx_reduced), "full" to getString(R.string.fx_full)), st.effectLevel) {
            st.effectLevel = it; rerender()
        }
        ui.switch(c, getString(R.string.set_immersive), st.immersive) { st.immersive = it }
        ui.switch(c, getString(R.string.set_keep_screen_on), st.keepScreenOn) { st.keepScreenOn = it }

        // Design of the home pages
        c = ui.card(col, getString(R.string.sec_design))
        val accentNames = resources.getStringArray(R.array.accent_names)
        ui.choice(c, getString(R.string.set_accent), listOf("auto" to getString(R.string.accent_auto)) +
            Glass.accents.mapIndexed { i, (k, _) -> k to accentNames.getOrElse(i) { k } }, st.accent) {
            st.accent = it
            Glass.accentOverride = Glass.accents.firstOrNull { a -> a.first == it }?.second
            rerender()
        }
        ui.switch(c, getString(R.string.set_move_blobs), st.moveBlobs) { st.moveBlobs = it; rerender() }
        ui.switch(c, getString(R.string.set_glass_icons), st.glassIcons) { st.glassIcons = it; rerender() }
        ui.choice(c, getString(R.string.set_icon_pack), listOf("" to getString(R.string.icon_pack_none)) +
            (IconImport.info(this)?.let { listOf(IconImport.ID to tr("Importiert: ", "Imported: ") + it[0]) } ?: emptyList()) +
            IconPack.installed(this).map { it.first to it.second }, st.iconPack) { st.iconPack = it }
        val packs = IconPack.installed(this)
        IconImport.info(this)?.let { ui.row(c, tr("Importierte Icons", "Imported icons"), "${it[0]} · ${it[2]} Icons") }
        if (packs.isNotEmpty()) ui.button(c, tr("Icon-Pack importieren (danach ohne Pack-App)", "Import icon pack (then no pack app needed)")) {
            android.app.AlertDialog.Builder(this).setTitle(tr("Welches Icon-Pack?", "Which icon pack?"))
                .setItems(packs.map { it.second }.toTypedArray()) { _, i ->
                    val (pkg, label) = packs[i]
                    android.widget.Toast.makeText(this, tr("Importiere …", "Importing …"), android.widget.Toast.LENGTH_SHORT).show()
                    IconImport.run(this, pkg, label, AppCatalog.cached() ?: emptyList()) { n ->
                        runOnUiThread {
                            if (n >= 0) { st.iconPack = IconImport.ID; AppCatalog.clearIconCache(); rerender() }
                            android.widget.Toast.makeText(this, if (n >= 0) tr("$n Icons übernommen. Die Pack-App kann jetzt deinstalliert werden.", "$n icons imported. The pack app can be uninstalled now.")
                                else tr("Import fehlgeschlagen", "Import failed"), android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        ui.switch(c, getString(R.string.set_icon_watercolor), st.iconWatercolor) { st.iconWatercolor = it }
        ui.buttonRow(c, getString(R.string.btn_wallpaper_pick) to { pickWallpaper() },
            getString(R.string.btn_wallpaper_clear) to { st.wallpaperUri = ""; Wallpaper.forget(); rerender() })
        ui.text(getString(R.string.hint_wallpaper), 14f, dim = true).also { c.addView(it) }

        // Home screen pages: DSP app (chosen from the installed apps), speedometer, hidden apps
        c = ui.card(col, getString(R.string.sec_launcher))
        val apps = AppCatalog.dspCandidates(this, st.dspPackage)
        ui.choice(c, getString(R.string.set_dsp_app), listOf("" to getString(R.string.dsp_not_chosen)) +
            apps.map { it.pkg to "${it.label} (${it.pkg})" }, st.dspPackage) { st.dspPackage = it; rerender() }
        ui.row(c, getString(R.string.embed_stage, ""), EmbedProbe.summary())
        AppCatalog.dsp(this, st.dspPackage)?.let { dsp ->
            ui.button(c, getString(R.string.btn_embed_test)) { EmbedProbe.run(this, dsp) { rerender() } }
        }
        ui.choice(c, getString(R.string.set_gauge), GaugeDesigns.ids.map {
            it to when (it) { "digital" -> getString(R.string.gauge_digital); "minimal" -> getString(R.string.gauge_minimal); "rpm" -> tr("Drehzahl (OBD2)", "Rev counter (OBD2)"); else -> getString(R.string.gauge_analog) }
        }, st.gaugeDesign) { st.gaugeDesign = it }
        c.addView(ui.text(getString(R.string.hint_gauge), 14f, dim = true))
        val hidden = AppLists.parse(st.hiddenApps)
        ui.row(c, getString(R.string.set_hidden_apps), if (hidden.isEmpty()) getString(R.string.hidden_none) else "${hidden.size}")
        hidden.forEach { pkg ->
            val label = AppCatalog.find(this, pkg)?.label ?: pkg
            ui.button(c, "$label  ✕") { st.hiddenApps = AppLists.join(hidden - pkg); rerender() }
        }
        if (hidden.isNotEmpty()) c.addView(ui.text(getString(R.string.hidden_hint), 14f, dim = true))
        c.addView(ui.text(getString(R.string.hint_pages_aa), 14f, dim = true))

        // Phase 10: dimming by the sun
        c = ui.card(col, tr("Helligkeit nach Sonnenstand", "Brightness by the sun"))
        ui.switch(c, tr("Automatisch dimmen", "Dim automatically"), st.autoDim,
            tr("Tag/Nacht-Quelle „Automatisch“ nutzt ohne Lichtsensor den Sonnenstand (GPS, sonst letzte Position, sonst feste Zeiten).",
                "Day/night source \"Automatic\" uses the sun without a light sensor.")) { st.autoDim = it; Night.evaluate() }
        ui.slider(c, tr("Helligkeit Tag", "Brightness day"), 10, 100, st.dimDayPct, ::pct) { st.dimDayPct = it; Night.evaluate() }
        ui.slider(c, tr("Helligkeit Nacht", "Brightness night"), 5, 100, st.dimNightPct, ::pct) { st.dimNightPct = it; Night.evaluate() }
        ui.slider(c, tr("Versatz (Minuten)", "Offset (minutes)"), -60, 60, st.dimOffsetMin, { "$it min" }) { st.dimOffsetMin = it; Night.evaluate() }
        ui.row(c, tr("Steuerung", "Control"), AutoDim.summary())
        c.addView(ui.text(tr("Mond/Sonne oben rechts tippen: Tag/Nacht umschalten bis zum nächsten Sonnen-Wechsel.",
            "Tap moon/sun top right: switch until the next sun change."), 14f, dim = true))

        // Phase 10: OBD2
        c = ui.card(col, "OBD2 (ELM327)")
        ui.switch(c, tr("OBD2 verwenden", "Use OBD2"), st.obdEnabled) { st.obdEnabled = it; if (it) ObdManager.start() else ObdManager.stop(); rerender() }
        ui.choice(c, tr("Verbindung", "Connection"), listOf("mock" to tr("Simulator (ohne Adapter)", "Simulator"), "bt" to "Bluetooth", "wifi" to "WLAN"), st.obdTransport) {
            st.obdTransport = it
            if (it == "bt" && !ObdManager.hasBtPermission(this) && Build.VERSION.SDK_INT >= 31) requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 31)
            if (st.obdEnabled) ObdManager.start(); rerender()
        }
        if (st.obdTransport == "bt") {
            val bonded = runCatching {
                @Suppress("MissingPermission")
                getSystemService(android.bluetooth.BluetoothManager::class.java).adapter.bondedDevices.map { it.address to "${it.name} (${it.address})" }
            }.getOrDefault(emptyList())
            ui.choice(c, tr("Adapter (in Android gekoppelt)", "Adapter (paired in Android)"), listOf("" to "—") + bonded, st.obdAddress) {
                st.obdAddress = it; if (st.obdEnabled) ObdManager.start()
            }
            ui.button(c, tr("Adapter suchen und koppeln …", "Find and pair adapter …"), accent = true) { BtScanDialog.open(this) { obdPicked(it) } }
            // Status-Bildschirm des Kopplungs-Automaten (live aus PairStatus):
            val stInfo = if (PairStatus.detail.isEmpty()) PairStatus.stateLabel else "${PairStatus.stateLabel} – ${PairStatus.detail.take(80)}"
            c.addView(ui.text(tr("Kopplungs-Status", "Pairing status") + ": $stInfo", 14f, dim = true))
            // Manuelles Aufräumen: funktioniert auch ohne gewählten Adapter und auf
            // Radios ohne System-Bluetooth-Einstellungen – dann werden alle gekoppelten
            // Geräte zum Löschen angeboten.
            val deleteBond: (String) -> Unit = { a ->
                AppLog.i("obdpair", "Alte Kopplung $a wird gelöscht (manuell)")
                val removed = AndroidBtPair.removeBond(a)
                PairMemory.forget(st, a); PairRegistry.forget(a); PairStatus.reset()
                val still = runCatching {
                    @Suppress("MissingPermission")
                    getSystemService(android.bluetooth.BluetoothManager::class.java).adapter.bondedDevices.any { it.address == a }
                }.getOrDefault(false)
                Toast.makeText(this, when {
                    removed -> "Kopplung gelöscht – bitte neu koppeln."
                    still -> "Der Bond ließ sich auf dieser ROM nicht entfernen. Bitte Log-Export (USB-Stick) machen und mitschicken."
                    else -> "Kein Bond gefunden – Gedächtnis trotzdem geleert."
                }, Toast.LENGTH_LONG).show()
                rerender()
            }
            ui.button(c, tr("Alte Kopplung löschen", "Remove old pairing")) {
                val addr = st.obdAddress
                when {
                    addr.isEmpty() && bonded.isEmpty() -> Toast.makeText(this, "Keine gekoppelten Geräte gefunden.", Toast.LENGTH_SHORT).show()
                    addr.isEmpty() -> android.app.AlertDialog.Builder(this)
                        .setTitle(tr("Welche Kopplung löschen?", "Which pairing to remove?"))
                        .setItems(bonded.map { it.second }.toTypedArray()) { _, idx -> deleteBond(bonded[idx].first) }
                        .show()
                    else -> deleteBond(addr)
                }
            }
            ui.button(c, tr("Android-Geräteauswahl (Alternative)", "Android device chooser (alternative)")) {
                if (Build.VERSION.SDK_INT >= 31 && !ObdManager.hasBtPermission(this)) { requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 31); return@button }
                BtPick.start(this, 42) { addr ->
                    if (addr != null) obdPicked(addr)
                    else Toast.makeText(this, "Auf diesem Radio ist keine Geräteauswahl verfügbar – bitte die Schaltfläche „Adapter suchen und koppeln …“ nutzen.", Toast.LENGTH_LONG).show()
                }
            }
            c.addView(ui.text(tr("Zündung an, Adapter im OBD-Stecker. Name meist „OBDII“, „V-LINK“ oder „Vgate“; PIN meist 1234 oder 0000.",
                "Ignition on, adapter plugged in. Usually named OBDII / V-LINK / Vgate; PIN usually 1234 or 0000."), 14f, dim = true))
            ui.button(c, tr("Bluetooth-Einstellungen öffnen", "Open Bluetooth settings")) {
                // Auf Radios ohne System-Bluetooth-Menü fehlt die Activity – dann ist die
                // Meldung ehrlich, statt einem Absturz: alles geht in dieser App.
                val ok = runCatching { startActivity(Intent(SysSettings.ACTION_BLUETOOTH_SETTINGS)) }.isSuccess
                if (!ok) Toast.makeText(this, "Dieses Radio hat keine System-Bluetooth-Einstellungen – Suchen, Koppeln, Löschen und Status gehen alle in dieser App.", Toast.LENGTH_LONG).show()
            }
        }
        if (st.obdTransport == "wifi") {
            val r = ui.row(c, tr("Adresse", "Address"), st.obdAddress.ifEmpty { "192.168.0.10:35000" })
            (r.parent as android.view.View).setOnClickListener { ui.ask("host:port", st.obdAddress.ifEmpty { "192.168.0.10:35000" }) { v -> st.obdAddress = v; r.text = v; if (st.obdEnabled) ObdManager.start() } }
        }
        ui.choice(c, tr("Kraftstoff", "Fuel"), listOf("petrol" to tr("Benzin", "Petrol"), "diesel" to "Diesel"), if (st.fuelDiesel) "diesel" else "petrol") { st.fuelDiesel = it == "diesel" }
        ui.slider(c, tr("Hubraum", "Displacement"), 8, 40, (st.engineLitres * 10).toInt(), { "%.1f l".format(it / 10f) }) { st.engineLitres = it / 10f }
        c.addView(ui.text(tr("Nur lesend: NeoKit schreibt nichts ins Fahrzeug. Einzige Ausnahme: Fehlercodes löschen nach doppelter Bestätigung.",
            "Read only. The only exception: clearing trouble codes after double confirmation."), 14f, dim = true))

        // Phase 11: phone bridge
        c = ui.card(col, tr("Handy-Brücke", "Phone bridge"))
        ui.switch(c, tr("Brücke aktiv", "Bridge on"), st.bridgeEnabled,
            tr("Das Handy (App „Radio-Brücke“) liefert Wetter. Das Radio sendet dafür eine grobe Position (≈1 km), nur an das gekoppelte Handy.",
                "The phone app delivers weather; the radio sends a coarse position (≈1 km) to the paired phone only.")) {
            st.bridgeEnabled = it
            if (it && !BridgeService.hasPermission(this) && Build.VERSION.SDK_INT >= 31) requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 32)
            if (it) BridgeService.start() else BridgeService.stop()
            rerender()
        }
        if (st.bridgeEnabled) {
            val bonded = runCatching {
                @Suppress("MissingPermission")
                BridgeService.adapter(this)!!.bondedDevices.map { it.address to "${it.name} (…${it.address.takeLast(5)})" }
            }.getOrDefault(emptyList())
            ui.choice(c, tr("Handy", "Phone"), listOf("" to tr("erstes Handy mit richtigem Code", "first phone with the right code")) + bonded, st.bridgePhone) { st.bridgePhone = it }
            val code = ui.text("", 30f, bold = true).apply { setTextColor(Hue.ORANGE) }
            val stat = ui.row(c, tr("Zustand", "State"), BridgeService.statusText())
            c.addView(code)
            val upd = object : Runnable {
                override fun run() {
                    if (code.tag == "done") return
                    val pc = BridgeService.pairCode
                    code.text = if (pc != null) tr("Kopplungs-Code: ", "Pairing code: ") + pc.chunked(3).joinToString(" ") else ""
                    code.visibility = if (pc != null) View.VISIBLE else View.GONE
                    stat.text = BridgeService.statusText()
                    code.postDelayed(this, 1000)
                }
            }
            code.post(upd)
            code.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}
                override fun onViewDetachedFromWindow(v: View) { v.removeCallbacks(upd); v.tag = "done" }
            })
            ui.row(c, "Bluetooth", BridgeService.capabilities(this))
            ui.switch(c, tr("Internet über das Handy (Brücke)", "Internet through the phone (bridge)"), st.netViaPhone,
                tr("Alle Apps am Radio gehen über Bluetooth ins Internet des Handys (VPN, gemessen ca. 0,6 MBit/s, mobile Daten). Nur wenn das Radio kein eigenes Internet hat. Am Handy „Internet fürs Radio teilen“ einschalten.",
                    "All radio apps use the phone's internet via Bluetooth (VPN, measured ~0.6 Mbit/s, mobile data). Only when the radio has no internet of its own.")) { on ->
                st.netViaPhone = on
                if (on) NetVpn.consent(this)?.let { startActivityForResult(it, 41) }
                BridgeService.setNet(on)
            }
            ui.row(c, tr("Internet über Handy", "Internet via phone"), NetVpn.info + " · " + BridgeService.netInfo +
                (NetVpn.stack?.let { " · ${it.flowCount} Verbindungen" } ?: ""))
            ui.button(c, tr("Internet vom Handy über Bluetooth …", "Internet from the phone via Bluetooth …")) {
                android.app.AlertDialog.Builder(this).setTitle(tr("Internet über Bluetooth (Tethering)", "Internet via Bluetooth tethering"))
                    .setMessage(tr("Android kann das selbst, NeoKit muss dafür nichts weiterleiten:\n\n" +
                        "1. Handy: App „Radio-Brücke“ › „Bluetooth-Tethering öffnen“ und einschalten.\n" +
                        "2. Radio: Bluetooth-Einstellungen › Zahnrad beim Handy › „Internetzugriff“ einschalten.\n" +
                        "3. Danach steht hier „Internet am Radio: ja“ und das Wetter kommt auch ohne Handy-App.\n\n" +
                        "Hinweis: etwa 1–2 MBit/s, reicht für Wetter, Karten-Updates und Musik-Metadaten. Manche Handys schalten das Tethering nach einem Neustart wieder aus. " +
                        "Klappt nur, wenn das Radio den Android-Bluetooth-Stack nutzt (Diagnose › Bluetooth).",
                        "1. Phone: Radio-Bridge app › open Bluetooth tethering, switch it on.\n2. Radio: Bluetooth settings › gear next to the phone › Internet access on.\n" +
                        "About 1–2 Mbit/s. Some phones switch tethering off after a reboot."))
                    .setPositiveButton(tr("Bluetooth-Einstellungen", "Bluetooth settings")) { _, _ -> startActivity(Intent(SysSettings.ACTION_BLUETOOTH_SETTINGS)) }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }
            ui.button(c, tr("Kopplung vergessen", "Forget pairing")) {
                ui.confirm(tr("Kopplung vergessen?", "Forget pairing?"), tr("Das Handy muss danach den Code neu eingeben.", "The phone must enter the code again.")) { BridgeService.forget(); rerender() }
            }
            ui.button(c, tr("Bluetooth-Einstellungen öffnen", "Open Bluetooth settings")) {
                // Auf Radios ohne System-Bluetooth-Menü fehlt die Activity – dann ist die
                // Meldung ehrlich, statt einem Absturz: alles geht in dieser App.
                val ok = runCatching { startActivity(Intent(SysSettings.ACTION_BLUETOOTH_SETTINGS)) }.isSuccess
                if (!ok) Toast.makeText(this, "Dieses Radio hat keine System-Bluetooth-Einstellungen – Suchen, Koppeln, Löschen und Status gehen alle in dieser App.", Toast.LENGTH_LONG).show()
            }
        }

        // Phase 10/11: weather
        c = ui.card(col, tr("Wetter", "Weather"))
        ui.switch(c, tr("Direkt abrufen, wenn das Radio Internet hat", "Fetch directly when the radio has internet"), st.weatherDirect) { st.weatherDirect = it }
        ui.row(c, tr("Internet am Radio", "Internet on the radio"), ui.yes(WeatherCache.hasInternet(this)))

        // Start
        c = ui.card(col, getString(R.string.sec_start))
        ui.switch(c, getString(R.string.set_autostart), st.autostart, getString(R.string.hint_autostart)) { st.autostart = it }
        ui.switch(c, getString(R.string.set_launcher), st.launcherMode, getString(R.string.hint_launcher)) { on ->
            st.launcherMode = on
            setLauncher(on)
        }
        val writeOk = SystemWrite.granted(this)
        ui.row(c, getString(R.string.write_settings_row), ui.yes(writeOk))
        if (!writeOk) ui.button(c, getString(R.string.write_settings_open)) { SystemWrite.open(this) }
        val overlayOk = Build.VERSION.SDK_INT < 23 || SysSettings.canDrawOverlays(this)
        ui.row(c, getString(R.string.overlay_permission), ui.yes(overlayOk))
        if (!overlayOk) ui.button(c, getString(R.string.btn_overlay)) {
            startActivity(Intent(SysSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }

        // Diagnostics
        c = ui.card(col, getString(R.string.sec_diag))
        ui.switch(c, getString(R.string.set_verbose), st.logVerbose) { st.logVerbose = it; AppLog.verbose = it }
        ui.row(c, getString(R.string.version), BuildConfigShim.versionName(this))
    }

    private fun timeRow(parent: android.view.ViewGroup, label: String, minutes: Int, set: (Int) -> Unit) {
        val v = ui.row(parent, label, "%02d:%02d".format(minutes / 60, minutes % 60))
        (v.parent as android.view.View).setOnClickListener {
            android.app.TimePickerDialog(this, { _, h, m -> set(h * 60 + m); v.text = "%02d:%02d".format(h, m) }, minutes / 60, minutes % 60, true).show()
        }
    }

    private fun levelName(l: Glass.Level) = when (l) { Glass.Level.OFF -> R.string.fx_off; Glass.Level.REDUCED -> R.string.fx_reduced; Glass.Level.FULL -> R.string.fx_full }

    private fun bar(level: Float): String {
        val n = (level * 40).toInt().coerceIn(0, 20)
        return "▮".repeat(n) + "▯".repeat(20 - n)
    }

    private fun setLauncher(on: Boolean) {
        packageManager.setComponentEnabledSetting(ComponentName(this, "app.neokit.ui.HomeAlias"),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP)
        if (on) runCatching { startActivity(Intent(SysSettings.ACTION_HOME_SETTINGS)) }
            .onFailure { Toast.makeText(this, getString(R.string.launcher_choose_manually), Toast.LENGTH_LONG).show() }
    }

    override fun onResume() {
        super.onResume()
        DongleState.observe { micLevelView?.let { if (DongleState.micActive) it.text = bar(DongleState.micLevel) } }.also { unobs = it }
    }

    private var unobs: (() -> Unit)? = null

    override fun onPause() {
        unobs?.invoke()
        super.onPause()
    }
}
