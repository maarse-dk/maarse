package dk.maarse.app.ui

import androidx.compose.foundation.background
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text as RawText
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import dk.maarse.app.Pages
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.maarse.app.tr

/**
 * Shared building blocks of the "Mesh native" design (redesign C).
 * MeshCore is only ever a marker: a small tag, a section title, a badge. It never recolours a screen.
 * Amber means "waiting" and red means "act"; MeshCore uses its own violet so the meanings never collide.
 */
object Mc {
    private val onContainerLight = Color(0xFF1F1A5C)
    private val onContainerDark = Color(0xFFE4E0FF)
    val color: Color @Composable get() = Palette.c.meshcore
    val container: Color @Composable get() = Palette.c.meshcoreContainer
    val onContainer: Color @Composable get() = if (Palette.c.dark) onContainerDark else onContainerLight
    /** Text on a solid MeshCore badge. */
    val onColor: Color @Composable get() = if (Palette.c.dark) Color(0xFF1C1650) else Color.White
}

/** The small "MeshCore" marker next to a row, a node or a section title. */
@Composable
fun NetworkTag(label: String = "MeshCore", modifier: Modifier = Modifier) {
    Box(modifier.clip(Radius.pill).background(Mc.container).padding(horizontal = 7.dp, vertical = 1.dp)) {
        RawText(tr(label), color = Mc.color, style = Type.tag, maxLines = 1)
    }
}

/** An unread counter. `meshcore` uses the MeshCore marker colour instead of the primary green. */
@Composable
fun CountBadge(n: Int, meshcore: Boolean = false) {
    val bg = if (meshcore) Mc.color else Palette.c.accent
    val fg = if (meshcore) Mc.onColor else Palette.c.onAccent
    Box(Modifier.heightIn(min = 22.dp).widthIn(min = 22.dp).clip(CircleShape).background(bg).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
        RawText(if (n > 99) "99+" else "$n", color = fg, style = Type.tag.copy(fontSize = 12.sp))
    }
}

