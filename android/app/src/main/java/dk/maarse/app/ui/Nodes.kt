@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dk.maarse.app.ui

import androidx.compose.material3.Icon
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dk.maarse.app.tr
import dk.maarse.app.Node
import dk.maarse.app.NodeEntry
import dk.maarse.app.Sensors
import dk.maarse.app.shortAddr
import kotlinx.coroutines.delay

private fun reach(n: NodeEntry): String = buildList {
    hopsText(n.hops)?.let { add(it) }
    if (n.lastHeard > 0) add("heard " + time(n.lastHeard))
    n.mv?.let { add("%.1f V".format(it / 1000.0)) }
}.joinToString(" · ")

/**
 * Repeaters heard (Må:rse and, with a MeshCore radio, MeshCore), from the old Contacts tab. Until stage 3 of the
 * migration plan gives it its place under You › Network › Repeaters, it is a page of its own under You.
 */
@Composable
fun RepeatersPage(onContact: (String) -> Unit, onAnnounces: () -> Unit, onMcNode: (String) -> Unit) {
    NodesList(true, onContact, onAnnounces, onMcNode)
}

/** The people one can write to: Må:rse nodes that are not repeaters or sensors, saved ones first, then the newest heard. */
fun peopleList(): List<NodeEntry> {
    val me = Node.me.value?.addr
    val sensorNodes = (Sensors.list.value ?: emptyList()).map { it.node }.toSet()
    return Node.nodes.value.values.filter { it.addr != me && it.addr !in sensorNodes && kindOf(it) != NodeKind.REPEATER }
        .sortedWith(compareByDescending<NodeEntry> { Node.nicknames.value.containsKey(it.addr) }.thenByDescending { !isUnnamed(Node.label(it.addr)) }.thenByDescending { it.lastHeard })
}

private val FILTERS = listOf("All", "MeshCore")

