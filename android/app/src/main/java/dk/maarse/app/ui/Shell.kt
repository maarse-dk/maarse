package dk.maarse.app.ui

import androidx.compose.material.icons.outlined.Add
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Public
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.key
import androidx.compose.runtime.DisposableEffect
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dk.maarse.app.History
import dk.maarse.app.Node
import dk.maarse.app.Sensors
import kotlinx.coroutines.delay

/**
 * The four fixed tabs of the design direction: Chats (conversations; people are found with Search and + New chat),
 * Map, Explore (Pages) and You (your equipment, the network and the settings).
 */
enum class Tab(val title: String) { CHATS("Chats"), MAP("Map"), EXPLORE("Explore"), YOU("You") }

/** Pages behind the You place. */
enum class MePage(val title: String) {
    MESHCORE("MeshCore"), NODE("Profile and account"), RADIO("Role and regions"), APP("Notifications and sound"), ATAK("ATAK"),
    HOST("Internet and sharing"), FIRMWARE("Firmware"), FLASH("New radio by cable"), TONES("Radio tones"), WARDRIVING("Wardriving"), WAR_FOUND("Found on this trip"),
    EXPERIMENTAL("Tools"), RADIOHOME("Radio"), NETHOME("Network"), TROUBLE("Troubleshooting"), X_SPECTRUM("Spectrum"), X_RECORDINGS("Recordings"), X_GPS("GPS"), X_NEIGHBOURS("Signal per neighbour"), X_POWER("Battery and temperature"), X_PING("Connection test"), X_CRAWL("Network crawl"), X_DHT("DHT check"), X_SIGHT("Sight"), X_AIM("Antenna aiming"), X_WALK("Range walk"), X_FOX("Fox hunt"), X_OK("Are you OK?"), X_JOURNEY("A message's journey"),
    TRAFFIC("Traffic and debugging"), APPEARANCE("Appearance and language"),
    BATCH("Change several repeaters"),
    SHARE_PAGES("Your Pages"),
    SHARE_APP("Share Må:rse"),
    SENSORS("Sensors"), REPEATERS("Repeaters"),
    HELP("Help and about"), LICENCES("Licences"), APPS("Connected apps and services"), BLUETOOTH("Bluetooth"), ADMINS("Administrators"),
    X_EMERGENCY("Emergency message"), SERVER("Server on this phone"), PAGES_SETTINGS("Pages settings"), FOLLOWERS("Following this phone"), PHONE_TONES("Tones"),
    APRS("APRS (amateur radio)"), MQTT("MQTT / Home Assistant"), SATELLITE("Satellite link"), CAR("Android Auto"), BACKUP("Backup and restore"), OFFLINE_MAP("Offline map"),
}

/** The guides that are a screen of their own. More move here with stage 4 of the migration plan. */
enum class GuideId { CHANNEL }

sealed interface Screen {
    data object Home : Screen
    /** Search chats and people (Chats › Search), with the filters All, Unread, Direct and Channels. */
    data object ChatSearch : Screen
    data class Chat(val conv: String) : Screen
    data class Contact(val addr: String) : Screen
    /** A repeater (or another node you administer): status hero and the segments Overview, Radio, Neighbours, Advanced. */
    data class Manage(val addr: String) : Screen
    /** A guide (stepper), full screen. */
    data class Flow(val guide: GuideId) : Screen
    /** The MeshCore nodes heard by the MeshCore radio; [node] opens one of them at once. */
    data class McNodes(val node: String? = null) : Screen
    /** The top of the You place. */
    data object Me : Screen
    data class Page(val page: MePage) : Screen
    data class Net(val page: NetPage) : Screen
    data object Welcome : Screen
    data object WelcomeAccount : Screen
    data object WelcomeShare : Screen
    data object WelcomeRadio : Screen
    /** Sensors (Nodes > Sensors): one sensor, the start page, the designer, a rule and the test-and-send page. */
    data class Sensor(val node: String) : Screen
    data object SensorStart : Screen
    data object SensorDesign : Screen
    data class SensorRule(val index: Int) : Screen
    data object SensorSend : Screen
    /** Sub-pages of one sensor (by node address): its outputs and relays, its owners and its alarm history. */
    data class SensorOutputs(val node: String) : Screen
    data class SensorOwners(val node: String) : Screen
    data class SensorAlarms(val node: String) : Screen
}

