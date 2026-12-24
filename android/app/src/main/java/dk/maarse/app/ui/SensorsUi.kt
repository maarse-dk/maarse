@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package dk.maarse.app.ui

import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Text as RawText
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.MeetingRoom
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Sensors as SensorsIcon
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Usb
import dk.maarse.app.tr
import dk.maarse.app.I18n
import dk.maarse.app.SensorDesign
import dk.maarse.app.SensorChan
import dk.maarse.app.SensorInfo
import dk.maarse.app.SensorOutput
import dk.maarse.app.Sensors
import org.json.JSONArray
import org.json.JSONObject

/** The sensors filter and the designer step, kept when you go into a rule and back. */
object SensorsNav {
    var filter by mutableStateOf("all")
    /** The designer's step: 1 Setup, 2 Rules, 3 Test and send. `stepFor` is the design it belongs to. */
    var step by mutableStateOf(1)
    var stepFor: Any? = null
    /** The USB claim page is shown inside the start page. */
    var usb by mutableStateOf(false)
    /** The first step of the guide, "Turn on the sensor", has been through. */
    var powerDone by mutableStateOf(false)
    /** The answer there: true = mains power (never sleeps), false = battery, null = not asked (a link or a copy). */
    var mains: Boolean? = null
}

/** The objects of a JSON array. */
private fun JSONArray.objs(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
/** A reading with its unit: volts keep three decimals (3,927 V, the same as the PC client), everything else one. */
private fun fmtU(v: Double?, unit: String): String {
    if (v != null && unit == "V") {
        val s = String.format(java.util.Locale.ROOT, "%.3f", v).trimEnd('0').trimEnd('.')
        val lang = I18n.active
        return if (lang == "en" || java.text.DecimalFormatSymbols.getInstance(java.util.Locale.forLanguageTag(lang)).decimalSeparator == '.') s else s.replace('.', java.text.DecimalFormatSymbols.getInstance(java.util.Locale.forLanguageTag(lang)).decimalSeparator)
    }
    return fmt(v)
}

/** A number for the screen: one decimal at most, with the decimal sign of the app's language (3,9 in Danish). */
private fun fmt(v: Double?): String {
    if (v == null) return "–"
    if (kotlin.math.abs(v) >= 1000) return v.toLong().toString()
    val s = String.format(java.util.Locale.ROOT, "%.1f", v).removeSuffix(".0")
    val lang = I18n.active
    return if (lang == "en" || java.text.DecimalFormatSymbols.getInstance(java.util.Locale.forLanguageTag(lang)).decimalSeparator == '.') s else s.replace('.', java.text.DecimalFormatSymbols.getInstance(java.util.Locale.forLanguageTag(lang)).decimalSeparator)
}
/** How long ago in words: just now, minutes, hours or days. */
private fun ago(s: Long): String = when {
    s < 90 -> "just now"; s < 5400 -> "${s / 60} min ago"; s < 129600 -> "${s / 3600} h ago"; else -> "${s / 86400} days ago"
}

// ---------- small parts ----------

/** A rounded card that fills the width of the screen's own padding (the app's Card2 adds a margin of its own). */
@Composable
private fun SCard(content: @Composable () -> Unit) = Column(
    Modifier.fillMaxWidth().clip(Radius.card).background(Palette.c.surface).padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }

/** A rounded card for rows, without padding of its own. */
@Composable
private fun SGroup(content: @Composable () -> Unit) = Column(
    Modifier.fillMaxWidth().clip(Radius.card).background(Palette.c.surface)) { content() }

/** A group title in capitals. */
@Composable
private fun STitle(t: String) = Text(tr(t).uppercase(), style = Type.groupTitle, color = Palette.c.textSub, modifier = Modifier.padding(start = 4.dp, top = 10.dp))

/** One tappable word of a rule sentence, coloured by its role. */
@Composable
private fun Chip(text: String, kind: Int, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val dark = c.background.luminance() < 0.5f
    // Roles in a rule sentence: 0 what to watch (teal, like sensors), 1 the condition (blue), 2 what to do (green),
    // 5 an alarm (red), 3 and 4 neutral. Amber means "quiet" and is not used here.
    val (bg, fg) = when (kind) {
        0 -> if (dark) Color(0xFF16363A) to Color(0xFF5CC8D0) else Color(0xFFDDF0F1) to Color(0xFF0E5359)
        1 -> if (dark) Color(0xFF1B2B4A) to Color(0xFF8AB4FF) else Color(0xFFDBE6FB) to Color(0xFF173F86)
        2 -> if (dark) Color(0xFF1D3A31) to Color(0xFF5CC0A0) else Color(0xFFDCECE6) to Color(0xFF16503F)
        5 -> if (dark) Color(0xFF4A1D1A) to Color(0xFFFF8A80) else Color(0xFFFBDAD6) to Color(0xFF8C1D14)
        else -> c.surfaceContainerHigh to c.onSurface
    }
    Box(Modifier.defaultMinSize(minHeight = 48.dp).clip(RoundedCornerShape(24.dp)).background(bg).clickable(onClick = onClick).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        Text(text, color = fg, fontWeight = FontWeight.SemiBold)
    }
}

/** A full-width small label in capitals; nothing calls it now. */
@Composable
private fun Kw(t: String) = Text(tr(t).uppercase(), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.ExtraBold,
    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())

/** A dialog that picks one of the options with radio buttons; a tap picks and closes. */
@Composable
private fun PickDialog(title: String, options: List<Pair<String, String>>, current: String?, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        text = {
            Column(Modifier /* the dialog scrolls */) {
                for ((v, l) in options) Row(Modifier.fillMaxWidth().clickable { onPick(v); onDismiss() }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = v == current, onClick = { onPick(v); onDismiss() }); Text(l)
                }
            }
        })
}

/** A dialog for a number with its unit; a comma is accepted and text that is not a number does nothing. */
@Composable
private fun NumberDialog(title: String, initial: Double, unit: String, onOk: (Double) -> Unit, onDismiss: () -> Unit) {
    var t by remember { mutableStateOf(fmt(initial)) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(t, { t = it }, singleLine = true, suffix = { Text(unit) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)) },
        confirmButton = { TextButton(onClick = { t.replace(',', '.').toDoubleOrNull()?.let { onOk(it); onDismiss() } }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** A dialog for a short text of up to 40 characters, passed on trimmed. */
@Composable
private fun TextDialog(title: String, initial: String, onOk: (String) -> Unit, onDismiss: () -> Unit, confirm: String = "Save") {
    var t by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(t, { t = it.take(40) }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onOk(t.trim()); onDismiss() }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** A simple line chart: readings over time, with dashed threshold lines, alarm marks and shaded spans. */
@Composable
private fun LineChart(points: List<Pair<Double, Double?>>, modifier: Modifier = Modifier, from: Double? = null, to: Double? = null,
                      lines: List<Double> = emptyList(), lineLabels: List<String> = emptyList(), marks: List<Pair<Double, Boolean>> = emptyList(), bands: List<Pair<Double, Double>> = emptyList(), area: Boolean = false) {
    val line = Color(Category.SENSORS.color).let { if (Palette.c.dark) Palette.c.ok else it }
    val warn = Palette.c.bad
    val amber = Palette.c.warn
    val span = Palette.c.warnContainer
    Canvas(modifier.fillMaxWidth().height(140.dp).clip(Radius.field).background(Palette.c.surface2)) {
        val ys = points.mapNotNull { it.second } + lines
        if (points.isEmpty() || ys.isEmpty()) return@Canvas
        val t0 = from ?: points.first().first; val t1 = to ?: points.last().first
        var lo = ys.min(); var hi = ys.max(); if (hi - lo < 1) { lo -= .5; hi += .5 }
        val pad = 8.dp.toPx()
        /** The x position of a time on the chart. */
        fun x(t: Double) = (pad + (t - t0) / maxOf(1.0, t1 - t0) * (size.width - 2 * pad)).toFloat()
        /** The y position of a value on the chart. */
        fun y(v: Double) = (pad + (1 - (v - lo) / (hi - lo)) * (size.height - 2 * pad)).toFloat()
        for ((a, b) in bands) drawRect(span, Offset(x(a), pad), androidx.compose.ui.geometry.Size(maxOf(2f, x(b) - x(a)), size.height - 2 * pad))
        for (l in lines) drawLine(amber, Offset(pad, y(l)), Offset(size.width - pad, y(l)), 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f)))
        if (lineLabels.isNotEmpty()) {
            val paint = android.graphics.Paint().apply { isAntiAlias = true; color = amber.toArgb(); textSize = 11.sp.toPx(); textAlign = android.graphics.Paint.Align.RIGHT }
            lines.forEachIndexed { i, l ->
                val label = lineLabels.getOrNull(i) ?: return@forEachIndexed
                // Above the line, or below it when the line is at the top edge.
                val ly = y(l); val ty = if (ly - paint.textSize < pad) ly + paint.textSize + 4f else ly - 6f
                drawContext.canvas.nativeCanvas.drawText(label, size.width - pad, ty, paint)
            }
        }
        val p = Path(); var first = true
        for ((t, v) in points) { if (v == null) continue; if (first) { p.moveTo(x(t), y(v)); first = false } else p.lineTo(x(t), y(v)) }
        drawPath(p, line, style = Stroke(width = 5f))
        if (area) {
            val xs = points.filter { it.second != null }
            if (xs.size >= 2) {
                val f = Path(); f.moveTo(x(xs.first().first), size.height - pad)
                for ((t, v) in xs) f.lineTo(x(t), y(v!!))
                f.lineTo(x(xs.last().first), size.height - pad); f.close()
                drawPath(f, line.copy(alpha = .18f))
            }
        }
        // Few readings: show each one, a line through one or two is hard to see.
        val some = points.filter { it.second != null }
        if (some.size <= 30) for ((t, v) in some) drawCircle(line, 7f, Offset(x(t), y(v!!)))
        for ((t, bad) in marks) drawLine(if (bad) warn else line, Offset(x(t), pad), Offset(x(t), size.height - pad), 3f)
    }
}

// ---------- the Sensors segment of Nodes ----------

/** Your sensors: intro, filter chips, a card each with an Acknowledge button for alarms, and the way to add one. */
@Composable
fun SensorsPanel(onOpen: (String) -> Unit, onNew: () -> Unit) {
    // A new guide starts at its first step, "Turn the sensor on".
    val newGuide = { SensorsNav.powerDone = false; onNew() }
    val list by Sensors.list.collectAsState()
    val err by Sensors.error.collectAsState()
    LaunchedEffect(Unit) { Sensors.refresh() }
    val all = list ?: emptyList()
    val alarms = all.count { it.alarm != null }
    val quiet = all.count { it.quiet && it.alarm == null }
    val shown = all.filter {
        when (SensorsNav.filter) { "fav" -> it.favourite; "alarm" -> it.alarm != null || it.quiet; else -> true }
    }
    val filters = listOf("all", "fav", "alarm")
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
        // Empty: only the scene (mockup); the intro shows once there is a list.
        if (all.isNotEmpty()) item { PageIntro("Things you own that measure and send over radio. An alarm arrives as a message in Chats.") }
        if (all.isNotEmpty()) item {
            ChipRow(listOf("Mine", "Favourites", if (alarms + quiet > 0) tr("Alarms") + " · ${alarms + quiet}" else "Alarms"),
                filters.indexOf(SensorsNav.filter).coerceAtLeast(0), { SensorsNav.filter = filters[it] })
        }
        if (err.isNotBlank() && all.isEmpty()) item { PageNote(err) }
        else if (list != null && all.isEmpty()) item { SensorsEmpty(newGuide) }
        else if (list != null && shown.isEmpty()) item { EmptyScene(Scene.SENSOR, tr("Nothing here"), tr("No sensor matches this filter.")) }
        items(shown, key = { it.node }) { s ->
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SensorCard(s) { onOpen(s.node) }
                if (s.alarm != null) PrimaryButton(tr("Acknowledge the alarm for {0}", s.title), { Sensors.dismiss(s.node) }, color = Palette.c.bad)
            }
        }
        if (all.isNotEmpty()) item {
            Group(Modifier.padding(top = 6.dp)) {
                ListRow("Add a sensor", sub = tr("Guide: from switching on to the first alarm"), leading = { Tile(Icons.Default.Add) }, onClick = newGuide)
            }
        }
    }
}

