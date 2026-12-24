package dk.maarse.app.ui

import androidx.activity.compose.BackHandler
import dk.maarse.app.Areas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text as RawText
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.maarse.app.Mentions
import dk.maarse.app.tr
import dk.maarse.app.Node
import dk.maarse.app.hex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/*
 * MeshCore in the main look (redesign C): chats and nodes use the same rows, bubbles and buttons as Må:rse.
 * MeshCore is only a marker: a violet tag (NetworkTag), a violet section title and a violet unread badge (see Kit.kt, Mc).
 */

/** Where the MeshCore pages are: the open conversation or node, the filter and the repeater login and scan state. */
object McNav {
    var open by mutableStateOf<Node.McConversation?>(null)
    var node by mutableStateOf<String?>(null)
    var nodeMode by mutableStateOf(false)
    var filter by mutableStateOf("all")
    var loggedIn by mutableStateOf<String?>(null)
    var loggedAt by mutableStateOf("")
    var loginKind by mutableStateOf(0)   // 0 waiting for the answer, 1 administrator, 2 guest, 3 not accepted
    var loginNote by mutableStateOf("")
    val log = mutableStateListOf<Pair<Boolean, String>>()   // (typed by us, text)
    var lastStatus by mutableStateOf("")
    var scanAskedAt by mutableStateOf(0L)
    var advertNote by mutableStateOf("")
}

/** Builds the backbone command for a verb on one conversation; the Public channel has its own command names. */
private fun payload(c: Node.McConversation, verb: String, argument: String = ""): String = when {
    c.kind == "public" -> if (argument.isEmpty()) "public-history" else "public-$verb:$argument"
    else -> {
        val stem = if (c.kind == "channel") "channel" else "direct"
        if (argument.isEmpty()) "$stem-$verb:${c.id}" else "$stem-$verb:${c.id}:$argument"
    }
}

/** The conversation name used for areas: "public" for the public chat, else "channel-<id>". */
private fun scopeKey(c: Node.McConversation) = if (c.kind == "public") "public" else "channel-${c.id}"

/** The command that asks for the message history of a conversation. */
private fun historyPayload(c: Node.McConversation) = if (c.kind == "public") "public-history" else payload(c, "history")

private val zone: ZoneId get() = ZoneId.systemDefault()

/** Today: the time. Yesterday: the word. Within a week: the weekday. Older: the date. */
private fun listTime(seconds: Long): String {
    if (seconds <= 0) return ""
    val moment = Instant.ofEpochSecond(seconds).atZone(zone)
    val days = ChronoUnit.DAYS.between(moment.toLocalDate(), LocalDate.now(zone))
    return when {
        days <= 0 -> "%02d:%02d".format(moment.hour, moment.minute)
        days == 1L -> tr("Yesterday")
        days < 7 -> moment.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
        else -> java.text.SimpleDateFormat("d MMM", Locale.getDefault()).format(java.util.Date(seconds * 1000))
    }
}

/** The clock time of a Unix time as hours and minutes, empty without a time. */
private fun clock(seconds: Long): String {
    if (seconds <= 0) return ""
    val moment = Instant.ofEpochSecond(seconds).atZone(zone)
    return "%02d:%02d".format(moment.hour, moment.minute)
}

/** The day heading of a message: today, yesterday or the date, with the year when it is over 300 days old. */
private fun dayName(seconds: Long): String {
    val date = Instant.ofEpochSecond(seconds).atZone(zone).toLocalDate()
    val days = ChronoUnit.DAYS.between(date, LocalDate.now(zone))
    return when {
        days <= 0 -> tr("Today")
        days == 1L -> "Yesterday"
        else -> java.text.SimpleDateFormat(if (days > 300) "d MMMM yyyy" else "d MMMM", Locale.getDefault()).format(java.util.Date(seconds * 1000))
    }
}

/** How long ago a node was heard, in words. */
private fun ago(seen: Long): String {
    if (seen <= 0) return "not heard yet"
    val s = (System.currentTimeMillis() / 1000 - seen).coerceAtLeast(0)
    return when {
        s < 90 -> "just now"
        s < 5400 -> "${(s + 30) / 60} min ago"
        s < 129600 -> "${s / 3600} h ago"
        else -> "${s / 86400} d ago"
    }
}

/** The SNR of a heard node as text with its sign. */
private fun snrText(n: Node.McNode) = "SNR ${if (n.snr > 0) "+" else ""}${Math.round(n.snr)}"
/** A number of hops in words. */
private fun hops(n: Int) = plural(n, "hop")
private val mcTypes = listOf("Node", "Contact", "Repeater", "Room", "Sensor")

