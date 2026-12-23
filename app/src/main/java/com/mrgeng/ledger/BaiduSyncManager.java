package com.mrgeng.ledger;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class BaiduSyncManager {
    private static final String PREFS = "baidu_sync";
    private static final String KEY_TOKEN = "access_token";
    private static final String KEY_REFRESH_TOKEN = "refresh_token";
    private static final String KEY_APP_KEY = "app_key";
    private static final String KEY_SECRET_KEY = "secret_key";
    private static final String KEY_EXPIRES_AT = "expires_at";
    private static final String KEY_APP_NAME = "app_name";
    private static final String KEY_LAST_SYNC = "last_sync";

    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private WebView webView;
    private boolean running;
    private boolean pending;
    private volatile boolean forceRefresh;
    private volatile boolean refreshedThisSync;
    private volatile int generation;
    private final Runnable scheduled = this::runSync;

    BaiduSyncManager(Activity activity, WebView webView) {
        this.webView = webView;
        this.prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    String configJson() {
        JSONObject result = new JSONObject();
        try {
            result.put("configured", !token().isEmpty());
            result.put("autoRefresh", hasRefreshCredentials());
            result.put("expiresAt", prefs.getLong(KEY_EXPIRES_AT, 0));
            result.put("appName", appName());
            result.put("lastSync", prefs.getLong(KEY_LAST_SYNC, 0));
        } catch (Exception ignore) { }
        return result.toString();
    }

    void configure(String accessToken, String appName) {
        String token = accessToken == null ? "" : accessToken.trim();
        String name = appName == null ? "" : appName.trim();
        if (name.isEmpty()) name = "记账本";
        SharedPreferences.Editor editor = prefs.edit().putString(KEY_APP_NAME, name);
        if (!token.isEmpty()) {
            editor.putString(KEY_TOKEN, token)
                    .remove(KEY_REFRESH_TOKEN).remove(KEY_APP_KEY)
                    .remove(KEY_SECRET_KEY).remove(KEY_EXPIRES_AT);
        }
        editor.apply();
        main.post(() -> {
            generation++;
            pending = false;
            main.removeCallbacks(scheduled);
            request();
        });
    }

    void configureOAuth(String accessToken, String refreshToken, String appKey,
                        String secretKey, long expiresIn, String appName) {
        String name = appName == null || appName.trim().isEmpty() ? "记账本" : appName.trim();
        prefs.edit()
                .putString(KEY_TOKEN, accessToken.trim())
                .putString(KEY_REFRESH_TOKEN, refreshToken.trim())
                .putString(KEY_APP_KEY, appKey.trim())
                .putString(KEY_SECRET_KEY, secretKey.trim())
                .putLong(KEY_EXPIRES_AT, System.currentTimeMillis() + expiresIn * 1000)
                .putString(KEY_APP_NAME, name)
                .apply();
        main.post(() -> {
            generation++;
            pending = false;
            main.removeCallbacks(scheduled);
            notifyStatus("success", "自动续期已开启");
            request();
        });
    }

    void clear() {
        prefs.edit().remove(KEY_TOKEN).remove(KEY_REFRESH_TOKEN).remove(KEY_APP_KEY)
                .remove(KEY_SECRET_KEY).remove(KEY_EXPIRES_AT).remove(KEY_LAST_SYNC).apply();
        main.post(() -> {
            generation++;
            pending = false;
            main.removeCallbacks(scheduled);
            notifyStatus("idle", "未配置百度网盘同步");
        });
    }

    void request() {
        if (token().isEmpty()) return;
        main.post(() -> {
            if (running) {
                pending = true;
                return;
            }
            main.removeCallbacks(scheduled);
            main.postDelayed(scheduled, 1400);
        });
    }

    void refreshNow() {
        if (!hasRefreshCredentials()) return;
        main.post(() -> {
            forceRefresh = true;
            request();
        });
    }

    void destroy() {
        generation++;
        main.removeCallbacks(scheduled);
        executor.shutdownNow();
        webView = null;
    }

    private void runSync() {
        if (running || token().isEmpty() || webView == null) return;
        running = true;
        final int taskGeneration = generation;
        notifyStatus("syncing", "正在检查网盘数据…");
        webView.evaluateJavascript(
                "window.LedgerBaiduSync && window.LedgerBaiduSync.snapshot()",
                value -> {
                    try {
                        Object parsed = value == null ? null : new JSONTokener(value).nextValue();
                        if (!(parsed instanceof String)) {
                            finishError(taskGeneration, new Exception("页面尚未准备好，请稍后重试"));
                            return;
                        }
                        String snapshot = (String) parsed;
                        executor.execute(() -> performSync(snapshot, taskGeneration));
                    } catch (Exception e) {
                        finishError(taskGeneration, e);
                    }
                });
    }

    private void performSync(String snapshot, int taskGeneration) {
        refreshedThisSync = false;
        performSync(snapshot, taskGeneration, false);
    }

    private void performSync(String snapshot, int taskGeneration, boolean authRetried) {
        try {
            if (forceRefresh) {
                forceRefresh = false;
                refreshAccessToken();
            } else {
                ensureFreshToken();
            }
            BaiduSyncClient client = new BaiduSyncClient(token(), appName());
            JSONObject local = new JSONObject(snapshot);
            long localTime = local.optLong("updatedAt", 0);
            String remote = client.download();
            long remoteTime = 0;
            if (remote != null) {
                JSONObject remoteObject = new JSONObject(remote);
                if (remoteObject.optInt("version", 0) != 1) {
                    throw new Exception("云端同步文件格式不兼容");
                }
                remoteTime = remoteObject.optLong("updatedAt", 0);
            }
            if (taskGeneration != generation) {
                finishCancelled();
                return;
            }
            if (remote != null && (localTime <= 0 || remoteTime > localTime)) {
                applyRemote(remote);
                finishSuccess(taskGeneration, "applied", "已恢复网盘中的最新数据");
                return;
            }
            if (localTime > 0 && (remote == null || localTime > remoteTime)) {
                client.upload(snapshot);
                finishSuccess(taskGeneration, "success", "记账数据已同步到百度网盘");
            } else {
                finishSuccess(taskGeneration, "success",
                        remote == null && localTime <= 0 ? "网盘暂无备份" : "数据已是最新");
            }
        } catch (Exception e) {
            if (!authRetried && hasRefreshCredentials() && isAuthError(e)) {
                try {
                    refreshAccessToken();
                    performSync(snapshot, taskGeneration, true);
                } catch (Exception refreshError) {
                    finishError(taskGeneration, refreshError);
                }
            } else {
                finishError(taskGeneration, e);
            }
        }
    }

    private void applyRemote(String remote) {
        main.post(() -> {
            if (webView == null) return;
            String script = "window.LedgerBaiduSync && window.LedgerBaiduSync.applyRemote("
                    + JSONObject.quote(remote) + ")";
            webView.evaluateJavascript(script, null);
        });
    }

    private void finishSuccess(int taskGeneration, String state, String message) {
        final String finalMessage = refreshedThisSync ? "令牌已自动刷新，" + message : message;
        main.post(() -> {
            if (taskGeneration != generation) {
                finishCancelled();
                return;
            }
            prefs.edit().putLong(KEY_LAST_SYNC, System.currentTimeMillis()).apply();
            running = false;
            notifyStatus(state, finalMessage);
            if (pending) {
                pending = false;
                request();
            }
        });
    }

    private void finishError(int taskGeneration, Exception error) {
        main.post(() -> {
            if (taskGeneration != generation) {
                finishCancelled();
                return;
            }
            running = false;
            String message = error.getMessage();
            notifyStatus("error", "同步失败：" + (message == null ? "网络异常" : message));
            if (pending) {
                pending = false;
                request();
            }
        });
    }

    private void finishCancelled() {
        main.post(() -> {
            running = false;
            if (pending) {
                pending = false;
                request();
            }
        });
    }

    private void notifyStatus(String state, String message) {
        main.post(() -> {
            if (webView == null) return;
            String script = "window.LedgerBaiduSync && window.LedgerBaiduSync.onStatus("
                    + JSONObject.quote(state) + "," + JSONObject.quote(message) + ")";
            webView.evaluateJavascript(script, null);
        });
    }

    private void ensureFreshToken() throws Exception {
        if (!hasRefreshCredentials()) return;
        long expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0);
        if (expiresAt <= System.currentTimeMillis() + 86400000L) refreshAccessToken();
    }

    private void refreshAccessToken() throws Exception {
        JSONObject response = BaiduSyncClient.refreshAccessToken(
                prefs.getString(KEY_REFRESH_TOKEN, ""),
                prefs.getString(KEY_APP_KEY, ""),
                prefs.getString(KEY_SECRET_KEY, ""));
        long expiresIn = response.optLong("expires_in", 2592000);
        refreshedThisSync = true;
        prefs.edit()
                .putString(KEY_TOKEN, response.getString("access_token"))
                .putString(KEY_REFRESH_TOKEN, response.getString("refresh_token"))
                .putLong(KEY_EXPIRES_AT, System.currentTimeMillis() + expiresIn * 1000)
                .apply();
    }

    private boolean isAuthError(Exception error) {
        if (error instanceof BaiduSyncClient.ApiException) {
            int code = ((BaiduSyncClient.ApiException) error).code;
            return code == -6 || code == 110 || code == 111;
        }
        String message = error.getMessage();
        return message != null && message.contains("HTTP 401");
    }

    private boolean hasRefreshCredentials() {
        return !prefs.getString(KEY_REFRESH_TOKEN, "").isEmpty()
                && !prefs.getString(KEY_APP_KEY, "").isEmpty()
                && !prefs.getString(KEY_SECRET_KEY, "").isEmpty();
    }

    private String token() {
        return prefs.getString(KEY_TOKEN, "").trim();
    }

    private String appName() {
        return prefs.getString(KEY_APP_NAME, "记账本");
    }
}
