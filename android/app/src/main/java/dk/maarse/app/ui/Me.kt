package dk.maarse.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PinDrop
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material.icons.outlined.SettingsInputAntenna
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dk.maarse.app.Cmd
import dk.maarse.app.Conn
import dk.maarse.app.HostFiles
import dk.maarse.app.Mode
import dk.maarse.app.Pairing
import dk.maarse.app.ModemBridge
import dk.maarse.app.Node
import dk.maarse.app.UsbRadio
import dk.maarse.app.PRECISION
import dk.maarse.app.PersonState
import dk.maarse.app.R
import dk.maarse.app.Sounds
import dk.maarse.app.hex
import dk.maarse.app.tr
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The "Me" side of the app: connection choices, the Settings pages, and the first-start screens. */

// ---------- switching mode ----------

private data class ModeChoice(val mode: Mode, val icon: ImageVector, val title: String, val text: String)

private val CHOICES = listOf(
    ModeChoice(Mode.PHONE, Icons.Outlined.Smartphone, "This phone", "Recommended. Works over the internet; add your radio for LoRa. Your own address and account."),
    ModeChoice(Mode.BLE, Icons.Outlined.Router, "Through my radio only", "The radio over Bluetooth or USB is the node. No internet needed; fewer features."),
    ModeChoice(Mode.REMOTE, Icons.Outlined.Computer, "My home computer", "Follow the maarse-host on your PC (on Wi-Fi or over VPN) with its access key."),
)

/** The same three ways, worded for the first start. */
private val FIRST_CHOICES = listOf(
    ModeChoice(Mode.PHONE, Icons.Outlined.Smartphone, "On this phone", "Recommended. Må:rse runs here and uses the internet. A radio can be added any time."),
    ModeChoice(Mode.BLE, Icons.Outlined.Router, "Through my radio", "A Må:rse radio and this phone work together over Bluetooth."),
    ModeChoice(Mode.REMOTE, Icons.Outlined.Computer, "Follow my computer", "Shows what runs on a computer of yours."),
)

/** The short lines of the connection sheet's compact rows (mockup). */
private fun shortText(m: Mode) = when (m) {
    Mode.PHONE -> "Recommended. Uses the internet. A radio can be added."
    Mode.BLE -> "Your radio does it all, over Bluetooth or USB. No internet."
    Mode.REMOTE -> "Follow Må:rse on your PC."
    Mode.SERVER -> "An old phone on Wi-Fi and power that helps others and keeps their mail."
}

private val SERVER_CHOICE = ModeChoice(Mode.SERVER, Icons.Outlined.Dns, "Server on this phone",
    "An old phone on Wi-Fi and a charger as a backbone node and post office. Stops when Wi-Fi or power goes.")

/** A connection way as a choice card. */
@Composable
private fun ModeCard(c: ModeChoice, on: Boolean, onClick: () -> Unit) = ChoiceCard(c.icon, c.title, c.text, on, inset = false, onClick = onClick)

/** The radio as a LoRa modem for a node that runs on this phone (phone node or server): one switch, or a way to choose the radio first. */
@Composable
private fun ModemRow(radio: String?, on: Boolean, onChange: (Boolean) -> Unit, choose: () -> Unit) {
    val cable = UsbRadio.isUsb(Node.prefs.bleAddress)
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Use my radio as LoRa modem")
            Text(radio?.let { "$it · " + if (cable) "over USB" else "over Bluetooth" } ?: "Choose a radio first", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (radio != null && on && !dk.maarse.app.ModemBridge.connected) Text("Radio not connected. LoRa is not used.", style = MaterialTheme.typography.bodySmall, color = Amber)
        }
        if (radio == null) TextButton(onClick = choose, modifier = Modifier.heightIn(min = 48.dp)) { Text("Choose") }
        else {
            TextButton(onClick = choose, modifier = Modifier.heightIn(min = 48.dp)) { Text("Change") }
            Switch(on, onChange)
        }
    }
}

