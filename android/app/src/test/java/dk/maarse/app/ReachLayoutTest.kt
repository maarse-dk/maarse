package dk.maarse.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dk.maarse.app.ui.AppDialogCard
import dk.maarse.app.ui.GuideScaffold
import dk.maarse.app.ui.PrimaryButton
import dk.maarse.app.ui.ReachScaffold
import dk.maarse.app.ui.SecondaryButton
import dk.maarse.app.ui.SheetContent
import dk.maarse.app.ui.SubTopBar
import dk.maarse.app.ui.Text
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Renders the shared scaffolds on the JVM (Robolectric, no device, no screenshots) at the window sizes and font scales
 * that broke screens before, with long content, and checks for EVERY clickable node: it can be brought inside the window
 * (the body scrolls, the pinned bar is already inside), and it is at least 48 dp in both directions.
 * Density is 1, so one pixel is one dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1000dp-h1000dp-mdpi", application = android.app.Application::class)
@OptIn(ExperimentalTestApi::class)
class ReachLayoutTest {
    private val windows = listOf(
        "320x568" to (320 to 568), "360x640" to (360 to 640), "360x780" to (360 to 780), "412x915" to (412 to 915),
        "700x780" to (700 to 780), "640x360 landscape" to (640 to 360), "360x400 split" to (360 to 400),
    )
    private val fonts = listOf(1.0f, 1.3f, 2.0f)
    private val long = "A long line of text that has to wrap over several lines when the font is large, so the body gets taller than the window. ".repeat(3)

