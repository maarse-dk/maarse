package dk.maarse.app.ui

import dk.maarse.app.event
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.foundation.background
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Badge
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text as RawText
import androidx.compose.material3.TextButton
import dk.maarse.app.Areas
import dk.maarse.app.ChatMarks
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PushPin
import dk.maarse.app.Cmd
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Share
import androidx.compose.foundation.gestures.transformable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.outlined.Timeline
import dk.maarse.app.RadioRec
import dk.maarse.app.Images
import android.graphics.BitmapFactory
import dk.maarse.app.Voice
import dk.maarse.app.VoicePlayer
import dk.maarse.app.VoiceRecorder
import dk.maarse.app.Conn
import dk.maarse.app.Msg
import dk.maarse.app.Mentions
import dk.maarse.app.Node
import dk.maarse.app.tr
import dk.maarse.app.NodeEntry
import dk.maarse.app.Sensors
import dk.maarse.app.shortAddr
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------------------------------------------------------------------------------------------------
// Chats: only conversations (Må:rse and MeshCore, newest first), one slim top bar with Search and +, and at most one
// banner above the list (alarm, then not connected, then nothing). Filters and people live in Search.
// ---------------------------------------------------------------------------------------------------

/** The filters of Chats › Search. */
enum class ChatFilter(val title: String) { ALL("All"), UNREAD("Unread"), DIRECT("Direct"), CHANNELS("Channels") }

/**
 * Whether a conversation passes a filter. [conv] is "dm:…", "ch:…" or, for MeshCore, "mc:<kind>:<id>" (kind
 * "direct", "channel" or "public"). Pure, so it is unit-tested.
 */
internal fun passes(conv: String, unread: Int, f: ChatFilter): Boolean {
    val direct = conv.startsWith("dm:") || conv.startsWith("mc:direct:")
    return when (f) {
        ChatFilter.ALL -> true
        ChatFilter.UNREAD -> unread > 0
        ChatFilter.DIRECT -> direct
        ChatFilter.CHANNELS -> !direct
    }
}

/** One conversation in a list: Må:rse ([msg], from the node's history) or MeshCore ([mc]). [time] in ms. */
internal class ChatItem(val key: String, val title: String, val time: Long, val unread: Int, val msg: Msg? = null, val mc: Node.McConversation? = null)

/** Every conversation, newest first. */
@Composable
internal fun chatItems(): List<ChatItem> {
    val version by Node.msgVersion.collectAsState()
    val channels by Node.channels.collectAsState()
    val unread by Node.unread.collectAsState()
    Node.nicknames.collectAsState().value
    Node.person.collectAsState().value
    val mc by Node.meshcoreAccess.collectAsState()
    val link by Node.mcLink.collectAsState()
    val mcReady = link.state == 2 && mc.allowed && mc.key != null
    val last = remember(version) { Node.db.lastPerConv() }
    val marse = last.map { ChatItem(it.conv, friendlyName(Node.convTitle(it.conv)), it.ts, unread[it.conv] ?: 0, msg = it) } +
        channels.keys.map { "ch:$it" }.filter { c -> last.none { it.conv == c } }.map { ChatItem(it, friendlyName(Node.convTitle(it)), 0, unread[it] ?: 0) }
    val meshcore = if (mcReady || (mc.cached && mc.key != null)) mc.conversations.map { ChatItem("mc:${it.kind}:${it.id}", it.title, it.time * 1000, it.unread, mc = it) } else emptyList()
    ChatMarks.version.collectAsState().value
    // Pinned chats first (the last one pinned on top), then the rest, newest first.
    return (marse + meshcore).sortedWith(compareBy<ChatItem> { ChatMarks.pinIndex(it.key) ?: Int.MAX_VALUE }.thenByDescending { it.time })
}

/** Today: the time. Yesterday: the word. Within a week: the weekday. Older: the date. */
private fun chatTime(ms: Long): String {
    if (ms <= 0) return ""
    val d = java.util.Calendar.getInstance().apply { timeInMillis = ms }
    val now = java.util.Calendar.getInstance()
    /** A number that grows by one per day within a year, for telling how many days apart two dates are. */
    fun dayNo(c: java.util.Calendar) = c.get(java.util.Calendar.YEAR) * 400 + c.get(java.util.Calendar.DAY_OF_YEAR)
    val days = dayNo(now) - dayNo(d)
    return when {
        days <= 0 -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
        days == 1 -> tr("Yesterday")
        days < 7 -> SimpleDateFormat("EEE", Locale.getDefault()).format(Date(ms))
        else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(ms))
    }
}

/** The picture of a conversation: a person round, a channel or group as a tile with its icon. */
@Composable
internal fun ConvAvatar(item: ChatItem, size: androidx.compose.ui.unit.Dp = 52.dp) {
    val mcc = item.mc
    when {
        mcc != null && mcc.kind != "direct" -> ConvTile(Icons.Outlined.Tag, size)
        mcc != null -> Avatar(if (mcc.title.endsWith("…")) "?" else mcc.title, mcc.id, size)
        item.key.startsWith("ch:") -> ConvTile(if (Node.isGroup(item.key.substringAfter(":"))) Icons.Outlined.Groups else Icons.Outlined.Tag, size)
        else -> Avatar(avatarTitle(item.title), item.key.substringAfter(":"), size)
    }
}

/** The last line of a conversation, as the list shows it. */
@Composable
private fun previewOf(item: ChatItem): String {
    val mcc = item.mc
    if (mcc != null) return if (mcc.last.isEmpty()) tr("No messages yet") else (if (mcc.mine) tr("You") + ": " else "") + mcc.last
    val m = item.msg ?: return tr("No messages yet")
    val c = item.key
    val channel = c.startsWith("ch:")
    // In the chat of the own account every message was written by you, on another device.
    val own = c == "dm:" + Node.person.value?.person
    return if (!channel && dk.maarse.app.GameText.isGame(m.text)) gameEventLine(m.text, m.mine || own, item.title)
    else (if (m.mine) "" else if (channel) Node.label(m.from) + ": " else "") + dk.maarse.app.PrivateGroups.display(dk.maarse.app.GameText.display(fileLabelShown(m.text)))
}

/** Attachment labels are stored in English when the message is made; they are shown in the person's language. */
private fun fileLabelShown(text: String): String = when {
    // A voice message from the web client arrives as a file name with a type: say what it is.
    Regex("""^\S+\.c2 \(\d+ KB, audio/x-codec2\)""").containsMatchIn(text) -> tr("Voice message")
    Regex("""^Voice message, [\d.]+ s \(\d+ bytes\)$""").matches(text) -> tr("Voice message")
    text.startsWith("Voice message") -> tr("Voice message") + text.removePrefix("Voice message")
    // The end text of Are you OK? is sent in the sender's language: show the English one in ours.
    text == "Are you OK? has ended. I am fine. No more check-ins." -> tr(text)
    text == "Photo" -> tr("Photo")
    dk.maarse.app.GameText.isUnreadable(text) -> tr("This message could not be read")
    else -> text
}

/** One conversation row: picture, name (with the MeshCore tag and, for a neighbour, signal bars), time, last line, unread. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatListRow(item: ChatItem, query: String = "", onOpen: () -> Unit, onLong: (() -> Unit)? = null) {
    val p = Palette.c
    val meshcore = item.mc != null
    val channel = item.key.startsWith("ch:")
    val area = if (channel) Node.channelArea(item.key) else ""
    ChatMarks.version.collectAsState().value
    val pinned = ChatMarks.isPinned(item.key)
    val muted = ChatMarks.isMuted(item.key)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 76.dp).combinedClickable(onClick = onOpen, onLongClick = onLong).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ConvAvatar(item)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RawText(highlight(if (area.isEmpty()) item.title else item.title + " · " + areaTitle(area), query), Modifier.weight(1f, fill = false),
                        style = Type.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (meshcore) TagPill("MeshCore", TagKind.MESHCORE)
                    if (item.key.startsWith("dm:")) snrOf(item.key.substringAfter(":"))?.let { SignalBars(it, Modifier.semantics { contentDescription = tr("Heard directly") }) }
                    if (muted) Icon(Icons.Outlined.NotificationsOff, tr("Muted"), Modifier.size(15.dp), tint = p.textMute)
                    if (pinned) Icon(Icons.Outlined.PushPin, tr("Pinned"), Modifier.size(15.dp), tint = p.textMute)
                }
                Text(chatTime(item.time), maxLines = 1, style = Type.rowSub.copy(fontSize = 12.5.sp),
                    color = when { item.unread > 0 && meshcore -> p.meshcore; item.unread > 0 -> p.accent; else -> p.textSub })
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item.msg?.takeIf { it.mine }?.let { DeliveryIcon(it.status, channel) }
                RawText(previewOf(item), Modifier.weight(1f), style = Type.rowSub.copy(fontSize = 14.sp), color = p.textSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (item.unread > 0) CountBadge(item.unread, meshcore = meshcore)
            }
        }
    }
}

/**
 * The one banner of Chats: a sensor alarm first, then a loud alert that is not dismissed, else the question about the
 * account's name or the connection banner.
 */
@Composable
private fun ChatsBanner(onAlerts: () -> Unit, onSensor: (String) -> Unit, onConnect: () -> Unit) {
    val alerts by Node.alerts.collectAsState()
    val dismissed by Node.dismissed.collectAsState()
    val sensors by Sensors.list.collectAsState()
    val alarms = sensors.orEmpty().filter { it.alarm != null }
    val live = alerts.filter { Node.alertLoud(it) && it.key !in dismissed }.reversed()
    val more = alarms.size + live.size - 1
    val moreText = if (more > 0) " · " + tr("{0} more", more) else ""
    when {
        alarms.isNotEmpty() -> {
            val s = alarms.first()
            SlimBanner(BannerKind.ALARM, AlarmIcon, s.title + ": " + (s.alarm ?: ""), time(s.alarmT.takeIf { it > 0 }?.let { if (it < 10_000_000_000L) it * 1000 else it } ?: System.currentTimeMillis()) + moreText,
                action = tr("Acknowledge"), onAction = { Sensors.dismiss(s.node) }) { onSensor(s.node) }
        }
        live.isNotEmpty() -> {
            val a = live.first()
            SlimBanner(BannerKind.ALARM, AlarmIcon, tr(dk.maarse.app.Names.ALERT_EVENTS.getOrElse(a.event) { "Alert" }), a.text.ifEmpty { tr("Official warning") } + moreText,
                action = tr("Hide"), onAction = { Node.dismissAlert(a) }, onClick = onAlerts)
        }
        else -> {
            val names by Node.accountNames.collectAsState()
            val person by Node.person.collectAsState()
            val conn by Node.conn.collectAsState()
            val later by Node.nameLater.collectAsState()
            var asking by remember { mutableStateOf(false) }
            val q = dk.maarse.app.AccountName.question(names, person?.state, conn.mode, person?.devices?.firstOrNull()?.first)
            if (q != null && !later && conn.state == Conn.State.ONLINE) {
                SlimBanner(BannerKind.INFO, Icons.Outlined.Person, tr("What should others call you?"), tr(questionText(q)),
                    action = tr("Later"), onAction = { Node.nameLater.value = true }) { asking = true }
            } else ConnectionBanner(onConnect)
            if (asking) NameQuestionSheet { asking = false }
        }
    }
}

