# MediaPlayer — HK1 Max (RK3318, Android 9) en lecteur de scène

Boîte allumée = boucle vidéo ou shader plein écran, sans toucher à rien. Sortie HDMI ou AV (CRT).

## État (T2, 2026-11-10)
Nom affiché : **MELESUL3.TV** (paquet `com.pocaille.mediaplayer`). Plan : `PLAN.md` ; tests et résultats : `TESTS.md` ; mesures T0 : `HWTEST.md`.
- Réglages : `/sdcard/MediaPlayer/settings.json` (schéma PLAN.md 8.3, exemple `media/settings.example.json`), lu au lancement ;
  fichier cassé → `settings.bak` → valeurs par défaut, champ par champ. Écriture atomique, différée de 500 ms.
- Dossiers créés seuls sous `/sdcard/MediaPlayer/` : `shaders/ videos/ images/ texts/ fonts/ logs/` (mémoire interne seulement, plus de clé USB).
- Fond (`background.mode`) : shader, vidéo ExoPlayer ou playlist (ordre ou aléatoire, `intervalSec`), changement par fondu au noir (`fadeMs` à l'aller et au retour).
  Shader agrandi par le matériel depuis `render.maxStep` (960x540 par défaut) ou le `maxStep` de sa fiche. Shader absent ou qui ne compile pas → mire de secours ;
  dans une playlist il est sauté après un essai. Erreurs dans `logs/shaders.log`. Un réglage changé s'applique tout de suite.
- Garde-fou : 3 plantages en moins de 60 s après le lancement → mode sans échec (shader intégré seul) jusqu'au prochain démarrage ; journal `logs/crash.log`.
- Le rôle de lanceur (HOME) n'est **pas** activé à l'installation. Verrouillage complet (T16) : `scripts/lockdown.sh`, retour arrière `scripts/unlock.sh`, état dans `LOCKDOWN-STATE.md`.

## Commandes (Mac)
| Commande | Rôle |
|---|---|
| `scripts/build.sh app` / `scripts/build.sh test` | APK de debug / tests unitaires JVM |
| `scripts/deploy.sh` | compile, installe avec `-g` (pas de boîte de permission), lance. Ne touche ni au lanceur ni au redémarrage |
| `scripts/check-t1.sh` / `scripts/check-t2.sh` / `scripts/check-t3.sh` | vérifications T1 / T2 / T3 sur la box par ADB Wi-Fi (voir `TESTS.md`, actions de debug `am broadcast` comprises) |
| `scripts/bench.sh [a.frag …]` | coût GPU réel de chaque shader à chaque cran (hors écran, `glFinish`) → `bench/report.md` (ms, classe, cran conseillé) |
| `scripts/push-media.sh` | pousse `media/` (mêmes sous-dossiers que la box) puis relance |
| `scripts/logs.sh` / `scripts/logs.sh crash` | journal en direct / journal des plantages |
| `scripts/lockdown.sh [--dry-run] [--reboot]` / `scripts/unlock.sh [--reboot]` | verrouille la box (lecteur seul, toutes les touches sans effet hors 0000) / la remet comme avant (T16, `TESTS.md`) |
| `scripts/check-t16.sh [status boot front combo keys A-B longpress]` | vérifications de la box verrouillée |
| `scripts/soak.sh [reboots savekill settings files nonet safemode bootvideo bootupload]` | plug and play sur la box verrouillée : chaque cas revient seul à une image (T13, `TESTS.md`) |
| `scripts/make-test-video.sh` | vidéo de test 1080p30 → `media/videos/loop.mp4` |

Box : ADB Wi-Fi `192.168.1.50:5555` (variable `BOX`), adb trouvé dans `~/Claude/tools/` (voir `scripts/lib-adb.sh`).
Shaders : style Shadertoy `mainImage`, uniforms `iResolution`, `iTime` (secondes dans la boucle), `iPhase` (0 à 1 sur la boucle), `iFrame`, `iNoise` (bruit 64x64).
Fiche `.json` facultative à côté du `.frag` : `title`, `loopSeconds` (60 par défaut), `filter` (`nearest`/`linear`), `maxStep`. Intégrés : `shaders/`.
**Mali-450 = fp16 partout** : mouvements par `iPhase`, pas de `fract(sin(x) * 43758.5453)`, pas d'égalité entre flottants (PLAN.md 5.1 et 12).

## Sortie AV / CRT (à vérifier sur ta box, je n'ai pas pu le tester)
- Le câble TRRS 3,5 mm → 3 RCA varie : si pas d'image sur la jaune, essayer la fiche rouge ou blanche (ou un autre câble).
- Sur ces boîtiers, la sortie composite est en général choisie dans les réglages d'affichage/résolution du firmware (modes CVBS 480i/576i). Selon la version, il faut parfois débrancher le HDMI. Cela dépend de ton firmware : à confirmer au premier essai.
- Pour le CRT : profil de sortie `output.profile` (tâche T14).

## À tester plus tard (Jérôme)
1. Image sur le CRT en AV avec l'app (sinon problème de câble/mode, pas de code).
2. Raccord de la boucle vidéo (la vidéo de test a un compteur).