/** One screen as text ("kind:argument", with ; and newlines escaped), for [Nav.save]. */
internal fun encodeScreen(s: Screen): String {
    /** URL encodes a screen argument. */
    fun e(x: String) = java.net.URLEncoder.encode(x, "UTF-8")
    return when (s) {
        Screen.Home -> "home"
        is Screen.Chat -> "chat:" + e(s.conv)
        is Screen.Contact -> "contact:" + e(s.addr)
        is Screen.Manage -> "manage:" + e(s.addr)
        Screen.ChatSearch -> "chatsearch"
        is Screen.Flow -> "flow:" + s.guide.name
        is Screen.McNodes -> "mcnodes:" + e(s.node.orEmpty())
        Screen.Me -> "me"
        is Screen.Page -> "page:" + s.page.name
        is Screen.Net -> "net:" + s.page.name
        is Screen.Sensor -> "sensor:" + e(s.node)
        Screen.SensorStart -> "sensorstart"
        Screen.SensorDesign -> "sensordesign"
        is Screen.SensorRule -> "sensorrule:" + s.index
        Screen.SensorSend -> "sensorsend"
        is Screen.SensorOutputs -> "sensoroutputs:" + e(s.node)
        is Screen.SensorOwners -> "sensorowners:" + e(s.node)
        is Screen.SensorAlarms -> "sensoralarms:" + e(s.node)
        else -> "home"
    }
}

/** Reads a screen back from its saved text; unknown text gives null. */
internal fun decodeScreen(t: String): Screen? {
    /** URL decodes a screen argument. */
    fun d(x: String) = java.net.URLDecoder.decode(x, "UTF-8")
    val arg = t.substringAfter(":", "")
    return when (t.substringBefore(":")) {
        "chat" -> Screen.Chat(d(arg))
        "contact" -> Screen.Contact(d(arg))
        "manage" -> Screen.Manage(d(arg))
        "chatsearch" -> Screen.ChatSearch
        "flow" -> GuideId.entries.firstOrNull { it.name == arg }?.let { Screen.Flow(it) }
        "mcnodes" -> Screen.McNodes(d(arg).ifEmpty { null })
        "me" -> Screen.Me
        "page" -> MePage.entries.firstOrNull { it.name == (if (arg == "ACCOUNT") "NODE" else arg) }?.let { Screen.Page(it) }
        "net" -> NetPage.entries.firstOrNull { it.name == arg }?.let { Screen.Net(it) }
        "sensor" -> Screen.Sensor(d(arg))
        "sensorstart" -> Screen.SensorStart
        "sensordesign" -> Screen.SensorDesign
        "sensorrule" -> arg.toIntOrNull()?.let { Screen.SensorRule(it) }
        "sensorsend" -> Screen.SensorSend
        "sensoroutputs" -> Screen.SensorOutputs(d(arg))
        "sensorowners" -> Screen.SensorOwners(d(arg))
        "sensoralarms" -> Screen.SensorAlarms(d(arg))
        else -> null
    }
}

/**
 * Navigation: four places in a bar (Chats, Map, Explore, You). Each place has a small stack of screens
 * (a chat, a contact, a sub-page). Sub-pages and chats have a back arrow and no bar.
 * Back: one step back; with nothing left to go back to it goes to Chats, and from Chats it leaves the app.
 * A tap on a place always shows its top; only an open chat is remembered (it is a screen of its own).
 */
/** Opens the connection sheet from pages that have no callback for it. Set by the shell. */
object ConnectNav { var open: () -> Unit = {} }

/** Opens a page of You from places that have no callback for it. Set by the shell. */
object PageNav { var open: (MePage) -> Unit = {} }

/** Opens a sensor from pages that have no callback for it. Set by the shell. */
object SensorNav { var open: (String) -> Unit = {} }

