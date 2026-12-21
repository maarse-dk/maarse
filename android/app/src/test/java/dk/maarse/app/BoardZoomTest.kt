package dk.maarse.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardZoomTest {
    private val eps = 0.001f

    @Test
    fun fitSideIsTheSmallerSide() {
        assertEquals(300f, BoardZoom.fitSide(360f, 300f), eps)
        assertEquals(300f, BoardZoom.fitSide(300f, 500f), eps)
    }

    @Test
    fun boardSmallerThanViewportIsCentred() {
        // At fit in a wide viewport the board sits in the middle whatever pan was asked for.
        assertEquals(30f, BoardZoom.clampAxis(-500f, 360f, 300f), eps)
        assertEquals(0f to 30f, BoardZoom.clampPan(99f to 99f, 300f, 360f, 300f, 1f))
    }

    @Test
    fun panNeverLeavesTheViewport() {
        // Zoom 2 of a 300 board: 600 wide in a 300 viewport, pan between -300 and 0.
        assertEquals(0f, BoardZoom.clampAxis(40f, 300f, 600f), eps)
        assertEquals(-300f, BoardZoom.clampAxis(-900f, 300f, 600f), eps)
        assertEquals(-120f, BoardZoom.clampAxis(-120f, 300f, 600f), eps)
    }

    @Test
    fun startsFitWhenSquaresAreComfortable() {
        assertEquals(1f, BoardZoom.startZoom(40f, 28f, 34f), eps)
        assertEquals(1f, BoardZoom.startZoom(28f, 28f, 34f), eps)
    }

    @Test
    fun startsZoomedInWhenSquaresAreSmall() {
        assertEquals(34f / 20f, BoardZoom.startZoom(20f, 28f, 34f), eps)
        // Never beyond the maximum, however tiny the squares.
        assertEquals(BoardZoom.MAX_ZOOM, BoardZoom.startZoom(5f, 28f, 34f), eps)
    }

    @Test
    fun doubleTapToggles() {
        val level = BoardZoom.zoomedLevel(1.2f)
        assertEquals(2f, level, eps)
        assertEquals(1f, BoardZoom.toggleTarget(2f, level), eps)
        assertEquals(level, BoardZoom.toggleTarget(1f, level), eps)
        assertEquals(BoardZoom.MAX_ZOOM, BoardZoom.zoomedLevel(5f), eps)
    }

    @Test
    fun centringPutsTheFocusInTheMiddle() {
        // 13 squares, zoom 2 of a 300 board; the focus is the middle of the board: pan -150 centres it in a 300 viewport.
        val pan = BoardZoom.panCentring(0.5f, 0.5f, 300f, 300f, 300f, 2f)
        assertEquals(-150f, pan.first, eps)
        assertEquals(-150f, pan.second, eps)
        // A focus near the corner is clamped: the board edge stays at the viewport edge.
        val corner = BoardZoom.panCentring(0f, 1f, 300f, 300f, 300f, 2f)
        assertEquals(0f, corner.first, eps)
        assertEquals(-300f, corner.second, eps)
    }

    @Test
    fun zoomKeepsThePointUnderTheFinger() {
        // The board point under (100, 100) at zoom 1 and pan 0 is (100, 100); after zooming to 2 it is still under (100, 100).
        val pan = BoardZoom.panForZoom(0f to 0f, 1f, 2f, 100f, 100f, 300f, 300f, 300f)
        assertEquals(100f, pan.first + 100f * 2f, eps)
        assertEquals(100f, pan.second + 100f * 2f, eps)
    }

    @Test
    fun zoomOutReturnsToCentreAtFit() {
        val pan = BoardZoom.panForZoom(-200f to -100f, 2f, 1f, 150f, 150f, 300f, 400f, 300f)
        assertEquals(0f, pan.first, eps)
        assertEquals(50f, pan.second, eps)
    }

    @Test
    fun focusIsTheMiddleOfTheLastWord() {
        // Row 6, columns 5..7 of a 13 board: the middle is column 6.5 / 13 and row 6.5 / 13.
        val cells = listOf(6 * 13 + 5, 6 * 13 + 6, 6 * 13 + 7)
        val f = BoardZoom.focusOf(cells, 13)
        assertEquals(6.5f / 13f, f.first, eps)
        assertEquals(6.5f / 13f, f.second, eps)
        // An empty board: the middle.
        assertEquals(0.5f to 0.5f, BoardZoom.focusOf(emptyList(), 13))
        // A vertical word in column 2, rows 3..5.
        val v = BoardZoom.focusOf(listOf(3 * 13 + 2, 4 * 13 + 2, 5 * 13 + 2), 13)
        assertEquals(2.5f / 13f, v.first, eps)
        assertEquals(4.5f / 13f, v.second, eps)
    }

    @Test
    fun edgeSpeedPansTowardsTheTile() {
        // Near the left edge the board moves right (positive), near the right edge left (negative), in the middle not at all.
        assertEquals(100f, BoardZoom.edgeSpeed(0f, 0f, 300f, 40f, 100f), eps)
        assertEquals(50f, BoardZoom.edgeSpeed(20f, 0f, 300f, 40f, 100f), eps)
        assertEquals(0f, BoardZoom.edgeSpeed(150f, 0f, 300f, 40f, 100f), eps)
        assertEquals(-100f, BoardZoom.edgeSpeed(300f, 0f, 300f, 40f, 100f), eps)
        // Beyond the edge the speed is capped.
        assertEquals(100f, BoardZoom.edgeSpeed(-50f, 0f, 300f, 40f, 100f), eps)
    }

    @Test
    fun smallSquaresZoomInOnTap() {
        assertTrue(BoardZoom.tooSmall(20f, 1f, 28f))
        assertFalse(BoardZoom.tooSmall(20f, 1.5f, 28f))
        assertFalse(BoardZoom.tooSmall(30f, 1f, 28f))
        // Already at the most: nothing more to zoom.
        assertFalse(BoardZoom.tooSmall(5f, BoardZoom.MAX_ZOOM, 28f))
    }

    @Test
    fun visibleChecksTheViewport() {
        val pan = 0f to 0f
        assertTrue(BoardZoom.visible(0.5f, 0.5f, pan, 300f, 300f, 300f, 1f))
        assertFalse(BoardZoom.visible(0.9f, 0.9f, pan, 300f, 300f, 300f, 2f))
    }
}
