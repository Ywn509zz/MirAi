# MirAi

Projet perso : un Android repensé, inspiré d'iOS et de HyperOS, testé sur de vrais téléphones
(Galaxy S7 sous LineageOS 21, Galaxy A52 sous UN1CA / One UI 8) et dans des émulateurs Android 13 à 16.

- **[Site de présentation](https://mirai-two-beta.vercel.app)** — `site/`
- **Dynamic Dot, Liquid Drop, AirPods** (module LSPosed / Vector) — [`MirAi-DynamicDot/`](MirAi-DynamicDot/README.md)
- **Sōma**, l'IA sur le téléphone — `MirAi-DynamicDot/soma/`
- **Mode Station**, le téléphone en bureau sur Mac et Windows — [`MirAi-Station/`](MirAi-Station/README.md)
- **Télécharger le module** — [dernière version](https://github.com/Ywn509zz/MirAi/releases/latest)

> MirAi modifie l'interface système d'un téléphone rooté. Il est fourni tel quel, sans aucune garantie :
> faites une sauvegarde avant de l'installer. Voir l'[avertissement](https://mirai-two-beta.vercel.app/avertissement.html).

## Licence

MirAi est publié sous licence **GPL-3.0** (fichier `LICENSE`).
Le canal de contrôle des AirPods reprend le code de [LibrePods](https://github.com/kavishdevar/librepods) (GPL-3.0),
ce qui impose cette licence à l'ensemble du module.

Parties reprises d'autres projets, sous leurs propres licences (compatibles) :
- le shader du verre liquide, de [Liquid-Glass-Android](https://github.com/QWEA0/Liquid-Glass-Android) (MIT, `MirAi-DynamicDot/licenses/`) ;
- les polices Unbounded et Varela Round (SIL Open Font License, `assets/licenses/`) ;
- la décompression XZ Embedded (domaine public, `MirAi-DynamicDot/app/src/main/cpp/xz/`) ;
- llama.cpp pour Sōma (MIT, à placer dans `third_party/llama.cpp`).
