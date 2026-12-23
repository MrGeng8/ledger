package com.mrgeng.ledger;

import android.app.Application;
import android.content.res.Configuration;

/**
 * 应用进程级配置监听：Activity 在后台（stopped）时收不到 onConfigurationChanged，
 * 这里保证只要进程还在，系统深浅色切换后桌面图标就会立即刷新。
 */
public class LedgerApp extends Application {

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean night = (newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        LauncherIcon.sync(this, night);
    }
}
