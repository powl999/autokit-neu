package app.neokit.protocol

/** One vehicle/display profile. Margins are radio-screen pixels kept free (safe area) around the video. */
data class VehicleProfile(
    val id: String,
    val name: String,
    val width: Int,
    val height: Int,
    val fps: Int = 30,
    val dpi: Int = 160,
    val marginLeft: Int = 0,
    val marginTop: Int = 0,
    val marginRight: Int = 0,
    val marginBottom: Int = 0,
    val aaWidth: Int? = null,
    val aaHeight: Int? = null,
    val note: String = "",
) {
    fun toSession(base: SessionConfig): SessionConfig =
        base.copy(width = width, height = height, fps = fps, dpi = dpi, aaWidth = aaWidth, aaHeight = aaHeight)
}

/** What the app measured on the radio. Sizes in physical pixels of the current (landscape) orientation. */
data class DisplayFacts(
    val widthPx: Int,
    val heightPx: Int,
    val densityDpi: Int,
    val refreshHz: Float = 60f,
    val insetLeft: Int = 0,
    val insetTop: Int = 0,
    val insetRight: Int = 0,
    val insetBottom: Int = 0,
    /** Largest H.264 size the hardware decoder reports (0 = unknown). */
    val decoderMaxW: Int = 0,
    val decoderMaxH: Int = 0,
    val weakDevice: Boolean = false,
)

/** Rules measured with tools/pc against firmware 2025.10.15 + Android Auto 18.3 (docs/protokoll.md). */
object LayoutRules {
    /** Frame sizes Android Auto sends. */
    val standardSizes = listOf(800 to 480, 1280 to 720, 1920 to 1080)

    /**
     * Frame AA sends for a requested size: the smallest standard size that contains it; AA draws
     * its UI centered at the requested size. Measured: 800x480, 1024x600->1280x720, 1280x720,
     * 1280x800->1920x1080, 1920x720->1920x1080, 1920x1080.
     */
    fun frameFor(w: Int, h: Int): Pair<Int, Int>? = standardSizes.firstOrNull { it.first >= w && it.second >= h }

    /**
     * Smallest AA width in dp (= width * 160 / dpi) for the side-rail layout. Observed: rail on the
     * side at 1024, 1066, 1083 and 1280 dp, rail at the bottom at 853 dp (both split map + media).
     * Exact threshold between 853 and 1024 dp not measured -> null, no automatic dpi change.
     */
    var wideMinWidthDp: Int? = null

    fun widthDp(videoW: Int, dpi: Int) = videoW * 160 / dpi
}

/** Hint for the user; [code] maps to a localized string in the app. */
data class Note(val code: String, val args: List<Int> = emptyList())

data class Suggestion(val best: VehicleProfile, val alternatives: List<VehicleProfile>, val notes: List<Note>)

/**
 * Proposes profiles from the measured display. Pure function: unit-tested, no Android.
 *  - best: exactly the usable screen area, so AA's UI is shown 1:1 (the app cuts it out of the
 *    standard frame, see [VideoFit]); scaled down if the needed frame is too big for the decoder
 *    or a weak device
 *  - dpi keeps the UI as large as the radio's own UI
 * Profile.note is a code: auto, default160, aa800, aa720, aa720big, aa1080.
 */
object DisplayAdvisor {
    private fun even(v: Int) = v and 1.inv()

    fun suggest(d: DisplayFacts): Suggestion {
        val notes = ArrayList<Note>()
        val usableW = maxOf(d.widthPx, d.heightPx) - (d.insetLeft + d.insetRight).coerceAtLeast(0)
        val usableH = minOf(d.widthPx, d.heightPx) - (d.insetTop + d.insetBottom).coerceAtLeast(0)
        if (d.widthPx < d.heightPx) notes += Note("portrait")

        var capW = if (d.decoderMaxW > 0) d.decoderMaxW else 1920
        var capH = if (d.decoderMaxH > 0) d.decoderMaxH else 1080
        if (d.weakDevice) { capW = minOf(capW, 1280); capH = minOf(capH, 720); notes += Note("weak_cap", listOf(1280, 720)) }
        val fps = if (d.weakDevice) 25 else 30
        // largest frame the device may decode
        val (maxFw, maxFh) = LayoutRules.standardSizes.filter { it.first <= capW && it.second <= capH }.maxByOrNull { it.first }
            ?: LayoutRules.standardSizes.first()

        // exact area, shrunk (aspect kept) until its frame fits
        val scale = minOf(1.0, maxFw.toDouble() / usableW, maxFh.toDouble() / usableH)
        val vw = even((usableW * scale).toInt())
        val vh = even((usableH * scale).toInt())
        val frame = LayoutRules.frameFor(vw, vh) ?: (maxFw to maxFh)
        notes += Note("frame_size", listOf(frame.first, frame.second, vw, vh))
        if (scale < 1.0) notes += Note("scaled", listOf(vw, vh))

        // UI as large as on the radio: density scales with the picture
        var dpi = (d.densityDpi * scale).toInt().coerceIn(100, 320)
        val wide = LayoutRules.wideMinWidthDp
        if (wide != null) {
            val maxDpiForWide = vw * 160 / wide
            if (dpi > maxDpiForWide && maxDpiForWide >= 100) {
                notes += Note("dpi_lowered", listOf(dpi, maxDpiForWide, wide))
                dpi = maxDpiForWide
            } else if (maxDpiForWide < 100) {
                notes += Note("too_small_for_wide", listOf(wide))
            }
        } else if (vw * 160 / dpi < 1024) {
            notes += Note("rail_bottom", listOf(vw * 160 / dpi))
        }
        val m = d.insetLeft + d.insetRight + d.insetTop + d.insetBottom > 0
        val best = VehicleProfile(
            id = "auto-${vw}x$vh", name = "Erkannt ${vw}x$vh @$dpi dpi", width = vw, height = vh, fps = fps, dpi = dpi,
            marginLeft = if (m) d.insetLeft else 0, marginTop = if (m) d.insetTop else 0,
            marginRight = if (m) d.insetRight else 0, marginBottom = if (m) d.insetBottom else 0,
            note = "auto",
        )
        val alts = LinkedHashMap<String, VehicleProfile>()
        fun alt(w: Int, h: Int, dp: Int, code: String) {
            if (w > maxFw || h > maxFh) return
            val p = VehicleProfile("alt-${w}x$h-$dp", "${w}x$h @$dp dpi", w, h, fps, dp,
                best.marginLeft, best.marginTop, best.marginRight, best.marginBottom, note = code)
            if (p.width != best.width || p.height != best.height || p.dpi != best.dpi) alts.putIfAbsent(p.id, p)
        }
        alt(vw, vh, 160, "default160")
        alt(800, 480, 120, "aa800")
        alt(1280, 720, 160, "aa720")
        alt(1280, 720, 200, "aa720big")
        alt(1920, 1080, 240, "aa1080")
        return Suggestion(best, alts.values.toList(), notes)
    }
}
