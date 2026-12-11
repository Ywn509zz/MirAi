# MirAi Aurora — installation de l'animation de démarrage
SKIPUNZIP=1

ui_print "- MirAi Aurora : animation de démarrage"

# Samsung (One UI) : animation au format .qmg, pas encore pris en charge
if [ -f /system/media/bootsamsung.qmg ] || [ -f /system/media/bootsamsungloop.qmg ]; then
  abort "! One UI (Samsung) utilise un autre format d'animation : pas encore pris en charge."
fi

# Dossier de l'animation d'origine : on la remplace au même endroit (sans toucher au système)
TARGET=""
for d in /product/media /system/product/media /system/media /system_ext/media; do
  if [ -f "$d/bootanimation.zip" ] || [ -f "$d/bootanimation-dark.zip" ]; then TARGET=$d; break; fi
done
[ -z "$TARGET" ] && TARGET=/system/media
case "$TARGET" in
  /product/*) DEST="$MODPATH/system/product/media" ;;
  /system_ext/*) DEST="$MODPATH/system/system_ext/media" ;;
  /system/*) DEST="$MODPATH$TARGET" ;;
esac
ui_print "- Dossier d'origine : $TARGET"

# Taille de l'écran : images en 1080 ou en 720 pixels de large (Android ne les agrandit pas)
W=$(wm size 2>/dev/null | sed -n 's/.*: \([0-9]*\)x\([0-9]*\).*/\1/p' | tail -1)
[ -z "$W" ] && W=1080
if [ "$W" -ge 1000 ]; then VAR=1080; else VAR=720; fi
ui_print "- Largeur d'écran : $W px → images $VAR"

mkdir -p "$DEST"
unzip -o -q "$ZIPFILE" "bootanimation-$VAR.zip" module.prop -d "$TMPDIR" || abort "! Archive incomplète"
cp -f "$TMPDIR/module.prop" "$MODPATH/module.prop"
cp -f "$TMPDIR/bootanimation-$VAR.zip" "$DEST/bootanimation.zip"
# thème sombre (Pixel) : même animation
[ -f "$TARGET/bootanimation-dark.zip" ] && cp -f "$DEST/bootanimation.zip" "$DEST/bootanimation-dark.zip"
set_perm_recursive "$MODPATH" 0 0 0755 0644
ui_print "- Prêt : l'animation MirAi s'affichera au prochain démarrage."
ui_print "  Pour revenir à l'animation d'origine : désactiver ou supprimer le module dans Magisk."
