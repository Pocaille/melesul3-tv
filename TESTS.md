# TESTS — MELESUL3.TV player (HK1 Max)

How to re-run each check, and the result obtained. Newest task first.

## T13 — Plug and play (2026-11-10, job `20261110-1947-mediaplayer-t13-branchez-et-ca-marche`, Opus 5.5)

### État : script prêt, **rien mesuré sur la box**
- La box n'a pas répondu de tout le job : `ping 192.168.1.50` « Host is down », port 5555 fermé, adresse MAC `e0:76:d0:08:59:86`
  absente du réseau après un balayage de 192.168.1.50 à 254 (contrôle refait en fin de job). C'est l'état laissé par T16 (veille
  profonde après la touche Power, P6537) : `LOCKDOWN-STATE.md` dit toujours `locked=no`. Suivant les consignes, rien n'a été tenté
  d'autre (« box injoignable : s'arrêter »). **Aucun chiffre T13 ci-dessous n'est mesuré** ; check-t7 et check-t8 non repassés.
- Contrôles locaux : `bash -n scripts/soak.sh` OK ; `scripts/soak-metrics.py` essayé sur un logcat fabriqué (temps depuis le
  noyau, temps depuis une marque, `settings: FROM_BACKUP`), sur un JSON valide / tronqué, sur une image noire (refusée) et une mire
  (acceptée) ; `scripts/soak.sh reboots` box éteinte : `FAIL connect … nothing tested`, code de sortie 3, rien de modifié.

### Ordre pour le prochain passage (box rebranchée, ≈ 35 min de box)
1. Débrancher / rebrancher la box (secours de P6537), `ping 192.168.1.50`.
2. `scripts/lockdown.sh --dry-run`, puis `scripts/lockdown.sh --reboot`, puis `scripts/check-t16.sh status` (T16 d'abord : `soak.sh`
   refuse une box non verrouillée, code 2, car après un `kill -9` seul le lecteur fixé comme HOME / mode verrouillé le relance).