/** The icon of a node type: repeater, room, sensor or chat. */
private fun nodeIcon(type: Int): ImageVector = when (type) {
    2 -> Icons.Default.Router
    3 -> Icons.Default.Home
    4 -> Icons.Default.Sensors
    else -> Icons.AutoMirrored.Filled.Chat
}

/** A MeshCore channel avatar: a violet disc with "#". */
@Composable
private fun ChannelDisc(size: Int = 50) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(Mc.container), contentAlignment = Alignment.Center) {
        Text("#", color = Mc.color, fontWeight = FontWeight.SemiBold, fontSize = (size * 0.42).sp)
    }
}

/** A MeshCore repeater, room or sensor: a rounded square with its icon (people use the round avatars). */
@Composable
private fun NodeIcon(type: Int, size: Int = 46) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
        Icon(nodeIcon(type), null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size((size / 2).dp))
    }
}

/** The picture of a node: an icon for repeaters, rooms and sensors, a round avatar for the others. */
@Composable
private fun NodeAvatar(n: Node.McNode, size: Int = 46) {
    val name = mcName(n.name, n.key, n.type)
    if (n.type in 2..4) NodeIcon(n.type, size) else Avatar(if (n.name.isEmpty()) "?" else name, n.key, size.dp)
}

private val muted: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

/** "Channel", "Contact", "Repeater", "Room" or "Sensor": what a MeshCore chat is with. */
private fun kindLabel(c: Node.McConversation, mc: Node.MeshCoreAccess): String = when (c.kind) {
    "public", "channel" -> "Channel"
    else -> mcTypes.getOrElse(mc.nodes.firstOrNull { it.key == c.id }?.type ?: 1) { "Contact" }
}

// ------------------------------------------------------------------ Chats list (a section of the Chats place)

/** One MeshCore conversation row: avatar, title with area, kind tag, time, last message and a violet unread badge. */
@Composable
fun McChatRow(c: Node.McConversation, mc: Node.MeshCoreAccess, onClick: () -> Unit) {
    val kind = kindLabel(c, mc)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (c.kind == "direct") {
            val node = mc.nodes.firstOrNull { it.key == c.id }
            if (node != null && node.type in 2..4) NodeIcon(node.type, 50) else Avatar(if (c.title.endsWith("…")) "?" else c.title, c.id, 50.dp)
        } else ChannelDisc()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val area = if (c.kind == "direct") "" else mc.scopes[scopeKey(c)].orEmpty()
                    RawText(if (area.isEmpty()) c.title else c.title + " · " + areaTitle(area), Modifier.weight(1f, fill = false), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    NetworkTag(kind)
                }
                Text(listTime(c.time), maxLines = 1, style = MaterialTheme.typography.labelSmall, color = if (c.unread > 0) Mc.color else muted)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (c.last.isEmpty()) Text("No messages yet", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                else RawText((if (c.mine) "You: " else "") + c.last, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (c.unread > 0) CountBadge(c.unread, meshcore = true)
            }
        }
    }
}

