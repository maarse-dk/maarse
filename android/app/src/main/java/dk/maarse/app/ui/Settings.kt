package dk.maarse.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tune
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.ParcelUuid
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text as RawText
import dk.maarse.app.AtakBridge
import dk.maarse.app.I18n
import dk.maarse.app.tr
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import dk.maarse.app.parseAdminList
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dk.maarse.app.Cmd
import dk.maarse.app.Conn
import dk.maarse.app.HostFiles
import dk.maarse.app.Mode
import dk.maarse.app.Notify
import dk.maarse.app.Names
import dk.maarse.app.Node
import dk.maarse.app.Nus
import dk.maarse.app.PRECISION
import dk.maarse.app.UsbRadio

/** The permissions a Bluetooth scan needs on this Android version. */
private fun blePerms() = if (Build.VERSION.SDK_INT >= 31)
    arrayOf(android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT)
else arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION)

/** Whether every scan permission is granted. */
private fun hasPerms(ctx: Context) = blePerms().all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

/**
 * A sheet that lists radios on the USB cable and over Bluetooth and hands the chosen address and name to the caller,
 * or nulls when closed.
 */
@SuppressLint("MissingPermission")
@Composable
internal fun BlePicker(onDone: (String?, String?) -> Unit) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(hasPerms(ctx)) }
    var error by remember { mutableStateOf<String?>(null) }
    val found = remember { mutableStateListOf<Triple<String, String, Int>>() }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        granted = r.values.all { it }
        if (!granted) error = "Bluetooth permission was denied"
    }
    // Bumped by "Scan again": the scan restarts and the list starts empty, so a radio switched on a moment ago shows up.
    var round by remember { mutableStateOf(0) }
    // A radio over Bluetooth that is not paired yet: the code is told before the phone's own window asks for it.
    var unpaired by remember { mutableStateOf<Pair<String, String>?>(null) }
    // Radios on the USB cable show at once and follow plugging in and out.
    var usbRadios by remember { mutableStateOf(UsbRadio.devices(ctx)) }
    LaunchedEffect(round) { while (true) { usbRadios = UsbRadio.devices(ctx); kotlinx.coroutines.delay(1500) } }
    // The name each cable radio's owner gave it (asked over the cable, for radios Android has let us open).
    val usbNames = remember { androidx.compose.runtime.mutableStateMapOf<String, String>() }
    LaunchedEffect(usbRadios.map { UsbRadio.addressOf(it) }) {
        for (d in usbRadios) {
            val a = UsbRadio.addressOf(d)
            if (a in usbNames) continue
            val n = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { UsbRadio.probeName(ctx, d) }.getOrNull() }
            if (n != null) usbNames[a] = n
        }
    }
    DisposableEffect(granted, round) {
        if (!granted) { ask.launch(blePerms()); return@DisposableEffect onDispose {} }
        found.clear(); error = null
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        val sc = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || sc == null) { error = "Turn on Bluetooth and try again"; return@DisposableEffect onDispose {} }
        val cb = object : ScanCallback() {
            /** Adds a radio seen for the first time to the list. */
            override fun onScanResult(type: Int, r: ScanResult) {
                val a = r.device.address
                if (found.any { it.first == a }) return
                // The advertised name first: the phone caches the name it saw at pairing, so a renamed radio would show its old one.
                val n = r.scanRecord?.deviceName ?: r.device.name ?: "Unknown device"
                found.add(Triple(a, n, r.rssi))
            }
        }
        sc.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(Nus.SERVICE)).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        onDispose { runCatching { sc.stopScan(cb) } }
    }
    unpaired?.let { (a, n) ->
        AlertDialog(
            onDismissRequest = { unpaired = null },
            title = { Text("The code for this radio") },
            text = { Text("The first time, your phone asks for a code. A new radio has the code 123456. If you chose your own code, type that.") },
            confirmButton = { TextButton(onClick = { onDone(a, n) }) { Text("Continue") } },
            dismissButton = { TextButton(onClick = { unpaired = null }) { Text("Back") } },
        )
        return
    }
    // Mockup ble-picker: the radios as a choice list (name and signal), "Scan again", and "Use this radio".
    var chosen by remember { mutableStateOf<String?>(null) }
    // A new scan starts without a choice: the radio chosen before may not be in the new list.
    LaunchedEffect(round) { chosen = null }
    val items = usbRadios.map { d -> val a = UsbRadio.addressOf(d); Triple(a, usbNames[a] ?: UsbRadio.labelOf(d), tr("Cable")) } +
        found.filter { (_, n, _) ->
            // A sensor advertises the same Bluetooth service as a radio; the ones this phone knows are equipment, not radios.
            !(n.startsWith("Maarse-") && dk.maarse.app.Sensors.list.value.orEmpty().any { it.node.takeLast(4).equals(n.takeLast(4), ignoreCase = true) })
        }.sortedByDescending { it.third }.map { (a, n, rssi) ->
            val used = a == Node.prefs.bleAddress
            Triple(a, n, tr(if (rssi >= -75) "Strong signal" else "Weak signal") + " (" + rssi + " dBm)" + if (used) " · " + tr("Used before") else "")
        }
    Sheet(tr("Choose a Må:rse radio"), { onDone(null, null) }) {
        val note = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        if (!granted) Text(tr("To find your radio over Bluetooth, Android asks for access to \"devices nearby\". Må:rse uses it only to find the radio."), note, style = Type.rowSub, color = Palette.c.textSub)
        error?.let { Text(tr(it), note, style = Type.rowSub, color = Palette.c.bad) }
        if (items.isEmpty()) Text(tr(if (error == null) "Searching… The radio must be switched on and close by." else "Plugged in with a cable? Use an OTG cable and the radio shows up here."), note, style = Type.rowSub, color = Palette.c.textSub)
        else Group {
            items.forEachIndexed { i, (a, n, sub) ->
                ListRow(n, sub = sub, raw = true, trailing = Trailing.Radio(chosen == a), onClick = { chosen = a })
                if (i < items.lastIndex) RowDivider()
            }
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            SecondaryButton(tr("Scan again"), { granted = hasPerms(ctx); round++ }, Modifier.fillMaxWidth())
            PrimaryButton(tr("Use this radio"), {
                val a = chosen ?: return@PrimaryButton
                val n = items.firstOrNull { it.first == a }?.second ?: return@PrimaryButton
                val paired = UsbRadio.isUsb(a) || runCatching { ctx.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(a).bondState == android.bluetooth.BluetoothDevice.BOND_BONDED }.getOrDefault(false)
                if (paired) onDone(a, n) else unpaired = a to n
            }, Modifier.fillMaxWidth(), enabled = chosen != null)
        }
    }
}