/** The app's navigation: the shown tab, one screen stack per tab, the first-start screens and the open sheets. */
class Nav(start: Screen) {
    private val stacks = Tab.entries.associateWith { mutableStateListOf<Screen>() }
    var tab by mutableStateOf(Tab.CHATS)
    var sheet by mutableStateOf(false)
    /** The New chat sheet (the + in Chats) is open. */
    var newChat by mutableStateOf(false)
    /** Counts taps on the tab that is already shown: its list goes to the top. */
    var reselected by androidx.compose.runtime.mutableIntStateOf(0)
    /** Wide windows: the list beside the open screen was touched last. */
    var listTouched = false
    /** The first-start screens (no bar), until they are done. */
    var welcome by mutableStateOf(start.takeIf { it == Screen.Welcome || it == Screen.WelcomeAccount || it == Screen.WelcomeShare || it == Screen.WelcomeRadio })
    val top: Screen get() = welcome ?: stacks.getValue(tab).lastOrNull() ?: Screen.Home
    /** A MeshCore conversation is open on the Chats place: it is a screen without the bar. */
    val mcChatOpen: Boolean get() = welcome == null && tab == Tab.CHATS && stacks.getValue(tab).isEmpty() && McNav.open != null
    val canGoBack get() = mcChatOpen || stacks.getValue(tab).isNotEmpty() || tab != Tab.CHATS
    /** Empties the screen stack of Chats. */
    fun clearChats() = stacks.getValue(Tab.CHATS).clear()
    /**
     * Opens a screen: a chat goes to the person's address; first-start screens, Pages and You switch place, others are
     * pushed on the tab's stack.
     */
    fun go(screen: Screen) {
        // One address per person: a chat opened on a device address opens on the person's address.
        val s = if (screen is Screen.Chat) Screen.Chat(Node.canonConv(screen.conv)) else screen
        // Picked in the list beside an open screen: it takes that screen's place.
        if (listTouched) {
            listTouched = false
            val st = stacks.getValue(tab)
            st.clear()
        }
        when {
            s == Screen.Welcome || s == Screen.WelcomeAccount || s == Screen.WelcomeShare || s == Screen.WelcomeRadio -> welcome = s
            // Pages is the Explore tab.
            s == Screen.Net(NetPage.PAGES) -> select(Tab.EXPLORE, reset = false)
            s == Screen.Me -> select(Tab.YOU)
            else -> stacks.getValue(tab).add(s)
        }
    }
    /** Goes back one step: pops the screen, else closes the MeshCore chat, else returns to Chats. */
    fun back() {
        val st = stacks.getValue(tab)
        if (st.isNotEmpty()) st.removeAt(st.lastIndex)
        else if (mcChatOpen) { McNav.open = null; Node.mcAsk("overview") }
        else if (tab != Tab.CHATS) tab = Tab.CHATS
    }
    /** The place and the screens of every place as one string, kept across a restart of the activity (dark/light switch, rotation). */
    fun save(): String = tab.name + "\n" + Tab.entries.joinToString("\n") { t -> t.name + "=" + stacks.getValue(t).joinToString(";") { encodeScreen(it) } }
    /** Takes a [save]d state back; anything it does not understand is ignored. */
    fun restore(saved: String) {
        runCatching {
            val lines = saved.split("\n")
            val tabs = Tab.entries.associateBy { it.name }
            lines.drop(1).forEach { l ->
                val t = tabs[l.substringBefore("=")] ?: return@forEach
                val st = stacks.getValue(t)
                st.clear()
                l.substringAfter("=").split(";").filter { it.isNotEmpty() }.mapNotNull { decodeScreen(it) }.forEach { st.add(it) }
            }
            tab = tabs[lines[0]] ?: Tab.CHATS
        }
    }
    /** To a place's top (and leave the first-start screens). */
    fun home(t: Tab? = null) { welcome = null; t?.let { tab = it }; stacks.getValue(tab).clear() }
    /**
     * Switches to a tab; with reset its stack is emptied, and a tap on the tab already at its top counts as
     * reselected.
     */
    fun select(t: Tab, reset: Boolean = true) {
        if (reset) {
            if (t == tab && stacks.getValue(t).isEmpty()) reselected++
            stacks.getValue(t).clear()
        }
        tab = t
    }
}

