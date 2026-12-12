#!/usr/bin/env bash
# Compile les jars Modrinth/CurseForge (sans mise à jour auto) pour toutes les versions du jeu de versions/ci.txt.
# Résultat : build/store-jars/mcphone-<loader>-<version>+mc<jeu>.jar
set -euo pipefail
cd "$(dirname "$0")/.."
out=build/store-jars; rm -rf "$out"; mkdir -p "$out"
for mc in $(grep -v '^#' versions/ci.txt | tr -d '\r'); do
  ./gradlew clean build -x test -Pmc="$mc" -Pstore=true
  cp fabric/build/libs/mcphone-*.jar neoforge/build/libs/mcphone-*.jar "$out"/
done
ls -1 "$out"
