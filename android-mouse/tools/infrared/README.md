# 通用控制的离线红外码库

AndroidMouse 1.14.0 使用 [SimpleRemote 的固定版本](https://github.com/CoriumCake/SimpleRemote/tree/4c6b37bf6744083068374a3169f227eb899c5784) 中整理的 [IRext](https://github.com/irext/database) 和 [SmartIR](https://github.com/smartHomeHub/SmartIR) 数据。三个项目的 MIT 许可随包存放在 `assets/infrared/licenses`。此生成器仅处理 IRext 设备、IRext 空调和 SmartIR 空调。手机使用 [Android ConsumerIrManager](https://developer.android.com/reference/android/hardware/ConsumerIrManager) 发射，无需在手机上执行上游解码器。

基础库覆盖 11 类家电，共 5,019 条索引记录，按压缩内容去重后有 3,268 套码表。选品牌后同一码表只出现一次。跨品牌匹配按多个品牌共用的程度排序。空调按电源、模式、温度、风速、摆风组合选帧，有独立动作帧时优先使用。红外单向发送，由用户观察设备反应。无需扫描局域网，也不读取其他应用已保存的遥控器。

## 创维空调与照片匹配

旧索引 `irext:创维:new_ac_4585` 的开机帧恒定以 0x22 结尾，温度和风量变化没有更新校验值，摆风位不随设置改变。生成器保留原标识和已有温度键名，按状态生成 0x11D3 开头的 56 位数据，重新计算校验。第二组以公开的 [RD1A1 协议字段](https://github.com/crankyoldgit/IRremoteESP8266/blob/master/src/ir_Airton.h)和[时序与校验定义](https://github.com/crankyoldgit/IRremoteESP8266/blob/master/src/ir_Airton.cpp)为参考，使用独立编写的编码器。第三组引用 SmartIR 3160（AquaThermal LM AURI-12）的现有实录。测试按实际脉冲解析 3 组的温度、开关、摆风、校验并核对[公开的 25°C 制热样本](https://github.com/crankyoldgit/IRremoteESP8266/blob/master/test/ir_Airton_test.cpp)。同协议不保证所有家电都兼容。

相机、相册和批量导入共用本机识别。通过 [ML Kit](https://developers.google.com/ml-kit/vision/text-recognition/v2/android) 读品牌、型号和设备类型，利用 [MediaPipe MobileNet V3 Small](https://ai.google.dev/edge/mediapipe/solutions/vision/image_embedder) 比对 1024 维图像特征。只有明确识别出的 vivo「相似设备」页才截取中间卡片。创维 7405 额外检查屏幕与彩色按键的布局。此编号只用于空调推荐，不能直接换算成红外信号。

单次匹配默认不落盘。批量导入，或保留「保存时记住这张照片」并试键确认保存时，才写入应用内部的 `remote-samples`。保存最长边 600 像素的副本、量化向量、品牌型号、推荐或已确认的方案编号，不保存整段识别文字。导入建议和用户确认分别记录。未试键的预览保存不产生学习记录。单独移除照片不影响已保存的设备。第三方识别组件可能发送性能统计，详见 [ML Kit 数据说明](https://developers.google.com/ml-kit/android-data-disclosure)。

## 图片与新增码表

公开版含 7 张样图，全量特征索引对应 395 张图、184 个品牌标签。348 张图直接关联候选方案，其中 347 条来自独立的 `vision/remotes.irpack`，另 1 条复用 SmartIR 2280。47 张只提供外观参考。含新增的「其他遥控」，两个索引共 5,366 条，类别包括空调、电视、音响、投影仪等。1,715 条空调记录可按品牌查找，其中 2 条为空调外观特征。照片数、索引数都不代表实物兼容数。

- [LIRC](https://sourceforge.net/p/lirc-remotes/code/ci/291b40f436a4a17cc72b24c8eb411f6213ee88e5/tree/) 和 [Pronto 转换记录](https://github.com/probonopd/lirc-remotes/tree/e4a758048908b7e1a571dc2a89c409a33398f2f6) 提供同名照片、配置和按键信号。公开构建未包含这 388 张原图。没有原图的构建仍可用特征检索，缺图卡片显示类别图标。公开分发前应逐项确认资料授权。
- [Flipper-IRDB](https://github.com/Lucaslhm/Flipper-IRDB) 与 [remote_codes](https://github.com/Natrinicle/remote_codes) 提供 7 张 CC0 图片。版本、路径、图像与指令散列见 [usable_all.json](usable_all.json)。
- [图像模型](https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_small/float32/1/mobilenet_v3_small.tflite) 的 SHA-256 为 `bbbb4c51a55a53905af1daec995ca1aae355046f8839bb8c9f5ce9271394bc40`。输入为 224 × 224 RGB，通道除以 255。向量归一化后量化为有符号字节。相似度只用于排序。

要重新生成图片索引，在工作目录下放置上述固定版本的 `code`、`github-lirc`、`flipper`、`remote_codes` 四个仓库。使用安装了 numpy、Pillow、ai-edge-litert 的 Python，从 Android 工程根目录运行 `python3 tools/infrared/gallery.py "$work" "$PWD"`，然后运行 `./gradlew :core:test --tests '*RemoteGalleryTests'`。普通构建无需重新生成。

## 复现

在 Android 项目根目录运行。常规构建直接打包已生成的索引、码表和声明，无需联网生成。再生成时请同步检查对应的许可证。

```sh
set -e
work="$(mktemp -d)"
repo="$work/SimpleRemote"
git clone https://github.com/CoriumCake/SimpleRemote.git "$repo"
git -C "$repo" checkout 4c6b37bf6744083068374a3169f227eb899c5784
src="$repo/app/src/main/cpp/irext"
out="app/src/main/assets/infrared"
cc -shared -fPIC -O2 -I"$src/include" tools/infrared/decode.c "$src"/*.c -o "$work/decoder.so"
python3 tools/infrared/build.py "$repo" "$work/decoder.so" "$out"
mkdir -p "$out/licenses"
cp "$repo"/app/src/main/assets/licenses/{IRext,SmartIR}-LICENSE.txt "$out/licenses/"
cp "$repo/LICENSE" "$out/licenses/SimpleRemote.txt"
./gradlew :core:test --tests '*ApplianceTests'
```

`profiles.tsv` 保存稳定标识、类别、品牌、型号、温标、偏移、长度。`commands.irpack` 每段独立使用 zlib，APK 内按原样存储。解压后每条大端序记录依次为 UTF-8 键名字节数（16 位）、键名、载波 Hz（32 位）、时长数量（16 位）和各交替脉冲时长（32 位微秒）。自动测试验证数据完整性、波形边界、品牌检索、试发与温度状态。具体家电能否响应还需要对准实物测试。

## vivo 核查记录

在 V2337A 上观察到「智能遥控」含已配设备和拍照、手动、扫码添加入口，点手动添加会进入 vivo 智慧生活的设备类别、品牌选择。包清单显示入口应用声明了智慧生活相关权限，未见其直接声明 TRANSMIT_IR。未配置 REA 的 JADX 适配器，未验证厂商私有匹配算法或服务端协议。实现使用公开数据与手机标准接口，未导入厂商私有代码、码库或用户设备信息。

在本机 V2337A 上进一步检查了 `com.vivo.vhome` 7.1.3.1，APK 的 SHA-256 为 `fd17b6f1700dcc1f4ea84981a670889ae19922118af4f946719b510be8037317`。通过 Android SDK 的 aapt、dexdump 和只读 SQLite 检查补足 REA 的包清单。部分无关类的调试参数表有解析警告。以下结论仅针对该版本，未验证厂商云端的图库总量。

1. 已观察到的流程是 VDiscoverActivity → AICropActivity → IRDeviceScanResultActivity → IRButtonTestActivity → IrDeviceConfigurationActivity → IRControlAirConditionerActivity。结果页与 `KookongSDK.cameraMatch` 的回调包含候选图片地址、品牌、设备类别、遥控器编号和指令信息。参见 [vivo 智慧生活隐私政策](https://iot.vivo.com.cn/h5/212/)。
2. 安装包内 `assets/kkoffline15.db` 的 RcRemoteController 有 11,436 条记录，RcRemoteKey 有 336,369 条，RcRemoteControllerExt 有 44,219 条。记录数不能当作可导出的图片数量。安装包和可访问的缓存中没有找到全量型号原图。
3. 拍照入口受签名或特权权限限制。本应用提供原智能遥控的正常启动入口，自己的识别走本机推理与用户选择的照片。没有接入厂商的私有云端服务。

| REA 观察项 | 证据标识 |
| --- | --- |
| 系统声明 android.hardware.consumerir | `ev_aa59dbc3be6edb947acc32258f69f8d826a4e338b88cc80663781b954484310d` |
| com.vivo.smartremote 1.0.4.0 | `ev_4432874371937ab5f5b3e9dd729e3fbae44d726888e3b733a9a6281dcf6fba12` |
| com.vivo.vhome 7.1.3.1 | `ev_ab12080fe8da470a66e8c6be4523e1228ff5c3fc1edd595c154370cfe8b30f54` |
| 智能遥控 APK 静态检查 | `ev_1fe1764782ee55c8be13bd513d1885bd9ca41a8d9ab6c8bff92e80d21be05784` |
| 智慧生活 APK 提取 | `ev_11ab5de40ffb962a5e79ce165c15a1d7e5fdcf853f22a97bb9d316d26f9192fb` |
| 智慧生活安装包目录 | `ev_9f255a218f79e5aef57b6d9f6739200845127cb9e50c88fd87ee05fee82ce1b9` |
| 智慧生活外部缓存目录 | `ev_cec85e192d39fe3c510af6747e53eb884235ff73d4111dda28a34cf075efd661` |
