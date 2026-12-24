package dk.maarse.app.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.height
import android.app.Activity
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dk.maarse.app.Node
import dk.maarse.app.Sounds
import dk.maarse.app.tr

/**
 * The notification sounds: one row per kind, Må:rse first and MeshCore in its own group, so you can
 * hear which network called. Each row opens a dialog to change the tone. The web client has the same.
 */
@Composable
internal fun SoundPickers() {
    GroupTitle("Må:rse sounds")
    Group {
        Sounds.MARSE_KINDS.forEachIndexed { i, (kind, label) -> SoundRow(kind, label, last = i == Sounds.MARSE_KINDS.lastIndex) }
    }
    McGroupTitle("MeshCore sounds", "own tone for the other network")
    Group { SoundRow("meshcore", "MeshCore messages", last = true) }
    Hint("Pick one of the tones that come with Må:rse, a sound from the phone, or your own audio file.")
}

/** Bumped when sounds change elsewhere (Reset all), so the rows read their value again. */
internal object SoundRows {
    var rev by androidx.compose.runtime.mutableIntStateOf(0)
    /** Tells the sound rows to read their value again. */
    fun bump() { rev++ }
}

/** One row showing the tone of a kind of notification; opens the dialog to change it. */
@Composable
internal fun SoundRow(kind: String, label: String, last: Boolean = false, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, meshcore: Boolean = false) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    // The value is read again when the sheet closes, so the row shows the new tone.
    val rev = SoundRows.rev
    var spec by remember(rev) { mutableStateOf(Node.prefs.sound(kind)) }
    // With an icon (mockup R10): the tone's name under the label; without, the name stands at the right.
    if (icon != null) NavRow(label, icon, sub = Sounds.label(ctx, spec), meshcore = meshcore, last = last) { open = true }
    else ValueRow(label, Sounds.label(ctx, spec), last) { open = true }
    if (open) SoundDialog(kind, label) { open = false; spec = Node.prefs.sound(kind) }
}

/** The dialog that changes the tone of one kind of notification. */
@Composable
internal fun SoundDialog(kind: String, label: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var spec by remember { mutableStateOf(Node.prefs.sound(kind)) }
    /** Stores and shows the chosen tone. */
    fun choose(s: String) { spec = s; Node.prefs.setSound(kind, s) }
    val system = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            val u: Uri? = if (Build.VERSION.SDK_INT >= 33) r.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            else @Suppress("DEPRECATION") r.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            // No tone back means the picker was left (some pickers answer OK then): keep what was chosen. Silent has its own row.
            if (u != null) { choose("uri:$u"); Sounds.preview(ctx, "uri:$u") }
        }
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) Sounds.saveFile(ctx, u)?.let { choose(it); Sounds.preview(ctx, it) }
    }

    val mine by dk.maarse.app.PhoneTones.list.collectAsState()
    LaunchedEffect(Unit) { dk.maarse.app.PhoneTones.load() }
    Sheet(label, onDismiss) {
        /** The length of a tone in seconds as text. */
        fun length(notes: List<dk.maarse.app.ToneRules.Note>) = tr("{0} s", "%.1f".format(dk.maarse.app.ToneRules.total(notes) / 1000.0))
        /** One selectable tone, with a play button when asked. */
        @Composable fun option(name: String, value: String, raw: Boolean = false, sub: String? = null, play: Boolean = false) {
            ListRow(name, sub = sub, raw = raw, trailing = if (!play) Trailing.Radio(spec == value) else Trailing.Custom {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlayButton { Sounds.preview(ctx, value) }
                    RadioButton(spec == value, { choose(value); Sounds.preview(ctx, value) })
                }
            }, onClick = { choose(value); Sounds.preview(ctx, value) })
        }
        GroupTitle("On the phone")
        Group { option(tr("Phone sound"), "", raw = true, sub = tr("Follows Android's settings")); RowDivider(16.dp); option(tr("Silent"), "none", raw = true) }
        if (mine.isNotEmpty()) {
            GroupTitle("My tones")
            Group { mine.forEachIndexed { i, t -> option(t.name, t.spec, raw = true, sub = tr("Own") + " · " + length(t.notes), play = true); if (i < mine.lastIndex) RowDivider(16.dp) } }
        }
        GroupTitle("Built in")
        Group { Sounds.BUILTIN.forEachIndexed { i, b -> option(tr(b.name), "tone:${b.id}", raw = true, sub = length(b.notes), play = true); if (i < Sounds.BUILTIN.lastIndex) RowDivider(16.dp) } }
        GroupTitle("More")
        Group {
            ListRow("Sounds on this phone", sub = if (spec.startsWith("uri:") && mine.none { it.spec == spec }) Sounds.label(ctx, spec) else null, onClick = {
                system.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                    putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                    if (spec.startsWith("uri:")) putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(spec.removePrefix("uri:")))
                })
            }); RowDivider(16.dp)
            ListRow("Choose an audio file", onClick = { file.launch(arrayOf("audio/*")) })
        }
        // Mockup page "Sound for one kind of message": after the tone, what the phone itself does.
        // later: "Who says the sound" (phone, radio or both) and "Vibrate" per kind need new settings behind them.
        GroupTitle("How loud")
        Group {
            ListRow("Volume", sub = tr("Follows the phone"), onClick = { runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_SOUND_SETTINGS)) } })
        }
        PageNote("Messages follow the phone's Do Not Disturb.")
        androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
    }
}
