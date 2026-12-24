@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dk.maarse.app.ui

import androidx.compose.material3.Text as RawText
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.GpsFixed
import androidx.compose.material.icons.Icons
import android.Manifest
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dk.maarse.app.Node
import dk.maarse.app.PingTest
import dk.maarse.app.tr

/** A signal value as dB text in Advanced view, else as a word; a dash when unknown. */
private fun snr(v: Int?) = if (v == null) "–" else if (SettingsView.advanced) (if (v > 0) "+" else "") + v + " dB" else tr(signalWord(v))

/** The link choices in plain words in the Simple view (the stored values stay the same). */
private fun viaName(i: Int) = if (SettingsView.advanced) PingTest.VIA_NAMES[i] else listOf("Automatic", "Radio only", "Internet only", "Radio and internet in turn")[i]

/**
 * Tools > Connection test: the form, Start, and the results of repeated trace routes, optionally saving a position
 * with each ping (the radio's GPS fix, else the phone's).
 */
@Composable
fun PingPage() {
    val ctx = LocalContext.current
    val run by PingTest.run.collectAsState()
    val nodes by Node.nodes.collectAsState()
    var dest by remember { mutableStateOf("") }
    var count by remember { mutableStateOf("10") }
    var interval by remember { mutableStateOf("10") }
    var gps by remember { mutableStateOf(false) }
    var via by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> gps = ok }
    val busy = run?.finished == false

    var sheet by remember { mutableStateOf<String?>(null) }
    var find by remember { mutableStateOf("") }
    /** Shares the ping run as CSV text through the system share sheet. */
    fun export() {
        val r = run ?: return
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_SUBJECT, "ping-test.csv")
            putExtra(Intent.EXTRA_TEXT, PingTest.csv(r))
        }
        runCatching { ctx.startActivity(Intent.createChooser(i, tr("Export CSV"))) }
    }

    // The mockup's form: rows that open sheets, then one Start button across the width.
    Column(Modifier.fillMaxWidth()) {
        PageIntro(if (SettingsView.advanced) "Sends a trace route again and again and counts the answers." else "Sends a small test again and again and counts the answers.")
        WhyCard(tr(if (SettingsView.advanced) "It counts loss, round trip, hops and the worst SNR on the way. Use it on a walk or a drive to find how far you reach. A ping costs airtime, so keep the interval at 10 seconds or more." else "It counts how many tests get through, how long they take, how many stops they pass and how good the signal is. Use it on a walk or a drive to find how far you reach. Each test uses the radio, so keep the time between tests at 10 seconds or more."), "What does it measure?")
        Group(Modifier.padding(top = 8.dp)) {
            NavRow(if (SettingsView.advanced) "Target" else "Who to test with", Icons.Outlined.GpsFixed, value = if (dest.isEmpty()) tr("Choose") else Node.label(dest)) { if (!busy) sheet = "target" }
            NavRow(if (SettingsView.advanced) "Pings" else "How many test messages", Icons.Outlined.Repeat, value = count) { if (!busy) sheet = "count" }
            NavRow("Seconds between", Icons.Outlined.Timer, value = tr("{0} s", interval)) { if (!busy) sheet = "interval" }
            NavRow(if (SettingsView.advanced) "Links the pings may use" else "Which way the tests may go", Icons.Outlined.Hub, value = tr(viaName(via))) { if (!busy) sheet = "via" }
            ToggleRow("Save my position", if (SettingsView.advanced) "With each ping, for a walk or a drive" else "With each test, for a walk or a drive", gps, last = true) { on ->
                if (!on) gps = false
                else if (Node.hasLocation(ctx)) gps = true
                else permission.launch(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }
        if (via != 0) PageNote(if (SettingsView.advanced) "LoRa only and TCP only need a host with both a radio and internet links: the route is looked for again over that kind of link only." else "Radio only and Internet only need a host with both a radio and internet links: the route is looked for again over that kind of link only.")
        PrimaryButton(if (busy) "Stop" else "Start", {
            if (busy) PingTest.stop()
            else if (Regex("[0-9a-f]{32}").matches(dest)) PingTest.start(ctx, dest, count.toIntOrNull() ?: 10, interval.toIntOrNull() ?: 10, gps, via)
            else sheet = "target"
        }, Modifier.padding(16.dp), color = if (busy) Palette.c.bad else Color.Unspecified)
    }
    when (sheet) {
        "target" -> Sheet(if (SettingsView.advanced) "Target" else "Who to test with", { sheet = null }) {
            SearchField(find, { find = it }, tr("Name or address (32 hex characters)"))
            val f = find.trim().lowercase()
            if (Regex("[0-9a-f]{32}").matches(f)) Group { ListRow(f.take(8) + "…", raw = true, sub = tr("This address"), onClick = { dest = f; sheet = null }) }
            val known = nodes.values.filter { f.isEmpty() || Node.label(it.addr).lowercase().contains(f) || it.addr.startsWith(f) }
                .sortedWith(compareBy({ isUnnamed(Node.label(it.addr)) }, { Node.label(it.addr).lowercase() }))
            CappedGroup(known, keep = { it.addr == dest || !isUnnamed(Node.label(it.addr)) }, stateKey = "ping-target") { n, last ->
                val (name, code) = listName(Node.label(n.addr))
                val at = if (code != null && n.lastHeard > 0) tr("heard {0}", time(n.lastHeard)) else null
                ListRow(name, raw = true, sub = listOfNotNull(kindLabel(n), hopsText(n.hops), at, code).joinToString(" · "), trailing = Trailing.Radio(n.addr == dest), onClick = { dest = n.addr; sheet = null })
                if (!last) RowDivider(16.dp)
            }
            androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
        }
        "count" -> Sheet(if (SettingsView.advanced) "Pings" else "How many test messages", { sheet = null }) { ChoiceList(listOf("5", "10", "20", "50").map { it to it }, count, raw = true) { count = it; sheet = null } }
        "interval" -> Sheet("Seconds between", { sheet = null }) { ChoiceList(listOf("10", "20", "30", "60").map { it to tr("{0} s", it) }, interval, raw = true) { interval = it; sheet = null } }
        "via" -> Sheet(if (SettingsView.advanced) "Links the pings may use" else "Which way the tests may go", { sheet = null }) { ChoiceList(PingTest.VIA_NAMES.indices.map { i -> i.toString() to tr(viaName(i)) }, via.toString(), raw = true) { via = it.toInt(); sheet = null } }
    }
    Column(Modifier.fillMaxWidth()) {
        val r = run
        if (r != null) {
            val e = nodes[r.dest]
            val s = PingTest.summary(r, if (e?.lat != null && e.lon != null && (e.lat != 0.0 || e.lon != 0.0)) e.lat!! to e.lon!! else null)
            GroupTitle("Result")
            Card2 {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    LossRing(if (s.sent == 0) 0f else s.answered.toFloat() / s.sent)
                    Column(Modifier.weight(1f)) {
                        Text(tr("{0} of {1} answered", s.answered, s.sent), fontWeight = FontWeight.SemiBold)
                        Text(tr("{0} % lost", s.lossPct), style = Type.rowSub, color = Palette.c.textSub)
                    }
                }
                RoundTrips(r)
                if (s.avgMs != null) {
                    Text(tr("Round trip {0} / {1} / {2} ms (fastest / average / slowest)", s.minMs, s.avgMs, s.maxMs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (s.farthestM != null) {
                    Text(
                        tr(if (s.baseIsTarget) "Farthest answered ping: {0} m from the device" else "Farthest answered ping: {0} m from the first position", s.farthestM),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (s.byVia.size > 1) {
                Card2 {
                    for (v in s.byVia) Text(
                        tr(viaName(v.via)) + ": " + tr("{0} of {1} answered", v.answered, v.sent) + ", " + tr("{0} % lost", v.lossPct) +
                            (if (v.avgMs != null) ", " + (if (SettingsView.advanced) tr("round trip {0} ms on average, {1} hops on average", v.avgMs, v.avgHops) else tr("response time {0} ms on average", v.avgMs)) else ""),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Group(Modifier.padding(top = 8.dp)) { ListRow("Export CSV", leading = { Tile(Icons.Outlined.Download) }, trailing = Trailing.None, enabled = r.pings.isNotEmpty(), onClick = { export() }) }
            GroupTitle(if (SettingsView.advanced) "Pings" else "Test messages")
            Card2 {
                for (p in r.pings) {
                    val what = when (p.state) {
                        PingTest.State.OK -> "${p.rttMs} ms · " + hopsPlain(p.hops ?: 0) + " · " + tr("out {0}", snr(p.outMin)) + " · " + tr("back {0}", snr(p.backMin))
                        PingTest.State.WAITING -> tr("waiting…")
                        PingTest.State.ERROR -> tr("error: {0}", p.text)
                        PingTest.State.LOST -> tr("no answer")
                    }
                    Text("#${p.seq}  ${if (r.via != 0) "[" + viaName(p.via).substringBefore(" only") + "] " else ""}$what", style = MaterialTheme.typography.bodyMedium)
                    if (p.lat != null && p.lon != null) {
                        Text("%.5f, %.5f (±%d m)".format(p.lat, p.lon, p.accM ?: 0), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Track(r)
            }
        }
    }
}

/** How many answered, as a ring: green for the answered share. */
@Composable
private fun LossRing(share: Float) {
    val p = Palette.c
    Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(56.dp)) {
            val w = 6.dp.toPx(); val sz = androidx.compose.ui.geometry.Size(size.width - w, size.height - w)
            drawArc(p.bad.copy(alpha = 0.35f), 0f, 360f, false, Offset(w / 2, w / 2), sz, style = androidx.compose.ui.graphics.drawscope.Stroke(w))
            drawArc(p.ok, -90f, 360f * share, false, Offset(w / 2, w / 2), sz, style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round))
        }
        RawText("${(share * 100).toInt()} %", style = Type.tag, color = p.text)
    }
}

/** The round trip of each ping as a small line graph (a gap where no answer came). */
@Composable
private fun RoundTrips(r: PingTest.Run) {
    val ms = r.pings.map { if (it.state == PingTest.State.OK) it.rttMs else null }
    if (ms.count { it != null } < 2) return
    val max = ms.filterNotNull().max().coerceAtLeast(1)
    val c = Palette.c.accent
    Canvas(Modifier.fillMaxWidth().height(64.dp).padding(top = 10.dp)) {
        val step = size.width / (ms.size - 1).coerceAtLeast(1)
        var prev: Offset? = null
        ms.forEachIndexed { i, v ->
            if (v == null) { prev = null; return@forEachIndexed }
            val pt = Offset(i * step, size.height - v.toFloat() / max * size.height)
            prev?.let { drawLine(c, it, pt, 2.dp.toPx()) }
            drawCircle(c, 3.dp.toPx(), pt)
            prev = pt
        }
    }
}

/** Where the pings went out (green: answered, red: no answer). */
@Composable
private fun Track(r: PingTest.Run) {
    val pts = r.pings.filter { it.lat != null && it.lon != null && it.state != PingTest.State.WAITING }
    if (pts.size < 2) return
    val lat0 = pts.map { it.lat!! }.average()
    val k = Math.cos(lat0 * Math.PI / 180)
    val xs = pts.map { it.lon!! * k }
    val ys = pts.map { -it.lat!! }
    val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
    val span = maxOf(maxX - minX, maxY - minY, 1e-6)
    val ok = Color(0xFF2E9D58); val bad = Color(0xFFD1453B); val line = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxWidth().height(200.dp).padding(top = 8.dp)) {
        val pad = 14.dp.toPx()
        val w = size.width - 2 * pad; val h = size.height - 2 * pad
        /** Canvas position of ping [i] in the track drawing. */
        fun at(i: Int) = Offset(pad + ((xs[i] - minX) / span * w).toFloat(), pad + ((ys[i] - minY) / span * h).toFloat())
        for (i in 1 until pts.size) drawLine(line, at(i - 1), at(i), strokeWidth = 2f)
        for (i in pts.indices) drawCircle(if (pts[i].state == PingTest.State.OK) ok else bad, radius = 5.dp.toPx(), center = at(i))
    }
}
