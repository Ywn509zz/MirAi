#!/bin/sh
# Construit « MirAi Station.app » (serveur téléphone inclus).
set -e
cd "$(dirname "$0")"
../server/build.sh >/dev/null
APP="build/MirAi Station.app"
mkdir -p build && rm -rf "$APP" && mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
# Contourne un bug des Command Line Tools (module SwiftBridging défini deux fois).
MM=/Library/Developer/CommandLineTools/usr/include/swift/module.modulemap
VFS=""
if [ -f "$MM" ] && [ -f "$(dirname "$MM")/bridging.modulemap" ]; then
  mkdir -p build && : > build/empty.modulemap
  printf '{"version":0,"roots":[{"type":"file","name":"%s","external-contents":"%s"}]}' \
    "$MM" "$PWD/build/empty.modulemap" > build/vfs.yaml
  VFS="-vfsoverlay build/vfs.yaml"
fi
swiftc $VFS -O -swift-version 5 -target "$(uname -m)-apple-macos13.0" \
  -o "$APP/Contents/MacOS/Station" Sources/Station/*.swift
cp ../server/build/mirai-station.jar "$APP/Contents/Resources/"
cp Resources/logo.png Resources/AppIcon.icns "$APP/Contents/Resources/"
cat > "$APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>CFBundleName</key><string>MirAi Station</string>
  <key>CFBundleDisplayName</key><string>MirAi Station</string>
  <key>CFBundleIdentifier</key><string>com.mirai.station</string>
  <key>CFBundleExecutable</key><string>Station</string>
  <key>CFBundleIconFile</key><string>AppIcon</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>${VERSION:-0.2}</string>
  <key>CFBundleVersion</key><string>${VERSION:-0.2}</string>
  <key>NSHumanReadableCopyright</key><string>MirAi, projet perso</string>
  <key>LSMinimumSystemVersion</key><string>13.0</string>
  <key>NSHighResolutionCapable</key><true/>
</dict></plist>
PLIST
codesign --force -s - "$APP" 2>/dev/null || true
echo "$APP"
# Outil de test (captures de l'écran virtuel)
swiftc $VFS -O -swift-version 5 -target "$(uname -m)-apple-macos13.0" -o build/station-snap \
  Tools/snap/main.swift Sources/Station/Video.swift Sources/Station/Link.swift
