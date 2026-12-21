package local.wearshifter.androidmouse

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val Ink = Color(0xfff1f3f6)
internal val Muted = Color(0xffadb7c3)
internal val Gold = Color(0xfff7c766)
internal val GoldText = Color(0xffffdfa0)
internal val OnGold = Color(0xff282116)
internal val Graphite = Color(0xff1a1e25)
internal val SheetColor = Color(0xff23272d)
internal val Hairline = Color(0x21ffffff)
internal val Glass = Brush.verticalGradient(listOf(Color(0xff363c44), Color(0xff292e36)))
internal val ActiveGlass = Brush.verticalGradient(listOf(Color(0xff4b4e52), Color(0xff3b3f44)))
internal val GoldKey = Brush.linearGradient(listOf(Color(0xffffdc8e), Color(0xfff7c364), Color(0xfff9bd59)))
internal val PadSurface = Brush.linearGradient(listOf(Color(0xff1b2129), Color(0xff29313a), Color(0xff1f252d)))
internal val PanelShape = RoundedCornerShape(29.dp)
internal val ToolShape = RoundedCornerShape(17.dp)
internal val TalkShape = RoundedCornerShape(20.dp)

internal enum class Mark(val path: String, val filled: Boolean = false) {
    AC("M4 4h16q2 0 2 2v6q0 2-2 2H4q-2 0-2-2V6q0-2 2-2ZM5 11h14M17 7.5h1M7 17q0 2-2 3M12 17v4M17 17q0 2 2 3"),
    TV("M4 4h16q2 0 2 2v9q0 2-2 2H4q-2 0-2-2V6q0-2 2-2ZM12 17v3m-5 0h10"),
    BOX("M3 12l3-6h12l3 6v5q0 1-1 1H4q-1 0-1-1ZM3 12h18M6 15h1m3 0h1"),
    PROJECTOR("M2 7q0-2 2-2h16q2 0 2 2v9q0 2-2 2H4q-2 0-2-2ZM13 11.5a3 3 0 1 0 6 0a3 3 0 1 0-6 0M5 10h4M5 13h4M6 18v2m12-2v2"),
    FAN("M10 12a2 2 0 1 0 4 0a2 2 0 1 0-4 0M11 10C5 4 13 0 16 4q2 3-3 6M14 12c8-3 9 5 5 7q-4 1-6-5M11 14c-1 8-10 5-8 0q1-4 7-2"),
    LIGHT("M9 17C9 14 5 14 5 9a7 7 0 0 1 14 0c0 5-4 5-4 8ZM10 21h4"),
    DISC("M3 12a9 9 0 1 0 18 0a9 9 0 1 0-18 0M10 12a2 2 0 1 0 4 0a2 2 0 1 0-4 0M7 10q.5-2 3-3M17 14q-.5 2-3 3"),
    PURIFY("M6 5q0-2 2-2h8q2 0 2 2v14q0 2-2 2H8q-2 0-2-2ZM6 8h12M10 5.5h4M9 14h6M9 17h6"),
    VACUUM("M3 12a9 9 0 1 0 18 0a9 9 0 1 0-18 0M4 16h16M10 9a2 2 0 1 0 4 0a2 2 0 1 0-4 0"),
    POWER("M12 3v9M7 6a8 8 0 1 0 10 0"),
    REMOTE("M5 5Q12-1 19 5M8 8Q12 4.5 16 8M9 11h6q1 0 1 1v9H8v-9q0-1 1-1ZM12 14h.1M11 17.5h2"),
    SWITCH("M4 8h16l-4-4M20 16H4l4 4"),
    CORNERS("M4 9V4h5M15 4h5v5M20 15v5h-5M9 20H4v-5M10 12a2 2 0 1 0 4 0a2 2 0 1 0-4 0"),
    DOWN("M6 9 12 15 18 9"), LEFT("M14.5 5.5 8 12 14.5 18.5"), RIGHT("M9.5 5.5 16 12 9.5 18.5"),
    SETTINGS("M3 7h3.5m5 0H21M3 17h9.5m5 0H21 M6.5 7a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0 M12.5 17a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0 -5 0"),
    MIC("M8.5 5.5a3.5 3.5 0 0 1 7 0v6a3.5 3.5 0 0 1-7 0Z M5 11a7 7 0 0 0 14 0M12 18v4m-3 0h6"),
    STOP("M9 5h6q4 0 4 4v6q0 4-4 4H9q-4 0-4-4V9q0-4 4-4Z", true),
    CLOSE("M6 6 18 18M6 18 18 6"), CHECK("M4 12 9 17 20 6"),
    AUDIO("M3 10v4m4.5-8v12M12 2v20m4.5-15v10M21 9v6"),
    PAUSE("M6 6.5a1.5 1.5 0 0 1 3 0v11a1.5 1.5 0 0 1-3 0Z M15 6.5a1.5 1.5 0 0 1 3 0v11a1.5 1.5 0 0 1-3 0Z", true),
    PLAY("M7 5q0-1 1-.5L19 11q1 1 0 2L8 19.5Q7 20 7 19Z", true),
    KEYBOARD("M4.5 4.5h15q3 0 3 3v9q0 3-3 3h-15q-3 0-3-3v-9q0-3 3-3Z M5.7 8.7h.1m4.1 0h.1m4 0h.1m4.1 0h.1m-12.6 3.4h.1m4.1 0h.1m4 0h.1m4.1 0h.1M8.4 15.6h7.2"),
    PAD("M5.5 4h13Q22 4 22 7.5v9q0 3.5-3.5 3.5h-13Q2 20 2 16.5v-9Q2 4 5.5 4Z M2 15h20M12 15v5"),
    GYRO("M3.3 17C.3 11.7 17.7 1.7 20.7 7S6.3 22.3 3.3 17Z M7 3.3C12.3 .3 22.3 17.7 17 20.7S1.7 6.3 7 3.3Z M11.5 12h1"),
    BACKSPACE("M2 11 7 5a2 2 0 0 1 1.6-.8H20A2 2 0 0 1 22 6v12a2 2 0 0 1-2 1.8H8.6A2 2 0 0 1 7 19l-5-6a1.55 1.55 0 0 1 0-2Z M11 9l6 6m-6 0 6-6"),
    AIM("M4.5 12a7.5 7.5 0 1 0 15 0a7.5 7.5 0 1 0-15 0 M12 2v3M2 12h3m7 7v3m7-10h3M11.35 12h1.3"),
    UP("M12 20V4m-7 7 7-7 7 7"), FORWARD("M4 12h16m-7-7 7 7-7 7"),
    END("M3 12h13m-6-6 6 6-6 6M21 5v14"),
    LOCK("M8 10h8q3.5 0 3.5 3.5v4Q19.5 21 16 21H8Q4.5 21 4.5 17.5v-4Q4.5 10 8 10Z M8 10V7a4 4 0 0 1 8 0v3m-4 4v3"),
    UNDO("M9 5 3 11l6 6M3 11h10a8 8 0 0 1 8 8"),
    MOUSE("M5 9a7 7 0 0 1 14 0v6a7 7 0 0 1-14 0Z M5 11h14m-7 0V2"),
    DEVICE("M4 17V6q0-2 2-2h12q2 0 2 2v11ZM2 20h20")
}

