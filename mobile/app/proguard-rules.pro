# The app's own code is small; keep it whole (workers are found by class name, models by reflection).
-keep class app.selects.mobile.** { *; }
# On-device ML runtimes call into Java from native code.
-keep class ai.onnxruntime.** { *; }
-keep class org.tensorflow.lite.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
-keep class com.qualcomm.** { *; }
-dontwarn ai.onnxruntime.**
-dontwarn org.tensorflow.lite.**
-dontwarn com.google.ai.edge.litert.**
-dontwarn com.qualcomm.**
