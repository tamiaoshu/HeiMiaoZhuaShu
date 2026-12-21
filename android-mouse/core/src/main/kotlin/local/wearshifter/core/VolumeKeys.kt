package local.wearshifter.core

enum class VolumeKeyMode { COMPUTER, MOUSE, PHONE;
    companion object {
        fun restored(value: String?) = entries.firstOrNull { it.name == value } ?: COMPUTER
    }
}

/** 按下时决定归属。系统派发的长按重复只用于音量，不自行启动定时器。 */
class VolumeKeys {
    enum class Action { SYSTEM, CONSUMED, MOUSE_DOWN, MOUSE_UP, LOUDER, QUIETER }
    private data class Held(val mode: VolumeKeyMode, var lastStep: Long, var cancelled: Boolean = false)
    private val held = mutableMapOf<Int, Held>()

    fun cancel() { held.values.forEach { it.cancelled = true } }

    fun handle(keyCode: Int, down: Boolean, repeat: Int, time: Long, mode: VolumeKeyMode): Action {
        if (keyCode != 24 && keyCode != 25) return Action.SYSTEM
        if (!down) {
            val entry = held.remove(keyCode) ?: return Action.SYSTEM
            return if (!entry.cancelled && entry.mode == VolumeKeyMode.MOUSE) Action.MOUSE_UP else Action.CONSUMED
        }
        if (repeat == 0) {
            held.remove(keyCode)
            if (mode == VolumeKeyMode.PHONE) return Action.SYSTEM
            held[keyCode] = Held(mode, time)
            if (mode == VolumeKeyMode.MOUSE) return Action.MOUSE_DOWN
        } else {
            val entry = held[keyCode] ?: return Action.SYSTEM
            if (mode != entry.mode) entry.cancelled = true
            if (entry.cancelled || mode != VolumeKeyMode.COMPUTER || time - entry.lastStep < 110L) return Action.CONSUMED
            entry.lastStep = time
        }
        return if (keyCode == 24) Action.LOUDER else Action.QUIETER
    }
}
