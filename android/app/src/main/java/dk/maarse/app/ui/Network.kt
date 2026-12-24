@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dk.maarse.app.ui

import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material3.Text as RawText
import androidx.compose.ui.text.drawText
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.SettingsInputAntenna
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.ShowChart
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material3.TextButton

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dk.maarse.app.tr
import dk.maarse.app.Cmd
import dk.maarse.app.Conn
import dk.maarse.app.Mode
import dk.maarse.app.Names
import dk.maarse.app.Node
import dk.maarse.app.ScanNearby
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dk.maarse.app.Mapping
import dk.maarse.app.STATS
import dk.maarse.app.STAT_GROUPS
import dk.maarse.app.GPS_STATES
import dk.maarse.app.formatAgo
import dk.maarse.app.StatKey
import dk.maarse.app.StatusSource
import dk.maarse.app.formatStat

/** Pages behind the Mesh place's Details list and backbones. */
enum class NetPage(val title: String) { BACKBONE("Internet server"), BACKBONES("Internet servers"), ALERTS("Alerts"), NEIGHBOURS("Neighbours and routes"), NUMBERS("All numbers"), LOG("Log"), PAGES("Pages"), ANNOUNCES("Nearby") }

/**
 * Network: the net around you as a picture (you, the radios you hear, the backbones) with the state on top, then the
 * pages about the network, your node, other radio networks and, in the Advanced view, the numbers and the log.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun NetworkScreen(onPage: (NetPage) -> Unit, onConnect: (() -> Unit)? = null, go: (MePage) -> Unit) {
    val s by Node.stats.collectAsState()
    val conn by Node.conn.collectAsState()
    val alerts by Node.alerts.collectAsState()
    val nb by Node.neighbors.collectAsState()
    val bbs by Node.backbones.collectAsState()
    val ctx = LocalContext.current
    DisposableEffect(Unit) {
        Node.fastPoll = true
        Node.send(Cmd.getStats()); Node.send(Cmd.getNeighbors())
        if (dk.maarse.app.Calls.possible()) Node.send(Cmd.getBackbones())
        onDispose { Node.fastPoll = false }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 4.dp, bottom = 24.dp)) {
        // Set up a radio: a guided setup for a radio over Bluetooth that is not set up yet.
        run {
            var guide by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
            var skipped by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
            val myName = Node.me.collectAsState().value?.name.orEmpty()
            if (guide) SetupGuideDialog { guide = false }
            // "Yes, set it up now" in the first start asks for the guide; it opens as soon as the radio is connected.
            androidx.compose.runtime.LaunchedEffect(GuideRequest.pending, conn.state, conn.mode) {
                if (GuideRequest.pending && conn.mode == Mode.BLE && conn.state == Conn.State.ONLINE) { GuideRequest.pending = false; guide = true }
            }
            if (conn.mode == Mode.BLE && conn.state == Conn.State.ONLINE) {
                androidx.compose.runtime.LaunchedEffect(Unit) { Node.send(Cmd.getWifi()) }
                // A radio that already has a name has been set up; only a nameless one is "new".
                if (!skipped && myName.isBlank()) {
                    androidx.compose.material3.Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                        border = androidx.compose.foundation.BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary), color = MaterialTheme.colorScheme.surface) {
                        Column(Modifier.padding(14.dp)) {
                            Text("A new radio was found", fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                            Text("Set it up in about two minutes: what it does, a name, where it stands and how it reaches the network.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button({ guide = true }, Modifier.heightIn(min = 48.dp)) { Text("Set up this radio") }
                                OutlinedButton({ skipped = true }, Modifier.heightIn(min = 48.dp)) { Text("Not now") }
                            }
                        }
                    }
                } else androidx.compose.material3.TextButton({ guide = true }, Modifier.padding(horizontal = 8.dp)) { Text("Set up a radio") }
            }
        }
        val online = conn.state == Conn.State.ONLINE
        val off by Node.offline.collectAsState()
        val hasRadio = conn.mode == Mode.BLE || ((conn.mode == Mode.PHONE || conn.mode == Mode.SERVER) && dk.maarse.app.ModemBridge.enabled(ctx))
        val radioLost = hasRadio && conn.mode != Mode.BLE && !dk.maarse.app.ModemBridge.connected
        val links = s[5] ?: 0
        val (state, dot) = when {
            !online -> "Not connected" to Dot.WARN
            off -> "No connection" to Dot.WARN
            radioLost -> "Radio not connected" to Dot.WARN
            nb.isEmpty() && links == 0 -> "Connected, nobody in reach yet" to Dot.WARN
            else -> "All good" to Dot.OK
        }
        val via = when (conn.mode) {
            Mode.BLE -> Node.prefs.bleName ?: tr("your radio")
            Mode.REMOTE -> tr("your computer")
            else -> if (hasRadio && !radioLost) Node.prefs.bleName ?: tr("your radio") else tr("the internet")
        }
        NetHero(state, dot, tr("Via {0}", via), if (hasRadio && !radioLost) nb else emptyList(), bbs, airtime = if (hasRadio) s[41] else null) { onPage(NetPage.NEIGHBOURS) }
        if (!online && onConnect != null) PrimaryButton("Connect", onConnect, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        // The plain top: a few lines in everyday words and one button. The technical rows are behind Details below.
        if (online) {
            val person = Node.person.collectAsState().value
            Card2(Modifier.padding(top = 8.dp)) {
                if (hasRadio && !radioLost) Text(if (nb.isEmpty()) "Your radio does not hear other radios nearby yet." else if (nb.size == 1) "Your radio hears 1 other radio nearby." else tr("Your radio hears {0} other radios nearby.", nb.size))
                if (links > 0) Text("You are connected to the internet.")
                TextButton(onClick = {
                    Node.send(Cmd.announce())
                    if (person?.state == dk.maarse.app.PersonState.MEMBER) Node.personSetup(dk.maarse.app.PersonOp.SYNC)
                }, Modifier.heightIn(min = 48.dp)) { Text("Update now") }
            }
        }
        val adv = SettingsView.advanced
        GroupTitle("The network")
        Group {
            NavRow("Neighbours and routes", Icons.Outlined.People) { onPage(NetPage.NEIGHBOURS) }
            NavRow("Nearby", Icons.Outlined.SettingsInputAntenna) { onPage(NetPage.ANNOUNCES) }
            NavRow("Repeaters", Icons.Outlined.Router, sub = tr("My repeaters first, then the others nearby")) { go(MePage.REPEATERS) }
            if (adv) NavRow("Signal per neighbour", Icons.Outlined.ShowChart) { go(MePage.X_NEIGHBOURS) }
            if (bbs.isNotEmpty()) NavRow("Internet servers", Icons.Outlined.Public, value = bbs.size.toString()) { onPage(NetPage.BACKBONES) }
            NavRow("Alerts", Icons.Outlined.WarningAmber, value = if (alerts.isEmpty()) null else tr("{0} active", alerts.size), dot = if (alerts.isEmpty()) null else Dot.BAD, last = true) { onPage(NetPage.ALERTS) }
        }
        // The radio group is only for a radio in use: with the phone as the node and no radio it has nothing to show.
        val showRadio = hasRadio || conn.mode == Mode.REMOTE
        if (showRadio) GroupTitle("Your radio")
        if (showRadio) Group {
            NavRow("Role and regions", Icons.Outlined.Tune, value = listOfNotNull(tr(roleSummary().substringBefore(" · ")), Node.regions.collectAsState().value?.names?.split(",")?.firstOrNull { it.isNotBlank() }?.let { tr(regionTitle(it)) }).joinToString(" · ").takeIf { online }) { go(MePage.RADIO) }
            if (adv) NavRow("Administrators", Icons.Outlined.Key) { go(MePage.ADMINS) }
            if (adv && (conn.mode == Mode.PHONE || conn.mode == Mode.SERVER)) NavRow("Internet and sharing", Icons.Outlined.Public) { go(MePage.HOST) }
            if (adv) NavRow("Server on this phone", Icons.Outlined.Dns, value = tr(if (conn.mode == Mode.SERVER) "On" else "Off")) { go(MePage.SERVER) }
            // "Announce now" lives on Profile and account (Advanced), as in the mockup.
        }
        GroupTitle("Other radio networks")
        Group { NavRow("MeshCore", Icons.Outlined.Hub, sub = tr("A separate identity for writing with MeshCore users"), tag = "MeshCore" to TagKind.MESHCORE, last = true) { go(MePage.MESHCORE) } }
        // Everything technical sits behind Details, closed until asked for.
        var detailsOpen by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
        TextButton({ detailsOpen = !detailsOpen }, Modifier.padding(horizontal = 12.dp, vertical = 4.dp).heightIn(min = 48.dp)) { Text(tr("Details") + if (detailsOpen) " ▴" else " ▾") }
        if (detailsOpen) Group {
            if (adv) NavRow("All numbers", Icons.Outlined.FormatListBulleted) { onPage(NetPage.NUMBERS) }
            if (adv) NavRow("Log", Icons.Outlined.FormatListBulleted) { onPage(NetPage.LOG) }
            NavRow("Troubleshooting", Icons.Outlined.Build, sub = tr("Shortcut · You › Tools"), category = Category.APP, shortcut = true, last = true) { go(MePage.TROUBLE) }
        }
    }
}

/**
 * The picture at the top of Network: you in the middle, the radios you hear around you (green, solid) and the
 * backbones above (blue, dashed), with the state and three numbers. A tap opens the neighbours.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun NetHero(state: String, dot: Dot, via: String, nb: List<dk.maarse.app.Neighbor>, bbs: List<dk.maarse.app.Ev.Backbone>, airtime: Int?, onClick: () -> Unit) {
    val p = Palette.c
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val near = nb.sortedByDescending { it.snr }.take(4).map { n ->
        val addr = Node.nodes.value.keys.firstOrNull { it.startsWith(n.prefix) }
        // Names, not hex: an unnamed node is "Unnamed · 4391".
        friendlyName(addr?.let { Node.label(it) } ?: n.prefix.take(8))
    }
    // A backbone by its short name ("nj01"), not its whole host name.
    val back = bbs.take(2).mapIndexed { i, b -> if (SettingsView.advanced) backboneAddress(b).substringBefore('.') else backboneName(b, i, bbs.size) }
    val me = tr("You")
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(Radius.card).background(p.surface)
            .clickable(onClick = onClick).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.clip(Radius.pill).background(if (dot == Dot.OK) p.okContainer else p.warnContainer).padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusDot(dot)
                Text(state, style = Type.rowSub.copy(fontWeight = FontWeight.SemiBold), color = p.text)
            }
            Spacer(Modifier.weight(1f))
            RawText(via, style = Type.rowSub, color = p.textSub, maxLines = 1)
        }
        val green = p.accent; val blue = Color(Category.NETWORK.color); val amber = p.warn
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(170.dp)) {
            val c = androidx.compose.ui.geometry.Offset(size.width / 2, size.height * 0.55f)
            val r = 20.dp.toPx()
            val label = androidx.compose.ui.text.TextStyle(color = p.textSub, fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp))
            /** Draws one node of the picture with its initial and a label under it. */
            fun node(at: androidx.compose.ui.geometry.Offset, text: String, color: Color, initial: String) {
                drawCircle(p.surface, 14.dp.toPx(), at); drawCircle(color, 14.dp.toPx(), at, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                val t = measurer.measure(initial, label.copy(color = p.text, fontWeight = FontWeight.Bold))
                drawText(t, topLeft = at - androidx.compose.ui.geometry.Offset(t.size.width / 2f, t.size.height / 2f))
                val l = measurer.measure(if (isUnnamed(text)) "· " + text.substringAfterLast(" · ") else text.take(14), label)
                val lp = androidx.compose.ui.geometry.Offset((at.x - l.size.width / 2f).coerceIn(0f, size.width - l.size.width), at.y + 16.dp.toPx())
                // Paint the card colour behind the label so a link line never crosses the text.
                drawRect(p.surface, lp - androidx.compose.ui.geometry.Offset(3.dp.toPx(), 1.dp.toPx()),
                    androidx.compose.ui.geometry.Size(l.size.width + 6.dp.toPx(), l.size.height + 2.dp.toPx()))
                drawText(l, topLeft = lp)
            }
            back.forEachIndexed { i, b ->
                val at = androidx.compose.ui.geometry.Offset(size.width * (if (i == 0) 0.22f else 0.82f), size.height * 0.16f)
                drawLine(blue, c, at, 2.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
                node(at, b, blue, "◎")
            }
            val angles = listOf(200f, 340f, 150f, 30f)
            near.forEachIndexed { i, n ->
                val a = Math.toRadians(angles[i].toDouble())
                val at = androidx.compose.ui.geometry.Offset(c.x + (size.width * 0.33f) * Math.cos(a).toFloat(), c.y - (size.height * 0.30f) * Math.sin(a).toFloat() + size.height * 0.12f)
                drawLine(if (i % 2 == 0) green else amber, c, at, 2.dp.toPx())
                node(at, n, if (i % 2 == 0) green else amber, if (isUnnamed(n)) "?" else n.take(1).uppercase())
            }
            drawCircle(green, r, c)
            val t = measurer.measure(me, label.copy(color = p.onAccent, fontWeight = FontWeight.Bold, fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp)))
            drawText(t, topLeft = c - androidx.compose.ui.geometry.Offset(t.size.width / 2f, t.size.height / 2f))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HeroPill(nb.size.toString(), if (nb.size == 1) "neighbour" else "neighbours")
            HeroPill(bbs.size.toString(), if (bbs.size == 1) "internet server" else "internet servers")
            airtime?.let { HeroPill(formatStat(41, it), "airtime") }
        }
    }
}

