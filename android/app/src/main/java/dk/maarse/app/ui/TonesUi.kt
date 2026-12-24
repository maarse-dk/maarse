package dk.maarse.app.ui

import androidx.compose.material3.Text as RawText
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.SettingsInputAntenna
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.Icons
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dk.maarse.app.ToneRules
import dk.maarse.app.Tones
import dk.maarse.app.tr
import java.util.Locale

/** Seconds with one decimal, with a decimal comma in Danish. */
private fun secs(ms: Int) = String.format(Locale.US, "%.1f", ms / 1000.0).let { if (dk.maarse.app.I18n.active == "da") it.replace('.', ',') else it }

/** How far the tune `key` has come in milliseconds, or -1. */
@Composable
private fun elapsed(key: String): Int {
    val playing by Tones.playing.collectAsState()
    var ms by remember { mutableIntStateOf(-1) }
    val now = playing?.takeIf { it.key == key }
    LaunchedEffect(now) {
        while (now != null) {
            val e = (SystemClock.elapsedRealtime() - now.start).toInt()
            if (e >= now.ms) break
            ms = e
            withFrameMillis { }
        }
        ms = -1
    }
    return if (now == null) -1 else ms
}

/** A moving bar with elapsed / total seconds; [idle] is shown when the tune is not playing. */
@Composable
private fun Progress(key: String, total: Int, idle: String, modifier: Modifier = Modifier) {
    val at = elapsed(key)
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        LinearProgressIndicator(progress = { if (at < 0 || total <= 0) 0f else at.toFloat() / total }, modifier = Modifier.fillMaxWidth())
        Text(if (at < 0) idle else "${secs(at)} / ${secs(total)} s", style = MaterialTheme.typography.bodySmall)
    }
}

/** The tune being edited: [cells] is null for one the simple grid cannot show. */
private data class Draft(val id: Int?, val name: String, val cells: List<Int>?, val step: Int, val imported: List<ToneRules.Note>) {
    /** The notes of the tune: from the grid when it fits, else as imported. */
    fun notes() = if (cells != null) ToneRules.fromCells(cells, step) else imported
}

/** A tune to edit, shown in the grid when it fits one. */
private fun draft(id: Int?, name: String, notes: List<ToneRules.Note>): Draft {
    val grid = ToneRules.toGrid(notes)
    return Draft(id, name, grid?.cells, grid?.step ?: 160, notes)
}

/** The name as shown: built-in names and the default names are translated, the person's own are left as typed. */
private fun shown(tone: Tones.Tone) = if (tone.id < ToneRules.OWN || tone.name == "My tone" || tone.name == "My tune") tr(tone.name) else tone.name

/** A thin bar under a row while its tune plays. */
@Composable
private fun RowProgress(key: String, total: Int) {
    val at = elapsed(key)
    if (at >= 0 && total > 0) LinearProgressIndicator(progress = { at.toFloat() / total }, modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp))
}

/** One row of the list: a name, a line under it and one play button. */
@Composable
private fun ToneRow(label: String, sub: String, key: String, notes: List<ToneRules.Note>, last: Boolean, onClick: () -> Unit) {
    ListRow(label, sub = sub, raw = true, trailing = Trailing.Custom { PlayButton { Tones.play(notes, key) } }, onClick = onClick)
    RowProgress(key, ToneRules.total(notes))
    if (!last) RowDivider(16.dp)
}

/** A row of the radio tones page (mockup): a name, a line under it and two play buttons, one for the phone and one for the radio. */
@Composable
private fun ToneRowBoth(label: String, sub: String, key: String, notes: List<ToneRules.Note>, last: Boolean, onClick: () -> Unit) {
    ListRow(label, sub = sub, raw = true, trailing = Trailing.Custom {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlayButton { Tones.onRadio = false; Tones.play(notes, key) }
            PlayButton(radio = true) { Tones.onRadio = true; Tones.play(notes, key) }
        }
    }, onClick = onClick)
    RowProgress(key, ToneRules.total(notes))
    if (!last) RowDivider(16.dp)
}

/** The round play button of a tone: a phone, or with [radio] an antenna, with a small play mark. */
@Composable
internal fun PlayButton(radio: Boolean = false, onClick: () -> Unit) {
    val p = Palette.c
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick).semantics { contentDescription = tr(if (radio) "Play on the radio" else "Play") }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(p.surface3), contentAlignment = Alignment.Center) {
            Icon(if (radio) Icons.Outlined.SettingsInputAntenna else Icons.Outlined.Smartphone, null, Modifier.size(20.dp), tint = p.text)
        }
        Box(Modifier.align(Alignment.BottomEnd).padding(end = 2.dp, bottom = 4.dp).size(18.dp).clip(CircleShape).background(p.accent), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.PlayArrow, null, Modifier.size(14.dp), tint = p.onAccent)
        }
    }
}

