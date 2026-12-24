package dk.maarse.app.ui

import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangedIgnoreConsumed
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.CallMade
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.SignalWifiOff
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text as RawText
import dk.maarse.app.Conn
import dk.maarse.app.Mode
import dk.maarse.app.Node
import dk.maarse.app.tr
import kotlinx.coroutines.delay

// ---------- avatars ----------

private val AVATAR_LIGHT = listOf(0xFF3B6EA8, 0xFF4A6B8A, 0xFFB5651D, 0xFF2E7D8C, 0xFF556B2F, 0xFF9C4A6E, 0xFF2F7D5B, 0xFF7A5C2E)
private val AVATAR_DARK = listOf(0xFF2F6AA0, 0xFF4E6E8C, 0xFFB0602A, 0xFF2D7F8D, 0xFF5E7A2E, 0xFFA04C74, 0xFF2E7F5E, 0xFF84612D)

/** The avatar colour for a conversation: the same everywhere for one address. */
@Composable
fun avatarColor(key: String): Color {
    val list = if (Palette.c.dark) AVATAR_DARK else AVATAR_LIGHT
    return Color(list[(key.hashCode() and 0x7fffffff) % list.size])
}

/** The colour of a sender's name above a message: the avatar colour, lightened in the dark theme so it reads on a bubble. */
@Composable
fun senderColor(key: String): Color = avatarColor(key).let { if (Palette.c.dark) androidx.compose.ui.graphics.lerp(it, Color.White, 0.45f) else it }

/** One or two letters for an avatar: "#" for a channel, "?" when there is nothing to take them from. */
fun initials(title: String): String {
    val t = title.trim().removePrefix("~")
    if (t.startsWith("#")) return "#"
    val words = t.split(' ', '·', '-').filter { it.isNotBlank() }
    return when {
        words.isEmpty() -> "?"
        words.size == 1 -> words[0].take(1).uppercase()
        else -> (words[0].take(1) + words[1].take(1)).uppercase()
    }
}

/** A person: a round avatar with initials in the address's colour. A "#name" title draws a channel tile instead. */
@Composable
fun Avatar(title: String, key: String, size: Dp = 48.dp) {
    if (title.trim().startsWith("#")) { ConvTile(Icons.Outlined.Tag, size); return }
    Box(
        Modifier.size(size).clip(CircleShape).background(avatarColor(key)),
        contentAlignment = Alignment.Center,
    ) {
        RawText(initials(avatarTitle(title)), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = (size.value * 0.38f).sp, maxLines = 1)
    }
}

/** A channel or group: a rounded square on surface2 with its icon (people are round). */
@Composable
fun ConvTile(icon: ImageVector, size: Dp = 48.dp, meshcore: Boolean = false) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(if (meshcore) Palette.c.meshcoreContainer else Palette.c.field),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, Modifier.size(size * 0.46f), tint = if (meshcore) Palette.c.meshcore else Palette.c.text) }
}

// ---------- the connection ----------

/** The name of a connection mode as shown on screen. */
fun modeName(m: Mode) = when (m) {
    Mode.PHONE -> "Phone node"
    Mode.BLE -> "Radio over Bluetooth"
    Mode.REMOTE -> "Home computer"
    Mode.SERVER -> "Server on this phone"
}

/** What is wrong with the connection, as (title, sentence), or null when all is fine. */
@Composable
fun connectionProblem(): Pair<String, String>? {
    val c by Node.conn.collectAsState()
    val off by Node.offline.collectAsState()
    val why by Node.offlineWhy.collectAsState()
    return when {
        c.state == Conn.State.OFF -> "Not connected" to "Tap to choose how this phone connects."
        c.state == Conn.State.CONNECTING -> "Connecting…" to c.text
        off -> "No connection" to why
        else -> null
    }
}

/**
 * Shown only when something is wrong: not connected, connecting, or no way out (airplane mode, no internet, no
 * radio). Everything fine: nothing. An amber [Banner].
 */
@Composable
fun ConnectionBanner(onClick: () -> Unit) {
    val c by Node.conn.collectAsState()
    // Connecting takes a moment at every start: only a real problem gets the banner.
    if (c.state == Conn.State.CONNECTING) return
    val (title, _) = connectionProblem() ?: return
    SlimBanner(BannerKind.WARN, Icons.Outlined.SignalWifiOff, tr(title), tr(if (c.state == Conn.State.OFF) "Tap to connect" else "Tap to see why"), onClick = onClick)
}

/**
 * The one slim line above a list (Chats): an icon, the title in bold and a few words, and on the right either one
 * action (Acknowledge) or a chevron. Alarms are announced at once, the rest politely.
 */
