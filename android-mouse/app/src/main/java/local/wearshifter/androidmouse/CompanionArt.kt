package local.wearshifter.androidmouse

import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.*

internal class Characters(val cat: ImageBitmap, val mouse: ImageBitmap)
internal val LocalCharacters = staticCompositionLocalOf<Characters?> { null }

// 在后台解码一次。黑猫只取原图集右下象限，触摸采样和逐帧绘制都不解码图片。
@Suppress("DEPRECATION")
@Composable
internal fun rememberCharacters(): Characters? {
    val resources = LocalContext.current.resources
    return produceState<Characters?>(null, resources) {
        value = withContext(Dispatchers.IO) {
            val cat = if (BuildConfig.COMPACT_ART) {
                BitmapFactory.decodeResource(resources, R.raw.companion_atlas)?.asImageBitmap()
            } else resources.openRawResource(R.raw.companion_atlas).use { input ->
                val decoder = BitmapRegionDecoder.newInstance(input, false) ?: return@withContext null
                try {
                    val region = android.graphics.Rect(decoder.width / 2, decoder.height / 2, decoder.width, decoder.height)
                    decoder.decodeRegion(region, null)?.asImageBitmap()
                } finally { decoder.recycle() }
            }
            if (cat == null) return@withContext null
            val options = BitmapFactory.Options().apply { inSampleSize = if (BuildConfig.COMPACT_ART) 1 else 2; inScaled = false }
            val mouse = BitmapFactory.decodeResource(resources, R.raw.cheese_mouse, options) ?: return@withContext null
            Characters(cat, mouse.asImageBitmap())
        }
    }.value
}

private val Home = Offset(.5f, .389f)
private const val TrailMs = 820L
internal data class Paw(val point: Offset, val angle: Float, val time: Long)

// 独立的本地指针。只让绘制阶段读取位置，不让角色触发整页重组或发出鼠标事件。
internal class PointerScene {
    var position by mutableStateOf(Home)
        private set
    var facingRight = false
        private set
    private var lastStep = Home
    val steps = ArrayDeque<Paw>(10)

    fun recenter() {
        position = Home
        lastStep = Home
        steps.clear()
        facingRight = false
    }

    fun move(delta: Offset, size: IntSize, speed: Float, time: Long) {
        if (size.width <= 0 || size.height <= 0) return
        val p = Offset((position.x + delta.x * speed / size.width).coerceIn(.063f, .937f),
            (position.y + delta.y * speed / size.height).coerceIn(.065f, .82f))
        if (abs(delta.x) > .9f) facingRight = delta.x > 0
        val dx = (p.x - lastStep.x) * size.width
        val dy = (p.y - lastStep.y) * size.height
        if (dx * dx + dy * dy > size.width * size.width * .005f &&
            time - (steps.lastOrNull()?.time ?: 0) > 52L) {
            if (steps.size >= 10) steps.removeFirst()
            steps.addLast(Paw(lastStep, atan2(dy, dx) * 180f / PI.toFloat() + 90f, time))
            lastStep = p
        }
        position = p
    }
}

private fun DrawScope.sprite(image: ImageBitmap, width: Float, height: Float) {
    scale(width / image.width, height / image.height, Offset.Zero) { drawImage(image) }
}

// 眼睛的坐标对应 627 × 627 图集格。保留原绒毛和眼睛轮廓，只移动瞳孔与高光。
private val eyeLight = Brush.radialGradient(
    listOf(Color(0xfffff1c1), Color(0xfff4d894), Color(0xffd5b467)), Offset(-7f, -8f), 62f
)
private val eyeDark = Brush.radialGradient(
    listOf(Color(0xff40342d), Color(0xff211813), Color(0xff160f0d)), Offset(-9f, -11f), 40f
)
private fun DrawScope.eye(x: Float, y: Float, rx: Float, ry: Float, look: Offset, blink: Float) {
    translate(x, y) {
        val corner = Offset(-rx, -ry)
        val extent = Size(rx * 2, ry * 2)
        drawOval(Color(0xff211b1d), corner, extent)
        if (blink < .98f) scale(1f, 1f - blink, Offset.Zero) {
            drawOval(eyeLight, corner, extent)
            translate(look.x, look.y) {
                drawCircle(eyeDark, 24f, Offset.Zero)
                drawCircle(Color(0xfffdfbf6), 4.6f, Offset(-9f, -11.5f))
                drawCircle(Color(0xcaffffff), 1.7f, Offset(-1f, -15f))
            }
        }
    }
}
private fun DrawScope.catFace(cat: ImageBitmap, side: Float, look: Offset, blink: Float) {
    scale(side / 627f, side / 627f, Offset.Zero) {
        sprite(cat, 627f, 627f)
        eye(236.5f, 318.5f, 48f, 46.6f, look, blink)
        eye(415.4f, 303.1f, 44.4f, 45.8f, look, blink)
    }
}