/** The whole app: global dialogs, the shown screen in narrow or wide layout, sheets and overlays. */
@Composable
fun AppShell(nav: Nav) {
    ConnectNav.open = { nav.sheet = true }
    SensorNav.open = { nav.go(Screen.Sensor(it)) }
    PageNav.open = { nav.go(Screen.Page(it)) }
    LaunchedEffect(Unit) {
        while (true) {
            Node.pollMeshcoreUnread()
            delay(5_000)
        }
    }
    // A spectrum recording arrived (or "View scan" was tapped): show it.
    val recShow by dk.maarse.app.RadioRec.showRequest.collectAsState()
    LaunchedEffect(recShow) {
        if (recShow > 0 && nav.top != Screen.Page(MePage.X_RECORDINGS)) nav.go(Screen.Page(MePage.X_RECORDINGS))
    }
    BackHandler(nav.welcome == null && nav.canGoBack) { nav.back() }
    PagesNav.open = { nav.select(Tab.EXPLORE, reset = false) }
    PagesNav.contact = { nav.go(Screen.Contact(it)) }
    // Edge to edge: lift the whole app above the keyboard, and hide the tab bar while it is open,
    // so the text field of any screen stays visible.
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    val keyboardOpen = androidx.compose.foundation.layout.WindowInsets.Companion.isImeVisible
    // The welcome guide asks for the code itself (step 7): no second dialog over it.
    if (nav.welcome == null) OwnCodeDialog()
    PairingFailedDialog()
    CheckInDialog()
    val ownName by Node.askOwnName.collectAsState()
    if (ownName && nav.welcome == null) OwnNameSheet()
    val relink by Node.relinkAsked.collectAsState()
    if (relink != null) AlertDialog(
        onDismissRequest = { Node.relinkAsked.value = null },
        title = { Text("A device asks to be linked again") },
        text = { Text("A device asks to be linked to your account again. It was removed, or linked after your backup.") },
        confirmButton = { TextButton(onClick = { Node.relinkAsked.value = null; nav.go(Screen.Page(MePage.NODE)) }) { Text("Open") } },
        dismissButton = { TextButton(onClick = { Node.relinkAsked.value = null }) { Text("Later") } },
    )
    // Asked once of those who set the app up before the question was part of the welcome.
    var askFirmware by androidx.compose.runtime.remember { mutableStateOf(!dk.maarse.app.Node.prefs.firmwareAsked) }
    if (askFirmware && nav.welcome == null && dk.maarse.app.Node.prefs.onboarded) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        /** Saves the answer to the firmware question and fetches the firmware when wanted. */
        fun answer(keep: Boolean) {
            dk.maarse.app.Node.prefs.keepFirmware = keep
            askFirmware = false
            if (keep) dk.maarse.app.FirmwareLibrary.update(ctx)
        }
        AlertDialog(
            onDismissRequest = { askFirmware = false },
            title = { Text("Keep radio firmware on this phone?") },
            text = { Text("About 7 MB. Then a radio can be set up by cable without internet. You find it again under New radio by cable.") },
            confirmButton = { TextButton(onClick = { answer(true) }) { Text("Keep it") } },
            dismissButton = { TextButton(onClick = { answer(false) }) { Text("No thanks") } },
        )
    }
    Surface(Modifier.fillMaxSize().imePadding(), color = MaterialTheme.colorScheme.background) {
        val s = nav.top
        if (s == Screen.Welcome) Welcome(nav)
        else if (s == Screen.WelcomeAccount) WelcomeAccount(nav)
        else if (s == Screen.WelcomeShare) WelcomeShare(nav)
        else if (s == Screen.WelcomeRadio) WelcomeRadio(nav)
        else if (s is Screen.Flow) FlowContent(nav, s)
        else if (PageView.full && s == Screen.Home && nav.tab == Tab.EXPLORE) FullPage()
        else if (isWide()) WideLayout(nav, keyboardOpen)
        else {
            val mcChat = nav.mcChatOpen
            dk.maarse.app.Pages.version.collectAsState().value
            // An open Page is a page of its own: no tab bar under it (rule 1).
            val reading = nav.tab == Tab.EXPLORE && dk.maarse.app.Pages.url != null
            val onHome = s == Screen.Home && !mcChat && !reading
            Column(Modifier.fillMaxSize()) {
                // Screens without the bar keep clear of the system navigation bar themselves.
                Box(Modifier.weight(1f).then(if (onHome) Modifier else Modifier.aboveSystemBars())) {
                    ScreenContent(nav, s, mcChat)
                }
                if (onHome && !keyboardOpen) BottomBar(nav)
            }
        }
    }
    CallOverlay()
    if (nav.sheet) ConnectionSheet(onDismiss = { nav.sheet = false })
    if (nav.newChat) NewChatSheet(
        onDismiss = { nav.newChat = false },
        onOpen = { c -> nav.newChat = false; nav.home(Tab.CHATS); nav.go(Screen.Chat(c)) },
        onGuide = { nav.newChat = false; nav.go(Screen.Flow(GuideId.CHANNEL)) },
        onMeshcore = { nav.newChat = false; nav.home(Tab.CHATS) },
    )
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { UndoHost() }
}

