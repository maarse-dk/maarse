package dk.maarse.app.ui

import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.ui.layout.layout
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.VerticalAlignTop
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.QrCode
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Language
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text as RawText
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dk.maarse.app.Node
import dk.maarse.app.Pages
import dk.maarse.app.tr

/** A star that toggles the favourite of [kind] for [addr]. */
@Composable
fun FavStar(kind: Char, addr: String) {
    Pages.version.collectAsState().value
    val on = Pages.isFav(kind, addr)
    androidx.compose.material3.IconButton(onClick = { Pages.toggleFav(kind, addr) }) {
        Text(if (on) "★" else "☆", style = MaterialTheme.typography.titleLarge,
            color = if (on) Color(0xFFE7A94B) else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { contentDescription = tr(if (on) "Remove from favourites" else "Add to favourites") })
    }
}

/** How the page browser is shown right now. Kept when the phone is turned. */
object PageView {
    /** Whether the page is shown full screen. */
    var full by mutableStateOf(false)
    /** The bar is away because the reader scrolls down. */
    var barHidden by mutableStateOf(false)
}

/**
 * The maarse:// page browser: the bar over a page (hidden while scrolling down or in full screen), loading bar, the
 * page as far as it has come, and the start page when none is open.
 */
@Composable
fun PagesPage(onExit: () -> Unit = {}) {
    // Read here, so every change in Pages redraws this screen.
    @Suppress("UNUSED_VARIABLE") val v = Pages.version.collectAsState().value
    val cur = Pages.url
    // Back walks the pages you visited; with none left, the app's rule takes over (to Chats).
    androidx.activity.compose.BackHandler(Pages.url != null || Pages.history.isNotEmpty()) { Pages.back() }
    // Another page starts with its bar; the start page is never full screen.
    LaunchedEffect(cur) { PageView.barHidden = false; if (cur == null) PageView.full = false }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        if (cur != null && !PageView.full && !PageView.barHidden) {
        PageTopBar(cur, onExit, v)
        if (Pages.loading) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp))
        else androidx.compose.foundation.layout.Spacer(Modifier.height(3.dp))
        androidx.compose.material3.HorizontalDivider()
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            // A page still coming shows what has come so far.
            val partial = cur?.let { if (Pages.markup(it) == null) Pages.partial(it) else null }
            val markup = cur?.let { Pages.markup(it) } ?: partial
            when {
                cur == null -> StartPage(v)
                markup == null -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (Pages.loading) "Loading the page…" else Pages.status.ifEmpty { "This page is not here yet." },
                        style = MaterialTheme.typography.bodyLarge)
                    if (!Pages.loading) OutlinedButton(onClick = { Pages.reload() }) { Text("Try again") }
                }
                else -> {
                  val scroll = rememberScrollState()
                  // Scrolling down hides the bar, scrolling up brings it back. Short pages keep it.
                  LaunchedEffect(scroll) {
                    var last = scroll.value
                    androidx.compose.runtime.snapshotFlow { scroll.value }.collect { y ->
                        if (y > last + 24) { if (scroll.maxValue > 500) PageView.barHidden = true; last = y }
                        else if (y < last - 24 || y == 0) { PageView.barHidden = false; last = y }
                    }
                  }
                  Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (Pages.status.isNotEmpty()) Text(Pages.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    MuPage(markup, cur, v, scroll)
                    if (partial != null) Text("Receiving the rest of the page…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    androidx.compose.foundation.layout.Spacer(Modifier.height(24.dp))
                  }
                }
            }
        }
        // The bar above says where the page came from and when; only loading shows here.
        if (Pages.loading && !PageView.full && !isShort()) StatusBar(cur, v)
    }
    // Full screen: one small button leads back.
    if (PageView.full && cur != null) FilledTonalButton(
        onClick = { PageView.full = false }, Modifier.align(Alignment.BottomCenter).padding(12.dp),
    ) { Text("Leave full screen") }
    }
}

