@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dk.maarse.app.ui

import android.Manifest
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text as RawText
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dk.maarse.app.Conn
import dk.maarse.app.Mapping
import dk.maarse.app.ModemBridge
import dk.maarse.app.Mode
import dk.maarse.app.Node
import dk.maarse.app.WarDrive
import dk.maarse.app.WarSync
import dk.maarse.app.WarUpload
import dk.maarse.app.tr

/** Board numbers as the radio reports them (`maarse_crypto::ota::board`). */
private fun boardName(id: Int) = when (id) {
    1 -> "XIAO nRF52840"; 2 -> "WisMesh Tag"; 3 -> "Heltec V4"; 4 -> "XIAO ESP32-S3"; 7 -> "Heltec V3"; 8 -> "Heltec T114"; else -> tr("Unknown board")
}

/**
 * Start or stop a trip. Every start shows the warning first. [onSetUp] is called when the equipment has not been
 * entered yet.
 */
@Composable
fun WarDriveStartStop(modifier: Modifier = Modifier, details: Boolean = true, startSignal: Int = 0, radioLine: Boolean = false, pill: Boolean = false, startLabel: String = "Start wardriving", stopLabel: String = "Stop wardriving", onSetUp: () -> Unit) {
    val context = LocalContext.current
    val trip by Mapping.state.collectAsState()
    var warn by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    val conn by Node.conn.collectAsState()
    val noRadio = radioLine && !trip.active && !(conn.state == Conn.State.ONLINE && (conn.mode == Mode.BLE || ModemBridge.connected))
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) warn = true else problem = "Wardriving needs a position: allow location, or use a radio with GPS."
    }

    /** Stops a running trip, or starts the warning, asking for what is missing. */
    fun press() {
        problem = ""
        if (trip.active) Mapping.stop()
        else when (Mapping.ready(context)) {
            Mapping.Start.OK -> warn = true
            Mapping.Start.NO_RADIO -> problem = "Wardriving needs a radio: connect one first."
            Mapping.Start.NO_SETUP -> onSetUp()
            Mapping.Start.NO_LOCATION -> location.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    // The guide's "Start the trip" asks the button to start: the same warning and permissions follow.
    LaunchedEffect(startSignal) { if (startSignal > 0 && !trip.active) press() }
    if (pill) Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // A floating pill on the map: green-free, small, never a full-width bar. Without a radio it turns amber and leads to the radio page.
        val p = Palette.c
        if (noRadio) Box(Modifier.shadow(4.dp, Radius.pill).clip(Radius.pill).background(p.warnContainer).clickable { PageNav.open(MePage.RADIOHOME) }
            .heightIn(min = 48.dp).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
            Text("Connect radio", style = Type.button, color = p.text, maxLines = 1)
        } else Button(onClick = ::press, Modifier.shadow(4.dp, Radius.pill).heightIn(min = 48.dp), shape = Radius.pill,
            colors = if (trip.active) ButtonDefaults.buttonColors(containerColor = Red, contentColor = Color.White) else ButtonDefaults.buttonColors()) {
            Text(if (trip.active) stopLabel else startLabel, maxLines = 1)
        }
        if (trip.active) Text(tr("{0} points on the map, {1} saved", trip.spots, trip.saved), Modifier.clip(Radius.pill).background(p.bg.copy(alpha = 0.86f)).padding(horizontal = 10.dp, vertical = 4.dp),
            style = Type.rowSub, color = p.text)
        if (problem.isNotEmpty()) Text(problem, Modifier.widthIn(max = 260.dp).clip(Radius.field).background(p.bg.copy(alpha = 0.92f)).padding(8.dp), style = Type.rowSub, color = MaterialTheme.colorScheme.error)
    } else Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (noRadio) PrerequisiteLine(tr("The radio is not connected"), tr("Connect radio"), { PageNav.open(MePage.RADIOHOME) })
        // On the page the radio line brings its own side padding, so the rest is inset here.
        val inset = if (radioLine) Modifier.padding(horizontal = 16.dp) else Modifier
        Button(onClick = ::press, inset.fillMaxWidth().heightIn(min = 48.dp), enabled = !noRadio,
            colors = if (trip.active) ButtonDefaults.buttonColors(containerColor = Red, contentColor = Color.White) else ButtonDefaults.buttonColors()) {
            Text(if (trip.active) stopLabel else startLabel, maxLines = 1)
        }
        if (details && trip.active) Text(tr("{0} points on the map, {1} saved", trip.spots, trip.saved), inset, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (trip.active && trip.noRadio) Text("The latest question did not go out: is the radio connected?", inset,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        if (problem.isNotEmpty()) Text(problem, inset, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    if (warn) AlertDialog(
        onDismissRequest = { warn = false },
        title = { Text("Wardriving") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Text(WarDrive.WARNING); Text("Others see it one hour after it is uploaded.") } },
        confirmButton = {
            TextButton(onClick = {
                warn = false
                if (Mapping.start(context) != Mapping.Start.OK) problem = "Wardriving could not start"
            }) { Text("Start") }
        },
        dismissButton = { TextButton(onClick = { warn = false }) { Text("Cancel") } },
    )
}

/**
 * The Wardriving page: start and stop, the first-trip guide, the equipment, the trip settings and what the radio
 * reports.
 */
@Composable
fun WarDrivingPage(onFound: () -> Unit = {}) {
    val context = LocalContext.current
    val saved = remember { Node.prefs.equipment }
    var antenna by remember { mutableStateOf(saved?.antenna) }
    var placement by remember { mutableStateOf(saved?.placement) }
    var gain by remember { mutableStateOf(saved?.gainDbi?.toString() ?: "") }
    var note by remember { mutableStateOf(saved?.note ?: "") }
    var message by remember { mutableStateOf(if (saved == null) "Fill in your equipment before the first trip." else "") }
    var scanning by remember { mutableStateOf(Mapping.scanning(context)) }
    var own by remember { mutableStateOf(Mapping.own(context)) }
    val radio by Node.radio.collectAsState()
    val board by Node.board.collectAsState()
    val nodes by Node.nodes.collectAsState()
    val repeaters = nodes.values.count { !it.person && (it.role == 1 || it.role == 3) }

    var equipment by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var antennaSheet by remember { mutableStateOf(false) }
    val trip by Mapping.state.collectAsState()
    // The three common set-ups of the mockup's Antenna sheet; "Something else" opens the whole equipment sheet.
    val antennaChoices = listOf(
        Triple("Stick antenna", "The one that came with the radio", WarDrive.Antenna.STICK to WarDrive.Placement.ON_FOOT),
        Triple("Magnetic antenna on the roof", "Best in a car", WarDrive.Antenna.MAGNETIC to WarDrive.Placement.ROOF),
        Triple("By the window", "Indoors", WarDrive.Antenna.STICK to WarDrive.Placement.INSIDE),
    )
    val chosenAntenna = antennaChoices.firstOrNull { it.third.first == antenna && it.third.second == placement }
    // Mockup order: one line, the start button, Your equipment (a row with a sheet), Trip (scan switch, Found, Sharing).
    PageIntro("Record where your radio hears the network.")
    var startSignal by remember { mutableStateOf(0) }
    WarDriveStartStop(Modifier.padding(vertical = 8.dp), startSignal = startSignal, radioLine = true, onSetUp = { equipment = true; message = "Fill in your equipment before the first trip." })
    WarFirstTripRow(onStart = { startSignal++ }, onClosed = {
        // The guide may have saved other equipment: show it, so a later save does not bring the old values back.
        val e = Node.prefs.equipment
        antenna = e?.antenna; placement = e?.placement; gain = e?.gainDbi?.toString() ?: ""; note = e?.note ?: ""
    })
    GroupTitle("Your equipment")
    Group {
        NavRow("Antenna", value = chosenAntenna?.first?.let { tr(it) } ?: antenna?.label?.let { tr(it) } ?: tr("Choose"), last = true) { antennaSheet = true }
    }
    GroupTitle("Trip")
    Group {
        SwitchRow("Ask who is in reach on the way", "Asks who is in reach every 200 m", scanning || Node.prefs.mode == Mode.PHONE) {
            scanning = it; Mapping.setScanning(context, it)
        }
        NavRow("Found on the trip", value = if (trip.found.isEmpty()) tr("None yet") else plural(trip.found.size, "repeater")) { onFound() }
        NavRow("Sharing") { sharing = true }
        ListRow("Save wardriving report", trailing = Trailing.None, enabled = trip.saved > 0 || Mapping.store(context).all().isNotEmpty(), onClick = {
            val name = Mapping.save(context)
            message = if (name != null) tr("Saved in Downloads: {0}", name) else "Nothing to save yet"
        })
    }
    if (message.isNotEmpty() && !equipment) Hint(message)
    if (own.isNotEmpty()) {
        Hint(tr("{0} repeaters of yours are left out.", own.size))
        OutlinedButton(onClick = { Mapping.clearOwn(context); own = emptySet() }, Modifier.padding(horizontal = 16.dp).heightIn(min = 48.dp)) { Text("Count them all again") }
    }
    if (SettingsView.advanced) {
        GroupTitle("What the radio reports")
        Card2 {
            val r = radio.takeIf { Node.prefs.mode == Mode.BLE }
            if (Node.prefs.mode == Mode.PHONE) Text("With the phone as node, the radio's settings come with the first scan of a trip. Only answers to scans are counted.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            else if (r == null) Text("Nothing yet. Connect the radio to the phone.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else {
                Text(board?.let(::boardName) ?: tr("Board not reported"))
                Text(tr("{0} MHz · SF{1} · {2} kHz · {3} dBm", "%.3f".format(r.freq / 1e6), r.sf, "%.1f".format(r.bw / 1e3), r.power))
            }
            Text(if (repeaters == 1) tr("1 repeater or anchor known. Only it is counted.") else tr("{0} repeaters and anchors known. Only they are counted.", repeaters), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Where nothing answers twice in a row, the places are saved as silent (older radios do not answer). A repeater of your own in the car answers every time: leave it out under You > Network > Neighbours and routes > Find radios and names.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (antennaSheet) Sheet("Antenna", { antennaSheet = false }) {
        Group {
            antennaChoices.forEachIndexed { i, (title, sub, pair) ->
                ListRow(title, sub = sub, trailing = Trailing.Radio(chosenAntenna?.third == pair), onClick = {
                    antenna = pair.first; placement = pair.second
                    Node.prefs.equipment = WarDrive.Equipment(null, pair.first, gain.trim().replace(',', '.').toDoubleOrNull(), pair.second, note.trim())
                    antennaSheet = false
                })
                if (i < antennaChoices.lastIndex) RowDivider()
            }
        }
        Group(Modifier.padding(top = 12.dp)) { NavRow("Something else", last = true) { antennaSheet = false; equipment = true } }
    }
    if (sharing) Sheet("Sharing", { sharing = false }) { WarSharing() }
    if (equipment) Sheet("Your equipment", { equipment = false }) { Card2 {
        Text("Antenna", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WarDrive.Antenna.entries.forEach { a -> FilterChip(antenna == a, { antenna = a }, { Text(a.label) }) }
        }
        Text("Where it sits", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WarDrive.Placement.entries.forEach { p -> FilterChip(placement == p, { placement = p }, { Text(p.label) }) }
        }
        OutlinedTextField(gain, { gain = it }, Modifier.fillMaxWidth(), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            label = { Text("Antenna gain in dBi (empty if you don't know)") })
        OutlinedTextField(note, { note = it.take(WarDrive.NOTE_MAX) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Anything else about it (published)") })
        Button(onClick = {
            val a = antenna
            val p = placement
            val g = gain.trim().replace(',', '.')
            val number = g.toDoubleOrNull()
            message = if (a == null || p == null) "Choose an antenna and where it sits."
            else if (g.isNotEmpty() && (number == null || number !in -10.0..30.0)) "The gain must be a number from -10 to 30, or empty."
            else {
                Node.prefs.equipment = WarDrive.Equipment(null, a, number, p, note.trim())
                "Saved"
            }
        }, Modifier.heightIn(min = 48.dp)) { Text("Save") }
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    } }
}

/** The upload, the nickname, the top list and deleting one's data. */
@Composable
private fun WarSharing() {
    val context = LocalContext.current
    val upload by WarSync.state.collectAsState()
    var nickname by remember { mutableStateOf(WarSync.account(context).nickname ?: "") }
    var server by remember { mutableStateOf(WarSync.server(context)) }
    var message by remember { mutableStateOf("") }
    var top by remember { mutableStateOf<List<Pair<String, Int>>?>(null) }
    var deleting by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { WarSync.due(context) }

    /** Shows the problem of a request, or the given success text. */
    fun done(problem: WarUpload.Problem?, ok: String) { message = problem?.text ?: ok }

    // Mockup order: one line, the upload, the nickname, the top list, the key and server (Advanced), then deleting.
    PageIntro("Others see your points one hour after they are uploaded.")
    if (upload.waiting == 0 && upload.sent == 0) StatusHero(tr("Nothing to upload yet. Drive a trip first."), Dot.WARN)
    else {
        PageNote(tr("{0} points waiting to be uploaded, {1} uploaded since the app started", upload.waiting, upload.sent))
        SecondaryButton(tr("Upload now"), { WarSync.due(context, now = true) }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), enabled = upload.waiting > 0 && !upload.busy)
    }
    if (upload.refused.isNotEmpty()) GuideNote(tr("Refused by the server: {0}", upload.refused.entries.joinToString { "${it.key} ${it.value}" }), bad = true, raw = true)
    upload.problem?.let { GuideNote(it.text, bad = true, raw = true) }
    OutlinedTextField(nickname, { nickname = it.take(20) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), singleLine = true,
        label = { Text("Nickname for the top list (empty: anonymous)") })
    Group {
        ListRow("Show the top list", trailing = Trailing.None, onClick = { WarSync.top(context) { list -> top = list; if (list == null) message = "The top list could not be read." } })
        top?.let { list ->
            RowDivider()
            if (list.isEmpty()) ListRow("Nobody is on the top list yet.", trailing = Trailing.None)
            list.take(20).forEachIndexed { i, (name, cells) -> ListRow(tr("{0}. {1}: {2} cells", i + 1, name), raw = true, trailing = Trailing.Value(cells.toString())) }
        }
        if (SettingsView.advanced) WarSync.account(context).key?.let { key ->
            RowDivider()
            ListRow("Copy my wardriving key", sub = tr("Moves your data to a new phone"), trailing = Trailing.None, onClick = { copyKey(context, key); message = "Copied" })
        }
    }
    if (SettingsView.advanced) {
        PageNote("Paste the key into the Denmark simulator to see your own points at once. Whoever has the key sees them too, and can also delete your points.")
        OutlinedTextField(server, { server = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), label = { Text("Wardriving server") })
    }
    PrimaryButton("Save", {
        WarSync.setServer(context, server)
        server = WarSync.server(context)
        WarSync.rename(context, nickname.trim().ifEmpty { null }) { done(it, "Saved") }
    }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    if (message.isNotEmpty()) PageNote(message)
    Group(Modifier.padding(top = 12.dp)) {
        ListRow("Delete my data", titleColor = Palette.c.bad, trailing = Trailing.None, onClick = { deleting = true })
    }
    if (deleting) {
        val latest = Mapping.store(context).all().lastOrNull()?.trip
        /** Deletes the data on the phone and the server and closes the dialog. */
        fun delete(trip: String?) { deleting = false; WarSync.delete(context, trip) { done(it, "Deleted") } }
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete my data") },
            text = { Text("Removes the points from this phone and from the server. Copies that others have downloaded remain.") },
            confirmButton = { TextButton({ delete(null) }) { Text("Everything") } },
            dismissButton = {
                Row {
                    if (latest != null) TextButton({ delete(latest) }) { Text("Latest trip") }
                    TextButton({ deleting = false }) { Text("Cancel") }
                }
            },
        )
    }
}

/** The key on the clipboard, marked as a secret so that Android does not show it. */
private fun copyKey(context: android.content.Context, key: String) {
    val clip = android.content.ClipData.newPlainText("Wardriving key", key)
    if (android.os.Build.VERSION.SDK_INT >= 33) clip.description.extras = android.os.PersistableBundle().apply {
        putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
    context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
}