/** A section title in a list; `meshcore` adds the MeshCore tag after it. */
@Composable
fun SectionLabel(text: String, meshcore: Boolean = false, modifier: Modifier = Modifier) {
    Row(modifier.padding(start = 32.dp, end = 16.dp, top = 22.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RawText(tr(text).uppercase(), style = Type.groupTitle, color = if (meshcore) Mc.color else Palette.c.textSub)
        if (meshcore) Text("separate radio network", style = MaterialTheme.typography.labelSmall, color = Palette.c.textSub)
    }
}

/** Four signal bars from a signal-to-noise value in dB (null = unknown, drawn empty). */
@Composable
fun SignalBars(snr: Int?, modifier: Modifier = Modifier) {
    val on = when { snr == null -> 0; snr >= 8 -> 4; snr >= 4 -> 3; snr >= 0 -> 2; snr > -12 -> 1; else -> 0 }
    Row(modifier.height(14.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        listOf(5, 8, 11, 14).forEachIndexed { i, h ->
            Box(Modifier.width(4.dp).height(h.dp).clip(RoundedCornerShape(1.dp)).background(if (i < on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant))
        }
    }
}

/** The mockup's signal badge: bars and the value ("+6 dB") in a pill, green, amber or red by how good it is; "not heard" without a value. */
@Composable
fun SignalBadge(snr: Int?, modifier: Modifier = Modifier, none: String = "not heard") {
    val p = Palette.c
    val c = when { snr == null -> p.textSub; snr >= 0 -> p.ok; snr > -8 -> p.warn; else -> p.bad }
    Row(modifier.clip(Radius.pill).background(c.copy(alpha = 0.16f)).padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        if (snr != null) {
            val on = when { snr >= 8 -> 4; snr >= 4 -> 3; snr >= 0 -> 2; snr > -12 -> 1; else -> 0 }
            Row(Modifier.height(11.dp), horizontalArrangement = Arrangement.spacedBy(1.5.dp), verticalAlignment = Alignment.Bottom) {
                listOf(4, 6, 8, 11).forEachIndexed { i, h -> Box(Modifier.width(3.dp).height(h.dp).clip(RoundedCornerShape(1.dp)).background(if (i < on) c else c.copy(alpha = 0.3f))) }
            }
            // Simple view: plain words; the dB number is for the Advanced view.
            RawText(if (SettingsView.advanced) (if (snr > 0) "+" else "") + tr("{0} dB", snr) else tr(signalWord(snr)), style = Type.tag, color = c)
        } else RawText(tr(none), style = Type.tag, color = c)
    }
}

/** A segmented control with equal parts, e.g. Phone | Radio | Both. Same as [SegmentedControl]. */
@Composable
fun SegmentedTabs(items: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) =
    SegmentedControl(items, selected, onSelect, modifier)

/**
 * Two to four equal segments (each at least 48 dp) on a surface2 track; the selected one is filled green. A segment in
 * [disabled] is dimmed (no strikethrough); a tap on it shows why ([whyDisabled], English, translated when shown).
 * Read by TalkBack as a radio group.
 */
@Composable
fun SegmentedControl(
    items: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier,
    disabled: Set<Int> = emptySet(), whyDisabled: (Int) -> String = { "" },
) {
    val p = Palette.c
    Row(
        modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(Radius.field).background(p.field).padding(3.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        items.forEachIndexed { i, label ->
            val on = i == selected
            val off = i in disabled
            val bg by animateColorAsState(if (on && !off) p.accent else Color.Transparent, Motion.spec(Motion.T2), label = "seg")
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(Radius.segment).background(bg)
                    .selectable(on, role = Role.RadioButton) { if (off) UndoBar.show(whyDisabled(i).ifEmpty { "Not possible right now" }) else onSelect(i) }
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = Type.button, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = when { off -> p.textMute; on -> p.onAccent; else -> p.text },
                    )
            }
        }
    }
}

/** A rounded search field: filters as you type, with a clear button. */
@Composable
fun SearchField(
    query: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier,
    focus: Boolean = false, compact: Boolean = false,
) {
    val p = Palette.c
    val fr = remember { FocusRequester() }
    LaunchedEffect(focus) { if (focus) runCatching { fr.requestFocus() } }
    Row(
        modifier.then(if (compact) Modifier else Modifier.padding(horizontal = 16.dp, vertical = 4.dp)).fillMaxWidth().heightIn(min = 48.dp)
            .clip(Radius.field).background(p.field).padding(start = 12.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Search, null, Modifier.size(20.dp), tint = p.textSub)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text(placeholder, style = Type.body.copy(fontSize = 16.sp), color = p.textSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                // The whole 48 dp height takes the tap, not only the line of text (rule 21).
                query, onChange, Modifier.fillMaxWidth().heightIn(min = 48.dp).focusRequester(fr), singleLine = true,
                textStyle = Type.body.copy(fontSize = 16.sp, color = p.text), cursorBrush = SolidColor(p.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                decorationBox = { inner -> Box(contentAlignment = Alignment.CenterStart) { inner() } },
            )
        }
        if (query.isNotEmpty()) IconButton(onClick = { onChange("") }, Modifier.size(48.dp)) { Icon(Icons.Outlined.Close, "Clear the search", Modifier.size(18.dp), tint = p.textSub) }
        else Spacer(Modifier.width(10.dp))
    }
}

/** [text] with every match of [query] in bold green (search results). */
@Composable
fun highlight(text: String, query: String): AnnotatedString {
    val q = query.trim()
    if (q.isEmpty()) return AnnotatedString(text)
    val accent = Palette.c.accent
    return buildAnnotatedString {
        var at = 0
        while (true) {
            val i = text.indexOf(q, at, ignoreCase = true)
            if (i < 0) break
            append(text.substring(at, i))
            withStyle(SpanStyle(color = accent, fontWeight = FontWeight.Bold)) { append(text.substring(i, i + q.length)) }
            at = i + q.length
        }
        append(text.substring(at))
    }
}

/** A filter pill: selected = filled green. At least 48 dp tall to touch, drawn 36 dp. */
@Composable
fun Pill(label: String, selected: Boolean, onClick: () -> Unit, violet: Boolean = false) {
    val p = Palette.c
    val bg = when { selected && violet -> p.meshcore; selected -> p.accent; else -> p.field }
    val fg = when { selected && violet -> Mc.onColor; selected -> p.onAccent; else -> p.text }
    Box(Modifier.heightIn(min = 48.dp).selectable(selected, role = Role.Tab, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.heightIn(min = 36.dp).clip(Radius.pill).background(bg).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
            Text(label, style = Type.button.copy(fontSize = 14.sp), color = fg, maxLines = 1)
        }
    }
}

/** The small status pill in a header: a dot, a few words, optionally tappable. */
@Composable
fun StatusPill(text: String, dot: Color, onClick: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(99.dp)).background(MaterialTheme.colorScheme.secondaryContainer)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(dot))
        Text(text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSecondaryContainer, maxLines = 1)
    }
}

/** Simple view: a Page title or host that is jargon or a raw domain name becomes plain words; Advanced keeps it as announced. */
fun plainSiteText(s: String): String {
    if (SettingsView.advanced) return s
    if (Regex("[a-z0-9-]+(\\.[a-z0-9-]+)+").matches(s)) return tr("Må:rse server")
    return s.replace(Regex("(?i)\\bbackbone\\b"), tr("server")).let { if (it == "nj01 · Må:rse server") tr("Må:rse server") else it }
}

