package dk.maarse.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class AccountNameTest {
    private val pc = "11".repeat(16)
    private val phone = "22".repeat(16)

    private fun frame(version: Long, flags: Int, account: String, vararg devices: Pair<String, String>): ByteArray {
        val b = ByteArrayOutputStream()
        fun text(s: String) { val t = s.toByteArray(); b.write(t.size); b.write(t) }
        b.write(0xc8)
        for (i in 0 until 4) b.write((version shr (8 * i)).toInt() and 0xff)
        b.write(flags)
        text(account)
        b.write(devices.size)
        for ((a, n) in devices) { b.write(a.unhex()); text(n) }
        return b.toByteArray()
    }

    private fun names(version: Long, ask: Boolean, account: String = "") =
        Ev.Names(version, ask, account, listOf(phone to "Måarse Turtle", pc to "FullTurtlePC"))

    @Test fun theNamesEventIsRead() {
        val ev = decodeEvent(frame(0xfedcba98, 1, "Må:rse", pc to "FullTurtlePC", phone to "")) as Ev.Names
        assertEquals(Ev.Names(0xfedcba98, true, "Må:rse", listOf(pc to "FullTurtlePC", phone to "")), ev)
        assertEquals(Ev.Names(0, false, "", emptyList()), decodeEvent(frame(0, 0, "")))
    }

    @Test fun aCutNamesEventIsUnknown() {
        val full = frame(7, 0, "Ann", pc to "Computer")
        for (n in 1 until full.size) assertTrue("$n bytes", decodeEvent(full.copyOf(n)) is Ev.Unknown)
    }

    @Test fun aNameIsAtMost24BytesAndNoLetterIsCutInTwo() {
        assertEquals("a".repeat(24), AccountName.fit("a".repeat(30)))
        assertEquals("å".repeat(12), AccountName.fit("å".repeat(13)))
        assertEquals("a".repeat(23), AccountName.fit("a".repeat(23) + "å"))
        assertEquals("a".repeat(22) + "å", AccountName.fit("a".repeat(22) + "åb"))
        assertEquals("a".repeat(21), AccountName.fit("a".repeat(21) + "😀"))
        assertEquals("Måarse Turtle", AccountName.fit("Måarse Turtle"))
    }

    @Test fun noMeshcoreNameAtVersionZero() {
        assertNull(AccountName.meshcoreOp(null))
        assertNull(AccountName.meshcoreOp(names(0, true, "Ann")))
        assertNull(AccountName.meshcoreOp(names(5, false, "")))
        assertEquals("set-name:416e6e:1700000000", AccountName.meshcoreOp(names(1_700_000_000, false, "Ann")))
    }

    @Test fun theQuestionSuggestsTheMainDeviceAndGoesAwayWhenAnswered() {
        val q = AccountName.question(names(0, true), PersonState.MEMBER, Mode.PHONE, pc)!!
        assertEquals("FullTurtlePC", q.suggestion)
        assertEquals(listOf("Måarse Turtle"), q.others)
        assertTrue(q.differ)
        // The name was chosen (here or on another device): the host no longer asks.
        assertNull(AccountName.question(names(9, false, "Ann"), PersonState.MEMBER, Mode.PHONE, pc))
    }

    @Test fun oneDeviceGetsTheOtherText() {
        val one = Ev.Names(0, true, "", listOf(phone to "Pixel"))
        val q = AccountName.question(one, PersonState.MEMBER, Mode.SERVER, phone)!!
        assertEquals("Pixel", q.suggestion)
        assertEquals(emptyList<String>(), q.others)
        assertEquals(false, q.differ)
    }

    @Test fun noQuestionWithoutAnAccountOrWithARadioAsTheNode() {
        assertNull(AccountName.question(null, PersonState.MEMBER, Mode.PHONE, pc))
        assertNull(AccountName.question(names(0, true), PersonState.NONE, Mode.PHONE, pc))
        assertNull(AccountName.question(names(0, true), PersonState.MEMBER, Mode.BLE, pc))
    }

    @Test fun anOwnDeviceIsMentionedByTheAccountName() {
        val n = Ev.Names(5, false, "Ann", listOf("aa" to "FullTurtlePC"))
        assertEquals("Ann", AccountName.mentionName(n, "aa", null) { "FullTurtlePC" })
        assertEquals("", AccountName.mentionName(Ev.Names(0, false, "", n.devices), "aa", null) { "FullTurtlePC" })
        assertEquals("Bo", AccountName.mentionName(n, "bb", "Bo") { "x" })
        assertEquals("x", AccountName.mentionName(n, "bb", null) { "x" })
    }

    @Test fun aDeviceNameAsksForTheAccountNameFirst() {
        val n = Ev.Names(0, false, "", listOf("aa" to "Phone"))
        assertNull(AccountName.question(n, PersonState.MEMBER, Mode.PHONE, "aa"))
        assertEquals("Phone", AccountName.question(n, PersonState.MEMBER, Mode.PHONE, "aa", force = true)?.suggestion)
        assertNull(AccountName.question(Ev.Names(5, false, "Ann", n.devices), PersonState.MEMBER, Mode.PHONE, "aa", force = true))
    }
}
