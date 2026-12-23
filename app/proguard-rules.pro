# 纯 WebView 壳，未开混淆；如需开启请保留 JS 桥接方法名
-keepclassmembers class com.mrgeng.ledger.MainActivity$HostBridge {
    @android.webkit.JavascriptInterface <methods>;
}
