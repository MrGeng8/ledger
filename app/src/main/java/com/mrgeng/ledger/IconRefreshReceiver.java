package com.mrgeng.ledger;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 一个不接收任何业务广播的占位组件。
 *
 * 系统没有提供“刷新桌面图标缓存”的公开 API；动态切换该组件的启用状态会触发
 * PACKAGE_CHANGED，让 Launcher 丢弃图标缓存并重新解析 -night 图标资源，
 * 从而在深色 / 浅色模式切换后显示对应的启动图标。
 */
public class IconRefreshReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        // 仅作为刷新图标的开关使用，不处理广播。
    }
}
