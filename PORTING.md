# Porter un look vers la box HK1 Max (GLES 2.0, Mali-450)

Guide court pour un agent. Source : `PLAN.md` sections 5 et 12, `HWTEST.md`. Aucune box nécessaire pour les étapes 1 à 4.

## Contrat du shader
Fichier `shaders/<nom>.frag`, style Shadertoy : `void mainImage(out vec4 o, in vec2 p)` (p = `gl_FragCoord`, en pixels du cran). L'app ajoute devant :
```glsl
precision mediump float;
uniform vec3 iResolution;   // largeur, hauteur du cran, 1.0
uniform float iTime;        // secondes dans la boucle (repart à 0)
uniform float iPhase;       // 0 à 1 sur la boucle, calculé en fp32 côté Kotlin
uniform float iFrame;
uniform sampler2D iNoise;   // 64x64 RGBA de bruit, répété (arrive avec T2)
```
et derrière : `void main(){ ... mainImage(c, gl_FragCoord.xy); gl_FragColor = vec4(c.rgb, 1.0); }`. Ne rien déclarer de tout cela. Alpha ignoré. Un fichier avec son propre `void main()` est pris tel quel.

Fiche `.json` facultative, même nom (`eb-giygas.json`) : `{"title": "Giygas", "loopSeconds": 60, "filter": "nearest", "maxStep": 0.0167}`. `loopSeconds` : durée de la boucle (défaut 60) ; `filter` : `nearest` ou `linear` à l'affichage ; `maxStep` : pas (s) du bouton Step. **Aucun preset** : une variante = un fichier `.frag` de plus.

## Règles (5.1, durcies par T0)
1. fp16 partout dans le fragment (`highp` compile mais est ignoré). Pas de `iTime` brut dans un `sin` : tout mouvement = `iPhase` × nombre **entier** de cycles (boucle sans raccord). `iTime` à 60 s a un pas de 0,03 s.
2. Pas de `fract(sin(x) * 43758.5453)` (donne du noir). Hasard : `iNoise` ou hash à petites constantes (voir `shaders/crt-noise.frag`).
3. Pas d'égalité exacte entre flottants (`mod(x,3.0) == 1.0` jamais vrai) : `step`, `abs(a-b) < eps`.
4. Ce qui ne dépend pas du pixel (rotations, positions) vient d'uniforms calculés en Kotlin ; coordonnées par `varying` depuis le vertex shader (highp).
5. Boucles à bornes constantes ; ni opérations sur les bits, ni `%` entier, ni `texture()` (c'est `texture2D`), ni tableaux initialisés, ni `dFdx`/`fwidth` sans l'extension `OES_standard_derivatives`.
6. Pas de cible flottante (feedback en RGBA8 seulement), pas de lecture de texture dans le vertex shader.
7. Jamais de shader en 1080p natif (16,9 ms même pour un dégradé).

## Budget (5.2) et crans mesurés (section 12)
| Élément | Limite |
|---|---|
| Boucle par pixel | 8 tours (16 si `heavy`) |
| `sin`/`cos`/`pow`/`exp`/`atan` par pixel | 4 |
| Lectures de texture | 2, non dépendantes |
| Bruit en couches | 2 octaves, par `iNoise` |
| Longueur | environ 80 lignes |

Mesures T0 : 2D simple 5,2 ms en 960x540 → **60 i/s à 960x540**. 2D moyen (~14 trig) 11 ms en 640x360 (23 ms en 960x540) → **60 i/s à 640x360**, 480x270 pour plus chargé. Raymarching 48 pas : 29 ms en 320x180 → 30 i/s au mieux, à éviter. 60 i/s demande ~12 ms de GPU, 30 i/s ~28 ms. Classes : `light` 60 i/s à 960x540 ; `medium` 60 i/s à 640x360 ; `heavy` 480x270 ou moins, ou 30 i/s. Entrée dans la banque : `light` ou `medium`, ou `heavy` accepté à l'œil par Jérôme. Texte et PNG par-dessus sont gratuits.

## Étapes (5.3)
1. Lire `looks/<nom>/<vN>/master.glsl` et le preset (lecture seule).
2. Écrire l'idée en 3 lignes : ce qui fait reconnaître le look. On porte l'idée, pas le code.
3. Réécrire en `mainImage` selon les règles et le budget ; chaque preset retenu = un `.frag` à part, valeurs en dur.
4. Ouvrir `tools/preview/index.html` dans Chrome (double-clic), glisser le `.frag` (et son `.json`), choisir le cran, activer « fp16 hint », saut à la phase 0 et 1 (doivent être identiques), comparer à une image du look d'origine. **Chrome sur Mac calcule en pleine précision** : l'aperçu ne montre pas les défauts fp16.
5. Mesurer sur la box (`scripts/bench.sh <nom>`), classer, corriger si `heavy`. La capture d'écran sur la box est obligatoire (seul endroit où l'on voit la précision).

