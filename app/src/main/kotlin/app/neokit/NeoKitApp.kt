package app.neokit

import android.app.Application
import app.neokit.core.AppLog
import app.neokit.core.Marks
import app.neokit.core.Settings
import app.neokit.ui.Glass
import app.neokit.ui.Night

class NeoKitApp : Application() {
    lateinit var settings: Settings
        private set

    override fun onCreate() {
        super.onCreate()
        Marks.mark(Marks.M.APP_CREATE)
        settings = Settings(this)
        Glass.accentOverride = Glass.accents.firstOrNull { it.first == settings.accent }?.second
        AppLog.init(this)
        AppLog.verbose = settings.logVerbose
        Night.init(this, settings)
        app.neokit.ui.EmbedProbe.init(this)
        app.neokit.core.AppCatalog.init(this)
    }
}
