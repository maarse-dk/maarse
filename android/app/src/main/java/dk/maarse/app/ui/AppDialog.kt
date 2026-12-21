package dk.maarse.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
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
    AppWindow(onDismissRequest, properties) { AppDialogCard(confirmButton, modifier, dismissButton, icon, title, text, danger) }
}

/**
 * The card of [AlertDialog] without its window, so a layout test can render it at any window size. The text takes what
 * the buttons leave (weight, no fill) and scrolls, so the buttons are always on screen (rule 21); the buttons wrap onto
 * more lines when the font is large.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppDialogCard(
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    danger: Boolean = false,
) {
    val p = Palette.c
    run {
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
            if (text != null) Box(Modifier.weight(1f, fill = false).padding(end = 8.dp).verticalScroll(rememberScrollState())) {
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


/**
 * THE only place that opens a platform dialog window (ReachabilityRulesTest fails on a raw Dialog anywhere else).
 * [fullScreen] gives an edge-to-edge window on the app background with decorFitsSystemWindows = false, so Compose sees
 * the real status bar, navigation bar, cut-out and keyboard insets. (A dialog window with decorFitsSystemWindows = true
 * is drawn edge to edge on Android 15+ but reports no insets: that hid the primary button of the setup guide under the
 * three-button navigation bar.) Content of a full-screen window must be built on [ReachScaffold] or [GuideScaffold].
 * A card dialog needs nothing: the platform keeps it inside the window and [AppDialogCard] scrolls its text.
 */
@Composable
fun AppWindow(
    onDismiss: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    fullScreen: Boolean = false,
    background: androidx.compose.ui.graphics.Color = Palette.c.bg,
    content: @Composable () -> Unit,
) {
    if (!fullScreen) { Dialog(onDismissRequest = onDismiss, properties = properties) { content() }; return }
    val full = DialogProperties(
        dismissOnBackPress = properties.dismissOnBackPress, dismissOnClickOutside = properties.dismissOnClickOutside,
        securePolicy = properties.securePolicy, usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )
    Dialog(onDismissRequest = onDismiss, properties = full) {
        Box(Modifier.fillMaxSize().background(background)) { content() }
    }
}
