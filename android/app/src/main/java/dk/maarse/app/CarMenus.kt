package dk.maarse.app

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import dk.maarse.app.ui.NodeKind
import dk.maarse.app.ui.kindOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// The car's menus, in the same order as the phone: Contacts and You (Chats is CarMessagesScreen). The car allows six
// rows in a list and five screens on top of each other, so no list here is longer and nothing is nested deeper.

/** A car header with a back button and [title]. */
private fun header(title: String) = Header.Builder().setStartHeaderAction(Action.BACK).setTitle(title).build()

/** How many rows the car allows in a list. */
private fun limit(context: CarContext) =
    context.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)

/** Shows a long toast on the car screen. */
private fun toast(context: CarContext, text: String) = CarToast.makeText(context, text, CarToast.LENGTH_LONG).show()

/** A screen that is one list. [rows] is asked again every few seconds while the screen shows. */
abstract class CarListScreen(carContext: CarContext, private val title: String, private val every: Long = 5_000, private val live: Boolean = true) : Screen(carContext) {
    private var job: kotlinx.coroutines.Job? = null
    /** What the list on the screen says now. */
    private var shown = ""

    /** The rows' texts and switches as one string, to see whether anything changed. */
    private fun signature() = rows().joinToString { it.title + it.text + it.on }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            /** Polls and redraws the list while the screen is shown; a list that is not live is redrawn once at most. */
            override fun onStart(owner: LifecycleOwner) {
                job = lifecycleScope.launch {
                    var first = true
                    while (true) {
                        poll()
                        // The first answer is shown soon; after that the list is looked at now and then.
                        delay(if (first) 1_000 else every)
                        first = false
                        // Only what changed is redrawn: the car counts redraws.
                        if (signature() != shown) invalidate()
                        // The car counts a list with other rows as a new screen, and allows only a few.
                        if (!live && shown.isNotEmpty()) break
                    }
                }
            }

            /** Stops the polling. */
            override fun onStop(owner: LifecycleOwner) { job?.cancel() }
        })
    }

    /** One row: [open] makes it lead on, [on] with [set] makes it a switch. */
    class Item(val title: String, val text: String = "", val on: Boolean? = null, val set: ((Boolean) -> Unit)? = null, val open: (() -> Unit)? = null)

    /** The rows of the list as they are now. */
    abstract fun rows(): List<Item>
    /** Asks the node for what the list needs; nothing by default. */
    open fun poll() {}
    open val empty: String get() = tr("Nothing here yet")

    /** Opens another car screen. */
    protected fun go(screen: Screen) = screenManager.push(screen)

    /** Builds the list from [rows], keeping only as many as the car allows. */
    override fun onGetTemplate(): Template {
        val items = ItemList.Builder().setNoItemsMessage(empty)
        shown = signature()
        val all = rows()
        val room = limit(carContext)
        // Only what fits is shown: the car has no way to reach the rest.
        val fits = all.take(room)
        fits.forEach { item ->
            val row = Row.Builder().setTitle(item.title.ifBlank { "–" })
            if (item.text.isNotBlank()) row.addText(item.text)
            val set = item.set
            if (item.on != null && set != null) row.setToggle(Toggle.Builder { set(it); invalidate() }.setChecked(item.on).build())
            else item.open?.let { open -> row.setBrowsable(true); row.setOnClickListener { open() } }
            items.addItem(row.build())
        }
        return frame(ListTemplate.Builder().setHeader(header(title)).setSingleList(items.build()).build())
    }

    /** Where the list is put: it fills the screen unless a screen wants it beside the map. */
    protected open fun frame(list: ListTemplate): Template = list
}

/** When a node was last heard, in words. */
private fun heard(n: NodeEntry) = if (n.lastHeard <= 0) tr("Not heard yet") else {
    val min = ((System.currentTimeMillis() - n.lastHeard) / 60_000).coerceAtLeast(0)
    when { min < 1 -> tr("Heard just now"); min < 60 -> tr("Heard {0} min ago", min); min < 1440 -> tr("Heard {0} h ago", min / 60); else -> tr("Heard {0} days ago", min / 1440) }
}

