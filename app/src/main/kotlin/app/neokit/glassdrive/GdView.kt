package app.neokit.glassdrive

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout

/**
 * The GlassDrive picture: a SurfaceView the [GdService] decodes into. Its size is the picture
 * profile (the phone renders exactly this many pixels); touches go to the phone normalised to it.
 * A pull-down from the top edge is kept for the radio (menu), everything else goes to the phone.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class GdView(ctx: Context, private val onEdgePull: () -> Unit) : FrameLayout(ctx), SurfaceHolder.Callback {
    val surfaceView = SurfaceView(ctx)
    private val edgePx = (14 * resources.displayMetrics.density).toInt()
    private var edgeGesture = false
    private var edgeY = 0f
    private val ids = IntArray(10)
    private val xs = FloatArray(10)
    private val ys = FloatArray(10)

    init {
        addView(surfaceView, LayoutParams(-1, -1))
        surfaceView.holder.addCallback(this)
        surfaceView.setOnTouchListener { _, e -> touch(e); true }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {}

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        GdService.instance?.attachSurface(holder.surface, width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        GdService.instance?.detachSurface()
    }

    /** Call when the service started after the surface already existed. */
    fun reattach() {
        val h = surfaceView.holder
        if (h.surface?.isValid == true && surfaceView.width > 0) GdService.instance?.attachSurface(h.surface, surfaceView.width, surfaceView.height)
    }

    private fun touch(e: MotionEvent) {
        val svc = GdService.instance ?: return
        val sess = svc.session ?: return
        val w = surfaceView.width.toFloat(); val h = surfaceView.height.toFloat()
        if (w <= 0 || h <= 0) return
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { edgeGesture = e.y < edgePx; edgeY = e.y }
        }
        if (edgeGesture) {
            if (e.actionMasked == MotionEvent.ACTION_MOVE && e.y - edgeY > 3 * edgePx) { edgeGesture = false; onEdgePull() }
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) edgeGesture = false
            return
        }
        val n = minOf(e.pointerCount, 10)
        for (i in 0 until n) {
            ids[i] = e.getPointerId(i) and 0xff
            xs[i] = (e.getX(i) / w).coerceIn(0f, 1f)
            ys[i] = (e.getY(i) / h).coerceIn(0f, 1f)
        }
        val action = when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> Touch.DOWN
            MotionEvent.ACTION_UP -> Touch.UP
            MotionEvent.ACTION_MOVE -> Touch.MOVE
            MotionEvent.ACTION_CANCEL -> Touch.CANCEL
            MotionEvent.ACTION_POINTER_DOWN -> Touch.POINTER_DOWN
            MotionEvent.ACTION_POINTER_UP -> Touch.POINTER_UP
            else -> return
        }
        svc.stats.fingerDown = action != Touch.UP && action != Touch.CANCEL
        if (action == Touch.MOVE) svc.stats.moved()
        sess.sendTouch(action, e.actionIndex, ids.copyOf(n), xs.copyOf(n), ys.copyOf(n))
    }
}
