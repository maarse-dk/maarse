package dk.maarse.app.ui

import androidx.compose.ui.draw.drawBehind
import androidx.compose.material.icons.outlined.Sos
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Person
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Speaker
import androidx.compose.material3.Text as RawText
import androidx.compose.ui.graphics.asImageBitmap
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import dk.maarse.app.AccountName
import dk.maarse.app.Cmd
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.BatteryStd
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.SatelliteAlt
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Add
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.maarse.app.Conn
import dk.maarse.app.I18n
import dk.maarse.app.Mode
import dk.maarse.app.ModemBridge
import dk.maarse.app.Node
import dk.maarse.app.PersonOp
import dk.maarse.app.PersonState
import dk.maarse.app.Sensors
import dk.maarse.app.shortAddr
import dk.maarse.app.tr

// ---------- shared pieces of the You pages ----------

/** A row of a You page: a neutral tile, a title, an optional subtitle and value, and a chevron. */
@Composable
internal fun NavRow(
    title: String, icon: ImageVector? = null, sub: String? = null, value: String? = null, dot: Dot? = null,
    category: Category? = null, meshcore: Boolean = false, tag: Pair<String, TagKind>? = null, last: Boolean = false,
    shortcut: Boolean = false, onClick: () -> Unit,
) {
    ListRow(
        title, sub = sub, dot = dot, tag = tag,
        leading = icon?.let { { Tile(it, category, meshcore = meshcore) } },
        trailing = when {
            shortcut -> Trailing.Shortcut
            value != null -> Trailing.Custom {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (sub == null) dot?.let { StatusDot(it, 7.dp) }
                    Text(value, Modifier.widthIn(max = 150.dp), style = Type.body, color = Palette.c.textSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Palette.c.textSub)
                }
            }
            else -> Trailing.Chevron
        },
        onClick = onClick,
    )
    if (!last) RowDivider(if (icon != null) 60.dp else 16.dp)
}

/** A switch row in the design of the You pages. */
@Composable
internal fun ToggleRow(title: String, sub: String? = null, checked: Boolean, icon: ImageVector? = null, category: Category? = null, last: Boolean = false, onChange: (Boolean) -> Unit) {
    ListRow(title, sub = sub, leading = icon?.let { { Tile(it, category) } }, trailing = Trailing.Toggle(checked, onChange))
    if (!last) RowDivider(if (icon != null) 60.dp else 16.dp)
}

/** A short text under a group. */
@Composable
internal fun PageNote(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(start = 32.dp, end = 32.dp, top = 8.dp), style = Type.rowSub, color = Palette.c.textSub)
}

/** The lead text at the top of a page. */
@Composable
internal fun PageIntro(text: String) {
    Text(text, Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 4.dp), style = Type.body, color = Palette.c.textSub)
}

/** A list of choices in a sheet: one is chosen, a tap chooses and closes. */
@Composable
internal fun ChoiceList(options: List<Pair<String, String>>, chosen: String, raw: Boolean = false, onChoose: (String) -> Unit) {
    Group {
        options.forEachIndexed { i, (value, label) ->
            ListRow(label, raw = raw, trailing = Trailing.Radio(value == chosen), onClick = { onChoose(value) })
            if (i < options.lastIndex) RowDivider()
        }
    }
}

/** The pages opened last from You, as shortcuts on its front page. */
object RecentPages {
    /** The names of the recently opened pages, stored in preferences. */
    val list = mutableStateListOf<String>().apply { addAll(runCatching { Node.prefs.recentPages }.getOrDefault(emptyList())) }
    /** Puts a page first among the recent ones and keeps at most six. */
    fun add(p: MePage) {
        list.remove(p.name); list.add(0, p.name)
        while (list.size > 6) list.removeAt(list.lastIndex)
        Node.prefs.recentPages = list.toList()
    }
}

/** The colour family of a page: the You front page and its search show it. */
fun MePage.category(): Category = when (this) {
    MePage.RADIOHOME, MePage.FIRMWARE, MePage.FLASH, MePage.TONES, MePage.X_POWER, MePage.X_GPS, MePage.BLUETOOTH -> Category.RADIO
    MePage.NETHOME, MePage.RADIO, MePage.HOST, MePage.MESHCORE, MePage.REPEATERS, MePage.ADMINS, MePage.BATCH, MePage.X_NEIGHBOURS -> Category.NETWORK
    MePage.X_OK, MePage.X_EMERGENCY -> Category.SAFETY
    MePage.SENSORS -> Category.SENSORS
    MePage.NODE -> Category.ACCOUNT
    MePage.SHARE_PAGES -> Category.PAGES
    MePage.EXPERIMENTAL, MePage.TROUBLE, MePage.X_SPECTRUM, MePage.X_RECORDINGS, MePage.X_PING, MePage.X_CRAWL, MePage.X_DHT, MePage.X_SIGHT,
    MePage.X_AIM, MePage.X_WALK, MePage.X_FOX, MePage.X_JOURNEY, MePage.TRAFFIC, MePage.WARDRIVING, MePage.WAR_FOUND -> Category.TOOLS
    else -> Category.APP
}

/** The icon of a page, by its category. */
fun MePage.icon(): ImageVector = when (this.category()) {
    Category.RADIO -> Icons.Outlined.Radio
    Category.NETWORK -> Icons.Outlined.Hub
    Category.SAFETY -> Icons.Outlined.Info
    Category.SENSORS -> Icons.Outlined.Sensors
    Category.ACCOUNT -> Icons.Outlined.Devices
    Category.PEOPLE -> Icons.Outlined.Badge
    Category.PAGES -> Icons.Outlined.Language
    Category.TOOLS -> Icons.Outlined.Build
    else -> Icons.Outlined.Tune
}

/** One line about the radio for the You front page and the Radio page. */
@Composable
internal fun radioLine(): Pair<String, Dot?> {
    val conn by Node.conn.collectAsState()
    val stats by Node.stats.collectAsState()
    val ctx = LocalContext.current
    val online = conn.state == Conn.State.ONLINE
    return when (conn.mode) {
        Mode.BLE -> listOfNotNull(Node.prefs.bleName ?: tr("Radio"), "Bluetooth", stats[85]?.takeIf { online }?.let { "$it %" }).joinToString(" · ") to (if (online) Dot.OK else Dot.WARN)
        Mode.PHONE, Mode.SERVER -> if (ModemBridge.enabled(ctx)) (Node.prefs.bleName ?: tr("Radio")) + " · " + tr(if (ModemBridge.connected) "connected" else "not connected") to (if (ModemBridge.connected) Dot.OK else Dot.WARN)
            else tr("No radio · Add") to Dot.WARN
        Mode.REMOTE -> tr("Your computer is the node") to (if (online) Dot.OK else Dot.WARN)
    }
}

/** The theme's name in the Appearance row and picker. */
private fun themeName(v: String) = when (v) { "dark" -> "Dark theme"; "light" -> "Light theme"; else -> "Follow the phone" }

// ---------- You: the front page ----------

/** One searchable setting or tool: title, icon, category, where it is, search words and what opens it. */
private class YouEntry(
    val title: String, val icon: ImageVector, val category: Category, val crumb: String, val words: String,
    val advanced: Boolean = false, val open: () -> Unit,
)

