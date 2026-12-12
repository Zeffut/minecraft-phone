# Page Modrinth : tout ce qu'il faut pour la remplir

Tout est prêt à copier-coller dans le formulaire Modrinth (modrinth.com > Créer un projet). Les captures ont été prises en jeu sur la v0.14 avec de vrais clients (voir `tools/showcase/`).

## 1. Création du projet

| Champ | Valeur |
|---|---|
| Nom | Minecraft Phone |
| URL (slug) | `minecraft-phone` |
| Type | Mod |
| Visibilité | Publique (ou Brouillon pour relire avant) |
| Résumé (FR) | Un vrai smartphone dans la main de ton joueur : messages, appels, FaceTime, photos, musique, banque. 100 % client. |
| Résumé (EN, conseillé) | A real smartphone in your player's hand: messages, calls, FaceTime, photos, music, banking. 100% client-side. |

Le résumé est limité à 256 caractères ; les deux versions passent.

## 2. Description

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

## 5. Galerie (dans cet ordre)

| # | Fichier | Titre | Description |
|---|---|---|---|
| 1 | 01-visuel-principal-1920x1080.jpg | Minecraft Phone | Un vrai smartphone dans la main de ton joueur (image mise en avant) |
| 2 | 02-hero-coucher-de-soleil.jpg | En main | Le téléphone sorti au coucher du soleil, le monde continue autour |
| 3 | 03-main-messages-conversation.jpg | Messages | Photos prises en jeu, réactions et accusés de lecture |
| 4 | 04-main-facetime.jpg | FaceTime | Tu vois ce que voit ton ami dans son jeu, en direct |
| 5 | 05-zoom-messages-groupe.jpg | Groupes | Discussions de groupe avec « écrit… » et réactions |
| 6 | 06-zoom-amis.jpg | Amis | Demandes d'ami, têtes de skin, point vert en ligne |
| 7 | 07-main-appareil-photo.jpg | Appareil photo | Viseur en direct, zoom, Portrait et Pano |
| 8 | 08-zoom-musique-ensemble.jpg | Écoute en groupe | La même musique avec tes amis, synchronisée |
| 9 | 09-zoom-musique-sur-le-pc.jpg | Musique du PC | Affiche et pilote Spotify ou ton navigateur |
| 10 | 10-main-banque.jpg | MineBanque | Solde en émeraudes et virements entre amis |
| 11 | 11-jeu-ile-musique.jpg | L'île | Appel ou musique en haut de l'écran, téléphone rangé |
| 12 | 12-zoom-centre-controle.jpg | Centre de contrôle | Musique, Ne pas déranger, réglages rapides |
| 13 | 13-zoom-sombre-messages.jpg | Mode sombre | Tout le téléphone en mode sombre |
| 14 | 14-zoom-gps.jpg | GPS | Carte du monde et repères |
| 15 | 15-f5-dos.jpg | Vue F5 | Les autres joueurs voient ton téléphone |
| 16 | 16-zoom-reglages-confidentialite.jpg | Confidentialité | Rien sans amitié réciproque, et des réglages en plus |

Toutes les autres captures (61, en 1920x1080) sont dans `captures/`, et les écrans du téléphone seuls dans `ecrans/`.

## 6. Version 0.14.1

Deux fichiers à envoyer, **compilés avec `-Pstore=true`** (mise à jour automatique désactivée : les stores n'acceptent pas un mod qui se remplace tout seul). Les jars des releases GitHub, eux, se mettent à jour tout seuls : ne pas les envoyer sur Modrinth.

| | Fabric | NeoForge |
|---|---|---|
| Fichier | mcphone-fabric-0.14.1+mc26.3.jar | mcphone-neoforge-0.14.1+mc26.3.jar |
| Nom de version | Minecraft Phone 0.14.1 (Fabric) | Minecraft Phone 0.14.1 (NeoForge) |
| Numéro de version | 0.14.1+mc26.3-fabric | 0.14.1+mc26.3-neoforge |
| Canal | Beta | Beta |
| Chargeur | Fabric | NeoForge |
| Versions du jeu | 26.3 | 26.3 |
| Dépendances | Fabric API (requise), Mod Menu (optionnelle) | aucune |
| Changelog | `changelog-0.14.1.md` | `changelog-0.14.1.md` |

Recompiler : `./gradlew build -x test -Pstore=true` (jars dans `fabric/build/libs` et `neoforge/build/libs`).

## 7. Avant de publier

- Le projet passe en revue chez Modrinth avant d'être visible. Envoie bien les jars `store`.
- La connexion au relais en ligne est à signaler dans la description si l'équipe de revue le demande (déjà expliquée dans « 100 % côté client »).
- Les captures montrent des données de démonstration (amis, messages, soldes).
