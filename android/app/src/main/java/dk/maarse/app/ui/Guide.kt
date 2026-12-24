package dk.maarse.app.ui

import androidx.compose.material.icons.outlined.Close
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text as RawText
import dk.maarse.app.Node
import dk.maarse.app.PrivateGroups
import dk.maarse.app.tr

// ---------------------------------------------------------------------------------------------------
// The guide (stepper): one thing at a time, step dots, a progress ring, Why? cards, Back and Skip, and a result.
// ---------------------------------------------------------------------------------------------------

/**
 * The steps of a guide that depend on earlier answers. [applies] tells whether a step is asked with the answers so
 * far; a step that does not apply is never shown and Back never lands on it. Pure, so it is unit-tested.
 */
class GuideSteps<S>(private val all: List<S>, private val applies: (S) -> Boolean) {
    /** The steps that apply now, in order. */
    fun shown(): List<S> = all.filter(applies)
    /** The step after [s] that applies, or null at the end. */
    fun next(s: S): S? = all.drop(all.indexOf(s) + 1).firstOrNull(applies)
    /** The step before [s] that applies, or null at the start. */
    fun back(s: S): S? = all.take(all.indexOf(s)).lastOrNull(applies)
    /** 1-based place of [s] among the steps that apply, and how many there are. */
    fun position(s: S): Pair<Int, Int> = shown().let { (it.indexOf(s) + 1).coerceAtLeast(1) to it.size }
}

/** The ring with "2/5" in a guide's top bar. */
@Composable
fun ProgressRing(step: Int, steps: Int, size: androidx.compose.ui.unit.Dp = 40.dp) {
    val p = Palette.c
    val f by animateFloatAsState(step.toFloat() / steps.coerceAtLeast(1), Motion.spec(Motion.T3), label = "ring")
    Box(Modifier.size(size).semantics { contentDescription = tr("Step {0} of {1}", step, steps) }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val w = 3.dp.toPx()
            drawArc(p.surface3, 0f, 360f, false, topLeft = Offset(w / 2, w / 2), size = androidx.compose.ui.geometry.Size(this.size.width - w, this.size.height - w), style = Stroke(w))
            drawArc(p.accent, -90f, 360f * f, false, topLeft = Offset(w / 2, w / 2), size = androidx.compose.ui.geometry.Size(this.size.width - w, this.size.height - w), style = Stroke(w, cap = StrokeCap.Round))
        }
        RawText("$step/$steps", style = Type.tag.copy(fontSize = 11.sp), color = p.text)
    }
}

/** The guide's progress island: a pill with the guide's name and "n/N". */
@Composable
fun FlowIsland(title: String, step: Int, steps: Int, modifier: Modifier = Modifier) {
    val p = Palette.c
    Row(modifier.clip(Radius.pill).background(p.surface).padding(horizontal = 12.dp, vertical = 6.dp)
        .semantics(mergeDescendants = true) { contentDescription = tr(title) + ", " + tr("Step {0} of {1}", step, steps) },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = Type.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = p.text, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        RawText("$step/$steps", style = Type.rowSub.copy(fontWeight = FontWeight.SemiBold), color = p.accent)
    }
}

/** The dots under a guide's top bar: done and current in green. */
@Composable
fun StepDots(step: Int, steps: Int) {
    val p = Palette.c
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        for (i in 1..steps) Box(Modifier.height(6.dp).width(if (i == step) 18.dp else 6.dp).clip(CircleShape).background(if (i <= step) p.accent else p.surface3))
    }
}

/**
 * One guide screen: a top bar with a close button and the progress island, step dots, the step's content (scrolls),
 * then the primary button when [primary] is given and Skip when [onSkip] is. In a short window the buttons are inside
 * the scrolling body.
 */
