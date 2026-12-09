# Alias des polices système

Aucun fichier de police n’est embarqué ni téléchargé pour T4. Ces alias utilisent les polices déjà
fournies par Android ; l’APK ne les redistribue pas. Leurs licences restent dans la distribution système.

Seule police embarquée : `PressStart2P-Regular.ttf` (OFL 1.1, `OFL-PressStart2P.txt`), réservée au menu
télécommande 0000 (T7b) ; voir `../LICENSES.md`. Elle ne sert pas aux textes en surimpression ci-dessous.

| Réglage | Famille Android | Style |
|---|---|---|
| `builtin:pixel` | `monospace` | Gras (repli système pour la police pixel demandée ; aucune police bitmap) |
| `builtin:mono` / `builtin:monospace` | `monospace` | Normal |
| `builtin:bold` / `builtin:heavy` / `builtin:grasse` / `builtin:sans-serif-black` | `sans-serif-black` | Normal |
| `builtin:default` / `builtin:sans-serif` | Sans empattement par défaut | Normal |
| `builtin:serif` | Avec empattement du système | Normal |

Un nom de fichier `.ttf` ou `.otf` sélectionne `/sdcard/MediaPlayer/fonts/<nom>`. Le propriétaire fournit
ce fichier et sa licence. Un fichier absent, illisible ou invalide utilise la police système par défaut ;
l’erreur figure dans `/sdcard/MediaPlayer/logs/overlay.log` et logcat.