/**
 * The Chats root screen: top bar, banner, the list of conversations and the long press options; while MeshCore access
 * is ready it asks for the MeshCore overview every 15 s.
 */
@Composable
fun ChatsScreen(reselected: Int, onOpen: (String) -> Unit, onSearch: () -> Unit, onNew: () -> Unit, onAlerts: () -> Unit, onSensor: (String) -> Unit, onConnect: () -> Unit) {
    val items = chatItems()
    val mc by Node.meshcoreAccess.collectAsState()
    val link by Node.mcLink.collectAsState()
    val ready = link.state == 2 && mc.allowed && mc.key != null
    // The MeshCore list is refreshed while the Chats place is on screen.
    LaunchedEffect(ready) { if (ready) while (true) { Node.mcAsk("overview"); delay(15_000) } }
    val list = rememberLazyListState()
    LaunchedEffect(reselected) { if (reselected > 0) list.animateScrollToItem(0) }
    val collapsed by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 24 } }
    var options by remember { mutableStateOf<ChatItem?>(null) }
    Column(Modifier.fillMaxSize()) {
        RootTopBar("Chats", collapsed) {
            BarIcon(Icons.Outlined.Search, "Search chats and people", onSearch)
            BarIcon(Icons.Outlined.Add, "New chat", onNew)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "banner") { ChatsBanner(onAlerts, onSensor, onConnect) }
            if (items.isEmpty()) item(key = "empty") {
                EmptyScene(Scene.CHATS, "No conversations yet", "Write to someone nearby, or join a channel.", button = "Start a chat", onButton = onNew)
            }
            items(items.size, key = { items[it].key }) { i ->
                val it = items[i]
                ChatListRow(it, onOpen = { if (it.mc != null) McNav.open = it.mc else onOpen(it.key) }, onLong = if (it.mc == null) ({ options = it }) else null)
                if (i < items.lastIndex) RowDivider(82.dp)
            }
        }
    }
    options?.let { ChatOptionsSheet(it, onDismiss = { options = null }) }
}

/** Long press on a chat: pin it, mute it for 8 hours, mark it as read, or delete it (with a confirm). */
@Composable
private fun ChatOptionsSheet(item: ChatItem, onDismiss: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Sheet(item.title, onDismiss, rawTitle = true) {
        ChatMarks.version.collectAsState().value
        val pinned = ChatMarks.isPinned(item.key)
        val muted = ChatMarks.isMuted(item.key)
        Group {
            ListRow(if (pinned) "Unpin from the top" else "Pin to the top", leading = { Tile(Icons.Outlined.PushPin) }, trailing = Trailing.None) { ChatMarks.togglePin(item.key); onDismiss() }
            RowDivider(60.dp)
            ListRow(if (muted) "Turn sound back on" else "Mute for 8 hours", leading = { Tile(if (muted) Icons.Outlined.Notifications else Icons.Outlined.NotificationsOff) }, sub = if (muted) null else tr("Quiets the phone. The radio's own beep may still sound. Alarms always get through."), trailing = Trailing.None) {
                ChatMarks.toggleMute(item.key)
                UndoBar.show(if (ChatMarks.isMuted(item.key)) "Muted for 8 hours" else "Sound is back on")
                onDismiss()
            }
            RowDivider(60.dp)
            ListRow("Mark as read", leading = { Tile(Icons.Outlined.DoneAll) }, trailing = Trailing.None, enabled = item.unread > 0) { Node.markRead(item.key); onDismiss() } }
        Spacer(Modifier.height(8.dp))
        DestructiveButton("Delete the chat", { confirm = true })
    }
    if (confirm) DeleteChatDialog(item.key, onDismiss = { confirm = false }) { onDismiss() }
}

/** "Delete the chat with X?": what happens, Cancel and the red Delete. */
@Composable
internal fun DeleteChatDialog(conv: String, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    val channel = conv.startsWith("ch:")
    ConfirmDialog(
        tr(if (channel) "Delete the chat in {0}?" else "Delete the chat with {0}?", friendlyName(Node.convTitle(conv))),
        if (channel) tr("Removes the messages from this phone and from your own saved history. Others keep theirs. You stay in the channel.")
        else tr("Removes it from this phone and from your own saved history. The other person keeps their copy.") + " " + tr("It comes back if they write again."),
        "Delete", rawTitle = true, onDismiss = onDismiss,
        onConfirm = { Node.deleteConversation(conv); UndoBar.show("Chat deleted"); onDeleted() },
    )
}

// ---------------------------------------------------------------------------------------------------
// Search chats and people
// ---------------------------------------------------------------------------------------------------

/** Chats › Search: people first, then the conversations, with filters. "Mark all as read" sits under Unread. */
@Composable
fun ChatSearchScreen(onBack: () -> Unit, onOpen: (String) -> Unit, onMcNode: (String) -> Unit) {
    val p = Palette.c
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(ChatFilter.ALL) }
    val q = query.trim()
    val items = chatItems().filter { passes(it.key, it.unread, filter) && (q.isEmpty() || it.title.contains(q, true)) }
    Node.nodes.collectAsState().value
    Node.nicknames.collectAsState().value
    val mc by Node.meshcoreAccess.collectAsState()
    val link by Node.mcLink.collectAsState()
    val mcReady = link.state == 2 && mc.allowed
    LaunchedEffect(mcReady) { if (mcReady) Node.mcAsk("nodes") }
    val showPeople = filter == ChatFilter.ALL || filter == ChatFilter.DIRECT
    val people = if (!showPeople) emptyList() else peopleList().filter { q.isEmpty() || friendlyName(Node.label(it.addr)).contains(q, true) || (q.length >= 4 && it.addr.startsWith(q.lowercase())) }
    val mcPeople = if (!showPeople || !mcReady || q.isEmpty()) emptyList() else mc.nodes.filter { it.type <= 1 && (it.name.contains(q, true) || (q.length >= 4 && it.key.startsWith(q.lowercase()))) }
    val unreadAny = Node.unread.collectAsState().value.values.any { it > 0 }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = p.text) }
            SearchField(query, { query = it }, "Search chats and people", Modifier.weight(1f), focus = true, compact = true)
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChatFilter.entries.forEach { f -> Pill(f.title, f == filter, { filter = f }) }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (filter == ChatFilter.UNREAD && unreadAny) item(key = "markall") {
                ListRow("Mark all as read", leading = { Tile(Icons.Outlined.DoneAll) }, trailing = Trailing.None) {
                    Node.unread.value.keys.toList().forEach { Node.markRead(it) }
                    UndoBar.show("All chats are marked as read")
                }
            }
            if (q.isEmpty() && people.isNotEmpty()) {
                item(key = "h-people") { GroupTitle("People") }
                item(key = "people-row") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(people.take(20), key = { it.addr }) { n ->
                            val title = friendlyName(Node.label(n.addr))
                            Column(
                                Modifier.width(92.dp).clip(Radius.field).clickable { onOpen("dm:${n.addr}") }.padding(vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box {
                                    Avatar(avatarTitle(title), n.addr, 56.dp)
                                    if (n.hops == 0) Box(Modifier.align(Alignment.BottomEnd).size(14.dp).clip(CircleShape).background(p.bg).padding(2.dp).clip(CircleShape).background(p.ok))
                                }
                                RawText(title, style = Type.rowSub.copy(fontSize = 12.5.sp), color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(horizontal = 2.dp))
                            }
                        }
                    }
                }
            }
            if (q.isNotEmpty() && (people.isNotEmpty() || mcPeople.isNotEmpty())) {
                item(key = "h-people") { GroupTitle("People") }
                items(people.take(8), key = { "p" + it.addr }) { n ->
                    val (title, code0) = listName(Node.label(n.addr))
            // Two people with the same visible name get their four-character code, so they can be told apart.
            val code = code0 ?: if (people.count { listName(Node.label(it.addr)).first == title } > 1) n.addr.take(4) else null
                    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { onOpen("dm:${n.addr}") }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Avatar(avatarTitle(title), n.addr, 44.dp)
                        Column(Modifier.weight(1f)) {
                            RawText(highlight(title, q), style = Type.rowTitle, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(peopleReach(n), code).joinToString(" · "), style = Type.rowSub, color = p.textSub, maxLines = 1)
                        }
                    }
                }
                items(mcPeople.take(8), key = { "m" + it.key }) { n ->
                    val name = mcName(n.name, n.key, n.type)
                    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { onMcNode(n.key) }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Avatar(if (n.name.isEmpty()) "?" else name, n.key, 44.dp)
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                RawText(highlight(name, q), Modifier.weight(1f, fill = false), style = Type.rowTitle, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                TagPill("MeshCore", TagKind.MESHCORE)
                            }
                            Text(hopsText(n.hops) ?: "", style = Type.rowSub, color = p.textSub, maxLines = 1)
                        }
                    }
                }
            }
            if (items.isNotEmpty()) {
                item(key = "h-chats") { GroupTitle("Conversations") }
                items(items.size, key = { "c" + items[it].key }) { i ->
                    val it = items[i]
                    ChatListRow(it, q, onOpen = { if (it.mc != null) { McNav.open = it.mc; onBack() } else onOpen(it.key) })
                    if (i < items.lastIndex) RowDivider(82.dp)
                }
            }
            if (items.isEmpty() && people.isEmpty() && mcPeople.isEmpty()) item(key = "none") {
                if (q.isEmpty() && filter == ChatFilter.UNREAD) EmptyScene(Scene.CHATS, "Nothing unread", "You have read every message.")
                else EmptyScene(Scene.SEARCH, "Nothing found", if (q.isEmpty()) "No chats in this filter." else tr("Nothing matches \"{0}\". Try a name, a channel like #public, or the start of an address.", q))
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------------
// New chat (the + in Chats): Scan QR, Channel or group (a guide), Link or address, My contact card, then people
// ---------------------------------------------------------------------------------------------------

/** The first run of 32 hex characters in a text, in lower case, taken as an address. */
private fun addressIn(text: String): String? = Regex("[0-9a-fA-F]{32}").find(text)?.value?.lowercase()

/** One round quick action at the top of New chat. */
@Composable
private fun QuickAction(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    val p = Palette.c
    Column(
        modifier.padding(horizontal = 3.dp).clip(Radius.field).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick).padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(56.dp).clip(CircleShape).background(p.accentContainer), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(24.dp), tint = p.accent) }
        Text(label, style = Type.rowSub.copy(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium), color = p.text,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2, minLines = 2)
    }
}

