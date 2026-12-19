package dk.maarse.app

import dk.maarse.app.ui.ChatFilter
import dk.maarse.app.ui.ChannelStep
import dk.maarse.app.ui.GuideId
import dk.maarse.app.ui.GuideSteps
import dk.maarse.app.ui.MePage
import dk.maarse.app.ui.Screen
import dk.maarse.app.ui.Tab
import dk.maarse.app.ui.channelGuideSteps
import dk.maarse.app.ui.decodeScreen
import dk.maarse.app.ui.encodeScreen
import dk.maarse.app.ui.passes
import dk.maarse.app.ui.Category
import dk.maarse.app.ui.category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The new navigation of stage 2: tabs, screens kept across a restart, the Chats filters and guide steps. */
class NavTest {
    @Test fun theFourTabsAreChatsMapExploreYou() {
        assertEquals(listOf("Chats", "Map", "Explore", "You"), Tab.entries.map { it.title })
    }

    @Test fun screensSurviveEncodeAndDecode() {
        val screens = listOf(
            Screen.ChatSearch, Screen.Chat("dm:0123456789abcdef0123456789abcdef"), Screen.Chat("ch:a;b\nc"),
            Screen.Contact("0123456789abcdef0123456789abcdef"), Screen.Flow(GuideId.CHANNEL),
            Screen.McNodes(null), Screen.McNodes("ab" .repeat(32)),
            Screen.Page(MePage.SENSORS), Screen.Page(MePage.REPEATERS), Screen.Sensor("node 1"), Screen.SensorRule(3),
            Screen.SensorOutputs("node 1"), Screen.SensorOwners("a;b c"), Screen.SensorAlarms("node 1"),
        )
        for (s in screens) assertEquals(s, decodeScreen(encodeScreen(s)))
    }

    @Test fun unknownSavedScreensAreDropped() {
        assertNull(decodeScreen("newchat"))
        assertNull(decodeScreen("page:CONTACTS"))
        assertNull(decodeScreen("flow:NO_SUCH_GUIDE"))
    }

    @Test fun chatFiltersSortConversations() {
        assertTrue(passes("dm:abc", 0, ChatFilter.ALL))
        assertTrue(passes("dm:abc", 0, ChatFilter.DIRECT))
        assertFalse(passes("dm:abc", 0, ChatFilter.CHANNELS))
        assertTrue(passes("ch:abc", 0, ChatFilter.CHANNELS))
        assertFalse(passes("ch:abc", 0, ChatFilter.DIRECT))
        assertTrue(passes("mc:direct:ff", 0, ChatFilter.DIRECT))
        assertTrue(passes("mc:public:", 0, ChatFilter.CHANNELS))
        assertTrue(passes("mc:channel:hike", 0, ChatFilter.CHANNELS))
        assertFalse(passes("ch:abc", 0, ChatFilter.UNREAD))
        assertTrue(passes("ch:abc", 2, ChatFilter.UNREAD))
    }

    @Test fun guideStepsSkipWhatDoesNotApply() {
        val skipped = setOf("wifi")
        val g = GuideSteps(listOf("kind", "moves", "wifi", "name", "done")) { it !in skipped }
        assertEquals(listOf("kind", "moves", "name", "done"), g.shown())
        assertEquals("name", g.next("moves"))
        assertEquals("moves", g.back("name"))
        assertNull(g.back("kind"))
        assertNull(g.next("done"))
        assertEquals(3 to 4, g.position("name"))
    }

    @Test fun channelGuideHasThreeSteps() {
        val g = channelGuideSteps()
        assertEquals(ChannelStep.entries, g.shown())
        assertEquals(ChannelStep.DETAILS, g.next(ChannelStep.KIND))
        assertEquals(1 to 3, g.position(ChannelStep.KIND))
    }

    @Test fun everyYouPageSurvivesEncodeAndDecode() {
        for (p in MePage.entries) assertEquals(Screen.Page(p), decodeScreen(encodeScreen(Screen.Page(p))))
    }

    @Test fun youPagesHaveTheMockupColourFamilies() {
        assertEquals(Category.RADIO, MePage.RADIOHOME.category())
        assertEquals(Category.NETWORK, MePage.NETHOME.category())
        assertEquals(Category.TOOLS, MePage.EXPERIMENTAL.category())
        assertEquals(Category.SAFETY, MePage.X_EMERGENCY.category())
        assertEquals(Category.ACCOUNT, MePage.NODE.category())
        assertEquals(Category.APP, MePage.HELP.category())
    }
}
