package local.wearshifter.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque

enum class PointerButton(val wire: Int) { LEFT(1), RIGHT(2) }
enum class ButtonPhase(val wire: Int) { UP(0), DOWN(1) }
enum class ControlCommand(val wire: Int) {
    HEARTBEAT_PAUSED(0), HEARTBEAT_ACTIVE(1), RESUME(2), PAUSE(3), RELEASE_ALL(4), RECENTER(5), HELLO(6), DISCONNECT(7),
    VOLUME_UP(8), VOLUME_DOWN(9);
    val isVolume get() = this == VOLUME_UP || this == VOLUME_DOWN
}
enum class DesktopAction(val wire: Int) { MISSION_CONTROL(1), APP_WINDOWS(2), PREVIOUS_SPACE(3), NEXT_SPACE(4), ZOOM_IN(5), ZOOM_OUT(6), NAVIGATE_PREVIOUS(7), NAVIGATE_NEXT(8) }
sealed interface EventMessage {
    data class Button(val button: PointerButton, val phase: ButtonPhase) : EventMessage
    data class Scroll(val delta: Int, val horizontal: Int = 0, val twoFinger: Boolean = false) : EventMessage
    data class Control(val command: ControlCommand) : EventMessage
    data class Pointer(val dx: Float, val dy: Float) : EventMessage
    data class Aim(val frame: AimFrame) : EventMessage
    data class Action(val action: DesktopAction) : EventMessage
    data class Voice(val payload: List<Byte>) : EventMessage {
        init { require(VoiceWire.valid(payload)) }
        val op get() = payload.first().toInt()
    }
}
data class EventPacket(val sequence: Int, val timeMillis: Long, val message: EventMessage) {
    val requiresResponse get() = message !is EventMessage.Scroll && message !is EventMessage.Pointer &&
        (message as? EventMessage.Aim)?.frame?.step?.streamsPosition != true
    fun encoded(): ByteArray {
        val type = when (message) { is EventMessage.Button -> 1; is EventMessage.Scroll -> if (message.twoFinger) 6 else 2; is EventMessage.Control -> 3; is EventMessage.Pointer -> 4; is EventMessage.Action -> 5; is EventMessage.Voice -> VoiceWire.TYPE; is EventMessage.Aim -> AimFrame.TYPE }
        val size = when (message) { is EventMessage.Button -> 10; is EventMessage.Scroll -> 16; is EventMessage.Control -> 9; is EventMessage.Pointer, is EventMessage.Aim -> 16; is EventMessage.Action -> 9; is EventMessage.Voice -> 8 + message.payload.size }
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        b.put(1).put(type.toByte()).putShort(sequence.toShort()).putInt(timeMillis.toInt())
        when (val m = message) {
            is EventMessage.Button -> b.put(m.button.wire.toByte()).put(m.phase.wire.toByte())
            is EventMessage.Scroll -> b.putInt(m.delta).putInt(m.horizontal)
            is EventMessage.Control -> b.put(m.command.wire.toByte())
            is EventMessage.Pointer -> { require(m.dx.isFinite() && m.dy.isFinite()); b.putFloat(m.dx).putFloat(m.dy) }
            is EventMessage.Action -> b.put(m.action.wire.toByte())
            is EventMessage.Voice -> b.put(m.payload.toByteArray())
            is EventMessage.Aim -> m.frame.write(b)
        }
        return b.array()
    }
    companion object {
        fun decode(data: ByteArray): EventPacket? {
            if (data.size < 8 || data[0].toInt() != 1) return null
            val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            b.get(); val type = b.get().toInt()
            val sequence = b.short.toInt() and 0xffff
            val time = b.int.toLong() and 0xffff_ffffL
            val message = when (type) {
                1 -> {
                    if (data.size != 10) return null
                    val button = PointerButton.entries.find { it.wire == b.get(8).toInt() } ?: return null
                    val phase = ButtonPhase.entries.find { it.wire == b.get(9).toInt() } ?: return null
                    EventMessage.Button(button, phase)
                }
                2, 6 -> {
                    // 兼容旧的 12 字节纵向包；新包固定 16 字节，先纵向后横向。
                    if (data.size != 16 && (type != 2 || data.size != 12)) return null
                    EventMessage.Scroll(b.int, if (data.size == 16) b.int else 0, type == 6)
                }
                3 -> {
                    if (data.size != 9) return null
                    val code = b.get().toInt()
                    EventMessage.Control(ControlCommand.entries.find { it.wire == code } ?: return null)
                }
                4 -> {
                    if (data.size != 16) return null
                    val x = b.float; val y = b.float
                    if (!x.isFinite() || !y.isFinite()) return null
                    EventMessage.Pointer(x, y)
                }
                5 -> {
                    if (data.size != 9) return null
                    val code = b.get().toInt()
                    val action = DesktopAction.entries.find { it.wire == code } ?: return null
                    EventMessage.Action(action)
                }
                VoiceWire.TYPE -> data.drop(8).takeIf(VoiceWire::valid)?.let(EventMessage::Voice) ?: return null
                AimFrame.TYPE -> EventMessage.Aim(AimFrame.read(b) ?: return null)
                else -> return null
            }
            return EventPacket(sequence, time, message)
        }
    }
}

