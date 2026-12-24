@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dk.maarse.app.ui

import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.NearMe
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.Text as RawText
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import dk.maarse.app.KnownNodes
import dk.maarse.app.AprsStations
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Density
import androidx.compose.ui.viewinterop.AndroidView
import dk.maarse.app.CarMap
import dk.maarse.app.Coverage
import dk.maarse.app.WarDrive
import dk.maarse.app.Mapping
import dk.maarse.app.History
import dk.maarse.app.MapCluster
import dk.maarse.app.JourneyRules
import dk.maarse.app.OfflineMap
import dk.maarse.app.SharedMap
import dk.maarse.app.Node
import dk.maarse.app.Sensors
import dk.maarse.app.tr
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** What is drawn on the map. */
internal enum class PKind { PERSON, REPEATER, SENSOR, NODE, APRS }

internal data class MapPoint(
    val id: String, val name: String, val kind: PKind, val lat: Double, val lon: Double,
    val hops: Int? = null, val heard: Long = 0, val state: Int = 0, val value: String = "",
    /** How far off a shared position may be, in metres (a friend who shares roughly): drawn as a circle. */
    val radiusM: Double = 0.0,
)

internal val MAP_FILTERS = listOf("All", "People", "Repeaters", "Sensors", "Pages")
/** Round distances in kilometres from which the grid's scale step is picked. */
private val NICE_KM = doubleArrayOf(0.05, 0.1, 0.2, 0.5, 1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0)

/**
 * The Map place: people, repeaters, sensors and APRS stations with a known position on the map, with filter and layer
 * controls, or the wardriving view when that is switched on. Tap a point to see who it is. `onNode` opens a person or
 * repeater, `onSensor` a sensor, `onMessage` starts a chat (card button, optional).
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun MapScreen(onNode: (String) -> Unit, onSensor: (String) -> Unit = {}, onMessage: ((String) -> Unit)? = null, onWarDriving: () -> Unit = {}) {
    val nodes by Node.nodes.collectAsState()
    Node.nicknames.collectAsState().value
    val sensors by Sensors.list.collectAsState()
    LaunchedEffect(Unit) { Sensors.refresh() }
    var filter by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<String?>(null) }
    var choosingMap by remember { mutableStateOf(false) }
    var find by remember { mutableStateOf("") }
    var layersOpen by remember { mutableStateOf(false) }
    var showCells by rememberSaveable { mutableStateOf(true) }
    var showRoute by rememberSaveable { mutableStateOf(true) }
    val sensorNodes = (sensors ?: emptyList()).map { it.node }.toSet()
    // APRS stations heard by the host's gateway: a layer of its own, on by default only when the gateway is on.
    val aprsContext = LocalContext.current
    LaunchedEffect(Unit) { AprsStations.load(aprsContext); while (true) { AprsStations.refresh(); kotlinx.coroutines.delay(30_000) } }
    val aprsList by AprsStations.list.collectAsState()
    val aprsGateway by AprsStations.gateway.collectAsState()
    val aprsChoice by AprsStations.choice.collectAsState()
    val aprsOn = aprsChoice ?: aprsGateway

    val known by KnownNodes.list.collectAsState()
    val knownContext = LocalContext.current
    LaunchedEffect(Unit) { KnownNodes.refresh(knownContext) }
    val stats by Node.stats.collectAsState()
    val phone = rememberPhonePosition()?.let { CarMap.Geo(it.latitude, it.longitude) }
    val base = buildList {
        // Our own GPS position, exact (a fix from the radio), is drawn as "You".
        val glat = stats[116]; val glon = stats[117]
        if (glat != null && glon != null && (glat != 0 || glon != 0)) add(MapPoint("me", tr("You (GPS)"), PKind.PERSON, glat / 1e7, glon / 1e7, value = "The radio's position"))
        // Without a radio fix the phone's position stands in, if the person allows it.
        else phone?.let { add(MapPoint("me", tr("You (phone)"), PKind.PERSON, it.lat, it.lon, value = "This phone's position")) }
        for (n in nodes.values) {
            if (n.lat == null || n.lon == null || n.addr in sensorNodes) continue
            add(MapPoint(n.addr, friendlyName(Node.label(n.addr)), when (kindOf(n)) { NodeKind.PERSON -> PKind.PERSON; NodeKind.REPEATER -> PKind.REPEATER; NodeKind.UNKNOWN -> PKind.NODE }, n.lat!!, n.lon!!, n.hops, n.lastHeard,
                value = if (kindOf(n) == NodeKind.PERSON) sharedHow(n.prec) else "", radiusM = shareRadius(n.prec)))
        }
        // Fixed repeaters the shared server knows a position for, when our own list has none for them.
        for (k in known) {
            if (nodes[k.addr]?.lat != null) continue
            add(MapPoint(k.addr, k.name.ifBlank { friendlyName(Node.label(k.addr)) }.let(::prettyNodeName), PKind.REPEATER, k.lat, k.lon, null, k.lastSeenMs))
        }
        for (s in sensors ?: emptyList()) {
            val e = nodes[s.node] ?: continue
            if (e.lat == null || e.lon == null) continue
            val lead = s.channels.firstOrNull { it.value != null }
            add(MapPoint(s.node, s.title, PKind.SENSOR, e.lat!!, e.lon!!, e.hops, e.lastHeard,
                state = if (s.alarm != null) 2 else if (s.quiet) 1 else 0,
                value = if (s.quiet) "quiet" else lead?.let { it.value?.let { v -> (if (abs(v) >= 1000) v.toLong().toString() else "%.1f".format(v).removeSuffix(".0")) + if (it.unit.isNotBlank()) " " + it.unit else "" } } ?: ""))
        }
    }
    val aprsPoints = if (aprsOn) aprsList.map { MapPoint("aprs:" + it.call, it.call, PKind.APRS, it.lat, it.lon, value = it.comment, state = if (it.via == "vhf") 1 else 0, heard = it.fetchedMs - it.ageS * 1000) } else emptyList()
    val all = base + aprsPoints
    val shown = all.filter { it.kind == PKind.APRS || filter == 0 || (filter == 1 && it.kind == PKind.PERSON) || (filter == 2 && it.kind == PKind.REPEATER) || (filter == 3 && it.kind == PKind.SENSOR) || (filter == 4 && it.id in dk.maarse.app.Pages.sharing) }
    val sel = all.firstOrNull { it.id == selected }
    val noPosition = nodes.values.count { it.lat == null && it.addr !in sensorNodes }
    val coverageOn by History.coverageOn.collectAsState()
    val trip by Mapping.state.collectAsState()
    // What the wardriving layer shows: what has been heard, plus this trip's silent places; and the route driven.
    val mapContext = androidx.compose.ui.platform.LocalContext.current
    val kept = remember(trip.saved, trip.quiet.size) {
        (Mapping.store(mapContext).all() + Mapping.missed(mapContext).all()).map { History.Spot(it.t, (it.lat * 1e6).toInt(), (it.lon * 1e6).toInt(), it.snr ?: CarMap.SILENT) }
    }
    val spots = History.spots.collectAsState().value + trip.quiet + kept
    val trail = trip.track

    // Wardriving has a view of its own: the map fills the screen, the figures sit in a panel over it.
    if (coverageOn) {
        if (choosingMap) LaunchedEffect(Unit) { choosingMap = false; PageNav.open(MePage.OFFLINE_MAP) }
        WarMap(all, shown, filter, { filter = it; selected = null }, sel, { selected = it }, spots, trip,
            showCells, { showCells = !showCells }, showRoute, { showRoute = !showRoute },
            aprs = if (aprsGateway || aprsChoice == true) aprsOn else null, onAprs = { AprsStations.setShown(aprsContext, !aprsOn); selected = null },
            onOfflineMap = { choosingMap = true }, onClose = { History.showCoverage = false; selected = null },
            onSettings = onWarDriving, onNode = onNode, onSensor = onSensor, onMessage = onMessage)
        return
    }

    // Above the map: what is drawn. Below it: the card or hint, the legend and the one note.
    // The layers: what more is drawn, beyond the filter.
    val layerChips: @Composable () -> Unit = {
        // The coverage layer is a choice (Wardriving): where the radio heard others, from the places you have been.
        // Not offered in the Simple view; once switched on it can always be switched off.
        if (SettingsView.advanced || coverageOn) androidx.compose.material3.FilterChip(coverageOn, { History.showCoverage = !coverageOn }, { Text("Wardriving") })
        // Amateur radio stations the APRS gateway has heard. Only shown here; nothing is sent because of it.
        if (aprsGateway || aprsChoice == true) androidx.compose.material3.FilterChip(aprsOn, { AprsStations.setShown(aprsContext, !aprsOn); selected = null }, { Text("APRS stations") })
        // The layers over the map can be switched off one by one.
        if (coverageOn) {
            androidx.compose.material3.FilterChip(showCells, { showCells = !showCells }, { Text("Cells") })
            if (showCells) LayerChip()
            androidx.compose.material3.FilterChip(showRoute, { showRoute = !showRoute }, { Text("Route") })
        }
        val offline by OfflineMap.state.collectAsState()
        androidx.compose.material3.FilterChip(false, { choosingMap = true }, { Text("Offline map") })
    }
    val chips: @Composable () -> Unit = {
        // The narrow side panel wraps the chips onto more lines; on a phone standing up each row scrolls sideways.
        if (isWide()) FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MAP_FILTERS.forEachIndexed { i, name ->
                androidx.compose.material3.FilterChip(i == filter, { filter = i; selected = null }, { Text(name, maxLines = 1) })
            }
            layerChips()
        } else {
            ChipRow(MAP_FILTERS, filter, { filter = it; selected = null })
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { layerChips() }
        }
        if (choosingMap) LaunchedEffect(Unit) { choosingMap = false; PageNav.open(MePage.OFFLINE_MAP) }
    }
    val info: @Composable () -> Unit = {
        if (coverageOn) Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            WarDriveStartStop(Modifier.weight(1f), onSetUp = onWarDriving)
            OutlinedButton(onClick = onWarDriving, Modifier.heightIn(min = 48.dp)) { Text("Wardriving settings", maxLines = 1) }
        }
        if (sel != null) PointCard(sel, onNode, onSensor, onMessage)
        else if (base.isEmpty() && aprsPoints.isEmpty()) EmptyScene(Scene.MAP, tr("No device shares a position yet"), tr("A device shows up here when it shares where it is (under Profile and account). Nothing is guessed."), Modifier.padding(vertical = 0.dp))
        else if (shown.isEmpty()) PageNote(tr("Nothing in this filter shares a position."))
        else PageNote(tr("Tap a point to see who it is and how well you hear it."))
        // Friends only appear when they have chosen to share where they are, and each decides how exactly.
        if (sel == null && (filter == 1 || base.none { it.kind == PKind.PERSON && it.id != "me" })) Text(
            "Friends show here when they share their position. Each friend chooses how exactly: precise, about 1 km (a circle) or about 10 km. Under Profile and account you choose the same for yourself.",
            Modifier.padding(horizontal = 24.dp, vertical = 2.dp), style = Type.rowSub, color = Palette.c.textSub)
        if (coverageOn) TripStatus(trip, spots)
        if (coverageOn) CoverageNote(spots)
        Legend(coverageOn, aprsOn)
        if (base.isNotEmpty() && noPosition > 0) Text(
            if (noPosition == 1) "1 device has not shared a position and is not drawn." else "$noPosition devices have not shared a position and are not drawn.",
            Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val map: @Composable (Modifier) -> Unit = { mapModifier ->
        MapArea(all, shown, selected, { selected = it }, mapModifier, if (coverageOn) spots else emptyList(), if (coverageOn) trail else emptyList(), follow = coverageOn && trip.active, cells = showCells, showRoute = showRoute)
    }
    // A wide window: the map takes the whole height and the rest stands beside it.
    if (isWide()) Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxHeight()) {
            map(Modifier.fillMaxSize())
            if (!coverageOn) MapRecord(onWarDriving, Modifier.align(Alignment.BottomStart).padding(12.dp))
        }
        Column(Modifier.width(240.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
            chips()
            info()
        }
    } else FullMap(all, shown, base, filter, { filter = it; selected = null }, sel, { selected = it }, find, { text ->
        find = text
        // One match is shown at once: its card opens in the sheet.
        val hits = shown.filter { text.length >= 2 && it.name.contains(text.trim(), ignoreCase = true) }
        selected = hits.singleOrNull()?.id
    }, onLayers = { layersOpen = true }, onNode = onNode, onSensor = onSensor, onMessage = onMessage, onWarDriving = onWarDriving,
        map = { m, control -> MapArea(all, shown, selected, { selected = it }, m, emptyList(), control = control) })
    if (choosingMap) LaunchedEffect(Unit) { choosingMap = false; PageNav.open(MePage.OFFLINE_MAP) }
    if (layersOpen) Sheet("Show on the map", { layersOpen = false }) {
        val offline by OfflineMap.state.collectAsState()
        // The Simple view lists only what can be used; the wardriving layers belong to the Advanced view.
        val advanced = SettingsView.advanced || coverageOn
        val aprsThere = aprsGateway || aprsChoice == true
        val shared by SharedMap.on.collectAsState()
        if (advanced || aprsThere) Group {
            if (advanced) {
                ListRow("Wardriving", sub = tr("Where your radio has heard others"), trailing = Trailing.Toggle(coverageOn) { History.showCoverage = it }); RowDivider(16.dp)
                ListRow("Shared map", sub = tr("Everybody's published coverage"), trailing = Trailing.Toggle(shared) { SharedMap.set(aprsContext, it) })
            }
            if (advanced) RowDivider(16.dp)
            ListRow("APRS stations", sub = tr(if (aprsThere) "Amateur radio" else "Needs an APRS gateway on the host"), enabled = aprsThere, trailing = Trailing.Toggle(aprsOn) { AprsStations.setShown(aprsContext, it); selected = null })
            if (coverageOn) {
                RowDivider(16.dp)
                ListRow("Cells", sub = tr("Where you were heard, as coloured fields"), trailing = Trailing.Toggle(showCells) { showCells = it }); RowDivider(16.dp)
                ListRow("Route", sub = tr("The latest trip"), trailing = Trailing.Toggle(showRoute) { showRoute = it })
            }
        }
        if (coverageOn && showCells) LayerChip()
        GroupTitle("The map")
        Group {
            ListRow("Offline map", leading = { Tile(Icons.Outlined.Layers) }, onClick = { layersOpen = false; choosingMap = true })
            if (advanced) { RowDivider(60.dp); ListRow("Wardriving settings", leading = { Tile(Icons.Outlined.Tune) }, trailing = Trailing.Shortcut, onClick = { layersOpen = false; onWarDriving() }) }
        }
        Legend(coverageOn, aprsOn)
        if (base.isNotEmpty() && noPosition > 0) PageNote(tr(if (noPosition == 1) "1 device has not shared a position and is not drawn." else "{0} devices have not shared a position and are not drawn.", noPosition))
        androidx.compose.foundation.layout.Spacer(Modifier.padding(top = 16.dp))
    }
}

/** Makes a raw underscore node id from the shared list readable: short leading parts are dropped and the first letter is raised. */
internal fun prettyNodeName(name: String): String {
    if (!Regex("[a-z0-9_\\-]+").matches(name) || !name.contains('_')) return name
    val parts = name.split('_', '-').filter { it.isNotEmpty() }
    val words = parts.dropWhile { it.length <= 4 && parts.indexOf(it) < parts.lastIndex }
    return words.joinToString(" ").replaceFirstChar { it.uppercase() }
}

