package dk.maarse.app.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dk.maarse.app.Conn
import dk.maarse.app.CheckIn
import dk.maarse.app.CheckInRules
import dk.maarse.app.Mapping
import dk.maarse.app.Node
import dk.maarse.app.WarDrive
import dk.maarse.app.WarSync
import dk.maarse.app.tr

// ---------------------------------------------------------------------------------------------------
// Two guides for trips: "Set up Are you OK?" (mockup flow-ok) and "Your first wardriving trip" (flow-war).
// Each has a row ([OkGuideRow], [WarFirstTripRow]) that a page puts in its list, and a full-screen guide.
// ---------------------------------------------------------------------------------------------------

/** A value read again each time the person comes back to the app (after a trip to Android's settings). */
@Composable
private fun resumedValue(read: () -> Boolean): Boolean {
    var value by remember { mutableStateOf(read()) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) value = read() }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return value
}

// ---------------------------------------------------------------------------------------------------
// Are you OK?
// ---------------------------------------------------------------------------------------------------

private enum class OkStep { WHO, WHEN, BACKGROUND, TEST, READY }

/** The row "Run the guide again" for the Are you OK? page; opens the guide over the page. */
@Composable
fun OkGuideRow() {
    var open by remember { mutableStateOf(false) }
    Group(Modifier.padding(top = 8.dp)) {
        ListRow("Run the guide again", sub = tr("Set up Are you OK?") + " · " + tr("{0} steps", OkStep.entries.size), leading = { Tile(Icons.Outlined.PlayArrow) }, trailing = Trailing.None, onClick = { open = true })
    }
    if (open) FullGuide { OkGuide { open = false } }
}

/** The people an alarm can go to: favourites, people with a name and people we have a chat with (no repeaters). */
@Composable
private fun alarmContacts(): List<String> {
    val nodes by Node.nodes.collectAsState()
    val nicknames by Node.nicknames.collectAsState()
    val me by Node.me.collectAsState()
    val person by Node.person.collectAsState()
    val chats = remember { Node.db.lastPerConv().filter { it.conv.startsWith("dm:") }.map { it.conv.substringAfter(":") } }
    val favourites = Node.prefs.favUsers
    val own = buildSet { me?.addr?.let { add(it) }; person?.let { p -> add(p.person); p.devices.forEach { add(it.first) } } }
    return (favourites + chats + nicknames.keys).distinct()
        .filter { usableAddr(it) && it !in own && nodes[it]?.let { n -> kindOf(n) != NodeKind.REPEATER } != false }
        .sortedWith(compareBy({ isUnnamed(Node.label(it)) }, { it !in favourites }, { it !in chats }, { Node.label(it).lowercase() }))
}