/** "1 alarm, 2 quiet, 4 fine" with the status colours; nothing calls it now. */
@Composable
private fun SensorSummary(alarm: Int, quiet: Int, fine: Int) {
    Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
        for ((n, label, color) in listOf(Triple(alarm, "alarm", Red), Triple(quiet, "quiet", Amber), Triple(fine, "fine", MaterialTheme.colorScheme.primary))) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(9.dp).clip(androidx.compose.foundation.shape.CircleShape).background(color))
                Text("$n $label", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** The empty state of the sensor list with the button that starts the guide. */
@Composable
private fun SensorsEmpty(onNew: () -> Unit) {
    EmptyScene(Scene.SENSOR, tr("No sensors yet"), tr("The guide takes you from switching on to the first alarm and a test."), button = tr("Start the guide: Set up a sensor"), onButton = onNew)
}

/** The last 24 hours of one value as a thin line. */
@Composable
private fun Spark(points: List<Pair<Double, Double?>>, color: Color) {
    Canvas(Modifier.fillMaxWidth().height(44.dp)) {
        val ys = points.mapNotNull { it.second }
        if (points.size < 2 || ys.size < 2) return@Canvas
        val t0 = points.first().first; val t1 = points.last().first
        var lo = ys.min(); var hi = ys.max(); if (hi - lo < 1) { lo -= .5; hi += .5 }
        val pad = 4.dp.toPx()
        val p = Path(); var first = true
        for ((t, v) in points) {
            if (v == null) continue
            val x = pad + ((t - t0) / maxOf(1.0, t1 - t0) * (size.width - 2 * pad)).toFloat()
            val y = pad + ((1 - (v - lo) / (hi - lo)) * (size.height - 2 * pad)).toFloat()
            if (first) { p.moveTo(x, y); first = false } else p.lineTo(x, y)
        }
        drawPath(p, color, style = Stroke(width = 5f, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
    }
}

/** A small tag: Alarm (red) or Quiet (amber). */
@Composable
private fun StatePill(alarm: Boolean, text: String) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val bg = if (alarm) (if (dark) Color(0xFF4A1D1A) else Color(0xFFFBDAD6)) else (if (dark) Color(0xFF4A3214) else Color(0xFFFDE9C8))
    val fg = if (alarm) (if (dark) Color(0xFFFF8A80) else Color(0xFF8C1D14)) else (if (dark) Color(0xFFFFDDB8) else Color(0xFF5A2D05))
    Box(Modifier.clip(RoundedCornerShape(99.dp)).background(bg).padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text(text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = fg, maxLines = 1)
    }
}

/**
 * One sensor as a card: name, state and age, the leading value unless the sensor is quiet, and the alarm text when
 * there is one. A quiet sensor without an alarm gets a note; otherwise a small graph of the last 24 hours is shown
 * when there are readings.
 */
@Composable
private fun SensorCard(s: SensorInfo, onClick: () -> Unit) {
    val pal = Palette.c
    val quiet = s.quiet
    val alarm = s.alarm != null
    var pts by remember(s.node) { mutableStateOf<List<Pair<Double, Double?>>>(emptyList()) }
    val lead = s.channels.firstOrNull { it.unit.isNotBlank() } ?: s.channels.firstOrNull()
    LaunchedEffect(s.node, lead?.chan, s.ageS / 300) { if (lead != null && !quiet) Sensors.series(s.node, lead.chan, 86400) { pts = it } }
    val shape = Radius.card
    val stateColor = if (alarm) pal.bad else if (quiet) pal.warn else pal.ok
    Column(Modifier.fillMaxWidth().clip(shape).background(pal.surface).then(if (alarm) Modifier.border(1.5.dp, pal.bad, shape) else Modifier)
        .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Tile(Icons.Default.SensorsIcon)
            Column(Modifier.weight(1f)) {
                RawText((if (s.favourite) "★ " else "") + s.title, style = Type.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = pal.text, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(stateColor))
                    RawText(tr(if (alarm) "Alarm" else if (quiet) "Quiet" else "Fine") + " · " + tr(ago(s.ageS)), style = Type.rowSub, color = pal.textSub)
                }
            }
            if (lead != null && !quiet) RawText(fmt(lead.value) + if (lead.unit.isNotBlank()) " " + lead.unit else "", style = Type.bigValue.copy(fontSize = 24.sp), color = if (alarm) pal.bad else pal.text, maxLines = 1)
        }
        if (alarm) RawText(s.alarm!!, style = Type.rowSub.copy(fontWeight = FontWeight.SemiBold), color = pal.bad)
        if (quiet && !alarm) {
            val bat = s.channels.firstOrNull { it.name.contains("battery", true) && it.value != null }
            Text(tr("No reading for {0} hours.", s.ageS / 3600) + (if (bat != null) " " + tr("Last battery reading was {0} {1}.", fmt(bat.value), bat.unit) else "") + " " + tr("It may be flat."), style = Type.rowSub, color = pal.textSub)
        } else if (pts.size >= 2) Spark(pts, if (alarm) pal.bad else Color(Category.SENSORS.color))
    }
}

// ---------- one sensor ----------

/** "Heating: off" for the Outputs row: every switch of the sensor and where it stands. */
private fun outputsSummary(s: SensorInfo): String =
    s.outputs.joinToString(" · ") { o -> dk.maarse.app.outputName(o.name, o.output) + ": " + tr(if (o.waiting) "waiting" else when (o.on) { true -> "on"; false -> "off"; null -> "not heard yet" }) }

/**
 * The page of one sensor: value and alarm, the graphs, outputs, owners, setup, history, and the red remove and forget
 * actions.
 */
@Composable
fun SensorDetailScreen(node: String, onBack: () -> Unit, onEdit: (String) -> Unit, onOutputs: (String) -> Unit = {}, onOwners: (String) -> Unit = {}, onAlarms: (String) -> Unit = {}) {
    val list by Sensors.list.collectAsState()
    val s = list?.firstOrNull { it.node == node }
    val ctx = LocalContext.current
    var range by remember { mutableStateOf(86400L) }
    var renaming by remember { mutableStateOf(false) }
    var forgetting by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var alarms by remember { mutableStateOf<List<Triple<Long, Boolean, String>>>(emptyList()) }
    LaunchedEffect(node) { Sensors.alarms(node) { alarms = it } }
    // The owner count shows on its row, so the sensor is asked as soon as the page opens.
    LaunchedEffect(node) { Sensors.askOwners(node) }
    val owners = Sensors.owners.collectAsState().value[node]
    var acked by remember(node, s?.alarm) { mutableStateOf(false) }
    val pal = Palette.c
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (s == null) { EmptyScene(Scene.SENSOR, tr("Not known"), tr("This sensor is not known to the host (any more).")); return@Column }
        val lead = s.channels.firstOrNull { it.unit.isNotBlank() } ?: s.channels.firstOrNull()
        val alarm = s.alarm != null
        val hasValue = lead?.value != null
        val stateColor = if (alarm) pal.bad else if (s.quiet) pal.warn else pal.ok
        // The header (mockup "hdr"): what it is, the value now, the alarm line and when it was measured.
        Column(Modifier.fillMaxWidth().clip(Radius.card).background(pal.surface).then(if (alarm) Modifier.border(1.5.dp, pal.bad, Radius.card) else Modifier).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(Icons.Default.SensorsIcon)
                Column(Modifier.weight(1f)) {
                    RawText(s.title, style = Type.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = pal.text)
                    if (lead != null) RawText(tr(lead.name), style = Type.rowSub, color = pal.textSub)
                }
                androidx.compose.material3.IconButton(onClick = { Sensors.meta(node, favourite = !s.favourite) }) {
                    Icon(if (s.favourite) Icons.Default.Star else Icons.Default.StarBorder, tr(if (s.favourite) "Remove from favourites" else "Add to favourites"), tint = if (s.favourite) pal.warn else pal.textSub)
                }
            }
            if (hasValue) RawText(fmt(lead!!.value) + if (lead.unit.isNotBlank()) " " + lead.unit else "", style = Type.bigValue, color = if (alarm) pal.bad else if (s.quiet) pal.warn else pal.text)
            else {
                Text("No reading yet", style = Type.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = pal.text)
                Text(tr("The sensor has not sent a reading yet.") + (if (s.sleeps && s.intervalS > 0) " " + tr("The first one arrives when it wakes up, about every {0} minutes.", s.intervalS / 60) else " " + tr("The first one arrives when it has been set up and switched on.")),
                    style = Type.rowSub, color = pal.textSub)
            }
            if (alarm) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(pal.bad))
                RawText(tr(s.alarm!!) + (if (s.alarmT > 0) " · " + tr("since {0}", time(s.alarmT * 1000)) else ""), style = Type.rowSub.copy(fontWeight = FontWeight.SemiBold), color = pal.bad)
            } else if (s.quiet) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(stateColor))
                Text(tr("No reading for {0} hours. The battery may be flat, or the sensor is out of range.", s.ageS / 3600), style = Type.rowSub.copy(fontWeight = FontWeight.SemiBold), color = stateColor)
            }
            if (hasValue) {
                val bat = s.channels.firstOrNull { it.name.contains("battery", true) && it.value != null }
                // The age of the reading itself: the sensor may have been heard since without giving a new one.
                val measured = if (lead.t > 0) maxOf(0L, System.currentTimeMillis() / 1000 - lead.t) else s.ageS
                RawText(tr("Measured {0}", tr(ago(measured))) + (if (bat != null) " · " + tr("battery") + " " + fmt(bat.value) + " " + bat.unit else ""), style = Type.rowSub, color = pal.textSub)
            }
        }
        if (alarm) {
            if (acked) PrimaryButton(tr("The alarm is acknowledged"), { note = "You get a new alarm if it gets worse" }, color = pal.ok)
            else PrimaryButton("Acknowledge the alarm", { acked = true; Sensors.dismiss(node) }, color = pal.bad)
        }
        if (note.isNotBlank()) GuideLive("ok", tr(note))
        val ranges = listOf(86400L, 604800L, 2592000L)
        val rangeNames = listOf("24 hours", "7 days", "30 days")
        // The graph right under the top, then the period row (mockup: area, then "Period").
        AreaChartCard(node, lead, range, ranges.indexOf(range).coerceAtLeast(0))
        var rangeSheet by remember { mutableStateOf(false) }
        SGroup { NavRow("Period", value = tr(rangeNames[ranges.indexOf(range).coerceAtLeast(0)]), last = true) { rangeSheet = true } }
        if (rangeSheet) Sheet("Period", { rangeSheet = false }) {
            ChoiceList(ranges.mapIndexed { i, r -> r.toString() to tr(rangeNames[i]) }, range.toString()) { range = it.toLong(); rangeSheet = false }
        }
        // More than one reading (humidity, battery …): each gets its own graph after the first.
        for (c in s.channels.filter { c -> s.outputs.none { it.chan == c.chan } && c !== lead }) ChannelCard(node, c, range)
        STitle("The sensor")
        SGroup {
            if (s.outputs.isNotEmpty()) NavRow("Outputs and relays", sub = outputsSummary(s)) { onOutputs(node) }
            NavRow("Owners", value = owners?.let { if (it.size == 1) tr("1 owner") else tr("{0} owners", it.size) }) { onOwners(node) }
            NavRow("Edit setup", sub = tr("Input, rules, test and send")) { onEdit(node) }
            // The host takes five at most.
            ListRow("Keep the history on a server for 30 days", sub = tr("Encrypted: only your devices can read it"),
                trailing = Trailing.Toggle(s.cloud) { if (s.cloud || list.orEmpty().count { it.cloud } < 5) Sensors.meta(node, cloud = it) })
        }
        STitle("More")
        SGroup {
            NavRow("Name of this sensor", value = s.title) { renaming = true }
            NavRow("Alarm history", value = if (alarms.isEmpty()) tr("None so far") else if (alarms.size == 1) tr("1 alarm") else tr("{0} alarms", alarms.size)) { onAlarms(node) }
            if (s.hasSetup) {
                ListRow("Copy link", sub = tr("To share the setup"), onClick = {
                    Sensors.copyFrom(node) { r ->
                        r.onSuccess { setup ->
                            (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Må:rse sensor", Sensors.shareText(setup)))
                            note = "Link copied"
                        }.onFailure { note = it.message ?: "Could not copy the link" }
                    }
                }); RowDivider(16.dp)
            }
            // The raw address is for support, not for the top of the page.
            ListRow("Technical", sub = tr("Address {0}", node), raw = false, trailing = Trailing.None)
        }
        // The two destructive actions are red outlined buttons at the end of the page.
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val red = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = pal.bad)
            val redLine = androidx.compose.foundation.BorderStroke(1.dp, pal.bad)
            OutlinedButton(onClick = { removing = true }, Modifier.fillMaxWidth(), colors = red, border = redLine) { Text("Remove setup from the sensor") }
            OutlinedButton(onClick = { forgetting = true }, Modifier.fillMaxWidth(), colors = red, border = redLine) { Text("Forget this sensor") }
        }
        androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
    }
    if (renaming) TextDialog("Name of this sensor", s?.title ?: "", { Sensors.meta(node, name = it) }, { renaming = false }, confirm = "Save name")
    if (removing) ConfirmDialog("Remove the setup from the sensor?", "It stops measuring and reporting. You stay its owner and its history stays.", "Remove",
        { Sensors.removeSetup(node); note = "The sensor removes its setup when it next wakes up" }, { removing = false })
    if (forgetting) ConfirmDialog("Forget this sensor?", "Its history is removed from this host. The sensor itself is not changed.", "Forget",
        { Sensors.forget(node); onBack() }, { forgetting = false })
}

/** Outputs and relays of one sensor, a screen of its own (back goes to the sensor). */
@Composable
fun SensorOutputsScreen(node: String) {
    val s = Sensors.list.collectAsState().value?.firstOrNull { it.node == node }
    Column(Modifier.fillMaxSize().padding(vertical = 8.dp)) {
        if (s == null) EmptyScene(Scene.SENSOR, tr("Not known"), tr("This sensor is not known to the host (any more).")) else OutputsPage(node, s)
    }
}

/** The owners of one sensor, a screen of its own. */
@Composable
fun SensorOwnersScreen(node: String) {
    Column(Modifier.fillMaxSize().padding(vertical = 8.dp)) { OwnersPage(node) }
}

/** The alarm history of one sensor, a screen of its own. */
@Composable
fun SensorAlarmsScreen(node: String) {
    val pal = Palette.c
    var alarms by remember(node) { mutableStateOf<List<Triple<Long, Boolean, String>>>(emptyList()) }
    LaunchedEffect(node) { Sensors.alarms(node) { alarms = it } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
        if (alarms.isEmpty()) Group { ListRow("None so far", trailing = Trailing.None) }
        val day = java.text.SimpleDateFormat("EEEE d MMM", java.util.Locale.getDefault())
        val clock = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        for ((date, list) in alarms.take(30).groupBy { day.format(java.util.Date(it.first * 1000)) }) {
            GroupTitle(date)
            Group {
                list.forEachIndexed { i, (t, raised, text) ->
                    ListRow((if (raised) "" else tr("Cleared: ")) + text, sub = clock.format(java.util.Date(t * 1000)), raw = true, trailing = Trailing.None)
                    if (i < list.lastIndex) RowDivider(16.dp)
                }
            }
        }
    }
}