/** Great circle distance between two map points in kilometres (haversine). */
private fun distKm(a: MapPoint, b: MapPoint): Double {
    val r = 6371.0
    val dLat = Math.toRadians(b.lat - a.lat); val dLon = Math.toRadians(b.lon - a.lon)
    val h = kotlin.math.sin(dLat / 2).let { it * it } + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * kotlin.math.sin(dLon / 2).let { it * it }
    return 2 * r * kotlin.math.asin(kotlin.math.sqrt(h))
}

/** A distance as text in metres below 1 km, else kilometres with one decimal (comma in Danish). */
private fun distText(km: Double) = if (km < 1) tr("{0} m", (km * 1000).toInt()) else tr("{0} km", String.format(java.util.Locale.US, "%.1f", km).let { if (dk.maarse.app.I18n.active == "da") it.replace('.', ',') else it })

/** The colour of a point's pin: the category colours of the design. */
internal fun pinColor(k: PKind): Color = Color(when (k) { PKind.PERSON -> Category.PEOPLE.color; PKind.REPEATER -> Category.NETWORK.color; PKind.SENSOR -> Category.SENSORS.color; PKind.APRS -> 0xFF7C3AED; PKind.NODE -> Category.APP.color })

/**
 * The map tab on a phone (mockup R7): the map fills the screen; a small bar, glass filter chips and round buttons lie on
 * top of it, and the "Nearby" sheet sits at the bottom (tap or drag it up for the list).
 */