@Composable
fun SlimBanner(kind: BannerKind, icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, action: String? = null, onAction: (() -> Unit)? = null, onClick: () -> Unit) {
    val p = Palette.c
    val (bg, fg) = when (kind) {
        BannerKind.ALARM -> p.badContainer to p.bad
        BannerKind.WARN -> p.warnContainer to p.warn
        BannerKind.INFO -> p.accentContainer to p.accent
    }
    Row(
        modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().heightIn(min = 48.dp).clip(Radius.field).background(bg)
            .semantics { liveRegion = if (kind == BannerKind.ALARM) LiveRegionMode.Assertive else LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClick = onClick).padding(start = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(fg.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(16.dp), tint = fg)
            }
            RawText(
                androidx.compose.ui.text.buildAnnotatedString {
                    pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold)); append(title); pop()
                    if (text.isNotEmpty()) append(" · $text")
                },
                Modifier.weight(1f), style = Type.rowSub, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (action == null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = p.textSub)
        }
        if (action != null && onAction != null) Box(
            Modifier.heightIn(min = 48.dp).background(fg).clickable(onClick = onAction).padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) { Text(action, style = Type.button, color = if (p.dark) p.onAccent else Color.White, maxLines = 1) }
    }
}

/** How we are connected, in a few words (the You page). */
@Composable
fun connectionSummary(): String {
    val c by Node.conn.collectAsState()
    val off by Node.offline.collectAsState()
    val stats by Node.stats.collectAsState()
    return buildString {
        append(tr(modeName(c.mode)))
        append(" · " + tr(when { c.state == Conn.State.OFF -> "not connected"; c.state == Conn.State.CONNECTING -> "connecting"; off -> "no connection"; else -> "online" }))
        if (c.state == Conn.State.ONLINE && c.mode == Mode.PHONE) stats[5]?.let { append(" · " + if (it == 1) tr("1 internet connection") else tr("{0} internet connections", it)) }
    }
}

// ---------- delivery ----------

/** A small icon for a sent message's state; the words come on tap. [onBubble] draws it on the green bubble of my own messages. */
@Composable
fun DeliveryIcon(status: String, channel: Boolean, onBubble: Boolean = false) {
    val p = Palette.c
    val quiet = if (onBubble) p.onAccent.copy(alpha = 0.72f) else p.textSub
    val (icon, tint, label) = when {
        status == "delivered" || status == "carried" -> Triple(Icons.Filled.DoneAll, if (onBubble) p.onAccent else p.accent, "Delivered")
        status == "mailbox" -> Triple(Icons.Filled.MailOutline, if (onBubble) p.onAccent else p.warn, "Waiting in a post office")
        status == "filebox" -> Triple(Icons.Filled.MailOutline, if (onBubble) p.onAccent else p.warn, "Kept by your device until they are reachable")
        status == "sent" -> Triple(Icons.Filled.Done, quiet, if (channel) "Sent" else "Sent, waiting for receipt")
        status == "held" -> Triple(Icons.Filled.Schedule, if (onBubble) p.onAccent else p.warn, "Not delivered yet · keep Må:rse running")
        status == "queued" -> Triple(Icons.Filled.Schedule, if (onBubble) p.onAccent else p.warn, "Waiting for a connection")
        status.startsWith("error") || status.startsWith("cancelled") -> Triple(Icons.Outlined.ErrorOutline, if (onBubble) p.onAccent else p.bad, status)
        else -> Triple(Icons.Filled.Schedule, quiet, "Sending")
    }
    Icon(icon, label, Modifier.size(15.dp), tint = tint)
}

// ---------- groups and rows ----------

/** A group's title: UPPERCASE, letter-spaced, lined up with the row text. */
@Composable
fun GroupTitle(t: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    RawText(tr(t).uppercase(), style = Type.groupTitle, color = if (color == Color.Unspecified) Palette.c.textSub else color,
        modifier = modifier.padding(start = 32.dp, end = 32.dp, top = 22.dp, bottom = 8.dp).semantics { heading() })
}

/** An inset card that holds rows. Dark: a lighter surface; light: white with a soft shadow. */
@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val light = !Palette.c.dark
    Column(
        modifier.padding(horizontal = 16.dp).fillMaxWidth()
            .then(if (light) Modifier.shadow(1.dp, Radius.card, ambientColor = Color(0x22000000), spotColor = Color(0x22000000)) else Modifier)
            .clip(Radius.card).background(Palette.c.surface),
        content = content,
    )
}

/** A divider between rows, starting where the text starts. */
@Composable
fun RowDivider(start: Dp = 16.dp) = HorizontalDivider(Modifier.padding(start = start), thickness = 1.dp, color = Palette.c.line)

/** What sits at the end of a [ListRow]. */
sealed interface Trailing {
    data object Chevron : Trailing
    /** A shortcut to another function's home (↗). */
    data object Shortcut : Trailing
    data object None : Trailing
    data class Value(val text: String) : Trailing
    data class Toggle(val checked: Boolean, val onChange: (Boolean) -> Unit) : Trailing
    data class Radio(val selected: Boolean) : Trailing
    class Custom(val content: @Composable () -> Unit) : Trailing
}