/** A small pill with a number and what it counts. */
@Composable
private fun HeroPill(value: String, label: String) {
    val p = Palette.c
    Row(Modifier.clip(Radius.pill).background(p.surface2).padding(horizontal = 10.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        RawText(value, style = Type.rowSub.copy(fontWeight = FontWeight.Bold), color = p.text)
        Text(label, style = Type.rowSub, color = p.textSub)
    }
}

/** The numbers that were on the network page: airtime, battery, in short and the tiles; now at the top of All numbers. */
@Composable
private fun NetworkNumbers() {
    val s by Node.stats.collectAsState()
    val conn by Node.conn.collectAsState()
    val ctx = LocalContext.current
    val online = conn.state == Conn.State.ONLINE
    val person by Node.person.collectAsState()
    val hasRadio = conn.mode == Mode.BLE || ((conn.mode == Mode.PHONE || conn.mode == Mode.SERVER) && dk.maarse.app.ModemBridge.enabled(ctx))
    val radioLost = hasRadio && conn.mode != Mode.BLE && !dk.maarse.app.ModemBridge.connected
    val near = if (hasRadio && !radioLost) s[83] ?: 0 else 0
    val links = s[5] ?: 0
    val role = s[7]?.let { Names.ROLES.getOrElse(it) { null } }?.let { tr(it).lowercase() }
    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (online && hasRadio && s.isNotEmpty()) {
            val permille = s[41] ?: 0
            Card2 {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Airtime, last hour", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    Text(formatStat(41, permille) + " of 10 %", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                LinearProgressIndicator(
                    progress = { (permille / 100f).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(99.dp)),
                    color = if (permille > 80) Amber else MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
                Text("The legal limit is 10 %. Nothing is sent when the limit is reached.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (online && s.isNotEmpty()) {
            val source = if (conn.mode == Mode.BLE) StatusSource.RADIO else StatusSource.HOST
            BatteryCard(s, source)
            if (hasRadio) InShortCard(s, airtime = false)
        }
        if (online && s.isNotEmpty()) {
            // Only the tiles that apply.
            val tiles = buildList<@Composable (Modifier) -> Unit> {
                add { m -> Tile(m, "Post office", "${s[61] ?: 0} kept", s[60]?.takeIf { it > 0 }?.let { "for ${plural(it, "person", "people")}" } ?: "mail for people away") }
                if (links > 0) add { m -> Tile(m, "Backbone", plural(links, "link"), s[72]?.let { plural(it.toInt(), "known device") } ?: "internet links") }
                if ((s[96] ?: 0) > 0 || role == "relay") add { m -> Tile(m, "Carrying", "${s[96] ?: 0}", "messages for others") }
                if (hasRadio) add { m -> Tile(m, "Radio", if (near > 0) plural(near, "radio") else "none heard", "nearby over LoRa") }
            }
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val across = if (isWide()) 4 else 2
                tiles.chunked(across).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { it(Modifier.weight(1f)) }
                        repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                if (person?.state == dk.maarse.app.PersonState.MEMBER) TextButton(onClick = { Node.personSetup(dk.maarse.app.PersonOp.SYNC) }, Modifier.heightIn(min = 48.dp)) { Text("Sync now") }
            }
        }
    }
}

/** The MeshCore status card: shown once a MeshCore radio is set up. A marker, not a theme. */
@Composable
internal fun MeshCoreCard() {
    val link by Node.mcLink.collectAsState()
    val mc by Node.meshcoreAccess.collectAsState()
    if (link.state == 0 || !mc.allowed) return
    val ready = link.state == 2
    Card2 {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("MeshCore", color = Mc.color, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
            NetworkTag("separate network")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (ready) MaterialTheme.colorScheme.primary else if (link.state == 1) Amber else MaterialTheme.colorScheme.onSurfaceVariant))
            Spacer(Modifier.width(8.dp))
            Text(if (ready) "Radio connected" else if (link.state == 1) "Connecting to the MeshCore radio" else "MeshCore radio not available", fontWeight = FontWeight.SemiBold)
        }
        if (ready) {
            val repeaters = mc.nodes.count { it.type == 2 }
            Text(tr("Hears {0}, {1} of them.", plural(mc.nodes.size, "node"), plural(repeaters, "repeater")) + " " + tr("Messages go out as floods until a path is learned."),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            MeshCoreActions(Modifier.padding(top = 4.dp))
        } else if (link.note.isNotBlank()) Text(link.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A card with a title, a large value and a line under it. */
@Composable
private fun Tile(modifier: Modifier, title: String, value: String, sub: String) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Shows the content of one network page. */
@Composable
fun NetPageContent(p: NetPage) {
    when (p) {
        NetPage.ALERTS -> AlertsPage()
        NetPage.NEIGHBOURS -> NeighboursPage()
        NetPage.NUMBERS -> Column(Modifier.verticalScroll(rememberScrollState())) { AllStats() }
        NetPage.BACKBONES -> BackbonesPage()
        NetPage.LOG -> LogView()
        NetPage.BACKBONE -> BackbonePage()
        NetPage.PAGES -> PagesPage()
        NetPage.ANNOUNCES -> AnnouncesPage()
    }
}

/** The neighbours page: the scan card and the radios heard directly, named ones first, with their signal. */
@Composable
private fun NeighboursPage() {
    val nb by Node.neighbors.collectAsState()
    DisposableEffect(Unit) {
        Node.fastPoll = true
        Node.send(Cmd.getNeighbors())
        onDispose { Node.fastPoll = false }
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        ScanCard()
        if (nb.isEmpty()) Group { ListRow("No radios heard directly yet", trailing = Trailing.None) }
        else {
            // Names, not hex; the signal as a badge. later: a sparkline needs a signal history per neighbour.
            class Row2(val n: dk.maarse.app.Neighbor, val addr: String?, val title: String)
            val list = nb.map { n -> val addr = Node.nodes.value.keys.firstOrNull { it.startsWith(n.prefix) }
                Row2(n, addr, friendlyName(addr?.let { Node.label(it) } ?: n.prefix.take(8))) }
                .sortedWith(compareByDescending<Row2> { !isUnnamed(it.title) }.thenByDescending { it.n.snr }.thenBy { if (it.n.ageS >= 0) it.n.ageS else Long.MAX_VALUE })
            CappedGroup(list, keep = { !isUnnamed(it.title) }, stateKey = "neighbours") { r, last ->
                val n = r.n; val addr = r.addr
                val person = addr?.let { Node.nodes.value[it] }?.let { kindOf(it) == NodeKind.PERSON } == true
                val sub = if (n.ageS >= 0) tr("heard {0}", time(System.currentTimeMillis() - n.ageS * 1000)) else tr("heard {0}×", n.count) + (if (n.rssi != 0 && SettingsView.advanced) " · ${n.rssi} dBm" else "")
                val (title, code) = listName(r.title)
                ListRow(title, raw = true, sub = listOfNotNull(sub, code).joinToString(" · "),
                    leading = { if (person) Tile(Icons.Outlined.Person, category = Category.PEOPLE) else Tile(Icons.Outlined.CellTower, category = Category.NETWORK) },
                    trailing = Trailing.Custom { SignalBadge(n.snr, none = if (n.ageS >= 0) "no signal value" else "not heard") })
                if (!last) RowDivider(60.dp)
            }
        }
        PageNote("Trace a route from a contact's page.")
    }
}

/** "Scan nearby": who answers right now, and how well they hear us. */
@Composable
internal fun ScanCard(neighbours: Boolean = true) {
    val scan by ScanNearby.state.collectAsState()
    val nodes by Node.nodes.collectAsState()
    val context = LocalContext.current
    var own by remember { mutableStateOf(Mapping.own(context)) }
    var picked by remember { mutableStateOf<ScanNearby.Hit?>(null) }
    SecondaryButton(if (scan.scanning) tr(if (SettingsView.advanced) "Scanning…" else "Looking…") else tr("Find radios and names"), { ScanNearby.start() }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), enabled = !scan.scanning)
    scan.note?.let { PageNote(it) }
    if (scan.hits.isNotEmpty()) {
        GroupTitle(if (SettingsView.advanced) "Answered the scan" else "Radios that answered")
        Group {
            // Unnamed ones last.
            val hits = scan.hits.sortedBy { isUnnamed(if (it.addr in nodes) Node.label(it.addr) else it.addr.take(8)) }
            hits.forEachIndexed { i, hit ->
                // What the answer says it is names an unnamed one.
                val repeater = hit.role in 1..3
                val label = if (hit.addr in nodes) Node.label(hit.addr) else hit.addr.take(8)
                val unnamed = isUnnamed(label)
                val title = if (unnamed) unnamedKind(if (repeater) NodeKind.REPEATER else Node.kindOfPrefix(hit.addr)) else label
                ListRow(title, raw = true,
                    sub = listOfNotNull(
                        tr(roleName(hit.role)),
                        if (hit.moving) tr("moving") else null,
                        hit.upSnr?.let { if (SettingsView.advanced) tr("It hears us {0} dB", it) else tr("It hears us: {0}", tr(signalWord(it))) },
                        if (unnamed) hit.addr.take(4) else null,
                    ).joinToString(" · "),
                    leading = { if (repeater) Tile(Icons.Outlined.CellTower, category = Category.NETWORK) else Tile(Icons.Outlined.Person, category = Category.PEOPLE) },
                    trailing = Trailing.Custom { SignalBadge(hit.snr) }, onClick = { picked = hit })
                if (i < hits.lastIndex) RowDivider(60.dp)
            }
        }
    }
    picked?.let { hit ->
        val title = friendlyName(if (hit.addr in nodes) Node.label(hit.addr) else hit.addr.take(8))
        Sheet(title, { picked = null }, rawTitle = true) {
            val ours = hit.addr in own
            Group {
                ListRow(if (SettingsView.advanced) tr("We hear it {0} dB", hit.snr) else tr("We hear it: {0}", tr(signalWord(hit.snr))), trailing = Trailing.None); RowDivider()
                ListRow("Mine: leave out of wardriving",
                    trailing = Trailing.Toggle(ours) { Mapping.setOwn(context, hit.addr, it); own = Mapping.own(context) })
            }
        }
    }
    if (neighbours) GroupTitle("Heard directly")
}

/** The word for a scanned radio's role. */
private fun roleName(role: Int) = when (role) { 1 -> "Repeater"; 2 -> if (SettingsView.advanced) "Relay" else "Helper"; 3 -> if (SettingsView.advanced) "Anchor" else "Main repeater"; else -> if (SettingsView.advanced) "Node" else "Radio" }

/** All numbers (mockup): the LoRa radio, the data through the radio, then the raw counters as one block of text. */
@Composable
private fun AllStats() {
    val s by Node.stats.collectAsState()
    Column(Modifier.padding(bottom = 16.dp)) {
        StatusOverview(s)
        val conn by Node.conn.collectAsState()
        val ownNode = conn.mode == Mode.PHONE && !Node.hasRadio()
        if (ownNode && s.isNotEmpty()) Hint("These numbers come from the phone itself. No radio is connected.")
        if (s.isEmpty()) Hint("No numbers yet.")
        else {
            GroupTitle("Counters")
            val rows = s.keys.sorted().map { k -> tr(STATS[k]?.label ?: "Key $k") to tr(formatStat(k, s[k] ?: 0)) }
            val width = rows.maxOf { it.first.length } + 2
            Group {
                RawText(rows.joinToString("\n") { (l, v) -> l.padEnd(width) + v }, Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    style = Type.rowSub.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), color = Palette.c.text)
            }
        }
    }
}

/** The alerts page: sensor alarms and official alerts. */
@Composable
private fun AlertsPage() {
    val list by Node.alerts.collectAsState()
    val sensors by dk.maarse.app.Sensors.list.collectAsState()
    val alarms = (sensors ?: emptyList()).filter { it.alarm != null }
    // Mockup: a banner for an alarm going on, then two groups, each with an empty row when quiet.
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        alarms.firstOrNull()?.let { s ->
            Banner(BannerKind.ALARM, Icons.Outlined.WarningAmber, s.title, s.alarm ?: "", Modifier.padding(top = 8.dp), raw = true,
                action = tr("Acknowledge"), onAction = { dk.maarse.app.Sensors.dismiss(s.node) }) { SensorNav.open(s.node) }
        }
        GroupTitle("Sensor alarms")
        Group {
            if (alarms.isEmpty()) ListRow("No sensor alarms", trailing = Trailing.None)
            alarms.forEachIndexed { i, s ->
                ListRow(s.title, raw = true, sub = s.alarm, leading = { Tile(Icons.Outlined.Sensors, danger = true) }, onClick = { SensorNav.open(s.node) })
                if (i < alarms.lastIndex) RowDivider(60.dp)
            }
        }
        GroupTitle("Official alerts")
        if (list.isEmpty()) Group { ListRow("No alerts right now", trailing = Trailing.None) }
        list.reversed().forEach { AlertCard(it) }
    }
}