@Composable
private fun FullMap(
    all: List<MapPoint>, shown: List<MapPoint>, base: List<MapPoint>, filter: Int, onFilter: (Int) -> Unit,
    sel: MapPoint?, onSelect: (String?) -> Unit, find: String, onFind: (String) -> Unit, onLayers: () -> Unit,
    onNode: (String) -> Unit, onSensor: (String) -> Unit, onMessage: ((String) -> Unit)?,
    onWarDriving: () -> Unit = {},
    map: @Composable (Modifier, MapControl) -> Unit,
) {
    val p = Palette.c
    val glass = p.bg.copy(alpha = 0.86f)
    val control = remember { MapControl() }
    var searching by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf(false) }
    val me = all.firstOrNull { it.id == "me" }
    val others = shown.filter { it.id != "me" }
    val near = if (me != null) others.sortedBy { distKm(me, it) } else others.sortedByDescending { it.heard }
    if (open || searching) androidx.activity.compose.BackHandler { if (searching) { searching = false; onFind("") } else open = false }
    Box(Modifier.fillMaxSize()) {
        // The map starts below the bar and the chips, so markers and their name labels never draw under them.
        var topBar by remember { mutableIntStateOf(0) }
        map(Modifier.fillMaxSize().padding(top = with(androidx.compose.ui.platform.LocalDensity.current) { topBar.toDp() }).clipToBounds(), control)
        Column(Modifier.fillMaxWidth().zIndex(1f).background(p.bg).onSizeChanged { topBar = it.height }) {
            Row(Modifier.fillMaxWidth().background(glass).heightIn(min = 52.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (searching) SearchField(find, onFind, tr("Search the map"), Modifier.weight(1f), focus = true, compact = true)
                else Text("Map", Modifier.weight(1f), style = Type.topBarTitle.copy(fontSize = 17.sp), color = p.text)
                BarIcon(if (searching) Icons.Outlined.Close else Icons.Outlined.Search, if (searching) "Close" else "Search", { if (searching) onFind("") ; searching = !searching })
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 24.dp, top = 8.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MAP_FILTERS.forEachIndexed { i, name ->
                    val on = i == filter
                    Box(Modifier.clip(Radius.pill).background(if (on) p.accent else glass).clickable { onFilter(i) }.heightIn(min = 36.dp).padding(horizontal = 11.dp), contentAlignment = Alignment.Center) {
                        Text(name, style = Type.rowSub.copy(fontWeight = FontWeight.SemiBold), color = if (on) p.onAccent else p.text, maxLines = 1)
                    }
                }
            }
            if (searching && find.length >= 2 && shown.none { it.name.contains(find.trim(), ignoreCase = true) })
                Text("Nothing found.", Modifier.padding(horizontal = 16.dp).clip(Radius.pill).background(glass).padding(horizontal = 12.dp, vertical = 6.dp), style = Type.rowSub, color = p.text)
        }
        // The sheet: "Nearby" with the nearest; open, the list or the chosen point.
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            // The record pill floats on the map at the left, level with the round buttons, and is in view whether the sheet is open or not.
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp), verticalAlignment = Alignment.Bottom) {
                MapRecord(onWarDriving)
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                if (!open) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    MapRound(Icons.Outlined.NearMe, "Find me") { control.follow() }
                    MapRound(Icons.Outlined.Layers, "Show on the map", onLayers)
                }
            }
            Column(Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(p.surface)
                .pointerInput(Unit) { detectVerticalDragGestures { _, dy -> if (dy < -6f) open = true else if (dy > 6f) open = false } }) {
                Column(Modifier.fillMaxWidth().clickable(onClickLabel = tr("Show more or less")) { open = !open }.padding(horizontal = 18.dp).padding(top = 8.dp, bottom = 12.dp)) {
                    Box(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 4.dp).clip(Radius.pill).background(p.line))
                    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Nearby", style = Type.rowTitle.copy(fontWeight = FontWeight.Bold), color = p.text)
                            val first = near.firstOrNull()
                            RawText(listOfNotNull(tr("{0} on the map", others.size), if (first != null && me != null) tr("nearest {0}, {1}", first.name, distText(distKm(me, first))) else null).joinToString(" · "),
                                style = Type.rowSub, color = p.textSub, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                            near.take(3).forEach { Box(Modifier.size(28.dp).clip(CircleShape).background(pinColor(it.kind)), contentAlignment = Alignment.Center) {
                                RawText(it.name.trimStart('~').take(1).uppercase(), style = Type.tag, color = Color.White)
                            } }
                        }
                    }
                }
                if (sel != null) PointCard(sel, onNode, onSensor, onMessage)
                if (open) Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
                    if (base.isEmpty()) EmptyScene(Scene.MAP, tr("No device shares a position yet"), tr("A device shows up here when it shares where it is (under Profile and account). Nothing is guessed."))
                    else if (near.isEmpty()) PageNote(tr("Nothing in this filter shares a position."))
                    else Group {
                        near.forEachIndexed { i, pt ->
                            ListRow(pt.name, raw = true, sub = listOfNotNull(tr(when (pt.kind) { PKind.PERSON -> "Person"; PKind.REPEATER -> "Repeater"; PKind.SENSOR -> "Sensor"; PKind.NODE -> "Device"; PKind.APRS -> "APRS station" }),
                                me?.let { distText(distKm(it, pt)) }, if (pt.heard > 0) tr("heard {0}", time(pt.heard)) else null).joinToString(" · "),
                                leading = { Box(Modifier.size(36.dp).clip(Radius.field).background(pinColor(pt.kind)), contentAlignment = Alignment.Center) { RawText(pt.name.trimStart('~').take(1).uppercase(), style = Type.rowTitle, color = Color.White) } },
                                onClick = { onSelect(pt.id); open = false })
                            if (i < near.lastIndex) RowDivider(64.dp)
                        }
                    }
                }
            }
        }
    }
}

/**
 * The easy start of a wardriving trip, always in view on the Map tab: "Record" starts it the same way as the Wardriving
 * page does (warning, permissions, equipment), and the same button stops it. Without a radio an amber line takes its place.
 */
@Composable
private fun MapRecord(onSetUp: () -> Unit, modifier: Modifier = Modifier) {
    WarDriveStartStop(modifier, radioLine = true, pill = true, startLabel = "Record", stopLabel = "Stop recording", onSetUp = onSetUp)
}

/** A round button that floats over the map. */
@Composable
private fun MapRound(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    val p = Palette.c
    Box(Modifier.size(48.dp).clip(CircleShape).background(p.surface).clickable(onClick = onClick).semantics { contentDescription = tr(label) }, contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(22.dp), tint = p.text)
    }
}

/** Where a place is on the screen. */
private interface Placement {
    /** Screen x of a longitude. */
    fun x(lon: Double): Float
    /** Screen y of a latitude. */
    fun y(lat: Double): Float
}

/** Where the points are in kilometres from a middle point, and how big a square of the grid is. */
private class View(val lat0: Double, val lon0: Double, val kmPerPx: Double, val step: Double, val w: Float, val h: Float) : Placement {
    private val kx = 111.32 * cos(Math.toRadians(lat0))
    /** Screen x of a longitude in the plain grid view. */
    override fun x(lon: Double) = (w / 2 + (lon - lon0) * kx / kmPerPx).toFloat()
    /** Screen y of a latitude in the plain grid view. */
    override fun y(lat: Double) = (h / 2 - (lat - lat0) * 110.57 / kmPerPx).toFloat()
}

/** The same on map tiles: the map view says what it shows. */
private fun placement(tiles: CarMap.View) = object : Placement {
    /** Screen x of a longitude as the tile view shows it. */
    override fun x(lon: Double) = tiles.x(lon)
    /** Screen y of a latitude as the tile view shows it. */
    override fun y(lat: Double) = tiles.y(lat)
}

/** The range walk's map: a dot in its colour for each place asked, and the repeater when it shares its position. */
@Composable
fun WalkMap(dots: List<Pair<CarMap.Geo, Color>>, repeater: Pair<String, CarMap.Geo>?, follow: Boolean, modifier: Modifier) {
    val points = repeater?.let { (name, at) -> listOf(MapPoint("repeater", name, PKind.REPEATER, at.lat, at.lon)) }.orEmpty()
    // The spots only make the map hold every dot; no cells are drawn from them.
    val spots = dots.map { History.Spot(0, (it.first.lat * 1e6).toInt(), (it.first.lon * 1e6).toInt(), 0) }
    MapArea(points, points, null, {}, modifier, spots, trail = dots.map { it.first }, follow = follow, cells = false, showRoute = false, dots = dots)
}

/**
 * The map of a message's journey: the given stops as points and [lines] between them. A stop named in [ends] is drawn
 * as a person, the others as repeaters.
 */
@Composable
fun JourneyMap(stops: List<Pair<String, CarMap.Geo>>, ends: Set<String>, lines: List<Triple<CarMap.Geo, CarMap.Geo, JourneyRules.Line>>, modifier: Modifier) {
    val points = stops.map { (name, at) -> MapPoint(name, name, if (name in ends) PKind.PERSON else PKind.REPEATER, at.lat, at.lon) }
    MapArea(points, points, null, {}, modifier, emptyList(), legs = lines)
}

