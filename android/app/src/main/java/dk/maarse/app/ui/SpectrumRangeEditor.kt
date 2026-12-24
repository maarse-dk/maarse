package dk.maarse.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dk.maarse.app.Node
import dk.maarse.app.SpectrumRange
import dk.maarse.app.tr
import kotlin.math.roundToLong

/** The frequency range with the radio's limits from the store. [who]: "" = the radio of this phone, else a node. */
@Composable
fun SpectrumRangeEditor(who: String, enabled: Boolean) {
    val limits by SpectrumRange.limits.collectAsState()
    val range by SpectrumRange.range.collectAsState()
    val conn by Node.conn.collectAsState()
    val lim = limits[who]
    // The radio of this phone may be another one after a new connection; a node is only asked once (it costs airtime).
    LaunchedEffect(conn, who) { if (who.isEmpty() || SpectrumRange.limits.value[who] == null) SpectrumRange.ask(who) }
    GroupTitle("Frequencies")
    if (lim == null) {
        PageNote("The normal band, 863–870 MHz. You can choose other frequencies when the radio has told what it can scan.")
        if (who.isNotEmpty()) SecondaryButton("Ask the radio again", { SpectrumRange.ask(who) }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        return
    }
    SpectrumRangeControls(lim, range, enabled) { SpectrumRange.choose(it) }
}

/**
 * Ready-made ranges, one slider with a lower and an upper handle, two exact number fields and, in plain words, what
 * the choice means. [onChange] is called when a choice is finished (not for every move of a handle).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SpectrumRangeControls(lim: SpectrumRange.Limits, range: SpectrumRange.Range?, enabled: Boolean, onChange: (SpectrumRange.Range?) -> Unit) {
    val set = range?.let { SpectrumRange.clamp(lim, it.lo, it.hi) } ?: SpectrumRange.clamp(lim, SpectrumRange.DEFAULT_RANGE.lo, SpectrumRange.DEFAULT_RANGE.hi)
    // What the handles show while a finger moves them.
    var drag by remember(set, lim) { mutableStateOf(set) }
    val presets = listOf(
        "Normal (863–870 MHz)" to null,
        "863–928 MHz" to SpectrumRange.Range(863_000, 928_000),
        "430–440 MHz" to SpectrumRange.Range(430_000, 440_000),
        "Everything the radio can" to SpectrumRange.Range(lim.min, lim.max),
    )
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            presets.forEach { (label, r) ->
                FilterChip(selected = range == r, onClick = { onChange(r) }, enabled = enabled, label = { Text(tr(label)) }, modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 120.dp))
            }
        }
        val sliderName = tr("Frequency range, two handles")
        RangeSlider(
            value = drag.lo.toFloat()..drag.hi.toFloat(),
            valueRange = lim.min.toFloat()..lim.max.toFloat(),
            enabled = enabled,
            onValueChange = { v ->
                // Whole steps of 100 kHz; a handle stops at the other one.
                val lo = (v.start / 100f).roundToLong() * 100
                val hi = (v.endInclusive / 100f).roundToLong() * 100
                drag = SpectrumRange.clamp(lim, lo, hi, movedHi = lo == drag.lo)
            },
            onValueChangeFinished = { onChange(drag) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = sliderName },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MhzField(tr("From, MHz"), drag.lo, enabled, Modifier.weight(1f)) { onChange(SpectrumRange.clamp(lim, it, set.hi)) }
            MhzField(tr("To, MHz"), drag.hi, enabled, Modifier.weight(1f)) { onChange(SpectrumRange.clamp(lim, set.lo, it, movedHi = true)) }
        }
    }
    val band = SpectrumRange.band(lim, if (drag == set) range else drag)
    val ms = SpectrumRange.estimateMs(lim, band)
    val time = if (ms < 1000) tr("less than a second") else tr("about {0} s", (ms + 500) / 1000)
    val wide = if (band.stepKhz > 500) " " + tr("Each value is the strongest of several readings, so short signals can be missed.") else ""
    PageNote(tr("One sweep of {0}–{1} MHz takes {2}. One value every {3} kHz.", SpectrumRange.mhz(drag.lo), SpectrumRange.mhz(drag.hi), time, band.stepKhz) + wide)
    if (SpectrumRange.outside(lim, band)) Text(
        tr("Outside {0}–{1} MHz the radio and its antenna are not made for the frequency: signals read much weaker than they are, and the numbers can only be compared with each other.", SpectrumRange.mhz(lim.designLo), SpectrumRange.mhz(lim.designHi)),
        Modifier.padding(horizontal = 32.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
    )
    PageNote(tr("This radio can scan {0}–{1} MHz. It only listens while it scans.", SpectrumRange.mhz(lim.min), SpectrumRange.mhz(lim.max)))
}

/** An exact frequency; taken over on Done or when the field is left. */
@Composable
private fun MhzField(label: String, khz: Long, enabled: Boolean, modifier: Modifier, onDone: (Long) -> Unit) {
    var text by remember(khz) { mutableStateOf(SpectrumRange.mhz(khz)) }
    var focused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    /** Takes over the typed frequency when it can be read and differs, then shows the value in use. */
    fun take() {
        val v = SpectrumRange.parseMhz(text)
        if (v != null && v != khz) onDone(v)
        text = SpectrumRange.mhz(khz)
    }
    OutlinedTextField(
        text, { text = it }, modifier.onFocusChanged { if (focused && !it.isFocused) take(); focused = it.isFocused },
        enabled = enabled, singleLine = true, label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
    )
}
