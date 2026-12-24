package dk.maarse.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

/** Må:rse on the car screen (Android Auto): a map of the mesh, messages and wardriving. */
class MaarseCarService : CarAppService() {
    /** Allows only the car hosts of the library's allow list. */
    // Only Google's own car hosts (Android Auto, also with the Desktop Head Unit) may connect.
    override fun createHostValidator(): HostValidator =
        HostValidator.Builder(applicationContext).addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()

    /** Makes the session of one car connection. */
    override fun onCreateSession(): Session = object : Session() {
        private var map: CarMapController? = null
        /** Creates the map controller and the first screen. */
        override fun onCreateScreen(intent: Intent): Screen {
            val controller = CarMapController(carContext, this).also { map = it }
            CarSettings.forgetAutoStart(carContext)
            return CarHomeScreen(carContext, controller)
        }

        /** Redraws when the car changes between light and dark. */
        override fun onCarConfigurationChanged(newConfiguration: Configuration) { map?.draw() }
    }
}

/** The car's own choices (the menu on the car screen). */
object CarSettings {
    /** The preferences file of the car's choices. */
    private fun prefs(context: Context) = context.getSharedPreferences("car", Context.MODE_PRIVATE)
    /** Whether the next repeater ahead is shown; on by default. */
    fun nextRepeater(context: Context) = prefs(context).getBoolean("next", true)
    /** Stores whether the next repeater is shown. */
    fun setNextRepeater(context: Context, on: Boolean) = prefs(context).edit().putBoolean("next", on).apply()
    /** The route driven this trip, on the car map (the phone's own switch lives only on its map screen). On by default. */
    fun showRoute(context: Context) = prefs(context).getBoolean("route", true)
    /** Stores whether the route is shown. */
    fun setShowRoute(context: Context, on: Boolean) = prefs(context).edit().putBoolean("route", on).apply()
    /** Wardriving used to be able to start by itself; the stored choice is removed. */
    fun forgetAutoStart(context: Context) = prefs(context).edit().remove("auto").apply()
}

/**
 * The map, as free as the car's rules allow: three buttons in the corner and a panel of a single line (a map
 * app has to have a panel). Everything else the radio reports is drawn small on the map.
 */
private class CarHomeScreen(carContext: CarContext, private val map: CarMapController) : Screen(carContext) {
    private var shown = ""
    private var shownUnread = 0
    private var sensorButton: String? = null
    private var announced: String? = null
    private var job: Job? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            /** Watches what the panel says and announces new repeaters while the screen is shown. */
            override fun onStart(owner: LifecycleOwner) {
                job = lifecycleScope.launch {
                    combine(listOf(Node.nodes, Node.unread, History.spots, Mapping.state, Sensors.list)) { it.toList() }
                        .conflate().collect {
                            announceNewRepeater()
                            if (map.summary() != shown || unread() != shownUnread || sensorLabel() != sensorButton) invalidate()
                            delay(2000)
                        }
                }
            }

            /** Stops watching. */
            override fun onStop(owner: LifecycleOwner) { job?.cancel() }
        })
    }

    /** Says once when wardriving has heard a new repeater. */
    private fun announceNewRepeater() {
        val newest = Mapping.state.value.newest
        if (newest != null && newest != announced) {
            announced = newest
            toast(tr("New repeater heard: {0}", CarInbox.spokenName(Node.label(newest))))
        }
    }

    /** Shows a long toast. */
    private fun toast(text: String) = CarToast.makeText(carContext, text, CarToast.LENGTH_LONG).show()

    /** Unread messages over all chats. */
    private fun unread() = Node.unread.value.values.sum()

    /** The text of the sensors button: how many have an alarm. */
    private fun sensorLabel(): String? {
        val sensors = Sensors.list.value.orEmpty()
        if (sensors.isEmpty()) return null
        val alarms = sensors.count { it.alarm != null }
        return if (alarms > 0) tr("Sensors: {0} with an alarm", alarms) else tr("Sensors")
    }

    /** Stops wardriving, or starts it: a warning screen first, or a request for what is missing. */
    private fun startOrStop() {
        if (Mapping.state.value.active) {
            Mapping.stop()
            toast(tr("Wardriving stopped"))
        } else when (Mapping.ready(carContext)) {
            Mapping.Start.OK -> screenManager.push(CarWarDriveWarningScreen(carContext, map))
            Mapping.Start.NO_RADIO -> toast(tr("Wardriving needs a radio"))
            Mapping.Start.NO_SETUP -> {}
            Mapping.Start.NO_LOCATION -> askForLocation()
        }
        map.draw()
        invalidate()
    }

    /** Asks for location permission on the phone, then starts the location and redraws. */
    private fun askForLocation() {
        carContext.requestPermissions(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) { _, _ ->
            map.startLocation(); map.draw(); invalidate()
        }
    }

    /** The first car screen: the map with a one-line panel, or the bare map in the navigation build. */
    override fun onGetTemplate(): Template {
        shown = map.summary()
        shownUnread = unread()
        // Two buttons only, to leave the map free: Messages, and the menu that holds the rest (wardriving included).
        val actions = carTabs(carContext, { screenManager.push(it) }, map) { startOrStop() }
        // The private navigation build: nothing but the map and the buttons.
        if (BuildConfig.CAR_NAVIGATION) return NavigationTemplate.Builder()
            .setActionStrip(actions).setMapActionStrip(map.mapButtons()).setPanModeListener { }.build()
        // One row, to leave the map as much room as possible: the host decides the panel's width, only its
        // height is ours. For those who have sensors the row is also the handle of the sensor panel.
        sensorButton = sensorLabel()
        val row = Row.Builder().setTitle(sensorButton ?: "Må:rse").addText(shown)
        if (sensorButton != null) row.setBrowsable(true).setOnClickListener { screenManager.push(CarSensorsScreen(carContext, map)) }
        val rows = ItemList.Builder().addItem(row.build())
        val panel = ListTemplate.Builder().setSingleList(rows.build()).build()
        return MapWithContentTemplate.Builder()
            .setContentTemplate(panel)
            .setActionStrip(actions)
            .setMapController(map.buttons())
            .build()
    }
}
