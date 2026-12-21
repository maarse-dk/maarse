package dk.maarse.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.center
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dk.maarse.app.ui.ZoomBox
import dk.maarse.app.ui.holdDrags
import androidx.compose.ui.test.click
import dk.maarse.app.ui.ZoomState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The board viewport inside the same kind of parent the game screen uses (a body that scrolls vertically): a drag on the
 * board must pan the board and never scroll the body, and a pinch must zoom. Runs on the JVM with real pointer input.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1000dp-h1000dp-mdpi", application = android.app.Application::class)
@OptIn(ExperimentalTestApi::class)
class BoardGestureTest {
    private class Rig { lateinit var zoom: ZoomState; val scroll = androidx.compose.foundation.ScrollState(0); var taps = 0 }

    /** A parent that scrolls (content taller than the window) with a board of clickable squares in it, as in the game. */
    private fun rig(startZoom: Float = 2f, body: ComposeUiTest.(SemanticsNodeInteraction, Rig) -> Unit) = runComposeUiTest {
        val rig = Rig()
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.requiredSize(360.dp, 640.dp)) {
                    Column(Modifier.fillMaxSize().verticalScroll(rig.scroll)) {
                        Box(Modifier.fillMaxWidth().height(80.dp).background(Color.Gray))
                        val z = remember { ZoomState().also { rig.zoom = it } }
                        ZoomBox(Modifier.fillMaxWidth().height(360.dp).testTag("board"), z) {
                            Column(Modifier.fillMaxSize()) {
                                repeat(13) { r ->
                                    Row(Modifier.fillMaxWidth().weight(1f)) {
                                        repeat(13) { c -> Box(Modifier.weight(1f).fillMaxSize().clickable { rig.taps++ }.background(if ((r + c) % 2 == 0) Color.White else Color.LightGray)) }
                                    }
                                }
                            }
                        }
                        Box(Modifier.fillMaxWidth().height(900.dp).background(Color.DarkGray))
                    }
                }
            }
        }
        waitForIdle()
        runOnUiThread { rig.zoom.jump(startZoom, Offset(-100f, -100f)) }
        waitForIdle()
        body(onNodeWithTag("board"), rig)
    }

    @Test fun aVerticalDragOnTheBoardPansItAndDoesNotScrollTheBody() = rig { board, rig ->
        val before = rig.zoom.pan
        board.performTouchInput { swipe(Offset(width / 2f, height * 0.7f), Offset(width / 2f, height * 0.3f), durationMillis = 300) }
        assertEquals("the body scrolled while dragging on the board", 0, rig.scroll.value)
        assertTrue("the board did not pan (${rig.zoom.pan} vs $before)", rig.zoom.pan != before)
    }

    @Test fun aDiagonalDragOnTheBoardDoesNotScrollTheBody() = rig { board, rig ->
        board.performTouchInput { swipe(Offset(width * 0.7f, height * 0.7f), Offset(width * 0.3f, height * 0.2f), durationMillis = 300) }
        assertEquals("the body scrolled while dragging on the board", 0, rig.scroll.value)
    }

    @Test fun aDragOnTheBoardAtFitStillDoesNotScrollTheBody() = rig(startZoom = 1f) { board, rig ->
        board.performTouchInput { swipe(Offset(width / 2f, height * 0.8f), Offset(width / 2f, height * 0.2f), durationMillis = 300) }
        assertEquals("the body scrolled while dragging on a board at fit", 0, rig.scroll.value)
    }

    @Test fun aPinchOnTheBoardZoomsIt() = rig(startZoom = 1f) { board, rig ->
        val z0 = rig.zoom.zoom
        board.performTouchInput {
            val c = center
            pinch(Offset(c.x - 20f, c.y), Offset(c.x - 100f, c.y), Offset(c.x + 20f, c.y), Offset(c.x + 100f, c.y), durationMillis = 400)
        }
        assertEquals("the body scrolled during the pinch", 0, rig.scroll.value)
        assertTrue("pinch out did not zoom in (${z0} -> ${rig.zoom.zoom})", rig.zoom.zoom > z0 + 0.3f)
    }

    @Test fun aVerticalPinchOnTheBoardZoomsItToo() = rig(startZoom = 1f) { board, rig ->
        val z0 = rig.zoom.zoom
        board.performTouchInput {
            val c = center
            pinch(Offset(c.x, c.y - 20f), Offset(c.x, c.y - 100f), Offset(c.x, c.y + 20f), Offset(c.x, c.y + 100f), durationMillis = 400)
        }
        assertEquals("the body scrolled during the pinch", 0, rig.scroll.value)
        assertTrue("vertical pinch out did not zoom in (${z0} -> ${rig.zoom.zoom})", rig.zoom.zoom > z0 + 0.3f)
    }

    @Test fun aPinchInZoomsOut() = rig(startZoom = 3f) { board, rig ->
        val z0 = rig.zoom.zoom
        board.performTouchInput {
            val c = center
            pinch(Offset(c.x - 120f, c.y), Offset(c.x - 30f, c.y), Offset(c.x + 120f, c.y), Offset(c.x + 30f, c.y), durationMillis = 400)
        }
        assertTrue("pinch in did not zoom out (${z0} -> ${rig.zoom.zoom})", rig.zoom.zoom < z0 - 0.3f)
    }

    @Test fun aDoubleTapStillTogglesTheZoom() = rig(startZoom = 1f) { board, rig ->
        board.performTouchInput { doubleClick(Offset(width * 0.5f, height * 0.5f)) }
        mainClock.advanceTimeBy(800); waitForIdle()
        assertTrue("double tap did not zoom in (${rig.zoom.zoom})", rig.zoom.zoom > 1.5f)
    }


    // ---- boards that do not zoom (chess, four in a row, backgammon): holdDrags keeps a drag on the board from scrolling the page ----

    private fun holdRig(held: Boolean, body: ComposeUiTest.(Rig) -> Unit) = runComposeUiTest {
        val rig = Rig()
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.requiredSize(360.dp, 640.dp)) {
                    Column(Modifier.fillMaxSize().verticalScroll(rig.scroll)) {
                        Box(Modifier.fillMaxWidth().height(80.dp).background(Color.Gray).testTag("outside"))
                        Box(Modifier.fillMaxWidth().height(360.dp).testTag("board").then(if (held) Modifier.holdDrags() else Modifier).clickable { rig.taps++ }.background(Color.White))
                        Box(Modifier.fillMaxWidth().height(900.dp).background(Color.DarkGray))
                    }
                }
            }
        }
        waitForIdle()
        body(rig)
    }

    @Test fun holdDragsKeepsADragOnTheBoardFromScrollingThePage() = holdRig(true) { rig ->
        onNodeWithTag("board").performTouchInput { swipe(Offset(width / 2f, height * 0.8f), Offset(width / 2f, height * 0.2f), durationMillis = 300) }
        assertEquals("the page scrolled under a drag on the board", 0, rig.scroll.value)
    }

    @Test fun controlWithoutHoldDragsTheSameDragScrollsThePage() = holdRig(false) { rig ->
        onNodeWithTag("board").performTouchInput { swipe(Offset(width / 2f, height * 0.8f), Offset(width / 2f, height * 0.2f), durationMillis = 300) }
        assertTrue("the control must scroll, or the check above proves nothing", rig.scroll.value > 0)
    }

    @Test fun holdDragsStillLetsATapThrough() = holdRig(true) { rig ->
        onNodeWithTag("board").performTouchInput { click(Offset(width / 2f, height / 2f)) }
        assertEquals(1, rig.taps)
    }

    @Test fun holdDragsStopsAPinchFromScrollingThePage() = holdRig(true) { rig ->
        onNodeWithTag("board").performTouchInput {
            val c = center
            pinch(Offset(c.x, c.y - 20f), Offset(c.x, c.y - 100f), Offset(c.x, c.y + 20f), Offset(c.x, c.y + 100f), durationMillis = 400)
        }
        assertEquals("the page scrolled during a two-finger gesture on the board", 0, rig.scroll.value)
    }

    @Test fun aDragOutsideTheBoardStillScrollsThePage() = holdRig(true) { rig ->
        onNodeWithTag("outside").performTouchInput { swipe(Offset(width / 2f, height * 0.9f), Offset(width / 2f, -200f), durationMillis = 300) }
        assertTrue("the page must still scroll from outside the board", rig.scroll.value > 0)
    }
}
