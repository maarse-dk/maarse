package dk.maarse.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dk.maarse.app.Node
import dk.maarse.app.Pages
import dk.maarse.app.RepeaterAccess
import dk.maarse.app.Sensors
import dk.maarse.app.tr
import kotlinx.coroutines.delay

/*
 * You › Network › Repeaters: the one home of repeater administration (docs/design/repeater-admin.md).
 * "My repeaters" first: the ones that answered this device as administrator (RepeaterAccess), Må:rse and MeshCore.
 * The others heard nearby are a separate group, never mixed in (design rule 3). The same words and order as the PC
 * client (renderRepeaters in maarse-client/index.html).
 */

/** One repeater in the list, Må:rse or MeshCore. [key] is the address or the MeshCore public key. */
internal class RepeaterItem(
    val key: String, val name: String, val code: String?, val mc: Boolean, val kind: Int,
    val state: RepeaterAccess.State, val snr: Int?, val heard: Long, val hops: Int?, val mv: Int?, val fav: Boolean,
    /** The noise floor it reported in the last 24 hours (RepeaterAccess), or null. */
    val noise: Int? = null,
) {
    val named get() = code == null
}

/** Every repeater heard (Må:rse repeaters, MeshCore repeaters and rooms), with what this device knows of its access. */
@Composable
internal fun repeaterItems(): List<RepeaterItem> {
    val nodes by Node.nodes.collectAsState()
    val mc by Node.meshcoreAccess.collectAsState()
    val link by Node.mcLink.collectAsState()
    Node.nicknames.collectAsState().value
    Node.neighbors.collectAsState().value
    RepeaterAccess.records.collectAsState().value
    Pages.version.collectAsState().value
    val sensorNodes = (Sensors.list.collectAsState().value ?: emptyList()).map { it.node }.toSet()
    val out = ArrayList<RepeaterItem>()
    for (n in nodes.values) {
        if (n.addr in sensorNodes || kindOf(n) != NodeKind.REPEATER) continue
        val (title, code) = listName(Node.label(n.addr))
        out += RepeaterItem(n.addr, title, code, false, 2, RepeaterAccess.state(n.addr), snrOf(n.addr), n.lastHeard, n.hops, n.mv?.takeIf { it > 0 }, Pages.isFav('u', n.addr), recentNoise(n.addr))
    }
    if (link.state != 0 && mc.allowed) for (n in mc.nodes) {
        if (n.type != 2 && n.type != 3) continue
        val (title, code) = listName(mcName(n.name, n.key, n.type))
        out += RepeaterItem(n.key, title, if (n.name.isBlank()) code else null, true, n.type, RepeaterAccess.state(RepeaterAccess.mcKey(n.key)),
            if (n.seen > 0) Math.round(n.snr).toInt() else null, n.seen * 1000, n.hops, null, n.favorite, recentNoise(RepeaterAccess.mcKey(n.key)))
    }
    // Repeaters you control that are not heard right now stay in My repeaters (found by their stored name), so they are
    // never lost because the app was restarted or the radio is away.
    val shown = out.map { if (it.mc) RepeaterAccess.mcKey(it.key) else it.key }.toSet()
    for ((k, r) in RepeaterAccess.all()) {
        if (k in shown || RepeaterAccess.state(k) != RepeaterAccess.State.CONTROL) continue
        val mcRep = k.startsWith("mc:"); val key = k.removePrefix("mc:")
        val (title, code) = if (r.name != null) r.name to null else listName(if (mcRep) mcName("", key, 2) else Node.label(key))
        out += RepeaterItem(key, title, code, mcRep, 2, RepeaterAccess.State.CONTROL, null, 0, null, null, if (mcRep) false else Pages.isFav('u', key), recentNoise(k))
    }
    return out
}

/** The noise floor a repeater reported in the last 24 hours, or null. */
private fun recentNoise(key: String): Int? = RepeaterAccess.record(key)?.takeIf { System.currentTimeMillis() - it.sigAt < 24 * 3600_000L }?.noise

/** Favourites first, then named ones, then the newest heard. */
internal val repeaterOrder = compareByDescending<RepeaterItem> { it.fav }.thenByDescending { it.named }.thenByDescending { it.heard }

/** The subtitle of a repeater row: the state in words first, then battery and when it was heard. */
internal fun repeaterSub(r: RepeaterItem): String = listOfNotNull(
    when (r.state) {
        RepeaterAccess.State.REFUSED -> tr("Does not take orders from this device")
        RepeaterAccess.State.GUEST -> tr("Guest access: status only")
        else -> null
    },
    if (r.mc) tr(if (r.kind == 3) "MeshCore room" else "MeshCore") else null,
    r.mv?.let { "%.1f V".format(it / 1000.0) },
    r.noise?.let { tr("Noise: {0}", tr(noiseWord(it).first)) },
    hopsText(r.hops)?.let { if (r.hops == 0) tr("direct") else it },
    if (r.heard > 0) tr("heard {0}", heardAgo(r.heard)) else tr("Not heard right now"),
    r.code,
).joinToString(" · ")

/** A repeater's row: star, name, subtitle, "You control" tag, state dot and signal. */
@Composable
internal fun RepeaterRow(r: RepeaterItem, last: Boolean, onOpen: (RepeaterItem) -> Unit) {
    val mine = r.state == RepeaterAccess.State.CONTROL
    ListRow(
        (if (r.fav) "★ " else "") + r.name, raw = true, sub = repeaterSub(r),
        tag = if (mine) tr("You control") to TagKind.NEW else null,
        dot = when (r.state) { RepeaterAccess.State.REFUSED -> Dot.BAD; RepeaterAccess.State.GUEST -> Dot.WARN; else -> null },
        leading = { Tile(Icons.Outlined.CellTower, meshcore = r.mc) },
        trailing = Trailing.Custom {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Only a measured signal is shown; "not heard" next to "heard just now" (over the internet) would confuse.
                if (r.snr != null) SignalBadge(r.snr)
                androidx.compose.material3.Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Palette.c.textSub)
            }
        },
        onClick = { onOpen(r) },
    )
    if (!last) RowDivider(60.dp)
}

