package com.mrgeng.ledger;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 记账本 · 日历与统计
 * 原生外壳：全屏 WebView 承载 assets/www/index.html（离线可用）。
 * 桥接能力：①导出 CSV 写入「下载」 ②导入 xlsx/csv（系统文件选择器） ③跟随深色模式设置状态栏
 * ④桌面图标跟随系统深浅色（深色为纯黑底 + 白色柱子） ⑤百度网盘同步
 */
public class MainActivity extends Activity {

    private static final int REQ_FILE = 1001;

    private WebView webView;
    private BaiduSyncManager baiduSyncManager;
    private ValueCallback<Uri[]> fileCallback;
    /** 当前界面是否深色（状态栏 / WebView 底色，网页手动切主题也会改它） */
    private boolean dark;
    /** 系统是否处于深色模式（只决定桌面图标，不受网页手动主题影响） */
    private boolean systemNight;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        systemNight = isSystemDark();
        dark = systemNight;
        applySystemBars(dark);

        webView = new WebView(this);
        webView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);          // 导入的数据保存在本机
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);           // 只需要 assets，禁止 JS 读 file:// 任意路径
        s.setAllowContentAccess(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setTextZoom(100);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setMediaPlaybackRequiresUserGesture(true);

        // 仅调试包开启 chrome://inspect，正式包保持关闭
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            WebView.setWebContentsDebuggingEnabled(true);
        }

        webView.setBackgroundColor(dark ? Color.BLACK : Color.parseColor("#F2F2F7"));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setWebViewClient(new WebViewClient());
        baiduSyncManager = new BaiduSyncManager(this, webView);
        webView.addJavascriptInterface(new HostBridge(), "AndroidHost");

        // 文件选择器（导入 xlsx / csv）
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    Intent intent = params.createIntent();
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(intent, REQ_FILE);
                    return true;
                } catch (Exception e) {
                    fileCallback = null;
                    Toast.makeText(MainActivity.this, "无法打开文件选择器：" + e.getMessage(), Toast.LENGTH_LONG).show();
                    return false;
                }
            }
        });

        // 把系统深浅色告诉网页，避免首屏闪白
        String url = "file:///android_asset/www/index.html?native=" + (dark ? "dark" : "light");
        webView.loadUrl(url);

        setContentView(webView);

        // 系统深浅色变化后，让桌面图标跟着切换（首次启动也会刷新一次）
        LauncherIcon.sync(this, systemNight);
    }

    private boolean isSystemDark() {
        int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    private void applySystemBars(boolean darkTheme) {
        Window w = getWindow();
        int bg = darkTheme ? Color.BLACK : Color.parseColor("#F2F2F7");
        w.setStatusBarColor(bg);
        w.setNavigationBarColor(bg);
        View decor = w.getDecorView();
        int flags = decor.getSystemUiVisibility();
        if (darkTheme) {
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        decor.setSystemUiVisibility(flags);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean night = (newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (night != systemNight) {
            systemNight = night;
        }
        // Application 也会收到配置变化；这里再调一次用于 Activity 可见时的即时同步，
        // LauncherIcon 内部按“上次刷新时的系统状态”去重，不会重复触发。
        LauncherIcon.sync(this, night);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE) {
            Uri[] result = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    result = new Uri[n];
                    for (int i = 0; i < n; i++) result[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) {
                    result = new Uri[]{data.getData()};
                }
            }
            if (fileCallback != null) {
                fileCallback.onReceiveValue(result);
                fileCallback = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onBackPressed() {
        if (webView == null) { finishFromBack(); return; }
        if (webView.canGoBack()) { webView.goBack(); return; }
        webView.evaluateJavascript(
            "(function(){try{return (window.onAndroidBack&&window.onAndroidBack())?'1':'0'}catch(e){return '0'}})()",
            value -> { if (value == null || !value.contains("1")) finishFromBack(); });
    }

    /** 网页层不接管时，走系统默认返回 */
    private void finishFromBack() {
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (baiduSyncManager != null) baiduSyncManager.destroy();
        if (webView != null) {
            webView.removeJavascriptInterface("AndroidHost");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    /** 网页层调用的原生能力 */
    class HostBridge {

        /** 导出 CSV 到手机「下载」目录 */
        @JavascriptInterface
        public void saveFile(final String name, final String content) {
            String result;
            try {
                byte[] data = content.getBytes(StandardCharsets.UTF_8);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Uri uri = findDownloadByName(name);
                    if (uri != null) {
                        // 已有同名文件：直接覆盖写入，避免每次导出多出 "xxx (1).csv"
                        OutputStream os = getContentResolver().openOutputStream(uri, "wt");
                        if (os == null) throw new Exception("无法写入下载条目");
                        os.write(data);
                        os.flush();
                        os.close();
                        result = "已覆盖「下载」/" + name;
                    } else {
                        ContentValues v = new ContentValues();
                        v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                        v.put(MediaStore.Downloads.MIME_TYPE, "text/csv");
                        v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                        uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                        if (uri == null) throw new Exception("无法创建下载条目");
                        OutputStream os = getContentResolver().openOutputStream(uri);
                        if (os == null) throw new Exception("无法写入下载条目");
                        os.write(data);
                        os.flush();
                        os.close();
                        result = "已保存到「下载」/" + name;
                    }
                } else {
                    File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    if (dir == null) dir = getFilesDir();
                    if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建目录");
                    File f = new File(dir, name);
                    FileOutputStream fos = new FileOutputStream(f);
                    fos.write(data);
                    fos.flush();
                    fos.close();
                    result = "已保存到 " + f.getAbsolutePath();
                }
            } catch (Exception e) {
                result = "导出失败：" + e.getMessage();
            }
            toast(result);
        }

        /** 导出/备份：网页传来的 base64 内容（用于二进制 xlsx） */
        @JavascriptInterface
        public void saveBase64(final String name, final String base64) {
            String result;
            try {
                byte[] data = android.util.Base64.decode(base64, android.util.Base64.DEFAULT);
                result = writeDownload(name, data);
            } catch (Exception e) {
                result = "保存失败：" + e.getMessage();
            }
            toast(result);
        }

        /** 把字节写进「下载」目录，同名覆盖；返回给用户看的提示 */
        private String writeDownload(String name, byte[] data) throws Exception {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                String mime = name.endsWith(".xlsx")
                        ? "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                        : "text/csv";
                Uri uri = findDownloadByName(name);
                if (uri != null) {
                    OutputStream os = getContentResolver().openOutputStream(uri, "wt");
                    if (os == null) throw new Exception("无法写入下载条目");
                    os.write(data); os.flush(); os.close();
                    return "已覆盖「下载」/" + name;
                }
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                v.put(MediaStore.Downloads.MIME_TYPE, mime);
                v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new Exception("无法创建下载条目");
                OutputStream os = getContentResolver().openOutputStream(uri);
                if (os == null) throw new Exception("无法写入下载条目");
                os.write(data); os.flush(); os.close();
                return "已保存到「下载」/" + name;
            }
            File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) dir = getFilesDir();
            if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建目录");
            File f = new File(dir, name);
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(data); fos.flush(); fos.close();
            return "已保存到 " + f.getAbsolutePath();
        }

        /** 在「下载」目录里按文件名找已有条目（找不到返回 null） */
        private Uri findDownloadByName(String name) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null;
            String sel = MediaStore.Downloads.DISPLAY_NAME + "=? AND "
                    + MediaStore.Downloads.RELATIVE_PATH + "=?";
            String[] args = new String[]{name, Environment.DIRECTORY_DOWNLOADS + "/"};
            android.database.Cursor c = getContentResolver().query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID}, sel, args,
                    MediaStore.Downloads.DATE_MODIFIED + " DESC");
            if (c == null) return null;
            Uri found;
            try {
                if (!c.moveToFirst()) return null;
                found = android.content.ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0));
            } catch (Exception e) {
                return null;
            } finally {
                c.close();
            }
            // 条目在、文件却已不存在（脏数据）→ 先清掉，避免后续写入失败
            try (android.os.ParcelFileDescriptor pfd =
                         getContentResolver().openFileDescriptor(found, "r")) {
                if (pfd == null) throw new Exception("空");
            } catch (Exception e) {
                try { getContentResolver().delete(found, null, null); } catch (Exception ignore) { }
                return null;
            }
            return found;
        }

        @JavascriptInterface
        public String getBaiduSyncConfig() {
            return baiduSyncManager.configJson();
        }

        @JavascriptInterface
        public void configureBaiduSync(final String token, final String appName) {
            baiduSyncManager.configure(token, appName);
        }

        @JavascriptInterface
        public void configureBaiduSyncOAuth(final String token, final String refreshToken,
                                             final String appKey, final String secretKey,
                                             final long expiresIn, final String appName) {
            baiduSyncManager.configureOAuth(token, refreshToken, appKey, secretKey, expiresIn, appName);
        }

        @JavascriptInterface
        public void clearBaiduSync() {
            baiduSyncManager.clear();
        }

        @JavascriptInterface
        public void requestBaiduSync() {
            baiduSyncManager.request();
        }

        @JavascriptInterface
        public void refreshBaiduTokenNow() {
            baiduSyncManager.refreshNow();
        }

        /** 网页切换深浅色时同步系统栏 */
        @JavascriptInterface
        public void setDark(final boolean isDark) {
            runOnUiThread(new Runnable() {
                public void run() {
                    dark = isDark;
                    applySystemBars(isDark);
                    if (webView != null) webView.setBackgroundColor(isDark ? Color.BLACK : Color.parseColor("#F2F2F7"));
                }
            });
        }
    }

    private void toast(final String msg) {
        runOnUiThread(new Runnable() {
            public void run() {
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        });
    }
}
