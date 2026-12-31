# Shizuku uses reflection and Binder IPC
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-keep class com.gamebooster.app.framegen.NativeFrameGen { *; }
# JNI callbacks from libframegen.so
-keepclasseswithmembernames class com.gamebooster.app.framegen.NativeFrameGen {
    native <methods>;
}