/** A small tag after a row title. */
enum class TagKind { MESHCORE, NEUTRAL, NEW, ADVANCED }

/** A small rounded tag in the colours of its kind. */
@Composable
fun TagPill(text: String, kind: TagKind = TagKind.NEUTRAL, modifier: Modifier = Modifier) {
    val p = Palette.c
    val (bg, fg) = when (kind) {
        TagKind.MESHCORE -> p.meshcoreContainer to p.meshcore
        TagKind.NEW -> p.accentContainer to p.accent
        TagKind.ADVANCED -> p.surface2 to p.textSub
        TagKind.NEUTRAL -> p.surface2 to p.textSub
    }
    Box(modifier.clip(Radius.pill).background(bg).padding(horizontal = 7.dp, vertical = 1.dp)) {
        Text(text, style = Type.tag, color = fg, maxLines = 1)
    }
}

/** The three states of a status dot. */
enum class Dot { OK, WARN, BAD }

/** A small round dot in the OK, warning or bad colour. */
@Composable
fun StatusDot(d: Dot, size: Dp = 8.dp) {
    val c = when (d) { Dot.OK -> Palette.c.ok; Dot.WARN -> Palette.c.warn; Dot.BAD -> Palette.c.bad }
    Box(Modifier.size(size).clip(CircleShape).background(c))
}

/**
 * The one row: a leading tile or avatar, a title, an optional subtitle (with a status dot), an optional tag and one
 * trailing element. The whole row is the touch target; it grows with the font size and never clips.
 * [raw] = the title is a name people wrote (not translated).
 */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    sub: String? = null,
    leading: (@Composable () -> Unit)? = null,
    tag: Pair<String, TagKind>? = null,
    dot: Dot? = null,
    trailing: Trailing = Trailing.Chevron,
    raw: Boolean = false,
    enabled: Boolean = true,
    titleColor: Color = Color.Unspecified,
    onClick: (() -> Unit)? = null,
) {
    val p = Palette.c
    val click = when {
        trailing is Trailing.Toggle -> Modifier.toggleable(trailing.checked, enabled = enabled, role = Role.Switch, onValueChange = trailing.onChange)
        trailing is Trailing.Radio && onClick != null -> Modifier.selectable(trailing.selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
        onClick != null -> Modifier.clickable(enabled = enabled, onClick = onClick)
        else -> Modifier
    }
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).then(click).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val c = if (!enabled) p.textMute else if (titleColor == Color.Unspecified) p.text else titleColor
                if (raw) RawText(title, Modifier.weight(1f, fill = false), style = Type.rowTitle, color = c)
                else Text(title, Modifier.weight(1f, fill = false), style = Type.rowTitle, color = c)
                tag?.let { TagPill(it.first, it.second) }
            }
            if (!sub.isNullOrEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                dot?.let { StatusDot(it, 7.dp) }
                Text(sub, style = Type.rowSub, color = if (enabled) p.textSub else p.textMute)
            }
        }
        when (trailing) {
            Trailing.Chevron -> if (onClick != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = p.textSub)
            Trailing.Shortcut -> Icon(Icons.AutoMirrored.Outlined.CallMade, "Shortcut", Modifier.size(18.dp), tint = p.textSub)
            Trailing.None -> {}
            is Trailing.Value -> Text(trailing.text, style = Type.body, color = p.textSub, maxLines = 1)
            is Trailing.Toggle -> Switch(trailing.checked, null, enabled = enabled, colors = SwitchDefaults.colors(
                checkedTrackColor = p.accent, checkedThumbColor = p.onAccent, uncheckedTrackColor = p.surface3, uncheckedBorderColor = p.surface3, uncheckedThumbColor = p.textSub))
            is Trailing.Radio -> RadioButton(trailing.selected, null, enabled = enabled, colors = RadioButtonDefaults.colors(selectedColor = p.accent, unselectedColor = p.textSub))
            is Trailing.Custom -> trailing.content()
        }
    }
}

/** The older group row (title, subtitle, chevron), now drawn as a [ListRow]. */
@Composable
fun GroupRow(label: String, sub: String? = null, last: Boolean = false, leading: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    ListRow(label, sub = sub, leading = leading, onClick = onClick)
    if (!last) RowDivider(if (leading != null) 60.dp else 16.dp)
}

/** A 30 dp rounded square with an icon: coloured by [category] on the You front page and in search, else neutral. */
@Composable
fun Tile(icon: ImageVector, category: Category? = null, meshcore: Boolean = false, size: Dp = 30.dp, danger: Boolean = false) {
    val p = Palette.c
    val bg = when { danger -> p.badContainer; meshcore -> p.meshcoreContainer; category != null -> Color(category.color); else -> p.surface2 }
    val fg = when { danger -> p.bad; meshcore -> p.meshcore; category != null -> Color.White; else -> p.text }
    Box(Modifier.size(size).clip(Radius.tile).background(bg), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size * 0.6f), tint = fg)
    }
}

