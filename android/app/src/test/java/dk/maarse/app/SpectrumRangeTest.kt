package dk.maarse.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The range rules and sweep times, the same numbers as maarse-core/src/spectrum.rs and the web client. */
class SpectrumRangeTest {
    private val lim = SpectrumRange.Limits(150_000, 960_000, 863_000, 928_000)
    private fun band(lo: Long, hi: Long) = SpectrumRange.band(lim, SpectrumRange.Range(lo, hi))

    @Test fun normalBandWhenNothingIsChosenOrKnown() {
        assertEquals(SpectrumRange.DEFAULT, SpectrumRange.band(lim, null))
        assertEquals(SpectrumRange.DEFAULT, SpectrumRange.band(null, SpectrumRange.Range(430_000, 440_000)))
    }

    @Test fun rangeStaysInsideTheRadio() {
        assertEquals(SpectrumRange.Range(150_000, 960_000), SpectrumRange.clamp(lim, 1, 2_000_000))
        assertEquals(SpectrumRange.Range(959_000, 960_000), SpectrumRange.clamp(lim, 970_000, 980_000))
        assertEquals(SpectrumRange.Range(434_000, 435_000), SpectrumRange.clamp(lim, 434_000, 434_000))
        assertEquals(SpectrumRange.Range(433_000, 434_000), SpectrumRange.clamp(lim, 500_000, 434_000, movedHi = true))
        val top = band(959_000, 960_000)
        assertTrue(top.startKhz + top.stepKhz * 63L <= 960_000)
    }

    @Test fun stepsAndWeakOutsideTheDesignBand() {
        assertEquals(SpectrumRange.Band(430_000, 157, 64), band(430_000, 440_000))
        assertTrue(SpectrumRange.outside(lim, band(430_000, 440_000)))
        assertFalse(SpectrumRange.outside(lim, SpectrumRange.DEFAULT))
        assertEquals(12_657, band(150_000, 960_000).stepKhz)
    }

    @Test fun sweepTimes() {
        assertEquals(107, SpectrumRange.estimateMs(lim, SpectrumRange.DEFAULT))
        assertEquals(515, SpectrumRange.estimateMs(lim, band(863_000, 928_000)))
        assertEquals(134, SpectrumRange.estimateMs(lim, band(430_000, 440_000)))
        assertEquals(526, SpectrumRange.estimateMs(lim, band(400_000, 470_000)))
        assertEquals(5049, SpectrumRange.estimateMs(lim, band(150_000, 960_000)))
    }

    @Test fun typedFrequencies() {
        assertEquals(433_920L, SpectrumRange.parseMhz("433,92"))
        assertEquals("869.525", SpectrumRange.mhz(869_525))
        assertEquals("400", SpectrumRange.mhz(400_000))
        assertNull(SpectrumRange.parseMhz("abc"))
    }

    @Test fun theRadioAnswer() {
        val f = Cmd.spectrumInfo()
        assertEquals(0x54, f[f.size - 1].toInt())
        val b = java.nio.ByteBuffer.allocate(17).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put(0xa8.toByte()).putInt(150_000).putInt(960_000).putInt(863_000).putInt(928_000)
        assertEquals(Ev.SpectrumInfo(150_000, 960_000, 863_000, 928_000), decodeEvent(b.array()))
    }
}