/** The toolbar: back, forward, reload; the address pill; bookmark; home. */
@Composable
// `version` is passed so the bar redraws when Pages changes.
private fun BrowserBar(cur: Pages.Url?, onExit: () -> Unit, @Suppress("UNUSED_PARAMETER") version: Int, startEditing: Boolean = false, onDone: () -> Unit = {}) {
    // Read here too: a child given an unchanged-looking version may be skipped.
    Pages.version.collectAsState().value
    var editing by remember(cur) { mutableStateOf(cur == null || startEditing) }
    LaunchedEffect(editing) { if (!editing && startEditing) onDone() }
    // The keyboard comes only when the reader taps the address, never by itself (it would cover the bar).
    var tapped by remember(cur) { mutableStateOf(startEditing) }
    val full = cur?.toString() ?: ""
    var input by remember(cur) { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(full, androidx.compose.ui.text.TextRange(0, full.length))) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    val title = cur?.let { u -> Pages.markup(u)?.let { Pages.title(it) } }?.ifEmpty { null }
    /** Opens the typed address and leaves editing; blank text does nothing. */
    fun go() { if (input.text.isNotBlank()) { Pages.open(input.text); editing = false } }
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (editing && cur != null) {
            // Typing an address: the field takes the whole bar, like a browser.
            androidx.compose.material3.IconButton(onClick = { editing = false }) {
                Icon(androidx.compose.material.icons.Icons.Default.Close, "Cancel")
            }
        } else {
            androidx.compose.material3.IconButton(onClick = { if (cur != null || Pages.history.isNotEmpty()) Pages.back() else onExit() }) {
                Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, "Back")
            }
            if (!editing) androidx.compose.material3.IconButton(onClick = { Pages.forward() }, enabled = Pages.forwardStack.isNotEmpty()) {
                Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowForward, "Forward")
            }
        }
        // The address pill: the page's title and node when shown; tap to type.
        Row(Modifier.weight(1f).clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surface)
            .clickable { editing = true; tapped = true }.padding(horizontal = 12.dp, vertical = if (editing) 0.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (cur != null && !editing) RouteBadge(Pages.overLora(cur.addr))
            // A locked page: how many may read it.
            val lk = cur?.let { Pages.markup(it) }?.let { muSettings(it).lock } ?: 0
            if (cur != null && !editing && lk > 0) Text("🔒 $lk", style = MaterialTheme.typography.labelMedium, color = Color(0xFFFFCF6B),
                modifier = Modifier.background(Color(0xFF3A2A10), RoundedCornerShape(9.dp)).padding(horizontal = 7.dp, vertical = 2.dp))
            if (editing) {
                androidx.compose.foundation.text.BasicTextField(
                    input, { input = it }, Modifier.weight(1f).padding(vertical = 12.dp).focusRequester(focus), singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = false,
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri),
                    keyboardActions = KeyboardActions(onGo = { go() }),
                    decorationBox = { inner -> Box { if (input.text.isEmpty()) Text("maarse://address/path", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium); inner() } },
                )
                if (input.text.isNotEmpty()) Text("✕", Modifier.clip(RoundedCornerShape(12.dp)).clickable { input = androidx.compose.ui.text.input.TextFieldValue("") }.padding(6.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                // Focus the field (keyboard up, whole address selected) when typing starts.
                androidx.compose.runtime.LaunchedEffect(tapped) { if (tapped) runCatching { focus.requestFocus() } }
            } else Column(Modifier.weight(1f)) {
                RawText(title ?: full, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                if (cur != null) Text(Node.label(cur.addr) + if (cur.path == "index") "" else " / ${cur.path}", maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        when {
            editing -> androidx.compose.material3.IconButton(onClick = { go() }) {
                Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowForward, "Go")
            }
            Pages.loading -> androidx.compose.material3.IconButton(onClick = { Pages.home() }) {
                Icon(androidx.compose.material.icons.Icons.Default.Close, "Stop")
            }
            else -> androidx.compose.material3.IconButton(onClick = { Pages.reload() }) {
                Icon(androidx.compose.material.icons.Icons.Default.Refresh, "Reload")
            }
        }
        if (!editing) {
            if (cur != null) FavStar('p', cur.addr)
            if (cur != null) androidx.compose.material3.IconButton(onClick = { PageView.full = true }) {
                Text("⛶", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { contentDescription = tr("Full screen") })
            }
            androidx.compose.material3.IconButton(onClick = { Pages.home() }) {
                Icon(androidx.compose.material.icons.Icons.Default.Home, "Start page")
            }
        }
    }
}

/**
 * The bar over a Page (mockup R8.2): back, the Pages tile, the title with where it came from and when, the star and ⋮.
 * ⋮ opens the page's sheet; typing an address there turns the bar into the address field.
 */
@Composable
private fun PageTopBar(cur: Pages.Url?, onExit: () -> Unit, version: Int) {
    Pages.version.collectAsState().value
    var editing by remember(cur) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var qr by remember { mutableStateOf(false) }
    var send by remember { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    if (cur == null || editing) { BrowserBar(cur, onExit, version, startEditing = editing, onDone = { editing = false }); return }
    val p = Palette.c
    val title = Pages.markup(cur)?.let { Pages.title(it) }?.ifEmpty { null } ?: (if (cur.path == "index") Node.label(cur.addr) else cur.path)
    val sub = listOfNotNull(hostOf(cur.addr), tr(if (Pages.overLora(cur.addr)) "over LoRa" else "direct"),
        if (Pages.pageBytes > 0 && !Pages.loading) tr("fetched {0}", java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(Pages.pageAt))) else if (Pages.loading) tr("fetching…") else null).joinToString(" · ")
    Row(Modifier.fillMaxWidth().background(p.bg).heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.IconButton(onClick = { if (Pages.history.isNotEmpty()) Pages.back() else Pages.home() }) {
            Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, tr("Back"))
        }
        Tile(Icons.Outlined.Description, Category.PAGES)
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            RawText(title, style = Type.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = p.text, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            RawText(sub, style = Type.rowSub, color = p.textSub, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        FavStar('p', cur.addr)
        androidx.compose.material3.IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, tr("More")) }
    }
    val link = cur.toString()
    if (menu) Sheet(title, { menu = false }, rawTitle = true) {
        Group {
            ListRow("Copy link", leading = { Tile(Icons.Outlined.ContentCopy) }, trailing = Trailing.None, onClick = { menu = false; copy(ctx, "Page address", link) }); RowDivider(60.dp)
            ListRow("Show QR code", sub = tr("Let others scan the address"), leading = { Tile(Icons.Outlined.QrCode) }, onClick = { menu = false; qr = true }); RowDivider(60.dp)
            ListRow("Send in a chat", sub = tr("Choose a conversation"), leading = { Tile(androidx.compose.material.icons.Icons.AutoMirrored.Outlined.Send) }, onClick = { menu = false; send = true }); RowDivider(60.dp)
            ListRow("Save offline", sub = tr("Can be opened without a connection"), leading = { Tile(androidx.compose.material.icons.Icons.Outlined.DownloadForOffline) },
                trailing = Trailing.Toggle(Pages.isOffline(cur)) { if (it && !Pages.setOffline(cur, true)) UndoBar.show(tr("It is saved when you open it with a connection")) else if (!it) Pages.setOffline(cur, false) }); RowDivider(60.dp)
            ListRow("Fetch again", leading = { Tile(androidx.compose.material.icons.Icons.Default.Refresh) }, trailing = Trailing.None, onClick = { menu = false; Pages.reload() }); RowDivider(60.dp)
            ListRow("Full screen", leading = { Tile(Icons.Outlined.Fullscreen) }, trailing = Trailing.None, onClick = { menu = false; PageView.full = true }); RowDivider(60.dp)
            ListRow("Open an address", leading = { Tile(Icons.Outlined.Edit) }, trailing = Trailing.None, onClick = { menu = false; editing = true }); RowDivider(60.dp)
            ListRow("Start page", leading = { Tile(androidx.compose.material.icons.Icons.Default.Home) }, trailing = Trailing.None, onClick = { menu = false; Pages.home() })
        }
        androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
    }
    if (qr) PageQrDialog(title, link) { qr = false }
    if (send) PageSendSheet(title, link) { send = false }
}

/** The QR code of a Page's address. */
@Composable
internal fun PageQrDialog(title: String, link: String, onClose: () -> Unit) {
    val p = Palette.c
    val bmp = remember(link) { qrBitmap(link) }
    AlertDialog(onDismissRequest = onClose, confirmButton = { androidx.compose.material3.TextButton(onClose) { Text("Close") } },
        title = { RawText(title) }, text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                androidx.compose.foundation.Image(bmp.asImageBitmap(), tr("QR code"), Modifier.size(240.dp))
                val address = @Composable { RawText(link, style = Type.rowSub, color = p.textSub, fontFamily = FontFamily.Monospace) }
                if (SettingsView.advanced) address() else Fold2("Details") { address() }
            }
        })
}

/** The text sent for a Page: its title and address, cut so that it fits in one message. */
internal fun pageMessage(title: String, link: String, maxBytes: Int): String {
    var t = title.trim()
    while (t.isNotEmpty() && "$t $link".toByteArray().size > maxBytes) t = t.dropLast(1).trimEnd()
    return if (t.isEmpty()) link else "$t $link"
}

