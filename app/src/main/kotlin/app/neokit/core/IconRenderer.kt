package app.neokit.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build

/**
 * One look for all app icons. [tile] = true: same rounded-square mask for every app; adaptive icons
 * keep their own background, old icons sit on a tile in a light tint of their own colour, missing
 * icons become a monogram. [tile] = false: icon as delivered, only scaled. Runs off the main thread.
 */
object IconRenderer {
    private fun mask(px: Int): Path = Path().apply {
        val r = px * 0.3f
        addRoundRect(RectF(0f, 0f, px.toFloat(), px.toFloat()), r, r, Path.Direction.CW)
    }

    fun render(ctx: Context, a: AppCatalog.App, d: Drawable?, px: Int, tile: Boolean): Bitmap {
        val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        if (!tile) {
            if (d != null) { d.setBounds(0, 0, px, px); d.draw(c) } else monogram(c, a, px)
            return out
        }
        val m = mask(px)
        c.clipPath(m)
        when {
            d == null -> monogram(c, a, px)
            Build.VERSION.SDK_INT >= 26 && d is AdaptiveIconDrawable -> {
                // layers are 108 dp with the visible part in the middle 72 dp
                val extra = (px * 0.25f).toInt()
                d.background?.apply { setBounds(-extra, -extra, px + extra, px + extra); draw(c) }
                d.foreground?.apply { setBounds(-extra, -extra, px + extra, px + extra); draw(c) }
            }
            else -> {
                val src = toBitmap(d, px)
                c.drawColor(tileColour(src))
                val inset = (px * 0.16f).toInt()
                c.drawBitmap(src, null, Rect(inset, inset, px - inset, px - inset), Paint(Paint.FILTER_BITMAP_FLAG))
            }
        }
        // fine light rim so dark icons stay visible on a dark page
        c.drawPath(m, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = px / 40f; color = 0x33FFFFFF })
        return out
    }

    private fun toBitmap(d: Drawable, px: Int): Bitmap {
        if (d is BitmapDrawable && d.bitmap != null) return d.bitmap
        val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, px, px); d.draw(Canvas(b))
        return b
    }

    /** Light tint of the icon's average opaque colour. */
    private fun tileColour(b: Bitmap): Int {
        val s = Bitmap.createScaledBitmap(b, 12, 12, true)
        var r = 0L; var g = 0L; var bl = 0L; var n = 0L
        for (y in 0 until 12) for (x in 0 until 12) {
            val p = s.getPixel(x, y)
            if (Color.alpha(p) < 200) continue
            r += Color.red(p); g += Color.green(p); bl += Color.blue(p); n++
        }
        if (n == 0L) return 0xFFE8EAF2.toInt()
        val hsv = FloatArray(3)
        Color.RGBToHSV((r / n).toInt(), (g / n).toInt(), (bl / n).toInt(), hsv)
        hsv[1] = (hsv[1] * 0.35f).coerceAtMost(0.3f)
        hsv[2] = 0.95f
        return Color.HSVToColor(hsv)
    }

    private fun monogram(c: Canvas, a: AppCatalog.App, px: Int) {
        c.drawColor(Color.HSVToColor(floatArrayOf((a.pkg.hashCode() and 0x7fffffff) % 360f, 0.45f, 0.75f)))
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textAlign = Paint.Align.CENTER; textSize = px * 0.46f; typeface = Typeface.DEFAULT_BOLD
        }
        c.drawText(a.label.take(1).uppercase(), px / 2f, px / 2f - (p.descent() + p.ascent()) / 2, p)
    }
}
