package app.neokit.core

import android.content.Context
import android.content.SharedPreferences
import app.neokit.protocol.KeyMap
import app.neokit.protocol.VehicleProfile
import org.json.JSONArray
import org.json.JSONObject
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** Typed app settings (SharedPreferences). Read on any thread; listeners fire on the caller's thread. */
class Settings(ctx: Context) {
    val prefs: SharedPreferences = ctx.getSharedPreferences("neokit", Context.MODE_PRIVATE)

    private fun str(def: String) = object : ReadWriteProperty<Any, String> {
        override fun getValue(thisRef: Any, property: KProperty<*>) = prefs.getString(property.name, def) ?: def
        override fun setValue(thisRef: Any, property: KProperty<*>, value: String) = prefs.edit().putString(property.name, value).apply()
    }
    private fun bool(def: Boolean) = object : ReadWriteProperty<Any, Boolean> {
        override fun getValue(thisRef: Any, property: KProperty<*>) = prefs.getBoolean(property.name, def)
        override fun setValue(thisRef: Any, property: KProperty<*>, value: Boolean) = prefs.edit().putBoolean(property.name, value).apply()
    }
    private fun int(def: Int) = object : ReadWriteProperty<Any, Int> {
        override fun getValue(thisRef: Any, property: KProperty<*>) = prefs.getInt(property.name, def)
        override fun setValue(thisRef: Any, property: KProperty<*>, value: Int) = prefs.edit().putInt(property.name, value).apply()
    }
    private fun float(def: Float) = object : ReadWriteProperty<Any, Float> {
        override fun getValue(thisRef: Any, property: KProperty<*>) = prefs.getFloat(property.name, def)
        override fun setValue(thisRef: Any, property: KProperty<*>, value: Float) = prefs.edit().putFloat(property.name, value).apply()
    }

    // UI
    var language by str("de")                 // system | de | en
    var themeMode by str("auto")              // auto | day | night
    var nightSource by str("auto")            // auto | system | sensor | time
    var dayStartMin by int(7 * 60)
    var nightStartMin by int(19 * 60)
    var effectLevel by str("auto")            // auto | off | reduced | full
    var immersive by bool(true)
    var keepScreenOn by bool(true)
    var launcherMode by bool(false)
    // Launcher pages
    /** Package of the radio's sound/DSP app on the "Klang" page; empty = not chosen yet (settings, list of installed apps). */
    var dspPackage by str("")
    /** Packages on top of the "Apps" page, separated by '|'. */
    var favouriteApps by str("")
    /** Packages hidden from the "Apps" page, separated by '|'. */
    var hiddenApps by str("")
    /** Speedometer design: analog, digital, minimal (GaugeDesigns). */
    var gaugeDesign by str("analog")
    // Phase 10: dimming by the sun
    /** Screen brightness follows day/night (system brightness if allowed, else only the app window). */
    var autoDim by bool(true)
    var dimDayPct by int(100)
    var dimNightPct by int(35)
    /** Moves sunrise/sunset events (minutes, + = later). */
    var dimOffsetMin by int(0)
    /** Last known position, rounded to ~1 km ("lat,lon"); used without a current fix. */
    var lastPosition by str("")
    // Phase 10: OBD2 (ELM327)
    var obdEnabled by bool(false)
    /** mock | bt | wifi */
    var obdTransport by str("mock")
    /** BT MAC address or "host:port" for WLAN adapters. */
    var obdAddress by str("")
    var fuelDiesel by bool(false)
    var engineLitres by float(1.4f)
    /** Average consumption for the range estimate (l/100 km) when OBD gives none. */
    var consumptionL100 by float(7.0f)
    /** Safety note for the acceleration timer was shown at least once. */
    var accelWarned by bool(false)
    /** Weather straight from the internet when the radio has a connection. */
    var weatherDirect by bool(true)
    // Phase 11: phone bridge
    var bridgeEnabled by bool(false)
    var netViaPhone by bool(false)      // internet for the radio through the bridge (VPN)
    var zlinkMode by str("button")      // without dongle: "off", "button", "auto"
    var zlinkPkg by str("")             // chosen direct-connection app, "" = find by name
    var bridgePhone by str("")          // MAC of the paired phone; "" = the first phone that pairs with the code
    var radioId by str("")
    var autostart by bool(true)
    var syncNightToPhone by bool(true)
    // Design
    /** Chosen accent colour for buttons and the dock (Glass.accents); empty/"auto" = blue. */
    var accent by str("auto")
    /** Own background picture (content URI); empty = colour gradient with blobs. */
    var wallpaperUri by str("")
    /** The colour blobs of the home pages move (still on weak devices). */
    var moveBlobs by bool(true)
    /** App icons on frosted glass tiles (one look for all icons). */
    var glassIcons by bool(true)
    /** Installed icon pack (package) for the app list; empty = own uniform tiles. */
    var iconPack by str("")
    /** Icon pack symbols on a watercolour wash. */
    var iconWatercolor by bool(true)
    /** Own wash colour per app: "pkg=#RRGGBB|..."; missing = from the original icon. */
    var iconColors by str("")