// Nodes without a name. In a list with a subtitle the title says what it is ("Unnamed repeater") and the subtitle
// carries the four characters of its address; where there is only one line it is "Unnamed repeater · 4e41".
// A nickname or an announced name wins before any of this is reached (Node.label).
private val HEX8 = Regex("[0-9a-f]{8}")

/** What an unnamed node is called, from what is known about it: a repeater, a person, otherwise a radio. */
fun unnamedKind(kind: NodeKind): String = tr(when (kind) { NodeKind.REPEATER -> "Unnamed repeater"; NodeKind.PERSON -> "Unnamed person"; NodeKind.UNKNOWN -> "Unnamed radio" })

/** The one-line name of an unnamed node; [code] is the four characters that tell two apart. */
fun unnamedName(kind: NodeKind, code: String): String = unnamedKind(kind) + " · " + code

/** A MeshCore node's name: its own, or what it is and the start of its key (types: 1 chat, 2 repeater). */
fun mcName(name: String, key: String, type: Int): String =
    name.ifBlank { unnamedName(when (type) { 1 -> NodeKind.PERSON; 2 -> NodeKind.REPEATER; else -> NodeKind.UNKNOWN }, key.take(4)) }

/** What is known about a node by the start of its address; the node sets it when it starts (tests have no node). */
var nodeKindLookup: (String) -> NodeKind = { NodeKind.UNKNOWN }

/** Shows a node without a name as "Unnamed repeater · 4230" instead of the 8 hex characters. */
fun friendlyName(title: String): String =
    if (HEX8.matches(title)) unnamedName(nodeKindLookup(title), title.take(4)) else title

/** True for a node shown without a name (no name, no nickname). */
fun isUnnamed(title: String): Boolean = HEX8.matches(title) || NodeKind.entries.any { title.startsWith(unnamedKind(it) + " · ") }

/** A name for a list row that has a subtitle: the title, and the code to put in the subtitle (null when it has a name). */
fun listName(label: String): Pair<String, String?> {
    val full = friendlyName(label)
    return if (isUnnamed(full)) full.substringBeforeLast(" · ") to full.substringAfterLast(" · ") else full to null
}

/** The text an avatar draws its letters from: unnamed nodes get "?", not the digits of their address. */
fun avatarTitle(title: String): String = if (isUnnamed(title)) "?" else title

/** An address that can be a person: 32 hex characters, not all zeros. */
fun usableAddr(a: String): Boolean = a.length == 32 && a.any { it != '0' }

/**
 * A picker list with the named entries first. The unnamed ones are folded away behind a button (unless there is
 * nothing else to show, or [open] is set because the person is searching).
 */
@Composable
fun <T> NamedFirstGroup(rows: List<T>, unnamed: (T) -> Boolean, keep: (T) -> Boolean, stateKey: String, open: Boolean = false, row: @Composable (T, Boolean) -> Unit) {
    var all by androidx.compose.runtime.saveable.rememberSaveable(stateKey) { androidx.compose.runtime.mutableStateOf(false) }
    val main = rows.filter { !unnamed(it) || keep(it) }
    val rest = rows.size - main.size
    val shown = if (open || all || main.isEmpty()) rows else main
    if (shown.isNotEmpty()) Group { shown.forEachIndexed { i, r -> row(r, i == shown.lastIndex) } }
    if (!open && main.isNotEmpty() && rest > 0) androidx.compose.material3.TextButton({ all = !all }, Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp)) {
        RawText(if (all) tr("Show fewer") else tr("Show unnamed ({0})", rest))
    }
}

/** A row of filter pills that scrolls sideways when it does not fit. */
@Composable
fun ChipRow(items: List<String>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { label -> Pill(label, label == selected, { onSelect(label) }) }
    }
}

/**
 * The frame of one chat bubble, shared by Må:rse and MeshCore chats: same shape, same colours, own messages on the
 * right in the green container. The caller draws what is inside.
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
fun BubbleFrame(mine: Boolean, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, onLong: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val p = Palette.c
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Column(
            modifier.widthIn(max = 300.dp)
                .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = if (mine) 18.dp else 6.dp, bottomEnd = if (mine) 6.dp else 18.dp))
                .background(if (mine) p.accent else p.surface)
                .then(if (onClick != null || onLong != null) Modifier.combinedClickable(onClick = { onClick?.invoke() }, onLongClick = onLong) else Modifier)
                .padding(start = 12.dp, end = 10.dp, top = 7.dp, bottom = 6.dp),
        ) {
            CompositionLocalProvider(LocalContentColor provides if (mine) p.onAccent else p.text) { content() }
        }
    }
}

/** The text colour inside a bubble (on the green bubble of my own messages, or on a received one). */
@Composable
fun bubbleText(mine: Boolean): Color = if (mine) Palette.c.onAccent else Palette.c.text

