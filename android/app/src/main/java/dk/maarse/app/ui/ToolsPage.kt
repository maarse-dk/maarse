package dk.maarse.app.ui

import androidx.compose.material3.Text as RawText
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Sos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.maarse.app.Conn
import dk.maarse.app.History
import dk.maarse.app.Mode
import dk.maarse.app.Node
import dk.maarse.app.tr

/** A tool on the Tools page: its page, the small picture on its card and the line under the name. */
private data class ToolCard(val page: MePage, val art: Art, val sub: String, val advanced: Boolean = false, val needsRadio: Boolean = false)

/** The name of a page in the simple view: plain words for the two tools whose names are jargon. */
fun MePage.shownTitle(): String = if (SettingsView.advanced) title else when (this) {
    MePage.X_SIGHT -> "Find with the camera"
    MePage.WARDRIVING -> "Wardriving"
    else -> title
}

private enum class Art { PULSE, SOS, JOURNEY, PING, LIST, NODES, SIGHT, GAUGE, ANTENNA, WALK, BUBBLES, WAVE, BARS, RING }

/** The Tools page (You › Tools): safety, troubleshooting, finding radios, coverage and air, as cards with a picture. */
@Composable
fun ToolsPage(onGo: (MePage) -> Unit, troubleFirst: Boolean = false) {
    val coverage by History.coverageOn.collectAsState()
    var keep by remember { mutableStateOf(History.keep) }
    val trip by dk.maarse.app.CheckIn.trip.collectAsState()
    val conn by Node.conn.collectAsState()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val radio = conn.state == Conn.State.ONLINE && (conn.mode == Mode.BLE || dk.maarse.app.ModemBridge.connected)
    val adv = SettingsView.advanced
    val favs = Node.prefs.favUsers.size
    val saved = dk.maarse.app.SweepStore.items.collectAsState().value.size
    val groups = listOf(
        "Safety" to listOf(
            ToolCard(MePage.X_OK, Art.PULSE, if (trip != null) tr("It is on") else Node.prefs.favUsers.firstOrNull()?.let { tr("{0} gets the alarm", friendlyName(Node.label(it))) } ?: tr("A contact gets the alarm")),
            ToolCard(MePage.X_EMERGENCY, Art.SOS, if (adv) (if (favs == 0) "#nød" else tr("#nød and {0}", plural(favs, "favourite"))) else if (favs == 0) tr("Sends to the emergency channel") else tr("Sends to the emergency channel and {0}", plural(favs, "favourite"))),
        ),
        "Troubleshooting" to listOf(
            ToolCard(MePage.X_JOURNEY, Art.JOURNEY, tr("See the way to someone")),
            ToolCard(MePage.X_PING, Art.PING, tr("How well messages get through")),
            ToolCard(MePage.TRAFFIC, Art.LIST, tr("Every packet, live"), advanced = true),
            ToolCard(MePage.X_CRAWL, Art.NODES, tr("Who hears whom"), advanced = true),
            ToolCard(MePage.X_DHT, Art.RING, tr("Does the backbone DHT work"), advanced = true),
        ),
        "Find radios" to listOf(
            ToolCard(MePage.X_SIGHT, Art.SIGHT, tr(if (adv) "Point with the camera" else "See which way it is")),
            ToolCard(MePage.X_FOX, Art.GAUGE, tr("Find a hidden radio"), needsRadio = true),
            ToolCard(MePage.X_AIM, Art.ANTENNA, tr("Turn the antenna right"), advanced = true, needsRadio = true),
        ),
        "Coverage and air" to listOf(
            ToolCard(MePage.X_WALK, Art.WALK, tr("Where a repeater can be reached"), needsRadio = true),
            ToolCard(MePage.WARDRIVING, Art.BUBBLES, tr("Where your radio hears the network"), needsRadio = true),
            ToolCard(MePage.X_SPECTRUM, Art.WAVE, tr("Who is on the air"), advanced = true, needsRadio = true),
            ToolCard(MePage.X_RECORDINGS, Art.BARS, if (saved == 0) tr("Recordings") else plural(saved, "saved scan"), advanced = true),
        ),
    )
    var hidden = 0
    // The "Troubleshooting" shortcut shows that group at the top.
    (if (troubleFirst) groups.sortedBy { it.first != "Troubleshooting" } else groups).forEach { (title, all) ->
        val cards = all.filter { adv || !it.advanced }
        hidden += all.size - cards.size
        GroupTitle(title)
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            cards.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { c -> ToolTile(c, Modifier.weight(1f), needs = c.needsRadio && !radio) { onGo(c.page) } }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
    Group(Modifier.padding(top = 16.dp)) {
        NavRow("My repeaters", Icons.Outlined.Router, sub = tr("Shortcut · You › Network › Repeaters"), shortcut = true, last = true) { onGo(MePage.REPEATERS) }
    }
    GroupTitle("Options")
    Group {
        ToggleRow("Keep history", "Battery, noise and neighbours for 7 days. Stays on the phone.", keep, last = !adv) { keep = it; History.keep = it }
        // The wardriving layer is also under Map › Layers; here only in the Advanced view.
        if (adv) ToggleRow("Show wardriving on the map", "An extra layer on the map: where your radio has heard others.", coverage, last = true) { History.showCoverage = it }
    }
    // The count of hidden items comes last, as in the mockup.
    if (hidden > 0) {
        Text(tr(if (hidden == 1) "1 technical item is hidden in the Simple view." else "{0} technical items are hidden in the Simple view.", hidden),
            Modifier.fillMaxWidth().padding(top = 12.dp), style = Type.rowSub, color = Palette.c.textSub, textAlign = TextAlign.Center)
        SecondaryButton("Turn on Advanced view", { SettingsView.set(true) }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    }
}

/** One tool card with its drawing, name and line; a warning dot when it needs a radio. */
@Composable
private fun ToolTile(c: ToolCard, modifier: Modifier, needs: Boolean, onClick: () -> Unit) {
    val p = Palette.c
    Column(modifier.clip(Radius.card).background(p.surface).clickable(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().height(80.dp).background(p.accentContainer), contentAlignment = Alignment.Center) {
            ToolArtDrawing(c.art, Modifier.fillMaxWidth().height(80.dp))
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp).heightIn(min = 52.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // Two to a row: with a large system font a long word (Netværks-crawl) would break in the middle, so the title steps down a little.
            val big = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f
            Text(c.page.shownTitle(), style = Type.rowTitle.copy(fontWeight = FontWeight.Bold).let { if (big) it.copy(fontSize = it.fontSize * 0.8f) else it }, color = p.text, maxLines = 2)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (needs) StatusDot(Dot.WARN, 7.dp)
                RawText(if (needs) tr("Needs a radio") else c.sub, style = Type.rowSub.copy(fontSize = 12.5.sp, lineHeight = 16.sp), color = p.textSub, maxLines = 2)
            }
        }
    }
}

/** The small line drawings on the tool cards, in the accent colour (decoration only). */
@Composable
private fun ToolArtDrawing(art: Art, modifier: Modifier) {
    val a = Palette.c.accent
    val bg = Palette.c.accentContainer
    Canvas(modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
        val w = size.width; val h = size.height; val st = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round)
        /** Draws a line through points given as fractions of the canvas. */
        fun line(vararg pts: Pair<Float, Float>) {
            val path = Path(); pts.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x * w, y * h) else path.lineTo(x * w, y * h) }; drawPath(path, a, style = st)
        }
        when (art) {
            Art.PULSE -> line(0f to .55f, .3f to .55f, .38f to .2f, .46f to .9f, .54f to .4f, .6f to .55f, 1f to .55f)
            Art.SOS -> { drawCircle(a, h * .45f, Offset(w / 2, h / 2)); sosText(this, w, h, bg) }
            Art.JOURNEY -> { line(.05f to .5f, .95f to .5f); listOf(.05f, .35f, .65f, .95f).forEach { drawCircle(a, 6.dp.toPx(), Offset(it * w, h / 2)) } }
            Art.PING -> line(0f to .8f, .15f to .4f, .3f to .6f, .45f to .2f, .6f to .5f, .75f to .3f, .9f to .7f, 1f to .55f)
            Art.LIST -> listOf(.2f, .5f, .8f).forEach { y -> drawCircle(a, 4.dp.toPx(), Offset(.1f * w, y * h)); line(.2f to y, (if (y == .5f) .7f else .9f) to y) }
            Art.NODES -> {
                val pts = listOf(.5f to .5f, .15f to .25f, .85f to .2f, .2f to .85f, .8f to .8f)
                pts.drop(1).forEach { (x, y) -> line(.5f to .5f, x to y) }
                pts.forEachIndexed { i, (x, y) -> drawCircle(a, (if (i == 0) 8 else 5).dp.toPx(), Offset(x * w, y * h)) }
            }
            Art.RING -> {
                val pts = (0 until 6).map { i -> val t = i * 2 * Math.PI / 6; (.5f + .38f * kotlin.math.cos(t).toFloat()) to (.5f + .38f * kotlin.math.sin(t).toFloat()) }
                pts.forEachIndexed { i, p -> line(p, pts[(i + 1) % pts.size]) }
                pts.forEach { (x, y) -> drawCircle(a, 5.dp.toPx(), Offset(x * w, y * h)) }
            }
            Art.SIGHT -> { drawCircle(a, h * .45f, Offset(w / 2, h / 2), style = st); drawArc(a, -60f, 70f, true, Offset(w / 2 - h * .45f, h * .05f), androidx.compose.ui.geometry.Size(h * .9f, h * .9f)) }
            Art.GAUGE -> { drawArc(a, 180f, 180f, false, Offset(w / 2 - h * .5f, h * .15f), androidx.compose.ui.geometry.Size(h, h), style = st); line(.5f to .65f, .62f to .3f) }
            Art.ANTENNA -> { line(.5f to .95f, .5f to .4f); for (r in 1..3) drawArc(a, 200f, 140f, false, Offset(w / 2 - r * 10.dp.toPx(), h * .4f - r * 10.dp.toPx()), androidx.compose.ui.geometry.Size(r * 20.dp.toPx(), r * 20.dp.toPx()), style = st) }
            Art.WALK -> { line(.05f to .85f, .3f to .6f, .55f to .55f, .8f to .3f); listOf(.05f to .85f, .3f to .6f, .55f to .55f).forEach { (x, y) -> drawCircle(a, 4.dp.toPx(), Offset(x * w, y * h)) }; drawCircle(a, 7.dp.toPx(), Offset(.8f * w, .3f * h), style = st) }
            Art.BUBBLES -> listOf(Triple(.15f, .55f, 11), Triple(.33f, .45f, 14), Triple(.52f, .5f, 10), Triple(.68f, .55f, 8), Triple(.83f, .5f, 6)).forEach { (x, y, r) -> drawCircle(a.copy(alpha = .85f), r.dp.toPx(), Offset(x * w, y * h)) }
            Art.WAVE -> line(*(0..40).map { i -> val x = i / 40f; x to (.5f + .35f * kotlin.math.sin(x * 18f) * kotlin.math.exp(-((x - .5f) * (x - .5f)) * 8f)) }.toTypedArray())
            Art.BARS -> listOf(.3f, .6f, .45f, .9f, .5f, .7f, .35f).forEachIndexed { i, v -> val x = (i + .5f) / 7f * w; drawLine(a, Offset(x, h), Offset(x, h * (1 - v)), 6.dp.toPx(), cap = StrokeCap.Round) }
        }
    }
}