## Banque retenue (5.0) et cran visé
| Look d'origine | Devient | Type | Cran visé |
|---|---|---|---|
| earthbound-psi (presets retenus) | `eb-giygas`, `eb-kraken`, `eb-starman`… | frag | 640x360 (480x270 si chargé) |
| gng-lava-cavern | `lava-cavern` | frag | 640x360 |
| cv-castle-approach | `castle-night` | frag | 640x360 |
| rp-demo (sans texte 3D) | `demo-tunnel`, `demo-plasma`, `demo-copper`… | frag | 960x540 (simple) |
| mode7-drive | `mode7-drive` | frag | 960x540 si peu de trig, sinon 640x360 |
| ss-starfield | `starfield` (vrais points) | scene | T11, géométrie |
| ss-mystify | `mystify` (vraies lignes) | scene | T11, géométrie |
Retirés : dune-dither, corner-bounce. Refusés : voir 5.0. Pas de 3D par raymarching (lot T12 annulé).

## Exemple conforme (`shaders/plasma.frag`, light, 960x540)
```glsl
// Simple plasma, one loop = 60 s: motion from iPhase (0 to 1) with whole cycles, fp16-safe.
void mainImage(out vec4 o, in vec2 p){
    vec2 uv = (p - 0.5 * iResolution.xy) / iResolution.y;
    float a = iPhase * 6.2831853;
    float v = sin(uv.x * 8.0 + a * 6.0) + sin(uv.y * 8.0 + a * 4.0)
            + sin((uv.x + uv.y) * 6.0 + a * 2.0);
    o = vec4(0.5 + 0.5 * sin(vec3(v, v + 2.1, v + 4.2)), 1.0);
}
```
Hash sans grande constante : `shaders/crt-noise.frag`. Fond par défaut : `shaders/default.frag`.

## Notes du pilote (eb-giygas, 10/11)
Premier portage (`shaders/eb-giygas.frag`, earthbound-psi v2 preset giygas). Lacunes du guide constatées, à trancher :
- **`maxStep`** : le guide dit « pas (s) du bouton Step » (`0.0167`), les fiches existantes écrivent un cran (`"320x180"`, `"960x540"`). Le pilote suit les fiches (`"640x360"`) ; corriger l'une ou l'autre.
- **Précision des coordonnées de texture** : en fp16, une uv entre 0,5 et 1 n'a que 1/2048 de pas, soit 1/32 de texel de `iNoise` ; un bruit agrandi (1 texel = 80 pixels) sort en marches et en grésillement. Règle : garder les coordonnées en texels petites (|c| < 20, uv < 0,35) ; ne pas « replier » par `fract(c / 64.0) * 64.0` (même perte), et un repli sur moins de 64 texels fait une couture. Un fond qui défile sans fin devra replier sur 64 texels pile.
- **Valeurs par image sans uniform** : la règle 4 renvoie à des uniforms Kotlin, mais le contrat n'en fournit aucun par shader ; le pilote calcule ses balancements par pixel. Sinus parabolique sans appel trig, période 1, C1 : `float ps(float u){ float t = 2.0 * fract(u) - 1.0; return 4.0 * t * (abs(t) - 1.0); }` (≈ sin 2πu à 6 % près) ; 0 appel `sin` dans le pilote.
- **Bruit lissé en une lecture** : `iNoise` est-il bien filtré `linear` ? (dit par `noise-clouds.frag`, pas par ce guide). Le pilote en dépend : position de texel lissée (`f*f*(3-2f)`) pour supprimer les plis droits des bandes.
- **« Non dépendantes »** : préciser que des coordonnées calculées sont permises, seule l'uv tirée d'une autre lecture est interdite (le domain warp de l'original, bruit sur bruit, a donc été remplacé par un warp en sinus).
- **Voir le fp16 sans box** : l'aperçu Chrome ne le montre pas ; le pilote a été réglé avec une émulation CPU du shader (Node, `Math.f16round` à chaque opération, script jetable non commité) : écart fp16/fp32 de 4,6 % de pixels, bords de bande seulement. Un outil `tools/emu16` réutilisable vaudrait la peine pour les portages suivants.

## Mesure sur la box du pilote eb-giygas (2026-11-10)

- `maxStep` est le cran de rendu maximal (`"320x180"`, `"480x270"`, `"640x360"`, `"960x540"`), pas une durée.
- `eb-giygas.frag` compile et tourne sur la box. Intervalle moyen entre images : 31 ms en 640x360 (32 i/s), 17,1 ms en 480x270 (58 i/s), 16,7 ms en 320x180 (60 i/s, aucune image manquée).
- Le shader dessine sur une grille de pixels SNES qui suit la résolution : l'image est la même en 320x180 qu'en 640x360. Sa fiche est donc à `"maxStep": "320x180"`.
- Règle pour les looks pixel art : viser 320x180 (ou 480x270) comme cran natif, filtre `nearest`. La box agrandit sans flou (vu sur la télé).
- Repère de coût : 15 faux sinus + 2 lectures de texture par pixel = trop pour 640x360, bon pour 320x180.