/** The big graph of the main reading: an area under the line, with an empty state that says why there is nothing to draw. */
@Composable
private fun AreaChartCard(node: String, lead: SensorChan?, range: Long, rangeIx: Int) {
    var pts by remember(node, lead?.chan, range) { mutableStateOf<List<Pair<Double, Double?>>>(emptyList()) }
    var loaded by remember(node, lead?.chan, range) { mutableStateOf(false) }
    // Read again when a new reading has arrived.
    LaunchedEffect(node, lead?.chan, range, lead?.t) { if (lead != null) Sensors.series(node, lead.chan, range) { pts = it; loaded = true } }
    // The alarm limits of the saved setup on this channel; none without a setup or a rule.
    var limits by remember(node, lead?.chan) { mutableStateOf<List<Double>>(emptyList()) }
    LaunchedEffect(node, lead?.chan) { if (lead != null) Sensors.thresholds(node, lead.chan) { limits = it } }
    val pal = Palette.c
    SCard {
        if (pts.any { it.second != null }) {
            val now = System.currentTimeMillis() / 1000.0
            SensorHistoryChart(pts, now - range, now, lead?.unit.orEmpty(), limits, limits.map { tr("alarm {0}", fmtU(it, lead?.unit.orEmpty()) + if (lead?.unit.orEmpty().isNotBlank()) " " + lead!!.unit else "") }) { fmtU(it, lead?.unit.orEmpty()) }
            // The same four numbers as the PC client's graph: what the graph spans, so the line can be read without an axis.
            val vals = pts.mapNotNull { it.second }
            val unit = lead?.unit.orEmpty()
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                /** A small label over a value. */
                @Composable fun stat(label: String, value: String) = Column {
                    Text(label, style = Type.rowSub, color = pal.textSub)
                    RawText(value, style = Type.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = pal.text)
                }
                stat("Lowest", (fmtU(vals.min(), unit) + " " + unit).trim())
                stat("Average", (fmtU(vals.average(), unit) + " " + unit).trim())
                stat("Highest", (fmtU(vals.max(), unit) + " " + unit).trim())
                stat("Readings", vals.size.toString())
            }
        } else Column(Modifier.fillMaxWidth().height(140.dp).clip(Radius.field).background(pal.surface2).padding(16.dp), verticalArrangement = Arrangement.Center) {
            Text(if (lead?.value == null) "No graph yet" else if (loaded) "No readings in this period" else "Loading …", style = Type.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = pal.text)
            Text(if (lead?.value == null) "The graph appears with the first reading from the sensor. Until then there is nothing to draw." else "Pick a longer period to see older readings.", style = Type.rowSub, color = pal.textSub)
        }
    }
}

/** What a switch stays on for: the sensor's usual time, or a time chosen here. Times above the sensor's longest are left out. */
private fun onTimes(o: SensorOutput): List<Pair<String, String>> {
    /** A number of seconds in hours, minutes or seconds. */
    fun label(sec: Int) = when { sec % 3600 == 0 -> "${sec / 3600} " + tr(if (sec == 3600) "hour" else "hours"); sec % 60 == 0 -> "${sec / 60} " + tr(if (sec == 60) "minute" else "minutes"); else -> "$sec " + tr("seconds") }
    val list = mutableListOf("" to tr("Usual time ({0})", if (o.defaultS > 0) label(o.defaultS) else tr("until switched off")))
    for (sec in listOf(30, 60, 300, 900, 3600)) if (o.maxS == 0 || sec <= o.maxS) list.add(sec.toString() to label(sec))
    if (o.maxS == 0) list.add("0" to "Until I switch it off")
    return list
}

/** The page "Outputs and relays": a switch per output and how long it stays on. */
@Composable
private fun ColumnScope.OutputsPage(node: String, s: SensorInfo) {
    var err by remember(node) { mutableStateOf("") }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (s.sleeps && s.intervalS > 0) PageIntro(tr("The sensor hears it when it wakes up, about every {0} minutes. A switch-on that waits too long is dropped.", s.intervalS / 60))
        for (o in s.outputs) {
            var secs by remember(node, o.output) { mutableStateOf("") }
            var pick by remember(node, o.output) { mutableStateOf(false) }
            val state = when { o.waiting -> if (o.wanted == true) "Switching on …" else "Switching off …"; o.on == true -> "On"; o.on == false -> "Off"; else -> "Not heard yet" }
            val times = onTimes(o)
            Group {
                ListRow(dk.maarse.app.outputName(o.name, o.output), sub = state, raw = true, trailing = Trailing.Toggle(if (o.waiting) o.wanted == true else o.on == true) { on ->
                    Sensors.setOutput(node, o.output, on, if (on) secs.toIntOrNull() else null) { err = it ?: "" }
                })
                RowDivider(16.dp)
                NavRow("Stays on", value = tr(times.firstOrNull { it.first == secs }?.second ?: times[0].second), last = true) { pick = true }
            }
            if (pick) Sheet("Stays on", { pick = false }) { ChoiceList(times.map { it.first to tr(it.second) }, secs) { secs = it; pick = false } }
        }
        if (err.isNotBlank()) PageNote(err)
    }
}

/** The page "Owners": the people who own a sensor (up to four, equal). A friend is added with their owner code. */
@Composable
private fun ColumnScope.OwnersPage(node: String) {
    val ctx = LocalContext.current
    val owners = Sensors.owners.collectAsState().value[node]
    val me = dk.maarse.app.Node.person.collectAsState().value?.person
    var code by remember(node) { mutableStateOf("") }
    var msg by remember(node) { mutableStateOf("") }
    var remove by remember(node) { mutableStateOf<Sensors.Owner?>(null) }
    LaunchedEffect(node) { Sensors.askOwners(node) }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val relays = Sensors.list.collectAsState().value?.firstOrNull { it.node == node }?.outputs?.isNotEmpty() == true
        WhyCard(if (relays) "Owners are equal: each gets the readings and alarms you choose and can switch relays, change the setup and remove the others."
            else "Owners are equal: each gets the readings and alarms you choose and can change the setup and remove the others.")
        Column {
            GroupTitle(tr("Owners ({0} of 4)", owners?.size ?: 0))
            Group {
                if (owners == null) ListRow("Asking the sensor …", trailing = Trailing.None)
                owners.orEmpty().forEachIndexed { i, o ->
                    val self = o.person == me
                    val known = dk.maarse.app.Node.label(o.person)
                    val title = if (self) tr("You") else friendlyName(if (isUnnamed(known)) unnamedName(NodeKind.PERSON, o.person.take(4)) else known)
                    val subText = if (self) tr("Owner {0} · that is you", o.slot + 1)
                        else tr("Owner {0}", o.slot + 1) + " · " + (if (o.devices == 1) tr("1 device") else tr("{0} devices", o.devices))
                    ListRow(title, sub = subText, raw = true, leading = { Avatar(title, o.person, size = 36.dp) },
                        trailing = if (owners!!.size > 1) Trailing.Custom { TextButton(onClick = { remove = o }) { Text(if (self) "Remove me" else "Remove", color = Palette.c.bad) } } else Trailing.None)
                    if (i < owners.orEmpty().lastIndex) RowDivider(16.dp)
                }
            }
        }
        if (owners != null && owners.size < 4) {
            Column {
                GroupTitle("Add an owner")
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(), label = { Text("Owner code") }, singleLine = true)
                    PrimaryButton("Add owner", {
                        val err = Sensors.addOwner(node, code)
                        if (err != null) msg = err else { code = ""; msg = "Asked the sensor to add the owner (it takes it when it wakes up)." }
                    }, enabled = code.isNotBlank())
                }
            }
        } else if (owners != null) PageNote("A sensor has room for four owners.")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Copy my owner code", {
                Sensors.ownerCode { c ->
                    if (c == null) msg = "Could not make the owner code"
                    else {
                        ctx.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Må:rse owner code", c))
                        msg = "Copied your owner code. Send it to the person who owns the sensor."
                    }
                }
            })
        }
        if (msg.isNotBlank()) PageNote(msg)
    }
    remove?.let { o ->
        AlertDialog(danger = true, onDismissRequest = { remove = null }, title = { Text(if (o.person == me) "Remove yourself?" else "Remove this owner?") },
            text = { Text(if (o.person == me) "You will no longer get this sensor's readings or be able to change it." else "They stop getting the readings and cannot change the sensor any more.") },
            confirmButton = { TextButton(onClick = { Sensors.removeOwner(node, o.slot); remove = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("Cancel") } })
    }
}

/** One further reading of a sensor: its value and its graph. */
@Composable
private fun ChannelCard(node: String, c: SensorChan, range: Long, alarmed: Boolean = false) {
    var pts by remember(node, c.chan, range) { mutableStateOf<List<Pair<Double, Double?>>>(emptyList()) }
    // Read again when a new reading has arrived.
    LaunchedEffect(node, c.chan, range, c.t) { Sensors.series(node, c.chan, range) { pts = it } }
    SCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RawText(tr(c.name), Modifier.weight(1f), style = Type.rowSub, color = Palette.c.textSub)
            RawText(fmtU(c.value, c.unit) + " " + c.unit, style = Type.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = if (alarmed) Palette.c.bad else Palette.c.text)
        }
        val now = System.currentTimeMillis() / 1000.0
        SensorHistoryChart(pts, now - range, now, c.unit, hint = false) { fmtU(it, c.unit) }
    }
}

// ---------- start, designer, rule, send ----------

/** The icon of a sensor starting point, by its key. */
private fun templateIcon(key: String) = when (key) {
    "climate" -> Icons.Default.Thermostat
    "frost" -> Icons.Default.AcUnit
    "door" -> Icons.Default.MeetingRoom
    "mailbox" -> Icons.Default.Mail
    "weather" -> Icons.Default.Cloud
    "air" -> Icons.Default.Air
    "motion" -> Icons.Default.SensorsIcon
    "battery" -> Icons.Default.BatteryAlert
    else -> Icons.Default.Add
}

/**
 * The sensor guide's start: first the power step, then the starting points as a grid, and the ways to start from a USB
 * claim, a shared link or an own sensor.
 */
@Composable
fun SensorStartScreen(onPick: (String) -> Unit, onImported: () -> Unit, onUsb: (() -> Unit)? = null) {
    Sensors.catalog.collectAsState().value
    val ctx = LocalContext.current
    val mine by Sensors.list.collectAsState()
    var msg by remember { mutableStateOf("") }
    var copyDialog by remember { mutableStateOf(false) }
    var allStarts by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { Sensors.loadCatalog() }
    androidx.activity.compose.BackHandler(SensorsNav.usb) { SensorsNav.usb = false }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { SensorsNav.usb = false } }
    if (SensorsNav.usb) { SensorUsbScreen(onBack = { SensorsNav.usb = false }, onDone = { SensorsNav.usb = false }); return }
    // Step 1 of 5: turn the sensor on, and say what powers it. A battery sensor sleeps between readings; a mains one stays awake.
    androidx.activity.compose.BackHandler(SensorsNav.powerDone) { SensorsNav.powerDone = false }
    if (!SensorsNav.powerDone) { SensorPowerStep(onUsb = { if (onUsb != null) onUsb() else SensorsNav.usb = true }); return }
    val templates = Sensors.templates()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            StepDots(2, 5)
        }
        Text("Pick a starting point", style = Type.topBarTitle.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold), color = Palette.c.text)
        Text("Pick what it should do, test it here, then send it to the device. You can change it later, also over the radio.", style = Type.body, color = Palette.c.textSub)
        if (templates.isEmpty()) Text("Loading the starting points from your host … If this stays, the host is too old: update maarse-host.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else (if (allStarts) templates else templates.take(6)).chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (t in row) Column(Modifier.weight(1f).heightIn(min = 128.dp).clip(Radius.card).background(Palette.c.surface)
                    .clickable { onPick(t.key) }.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Tile(templateIcon(t.key))
                    RawText(tr(t.title), style = Type.rowTitle.copy(fontWeight = FontWeight.SemiBold, hyphens = androidx.compose.ui.text.style.Hyphens.Auto, lineBreak = androidx.compose.ui.text.style.LineBreak.Paragraph), color = Palette.c.text)
                    RawText(tr(t.text), style = Type.rowSub, color = Palette.c.textSub)
                }
                if (row.size == 1) androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            }
        }
        if (!allStarts && templates.size > 6) SGroup { GroupRow("More starting points", last = true) { allStarts = true } }
        STitle("Or start from something you have")
        SGroup {
            GroupRow("First setup over a USB cable", "Once for a new sensor: it takes you as its owner", last = false) { if (onUsb != null) onUsb() else SensorsNav.usb = true }
            GroupRow("Paste a shared link", "Copy the link first, then press here", last = false) {
                val text = (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: ""
                runCatching { Sensors.fromShare(text) }
                    .onSuccess { Sensors.openImported(it); onImported() }
                    .onFailure { msg = if (text.isBlank()) "Nothing is copied yet. Copy the link first." else it.message ?: "This is not a Må:rse sensor link." }
            }
            GroupRow("Copy from one of my sensors", "Start from a setup you already have", last = false) { copyDialog = true }
            GroupRow("Copy my owner code", "Give it to the owner of a sensor so they can add you as an owner", last = true) {
                Sensors.ownerCode { c ->
                    if (c == null) msg = "Could not make the owner code"
                    else {
                        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Må:rse owner code", c))
                        msg = "Copied your owner code. Send it to the person who owns the sensor."
                    }
                }
            }
        }
        if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        if (copyDialog) {
            val withSetup = (mine ?: emptyList()).filter { it.hasSetup }
            PickDialog("Copy from", withSetup.map { it.node to it.title }.ifEmpty { listOf("" to "None of your sensors has a saved setup yet.") }, null, { node ->
                if (node.isNotEmpty()) Sensors.copyFrom(node) { r ->
                    r.onSuccess { s -> s.put("name", s.optString("name") + " copy"); Sensors.openImported(s); onImported() }
                        .onFailure { msg = it.message ?: "Error" }
                }
            }, { copyDialog = false })
        }
    }
}

