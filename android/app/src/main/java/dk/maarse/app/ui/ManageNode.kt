package dk.maarse.app.ui

import dk.maarse.app.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dk.maarse.app.Neighbor
import dk.maarse.app.Node
import dk.maarse.app.RadioCfg
import dk.maarse.app.RemoteAdmin
import dk.maarse.app.StatusSource
import kotlinx.coroutines.delay

/** What a stat key is called, and how its value reads. The same words as the PC client. */
private val STAT_NAMES: Map<Int, Pair<String, (Int) -> String>> = mapOf(
    1 to ("Uptime" to ::duration), 7 to ("Role" to { v -> dk.maarse.app.Names.ROLES.getOrNull(v) ?: "$v" }),
    10 to ("Packets received" to Int::toString), 11 to ("Invalid packets" to Int::toString), 12 to ("Duplicates" to Int::toString),
    13 to ("Forwarded for others" to Int::toString), 14 to ("Originated" to Int::toString),
    32 to ("Radio packets sent" to Int::toString), 33 to ("Transmit errors" to Int::toString),
    40 to ("Total airtime" to { v -> if (v < 10000) "$v ms" else "%.1f s".format(v / 1000f) }),
    41 to ("Duty cycle used (last hour)" to { v -> "%.1f %%".format(v / 10f) }),
    44 to ("Transmit queue" to Int::toString), 34 to ("Latest RSSI" to { v -> "$v dBm" }), 35 to ("Latest SNR" to { v -> "$v dB" }),
    80 to ("Noise floor (estimated)" to { v -> "$v dBm" }), 49 to ("Battery" to { v -> "$v mV" }), 85 to ("Battery (approx.)" to { v -> "$v %" }),
    86 to ("Chip temperature" to { v -> "%.1f °C".format(v / 10f) }), 90 to ("Crashes" to Int::toString),
    82 to ("USB power" to { v -> if (v < 0) "unknown" else if (v != 0) "yes" else "no" }),
    118 to ("Radio change on trial" to { v -> if (v > 0) "${v / 60} min ${v % 60} s left to confirm" else "None" }),
    126 to ("Firmware slots" to Int::toString),
)

/** Seconds as "h min" from one hour up, else "min s". */
private fun duration(v: Int): String { val h = v / 3600; val m = v % 3600 / 60; return if (h > 0) "$h h $m min" else "$m min ${v % 60} s" }

private val PRESETS = listOf(
    "Må:rse default (EU, 869.525 MHz)" to RadioCfg(869_525_000, 125_000, 9, 5, 22, 100, 16, 0),
    "Long range (EU, SF11)" to RadioCfg(869_525_000, 125_000, 11, 5, 22, 100, 16, 0),
    "Fast (EU, SF7, 250 kHz)" to RadioCfg(869_525_000, 250_000, 7, 5, 22, 100, 16, 0),
)

/**
 * The page of one Må:rse repeater (docs/design/repeater-admin.md): a status hero with the access state, Write and Trace
 * (messaging stays), then the segments Overview · Radio · Neighbours · Advanced. Changing parts are dimmed with an
 * explanation when the repeater has refused this device. The same words and order as the PC client (renderRepeater).
 */