@Composable
fun GuideScaffold(
    title: String, step: Int, steps: Int, onBack: () -> Unit,
    primary: String?, onPrimary: () -> Unit, primaryEnabled: Boolean = true, onSkip: (() -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = Palette.c
    BackHandler(onBack = onBack)
    // Safe drawing insets: status bar, cut-out, navigation bar and keyboard (rule 21). In a short window (landscape, split
    // screen, keyboard open) the buttons move into the scrolling body so they cannot take the whole height.
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().background(p.bg).windowInsetsPadding(safeInsets)) {
    val short = maxHeight < 520.dp
    Column(Modifier.fillMaxSize()) {
        // [step] counts from 0; the island and the dots count from 1.
        val n = (step + 1).coerceAtMost(steps)
        Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
            IconButton(onClick = onClose ?: onBack, Modifier.size(48.dp).align(Alignment.CenterStart)) { Icon(Icons.Outlined.Close, "Close", tint = p.text) }
            FlowIsland(title, n, steps, Modifier.padding(horizontal = 56.dp))
        }
        StepDots(n, steps)
        val actions: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (primary != null) PrimaryButton(primary, onPrimary, enabled = primaryEnabled)
                if (onSkip != null) Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.button).selectable(false, role = Role.Button, onClick = onSkip), contentAlignment = Alignment.Center) {
                    Text("Skip", style = Type.button, color = p.accent)
                }
            }
        }
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().reachableBody(maxHeight)) {
                Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
                if (short) actions()
            }
        }
        if (!short) actions()
    }
    }
}

/** A step's question, then its illustration and text when given. */
@Composable
fun GuideQuestion(scene: Scene?, question: String, text: String? = null) {
    val p = Palette.c
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(question, style = Type.topBarTitle.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold), color = p.text)
        scene?.let { SceneArt(it, Modifier.align(Alignment.CenterHorizontally)) }
        text?.let { Text(it, style = Type.body, color = p.textSub) }
    }
}

/** A choice in a guide: an icon, a title, one line and a radio mark. The whole card is the touch target. */
@Composable
fun ChoiceCard(icon: ImageVector, title: String, text: String, selected: Boolean, inset: Boolean = true, onClick: () -> Unit) {
    val p = Palette.c
    Row(
        Modifier.padding(horizontal = if (inset) 16.dp else 0.dp).fillMaxWidth().heightIn(min = 72.dp).clip(Radius.card)
            .background(if (selected) p.accentContainer else p.surface)
            .border(BorderStroke(if (selected) 2.dp else 1.dp, if (selected) p.accent else p.line), Radius.card)
            .selectable(selected, role = Role.RadioButton, onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(44.dp).clip(Radius.field).background(if (selected) p.accent else p.surface2), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(24.dp), tint = if (selected) p.onAccent else p.text)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Type.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = p.text)
            Text(text, style = Type.rowSub, color = p.textSub)
        }
        RadioButton(selected, null, colors = RadioButtonDefaults.colors(selectedColor = p.accent, unselectedColor = p.textSub))
    }
}

