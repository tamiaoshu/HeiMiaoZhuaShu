# 黑喵抓鼠 · Mac 接收端与 WatchMouse 手表端

用戴在手腕上的 Apple Watch 控制 Mac 光标。手表读取手腕转动，通过蓝牙发给 Mac 菜单栏应用。目前有光标移动和手势采集，还没有手势点击。

需要 macOS 14、watchOS 11、Xcode 和 XcodeGen。

```bash
swift test
```

本机 Mac 接收器的一键构建安装（首次会配置固定代码签名证书，可能需要钥匙串确认）：

```bash
./scripts/install-mac.sh
```

固定安装到 `/Applications/黑喵抓鼠.app`。1.8.0 的安装脚本默认仅构建本机架构，单独执行 `build-app.sh` 仍默认生成通用版。只构建、不安装时，先完成一次 `./scripts/setup-signing.sh`，再运行 `./scripts/build-app.sh`。

```bash
./scripts/install-watch.sh <手表 UDID>
```

手表 UDID 用 `xcrun devicectl list devices` 查看。签名用的是个人免费团队，描述文件约 7 天过期，过期后重新运行安装脚本。

## 使用

微信、QQ、飞书等聊天软件的自绘输入框有时不会向 macOS 提供光标位置。开启「接收语音输入」后，在工字形指针处点一次，90 秒内开始手机输入。接收器只绑定点过的前台窗口，切换应用、重新点击或本机按键会中断本次远程编辑。普通输入框仍按照系统返回的焦点和选区实时编辑。

搭配 AndroidMouse 1.8.4 和 Mac 构建 37 使用时，已配对的聊天输入会话在选字确认后立即提交。组字中的拼音留在手机，听写在松手完成校正后写入，只有点「发送」才会按回车。旧版手机仍可在停输约 2 秒或点「完成」后写入。自动纠错不会退格删除电脑原有文字。

1. 打开 `/Applications/黑喵抓鼠.app`，允许蓝牙。在菜单栏找黑猫和小老鼠图标。连接后旁边会显示接收频率，实心圆点表示已开启光标控制。
2. 打开手表应用，等它显示“已连接 Mac”，点“开始光标”。菜单栏应显示每秒收到的包数。
3. 在 Mac 菜单里打开“控制光标”，第一次需要授予辅助功能权限。

暂停有两种方式：手表上双指互点，或在 Mac 上按 `⌃⌥⌘P`。手转到极限时先暂停、回正，再继续。

## 运动映射

从 Mac 1.9.0 起，已订阅屏幕跟随的手机还会收到当前屏幕的逻辑尺寸、灵敏度和加速设置。黑喵抓鼠 Android 1.15.1 用这些参数计算全屏匀速指向的位移，默认是相对移动基准的 120%。旧手机忽略附加帧。

