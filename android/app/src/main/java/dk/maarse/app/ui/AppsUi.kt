package dk.maarse.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.SatelliteAlt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dk.maarse.app.AtakBridge
import dk.maarse.app.Mode
import dk.maarse.app.Node
import dk.maarse.app.tr
import kotlinx.coroutines.delay

// Connected apps and services (You › Connected apps): ATAK, APRS, MQTT and the satellite link as rows of their own,
// and the guide "Connect an app". APRS, MQTT and the satellite link are gateways of the node on this phone: their
// pages show the same settings as the phone node's settings page (settings.txt), nothing new on the host.

/**
 * The page Connected apps: ATAK, APRS, MQTT and the satellite link with their on or off state, and the guide to
 * connect one.
 */
@Composable
internal fun AppsPage(go: (MePage) -> Unit) {
    val ctx = LocalContext.current
    val conn by Node.conn.collectAsState()
    val host = conn.mode == Mode.PHONE
    var guide by remember { mutableStateOf(false) }
    val atak = Node.prefs.atak
    val on = mapOf("aprs" to gatewayOn(ctx, "aprs"), "mqtt" to gatewayOn(ctx, "mqtt"), "satellite" to gatewayOn(ctx, "satellite"))
    PageIntro("Other apps and networks Må:rse can talk to.")
    if (!atak && on.values.none { it }) {
        EmptyScene(Scene.NET, tr("No apps connected"), tr("The guide connects ATAK, APRS or Home Assistant."), button = tr("Connect an app"), onButton = { guide = true })
    }
    Group(Modifier.padding(top = 8.dp)) {
        NavRow("ATAK", Icons.Outlined.Map, value = tr(if (atak) "On" else "Off")) { go(MePage.ATAK) }
        NavRow("APRS (amateur radio)", Icons.Outlined.Radio, value = tr(if (on["aprs"] == true) "On" else "Off")) { go(MePage.APRS) }
        NavRow("MQTT / Home Assistant", Icons.Outlined.Hub, value = tr(if (on["mqtt"] == true) "On" else "Off")) { go(MePage.MQTT) }
        NavRow("Satellite link", Icons.Outlined.SatelliteAlt, value = tr(if (on["satellite"] == true) "On" else "Off"), last = true) { go(MePage.SATELLITE) }
    }
    if (atak || on.values.any { it }) Group(Modifier.padding(top = 16.dp)) { NavRow("Connect an app", Icons.Outlined.Apps, last = true) { guide = true } }
    if (!host) PageNote("APRS, MQTT and the satellite link run in the node on this phone. They work when the phone is the node.")
    if (guide) FullGuide { AppsGuide(go) { guide = false } }
}

/** One gateway of the phone node (aprs, mqtt, satellite): a line about it, then its settings. */
@Composable
internal fun GatewayPage(key: String) {
    PageIntro(
        when (key) {
            "aprs" -> "APRS is for licensed radio amateurs. Without a call sign nothing is sent."
            "mqtt" -> "Sends sensor values and messages to a broker, for example Home Assistant."
            else -> "Slow and costs money per message, so only the most important things are sent."
        },
    )
    if (key == "mqtt") Banner(BannerKind.WARN, Icons.Outlined.Hub, tr("The password is stored unencrypted"), tr("Use one that only works for MQTT."), Modifier.padding(vertical = 8.dp)) {}
    HostSection(server = false, only = key)
}

/** The apps the guide can connect. */
private enum class AppKind { ATAK, APRS, MQTT }
/** The steps of the guide. */
private enum class AppStep { WHICH, SETUP, TEST, DONE, FAILED }

