package dk.maarse.app.ui

import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CellTower
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text as RawText
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dk.maarse.app.CarMap
import dk.maarse.app.CheckIn
import dk.maarse.app.CheckInRules
import dk.maarse.app.Conn
import dk.maarse.app.Journey
import dk.maarse.app.JourneyRules
import dk.maarse.app.KnownNodes
import dk.maarse.app.Node
import dk.maarse.app.PositionSource
import dk.maarse.app.SignalRules
import dk.maarse.app.tr
import kotlinx.coroutines.delay

// "Are you OK?" and "A message's journey" (You > Tools). One sentence, one big button, details folded away.
// The same pages and words as the web client.

/** The intro line of a trip tool. */
@Composable
private fun TripLead(text: String) = PageIntro(text)

/** A translated note line. */
@Composable
private fun TripMuted(text: String) = PageNote(tr(text))

/** A warning note. */
@Composable
private fun TripWarn(text: String) = GuideNote(text, bad = true)

/** A large centred heading of a trip tool. */
@Composable
private fun TripHead(text: String, colour: Color = Color.Unspecified) = Text(
    text, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), color = if (colour == Color.Unspecified) Palette.c.text else colour, fontSize = 28.sp, lineHeight = 34.sp,
    fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
)

/** The primary button of the trip tools. */
@Composable
private fun TripButton(text: String, enabled: Boolean = true, height: Int = 60, onClick: () -> Unit) {
    PrimaryButton(text, onClick, Modifier.padding(horizontal = 16.dp, vertical = 6.dp).heightIn(min = height.dp), enabled = enabled)
}

