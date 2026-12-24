package dk.maarse.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.Text as RawText
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.runtime.MutableState
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.size
import dk.maarse.app.Node
import dk.maarse.app.tr
import dk.maarse.app.PersonOp
import dk.maarse.app.PersonState
import dk.maarse.app.shortAddr
import dk.maarse.app.hex

/** My contact card as a link (the same as the web client's), for a QR code or to paste; null until the key is known. */
internal fun contactCard(addr: String?, key: String?): String? {
    if (addr == null || key == null || key.length % 2 != 0) return null
    val bytes = key.chunked(2).map { it.toInt(16) }
    val abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    val out = StringBuilder()
    var acc = 0
    var n = 0
    for (b in bytes) {
        acc = (acc shl 8) or b
        n += 8
        while (n >= 5) { out.append(abc[(acc ushr (n - 5)) and 31]); n -= 5 }
        acc = acc and 0xff
    }
    if (n > 0) out.append(abc[(acc shl (5 - n)) and 31])
    return "maarse:contact?addr=$addr&key=$out"
}

/**
 * The address I give out (contact card, QR, sharing, copying): the account's address when there is an account,
 * otherwise this device's own. Reads both flows, so a page recomposes when the account appears or goes away.
 */
@Composable
internal fun shownAddress(): String? {
    val p by Node.person.collectAsState()
    val m by Node.me.collectAsState()
    return if (p?.state == PersonState.MEMBER) p?.person else m?.addr
}

/**
 * What the Profile and account page puts into the account layout (the parts that are not the account's own): the
 * top (`hero`, told whether the account is backed up), the groups You and Position (`body`), and a way to start
 * the account guide from the top when there is no account yet (`startAccount`).
 */
internal class ProfileSlots(
    val hero: @Composable (backedUp: Boolean) -> Unit,
    val body: @Composable () -> Unit,
    val startAccount: MutableState<Boolean>,
    val onFollowers: (() -> Unit)?,
)