/** A drawn picture choice; two of them stand side by side (R5.5). */
@Composable
fun PictureChoice(scene: Scene, title: String, text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = Palette.c
    Column(
        modifier.clip(Radius.card).background(if (selected) p.accentContainer else p.surface)
            .border(BorderStroke(if (selected) 2.dp else 1.dp, if (selected) p.accent else p.line), Radius.card)
            .selectable(selected, role = Role.RadioButton, onClick = onClick).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SceneArt(scene, Modifier.size(120.dp, 85.dp))
        Text(title, style = Type.rowTitle.copy(fontWeight = FontWeight.SemiBold), color = p.text, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (text.isNotEmpty()) Text(text, style = Type.rowSub, color = p.textSub, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** Two picture choices side by side. */
@Composable
fun PictureChoices(items: List<Triple<Scene, String, String>>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items.forEachIndexed { i, (scene, title, text) -> PictureChoice(scene, title, text, i == selected, Modifier.weight(1f).fillMaxHeight()) { onSelect(i) } }
    }
}

/** The end of a guide: a drawn tick for success, or a shaking cross. */
@Composable
fun GuideResult(success: Boolean, title: String, text: String) {
    val p = Palette.c
    val reduced = Motion.reduced()
    val draw = remember { Animatable(if (reduced) 1f else 0f) }
    val shake = remember { Animatable(0f) }
    LaunchedEffect(success) {
        if (!reduced) {
            draw.animateTo(1f, androidx.compose.animation.core.tween(Motion.T3 * 2, easing = Motion.Easing))
            if (!success) repeat(3) { shake.animateTo(8f, androidx.compose.animation.core.tween(50)); shake.animateTo(-8f, androidx.compose.animation.core.tween(50)) }
            shake.animateTo(0f, androidx.compose.animation.core.tween(50))
        }
    }
    val c = if (success) p.accent else p.bad
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Canvas(Modifier.size(112.dp).offset { IntOffset(shake.value.dp.roundToPx(), 0) }.semantics { contentDescription = tr(if (success) "Done" else "It did not work") }) {
            val w = 5.dp.toPx()
            drawCircle(c.copy(alpha = 0.16f), size.minDimension / 2)
            drawCircle(c, size.minDimension / 2 - w / 2, style = Stroke(w))
            val path = Path().apply {
                if (success) { moveTo(size.width * 0.30f, size.height * 0.52f); lineTo(size.width * 0.44f, size.height * 0.66f); lineTo(size.width * 0.71f, size.height * 0.37f) }
                else { moveTo(size.width * 0.35f, size.height * 0.35f); lineTo(size.width * 0.65f, size.height * 0.65f); moveTo(size.width * 0.65f, size.height * 0.35f); lineTo(size.width * 0.35f, size.height * 0.65f) }
            }
            val measure = PathMeasure().apply { setPath(path, false) }
            val part = Path()
            measure.getSegment(0f, measure.length * draw.value, part, true)
            drawPath(if (success) part else path, c, alpha = if (success) 1f else draw.value, style = Stroke(w * 1.2f, cap = StrokeCap.Round))
        }
        Text(title, style = Type.topBarTitle.copy(fontSize = 22.sp, lineHeight = 28.sp), color = p.text, textAlign = TextAlign.Center)
        Text(text, style = Type.body, color = p.textSub, textAlign = TextAlign.Center)
    }
}

/** A short note under a step, in the guide's side margins. [bad] tints it red. */
@Composable
fun GuideNote(text: String, bad: Boolean = false, raw: Boolean = false) {
    val p = Palette.c
    val m = Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(Radius.field).background(if (bad) p.badContainer else p.surface).padding(horizontal = 14.dp, vertical = 12.dp)
    if (raw) RawText(text, m, style = Type.rowSub, color = p.text) else Text(text, m, style = Type.rowSub, color = p.text)
}

/** A live line under a field: green when it is fine, red when it is not, grey otherwise. */
@Composable
fun GuideLive(kind: String, text: String) {
    val p = Palette.c
    val c = when (kind) { "ok" -> p.ok; "bad" -> p.bad; else -> p.textSub }
    Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (kind == "ok" || kind == "bad") Box(Modifier.size(8.dp).clip(CircleShape).background(c))
        Text(text, style = Type.rowSub, color = c)
    }
}

/** The review step: one row per answer, tap a row to go back and change it. */
@Composable
fun <S> GuideReview(rows: List<Triple<String, String, S>>, onChange: (S) -> Unit) {
    Group {
        rows.forEachIndexed { i, (k, v, step) ->
            ListRow(k, sub = v, trailing = Trailing.Chevron, onClick = { onChange(step) })
            if (i < rows.lastIndex) RowDivider(16.dp)
        }
    }
}

/** The list of jobs while a guide works: a tick when done, a spinner while running, a red mark when it failed. */
@Composable
fun GuideChecks(items: List<Triple<String, String, String>>) {
    val p = Palette.c
    Group {
        items.forEachIndexed { i, (text, state, note) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(24.dp).clip(CircleShape).background(when (state) { "done" -> p.ok; "bad" -> p.bad; else -> p.surface2 }), contentAlignment = Alignment.Center) {
                    when (state) {
                        "run" -> androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), color = p.accent, strokeWidth = 2.dp)
                        "done" -> Icon(Icons.Outlined.Check, null, Modifier.size(16.dp), tint = p.onAccent)
                        "bad" -> RawText("!", style = Type.button, color = p.onAccent)
                    }
                }
                Column(Modifier.weight(1f)) {
                    RawText(text, style = Type.rowTitle, color = if (state == "wait") p.textSub else p.text)
                    if (note.isNotBlank()) RawText(note, style = Type.rowSub, color = p.textSub)
                }
            }
            if (i < items.lastIndex) RowDivider(52.dp)
        }
    }
}

