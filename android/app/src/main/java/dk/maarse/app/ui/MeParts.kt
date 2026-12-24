package dk.maarse.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Small building blocks shared by the Me screen and its pages (Me.kt, Settings.kt, SoundSettings.kt). */

/** A group title for the MeshCore side: violet, with the small MeshCore tag and a plain-words note. */
@Composable
internal fun McGroupTitle(title: String = "MeshCore", note: String? = null) {
    Row(Modifier.padding(start = 28.dp, end = 16.dp, top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = Mc.color, fontWeight = FontWeight.SemiBold)
        if (note != null) Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A row's icon on a square of its own colour, as in the You list of the common chat apps. */
@Composable
internal fun ColorIcon(icon: ImageVector, color: androidx.compose.ui.graphics.Color) {
    Box(Modifier.size(30.dp).clip(Radius.tile).background(color), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(18.dp), tint = androidx.compose.ui.graphics.Color.White)
    }
}

/** The round icon at the start of a Me row. `meshcore` tints it violet. */
@Composable
internal fun RowIcon(icon: ImageVector, meshcore: Boolean = false) {
    Box(
        Modifier.size(30.dp).clip(Radius.tile).background(if (meshcore) Mc.container else Palette.c.surface2),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(18.dp), tint = if (meshcore) Mc.color else Palette.c.text) }
}

/** A row with a label, an optional line under it and a switch. The whole row toggles. Drawn as a [ListRow]. */
@Composable
internal fun SwitchRow(label: String, sub: String? = null, checked: Boolean, last: Boolean = false, onChange: (Boolean) -> Unit) {
    ListRow(label, sub = sub, trailing = Trailing.Toggle(checked, onChange))
    if (!last) RowDivider()
}

/** A row with a label and the current value on the right; tapping it opens a choice. Drawn as a [ListRow]. */
@Composable
internal fun ValueRow(label: String, value: String, last: Boolean = false, leading: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    ListRow(label, leading = leading, trailing = Trailing.Custom {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(value, color = Palette.c.textSub, style = Type.body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 150.dp))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Palette.c.textSub)
        }
    }, onClick = onClick)
    if (!last) RowDivider()
}

/** A thin divider between two rows of a group. */
@Composable
internal fun RowDivider() = HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 1.dp, color = Palette.c.line)

/** A paragraph of explanation inside a group, with the same side padding as the rows. */
@Composable
internal fun GroupNote(text: String) {
    Text(text, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), style = Type.rowSub, color = Palette.c.textSub)
}