/** "Send in a chat": the conversations, newest first; a tap sends the Page's title and address there. */
@Composable
internal fun PageSendSheet(title: String, link: String, onClose: () -> Unit) {
    // Conversations you can send to: not your own devices and not an empty address.
    val person = Node.person.collectAsState().value
    val me = Node.me.collectAsState().value
    val own = buildSet { me?.addr?.let { add(it) }; person?.let { p -> add(p.person); p.devices.forEach { add(it.first) } } }
    val chats = chatItems().filter { it.mc == null && (it.key.startsWith("ch:") || it.key.substringAfter(":").let { a -> a !in own && usableAddr(a) }) }
    var search by rememberSaveable { mutableStateOf("") }
    val want = search.trim().lowercase()
    val found = chats.filter { want.isEmpty() || it.title.lowercase().contains(want) }.sortedBy { isUnnamed(it.title) }
    var ask by remember { mutableStateOf<ChatItem?>(null) }
    /** Sends the Page's title and address to a conversation, closes the sheet and says how it went. */
    fun sendTo(c: ChatItem) {
        val err = Node.sendText(c.key, pageMessage(title, link, Node.maxText(c.key)))
        onClose()
        UndoBar.show(if (err == null) tr("Sent to {0}", c.title) else tr(err))
    }
    // A channel is read by many: ask before the Page goes there.
    ask?.let { c -> ConfirmDialog(tr("Send to {0}?", c.title), tr("Everyone in the channel will see it."), "Send", { ask = null; sendTo(c) }, { ask = null },
        rawTitle = true, icon = Icons.Outlined.Share) }
    Sheet("Send in a chat", onClose) {
        if (chats.isEmpty()) Text("No conversations yet", Modifier.padding(16.dp), style = Type.rowSub, color = Palette.c.textSub)
        else {
            if (chats.size > 8) SearchField(search, { search = it }, tr("Search by name"), Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            NamedFirstGroup(found, unnamed = { isUnnamed(it.title) }, keep = { false }, stateKey = "page-send", open = want.isNotEmpty()) { c, last ->
                val (name, code) = listName(c.title)
                val kind = if (!c.key.startsWith("ch:")) tr("Person") else if (Node.isGroup(c.key.substringAfter(":"))) tr("Private group") else tr("Channel")
                ListRow(name, raw = true, sub = listOfNotNull(kind, code).joinToString(" · "), leading = { ConvAvatar(c, 40.dp) }, trailing = Trailing.None, onClick = {
                    if (c.key.startsWith("ch:")) ask = c else sendTo(c)
                })
                if (!last) RowDivider(66.dp)
            }
        }
        androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
    }
}

/** A badge saying "LoRa" or "Net", each in its own colour. */
@Composable
private fun RouteBadge(lora: Boolean) {
    Text(if (lora) "LoRa" else "Net", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
        // Amber means "waiting"; a slow route is only information.
        color = if (lora) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.primary,
        modifier = Modifier.clip(RoundedCornerShape(6.dp))
            .background(if (lora) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 6.dp, vertical = 2.dp))
}

/** The bottom bar: route, size and when the page was fetched. */
@Composable
private fun StatusBar(cur: Pages.Url?, @Suppress("UNUSED_PARAMETER") version: Int) {
    // Read here too: a child given an unchanged-looking version may be skipped.
    Pages.version.collectAsState().value
    if (cur == null) return
    val text = when {
        Pages.loading -> tr("Loading from {0}…", Node.label(cur.addr))
        Pages.pageBytes > 0 -> tr(if (Pages.overLora(cur.addr)) "Over LoRa · {0} bytes · fetched {1}" else "Over the internet · {0} bytes · fetched {1}",
            Pages.pageBytes.toString(), java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(Pages.pageAt)))
        else -> ""
    }
    if (text.isEmpty()) return
    Text(text, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 14.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * The start of Explore: the search (Pages or an address), the favourites as cards, and the Pages announced now.
 * The search opens its own view with the pages visited last.
 */
@Composable
private fun StartPage(@Suppress("UNUSED_PARAMETER") version: Int) {
    // Read here too: a child given an unchanged-looking version may be skipped.
    Pages.version.collectAsState().value
    val nodes = Node.nodes.value
    var searching by PagesSearchState.on
    var readGuide by rememberSaveable { mutableStateOf(false) }
    // Never hex as a title: the announced title, the node's name, or "Unnamed".
    fun name(a: String) = plainSiteText(Pages.siteTitle(a).ifEmpty { Pages.siteName(a).let { if (it.isEmpty()) tr("Unnamed") else "~$it" } })
    if (searching) { PagesSearch(::name) { searching = false }; return }
    val p = Palette.c
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().height(48.dp).clip(Radius.field).background(p.field)
                .clickable { searching = true }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(androidx.compose.material.icons.Icons.Default.Search, null, tint = p.textSub)
            Text("Search Pages, or type an address", style = Type.body, color = p.textSub, maxLines = 1)
        }
        val favs = Pages.favPages.toList()
        val feedChoice = Node.prefs.pagesFeed
        val feed = Pages.sharing.filter { it !in favs && !Pages.isHidden(it) }.filter { feedChoice == "all" || (feedChoice == "favs" && Node.nodes.value[it]?.person == true) }
        if (favs.isEmpty() && Pages.sharing.isEmpty()) {
            EmptyScene(Scene.PAGE, "No Pages yet", "Pages show up here when a device nearby announces them. Over radio that happens every few hours, over the internet every ten minutes.",
                button = tr("Get started with Pages"), onButton = { readGuide = true })
            if (readGuide) FullGuide { PagesReadGuide { readGuide = false } }
            return@Column
        }
        GroupTitle("Favourites")
        if (favs.isEmpty()) Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(Radius.card).background(p.surface).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(androidx.compose.material.icons.Icons.Outlined.StarOutline, null, tint = p.textSub)
            Text("Tap the star by a Page to keep it here.", style = Type.rowSub, color = p.textSub)
        } else Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            favs.forEach { a -> FavCard(name(a), Node.label(a), a) { Pages.open("maarse://$a/") } }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The dot sits right after the words.
            GroupTitle("Announced now", Modifier.layout { m, c -> val t = m.measure(c.copy(minWidth = 0)); layout((t.width - 24.dp.roundToPx()).coerceAtLeast(0), t.height) { t.place(0, 0) } })
            if (feed.isNotEmpty()) Box(Modifier.padding(top = 14.dp).size(7.dp).clip(CircleShape).background(p.ok))
        }
        if (readGuide) FullGuide { PagesReadGuide { readGuide = false } }
        if (feedChoice == "off") Text("Turned off under Pages settings.", Modifier.padding(horizontal = 32.dp), style = Type.rowSub, color = p.textSub)
        else if (feed.isEmpty()) EmptyScene(Scene.SEARCH, "Nothing announced right now", "New Pages show here as soon as a device announces them.")
        else Group {
            feed.forEachIndexed { i, a ->
                PageRow(name(a), listOfNotNull(hostOf(a), nodes[a]?.hops?.let { h -> hopsPlain(h.coerceAtLeast(0)) }).joinToString(" · "), a, last = i == feed.lastIndex) { Pages.open("maarse://$a/") }
            }
        }
        // New to Pages (no favourites yet): the guide is one tap away.
        if (favs.isEmpty()) Group(Modifier.padding(top = 16.dp)) {
            ListRow("Get started with Pages", sub = tr("What Pages are, and how to open one"), leading = { Tile(androidx.compose.material.icons.Icons.Outlined.Language) }, onClick = { readGuide = true })
        }
    }
}

/** Whether the page search is on. */
object PagesSearchState { val on = mutableStateOf(false) }

/** The host of a Page by name; null when only its address is known. */
private fun hostOf(a: String): String? = Node.label(a).takeUnless { Regex("[0-9a-f]{8,}").matches(it) }?.let {
    // An unnamed host is "Server 4391": the Page has its own title, so it must not read as a second thing.
    val (title, code) = listName(it)
    if (code != null) tr("Server {0}", code) else plainSiteText(title)
}

