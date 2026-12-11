# MirAi Dynamic Dot (module LSPosed)

Le Dynamic Dot de MirAi, dessiné **par l'interface système elle‑même** (SystemUI)
grâce à LSPosed. Ce n'est pas une app en surcouche : le Dot vit dans le processus
SystemUI, s'affiche au‑dessus de la barre d'état et sur l'écran de verrouillage,
et lit les notifications sans demander d'autorisation.

Cibles : **Galaxy S7 sous LineageOS 21** (Android 14) et **Galaxy A52 sous UN1CA 3.0.7**
(One UI 8, Android 16). Les deux sont testés sur les vrais téléphones.

## Ce que fait le Dot

| Situation | Replié | Déplié (appui long ~0,3 s) |
|---|---|---|
| Musique | Pochette + égaliseur sur le vrai son, couleur de la pochette | Titre, artiste, barre de lecture, précédent / lecture / suivant |
| Appel entrant | — | S'ouvre tout seul : nom, refuser, répondre |
| Appel en cours | Combiné + durée | Nom, durée, raccrocher |
| Minuteur / chrono | Icône + temps restant | Nom, temps, boutons de l'app Horloge |
| Notification | — | S'ouvre 4,5 s : icône, titre, texte. Toucher l'ouvre |
| Écran verrouillé | Cadenas (aussi en Always On Display) | — |
| Reconnaissance faciale | Visage qui cherche + cadenas | Coche verte et cadenas qui s'ouvre ; visage rouge qui secoue la tête en cas d'échec |
| Caméra avant utilisée | Point vert | — |

