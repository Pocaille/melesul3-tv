# MediaPlayer HK1 Max — Plan v2

Plan du 2026-11-09, écrit par Fable 5.2 (planificateur). Construction : Opus 5.5. GLSL : Gemini Argon, relu par Opus. Tâches simples : Sonnet 5.5.
Tout ce qui touche au matériel et n'a pas été mesuré sur la box porte la mention **(à vérifier)**.

## 1. Décisions prises avec Jérôme

| Sujet | Décision |
|---|---|
| Priorité | HDMI 1080p d'abord. CRT (AV) validé à une étape tardive (T14). |
| ADB | Wi-Fi seulement : `192.168.1.50:5555`. L'USB ne montre rien sur le Mac (testé). |
| Texte | Coupe franche entre les phrases, aucune animation. Qualité du texte jamais réduite. |
| Playlist de shaders | Fondu par le noir (un seul shader tourne à la fois). |
| Réglages | Appliqués tout de suite, sauvegardés seuls, pas de bouton Apply. |
| Panneau web | Protégé par le code 0000 (le même que le menu), demandé une fois par appareil. |
| Vidéo | 1080p H.264 avec son. Les autres formats sont signalés à l'envoi. |
| Shader trop lourd | Sous la résolution plancher, la box se cale sur 30 i/s stables et marque le shader `heavy`. |
| Banque de shaders | Priorité au lowpoly et au pixel 8/16 bits, EarthBound inclus. Sélection par oui/non sur la page « MediaPlayer HK1 — Candidats shaders ». `fx-polar-wrap` retiré. |
| Originaux | Aucun en plus : le tunnel et les copper bars viennent de `rp-demo`. |
| Réactivité | Passe avant le nombre de fonctions. Menu natif sans animation. |
| Presets | Aucun preset ni paramètre à régler sur la box : chaque variante est un look à part dans la liste (réponse du 2026-11-09). |
| Texte, édition | Le texte se tape au panneau web (téléphone ou ordi). Le menu télécommande choisit seulement entre texte fixe et listes déjà enregistrées. |
| Wi-Fi sur place | Point d'accès du téléphone, enregistré d'avance dans la box, connexion automatique sans retaper le mot de passe. |
| Profils de show | Non. |
| Autonomie | Opus pilote la box seul par ADB Wi-Fi (installer, capturer, mesurer). Décidé par Fable, à contredire si besoin. |

## 2. Ce qui est réaliste

- **Sortie 4K : non pour l'instant.** La box n'annonce qu'un mode, 1920x1080 à 60 i/s (`device-info.txt`). Avec une télé 4K branchée, d'autres modes peuvent apparaître (à vérifier). Le plan vise 1080p60.
- **Shaders en 1080p natif à 60 i/s : non.** Le Mali-450 MP2 est un GPU de 2012. Le calcul se fait en basse résolution, puis l'image est agrandie.
- **Échelle de résolutions** (toutes des divisions entières de 1080p, donc pixels nets si on agrandit sans filtre) : 960x540 (x2), 640x360 (x3), 480x270 (x4), 320x180 (x6).
- **Attente par famille** (estimations, à vérifier au test T0) :
  - 2D simple (EarthBound, Mode 7, copper bars, tunnel) : 60 i/s entre 640x360 et 960x540.
  - Géométrie (étoiles, Mystify, Lissajous dessinés en vrais points et lignes) : 60 i/s, coût presque nul.
  - Lowpoly 3D calculé par pixel (crypt-hall, doom64…) : 30 i/s en 320x180 ou 480x270 au mieux. Le rendu pixelisé colle au style PS1/N64.
- **Texte et PNG** : dessinés par Android à la pleine résolution de sortie, dans une couche séparée. Leur netteté ne dépend pas de la résolution du shader.

## 3. Ce que le code v1 a de fragile (lu le 2026-11-09)

1. `setFixedSize` baisse la résolution de toute la surface : un texte dessiné dedans serait flou. Remplacé par des couches.
2. `crt-noise.frag` utilise `fract(sin(x) * 43758.5453)`. En `mediump` réel (16 bits), ce calcul déborde et donne des bandes au lieu de bruit (à vérifier sur la box, quasi certain). Règle de portage : pas de grande constante.
3. `onResume` arrête et relance tout (lecteur, GL) : lent, et rejoué à chaque retour des réglages Wi-Fi.
4. `requestPermissions` affiche une boîte de dialogue impossible à valider en mode kiosque sans télécommande adaptée. La permission doit venir de `adb install -g` seulement.
5. `findRoot` donne priorité à une clé USB. Retiré : mémoire interne seulement.
6. Résolution par défaut 720x576 (4:3) alors que le HDMI est en 16:9.
7. Aucun garde-fou si l'app plante en boucle alors qu'elle est le lanceur HOME.

On garde : le projet Gradle, le manifeste HOME, ExoPlayer, le format Shadertoy (`mainImage`), la mire de secours, les scripts.

## 4. Architecture

### 4.1 Les couches à l'écran

```
FrameLayout (plein écran, noir)
 ├─ 0  BackgroundHost   un seul enfant actif : ShaderSurface (GL) ou VideoSurface (ExoPlayer)
 ├─ 1  FadeView         rectangle noir, alpha animé : fondu par le noir, fond ↔ fond
 ├─ 2  OverlayLayer     ImageView (PNG) + TextOverlayView, résolution native, marges de sécurité
 └─ 3  MenuLayer        menu télécommande, invisible sauf après 0000
```

Android (SurfaceFlinger) compose les couches. Le fond peut baisser en résolution sans toucher aux couches 2 et 3.

### 4.2 Fond shader : deux chemins, choisis par le test T0

- **Chemin A, scaler matériel** : la surface GL est créée en basse résolution, le matériel l'agrandit. Coût GPU minimal. Défauts : changer de résolution recrée la surface (petit accroc), et le filtre est imposé (flou bilinéaire probable, à vérifier).
- **Chemin B, FBO** : le shader dessine dans une texture basse résolution, puis un second passage très simple la recopie en 1080p. Changement de résolution instantané, filtre au choix (net pour le pixel art, doux pour le reste). Défaut : la recopie 1080p coûte du remplissage à chaque image (à vérifier).
- **Décision après T0 : chemin A.** La recopie 1080p seule coûte 5,4 à 7,7 ms (seuil : 4 ms), et l'agrandissement par le matériel ne coûte rien au GPU.
- Règle d'origine : B si la recopie 1080p seule tient sous 4 ms par image au test T0, sinon A. Le code de T2 isole ce choix derrière `RenderTarget`.

### 4.3 Résolution adaptative

- `FrameStats` mesure l'intervalle entre images sur des fenêtres de 60 images.
- Plus de 5 % d'images manquées sur 2 fenêtres de suite : descendre d'un cran.
- 20 s stables : essayer le cran au-dessus. Si l'essai échoue, revenir et doubler l'attente (20, 40, 80 s…) pour ne pas osciller.
- Le meilleur cran de chaque shader est mémorisé dans `perf.json` : au démarrage suivant, la box commence directement à la bonne résolution.
- Au plancher et toujours en retard : passage à 30 i/s (une image sur deux), étiquette `heavy`.
- Menu ouvert : le fond descend d'un cran pour laisser de la marge à l'interface.