/** The small picture of a Page: its first letter on a colour made from its address. */
@Composable
private fun PageThumb(title: String, addr: String, size: androidx.compose.ui.unit.Dp) {
    Box(Modifier.size(size).clip(Radius.tile).background(avatarColor(addr)), contentAlignment = Alignment.BottomStart) {
        Column(Modifier.padding(size / 8), verticalArrangement = Arrangement.spacedBy(size / 24)) {
            RawText(title.trimStart('~').take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value / 3).sp)
            Box(Modifier.width(size / 2).height(size / 20).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.5f)))
            Box(Modifier.width(size / 3).height(size / 20).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.35f)))
        }
    }
}

/** A favourite Page as a card; tap opens it, a long press shows its actions. */
@Composable
private fun FavCard(title: String, host: String, addr: String, onClick: () -> Unit) {
    val p = Palette.c
    var actions by remember { mutableStateOf(false) }
    if (actions) PageActions(title, addr) { actions = false }
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    Column(Modifier.width(140.dp).clip(Radius.card).background(p.surface).combinedClickable(onClick = onClick, onLongClick = { actions = true }).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box {
            PageThumb(title, addr, 124.dp)
            Icon(androidx.compose.material.icons.Icons.Filled.Star, null, Modifier.align(Alignment.TopEnd).padding(6.dp).size(20.dp), tint = p.accent)
        }
        RawText(title, style = Type.rowTitle.copy(fontWeight = FontWeight.Bold), color = p.text, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        RawText(host, style = Type.rowSub, color = p.textSub, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/** A row for a Page with picture, host line and star; tap opens it, a long press shows its actions. */
@Composable
private fun PageRow(title: String, sub: String, addr: String, last: Boolean, onClick: () -> Unit) {
    var actions by remember { mutableStateOf(false) }
    // A long press opens the mockup's actions sheet for the Page.
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    ListRow(title, Modifier.combinedClickable(onClick = onClick, onLongClick = { actions = true }), sub = sub, raw = true,
        leading = { PageThumb(title, addr, 44.dp) }, trailing = Trailing.Custom { FavStar('p', addr) })
    if (!last) RowDivider(74.dp)
    if (actions) PageActions(title, addr) { actions = false }
}

/** The sheet for one Page: open, favourite, keep offline, move first, share, hide. */
@Composable
private fun PageActions(title: String, addr: String, onClose: () -> Unit) {
    Pages.version.collectAsState().value
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val site = Pages.Url(addr, "index")
    val link = "maarse://$addr/"
    var share by remember { mutableStateOf(false) }
    var qr by remember { mutableStateOf(false) }
    var send by remember { mutableStateOf(false) }
    val I = androidx.compose.material.icons.Icons.Outlined
    Sheet(title, onClose, rawTitle = true) {
        Group {
            ListRow("Open", leading = { Tile(I.Language) }, trailing = Trailing.None, onClick = { onClose(); Pages.open(link) })
            RowDivider(60.dp)
            ListRow("Favourite", sub = tr("At the top in Explore"), leading = { Tile(I.StarOutline) }, trailing = Trailing.Toggle(Pages.isFav('p', addr)) { Pages.toggleFav('p', addr) })
            RowDivider(60.dp)
            ListRow("Save offline", sub = tr("Can be opened without a connection"), leading = { Tile(I.DownloadForOffline) }, trailing = Trailing.Toggle(Pages.isOfflineSite(addr)) { if (it && !Pages.setOffline(site, true)) UndoBar.show(tr("It is saved when you open it with a connection")) else if (!it) Pages.setOffline(site, false) })
            if (Pages.isFav('p', addr)) {
                RowDivider(60.dp)
                ListRow("Move first among favourites", leading = { Tile(I.VerticalAlignTop) }, trailing = Trailing.None, onClick = { Pages.moveFavFirst(addr); onClose(); UndoBar.show("Moved first") })
            }
            RowDivider(60.dp)
            ListRow("Share", sub = tr("Link, QR code or chat"), leading = { Tile(I.Share) }, onClick = { share = true })
        }
        androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
        Group {
            ListRow("Not interested", sub = tr("Hide it from Announced now"), leading = { Tile(I.VisibilityOff, danger = true) }, trailing = Trailing.None, titleColor = Palette.c.bad, onClick = {
                Pages.hide(addr); onClose()
                UndoBar.show("Hidden from Announced now") { Node.prefs.hiddenPages = Node.prefs.hiddenPages - addr; Pages.version.value++ }
            })
        }
        androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
    }
    if (share) Sheet("Share", { share = false }) {
        Group {
            ListRow("Copy link", leading = { Tile(I.ContentCopy) }, trailing = Trailing.None, onClick = { share = false; onClose(); copy(ctx, "Page address", link) }); RowDivider(60.dp)
            ListRow("Show QR code", sub = tr("Let others scan the address"), leading = { Tile(I.QrCode) }, onClick = { qr = true }); RowDivider(60.dp)
            ListRow("Send in a chat", sub = tr("Choose a conversation"), leading = { Tile(androidx.compose.material.icons.Icons.AutoMirrored.Outlined.Send) }, onClick = { send = true })
        }
        androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
    }
    if (qr) PageQrDialog(title, link) { qr = false }
    if (send) PageSendSheet(title, link) { send = false; share = false; onClose() }
}

/**
 * Search in Pages: filters the favourite and sharing Pages by name and address; a typed address gets a row that opens
 * it. Empty, it shows the Pages visited last.
 */
@Composable
private fun PagesSearch(name: (String) -> String, onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    var q by rememberSaveable { mutableStateOf("") }
    val p = Palette.c
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) { Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = p.text) }
            Box(Modifier.weight(1f)) { SearchField(q, { q = it }, "Search Pages, or type an address", compact = true, focus = true) }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            val t = q.trim()
            val isAddress = t.startsWith("maarse://", ignoreCase = true) || Regex("[0-9a-fA-F]{32}(/.*)?").matches(t)
            when {
                t.isEmpty() -> {
                    if (Pages.recent.isEmpty()) EmptyScene(Scene.SEARCH, "Search in Pages", "Search titles and hosts. An address starts with maarse://.")
                    else {
                        GroupTitle("Recently visited")
                        Group {
                            Pages.recent.forEachIndexed { i, (u, title) ->
                                PageRow(title.ifEmpty { name(u.addr) }, listOfNotNull(hostOf(u.addr), Node.nodes.value[u.addr]?.hops?.let { h -> hopsPlain(h.coerceAtLeast(0)) }).joinToString(" · ").ifEmpty { tr("Visited earlier") }, u.addr, last = i == Pages.recent.lastIndex) { Pages.open(u.toString()) }
                            }
                        }
                        Text("Search titles and hosts.", Modifier.padding(horizontal = 32.dp, vertical = 8.dp), style = Type.rowSub, color = p.textSub)
                    }
                }
                isAddress -> {
                    GroupTitle("Address")
                    Group { ListRow("Open the address", sub = t, leading = { Tile(androidx.compose.material.icons.Icons.Outlined.Language) }, onClick = { Pages.open(t) }) }
                }
                else -> {
                    val all = (Pages.favPages + Pages.sharing).distinct().filter { a -> listOf(name(a), Node.label(a), a).any { it.contains(t, ignoreCase = true) } }
                    if (all.isEmpty()) EmptyScene(Scene.SEARCH, "Nothing found", tr("No Page is called \"{0}\".", t))
                    else {
                        GroupTitle(plural(all.size, "result"))
                        Group { all.forEachIndexed { i, a -> PageRow(name(a), hostOf(a) ?: "", a, last = i == all.lastIndex) { Pages.open("maarse://$a/") } } }
                    }
                }
            }
        }
    }
}

