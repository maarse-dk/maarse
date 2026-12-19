package dk.maarse.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneTonesTest {
    private fun le32(b: ByteArray, o: Int) = (b[o].toInt() and 255) or ((b[o + 1].toInt() and 255) shl 8) or ((b[o + 2].toInt() and 255) shl 16) or ((b[o + 3].toInt() and 255) shl 24)

    @Test fun aToneBecomesAValidWavFile() {
        val notes = listOf(ToneRules.Note(84, 160), ToneRules.Note(0, 160), ToneRules.Note(91, 320))
        val b = PhoneTones.wav(notes, rate = 8000)
        assertEquals("RIFF", String(b, 0, 4))
        assertEquals("WAVE", String(b, 8, 4))
        assertEquals(8000, le32(b, 24))
        // 640 ms of 16-bit mono at 8000 Hz.
        val data = 640 * 8000 / 1000 * 2
        assertEquals(data, le32(b, 40))
        assertEquals(44 + data, b.size)
        assertEquals(b.size - 8, le32(b, 4))
    }

    @Test fun aPauseIsSilentAndANoteIsNot() {
        val b = PhoneTones.wav(listOf(ToneRules.Note(0, 100), ToneRules.Note(84, 100)), rate = 8000)
        val samples = (44 until b.size step 2).map { (b[it].toInt() and 255) or (b[it + 1].toInt() shl 8) }
        assertTrue(samples.take(800).all { it == 0 })
        assertTrue(samples.drop(800).any { it != 0 })
    }

    /** The built-in tones in res/raw are the notes in Sounds.BUILTIN; MAARSE_WRITE_TONES=1 writes them anew. */
    @Test fun builtInToneFilesMatchTheirNotes() {
        assertEquals(5, Sounds.BUILTIN.size)
        for (t in Sounds.BUILTIN) {
            val f = java.io.File("src/main/res/raw/tone_${t.id}.wav")
            val want = PhoneTones.wav(t.notes)
            if (System.getenv("MAARSE_WRITE_TONES") == "1") f.writeBytes(want)
            assertTrue("tone_${t.id}.wav differs from its notes", f.exists() && f.readBytes().contentEquals(want))
        }
    }
}
