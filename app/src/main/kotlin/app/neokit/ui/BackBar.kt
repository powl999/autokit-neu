package app.neokit.ui

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import app.neokit.core.AppLog
import app.neokit.logic.Pages

/**
 * Stage 3 of the DSP embedding: while the DSP app is in front, a small tab at the screen edge leads
 * back to the home screen, exactly onto the page the app was opened from. Needs "display over other
 * apps"; without it the radio's own Home key is the way back (the home screen keeps its page).
 */
object BackBar {
    private var view: View? = null

    fun canShow(ctx: Context) = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx)

    fun show(ctx: Context, returnPage: Int = Pages.SOUND, rightSide: Boolean = true) {
        if (view != null || !canShow(ctx)) return
        val app = ctx.applicationContext
        val wm = app.getSystemService(WindowManager::class.java)
        val d = app.resources.displayMetrics.density
        val v = Tab(app, rightSide)
        v.setOnClickListener {
            hide(app)
            app.startActivity(Intent(app, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_PAGE, returnPage)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val lp = WindowManager.LayoutParams((34 * d).toInt(), (120 * d).toInt(), type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT)
        lp.gravity = (if (rightSide) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
        try {
            wm.addView(v, lp)
            view = v
        } catch (e: Exception) {
            AppLog.w("launcher", "back bar refused", e)
        }
    }

    fun hide(ctx: Context) {
        val v = view ?: return
        view = null
        runCatching { ctx.applicationContext.getSystemService(WindowManager::class.java).removeView(v) }
    }

    /** Rounded tab with an arrow towards the inside of the screen. */
    private class Tab(ctx: Context, val right: Boolean) : View(ctx) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6101320.toInt() }
        private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        private val box = RectF()
        private val path = Path()

        init { isClickable = true; contentDescription = "NeoKit" }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val r = w * 0.6f
            // the outer side runs off the screen edge
            if (right) box.set(0f, 0f, w + r, h) else box.set(-r, 0f, w, h)
            c.drawRoundRect(box, r, r, fill)
            arrow.strokeWidth = w * 0.12f
            val cx = w / 2; val cy = h / 2; val s = w * 0.22f
            path.reset()
            if (right) { path.moveTo(cx + s / 2, cy - s); path.lineTo(cx - s / 2, cy); path.lineTo(cx + s / 2, cy + s) }
            else { path.moveTo(cx - s / 2, cy - s); path.lineTo(cx + s / 2, cy); path.lineTo(cx - s / 2, cy + s) }
            c.drawPath(path, arrow)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            alpha = if (e.actionMasked == MotionEvent.ACTION_DOWN) 0.7f else 1f
            return super.onTouchEvent(e)
        }
    }
}