@Composable
internal fun Glyph(icon: Mark, dp: Dp = 21.dp, color: Color = Ink, flip: Boolean = false) {
    val path = remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    Canvas(Modifier.size(dp)) {
        val unit = size.width / 24f
        if (flip) translate(size.width) { scale(-unit, unit, Offset.Zero) { glyphPath(icon, path, color) } }
        else scale(unit, unit, Offset.Zero) { glyphPath(icon, path, color) }
    }
}

private fun DrawScope.glyphPath(icon: Mark, path: Path, color: Color) {
    drawPath(path, color, style = if (icon.filled) Fill else Stroke(
        width = if (icon == Mark.AUDIO) 2.4f else 1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    if (icon == Mark.MOUSE) drawArc(color, 180f, 90f, true, Offset(5f, 2f), Size(14f, 14f))
}

@Composable
internal fun RoundAction(
    icon: Mark, label: String, enabled: Boolean = true, active: Boolean = false, small: Boolean = false,
    action: () -> Unit
) {
    Box(Modifier.size(if (small) 46.dp else 58.dp).alpha(if (enabled) 1f else .48f)
        .clip(ToolShape).background(if (active) ActiveGlass else Glass)
        .border(1.dp, if (active) Gold.copy(alpha = .45f) else Hairline, ToolShape)
        .semantics { contentDescription = label }.clickable(enabled = enabled, role = Role.Button, onClick = action),
        contentAlignment = Alignment.Center) {
        Glyph(icon, if (small) 20.dp else 23.dp, if (active) Gold else Ink)
    }
}

@Composable
internal fun CatBadge() {
    val silhouette = remember {
        PathParser().parsePathString(
            "M4.2 14L5 5Q5.5 3 7.3 4.3L12.6 8.4Q16 7.6 19.4 8.4L24.7 4.3Q26.5 3 27 5L27.8 14Q32 28 16 28Q0 28 4.2 14Z"
        ).toPath()
    }
    Canvas(Modifier.size(43.dp).clip(RoundedCornerShape(15.dp)).background(GoldKey).padding(6.dp)) {
        scale(size.width / 32f, size.height / 32f, Offset.Zero) {
            drawPath(silhouette, Graphite)
            drawOval(Gold, Offset(9.4f, 14.3f), Size(3.6f, 4.8f))
            drawOval(Gold, Offset(19f, 14.3f), Size(3.6f, 4.8f))
            drawCircle(Gold, 1.35f, Offset(16f, 20f))
        }
    }
}
