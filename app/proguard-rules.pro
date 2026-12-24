# Dubbr proguard rules.
# The sherpa-onnx native library (libsherpa-onnx-jni.so) and the onnxruntime
# shared library are loaded via System.loadLibrary; keep them intact.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**
-keepclassmembers class * { native <methods>; }
