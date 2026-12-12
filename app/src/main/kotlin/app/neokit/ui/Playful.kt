package app.neokit.ui

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.ImageView
import app.neokit.NeoKitApp
import app.neokit.core.AppLog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.SweepGradient
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Colour pairs of the home pages (backdrop, buttons), used in day and night. */
object Hue {
    const val BLUE = 0xFF3D8BFD.toInt()
    const val SKY = 0xFF22C1E8.toInt()
    const val VIOLET = 0xFF8B5CF6.toInt()
    const val PINK = 0xFFEC4899.toInt()
    const val TEAL = 0xFF14B8A6.toInt()
    const val ORANGE = 0xFFF59E0B.toInt()
    const val CORAL = 0xFFFB6F5E.toInt()
    val sound = intArrayOf(VIOLET, PINK, BLUE)
    val apps = intArrayOf(TEAL, SKY, VIOLET)
    val dash = intArrayOf(ORANGE, CORAL, PINK)
}

/** The user's own background picture (settings), decoded once per picture, not larger than the screen. */
object Wallpaper {
    private var key = ""
    private var bmp: Bitmap? = null

    fun forget() { key = "" }

    fun get(ctx: Context): Bitmap? {
        val uri = (ctx.applicationContext as NeoKitApp).settings.wallpaperUri
        if (uri.isEmpty()) return null
        if (uri == key) return bmp
        key = uri
        val max = maxOf(ctx.resources.displayMetrics.widthPixels, ctx.resources.displayMetrics.heightPixels)
        bmp = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(Uri.parse(uri)).use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > max || bounds.outHeight / sample > max) sample *= 2
            val o = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565 }
            ctx.contentResolver.openInputStream(Uri.parse(uri)).use { BitmapFactory.decodeStream(it, null, o) }
        }.onFailure { AppLog.w("launcher", "cannot load the background picture", it) }.getOrNull()
        return bmp
    }
}

/**
 * Page background: the user's picture (settings), or a colour gradient with slowly wandering colour
 * blobs. The drift runs only with the setting, on devices that are not weak ([Glass.Level.OFF]) and
 * while the page is shown, so it costs nothing when Android Auto runs.
 */
class Backdrop(ctx: Context, level: Glass.Level, colors: IntArray, move: Boolean = true, wall: Bitmap? = null) : FrameLayout(ctx) {
    private val anims = ArrayList<ObjectAnimator>()
    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density + 0.5f).toInt()

    init {
        if (wall != null) {
            setBackgroundColor(Color.BLACK)
            addView(ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(wall) }, LayoutParams(-1, -1))
            // scrim, so glass panels and text stay readable on any picture
            addView(View(ctx).apply { setBackgroundColor(if (Night.isNight) 0xA6000000.toInt() else 0x66FFFFFF) }, LayoutParams(-1, -1))
        } else {
            background = Glass.background(level)
            if (level != Glass.Level.OFF && move) blobs(level, colors)
        }
    }

    private fun blobs(level: Glass.Level, colors: IntArray) {
        val corners = intArrayOf(Gravity.NO_GRAVITY, Gravity.END or Gravity.BOTTOM, Gravity.END or Gravity.TOP)
        val night = Night.isNight
        colors.forEachIndexed { i, c ->
            val size = dp(480 + i * 70)
            val v = View(context).apply {
                background = Glass.blob(c)
                alpha = if (night) 0.85f else 0.7f
            }
            Glass.applyBlur(v, level)
            val lp = LayoutParams(size, size, corners[i % corners.size])
            if (i == 0) { lp.leftMargin = -dp(120); lp.topMargin = -dp(140) }
            if (i == 1) { lp.rightMargin = -dp(120); lp.bottomMargin = -dp(160) }
            if (i == 2) { lp.rightMargin = dp(160); lp.topMargin = -dp(300) }
            addView(v, lp)
            val far = dp(if (i % 2 == 0) 90 else -70).toFloat()
            anims += ObjectAnimator.ofFloat(v, View.TRANSLATION_X, 0f, far).apply {
                duration = 9000L + i * 3700L; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
            }
            anims += ObjectAnimator.ofFloat(v, View.TRANSLATION_Y, 0f, -far * 0.6f).apply {
                duration = 12000L + i * 2100L; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
            }
        }
    }

    fun setActive(active: Boolean) {
        anims.forEach { if (active) it.start() else it.cancel() }
    }
}