/** A rounded card on the page background. */
@Composable
fun Card2(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val light = !Palette.c.dark
    Column(
        modifier.padding(horizontal = 16.dp).fillMaxWidth()
            .then(if (light) Modifier.shadow(1.dp, Radius.card, ambientColor = Color(0x22000000), spotColor = Color(0x22000000)) else Modifier)
            .clip(Radius.card).background(Palette.c.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

// ---------- banner and prerequisite line ----------

/** The three kinds of banner: alarm, warning and information. */
enum class BannerKind { ALARM, WARN, INFO }

/**
 * One line at the top of a screen (at most one per screen): an icon, a title, one sentence and, optionally, one
 * action button. A tap on the banner opens the fix. Alarms are announced at once, the rest politely.
 */
@Composable
fun Banner(
    kind: BannerKind, icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier,
    raw: Boolean = false, action: String? = null, onAction: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val p = Palette.c
    val (bg, fg, iconBg) = when (kind) {
        BannerKind.ALARM -> Triple(p.badContainer, p.text, p.bad)
        BannerKind.WARN -> Triple(p.warnContainer, p.text, p.warn)
        BannerKind.INFO -> Triple(p.accentContainer, p.text, p.accent)
    }
    // With a large system font the button goes under the text, so the text keeps the width.
    val big = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f
    val stacked = big && action != null && onAction != null
    val lines = if (big) 4 else 2
    Row(
        modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().heightIn(min = 64.dp).clip(Radius.card).background(bg)
            .clickable(onClick = onClick)
            .semantics { liveRegion = if (kind == BannerKind.ALARM) LiveRegionMode.Assertive else LiveRegionMode.Polite }
            .padding(start = 12.dp, end = if (action != null && !stacked) 8.dp else 14.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(iconBg), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(18.dp), tint = if (p.dark) p.onAccent else Color.White)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            if (raw) RawText(title, style = Type.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = fg, maxLines = lines, overflow = TextOverflow.Ellipsis)
            else Text(title, style = Type.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = fg, maxLines = lines, overflow = TextOverflow.Ellipsis)
            if (text.isNotEmpty()) {
                if (raw) RawText(text, style = Type.rowSub, color = p.textSub, maxLines = lines, overflow = TextOverflow.Ellipsis)
                else Text(text, style = Type.rowSub, color = p.textSub, maxLines = lines, overflow = TextOverflow.Ellipsis)
            }
            if (stacked) Box(
                Modifier.padding(top = 6.dp).heightIn(min = 48.dp).clip(Radius.button).background(iconBg).clickable(onClick = onAction!!).padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) { Text(action!!, style = Type.button, color = if (p.dark) p.onAccent else Color.White, maxLines = 1) }
        }
        if (action != null && onAction != null && !stacked) Box(
            Modifier.heightIn(min = 48.dp).clip(Radius.button).background(iconBg).clickable(onClick = onAction).padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) { Text(action, style = Type.button, color = if (p.dark) p.onAccent else Color.White, maxLines = 1) }
    }
}

/** A slim line inside a page: "The radio is not connected · Connect radio". The button fixes it. */
@Composable
fun PrerequisiteLine(text: String, action: String, onAction: () -> Unit, modifier: Modifier = Modifier) {
    val p = Palette.c
    Row(
        modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(Radius.field).background(p.warnContainer).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(Dot.WARN)
        Spacer(Modifier.width(10.dp))
        Text(text, Modifier.weight(1f).padding(vertical = 10.dp), style = Type.rowSub, color = p.text)
        Box(Modifier.heightIn(min = 48.dp).clip(Radius.field).clickable(onClick = onAction).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
            Text(action, style = Type.button, color = p.accent, maxLines = 1)
        }
    }
}

// ---------- status hero and why ----------

/**
 * The top of a status page: the state as a picture or a big value, a one-line state chip and at most one primary
 * action. No frame and no explaining text (that goes in a [WhyCard]).
 */
@Composable
fun StatusHero(
    state: String, dot: Dot, modifier: Modifier = Modifier, value: String? = null, unit: String? = null,
    action: String? = null, actionDanger: Boolean = false, onAction: (() -> Unit)? = null, onTap: (() -> Unit)? = null,
    picture: (@Composable () -> Unit)? = null,
) {
    val p = Palette.c
    Column(
        modifier.fillMaxWidth().then(if (onTap != null) Modifier.clickable(onClick = onTap) else Modifier).padding(horizontal = 16.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        picture?.invoke()
        if (value != null) Row(verticalAlignment = Alignment.Bottom) {
            RawText(value, style = Type.bigValue.copy(fontSize = 40.sp, lineHeight = 46.sp), color = p.text)
            unit?.let { RawText(" " + tr(it), style = Type.rowTitle, color = p.textSub, modifier = Modifier.padding(bottom = 6.dp)) }
        }
        Row(
            Modifier.clip(Radius.pill).background(p.surface2).padding(horizontal = 12.dp, vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusDot(dot)
            Text(state, style = Type.rowSub.copy(fontWeight = FontWeight.SemiBold), color = p.text, maxLines = 2)
        }
        if (action != null && onAction != null) {
            if (actionDanger) PrimaryButton(action, onAction, color = p.bad) else PrimaryButton(action, onAction)
        }
    }
}

/** A folded explanation: "Why?" with a short text and, when open, an optional diagram. */
@Composable
fun WhyCard(text: String, title: String = "Why?", modifier: Modifier = Modifier, diagram: (@Composable () -> Unit)? = null) {
    var open by remember { mutableStateOf(false) }
    val p = Palette.c
    // Mockup: a filled green ? circle, and an arrow that points right and turns down when open.
    val turn by animateFloatAsState(if (open) 90f else 0f, Motion.spec(Motion.T2), label = "why")
    Column(modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(Radius.card).background(p.surface)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(open, role = Role.Button) { open = it }.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(30.dp).clip(CircleShape).background(p.accent), contentAlignment = Alignment.Center) {
                Text("?", style = Type.rowTitle.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), color = p.onAccent)
            }
            Text(title, Modifier.weight(1f), style = Type.rowTitle, color = p.text)
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, if (open) "Fold in" else "Fold out", Modifier.rotate(turn), tint = p.textSub)
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                diagram?.invoke()
                Text(text, style = Type.body, color = p.textSub)
            }
        }
    }
}