private fun DrawScope.paw(color: Color, at: Offset, angle: Float, width: Float) {
    translate(at.x, at.y) {
        rotate(angle, Offset.Zero) {
            scale(width / 24f, width / 24f, Offset.Zero) {
                drawOval(color, Offset(-7f, 0f), Size(14f, 10f))
                drawCircle(color, 3f, Offset(-8.7f, -1.9f))
                drawCircle(color, 3.2f, Offset(-3.3f, -7f))
                drawCircle(color, 3.2f, Offset(3.3f, -7f))
                drawCircle(color, 3f, Offset(8.7f, -1.9f))
            }
        }
    }
}

private fun smooth(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * (3 - 2 * t)
}

private fun DrawScope.spark(p: Offset, r: Float) {
    val c = Gold.copy(alpha = .68f)
    drawLine(c, p - Offset(0f, r), p + Offset(0f, r), r * .23f, StrokeCap.Round)
    drawLine(c, p - Offset(r * .76f, 0f), p + Offset(r * .76f, 0f), r * .23f, StrokeCap.Round)
    drawCircle(c, r * .31f, p)
}

private val arrow = PathParser().parsePathString(
    "M4 3.3C3.6 1.1 5.8.35 7.4 1.6L36.5 24.2Q40 27.6 34.7 28.3L23.1 29.7L15.2 39.9Q12.1 43.4 10.9 38.1Z"
).toPath()
private val ground = Brush.radialGradient(listOf(Color(0x7a06090c), Color.Transparent), Offset.Zero, 1f)
private val catGlow = Brush.radialGradient(listOf(Color(0x56a3b6c5), Color.Transparent), Offset.Zero, 1f)

private fun DrawScope.grid(gyro: Boolean, w: Float, h: Float) {
    val line = Color(0x1497a7bc)
    var x = w / 2 % 28f
    while (x < w) {
        drawLine(line, Offset(x, 0f), Offset(x, h - 57f), .92f)
        x += 28f
    }
    var y = h / 2 % 28f
    while (y < h - 57f) {
        drawLine(line, Offset(0f, y), Offset(w, y), .92f)
        y += 28f
    }
    if (gyro) return
    drawLine(Hairline, Offset(19f, h - 57f), Offset(w - 19f, h - 57f), 1f)
    val corner = Gold.copy(alpha = .44f)
    for (i in 0..2) {
        val p = Offset(if (i == 0) 20f else w - 20f, if (i == 2) h - 76f else 20f)
        drawLine(corner, p, p + Offset(if (i == 0) 12f else -12f, 0f), 1.25f, StrokeCap.Round)
        drawLine(corner, p, p + Offset(0f, if (i == 2) -12f else 12f), 1.25f, StrokeCap.Round)
    }
    translate(84f, h - 113f) {
        scale(144f, 130f, Offset.Zero) { drawCircle(catGlow, 1f, Offset.Zero) }
    }
    paw(Gold.copy(alpha = .37f), Offset(w * .80f, h * .17f), 125f, 16f)
    paw(Gold.copy(alpha = .31f), Offset(w * .856f, h * .23f), 164f, 13f)
    paw(Gold.copy(alpha = .26f), Offset(w * .766f, h * .27f), 146f, 11f)
    spark(Offset(w * .19f, h * .29f), 7f)
    spark(Offset(w * .245f, h * .26f), 4f)
    spark(Offset(w * .73f, h * .60f), 8f)
    spark(Offset(w * .78f, h * .56f), 4f)
}

private fun DrawScope.dial(calibrating: Boolean) {
    val color = if (calibrating) Gold else GoldText
    drawCircle(color.copy(alpha = .29f), 101f, Offset.Zero, style = Stroke(1.1f))
    repeat(48) { i ->
        val major = i % 6 == 0
        rotate(7.5f * i, Offset.Zero) {
            drawLine(if (major) color else color.copy(alpha = .46f), Offset(0f, -95f),
                Offset(0f, if (major) -85f else -91f), if (major) 2f else 1.4f, StrokeCap.Round)
        }
    }
    drawCircle(color, 4f, Offset(0f, -101f))
}

private fun DrawScope.drawMouse(image: ImageBitmap?, at: Offset, fit: Float, right: Boolean, gyro: Boolean) {
    translate(at.x, at.y) {
        if (image != null) scale(fit, fit, Offset.Zero) {
            translate(0f, 41f) { scale(40f, 7f, Offset.Zero) { drawCircle(ground, 1f, Offset.Zero) } }
            scale(if (right) -1f else 1f, 1f, Offset.Zero) {
                translate(-65f, -43.3f) { sprite(image, 130f, 86.6f) }
            }
        }
        if (!gyro) scale(fit, fit, Offset.Zero) {
            translate(-67f, -51f) {
                rotate(-7f, Offset.Zero) {
                    scale(.58f, .58f, Offset.Zero) {
                        drawPath(arrow, Graphite, style = Stroke(4f, join = StrokeJoin.Round))
                        drawPath(arrow, Gold)
                    }
                }
            }
        }
    }
}

