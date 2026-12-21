package local.wearshifter.core

/** 一个复合设备：鼠标ID1、键盘ID2、多媒体ID3。ID由Android API单独传递。 */
object HidReports {
    const val MOUSE = 1
    const val KEYBOARD = 2
    const val CONSUMER = 3
    val descriptor: ByteArray get() = intArrayOf(
        0x05,1, 0x09,2, 0xA1,1, 0x85,MOUSE, 0x09,1, 0xA1,0,
        0x05,9, 0x19,1, 0x29,3, 0x15,0, 0x25,1, 0x75,1, 0x95,3, 0x81,2,
        0x75,5, 0x95,1, 0x81,3,
        0x05,1, 0x09,0x30, 0x09,0x31, 0x16,1,0x80, 0x26,0xFF,0x7F, 0x75,16, 0x95,2, 0x81,6,
        0x09,0x38, 0x15,0x81, 0x25,0x7F, 0x75,8, 0x95,1, 0x81,6,
        0x05,0x0C, 0x0A,0x38,2, 0x15,0x81, 0x25,0x7F, 0x75,8, 0x95,1, 0x81,6, 0xC0,0xC0,
        // 键盘：8位修饰键 + 保留字节 + 六键；包含标准LED输出报告。
        0x05,1, 0x09,6, 0xA1,1, 0x85,KEYBOARD,
        0x05,7, 0x19,0xE0, 0x29,0xE7, 0x15,0, 0x25,1, 0x75,1, 0x95,8, 0x81,2,
        0x75,8, 0x95,1, 0x81,3, 0x05,8, 0x19,1, 0x29,5, 0x75,1, 0x95,5, 0x91,2,
        0x75,3, 0x95,1, 0x91,3, 0x05,7, 0x19,0, 0x29,0x65, 0x15,0, 0x25,0x65, 0x75,8, 0x95,6, 0x81,0, 0xC0,
        // Consumer Control：一个16位Usage；0表示全部抬起。
        0x05,0x0C, 0x09,1, 0xA1,1, 0x85,CONSUMER, 0x15,0, 0x26,0xFF,3,
        0x19,0, 0x2A,0xFF,3, 0x75,16, 0x95,1, 0x81,0, 0xC0
    ).map { it.toByte() }.toByteArray()
    fun buttonBit(button: PointerButton) = if (button == PointerButton.LEFT) 1 else 2
    fun mouse(buttons: Int, dx: Int = 0, dy: Int = 0, wheel: Int = 0, pan: Int = 0): ByteArray {
        require(buttons in 0..7 && dx in -32767..32767 && dy in -32767..32767 && wheel in -127..127 && pan in -127..127)
        return byteArrayOf(buttons.toByte(), dx.toByte(), (dx shr 8).toByte(), dy.toByte(), (dy shr 8).toByte(), wheel.toByte(), pan.toByte())
    }
    fun keyboard(keys: Set<Int> = emptySet(), modifiers: Int = 0): ByteArray {
        require(modifiers in 0..255 && keys.size <= 6 && keys.all { it in 1..0x65 })
        return byteArrayOf(modifiers.toByte(), 0) + keys.sorted().map { it.toByte() }.toByteArray().copyOf(6)
    }
    fun consumer(usage: Int = 0): ByteArray {
        require(usage in 0..0x3FF)
        return byteArrayOf(usage.toByte(), (usage shr 8).toByte())
    }
    // Bluetooth HID Boot协议固定键盘ID1、鼠标ID2，不能沿用报告模式的ID。
    fun bootMouse(buttons: Int, dx: Int = 0, dy: Int = 0) = byteArrayOf((buttons and 7).toByte(), dx.coerceIn(-127,127).toByte(), dy.coerceIn(-127,127).toByte())
    fun releases(boot: Boolean = false): List<HidReport> = if (boot) listOf(HidReport(2, bootMouse(0)), HidReport(1, keyboard())) else
        listOf(HidReport(MOUSE, mouse(0)), HidReport(KEYBOARD, keyboard()), HidReport(CONSUMER, consumer()))
}
data class HidReport(val id: Int, val bytes: ByteArray)
enum class RemoteKey(val keyboard: Int? = null, val consumer: Int? = null) {
    UP(0x52), DOWN(0x51), LEFT(0x50), RIGHT(0x4F), ENTER(0x28), ESC(0x29), BACKSPACE(0x2A),
    BACK(consumer=0x224), HOME(consumer=0x223), VOLUME_UP(consumer=0xE9), VOLUME_DOWN(consumer=0xEA),
    MUTE(consumer=0xE2), PLAY_PAUSE(consumer=0xCD), PREVIOUS(consumer=0xB6), NEXT(consumer=0xB5)
}

