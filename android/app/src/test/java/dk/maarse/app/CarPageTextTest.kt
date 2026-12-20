package dk.maarse.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPageTextTest {
    private val page = """
        @title Harbour
        @bg #123
        # Welcome
        Some **bold** text with a [link](/news) and {red:colour}.
        - first
        - second
        ![A boat](_img/boat)
        | Place | Open | Fee |
        |---|---|---|
        | Pier | 8-16 | 10 |
        | Dock | 24h | |
    """.trimIndent()

    @Test
    fun markupPicturesAndTablesBecomeReadableText() {
        val t = CarPageText.plain(page)
        assertTrue(t.contains("Welcome"))
        assertTrue(t.contains("Some bold text with a link and colour."))
        assertTrue(t.contains("• first"))
        assertTrue(t.contains("[picture: A boat]"))
        assertTrue(t.contains("Pier: Open 8-16, Fee 10"))
        assertTrue(t.contains("Dock: Open 24h"))
        assertFalse(t.contains("@bg"))
        assertFalse(t.contains("**"))
    }

    @Test
    fun longTextIsCutAndSaysSo() {
        val text = (1..200).joinToString(" ") { "word$it" }
        val p = CarPageText.pages(text, size = 100, max = 3)
        assertEquals(3, p.size)
        assertTrue(p.last().endsWith("…"))
        assertTrue(p.all { it.length <= 104 })
    }

    @Test
    fun shortTextIsOneScreenWithoutMarker() {
        assertEquals(listOf("Hello"), CarPageText.pages("Hello"))
    }
}
