package dk.maarse.app

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards rule 21 of docs/design/android-design-direction.md (every control reachable at any size) in the source, so the
 * bug "the bottom button of a game board cannot be reached" cannot come back unnoticed. The real proof on a device is
 * tools/reach_check.py; this test catches the known causes cheaply on every build.
 */
class ReachabilityRulesTest {
    private val ui = listOf("src/main/java/dk/maarse/app/ui", "app/src/main/java/dk/maarse/app/ui").map(::File).first { it.isDirectory }
    private fun source(name: String) = File(ui, name).readText()

    @Test fun noScreenDecidesLayoutOnTheWindowHeightAlone() {
        // isShort() in Shell.kt is the one place that may compare the height; every other screen scrolls instead.
        val bad = ui.listFiles { f -> f.extension == "kt" && f.name != "Shell.kt" }!!
            .filter { Regex("""screenHeightDp\s*[<>]""").containsMatchIn(it.readText()) }.map { it.name }
        assertTrue("height checks that hide controls: $bad", bad.isEmpty())
    }

    @Test fun gameScreenUsesTheSharedScrollingScaffold() {
        val games = source("GamesUi.kt")
        val body = games.substring(games.indexOf("fun GameDialog("))
        assertTrue("the game screen must be built on GameScaffold (fixed header, board takes the rest, pinned dock)", body.contains("GameScaffold("))
        assertTrue("GameDialog must not pin a board to the window height", !body.substringBefore("if (info) EditSheet").contains("fillMaxHeight()"))
    }

    @Test fun dialogTextScrollsAndNeverPushesTheButtonsOut() {
        assertTrue(source("AppDialog.kt").contains("weight(1f, fill = false)"))
        assertTrue(source("Design.kt").contains("fun ReachScaffold("))
        assertTrue(source("Design.kt").contains("fun Modifier.reachableBody("))
    }

    @Test fun guideKeepsItsButtonsInsideTheSafeArea() {
        val guide = source("Guide.kt")
        val scaffold = guide.substring(guide.indexOf("fun GuideScaffold("), guide.indexOf("fun GuideQuestion("))
        assertTrue(scaffold.contains("safeInsets"))
        assertTrue(scaffold.contains("reachableBody("))
    }

    // ---- the structural rules over ALL ui sources (fast, no device) ----

    private val sources: List<File> get() = ui.listFiles { f -> f.extension == "kt" }!!.sortedBy { it.name }

    /** The files that may talk to the platform window APIs: the wrappers themselves. */
    private val wrappers = setOf("AppDialog.kt", "Design.kt")

    /** Splits a file into its functions (a line starting a top-level or nested-in-object fun with a Composable above it). */
    private fun functions(text: String): List<Pair<String, String>> =
        text.split(Regex("""\n(?=(?:private |internal |public )?(?:@Composable\s*\n)?(?:private |internal )?fun )"""))
            .map { (Regex("""fun (?:[\w.<>]+\.)?(\w+)\(""").find(it)?.groupValues?.get(1) ?: "?") to it }

    @Test fun onlyTheWrappersOpenPlatformWindows() {
        // AppWindow/AlertDialog/ConfirmDialog (AppDialog.kt, Design.kt), Sheet/BareSheet (Design.kt) are the only ways to open a window.
        // DropdownMenu is allowed: Material keeps a menu inside the window and scrolls it.
        val raw = Regex("""(import androidx\.compose\.ui\.window\.(Dialog|Popup)\b|import androidx\.compose\.material3\.(AlertDialog|ModalBottomSheet|BottomSheetScaffold)|[^\w.](ModalBottomSheet|BottomSheetScaffold|Popup)\(|[^\w.]Dialog\(|androidx\.compose\.ui\.window\.Dialog\()""")
        val bad = sources.filter { it.name !in wrappers }.filter { raw.containsMatchIn(it.readText()) }.map { it.name }
        assertTrue("raw platform windows (use AppWindow, AlertDialog, Sheet or BareSheet): $bad", bad.isEmpty())
    }