// ---------- the node (radio, phone host or remote host) ----------

/** Role, regions and the radio (Radio). */
@Composable
internal fun NodeSection(radioPart: Boolean = true) {
    val ctx = LocalContext.current
    val me by Node.me.collectAsState()
    val stats by Node.stats.collectAsState()
    val regions by Node.regions.collectAsState()
    val sharing by Node.sharing.collectAsState()
    val radio by Node.radio.collectAsState()
    val conn by Node.conn.collectAsState()
    // The radio page changes values in a sheet: tap a row, change, save.
    var edit by remember { mutableStateOf<String?>(null) }

    // Site is for a fixed radio on a roof or mast: a repeater or an anchor. A client (a phone) has none.
    val fixedNode = when (conn.mode) {
        Mode.PHONE, Mode.SERVER -> hostRole(ctx, conn.mode == Mode.SERVER) in listOf("repeater", "anchor")
        Mode.BLE -> stats[7] == 1 || stats[7] == 3
        Mode.REMOTE -> true
    }
    if (radioPart) {
        // Mockup: the why card, Role and Regions with their value on the right, then Help others.
        WhyCard("The role decides whether your radio passes messages on for others. A phone you carry is a Client. A radio on a roof or mast is a Repeater. Regions keep channel messages local: a message marked with a region only travels where radios have it.",
            title = "What does a role do?", modifier = Modifier.padding(top = 8.dp))
        Group(Modifier.padding(top = 12.dp)) {
            NavRow(if (conn.mode == Mode.PHONE) "The phone's role" else "Role", value = tr(roleSummary().substringBefore(" · "))) { edit = "role" }
            NavRow("Regions", value = regions?.names?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.joinToString(", ") { tr(regionTitle(it)) }?.ifEmpty { null } ?: tr("The whole network"), last = !fixedNode) { edit = "regions" }
            if (fixedNode) NavRow("Site", sub = tr("Antenna height and gain, for a fixed radio"), last = true) { edit = "site" }
        }
        // A radio carries by its role; only a host that is the node has this choice.
        val sh = sharing
        if (sh != null && conn.mode != Mode.BLE) {
            GroupTitle("Help the network")
            Group {
                ToggleRow("Carry messages for others", "Keeps messages for people out of reach for up to 2 hours and hands them on. It cannot read them.", sh.carry, last = true) {
                    Node.send(Cmd.setSharing(sh.prec, (sh.lat * 1e7).toInt(), (sh.lon * 1e7).toInt(), sh.telemetry, sh.moves, it)); Node.send(Cmd.getSharing())
                }
            }
        }
    }

    if (radioPart) {
    // The role sheet (mockup): one line, then the five roles as radio rows with a line each.
    if (edit == "role") Sheet("Role", { edit = null }) {
        Text("The role decides whether the radio passes messages on for others.", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = Type.rowSub, color = Palette.c.textSub)
        val server = conn.mode == Mode.SERVER
        val current = when (conn.mode) { Mode.BLE -> stats[7]?.let { HOST_ROLES.getOrNull(it) }; Mode.PHONE, Mode.SERVER -> hostRole(ctx, server); Mode.REMOTE -> null }
        var asked by remember { mutableStateOf<String?>(null) }
        autoNow(stats[7], stats[8])?.let { Text(tr(it), Modifier.padding(horizontal = 16.dp), style = Type.rowSub, color = Palette.c.text) }
        Group(Modifier.padding(top = 8.dp)) {
            Names.ROLES.forEachIndexed { i, label ->
                val role = HOST_ROLES[i]
                ListRow(label, sub = tr(Names.ROLE_HELP[i]), enabled = conn.mode != Mode.REMOTE, trailing = Trailing.Radio(current == role), onClick = {
                    when (conn.mode) {
                        Mode.BLE -> { Node.send(Cmd.setRole(i)); Node.send(Cmd.getStats()) }
                        Mode.PHONE, Mode.SERVER -> if (role != current) asked = role
                        Mode.REMOTE -> {}
                    }
                })
                if (i < Names.ROLES.lastIndex) RowDivider(16.dp)
            }
        }
        if (conn.mode == Mode.REMOTE) PageNote("You follow a host on another computer. Its role is set on that computer.")
        asked?.let { role ->
            ConfirmDialog(tr("Switch to {0}?", tr(Names.ROLES[HOST_ROLES.indexOf(role)])), tr("The radio restarts to apply the new role. Messages may be delayed for a moment."), "Switch",
                onConfirm = { setHostRole(ctx, server, role); asked = null }, onDismiss = { asked = null }, rawTitle = true, icon = Icons.Outlined.Tune)
        }
    }
    }

    if (radioPart && fixedNode) {
    if (edit == "site") Sheet("Site, for a fixed radio", { edit = null }) { SiteCard() }
    }

    if (radioPart) {
    // The regions sheet (mockup): one line, the common choices as radio rows, other regions in a field.
    if (edit == "regions") Sheet("Regions", { edit = null }) {
        val cur = regions?.names?.trim() ?: ""
        var reg by remember(regions) { mutableStateOf(cur) }
        /** Sends the regions to the node and asks for them again. */
        fun save(v: String) { Node.send(Cmd.setRegions(regions?.strict ?: false, v.trim())); Node.send(Cmd.getRegions()) }
        Text("Regions decide where your channel messages travel. It is not the radio frequency.", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = Type.rowSub, color = Palette.c.textSub)
        Group(Modifier.padding(top = 8.dp)) {
            ListRow("Denmark", trailing = Trailing.Radio(cur == "dk"), onClick = { save("dk"); edit = null }); RowDivider(16.dp)
            if (cur.isNotEmpty() && cur != "dk") { ListRow(cur.split(",").joinToString(", ") { tr(regionTitle(it.trim())) }, raw = true, trailing = Trailing.Radio(true)); RowDivider(16.dp) }
            ListRow("The whole network", trailing = Trailing.Radio(cur.isEmpty()), onClick = { save(""); edit = null })
        }
        GroupTitle("Other regions")
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            ComposerField(reg, { reg = it }, Modifier.weight(1f), placeholder = tr("e.g. dk, nordjylland"), maxLines = 1)
            TextButton(onClick = { save(reg); edit = null }, Modifier.heightIn(min = 48.dp)) { Text("Save") }
        }
    }

    radio?.let { r ->
        GroupTitle("Radio")
        Card2 {
            Text("%.3f MHz · SF%d · %.1f kHz · %d dBm".format(r.freq / 1e6, r.sf, r.bw / 1e3, r.power), fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
            Text("All Må:rse radios use the same settings, so everyone hears everyone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    }

}

/** The Bluetooth code of the radio the phone is connected to. */
@Composable
internal fun BleSection() {
    val conn by Node.conn.collectAsState()
    // A host (on this phone or a computer) has no Bluetooth code of its own.
    if (conn.mode != Mode.BLE) return
    val known by Node.blePin.collectAsState()
    LaunchedEffect(conn.state) { Node.send(Cmd.getBlePin()) }
    BleCodeCard(known) { pin -> Node.blePin.value = null; Node.send(Cmd.setBlePin(pin)) }
    val bleName by Node.bleName.collectAsState()
    BleNameCard(bleName) { Node.bleName.value = null; Node.send(Cmd.setBleName(it)); Node.send(Cmd.getBleName()) }
}

/**
 * The two fields for a new Bluetooth code and why the last try was refused; [value] gives the code when both fields
 * hold the same acceptable one.
 */
internal class CodeInput {
    var one by mutableStateOf("")
    var two by mutableStateOf("")
    var refused by mutableStateOf("")

    /** The code, or null after saying what is wrong. */
    fun value(): Int? {
        refused = when {
            one.length != 6 || !one.all { it in '0'..'9' } -> "The code must be 6 digits."
            one == "123456" -> "Choose a code other than 123456."
            one != two -> "The two codes are not the same."
            else -> ""
        }
        return if (refused.isEmpty()) one.toInt() else null
    }
}

/** The two hidden fields for a new Bluetooth code and why it was refused. */
@Composable
internal fun CodeFields(input: CodeInput) {
    val keys = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword)
    val hidden = androidx.compose.ui.text.input.PasswordVisualTransformation()
    OutlinedTextField(input.one, { input.one = it.take(6); input.refused = "" }, Modifier.fillMaxWidth(), label = { Text("New code (6 digits)") }, singleLine = true,
        keyboardOptions = keys, visualTransformation = hidden)
    OutlinedTextField(input.two, { input.two = it.take(6); input.refused = "" }, Modifier.fillMaxWidth(), label = { Text("The same code again") }, singleLine = true,
        keyboardOptions = keys, visualTransformation = hidden)
    if (input.refused.isNotEmpty()) Text(input.refused, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}

/** Changes a node's Bluetooth code: the connected radio, or one managed from a distance. The same card as in the PC
 *  client. The node never sends the code, only whether it has its own. */
@Composable
internal fun BleCodeCard(own: Boolean?, send: (Int) -> Unit) {
    val input = remember { CodeInput() }
    var ask by remember { mutableStateOf<Int?>(null) }
    GroupTitle("Bluetooth code")
    Card2 {
        Text("A phone or computer must type this code to use the radio over Bluetooth. Write it down: the radio never shows it. A forgotten code is replaced over USB, or over the network by an administrator.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(when (own) { null -> "Whether the radio has its own code is not known yet."; true -> "The radio has its own code."; false -> "The radio still has the factory code 123456." },
            style = MaterialTheme.typography.bodySmall)
        CodeFields(input)
        TextButton(onClick = { ask = input.value() }) { Text("Save code") }
    }
    ask?.let { pin ->
        AlertDialog(onDismissRequest = { ask = null },
            title = { Text("Save code") },
            text = { Text("Save this Bluetooth code on the radio? Other paired phones are forgotten and must type the new code.") },
            confirmButton = { TextButton(onClick = { ask = null; send(pin); input.one = ""; input.two = "" }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { ask = null }) { Text("Cancel") } })
    }
}

/**
 * Shown while a radio still has the factory Bluetooth code, over whatever screen is open: asks for a new 6-digit
 * code, or "Later".
 */
@Composable
internal fun OwnCodeDialog() {
    val needed by Node.codeNeeded.collectAsState()
    val send = needed ?: return
    val input = remember(send) { CodeInput() }
    AlertDialog(onDismissRequest = {},
        title = { Text("Choose your own Bluetooth code") },
        text = {
            androidx.compose.foundation.layout.Column {
                Text("This radio still has the factory code 123456, which everyone knows. Choose your own 6-digit code and write it down: the radio never shows it.")
                CodeFields(input)
            }
        },
        confirmButton = { TextButton(onClick = { input.value()?.let(send) }) { Text("Save code") } },
        dismissButton = { TextButton(onClick = { Node.codeNeeded.value = null }) { Text("Later") } })
}

/** The phone and the radio did not pair (wrong code, too late or dismissed). Shown over whatever screen is open. */
@Composable
internal fun PairingFailedDialog() {
    val failed by Node.unpaired.collectAsState()
    val f = failed?.takeIf { it.ask } ?: return
    val later = { Node.unpaired.value = f.copy(ask = false) }
    AlertDialog(onDismissRequest = later,
        title = { Text("The radio did not pair") },
        text = { Text("The code may be wrong, or it was typed too late. A new radio has the code 123456. If you chose your own code, type that.") },
        confirmButton = { TextButton(onClick = { Node.pairAgain() }) { Text("Try again") } },
        dismissButton = { TextButton(onClick = later) { Text("Not now") } })
}

/** Who may manage the node from a distance: up to four addresses, one per line. */
@Composable
internal fun AdminSection() {
    val admins by Node.admins.collectAsState()
    val conn by Node.conn.collectAsState()
    LaunchedEffect(conn.state) { Node.send(Cmd.getAdmins()) }
    var sent by remember { mutableStateOf<List<String>?>(null) }
    var refused by remember { mutableStateOf(false) }
    // Mockup: one line, the addresses in one field, and the save button.
    PageIntro("At most 4. They can see status and change radio settings over the network.")
    val saved = admins
    if (saved == null) PageNote("Waiting for the node…")
    else {
        var text by remember(saved) { mutableStateOf(saved.joinToString("\n")) }
        OutlinedTextField(text, { text = it; refused = false; sent = null }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            label = { Text("Addresses (one per line)") }, minLines = 3, shape = Radius.field,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false))
        PageNote("The address of the device you manage this node from, not its own.")
        if (refused) GuideLive("bad", tr("Not saved: at most 4 lines, each an address of 32 characters (0-9 and a-f)."))
        if (sent == saved) GuideLive("ok", tr("Saved on the radio."))
        PrimaryButton("Save administrators", {
            val list = parseAdminList(text)
            refused = list == null
            // Cleared until the node answers, so "Saved" is only shown for what it has really taken.
            if (list != null && Node.send(Cmd.setAdmins(list))) { sent = list; Node.admins.value = null }
        }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    }
}

/** The node's routing role in a few words, for the Settings list. */
@Composable
internal fun roleSummary(): String {
    val ctx = LocalContext.current
    val conn by Node.conn.collectAsState()
    val stats by Node.stats.collectAsState()
    return when (conn.mode) {
        Mode.PHONE, Mode.SERVER -> when (hostRole(ctx, conn.mode == Mode.SERVER)) {
            "client" -> "Client · forwards nothing for others"
            "repeater" -> "Repeater · passes messages on for others"
            "relay" -> "Relay · passes on and carries messages where no repeater is around"
            "auto" -> autoNow(stats[7], stats[8])?.let { "Auto · $it" } ?: "Auto · a client, and a relay when no repeater is in range"
            else -> "Anchor · passes messages on and splits long paths"
        }
        Mode.BLE -> autoNow(stats[7], stats[8])?.let { "Auto · $it" }
            ?: stats[7]?.let { Names.ROLES.getOrNull(it) }?.let { "$it · your radio's role" } ?: "How your radio helps others"
        Mode.REMOTE -> "Set on the computer you follow"
    }
}

/** What a node in role Auto does right now, from [now]; null for other roles or other values. */
internal fun autoNow(role: Int?, now: Int?): String? = if (role != 4) null else when (now) {
    0 -> "right now a client (a repeater is near)"
    2 -> "right now a relay (no repeater near, or a neighbor needs it)"
    else -> null
}

/** The five roles by name, in the same order as [Names.ROLES] (the wire values 0-4 on a radio). */
internal val HOST_ROLES = listOf("client", "repeater", "relay", "anchor", "auto")

/** The routing role of the phone's own node: what its settings say, else the default for its kind
 *  (a phone node is a client, a server an anchor). Settings: `--role client|repeater|relay|anchor|auto`. */
internal fun hostRole(ctx: Context, server: Boolean): String {
    val lines = HostFiles.readSettings(ctx, server).lines().map { it.trim() }
    lines.firstOrNull { it.startsWith("--role ") }?.substringAfter(' ')?.trim()?.lowercase()
        ?.takeIf { it in HOST_ROLES }?.let { return it }
    if (lines.any { it == "--repeater-role" }) return "repeater"
    return if (server) "anchor" else "client"
}

/** Writes the role into the node's settings and restarts the node. */
private fun setHostRole(ctx: Context, server: Boolean, role: String) {
    val lines = HostFiles.readSettings(ctx, server).lines()
        .filter { it.trim().isNotEmpty() && it.trim() != "--repeater-role" && !it.trim().startsWith("--role ") }
    HostFiles.writeSettings(ctx, server, (lines + "--role $role").joinToString("\n"))
    Node.restartHost()
}

// ---------- the phone's own maarse-host ----------

/** The kinds of entry in the host settings lists: input fields, a HEADING that starts a group and a MORE marker. */
private enum class Kind { BOOL, BOOL_OFF, TEXT, LIST, SECRET, SELECT, HEADING, MORE }
/** One setting of the phone's host: its flag, kind, label, help and choices. */
private data class Field(val flag: String, val kind: Kind, val label: String, val help: String = "", val choices: List<Pair<String, String>> = emptyList())

/** The settings fields of the phone's host as a flat list, where a heading field starts each group. */
private val HOST_FIELDS = listOf(
    // The groups of the mockup's "Internet and sharing": Backbone, Post office, Sharing, Announcing and history, Trust.
    Field("backbone", Kind.HEADING, "Backbone"),
    Field("--public", Kind.BOOL, "Join the open backbone", "Connects to the public servers (nj01 …)."),
    // Expert fields: behind "More" until asked for.
    Field("", Kind.MORE, "More", ""),
    Field("--peer", Kind.LIST, "Also connect to", "host:port, one per line, e.g. a friend's host or your home PC."),
    Field("--dht", Kind.LIST, "DHT seeds", "host:port, one per line."),
    Field("--listen", Kind.TEXT, "Accept connections on", "off, or e.g. 0.0.0.0:4242 (only useful on Wi-Fi; mobile networks cannot be reached)."),
    Field("--modem-key", Kind.SECRET, "Wi-Fi modem key", "At least 12 characters, the same as in the radio. A radio that connects over the network as this phone's modem is refused without it."),
    Field("--no-relay", Kind.BOOL_OFF, "Relay for hosts behind NAT"),
    Field("--no-bordercast", Kind.BOOL_OFF, "Bordercast", "Only put path requests from the backbone on the radio when needed."),
    Field("post", Kind.HEADING, "Post office"),
    Field("--no-post-office", Kind.BOOL_OFF, "Keep mail for others (post office)", "Copies of mail for offline people, as one of three replicas."),
    Field("--mail-quota-mb", Kind.TEXT, "Post office size (MB)", "0 = no limit."),
    Field("--mailbox", Kind.TEXT, "My mailbox", "Address of a device that stores mail for me (32 hex characters)."),
    Field("sharing", Kind.HEADING, "Sharing"),
    Field("--no-observe", Kind.BOOL_OFF, "Share anonymous numbers", "What a radio on this phone hears (which packets and how strong), never message text, contacts or your position. It goes to the shared network (nj01), so everyone can see where coverage is good. The address of a moving device is replaced by one that changes every day. Switch it off to share nothing."),
    Field("announce", Kind.HEADING, "Announcing and history"),
   Field("--history-days", Kind.TEXT, "History (days)", "Default 90."),
    Field("--radio-quiet", Kind.BOOL, "Silence the radio's beeper", "A radio with a buzzer (RAK WisMesh Tag) plays a tone when a message or an alarm arrives (Radio tones). Tick this to stop it."),
    Field("", Kind.MORE, "More", ""),
    Field("--send-every", Kind.TEXT, "Send by itself every (hours)", "How often this phone announces itself on the radio, 0.25 to 64. Empty uses the default for the role."),
     Field("trust", Kind.HEADING, "Trust"),
    Field("--bulletin-key", Kind.LIST, "Trusted bulletin keys", "One per line (128 hex characters)."),
    Field("--alert-root", Kind.LIST, "Alert root keys", "Alerts signed under these roots are shown as verified."),
    // MQTT / Home Assistant: the same settings as on the PC (maarse-client, Connections).
    Field("mqtt", Kind.HEADING, "MQTT / Home Assistant"),
    Field("--mqtt", Kind.TEXT, "Broker", "host:port, empty = disabled."),
    Field("--mqtt-prefix", Kind.TEXT, "Topic prefix", "Default: maarse"),
    Field("--mqtt-user", Kind.TEXT, "User name", ""),
    Field("--mqtt-pass", Kind.SECRET, "Password", ""),
    // APRS (amateur radio) and the satellite link: the same settings as on the PC (maarse-client, Connections).
    Field("aprs", Kind.HEADING, "APRS (amateur radio)"),
    Field("--aprs-call", Kind.TEXT, "Your call sign", "Your amateur radio call sign, for example OZ1ABC-7."),
    Field("--aprs-is", Kind.TEXT, "APRS internet server", "host:port, for example rotate.aprs2.net:14580. Empty = APRS is off."),
    Field("--aprs-channel", Kind.TEXT, "Channel for APRS messages", "Messages sent to your call sign appear in this channel. Text you write in it that starts with @CALL goes out to that station."),
    Field("", Kind.MORE, "More", APRS_DETAILS),
    Field("--aprs-passcode", Kind.SECRET, "Passcode", "Needed to send anything to APRS. Without it Må:rse only listens."),
    Field("--aprs-finest", Kind.SELECT, "Position detail", "How exactly a position may be shown on APRS. A position you hide in Må:rse is never sent.",
        listOf("" to "About 1 km (default)", "10km" to "About 10 km (rougher)", "precise" to "Exact (about 1 m)")),
    Field("--aprs-filter", Kind.TEXT, "What to listen for", "A server filter, for example m/50 for stations within 50 km. Empty = only messages to your call sign."),
    Field("--aprs-kiss", Kind.BOOL, "Also use my radio TNC (KISS)", "Uses a KISS TNC that is already set up (--kiss or --kiss-tcp) as an APRS radio port as well."),
    Field("satellite", Kind.HEADING, "Satellite link"),
    Field("--satellite", Kind.TEXT, "Satellite modem", "Leave empty if you have none. Only alerts, direct messages and their acknowledgements cross it. Files and channel chat never do."),
    Field("", Kind.MORE, "More", SATELLITE_DETAILS),
)

private const val APRS_DETAILS = "APRS-IS is the internet network of amateur radio position and message reports. Each Må:rse device that shares a position becomes an APRS object under your call sign (name M plus the first 8 characters of its address), at most once every 10 minutes. Messages to your call sign go into the channel above and are acknowledged on APRS. Text is limited to 67 ASCII characters per APRS message. With a KISS TNC the packets are AX.25 UI frames to APZMRS."
private const val SATELLITE_DETAILS = "Driver and options, as driver:key=value,... . Available: sim (a test satellite between two hosts: one host has role=ground,listen=host:port, the other role=device,connect=host:port; other keys period, length, offset, latency, loss, seed, budget as messages/seconds, up, down). trillium is reserved for the Trillium modem and gives an error until its driver exists. The link is never a backbone link."

private val SERVER_FIELDS = listOf(
    Field("--public-addr", Kind.TEXT, "My public address", "host:port others reach this phone at (router port forward)."),
    Field("--public", Kind.BOOL, "Join the open backbone"),
    Field("--peer", Kind.LIST, "Also connect to", "host:port, one per line."),
    Field("--no-post-office", Kind.BOOL_OFF, "Post office"),
    Field("--mail-quota-mb", Kind.TEXT, "Post office size (MB)", "0 = no limit."),
    Field("--min-peers", Kind.TEXT, "Minimum backbone links", "Default 6."),
    Field("--public-map", Kind.BOOL, "Share the public map"),
    Field("--public-traffic", Kind.BOOL, "Share live traffic", "Requires Share the public map. Publishes recent packet counts and observations of verified announces."),
    Field("--share-open-channels", Kind.BOOL, "Share open channels", "Requires Share the public map. Automatically publishes activity and new text from open channels this server can identify."),
    Field("--alert-root", Kind.LIST, "Alert root keys"),
)

/** settings.txt as (flag, value) lines, in order; unknown lines are kept. */
private fun parseSettings(t: String): List<Pair<String, String?>> = t.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.map { l ->
    val i = l.indexOfFirst { it.isWhitespace() }
    if (i < 0) l to null else l.substring(0, i) to l.substring(i).trim()
}

/**
 * The host settings form, for the phone node, the server or one gateway, edited as settings.txt text and saved with a
 * node restart.
 */
@Composable
internal fun HostSection(server: Boolean, only: String? = null) {
    val ctx = LocalContext.current
    // [only] shows one gateway's fields (mqtt, aprs, satellite) as its own page under Connected apps.
    // A gateway page in the mockup's order: the few things most people need first, the rest under "For the technical".
    fun arranged(key: String, all: List<Field>): List<Field> {
        /** The field with a flag, or null. */
        fun field(flag: String) = all.firstOrNull { it.flag == flag }
        val tech = Field("tech", Kind.HEADING, "For the technical")
        return when (key) {
            "aprs" -> listOfNotNull(field("--aprs-call"), field("--aprs-passcode"), field("--aprs-finest"), tech, field("--aprs-is"), field("--aprs-channel"), field("--aprs-filter"), field("--aprs-kiss"))
            "mqtt" -> listOfNotNull(field("--mqtt"), field("--mqtt-user"), field("--mqtt-pass"), tech, field("--mqtt-prefix"))
            else -> all
        }
    }
    val fields = if (only != null) arranged(only, gatewayFields(only)) else if (server) SERVER_FIELDS else HOST_FIELDS.takeWhile { !(it.kind == Kind.HEADING && it.flag == "mqtt") }
    var raw by remember { mutableStateOf(HostFiles.readSettings(ctx, server)) }
    var saved by remember { mutableStateOf<String?>(null) }
    val lines = parseSettings(raw)
    /** Replaces the lines of one flag in the settings text; an empty list removes it. */
    fun set(flag: String, values: List<String?>) {
        val others = lines.filter { it.first != flag }
        raw = (others + values.map { flag to it }).joinToString("\n") { (f, v) -> if (v.isNullOrEmpty()) f else "$f $v" }
        saved = null
    }
    // What the gateways are doing now, from the host (settings page status).
    var status by remember { mutableStateOf<org.json.JSONObject?>(null) }
    LaunchedEffect(Unit) {
        Node.hostCall("GET", "/api/settings") { code, body -> if (code == 200) status = runCatching { org.json.JSONObject(body) }.getOrNull() }
    }
    val moreOpen = remember { mutableStateMapOf<String, Boolean>() }
    if (only != null) gatewayStatus(only, status)?.let { Hint(it) }
    else if (server) SectionTitle("Server on this phone")
    if (only != null) Unit
    else if (server) {
        val pw = HostFiles.adminPassword(ctx)
        Hint("Dashboard: http://<this phone's address>:8080 — log in with the admin password" + (pw?.let { ": $it" } ?: " (shown after the first start)."))
    }
    var group = ""
    // Fields after a "More" row stay hidden until it is opened.
    val shown = run {
        var g = ""
        var afterMore = false
        fields.map { f ->
            when (f.kind) {
                Kind.HEADING -> { g = f.flag; afterMore = false; f to true }
                Kind.MORE -> { afterMore = true; f to true }
                else -> f to (!afterMore || moreOpen[g] == true)
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { shown.forEach { (f, visible) ->
        if (f.kind == Kind.HEADING) group = f.flag
        if (!visible) return@forEach
        when (f.kind) {
            Kind.HEADING -> if (only == null || f.flag == "tech") {
                GroupTitle(f.label)
                gatewayStatus(f.flag, status)?.let { Hint(it) }
            }
            Kind.MORE -> Column(Modifier.padding(horizontal = 16.dp)) {
                TextButton(onClick = { moreOpen[group] = moreOpen[group] != true }) { Text(if (moreOpen[group] == true) "Less" else "More") }
                if (moreOpen[group] == true && f.help.isNotEmpty()) Text(f.help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Kind.SECRET -> OutlinedTextField(
                lines.lastOrNull { it.first == f.flag }?.second ?: "", { v -> set(f.flag, if (v.isBlank()) emptyList() else listOf(v.trim())) },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text(f.label) }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                supportingText = if (f.help.isNotEmpty()) ({ Text(f.help) }) else null,
            )
            Kind.SELECT -> {
                // Mockup: a row with the current choice that opens a sheet.
                val cur = lines.lastOrNull { it.first == f.flag }?.second ?: ""
                var open by remember { mutableStateOf(false) }
                Group { NavRow(f.label, value = tr(f.choices.firstOrNull { it.first == cur }?.second ?: f.choices.first().second), last = true) { open = true } }
                if (open) Sheet(f.label, { open = false }) {
                    ChoiceList(f.choices.map { it.first to tr(it.second) }, cur) { v -> set(f.flag, if (v.isEmpty()) emptyList() else listOf(v)); open = false }
                    if (f.help.isNotEmpty()) PageNote(f.help)
                }
            }
            Kind.BOOL, Kind.BOOL_OFF -> {
                val present = lines.any { it.first == f.flag }
                val on = if (f.kind == Kind.BOOL) present else !present
                // A long explanation goes in a "Why?" card under the row.
                val long = f.help.length > 160
                Group { ListRow(f.label, sub = if (long) null else f.help.ifEmpty { null }, trailing = Trailing.Toggle(on) { v -> set(f.flag, if (v == (f.kind == Kind.BOOL)) listOf(null) else emptyList()) }) }
                if (long) WhyCard(f.help)
            }
            Kind.TEXT -> OutlinedTextField(
                lines.lastOrNull { it.first == f.flag }?.second ?: "", { v -> set(f.flag, if (v.isBlank()) emptyList() else listOf(v.trim())) },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text(f.label) }, singleLine = true,
                supportingText = if (f.help.isNotEmpty()) ({ Text(f.help) }) else null,
            )
            Kind.LIST -> OutlinedTextField(
                lines.filter { it.first == f.flag }.joinToString("\n") { it.second ?: "" },
                { v -> set(f.flag, v.lines().map { it.trim() }.filter { it.isNotEmpty() }) },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text(f.label) },
                supportingText = if (f.help.isNotEmpty()) ({ Text(f.help) }) else null,
            )
        }
    } }
    if (only == null && !server) {
        // Mockup: "Share with the public map" (Sharing): none, only nodes on the map, or nodes, traffic and open channels.
        val has = { f: String -> lines.any { it.first == f } }
        val level = if (!has("--public-map")) 0 else if (has("--public-traffic") || has("--share-open-channels")) 2 else 1
        val levels = listOf("Nothing", "Only devices on the map", "Devices, traffic and open channels")
        var pubSheet by remember { mutableStateOf(false) }
        Group(Modifier.padding(top = 16.dp)) { NavRow("Share with the public map", value = tr(levels[level]), last = true) { pubSheet = true } }
        if (pubSheet) Sheet("Share with the public map", { pubSheet = false }) {
            ChoiceList(levels.mapIndexed { i, l -> i.toString() to tr(l) }, level.toString()) { v ->
                val n = v.toInt()
                set("--public-map", if (n >= 1) listOf(null) else emptyList())
                val after = parseSettings(raw)
                /** The settings lines with one flag without a value switched on or off. */
                fun keep(f: String, on: Boolean) = (after.filter { it.first != f } + if (on) listOf(f to null) else emptyList())
                var l2 = keep("--public-traffic", n == 2)
                l2 = l2.filter { it.first != "--share-open-channels" } + if (n == 2) listOf("--share-open-channels" to null) else emptyList()
                raw = l2.joinToString("\n") { (f, x) -> if (x.isNullOrEmpty()) f else "$f $x" }
                pubSheet = false
            }
            PageNote("Saved with Save and restart below.")
        }
    }
    if (only == null && !server) Group(Modifier.padding(top = 16.dp)) {
        NavRow("APRS, MQTT and satellite", sub = tr("Shortcut · You › Connected apps"), shortcut = true, last = true) { PageNav.open(MePage.APPS) }
    }
    if (only == "aprs") PageNote(APRS_DETAILS)
    saved?.let { GuideLive("ok", tr(it)) }
    if (only == null && !server) PageNote("Saving restarts Må:rse.")
    PrimaryButton(if (only != null) "Save" else "Save and restart", {
        HostFiles.writeSettings(ctx, server, raw)
        saved = "Saved. Restarting Må:rse…"
        Node.restartHost()
    }, Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
}

/** The fields of one gateway of the phone node (mqtt, aprs, satellite), its heading included. */
private fun gatewayFields(key: String): List<Field> {
    val start = HOST_FIELDS.indexOfFirst { it.kind == Kind.HEADING && it.flag == key }
    if (start < 0) return emptyList()
    val end = HOST_FIELDS.drop(start + 1).indexOfFirst { it.kind == Kind.HEADING }.let { if (it < 0) HOST_FIELDS.size else start + 1 + it }
    return HOST_FIELDS.subList(start, end)
}

/** A value from the phone node's settings.txt (null when the flag is not set). */
internal fun hostFlag(ctx: Context, flag: String): String? =
    parseSettings(HostFiles.readSettings(ctx, false)).lastOrNull { it.first == flag }?.let { it.second ?: "" }

/** Sets flags in the phone node's settings.txt (empty or null removes the flag), then restarts the node. */
internal fun setHostFlags(ctx: Context, values: Map<String, String?>) {
    val lines = parseSettings(HostFiles.readSettings(ctx, false)).filter { it.first !in values.keys }
    val added = values.filter { !it.value.isNullOrBlank() }.map { it.key to it.value!!.trim() }
    HostFiles.writeSettings(ctx, false, (lines + added).joinToString("\n") { (f, v) -> if (v.isNullOrEmpty()) f else "$f $v" })
    Node.restartHost()
}

/** Whether a gateway is set up in the phone node's settings. */
internal fun gatewayOn(ctx: Context, key: String): Boolean = when (key) {
    "aprs" -> !hostFlag(ctx, "--aprs-call").isNullOrBlank() && !hostFlag(ctx, "--aprs-is").isNullOrBlank()
    "mqtt" -> !hostFlag(ctx, "--mqtt").isNullOrBlank()
    else -> !hostFlag(ctx, "--satellite").isNullOrBlank()
}

/** The host's live status of one gateway (connected or not), or null when it does not say. */
internal fun gatewayConnected(s: org.json.JSONObject?, key: String): Boolean? = s?.optJSONObject(key)?.let { if (it.has("connected")) it.optBoolean("connected") else null }

/**
 * What the host's status says about APRS or the satellite link, in plain words; null for other groups or without a
 * status.
 */
private fun gatewayStatus(key: String, s: org.json.JSONObject?): String? {
    // The host reports APRS and the satellite link; the other groups have no status of their own.
    if (s == null || key !in setOf("aprs", "satellite")) return null
    val g = s.optJSONObject(key)
    if (g == null) return if (key == "satellite") "Not in use." else "APRS is off."
    if (key == "satellite") {
        val pass = if (g.isNull("pass_open")) "" else if (g.optBoolean("pass_open")) " A satellite is in view now." else " No satellite in view; messages wait for the next pass."
        return (if (g.optBoolean("connected")) "Connected." else "Not connected.") + pass +
            " Waiting: ${g.optInt("queued")}. Sent: ${g.optInt("sent")}. Received: ${g.optInt("received")}." +
            (if (g.optInt("dropped") > 0) " Dropped (queue full): ${g.optInt("dropped")}." else "")
    }
    val last = g.optLong("last_report_unix").let { if (it == 0L) "none yet" else java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it * 1000)) }
    return (if (g.optBoolean("connected")) "Connected to the APRS server." else "Not connected to the APRS server.") +
        " Positions sent: ${g.optInt("reports_out")}" + (if (g.optInt("hidden") > 0) " (${g.optInt("hidden")} kept back: too exact for your setting)" else "") +
        ". Last position: $last. Messages in: ${g.optInt("messages_in")}, out: ${g.optInt("messages_out")}."
}

// ---------- the app ----------

/** The notification settings: message and channel switches, the ongoing notice and the sounds. */
@Composable
internal fun AppSection() {
    val ctx = LocalContext.current
    var msgs by remember { mutableStateOf(Node.prefs.notifyMessages) }
    var chans by remember { mutableStateOf(Node.prefs.notifyChannels) }
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        GroupTitle("Notifications")
        Group {
            SwitchRow("Direct messages", "Notify when someone writes to you", msgs) { msgs = it; Node.prefs.notifyMessages = it }
            SwitchRow("Channel messages", "Notify about new messages in your channels", chans) { chans = it; Node.prefs.notifyChannels = it }
            GroupRow("Hide the ongoing notice", "Android's setting for \"Connection\": switch it off; messages still arrive", last = true) {
                Notify.channels(ctx)
                ctx.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                        .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, Notify.CH_SERVICE),
                )
            }
        }
        Hint("Alerts always notify. Severe, actual alerts use their own loud channel; change it in Android's notification settings.")
        SoundPickers()
    }
}

/**
 * ATAK on this phone (see [AtakBridge]): the switch, what has been sent and received, how to set ATAK up and, in the
 * Advanced view, the port settings.
 */
@Composable
internal fun AtakSection() {
    val atak by AtakBridge.state.collectAsState()
    var on by remember { mutableStateOf(Node.prefs.atak) }
    Group(Modifier.padding(top = 8.dp)) {
        SwitchRow("Connect to ATAK", atak.note.ifEmpty { "Shows your Må:rse contacts on ATAK's map" }, on, last = !on) { on = it; AtakBridge.setEnabled(it) }
        if (on) GroupRow(
            if (atak.atakUid != null) "ATAK is connected" else "Waiting for ATAK",
            if (atak.atakUid != null || atak.received + atak.objectsOut + atak.objectsIn > 0) "%d messages sent to ATAK, %d from ATAK. Map objects: %d sent, %d received.".format(atak.sent, atak.received, atak.objectsOut, atak.objectsIn)
            else "It is heard as soon as ATAK sends its position or a message.",
            last = true,
        ) {}
    }
    Hint("Lets you read and write direct messages from ATAK. Everything stays on this phone. Group channels are not shown in ATAK.")
    if (on) Hint("In ATAK, open Settings > Network Preferences > Network Connection Preferences > Manage Outputs, add an output named Må:rse with address 127.0.0.1, tick Advanced Options, choose TCP and set the server port to %d. Keep the input on UDP %d (ATAK has it already). Details: docs/guides/atak.md.".format(Node.prefs.atakListenPort, Node.prefs.atakInPort))
    if (on && Node.prefs.settingsAdvanced) {
        var inPort by remember { mutableStateOf(Node.prefs.atakInPort.toString()) }
        var listenPort by remember { mutableStateOf(Node.prefs.atakListenPort.toString()) }
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(inPort, { inPort = it.filter(Char::isDigit).take(5) }, Modifier.weight(1f), label = { Text("ATAK input port") }, singleLine = true)
            OutlinedTextField(listenPort, { listenPort = it.filter(Char::isDigit).take(5) }, Modifier.weight(1f).padding(start = 8.dp), label = { Text("Må:rse listens on") }, singleLine = true)
            TextButton(onClick = {
                val a = inPort.toIntOrNull()?.takeIf { it in 1024..65535 }
                val b = listenPort.toIntOrNull()?.takeIf { it in 1024..65535 }
                if (a != null && b != null) { Node.prefs.atakInPort = a; Node.prefs.atakListenPort = b; AtakBridge.restart() }
            }) { Text("Save") }
        }
    }
}

/** Keep the connection alive with the screen off: Android's battery optimisation exemption, shown as a switch. */
@SuppressLint("BatteryLife")
@Composable
internal fun BackgroundRow(last: Boolean = false) {
    val ctx = LocalContext.current
    val pm = ctx.getSystemService(PowerManager::class.java)
    var allowed by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
    // Android decides on its own screen: read the answer again when the person comes back.
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) allowed = pm.isIgnoringBatteryOptimizations(ctx.packageName)
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    SwitchRow("Keep running in the background", if (allowed) "Allowed. Messages arrive with the screen off." else "Android may stop the connection when the screen is off.", allowed, last) {
        ctx.startActivity(
            if (it) Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName))
            else Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        )
    }
}

