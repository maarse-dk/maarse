package dk.maarse.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonElevation
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/*
 * The app's buttons, as in the menu mockup: the button radius, at least 48 dp high, the accent colour for the main
 * button and a thin line round the others. They take the parameters of Material's buttons, so the older screens
 * get the new look without change; a colour or shape a screen passes on purpose still wins.
 */

/**
 * Material's filled button in the app's look: at least 48 dp high and in the accent colour unless other colours are
 * given.
 */
@Composable
fun Button(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = Radius.button,
    colors: ButtonColors? = null, elevation: ButtonElevation? = null, border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding, interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val p = Palette.c
    androidx.compose.material3.Button(
        onClick, modifier.heightIn(min = 48.dp), enabled, shape,
        colors ?: ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.onAccent, disabledContainerColor = p.surface2, disabledContentColor = p.textMute),
        elevation ?: ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp, 0.dp, 0.dp), border, contentPadding, interactionSource, content,
    )
}

/**
 * Material's outlined button in the app's look: at least 48 dp high with a thin line and accent text unless given
 * otherwise.
 */
@Composable
fun OutlinedButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = Radius.button,
    colors: ButtonColors? = null, elevation: ButtonElevation? = null, border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding, interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val p = Palette.c
    androidx.compose.material3.OutlinedButton(
        onClick, modifier.heightIn(min = 48.dp), enabled, shape,
        colors ?: ButtonDefaults.outlinedButtonColors(containerColor = p.surface, contentColor = p.accent, disabledContentColor = p.textMute),
        elevation, border ?: BorderStroke(1.dp, p.line), contentPadding, interactionSource, content,
    )
}

/**
 * Material's tonal button in the app's look: at least 48 dp high on the second surface colour unless other colours are
 * given.
 */
@Composable
fun FilledTonalButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = Radius.button,
    colors: ButtonColors? = null, elevation: ButtonElevation? = null, border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding, interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val p = Palette.c
    androidx.compose.material3.FilledTonalButton(
        onClick, modifier.heightIn(min = 48.dp), enabled, shape,
        colors ?: ButtonDefaults.filledTonalButtonColors(containerColor = p.surface2, contentColor = p.text),
        elevation, border, contentPadding, interactionSource, content,
    )
}
