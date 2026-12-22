package dk.maarse.app.ui

import dk.maarse.app.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dk.maarse.app.Node
import dk.maarse.app.RemoteBatch

/**
 * Change the regions on up to ten repeaters, one at a time. Each repeater shows its own status;
 * one that does not answer is marked, not queued.
 */
@Composable
fun RepeaterBatchPage() {
    val nodes by Node.nodes.collectAsState()
    val rows by RemoteBatch.rows.collectAsState()
    val running by RemoteBatch.running.collectAsState()
    var query by remember { mutableStateOf("") }
    var strict by remember { mutableStateOf(false) }
    var names by remember { mutableStateOf("") }
    val picked = remember { mutableStateListOf<String>() }
    // This changes repeaters, so only the ones you control are listed (design rule 3): those that answered this device
    // as administrator (RepeaterAccess, the same list as My repeaters).
    dk.maarse.app.RepeaterAccess.records.collectAsState().value
    val repeaters = nodes.values.filter { kindOf(it) == NodeKind.REPEATER && dk.maarse.app.RepeaterAccess.state(it.addr) == dk.maarse.app.RepeaterAccess.State.CONTROL }
        .filter { query.isBlank() || Node.label(it.addr).contains(query, ignoreCase = true) || it.addr.startsWith(query.lowercase()) }
        .sortedWith(compareBy({ isUnnamed(Node.label(it.addr)) }, { Node.label(it.addr).lowercase() }))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Hint(tr("Change the regions on several repeaters. Up to {0}, one at a time. You must be an administrator of each one. A repeater that does not answer is marked and nothing is queued for it.", RemoteBatch.MAX))
        SearchField(query, { query = it }, tr("Search repeaters"))
        GroupTitle(tr("My repeaters ({0} of {1} chosen)", picked.size, RemoteBatch.MAX))
        if (repeaters.isEmpty()) Hint("None of your repeaters has answered you as administrator yet. Open a repeater under Repeaters and ask for its status; then it appears here.")
        CappedGroup(repeaters, keep = { it.addr in picked || !isUnnamed(Node.label(it.addr)) }, stateKey = "batch-repeaters") { n, _ ->
                val on = n.addr in picked
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !running) {
                    if (on) picked.remove(n.addr) else if (picked.size < RemoteBatch.MAX) picked.add(n.addr)
                }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(on, null)
                    androidx.compose.material3.Text(Node.label(n.addr), Modifier.padding(start = 8.dp))
                }
        }
        GroupTitle("New regions")
        Card2 {
            OutlinedTextField(names, { names = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Regions, e.g. dk, nordjylland") })
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { strict = !strict }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(strict, null); Text("Only carry traffic for these regions", Modifier.padding(start = 8.dp))
            }
        }
        Button(
            onClick = { RemoteBatch.setRegions(picked.map { a -> a to Node.label(a) }, strict, names) },
            enabled = !running && picked.isNotEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text(if (running) "Sending, one at a time…" else "Change ${picked.size} repeater" + if (picked.size == 1) "" else "s") }
        if (rows.isNotEmpty()) {
            GroupTitle("Status")
            Group {
                for (r in rows) GroupRow(r.name, when (r.status) {
                    RemoteBatch.Status.WAITING -> "Waiting"
                    RemoteBatch.Status.SENDING -> "Sending…"
                    RemoteBatch.Status.DONE -> r.note
                    RemoteBatch.Status.NO_ANSWER -> r.note
                    RemoteBatch.Status.REFUSED -> r.note
                }, last = r === rows.last()) {}
            }
        }
    }
}
