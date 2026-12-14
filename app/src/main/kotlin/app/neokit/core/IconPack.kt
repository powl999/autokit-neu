package app.neokit.core

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.drawable.Drawable
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/**
 * Icon packs in the common launcher format (ADW/Nova/Go): `appfilter.xml` maps components to
 * drawables; apps the pack does not cover get the pack's back/mask/front images and scale, so every
 * app ends up in the pack's style.
 */
class IconPack private constructor(val pkg: String, private val res: Resources) {
    private val map = HashMap<String, String>()          // "pkg/cls" -> drawable name
    private val backs = ArrayList<String>()
    private var mask: String? = null
    private var upon: String? = null
    private var scale = 1f

    /** Line-icon pack (no back/mask/front): unmapped apps get [plainIcon]. */
    val lineStyle get() = backs.isEmpty() && mask == null && upon == null

    /** Only the pack's own drawing for this app (for the import), null = not in the pack. */
    fun mapped(a: AppCatalog.App, px: Int): Bitmap? {
        val name = map["${a.pkg}/${a.cls}"] ?: map.entries.firstOrNull { it.key.startsWith(a.pkg + "/") }?.value ?: return null
        return draw(name)?.let { toBitmap(it, px) }
    }

    /** Pack icon for this app, or the app's own icon dressed in the pack's back/mask/front; null = pack has neither. */
    fun render(a: AppCatalog.App, own: Drawable?, px: Int): Bitmap? {
        val name = map["${a.pkg}/${a.cls}"] ?: map.entries.firstOrNull { it.key.startsWith(a.pkg + "/") }?.value
        name?.let { n -> draw(n)?.let { d -> return toBitmap(d, px) } }
        if (own == null) return null
        if (backs.isEmpty() && mask == null && upon == null) return plainIcon(own, px)
        val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val back = backs.getOrNull((a.pkg.hashCode() and 0x7fffffff) % maxOf(1, backs.size))?.let { draw(it) }
        back?.apply { setBounds(0, 0, px, px); draw(c) }
        // own icon, scaled, cut by the mask
        val layer = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val lc = Canvas(layer)
        val inset = ((px - px * scale) / 2).toInt()
        own.setBounds(inset, inset, px - inset, px - inset); own.draw(lc)
        mask?.let { draw(it) }?.let { m ->
            val mb = toBitmap(m, px)
            lc.drawBitmap(mb, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) })
        }
        c.drawBitmap(layer, 0f, 0f, null)
        upon?.let { draw(it) }?.apply { setBounds(0, 0, px, px); draw(c) }
        return out
    }

    @Suppress("DiscouragedApi")
    private fun draw(name: String): Drawable? {
        val id = res.getIdentifier(name, "drawable", pkg)
        return if (id == 0) null else runCatching { res.getDrawable(id, null) }.getOrNull()
    }

    private fun toBitmap(d: Drawable, px: Int): Bitmap {
        val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        d.bounds = Rect(0, 0, px, px); d.draw(Canvas(b))
        return b
    }

    @Suppress("DiscouragedApi")
    private fun load(): Boolean {
        val parser: XmlPullParser = run {
            val id = res.getIdentifier("appfilter", "xml", pkg)
            if (id != 0) res.getXml(id) else runCatching {
                XmlPullParserFactory.newInstance().newPullParser().apply { setInput(res.assets.open("appfilter.xml"), "utf-8") }
            }.getOrNull() ?: return false
        }
        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) when (parser.name) {
                "item" -> {
                    val comp = parser.getAttributeValue(null, "component") ?: ""
                    val dr = parser.getAttributeValue(null, "drawable")
                    // ComponentInfo{pkg/cls}
                    val inner = comp.substringAfter('{', "").substringBefore('}', "")
                    if (dr != null && inner.contains('/')) {
                        val (p, c) = inner.split('/', limit = 2)
                        map.putIfAbsent("$p/${if (c.startsWith(".")) p + c else c}", dr)
                    }
                }
                "iconback" -> for (i in 0 until parser.attributeCount) parser.getAttributeValue(i)?.let { backs += it }
                "iconmask" -> mask = parser.getAttributeValue(null, "img1")
                "iconupon" -> upon = parser.getAttributeValue(null, "img1")
                "scale" -> scale = parser.getAttributeValue(null, "factor")?.toFloatOrNull()?.coerceIn(0.3f, 1f) ?: 1f
            }
            ev = parser.next()
        }
        AppLog.i("launcher", "icon pack $pkg: ${map.size} icons, back=${backs.size} mask=${mask != null} scale=$scale")
        return map.isNotEmpty() || backs.isNotEmpty()
    }

    companion object {
        private val ACTIONS = listOf("org.adw.launcher.THEMES", "com.novalauncher.THEME", "com.gau.go.launcherex.theme",
            "com.anddoes.launcher.THEME", "com.teslacoilsw.launcher.THEME")
        @Volatile private var current: IconPack? = null

        /** Installed icon packs: package to label. */
        fun installed(ctx: Context): List<Pair<String, String>> {
            val pm = ctx.packageManager
            return ACTIONS.flatMap { a -> pm.queryIntentActivities(Intent(a), 0) }
                .distinctBy { it.activityInfo.packageName }
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .sortedBy { it.second.lowercase() }
        }

        /** Loaded pack for [pkg] (cached), null = none or broken. Call off the main thread. */
        fun get(ctx: Context, pkg: String): IconPack? {
            if (pkg.isEmpty()) return null
            current?.let { if (it.pkg == pkg) return it }
            val p = runCatching { IconPack(pkg, ctx.packageManager.getResourcesForApplication(pkg)).takeIf { it.load() } }
                .onFailure { AppLog.w("launcher", "icon pack $pkg not loadable", it) }.getOrNull()
            current = p
            return p
        }
    }
}

/**
 * App not in a pack without back/mask (e.g. line-icon packs): the app's monochrome theme icon
 * (Android 13+) in light grey, else its icon without colour, so it still matches the pack.
 */
internal fun plainIcon(own: Drawable, px: Int): Bitmap {
    val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    val mono = if (android.os.Build.VERSION.SDK_INT >= 33) (own as? android.graphics.drawable.AdaptiveIconDrawable)?.monochrome else null
    if (mono != null) {
        val extra = (px * 0.25f).toInt()
        mono.mutate().setTint(0xFFE6E9F5.toInt())
        mono.setBounds(-extra, -extra, px + extra, px + extra); mono.draw(c)
    } else {
        val inset = (px * 0.1f).toInt()
        val layer = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        own.setBounds(inset, inset, px - inset, px - inset); own.draw(Canvas(layer))
        val grey = android.graphics.ColorMatrix().apply { setSaturation(0f) }
        c.drawBitmap(layer, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = android.graphics.ColorMatrixColorFilter(grey) })
    }
    return out
}
