// 自动生成，请只编辑 config/input-tuning.json，再运行 scripts/generate-input-tuning.py。
package local.wearshifter.core

object GestureTuning {
    /** 长按进入拖拽的时间（毫秒） */
    const val LONG_PRESS_MILLIS: Long = 300L
    /** 系统点按位移阈值倍率 */
    const val TAP_SLOP_MULTIPLIER: Float = 1.0f
    /** 捏合跨一级所需距离（dp） */
    const val PINCH_STEP_DP: Float = 24.0f
    /** 三指主轴触发距离（dp） */
    const val THREE_FINGER_SWIPE_DP: Float = 48.0f
    /** 单帧最多发出的捏合级数 */
    const val MAX_PINCH_STEPS_PER_FRAME: Int = 32
    /** 触控板慢滑增益 */
    const val TRACKPAD_SLOW_GAIN: Float = 1.0f
    /** 触控板快滑增益 */
    const val TRACKPAD_FAST_GAIN: Float = 4.0f
    /** 触控板达到快滑增益的速度（dp/s） */
    const val TRACKPAD_FAST_SPEED_DP_PER_SECOND: Float = 700.0f
    /** 捏合距离变化相对于平移的判定倍率 */
    const val PINCH_DOMINANCE_RATIO: Float = 1.5f
    /** 平移相对于捏合距离变化的判定倍率 */
    const val SCROLL_DOMINANCE_RATIO: Float = 0.75f
    /** 双指横滑导航触发距离（dp）；每轮只触发一次 */
    const val TWO_FINGER_NAVIGATION_DP: Float = 48.0f
}
object InputTuning {
    /** 语音输入框无变化后确认当前片段（毫秒） */
    const val VOICE_CONFIRM_MILLIS: Long = 2000L
    /** 语音输入无变化后自动退出（毫秒） */
    const val VOICE_IDLE_MILLIS: Long = 30000L
    /** 长按音量上键进入语音的时长（毫秒） */
    const val VOICE_VOLUME_HOLD_MILLIS: Long = 500L
    /** 点击后陀螺仪位移保护（毫秒） */
    const val CLICK_GUARD_MILLIS: Long = 100L
    /** 点击前保留的近期运动（毫秒） */
    const val MOTION_BUFFER_MILLIS: Long = 12L
    /** 高速陀螺仪采样周期（微秒） */
    const val FAST_SENSOR_PERIOD_MICROS: Int = 5000
    /** 运行/暂停心跳间隔（毫秒） */
    const val HEARTBEAT_MILLIS: Long = 500L
    /** 传感器请求周期（微秒） */
    const val SENSOR_PERIOD_MICROS: Int = 10000
    /** 安卓速率日志周期（毫秒） */
    const val STATUS_INTERVAL_MILLIS: Long = 1000L
    /** 退后台发送安全消息的等待窗口（毫秒） */
    const val BACKGROUND_RELEASE_MILLIS: Long = 250L
    /** GATT 写回调超时（毫秒） */
    const val WRITE_TIMEOUT_MILLIS: Long = 1000L
    /** 连接超时/重试周期（毫秒） */
    const val RECONNECT_MILLIS: Long = 1500L
    /** 按下震动时长（毫秒） */
    const val HAPTIC_MILLIS: Long = 12L
    /** 事件队列容量（包括抬键前位移屏障） */
    const val OUTBOX_CAPACITY: Int = 64
    /** 专用通道连接和首个HELLO确认超时（毫秒） */
    const val DEDICATED_HANDSHAKE_MILLIS: Long = 8000L
    fun volumeButton(keyCode: Int): PointerButton? = when (keyCode) { 25 -> PointerButton.LEFT; 24 -> PointerButton.RIGHT; else -> null }
}
object HidTuning {
    /** 触摸滚动像素换为HID滚轮刻度 */
    const val SCROLL_PIXELS_PER_TICK: Double = 24.0
    /** HID恢复间隔（毫秒） */
    const val RETRY_MILLIS: Long = 1000L
    /** 代理/注册/连接单阶段超时（毫秒） */
    const val OPERATION_TIMEOUT_MILLIS: Long = 8000L
    /** HID报告泵周期（毫秒） */
    const val REPORT_INTERVAL_MILLIS: Long = 8L
    /** 连续恢复失败上限 */
    const val MAX_RECOVERY_ATTEMPTS: Int = 3
    /** 系统可发现请求时长（秒） */
    const val DISCOVERABLE_SECONDS: Int = 300
    /** 切通用方式前等待旧专用输入租约释放（毫秒） */
    const val DEDICATED_RELEASE_GRACE_MILLIS: Long = 1600L
    /** 左键拖拽精细模式最终位移倍率 */
    const val dragSensitivityRatio: Double = 0.5
    /** 灵敏度菜单档位 */
    val sensitivityChoices: List<Double> = listOf(0.5, 0.75, 1.0, 1.5, 2.0)
    /** 死区菜单档位（度/秒） */
    val deadzoneChoices: List<Double> = listOf(0.0, 0.5, 1.0, 2.0, 3.0, 5.0)
    /** 两轴共用滚动速度菜单档位 */
    val scrollSpeedChoices: List<Double> = listOf(0.25, 0.5, 0.75, 1.0, 1.5, 2.0, 3.0)
    /** 加速强度弱/标准/强 */
    val accelerationStrengthChoices: List<Double> = listOf(0.5, 1.0, 1.5)
    /** 无保存值时的灵敏度 */
    const val defaultSensitivity: Double = 1.0
    /** 无保存值时的死区（度/秒） */
    const val defaultDeadzone: Double = 2.0
    /** 无保存值时的滚动速度 */
    const val defaultScrollSpeed: Double = 1.0
    /** 无保存值时启用角度加速 */
    const val defaultAccelerationEnabled: Boolean = true
    /** 无保存值时的加速强度 */
    const val defaultAccelerationStrength: Double = 1.0
    /** 无保存值时启用拖拽精细 */
    const val defaultDragPrecisionEnabled: Boolean = true
    /** 角度映射慢速像素增益 */
    const val slowGain: Double = 14.0
    /** 角度映射快速像素增益 */
    const val fastGain: Double = 42.0
    /** 角度增益插值的速度上限（度/秒） */
    const val fastSpeed: Double = 120.0
    /** 运动包断流丢弃阈值（秒） */
    const val maxMotionGap: Double = 0.25
}