/** 无回应报告按键有序、移动累积。抬键前封住本轮剩余位移，避免释放后补拖。 */
class HidOutbox(private val capacity: Int = InputTuning.OUTBOX_CAPACITY) {
    private data class Motion(var x: Double=0.0, var y: Double=0.0, var wheel: Double=0.0, var pan: Double=0.0)
    private sealed interface Item {
        data class Mouse(val buttons: Int, val motion: Motion? = null): Item
        data class Other(val report: HidReport): Item
    }
    private val queue = ArrayDeque<Item>()
    private var motion = Motion()
    private val heldKeys=mutableSetOf<Int>()
    private var heldConsumer:RemoteKey?=null
    var buttons = 0; private set
    var boot = false; private set
    fun reset(boot: Boolean = this.boot) { queue.clear(); motion=Motion(); buttons=0; heldKeys.clear(); heldConsumer=null; this.boot=boot }
    fun releaseAll() { reset(); HidReports.releases(boot).forEach { queue.addLast(Item.Other(it)) } }
    private fun hasMotion(m: Motion) = m.x.toInt()!=0 || m.y.toInt()!=0 || m.wheel.toInt()!=0 || m.pan.toInt()!=0
    private fun sealMotion() { if(hasMotion(motion))queue.addLast(Item.Mouse(buttons,motion)); motion=Motion() }
    fun discardMotion(){motion=Motion();queue.removeAll{it is Item.Mouse && it.motion!=null}}
    fun button(button: PointerButton, down: Boolean) = mouseButton(HidReports.buttonBit(button),down)
    fun mouseButton(bit: Int, down: Boolean): Boolean {
        require(bit==1 || bit==2 || bit==4)
        val new=if(down) buttons or bit else buttons and bit.inv()
        if(new==buttons)return true
        if(queue.size+2>capacity)return false
        if(down) motion=Motion() else sealMotion()
        buttons=new; queue.addLast(Item.Mouse(buttons));return true
    }
    fun move(x: Double,y: Double,wheel: Double=0.0,pan: Double=0.0) {
        if(x.isFinite() && (motion.x+x).isFinite())motion.x+=x
        if(y.isFinite() && (motion.y+y).isFinite())motion.y+=y
        if(!boot && wheel.isFinite() && (motion.wheel+wheel).isFinite())motion.wheel+=wheel
        if(!boot && pan.isFinite() && (motion.pan+pan).isFinite())motion.pan+=pan
    }
    fun key(key: RemoteKey, down: Boolean): Boolean {
        if(queue.size+2>capacity || (boot && key.consumer!=null))return false
        val report=if(key.keyboard!=null) {
            if(down && key.keyboard !in heldKeys && heldKeys.size>=6)return false
            if(down)heldKeys.add(key.keyboard) else heldKeys.remove(key.keyboard)
            HidReport(if(boot)1 else HidReports.KEYBOARD,HidReports.keyboard(heldKeys))
        } else {
            if(!down && heldConsumer!=key)return true
            if(down && heldConsumer!=null && heldConsumer!=key)queue.addLast(Item.Other(HidReport(HidReports.CONSUMER,HidReports.consumer())))
            heldConsumer=if(down)key else null
            HidReport(HidReports.CONSUMER,HidReports.consumer(if(down)key.consumer!! else 0))
        }
        queue.addLast(Item.Other(report));return true
    }
    fun currentReport(id:Int):ByteArray? = when(id) {
        if(boot)2 else HidReports.MOUSE -> if(boot)HidReports.bootMouse(buttons) else HidReports.mouse(buttons)
        if(boot)1 else HidReports.KEYBOARD -> HidReports.keyboard(heldKeys)
        else -> if(!boot && id==HidReports.CONSUMER)HidReports.consumer(heldConsumer?.consumer?:0) else null
    }
    private fun portion(m: Motion, mask: Int): HidReport {
        val limit=if(boot)127 else 32767
        val x=m.x.coerceIn(-limit.toDouble(),limit.toDouble()).toInt();val y=m.y.coerceIn(-limit.toDouble(),limit.toDouble()).toInt()
        val wheel=if(boot)0 else m.wheel.coerceIn(-127.0,127.0).toInt();val pan=if(boot)0 else m.pan.coerceIn(-127.0,127.0).toInt()
        return HidReport(if(boot)2 else HidReports.MOUSE, if(boot)HidReports.bootMouse(mask,x,y) else HidReports.mouse(mask,x,y,wheel,pan))
    }
    fun peek(): HidReport? = when(val item=queue.firstOrNull()) {
        is Item.Other -> item.report
        is Item.Mouse -> portion(item.motion ?: Motion(),item.buttons)
        null -> if(hasMotion(motion)) portion(motion,buttons) else null
    }
    fun committed(report: HidReport) {
        val item=queue.firstOrNull()
        if(item is Item.Other) { queue.removeFirst();return }
        val m=if(item is Item.Mouse)item.motion else motion
        if(m==null){queue.removeFirst();return}
        fun signed16(index:Int) = ((report.bytes[index].toInt() and 255) or (report.bytes[index+1].toInt() shl 8)).toShort().toInt()
        if(boot){m.x-=report.bytes[1].toInt();m.y-=report.bytes[2].toInt()}
        else {m.x-=signed16(1);m.y-=signed16(3);m.wheel-=report.bytes[5].toInt();m.pan-=report.bytes[6].toInt()}
        if(item is Item.Mouse && !hasMotion(m))queue.removeFirst()
    }
}