/** The secondary button of the trip tools. */
@Composable
private fun TripSecond(text: String, onClick: () -> Unit) {
    SecondaryButton(text, onClick, Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
}

/** The people we can write to: those we know as people, have named, chosen as favourite or have a chat with. */
/**
 * The mockup's "Choose a device" sheet, one for every tool that needs a node: its name, what it is and how well it was heard.
 * [repeatersOnly] leaves out people and unknown nodes.
 */
@Composable
internal fun NodePickerSheet(chosen: String, onDismiss: () -> Unit, repeatersOnly: Boolean = false, onPick: (String) -> Unit) {
    val nodes by Node.nodes.collectAsState()
    Node.neighbors.collectAsState().value
    Node.nicknames.collectAsState().value
    val me by Node.me.collectAsState()
    val sensorNodes = (dk.maarse.app.Sensors.list.collectAsState().value ?: emptyList()).map { it.node }.toSet()
    var search by rememberSaveable { mutableStateOf("") }
    val rank = { k: NodeKind -> when (k) { NodeKind.PERSON -> 0; NodeKind.REPEATER -> 1; else -> 2 } }
    val list = nodes.values.filter { it.addr != me?.addr && usableAddr(it.addr) && it.addr !in sensorNodes && (!repeatersOnly || kindOf(it) == NodeKind.REPEATER) }
        .sortedWith(compareBy<dk.maarse.app.NodeEntry> { isUnnamed(Node.label(it.addr)) }.thenBy { rank(kindOf(it)) }.thenByDescending { it.lastHeard })
    val want = search.trim().lowercase()
    val found = list.filter { want.isEmpty() || Node.label(it.addr).lowercase().contains(want) || it.addr.startsWith(want) }.take(100)
    Sheet("Choose a device", onDismiss) {
        if (list.size > 8) SearchField(search, { search = it }, tr("Search by name"), Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        if (list.isEmpty()) PageNote(if (repeatersOnly) "No repeater heard yet." else "Nobody heard yet.")
        else NamedFirstGroup(found, unnamed = { isUnnamed(Node.label(it.addr)) }, keep = { it.addr == chosen }, stateKey = "node-picker", open = want.isNotEmpty()) { n, last ->
            val heard = snrOf(n.addr)?.let { tr(if (it >= 0) "heard well" else "heard weakly") }
            val (name, code) = listName(Node.label(n.addr))
            val at = if (code != null && n.lastHeard > 0) tr("heard {0}", time(n.lastHeard)) else null
            ListRow(name, raw = true, sub = listOfNotNull(kindLabel(n), heard, at, code).joinToString(" · "),
                leading = { if (kindOf(n) == NodeKind.REPEATER) Tile(Icons.Outlined.CellTower) else Avatar(if (code != null) "?" else name, n.addr, 36.dp) },
                trailing = Trailing.Radio(n.addr == chosen), onClick = { onPick(n.addr) })
            if (!last) RowDivider(64.dp)
        }
    }
}

/** A searchable list of people to pick one from, optionally only contacts. */
@Composable
private fun People(chosen: String = "", contactsOnly: Boolean = false, onPick: (String) -> Unit) {
    val nodes by Node.nodes.collectAsState()
    val nicknames by Node.nicknames.collectAsState()
    val me by Node.me.collectAsState()
    val person by Node.person.collectAsState()
    var search by rememberSaveable { mutableStateOf("") }
    val chats = remember { Node.db.lastPerConv().filter { it.conv.startsWith("dm:") }.map { it.conv.substringAfter(":") } }
    val favourites = Node.prefs.favUsers
    val own = buildSet { me?.addr?.let { add(it) }; person?.let { p -> add(p.person); p.devices.forEach { add(it.first) } } }
    // "Are you OK?" offers only contacts: favourites, named people and people we chat with.
    val all = (favourites + chats + nicknames.keys + if (contactsOnly) emptyList() else nodes.values.filter { isPerson(it) }.map { it.addr })
        .distinct().filter { usableAddr(it) && it !in own && nodes[it]?.let { n -> kindOf(n) != NodeKind.REPEATER } != false }
        .sortedWith(compareBy({ isUnnamed(Node.label(it)) }, { it !in favourites }, { it !in chats }, { Node.label(it).lowercase() }))
    if (all.size > 8) SearchField(search, { search = it }, tr("Search by name"), Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    val want = search.trim().lowercase()
    val shown = all.filter { want.isEmpty() || Node.label(it).lowercase().contains(want) || it.startsWith(want) }
    NamedFirstGroup(shown, unnamed = { isUnnamed(Node.label(it)) }, keep = { it == chosen }, stateKey = "people-picker", open = want.isNotEmpty()) { addr, last ->
        val name = friendlyName(Node.label(addr))
        ListRow(name, raw = true, leading = { Avatar(avatarTitle(name), addr, 36.dp) }, trailing = Trailing.Radio(addr == chosen), onClick = { onPick(addr) })
        if (!last) RowDivider(64.dp)
    }
    if (shown.isEmpty()) TripMuted("No contacts yet. Write to somebody first, or add them under Contacts.")
}

/** A duration as minutes and seconds, with hours when long. */
private fun mmss(ms: Long): String {
    val s = (ms.coerceAtLeast(0) + 999) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** A value that is read again each time the person comes back to the app (after a trip to Android's settings). */
@Composable
private fun resumed(read: () -> Boolean): Boolean {
    var value by remember { mutableStateOf(read()) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) value = read() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return value
}

/** What in Android's settings would make the warning late or silent, with a button for each. */
@Composable
private fun PhoneChecks() {
    val context = LocalContext.current
    val notify = resumed { CheckIn.notificationsAllowed(context) }
    val exact = resumed { CheckIn.exactAllowed(context) }
    val free = resumed { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }
    val packageUri = Uri.parse("package:" + context.packageName)
    val open = { i: Intent -> runCatching { context.startActivity(i) }; Unit }
    // One amber banner with its action, the most important problem first (mockup).
    val m = Modifier.padding(vertical = 8.dp)
    when {
        !notify -> Banner(BannerKind.WARN, Icons.Outlined.NotificationsOff, tr("Notifications are off"), tr("The phone cannot warn you."), m, action = tr("Allow"), onAction = {
            open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }) {
            open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
        !free -> Banner(BannerKind.WARN, Icons.Outlined.BatteryAlert, tr("Battery saving can stop Må:rse"), tr("Let it run in the background to be safe."), m, action = tr("Allow"), onAction = {
            open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri))
        }) {
            open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri))
        }
        !exact && android.os.Build.VERSION.SDK_INT >= 31 -> Banner(BannerKind.WARN, Icons.Outlined.Schedule, tr("Android may ring some minutes late"), tr("Allow alarms on the minute."), m, action = tr("Allow"), onAction = {
            open(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri))
        }) {
            open(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri))
        }
    }
}

/** The line that says it is not an emergency service. */
@Composable
private fun HonestNote() {
    // Mockup: one plain line, not a banner. What it needs to work is under Details.
    PageNote("It is not an emergency service. In danger: call 112.")
}

/** How the alarm is doing, from the status of its message. */
private fun alarmState(t: CheckInRules.Trip): String {
    val rows = Node.db.messages("dm:${t.contact}", 100).filter { it.id in t.rows }.map { it.status }
    return when {
        rows.any { it == "delivered" } -> "The alarm has arrived."
        rows.any { it == "mailbox" || it == "carried" } -> "The alarm is waiting for them in a post office."
        rows.any { it == "queued" } -> "The alarm is still on this phone: there is no connection. It goes out as soon as there is."
        else -> "The alarm is sent, but nobody has confirmed it yet."
    }
}

