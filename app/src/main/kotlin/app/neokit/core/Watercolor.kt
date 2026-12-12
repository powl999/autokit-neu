package app.neokit.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.random.Random

/**
 * Watercolour wash behind line icons: a few overlapping translucent pigment blobs with darker edges
 * (like dried paint), placed by the package name so each app keeps its look. Drawn once per icon.
 */
object Watercolor {
    /** Colours offered in the per-app colour choice (watercolour pigments). */
    val pigments = listOf(
        0xFFE0607E.toInt(), 0xFFF08A5D.toInt(), 0xFFF2C14E.toInt(), 0xFF8BC34A.toInt(), 0xFF3FB6A8.toInt(),
        0xFF4FA3E0.toInt(), 0xFF5C6BC0.toInt(), 0xFF9C6ADE.toInt(), 0xFFD16BA5.toInt(), 0xFF8D6E63.toInt(), 0xFF78909C.toInt(),
    )

    fun wash(c: Canvas, px: Int, color: Int, seed: String) {
        val rnd = Random(seed.hashCode())
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val hsv = FloatArray(3).also { Color.colorToHSV(color, it) }
        repeat(4) { i ->
            // slightly shifted hue/value per layer, like pigment that ran
            val h = floatArrayOf((hsv[0] + rnd.nextInt(-14, 15) + 360) % 360, (hsv[1] * (0.8f + rnd.nextFloat() * 0.3f)).coerceIn(0f, 1f),
                (hsv[2] * (0.85f + rnd.nextFloat() * 0.2f)).coerceIn(0f, 1f))
            val col = Color.HSVToColor(h)
            val r = px * (0.34f + rnd.nextFloat() * 0.14f) * (if (i == 0) 1.15f else 1f)
            val cx = px / 2f + (rnd.nextFloat() - 0.5f) * px * 0.28f
            val cy = px / 2f + (rnd.nextFloat() - 0.5f) * px * 0.28f
            fun a(x: Int) = (col and 0x00FFFFFF) or (x shl 24)
            p.shader = RadialGradient(cx, cy, r, intArrayOf(a(70), a(95), a(150), a(0)), floatArrayOf(0f, 0.72f, 0.92f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, r, p)
        }
        // paper grain: faint speckles
        p.shader = null
        repeat(px / 3) {
            p.color = if (rnd.nextBoolean()) 0x14FFFFFF else 0x10000000
            c.drawCircle(rnd.nextFloat() * px, rnd.nextFloat() * px, px / 90f + rnd.nextFloat() * px / 70f, p)
        }
    }

    /** Pigment for an app: the most colourful part of its own icon, as a clear mid tone. */
    fun colourOf(own: Drawable?, pkg: String): Int {
        if (own == null) return pigments[(pkg.hashCode() and 0x7fffffff) % pigments.size]
        val b = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        own.setBounds(0, 0, 16, 16); own.draw(Canvas(b))
        var best = 0f; var pick = 0
        val hsv = FloatArray(3)
        for (y in 0 until 16) for (x in 0 until 16) {
            val p = b.getPixel(x, y)
            if (Color.alpha(p) < 200) continue
            Color.colorToHSV(p, hsv)
            val score = hsv[1] * (0.3f + hsv[2])
            if (score > best) { best = score; pick = p }
        }
        if (best < 0.15f) return pigments[(pkg.hashCode() and 0x7fffffff) % pigments.size]   // grey icon
        Color.colorToHSV(pick, hsv)
        hsv[1] = hsv[1].coerceIn(0.45f, 0.75f); hsv[2] = hsv[2].coerceIn(0.6f, 0.85f)
        return Color.HSVToColor(hsv)
    }

    /** Stored per-app colours: "pkg=#RRGGBB|pkg2=#RRGGBB". */
    fun parse(s: String): Map<String, Int> = s.split('|').mapNotNull { e ->
        val k = e.substringBefore('=', ""); val v = e.substringAfter('=', "")
        if (k.isEmpty()) null else runCatching { k to Color.parseColor(v) }.getOrNull()
    }.toMap()

    fun join(m: Map<String, Int>): String = m.entries.joinToString("|") { "${it.key}=#%06X".format(it.value and 0xFFFFFF) }
}
