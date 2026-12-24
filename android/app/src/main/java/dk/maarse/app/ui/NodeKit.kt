package dk.maarse.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dk.maarse.app.Node
import dk.maarse.app.tr
import dk.maarse.app.NodeEntry

/** Small helpers shared by Nodes, Mesh, Map and Sensors (Kit.kt belongs to the shell work). */

/** "1 link", "2 links", in the person's language (the language files hold "{0} link" and "{0} links"). */
fun plural(n: Int, one: String, many: String = one + "s") = tr("{0} " + if (n == 1) one else many, n)

/** "3 hops", "1 hop", "Nearby". */
fun hopsText(h: Int?): String? = h?.let { hopsPlain(it, SettingsView.advanced) }

/** Plain words for the number of stops: "direct", "via 1 other", "via 3 others"; the Advanced view keeps "3 hops". */
fun hopsPlain(h: Int, advanced: Boolean = SettingsView.advanced): String =
    if (advanced) (if (h == 0) tr("Nearby") else plural(h, "hop"))
    else if (h == 0) tr("direct") else if (h == 1) tr("via 1 other") else tr("via {0} others", h)

/** The signal strength as a word (Good / Fair / Weak) from the signal-to-noise ratio in dB. */
fun signalWord(snr: Int): String = when { snr >= 4 -> "Good"; snr > -8 -> "Fair"; else -> "Weak" }

/** The sensor colour: teal. Red is alarm, amber is quiet, green is fine. */
object SensorColors {
    private val light = Color(0xFF1A7F86)
    private val dark = Color(0xFF5CC8D0)
    val teal: Color @Composable get() = if (androidx.compose.foundation.isSystemInDarkTheme()) dark else light
    val tealContainer: Color @Composable get() = if (androidx.compose.foundation.isSystemInDarkTheme()) Color(0xFF16363A) else Color(0xFFDDF0F1)
}

/** A row of filter pills that scrolls sideways instead of wrapping. `violet` marks the MeshCore pill. */
@Composable
fun ChipRow(items: List<String>, selected: Int, onSelect: (Int) -> Unit, violet: Int = -1, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEachIndexed { i, label -> Pill(label, i == selected, { onSelect(i) }, violet = i == violet) }
    }
}

/** "5 min ago", "2 h ago" from a time in epoch seconds (MeshCore) or milliseconds. */
fun agoText(ms: Long): String {
    if (ms <= 0) return "not heard yet"
    val s = (System.currentTimeMillis() - ms) / 1000
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60} min ago"
        s < 86400 -> "${s / 3600} h ago"
        else -> "${s / 86400} d ago"
    }
}

/** What a Må:rse node is shown as. */
enum class NodeKind { PERSON, REPEATER, UNKNOWN }

/**
 * What a Må:rse node is, from its announce (app-data role byte 0x06 and person claim 0x08):
 * a client role or a person claim is a person (a phone or a radio someone carries), a repeater,
 * relay or anchor role is a repeater, and without either the kind is unknown (shown as "Node").
 * Note: the role is the routing role, so a host on a PC announces as repeater or anchor too.
 */
fun kindOf(n: NodeEntry): NodeKind = when {
    n.person || n.role == 0 -> NodeKind.PERSON
    n.role != null && n.role in 1..3 -> NodeKind.REPEATER
    else -> NodeKind.UNKNOWN
}

/** The translated word for a node's kind. */
fun kindLabel(n: NodeEntry): String = tr(when (kindOf(n)) { NodeKind.PERSON -> "Person"; NodeKind.REPEATER -> "Repeater"; NodeKind.UNKNOWN -> "Node" })

/** True when the node counts as a person. */
fun isPerson(n: NodeEntry): Boolean = kindOf(n) == NodeKind.PERSON

/** Signal in dB to a node we hear directly, from the neighbour list (null when not a neighbour). */
fun snrOf(addr: String): Int? = Node.neighbors.value.firstOrNull { addr.startsWith(it.prefix) }?.snr

/** The MeshCore actions of a header: Advert and Scan now, shown when a MeshCore radio is connected. */
@Composable
fun MeshCoreActions(modifier: Modifier = Modifier) {
    val mc by Node.meshcoreAccess.collectAsState()
    var advert by remember { mutableStateOf(false) }
    val border = BorderStroke(1.dp, Mc.color)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { advert = true }, border = border, modifier = Modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(24.dp)) {
            Text("Advert", color = Mc.color, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        OutlinedButton(
            onClick = { McNav.scanAskedAt = System.currentTimeMillis(); Node.mcAsk("scan"); Node.mcAsk("nodes") },
            enabled = !mc.scan.waiting && !mc.scan.active, border = border, modifier = Modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(24.dp),
        ) { Text("Scan now", color = if (mc.scan.waiting || mc.scan.active) MaterialTheme.colorScheme.onSurfaceVariant else Mc.color, fontWeight = FontWeight.SemiBold, maxLines = 1) }
    }
    if (advert) AlertDialog(
        onDismissRequest = { advert = false },
        title = { Text("Send an advert") },
        text = {
            Text("An advert tells other nodes that you exist. A zero-hop advert is heard only by nodes in direct radio range. A flood advert is passed on by repeaters, so far more nodes hear it, but it uses more airtime.")
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                TextButton(onClick = { advert = false; Node.mcAsk("announce-flood"); McNav.advertNote = "Flood advert sent. Repeaters pass it on." }) { Text("Flood advert", color = Mc.color) }
                TextButton(onClick = { advert = false; Node.mcAsk("announce"); McNav.advertNote = "Zero-hop advert sent. Nodes in direct range hear it." }) { Text("Zero-hop advert", color = Mc.color) }
                TextButton(onClick = { advert = false }) { Text("Cancel") }
            }
        },
    )
}

/** A rounded surface for a sub-section with an even inner padding. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.padding(horizontal = 16.dp).fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}
