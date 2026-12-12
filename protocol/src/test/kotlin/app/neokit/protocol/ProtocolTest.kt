package app.neokit.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WireTest {
    @Test fun headerLayout() {
        val h = Wire.header(MsgType.HEARTBEAT, 0)
        // aa 55 aa 55 | 00000000 | aa000000 | 55ffffff
        assertEquals("aa55aa5500000000aa00000055ffffff", h.joinToString("") { "%02x".format(it) })
        val info = Wire.checkHeader(h, 0)
        assertEquals(Wire.HeaderInfo(0xAA, 0), info)
    }

    @Test fun rejectsBadCheckWord() {
        val h = Wire.header(MsgType.COMMAND, 4)
        h[12] = 0
        assertNull(Wire.checkHeader(h, 0))
    }

    @Test fun rejectsOversizedLength() {
        val h = Wire.header(MsgType.VIDEO, Wire.MAX_PAYLOAD + 1)
        assertNull(Wire.checkHeader(h, 0))
    }
}

class FrameParserTest {
    private fun collect(chunks: List<ByteArray>): List<Pair<Int, ByteArray>> {
        val out = ArrayList<Pair<Int, ByteArray>>()
        val p = FrameParser(64) { t, b -> out += t to b }
        chunks.forEach { p.feed(it) }
        return out
    }

    @Test fun byteByByte() {
        val stream = Outgoing.command(Cmd.WIFI_ENABLE) + Outgoing.heartbeat() + Outgoing.sendString("/etc/box_name", "x")
        val got = collect(stream.map { byteArrayOf(it) })
        assertEquals(listOf(MsgType.COMMAND, MsgType.HEARTBEAT, MsgType.SEND_FILE), got.map { it.first })
    }

    @Test fun resyncsAfterGarbage() {
        val stream = byteArrayOf(1, 2, 3, 0xAA.toByte(), 0x55, 9) + Outgoing.command(7) + ByteArray(5) + Outgoing.command(8)
        val out = ArrayList<Int>()
        val p = FrameParser { t, b -> out += ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int }
        p.feed(stream)
        assertEquals(listOf(7, 8), out)
        assertTrue(p.resyncs > 0)
    }

    @Test fun growsForLargePayload() {
        val big = ByteArray(300_000) { (it % 251).toByte() }
        val got = collect(listOf(Wire.message(MsgType.VIDEO, big)))
        assertEquals(1, got.size)
        assertContentEquals(big, got[0].second)
    }
}

class MessagesTest {
    private fun le(vararg ints: Int): ByteArray {
        val b = ByteBuffer.allocate(ints.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        ints.forEach { b.putInt(it) }
        return b.array()
    }

    private fun audio(decode: Int, vol: Float, type: Int, body: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(12 + body.size).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(decode).putFloat(vol).putInt(type).put(body)
        return b.array()
    }

    @Test fun plugged() {
        assertEquals(DongleMessage.Plugged(5, 1), DongleMessage.parse(MsgType.PLUGGED, le(5, 1)))
        assertEquals(DongleMessage.Plugged(3, null), DongleMessage.parse(MsgType.PLUGGED, le(3)))
    }

    @Test fun audioVariants() {
        val cmd = DongleMessage.parse(MsgType.AUDIO, audio(5, 0f, 2, byteArrayOf(AudioCmd.NAVI_START.toByte())))
        assertIs<DongleMessage.Audio>(cmd)
        assertEquals(AudioCmd.NAVI_START, cmd.command)
        assertEquals(2, cmd.audioType)

        val vol = DongleMessage.parse(MsgType.AUDIO, audio(4, 0.2f, 1, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(0.5f).array()))
        assertIs<DongleMessage.Audio>(vol)
        assertEquals(0.5f, vol.volumeDuration)
        assertEquals(0.2f, vol.volume)

        val pcm = DongleMessage.parse(MsgType.AUDIO, audio(4, 0f, 1, ByteArray(7680)))
        assertIs<DongleMessage.Audio>(pcm)
        assertEquals(7680, pcm.pcmBytes)
        assertNull(pcm.command)
    }

    @Test fun openedAndVideo() {
        val o = DongleMessage.parse(MsgType.OPEN, le(1280, 720, 30, 5, 49152, 2, 2))
        assertEquals(DongleMessage.Opened(1280, 720, 30, 5, 49152, 2, 2), o)
        val v = DongleMessage.parse(MsgType.VIDEO, le(800, 480, 0, 100, 0) + ByteArray(100))
        assertEquals(DongleMessage.Video(800, 480, 0, 100), v)
    }

    @Test fun textTrimsNul() {
        val t = DongleMessage.parse(MsgType.SOFTWARE_VERSION, "2025.10.15.1127CAY\u0000".toByteArray())
        assertEquals(DongleMessage.Text(MsgType.SOFTWARE_VERSION, "2025.10.15.1127CAY"), t)
    }

    @Test fun truncatedPayloadIsUnknownNotCrash() {
        assertIs<DongleMessage.Unknown>(DongleMessage.parse(MsgType.OPEN, le(1, 2)))
        assertIs<DongleMessage.Unknown>(DongleMessage.parse(MsgType.AUDIO, ByteArray(5)))
    }
}

class OutgoingTest {
    @Test fun sendFileLayout() {
        val m = Outgoing.sendInt(DongleFile.DPI, 160)
        val p = ByteBuffer.wrap(m, 16, m.size - 16).order(ByteOrder.LITTLE_ENDIAN)
        val nameLen = p.int
        assertEquals("/tmp/screen_dpi".length + 1, nameLen)
        val name = ByteArray(nameLen).also { p.get(it) }
        assertEquals("/tmp/screen_dpi\u0000", String(name))
        assertEquals(4, p.int)
        assertEquals(160, p.int)
        assertEquals(0, p.remaining())
    }

