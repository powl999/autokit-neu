package app.neokit.link

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.neokit.R
import app.neokit.protocol.Json
import app.neokit.protocol.LinkStateMachine
import org.json.JSONObject

/** Everything the UI shows about the link. Written on the link thread, observed on the main thread. */
object DongleState {
    data class Phone(val mac: String, val name: String, val type: String)

    @Volatile var state: LinkStateMachine.State = LinkStateMachine.State.Stopped
    @Volatile var transport = "usb"
    @Volatile var usbInfo = ""
    @Volatile var firmware = ""
    @Volatile var btName = ""
    @Volatile var wifiName = ""
    @Volatile var productType = ""
    @Volatile var hwVersion = ""
    @Volatile var boxRaw = ""
    @Volatile var pairedPhones: List<Phone> = emptyList()
    @Volatile var phoneModel = ""
    @Volatile var phoneName = ""
    @Volatile var phoneMac = ""
    @Volatile var linkType = ""
    @Volatile var phase = -1
    /** Wi-Fi channel the dongle reports in its BoxSettings (36 = 5 GHz, 1–14 = 2.4 GHz); 0 = not reported. */
    @Volatile var wifiChannel = 0
    /** The session runs on 2.4 GHz because no picture came over 5 GHz (StallPolicy). */
    @Volatile var bandAuto24g = false
    @Volatile var lastCommand = ""
    @Volatile var decoderName = ""
    @Volatile var decoderLowLatency = false
    @Volatile var videoW = 0
    @Volatile var videoH = 0
    /** Size NeoKit asked the dongle for (Open); AA draws its UI centered at this size. */
    @Volatile var requestedW = 0
    @Volatile var requestedH = 0
    @Volatile var audioSinks = arrayOfNulls<String>(5)
    @Volatile var activeRoles = BooleanArray(5)
    @Volatile var micActive = false
    @Volatile var micLevel = 0f
    @Volatile var mediaTitle = ""
    @Volatile var mediaArtist = ""
    @Volatile var mediaApp = ""
    @Volatile var lastError = ""
    @Volatile var cpuTemp = ""

    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()
    private val scheduled = java.util.concurrent.atomic.AtomicBoolean(false)
    private val fire = Runnable { scheduled.set(false); listeners.toList().forEach { it() } }

    fun observe(l: () -> Unit): () -> Unit {
        main.post { listeners += l; l() }
        return { main.post { listeners -= l } }
    }

    /** Coalesced change notification (max ~20/s). */
    fun changed() {
        if (scheduled.compareAndSet(false, true)) main.postDelayed(fire, 50)
    }

    fun clearSession() {
        phoneModel = ""; phoneName = ""; phoneMac = ""; linkType = ""; phase = -1
        videoW = 0; videoH = 0; activeRoles = BooleanArray(5); micActive = false
        mediaTitle = ""; mediaArtist = ""; mediaApp = ""
        changed()
    }

    /** BoxSettings JSON from the dongle: two shapes (box info at start, phone info on connect). */
    fun applyBoxSettings(json: String) {
        boxRaw = json
        try {
            val o = JSONObject(json)
            if (o.has("productType")) productType = o.optString("productType")
            if (o.has("hwVersion")) hwVersion = o.optString("hwVersion")
            if (o.has("MDLinkType")) linkType = o.optString("MDLinkType")
            if (o.has("MDModel")) phoneModel = o.optString("MDModel")
            if (o.has("btName")) phoneName = o.optString("btName")
            if (o.has("btMacAddr")) phoneMac = o.optString("btMacAddr")
            if (o.has("cpuTemp")) cpuTemp = o.optString("cpuTemp")
            if (o.has("WiFiChannel")) wifiChannel = o.optInt("WiFiChannel")
            val list = o.optJSONArray("DevList")
            if (list != null) {
                pairedPhones = (0 until list.length()).map {
                    val d = list.getJSONObject(it)
                    Phone(d.optString("id"), d.optString("name"), d.optString("type"))
                }
            }
        } catch (e: Exception) {
            // firmware puts raw tabs/newlines into the JSON; fall back to the flat extractor
            val m = Json.flat(json)
            m["MDModel"]?.let { phoneModel = it }
            m["btName"]?.let { phoneName = it }
            m["btMacAddr"]?.let { phoneMac = it }
            m["MDLinkType"]?.let { linkType = it }
            m["productType"]?.let { productType = it }
            m["WiFiChannel"]?.let { wifiChannel = it.toIntOrNull() ?: 0 }
        }
        changed()
    }

    /** "5 GHz (Kanal 36)" as reported by the dongle, plus how the band was chosen. */
    fun bandText(ctx: Context): String {
        if (wifiChannel <= 0) return "—"
        val band = if (wifiChannel <= 14) R.string.band_24g else R.string.band_5g
        return ctx.getString(band) + " (" + ctx.getString(R.string.band_channel, wifiChannel) + ")" +
            if (bandAuto24g) " – " + ctx.getString(R.string.band_auto) else ""
    }

    fun applyMedia(json: String) {
        try {
            val o = JSONObject(json)
            if (o.has("MediaSongName")) mediaTitle = o.optString("MediaSongName")
            if (o.has("MediaArtistName")) mediaArtist = o.optString("MediaArtistName")
            if (o.has("MediaAPPName")) mediaApp = o.optString("MediaAPPName")
            changed()
        } catch (_: Exception) {
        }
    }
}