@Composable
fun RepeaterScreen(addr: String, onBack: () -> Unit, onChat: (String) -> Unit, onJourney: () -> Unit = {}) {
    LaunchedEffect(addr) { RemoteAdmin.open(addr) }
    val nodes by Node.nodes.collectAsState()
    dk.maarse.app.RepeaterAccess.records.collectAsState().value
    val stats by RemoteAdmin.stats.collectAsState()
    val message by RemoteAdmin.message.collectAsState()
    val statsAsked by RemoteAdmin.statsAsked.collectAsState()
    val traces by Node.traces.collectAsState()
    var seg by rememberSaveable(addr) { mutableIntStateOf(0) }
    var forget by remember { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val n = nodes[addr]
    val title = friendlyName(Node.label(addr))
    val access = dk.maarse.app.RepeaterAccess.state(addr)
    val refused = access == dk.maarse.app.RepeaterAccess.State.REFUSED
    val (words, dot) = accessWords(access, mc = false)
    val trace = traces.firstOrNull { it.dest == addr }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
        SubTopBar(if (n == null || kindOf(n) == NodeKind.REPEATER) "Repeater" else "Manage radio", onBack) { FavStar('u', addr) }
        ContactHeader(
            avatar = { Tile(androidx.compose.material.icons.Icons.Outlined.CellTower, category = Category.NETWORK, size = 72.dp) },
            title = title, snr = snrOf(addr),
            sub = listOfNotNull(n?.let { hopsText(it.hops) }, n?.lastHeard?.takeIf { it > 0 }?.let { tr("heard {0}", heardAgo(it)) }).joinToString(" · "),
        ) {
            // Messaging stays on every page that shows a node.
            ActionTile(Icons.AutoMirrored.Filled.Chat, "Write", Modifier.width(88.dp)) { onChat("dm:$addr") }
            ActionTile(androidx.compose.material.icons.Icons.Outlined.Route, "Trace", Modifier.width(88.dp)) { Node.trace(addr) }
        }
        StatusHero(
            words, dot,
            action = when { statsAsked != null -> null; access == dk.maarse.app.RepeaterAccess.State.CONTROL -> tr("Ask for status"); refused -> tr("Check again"); else -> tr("Check my access") },
            onAction = { RemoteAdmin.fetch() },
        )
        if (statsAsked != null) Hint("Asked. Waiting for an answer; over LoRa this can take a while…")
        if (message.isNotEmpty()) Hint(message)
        SegmentedControl(
            listOf(tr("Overview"), tr("Radio"), tr("Neighbours"), tr("Advanced")), seg, { seg = it },
            disabled = if (refused) setOf(1, 2) else emptySet(),
            whyDisabled = { "This repeater does not take orders from this device. Ask its owner to add this device to its administrator list." },
        )
        when (seg) {
            0 -> {
                // The last values it reported, with their age. Not fetched by itself: each fetch costs airtime (Ask for status).
                val rec = dk.maarse.app.RepeaterAccess.record(addr)
                SignalCard(rec?.noise, rec?.rssi, rec?.snr, rec?.sigAt ?: 0)
                GroupTitle("Status")
                if (stats.isNotEmpty()) { BatteryCard(stats, StatusSource.REMOTE); InShortCard(stats) }
                Group {
                    // The access state is in the hero; here only when it was last confirmed.
                    dk.maarse.app.RepeaterAccess.record(addr)?.ok?.takeIf { it > 0 }?.let { ListRow("Last answered you as administrator", trailing = Trailing.Value(time(it))); RowDivider() }
                    n?.takeIf { it.lastHeard > 0 }?.let { ListRow("Last heard", trailing = Trailing.Value(time(it.lastHeard))) }
                    n?.mv?.takeIf { it > 0 }?.let { RowDivider(); ListRow("Battery", trailing = Trailing.Value("%.1f V".format(it / 1000.0))) }
                    n?.takeIf { it.prec > 0 }?.let { RowDivider(); ListRow("Shares", trailing = Trailing.Value(tr(when (it.prec) { 3 -> "Exact position"; 2 -> "About 1 km"; else -> "About 10 km" }))) }
                    trace?.let { RowDivider(); ListRow("Route", sub = plural(it.path.size, "hop") + "\n" + tr("Signal out: {0}", it.out.joinToString(" · ") { d -> "$d dB" }) + "\n" + tr("Signal back: {0}", it.back.joinToString(" · ") { d -> "$d dB" }), trailing = Trailing.None) }
                    RowDivider()
                    ListRow("A message's journey", sub = "Shortcut · You › Tools", leading = { Tile(androidx.compose.material.icons.Icons.Outlined.Route) }, trailing = Trailing.Shortcut, onClick = onJourney)
                }
                Spacer(Modifier.height(12.dp))
                WhyCard("A Må:rse repeater has no owner record. It takes orders from the devices on its administrator list (up to four), " +
                    "set at the repeater itself. When it answers this device's request, the app marks it \"You control\". " +
                    "When it answers \"not an administrator\", this device is not on its list.", title = "How is access known?")
            }
            1 -> {
                GroupTitle("Radio")
                RadioPart(addr)
            }
            2 -> NeighboursPart()
            else -> {
                AdvancedStatusPart(stats, statsAsked)
                NodeSettingsPart()
                val blePin by RemoteAdmin.blePin.collectAsState()
                GroupTitle("Bluetooth")
                BleCodeCard(blePin) { RemoteAdmin.setBlePin(it) }
                GroupTitle("Address")
                Group {
                    ListRow("Copy full address", sub = addr, raw = false, onClick = {
                        ctx.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Address", addr))
                        UndoBar.show("Copied")
                    })
                }
            }
        }
        if (dk.maarse.app.RepeaterAccess.record(addr) != null) {
            Spacer(Modifier.height(20.dp))
            DestructiveButton(tr("Remove from My repeaters"), { forget = true })
        }
    }
    if (forget) ConfirmDialog(
        tr("Remove {0} from My repeaters?", title), tr("Only this device forgets it. The repeater keeps its settings and its administrator list. It comes back the next time it answers you as administrator."),
        tr("Remove"), rawTitle = true,
        onConfirm = {
            forget = false
            val old = dk.maarse.app.RepeaterAccess.record(addr)
            dk.maarse.app.RepeaterAccess.forget(addr)
            if (old != null) UndoBar.show("Removed from My repeaters") { dk.maarse.app.RepeaterAccess.restore(addr, old) }
        },
        onDismiss = { forget = false },
    )
}

