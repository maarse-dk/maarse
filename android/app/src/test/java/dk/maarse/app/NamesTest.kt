package dk.maarse.app

import dk.maarse.app.ui.NodeKind
import dk.maarse.app.ui.avatarTitle
import dk.maarse.app.ui.friendlyName
import dk.maarse.app.ui.isUnnamed
import dk.maarse.app.ui.listName
import dk.maarse.app.ui.mcName
import dk.maarse.app.ui.unnamedName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NamesTest {
    @Test fun anAddressIsShownAsWhatItIsAndACode() {
        assertEquals("Unnamed radio · 4e41", friendlyName("4e41aa00"))
        assertEquals("Unnamed repeater · 4e41", friendlyName(unnamedName(NodeKind.REPEATER, "4e41")))
        assertEquals("?", avatarTitle("Unnamed person · 4e41"))
    }

    @Test fun aListRowSplitsOffTheCode() {
        assertEquals("Unnamed repeater" to "4e41", listName("Unnamed repeater · 4e41"))
        val (title, code) = listName("~Skovby")
        assertEquals("~Skovby", title)
        assertNull(code)
    }

    @Test fun aNameOrNicknameIsKept() {
        assertFalse(isUnnamed("Grandma"))
        assertEquals("Grandma", friendlyName("Grandma"))
        assertEquals("Hill", mcName("Hill", "ab".repeat(32), 2))
        assertTrue(isUnnamed(mcName("", "ab".repeat(32), 2)))
        assertEquals("Unnamed repeater · abab", mcName("", "ab".repeat(32), 2))
    }
}
