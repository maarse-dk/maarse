package dk.maarse.app

import dk.maarse.app.ui.TokenValues
import dk.maarse.app.ui.Tokens
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every colour pair the design uses for text and icons passes WCAG AA, in the dark and the light theme. */
class ThemeContrastTest {
    /** (foreground, background, minimum) for text: 4.5:1. */
    private fun textPairs(t: TokenValues) = listOf(
        "text on bg" to (t.text to t.bg), "text on surface" to (t.text to t.surface), "text on surface2" to (t.text to t.surface2),
        "text on surface3" to (t.text to t.surface3),
        "textSub on bg" to (t.textSub to t.bg), "textSub on surface" to (t.textSub to t.surface), "textSub on surface2" to (t.textSub to t.surface2),
        "accent on bg" to (t.accent to t.bg), "accent on surface" to (t.accent to t.surface), "accent on surface2" to (t.accent to t.surface2),
        "onAccent on accent" to (t.onAccent to t.accent), "accent on accentContainer" to (t.accent to t.accentContainer),
        "text on accentContainer" to (t.text to t.accentContainer), "textSub on accentContainer" to (t.textSub to t.accentContainer),
        "ok on bg" to (t.ok to t.bg), "ok on surface" to (t.ok to t.surface),
        "warn on bg" to (t.warn to t.bg), "warn on surface" to (t.warn to t.surface),
        "bad on bg" to (t.bad to t.bg), "bad on surface" to (t.bad to t.surface),
        "text on warnContainer" to (t.text to t.warnContainer), "textSub on warnContainer" to (t.textSub to t.warnContainer),
        "text on badContainer" to (t.text to t.badContainer), "textSub on badContainer" to (t.textSub to t.badContainer),
        "meshcore on meshcoreContainer" to (t.meshcore to t.meshcoreContainer), "meshcore on surface" to (t.meshcore to t.surface),
    )

    private fun check(name: String, t: TokenValues) {
        for ((what, pair) in textPairs(t)) {
            val r = Tokens.contrast(pair.first, pair.second)
            assertTrue("$name: $what is %.2f:1, needs 4.5:1".format(r), r >= 4.5)
        }
    }

    @Test fun darkThemePassesAa() = check("dark", Tokens.DARK)
    @Test fun lightThemePassesAa() = check("light", Tokens.LIGHT)

    @Test fun contrastIsSymmetricAndBounded() {
        assertTrue(Math.abs(Tokens.contrast(0xFF000000, 0xFFFFFFFF) - 21.0) < 0.01)
        assertTrue(Math.abs(Tokens.contrast(0xFF5CC0A0, 0xFF0F1513) - Tokens.contrast(0xFF0F1513, 0xFF5CC0A0)) < 1e-9)
        assertTrue(Math.abs(Tokens.contrast(0xFF777777, 0xFF777777) - 1.0) < 1e-9)
    }
}