/** The spoken name of a node. */
private fun name(addr: String) = CarInbox.spokenName(Node.label(addr))

/** The addresses that are sensors. */
private fun sensorAddresses() = Sensors.list.value.orEmpty().map { it.node }.toSet()

// ---------- Contacts ----------

/** The car's Contacts list: people, repeaters and sensors. */
class CarContactsScreen(carContext: CarContext, private val map: CarMapController) : CarListScreen(carContext, tr("Contacts")) {
    /** Refreshes the sensor list. */
    override fun poll() { Sensors.refresh() }

    /** The three groups with their counts. */
    override fun rows(): List<Item> {
        val nodes = Node.nodes.value.values.filter { it.addr !in sensorAddresses() }
        val repeaters = nodes.count { kindOf(it) == NodeKind.REPEATER }
        val sensors = Sensors.list.value.orEmpty()
        val alarms = sensors.count { it.alarm != null }
        return listOf(
            Item(tr("People"), tr("{0} known", nodes.size - repeaters)) { go(CarNodesScreen(carContext, map, repeaters = false)) },
            Item(tr("Repeaters"), tr("{0} known", repeaters)) { go(CarNodesScreen(carContext, map, repeaters = true)) },
            Item(tr("Sensors"), if (alarms > 0) tr("{0} with an alarm", alarms) else tr("{0} known", sensors.size)) { go(CarSensorsScreen(carContext)) },
        )
    }
}

/** People or repeaters, the named ones first, then the ones heard last. */
private class CarNodesScreen(carContext: CarContext, private val map: CarMapController, private val repeaters: Boolean) :
    CarListScreen(carContext, tr(if (repeaters) "Repeaters" else "People"), live = false) {
    override val empty get() = tr("Nobody heard yet")

    /** The nodes of this kind that are not sensors, nicknamed first. */
    override fun rows(): List<Item> = Node.nodes.value.values
        .filter { (kindOf(it) == NodeKind.REPEATER) == repeaters && it.addr !in sensorAddresses() }
        .sortedWith(compareByDescending<NodeEntry> { Node.nicknames.value.containsKey(it.addr) }.thenByDescending { it.lastHeard })
        .map { n -> Item(name(n.addr), heard(n)) { go(CarNodeScreen(carContext, map, n.addr, repeaters)) } }
}