    // Link
    // GlassDrive (own phone UI streamed to the radio)
    /** Which picture the car page shows; see [app.neokit.logic.GdMode]. Never both at once. */
    var gdMode by str("aa")                  // aa | glassdrive
    var gdCode by str("")                    // pairing code (Wi-Fi Direct passphrase + session key), made on first use
    var gdP2p by bool(true)                  // run the Wi-Fi Direct group
    var gdBand by int(0)                     // 0 auto, 1 = 2.4 GHz, 2 = 5 GHz
    var gdScale by int(100)                  // % of the radio density handed to the phone (bigger = larger UI)
    var gdDecoder by str("")                 // empty = system default
    var gdMaxKbps by int(8000)
    var gdLastW by int(0)
    var gdLastH by int(0)

    var transport by str("usb")               // usb | bridge | mock
    var bridgePort by int(7788)
    var boxName by str("NeoKit")
    var wifi5g by bool(true)
    var rightHandDrive by bool(false)
    var preferredPhone by str("")             // BT MAC, empty = dongle decides
    var silenceTimeoutS by int(0)             // 0 = off (dongle silence is normal when idle, see docs)
    /** auto = Android Auto as before; carplay = iPhone: no android_work_mode, pairing started after 15 s. */
    var phoneKind by str("auto")               // auto | carplay

    // Video
    var decoderName by str("")                // empty = system default
    var lowLatency by bool(true)
    var touchMode by str("auto")              // auto | single | multi
    var activeProfile by str("")

    // Audio
    var gainMedia by float(1f)
    var gainNavi by float(1f)
    var gainAssistant by float(1f)
    var gainCall by float(1f)
    var gainAlert by float(1f)
    var duckLevel by float(0.3f)
    var followDongleVolume by bool(false)
    var audioPrebufferMs by int(120)
    var forceAudioTrack by bool(false)

    // Mic
    var micSource by str("car")               // car | box
    var micAec by bool(true)
    var micNs by bool(true)
    var micAgc by bool(false)
    var micGain by float(1f)

    // Keys / diagnostics
    var keyMapText by str(KeyMap().serialize())
    var logVerbose by bool(false)

    fun gains() = floatArrayOf(gainMedia, gainNavi, gainAssistant, gainCall, gainAlert)

    fun keyMap(): KeyMap = KeyMap.parse(keyMapText)
    fun saveKeyMap(m: KeyMap) { keyMapText = m.serialize() }

    // Profiles
    fun profiles(): List<VehicleProfile> {
        val raw = prefs.getString("profilesJson", null) ?: return emptyList()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
        } catch (e: Exception) {
            AppLog.w("settings", "bad profiles json", e)
            emptyList()
        }
    }

    fun saveProfiles(list: List<VehicleProfile>) {
        val a = JSONArray()
        list.forEach { a.put(toJson(it)) }
        prefs.edit().putString("profilesJson", a.toString()).apply()
    }

    fun currentProfile(): VehicleProfile? {
        val all = profiles()
        return all.firstOrNull { it.id == activeProfile } ?: all.firstOrNull()
    }

    private fun toJson(p: VehicleProfile) = JSONObject().apply {
        put("id", p.id); put("name", p.name); put("width", p.width); put("height", p.height)
        put("fps", p.fps); put("dpi", p.dpi)
        put("marginL", p.marginLeft); put("marginT", p.marginTop); put("marginR", p.marginRight); put("marginB", p.marginBottom)
        p.aaWidth?.let { put("aaWidth", it) }; p.aaHeight?.let { put("aaHeight", it) }
        put("note", p.note)
    }

    private fun fromJson(o: JSONObject) = VehicleProfile(
        id = o.getString("id"), name = o.optString("name", "Profil"),
        width = o.getInt("width"), height = o.getInt("height"), fps = o.optInt("fps", 30), dpi = o.optInt("dpi", 160),
        marginLeft = o.optInt("marginL"), marginTop = o.optInt("marginT"), marginRight = o.optInt("marginR"), marginBottom = o.optInt("marginB"),
        aaWidth = if (o.has("aaWidth")) o.getInt("aaWidth") else null,
        aaHeight = if (o.has("aaHeight")) o.getInt("aaHeight") else null,
        note = o.optString("note", ""),
    )
}
