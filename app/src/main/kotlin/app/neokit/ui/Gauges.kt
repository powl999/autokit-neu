package app.neokit.ui

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.LinearGradient
import android.os.SystemClock
import android.view.View
import app.neokit.logic.RedrawGate
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** What a speedometer design gets for one frame. */
class GaugeState(
    val speed: Int,              // km/h, -1 = no signal
    val max: Int,
    val night: Boolean,
    val level: Glass.Level,
    val hue: IntArray,           // three colours of the page
    val palette: Glass.Palette,
    val density: Float,
    val rpm: Int = -1,           // 1/min from OBD2, -1 = none
)

/** One look of the speedometer. New designs: implement, add to [GaugeDesigns.all], add a name string. */
interface GaugeDesign {
    val id: String
    /** Colours, sizes or the effect level changed: drop cached shaders. */
    fun reset() {}
    fun draw(c: Canvas, w: Float, h: Float, s: GaugeState)
}

object GaugeDesigns {
    val all: List<() -> GaugeDesign> = listOf(::AnalogGauge, ::DigitalGauge, ::MinimalGauge, ::RpmGauge)
    val ids = listOf("analog", "digital", "minimal", "rpm")

    fun create(id: String): GaugeDesign = all[ids.indexOf(id).coerceAtLeast(0)]()
    fun next(id: String): String = ids[(ids.indexOf(id) + 1).mod(ids.size)]
}

/** Round instrument: 270° arc in the page colours, ticks every 20 km/h, needle, number. */
class AnalogGauge : GaugeDesign {
    override val id = "analog"
    private val box = RectF()
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val arc = Paint(track)
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val needle = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private var shaderKey = ""
    private val start = 135f
    private val sweep = 270f

    override fun reset() { shaderKey = "" }

    override fun draw(c: Canvas, w: Float, h: Float, s: GaugeState) {
        val d = min(w, h)
        val dp = s.density
        val cx = w / 2; val cy = h / 2
        val stroke = 14 * dp
        val inset = 8 * dp + stroke / 2
        box.set(cx - d / 2 + inset, cy - d / 2 + inset, cx + d / 2 - inset, cy + d / 2 - inset)
        val key = "${w}x$h:${s.hue.joinToString()}"
        if (key != shaderKey) {
            shaderKey = key
            arc.shader = SweepGradient(cx, cy, intArrayOf(s.hue[0], s.hue[1], s.hue[2], s.hue[0]), floatArrayOf(0f, 0.375f, 0.75f, 1f))
                .apply { setLocalMatrix(Matrix().apply { setRotate(start, cx, cy) }) }   // sweep starts at 3 o'clock
            glow.shader = arc.shader
        }
        track.strokeWidth = stroke; arc.strokeWidth = stroke
        track.color = if (s.night) 0x33FFFFFF else 0x26000000
        c.drawArc(box, start, sweep, false, track)
        val frac = if (s.speed < 0) 0f else (s.speed.toFloat() / s.max).coerceIn(0f, 1f)
        if (frac > 0f) {
            if (s.level == Glass.Level.FULL) {           // soft glow only on the full effect level
                glow.strokeWidth = stroke * 1.8f; glow.alpha = 90
                glow.maskFilter = BlurMaskFilter(10 * dp, BlurMaskFilter.Blur.NORMAL)
                c.drawArc(box, start, sweep * frac, false, glow)
            }
            c.drawArc(box, start, sweep * frac, false, arc)
        }
        val rad = d / 2 - inset - stroke / 2 - 6 * dp
        tick.strokeWidth = 1.5f * dp; tick.color = s.palette.textDim
        label.color = s.palette.textDim; label.textSize = 9 * dp
        for (v in 0..s.max step 20) {
            val a = Math.toRadians((start + sweep * v / s.max).toDouble())
            val co = cos(a).toFloat(); val si = sin(a).toFloat()
            c.drawLine(cx + co * rad, cy + si * rad, cx + co * (rad - 5 * dp), cy + si * (rad - 5 * dp), tick)
            c.drawText("$v", cx + co * (rad - 16 * dp), cy + si * (rad - 16 * dp) + 3.5f * dp, label)
        }
        needle.strokeWidth = 3 * dp
        needle.color = if (s.speed < 0) s.palette.textDim else s.hue[0]
        val na = Math.toRadians((start + sweep * frac).toDouble())
        c.drawLine(cx, cy, cx + (cos(na) * (rad - 26 * dp)).toFloat(), cy + (sin(na) * (rad - 26 * dp)).toFloat(), needle)
        number.color = if (s.speed < 0) s.palette.textDim else s.palette.text
        number.textSize = d * 0.19f
        c.drawText(if (s.speed < 0) "···" else "${s.speed}", cx, cy + d * 0.035f, number)
        label.textSize = 11 * dp
        c.drawText("km/h", cx, cy + d * 0.095f, label)
    }
}

