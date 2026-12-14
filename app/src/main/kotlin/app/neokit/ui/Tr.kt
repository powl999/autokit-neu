package app.neokit.ui

import android.content.Context

/** German/English text for the Phase 10/11 screens (follows the app language like the string resources). */
fun Context.tr(de: String, en: String): String =
    if (resources.configuration.locales[0].language == "en") en else de

/** "1:05 h" / "12 min" from milliseconds. */
fun fmtDuration(ms: Long): String {
    val m = ms / 60_000
    return if (m >= 60) "%d:%02d h".format(m / 60, m % 60) else "$m min"
}