/** One person or repeater: what is known and what can be done. */
private class CarNodeScreen(carContext: CarContext, private val map: CarMapController, private val addr: String, private val repeater: Boolean) :
    CarListScreen(carContext, name(addr)) {
    /** Starts a call to this node when the phone app has the microphone permission. */
    private fun call() {
        // The car cannot ask for the microphone: the phone must have allowed it.
        if (carContext.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            toast(carContext, tr("Allow the microphone on the phone first"))
        else { Calls.start(addr); invalidate() }
    }

    /** Call, or hang up: a car without its own call screen has no other way to end it. */
    private fun callRow(): Item? {
        val s = Calls.state.value
        if (repeater || !Calls.possible() || !CallTelecom.available) return null
        if (s.phase == Calls.Phase.IDLE || s.peer != addr) return Item(tr("Call this person"), tr("Over the internet")) { call() }
        return Item(tr("Hang up"), if (s.phase == Calls.Phase.CALLING) tr("Calling…") else "") { Calls.hangup(); invalidate() }
    }

    /** Last heard, distance, battery, call and either a connection test or a quick message. */
    override fun rows(): List<Item> {
        val n = Node.nodes.value[addr] ?: return emptyList()
        return listOfNotNull(
            Item(tr("Last heard"), heard(n)),
            n.hops?.let { Item(tr("Distance in the network"), if (it == 0) tr("Direct") else if (it == 1) tr("1 hop") else tr("{0} hops", it)) },
            n.mv?.let { Item(tr("Battery"), "%.1f V".format(it / 1000.0)) },
            callRow(),
            if (repeater) Item(tr("Connection test"), tr("Loss and round trip")) { go(CarToolScreen(carContext, map, PingTool(addr))) }
            else Item(tr("Send a quick message")) { go(CarQuickReplyScreen(carContext, "dm:$addr", name(addr))) },
        )
    }
}

// ---------- sensors ----------

/** A sensor value with its unit, or a dash. */
private fun reading(c: SensorChan) = c.value?.let { (if (it == Math.floor(it)) "%.0f".format(it) else "%.1f".format(it)) + " " + c.unit }?.trim() ?: "–"

/** How old a reading is: a number without its age can mislead. */
private fun age(t: Long): String? {
    if (t <= 0) return null
    val min = ((System.currentTimeMillis() / 1000 - t) / 60).coerceAtLeast(0)
    return when { min < 1 -> tr("just now"); min < 60 -> tr("{0} min ago", min); min < 1440 -> tr("{0} h ago", min / 60); else -> tr("{0} days ago", min / 1440) }
}

/** The sensors and what they read. With a [map] it is a panel beside the map, without one it fills the screen. */
class CarSensorsScreen(carContext: CarContext, private val map: CarMapController? = null) : CarListScreen(carContext, tr("Sensors")) {
    override val empty get() = tr("No sensors")
    /** Refreshes the sensor list. */
    override fun poll() { Sensors.refresh() }

    /** With a map the list is a panel beside it, else it fills the screen. */
    override fun frame(list: ListTemplate): Template = map?.let {
        MapWithContentTemplate.Builder().setContentTemplate(list).setMapController(it.buttons()).build()
    } ?: list

    /** Favourites first, each with up to three readings and its alarm. */
    override fun rows(): List<Item> = Sensors.list.value.orEmpty()
        .sortedWith(compareByDescending<SensorInfo> { it.favourite }.thenBy { it.title })
        .map { s ->
            val values = s.channels.filter { c -> s.outputs.none { it.chan == c.chan } }.take(3).joinToString(" · ") { reading(it) }
            val text = listOfNotNull(values.ifBlank { null }, s.alarm?.let { tr("Alarm: {0}", it) } ?: if (s.quiet) tr("No news for a while") else null).joinToString(" · ")
            Item(s.title, text) { go(CarSensorScreen(carContext, s.node)) }
        }
}

/** One sensor: its alarm, its switches, its readings and the alarms it has had. */
private class CarSensorScreen(carContext: CarContext, private val node: String) :
    CarListScreen(carContext, Sensors.list.value?.firstOrNull { it.node == node }?.title ?: tr("Sensor")) {
    /** Refreshes the sensor list. */
    override fun poll() { Sensors.refresh() }

    /** The alarm, the outputs as switches, the readings that fit in six rows and the history. */
    override fun rows(): List<Item> {
        val s = Sensors.list.value?.firstOrNull { it.node == node } ?: return emptyList()
        val raised = s.alarm
        val alarm = Item(tr("Alarm"), if (raised == null) tr("None") else raised + " · " + tr("Press to mark it as seen"),
            open = if (raised == null) null else ({ Sensors.dismiss(node); toast(carContext, tr("Marked as seen")) }))
        val outputs = s.outputs.map { o ->
            val on = o.wanted ?: o.on ?: false
            Item(outputName(o.name, o.output), if (o.waiting) tr("Waiting for the sensor") else "", on = on, set = { want ->
                Sensors.setOutput(node, o.output, want, null) { error -> if (error != null) toast(carContext, error) else Sensors.refresh() }
            })
        }
        val history = Item(tr("Alarm history")) { go(CarAlarmsScreen(carContext, node)) }
        // Six rows: alarm and switches first, the history last, readings in what is left.
        val free = 6 - outputs.size - 2
        val readings = s.channels.filter { c -> s.outputs.none { it.chan == c.chan } }.take(free.coerceAtLeast(0))
            .map { Item(tr(it.name.ifBlank { "Reading" }), listOfNotNull(reading(it), age(it.t)).joinToString(" · ")) }
        return listOf(alarm) + outputs + readings + history
    }
}

/** The alarm history of one sensor. */
private class CarAlarmsScreen(carContext: CarContext, private val node: String) : CarListScreen(carContext, tr("Alarm history")) {
    private var alarms: List<Triple<Long, Boolean, String>> = emptyList()
    override val empty get() = tr("No alarms")

    init { Sensors.alarms(node) { alarms = it; invalidate() } }

    /** Each alarm with its time, newest first. */
    override fun rows(): List<Item> = alarms.sortedByDescending { it.first }.map { (t, raised, text) ->
        Item(text.ifBlank { tr("Alarm") }, java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(t * 1000)) +
            " · " + tr(if (raised) "started" else "ended"))
    }
}