### 4.4 Types de fond

| Type | Description |
|---|---|
| `frag` | Fragment shader `.frag` + fiche `.json` optionnelle (titre, durée de boucle, filtre, résolution max). Aucun preset : une variante = un fichier `.frag` de plus. Téléversable. |
| `scene` | Look dessiné en géométrie (points, lignes) par du code Kotlin intégré à l'app : starfield, mystify, lissajous. Non téléversable, mais quasi gratuit pour le GPU. |
| `video` | Fichier vidéo en boucle, ExoPlayer, décodage matériel, son réglable. |

Playlist : liste ordonnée ou aléatoire de fonds `frag` et `scene`, durée N secondes, fondu par le noir. Le shader suivant est compilé pendant que l'écran est noir, donc aucun gel visible.

### 4.5 Surimpression

- `TextOverlayView` : vue Android qui dessine une phrase avec `Paint` et une police (`.ttf`/`.otf` intégrée ou téléversée). Redessinée seulement quand la phrase ou un réglage change.
- Source : texte fixe, ou un ou plusieurs fichiers `.txt` cochés (une phrase par ligne ; plusieurs fichiers = phrases mélangées en une seule liste), ordre suivi ou aléatoire, intervalle en secondes, coupe franche.
- Taille en pourcentage de la hauteur d'écran : même proportion en HDMI et sur CRT.
- Position : grille de 9 ancres + décalage en pourcentage. Couleur, opacité, contour ou ombre optionnels pour la lisibilité.
- PNG : `ImageView`, image décodée une fois à la taille utile, position, échelle, opacité.
- Marges de sécurité : appliquées à la couche de surimpression seulement. Le fond déborde jusqu'aux bords, ce qui est voulu sur un CRT.

### 4.6 Réglages : une seule source de vérité

```
Menu télécommande ─┐
Panneau web (HTTP) ─┼─► SettingsStore.update { … } ─► Settings (objet immuable en mémoire)
                    │        │                              │
                    │        └─ sauvegarde différée 500 ms  └─ diff ─► seul le module concerné réagit
```

- Fichier `/sdcard/MediaPlayer/settings.json`, écrit de façon atomique (fichier temporaire puis renommage) + `settings.bak` (dernier fichier valide).
- Lecture : `settings.json`, sinon `settings.bak`, sinon valeurs par défaut. Chaque champ est validé et borné un par un : un champ faux n'invalide pas les autres.
- Un fichier manquant (shader ou vidéo supprimé) renvoie au shader intégré par défaut.
- **Garde-fou anti-plantage** : compteur de démarrages ratés. 3 plantages en moins de 60 s après le lancement : mode sans échec (shader intégré, surimpression coupée, serveur HTTP et ADB actifs).

### 4.7 Serveur HTTP

- NanoHTTPD (une seule petite dépendance), port 8080, démarré avec l'application et vivant tant qu'elle vit (elle est le lanceur, donc toujours là).
- Page unique en HTML/JS simple, sans framework, embarquée dans l'APK. Interface en anglais.
- Connexion : code 0000, puis un jeton gardé par le navigateur.
- Téléversements écrits directement dans le dossier de destination (pas de copie double pour les grosses vidéos).
- Aucune lecture ou écriture de fichier sur le fil d'interface ni sur le fil GL.

### 4.8 Menu télécommande

- `MainActivity.dispatchKeyEvent` garde les 4 derniers chiffres tapés (remise à zéro après 3 s sans touche). Quand ils valent le code, le menu s'ouvre. Sinon toutes les touches sont avalées : rien ne s'affiche jamais par accident.
- Menu : liste verticale native, sans animation. Haut/Bas pour choisir, Gauche/Droite pour changer la valeur (effet immédiat), OK pour les actions, Retour pour fermer. Fermeture seule après 30 s.
- En tête : adresse `http://<ip>:8080`, nom du Wi-Fi, i/s et résolution courants.
- Entrée « Wi-Fi settings » : ouvre l'écran Wi-Fi d'Android (`Settings.ACTION_WIFI_SETTINGS`, présence à vérifier sur ce firmware). Comme l'app est le lanceur, Retour ou Home ramène à l'affichage.
- **Wi-Fi enregistrés** : le panneau web a un formulaire « Saved Wi-Fi » (nom du réseau + mot de passe). L'app l'ajoute aux réseaux connus d'Android (`WifiManager.addNetwork`, permission `CHANGE_WIFI_STATE`, à vérifier sur ce firmware). On y entre le point d'accès du téléphone une fois, à la maison ; sur place, Android s'y connecte seul. Le mot de passe est gardé par Android, jamais dans `settings.json`. Plan B si l'ajout par l'app est refusé : le taper une fois dans l'écran Wi-Fi d'Android, qui le mémorise aussi.
- Le menu affiche le réseau courant et la liste des réseaux enregistrés, avec une action « Connect » pour forcer la bascule.
- Volontairement court (environ 12 lignes). Les réglages fins (police, couleur exacte, décalages, fichiers) restent au panneau web.

### 4.9 Choix de la sortie

- Réglage `output.profile` : `auto`, `hdmi`, `crt-ntsc`, `crt-pal`.
- Le profil règle ce que l'app contrôle : échelle de résolutions (CRT : 720x480 ou 720x576 fixe, ou moitié), marges de sécurité, taille minimale du texte.
- La bascule physique HDMI ↔ AV dépend du firmware (à vérifier, T14). Indice : `vendor.hwc.device.primary = HDMI-A,TV` laisse penser que la box passe seule sur la sortie TV quand le HDMI est débranché.
- `auto` : l'app lit la taille réelle de l'écran au démarrage (720x480 ou 720x576 = CRT) et choisit le profil.

### 4.10 Dossiers sur la box

```
/sdcard/MediaPlayer/
  settings.json  settings.bak  perf.json
  shaders/   *.frag + *.json      videos/  *.mp4
  images/    *.png                texts/   *.txt
  fonts/     *.ttf *.otf          logs/    crash.log, bench-*.json
```
Les shaders et polices intégrés vivent dans l'APK (non supprimables, toujours disponibles pour le mode sans échec).

## 5. Banque de shaders : méthode de portage

### 5.0 Banque retenue (réponses de Jérôme, 2026-11-09)

| Look d'origine | Devient sur la box | Type | Lot |
|---|---|---|---|
| earthbound-psi (8 presets) | un look par preset retenu : `eb-giygas`, `eb-kraken`, `eb-starman`… | `frag` | T10 |
| gng-lava-cavern | `lava-cavern` | `frag` | T10 |
| cv-castle-approach | `castle-night` | `frag` | T10 |
| rp-demo | plusieurs petits looks : `demo-tunnel`, `demo-plasma`, `demo-copper`… (sans le texte 3D) | `frag` | T10 |
| ss-starfield | `starfield` en vrais points | `scene` | T11 |
| ss-mystify | `mystify` en vraies lignes | `scene` | T11 |
| mode7-drive | `mode7-drive` | `frag` | T10 |

