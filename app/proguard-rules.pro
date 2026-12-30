# ONNX Runtime Android 1.19.2 的 AAR 没有打包 ProGuard/R8 keep 规则。
# 原生 JNI（例如 Java_ai_onnxruntime_OrtSession_run -> convertToTensorInfo）
# 会用固定类名和方法签名反射构造 TensorInfo 等元数据对象；开启 R8 后这些
# 只有 JNI 使用的包级私有构造器会被裁掉或改名，运行时触发
# "JNI DETECTED ERROR IN APPLICATION: mid == null in call to NewObject"。
# 因此保留整个 ai.onnxruntime 包及其子包，避免 R8 触碰 JNI 契约。
-keep class ai.onnxruntime.** { *; }