/** The names of the choices in the Language row: Automatic (the device's language), English, or a language file. */
private fun languageOptions() = listOf(I18n.AUTO to tr("Automatic (device language)"), "en" to "English") + I18n.languages.map { it.code to it.name }

/** A row that shows the chosen language on the right, with a menu to change it. */
@Composable
internal fun LanguageRow(last: Boolean = false, leading: (@Composable () -> Unit)? = null) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val options = languageOptions()
    val current = if (I18n.choice == I18n.AUTO) tr("Automatic") else options.firstOrNull { it.first == I18n.choice }?.second ?: options[0].second
    Column {
        ValueRow("Language", current, last, leading) { open = true }
        DropdownMenu(open, { open = false }) {
            for ((code, name) in options) DropdownMenuItem(text = { RawText(name) }, onClick = { open = false; I18n.setChoice(ctx, code) }, modifier = Modifier.heightIn(min = 48.dp))
        }
    }
}

/** Server on this phone (mockup): what it is, whether it runs, and where to start it. */
@Composable
fun ServerPanel() {
    val ctx = LocalContext.current
    val conn by Node.conn.collectAsState()
    val running = conn.mode == Mode.SERVER
    Column {
        PageIntro("An old phone on Wi-Fi and power as a backbone node and post office. It stops by itself if it loses Wi-Fi or power.")
        StatusHero(if (running) tr("Server running") else tr("Server not running"), if (running) Dot.OK else Dot.WARN)
        if (running) {
            val pw = HostFiles.adminPassword(ctx)
            Group {
                ListRow("Dashboard", sub = "http://<" + tr("this phone's address") + ">:8080", trailing = Trailing.None)
                RowDivider()
                ListRow("Admin password", sub = pw ?: tr("Shown after the first start"), trailing = Trailing.None)
            }
            PageNote("Log in to the dashboard with the admin password.")
        } else {
            Group { NavRow("Turn on", sub = tr("Under Radio › Connection"), last = true) { ConnectNav.open() } }
            PageNote("The dashboard and the admin password are shown here when the server runs.")
        }
    }
}


