package app.neokit.protocol

/** What a hardware/steering-wheel key does. [commands] are sent to the dongle in order. */
enum class KeyAction(val commands: IntArray) {
    NONE(intArrayOf()),
    NEXT(intArrayOf(Cmd.NEXT)),
    PREV(intArrayOf(Cmd.PREV)),
    PLAY_PAUSE(intArrayOf(Cmd.PLAY_PAUSE)),
    PLAY(intArrayOf(Cmd.PLAY)),
    PAUSE(intArrayOf(Cmd.PAUSE)),
    VOICE(intArrayOf(Cmd.SIRI)),
    ANSWER(intArrayOf(Cmd.ACCEPT_CALL)),
    HANGUP(intArrayOf(Cmd.REJECT_CALL)),
    HOME(intArrayOf(Cmd.HOME)),
    BACK(intArrayOf(Cmd.BACK)),
    LEFT(intArrayOf(Cmd.LEFT)),
    RIGHT(intArrayOf(Cmd.RIGHT)),
    UP(intArrayOf(Cmd.UP)),
    DOWN(intArrayOf(Cmd.DOWN)),
    SELECT(intArrayOf(Cmd.SELECT_DOWN, Cmd.SELECT_UP)),
    /** App-side actions (not sent to the dongle). */
    APP_TOGGLE_NIGHT(intArrayOf()),
    APP_SHOW_HOME(intArrayOf()),
    APP_NEXT_PAGE(intArrayOf()),
    APP_PREV_PAGE(intArrayOf());

    val isAppAction get() = name.startsWith("APP_")
}

/**
 * Key source id strings:
 *   key:<keyCode>          KeyEvent delivered to our window or accessibility service
 *   media:<keyCode>        media button via our MediaSession
 *   bc:<action>[#<extra>]  vendor broadcast (extra = distinguishing value, if any)
 */
class KeyMap(private val map: MutableMap<String, KeyAction> = defaults().toMutableMap()) {

    fun resolve(source: String): KeyAction {
        map[source]?.let { return it }
        // media buttons fall back to the plain key mapping and vice versa
        if (source.startsWith("media:")) map["key:" + source.removePrefix("media:")]?.let { return it }
        if (source.startsWith("key:")) map["media:" + source.removePrefix("key:")]?.let { return it }
        return KeyAction.NONE
    }

    operator fun set(source: String, action: KeyAction) {
        if (action == KeyAction.NONE) map.remove(source) else map[source] = action
    }

    fun entries(): Map<String, KeyAction> = map.toSortedMap()

    fun serialize(): String = map.entries.joinToString("\n") { "${it.key}=${it.value.name}" }

    companion object {
        // android.view.KeyEvent codes (kept numeric so this module stays plain JVM)
        const val KEYCODE_CALL = 5
        const val KEYCODE_ENDCALL = 6
        const val KEYCODE_DPAD_UP = 19
        const val KEYCODE_DPAD_DOWN = 20
        const val KEYCODE_DPAD_LEFT = 21
        const val KEYCODE_DPAD_RIGHT = 22
        const val KEYCODE_DPAD_CENTER = 23
        const val KEYCODE_ENTER = 66
        const val KEYCODE_HEADSETHOOK = 79
        const val KEYCODE_SEARCH = 84
        const val KEYCODE_MEDIA_PLAY_PAUSE = 85
        const val KEYCODE_MEDIA_STOP = 86
        const val KEYCODE_MEDIA_NEXT = 87
        const val KEYCODE_MEDIA_PREVIOUS = 88
        const val KEYCODE_MEDIA_PLAY = 126
        const val KEYCODE_MEDIA_PAUSE = 127
        const val KEYCODE_VOICE_ASSIST = 231
        const val KEYCODE_ASSIST = 219

        fun defaults(): Map<String, KeyAction> = mapOf(
            "key:$KEYCODE_MEDIA_NEXT" to KeyAction.NEXT,
            "key:$KEYCODE_MEDIA_PREVIOUS" to KeyAction.PREV,
            "key:$KEYCODE_MEDIA_PLAY_PAUSE" to KeyAction.PLAY_PAUSE,
            "key:$KEYCODE_HEADSETHOOK" to KeyAction.PLAY_PAUSE,
            "key:$KEYCODE_MEDIA_PLAY" to KeyAction.PLAY,
            "key:$KEYCODE_MEDIA_PAUSE" to KeyAction.PAUSE,
            "key:$KEYCODE_MEDIA_STOP" to KeyAction.PAUSE,
            "key:$KEYCODE_VOICE_ASSIST" to KeyAction.VOICE,
            "key:$KEYCODE_ASSIST" to KeyAction.VOICE,
            "key:$KEYCODE_SEARCH" to KeyAction.VOICE,
            "key:$KEYCODE_CALL" to KeyAction.ANSWER,
            "key:$KEYCODE_ENDCALL" to KeyAction.HANGUP,
            "key:$KEYCODE_DPAD_LEFT" to KeyAction.LEFT,
            "key:$KEYCODE_DPAD_RIGHT" to KeyAction.RIGHT,
            "key:$KEYCODE_DPAD_UP" to KeyAction.UP,
            "key:$KEYCODE_DPAD_DOWN" to KeyAction.DOWN,
            "key:$KEYCODE_DPAD_CENTER" to KeyAction.SELECT,
            "key:$KEYCODE_ENTER" to KeyAction.SELECT,
        )

        fun parse(text: String): KeyMap {
            val m = LinkedHashMap<String, KeyAction>()
            for (line in text.lineSequence()) {
                val i = line.lastIndexOf('=')
                if (i <= 0) continue
                val a = runCatching { KeyAction.valueOf(line.substring(i + 1).trim()) }.getOrNull() ?: continue
                m[line.substring(0, i).trim()] = a
            }
            return KeyMap(m)
        }
    }
}
