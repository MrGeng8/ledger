# 记账本 · Android 项目

纯 Java + WebView 的个人记账 App：界面是单文件 `index.html`，核心记账功能完全离线运行。
原生层负责承载 WebView、导入文件选择器、导出 CSV / Excel 到「下载」、跟随系统深浅色，以及可选的百度网盘自动同步；未配置网盘令牌时不会发起网盘请求。

最新 APK 见 [Releases](https://github.com/MrGeng8/ledger/releases)。

## 目录

```
app/src/main/
├── AndroidManifest.xml
├── java/com/mrgeng/ledger/MainActivity.java   # 原生壳 + JS 桥（文件 / 主题 / 网盘同步）
├── java/com/mrgeng/ledger/BaiduSyncManager.java # 同步调度、私有配置与云端恢复
├── java/com/mrgeng/ledger/BaiduSyncClient.java  # 百度网盘官方上传 / 下载协议
├── assets/www/index.html                      # 全部界面与业务逻辑（导入解析、统计、图表）
└── res/                                       # 图标与字符串
```

签名 keystore 与口令不在仓库中；需要签名构建时，请把 `keystore.properties.example` 复制为 `keystore.properties` 并填入自己的签名配置。

## 构建

本机已装好 JDK / Android SDK / Gradle（缓存在 `~/dev-toolchain/gradle-home`），**项目里不重复安装工具链**，
也不带 `gradlew` 包装器，直接用系统现成的 Gradle：

```bash
./build.sh                    # 默认 assembleRelease，产物 app/build/outputs/apk/release/app-release.apk
./build.sh assembleDebug      # 调试包（包名带 .debug 后缀）
./build.sh clean assembleRelease
```

`build.sh` 会依次尝试：`PATH` 里的 `gradle` → `$GRADLE_USER_HOME/wrapper/dists` 缓存 → Android Studio 自带 Gradle，
并复用系统的 `JAVA_HOME` 与 `sdk.dir`（本机 `local.properties` 指向 `~/dev-toolchain/android-sdk`，该文件不入库）。

用 Android Studio 也可以直接打开本目录（Gradle 8.7 + AGP 8.5 + JDK 17+），IDE 自带 Gradle 即可，无需额外下载。
安装到手机：`adb install -r app/build/outputs/apk/release/app-release.apk`

本次构建把 `compileSdk` 从 34 调到 35（`buildToolsVersion = "35.0.0"`，targetSdk 仍为 34）。

HIG 改版已在真机上验证，公开的截图见 [docs/screenshots](docs/screenshots/README.md)。
完整验证记录和含真实账目的其他截图只保留在本地，未上传。

## 真机截图

以下为 2026-12-22 在 Android 真机（1440×3120）上的 HIG 改版设置页截图。
为避免透露个人账目，仅收录不含金额和明细的截图。

<p align="center">
  <img src="docs/screenshots/settings-light.png" alt="设置与备份（浅色）" width="280">
  <img src="docs/screenshots/settings-bottom-light.png" alt="设置与备份，滚动到底（浅色）" width="280">
</p>

## 下载 APK

- [GitHub Releases](https://github.com/MrGeng8/ledger/releases) 提供已构建的 APK。
- 当前版本：v1.8.0（versionCode 13，要求 Android 7.0+）。

## 修改界面

界面全部在 `app/src/main/assets/www/index.html`，改完直接重新打包即可，没有前端构建步骤。

- 数据：`localStorage`（`ledger.dataset.v2` / `ledger.dict.v1` / `ledger.settings.v1`）
- 备份：每天首次打开自动生成 `记账本备份_YYYY-MM-DD.xlsx` 到系统「下载」目录
- 保留天数：设置里可配「只保留最近 N 天」，清理前会先备份

## 界面设计

2026-12-22 按 Apple Human Interface Guidelines（Layout、Typography、Color、Tab bars、Buttons、Lists and tables、Materials）重做界面：

- 视觉层级：34pt 大标题（滚动后出现 17pt 毛玻璃导航标题）、16pt 页面边距、分组留白。
- 导航：底部标签栏（日历 / 统计），选中态使用系统蓝；「记一笔」保留为悬浮主按钮，滚动时收成圆形。
- 文字：iOS 字号层级（Large Title / Title 2 / Headline / Body / Footnote / Caption），金额等数字使用 tabular-nums。
- 颜色：使用 label / separator / systemBlue / systemRed / systemGreen 等语义色，自动适配浅色与纯黑深色。
- 组件：iOS 分组列表、分段控件、开关、底部 sheet、居中 alert 与 44pt 触控区；功能与数据结构保持不变。

## 百度网盘同步

在「设置与备份 → 百度网盘自动同步」中粘贴 OAuth 授权后的 `Access Token`，并填写百度开放平台的应用名称（默认 `记账本`）。
应用需开通上传、下载权限；普通 API Key / Secret Key 不能代替 Access Token。令牌仅保存在应用私有存储，不会写入账单或同步文件。

- 新增、删除、修改、导入及分类字典变化后自动同步，连续修改会合并上传。
- 每次启动和手动点击「立即同步」时先检查云端，再按快照中的最近修改时间决定上传或恢复。
- 云端文件：`/apps/<应用名称>/ledger-sync.json`，在网盘「我的应用数据」目录中可见。
- 快照包含原始账单、本地增删改和自定义字典；采用最近修改优先，不做记录级合并，多台设备应避免同时离线编辑。
- 未配置令牌时无需联网；网络失败后保留本地修改，下次启动或再次修改时重试。
- 「自动续期设置」支持保存授权码模式返回的 Refresh Token、AppKey 和 SecretKey；到期前 24 小时自动刷新，鉴权失效时也会刷新并重试一次。
- Refresh Token 每次刷新都会轮换，应用会立即保存响应中的新值。凭证仅存放在应用私有存储，不进入同步快照。

## 仓库安全

- 不提交：`keystore/`、`keystore.properties`、`local.properties`、`.DS_Store`、构建输出、旧版备份、含真实账目的原始验证截图。
- 需要签名构建时，把 `keystore.properties.example` 复制为 `keystore.properties` 并填写自己的 keystore 路径和口令；该文件已被 `.gitignore` 忽略。
- 网盘 Access Token / Refresh Token / AppKey / SecretKey 由 App 运行时写入应用私有存储，不属于源码，也不会进入同步快照。

## 版本

versionCode 13 / versionName 1.8.0。
深色模式下启动图标自动切换为纯黑背景 + 白色柱子，浅色模式保持红底原样式；
系统深浅色切换由 Application 级监听同步（进程存活时即时刷新）。