// ---------- You ----------

/** The network's state in words. */
private fun networkStatus(): String {
    val conn = Node.conn.value
    return when {
        conn.state != Conn.State.ONLINE -> tr("Not connected")
        Node.offline.value -> tr("No connection")
        else -> tr("All good")
    }
}

/** The top-level menu behind the person button: everything the car offers apart from messages, in a few plain groups. */
class CarMenuScreen(carContext: CarContext, private val map: CarMapController, private val warDrive: () -> Unit) : CarListScreen(carContext, tr("Menu")) {
    /** The entries of the car menu. */
    override fun rows(): List<Item> = listOf(
        Item(tr("Contacts"), tr("Friends and repeaters nearby")) { go(CarContactsScreen(carContext, map)) },
        Item(tr("Map"), tr("What the map shows, wardriving")) { go(CarMapMenuScreen(carContext, map, warDrive)) },
        Item(tr("Emergency message"), tr("Sends your position to #nød and your favourites")) { go(CarEmergencyScreen(carContext, map)) },
        Item(tr("Are you OK?"), if (CheckIn.active) tr("It is on") else tr("A contact gets an alarm if you stop answering")) { go(CarCheckInScreen(carContext)) },
        Item(tr("Radio and settings"), tr("Network, radio, tools, name, sounds")) { go(CarYouScreen(carContext, map)) },
    )
}

/** What the map shows and wardriving, in one place: the switches, then the trip. */
class CarMapMenuScreen(carContext: CarContext, private val map: CarMapController, private val warDrive: () -> Unit) : CarListScreen(carContext, tr("Map")) {
    /** The map overlays, then wardriving when the equipment is set up on the phone. */
    override fun rows(): List<Item> {
        val rows = overlayItems(carContext, map).toMutableList()
        val active = Mapping.state.value.active
        // Without the equipment entered on the phone there is no wardriving to offer.
        if (active || Mapping.ready(carContext) != Mapping.Start.NO_SETUP) {
            rows += Item(if (active) tr("Stop wardriving") else tr("Start wardriving"),
                if (active) tr("A trip is running") else tr("Measures coverage while you drive")) { warDrive(); invalidate() }
            rows += Item(tr("Wardriving options"), tr("Report, scanning, next repeater")) { go(CarWarDriveOptionsScreen(carContext)) }
        }
        return rows
    }
}

