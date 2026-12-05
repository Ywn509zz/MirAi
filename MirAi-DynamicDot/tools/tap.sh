#!/bin/bash
# tap.sh "texte" : touche l'élément affiché avec ce texte, en faisant défiler si besoin
export PATH=$HOME/Library/Android/sdk/platform-tools:$PATH
find_it() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb shell cat /sdcard/ui.xml | python3 -c "
import sys,re
x=sys.stdin.read(); t=sys.argv[1]
m=re.search(r'text=\"'+re.escape(t)+r'\"[^>]*?bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',x)
if m and 150 < (int(m[2])+int(m[4]))//2 < 2250: print('%d %d'%((int(m[1])+int(m[3]))//2,(int(m[2])+int(m[4]))//2))" "$1"
}
for dir in "" up up up down down down down down; do
  [ "$dir" = up ] && adb shell input swipe 540 1900 540 900 300
  [ "$dir" = down ] && adb shell input swipe 540 900 540 1900 300
  [ -n "$dir" ] && sleep 0.8
  B=$(find_it "$1"); [ -n "$B" ] && { adb shell input tap $B; echo "tap $1 @ $B"; exit 0; }
done
echo "introuvable: $1"; exit 1
