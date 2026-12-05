#!/bin/bash
# Compile, installe et recharge le module dans SystemUI (VM ou téléphone rooté branché)
set -e
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export PATH=$HOME/Library/Android/sdk/platform-tools:$PATH
cd "$(dirname "$0")/.."
./gradlew assembleDebug --console=plain -q 2>&1 | grep -E '^(e|w): |FAIL' || true
adb install -r app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb logcat -c
adb shell killall com.android.systemui 2>/dev/null || adb shell su -c 'killall com.android.systemui'
sleep 14
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
adb logcat -d | grep 'I MiraiDot' | head -20
