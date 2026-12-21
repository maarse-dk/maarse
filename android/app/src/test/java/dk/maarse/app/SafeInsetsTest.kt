package dk.maarse.app

import dk.maarse.app.ui.SafeInsets
import org.junit.Assert.assertEquals
import org.junit.Test

/** The inset arithmetic behind every pinned bottom bar, for three-button navigation (48 dp), gesture navigation (24 dp) and the keyboard. */
class SafeInsetsTest {
    @Test fun threeButtonNavigationClearsFortyEightDp() {
        // A device that reports the bar only as a tappable element (Samsung, three buttons) is still cleared.
        assertEquals(48, SafeInsets.bottom(navigationBar = 0, tappable = 48, keyboard = 0))
        assertEquals(48, SafeInsets.bottom(navigationBar = 48, tappable = 48, keyboard = 0))
    }
    @Test fun gestureNavigationClearsTwentyFourDp() {
        assertEquals(24, SafeInsets.bottom(navigationBar = 24, tappable = 0, keyboard = 0))
    }
    @Test fun keyboardCoversTheNavigationBarSoTheyAreNotAdded() {
        assertEquals(300, SafeInsets.bottom(navigationBar = 48, tappable = 48, keyboard = 300))
    }
    @Test fun cutoutAtTheBottomCounts() { assertEquals(40, SafeInsets.bottom(24, 0, 0, cutout = 40)) }
    @Test fun neverNegative() { assertEquals(0, SafeInsets.bottom(-5, 0, 0)) }
    @Test fun barSitsAboveTheInset() {
        assertEquals(640 - 48 - 52, SafeInsets.barTop(640, 48, 52))
    }
}
