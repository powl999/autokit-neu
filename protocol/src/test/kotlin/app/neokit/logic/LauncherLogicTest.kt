package app.neokit.logic

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

class LauncherLogicTest {
    @Test
    fun frameSummaryCountsJank() {
        val ms = longArrayOf(0, 16, 33, 50, 90, 106)          // one 40 ms frame
        val s = FrameSummary.of(LongArray(ms.size) { ms[it] * 1_000_000 }, 16.7f)
        assertEquals(5, s.frames)
        assertEquals(1, s.janky)
        assertEquals(40f, s.maxMs, 0.01f)
        assertEquals(106f / 5, s.avgMs, 0.01f)
        assertEquals(FrameSummary.EMPTY, FrameSummary.of(longArrayOf(5), 16.7f))
    }

    @Test
    fun frameLogKeepsWorst() {
        val l = FrameLog()
        l.add(FrameSummary(10, 17f, 20f, 0))
        l.add(FrameSummary(10, 20f, 50f, 2))
        l.add(FrameSummary(10, 17f, 18f, 0))
        assertEquals(50f, l.worst.maxMs, 0f)
        assertEquals(18f, l.last.maxMs, 0f)
        assertEquals(3, l.switches)
        assertEquals(2 * 100f / 30, l.jankyPct(), 0.01f)
    }

    @Test
    fun redrawGateOnlyOnChangeAndThrottled() {
        val g = RedrawGate(33)
        assertEquals(0L, g.offer(50, 1000))        // first value: draw now
        assertEquals(-1L, g.offer(50, 1010))       // unchanged: nothing
        assertEquals(23L, g.offer(51, 1010))       // changed too early: later
        assertEquals(-1L, g.offer(52, 1020))       // still pending: the scheduled draw shows 52
        g.drawn(1033)
        assertEquals(-1L, g.offer(52, 1040))       // 52 already shown
        assertEquals(0L, g.offer(53, 1070))        // 37 ms later: now
        g.invalidate()
        assertEquals(0L, g.offer(53, 1200))        // forced
    }

    @Test
    fun favouritesMoveAndToggle() {
        var f = AppLists.parse("a|b|c||a")
        assertEquals(listOf("a", "b", "c"), f)
        f = AppLists.move(f, "c", -1)
        assertEquals(listOf("a", "c", "b"), f)
        f = AppLists.move(f, "a", -5)
        assertEquals(listOf("a", "c", "b"), f)
        f = AppLists.move(f, "a", 9)
        assertEquals(listOf("c", "b", "a"), f)
        f = AppLists.toggle(f, "b")
        assertEquals(listOf("c", "a"), f)
        f = AppLists.toggle(f, "d")
        assertEquals("c|a|d", AppLists.join(f))
    }

    @Test
    fun hidingRules() {
        assertFalse(AppLists.canHide("app.neokit", "app.neokit"))
        assertFalse(AppLists.canHide("com.android.settings", "app.neokit"))
        assertTrue(AppLists.canHide("com.spotify.music", "app.neokit"))
        val all = listOf("a", "b", "c", "d")
        assertEquals(listOf("a", "c"), AppLists.visible(all, listOf("b", "d")))
        assertEquals(listOf("c"), AppLists.favourites(all, listOf("x", "c", "b"), listOf("b")))
    }

    @Test
    fun pageStepWraps() {
        assertEquals(Pages.SOUND, Pages.step(Pages.AUTO, 1))
        assertEquals(Pages.WIDGETS, Pages.step(Pages.AUTO, -1))
        assertEquals(Pages.AUTO, Pages.step(Pages.WIDGETS, 1))
    }
}
