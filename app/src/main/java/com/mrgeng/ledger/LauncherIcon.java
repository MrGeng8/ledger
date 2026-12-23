package com.mrgeng.ledger;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

/**
 * 桌面启动图标与系统深浅色的同步。
 *
 * 图标本身通过 res/values-night 与 res/drawable-night 提供深色版本；
 * 系统不会主动刷新 Launcher 的图标缓存，因此这里通过切换一个占位组件的
 * enabled 状态触发 PACKAGE_CHANGED，让 Launcher 重新解析图标资源。
 */
final class LauncherIcon {

    private static final String PREFS = "ledger.ui";
    private static final String KEY_NIGHT = "icon_night";

    private LauncherIcon() {
    }

    /** 只有系统深浅色真正变化时才刷新，避免每次配置变化都触发 Launcher 重载 */
    static void sync(Context context, boolean night) {
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean known = sp.contains(KEY_NIGHT);
        if (known && sp.getBoolean(KEY_NIGHT, night) == night) return;
        refresh(context);
        sp.edit().putBoolean(KEY_NIGHT, night).commit();
    }

    private static void refresh(Context context) {
        try {
            ComponentName probe = new ComponentName(context, IconRefreshReceiver.class);
            PackageManager pm = context.getPackageManager();
            int state = pm.getComponentEnabledSetting(probe);
            boolean enabled;
            if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                enabled = true;
            } else if (state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                enabled = false;
            } else {
                enabled = pm.getReceiverInfo(probe, 0).enabled;
            }
            pm.setComponentEnabledSetting(probe,
                    enabled ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                            : PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP);
        } catch (Exception ignored) {
            // 刷新图标失败不影响应用本身
        }
    }
}