    @Test fun fullWindowColumnsScrollOrAreBuiltOnAScaffold() {
        // A Column or Box that fills the window must scroll, hold a weighted/lazy list, or sit on a scaffold; otherwise its bottom is cut off.
        val allow = mapOf(
            "SensorsUi.kt:SensorOutputsScreen" to "the callee OutputsPage scrolls in a weight(1f) column",
            "SensorsUi.kt:SensorOwnersScreen" to "the callee OwnersPage scrolls in a weight(1f) column",
            "SetupGuide.kt:PlaceMap" to "a map inside the scrolling body of a GuideScaffold step",
            "Shell.kt:FullPage" to "the Pages page alone on the screen; it scrolls itself",
            "Shell.kt:McNodesContent" to "MeshCoreNodes lists in a LazyColumn",
            "Shell.kt:PaneHint" to "one centred line of text",
        )
        val full = Regex("""(Column\([^\n]*fillMax(Size|Height)\(\)|Box\([^\n]*fillMaxSize\(\))""")
        val ok = Regex("""verticalScroll|LazyColumn|LazyVerticalGrid|LazyRow|ReachScaffold|GuideScaffold|AppWindow|weight\(1f|scrollable""")
        val bad = sources.filter { it.name !in wrappers }.flatMap { f -> functions(f.readText()).filter { (n, b) -> full.containsMatchIn(b) && !ok.containsMatchIn(b) && "${f.name}:$n" !in allow }.map { "${f.name}:${it.first}" } }
        assertTrue("full-window containers that neither scroll nor use a scaffold (add ReachScaffold/verticalScroll, or an allow-list entry with a reason): $bad", bad.isEmpty())
    }

    @Test fun tallFixedHeightsDoNotHoldButtons() {
        val allow = mapOf(
            "SensorChart.kt:SensorHistoryChart" to "a 240 dp canvas inside the scrolling history page",
            "SightScreens.kt:WhereStep" to "a 320 dp map inside a scrolling guide step",
            "SignalToolsScreens.kt:RangeWalkPage" to "a 320 dp map inside the scrolling range-walk page",
        )
        val tall = Regex("""\.height\((\d+)\.dp\)""")
        val bad = sources.filter { it.name !in wrappers }.flatMap { f ->
            functions(f.readText()).filter { (n, b) ->
                tall.findAll(b).any { it.groupValues[1].toInt() >= 200 } && Regex("""Button\(|clickable""").containsMatchIn(b) && "${f.name}:$n" !in allow
            }.map { "${f.name}:${it.first}" }
        }
        assertTrue("fixed heights of 200 dp or more around controls (let the content decide, or scroll): $bad", bad.isEmpty())
    }

    @Test fun everyPinnedBottomBarUsesTheSharedInsets() {
        // The navigation bar must be cleared through the one helper (union of system bars, tappable elements, cut-out and keyboard).
        val bad = sources.filter { it.name !in wrappers }.filter { Regex("""navigationBarsPadding\(\)|WindowInsets\.navigationBars""").containsMatchIn(it.readText()) }.map { it.name }
        assertTrue("use aboveSystemBars() instead of navigationBarsPadding(): $bad", bad.isEmpty())
        val design = source("Design.kt")
        assertTrue(design.contains("tappableElement") && design.contains("displayCutout") && design.contains("systemBars"))
    }

    @Test fun fullScreenWindowsReportRealInsets() {
        // decorFitsSystemWindows = true in a dialog hid the setup guide's button under the three-button navigation bar.
        val d = source("AppDialog.kt")
        assertTrue(d.contains("decorFitsSystemWindows = false"))
        // The dialog window may report no or too small insets (the owner's S26): the window also measures the activity's bars, and safeInsets uses them.
        assertTrue(d.contains("WindowOverlap.measure(") && d.contains("edgeToEdge(") && d.contains("LocalWindowOverlap provides"))
        assertTrue("safeInsets must include the measured overlap", source("Design.kt").contains("LocalWindowOverlap.current"))
        val bad = sources.filter { it.name !in wrappers }.filter { it.readText().contains("DialogProperties(") && it.readText().contains("usePlatformDefaultWidth = false") }.map { it.name }
        assertTrue("full-screen windows must go through AppWindow(fullScreen = true): $bad", bad.isEmpty())
    }
}
