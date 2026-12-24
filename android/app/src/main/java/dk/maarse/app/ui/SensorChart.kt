package dk.maarse.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text as RawText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import dk.maarse.app.I18n
import dk.maarse.app.tr
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The history graph of one reading, built like the PC client's: values on the left, time along the bottom,
 * the highest and lowest point marked, and a read-out of the point under the finger. One finger reads
 * (a vertical drag still scrolls the page), two fingers zoom and move along the time axis.
 *
 * `points` are (seconds since 1970, value); `from`/`to` are the whole period; `fmt` writes a value with its unit.
 */
@Composable
internal fun SensorHistoryChart(
    points: List<Pair<Double, Double?>>, from: Double, to: Double, unit: String,
    lines: List<Double> = emptyList(), lineLabels: List<String> = emptyList(),
    hint: Boolean = true,
    fmt: (Double) -> String,
) {
    val pal = Palette.c
    var zoom by remember(from, to) { mutableStateOf<Pair<Double, Double>?>(null) }
    var at by remember(from, to) { mutableIntStateOf(-1) }
    val lo0 = zoom?.first ?: from
    val hi0 = zoom?.second ?: to
    val pts = points.filter { it.second != null && it.first in lo0..hi0 }.map { it.first to it.second!! }
    val line = Color(Category.SENSORS.color).let { if (pal.dark) pal.ok else it }
    val idx = if (pts.isEmpty()) -1 else (if (at in pts.indices) at else pts.lastIndex)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // The read-out: the value under the finger, when it was, and the step since the one before.
        if (idx >= 0) {
            val p = pts[idx]
            val step = if (idx > 0) p.second - pts[idx - 1].second else null
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (at >= 0) RawText(fmt(p.second) + (if (unit.isNotBlank()) " $unit" else ""), style = Type.rowTitle.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = pal.text)
                RawText((if (at >= 0) "· " else "") + whenText(p.first, hi0 - lo0) + (if (step != null && at >= 0) " · " + (if (step > 0) "+" else if (step == 0.0) "±" else "") + fmt(step) + (if (unit.isNotBlank()) " $unit" else "") + " " + tr("since the one before") else ""),
                    style = Type.rowSub, color = pal.textSub)
            }
        }
        Canvas(Modifier.fillMaxWidth().height(240.dp).clip(Radius.field).background(pal.surface2).pointerInput(pts, lo0, hi0) {
            val pl = 46.dp.toPx(); val pr = 12.dp.toPx()
            /** The time under a horizontal position of the chart. */
            fun timeAt(x: Float) = lo0 + (x - pl) / maxOf(1f, size.width - pl - pr) * (hi0 - lo0)
            /** The index of the reading closest in time to a horizontal position. */
            fun nearest(x: Float): Int {
                val v = timeAt(x); var best = 0
                for (i in 1 until pts.size) if (kotlin.math.abs(pts[i].first - v) < kotlin.math.abs(pts[best].first - v)) best = i
                return best
            }
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (pts.isNotEmpty()) at = nearest(down.position.x)
                var a = lo0; var b = hi0
                // A drag that runs along the chart belongs to the chart (the page must not scroll under the scrubbing finger); a vertical one still scrolls the page.
                var claimed = false
                do {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.size >= 2) {
                        // Two fingers: zoom around the middle of them, and move with them.
                        val z = event.calculateZoom(); val pan = event.calculatePan(); val c = event.calculateCentroid()
                        val plotW = maxOf(1f, size.width - pl - pr)
                        val span = b - a
                        val newSpan = (span / z).coerceIn(120.0, to - from)
                        val fx = ((c.x - pl) / plotW).coerceIn(0f, 1f)
                        var na = a + fx * span - fx * newSpan - pan.x / plotW * newSpan
                        na = na.coerceIn(from, to - newSpan)
                        a = na; b = na + newSpan
                        zoom = if (b - a >= (to - from) - 1) null else a to b
                        event.changes.forEach { it.consume() }
                    } else if (pressed.size == 1 && pts.isNotEmpty()) {
                        at = nearest(pressed[0].position.x)
                        val d = pressed[0].position - down.position
                        if (!claimed && kotlin.math.abs(d.x) > viewConfiguration.touchSlop && kotlin.math.abs(d.x) > kotlin.math.abs(d.y)) claimed = true
                        if (claimed) pressed[0].consume()
                    }
                } while (event.changes.any { it.pressed })
            }
        }) {
            val pl = 46.dp.toPx(); val pr = 12.dp.toPx(); val pt = 10.dp.toPx(); val pb = 24.dp.toPx()
            val w = size.width; val h = size.height
            val grid = pal.textSub.copy(alpha = .22f)
            val label = android.graphics.Paint().apply { isAntiAlias = true; color = pal.textSub.toArgb(); textSize = 11.sp.toPx() }
            if (pts.isEmpty()) {
                label.textAlign = android.graphics.Paint.Align.CENTER
                drawContext.canvas.nativeCanvas.drawText(tr("No readings in this period"), w / 2, h / 2, label)
                return@Canvas
            }
            var mn = pts.minOf { it.second }; var mx = pts.maxOf { it.second }
            val dataMin = mn; val dataMax = mx
            for (l in lines) { if (l < mn) mn = l; if (l > mx) mx = l }
            val pad = if (mx - mn < 1e-9) maxOf(kotlin.math.abs(mx) * .02, .5) else (mx - mn) * .12
            val lo = mn - pad; val hi = mx + pad
            /** Horizontal position of a time. */
            fun x(t: Double) = (pl + (t - lo0) / maxOf(1.0, hi0 - lo0) * (w - pl - pr)).toFloat()
            /** Vertical position of a value. */
            fun y(v: Double) = (pt + (1 - (v - lo) / (hi - lo)) * (h - pt - pb)).toFloat()

            // Values on the left.
            label.textAlign = android.graphics.Paint.Align.RIGHT
            for (v in valueTicks(lo, hi, 5)) {
                drawLine(grid, Offset(pl, y(v)), Offset(w - pr, y(v)), 1f)
                drawContext.canvas.nativeCanvas.drawText(tickText(v), pl - 6.dp.toPx(), y(v) + 4.dp.toPx(), label)
            }
            // Time along the bottom.
            label.textAlign = android.graphics.Paint.Align.CENTER
            val ticks = timeTicks(lo0, hi0, maxOf(2, ((w - pl - pr) / 50.dp.toPx()).toInt()))
            val edge = label.measureText("00:00") / 2
            for ((t, text) in ticks) {
                val tx = x(t)
                drawLine(grid, Offset(tx, h - pb), Offset(tx, h - pb + 4.dp.toPx()), 1f)
                drawContext.canvas.nativeCanvas.drawText(text, tx.coerceIn(pl - edge + 6, w - pr + edge - 6), h - 6.dp.toPx(), label)
            }
            drawLine(pal.textSub.copy(alpha = .5f), Offset(pl, h - pb), Offset(w - pr, h - pb), 1.5f)

            // Alarm limits.
            val amber = pal.warn
            lines.forEachIndexed { i, l ->
                drawLine(amber, Offset(pl, y(l)), Offset(w - pr, y(l)), 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f)))
                val text = lineLabels.getOrNull(i) ?: return@forEachIndexed
                val p = android.graphics.Paint().apply { isAntiAlias = true; color = amber.toArgb(); textSize = 11.sp.toPx(); textAlign = android.graphics.Paint.Align.RIGHT }
                val ly = y(l); val ty = if (ly - p.textSize < pt) ly + p.textSize + 4f else ly - 6f
                drawContext.canvas.nativeCanvas.drawText(text, w - pr - 4f, ty, p)
            }

            // The line: a pause much longer than usual is a hole, not a straight stretch.
            val gaps = pts.zipWithNext { p, q -> q.first - p.first }.sorted()
            val hole = maxOf(600.0, (gaps.getOrElse(gaps.size / 2) { 0.0 }) * 3)
            val runs = mutableListOf(mutableListOf(pts[0]))
            for (i in 1 until pts.size) { if (pts[i].first - pts[i - 1].first > hole) runs.add(mutableListOf()); runs.last().add(pts[i]) }
            for (r in runs) if (r.size > 1) {
                val area = Path().apply {
                    moveTo(x(r.first().first), h - pb)
                    for ((t, v) in r) lineTo(x(t), y(v))
                    lineTo(x(r.last().first), h - pb); close()
                }
                drawPath(area, line.copy(alpha = .14f))
                val path = Path().apply { moveTo(x(r[0].first), y(r[0].second)); for (k in 1 until r.size) lineTo(x(r[k].first), y(r[k].second)) }
                drawPath(path, line, style = Stroke(width = 4f))
            }
            // Every reading is a dot while there is room for them; zooming in brings them back.
            val roomy = pts.size <= (w - pl - pr) / 6.dp.toPx()
            for (r in runs) if (roomy || r.size == 1) for ((t, v) in r) drawCircle(line, 3.dp.toPx(), Offset(x(t), y(v)))

            // The highest and lowest point, written next to it.
            if (dataMax != dataMin) {
                label.color = pal.text.toArgb()
                for ((p, up) in listOf(pts.maxByOrNull { it.second }!! to true, pts.minByOrNull { it.second }!! to false)) {
                    val tx = x(p.first).coerceIn(pl + 20.dp.toPx(), w - pr - 20.dp.toPx())
                    drawContext.canvas.nativeCanvas.drawText(fmt(p.second), tx, y(p.second) + if (up) -8.dp.toPx() else 16.dp.toPx(), label)
                }
            }
            // The cross hair of the point being read.
            if (idx >= 0) {
                val p = pts[idx]
                drawLine(pal.text.copy(alpha = .55f), Offset(x(p.first), pt), Offset(x(p.first), h - pb), 1.5f)
                drawCircle(pal.surface2, 6.dp.toPx(), Offset(x(p.first), y(p.second)))
                drawCircle(line, 4.5.dp.toPx(), Offset(x(p.first), y(p.second)))
            }
        }
        if (zoom != null) SecondaryButton(tr("Show the whole period"), { zoom = null; at = -1 })
        else if (hint) RawText(tr("Pinch with two fingers to zoom. Touch the graph to read a value."), style = Type.rowSub, color = pal.textSub, modifier = Modifier.padding(top = 2.dp))
    }
}