/** The Are you OK? page: choose who gets the alarm and how often, or follow and end a running trip. */
@Composable
fun AreYouOkPage() {
    val context = LocalContext.current
    val trip by CheckIn.trip.collectAsState()
    val conn by Node.conn.collectAsState()
    Node.nodes.collectAsState().value
    Node.msgVersion.collectAsState().value
    var contact by rememberSaveable { mutableStateOf("") }
    var every by rememberSaveable { mutableIntStateOf(60) }
    var ending by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf(false) }
    var everySheet by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { CheckIn.load(context); while (true) { now = System.currentTimeMillis(); delay(1000) } }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refused = !CheckIn.notificationsAllowed(context)
        if (!refused) CheckIn.start(context, contact, every)
    }
    val start = {
        val wanted = buildList {
            if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Node.prefs.usePhoneGps && !Node.hasLocation(context)) { add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION) }
        }
        // Already granted permissions answer at once.
        permissions.launch(wanted.toTypedArray())
    }
    val t = trip
    Column(Modifier.fillMaxWidth()) {
        if (t == null) {
            TripLead("Going somewhere alone? Pick a person who gets an alarm if you stop answering.")
            ChainCard(listOf(Icons.Outlined.Person to tr("You"), Icons.Outlined.Schedule to CheckInRules.every(every),
                Icons.Outlined.NotificationsActive to (if (contact.isEmpty()) tr("Gets the alarm") else tr("{0} gets an alarm", friendlyName(Node.label(contact))))))
            val problem = CheckIn.blocked()
            if (problem.isNotEmpty()) TripWarn(problem)
            GroupTitle("Who should get the alarm?")
            People(contact, contactsOnly = true) { contact = it }
            Group(Modifier.padding(top = 16.dp)) { NavRow("Ask me", Icons.Outlined.Schedule, value = CheckInRules.every(every), last = true) { everySheet = true } }
            if (everySheet) Sheet("Ask me", { everySheet = false }) {
                ChoiceList(CheckInRules.CHOICES.map { it.toString() to CheckInRules.every(it) }, every.toString(), raw = true) { every = it.toInt(); everySheet = false }
            }
            // The Start button sits right under the settings, so the banners and notes below never push it off the screen.
            TripButton("Start", enabled = problem.isEmpty() && contact.isNotEmpty()) { start() }
            if (contact.isEmpty()) TripMuted("Choose a person first.")
            TripMuted("They are told when it starts and when it ends.")
            PhoneChecks()
            if (refused && CheckIn.notificationsAllowed(context)) TripWarn("Notifications are off, so the phone cannot warn you.")
            if (PositionSource.radio(Node.stats.value) == null && !(Node.prefs.usePhoneGps && Node.hasLocation(context)))
                TripMuted("The alarm can carry your position if you allow location or use a radio with GPS.")
            OkGuideRow()
            HonestNote()
        } else {
            val name = friendlyName(Node.label(t.contact))
            when (t.phase) {
                CheckInRules.Phase.RUN -> {
                    TripLead(tr("It is on. {0} gets an alarm if you do not answer in time.", name))
                    RawText(mmss(t.due - now), Modifier.fillMaxWidth(), fontSize = 56.sp, lineHeight = 64.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
                    TripMuted(tr("Answer before {0}", CheckInRules.clock(t.due, now)))
                }
                CheckInRules.Phase.WARN -> {
                    TripHead("Are you OK?", MaterialTheme.colorScheme.error)
                    TripLead(tr("Tap the button, or {0} gets an alarm in {1}.", name, mmss(t.warnedAt + CheckInRules.GRACE_MS - now)))
                }
                CheckInRules.Phase.ALARM -> {
                    TripHead("The alarm has been sent", MaterialTheme.colorScheme.error)
                    TripLead(tr(alarmState(t)))
                }
            }
            TripButton("I am OK", height = 96) { CheckIn.ok(context) }
            TripSecond("End the trip") { ending = true }
            if (conn.state != Conn.State.ONLINE) TripWarn("No connection right now. Nothing can be sent until it is back.")
            PhoneChecks()
            TripMuted(
                t.pos?.let { tr("Last position {0} at {1}.", CheckInRules.coords(it), CheckInRules.clock(it.at, now)) }
                    ?: tr("No position yet. The alarm is sent without one."),
            )
        }
        if (t != null) HonestNote()
        WhyCard("The warning rings with the alarm volume. If you do not answer within 5 minutes, the alarm is sent as an ordinary message. Without a confirmation it is sent again, 3 times in all.", "How does it work?")
        Fold2("Details") {
            TripMuted("The warning rings with the alarm volume. If you do not answer within 5 minutes, the alarm is sent as an ordinary message. Without a confirmation it is sent again, 3 times in all.")
            TripMuted("It keeps working with the screen off. It stops working if the phone is off or out of battery, if Må:rse is force stopped, or if there is no connection to your contact.")
            TripMuted("After the phone has restarted, open Må:rse once to be sure that the connection is back.")
        }
        if (ending) AlertDialog(
            onDismissRequest = { ending = false }, text = { Text("End the trip? Your contact is told that you are fine.") },
            confirmButton = { TextButton({ CheckIn.end(context); contact = ""; ending = false }) { Text("End the trip") } },
            dismissButton = { TextButton({ ending = false }) { Text("Cancel") } },
        )
    }
}

