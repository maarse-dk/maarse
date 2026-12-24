package dk.maarse.app.ui

import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.material.icons.Icons
import android.content.pm.ActivityInfo
import android.content.ContextWrapper
import android.content.Context
import android.app.Activity
import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.maarse.app.CarMap
import dk.maarse.app.KnownNodes
import dk.maarse.app.Node
import dk.maarse.app.ScanNearby
import dk.maarse.app.SignalRules
import dk.maarse.app.SignalTools
import dk.maarse.app.tr
import kotlinx.coroutines.delay

// Antenna aiming, range walk and fox hunt (You > Tools). One sentence, one big button, details folded away.
// The same pages and words as the web client.

/** Green of the signal tools. */
private val GREEN = Color(0xFF1D9E57)
private val YELLOW = Color(0xFFE8B500)
private val RED = Color(0xFFD33A2C)
private val BLUE = Color(0xFF3F72D0)

/** The colour of a map dot quality. */
private fun dotColour(q: SignalRules.Dot) = when (q) {
    SignalRules.Dot.GREEN -> GREEN; SignalRules.Dot.YELLOW -> YELLOW; SignalRules.Dot.RED -> RED
}

/** The intro line of a tool. */
@Composable
private fun Lead(text: String) = PageIntro(text)

/** A translated note line. */
@Composable
private fun Muted(text: String, modifier: Modifier = Modifier) = PageNote(tr(text), modifier)

/** A warning note. */
@Composable
private fun Warn(text: String) = GuideNote(text, bad = true)

/** The primary button of the tools, red for stop. */
@Composable
private fun BigButton(text: String, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) =
    PrimaryButton(text, onClick, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), enabled = enabled, color = if (danger) Palette.c.bad else Color.Unspecified)