/** The New chat sheet. [onOpen] opens a Må:rse chat; [onGuide] starts the Channel or group guide; [onMeshcore] shows Chats. */
@Composable
fun NewChatSheet(onDismiss: () -> Unit, onOpen: (String) -> Unit, onGuide: () -> Unit, onMeshcore: () -> Unit) {
    val p = Palette.c
    var dialog by remember { mutableStateOf("") }   // link, meshcore, card
    val nodes by Node.nodes.collectAsState()
    Node.nicknames.collectAsState().value
    val me by Node.me.collectAsState()
    val myKey by Node.myKey.collectAsState()
    val link by Node.mcLink.collectAsState()
    val mc by Node.meshcoreAccess.collectAsState()
    val mcReady = link.state == 2 && mc.allowed && mc.key != null
    val scan = rememberLauncherForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { r ->
        val text = r.contents ?: return@rememberLauncherForActivityResult
        val a = addressIn(text)
        if (a != null) onOpen("dm:$a") else UndoBar.show("That code does not hold a Må:rse address.")
    }
    val people = remember(nodes, me) { peopleList().filter { !it.name.isNullOrBlank() || Node.nicknames.value.containsKey(it.addr) }.sortedBy { it.hops ?: Int.MAX_VALUE }.take(12) }
    val card = contactCard(Node.me.value?.addr, myKey) // later: the account address, once the host exposes the person key and the card format carries it
    Sheet("New chat", onDismiss) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
            QuickAction(Icons.Outlined.QrCodeScanner, "Scan QR", Modifier.weight(1f)) {
                scan.launch(com.journeyapps.barcodescanner.ScanOptions().setPrompt(tr("Scan their QR code")).setBeepEnabled(false).setOrientationLocked(false))
            }
            QuickAction(Icons.Outlined.Tag, "Channel or group", Modifier.weight(1f), onGuide)
            QuickAction(Icons.Outlined.Link, "Link or address", Modifier.weight(1f)) { dialog = "link" }
            QuickAction(Icons.Outlined.Share, "My contact card", Modifier.weight(1f)) { if (card != null) dialog = "card" else UndoBar.show("Connect first. Your contact card needs your address.") }
        }
        GroupTitle("People")
        if (people.isEmpty()) Text("People show up here when they announce themselves or write to you.", Modifier.padding(horizontal = 32.dp, vertical = 4.dp), style = Type.rowSub, color = p.textSub)
        else CappedGroup(people, keep = { !isUnnamed(Node.label(it.addr)) }, stateKey = "newchat-people") { n, last ->
            val (title, code) = listName(Node.label(n.addr))
            // An unnamed one also says when it was last heard, so that two can be told apart.
            val heard = if (code != null && n.hops != null && n.lastHeard > 0) tr("heard {0}", time(n.lastHeard)) else null
            ListRow(title, sub = listOfNotNull(peopleReach(n), heard, code).joinToString(" · "), raw = true, leading = { Avatar(avatarTitle(friendlyName(Node.label(n.addr))), n.addr, 40.dp) }) { onOpen("dm:${n.addr}") }
            if (!last) RowDivider(70.dp)
        }
        if (mcReady) {
            GroupTitle("Other radio network")
            Group {
                ListRow("MeshCore chat or channel", sub = "A separate radio network with its own identity", tag = "MeshCore" to TagKind.MESHCORE,
                    leading = { Tile(Icons.Outlined.Hub, meshcore = true) }) { dialog = "meshcore" }
            }
        }
    }
    when (dialog) {
        "link" -> AddAddressDialog(onDone = { dialog = ""; it?.let { a -> onOpen("dm:$a") } })
        "meshcore" -> NewMeshCoreChat(onDone = { opened -> dialog = ""; if (opened) onMeshcore() })
        "card" -> card?.let { ContactCardDialog(it) { dialog = "" } }
    }
}

/** How a shared position is described for its precision: 3 exact, 2 about 1 km, else about 10 km. */
private fun sharedHowText(prec: Int) = when (prec) { 3 -> tr("Their exact position"); 2 -> tr("Roughly where they are (about 1 km)"); else -> tr("Roughly where they are (about 10 km)") }

/** When a person was last heard, or in plain words how many stops away they are. */
private fun peopleReach(n: NodeEntry): String = when (n.hops) {
    null -> if (n.lastHeard > 0) tr("Heard {0}", time(n.lastHeard)) else tr("Not heard yet")
    else -> hopsPlain(n.hops)
}

/** A pasted link or a typed 32 character address; both are searched for the address. */
@Composable
private fun AddAddressDialog(onDone: (String?) -> Unit) {
    var text by remember { mutableStateOf("") }
    val ctx = LocalContext.current
    val addr = addressIn(text)
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text("Link or address") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Link or address") },
                    supportingText = { if (text.isNotBlank() && addr == null) Text("No address found yet.") })
                OutlinedButton(onClick = {
                    val clip = ctx.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                    if (clip.isNotBlank()) text = clip
                }, Modifier.heightIn(min = 48.dp)) { Text("Paste from the clipboard") }
            }
        },
        confirmButton = { TextButton(onClick = { addr?.let { onDone(it) } }, enabled = addr != null, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open chat") } },
        dismissButton = { TextButton(onClick = { onDone(null) }, Modifier.heightIn(min = 48.dp)) { Text("Cancel") } },
    )
}

/** What is left of the old MeshCore tab mode. MeshCore chats are now part of the list, never a mode. */
object MeshCoreMode {
    /** Deprecated flag: MeshCore is no longer a mode. */
    @Deprecated("MeshCore is no longer a mode") var on: Boolean = false
}

// ---------------------------------------------------------------------------------------------------
// The conversation
// ---------------------------------------------------------------------------------------------------

/** How the contact is reached, for the conversation header. */
private fun reachText(conv: String): String {
    if (conv.startsWith("ch:")) Node.groups.value[conv.substringAfter(":")]?.let { return memberGroupState(it) }
    if (conv.startsWith("ch:")) return if (Node.isPrivateGroup(conv.substringAfter(":"))) "Private group" else "Channel"
    val n = Node.nodes.value[conv.substringAfter(":")] ?: return "Not heard yet"
    return when (n.hops) {
        null -> "Heard " + time(n.lastHeard)
        else -> hopsPlain(n.hops)
    }
}

