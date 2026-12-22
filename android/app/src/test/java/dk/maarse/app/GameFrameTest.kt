package dk.maarse.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dk.maarse.app.ui.GameContent
import dk.maarse.app.ui.LocalWindowOverlap
import dk.maarse.app.ui.WindowOverlap
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The real game screen ([GameContent], the composable inside GameDialog's window) with a Tilewords game, in the windows and
 * with the system bars that broke it: it must (1) never put the tiles or the buttons under the navigation bar, (2) give the
 * board all the height that is left, (3) keep the header where it is when a finger drags on the board, and (4) zoom with a pinch.
 * The bars are injected as [WindowOverlap] (the same input the real window measures from the activity).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1000dp-h1000dp-mdpi", application = android.app.Application::class)
@OptIn(ExperimentalTestApi::class)
class GameFrameTest {
    private val windows = listOf(
        "360x640" to (360 to 640), "360x780" to (360 to 780), "412x915" to (412 to 915), "700x780" to (700 to 780), "640x360" to (640 to 360),
    )
    private val fonts = listOf(1.0f, 1.3f, 2.0f)
    private val navs = listOf("three-button" to 48, "gesture" to 24)

    private fun board(): JSONObject = JSONObject().apply {
        put("size", 13)
        put("premium", ".".repeat(169).replaceRange(0, 1, "T").replaceRange(84, 85, "D"))
        put("values", JSONObject().apply { for (c in 'A'..'Z') put(c.toString(), 1) })
        put("rack", JSONArray(listOf("A", "B", "C", "D", "E", "F", "G")))
        put("cells", JSONArray(List(169) { if (it == 84) "H" else "" }))
        put("bag", JSONArray(listOf(60, 40)))
        put("can_swap", true)
        put("score", JSONArray(listOf(12, 30)))
        put("valid", false)
    }

    private fun game() = Game("peer1", "g1", "words", "Tilewords", "rules", "your_turn", true, false, false, false, null, board())

    private class Seen(var win: Rect = Rect.Zero, var limit: Float = 0f)

    private fun render(w: Int, h: Int, font: Float, nav: Int, injected: Int = nav, body: androidx.compose.ui.test.ComposeUiTest.(Seen) -> Unit) = runComposeUiTest {
        // The game screen names the opponent through Node.label, which needs the node's preferences.
        Node::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(null, Prefs(org.robolectric.RuntimeEnvironment.getApplication()))
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, font), LocalWindowOverlap provides WindowOverlap(0, 24, 0, injected)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(Modifier.requiredSize(w.dp, h.dp).testTag("win")) { GameContent(game(), null, {}, { _, _ -> }, {}, {}, {}, {}, {}) }
                }
            }
        }
        waitForIdle()
        val win = onNodeWithTag("win").fetchSemanticsNode().boundsInRoot
        body(Seen(win, win.bottom - nav))
    }

    private fun androidx.compose.ui.test.ComposeUiTest.bounds(text: String): Rect {
        val n = onNode(hasText(text)); runCatching { n.performScrollTo() }; waitForIdle()
        return onNode(hasText(text)).fetchSemanticsNode().boundsInRoot
    }

    @Test fun theDockNeverEndsUnderTheNavigationBar() {
        for ((wl, size) in windows) for (f in fonts) for ((nl, nav) in navs) {
            val label = "Tilewords at $wl font $f $nl $nav dp"
            render(size.first, size.second, f, nav) { seen ->
                for (button in listOf("Swap", "Pass", "Shuffle")) {
                    val b = bounds(button)
                    assertTrue("$label: '$button' ($b) reaches under the navigation bar (limit ${seen.limit})", b.bottom <= seen.limit + 0.5f)
                    assertTrue("$label: '$button' ($b) is above the window or under the status bar", b.top >= seen.win.top + 24f - 0.5f)
                    assertTrue("$label: '$button' is smaller than 48 dp: ${b.height} high", b.height >= 47.5f)
                }
            }
        }
    }

    @Test fun theDockIsPinnedAtTheBottomAndTheBoardTakesTheRestWhenTheWindowIsBigEnough() {
        for ((wl, size) in windows) for ((nl, nav) in navs) {
            // Landscape and the largest font legitimately fall back to scrolling; the others must be pinned.
            if (size.second < 500) continue
            render(size.first, size.second, 1.0f, nav) { seen ->
                val label = "Tilewords at $wl $nl"
                val buttons = onNode(hasText("Swap")).fetchSemanticsNode().boundsInRoot
                assertTrue("$label: the buttons ($buttons) are not pinned to the bottom of the usable area (limit ${seen.limit})", buttons.bottom >= seen.limit - 24f && buttons.bottom <= seen.limit + 0.5f)
                val boardRect = onNode(hasContentDescription("Tilewords board")).fetchSemanticsNode().boundsInRoot
                val rack = onNode(hasContentDescription("Your tiles")).fetchSemanticsNode().boundsInRoot
                // Between the board and the tiles there is only the note line(s) and the hint, never a gap of empty card.
                assertTrue("$label: $boardRect ends ${rack.top - boardRect.bottom} dp above the tiles", rack.top - boardRect.bottom < 100f)
                val header = onNode(hasText("vs")).fetchSemanticsNode().boundsInRoot
                assertTrue("$label: the board ($boardRect) must start below the players ($header)", boardRect.top >= header.bottom - 0.5f)
                assertTrue("$label: the board is only ${boardRect.height} dp high", boardRect.height >= 180f)
            }
        }
    }

    @Test fun draggingOnTheBoardNeverMovesTheHeaderOrTheDock() {
        for ((wl, size) in windows) for (f in listOf(1.0f, 2.0f)) {
            render(size.first, size.second, f, 48) { seen ->
                val label = "Tilewords at $wl font $f"
                val headerBefore = onNode(hasText("vs")).fetchSemanticsNode().boundsInRoot
                val dockBefore = onNode(hasText("Swap")).fetchSemanticsNode().boundsInRoot
                onNode(hasContentDescription("Tilewords board")).performTouchInput { swipe(Offset(width / 2f, height * 0.85f), Offset(width / 2f, height * 0.15f), durationMillis = 300) }
                waitForIdle()
                assertEquals("$label: the header moved while dragging on the board", headerBefore, onNode(hasText("vs")).fetchSemanticsNode().boundsInRoot)
                assertEquals("$label: the dock moved while dragging on the board", dockBefore, onNode(hasText("Swap")).fetchSemanticsNode().boundsInRoot)
            }
        }
    }

    @Test fun aPinchOnTheBoardZoomsItAndDoesNotMoveThePage() {
        render(360, 780, 1.0f, 48) { seen ->
            val headerBefore = onNode(hasText("vs")).fetchSemanticsNode().boundsInRoot
            val before = onNode(hasContentDescription("Tilewords board")).fetchSemanticsNode().boundsInRoot
            onNode(hasContentDescription("Tilewords board")).performTouchInput {
                val c = center
                pinch(Offset(c.x - 15f, c.y - 15f), Offset(c.x - 90f, c.y - 90f), Offset(c.x + 15f, c.y + 15f), Offset(c.x + 90f, c.y + 90f), durationMillis = 400)
            }
            waitForIdle()
            assertEquals("the header moved during the pinch", headerBefore, onNode(hasText("vs")).fetchSemanticsNode().boundsInRoot)
            assertEquals("the viewport changed size during the pinch", before, onNode(hasContentDescription("Tilewords board")).fetchSemanticsNode().boundsInRoot)
        }
    }

    // ---- a game that is over without a count ----

    /** After "Give up" the shared rules never count the tiles: the view says `"left": null`, and the screen must still open. */
    @Test fun aGivenUpTilewordsGameOpensWithoutCrashing() {
        val given = game().copy(status = "lost", yourTurn = false, finished = true, gaveUp = true, board = board().apply {
            put("left", JSONObject.NULL)
            put("last", JSONObject.NULL)
        })
        runComposeUiTest {
            Node::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(null, Prefs(org.robolectric.RuntimeEnvironment.getApplication()))
            setContent { GameContent(given, null, {}, { _, _ -> }, {}, {}, {}, {}, {}) }
            waitForIdle()
            onNode(hasText("Play again")).assertExists()
            onNode(hasText("Tiles left over", substring = true)).assertDoesNotExist()
        }
    }

    /** games_given_up.json: what the shared rules really answered both players after a "Give up" in each of the five games. */
    @Test fun everyGivenUpGameOpensForBothPlayers() {
        val all = JSONArray(javaClass.classLoader!!.getResource("games_given_up.json")!!.readText())
        val views = (0 until all.length()).map { all.getJSONObject(it) }
        val games = GameReply.parse(JSONObject().put("ok", true).put("games", JSONArray(views.map { it.getJSONObject("view") })).toString()).games!!
        assertEquals(setOf("four", "rps", "chess", "backgammon", "words"), games.map { it.game }.toSet())
        games.forEachIndexed { i, g ->
            val label = "${g.game}, ${views[i].getString("side")}"
            assertTrue("$label: the fixture is not a given-up game", g.finished && g.gaveUp)
            val failure = runCatching {
                runComposeUiTest {
                    Node::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(null, Prefs(org.robolectric.RuntimeEnvironment.getApplication()))
                    setContent { GameContent(g, null, {}, { _, _ -> }, {}, {}, {}, {}, {}) }
                    waitForIdle()
                    onNode(hasText("Play again")).assertExists()
                }
            }.exceptionOrNull()
            assertEquals("$label does not open", null, failure)
        }
    }

    // ---- negative control: the check must be able to fail, or a green run proves nothing ----

    @Test fun controlAWindowThatIgnoresTheNavigationBarIsCaught() {
        val failed = runCatching {
            // The content is told there is no bar while the window really has a 48 dp one.
            render(360, 780, 1.0f, nav = 48, injected = 0) { seen ->
                val b = bounds("Swap")
                assertTrue("buttons ($b) reach under the bar (limit ${seen.limit})", b.bottom <= seen.limit + 0.5f)
            }
        }.isFailure
        assertTrue("a game screen that does not know about the navigation bar must fail the check", failed)
    }
}