/** Small drawn symbols (no icon files, no emoji fonts): crisp at any density and colourable. */
class IconView(ctx: Context, icon: Int, color: Int, sizeDp: Int) : View(ctx) {
    var icon: Int = icon
        set(v) { field = v; invalidate() }
    companion object {
        const val CAR = 1; const val NOTE = 2; const val GRID = 3; const val GAUGE = 4; const val GEAR = 5
        const val SUN = 6; const val MOON = 7; const val SLIDERS = 8; const val SPEAKER = 9
        const val PREV = 10; const val NEXT = 11; const val PLAY = 12; const val PAUSE = 13; const val PIN = 14
        const val STAR = 15; const val RESET = 16
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val unit = Path()
    private val r = RectF()

    init {
        setColor(color)
    }

    private val px = (sizeDp * resources.displayMetrics.density + 0.5f).toInt()

    override fun onMeasure(widthSpec: Int, heightSpec: Int) = setMeasuredDimension(px, px)

    fun setColor(color: Int) { fill.color = color; line.color = color; invalidate() }

    override fun onDraw(cv: Canvas) {
        val s = min(width, height) / 24f
        cv.save()
        cv.translate((width - 24 * s) / 2f, (height - 24 * s) / 2f)
        cv.scale(s, s)
        line.strokeWidth = 2.2f
        val layer = cv.saveLayer(0f, 0f, 24f, 24f, null)
        when (icon) {
            CAR -> {
                r.set(3f, 10f, 21f, 17f); cv.drawRoundRect(r, 3f, 3f, fill)
                unit.reset(); unit.moveTo(6.5f, 10.5f); unit.lineTo(8.5f, 5.5f); unit.quadTo(12f, 4f, 15.5f, 5.5f); unit.lineTo(17.5f, 10.5f); unit.close()
                cv.drawPath(unit, fill)
                cv.drawCircle(7.5f, 17.5f, 2.4f, fill); cv.drawCircle(16.5f, 17.5f, 2.4f, fill)
                cv.drawCircle(7.5f, 17.5f, 1f, clear()); cv.drawCircle(16.5f, 17.5f, 1f, clear())
            }
            NOTE -> {
                cv.drawCircle(7f, 18f, 3.2f, fill); cv.drawCircle(18f, 15.5f, 3.2f, fill)
                cv.drawRect(8.8f, 4f, 10.8f, 18f, fill); cv.drawRect(19.8f, 2f, 21.8f, 15.5f, fill)
                unit.reset(); unit.moveTo(8.8f, 6f); unit.lineTo(21.8f, 3.5f); unit.lineTo(21.8f, 7.5f); unit.lineTo(8.8f, 10f); unit.close()
                cv.drawPath(unit, fill)
            }
            GRID -> {
                for (x in 0..1) for (y in 0..1) { r.set(3f + x * 10.5f, 3f + y * 10.5f, 10.5f + x * 10.5f, 10.5f + y * 10.5f); cv.drawRoundRect(r, 2.2f, 2.2f, fill) }
            }
            GAUGE -> {
                r.set(2.6f, 2.6f, 21.4f, 21.4f); cv.drawArc(r, 135f, 270f, false, line)
                cv.drawLine(12f, 13.5f, 17f, 8f, line)
                cv.drawCircle(12f, 13.5f, 1.8f, fill)
                cv.drawCircle(12f, 13.5f, 0.7f, clear())
            }
            GEAR -> {
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    cv.drawLine((12 + 7.2 * cos(a)).toFloat(), (12 + 7.2 * sin(a)).toFloat(), (12 + 10 * cos(a)).toFloat(), (12 + 10 * sin(a)).toFloat(), line.apply { strokeWidth = 3.6f })
                }
                cv.drawCircle(12f, 12f, 7f, fill)
                cv.drawCircle(12f, 12f, 3f, clear())
            }
            SUN -> {
                cv.drawCircle(12f, 12f, 4.4f, fill)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    cv.drawLine((12 + 7.4 * cos(a)).toFloat(), (12 + 7.4 * sin(a)).toFloat(), (12 + 10.4 * cos(a)).toFloat(), (12 + 10.4 * sin(a)).toFloat(), line.apply { strokeWidth = 2.4f })
                }
            }
            MOON -> {
                cv.drawCircle(12f, 12f, 9f, fill)
                cv.drawCircle(16.5f, 9f, 7.5f, clear())
            }
            SLIDERS -> {
                for ((i, y) in listOf(6f, 12f, 18f).withIndex()) {
                    cv.drawLine(3f, y, 21f, y, line.apply { strokeWidth = 2f })
                    cv.drawCircle(8f + i * 4.5f, y, 2.6f, fill)
                }
            }
            SPEAKER -> {
                r.set(3f, 9f, 8f, 15f); cv.drawRoundRect(r, 1f, 1f, fill)
                unit.reset(); unit.moveTo(8f, 9f); unit.lineTo(13.5f, 4.5f); unit.lineTo(13.5f, 19.5f); unit.lineTo(8f, 15f); unit.close(); cv.drawPath(unit, fill)
                cv.drawArc(RectF(11f, 6f, 20f, 18f), -55f, 110f, false, line)
                cv.drawArc(RectF(11f, 2.5f, 25f, 21.5f), -50f, 100f, false, line)
            }
            PREV -> {
                cv.drawRect(5f, 6f, 7.2f, 18f, fill)
                unit.reset(); unit.moveTo(19f, 5.5f); unit.lineTo(9f, 12f); unit.lineTo(19f, 18.5f); unit.close(); cv.drawPath(unit, fill)
            }
            NEXT -> {
                cv.drawRect(16.8f, 6f, 19f, 18f, fill)
                unit.reset(); unit.moveTo(5f, 5.5f); unit.lineTo(15f, 12f); unit.lineTo(5f, 18.5f); unit.close(); cv.drawPath(unit, fill)
            }
            PLAY -> {
                unit.reset(); unit.moveTo(7f, 4.5f); unit.lineTo(20f, 12f); unit.lineTo(7f, 19.5f); unit.close(); cv.drawPath(unit, fill)
            }
            PAUSE -> { cv.drawRoundRect(6.5f, 5f, 10.5f, 19f, 1.5f, 1.5f, fill); cv.drawRoundRect(13.5f, 5f, 17.5f, 19f, 1.5f, 1.5f, fill) }
            PIN -> {
                cv.drawCircle(12f, 9.5f, 7f, fill)
                unit.reset(); unit.moveTo(6.6f, 13.5f); unit.lineTo(12f, 21.5f); unit.lineTo(17.4f, 13.5f); unit.close(); cv.drawPath(unit, fill)
                cv.drawCircle(12f, 9.5f, 2.8f, clear())
            }
            STAR -> {
                unit.reset()
                for (i in 0 until 10) {
                    val a = Math.toRadians(-90.0 + i * 36.0)
                    val rr = if (i % 2 == 0) 10f else 4.4f
                    val x = (12 + rr * cos(a)).toFloat(); val y = (12.6 + rr * sin(a)).toFloat()
                    if (i == 0) unit.moveTo(x, y) else unit.lineTo(x, y)
                }
                unit.close(); cv.drawPath(unit, fill)
            }
            RESET -> {
                r.set(3.6f, 3.6f, 20.4f, 20.4f); cv.drawArc(r, -60f, 300f, false, line.apply { strokeWidth = 2.8f })
                unit.reset(); unit.moveTo(12f, 1f); unit.lineTo(17f, 4.6f); unit.lineTo(12f, 8.2f); unit.close(); cv.drawPath(unit, fill)
            }
        }
        cv.restoreToCount(layer)
        cv.restore()
    }

    private val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    private fun clear() = hole
}

