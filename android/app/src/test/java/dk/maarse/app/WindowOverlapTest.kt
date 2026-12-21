package dk.maarse.app

import dk.maarse.app.ui.WindowOverlap
import org.junit.Assert.assertEquals
import org.junit.Test

/** How far the system bars reach into a full-screen dialog window, computed from where the window and the activity are on the screen. */
class WindowOverlapTest {
    private fun of(win: IntArray, host: IntArray, bars: IntArray) = WindowOverlap.of(win, host, bars)

    @Test fun aWindowAsBigAsTheScreenIsCoveredByTheWholeBars() {
        // The owner's S26: a window over the whole screen, 24 dp status bar and a 48 dp three-button bar (density 1).
        val o = of(intArrayOf(0, 0, 360, 780), intArrayOf(0, 0, 360, 780), intArrayOf(0, 24, 0, 48))
        assertEquals(WindowOverlap(0, 24, 0, 48), o)
    }

    @Test fun gestureNavigationIsTwentyFourDp() {
        assertEquals(24, of(intArrayOf(0, 0, 412, 915), intArrayOf(0, 0, 412, 915), intArrayOf(0, 24, 0, 24)).bottom)
    }

    @Test fun aWindowThatStopsAboveTheBarNeedsNothingFromIt() {
        // A dialog window that is already laid out above the navigation bar must not get the padding twice.
        val o = of(intArrayOf(0, 24, 360, 732), intArrayOf(0, 0, 360, 780), intArrayOf(0, 24, 0, 48))
        assertEquals(WindowOverlap(0, 0, 0, 0), o)
    }

    @Test fun aWindowThatReachesHalfwayUnderTheBarGetsTheHalf() {
        assertEquals(20, of(intArrayOf(0, 24, 360, 752), intArrayOf(0, 0, 360, 780), intArrayOf(0, 24, 0, 48)).bottom)
    }

    @Test fun aLandscapeBarAtTheSideAndACutOutCount() {
        val o = of(intArrayOf(0, 0, 780, 360), intArrayOf(0, 0, 780, 360), intArrayOf(40, 0, 48, 0))
        assertEquals(40, o.left); assertEquals(48, o.right); assertEquals(0, o.bottom)
    }

    @Test fun aSplitScreenWindowIsMeasuredFromWhereItIs() {
        // The app sits in the lower half of the screen: only the navigation bar reaches into it, not the status bar.
        val o = of(intArrayOf(0, 400, 360, 800), intArrayOf(0, 400, 360, 800), intArrayOf(0, 0, 0, 48))
        assertEquals(WindowOverlap(0, 0, 0, 48), o)
    }
}