/** Neighbours of the repeater: who it hears, with signal. Asked only when the person presses the button. */
@Composable
private fun NeighboursPart() {
    val neighbors by RemoteAdmin.neighbors.collectAsState()
    val neighborsAsked by RemoteAdmin.neighborsAsked.collectAsState()
    GroupTitle("Neighbours")
    Hint("Who it hears, with signal strength (the 8 heard most recently).")
    neighbors?.let { list ->
        if (list.isEmpty()) Hint("None heard yet.")
        else Group { list.forEachIndexed { i, nb -> ListRow(neighbourWho(nb), raw = true, sub = neighbourLine(nb), trailing = Trailing.Custom { SignalBadge(nb.snr) }); if (i < list.lastIndex) RowDivider() } }
    }
    if (neighbors == null) Column(Modifier.padding(horizontal = 4.dp)) { AskState(asked = neighborsAsked, idle = "Nothing asked yet.", waiting = "Neighbours requested. Waiting for an answer…") }
    SecondaryButton(tr(if (neighbors == null) "Ask for the neighbours" else "Ask again"), { RemoteAdmin.askNeighbors() }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), enabled = neighborsAsked == null)
}

/** Every number the repeater reports, short or full status (technical, so under Advanced). */
@Composable
private fun AdvancedStatusPart(stats: Map<Int, Int>, statsAsked: Long?) {
    val full by RemoteAdmin.full.collectAsState()
    GroupTitle("All numbers")
    Hint("Over LoRa every byte costs airtime, so the short status asks for a few numbers in one reply.")
    SegmentedControl(listOf(tr("Short status"), tr("Full status")), if (full) 1 else 0, { RemoteAdmin.setFull(it == 1) })
    if (stats.isEmpty()) Column(Modifier.padding(horizontal = 20.dp)) { AskState(asked = statsAsked, idle = "Nothing asked yet. Press Ask for status.", waiting = "Status requested. Waiting for an answer; this can take a while…") }
    else Group {
        val rows = stats.toSortedMap().entries.toList()
        rows.forEachIndexed { i, (k, v) ->
            val (name, show) = STAT_NAMES[k] ?: ("Key $k" to Int::toString)
            ListRow(name, trailing = Trailing.Value(show(v)))
            if (i < rows.lastIndex) RowDivider()
        }
    }
    // Asking is the hero's one action (it uses the short or full choice above).
}