// ---------------------------------------------------------------------------------------------------
// The guide "Channel or group" (from + New chat in Chats)
// ---------------------------------------------------------------------------------------------------

/** What the Channel or group guide sets up. */
enum class ChannelKind { CHANNEL, GROUP, INVITATION }

/** The steps of the Channel or group guide. */
enum class ChannelStep { KIND, DETAILS, DONE }

/** The step order of the Channel or group guide (every kind has the same three steps). */
fun channelGuideSteps(): GuideSteps<ChannelStep> = GuideSteps(ChannelStep.entries) { true }

/**
 * Join or create a public channel, make a private group, or join with an invitation. Uses the node's functions of
 * today (join, private groups, member groups). [onOpen] opens a conversation; [onClose] leaves the guide.
 */
@Composable
fun ChannelGuide(onOpen: (String) -> Unit, onClose: () -> Unit) {
    val p = Palette.c
    val steps = remember { channelGuideSteps() }
    var step by rememberSaveable { mutableStateOf(ChannelStep.KIND) }
    var kind by rememberSaveable { mutableStateOf(ChannelKind.CHANNEL) }
    var name by rememberSaveable { mutableStateOf("") }
    var invitation by rememberSaveable { mutableStateOf("") }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var waitingForGroup by rememberSaveable { mutableStateOf(false) }
    val made by Node.madeGroup.collectAsState()
    LaunchedEffect(made) { if (waitingForGroup && made != null) { Node.madeGroup.value = null; opened = made; waitingForGroup = false } }
    val invite = PrivateGroups.parse(invitation)
    val ask = PrivateGroups.parseAsk(invitation)
    val scan = rememberLauncherForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { r -> r.contents?.let { invitation = it } }
    val (at, of) = steps.position(step)
    /** Goes one step back in the Channel or group guide, or closes it from the first step. */
    fun back() { steps.back(step)?.let { step = it } ?: onClose() }
    val detailsOk = when (kind) {
        ChannelKind.CHANNEL, ChannelKind.GROUP -> name.isNotBlank()
        ChannelKind.INVITATION -> invite != null || (ask != null && Node.hasMemberGroups())
    }
    /**
     * Joins the channel, creates the private or member group or joins with the invitation, and moves to the done step.
     */
    fun finish() {
        when (kind) {
            ChannelKind.CHANNEL -> { Node.joinChannel(name); opened = null }
            ChannelKind.GROUP -> if (Node.hasMemberGroups()) { Node.createMemberGroup(name.trim()); waitingForGroup = true } else opened = "ch:" + Node.createPrivate(name.trim())
            ChannelKind.INVITATION -> opened = if (ask != null) Node.askToJoin(ask) else invite?.let { "ch:" + Node.joinPrivate(it.name, it.key) }
        }
        step = ChannelStep.DONE
    }
    GuideScaffold(
        // GuideScaffold counts from 0, position() from 1.
        "Channel or group", at - 1, of, onBack = { if (step == ChannelStep.DONE) onClose() else back() },
        primary = when (step) {
            ChannelStep.KIND -> "Next"
            ChannelStep.DETAILS -> when (kind) { ChannelKind.CHANNEL -> "Join channel"; ChannelKind.GROUP -> "Create group"; ChannelKind.INVITATION -> "Join group" }
            ChannelStep.DONE -> if (opened != null) "Open the chat" else if (waitingForGroup) null else "Back to Chats"
        },
        primaryEnabled = step != ChannelStep.DETAILS || detailsOk,
        onPrimary = {
            when (step) {
                ChannelStep.KIND -> step = steps.next(step)!!
                ChannelStep.DETAILS -> finish()
                ChannelStep.DONE -> opened?.let(onOpen) ?: onClose()
            }
        },
    ) {
        val fade = Motion.spec<Float>(Motion.T2)
        AnimatedContent(step, transitionSpec = { fadeIn(fade) togetherWith fadeOut(fade) }, label = "step") { s ->
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (s) {
                    ChannelStep.KIND -> {
                        GuideQuestion(Scene.CHANNEL, "What do you want to start?")
                        Spacer(Modifier.height(4.dp))
                        ChoiceCard(Icons.Outlined.Tag, "A channel", "Anyone who knows the name can read and write", kind == ChannelKind.CHANNEL) { kind = ChannelKind.CHANNEL }
                        ChoiceCard(Icons.Outlined.Lock, "A private group", "Only those you invite can read it", kind == ChannelKind.GROUP) { kind = ChannelKind.GROUP }
                        ChoiceCard(Icons.Outlined.GroupAdd, "Join with an invitation", "Scan or paste the invitation you got", kind == ChannelKind.INVITATION) { kind = ChannelKind.INVITATION }
                        WhyCard("A channel is open to everyone who knows its name. A private group is only for the people you invite.")
                    }
                    ChannelStep.DETAILS -> when (kind) {
                        ChannelKind.CHANNEL -> {
                            GuideQuestion(null, "Name the channel", "A name nobody has used yet creates a new channel.")
                            GuideField(name, { name = it.take(24).removePrefix("#") }, "Channel name, e.g. public")
                            WhyCard("Public channels can be read and written by anyone, and messages can appear on the public Denmark map. Sender names are not verified.")
                        }
                        ChannelKind.GROUP -> {
                            GuideQuestion(null, "Name the group")
                            GuideField(name, { name = it.take(24) }, "Group name")
                            WhyCard(if (Node.hasMemberGroups()) "You own the group: you let people in and can remove them again." else "Only those you give the invitation to can read and write in the group.")
                        }
                        ChannelKind.INVITATION -> {
                            GuideQuestion(Scene.PAIR, "Paste or scan the invitation")
                            GuideField(invitation, { invitation = it }, "Invitation")
                            if (invitation.isNotBlank() && invite == null && ask == null) Text("This is not a valid invitation.", Modifier.padding(horizontal = 20.dp), style = Type.rowSub, color = p.bad)
                            else if (ask != null && !Node.hasMemberGroups()) Text("Groups with members need the phone or maarse-host as the node.", Modifier.padding(horizontal = 20.dp), style = Type.rowSub, color = p.warn)
                            (invite?.name ?: ask?.name)?.let { RawText(it, Modifier.padding(horizontal = 20.dp), style = Type.rowTitle, color = p.text) }
                            Box(Modifier.padding(horizontal = 16.dp)) {
                                SecondaryButton("Scan a QR code", {
                                    scan.launch(com.journeyapps.barcodescanner.ScanOptions().setPrompt(tr("Scan the invitation")).setBeepEnabled(false).setOrientationLocked(false))
                                })
                            }
                            WhyCard("An invitation is the key to a private group: only those who have it can read what is written there.")
                        }
                    }
                    ChannelStep.DONE -> when {
                        waitingForGroup -> GuideResult(true, "Making the group…", "Your device makes the group. The chat opens when it is ready.")
                        kind == ChannelKind.CHANNEL -> GuideResult(true, tr("Joined {0}", "#" + name.trim().removePrefix("#")), "The channel is in your Chats. Say hello.")
                        else -> GuideResult(opened != null, if (opened != null) "Ready to write" else "That did not work", if (opened != null) "The chat is at the top of Chats." else "Try again with another invitation.")
                    }
                }
            }
        }
    }
}

/** A text field in a guide: full width, rounded, on the screen margin. */
@Composable
fun GuideField(value: String, onChange: (String) -> Unit, label: String) {
    val p = Palette.c
    OutlinedTextField(
        value, onChange, Modifier.padding(horizontal = 16.dp).fillMaxWidth(), singleLine = true, label = { Text(label) }, shape = Radius.field,
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = p.accent, unfocusedBorderColor = p.line, focusedLabelColor = p.accent,
            focusedContainerColor = p.surface, unfocusedContainerColor = p.surface),
    )
}