/** Draws the letters SOS in the circle. */
private fun sosText(d: DrawScope, w: Float, h: Float, c: Color) = with(d) {
    // The letters SOS in the circle (mockup).
    drawContext.canvas.nativeCanvas.drawText("SOS", w / 2, h / 2 + h * .12f, android.graphics.Paint().apply {
        color = android.graphics.Color.argb((c.alpha * 255).toInt(), (c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt())
        textSize = h * .34f; textAlign = android.graphics.Paint.Align.CENTER; isFakeBoldText = true; isAntiAlias = true
    })
}

// ---------- Emergency message ----------

/** Where the emergency message goes, in plain words in the simple view. */
private fun emergencyTarget(favs: Int): String {
    val channel = if (SettingsView.advanced) "#nød" else tr("the emergency channel")
    return if (favs == 0) channel else tr("{0} and {1}", channel, plural(favs, "favourite"))
}

/**
 * The emergency message on the phone: your position and a short text to the channel #nød and your favourites, the
 * same as from the car. It asks before it sends.
 */
@Composable
fun EmergencyPage() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val phone = rememberPhonePosition()
    val stats by Node.stats.collectAsState()
    var ask by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    val favs = Node.prefs.favUsers.size
    val at = dk.maarse.app.PositionSource.choose(dk.maarse.app.PositionSource.radio(stats), phone?.let { dk.maarse.app.CarMap.Geo(it.latitude, it.longitude) }, Node.prefs.usePhoneGps)
    var note by remember { mutableStateOf("") }
    PageIntro(if (SettingsView.advanced) "Sends your position and a short message to the channel #nød and to your favourites." else "Sends your position and a short message to the emergency channel and to your favourites.")
    // The shared chain diagram with dashed lines, as on the other tool pages.
    ChainCard(listOf(Icons.Outlined.Person to tr("You"), Icons.Outlined.Sos to (if (SettingsView.advanced) "#nød" else tr("The emergency channel")), Icons.Outlined.Star to plural(favs, "favourite")), Modifier.padding(vertical = 8.dp))
    ComposerField(note, { note = it.take(120) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), placeholder = tr("Message (optional)"), maxLines = 3)
    Group {
        ListRow("Goes to", trailing = Trailing.Value(emergencyTarget(favs).replaceFirstChar { it.uppercase() }))
        RowDivider()
        val fromRadio = dk.maarse.app.PositionSource.radio(stats) != null
        ListRow("Position", sub = if (at == null) null else tr(if (fromRadio) "from the radio's GPS" else "from the phone"), trailing = Trailing.Value(if (at == null) tr("Not known") else tr("Exact")))
    }
    if (favs == 0) PageNote("To add a favourite, open a chat with the person, tap the name and then the star.")
    PageNote("The emergency message always sends your exact position, also when you otherwise do not share it. It is not an emergency service: in danger, call 112.")
    if (sent) Text(tr("Sent to {0}", emergencyTarget(favs)) + ".", Modifier.padding(16.dp), style = Type.body, color = Palette.c.ok)
    Spacer(Modifier.height(12.dp))
    PrimaryButton("Send emergency message", { ask = true }, Modifier.padding(horizontal = 16.dp), color = Palette.c.bad)
    if (ask) ConfirmDialog("Send the emergency message?", tr("Your position goes to {0}", emergencyTarget(favs)) + ".", "Send",
        onConfirm = { ask = false; dk.maarse.app.Emergency.send(at?.at, note); sent = true }, onDismiss = { ask = false }, icon = Icons.Outlined.Sos)
}
