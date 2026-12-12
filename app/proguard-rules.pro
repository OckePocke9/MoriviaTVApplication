# Morivia's own R8 rules.
# libtorrent's Java binding is called from native code by name.
-keep class org.libtorrent4j.** { *; }
# ONNX Runtime's Java binding is likewise reached from native code.
-keep class ai.onnxruntime.** { *; }

# The trailer player's page calls back into these methods by name.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