/** Settings for Pages: what Explore shows under Announced now, and clearing the pages visited last. */
@Composable
fun PagesSettingsPage() {
    var feed by remember { mutableStateOf(Node.prefs.pagesFeed) }
    var clear by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        GroupTitle("What do you want to see under Announced now?")
        val opts = listOf(Triple("all", "Everyone nearby", "Every Page announced within reach"), Triple("favs", "Only from favourites and contacts", "Fewer, from people you know"), Triple("off", "Off", "Announced now is not shown"))
        Group {
            opts.forEachIndexed { i, (v, t, sub) ->
                ListRow(t, sub = tr(sub), trailing = Trailing.Radio(feed == v), onClick = { feed = v; Node.prefs.pagesFeed = v; Pages.version.value++ })
                if (i < opts.lastIndex) RowDivider(16.dp)
            }
        }
        var auto by remember { mutableStateOf(Node.prefs.pagesAutoOffline) }
        var notify by remember { mutableStateOf(Node.prefs.pagesNotify) }
        Group {
            ListRow("Keep new versions of favourites offline", sub = tr("Kept when you open them, so they work without a connection"), trailing = Trailing.Toggle(auto) { auto = it; Node.prefs.pagesAutoOffline = it })
            RowDivider(16.dp)
            ListRow("Notify me about new Pages", sub = tr("When a favourite or a contact starts sharing Pages"), trailing = Trailing.Toggle(notify) { notify = it; Node.prefs.pagesNotify = it })
        }
        androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
        Pages.version.collectAsState().value
        val hidden = Pages.hiddenCount()
        Group {
            if (hidden > 0) ListRow("Show hidden Pages again", sub = tr("Hidden: {0}", hidden), trailing = Trailing.None, onClick = { Pages.showHidden(); UndoBar.show("Hidden Pages are shown again") })
            else ListRow("Hidden Pages", trailing = Trailing.Value(tr("None")))
        }
        if (Pages.recent.isNotEmpty()) DestructiveButton("Clear recent Pages", { clear = true }, Modifier.padding(top = 16.dp))
    }
    if (clear) ConfirmDialog("Clear recent Pages?", "The list of Pages you have opened is emptied. The Pages themselves are not touched.", "Clear",
        onConfirm = { Pages.recent.clear(); Pages.version.value++; clear = false }, onDismiss = { clear = false })
}

/** A picture line: caption, source and an optional style word, where "!" marks a forced style. */
private val PIC_LINE = Regex("""^!\[([^\]]*)\]\(([^)\s]+)(?:\s+"(grey|dots|colour|color)(!?)")?\)\s*$""")

/** One block of a page, parsed from the markup. */
internal sealed class Block {
    /** A paragraph of a page, possibly centred. */
    data class Para(val text: String, val centre: Boolean = false) : Block()
    /** A heading with its level. */
    data class Heading(val level: Int, val text: String, val centre: Boolean) : Block()
    /** A list item. */
    data class Item(val text: String) : Block()
    /** Quote lines in a row; with a colour it is a callout box (`>!red …`). */
    data class Quote(val lines: List<String>, val colour: String?) : Block()
    /** A code block. */
    data class Code(val text: String) : Block()
    /** A picture with its caption, source, style and whether the style was forced. */
    data class Pic(val caption: String, val src: String, val style: String, val forced: Boolean) : Block()
    /** A pipe table; `aligns` is 0 left, 1 centre, 2 right per column. */
    data class Table(val head: List<String>?, val aligns: List<Int>, val rows: List<List<String>>) : Block()
    /** A horizontal line. */
    data object Rule : Block()
}

private val HEADING = Regex("""^(#{1,3})\s+(.*)$""")
private val ITEM = Regex("""^\s*[-*]\s+(.*)$""")
private val RULE = Regex("""^---+\s*$""")
private val TABLE_ROW = Regex("""^\s*\|""")
private val TABLE_SEP = Regex("""^:?-+:?$""")
private val CELL_SPLIT = Regex("""(?<!\\)\|""")
/** A centred line: `-> text <-`. */
private val CENTRE = Regex("""^->\s*(.*?)\s*<-\s*$""")
/** A quote line; `>!colour` starts a coloured box (callout). */
private val QUOTE = Regex("""^>(?:!([a-z]+)(?=\s|$))?\s?(.*)$""")

/** Page colours: text colour and soft background, light and dark. */
private class PageColour(val fgLight: Long, val bgLight: Long, val fgDark: Long, val bgDark: Long)
private val PAGE_COLOURS = mapOf(
    "red" to PageColour(0xFFB3261E, 0xFFFBDAD6, 0xFFFF8A80, 0xFF4A1D1A),
    "orange" to PageColour(0xFFB55400, 0xFFFDE2C8, 0xFFFFB46B, 0xFF4A2C10),
    "yellow" to PageColour(0xFF8A6A00, 0xFFFFF0A8, 0xFFFFD95A, 0xFF443A0E),
    "green" to PageColour(0xFF2E7D32, 0xFFD6EFD8, 0xFF7FD68A, 0xFF1B3A1F),
    "blue" to PageColour(0xFF1F5FBF, 0xFFDBE6FB, 0xFF8AB4FF, 0xFF1B2B4A),
    "purple" to PageColour(0xFF7A3DB0, 0xFFEBDCF7, 0xFFCDA2FF, 0xFF34234A),
    "grey" to PageColour(0xFF5F6B66, 0xFFE4E9E6, 0xFFA3AFA9, 0xFF2B3430),
)
/** The colours for a colour name ("gray" counts as grey), or null. */
private fun pageColour(name: String?): PageColour? = PAGE_COLOURS[if (name == "gray") "grey" else name]

/** Splits pipe-table lines into a header (when the second row is `|---|:--:|`), alignments and rows. */
internal fun parseTable(lines: List<String>): Block.Table {
    /** The cells of one pipe-table line, with `\|` kept as a pipe. */
    fun cells(l: String): List<String> {
        var s = l.trim().removePrefix("|")
        if (s.endsWith("|") && !s.endsWith("\\|")) s = s.dropLast(1)
        return s.split(CELL_SPLIT).map { it.trim().replace("\\|", "|") }
    }
    var rows = lines.map(::cells)
    var head: List<String>? = null
    var aligns = emptyList<Int>()
    if (rows.size > 1 && rows[1].all { TABLE_SEP.matches(it) }) {
        aligns = rows[1].map { if (it.endsWith(":")) (if (it.startsWith(":")) 1 else 2) else 0 }
        head = rows[0]
        rows = rows.drop(2)
    }
    val n = minOf(20, maxOf(head?.size ?: 0, rows.maxOfOrNull { it.size } ?: 0)).coerceAtLeast(1)
    /** A row padded or cut to the table's number of columns. */
    fun fit(r: List<String>) = List(n) { r.getOrElse(it) { "" } }
    return Block.Table(head?.let(::fit), List(n) { aligns.getOrElse(it) { 0 } }, rows.map(::fit))
}

