package app.neokit.protocol

/**
 * Connection state machine (auto-connect + reconnect with backoff). Pure logic:
 * [handle] takes an event and returns the side effects the caller must run.
 * Timers are effects too (no polling): the caller schedules [Effect.Timer] and feeds [Event.Timeout].
 */
class LinkStateMachine(
    private val now: () -> Long,
    private val startTimeoutMs: Long = 8_000,
    /** No message at all from the dongle for this long while connected = link dead. 0 = off. */
    private val silenceTimeoutMs: Long = 15_000,
    private val backoffMs: LongArray = longArrayOf(500, 1_000, 2_000, 4_000, 8_000, 10_000),
    /** Stable this long in WaitingForPhone/streaming resets the backoff counter. */
    private val stableResetMs: Long = 20_000,
) {
    sealed class State {
        object Stopped : State()
        object NoDongle : State()
        object NeedPermission : State()
        object Opening : State()
        object Starting : State()
        object WaitingForPhone : State()
        data class PhoneConnected(val phoneType: Int) : State() { override fun toString() = "PhoneConnected(${PhoneType.name(phoneType)})" }
        data class Streaming(val phoneType: Int) : State() { override fun toString() = "Streaming(${PhoneType.name(phoneType)})" }
        data class Backoff(val attempt: Int, val untilMs: Long, val reason: String) : State() { override fun toString() = "Backoff(#$attempt, $reason)" }

        val name: String get() = this::class.simpleName ?: "?"
        override fun toString(): String = name
    }

    sealed class Event {
        object Start : Event()
        object Stop : Event()
        object DongleAttached : Event()
        object DongleDetached : Event()
        object PermissionGranted : Event()
        object PermissionDenied : Event()
        object TransportOpened : Event()
        data class TransportFailed(val reason: String, val dongleGone: Boolean = false) : Event()
        /** Any message from the dongle (keeps the link alive). */
        object DongleAlive : Event()
        data class Plugged(val phoneType: Int) : Event()
        object Unplugged : Event()
        object VideoFrame : Event()
        /**
         * Close the link and stay away [holdMs]: without a host the dongle re-enumerates and resets
         * its phone search (measured: needed after a resolution change dropped the AA session).
         */
        data class ResetDongle(val reason: String, val holdMs: Long) : Event()
        /** A timer scheduled via [Effect.Timer] fired. */
        data class Timeout(val token: Int) : Event()
    }

    sealed class Effect {
        object FindDongle : Effect()
        object RequestPermission : Effect()
        object OpenTransport : Effect()
        object SendInit : Effect()
        object CloseTransport : Effect()
        data class Timer(val token: Int, val delayMs: Long) : Effect()
        data class StateChanged(val state: State) : Effect()
    }

    var state: State = State.Stopped
        private set
    var attempt = 0
        private set
    private var lastAliveMs = 0L
    private var stableSinceMs = -1L
    private var timerToken = 0
    private var silenceToken = -1
    private var backoffToken = -1
    private var startToken = -1

    fun handle(e: Event): List<Effect> {
        val fx = ArrayList<Effect>()
        val before = state
        when (e) {
            Event.Start -> if (state == State.Stopped) { go(State.NoDongle); fx += Effect.FindDongle }
            Event.Stop -> { if (isOpen()) fx += Effect.CloseTransport; go(State.Stopped) }
            Event.DongleAttached -> when (state) {
                State.NoDongle, is State.Backoff -> { go(State.Opening); fx += Effect.OpenTransport }
                else -> {}
            }
            Event.DongleDetached -> if (state != State.Stopped) {
                if (isOpen()) fx += Effect.CloseTransport
                go(State.NoDongle)
            }
            Event.PermissionGranted -> if (state == State.NeedPermission) { go(State.Opening); fx += Effect.OpenTransport }
            // denied: wait in NeedPermission (no request loop); the UI offers a retry
            Event.PermissionDenied -> if (state == State.Opening || state == State.NeedPermission) go(State.NeedPermission)
            Event.TransportOpened -> if (state == State.Opening) {
                go(State.Starting)
                lastAliveMs = now()
                fx += Effect.SendInit
                startToken = ++timerToken
                fx += Effect.Timer(startToken, startTimeoutMs)
            }
            is Event.TransportFailed -> if (state != State.Stopped) {
                if (isOpen()) fx += Effect.CloseTransport
                if (e.dongleGone) go(State.NoDongle) else backoff(e.reason, fx)
            }
            Event.DongleAlive -> if (isOpen()) {
                lastAliveMs = now()
                if (state == State.Starting) {
                    go(State.WaitingForPhone)
                    stableSinceMs = now()
                    armSilence(fx)
                }
                maybeResetAttempts()
            }
            is Event.Plugged -> if (isOpen()) {
                lastAliveMs = now()
                if (state == State.Starting) armSilence(fx)
                go(State.PhoneConnected(e.phoneType))
            }
            Event.Unplugged -> if (state is State.PhoneConnected || state is State.Streaming) {
                go(State.WaitingForPhone)
                stableSinceMs = now()
            }
            Event.VideoFrame -> {
                lastAliveMs = now()
                when (val s = state) {
                    is State.PhoneConnected -> { go(State.Streaming(s.phoneType)); stableSinceMs = now() }
                    State.WaitingForPhone -> go(State.Streaming(PhoneType.ANDROID_AUTO))
                    else -> {}
                }
                maybeResetAttempts()
            }
            is Event.ResetDongle -> if (isOpen()) {
                fx += Effect.CloseTransport
                stableSinceMs = -1
                backoffToken = ++timerToken
                go(State.Backoff(attempt, now() + e.holdMs, e.reason))
                fx += Effect.Timer(backoffToken, e.holdMs)
            }
            is Event.Timeout -> when (e.token) {
                startToken -> if (state == State.Starting) {
                    fx += Effect.CloseTransport
                    backoff("no answer from dongle", fx)
                }
                backoffToken -> if (state is State.Backoff) { go(State.Opening); fx += Effect.OpenTransport }
                silenceToken -> if (isOpen() && state != State.Starting) {
                    val quiet = now() - lastAliveMs
                    if (silenceTimeoutMs > 0 && quiet >= silenceTimeoutMs) {
                        fx += Effect.CloseTransport
                        backoff("dongle silent for ${quiet} ms", fx)
                    } else armSilence(fx, silenceTimeoutMs - quiet)
                }
                else -> {}
            }
        }
        // state change first: callers may re-enter while running later effects
        if (state != before) fx.add(0, Effect.StateChanged(state))
        return fx
    }

    fun isOpen() = state == State.Starting || state == State.WaitingForPhone ||
        state is State.PhoneConnected || state is State.Streaming

    private fun go(s: State) { state = s }

    private fun armSilence(fx: MutableList<Effect>, delay: Long = silenceTimeoutMs) {
        if (silenceTimeoutMs <= 0) return
        silenceToken = ++timerToken
        fx += Effect.Timer(silenceToken, maxOf(100, delay))
    }

    private fun maybeResetAttempts() {
        if (attempt > 0 && stableSinceMs >= 0 && now() - stableSinceMs >= stableResetMs) attempt = 0
    }

    private fun backoff(reason: String, fx: MutableList<Effect>) {
        val delay = backoffMs[minOf(attempt, backoffMs.size - 1)]
        attempt++
        stableSinceMs = -1
        backoffToken = ++timerToken
        go(State.Backoff(attempt, now() + delay, reason))
        fx += Effect.Timer(backoffToken, delay)
    }

    /** Called when the caller cannot open because permission is missing. */
    fun needPermission(): List<Effect> {
        if (state != State.Opening) return emptyList()
        go(State.NeedPermission)
        return listOf(Effect.StateChanged(state), Effect.RequestPermission)
    }

    /** Called when FindDongle found nothing. */
    fun noDongle(): List<Effect> = if (state == State.Opening) { go(State.NoDongle); listOf(Effect.StateChanged(state)) } else emptyList()
}