AndroidMouse 1.9.0 起可在「陀螺仪 → 屏幕指向」选择目标显示器。Mac 1.8.0（构建 42）在配对连接上通告可用屏幕，向订阅的手机发送插拔提醒、当前显示器和静止阈值。光标进入相邻显示器时，手机从实际落点继续跟随，旧屏幕迟到的坐标会被忽略。AndroidMouse 1.12.0 会按电脑与显示器恢复范围和防抖设置，可直接切换相对移动与屏幕指向。手机只发送所选屏幕的归一化坐标，Mac 按该屏的全局边界定位，保留按键拖拽，不叠加相对移动的速度和加速。五点校准时会显示金色预览指针和停稳进度环。预览只在当前屏幕和校准步骤生效，不移动系统鼠标。校准引导不会抢焦点，暂停或断线后关闭。用法见 [屏幕指向](../android-mouse/README.md#屏幕指向)。

- 用重力判断方向，手心朝下或侧立时，向右转都是光标向右。
- 灵敏度、X/Y 反向、死区、滚动速度/方向、加速开关/强度及拖拽精细模式均可在 Mac 菜单调整，立即生效并在重启后保留。手机不用重装。
- 手表发送角度增量，Mac 再换算成像素，所以灵敏度和方向反转都在 Mac 菜单里调，不用重装手表应用。

## 日志

默认在 `~/Library/Logs/WatchMouse/` 写入连接事件和每分钟摘要，每次启动最多记录 2 MiB。仅在启动时设置 `WATCHMOUSE_DIAGNOSTICS=1` 才会启用每秒统计和逐帧 `packets-*.csv`，诊断模式不受上述上限约束。

## 安卓语音输入

Mac 1.9.2 支持用手机在微信和双开的第二个微信中打字、听写。用手机鼠标点一下微信主窗口底部打字框的中间，再打开手机键盘或按住说话。松手后写入校正过的文字，点「发送」才会按回车。切换微信窗口或断线重连后，请重新点击目标输入框。

WatchMouse 1.5.0 的「接收语音输入」默认关闭，独立于「控制光标」。开启后，需要系统辅助功能权限，且只接收已握手并选中的专用输入源：配对的 RFCOMM 或加密的 BLE 语音特征 `6E0F6A13-5B1C-4C7E-9B57-3A6C2D8F1A01`。通用 HID 模式只向当前配对主机发送文字，编辑时可复用已有的 RFCOMM 连接。语音会话绑定前台应用和焦点控件。切换设备或输入框会使原会话失效。

安卓 1.6.0 可按住直接听写，也可点键盘单独打字。Mac 1.5.0 会在连续输入前核对上次文字对应的插入点。撤回长句时，支持设置选区的输入框会先核对本轮待撤回范围，再一次删除。切换焦点、主动移动插入点或无法核实时停止编辑，不重试删除。

安卓编辑区左下角的「完成」只结束输入。「发送 ↵」单独提交一次回车，先确认所有文字和当前焦点，不自动重发。按住退格和方向键逐步加速。全选后一次退格可清空聊天框。Mac 上已有选区时可直接退格或输入新文字替换。手机键盘打开后再在同一控件选字，允许新的单次按键或新片段，旧纠错与回车不能接管该选区。

在已配对的 RFCOMM 连接中，Mac 首次获取不到网页输入焦点时会请求应用提供辅助功能信息。等待期间绑定前台应用、窗口和设备，最长约 3.2 秒。手机保持心跳，只提交焦点检查帧，不发送正文和编辑按键。应用、窗口或本地输入发生变化会终止等待。已结束的会话可以再次确认「完成」，不会写入文字。

类型 7 复用 v1 事件头，带回应。负载首字节 0/1/2 表示开始、确认片段、结束。1.3 新增单字节 3/4/5，分别表示手动退格、左移、右移。1.3.2 的 RFCOMM 回应码 10 表示等待焦点，收到后安卓 1.4.1 才会发送单字节 6 检查原窗口。1.3.3 新增 7 全选、8 回车并结束。3/4/5 可附加 2–12 的单字节步数。回应码 2–9 分别指通用拒绝、没有输入焦点、选区已变化、密码框、接收开关关闭、缺少权限、目标已变化、编辑未确认。BLE 仍使用原有拒绝码。编辑首字节 `0x10 | 首片 0x04 | 尾片 0x08`，之后是小端 UInt16 删除字符数，其余是 UTF-8（仅首片可带删除数）。BLE 每包最多 20 字节，RFCOMM 事件最多 63 字节；字符可跨包，全部收齐并严格解码后才执行替换。重复序号不执行；拒绝或断线不重放。协议向量在 `Tests/WatchMouseCoreTests/Fixtures/voice-vectors.tsv`。

核对焦点后，通过 Core Graphics Unicode 键盘事件投递到目标进程；每次投递一个可见字符。Mac 暂用 ASCII 键盘布局避开本地输入法拦截，以公开 Text Input Sources API 在会话结束时恢复先前布局；用户主动改布局时停止会话并保留其选择。目标应用仍可能忽略事件携带的 Unicode。输入法纠错限于未封存片段。手动退格和左右移动可以编辑已有内容，要求原焦点、选区和插入点匹配，每次按键后读回插入点。遇到非空选区时本批只执行一步。框首退格无操作。语音不走剪贴板，Mac 日志只记录事件、字数与原因。

## 已知限制

- 手表保持运行靠 `physical-therapy` 延长运行会话，只适合自用，上架需要重新选择方案。

## 手势采集

用来判断抓握、连续抓握和张开手能否识别。这一步只采集和离线分析，还不会触发点击。

1. 在手表应用的光标页向下滑到采集页。
2. 依次录完列表里的每一轮：手势轮和“只震动”约 2 到 3 分钟，“只移动” 3 分钟，“日常操作”最长 30 分钟，可以提前结束。
3. 震动后默数一下再做手势，太快的样本会被丢弃。做错了点“作废”。

```bash
./scripts/pull-captures.sh <手表 UDID>
```

```bash
uv run analysis/analyze.py data/captures
```

采集文件只留在本地，`data/` 不进 Git。分析工具的自检：

```bash
uv run analysis/test_analyze.py
```

自检用的是合成数据，只说明工具没有算错，不代表真实识别率。

## TestFlight

使用自己的 Apple 开发者团队。请在 `project.yml` 和 `Release/ExportOptions.plist` 中替换 `YOURTEAMID`，并将 Bundle ID 换成你已注册的应用标识。

```bash
./scripts/release-testflight.sh
```

运行前要在 Xcode 的 Settings > Accounts 登录该团队的账号，并在 App Store Connect 创建对应的应用记录。重新上传前先递增 `project.yml` 的 `CURRENT_PROJECT_VERSION`。

TestFlight 只分发手表应用，Mac 菜单栏应用要另外安装。

## 实测结论（2026-11-04，Apple Watch Series 10）

- 连接时约 49 Hz，累计约 258 秒、12678 包，日志没有记录到丢包。
- 测试时打开了“控制光标”，灵敏度调到 2.0。
- 旧版锁屏后断开，约 84 秒才恢复。改为直连上次设备并同时扫描后，用户复测重连在 3 秒内。
- 未验证：手感是否达标、断开是手表锁屏还是 Mac 锁屏引起的、长时间运行、耗电、小目标定位精度。

## 安卓 1.1.2 与 Mac 接收器

AndroidMouse 1.12.0 默认用手机实体音量键调节 Mac 当前输出设备。Mac 1.8.0 每次调节约 1/16，菜单栏短暂显示百分比。音量事件保留鼠标拖拽，暂停后不再接收。固定音量的外接设备可能需要用设备本身的音量键。

安卓支持陀螺仪、触控板两种模式，点击/拖拽/双轴滚动/音量键、三指桌面动作、内容捏合，以及按场景处理的双指左右导航。完整手势表、菜单选项、安装命令、集中常量和故障排查见 [AndroidMouse README](../android-mouse/README.md)。本机安装路径 `/Applications/黑喵抓鼠.app`，当前版本为 Mac 1.9.2（构建 45）和安卓 1.15.1（构建 43）。

### 签名与更新

`./scripts/install-mac.sh` 复用 `WatchMouse Local Development` 固定签名，校验 Bundle ID `local.watchmouse.mac` 和本机证书指纹，备份并更新 `/Applications/黑喵抓鼠.app` 后启动。缺失配置/证书/私钥或试图用临时签名覆盖会停止。配置/公共证书在 `~/Library/Application Support/WatchMouse/Signing/`，备份在其同级 Backups。保留登录钥匙串原证书及私钥。

首次迁移需人工授予辅助功能一次并正常重启应用；后续同身份更新已实测保持授权，不操作 TCC 数据库。证书更换、丢失或过期仍需重新授权。只构建用 `./scripts/build-app.sh`，`WATCHMOUSE_BUILD_NUMBER=7` 可指定1至4位构建号。不要同时运行旧用户目录与 /Applications 两份。

### 调校与输入源

菜单持久化灵敏度、X/Y反向、角度死区、滚动速度/方向、加速开关/强度、默认半速的拖拽精细模式、八项多指动作开关及输入源选择。原 PointerMapper 角度增益仍为14→42，120度/秒达插值上限，强度0.5/1/1.5；关闭加速固定14，不另起曲线。触控板已在手机加速，Mac只做像素灵敏度/反向/拖拽比例，不过角度死区或二次加速。

源默认自动最近连接，也可手动固定；非选中源只统计。Watch 继续使用原15字节运动包、原手势采集不触发安卓动作。安卓GATT事件完整格式和32组共享字节向量见安卓文档；新增双指滚动标记独立于普通滚动，浏览器双指导航不会吞掉陀螺仪单指横滚。两端需配套新版。

### 原生捏合：未公开字段与失败处理

创建/投递CGEvent、NSEvent回读使用公开API，但捏合的事件类型29、子类型8及字段110/113/132 **未公开**。定义参考 [WebKit测试接口](https://github.com/WebKit/WebKit/blob/main/Tools/TestRunnerShared/spi/CoreGraphicsTestSPI.h)。AppKit视图处理机制见 [magnify(with:)](https://developer.apple.com/documentation/appkit/nsresponder/magnify(with:))。

启动同时检查放大/缩小完整 began→changed→ended 序列的类型、相位、增量。失败时菜单灰显“不可用”及原因，日志 `zoom-backend available=false reason=…`；运行中构造/回读失败也禁用并记录。检查只证明事件构造可用，不证明每个应用都会处理。投递在光标位置，每级±0.1，由目标地图/图片/画布处理；没有应用菜单、Command加减键或系统屏幕缩放回退。旧ZoomMenuMatcher/AX缩放遍历已删除；八项开关里放大/缩小指向原生捏合。用户已实机确认局部缩放正常。

### 其他动作与场景导航

- 调度中心/应用窗口：启动动态解析未公开 `CoreDockSendNotification`，通知 `com.apple.expose.awake` / `com.apple.expose.front.awake`。解析不到或返回错误即分别回退当前系统快捷键，菜单/日志显示实际后端；若后备停用/不可读，显示不可用。返回成功不等于视觉效果保证。
- 空间：只读当前系统快捷键，动态解析未公开 `CGSGetSymbolicHotKeyValue` / `CGSIsSymbolicHotKeyEnabled`（ID79/81；MC后备32/33）。查询接口缺失时仅接受完整显式偏好配置，读不到/停用则灰显原因，不猜默认、不改系统设置。需要相邻空间。
- 双指横滑：Android每轮只发一次上一/下一导航。普通应用继续横滚；浏览器将双指横滚用于历史导航，视频页/应用则点击上一/下一视频按钮。AXPress查找实际启用控件，不猜快进/音量按键。视频页面/按钮的识别范围及限制见安卓文档；找不到控件或前台改变则不操作并记录。浏览器需要横滚时关闭两个导航开关；陀螺仪单指横滚不变。此AX导航与已删除的AX缩放逻辑无关。

### 日志与安全

开启诊断模式后，日志位于 `~/Library/Logs/WatchMouse/`，每次运行创建 `status-时间.log`（ISO8601+key=value）与 `packets-时间.csv`（原角度字段+source）。每秒motion/event/pointer速率、接收/丢包、来源、online/selected/held和调校；`reconnectMs` 仅从本进程观察到离线至同一源恢复，含等待。首次连接`connectMs`是启动到首包；跨进程或新UUID没有连续起点，不能伪造纯连接耗时。触控板静止时pointerHz=0正常。

`zoom-native result=posted`仅证明已投递；`zoom-unavailable`有应用与原因，`zoom-backend`记录构造支持；Dock/空间有后端与实际键码日志。导航有 `navigation` / `navigation-unavailable`，记录应用、上下文、命中控件或原因。

暂停、后台、断开、切源、关闭控制、正常退出/SIGTERM松键；1.5秒无包租约、每100ms检查。SIGKILL、系统崩溃/断电不能退出清理。所有可调值集中 `config/input-tuning.json`，两端生成常量一致性用 `python3 scripts/generate-input-tuning.py --check` 验证。Watch、AirPods、phone-mouse源码未改，本机macOS/Xcode未升级。

## 已配对安卓：RFCOMM 专用通道

Mac 通过公开 IOBluetooth API 发布非持久 SDP 服务 `6E0F6A20-5B1C-4C7E-9B57-3A6C2D8F1A01`，仅接受已配对设备，退出移除服务。无需升级 macOS/Xcode、额外安装后台服务或重新辅助功能授权。

安卓已配对走安全 RFCOMM Socket，未配对保留原 BLE。流帧是 UInt16LE 长度（含kind，上限64）、UInt8 kind、payload；kind1原运动、kind2原事件、kind3序号/状态ACK。长度/类型非法关闭连接；断开只释放该输入源，不能误断另一个 Watch 来源。可靠事件被现有输入会话接受后确认，无回应位移/滚动沿用手机累积队列，所有输入复用原映射/安全/日志路径。首个 HELLO 未确认前手机不会显示已连接或允许输入。

AndroidMouse 1.6.0 与 WatchMouse 1.5.0 在通用 HID 模式下用 HELLO 序号 0x5751 协商接管。回应 0x42 表示当前 Mac 已启用光标控制且选中了这台手机，0x43 表示继续使用原生 HID。恢复和心跳确认会更新许可。默认优先 USB，其次 Wi-Fi 加蓝牙补偿，最后回到原生 HID。加速时直接应用手机已调校的位移与滚动值，专用方式仍使用 Mac 的调校。

专用方式自 AndroidMouse 1.5.0 与 WatchMouse 1.4.0 起以 HELLO 序号 0x5752 和成功回应 0x41 协商局域网加速。没有此能力时回到旧版握手。只有已经配对且握手成功的会话可用 kind 5 提交同子网 IPv4、端口和一次性密钥，kind 6 关闭通道。双方用方向前缀和单调序号构造 AES-GCM 随机数，拒绝乱序、伪造和过期数据。Wi-Fi 只接受鼠标和控制操作，语音帧继续走原可靠通道。连续到包停顿时，接收端发出短期补偿请求。手机的 kind 7 蓝牙副本与 UDP 共享密文和计数器，先到者生效。重复的可靠事件只补发确认。日志 wifi-rx 中 frames 和 assisted 分别统计优先到达的 Wi-Fi 包和蓝牙副本。

AndroidMouse 1.4.2 的首次 HELLO 以 0x5753 为起始序号。WatchMouse 1.3.3 成功时回 0x40，旧客户端仍获 0。没有扩展确认时不发 USB、批量操作、全选或发送。已配对的专用方式可在蓝牙内以 kind 4 发送临时 32 字节随机密钥。Mac 通过本机 ADB 为唯一已授权 USB 设备建立临时转发，完成连接即撤销端口，双方验证 HMAC 后沿用原输入源和序号。控制仍需现有蓝牙会话，连接中断时释放按键。

同一 Mac 用手机切专用/HID 即可，黑喵抓鼠可常驻，系统配对保留。固定安装和签名流程如下。

```bash
WATCHMOUSE_BUILD_NUMBER=18 ./scripts/install-mac.sh
```

排障看 `event=rfcomm-server available=true`（启动发布服务）、`rfcomm-connected ... paired=true`、输入源 `/RFCOMM`，及安卓 `classic-connection.log` 中 `hello-ack`。发布或通知注册失败会写 `available=false reason=...`。ACK只是接收器接受事件，动作后端不可用仍按原菜单/日志说明处理。日常切换不需要取消配对或重开黑喵抓鼠。

本次全量回归 Kotlin122、WatchMouse79、AirPods42、PhoneMouse15、分析5，共263项；新增共享流帧、拆包/粘包/非法输入/重置、HELLO门控及按源松键测试。Mac同配对三轮六次实机切换已通过；长期与其他目标主机兼容见交接限制。

Mac服务每次发布避开上一次实际RFCOMM通道和本机异常的通道3（标准1...30范围），避免本机macOS带连接退出后残留旧监听状态；实际通道由SDP查询，UUID和系统配对不变。重启、回绕和非法旧值回退纳入验证。

macOS 15 本机独立回归发现 `getRFCOMMChannelID` 会把有效通道3误报为1。接收器通过公开SDP属性解析协议参数，发布时跳过3，并核对请求、描述符和SDK查询一致；不一致则撤回并换下一通道。30个通道的描述符和无效/缺失协议有原生框架测试。正常退出等待通道关闭；SIGTERM交由RunLoop处理，避免主Dispatch队列嵌套退出循环阻塞清理。

接口依据：[Apple SDP服务发布](https://developer.apple.com/documentation/iobluetooth/iobluetoothsdpservicerecord/publishedservicerecord(with:))、[RFCOMM通道](https://developer.apple.com/documentation/iobluetooth/iobluetoothrfcommchannel)。