/** Kept outside the screen, so that coming back from a page does not jump to the top. */
internal val youScroll = androidx.compose.foundation.ScrollState(0)

/**
 * The You place: the search, me, then my equipment, the network, the account and the app, sharing and help, and the
 * Advanced view switch. Every row says how it is right now.
 */
@Composable
fun YouScreen(nav: Nav) {
    val me by Node.me.collectAsState()
    val conn by Node.conn.collectAsState()
    val off by Node.offline.collectAsState()
    val nb by Node.neighbors.collectAsState()
    val sensors by Sensors.list.collectAsState()
    val myKey by Node.myKey.collectAsState()
    val advanced = SettingsView.advanced
    var query by rememberSaveable { mutableStateOf("") }
    var showCard by remember { mutableStateOf(false) }
    val card = contactCard(Node.me.value?.addr, myKey) // later: the account address (needs the person key in the card format)
    if (showCard && card != null) ContactCardSheet(card) { showCard = false }
    /** A click handler that opens a page. */
    fun page(x: MePage): () -> Unit = { nav.go(Screen.Page(x)) }
    val online = conn.state == Conn.State.ONLINE && !off

    val (radioSub, radioDot) = radioLine()
    val alarms = sensors?.count { it.alarm != null } ?: 0
    val sensorsSub = sensors?.takeIf { it.isNotEmpty() }?.let { l ->
        plural(l.size, "sensor") + (if (alarms > 0) " · " + plural(alarms, "alarm") else "")
    } ?: tr("Your sensors and their alarms")
    val netSub = when {
        conn.state != Conn.State.ONLINE -> tr("Not connected")
        off -> tr("No connection")
        else -> tr("All good") + " · " + plural(nb.size, "neighbour")
    }
    val lookSub = lookLine()
    val version = LocalContext.current.let { it.packageManager.getPackageInfo(it.packageName, 0).versionName ?: "" }

    val index = remember(advanced) {
        val radio = tr("Radio"); val net = tr("Network"); val tools = tr("Tools"); val acct = tr("Profile and account")
        /** A search entry for a page. */
        fun p(t: String, x: MePage, crumb: String, words: String, adv: Boolean = false) = YouEntry(t, x.icon(), x.category(), crumb, words, adv, page(x))
        listOf(
            p("Radio", MePage.RADIOHOME, tr("You"), "connection bluetooth usb battery gps"),
            p("Sensors", MePage.SENSORS, tr("You"), "sensor temperature door alarm reading"),
            p("Network", MePage.NETHOME, tr("You"), "mesh status neighbours backbone alerts"),
            p("Tools", MePage.EXPERIMENTAL, tr("You"), "are you ok emergency troubleshooting find radios"),
            p("Notifications and sound", MePage.APP, tr("You"), "alerts messages channels tone sound"),
            p("Appearance and language", MePage.APPEARANCE, tr("You"), "language theme dark light sprog"),
            p("Connected apps and services", MePage.APPS, tr("You"), "atak aprs mqtt satellite", adv = true),
            p("Share Må:rse", MePage.SHARE_APP, tr("You"), "apk send quick share"),
            p("Help and about", MePage.HELP, tr("You"), "version help welcome licences android auto"),
            p("Profile and account", MePage.NODE, tr("You"), "profile name position address account backup restore device contact card words link computer pair sync"),
            p("Battery and temperature", MePage.X_POWER, radio, "battery temperature"),
            p("GPS", MePage.X_GPS, radio, "satellites position", adv = true),
            p("Radio tones", MePage.TONES, radio, "beeper tone melody"),
            p("Bluetooth", MePage.BLUETOOTH, radio, "code pin name"),
            p("Firmware", MePage.FIRMWARE, radio, "update version"),
            p("New radio by cable", MePage.FLASH, radio, "flash usb install"),
            p("Repeaters", MePage.REPEATERS, net, "repeater nodes manage my repeaters admin control"),
            p("Role and regions", MePage.RADIO, net, "role regions client repeater site"),
            p("Administrators", MePage.ADMINS, net, "admin keys", adv = true),
            p("Internet and sharing", MePage.HOST, net, "host internet backbone peers", adv = true),
            p("MeshCore", MePage.MESHCORE, net, "meshcore identity sending"),
            p("Signal per neighbour", MePage.X_NEIGHBOURS, net, "signal snr chart", adv = true),
            p("Are you OK?", MePage.X_OK, tools, "check in alarm safety"),
            p("Emergency message", MePage.X_EMERGENCY, tools, "sos help emergency"),
            p("A message's journey", MePage.X_JOURNEY, tools, "route trace"),
            p("Connection test", MePage.X_PING, tools, "ping test loss round trip"),
            p("Traffic and debugging", MePage.TRAFFIC, tools, "packets log", adv = true),
            p("Network crawl", MePage.X_CRAWL, tools, "who hears whom", adv = true),
            p("DHT check", MePage.X_DHT, tools, "dht backbone", adv = true),
            p(MePage.X_SIGHT.shownTitle(), MePage.X_SIGHT, tools, "sight camera point"),
            p("Fox hunt", MePage.X_FOX, tools, "find hidden radio"),
            p("Antenna aiming", MePage.X_AIM, tools, "antenna direction", adv = true),
            p("Range walk", MePage.X_WALK, tools, "coverage walk drive"),
            p(MePage.WARDRIVING.shownTitle(), MePage.WARDRIVING, tools, "wardriving signal coverage map trip"),
            p("Spectrum and waterfall", MePage.X_SPECTRUM, tools, "spectrum noise", adv = true),
            p("Recordings", MePage.X_RECORDINGS, tools, "scan recording", adv = true),
            p("Change several repeaters", MePage.BATCH, net + " › " + tr("Repeaters"), "batch", adv = true),
            p("Your Pages", MePage.SHARE_PAGES, tr("Explore"), "pages publish bbs"),
            YouEntry("Backup and restore", Icons.Outlined.Devices, Category.ACCOUNT, acct, "backup 24 words restore") { nav.go(Screen.Page(MePage.NODE)) },
        )
    }

    Column(Modifier.fillMaxSize().verticalScroll(youScroll).imePadding().padding(bottom = 24.dp)) {
        SearchField(query, { query = it }, "Search settings, tools and Pages")
        val q = query.trim()
        if (q.isNotEmpty()) {
            val hits = index.filter { (!it.advanced || advanced) && "${tr(it.title)} ${it.title} ${it.words} ${it.crumb}".contains(q, ignoreCase = true) }
            if (hits.isEmpty()) EmptyScene(Scene.SEARCH, "Nothing found", tr("Nothing is called \"{0}\". Try for example \"backup\", \"role\", \"Pages\" or \"ping\".", q))
            else {
                GroupTitle(plural(hits.size, "result"))
                Group {
                    hits.forEachIndexed { i, e ->
                        NavRow(e.title, e.icon, sub = e.crumb, category = e.category, tag = if (e.advanced) "Advanced" to TagKind.ADVANCED else null, last = i == hits.lastIndex, onClick = e.open)
                    }
                }
            }
            return@Column
        }
        ProfileCard(onOpen = page(MePage.NODE), onCard = if (card != null) ({ showCard = true }) else null)
        if (conn.state == Conn.State.OFF) Banner(BannerKind.WARN, Icons.Outlined.Info, "Not connected", "Tap to choose how the phone connects.", Modifier.padding(top = 8.dp)) { nav.sheet = true }

        GroupTitle("Your equipment")
        Group {
            NavRow("Radio", Icons.Outlined.Radio, sub = radioSub, dot = radioDot, category = Category.RADIO, onClick = page(MePage.RADIOHOME))
            NavRow("Sensors", Icons.Outlined.Sensors, sub = sensorsSub, dot = if (alarms > 0) Dot.BAD else null, category = Category.SENSORS, last = true, onClick = page(MePage.SENSORS))
        }
        GroupTitle("The network")
        Group {
            NavRow("Network", Icons.Outlined.Hub, sub = netSub, dot = if (online) Dot.OK else Dot.WARN, category = Category.NETWORK, onClick = page(MePage.NETHOME))
            NavRow("Tools", Icons.Outlined.Build, sub = tr("Are you OK?, emergency message, troubleshooting"), category = Category.TOOLS, last = true, onClick = page(MePage.EXPERIMENTAL))
        }
        val recent = RecentPages.list.mapNotNull { n -> MePage.entries.firstOrNull { it.name == n } }
            .filter { it !in ROOT_PAGES && (advanced || it !in ADVANCED_PAGES) }.take(4)
        if (recent.isNotEmpty()) RecentChips(recent) { nav.go(Screen.Page(it)) }
        GroupTitle("Account and app")
        Group {
            NavRow("Notifications and sound", Icons.Outlined.Notifications, sub = soundLine(), category = Category.APP, onClick = page(MePage.APP))
            NavRow("Appearance and language", Icons.Outlined.Palette, sub = lookSub, category = Category.APP, last = !advanced, onClick = page(MePage.APPEARANCE))
            if (advanced) NavRow("Connected apps and services", Icons.Outlined.Apps, sub = tr(if (Node.prefs.atak) "ATAK: on" else "ATAK: off"), category = Category.APP, last = true, onClick = page(MePage.APPS))
        }
        GroupTitle("Share and help")
        Group {
            NavRow("Share Må:rse", Icons.Outlined.Share, sub = tr("Pass the app on without internet"), category = Category.APP, onClick = page(MePage.SHARE_APP))
            NavRow("Help and about", Icons.Outlined.HelpOutline, sub = tr("Version {0}", version), category = Category.APP, last = true, onClick = page(MePage.HELP))
        }
        GroupTitle("View")
        Group {
            ToggleRow("Advanced view", "Show technical tools, numbers and log", advanced, Icons.Outlined.Tune, Category.APP, last = true) { SettingsView.set(it) }
        }
    }
}

