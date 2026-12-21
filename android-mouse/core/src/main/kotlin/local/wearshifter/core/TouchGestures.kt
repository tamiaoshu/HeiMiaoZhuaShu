package local.wearshifter.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sign

enum class InputMode {
    GYROSCOPE, TOUCHPAD;
    companion object { fun restored(value: String?): InputMode = entries.firstOrNull { it.name == value } ?: GYROSCOPE }
}
data class TouchContact(val id: Long, val x: Float, val y: Float, val pressed: Boolean = true)
sealed interface GestureAction {
    data class Button(val button: PointerButton, val phase: ButtonPhase) : GestureAction
    data class Scroll(val horizontal: Float, val vertical: Float, val twoFinger: Boolean = false) : GestureAction
    data class Pointer(val dx: Float, val dy: Float) : GestureAction
    data class Action(val action: DesktopAction) : GestureAction
}
object TrackpadAcceleration {
    fun map(dx: Float, dy: Float, elapsedMillis: Long): Pair<Float, Float> {
        val speed = hypot(dx, dy) * 1000f / elapsedMillis.coerceAtLeast(1)
        val blend = min(speed / GestureTuning.TRACKPAD_FAST_SPEED_DP_PER_SECOND, 1f)
        val gain = GestureTuning.TRACKPAD_SLOW_GAIN + (GestureTuning.TRACKPAD_FAST_GAIN - GestureTuning.TRACKPAD_SLOW_GAIN) * blend
        return Pair(dx * gain, dy * gain)
    }
}