    @Test fun touchScaling() {
        val m = Outgoing.touch(Outgoing.TouchAction.DOWN, 0.5f, 1.2f)
        val p = ByteBuffer.wrap(m, 16, 16).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(14, p.int); assertEquals(5000, p.int); assertEquals(10000, p.int); assertEquals(0, p.int)
    }

    @Test fun openPayload() {
        val m = Outgoing.open(1024, 600, 30)
        val o = DongleMessage.parse(MsgType.OPEN, m.copyOfRange(16, m.size))
        assertEquals(DongleMessage.Opened(1024, 600, 30, 5, 49152, 2, 2), o)
    }

    @Test fun initSequenceOrderAndContent() {
        val c = SessionConfig(width = 1024, height = 600, dpi = 140, micSource = SessionConfig.MicSource.BOX, wifi5g = false)
        val seq = InitSequence.build(c, 1_700_000_000_000)
        val types = seq.map { Wire.checkHeader(it, 0)!!.type }
        assertEquals(MsgType.SEND_FILE, types[0])
        assertEquals(MsgType.OPEN, types[1])
        val cmds = seq.filter { Wire.checkHeader(it, 0)!!.type == MsgType.COMMAND }
            .map { ByteBuffer.wrap(it, 16, 4).order(ByteOrder.LITTLE_ENDIAN).int }
        assertEquals(listOf(Cmd.WIFI_ENABLE, Cmd.WIFI_24G, Cmd.MIC_BOX, Cmd.AUDIO_TRANSFER_OFF), cmds)
        val json = InitSequence.boxSettingsJson(c, 1_700_000_000_000)
        assertEquals(mapOf("mediaDelay" to "300", "syncTime" to "1700000000", "androidAutoSizeW" to "1024", "androidAutoSizeH" to "600"), Json.flat(json))
    }

    @Test fun micAudioHeader() {
        val m = Outgoing.micAudio(ByteArray(640), 0, 640)
        val a = DongleMessage.parse(MsgType.AUDIO, m.copyOfRange(16, m.size))
        assertEquals(DongleMessage.Audio(5, 0f, 3, null, null, 640), a)
    }

    @Test fun jsonFlatParsesDongleSettings() {
        val j = """{"uuid":"6920c2","MFD":"20251015","boxType":"YA","HiCar":1,"WiFiChannel":36}"""
        val m = Json.flat(j)
        assertEquals("YA", m["boxType"]); assertEquals("36", m["WiFiChannel"]); assertEquals("1", m["HiCar"])
    }
}

class LinkStateMachineTest {
    private var t = 0L
    private val sm = LinkStateMachine({ t })