/** The log page, newest line first, translated when shown. */
@Composable
private fun LogView() {
    val l by Node.log.collectAsState()
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
        // Lines are written in English (logcat keeps them so); the page translates them when it shows them.
        l.reversed().forEach { line ->
            val at = line.indexOf("  ")
            val shown = if (at in 1..9) line.substring(0, at + 2) + tr(line.substring(at + 2)) else line
            RawText(shown, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 1.dp))
        }
    }
}

/** The backbone opened from the Network screen (its link id). */
private var selectedBackbone = 0

/** The host part of an internet link's name. */
private fun backboneAddress(b: dk.maarse.app.Ev.Backbone) =
    b.name.removePrefix("tcp out ").removePrefix("tcp in ").substringBeforeLast(":")

/** The name shown for an internet server: a friendly label in the simple view, the address in Advanced. */
private fun backboneName(b: dk.maarse.app.Ev.Backbone, index: Int = 0, count: Int = 1): String =
    if (SettingsView.advanced) backboneAddress(b) else tr("Må:rse server") + if (count > 1) " ${index + 1}" else ""

/** A connection age as rough text in seconds, minutes, hours or days. */
private fun upFor(s: Long) = when {
    s < 120 -> "$s s"
    s < 7200 -> "${s / 60} min"
    s < 172800 -> "${s / 3600} h"
    else -> "${s / 86400} days"
}