/** A quiet text button showing the path hash size and any region scope; it opens the sending settings. */
@Composable
fun McSendingRow() {
    val mc by Node.meshcoreAccess.collectAsState()
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }, Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp)) {
        Text(tr("Sending settings · {0} byte path hash", mc.radio.hashSize) + (if (mc.radio.scope.isEmpty()) "" else " · ${mc.radio.scope.split(",").joinToString(" ") { "#$it" }}"),
            color = Mc.color, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (open) McSendingSettings(mc.radio) { open = false }
}

/** The sheet "Sending (MeshCore)": edits the path hash size and the default area and saves them with set-radio. */
@Composable
fun McSendingSettings(radio: Node.McRadio, onDone: () -> Unit) {
    var size by remember { mutableStateOf(radio.hashSize) }
    var region by remember { mutableStateOf(radio.scope) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var hashSheet by remember { mutableStateOf(false) }
    // Mockup: the sheet "Sending (MeshCore)": a Path hash row (its own sheet), the default area, a note and Save.
    Sheet("Sending (MeshCore)", onDone) {
        Group { NavRow("Path hash", value = plural(size, "byte"), last = true) { hashSheet = true } }
        OutlinedTextField(region, { region = it.replace(" ", "").replace("#", "") }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), singleLine = true,
            label = { Text("Default area for new channels and adverts", maxLines = 1) }, placeholder = { Text("e.g. dk,dk-nordjylland") })
        PageNote("2 or 3 bytes need repeaters that support it.")
        if (SettingsView.advanced) PageNote("A region scope makes only repeaters with that region pass your messages on. With several regions, each message is sent once per region.")
        if (error.isNotEmpty()) GuideLive(if (error == "Saving…") "" else "bad", tr(error))
        PrimaryButton("Save", {
            if (region.isNotEmpty() && (region.split(",").size > 8 || !region.split(",").all { Regex("[A-Za-z0-9-]{1,24}").matches(it) })) {
                error = "Up to 8 regions, separated by commas. A region uses letters, digits and -, up to 24 characters."
            } else {
                error = "Saving…"
                scope.launch {
                    val answer = Node.mcCall("set-radio:$size:${region.toByteArray().hex()}")
                    if (answer?.radio?.hashSize == size && answer.radio.scope == region) { Node.mcAsk("overview"); onDone() }
                    else error = "Not saved. The internet server did not accept it: it probably needs updating to the newest version."
                }
            }
        }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    }
    if (hashSheet) Sheet("Path hash", { hashSheet = false }) {
        ChoiceList((1..3).map { it.toString() to plural(it, "byte") }, size.toString()) { size = it.toInt(); hashSheet = false }
    }
}

/** New MeshCore chat: a channel name or a node's public key. `onDone(true)` when a chat was started or a channel joined. */
@Composable
fun NewMeshCoreChat(onDone: (opened: Boolean) -> Unit) {
    var channel by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { onDone(false) },
        title = { Text("New MeshCore chat") },
        text = {
            Column(Modifier /* the dialog scrolls */, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(channel, { channel = it.lowercase().removePrefix("#") }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Join a channel, e.g. hike", maxLines = 1) })
                OutlinedTextField(key, { key = it.trim().lowercase() }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("or a node's public key (64 characters)", maxLines = 1) })
                Text("You can also start a chat from Nodes, where you see who is nearby.", style = MaterialTheme.typography.bodySmall, color = muted)
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when {
                    Regex("[a-z0-9-]{1,24}").matches(channel) -> { Node.mcAsk("channel-join:$channel"); Node.mcAsk("overview"); onDone(true) }
                    Regex("[0-9a-f]{64}").matches(key) -> { McNav.open = Node.McConversation("direct", key, key.take(8) + "…", "", false, 0, 0); onDone(true) }
                    else -> error = "Enter a channel name (a-z, 0-9, -) or a 64-character public key."
                }
            }) { Text("Continue") }
        },
        dismissButton = { TextButton(onClick = { onDone(false) }) { Text("Cancel") } },
    )
}

// ------------------------------------------------------------------ Conversation

/**
 * How far my own message got: "Delivered" or "Sent" in a direct chat, else how many repeaters heard it. Empty for
 * others' messages.
 */
private fun deliveryState(c: Node.McConversation, m: Node.McMessage): String {
    if (!m.mine) return ""
    return when {
        c.kind == "direct" -> if (m.delivered) "Delivered" else "Sent"
        m.repeats > 0 -> "Heard by " + plural(m.repeats, "repeater") +
            (if (m.snr != 0.0) " · best SNR ${if (m.snr > 0) "+" else ""}${Math.round(m.snr)}" else "")
        m.repeats == 0 -> "Sent · not heard by a repeater yet"
        else -> "Sent"
    }
}

/** A MeshCore conversation: top bar, messages and composer. Same bubbles as a Må:rse chat. */
@Composable
fun McChatScreen(c: Node.McConversation, onBack: () -> Unit) {
    val mc by Node.meshcoreAccess.collectAsState()
    // Keep the list and this conversation fresh while it is open.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(c) {
        // Opened from inside the app: the notification for it goes too.
        dk.maarse.app.Notify.cancel(ctx, "mc:${c.kind}:${c.id}")
        while (true) {
            Node.mcAsk("overview")
            Node.mcAsk(historyPayload(c))
            delay(6_000)
        }
    }
    BackHandler(onBack = onBack)
    val allItems = when (c.kind) {
        "public" -> mc.items
        "channel" -> mc.channel?.takeIf { it.contact == c.id }?.items.orEmpty()
        else -> mc.direct?.takeIf { it.contact == c.id }?.items.orEmpty()
    }
    // Area chip, labels and filter, in channels only. My own messages stay visible under every filter.
    val hasArea = c.kind != "direct"
    val areaNow = if (hasArea) mc.scopes[scopeKey(c)].orEmpty() else ""
    val areaOptions = if (hasArea) Areas.filterOptions(allItems.filter { !it.mine }.map { it.scope }) else emptyList()
    val prefKey = "mc:" + c.kind + ":" + c.id
    var filterRaw by remember(prefKey) { mutableStateOf(Node.prefs.areaFilter(prefKey)) }
    val areaFilter: String? = when (filterRaw) { null -> null; "-" -> ""; else -> filterRaw }.takeIf { it == null || it in areaOptions }
    val items = if (areaFilter == null) allItems else allItems.filter { it.mine || it.scope == areaFilter }
    var areaOpen by remember { mutableStateOf(false) }
    val areaScope = rememberCoroutineScope()
    val lastId = when (c.kind) {
        "public" -> mc.lastId
        "channel" -> mc.channel?.takeIf { it.contact == c.id }?.lastId ?: 0
        else -> mc.direct?.takeIf { it.contact == c.id }?.lastId ?: 0
    }
    LaunchedEffect(c, lastId) { if (lastId > 0) { Node.mcAsk(payload(c, "read", lastId.toString())); Node.mcAsk("overview") } }
    val node = if (c.kind == "direct") mc.nodes.firstOrNull { it.key == c.id } else null
    val max = if (c.kind == "direct") 60 else 90
    // Kept when the phone is turned or unfolded, and apart for every conversation.
    var text by androidx.compose.runtime.saveable.rememberSaveable(c.kind, c.id) { mutableStateOf("") }
    var shown by remember { mutableStateOf<Int?>(null) }
    val state = rememberLazyListState()
    LaunchedEffect(items.size) { if (items.isNotEmpty()) state.scrollToItem(items.size) }
    val lastOwn = items.indexOfLast { it.mine }
    val p = Palette.c
    var menuOpen by remember { mutableStateOf(false) }
    var filterOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(p.bg)) {
        ChatTopBar(
            onBack = onBack,
            avatar = {
                if (c.kind == "direct") {
                    if (node != null && node.type in 2..4) NodeIcon(node.type, 40) else Avatar(if (c.title.endsWith("…")) "?" else c.title, c.id, 40.dp)
                } else ConvTile(Icons.Outlined.Tag, 40.dp)
            },
            title = c.title, meshcore = true,
            sub = tr(when (c.kind) { "public" -> "Public channel"; "channel" -> "Channel"; else -> "Direct message" }) +
                (node?.let { " · ${tr(hops(it.hops))} · ${snrText(it)}" } ?: "") + (if (hasArea) " · " + areaTitle(areaNow) else ""),
        ) {
            if (node != null) IconButton(onClick = { Node.mcAsk("favorite:${node.key}:${if (node.favorite) 0 else 1}"); Node.mcAsk("nodes") }, Modifier.size(48.dp)) {
                Icon(if (node.favorite) Icons.Default.Star else Icons.Default.StarBorder, tr(if (node.favorite) "Remove from favourites" else "Add to favourites"),
                    tint = if (node.favorite) Mc.color else muted)
            }
            if (hasArea) BarIcon(Icons.Default.MoreVert, "More", { menuOpen = true })
        }
        if (menuOpen) Sheet(c.title, { menuOpen = false }, rawTitle = true) {
            ListRow("Who gets your messages", sub = areaTitle(areaNow), leading = { Tile(Icons.Outlined.Public) }) { menuOpen = false; areaOpen = true }
            if (areaOptions.isNotEmpty()) ListRow("Show messages from", sub = when (areaFilter) { null -> tr("All areas"); "" -> tr("No area"); else -> areaTitle(areaFilter) },
                leading = { Tile(Icons.Outlined.FilterList) }) { menuOpen = false; filterOpen = true }
        }
        if (filterOpen) Sheet("Show messages from", { filterOpen = false }) {
            /** One choice in the message filter; choosing it stores the filter and closes the sheet. */
            @Composable fun option(v: String?, label: String) = ListRow(label, raw = true, trailing = Trailing.Radio(areaFilter == v)) {
                filterRaw = when (v) { null -> null; "" -> "-"; else -> v }
                Node.prefs.setAreaFilter(prefKey, filterRaw)
                filterOpen = false
            }
            option(null, tr("All areas"))
            for (o in areaOptions) option(o, if (o.isEmpty()) tr("No area") else areaTitle(o))
            Text("Your own messages are always shown.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Type.rowSub, color = p.textSub)
        }
        if (areaOpen) AreaSheet(areaNow, meshcore = true, onDismiss = { areaOpen = false }, onPick = { area ->
            areaOpen = false
            areaScope.launch { Node.mcCall("set-scope:${scopeKey(c)}:${area.toByteArray().hex()}"); Node.mcAsk("overview") }
        })
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
            if (items.isEmpty()) item { EmptyScene(Scene.CHATS, "No messages yet", "Say hello. MeshCore messages are short: up to 90 characters in a channel.") }
            items(items.size) { i ->
                val m = items[i]
                val newDay = i == 0 || dayName(items[i - 1].ts) != dayName(m.ts)
                Column(Modifier.fillMaxWidth()) {
                    if (newDay && m.ts > 0) DayPill(tr(dayName(m.ts)))
                    McBubble(c, m, open = shown == i, lastOwn = i == lastOwn, onTap = { shown = if (shown == i) null else i },
                        onMention = { sender ->
                            val h = Mentions.handle(sender)
                            if (!text.contains(h)) text = (if (text.isEmpty() || text.endsWith(" ")) text else "$text ") + h
                        })
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            ComposerField(text, { if (it.toByteArray().size <= max) text = it }, Modifier.weight(1f), placeholder = "Message", counter = "${text.toByteArray().size}/$max", maxLines = 3)
            SendCircle(Icons.AutoMirrored.Filled.Send, "Send", text.isNotBlank()) {
                Node.mcAsk(payload(c, "send", text.trim().toByteArray().hex())); Node.mcAsk(historyPayload(c)); Node.mcAsk("overview")
                text = ""
            }
        }
    }
}

/** What a tap on a MeshCore message shows under it: how it travelled. */
@Composable
private fun McDetails(c: Node.McConversation, m: Node.McMessage) {
    val access by Node.meshcoreAccess.collectAsState()
    // The heard nodes give the repeaters their names.
    LaunchedEffect(m.id) { if (access.nodes.isEmpty()) Node.mcAsk("nodes") }
    /** The name of the repeater behind a path hash, marked when unknown or when several nodes match. */
    fun name(hash: String): String {
        val found = access.nodes.filter { it.key.startsWith(hash) && it.type >= 2 }
        if (found.isEmpty()) return tr("unknown") + " ($hash)"
        val n = mcName(found[0].name, found[0].key, found[0].type)
        return if (found.size == 1) n else tr("maybe") + " " + n
    }
    val rows = mutableListOf<Pair<String, String>>()
    if (!m.mine && m.route.isNotEmpty()) {
        val flood = m.route == "flood"
        rows += "Arrived" to tr(if (flood) "flooded through the network" else "along a known route")
        if (flood) {
            rows += "Route" to if (m.path.isEmpty()) tr("direct") else m.path.joinToString(" › ") { name(it) }
            rows += "Hops" to "${m.path.size}"
        }
        rows += "Signal" to "SNR ${Math.round(m.snr)} dB"
    }
    if (m.mine && m.repeaters.isNotEmpty()) rows += "Repeated by" to m.repeaters.joinToString(", ") { name(it) }
    for ((k, v) in rows) DetailLine(k, v)
    if (rows.isEmpty()) Text("No route details for this message.", style = MaterialTheme.typography.labelSmall, color = muted)
}

/** One MeshCore message in the same bubble as a Må:rse message. The sender of a channel message sits above the text. */
@Composable
private fun McBubble(c: Node.McConversation, m: Node.McMessage, open: Boolean, lastOwn: Boolean, onTap: () -> Unit, onMention: (String) -> Unit) {
    // In a channel the radio writes "Name: text": show the name as a label, the text without it.
    val sender = if (!m.mine && c.kind != "direct") Mentions.mcSender(m.text) else null
    val body = if (sender != null) m.text.removePrefix("$sender: ") else m.text
    val compact = sender == null && body.length <= 22 && '\n' !in body
    val delivered = m.mine && (m.delivered || m.repeats > 0)
    val meta: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!m.mine) AreaLabel(m.scope)
            RawText(clock(m.ts), maxLines = 1, style = MaterialTheme.typography.labelSmall, color = bubbleMuted(m.mine))
            if (m.mine) Icon(if (delivered) Icons.Filled.DoneAll else Icons.Filled.Done, if (delivered) "Delivered" else "Sent", Modifier.size(15.dp),
                tint = if (delivered) Palette.c.onAccent else bubbleMuted(true))
        }
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start) {
        BubbleFrame(m.mine, onClick = onTap) {
            if (sender != null) RawText(sender, style = MaterialTheme.typography.labelMedium, color = senderColor(sender), fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { onMention(sender) }.padding(vertical = 2.dp))
            val color = bubbleText(m.mine)
            val link = if (m.mine) Palette.c.onAccent else Palette.c.accent
            if (compact) Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) { MessageText(body, color, linkColor = link); meta() }
            else { MessageText(body, color, linkColor = link); Box(Modifier.align(Alignment.End)) { meta() } }
        }
        if (m.mine && (open || lastOwn)) Text(deliveryState(c, m), Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall,
            color = if (delivered) Palette.c.ok else muted)
        if (open) Column(Modifier.padding(horizontal = 4.dp, vertical = 2.dp).widthIn(max = 300.dp).clip(Radius.field).background(Palette.c.surface2).padding(horizontal = 10.dp, vertical = 6.dp)) {
            McDetails(c, m)
        }
    }
}

