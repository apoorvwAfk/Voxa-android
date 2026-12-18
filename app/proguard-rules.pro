# Keep VoxaBridge JavascriptInterface methods from being obfuscated
-keepclassmembers class app.voxa.dictation.MainActivity$VoxaBridge {
    @android.webkit.JavascriptInterface <methods>;
}