// ---------- buttons, destructive actions and undo ----------

/** The primary action: filled green, 52 dp high, full width. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Color.Unspecified) {
    val p = Palette.c
    val bg = if (!enabled) p.surface3 else if (color == Color.Unspecified) p.accent else color
    val fg = if (!enabled) p.textMute else if (color == Color.Unspecified) p.onAccent else if (p.dark) p.onAccent else Color.White
    Box(
        modifier.fillMaxWidth().heightIn(min = 52.dp).clip(Radius.button).background(bg).clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Type.button.copy(fontSize = 16.sp), color = fg, maxLines = 2) }
}

/** A secondary action: outlined in the line colour, 52 dp high. */
@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val p = Palette.c
    Box(
        modifier.fillMaxWidth().heightIn(min = 52.dp).clip(Radius.button).border(BorderStroke(1.dp, p.line), Radius.button)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Type.button.copy(fontSize = 16.sp), color = if (enabled) p.accent else p.textMute, maxLines = 2) }
}

/** Delete, remove, forget, leave, log out: a red outlined button with a trash icon and the verb. */
@Composable
fun DestructiveButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = Palette.c
    Row(
        modifier.padding(horizontal = 16.dp).fillMaxWidth().heightIn(min = 52.dp).clip(Radius.button).border(BorderStroke(1.5.dp, p.bad), Radius.button)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Outlined.DeleteOutline, null, Modifier.size(20.dp), tint = p.bad)
        Spacer(Modifier.width(8.dp))
        Text(text, style = Type.button.copy(fontSize = 16.sp), color = p.bad, maxLines = 2)
    }
}

/**
 * The confirm dialog of a destructive action: a red icon, the title ("Delete Coffee?"), the consequence in one or two
 * sentences, Cancel and the red verb. [rawTitle] for a title that holds a name people wrote (already translated).
 */
@Composable
fun ConfirmDialog(title: String, text: String, verb: String, onConfirm: () -> Unit, onDismiss: () -> Unit, rawTitle: Boolean = false, icon: ImageVector = Icons.Outlined.DeleteOutline) {
    val p = Palette.c
    AppWindow(onDismiss) {
        Column(
            Modifier.fillMaxWidth().clip(Radius.dialog).background(if (p.dark) p.surface2 else p.surface).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Mockup: icon and title centred, the text, then text buttons on the right (Cancel, the red verb).
            Box(Modifier.size(44.dp).clip(CircleShape).background(p.badContainer).align(Alignment.CenterHorizontally), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(24.dp), tint = p.bad)
            }
            val ts = Type.topBarTitle.copy(fontSize = 20.sp, lineHeight = 26.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (rawTitle) RawText(title, Modifier.fillMaxWidth(), style = ts, color = p.text)
            else Text(title, Modifier.fillMaxWidth(), style = ts, color = p.text)
            Text(text, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), style = Type.body, color = p.textSub)
            @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
            androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)) {
                androidx.compose.material3.TextButton(onClick = onDismiss, Modifier.heightIn(min = 48.dp)) { Text("Cancel", style = Type.button, color = p.accent) }
                androidx.compose.material3.TextButton(onClick = { onConfirm(); onDismiss() }, Modifier.heightIn(min = 48.dp)) { Text(verb, style = Type.button, color = p.bad) }
            }
        }
    }
}