/** Speedometer arc with the speed in its centre; redrawn only when the value changes. */
class GaugeView(ctx: Context) : View(ctx) {
    var max = 160f
        set(v) { field = v; ticks = null; invalidate() }
    private var speed = -1f
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private val box = RectF()
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val arc = Paint(track)
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val needle = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var ticks: IntArray? = null

    private fun start() = 135f
    private fun sweep() = 270f

    /** [v] in km/h, -1 = no signal. */
    fun setSpeed(v: Float, hue: IntArray) {
        if (v == speed && ticks != null) return
        speed = v
        val p = Glass.palette()
        if (ticks == null) {
            val cx = width / 2f
            val cy = width / 2f
            val colorsForArc = intArrayOf(hue[0], hue[1], hue[2], hue[0])
            val shader = SweepGradient(cx, cy, colorsForArc, floatArrayOf(0f, 0.375f, 0.75f, 1f))
            // the sweep starts at 3 o'clock; the arc starts at 135 degrees
            shader.setLocalMatrix(Matrix().apply { setRotate(135f, cx, cy) })
            arc.shader = shader
            ticks = intArrayOf(1)
        }
        track.color = if (Night.isNight) 0x33FFFFFF else 0x26000000
        tick.color = p.textDim
        label.color = p.textDim
        needle.color = if (v < 0) p.textDim else hue[0]
        invalidate()
    }