/** A title that opens and closes more content. */
@Composable
internal fun Fold2(title: String, content: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton({ open = !open }, Modifier.padding(horizontal = 12.dp)) { Text(tr(title) + if (open) " ▴" else " ▾") }
    if (open) content()
}

/** The warning on top of whatever the app shows. */
@Composable
fun CheckInDialog() {
    val context = LocalContext.current
    val trip by CheckIn.trip.collectAsState()
    var hidden by remember { mutableStateOf<CheckInRules.Phase?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val t = trip ?: return
    if (t.phase == CheckInRules.Phase.RUN) { hidden = null; return }
    LaunchedEffect(t.phase) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    if (hidden == t.phase) return
    val name = friendlyName(Node.label(t.contact))
    AlertDialog(
        onDismissRequest = { hidden = t.phase },
        title = { Text(if (t.phase == CheckInRules.Phase.WARN) "Are you OK?" else "The alarm has been sent") },
        text = {
            Text(
                if (t.phase == CheckInRules.Phase.WARN) tr("Tap the button, or {0} gets an alarm in {1}.", name, mmss(t.warnedAt + CheckInRules.GRACE_MS - now))
                else tr("Tap I am OK to tell {0} that you are fine", name),
            )
        },
        confirmButton = { Button({ CheckIn.ok(context) }, Modifier.heightIn(min = 56.dp)) { Text("I am OK", style = MaterialTheme.typography.titleLarge) } },
        dismissButton = { TextButton({ hidden = t.phase }) { Text("Close") } },
    )
}

// ---------- a message's journey ----------

/** One leg of a journey in words. */
private fun legText(leg: JourneyRules.Leg, sf: Int): String = when {
    leg.internet -> tr("over the internet")
    leg.worst == null -> tr("by radio, signal not known")
    else -> tr("by radio: {0}", tr(SignalRules.word(SignalRules.percent(leg.worst!!, sf))))
}

/** The name of a stop on a journey. */
private fun stopName(way: JourneyRules.Way, i: Int): String = when {
    i == 0 -> tr("You")
    else -> way.stops[i].name?.let { friendlyName(it) } ?: tr("Unknown stop")
}

/** How many stops the way goes through. */
private fun summary(way: JourneyRules.Way): String = when (val between = way.stops.size - 2) {
    0 -> tr("Straight to them")
    1 -> tr("Through 1 stop")
    else -> tr("Through {0} stops", between)
}

/** The way to a contact: summary, map and stops with their legs. */
@Composable
private fun WayView(v: Journey.View, way: JourneyRules.Way) {
    val radio by Node.radio.collectAsState()
    val sf = radio?.sf ?: SignalRules.SF
    TripHead(summary(way))
    val internet = way.legs.count { it.internet }
    if (internet == way.legs.size) TripLead("The whole way goes over the internet.")
    else if (internet > 0) TripLead("Part of the way goes over the internet.")
    way.legs.filter { !it.internet }.mapNotNull { it.worst }.minOrNull()?.let {
        TripLead(tr("Weakest radio part: {0}", tr(SignalRules.word(SignalRules.percent(it, sf)))))
    }
    val placed = way.stops.indices.filter { way.stops[it].geo != null }
    val missing = way.stops.size - placed.size
    if (placed.size >= 2) {
        val names = placed.map { "${it + 1} ${stopName(way, it)}" to way.stops[it].geo!! }
        val ends = setOf(0, way.stops.lastIndex).filter { it in placed }.map { "${it + 1} ${stopName(way, it)}" }.toSet()
        JourneyMap(names, ends, JourneyRules.lines(way), Modifier.fillMaxWidth().height(300.dp))
        if (missing > 0) TripMuted(if (missing == 1) tr("1 stop has no known position and is not on the map.") else tr("{0} stops have no known position and are not on the map.", missing))
    } else TripMuted("Too few positions are known to draw a map.")
    way.stops.indices.forEach { i ->
        Row(
            Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RawText("${i + 1}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                RawText(stopName(way, i), fontWeight = FontWeight.SemiBold)
                if (way.stops[i].geo == null) TextSmall("Position not known")
            }
        }
        way.legs.getOrNull(i)?.let { leg ->
            RawText("↓ " + legText(leg, sf), Modifier.padding(start = 34.dp, top = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Small grey text. */
@Composable
private fun TextSmall(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** The journey tool: asks which way a message to a contact takes right now. */
@Composable
fun JourneyPage() {
    val context = LocalContext.current
    val view by Journey.view.collectAsState()
    Node.conn.collectAsState().value
    Node.nodes.collectAsState().value
    Node.msgVersion.collectAsState().value
    val phone = rememberPhonePosition()?.let { CarMap.Geo(it.latitude, it.longitude) }
    var target by rememberSaveable { mutableStateOf(view?.target ?: "") }
    var test by rememberSaveable { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { KnownNodes.refresh(context); while (true) { now = System.currentTimeMillis(); delay(1000) } }
    Column(Modifier.fillMaxWidth()) {
        TripLead("See which way a message to someone takes right now.")
        val problem = Journey.blocked()
        if (problem.isNotEmpty()) TripWarn(problem)
        var picking by remember { mutableStateOf(false) }
        Group(Modifier.padding(top = 8.dp)) {
            NavRow("Who?", Icons.Outlined.Person, value = if (target.isEmpty()) tr("Choose") else friendlyName(Node.label(target)), last = true) { picking = true }
        }
        if (picking) NodePickerSheet(target, { picking = false }) { Journey.reset(); target = it; picking = false }
        if (target.isEmpty()) return@Column
        val v = view?.takeIf { it.target == target }
        val waiting = v?.phase == Journey.Phase.WAIT
        // After no answer the node's own search may still be running: not asked again at once.
        val wait = if (v == null) 0 else if (v.phase == Journey.Phase.NO_ANSWER) v.at + 60_000 - now else v.at + JourneyRules.AGAIN_MS - now
        Group(Modifier.padding(top = 12.dp)) { ToggleRow("Also send a short test message", "They can read it in the chat", test, last = true) { test = it } }
        TripButton(if (waiting) "Looking for the way…" else "Show the way", enabled = problem.isEmpty() && !waiting && wait <= 0) { Journey.look(target, test, phone) }
        if (v != null) {
            when (v.phase) {
                Journey.Phase.WAIT -> TripMuted("This can take half a minute.")
                Journey.Phase.NO_ANSWER -> { TripHead("No answer"); TripLead("They may be switched off or out of reach right now. A message can still wait for them in a post office.") }
                Journey.Phase.ERROR -> { TripHead("That did not work"); TripLead(v.error) }
                Journey.Phase.DONE -> v.way?.let { WayView(v, it) }
            }
            v.testRow?.let { row ->
                val status = Node.db.messages("dm:$target", 100).firstOrNull { it.id == row }?.status
                if (status != null) TripMuted(
                    tr(
                        "Test message: {0}",
                        tr(
                            when {
                                status == "delivered" -> "delivered"
                                status == "mailbox" -> "waiting in a post office"
                                status == "queued" -> "waiting to be sent"
                                status.startsWith("error") -> "not sent"
                                else -> "sent, not confirmed yet"
                            },
                        ),
                    ),
                )
            }
        }
        Fold2("Details") {
            TripMuted("One small test packet is sent each time you tap. The first look at a contact may also search the network once for the way. Nothing appears in their chat.")
            TripMuted("This is the way right now. The next message can go another way, and mail kept in a post office takes another path.")
            TripMuted("A part is shown as internet when both ways report exactly +10 dB, the fixed value for internet links. A very good radio link can by chance read the same.")
            v?.way?.let { way ->
                way.legs.forEachIndexed { i, leg ->
                    TripMuted("${i + 1} → ${i + 2}: ${leg.out?.let { "$it dB" } ?: "–"} / ${leg.back?.let { "$it dB" } ?: "–"}" + way.stops[i + 1].id.let { if (it.isEmpty()) "" else "  ($it)" })
                }
                TripMuted(tr("Answer after {0} s", "%.1f".format(v.tookMs / 1000.0)))
            }
        }
    }
}