    private fun timers(fx: List<LinkStateMachine.Effect>) = fx.filterIsInstance<LinkStateMachine.Effect.Timer>()

    @Test fun resetDongleHoldsThenReopens() {
        sm.handle(LinkStateMachine.Event.Start)
        sm.handle(LinkStateMachine.Event.DongleAttached)
        sm.handle(LinkStateMachine.Event.TransportOpened)
        sm.handle(LinkStateMachine.Event.DongleAlive)
        sm.handle(LinkStateMachine.Event.Plugged(5))
        val fx = sm.handle(LinkStateMachine.Event.ResetDongle("test", 15_000))
        assertTrue(LinkStateMachine.Effect.CloseTransport in fx)
        assertTrue(sm.state is LinkStateMachine.State.Backoff)
        val timer = timers(fx).single()
        assertEquals(15_000L, timer.delayMs)
        assertTrue(LinkStateMachine.Effect.OpenTransport in sm.handle(LinkStateMachine.Event.Timeout(timer.token)))
        assertEquals(LinkStateMachine.State.Opening, sm.state)
        // ignored when not open
        assertEquals(emptyList(), sm.handle(LinkStateMachine.Event.ResetDongle("again", 15_000)))
    }

    @Test fun happyPath() {
        assertTrue(LinkStateMachine.Effect.FindDongle in sm.handle(LinkStateMachine.Event.Start))
        assertEquals(LinkStateMachine.State.NoDongle, sm.state)
        assertTrue(LinkStateMachine.Effect.OpenTransport in sm.handle(LinkStateMachine.Event.DongleAttached))
        val fx = sm.handle(LinkStateMachine.Event.TransportOpened)
        assertTrue(LinkStateMachine.Effect.SendInit in fx)
        assertEquals(LinkStateMachine.State.Starting, sm.state)
        sm.handle(LinkStateMachine.Event.DongleAlive)
        assertEquals(LinkStateMachine.State.WaitingForPhone, sm.state)
        sm.handle(LinkStateMachine.Event.Plugged(PhoneType.ANDROID_AUTO))
        assertEquals(LinkStateMachine.State.PhoneConnected(5), sm.state)
        sm.handle(LinkStateMachine.Event.VideoFrame)
        assertEquals(LinkStateMachine.State.Streaming(5), sm.state)
        sm.handle(LinkStateMachine.Event.Unplugged)
        assertEquals(LinkStateMachine.State.WaitingForPhone, sm.state)
    }

    @Test fun backoffGrowsAndResets() {
        sm.handle(LinkStateMachine.Event.Start)
        sm.handle(LinkStateMachine.Event.DongleAttached)
        val delays = ArrayList<Long>()
        repeat(7) {
            val fx = sm.handle(LinkStateMachine.Event.TransportFailed("io"))
            assertTrue(sm.state is LinkStateMachine.State.Backoff)
            val timer = timers(fx).single()
            delays += timer.delayMs
            val reopen = sm.handle(LinkStateMachine.Event.Timeout(timer.token))
            assertTrue(LinkStateMachine.Effect.OpenTransport in reopen)
        }
        assertEquals(listOf(500L, 1000, 2000, 4000, 8000, 10000, 10000), delays)
        // stable connection resets the counter
        sm.handle(LinkStateMachine.Event.TransportOpened)
        sm.handle(LinkStateMachine.Event.DongleAlive)
        t += 25_000
        sm.handle(LinkStateMachine.Event.DongleAlive)
        assertEquals(0, sm.attempt)
    }

    @Test fun startTimeoutBacksOff() {
        sm.handle(LinkStateMachine.Event.Start)
        sm.handle(LinkStateMachine.Event.DongleAttached)
        val timer = timers(sm.handle(LinkStateMachine.Event.TransportOpened)).single()
        val fx = sm.handle(LinkStateMachine.Event.Timeout(timer.token))
        assertTrue(LinkStateMachine.Effect.CloseTransport in fx)
        assertTrue(sm.state is LinkStateMachine.State.Backoff)
    }