/** My QR code: someone else scans it, or gets the link, to add me. */
@Composable
internal fun ContactCardDialog(link: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val bmp = remember(link) { qrBitmap(link) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("My QR code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                androidx.compose.foundation.Image(bmp.asImageBitmap(), "My QR code", Modifier.size(240.dp))
                Text("Let the other person scan this, or send them the link.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { copy(ctx, "My contact link", link); onDismiss() }) { Text("Copy link") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** A QR code as a bitmap (zxing), black on white so any camera reads it. */
internal fun qrBitmap(text: String, size: Int = 512): android.graphics.Bitmap {
    val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, size, size)
    val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.RGB_565)
    for (x in 0 until size) for (y in 0 until size) bmp.setPixel(x, y, if (m[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
    return bmp
}

/**
 * The link code in a scanned "maarse:link?addr=…&code=…" or a typed one: the new device's address (32 hex characters)
 * followed by its code (8). Anything else comes back as it is, so it does not pass as a code.
 */
private fun linkCode(s: String): String =
    Regex("[0-9a-f]{40}").find(s.lowercase().replace(Regex("&code=|\\s"), ""))?.value ?: s.trim().lowercase()

/** Puts a text on the clipboard under a label. */
internal fun copy(ctx: Context, label: String, text: String) {
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
}

/**
 * Linked devices: one account (person) for the phone, the PC and more. The
 * account's address is what friends write to; every device gets the messages.
 * On the Profile and account page the account part sits among the profile parts (`profile`).
 */
@Composable
/** `titled = false`: the screen already says "Your account" above this. */
internal fun AccountSection(titled: Boolean = true, profile: ProfileSlots? = null) {
    val ctx = LocalContext.current
    val p by Node.person.collectAsState()
    val me by Node.me.collectAsState()
    val err by Node.lastError.collectAsState()
    val state = p?.state
    when (state) {
        null -> Hint("Fetching…")
        PersonState.NONE -> NoAccount(titled, profile?.startAccount)
        PersonState.AWAITING, PersonState.RELINK -> {
            // The guide "Link this device" (mockup): the code to scan, the check words and the address, while waiting.
            PageIntro(if (state == PersonState.RELINK) "This device is no longer in the account." else "This device is waiting to be linked.")
            FullGuide {
                GuideScaffold(if (state == PersonState.RELINK) "Link again" else "Link this device", 0, 2, onBack = { Node.personSetup(PersonOp.CANCEL) },
                    primary = null, onPrimary = {}, onSkip = { Node.personSetup(PersonOp.CANCEL) }) {
                    GuideQuestion(null, if (state == PersonState.RELINK) "Link this device again" else "Link this device to your account",
                        tr(if (state == PersonState.RELINK) "It has asked your main device to link it again. If you removed it on purpose, press Skip." else "On your main device: You › Profile and account › Add a device. Scan this code."))
                    // The code the main device must send back (0 while asking to be linked again).
                    val code = "%08x".format(p?.version ?: 0L)
                    me?.addr?.let { a ->
                        val bmp = remember(a, code) { qrBitmap("maarse:link?addr=$a&code=$code") }
                        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            androidx.compose.foundation.Image(bmp.asImageBitmap(), tr("QR code to scan on the main device"), Modifier.size(220.dp).clip(Radius.card).background(androidx.compose.ui.graphics.Color.White).padding(8.dp))
                        }
                    }
                    Group {
                        ListRow("Check words", trailing = Trailing.Value(p?.words ?: "")); RowDivider()
                        ListRow("Copy the link code", trailing = Trailing.Value(shortAddr(me?.addr ?: "") + "…"), onClick = { copy(ctx, "Link code", (me?.addr ?: "") + code) })
                    }
                    GuideLive("", tr("Waiting for the main device …"))
                    GuideNote("The code is valid for 10 minutes. The main device shows the same check words when it has linked this device.")
                }
            }
        }
        PersonState.MEMBER -> Member(profile)
    }
    err?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
    Dialogs()
}

/**
 * The account page when there is no account: one row that opens the guides to create an account, link this device or
 * restore one.
 */
@Composable
private fun NoAccount(titled: Boolean, startFlag: MutableState<Boolean>? = null) {
    var restoring by remember { mutableStateOf(false) }
    val own = remember { mutableStateOf(false) }
    var start by (startFlag ?: own)
    var words by remember { mutableStateOf("") }
    if (titled) GroupTitle("Account")
    PageIntro("With an account, friends write to one address, and the message reaches all your devices (phone, PC …).")
    Group {
        NavRow("Get started with an account", Icons.Outlined.Person, last = true) { start = true }
    }
    // The guide: create, link this device, or restore; then the step of that choice.
    if (start) FullGuide {
        var step by remember { mutableStateOf(0) }
        var what by remember { mutableStateOf("create") }
        // "Creating your account": the guide stays up while the node makes the account; the page behind it changes
        // to the account when it is ready, which ends this guide by itself.
        var creating by remember { mutableStateOf(false) }
        // The error is cleared before each try, so the same error twice is still seen; after 30 seconds it counts as failed.
        var timedOut by remember { mutableStateOf(false) }
        val lastError by Node.lastError.collectAsState()
        val failed = creating && (timedOut || lastError != null)
        LaunchedEffect(creating) {
            timedOut = false
            if (creating) { kotlinx.coroutines.delay(30_000); timedOut = true }
        }
        BackHandler { if (creating) creating = false else if (step > 0) step = 0 else start = false }
        GuideScaffold("Get started with an account", if (creating) 1 else step, 2, onBack = { if (creating) creating = false else if (step > 0) step = 0 else start = false },
            primary = when { creating -> if (failed) "Try again" else "Cancel"; step == 0 -> "Continue"; what == "create" -> "Create my account"; else -> "Show the code" },
            onPrimary = {
                when {
                    creating -> creating = false
                    step == 0 && what == "restore" -> { start = false; restoring = true }
                    step == 0 -> step = 1
                    what == "create" -> { Node.lastError.value = null; Node.personSetup(PersonOp.CREATE); creating = true }
                    else -> { Node.personSetup(PersonOp.AWAIT_LINK); start = false }
                }
            }) {
            if (creating) {
                GuideQuestion(Scene.KEY, if (failed) "The account could not be made" else "Creating your account", if (failed) (lastError ?: tr("It took too long. Check the connection and try again.")) else "This takes a moment. Do not close Må:rse.")
                GuideChecks(listOf(
                    Triple(tr("Making your keys"), if (failed) "bad" else "run", ""),
                    Triple(tr("Setting up the account"), "wait", ""),
                    Triple(tr("Making your 24 words"), "wait", ""),
                ))
            } else if (step == 0) {
                GuideQuestion(Scene.PEOPLE, "Do you already have an account?", "Two accounts would mean two addresses, so link this device if you have one.")
                ChoiceCard(Icons.Outlined.Person, "No, create my account", "This device becomes the main device", what == "create") { what = "create" }
                ChoiceCard(Icons.Outlined.Link, "Yes, link this device", "The account is on your computer or another phone", what == "link") { what = "link" }
                ChoiceCard(Icons.Outlined.Key, "Restore an account", "From a backup file or 24 words", what == "restore") { what = "restore" }
            } else if (what == "create") {
                GuideQuestion(Scene.KEY, "Your account", "With an account, friends write to one address, and the message reaches all your devices. This device becomes the main device. MeshCore needs an account as well.")
            } else {
                GuideQuestion(Scene.PAIR, "Link this device to your account", "On your main device: You › Profile and account › Add a device. Then scan the code this device shows next.")
            }
        }
    }
    if (restoring) FullGuide {
        val ctx = LocalContext.current
        var step by remember { mutableStateOf(0) }
        var how by remember { mutableStateOf("file") }
        var file by remember { mutableStateOf<ByteArray?>(null) }
        var code by remember { mutableStateOf("") }
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) file = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
        }
        val pickWords = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } }.getOrNull()
                ?.let { words = it.trim().lowercase().split(Regex("\\s+")).joinToString(" ") }
        }
        val scanWords = rememberLauncherForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { r ->
            r.contents?.let { words = it.trim().lowercase().split(Regex("\\s+")).joinToString(" ") }
        }
        val fileOk = file != null && code.trim().split(Regex("\\s+")).size == 6
        val wordsOk = words.trim().split(Regex("\\s+")).size == 24
        GuideScaffold("Restore an account", step, 2, onBack = { if (step > 0) step = 0 else restoring = false },
            primary = if (step == 0) "Continue" else if (how == "file") "Restore from the file" else "Restore from the words",
            primaryEnabled = step == 0 || (if (how == "file") fileOk else wordsOk),
            onPrimary = {
                if (step == 0) step = 1
                else { if (how == "file") file?.let { Node.restoreBackup(it, code) } else Node.personSetup(PersonOp.RESTORE, words.trim().lowercase()); restoring = false }
            }) {
            if (step == 0) {
                GuideQuestion(Scene.KEY, "What do you have?", "The device you restore on becomes the main device.")
                ChoiceCard(Icons.Outlined.Description, "A backup file and its code", "The file and the 6-word code", how == "file") { how = "file" }
                ChoiceCard(Icons.Outlined.Key, "My 24 words", "Typed, from a file or as a QR code", how == "words") { how = "words" }
            } else if (how == "file") {
                GuideQuestion(null, "The backup file and its code")
                SecondaryButton(if (file == null) "Choose the file" else tr("File chosen ({0} bytes)", file?.size ?: 0), { pick.launch(arrayOf("*/*")) }, Modifier.padding(horizontal = 16.dp))
                GuideField(code, { code = it }, "The 6-word code")
            } else {
                GuideQuestion(null, "Your 24 words")
                GuideField(words, { words = it }, "The 24 words, separated by spaces")
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("Open words file", { pickWords.launch(arrayOf("text/*")) }, Modifier.weight(1f))
                    SecondaryButton("Scan QR", { scanWords.launch(com.journeyapps.barcodescanner.ScanOptions().setPrompt(tr("Scan the QR code of your 24 words")).setBeepEnabled(false).setOrientationLocked(false)) }, Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * The account page of a device that is in an account: requests to link again, the devices, backup, advanced actions
 * and leaving the account.
 */
@Composable
private fun Member(slots: ProfileSlots? = null) {
    val ctx = LocalContext.current
    val p by Node.person.collectAsState()
    val me by Node.me.collectAsState()
    val deviceNames by Node.deviceNames.collectAsState()
    val pp = p ?: return
    var adding by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<String?>(null) }
    var deviceSheet by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf(false) }
    val backupCode by Node.backupCode.collectAsState()
    val phrase by Node.phrase.collectAsState()
    var confirmed by remember(pp.person) { mutableStateOf(Node.prefs.backupDone(pp.person)) }
    LaunchedEffect(backupCode, phrase) { confirmed = Node.prefs.backupDone(pp.person) }

    // The top: the state of the backup is a pill (a tap starts the backup or opens it), not a banner.
    if (slots != null) { slots.hero(!(pp.master && !confirmed)); slots.body() }
    else {
        GroupTitle("Account address")
        Group { NavRow(if (copied) "Copied" else "Copy the account address", value = shortAddr(pp.person) + "…", last = true) { copy(ctx, "Account address", pp.person); copied = true } }
        PageNote(if (pp.master) "This is your main device." else "This is one of your other devices.")
    }
    val advanced = SettingsView.advanced

    val requests by Node.relinkRequests.collectAsState()
    if (pp.master) requests.forEach { (device, words) ->
        GroupTitle("A device asks to be linked again")
        Card2 {
            Text("A device asks to be linked to your account again. It was removed, or linked after your backup.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text((Node.ownDeviceName(device) ?: Node.nodes.value[device]?.name ?: shortAddr(device)) + " · " + tr("Check words:") + " " + words, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
            Text("Only say yes if you have it with you and it shows the same words. It may be a device you removed earlier.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { Node.linkDevice(device) }) { Text("Link it again") }
                TextButton(onClick = { Node.refuseLink(device) }) { Text("No") }
            }
        }
    }

    GroupTitle("Devices")
    Group {
        pp.devices.forEachIndexed { i, (d, revoked) ->
            val name = deviceNames[d] ?: if (d == me?.addr) tr("This phone") else Node.nodes.value[d]?.name?.let { "~$it" } ?: shortAddr(d)
            val heard = Node.nodes.value[d]?.lastHeard ?: 0L
            val sub = when {
                revoked -> tr("removed")
                d == me?.addr -> tr("This device")
                i == 0 -> tr("Main device")
                heard > 0 -> tr("Last used {0}", time(heard))
                else -> shortAddr(d)
            }
            ListRow(name, sub = sub, raw = true, leading = { Tile(Icons.Outlined.Devices, Category.ACCOUNT) }, onClick = { deviceSheet = d })
            RowDivider(60.dp)
        }
        if (pp.master) NavRow("Add a device", Icons.Outlined.Add, sub = tr("Scan its QR code or enter its address"), category = Category.ACCOUNT) { adding = !adding }
        NavRow("Sync now", Icons.Outlined.Sync, sub = tr("Fetch mail and copies from your other devices"), category = Category.ACCOUNT, last = true) { Node.personSetup(PersonOp.SYNC) }
    }
    deviceSheet?.let { d ->
        val idx = pp.devices.indexOfFirst { it.first == d }
        if (idx >= 0) DeviceSheet(
            name = deviceNames[d] ?: if (d == me?.addr) tr("This phone") else Node.nodes.value[d]?.name?.let { "~$it" } ?: shortAddr(d), device = d, main = idx == 0,
            self = d == me?.addr, revoked = pp.devices[idx].second, canRemove = pp.master && !pp.devices[idx].second && d != me?.addr, account = shortAddr(pp.person) + "…",
            onRemove = { removing = d; deviceSheet = null }, onDismiss = { deviceSheet = null },
        )
    }
    removing?.let { d ->
        ConfirmDialog(tr("Remove {0} from the account?", Node.ownDeviceName(d) ?: Node.nodes.value[d]?.name ?: shortAddr(d)),
            "Messages to the account will no longer reach it, and the account gets a new inbox key it does not know. Use this for a lost or stolen device.",
            "Remove", onConfirm = { Node.personSetup(PersonOp.REMOVE, d); removing = null }, onDismiss = { removing = null }, rawTitle = true)
    }
    if (adding && pp.master) FullGuide { AddDeviceGuide { adding = false } }
    if (pp.master) {
        GroupTitle("Security")
        Group {
            NavRow("Backup and restore", Icons.Outlined.Key, sub = tr("A file and a 6-word code"), category = Category.ACCOUNT, last = confirmed) { PageNav.open(MePage.BACKUP) }
            if (!confirmed) NavRow("I have a backup", Icons.Outlined.Check, category = Category.ACCOUNT, last = true) { Node.prefs.setBackupDone(pp.person); confirmed = true }
        }
    }
    if (!pp.master) {
        Hint("Devices are added on the master device.")
        Hint("The account backup is made on your main device. Only that device has the account key, so a lost or stolen device cannot take over your account.")
    }
    if (slots != null && advanced) {
        GroupTitle("Advanced")
        val followers = slots.onFollowers != null && Node.hostBase() != null
        Group {
            NavRow("Announce now", Icons.Outlined.Campaign, sub = tr("Tell others who you are right away"), category = Category.ACCOUNT, last = me?.addr == null && !followers) { Node.send(dk.maarse.app.Cmd.announce()) }
            me?.addr?.let { a -> NavRow("This device's own address", Icons.Outlined.Smartphone, sub = tr("{0} · only used technically. Do not give it out.", shortAddr(a) + "…"), category = Category.ACCOUNT, last = !followers) { copy(ctx, "Device address", a) } }
            if (followers) NavRow("Following this phone", Icons.Outlined.Devices, sub = tr("Phones and computers that follow this phone"), category = Category.ACCOUNT, last = true, onClick = slots.onFollowers!!)
        }
    }
    Group(Modifier.padding(top = 16.dp)) {
        ListRow("Remove this device from the account", titleColor = Palette.c.bad, trailing = Trailing.None, onClick = { leaving = true })
    }
    if (leaving) AlertDialog(danger = true, 
        onDismissRequest = { leaving = false },
        title = { Text("Remove this device?") },
        text = {
            Text(if (pp.master) "This is the master device. Without it you can only add devices again with the 24 words." else "Messages to the account will no longer reach this device. The device keeps its own address.")
        },
        confirmButton = { TextButton(onClick = { Node.personSetup(PersonOp.LEAVE); leaving = false }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { leaving = false }) { Text("Cancel") } },
    )
}

/** One device of the account: its role, its own address (copyable), when it was last used and, for the others, a way to remove it. */
@Composable
private fun DeviceSheet(
    name: String, device: String, main: Boolean, self: Boolean, revoked: Boolean, canRemove: Boolean, account: String,
    onRemove: () -> Unit, onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    val heard = Node.nodes.value[device]?.lastHeard ?: 0L
    var editName by remember { mutableStateOf(false) }
    val deviceNames by Node.deviceNames.collectAsState()
    Sheet(name, onDismiss, rawTitle = true) {
        Group {
            // Only the device itself can change its device name.
            if (self) {
                NavRow("Name of this device", value = deviceNames[device].orEmpty()) { editName = true }
                RowDivider()
            }
            ListRow("Role", trailing = Trailing.Value(tr(if (revoked) "removed" else if (main) "Main device" else "Follows the account")))
            RowDivider()
            ListRow("The device's own address", trailing = Trailing.Value(if (copied) tr("Copied") else shortAddr(device) + "…"), onClick = { copy(ctx, "Device address", device); copied = true })
            RowDivider()
            ListRow("Last used", trailing = Trailing.Value(if (self) tr("now") else if (heard > 0) time(heard) else tr("Not heard yet")))
        }
        PageNote(tr("The device address is only used technically between your devices. Do not give it out: others need your address ({0}).", account))
        if (canRemove) Group(Modifier.padding(top = 12.dp)) {
            ListRow("Remove from the account", titleColor = Palette.c.bad, trailing = Trailing.None, onClick = onRemove)
        }
    }
    val accountNames by Node.accountNames.collectAsState()
    if (editName) {
        // Until the account has a name this one would be what others see: ask for that name first.
        if ((accountNames?.version ?: 0) <= 0) NameQuestionSheet(force = true) { editName = false }
        else DeviceNameSheet(deviceNames[device].orEmpty()) { editName = false }
    }
}

/** The name only the owner sees, to tell the own devices apart. */
@Composable
private fun DeviceNameSheet(current: String, onDismiss: () -> Unit) {
    var draft by remember { mutableStateOf(current) }
    EditSheet("Name of this device", onDismiss) {
        ComposerField(draft, { draft = dk.maarse.app.AccountName.fit(it) }, Modifier.fillMaxWidth(), placeholder = tr("Name of this device"), maxLines = 1)
        if (draft.isBlank()) Text("Write a name.", style = Type.rowSub, color = Palette.c.bad)
        Text("Only you see this name. It helps you tell your devices apart.", style = Type.rowSub, color = Palette.c.textSub)
        PrimaryButton("Save", { Node.personSetup(PersonOp.DEVICE_NAME, draft.trim()); onDismiss() }, enabled = draft.isNotBlank() && draft.trim() != current)
    }
}

/** Backup and restore (Account › Backup and restore): everything that can be backed up, in one place. */
@Composable
internal fun BackupHubPage() {
    val p by Node.person.collectAsState()
    PageIntro("Everything that can be backed up, in one place. Each thing lives somewhere else, and from here you get to it.")
    ChainCard(listOf(Icons.Outlined.Description to tr("File"), Icons.Outlined.Key to tr("Code") + "\n" + tr("6 words"), Icons.Outlined.Person to tr("Your account")), Modifier.padding(top = 8.dp))
    GroupTitle("The account")
    Group {
        if (p?.state == PersonState.MEMBER && p?.master == true) NavRow("Backup", Icons.Outlined.Key, sub = tr("A file and a 6-word code"), last = true) { Node.personSetup(PersonOp.BACKUP) }
        else ListRow("Backup", sub = tr(if (p?.state == PersonState.MEMBER) "Made on your main device" else "Needs an account"), leading = { Tile(Icons.Outlined.Key) }, enabled = false, trailing = Trailing.None)
    }
    GroupTitle("Other")
    Group {
        NavRow("MeshCore identity", sub = tr("Shortcut · You › MeshCore"), shortcut = true) { PageNav.open(MePage.MESHCORE) }
        NavRow("Your Pages", sub = tr("Shortcut · Explore › Your Pages"), shortcut = true) { PageNav.open(MePage.SHARE_PAGES) }
        NavRow("Wardriving key", sub = tr("Shortcut · Tools › Wardriving"), shortcut = true) { PageNav.open(MePage.WARDRIVING) }
        NavRow("Sensor setup", sub = tr("Shortcut · You › Sensors"), shortcut = true, last = true) { PageNav.open(MePage.SENSORS) }
    }
}

/** The guide "Add a device" (mockup): scan the new device's code or type its link code, link, and the check words. */
@Composable
private fun AddDeviceGuide(onClose: () -> Unit) {
    var step by remember { mutableStateOf(0) }
    var addr by remember { mutableStateOf("") }
    val news by Node.linked.collectAsState()
    // The guide keeps the result itself and takes it off the node, so the "Device linked" dialog does not cover it
    // and closing that dialog cannot turn a successful link into the failure text.
    var linked by remember { mutableStateOf(Node.linked.value) }
    val err by Node.lastError.collectAsState()
    val ok = addr.length == 40 && addr.all { it in "0123456789abcdef" }
    /** Sends the link request for the link code (address and code) and shows the waiting step. */
    fun link(a: String) { Node.lastError.value = null; Node.linkDevice(a.take(32), a.drop(32).toLong(16)); step = 1 }
    val scan = rememberLauncherForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { r ->
        r.contents?.let { val s = linkCode(it); addr = s; if (s.length == 40 && s.all { c -> c in "0123456789abcdef" }) link(s) }
    }
    LaunchedEffect(news, err) {
        news?.let { linked = it; Node.linked.value = null }
        if (step == 1 && (linked != null || err != null)) step = 2
    }
    GuideScaffold("Add a device", step, 3, onBack = { if (step == 0) onClose() else step = 0 }, onClose = onClose,
        primary = when (step) { 0 -> "Link device"; 1 -> null; else -> if (linked != null) "Done" else "Try again" }, primaryEnabled = step != 0 || ok,
        onPrimary = { when (step) { 0 -> link(addr); 2 -> if (linked != null) onClose() else step = 0 } }) {
        when (step) {
            0 -> {
                GuideQuestion(Scene.PAIR, "Add a device", "On the new device: You › Profile and account › Link this device. Scan its QR code.")
                androidx.compose.foundation.layout.Box(Modifier.padding(horizontal = 16.dp)) {
                    PrimaryButton("Scan the code", { scan.launch(com.journeyapps.barcodescanner.ScanOptions().setPrompt(tr("Scan the new device's QR code")).setBeepEnabled(false).setOrientationLocked(false)) })
                }
                GuideField(addr, { addr = linkCode(it) }, tr("Or type the new device's link code"))
            }
            1 -> { GuideQuestion(null, "Linking"); GuideChecks(listOf(Triple(tr("Linking the device"), "run", ""))) }
            else -> linked?.let { l -> GuideResult(true, tr("Device {0} belongs to the account now", l.index), tr("Check words: {0}. The new device shows the same words.", l.words)) }
                ?: GuideResult(false, tr("The code does not match"), tr("It is wrong or has expired. Ask the new device for a new one."))
        }
    }
}

/**
 * Phones and computers that follow this host (clients.rs on the host). Each has its own key, so removing one shuts
 * out only that one.
 */
@Composable
fun FollowersSection() {
    if (Node.hostBase() == null) return
    var list by remember { mutableStateOf<List<Triple<String, String, Long>>?>(null) }
    var max by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var pairing by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var removing by remember { mutableStateOf<Triple<String, String, Long>?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    /** Fetches the followers and the allowed number from the host. */
    fun load() = Node.hostCall("GET", "/api/clients") { code, body ->
        main.post {
            if (code == 200) {
                val j = org.json.JSONObject(body)
                max = j.optInt("max")
                val a = j.getJSONArray("clients")
                list = (0 until a.length()).map { a.getJSONObject(it) }.map { Triple(it.getString("id"), it.getString("name"), it.getLong("last_seen")) }
                error = null
            } else { error = "Could not read the list"; list = list ?: emptyList() }
        }
    }
    LaunchedEffect(tick) { load() }
    // While a code is showing: look every few seconds, so the list updates when a device has used it.
    LaunchedEffect(pairing) {
        while (pairing != null) {
            kotlinx.coroutines.delay(3000)
            load()
            if (pairing != null && System.currentTimeMillis() / 1000 > pairing!!.second) pairing = null
        }
    }
    GroupTitle("Phones and computers that follow this phone")
    Group {
        val l = list
        when {
            l == null -> GroupRow("Fetching…", last = true) {}
            l.isEmpty() -> GroupRow("No phone or computer follows this phone yet", last = true) {}
            else -> l.forEachIndexed { i, c -> GroupRow(c.second, "Last used ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(c.third * 1000))}", last = i == l.lastIndex) { removing = c } }
        }
    }
    error?.let { Hint(it) }
    val p = pairing
    if (p != null) Card2(Modifier.padding(top = 8.dp)) {
        Text("On the new device choose Link to a computer and type this code:", style = MaterialTheme.typography.bodyMedium)
        Text(p.first.take(3) + " " + p.first.drop(3), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
        Text("Valid for two minutes, one use. If you do not know the device that asks, do nothing.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { pairing = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
    } else Button(
        onClick = {
            Node.hostCall("POST", "/api/clients/pair") { code, body ->
                main.post {
                    if (code == 200) { val j = org.json.JSONObject(body); pairing = j.getString("code") to j.getLong("expires") }
                    else error = "The host did not give a code"
                }
            }
        },
        enabled = (list?.size ?: 0) < max, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().heightIn(min = 52.dp),
    ) { Text("Add a phone or computer") }
    removing?.let { c ->
        AlertDialog(danger = true, 
            onDismissRequest = { removing = null },
            title = { Text("Remove ${c.second}?") },
            text = { Text("It is shut out at once. Your messages stay on your other devices. You can link it again later.") },
            confirmButton = { TextButton(onClick = {
                Node.hostCall("POST", "/api/clients/remove?id=" + java.net.URLEncoder.encode(c.first, "UTF-8")) { _, _ -> main.post { tick++ } }
                removing = null
            }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

/** The dialogs that appear over the account page: the new backup, the 24 words and a newly linked device. */
@Composable
private fun Dialogs() {
    val ctx = LocalContext.current
    val backup by Node.backupCode.collectAsState()
    var saved by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) Node.readBackup { b ->
            saved = if (b != null && runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(b) } }.isSuccess) "Saved." else "Could not save the file."
        }
    }
    backup?.let { code ->
        var step by remember { mutableStateOf(0) }
        var kept by remember { mutableStateOf(false) }
        /** Marks the backup as done and closes the backup guide. */
        fun finish() { Node.person.value?.let { Node.prefs.setBackupDone(it.person) }; Node.backupCode.value = null; saved = null }
        FullGuide {
            GuideScaffold("Backup", step, 2, onBack = { if (step > 0) step = 0 else { Node.backupCode.value = null; saved = null } },
                // Closing does not mark the backup as done.
                onClose = { Node.backupCode.value = null; saved = null }, primary = if (step == 0) "Continue" else "Done", primaryEnabled = step == 1 || kept,
                onPrimary = { if (step == 0) step = 1 else finish() }) {
                if (step == 0) {
                    GuideQuestion(Scene.KEY, "Your code", "Write the code down. It is shown only now.")
                    WordChips(code.split(" ", "-").filter { it.isNotBlank() })
                    SecondaryButton(if (saved == null) "Save the file" else "Save the file again", { save.launch("maarse-account.maarse") }, Modifier.padding(horizontal = 16.dp))
                    saved?.let { GuideLive(if (it == "Saved.") "ok" else "bad", tr(it)) }
                    PageNote("Keep the file somewhere safe: another device, a USB stick or the cloud. The file opens only with the code.")
                    Group { ToggleRow("I have saved the file and the code", null, kept, last = true) { kept = it } }
                } else GuideResult(true, tr("The backup is made"), tr("Whoever has the file and the code owns the account."))
            }
        }
    }
    val phrase by Node.phrase.collectAsState()
    val linked by Node.linked.collectAsState()
    phrase?.let { words ->
        var showQr by remember { mutableStateOf(false) }
        var savedWords by remember { mutableStateOf<String?>(null) }
        var step by remember { mutableStateOf(0) }
        val saveWords = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
            if (uri != null) savedWords = if (runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write((words + "\n").toByteArray()) } }.isSuccess)
                "Saved. Keep the file somewhere safe: anyone who has it owns the account." else "Could not save the file."
        }
        FullGuide {
            GuideScaffold("Your 24 words", step, 3, onBack = { if (step > 0) step-- },
                primary = when (step) { 0 -> "Show the words"; 1 -> "I have saved them"; else -> "Done" },
                onPrimary = { if (step < 2) step++ else { Node.person.value?.let { Node.prefs.setBackupDone(it.person) }; Node.phrase.value = null } }) {
                when (step) {
                    0 -> {
                        GuideQuestion(Scene.LOCK, "Only you may see them", "They are your account. With them you can make a new main device if this one is lost.")
                        Banner(BannerKind.WARN, Icons.Outlined.VisibilityOff, "Make sure nobody is looking.", "Anyone who has the words owns the account.", Modifier.padding(horizontal = 16.dp)) {}
                    }
                    1 -> {
                        GuideQuestion(null, "Your 24 words", "They are shown only now.")
                        if (showQr) androidx.compose.foundation.Image(qrBitmap(words).asImageBitmap(), "QR code of the 24 words", Modifier.padding(horizontal = 40.dp).fillMaxWidth().aspectRatio(1f))
                        else WordChips(words.split(" "), numbered = true)
                        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SecondaryButton(if (showQr) "Show words" else "Show as QR", { showQr = !showQr }, Modifier.weight(1f))
                            SecondaryButton("Save as file", { saveWords.launch("maarse-account-words.txt") }, Modifier.weight(1f))
                        }
                        savedWords?.let { PageNote(tr(it)) }
                    }
                    else -> GuideResult(true, tr("Saved"), tr("Keep the words somewhere safe, away from the phone."))
                }
            }
        }
    }
    linked?.let { l ->
        AlertDialog(icon = { Icon(Icons.Outlined.Link, null) },
            onDismissRequest = { Node.linked.value = null },
            title = { Text("Device linked") },
            text = { Text(tr("Device {0} ({1}) belongs to the account now.\n\nCheck words: {2}\n\nThe new device showed the same words while it waited. If they differ, remove the device.", l.index, shortAddr(l.device), l.words)) },
            confirmButton = { TextButton(onClick = { Node.linked.value = null }) { Text("OK") } },
        )
    }
}


/**
 * MeshCore on the account page: access check and identity, then public chat, channels, direct messages, scan and
 * repeater commands, each sent to the backbone as one request. With `setup` only the setup part is shown.
 */
@Composable
fun MeshCoreAccessSection(setup: Boolean = false) {
    val access by Node.meshcoreAccess.collectAsState()
    var address by remember { mutableStateOf(Node.prefs.meshcoreBackbone) }
    var message by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var directText by remember { mutableStateOf("") }
    var channelName by remember { mutableStateOf("") }
    var channelKey by remember { mutableStateOf("") }
    var channelText by remember { mutableStateOf("") }
    var section by remember { mutableStateOf("Public") }
    var repeaterKey by remember { mutableStateOf("") }
    var repeaterPassword by remember { mutableStateOf("") }
    var repeaterCommand by remember { mutableStateOf("") }
    if (setup) { McSetup(); return }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (setup || access.key == null) {
            OutlinedTextField(address, { address = it }, label = { Text("Server address (HTTPS)") }, singleLine = true)
            OutlinedButton(onClick = { Node.checkMeshcoreAccess(address.trim(), 0) }, enabled = !access.busy) { Text("Check access") }
        }
        if (access.text.isNotEmpty()) Text(access.text)
        val key = access.key
        if (key != null) {
            SelectionContainer { Text(tr("MeshCore public key: {0}", key), fontFamily = FontFamily.Monospace) }
            if (setup) {
                Hint("Open MeshCore from Chats to use your channels and radio.")
                return@Column
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (item in listOf("Public", "Channels", "Direct")) {
                    TextButton(onClick = { section = item }, enabled = section != item) { if (item == "Public") androidx.compose.material3.Text(item) else Text(item) }   // "Public" is a channel name: never translated
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (item in listOf("Nodes", "Repeater")) {
                    TextButton(onClick = { section = item }, enabled = section != item) { Text(item) }
                }
            }
            when (section) {
                "Public" -> {
                    androidx.compose.material3.Text(if (access.unread > 0) "Public (${access.unread} unread)" else "Public", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(onClick = { Node.checkMeshcoreAccess(address.trim(), 5) }, enabled = !access.busy) { Text("Refresh messages") }
                    OutlinedButton(onClick = { Node.checkMeshcoreAccess(address.trim(), 7, "public-read:${access.lastId}") },
                        enabled = access.unread > 0 && !access.busy) { Text("Mark read") }
                    for (entry in access.messages) Text(entry)
                    OutlinedTextField(message, { message = it }, label = { Text("Message to MeshCore Public") }, singleLine = true)
                    val bytes = message.trim().encodeToByteArray()
                    Button(onClick = { Node.checkMeshcoreAccess(address.trim(), 6, "public-send:${bytes.hex()}"); message = "" },
                        enabled = bytes.size in 1..90 && !access.busy) { Text("Send") }
                }
                "Channels" -> {
                    Text("Channels", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(channelName, { channelName = it }, label = { Text("Channel name") }, singleLine = true)
                    OutlinedTextField(channelKey, { channelKey = it }, label = { Text("Optional 32-digit hex key") }, singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                    val joinName = channelName.trim().lowercase().removePrefix("#")
                    val joinKey = channelKey.trim()
                    OutlinedButton(onClick = { Node.checkMeshcoreAccess(address.trim(), 13, "channel-join:$joinName:$joinKey"); channelKey = "" },
                        enabled = !access.busy && joinName.matches(Regex("[a-z0-9-]{1,24}")) && (joinKey.isEmpty() || joinKey.matches(Regex("[a-fA-F0-9]{32}")))) { Text("Join channel") }
                    OutlinedButton(onClick = { Node.checkMeshcoreAccess(address.trim(), 12) }, enabled = !access.busy) { Text("Refresh channels") }
                    for (channel in access.channels) OutlinedButton(onClick = {
                        Node.checkMeshcoreAccess(address.trim(), 15, "channel-history:$channel")
                    }, enabled = !access.busy) { Text("#$channel") }
                    access.channel?.let { channel ->
                        Text("#${channel.contact}")
                        OutlinedButton(onClick = { Node.checkMeshcoreAccess(address.trim(), 14, "channel-leave:${channel.contact}") },
                            enabled = !access.busy) { Text("Leave channel") }
                        if (channel.unread > 0) OutlinedButton(onClick = {
                            Node.checkMeshcoreAccess(address.trim(), 17, "channel-read:${channel.contact}:${channel.lastId}")
                        }, enabled = !access.busy) { Text("Mark ${channel.unread} read") }
                        for (entry in channel.messages) Text(entry)
                        OutlinedTextField(channelText, { channelText = it }, label = { Text("Channel message") }, singleLine = true)
                        val channelBytes = channelText.trim().encodeToByteArray()
                        Button(onClick = {
                            Node.checkMeshcoreAccess(address.trim(), 16, "channel-send:${channel.contact}:${channelBytes.hex()}")
                            channelText = ""
                        }, enabled = channelBytes.size in 1..90 && !access.busy) { Text("Send channel message") }
                    }
                }
                "Direct" -> {
                    Text("Direct messages", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(contact, { contact = it }, label = { Text("Contact public key") }, singleLine = true)
                    val keyText = contact.trim().lowercase()
                    OutlinedButton(onClick = { Node.checkMeshcoreAccess(address.trim(), 9, "direct-history:$keyText") },
                        enabled = keyText.matches(Regex("[0-9a-f]{64}")) && !access.busy) { Text("Open conversation") }
                    OutlinedButton(onClick = { Node.checkMeshcoreAccess(address.trim(), 8) }, enabled = !access.busy) { Text("Find conversations") }
                    for (item in access.contacts) OutlinedButton(onClick = {
                        contact = item
                        Node.checkMeshcoreAccess(address.trim(), 9, "direct-history:$item")
                    }, enabled = !access.busy) { Text(item.take(12)) }
                    access.direct?.let { direct ->
                        Text(direct.contact.take(12))
                        OutlinedButton(onClick = { Node.checkMeshcoreAccess(address.trim(), 9, "direct-history:${direct.contact}") },
                            enabled = !access.busy) { Text("Refresh conversation") }
                        if (direct.unread > 0) OutlinedButton(onClick = {
                            Node.checkMeshcoreAccess(address.trim(), 11, "direct-read:${direct.contact}:${direct.lastId}")
                        }, enabled = !access.busy) { Text("Mark ${direct.unread} read") }
                        for (entry in direct.messages) Text(entry)
                        OutlinedTextField(directText, { directText = it }, label = { Text("Direct message") }, singleLine = true)
                        val directBytes = directText.trim().encodeToByteArray()
                        Button(onClick = {
                            Node.checkMeshcoreAccess(address.trim(), 10, "direct-send:${direct.contact}:${directBytes.hex()}")
                            directText = ""
                        }, enabled = directBytes.size in 1..60 && !access.busy) { Text("Send direct message") }
                    }
                }
                "Nodes" -> {
                    for ((operation, label) in listOf(2 to "Announce", 3 to "Scan nearby nodes", 4 to "Fetch scan results")) {
                        OutlinedButton(onClick = { Node.checkMeshcoreAccess(address.trim(), operation) }, enabled = !access.busy) { Text(label) }
                    }
                    for (result in access.results) Text(result)
                }
                "Repeater" -> {
                    val target = repeaterKey.ifEmpty { access.repeaterKey }.trim().lowercase()
                    val validTarget = target.matches(Regex("[0-9a-f]{64}")) && !access.busy
                    OutlinedTextField(repeaterKey.ifEmpty { access.repeaterKey }, { repeaterKey = it }, label = { Text("Repeater public key") }, singleLine = true)
                    OutlinedTextField(repeaterPassword, { repeaterPassword = it }, label = { Text("Repeater password") }, singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                    val passwordBytes = repeaterPassword.encodeToByteArray()
                    OutlinedButton(onClick = {
                        Node.checkMeshcoreAccess(address.trim(), 18, "repeater-login:$target:${passwordBytes.hex()}")
                        repeaterPassword = ""
                    }, enabled = validTarget && passwordBytes.size in 1..60) { Text("Log in to repeater") }
                    OutlinedTextField(repeaterCommand, { repeaterCommand = it }, label = { Text("Repeater command, e.g. get name") }, singleLine = true)
                    val commandBytes = repeaterCommand.trim().encodeToByteArray()
                    OutlinedButton(onClick = { Node.checkMeshcoreAccess(address.trim(), 19, "repeater-command:$target:${commandBytes.hex()}") },
                        enabled = validTarget && commandBytes.size in 1..60) { Text("Run command") }
                    OutlinedButton(onClick = { Node.checkMeshcoreAccess(address.trim(), 20, "repeater-status:$target") }, enabled = validTarget) { Text("Fetch response") }
                    if (access.repeaterStatus.isNotEmpty()) SelectionContainer { Text(access.repeaterStatus) }
                }
            }
        } else if (access.allowed) Button(onClick = { Node.checkMeshcoreAccess(address.trim(), 1) }, enabled = !access.busy) {
            Text("Create MeshCore identity")
        }
    }
}


/** MeshCore setup: where the backbone is, whether this account may use it, and the MeshCore identity. */
@Composable
private fun McSetup() {
    val ctx = LocalContext.current
    val access by Node.meshcoreAccess.collectAsState()
    var address by remember { mutableStateOf(Node.prefs.meshcoreBackbone) }
    var copied by remember { mutableStateOf(false) }
    McGroupTitle("Access")
    Card2 {
        val field = @Composable { OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text("Server address (HTTPS)") }, singleLine = true) }
        if (SettingsView.advanced) field() else Fold2("Details") { field() }
        OutlinedButton(onClick = { Node.checkMeshcoreAccess(address.trim(), 0) }, enabled = !access.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Check access") }
        if (access.text.isNotEmpty()) Text(access.text, style = MaterialTheme.typography.bodySmall)
    }
    val key = access.key
    if (key != null) {
        McGroupTitle("Identity")
        Card2 {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("MeshCore public key", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(key.take(8) + "…" + key.takeLast(4), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(onClick = { copy(ctx, "MeshCore public key", key); copied = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (copied) "Copied" else "Copy") }
            }
        }
        Hint("Your MeshCore chats and channels are in Chats.")
    } else if (access.allowed) {
        McGroupTitle("Identity")
        Card2 {
            Text("This account has no MeshCore identity yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { Node.checkMeshcoreAccess(address.trim(), 1) }, enabled = !access.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Create MeshCore identity") }
        }
    }
    if (access.allowed) McImport(address.trim(), key != null, access.busy)
}

/** Moving from a MeshCore radio: paste its private key, or pick the file from "Export Config". */
@Composable
private fun McImport(address: String, replaces: Boolean, busy: Boolean) {
    val ctx = LocalContext.current
    var key by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf("") }
    val offer = { export: String -> if (replaces) pending = export else Node.importMeshcoreIdentity(address, export) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                val bytes = ByteArray((1 shl 20) + 1)
                var length = 0
                while (length < bytes.size) {
                    val read = input.read(bytes, length, bytes.size - length)
                    if (read < 0) break
                    length += read
                }
                if (length < bytes.size) String(bytes, 0, length) else null
            }
        }.getOrNull()
        if (text == null) problem = "The file could not be read, or it is larger than 1 MB." else { problem = ""; offer(text) }
    }
    McGroupTitle("Import from MeshCore", "keep your MeshCore address")
    Card2 {
        Text("In the MeshCore app, export the private key or the whole configuration with the private key. Afterwards, switch the old radio off or give it a new key: two nodes must not share one.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = { pick.launch("*/*") }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Choose export file") }
        OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), label = { Text("Or paste the private key") }, singleLine = true,
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
        Button(onClick = { offer(key.trim()); key = "" }, enabled = !busy && key.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Import") }
        if (problem.isNotEmpty()) Text(problem, style = MaterialTheme.typography.bodySmall)
    }
    pending?.let { export ->
        AlertDialog(onDismissRequest = { pending = null },
            title = { Text("Replace your MeshCore identity?") },
            text = { Text("Your MeshCore address changes to the imported one. The current key is kept as a backup on the server.") },
            confirmButton = { TextButton(onClick = { pending = null; Node.importMeshcoreIdentity(address, export) }) { Text("Replace") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } })
    }
}

/** A guide that covers the whole screen, over whatever page opened it. */
@Composable
internal fun FullGuide(content: @Composable () -> Unit) {
    AppWindow({}, androidx.compose.ui.window.DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false), fullScreen = true) { content() }
}

/** Words of a code or a recovery phrase as chips, three to a row, with numbers when [numbered]. */
@Composable
internal fun WordChips(words: List<String>, numbered: Boolean = false) {
    val p = Palette.c
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        words.chunked(3).forEachIndexed { r, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEachIndexed { c, w ->
                    Row(Modifier.weight(1f).clip(Radius.field).background(p.surface).padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (numbered) RawText("${r * 3 + c + 1}", style = Type.rowSub, color = p.textMute)
                        RawText(w, style = Type.rowTitle.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold), color = p.text, maxLines = 1)
                    }
                }
                repeat(3 - row.size) { androidx.compose.foundation.layout.Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
