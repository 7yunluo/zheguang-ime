# SPDX-FileCopyrightText: 2026 7yunluo
# SPDX-License-Identifier: GPL-3.0-or-later

# librime 的 JNI 入口按名字解析，保住带 native 方法的类与方法名
-keepclasseswithmembernames class dev.yunluo.zheguang.rimengine.RimeNative {
    native <methods>;
}

# onnxruntime 的 Java API 与 native 库按类名绑定（AAR 里不带 consumer 规则），混淆后手写推理必崩
-keep class ai.onnxruntime.** { *; }

# sherpa-onnx 的 JNI 按原始类名与字段签名解析（AAR 里不带 consumer 规则），混淆后语音进程会崩
-keep class com.k2fsa.sherpa.onnx.** { *; }
