package dk.maarse.app.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dk.maarse.app.Crawl
import dk.maarse.app.Node
import dk.maarse.app.tr

/** A signal value as text with a plus sign for positive values, or a dash when unknown. */
private fun snr(v: Int?) = if (v == null) "–" else (if (v > 0) "+" else "") + v + " dB"

/** Experimental > Network crawl: asks the repeaters you administer who they hear, one by one, and lists every link. */
@Composable
fun CrawlPage() {
    val ctx = LocalContext.current
    val run by Crawl.run.collectAsState()
    val nodes by Node.nodes.collectAsState()
    var start by remember { mutableStateOf("") }
    var max by remember { mutableStateOf("8") }
    var depth by remember { mutableStateOf("3") }
    var interval by remember { mutableStateOf("15") }
    var menu by remember { mutableStateOf(false) }
    val busy = run?.finished == false
    Node.conn.collectAsState().value

    Column(Modifier.fillMaxWidth()) {
        // Mockup: one line, "Start at" as a row with a sheet, the start button; the numbers in the Advanced view.
        PageIntro("Asks the repeaters you administer who they hear, one at a time.")
        val noRadio = dk.maarse.app.SignalTools.noRadio(ctx) && !busy
        if (noRadio) PrerequisiteLine(tr("The radio is not connected"), tr("Connect radio"), { PageNav.open(MePage.RADIOHOME) })
        val known = nodes.values.sortedWith(compareBy({ isUnnamed(Node.label(it.addr)) }, { Node.label(it.addr).lowercase() }))
        Group(Modifier.padding(top = 8.dp)) {
            NavRow("Start at", value = if (start.isEmpty()) tr("Choose") else friendlyName(Node.label(start)), last = true) { if (!busy) menu = true }
        }
        if (menu) Sheet("Choose a device", { menu = false }) {
            CappedGroup(known, keep = { it.addr == start || !isUnnamed(Node.label(it.addr)) }, stateKey = "crawl-start") { n, last ->
                ListRow(friendlyName(Node.label(n.addr)), raw = true, trailing = Trailing.Radio(start == n.addr), onClick = { start = n.addr; menu = false })
                if (!last) RowDivider(16.dp)
            }
        }
        if (SettingsView.advanced) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            OutlinedTextField(
                value = max, onValueChange = { max = it.filter(Char::isDigit).take(2) }, enabled = !busy, singleLine = true, label = { Text(tr("Most devices")) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = depth, onValueChange = { depth = it.filter(Char::isDigit).take(1) }, enabled = !busy, singleLine = true, label = { Text(tr("Hops")) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = interval, onValueChange = { interval = it.filter(Char::isDigit).take(3) }, enabled = !busy, singleLine = true, label = { Text(tr("Seconds between")) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
            )
        }
        PrimaryButton(if (busy) "Stop" else "Start crawl", {
            if (busy) Crawl.stop()
            else if (start.isNotEmpty()) Crawl.start(start, max.toIntOrNull() ?: 8, depth.toIntOrNull() ?: 3, interval.toIntOrNull() ?: 15)
            else menu = true
        }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), enabled = !noRadio)
        if (run?.edges?.isNotEmpty() == true) Group { NavRow("Export CSV", last = true) {
            val r = run ?: return@NavRow
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_SUBJECT, "network-crawl.csv")
                putExtra(Intent.EXTRA_TEXT, Crawl.csv(r))
            }
            runCatching { ctx.startActivity(Intent.createChooser(i, "Export CSV")) }
        } }
        if (run == null) {
            GroupTitle("Result")
            EmptyScene(Scene.NET, tr("No links yet"), tr("Start a crawl."))
        }
        val r = run
        if (r != null) {
            val s = Crawl.summary(r)
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            GroupTitle("Result")
            Card2 {
                Text(tr(if (busy) "{0} devices asked, {1} answered, {2} links found (still going)" else "{0} devices asked, {1} answered, {2} links found", s.asked, s.answered, s.links), fontWeight = FontWeight.SemiBold)
                if (s.silent > 0) Text(tr("{0} did not answer: you must be an administrator of a radio, and it must be in reach.", s.silent), style = MaterialTheme.typography.bodySmall, color = muted)
                if (s.odd > 0) Text(tr("{0} links look uneven or one-way: check the antennas or the settings at that end.", s.odd), style = MaterialTheme.typography.bodySmall, color = muted)
                if (s.unknown > 0) Text(tr("{0} neighbours are not known here (no announce heard), so they were not asked.", s.unknown), style = MaterialTheme.typography.bodySmall, color = muted)
            }
            GroupTitle("Devices asked")
            Card2 {
                for (n in r.nodes) {
                    val what = when (n.state) {
                        Crawl.State.OK -> "answered, ${n.items.size} neighbours"
                        Crawl.State.WAITING -> "waiting…"
                        Crawl.State.REFUSED -> "refused: ${n.text}"
                        Crawl.State.STOPPED -> "stopped"
                        Crawl.State.SILENT -> "no answer"
                    }
                    androidx.compose.material3.Text("${Node.label(n.addr)}: ${tr(what)}", style = MaterialTheme.typography.bodyMedium)
                }
            }
            val links = Crawl.links(r)
            if (links.isNotEmpty()) {
                GroupTitle("Links")
                Card2 {
                    for (l in links) {
                        Text("${Node.label(l.a)} ↔ ${l.bName}", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "first hears second ${snr(l.ab)} · second hears first ${snr(l.ba)}" + if (l.note.isNotEmpty()) " · ${l.note}" else "",
                            style = MaterialTheme.typography.bodySmall, color = muted,
                        )
                    }
                }
            }
        }
    }
}