/** The pages that are rows of the You front page: no shortcut for them. */
private val ROOT_PAGES = setOf(MePage.RADIOHOME, MePage.SENSORS, MePage.NETHOME, MePage.EXPERIMENTAL, MePage.APP, MePage.APPEARANCE, MePage.APPS, MePage.SHARE_APP, MePage.HELP, MePage.NODE)

/** Pages only the Advanced view shows. */
internal val ADVANCED_PAGES = setOf(MePage.X_GPS, MePage.ADMINS, MePage.HOST, MePage.X_NEIGHBOURS, MePage.TRAFFIC, MePage.X_CRAWL, MePage.X_DHT, MePage.X_AIM, MePage.X_SPECTRUM, MePage.X_RECORDINGS, MePage.BATCH, MePage.APPS, MePage.ATAK, MePage.APRS, MePage.MQTT, MePage.SATELLITE)

/** Chips of the recently opened pages. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecentChips(pages: List<MePage>, onOpen: (MePage) -> Unit) {
    val p = Palette.c
    FlowRow(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        pages.forEach { pg ->
            Row(
                Modifier.heightIn(min = 48.dp).clip(Radius.pill).clickable { onOpen(pg) }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(Modifier.clip(Radius.pill).background(p.surface).padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tile(pg.icon(), pg.category(), size = 22.dp)
                    Text(pg.shownTitle(), style = Type.rowSub.copy(fontWeight = FontWeight.SemiBold), color = p.text, maxLines = 1)
                }
            }
        }
    }
}

/** Me at the top of You: my picture, name and a shortcut to my contact card. */
@Composable
private fun ProfileCard(onOpen: () -> Unit, onCard: (() -> Unit)?) {
    val me by Node.me.collectAsState()
    val p = Palette.c
    val named = !me?.name.isNullOrBlank()
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().heightIn(min = 84.dp).clip(Radius.card).background(p.surface)
            .clickable(onClick = onOpen).padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        MeAvatar(56.dp, onOpen)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (named) RawText(me!!.name, style = Type.rowTitle.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold), color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            else Text("Add your name", style = Type.rowTitle.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold), color = p.text)
            Text(if (named) "Name, address, position and account" else "Others see you without a name", style = Type.rowSub, color = p.textSub)
        }
        if (onCard != null) androidx.compose.material3.IconButton(onClick = onCard, modifier = Modifier.size(48.dp)) { Icon(Icons.Outlined.QrCode2, "My contact card", tint = p.text) }
    }
}

/** My contact card: the QR code to scan, or the link to send. */
@Composable
internal fun ContactCardSheet(link: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    Sheet("My contact card", onDismiss) {
        val name = Node.me.value?.name.orEmpty()
        if (name.isNotBlank()) RawText(name, Modifier.fillMaxWidth().padding(horizontal = 16.dp), style = Type.rowTitle.copy(fontWeight = FontWeight.Bold), color = Palette.c.text, textAlign = TextAlign.Center)
        val bmp = remember(link) { qrBitmap(link).asImageBitmapCompat() }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.size(232.dp).clip(Radius.card).background(Color.White).padding(16.dp)) {
                androidx.compose.foundation.Image(bmp, "QR code", Modifier.fillMaxSize())
            }
        }
        Text("The other person scans the code, or you send the link.", Modifier.padding(horizontal = 16.dp).fillMaxWidth(), style = Type.body, color = Palette.c.textSub, textAlign = TextAlign.Center)
        SecondaryButton("Copy link", {
            ctx.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Må:rse", link))
            onDismiss()
        }, Modifier.padding(horizontal = 16.dp))
    }
}

/** The QR bitmap as a Compose image. */
private fun android.graphics.Bitmap.asImageBitmapCompat() = this.asImageBitmap()

/** One line for the Notifications row: which kinds notify, and who makes the sound. */
@Composable
internal fun soundLine(): String {
    val on = listOf(Node.prefs.notifyMessages, Node.prefs.notifyChannels).count { it }
    val kinds = tr(if (on == 2) "Direct and channels on" else if (on == 0) "Messages off" else "Some messages off")
    return when (SoundPlace.value) { "phone" -> kinds + " · " + tr("phone only"); "radio" -> kinds + " · " + tr("radio only"); else -> kinds }
}

// ---------- Profile and account ----------

/**
 * Profile and account (mockup v8.3): the top shows you, this phone and your other devices with the backup state as a
 * pill, then "What is my address?", You (name, address, contact card), Position and, with an account, Devices, Security
 * and the rest. The address I give out is the account's when there is one, otherwise this phone's.
 */
