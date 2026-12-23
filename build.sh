#!/usr/bin/env bash
# 用系统已安装的 Gradle / JDK / Android SDK 构建，项目内不重复安装工具链。
# 用法： ./build.sh [gradle 任务, 默认 assembleRelease]
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/dev-toolchain/android-sdk}}"
JAVA="${JAVA_HOME:-$HOME/dev-toolchain/jdk/21}"
GH="${GRADLE_USER_HOME:-$HOME/.gradle}"

# 1) 优先 PATH 里的 gradle；2) 否则用 Gradle 发行版缓存里版本最高的那个；3) 最后找 Android Studio 自带
GRADLE_BIN="$(command -v gradle || true)"
if [ -z "$GRADLE_BIN" ]; then
  GRADLE_BIN="$(ls -d "$GH"/wrapper/dists/gradle-*-bin/*/gradle-*/bin/gradle 2>/dev/null | sort -V | tail -1 || true)"
fi
if [ -z "$GRADLE_BIN" ] && [ -x "/Applications/Android Studio.app/Contents/gradle/gradle/bin/gradle" ]; then
  GRADLE_BIN="/Applications/Android Studio.app/Contents/gradle/gradle/bin/gradle"
fi
[ -n "$GRADLE_BIN" ] && [ -x "$GRADLE_BIN" ] || { echo "没找到可用的 Gradle（可把它加进 PATH，或设置 GRADLE_HOME）"; exit 1; }

# 让 AGP 找到 SDK：只在缺失时写一份 local.properties（不覆盖你已有的）
[ -f local.properties ] || printf 'sdk.dir=%s\n' "$SDK" > local.properties

echo "==> Gradle : $GRADLE_BIN"
echo "==> JDK    : $JAVA"
echo "==> SDK    : $SDK"
exec env JAVA_HOME="$JAVA" "$GRADLE_BIN" "${@:-assembleRelease}" --console=plain