/**
 * One conversation: top bar and menu, game strip, the messages with area filter, day pills and folded game events, and
 * the composer for text, voice, files and pictures; sets `Node.openConv` while shown and marks the conversation read.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(conv: String, onBack: () -> Unit, onContact: (String) -> Unit, onRoute: () -> Unit = {}, onJourney: () -> Unit = {}) {
    val version by Node.msgVersion.collectAsState()
    val conn by Node.conn.collectAsState()
    val me by Node.me.collectAsState()
    Node.nicknames.collectAsState().value
    val allMsgs = remember(version, conv) { Node.db.messages(conv) }
    // Area of each received channel message, the filter chips and the area chip in the header.
    val isChannel = conv.startsWith("ch:")
    val chans by Node.channels.collectAsState()
    val regs by Node.regions.collectAsState()
    val scopes = remember(allMsgs, chans, regs) {
        if (!isChannel) emptyMap() else { val k = Node.knownAreas(); allMsgs.filter { !it.mine }.associate { it.id to Areas.scopeOf(it.region, k) } }
    }
    val areaOptions = Areas.filterOptions(scopes.values)
    var filterRaw by remember(conv) { mutableStateOf(Node.prefs.areaFilter(conv)) }
    // Stored "-" means No area (an empty value cannot be told from "not set").
    val areaFilter: String? = when (filterRaw) { null -> null; "-" -> ""; else -> filterRaw }.takeIf { it == null || it in areaOptions }
    // My own messages stay visible under every filter.
    val msgs = if (areaFilter == null) allMsgs else allMsgs.filter { it.mine || scopes[it.id] == areaFilter }
    var areaOpen by remember { mutableStateOf(false) }
    // Kept when the phone is turned or unfolded.
    var text by rememberSaveable(conv) { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var shown by remember { mutableStateOf<Long?>(null) }
    var menu by remember { mutableStateOf<Msg?>(null) }
    var pickGame by rememberSaveable(conv) { mutableStateOf(false) }
    var inviting by rememberSaveable(conv) { mutableStateOf(false) }
    val memberGroups by Node.groups.collectAsState()
    val memberGroup = memberGroups[conv.substringAfter(":")]
    var members by rememberSaveable(conv) { mutableStateOf(false) }
    var pickOnly by rememberSaveable(conv) { mutableStateOf<String?>(null) }
    var openGame by rememberSaveable(conv) { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    DisposableEffect(conv) {
        Node.openConv = conv
        onDispose { if (Node.openConv == conv) Node.openConv = null }
    }
    LaunchedEffect(msgs.size, areaFilter) {
        Node.markRead(conv)
        if (msgs.isNotEmpty()) list.scrollToItem(msgs.size)
    }
    val isDm = conv.startsWith("dm:")
    // Messages from another device of my own account arrive from the account address, which no node answers to.
    val person by Node.person.collectAsState()
    val ownAccount = isDm && conv.substringAfter(":") == person?.person
    val title = friendlyName(Node.convTitle(conv))
    // The delivery state in words sits under the last message of mine; tapping any message shows it too.
    val lastOwn = msgs.lastOrNull { it.mine }?.id
    val p = Palette.c
    var menuOpen by remember { mutableStateOf(false) }
    var filterOpen by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    // A low window with the keyboard open (a phone lying down): the title bar and the game strip give way, so the message field stays in view (rule 21).
    val squeezed = androidx.compose.foundation.layout.WindowInsets.isImeVisible && isShort()
    Column(Modifier.fillMaxSize().background(p.bg).imePadding().then(if (squeezed) Modifier.statusBarsPadding() else Modifier)) {
        val asking = memberGroup?.members?.values?.count { it == 3 } ?: 0
        if (!squeezed) ChatTopBar(
            onBack = onBack,
            avatar = { if (isChannel) ConvTile(if (Node.isGroup(conv.substringAfter(":"))) Icons.Outlined.Groups else Icons.Outlined.Tag, 40.dp) else Avatar(avatarTitle(title), conv.substringAfter(":"), 40.dp) },
            title = title, sub = if (ownAccount) "Your own account" else reachText(conv), signal = if (isDm) snrOf(conv.substringAfter(":")) else null,
            onTitle = if (isDm && !ownAccount) ({ onContact(conv.substringAfter(":")) }) else null,
        ) {
            if (isDm && !ownAccount && dk.maarse.app.Calls.possible()) {
                val ctx = LocalContext.current
                val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) dk.maarse.app.Calls.start(conv.substringAfter(":")) }
                BarIcon(Icons.Outlined.Call, "Call (over the internet)", {
                    if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) dk.maarse.app.Calls.start(conv.substringAfter(":"))
                    else perm.launch(android.Manifest.permission.RECORD_AUDIO)
                })
            }
            Box {
                BarIcon(Icons.Outlined.MoreVert, "More", { menuOpen = true })
                if (asking > 0) Box(Modifier.align(Alignment.TopEnd).padding(10.dp).size(9.dp).clip(CircleShape).background(p.accent))
            }
        }
        if (menuOpen) Sheet("Conversation", { menuOpen = false }) {
          Group {
            if (isDm && !ownAccount) ListRow("Play a game", sub = "Chess, four in a row and more, over the mesh", leading = { Tile(Icons.Outlined.SportsEsports) }) { menuOpen = false; pickOnly = null; pickGame = true }
            if (memberGroup != null) ListRow("Members", sub = if (asking > 0) tr("{0} ask to join", asking) else if (memberGroup.state != 1) tr(memberGroupState(memberGroup)) else memberGroup.members.values.count { it != 3 }.let { n -> if (n == 1) tr("1 member") else tr("{0} members", n) }, leading = { Tile(Icons.Outlined.Groups) }, dot = if (asking > 0) Dot.WARN else null) { menuOpen = false; members = true }
            if (isChannel && Node.inviteLink(conv.substringAfter(":")) != null) ListRow("Invite", sub = "Share the invitation as a QR code or a link", leading = { Tile(Icons.Outlined.PersonAdd) }) { menuOpen = false; inviting = true }
            if (isChannel && memberGroup == null) ListRow("Area", sub = areaTitle(Node.channelArea(conv)), leading = { Tile(Icons.Outlined.Public) }) { menuOpen = false; areaOpen = true }
            if (areaOptions.isNotEmpty()) ListRow("Show messages from", sub = when (areaFilter) { null -> tr("All areas"); "" -> tr("No area"); else -> areaTitle(areaFilter) }, leading = { Tile(Icons.Outlined.FilterList) }) { menuOpen = false; filterOpen = true }
            if (isDm && !ownAccount) ListRow("Contact", sub = "Trust, route, nickname and position", leading = { Tile(Icons.Outlined.Person) }) { menuOpen = false; onContact(conv.substringAfter(":")) }
            ListRow("A message's journey", sub = tr("Shortcut · You › Tools"), leading = { Tile(Icons.Outlined.Route) }, trailing = Trailing.Shortcut) { menuOpen = false; onJourney() }
          }
          Spacer(Modifier.height(8.dp))
          DestructiveButton("Delete the chat", { menuOpen = false; deleting = true })
        }
        if (deleting) DeleteChatDialog(conv, onDismiss = { deleting = false }) { onBack() }
        if (filterOpen) Sheet("Show messages from", { filterOpen = false }) {
            /** One choice of the area filter sheet; stores it for this chat and closes the sheet. */
            @Composable fun option(v: String?, label: String) = ListRow(label, raw = true, trailing = Trailing.Radio(areaFilter == v)) {
                filterRaw = when (v) { null -> null; "" -> "-"; else -> v }
                Node.prefs.setAreaFilter(conv, filterRaw)
                filterOpen = false
            }
            option(null, tr("All areas"))
            for (o in areaOptions) option(o, if (o.isEmpty()) tr("No area") else areaTitle(o))
            Text("Your own messages are always shown.", Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Type.rowSub, color = p.textSub)
        }
        if (isDm && !ownAccount) {
            val peer = conv.substringAfter(":")
            val moveFailed = msgs.lastOrNull { it.mine && dk.maarse.app.GameText.isGame(it.text) }?.status?.let { it.startsWith("error") || it.startsWith("cancelled") } == true
            if (!squeezed) GameStrip(peer, moveFailed) { openGame = it }
            if (pickGame) GamePicker(peer, pickOnly, onDone = { pickGame = false }) { pickGame = false; openGame = it }
            openGame?.let { id -> GameDialog(peer, id, onDone = { openGame = null }) { kind -> openGame = null; pickOnly = kind; pickGame = true } }
        }
        if (inviting) InviteDialog(conv.substringAfter(":"), onForgot = { inviting = false; onBack() }) { inviting = false }
        if (members) MembersDialog(conv.substringAfter(":"), onLeft = { members = false; onBack() }) { members = false }
        if (areaOpen) AreaSheet(Node.channelArea(conv), meshcore = false, onDismiss = { areaOpen = false }, onPick = { Node.setChannelArea(conv, it); areaOpen = false })
        var foldOpen by remember(conv) { mutableStateOf(setOf<Long>()) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
            if (msgs.isEmpty()) item(key = "empty") { EmptyScene(Scene.CHATS, "No messages yet", if (isChannel) "Say hello to the channel." else "Say hello. The message waits if they are not reachable.") }
            var lastDay = ""
            // A game of many moves would fill the chat with "played in": only the last move line of a run stays.
            val hiddenMoves = HashSet<Any>()
            if (isDm) {
                val next = HashMap<String, Boolean>()
                for (m in msgs.asReversed()) {
                    val ev = (if (dk.maarse.app.GameText.isGame(m.text)) dk.maarse.app.GameText.event(m.text) else null) ?: continue
                    if (ev.kind == "play" && next[ev.game] == true) hiddenMoves.add(m.id)
                    next[ev.game] = ev.kind == "play"
                }
            }
            // Runs of game events collapse into one line "N game events". The newest event of a run and the
            // invitations that are still open stay visible; the rest folds away until the line is tapped.
            val groupOf = HashMap<Long, Long>()
            val groupSize = HashMap<Long, Int>()
            if (isDm) {
                val peerId = conv.substringAfter(":")
                val invited = dk.maarse.app.Games.games.value.filter { it.peer == peerId && it.status == "invited" }.map { it.name }.toMutableSet()
                val keep = HashSet<Long>()
                val dayOf = { ts: Long -> SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(ts)) }
                val run = ArrayList<Msg>()
                /**
                 * Closes a run of game events: keeps its newest and the open invitations, and folds the others under
                 * one line when there are at least two.
                 */
                fun flush() {
                    if (run.isNotEmpty()) {
                        keep.add(run.last().id)
                        val folded = run.filter { it.id !in keep }
                        if (folded.size >= 2) { groupSize[folded.first().id] = folded.size; folded.forEach { groupOf[it.id] = folded.first().id } }
                    }
                    run.clear()
                }
                for (m in msgs.asReversed()) {
                    if (m.id in hiddenMoves || !dk.maarse.app.GameText.isGame(m.text)) continue
                    val ev = dk.maarse.app.GameText.event(m.text)
                    if (ev != null && ev.kind == "challenge" && !m.mine && invited.remove(ev.game)) keep.add(m.id)
                }
                var runDay = ""
                for (m in msgs) {
                    if (m.id in hiddenMoves) continue
                    val isG = dk.maarse.app.GameText.isGame(m.text)
                    if (!isG || (run.isNotEmpty() && dayOf(m.ts) != runDay)) flush()
                    if (isG) { if (run.isEmpty()) runDay = dayOf(m.ts); run.add(m) }
                }
                flush()
            }
            // The area shows once for each run of messages from one sender, not on every bubble.
            var prevRun: Pair<String, String>? = null
            msgs.forEach { m ->
                if (m.id in hiddenMoves) return@forEach
                val head = groupOf[m.id]
                if (head != null) {
                    if (head == m.id) {
                        val open = head in foldOpen
                        item(key = "gf$head") {
                            val cs = MaterialTheme.colorScheme
                            Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                                RawText(tr(if (open) "Hide {0} game events" else "{0} game events", groupSize[head] ?: 0), style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant,
                                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(cs.surfaceContainer).clickable { foldOpen = if (open) foldOpen - head else foldOpen + head }.padding(horizontal = 10.dp, vertical = 6.dp))
                            }
                        }
                    }
                    if (head !in foldOpen) return@forEach
                }
                val day = SimpleDateFormat("EEEE d MMM", Locale.getDefault()).format(Date(m.ts))
                if (day != lastDay) {
                    lastDay = day
                    prevRun = null
                    item(key = "d$day${m.id}") {
                        DayPill(day)
                    }
                }
                if (isDm && !m.mine && dk.maarse.app.GameText.isUnreadable(m.text)) {
                    // A notice from the app, not something the contact wrote: a plain line in the middle.
                    item(key = m.id) {
                        RawText(tr("A message from {0} could not be read. Ask them to send it again.", Node.label(m.from)),
                            Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 6.dp), style = Type.rowSub, color = Palette.c.textSub,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                    prevRun = null
                    return@forEach
                }
                if (isDm && dk.maarse.app.GameText.isGame(m.text)) {
                    // A game move is one small line in the conversation, not a bubble; the games themselves sit in the strip above.
                    item(key = m.id) {
                        GameEventLine(m.text, m.mine, m.status, conv.substringAfter(":")) {
                            val peer = conv.substringAfter(":")
                            val line = dk.maarse.app.GameText.shown(m.text)
                            val g = dk.maarse.app.Games.games.value.filter { it.peer == peer && line.contains(it.name) }
                            openGame = (g.firstOrNull { !it.finished } ?: g.firstOrNull())?.id
                        }
                    }
                    return@forEach
                }
                val runKey = (if (m.mine) "\u0000me" else m.from) to scopes[m.id].orEmpty()
                val bubbleArea = if (prevRun == runKey) "" else runKey.second
                prevRun = runKey
                item(key = m.id) {
                    Bubble(m, isDm, shown == m.id, m.id == lastOwn, area = bubbleArea, onSender = onContact,
                        onMention = { addr ->
                            // The name the other person announced (the one they are mentioned by), else what we call them.
                            val name = dk.maarse.app.AccountName.mentionName(Node.accountNames.value, addr, Node.nodes.value[addr]?.name) { Node.label(addr) }
                            val h = Mentions.handle(name)
                            if (name.isNotBlank() && !text.contains(h)) text = (if (text.isEmpty() || text.endsWith(" ")) text else "$text ") + h
                        },
                        onLong = { menu = m },
                        // The newest running game of that name, or the newest finished one.
                        onGame = { line ->
                            val mine = dk.maarse.app.Games.games.value.filter { it.peer == conv.substringAfter(":") && line.contains(it.name) }
                            openGame = (mine.firstOrNull { !it.finished } ?: mine.firstOrNull())?.id
                        }) { shown = if (shown == m.id) null else m.id }
                }
            }
        }
        menu?.let { MessageMenu(it, isDm, scopes[it.id].orEmpty(), onRoute, onJourney) { menu = null } }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) }
        val max = Node.maxText(conv)
        val used = text.toByteArray().size
        val ctx = LocalContext.current
        var askLora by remember { mutableStateOf<Triple<ByteArray, String, String>?>(null) }
        var askPic by remember { mutableStateOf<Triple<ByteArray, String, String>?>(null) }
        // One way in for a picked file, a dragged-in file and a camera picture: clean, ask the route, then the send choices.
        val attach: (ByteArray, String, String) -> Unit = { bytes0, mime0, name0 ->
            var bytes = bytes0; var mime = mime0; var name = name0
            // A picture leaves clean: no EXIF position or phone model (a camera picture carries both), turned upright.
            val cleaned = if (mime.startsWith("image/")) dk.maarse.app.Images.clean(bytes, mime) else null
            if (mime.startsWith("image/") && cleaned == null) error = "The picture could not be read"
            else {
                if (cleaned != null) {
                    if (cleaned.second != mime) name = name.substringBeforeLast('.') + (if (cleaned.second == "image/jpeg") ".jpg" else if (cleaned.second == "image/png") ".png" else if (cleaned.second == "image/webp") ".webp" else ".gif")
                    bytes = cleaned.first; mime = cleaned.second
                }
                // Route not known to be internet all the way (the node answers
                // mailbox = true, via LoRa = true): over 8 KB the file would only
                // wait. Ask whether to compress it for LoRa.
                Node.queryFileLimit(conv.substringAfter(":")) { l ->
                    Node.note(if (l == null) "File route: no answer from the device" else "File route: up to ${l.max / 1024} KB, via LoRa ${l.viaLora}, post office ${l.mailbox}")
                    // Over LoRa a picture goes as colour, grey or dots: the user picks.
                    val lora = if (l != null) l.viaLora && !l.mailbox else Node.fileMax() <= LORA_FILE
                    if (l != null && l.mailbox && bytes.size > LORA_FILE) askLora = Triple(bytes, mime, name)
                    else if (mime.startsWith("image/") && lora) askPic = Triple(bytes, mime, name)
                    else error = Node.sendFile(conv, bytes, mime, name)
                }
            }
        }
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val bytes = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
            val name = runCatching {
                ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull() ?: "file"
            if (bytes == null) { error = "The file could not be read"; return@rememberLauncherForActivityResult }
            attach(bytes, mime, name)
        }
        // The phone's own camera app takes the picture into a file of ours (FileProvider). The path is kept across a restart of the
        // process while the camera app is in front; the file is deleted as soon as it is read.
        var shotPath by rememberSaveable { mutableStateOf<String?>(null) }
        var attachOpen by rememberSaveable(conv) { mutableStateOf(false) }
        val take = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
            val f = shotPath?.let { java.io.File(it) }
            shotPath = null
            val bytes = if (ok && f != null) runCatching { f.readBytes() }.getOrNull() else null
            f?.delete()
            if (ok) { if (bytes == null || bytes.isEmpty()) error = "The picture could not be read" else attach(bytes, "image/jpeg", "photo.jpg") }
        }
        val launchCamera = {
            val dir = java.io.File(ctx.cacheDir, "camera").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val f = java.io.File(dir, "photo_${System.currentTimeMillis()}.jpg")
            try {
                val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                shotPath = f.path
                take.launch(uri)
            } catch (e: android.content.ActivityNotFoundException) {
                shotPath = null; error = "There is no camera app on this phone"
            } catch (e: Exception) {
                shotPath = null; error = "The camera could not be opened"
            }
        }
        val cameraPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) launchCamera() else error = "Allow the camera for Må:rse in the phone's settings to take a picture"
        }
        if (attachOpen) Sheet("Attach", { attachOpen = false }) {
            Group {
                ListRow("Add a picture or file", sub = "From this phone", leading = { Tile(Icons.Outlined.Image) }) { attachOpen = false; pick.launch("*/*") }
                RowDivider(76.dp)
                ListRow("Take a picture", sub = "With the camera", leading = { Tile(Icons.Outlined.PhotoCamera) }) {
                    attachOpen = false
                    if (ctx.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) launchCamera()
                    else cameraPerm.launch(android.Manifest.permission.CAMERA)
                }
            }
        }
        askLora?.let { (bytes, mime, name) ->
            val image = mime.startsWith("image/")
            AlertDialog(
                onDismissRequest = { askLora = null },
                title = { Text("No internet route") },
                text = {
                    Text(
                        "The recipient is not reachable over the internet right now. Files over 8 KB are not sent over LoRa, " +
                            "so this one (${(bytes.size + 1023) / 1024} KB) waits until there is an internet route." +
                            (if (image) "\n\nCompress the picture to 8 KB and send it over LoRa now?" else "\n\nOnly pictures can be compressed.")
                    )
                },
                confirmButton = {
                    if (image) TextButton(onClick = { askLora = null; askPic = Triple(bytes, mime, name) }) { Text("Send over LoRa") }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = { askLora = null }) { Text("Cancel") }
                        TextButton(onClick = { askLora = null; error = Node.sendFile(conv, bytes, mime, name) }) { Text("Send full size") }
                    }
                },
            )
        }
        askPic?.let { (bytes, mime, name) ->
            PictureChoice(bytes, mime, onCancel = { askPic = null }) { data, m, ext ->
                askPic = null
                val n = if (data === bytes) name else name.substringBeforeLast('.') + ext
                error = Node.sendFile(conv, data, m, n, LORA_FILE)
            }
        }
        var recording by remember { mutableStateOf<VoiceRecorder?>(null) }
        var recSecs by remember { mutableStateOf(0) }
        LaunchedEffect(recording) {
            while (recording != null) {
                recSecs = ((System.currentTimeMillis() - recording!!.startedAt) / 1000).toInt()
                if (recSecs >= Voice.MAX_S) { val b = recording!!.stop(); recording = null; if (b != null) error = Node.sendFile(conv, b, Voice.MIME, "voice.c2") }
                kotlinx.coroutines.delay(250)
            }
        }
        val startRec = {
            val r = VoiceRecorder()
            if (r.start()) { recording = r; recSecs = 0 } else error = "The microphone could not be opened"
        }
        val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) startRec() else error = "Voice messages need the microphone" }
        if (ownAccount) Column(Modifier.fillMaxWidth().aboveSystemBars().padding(bottom = 8.dp)) {
            WhyCard("This is your own account: it shows messages written on your other devices. To answer, use the device you want to write on.", title = "Why can I not write here?")
        }
        else Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 10.dp, top = 6.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (recording != null) {
                IconButton(onClick = { recording?.cancel(); recording = null }, Modifier.size(48.dp)) { Icon(Icons.Outlined.Close, "Cancel recording", tint = p.text) }
                Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(p.badContainer).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(p.bad))
                    Text(tr("Recording") + "  0:%02d / 0:%02d".format(recSecs, Voice.MAX_S), color = p.text, style = Type.body)
                }
                SendCircle(Icons.AutoMirrored.Filled.Send, "Send voice message", true) {
                    val b = recording?.stop(); recording = null
                    error = if (b == null) "Too short" else Node.sendFile(conv, b, Voice.MIME, "voice.c2")
                }
            } else {
                if (isDm) IconButton(onClick = { attachOpen = true }, enabled = me != null, modifier = Modifier.size(48.dp)) { Icon(Icons.Outlined.Add, "Send a picture or file", tint = if (me != null) p.text else p.textMute) }
                else Spacer(Modifier.width(6.dp))
                ComposerField(text, { text = it; error = null }, Modifier.weight(1f),
                    placeholder = if (conn.state == Conn.State.ONLINE) "Message" else "Not connected — the message waits",
                    counter = if (used * 10 > max * 7) "$used/$max" else null, over = used > max, enabled = me != null,
                    trailing = if (isDm && text.isEmpty()) ({ IconButton(onClick = { pickOnly = null; pickGame = true }) { Icon(Icons.Outlined.SportsEsports, tr("Play a game"), tint = p.textSub) } }) else null)
                val canSend = me != null && text.isNotBlank() && used <= max
                if (isDm && text.isBlank()) SendCircle(Icons.Outlined.Mic, "Record a voice message", me != null) {
                    if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) startRec()
                    else micPerm.launch(android.Manifest.permission.RECORD_AUDIO)
                }
                else SendCircle(Icons.AutoMirrored.Filled.Send, "Send", canSend) {
                    error = Node.sendText(conv, text)
                    if (error == null) text = ""
                }
            }
        }
    }
}