@Composable
internal fun ProfilePage(go: (MePage) -> Unit) {
    val ctx = LocalContext.current
    val me by Node.me.collectAsState()
    val person by Node.person.collectAsState()
    val sharing by Node.sharing.collectAsState()
    val myKey by Node.myKey.collectAsState()
    var posSheet by remember { mutableStateOf(false) }
    var showCard by remember { mutableStateOf(false) }
    var nameSheet by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val card = contactCard(Node.me.value?.addr, myKey) // later: the account address (needs the person key in the card format)
    if (showCard && card != null) ContactCardSheet(card) { showCard = false }
    val member = person?.state == PersonState.MEMBER
    val profileConn by Node.conn.collectAsState()
    // A phone that is the node without a radio has no mast height and no radio that moves (docs/concepts/who-is-the-node.md).
    val profileRadio = profileConn.mode == Mode.BLE || ((profileConn.mode == Mode.PHONE || profileConn.mode == Mode.SERVER) && ModemBridge.enabled(ctx))
    val sh = sharing
    val addr = shownAddress()
    val shortA = shortAddr(addr ?: "") + "…"
    val startAccount = remember { mutableStateOf(false) }
    val radioIsNode = profileConn.mode == Mode.BLE
    val names by Node.accountNames.collectAsState()
    val nameQuestion = AccountName.question(names, person?.state, profileConn.mode, person?.devices?.firstOrNull()?.first)
    var questionSheet by remember { mutableStateOf(false) }

    // The groups under the top: the address explained, You and Position.
    val body: @Composable () -> Unit = {
        WhyCard(tr(if (member) "It is the address you give to others: in the contact card, as a QR code and when you share. It is the same on all your devices."
            else "Without an account the address belongs to this phone only. If you change phone without a backup you get a new address, and friends have to find you again."),
            title = "What is my address?")
        GroupTitle("You")
        Group {
            if (nameQuestion != null) NavRow("What should others call you?", Icons.Outlined.Person, sub = tr(questionText(nameQuestion)), category = Category.ACCOUNT) { questionSheet = true }
            NavRow(if (radioIsNode) "The radio's name" else "Your name", Icons.Outlined.Person, sub = me?.name?.takeIf { it.isNotBlank() } ?: tr("Add your name"), category = Category.ACCOUNT) { nameSheet = true }
            NavRow("Your address", Icons.Outlined.Key, sub = if (copied) tr("Copied") else tr("{0} · tap to copy", shortA), category = Category.ACCOUNT) {
                addr?.let { copy(ctx, "Address", it); copied = true }
            }
            NavRow("My contact card", Icons.Outlined.QrCode2, sub = tr("QR code, so others can add you"), category = Category.ACCOUNT, last = true) { if (card != null) showCard = true }
        }
        GroupTitle("Position")
        Group {
            if (sh == null) ListRow("Fetching…", trailing = Trailing.None)
            else {
                /** Sends the position sharing settings with the given changes and reads them back. */
                fun set(prec: Int = sh.prec, telemetry: Boolean = sh.telemetry, moves: Boolean = sh.moves, carry: Boolean = sh.carry) {
                    Node.send(dk.maarse.app.Cmd.setSharing(prec, (sh.lat * 1e7).toInt(), (sh.lon * 1e7).toInt(), telemetry, moves, carry)); Node.send(dk.maarse.app.Cmd.getSharing())
                }
                NavRow("Share my position", Icons.Outlined.Place, sub = tr(positionName(sh.prec)), category = Category.ACCOUNT) { posSheet = true }
                if (profileRadio) ToggleRow("The radio moves", "Car, boat, bike or backpack. Then nobody asks about mast height and a fixed place.", sh.moves, Icons.Outlined.DirectionsCar, Category.ACCOUNT) { set(moves = it) }
                // "Carry messages for others" lives on Role and regions (Help others), as in the mockup.
                ToggleRow("Share battery and uptime", "Helps others see whether your device is doing well", sh.telemetry, Icons.Outlined.BatteryStd, Category.ACCOUNT, last = true) { set(telemetry = it) }
            }
        }
    }

    val slots = ProfileSlots(
        hero = { backedUp -> ProfileHero(true, backedUp) { if (backedUp) go(MePage.BACKUP) else Node.personSetup(PersonOp.BACKUP) } },
        body = body, startAccount = startAccount, onFollowers = { go(MePage.FOLLOWERS) },
    )
    if (!member) {
        // No account: the address is this phone's own; the pill offers the account guide, which sits under Position.
        ProfileHero(false, false) { if (person?.state == PersonState.NONE) startAccount.value = true }
        body()
    }
    AccountSection(profile = slots)
    if (!member && SettingsView.advanced) {
        GroupTitle("Advanced")
        Group {
            NavRow("Announce now", Icons.Outlined.Campaign, sub = tr("Tell others who you are right away"), category = Category.ACCOUNT, last = true) { Node.send(dk.maarse.app.Cmd.announce()) }
        }
    }
    if (nameSheet) NameSheet(me?.name ?: "", radioIsNode, account = member && !radioIsNode, unchosen = names?.version == 0L) { nameSheet = false }
    if (questionSheet) NameQuestionSheet { questionSheet = false }
    if (posSheet && sh != null) PositionSheet(sh.prec) { posSheet = false }
}

/**
 * The top of Profile and account, built like the Radio page's: you, this phone and the other devices (or this phone and
 * "Create account") as a picture, a state pill (a tap starts the backup, or the account guide) and the address.
 */
@Composable
private fun ProfileHero(member: Boolean, backedUp: Boolean, onTap: () -> Unit) {
    val me by Node.me.collectAsState()
    val person by Node.person.collectAsState()
    val nodes by Node.nodes.collectAsState()
    val deviceNames by Node.deviceNames.collectAsState()
    val live = if (member) person?.devices?.filter { !it.second }?.map { it.first }.orEmpty() else emptyList()
    val others = live.filter { it != me?.addr }
    val main = person?.devices?.firstOrNull()?.first
    val good = member && backedUp
    val line = if (good) Color(0xFF5CC0A0) else Color(0xFFE7A94B)
    StatusHero(tr(if (!member) "No account yet" else if (backedUp) "Backed up" else "Not backed up"), if (good) Dot.OK else Dot.WARN, onTap = onTap, picture = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (member) {
                val named = me?.name?.takeIf { it.isNotBlank() }
                HeroNode(Icons.Outlined.Person, tr("You") + (named?.let { "\n$it" } ?: ""), dim = false, size = 44.dp, width = 108.dp, maxLines = 2)
                ProfileLink(line)
                HeroNode(Icons.Outlined.Smartphone, tr("This phone") + "\n" + tr(if (main == me?.addr) "main device" else "device"), dim = false, filled = true, width = 84.dp)
                if (others.isNotEmpty()) {
                    ProfileLink(line)
                    val first = others.first()
                    HeroNode(Icons.Outlined.Devices, (deviceNames[first] ?: nodes[first]?.name ?: shortAddr(first)) + "\n" + (if (others.size > 1) "+${others.size - 1}" else tr("device")), dim = false, size = 44.dp, width = 84.dp)
                }
            } else {
                HeroNode(Icons.Outlined.Smartphone, tr("This phone") + "\n" + tr("and your address"), dim = false, filled = true)
                Spacer(Modifier.width(32.dp))
                HeroNode(Icons.Outlined.Add, tr("Create account"), dim = true, dashed = true)
            }
        }
    })
    // The address itself is shown once, in the "Your address" row below.
    RawText(if (!member) tr("Only this phone") else if (live.size == 1) tr("1 device") else tr("{0} devices", live.size),
        Modifier.fillMaxWidth().padding(bottom = 8.dp), style = Type.rowSub, color = Palette.c.textSub, textAlign = TextAlign.Center)
}

