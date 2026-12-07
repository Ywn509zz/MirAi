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
  Identique sur tous les téléphones : polices MirAi intégrées (Unbounded et
  Varela Round, licence OFL dans `assets/licenses/`), tailles en dp, icônes
  redessinées avec la même forme. Les barres de titre des fenêtres restent
  celles du système (Samsung ou LineageOS).

## Liaison

En Wi‑Fi, adb sert seulement à lancer le serveur : l'image et les commandes passent
ensuite en direct sur le réseau local (TCP), protégées par un code à usage unique
transmis par adb. Si ça échoue, ou en USB, tout passe par le tunnel adb.
Côté Mac, un tampon de lecture affiche les images au rythme où le téléphone les a
produites, avec un retard qui s'adapte aux à-coups du Wi‑Fi (15 à 80 ms).

## Ce que fait la V1

- Écran d'accueil sur le Mac : choix du téléphone (USB ou Wi‑Fi local), fluidité
  60 / 90 / 120 / 144 i/s (plafonnée à ce que le téléphone tient), netteté, écran
  du téléphone éteint pendant la session.
- Bureau MirAi : dock avec les apps ouvertes (point), menu d'apps type Launchpad
  au-dessus des fenêtres, recherche au clavier.
- Presse-papiers partagé dans les deux sens, plein écran (⌃⌘F), statistiques (⌘I).

Mesuré : Galaxy A52 ≈ 76 i/s en mode 90 (écran 90 Hz), Galaxy S7 ≈ 40 i/s
(écran 60 Hz, limité par le GPU).

## Construire et lancer

```sh
mac/build.sh                       # → mac/build/MirAi Station.app (serveur inclus)
open "mac/build/MirAi Station.app"
mac/package.sh                     # → mac/build/MirAi-Station-0.2.dmg (installateur)
```

Pour un nouveau téléphone en Wi‑Fi : « + Associer un téléphone » dans l'accueil (adresse
et code à 6 chiffres affichés par l'écran Débogage sans fil). L'app le passe sur un port
fixe (5555) et s'y reconnecte ensuite toute seule.

Il faut adb (Android platform-tools) et le téléphone en débogage USB ou
débogage sans fil. Sans box ni internet : connecter le Mac au point d'accès du
téléphone, la liaison reste directe.

Testé sur Galaxy S7 (LineageOS 21) et Galaxy A52 (One UI 8). Le serveur met
l'écran virtuel en mode fenêtres. Sur LineageOS, il faut en plus activer une fois
`settings put global enable_freeform_support 1` puis redémarrer le téléphone.

`mac/build/station-snap` est un outil de test : il rejoue un script de clics et
de frappes et enregistre des captures PNG de l'écran virtuel.