// ------------------------------------------------------------------ Nodes tab

/** The Må:rse | MeshCore switch of the node list; a choice sets [McNav.nodeMode]. */
@Composable
fun McNodeChips() {
    val link by Node.mcLink.collectAsState()
    McChips(link, !McNav.nodeMode, { McNav.nodeMode = false }, McNav.nodeMode, { McNav.nodeMode = true }, "MeshCore")
}

/** Shared switch: MeshCore is disabled while it cannot be reached, with the reason below. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McChips(link: Node.McLink, marseOn: Boolean, onMarse: () -> Unit, mcOn: Boolean, onMeshcore: () -> Unit, label: String) {
    val ready = link.state == 2
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = marseOn, onClick = onMarse, label = { Text("Må:rse", maxLines = 1) })
            FilterChip(selected = mcOn && ready, onClick = { if (ready) onMeshcore() }, enabled = ready, label = { Text(label, maxLines = 1) })
        }
        if (!ready && link.state != 0) Text(
            if (link.state == 1) "Connecting to MeshCore…" else "MeshCore is not available. ${link.note} Trying again…",
            Modifier.padding(horizontal = 16.dp, vertical = 2.dp), style = MaterialTheme.typography.bodySmall, color = if (link.state == 1) muted else MaterialTheme.colorScheme.error,
        )
    }
}

private val NODE_FILTERS = listOf("all" to "All", "fav" to "Favourites", "2" to "Repeaters", "1" to "Contacts", "3" to "Rooms", "4" to "Sensors")

/** The MeshCore node list with advert and scan buttons and filters; shows the page of a chosen node instead. */
@Composable
fun MeshCoreNodes(onChat: () -> Unit = {}) {
    val mc by Node.meshcoreAccess.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            Node.mcAsk("nodes")
            val s = Node.meshcoreAccess.value.scan
            val recent = McNav.scanAskedAt > 0 && System.currentTimeMillis() - McNav.scanAskedAt < 25_000
            delay(if (s.waiting || s.active || recent) 2_000 else 15_000)
        }
    }
    val detail = McNav.node?.let { key -> mc.nodes.firstOrNull { it.key == key } }
    if (detail != null) { McNodeScreen(detail, mc, onChat); return }
    val shown = mc.nodes.filter { n ->
        when (McNav.filter) { "all" -> true; "fav" -> n.favorite; else -> n.type.toString() == McNav.filter }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Heard by your MeshCore radio", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 2)
            var advertMenu by remember { mutableStateOf(false) }
            OutlinedButton(onClick = { advertMenu = true }, shape = RoundedCornerShape(18.dp), contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Advert", maxLines = 1) }
            if (advertMenu) AlertDialog(
                onDismissRequest = { advertMenu = false },
                title = { Text("Send an advert") },
                text = { Text("An advert tells other nodes that you exist. A zero-hop advert is heard only by nodes in direct radio range. A flood advert is passed on by repeaters, so far more nodes hear it, but it uses more airtime.") },
                confirmButton = {
                    Column(horizontalAlignment = Alignment.End) {
                        TextButton(onClick = { advertMenu = false; Node.mcAsk("announce-flood"); McNav.advertNote = "Flood advert sent. Repeaters pass it on." }) { Text("Flood advert") }
                        TextButton(onClick = { advertMenu = false; Node.mcAsk("announce"); McNav.advertNote = "Zero-hop advert sent. Nodes in direct range hear it." }) { Text("Zero-hop advert") }
                    }
                },
                dismissButton = { TextButton(onClick = { advertMenu = false }) { Text("Cancel") } },
            )
            OutlinedButton(
                onClick = { McNav.scanAskedAt = System.currentTimeMillis(); Node.mcAsk("scan"); Node.mcAsk("nodes") },
                enabled = !mc.scan.waiting && !mc.scan.active, shape = RoundedCornerShape(18.dp), contentPadding = PaddingValues(horizontal = 14.dp),
            ) { Text("Scan now", maxLines = 1) }
        }
        if (McNav.advertNote.isNotEmpty()) Text(McNav.advertNote, Modifier.padding(horizontal = 16.dp, vertical = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        ScanStatus(mc)
        ChipRow(NODE_FILTERS.map { it.second }, NODE_FILTERS.first { it.first == McNav.filter }.second, { label -> McNav.filter = NODE_FILTERS.first { it.second == label }.first })
        if (shown.isEmpty()) Text(if (mc.nodes.isEmpty()) "No nodes heard yet. Choose Scan now, or wait for adverts." else "Nothing in this filter.",
            Modifier.padding(24.dp), color = muted)
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
            val favourites = shown.filter { it.favorite }
            if (favourites.isNotEmpty()) item { SectionLabel("Favourites", meshcore = true) }
            items(favourites, key = { "f" + it.key }) { McNodeRow(it) }
            val others = shown.filter { !it.favorite }
            if (others.isNotEmpty()) item { SectionLabel(tr("Heard nearby · {0}", others.size), meshcore = true) }
            items(others, key = { it.key }) { McNodeRow(it) }
        }
    }
}