/** The short dashed line between two nodes of the profile picture. */
@Composable
private fun ProfileLink(color: Color) {
    Canvas(Modifier.width(24.dp).height(2.dp)) {
        drawLine(color, Offset(0f, 0f), Offset(size.width, 0f), 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
    }
}

/**
 * The name others see: tap the row, change it here, Save (at most 24 bytes). With an account it is the account's
 * name; with a radio as the node it is the radio's. [unchosen]: no account name yet, so saving the same one counts.
 */
@Composable
private fun NameSheet(current: String, radio: Boolean, account: Boolean, unchosen: Boolean, onDismiss: () -> Unit) {
    var draft by remember { mutableStateOf(current) }
    val ok = draft.isNotBlank() && (draft.trim() != current || (account && unchosen))
    val title = if (radio) "The radio's name" else "Your name"
    EditSheet(title, onDismiss) {
        ComposerField(draft, { draft = AccountName.fit(it) }, Modifier.fillMaxWidth(), placeholder = tr(title), maxLines = 1)
        if (draft.isBlank()) Text("Write a name.", style = Type.rowSub, color = Palette.c.bad)
        Text(when {
            radio -> "Others see this name on what you write through the radio."
            account -> "This is the name others see on everything you write, from all your devices. Anyone can choose any name, so it does not prove who you are."
            else -> "Others see the name next to your address. It is a hint, not a proof. At most 24 characters."
        }, style = Type.rowSub, color = Palette.c.textSub)
        PrimaryButton("Save", {
            Node.saveName(draft)
            if (account) UndoBar.show("Name saved. Your other devices get it when they are online.")
            onDismiss()
        }, enabled = ok)
    }
}

/** The text of the question about which name to use. */
internal fun questionText(q: AccountName.Question) =
    if (q.differ) "Your devices have different names. Choose the one others should see. It will be used on all your devices, also on MeshCore."
    else "Choose the name others should see. It will be used on all your devices, also on MeshCore."

/** "What should others call you?". It closes by itself when the name has been chosen on any device. */
@Composable
internal fun NameQuestionSheet(force: Boolean = false, onDismiss: () -> Unit) {
    val names by Node.accountNames.collectAsState()
    val person by Node.person.collectAsState()
    val conn by Node.conn.collectAsState()
    val q = AccountName.question(names, person?.state, conn.mode, person?.devices?.firstOrNull()?.first, force)
    if (q == null) { LaunchedEffect(Unit) { onDismiss() }; return }
    var draft by remember { mutableStateOf(q.suggestion) }
    EditSheet("What should others call you?", onDismiss) {
        Text(questionText(q), style = Type.body, color = Palette.c.text)
        ComposerField(draft, { draft = AccountName.fit(it) }, Modifier.fillMaxWidth(), placeholder = tr("Your name"), maxLines = 1)
        q.others.forEach { other -> SecondaryButton(other, { draft = other }) }
        if (draft.isBlank()) Text("Write a name.", style = Type.rowSub, color = Palette.c.bad)
        PrimaryButton("Use this name", {
            Node.saveName(draft)
            UndoBar.show("Name saved. Your other devices get it when they are online.")
            onDismiss()
        }, enabled = draft.isNotBlank())
        SecondaryButton("Later", { Node.nameLater.value = true; onDismiss() })
    }
}

/** After leaving the account the device has no name: asked as on first start. */
@Composable
internal fun OwnNameSheet() {
    var draft by remember { mutableStateOf("") }
    EditSheet("What should we call you?", { Node.answeredOwnName() }) {
        ComposerField(draft, { draft = AccountName.fit(it) }, Modifier.fillMaxWidth(), placeholder = tr("Your name"), maxLines = 1)
        Text("Anyone can pick a name, so it is a hint, not a proof.", style = Type.rowSub, color = Palette.c.textSub)
        PrimaryButton("Save", { Node.saveName(draft) }, enabled = draft.isNotBlank())
    }
}

/** The word for a precision step. */
private fun positionName(prec: Int) = when (prec) { 0 -> "Off"; 1, 2 -> "Approximate"; else -> "Exact" }

/** Share my position: off, approximate or exact, and whether the phone's GPS may be used. */
@Composable
private fun PositionSheet(prec: Int, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.any { it }) Node.updatePosition(ctx)
    }
    var phoneGps by remember { mutableStateOf(Node.prefs.usePhoneGps) }
    /** Sets the precision and asks for the location permission when needed. */
    fun choose(i: Int) {
        Node.setPrecision(i)
        if (i > 0 && !Node.hasLocation(ctx)) ask.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    Sheet("Share my position", onDismiss) {
        // The node knows more steps than the three words; the nearest one is shown as chosen.
        val steps = dk.maarse.app.PRECISION.size
        val exact = steps - 1
        Group {
            ListRow("Off", sub = tr("Nobody sees where you are"), trailing = Trailing.Radio(prec == 0), onClick = { choose(0) })
            RowDivider()
            ListRow("Approximate", sub = tr("A circle of about 1 km"), trailing = Trailing.Radio(prec in 1 until exact), onClick = { choose((exact - 1).coerceAtLeast(1)) })
            RowDivider()
            ListRow("Exact", sub = tr("For those you trust"), trailing = Trailing.Radio(prec >= exact && prec > 0), onClick = { choose(exact) })
        }
        Group {
            ToggleRow("Use the phone's GPS", "When the radio has no position of its own", phoneGps, last = true) {
                phoneGps = it; Node.setUsePhoneGps(it)
                if (it && !Node.hasLocation(ctx)) ask.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
            }
        }
    }
}

// ---------- Radio ----------

