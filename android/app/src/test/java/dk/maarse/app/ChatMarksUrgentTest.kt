package dk.maarse.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A muted chat must never hide an alarm or an emergency message (the person muting it cannot know one is coming). */
class ChatMarksUrgentTest {
    @Test fun alarmsAndEmergenciesAreUrgent() {
        assertTrue(ChatMarks.isUrgent("ALARM: no answer to Are you OK? since 10:00. Please check on me. My position is not known."))
        assertTrue(ChatMarks.isUrgent("ALARM: intet svar på Er du okay? siden 10:00."))
        assertTrue(ChatMarks.isUrgent("EMERGENCY! My position: 56.1, 10.2"))
        assertTrue(ChatMarks.isUrgent("NØD! Min position kendes ikke."))
        assertTrue(ChatMarks.isUrgent("  emergency! lower case after spaces"))
    }

    @Test fun ordinaryMessagesAreNot() {
        assertFalse(ChatMarks.isUrgent("hej"))
        assertFalse(ChatMarks.isUrgent("Husk alarm: kl. 8"))
        assertFalse(ChatMarks.isUrgent(""))
    }
}