/** What the scan is doing, and what it has found so far. */
@Composable
private fun ScanStatus(mc: Node.MeshCoreAccess) {
    val asked = McNav.scanAskedAt
    val sinceAsk = System.currentTimeMillis() - asked
    val scan = mc.scan
    val answered = mc.nodes.filter { it.hops == 0 && it.seen >= asked / 1000 - 2 }.sortedByDescending { it.seen }
    val total = maxOf(scan.found, answered.size)
    val text: String
    val running: Boolean
    when {
        scan.active -> { text = "Scanning for nearby MeshCore nodes… $total found so far"; running = true }
        scan.waiting -> { text = "Waiting for the radio to start the scan…"; running = true }
        asked > 0 && sinceAsk < 8_000 -> { text = "Asking the radio to scan…"; running = true }
        asked > 0 && sinceAsk < 30_000 && total == 0 -> {
            text = "Scan finished: no node answered. Nodes more than one hop away are found by their adverts instead."; running = false
        }
        asked > 0 && sinceAsk < 30_000 -> { text = "Scan complete: " + plural(total, "node") + " answered"; running = false }
        else -> return
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = if (running) Mc.color else MaterialTheme.colorScheme.primary)
        if (running) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Mc.color, trackColor = Mc.container)
        if (answered.isNotEmpty()) Text(
            answered.take(4).joinToString(" · ") { mcName(it.name, it.key, it.type) } + if (answered.size > 4) " · +${answered.size - 4} more" else "",
            style = MaterialTheme.typography.labelSmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** One node in the list: avatar, name, type, hops, age, signal and the favourite star. */
@Composable
private fun McNodeRow(n: Node.McNode) {
    val name = mcName(n.name, n.key, n.type)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { McNav.node = n.key }.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NodeAvatar(n)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            RawText(name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${mcTypes.getOrElse(n.type) { "Node" }} · ${hops(n.hops)} · ${ago(n.seen)}", style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (n.seen > 0) SignalBars(Math.round(n.snr).toInt())
        IconButton(onClick = { Node.mcAsk("favorite:${n.key}:${if (n.favorite) 0 else 1}"); Node.mcAsk("nodes") }) {
            Icon(if (n.favorite) Icons.Default.Star else Icons.Default.StarBorder, tr(if (n.favorite) "Remove from favourites" else "Add to favourites"),
                tint = if (n.favorite) Mc.color else muted)
        }
    }
}

// ------------------------------------------------------------------ One node

/**
 * The page of one MeshCore node: its facts and a button to send a message or log in; shows the repeater view when
 * logged in.
 */
@Composable
private fun McNodeScreen(n: Node.McNode, mc: Node.MeshCoreAccess, onChat: () -> Unit) {
    val name = mcName(n.name, n.key, n.type)
    val loggedIn = McNav.loggedIn == n.key
    BackHandler { if (loggedIn) McNav.loggedIn = null else McNav.node = null }
    if (loggedIn) { LoggedIn(n, name, mc); return }
    var sheet by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf(false) }
    val admin = n.type in 2..4   // repeaters, rooms and sensors are logged in to
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { McNav.node = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text("Node", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            IconButton(onClick = { Node.mcAsk("favorite:${n.key}:${if (n.favorite) 0 else 1}"); Node.mcAsk("nodes") }) {
                Icon(if (n.favorite) Icons.Default.Star else Icons.Default.StarBorder, tr(if (n.favorite) "Remove from favourites" else "Add to favourites"),
                    tint = if (n.favorite) Mc.color else muted)
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NodeAvatar(n, 72)
                RawText(name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    NetworkTag("MeshCore " + mcTypes.getOrElse(n.type) { "Node" }.lowercase())
                    Text("${n.key.take(4)}…${n.key.takeLast(4)}", style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, color = muted)
                }
            }
            val facts = listOf(
                "Last heard" to ago(n.seen), "Hops" to n.hops.toString(),
                "SNR / RSSI" to if (n.seen > 0) "${if (n.snr > 0) "+" else ""}${Math.round(n.snr)} dB / ${Math.round(n.rssi)}" else "-",
                "Times heard" to n.count.toString(),
            )
            for (pair in facts.chunked(2)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((label, value) in pair) Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) { Text(label, style = MaterialTheme.typography.labelMedium, color = muted, maxLines = 1); Text(value, fontWeight = FontWeight.SemiBold, maxLines = 1) }
            }
            if (admin) {
                // The access this device had at the last login (RepeaterAccess); the password itself is never saved.
                dk.maarse.app.RepeaterAccess.records.collectAsState().value
                val access = dk.maarse.app.RepeaterAccess.state(dk.maarse.app.RepeaterAccess.mcKey(n.key))
                val (words, dot) = accessWords(access, mc = true)
                StatusHero(words, dot)
                Text("Administration needs the repeater's own password. Log in to see its status and run commands.", style = MaterialTheme.typography.bodySmall, color = muted)
                if (access != dk.maarse.app.RepeaterAccess.State.UNKNOWN) DestructiveButton(tr("Remove from My repeaters"), { forget = true }, Modifier.padding(horizontal = 0.dp))
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Button(
                onClick = {
                    if (admin) sheet = true else {
                        McNav.node = null
                        McNav.open = Node.McConversation("direct", n.key, name, "", false, 0, 0)
                        McNav.nodeMode = false
                        onChat()   // show the Chats place, where the conversation is
                    }
                }, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(24.dp),
            ) { Text(if (admin) "Log in" else "Send message", fontWeight = FontWeight.SemiBold) }
        }
    }
    if (sheet) LoginSheet(n, name) { sheet = false }
    if (forget) ConfirmDialog(
        tr("Remove {0} from My repeaters?", name), tr("Only this device forgets it. The repeater keeps its settings and its passwords. It comes back the next time you log in as administrator."),
        tr("Remove"), rawTitle = true,
        onConfirm = {
            forget = false
            val key = dk.maarse.app.RepeaterAccess.mcKey(n.key)
            val old = dk.maarse.app.RepeaterAccess.record(key)
            dk.maarse.app.RepeaterAccess.forget(key)
            if (old != null) UndoBar.show("Removed from My repeaters") { dk.maarse.app.RepeaterAccess.restore(key, old) }
        },
        onDismiss = { forget = false },
    )
}