/** The guide "Connect an app": which app, its few settings, a test, and the result. */
@Composable
internal fun AppsGuide(go: (MePage) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var step by rememberSaveable { mutableStateOf(AppStep.WHICH) }
    var kind by rememberSaveable { mutableStateOf(AppKind.ATAK) }
    var call by rememberSaveable { mutableStateOf(hostFlag(ctx, "--aprs-call") ?: "") }
    var pass by rememberSaveable { mutableStateOf(hostFlag(ctx, "--aprs-passcode") ?: "") }
    var finest by rememberSaveable { mutableStateOf(hostFlag(ctx, "--aprs-finest") ?: "") }
    var broker by rememberSaveable { mutableStateOf(hostFlag(ctx, "--mqtt") ?: "") }
    var user by rememberSaveable { mutableStateOf(hostFlag(ctx, "--mqtt-user") ?: "") }
    var secret by rememberSaveable { mutableStateOf(hostFlag(ctx, "--mqtt-pass") ?: "") }
    var posSheet by remember { mutableStateOf(false) }
    var checks by remember { mutableStateOf(listOf("run", "wait", "wait")) }
    val name = when (kind) { AppKind.ATAK -> "ATAK"; AppKind.APRS -> "APRS"; AppKind.MQTT -> "MQTT" }
    val ready = when (kind) { AppKind.ATAK -> true; AppKind.APRS -> call.isNotBlank(); AppKind.MQTT -> broker.isNotBlank() }
    val order = AppStep.entries.take(4)
    /** One step back in the guide, or closes it from the first step. */
    fun back() { when (step) { AppStep.WHICH -> onClose(); AppStep.SETUP -> step = AppStep.WHICH; else -> step = AppStep.SETUP } }

    // The test: switch the app on, then wait for a sign of life where the node reports one.
    LaunchedEffect(step) {
        if (step != AppStep.TEST) return@LaunchedEffect
        checks = listOf("run", "wait", "wait")
        when (kind) {
            AppKind.ATAK -> AtakBridge.setEnabled(true)
            AppKind.APRS -> setHostFlags(ctx, mapOf("--aprs-call" to call, "--aprs-is" to (hostFlag(ctx, "--aprs-is")?.ifBlank { null } ?: "rotate.aprs2.net:14580"),
                "--aprs-passcode" to pass, "--aprs-finest" to finest))
            AppKind.MQTT -> setHostFlags(ctx, mapOf("--mqtt" to broker, "--mqtt-user" to user, "--mqtt-pass" to secret))
        }
        delay(1500); checks = listOf("done", "run", "wait")
        delay(1500); checks = listOf("done", "done", "run")
        // APRS says whether it reached the server; ATAK and MQTT have no answer to wait for here.
        var ok: Boolean? = if (kind == AppKind.APRS) null else true
        var waited = 0
        while (ok == null && waited < 20) {
            Node.hostCall("GET", "/api/settings") { code, body -> if (code == 200) gatewayConnected(runCatching { org.json.JSONObject(body) }.getOrNull(), "aprs")?.let { if (it) ok = true } }
            delay(1000); waited++
        }
        checks = listOf("done", "done", if (ok == true) "done" else "bad")
        step = if (ok == true) AppStep.DONE else AppStep.FAILED
    }

    GuideScaffold(
        "Connect an app", (order.indexOf(step).takeIf { it >= 0 } ?: 3), order.size, onBack = ::back, onClose = onClose,
        primary = when (step) { AppStep.WHICH -> "Next"; AppStep.SETUP -> "Connect"; AppStep.TEST -> null; AppStep.DONE -> "Done"; AppStep.FAILED -> "Try again" },
        primaryEnabled = step != AppStep.SETUP || ready,
        onPrimary = {
            when (step) {
                AppStep.WHICH -> step = AppStep.SETUP
                AppStep.SETUP -> step = AppStep.TEST
                AppStep.DONE -> onClose()
                AppStep.FAILED -> step = AppStep.SETUP
                AppStep.TEST -> {}
            }
        },
    ) {
        when (step) {
            AppStep.WHICH -> {
                GuideQuestion(null, "Which app?")
                ChoiceCard(Icons.Outlined.Map, "ATAK", tr("Your Må:rse contacts on ATAK's map"), kind == AppKind.ATAK) { kind = AppKind.ATAK }
                ChoiceCard(Icons.Outlined.Radio, "APRS", tr("For licensed radio amateurs"), kind == AppKind.APRS) { kind = AppKind.APRS }
                ChoiceCard(Icons.Outlined.Hub, "MQTT / Home Assistant", tr("Sensor values in your smart home"), kind == AppKind.MQTT) { kind = AppKind.MQTT }
            }
            AppStep.SETUP -> when (kind) {
                AppKind.ATAK -> {
                    GuideQuestion(null, "ATAK")
                    Group {
                        listOf("Open ATAK", "Settings › Network Preferences", tr("Manage Outputs › add 127.0.0.1:{0}", Node.prefs.atakListenPort)).forEachIndexed { i, t ->
                            ListRow(t, raw = i == 2, leading = { StepNumber(i + 1) }, trailing = Trailing.None)
                            if (i < 2) RowDivider(56.dp)
                        }
                    }
                    GuideNote(tr("ATAK's input port {0}, Må:rse listens on {1}. The standard ports fit ATAK on the same phone.", Node.prefs.atakInPort, Node.prefs.atakListenPort), raw = true)
                }
                AppKind.APRS -> {
                    GuideQuestion(null, "APRS")
                    GuideField(call, { call = it.uppercase().take(9) }, tr("Your call sign"))
                    GuideField(pass, { pass = it.filter(Char::isDigit).take(5) }, tr("Passcode"))
                    Group { NavRow("Position detail", value = tr(aprsDetail(finest)), last = true) { posSheet = true } }
                    GuideNote("APRS internet server: rotate.aprs2.net. It can be changed in the Advanced view.")
                    if (posSheet) Sheet("Position detail on APRS", { posSheet = false }) {
                        ChoiceList(listOf("" to tr("About 1 km (default)"), "10km" to tr("About 10 km"), "precise" to tr("Exact (about 1 m)")), finest, raw = true) { finest = it; posSheet = false }
                    }
                }
                AppKind.MQTT -> {
                    GuideQuestion(null, "MQTT / Home Assistant")
                    GuideField(broker, { broker = it.trim() }, tr("Broker, e.g. homeassistant.local:1883"))
                    GuideField(user, { user = it }, tr("User name"))
                    GuideField(secret, { secret = it }, tr("Password"))
                    GuideNote("Stored unencrypted in the data folder.")
                }
            }
            AppStep.TEST -> {
                GuideQuestion(null, "Testing the connection")
                GuideChecks(listOf("Connecting", "Sending a test", "Waiting for an answer").mapIndexed { i, t -> Triple(tr(t), checks[i], "") })
            }
            AppStep.DONE -> GuideResult(true, tr("{0} is connected", name), tr("You can switch it off again under Connected apps."))
            AppStep.FAILED -> GuideResult(false, tr("No connection"), tr("Check the address, the port and the password."))
        }
    }
}

/** The label of an APRS position detail setting. */
private fun aprsDetail(v: String) = when (v) { "10km" -> "About 10 km"; "precise" -> "Exact (about 1 m)"; else -> "About 1 km (default)" }

/** A numbered step in a list (1, 2, 3) as in the mockup's numbered rows. */
@Composable
internal fun StepNumber(n: Int) {
    val p = Palette.c
    androidx.compose.foundation.layout.Box(
        Modifier.size(26.dp).clip(androidx.compose.foundation.shape.CircleShape).background(p.accentContainer),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) { androidx.compose.material3.Text("$n", style = Type.rowSub.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), color = p.accent) }
}