/** The rows that switch what is drawn on the car's ordinary map. Each flips the setting the phone's layer sheet uses, and the map is redrawn at once. */
internal fun overlayItems(context: CarContext, map: CarMapController): List<CarListScreen.Item> = map.overlays().map { o ->
    when (o) {
        CarMap.Overlay.SHARED -> CarListScreen.Item(tr("Shared map"), tr("Everybody's published coverage"), on = SharedMap.on.value,
            set = { SharedMap.set(context, it); map.draw() })
        CarMap.Overlay.WAR_DRIVING -> CarListScreen.Item(tr("Wardriving cells"), tr("Where your radio has heard others"), on = History.showCoverage,
            set = { History.showCoverage = it; map.draw() })
        CarMap.Overlay.ROUTE -> CarListScreen.Item(tr("Route"), tr("The latest trip"), on = CarSettings.showRoute(context),
            set = { CarSettings.setShowRoute(context, it); map.draw() })
    }
}

/** The car's "Radio and settings" list. */
class CarYouScreen(carContext: CarContext, private val map: CarMapController) : CarListScreen(carContext, tr("Radio and settings")) {
    /** Network, radio, tools and settings. */
    override fun rows(): List<Item> = listOf(
        Item(tr("Network"), networkStatus()) { go(CarNetworkScreen(carContext, map)) },
        Item(tr("Radio"), tr("Connection, battery, GPS")) { go(CarRadioScreen(carContext, map)) },
        Item(tr("Tools"), tr("Spectrum, scan, signal")) { go(CarToolsScreen(carContext, map)) },
        Item(tr("Settings"), tr("Name, sounds, language, MeshCore")) { go(CarSettingsScreen(carContext)) },
    )
}

/** The network page of the car. */
private class CarNetworkScreen(carContext: CarContext, private val map: CarMapController) : CarListScreen(carContext, tr("Network")) {
    /** Asks for status, neighbours and, on a host, backbones. */
    override fun poll() {
        Node.send(Cmd.getStats())
        Node.send(Cmd.getNeighbors())
        if (Calls.possible()) Node.send(Cmd.getBackbones())
    }

    /** Status, neighbours, alerts, connection test and crawl. */
    override fun rows(): List<Item> {
        val links = Node.backbones.value.size
        val alerts = Node.alerts.value
        return listOf(
            Item(tr("Status"), networkStatus() + " · " + if (links == 1) tr("1 internet connection") else tr("{0} internet connections", links)),
            Item(tr("Neighbours"), if (Node.neighbors.value.size == 1) tr("1 radio nearby") else tr("{0} radios nearby", Node.neighbors.value.size)) { go(CarNeighboursScreen(carContext)) },
            Item(tr("Alerts"), alerts.lastOrNull()?.text ?: tr("None received")),
            Item(tr("Connection test"), tr("Loss and round trip")) { go(CarPickNodeScreen(carContext, tr("Connection test"), repeatersOnly = false) { CarToolScreen(carContext, map, PingTool(it)) }) },
            Item(tr("Network crawl"), tr("Who hears whom")) { go(CarPickNodeScreen(carContext, tr("Network crawl"), repeatersOnly = true) { CarToolScreen(carContext, map, CrawlTool(it)) }) },
        )
    }

    /** Adds "Announce" to the header of the list. */
    override fun onGetTemplate(): Template {
        val list = super.onGetTemplate() as ListTemplate
        // "Announce now" is an action of this page, not a seventh row.
        val announce = Action.Builder().setTitle(tr("Announce")).setOnClickListener {
            Node.send(Cmd.announce()); toast(carContext, tr("Announced"))
        }.build()
        return ListTemplate.Builder().setHeader(Header.Builder().setStartHeaderAction(Action.BACK).setTitle(tr("Network")).addEndHeaderAction(announce).build())
            .setSingleList(list.singleList!!).build()
    }
}

/** The radios heard nearby. */
private class CarNeighboursScreen(carContext: CarContext) : CarListScreen(carContext, tr("Neighbours"), live = false) {
    override val empty get() = tr("No radio heard nearby")
    /** Asks for the neighbours. */
    override fun poll() { Node.send(Cmd.getNeighbors()) }
    /** Each neighbour with its signal. */
    override fun rows(): List<Item> = Node.neighbors.value.sortedBy { it.prefix }.map { Item(Node.nodes.value.keys.firstOrNull { a -> a.startsWith(it.prefix) }?.let { a -> name(a) } ?: it.prefix, tr("Signal {0} dB", it.snr)) }
}

