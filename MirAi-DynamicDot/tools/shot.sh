#!/bin/bash
# shot.sh dossier nom [lignes] : capture d'écran, haut de l'écran + version réduite
export PATH=$HOME/Library/Android/sdk/platform-tools:$PATH
D=$1; mkdir -p $D
adb exec-out screencap -p > $D/$2.png
python3 -I "$(dirname "$0")/croptop.py" $D/$2.png $D/$2-top.png ${3:-480}
sips -Z 800 $D/$2.png >/dev/null