    override fun onDraw(cv: Canvas) {
        val d = width.toFloat()
        val stroke = dp(14f)
        box.set(dp(8f) + stroke / 2, dp(8f) + stroke / 2, d - dp(8f) - stroke / 2, d - dp(8f) - stroke / 2)
        track.strokeWidth = stroke; arc.strokeWidth = stroke
        cv.drawArc(box, start(), sweep(), false, track)
        val frac = if (speed < 0) 0f else (speed / max).coerceIn(0f, 1f)
        if (frac > 0f) cv.drawArc(box, start(), sweep() * frac, false, arc)
        val cx = d / 2
        val cy = d / 2
        val rad = d / 2 - dp(8f) - stroke - dp(6f)
        tick.strokeWidth = dp(1.5f)
        label.textSize = dp(9f)
        for (v in 0..max.toInt() step 20) {
            val a = Math.toRadians((start() + sweep() * v / max).toDouble())
            val c = cos(a).toFloat(); val s = sin(a).toFloat()
            cv.drawLine(cx + c * rad, cy + s * rad, cx + c * (rad - dp(5f)), cy + s * (rad - dp(5f)), tick)
            cv.drawText("$v", cx + c * (rad - dp(16f)), cy + s * (rad - dp(16f)) + dp(3.5f), label)
        }
        needle.strokeWidth = dp(3f)
        val na = Math.toRadians((start() + sweep() * frac).toDouble())
        cv.drawLine(cx, cy, cx + (cos(na) * (rad - dp(26f))).toFloat(), cy + (sin(na) * (rad - dp(26f))).toFloat(), needle)
        number.color = if (speed < 0) Glass.palette().textDim else Glass.palette().text
        number.textSize = dp(56f)
        cv.drawText(if (speed < 0) "···" else "${speed.toInt()}", cx, cy + dp(10f), number)
        label.textSize = dp(11f)
        cv.drawText("km/h", cx, cy + dp(28f), label)
    }
}

/**
 * App icon on a frosted glass tile: every icon gets the same rounded tile with a light rim and a
 * gloss, so mixed icon styles look like one set. Drawn once per cell, no blur.
 */
class GlassIconView(ctx: Context, private val icon: Drawable?, sizeDp: Int) : View(ctx) {
    private val density = resources.displayMetrics.density
    private val px = (sizeDp * density + 0.5f).toInt()
    private val box = RectF()
    private val inner = RectF()
    private val clip = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val gloss = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(widthSpec: Int, heightSpec: Int) = setMeasuredDimension(px, px)

    @Suppress("DEPRECATION")
    override fun onDraw(cv: Canvas) {
        val p = Glass.palette()
        box.set(0f, 0f, px.toFloat(), px.toFloat())
        val r = px * 0.27f
        fill.shader = LinearGradient(0f, 0f, px.toFloat(), px.toFloat(),
            if (Night.isNight) intArrayOf(0x73FFFFFF.toInt(), 0x14FFFFFF.toInt()) else intArrayOf(0xF2FFFFFF.toInt(), 0xB3FFFFFF.toInt()), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        cv.drawRoundRect(box, r, r, fill)
        rim.color = p.stroke; rim.strokeWidth = density * 1.5f
        cv.drawRoundRect(box, r, r, rim)

        // the icon, a little smaller, on a softer inner plate
        val pad = px * 0.13f
        inner.set(pad, pad, px - pad, px - pad)
        val ir = (px - 2 * pad) * 0.25f
        clip.reset(); clip.addRoundRect(inner, ir, ir, Path.Direction.CW)
        val sc = cv.save()
        cv.clipPath(clip)
        cv.drawRoundRect(inner, ir, ir, fill)
        if (icon != null) {
            val s = (px * 0.60f).toInt()
            val off = (px - s) / 2
            icon.setBounds(off, off, off + s, off + s)
            icon.setTintList(null)
            runCatching { icon?.draw(cv) }
        }
        // gloss over the upper half
        gloss.shader = LinearGradient(0f, inner.top, 0f, inner.centerY(), intArrayOf(if (Night.isNight) 0x40FFFFFF else 0x99FFFFFF.toInt(), 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        cv.drawRoundRect(inner, ir, ir, gloss)
        cv.restoreToCount(sc)
    }
}