/** The radio's page. */
private class CarRadioScreen(carContext: CarContext, private val map: CarMapController) : CarListScreen(carContext, tr("Radio")) {
    /** Asks for the status values. */
    override fun poll() { Node.send(Cmd.getStats()) }

    /** Battery, GPS and whether the phone's GPS may stand in. */
    override fun rows(): List<Item> {
        val s = Node.stats.value
        return listOf(
            Item(tr("Battery and temperature"), s[85]?.let { "$it %" } ?: "–") { go(CarToolScreen(carContext, map, PowerTool())) },
            Item(tr("GPS"), s[103]?.let { tr("{0} satellites in use", it) } ?: "–") { go(CarToolScreen(carContext, map, GpsTool(map))) },
            Item(tr("Use the phone's GPS"), tr("When the radio has no position of its own"), on = Node.prefs.usePhoneGps, set = {
                Node.setUsePhoneGps(it); map.startLocation(); map.draw()
            }),
        )
    }
}

/** The experimental tools on the car screen. */
private class CarToolsScreen(carContext: CarContext, private val map: CarMapController) : CarListScreen(carContext, tr("Tools")) {
    /** A row that opens a tool. */
    private fun tool(t: CarTool) = Item(t.title, t.about) { go(CarToolScreen(carContext, map, t)) }

    /** The four tools that need no node chosen. */
    override fun rows(): List<Item> = listOf(
        tool(ScanTool()), tool(SpectrumTool()), tool(SignalTool()), tool(DhtTool()),
    )
}

/** Options of wardriving. */
private class CarWarDriveOptionsScreen(carContext: CarContext) : CarListScreen(carContext, tr("Wardriving")) {
    /** Save the report, scan while wardriving, show the next repeater. */
    override fun rows(): List<Item> = listOf(
        Item(tr("Save wardriving report"), tr("A table in the phone's Downloads folder")) {
            val file = Mapping.save(carContext)
            toast(carContext, if (file != null) tr("Saved in Downloads: {0}", file) else tr("Nothing to save yet"))
        },
        Item(tr("Scan while wardriving"), tr("Asks who is in reach; uses a little airtime"), on = Mapping.scanning(carContext), set = { Mapping.setScanning(carContext, it) }),
        Item(tr("Next repeater"), tr("Shows the next repeater ahead while driving"), on = CarSettings.nextRepeater(carContext), set = { CarSettings.setNextRepeater(carContext, it) }),
    )
}

/** "Are you OK?": answer it, end it, or start it with someone. */
private class CarCheckInScreen(carContext: CarContext) : CarListScreen(carContext, tr("Are you OK?")) {
    override val empty get() = tr("No contacts to ask")

    /** While a trip runs: "I am OK" and stop; else the nicknamed people to start one with, every 30 minutes. */
    override fun rows(): List<Item> {
        if (CheckIn.active) return listOf(
            Item(tr("I am OK"), tr("Starts the time again")) { CheckIn.ok(carContext); toast(carContext, tr("Good. The time starts again.")) },
            Item(tr("Stop"), tr("Turns it off")) { CheckIn.end(carContext); invalidate() },
        )
        return Node.nodes.value.values.filter { kindOf(it) != NodeKind.REPEATER && Node.nicknames.value.containsKey(it.addr) }
            .sortedByDescending { it.lastHeard }.map { n ->
                Item(name(n.addr), tr("Ask me every 30 minutes")) {
                    val why = CheckIn.blocked()
                    if (why.isNotEmpty()) toast(carContext, tr(why)) else { CheckIn.start(carContext, n.addr, 30); invalidate() }
                }
            }
    }
}

