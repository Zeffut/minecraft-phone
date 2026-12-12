# Page Modrinth : tout ce qu'il faut pour la remplir

Tout est prêt à copier-coller dans le formulaire Modrinth (modrinth.com > Créer un projet). Les captures (interface en anglais) ont été prises en jeu sur la v0.15 avec de vrais clients (voir `tools/showcase/`).

## 1. Création du projet

| Champ | Valeur |
|---|---|
| Nom | Minecraft Phone |
| URL (slug) | `minecraft-phone` |
| Type | Mod |
| Visibilité | Publique (ou Brouillon pour relire avant) |
| Résumé (FR) | Un vrai smartphone dans la main de ton joueur : messages, appels, appels vidéo, photos, musique, banque. 100 % client. |
| Résumé (EN, conseillé) | A real smartphone in your player's hand: messages, calls, video calls, photos, music, banking. 100% client-side. |

Le résumé est limité à 256 caractères ; les deux versions passent.

## 2. Description

- Captures en anglais : prends `description-en.md`.

- `description-en.md` (conseillé : Modrinth est surtout anglophone) ou `description-fr.md`.
- L'image en haut pointe vers `main` sur GitHub : elle s'affichera une fois ce dossier fusionné dans `main`. Sinon, remplace le lien par celui de l'image une fois envoyée dans la galerie Modrinth.

## 3. Icône et bannière

- Icône : `icone-512.png`
- Image mise en avant de la galerie : `galerie/01-visuel-principal-1920x1080.jpg` (cocher « Featured »)
- `banniere-1920x640.png` : en-tête possible pour la description, ou pour CurseForge / Discord

## 4. Paramètres

| Champ | Valeur |
|---|---|
| Catégories principales | Social, Utility |
| Catégories secondaires | Decoration, Game Mechanics |
| Côté client | Requis |
| Côté serveur | Non pris en charge (aucune installation serveur) |
| Licence | All Rights Reserved (ARR) — comme `gradle.properties` |
| Code source | https://github.com/Zeffut/minecraft-phone |
| Signaler un bug | https://github.com/Zeffut/minecraft-phone/issues |
| Discord / Wiki | à remplir si tu en as |

## 5. Galerie (dans cet ordre, titres en anglais)

| # | Fichier | Title | Description |
|---|---|---|---|
| 1 | 01-visuel-principal-1920x1080.jpg | Minecraft Phone | A real smartphone in your player's hand (featured image) |
| 2 | 02-hero-coucher-de-soleil.jpg | In your hand | Take out your phone at sunset, the world keeps going around you |
| 3 | 03-main-messages-conversation.jpg | Messages | Photos taken in game, reactions and read receipts |
| 4 | 04-main-facetime.jpg | Video Call | See what your friend sees in their game, live |
| 5 | 05-zoom-messages-groupe.jpg | Group chats | Group conversations with typing indicator and reactions |
| 6 | 06-zoom-amis.jpg | Friends | Friend requests, skin heads, online status |
| 7 | 07-main-appareil-photo.jpg | Camera | Live viewfinder, zoom, Portrait and Pano |
| 8 | 08-zoom-musique-ensemble.jpg | Listen together | The same music with your friends, in sync |
| 9 | 09-zoom-musique-sur-le-pc.jpg | Music from your PC | Shows and controls Spotify or your browser |
| 10 | 10-main-banque.jpg | MineBank | Emerald balance and transfers between friends |
| 11 | 11-jeu-ile-musique.jpg | The island | Calls and music at the top of the screen, phone put away |
| 12 | 12-zoom-centre-controle.jpg | Control Center | Music, Do Not Disturb, quick settings |
| 13 | 13-zoom-sombre-messages.jpg | Dark mode | The whole phone in dark mode |
| 14 | 14-zoom-gps.jpg | GPS | World map and waypoints |
| 15 | 15-f5-dos.jpg | Third person | Other players see your phone |
| 16 | 16-zoom-reglages-confidentialite.jpg | Privacy | Nothing without mutual friendship, plus extra settings |

Toutes les autres captures (61, en 1920x1080) sont dans `captures/`, et les écrans du téléphone seuls dans `ecrans/`.

## 6. Fichiers de version

Pour chaque version du mod, **un jar par version du jeu et par chargeur** (26.1, 26.2, 26.3, 26.4 × Fabric, NeoForge = 8 fichiers), **compilés avec `-Pstore=true`** (mise à jour automatique désactivée : les stores n'acceptent pas un mod qui se remplace tout seul). Les jars des releases GitHub, eux, se mettent à jour tout seuls : ne pas les envoyer sur Modrinth.

Compiler les 8 : `modrinth/build-store-jars.sh` (résultat dans `build/store-jars/`). Une seule version du jeu : `./gradlew clean build -x test -Pmc=26.4 -Pstore=true`.

| | Fabric | NeoForge |
|---|---|---|
| Fichier | mcphone-fabric-X.Y.Z+mc26.4.jar | mcphone-neoforge-X.Y.Z+mc26.4.jar |
| Nom de version | Minecraft Phone X.Y.Z (Fabric 26.4) | Minecraft Phone X.Y.Z (NeoForge 26.4) |
| Numéro de version | X.Y.Z+mc26.4-fabric | X.Y.Z+mc26.4-neoforge |
| Canal | Beta | Beta |
| Chargeur | Fabric | NeoForge |
| Versions du jeu | celle du jar (26.1.x, 26.2, 26.3 ou 26.4) | idem |
| Dépendances | Fabric API (requise), Mod Menu (optionnelle) | aucune |
| Changelog | `changelog.md` (à compléter avec les nouveautés) | idem |

## 7. Avant de publier

- Le projet passe en revue chez Modrinth avant d'être visible. Envoie bien les jars `store`.
- La connexion au relais en ligne est à signaler dans la description si l'équipe de revue le demande (déjà expliquée dans « 100 % côté client »).
- Les captures montrent des données de démonstration (amis, messages, soldes).
