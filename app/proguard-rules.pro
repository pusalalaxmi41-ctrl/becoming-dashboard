# Keep JavascriptInterface methods on transitional read-only WebView recovery bridge
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
