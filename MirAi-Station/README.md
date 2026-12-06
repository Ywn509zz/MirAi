# MirAi Station

Le Mode Station de MirAi : le téléphone ouvre un bureau avec des fenêtres, affiché
et piloté depuis un Mac. Tout passe en direct entre les deux appareils (USB ou
réseau local), jamais par internet.

## Comment ça marche

- **`server/`** : petit programme Java lancé sur le téléphone par adb
  (`app_process`, droits du shell). Il crée un écran virtuel, y lance le bureau
  MirAi, encode l'image en H.264 et rejoue la souris et le clavier reçus du Mac.
  Un gardien replace les nouvelles fenêtres entre la barre du haut et le dock.
- **`mac/`** : l'app macOS « MirAi Station » (Swift, AppKit). Elle envoie le
  serveur, ouvre le tunnel adb, affiche la vidéo (VideoToolbox) et transmet
  souris, molette et clavier (AZERTY et accents compris). Redimensionner la
  fenêtre redimensionne le bureau.
- **Bureau** : `DesktopActivity` dans l'app MirAi (`MirAi-DynamicDot`), avec
  fond MirAi, barre du haut, dock en verre et menu d'apps avec recherche.

## Construire et lancer

```sh
mac/build.sh                       # → mac/build/MirAi Station.app (serveur inclus)
open "mac/build/MirAi Station.app"
```

Il faut adb (Android platform-tools) et le téléphone en débogage USB ou
débogage sans fil. Sans box ni internet : connecter le Mac au point d'accès du
téléphone, la liaison reste directe.

Testé sur Galaxy S7 (LineageOS 21) et Galaxy A52 (One UI 8). Le serveur met
l'écran virtuel en mode fenêtres. Sur LineageOS, il faut en plus activer une fois
`settings put global enable_freeform_support 1` puis redémarrer le téléphone.

`mac/build/station-snap` est un outil de test : il rejoue un script de clics et
de frappes et enregistre des captures PNG de l'écran virtuel.