/** Large digits with a segment bar below, like a car display. */
class DigitalGauge : GaugeDesign {
    override val id = "digital"
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; isFakeBoldText = true; typeface = android.graphics.Typeface.MONOSPACE
    }
    private val ghost = Paint(number)
    private val unit = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val seg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val segments = 24

    override fun draw(c: Canvas, w: Float, h: Float, s: GaugeState) {
        val dp = s.density
        val cx = w / 2
        val size = min(w * 0.42f, h * 0.42f)
        number.textSize = size; ghost.textSize = size
        val base = h * 0.52f
        // unlit "888" behind the number, as on a segment display
        ghost.color = if (s.night) 0x0CFFFFFF else 0x0A000000
        c.drawText("888", cx, base, ghost)
        number.color = if (s.speed < 0) s.palette.textDim else s.palette.text
        if (s.level == Glass.Level.FULL && s.speed >= 0) number.setShadowLayer(14 * dp, 0f, 0f, s.hue[0]) else number.clearShadowLayer()
        c.drawText(if (s.speed < 0) "---" else "%3d".format(s.speed), cx, base, number)
        unit.color = s.palette.textDim; unit.textSize = 14 * dp
        c.drawText("km/h", cx, base + 24 * dp, unit)
        // segment bar
        val left = w * 0.08f; val right = w * 0.92f
        val gap = 3 * dp
        val sw = (right - left - gap * (segments - 1)) / segments
        val top = base + 44 * dp; val bottom = top + 18 * dp
        val lit = if (s.speed < 0) 0 else ((s.speed.toFloat() / s.max) * segments + 0.5f).toInt().coerceIn(0, segments)
        for (i in 0 until segments) {
            val x = left + i * (sw + gap)
            r.set(x, top, x + sw, bottom)
            seg.color = if (i < lit) blend(s.hue[0], s.hue[2], i / (segments - 1f)) else if (s.night) 0x22FFFFFF else 0x1A000000
            c.drawRoundRect(r, 3 * dp, 3 * dp, seg)
        }
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(x: Int, y: Int) = (x + (y - x) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(a shr 16 and 255, b shr 16 and 255) shl 16) or (ch(a shr 8 and 255, b shr 8 and 255) shl 8) or ch(a and 255, b and 255)
    }
}

/** Just the number, thin and large, with a fine progress line. */
class MinimalGauge : GaugeDesign {
    override val id = "minimal"
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val unit = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; letterSpacing = 0.3f }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var shaderKey = ""

    override fun reset() { shaderKey = "" }

    override fun draw(c: Canvas, w: Float, h: Float, s: GaugeState) {
        val dp = s.density
        val cx = w / 2
        number.textSize = min(w, h) * 0.46f
        number.typeface = android.graphics.Typeface.create("sans-serif-thin", android.graphics.Typeface.NORMAL)
        number.color = if (s.speed < 0) s.palette.textDim else s.palette.text
        val base = h * 0.58f
        c.drawText(if (s.speed < 0) "–" else "${s.speed}", cx, base, number)
        unit.color = s.palette.textDim; unit.textSize = 12 * dp
        c.drawText("KM/H", cx, base + 26 * dp, unit)
        val y = base + 48 * dp
        val left = w * 0.2f; val right = w * 0.8f
        line.strokeWidth = 3 * dp
        line.shader = null
        line.color = if (s.night) 0x26FFFFFF else 0x1F000000
        c.drawLine(left, y, right, y, line)
        val frac = if (s.speed < 0) 0f else (s.speed.toFloat() / s.max).coerceIn(0f, 1f)
        if (frac > 0f) {
            val key = "$w:${s.hue[0]}:${s.hue[1]}"
            if (key != shaderKey) shaderKey = key
            line.shader = LinearGradient(left, y, right, y, s.hue[0], s.hue[1], Shader.TileMode.CLAMP)
            c.drawLine(left, y, left + (right - left) * frac, y, line)
        }
    }
}