/**
 * The "Play on" choice between Phone and Radio for the play buttons. Radio is greyed out without a radio. Kept on
 * this phone.
 */
@Composable
private fun PlayOn(hasRadio: Boolean = true) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("maarse-ui", android.content.Context.MODE_PRIVATE) }
    var radio by remember { mutableStateOf(hasRadio && prefs.getBoolean("tn-on-radio", false)) }
    LaunchedEffect(radio) { Tones.onRadio = radio }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Play on", style = Type.rowSub, color = Palette.c.textSub, modifier = Modifier.padding(end = 12.dp))
        SegmentedControl(listOf(tr("Phone"), tr("Radio")), if (radio) 1 else 0, {
            Tones.hush()
            radio = it == 1
            prefs.edit().putBoolean("tn-on-radio", radio).apply()
        }, Modifier.weight(1f), disabled = if (hasRadio) emptySet() else setOf(1), whyDisabled = { tr("Connect a radio first") })
    }
}

/** The radio tones section: which tone plays when, and the tunes themselves. */
@Composable
internal fun TonesSection() {
    val state by Tones.state.collectAsState()
    var edit by remember { mutableStateOf<Draft?>(null) }
    var bring by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) { Tones.ask(force = true) }
    val kinds = state.kinds
    if (kinds == null) {
        Hint("Connect a radio with a beeper (RAK WisMesh Tag) to choose its tones.")
        return
    }
    val open = edit
    if (open != null) {
        val close = { Tones.hush(); edit = null }
        BackHandler { close() }
        TextButton(onClick = close, Modifier.padding(horizontal = 8.dp)) { Text("‹ All tones") }
        PlayOn()
        ToneEditor(open, onChange = { edit = it }, onDelete = { Tones.delete(it); close() })
    } else {
        PageIntro("The radio's beeper plays a tone for messages and alarms.")
        Box(Modifier.padding(top = 8.dp)) {
            WhyCard("Press Phone to hear the tone here, or Radio to hear it on the radio's beeper (such as RAK WisMesh Tag). Compare them before you choose.", title = "Why two play buttons?")
        }
        Group(Modifier.padding(top = 12.dp)) {
            NavRow("Who makes the sound?", Icons.Outlined.Notifications, sub = tr("Phone, radio or both · You › Notifications and sound"), shortcut = true, last = true) { PageNav.open(MePage.APP) }
        }
        // later: the volume of the phone and of the radio (two sliders) and "Play on phone and radio at once" need new firmware and logic.
        GroupTitle("Which tone plays when")
        Group {
            // Simple view: four groups; Advanced view: the eight kinds. A group row shows the tone of its first kind and sets all its kinds.
            val rows = if (SettingsView.advanced) ToneRules.KINDS.mapIndexed { i, k -> k.first to listOf(i) }
                else listOf("People" to listOf(0, 1), "Groups" to listOf(2, 3), "Alarms" to listOf(4, 5, 6), "MeshCore" to listOf(7))
            rows.forEachIndexed { r, (label, group) ->
                val kind = group.first()
                val tone = state.tones[kinds.getOrElse(kind) { 0 }]
                ToneRowBoth(tr(label), tone?.let { shown(it) } ?: tr("Silent"), "ev:$kind", tone?.notes.orEmpty(), r == rows.lastIndex) { choosing = kind }
            }
        }
        GroupTitle("Tones")
        val all = state.tones.values.toList()
        Group {
            all.forEachIndexed { i, tone ->
                val sub = tr(if (tone.id < ToneRules.OWN) "Built in" else "Own") + " · " + secs(ToneRules.total(tone.notes)) + " s"
                ToneRowBoth(shown(tone), sub, "t:${tone.id}", tone.notes, i == all.lastIndex) { edit = draft(tone.id, ToneRules.name(shown(tone)), tone.notes) }
            }
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(tr("+ New tone"), { edit = draft(null, ToneRules.name(tr("My tone")), emptyList()) })
            SecondaryButton(tr("Bring in a tune"), { bring = true })
        }
        PageNote(tr("{0} of {1} own places used. Tones are kept on the radio, so phone and computer show the same list. A double click on the radio's button mutes it; one press stops a tone.",
            all.count { it.id >= ToneRules.OWN }, ToneRules.SLOTS))
        // later: "Turn off the radio's beeper" needs a firmware setting.
    }
    choosing?.let { kind ->
        val group = if (SettingsView.advanced) listOf(kind) else listOf(listOf(0, 1), listOf(2, 3), listOf(4, 5, 6), listOf(7)).first { kind in it }
        val title = if (SettingsView.advanced) ToneRules.KINDS[kind].first else listOf("People", "Groups", "Alarms", "MeshCore")[listOf(0, 2, 4, 7).indexOf(group.first())]
        Sheet(title, { choosing = null }) {
            val choices = listOf(0 to tr("Silent")) + state.tones.values.map { it.id to shown(it) }
            Group {
                choices.forEachIndexed { i, (id, name) ->
                    ListRow(name, raw = true, trailing = Trailing.Radio(kinds[kind] == id), onClick = { group.forEach { Tones.choose(it, id) }; choosing = null })
                    if (i < choices.lastIndex) RowDivider()
                }
            }
        }
    }
    if (bring) BringTune(onDone = { bring = false }) { tune ->
        bring = false
        edit = draft(null, ToneRules.name(tr(tune.name)), tune.notes)
        Tones.play(tune.notes, "draft")
    }
}