    @Test fun staleTimerIsIgnored() {
        sm.handle(LinkStateMachine.Event.Start)
        sm.handle(LinkStateMachine.Event.DongleAttached)
        val start = timers(sm.handle(LinkStateMachine.Event.TransportOpened)).single()
        sm.handle(LinkStateMachine.Event.DongleAlive)
        assertEquals(emptyList(), sm.handle(LinkStateMachine.Event.Timeout(start.token)).filterNot { it is LinkStateMachine.Effect.StateChanged })
        assertEquals(LinkStateMachine.State.WaitingForPhone, sm.state)
    }

    @Test fun silenceTimeoutReconnects() {
        sm.handle(LinkStateMachine.Event.Start)
        sm.handle(LinkStateMachine.Event.DongleAttached)
        sm.handle(LinkStateMachine.Event.TransportOpened)
        val silence = timers(sm.handle(LinkStateMachine.Event.DongleAlive)).single()
        t += 5_000
        sm.handle(LinkStateMachine.Event.DongleAlive)
        // timer fires at t=15 s, but the link was alive at t=5 s -> re-armed for the rest, not dead
        t = 15_000
        val rearm = sm.handle(LinkStateMachine.Event.Timeout(silence.token))
        val next = timers(rearm).single()
        assertEquals(5_000, next.delayMs)
        t = 20_000
        val dead = sm.handle(LinkStateMachine.Event.Timeout(next.token))
        assertTrue(LinkStateMachine.Effect.CloseTransport in dead)
        assertTrue(sm.state is LinkStateMachine.State.Backoff)
    }

    @Test fun detachGoesToNoDongleAndAttachReopens() {
        sm.handle(LinkStateMachine.Event.Start)
        sm.handle(LinkStateMachine.Event.DongleAttached)
        sm.handle(LinkStateMachine.Event.TransportOpened)
        val fx = sm.handle(LinkStateMachine.Event.DongleDetached)
        assertTrue(LinkStateMachine.Effect.CloseTransport in fx)
        assertEquals(LinkStateMachine.State.NoDongle, sm.state)
        assertTrue(LinkStateMachine.Effect.OpenTransport in sm.handle(LinkStateMachine.Event.DongleAttached))
    }

    @Test fun permissionFlow() {
        sm.handle(LinkStateMachine.Event.Start)
        sm.handle(LinkStateMachine.Event.DongleAttached)
        assertTrue(LinkStateMachine.Effect.RequestPermission in sm.needPermission())
        assertEquals(LinkStateMachine.State.NeedPermission, sm.state)
        assertTrue(LinkStateMachine.Effect.OpenTransport in sm.handle(LinkStateMachine.Event.PermissionGranted))
    }

    @Test fun stopClosesEverything() {
        sm.handle(LinkStateMachine.Event.Start)
        sm.handle(LinkStateMachine.Event.DongleAttached)
        sm.handle(LinkStateMachine.Event.TransportOpened)
        assertTrue(LinkStateMachine.Effect.CloseTransport in sm.handle(LinkStateMachine.Event.Stop))
        assertEquals(LinkStateMachine.State.Stopped, sm.state)
        assertTrue(sm.handle(LinkStateMachine.Event.DongleAttached).isEmpty())
    }
}

class StallPolicyTest {
    private val p = StallPolicy()

    @Test fun firstStallSwitchesBandLaterOnesOnlyReset() {
        p.start(setting24g = false)
        assertIs<StallPolicy.Decision.Use24g>(p.stalled())
        assertTrue(p.use24g)
        assertIs<StallPolicy.Decision.Reset>(p.stalled())
        assertIs<StallPolicy.Decision.Reset>(p.stalled())
    }

    @Test fun neverForces5GhzWhen24IsSet() {
        p.start(setting24g = true)
        assertIs<StallPolicy.Decision.Reset>(p.stalled())
        assertTrue(p.use24g)
    }

    @Test fun serviceStartAppliesTheSettingAgain() {
        p.start(setting24g = false)
        p.stalled()
        p.start(setting24g = false)
        assertEquals(false, p.use24g)
    }

    @Test fun plugWithoutPictureCountsOnlyWhenItLasted() {
        p.start(setting24g = false)
        p.onPlugged(1_000)
        assertEquals(false, p.onUnplugged(9_000))   // 8 s: let the dongle retry by itself
        assertEquals(true, p.onUnplugged(11_000))
    }

