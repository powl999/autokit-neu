package app.neokit.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import java.io.File

/**
 * One-time import of an icon pack: the pack's icons for all installed apps are stored as PNG in
 * NeoKit's own storage. Afterwards the pack app is no longer needed (can be uninstalled); apps
 * installed later get the pack-style fallback (line packs: plain grey/monochrome icon).
 */
object IconImport {
    const val ID = "imported"
    private const val PX = 192

    fun dir(ctx: Context) = File(ctx.filesDir, "iconpack")

    /** label | package | count | time | lineStyle — null = nothing imported. */
    fun info(ctx: Context): List<String>? = runCatching { File(dir(ctx), "source.txt").readText().split("|") }.getOrNull()?.takeIf { it.size >= 5 }

    @Volatile private var lineStyle: Boolean? = null
    private val missing = HashSet<String>()

    /** Runs off the main thread; [done] gets the number of icons or -1. */
    fun run(ctx: Context, packPkg: String, label: String, apps: List<AppCatalog.App>, done: (Int) -> Unit) {
        Thread({
            val n = try {
                val p = IconPack.get(ctx, packPkg) ?: throw IllegalStateException("pack not loadable")
                val tmp = File(ctx.filesDir, "iconpack.tmp").apply { deleteRecursively(); mkdirs() }
                var count = 0
                for (a in apps) {
                    val b = p.mapped(a, PX) ?: continue
                    File(tmp, a.pkg + ".png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    count++
                }
                File(tmp, "source.txt").writeText("$label|$packPkg|$count|${System.currentTimeMillis()}|${p.lineStyle}")
                val d = dir(ctx)
                d.deleteRecursively()
                if (!tmp.renameTo(d)) throw IllegalStateException("rename failed")
                synchronized(missing) { missing.clear() }
                lineStyle = null
                AppLog.i("launcher", "icon pack imported: $count icons")
                count
            } catch (e: Exception) {
                AppLog.w("launcher", "icon import failed", e); -1
            }
            done(n)
        }, "neokit-iconimport").start()
    }

    /** Imported icon for [a]; unknown app → plain icon for line packs, else null (normal tile). */
    fun render(ctx: Context, a: AppCatalog.App, own: Drawable?, px: Int): Bitmap? {
        val f = File(dir(ctx), a.pkg + ".png")
        val known = synchronized(missing) { a.pkg !in missing }
        if (known && f.exists()) {
            BitmapFactory.decodeFile(f.path)?.let { return if (it.width == px) it else Bitmap.createScaledBitmap(it, px, px, true) }
        } else synchronized(missing) { missing += a.pkg }
        val line = lineStyle ?: (info(ctx)?.getOrNull(4) == "true").also { lineStyle = it }
        return if (line && own != null) plainIcon(own, px) else null
    }
}