/** A guide, over the whole screen (no bar). */
@Composable
private fun FlowContent(nav: Nav, s: Screen.Flow) {
    when (s.guide) {
        GuideId.CHANNEL -> ChannelGuide(onOpen = { c -> nav.home(Tab.CHATS); nav.go(Screen.Chat(c)) }, onClose = { nav.back() })
    }
}

/** The four tabs, on a tab's root only (not on sub-pages, chats or guides). */
@Composable
private fun BottomBar(nav: Nav) {
    val p = Palette.c
    Column {
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
        NavigationBar(containerColor = if (p.dark) p.surface else p.surface, tonalElevation = 0.dp) {
            Tab.entries.forEach { t ->
                NavigationBarItem(
                    selected = nav.tab == t, onClick = { nav.select(t) },
                    // Short labels on one line: a label must never wrap into two lines.
                    label = { Text(t.title, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip, style = Type.tag.copy(fontSize = 12.sp, fontWeight = if (nav.tab == t) FontWeight.Bold else FontWeight.Medium)) },
                    colors = NavigationBarItemDefaults.colors(
                        indicatorColor = p.accentContainer, selectedIconColor = p.accent, selectedTextColor = p.text,
                        unselectedIconColor = p.textSub, unselectedTextColor = p.textSub,
                    ),
                    icon = { TabIcon(t) },
                )
            }
        }
    }
}

/** A page alone on the screen; the phone's own bars come back with a swipe. */
@Composable
private fun FullPage() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? android.app.Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { bars?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    androidx.activity.compose.BackHandler { PageView.full = false }
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) { PagesPage() }
}