/** The sheet that logs in to a repeater with its password, which is not saved. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoginSheet(n: Node.McNode, name: String, onDone: () -> Unit) {
    var password by remember { mutableStateOf("") }
    BareSheet(onDone) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NodeAvatar(n, 40)
                Column(Modifier.weight(1f)) {
                    RawText(tr("Log in to {0}", name), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Sent to the repeater over the radio", style = MaterialTheme.typography.bodySmall, color = muted)
                }
            }
            OutlinedTextField(
                password, { password = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Repeater password") },
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Text("Nothing is sent before you log in. The password is not saved: you type it each time, and it is only used for this session.", style = MaterialTheme.typography.bodySmall, color = muted)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onDone, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Cancel") }
                Button(
                    onClick = {
                        val bytes = password.toByteArray()
                        if (bytes.isNotEmpty() && bytes.size <= 60) {
                            McNav.log.clear(); McNav.lastStatus = ""; McNav.loginKind = 0; McNav.loginNote = ""
                            McNav.loggedIn = n.key
                            McNav.loggedAt = java.time.LocalTime.now().let { "%02d:%02d".format(it.hour, it.minute) }
                            Node.mcAsk("repeater-login:${n.key}:${bytes.hex()}")
                            Node.mcAsk("repeater-status:${n.key}")
                            password = ""
                            onDone()
                        }
                    }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = password.isNotEmpty(),
                ) { Text("Log in") }
            }
        }
    }
}

/** After the login: wait for the repeater's answer, then show the admin screen (or why it did not work). */
@Composable
private fun LoggedIn(n: Node.McNode, name: String, mc: Node.MeshCoreAccess) {
    val status = if (mc.repeaterKey == n.key) mc.repeaterStatus else ""
    LaunchedEffect(status) {
        if (McNav.loginKind == 0 && status.isNotBlank() && !status.startsWith("Waiting for repeater login") && status != "Request queued.") {
            when {
                status.startsWith("Administrator login accepted") -> McNav.loginKind = 1
                status.startsWith("Guest login accepted") -> McNav.loginKind = 2
                else -> { McNav.loginKind = 3; McNav.loginNote = status }
            }
            // Remembered for My repeaters (You › Network › Repeaters): administrator, guest or refused.
            dk.maarse.app.RepeaterAccess.onMcLogin(n.key, McNav.loginKind)
        }
    }
    LaunchedEffect(n.key, McNav.loginKind) { while (McNav.loginKind == 0) { Node.mcAsk("repeater-status:${n.key}"); delay(1_500) } }
    when (McNav.loginKind) {
        1, 2 -> RepeaterAdminScreen(n, name, mc, admin = McNav.loginKind == 1, onLogout = { McNav.loggedIn = null; McNav.loginKind = 0 })
        3 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            RawText(tr("Could not log in to {0}", name), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(McNav.loginNote, color = muted)
            Button(onClick = { McNav.loggedIn = null; McNav.loginKind = 0 }, Modifier.heightIn(min = 48.dp)) { Text("Try again") }
        }
        else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            RawText(tr("Logging in to {0}…", name), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text("The password is sent over the radio. This takes a few seconds.", color = muted)
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Mc.color, trackColor = Mc.container)
        }
    }
}
