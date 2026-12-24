package app.neokit.input

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import app.neokit.NeoKitApp
import app.neokit.core.AppLog
import app.neokit.glassdrive.GdService
import app.neokit.glassdrive.GdWire
import app.neokit.link.LinkService
import app.neokit.protocol.KeyAction
import app.neokit.protocol.KeyMap
import app.neokit.ui.Night

/**
 * All ways a radio can deliver steering-wheel/hardware keys end here:
 *  - KeyEvents to our window (MainActivity) or via the optional accessibility service
 *  - media buttons through our MediaSession (radios route wheel keys to the active media session)
 *  - vendor broadcasts (list below is a guess per vendor; the learn mode shows what really arrives)
 */
object KeyRouter {
    data class Seen(val source: String, val detail: String, val action: KeyAction, val atMs: Long)

    /** Learn mode: every input goes here and is NOT executed. */
    @Volatile var learnListener: ((Seen) -> Unit)? = null
    private var service: LinkService? = null
    private var session: MediaSession? = null
    private var keyMap: KeyMap = KeyMap()
    private val main = Handler(Looper.getMainLooper())

    /** Vendor key broadcasts seen on Chinese head units (unverified, see docs/entscheidungen.md). */
    val VENDOR_ACTIONS = listOf(
        "com.microntek.irkeyDown", "com.microntek.irkeyUp", "com.microntek.KEY_DOWN",
        "com.syu.ms.keyevent", "com.syu.keyevent", "com.fyt.keyevent",
        "com.ts.main.KEY", "com.hzbhd.keyevent", "com.nwd.action.ACTION_KEY_VALUE",
        "android.intent.action.MEDIA_BUTTON",
    )

    fun reloadMap(ctx: Context) { keyMap = (ctx.applicationContext as NeoKitApp).settings.keyMap() }

    fun attach(s: LinkService) {
        service = s
        reloadMap(s)
        val f = IntentFilter()
        VENDOR_ACTIONS.forEach { f.addAction(it) }
        (s.applicationContext as NeoKitApp).settings.prefs.getString("extraKeyActions", "")!!
            .split('\n').map { it.trim() }.filter { it.isNotEmpty() }.forEach { f.addAction(it) }
        if (Build.VERSION.SDK_INT >= 33) s.registerReceiver(vendorReceiver, f, Context.RECEIVER_EXPORTED) else s.registerReceiver(vendorReceiver, f)
        session = MediaSession(s, "NeoKit").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(i: Intent): Boolean {
                    @Suppress("DEPRECATION")
                    val ev = i.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                    if (ev.action != KeyEvent.ACTION_DOWN) return true
                    return handle("media:${ev.keyCode}", KeyEvent.keyCodeToString(ev.keyCode))
                }
                override fun onPlay() { handle("media:126", "onPlay") }
                override fun onPause() { handle("media:127", "onPause") }
                override fun onSkipToNext() { handle("media:87", "onSkipToNext") }
                override fun onSkipToPrevious() { handle("media:88", "onSkipToPrevious") }
            })
        }
    }

    fun detach() {
        service?.let { runCatching { it.unregisterReceiver(vendorReceiver) } }
        session?.release()
        session = null
        service = null
    }

    /** Keep our MediaSession active (and "playing") while the phone is connected, so media keys reach us. */
    fun onLinkState(connected: Boolean) {
        main.post {
            val s = session ?: return@post
            s.setPlaybackState(PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(if (connected) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, 0, 1f).build())
            s.isActive = connected || learnListener != null
        }
    }

    fun setLearning(l: ((Seen) -> Unit)?) {
        learnListener = l
        onLinkState(service?.isStreaming() == true)
    }

    /** Returns true when the key was consumed. */
    fun handle(source: String, detail: String = ""): Boolean {
        val action = keyMap.resolve(source)
        learnListener?.let { l ->
            val seen = Seen(source, detail, action, System.currentTimeMillis())
            main.post { l(seen) }
            AppLog.i("keys", "learn: $source $detail -> $action")
            return true
        }
        if (action == KeyAction.NONE) return false
        AppLog.i("keys", "$source -> $action")
        when (action) {
            KeyAction.APP_TOGGLE_NIGHT -> Night.toggleManual()
            KeyAction.APP_SHOW_HOME -> service?.let { s ->
                s.startActivity(Intent(s, app.neokit.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            KeyAction.APP_NEXT_PAGE, KeyAction.APP_PREV_PAGE -> service?.let { s ->
                s.startActivity(Intent(s, app.neokit.ui.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    .putExtra(app.neokit.ui.MainActivity.EXTRA_PAGE_STEP, if (action == KeyAction.APP_NEXT_PAGE) 1 else -1))
            }
            // 12f: the assistant key goes to the phone while GlassDrive streams — the phone's
            // microphone listens and its audio answers (A2DP to the radio). Otherwise the old
            // dongle path (Cmd.SIRI) stays.
            // GlassDrive streams: steering-wheel keys belong to the phone (music, assistant, back),
            // the dongle path does not exist in this mode
            else -> {
                val gd = GdService.instance
                val code = phoneKey(action)
                if (gd?.state == GdService.State.STREAMING && code != 0) {
                    gd.sendKey(code, GdWire.KEY_DOWN); gd.sendKey(code, GdWire.KEY_UP)
                } else action.commands.forEach { service?.sendCommand(it) }
            }
        }
        return true
    }

    /** The Android key a GlassDrive phone understands for [a]; 0 = none. */
    fun phoneKey(a: KeyAction): Int = when (a) {
        KeyAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
        KeyAction.PREV -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        KeyAction.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        KeyAction.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
        KeyAction.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
        KeyAction.VOICE -> KeyEvent.KEYCODE_VOICE_ASSIST
        KeyAction.HOME -> KeyEvent.KEYCODE_HOME
        KeyAction.BACK -> KeyEvent.KEYCODE_BACK
        // the rotary knob (13e): GlassDrive steps pages with LEFT/RIGHT, selects with CENTER,
        // turns the media volume with UP/DOWN
        KeyAction.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
        KeyAction.RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
        KeyAction.UP -> KeyEvent.KEYCODE_DPAD_UP
        KeyAction.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
        KeyAction.SELECT -> KeyEvent.KEYCODE_DPAD_CENTER
        else -> 0
    }

    fun handleKeyEvent(ev: KeyEvent): Boolean {
        if (ev.action != KeyEvent.ACTION_DOWN || ev.repeatCount > 0) {
            // consume the matching UP of keys we map, so the system does not act on them
            return keyMap.resolve("key:${ev.keyCode}") != KeyAction.NONE || learnListener != null
        }
        return handle("key:${ev.keyCode}", KeyEvent.keyCodeToString(ev.keyCode))
    }

    private val vendorReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val extras = i.extras
            val detail = extras?.keySet()?.joinToString(", ") { k -> "$k=${extras.get(k)}" } ?: ""
            // pick a distinguishing value: first int extra (key code) if any
            val code = extras?.keySet()?.firstNotNullOfOrNull { k -> (extras.get(k) as? Int)?.let { "$it" } }
            val src = "bc:${i.action}" + (code?.let { "#$it" } ?: "")
            if (i.action == Intent.ACTION_MEDIA_BUTTON) {
                @Suppress("DEPRECATION")
                val ev = i.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
                if (ev != null) { if (ev.action == KeyEvent.ACTION_DOWN) handle("media:${ev.keyCode}", "broadcast") ; return }
            }
            handle(src, detail)
        }
    }
}
