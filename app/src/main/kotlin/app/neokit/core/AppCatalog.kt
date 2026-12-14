package app.neokit.core

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.util.LruCache
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The radio's other apps for the launcher pages. The list loads in the background and is kept;
 * installing or removing an app reloads it and tells the listeners. Icons are rendered once to the
 * tile size ([IconRenderer]), cached in memory and on disk (smooth scrolling on the radio).
 */
object AppCatalog {
    class App(val pkg: String, val cls: String, val label: String) {
        override fun toString() = label
    }

    private lateinit var appCtx: Context
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "neokit-apps").apply { priority = Thread.MIN_PRIORITY } }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var cache: List<App>? = null
    private val listeners = ArrayList<() -> Unit>()
    private val bitmaps = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        runCatching {
            ctx.getSystemService(LauncherApps::class.java).registerCallback(object : LauncherApps.Callback() {
                override fun onPackageRemoved(p: String, u: UserHandle) = changed(p)
                override fun onPackageAdded(p: String, u: UserHandle) = changed(p)
                override fun onPackageChanged(p: String, u: UserHandle) = changed(p)
                override fun onPackagesAvailable(p: Array<out String>, u: UserHandle, r: Boolean) = changed(null)
                override fun onPackagesUnavailable(p: Array<out String>, u: UserHandle, r: Boolean) = changed(null)
            }, main)
        }.onFailure { AppLog.w("launcher", "no package callback", it) }
        // first load is started by the home screen after its first frame (start time)
    }

    private fun changed(pkg: String?) {
        AppLog.d("launcher", "apps changed: ${pkg ?: "several"}")
        if (pkg != null) dropIcon(pkg)
        loadAsync()
    }

    /** Called on the main thread after each (re)load. Returns the remover. */
    fun observe(l: () -> Unit): () -> Unit { listeners += l; return { listeners -= l } }

    /** First load, once. */
    fun warmUp() { if (cache == null && !loading) loadAsync() }
    @Volatile private var loading = false

    fun loadAsync() {
        loading = true
        io.execute {
            val t = System.nanoTime()
            val list = query(appCtx)
            AppLog.d("launcher", "app list ${list.size} in ${(System.nanoTime() - t) / 1_000_000} ms")
            main.post { cache = list; loading = false; listeners.toList().forEach { it() } }
        }
    }

    /** Current list or null while the first load is still running. Never blocks. */
    fun cached(): List<App>? = cache

    /** Synchronous list (settings screens); uses the cache when there is one. */
    fun launchable(ctx: Context): List<App> = cache ?: query(ctx).also { cache = it }

    private fun query(ctx: Context): List<App> {
        val pm = ctx.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo.packageName != ctx.packageName && it.activityInfo.exported }
            .map { App(it.activityInfo.packageName, it.activityInfo.name, it.loadLabel(pm).toString()) }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase(Locale.getDefault()) }
    }

    fun find(ctx: Context, pkg: String): App? = launchable(ctx).firstOrNull { it.pkg == pkg }

    /** Raw icon (dialogs, renderer). */
    fun icon(ctx: Context, a: App): Drawable? = runCatching {
        val cmp = ctx.packageManager.getLaunchIntentForPackage(a.pkg)?.component ?: android.content.ComponentName(a.pkg, a.cls)
        ctx.packageManager.getActivityInfo(cmp, 0).loadIcon(ctx.packageManager)
    }.getOrNull()

    private val st get() = (appCtx as app.neokit.NeoKitApp).settings
    private fun pack() = st.iconPack
    private fun style(a: App) = if (pack().isEmpty() || !st.iconWatercolor) "" else
        "w" + (Watercolor.parse(st.iconColors)[a.pkg]?.let { "%06X".format(it and 0xFFFFFF) } ?: "")
    private fun key(a: App, px: Int, tile: Boolean) = "${a.pkg}@$px${if (tile) "t" else "p"}~${pack()}${style(a)}"

    /** Rendered icon from memory, or null (then [iconAsync] renders it). */
    fun iconBitmap(a: App, px: Int, tile: Boolean): Bitmap? = bitmaps.get(key(a, px, tile))

    /** Renders (or reads from the disk cache) in the background, [done] on the main thread. */
    fun iconAsync(a: App, px: Int, tile: Boolean, done: (Bitmap) -> Unit) {
        io.execute {
            val k = key(a, px, tile)
            val b = bitmaps.get(k)
                ?: (readDisk(a, k) ?: renderIcon(a, px, tile).also { writeDisk(a, k, it) })
                    .also { bitmaps.put(k, it) }
            main.post { done(b) }
        }
    }

    private fun version(a: App): Long = runCatching {
        val pi = appCtx.packageManager.getPackageInfo(a.pkg, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }.getOrDefault(0)

    private fun iconDir() = File(appCtx.cacheDir, "icons")

    /** After an icon import: drop memory and disk icon caches. */
    fun clearIconCache() { bitmaps.evictAll(); runCatching { iconDir().deleteRecursively() } }
    private fun diskFile(a: App, k: String) = File(iconDir(), "${k}_${version(a)}.png")

    private fun readDisk(a: App, k: String): Bitmap? = runCatching {
        val f = diskFile(a, k)
        if (f.exists()) android.graphics.BitmapFactory.decodeFile(f.path) else null
    }.getOrNull()

    private fun writeDisk(a: App, k: String, b: Bitmap) {
        runCatching {
            val f = diskFile(a, k)
            f.parentFile?.mkdirs()
            f.parentFile?.listFiles { x -> x.name.startsWith(k + "_") }?.forEach { it.delete() }   // older versions
            f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** Icon pack first (if chosen), else the uniform tile. */
    private fun renderIcon(a: App, px: Int, tile: Boolean): Bitmap {
        val own = icon(appCtx, a)
        (if (pack() == IconImport.ID) IconImport.render(appCtx, a, own, px) else IconPack.get(appCtx, pack())?.render(a, own, px))?.let { b ->
            if (!st.iconWatercolor) return b
            // watercolour wash in the app's colour (own choice or taken from its original icon)
            val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(out)
            Watercolor.wash(c, px, Watercolor.parse(st.iconColors)[a.pkg] ?: Watercolor.colourOf(own, a.pkg), a.pkg)
            val inset = (px * 0.13f).toInt()
            c.drawBitmap(b, null, android.graphics.Rect(inset, inset, px - inset, px - inset),
                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            return out
        }
        return IconRenderer.render(appCtx, a, own, px, tile)
    }

    /** Icon settings of one app changed: render again on next use. */
    fun refreshIcon(pkg: String) = dropIcon(pkg)

    private fun dropIcon(pkg: String) {
        bitmaps.snapshot().keys.filter { it.startsWith("$pkg@") }.forEach { bitmaps.remove(it) }
        runCatching { iconDir().listFiles { x -> x.name.startsWith("$pkg@") }?.forEach { it.delete() } }
    }

    /** Starts the app's launcher activity; false if the radio refuses. */
    fun open(ctx: Context, a: App): Boolean = try {
        val i = ctx.packageManager.getLaunchIntentForPackage(a.pkg)
            ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(a.pkg, a.cls)
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        AppLog.w("launcher", "cannot start ${a.pkg}", e)
        false
    }

    /** The DSP app the user chose in the settings; nothing is assumed. */
    fun dsp(ctx: Context, chosen: String): App? =
        if (chosen.isEmpty()) null else launchable(ctx).firstOrNull { it.pkg == chosen }

    /** All apps for the DSP choice; names that look like a DSP/equaliser come first (order only). */
    fun dspCandidates(ctx: Context, chosen: String): List<App> =
        launchable(ctx).sortedWith(compareByDescending<App> { it.pkg == chosen }.thenByDescending { looksLikeDsp(it) })

    fun looksLikeDsp(a: App): Boolean {
        val l = a.label.lowercase(Locale.ROOT)
        val p = a.pkg.lowercase(Locale.ROOT)
        return l == "dsp" || l == "eq" || l.contains("dsp") || l.contains("equalizer") || l.contains("klang") ||
            l.contains("sound") || p.contains(".dsp") || p.endsWith(".eq")
    }
}