/** The result line after an action, with "Undo" for 5 seconds where the action can be undone. Shown by [UndoHost]. */
object UndoBar {
    class Item(val text: String, val undo: (() -> Unit)?, val id: Long = System.nanoTime())
    var item by mutableStateOf<Item?>(null)
        private set
    /** [text] is English (translated when shown). */
    fun show(text: String, undo: (() -> Unit)? = null) { item = Item(text, undo) }
    /** Takes the line away. */
    fun hide() { item = null }
}

/** Where [UndoBar] lines appear: at the bottom of the screen, above the navigation bar. */
@Composable
fun UndoHost(modifier: Modifier = Modifier) {
    val item = UndoBar.item
    LaunchedEffect(item?.id) { if (item != null) { delay(5_000); if (UndoBar.item?.id == item.id) UndoBar.hide() } }
    val p = Palette.c
    AnimatedVisibility(item != null, modifier, enter = fadeIn(Motion.spec(Motion.T2)) + slideInVertically(Motion.spec(Motion.T2)) { it / 2 },
        exit = fadeOut(Motion.spec(Motion.T2)) + slideOutVertically(Motion.spec(Motion.T2)) { it / 2 }) {
        val shown = item ?: return@AnimatedVisibility
        Row(
            Modifier.navigationBarsPadding().padding(16.dp).fillMaxWidth().heightIn(min = 52.dp).clip(Radius.button).background(p.text)
                .semantics { liveRegion = LiveRegionMode.Polite }.padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(shown.text, Modifier.weight(1f).padding(vertical = 12.dp), style = Type.body, color = p.bg)
            shown.undo?.let { u ->
                Box(Modifier.heightIn(min = 48.dp).clip(Radius.field).clickable { u(); UndoBar.hide() }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                    Text("Undo", style = Type.button, color = if (p.dark) Color(Tokens.LIGHT.accent) else Color(Tokens.DARK.accent))
                }
            }
        }
    }
}

// ---------- reachability: the shared building blocks (rule 21 of docs/design/android-design-direction.md) ----------

/**
 * The body of a full screen: at least [minHeight] tall (so it fills the space and content can sit in the middle) and
 * scrolling when its content is taller than that. Never give such a body a fixed height or `fillMaxHeight()`.
 */
@Composable
fun Modifier.reachableBody(minHeight: Dp): Modifier = this.heightIn(min = minHeight).verticalScroll(rememberScrollState())

/**
 * The ONE inset set every pinned bottom bar uses: the union of the system bars, the tappable elements (the three-button
 * navigation bar, 48 dp), the display cut-out and the keyboard, so the bar is cleared whatever the Android version or
 * the maker's navigation (gesture bar 24 dp, three buttons 48 dp, a taskbar) reports. See [SafeInsets] for the arithmetic.
 */
val safeInsets: WindowInsets @Composable get() =
    WindowInsets.safeDrawing.union(WindowInsets.systemBars).union(WindowInsets.tappableElement).union(WindowInsets.displayCutout).union(LocalWindowOverlap.current.insets)

/** [safeInsets] reduced to what a bottom bar needs. */
val bottomBarInsets: WindowInsets @Composable get() = safeInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)

/** What a bottom bar needs so it is never hidden: above the navigation bar and the keyboard, clear of a cut-out at the sides. Consumes the insets, so nesting never applies them twice. */
@Composable
fun Modifier.aboveSystemBars(): Modifier = this.windowInsetsPadding(bottomBarInsets)

/** The inset arithmetic behind [bottomBarInsets], in plain numbers so it is tested without a device. */
object SafeInsets {
    /** Space a pinned bottom bar needs under it: the largest of the sources, never their sum (they overlap on screen). */
    fun bottom(navigationBar: Int, tappable: Int, keyboard: Int, cutout: Int = 0): Int = maxOf(navigationBar, tappable, keyboard, cutout, 0)
    /** Top edge of a bar of [barHeight] pinned above the bottom inset. */
    fun barTop(windowHeight: Int, bottomInset: Int, barHeight: Int): Int = windowHeight - bottomInset - barHeight
}

/**
 * The shared frame of a full screen (a dialog screen, a guide step, a board): [topBar] stays on top clear of the status
 * bar and a cut-out, the [content] fills the height when it fits and scrolls when it does not, and [bottomBar] (the
 * primary action) stays visible above the navigation bar and the keyboard. Large fonts and small windows only make the
 * body scroll; nothing is cut off. [bodyHeight] receives the height the body has before it scrolls, for fixed-aspect content.
 */