/** One tone, opened from the list: its name, the squares and one row of buttons. */
@Composable
private fun ToneEditor(d: Draft, onChange: (Draft) -> Unit, onDelete: (Int) -> Unit, phone: Boolean = false) {
    val ctx = LocalContext.current
    var page by remember(d.id) { mutableIntStateOf(0) }
    var clearArmed by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val notes = d.notes()
    val total = ToneRules.total(notes)
    val side = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp)
    val tall = Modifier.heightIn(min = 48.dp)
    val own = d.id != null && (phone || d.id >= ToneRules.OWN)
    val cells = d.cells

    /** Saves the tune on the phone or the radio and shows the result. */
    fun save() {
        if (notes.isEmpty()) { message = "Tap at least one square first"; return }
        if (phone) {
            val id = dk.maarse.app.PhoneTones.save(ctx, d.id, ToneRules.name(d.name), notes)
            if (id == null) message = if (dk.maarse.app.PhoneTones.list.value.size >= dk.maarse.app.PhoneTones.MAX) "All 5 places are full. Delete one first." else "Could not save the sound file."
            else { message = "Tone saved on this phone"; onChange(d.copy(id = id)) }
            return
        }
        val id = Tones.save(d.id, d.name, notes)
        if (id == null) message = "All 8 places are full. Delete one first."
        else {
            message = "Tone saved on the radio"
            onChange(d.copy(id = id))
        }
    }

    // The mockup's editor (R10.4): the name with its count, Tempo, the grid of six columns, where it is, then the buttons.
    Text(if (own) "Change tone" else "New tone", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = Type.topBarTitle.copy(fontSize = 22.sp), color = Palette.c.text)
    Column {
        if (d.id != null && !own) Hint("A built-in tone cannot be changed. Save makes your own copy.")
        OutlinedTextField(d.name, { onChange(d.copy(name = it.take(ToneRules.MAX_NAME_BYTES))) }, side, label = { Text("Name") }, singleLine = true,
            supportingText = { RawText(tr("{0} of {1} characters", d.name.length, ToneRules.MAX_NAME_BYTES)) })
        if (cells == null) {
            Hint("This tune has notes the simple squares cannot show. You can listen to it and save it.")
            Progress("draft", total, "${secs(total)} s", side)
        } else {
            val steps = ToneRules.MAX_MS / d.step
            val pages = (steps + ToneRules.PAGE - 1) / ToneRules.PAGE
            val at = elapsed("draft")
            val column = if (at < 0) -1 else at / d.step
            // The page turns along with the tune.
            LaunchedEffect(column / ToneRules.PAGE, column >= 0) { if (column >= 0) page = column / ToneRules.PAGE }
            page = page.coerceIn(0, pages - 1)

            Text("Tempo", Modifier.padding(start = 16.dp, top = 6.dp), style = Type.rowSub, color = Palette.c.textSub)
            SegmentedTabs(ToneRules.SPEEDS.map { tr(it.first) }, ToneRules.SPEEDS.indexOfFirst { it.second == d.step }, { i ->
                val step = ToneRules.SPEEDS[i].second
                val used = cells.dropLastWhile { it == 0 }
                if (used.size * step > ToneRules.MAX_MS) message = "Too long for this speed: a tune can be 5 seconds"
                else {
                    message = ""
                    onChange(d.copy(cells = used, step = step))
                    Tones.play(ToneRules.fromCells(used, step), "draft")
                }
            })
            Text("High", Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
            ToneGrid(cells, steps, page, column, onTurn = { page = (page + it).coerceIn(0, pages - 1) }) { step, pitch ->
                val next = cells.toMutableList()
                while (next.size <= step) next.add(0)
                // One square in each column: the radio plays one note at a time.
                next[step] = if (next[step] == pitch) 0 else pitch
                if (next[step] != 0) Tones.play(listOf(ToneRules.Note(pitch, d.step)))
                clearArmed = false
                message = ""
                onChange(d.copy(cells = next))
            }
            Text("Low", Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
            Row(side, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { page-- }, tall.semantics { contentDescription = tr("Earlier") }, enabled = page > 0) { Text("◀") }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(tr("Page {0} of {1}", page + 1, pages) + " · " + tr("{0} steps per page", ToneRules.PAGE), style = MaterialTheme.typography.bodySmall)
                    Progress("draft", total, tr("{0} s of {1} s · {2} of {3} notes", secs(total), secs(ToneRules.MAX_MS), cells.count { it != 0 }, ToneRules.MAX_NOTES))
                }
                OutlinedButton(onClick = { page++ }, tall.semantics { contentDescription = tr("Later") }, enabled = page < pages - 1) { Text("▶") }
            }
        }
        if (message.isNotEmpty()) Hint(message)
        Row(side, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { Tones.play(notes, "draft") }, tall.weight(1f)) { Text("▶ Play") }
            Button(onClick = { save() }, tall.weight(1f)) { Text("Save") }
        }
        Group(Modifier.padding(top = 8.dp)) {
            if (cells != null) ListRow(if (clearArmed) "Tap again to clear" else "Clear the grid", leading = { Tile(Icons.Outlined.ClearAll) }, trailing = Trailing.None, onClick = {
                if (clearArmed) { onChange(d.copy(cells = emptyList())); page = 0 }
                clearArmed = !clearArmed
            })
            if (own) { if (cells != null) RowDivider(60.dp); ListRow("Delete the tone", leading = { Tile(Icons.Outlined.DeleteOutline, danger = true) }, titleColor = Palette.c.bad, trailing = Trailing.None, onClick = { onDelete(d.id!!) }) }
        }
        Hint(if (phone) "The tone is kept on this phone and can be chosen for each kind of message." else "The radio sounds thinner than this phone, and some notes are louder than others. Play it on the radio before you save.")
    }
}