/** The top bar of a conversation: back, the picture, the name with how they are reached, and the actions. */
@Composable
internal fun ChatTopBar(
    onBack: () -> Unit, avatar: @Composable () -> Unit, title: String, sub: String, signal: Int? = null, meshcore: Boolean = false,
    onTitle: (() -> Unit)? = null, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val p = Palette.c
    Column(Modifier.fillMaxWidth().background(p.bg)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = p.text) }
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(Radius.field).then(if (onTitle != null) Modifier.clickable(onClick = onTitle) else Modifier).padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                avatar()
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RawText(title, Modifier.weight(1f, fill = false), style = Type.topBarTitle, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (meshcore) TagPill("MeshCore", TagKind.MESHCORE)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        signal?.let { SignalBars(it, Modifier.size(width = 22.dp, height = 12.dp)) }
                        Text(sub, style = Type.rowSub.copy(fontSize = 13.sp), color = p.textSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            actions()
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
    }
}

/** The day between messages, as a small pill. */
@Composable
internal fun DayPill(day: String) {
    val p = Palette.c
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        RawText(day, style = Type.tag.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold), color = p.textSub,
            modifier = Modifier.clip(Radius.pill).background(p.field).padding(horizontal = 12.dp, vertical = 4.dp))
    }
}

/**
 * The message field: rounded, on the field colour, with [counter] at the end when given (in the bad colour when
 * [over]).
 */
