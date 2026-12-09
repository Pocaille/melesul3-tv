# MELESUL3.TV — manuel d'utilisation

Boîtier HK1 Max (Android 9) transformé en lecteur de scène : on le branche, il affiche un shader ou une vidéo en plein écran, sans rien toucher.
Ce manuel est pour l'utilisateur. Le détail technique est dans `README.md` (commandes), `API.md` (API), `PLAN.md` (décisions), `TESTS.md` (mesures).
Les scripts et les messages de l'app sont en anglais, la doc en français.

## 1. Mise en route (box vierge → lecteur verrouillé)

**Avant** : la box est sur le même Wi-Fi que le Mac, l'ADB réseau est actif (Options pour les développeurs → débogage ADB / ADB sur réseau ; sinon une fois en USB : `adb tcpip 5555`),
l'adresse est `192.168.1.50` (autre adresse : `BOX=<ip>`), JDK 17 et SDK Android trouvés par `scripts/build.sh` (dossier `~/Claude/tools`, voir `scripts/lib-adb.sh`).
Garder la télécommande à portée et pouvoir débrancher la box.

**Une seule commande**, depuis `MediaPlayer/` sur le Mac :

```sh
scripts/setup-box.sh --dry-run    # facultatif : liste ce qui serait désactivé, ne change rien
scripts/setup-box.sh              # tout le reste (demande de taper LOCK avant de commencer)
```