/** 可靠事件 FIFO；滚动/像素增量拥塞合并。抬键前将像素位移封成一个屏障，避免释放后补跳。 */
class EventOutbox(private val capacity: Int = InputTuning.OUTBOX_CAPACITY) {
    private val reliable = ArrayDeque<EventMessage>()
    private var scroll = 0.0
    private var horizontalScroll = 0.0
    private var twoFingerScroll = 0.0
    private var twoFingerHorizontal = 0.0
    private var pointerX = 0.0
    private var pointerY = 0.0
    private var aim: EventMessage.Aim? = null
    // 绝对位置只保留最新一帧。点击、拖拽放开前先送出对应落点。
    fun aimAt(frame: AimFrame) {
        require(frame.step.streamsPosition)
        aim = EventMessage.Aim(frame)
    }
    private var nextSequence = 0
    private fun pendingPointer(): EventMessage.Pointer? {
        val x = pointerX.coerceIn(-Float.MAX_VALUE.toDouble(), Float.MAX_VALUE.toDouble()).toFloat()
        val y = pointerY.coerceIn(-Float.MAX_VALUE.toDouble(), Float.MAX_VALUE.toDouble()).toFloat()
        return if (x != 0f || y != 0f) EventMessage.Pointer(x, y) else null
    }
    fun enqueue(message: EventMessage): Boolean {
        require(message !is EventMessage.Scroll && message !is EventMessage.Pointer)
        if (message is EventMessage.Aim && !message.frame.step.streamsPosition) aim=null
        if (message is EventMessage.Control && message.command in heartbeats)
            reliable.removeAll { it is EventMessage.Control && it.command in heartbeats }
        val barrier = if (message is EventMessage.Button) aim ?: if (message.phase == ButtonPhase.UP) pendingPointer() else null else null
        if (reliable.size + (if (barrier == null) 1 else 2) > capacity) return false
        if (barrier != null) {
            reliable.addLast(barrier)
            if (barrier is EventMessage.Pointer) { pointerX -= barrier.dx; pointerY -= barrier.dy }
            else aim = null
        }
        reliable.addLast(message)
        return true
    }
    fun addScroll(delta: Double, horizontal: Double = 0.0, twoFinger: Boolean = false) {
        if (twoFinger) {
            if (delta.isFinite() && (twoFingerScroll + delta).isFinite()) twoFingerScroll += delta
            if (horizontal.isFinite() && (twoFingerHorizontal + horizontal).isFinite()) twoFingerHorizontal += horizontal
            return
        }
        if (delta.isFinite() && (scroll + delta).isFinite()) scroll += delta
        if (horizontal.isFinite() && (horizontalScroll + horizontal).isFinite()) horizontalScroll += horizontal
    }
    fun addPointer(x: Double, y: Double) {
        if (x.isFinite() && (pointerX + x).isFinite()) pointerX += x
        if (y.isFinite() && (pointerY + y).isFinite()) pointerY += y
    }
    fun discardMovement() { aim=null; scroll = 0.0; horizontalScroll = 0.0; twoFingerScroll = 0.0; twoFingerHorizontal = 0.0; pointerX = 0.0; pointerY = 0.0 }
    // 长按连发最多预排一格。快速独立短按仍然逐次送达。
    fun canRepeatVolume() = reliable.none { it is EventMessage.Control && it.command.isVolume } && reliable.size < capacity - 1
    fun next(timeMillis: Long, auxiliary: () -> EventMessage.Voice? = { null }): EventPacket? {
        val message = reliable.peekFirst() ?: auxiliary() ?: pendingPointer() ?: if (scroll.toInt() != 0 || horizontalScroll.toInt() != 0)
            EventMessage.Scroll(scroll.toInt(), horizontalScroll.toInt()) else if (twoFingerScroll.toInt() != 0 || twoFingerHorizontal.toInt() != 0)
            EventMessage.Scroll(twoFingerScroll.toInt(), twoFingerHorizontal.toInt(), true) else aim ?: return null
        return EventPacket(nextSequence, timeMillis and 0xffff_ffffL, message)
    }
    fun committed(packet: EventPacket) {
        check(packet.sequence == nextSequence)
        if (reliable.peekFirst() == packet.message) reliable.removeFirst()
        else when (val message = packet.message) {
            is EventMessage.Scroll -> if (message.twoFinger) { twoFingerScroll -= message.delta; twoFingerHorizontal -= message.horizontal } else { scroll -= message.delta; horizontalScroll -= message.horizontal }
            is EventMessage.Pointer -> { pointerX -= message.dx; pointerY -= message.dy }
            is EventMessage.Aim -> if (aim == message) aim = null
            is EventMessage.Voice -> Unit
            else -> error("可靠事件顺序不一致")
        }
        nextSequence = (nextSequence + 1) and 0xffff
    }
    fun restoreUnreliable(packet: EventPacket): Boolean {
        when (val message = packet.message) {
            is EventMessage.Scroll -> addScroll(message.delta.toDouble(), message.horizontal.toDouble(), message.twoFinger)
            is EventMessage.Pointer -> {
                // 已发出的位移重试必须位于排队的抬键之前。
                if (reliable.any { it is EventMessage.Button && it.phase == ButtonPhase.UP }) {
                    if (reliable.size >= capacity) return false
                    reliable.addFirst(message)
                } else addPointer(message.dx.toDouble(), message.dy.toDouble())
            }
            else -> Unit
        }
        return true
    }
    fun safetyStop(command: ControlCommand) { reliable.clear(); discardMovement(); reliable.addLast(EventMessage.Control(command)) }
    fun reset(firstSequence: Int = 0) {
        require(firstSequence in 0..0xffff)
        reliable.clear(); discardMovement(); nextSequence = firstSequence
    }
    companion object { private val heartbeats = setOf(ControlCommand.HEARTBEAT_ACTIVE, ControlCommand.HEARTBEAT_PAUSED) }
}