/** Step 1 of the sensor guide: turn it on and say what powers it (battery sleeps between readings, mains stays awake). */
@Composable
private fun SensorPowerStep(onUsb: () -> Unit) {
    var mains by remember { mutableStateOf(SensorsNav.mains ?: false) }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StepDots(1, 5)
            }
            Text("Turn the sensor on", style = Type.topBarTitle.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold), color = Palette.c.text)
            Text("Put the battery in, or connect the sensor to power.", style = Type.body, color = Palette.c.textSub)
            ChoiceCard(Icons.Default.BatteryFull, "Battery", "Sleeps between readings and lasts for months", !mains, inset = false) { mains = false }
            ChoiceCard(Icons.Default.Power, "Power from a plug", "Always awake and answers at once", mains, inset = false) { mains = true }
            WhyCard("The rules run on the sensor itself, so alarms work even when the phone is off.", "How does a sensor work?")
            Group { NavRow("First time with this sensor?", Icons.Default.Usb, last = true) { onUsb() } }
            PageNote("Get it ready over USB from this phone, or from a computer. This is done once.")
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            PrimaryButton("Next", { SensorsNav.mains = mains; SensorsNav.powerDone = true })
        }
    }
}

/**
 * First setup of a new board over USB, from the phone: plug the board in, choose it when there are several, claim it.
 * [onDone] leads on once the board is claimed.
 */
@Composable
fun SensorUsbScreen(onBack: (() -> Unit)? = null, onDone: (() -> Unit)? = onBack) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var boards by remember { mutableStateOf(emptyList<android.hardware.usb.UsbDevice>()) }
    var chosen by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var claimed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            boards = dk.maarse.app.SensorUsbClaim.candidates(ctx)
            kotlinx.coroutines.delay(1000)
        }
    }
    val pick = boards.firstOrNull { it.deviceName == chosen } ?: boards.singleOrNull()
    val step = when { claimed != null -> 3; boards.isEmpty() -> 1; pick == null -> 2; else -> 3 }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (onBack != null) TextButton(onClick = onBack, Modifier.heightIn(min = 48.dp)) { Text("‹ Back to starting points") }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FlowIsland(tr("First setup of a new board"), step, 3)
                StepDots(step, 3)
            }
            val titleStyle = Type.topBarTitle.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
            when (step) {
                1 -> {
                    Text("Plug the board in", style = titleStyle, color = Palette.c.text)
                    Text("Connect the new sensor board to the phone's USB port with a cable that carries data (an OTG adapter may be needed). Må:rse notices it by itself.", style = Type.body, color = Palette.c.textSub)
                    Text("Waiting for a board …", style = Type.rowSub, color = Palette.c.textSub)
                    WhyCard("A new board does not know you yet. Over USB it takes your account as its owner, so only you can change it. This is done once.", "Why USB?")
                    Text("The radio the phone already uses is not shown here, and is never touched.", style = Type.rowSub, color = Palette.c.textSub)
                }
                2 -> {
                    Text("Choose the board", style = titleStyle, color = Palette.c.text)
                    Text("More than one board is plugged in. Pick the new sensor board.", style = Type.body, color = Palette.c.textSub)
                    for (d in boards) ChoiceCard(Icons.Default.Usb, dk.maarse.app.UsbRadio.labelOf(d), d.deviceName, chosen == d.deviceName, inset = false) { chosen = d.deviceName }
                }
                else -> {
                    if (claimed != null) {
                        Text("Done", style = titleStyle, color = Palette.c.text)
                        Text("Done: the board is yours. Pick a starting point.", style = Type.body, color = Palette.c.text)
                        RawText(claimed!!.take(8), style = Type.rowSub, color = Palette.c.textSub)
                    } else {
                        Text("Claim the board", style = titleStyle, color = Palette.c.text)
                        Text("The sensor takes you as its owner, so only you can change it. This takes a few seconds.", style = Type.body, color = Palette.c.textSub)
                        pick?.let { ChoiceCard(Icons.Default.Usb, dk.maarse.app.UsbRadio.labelOf(it), it.deviceName, true, inset = false) {} }
                        if (busy && message.isNotBlank()) Text(message, style = Type.body, color = Palette.c.textSub)
                        if (error.isNotBlank()) Text(error, style = Type.body, color = Palette.c.bad)
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (claimed != null) PrimaryButton("Pick a starting point", { onDone?.invoke() })
            else if (step == 3 && pick != null) PrimaryButton(if (busy) "Claiming …" else "Claim this board", {
                error = ""; message = ""; busy = true
                val device = pick
                scope.launch {
                    try { claimed = dk.maarse.app.SensorUsbClaim.claim(ctx, device) { message = tr(it) }; Sensors.claimedNode = claimed }
                    catch (e: dk.maarse.app.FlashError) { error = tr(e.message ?: "Something went wrong. Unplug the board, plug it in and try again.") }
                    catch (e: Exception) { error = tr("Something went wrong. Unplug the board, plug it in and try again.") }
                    busy = false
                }
            }, enabled = !busy)
        }
    }
}


/** The sources of a setup that are inputs (not outputs). */
private fun readable(setup: JSONObject) = setup.getJSONArray("sources").objs().filter { it.getJSONObject("input").getString("type") != "gpio_out" }
/** The output sources of a setup. */
private fun outputs(setup: JSONObject) = setup.getJSONArray("sources").objs().filter { it.getJSONObject("input").getString("type") == "gpio_out" }
/** The name of the source on a channel, or "?". */
private fun srcName(setup: JSONObject, chan: Int) = setup.getJSONArray("sources").objs().firstOrNull { it.getInt("chan") == chan }?.optString("name") ?: "?"
/** The unit of the source on a channel, or empty. */
private fun unitOf(setup: JSONObject, chan: Int): String {
    val k = setup.getJSONArray("sources").objs().firstOrNull { it.getInt("chan") == chan }?.optString("kind") ?: return ""
    return Sensors.unitOf(k)
}
private val OPS = listOf("<" to "is below", ">" to "is above", "<=" to "is at most", ">=" to "is at least", "==" to "is exactly", "!=" to "is not")

/** A name inside a sentence: "temperature", but "CO₂" stays. */
private fun midName(s: String) = if (s.length > 1 && s[1].isLowerCase()) s.replaceFirstChar { it.lowercase() } else s

/** A rule as one sentence: its condition and what it then does. */
private fun ruleSummary(setup: JSONObject, r: JSONObject): String {
    val w = r.getJSONObject("when")
    val head = when (w.getString("type")) {
        "every" -> tr("Every {0} minutes", w.getInt("secs") / 60)
        "compare" -> tr("When") + " ${midName(tr(srcName(setup, w.getInt("chan"))))} " + tr(OPS.firstOrNull { it.first == w.getString("op") }?.second ?: "") + " ${fmt(w.getDouble("value"))} ${unitOf(setup, w.getInt("chan"))}"
        "change" -> tr("When {0} changes by more than {1}", midName(tr(srcName(setup, w.getInt("chan")))), fmt(w.getDouble("delta")))
        else -> tr(when (w.optString("to")) { "high" -> "When {0} reads 1"; "low" -> "When {0} reads 0"; else -> "When {0} changes" }, midName(tr(srcName(setup, w.getInt("chan")))))
    }
    val acts = r.getJSONArray("then").objs().joinToString(", ") {
        when (it.getString("type")) {
            "report" -> tr("send readings")
            "alarm" -> tr("alarm “{0}”", it.optString("text"))
            "set_out" -> tr(if (it.getBoolean("on")) "set {0} on" else "set {0} off", srcName(setup, it.getInt("chan")))
            else -> tr("wake every {0} s", it.optInt("secs"))
        }
    }
    return "$head → $acts"
}

/** What Send is doing, right above the buttons, so it is seen without scrolling. */
@Composable
private fun SendStatusLine(result: String) {
    val prog by Sensors.progress.collectAsState()
    val sent by Sensors.status.collectAsState()
    val cs = MaterialTheme.colorScheme
    val failed by Sensors.sendError.collectAsState()
    val text = sent ?: prog?.let { (n, tot) -> tr("{0} of {1} packets sent", n, tot) } ?: result.takeIf { it.isNotBlank() && it != "Sending ..." }
    // A failed send is told in red; so is a radio send that could not start (its text is the reason).
    val bad = failed ?: if (sent == null && prog == null) text else null
    if (bad != null) Text(bad, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = cs.error, modifier = Modifier.fillMaxWidth())
    else if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = cs.primary, modifier = Modifier.fillMaxWidth())
}

/** The way to send: over the USB cable (at once) or over the radio. USB is the default for a board that has not been set up. */
private fun wantsUsb(d: SensorDesign, boards: List<android.hardware.usb.UsbDevice>) =
    d.viaUsb ?: (boards.isNotEmpty() && (d.node == null || d.node == Sensors.claimedNode))

/** Sends by the chosen way. [setResult] gets the text of the radio start (or its reason for not starting). */
private fun sendNow(d: SensorDesign, ctx: android.content.Context, scope: kotlinx.coroutines.CoroutineScope, setResult: (String) -> Unit) {
    val boards = dk.maarse.app.SensorUsbClaim.candidates(ctx)
    if (!wantsUsb(d, boards)) { setResult(Sensors.sendRadio()); return }
    setResult("")
    val device = boards.firstOrNull()
    if (device == null) { Sensors.status.value = null; Sensors.sendError.value = "Plug in the sensor board with a USB cable."; return }
    scope.launch { Sensors.sendUsb(ctx, device) }
}

/**
 * The bar that says whether the design fits on the sensor: it fits (with the numbers in the Advanced view), it does
 * not fit yet (with the reason) or it is being checked.
 */
@Composable
private fun FitBar(d: SensorDesign, @Suppress("UNUSED_PARAMETER") rev: Int) {
    // Reads the revision itself, so the bar follows the check even when its parent did not redraw.
    Sensors.rev.collectAsState().value
    val k = d.compiled
    val ok = k?.optBoolean("ok") == true
    val bad = k != null && !ok
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (bad) cs.errorContainer else cs.primaryContainer).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (ok) "✓" else if (bad) "!" else "…", fontWeight = FontWeight.Bold, color = if (bad) cs.onErrorContainer else cs.onPrimaryContainer)
        Column(Modifier.weight(1f)) {
            Text(if (ok) "Fits on the sensor" else if (bad) "Does not fit yet" else "Checking …", fontWeight = FontWeight.SemiBold, color = if (bad) cs.onErrorContainer else cs.onPrimaryContainer)
            val line = when {
                ok && !SettingsView.advanced -> ""
                ok -> "Rules ${k!!.getInt("rules")} of ${k.getInt("rule_limit")} · Inputs ${k.getInt("sources")} of ${k.getInt("source_limit")} · ${k.getInt("size")} of ${k.getInt("limit")} bytes · ≈ ${"%.0f".format(k.getDouble("airtime_s_per_day"))} s radio per day"
                bad -> k!!.optString("error")
                else -> ""
            }
            if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, color = if (bad) cs.onErrorContainer else cs.onPrimaryContainer)
        }
    }
}

/** The head of a designer step: step dots and the title; the steps cannot be tapped. */
@Composable
private fun Stepper(step: Int, onStep: (Int) -> Unit) {
    // One step per screen (mockup): the guide's island and dots; the starting point is step 1 of 4.
    @Suppress("UNUSED_PARAMETER") onStep
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        StepDots(step + 2, 5)
        Text(listOf("Setup", "Rules", "Test and send")[step - 1], Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            style = Type.topBarTitle.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold), color = Palette.c.text)
    }
}