/** The Radio page: the phone and its radio as a picture, why a radio, the radio's own pages, and setting up. */
@Composable
internal fun RadioPage(go: (MePage) -> Unit, onConnect: () -> Unit) {
    val conn by Node.conn.collectAsState()
    val stats by Node.stats.collectAsState()
    val nb by Node.neighbors.collectAsState()
    val tones by dk.maarse.app.Tones.state.collectAsState()
    val ctx = LocalContext.current
    var guide by remember { mutableStateOf(false) }
    if (guide) SetupGuideDialog(onConnect = onConnect, onFlash = { go(MePage.FLASH) }) { guide = false }
    val online = conn.state == Conn.State.ONLINE
    val ble = conn.mode == Mode.BLE
    val hasRadio = ble || ((conn.mode == Mode.PHONE || conn.mode == Mode.SERVER) && ModemBridge.enabled(ctx))
    val radioOn = online && (ble || ModemBridge.connected)
    val state = when {
        !online -> "Not connected"
        !hasRadio -> "No radio"
        radioOn -> "Connected"
        else -> "Connecting…"
    }
    val radioName = Node.prefs.bleName ?: tr("Your radio")
    // A tap on the state folds out how to connect (mockup); the details lead on to the connection sheet.
    StatusHero(tr(state), if (radioOn) Dot.OK else Dot.WARN, onTap = { onConnect() }, picture = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HeroNode(Icons.Outlined.Smartphone, if (ble) tr("Phone") + "\n" + tr("= screen") else tr("Your phone"), dim = false, filled = true)
            Canvas(Modifier.width(90.dp).height(2.dp)) {
                drawLine(if (radioOn) Color(0xFF5CC0A0) else Color(0xFFE7A94B), Offset(0f, 0f), Offset(size.width, 0f), 2.dp.toPx(), pathEffect = if (radioOn) null else PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
            }
            if (hasRadio) HeroNode(Icons.Outlined.Radio, if (ble) radioName else radioName + "\n" + tr("= antenna"), dim = !radioOn)
            else HeroNode(Icons.Outlined.Add, tr("Add a radio"), dim = true, dashed = true)
        }
    })
    val facts = when {
        radioOn -> listOfNotNull(stats[85]?.let { "$it %" }, plural(nb.size, "neighbour")).joinToString(" · ")
        !online -> tr("Neither internet nor radio")
        !hasRadio -> tr("The phone uses the internet")
        else -> tr("Looking for the radio")
    }
    Text(facts, Modifier.fillMaxWidth().padding(bottom = 8.dp), style = Type.rowSub, color = if (radioOn) Palette.c.ok else Palette.c.textSub, textAlign = TextAlign.Center)
    // Signal of your own radio: noise floor, last RSSI and SNR (docs/design/repeater-admin.md, the same card as a repeater's).
    if (radioOn) {
        val at by Node.signalAt.collectAsState()
        val hist by dk.maarse.app.History.power.collectAsState()
        SignalCard(stats[80], stats[34], stats[35], at, hist.mapNotNull { h -> h.noise?.let { h.t to it } }, onRefresh = { Node.send(dk.maarse.app.Cmd.getStats()) })
    }
    WhyCard("The radio sends over LoRa, which reaches several kilometres without a mobile network. The phone does the rest.", title = "Why a radio?")
    var hidden = 0
    // Without a radio there is nothing to show about it: only the setting up (mockup).
    if (hasRadio) GroupTitle("The radio")
    if (hasRadio) Group {
        NavRow("Battery and temperature", Icons.Outlined.BatteryStd, value = stats[85]?.takeIf { radioOn }?.let { "$it %" }, last = false) { go(MePage.X_POWER) }
        if (SettingsView.advanced) NavRow("GPS", Icons.Outlined.SatelliteAlt, value = stats[103]?.let { tr("{0} satellites", it) }) { go(MePage.X_GPS) } else hidden++
        if (radioOn) NavRow("Radio tones", Icons.Outlined.MusicNote, value = if (tones.kinds != null) tr("On") else null) { go(MePage.TONES) }
        if (ble || (hasRadio && ModemBridge.connected && !dk.maarse.app.UsbRadio.isUsb(Node.prefs.bleAddress))) NavRow("Bluetooth", Icons.Outlined.Bluetooth, value = Node.blePin.collectAsState().value?.let { tr(if (it) "Own code" else "Standard code") }) { go(MePage.BLUETOOTH) }
        NavRow("Connection", Icons.Outlined.Smartphone, value = if (conn.mode == Mode.PHONE) tr("This phone") else tr(modeName(conn.mode)), last = true) { onConnect() }
    }
    GroupTitle("Setting up")
    Group {
        NavRow("Set up a radio", Icons.Outlined.Tune, last = !hasRadio && !SettingsView.advanced) { guide = true }
        // A new board is reached from the guide ("No, or not sure"); the row stays for the Advanced view.
        if (SettingsView.advanced) NavRow("New radio by cable", Icons.Outlined.Memory, sub = tr("Put Må:rse on a board in the phone's USB port"), last = !hasRadio) { go(MePage.FLASH) }
        if (hasRadio) NavRow("Firmware", Icons.Outlined.Memory, last = true) { go(MePage.FIRMWARE) }
    }
    if (hidden > 0) {
        Text(tr(if (hidden == 1) "1 technical item is hidden in the Simple view." else "{0} technical items are hidden in the Simple view.", hidden),
            Modifier.fillMaxWidth().padding(top = 12.dp), style = Type.rowSub, color = Palette.c.textSub, textAlign = TextAlign.Center)
        SecondaryButton("Turn on Advanced view", { SettingsView.set(true) }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    }
}

/** A round node in a hero picture, with its label under it. */
/** The mockup's chain picture: nodes joined by dashed lines in a card (phone › repeater › person and the like). */
@Composable
internal fun ChainCard(items: List<Pair<ImageVector, String>>, modifier: Modifier = Modifier) {
    val p = Palette.c
    Card2(modifier) {
        Box(Modifier.fillMaxWidth()) {
            androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
                val n = items.size
                if (n < 2) return@Canvas
                val y = 20.dp.toPx()
                val slot = size.width / n
                for (k in 0 until n - 1) {
                    val x0 = slot * (k + 0.5f) + 24.dp.toPx(); val x1 = slot * (k + 1.5f) - 24.dp.toPx()
                    if (x1 > x0) drawLine(p.accent, androidx.compose.ui.geometry.Offset(x0, y), androidx.compose.ui.geometry.Offset(x1, y), 2.dp.toPx(),
                        pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround, verticalAlignment = Alignment.Top) {
                items.forEach { (icon, label) -> Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) { HeroNode(icon, label, dim = false, size = 40.dp) } }
            }
        }
    }
}

