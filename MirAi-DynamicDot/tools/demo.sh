#!/bin/bash
# demo.sh sortie.webm : enregistre une démo des animations du Dot dans la VM (adb root requis)
export PATH=$HOME/Library/Android/sdk/platform-tools:$PATH
T="$(dirname "$0")"
OUT=${1:-demo.mp4}
ctl() { adb shell am broadcast -a com.mirai.dynamicdot.action.CONTROL --es what "$1" "${@:2}" >/dev/null; }
app() { adb shell am start -n com.mirai.dynamicdot/.app.MainActivity >/dev/null; sleep 1.5; }
home() { adb shell input keyevent KEYCODE_HOME; }

# Préparation : rien en cours, écran d'accueil
app; "$T/tap.sh" "Tout arrêter" >/dev/null; home; sleep 3

# L'écran reste allumé pendant la démo
adb shell svc power stayon true
# Enregistrement par l'émulateur lui-même (screenrecord d'Android fige l'image avec le rendu logiciel)
case "$OUT" in /*) ;; *) OUT="$PWD/$OUT";; esac
adb emu screenrecord start --time-limit 70 "$OUT" >/dev/null
sleep 1.5

echo "1. déverrouillage"; ctl unlock; sleep 4.5
echo "2. musique"; app; "$T/tap.sh" "Lancer une musique" >/dev/null; home; sleep 3
echo "3. déplier"; adb shell input tap 420 63; sleep 3
echo "   replier"; adb shell input swipe 540 300 540 40 150; sleep 2
echo "4. minuteur en plus (bulle)"; app; "$T/tap.sh" "Lancer un minuteur de 2 min" >/dev/null; home; sleep 4
echo "5. toucher la bulle"; adb shell input tap 838 63; sleep 3.5
echo "6. Sōma"; ctl soma --ez on true --ei seconds 6; sleep 7

adb emu screenrecord stop >/dev/null; sleep 3
adb shell svc power stayon false
echo "vidéo : $OUT"
