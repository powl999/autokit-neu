package app.neokit.protocol

/**
 * Where to draw the decoded frame.
 * Measured (docs/protokoll.md): Android Auto only sends standard sizes (800x480, 1280x720,
 * 1920x1080). For another requested size the dongle asks for the next bigger standard size and AA
 * draws its UI centered in the requested size; the rest is black. So the requested area is cut out
 * of the frame center and scaled into the screen (aspect kept).
 */
data class VideoFit(
    /** Size of the whole decoded frame on screen (may be larger than the area). */
    val surfaceW: Int,
    val surfaceH: Int,
    /** Visible content (requested area) inside the surface, surface coordinates. */
    val contentLeft: Float,
    val contentTop: Float,
    val contentW: Float,
    val contentH: Float,
) {
    /**
     * Touch position (surface coordinates) -> value sent to the dongle. Measured with a cropped
     * 1280x800 area in a 1920x1080 frame: the dongle wants the position inside the visible area,
     * divided by the whole frame size (tested on two targets). Without crop this is plain x / width.
     */
    fun normX(x: Float) = ((x - contentLeft) / surfaceW).coerceIn(0f, 1f)
    fun normY(y: Float) = ((y - contentTop) / surfaceH).coerceIn(0f, 1f)

    companion object {
        fun compute(frameW: Int, frameH: Int, reqW: Int, reqH: Int, areaW: Int, areaH: Int): VideoFit {
            // crop only if the frame really contains the requested area with a border
            val crop = reqW in 1..frameW && reqH in 1..frameH && (reqW < frameW || reqH < frameH)
            val cw = if (crop) reqW else frameW
            val ch = if (crop) reqH else frameH
            val scale = minOf(areaW.toFloat() / cw, areaH.toFloat() / ch)
            val sw = Math.round(frameW * scale)
            val sh = Math.round(frameH * scale)
            val cwS = cw * scale
            val chS = ch * scale
            return VideoFit(sw, sh, (sw - cwS) / 2f, (sh - chS) / 2f, cwS, chS)
        }
    }
}