/** Splits page markup into blocks; only the unused `Markup` renderer calls it (pages are drawn by `muParse`). */
private fun parseMarkup(markup: String): List<Block> {
    val out = mutableListOf<Block>()
    val para = StringBuilder()
    var table: MutableList<String>? = null
    var quote: MutableList<String>? = null
    var quoteColour: String? = null
    /** Ends the paragraph, table and quote being collected and adds them as blocks. */
    fun flush() {
        if (para.isNotEmpty()) { out += Block.Para(para.toString()); para.clear() }
        table?.let { out += parseTable(it); table = null }
        quote?.let { out += Block.Quote(it, quoteColour); quote = null }
    }
    var code: MutableList<String>? = null
    for (line in markup.replace("\r", "").split("\n")) {
        val c = code
        if (c != null) {
            if (line.startsWith("```")) { out += Block.Code(c.joinToString("\n")); code = null } else c += line
            continue
        }
        if (table != null && !TABLE_ROW.containsMatchIn(line)) flush()
        val h = HEADING.find(line)
        val pic = PIC_LINE.find(line)
        val item = ITEM.find(line)
        val q = QUOTE.find(line)
        val centre = CENTRE.find(line)
        when {
            line.startsWith("```") -> { flush(); code = mutableListOf() }
            h != null -> {
                flush()
                val hc = CENTRE.find(h.groupValues[2])
                out += Block.Heading(h.groupValues[1].length, hc?.groupValues?.get(1) ?: h.groupValues[2], hc != null)
            }
            line.isBlank() -> flush()
            line.startsWith("@title ") -> {}
            RULE.matches(line) -> { flush(); out += Block.Rule }
            pic != null -> { flush(); out += Block.Pic(pic.groupValues[1], pic.groupValues[2], pic.groupValues[3], pic.groupValues[4] == "!") }
            TABLE_ROW.containsMatchIn(line) -> { if (table == null) { flush(); table = mutableListOf() }; table!! += line }
            item != null -> { flush(); out += Block.Item(item.groupValues[1]) }
            q != null -> {
                // Quote lines in a row make one box; `>!colour` starts a new, coloured one.
                val colour = q.groupValues[1]
                if (quote == null || colour.isNotEmpty()) { flush(); quote = mutableListOf(); quoteColour = pageColour(colour)?.let { colour } }
                quote!! += q.groupValues[2]
            }
            centre != null -> { flush(); out += Block.Para(centre.groupValues[1], centre = true) }
            else -> {
                quote?.let { out += Block.Quote(it, quoteColour); quote = null }
                if (para.isNotEmpty()) para.append(' '); para.append(line.trim())
            }
        }
    }
    code?.let { out += Block.Code(it.joinToString("\n")) }
    flush()
    return out
}

/** The older page renderer: draws the blocks of `parseMarkup`; nothing calls it now. */
@Composable
private fun Markup(markup: String, base: Pages.Url, version: Int) {
    // Read here too: a child given an unchanged-looking version may be skipped.
    Pages.version.collectAsState().value
    val blocks = remember(markup) { parseMarkup(markup) }
    val body = MaterialTheme.typography.bodyLarge
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (b in blocks) when (b) {
            is Block.Para -> if (b.centre) Inline(b.text, base, body, align = TextAlign.Center, modifier = Modifier.fillMaxWidth()) else Inline(b.text, base, body)
            is Block.Heading -> Inline(b.text, base, when (b.level) { 1 -> MaterialTheme.typography.headlineSmall; 2 -> MaterialTheme.typography.titleLarge; else -> MaterialTheme.typography.titleMedium }, bold = true,
                align = if (b.centre) TextAlign.Center else null, modifier = if (b.centre) Modifier.fillMaxWidth() else Modifier)
            is Block.Item -> Row { Text("•  "); Inline(b.text, base, body) }
            is Block.Quote -> {
                val pc = pageColour(b.colour)
                if (pc == null) Box(Modifier.padding(start = 8.dp).background(MaterialTheme.colorScheme.surfaceContainer).padding(8.dp)) { Inline(b.lines.joinToString("\n"), base, body) }
                else {
                    val dark = pageDark()
                    val bar = Color(if (dark) pc.fgDark else pc.fgLight)
                    Box(Modifier.fillMaxWidth().background(Color(if (dark) pc.bgDark else pc.bgLight), RoundedCornerShape(topEnd = 6.dp, bottomEnd = 6.dp))
                        .drawBehind { drawRect(bar, size = androidx.compose.ui.geometry.Size(3.dp.toPx(), size.height)) }
                        .padding(start = 13.dp, end = 10.dp, top = 6.dp, bottom = 6.dp)) { Inline(b.lines.joinToString("\n"), base, body) }
                }
            }
            is Block.Table -> PageTable(b, base)
            is Block.Code -> CodeBlock(b.text)
            is Block.Pic -> Picture(b.caption, b.src, b.style, base, version, b.forced)
            Block.Rule -> HorizontalDivider()
        }
    }
}

/** Whether the theme's surface is dark. */
@Composable
private fun pageDark() = MaterialTheme.colorScheme.surface.luminance() < 0.5f

/** A pipe table. Columns get their natural width when the table fits the screen,
 *  else they share the width like a browser does (text wraps), and when even the
 *  longest words do not fit, the table scrolls sideways on its own, never the page. */