/** The sensor designer: the Setup, Rules and Test and send steps, the fit bar and Send, and the dialogs they open. */
@Composable
fun SensorDesignScreen(onRule: (Int) -> Unit, onSend: () -> Unit) {
    val rev = Sensors.rev.collectAsState().value
    val d = Sensors.design ?: return
    // A new design starts at step 1; coming back from a rule keeps the step.
    remember(d) {
        if (SensorsNav.stepFor !== d) {
            SensorsNav.stepFor = d; SensorsNav.step = 1
            // What powers it (the first step) decides whether it sleeps between readings.
            SensorsNav.mains?.let { d.setup.put("sleep", !it); SensorsNav.mains = null }
        }
        0
    }
    val step = SensorsNav.step
    val setup = d.setup
    var dialog by remember { mutableStateOf<String?>(null) }
    var tplKey by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf("") }
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val sending by Sensors.sending.collectAsState()
    val board = setup.optString("board", "heltec_v4")
    val who = setup.optString("name").ifBlank { "the sensor" }
    Column(Modifier.fillMaxSize()) {
        Stepper(step) { SensorsNav.step = it }
        // Every step starts at its top.
        val stepScroll = remember(step) { androidx.compose.foundation.ScrollState(0) }
        Column(Modifier.weight(1f).verticalScroll(stepScroll).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (step == 1) SetupStep(setup, board, d.note, rev, { dialog = it })
            else if (step == 2) RulesStep(setup, rev, { dialog = it }, onRule)
            else TestAndSendBody(d, result, rev)
            androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
        }
        // Fixed at the bottom: whether it fits, and the way on.
        Column(Modifier.fillMaxWidth().background(Palette.c.bg).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (step == 3) SendStatusLine(result)
            // Step 3 has its own "Fits on the sensor" card.
            if (step < 3 || d.compiled?.optBoolean("ok") != true) FitBar(d, rev)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (step > 1) SecondaryButton("Back", { SensorsNav.step = step - 1 }, Modifier.weight(1f))
                if (step < 3) PrimaryButton("Continue", { SensorsNav.step = step + 1 }, Modifier.weight(1f))
                else PrimaryButton("Send", { sendNow(d, ctx, scope, { result = it }) }, Modifier.weight(1f), enabled = d.compiled?.optBoolean("ok") == true && !sending)
            }
        }
    }
    when (dialog) {
        "board" -> PickDialog("Board", Sensors.boards(), board, { id ->
            if (Sensors.boardAvailable(id)) { setup.put("board", id); d.note = ""; Sensors.changed() }
            else { d.note = Sensors.boardName(id).substringBefore(" (") + " cannot read sensors yet: its firmware is not ready."; Sensors.changed() }
        }, { dialog = null })
        // Mockup: a sheet "Wake and measure every" with four choices; "Other" keeps the number field.
        "interval" -> Sheet("Wake and measure every", { dialog = null }) {
            val now = setup.optInt("interval_s", 900)
            val opts = listOf(60 to "1 min", 600 to "10 min", 1800 to "30 min", 3600 to "1 hour")
            ChoiceList(opts.map { it.first.toString() to tr(it.second) } + ("other" to tr("Other …")), if (opts.any { it.first == now }) now.toString() else "other") { v ->
                if (v == "other") dialog = "interval-n" else { setup.put("interval_s", v.toInt()); Sensors.changed(); dialog = null }
            }
        }
        "interval-n" -> NumberDialog("Wake and read every", (setup.optInt("interval_s", 900) / 60).toDouble(), "minutes", { setup.put("interval_s", maxOf(1, it.toInt()) * 60); Sensors.changed() }, { dialog = null })
        "addsource" -> AddSensorPage(setup, board, onCustom = { dialog = "custom" }, onDismiss = { dialog = null })
        "custom" -> CustomSensorDialog(setup, null, onDismiss = { dialog = null })
        "quiet" -> QuietDialog(setup, { dialog = null })
        "template" -> PickDialog("Start from a template", Sensors.templates().map { it.key to it.title }, null, { tplKey = it }, { dialog = null })
    }
    tplKey?.let { key ->
        val title = Sensors.templates().firstOrNull { it.key == key }?.title ?: key
        AlertDialog(onDismissRequest = { tplKey = null }, title = { Text(title) },
            text = { Text("Replace the inputs and rules of this sensor with this starting point? The name and who gets the messages stay.") },
            confirmButton = { TextButton(onClick = {
                val n = Sensors.newSetup(key)
                setup.put("sources", n.get("sources")); setup.put("rules", n.get("rules")); setup.put("interval_s", n.optInt("interval_s", 900))
                if (setup.optString("name").isBlank()) setup.put("name", n.optString("name"))
                Sensors.changed(); tplKey = null
            }) { Text("Replace") } },
            dismissButton = { TextButton(onClick = { tplKey = null }) { Text("Cancel") } })
    }
}