/** One screen (not the first-start ones), used by both layouts. */
@Composable
private fun ScreenContent(nav: Nav, s: Screen, mcChat: Boolean) {
    if (mcChat) Box(Modifier.statusBarsPadding()) { McChatScreen(McNav.open!!, onBack = nav::back) }
    else when (s) {
        Screen.Home -> Home(nav)
        is Screen.Chat -> Box(Modifier.statusBarsPadding()) {
            ChatScreen(s.conv, onBack = nav::back, onContact = { nav.go(Screen.Contact(it)) }, onRoute = { nav.go(Screen.Page(MePage.TRAFFIC)) }, onJourney = { nav.go(Screen.Page(MePage.X_JOURNEY)) })
        }
        is Screen.Contact -> Box(Modifier.statusBarsPadding()) {
            ContactPage(s.addr, onBack = nav::back, onChat = { c -> nav.home(Tab.CHATS); nav.go(Screen.Chat(c)) },
                onManage = { nav.go(Screen.Manage(it)) }, onJourney = { nav.go(Screen.Page(MePage.X_JOURNEY)) })
        }
        is Screen.Manage -> Box(Modifier.statusBarsPadding()) {
            RepeaterScreen(s.addr, onBack = nav::back, onChat = { c -> nav.home(Tab.CHATS); nav.go(Screen.Chat(c)) }, onJourney = { nav.go(Screen.Page(MePage.X_JOURNEY)) })
        }
        Screen.ChatSearch -> Box(Modifier.statusBarsPadding()) {
            ChatSearchScreen(onBack = nav::back, onOpen = { nav.go(Screen.Chat(it)) }, onMcNode = { nav.go(Screen.McNodes(it)) })
        }
        is Screen.Flow -> FlowContent(nav, s)
        is Screen.McNodes -> McNodesContent(nav, s)
        Screen.Me -> YouScreen(nav)
        is Screen.Page -> SubPage(s.page.shownTitle(), nav::back, actions = {
            if (s.page == MePage.SHARE_PAGES && !SharePagesNav.empty) BarIcon(Icons.Outlined.Add, "New page", { SharePagesNav.newPage = true })
        }) {
            LaunchedEffect(s.page) { RecentPages.add(s.page) }
            when (s.page) {
                MePage.PAGES_SETTINGS -> PagesSettingsPage()
                MePage.SENSORS -> SensorsPanel(onOpen = { nav.go(Screen.Sensor(it)) }, onNew = { nav.go(Screen.SensorStart) })
                MePage.REPEATERS -> RepeatersPage(onRepeater = { nav.go(Screen.Manage(it)) }, onMcRepeater = { nav.go(Screen.McNodes(it)) }, onConnect = { nav.sheet = true })
                else -> MePageContent(s.page, onNet = { nav.go(Screen.Net(it)) }, onConnect = { nav.sheet = true }, onRepeaterNode = { nav.go(Screen.McNodes(McNav.node)) },
                    onWelcome = { nav.go(Screen.Welcome) }, onBack = { nav.back() }) { nav.go(Screen.Page(it)) }
            }
        }
        is Screen.Net -> SubPage(s.page.title, nav::back) {
            LaunchedEffect(Unit) { NetNav.open = { nav.go(Screen.Net(it)) } }
            NetPageContent(s.page)
        }
        is Screen.Sensor -> SubPage("Sensor", nav::back) {
            SensorDetailScreen(s.node, onBack = nav::back, onEdit = { Sensors.openDesign(it, "blank"); nav.go(Screen.SensorDesign) },
                onOutputs = { nav.go(Screen.SensorOutputs(it)) }, onOwners = { nav.go(Screen.SensorOwners(it)) }, onAlarms = { nav.go(Screen.SensorAlarms(it)) })
        }
        Screen.SensorStart -> SubPage("Set up a sensor", nav::back) {
            SensorStartScreen(onPick = { Sensors.openDesign(null, it); nav.go(Screen.SensorDesign) }, onImported = { nav.go(Screen.SensorDesign) })
        }
        Screen.SensorDesign -> SubPage("Set up a sensor", nav::back) {
            SensorDesignScreen(onRule = { nav.go(Screen.SensorRule(it)) }, onSend = { nav.go(Screen.SensorSend) })
        }
        is Screen.SensorRule -> SubPage("Edit a rule", nav::back, actions = { androidx.compose.material3.TextButton(onClick = nav::back) { Text("Done") } }) { SensorRuleScreen(s.index, onBack = nav::back) }
        Screen.SensorSend -> SubPage("Test and send", nav::back) { SensorSendScreen() }
        is Screen.SensorOutputs -> SubPage("Outputs and relays", nav::back) { SensorOutputsScreen(s.node) }
        is Screen.SensorOwners -> SubPage("Owners", nav::back) { SensorOwnersScreen(s.node) }
        is Screen.SensorAlarms -> SubPage("Alarm history", nav::back) { SensorAlarmsScreen(s.node) }
        else -> {}
    }

}

/**
 * The MeshCore nodes, or one of them. A node's page has its own back arrow; when it was opened for one node, leaving
 * that node leaves the screen too.
 */