@Composable
internal fun PageTable(t: Block.Table, base: Pages.Url, cell: (@Composable (String, Boolean, TextAlign) -> Unit)? = null) {
    val line = MaterialTheme.colorScheme.outlineVariant
    val headBg = MaterialTheme.colorScheme.surfaceContainer
    val n = t.aligns.size
    val rows = listOfNotNull(t.head) + t.rows
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val avail = constraints.maxWidth
        Box(Modifier.horizontalScroll(rememberScrollState())) {
            androidx.compose.ui.layout.Layout(content = {
                rows.forEachIndexed { r, row ->
                    val head = t.head != null && r == 0
                    row.forEachIndexed { i, text ->
                        Box((if (head) Modifier.background(if (cell != null) Color(0x22888888) else headBg) else Modifier).border(0.5.dp, if (cell != null) Color(0x66888888) else line).padding(horizontal = 8.dp, vertical = 4.dp)) {
                            val al = when (t.aligns[i]) { 1 -> TextAlign.Center; 2 -> TextAlign.End; else -> TextAlign.Start }
                            // The page's own renderer (its colours), or the plain one.
                            if (cell != null) cell(text, head, al)
                            else Inline(text, base, MaterialTheme.typography.bodyMedium, bold = head, modifier = Modifier.fillMaxWidth(), align = al)
                        }
                    }
                }
            }) { ms, _ ->
                val count = ms.size / n
                val nat = IntArray(n); val min = IntArray(n)
                ms.forEachIndexed { k, m ->
                    nat[k % n] = maxOf(nat[k % n], m.maxIntrinsicWidth(androidx.compose.ui.unit.Constraints.Infinity))
                    min[k % n] = maxOf(min[k % n], m.minIntrinsicWidth(androidx.compose.ui.unit.Constraints.Infinity))
                }
                val sn = nat.sum(); val sm = min.sum()
                val w = when {
                    sn <= avail -> nat
                    sm >= avail -> min
                    else -> IntArray(n) { min[it] + ((nat[it] - min[it]).toLong() * (avail - sm) / (sn - sm)).toInt() }
                }
                val h = IntArray(count) { r -> (0 until n).maxOf { i -> ms[r * n + i].maxIntrinsicHeight(w[i]) } }
                val ps = ms.mapIndexed { k, m -> m.measure(androidx.compose.ui.unit.Constraints.fixed(w[k % n], h[k / n])) }
                layout(w.sum(), h.sum()) {
                    var y = 0
                    for (r in 0 until count) {
                        var x = 0
                        for (i in 0 until n) { ps[r * n + i].place(x, y); x += w[i] }
                        y += h[r]
                    }
                }
            }
        }
    }
}

/**
 * A code or ASCII art block: the font shrinks to fit the longest line, down to a minimum, then the block scrolls
 * sideways.
 */
@Composable
internal fun CodeBlock(t: String) {
    // ASCII art and tables keep their lines: the font shrinks so the longest
    // line fits the screen (down to a readable minimum), then it scrolls.
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainer)) {
        val longest = t.lines().maxOfOrNull { it.length }?.coerceAtLeast(1) ?: 1
        val density = androidx.compose.ui.platform.LocalDensity.current
        val widthPx = with(density) { (maxWidth - 20.dp).toPx() }
        val fitSp = with(density) { (widthPx / (longest * 0.75f)).toSp().value }
        val size = fitSp.coerceIn(6.5f, 13f)
        RawText(t, fontFamily = FontFamily.Monospace, fontSize = androidx.compose.ui.unit.TextUnit(size, androidx.compose.ui.unit.TextUnitType.Sp),
            lineHeight = androidx.compose.ui.unit.TextUnit(size * 1.25f, androidx.compose.ui.unit.TextUnitType.Sp),
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(10.dp), softWrap = false)
    }
}

/**
 * Inline markup: `code`, **bold**, ~~struck~~, *italic*, {red:colour}, {!red:highlight} and [text](link). Bold,
 * struck, italic and colour may hold other inline markup; an unknown colour is plain text.
 */
private val INLINE = Regex("""`([^`]+)`|\*\*(.+?)\*\*|~~(.+?)~~|\*([^*\s](?:[^*]*[^*\s])?)\*|\{(!?)([a-z]+):([^{}]+)\}|\[([^\]]+)\]\(([^)\s]+)\)""")
private val LINK_OUT = Regex("^https?://", RegexOption.IGNORE_CASE)

/**
 * Appends a line of the older inline markup with styles and page links; nesting deeper than 4 is appended as plain
 * text.
 */
private fun AnnotatedString.Builder.inline(text: String, base: Pages.Url, accent: Color, ink: Color, dark: Boolean, depth: Int = 0) {
    if (depth > 4) { append(text); return }
    var last = 0
    for (m in INLINE.findAll(text)) {
        append(text.substring(last, m.range.first))
        val g = m.groupValues
        when {
            g[1].isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(g[1]) }
            g[2].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { inline(g[2], base, accent, ink, dark, depth + 1) }
            g[3].isNotEmpty() -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { inline(g[3], base, accent, ink, dark, depth + 1) }
            g[4].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { inline(g[4], base, accent, ink, dark, depth + 1) }
            g[6].isNotEmpty() -> {
                val pc = pageColour(g[6])
                val st = when {
                    pc == null -> SpanStyle()
                    g[5] == "!" -> SpanStyle(color = ink, background = Color(if (dark) pc.bgDark else pc.bgLight))
                    else -> SpanStyle(color = Color(if (dark) pc.fgDark else pc.fgLight))
                }
                withStyle(st) { inline(g[7], base, accent, ink, dark, depth + 1) }
            }
            else -> {
                val target = g[9]
                val p = Pages.parse(target, base)
                if (p != null) withLink(LinkAnnotation.Clickable(p.toString(), TextLinkStyles(SpanStyle(color = accent))) { Pages.open(p.toString()) }) { append(g[8]) }
                else if (LINK_OUT.containsMatchIn(target)) append("${g[8]} <$target>")
                else append(g[8])
            }
        }
        last = m.range.last + 1
    }
    append(text.substring(last))
}

/** A line of inline markup: links to maarse:// pages open here; links out are shown as text. */
@Composable
private fun Inline(text: String, base: Pages.Url, style: androidx.compose.ui.text.TextStyle, bold: Boolean = false,
                   align: TextAlign? = null, modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onSurface
    val dark = pageDark()
    val s: AnnotatedString = buildAnnotatedString { inline(text, base, accent, ink, dark) }
    RawText(s, modifier, style = style, fontWeight = if (bold) FontWeight.SemiBold else null, textAlign = align)
}

/** The copies of a picture a reader can choose. */
private data class PicChoice(val id: String, val name: String, val note: String, val time: String, val net: Boolean = false)
private val PIC_CHOICES = listOf(
    PicChoice("_fdots", "Dots", "1–3 KB, sharp for drawings", "about 15 s"),
    PicChoice("_fgrey", "Greyscale", "about 1.3 KB", "about 12 s"),
    PicChoice("_c4", "Colour 4 KB", "4 KB", "about 35 s"),
    PicChoice("_c8", "Colour 8 KB", "8 KB", "about 1 min"),
    PicChoice("_full", "Full size", "the original", "", net = true),
)

/** The host's preview `~WxH:<24 chars>`: the picture's size and 4×3 colours. */
private class Preview(val w: Int, val h: Int, val colours: List<Color>)
/** Reads the preview hint `~WxH:` plus 24 characters into the size and 12 colours; null when there is no hint. */
private fun preview(hint: String): Preview? {
    val m = Regex("""~(\d+)x(\d+):([A-Za-z0-9_-]{24})""").find(hint) ?: return null
    val a = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    val v = m.groupValues[3].map { a.indexOf(it) }
    val bytes = (0 until 6).flatMap { g -> val n = (v[g * 4] shl 18) or (v[g * 4 + 1] shl 12) or (v[g * 4 + 2] shl 6) or v[g * 4 + 3]; listOf(n shr 16 and 255, n shr 8 and 255, n and 255) }
    val nib = bytes.flatMap { listOf(it shr 4, it and 15) }
    return Preview(m.groupValues[1].toInt(), m.groupValues[2].toInt(), (0 until 12).map { Color(nib[it * 3] * 17, nib[it * 3 + 1] * 17, nib[it * 3 + 2] * 17) })
}