Pas d'originaux en plus : `rp-demo` fournit déjà le tunnel et les copper bars.
Retirés le 2026-11-09 après le test T0 : dune-dither, corner-bounce.
Refusés : companion-cube-ascii, ss-pipes, ss-flowerbox, rp-bounce, rp-boot, rp-bsod, rp-milk, oscillo-lissajous, laser-harp, ink-veils, crypt-hall, doom64-derelict-base, quake64-keep, fog-town, castle-grounds, ddr-arrows. Aucun lowpoly 3D lourd retenu : le lot T12 est annulé.

### 5.1 Règles GLES 2.0 / mediump

1. `mediump` = environ 10 bits de précision, valeurs jusqu'à ±16384 garanties. Pas de grande constante, pas de `iTime` brut dans un `sin` : utiliser `iPhase` (0 à 1 sur la durée de boucle).
2. Hasard : petite texture de bruit 64x64 fournie par l'app (`iNoise`), ou hash à petites constantes. Jamais `sin(x) * 43758.5453`.
3. Tout ce qui ne dépend pas du pixel sort du shader : positions, rotations, `sin`/`cos` du temps sont calculés en Kotlin et passés en uniforms.
4. Coordonnées calculées dans le vertex shader (il a `highp`), reçues en `varying`.
5. Boucles à bornes constantes, pas d'opérations sur les bits, pas de `%` entier, pas de `texture()` (c'est `texture2D`), pas de tableaux initialisés.
6. `dFdx`/`fwidth` : seulement si l'extension `OES_standard_derivatives` existe (à vérifier, T0).

### 5.2 Budget par shader

| Élément | Limite |
|---|---|
| Boucle par pixel | 8 tours au plus (16 pour un lowpoly marqué `heavy`) |
| `sin`, `cos`, `pow`, `exp`, `atan` par pixel | 4 au plus |
| Lectures de texture | 2 au plus, sans lecture dépendante d'une autre |
| Bruit en couches (fbm) | 2 octaves au plus, par la texture de bruit |
| Longueur | environ 80 lignes ; au-delà, le look doit être découpé ou simplifié |

Classes après mesure sur la box, surimpression texte + PNG active :
- **light** : 60 i/s à 960x540. **medium** : 60 i/s à 640x360. **heavy** : 60 i/s seulement à 480x270 ou moins, ou 30 i/s.
- Critère d'entrée dans la banque : `light` ou `medium`, ou `heavy` accepté à l'œil par Jérôme.

### 5.3 Étapes pour un look

1. Lire `looks/<nom>/<vN>/master.glsl` et le preset choisi (lecture seule, ne rien modifier dans `looks/`).
2. Écrire l'idée du look en 3 lignes : ce qui fait qu'on le reconnaît. On porte l'idée, pas le code.
3. Réécrire en `mainImage` GLES 2.0 selon 5.1 et 5.2. Chaque preset retenu devient un look à part, valeurs écrites en dur dans le shader (ex. `eb-giygas.frag`, `eb-kraken.frag`).
4. Vérifier sur le Mac dans la page d'aperçu WebGL 1 (`tools/preview/`), comparer à une image du look d'origine. Une image suffit.
5. Mesurer sur la box (`scripts/bench.sh <nom>`), classer, corriger si `heavy`.
6. Attention : Chrome sur Mac ne simule pas `mediump`. Les défauts de précision ne se voient que sur la box, d'où la capture d'écran obligatoire à l'étape 5.

### 5.4 Mesurer le 60 i/s