@Composable
fun ReachScaffold(
    modifier: Modifier = Modifier,
    background: Color = Palette.c.bg,
    topBar: @Composable () -> Unit = {},
    bottomBar: (@Composable ColumnScope.() -> Unit)? = null,
    scrollBody: Boolean = true,
    content: @Composable ColumnScope.(bodyHeight: Dp) -> Unit,
) {
    Column(modifier.fillMaxSize().background(background).windowInsetsPadding(safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        topBar()
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val h = maxHeight
            // scrollBody = false only for a body that handles its own gestures (a zoomable picture): it gets exactly the free height.
            if (scrollBody) Column(Modifier.fillMaxWidth().reachableBody(h)) { content(h) }
            else Column(Modifier.fillMaxSize()) { content(h) }
        }
        if (bottomBar != null) Column(Modifier.fillMaxWidth().aboveSystemBars(), content = bottomBar)
        else Spacer(Modifier.windowInsetsPadding(bottomBarInsets))
    }
}

/**
 * The frame of a board game, the way Wordfeud lays it out: [topBar] and [header] (the players, the scores, whose turn) stay
 * fixed at the top, the [dock] (status text, the tile rack, the action buttons) is pinned at the bottom above the navigation bar
 * and the keyboard, and the [board] takes ALL the height that is left (it is given that height and centres itself in it).
 *
 * Only when the window is too small for the header, a board of at least [minBoardHeight] and the dock does the whole body scroll,
 * with the dock after the board: the last resort of rule 21, so no button is ever out of reach. A drag that starts on the board
 * never scrolls the body: [holdDrags] keeps it (a zoomable board pans with it, see ZoomBox).
 */
@Composable
fun GameScaffold(
    modifier: Modifier = Modifier,
    background: Color = Palette.c.bg,
    topBar: @Composable () -> Unit = {},
    minBoardHeight: Dp = 220.dp,
    header: @Composable ColumnScope.() -> Unit = {},
    dock: (@Composable ColumnScope.() -> Unit)? = null,
    board: @Composable (height: Dp) -> Unit,
) {
    Column(modifier.fillMaxSize().background(background).windowInsetsPadding(safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        topBar()
        // The body stops above the navigation bar and the keyboard (safe insets), so nothing in it, scrolled or pinned, can end up under them.
        Box(Modifier.weight(1f).fillMaxWidth().aboveSystemBars()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val available = constraints.maxHeight
            val minBoard = with(androidx.compose.ui.platform.LocalDensity.current) { minBoardHeight.roundToPx() }
            androidx.compose.ui.layout.Layout(
                content = {
                    Column(Modifier.fillMaxWidth(), content = header)
                    BoxWithConstraints(Modifier.fillMaxSize().holdDrags()) { board(maxHeight) }
                    Column(Modifier.fillMaxWidth()) { dock?.invoke(this) }
                },
                // Taller than the window only when it must be; then it scrolls (the scroll modifier hands the layout unbounded height).
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            ) { measurables, c ->
                val w = c.maxWidth
                val loose = androidx.compose.ui.unit.Constraints(minWidth = w, maxWidth = w)
                val head = measurables[0].measure(loose)
                val foot = measurables[2].measure(loose)
                val boardH = maxOf(minBoard, available - head.height - foot.height)
                val mid = measurables[1].measure(androidx.compose.ui.unit.Constraints.fixed(w, boardH))
                val total = head.height + boardH + foot.height
                layout(w, total) { head.place(0, 0); mid.place(0, head.height); foot.place(0, total - foot.height) }
            }
        }
        }
    }
}

/**
 * A drag that starts on the content is the content's: once a finger has moved past the touch slop, its movement is taken
 * (consumed) so a scrolling parent never starts to scroll under it, and two fingers always count. Children that handle drags
 * themselves (a lifted tile, a chess piece) are served first because they sit lower in the tree; a tap still reaches its target
 * because nothing is taken before the slop. A zoomable board (ZoomBox) does its own pan and pinch and needs none of this.
 */
fun Modifier.holdDrags(): Modifier = this.pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var moved = Offset.Zero
        var held = false
        do {
            val event = awaitPointerEvent()
            // A child took the movement (its own drag): it is theirs.
            if (event.changes.any { it.isConsumed && it.pressed && it.positionChangedIgnoreConsumed() }) return@awaitEachGesture
            if (!held) {
                moved += event.calculatePan()
                if (event.changes.count { it.pressed } > 1 || moved.getDistance() > viewConfiguration.touchSlop) held = true
            }
            if (held) event.changes.forEach { if (it.positionChangedIgnoreConsumed()) it.consume() }
        } while (event.changes.any { it.pressed })
    }
}

// ---------- sheets ----------