/**
 * A picture on a page. The frame takes its shape from the preview hint in [words], limited to between 1:3 and 3:1
 * (3:2 without a hint), and shows the blurred preview at once when there is one. Of the copies that have come, the
 * one that arrived last is drawn over it; while another comes, a progress bar lies along the bottom edge.
 * A tap opens a menu: which copy to fetch, or full screen. With [forced] there is no choice: a tap fetches the
 * picture, or shows it full screen once it has come.
 */
@Composable
internal fun Picture(caption: String, src: String, style: String, base: Pages.Url, @Suppress("UNUSED_PARAMETER") version: Int, forced: Boolean = false, words: String = "") {
    Pages.version.collectAsState().value
    val st = when (style) { "color", "colour" -> "colour"; "dots" -> "dots"; else -> "grey" }
    val rel = src.trimStart('/').lowercase()
    val path = if (forced) "_f$st/$rel" else "_$st/$rel"
    val lora = Pages.overLora(base.addr)
    val pv = remember(words) { preview(words) }
    val choices = if (forced) emptyList() else PIC_CHOICES.filter { !(it.net && lora) }
    val all = listOf("first copy" to path) + choices.map { it.name to "${it.id}/$rel" }
    /** The state of one copy of this picture. */
    fun pic(c: Pair<String, String>) = Pages.picture("${base.addr}/${c.second}")
    val got = all.mapNotNull { c -> (pic(c) as? Pages.Pic.Got)?.let { c to it } }.maxByOrNull { it.second.at }
    val busy = all.firstNotNullOfOrNull { c -> (pic(c) as? Pages.Pic.Busy)?.let { c to it } }
    val asking = all.firstOrNull { pic(it) is Pages.Pic.Asking || Pages.queued(base.addr, it.second) }
    val failed = (pic(all[0]) as? Pages.Pic.Failed)?.takeIf { got == null }
    var menu by remember(rel) { mutableStateOf(false) }
    var large by remember(rel) { mutableStateOf(false) }
    val ratio = pv?.let { (it.w.toFloat() / it.h).coerceIn(0.33f, 3f) } ?: 1.5f
    val bmp = remember(got?.second) { got?.second?.let { BitmapFactory.decodeByteArray(it.data, 0, it.data.size) } }
    val small = MaterialTheme.typography.labelSmall
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.widthIn(max = 480.dp).fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(4.dp))
            .then(if (pv == null) Modifier.border(1.dp, LocalContentColor.current.copy(alpha = 0.4f), RoundedCornerShape(4.dp)) else Modifier)
            .clickable { if (forced) { if (bmp != null) large = true else Pages.requestPicture(base.addr, path) } else menu = true }) {
            if (pv != null) androidx.compose.foundation.Canvas(Modifier.fillMaxSize().blur(18.dp)) {
                val cw = size.width / 4; val ch = size.height / 3
                pv.colours.forEachIndexed { i, c -> drawRect(c, androidx.compose.ui.geometry.Offset((i % 4) * cw, (i / 4) * ch), androidx.compose.ui.geometry.Size(cw + 1, ch + 1)) }
            }
            if (bmp != null) Image(bmp.asImageBitmap(), caption.ifEmpty { rel }, Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
                filterQuality = if (got?.second?.mime == "image/png") FilterQuality.None else FilterQuality.Low)
            val barMod = Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xAA000000))
            when {
                busy != null -> Box(barMod.height(26.dp)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(busy.second.percent / 100f).background(Color(0xAA6FD3A5)))
                    Text("${if (busy.first.first == "first copy") "Receiving" else busy.first.first} · ${busy.second.percent} %", Modifier.align(Alignment.CenterStart).padding(horizontal = 10.dp), color = Color.White, style = small)
                }
                asking != null -> Column(barMod) {
                    androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp))
                    Text(if (asking.first == "first copy") "Asking the device…" else "Asking for ${asking.first}…", Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = Color.White, style = small)
                }
                got == null -> Text(if (failed != null) "Tap to try again (${failed.why})" else "Tap to fetch the picture",
                    barMod.padding(6.dp), color = Color.White, style = small, textAlign = TextAlign.Center)
            }
            androidx.compose.material3.DropdownMenu(menu, { menu = false }) {
                if (bmp != null) androidx.compose.material3.DropdownMenuItem({ Text("⤢ Full screen") }, { menu = false; large = true })
                for (c in choices) {
                    val have = Pages.picture("${base.addr}/${c.id}/$rel") is Pages.Pic.Got
                    androidx.compose.material3.DropdownMenuItem(
                        { Column { Text((if (have) "✓ " else "") + c.name); Text(c.note + if (lora && c.time.isNotEmpty()) " · ${c.time}" else "", style = small) } },
                        { menu = false; if (!have) Pages.requestPicture(base.addr, "${c.id}/$rel") })
                }
            }
        }
        if (large && bmp != null) ZoomImage(bmp.asImageBitmap(), caption.ifEmpty { rel }, got?.second?.mime == "image/png") { large = false }
        val what = got?.let { (c, p) -> (if (c.first == "first copy") (if (p.mime == "image/png") "Dots" else "Greyscale") else c.first) + " · " + "%.1f KB".format(p.data.size / 1024f) }
        Text(listOfNotNull(caption.ifEmpty { null }, what).joinToString(" · ").ifEmpty { rel }, style = small,
            color = LocalContentColor.current.copy(alpha = 0.7f), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/** Full screen picture: pinch to zoom, drag to move, double-tap to zoom in
 *  and out; Back or Close closes. */
@Composable
private fun ZoomImage(img: androidx.compose.ui.graphics.ImageBitmap, name: String, pixels: Boolean, onClose: () -> Unit) {
    AppWindow(onClose, fullScreen = true, background = Color.Black) {
        var scale by remember { mutableStateOf(1f) }
        var area by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
        var offset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
        Box(Modifier.fillMaxSize().background(Color.Black).onSizeChanged { area = it }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 8f)
                    // The picture cannot be dragged further than its own edge.
                    val mx = area.width * (scale - 1f) / 2f; val my = area.height * (scale - 1f) / 2f
                    offset = if (scale == 1f) androidx.compose.ui.geometry.Offset.Zero else androidx.compose.ui.geometry.Offset((offset.x + pan.x).coerceIn(-mx, mx), (offset.y + pan.y).coerceIn(-my, my))
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    if (scale > 1f) { scale = 1f; offset = androidx.compose.ui.geometry.Offset.Zero } else scale = 2.5f
                })
            }) {
            Image(img, name, Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                contentScale = ContentScale.Fit, filterQuality = if (pixels || scale > 2f) FilterQuality.None else FilterQuality.Low)
            androidx.compose.material3.TextButton(onClick = onClose, Modifier.align(Alignment.TopEnd).windowInsetsPadding(safeInsets).padding(8.dp).heightIn(min = 48.dp)) {
                Text("Close", color = Color.White)
            }
        }
    }
}