/** You › Notifications and sound › Tones: the phone's own tones (at most 5) and the built-in ones. */
@Composable
internal fun PhoneTonesPage() {
    val ctx = LocalContext.current
    val mine by dk.maarse.app.PhoneTones.list.collectAsState()
    var edit by remember { mutableStateOf<Draft?>(null) }
    var bring by remember { mutableStateOf(false) }
    var fromBuiltIn by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { dk.maarse.app.PhoneTones.load(); Tones.ask() }
    val radio = Tones.state.collectAsState().value.kinds != null
    val open = edit
    if (open != null) {
        val close = { Tones.hush(); edit = null }
        BackHandler { close() }
        PlayOn(radio)
        ToneEditor(open, onChange = { edit = it }, onDelete = { dk.maarse.app.PhoneTones.delete(ctx, it); close() }, phone = true)
        GroupTitle("More")
        Group {
            NavRow("Start from a built-in one", sub = tr("The grid is replaced. The name is kept.")) { fromBuiltIn = true }
            NavRow("Bring in a tune", sub = tr("Ringtone text or a MIDI file"), last = true) { bring = true }
        }
        if (bring) BringTune(onDone = { bring = false }) { tune -> bring = false; edit = draft(open.id, open.name, tune.notes); Tones.play(tune.notes, "draft") }
        if (fromBuiltIn) Sheet(tr("Start from a built-in one"), { fromBuiltIn = false }) {
            Group {
                val all = dk.maarse.app.Sounds.BUILTIN
                all.forEachIndexed { i, b ->
                    ListRow(tr(b.name), sub = secs(ToneRules.total(b.notes)) + " s · " + tr(b.about), raw = true, onClick = {
                        fromBuiltIn = false; edit = draft(open.id, open.name, b.notes); Tones.play(b.notes, "draft")
                    })
                    if (i < all.lastIndex) RowDivider()
                }
            }
        }
        return
    }
    PlayOn(radio)
    GroupTitle(tr("My tones · {0} of {1}", mine.size, dk.maarse.app.PhoneTones.MAX))
    Group {
        mine.forEach { t ->
            ToneRow(t.name, tr("Own") + " · " + secs(ToneRules.total(t.notes)) + " s", "p:${t.id}", t.notes, false) { edit = draft(t.id, t.name, t.notes) }
        }
        if (mine.size < dk.maarse.app.PhoneTones.MAX) NavRow("New tone", Icons.Outlined.Add, sub = tr("Draw it in a grid"), last = true) { edit = draft(null, ToneRules.name(tr("My tone")), emptyList()) }
        else ListRow("All 5 places are used", sub = tr("Delete one to make a new one"), trailing = Trailing.None)
    }
    GroupTitle("Built in")
    Group {
        val all = dk.maarse.app.Sounds.BUILTIN
        all.forEachIndexed { i, b ->
            // A built-in tone opens as a new copy (when a place is free).
            ToneRow(tr(b.name), secs(ToneRules.total(b.notes)) + " s · " + tr(b.about), "b:${b.id}", b.notes, i == all.lastIndex) {
                if (mine.size < dk.maarse.app.PhoneTones.MAX) edit = draft(null, ToneRules.name(tr(b.name)), b.notes)
            }
        }
    }
    PageNote("Tap a tone to change it. A built-in tone opens as a new copy.")
    if (bring) BringTune(onDone = { bring = false }) { tune -> bring = false; edit = draft(null, ToneRules.name(tr(tune.name)), tune.notes); Tones.play(tune.notes, "draft") }
}

