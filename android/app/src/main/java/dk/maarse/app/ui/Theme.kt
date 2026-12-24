package dk.maarse.app.ui

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * The design tokens of the Android design direction (docs/design/android-design-direction.md): colours for dark and
 * light, motion, shapes and type roles. Screens use these (through [Palette]) instead of their own colour values.
 */

/** One theme's colours as plain ARGB numbers, so that unit tests can check the contrast without Compose. */
data class TokenValues(
    val bg: Long, val surface: Long, val surface2: Long, val surface3: Long, val line: Long,
    val text: Long, val textSub: Long, val textMute: Long,
    val accent: Long, val accentContainer: Long, val onAccent: Long,
    val ok: Long, val okContainer: Long, val warn: Long, val warnContainer: Long, val bad: Long, val badContainer: Long,
    val meshcore: Long, val meshcoreContainer: Long,
)

object Tokens {
    val DARK = TokenValues(
        bg = 0xFF0F1513, surface = 0xFF151D1A, surface2 = 0xFF1B2521, surface3 = 0xFF26332E, line = 0xFF26332E,
        text = 0xFFE3EBE7, textSub = 0xFF98AAA2, textMute = 0xFF6C7F77,
        accent = 0xFF5CC0A0, accentContainer = 0xFF1D3A31, onAccent = 0xFF08130F,
        ok = 0xFF6FD29F, okContainer = 0xFF17331F, warn = 0xFFF0B252, warnContainer = 0xFF352A15, bad = 0xFFEC8E70, badContainer = 0xFF3A211A,
        meshcore = 0xFFB3A8FF, meshcoreContainer = 0xFF2A2650,
    )
    val LIGHT = TokenValues(
        bg = 0xFFEEF2F0, surface = 0xFFFFFFFF, surface2 = 0xFFE9EFEC, surface3 = 0xFFD8E0DC, line = 0xFFD8E0DC,
        text = 0xFF14201B, textSub = 0xFF52625B, textMute = 0xFF7D8C85,
        accent = 0xFF1F6F5C, accentContainer = 0xFFDCECE6, onAccent = 0xFFFFFFFF,
        ok = 0xFF256B43, okContainer = 0xFFDCEFE3, warn = 0xFF8A5607, warnContainer = 0xFFFBEFD9, bad = 0xFFA33D22, badContainer = 0xFFF8E3DC,
        meshcore = 0xFF5B4FC4, meshcoreContainer = 0xFFEBE8FB,
    )

    /** WCAG relative luminance of an ARGB colour (alpha ignored). */
    fun luminance(argb: Long): Double {
        /** One colour channel linearised for the luminance formula. */
        fun ch(v: Long): Double {
            val c = v / 255.0
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * ch((argb shr 16) and 0xFF) + 0.7152 * ch((argb shr 8) and 0xFF) + 0.0722 * ch(argb and 0xFF)
    }

    /** WCAG contrast ratio between two colours, 1 to 21. */
    fun contrast(a: Long, b: Long): Double {
        val la = luminance(a); val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }
}

/** The colours of the theme in use. */
@Immutable
class MaarseColors(val v: TokenValues, val dark: Boolean) {
    val bg = Color(v.bg); val surface = Color(v.surface); val surface2 = Color(v.surface2); val surface3 = Color(v.surface3)
    val line = Color(v.line); val text = Color(v.text); val textSub = Color(v.textSub); val textMute = Color(v.textMute)
    val accent = Color(v.accent); val accentContainer = Color(v.accentContainer); val onAccent = Color(v.onAccent)
    val ok = Color(v.ok); val okContainer = Color(v.okContainer)
    val warn = Color(v.warn); val warnContainer = Color(v.warnContainer)
    val bad = Color(v.bad); val badContainer = Color(v.badContainer)
    val meshcore = Color(v.meshcore); val meshcoreContainer = Color(v.meshcoreContainer)
}

private val LocalPalette = staticCompositionLocalOf { MaarseColors(Tokens.DARK, true) }

/** The theme's colours: `Palette.c.accent`, `Palette.c.textSub` … */
object Palette {
    val c: MaarseColors @Composable get() = LocalPalette.current
}

/** The category colours, used only on the You front page and in search results (never for state). */
enum class Category(val color: Long) {
    RADIO(0xFFC2410C), NETWORK(0xFF2563EB), TOOLS(0xFF0F766E), SAFETY(0xFFDC2626), ACCOUNT(0xFF0369A1),
    PEOPLE(0xFFDB2777), SENSORS(0xFF4D7C0F), PAGES(0xFFA16207), APP(0xFF64748B),
}

/** Motion: three durations and one easing. Reduced motion (animations off in Android) makes everything instant. */
object Motion {
    const val T1 = 140
    const val T2 = 220
    const val T3 = 320
    val Easing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