@Composable
private fun McNodesContent(nav: Nav, s: Screen.McNodes) {
    var started by androidx.compose.runtime.remember(s) { mutableStateOf(false) }
    LaunchedEffect(s) { if (s.node != null) McNav.node = s.node; started = true }
    LaunchedEffect(McNav.node, started) { if (started && s.node != null && McNav.node == null) nav.back() }
    if (McNav.node != null) Box(Modifier.fillMaxSize().statusBarsPadding()) { MeshCoreNodes(onChat = { nav.home(Tab.CHATS) }) }
    else SubPage("MeshCore nodes", { McNav.node = null; nav.back() }) { MeshCoreNodes(onChat = { nav.home(Tab.CHATS) }) }
}

/** The layout follows the window, not the device: from 600 dp wide there is room for a rail and two panes. */
@Composable
fun isWide() = LocalConfiguration.current.screenWidthDp >= 600

/** A low window (a phone lying down): the title rows are left out. */
@Composable
fun isShort() = LocalConfiguration.current.screenHeightDp < 480

private val LIST_WIDTH = 300.dp

/**
 * Wide windows: the four places are a rail on the left; chats, nodes and Settings show the list and what was
 * picked side by side. Other sub-pages use the whole window.
 */
@Composable
private fun WideLayout(nav: Nav, keyboardOpen: Boolean) {
    val s = nav.top
    val mcChat = nav.mcChatOpen
    // Picking a MeshCore conversation closes the Må:rse chat beside the list.
    LaunchedEffect(McNav.open) { if (McNav.open != null) nav.clearChats() }
    val you = nav.tab == Tab.YOU
    val detail = s is Screen.Chat || s is Screen.Contact || s is Screen.Manage
    val listPlace = nav.tab == Tab.CHATS && (s == Screen.Home || detail)
    Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)).aboveSystemBars()) {
        when {
            you && (s == Screen.Home || s is Screen.Page || s is Screen.Net) -> {
                Rail(nav, keyboardOpen)
                Box(Modifier.width(LIST_WIDTH).fillMaxHeight().paneTouched(nav, list = true)) { Home(nav) }
                VerticalDivider()
                Box(Modifier.weight(1f).fillMaxHeight().paneTouched(nav, list = false)) {
                    if (s != Screen.Home) key(s) { ScreenContent(nav, s, false) } else PaneHint("Choose a setting")
                }
            }
            listPlace -> {
                Rail(nav, keyboardOpen)
                Box(Modifier.width(LIST_WIDTH).fillMaxHeight().paneTouched(nav, list = true)) { Home(nav) }
                VerticalDivider()
                Box(Modifier.weight(1f).fillMaxHeight().paneTouched(nav, list = false)) {
                    // Keyed: what is typed in one chat must never show up in another.
                    if (mcChat || detail) key(if (mcChat) McNav.open else s) { ScreenContent(nav, s, mcChat) }
                    else PaneHint("Choose a chat")
                }
            }
            else -> {
                if (s == Screen.Home || detail) Rail(nav, keyboardOpen)
                Box(Modifier.weight(1f).fillMaxHeight().paneTouched(nav, list = false)) { key(s) { ScreenContent(nav, s, mcChat) } }
            }
        }
    }
}

/** Remembers which pane was touched last: what is picked in the list replaces what is beside it. */
private fun Modifier.paneTouched(nav: Nav, list: Boolean) = pointerInput(list) {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent(PointerEventPass.Initial)
            nav.listTouched = list
        }
    }
}