/** The tune grid, one page of columns across the whole width; swipe for the others. */
@Composable
private fun ToneGrid(cells: List<Int>, steps: Int, page: Int, playing: Int, onTurn: (Int) -> Unit, onTap: (Int, Int) -> Unit) {
    val colours = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().pointerInput(Unit) {
        var drag = 0f
        detectHorizontalDragGestures(onDragStart = { drag = 0f }, onDragEnd = { if (drag < -120) onTurn(1) else if (drag > 120) onTurn(-1) }) { _, d -> drag += d }
    }) {
        for ((row, pitch) in ToneRules.ROWS.withIndex()) Row(Modifier.fillMaxWidth()) {
            for (i in page * ToneRules.PAGE until (page + 1) * ToneRules.PAGE) {
                val on = cells.getOrNull(i) == pitch
                val left = on && cells.getOrNull(i - 1) == pitch
                val right = on && cells.getOrNull(i + 1) == pitch
                val label = tr("Step {0}", i + 1) + ", " + (ToneRules.ROWS.size - row)
                Box(
                    Modifier.weight(1f).height(46.dp)
                        .background(if (i == playing) colours.tertiaryContainer else Color.Transparent)
                        .clickable(enabled = i < steps) { onTap(i, pitch) }
                        .semantics { contentDescription = label }
                        .padding(start = if (left) 0.dp else 3.dp, end = if (right) 0.dp else 3.dp, top = 3.dp, bottom = 3.dp),
                ) {
                    if (i < steps) Box(
                        Modifier.fillMaxSize()
                            .clip(RoundedCornerShape(topStart = if (left) 0.dp else 8.dp, bottomStart = if (left) 0.dp else 8.dp, topEnd = if (right) 0.dp else 8.dp, bottomEnd = if (right) 0.dp else 8.dp))
                            .background(if (!on) colours.surfaceContainerHigh else if (i == playing) colours.tertiary else colours.primary),
                    )
                }
            }
        }
    }
}

/** Ringtone text pasted in, or a ringtone or MIDI file. */
@Composable
private fun BringTune(onDone: () -> Unit, onTune: (ToneRules.Tune) -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val data = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(1 shl 20) }
        }.getOrNull()
        val tune = data?.let { ToneRules.midi(it) ?: ToneRules.rtttl(String(it)) }
        if (tune == null) message = "This is not ringtone text or a MIDI file" else onTune(tune)
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Bring in a tune") },
        confirmButton = {
            TextButton(onClick = {
                val tune = ToneRules.rtttl(text)
                if (tune == null) message = "This is not ringtone text or a MIDI file" else onTune(tune)
            }) { Text("Use this text") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Close") } },
        text = {
            Column(Modifier /* the dialog scrolls */) {
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Paste ringtone text here") }, minLines = 3, maxLines = 6)
                OutlinedButton(onClick = { pick.launch(arrayOf("*/*")) }, Modifier.heightIn(min = 48.dp)) { Text("Open a file") }
                if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
                Text("Ringtone text or a MIDI file. MP3 and WAV cannot be used: the radio's beeper plays one note at a time.", style = MaterialTheme.typography.bodySmall)
            }
        },
    )
}

/** At most [max] bytes of a file (InputStream.readNBytes needs a newer Android). */
private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < max) {
        val n = read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
