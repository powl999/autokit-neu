package app.neokit

import android.content.Context

/** Version info without generated BuildConfig. */
object BuildConfigShim {
    fun versionName(ctx: Context): String = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    }.getOrDefault("?")
}