    /** True when Android's animator duration scale is 0 (Remove animations / reduced motion). */
    @Composable
    fun reduced(): Boolean {
        val ctx = LocalContext.current
        return remember {
            runCatching { android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
        }
    }

    /** A tween of [ms] with the one easing, or a snap when motion is reduced. */
    @Composable
    fun <T> spec(ms: Int): FiniteAnimationSpec<T> = if (reduced()) snap() else tween(ms, easing = Easing)
}

/** Corner radii of the direction. */
object Radius {
    val card = RoundedCornerShape(16.dp)
    val button = RoundedCornerShape(14.dp)
    val field = RoundedCornerShape(12.dp)
    val segment = RoundedCornerShape(11.dp)
    val tile = RoundedCornerShape(8.dp)
    val sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val dialog = RoundedCornerShape(28.dp)
    val pill = RoundedCornerShape(50)
}

/** Type roles of the direction. Sizes in sp, so they follow the system font size. */
object Type {
    val largeTitle = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.W700, lineHeight = 38.sp, letterSpacing = (-0.01).em)
    val topBarTitle = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.W600, lineHeight = 22.sp)
    val bigValue = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.W700, lineHeight = 38.sp)
    val rowTitle = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.W500, lineHeight = 21.sp)
    val body = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.W400, lineHeight = 21.sp)
    val button = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.W600, lineHeight = 20.sp)
    val rowSub = TextStyle(fontSize = 13.5.sp, fontWeight = FontWeight.W400, lineHeight = 18.sp)
    val groupTitle = TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.W600, letterSpacing = 0.05.em, lineHeight = 16.sp)
    val tag = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.W700, letterSpacing = 0.02.em, lineHeight = 14.sp)
}

/** The theme chosen under You › Appearance and language: "" follows the phone, "light" or "dark". */
object ThemeChoice {
    private val state = androidx.compose.runtime.mutableStateOf(runCatching { dk.maarse.app.Node.prefs.theme }.getOrDefault(""))
    val value: String get() = state.value
    /** Changes and saves the theme choice. */
    fun set(v: String) { state.value = v; dk.maarse.app.Node.prefs.theme = v }
}

/** The app theme: the tokens for dark or light (the person's choice, else the system), mapped onto Material 3 for the older screens. */
@Composable
fun MaarseTheme(content: @Composable () -> Unit) {
    val system = isSystemInDarkTheme()
    val dark = when (ThemeChoice.value) { "dark" -> true; "light" -> false; else -> system }
    val p = remember(dark) { MaarseColors(if (dark) Tokens.DARK else Tokens.LIGHT, dark) }
    val scheme = if (dark) darkColorScheme(
        primary = p.accent, onPrimary = p.onAccent,
        primaryContainer = p.accentContainer, onPrimaryContainer = p.text,
        secondary = p.accent, onSecondary = p.onAccent,
        secondaryContainer = p.accentContainer, onSecondaryContainer = p.text,
        tertiary = p.warn, tertiaryContainer = p.warnContainer, onTertiaryContainer = p.text,
        background = p.bg, onBackground = p.text,
        surface = p.bg, onSurface = p.text,
        surfaceVariant = p.surface2, onSurfaceVariant = p.textSub,
        surfaceContainerLowest = p.bg, surfaceContainerLow = p.surface,
        surfaceContainer = p.surface, surfaceContainerHigh = p.surface2, surfaceContainerHighest = p.surface3,
        surfaceBright = p.surface2, surfaceDim = p.bg,
        inverseSurface = p.text, inverseOnSurface = p.bg, inversePrimary = Color(Tokens.LIGHT.accent),
        outline = Color(0xFF52625B), outlineVariant = p.line,
        error = p.bad, onError = p.onAccent, errorContainer = p.badContainer, onErrorContainer = p.text,
        scrim = Color(0xFF000000),
    ) else lightColorScheme(
        primary = p.accent, onPrimary = p.onAccent,
        primaryContainer = p.accentContainer, onPrimaryContainer = p.text,
        secondary = p.accent, onSecondary = p.onAccent,
        secondaryContainer = p.accentContainer, onSecondaryContainer = p.text,
        tertiary = p.warn, tertiaryContainer = p.warnContainer, onTertiaryContainer = p.text,
        background = p.bg, onBackground = p.text,
        surface = p.bg, onSurface = p.text,
        surfaceVariant = p.surface2, onSurfaceVariant = p.textSub,
        surfaceContainerLowest = p.surface, surfaceContainerLow = p.surface,
        surfaceContainer = p.surface, surfaceContainerHigh = p.surface2, surfaceContainerHighest = p.surface3,
        surfaceBright = p.surface, surfaceDim = p.surface2,
        inverseSurface = p.text, inverseOnSurface = p.bg, inversePrimary = Color(Tokens.DARK.accent),
        outline = Color(0xFF7D8C85), outlineVariant = p.line,
        error = p.bad, onError = Color.White, errorContainer = p.badContainer, onErrorContainer = p.text,
        scrim = Color(0xFF000000),
    )
    // The status and navigation bar icons follow the chosen theme, not only the phone's.
    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) androidx.compose.runtime.SideEffect {
        (view.context as? android.app.Activity)?.window?.let { w ->
            androidx.core.view.WindowCompat.getInsetsController(w, view).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
        }
    }
    CompositionLocalProvider(LocalPalette provides p) {
        // Material's own parts take the mockup's rounding: fields 12 dp, chips round, cards as the app's cards.
        val shapes = androidx.compose.material3.Shapes(extraSmall = Radius.field, small = Radius.pill, medium = Radius.card, large = Radius.card)
        MaterialTheme(colorScheme = scheme, shapes = shapes, content = content)
    }
}

/**
 * The fill of a control that sits straight on the page background (search field, pill, message field, chat tile):
 * surface2 in the dark theme, white surface in the light one, where surface2 would vanish against the background.
 */
val MaarseColors.field: Color get() = if (dark) surface2 else surface