/** The hint shown in the empty pane. */
@Composable
private fun PaneHint(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The four places on the left. */
@Composable
private fun Rail(nav: Nav, keyboardOpen: Boolean) {
    if (keyboardOpen && isShort()) return
    val p = Palette.c
    NavigationRail(containerColor = p.surface) {
        Tab.entries.forEach { t ->
            NavigationRailItem(
                selected = nav.tab == t, onClick = { nav.select(t) },
                label = { Text(t.title, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip) },
                colors = NavigationRailItemDefaults.colors(indicatorColor = p.accentContainer, selectedIconColor = p.accent, unselectedIconColor = p.textSub, unselectedTextColor = p.textSub),
                icon = { TabIcon(t) },
            )
        }
    }
}

/** A place's icon with its unread numbers. */
@Composable
private fun TabIcon(t: Tab) {
    val unread by Node.unread.collectAsState()
    val mc by Node.meshcoreAccess.collectAsState()
    val icon: ImageVector = when (t) {
        Tab.CHATS -> Icons.AutoMirrored.Outlined.Chat; Tab.MAP -> Icons.Outlined.Map
        Tab.EXPLORE -> Icons.Outlined.Public; Tab.YOU -> Icons.Outlined.Person
    }
            // Må:rse unread in the primary colour; MeshCore unread as its own small violet badge.
            val n = if (t == Tab.CHATS) unread.values.sum() else 0
            val m = if (t == Tab.CHATS) mc.totalUnread else 0
            if (n > 0 || m > 0) BadgedBox(badge = {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (n > 0) Badge(Modifier.border(1.5.dp, Palette.c.surface, CircleShape), containerColor = Palette.c.accent, contentColor = Palette.c.onAccent) { Text(if (n > 99) "99+" else "$n") }
                    if (m > 0) Badge(Modifier.border(1.5.dp, Palette.c.surface, CircleShape), containerColor = Mc.color, contentColor = Mc.onColor) { Text(if (m > 99) "99+" else "$m") }
                }
            }) { Icon(icon, null) } else Icon(icon, null)
}

/** A sub-page with its top bar. */
@Composable
private fun SubPage(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SubTopBar(title, onBack) { actions() }
        Box(Modifier.weight(1f)) { content() }
    }
}

/** My picture: the person's initials, or "?" before a name is set. */
@Composable
fun MeAvatar(size: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    val me by Node.me.collectAsState()
    val name = me?.name?.takeIf { it.isNotBlank() } ?: "?"
    Box(Modifier.clip(CircleShape).clickable(onClick = onClick)) { Avatar(name, me?.addr ?: "me", size) }
}

/** The root of a tab with its top bar and content. */
@Composable
private fun Home(nav: Nav) {
    // Chats draws its own top bar (it shrinks with the list) and its one banner.
    if (nav.tab == Tab.CHATS) {
        Box(Modifier.fillMaxSize().statusBarsPadding()) {
            ChatsScreen(
                reselected = nav.reselected,
                onOpen = { nav.go(Screen.Chat(it)) }, onSearch = { nav.go(Screen.ChatSearch) }, onNew = { nav.newChat = true },
                onAlerts = { nav.go(Screen.Net(NetPage.ALERTS)) }, onSensor = { nav.go(Screen.Sensor(it)) }, onConnect = { nav.sheet = true },
            )
        }
        return
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        // The map (on a phone) and wardriving have their own bar over the map; an open Page has its own bar.
        val coverage by History.coverageOn.collectAsState()
        dk.maarse.app.Pages.version.collectAsState().value
        val reading = nav.tab == Tab.EXPLORE && dk.maarse.app.Pages.url != null
        if (!(nav.tab == Tab.MAP && (coverage || !isWide())) && !(isWide() && isShort() && nav.tab != Tab.YOU) && !reading && !(nav.tab == Tab.EXPLORE && PagesSearchState.on.value)) {
            RootTopBar(nav.tab.title, collapsed = nav.tab == Tab.YOU && youScroll.value > 24) {
                if (nav.tab == Tab.EXPLORE) {
                    BarLabelled(Icons.Outlined.Description, "Your Pages", { nav.go(Screen.Page(MePage.SHARE_PAGES)) })
                    BarLabelled(Icons.Outlined.Tune, "Settings", { nav.go(Screen.Page(MePage.PAGES_SETTINGS)) })
                }
            }
        }
        if (!reading) ConnectionBanner { nav.sheet = true }
        Box(Modifier.weight(1f)) {
            when (nav.tab) {
                Tab.CHATS -> {}
                Tab.MAP -> MapScreen(onNode = { nav.go(Screen.Contact(it)) }, onSensor = { nav.go(Screen.Sensor(it)) }, onMessage = { nav.go(Screen.Chat(it)) },
                    onWarDriving = { nav.go(Screen.Page(MePage.WARDRIVING)) })
                // Until stage 5: today's Pages browser in the Explore frame.
                Tab.EXPLORE -> PagesPage(onExit = { dk.maarse.app.Pages.home() })
                Tab.YOU -> YouScreen(nav)
            }
        }
    }
}