/** A bottom sheet: grab handle, title, close button and the content. [Sheet] and [BareSheet] are the only users of ModalBottomSheet (ReachabilityRulesTest). */
@Composable
fun Sheet(title: String, onDismiss: () -> Unit, rawTitle: Boolean = false, scroll: Boolean = true, trailing: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    SheetShell(onDismiss) { SheetContent(title, onDismiss, rawTitle, scroll, trailing, content) }
}

/** A sheet whose content draws its own header: it only gets the shell, the scrolling and the safe insets (navigation bar, keyboard). */
@Composable
fun BareSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    SheetShell(onDismiss) { Column(Modifier.weight(1f, fill = false).aboveSystemBars().verticalScroll(rememberScrollState()).padding(bottom = 24.dp), content = content) }
}

/** The shell of both sheets: a modal bottom sheet that opens fully, under the status bar, with a grab handle. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SheetShell(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val p = Palette.c
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // A tall sheet stops under the status bar.
        modifier = Modifier.statusBarsPadding(),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = Radius.sheet,
        containerColor = if (p.dark) p.surface else p.bg,
        dragHandle = { Box(Modifier.padding(top = 10.dp, bottom = 4.dp).size(36.dp, 4.dp).clip(Radius.pill).background(p.surface3)) },
        content = content,
    )
}

/** The inside of [Sheet] without its window (a layout test renders it at any window size): title row on top, the body scrolls, clear of the navigation bar and the keyboard. */
@Composable
internal fun ColumnScope.SheetContent(title: String, onDismiss: () -> Unit, rawTitle: Boolean, scroll: Boolean, trailing: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val p = Palette.c
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (rawTitle) RawText(title, Modifier.weight(1f), style = Type.topBarTitle.copy(fontSize = 20.sp, lineHeight = 26.sp), color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        else Text(title, Modifier.weight(1f), style = Type.topBarTitle.copy(fontSize = 20.sp, lineHeight = 26.sp), color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        trailing()
        IconButton(onClick = onDismiss, Modifier.size(48.dp)) {
            Box(Modifier.size(32.dp).clip(CircleShape).background(p.surface2), contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Close, "Close", Modifier.size(18.dp), tint = p.textSub) }
        }
    }
    Column(
        Modifier.weight(1f, fill = false).aboveSystemBars().then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = content,
    )
}

/**
 * The one way to change a value: tap its row, change it here, press Save (the PC client shows the same in a dialog).
 * [warning] sits above the fields, in plain words, when a wrong value can do harm.
 */
@Composable
fun EditSheet(title: String, onDismiss: () -> Unit, warning: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val p = Palette.c
    Sheet(title, onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (warning != null) Text(warning, Modifier.fillMaxWidth().clip(Radius.field).background(p.badContainer).padding(12.dp), style = Type.body, color = p.text)
            content()
        }
    }
}

// ---------- top bars ----------

/**
 * The top of a tab's root: a large title that shrinks into the bar when the list is scrolled ([collapsed]), with the
 * bar turning to a frosted surface and a hairline. [actions] are icon buttons (search, + …).
 */
@Composable
fun RootTopBar(title: String, collapsed: Boolean, actions: @Composable RowScope.() -> Unit = {}) {
    val p = Palette.c
    val t by animateFloatAsState(if (collapsed) 1f else 0f, Motion.spec(Motion.T2), label = "bar")
    Column(Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.lerp(p.bg, p.surface, 0.6f * t))) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val size = 32f - (32f - 17f) * t
            Text(title, Modifier.weight(1f).semantics { heading() }, style = Type.largeTitle.copy(fontSize = size.sp, lineHeight = (size + 6).sp),
                color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            actions()
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.line.copy(alpha = t)))
    }
}

/** The top bar of a sub-page: back, a title and optional actions. */
@Composable
fun SubTopBar(title: String, onBack: () -> Unit, raw: Boolean = false, actions: @Composable RowScope.() -> Unit = {}) {
    val p = Palette.c
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = p.text) }
        if (raw) RawText(title, Modifier.weight(1f).padding(start = 4.dp), style = Type.topBarTitle, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        else Text(title, Modifier.weight(1f).padding(start = 4.dp), style = Type.topBarTitle, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

/** An icon button in a top bar: 48 dp, icon in the text colour, optional small badge dot. */
@Composable
fun BarIcon(icon: ImageVector, label: String, onClick: () -> Unit, tint: Color = Color.Unspecified) {
    IconButton(onClick = onClick, Modifier.size(48.dp)) { Icon(icon, label, tint = if (tint == Color.Unspecified) Palette.c.text else tint) }
}

/** A top bar action with its name under the icon, where the icon alone does not say what it does. */
@Composable
fun BarLabelled(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(Modifier.clip(Radius.field).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(icon, null, tint = Palette.c.text)
        Text(label, style = Type.tag, color = Palette.c.textSub, maxLines = 1)
    }
}

/** The bell used in alarm banners. */
val AlarmIcon: ImageVector get() = Icons.Outlined.NotificationsActive
