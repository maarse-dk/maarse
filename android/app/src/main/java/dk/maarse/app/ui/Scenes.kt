package dk.maarse.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** The small line illustrations of empty states and guide steps. */
enum class Scene { CHATS, SEARCH, PEOPLE, CHANNEL, RADIO, DONE, FAIL, MAST, ROOF, CARRY, PAIR, CABLE, KEY, SENSOR, MAP, PLACE, NET, WIFI, LOCK, TONE, PAGE, CAR }

/** A line illustration of about 170 × 120 dp, drawn in the theme's colours (decoration: hidden from TalkBack). */
@Composable
fun SceneArt(scene: Scene, modifier: Modifier = Modifier) {
    val p = Palette.c
    val line = p.textSub
    val accent = p.accent
    val fill = p.surface2
    Canvas(modifier.size(170.dp, 120.dp).clearAndSetSemantics { }) {
        val s = size.width / 170f
        val stroke = Stroke(width = 2.5f * s, cap = StrokeCap.Round)
        /** Draws a rounded rectangle of a scene illustration, filled when a fill colour is given. */
        fun bubble(x: Float, y: Float, w: Float, h: Float, c: Color, filled: Color?) {
            filled?.let { drawRoundRect(it, Offset(x * s, y * s), Size(w * s, h * s), CornerRadius(14 * s)) }
            drawRoundRect(c, Offset(x * s, y * s), Size(w * s, h * s), CornerRadius(14 * s), style = stroke)
        }
        /** Draws a horizontal line of a scene illustration. */
        fun bar(x: Float, y: Float, w: Float, c: Color) = drawLine(c, Offset(x * s, y * s), Offset((x + w) * s, y * s), 2.5f * s, StrokeCap.Round)
        when (scene) {
            Scene.CHATS -> {
                bubble(18f, 16f, 92f, 42f, line, fill)
                bar(32f, 32f, 56f, line); bar(32f, 44f, 36f, line)
                bubble(62f, 66f, 92f, 40f, accent, accent.copy(alpha = 0.18f))
                bar(76f, 81f, 60f, accent); bar(76f, 93f, 30f, accent)
            }
            Scene.SEARCH -> {
                bubble(24f, 22f, 80f, 20f, line, fill); bubble(24f, 52f, 64f, 20f, line, fill); bubble(24f, 82f, 72f, 20f, line, fill)
                drawCircle(accent, 24f * s, Offset(118f * s, 58f * s), style = stroke)
                drawLine(accent, Offset(135f * s, 75f * s), Offset(152f * s, 92f * s), 4f * s, StrokeCap.Round)
            }
            Scene.PEOPLE -> {
                drawCircle(fill, 18f * s, Offset(62f * s, 44f * s)); drawCircle(line, 18f * s, Offset(62f * s, 44f * s), style = stroke)
                arc(this, 62f, 98f, 30f, line, s, stroke)
                drawCircle(accent.copy(alpha = 0.18f), 18f * s, Offset(110f * s, 44f * s)); drawCircle(accent, 18f * s, Offset(110f * s, 44f * s), style = stroke)
                arc(this, 110f, 98f, 30f, accent, s, stroke)
            }
            Scene.CHANNEL -> {
                bubble(30f, 18f, 110f, 84f, line, fill)
                val c = accent
                drawLine(c, Offset(70f * s, 38f * s), Offset(64f * s, 82f * s), 3f * s, StrokeCap.Round)
                drawLine(c, Offset(98f * s, 38f * s), Offset(92f * s, 82f * s), 3f * s, StrokeCap.Round)
                drawLine(c, Offset(54f * s, 52f * s), Offset(112f * s, 52f * s), 3f * s, StrokeCap.Round)
                drawLine(c, Offset(52f * s, 68f * s), Offset(110f * s, 68f * s), 3f * s, StrokeCap.Round)
            }
            Scene.RADIO -> {
                bubble(58f, 44f, 54f, 66f, line, fill)
                drawLine(line, Offset(98f * s, 44f * s), Offset(98f * s, 14f * s), 3f * s, StrokeCap.Round)
                drawCircle(accent, 7f * s, Offset(85f * s, 70f * s))
                for (r in listOf(18f, 30f)) drawArc(accent, -60f, 120f, false, Offset((98f - r) * s, (14f - r) * s), Size(2 * r * s, 2 * r * s), style = stroke)
            }
            Scene.DONE -> {
                drawCircle(accent.copy(alpha = 0.18f), 44f * s, Offset(85f * s, 60f * s))
                drawCircle(accent, 44f * s, Offset(85f * s, 60f * s), style = stroke)
                val tick = Path().apply { moveTo(66f * s, 60f * s); lineTo(80f * s, 74f * s); lineTo(106f * s, 46f * s) }
                drawPath(tick, accent, style = Stroke(width = 4f * s, cap = StrokeCap.Round))
            }
            Scene.FAIL -> {
                val bad = p.bad
                drawCircle(bad.copy(alpha = 0.16f), 44f * s, Offset(85f * s, 60f * s))
                drawCircle(bad, 44f * s, Offset(85f * s, 60f * s), style = stroke)
                drawLine(bad, Offset(70f * s, 45f * s), Offset(100f * s, 75f * s), 4f * s, StrokeCap.Round)
                drawLine(bad, Offset(100f * s, 45f * s), Offset(70f * s, 75f * s), 4f * s, StrokeCap.Round)
            }
            Scene.MAST -> {
                drawLine(line, Offset(85f * s, 112f * s), Offset(85f * s, 30f * s), 3f * s, StrokeCap.Round)
                drawLine(line, Offset(60f * s, 112f * s), Offset(85f * s, 70f * s), 2.5f * s, StrokeCap.Round)
                drawLine(line, Offset(110f * s, 112f * s), Offset(85f * s, 70f * s), 2.5f * s, StrokeCap.Round)
                drawCircle(accent, 6f * s, Offset(85f * s, 26f * s))
                for (r in listOf(18f, 32f, 46f)) drawArc(accent.copy(alpha = 1f - r / 70f), -150f, 120f, false, Offset((85f - r) * s, (26f - r) * s), Size(2 * r * s, 2 * r * s), style = stroke)
            }
            Scene.ROOF -> {
                val roof = Path().apply { moveTo(30f * s, 70f * s); lineTo(85f * s, 34f * s); lineTo(140f * s, 70f * s) }
                drawPath(roof, line, style = stroke)
                bubble(42f, 70f, 86f, 42f, line, fill)
                drawLine(line, Offset(112f * s, 46f * s), Offset(112f * s, 16f * s), 3f * s, StrokeCap.Round)
                drawCircle(accent, 5f * s, Offset(112f * s, 14f * s))
                for (r in listOf(14f, 26f)) drawArc(accent, -60f, 120f, false, Offset((112f - r) * s, (14f - r) * s), Size(2 * r * s, 2 * r * s), style = stroke)
            }
            Scene.CARRY -> {
                drawCircle(fill, 14f * s, Offset(70f * s, 30f * s)); drawCircle(line, 14f * s, Offset(70f * s, 30f * s), style = stroke)
                drawLine(line, Offset(70f * s, 46f * s), Offset(70f * s, 84f * s), 3f * s, StrokeCap.Round)
                drawLine(line, Offset(70f * s, 84f * s), Offset(56f * s, 112f * s), 3f * s, StrokeCap.Round)
                drawLine(line, Offset(70f * s, 84f * s), Offset(84f * s, 112f * s), 3f * s, StrokeCap.Round)
                bubble(80f, 50f, 26f, 34f, accent, accent.copy(alpha = 0.18f))
                drawLine(accent, Offset(100f * s, 50f * s), Offset(100f * s, 30f * s), 3f * s, StrokeCap.Round)
                for (r in listOf(12f, 22f)) drawArc(accent, -60f, 120f, false, Offset((100f - r) * s, (30f - r) * s), Size(2 * r * s, 2 * r * s), style = stroke)
            }
            Scene.PAIR -> {
                bubble(24f, 24f, 46f, 80f, line, fill); bar(38f, 92f, 18f, line)
                bubble(108f, 46f, 40f, 54f, accent, accent.copy(alpha = 0.18f))
                drawLine(accent, Offset(138f * s, 46f * s), Offset(138f * s, 22f * s), 3f * s, StrokeCap.Round)
                for (x in listOf(80f, 90f, 100f)) drawCircle(accent, 2.6f * s, Offset(x * s, 64f * s))
            }
            Scene.CABLE -> {
                bubble(18f, 24f, 46f, 80f, line, fill)
                bubble(112f, 50f, 44f, 34f, accent, accent.copy(alpha = 0.18f))
                val c = Path().apply { moveTo(41f * s, 104f * s); cubicTo(41f * s, 118f * s, 100f * s, 118f * s, 112f * s, 67f * s) }
                drawPath(c, line, style = stroke)
                bar(124f, 62f, 20f, accent); bar(124f, 72f, 12f, accent)
            }
            Scene.KEY -> {
                drawCircle(accent.copy(alpha = 0.18f), 22f * s, Offset(62f * s, 60f * s)); drawCircle(accent, 22f * s, Offset(62f * s, 60f * s), style = stroke)
                drawCircle(accent, 6f * s, Offset(62f * s, 60f * s), style = stroke)
                drawLine(accent, Offset(84f * s, 60f * s), Offset(140f * s, 60f * s), 4f * s, StrokeCap.Round)
                drawLine(accent, Offset(124f * s, 60f * s), Offset(124f * s, 76f * s), 4f * s, StrokeCap.Round)
                drawLine(accent, Offset(138f * s, 60f * s), Offset(138f * s, 72f * s), 4f * s, StrokeCap.Round)
            }
            Scene.SENSOR -> {
                bubble(54f, 30f, 62f, 72f, line, fill)
                drawCircle(accent, 16f * s, Offset(85f * s, 62f * s), style = stroke)
                drawLine(accent, Offset(85f * s, 62f * s), Offset(95f * s, 54f * s), 3f * s, StrokeCap.Round)
                for (r in listOf(40f, 52f)) drawArc(line, -40f, 80f, false, Offset((85f - r) * s, (62f - r) * s), Size(2 * r * s, 2 * r * s), style = stroke)
            }
            Scene.MAP, Scene.PLACE -> {
                val fold = Path().apply { moveTo(24f * s, 30f * s); lineTo(64f * s, 18f * s); lineTo(106f * s, 30f * s); lineTo(146f * s, 18f * s); lineTo(146f * s, 100f * s); lineTo(106f * s, 112f * s); lineTo(64f * s, 100f * s); lineTo(24f * s, 112f * s); close() }
                drawPath(fold, fill); drawPath(fold, line, style = stroke)
                drawLine(line, Offset(64f * s, 18f * s), Offset(64f * s, 100f * s), 2f * s); drawLine(line, Offset(106f * s, 30f * s), Offset(106f * s, 112f * s), 2f * s)
                val pin = Path().apply { moveTo(85f * s, 86f * s); cubicTo(64f * s, 62f * s, 70f * s, 36f * s, 85f * s, 36f * s); cubicTo(100f * s, 36f * s, 106f * s, 62f * s, 85f * s, 86f * s); close() }
                drawPath(pin, accent.copy(alpha = 0.25f)); drawPath(pin, accent, style = stroke)
                drawCircle(accent, 5f * s, Offset(85f * s, 52f * s))
            }
            Scene.NET -> {
                val pts = listOf(85f to 30f, 40f to 70f, 130f to 70f, 62f to 104f, 110f to 104f)
                for ((a, b) in listOf(0 to 1, 0 to 2, 1 to 3, 2 to 4, 3 to 4, 1 to 2)) drawLine(line, Offset(pts[a].first * s, pts[a].second * s), Offset(pts[b].first * s, pts[b].second * s), 2f * s)
                pts.forEachIndexed { i, (x, y) -> drawCircle(if (i == 0) accent else fill, 9f * s, Offset(x * s, y * s)); drawCircle(if (i == 0) accent else line, 9f * s, Offset(x * s, y * s), style = stroke) }
            }
            Scene.WIFI -> {
                drawCircle(accent, 6f * s, Offset(85f * s, 96f * s))
                for (r in listOf(22f, 40f, 58f)) drawArc(accent, -135f, 90f, false, Offset((85f - r) * s, (96f - r) * s), Size(2 * r * s, 2 * r * s), style = stroke)
            }
            Scene.LOCK -> {
                bubble(55f, 54f, 60f, 50f, accent, accent.copy(alpha = 0.18f))
                drawArc(accent, 180f, 180f, false, Offset(66f * s, 28f * s), Size(38f * s, 52f * s), style = stroke)
                drawCircle(accent, 5f * s, Offset(85f * s, 76f * s)); bar(85f, 80f, 0.1f, accent)
            }
            Scene.TONE -> {
                for ((i, h) in listOf(20f, 44f, 64f, 36f, 52f, 24f, 40f).withIndex()) drawLine(if (i == 3) accent else line, Offset((40f + i * 15f) * s, (60f - h / 2) * s), Offset((40f + i * 15f) * s, (60f + h / 2) * s), 5f * s, StrokeCap.Round)
            }
            Scene.PAGE -> {
                bubble(44f, 14f, 82f, 96f, line, fill)
                bubble(56f, 26f, 58f, 30f, accent, accent.copy(alpha = 0.18f))
                bar(56f, 70f, 58f, line); bar(56f, 82f, 40f, line); bar(56f, 94f, 50f, line)
            }
            Scene.CAR -> {
                bubble(28f, 56f, 114f, 36f, line, fill)
                val top = Path().apply { moveTo(50f * s, 56f * s); lineTo(64f * s, 34f * s); lineTo(106f * s, 34f * s); lineTo(120f * s, 56f * s) }
                drawPath(top, line, style = stroke)
                drawCircle(fill, 11f * s, Offset(54f * s, 94f * s)); drawCircle(line, 11f * s, Offset(54f * s, 94f * s), style = stroke)
                drawCircle(fill, 11f * s, Offset(116f * s, 94f * s)); drawCircle(line, 11f * s, Offset(116f * s, 94f * s), style = stroke)
                drawLine(accent, Offset(96f * s, 34f * s), Offset(96f * s, 12f * s), 3f * s, StrokeCap.Round)
            }
        }
    }
}

/** Draws the upper half of a circle: the shoulders of a drawn person. */
private fun arc(d: DrawScope, cx: Float, bottom: Float, r: Float, c: Color, s: Float, stroke: Stroke) =
    d.drawArc(c, 180f, 180f, false, Offset((cx - r) * s, (bottom - r) * s), Size(2 * r * s, 2 * r * s), style = stroke)

/**
 * An empty state: a small illustration, a title, one sentence and at most one button. The first-time empty state of
 * something that has to be set up uses the button "Start the guide".
 */
@Composable
fun EmptyScene(scene: Scene, title: String, text: String, modifier: Modifier = Modifier, button: String? = null, onButton: (() -> Unit)? = null) {
    val p = Palette.c
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SceneArt(scene)
        Text(title, Modifier.padding(top = 8.dp), style = Type.topBarTitle.copy(fontSize = androidx.compose.ui.unit.TextUnit(19f, androidx.compose.ui.unit.TextUnitType.Sp)), color = p.text, textAlign = TextAlign.Center)
        Text(text, style = Type.body, color = p.textSub, textAlign = TextAlign.Center)
        if (button != null && onButton != null) PrimaryButton(button, onButton, Modifier.padding(top = 8.dp).widthIn(max = 280.dp))
    }
}
