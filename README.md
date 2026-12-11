# Minecraft Phone

Un téléphone façon iPhone (DA « Verre ») tenu dans la main du joueur, pour Minecraft **26.1.x** sur **Fabric** et **NeoForge**.

## Ce que fait cette version (0.3.0)
- Touche **Sortir / ranger le téléphone** (flèche du haut par défaut, modifiable dans *Options › Commandes › Téléphone*), animation façon GTA, mouvements réalistes, bras du joueur.
- **Clic droit** (ou flèche du bas) : le téléphone vient au centre et devient **interactif** : on clique directement sur l'écran avec la souris, molette / glisser pour défiler, clavier pour écrire, Échap pour revenir (puis baisser le téléphone).
- Écran HD dessiné en direct (DA « Verre », police Inter), écran d'accueil, notifications, mode sombre.
- Apps qui marchent partout (solo et n'importe quel serveur, 100 % client) :
  - **Caméra** : viseur en direct (le monde, sans le téléphone ni l'interface), photos portrait / paysage dans `screenshots/mcphone/`.
  - **Galerie** : photos du téléphone et captures F2, plein écran, suppression, photo en fond d'écran.
  - **GPS** : carte du terrain autour du joueur (3 zooms), biome, coordonnées, repères enregistrés par monde avec distance et direction.
  - **Musique** : tous les disques du jeu en « écouteurs », lecture aléatoire / en boucle, la musique continue téléphone rangé.
  - **Notes**, **Calculette**, **Météo** (temps, heure du jeu, phase de lune), **Réglages** (6 fonds d'écran, mode sombre, heure réelle / du jeu, sons, volume).
- À venir : Téléphone, Messages, FaceTime, Contacts, Social, Banque (relais en ligne).

Données locales : `config/mcphone/phone.json`.

## Structure
- `common/` : tout le code partagé (rendu, animation, physique, mixins), uniquement des classes vanilla.
- `fabric/` : point d'entrée Fabric (touche + tick) et test visuel automatisé.
- `neoforge/` : point d'entrée NeoForge.
- `tools/gen_phone_texture.py` : génère la texture du téléphone, `tools/gen_ui_assets.py` : icônes, pictogrammes et fonds d'écran (`pip install cairosvg pillow`).
- `common/.../client/ui` : moteur d'interface (Java2D -> texture dynamique), `client/apps` : les apps.

## Compiler
Java 25 requis.
```
./gradlew build
```
Jars : `fabric/build/libs/` et `neoforge/build/libs/`.

## Lancer en dev
```
./gradlew :fabric:runClient
./gradlew :neoforge:runClient
```
Test visuel (captures d'écran automatiques, vrais clics souris et saisie clavier, Fabric) : `tools/run-visual-test.sh`
(captures dans `fabric/build/run/clientGameTest/screenshots/`).

## Réglages rapides
Position / taille du téléphone et du bras : constantes en tête de `PhoneRenderer`.
Force des mouvements : `PhoneMotion`. Durées d'animation : `PhoneState`.
