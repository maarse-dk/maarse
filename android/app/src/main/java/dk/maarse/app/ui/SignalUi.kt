package dk.maarse.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.maarse.app.tr
import androidx.compose.material3.Text as RawText

/*
 * Signal values of a radio, the same on the Radio page (your own radio) and on a repeater's page (docs/design/repeater-admin.md):
 * the estimated noise floor as a big value with a plain word, the last packet's RSSI and SNR, and how old the values are.
 * The same words and thresholds as the PC client (signalCard in maarse-client/index.html).
 */

/** The plain word for a noise floor in dBm: below -110 quiet, below -100 some noise, otherwise noisy. */
fun noiseWord(dbm: Int): Pair<String, Dot> = when {
    dbm < -110 -> "Quiet" to Dot.OK
    dbm < -100 -> "Some noise" to Dot.WARN
    else -> "Noisy" to Dot.BAD
}

/**
 * The signal card. [noise] null means the radio has not estimated one yet (it needs received packets). [at] is when the
 * values were reported (0 = never). [history] is the noise floor over time where history is kept (own radio only).
 * [onRefresh] asks again; null when the page has its own way to ask (a repeater: the hero's Ask for status).
 */
@Composable
fun SignalCard(noise: Int?, rssi: Int?, snr: Int?, at: Long, history: List<Pair<Long, Int>> = emptyList(), onRefresh: (() -> Unit)? = null, refreshText: String = "Measure again") {
    val p = Palette.c
    GroupTitle("Signal")
    Card2 {
        Text("Noise floor (estimated)", style = Type.rowSub, color = p.textSub)
        if (noise == null) {
            RawText(tr("No packets yet"), style = Type.rowTitle.copy(fontSize = 22.sp), color = p.text)
            Text("The noise floor is estimated from received packets. It shows up once the radio has heard one.", style = Type.rowSub, color = p.textSub)
        } else {
            val (word, dot) = noiseWord(noise)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RawText("$noise dBm", style = Type.bigValue.copy(fontSize = 32.sp, lineHeight = 38.sp), color = p.text)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusDot(dot); RawText(tr(word), style = Type.rowTitle, color = p.text)
                }
            }
        }
        if (rssi != null || snr != null) RawText(tr("Last packet received: {0}", listOfNotNull(rssi?.let { "$it dBm" }, snr?.let { "SNR ${if (it > 0) "+" else ""}$it dB" }).joinToString(" · ")),
            style = Type.rowSub, color = p.text)
        RawText(if (at > 0) tr("Measured {0}", heardAgo(at)) else tr("Not measured yet"), style = Type.rowSub, color = p.textSub)
        val since = System.currentTimeMillis() - 24 * 3600_000L
        val pts = history.filter { it.first >= since }
        if (pts.size >= 2) {
            Text("Noise floor, last 24 h", style = Type.rowSub, color = p.textSub)
            NoiseSparkline(pts)
        }
        if (onRefresh != null) SecondaryButton(tr(refreshText), onRefresh)
    }
    Spacer(Modifier.height(8.dp))
    WhyCard("The radio estimates the noise floor from the packets it receives: the background it hears between them. With no packets yet there is no estimate. " +
        "Below -110 dBm is quiet, -110 to -100 dBm some noise, above -100 dBm noisy; noise makes weak signals harder to hear. " +
        "RSSI is how strong the last packet was, SNR how far it stood above the noise.", title = "What is the noise floor?")
}

/** A small line of the noise floor over time (no axes: the big value above says the number). */
@Composable
private fun NoiseSparkline(pts: List<Pair<Long, Int>>) {
    val col = Palette.c.accent
    val t0 = pts.first().first; val t1 = pts.last().first.coerceAtLeast(t0 + 1)
    val lo = pts.minOf { it.second } - 2; val hi = pts.maxOf { it.second } + 2
    Canvas(Modifier.fillMaxWidth().height(48.dp).padding(vertical = 4.dp)) {
        val path = Path()
        pts.forEachIndexed { i, (t, v) ->
            val o = Offset((t - t0).toFloat() / (t1 - t0) * size.width, (1f - (v - lo).toFloat() / (hi - lo)) * size.height)
            if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
        }
        drawPath(path, col, style = Stroke(2.dp.toPx()))
    }
}

