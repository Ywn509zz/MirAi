#!/bin/sh
# Compile le serveur Station en un .jar dex lançable par app_process.
set -e
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
BT="$SDK/build-tools/35.0.0"
rm -rf build && mkdir -p build/classes
"$JAVA_HOME/bin/javac" -source 11 -target 11 -nowarn -encoding UTF-8 \
  -cp "$SDK/platforms/android-35/android.jar" -sourcepath stubs -d build/classes $(find src -name '*.java')
JAVA_HOME="$JAVA_HOME" PATH="$JAVA_HOME/bin:$PATH" "$BT/d8" --min-api 29 \
  --lib "$SDK/platforms/android-35/android.jar" --output build/mirai-station.jar \
  $(find build/classes/com -name '*.class')   # les stubs (classes cachées) restent dehors
echo "build/mirai-station.jar"
