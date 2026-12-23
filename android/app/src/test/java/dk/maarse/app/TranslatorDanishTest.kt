package dk.maarse.app

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

/** Texts that are put together while the app runs, translated with the real Danish file. */
class TranslatorDanishTest {
    private val danish: Translator by lazy {
        val texts = JSONObject(File("../../i18n/da.json").readText()).getJSONObject("texts")
        Translator(texts.keys().asSequence().associateWith { texts.getString(it) })
    }

    private val english = Regex("""\b(the|is|are|not|to|and|your|you|until|this)\b""")

    private fun inDanish(shown: String) {
        val out = danish.translate(shown)
        assertFalse("still English: $out", english.containsMatchIn(out))
    }

    @Test fun largePictureWithoutInternet() = inDanish(
        "The recipient is not reachable over the internet right now. Files over 8 KB are not sent over LoRa, " +
            "so this one (545 KB) waits until there is an internet route.\n\nCompress the picture to 8 KB and send it over LoRa now?",
    )

    @Test fun largeFileWithoutInternet() = inDanish(
        "The recipient is not reachable over the internet right now. Files over 8 KB are not sent over LoRa, " +
            "so this one (545 KB) waits until there is an internet route.\n\nOnly pictures can be compressed.",
    )

    @Test fun offlineWithAndWithoutRadio() {
        inDanish("No internet. Messages wait and go out when you are back online.")
        inDanish("No internet and no radio. Messages wait and go out when you are back online.")
    }

    @Test fun reportsOfTheSensorAndRole() {
        inDanish("The sensor refused it: busy")
        inDanish("right now a relay (no repeater near, or a neighbor needs it)")
    }
}