/** The quiet colour of times and notes inside a bubble. */
@Composable
fun bubbleMuted(mine: Boolean): Color = if (mine) Palette.c.onAccent.copy(alpha = 0.72f) else Palette.c.textSub

/** A small rounded chip under a bubble or in a list, e.g. a route ("2 hops"). */
@Composable
fun MiniChip(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    Text(text, modifier.clip(RoundedCornerShape(8.dp)).background(Palette.c.surface2).padding(horizontal = 7.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelSmall, color = if (color == Color.Unspecified) Palette.c.textSub else color, maxLines = 1)
}

// ---------- links in messages ----------

/** A web address (http://, https:// or www.) or a Må:rse page address (maarse://<32 hex>/path) inside a message. */
private val MESSAGE_LINK = Regex("""(?i)\b(?:https?://|www\.|maarse://[0-9a-f]{32}(?:/|\b))[^\s<>"]*""")
private val LINK_TAIL = ".,;:!?)]}'”»"

/** Splits a message into plain text and links: (start, end, target) with trailing punctuation left out of the link. */
internal fun messageLinks(text: String): List<Triple<Int, Int, String>> = MESSAGE_LINK.findAll(text).mapNotNull { m ->
    var end = m.range.last + 1
    while (end > m.range.first && text[end - 1] in LINK_TAIL) end--
    val shown = text.substring(m.range.first, end)
    if (shown.length < 5) null
    else Triple(m.range.first, end, if (shown.startsWith("www.", ignoreCase = true)) "https://$shown" else shown)
}.toList()

/**
 * Message text with its links tappable: web addresses open in the browser, maarse:// addresses open the page in the
 * Pages browser. Used for Må:rse and MeshCore messages alike. Never translated (it is what people wrote).
 */
@Composable
fun MessageText(text: String, color: Color, modifier: Modifier = Modifier, linkColor: Color = Color.Unspecified, onPage: () -> Unit = { PagesNav.open() }) {
    val links = messageLinks(text)
    val body = Type.body.copy(fontSize = 16.sp, lineHeight = 22.sp)
    if (links.isEmpty()) { RawText(text, modifier, color = color, style = body); return }
    val style = TextLinkStyles(SpanStyle(color = if (linkColor == Color.Unspecified) Palette.c.accent else linkColor, textDecoration = TextDecoration.Underline))
    val annotated = buildAnnotatedString {
        var at = 0
        for ((a, b, target) in links) {
            append(text.substring(at, a))
            val label = text.substring(a, b)
            if (target.startsWith("maarse://", ignoreCase = true)) withLink(LinkAnnotation.Clickable(target, style) { Pages.open(target); onPage() }) { append(label) }
            else withLink(LinkAnnotation.Url(target, style)) { append(label) }
            at = b
        }
        append(text.substring(at))
    }
    RawText(annotated, modifier, color = color, style = body)
}

/** The simple view shows at most this many rows of a long list of radios; the rest sit behind "Show all N". */
const val SIMPLE_ROW_CAP = 6

/**
 * A grouped list that is capped in the simple view: [rows] arrive in their final order (named first, then signal, then newest);
 * rows that [keep] says are named or looked after always stay in the top part. The rest is behind "Show all N", which expands in
 * place (the rows below the top part just grow, so the scroll position stays). The advanced view shows everything.
 */
@Composable
fun <T> CappedGroup(rows: List<T>, keep: (T) -> Boolean, stateKey: String, modifier: Modifier = Modifier, row: @Composable (T, Boolean) -> Unit) {
    val capped = !SettingsView.advanced && rows.size > SIMPLE_ROW_CAP
    var all by androidx.compose.runtime.saveable.rememberSaveable(stateKey) { androidx.compose.runtime.mutableStateOf(false) }
    val ordered = rows.filter(keep) + rows.filterNot(keep)
    val top = maxOf(SIMPLE_ROW_CAP, rows.count(keep))
    val shown = if (!capped || all) rows else ordered.take(top)
    if (capped && !all && shown.size < rows.size) RawText(tr("{0} of {1} shown", shown.size, rows.size), Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        style = MaterialTheme.typography.bodySmall, color = Palette.c.textSub)
    Group(modifier) { shown.forEachIndexed { i, r -> row(r, i == shown.lastIndex) } }
    if (capped && top < rows.size) androidx.compose.material3.TextButton({ all = !all }, Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp)) {
        RawText(if (all) tr("Show fewer") else tr("Show all {0}", rows.size))
    }
}