/** The map: roads from the downloaded file or the internet, otherwise the plain grid. */
/** Zoom and follow from buttons outside the map. */
internal class MapControl {
    /** Scale used while the map follows the car. */
    var followScale = 12.0
    var zoom: (Boolean) -> Unit = {}
    var follow: () -> Unit = {}
    /** True while there are map tiles to steer; the plain grid has no buttons. */
    var available by mutableStateOf(false)
    var following by mutableStateOf(true)
}

/**
 * The map with its markers: the tile map when one is installed or allowed, else the plain grid; handles bubbles,
 * following and fitting.
 */
@Composable
internal fun MapArea(all: List<MapPoint>, shown: List<MapPoint>, selected: String?, onSelect: (String?) -> Unit, modifier: Modifier, spots: List<History.Spot>, trail: List<CarMap.Geo> = emptyList(), follow: Boolean = false, cells: Boolean = true, showRoute: Boolean = true, dots: List<Pair<CarMap.Geo, Color>> = emptyList(), legs: List<Triple<CarMap.Geo, CarMap.Geo, JourneyRules.Line>> = emptyList(), control: MapControl? = null, shared: Boolean = false) {
    val offline by OfflineMap.state.collectAsState()
    if (offline.installed == null && !offline.onlineOn) {
        control?.available = false
        MapCanvas(all, shown, selected, onSelect, modifier, spots, inBox = control != null, trail = trail, cells = cells, showRoute = showRoute, dots = dots, legs = legs, shared = shared)
        return
    }
    val reach = with(LocalDensity.current) { 40.dp.toPx() }
    // The members of a bubble that could not be zoomed apart: spread in a ring round their place, or listed.
    var ring by remember { mutableStateOf<List<String>>(emptyList()) }
    var listed by remember { mutableStateOf<List<String>>(emptyList()) }
    val selectedNow by rememberUpdatedState(selected)
    val shownNow by rememberUpdatedState(shown)
    val allNow by rememberUpdatedState(all)
    val density = LocalDensity.current
    val select by rememberUpdatedState(onSelect)
    var box by remember { mutableStateOf(IntSize.Zero) }
    var tapped by remember { mutableStateOf<List<String>?>(null) }
    val tiles = rememberPhoneTiles { view, x, y ->
        with(density) {
            val hit = markerAt(allNow, shownNow, selectedNow, ring, placement(view), Offset(x, y), reach)
            if (hit.bubble != null) tapped = hit.bubble else { ring = emptyList(); select(hit.id) }
        }
    }
    // A tap on a bubble zooms until its members stand apart; members of one place open as a ring or a list.
    LaunchedEffect(tapped) {
        val ids = tapped ?: return@LaunchedEffect
        val places = all.filter { it.id in ids }.map { CarMap.Geo(it.lat, it.lon) }
        val gap = with(density) { PIN_GAP.toPx() }
        if (places.isNotEmpty() && MapCluster.inseparable(places, gap)) {
            if (ids.size <= MapCluster.RING_MAX) ring = ids else listed = ids
        } else if (places.isNotEmpty()) {
            val (centre, mpp) = MapCluster.fit(places, box.width.toFloat(), box.height.toFloat(), with(density) { 56.dp.toPx() }, with(density) { 130.dp.toPx() })
            tiles.moved = true
            ring = emptyList()
            tiles.map.look(CarMap.View(centre, mpp, box.width / 2f, box.height / 2f), 0f, 0f, 0f, 0f)
        }
        tapped = null
    }
    // Zooming changes who stands where: an open ring is closed.
    LaunchedEffect(tiles.camera?.metresPerPixel, selected) { ring = emptyList() }
    BubbleList(all, listed, { listed = emptyList() }) { listed = emptyList(); select(it) }
    // Until the person moves the map, it holds all the points (the whole of Denmark without any).
    // During a trip the map follows the car, like a navigation map, until the person moves it.
    val here = if (follow) trail.lastOrNull() else null
    LaunchedEffect(tiles.ready, box, here) {
        if (here == null || !tiles.ready || tiles.moved || box.width == 0) return@LaunchedEffect
        tiles.map.look(CarMap.View(here, control?.followScale ?: 12.0, box.width / 2f, box.height / 2f), 0f, 0f, 0f, 0f)
    }
    LaunchedEffect(tiles.ready, box, all.map { it.lat to it.lon }, spots.size) {
        if (here != null || !tiles.ready || tiles.moved || box.width == 0) return@LaunchedEffect
        val points = all + spots.map { MapPoint("spot", "", PKind.NODE, it.latE6 / 1e6, it.lonE6 / 1e6) }
        val fit = if (points.isEmpty()) View(56.2, 10.4, 420.0 / box.width, 50.0, box.width.toFloat(), box.height.toFloat())
        else makeView(points, box.width.toFloat(), box.height.toFloat())
        tiles.map.look(CarMap.View(CarMap.Geo(fit.lat0, fit.lon0), fit.kmPerPx * 1000, box.width / 2f, box.height / 2f), 0f, 0f, 0f, 0f)
    }
    val showing = remember(tiles.changes) { tiles.map.showing }
    if (control != null) {
        /** Moves the tile map to [at] at the given metres per pixel. */
        fun look(at: CarMap.Geo, scale: Double) = tiles.map.look(CarMap.View(at, scale, box.width / 2f, box.height / 2f), 0f, 0f, 0f, 0f)
        control.available = tiles.ready && showing
        control.zoom = { closer ->
            val factor = if (closer) 0.5 else 2.0
            val following = here != null && !tiles.moved
            if (following) { control.followScale = (control.followScale * factor).coerceIn(0.5, 2000.0); look(here!!, control.followScale) }
            else tiles.camera?.let { look(it.center, it.metresPerPixel * factor) }
        }
        control.follow = {
            // Without a trip nothing is followed: the look must stay, or the fit of all the points undoes it at once.
            tiles.moved = here == null
            val at = here ?: trail.lastOrNull() ?: all.firstOrNull { it.id == "me" }?.let { CarMap.Geo(it.lat, it.lon) }
            if (at != null) look(at, control.followScale)
        }
        LaunchedEffect(tiles.camera) { control.following = !tiles.moved }
    }
    val frame = if (control != null) modifier else modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
    Box(frame.onSizeChanged { box = it }) {
        AndroidView({ tiles.map.view.keepGesturesFromScrollingParents() }, Modifier.fillMaxSize())
        val camera = tiles.camera
        if (showing && camera != null) MapCanvas(all, shown, selected, onSelect, Modifier.fillMaxSize(), spots, camera, tiles.map.credit(), trail = trail, cells = cells, showRoute = showRoute, dots = dots, legs = legs, shared = shared, ring = ring)
        // No tiles (yet): the plain grid covers the empty map view.
        else MapCanvas(all, shown, selected, onSelect, Modifier.fillMaxSize(), spots, inBox = true, trail = trail, cells = cells, showRoute = showRoute, dots = dots, legs = legs, shared = shared)
    }
}

/** The width of a pin: pins closer than this are gathered into one bubble. */
private val PIN_GAP = 28.dp

/** A bubble: its members, the middle of their places, and where it is drawn (aside only when a pin would hide it). */
private class Bubble(val ids: List<String>, val at: Offset, val draw: Offset)

/** Where each pin stands and which pins are gathered into bubbles. */
private class Layout(val spots: Map<String, Offset>, val bubbles: List<Bubble>)

/** Places the pins and gathers those that stand closer than a pin apart into bubbles, spreading an open ring. */
private fun Density.layout(all: List<MapPoint>, shown: List<MapPoint>, selected: String?, ring: List<String>, place: Placement): Layout {
    val gap = PIN_GAP.toPx()
    val spots = all.associate { it.id to Offset(place.x(it.lon), place.y(it.lat)) }.toMutableMap()
    // You, the chosen point and APRS stations always stand on their own, at their own place.
    val gathered = shown.filter { it.id != "me" && it.id != selected && it.id !in ring && it.kind != PKind.APRS }
    val markers = MapCluster.cluster(gathered.map { MapCluster.Pin(it.id, spots.getValue(it.id).x, spots.getValue(it.id).y) }, gap)
    val own = all.filter { (it.id == "me" || it.id == selected) && it in shown }.map { spots.getValue(it.id) }
    val bubbles = markers.filter { it.ids.size > 1 }.map { m ->
        val at = Offset(m.x, m.y)
        val hidden = own.firstOrNull { abs(it.x - at.x) < gap && at.y - it.y > -gap * 1.7f && at.y - it.y < gap }
        Bubble(m.ids, at, if (hidden == null) at else Offset(hidden.x + gap * 1.3f, at.y))
    }
    if (ring.isNotEmpty()) {
        val members = ring.filter { it in spots }
        val mid = Offset(members.map { spots.getValue(it).x }.average().toFloat(), members.map { spots.getValue(it).y }.average().toFloat())
        // The tip of a pin stands on the ring, its head above: the whole ring hangs a little lower.
        members.zip(MapCluster.ring(members.size, gap * 1.4f)).forEach { (id, o) -> spots[id] = Offset(mid.x + o.first, mid.y + o.second + gap) }
    }
    return Layout(spots, bubbles)
}

