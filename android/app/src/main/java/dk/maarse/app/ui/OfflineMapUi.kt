package dk.maarse.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dk.maarse.app.OfflineMap
import dk.maarse.app.tr

// Map > Show on the map > Use without internet: the page "Offline map" and the guide "Download a map for offline use".

private val LEVELS = listOf(
    Triple("overview", "Overview", "The whole country: towns, main roads and coast."),
    Triple("detailed", "Detailed", "Streets and buildings in towns."),
)

/** The translated title of a map level. */
private fun levelName(level: String) = tr(LEVELS.firstOrNull { it.first == level }?.second ?: level)

/** The page: what is installed, the guide to download, and the online map switch. */
@Composable
fun OfflineMapPage() {
    val s by OfflineMap.state.collectAsState()
    var guide by rememberSaveable { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { OfflineMap.check() }
    val here = s.installed
    if (here == null) EmptyScene(Scene.MAP, tr("Offline map"), tr("No map file. The map is loaded from the internet."), button = tr("Download a map with the guide"), onButton = { guide = true })
    WhyCard("A map file lets the map work without internet, and without sending anything to a map server. That server otherwise sees this phone's address and the area you look at.", title = "Why a map file?")
    if (here != null) {
        GuideLive("ok", if (here.build.isNotEmpty()) tr("Installed: {0}, {1}, built {2}. The map is drawn from this file, with no internet.", levelName(here.level), megabytes(here.bytes), builtOn(here.build))
            else tr("Installed: {0}, {1}. The map is drawn from this file, with no internet.", levelName(here.level), megabytes(here.bytes)))
        Group(Modifier.padding(top = 8.dp)) {
            NavRow("Download another map", sub = tr("Overview or detailed")) { guide = true }
            ListRow("Delete the map", trailing = Trailing.None, onClick = { asking = true })
        }
    }
    s.download?.let { d ->
        Hint(if (d.verifying) tr("Checking the downloaded file …") else if (d.total == 0L) tr("Contacting the map server …")
            else tr("Downloading {0}: {1} of {2} ({3} %)", levelName(d.level), megabytes(d.received), megabytes(d.total), d.received * 100 / d.total))
    }
    Group(Modifier.padding(top = 12.dp)) {
        SwitchRow("Use online map", if (s.onlineOn) "Without a map file the map comes from the internet" else "Without a map file the map shows only a grid", s.onlineOn, last = true) { OfflineMap.setOnline(it) }
    }
    Hint("© OpenStreetMap contributors (ODbL) · Protomaps · OpenFreeMap · OpenMapTiles")
    if (asking) ConfirmDialog("Delete the map file?", "The map then comes from the internet again (or shows the plain grid if the online map is turned off).",
        "Delete", onConfirm = { asking = false; OfflineMap.delete() }, onDismiss = { asking = false })
    if (guide) FullGuide { OfflineMapGuide { guide = false } }
}

private enum class MapStep { KIND, SPACE, LOADING, DONE, FAILED }

/** The guide: which map, room and connection, downloading, and the result. */
@Composable
internal fun OfflineMapGuide(onClose: () -> Unit) {
    val s by OfflineMap.state.collectAsState()
    val ctx = LocalContext.current
    var step by rememberSaveable { mutableStateOf(MapStep.KIND) }
    var level by rememberSaveable { mutableStateOf("overview") }
    val order = listOf(MapStep.KIND, MapStep.SPACE, MapStep.LOADING, MapStep.DONE)
    LaunchedEffect(Unit) { OfflineMap.check() }
    // Follow the download: it ends installed (done) or with an error (failed).
    LaunchedEffect(step, s.download, s.installed, s.error) {
        if (step != MapStep.LOADING || s.download != null) return@LaunchedEffect
        if (s.installed?.level == level) step = MapStep.DONE else if (s.error.isNotEmpty()) step = MapStep.FAILED
    }
    val free = remember { runCatching { android.os.StatFs(ctx.filesDir.path).availableBytes }.getOrDefault(0L) }
    val size = s.files.firstOrNull { it.level == level }?.bytes ?: 0L

    GuideScaffold(
        "Download a map for offline use", order.indexOf(step).takeIf { it >= 0 } ?: 3, order.size,
        onBack = { when (step) { MapStep.KIND -> onClose(); MapStep.SPACE -> step = MapStep.KIND; else -> onClose() } },
        onClose = onClose,
        primary = when (step) {
            MapStep.KIND -> "Next"; MapStep.SPACE -> "Download"; MapStep.LOADING -> "Cancel"
            MapStep.DONE -> "Done"; MapStep.FAILED -> "Try again"
        },
        primaryEnabled = step != MapStep.SPACE || free == 0L || size == 0L || free > size,
        onPrimary = {
            when (step) {
                MapStep.KIND -> step = MapStep.SPACE
                MapStep.SPACE -> { OfflineMap.download(level); step = MapStep.LOADING }
                MapStep.LOADING -> { OfflineMap.cancel(); onClose() }
                MapStep.DONE -> onClose()
                MapStep.FAILED -> { OfflineMap.download(level); step = MapStep.LOADING }
            }
        },
    ) {
        when (step) {
            MapStep.KIND -> {
                GuideQuestion(Scene.MAP, "Maps without internet")
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((k, title, what) in LEVELS) {
                        val f = s.files.firstOrNull { it.level == k }
                        ChoiceCard(if (k == "overview") Icons.Outlined.Public else Icons.Outlined.Map, tr(title),
                            tr(what) + " · " + (f?.let { megabytes(it.bytes) } ?: tr(if (s.checking) "Looking up the size …" else "Size not known yet.")), level == k) { level = k }
                    }
                }
            }
            MapStep.SPACE -> {
                GuideQuestion(null, "Room and connection")
                Group {
                    ListRow(tr("{0} free on the phone", megabytes(free)), raw = true,
                        sub = if (size == 0L) null else if (free > size) tr("Enough for the map") else tr("Not enough room for the map"), trailing = Trailing.None)
                }
                var wifi by remember { mutableStateOf(OfflineMap.wifiOnly) }
                Group {
                    ListRow("Download over Wi-Fi only", sub = tr("It waits for Wi-Fi and carries on by itself while the app is open"), trailing = Trailing.Toggle(wifi) { wifi = it; OfflineMap.wifiOnly = it })
                }
                GuideNote("A cancelled download carries on from where it stopped.")
            }
            MapStep.LOADING -> {
                GuideQuestion(null, "Downloading the map")
                val d = s.download
                if (d?.waitingWifi == true) GuideNote("Waiting for Wi-Fi. The download carries on by itself when the phone is on Wi-Fi, as long as the app is open.")
                GuideChecks(listOf(
                    Triple(tr("Contacting the map server"), if (d == null || d.total == 0L) "run" else "done", ""),
                    Triple(tr("Downloading {0}", levelName(level)), if (d == null || d.total == 0L) "wait" else if (d.verifying) "done" else "run",
                        if (d != null && d.total > 0) "${megabytes(d.received)} / ${megabytes(d.total)}" else ""),
                    Triple(tr("Checking the file"), if (d?.verifying == true) "run" else "wait", ""),
                ))
                if (d != null && d.total > 0) LinearProgressIndicator({ d.received.toFloat() / d.total }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
            MapStep.DONE -> GuideResult(true, tr("The map works without internet"), tr("Installed: {0}. The map is now drawn from the file.", levelName(level)))
            MapStep.FAILED -> GuideResult(false, tr("The download stopped"), tr(plainError(s.error)))
        }
    }
}