- **En marche** : `FrameStats` (i/s moyen, % d'images manquées, cran courant), visible dans `GET /api/stats`, dans l'en-tête du menu et dans un affichage de debug activable.
- **Coût réel** : la synchro verticale plafonne à 60 i/s et cache la marge. Le mode banc dessine 30 images hors écran à chaque cran, attend la fin avec `glFinish`, et donne des millisecondes par image. Sous 12 ms : le cran tient 60 i/s avec marge.
- **Script** : `scripts/bench.sh` passe tous les shaders par l'API HTTP et écrit `bench/report.md` (un tableau : shader, ms par cran, classe).
- **Contrôle croisé** : `adb shell dumpsys SurfaceFlinger --latency` (à vérifier sur ce firmware).
- **Réactivité** (démarrage, changement de look, panneau, menu) : `scripts/measure-reactivity.py <label>`, tableau avant / après dans `TESTS.md` (section 15).
- **Endurance** : 30 minutes par shader lourd avec lecture de la température (`/sys/class/thermal/thermal_zone0/temp`, à vérifier), pour voir si la box ralentit en chauffant.

## 6. Test matériel avant de coder (T0, HDMI seulement)

Une petite app de test + `scripts/hwtest.sh`, lancés par Opus en ADB Wi-Fi. Résultat : `HWTEST.md`. Durée visée : 20 à 30 minutes, dont 2 minutes de Jérôme à la télécommande.

| # | Vérification | Pourquoi |
|---|---|---|
| 1 | ADB Wi-Fi survit-il à un redémarrage ? (`getprop persist.adb.tcp.port`, `service.adb.tcp.port`) | Sinon un redémarrage coupe l'accès : à régler avant tout. |
| 2 | L'adresse IP change-t-elle ? | Prévoir une réservation DHCP sur le routeur, ou le nom `mediaplayer.local`. |
| 3 | Touches de la télécommande : 0 à 9, flèches, OK, Retour, Menu, Home (`getevent -l` + journal de l'app) | Le code 0000 et le menu en dépendent. Certaines télécommandes envoient une souris, pas des touches. |
| 4 | Extensions GL, précision réelle (`glGetShaderPrecisionFormat`), taille max de texture | Fixe les règles de portage. |
| 5 | Banc GPU : 3 shaders (trivial, moyen, lourd) × 4 crans × chemins A et B, et coût de la recopie 1080p seule | Choix A ou B, calibrage du budget. |
| 6 | Couche texte + PNG par-dessus le GL : composition matérielle ou par le GPU ? (`dumpsys SurfaceFlinger`), i/s avec et sans | La surimpression ne doit pas coûter le 60 i/s. |
| 7 | Vidéo 1080p H.264 à 30 et 60 i/s en boucle, avec la couche texte, son HDMI | Valide le fond vidéo. |
| 8 | Lanceur HOME : `set-home-activity` passe-t-il ? Temps entre la mise sous tension et l'image | Plug and play. |
| 9 | Écriture dans `/sdcard/MediaPlayer` après `adb install -g` | Téléversements. |
| 10 | Ouverture de l'écran Wi-Fi Android depuis une app, puis retour. Ajout d'un réseau par l'app (`addNetwork`), puis reconnexion automatique au point d'accès du téléphone après redémarrage | Point 5 de la demande et Wi-Fi sur place. |
| 11 | Endurance 30 min, température, i/s stable | Throttling. |

Reportés à T14 (CRT) : présence d'un mode CVBS dans les réglages du firmware, bascule quand le HDMI est débranché, 480i ou 576i, surbalayage, lisibilité du texte, câble TRRS (ordre des fiches).

## 7. Liste de tâches

Ordre conseillé. Chaque tâche finit par un rapport de 10 lignes en anglais et le bloc POUR CLAUDE (CHAT).

| # | Objectif | Fichiers | Critère de test | Risque | Modèle |
|---|---|---|---|---|---|
| T0 | FAIT le 2026-11-09 (résultats : section 12 et `HWTEST.md`). Test matériel HDMI (section 6) | `hwtest/`, `scripts/hwtest.sh`, `HWTEST.md` | `HWTEST.md` rempli, les 11 lignes ont une réponse mesurée | Télécommande en mode souris ; ADB perdu au redémarrage | Opus 5.5 |
| T1 | FAIT le 2026-11-10. Fondations : compilation sur le Mac, paquets, `SettingsStore`, lecture tolérante, garde-fou anti-plantage, dossiers | `app/…/settings/*`, `core/Storage.kt`, `core/CrashGuard.kt`, `scripts/build.sh`, `deploy.sh` | Tests unitaires : JSON vide, tronqué, champs faux → valeurs par défaut. 3 plantages forcés → mode sans échec. | SDK Android absent du Mac | Opus 5.5 |
| T2 | FAIT le 2026-11-10. Moteur de fond shader : chargement `.frag` + fiche, uniforms, mire de secours, `RenderTarget` A/B, fondu par le noir, playlist | `app/…/background/*`, `render/*` | 3 shaders tournent en playlist 10 s sur la box, fondu propre, shader cassé → mire + erreur lisible par l'API | Compilation lente des shaders sur Mali | Opus 5.5 |
| T3 | FAIT le 2026-11-10. Résolution adaptative + `FrameStats` + mode banc + `perf.json` | `render/AdaptiveResolution.kt`, `render/FrameStats.kt`, `render/Bench.kt`, `scripts/bench.sh` | Shader lourd : descend seul et se stabilise sans osciller. Shader léger : remonte. `bench/report.md` produit. | Oscillation ; accroc au changement de cran (chemin A) | Opus 5.5 |
| T4 | FAIT le 2026-11-10 (Codex, testé box 49/51). Surimpression texte + PNG | `overlay/*` | Texte net à 1080p quand le shader est en 320x180 (capture). Changement de phrase sans image perdue. PNG avec alpha correct. | Composition par le GPU qui coûte des i/s | Opus 5.5 |
| T5 | FAIT le 2026-11-10 (Codex, testé box 96/98 ; reste : 56 i/s pendant un gros envoi). Serveur HTTP : API, code 0000, téléversements, fichiers | `server/*` | `curl` : toutes les routes de la section 8.4. Vidéo de 500 Mo envoyée sans plantage. Mauvais code → 401. | Mémoire sur gros téléversement | Opus 5.5 |
| T6 | ÉCRIT le 2026-11-10 (Codex), servi par la box, pas encore vu dans un navigateur. Panneau web | `app/src/main/assets/web/*` | Depuis un téléphone : changer de shader, texte, image, playlist ; l'écran suit en moins d'une demi-seconde. | Faible | Sonnet 5.5 |
| T7 | FAIT le 2026-11-10 (Codex, testé box 29/29, avec écran Wi-Fi maison et clavier). Menu télécommande 0000, IP, Wi-Fi | `menu/*`, `MainActivity.kt` | 0000 ouvre, autre suite ne montre rien. Réaction à une touche en moins de 100 ms pendant un shader lourd. Aller-retour Wi-Fi. | Touches non reçues (voir T0) | Opus 5.5 |
| T7b | FAIT le 2026-11-10 (Opus, testé box : check-t7 29/29, check-t8 18/18, latence max 28 ms). Habillage « magnétoscope » du menu 0000 : fond bleu, police pixel Press Start 2P (OFL), barres segmentées, cases à cocher, texte 32 px | `menu/RemoteMenu.kt`, `menu/MenuSettings.kt`, `assets/fonts/` | Lisible à 3 m, net en 1080p, cohérent sur réglages, Wi-Fi et clavier ; touche < 100 ms | Coût du dessin pendant un shader lourd | Opus 5.5 |
| T8 | FAIT le 2026-11-10 (Opus, job annulé avant la fin, fusionné et testé par le chat : check-t8 17/18 ; reste : 1 image perdue au premier raccord de boucle, repris par T8b). Fond vidéo + son + bascule vidéo ↔ shader | `background/VideoBackground.kt` | Boucle 1080p sans saut visible, texte par-dessus, volume réglable, bascule par le noir | Raccord de boucle ; codec refusé | Sonnet 5.5, Opus si accroc |
| T9 | FAIT le 2026-11-10 (qualité à juger au premier portage). Page d'aperçu WebGL 1 sur le Mac + `PORTING.md` | `tools/preview/*`, `PORTING.md` | Ouvre un `.frag` avec le même en-tête que la box, capture PNG | Faible | Sonnet 5.5 |
| T10 | FAIT le 2026-11-10 : 16 looks à 60 i/s sur la box (8 EarthBound, mode7-drive, castle-night, lava-cavern, 5 démos). Ressemblance à valider par Jérôme. Banque, lot 1 : looks `frag` de la section 5.0 | `shaders/*.frag`, `shaders/*.json` | Chaque look : aperçu validé à l'œil, classe `light` ou `medium` sur la box | Précision mediump | Gemini Argon, relu par Opus 5.5 |
| T11 | FAIT le 2026-11-10 (Opus, testé box : 960x540 à 60 i/s sur une boucle entière pour les deux scènes, check-t3 29/29, t4 49/51, t5 96/98, t7 29/29 sans nouvel échec ; lignes en quads, le bench sur-estime Mystify, voir TESTS.md T11). Banque, lot 2 : scènes en géométrie (starfield, mystify) | `background/scenes/*` | 60 i/s à 960x540 ou plus | Épaisseur des lignes limitée en GLES 2.0 (à vérifier) | Opus 5.5 |
| T12 | ANNULÉ (aucun lowpoly lourd retenu). Ancien objectif : lowpoly lourds, un par un | `shaders/*` | Classe mesurée, capture montrée à Jérôme | Trop lent même en 320x180 | Gemini Argon, relu par Opus 5.5 |
| T13 | SCRIPT PRÊT le 2026-11-10, NON EXÉCUTÉ (box injoignable depuis T16, P6537 : à rebrancher, puis `lockdown.sh --reboot`, puis `soak.sh` partie par partie ; coupure de courant réelle à faire avec Jérôme, `TESTS.md` T13). Plug and play : 5 redémarrages, coupure de courant pendant une sauvegarde, `settings.json` saboté, fichier manquant | `scripts/soak.sh`, `TESTS.md` | Chaque cas revient à un affichage sans intervention | Faible | Opus 5.5 |
| T14 | CRT : validation AV, profils NTSC/PAL, marges, texte lisible | `output/*`, `HWTEST-CRT.md` | Image stable sur le CRT, marges réglables, bascule documentée | Pas de mode CVBS accessible sans root | Opus 5.5, avec Jérôme devant le CRT |
| T15 | Documentation et scripts finaux | `README.md`, `scripts/*` | Une box vierge est prête avec une seule commande | Faible | Sonnet 5.5 |

En parallèle possible : T9 pendant T1 à T3 ; T6 pendant T7 ; T10 dès que T2 et T9 sont faits.

## 8. Squelette

### 8.1 Arborescence

```
MediaPlayer/
  PLAN.md  HWTEST.md  PORTING.md  README.md
  app/src/main/
    AndroidManifest.xml            + INTERNET, ACCESS_WIFI_STATE, ACCESS_NETWORK_STATE, WRITE_EXTERNAL_STORAGE
    assets/web/                    index.html, app.js, app.css
    assets/shaders/                shaders intégrés + default.frag
    assets/fonts/                  3 ou 4 polices libres (pixel, mono, grasse)
    java/com/pocaille/mediaplayer/
      App.kt                       démarre SettingsStore, HttpServer, CrashGuard
      MainActivity.kt              couches, touches, cycle de vie léger
      core/      Storage.kt  CrashGuard.kt  Log.kt  NetInfo.kt
      settings/  Settings.kt  SettingsStore.kt  SettingsJson.kt  Defaults.kt
      background/ Background.kt  BackgroundController.kt  ShaderBackground.kt
                  VideoBackground.kt  Playlist.kt  ShaderLibrary.kt  scenes/*.kt
      render/    ShaderRenderer.kt  RenderTarget.kt  AdaptiveResolution.kt
                 FrameStats.kt  Bench.kt  GlProgram.kt
      overlay/   OverlayLayer.kt  TextOverlayView.kt  ImageOverlayView.kt  PhraseSource.kt
      menu/      KeyComboDetector.kt  RemoteMenu.kt  MenuItems.kt
      server/    HttpServer.kt  ApiRoutes.kt  Auth.kt  Uploads.kt
      output/    OutputProfile.kt  DisplayProbe.kt
  shaders/                         sources des .frag et fiches .json (copiés dans assets au build)
  tools/preview/                   page WebGL 1 pour le Mac
  hwtest/                          app de test T0
  scripts/                         build.sh deploy.sh logs.sh bench.sh hwtest.sh soak.sh push-media.sh
```

### 8.2 Interfaces clés (Kotlin)

```kotlin
// settings
class SettingsStore(storage: Storage) {
    val current: Settings                                  // objet immuable
    fun update(source: String, change: (Settings) -> Settings)  // valide, borne, notifie, sauvegarde en différé
    fun addListener(l: (old: Settings, new: Settings) -> Unit)
    fun loadOrDefaults(): LoadResult                       // OK | FROM_BACKUP | DEFAULTS
}

// background
interface Background {
    fun attach(host: ViewGroup)
    fun detach()
    fun onSettings(old: Settings, new: Settings)
    val stats: FrameStats?
}
class BackgroundController(host: ViewGroup, fade: View, store: SettingsStore) {
    fun show(spec: BackgroundSpec)                         // fondu noir, échange, fondu retour
    fun next(); fun previous()
}
sealed class BackgroundSpec {
    data class Frag(val file: String) : BackgroundSpec()
    data class Scene(val id: String) : BackgroundSpec()
    data class Video(val file: String) : BackgroundSpec()
}

// render
interface RenderTarget {                                    // chemin A ou B
    fun setStep(step: ResolutionStep)
    fun begin(); fun endAndPresent()
}
class AdaptiveResolution(ladder: List<ResolutionStep>, perf: PerfCache) {
    fun onFrame(frameTimeNs: Long): ResolutionStep?        // null = on ne change pas
}
data class ShaderMeta(val title: String, val loopSeconds: Float, val filter: Filter,
                      val maxStep: ResolutionStep)

// overlay
class TextOverlayView(ctx: Context) : View(ctx) { fun apply(cfg: TextConfig); fun showPhrase(s: String) }
interface PhraseSource { fun next(): String }

// menu
class KeyComboDetector(code: String, timeoutMs: Long = 3000) { fun onKey(keyCode: Int): Boolean }

// server
class HttpServer(port: Int, store: SettingsStore, storage: Storage, bg: BackgroundController)
```

Uniforms fournis à chaque `.frag` : `iResolution` (vec3), `iTime` (secondes, remis à zéro à chaque boucle), `iPhase` (0 à 1), `iFrame`, `iNoise` (sampler2D 64x64). Pas d'uniforms de paramètres : les valeurs sont dans le shader.

### 8.3 Fichier de réglages

```json
{
  "schema": 2,
  "menuCode": "0000",
  "output": { "profile": "auto", "safeMarginPct": { "x": 5, "y": 5 } },
  "background": {
    "mode": "playlist",
    "shader": { "file": "eb-giygas.frag" },
    "video":  { "file": "loop.mp4", "volume": 0.8 },
    "playlist": {
      "items": [ { "file": "eb-kraken.frag" }, { "scene": "starfield" } ],
      "intervalSec": 60, "shuffle": false, "fadeMs": 600
    }
  },
  "render": { "adaptive": true, "maxStep": "960x540", "minStep": "320x180", "filter": "auto" },
  "text": {
    "enabled": true, "source": "list", "fixed": "MELESUL3", "listFiles": ["phrases.txt"],
    "intervalSec": 8, "shuffle": true,
    "font": "builtin:pixel", "sizePct": 8, "color": "#FFFFFF", "opacity": 1.0,
    "anchor": "bottom-center", "offsetPct": { "x": 0, "y": 0 }, "outline": true
  },
  "image": {
    "enabled": false, "file": "logo.png", "scalePct": 30, "opacity": 1.0,
    "anchor": "center", "offsetPct": { "x": 0, "y": 0 }
  },
  "debug": { "showStats": false }
}
```
`background.mode` : `shader`, `video` ou `playlist`. Valeurs hors bornes ramenées à la borne, champs inconnus ignorés.
Une scène (T11) se choisit comme un shader : `"shader": { "file": "starfield.scene" }`, et dans la playlist `{ "file": "mystify.scene" }` ou `{ "scene": "mystify" }`.

### 8.4 Routes HTTP (port 8080)

| Méthode | Route | Rôle |
|---|---|---|
| GET | `/` | Panneau web |
| POST | `/api/login` | `{ "pin": "0000" }` → jeton |
| GET | `/api/state` | Réglages + bibliothèque + état (fond courant, i/s, cran, IP, mode sans échec) |
| PATCH | `/api/settings` | Fusion partielle de réglages, effet immédiat |
| GET | `/api/library` | Fichiers par type, avec métadonnées et classe de coût |
| POST | `/api/upload/{kind}` | `kind` = `shaders`, `images`, `videos`, `texts`, `fonts` |
| GET | `/api/files/{kind}/{name}` | Télécharger ou prévisualiser |
| DELETE | `/api/files/{kind}/{name}` | Déplace dans `_to_delete/` (pas de suppression définitive) |
| POST | `/api/action` | `next`, `previous`, `reload`, `identify`, `bench`, `restart`, `safe-mode-off` |
| GET/POST/DELETE | `/api/wifi` | Réseaux enregistrés : lister (sans mots de passe), ajouter, oublier, forcer la connexion |
| GET | `/api/stats` | `FrameStats` en direct |
| GET | `/api/screenshot` | Capture PNG de l'écran complet (utile au panneau et à Opus) |
| GET | `/api/logs?tail=200` | Journal, erreurs de compilation des shaders |

## 9. Risques

| Risque | Gravité | Parade |
|---|---|---|
| Télécommande qui n'envoie pas de vraies touches chiffres | Bloquant pour le menu | T0 point 3. Plan B : combinaison de flèches, ou menu ouvert depuis le panneau web. |
| ADB Wi-Fi perdu après redémarrage ou changement de réseau | Élevée | T0 point 1. Le panneau web (journal, capture, redémarrage) sert d'accès de secours. |
| App lanceur qui plante en boucle | Élevée | Garde-fou 4.6, shaders intégrés, test T13. |
| Mali-450 plus lent que prévu | Moyenne | Échelle jusqu'à 320x180, 30 i/s, scènes en géométrie, tri des looks lourds. |
| Précision mediump (bandes, tremblements) | Moyenne | Règles 5.1, capture sur la box obligatoire. |
| Couches Android composées par le GPU | Moyenne | T0 point 6. Plan B : texte dessiné en texture dans le même contexte GL, à pleine résolution (chemin B). |
| Sortie AV non pilotable sans root | Moyenne, reportée | T14. Plan B : réglage manuel une fois dans le firmware. |
| Réseau d'une salle qui isole les appareils entre eux | Faible | Point d'accès du téléphone ; le menu télécommande couvre l'essentiel. |
| Usure de l'eMMC par des écritures répétées | Faible | Sauvegarde différée, `perf.json` écrit au plus une fois par minute. |

## 10. Questions ouvertes pour Jérôme

Aucune question bloquante.

Réglé le 2026-11-09 : phrases = un ou plusieurs fichiers `.txt` au choix, banque de 7 looks d'origine fixée (section 5.0), pas d'originaux en plus, pas de presets (un look par variante), point d'accès du téléphone enregistré dans la box, pas de profils de show.

## 11. Suggestions et défis

1. **Menu réduit par choix.** « Les mêmes réglages que le web » au complet alourdirait le menu. Proposé : 12 lignes à la télécommande, le reste au web. C'est ce qui garde le menu instantané.
2. **Pas de vrai fondu enchaîné, pas de texte animé** : ces deux choix sont ceux qui protègent le plus le 60 i/s. À ne rouvrir qu'après les mesures de T3.
3. **Scènes en géométrie** : dessiner Mystify et les étoiles en vraies lignes et points coûte 10 à 100 fois moins que par pixel. C'est le meilleur gain de performance du plan.
4. **Capture d'écran par HTTP** : Opus vérifie le rendu sans toi, et le panneau web montre ce que la box affiche.
5. **Réservation DHCP** pour la box sur ton routeur : l'adresse `192.168.1.50` ne changera plus, les scripts non plus.
6. **Sauvegarde complète** (réglages + médias en un fichier zip téléchargeable depuis le panneau) : utile pour cloner une deuxième box. À faire après la v2.
7. **CRT** : prévoir des polices grasses, une taille minimale, et éviter le rouge saturé pour le texte (il bave en composite). À confirmer devant l'écran à T14.
8. **Projecteur WiMiUS S27** : si c'est aussi de l'Android, la même app pourrait y tourner telle quelle (à vérifier), puisque rien n'est propre à la HK1 hors du profil de sortie.
9. **Caméra du laptop pointée sur l'écran** (offre de Jérôme, 2026-11-09) : inutile pour le HDMI courant, où la capture par ADB ou `/api/screenshot` est plus fidèle. Utile pour ce que la capture ne voit pas : la séquence de démarrage (T0 point 8, T13), les saccades réelles, et surtout le CRT (T14 : image présente, surbalayage, lisibilité du texte). Opus prend une image avec `ffmpeg -f avfoundation` ou `imagesnap` depuis le Mac ; macOS demandera une fois l'accès caméra pour le Terminal (à vérifier).

## 12. Résultats du test T0 (mesurés le 2026-11-09, détail dans `HWTEST.md`)

Ces mesures remplacent les estimations des sections 2, 4.2, 5 et 9 quand elles diffèrent. Job hub `20261109-2218-mediaplayer-t0-hwtest`, Opus 5.5 (`claude-opus-5-5`, effort par défaut).

| Sujet | Mesure | Conséquence |
|---|---|---|
| Télécommande | Vraies touches reçues par l'app : 0 à 9, flèches, OK, Back, Menu (récepteur infrarouge `ff1b0030.pwm`). Home non confirmé. | Le code 0000 et le menu sont faisables tels que prévus. |
| ADB Wi-Fi | Revient après 3 redémarrages sur 3, même adresse. `persist.adb.tcp.port` mis à 5555. | Risque abaissé. Réserver l'adresse sur le routeur (MAC `e0:76:d0:08:59:86`). |
| Chemin de rendu | Recopie 1080p seule : 5,4 à 7,7 ms. | **Chemin A** (scaler matériel). Filtre réel vu par Jérôme sur sa télé le 2026-11-10 avec `pixel-tunnel` en 320x180 : **pixels nets**. Le pixel art n'a donc besoin d'aucun agrandissement en GL. |
| Texte + PNG par-dessus | Composés par le matériel, 60 i/s avec et sans. | Les couches de la section 4.1 sont confirmées et gratuites. |
| 2D simple | 5,2 ms en 960x540. | 60 i/s en 960x540. |
| 2D moyen (style EarthBound) | 11 ms en 640x360, 23 ms en 960x540. | **60 i/s en 640x360** ; 480x270 pour les variantes plus chargées. |
| 3D par raymarching (48 pas) | 29 ms en 320x180, 61 ms en 480x270. | 30 i/s en 320x180 au mieux. À éviter : dessiner la 3D en géométrie ou par calcul direct. |
| 1080p natif | 16,9 ms même pour un dégradé. | Jamais de shader en 1080p natif. |
| Précision | fp16 partout dans le fragment shader, `highp` accepté mais ignoré. `fract(sin(x) * 43758.5453)` donne du noir. `mod(x, 3.0) == 1.0` jamais vrai. | Règles 5.1 confirmées et durcies : phases calculées en Kotlin (valeurs entre 0 et 1), pas d'égalité exacte entre flottants, pas de cible flottante. |
| Vidéo | 1080p30 : 0 image perdue. 1080p60 : 9 puis 0 images perdues sur 60 s. Son dirigé vers le HDMI. | 30 i/s par défaut pour les vidéos ; 60 i/s utilisable. |
| Démarrage | Première image 27,7 s après le départ du noyau, app en lanceur. | Environ 30 s de la prise à l'image (temps du chargeur non mesuré). |
| Lanceur HOME | `set-home-activity` fonctionne ; un `adb reboot` trop rapide a perdu le réglage une fois. | `deploy.sh` attend 20 s puis redémarre avec `svc power reboot`. |
| Wi-Fi | Écran Wi-Fi d'Android ouvert depuis l'app, retour sans relance. `addNetwork` fonctionne. | Formulaire « Saved Wi-Fi » faisable. Reconnexion au point d'accès du téléphone à tester avec le téléphone. |
| Endurance | 30 min à pleine charge : i/s constant, 76,5 à 80,4 °C, bridage à 85 °C non atteint. | Garder la box ventilée ; 85,8 °C lus juste après un démarrage. |
| Outils du Mac | JDK 17, SDK Android 34 et Gradle 8.5 sous `~/Claude/tools/`, sans sudo. `scripts/build.sh` les trouve seul. | T1 peut compiler tout de suite. |

Risques ajoutés :
- **Plex** s'est ouvert seul une fois sur la box. L'app, une fois lanceur, doit revenir au premier plan seule, ou Plex doit être désactivé (décision de Jérôme).
- **Pas d'horloge** : la box démarre en 2018 jusqu'à la synchro réseau. Ne jamais dépendre de la date (utiliser le temps écoulé depuis le démarrage).
- **Mode souris de la télécommande** : une touche peut transformer les flèches en pointeur. Plan B inchangé : menu ouvert depuis le panneau web.

Conséquences pour la banque (section 5.0) :
- EarthBound, lava-cavern, castle-night, mode7-drive, rp-demo : visés à 60 i/s entre 640x360 et 960x540.
- dune-dither et corner-bounce : retirés par Jérôme.

Reste à faire par Jérôme, sans urgence : réserver l'adresse sur le routeur ; regarder la netteté des pixels et écouter le son sur la télé (`scripts/hwtest.sh scale`, puis `video`) ; tester le point d'accès du téléphone ; décider pour Plex.

## 13. Box dédiée « MELESUL3.TV » (décisions du 2026-11-09, après T0)

Demande de Jérôme : la box ne sert qu'au lecteur. On la branche, il démarre. Aucune autre app, aucun autre écran, aucune option pour faire autre chose. Cette section remplace 4.8 pour le Wi-Fi et complète 4.6.

### 13.1 Décisions

| Sujet | Décision |
|---|---|
| Nom | **MELESUL3.TV** : nom de l'app, titre du panneau web, nom affiché. Nom réseau : `melesul3.local` (un nom mDNS ne peut pas contenir le point de « .TV »). Le paquet Android reste `com.pocaille.mediaplayer`, le dossier reste `MediaPlayer/`. |
| Méthode | Android gardé, vidé et verrouillé. Pas de système maison. |
| Accès de secours | Tout est caché derrière le code 0000 : menu, panneau web, mise à jour de l'app par le Wi-Fi. L'ADB Wi-Fi reste actif pour le dépannage. |
| Wi-Fi | Écran Wi-Fi maison dans le menu 0000 : liste des réseaux, mot de passe tapé à la télécommande et **toujours affiché en clair**, réseaux gardés en mémoire. On ne sort jamais du lecteur. L'écran Wi-Fi d'Android n'est plus utilisé. |
| Animation de démarrage | L'animation du hub quand les agents tournent, en plein écran, à la place de celle d'Android. |
| Modification du système | Autorisée par Jérôme, **flash compris**. Ordre imposé en 13.4. |
| Touche Power | Ne fait rien. La box affiche tant qu'elle est branchée. |
| Moment du verrouillage | À la fin, quand le lecteur marche (T16). D'ici là, seul Plex est désactivé. |

### 13.2 Verrouillage (T16, à vérifier point par point sur la box)

**État au 2026-11-10 (job T16)** : code et scripts prêts (`admin/DeviceOwner.kt`, `admin/Kiosk.kt`, `admin/AdminCommandReceiver.kt`,
`scripts/lockdown.sh`, `scripts/unlock.sh`, `scripts/check-t16.sh`), **pas encore appliqués** : la box est passée en veille profonde
au premier essai de la touche Power (P6537) et n'a plus répondu. Ordre des essais et liste des touches : `TESTS.md` T16. Écarts au plan :
comptes gardés (authentificateur coupé le temps de `dpm`, point 1) ; `setApplicationHidden` et `PackageInstaller` non utilisés
(le point 2 suffit, la mise à jour reste T5) ; Power : verrou CPU permanent + écran rallumé (13.4, sans accès système).

1. **App propriétaire de l'appareil** (`dpm set-device-owner`). Condition Android : aucun compte sur la box (retirer les comptes Google et Plex d'abord). Cela donne :
   - le mode verrouillé (`startLockTask`) : Home, Récents et barre système sans effet ;
   - le lecteur fixé comme seul lanceur (`addPersistentPreferredActivity`), plus fiable que `set-home-activity` ;
   - la mise à jour silencieuse de l'APK depuis le panneau web (`PackageInstaller`), sans écran Android ;
   - le masquage des autres apps (`setApplicationHidden`).
2. **Apps retirées de la vue** : toutes les apps lançables hors liste blanche sont désactivées (`pm disable-user`), y compris l'ancien lanceur, Plex, le magasin et l'app Réglages. Désactivées et non désinstallées : réversible.
3. **Scripts** : `scripts/lockdown.sh` (verrouille, écrit la liste de ce qu'il a désactivé dans `LOCKDOWN-STATE.md`) et `scripts/unlock.sh` (remet tout). Les deux par ADB Wi-Fi.
4. **Retour au premier plan** : si autre chose prend l'écran malgré tout, le lecteur revient seul en moins de 2 s.
5. **Mode sans échec** (4.6) inchangé : il reste dans le lecteur.

### 13.3 Écran Wi-Fi maison (remplace l'entrée « Wi-Fi settings » de 4.8)

- Dans le menu 0000 : réseau courant, liste des réseaux visibles (`WifiManager.startScan`, permission de localisation accordée par `adb install -g`, à vérifier), réseaux enregistrés.
- Choisir un réseau ouvre un clavier maison à l'écran, piloté par les flèches et OK ; les touches chiffres tapent directement. Le mot de passe est affiché en clair en permanence.
- « Connect » enregistre le réseau (`addNetwork`, mesuré fonctionnel à T0) ; Android le garde et s'y reconnecte seul.
- « Forget » sur un réseau enregistré. Le formulaire « Saved Wi-Fi » du panneau web reste (même mécanisme).
- Si aucun réseau connu n'est joignable au démarrage : l'affichage part quand même, le menu 0000 permet d'en ajouter un.
- Habillage (T7b, fait) : OSD de magnétoscope 8 bits (`_candidates/ref-menu-vcr.png`) sur les écrans réglages, Wi-Fi et clavier : fond bleu uni, police pixel Press Start 2P 32 px sans lissage, ligne choisie en barre blanche, réseau courant marqué d'un carré jaune, mot de passe toujours en clair. Le bleu s'arrête à x = 984 en 1080p : la droite reste au fond animé.

### 13.4 Animation de démarrage et modification du système (T17)

Source de l'animation : le tableau de bord du hub, dessin en points braille de `scripts/lib/hub-art.js` (`pumpCells`, la pompe animée d'une place qui travaille) et `scripts/lib/hub-ring.js`. À confirmer avec Jérôme sur une image avant d'installer : c'est l'interprétation de Fable de « l'animation du hub quand les agents roulent ».

Fabrication : rendre l'animation en images PNG plein écran (boucle courte), puis en `bootanimation.zip` (zip sans compression + `desc.txt`). Résolution des images à choisir selon le poids et la fluidité (à vérifier).

Ordre imposé, du moins risqué au plus risqué. On s'arrête au premier niveau qui suffit :
1. Lire seulement : `adb root`, présence de `su`, partitions, emplacement de l'animation actuelle, existence d'un emplacement inscriptible lu au démarrage.
2. **Sauvegarde avant toute écriture** : copie sur le Mac de chaque partition qu'on va toucher (et de `boot`, `recovery`, `logo` si lisibles), avec somme de contrôle.
3. Remplacer `bootanimation.zip` en remontant le système en écriture, original gardé à côté.
4. Logo fixe d'avant l'animation (partition `logo` ou image du noyau) : seulement si la sauvegarde du niveau 2 est relue et vérifiée.
5. Flash d'une image : dernier recours. **Jamais** les partitions du chargeur de démarrage (`uboot`, `trust`, `idbloader`).

Risque dit à Jérôme et accepté : le Mac ne voit pas la box en USB, donc une box qui ne démarre plus ne se récupère probablement pas (à vérifier : mode de secours Rockchip avec un câble USB-A vers USB-A).

Touche Power : Android la traite avant l'app. Avec accès système : la retirer du fichier de touches de la télécommande (`/vendor/usr/keylayout/ff1b0030_pwm.kl`). Sans accès système : l'app rallume l'écran dès qu'il s'éteint (un clignotement, à vérifier).

### 13.5 Tâches ajoutées ou modifiées

| # | Objectif | Fichiers | Critère de test | Risque | Modèle |
|---|---|---|---|---|---|
| T1 (ajout) | Renommer l'app et le panneau en MELESUL3.TV | manifeste, `assets/web/` | Le nom apparaît partout où un nom est visible | Faible | Opus 5.5 |
| T7 (modifié) | Menu 0000 avec écran Wi-Fi maison (13.3) à la place de l'écran Android | `menu/WifiScreen.kt`, `menu/OnScreenKeyboard.kt` | Connexion à un réseau protégé à la télécommande seule, mot de passe visible ; reconnexion seule après redémarrage | Balayage Wi-Fi refusé sans permission | Opus 5.5 |
| T5 (ajout) | Mise à jour de l'APK depuis le panneau web | `server/Update.kt` | Un nouvel APK envoyé par le panneau s'installe et relance le lecteur sans écran Android | Demande le statut propriétaire (T16) | Opus 5.5 |
| T16 | Verrouillage et déverrouillage (13.2) | `scripts/lockdown.sh`, `scripts/unlock.sh`, `admin/DeviceOwner.kt`, `LOCKDOWN-STATE.md` | Après redémarrage : lecteur seul ; Home, Back, Menu, Power et toutes les touches hors 0000 sans effet ; `unlock.sh` remet la box comme avant | Comptes à retirer ; box injoignable si le lecteur plante (garde-fou 4.6 obligatoire avant) | Opus 5.5 |
| T17 | Animation de démarrage du hub, touche Power neutralisée (13.4) | `boot/`, `scripts/bootanim.sh`, `BOOT-BACKUP.md` | Démarrage filmé par la caméra : aucune image d'Android ni du fabricant après le logo fixe ; sauvegardes vérifiées sur le Mac | **Élevé** : écriture système, brique possible | Opus 5.5, étapes 4 et 5 seulement après accord écrit de Jérôme sur le rapport des étapes 1 à 3 |

Ordre : T16 et T17 viennent après T13 (tests plug and play), avant T14 (CRT).

## 14. État au 2026-11-10, 11 h (nuit autonome, détail dans `NIGHT-PLAN.md`)

Faits et testés sur la box : T0, T1, T2, T3, T4, T5, T7, T9, T10 (16 looks). Écrit, à recetter : T6 (panneau web).
T11 (starfield et mystify en géométrie) fait et testé l'après-midi du 10/11.
Restent : T8 (vidéo : raccord de boucle, volume, bascule), T13 (plug and play), T16 (verrouillage), T17 (animation de démarrage), T14 (CRT), T15 (documentation).

Défauts connus :
- Envoi d'un gros fichier par le panneau : le fond descend à 56 i/s pendant l'envoi (4 à 5 images perdues), `/api/state` lent pendant ce temps.
- Fondu par le noir : 2 à 3 images perdues par transition ; changement de cran dans un noir de 0,4 s.
- Scripts de contrôle : analyseur `dumpsys` de `check-t4.sh hardware`, cas `no-large-test-files` de `check-t5.sh`.
- Garde-fou anti-plantage : ne voit pas un plantage du pilote graphique.
- Menu 0000 : texte agrandi par T7b (police pixel 32 px en 1080p) ; lisibilité à 3 m à confirmer par Jérôme devant la télé.
- eb-master-belch trop clair après retouche ; mode7-drive refait « dans l'esprit ».

Méthode de la nuit : Claude Code s'est déconnecté sur le Mac à 6 h 11 (session OAuth expirée). Depuis, Codex (`codex-high`) écrit le code et le chat compile et teste sur la box par commandes `sh`. Leçon pour les prompts : les vignettes `looks/**/thumbs/` ne sont pas dans git, donc absentes des worktrees ; donner `MediaPlayer/_candidates/*.webp` comme références. Le mot « cycles » dans un prompt Codex déclenche à tort le reroutage `codex-blender` vers Opus.

## 15. Réactivité (2026-11-10 au soir, mesures et détail dans `TESTS.md`)

Faits et mesurés sur la box :
- **Démarrage** : première image 0,86 s après le lancement de l'app (2,95 s avant). L'APK est compilé sur la box après chaque installation (`box_aot` dans `scripts/lib-adb.sh`, appelé par `deploy.sh` et `check-t3/t4/t5`) ; le serveur HTTP démarre sur son propre fil, après que le lecteur a reçu ses réglages (section 4.7 : il ne retarde plus la première image).
- **Panneau** : la puce Wi-Fi de la box est tenue éveillée tant qu'un client parle au serveur (`server/RadioKeepAwake.kt`) : sondage 39 ms au lieu de 130, clic 47 ms au lieu de 334. Capture d'écran 1,4 s au lieu de 3,2 s (`server/FastPng.kt`).
- **Changement de look** : le fichier est lu pendant le fondu sortant. Le temps ressenti (1,3 s) est celui des deux fondus de 600 ms.
- **Menu 0000** : rien à corriger (20 à 30 ms entre la touche et l'image).
- **Fondu d'un choix à la main** (fait, job `20261110-1945`) : `background.manualFadeMs` (150 ms de chaque côté, défaut ; 0 à 5000) pour les changements du menu, du panneau et de l'API ; playlist et raccord de boucle gardent `playlist.fadeMs`, qui plafonne aussi le fondu manuel. Choix → première image : 672 → 234 ms (settings) et 200 ms (`next`) ; image entière 1,3 s → 0,4 s.

Restent, par ordre d'effet sur le ressenti :
- T16 : couper pour de bon l'économie d'énergie du Wi-Fi et le mode souris du firmware (touche souris de la télécommande : OK n'arrive plus à l'app, P6454) ; compiler l'APK à l'installation finale.
  Fait dans le code (T16, à mesurer sur la box) : l'app remet `sys.KeyMouse.mKeyMouseState` à off toutes les 100 ms (propriété modifiable
  par l'app, mesuré) ; `iw … power_save off` demande root (`su` non setuid) : box verrouillée, `RadioKeepAwake` envoie un octet à la
  passerelle toutes les 200 ms, la puce ne s'endort plus ; `lockdown.sh` passe par `deploy.sh` (installation + `box_aot`).
- Reprise après coupure de courant (temps de démarrage d'Android, T13) et après coupure du Wi-Fi : à mesurer avec quelqu'un devant la box. Lecture du code : le serveur écoute sur toutes les interfaces et n'a rien à relancer ; l'adresse affichée est relue toutes les 5 s ; le nom mDNS n'est enregistré qu'une fois (à vérifier après une coupure).
- Capture d'écran en JPEG (≈ 0,3 s) si le panneau en fait un aperçu régulier : change le contrat de l'API.
- Première ouverture du menu après un lancement : ≈ 0,1 s (cache de glyphes de la police), une fois.