/** People (with nodes not known to be repeaters) or repeaters heard, then the same from the MeshCore radio (violet tag). */
@Composable
private fun NodesList(repeaters: Boolean, onContact: (String) -> Unit, onAnnounces: () -> Unit, onMcNode: (String) -> Unit) {
    val mcState by Node.meshcoreAccess.collectAsState()
    val link by Node.mcLink.collectAsState()
    val nodes by Node.nodes.collectAsState()
    Node.nicknames.collectAsState().value
    Node.neighbors.collectAsState().value
    val ready = link.state == 2 && mcState.allowed
    val showMc = link.state != 0 && mcState.allowed
    var filter by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    if (!showMc) filter = 0
    // MeshCore nodes can fill the list: they can be left out everywhere but under their own filter. Remembered.
    var showMcNodes by remember { mutableStateOf(Node.prefs.showMeshcoreNodes) }
    val mcVisible = showMc && (repeaters || filter == 1 || showMcNodes)
    // Ask the MeshCore radio for its nodes while this list is open.
    LaunchedEffect(ready) {
        while (ready) {
            Node.mcAsk("nodes")
            val s = Node.meshcoreAccess.value.scan
            val recent = McNav.scanAskedAt > 0 && System.currentTimeMillis() - McNav.scanAskedAt < 25_000
            delay(if (s.waiting || s.active || recent) 2_000 else 15_000)
        }
    }
    val q = query.trim()
    val sensorNodes = (Sensors.list.collectAsState().value ?: emptyList()).map { it.node }.toSet()
    val marse = nodes.values.filter { it.addr !in sensorNodes }
        .filter { q.isBlank() || Node.label(it.addr).contains(q, true) || it.addr.startsWith(q.lowercase()) }
        .filter { (kindOf(it) == NodeKind.REPEATER) == repeaters }
        .sortedWith(compareByDescending<NodeEntry> { Node.nicknames.value.containsKey(it.addr) }.thenByDescending { !isUnnamed(Node.label(it.addr)) }.thenByDescending { it.lastHeard })
    val mc = mcState.nodes
        .filter { q.isBlank() || it.name.contains(q, true) || it.key.startsWith(q.lowercase()) }
        .filter { (it.type == 2) == repeaters }
        .sortedWith(compareByDescending<Node.McNode> { it.favorite }.thenByDescending { it.name.isNotBlank() }.thenByDescending { it.seen })
    val saved = marse.filter { Node.nicknames.value.containsKey(it.addr) }
    val showMarse = filter != 1
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        // Repeaters (mockup R9): no search here (search is on You), no announces row (that is Nearby).
        if (repeaters) item { PageIntro("Fixed radios that pass messages on.") }
        else item { SearchField(query, { query = it }, "Search by name or address") }
        // Asks who is in reach, and for the names of those that answer without one.
        if (showMarse) item { ScanCard(neighbours = false) }
        if (showMc && !repeaters) item { ChipRow(FILTERS, filter, { filter = it }, violet = 1) }
        if (showMc && filter != 1 && !repeaters) item {
            Row(
                Modifier.fillMaxWidth().toggleable(showMcNodes, role = Role.Switch) { showMcNodes = it; Node.prefs.showMeshcoreNodes = it }
                    .heightIn(min = 48.dp).padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Show MeshCore", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(showMcNodes, null)
            }
        }
        if (ready && mcVisible && !repeaters) item {
            Column {
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.Center) {
                    Text("MeshCore radio", Modifier.align(Alignment.CenterVertically), maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelMedium, color = Mc.color, fontWeight = FontWeight.SemiBold)
                    MeshCoreActions()
                }
                if (McNav.advertNote.isNotEmpty()) Text(McNav.advertNote, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (showMarse && q.isBlank() && !repeaters) item {
            Group(Modifier.padding(top = 8.dp)) { GroupRow("Announces", "Nodes and repeaters announcing themselves, live", last = true) { onAnnounces() } }
        }
        if (showMarse && marse.isEmpty() && (!mcVisible || mc.isEmpty())) item {
            Text(if (q.isNotBlank()) "Nobody matches." else if (repeaters) "No repeater heard yet." else "Nobody heard yet. People show up when they announce themselves or write to you. Give someone a name to save them.",
                Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (repeaters) {
            // later: "You look after" needs the list of repeaters this account administers; until then all are under "Nearby".
            val rows = buildList {
                if (showMarse) marse.forEach { n ->
                    val (title, code) = listName(Node.label(n.addr))
                    add(RepRow(title,
                        listOfNotNull(hopsText(n.hops)?.let { if (n.hops == 0) tr("direct") else it }, if (n.lastHeard > 0) tr("heard {0}", time(n.lastHeard)) else null, code).joinToString(" · "),
                        snrOf(n.addr), n.lastHeard, false, n.addr, code == null, Node.nicknames.value.containsKey(n.addr)))
                }
                if (mcVisible) mc.forEach { n ->
                    val (title, code) = listName(mcName(n.name, n.key, n.type))
                    add(RepRow(title,
                        listOfNotNull(hopsText(n.hops), if (n.seen > 0) tr("heard {0}", agoText(n.seen * 1000)) else null, code).joinToString(" · "),
                        if (n.seen > 0) Math.round(n.snr).toInt() else null, n.seen * 1000, true, n.key, n.name.isNotEmpty(), n.favorite))
                }
            }.sortedWith(compareByDescending<RepRow> { it.named }.thenByDescending { it.snr ?: -999 }.thenByDescending { it.seen })
            if (rows.isNotEmpty()) {
                item { GroupTitle("Nearby") }
                item {
                    CappedGroup(rows, keep = { it.named || it.managed }, stateKey = "rep-nearby") { r, last ->
                        ListRow(r.name, raw = true, sub = r.sub, tag = if (r.mc) "MeshCore" to TagKind.MESHCORE else null,
                            leading = { Tile(Icons.Outlined.CellTower, if (r.mc) null else Category.NETWORK, meshcore = r.mc) },
                            trailing = Trailing.Custom { Row(verticalAlignment = Alignment.CenterVertically) { if (r.snr != null || r.seen <= 0) SignalBadge(r.snr); Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = Palette.c.textSub) } },
                            onClick = { if (r.mc) onMcNode(r.key) else onContact(r.key) })
                        if (!last) RowDivider(60.dp)
                    }
                }
            }
            item {
                Group(Modifier.padding(top = 20.dp)) {
                    if (SettingsView.advanced) NavRow("Change several repeaters", Icons.Outlined.Tune, category = Category.NETWORK) { PageNav.open(MePage.BATCH) }
                    NavRow("Update a repeater", Icons.Outlined.Memory, shortcut = true, last = true) { PageNav.open(MePage.FIRMWARE) }
                }
            }
        }
        if (!repeaters && showMarse && saved.isNotEmpty()) item { SectionLabel("Saved (${saved.size})") }
        if (!repeaters && showMarse) items(saved, key = { "s" + it.addr }) { n -> ContactRow(n, onContact) }
        if (!repeaters && showMarse && marse.size > saved.size) item { SectionLabel("Heard recently") }
        // Unnamed ones are last; in the simple view a long list folds them behind "Show all N".
        if (!repeaters && showMarse) item {
            CappedGroup(marse - saved.toSet(), keep = { !isUnnamed(Node.label(it.addr)) }, stateKey = "people-recent") { n, _ -> ContactRow(n, onContact) }
        }
        if (!repeaters && mcVisible && (mc.isNotEmpty() || filter == 1)) {
            item { SectionLabel("MeshCore", meshcore = true) }
            if (mc.isEmpty()) item {
                Text(if (mcState.nodes.isEmpty()) "No MeshCore nodes heard yet. Choose Scan now, or wait for adverts." else "Nobody matches.",
                    Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(mc, key = { "mc" + it.key }) { n -> McRow(n) { onMcNode(n.key) } }
        }
    }
}

private class RepRow(val name: String, val sub: String, val snr: Int?, val seen: Long, val mc: Boolean, val key: String, val named: Boolean, val managed: Boolean)

private val MC_KINDS = listOf("Node", "Chat", "Repeater", "Room", "Sensor")

@Composable
private fun McRow(n: Node.McNode, onClick: () -> Unit) {
    val (name, code) = listName(mcName(n.name, n.key, n.type))
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Avatar(name, n.key, 44.dp)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(name, Modifier.weight(1f, fill = false), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                NetworkTag()
            }
            Text(listOfNotNull(MC_KINDS.getOrElse(n.type) { "Node" }, hopsText(n.hops), if (n.seen > 0) tr("heard {0}", agoText(n.seen * 1000)) else null, code).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (n.seen > 0) SignalBars(Math.round(n.snr).toInt())
    }
}

@Composable
private fun ContactRow(n: NodeEntry, onContact: (String) -> Unit) {
    val (title, code) = listName(Node.label(n.addr))
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { onContact(n.addr) }.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Avatar(title, n.addr, 44.dp)
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(kindLabel(n), hopsText(n.hops), if (n.lastHeard > 0) tr("heard {0}", time(n.lastHeard)) else null, code).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        snrOf(n.addr)?.let { SignalBars(it) }
    }
}

/**
 * The safety number with a contact (as the web client's "Is it really them?"):
 * compare it with theirs in person or on a call; then mark it verified.
 */
@Composable
private fun SafetyNumber(addr: String) {
    Node.keys.collectAsState().value
    Node.verified.collectAsState().value
    val mine by Node.myKey.collectAsState()
    val num = remember(addr, mine, Node.keys.value[addr]) { Node.safetyNumber(addr) }
    GroupTitle("Numbers to compare")
    Card2 {
        when {
            mine == null -> Text("The node has not reported its own key (older firmware?).", style = MaterialTheme.typography.bodySmall)
            num == null -> Text("The contact's key is not known yet. Wait for an announce from it.", style = MaterialTheme.typography.bodySmall)
            else -> {
                if (Node.keyChanged(addr)) Text("⚠ Their security key has changed since you checked. Compare the numbers again before you trust them.",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Text("Ask them to read out the numbers on their screen, in person or on a call where you know their voice. If they match yours, you are really talking to them and nobody is listening in.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                // 12 groups of 5 digits, 4 per row.
                num.chunked(5).chunked(4).forEach { row ->
                    Row(Modifier.padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        row.forEach { Text(it, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium) }
                    }
                }
                val ok = Node.isVerified(addr)
                if (ok) Text("✓ Confirmed", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                androidx.compose.material3.TextButton(onClick = { Node.setVerified(addr, !ok) }) {
                    Text(if (ok) "Undo" else "Yes, the numbers match")
                }
            }
        }
    }
}

@Composable
private fun Action(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    androidx.compose.material3.Surface(onClick = onClick, modifier = modifier, shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null)
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
        }
    }
}