private fun DrawScope.playfield(
    art: Characters?, scene: PointerScene, w: Float, h: Float, pressed: Boolean, blink: Float, now: Long
) {
    val pos = scene.position
    val edge = min(min(pos.x, 1f - pos.x), min(pos.y, .88f - pos.y))
    val fit = (.63f + .37f * smooth((edge - .06f) / .20f)) * if (pressed) .95f else 1f
    val x = pos.x * w
    // 贴边时逐步缩小，猫头蹲低，并把小鼠和猫耳的轮廓错开。
    val mx = x.coerceIn(76f * fit, w - 68f * fit)
    val near = smooth((150f - abs(mx - 83f)) / 88f) * smooth((pos.y - .49f) / .20f)
    val my = (pos.y * h).coerceIn(65f * fit, h - 118f - 46f * near)
    val target = Offset(mx, my)
    for (step in scene.steps) {
        val dt = now - step.time
        if (dt !in 0..TrailMs) continue
        val at = Offset(step.point.x * w, step.point.y * h)
        if ((target - at).getDistance() > 49f) {
            paw(Gold.copy(alpha = .6f * (1f - dt / TrailMs.toFloat())), at, step.angle, 15f)
        }
    }
    if (art != null) {
        val top = h - 193f + 27f * near
        val angle = atan2(mx - 83f, top + 77f - my)
        val tilt = (2f + 12f * angle).coerceIn(-13f, 15f)
        val gaze = angle - (tilt - 7f) * PI.toFloat() / 180f
        clipRect(0f, 0f, w, h - 57f) {
            translate(6f, top) {
                rotate(tilt, Offset(77f, 133f)) {
                    catFace(art.cat, 155f, Offset(20f * sin(gaze), -19f * cos(gaze)), blink)
                }
            }
        }
    }
    drawMouse(art?.mouse, target, fit, pressed && scene.facingRight, false)
}

@Composable
internal fun PointerArt(
    scene: PointerScene, gyro: Boolean, pressed: Boolean, calibrating: Boolean, enabled: Boolean, modifier: Modifier
) {
    val characters = LocalCharacters.current
    var tick by remember { mutableLongStateOf(0L) }
    var releasedAt by remember { mutableLongStateOf(0L) }
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(pressed, gyro, enabled) {
        if (gyro || !enabled) { held = false; releasedAt = 0L; return@LaunchedEffect }
        if (pressed) {
            held = true
            releasedAt = 0L
        } else if (held) {
            held = false
            releasedAt = SystemClock.uptimeMillis()
        } else return@LaunchedEffect
        // 抬手后只绘制到脚印淡出，静止时不持续申请刷新。
        do {
            withFrameMillis { tick = SystemClock.uptimeMillis() }
        } while (pressed || tick - releasedAt < TrailMs + 32L)
    }
    Box(modifier) {
        Canvas(Modifier.matchParentSize()) {
            if (size.minDimension <= 0f) return@Canvas
            val unit = minOf(density * 1.12f, size.width / 354f, size.height / 374f)
            scale(unit, unit, Offset.Zero) { grid(gyro, size.width / unit, size.height / unit) }
        }
        Canvas(Modifier.matchParentSize()) {
            if (size.minDimension <= 0f) return@Canvas
            val unit = minOf(density * 1.12f, size.width / 354f, size.height / 374f)
            val w = size.width / unit
            val h = size.height / unit
            scale(unit, unit, Offset.Zero) {
                if (gyro) {
                    val aim = Offset(w * .5f, h * .39f)
                    translate(aim.x, aim.y) { dial(calibrating) }
                    drawMouse(characters?.mouse, aim, if (pressed) .78f else .84f, false, true)
                } else {
                    val blink = if (releasedAt == 0L) 0f else (1f - abs(tick - releasedAt - 108L) / 108f).coerceIn(0f, 1f)
                    playfield(characters, scene, w, h, pressed, blink, tick)
                }
            }
        }
    }
}

@Composable
internal fun DraftCat() {
    val cat = LocalCharacters.current?.cat
    Canvas(Modifier.size(36.dp)) {
        if (cat != null) sprite(cat, size.width, size.height)
    }
}

@Composable
internal fun SpeechWave(level: Float, modifier: Modifier) {
    val cat = LocalCharacters.current?.cat
    var time by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameMillis { it }
        while (true) {
            withFrameMillis { time = (it - start) / 1000f }
            kotlinx.coroutines.delay(24)
        }
    }
    Canvas(modifier) {
        if (size.minDimension <= 0f) return@Canvas
        val unit = minOf(size.width / 320f, size.height / 158f)
        val a = time
        val volume = .34f + level.coerceIn(0f, 1f)
        translate(center.x, center.y) {
            scale(unit, unit, Offset.Zero) {
                repeat(24) { i ->
                    val n = i % 12
                    val x = (if (i < 12) -1f else 1f) * (84f + n * 6.2f)
                    val h = 3f + (11f - abs(n - 5f)) * 2.9f * volume * (.76f + .48f * sin(10f * a + i * 2.5f))
                    drawLine(Gold.copy(alpha = .93f - .028f * n), Offset(x, -h), Offset(x, h), 3.7f, StrokeCap.Round)
                }
                if (cat != null) translate(-74f, -74f + 3f * sin(a * 2.6f)) {
                    catFace(cat, 148f, Offset(12f * sin(a * 1.7f), -13f), 0f)
                }
            }
        }
    }
}