@Composable
internal fun ComposerField(text: String, onChange: (String) -> Unit, modifier: Modifier, placeholder: String, counter: String? = null, over: Boolean = false, enabled: Boolean = true, maxLines: Int = 5, trailing: (@Composable () -> Unit)? = null) {
    val p = Palette.c
    TextField(
        text, onChange, modifier.heightIn(min = 48.dp), trailingIcon = trailing,
        placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis, style = Type.body.copy(fontSize = 16.sp)) },
        suffix = { if (counter != null) RawText(counter, style = Type.rowSub, color = if (over) p.bad else p.textSub) },
        textStyle = Type.body.copy(fontSize = 16.sp), shape = RoundedCornerShape(24.dp), maxLines = maxLines, enabled = enabled,
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent, unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            disabledIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            focusedContainerColor = p.field, unfocusedContainerColor = p.field, disabledContainerColor = p.field,
            focusedTextColor = p.text, unfocusedTextColor = p.text, cursorColor = p.accent,
            focusedPlaceholderColor = p.textSub, unfocusedPlaceholderColor = p.textSub, disabledPlaceholderColor = p.textMute,
        ),
    )
}

/** The round send (or record) button: green when it can be used. */
@Composable
internal fun SendCircle(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    val p = Palette.c
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(if (enabled) p.accent else p.surface3).clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, tint = if (enabled) p.onAccent else p.textMute) }
}

/** Long press on a message (mockup sheet "Message"): Copy, Details, Stop sending and a red Delete the message. */
@Composable
private fun MessageMenu(m: Msg, isDm: Boolean, area: String, onRoute: () -> Unit, onJourney: () -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val traffic by dk.maarse.app.Traffic.shown.collectAsState()
    var details by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    if (details) MessageDetailsSheet(m, isDm, area, onJourney = { onDone(); onJourney() }, onDismiss = { details = false })
    else Sheet("Message", onDone) {
        Group {
            if (m.file == null) {
                ListRow("Copy text", trailing = Trailing.None) {
                    ctx.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Message", dk.maarse.app.GameText.display(m.text)))
                    UndoBar.show("Copied"); onDone()
                }
                RowDivider()
            }
            ListRow("Details", trailing = Trailing.Custom { ValueChevron(tr("How it travelled")) }) { details = true }
            // Traffic shown (Settings > Traffic and debugging): the journey of your own message.
            if (traffic && SettingsView.advanced && m.mine) { RowDivider(); ListRow("Show the route", trailing = Trailing.None) { dk.maarse.app.Traffic.open(m); onDone(); onRoute() } }
            if (Node.cancellable(m)) { RowDivider(); ListRow(if (m.mine) "Stop sending" else "Stop receiving", trailing = Trailing.None) { Node.cancel(m); onDone() } }
        }
        Spacer(Modifier.height(8.dp))
        DestructiveButton("Delete the message", { deleting = true })
        if (m.mine && !Node.cancellable(m)) Hint("Already sent messages cannot be called back; this only removes your copy.")
    }
    if (deleting) {
        val other = if (isDm) friendlyName(Node.convTitle(m.conv)) else null
        ConfirmDialog(
            tr("Delete the message?"),
            if (other != null) tr("It is deleted only on this phone. {0} still has their copy.", other) else tr("It is deleted only on this phone."),
            "Delete message", onConfirm = { Node.deleteMessage(m); UndoBar.show("Message deleted"); onDone() }, onDismiss = { deleting = false },
        )
    }
}

/** A picture, a voice message or a file in a bubble. */
@Composable
private fun Attachment(m: Msg) {
    val ctx = LocalContext.current
    val path = m.file ?: return
    val mime = m.mime ?: ""
    when {
        mime.startsWith("image/") -> {
            val bmp = remember(path) { Images.thumb(path) }
            var full by remember { mutableStateOf(false) }
            bmp?.let {
                androidx.compose.foundation.Image(it.asImageBitmap(), "Picture", Modifier.padding(bottom = 4.dp).width(240.dp).clip(RoundedCornerShape(12.dp))
                    .clickable { full = true }, contentScale = androidx.compose.ui.layout.ContentScale.FillWidth,
                    // Dots (1-bit PNG sent over LoRa) stay sharp when enlarged.
                    filterQuality = if (mime == "image/png" && it.width <= 256) androidx.compose.ui.graphics.FilterQuality.None else androidx.compose.ui.graphics.FilterQuality.Low)
            }
            if (full) FullImage(path, mime) { full = false }
        }
        mime == Voice.MIME -> {
            var playing by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                    if (playing) { VoicePlayer.stop(); playing = false } else { playing = true; VoicePlayer.play(path) { playing = false } }
                }) { Icon(if (playing) Icons.Default.Stop else Icons.Default.PlayArrow, if (playing) "Stop" else "Play", tint = bubbleText(m.mine)) }
                RawText(fileLabelShown(m.text), color = bubbleText(m.mine))
            }
        }
        mime == RadioRec.MIME || path.endsWith(".msr", ignoreCase = true) -> {
            var bad by remember { mutableStateOf(false) }
            Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                val name = java.io.File(path).nameWithoutExtension.replaceFirst(Regex("^\\d+_"), "")
                bad = !RadioRec.view(name, java.io.File(path).readBytes())
            }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Timeline, null, tint = bubbleText(m.mine))
                Text("  View scan", color = bubbleText(m.mine), fontWeight = FontWeight.SemiBold, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)
            }
            if (bad) Text("Not a spectrum recording this app can read", color = bubbleText(m.mine))
        }
        else -> Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable { openFile(ctx, path, mime) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Description, null, tint = bubbleText(m.mine))
            Text("  Open", color = bubbleText(m.mine), fontWeight = FontWeight.SemiBold, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)
        }
    }
}

/** A picture over the whole screen: pinch to zoom, drag to move, share, close. */
@Composable
private fun FullImage(path: String, mime: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    // A big picture is read and shrunk off the main thread.
    val bmp by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, path) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Images.thumb(path, 2048) }
    }
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    var area by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val zoom = androidx.compose.foundation.gestures.rememberTransformableState { z, pan, _ ->
        scale = (scale * z).coerceIn(1f, 6f)
        // The picture cannot be dragged further than its own edge.
        val mx = area.width * (scale - 1f) / 2f
        val my = area.height * (scale - 1f) / 2f
        offset = if (scale == 1f) androidx.compose.ui.geometry.Offset.Zero
            else androidx.compose.ui.geometry.Offset((offset.x + pan.x).coerceIn(-mx, mx), (offset.y + pan.y).coerceIn(-my, my))
    }
    // Mockup page "Picture": a top bar with back, the picture (pinch to zoom, drag to move) and a Share button.
    AppWindow(onClose, fullScreen = true) {
        ReachScaffold(topBar = { SubTopBar("Picture", onClose) }, bottomBar = { SecondaryButton("Share", { shareFile(ctx, path, mime) }, Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) }, scrollBody = false) {
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().androidx_onSize { area = it }, contentAlignment = Alignment.Center) {
                bmp?.let {
                    androidx.compose.foundation.Image(
                        it.asImageBitmap(), "Picture",
                        Modifier.fillMaxSize().androidx_transform(scale, offset).then(Modifier.transformable(zoom)),
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    )
                }
            }
        }
    }
}

/** Calls [f] with the size of the composable whenever it changes. */
private fun Modifier.androidx_onSize(f: (androidx.compose.ui.unit.IntSize) -> Unit) = this.onSizeChanged(f)

/** Scales and moves the composable. */
private fun Modifier.androidx_transform(scale: Float, offset: androidx.compose.ui.geometry.Offset) =
    this.graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y)

/**
 * Opens Android's share chooser for a stored attachment, giving the chosen app read access through the FileProvider;
 * errors from starting it are swallowed.
 */
private fun shareFile(ctx: android.content.Context, path: String, mime: String) {
    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", java.io.File(path))
    val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType(mime.ifBlank { "*/*" })
        .putExtra(android.content.Intent.EXTRA_STREAM, uri)
        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { ctx.startActivity(android.content.Intent.createChooser(i, "Share")) }
}

/**
 * Opens a stored attachment in an app the person picks, with the MIME type the message carries and read access through
 * the FileProvider; errors from starting it are swallowed.
 */
private fun openFile(ctx: android.content.Context, path: String, mime: String) {
    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", java.io.File(path))
    val i = android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, mime.ifBlank { "*/*" })
        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { ctx.startActivity(android.content.Intent.createChooser(i, "Open with")) }
}

/** The time and, for my own messages, the delivery tick: one line, bottom right in the bubble. */
@Composable
private fun BubbleMeta(m: Msg, isDm: Boolean, area: String = "") {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!m.mine) AreaLabel(area)
        RawText(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(m.ts)), maxLines = 1, style = MaterialTheme.typography.labelSmall, color = bubbleMuted(m.mine))
        if (m.mine) DeliveryIcon(m.status, !isDm, onBubble = true)
        else if (m.status == "unconfirmed") Text("not confirmed", maxLines = 1, style = MaterialTheme.typography.labelSmall, color = Palette.c.bad)
    }
}