/** One node of a chain picture: an icon in a circle or tile with its label. */
@Composable
internal fun HeroNode(icon: ImageVector, label: String, dim: Boolean, size: Dp = 48.dp, filled: Boolean = false, dashed: Boolean = false, width: Dp = 96.dp, maxLines: Int = 1) {
    val p = Palette.c
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.width(width)) {
        // filled: a solid green tile (the phone); dashed: a dashed square (a radio still to add).
        val shape = if (filled || dashed) Radius.field else CircleShape
        Box(Modifier.size(size).clip(shape).background(if (filled) p.accent else if (dashed) Color.Transparent else if (dim) p.surface2 else p.surface3)
            .then(if (dashed) Modifier.drawBehind {
                drawRoundRect(p.textSub, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))), cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()))
            } else Modifier), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(size * 0.5f), tint = if (filled) p.onAccent else if (dim) p.textSub else p.text)
        }
        // Each line stays on one line and is cut with an ellipsis, so a name never breaks in the middle of a word.
        label.split("\n").forEach { part ->
            RawText(part, Modifier.fillMaxWidth(), style = Type.rowSub.copy(fontSize = 12.sp, lineHeight = 15.sp), color = p.textSub, textAlign = TextAlign.Center, maxLines = maxLines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

// ---------- Notifications and sound ----------

/** Who makes the message sounds: the phone, the radio's beeper, or both. */
object SoundPlace {
    var value by mutableStateOf(runCatching { Node.prefs.soundWhere }.getOrDefault("both"))
        private set

    /** The radio's message kinds (direct, mentioned, group, channel, MeshCore); alarms and check-ins keep their tone. */
    private val MESSAGE_KINDS = listOf(0, 1, 2, 3, 7)

    /** A choice made while no radio was connected: it is carried out when the radio answers. */
    private var pending = false

    /** Called when the radio has told its tones: carries out a choice that had to wait. */
    fun radioConnected() { if (pending) { pending = false; set(value) } }

    /** Stores the choice and silences or restores the radio's message tones; it waits when no radio is connected. */
    fun set(v: String) {
        value = v; Node.prefs.soundWhere = v
        val kinds = dk.maarse.app.Tones.state.value.kinds
        if (kinds == null) { pending = true; return }
        if (v == "phone") {
            // Silence the radio's message tones and keep them, so "Radio" or "Both" brings them back.
            if (MESSAGE_KINDS.any { kinds.getOrElse(it) { 0 } != 0 }) Node.prefs.radioKindsSaved = kinds.joinToString(",")
            MESSAGE_KINDS.forEach { if (it < kinds.size && kinds[it] != 0) dk.maarse.app.Tones.chooseQuietly(it, 0) }
        } else {
            val saved = Node.prefs.radioKindsSaved.split(",").mapNotNull { it.toIntOrNull() }
            MESSAGE_KINDS.forEach { k -> saved.getOrNull(k)?.let { if (k < kinds.size && kinds[k] == 0 && it != 0) dk.maarse.app.Tones.chooseQuietly(k, it) } }
        }
    }

    /** True when the phone itself should stay quiet for a message (the radio rings instead). */
    fun phoneQuiet(): Boolean = value == "radio" && dk.maarse.app.Tones.state.value.kinds != null
}

/** Notifications and sound: which messages notify, who makes the sound, the sound of each kind, and the background. */
@Composable
internal fun NotificationsPage(go: (MePage) -> Unit) {
    val ctx = LocalContext.current
    var msgs by remember { mutableStateOf(Node.prefs.notifyMessages) }
    var chans by remember { mutableStateOf(Node.prefs.notifyChannels) }
    val tones by dk.maarse.app.Tones.state.collectAsState()
    GroupTitle("Messages")
    Group {
        ToggleRow("Direct messages", "When someone writes to you", msgs) { msgs = it; Node.prefs.notifyMessages = it }
        ToggleRow("Channel messages", "New messages in your channels", chans, last = true) { chans = it; Node.prefs.notifyChannels = it }
    }
    // Phone (or server) is the node and no radio is used: the radio has no part in the sound, so the choice is hidden.
    val phoneNodeNoRadio = tones.kinds == null && Node.prefs.mode != Mode.BLE
    if (!phoneNodeNoRadio) {
    // No radio: the mobile makes the sound until one is connected.
    if (tones.kinds == null) Banner(BannerKind.WARN, Icons.Outlined.Radio, tr("The radio is not connected"), tr("Until it is, the phone makes the sound."),
        Modifier.padding(top = 12.dp), action = tr("Connect radio"), onAction = { go(MePage.RADIOHOME) }) { go(MePage.RADIOHOME) }
    GroupTitle("Who makes the sound?")
    val opts = listOf("phone" to "Phone", "radio" to "Radio", "both" to "Both")
    SegmentedControl(opts.map { tr(it.second) }, if (tones.kinds == null) 0 else opts.indexOfFirst { it.first == SoundPlace.value }.coerceAtLeast(0), { SoundPlace.set(opts[it].first) },
        Modifier.padding(horizontal = 16.dp), disabled = if (tones.kinds == null) setOf(1, 2) else emptySet(), whyDisabled = { tr("Connect a radio with a beeper first") })
        PageNote("Alarms always sound on the phone too.")
    }
    GroupTitle("Sound for each kind")
    Group {
        SoundRow("dm", tr("People"), icon = Icons.Outlined.Person)
        SoundRow("channel", tr("Groups"), icon = Icons.Outlined.Groups)
        // Alarms and alerts have their own loud channel: Android's settings change its sound.
        NavRow("Alarms", Icons.Outlined.NotificationsActive, sub = tr("Their own loud channel"), shortcut = true) {
            dk.maarse.app.Notify.channels(ctx)
            ctx.startActivity(Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, dk.maarse.app.Notify.CH_ALERTS))
        }
        SoundRow("meshcore", "MeshCore", icon = Icons.Outlined.ChatBubbleOutline, meshcore = true)
        if (SettingsView.advanced) SoundRow("mention", tr("Mentions"), icon = Icons.Outlined.AlternateEmail)
        ListRow("Calls", sub = tr("The phone's ringtone · only the phone"), leading = { Tile(Icons.Outlined.Call) }, trailing = Trailing.None)
        val mine by dk.maarse.app.PhoneTones.list.collectAsState()
        LaunchedEffect(Unit) { dk.maarse.app.PhoneTones.load() }
        NavRow("My tones", Icons.Outlined.MusicNote, sub = tr("{0} of {1} own · {2} built in", mine.size, dk.maarse.app.PhoneTones.MAX, dk.maarse.app.Sounds.TONES.size), last = tones.kinds == null) { go(MePage.PHONE_TONES) }
        if (tones.kinds != null) NavRow("Radio tones", Icons.Outlined.Speaker, sub = tr("Tones on the radio's beeper"), last = true) { go(MePage.TONES) }
    }
    // Reset only when something was chosen.
    val own = SoundRows.rev.let { dk.maarse.app.Sounds.KINDS.any { (k, _) -> Node.prefs.sound(k).isNotEmpty() } }
    var resetting by remember { mutableStateOf(false) }
    if (own) Group(Modifier.padding(top = 8.dp)) { ListRow("Reset all to the phone's sound", leading = { Tile(Icons.Outlined.RestartAlt) }, trailing = Trailing.None, onClick = { resetting = true }) }
    if (resetting) ConfirmDialog("Reset all sounds?", "Every kind of message gets the phone's own notification sound again. Your own tones are kept.", "Reset",
        { for ((k, _) in dk.maarse.app.Sounds.KINDS) dk.maarse.app.Node.prefs.setSound(k, ""); SoundRows.bump() }, { resetting = false }, icon = Icons.Outlined.RestartAlt)
    GroupTitle("In the background")
    Group {
        BackgroundRow()
        NavRow("Hide the ongoing notice", value = tr("Android's setting"), last = true) {
            dk.maarse.app.Notify.channels(ctx)
            ctx.startActivity(Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, dk.maarse.app.Notify.CH_SERVICE))
        }
    }
}

// ---------- Appearance and language ----------

/** What the app looks like right now, and whether that comes from the phone: the same line on You and on Appearance. */
@Composable
internal fun lookLine(): String {
    val language = if (I18n.active == "en") "English" else I18n.languages.firstOrNull { it.code == I18n.active }?.name ?: I18n.active
    val theme = tr(if (Palette.c.dark) "dark" else "light")
    val follows = I18n.choice == I18n.AUTO && ThemeChoice.value == ""
    return if (follows) tr("Follows the phone") + " · " + language.replaceFirstChar { it.lowercase() } + ", " + theme else "$language, $theme"
}