/** The secondary button of the tools. */
@Composable
private fun SecondButton(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    SecondaryButton(text, onClick, Modifier.padding(horizontal = 16.dp, vertical = 2.dp), enabled = enabled)

/** A bar showing a percentage, coloured by how good it is. */
@Composable
private fun Meter(pct: Int, height: Int = 34, modifier: Modifier = Modifier) {
    val colour = if (pct >= 45) GREEN else if (pct >= 22) YELLOW else RED
    Box(modifier.height(height.dp).clip(RoundedCornerShape(height.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        Box(Modifier.fillMaxWidth((pct.coerceIn(2, 100)) / 100f).fillMaxHeight().background(colour))
    }
}

/** One radio row with a tile and a note. */
@Composable
private fun NameRow(addr: String, note: String, last: Boolean, onClick: () -> Unit) {
    val (title, code) = listName(Node.label(addr))
    ListRow(title, sub = code, raw = true, leading = { Tile(Icons.Outlined.CellTower) }, trailing = if (note.isNotEmpty()) Trailing.Value(tr(note)) else Trailing.Chevron, onClick = onClick)
    if (!last) RowDivider(60.dp)
}

/** Radios to choose between, in one group: named first, unnamed last; the simple view folds a long list. */
@Composable
private fun RadioList(addrs: List<String>, stateKey: String, note: (String) -> String, onPick: (String) -> Unit) {
    val ordered = addrs.sortedWith(compareBy<String> { isUnnamed(Node.label(it)) }.thenBy { Node.label(it).lowercase() })
    CappedGroup(ordered, keep = { !isUnnamed(Node.label(it)) }, stateKey = stateKey) { addr, last -> NameRow(addr, note(addr), last) { onPick(addr) } }
}

/** Why the tool cannot start: without a radio an amber line with the button that connects one. */
@Composable
private fun Blocked(problem: String) {
    val line = when {
        problem == "Connect to your radio first." -> "The radio is not connected"
        problem.startsWith("This needs a radio that goes with you") -> "Needs a radio connected to this phone"
        else -> null
    }
    if (line == null) Warn(problem) else PrerequisiteLine(tr(line), tr("Connect radio"), { PageNav.open(MePage.RADIOHOME) })
}

/** The friendly name of the radio being measured. */
@Composable
private fun TargetName(addr: String) =
    RawText(friendlyName(Node.label(addr)), Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)

/** A title that opens and closes more content. */
@Composable
private fun Fold(title: String, content: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton({ open = !open }, Modifier.padding(horizontal = 12.dp)) { Text(tr(title) + if (open) " ▴" else " ▾") }
    if (open) content()
}

/** The repeaters that answer right now, with a button to look again (at most every 10 s). */
@Composable
private fun FoundRepeaters(foundAt: Long, onFind: () -> Unit, enabled: Boolean, onPick: (ScanNearby.Hit) -> Unit) {
    val scan by ScanNearby.state.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(foundAt) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    BigButton(if (scan.scanning) "Looking…" else "Find repeaters", enabled = enabled && !scan.scanning && now - foundAt >= SignalRules.EVERY_MS) { onFind() }
    if (foundAt == 0L) return
    val hits = scan.hits.filter { it.role in 1..3 }
    if (hits.isNotEmpty()) Group {
        hits.forEachIndexed { i, hit ->
            val up = hit.upSnr
            NameRow(hit.addr, SignalRules.word(SignalRules.percent(if (up == null) hit.snr else minOf(hit.snr, up), SignalRules.SF)), i == hits.lastIndex) { onPick(hit) }
        }
    }
    if (!scan.scanning && hits.isEmpty()) Muted(scan.note ?: "No repeater answered here.")
}

/** A sound toggle row. */
@Composable
private fun SoundSwitch(text: String, on: Boolean, set: (Boolean) -> Unit) = Group(Modifier.padding(vertical = 4.dp)) { ListRow(text, trailing = Trailing.Toggle(on, set)) }

/** The preferences that hold the tool sound choices. */
private fun soundPrefs(context: android.content.Context) = context.getSharedPreferences("maarse-ui", android.content.Context.MODE_PRIVATE)

/** The live meter of antenna aiming and fox hunt. */
@Composable
private fun MeterBody(v: SignalTools.MeterView) {
    val aim = v.kind == SignalRules.Kind.AIM
    val r = v.reading
    TargetName(v.target)
    /** The large centred state word of the meter. */
    @Composable
    fun head(text: String, colour: Color = Color.Unspecified) =
        Text(text, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), color = colour, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    when {
        v.phase == SignalRules.Phase.ERROR -> { head("That did not work"); Lead(v.error) }
        !aim -> {
            head(
                if (r != null) v.trend.words else if (v.misses > 0) "No answer" else "Listening…",
                when (v.trend) { SignalRules.Trend.WARMER -> GREEN; SignalRules.Trend.COLDER -> BLUE; else -> Color.Unspecified },
            )
            if (r != null && v.misses == 0 && r.pct >= 90) Lead("Very close. Look around you.")
        }
        r == null -> head(if (v.misses > 0) "No answer" else "Listening…")
    }
    if (r != null && (v.phase == SignalRules.Phase.RUN || v.phase == SignalRules.Phase.TIME_UP)) {
        RawText(
            "${r.pct} %", Modifier.fillMaxWidth(), fontSize = 72.sp, lineHeight = 80.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (v.misses > 0) 0.4f else 1f),
        )
        Meter(r.pct, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp))
        Text(SignalRules.word(r.pct), Modifier.fillMaxWidth().padding(top = 6.dp), fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        if (aim) {
            /** One direction row with its bar. */
            @Composable
            fun way(text: String, snr: Int?) = Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(text, Modifier.width(120.dp))
                if (snr == null) Muted("not known yet", Modifier) else Meter(SignalRules.percent(snr, v.sf), 14, Modifier.weight(1f))
            }
            way("I hear it", r.down)
            way("It hears me", r.up)
            Text(tr("Best so far: {0}", v.best?.let { "$it %" } ?: "–"), Modifier.fillMaxWidth().padding(top = 4.dp), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        }
    }
    if (v.misses > 0 && v.phase == SignalRules.Phase.RUN) Warn(if (v.misses == 1) "The last question got no answer. One may simply be lost." else "No answer for a while. You may be too far away.")
    if (v.mute) Warn("The radio does not reply. Is it still connected?")
    if (v.refused) Muted("The radio asked a moment ago, or has no LoRa to ask over. Trying again.")
    if (v.phase == SignalRules.Phase.TIME_UP) Warn("Stopped after 10 minutes to spare the radio channel. Press Start again to go on.")
}

/** What stands under a running or ended meter: buttons, sound, how often, details. */
@Composable
private fun MeterFoot(v: SignalTools.MeterView, sound: Boolean, setSound: (Boolean) -> Unit, onAgain: () -> Unit, onChoose: () -> Unit) {
    val context = LocalContext.current
    val aim = v.kind == SignalRules.Kind.AIM
    if (v.running) BigButton("Stop", danger = true) { SignalTools.resetMeter() }
    else {
        BigButton("Start again") { onAgain() }
        SecondButton("Choose another") { SignalTools.resetMeter(); onChoose() }
    }
    SoundSwitch(if (aim) "Beep (faster means better)" else "Sound (faster means closer)", sound, setSound)
    Muted(
        if (aim) "Turn a little, then wait for the next number. A new one comes about every 10 seconds."
        else "Walk a little, stop and wait for the next number. A new one comes about every 10 seconds.",
    )
    if (v.running && v.phase == SignalRules.Phase.RUN) Muted(tr("Next question in {0} s", v.nextInS))
    if (aim && !SignalTools.radioIsHere(context)) Muted("This measures the radio of the computer you are connected to.")
    Fold("Details") {
        val r = v.reading
        if (r == null) Muted("No reading yet.")
        else Muted(tr("We hear it {0} dB", r.down) + (r.up?.let { " · " + tr("It hears us {0} dB", it) } ?: "") + if (r.rssi != 0) " · ${r.rssi} dBm" else "")
        Muted(tr("Asked {0} times, answered {1} times.", v.asks, v.answers))
        Muted(
            if (v.method == SignalRules.Method.SCAN) "Asks with a scan: heard by radios in direct reach only and never passed on."
            else "Asks that radio directly: no other radio passes the question on.",
        )
    }
}

/** The activity behind a context, or null. */
private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** The page frame of a tool: keeps the screen on and locks the orientation while open. */
@Composable
private fun Screen(content: @Composable () -> Unit) {
    val view = LocalView.current
    val activity = LocalContext.current.activity()
    // While a tool page is open the screen stays on and does not turn: turning the phone would rebuild the screen and
    // stop the meter or the walk.
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        val before = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        onDispose {
            view.keepScreenOn = false
            if (before != null) activity.requestedOrientation = before
        }
    }
    Column(Modifier.fillMaxWidth()) { content() }
}

/** The antenna aiming tool: picks a repeater from a scan and shows the live meter for both directions. */
@Composable
fun AimPage() {
    val context = LocalContext.current
    val meter by SignalTools.meter.collectAsState()
    val note by SignalTools.note.collectAsState()
    Node.conn.collectAsState().value
    Node.nodes.collectAsState().value
    var sound by remember { mutableStateOf(soundPrefs(context).getBoolean("sg-sound-aim", false)) }
    var foundAt by remember { mutableLongStateOf(0) }
    var target by rememberSaveable { mutableStateOf("") }
    DisposableEffect(Unit) { SignalTools.resetMeter(); onDispose { SignalTools.resetMeter() } }
    val setSound = { on: Boolean -> sound = on; soundPrefs(context).edit().putBoolean("sg-sound-aim", on).apply(); SignalTools.setSound(on) }
    Screen {
        Lead("Pick the repeater your antenna should point at, then turn the antenna slowly.")
        val v = meter?.takeIf { it.kind == SignalRules.Kind.AIM }
        val problem = note.ifEmpty { if (v == null) SignalTools.blocked(context, false) else "" }
        if (problem.isNotEmpty()) Blocked(problem)
        if (v != null) {
            MeterBody(v)
            MeterFoot(v, sound, setSound, onAgain = { SignalTools.startMeter(context, SignalRules.Kind.AIM, target, sound) }, onChoose = {})
        } else FoundRepeaters(foundAt, { foundAt = System.currentTimeMillis(); ScanNearby.start() }, SignalTools.blocked(context, false).isEmpty()) { hit ->
            target = hit.addr
            SignalTools.startMeter(context, SignalRules.Kind.AIM, hit.addr, sound, hit, foundAt)
        }
    }
}

/** The fox hunt tool: picks a radio and shows whether walking brings it closer. */
@Composable
fun FoxHuntPage() {
    val context = LocalContext.current
    val meter by SignalTools.meter.collectAsState()
    val note by SignalTools.note.collectAsState()
    val nodes by Node.nodes.collectAsState()
    val me by Node.me.collectAsState()
    Node.conn.collectAsState().value
    var sound by remember { mutableStateOf(soundPrefs(context).getBoolean("sg-sound-fox", true)) }
    var target by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf("") }
    DisposableEffect(Unit) { SignalTools.resetMeter(); onDispose { SignalTools.resetMeter() } }
    val setSound = { on: Boolean -> sound = on; soundPrefs(context).edit().putBoolean("sg-sound-fox", on).apply(); SignalTools.setSound(on) }
    Screen {
        Lead("Choose the radio you are looking for, press Start and walk: the meter shows if you get warmer or colder.")
        val v = meter?.takeIf { it.kind == SignalRules.Kind.FOX }
        val problem = note.ifEmpty { if (v == null) SignalTools.blocked(context, true) else "" }
        if (problem.isNotEmpty()) Blocked(problem)
        val start = { SignalTools.startMeter(context, SignalRules.Kind.FOX, target, sound) }
        if (v != null) {
            MeterBody(v)
            MeterFoot(v, sound, setSound, onAgain = start, onChoose = { target = "" })
        } else if (target.isNotEmpty()) {
            TargetName(target)
            BigButton("Start hunting", enabled = SignalTools.blocked(context, true).isEmpty()) { start() }
            SecondButton("Choose another") { target = "" }
        } else {
            OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text("Search by name") }, singleLine = true)
            val want = search.trim().lowercase()
            val match = nodes.keys.filter { it != me?.addr }
                .filter { want.isEmpty() || Node.label(it).lowercase().contains(want) || it.startsWith(want) }
            // The tag says the same as the title of an unnamed one.
            RadioList(match, "fox-radios", { when (Node.kindOfPrefix(it)) { NodeKind.PERSON -> "Person"; NodeKind.REPEATER -> "Repeater"; else -> if (SignalTools.isFixed(it)) "Repeater" else "Radio" } }) { target = it }
            if (match.isEmpty()) Muted("No radio with that name. It must have been heard before.")
        }
    }
}