/**
 * One message. Short text puts the time and tick on the same line; longer text puts them below.
 * The delivery in words shows under my last message and on tap; received messages carry a route chip
 * (how many hops they came over).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(m: Msg, isDm: Boolean, open: Boolean, lastOwn: Boolean, area: String = "", onSender: (String) -> Unit, onMention: (String) -> Unit, onLong: () -> Unit, onGame: (String) -> Unit = {}, onTap: () -> Unit) {
    val mine = m.mine
    val game = isDm && dk.maarse.app.GameText.isGame(m.text)
    val body = if (game) dk.maarse.app.GameText.display(m.text) else m.text
    val invite = if (m.file == null) dk.maarse.app.PrivateGroups.parse(m.text) else null
    val ask = if (m.file == null && invite == null) dk.maarse.app.PrivateGroups.parseAsk(m.text) else null
    val progress = fileProgress(m)
    val plain = m.file == null || !(m.mime == Voice.MIME || m.mime?.startsWith("image/") == true)
    val compact = !game && m.file == null && progress == null && m.text.length <= 22 && !m.text.contains("\n")
    val p = Palette.c
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        BubbleFrame(mine, onClick = onTap, onLong = onLong) {
            // In a channel: tap the sender to mention them (@name), press and hold to see them and write directly.
            // Names are never translated.
            if (!mine && !isDm) RawText(Node.label(m.from), style = MaterialTheme.typography.labelMedium, color = senderColor(m.from), fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).combinedClickable(onClick = { onMention(m.from) }, onLongClick = { onSender(m.from) }).padding(vertical = 2.dp))
            Attachment(m)
            // A file on its way (either direction): a progress bar, as in the web client.
            progress?.let { pr ->
                val track = bubbleMuted(mine).copy(alpha = 0.3f)
                if (pr < 0f) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp), color = bubbleText(mine), trackColor = track)
                else LinearProgressIndicator(progress = { pr }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), color = bubbleText(mine), trackColor = track)
                Text(
                    if (pr < 0f) (if (mine) "Waiting for the recipient…" else "Receiving…") else "${if (mine) "Sending" else "Receiving"} ${(pr * 100).toInt()} %",
                    style = MaterialTheme.typography.labelSmall, color = bubbleMuted(mine),
                )
            }
            val color = bubbleText(mine)
            val link = if (mine) p.onAccent else p.accent
            // A file from someone who is not a friend: nothing is sent until we say yes.
            if (!mine && m.status == "ask") {
                Text("Someone you have not named wants to send you a file. Nothing is sent until you say yes.",
                    style = MaterialTheme.typography.labelSmall, color = p.textSub)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { Node.answerFile(m, true) }) { Text("Accept") }
                    TextButton(onClick = { Node.answerFile(m, false) }) { Text("Decline") }
                }
            }
            if (invite != null || ask != null) {
                if (invite != null) InvitationBubble(invite, mine) else if (ask != null) AskBubble(ask, mine)
                Box(Modifier.align(Alignment.End)) { BubbleMeta(m, isDm, area) }
            } else if (compact) Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MessageText(m.text, color, linkColor = link)
                BubbleMeta(m, isDm, area)
            } else {
                // A picture or a voice message speaks for itself.
                if (plain) MessageText(body, color, linkColor = link)
                if (game) TextButton(onClick = { onGame(dk.maarse.app.GameText.shown(m.text)) }, colors = ButtonDefaults.textButtonColors(contentColor = color)) { Text("Open game") }
                Box(Modifier.align(Alignment.End)) { BubbleMeta(m, isDm, area) }
            }
        }
        // How it went, under the bubble: the delivery in words under my last message (and on tap), the route on tap.
        if (open || (mine && lastOwn)) {
            val (words, wordColor) = statusText(m.status, !isDm, m.ts, !isDm && Node.isGroup(m.conv.substringAfter(":")))
            val how = if (mine) words else if (m.hops > 0) tr("Came over {0} hops", m.hops) else tr("Came directly")
            val c = when (wordColor) { Green -> p.ok; Amber -> p.warn; Red -> p.bad; else -> p.textSub }
            Text(how, Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = c)
        }
        if (open) Column(Modifier.padding(horizontal = 4.dp, vertical = 2.dp).widthIn(max = 300.dp).clip(Radius.field).background(p.surface2).padding(horizontal = 10.dp, vertical = 6.dp)) {
            MessageDetails(m, isDm, area)
        }
        if (!mine && m.hops > 0 && !open) MiniChip(hopsPlain(m.hops), Modifier.padding(start = 6.dp, top = 2.dp, bottom = 2.dp))
    }
}

/**
 * A name for a path ID: the known node whose address starts with it, "maybe" and the first of several, or "unknown".
 */
@Composable
private fun hopName(id: String): String {
    val found = Node.nodes.value.keys.filter { it.startsWith(id) }
    return if (found.isEmpty()) "unknown ($id)" else if (found.size == 1) Node.label(found[0]) else "maybe " + Node.label(found[0])
}

/** How a message travelled, as label and value pairs (null = nothing is known). Used under the bubble and in the Details sheet. */
@Composable
private fun detailRows(m: Msg, isDm: Boolean, area: String): List<Pair<String, String>>? {
    val i = m.info ?: return null
    val rows = mutableListOf<Pair<String, String>>()
    val names = i.path.map { hopName(it) }
    if (!m.mine) {
        rows += "Arrived" to listOf("over radio", "over the internet", "from a post office", "carried by another radio").getOrElse(i.via) { "over radio" }
        if (i.via == 0) {
            if (isDm) rows += "Route" to if (names.isEmpty()) "direct" else (listOf(Node.label(m.from)) + names + "you").joinToString(" › ")
            rows += "Signal" to "SNR ${i.snr} dB"
        }
        if (!isDm && area.isNotEmpty()) rows += "Area" to area
    } else {
        if (i.via == 2) rows += "Arrived" to "from a post office"
        else if (names.isNotEmpty()) rows += "Route" to (listOf("you") + names + Node.label(m.conv.substringAfter(':'))).joinToString(" › ")
        if (i.secs > 0) rows += "Delivered after" to if (i.secs < 90) "${i.secs} s" else "${(i.secs + 30) / 60} min"
        if (i.tries > 0) rows += "Times sent" to "${i.tries}"
    }
    return rows.takeIf { it.isNotEmpty() }
}

/** What a tap on a message shows under it: how it travelled. */
@Composable
private fun MessageDetails(m: Msg, isDm: Boolean, area: String) {
    val rows = detailRows(m, isDm, area)
    if (rows == null) { Text("No route details for this message.", style = MaterialTheme.typography.labelSmall, color = Palette.c.textSub); return }
    for ((k, v) in rows) DetailLine(k, v)
}

/** One label and value line of a message's details; a route gets its own full-width lines (see [RouteLines]). */
@Composable
internal fun DetailLine(k: String, v: String) {
    if (k == "Route" && v.contains(" › ")) { RouteLines(v.split(" › ")); return }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(k, style = MaterialTheme.typography.labelSmall, color = Palette.c.textSub)
        RawText(tr(v), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelSmall, color = Palette.c.text)
    }
}

/**
 * A route: the label on one line, the stops on their own left-aligned line. More than four stops show "N stops: first
 * › … › last" with a Show all toggle.
 */