/** 纯逻辑：坐标为触摸像素，密度由 UI 注入。三指一次触发；捏合例外，按距离逐级触发。 */
class TouchGestures(
    private val tapSlop: Float,
    private val longPressMillis: Long = GestureTuning.LONG_PRESS_MILLIS,
    private val inputMode: InputMode = InputMode.GYROSCOPE,
    private val density: Float = 1f,
    private val desktopGestures: Boolean = true
) {
    private enum class Mode { IDLE, SINGLE, MOVE, DRAG, TWO, TWO_SCROLL, TWO_NAV, PINCH, THREE, LATCHED, IGNORE }
    private var mode = Mode.IDLE
    private var startedAt = 0L
    private var lastFrameAt = 0L
    private var tapEligible = true
    private val origins = linkedMapOf<Long, TouchContact>()
    private var active = emptyMap<Long, TouchContact>()
    private var axis = ScrollAxisLock(tapSlop)
    private var multiOrigin = Pair(0f, 0f)
    private var multiPrevious = Pair(0f, 0f)
    private var pinchAnchor = 0f
    private var navigationSent = false
    val deadlineMillis: Long? get() = if (tapEligible && (mode == Mode.SINGLE || mode == Mode.TWO)) startedAt + longPressMillis else null
    init { require(tapSlop.isFinite() && tapSlop > 0); require(longPressMillis > 0); require(density.isFinite() && density > 0) }

    fun advance(now: Long): List<GestureAction> {
        if (deadlineMillis?.let { now >= it } != true) return emptyList()
        tapEligible = false
        if (mode == Mode.SINGLE) { mode = Mode.DRAG; lastFrameAt = now; return listOf(button(ButtonPhase.DOWN)) }
        return emptyList()
    }
    fun frame(now: Long, contacts: List<TouchContact>): List<GestureAction> {
        if (contacts.any { !it.x.isFinite() || !it.y.isFinite() } || contacts.map { it.id }.distinct().size != contacts.size) return cancel()
        val output = advance(now).toMutableList()
        val current = contacts.filter { it.pressed }.associateBy { it.id }
        if (mode == Mode.IDLE) {
            if (current.isEmpty()) return output
            mode = Mode.SINGLE; startedAt = now; lastFrameAt = now
        } else if (active.keys.any { id -> contacts.none { it.id == id } }) return output + cancel()
        val added = current.keys - active.keys
        for (id in added) {
            if (origins.containsKey(id)) { if (mode == Mode.DRAG) output += button(ButtonPhase.UP); mode = Mode.IGNORE }
            origins[id] = current.getValue(id)
        }
        if (added.isNotEmpty() && origins.size > 1) {
            if (mode == Mode.DRAG) { output += button(ButtonPhase.UP); mode = Mode.IGNORE }
            else if (mode == Mode.SINGLE && origins.size == 2) {
                mode = Mode.TWO; multiOrigin = centroid(current.values); multiPrevious = multiOrigin
                pinchAnchor = span(current.values); axis = ScrollAxisLock(tapSlop)
            } else if ((mode == Mode.SINGLE || mode == Mode.TWO) && origins.size == 3 && current.size == 3) {
                mode = Mode.THREE; tapEligible = false; multiOrigin = centroid(current.values)
            } else mode = Mode.IGNORE
        }
        val moved = contacts.any { p -> origins[p.id]?.let { hypot(p.x - it.x, p.y - it.y) >= tapSlop } == true }
        when (mode) {
            Mode.SINGLE, Mode.MOVE, Mode.DRAG -> {
                val point = contacts.firstOrNull { it.id == origins.keys.first() }
                val previous = point?.let { active[it.id] }
                if (point != null && previous != null) {
                    val dx = point.x - previous.x; val dy = point.y - previous.y
                    var firstMove = false
                    if (mode == Mode.SINGLE && moved) { mode = Mode.MOVE; tapEligible = false; firstMove = true }
                    if (mode == Mode.MOVE && inputMode == InputMode.GYROSCOPE) {
                        axis.move(dx, dy)?.let { (x, y) -> if (x != 0f || y != 0f) output += GestureAction.Scroll(x, y) }
                    } else if ((mode == Mode.MOVE || mode == Mode.DRAG) && inputMode == InputMode.TOUCHPAD) {
                        var x = dx; var y = dy
                        if (firstMove) {
                            val origin = origins.getValue(point.id)
                            val totalX = point.x - origin.x; val totalY = point.y - origin.y
                            val distance = hypot(totalX, totalY)
                            val fraction = if (distance > 0) ((distance - tapSlop) / distance).coerceAtLeast(0f) else 0f
                            x = totalX * fraction; y = totalY * fraction
                        }
                        val (px, py) = TrackpadAcceleration.map(x / density, y / density, now - lastFrameAt)
                        if (px.isFinite() && py.isFinite() && (px != 0f || py != 0f)) output += GestureAction.Pointer(px, py)
                    } else if (mode == Mode.SINGLE && inputMode == InputMode.GYROSCOPE) axis.move(dx, dy)
                }
            }
            Mode.TWO, Mode.TWO_SCROLL, Mode.TWO_NAV, Mode.PINCH -> {
                if (moved) tapEligible = false
                val pair = contacts.filter { origins.containsKey(it.id) }
                if (pair.size == 2 && (current.size == 2 || current.isEmpty())) {
                    val center = centroid(pair); val distance = span(pair)
                    val translation = hypot(center.first - multiOrigin.first, center.second - multiOrigin.second)
                    val spread = abs(distance - pinchAnchor)
                    val wasPending = mode == Mode.TWO
                    if (mode == Mode.TWO) {
                        if (spread >= GestureTuning.PINCH_STEP_DP * density && spread > translation * GestureTuning.PINCH_DOMINANCE_RATIO) mode = Mode.PINCH
                        else if (translation >= tapSlop && translation > spread * GestureTuning.SCROLL_DOMINANCE_RATIO) mode = if (inputMode == InputMode.TOUCHPAD) Mode.TWO_SCROLL else Mode.TWO_NAV
                    }
                    if (mode == Mode.PINCH) {
                        val step = GestureTuning.PINCH_STEP_DP * density
                        var count = 0
                        while (abs(distance - pinchAnchor) >= step && count++ < GestureTuning.MAX_PINCH_STEPS_PER_FRAME) {
                            val direction = sign(distance - pinchAnchor)
                            if (desktopGestures) output += GestureAction.Action(if (direction > 0) DesktopAction.ZOOM_IN else DesktopAction.ZOOM_OUT)
                            pinchAnchor += direction * step
                        }
                    } else if (mode == Mode.TWO_SCROLL || mode == Mode.TWO_NAV) {
                        // 首帧包括此前累积的微小平移，复用原方向锁定。
                        val previous = if (wasPending) multiOrigin else multiPrevious
                        axis.move(center.first - previous.first, center.second - previous.second)?.let { (x, y) ->
                            if (mode == Mode.TWO_SCROLL && (x != 0f || y != 0f)) output += GestureAction.Scroll(x, y, true)
                        }
                        if (desktopGestures && !navigationSent && axis.axis == ScrollAxisLock.Axis.HORIZONTAL &&
                            abs(center.first - multiOrigin.first) >= GestureTuning.TWO_FINGER_NAVIGATION_DP * density) {
                            output += GestureAction.Action(if (center.first < multiOrigin.first) DesktopAction.NAVIGATE_NEXT else DesktopAction.NAVIGATE_PREVIOUS)
                            navigationSent = true
                        }
                    }
                    multiPrevious = center
                }
                if (mode != Mode.TWO && current.size < 2 && current.isNotEmpty()) mode = Mode.LATCHED
            }
            Mode.THREE -> {
                if (contacts.size == 3) {
                    val center = centroid(contacts); val x = center.first - multiOrigin.first; val y = center.second - multiOrigin.second
                    if (maxOf(abs(x), abs(y)) >= GestureTuning.THREE_FINGER_SWIPE_DP * density) {
                        val action = if (abs(x) > abs(y)) {
                            if (x < 0) DesktopAction.NEXT_SPACE else DesktopAction.PREVIOUS_SPACE
                        } else if (y < 0) DesktopAction.MISSION_CONTROL else DesktopAction.APP_WINDOWS
                        if (desktopGestures) output += GestureAction.Action(action); mode = Mode.LATCHED
                    }
                }
                if (current.size < 3) mode = Mode.LATCHED
            }
            else -> Unit
        }
        active = current; lastFrameAt = now
        if (current.isEmpty()) {
            when (mode) {
                Mode.SINGLE -> if (tapEligible) output += click(PointerButton.LEFT)
                Mode.TWO -> if (tapEligible) output += click(PointerButton.RIGHT)
                Mode.DRAG -> output += button(ButtonPhase.UP)
                else -> Unit
            }
            clear()
        }
        return output
    }
    fun cancel(): List<GestureAction> {
        val output = if (mode == Mode.DRAG) listOf(button(ButtonPhase.UP)) else emptyList()
        clear(); return output
    }
    private fun clear() { mode = Mode.IDLE; active = emptyMap(); origins.clear(); tapEligible = true; navigationSent = false; axis = ScrollAxisLock(tapSlop) }
    private fun button(phase: ButtonPhase) = GestureAction.Button(PointerButton.LEFT, phase)
    private fun click(button: PointerButton) = listOf(GestureAction.Button(button, ButtonPhase.DOWN), GestureAction.Button(button, ButtonPhase.UP))
    private fun centroid(points: Collection<TouchContact>) = Pair(points.sumOf { it.x.toDouble() }.toFloat() / points.size, points.sumOf { it.y.toDouble() }.toFloat() / points.size)
    private fun span(points: Collection<TouchContact>): Float { val p = points.toList(); return hypot(p[0].x - p[1].x, p[0].y - p[1].y) }
}