/** What a tap hit: a pin's id, a bubble's members, or nothing. */
private class Hit(val id: String? = null, val bubble: List<String>? = null)

/**
 * What a tap hits: the nearest pin outside bubbles within [reach] (measured at the pin's head, above its place; for
 * "me" at the place) or the nearest bubble within 28 dp of where it is drawn, whichever is closer; the bubble wins a
 * tie. With neither, a [Hit] with nothing in it.
 */
private fun Density.markerAt(all: List<MapPoint>, shown: List<MapPoint>, selected: String?, ring: List<String>, place: Placement, tap: Offset, reach: Float): Hit {
    val l = layout(all, shown, selected, ring, place)
    val up = PIN_GAP.toPx()
    val inBubble = l.bubbles.flatMap { it.ids }.toSet()
    /** Distance from the tap to a pin's head in pixels. */
    fun dist(p: MapPoint) = l.spots.getValue(p.id).let { hypot(it.x - tap.x, it.y - (if (p.id == "me") 0f else up) - tap.y) }
    val pin = shown.filter { it.id !in inBubble }.minByOrNull { dist(it) }?.takeIf { dist(it) < reach }
    /** Distance from the tap to where a bubble is drawn. */
    fun dist(b: Bubble) = hypot(b.draw.x - tap.x, b.draw.y - tap.y)
    val bubble = l.bubbles.minByOrNull { dist(it) }?.takeIf { dist(it) < 28.dp.toPx() }
    return if (bubble != null && (pin == null || dist(bubble) <= dist(pin))) Hit(bubble = bubble.ids) else Hit(id = pin?.id)
}

/** The members of one place, when there are too many for a ring. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun BubbleList(all: List<MapPoint>, ids: List<String>, onClose: () -> Unit, onPick: (String) -> Unit) {
    if (ids.isEmpty()) return
    val members = all.filter { it.id in ids }.sortedBy { it.name.lowercase() }
    Sheet(tr("{0} devices here", members.size), onClose, rawTitle = true) {
        Group {
            members.forEachIndexed { i, pt ->
                ListRow(pt.name, raw = true, sub = tr(when (pt.kind) { PKind.PERSON -> "Person"; PKind.REPEATER -> "Repeater"; PKind.SENSOR -> "Sensor"; PKind.NODE -> "Device"; PKind.APRS -> "APRS station" }),
                    leading = { Box(Modifier.size(36.dp).clip(Radius.field).background(pinColor(pt.kind)), contentAlignment = Alignment.Center) { RawText(pt.name.trimStart('~').take(1).uppercase(), style = Type.rowTitle, color = Color.White) } },
                    onClick = { onPick(pt.id) })
                if (i < members.lastIndex) RowDivider(64.dp)
            }
        }
        androidx.compose.foundation.layout.Spacer(Modifier.padding(top = 16.dp))
    }
}

/** The plain grid view that fits the points, ignoring APRS stations and far outliers. */
private fun makeView(points: List<MapPoint>, w: Float, h: Float): View {
    // APRS stations come from all over the world: they never decide where the map looks.
    val points = points.filter { it.kind != PKind.APRS && !(it.lat == 0.0 && it.lon == 0.0) }.let { ps ->
        // One far-away point (a bad fix, a spot from another country) must not zoom the map out to the whole world:
        // keep what lies within about 300 km of the middle of the points, unless that would leave nothing.
        if (ps.size < 3) ps else {
            val mLat = ps.map { it.lat }.sorted()[ps.size / 2]; val mLon = ps.map { it.lon }.sorted()[ps.size / 2]
            ps.filter { kotlin.math.abs(it.lat - mLat) < 2.7 && kotlin.math.abs(it.lon - mLon) < 2.7 / max(cos(Math.toRadians(mLat)), 0.2) }.ifEmpty { ps }
        }
    }
    if (points.isEmpty() || w <= 0f) return View(0.0, 0.0, 1.0, 1.0, w, h)
    val latMin = points.minOf { it.lat }; val latMax = points.maxOf { it.lat }
    val lonMin = points.minOf { it.lon }; val lonMax = points.maxOf { it.lon }
    val lat0 = (latMin + latMax) / 2; val lon0 = (lonMin + lonMax) / 2
    val kx = 111.32 * cos(Math.toRadians(lat0))
    // At least 2 km across so a single point does not fill the map; 20 % room around the edge.
    val spanX = max((lonMax - lonMin) * kx, 2.0) * 1.4
    val spanY = max((latMax - latMin) * 110.57, 2.0 * h / w) * 1.4
    val kmPerPx = max(spanX / w, spanY / h)
    val kmWide = kmPerPx * w
    val step = NICE_KM.firstOrNull { kmWide / it <= 8 } ?: NICE_KM.last()
    return View(lat0, lon0, kmPerPx, step, w, h)
}

/** A grid distance as text in metres or kilometres. */
private fun kmText(km: Double) = if (km < 1) "${(km * 1000).toInt()} m" else if (km == floor(km)) "${km.toInt()} km" else "$km km"

/**
 * Draws the map layers on a canvas (grid or over tiles): route, shared and own coverage hexagons, journey legs, walk
 * dots, rough position circles, bubbles, pins and names; without tiles it also handles taps.
 */
