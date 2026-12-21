# 黑喵抓鼠

把安卓手机变成电脑的触控板和隔空鼠标。手指滑动就能移动光标，转动手腕也能指向屏幕。想回消息时，点一下电脑上的输入框，在手机上按住说话，松手写入，确认后再发送。

[全部下载](https://github.com/tamiaoshu/HeiMiaoZhuaShu/releases/latest) · [安卓使用手册](android-mouse/README.md) · [Windows 连接指南](windows-mouse/README.md) · [Mac 使用手册](watch-mouse/README.md)

## 下载安装

**先在手机上安装一个安卓包，再按电脑型号选一个接收端。** 只用蓝牙鼠标或红外遥控时，手机可以独立使用。

| 设备 | 安装包 | 适用情况 |
| --- | --- | --- |
| 安卓手机 | [**通用离线版 1.15.1**](https://github.com/tamiaoshu/HeiMiaoZhuaShu/releases/download/v1.15.1/HeiMiaoZhuaShu-Android-1.15.1-universal-offline.apk) · 388 MiB | 推荐首次安装，内置离线语音模型，Android 8 及以上 |
| 安卓手机 | [ARM64 精简版 1.15.1](https://github.com/tamiaoshu/HeiMiaoZhuaShu/releases/download/v1.15.1/HeiMiaoZhuaShu-Android-1.15.1-arm64-lite.apk) · 58 MiB | 仅限 ARM64，听写前需下载或导入模型 |
| Windows 11 | [**x64 接收端 1.1.1**](https://github.com/tamiaoshu/HeiMiaoZhuaShu/releases/download/v1.15.1/WearShifter-Windows-x64-1.1.1.zip) · 65 MiB | Intel、AMD 电脑选这个 |
| Windows 11 | [ARM64 接收端 1.1.1](https://github.com/tamiaoshu/HeiMiaoZhuaShu/releases/download/v1.15.1/WearShifter-Windows-arm64-1.1.1.zip) · 60 MiB | 骁龙等 ARM 电脑 |
| Mac | [**Apple 芯片接收端 1.9.2**](https://github.com/tamiaoshu/HeiMiaoZhuaShu/releases/download/v1.15.1/HeiMiaoZhuaShu-Mac-1.9.2-arm64.zip) · 1.6 MiB | M 系列芯片，macOS 14 及以上 |

[下载 SHA-256 校验文件](https://github.com/tamiaoshu/HeiMiaoZhuaShu/releases/download/v1.15.1/SHA256SUMS.txt) · [查看本次更新](https://github.com/tamiaoshu/HeiMiaoZhuaShu/releases/tag/v1.15.1)

**安装提示**　Windows 接收端沿用「灵匣鼠标」名称，未做代码签名。Mac 接收端使用本地开发签名，未做 Apple 公证，首次打开可能被系统拦截。请核对下载来源和校验值。两款公开版 APK 共用发布签名，与此前的本地调试包签名不同，无法直接覆盖旧调试包。已有用户请先保留原应用和数据。

## 第一次连接

**Windows 电脑**

1. 解压下载的 ZIP，双击 `WearShifter.exe`。电脑接网线或 Wi-Fi，手机连同一路由器的 Wi-Fi。这个方式无需蓝牙。
2. 手机点左上角设备名，依次选「电脑专用方式」→「局域网直连」→「由电脑连接」。
3. 电脑选「局域网直连」→「输入手机 IP」，填入手机显示的地址，点「连接手机」。核对两边的六位码，一致时双方点「一致，允许」，手机回到主页点「开始」。

**Mac 电脑**

1. 解压后把「黑喵抓鼠」移到「应用程序」并打开。允许蓝牙，在「系统设置」→「隐私与安全性」→「辅助功能」中允许该应用，再退出重开。
2. 在 Mac 菜单栏开启「控制光标」。手机选「电脑专用方式」→「自动查找 Mac」，连接后点「开始」。需要听写时，在 Mac 菜单中开启「接收语音输入」。

**蓝牙鼠标和家电遥控**

- Android 9 及以上且支持蓝牙 HID 的手机可选「通用鼠标（HID）」→「让本机可被发现」，再从电脑、平板或电视的蓝牙设置里配对。该模式的基础鼠标操作无需电脑端软件。
- 手机有红外发射器时，选「通用控制」，拍下遥控器或按品牌搜索，试键有效再保存。公开版含 7 张样图和 395 条外观特征记录，缺少样图的型号也可以尝试手动匹配。

## 上手试一试

- **触控板**　单指轻点左击，双指轻点右击，长按拖拽，双指滑动滚动。手机实体音量键默认调节电脑音量。
- **隔空鼠标**　切换到「陀螺仪」后转动手腕。光标偏了就按住「校准」，摆正手机再松手。屏幕指向和五点校准需要配套 Mac 接收端。
- **离线听写**　在电脑上点选输入框，手机按住说话，松手写入文字。只有点「发送」才会触发回车。Windows 微信或 QQ 无法写入时，可在接收端开启「接收语音和键盘输入」和「聊天兼容」。

## 54 秒看懂黑喵抓鼠

[![黑喵抓鼠 · 别叫醒它，点击下载横屏宣传片](docs/cover.png)](https://github.com/tamiaoshu/HeiMiaoZhuaShu/releases/download/v1.15.1/HeiMiaoZhuaShu-Trailer-16x9.mp4)

[横屏宣传片](https://github.com/tamiaoshu/HeiMiaoZhuaShu/releases/download/v1.15.1/HeiMiaoZhuaShu-Trailer-16x9.mp4) · [竖屏宣传片](https://github.com/tamiaoshu/HeiMiaoZhuaShu/releases/download/v1.15.1/HeiMiaoZhuaShu-Trailer-9x16.mp4) · [中文字幕](docs/trailer.zh-CN.srt)

## 源码与致谢

[Android](android-mouse/README.md) · [Windows](windows-mouse/README.md) · [Mac 与 Apple Watch](watch-mouse/README.md) · [iPhone 原型](phone-mouse/README.md) · [AirPods 原型](airpods-mouse/README.md)

本项目基于 [Leizhenpeng/WearShifter](https://github.com/Leizhenpeng/WearShifter)，早期原型来自 [MoYiC6/airpods-mouse](https://github.com/MoYiC6/airpods-mouse) 和 [MoYiC6/watch-mouse](https://github.com/MoYiC6/watch-mouse)。本次提供安卓、Windows 和 Mac 安装包，其余平台保留源码及开发说明。

离线听写使用 sherpa-onnx 和阿里巴巴 FunAudioLLM 的 SenseVoiceSmall 模型。[语音组件与模型许可](android-mouse/app/src/main/assets/licenses/speech.txt) · [红外码库与图像特征来源](android-mouse/tools/infrared/README.md) · [第三方许可文件](android-mouse/app/src/main/assets/infrared/licenses)