/** 屏幕与音量键可以同时按住同一鼠标键；一个输入松开不能抢先释放另一个输入。 */
class ButtonOwnership {
    private val owners = mutableMapOf<PointerButton, MutableSet<String>>()
    val pressed: Set<PointerButton> get() = owners.filterValues { it.isNotEmpty() }.keys.toSet()
    fun press(button: PointerButton, token: String): Boolean {
        val set = owners.getOrPut(button) { mutableSetOf() }
        val first = set.isEmpty()
        return set.add(token) && first
    }
    fun release(button: PointerButton, token: String): Boolean {
        val set = owners[button] ?: return false
        return set.remove(token) && set.isEmpty()
    }
    fun releasePrefix(prefix: String): Set<PointerButton> = pressed.filter { button ->
        owners[button]?.removeAll { it.startsWith(prefix) }
        owners[button]?.isEmpty() == true
    }.toSet()
    fun clear() { owners.clear() }
}


data class TimedMotion(val nanos: Long, val rotation: Vector3, val gravity: Vector3)
class ClickMotionGuard(val windowMillis: Long = InputTuning.CLICK_GUARD_MILLIS,
                       private val bufferMillis: Long = windowMillis) {
    private val pending = ArrayDeque<TimedMotion>()
    private var blockedUntil = Long.MIN_VALUE
    fun add(sample: TimedMotion) { if (sample.nanos > blockedUntil) pending.addLast(sample) }
    fun press(nowNanos: Long) { pending.clear(); blockedUntil = nowNanos + windowMillis * 1_000_000 }
    fun ready(nowNanos: Long): List<TimedMotion> {
        val cutoff = nowNanos - bufferMillis * 1_000_000
        val result = mutableListOf<TimedMotion>()
        while (pending.isNotEmpty() && pending.first.nanos <= cutoff) result += pending.removeFirst()
        return result
    }
    fun clear() { pending.clear(); blockedUntil = Long.MIN_VALUE }
}

/** 每次触摸独立判断主轴；未过拖动阈值时不发送，锁定后忽略另一轴。 */
class ScrollAxisLock(private val touchSlop: Float) {
    enum class Axis { HORIZONTAL, VERTICAL }
    var axis: Axis? = null; private set
    private var x = 0f
    private var y = 0f
    fun move(dx: Float, dy: Float): Pair<Float, Float>? {
        if (!dx.isFinite() || !dy.isFinite()) return null
        if (axis == null) {
            x += dx; y += dy
            if (maxOf(kotlin.math.abs(x), kotlin.math.abs(y)) <= touchSlop) return null
            axis = if (kotlin.math.abs(x) > kotlin.math.abs(y)) Axis.HORIZONTAL else Axis.VERTICAL
            // 首次只发送越过阈值的部分，避免起步跳动。
            return if (axis == Axis.HORIZONTAL) Pair(x - kotlin.math.sign(x) * touchSlop, 0f)
                else Pair(0f, y - kotlin.math.sign(y) * touchSlop)
        }
        return if (axis == Axis.HORIZONTAL) Pair(dx, 0f) else Pair(0f, dy)
    }
}