/**
 * The speedometer view: one Canvas element, drawn by the chosen [GaugeDesign]. Redraws only when the
 * shown number changes, at most 30 times a second, and not while it is off screen. Long press
 * switches to the next design ([onLongPressDesign] stores it).
 */
class GaugeView(ctx: Context, designId: String, private val onLongPressDesign: (String) -> Unit = {}) : View(ctx) {
    var max = 160
    private var design: GaugeDesign = GaugeDesigns.create(designId)
    private var speed = -1
    private var rpm = -1
    private var hue = Hue.dash
    private val gate = RedrawGate(33)
    private val delayed = Runnable { gate.drawn(SystemClock.uptimeMillis()); invalidate() }

    init {
        isLongClickable = true
        setOnLongClickListener {
            setDesign(GaugeDesigns.next(design.id))
            onLongPressDesign(design.id)
            true
        }
    }

    val designId get() = design.id

    fun setDesign(id: String) {
        design = GaugeDesigns.create(id)
        gate.invalidate()
        invalidate()
    }

    /** [kmh] in km/h, negative = no signal. */
    fun setSpeed(kmh: Float, hue: IntArray, rpmNow: Float = -1f) {
        rpm = if (rpmNow < 0) -1 else rpmNow.toInt()
        val v = if (kmh < 0) -1 else kmh.toInt()
        if (!hue.contentEquals(this.hue)) { this.hue = hue; design.reset(); gate.invalidate() }
        speed = v
        if (!isShown) { gate.invalidate(); return }   // drawn when it becomes visible
        // redraw key: speed and rpm in 50er steps (rpm only matters for the rpm design)
        val key = if (design.id == "rpm") v * 1000 + rpm / 50 else v
        when (val wait = gate.offer(key, SystemClock.uptimeMillis())) {
            0L -> invalidate()
            -1L -> {}
            else -> postDelayed(delayed, wait)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { design.reset() }

    override fun onDraw(c: Canvas) {
        val ctx = context
        design.draw(c, width.toFloat(), height.toFloat(),
            GaugeState(speed, max, Night.isNight, Glass.level(ctx), hue, Glass.palette(), resources.displayMetrics.density, rpm))
    }

    override fun onDetachedFromWindow() { removeCallbacks(delayed); super.onDetachedFromWindow() }
}

/** Rev counter (OBD2): arc 0–7000 1/min with a red zone, speed as number in the middle. */
class RpmGauge : GaugeDesign {
    override val id = "rpm"
    private val box = RectF()
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT }
    private val arc = Paint(track)
    private val red = Paint(track).apply { color = 0xFFE5484D.toInt() }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val maxRpm = 7000f

    override fun draw(c: Canvas, w: Float, h: Float, s: GaugeState) {
        val d = min(w, h); val dp = s.density; val cx = w / 2; val cy = h / 2
        val stroke = 16 * dp; val inset = 8 * dp + stroke / 2
        box.set(cx - d / 2 + inset, cy - d / 2 + inset, cx + d / 2 - inset, cy + d / 2 - inset)
        track.strokeWidth = stroke; arc.strokeWidth = stroke; red.strokeWidth = stroke * 0.45f
        track.color = if (s.night) 0x33FFFFFF else 0x26000000
        c.drawArc(box, 135f, 270f, false, track)
        c.drawArc(box, 135f + 270f * 6000f / maxRpm, 270f * 1000f / maxRpm, false, red)
        val frac = if (s.rpm < 0) 0f else (s.rpm / maxRpm).coerceIn(0f, 1f)
        arc.color = if (s.rpm >= 6000) 0xFFE5484D.toInt() else s.hue[0]
        if (frac > 0) c.drawArc(box, 135f, 270f * frac, false, arc)
        label.color = s.palette.textDim; label.textSize = 11 * dp
        for (k in 0..7) {
            val a = Math.toRadians(135.0 + 270.0 * k / 7)
            val r = d / 2 - inset - stroke - 8 * dp
            c.drawText("$k", cx + (kotlin.math.cos(a) * r).toFloat(), cy + (kotlin.math.sin(a) * r).toFloat() + 4 * dp, label)
        }
        number.color = s.palette.text; number.textSize = d * 0.17f
        c.drawText(if (s.speed < 0) "···" else "${s.speed}", cx, cy + d * 0.02f, number)
        label.textSize = 12 * dp
        c.drawText("km/h", cx, cy + d * 0.08f, label)
        c.drawText(if (s.rpm < 0) "OBD2 –" else "${s.rpm} 1/min", cx, cy + d * 0.2f, label)
    }
}