    /** Renders [content] in a w x h window box at [font] and checks every clickable node. */
    private fun check(name: String, w: Int, h: Int, font: Float, pinned: Boolean, content: @Composable () -> Unit) = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, font)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Box(Modifier.requiredSize(w.dp, h.dp).testTag("win")) { content() } }
            }
        }
        waitForIdle()
        val win = onNodeWithTag("win").fetchSemanticsNode().boundsInRoot
        val n = onAllNodes(hasClickAction()).fetchSemanticsNodes().size
        assertTrue("$name: no clickable nodes at all", n > 0)
        for (i in 0 until n) {
            var it: SemanticsNodeInteraction = onAllNodes(hasClickAction())[i]
            val label = "$name at ${w}x$h font $font, control #$i"
            var node = it.fetchSemanticsNode()
            var b = node.boundsInRoot
            // boundsInRoot is clipped by a scrolling parent, so a half-visible control reports a smaller box than its layout size.
            fun whole() = inside(b, win) && b.width >= node.size.width - 0.5f && b.height >= node.size.height - 0.5f
            if (!whole()) {
                // Not wholly on screen yet: it must live in a scrolling body that can bring it in.
                runCatching { it.performScrollTo() }.onFailure { throw AssertionError("$label ($b) is outside the window $win and nothing scrolls it into view", it) }
                waitForIdle()
                it = onAllNodes(hasClickAction())[i]
                node = it.fetchSemanticsNode()
                b = node.boundsInRoot
            }
            assertTrue("$label is still not wholly inside the window after scrolling: $b (layout ${node.size}) in $win", whole())
            assertTrue("$label is smaller than 48 dp: ${node.size.width} x ${node.size.height}", node.size.width >= 47.5f && node.size.height >= 47.5f)
        }
    }

    private fun inside(b: Rect, win: Rect) = b.left >= win.left - 0.5f && b.top >= win.top - 0.5f && b.right <= win.right + 0.5f && b.bottom <= win.bottom + 0.5f

    private fun matrix(name: String, pinned: Boolean = true, content: @Composable () -> Unit) {
        for ((label, size) in windows) for (f in fonts) check("$name $label", size.first, size.second, f, pinned, content)
    }

    @Test fun reachScaffoldScrollsItsBodyAndPinsItsButtons() = matrix("ReachScaffold") {
        ReachScaffold(
            topBar = { SubTopBar("A page title", {}) },
            bottomBar = { Column(Modifier.padding(16.dp)) { PrimaryButton("Save", {}); SecondaryButton("Cancel", {}) } },
        ) { _ ->
            repeat(14) { SecondaryButton("Item $it", {}) }
            Text(long)
        }
    }

    @Test fun gameFrameKeepsTheDockInReachBelowASquareBoard() = matrix("Game frame") {
        // The same arguments GameDialog passes: a title bar, a board of the body height and a dock of buttons under it.
        ReachScaffold(
            topBar = { SubTopBar("Chess against a friend", {}) },
            bottomBar = { Column(Modifier.padding(16.dp)) { PrimaryButton("Play", {}); SecondaryButton("Pass", {}); SecondaryButton("Give up", {}) } },
        ) { bodyHeight ->
            Box(Modifier.size(minOf(bodyHeight, 360.dp)))
            repeat(3) { SecondaryButton("Move $it", {}) }
        }
    }

    @Test fun guideScaffoldKeepsContinueReachable() = matrix("GuideScaffold") {
        GuideScaffold("Set up a radio", 0, 12, onBack = {}, primary = "Continue", onPrimary = {}, onSkip = {}) {
            Text(long); Text(long); Text(long)
            repeat(5) { SecondaryButton("Choice $it", {}) }
        }
    }

    @Test fun dialogCardKeepsItsButtonsInsideTheWindow() = matrix("AppDialog") {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            AppDialogCard(
                confirmButton = { androidx.compose.material3.TextButton(onClick = {}, Modifier.heightIn(min = 48.dp)) { Text("Delete everything") } },
                dismissButton = { androidx.compose.material3.TextButton(onClick = {}, Modifier.heightIn(min = 48.dp)) { Text("Keep it") } },
                title = { Text("Delete the whole conversation history?") },
                text = { Text(long + long + long) },
            )
        }
    }

    @Test fun sheetContentScrollsUnderItsTitle() = matrix("Sheet") {
        Column(Modifier.fillMaxSize()) {
            SheetContent("Sheet title", {}, rawTitle = false, scroll = true, trailing = {}) {
                repeat(16) { SecondaryButton("Row $it", {}) }
            }
        }
    }

    /**
     * A page that is one LazyColumn: index-by-index scrolling does not work there (items leave the tree while it scrolls).
     * So, per window and font: every control wholly on screen is at least 48 dp, and the list scrolls to its last item
     * and shows it inside the window. A tall window then places every item, so each control's size is checked.
     */
    private fun lazyMatrix(name: String, content: @Composable () -> Unit) {
        for ((label, size) in windows) for (f in fonts) runComposeUiTest {
            val (w, h) = size
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, f)) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Box(Modifier.requiredSize(w.dp, h.dp).testTag("win")) { content() } }
                }
            }
            waitForIdle()
            val win = onNodeWithTag("win").fetchSemanticsNode().boundsInRoot
            fun sizes() = onAllNodes(hasClickAction()).fetchSemanticsNodes().filter { inside(it.boundsInRoot, win) && it.boundsInRoot.height >= it.size.height - 0.5f }
                .forEach { assertTrue("$name $label font $f: a control is smaller than 48 dp: ${it.size}", it.size.width >= 47.5f && it.size.height >= 47.5f) }
            sizes()
            // Scroll by far more than the page is long, a few times (a lazy list learns its length while it scrolls).
            repeat(4) { onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }; waitForIdle() }
            sizes()
            val bottom = onAllNodes(hasClickAction()).fetchSemanticsNodes().maxByOrNull { it.boundsInRoot.bottom }!!.boundsInRoot
            assertTrue("$name $label font $f: the last control ($bottom) is not inside the window $win after scrolling to the end", inside(bottom, win))
        }
        for (f in fonts) check("$name tall", 412, 4000, f, true, content)
    }

    @Test fun repeatersPageIsReachable() = lazyMatrix("Repeaters") {
        // You › Network › Repeaters with no repeater of yours yet: search, the empty state's button, the tool rows, Why.
        // The page reads the app's settings (Simple or Advanced view), so they must exist on the JVM too.
        Node::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(null, Prefs(org.robolectric.RuntimeEnvironment.getApplication()))
        // The page is its own LazyColumn, as the shell hosts it.
        dk.maarse.app.ui.RepeatersPage(onRepeater = {}, onMcRepeater = {})
    }

    @Test fun signalCardIsReachable() = matrix("Signal card") {
        // The Radio page's signal card with a value, the refresh button and the folded Why card, in a scrolling column.
        Column(Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState())) {
            dk.maarse.app.ui.SignalCard(-112, -96, 6, System.currentTimeMillis() - 60_000, listOf(0L to -114, 60_000L to -110), onRefresh = {})
            dk.maarse.app.ui.SignalCard(null, null, null, 0)
        }
    }

    @Test fun spectrumRangeControlsAreReachableAndBigEnough() = matrix("Spectrum range") {
        ReachScaffold(topBar = { SubTopBar("Spectrum", {}) }) { _ ->
            dk.maarse.app.ui.SpectrumRangeControls(
                SpectrumRange.Limits(150_000, 960_000, 863_000, 928_000), SpectrumRange.Range(430_000, 440_000), enabled = true, onChange = {},
            )
        }
    }

    // ---- the system bars: the owner's Samsung (three-button navigation) case ----

    private fun withBars(name: String, navBottom: Int, tappable: Int, ime: Int, content: @Composable () -> Unit) = runComposeUiTest {
        lateinit var view: android.view.View
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) { view = LocalView.current; Box(Modifier.fillMaxSize().testTag("win")) { content() } }
        }
        waitForIdle()
        val bars = androidx.core.graphics.Insets.of(0, 24, 0, navBottom)
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), androidx.core.graphics.Insets.of(0, 24, 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), androidx.core.graphics.Insets.of(0, 0, 0, navBottom))
            .setInsets(WindowInsetsCompat.Type.tappableElement(), androidx.core.graphics.Insets.of(0, 0, 0, tappable))
            .setInsets(WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.of(0, 0, 0, ime))
            .setVisible(WindowInsetsCompat.Type.ime(), ime > 0)
            .build()
        runOnUiThread { ViewCompat.dispatchApplyWindowInsets(view, insets) }
        waitForIdle()
        val win = onNodeWithTag("win").fetchSemanticsNode().boundsInRoot
        val bottom = maxOf(navBottom, tappable, ime)
        // The pinned button must be fully inside the window minus the bottom inset, without scrolling.
        val primary = onAllNodes(hasClickAction()).fetchSemanticsNodes().maxByOrNull { it.boundsInRoot.bottom }!!.boundsInRoot
        assertTrue("$name: the bottom button ($primary) reaches under the bar (limit ${win.bottom - bottom})", primary.bottom <= win.bottom - bottom + 0.5f)
        assertTrue("$name: the bottom button is not at the bottom of the usable area ($primary, limit ${win.bottom - bottom})", primary.bottom >= win.bottom - bottom - 40f || ime > 0 && primary.bottom >= win.bottom - bottom - 40f)
        val top = onAllNodes(hasClickAction()).fetchSemanticsNodes().minByOrNull { it.boundsInRoot.top }!!.boundsInRoot
        assertTrue("$name: the first control ($top) is under the status bar", top.top >= 24f - 0.5f)
    }

    private val guide: @Composable () -> Unit = {
        GuideScaffold("Set up a radio", 0, 12, onBack = {}, primary = "Continue", onPrimary = {}) { Text("Plug the radio in.") }
    }

    @Test fun guideClearsAThreeButtonNavigationBar() = withBars("three-button 48 dp", 48, 48, 0, guide)
    @Test fun guideClearsATappableOnlyNavigationBar() = withBars("tappable-only 48 dp", 0, 48, 0, guide)
    @Test fun guideClearsTheGestureBar() = withBars("gesture 24 dp", 24, 0, 0, guide)
    @Test fun guideClearsTheKeyboard() = withBars("keyboard 300 dp", 48, 48, 300, guide)
    @Test fun scaffoldClearsAThreeButtonNavigationBar() = withBars("ReachScaffold three-button", 48, 48, 0) {
        ReachScaffold(topBar = { SubTopBar("Title", {}) }, bottomBar = { PrimaryButton("Save", {}, Modifier.padding(16.dp)) }) { Text("Body") }
    }

    // ---- negative controls: the checks must be able to fail, or a green run proves nothing ----

    @Test fun controlAColumnThatDoesNotScrollIsCaught() {
        val failed = runCatching { check("negative", 360, 400, 1.0f, true) { Column { repeat(20) { SecondaryButton("Item $it", {}) } } } }.isFailure
        assertTrue("a 20-button column without scrolling must fail the check", failed)
    }

    @Test fun controlABarWithoutInsetsIsCaught() {
        val failed = runCatching {
            withBars("negative", 48, 48, 0) { Column(Modifier.fillMaxSize()) { Box(Modifier.weight(1f)); PrimaryButton("Continue", {}) } }
        }.isFailure
        assertTrue("a bottom button that ignores the navigation bar must fail the check", failed)
    }
}