/**
 * The Repeaters page. [onRepeater] opens a Må:rse repeater, [onMcRepeater] a MeshCore one (its login).
 */
@Composable
fun RepeatersPage(onRepeater: (String) -> Unit, onMcRepeater: (String) -> Unit, onConnect: () -> Unit = {}) {
    var query by rememberSaveable { mutableStateOf("") }
    var guide by remember { mutableStateOf(false) }
    val mcState by Node.meshcoreAccess.collectAsState()
    val link by Node.mcLink.collectAsState()
    val ready = link.state == 2 && mcState.allowed
    // Ask the MeshCore radio for what it hears while the list is open.
    LaunchedEffect(ready) { while (ready) { Node.mcAsk("nodes"); delay(15_000) } }
    val q = query.trim()
    val all = repeaterItems().filter { q.isBlank() || it.name.contains(q, true) || it.key.startsWith(q.lowercase()) }
    val mine = all.filter { it.state == RepeaterAccess.State.CONTROL }.sortedWith(repeaterOrder)
    val others = all.filter { it.state != RepeaterAccess.State.CONTROL }.sortedWith(repeaterOrder)
    val open: (RepeaterItem) -> Unit = { if (it.mc) onMcRepeater(it.key) else onRepeater(it.key) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        item { SearchField(query, { query = it }, tr("Search repeaters")) }
        item { GroupTitle(tr("My repeaters ({0})", mine.size)) }
        if (mine.isEmpty()) item {
            if (q.isNotBlank()) Hint("None of your repeaters matches.")
            else EmptyScene(Scene.MAST, "No repeaters of yours yet",
                "A repeater shows up here when it answers you as its administrator. Open one below and ask for its status.",
                button = "Set up a repeater", onButton = { guide = true })
        }
        else item { Group { mine.forEachIndexed { i, r -> RepeaterRow(r, i == mine.lastIndex, open) } } }
        item { GroupTitle(tr("Other repeaters nearby ({0})", others.size)) }
        if (others.isEmpty()) item { Hint(if (q.isNotBlank()) "Nobody matches." else "No other repeater heard yet.") }
        else item { CappedGroup(others, keep = { it.named || it.fav }, stateKey = "rep-others") { r, last -> RepeaterRow(r, last, open) } }
        // Asks who is in reach, and for the names of those that answer without one.
        item { ScanCard(neighbours = false) }
        item {
            GroupTitle("More")
            Group {
                if (SettingsView.advanced) {
                    ListRow("Change several repeaters", sub = "Regions on up to 10 of yours, one at a time", leading = { Tile(Icons.Outlined.Tune) }, tag = "Advanced" to TagKind.ADVANCED,
                        onClick = { PageNav.open(MePage.BATCH) })
                    RowDivider(60.dp)
                }
                ListRow("Update a repeater", sub = "Shortcut · You › Radio › Firmware", leading = { Tile(Icons.Outlined.Memory) }, trailing = Trailing.Shortcut, onClick = { PageNav.open(MePage.FIRMWARE) })
                if (SettingsView.advanced) {
                    RowDivider(60.dp)
                    ListRow("Network crawl", sub = "Shortcut · You › Tools", leading = { Tile(Icons.Outlined.Hub) }, trailing = Trailing.Shortcut, onClick = { PageNav.open(MePage.X_CRAWL) })
                    RowDivider(60.dp)
                    ListRow("Administrators of your radio", sub = "Shortcut · You › Network", leading = { Tile(Icons.Outlined.AdminPanelSettings) }, trailing = Trailing.Shortcut, onClick = { PageNav.open(MePage.ADMINS) })
                }
            }
        }
        item {
            Spacer(Modifier.height(16.dp))
            WhyCard("Må:rse has no owner for a repeater. A repeater takes orders from the devices on its administrator list (up to four), " +
                "set at the repeater itself. It shows up under My repeaters once it has answered this device as an administrator. " +
                "A MeshCore repeater uses passwords instead: an administrator login gives control, a guest login only shows its status. " +
                "This is remembered on this device only.", title = "How does the app know which ones are mine?")
        }
    }
    if (guide) SetupGuideDialog(onConnect = onConnect, onFlash = { PageNav.open(MePage.FLASH) }) { guide = false }
}

/**
 * How long ago a time in epoch milliseconds was, as "just now" or minutes, hours or days ago, in the person's
 * language.
 */
internal fun heardAgo(ms: Long): String {
    val s = (System.currentTimeMillis() - ms) / 1000
    return when { s < 60 -> tr("just now"); s < 3600 -> tr("{0} min ago", s / 60); s < 86400 -> tr("{0} h ago", s / 3600); else -> tr("{0} d ago", s / 86400) }
}

/** The plain words for a repeater's access state, for the status hero. */
internal fun accessWords(s: RepeaterAccess.State, mc: Boolean): Pair<String, Dot> = when (s) {
    RepeaterAccess.State.CONTROL -> tr("You control it") to Dot.OK
    RepeaterAccess.State.GUEST -> tr("Guest access: status only") to Dot.WARN
    RepeaterAccess.State.REFUSED -> tr(if (mc) "Your login was not accepted" else "Does not take orders from this device") to Dot.BAD
    RepeaterAccess.State.UNKNOWN -> tr(if (mc) "Not logged in" else "Not checked yet") to Dot.WARN
}