/** The Appearance page: language and theme. */
@Composable
internal fun AppearancePage() {
    val ctx = LocalContext.current
    var sheet by remember { mutableStateOf<String?>(null) }
    val langs = listOf(I18n.AUTO to tr("Follow the phone"), "en" to "English") + I18n.languages.map { it.code to it.name }
    Group(Modifier.padding(top = 8.dp)) {
        NavRow("Language", value = langs.firstOrNull { it.first == I18n.choice }?.second ?: langs[0].second) { sheet = "lang" }
        NavRow("Theme", value = tr(themeName(ThemeChoice.value)), last = true) { sheet = "theme" }
    }
    val now = lookLine()
    PageNote(now)
    when (sheet) {
        "lang" -> Sheet("Language", { sheet = null }) { ChoiceList(langs, I18n.choice, raw = true) { I18n.setChoice(ctx, it); sheet = null } }
        "theme" -> Sheet("Theme", { sheet = null }) {
            ChoiceList(listOf("" to tr("Follow the phone"), "dark" to tr("Dark theme"), "light" to tr("Light theme")), ThemeChoice.value, raw = true) { ThemeChoice.set(it); sheet = null }
        }
    }
}

// Connected apps and services: AppsUi.kt.

// ---------- Help and about ----------

/** The help page: version, web page, welcome again, Android Auto and licences. */
@Composable
internal fun HelpPage(onWelcome: () -> Unit, onLicences: () -> Unit) {
    val ctx = LocalContext.current
    val version = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
    Group(Modifier.padding(top = 8.dp)) {
        ListRow("Version", trailing = Trailing.Value(version))
        RowDivider()
        NavRow("Help", value = "maarse.dk") { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://maarse.dk"))) }
        NavRow("Show the welcome again", sub = tr("Go through the first steps")) { onWelcome() }
        NavRow("Android Auto") { PageNav.open(MePage.CAR) }
        NavRow("Licences", last = true) { onLicences() }
    }
}

/** Android Auto (Help › Android Auto): what Må:rse shows on the car's screen. */
@Composable
internal fun CarPage() {
    PageIntro("On the car's screen Må:rse has the map, messages, sensors, Are you OK?, position and the emergency message.")
    Group(Modifier.padding(top = 8.dp)) {
        val rows = listOf("Map and wardriving" to Icons.Outlined.Map, "Messages (read aloud and answer)" to Icons.Outlined.ChatBubbleOutline,
            "Sensors" to Icons.Outlined.Sensors, "Are you OK?" to Icons.Outlined.Favorite, "Position" to Icons.Outlined.LocationOn, "Emergency message" to Icons.Outlined.Sos)
        rows.forEachIndexed { i, (t, icon) ->
            ListRow(t, leading = { Tile(icon) }, trailing = Trailing.None)
            if (i < rows.lastIndex) RowDivider(60.dp)
        }
    }
}

/** The open-source parts the app is built from. */
@Composable
internal fun LicencesPage() {
    PageIntro("Må:rse is built with these open-source parts. Thanks to everyone who made them.")
    Group(Modifier.padding(top = 8.dp)) {
        val parts = listOf(
            "Jetpack Compose, AndroidX, Material" to "Apache License 2.0",
            "Kotlin" to "Apache License 2.0",
            "ZXing (QR codes)" to "Apache License 2.0",
            "OpenStreetMap map data" to "ODbL 1.0",
            "Rust crates of the Må:rse node" to "MIT / Apache License 2.0",
        )
        parts.forEachIndexed { i, (t, l) ->
            ListRow(tr(t), sub = l, raw = true, trailing = Trailing.None)
            if (i < parts.lastIndex) RowDivider()
        }
    }
}

// ---------- Bluetooth and administrators ----------

/** The Bluetooth page: the radio's own code and name. */
@Composable
internal fun BluetoothPage() {
    val conn by Node.conn.collectAsState()
    // The radio's code and name are the radio's, whoever is the node: asked directly, or past the host when the radio is the phone's modem.
    val direct = conn.mode == Mode.BLE && conn.state == Conn.State.ONLINE
    val modem = conn.mode != Mode.BLE && ModemBridge.connected && !dk.maarse.app.UsbRadio.isUsb(Node.prefs.bleAddress)
    if (!direct && !modem) { Hint("Connect the radio over Bluetooth first."); return }
    val own by Node.blePin.collectAsState()
    val bleName by Node.bleName.collectAsState()
    LaunchedEffect(direct, modem) { radioSend(Cmd.getBlePin()); radioSend(Cmd.getBleName()) }
    var sheet by remember { mutableStateOf<String?>(null) }
    Text(tr("The code must be typed when a phone or computer wants to use the radio over Bluetooth."), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        style = Type.rowSub, color = Palette.c.textSub)
    Group {
        NavRow("Bluetooth code", Icons.Outlined.Lock, value = own?.let { tr(if (it) "Own code (6 digits)" else "Factory code") }) { sheet = "code" }
        NavRow("Bluetooth name", Icons.Outlined.Bluetooth, value = bleName, last = true) { sheet = "name" }
    }
    when (sheet) {
        "code" -> BleCodeSheet(::radioSend) { sheet = null }
        "name" -> BleNameSheet(bleName, ::radioSend) { sheet = null }
    }
}

/** Sends a frame to the radio, directly or past the host. */
private fun radioSend(frame: ByteArray) { if (Node.conn.value.mode == Mode.BLE) Node.send(frame) else ModemBridge.send(frame) }

/** Mockup sheet ble-code: a new 6-digit code, twice. */
@Composable
private fun BleCodeSheet(send: (ByteArray) -> Unit, onDismiss: () -> Unit) {
    val input = remember { CodeInput() }
    EditSheet(tr("Bluetooth code"), onDismiss) {
        CodeFields(input)
        Text(tr("Phones and computers that already use the radio must type the new code. The node never sends the code."), style = Type.rowSub, color = Palette.c.textSub)
        PrimaryButton(tr("Save code"), { input.value()?.let { pin -> Node.blePin.value = null; send(Cmd.setBlePin(pin)); onDismiss() } }, Modifier.fillMaxWidth())
    }
}

/** Mockup sheet ble-name: the name phones and computers see; empty gives the factory name back. */
@Composable
private fun BleNameSheet(current: String?, send: (ByteArray) -> Unit, onDismiss: () -> Unit) {
    var name by remember(current) { mutableStateOf(current ?: "") }
    // The radio's name is plain ASCII: æ, ø and å cannot be used, and the person is told.
    var dropped by remember { mutableStateOf(false) }
    EditSheet(tr("Bluetooth name"), onDismiss) {
        GuideField(name, { v -> val f = v.filter { c -> c.code in 0x20..0x7e }; dropped = f.length != v.length; name = f.take(20) }, tr("Name"))
        Text(tr("Only letters a-z, numbers and common characters."), style = Type.rowSub, color = if (dropped) Palette.c.bad else Palette.c.textSub)
        Text(tr("Empty gives the factory name back."), style = Type.rowSub, color = Palette.c.textSub)
        PrimaryButton(tr("Save"), { Node.bleName.value = null; send(Cmd.setBleName(name.trim())); send(Cmd.getBleName()); onDismiss() }, Modifier.fillMaxWidth(), enabled = current != null)
    }
}