/** The one line under an internet server: kind, post office, relay and how long it has been connected. */
private fun backboneSummary(b: dk.maarse.app.Ev.Backbone) = buildList {
    if (SettingsView.advanced) add(tr(if (b.flags and 1 != 0) "server" else "host"))
    if (b.flags and 4 != 0) add(tr("post office"))
    if (b.flags and 8 != 0 && SettingsView.advanced) add(tr("relay"))
    add(tr("Connected for {0}", upFor(b.upSecs)))
}.joinToString(" · ")

/** One backbone: what it is, how well we reach it, and tests. */
/** The backbones this node is linked to over the internet; one opens its page. */
@Composable
private fun BackbonesPage() {
    val bbs by Node.backbones.collectAsState()
    Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 8.dp)) {
        if (bbs.isEmpty()) Hint("No backbone links right now.")
        else Group {
            bbs.forEachIndexed { i, b -> NavRow(backboneName(b, i, bbs.size), Icons.Outlined.Public, sub = backboneSummary(b), last = i == bbs.lastIndex) { selectedBackbone = b.link; NetNav.open(NetPage.BACKBONE) } }
        }
    }
}

/** Lets a network sub-page open another one (set by the shell). */
object NetNav { var open: (NetPage) -> Unit = {} }

/**
 * The page of one internet server: facts, response time and, behind Details or in Advanced view, call and speed tests.
 */
