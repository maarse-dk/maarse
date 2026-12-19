package dk.maarse.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Claiming a sensor board over USB: finding the person's own slot, the first free slot, and a full board. */
class SensorClaimTest {
    private val me = "0123456789abcdef0123456789abcdef"
    private val other = "ffeeddccbbaa99887766554433221100"

    private fun record(slot: Int, person: String): ByteArray {
        val r = ByteArray(SensorClaim.RECORD)
        r[0] = slot.toByte()
        for (i in 0 until 16) r[1 + i] = person.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        return r
    }

    @Test fun findsMyOwnSlot() {
        val list = record(0, other) + record(2, me)
        assertEquals(SensorClaim.Plan.Already(2), SensorClaim.plan(list, me))
        assertEquals(SensorClaim.Plan.Already(2), SensorClaim.plan(list, me.uppercase()))
    }

    @Test fun takesTheFirstFreeSlot() {
        val list = record(0, other) + record(2, other)
        assertEquals(SensorClaim.Plan.Add(1), SensorClaim.plan(list, me))
    }

    @Test fun refusesWhenAllFourAreTaken() {
        val list = (0..3).map { record(it, other) }.reduce { a, b -> a + b }
        assertEquals(SensorClaim.Plan.Full, SensorClaim.plan(list, me))
    }

    @Test fun anEmptyListGivesSlotZero() {
        assertEquals(SensorClaim.Plan.Add(0), SensorClaim.plan(ByteArray(0), me))
    }

    @Test fun aHalfRecordIsIgnored() {
        assertEquals(SensorClaim.Plan.Add(0), SensorClaim.plan(record(0, other).copyOf(10), me))
    }

    @Test fun aSmallSetupIsOnePiece() {
        val p = SensorClaim.pieces(ByteArray(10) { it.toByte() })
        assertEquals(1, p.size)
        assertTrue(p[0].last)
        assertEquals(listOf<Byte>(0, 0, 10, 0), p[0].payload.take(4))
        assertEquals(14, p[0].payload.size)
    }

    @Test fun aLargerSetupIsCutIn180BytePieces() {
        val bytes = ByteArray(400) { it.toByte() }
        val p = SensorClaim.pieces(bytes)
        assertEquals(3, p.size)
        assertEquals(listOf(false, false, true), p.map { it.last })
        assertEquals(listOf(184, 184, 44), p.map { it.payload.size })
        // Second piece: offset 180 = 0x00b4, total 400 = 0x0190.
        assertEquals(listOf<Byte>(0xb4.toByte(), 0, 0x90.toByte(), 1), p[1].payload.take(4))
        assertEquals(bytes.toList(), p.flatMap { it.payload.drop(4) })
    }

    @Test fun anExactMultipleEndsOnTheLastFullPiece() {
        val p = SensorClaim.pieces(ByteArray(360))
        assertEquals(2, p.size)
        assertEquals(listOf(false, true), p.map { it.last })
    }

    @Test fun nothingToSendMakesNoPieces() {
        assertTrue(SensorClaim.pieces(ByteArray(0)).isEmpty())
    }

    @Test fun hexBecomesBytes() {
        assertEquals(listOf<Byte>(0, 1, 0xab.toByte(), 0xff.toByte()), SensorClaim.fromHex("0001abFF").toList())
    }

    @Test fun readsErrorAndChecksumFromTheStatus() {
        val s = SensorClaim.status(byteArrayOf(0, 1, 5, 0, 0x34, 0x12, 0, 0, 0, 0, 1, 0, 0))!!
        assertEquals(0, s.error)
        assertEquals(0x1234, s.crc)
        assertEquals(5, SensorClaim.status(byteArrayOf(5, 0, 0, 0, 0, 0))!!.error)
    }

    @Test fun aShortStatusIsNotAStatus() {
        assertEquals(null, SensorClaim.status(ByteArray(3)))
    }

    @Test fun theBoardMustAnswerWithAnOwner() {
        assertTrue(SensorClaim.accepted(record(1, me)))
        assertFalse(SensorClaim.accepted(ByteArray(5)))
    }
}