@Composable
private fun MapCanvas(
    all: List<MapPoint>, shown: List<MapPoint>, selected: String?, onSelect: (String?) -> Unit, modifier: Modifier = Modifier,
    spots: List<History.Spot> = emptyList(),
    /** Drawn over map tiles that show this part of the world: no ground, no grid, and the map handles touches. */
    tiles: CarMap.View? = null,
    credit: String = "",
    /** The caller's box already gives the margin and the rounded corners. */
    inBox: Boolean = false,
    /** The route driven this trip. */
    trail: List<CarMap.Geo> = emptyList(),
    /** The wardriving layers can be switched off one by one, so the map underneath can be read. */
    cells: Boolean = true,
    showRoute: Boolean = true,
    /** The range walk's dots. */
    dots: List<Pair<CarMap.Geo, Color>> = emptyList(),
    /** The parts of a message's journey. */
    legs: List<Triple<CarMap.Geo, CarMap.Geo, JourneyRules.Line>> = emptyList(),
    /** Draw everybody's fields from the server under one's own. */
    shared: Boolean = false,
    /** The members of a bubble that stand in a ring round their place. */
    ring: List<String> = emptyList(),
) {
    val measurer = rememberTextMeasurer()
    val cs = MaterialTheme.colorScheme
    val grid = cs.outlineVariant
    val ink = cs.onSurface
    val muted = cs.onSurfaceVariant
    val primary = cs.primary
    val teal = SensorColors.teal
    val red = cs.error
    val amber = Amber
    val label = TextStyle(fontSize = 11.sp, color = ink, fontWeight = FontWeight.SemiBold)
    val small = TextStyle(fontSize = 10.sp, color = muted)
    val colours = all.filter { it.kind == PKind.PERSON }.associate { it.id to avatarColor(it.id) }
    var box by remember { mutableStateOf(Size.Zero) }
    // The plain grid cannot be zoomed: a bubble opens as a ring (members of one place) or as a list.
    var ownRing by remember { mutableStateOf<List<String>>(emptyList()) }
    var listed by remember { mutableStateOf<List<String>>(emptyList()) }
    val open = if (tiles != null) ring else ownRing
    LaunchedEffect(selected) { ownRing = emptyList() }
    BubbleList(all, listed, { listed = emptyList() }) { listed = emptyList(); onSelect(it) }
    // The saved points say which repeater and how well it heard us; the spots also hold what was heard without a trip.
    val context = androidx.compose.ui.platform.LocalContext.current
    val measured = remember(spots) {
        spots.map { Coverage.Meas(it.t, CarMap.Geo(it.latE6 / 1e6, it.lonE6 / 1e6), null, it.snr.takeIf { s -> s != CarMap.SILENT }, null) } +
            (if (spots.isEmpty()) emptyList() else Mapping.store(context).all().map { Coverage.Meas(it.t, CarMap.Geo(it.lat, it.lon), it.node, it.snr, it.snrUp) })
    }
    val colourOf = (measured.map { it.node }.distinct().map { Coverage.Fill.NODE to it } + Coverage.Fill.entries.map { it to null })
        .associateWith { coverageColor(it.first, it.second) }
    // The view also holds the coverage spots, so they are all on the map.
    val sharedAnswer by SharedMap.answer.collectAsState()
    val sharedColour = (sharedAnswer.fields.map { it.node }.distinct().map { Coverage.Fill.NODE to it } + Coverage.Fill.entries.map { it to null })
        .associateWith { coverageColor(it.first, it.second) }
    val view = remember(all, spots, box) { makeView(all + spots.map { MapPoint("spot", "", PKind.NODE, it.latE6 / 1e6, it.lonE6 / 1e6) }, box.width, box.height) }
    val frame = if (tiles != null) modifier
    else (if (inBox) modifier else modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)))
        .background(cs.surfaceContainerHigh)
        .pointerInput(shown, view, selected, ownRing) {
            detectTapGestures { tap ->
                val hit = markerAt(all, shown, selected, ownRing, view, tap, 40.dp.toPx())
                val members = hit.bubble
                if (members == null) { ownRing = emptyList(); onSelect(hit.id) }
                else if (members.size <= MapCluster.RING_MAX && MapCluster.inseparable(all.filter { it.id in members }.map { CarMap.Geo(it.lat, it.lon) }, PIN_GAP.toPx())) ownRing = members
                else listed = members
            }
        }
    val place: Placement = if (tiles != null) placement(tiles) else view
    Canvas(frame.onSizeChanged { box = Size(it.width.toFloat(), it.height.toFloat()) }) {
        // The grid: lines at whole steps, so a square is one step wide.
        val stepPx = if (tiles != null) 0f else (view.step / view.kmPerPx).toFloat()
        if (stepPx > 4f) {
            val kx = 111.32 * cos(Math.toRadians(view.lat0))
            /** A remainder that is never negative. */
            fun pm(v: Double, m: Double) = ((v % m) + m) % m
            val offX = pm(view.lon0 * kx, view.step) / view.kmPerPx
            val offY = pm(view.lat0 * 110.57, view.step) / view.kmPerPx
            var x = (((size.width / 2 - offX) % stepPx) + stepPx).toFloat() % stepPx
            while (x < size.width) { drawLine(grid, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx()); x += stepPx }
            var y = (((size.height / 2 + offY) % stepPx) + stepPx).toFloat() % stepPx
            while (y < size.height) { drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx()); y += stepPx }
        }
        if (tiles == null) drawText(measurer, tr("Offline grid · 1 square ≈ {0}", kmText(view.step)), Offset(8.dp.toPx(), size.height - 18.dp.toPx()), small)
        else if (credit.isNotEmpty()) {
            val lay = measurer.measure(credit, small)
            drawRect(cs.surface.copy(alpha = 0.8f), Offset(4.dp.toPx(), size.height - lay.size.height - 8.dp.toPx()), Size(lay.size.width + 8.dp.toPx(), lay.size.height + 4.dp.toPx()))
            drawText(lay, topLeft = Offset(8.dp.toPx(), size.height - lay.size.height - 6.dp.toPx()))
        }
        // The route driven, under the cells.
        if (showRoute && trail.size >= 2) {
            val line = androidx.compose.ui.graphics.Path().apply { trail.forEachIndexed { i, g -> if (i == 0) moveTo(place.x(g.lon), place.y(g.lat)) else lineTo(place.x(g.lon), place.y(g.lat)) } }
            val round = Stroke(width = 7.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
            drawPath(line, cs.surface.copy(alpha = 0.8f), style = round)
            drawPath(line, primary, style = Stroke(width = 3.5.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
        }
        // The shared map: everybody's published fields, under one's own and painted more faintly.
        if (shared) {
            val mpp = if (tiles != null) tiles.metresPerPixel else view.kmPerPx * 1000
            // Both axes are close to linear over a screen, so two samples give the bounds.
            val x0 = place.x(10.0); val perLon = place.x(11.0) - x0
            val y0 = place.y(56.0); val perLat = y0 - place.y(57.0)
            if (perLon > 0 && perLat > 0) SharedMap.want(context, 56.0 + (y0 - size.height) / perLat, 10.0 - x0 / perLon,
                56.0 + y0 / perLat, 10.0 + (size.width - x0) / perLon, CarMap.cellRadius(mpp, 14.dp.toPx()))
            val radiusPx = (sharedAnswer.radiusM / mpp).toFloat()
            val now = System.currentTimeMillis()
            if (radiusPx >= 1f) for (field in sharedAnswer.fields) {
                val cell = SharedMap.fill(field, MapLayer.current, now) ?: continue
                val cx = place.x(cell.centre.lon); val cy = place.y(cell.centre.lat)
                if (cx < -radiusPx || cx > size.width + radiusPx || cy < -radiusPx || cy > size.height + radiusPx) continue
                val hex = androidx.compose.ui.graphics.Path().apply {
                    for (k in 0 until 6) {
                        val a = Math.PI / 3 * k + Math.PI / 6
                        val px = cx + (radiusPx * 0.96f * cos(a)).toFloat(); val py = cy + (radiusPx * 0.96f * kotlin.math.sin(a)).toFloat()
                        if (k == 0) moveTo(px, py) else lineTo(px, py)
                    }
                    close()
                }
                val colour = sharedColour[cell.fill to cell.node] ?: continue
                drawPath(hex, colour.copy(alpha = colour.alpha * 0.32f))
                drawPath(hex, colour.copy(alpha = colour.alpha * 0.75f), style = Stroke(1.dp.toPx()))
            }
        }
        // Coverage: hexagons, the same fields and layers as in the web client (see Coverage).
        if (cells && spots.isNotEmpty()) {
            val mpp = if (tiles != null) tiles.metresPerPixel else view.kmPerPx * 1000
            val radiusM = CarMap.cellRadius(mpp, 14.dp.toPx())
            val radiusPx = (radiusM / mpp).toFloat()
            for (cell in Coverage.cells(measured, MapLayer.current, radiusM, System.currentTimeMillis())) {
                val cx = place.x(cell.centre.lon); val cy = place.y(cell.centre.lat)
                if (cx < -radiusPx || cx > size.width + radiusPx || cy < -radiusPx || cy > size.height + radiusPx) continue
                val hex = androidx.compose.ui.graphics.Path().apply {
                    for (k in 0 until 6) {
                        val a = Math.PI / 3 * k + Math.PI / 6
                        val px = cx + (radiusPx * 0.96f * cos(a)).toFloat(); val py = cy + (radiusPx * 0.96f * kotlin.math.sin(a)).toFloat()
                        if (k == 0) moveTo(px, py) else lineTo(px, py)
                    }
                    close()
                }
                // See-through, so roads and names stay readable; a thin edge keeps each cell visible.
                val colour = colourOf.getValue(cell.fill to cell.node)
                drawPath(hex, colour.copy(alpha = colour.alpha * 0.38f))
                drawPath(hex, colour.copy(alpha = colour.alpha * 0.85f), style = Stroke(1.dp.toPx()))
            }
        }
        // A message's journey: solid for radio, blue dots for the internet, grey dashes past stops with no position.
        for ((from, to, kind) in legs) {
            val a = Offset(place.x(from.lon), place.y(from.lat)); val b = Offset(place.x(to.lon), place.y(to.lat))
            val dash = when (kind) {
                JourneyRules.Line.RADIO -> null
                JourneyRules.Line.INTERNET -> androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(1f, 9.dp.toPx()))
                JourneyRules.Line.UNKNOWN_BETWEEN -> androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 8.dp.toPx()))
            }
            val colour = when (kind) { JourneyRules.Line.RADIO -> primary; JourneyRules.Line.INTERNET -> Color(0xFF3F72D0); JourneyRules.Line.UNKNOWN_BETWEEN -> muted }
            drawLine(cs.surface.copy(alpha = 0.8f), a, b, 7.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(colour, a, b, (if (kind == JourneyRules.Line.INTERNET) 5 else 4).dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round, dash)
        }
        // The range walk: a dot where the repeater was asked, with a white edge so it stands out on any map.
        for ((g, colour) in dots) {
            val c = Offset(place.x(g.lon), place.y(g.lat))
            drawCircle(Color.White, 8.dp.toPx(), c)
            drawCircle(colour, 6.5.dp.toPx(), c)
        }
        // A friend who shares roughly is somewhere inside a circle, not at its centre.
        val rough = mutableListOf<Pair<Offset, Float>>()
        for (p in all) {
            if (p.radiusM <= 0.0 || p !in shown) continue
            val mpp = if (tiles != null) tiles.metresPerPixel else view.kmPerPx * 1000
            val c = Offset(place.x(p.lon), place.y(p.lat)); val rr = (p.radiusM / mpp).toFloat()
            if (rr < 9.dp.toPx()) continue
            drawCircle(primary.copy(alpha = 0.10f), rr, c)
            drawCircle(primary.copy(alpha = 0.55f), rr, c, style = Stroke(1.5.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 8f))))
            rough += c to rr
        }
        // Dim the points the filter hides, draw the rest on top.
        val order = all.sortedBy { it.id == selected }
        // A name is only written where no other name already is, so a crowd of nodes stays readable.
        val taken = mutableListOf<androidx.compose.ui.geometry.Rect>()
        // Few names when zoomed out, more when zoomed in; a name that is only a guess (starts with ~) waits for the zoom.
        val labelMpp = if (tiles != null) tiles.metresPerPixel else view.kmPerPx * 1000
        val zoomedIn = labelMpp < 40.0
        val maxLabels = if (zoomedIn) 14 else 4
        var labels = 0
        val layout = layout(all, shown, selected, open, place)
        val spots = layout.spots
        val inBubble = layout.bubbles.flatMapTo(HashSet()) { it.ids }
        // Bubbles first: names keep clear of them, and pins that stand on their own lie on top.
        for (b in layout.bubbles) {
            val members = all.filter { it.id in b.ids }
            val c = b.draw
            if (c.x < -40.dp.toPx() || c.x > size.width + 40.dp.toPx() || c.y < -40.dp.toPx() || c.y > size.height + 40.dp.toPx()) continue
            val r = (if (b.ids.size > 99) 20 else 17).dp.toPx()
            val alarm = members.any { it.kind == PKind.SENSOR && it.state == 2 }
            val quiet = !alarm && members.any { it.kind == PKind.SENSOR && it.state == 1 }
            if (b.draw != b.at) { drawLine(Color.White, b.at, c, 3.dp.toPx()); drawLine(ink, b.at, c, 1.dp.toPx()); drawCircle(ink, 2.5.dp.toPx(), b.at) }
            drawCircle(Color.Black.copy(alpha = 0.25f), r + 2.dp.toPx(), c + Offset(0f, 1.5.dp.toPx()))
            drawCircle(if (alarm) red else cs.surface, r, c)
            // The ring shows the kinds inside, each with its share.
            var from = -90f
            for ((kind, of) in members.groupBy { it.kind }.entries.sortedBy { it.key }) {
                val sweep = 360f * of.size / members.size
                val inner = r - 2.dp.toPx()
                drawArc(pinColor(kind), from, sweep, false, Offset(c.x - inner, c.y - inner), Size(inner * 2, inner * 2), style = Stroke(4.dp.toPx()))
                from += sweep
            }
            if (alarm || quiet) drawCircle(if (alarm) red else amber, r + 3.dp.toPx(), c, style = Stroke(2.5.dp.toPx()))
            val count = measurer.measure(b.ids.size.toString(), label.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (alarm) cs.onError else ink))
            drawText(count, topLeft = Offset(c.x - count.size.width / 2f, c.y - count.size.height / 2f))
            taken += androidx.compose.ui.geometry.Rect(c, r + 3.dp.toPx())
        }
        // An opened ring: thin lines from the place its members share.
        if (open.isNotEmpty()) {
            val members = all.filter { it.id in open }
            val mid = Offset(members.map { place.x(it.lon) }.average().toFloat(), members.map { place.y(it.lat) }.average().toFloat())
            for (m in members) { val to = spots.getValue(m.id); drawLine(Color.White, mid, to, 3.dp.toPx()); drawLine(ink, mid, to, 1.dp.toPx()) }
            drawCircle(Color.White, 5.dp.toPx(), mid); drawCircle(ink, 3.dp.toPx(), mid)
        }
        // The chosen pin keeps its name: its boxes are reserved first, so the names of the others give way to it.
        all.firstOrNull { it.id == selected && it.id != "me" && it.kind != PKind.APRS && it in shown }?.let { sp ->
            val c = spots[sp.id] ?: Offset(place.x(sp.lon), place.y(sp.lat))
            if (c.x in 0f..size.width && c.y in 0f..size.height) {
                val lay = measurer.measure(sp.name.take(18), label.copy(fontWeight = FontWeight.Bold), overflow = TextOverflow.Ellipsis, maxLines = 1,
                    constraints = androidx.compose.ui.unit.Constraints(maxWidth = 140.dp.toPx().toInt()))
                val r = 15.dp.toPx()
                taken += androidx.compose.ui.geometry.Rect(Offset(c.x - lay.size.width / 2f, c.y + 3.dp.toPx()), androidx.compose.ui.geometry.Size(lay.size.width.toFloat(), lay.size.height.toFloat())).inflate(2.dp.toPx())
                taken += androidx.compose.ui.geometry.Rect(Offset(c.x - 14.dp.toPx(), c.y - r * 2.1f - r), androidx.compose.ui.geometry.Size(28.dp.toPx(), r * 2f + 6.dp.toPx())).inflate(2.dp.toPx())
            }
        }
        for (p in order) {
            val on = p in shown
            if (p.id in inBubble) continue
            val c = spots[p.id] ?: Offset(place.x(p.lon), place.y(p.lat))
            // What the filter hides is only a faint dot at its place, so it adds no clutter.
            if (!on && p.kind != PKind.APRS && p.id != "me") { drawCircle(pinColor(p.kind).copy(alpha = 0.3f), 3.5.dp.toPx(), c); continue }
            val a = if (on) 1f else 0.18f
            val big = p.id == selected
            // You: a blue dot with a white ring. APRS: a violet diamond. Everything else: a drop pin in its category colour.
            if (p.id == "me") {
                drawCircle(Color.White.copy(alpha = a), 9.dp.toPx(), c)
                drawCircle(Color(0xFF3B82F6).copy(alpha = a), 6.5.dp.toPx(), c)
                continue
            }
            if (p.kind == PKind.APRS) {
                val r = 7.dp.toPx()
                val d = Path().apply { moveTo(c.x, c.y - r - 2.dp.toPx()); lineTo(c.x + r + 2.dp.toPx(), c.y); lineTo(c.x, c.y + r + 2.dp.toPx()); lineTo(c.x - r - 2.dp.toPx(), c.y); close() }
                drawPath(d, AprsViolet.copy(alpha = a)); drawPath(d, Color.White.copy(alpha = a), style = Stroke(1.5.dp.toPx()))
                continue
            }
            val r = (if (big) 15 else 13).dp.toPx()
            val head = Offset(c.x, c.y - r * 2.1f)
            val fill = (if (p.kind == PKind.SENSOR && p.state == 2) red else if (p.kind == PKind.SENSOR && p.state == 1) amber else pinColor(p.kind)).copy(alpha = a)
            val drop = Path().apply {
                // A circle with a point at the bottom, the tip on the place itself.
                moveTo(c.x, c.y)
                lineTo(c.x - r * 0.62f, head.y + r * 0.78f)
                arcTo(androidx.compose.ui.geometry.Rect(head, r), 140f, 260f, false)
                close()
            }
            drawPath(drop, fill)
            drawPath(drop, Color.White.copy(alpha = 0.9f * a), style = Stroke(1.5.dp.toPx()))
            // The glyph: a person, an antenna or a sensor, in white.
            val g = Color.White.copy(alpha = a); val u = r / 13f
            when (p.kind) {
                PKind.PERSON -> {
                    drawCircle(g, 3.2f * u, Offset(head.x, head.y - 3f * u), style = Stroke(1.6f * u))
                    drawArc(g, 200f, 140f, false, Offset(head.x - 6f * u, head.y + 2f * u), Size(12f * u, 10f * u), style = Stroke(1.6f * u))
                }
                PKind.REPEATER -> {
                    drawLine(g, Offset(head.x, head.y - 1f * u), Offset(head.x, head.y + 6f * u), 1.8f * u)
                    drawCircle(g, 1.8f * u, Offset(head.x, head.y - 2f * u))
                    drawArc(g, 200f, 140f, false, Offset(head.x - 5f * u, head.y - 7f * u), Size(10f * u, 10f * u), style = Stroke(1.5f * u))
                }
                PKind.SENSOR -> {
                    drawCircle(g, 2.2f * u, head)
                    drawCircle(g, 5.5f * u, head, style = Stroke(1.5f * u))
                }
                else -> drawCircle(g, 3f * u, head)
            }
            if (big) drawCircle(primary, 5.dp.toPx(), c, style = Stroke(2.dp.toPx()))
            // The name under the pin, in bold with a dark edge so it reads on any map. No name for a point outside the
            // picture (the room left for it would be millions of pixels, which text layout cannot take).
            if (on && c.x >= 0f && c.x <= size.width && c.y >= 0f && c.y <= size.height) {
                val name = p.name.take(18)
                val lay = measurer.measure(name, label.copy(fontWeight = FontWeight.Bold, color = Color.White, shadow = androidx.compose.ui.graphics.Shadow(Color.Black, Offset(0f, 1f), 4f)), overflow = TextOverflow.Ellipsis, maxLines = 1,
                    constraints = androidx.compose.ui.unit.Constraints(maxWidth = 140.dp.toPx().toInt()))
                val at = Offset(c.x - lay.size.width / 2f, c.y + 3.dp.toPx())
                val box = androidx.compose.ui.geometry.Rect(at, androidx.compose.ui.geometry.Size(lay.size.width.toFloat(), lay.size.height.toFloat())).inflate(2.dp.toPx())
                val guess = p.name.startsWith("~")
                val pinBox = androidx.compose.ui.geometry.Rect(Offset(c.x - 14.dp.toPx(), head.y - r), androidx.compose.ui.geometry.Size(28.dp.toPx(), r * 2f + 6.dp.toPx())).inflate(2.dp.toPx())
                val room = taken.none { it.overlaps(box) || it.overlaps(pinBox) }
                if (big || (room && labels < maxLabels && (!guess || zoomedIn))) {
                    taken += box; taken += pinBox; if (!big) labels++
                    // A dark ground, so a name never runs into a town name of the map below.
                    drawRoundRect(Color(0xB0000000), box.topLeft, box.size, androidx.compose.ui.geometry.CornerRadius(6.dp.toPx()))
                    drawText(lay, topLeft = at)
                } else taken += pinBox
                if (p.kind == PKind.SENSOR && p.value.isNotBlank()) {
                    val v = measurer.measure(p.value, small)
                    drawText(v, topLeft = Offset(c.x - v.size.width / 2f, at.y + lay.size.height))
                }
            }
        }
        // The notes of the rough positions last, on top or under the circle, wherever no name or pin is.
        for ((c, rr) in rough) {
            val note = measurer.measure(tr("Rough position"), small.copy(color = Color.White))
            for (edge in listOf(c.y - rr, c.y + rr)) {
                val at = Offset(c.x - note.size.width / 2f, edge - note.size.height / 2f)
                val box = androidx.compose.ui.geometry.Rect(at - Offset(4.dp.toPx(), 1.dp.toPx()), Size(note.size.width + 8.dp.toPx(), note.size.height + 2.dp.toPx()))
                if (box.left < 0f || box.top < 0f || box.right > size.width || box.bottom > size.height || taken.any { it.overlaps(box) }) continue
                taken += box
                drawRoundRect(Color(0xB0000000), box.topLeft, box.size, androidx.compose.ui.geometry.CornerRadius(6.dp.toPx()))
                drawText(note, topLeft = at)
                break
            }
        }
    }
}