/** Who gets the alarm, how often, background running, a test message, and a start. */
@Composable
fun OkGuide(onClose: () -> Unit) {
    val context = LocalContext.current
    var step by rememberSaveable { mutableStateOf(OkStep.WHO) }
    var contact by rememberSaveable { mutableStateOf("") }
    var every by rememberSaveable { mutableStateOf(30) }
    var tested by rememberSaveable { mutableStateOf(false) }
    var testQueued by rememberSaveable { mutableStateOf(false) }
    var testError by rememberSaveable { mutableStateOf<String?>(null) }
    var refused by remember { mutableStateOf(false) }
    val contacts = alarmContacts()
    val notify = resumedValue { CheckIn.notificationsAllowed(context) }
    val free = resumedValue { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }
    val packageUri = Uri.parse("package:" + context.packageName)
    val open = { i: Intent -> runCatching { context.startActivity(i) }; Unit }
    val order = OkStep.entries
    val name = if (contact.isEmpty()) "" else friendlyName(Node.label(contact))
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refused = !CheckIn.notificationsAllowed(context)
        if (!refused) { CheckIn.start(context, contact, every); onClose() }
    }
    /** Asks for the missing permissions before the check-in starts. */
    fun startTrip() {
        val wanted = buildList {
            if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Node.prefs.usePhoneGps && !Node.hasLocation(context)) { add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION) }
        }
        permissions.launch(wanted.toTypedArray())
    }
    val problem = CheckIn.blocked()
    GuideScaffold(
        "Set up Are you OK?", order.indexOf(step), order.size,
        onBack = { if (step == OkStep.WHO) onClose() else step = order[order.indexOf(step) - 1] },
        onClose = onClose,
        primary = when (step) {
            OkStep.WHO, OkStep.WHEN, OkStep.BACKGROUND -> "Next"
            OkStep.TEST -> if (tested) "Next" else "Send a test"
            OkStep.READY -> "Start now"
        },
        primaryEnabled = when (step) { OkStep.WHO -> contact.isNotEmpty(); OkStep.READY -> problem.isEmpty(); else -> true },
        onSkip = when (step) { OkStep.TEST -> ({ step = OkStep.READY }); OkStep.READY -> onClose; else -> null },
        onPrimary = {
            when (step) {
                OkStep.TEST -> if (tested) step = OkStep.READY else {
                    val queued = Node.offline.value || Node.conn.value.state != Conn.State.ONLINE
                    val err = Node.sendText("dm:$contact", tr("Test: Are you OK? is set up. This is only a test."))
                    testError = err; testQueued = queued && err == null; tested = err == null
                }
                OkStep.READY -> startTrip()
                else -> step = order[order.indexOf(step) + 1]
            }
        },
    ) {
        when (step) {
            OkStep.WHO -> {
                GuideQuestion(Scene.PEOPLE, "Who should get the alarm?", "They get an alarm if you stop answering. It is not an emergency service. In danger, call 112.")
                if (contacts.isEmpty()) GuideNote("No contacts yet. Write to somebody first, or add them under Contacts.")
                else NamedFirstGroup(contacts, unnamed = { isUnnamed(Node.label(it)) }, keep = { it == contact }, stateKey = "ok-contacts") { addr, last ->
                    val n = friendlyName(Node.label(addr))
                    ListRow(n, raw = true, leading = { Avatar(avatarTitle(n), addr, 36.dp) }, trailing = Trailing.Radio(addr == contact), onClick = { if (contact != addr) { tested = false; testQueued = false; testError = null }; contact = addr })
                    if (!last) RowDivider(64.dp)
                }
                WhyCard("If you stop answering, this person gets a message with your last position, so they know to look for you.")
            }
            OkStep.WHEN -> {
                GuideQuestion(null, "How often should we ask?")
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in listOf(15, 30, 60)) ChoiceCard(Icons.Outlined.Schedule, CheckInRules.every(m),
                        when (m) { 15 -> tr("Climbing, kayak"); 30 -> tr("A hike"); else -> tr("A long trip in good weather") }, every == m) { every = m }
                }
            }
            OkStep.BACKGROUND -> {
                GuideQuestion(null, "Må:rse must be able to run in the background")
                when {
                    !notify -> {
                        GuideNote("Notifications are off, so the phone cannot warn you.", bad = true)
                        SecondaryButton("Allow notifications", { open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }, Modifier.padding(horizontal = 16.dp))
                    }
                    !free -> {
                        GuideNote("Battery saving can stop Må:rse. Then the question may not come through.")
                        SecondaryButton("Allow in Android", { open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri)) }, Modifier.padding(horizontal = 16.dp))
                    }
                    else -> GuideLive("ok", tr("Må:rse may run in the background"))
                }
            }
            OkStep.TEST -> {
                GuideQuestion(Scene.CHATS, "Try it out", tr("We send a test to {0}, so you both know that it works.", name))
                if (tested) GuideLive("ok", if (testQueued) tr("The test is sent (queued)") else tr("The test is sent to {0}", name))
                testError?.let { GuideNote(tr(it), bad = true) }
            }
            OkStep.READY -> {
                GuideResult(true, tr("Ready for the trip"), if (every == 60) tr("{0} gets an alarm if you do not answer. We ask every hour.", name)
                    else tr("{0} gets an alarm if you do not answer. We ask every {1}.", name, CheckInRules.interval(every)))
                if (problem.isNotEmpty()) GuideNote(problem, bad = true)
                if (refused) GuideNote("Notifications are off, so the phone cannot warn you.", bad = true)
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------------
// Your first wardriving trip
// ---------------------------------------------------------------------------------------------------

private enum class WarStep { WHAT, EQUIPMENT, SHARING, READY }

/**
 * A row that opens the guide "Your first wardriving trip". With an equipment entered or the guide marked done, its
 * title is "Run the guide again". [onStart] starts the trip; [onClosed] is called when the guide is closed or starts
 * the trip.
 */
@Composable
fun WarFirstTripRow(onStart: () -> Unit, onClosed: () -> Unit = {}) {
    var open by remember { mutableStateOf(false) }
    val first = Node.prefs.equipment == null && !Node.prefs.warGuideDone
    Group(Modifier.padding(top = 8.dp)) {
        ListRow(if (first) "Your first wardriving trip" else "Run the guide again", sub = tr(if (first) "The guide gets the radio and sharing ready for your first trip." else "Your first wardriving trip") + " · " + tr("{0} steps", WarStep.entries.size),
            leading = { Tile(Icons.Outlined.PlayArrow) }, trailing = Trailing.None, onClick = { open = true })
    }
    if (open) FullGuide { WarFirstTripGuide(onClose = { open = false; onClosed() }, onStart = { open = false; onClosed(); onStart() }) }
}

/** What is counted, the antenna, sharing, and a start. */
@Composable
fun WarFirstTripGuide(onClose: () -> Unit, onStart: () -> Unit) {
    val context = LocalContext.current
    var step by rememberSaveable { mutableStateOf(WarStep.WHAT) }
    val saved = remember { Node.prefs.equipment }
    // 3 = "Something else": the equipment entered earlier is kept as it is.
    var choice by rememberSaveable { mutableStateOf(when {
        saved == null -> 1
        saved.antenna == WarDrive.Antenna.MAGNETIC && saved.placement == WarDrive.Placement.ROOF -> 1
        saved.antenna == WarDrive.Antenna.STICK && saved.placement == WarDrive.Placement.INSIDE -> 2
        saved.antenna == WarDrive.Antenna.STICK && saved.placement == WarDrive.Placement.ON_FOOT -> 0
        else -> 3
    }) }
    var nickname by rememberSaveable { mutableStateOf(WarSync.account(context).nickname ?: "") }
    var gain by rememberSaveable { mutableStateOf(saved?.gainDbi?.toString() ?: "") }
    val order = WarStep.entries
    // Read again when the connection changes, so Next opens as soon as the radio is there.
    val link by Node.conn.collectAsState()
    val radioOk = remember(step, link) { Mapping.ready(context) != Mapping.Start.NO_RADIO }
    val choices = listOf(
        Triple("Stick antenna", "The one that came with the radio", WarDrive.Antenna.STICK to WarDrive.Placement.ON_FOOT),
        Triple("Magnetic antenna on the roof", "Best in a car", WarDrive.Antenna.MAGNETIC to WarDrive.Placement.ROOF),
        Triple("By the window", "Indoors", WarDrive.Antenna.STICK to WarDrive.Placement.INSIDE),
    )
    /** Stores the chosen equipment; "Something else" keeps the earlier one. */
    fun saveEquipment() {
        if (choice !in choices.indices) return
        val pair = choices[choice].third
        Node.prefs.equipment = WarDrive.Equipment(null, pair.first, gain.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in -10.0..30.0 }, pair.second, Node.prefs.equipment?.note ?: "")
    }
    /** Remembers that the wardriving guide was finished. */
    fun finish() { Node.prefs.warGuideDone = true }
    GuideScaffold(
        "First wardriving trip", order.indexOf(step), order.size,
        onBack = { if (step == WarStep.WHAT) onClose() else step = order[order.indexOf(step) - 1] },
        onClose = onClose,
        primary = if (step == WarStep.READY) "Start the trip" else "Next",
        primaryEnabled = step != WarStep.WHAT || radioOk,
        onSkip = if (step == WarStep.READY) ({ finish(); onClose() }) else null,
        onPrimary = {
            when (step) {
                WarStep.EQUIPMENT -> { saveEquipment(); step = WarStep.SHARING }
                WarStep.SHARING -> { WarSync.rename(context, nickname.trim().ifEmpty { null }) {}; step = WarStep.READY }
                WarStep.READY -> { finish(); onStart() }
                else -> step = order[order.indexOf(step) + 1]
            }
        },
    ) {
        when (step) {
            WarStep.WHAT -> {
                GuideQuestion(Scene.MAP, "Map the net while you drive", "Your radio asks who is in reach every 200 m. Each answer becomes a dot on the map. Only answers from repeaters are counted.")
                if (radioOk) Group { ListRow("The radio is ready", leading = { Tile(Icons.Outlined.Router) }, trailing = Trailing.None) }
                else PrerequisiteLine(tr("Wardriving needs a radio"), tr("Connect radio"), { onClose(); ConnectNav.open() })
                WhyCard("A repeater of your own in the car is left out, so it does not count as coverage.", "What is counted?")
            }
            WarStep.EQUIPMENT -> {
                GuideQuestion(null, "Your equipment")
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    choices.forEachIndexed { i, (title, sub, _) -> ChoiceCard(Icons.Outlined.Router, tr(title), tr(sub), choice == i) { choice = i } }
                    if (saved != null && choices.none { it.third == (saved.antenna to saved.placement) })
                        ChoiceCard(Icons.Outlined.Router, tr("Something else"), tr("Keeps what you entered before"), choice == 3) { choice = 3 }
                }
                if (SettingsView.advanced) OutlinedTextField(gain, { gain = it }, Modifier.padding(horizontal = 16.dp).fillMaxWidth(), singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
                    label = { androidx.compose.material3.Text(tr("Antenna gain in dBi (empty if you don't know)")) })
            }
            WarStep.SHARING -> {
                // later: the mockup's "Share my points" switch (nickname only when on) needs an upload on/off setting; uploads are always on today.
                GuideQuestion(null, "Sharing", "Your points are uploaded when there is internet. Others see them one hour after.")
                OutlinedTextField(nickname, { nickname = it.take(20) }, Modifier.padding(horizontal = 16.dp).fillMaxWidth(), singleLine = true,
                    label = { androidx.compose.material3.Text(tr("Nickname for the top list (empty: anonymous)")) })
            }
            WarStep.READY -> GuideResult(true, tr("Ready to drive"), tr("Put the phone in a holder and press Start. The dots come while you drive."))
        }
    }
}
