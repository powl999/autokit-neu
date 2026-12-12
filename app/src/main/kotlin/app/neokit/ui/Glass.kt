package app.neokit.ui

import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import app.neokit.NeoKitApp

/** Liquid-glass look in three effect levels. Colors follow day/night. */
object Glass {
    enum class Level { OFF, REDUCED, FULL }

    data class Palette(
        val bgTop: Int, val bgBottom: Int, val blobA: Int, val blobB: Int,
        val panel: Int, val panelTop: Int, val stroke: Int,
        val text: Int, val textDim: Int, val accent: Int, val accentText: Int, val danger: Int, val ok: Int,
    )

    val dark = Palette(
        bgTop = 0xFF0B1020.toInt(), bgBottom = 0xFF1A1B2E.toInt(), blobA = 0xFF3D59A1.toInt(), blobB = 0xFF7A4FB0.toInt(),
        panel = 0x26FFFFFF, panelTop = 0x40FFFFFF, stroke = 0x40FFFFFF,
        text = 0xFFE6E9F5.toInt(), textDim = 0xFFA9B1D6.toInt(), accent = 0xFF7AA2F7.toInt(), accentText = 0xFF0B1020.toInt(),
        danger = 0xFFF7768E.toInt(), ok = 0xFF9ECE6A.toInt(),
    )
    val light = Palette(
        bgTop = 0xFFDCE5F7.toInt(), bgBottom = 0xFFF5F7FC.toInt(), blobA = 0xFF9DB8F2.toInt(), blobB = 0xFFD3B8F2.toInt(),
        panel = 0x99FFFFFF.toInt(), panelTop = 0xCCFFFFFF.toInt(), stroke = 0x331A1B2E,
        text = 0xFF1A1B2E.toInt(), textDim = 0xFF4A5070.toInt(), accent = 0xFF3D59A1.toInt(), accentText = Color.WHITE,
        danger = 0xFFC0392B.toInt(), ok = 0xFF3C7A2A.toInt(),
    )

    /** Accent colours to choose from (settings); the default blue is the palette's own. */
    val accents = listOf(
        "violet" to 0xFFA78BFA.toInt(), "teal" to 0xFF2DD4BF.toInt(), "green" to 0xFF4ADE80.toInt(),
        "orange" to 0xFFFB923C.toInt(), "pink" to 0xFFF472B6.toInt(), "red" to 0xFFF87171.toInt(),
    )

    /** Chosen accent colour or null for the default; set at start and when the setting changes. */
    @Volatile var accentOverride: Int? = null

    fun palette(): Palette {
        val p = if (Night.isNight) dark else light
        val a = accentOverride ?: return p
        return p.copy(accent = a, accentText = 0xFF0B1020.toInt())   // the accents are bright: dark text reads best
    }

    /** Effect level from settings; "auto" picks by device strength (weak radios: no blur, flat panels). */
    fun level(ctx: Context): Level {
        val s = (ctx.applicationContext as NeoKitApp).settings.effectLevel
        return when (s) {
            "off" -> Level.OFF
            "reduced" -> Level.REDUCED
            "full" -> Level.FULL
            else -> autoLevel(ctx)
        }
    }

    fun autoLevel(ctx: Context): Level {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val gb = mi.totalMem / (1024.0 * 1024 * 1024)
        val cores = Runtime.getRuntime().availableProcessors()
        return when {
            am.isLowRamDevice || gb < 1.6 -> Level.OFF
            Build.VERSION.SDK_INT >= 31 && gb >= 3.5 && cores >= 8 -> Level.FULL
            else -> Level.REDUCED
        }
    }

    fun isWeakDevice(ctx: Context): Boolean = autoLevel(ctx) == Level.OFF

    fun background(level: Level): GradientDrawable {
        val p = palette()
        return if (level == Level.OFF) GradientDrawable().apply { setColor(p.bgBottom) }
        else GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(p.bgTop, p.bgBottom))
    }

    /** Decorative soft blobs behind the panels; blurred with RenderEffect on FULL (API 31+). */
    fun blob(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        gradientType = GradientDrawable.RADIAL_GRADIENT
        gradientRadius = 600f
        colors = intArrayOf(color and 0x00FFFFFF or 0x88000000.toInt(), color and 0x00FFFFFF)
    }

    fun applyBlur(v: View, level: Level) {
        if (level == Level.FULL && Build.VERSION.SDK_INT >= 31) {
            v.setRenderEffect(RenderEffect.createBlurEffect(80f, 80f, Shader.TileMode.CLAMP))
        }
    }

    fun panel(level: Level, radiusPx: Float, accent: Boolean = false): GradientDrawable {
        val p = palette()
        return when {
            accent -> GradientDrawable().apply { cornerRadius = radiusPx; setColor(p.accent) }
            level == Level.OFF -> GradientDrawable().apply {
                cornerRadius = radiusPx
                setColor(if (Night.isNight) 0xFF242638.toInt() else 0xFFFFFFFF.toInt())
            }
            else -> GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(p.panelTop, p.panel)).apply {
                cornerRadius = radiusPx
                setStroke(2, p.stroke)
            }
        }
    }

    /** Panel over the live video: never blurred, slightly darker for contrast. */
    fun overlayPanel(radiusPx: Float): GradientDrawable = GradientDrawable().apply {
        cornerRadius = radiusPx
        setColor(if (Night.isNight) 0xCC101320.toInt() else 0xD9F5F7FC.toInt())
        setStroke(2, palette().stroke)
    }
}