/** The card of the chosen point on the map, with buttons to write to or open the node; APRS stations are read only. */
@Composable
internal fun PointCard(p: MapPoint, onNode: (String) -> Unit, onSensor: (String) -> Unit, onMessage: ((String) -> Unit)?) {
    if (p.kind == PKind.APRS) {
        // An amateur radio station the gateway heard: read only, there is no one in Må:rse to open or write to.
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(Radius.card).background(Palette.c.surface).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(p.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(tr("APRS station"), if (p.state == 1) tr("Heard over amateur radio") else tr("Heard on the APRS internet"), tr("heard {0}", time(p.heard))).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (p.value.isNotBlank()) Text(p.value)
        }
        return
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(Radius.card).background(Palette.c.surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // Our own point has no one to write to or open: its card only says where the position comes from.
            val own = p.id == "me"
            Avatar(if (own) tr("You") else p.name, p.id, 44.dp)
            Column(Modifier.weight(1f)) {
                Text(p.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val kind = when (p.kind) { PKind.PERSON -> "Person"; PKind.REPEATER -> "Repeater"; PKind.SENSOR -> "Sensor"; PKind.NODE -> "Device"; PKind.APRS -> "APRS station" }
                Text(if (own) p.value else listOfNotNull(kind, if (p.kind == PKind.SENSOR) p.value.ifBlank { null } else hopsText(p.hops), if (p.heard > 0) tr("heard {0}", time(p.heard)) else null).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // A friend chooses how exactly they share where they are.
                if (!own && p.kind == PKind.PERSON && p.value.isNotBlank()) Text(p.value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            if (p.kind != PKind.SENSOR) snrOf(p.id)?.let { SignalBars(it) }
        }
        if (p.id != "me") Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val message = onMessage
            val open = { if (p.kind == PKind.SENSOR) onSensor(p.id) else onNode(p.id) }
            if (message != null && p.kind == PKind.PERSON) {
                PrimaryButton("Write message", { message("dm:" + p.id) }, Modifier.weight(1f))
                SecondaryButton("Open contact", open, Modifier.weight(1f))
            } else PrimaryButton(when (p.kind) { PKind.SENSOR -> "Open sensor"; PKind.REPEATER -> "Open repeater"; PKind.PERSON -> "Open contact"; else -> "Open radio" }, open, Modifier.weight(1f))
        }
    }
}

/** The legend under the map: coverage keys when on, and the kinds of markers. */
@Composable
internal fun Legend(coverage: Boolean = false, aprs: Boolean = false) {
    FlowRow(Modifier.padding(horizontal = 24.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (coverage) for ((fill, name) in layerKeys(MapLayer.current)) LegendItem(coverageColor(fill), false, name)
        LegendItem(pinColor(PKind.PERSON), true, "Person")
        LegendItem(pinColor(PKind.REPEATER), true, "Repeater")
        LegendItem(pinColor(PKind.NODE), true, "Device")
        LegendItem(pinColor(PKind.SENSOR), true, "Sensor")
        if (aprs) LegendItem(AprsViolet, false, "APRS station")
    }
}

/** One entry of the map legend: a round or square colour mark and its name. */
@Composable
private fun LegendItem(color: Color, round: Boolean, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(10.dp).clip(if (round) RoundedCornerShape(50) else RoundedCornerShape(3.dp)).background(color))
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
    }
}

/** The violet of the APRS station marker. */
private val AprsViolet = Color(0xFF7C3AED)

/** How far from the shown point someone may really be, by what they chose to share (see PRECISION). */
private fun shareRadius(prec: Int) = when (prec) { 1 -> 10_000.0; 2 -> 1_000.0; else -> 0.0 }

/** What a friend shares, in words. */
private fun sharedHow(prec: Int) = when (prec) {
    3 -> tr("Shares their exact position")
    2 -> tr("Shares roughly where they are (about 1 km)")
    1 -> tr("Shares roughly where they are (about 10 km)")
    else -> ""
}

/**
 * How the trip is going: the trip line under "On the road" or "Last trip", and the number of points saved. Nothing is
 * shown when there is no trip line.
 */
@Composable
private fun TripStatus(trip: Mapping.State, spots: List<History.Spot>) {
    val cells = CarMap.cells(spots, WarDrive.FIELD_RADIUS_M).size
    val line = Mapping.tripLine(trip, cells)
    if (line.isEmpty()) return
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(12.dp)) {
        Text(if (trip.active) "On the road" else "Last trip", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(line, fontWeight = FontWeight.SemiBold)
        if (trip.saved > 0) Text(tr("{0} points saved", trip.saved), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The outline of the places something was heard (convex hull, Andrew's monotone chain). */
private fun hull(spots: List<History.Spot>): List<History.Spot> {
    val pts = spots.distinctBy { it.latE6 to it.lonE6 }.sortedWith(compareBy({ it.lonE6 }, { it.latE6 }))
    if (pts.size < 3) return pts
    /** Cross product of the turn o, a, b, used to build the hull. */
    fun cross(o: History.Spot, a: History.Spot, b: History.Spot) =
        (a.lonE6 - o.lonE6).toLong() * (b.latE6 - o.latE6) - (a.latE6 - o.latE6).toLong() * (b.lonE6 - o.lonE6)
    val lower = ArrayList<History.Spot>()
    for (p in pts) { while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), p) <= 0) lower.removeAt(lower.size - 1); lower.add(p) }
    val upper = ArrayList<History.Spot>()
    for (p in pts.asReversed()) { while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), p) <= 0) upper.removeAt(upper.size - 1); upper.add(p) }
    return lower.dropLast(1) + upper.dropLast(1)
}

