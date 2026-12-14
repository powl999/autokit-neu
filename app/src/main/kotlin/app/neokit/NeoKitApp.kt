package app.neokit

import android.app.Application
import app.neokit.core.AppLog
import app.neokit.core.DriveData
import app.neokit.core.GpsMeter
import app.neokit.core.ObdManager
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
        app.neokit.ui.AutoDim.init(this, settings)
        GpsMeter.restorePosition(settings.lastPosition)
        DriveData.init(this)
        app.neokit.core.WeatherCache.init(this)
        Night.init(this, settings)
        ObdManager.init(this, settings)
        app.neokit.core.BridgeService.init(this, settings)
        app.neokit.ui.EmbedProbe.init(this)
        app.neokit.core.AppCatalog.init(this)
    }
}
