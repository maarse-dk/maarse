package dk.maarse.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A live sweep must be sent again when the link comes back, and the page must say it is reconnecting meanwhile. */
class SweepResumeTest {
    private val a = SpectrumRange.DEFAULT
    private val other = SpectrumRange.Band(430_000, 157, 64)

    @Test fun firstStartSendsAndClears() {
        val r = SweepResume()
        assertEquals(SweepResume.Step(send = true, clear = true), r.step(true, true, a))
        assertEquals(SweepResume.Step(), r.step(true, true, a)) // nothing again while nothing changed
    }

    @Test fun linkDropShowsReconnectingAndResendsOnReturnWithoutClearing() {
        val r = SweepResume()
        r.step(true, true, a)
        assertEquals(SweepResume.Step(reconnecting = true), r.step(true, false, a))
        assertEquals(SweepResume.Step(reconnecting = true), r.step(true, false, a))
        val back = r.step(true, true, a)
        assertTrue("the sweep command is sent again", back.send)
        assertFalse("the picture is kept", back.clear)
        assertEquals(SweepResume.Step(), r.step(true, true, a))
    }

    @Test fun stopWhileDownDoesNotResendLater() {
        val r = SweepResume()
        r.step(true, true, a)
        r.step(true, false, a)
        assertTrue(r.step(false, false, a).stop)
        assertEquals(SweepResume.Step(stop = true), r.step(false, true, a)) // only a stop, never a start
    }

    @Test fun newRangeClearsAndNewRunClears() {
        val r = SweepResume()
        r.step(true, true, a)
        assertEquals(SweepResume.Step(send = true, clear = true), r.step(true, true, other))
        r.step(false, true, other)
        assertEquals(SweepResume.Step(send = true, clear = true), r.step(true, true, other))
    }

    @Test fun startWhileLinkIsDownSendsWhenItComes() {
        val r = SweepResume()
        assertEquals(SweepResume.Step(reconnecting = true), r.step(true, false, a))
        assertEquals(SweepResume.Step(send = true, clear = true), r.step(true, true, a))
    }
}