/** An axis value as text with up to three decimals and the language's decimal sign. */
private fun tickText(v: Double): String {
    val s = String.format(Locale.ROOT, "%.3f", v).trimEnd('0').trimEnd('.')
    val sym = java.text.DecimalFormatSymbols.getInstance(Locale.forLanguageTag(I18n.active)).decimalSeparator
    return if (sym == '.' || I18n.active == "en") s else s.replace('.', sym)
}

/** Round values for the left axis: about `n` of them, at 1, 2, 2.5 or 5 times a power of ten. */
private fun valueTicks(lo: Double, hi: Double, n: Int): List<Double> {
    val raw = (hi - lo) / n
    val mag = Math.pow(10.0, Math.floor(Math.log10(raw)))
    val step = listOf(1.0, 2.0, 2.5, 5.0, 10.0).map { it * mag }.first { it >= raw }
    val out = mutableListOf<Double>()
    var v = Math.ceil(lo / step) * step
    while (v <= hi + 1e-9) { out.add(Math.round(v / step * 1000.0) / 1000.0 * step); v += step }
    return out
}

private val STEPS = longArrayOf(60, 120, 300, 600, 900, 1800, 3600, 7200, 10800, 21600, 43200, 86400, 172800, 604800, 1209600, 2592000)

/** Times for the bottom axis: clock times inside a day or two, dates beyond. */
private fun timeTicks(from: Double, to: Double, want: Int): List<Pair<Double, String>> {
    val span = to - from
    val step = STEPS.firstOrNull { span / it <= want } ?: STEPS.last()
    val clock = SimpleDateFormat("HH:mm", Locale.getDefault())
    val day = SimpleDateFormat("d MMM", Locale.getDefault())
    val tz = TimeZone.getDefault()
    val shift = if (step >= 86400) tz.getOffset((from * 1000).toLong()) / 1000.0 else 0.0
    val out = mutableListOf<Pair<Double, String>>()
    var t = Math.ceil((from + shift) / step) * step - shift
    while (t <= to) {
        val d = Date((t * 1000).toLong())
        out.add(t to (if (step >= 86400) day.format(d) else if (span > 2 * 86400) day.format(d) + " " + clock.format(d) else clock.format(d)))
        t += step
    }
    return out
}

/** The time of a reading for the read-out: with the date when the period is long. */
private fun whenText(t: Double, span: Double): String {
    val d = Date((t * 1000).toLong())
    return SimpleDateFormat(if (span > 20 * 3600) "d MMM HH:mm" else "HH:mm:ss", Locale.getDefault()).format(d)
}
