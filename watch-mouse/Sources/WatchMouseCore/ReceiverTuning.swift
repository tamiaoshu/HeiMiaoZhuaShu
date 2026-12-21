// 自动生成，请只编辑 config/input-tuning.json，再运行 scripts/generate-input-tuning.py。
public enum ReceiverTuning {
    /// 左键拖拽精细模式最终位移倍率
    public static let dragSensitivityRatio: Double = 0.5
    /// 灵敏度菜单档位
    public static let sensitivityChoices: [Double] = [0.5, 0.75, 1.0, 1.5, 2.0]
    /// 死区菜单档位（度/秒）
    public static let deadzoneChoices: [Double] = [0.0, 0.5, 1.0, 2.0, 3.0, 5.0]
    /// 两轴共用滚动速度菜单档位
    public static let scrollSpeedChoices: [Double] = [0.25, 0.5, 0.75, 1.0, 1.5, 2.0, 3.0]
    /// 加速强度弱/标准/强
    public static let accelerationStrengthChoices: [Double] = [0.5, 1.0, 1.5]
    /// 无保存值时的灵敏度
    public static let defaultSensitivity: Double = 1.0
    /// 无保存值时的死区（度/秒）
    public static let defaultDeadzone: Double = 2.0
    /// 无保存值时的滚动速度
    public static let defaultScrollSpeed: Double = 1.0
    /// 无保存值时启用角度加速
    public static let defaultAccelerationEnabled: Bool = true
    /// 无保存值时的加速强度
    public static let defaultAccelerationStrength: Double = 1.0
    /// 无保存值时启用拖拽精细
    public static let defaultDragPrecisionEnabled: Bool = true
    /// 角度映射慢速像素增益
    public static let slowGain: Double = 14.0
    /// 角度映射快速像素增益
    public static let fastGain: Double = 42.0
    /// 角度增益插值的速度上限（度/秒）
    public static let fastSpeed: Double = 120.0
    /// 运动包断流丢弃阈值（秒）
    public static let maxMotionGap: Double = 0.25
    /// 系统双击时限内的光标距离阈值（点）
    public static let doubleClickDistance: Double = 4.0
    /// 光标回读重同步距离（点）
    public static let cursorResyncDistance: Double = 2.0
    /// 光标历史目标缓冲数
    public static let cursorRecentTargets: Int = 8
    /// 角度位移平滑时间（秒）
    public static let smoothingInterval: Double = 0.025
    /// 安卓高速输入的平滑时间（秒）
    public static let fastSmoothingInterval: Double = 0.012
    /// 角度光标输出周期（秒）
    public static let renderInterval: Double = 0.008333333333333333
    /// Mac 每秒状态日志间隔（秒）
    public static let statusInterval: Double = 1.0
    /// 失联松键检查周期（秒）
    public static let safetyInterval: Double = 0.1
    /// 无包输入会话失效阈值（秒）
    public static let inputTimeout: Double = 1.5
    /// 每一级原生捏合变化量绝对值
    public static let magnificationStep: Double = 0.1
    /// 导航单次辅助功能查询超时（秒）
    public static let navigationAXTimeout: Double = 0.1
    /// 导航可访问树查找预算（秒）
    public static let navigationSearchBudget: Double = 0.7
    /// 导航可访问树节点上限
    public static let navigationMaxNodes: Int = 2000
    /// 导航可访问树深度上限
    public static let navigationMaxDepth: Int = 24
}
