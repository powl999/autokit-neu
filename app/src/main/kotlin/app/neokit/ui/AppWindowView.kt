package app.neokit.ui

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.InputDevice
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import app.neokit.core.AppCatalog
import app.neokit.core.AppLog

/**
 * Another app as a window inside a launcher page (stage 1 of [EmbedProbe]): the app runs on a private
 * VirtualDisplay drawn into this view; touches are injected into that display. Reusable for any app,
 * but only used when the probe confirmed both start and touch on this device.
 */
class AppWindowView(ctx: Context, private val target: AppCatalog.App) : SurfaceView(ctx), SurfaceHolder.Callback {
    private var vd: VirtualDisplay? = null

    init { holder.addCallback(this) }

    override fun surfaceCreated(h: SurfaceHolder) {}

    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hgt: Int) {
        val dpi = resources.displayMetrics.densityDpi
        val d = vd
        if (d != null) { d.resize(w, hgt, dpi); d.surface = h.surface; return }
        try {
            val dm = context.getSystemService(DisplayManager::class.java)
            val v = dm.createVirtualDisplay("neokit-${target.pkg}", w, hgt, dpi, h.surface, 0)
            vd = v
            val launch = context.packageManager.getLaunchIntentForPackage(target.pkg)
                ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(target.pkg, target.cls)
            context.startActivity(Intent(launch).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
                ActivityOptions.makeBasic().setLaunchDisplayId(v.display.displayId).toBundle())
        } catch (e: Exception) {
            AppLog.w("embed", "cannot host ${target.pkg}", e)
        }
    }

    /** Keep the display (and the app on it) while the page is only hidden; detach the surface. */
    override fun surfaceDestroyed(h: SurfaceHolder) { vd?.surface = null }

    fun release() { runCatching { vd?.release() }; vd = null }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val id = vd?.display?.displayId ?: return false
        forward(e, id)
        return true
    }

    private fun forward(e: MotionEvent, displayId: Int) {
        try {
            val im = Class.forName("android.hardware.input.InputManager")
            val inst = im.getMethod("getInstance").invoke(null)
            val copy = MotionEvent.obtain(e)
            copy.source = InputDevice.SOURCE_TOUCHSCREEN
            MotionEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType).invoke(copy, displayId)
            im.getMethod("injectInputEvent", android.view.InputEvent::class.java, Int::class.javaPrimitiveType).invoke(inst, copy, 0)
            copy.recycle()
        } catch (t: Throwable) {
            AppLog.w("embed", "touch not forwarded", t)
        }
    }
}
