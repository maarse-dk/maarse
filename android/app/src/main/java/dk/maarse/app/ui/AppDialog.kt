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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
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
 * [fullScreen] gives an edge-to-edge window on the app background that reaches the real insets to Compose twice over:
 *  1. the window is told to draw edge to edge (`decorFitsSystemWindows = false`, full-size layout, cut-out mode), and
 *  2. [WindowOverlap] measures where the window really is on the screen and how far the status bar, the navigation bar and
 *     the cut-out reach into it, from the ACTIVITY's insets, and [safeInsets] uses the larger of that and what the dialog
 *     window reports itself. A dialog window can report no or too small insets (Android 15+, Samsung's three-button bar:
 *     the owner's S26 put the game's buttons half under the bar although the first fix of 0.9.50 was in), and the activity's
 *     insets are always right, so a bar can never end up under the navigation bar however the window reports.
 * Content of a full-screen window must be built on [ReachScaffold], [GameScaffold] or [GuideScaffold].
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
        val view = LocalView.current
        SideEffect { WindowOverlap.edgeToEdge(dialogWindowOf(view)) }
        var overlap by remember { mutableStateOf(WindowOverlap.None) }
        CompositionLocalProvider(LocalWindowOverlap provides overlap) {
            Box(Modifier.fillMaxSize().background(background).onGloballyPositioned { overlap = WindowOverlap.measure(view) }) { content() }
        }
    }
}

/** The window of the dialog that hosts this view. */
private fun dialogWindowOf(view: android.view.View): android.view.Window? =
    (view as? DialogWindowProvider)?.window ?: (view.parent as? DialogWindowProvider)?.window

/** The insets [WindowOverlap] measured for the window this composition is in; none until measured and in a test without a window. */
internal val LocalWindowOverlap = compositionLocalOf { WindowOverlap.None }

/**
 * How far the system bars and the display cut-out reach into a full-screen window, in pixels, from where the window really
 * sits on the screen. The arithmetic ([of]) is plain numbers and unit tested; [measure] reads the activity's insets.
 */
data class WindowOverlap(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val insets: WindowInsets get() = WindowInsets(left, top, right, bottom)

    /** Holds the zero value and the functions that measure and set up a full screen window. */
    companion object {
        val None = WindowOverlap(0, 0, 0, 0)

        /**
         * [win] is the window's rectangle on the screen, [host] the activity's, both as (left, top, right, bottom); [bars] are
         * the activity's insets (system bars, tappable elements, cut-out). The overlap is how far each bar reaches into [win].
         */
        fun of(win: IntArray, host: IntArray, bars: IntArray) = WindowOverlap(
            left = maxOf(0, host[0] + bars[0] - win[0]),
            top = maxOf(0, host[1] + bars[1] - win[1]),
            right = maxOf(0, win[2] - (host[2] - bars[2])),
            bottom = maxOf(0, win[3] - (host[3] - bars[3])),
        )

        /** Reads the activity's insets and works out how far they reach into this view's window. */
        fun measure(view: android.view.View): WindowOverlap {
            if (view.width <= 0 || view.height <= 0) return None
            var c: android.content.Context? = view.context
            while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
            val decor = (c as? android.app.Activity)?.window?.decorView ?: return None
            val root = androidx.core.view.ViewCompat.getRootWindowInsets(decor) ?: return None
            val types = androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout() or androidx.core.view.WindowInsetsCompat.Type.tappableElement()
            val b = root.getInsets(types)
            val w = IntArray(2).also { view.getLocationOnScreen(it) }
            val h = IntArray(2).also { decor.getLocationOnScreen(it) }
            return of(intArrayOf(w[0], w[1], w[0] + view.width, w[1] + view.height), intArrayOf(h[0], h[1], h[0] + decor.width, h[1] + decor.height), intArrayOf(b.left, b.top, b.right, b.bottom))
        }

        /** Makes a dialog window draw edge to edge at the full size of the screen, with the cut-out area usable. */
        fun edgeToEdge(window: android.view.Window?) {
            window ?: return
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
            window.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            if (android.os.Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.also {
                it.layoutInDisplayCutoutMode = if (android.os.Build.VERSION.SDK_INT >= 30) android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    else android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }
}
