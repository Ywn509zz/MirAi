#!/bin/bash
# Construit le zip Magisk de MirAi Aurora : ./build.sh <dossier des animations (bootanimation-1080.zip, bootanimation-720.zip)>
set -e
cd "$(dirname "$0")"
ANIM=${1:?dossier des animations}
V=$(sed -n 's/^version=//p' module/module.prop)
OUT="build/MirAi-Aurora-$V.zip"
mkdir -p build; rm -f "$OUT"
(cd module && zip -q -r "../$OUT" .)
(cd "$ANIM" && zip -q -0 "$OLDPWD/$OUT" bootanimation-1080.zip bootanimation-720.zip)
ls -la "$OUT"