/** One line under the map when the coverage layer is on: how many spots and how far apart the farthest two are. */
@Composable
private fun CoverageNote(spots: List<History.Spot>) {
    val text = if (spots.isEmpty())
        "No wardriving points yet. A point is saved when the radio hears someone and the position is known right then. It stays on the phone."
    else {
        val h = hull(spots)
        var far = 0.0
        for (a in h) for (b in h) far = max(far, History.distanceM(a.latE6 / 1e6, a.lonE6 / 1e6, b.latE6 / 1e6, b.lonE6 / 1e6))
        tr("{0} measurements, farthest apart {1}.", spots.distinctBy { it.latE6 to it.lonE6 }.size, if (far < 1000) "${far.toInt()} m" else "%.1f km".format(far / 1000))
    }
    Text(text, Modifier.padding(horizontal = 24.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * A map view inside a page that scrolls (a trip, a walk test, the setup guide): the map keeps its own dragging and pinching, so the page
 * must not scroll while a finger is on it. The view asks its parent to stop intercepting for as long as a finger is down.
 */
internal fun android.view.View.keepGesturesFromScrollingParents(): android.view.View {
    setOnTouchListener { v, e ->
        v.parent?.requestDisallowInterceptTouchEvent(e.actionMasked != android.view.MotionEvent.ACTION_UP && e.actionMasked != android.view.MotionEvent.ACTION_CANCEL)
        false
    }
    return this
}