    @Test fun threeShortPlugsWithoutPictureInARowCount() {
        p.start(setting24g = false)
        p.onPlugged(1_000)
        assertEquals(false, p.onUnplugged(6_000))
        p.onPlugged(20_000)
        assertEquals(false, p.onUnplugged(25_000))
        p.onPlugged(40_000)
        assertEquals(true, p.onUnplugged(45_000))
    }

    @Test fun pictureClearsTheFailedPlugCounter() {
        p.start(setting24g = false)
        p.onPlugged(1_000)
        p.onUnplugged(6_000)
        p.onPlugged(20_000)
        p.onVideo()
        p.onUnplugged(60_000)
        p.onPlugged(70_000)
        assertEquals(false, p.onUnplugged(75_000))   // first short failure again
        assertEquals(true, p.onUnplugged(85_000))    // but a long one counts at once
    }

    @Test fun pictureEndsTheWatch() {
        p.start(setting24g = false)
        p.onPlugged(1_000)
        p.onVideo()
        assertEquals(false, p.onUnplugged(60_000))
        // next plug is watched again
        p.onPlugged(70_000)
        assertEquals(true, p.onUnplugged(85_000))
    }
}

class KeyMapTest {
    @Test fun defaultsAndFallback() {
        val m = KeyMap()
        assertEquals(KeyAction.NEXT, m.resolve("key:87"))
        assertEquals(KeyAction.NEXT, m.resolve("media:87"))
        assertEquals(KeyAction.NONE, m.resolve("bc:com.vendor.KEY#3"))
    }

    @Test fun learnAndRoundTrip() {
        val m = KeyMap()
        m["bc:com.vendor.KEY#3"] = KeyAction.VOICE
        m["key:87"] = KeyAction.PREV
        val back = KeyMap.parse(m.serialize())
        assertEquals(KeyAction.VOICE, back.resolve("bc:com.vendor.KEY#3"))
        assertEquals(KeyAction.PREV, back.resolve("key:87"))
        assertContentEquals(intArrayOf(Cmd.SELECT_DOWN, Cmd.SELECT_UP), KeyAction.SELECT.commands)
    }
}

class H264Test {
    private fun nal(type: Int, firstMb: Boolean = true, size: Int = 6): ByteArray {
        val b = ByteArray(4 + size)
        b[3] = 1
        b[4] = (0x60 or type).toByte()
        b[5] = if (firstMb) 0x88.toByte() else 0x48
        return b
    }

    @Test fun splitsAccessUnits() {
        val stream = nal(7) + nal(8) + nal(5) + nal(1) + nal(1, firstMb = false) + nal(1)
        val aus = H264.accessUnits(stream)
        assertEquals(3, aus.size)
        assertTrue(H264.isKeyFrame(aus[0]))
        assertEquals(3, H264.nalUnits(aus[0]).size)
        assertEquals(2, H264.nalUnits(aus[1]).size)
    }
}

class MockDongleTest {
    @Test fun answersOpenWithPluggedAndVideo() {
        val toHost = java.io.PipedOutputStream()
        val hostIn = java.io.PipedInputStream(toHost, 1 shl 20)
        val video = listOf(byteArrayOf(0, 0, 0, 1, 0x65, 0x88.toByte(), 1, 2), byteArrayOf(0, 0, 0, 1, 0x41, 0x88.toByte(), 3))
        val mock = MockDongle(toHost, video, 800, 480, phoneDelayMs = 10, naviEveryMs = 0)
        val init = InitSequence.build(SessionConfig(width = 800, height = 480), 0).reduce { a, b -> a + b }
        mock.feedFromHost(init, 0, init.size)
        val seen = ArrayList<DongleMessage>()
        val parser = FrameParser { t, p -> seen += DongleMessage.parse(t, p) }
        val buf = ByteArray(8192)
        val deadline = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < deadline && seen.none { it is DongleMessage.Video }) {
            val n = hostIn.read(buf)
            if (n > 0) parser.feed(buf, 0, n)
        }
        mock.stop()
        assertNotNull(seen.firstOrNull { it is DongleMessage.Plugged })
        val v = seen.first { it is DongleMessage.Video } as DongleMessage.Video
        assertEquals(800, v.width)
        assertTrue(mock.received.any { it.first == MsgType.OPEN })
    }
}