/** Site of a fixed radio (repeater, anchor, host on a roof or mast): where it
 *  stands, how high the antenna is, its gain and who owns it. Sent in the
 *  node's announces, so maps and coverage pictures can use the real numbers. */
@SuppressLint("MissingPermission")
@Composable
private fun SiteCard() {
    val ctx = LocalContext.current
    val site by Node.site.collectAsState()
    val sharing by Node.sharing.collectAsState()
    val s = site
    var height by remember(s) { mutableStateOf(if ((s?.heightDm ?: 0) > 0) "%.1f".format(s!!.heightDm / 10.0) else "") }
    var gain by remember(s) { mutableStateOf(if (s != null && s.heightDm > 0) "%.1f".format(s.gainHdb / 2.0) else "") }
    var owner by remember(s) { mutableStateOf(s?.owner ?: "") }
    var lat by remember(sharing) { mutableStateOf(sharing?.takeIf { it.prec > 0 && it.lat != 0.0 }?.let { "%.5f".format(java.util.Locale.ROOT, it.lat) } ?: "") }
    var lon by remember(sharing) { mutableStateOf(sharing?.takeIf { it.prec > 0 && it.lon != 0.0 }?.let { "%.5f".format(java.util.Locale.ROOT, it.lon) } ?: "") }
    Text("For a radio on a roof or mast. The radio sends this in its announces, so maps and coverage pictures use the real antenna height, gain and power. Everything here is public: anyone can read it.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (s == null) { Text("Fetching…"); return }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(height, { height = it.filter { c -> c.isDigit() || c == '.' || c == ',' }.take(6) }, Modifier.weight(1f), label = { Text("Antenna height, m") }, singleLine = true)
        OutlinedTextField(gain, { gain = it.filter { c -> c.isDigit() || c == '.' || c == ',' || c == '-' }.take(5) }, Modifier.weight(1f), label = { Text("Antenna gain, dBi") }, singleLine = true)
    }
    OutlinedTextField(owner, { owner = it.take(40) }, Modifier.fillMaxWidth(), label = { Text("Owner: name or call sign (and a contact, if you want it public)") }, singleLine = true)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(lat, { lat = it.take(12) }, Modifier.weight(1f), label = { Text("Latitude") }, singleLine = true)
        OutlinedTextField(lon, { lon = it.take(12) }, Modifier.weight(1f), label = { Text("Longitude") }, singleLine = true)
    }
    TextButton(onClick = {
        if (!Node.hasLocation(ctx)) return@TextButton
        val lm = ctx.getSystemService(android.location.LocationManager::class.java)
        lm.getProviders(true).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }?.let {
            lat = "%.5f".format(java.util.Locale.ROOT, it.latitude); lon = "%.5f".format(java.util.Locale.ROOT, it.longitude)
        }
    }) { Text("Use this phone's position (stand at the mast)") }
    if ((s.txDbm) != 0 && s.heightDm > 0) Text(tr("Transmit power {0} dBm (from the radio's settings).", s.txDbm), style = MaterialTheme.typography.bodySmall)
    Row {
        TextButton(onClick = {
            val h = height.replace(',', '.').toDoubleOrNull() ?: 0.0
            val g = gain.replace(',', '.').toDoubleOrNull() ?: 0.0
            Node.send(Cmd.setSite((h * 10).toInt().coerceIn(0, 65535), (g * 2).toInt().coerceIn(-128, 127), owner.trim()))
            val la = lat.replace(',', '.').toDoubleOrNull(); val lo = lon.replace(',', '.').toDoubleOrNull()
            if (h > 0 && la != null && lo != null) {
                // A site's position is shared precisely: it is a mast, not a person.
                Node.send(Cmd.setSharing(3, (la * 1e7).toInt(), (lo * 1e7).toInt(), sharing?.telemetry ?: true, sharing?.moves ?: false, sharing?.carry ?: false))
                Node.send(Cmd.getSharing())
            }
            Node.send(Cmd.getSite()); Node.send(Cmd.announce())
        }) { Text("Save") }
        if (s.heightDm > 0) TextButton(onClick = { Node.send(Cmd.setSite(0, 0, "")); Node.send(Cmd.getSite()) }) { Text("Not a fixed radio") }
    }
}