- **Toucher** une activité ouvre son app (une forme noire sort du Dot avec l'icône et grandit jusqu'à
  l'écran). **Appui long** : le Dot gonfle puis se déplie. Sans activité, il réagit d'un petit rebond.
- **Toucher ailleurs** ou **glisser vers le haut** replie le Dot déplié (la forme suit le doigt).
  Glisser sur un Dot replié écarte l'activité ; toucher le Dot la fait revenir.
- **Au repos**, une petite pilule reste toujours visible (autour de la caméra sur l'A52), sans contour.
  Le contour gris n'apparaît que sur un fond presque noir.
- **Masqué** en plein écran (jeux, vidéos), sauf appel, alerte ou Face ID. Dans l'appareil photo, aucune
  activité n'est affichée. L'activité de l'app ouverte (ex. Spotify dans Spotify) quitte le Dot.
- **Paysage** : sur l'A52, le Dot se couche le long du bord, posé sur la caméra.
- Même épaisseur sur les deux téléphones ; les icônes de la barre d'état s'écartent des deux côtés.
- Animations façon Dynamic Island (ressort : la largeur rebondit plus que la hauteur), fréquence d'écran
  maximale pendant les mouvements (90 Hz sur l'A52).
- **Fermeture d'une app** qui a une activité : sur le S7 (Trebuchet), la fenêtre rentre dans le Dot au lieu
  de son icône ; sur One UI, l'app va vers son icône puis le Dot rebondit (voir Limites).
- **Égaliseur** : Visualizer dans SystemUI (One UI) ou via le service `AudioLevelService` de l'app
  (LineageOS, il faut accorder `RECORD_AUDIO` à l'app : `adb shell pm grant com.mirai.dynamicdot android.permission.RECORD_AUDIO`).

## Animations

Reprises des vidéos de référence du dossier MirAi et du Dynamic Island :

- **Bulle** : quand deux activités tournent (ex. minuteur + musique), la seconde sort du bout de la
  pilule comme une goutte, puis oscille. Toucher la bulle déplie cette activité.
- **Lueur Sōma** : dégradé pastel qui tourne sur les bords de l'écran. Diffusion
  `com.mirai.dynamicdot.action.CONTROL` (`what=soma`, `on`, `seconds`), réservée aux apps signées
  comme le module (permission `com.mirai.dynamicdot.permission.CONTROL`) : l'entrée prévue pour Sōma.

Le Dot respecte le réglage Android « échelle d'animation » (accessibilité).

## Volets

Les volets d'origine sont gardés sur les deux systèmes (les centres MirAi façon iOS existent toujours
dans le code, `panels/`, mais sont désactivés) :

- **LineageOS** : voile noir/blanc remplacé par un flou du fond en direct ; tuiles et cartes en verre
  liquide (rendu léger pendant que le volet bouge, lentille quand il est posé).
- **One UI** : rendu Samsung conservé, verre liquide ajouté sous les cartes, la grille de tuiles, les
  tuiles larges et les curseurs ; le flou figé de One UI est remplacé par un flou plus doux en direct.
  L'animation de visage et l'anneau noir autour de la caméra de One UI sont masqués (le Dot les remplace).

### Animations d'ouverture et de fermeture des apps (launcher)

Ces animations ne sont **ni dans SystemUI ni dans le système** : c'est le launcher qui fait grandir
la fenêtre depuis l'icône (`QuickstepTransitionManager`) et la ramène vers elle (`RectFSpringAnim`).
Le module s'accroche au launcher (portée `com.android.launcher3` sur LineageOS, pas de touche à
`system_server`) et règle ce que le launcher fait déjà :

- **Ouverture** : courbe de position et de taille remplacée par un ressort normalisé quasi critique
  (démarrage doux, arrivée sans à-coup), durée recalée (430 ms au lieu de 500 à vitesse 100 %).
- **Fermeture** : ressort de la fenêtre plus ferme (raideur 520) avec un amortissement réglable.
- **Réglages** (app, section « Animations des apps ») : interrupteur, vitesse 50–200 %, rebond 0–100 %.
  Désactivé, ou launcher hors de la portée du module : animations d'origine.
- **Couper à distance si besoin** : `adb shell su -c "/data/adb/lspd/cli scope rm com.mirai.dynamicdot com.android.launcher3/0"`
  puis `adb shell am force-stop com.android.launcher3`.
- **Limites** : ce n'est pas une copie d'HyperOS (pas de source de référence mesurable : les vidéos
  fournies sont des prises de vue à la main). Pas encore de flou ni d'effet de profondeur sur l'écran
  d'accueil pendant l'ouverture. Dans la VM, le Pixel Launcher est obfusqué (méthodes `a`, `b`…) :
  le hook n'y agit pas, seul Trebuchet (LineageOS) est visé.

## Verre liquide de l'interface système

Le module habille de verre liquide l'interface du système : **cartes de notification
(volet, bannières, écran verrouillé), tuiles des réglages rapides, panneau de volume et
menu marche/arrêt**. Le Dynamic Dot, lui, reste noir. Tout se règle dans l'app
MirAi Dynamic Dot, section « Verre liquide », et s'applique en direct :

| Réglage | Effet | Défaut |
|---|---|---|
| Activer le verre liquide | Verre ou interface d'origine | activé |
| Transparence | 0 = fond d'origine presque opaque, 100 = verre presque incolore | 55 % |
| Flou | Flou de ce qu'il y a derrière | 10 |
| Déformation des bords | Force de la lentille sur le contour | 50 % |
| Couleurs sur les bords | Franges arc‑en‑ciel (dispersion) | 35 % |
| Reflet | Liseré lumineux sur le contour | 70 % |
| Où | Notifications / réglages rapides / volume / menu marche/arrêt | tout |

**Comment.** Le shader « lentille » (réfraction, dispersion, reflets) est repris de
[QWEA0/Liquid-Glass-Android](https://github.com/QWEA0/Liquid-Glass-Android) (licence MIT,
voir `licenses/`). Chaque fenêtre système qui contient du verre capture l'écran situé
sous elle (sans elle-même) tant qu'elle est affichée. Le module **ne remplace aucun fond**
(du code système les relit en supposant leur type exact, ce qui plantait l'interface) :
il marque les vues concernées et dessine la lentille juste avant leur fond, puis ce fond
d'origine par-dessus, rendu semi-transparent. Il garde la couleur du thème, donc le
texte reste lisible en clair comme en sombre.

**Coût.** La capture ne tourne que pendant qu'un élément en verre est affiché (volet ouvert,
bannière, volume…), à 15 images/s et au tiers de la résolution.

**One UI (A52 sous UN1CA).** Les accroches visent les classes d'AOSP (LineageOS). One UI
les a en partie renommées : au démarrage, le journal dit quelles accroches ont pris
(`verre système : … accroché` / `… indisponible sur cette ROM`). Pour adapter le module,
envoie la sortie de :

```bash
adb shell am broadcast -a com.mirai.dynamicdot.action.CONTROL --es what dump_ui
adb logcat -d | grep MiraiDot
```

(volet ouvert, ou volume affiché, pendant la première commande : elle liste les vues
de chaque fenêtre de SystemUI.)

## Comment ça marche

- `hook/Entry.kt` : point d'entrée LSPosed. Attend la fin du démarrage de SystemUI.
  Aucune classe interne de SystemUI n'est modifiée, c'est ce qui permet au même
  module de marcher sur LineageOS et sur One UI.
- `dot/DotController.kt` : ajoute une fenêtre système (même type que les coins
  arrondis de SystemUI), s'enregistre comme écouteur de notifications « système »,
  décide de l'état et construit le contenu.
- `dot/Views.kt` : la pilule (forme animée par un ressort), l'égaliseur, les pictogrammes.
- `glass/` : verre liquide de l'interface système. `LensShader` (shader MIT repris tel quel),
  `GlassRenderer` (fond → flou → lentille), `BackdropGrabber` (capture sous une fenêtre),
  `SystemGlass` (capture par fenêtre, marquage des vues), `SystemGlassHooks` (accroches
  notifications, réglages rapides, volume, menu marche/arrêt, journal de découverte),
  `GlassSettings` (réglages partagés entre l'app et SystemUI via un ContentProvider).
- `panels/` : centres MirAi. `PanelManager` (geste, fenêtres, coupure du volet Android),
  `NotificationCenter`, `ControlCenter` (grille, édition), `ControlModules` (composants),
  `SystemControls` (Wi‑Fi, Bluetooth, luminosité… avec les droits de SystemUI),
  `NotificationHub` (liste des notifications), `PanelKit` (fond flouté, boîtes de verre), `Ico`.
- `app/` : l'app MirAi Dynamic Dot, qui montre si le module est actif et envoie
  des notifications de test (musique, appel, minuteur, message).

## Compiler

```bash
./gradlew :app:assembleDebug
```

L'APK sort dans `app/build/outputs/apk/debug/app-debug.apk`.

Le module `soma` (l'assistant Sōma) a besoin de llama.cpp, qui n'est pas dans le dépôt. Avant
`./gradlew :soma:assembleDebug`, le placer dans `third_party/llama.cpp` à la racine du dépôt MirAi,
au commit `0a59041` :

```bash
git clone https://github.com/ggml-org/llama.cpp third_party/llama.cpp
git -C third_party/llama.cpp checkout 0a59041a37667478c8dd35f5b37ed264455372ef
```

## Installer sur un téléphone

Il faut **Magisk avec Zygisk activé** et **Vector** (le LSPosed maintenu par
JingMatrix : github.com/JingMatrix/Vector).

1. Root avec Magisk si ce n'est pas déjà fait (voir plus bas pour chaque téléphone).
2. Dans Magisk → Réglages, activer **Zygisk**, puis redémarrer.
3. Magisk → Modules → Installer depuis le stockage → `Vector-…-Release.zip`, redémarrer.
4. Installer l'APK : `adb install -r app-debug.apk`.
5. Ouvrir le gestionnaire Vector (notification « Vector » ou app), activer
   **MirAi Dynamic Dot**, vérifier que **Interface système** est cochée dans la portée.
6. Redémarrer le téléphone (ou, dans l'app MirAi Dynamic Dot,
   « Redémarrer l'interface système »).

### Galaxy S7, LineageOS 21

Le bootloader est déjà déverrouillé (LineageOS). Flasher l'APK de Magisk renommé
en `.zip` depuis la recovery, ou patcher le `boot.img` de la ROM avec l'app Magisk
puis le flasher avec Heimdall/Odin.

### Galaxy A52, UN1CA (One UI 8)

UN1CA demande déjà un bootloader déverrouillé : Knox est donc déjà grillé, rooter
ne change rien de plus de ce côté. Si la ROM est déjà livrée rootée, passer
directement à l'étape 2. Sinon, patcher le `boot.img` d'UN1CA avec l'app Magisk.

## Outils (`tools/`)

- `redeploy.sh` : compile, installe et recharge SystemUI (VM ou téléphone rooté branché).
- `tap.sh "texte"`, `shot.sh dossier nom` : toucher un bouton, capturer l'écran.
- `record_slowmo.py dossier` + `.claude/assemble.html` : filmer une démo quand
  l'émulateur ne sait pas enregistrer de vidéo (animations ralenties, captures en
  rafale, montage accéléré dans le navigateur).

## Déboguer

```bash
adb logcat -s MiraiDot
```

Les journaux de mise au point (mesures image par image, gestes, égaliseur) sont silencieux par défaut :
`adb shell su -c 'setprop debug.mirai.log 1'` pour les activer.

## Tester sans téléphone

Une VM Android 14 rootée (`MirAi_A14`, profil Pixel 6) est prête dans le SDK
Android du Mac, avec Magisk 31.1 et Vector 2.2, le module déjà installé et activé.
Sa caméra est centrée comme sur l'A52.

```bash
~/Library/Android/sdk/emulator/emulator -avd MirAi_A14 -gpu swiftshader_indirect
```

Pour voir le rendu S7 (écran sans encoche) dans la VM :

```bash
adb root && adb shell setprop persist.mirai.dot.nocutout 1 && adb shell killall com.android.systemui
```

Remettre `0` pour revenir au rendu A52.

## Limites connues

- **One UI Home** : l'app qui se ferme part vers son icône, pas dans le Dot (le moteur d'animation de
  Samsung ne suit pas la destination modifiée). Le S7 n'a pas ce problème.
- La bannière de notification d'Android s'affiche toujours en plus du Dot.
- L'égaliseur ne bouge sur le vrai son que si le son sort du téléphone (pas en Spotify Connect, pas
  volume média à 0) ; sinon il anime seul.
- Verre liquide : les apps qui bloquent les captures (banque, contenus protégés) apparaissent en noir
  derrière le verre.
- Volets du S7 : environ 15 % d'images en retard pendant l'ouverture (contre ~4 % sans MirAi), à cause
  du flou et du verre sur un GPU ancien.