/** The car's settings page. */
private class CarSettingsScreen(carContext: CarContext) : CarListScreen(carContext, tr("Settings")) {
    /** Name and position, notifications, language and ATAK. */
    override fun rows(): List<Item> {
        val atak = Node.prefs.atak
        return listOf(
            Item(tr("Name and position"), Node.me.value?.name.orEmpty()) { go(CarPositionScreen(carContext)) },
            Item(tr("Notifications and sounds"), tr("Messages and channels")) { go(CarNotificationsScreen(carContext)) },
            Item(tr("Language"), if (I18n.choice == I18n.AUTO) tr("Automatic") else I18n.languages.firstOrNull { it.code == I18n.choice }?.name ?: "English") { go(CarLanguageScreen(carContext)) },
            Item("ATAK", tr("Share with the ATAK app on the phone"), on = atak, set = { AtakBridge.setEnabled(it) }),
        )
    }
}

/** Which messages notify. */
private class CarNotificationsScreen(carContext: CarContext) : CarListScreen(carContext, tr("Notifications and sounds")) {
    /** Switches for direct and channel messages. */
    override fun rows(): List<Item> = listOf(
        Item(tr("Direct messages"), tr("Notify when someone writes to you"), on = Node.prefs.notifyMessages, set = { Node.prefs.notifyMessages = it }),
        Item(tr("Channel messages"), tr("Notify about new messages in your channels"), on = Node.prefs.notifyChannels, set = { Node.prefs.notifyChannels = it }),
    )
}

/** Choice of language. */
private class CarLanguageScreen(carContext: CarContext) : CarListScreen(carContext, tr("Language")) {
    /** Automatic, English and the shipped languages; a choice goes back to the first screen. */
    override fun rows(): List<Item> =
        (listOf(I18n.AUTO to tr("Automatic"), "en" to "English") + I18n.languages.map { it.code to it.name }).map { (code, label) ->
            Item(label, if (I18n.choice == code) tr("Chosen") else "") { I18n.setChoice(carContext, code); screenManager.popToRoot() }
        }
}

/** How precisely others see where you are. */
private class CarPositionScreen(carContext: CarContext) : CarListScreen(carContext, tr("Name and position")) {
    /** Asks the node for the sharing settings. */
    override fun poll() { Node.send(Cmd.getSharing()) }

    /** The two sharing switches, once the node has answered. */
    override fun rows(): List<Item> {
        val s = Node.sharing.value ?: return emptyList()
        /** Sends the sharing settings with one value changed and reads them back. */
        fun send(prec: Int = s.prec, telemetry: Boolean = s.telemetry) {
            Node.send(Cmd.setSharing(prec, (s.lat * 1e7).toInt(), (s.lon * 1e7).toInt(), telemetry, s.moves, s.carry))
            Node.send(Cmd.getSharing())
        }
        return listOf(
            Item(tr("Share my position"), tr("Roughly where you are"), on = s.prec > 0, set = { send(prec = if (it) 1 else 0) }),
            Item(tr("Share battery and uptime"), tr("Helps others see if a device is healthy."), on = s.telemetry, set = { send(telemetry = it) }),
        )
    }
}

/** The two buttons on the car's map: Messages, and the menu (the person button) that holds everything else. */
fun carTabs(context: CarContext, push: (Screen) -> Unit, map: CarMapController, warDrive: () -> Unit): ActionStrip {
    /** A map button that opens a screen. */
    fun button(icon: Int, open: () -> Screen) = Action.Builder().setIcon(carIcon(context, icon)).setOnClickListener { push(open()) }
        .apply { if (BuildConfig.CAR_NAVIGATION) setFlags(Action.FLAG_IS_PERSISTENT) }.build()
    return ActionStrip.Builder()
        .addAction(button(R.drawable.ic_message) { CarMessagesScreen(context) })
        .addAction(button(R.drawable.ic_person) { CarMenuScreen(context, map, warDrive) })
        .build()
}