/** What we have asked a node and not had an answer to yet: when, or that nothing was asked. */
@Composable
internal fun AskState(asked: Long?, idle: String, waiting: String) {
    if (asked == null) Text(dk.maarse.app.tr(idle), color = MaterialTheme.colorScheme.onSurfaceVariant)
    else Text(dk.maarse.app.tr(waiting) + " (" + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(asked)) + ")", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
}

/** The name of the node whose address starts with the neighbour's prefix, else the prefix. */
private fun neighbourWho(n: Neighbor): String = Node.nodes.value.entries.firstOrNull { it.key.startsWith(n.prefix) }?.key?.let { friendlyName(Node.label(it)) } ?: n.prefix

/** A neighbour's signal, how long ago it was heard and the packet count, as one line. */
private fun neighbourLine(n: Neighbor): String {
    val ago = when { n.ageS < 60 -> tr("{0} s ago", n.ageS); n.ageS < 3600 -> tr("{0} min ago", n.ageS / 60); else -> tr("{0} h ago", n.ageS / 3600) }
    return "SNR ${if (n.snr > 0) "+" else ""}${n.snr} dB" + (if (n.rssi != 0) " · ${n.rssi} dBm" else "") + " · $ago · " + plural(n.count, "packet")
}

/**
 * The radio tab of a repeater: its settings, a sheet to edit them and a confirmation before they are tried on the
 * node.
 */
@Composable
private fun RadioPart(addr: String) {
    val radio by RemoteAdmin.radio.collectAsState()
    val trial by RemoteAdmin.trial.collectAsState()
    val radioAsked by RemoteAdmin.radioAsked.collectAsState()
    val c = radio
    var preset by remember { mutableStateOf<RadioCfg?>(null) }
    var freq by remember(c) { mutableStateOf(c?.let { "%.3f".format(it.freq / 1e6) } ?: "") }
    var sf by remember(c) { mutableStateOf(c?.sf?.toString() ?: "") }
    var bw by remember(c) { mutableStateOf(c?.let { (it.bw / 1000.0).toString().removeSuffix(".0") } ?: "") }
    var power by remember(c) { mutableStateOf(c?.power?.toString() ?: "") }
    var ask by remember { mutableStateOf<RadioCfg?>(null) }
    var editing by remember { mutableStateOf(false) }
    val t = trial?.takeIf { it.target == addr }

    if (t != null) TrialCard(t)
    Hint("All Må:rse radios in a network must use the same frequency, bandwidth and spreading factor, or they cannot hear each other. A change here is only a trial until you confirm it.")
    Card2 {
        if (c == null) {
            AskState(asked = radioAsked, idle = "The radio settings have not been asked for yet.", waiting = "Radio settings requested. Waiting for the node to answer…")
            OutlinedButton(onClick = { RemoteAdmin.askRadio() }, Modifier.heightIn(min = 48.dp), enabled = radioAsked == null) { Text("Ask for the radio settings") }
            return@Card2
        }
        GroupRow("Radio settings", "%.3f MHz · SF%d · %.1f kHz · %d dBm".format(c.freq / 1e6, c.sf, c.bw / 1e3, c.power), last = true) { editing = true }
    }
    if (editing && c != null) EditSheet(
        "Radio settings", { editing = false },
        warning = "Do not raise the transmit power above what your country allows, and do not leave the default band unless you know the rules. A wrong value can break the law and heat the radio.",
    ) {
        PageNote("Only settings that are legal in Denmark (EU 868) are shown.")
        PRESETS.forEach { (name, p) ->
            TextButton(onClick = { freq = "%.3f".format(p.freq / 1e6); sf = p.sf.toString(); bw = (p.bw / 1000).toString(); power = p.power.toString() }) { Text(name) }
        }
        OutlinedTextField(freq, { freq = it }, Modifier.fillMaxWidth(), label = { Text("Frequency (MHz)") }, singleLine = true)
        OutlinedTextField(sf, { sf = it }, Modifier.fillMaxWidth(), label = { Text("Spreading factor (5-12)") }, singleLine = true)
        OutlinedTextField(bw, { bw = it }, Modifier.fillMaxWidth(), label = { Text("Bandwidth (kHz)") }, singleLine = true)
        OutlinedTextField(power, { power = it }, Modifier.fillMaxWidth(), label = { Text("Transmit power (dBm)") }, singleLine = true)
        Button(onClick = {
            val f = freq.toDoubleOrNull(); val s = sf.toIntOrNull(); val b = bw.toDoubleOrNull(); val p = power.toIntOrNull()
            if (f != null && s != null && b != null && p != null && c != null) { editing = false; ask = c.copy(freq = Math.round(f * 1e6), sf = s, bw = Math.round(b * 1000), power = p) }
        }, Modifier.heightIn(min = 48.dp)) { Text("Try on the node") }
    }
    ask?.let { cfg ->
        AlertDialog(onDismissRequest = { ask = null }, title = { Text("Try these settings?") },
            text = { Text(tr("The node tries the new radio settings for {0} minutes. It saves them only if you confirm in time (your own radio must hear it on the new settings); otherwise it goes back.", RemoteAdmin.TRIAL_MINUTES)) },
            confirmButton = { TextButton(onClick = { ask = null; RemoteAdmin.tryRadio(cfg) }) { Text("Try") } },
            dismissButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } })
    }
}