@Composable
internal fun RouteLines(stops: List<String>, textStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.labelSmall) {
    var all by rememberSaveable(stops.size) { mutableStateOf(false) }
    val long = stops.size > 4
    Column(Modifier.fillMaxWidth()) {
        Text("Route", style = MaterialTheme.typography.labelSmall, color = Palette.c.textSub)
        RawText(if (!long || all) stops.joinToString(" › ") else tr("{0} stops", stops.size) + ": " + stops.first() + " › … › " + stops.last(), Modifier.fillMaxWidth(), style = textStyle, color = Palette.c.text)
        if (long) Text(if (all) "Show less" else "Show all", Modifier.clickable { all = !all }.padding(vertical = 6.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

/** Mockup sheet "How it travelled": the rows of the journey and a shortcut to the whole journey. */
@Composable
private fun MessageDetailsSheet(m: Msg, isDm: Boolean, area: String, onJourney: () -> Unit, onDismiss: () -> Unit) {
    val p = Palette.c
    val basic = buildList {
        add((if (m.mine) "Sent" else "Received") to time(m.ts))
        if (m.mine) add("Status" to statusText(m.status, !isDm, m.ts, !isDm && Node.isGroup(m.conv.substringAfter(":"))).first.trimStart('✓', '✉', '◷', '⚠', '✕', ' '))
    }
    val rows = basic + detailRows(m, isDm, area).orEmpty()
    Sheet("How it travelled", onDismiss) {
        Group {
            rows.forEachIndexed { i, (k, v) ->
                if (k == "Route" && v.contains(" › ")) Box(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) { RouteLines(v.split(" › "), Type.body) }
                else ListRow(k, trailing = Trailing.Custom {
                    RawText(tr(v), Modifier.widthIn(max = 220.dp), style = Type.body, color = p.textSub, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                })
                if (i < rows.lastIndex) RowDivider()
            }
        }
        if (m.info != null) {
            Spacer(Modifier.height(8.dp))
            Group { ListRow("See the whole journey", sub = tr("Shortcut · You › Tools"), leading = { Tile(Icons.Outlined.Route) }, trailing = Trailing.Shortcut) { onDismiss(); onJourney() } }
        }
    }
}

/** Nickname dialog, from the contact page. */
@Composable
fun NicknameDialog(addr: String, onDone: () -> Unit) {
    var nick by remember { mutableStateOf(Node.nicknames.value[addr] ?: "") }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(tr("Nickname for {0}", friendlyName(Node.label(addr)))) },
        text = { OutlinedTextField(nick, { nick = it }, singleLine = true, label = { Text("Only on this phone") }) },
        confirmButton = { TextButton(onClick = { Node.setNickname(addr, nick); onDone() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

/**
 * How far a file on its way has come, 0..1; -1 = started, no chunk yet;
 * null = not on its way. Outgoing: status "sending done/total"; incoming:
 * the label ends in "receiving N %" (or "receiving…").
 */
private fun fileProgress(m: Msg): Float? {
    if (m.mine) {
        if (!m.status.startsWith("sending")) return null
        val parts = m.status.removePrefix("sending").trim().split("/")
        val done = parts.getOrNull(0)?.toFloatOrNull() ?: return -1f
        val total = parts.getOrNull(1)?.toFloatOrNull()?.takeIf { it > 0f } ?: return -1f
        return if (done <= 0f) -1f else (done / total).coerceIn(0f, 1f)
    }
    if (m.file != null) return null
    val t = m.text
    val i = t.lastIndexOf("receiving")
    if (i < 0) return null
    val pct = t.substring(i + 9).trim().removeSuffix("%").trim().toFloatOrNull() ?: return -1f
    return (pct / 100f).coerceIn(0f, 1f)
}

/** The size in bytes this screen allows a file or picture to have over LoRa. */
private const val LORA_FILE = 8192

/** How a picture goes over LoRa: colour, grey or dots, each with its real size and air time. */
@Composable
private fun PictureChoice(bytes: ByteArray, mime: String, onCancel: () -> Unit, onPick: (ByteArray, String, String) -> Unit) {
    /** One version of a picture to send: title, note, bytes, MIME type and file ending. */
    class Opt(val title: String, val sub: String, val data: ByteArray, val mime: String, val ext: String)
    var opts by remember { mutableStateOf<List<Opt>?>(null) }
    LaunchedEffect(bytes) {
        opts = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            listOfNotNull(
                (if (bytes.size <= LORA_FILE) bytes else Images.shrink(bytes, LORA_FILE))?.let { Opt("Colour", "Best picture", it, if (it === bytes) mime else "image/webp", ".webp") },
                Images.grey(bytes)?.let { Opt("Grey, small", "Fastest; text stays readable", it, "image/webp", ".webp") },
                Images.dots(bytes)?.let { Opt("Dots", "Retro look, best for drawings", it, "image/png", ".png") },
            )
        }
    }
    // Mockup: a sheet "The picture is sent over LoRa" with one row per version: name, size and air time.
    // later: "Full size (only over the internet)" needs to know that the contact is reached over the internet.
    Sheet("The picture is sent over LoRa", onCancel) {
        PageIntro("Smaller arrives sooner and uses less air time.")
        val list = opts
        if (list == null) Hint("Making the small versions…")
        else Group {
            list.forEachIndexed { i, o ->
                val bmp = remember(o) { BitmapFactory.decodeByteArray(o.data, 0, o.data.size) }
                ListRow(tr(o.title) + " " + "%.1f KB".format(o.data.size / 1024f), raw = true,
                    sub = tr("about {0} s air time", Images.loraSecs(o.data.size)) + " · " + tr(o.sub),
                    leading = bmp?.let { b -> {
                        androidx.compose.foundation.Image(b.asImageBitmap(), null, Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).background(androidx.compose.ui.graphics.Color.White),
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            filterQuality = if (o.mime == "image/png") androidx.compose.ui.graphics.FilterQuality.None else androidx.compose.ui.graphics.FilterQuality.Low)
                    } },
                    onClick = { onPick(o.data, o.mime, o.ext) })
                if (i < list.lastIndex) RowDivider(76.dp)
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------------
// The contact page: the name first, how far you can trust it, the route, the address behind a button
// ---------------------------------------------------------------------------------------------------

/** One rounded tile with an icon over a label, used for the actions on contact pages. */
@Composable
internal fun ActionTile(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.heightIn(min = 72.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainer).clickable(onClick = onClick).padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

/** A value at the end of a row, optionally with a status dot in front and a chevron after it (mockup: value + chevron). */
@Composable
private fun ValueChevron(text: String, dot: Dot? = null, chevron: Boolean = true) {
    val p = Palette.c
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        dot?.let { StatusDot(it, 7.dp) }
        RawText(text, style = Type.body, color = p.textSub, maxLines = 1)
        if (chevron) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = p.textSub)
    }
}

/** The top of a contact or repeater page: a big avatar, the name, signal and how they are reached, then the action tiles. */
@Composable
internal fun ContactHeader(avatar: @Composable () -> Unit, title: String, snr: Int?, sub: String, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val p = Palette.c
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        avatar()
        RawText(title, style = Type.topBarTitle.copy(fontSize = 24.sp, lineHeight = 30.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center), color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (snr != null) SignalBadge(snr)
            RawText(sub, style = Type.rowSub, color = p.textSub)
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), content = actions)
    }
}

/** One contact or repeater. The safety number is its own page (opened from the Trust row). */
@Composable
fun ContactPage(addr: String, onBack: () -> Unit, onChat: (String) -> Unit, onManage: (String) -> Unit = {}, onJourney: () -> Unit = {}) {
    var safety by remember(addr) { mutableStateOf(false) }
    BackHandler(safety) { safety = false }
    // A repeater has one page, wherever it is opened from: the repeater page (RepeatersUi.kt / ManageNode.kt).
    val n = Node.nodes.collectAsState().value[addr]
    if (n != null && kindOf(n) == NodeKind.REPEATER) { RepeaterScreen(addr, onBack, onChat, onJourney); return }
    if (safety) SafetyNumberPage(addr, onBack = { safety = false })
    else ContactBody(addr, onBack, onChat, onJourney) { safety = true }
}

/**
 * The contact page of an address: header with Write and Call or Trace, nickname and type, trust, route, position and
 * address.
 */
@Composable
private fun ContactBody(addr: String, onBack: () -> Unit, onChat: (String) -> Unit, onJourney: () -> Unit, onSafety: () -> Unit) {
    val nodes by Node.nodes.collectAsState()
    val nicks by Node.nicknames.collectAsState()
    Node.keys.collectAsState().value
    Node.verified.collectAsState().value
    val traces by Node.traces.collectAsState()
    var naming by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val n = nodes[addr]
    val raw = Node.label(addr)
    val title = friendlyName(raw)
    val trace = traces.firstOrNull { it.dest == addr }
    val repeater = n != null && kindOf(n) == NodeKind.REPEATER
    val snr = snrOf(addr)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Spacer(Modifier.weight(1f))
            FavStar('u', addr)
        }
        ContactHeader(
            avatar = { if (repeater) Tile(Icons.Outlined.CellTower, category = Category.NETWORK, size = 88.dp) else Avatar(avatarTitle(title), addr, 88.dp) },
            title = title, snr = snr,
            // An unnamed repeater already says what it is in the title.
            sub = if (repeater) listOfNotNull(if (isUnnamed(title)) null else kindLabel(n!!), hopsText(n!!.hops) ?: peopleReach(n)).joinToString(" · ") else n?.let { peopleReach(it) } ?: tr("Not heard yet"),
        ) {
            ActionTile(Icons.AutoMirrored.Filled.Chat, "Write", Modifier.width(88.dp)) { onChat("dm:$addr") }
            if (repeater) ActionTile(Icons.Outlined.Route, "Trace", Modifier.width(88.dp)) { Node.trace(addr) }
            else if (dk.maarse.app.Calls.possible()) ActionTile(Icons.Default.Call, "Call", Modifier.width(88.dp)) { dk.maarse.app.Calls.start(addr) }
        }
        val copyAddress = {
            ctx.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Address", addr))
            UndoBar.show("Copied")
        }
        // A repeater never gets here: ContactPage shows RepeaterScreen for it.
        run {
            GroupTitle("About")
            Group {
                val own = n?.name?.takeIf { it.isNotBlank() }
                ListRow("Give a nickname", trailing = Trailing.Custom { ValueChevron(nicks[addr]?.takeIf { it.isNotBlank() } ?: tr("Only you see it")) }, onClick = { naming = true })
                if (n != null) { RowDivider(); ListRow("Type", trailing = Trailing.Value(kindLabel(n))) }
                if (own != null) { RowDivider(); ListRow("Announces as", sub = tr("~ means they chose the name themselves"), trailing = Trailing.Value("~$own")) }
            }
            GroupTitle("Trust")
            val verified = Node.isVerified(addr)
            val changed = Node.keyChanged(addr)
            Group {
                ListRow("Safety number", trailing = Trailing.Custom {
                    ValueChevron(tr(when { changed -> "Changed"; verified -> "Confirmed"; else -> "Not checked" }), if (changed) Dot.BAD else if (verified) Dot.OK else Dot.WARN)
                }, onClick = onSafety)
            }
            GroupTitle("Route")
            Group {
                val reach = n?.let { peopleReach(it) } ?: tr("Not heard yet")
                ListRow("Trace the route", leading = { Tile(Icons.Outlined.Timeline) },
                    sub = if (trace != null) plural(trace.path.size, "hop") + "\n" + tr("Signal out: {0}", trace.out.joinToString(" · ") { d -> "$d dB" }) + "\n" + tr("Signal back: {0}", trace.back.joinToString(" · ") { d -> "$d dB" }) else reach,
                    onClick = { Node.trace(addr) })
                RowDivider()
                ListRow("A message's journey", sub = tr("Shortcut · You › Tools"), leading = { Tile(Icons.Outlined.Route) }, trailing = Trailing.Shortcut, onClick = onJourney)
            }
            n?.takeIf { it.lat != null && it.lon != null }?.let {
                GroupTitle("Position")
                // later: tapping opens the map on this position.
                Group { ListRow(tr("Shared by {0}", title), raw = true, sub = if (it.prec > 0) sharedHowText(it.prec) else "%.4f, %.4f".format(it.lat, it.lon), trailing = Trailing.None) }
            }
            GroupTitle("Address")
            Group { ListRow("Copy full address", trailing = if (SettingsView.advanced) Trailing.Custom { ValueChevron(shortAddr(addr) + "…") } else Trailing.None, onClick = copyAddress) }
        }
    }
    if (naming) NicknameDialog(addr) { naming = false }
}

/** The safety number with a contact (mockup page): compare it with theirs in person or on a call, then mark it confirmed. */
@Composable
private fun SafetyNumberPage(addr: String, onBack: () -> Unit) {
    val p = Palette.c
    val mine by Node.myKey.collectAsState()
    Node.keys.collectAsState().value
    Node.verified.collectAsState().value
    val title = friendlyName(Node.label(addr))
    val num = remember(addr, mine, Node.keys.value[addr]) { Node.safetyNumber(addr) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        SubTopBar("Safety number", onBack)
        when {
            mine == null -> PageIntro("The node has not reported its own key (older firmware?).")
            num == null -> PageIntro("The contact's key is not known yet. Wait for an announce from it.")
            else -> {
                if (Node.keyChanged(addr)) PageIntro("Their security key has changed since you checked. Compare the numbers again before you trust them.")
                PageIntro(tr("Ask {0} to read out the numbers while you are together or on a call where you know the voice. If they match, you are talking to {0} and nobody is listening in.", title))
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(Radius.card).background(p.surface).padding(vertical = 16.dp, horizontal = 8.dp),
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    /** One avatar with a label, for either side of the number comparison. */
                    @Composable fun side(label: String) = Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(p.accentContainer), contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Person, null, tint = p.accent) }
                        Text(label, style = Type.rowSub, color = p.text)
                    }
                    side(tr("Your numbers"))
                    RawText("=", Modifier.padding(horizontal = 14.dp).padding(bottom = 20.dp), style = Type.body.copy(fontSize = 24.sp), color = p.textSub)
                    side(tr("Their numbers"))
                }
                Hint("Equal numbers mean nobody is between you.")
                // 12 groups of 5 digits, 3 per row.
                num.chunked(5).chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                        row.forEach { RawText(it, Modifier.clip(Radius.field).background(p.surface).padding(horizontal = 14.dp, vertical = 12.dp), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, color = p.text) }
                    }
                }
                val ok = Node.isVerified(addr)
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (ok) SecondaryButton("Undo", { Node.setVerified(addr, false) })
                    else PrimaryButton("Yes, the numbers match", { Node.setVerified(addr, true); UndoBar.show("Confirmed") })
                    SecondaryButton("Cancel", onBack)
                }
            }
        }
    }
}