Elle fait, dans l'ordre : 1) trouve adb et la box ; 2) affiche ce qui est irréversible et demande `LOCK` ; 3) compile, installe l'APK avec `-g` (droits de stockage et de localisation accordés,
aucune boîte de permission), compile sur la box (AOT, démarrage 1,3 s plus rapide), crée les dossiers, pousse `media/` ; 4) verrouille par `scripts/lockdown.sh` (propriétaire de l'appareil,
autres apps désactivées, lecteur = écran d'accueil, écran toujours allumé) ; 5) redémarre proprement (`svc power reboot`) ; 6) vérifie : propriétaire, accueil, processus, écran, API HTTP.
Elle s'arrête à la première erreur en disant quoi faire ; elle peut être relancée.

Options : `--yes` (sans confirmation), `--no-build` (APK déjà compilé), `--no-media`, `--no-reboot`, `--dry-run`.

**Ce qui est irréversible sans script** : le lecteur devient propriétaire de l'appareil (Android ne le laisse pas retirer autrement : `scripts/unlock.sh`, ou une remise à zéro d'usine).
Le reste est réversible : les apps sont désactivées, pas désinstallées ; les comptes restent. Le Wi-Fi, lui, se règle ensuite dans le menu 0000 (l'écran Réglages d'Android n'est plus accessible).

Fin de la commande : « DONE ». Si elle affiche `FAIL` à la vérification, attendre une minute, puis `scripts/check-t16.sh status`.

## 2. Utilisation

- **Allumer** : brancher. Le lecteur démarre seul (écran d'accueil = le lecteur) et reprend ses réglages (`/sdcard/MediaPlayer/settings.json`). Rien d'autre ne s'affiche ; si le Wi-Fi manque, l'image part quand même.
- **Télécommande** : toutes les touches sont sans effet (Home, Retour, Menu, Power, volume, couleurs…), **sauf la suite `1 1 3 7`** qui ouvre le menu. `Retour` ferme le menu. Une autre suite de chiffres ne fait rien. Power : noir bref, puis l'image revient seule.
- **Menu (0000)** : fond bleu « magnétoscope », flèches + OK. Réglages du fond (shader, vidéo, playlist), texte, image, sortie, et l'**écran Wi-Fi** : réseau courant, réseaux visibles, mot de passe tapé avec les chiffres ou le clavier à l'écran
  (toujours affiché en clair), « Forget » pour oublier un réseau. Le Wi-Fi du téléphone (point d'accès) peut être enregistré d'avance : la box s'y reconnecte seule.
- **Panneau web** : `http://<ip de la box>:8080` depuis un téléphone ou un ordi du même réseau (l'IP s'affiche par l'action `identify`, voir plus bas ; nom mDNS `melesul3`, à vérifier sur le réseau). Code `0000`, demandé une fois par appareil.
  Sections : maintenant (i/s, cran), fond, playlist, texte, image, fichiers (envoi et gestion de la bibliothèque), Wi-Fi. Les changements s'appliquent tout de suite, sans bouton « Apply ».
- **API** : tout ce que fait le panneau est dans `API.md` (login `POST /api/login {"pin":"0000"}` → jeton ; `GET /api/state`, `PATCH /api/settings`, `POST /api/upload/{kind}`, `POST /api/action`, `GET /api/screenshot`, `GET /api/logs`).
  Actions : `next`, `previous`, `reload`, `identify` (affiche l'IP 10 s), `bench`, `restart` (relance l'app seulement), `safe-mode-off`. L'API ne redémarre jamais Android et n'installe pas d'APK.
- **Ajouter un shader, une vidéo, un texte** : panneau web → Fichiers, ou Mac : déposer dans `media/<dossier>/` puis `scripts/push-media.sh`. Vidéo conseillée : 1080p H.264 avec son. Shaders : style Shadertoy, écrits pour le Mali-450 (fp16), voir `PORTING.md` et `README.md`.

## 3. Mettre à jour l'app

La mise à jour passe par ADB Wi-Fi depuis le Mac (le panneau web n'installe pas d'APK) :

```sh
scripts/deploy.sh              # compile, installe -r -g, compile sur la box, relance ; médias et verrou intacts
scripts/deploy.sh --media      # idem + pousse media/
scripts/deploy.sh --no-build   # installe l'APK déjà compilé
scripts/build.sh test          # tests unitaires JVM (facultatif, avant)
```

Les réglages et les fichiers de `/sdcard/MediaPlayer/` ne sont pas touchés. Après une mise à jour, relancer `scripts/check-t16.sh status` pour vérifier que la box est toujours verrouillée.
Ne pas désinstaller l'app d'une box verrouillée (c'est le propriétaire de l'appareil) : passer par `scripts/unlock.sh`.

## 4. Dossiers sur la box

| Chemin | Contenu |
|---|---|
| `/sdcard/MediaPlayer/settings.json` (+ `settings.bak`) | réglages ; fichier cassé → `.bak` → valeurs par défaut, champ par champ |
| `/sdcard/MediaPlayer/shaders/` | shaders `.frag` (+ fiche `.json` : `title`, `loopSeconds`, `filter`, `maxStep`) et scènes `.scene` ; ceux de l'APK sont intégrés |
| `/sdcard/MediaPlayer/videos/` | vidéos (1080p H.264) |
| `/sdcard/MediaPlayer/images/` | PNG de surimpression |
| `/sdcard/MediaPlayer/texts/` | listes de phrases (`.txt`) |
| `/sdcard/MediaPlayer/fonts/` | polices `.ttf` / `.otf` |
| `/sdcard/MediaPlayer/logs/` | `crash.log`, `shaders.log`, `perf.json`, `bench.json`/`bench.md`, `lockdown-state.md` (copie de l'état de verrouillage) |

Sur le Mac : `media/` (même arborescence, poussée par `push-media.sh`), `LOCKDOWN-STATE.md` (état avant verrouillage, lu par `unlock.sh`), `bench/report.md`, `logs/` (compilation).
Un fichier supprimé du panneau part à la corbeille de la box (pas de purge par l'API).

## 5. Dépannage

| Symptôme | À faire |
|---|---|
| Écran noir ou mire à l'allumage | Attendre 30 s (démarrage + Wi-Fi). Mire de secours = shader absent ou qui ne compile pas : `scripts/logs.sh` ou `logs/shaders.log`. |
| Image figée / « mode sans échec » (shader intégré seul) | 3 plantages en moins de 60 s l'ont déclenché. Voir `logs/crash.log` (`scripts/logs.sh crash`). Retour normal : redémarrer la box, ou panneau/API `safe-mode-off`. |
| Le menu ne s'ouvre pas | Taper `1 1 3 7` d'un trait (sans pause longue). Piles de la télécommande ; certaines télécommandes envoient une souris et non des touches (voir `HWTEST.md`). Sinon : panneau web. |
| Panneau web inaccessible | Même réseau ? IP exacte (action `identify` sur l'écran, ou `adb -s 192.168.1.50:5555 shell ip addr show wlan0`). Menu 0000 → Wi-Fi pour changer de réseau. Le nom `melesul3.local` n'est pas garanti : utiliser l'IP. |
| Code refusé (401) | Le code est `0000`. Un navigateur qui a perdu son jeton redemande le code. |
| Pas de Wi-Fi sur place | Enregistrer d'avance le point d'accès du téléphone (menu → Wi-Fi ou panneau) ; il se connecte seul. Sans réseau, l'affichage marche quand même. |
| Image saccadée | Shader trop lourd : la box baisse la résolution jusqu'au plancher puis marque le shader `heavy` (i/s dans le panneau). Voir `bench/report.md`, `scripts/bench.sh`. |
| Box injoignable par ADB | Vérifier courant et Wi-Fi. Une box qui ne répond plus (veille profonde, P6537) : Power à la télécommande, sinon débrancher/rebrancher. Un `adb reboot` seul est à éviter : utiliser `svc power reboot`. |
| Écran noir après la touche Power | Normal une demi-seconde (le lecteur rallume l'écran). Plus long : voir « Box injoignable ». |
| Après coupure de courant | La box repart seule en lecteur (cas testé par `scripts/soak.sh`, `TESTS.md` T13 : la coupure réelle se fait avec Jérôme). |
| Un script s'arrête | Il dit où : lire le message `!!`, corriger, relancer (`setup-box.sh` et `lockdown.sh` se relancent sans dégât). |

Journaux : `scripts/logs.sh` (direct), `scripts/logs.sh crash`, `GET /api/logs?tail=200`. Capture d'écran : `GET /api/screenshot`.

## 6. Déverrouiller (remettre la box comme avant)

```sh
scripts/unlock.sh --reboot
```

Le lecteur quitte le mode verrouillé, rend le rôle de propriétaire de l'appareil, réactive les apps listées dans `LOCKDOWN-STATE.md`, rend l'accueil à l'ancien lanceur et remet les réglages d'écran, puis la box redémarre proprement.
L'app reste installée (une app normale). L'ADB Wi-Fi n'est jamais coupé : c'est la porte de secours. Si `LOCKDOWN-STATE.md` manque sur le Mac, `unlock.sh` reprend sa copie sur la box (`/sdcard/MediaPlayer/logs/lockdown-state.md`).
Si le lecteur ne répond plus à `unlock.sh` : `scripts/deploy.sh` (installe un APK sain), puis relancer `unlock.sh`. Dernier recours : remise à zéro d'usine d'Android (perd tout, réglages compris).
Pour reverrouiller : `scripts/setup-box.sh` (ou `scripts/lockdown.sh --reboot`).

## 7. Limites connues

- **T14 — sortie AV / CRT : à faire avec Jérôme devant le CRT.** Rien n'est validé en composite : câble TRRS (fiche jaune, rouge ou blanche selon le câble), mode CVBS 480i/576i du firmware (peut demander de débrancher le HDMI), surbalayage, lisibilité du texte. Voir `README.md` « Sortie AV / CRT » et `PLAN.md` T14.
- **T17 — non fait** : animation de démarrage du hub, touche Power neutralisée au niveau système (écriture système, risque de brique, accord écrit de Jérôme requis après les étapes 1 à 3, `PLAN.md` 13.4). Au démarrage on voit encore le logo du fabricant puis l'écran Android avant le lecteur ; Power est neutralisée seulement par le lecteur (écran rallumé), pas par le système.
- **T13 — coupures de courant réelles** : la procédure est écrite (`TESTS.md`) mais se fait avec Jérôme ; `soak.sh` n'a pas encore tourné sur box verrouillée au moment de l'écriture.
- **T16 — état au moment de l'écriture** : `LOCKDOWN-STATE.md` disait `locked=no` (la box était passée en veille profonde au premier essai de la touche Power, P6537). Relire `LOCKDOWN-STATE.md` et `PLAN.md` 13.2 pour l'état réel.
- Sortie vidéo : 1080p60 seulement (la box n'annonce qu'un mode) ; shaders calculés en basse résolution (960x540 par défaut) puis agrandis ; Mali-450 en fp16 (pas de `fract(sin())`, mouvements par `iPhase`).
- L'API n'installe pas d'APK et ne redémarre pas Android ; le nom `melesul3.local` dépend du réseau (utiliser l'IP).
- Aucun preset ni profil de show : chaque variante est un look à part dans la liste.
