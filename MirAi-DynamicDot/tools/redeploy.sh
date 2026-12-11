#!/bin/bash
# Compile, installe et recharge le module dans SystemUI (VM ou téléphone rooté branché)
set -e
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export PATH=$HOME/Library/Android/sdk/platform-tools:$PATH
cd "$(dirname "$0")/.."
# seulement le module (pas soma) ; si la compilation échoue, on s'arrête au lieu de réinstaller l'ancien APK
out=$(./gradlew :app:assembleDebug --console=plain -q 2>&1) && ok=1 || ok=0
printf '%s\n' "$out" | grep -E '^(e|w): |FAIL' || true
[ "$ok" = 1 ] || exit 1
adb install -r app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb logcat -c
adb shell killall com.android.systemui 2>/dev/null || adb shell su -c 'killall com.android.systemui'
sleep 14
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
adb logcat -d | grep 'I MiraiDot' | head -20
