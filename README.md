# Minecraft Phone

Un téléphone façon iPhone (DA « Verre ») tenu dans la main du joueur, pour Minecraft **26.1.x** sur **Fabric** et **NeoForge**.

## Ce que fait cette version (0.1.0)
- Touche **Sortir / ranger le téléphone** (flèche du haut par défaut, modifiable dans *Options › Commandes › Téléphone*).
- Animation de sortie façon GTA : l'objet tenu descend, puis le téléphone monte avec un léger dépassement ; rangement inverse.
- Mouvements réalistes : inertie quand on tourne la caméra, rebond quand on saute et à l'atterrissage (plus fort après une grosse chute), balancement en marchant, respiration à l'arrêt, position plus basse en sneak.
- Le bras du joueur (avec son skin) tient le téléphone.
- Téléphone en main : viseur et bas du HUD masqués, pas d'attaque / minage / utilisation d'objet.
- Écran : écran d'accueil statique (placeholder), pas encore d'apps.

## Structure
- `common/` : tout le code partagé (rendu, animation, physique, mixins), uniquement des classes vanilla.
- `fabric/` : point d'entrée Fabric (touche + tick) et test visuel automatisé.
- `neoforge/` : point d'entrée NeoForge.
- `tools/gen_phone_texture.py` : génère la texture du téléphone (`pip install cairosvg pillow`).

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
Test visuel (captures d'écran automatiques, Fabric) : `./gradlew :fabric:runClientGameTest`
(captures dans `fabric/build/run/clientGameTest/screenshots/`).

## Réglages rapides
Position / taille du téléphone et du bras : constantes en tête de `PhoneRenderer`.
Force des mouvements : `PhoneMotion`. Durées d'animation : `PhoneState`.