3. `scripts/soak.sh <partie>`, une partie par lancement (chacune < 10 min) : `reboots` (≈ 8 min), `savekill` (≈ 7 min, 65 s
   d'attente avant chaque arrêt, P6456), `settings`, `files`, `nonet`, `safemode`, `bootvideo`, `bootupload`.
4. `scripts/check-t7.sh` et `scripts/check-t8.sh`, puis `scripts/check-t16.sh status` : la box reste verrouillée, réglages remis.
5. Regarder les captures `logs/soak/run-*/*.png` (le texte ne dit pas si l'image est juste) et remplir le tableau ci-dessous.

### Ce que vérifie `scripts/soak.sh` (critère : une image revient sans personne, seuils inchangés)
| Partie | Action | PASS si | Résultat |
|---|---|---|---|
| `reboots` | 5 × `svc power reboot` de suite | lecteur au premier plan et ADB revenus en ≤ 165 s ; lignes `switch to` et `HTTP background visible` présentes (temps depuis le noyau notés) ; aucune autre activité affichée ; `lockTask=locked` ; capture non noire | non mesuré |
| `savekill` | `kill -9` (run-as) 0,35 / 0,45 / 0,50 / 0,55 / 0,60 / 0,80 s après un changement de réglage (sauvegarde 500 ms après) | image revenue ≤ 40 s ; `settings.json` toujours un objet JSON valide ; nouveau pid ; fichiers `.tmp` restants notés (preuve d'écriture coupée) | non mesuré |
| `settings` | `settings.json` vide / tronqué / octets au hasard (avec `settings.bak` = plasma) ; mauvais types ; vide sans `.bak` | `FROM_BACKUP` + plasma.frag ; `OK` + default.frag ; `DEFAULTS` + default.frag ; image revenue | non mesuré |
| `files` | shader absent / pas du GLSL ; vidéo absente / pas une vidéo ; police absente / pas une police (à chaud, puis au démarrage pour les absents) | absent → default.frag (4.6) ; GLSL cassé → mire ou default.frag (T2) ; pas de plantage (même pid) ; capture non noire | non mesuré |
| `nonet` | script sur la box (détaché) : Wi-Fi coupé, lecteur relancé sans réseau 25 s, capture, Wi-Fi rallumé | image visible avant le retour du Wi-Fi ; capture non noire ; ADB, panneau 8080, `ip` de `/api/state`, `melesul3.local` revenus | non mesuré |
| `safemode` | 3 `debug_crash` en moins de 60 s | `safeMode` vrai, default.frag, capture ; puis `POST /api/action safe-mode-off` : `safeMode` faux | non mesuré |
| `bootvideo` | `svc power reboot` pendant la vidéo 1080p30 | revenu sur la même vidéo | non mesuré |
| `bootupload` | `svc power reboot` pendant l'envoi de 400 Mio (`/api/upload/videos`) | image revenue ; restes `.upload-*.part` listés et rangés dans `_to_delete/` | non mesuré |

Sauvegarde de `settings.json` / `.bak` / `.tmp` au début, remise à la fin (même après un échec), fichiers du test déplacés dans
`/sdcard/MediaPlayer/_to_delete/soak-<run>/` ; le Wi-Fi est rallumé deux fois par le script de la box quoi qu'il arrive.

### À surveiller (lu dans le code, pas vu sur la box)
- Shader absent en mode shader : `ShaderLibrary` le marque non jouable et `built()` affiche la **mire** (« test pattern shown instead
  of … »), alors que PLAN 4.6 dit « renvoie au shader intégré par défaut ». `files` le compte en FAIL si c'est le cas : à corriger
  dans l'app (renvoyer vers default.frag), pas dans le seuil.
- Envoi coupé par un redémarrage : le fichier temporaire caché `videos/.upload-<uuid>-<nom>.part` n'est nettoyé par rien au démarrage ;
  il resterait jusqu'à ce qu'on le retire (place perdue sur la box). `bootupload` le liste.
- Réseau absent **au démarrage d'Android** : non simulable sans perdre l'ADB (Wi-Fi coupé = garde le réglage après un redémarrage, et
  l'app ne rallume pas le Wi-Fi). `nonet` teste le démarrage du lecteur sans réseau ; le vrai cas se fait avec Jérôme (ci-dessous).

### À faire avec Jérôme devant la box (non simulable)
1. **Coupure de courant réelle**, 3 fois : pendant le shader par défaut, pendant une vidéo, 1 à 2 s après un changement de réglage
   au panneau. Débrancher l'alimentation, attendre 10 s, rebrancher. Noter au chronomètre (ou caméra du Mac, PLAN 11.9) : écran noir →
   logo → première image du lecteur. Après chaque retour : `scripts/soak.sh` n'est pas utile, lancer `scripts/check-t16.sh status`
   et lire `settings.json` (`adb shell cat /sdcard/MediaPlayer/settings.json`).
2. **Réseau absent au démarrage** : couper le point d'accès (ou éloigner la box), débrancher / rebrancher la box : l'image doit venir
   quand même ; rallumer le point d'accès : `ping 192.168.1.50`, panneau, `melesul3.local` reviennent sans toucher la box.
3. Touche Power de la télécommande (P6537) une fois la box verrouillée : l'écran doit revenir seul.

## T16 — Verrouillage (2026-11-10, job `20261110-1946-mediaplayer-t16-verrouillage`, Opus 5.5)

### Résultats locaux et état
- `OFFLINE=1 scripts/build.sh app` : APK **0.9-t16**, versionCode **9**. `scripts/build.sh test` : **208 tests JVM, 0 échec**
  (CrashGuard 15, KeyMouseGuard 2 nouveaux, KeyComboDetector 9). `python3 scripts/test-check-t7.py` : 13 OK.
- Garde-fou anti-plantage (4.6), vérifié avant le verrouillage : code relu (3 plantages en moins de 60 s → mode sans échec,
  morts silencieuses comptées, relance 1,5 s par AlarmManager ; verrouillée, la box relance aussi le lecteur comme HOME) et
  CrashGuardTest 15/15. **Pas relancé sur la box** (`check-t1.sh`) : voir ci-dessous.
- **Rien n'a tourné sur la box verrouillée.** Premier essai de la touche Power (`input keyevent 26`, avant tout changement) :
  la box s'est mise en **veille profonde** (Wi-Fi coupé, ping « Host is down », Wake-on-LAN sans effet), P6537.
  Arrêt des essais sur la box comme demandé. Il faut la réveiller à la télécommande (Power) ou la débrancher / rebrancher.
- Mesuré avant (20:30) : HOME `org.cosinus.launchertv/.Launcher`, Plex et Mobdro déjà désactivés, 1 compte Google, aucun
  propriétaire, mode souris off, `power_save` on, ping 20 × 0,5 s : moyenne 73 ms, max 281 ms.
- Firmware (lu, rien d'écrit) : `sys.KeyMouse.mKeyMouseState` est **modifiable par l'app** (`run-as` : untrusted_app → on puis
  off) ; `input keyevent 290` (`TV_KEYMOUSE_MODE_SWITCH`) injecté ne bascule pas le mode (seule la vraie télécommande le fait
  sans doute). `/system/xbin/su` n'est pas setuid : pas de root pour l'app ; `iw … set power_save off` reste impossible.

### Ce que fait le verrouillage (code prêt)
| Point | Comment | Vérifié par |
|---|---|---|
| Démarrage direct dans le lecteur | propriétaire de l'appareil, HOME persistant (alias `.Home`), autres apps lançables désactivées | `check-t16.sh boot` (première image en s depuis le noyau, aucune autre app affichée) |
| Home, Récents, barre d'état, menu Power long | lock task sans aucune fonction système (`LOCK_TASK_FEATURE_NONE`), barre d'état et keyguard coupés | `check-t16.sh keys`, `longpress` |
| Toutes les autres touches | `dispatchKeyEvent` avale tout (inchangé depuis T7) ; seuls 4 chiffres = code ouvrent le menu | `check-t16.sh keys 0-300`, `combo` |
| Power, Sleep, EndCall | verrou CPU permanent (sinon la box se suspend, P6537), écran rallumé dès qu'il s'éteint (clignotement noir attendu) | `check-t16.sh keys` (écran revenu en ≤ 3 s) |
| Mode souris du firmware | remis à off par l'app toutes les 100 ms (P6454), donc OK arrive à l'app après chaque redémarrage | `check-t16.sh status`, essai à la main |
| Économie d'énergie Wi-Fi | sans root : un octet UDP vers la passerelle toutes les 200 ms tient la puce éveillée (P6453) | `check-t16.sh status` (ping) |
| Retour au premier plan | HOME = lecteur, relance < 2 s | `check-t16.sh front` |

### Lancer sur la box (dans cet ordre, box réveillée)
```sh
scripts/check-t1.sh                  # garde-fou sur la box AVANT de verrouiller (4.6)
scripts/lockdown.sh --dry-run        # liste des apps qui seront désactivées, rien ne change
scripts/lockdown.sh --reboot         # compile, installe, AOT, verrouille, redémarrage gracieux
scripts/check-t16.sh status          # puis, chaque commande sous 10 min :
scripts/check-t16.sh boot
scripts/check-t16.sh front combo longpress
scripts/check-t16.sh keys 0-99; scripts/check-t16.sh keys 100-199; scripts/check-t16.sh keys 200-300
scripts/check-t7.sh </dev/null; scripts/check-t8.sh </dev/null
scripts/unlock.sh --reboot           # une fois : la box doit revenir comme avant (lanceur, apps, réglages)
scripts/lockdown.sh --no-build --reboot
```

### Touches testées (aussi à essayer à la main sur la vraie télécommande)
Attendu pour chacune : **rien ne change à l'écran** (le fond continue, pas de menu, pas de message, pas de pointeur, pas de
changement de volume), sauf Power (et Sleep) : noir bref puis retour seul de l'image. Puis `1` `1` `3` `7` : le menu s'ouvre ;
Back le ferme.

Fichier de touches de la box `/vendor/usr/keylayout/ff1b0030_pwm.kl` (récepteur IR `ff1b0030.pwm`, toutes dans 0-300) :

| Touche (kl) | scancode | keycode | | Touche (kl) | scancode | keycode |
|---|---|---|---|---|---|---|
| POWER | 116 | 26 | | VOLUME_UP | 115 | 24 |
| HOME | 102 | 3 | | VOLUME_DOWN | 114 | 25 |
| BACK | 158 | 4 | | VOLUME_MUTE | 113 | 164 |
| MENU | 139 | 82 | | MEDIA_PLAY_PAUSE | 164 | 85 |
| DPAD_UP / DOWN | 103 / 108 | 19 / 20 | | MEDIA_PREVIOUS / NEXT | 122 / 123 | 88 / 87 |
| DPAD_LEFT / RIGHT | 105 / 106 | 21 / 22 | | PROG_RED / GREEN | 183 / 184 | 183 / 184 |
| DPAD_CENTER (OK) | 232 | 23 | | PROG_YELLOW / BLUE | 185 / 186 | 185 / 186 |
| ENTER | 28 | 66 | | SEARCH | 217 | 84 |
| DEL | 14 | 67 | | ASSIST | 141 | 219 |
| 1 … 9, 0 | 2 … 10, 11 | 8 … 16, 7 | | NOTIFICATION | 143 | 83 |
| TV_KEYMOUSE_MODE_SWITCH (souris) | 388 | 290 | | | | |

Balayage `input keyevent` : **0 à 300** un par un (couvre la liste ci-dessus, celles de HWTEST test 3 :
`0 5 9 UP DOWN LEFT RIGHT CENTER BACK MENU`, et les touches système hors télécommande : 120 capture, 187 Récents, 219/231
assistant, 220/221 luminosité, 223/276 veille, 224 réveil, 284 toutes les apps). Appui long : Power, Home, Back, Menu, OK.
Par touche, `check-t16.sh` compare : fenêtre en focus, activité au premier plan, état lock task, écran éveillé, mode souris,
volume HDMI, luminosité, liste des couches SurfaceFlinger (message, volume, capture), nombre de captures, pid du lecteur, menu fermé.
Résultat : **à mesurer** (box injoignable pendant ce job).

### Reste à vérifier sur la box
- Que le verrou CPU suffise contre la veille profonde de ce firmware après Power (sinon : Power reste à retirer du fichier de
  touches en T17, écriture système).
- Le retrait du compte n'est pas fait : `lockdown.sh` coupe l'authentificateur Google le temps de `dpm set-device-owner`
  puis le remet (le compte reste). Si Android refuse quand même, le script s'arrête sans rien changer d'autre.
- HDMI-CEC : une télé éteinte peut mettre la box en veille ; le lecteur la rallumera (et peut-être la télé). À voir sur place.

## Réactivité — mesures avant / après (2026-11-10, job `20261110-1815-mediaplayer-reactivite`, Fable)

Quatre aspects mesurés sur la box (192.168.1.50, APK 0.8-t8) avant de toucher au code, puis après. Un seul script :

```sh
cd MediaPlayer
scripts/deploy.sh                                        # compile, installe, compile sur la box (AOT), lance
scripts/measure-reactivity.py <label> [switch api idle menu start] [runs=3]
# tableau sur la sortie, détail dans ../logs/mp-react/<label>.json ; les réglages de la box sont remis à la fin
```

Le script ne redémarre jamais la box ; `start` fait `am force-stop` + `am start`, 65 s entre deux arrêts (garde-fou anti-plantage).
Fond pendant `menu`, `api`, `idle`, `start` : `eb-giygas.frag` (lourd). Temps en ms, médiane / pire.

| Aspect | Mesure | Avant | Après |
|---|---|---:|---:|
| 4. Démarrage | lancement → première image (début du fondu) | 2954 / 2982 | **863 / 878** |
| 4. Démarrage | lancement → image entière (fin du fondu de 600 ms) | 3571 / 3605 | **1492 / 1508** |
| 4. Démarrage | lancement → serveur HTTP à l'écoute | 2289 / 2291 | 1335 / 1386 |
| 3. Panneau | `GET /api/state` toutes les 2 s (rythme du panneau) | 130 / 384 | **39 / 61** |
| 3. Panneau | `PATCH /api/settings` après 1,5 s de pause (un clic) | 334 / 364 | **47 / 55** |
| 3. Panneau | `PATCH` qui change de look (réponse) | 76 / 371 | 40 / 48 |
| 3. Panneau | `GET /api/screenshot` (1920x1080) | 3158 | **1425** |
| 3. API en rafale | `/api/state` (18 Ko) · `/api/library` (13 Ko) · `/api/stats` | 34 · 30 · 16 | 38 · 29 · 22 (inchangé, bruit) |
| 3. API en rafale | `/api/logs?tail=200` | 187 (29 Ko) | 298 (42 Ko, journal plus long) |
| 3. API en rafale | images manquées par le fond pendant le test | 3 sur 1020 | 0 sur 1080 |
| 2. Look | choix (PATCH) → première image du nouveau look | 681 / 699 | 672 / 756 |
| 2. Look | playlist `next` → première image | 668 / 688 | 654 / 675 |
| 2. Look | dans le noir : lecture + compilation + 2 images (`next`) | 55 / 77 | 38 / 63 |
| 2. Look | choix → look entièrement visible | 1296 / 1310 | 1287 / 1375 |
| 2. Look | **fondu court** (job `20261110-1945`, `manualFadeMs` 150) : choix (PATCH) → première image | 672 / 756 | **234 / 310** |
| 2. Look | fondu court : `next` API → première image · → entièrement visible | 654 / 675 · 1287 | **200 / 233 · 362 / 395** |
| 2. Look | fondu court : choix (PATCH) → entièrement visible | 1287 / 1375 | **402 / 477** |
| 2. Look | images perdues par transition | 2 / 5 | 2 / 8 |
| 1. Menu | flèche → dessin soumis (24 touches) | 20 / 26 | 21 / 29 |
| 1. Menu | flèche → image terminée (`gfxinfo`) | 24 / 31 | 26 / 34 |
| 1. Menu | première ouverture d'une série (4e chiffre → dessin / image terminée) | 62 / 101 | 78 / 115 |
| 1. Menu | réouvertures | 16 / 21 | 16 / 24 |
| 1. Menu | `check-t7` : pire latence sur 25 touches, shader lourd | 28 | 28 |

Ce qui a été corrigé (gains nets) :
- **Démarrage, −2,1 s.** (a) L'APK debug tournait interprété (`run-from-apk`) : `deploy.sh` et `check-t3/t4/t5` le compilent maintenant sur la box après chaque installation (`box_aot`, ≈ 30 s). À lui seul : première image à 1610 ms. (b) L'app n'attend plus le serveur HTTP (inventaire complet de la bibliothèque, métadonnées vidéo, mDNS) ni un inventaire des shaders avant de lire le premier look : le serveur démarre sur son fil, en parallèle.
- **Panneau, 3 à 7 fois plus vif.** La puce Wi-Fi de la box s'endort après ≈ 0,3 s sans trafic ; chaque sondage (toutes les 2 s) et chaque clic attendait une balise (`ping` espacé : 100 ms en moyenne, 275 ms au pire, contre 3 ms en rafale). Tant qu'un client parle au serveur (10 s après sa dernière requête), l'app envoie 1 octet UDP au client toutes les 100 ms (`RadioKeepAwake`) : la puce reste éveillée, `ping` espacé à 3 ms. Rien n'est envoyé panneau fermé.
- **Capture d'écran, 2,2 fois plus rapide** : PNG écrit par `FastPng` (zlib rapide) au lieu de `Bitmap.compress` ; mêmes pixels, fichier de 1,4 Mo au lieu de 1,1 Mo.
- Nouveau journal `slow request: <méthode> <famille de route> queued / read / handled / written` pour toute requête de plus de 100 ms (sans nom de fichier ni paramètre).

Ce qui a été mesuré et laissé tel quel :
- **Changement de look** : 1,3 s dont 1,2 s de fondu (`playlist.fadeMs` = 600 ms, deux fois). Le noir entre les deux ne dure que 40 à 150 ms. La lecture du fichier se fait maintenant pendant le fondu sortant (gain ≈ 15 ms sur `next`, dans le bruit ailleurs). Compilation : 1 ms pour un shader déjà vu depuis le lancement de l'app, 9 à 71 ms la première fois (`castle-night` 71 ms), toujours dans le noir : ni cache de binaires ni compilation hors du fil GL ne se justifient. Pour un changement plus vif, le seul levier est la durée du fondu (décision de Jérôme). **Fait le 2026-11-10 (job `20261110-1945`)** : réglage `background.manualFadeMs` (150 ms de chaque côté par défaut, 0 à 5000, absent ou faux → 150) pour tout changement venu du menu, du panneau ou de l'API (`settings`, `next`, `previous`) ; la playlist (`timer`), le démarrage, le rechargement, le raccord de boucle et les petits noirs de changement de cran gardent `playlist.fadeMs` / leurs durées. `playlist.fadeMs` plafonne le fondu manuel (`min`) : `fadeMs` à 0 reste « aucun fondu » (T5 `settings-visible-under-500ms` le règle ainsi). Contrôles : JVM 208 tests, 0 échec ; check-t3 29/29 ; check-t4 53/53 (avec `T4_VIDEO`) ; check-t5 104/104 ; check-t7 29/29 ; check-t8 18/18.
- **Menu** : 1 à 2 images d'écran entre la touche et le dessin, au plancher ; aucun changement. Les écarts avant / après sont du bruit (une image d'écran = 16,7 ms) ; juste après un lancement de l'app les réouvertures montent à 26 ms. `check-t7` : 28 ms au pire dans les deux cas ; `check-t8` (menu sur une vidéo 1080p) : 34 ms (26 ms à T7b), seuil 100 ms. Première ouverture d'une série ≈ 0,1 s.
- **API en rafale** : 16 à 38 ms par requête, dont ≈ 7 ms de réseau ; inchangé.

Non mesuré : reprise après coupure de courant (interdit de redémarrer la box), coupure du Wi-Fi (adb passe par le Wi-Fi), clavier Wi-Fi et vraie répétition d'une touche tenue (pas de matériel pilotable par adb : `input keyevent` n'envoie pas de répétition).

Contrôles après le job : JVM 206 tests, 0 échec ; check-t3 29/29 ; check-t4 53/53 (avec `T4_VIDEO=` la vidéo de test du dépôt principal, absente d'un worktree) ; check-t5 104/104 ; check-t7 29/29 ; check-t8 18/18.
Piège rencontré pendant les tests : mode souris du firmware activé par la télécommande (OK avalé, `check-t7 wifi` interrompu) : `adb shell setprop sys.KeyMouse.mKeyMouseState off` (P6454).

## T7b — Habillage « magnétoscope » du menu 0000 (2026-11-10)

Référence : `_candidates/ref-menu-vcr.png` (OSD de magnétoscope 8 bits). Police pixel embarquée
`assets/fonts/PressStart2P-Regular.ttf` (OFL 1.1, voir `assets/LICENSES.md`). APK toujours **0.8-t8**
(les scripts check-t7/check-t8 n'acceptent que 0.7-t7 et 0.8-t8).

### Relancer

```sh
scripts/build.sh app && scripts/build.sh test          # 191 tests JVM, 0 échec
scripts/deploy.sh --no-build
scripts/check-t7.sh gate shader latency </dev/null      # 19/19 (≈ 2 min)
scripts/check-t7.sh wifi idle fps </dev/null            # 12/12 (≈ 3 min) → 29 contrôles distincts, tous verts
scripts/check-t8.sh </dev/null                          # 18/18 (≈ 6 min)
```

### Résultats sur la box (192.168.1.50)

| Contrôle | Résultat |
|---|---|
| Ouverture par 0000 seulement | `closed-keys-invisible` et `wrong-code-state` verts ; panneau bleu opaque : 993 600 pixels changés à gauche, **0 à droite de x = 1000** (bleu jusqu'à x = 984) |
| Latence touche → dessin, shader lourd | **max 28 ms** sur 25 touches (seuil 100 ms inchangé) |
| Latence touche → dessin, vidéo 1080p | **max 26 ms** sur 25 touches (check-t8) |
| Wi-Fi, mot de passe en clair, oubli | `wifi-*` verts ; mot de passe absent de logcat et de `settings.json` |
| Fond à 60 i/s menu fermé, fermeture après 30 s | verts |
| check-t8 | 18/18 (auparavant 17/18) |

### Revue visuelle (captures regardées)

Captures recadrées sur le menu (x < 1000) dans `hwtest/captures/t7b/` : `settings*.png` (réglages, case
SHUFFLE cochée/décochée, barre de volume sélectionnée), `wifi*.png` (réseau courant à carré jaune, réseaux
mémorisés, barres de signal, nom long complet en ligne d'aide), `keyboard-ssid.png`, `keyboard-password.png`
(mot de passe en clair, touche `abc` active en jaune pâle), `network.png`, `forget.png`, et les captures des
tests (`t7-heavy-menu.png`, `t8-menu-*.png`). Planche de comparaison : `planche-ref-vs-t7b.jpeg`.
Zoom au plus proche voisin : points de police carrés (4 × 4 px), aucun lissage ni dégradé.

Écarts voulus avec la référence : pas de colonnes de boutons latérales (la moitié droite reste au fond
animé, exigé par check-t7) ; « PRESS PLAY TO EXIT » devient « PRESS BACK TO EXIT / RETURN / CANCEL ».

## T11 — Scènes en géométrie : starfield, mystify (2026-11-10)

Deux fonds `scene` dessinés en Kotlin + GLES 2.0 (`app/.../background/scenes/`), rangés dans la
bibliothèque des shaders sous les noms `starfield.scene` et `mystify.scene` : réglage
`background.shader.file`, `/api/library` (ligne `"type": "scene"`, non supprimable, non téléchargeable),
menu 0000 (ligne Shader), playlist (`{ "file": "mystify.scene" }` ou `{ "scene": "starfield" }`), bench.
Même GLSurfaceView, même résolution adaptative, même capture que les `.frag`. Aucun préréglage.

### Résultats locaux

- `OFFLINE=1 scripts/build.sh app` : APK debug construit.
- `OFFLINE=1 scripts/build.sh test` : **198 tests, 0 échec** (12 nouveaux : `SceneGeometryTest` 10,
  `ShaderLibraryTest` +1, `FileLibraryTest` +1 ; liste attendue de `scan` mise à jour). Couvert : phase 0 = phase 1
  (écart < 0,001 px), raccord de Mystify aussi régulier qu'au milieu de la boucle, nombres de tours
  entiers, échelle avec le cran, quads en capsule, découpe des longs segments sans recouvrement.

### Sur la box (HK1 Max, Mali-450)

| Vérification | Résultat |
|---|---|
| `scripts/deploy.sh --no-build` | installé, lancé |
| Écran, boucle entière (`/api/stats` toutes les 5 s) | starfield : 960x540 tenu 65 s, 59,0 à 60,0 i/s, 0,12 % d'images manquées ; mystify : 960x540 tenu 95 s (boucle de 90 s), 59,0 à 60,2 i/s, 0,10 % |
| `scripts/bench.sh mystify.scene starfield.scene` puis le bench complet de `check-t3.sh bench` | starfield 7,1 / 7,2 / 6,7 / 6,3 ms (light) ; mystify 23,8 / 13,5 / 9,5 / 6,1 ms (« heavy », voir pièges) |
| Limites GLES lues au premier lancement (`LineBatch`, journal) | lignes natives crénelées seulement, points natifs : d'où des quads pour tout |
| Playlist `starfield` (scene), `demo-plasma.frag`, `mystify.scene`, `nebula` (inconnue) | enchaînement dans l'ordre, `nebula.scene` sautée (« file missing »), la playlist continue |
| Menu 0000, ligne Shader, flèche droite depuis Mode 7 Drive | Mystify, puis Noise Clouds |
| `check-t3.sh` (en deux fois) | **29 passés, 0 échec** |
| `check-t4.sh` | **49 / 51** : `alpha-on-video` (pas de vidéo locale) et `hardware-shader` (analyseur `dumpsys`), échecs déjà connus |
| `check-t5.sh` | **96 / 98** : `transfer-seed` (pas de `loop.mp4` local) et `no-large-test-files`, déjà connus |
| `check-t7.sh` | **29 passés, 0 échec** |

Captures regardées (1920x1080, statistiques et texte par-dessus) : `hwtest/captures/t11/starfield.jpeg`,
`hwtest/captures/t11/mystify.jpeg`. Texte net, lignes de 1,8 px au cran (≈ 3,6 px à l'écran) avec un
bord lissé, halo de Mystify, traînées des étoiles qui s'allongent vers les bords. Les réglages de la box
sont revenus à l'identique à la fin (`settings.json` comparé).

Relancer : `scripts/deploy.sh --no-build`, puis choisir la scène au menu 0000 (ligne Shader) ou par
`PATCH /api/settings {"background":{"mode":"shader","shader":{"file":"starfield.scene"}}}` ;
`scripts/bench.sh mystify.scene starfield.scene`.

### Pièges

- **Épaisseur des lignes** : GLES 2.0 ne promet que des lignes de 1 px, sans lissage. Chaque segment est
  une capsule faite d'un quad ; la couverture est calculée par pixel depuis la distance à l'axe et aux
  deux bouts (`a` depuis le début, `b` depuis la fin : la plus petite est exacte en fp16).
- **Longs quads en diagonale** : le tuileur du Mali-450 range un triangle dans toutes les tuiles de sa
  boîte englobante. Les segments sont coupés tous les 64 px (pièces jointives, sans recouvrement).
  Mystify passe de 26 à 18 ms au bench.
- **Bench des scènes pessimiste** : `ShaderBench` met un `glFinish` avant et après chaque image. Le
  calcul CPU (≈ 2,5 ms) et le processeur de géométrie s'ajoutent alors au processeur de pixels, alors
  qu'à l'écran ils se chevauchent d'une image à l'autre. Mystify sort « heavy » au bench mais tient
  960x540 à 60 i/s à l'écran sur toute sa boucle. Pour une scène, c'est la mesure à l'écran
  (`/api/stats`, résolution adaptative) qui fait foi.
- **Attente de la vsync** : sur le fil GL, le premier appel qui touche l'image (`glClear`) attend le
  tampon libre (jusqu'à 12 ms mesurés). Ce n'est pas un coût du dessin. Une rotation de 3 VBO n'a rien
  changé, elle a été retirée.

## T5b — Corrections après mesure réelle HK1 Max (2026-11-10)

La box a signalé **5 vsyncs perdus**, minimum **56,22 i/s**, pendant un envoi de **50 Mio en 14,7 s**
avec interrogation de `/api/state` ; HTTP 201, mémoire +2 Mio et processus stable. Ce défaut reste à
remesurer sur le matériel après ces corrections : les fils HTTP (écoute, travailleurs dont envoi,
délais) passent explicitement en priorité Android `THREAD_PRIORITY_BACKGROUND` dès leur entrée ; les
écritures disque utilisent un tampon réutilisé de **64 Kio**, vidé avant l'unique `fsync` final ; le
cache de performances publie ses instantanés sans verrou partagé entre `/api/state` et le rendu.
Les cartes sont copiées seulement aux mutations du cache. Aucun plafond serveur de débit ajouté sans
mesure prouvant sa nécessité ; les critères T5 restent **≥59,5 i/s**, **16,0–17,2 ms**, **zéro perte**.

Les scripts T4/T5 choisissent, sans variable `T4_VIDEO`/`T5_VIDEO`, le fichier local
`media/videos/test-1080p30.mp4` s'il existe, sinon `media/videos/loop.mp4` s'il existe. En dernier recours,
ils gardent l'ancien `videos/loop.mp4` de la box. Un chemin explicite est prioritaire et n'est jamais
remplacé silencieusement. La composition HWC accepte maintenant le format réel à deux lignes, y compris
`SurfaceView - com.pocaille.mediaplay[...].pocaille.mediaplayer.MainActivity#0`, suivi de `rel -2 | Device | …`.
Un type Client/GLES, inconnu ou absent reste un échec. Le contrôle final T5 compte les chemins non vides
plutôt que la taille de sortie : une sortie vide/CRLF vaut zéro, une erreur de scan reste un échec.

Pour T4 uniquement, chaque période avec surimpression est comparée à la période correspondante de la
mesure sans surimpression prise juste avant : **au plus une perte supplémentaire pour 300 images**,
en normalisant par les créneaux attendus (images rendues + vsyncs perdus, comme `FrameStats.missedPct`).
Les deux mesures gardent **≥59,5 i/s**, **16,0–17,2 ms** et
un plafond absolu de **1 % de pertes par période**, calculé sur les comptes entiers, sans dépendre du
pourcentage arrondi du journal. Il faut toujours deux périodes complètes par mesure, aucun redémarrage
du fond et les changements de phrase. Raison : la HK1 perd parfois une image isolée sur 300, également
avec les shaders seuls et sans surimpression ; la comparaison mesure le coût ajouté par la surimpression.
Cette tolérance T4 ne s'applique pas au transfert T5.

Vérification locale T5b et décisions détaillées : `docs/journal/jobs/MEDIAPLAYER/20261110-0925-mediaplayer-t5b-fixes.md`.
`OFFLINE=1 scripts/build.sh` : **BUILD SUCCESSFUL**, APK app + hwtest ; `./gradlew --offline --no-daemon
-Pkotlin.compiler.execution.strategy=in-process test` : **148 tests distincts, zéro échec/erreur/ignoré
dans chaque variante debug/release**. Python : **16 tests T4 + 14 tests T5**, zéro échec ; `bash -n`
sur les deux scripts shell modifiés et `git diff --check` : OK. Aucun téléchargement ni dépendance ajoutée.
Relancer ensuite sur la box `scripts/check-t4.sh fps hardware image`, puis `scripts/check-t5.sh transfer`,
avec revue des captures T4. Aucune commande ADB ni nouvelle capture matérielle exécutée dans ce job.
## T7 — Remote menu and in-player Wi-Fi (2026-11-10)

### Local results and scope

- `OFFLINE=1 scripts/build.sh`: app and hwtest debug APKs build; player **0.7-t7**, versionCode **7**.
- `./gradlew --offline --no-daemon -Pkotlin.compiler.execution.strategy=in-process test`: **181 distinct tests, 0 failures in each debug/release variant** (34 new T7 tests; 147 existing tests retained).
- `PYTHONDONTWRITEBYTECODE=1 python3 scripts/test-check-t7.py`: **13 tests, 0 failures**. Negative controls cover the 100 ms boundary, worst-batch latency, incomplete/large logcat snapshots, missing evidence, truncated PNGs, explicit visual review, literal Android shell arguments, and rejection of an old APK before remote writes.
- `bash -n scripts/check-t7.sh` and `git diff --check`: pass.

No real ADB, box connection, installation, Android emulator or Mac GPU render was used. Gradle uses an isolated job cache and the existing read-only Maven cache, with the already installed Gradle/JDK/SDK and no downloads or new dependencies. Local text logs: `logs/check-t7-local/`. **No T7 box screenshots, Wi-Fi connection outcomes, frame rate or sub-100 ms hardware result are claimed here.** The existing T4 native screenshot was viewed for overlay context only.

### Models and application behavior

| Area | New JVM cases |
|---|---|
| `KeyComboDetector` (9) | Correct/wrong code, exact 3 s timeout, activity from other keys, changed/unchanged code, extra leading digits, 4–8 digits including leading zero, reset after success |
| `RemoteMenuModel` / `MenuSettings` (9) | Wrapping, held arrows, actions, nested Back, stable row selection during refresh, key-only idle deadline, closed-state isolation, actual SettingsStore update using file names, every setting/9 anchors, bounds/empty catalog |
| `OnScreenKeyboard` (8) | Movement, uppercase, deletion/empty input, direct digits, every printable ASCII password character, short-row focus, submit vs Save only, bounded/cleared text |
| `MenuResolution` (4) | One temporary resolution rung, light-shader exception, late frames, floor/half-rate limits |
| `WifiAttempt` (4) | Target-specific completion, authentication error, exact timeout, unsupported-security classification |

`dispatchKeyEvent` consumes all delivered keys. Only the configured digit suffix opens the menu; remote and `adb shell input keyevent` use the same path. Held arrows repeat; held OK/Back/digits do not run destructive actions repeatedly. Enter and numpad Enter also mean OK. Key-up activity extends the 30 s deadline; catalog/network/header updates do not.

The root has the **15 explicitly requested entries**, with 12 visible rows and immediate scrolling. Changes go through SettingsStore; file scans and Wi-Fi calls run on workers. The native Canvas caches text/cells outside `onDraw`, has no transition, and leaves the right side of the moving background visible. The first hardware Canvas submission precedes a requested temporary resize. Menu-time windows do not feed adaptive learning or perf-cache entries; the normal level is restored on close, and the reservation stays at one rung until then. A light 960x540 shader with no missed frames and max interval below 20 ms keeps its level; unknown/late/lower-step shaders reserve a rung within the configured floor. This is a conservative interval-based policy, not a GPU-time measurement.

Wi-Fi saved rows connect on OK; separate Forget rows and a confirmation prevent accidental deletion. The current network has no Forget action, and the existing service also rechecks the live ID before deletion. Scans refresh on entry, on request and on scan-result broadcasts; cached/throttled/unavailable results are labeled. Supported connections are WPA/WPA2 PSK and open networks; WEP/enterprise/SAE-only networks are marked unsupported. Add network supports a manual SSID. Normal password validation saves and requests connection; **Save only** is an additional explicit action for provisioning and the safe test fixture. Passwords are always drawn in large clear text, then removed from keyboard state on submit/cancel/close; diagnostics expose only their length. Android stores credentials; settings and app logs never receive them.

Connection monitoring runs asynchronously: Connected requires the requested network ID/SSID, completed supplicant state and an IP address; authentication failure shows Wrong password; the monotonic deadline is 20 s for Timeout. These three outcomes still require real-box checks. API references: [Wi-Fi scans](https://developer.android.com/develop/connectivity/wifi/wifi-scan), [WifiManager broadcasts](https://developer.android.com/reference/android/net/wifi/WifiManager).

### Run on the box

```sh
scripts/build.sh
scripts/deploy.sh --no-build  # Chat/operator on the box connection; checker itself never installs.
scripts/check-t7.sh </dev/null
# Or select cases:
scripts/check-t7.sh gate shader latency wifi idle fps </dev/null
scripts/check-t4.sh </dev/null
```

T7 requires the already deployed T7 debug APK and existing `adb`, Python 3 and ffmpeg. It refuses an older app before touching settings. Every Android shell argument is protected, including debug broadcasts. Cases run in the foreground with no child left running. Each assertion prints one English PASS/FAIL line with measured values; missing evidence is FAIL. Exit failure still restores settings/perf and archives only this run's files under `/sdcard/MediaPlayer/_to_delete/`. Backups/report/JSON/logcat: `logs/check-t7/run-<id>/`; native PNGs: `hwtest/captures/t7/<id>/`.

| Case | Evidence / acceptance |
|---|---|
| gate | Solid shader, overlays/stats off. Wrong code plus Menu/OK/Enter/arrows/Back/digits yields pixel-identical full decoded captures. `0000` changes only the left column; Back returns to the identical background. PNG CRCs, full decode and native 1920x1080 size are checked. |
| shader | Left/right on Shader changes actual shown file and >10,000 pixels of the uncovered right side; PNGs saved. Left restores the exact uncovered background; dynamic header text is excluded from that last comparison. |
| latency | Existing T3 heavy shader under a unique name, fixed 960x540; opening plus 24 alternating arrow keys. Log reports the worst eventTime-to-hardware-Canvas delay per batch; **every batch <100 ms**, at least 25 drawn keys. Before/open/after snapshots prove exactly one reserved rung and restoration. This measures draw submission, not HDMI presentation. |
| wifi | Current network shown; a unique non-visible fictitious WPA2 SSID/password entered through actual keyboard keys, saved with Save only, then forgotten via confirmation. No saved Connect row is selected. Current ID must remain unchanged. Refresh completion is identified by a revision so a stale empty list cannot falsely prove cleanup. Password absent from logcat/settings. |
| idle | Last real key timestamp and the idle-close timestamp prove 30,000 ms with <100 ms handler dispatch delay. No key is sent during the wait. |
| fps | Menu closed, pixel-tunnel at 320x180, two full fresh 5 s periods. Reuses the unchanged T4 metrics: **>=59.5 fps, mean 16.0–17.2 ms, zero missed frames**, no restart/transition in the measurement. |

The Wi-Fi case never forgets, edits or forcibly reconnects the current network. Cleanup may forget only the unique fixture identified by both SSID and non-current saved ID; if it cannot prove safe cleanup it reports FAIL and the remaining fixture name. Real protected-network switching, Wrong password and Timeout must be checked separately by the operator; they are deliberately absent from this connection-preserving automated run. Do not replace any threshold after a failure: send the exact report and evidence back to the coder.

### Mandatory visual review on the box

Open the actual T7 PNGs: `closed`, `wrong-code`, `open`, `back`, `shader-before/right/left`, `heavy-menu`, `wifi`, `password-clear`, `forget-confirmation`. Check legibility/selection at TV distance, a visible background on the right, actual shader change, current SSID/signal strength, the entire fictitious password in large clear text, and Cancel selected first in the confirmation. No synthetic preview substitutes for these captures.

After viewing, create `visual-review.json` in the run directory:

```json
{"menu-readable-background-visible":true,"closed-wrong-code-identical":true,"shader-change-visible":true,"wifi-current-network":true,"password-large-and-clear":true,"forget-confirmation":true}
```

```sh
python3 scripts/check-t7-metrics.py review logs/check-t7/run-<id>/visual-review.json
```

Also check the real infrared remote: hold each arrow, verify Enter/OK, switch a real saved/protected network when explicitly intended, and confirm the menu continues to respond during scans/connection attempts. Android launcher/settings screens must never appear. T4 scripts and thresholds are unchanged; their hardware rerun is pending with T7.

## T5 — API HTTP locale, authentification et téléversements (2026-11-10, job `20261110-0800-mediaplayer-t5-http-server-codex`)

### Résultats locaux réellement obtenus (sans box, sans port HTTP, sans GPU Mac)

- `OFFLINE=1 scripts/build.sh app` : **BUILD SUCCESSFUL**, APK **0.6-t5**, versionCode **6**.
- `./gradlew --offline --no-daemon -Pkotlin.compiler.execution.strategy=in-process test` : **147 tests distincts, 0 échec dans chaque variante debug/release** ; 43 nouveaux tests T5, les 104 tests antérieurs conservés. Ce ne sont pas 294 tests distincts.
- `PYTHONDONTWRITEBYTECODE=1 python3 scripts/test-check-t5.py` : **13 tests, 0 échec** (cadence, présentation, PNG complet, revue visuelle obligatoire, conservation des gros fichiers).
- `bash -n scripts/check-t5.sh`, `node --check app/src/main/assets/web/app.js`, `git diff --check` : OK.
- Simulation locale avec **faux ADB et faux curl**, sans réseau : une installation volontairement en échec provoque la restauration, le script sort **1** ; aucun curl n’est appelé. Cela valide le piège EXIT, pas une installation réelle.
- Conversion de **14 Mio** de données de test en deux morceaux de **8 Mio + 6 Mio** : SHA-256 concaténé identique, marqueur original vide. Un SHA-256 incorrect refuse de vider l’original. Aucun octet d’un média utilisateur n’est touché.

Les tests JVM n’instancient pas `HttpServer.start()` : ils passent des flux mémoire au protocole/routage réels. Aucun serveur, émulateur Android, ADB réel ou travail GPU n’a été lancé. Les journaux locaux sont dans `logs/check-t5-local/`.
Le premier nouveau cache de job a fait télécharger **la distribution du wrapper Gradle 8.5** malgré `--offline` ; ce mode ne protège pas le wrapper. Les dépendances Maven sont restées dans le cache existant, sans ajout de bibliothèque. Les lancements suivants ont réutilisé cette distribution, avec cache du job dans `.gradle/t5-home/`, dépendances en lecture seule (`GRADLE_RO_DEP_CACHE=/Users/pocaille/.gradle/caches`), JDK 17/SDK existants et compilateur Kotlin dans le processus. Aucun téléchargement de média ou de police.

| Couverture JVM nouvelle | Cas vérifiés |
|---|---|
| `ApiRoutesTest` : 18 tests | Toutes les routes API sans jeton → 401 ; mauvais code ; JSON invalide ; attente croissante après 5 échecs ; jeton relu depuis son fichier privé, cookie, limite de 64 sessions ; code modifié ; PATCH partiel, champ faux conservant sa valeur courante, champs frères préservés, bornes, écouteurs ; état complet ; actions/stats/logs/Wi-Fi/capture via backend factice ; méthodes/404 ; fichiers APK non supprimables ; cycle upload/download/corbeille ; erreur GLSL en direct ; refus avant lecture du corps/100 Continue ; origine navigateur |
| `UploadsTest` : 14 tests | Nettoyage du nom, extension normalisée, chemins/control/`..` refusés ; extensions par type ; coupures des lectures à 1/2/3/7/17/31/4093/65536 octets ; UTF-8 ; préfixes de délimiteur dans des octets binaires et au bord d’un bloc ; limites déclarées/réelles, fichier vide ; mauvais multipart, plusieurs fichiers, données après fermeture ; envoi tronqué retenu en corbeille ; refus avant manque d’espace ; aucun écrasement ; corbeille identique ; liens symboliques sortants refusés ; flux généré de 5 Mio sans fichier entier en mémoire, publication seulement à la fin |
| `HttpTest` : 6 tests | URL et `+` ; doublons de Content-Length, transfert chunked, taille absente/négative/démesurée ; traversée, encodage et en-têtes invalides/trop grands ; longueur stricte, troncature ; longueur UTF-8 des réponses ; erreur backend JSON sans détail privé |
| `FileLibraryTest` : 5 tests | Classe de perf liée à la signature réelle ; 1000 inventaires sans nouvelle lecture ; métadonnées/avertissement vidéo en cache ; tailles et téléchargement exact des fichiers intégrés/utilisateur ; alias système ; stockage média bloqué sans empêcher l’inventaire intégré et son téléchargement |

### Vérification matérielle à exécuter par le chat — NON EXÉCUTÉE ici

Depuis le Mac qui a accès à la box, dans ce worktree ou après sa fusion :

```sh
cd MediaPlayer
OFFLINE=1 scripts/build.sh app
./gradlew --offline test
scripts/check-t5.sh                          # 50 Mio, tous les cas T5
BIG=1 scripts/check-t5.sh transfer            # 500 Mio, session indépendante avec sauvegarde/restauration
# Facultatif : remplace les sources locales media/videos/test-1080p30.mp4 puis loop.mp4 :
T5_VIDEO=/chemin/vers/un/clip-existant.mp4 scripts/check-t5.sh
# Exemples ciblés, chacun installe, sauvegarde et restaure sa propre session :
scripts/check-t5.sh routes uploads latency
scripts/check-t5.sh wifi actions session
```

Cas disponibles : `routes uploads latency transfer wifi actions session`, dans cet ordre par défaut. Toutes les commandes s’exécutent au premier plan, sans `&` ; le pilote de transfert attend et termine ses enfants curl, y compris sur erreur/interruption. Chaque commande `adb shell` passe par `S()` et reçoit `</dev/null`. Aucun changement de HOME/lanceur, reboot, désinstallation ou opération Resolume/système. L’installation autorisée est seulement `adb install -r -g` de l’app.

`prepare` sauvegarde `settings.json`, `settings.bak`, leurs temporaires, `perf.json` et son temporaire **avant** l’installation ou les réglages. Les médias de test utilisent un préfixe unique par exécution ; aucun nom utilisateur n’est remplacé. L’EXIT trap oublie uniquement le réseau factice s’il reste présent, déplace les fichiers de test via DELETE, restaure les fichiers initiaux et remet le lecteur devant. Si la restauration échoue, les sauvegardes restent dans le dossier du run pour récupération. Le code de connexion est lu depuis les réglages sauvegardés, jamais annoncé ; les jetons/cookies sont dans un fichier curl privé, le dossier du run est en mode 700. Le mot de passe Wi-Fi de test est envoyé sur stdin, jamais dans un fichier de réglages ou de journal.

La vidéo de transfert provient d’un clip **existant**, réduit à une seconde par **copie de flux CPU**, puis répété en flux jusqu’à exactement 50 ou 500 Mio. Aucun rendu/encodage GPU sur le Mac. Le clip source reste intact. L’envoi est limité à 4 Mio/s pour couvrir plusieurs fenêtres de cadence ; les appels state/stats continuent pendant l’envoi. Une source absente ou un remux impossible produit un FAIL explicite, pas une vidéo inventée. La police de test ne sert qu’au stockage/transport ; ce sont des octets factices, elle n’est jamais sélectionnée pour l’affichage.

Les suppressions restent des déplacements en corbeille. Pour satisfaire « aucun fichier de test >10 Mo sur la box » **sans perdre les données**, le nettoyage transforme seulement les gros fichiers de CE run déjà en corbeille en morceaux `.part-0000`, etc., de 8 Mio maximum. Il compare le SHA-256 original au SHA-256 des morceaux concaténés, écrit `.parts.sha256`, puis vide l’original devenu simple marqueur. Si copie/contrôle échoue, l’original reste entier et le run échoue. Aucun fichier préexistant ni aucune autre corbeille ne sont convertis. Reconstitution sans perte, depuis les morceaux triés : `cat <nom>.part-* > <nouveau-fichier>`, puis vérifier le SHA-256 du manifeste. Cette conservation demande temporairement une seconde fois la place du gros fichier ; si l’espace manque, le FAIL protège l’original.

| Cas | Preuve et condition |
|---|---|
| routes | 401 sans jeton sur chaque route ; mauvais code 401 ; formes state/library/stats/logs ; 405/404 ; APK DELETE 403, téléchargement autorisé ; root/JS/CSS ; PATCH invalide partiel sans perdre la valeur ni les frères |
| uploads | .frag, fiche .json, texte UTF-8, PNG et police transportés ; extension interdite 415, traversée 400, écrasement 409 ; téléchargement texte exact ; shader cassé sélectionné puis erreur lisible en bibliothèque ; DELETE conserve le fichier au chemin annoncé |
| latency | Changement simultané de shader et de texte par PATCH, fade 0 : délais du journal monotone **et présentation SurfaceFlinger après les deux couches prêtes <500 ms** ; absence de timestamps = FAIL. Capture système réelle demandée immédiatement, capture API séparée, PNG intégral valide et mode de capture annoncé |
| transfer | 50/500 Mio via POST upload/videos ; interrogation state/stats concurrente ; au moins 5 fenêtres fraîches, **≥59,5 i/s**, moyenne **16,0–17,2 ms**, **0 vsync manqué** ; totaux avant/après inchangés en pertes, sans changement de shader/cran ni remise à zéro ; HTTP 201 ; même PID ; PSS avant/après mesurées, sans seuil mémoire inventé ; taille et métadonnées vidéo présentes |
| wifi | GET courant/enregistrés/visibles ; ajout WPA2 factice avec connect=false, puis oubli ; présence puis absence de son id ; aucun champ password/preSharedKey dans les réseaux enregistrés ; id courant inchangé ; oubli du réseau courant refusé ; mot de passe de test absent du journal |
| actions | Playlist de shaders intégrés : next/previous/reload constatés ; identify visible puis absent après 10 s, capture PNG ; bench d’un seul shader puis retour prêt et entrée de journal |
| session | restart puis safe-mode-off redémarrent seulement l’app ; même jeton accepté après chaque redémarrage ; mode normal constaté |
| sortie | Réponse ADB et lecteur focalisé ; fichiers initiaux remis ; aucun fichier de ce run supérieur à 10 Mio, y compris les téléversements interrompus identifiables |

Les seuils T5 de transfert restent inchangés ; la comparaison T4 avec/sans surimpression est précisée en T5b. Le pilote n’accepte pas des fenêtres périmées, une perte cachée entre deux sondes, une capture PNG tronquée, ou une simple trace de dessin sans présentation. La PSS est une mesure avec delta, pas un succès de performance extrapolé. Le coût de capture/bench est explicite ; ces opérations ne sont pas exécutées pendant la mesure upload/state.

Rapport et mesures : `logs/check-t5/run-<date>-<pid>/report.txt`, JSON des requêtes et `transfer-samples.json`, PID/PSS avant/après, logs et dump SurfaceFlinger. Images natives : `hwtest/captures/t5/<run>/latency-screen.png`, `api-screenshot.png`, `identify.png`.

### Revue visuelle obligatoire, non remplacée par RESULT

Le chat doit **ouvrir les trois PNG** : shader et texte accentué lisibles dans la capture prise après PATCH, fond + surimpression présents dans la capture API (comparée à la capture système), adresse identify en grand. Le PNG API est une composition d’app : `glReadPixels` au cran + surimpression native, ou PixelCopy pour la vidéo ; système et filtre matériel HDMI exclus. Les en-têtes X-Capture l’annoncent. Aucune image nouvelle T5 n’est disponible ou déclarée vue dans ce job sans box.

Après examen seulement, créer dans le run `visual-review.json` :

```json
{"shader-and-text-visible-under-500ms":true,"screenshot-background-and-overlay":true,"identify-address":true}
```

```sh
python3 scripts/check-t5-metrics.py review logs/check-t5/run-<id>/visual-review.json
```

Une clé absente ou fausse échoue. La revue visuelle n’établit pas seule la latence : elle se combine aux timestamps de présentation du cas latency. Si le firmware ne fournit pas ces timestamps, renvoyer le dump exact au codeur ; ne pas remplacer le FAIL par une estimation.

### Régressions T1–T4 et limites restant à vérifier sur la box

Les scripts anciens T1/T2/T3 ont des noms fixes et un nettoyage moins conservateur. **Avant de les lancer**, sauvegarder hors box leurs fichiers susceptibles d’être modifiés : réglages/temp/perf, `videos/loop.mp4`, `shaders/broken-test.frag`, `shaders/test-heavy.frag`, journaux crash/shaders, plus tout nom de fixture annoncé dans leur en-tête. Restaurer ensuite ces originaux, en conservant les fixtures générées dans la corbeille. Ne pas mélanger une régression à une mesure de transfert T5.

```sh
scripts/check-t1.sh </dev/null
scripts/check-t2.sh start playlist broken debug fps soak-start </dev/null
# Plus tard, une fois les 10 minutes du soak écoulées :
scripts/check-t2.sh soak-end restore </dev/null
scripts/check-t3.sh start heavy light relaunch halfrate stats playlist cleanup bench restore </dev/null
scripts/check-t4.sh </dev/null
# Revue des PNG T4 selon sa section ci-dessous, puis restauration des originaux.
```

Garder chaque invocation/commande sous dix minutes ; découper T3 en ses cas si nécessaire. Tout FAIL avec `adb: device offline` se rejoue **une fois sur le cas concerné**, avec restauration, et les deux résultats doivent être conservés. Ne jamais relancer un FAIL fonctionnel comme si c’était un simple offline.

Restent **non mesurés** : disponibilité HTTP sur la box, 60 i/s pendant upload/polling, 500 Mio, PSS réelle, latence de présentation <500 ms, composition PNG, résultat WifiManager de ce firmware, DNS-SD/résolution `.local`, regressions matérielles T1–T4 et état final réel de la box. NsdManager annonce l’instance `melesul3` de `_http._tcp`, mais Android choisit le nom d’hôte : `melesul3.local` n’est pas garanti par cette API. L’adresse numérique reste le secours. `API.md` documente chaque route et ses formes exactes pour T6 ; aucune page T6, menu T7, mise à jour/verrouillage T16 ajoutés.


## T4 — Native text and PNG overlays (2026-11-10, job `20261110-0720-mediaplayer-t4-overlay-codex`)

### Local results (no box access, no Mac GPU work)

`scripts/build.sh app`: **BUILD SUCCESSFUL**, APK **0.5-t4**, versionCode **5**.
`./gradlew --offline test`: **104 tests, 0 failures in each of debug and release**, including 21 new
tests (13 `PhraseSourceTest`, 8 `OverlayPositionTest`). These are 104 distinct tests, not 208.
`PYTHONDONTWRITEBYTECODE=1 python3 scripts/test-check-t4.py`: **11 passed** (hardware evidence parser).
`bash -n scripts/check-t4.sh` and `git diff --check`: passed. A simulated ADB install failure exercised the
script's restore trap and returned exit **1**; this is a script safety check, not a hardware result.

The first bare Gradle attempt could not find Java. Subsequent offline builds used the JDK 17 and SDK
from `~/Claude/tools/`, a writable Gradle home inside this worktree, and the existing dependency cache
in read-only mode. The local log files are under `logs/check-t4-local/`. Nothing was downloaded.

| New JVM coverage | Test |
|---|---|
| fixed text without file access; accents and wraparound | `fixedNeverReadsTheFiles`, `oneFileFollowsOrderAndWrapsWithFrenchAccents` |
| several files in one ordered list; empty lines, CRLF, UTF-8 BOM | `severalFilesMakeOneListInConfiguredOrder`, `emptyLinesWhitespaceCrLfAndUtf8BomAreIgnored` |
| absent, empty, malformed UTF-8, directory, unsafe name, wrong extension; one bad file beside a good one | `missingFileFallsBackAndReportsIt`, `emptyListAndBlankFilesFallBack`, `malformedUtf8RejectsTheWholeFileAndFallsBack`, `unsafeNameAndDirectoryAndWrongExtensionAreSkipped`, `badFileDoesNotHideTheOtherFiles` |
| shuffle over multiple files, no immediate repeat across rounds (200 seeds × 160 phrases); duplicate lines | `shuffleUsesAllFilesWithoutImmediateRepetitionIncludingRoundBoundaries`, `duplicateLinesCannotRepeatImmediatelyWhenAnotherPhraseExists`, `identicalLinesAreAStableSource` |
| no file reread while phrases rotate | `loadedSourceNeverReadsTheFileAgain` |
| all 9 anchors, offsets relative to full output, zero margins, offsets clamped inside safety margins | `allNineAnchorsUseTheSafeRectangle`, `offsetsArePercentagesOfTheFullOutput`, `zeroMarginsPermitTheEdges`, `outwardOffsetsNeverBreachTheSafeMargins` |
| oversized text clipped without font downscaling; image aspect ratio/scale, invalid dimensions, CRT dimensions | `oversizedContentIsClippedToTheSafeAreaWithoutScalingText`, `imageFitsAspectRatioThenScalesInsideSafeArea`, `emptyOrInvalidImageHasNoSize`, `geometryUsesTheOutputResolutionIncludingCrt` |

### Box checks to run in the chat with Mac/ADB access — NOT RUN in this job

```
scripts/build.sh app
./gradlew test
scripts/check-t4.sh
# Optional override of local media/videos/test-1080p30.mp4, then media/videos/loop.mp4:
T4_VIDEO=/absolute/path/to/existing.mp4 scripts/check-t4.sh
# Selected cases also prepare, save and restore their own complete session:
scripts/check-t4.sh native fps latency hardware
```

The script installs the built APK with `adb install -r -g`. It never changes HOME, reboots, uninstalls,
or accesses Resolume. Every `adb shell` receives `</dev/null`. It saves settings, backup/temp files,
and any pre-existing files under its private fixture names **before** changing box files. An EXIT trap
restores them and returns the player to the foreground, including on failure. Files created only by
this test move into `/sdcard/MediaPlayer/_to_delete/check-t4-<run>/`; nothing is permanently deleted.
The final restore check records the response of `adb connect 192.168.1.50:5555` and the focused activity.
If restore fails, the originals remain under the run's `backup/` directory for recovery.

Logs and measured PASS/FAIL lines: `logs/check-t4/run-<timestamp>-<pid>/report.txt`. Native PNG captures
and the **unscaled** text crop: `hwtest/captures/t4/` (14 images for the full run; no JPEG downsampling).
The temporary alpha PNG is a deterministic 4096×2304 test pattern with opaque, half-alpha and clear
bands; it exercises downsampling to at most 1920×1080. No external assets, fonts or video are downloaded.

| Case | Evidence and pass condition |
|---|---|
| `native` | 1920×1080 hardware Android canvas while `pixel-tunnel.frag` stays at 320×180; native text size in pixels; French accent phrase logged; full PNG and crop at 100% |
| `fps` | deux périodes complètes de 5 s sans surimpression, puis avec texte coupé chaque seconde et PNG : ≥59,5 i/s, moyenne 16,0–17,2 ms et ≤1 % de pertes dans chaque période ; au plus une perte supplémentaire sur 300 créneaux attendus par rapport à la période correspondante sans surimpression (raison et calcul en T5b) ; aucun redémarrage/recompilation du fond ; au moins 8 phrases dessinées en 12 s |
| `phrases` | two UTF-8 files, blank line ignored, the four phrases appear in the exact merged order; cuts only |
| `image` | PNG source larger than output, retained bitmap no larger than output; three screenshot samples match opaque/half/clear bands over solid #204060 (max channel error 3); exactly one decode across scale, opacity and anchor changes; video capture and HWC dump with the same PNG |
| `anchors` | nine native captures; logged text and image bounds match each anchor and fit the 5% horizontal / 10% vertical margins; long sentence occupies multiple lines at the requested native font size |
| `latency` | three size changes; box monotonic clock from broadcast request to text draw **and** actual SurfaceFlinger window presentation, both <100 ms; missing presentation timestamps fail the check |
| `missing` | absent list, font and image: fixed accented text, default font, no image, no fatal error; errors in logcat and persistent `logs/overlay.log` |
| `idle` | the actual text `onDraw` counter is unchanged over 6 s while the background keeps running |
| `hardware` | SurfaceFlinger HWC rows for both the player window and SurfaceView must say `Device` (on shader and, in `image`, on video); `Client`/`GLES`, missing rows or an unknown format fail |

Do not report T4 hardware validation complete from the automatic RESULT alone. Review the native crop
at **100%**: sharp edges without enlargement blur, correct accents, and preserved background during
cuts. Inspect alpha on both shader and video, and all nine anchor captures. The T0 capture was viewed
in this job; it does not validate the new T4 implementation. After reviewing the new captures, record
only observed successes in `<run-directory>/visual-review.json`:

```json
{
  "sharp-native-text": true,
  "french-accents": true,
  "alpha-on-shader": true,
  "alpha-on-video": true,
  "nine-anchors-and-margins": true
}
```

```
python3 scripts/check-t4-metrics.py review logs/check-t4/run-<id>/visual-review.json
```

An absent/false review item fails. `native` verifies the actual output is 1080p rather than assuming it;
it must fail on a different output mode. `latency` distinguishes drawing from presentation; it must fail
if this SurfaceFlinger version does not expose valid window timestamps. Preserve the dump to adjust
the parser after inspecting the real format; do not replace that check with a log-only success.

Run the existing T1 and T2 regressions with the T4 APK in the same controlled test session, then put
the original settings/media back and leave the player visible. These scripts have their own existing
fixture cleanup behaviour: save original settings, `videos/loop.mp4`, `shaders/broken-test.frag`,
`logs/crash.log` and `logs/shaders.log` before running them if those files matter on this box.
Redirecting stdin also covers their older shell calls:

```
scripts/check-t1.sh </dev/null
scripts/check-t2.sh start playlist broken debug fps soak-start </dev/null
# Later (at least 10 min after soak-start), to keep each invocation below 10 min:
scripts/check-t2.sh soak-end restore </dev/null
```

T4 fps, sharpness, video alpha, <100 ms presentation, HWC composition, T1/T2 regressions and final box
connectivity remain **unmeasured here**. Report the exact box errors back to the code agent if needed.

### Debug actions (debuggable APK only; no HTTP server or menu in T4)

```
# Each command below is preceded by:
# adb shell am broadcast -a com.pocaille.mediaplayer.DEBUG -p com.pocaille.mediaplayer ... </dev/null
--es text 'Été à Montréal' --es textFont builtin:mono --ef textSize 6
--es textFiles phrases.txt,second.txt --ei textInterval 8 --ez textShuffle true
--es textSource fixed --ez textEnabled true --es textColor '#FFFFFF' --ez textOutline true
--es textAnchor bottom-center --ef textX 0 --ef textY -5 --ef textOpacity 0.8
--es image logo.png --ef imageScale 30 --ef imageOpacity 0.7 --es imageAnchor top-right
--ef imageX 0 --ef imageY 0 --ez imageEnabled true
--ef safeX 5 --ef safeY 5
--es cmd overlay-status     # actual text onDraw count, output size, image loaded
--es videoFile loop.mp4 --es mode video
```

`text` selects/enables fixed text; `textFiles` selects/enables a merged list. Explicit `textEnabled` or
`imageEnabled` wins if supplied in the same broadcast. Every setting goes through `SettingsStore`,
is validated/saved, and updates the overlay without restarting the activity or background.
List/font/image loading uses the I/O executor; stale asynchronous results are ignored. Missing or
unreadable lists fall back to fixed text (a good file is still used when a different file is missing).
The image is fit into the safe rectangle then scaled by `image.scalePct`; offsets are percentages
of full output dimensions and are clamped so the complete block remains within the safety margins.
Text taller than the safe rectangle is clipped; its native font size is preserved.

No font was downloaded or bundled: `builtin:pixel` = Android bold `monospace`, `builtin:mono` =
`monospace`, `builtin:bold` / `builtin:grasse` = `sans-serif-black`. The pixel alias is a system fallback,
not a bitmap pixel font. See `app/src/main/assets/fonts/LICENSES.md`. A plain `.ttf`/`.otf` name reads
`/sdcard/MediaPlayer/fonts/`; a `.png` name reads `images/`, lists read `texts/`.

## T3 — Adaptive resolution, perf.json, bench (2026-11-10, job `20261110-0505-mediaplayer-t3-adaptive`, Opus 5.5)

### Build and JVM unit tests (Mac, no GPU work)

```
scripts/build.sh app        # APK 0.4-t3
scripts/build.sh test       # = ./gradlew :app:testDebugUnitTest
```
Result: **BUILD SUCCESSFUL**, **83 tests, 0 failure** (64 of T1–T2 + 19 new).

| Required case | Test |
|---|---|
| step down after 2 late windows (> 5 %), one late window alone does nothing | `AdaptiveResolutionTest.twoLateWindowsInARowGoOneStepDown`, `oneLateWindowAloneDoesNothing` |
| descent step by step, then 30 fps at the floor, class heavy, nothing more when still late | `descentGoesStepByStepThenTo30FpsAtTheFloorAndIsHeavy` |
| climb back after 20 s stable (320x180 → 960x540) | `lightShaderStartedLowClimbsBackToTheTop` |
| failed trial: back down, wait doubled 20, 40, 80, 160, 320, 640 s | `failedTrialGoesBackAndDoublesTheWait`, `leavingALevelSoonAfterReachingItDoublesTheWait` |
| bounds: sheet `maxStep`, `render.maxStep`, `render.minStep`, remembered level outside them | `boundsOfTheSheetAndOfTheSettingsAreKept`, `disabledNeverChanges` |
| no oscillation on noisy intervals (20 seeds × 30 min, borderline shader; jittery light shader 10 min: 0 change) | `noOscillationOnNoisyIntervals`, `stableLightShaderWithJitterNeverMoves` |
| fade frames ignored, 30 fps threshold | `fadeFramesAreIgnoredAndHalfRateUsesItsOwnThreshold`, `RenderMathTest.frameStatsCountsMissedFrames` |
| `perf.json` absent / truncated / shader modified / bad entries / not an object | `PerfCacheTest.absentFileStartsEmpty`, `truncatedFileStartsEmptyThenIsRewrittenWhole`, `modifiedShaderIsMeasuredAgain`, `badEntriesAreSkippedOneByOne`, `notAnObjectOrEmptyFileStartsEmpty` |
| signature from the content, never the date; atomic write; at most one write per minute | `signatureDependsOnTheContentOnlyNotOnTheDate`, `roundTripKeepsLevelClassAndWait`, `writesAtMostOncePerMinute` |

### On the box, over ADB Wi-Fi (192.168.1.50:5555)

```
scripts/build.sh app && scripts/check-t3.sh     # all cases, ~10 min (5 min playlist)
scripts/check-t3.sh start heavy restore         # selected cases
scripts/bench.sh                                # every shader of the library -> bench/report.md (~35 s)
scripts/bench.sh plasma.frag eb-giygas.frag     # selected shaders
```
`check-t3.sh` saves the box settings and `perf.json`, removes `perf.json` (every shader starts unknown), pushes
`test-shaders/test-heavy.frag` (never in the APK, never in a playlist by default) and removes it before the bench; it keeps
the `perf.json` written during the run (the real memory of the box). Logs: `logs/check-t3/` (git-ignored: logcat per case,
`report.txt`, `steps.txt`, `perf.json`). Captures: `hwtest/captures/t3/`.

Result (2026-11-10 05:33–05:42): **29 passed, 0 failed** (a first run: 24 passed, 2 failed, both script faults: settings left on
`test-heavy` by a manual try, and an empty bash 3.2 array in `bench.sh`; fixed, whole run again).

| Case | What is done | Result | Capture |
|---|---|---|---|
| heavy | `test-heavy.frag`, unknown, fade 600 ms, 60 s | starts **960x540** (top); 960 → 640 after 2 windows (63 % of vsyncs missed), 640 → 480 (16.7 %); trial 480 → 640 at 20 s fails in 3 s, next try in 40 s; settles at **480x270, 60.0 fps** (mean 16.67 ms, 0 missed) | `1-heavy-480.jpeg` |
| light | `plasma.frag` forced at 320x180 (`--es level`) | climbs alone 320 → 480 → 640 → 960, one trial every 20 s, no failed trial; 960x540 at 60.0 fps, max 17.1 ms | — |
| relaunch | `perf.json` saved (≤ 60 s), app force-stopped and started | `perf.json`: plasma 960x540 light, test-heavy 480x270 heavy (wait 40 s); plasma starts at **960x540 (remembered, light)**, test-heavy at **480x270 (remembered, heavy)**, no step change in the first 12 s | — |
| halfrate | `render.minStep` = 640x360, test-heavy | late on that floor: **640x360 @30 fps**, class heavy; 30 fps stable: mean **33.33 ms**, max 37.3 ms, 0 missed; no surface rebuilt | `2-halfrate.jpeg` |
| stats | `debug.showStats` on, then off | corner view: `60.0 fps  480x270  missed 26 (9.8%)  heavy` (missed = total since the shader appeared) | `2-debug-stats.jpeg` |
| playlist | 8 shaders (heavy, light, EarthBound, pixel art), 30 s, fade 600 ms, 5 min | 10 shader changes, **0 step change**: test-heavy and plasma start at their remembered step, the others at their sheet cap; no oscillation, no fatal error | `3-playlist-end.jpeg` |
| bench | `scripts/bench.sh` | `bench/report.md`: **17 shaders** of the library × 4 steps in 32.5 s | — |
| restore | settings put back, app relaunched | player in front, launcher unchanged, no test shader left | — |

Journal of the step changes (`logs/check-t3/steps.txt`):
```
heavy:    05:33:15 960x540 -> 640x360 (2 late windows, 63.0% missed), class medium
heavy:    05:33:18 640x360 -> 480x270 (2 late windows, 16.7% missed), class heavy
heavy:    05:33:39 480x270 -> 640x360 (20 s stable, trial)
heavy:    05:33:42 640x360 -> 480x270 (trial failed, next try in 40 s), class heavy
light:    05:34:32 320x180 -> 480x270 / 05:34:53 -> 640x360 / 05:35:14 -> 960x540 (20 s stable, trial)
halfrate: 05:36:35 640x360 -> 640x360@30 (2 late windows, 16.7% missed), class heavy
playlist: (none in 5 min)
```

Cost of a step change on path A (surface recreated), gap between the last frame at the old size and the first at the new:

| Change | Frames lost | Gap |
|---|---|---|
| going up (480 → 640) | 2 | 47–51 ms |
| going down from a slow step (640 → 480, 21.8 ms per frame) | 3 | 63 ms |
| going down from a very slow step (960 → 640, 45 ms per frame) | 6 | 122–124 ms |

More than 3 frames: **every step change is done in a short dip through black** (fade out 150 ms, resize, first frame at the
new size + 50 ms, fade in 150 ms). The 60 → 30 fps change keeps the surface and is done at once. Not deferred to the next
playlist transition: the dip works in every mode and a late shader must not wait for it.

Bench (`bench/report.md`, offscreen, 30 frames per step between two `glFinish`, median GPU ms): light 1 (noise-clouds),
medium 10, heavy 6 (castle-night 13.0 ms at 320x180, eb-giygas 8.7 ms at 320x180 but 32 ms at 640x360). Budget 12 ms
(PLAN.md 5.4): `default`, `plasma`, `soft-rings` (12.7–15.5 ms at 960x540) are "medium" in the bench, yet hold 60.0 fps at
960x540 on screen (T2, and plasma above): the bench keeps a margin, the adaptive resolution measures the real frames.

T1 and T2 checks again with the T3 APK: `scripts/check-t1.sh` **21 passed, 1 failed** (`video`: `adb: device offline` while
pushing the test clip), then `check-t1.sh video restore` **7 passed, 0 failed**; `scripts/check-t2.sh` **31 passed, 1 failed**
(`playlist` transition 2: `adb: device offline` while pulling the "after" capture), then `check-t2.sh playlist restore`
**8 passed, 0 failed**. T2 fps case with the new missed-frame count: the 6 built-in shaders at 16.66–16.78 ms, 0 to 2 missed
vsyncs out of 300; 10 min soak: same process, 54 changes, PSS 58.4 → 61.2 MB. Box settings put back as found
(`mode7-drive.frag`), player in front, launcher unchanged, `adb connect 192.168.1.50:5555` answers.

### Debug actions added in T3 (debuggable APK only, until the HTTP server of T5)

```
B="adb shell am broadcast -a com.pocaille.mediaplayer.DEBUG -p com.pocaille.mediaplayer"
$B --ez stats true                 # debug.showStats: fps, step, missed frames, class in the top-left corner
$B --es minstep 480x270            # render.minStep      (--ez adaptive false: render.adaptive)
$B --es level 320x180              # the shown shader starts again at that level (also 320x180@30)
$B --es cmd bench                  # offscreen bench of the library -> /sdcard/MediaPlayer/logs/bench.json + bench.md
$B --es cmd bench --es shaders plasma.frag,eb-giygas.frag
```

### Pitfalls found in T3

- **Missed frames are not "intervals over 25 ms"**: with Android's buffer queue, a shader of 20 ms per frame gives regular
  20 ms intervals (49.5 fps) and never one over 25 ms. Missed = vsyncs without a new frame = round(window time / 16.67 ms)
  − frames drawn; percentage over the vsyncs expected.
- **`eglSwapInterval(2)` does nothing on Android** (the window clamps it to 1): 30 fps = render on demand, one vsync out of two
  (Choreographer).
- **Path A step change costs 2 to 6 frames** (surface recreated, see table): done in a short black dip.
- **A shader capped by its sheet is never adapted above its cap**: the EarthBound and pixel looks (maxStep 320x180) stay at
  320x180 whatever their cost there; `bench/report.md` says if 320x180 needs 30 fps (castle-night: 13 ms, holds 60 fps on screen).
- **bash 3.2 (macOS) and `set -u`**: `"${EMPTY[@]}"` is an error; use `${EMPTY[@]+"${EMPTY[@]}"}`.
- A setting left by a manual try (`background.shader.file`) is shown at launch: a check that wants a shader "unknown"
  must push it only after the launch.

## T2 — Shader background engine (2026-11-10, job `20261110-0125-mediaplayer-t2-shader-engine`, Opus 5.5)

### Build and JVM unit tests (Mac, no GPU work)

```
scripts/build.sh app        # APK 0.3-t2
scripts/build.sh test       # = ./gradlew :app:testDebugUnitTest
```
Result: **BUILD SUCCESSFUL**, **64 tests, 0 failure** (39 of T1 + 25 new).

| Required case | Test |
|---|---|
| playlist in order, wraps, previous | `PlaylistTest.orderIsFollowedAndWraps`, `previousGoesBackInOrder` |
| shuffle without immediate repetition (200 seeds, every item once per round) | `PlaylistTest.shuffleNeverRepeatsImmediatelyAndPlaysEveryItemPerRound`, `shuffleIsNotTheListOrder`, `shufflePreviousWalksTheHistory` |
| failed shader skipped after one try (order and shuffle), all failed = null, reload = one more try | `PlaylistTest.failedItemIsSkippedAfterOneTry`, `shuffleSkipsFailedItemAndStillNoRepeat`, `allFailedGivesNull` |
| fiche `.json` absent / truncated / wrong fields / clamped / unknown fields | `ShaderLibraryTest.absentSheetGivesDefaults`, `truncatedSheetGivesDefaultsAndOneProblem`, `wrongFieldsFallBackOneByOne`, `fullSheetIsRead` |
| library: built-in + box, sorted, a box file hides the built-in one; missing file; error kept and journaled once | `ShaderLibraryTest.scanListsBuiltinAndBoxSortedAndBoxWins`, `builtinSheetIsUsed`, `missingFileHasNoSource`, `compileErrorIsKeptAndJournaledOnce` |
| `iPhase` / `iTime`: 0 to 1 over the loop, phase 1 = 0, no drift after a week, bad loop length | `RenderMathTest.phaseGoesFromZeroToOneOverTheLoop`, `phaseStaysBelowOneAndPreciseAfterDays`, `badInputsFallBackSafely` |
| shader contract header, error lines renumbered to the user file, test pattern fp16 rules | `RenderMathTest.wrapAddsTheContractOnlyToMainImageShaders`, `errorLinesAreThoseOfTheUserFile`, `fallbackPatternFollowsTheFp16Rules` |
| fp16 rules of the 3 new built-in shaders | `StorageTest.builtinShadersFollowTheFp16Rules` (reads `shaders/*.frag`) |

### On the box, over ADB Wi-Fi (192.168.1.50:5555)

```
scripts/build.sh app && scripts/check-t2.sh                     # all cases, ~17 min (10 min soak)
scripts/check-t2.sh start playlist broken debug fps soak-start  # ~6 min, then later:
scripts/check-t2.sh soak-end restore                            # waits until 10 min after soak-start
```
Installs with `adb install -r -g`; never changes the launcher, never reboots, never uninstalls; every `adb shell`
reads `</dev/null`. Logs: `logs/check-t2/` (git-ignored: logcat per case, `report.txt`, `fps.txt`, `shaders.log`).
Captures (960 px JPEG): `hwtest/captures/t2/`. The transition captures are raw screencaps taken by the box itself
(see pitfalls).

Result (2026-11-10 01:58–02:11): **32 passed, 0 failed** (`start … soak-start` 23 passed, then `soak-end restore` 9 passed).

| Case | What is done | Result | Capture |
|---|---|---|---|
| playlist | default, plasma, noise-clouds, soft-rings, 10 s, fade 1500 ms, in order | 2 timer transitions, mean luma before / in the black / after: 79 / 9 / 158 and 159 / 10 / 119; 13.1 s between two changes (10 s + 2 fades + compile) | `1-playlist-t1-*.jpeg`, `1-playlist-t2-*.jpeg` |
| broken | `broken-test.frag` (undeclared variable) pushed to `shaders/`, then asked as the shader | test pattern (colour bars + moving bar), `logs/shaders.log`: `broken-test.frag: 0:3: L0002: Undeclared variable 'undeclaredThing'` (line of the user file) | `2-broken-pattern.jpeg` |
| broken in a playlist | plasma, broken-test, soft-rings at 5 s | built once, `skipped (does not compile)`, next item taken in the black, never shown, plasma comes back | `2-broken-playlist-goes-on.jpeg` |
| debug | `am broadcast … --es file soft-rings.frag` (fade 0); then `cmd next / previous / reload / status` | **61 ms** from the broadcast to the first frames on screen (log clock of the box); every command acted | `3-debug-file-after-1s.jpeg` |
| fps | each built-in shader at its step, fade 0, second 5 s window | all **60.0 fps**, mean 16.66–16.67 ms, max ≤ 19.7 ms, 0 missed frame (> 25 ms) | `4-*.jpeg` |
| soak | the 6 built-in shaders shuffled at 10 s, fade 600 ms, 10 min | 601 s, 54 changes, same process (pid 14137), no fatal error, app PSS 61 901 → 58 061 kB; 31 836 frames, 126 missed (0.4 %, all around the fades); shader ready 66 ms on average after the black, 117 ms at most. A first soak gave 62 679 → 61 782 kB, 163 missed (0.5 %) | `5-soak-end.jpeg` |
| restore | settings of the box put back, app relaunched | player in front, launcher unchanged, no test shader left | — |

Frame rate per built-in shader (interval between frames, 300 frames):

| Shader | Step | Mean | Max | Missed |
|---|---|---|---|---|
| crt-noise.frag | 960x540 | 16.67 ms | 19.5 ms | 0 |
| default.frag | 960x540 | 16.67 ms | 19.3 ms | 0 |
| noise-clouds.frag (`iNoise`, 2 reads) | 960x540 | 16.67 ms | 19.7 ms | 0 |
| pixel-tunnel.frag (`nearest`, maxStep 320x180) | 320x180 | 16.66 ms | 19.3 ms | 0 |
| plasma.frag | 960x540 | 16.66 ms | 19.4 ms | 0 |
| soft-rings.frag | 960x540 | 16.67 ms | 19.3 ms | 0 |

T1 checks again with the T2 APK: `scripts/check-t1.sh` **22 passed** (one first `truncated, no backup` failure was
`adb: device offline` during a capture, the case passed when run again: 10 passed, 0 failed with `restore`).
Video background (mode `video`, T1) still plays, now through the controller and the fade.

### Debug actions (debuggable APK only, until the HTTP server of T5)

```
B="adb shell am broadcast -a com.pocaille.mediaplayer.DEBUG -p com.pocaille.mediaplayer"
$B --es file plasma.frag                                   # mode shader with that file
$B --es playlist a.frag,b.frag,c.frag --ei interval 10     # mode playlist (also: --ez shuffle true, --ei fade 600)
$B --es mode video                                         # shader | video | playlist
$B --es step 640x360                                       # render.maxStep
$B --es cmd next        # previous | reload (re-reads the files, failed items get one more try) | status (logs the library)
```
Settings extras go through `SettingsStore` (validated, saved 500 ms later, applied at once without restarting the
activity). The shader journal is `/sdcard/MediaPlayer/logs/shaders.log` (one entry per new error).

### Pitfalls found in T2

- **A screencap pulled over Wi-Fi takes ~4 s, a PNG encoded on the box ~2 s**: longer than the black of a fade.
  The transition captures use raw `screencap` on the box (< 0.5 s, 16-byte header, RGBA 1920x1080), started by a
  shell loop on the box that waits for the k-th `transition to … (timer)` in its own logcat; converted with ffmpeg.
- **`logcat -T 1 -m 1 -e …` matches the line already in the buffer** (the last line printed by `-T 1` counts):
  count the matches of `logcat -d` instead.
- **The fade costs frames**: the FadeView (window layer with alpha over the GL surface) drops 2 to 3 frames per
  transition (600 ms fades; 0.4–0.5 % of the frames over the 10 min soak), none between transitions. The compile itself
  is one long frame (43–117 ms). T3 must not count the frames of a fade in its windows.
- **`adb: device offline` for a few seconds** happened once during a capture: the next `am start` only reached the
  running activity. Re-run the case.
- Path A keeps the filter of the hardware scaler: `filter: nearest` is read and logged but has no effect yet
  (screencap recomposes in software and cannot show the HDMI filter; look at the TV).

## T1 — Foundations (2026-11-10, job `20261110-0030-mediaplayer-t1-foundations`, Opus 5.5)

### Build (Mac, no GPU work)

```
scripts/build.sh app        # APK: app/build/outputs/apk/debug/app-debug.apk (~4.7 MB)
scripts/build.sh            # app + hwtest
```
Tools: `~/Claude/tools/` (JDK 17, SDK 34, Gradle wrapper), found by `build.sh` (see HWTEST.md).
Result: **BUILD SUCCESSFUL** for app and hwtest.

### JVM unit tests

```
scripts/build.sh test       # = ./gradlew :app:testDebugUnitTest ; report: app/build/reports/tests/
```
Result: **39 tests, 0 failure** (SettingsJsonTest 11, SettingsStoreTest 11, CrashGuardTest 10, StorageTest 7).

| Required case | Test |
|---|---|
| file missing | `SettingsStoreTest.missingFileGivesDefaultsAndWritesThem` |
| file empty | `SettingsStoreTest.emptyFileGivesDefaultsAndIsLeftAlone`, `SettingsJsonTest.brokenTextIsRejected` |
| truncated JSON | `SettingsJsonTest.brokenTextIsRejected`, `SettingsStoreTest.truncatedFileFallsBackToBackup`, `truncatedFileAndBackupGiveDefaults` |
| wrong types | `SettingsJsonTest.wrongTypesFallBackFieldByField`, `SettingsStoreTest.badFieldsDoNotRejectTheFile` |
| out of bounds | `SettingsJsonTest.outOfBoundsAreClamped`, `normalizeClampsProgrammaticChanges` |
| unknown fields | `SettingsJsonTest.unknownFieldsAreIgnored` |
| fallback on `settings.bak` | `SettingsStoreTest.truncatedFileFallsBackToBackup`, `interruptedWriteWithoutSettingsJsonUsesBackup`, `backupIsTheLastValidFile` |
| interrupted atomic write (temp file left) | `SettingsStoreTest.interruptedWriteLeavesTmpAndIsHarmless`, `interruptedWriteWithoutSettingsJsonUsesBackup` |
| full round trip of the 8.3 schema | `SettingsJsonTest.schema83RoundTripsWithoutLoss` (the PLAN.md 8.3 example verbatim), `defaultsRoundTrip` |
| 500 ms delayed, coalesced save | `SettingsStoreTest.saveIsDelayedAndCoalesced` |
| listeners get old + new | `SettingsStoreTest.listenersGetOldAndNewClampedState` |
| 3 early crashes = safe mode, uptime not date | `CrashGuardTest` (fake uptime, wall clock set to 2018) |
| missing shader = built-in default; fp16 rules of built-in shaders | `StorageTest` (`builtinShadersFollowTheFp16Rules` reads `shaders/*.frag`) |

### On the box, over ADB Wi-Fi (192.168.1.50:5555)

```
scripts/build.sh app && scripts/check-t1.sh            # all cases (~3 min)
scripts/check-t1.sh crash restore                      # selected cases
```
The script installs with `adb install -r -g`, never changes the launcher, never reboots, never uninstalls.
Logs: `logs/check-t1/` (git-ignored: logcat per case, `crash.log`). Captures (960 px JPEG): `hwtest/captures/t1/`.

Result (2026-11-10 00:49–00:53): **22 passed, 0 failed** (then `crash restore` again: 9 passed, 0 failed).

| Case | What is done | Result | Capture |
|---|---|---|---|
| nosettings | `settings.json` / `.bak` removed, app started | `settings: DEFAULTS`, `show shader default.frag (BUILTIN) at 960x540`, `settings.json` written with the defaults, MainActivity in front (no permission dialog) | `1-nosettings.jpeg` |
| truncated | `settings.json` cut to 150 bytes, a valid `settings.bak` asking for `plasma.frag` | `settings.json rejected`, `settings: FROM_BACKUP`, plasma shown. Without `settings.bak`: defaults, default shader | `2-truncated.jpeg` |
| handedit | `"default.frag"` replaced by `"crt-noise.frag"` in the file by hand | read at the next launch (`settings: OK`), crt-noise shown (real noise: the fp16 hash works) | `3-handedit.jpeg` |
| video | `background.mode` = `video`, `videos/loop.mp4` (1080p30 test clip) | ExoPlayer plays it; file removed → default shader | `5-video.jpeg` |
| crash | settings ask for crt-noise; 3 × `am start … --ez debug_crash true` | `crash.log`: early crash 1/3, 2/3, 3/3 "next launch in SAFE MODE", then "SAFE MODE launch"; app restarted by AlarmManager, `safeMode=true`, default shader (crt-noise ignored), no crash dialog | `4-safemode.jpeg` |
| restore | settings removed, `debug_clear_crashes`, relaunch | normal mode, default shader in front; launcher still `org.cosinus.launchertv`; storage permissions granted; `com.pocaille.mediaplayer.hwtest` still installed | — |

`scripts/deploy.sh --no-build` (install + launch) also checked; `--reboot` without `--home` is refused.
End state of the box: player on screen (default shader), launcher unchanged, `adb connect 192.168.1.50:5555` answers.

### Debug actions (debuggable APK only)

```
adb shell am start -n com.pocaille.mediaplayer/.MainActivity --ez debug_crash true           # one crash
adb shell am start -n com.pocaille.mediaplayer/.MainActivity --ez debug_clear_crashes true   # normal mode at the next launch
scripts/logs.sh          # live logcat (tags MediaPlayer.*)
scripts/logs.sh crash    # /sdcard/MediaPlayer/logs/crash.log
```

### Pitfalls found in T1

- **Installing an app with the HOME category can drop the launcher chosen by the user** (Android asks again at the next Home press). The HOME role is in a disabled `activity-alias` (`.Home`); `scripts/deploy.sh --home` (T16 only) enables it.
- **`AlarmManager.set()` is inexact** (API 19+): the restart after a crash never came within 6 s. `setExact()` fires at ~1.6 s; right after an `am force-stop` Android may still defer it to ~5 s. The check script waits 9 s.
- **`adb install` hung once for 5 min** (streamed install, box still answering `adb shell`): killed, the retry passed at once. If it hangs, stop it and run `scripts/deploy.sh --no-build` again.
- **`debug_clear_crashes` acts on the next launch**: the mode of the current launch is already decided.
- **Restart from a crash**: the process kills itself after the journal (no "has stopped" dialog, which nobody could close in kiosk mode).