/** The position of a repeater from the live node list or the known list, or null. */
private fun repeaterAt(addr: String): CarMap.Geo? =
    Node.nodes.value[addr]?.let { n -> if (n.lat != null && n.lon != null) CarMap.Geo(n.lat, n.lon) else null }
        ?: KnownNodes.list.value.firstOrNull { it.addr == addr }?.let { CarMap.Geo(it.lat, it.lon) }

/** The range walk result as one sentence with the dot counts. */
private fun summaryText(s: SignalRules.Summary): String {
    val far = s.farM?.let {
        tr(if (s.fromRepeater) "Furthest green dot: {0} from the repeater." else "Furthest green dot: {0} from where you started.", SignalRules.distanceText(it))
    } ?: tr("No green dot yet.")
    return far + " " + tr("{0} green, {1} yellow, {2} red.", s.green, s.yellow, s.red)
}

/**
 * Tools > Range walk: while the person walks or drives, marks on a map whether the chosen repeater was reached at
 * each place; a stopped walk can be saved or exported. Leaving the page stops the walk. Start asks for the location
 * permission if the phone's GPS is to be used and is not allowed yet; the walk starts whether or not it is granted,
 * since a radio with GPS needs none.
 */
@Composable
fun RangeWalkPage() {
    val context = LocalContext.current
    val walk by SignalTools.walk.collectAsState()
    val saved by SignalTools.saved.collectAsState()
    val note by SignalTools.note.collectAsState()
    val nodes by Node.nodes.collectAsState()
    Node.conn.collectAsState().value
    var target by rememberSaveable { mutableStateOf(walk?.target ?: "") }
    var foundAt by remember { mutableLongStateOf(0) }
    var denied by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Long?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { SignalTools.load(context); KnownNodes.refresh(context); while (true) { now = System.currentTimeMillis(); delay(1000) } }
    DisposableEffect(Unit) { onDispose { SignalTools.stop() } }
    // With or without the permission the walk starts: a radio with GPS needs none.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        denied = granted.values.none { it }
        SignalTools.startWalk(context, target)
    }
    val press = {
        if (Node.prefs.usePhoneGps && !Node.hasLocation(context)) permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        else SignalTools.startWalk(context, target)
    }
    val export = { at: Long, to: String, dots: List<SignalRules.WalkDot> ->
        val name = SignalTools.export(context, at, to, dots)
        Toast.makeText(context, if (name == null) tr("The file could not be saved") else tr("Saved in Downloads: {0}", name), Toast.LENGTH_LONG).show()
    }
    Screen {
        Lead("Choose a repeater, press Start and walk or drive: each dot shows if it could be reached there.")
        val w = walk
        val running = w?.running == true
        val problem = note.ifEmpty { if (running) "" else SignalTools.blocked(context, true) }
        if (problem.isNotEmpty()) Blocked(problem)
        if (target.isNotEmpty()) {
            TargetName(target)
            if (running) BigButton("Stop walk", danger = true) { SignalTools.stop() }
            else {
                BigButton("Start walk", enabled = SignalTools.blocked(context, true).isEmpty()) { press() }
                SecondButton("Choose another") { SignalTools.resetWalk(); target = "" }
            }
        } else {
            FoundRepeaters(foundAt, { foundAt = System.currentTimeMillis(); ScanNearby.start() }, SignalTools.blocked(context, true).isEmpty()) { target = it.addr }
            val scan by ScanNearby.state.collectAsState()
            val shown = if (foundAt == 0L) emptySet() else scan.hits.map { it.addr }.toSet()
            val known = nodes.keys.filter { SignalTools.isFixed(it) && it !in shown }
            if (known.isNotEmpty()) Fold("Other repeaters you know") { RadioList(known, "walk-radios", { "" }) { target = it } }
        }
        if (w != null) {
            val at = repeaterAt(w.target)
            WalkMap(w.dots.map { it.geo to dotColour(it.q) }, at?.let { Node.label(w.target) to it }, running, Modifier.fillMaxWidth().height(320.dp))
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf(SignalRules.Dot.GREEN to "Reached", SignalRules.Dot.YELLOW to "Weak", SignalRules.Dot.RED to "No answer").forEach { (q, text) ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(12.dp).clip(CircleShape).background(dotColour(q)))
                        Text(text)
                    }
                }
            }
            if (running && !w.hasPosition) {
                if (now - w.startedAt > 8000) Warn(
                    if (!Node.prefs.usePhoneGps) "No position. \"Use the phone's GPS\" is switched off under Profile and account, and the radio has no GPS fix."
                    else if (denied || !Node.hasLocation(context)) "No position. Allow location for Må:rse, or use a radio with GPS."
                    else "No position yet. Go outside, away from walls, and wait a moment.",
                ) else Muted("Waiting for a position…")
            }
            if (w.mute) Warn("The radio does not reply. Is it still connected?")
            if (running) Muted("A new dot at most every 15 seconds, when you have moved 30 metres.")
            if (w.timeUp) Warn("Stopped after 2 hours.")
            Text(summaryText(SignalRules.summary(w.dots, at)), Modifier.padding(horizontal = 20.dp, vertical = 8.dp), fontWeight = FontWeight.SemiBold)
            if (!running && w.dots.isNotEmpty()) {
                SecondButton(if (w.saved) "Saved" else "Save walk", enabled = !w.saved) { SignalTools.saveWalk(context) }
                SecondButton("Export file") { export(w.startedAt, w.target, w.dots) }
            }
        }
        deleting?.let { at ->
            AlertDialog(danger = true, 
                onDismissRequest = { deleting = null }, text = { Text("Delete this walk?") },
                confirmButton = { TextButton({ SignalTools.delete(context, at); deleting = null }) { Text("Delete") } },
                dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
            )
        }
        if (saved.isNotEmpty() && !running) Fold("Saved walks") {
            saved.forEach { record ->
                Card2(Modifier.padding(top = 6.dp)) {
                    RawText(record.name, fontWeight = FontWeight.SemiBold)
                    RawText(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(record.at)), style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton({ SignalTools.show(record); target = record.target }) { Text("Show") }
                        TextButton({ export(record.at, record.target, record.dots) }) { Text("Export file") }
                        TextButton({ deleting = record.at }) { Text("Delete") }
                    }
                }
            }
        }
    }
}