/** Step 1: the name, the board, the inputs and outputs, and who gets the messages. */
@Composable
private fun SetupStep(setup: JSONObject, board: String, note: String, @Suppress("UNUSED_PARAMETER") rev: Int, open: (String) -> Unit) {
    OutlinedTextField(setup.optString("name"), { setup.put("name", it.take(30)); Sensors.changed() }, Modifier.fillMaxWidth(), label = { Text("Name, e.g. Cellar") }, singleLine = true)
    if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    STitle("This sensor")
    SCard {
        Text("Device type", style = MaterialTheme.typography.bodySmall)
        Chip(if (setup.has("board")) Sensors.boardName(board) else tr("Choose the board"), 3) { open("board") }
        Sensors.boardNote(board).takeIf { it.isNotBlank() && SettingsView.advanced }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Sensors.boardGrove(board).takeIf { it.isNotBlank() && SettingsView.advanced }?.let { g ->
            var more by remember { mutableStateOf(false) }
            TextButton(onClick = { more = !more }, Modifier.heightIn(min = 48.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text((if (more) "▾ " else "▸ ") + tr("Plugging in Grove sensors"), style = MaterialTheme.typography.bodyMedium) }
            if (more) Text(g, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("Wake and read every", style = MaterialTheme.typography.bodySmall)
        Chip("${setup.optInt("interval_s", 900) / 60} minutes", 3) { open("interval") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Sleep between readings (saves battery)", Modifier.weight(1f))
            Switch(setup.optBoolean("sleep", true), { setup.put("sleep", it); Sensors.changed() })
        }
    }
    STitle("What it measures")
    SCard {
        val chips = mutableMapOf<String, Int>()
        for (s in setup.getJSONArray("sources").objs()) {
            val inp = s.getJSONObject("input")
            val chipKey = if (inp.getString("type") in I2C_TYPES) inp.getString("type") + ":" + inp.optString("device") + ":" + inp.optInt("addr") else null
            val first = chipKey == null || chipKey !in chips
            if (s.getInt("chan") != setup.getJSONArray("sources").getJSONObject(0).getInt("chan")) androidx.compose.foundation.layout.Spacer(Modifier.height(10.dp))
            if (chipKey != null && first) chips[chipKey] = s.getInt("chan")
            Text("#${s.getInt("chan")}  ${tr(s.optString("name"))} · " + if (first) inputText(inp, board) else tr("same chip as #{0}", chips[chipKey]), style = MaterialTheme.typography.bodyMedium)
            SourceExtras(setup, s, board, first)
            if (inp.getString("type") == "gpio_in") Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Wake the sensor when this pin changes (a reed switch that closes, a button)", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Switch(inp.optBoolean("wake"), { on ->
                    inp.put("wake", on)
                    // A switch that closes when it happens, to ground: no current flows while nothing happens.
                    if (on) { inp.put("invert", true); inp.put("pull", "up") }
                    Sensors.changed()
                })
            }
        }
        OutlinedButton(onClick = { open("addsource") }, Modifier.heightIn(min = 48.dp)) { Text("+ Add sensor or pin") }
    }
    STitle("Who gets it")
    SCard {
        for ((key, label) in listOf("report_to" to "Readings", "alarm_to" to "Alarms")) {
            val to = setup.optJSONObject(key) ?: JSONObject("""{"owners":[0],"channel":false}""").also { setup.put(key, it) }
            val me = (0 until to.getJSONArray("owners").length()).any { to.getJSONArray("owners").getInt(it) == 0 }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("{0} to me", tr(label)), Modifier.weight(1f))
                Switch(me, { on -> to.put("owners", JSONArray().also { a -> if (on) a.put(0) }); Sensors.changed() })
            }
        }
        Text("Owners are people (accounts). Never the public channel.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * The rules step: the rules as sentences with a switch each, adding a rule, the host's "went quiet" rule and the
 * template choice.
 */
@Composable
private fun RulesStep(setup: JSONObject, @Suppress("UNUSED_PARAMETER") rev: Int, open: (String) -> Unit, onRule: (Int) -> Unit) {
    val rules = setup.getJSONArray("rules").objs()
    SGroup {
        if (rules.isEmpty()) Text("No rules yet. Add one to get an alarm or a regular report.", Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        rules.forEachIndexed { i, r ->
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { onRule(i) }.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(r.optString("name").ifBlank { tr("Rule {0}", i + 1) }, fontWeight = FontWeight.SemiBold)
                    Text(ruleSummary(setup, r), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(r.optBoolean("on", true), { r.put("on", it); Sensors.changed() })
            }
            androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        TextButton(onClick = {
            val id = (rules.maxOfOrNull { it.optInt("id") } ?: 0) + 1
            val src = readable(setup).firstOrNull()
            val rule = JSONObject("""{"id":$id,"then":[{"type":"alarm","text":"Alarm"}]}""").put("name", tr("Rule {0}", id))
            rule.put("when", if (src != null) JSONObject("""{"type":"compare","chan":${src.getInt("chan")},"op":"<","value":10,"clear":10,"count":1}""") else JSONObject("""{"type":"every","secs":900}"""))
            setup.getJSONArray("rules").put(rule); Sensors.changed(); onRule(rules.size)
        }, Modifier.heightIn(min = 48.dp).padding(horizontal = 6.dp)) { Text("+ Add a rule") }
    }
    SGroup {
        val q = setup.optJSONObject("quiet")
        val min = q?.optInt("min", 120) ?: 120
        GroupRow("Device went quiet", if (q?.optBoolean("on", true) == false) tr("off")
            else tr("Your phone or computer tells you after {0} without a reading", if (min % 60 == 0) plural(min / 60, "hour") else plural(min, "minute")), last = false) { open("quiet") }
        GroupRow("Start from a template", "Replaces the inputs and rules", last = true) { open("template") }
    }
    Text("Rules run on the sensor itself, so alarms work even when your phone is off.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}


/** The host rule "device went quiet": on or off, and after how many minutes without a reading. */
@Composable
private fun QuietDialog(setup: JSONObject, onDismiss: () -> Unit) {
    val q = setup.optJSONObject("quiet") ?: JSONObject("""{"on":true,"min":120}""")
    var on by remember { mutableStateOf(q.optBoolean("on", true)) }
    var min by remember { mutableStateOf(q.optInt("min", 120).toString()) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Device went quiet") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Your phone or PC host shows the sensor as quiet when it sends nothing for a while. It catches a dead battery, and needs the host to be running.", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) { Text("Rule is on", Modifier.weight(1f)); Switch(on, { on = it }) }
                OutlinedTextField(min, { min = it.filter { c -> c.isDigit() }.take(5) }, singleLine = true, label = { Text("No reading for") }, suffix = { Text("minutes") },
                    enabled = on, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
        },
        confirmButton = { TextButton(onClick = {
            setup.put("quiet", JSONObject().put("on", on).put("min", maxOf(5, min.toIntOrNull() ?: 120)))
            Sensors.changed(); onDismiss()
        }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

// ----- adding sensors (the choices come from the host's catalog) -----

private val I2C_TYPES = setOf("bme280", "i2c", "i2c_custom")

/** The board's pins that no source uses; the I2C pins are left out once an I2C sensor is there. */
private fun freePins(setup: JSONObject, board: String): List<Pair<Int, String>> {
    val srcs = setup.getJSONArray("sources").objs()
    val used = srcs.mapNotNull { it.getJSONObject("input").optInt("pin", -1).takeIf { p -> p >= 0 } }.toSet()
    val i2c = if (srcs.any { it.getJSONObject("input").getString("type") in I2C_TYPES }) Sensors.i2cPins(board)?.toSet() ?: emptySet() else emptySet()
    return Sensors.pins(board).filter { it.first !in used && it.first !in i2c }
}

/** The lowest channel number no source has. */
private fun nextChan(setup: JSONObject): Int { var c = 1; val a = setup.getJSONArray("sources").objs(); while (a.any { it.getInt("chan") == c }) c++; return c }

/** A free analogue connection: a pin of the board, else a channel of an ADS1115 on I2C. */
private fun freeAnalog(setup: JSONObject, board: String): JSONObject? {
    val srcs = setup.getJSONArray("sources").objs().map { it.getJSONObject("input") }
    for ((p, _) in Sensors.adcPins(board)) if (srcs.none { it.getString("type") == "adc" && it.optInt("pin") == p }) return JSONObject("""{"type":"adc","pin":$p,"mul":1}""")
    if (Sensors.i2cPins(board) != null) for (k in 0..3) if (srcs.none { it.getString("type") == "i2c" && it.optString("device") == "ads1115" && it.optInt("what") == k }) return JSONObject("""{"type":"i2c","device":"ads1115","addr":72,"what":$k}""")
    return null
}

/** A number as 0x hex. */
private fun hex(n: Int) = "0x" + n.toString(16)

/** The plain title of a sensor; when two different chips share it, the chip name tells them apart. */
private fun sensorLabel(x: JSONObject): String {
    val t = x.optString("title").ifBlank { x.optString("name") }
    val same = Sensors.catalogSensors().count { it.optString("bus") == "i2c" && it.optString("title").ifBlank { it.optString("name") } == t } > 1
    return if (same && x.optString("bus") == "i2c") t + " (" + x.optString("name") + ")" else t
}

/** How a source is connected, in words. */
private fun inputText(inp: JSONObject, board: String): String = when (inp.getString("type")) {
    "i2c" -> (Sensors.sensorByDevice(inp.optString("device"))?.let { sensorLabel(it) } ?: inp.optString("device")) + " · " + tr("sensor port")
    "i2c_custom" -> tr("your own sensor") + " · " + tr("sensor port")
    "bme280" -> tr("Temperature, humidity and air pressure") + " · " + tr("sensor port")
    "battery", "chip_temp" -> tr("built in")
    "adc" -> tr("analogue pin") + " " + (Sensors.adcPins(board).firstOrNull { it.first == inp.optInt("pin") }?.second ?: "${inp.optInt("pin")}")
    else -> inp.getString("type").replace('_', ' ')
}

/** A page that covers the screen with its own back arrow (a sub-page of the designer that the shell has no screen for). */
@Composable
private fun FullPage(title: String, onBack: () -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    // A full-screen dialog that cannot be dragged: a bottom sheet followed the finger when a list was grabbed near
    // the top. The window draws edge to edge, so the bars and the keyboard are handled with insets here.
    AppWindow(onBack, fullScreen = true, background = MaterialTheme.colorScheme.background) {
        ReachScaffold(
            background = MaterialTheme.colorScheme.background,
            topBar = {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
            },
        ) { content() }
    }
}

/** Add a sensor or pin: the board note first, then the choices grouped, each with a tag for how it connects. */
@Composable
private fun AddSensorPage(setup: JSONObject, board: String, onCustom: () -> Unit, onDismiss: () -> Unit) {
    var q by remember { mutableStateOf("") }
    val srcs = setup.getJSONArray("sources")
    val hasI2c = Sensors.i2cPins(board) != null
    val builtin = buildList {
        val types = srcs.objs().map { it.getJSONObject("input").getString("type") }
        if ("battery" !in types) add(JSONObject("""{"id":"battery","name":"Battery voltage","group":"Built in","bus":"builtin","note":""}"""))
        if ("chip_temp" !in types) add(JSONObject("""{"id":"chip_temp","name":"Chip temperature","group":"Built in","bus":"builtin","note":""}"""))
    }
    val own = JSONObject("""{"id":"custom_i2c","name":"Build your own (I²C)","group":"Your own","bus":"custom","note":"A chip that is not in the list: describe how to talk to it.","grove":""}""")
    // Mockup groups: Grove and I²C, Pins, Advanced. The catalog's own "group" names a measurement kind, so the
    // mockup group is derived from bus (i2c -> Grove and I²C; analog, digital and built in -> Pins) and "advanced".
    fun grp(x: JSONObject) = when {
        x.optBoolean("advanced") || x.getString("bus") == "custom" -> "Advanced"
        x.getString("bus") == "i2c" -> "Grove and I²C"
        else -> "Pins"
    }
    val all = (builtin + Sensors.catalogSensors() + own).sortedBy { listOf("Grove and I²C", "Pins", "Advanced").indexOf(grp(it)) }
    /** Whether a choice matches the search text. */
    fun matches(x: JSONObject) = q.isBlank() || (sensorLabel(x) + " " + x.optString("name") + " " + x.optString("grove") + " " + x.optString("note")).contains(q.trim(), ignoreCase = true)
    /** The line under a choice: its Grove name or chip, and the note. */
    fun sub(x: JSONObject): String = listOf(x.optString("grove").ifBlank { if (x.getString("bus") == "i2c") "Chip " + x.optString("name") else "" }, x.optString("note")).filter { it.isNotBlank() }.joinToString(" · ")
    /** Whether this board can take a choice. */
    fun usable(x: JSONObject) = when (x.getString("bus")) {
        "i2c", "custom" -> hasI2c
        "analog" -> Sensors.adcPins(board).isNotEmpty() || hasI2c
        "builtin" -> true
        "digital_out" -> Sensors.boardOutputs(board) && freePins(setup, board).isNotEmpty()
        else -> freePins(setup, board).isNotEmpty()
    }
    /** Why a choice cannot be taken on this board. */
    fun why(x: JSONObject) = when (x.getString("bus")) {
        "i2c", "custom" -> "This board has no sensor port."
        "analog" -> "This board cannot read analogue sensors."
        "digital_out" -> if (!Sensors.boardOutputs(board)) "This board cannot switch things on yet." else "No free pin: remove one first."
        else -> "No free pin: remove one first."
    }
    /** The short connection tag of a choice. */
    fun tag(x: JSONObject) = when (x.getString("bus")) {
        "i2c", "custom" -> "I²C"
        "analog" -> if (Sensors.adcPins(board).isNotEmpty()) "analog pin" else "needs ADS1115"
        "builtin" -> "built in"
        else -> "1 pin"
    }
    val update = Sensors.catalog.collectAsState().value?.optJSONObject("update")
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    FullPage("Add a sensor or pin", onDismiss) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search") }, placeholder = { Text("SHT31, soil, door, CO2") })
            // What this board can take, so a choice that does not fit is not a surprise.
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(SensorColors.tealContainer).padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(Sensors.boardName(board), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text((if (hasI2c) tr("I²C on {0}", Sensors.i2cText(board)) else tr("No sensor port")) + " · " + plural(freePins(setup, board).size, "free pin") +
                    (if (Sensors.adcPins(board).isEmpty() && hasI2c) ". " + tr("Analog sensors need an ADS1115.") else "."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            /** The choices by group as tappable rows; a tap adds the sensor or opens the builder. */
            @Composable fun Items(items: List<JSONObject>) {
                for (g in items.map { grp(it) }.distinct()) {
                    val rows = items.filter { grp(it) == g && matches(it) }
                    if (rows.isEmpty()) continue
                    STitle(g)
                    SGroup {
                        rows.forEachIndexed { i, x ->
                            val ok = usable(x)
                            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = ok) { onDismiss(); if (x.getString("bus") == "custom") onCustom() else addSensor(setup, board, x) }
                                .padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text(sensorLabel(x), color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)
                                    val line = if (ok) sub(x) else why(x)
                                    if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Box(Modifier.clip(RoundedCornerShape(6.dp)).background(if (ok) SensorColors.tealContainer else MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 7.dp, vertical = 2.dp)) {
                                    Text(tag(x), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, maxLines = 1,
                                        color = if (ok) SensorColors.teal else MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (i < rows.lastIndex) androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
            Items(all)
            if (all.none { matches(it) }) Text("Nothing matches. Try another word, like the name on the box.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
            if (update != null) {
                val day = { t: Long -> java.text.DateFormat.getDateInstance().format(java.util.Date(t * 1000)) }
                val ver = update.optLong("version")
                Text(tr("Sensor list from {0}", day(ver)) + " (" + tr(if (ver == update.optLong("built_in_version")) "came with this program" else "updated from GitHub") + ")" +
                    update.optString("error").takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty() + if (note.isNotBlank()) " · $note" else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                if (update.optBoolean("can_update")) Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = !busy, onClick = { busy = true; note = "Checking GitHub …"; Sensors.updateCatalog { note = it; busy = false } }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Check for updates") }
                    Checkbox(update.optBoolean("auto", true), { Sensors.setCatalogAuto(it) }); Text("automatically", style = MaterialTheme.typography.bodySmall)
                } else Text("This program cannot check for newer lists.", style = MaterialTheme.typography.bodySmall)
            }
            androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
        }
    }
}


/**
 * Adds the sources of a catalog choice to the setup, on free channels, pins or I2C inputs, up to eight in all; does
 * nothing when there is no room.
 */
private fun addSensor(setup: JSONObject, board: String, x: JSONObject) {
    val arr = setup.getJSONArray("sources")
    val room = { n: Int -> arr.length() + n <= 8 }
    /** Appends one source on the next free channel. */
    fun add(kind: String, name: String, input: JSONObject, preset: String? = null, map: JSONObject? = null) {
        val o = JSONObject().put("chan", nextChan(setup)).put("kind", kind).put("name", name).put("input", input)
        if (preset != null) o.put("preset", preset)
        if (map != null) o.put("map", map)
        arr.put(o)
    }
    when (x.getString("bus")) {
        "builtin" -> if (room(1)) { if (x.getString("id") == "battery") add("voltage", "Battery", JSONObject("""{"type":"battery"}""")) else add("temperature", "Chip temperature", JSONObject("""{"type":"chip_temp"}""")) }
        "i2c" -> { val ch = x.getJSONArray("channels").objs(); if (room(ch.size)) for (c in ch) add(c.getString("kind"), c.getString("name"), JSONObject().put("type", "i2c").put("device", x.getString("device")).put("addr", x.getJSONArray("addrs").getInt(0)).put("what", c.getInt("what")), x.getString("id")) }
        "analog" -> { val inp = freeAnalog(setup, board); if (inp != null && room(1)) add(x.getString("kind"), x.getString("name"), inp, x.getString("id"), x.optJSONObject("map")?.let { JSONObject(it.toString()) }) }
        else -> {
            val free = freePins(setup, board)
            if (free.isNotEmpty() && room(1)) {
                val inp = if (x.getString("bus") == "digital_in") JSONObject().put("type", "gpio_in").put("pin", free[0].first).put("pull", x.optString("pull", "none")).put("invert", x.optBoolean("invert"))
                          else JSONObject().put("type", "gpio_out").put("pin", free[0].first).put("active_low", x.optBoolean("active_low")).put("default_s", 60).put("max_s", 0)
                add("digital", x.getString("name"), inp, x.getString("id"))
            }
        }
    }
    Sensors.changed()
}

/** Pin, analogue connection, calibration and I²C address of one source. */
@Composable
private fun SourceExtras(setup: JSONObject, s: JSONObject, board: String, first: Boolean = true) {
    val inp = s.getJSONObject("input")
    val type = inp.getString("type")
    val chan = s.getInt("chan")
    var dlg by remember(chan) { mutableStateOf<String?>(null) }
    val ads = type == "i2c" && inp.optString("device") == "ads1115"
    val analog = type == "adc" || ads
    val srcs = setup.getJSONArray("sources").objs()
    val unit = Sensors.unitOf(s.optString("kind"))
    val addrCount = Sensors.sensorByDevice(inp.optString("device"))?.optJSONArray("addrs")?.length() ?: 0
    val pinChoice = (type == "gpio_in" || type == "gpio_out") && freePins(setup, board).size + (if (Sensors.pins(board).any { it.first == inp.optInt("pin") }) 1 else 0) > 1
    val hasExtras = (type == "i2c" && first && addrCount > 1) || pinChoice || analog || type == "i2c_custom" || type == "gpio_out"
    // What a person must choose about an output is shown at once.
    var open by remember(chan) { mutableStateOf(type == "gpio_out") }
    // What a person needs to know in plain words, without opening the details.
    if (ads && s.optString("preset").let { it.isNotBlank() && it != "ads1115" })
        Text("This board has no analogue input. Plug this sensor into a Grove ADC module (ADS1115), and the module into the sensor port.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    if (hasExtras) TextButton(onClick = { open = !open }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text((if (open) "▾ " else "▸ ") + "Details", style = MaterialTheme.typography.bodyMedium) }
    if (open) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (type == "i2c") {
            val addrs = Sensors.sensorByDevice(inp.optString("device"))?.optJSONArray("addrs")
            if (first && addrs != null && addrs.length() > 1) Chip("I²C address ${hex(inp.optInt("addr"))}", 3) { dlg = "addr" }
        }
        if (type == "gpio_in" || type == "gpio_out") {
            val free = freePins(setup, board)
            val here = Sensors.pins(board).firstOrNull { it.first == inp.optInt("pin") }
            if (free.size + (if (here != null) 1 else 0) > 1) Chip("Pin " + (here?.second ?: inp.optInt("pin")), 3) { dlg = "pin" }
        }
        if (analog) Chip("Connected to " + if (ads) "ADS1115 A${inp.optInt("what")}" else (Sensors.adcPins(board).firstOrNull { it.first == inp.optInt("pin") }?.second ?: "pin"), 3) { dlg = "conn" }
        if (type == "i2c_custom") Chip("Edit how it is read", 3) { dlg = "custom" }
        if (type == "gpio_out") {
            Chip("Switched on when the pin is " + if (inp.optBoolean("active_low")) "Low" else "High", 3) { dlg = "polarity" }
            val d = if (inp.has("default_s")) inp.optInt("default_s") else 60
            Chip(if (d == 0) "Stays on until I switch it off" else "Switches off again after $d s", 3) { dlg = "ontime" }
            val m = inp.optInt("max_s")
            Chip(if (m == 0) "Longest time it may stay on: no limit" else "Longest time it may stay on: $m s", 3) { dlg = "maxtime" }
        }
        if (analog && !s.has("map")) Chip("Show as a level (0 to 100 %)", 3) { s.put("kind", "percent"); s.put("map", JSONObject("""{"in":[0,3000],"out":[0,100]}""")); Sensors.changed() }
    }
    if (open && type == "gpio_out" && setup.optBoolean("sleep", true))
        Text(tr("A sensor that sleeps hears the switch when it wakes up, about every {0} minutes. Turn off \"Sleep between\" if it has power and should answer at once.", setup.optInt("interval_s", 900) / 60),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (s.has("map")) {
        val m = s.getJSONObject("map")
        Text("Calibration: reading in mV, then what to show", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (k in 0..1) Chip("${fmt(m.getJSONArray("in").getDouble(k))} mV → ${fmt(m.getJSONArray("out").getDouble(k))} $unit", 3) { dlg = "cal$k" }
        }
        Sensors.sensorById(s.optString("preset"))?.optString("calibrate")?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    }
    when {
        dlg == "pin" -> {
            val here = Sensors.pins(board).firstOrNull { it.first == inp.optInt("pin") }
            val opts = (listOfNotNull(here) + freePins(setup, board)).distinctBy { it.first }
            PickDialog("Pin", opts.map { it.first.toString() to it.second }, inp.optInt("pin").toString(), { inp.put("pin", it.toInt()); Sensors.changed() }, { dlg = null })
        }
        dlg == "conn" -> {
            val opts = mutableListOf<Pair<String, String>>()
            for ((p, l) in Sensors.adcPins(board)) if (srcs.none { it !== s && it.getJSONObject("input").getString("type") == "adc" && it.getJSONObject("input").optInt("pin") == p }) opts.add("adc,$p" to "$l (on the board)")
            if (Sensors.i2cPins(board) != null) for (k in 0..3) if (srcs.none { it !== s && it.getJSONObject("input").optString("device") == "ads1115" && it.getJSONObject("input").optInt("what") == k }) opts.add("ads,$k" to "ADS1115 input A$k (I²C)")
            PickDialog("Connected to", opts, if (ads) "ads,${inp.optInt("what")}" else "adc,${inp.optInt("pin")}", { v ->
                val (k, n) = v.split(",")
                s.put("input", if (k == "adc") JSONObject("""{"type":"adc","pin":$n,"mul":1}""") else JSONObject("""{"type":"i2c","device":"ads1115","addr":72,"what":$n}"""))
                Sensors.changed()
            }, { dlg = null })
        }
        dlg == "addr" -> {
            val addrs = Sensors.sensorByDevice(inp.optString("device"))!!.getJSONArray("addrs")
            PickDialog("I²C address", (0 until addrs.length()).map { addrs.getInt(it).toString() to hex(addrs.getInt(it)) }, inp.optInt("addr").toString(), { v ->
                val old = inp.optInt("addr")
                for (o in srcs) { val i = o.getJSONObject("input"); if (i.getString("type") == "i2c" && i.optString("device") == inp.optString("device") && i.optInt("addr") == old) i.put("addr", v.toInt()) }
                Sensors.changed()
            }, { dlg = null })
        }
        dlg?.startsWith("cal") == true -> {
            val k = dlg!!.removePrefix("cal").toInt()
            val m = s.getJSONObject("map")
            CalibrateDialog(m.getJSONArray("in").getDouble(k), m.getJSONArray("out").getDouble(k), unit, { a, b -> m.getJSONArray("in").put(k, a); m.getJSONArray("out").put(k, b); Sensors.changed() }, { dlg = null })
        }
        dlg == "custom" -> CustomSensorDialog(setup, s, onDismiss = { dlg = null })
        dlg == "polarity" -> PickDialog("Switched on when the pin is", listOf("high" to "High", "low" to "Low"), if (inp.optBoolean("active_low")) "low" else "high",
            { inp.put("active_low", it == "low"); Sensors.changed() }, { dlg = null })
        dlg == "ontime" -> PickDialog("Switches off again after", listOf("0" to "Stays on until I switch it off", "30" to "30 seconds", "60" to "1 minute", "300" to "5 minutes", "900" to "15 minutes", "3600" to "1 hour", "other" to "Another time …"),
            (if (inp.has("default_s")) inp.optInt("default_s") else 60).toString(), { v -> if (v == "other") dlg = "ontime_n" else { inp.put("default_s", v.toInt()); Sensors.changed() } }, { if (dlg == "ontime") dlg = null })
        dlg == "ontime_n" -> NumberDialog("Switches off again after", (if (inp.has("default_s")) inp.optInt("default_s") else 60).toDouble().coerceAtLeast(1.0), "seconds",
            { inp.put("default_s", it.toInt().coerceIn(1, 65535)); Sensors.changed() }, { dlg = null })
        dlg == "maxtime" -> PickDialog("Longest time it may stay on", listOf("0" to "No limit", "60" to "1 minute", "300" to "5 minutes", "900" to "15 minutes", "3600" to "1 hour", "other" to "Another time …"),
            inp.optInt("max_s").toString(), { v -> if (v == "other") dlg = "maxtime_n" else { inp.put("max_s", v.toInt()); Sensors.changed() } }, { if (dlg == "maxtime") dlg = null })
        dlg == "maxtime_n" -> NumberDialog("Longest time it may stay on", inp.optInt("max_s").toDouble().coerceAtLeast(1.0), "seconds",
            { inp.put("max_s", it.toInt().coerceIn(0, 65535)); Sensors.changed() }, { dlg = null })
    }
}

/** A dialog for one calibration point: the millivolts read and the value to show. */
@Composable
private fun CalibrateDialog(inMv: Double, out: Double, unit: String, onOk: (Double, Double) -> Unit, onDismiss: () -> Unit) {
    var a by remember { mutableStateOf(fmt(inMv)) }
    var b by remember { mutableStateOf(fmt(out)) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Calibration point") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Measure the sensor in this state (the sensor's page shows the millivolts) and say what it should read.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(a, { a = it }, singleLine = true, label = { Text("Reading") }, suffix = { Text("mV") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(b, { b = it }, singleLine = true, label = { Text("Shown as") }, suffix = { Text(unit) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }
        },
        confirmButton = { TextButton(onClick = { val x = a.replace(',', '.').toDoubleOrNull(); val y = b.replace(',', '.').toDoubleOrNull(); if (x != null && y != null) { onOk(x, y); onDismiss() } }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** A chip the catalogue does not have: the steps and the bits, as a form. */
@Composable
private fun CustomSensorDialog(setup: JSONObject, src: JSONObject?, onDismiss: () -> Unit) {
    val old = src?.getJSONObject("input")
    val f = old?.optJSONObject("field")
    val kinds = Sensors.kindKeys()
    var name by remember { mutableStateOf(src?.optString("name") ?: "My sensor") }
    var kind by remember { mutableStateOf(src?.optString("kind") ?: "custom") }
    var addr by remember { mutableStateOf(old?.optInt("addr")?.toString(16) ?: "40") }
    var init by remember { mutableStateOf(old?.optJSONArray("init")?.let { a -> (0 until a.length()).joinToString("\n") { a.getString(it) } } ?: "") }
    var trigger by remember { mutableStateOf(old?.optString("trigger") ?: "") }
    var wait by remember { mutableStateOf((old?.optInt("wait_ms") ?: 0).toString()) }
    var ptr by remember { mutableStateOf(old?.optString("ptr") ?: "00") }
    var len by remember { mutableStateOf((old?.optInt("read_len") ?: 2).toString()) }
    var crc by remember { mutableStateOf(old?.optBoolean("crc") ?: false) }
    var bitOff by remember { mutableStateOf((f?.optInt("bit_off") ?: 0).toString()) }
    var bits by remember { mutableStateOf((f?.optInt("bits") ?: 16).toString()) }
    var signed by remember { mutableStateOf(f?.optBoolean("signed") ?: false) }
    var little by remember { mutableStateOf(f?.optBoolean("little") ?: false) }
    var mul by remember { mutableStateOf((f?.optInt("mul") ?: 1).toString()) }
    var div by remember { mutableStateOf((f?.optInt("div") ?: 1).toString()) }
    var add by remember { mutableStateOf((f?.optInt("add") ?: 0).toString()) }
    var kindPick by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val max = Sensors.catalog.value?.optJSONObject("custom_i2c")?.optInt("max", 2) ?: 2
    /** One labelled text field of the form, with help text. */
    @Composable fun field(label: String, v: String, set: (String) -> Unit, help: String? = null, number: Boolean = false) {
        OutlinedTextField(v, set, Modifier.fillMaxWidth(), label = { Text(label) }, supportingText = help?.let { { Text(it) } }, singleLine = number,
            keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default)
    }
    FullPage("Your own I²C sensor", onDismiss) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Most small I²C chips work the same way: send a few bytes to start a measurement, wait, ask for a register and read some bytes. The data sheet lists these. The result is in the unit of the kind: 0.01 °C for temperature (2500 is 25.00 °C), 0.01 % for humidity, whole numbers for the rest.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    name = "Temperature"; kind = "temperature"; addr = "44"; init = ""; trigger = "24 00"; wait = "20"; ptr = ""; len = "6"; crc = true
                    bitOff = "0"; bits = "16"; signed = false; little = false; mul = "17500"; div = "65535"; add = "-4500"
                }) { Text("Fill in an example (SHT31 temperature)") }
                field("Name", name, { name = it.take(30) })
                OutlinedButton(onClick = { kindPick = true }) { Text("Measures: $kind") }
                field("I²C address (hex)", addr, { addr = it.take(2) }, "Two hex digits from the data sheet, like 44 or 76.")
                field("Set-up commands", init, { init = it }, "One per line, hex, like 2D 08. Sent every time before measuring. Up to 4 bytes each.")
                field("Start measurement (hex)", trigger, { trigger = it }, "Bytes that make the chip measure, like 24 00. Empty if it measures by itself.")
                field("Wait (ms)", wait, { wait = it }, "How long the measurement takes. Up to 10 000.", number = true)
                field("Register to read (hex)", ptr, { ptr = it }, "Written before reading, like 05. Empty: read straight away.")
                field("Bytes to read", len, { len = it }, "1 to 16. A chip with check bytes sends 3 bytes for every 2 of data.", number = true)
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(crc, { crc = it }); Text("Check byte after every two bytes (Sensirion CRC-8)") }
                Text("Which bits are the number", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(bitOff, { bitOff = it }, Modifier.weight(1f), label = { Text("Starts at bit") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(bits, { bits = it }, Modifier.weight(1f), label = { Text("Length (1-32)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(signed, { signed = it }); Text("Can be negative") }
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(little, { little = it }); Text("Least significant byte first (whole bytes)") }
                Text("value = raw × a ÷ b + c", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(mul, { mul = it }, Modifier.weight(1f), label = { Text("a") }, singleLine = true)
                    OutlinedTextField(div, { div = it }, Modifier.weight(1f), label = { Text("b") }, singleLine = true)
                    OutlinedTextField(add, { add = it }, Modifier.weight(1f), label = { Text("c") }, singleLine = true)
                }
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onDismiss, Modifier.weight(1f).height(48.dp)) { Text("Cancel") }
            Button(onClick = {
                val a = addr.trim().toIntOrNull(16)
                val arr = setup.getJSONArray("sources")
                when {
                    a == null || a !in 1..119 -> error = "The address is two hex digits, 01 to 77."
                    src == null && arr.objs().count { it.getJSONObject("input").getString("type") == "i2c_custom" } >= max -> error = "At most $max of your own I²C chips."
                    src == null && arr.length() >= 8 -> error = "A sensor can have at most 8 inputs and outputs."
                    else -> {
                        val input = JSONObject().put("type", "i2c_custom").put("addr", a)
                            .put("init", JSONArray(init.split('\n', ';').map { it.trim() }.filter { it.isNotEmpty() }))
                            .put("trigger", trigger.trim()).put("wait_ms", wait.toIntOrNull() ?: 0).put("ptr", ptr.trim()).put("read_len", len.toIntOrNull() ?: 0).put("crc", crc)
                            .put("field", JSONObject().put("bit_off", bitOff.toIntOrNull() ?: 0).put("bits", bits.toIntOrNull() ?: 0).put("signed", signed).put("little", little)
                                .put("mul", mul.toIntOrNull() ?: 1).put("div", div.toIntOrNull() ?: 1).put("add", add.toIntOrNull() ?: 0))
                        if (src != null) { src.put("input", input).put("name", name).put("kind", kind) }
                        else arr.put(JSONObject().put("chan", nextChan(setup)).put("kind", kind).put("name", name).put("input", input))
                        Sensors.changed(); onDismiss()
                    }
                }
            }, Modifier.weight(1f).height(48.dp)) { Text(if (src == null) "Add" else "Save") }
        }
    }
    if (kindPick) PickDialog("Measures", kinds.map { it to it }, kind, { kind = it }, { kindPick = false })
}

/** Change one number with big buttons, quick values and (for a threshold) the level where it clears again. */
@Composable
private fun ThresholdSheet(title: String, value: Double, unit: String, clear: Double, clearAbove: Boolean, onOk: (Double, Double) -> Unit, onDismiss: () -> Unit) {
    val step = if (unit == "°C") 0.5 else 1.0
    var v by remember { mutableStateOf(value) }
    val gap = kotlin.math.abs(clear - value).takeIf { it > 0 } ?: 2.0
    var auto by remember { mutableStateOf(clear != value) }
    /** Rounds to the step size. */
    fun snap(x: Double) = Math.round(x / step) * step
    BareSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { v = snap(v - step) }, Modifier.width(64.dp).height(56.dp)) { Text("−", fontSize = 24.sp) }
                Text(fmt(v) + if (unit.isNotBlank()) " $unit" else "", Modifier.weight(1f), textAlign = TextAlign.Center, fontSize = 34.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                OutlinedButton(onClick = { v = snap(v + step) }, Modifier.width(64.dp).height(56.dp)) { Text("+", fontSize = 24.sp) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (d in listOf(-5.0, -2.0, 0.0, 2.0, 5.0)) { val q = Math.round(value) + d; FilterChip(selected = v == q, onClick = { v = q }, label = { Text(fmt(q)) }) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Clear ${fmt(gap)} ${unit} ${if (clearAbove) "above" else "below"}".replace("  ", " "), fontWeight = FontWeight.SemiBold)
                    Text("So it does not send again and again", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(auto, { auto = it })
            }
            Button(onClick = { onOk(v, if (auto) v + (if (clearAbove) gap else -gap) else v); onDismiss() }, Modifier.fillMaxWidth().height(52.dp)) { Text("Set threshold") }
        }
    }
}

/**
 * The page of one rule: its name and on switch, its trigger and what it compares, and what it then does. Trigger
 * values are picked in dialogs.
 */
@Composable
fun SensorRuleScreen(index: Int, onBack: () -> Unit) {
    Sensors.rev.collectAsState().value
    val d = Sensors.design ?: return
    val setup = d.setup
    val rules = setup.getJSONArray("rules")
    if (index >= rules.length()) { onBack(); return }
    val r = rules.getJSONObject(index)
    val w = r.getJSONObject("when")
    var dialog by remember { mutableStateOf<String?>(null) }
    var actionIdx by remember { mutableStateOf(0) }
    val readableSrc = readable(setup).map { it.getInt("chan").toString() to tr(it.optString("name")) }
    /** Applies a change and marks the design changed. */
    fun set(f: () -> Unit) { f(); Sensors.changed() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text((setup.optString("name").ifBlank { "Sensor" }) + " · rule ${index + 1} of ${rules.length()} · " + (if (d.compiled?.optBoolean("ok") == true) "fits on the sensor" else "being checked"),
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedTextField(r.optString("name"), { r.put("name", it.take(30)); Sensors.changed() }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text("Rule name") }, singleLine = true)
        // Mockup: rows and choice rows (channel, comparison, threshold sheet, back to normal, what happens), not chips.
        Group { ListRow("Rule is on", sub = "A rule that is off is not sent to the sensor.", trailing = Trailing.Toggle(r.optBoolean("on", true)) { set { r.put("on", it) } }) }
        GroupTitle("When")
        Group {
            val type = w.getString("type")
            ListRow("Trigger", trailing = Trailing.Value(tr(when (type) { "every" -> "A set time"; "compare" -> "A value"; "change" -> "A change"; else -> "A pin" })), onClick = { dialog = "trigger" })
            RowDivider()
            when (type) {
                "every" -> ListRow("Every", trailing = Trailing.Value("${w.getInt("secs") / 60} " + tr("minutes")), onClick = { dialog = "secs" })
                "compare" -> {
                    val unit = unitOf(setup, w.getInt("chan"))
                    ListRow("Which value", trailing = Trailing.Value(tr(srcName(setup, w.getInt("chan")))), onClick = { dialog = "src" })
                    RowDivider()
                    ListRow("Compare", trailing = Trailing.Value(tr(OPS.first { it.first == w.getString("op") }.second)), onClick = { dialog = "op" })
                    RowDivider()
                    ListRow("Threshold", trailing = Trailing.Value((fmt(w.getDouble("value")) + " " + unit).trim()), onClick = { dialog = "value" })
                    RowDivider()
                    ListRow("Back to normal at", trailing = Trailing.Value((fmt(w.getDouble("clear")) + " " + unit).trim()), onClick = { dialog = "clear" })
                    RowDivider()
                    ListRow("For how many readings", trailing = Trailing.Value(w.optInt("count", 1).toString()), onClick = { dialog = "count" })
                }
                "change" -> {
                    ListRow("Which value", trailing = Trailing.Value(tr(srcName(setup, w.getInt("chan")))), onClick = { dialog = "src" })
                    RowDivider()
                    ListRow("Change by more than", trailing = Trailing.Value(fmt(w.getDouble("delta")) + " " + unitOf(setup, w.getInt("chan"))), onClick = { dialog = "delta" })
                }
                else -> {
                    ListRow("Which value", trailing = Trailing.Value(tr(srcName(setup, w.getInt("chan")))), onClick = { dialog = "src" })
                    RowDivider()
                    ListRow("The pin", trailing = Trailing.Value(tr(when (w.optString("to")) { "high" -> "reads 1 (door open)"; "low" -> "reads 0"; else -> "changes" })), onClick = { dialog = "edge" })
                }
            }
        }
        val acts = r.getJSONArray("then")
        GroupTitle("Then")
        Group {
            for (i in 0 until acts.length()) {
                val a = acts.getJSONObject(i)
                val (title, value, dlg) = when (a.getString("type")) {
                    "report" -> Triple("Send readings", "", null)
                    "alarm" -> Triple("Send alarm", "“" + a.optString("text") + "”", "text")
                    "set_out" -> Triple(srcName(setup, a.getInt("chan")), if (a.getBoolean("on")) tr("on") else tr("off"), "out")
                    else -> Triple("Wake every", "${a.optInt("secs")} s", "interval")
                }
                ListRow(title, sub = value, raw = false, trailing = Trailing.Custom {
                    TextButton(onClick = { set { val n = JSONArray(); for (j in 0 until acts.length()) if (j != i) n.put(acts.get(j)); r.put("then", n) } }) { Text("Remove", color = Palette.c.bad) }
                }, onClick = dlg?.let { d2 -> { actionIdx = i; dialog = d2 } })
                RowDivider()
            }
            ListRow("+ Add a step", trailing = Trailing.None, titleColor = Palette.c.accent, onClick = { dialog = "addaction" })
            if (acts.objs().any { it.getString("type") == "alarm" }) {
                RowDivider()
                ListRow("At most one alarm every", trailing = Trailing.Value(if (r.optInt("limit_min", 0) == 0) tr("no limit") else "${r.optInt("limit_min", 0)} " + tr("minutes")), onClick = { dialog = "limit" })
            }
        }
        Group { ListRow("Remove this rule", titleColor = Palette.c.bad, trailing = Trailing.None, onClick = { set { val n = JSONArray(); for (j in 0 until rules.length()) if (j != index) n.put(rules.get(j)); setup.put("rules", n) }; onBack() }) }
        androidx.compose.foundation.layout.Spacer(Modifier.height(24.dp))
    }
    when (dialog) {
        "trigger" -> PickDialog("When", listOf("every" to "A set time", "compare" to "A value", "edge" to "A pin"), w.getString("type"), { v ->
            val src = (if (v == "edge") readable(setup).firstOrNull { it.optString("kind") == "digital" } else readable(setup).firstOrNull())?.getInt("chan")
            set { r.put("when", when {
                v == "every" -> JSONObject("""{"type":"every","secs":900}""")
                src == null -> JSONObject("""{"type":"every","secs":900}""")
                v == "compare" -> JSONObject("""{"type":"compare","chan":$src,"op":"<","value":10,"clear":10,"count":1}""")
                v == "change" -> JSONObject("""{"type":"change","chan":$src,"delta":1}""")
                else -> JSONObject("""{"type":"edge","chan":$src,"to":"high"}""") }) }
        }, { dialog = null })
        "secs" -> NumberDialog("Every", (w.getInt("secs") / 60).toDouble(), "minutes", { set { w.put("secs", maxOf(1, it.toInt()) * 60) } }, { dialog = null })
        "src" -> PickDialog("Which value", readableSrc, w.getInt("chan").toString(), { set { w.put("chan", it.toInt()) } }, { dialog = null })
        "op" -> PickDialog("Compare", OPS, w.getString("op"), { set { w.put("op", it) } }, { dialog = null })
        "value" -> ThresholdSheet("Threshold", w.getDouble("value"), unitOf(setup, w.getInt("chan")), w.getDouble("clear"), w.getString("op").startsWith("<"),
            { nv, nc -> set { w.put("value", nv); w.put("clear", nc) } }, { dialog = null })
        "clear" -> NumberDialog("Back to normal at", w.getDouble("clear"), unitOf(setup, w.getInt("chan")), { set { w.put("clear", it) } }, { dialog = null })
        "count" -> NumberDialog("For how many readings", w.optInt("count", 1).toDouble(), "readings", { set { w.put("count", maxOf(1, it.toInt())) } }, { dialog = null })
        "delta" -> NumberDialog("Change by more than", w.getDouble("delta"), unitOf(setup, w.getInt("chan")), { set { w.put("delta", kotlin.math.abs(it)) } }, { dialog = null })
        "edge" -> PickDialog("The pin", listOf("high" to "reads 1 (door open)", "low" to "reads 0", "any" to "changes"), w.optString("to"), { set { w.put("to", it) } }, { dialog = null })
        "limit" -> NumberDialog("At most one alarm every", r.optInt("limit_min", 0).toDouble(), "minutes (0 = no limit)", { set { r.put("limit_min", maxOf(0, it.toInt())) } }, { dialog = null })
        "text" -> TextDialog("Alarm message", r.getJSONArray("then").getJSONObject(actionIdx).optString("text"), { set { r.getJSONArray("then").getJSONObject(actionIdx).put("text", it) } }, { dialog = null })
        "interval" -> NumberDialog("Wake every", r.getJSONArray("then").getJSONObject(actionIdx).optInt("secs", 60).toDouble(), "seconds", { set { r.getJSONArray("then").getJSONObject(actionIdx).put("secs", maxOf(30, it.toInt())) } }, { dialog = null })
        "out" -> PickDialog("Set output", outputs(setup).flatMap { listOf("${it.getInt("chan")}:1" to "${it.optString("name")} on", "${it.getInt("chan")}:0" to "${it.optString("name")} off") }, null, { v ->
            set { val a = r.getJSONArray("then").getJSONObject(actionIdx); a.put("chan", v.substringBefore(':').toInt()); a.put("on", v.endsWith(":1")) } }, { dialog = null })
        "addaction" -> PickDialog("Add a step", buildList {
            add("report" to "Send readings"); add("alarm" to "Send an alarm") }, null, { v ->
            set { r.getJSONArray("then").put(when (v) {
                "report" -> JSONObject("""{"type":"report"}""")
                "alarm" -> JSONObject("""{"type":"alarm","text":"Alarm"}""")
                "set_out" -> JSONObject("""{"type":"set_out","chan":${outputs(setup)[0].getInt("chan")},"on":true}""")
                else -> JSONObject("""{"type":"interval","secs":60}""") }) } }, { dialog = null })
    }
}

/** A labelled bar that turns amber above 90 percent. */
@Composable
private fun Meter(label: String, text: String, frac: Float) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row { Text(label, Modifier.weight(1f)); Text(text) }
        LinearProgressIndicator(progress = { frac.coerceIn(0f, 1f) }, Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(99.dp)),
            color = if (frac > .9f) Amber else MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    }
}

/**
 * Test and send: pretend the sensor sees something, check that it fits, and see how the sending goes.
 * It is step 3 of the designer and also a page of its own.
 */
@Composable
private fun TestAndSendBody(d: SensorDesign, result: String, @Suppress("UNUSED_PARAMETER") rev: Int) {
    val sent by Sensors.status.collectAsState()
    val k = d.compiled
    SCard {
        Text("Pretend the sensor sees", fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((key, label) in listOf("cold_night" to "A cold night", "door" to "Door opens", "silent" to "Sensor stops"))
                FilterChip(selected = d.scenario == key, onClick = { d.scenario = key; Sensors.changed() }, label = { Text(label) })
        }
        val sim = d.sim
        if (sim != null) {
            val setup = d.setup
            val chan = setup.getJSONArray("rules").objs().firstOrNull { it.getJSONObject("when").has("chan") }?.getJSONObject("when")?.getInt("chan")
                ?: readable(setup).firstOrNull()?.getInt("chan")
            val times = sim.getJSONArray("times"); val series = sim.getJSONObject("series").optJSONArray(chan.toString())
            val pts = (0 until times.length()).map { times.getDouble(it) to (if (series == null || series.isNull(it)) null else series.getDouble(it)) }
            val events = sim.getJSONArray("events").objs()
            val lines = setup.getJSONArray("rules").objs().map { it.getJSONObject("when") }.filter { it.getString("type") == "compare" && it.getInt("chan") == chan }.map { it.getDouble("value") }
            val marks = events.filter { it.getString("type") == "alarm" }.map { it.getDouble("t") to it.getBoolean("raised") }
            val bands = mutableListOf<Pair<Double, Double>>(); var on: Double? = null
            for (e in events) if (e.getString("type") == "output") { if (e.getBoolean("on")) on = e.getDouble("t") else if (on != null) { bands.add(on to e.getDouble("t")); on = null } }
            if (on != null) bands.add(on to 86400.0)
            LineChart(pts, from = 0.0, to = 86400.0, lines = lines, lineLabels = lines.map { tr("Limit {0}", fmt(it)) }, marks = marks, bands = bands)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (h in listOf("00:00", "12:00", "24:00")) RawText(h, style = Type.rowSub, color = Palette.c.textSub)
            }
            Text(if (marks.isEmpty()) "Green line: the reading. Dashed line: your limit." else "Green line: the reading. Dashed line: your limit. Upright lines: an alarm starts or ends.", style = MaterialTheme.typography.bodySmall)
            val s = sim.getJSONObject("summary")
            Text(tr("{0} · {1}. This is what the sensor will do.", plural(s.getInt("alarms"), "alarm"), plural(s.getInt("reports"), "report")), style = MaterialTheme.typography.bodySmall)
        } else Text(if (k != null && !k.optBoolean("ok")) "" else "Working …", style = MaterialTheme.typography.bodySmall)
    }
    SCard {
        if (k != null && k.optBoolean("ok")) {
            Text("Fits on the sensor", fontWeight = FontWeight.SemiBold)
            Meter("Rules", "${k.getInt("rules")} of ${k.getInt("rule_limit")}", k.getInt("rules").toFloat() / maxOf(1, k.getInt("rule_limit")))
            Meter("Inputs", "${k.getInt("sources")} of ${k.getInt("source_limit")}", k.getInt("sources").toFloat() / maxOf(1, k.getInt("source_limit")))
            if (SettingsView.advanced) {
                Meter("Setup size", "${k.getInt("size")} of ${k.getInt("limit")} bytes", k.getInt("size").toFloat() / maxOf(1, k.getInt("limit")))
                Row { Text("Radio time", Modifier.weight(1f)); Text(tr("≈ {0} s per day", k.getDouble("airtime_s_per_day"))) }
            }
            val w = k.optJSONArray("warnings")
            if (w != null) for (i in 0 until w.length()) Text("! " + w.getString(i), color = Amber, style = MaterialTheme.typography.bodySmall)
        } else Text(k?.optString("error") ?: "Checking …", color = MaterialTheme.colorScheme.error)
    }
    val prog by Sensors.progress.collectAsState()
    val who = d.setup.optString("name").ifBlank { "the sensor" }
    val usb = wantsUsb(d, dk.maarse.app.SensorUsbClaim.candidates(LocalContext.current))
    SCard {
        Text("How to send", fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = usb, onClick = { d.viaUsb = true }, label = { Text("Over USB") })
            FilterChip(selected = !usb, onClick = { d.viaUsb = false }, label = { Text("Over radio") }, enabled = d.node != null)
        }
        Text(if (usb) "Takes effect at once. The first time, the sensor takes you as its owner." else "Waits at a post office. The sensor fetches it after its next wake-up.", style = MaterialTheme.typography.bodySmall)
    }
    if (!usb && (prog != null || sent != null || result.isNotBlank())) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.primaryContainer).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Sending over radio", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer)
        Text(sent ?: "Waiting at a post office. $who fetches it after its next reading, within ${d.setup.optInt("interval_s", 900) / 60} minutes.", color = MaterialTheme.colorScheme.onPrimaryContainer)
        prog?.let { (n, tot) ->
            LinearProgressIndicator(progress = { if (tot == 0) 0f else n.toFloat() / tot }, Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(99.dp)))
            Text(tr("{0} of {1} packets sent", n, tot), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        if (prog == null && result.isNotBlank()) Text(result, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
    var saved by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { Sensors.saveSetup(); saved = true }, Modifier.fillMaxWidth().height(48.dp), enabled = d.node != null) { Text(if (saved) "Saved on this host" else "Save on this host") }
    Text("First setup of a new board is done over USB, from this phone or a computer. Changes can be sent from here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Test and send as a page of its own (the designer shows the same as its third step). */
@Composable
fun SensorSendScreen() {
    val rev = Sensors.rev.collectAsState().value
    val d = Sensors.design ?: return
    var result by remember { mutableStateOf("") }
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val sending by Sensors.sending.collectAsState()
    val k = d.compiled
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TestAndSendBody(d, result, rev)
        SendStatusLine(result)
        Button(onClick = { sendNow(d, ctx, scope, { result = it }) }, Modifier.fillMaxWidth().height(52.dp), enabled = k?.optBoolean("ok") == true && !sending) { Text(d.setup.optString("name").let { if (it.isBlank()) tr("Send to the sensor") else tr("Send to {0}", it) }) }
        androidx.compose.foundation.layout.Spacer(Modifier.height(24.dp))
    }
}