/** A radio change on trial: countdown, "switch my radio too" and the confirmation. */
@Composable
private fun TrialCard(t: RemoteAdmin.Trial) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(t.phase) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    var mine by remember { mutableStateOf(false) }
    val left = ((t.until - now) / 1000).coerceAtLeast(0)
    Card2(Modifier.padding(bottom = 8.dp)) {
        when (t.phase) {
            "saved" -> Text("Saved. The node confirmed the new radio settings.", fontWeight = FontWeight.SemiBold)
            "expired" -> Text("Not confirmed. The node goes back to its old settings (or already has). Fetch the status again to see which it uses.", fontWeight = FontWeight.SemiBold)
            else -> {
                Text(tr(if (t.phase == "confirming") "On trial. The node uses the new settings but has not saved them. Time left: {0}. Confirming, trying every 15 seconds…" else "On trial. The node uses the new settings but has not saved them. Time left: {0}.",
                    "${left / 60}:${"%02d".format(left % 60)}"), fontWeight = FontWeight.SemiBold)
                Text("Make sure your own radio hears it on the new settings, then confirm.", style = MaterialTheme.typography.bodySmall)
                FilledTonalButton(onClick = { mine = true }, Modifier.heightIn(min = 48.dp)) { Text("Switch my radio to these settings too") }
                Button(onClick = { RemoteAdmin.confirm() }, Modifier.heightIn(min = 48.dp)) { Text(if (t.phase == "confirming") "Confirm again" else "Confirm and save") }
            }
        }
    }
    if (mine) AlertDialog(onDismissRequest = { mine = false }, title = { Text("Switch your radio too?") },
        text = { Text("This saves the same radio settings on your own radio, so it can hear the node.") },
        confirmButton = { TextButton(onClick = { mine = false; Node.send(dk.maarse.app.Cmd.setRadio(t.cfg)) }) { Text("Switch") } },
        dismissButton = { TextButton(onClick = { mine = false }) { Text("Cancel") } })
}
