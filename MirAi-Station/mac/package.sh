#!/bin/sh
# Fabrique l'installateur « MirAi Station.dmg » : l'app + un raccourci vers Applications.
set -e
cd "$(dirname "$0")"
VERSION="${VERSION:-0.2}" ./build.sh >/dev/null
STAGE=build/dmg
rm -rf "$STAGE" && mkdir -p "$STAGE"
cp -R "build/MirAi Station.app" "$STAGE/"
ln -s /Applications "$STAGE/Applications"
cp Resources/AppIcon.icns "$STAGE/.VolumeIcon.icns"
DMG="build/MirAi-Station-${VERSION:-0.2}.dmg"
rm -f "$DMG"
hdiutil create -quiet -volname "MirAi Station" -srcfolder "$STAGE" -fs HFS+ -format UDZO -imagekey zlib-level=9 "$DMG"
rm -rf "$STAGE"
echo "$DMG ($(du -h "$DMG" | cut -f1))"
