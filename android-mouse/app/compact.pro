# 原生引擎通过 JNI 读取配置对象及字段。
-keep class com.k2fsa.sherpa.onnx.** { *; }
# 设备上的独立测试包需调用和正式听写相同的入口。
-keep class local.wearshifter.androidmouse.SpeechModel { *; }
-keep class local.wearshifter.androidmouse.SpeechModel$Turn { *; }