@Composable
private fun BackbonePage() {
    val bbs by Node.backbones.collectAsState()
    val rtt by Node.traceRtt.collectAsState()
    val traces by Node.traces.collectAsState()
    val speed by dk.maarse.app.Calls.speed.collectAsState()
    DisposableEffect(Unit) { Node.send(Cmd.getBackbones()); onDispose { } }
    val b = bbs.firstOrNull { it.link == selectedBackbone } ?: run {
        Text("The link is down.", Modifier.padding(24.dp)); return
    }
    val known = b.addr.isNotEmpty() && b.addr.trim('0').isNotEmpty()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Card2 {
            Text(backboneName(b, bbs.indexOf(b), bbs.size), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (SettingsView.advanced) Text(b.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Group {
            ListRow(if (b.flags and 1 != 0) "Server" else "Computer", sub = tr("Connected for {0}", upFor(b.upSecs)), trailing = Trailing.None)
            if (b.flags and 4 != 0) { RowDivider(); ListRow("Post office", sub = tr("Keeps mail for people who are away"), trailing = Trailing.None) }
        }
        if (!known) Text("Its address is not heard yet; tests come when it has announced itself.", Modifier.padding(16.dp))
        else {
            GroupTitle("Response time")
            Card2 {
                val t = traces.firstOrNull { it.dest == b.addr }
                Text(rtt[b.addr]?.let { (if (SettingsView.advanced) "Round trip ${it} ms" else tr("Response time {0} ms", it)) + (t?.let { tr -> " · " + hopsPlain(tr.path.size) } ?: "") } ?: "Not measured yet")
                TextButton(onClick = { Node.trace(b.addr) }) { Text("Measure") }
            }
        }
        val technical = @Composable {
            Card2 {
                val roles = buildList {
                    if (b.flags and 2 != 0) add("has a radio")
                    if (b.flags and 8 != 0) add("relay (for hosts behind a router)")
                }
                Text("Version ${b.version.ifEmpty { "unknown" }}")
                if (roles.isNotEmpty()) Text(roles.joinToString(", ") { tr(it) })
                Text(if (b.regions == 0) tr("Regions: none set") else tr("Regions: {0}", b.regions))
                if (known) Text("Address ${b.addr.take(8)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (known && b.flags and 16 != 0) {
                GroupTitle("Call test")
                Card2 {
                    Text("Hear how calls sound through this server. The call screen shows lost packets.", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { dk.maarse.app.Calls.startTest(b.addr, 1) }, Modifier.weight(1f)) { Text("Music") }
                        FilledTonalButton(onClick = { dk.maarse.app.Calls.startTest(b.addr, 2) }, Modifier.weight(1f)) { Text("Echo") }
                    }
                    Text("Echo: say something; it comes back after one second.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                GroupTitle("Speed test")
                Card2 {
                    val kbs = if (speed.ms > 0) speed.bytes * 1000.0 / speed.ms / 1024 else 0.0
                    val loss = if (speed.got + speed.lost > 0) 100.0 * speed.lost / (speed.got + speed.lost) else 0.0
                    Text(when {
                        speed.running && speed.got == 0 -> speed.note
                        speed.got > 0 -> "%.1f KB/s · %d packets · %.1f %% lost%s".format(kbs, speed.got, loss, if (speed.running) " (measuring…)" else "")
                        speed.note.isNotEmpty() -> speed.note
                        else -> "Five seconds of data from the server, as fast as calls may send."
                    })
                    if (!speed.running && speed.got > 0) Text(verdict(loss), fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { dk.maarse.app.Calls.startTest(b.addr, 3) }, enabled = !speed.running) { Text("Start") }
                }
            }
        }
        if (SettingsView.advanced) technical() else Fold2("Details") { technical() }
    }
}

/** A plain verdict on a speed test from its share of lost packets. */
private fun verdict(lossPct: Double) = when {
    lossPct < 1 -> "Good connection"
    lossPct < 5 -> "Fair: calls may crackle now and then"
    else -> "Poor: calls will break up"
}

/** One label and value row of the numbers overview. */
@Composable
private fun OverviewRow(label: String, value: String, divider: Boolean = false) {
    ListRow(label, trailing = Trailing.Value(value))
    if (divider) RowDivider()
}

/**
 * The top of the numbers page, in plain words: is the LoRa radio connected, how much data went through
 * it (LoRa, Bluetooth, USB) and what the GPS sees. Same content as the web client's status page.
 */
@Composable
private fun StatusOverview(s: Map<Int, Int>, full: Boolean = false) {
    val conn by Node.conn.collectAsState()
    val bytes = { k: Int -> formatStat(k, s[k] ?: 0) }
    // 0. The radio's battery, big and at the top.
    if (full && s.isNotEmpty()) BatteryCard(s, if (conn.mode == Mode.BLE) StatusSource.RADIO else StatusSource.HOST)
    // 1. The LoRa radio.
    GroupTitle("LoRa radio")
    Group {
        val radios = s[114]
        when {
            conn.state != Conn.State.ONLINE -> OverviewRow("Connection", "Not connected")
            conn.mode == Mode.BLE -> OverviewRow("Connection", "Connected over Bluetooth")
            radios != null && radios > 0 -> {
                OverviewRow("Connection", "Connected", divider = s[115] != null)
                s[115]?.let { OverviewRow("Last heard from it", formatAgo(it)) }
            }
            radios != null -> OverviewRow("Connection", "No radio connected")
            else -> OverviewRow("Connection", "Asking…")
        }
    }
    if (conn.state == Conn.State.ONLINE && s[114] == 0 && conn.mode != Mode.BLE)
        Hint("No LoRa radio is connected to this phone right now. Check that it is on, and that Bluetooth is set up for it under You › Radio.")
    // 2. Traffic.
    val rows = buildList {
        if (s[30] != null || s[32] != null) add("LoRa packets" to "${s[30] ?: 0} in · ${s[32] ?: 0} out")
        if (s[42] != null || s[43] != null) add("LoRa data" to "${bytes(42)} in · ${bytes(43)} out")
        s[41]?.let { add("LoRa airtime used (last hour)" to formatStat(41, it)) }
        s[108]?.let { add("Bluetooth" to formatStat(108, it)) }
        if (s[109] != null || s[110] != null) add("Bluetooth data" to "${bytes(109)} in · ${bytes(110)} out")
        if (s[111] != null || s[112] != null) add("USB data" to "${bytes(111)} in · ${bytes(112)} out")
        s[113]?.let { add("USB host last heard" to formatAgo(it)) }
    }
    GroupTitle("Data sent through the radio")
    Group { if (rows.isEmpty()) OverviewRow("Counters", "None from the radio yet") else rows.forEachIndexed { i, (k, v) -> OverviewRow(k, v, divider = i < rows.lastIndex) } }
    // 3. GPS: its own page has it (Radio › GPS); kept here only for the full view.
    if (!full) return
    GroupTitle("GPS")
    val gs = s[105]
    if (gs == null) {
        Hint("No GPS reported: the connected radio has no GPS module, or has not told its status yet.")
    } else {
        Group {
            OverviewRow("State", GPS_STATES.getOrElse(gs) { "$gs" }, divider = true)
            s[103]?.let { OverviewRow("Satellites in use", "$it", divider = true) }
            s[106]?.let { OverviewRow("Satellites in view", "$it", divider = true) }
            s[104]?.let { OverviewRow("Last position", formatAgo(it), divider = true) }
            s[107]?.let { OverviewRow("Data from the module", formatStat(107, it), divider = true) }
            val lat = s[116]; val lon = s[117]
            if (lat != null && lon != null) OverviewRow("Position", "%.5f°, %.5f°".format(lat / 1e7, lon / 1e7))
        }
        Hint(when (gs) {
            0 -> "The GPS is only switched on while you share your position. Turn it on under Profile and account."
            1 -> "The module is powered but sends nothing. If the byte count stays at 0, it is not talking to the radio."
            2 -> "The module works. It needs at least 4 satellites for a position: stay in the open, a first fix can take a few minutes."
            else -> "The position is shown on the Map."
        })
    }
}
