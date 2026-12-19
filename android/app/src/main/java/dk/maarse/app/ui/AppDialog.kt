package dk.maarse.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * The one dialog look of the app, as in the menu mockup: a rounded card on the raised surface, an optional round
 * icon, the title, the text and the buttons at the bottom right. It has the parameters of Material's AlertDialog so
 * the older screens use it without change. [danger] paints the confirm button and the icon red, for an action that
 * deletes or cannot be undone.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
    danger: Boolean = false,
) {
    val p = Palette.c
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        Column(
            modifier.fillMaxWidth().clip(Radius.dialog).background(if (p.dark) p.surface2 else p.surface).padding(start = 24.dp, end = 16.dp, top = 24.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (icon != null) Box(Modifier.size(44.dp).clip(CircleShape).background(if (danger) p.badContainer else p.accentContainer), contentAlignment = Alignment.Center) {
                CompositionLocalProvider(LocalContentColor provides if (danger) p.bad else p.accent) { icon() }
            }
            if (title != null) Box(Modifier.padding(end = 8.dp)) {
                CompositionLocalProvider(LocalContentColor provides p.text, LocalTextStyle provides Type.topBarTitle.copy(fontSize = 20.sp, lineHeight = 26.sp)) { title() }
            }
            if (text != null) Box(Modifier.padding(end = 8.dp).heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                CompositionLocalProvider(LocalContentColor provides p.textSub, LocalTextStyle provides Type.body) { text() }
            }
            FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)) {
                CompositionLocalProvider(LocalContentColor provides p.accent) { dismissButton?.invoke() }
                // Material's text buttons take their colour from the scheme's primary; a red one for danger.
                MaterialTheme(colorScheme = if (danger) MaterialTheme.colorScheme.copy(primary = p.bad) else MaterialTheme.colorScheme) { confirmButton() }
            }
        }
    }
}

