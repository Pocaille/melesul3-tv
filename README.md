# MELESUL3.TV — an old TV box turned into a plug-and-play shader & media player

[Français plus bas](#français) · [Portfolio page](https://jeromelebel.com/outils/#melesul3-tv)

![The box at the Gros Joueurs festival](docs/images/box.jpg)

A hardware-upcycling project: an old, low-end Android TV box (HK1 Max, RK3318, Android 9) headed for the recycling bin is turned into a **plug-and-play standalone media & shader player**. Plug it into a screen, a CRT television, or a pocket projector and it boots straight into locked kiosk mode — **automatically resuming the last played shader or video** with no keyboard, no mouse, and zero intervention.

While the built-in shader gallery leans into crisp retro & procedural looks (including the procedural `eb-*` series inspired by EarthBound), **the box is not lo-fi only**: it plays modern HD photos, videos, and text overlays just as easily, and you can update everything on site in seconds straight from a phone browser via the built-in QR-code web uploader.

Field-tested for signage and visual loops at the **GrosJoueurs Festival** (Montreal) and paired with a micro projector for custom installations.

## What it does

- **Plug-and-play & automatic resume** — boots straight into locked kiosk mode and automatically resumes the last played shader or video with zero intervention.
- **Easy on-site phone upload (QR code)** — scan the on-screen QR code with any phone to open the built-in web tool and drop in new **photos, videos, shaders, texts, or fonts**; the box plays them immediately with no reboot.
- **Live procedural shaders** — 21 real-time Shadertoy-format backgrounds tuned for a low-end GPU (Mali-450, half precision), including the procedural `eb-*` EarthBound-inspired tributes.
- **Modern videos & photos** — loop, playlist, or shuffled playback with smooth fades.
- **Text overlays** — lists of lines (quotes, signage, aphorisms) shown at an adjustable interval, with text-free pauses.
- **Remote-control menu** — PIN-protected retro OSD menu (default `0000`, change it!) for background, shader, video, volume, text, output, and Wi-Fi settings.
- **Locked kiosk mode** — "player only": the remote does nothing outside the PIN. Safe mode after repeated crashes.
- **Outputs** — HDMI, or AV composite to a CRT television.

| QR screen | Remote menu |
|---|---|
| ![QR](docs/images/qr.png) | ![Menu](docs/images/menu.png) |

![Shader library](docs/images/shaders-gallery.jpg)

## Quick start

Requirements: an Android box on your Wi-Fi with ADB enabled, JDK 17, Android SDK.

```sh
BOX=192.168.1.50 scripts/deploy.sh        # build, install, launch
scripts/push-media.sh                      # push media/ (shaders, videos, images, texts, fonts)
scripts/lockdown.sh --dry-run              # preview kiosk mode; scripts/unlock.sh to undo
```

Then open the address shown by the QR screen. The REST API is documented in [`API.md`](API.md).

## Writing a shader

Shadertoy style `mainImage`, with `iResolution`, `iTime`, `iPhase` (0→1 over the loop), `iFrame`, `iNoise`. The Mali-450 is half-precision everywhere: drive motion with `iPhase`, avoid `fract(sin(x)*43758.5453)` and float equality. See [`PORTING.md`](PORTING.md).

## Docs

[`MANUEL.md`](MANUEL.md) · [`API.md`](API.md) · [`PORTING.md`](PORTING.md) · [`PLAN.md`](PLAN.md) · [`TESTS.md`](TESTS.md) · [`HWTEST.md`](HWTEST.md) · [`docs/DEVELOPER-NOTES.md`](docs/DEVELOPER-NOTES.md) (French, detailed commands)

## License

[MIT License](LICENSE). Fonts: SIL OFL (see `app/src/main/assets/LICENSES.md`).

---

## Français

Un projet de récupération de vieux matériel : une vieille boîte TV Android bas de gamme (HK1 Max) destinée au recyclage est transformée en **lecteur autonome plug-and-play** de shaders, vidéos, photos et textes en surimpression. On la branche sur un écran, une télé cathodique ou un micro projecteur, et elle démarre toute seule en mode kiosque en **reprenant exactement sur le dernier shader ou la dernière vidéo**, sans clavier, sans souris et sans aucune intervention.

Même si la bibliothèque de 21 shaders intégrés inclut des looks rétro et procéduraux (dont la série `eb-*` inspirée d'EarthBound), **la boîte ne se limite pas au lo-fi** : elle lit tout aussi bien des photos et vidéos HD modernes, et se met à jour en quelques secondes sur place en scannant son code QR avec un cellulaire pour téléverser de nouveaux fichiers via l'outil web intégré — sans redémarrage.

Déployée sur le terrain au **Festival GrosJoueurs** (signalisation et boucles visuelles) ainsi que sur micro projecteur pour des projections sur mesure.

Fonctions : démarrage plug-and-play avec reprise automatique, téléversement facile depuis un téléphone par code QR (photos, vidéos, shaders, textes, polices), 21 shaders GLSL temps réel, vidéos et images en boucle ou aléatoire, menu rétro à la télécommande protégé par NIP (défaut `0000`, à changer), mode kiosque verrouillé, sortie HDMI ou AV (CRT).

Installation : voir « Quick start » ci-dessus ; notes détaillées en français dans [`docs/DEVELOPER-NOTES.md`](docs/DEVELOPER-NOTES.md).