/** The connection choices, used by the sheet and the first-start guide. `advanced` adds the server mode. */
@Composable
fun ModeChooser(advanced: Boolean = false, first: Boolean = false, onConnected: () -> Unit) {
    val ctx = LocalContext.current
    val conn by Node.conn.collectAsState()
    // First start: the recommended choice; later: what is in use.
    var mode by remember { mutableStateOf(if (!Node.prefs.onboarded || (conn.mode == Mode.SERVER && !advanced)) Mode.PHONE else conn.mode) }
    var refusal by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    var radio by remember { mutableStateOf(Node.prefs.bleName) }
    var remote by remember { mutableStateOf(Node.prefs.remoteAddr) }
    var key by remember { mutableStateOf(Node.prefs.remoteKey) }
    var modem by remember { mutableStateOf(ModemBridge.enabled(ctx)) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (first) FIRST_CHOICES.forEach { c -> ModeCard(c, mode == c.mode) { mode = c.mode } }
        else {
            // The sheet (mockup): the ways as compact rows in one card, then the radio and the computer as rows.
            val ways = if (advanced) CHOICES + SERVER_CHOICE else CHOICES
            Group {
                ways.forEachIndexed { i, c ->
                    ListRow(c.title, sub = tr(shortText(c.mode)), trailing = Trailing.Radio(mode == c.mode), onClick = { mode = c.mode })
                    if (i < ways.lastIndex) RowDivider(16.dp)
                }
            }
            // One row for the radio. Following a computer needs none here.
            if (mode != Mode.REMOTE) Group {
                val cable = UsbRadio.isUsb(Node.prefs.bleAddress)
                val name = radio
                if (name != null && (mode == Mode.PHONE || mode == Mode.SERVER))
                {
                    ListRow("Use my radio", sub = name + " · " + tr(if (cable) "over USB" else "over Bluetooth"), trailing = Trailing.Custom { Switch(modem, { modem = it }) })
                    RowDivider(16.dp)
                    ListRow("Choose another radio", onClick = { picking = true })
                }
                else ListRow("My radio", trailing = Trailing.Value(name ?: tr("Choose")), onClick = { picking = true })
            }
            if (radio != null && modem && !dk.maarse.app.ModemBridge.connected && (mode == Mode.PHONE || mode == Mode.SERVER)) PageNote("Radio not connected. LoRa is not used.")
        }
        // In the sheet the cards bring their own margin; the rest gets one here.
        Column(if (first) Modifier else Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (mode) {
            Mode.PHONE -> {}
            Mode.BLE -> if (first) Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(radio?.let { tr("Radio: {0}", it) } ?: "No radio chosen yet", Modifier.weight(1f))
                TextButton(onClick = { picking = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (radio == null) "Choose radio" else "Change radio") }
            }
            Mode.REMOTE -> PairComputer(remote, key, advanced,
                onAddress = { remote = it; Node.prefs.remoteAddr = it },
                onKey = { key = it; Node.prefs.remoteKey = it },
                onPaired = { remote = Node.prefs.remoteAddr; key = Node.prefs.remoteKey })
            Mode.SERVER -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (first) ModemRow(radio, modem, { modem = it }) { picking = true }
                Text("Needs Wi-Fi and a charger. The phone's own Wi-Fi address is used unless you set another under Internet and sharing. For people outside your home network, open port 4242 in the router. Admin dashboard on port 8080.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val ready = when (mode) { Mode.BLE -> radio != null; Mode.REMOTE -> remote.isNotBlank(); else -> true }
        Button(
            onClick = {
                refusal = null
                if (mode == Mode.SERVER && !HostFiles.serverConditionsMet(ctx)) { refusal = "Server mode needs Wi-Fi and a charger."; return@Button }
                // The host reads the modem setting at start: set it first.
                val changed = (mode == Mode.PHONE || mode == Mode.SERVER) && radio != null && ModemBridge.enabled(ctx) != modem
                if (changed) ModemBridge.configure(ctx, modem)
                Node.start(mode)
                if (changed) Node.restartHost()
                onConnected()
            },
            enabled = ready, modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text(if (conn.state != Conn.State.OFF && conn.mode == mode) "Reconnect" else "Connect") }
        refusal?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (conn.state != Conn.State.OFF) FilledTonalButton(onClick = { Node.stop(); onConnected() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Disconnect") }
        }
    }
    if (picking) BlePicker { addr, name ->
        picking = false
        if (addr == null) return@BlePicker
        Node.prefs.bleAddress = addr; Node.prefs.bleName = name; radio = name
        // A radio chosen for a phone that does the work is meant to be used: "Connect" switches it on.
        if (mode == Mode.PHONE || mode == Mode.SERVER) modem = true
        // The way that is in use takes the chosen radio at once. A way that is not in use yet waits for "Connect":
        // choosing a radio never switches how the phone connects.
        if (Node.prefs.onboarded && mode == conn.mode) {
            // For a phone that is the node, choosing a radio means: use it as the LoRa modem.
            val turnOn = (mode == Mode.PHONE || mode == Mode.SERVER) && !ModemBridge.enabled(ctx)
            if (turnOn) { ModemBridge.configure(ctx, true); modem = true }
            Node.start(mode)
            if (turnOn) Node.restartHost()
        }
    }
}

/**
 * Links this phone to a computer that runs Må:rse. The computer is found on the network and shows a six-digit code;
 * nobody types an address or a key. The manual way stays behind "Type the address and key instead".
 * Same steps and words as the PC web client's "My devices".
 */
@Composable
private fun PairComputer(address: String, key: String, advanced: Boolean, onAddress: (String) -> Unit, onKey: (String) -> Unit, onPaired: () -> Unit) {
    val ctx = LocalContext.current
    val found by Pairing.found.collectAsState()
    val searching by Pairing.searching.collectAsState()
    var code by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var manual by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    DisposableEffect(Unit) { Pairing.start(ctx); onDispose { Pairing.stop() } }
    val paired = key.contains('.') && address.isNotBlank()
    /** Enrolls this phone with the computer using the six-digit code and shows how it went. */
    fun link(host: String, c: String) {
        busy = true; message = null
        Pairing.enroll(host, c, android.os.Build.MODEL ?: "Phone") { r ->
            main.post {
                busy = false
                when (r) {
                    Pairing.Result.Ok -> { code = ""; message = "Linked. The computer approved this phone."; onPaired() }
                    Pairing.Result.BadCode -> message = "The code is wrong or has run out. Ask the computer for a new one."
                    Pairing.Result.Full -> message = "That computer already has as many devices as it allows. Remove one on the computer first."
                    is Pairing.Result.Failed -> message = r.reason
                }
            }
        }
    }
    val scan = androidx.activity.compose.rememberLauncherForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { r ->
        r.contents?.let { text ->
            val parsed = Pairing.parseLink(text)
            if (parsed == null) message = "That is not the code of a computer."
            else { onAddress(parsed.first); link(parsed.first, parsed.second) }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (paired) Text(tr("Linked to {0}. This phone has its own key, so the computer can remove it later without touching other devices.", address),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(if (found.isEmpty()) (if (searching) "Looking for your computer on this network…" else "No computer found on this network.") else "Found on this network",
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        found.forEach { f ->
            TextButton(onClick = { onAddress(f.address); message = null }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(f.name, fontWeight = if (address == f.address) FontWeight.Bold else FontWeight.Normal)
                    Text(f.address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (address == f.address) Icon(Icons.Filled.Check, contentDescription = "Chosen")
            }
        }
        if (address.isNotBlank() && !paired || found.any { it.address == address }) {
            OutlinedTextField(code, { v -> code = v.filter(Char::isDigit).take(6); message = null }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Six-digit code shown on the computer") },
                keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword))
            Button(
                onClick = { link(address, code) },
                enabled = code.length == 6 && !busy, modifier = Modifier.fillMaxWidth().height(48.dp),
            ) { Text(if (busy) "Linking…" else "Link to this computer") }
        }
        TextButton(onClick = {
            scan.launch(com.journeyapps.barcodescanner.ScanOptions().setPrompt("Scan the code shown on the computer").setBeepEnabled(false).setOrientationLocked(false))
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Scan the QR code on the computer") }
        message?.let { Text(it, color = if (it.startsWith("Linked")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
        TextButton(onClick = { manual = !manual }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (manual) "Hide" else "Type the address and key instead") }
        if (manual || advanced && address.isNotBlank() && !paired) {
            OutlinedTextField(address, onAddress, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Address, e.g. 192.168.1.20:8080") })
            OutlinedTextField(key, onKey, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Emergency access key (in access-key.txt on the computer)") })
        }
    }
}

/** The bottom sheet with the connection choices. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionSheet(onDismiss: () -> Unit) {
    Sheet("How the phone connects", onDismiss) {
        // imePadding first, so the keyboard never covers the address and key fields of the home computer.
        Column(Modifier.imePadding().padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Server mode belongs to the Advanced view (it stays visible while it is in use).
            ModeChooser(advanced = SettingsView.advanced || Node.conn.collectAsState().value.mode == Mode.SERVER, onConnected = onDismiss)
        }
    }
}

// ---------- you ----------

/** Which settings view is shown: Simple (a few settings, guided) or Advanced (every setting). Kept in the preferences. */
object SettingsView {
    var advanced by mutableStateOf(Node.prefs.settingsAdvanced)
        private set
    /** Chooses the Simple or Advanced view and saves it. */
    fun set(v: Boolean) { advanced = v; Node.prefs.settingsAdvanced = v }
}

/** What belongs to MeshCore besides its setup: how it sends, and the repeaters one can log in to. */
@Composable
private fun MeshCoreMore(onNode: () -> Unit) {
    val meshcore by Node.meshcoreAccess.collectAsState()
    var sending by remember { mutableStateOf(false) }
    var repeaters by remember { mutableStateOf(false) }
    if (meshcore.key == null) return
    GroupTitle("Sending and repeaters")
    Group {
        GroupRow("Sending settings",
            tr("{0} byte path hash", meshcore.radio.hashSize) + (if (meshcore.radio.scope.isEmpty()) " · " + tr("no region") else " · " + meshcore.radio.scope.split(",").joinToString(", ") { "#$it" }),
            leading = { RowIcon(Icons.Outlined.Tune, meshcore = true) }) { sending = true }
        // Repeaters and rooms have one home: You › Network › Repeaters (docs/design/repeater-admin.md). Sensors are logged in to here.
        val sensors = meshcore.nodes.any { it.type == 4 }
        ListRow("Repeaters", sub = "Shortcut · You › Network › Repeaters", leading = { RowIcon(Icons.Outlined.Router, meshcore = true) },
            trailing = Trailing.Shortcut, onClick = { PageNav.open(MePage.REPEATERS) })
        if (sensors) { RowDivider(); GroupRow("MeshCore sensors", "Log in to a sensor with its own password", last = true,
            leading = { RowIcon(Icons.Outlined.Router, meshcore = true) }) { repeaters = true } }
    }
    if (sending) SendingSheet(meshcore.radio) { sending = false }
    if (repeaters) RepeaterSheet(onNode, meshcore.nodes) { repeaters = false }
}

/** Path hash size and region scope for everything this account sends over MeshCore. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SendingSheet(radio: Node.McRadio, onDismiss: () -> Unit) {
    var size by remember { mutableIntStateOf(radio.hashSize.coerceIn(1, 3)) }
    var region by remember { mutableStateOf(radio.scope) }
    var error by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    BareSheet(onDismiss) {
        Column(Modifier.padding(bottom = 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Sending settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                NetworkTag()
            }
            Text("Path hash size", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SegmentedTabs(listOf("1 byte", "2 bytes", "3 bytes"), size - 1, { size = it + 1 })
            OutlinedTextField(
                region, { region = it.replace(" ", "").replace("#", "") }, Modifier.padding(horizontal = 16.dp).fillMaxWidth(), singleLine = true,
                label = { Text("Regions, e.g. dk,dk-nordjylland") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            )
            Text("2 or 3 bytes need repeaters that support it. A region makes only repeaters with that region pass your messages on. With several regions, each message is sent once per region.",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (error.isNotEmpty()) Text(error, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Button(
                onClick = {
                    if (region.isNotEmpty() && (region.split(",").size > 8 || !region.split(",").all { Regex("[A-Za-z0-9-]{1,24}").matches(it) })) {
                        error = "Up to 8 regions, separated by commas. A region uses letters, digits and -, up to 24 characters."
                    } else {
                        error = ""; saving = true
                        scope.launch {
                            val answer = Node.mcCall("set-radio:$size:${region.toByteArray().hex()}")
                            saving = false
                            if (answer?.radio?.hashSize == size && answer.radio.scope == region) { Node.mcAsk("overview"); onDismiss() }
                            else error = "Not saved. The internet server did not accept it: it probably needs updating to the newest version."
                        }
                    }
                },
                enabled = !saving, modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(48.dp),
            ) { Text(if (saving) "Saving…" else "Save") }
        }
    }
}

/** The MeshCore sensors your radio hears (repeaters and rooms are in You › Network › Repeaters). Logging in happens on its page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RepeaterSheet(onNode: () -> Unit, nodes: List<Node.McNode>, onDismiss: () -> Unit) {
    val list = nodes.filter { it.type == 4 }.sortedWith(compareBy({ it.hops }, { it.name }))
    BareSheet(onDismiss) {
        Column {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("MeshCore sensors", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                NetworkTag()
            }
            Hint("Choose a sensor. You log in on its page with its own password; nothing is sent until you do.")
            Group {
                list.forEachIndexed { i, n ->
                    GroupRow(mcName(n.name, n.key, n.type),
                        tr(when (n.type) { 3 -> "Room"; 4 -> "Sensor"; else -> "Repeater" }) + " · " + hopsPlain(n.hops),
                        last = i == list.lastIndex, leading = { RowIcon(Icons.Outlined.Router, meshcore = true) },
                    ) {
                        McNav.node = n.key; McNav.nodeMode = true
                        onNode()
                        onDismiss()
                    }
                }
            }
        }
    }
}

/** The content of one page under You and Settings, chosen by [p]. */
@Composable
fun MePageContent(p: MePage, onNet: (NetPage) -> Unit = {}, onConnect: () -> Unit = {}, onRepeaterNode: () -> Unit = {}, onWelcome: () -> Unit = {}, onBack: () -> Unit = {}, go: (MePage) -> Unit = {}) {
    val conn by Node.conn.collectAsState()
    val me by Node.me.collectAsState()
    // The network page scrolls by itself.
    if (p == MePage.NETHOME) {
        NetworkScreen(onPage = onNet, onConnect = onConnect, go = go)
        return
    }
    // Each page has its own scroll position: without the key a new page opens where the last one was scrolled to.
    val scroll = key(p) { rememberScrollState() }
    Column(Modifier.fillMaxSize().verticalScroll(scroll).imePadding().padding(bottom = 24.dp)) {
        when (p) {
            MePage.FOLLOWERS -> FollowersSection()
            MePage.PHONE_TONES -> PhoneTonesPage()
            MePage.MESHCORE -> if (me == null) Hint("Connect first.") else {
                // The way there: Må:rse reaches the other radio network through a backbone server.
                ChainCard(listOf(Icons.Outlined.Smartphone to tr("Må:rse"), Icons.Outlined.Public to tr("Internet server"), Icons.Outlined.Router to tr("MeshCore")), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                PageNote("MeshCore is another radio network. Må:rse reaches it through an internet server.")
                MeshCoreCard()
                val account by Node.person.collectAsState()
                if (account != null && account?.state != PersonState.MEMBER) {
                    // MeshCore proves access with the account: one row to the account page.
                    Group(Modifier.padding(top = 8.dp)) { NavRow("Requires an account", Icons.Outlined.Person, sub = tr("MeshCore proves access with your account."), last = true) { go(MePage.NODE) } }
                } else { MeshCoreAccessSection(setup = true); MeshCoreMore(onRepeaterNode) }
            }
            MePage.NODE -> if (me != null) ProfilePage(go) else Hint("Connect first.")
            MePage.RADIO -> if (me != null) NodeSection(radioPart = true) else Hint("Connect first.")
            MePage.APP -> NotificationsPage(go)
            MePage.APPEARANCE -> AppearancePage()
            MePage.HELP -> HelpPage(onWelcome, onLicences = { go(MePage.LICENCES) })
            MePage.LICENCES -> LicencesPage()
            MePage.APPS -> AppsPage(go)
            MePage.BLUETOOTH -> BluetoothPage()
            MePage.ADMINS -> AdminSection()
            MePage.X_EMERGENCY -> EmergencyPage()
            MePage.SERVER -> ServerPanel()
            MePage.ATAK -> AtakSection()
            MePage.APRS -> GatewayPage("aprs")
            MePage.MQTT -> GatewayPage("mqtt")
            MePage.SATELLITE -> GatewayPage("satellite")
            MePage.CAR -> CarPage()
            MePage.BACKUP -> BackupHubPage()
            MePage.OFFLINE_MAP -> OfflineMapPage()
            MePage.FIRMWARE -> FirmwareSection()
            MePage.FLASH -> FlashSection(onClose = onBack)
            MePage.TONES -> TonesSection()
            MePage.EXPERIMENTAL -> ToolsPage(go)
            MePage.RADIOHOME -> RadioPage(go, onConnect)
            MePage.TROUBLE -> ToolsPage(go, troubleFirst = true)
            MePage.NETHOME -> {}
            MePage.WARDRIVING -> WarDrivingPage(onFound = { go(MePage.WAR_FOUND) })
            MePage.WAR_FOUND -> WarFoundPage(onStart = { go(MePage.WARDRIVING) })
            MePage.X_POWER -> PowerPage()
            MePage.X_NEIGHBOURS -> NeighbourSignalPage()
            MePage.X_GPS -> GpsPage()
            MePage.X_PING -> PingPage()
            MePage.X_CRAWL -> CrawlPage()
            MePage.X_DHT -> DhtPage()
            MePage.X_SIGHT -> SightPage(go, onBack)
            MePage.X_AIM -> AimPage()
            MePage.X_WALK -> RangeWalkPage()
            MePage.X_FOX -> FoxHuntPage()
            MePage.X_OK -> AreYouOkPage()
            MePage.X_JOURNEY -> JourneyPage()
            MePage.TRAFFIC -> TrafficPage()
            MePage.BATCH -> RepeaterBatchPage()
            MePage.SHARE_PAGES -> SharePagesPage()
            MePage.SHARE_APP -> ShareAppPage()
            MePage.SENSORS, MePage.REPEATERS, MePage.PAGES_SETTINGS -> {}   // drawn by the shell
            MePage.X_SPECTRUM -> SpectrumPage(go)
            MePage.X_RECORDINGS -> RecordingsPage()
            MePage.HOST -> when (conn.mode) {
                Mode.PHONE -> HostSection(server = false)
                Mode.SERVER -> HostSection(server = true)
                else -> Hint("Host settings are for the phone node and server mode.")
            }
        }
    }
}

// ---------- first start ----------

/** The name typed in the first-start guide, before the node is running. It is sent as soon as the node has an address. */
@OptIn(DelicateCoroutinesApi::class)
private fun sendNameWhenReady(name: String) {
    if (name.isBlank()) return
    GlobalScope.launch {
        withTimeoutOrNull(120_000) { Node.me.first { it != null } } ?: return@launch
        Node.send(Cmd.setName(name.trim())); Node.send(Cmd.getName()); Node.send(Cmd.announce())
    }
}

/** The first three steps of the first start: welcome and language, what to call you, and how this phone connects. */
@Composable
fun Welcome(nav: Nav) {
    var step by remember { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    /** Marks the first start as done and goes to the home tab. */
    fun finish() {
        Node.prefs.onboarded = true
        nav.home()
    }
    var langSheet by remember { mutableStateOf(false) }
    val again = Node.prefs.onboarded
    GuideScaffold(
        "Welcome", step, WELCOME_STEPS,
        onBack = { if (step > 0) step-- else if (again) nav.welcome = null },
        primary = when (step) { 0 -> "Get started"; 1 -> "Continue"; else -> null },
        onPrimary = { step++ }, primaryEnabled = step != 1 || name.isNotBlank(),
    ) {
        when (step) {
            0 -> {
                GuideQuestion(Scene.CHATS, "Welcome to Må:rse", "With or without the internet. Må:rse uses the internet when it is there and radio when it is not.")
                val ctx = LocalContext.current
                val langs = listOf(dk.maarse.app.I18n.AUTO to tr("Follow the phone"), "en" to "English") + dk.maarse.app.I18n.languages.map { it.code to it.name }
                Group { NavRow("Language", value = langs.firstOrNull { it.first == dk.maarse.app.I18n.choice }?.second ?: langs[0].second, last = true) { langSheet = true } }
                if (langSheet) Sheet("Language", { langSheet = false }) { ChoiceList(langs, dk.maarse.app.I18n.choice, raw = true) { dk.maarse.app.I18n.setChoice(ctx, it); langSheet = false } }
                GroupTitle("You can")
                Group {
                    ListRow("Send messages without the internet", leading = { Tile(Icons.Outlined.ChatBubbleOutline) }, trailing = Trailing.None); RowDivider(60.dp)
                    ListRow("Reach people far away through the net", leading = { Tile(Icons.Outlined.Hub) }, trailing = Trailing.None); RowDivider(60.dp)
                    ListRow("See devices and coverage on a map", leading = { Tile(Icons.Outlined.Map) }, trailing = Trailing.None)
                }
            }
            1 -> {
                GuideQuestion(Scene.PEOPLE, "What should we call you?")
                GuideField(name, { name = it.take(24) }, "Your name")
                PageNote("Anyone can pick a name, so it is a hint, not a proof.")
            }
            else -> {
                GuideQuestion(null, "How will you use Må:rse?", "Most people choose the first one. You can change it any time.")
                Column(Modifier.padding(horizontal = 16.dp)) {
                    ModeChooser(first = true, onConnected = {
                        sendNameWhenReady(name)
                        Node.prefs.personName = name.trim()
                        finish()
                        // The radio is asked once. "Through my radio" chose it right here, so open its guide at once;
                        // the other ways go on to the account and then ask about a radio.
                        if (Node.prefs.mode == Mode.BLE) { GuideRequest.pending = true; nav.home(Tab.YOU); nav.go(Screen.Page(MePage.NETHOME)) } else nav.go(Screen.WelcomeAccount)
                    })
                }
            }
        }
    }
}

/** The steps of the first start: welcome, name, how, account, statistics, radio, protect the radio. */
private const val WELCOME_STEPS = 7

/**
 * The first-start account step: waits for the node, asks for a name if it has none, then creates or links the account.
 */
@Composable
fun WelcomeAccount(nav: Nav) {
    val me by Node.me.collectAsState()
    val account by Node.person.collectAsState()
    // The node takes a while to start the first time: show a splash, with nothing to press, until it answers.
    if (me == null) { StartSplash(); return }
    GuideScaffold("Welcome", 3, WELCOME_STEPS, onBack = {}, primary = if (account?.state == PersonState.NONE) "Later" else "Continue", onPrimary = { nav.go(Screen.WelcomeShare) }) {
        GuideQuestion(null, "Your account", "Create your account, or link this phone to the one on your computer.")
        // The name was asked in the first step; ask again only when it is still empty.
        if (me?.name.isNullOrBlank()) {
            var name by remember { mutableStateOf("") }
            GuideField(name, { name = it.take(24) }, "Your name")
            SecondaryButton("Save", { Node.send(Cmd.setName(name.trim())); Node.send(Cmd.getName()) }, Modifier.padding(horizontal = 16.dp), enabled = name.isNotBlank())
        }
        AccountSection(titled = false)
        if (account?.state == PersonState.NONE) PageNote("You can do this later under You › Profile and account. MeshCore needs an account.")
    }
}

/** Shown while the node starts for the first time. No button: the next step opens by itself. */
@Composable
private fun StartSplash() {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(safeInsets)) {
    Column(Modifier.fillMaxWidth().reachableBody(maxHeight).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(88.dp).clip(RoundedCornerShape(22.dp)).background(Green), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_stat), null, Modifier.size(56.dp), tint = androidx.compose.ui.graphics.Color.White)
        }
        Spacer(Modifier.height(24.dp))
        Text("Starting Må:rse…", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("This takes a moment the first time.", Modifier.padding(top = 6.dp, bottom = 20.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth(0.5f))
    }
    }
}

/** First start: Help the network. On by default; off is saved as --no-observe in this phone's settings.txt. */
@Composable
fun WelcomeShare(nav: Nav) {
    val ctx = LocalContext.current
    var share by remember { mutableStateOf(true) }
    GuideScaffold("Welcome", 4, WELCOME_STEPS, onBack = {}, primary = "Continue", onPrimary = {
        if (!share) {
            val now = HostFiles.readSettings(ctx, false)
            if (now.lines().none { it.trim() == "--no-observe" }) HostFiles.writeSettings(ctx, false, now.trimEnd() + (if (now.isBlank()) "" else "\n") + "--no-observe\n")
        }
        nav.go(Screen.WelcomeRadio)
    }) {
        GuideQuestion(null, "Help the network grow", "A radio hears other radios. If you use one, share simple statistics about that with the shared network, so everyone can see where coverage is good and where it is missing.")
        Group { ToggleRow("Share anonymous numbers", "Recommended. You can change it later under Network › Internet and sharing.", share, last = true) { share = it } }
        GroupTitle("What is sent")
        Group { ListRow("Which messages were heard, and how strongly", trailing = Trailing.None) }
        GroupTitle("What is never sent")
        Group { ListRow("Message text, contacts, your messages, your position", trailing = Trailing.None) }
        PageNote(if (share) "On. A moving device is shown by an address that changes every day." else "Off: nothing is sent. Må:rse works exactly the same.")
    }
}

/**
 * Step 7 of the first start: protect the radio. A new radio has the factory code 123456; the person chooses their own.
 * The radio is reached through the modem link of the phone node; with a code of its own already, or on Skip, the
 * guide ends.
 */
@Composable
private fun WelcomeProtect(nav: Nav) {
    val input = remember { CodeInput() }
    val own by Node.blePin.collectAsState()
    val connected = ModemBridge.connected
    // The code is saved when the radio has said it has an own code: until then nothing moves on.
    var saving by rememberSaveable { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(connected) { if (connected) { Node.blePin.value = null; ModemBridge.send(Cmd.getBlePin()) } }
    LaunchedEffect(own) { if (own == true) nav.home() }
    LaunchedEffect(saving) {
        if (!saving) return@LaunchedEffect
        // Ask the radio again now and then; give up after 20 seconds.
        repeat(10) {
            kotlinx.coroutines.delay(2_000)
            if (Node.blePin.value == true) return@LaunchedEffect
            ModemBridge.send(Cmd.getBlePin())
        }
        saving = false; failed = true
    }
    GuideScaffold("Welcome", 6, WELCOME_STEPS, onBack = {}, primary = "Save code", primaryEnabled = connected && !saving, onPrimary = {
        input.value()?.let { pin -> failed = false; Node.blePin.value = null; ModemBridge.send(Cmd.setBlePin(pin)); saving = true }
    }, onSkip = { nav.home() }) {
        GuideQuestion(Scene.LOCK, "Protect the radio", "The radio still has the factory code 123456. Choose your own, so others nearby cannot use it.")
        if (!connected) GuideLive("", tr("Connecting to the radio …"))
        else if (saving) GuideLive("", tr("Saving the code in the radio …"))
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { CodeFields(input) }
        if (failed) Text("The radio did not confirm the code. Check that it is close and on, and try again, or skip and do it later under You › Radio › Bluetooth.", color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp))
        PageNote("Write the code down: the radio never shows it. You can change it later under You › Radio › Bluetooth.")
    }
}

/**
 * Asks whether there is a radio: yes uses it as this phone's LoRa modem and goes on to protect it (Bluetooth only);
 * not now opens the app.
 */
@Composable
fun WelcomeRadio(nav: Nav) {
    val ctx = LocalContext.current
    var yes by remember { mutableStateOf(true) }
    var picking by remember { mutableStateOf(false) }
    var radio by remember { mutableStateOf(Node.prefs.bleName) }
    var protect by rememberSaveable { mutableStateOf(false) }
    var keepFirmware by remember { mutableStateOf(!Node.prefs.firmwareAsked || Node.prefs.keepFirmware) }
    if (protect) { WelcomeProtect(nav); return }
    GuideScaffold("Welcome", 5, WELCOME_STEPS, onBack = {}, primary = if (yes) "Use this radio" else "Open Må:rse", primaryEnabled = !yes || radio != null, onPrimary = {
        Node.prefs.keepFirmware = yes && keepFirmware
        if (yes && keepFirmware) dk.maarse.app.FirmwareLibrary.update(ctx)
        if (yes) {
            // The phone stays the node, so the radio is only its LoRa modem and has no role to choose here.
            // (A stand-alone repeater is set up under Settings, with "Through my radio only".)
            if (!ModemBridge.enabled(ctx)) { ModemBridge.configure(ctx, true); Node.restartHost() }
            else {
                // Already on: the bridge still holds the radio chosen before. Hand it the one chosen now.
                val chosen = Node.prefs.bleAddress
                if (chosen != null && (Node.prefs.mode == Mode.PHONE || Node.prefs.mode == Mode.SERVER)) { ModemBridge.stop(); ModemBridge.start(ctx, chosen) }
            }
            // The last step: the radio still has the factory code until its owner chooses one.
            // A cable radio has no Bluetooth code to protect.
            if (UsbRadio.isUsb(Node.prefs.bleAddress)) nav.home()
            else { Node.blePin.value = null; protect = true }
        } else nav.home()
    }) {
        GuideQuestion(Scene.RADIO, "Do you have a Må:rse radio?", "A small LoRa radio, for example a Heltec or a WisMesh. With one, Må:rse also works where there is no internet.")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ChoiceCard(Icons.Outlined.Router, "Yes, use it with this phone", "Recommended. The radio becomes this phone's antenna and the phone stays the node. Plug it in with a cable or choose it over Bluetooth.", yes, inset = false) { yes = true }
            ChoiceCard(Icons.Outlined.Smartphone, "Not now", "Start with chats. You can set up a radio later under You › Radio.", !yes, inset = false) { yes = false }
        }
        if (yes) Group {
            NavRow("Radio", value = radio ?: tr("Choose radio")) { picking = true }
            ToggleRow("Keep radio software on this phone", "About 7 MB. Then a radio can be set up by cable without internet.", keepFirmware, last = true) { keepFirmware = it }
        }
    }
    if (picking) BlePicker { addr, name ->
        picking = false
        if (addr != null) { Node.prefs.bleAddress = addr; Node.prefs.bleName = name; radio = name }
    }
}
