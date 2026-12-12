#!/usr/bin/env bash
# Test de bout en bout avec DEUX vrais clients Minecraft (Fabric, comptes hors ligne « Alice » et « Bruno »), chacun
# dans son propre jeu et son propre écran virtuel, plus un ancien client simulé (mod < 0.13), sur le relais local.
# Vérifie : SMS, « écrit… », accusé de lecture, photo (reçue, dans la galerie), réaction, téléchargement manuel,
# groupe, photo reçue en texte par l'ancien client, message en attente d'acceptation, mode sombre.
# Captures : build/duo/ (écran du téléphone « ecran-… » et jeu entier « jeu-… »). Journaux : build/duo/*.log
set -e
cd "$(dirname "$0")/.."
ROOT=$(pwd)
# Java 25 obligatoire (le java par défaut peut être plus ancien).
[ -d /usr/lib/jvm/java-25-openjdk-amd64 ] && export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64
export PATH=$JAVA_HOME/bin:$PATH
SYNC=/tmp/mcduo
OUT=build/duo
rm -rf "$SYNC" "$OUT" /tmp/mcduo-run
mkdir -p "$SYNC" "$OUT" /tmp/mcduo-run/A /tmp/mcduo-run/B

# 1. Classes du mod et du test, configuration de lancement (fichier d'arguments de Loom).
./gradlew :fabric:classes :fabric:gametestClasses :fabric:configureClientLaunch -q --no-daemon > "$OUT/gradle.log" 2>&1 || { tail -30 "$OUT/gradle.log"; exit 1; }
ARGS=fabric/build/loom-cache/argFiles/runClientGameTest
if [ ! -f "$ARGS" ]; then
  echo "Premier lancement : création du fichier d'arguments…"
  MCPHONE_ONLY=none xvfb-run -a -s "-screen 0 1280x720x24 +extension GLX" ./gradlew :fabric:runClientGameTest --no-daemon -q >> "$OUT/gradle.log" 2>&1 || true
fi

# 2. Relais local (état neuf) et ancien client.
(cd backend && npx wrangler dev --var ALLOW_OFFLINE:1 --port 8787 --ip 127.0.0.1 --persist-to /tmp/mcduo-run/relay > "$ROOT/$OUT/relay.log" 2>&1 &)
for i in $(seq 1 40); do sleep 2; curl -s 127.0.0.1:8787/ >/dev/null && break; done
node tools/old-client.mjs ws://127.0.0.1:8787/ws "$SYNC/old-number.txt" "$SYNC/old.log" > "$OUT/old-client.log" 2>&1 &
OLD=$!

# 3. Les deux jeux, en parallèle.
launch() { # rôle pseudo écran
  local role=$1 name=$2 disp=$3
  cp -f fabric/build/run/clientGameTest/options.txt /tmp/mcduo-run/$role/ 2>/dev/null || true
  (cd /tmp/mcduo-run/$role && MCPHONE_ROLE=$role MCPHONE_SYNC=$SYNC MCPHONE_ONLY=duo MCPHONE_RELAY=ws://127.0.0.1:8787/ws MCPHONE_OFFLINE=1 \
    LIBGL_ALWAYS_SOFTWARE=1 xvfb-run -n $disp -s "-screen 0 1280x720x24 +extension GLX" \
    java -Dfabric.client.gametest -Dfabric.client.gametest.testModResourcesPath=$ROOT/fabric/src/gametest/resources \
      -Dfabric.dli.config=$ROOT/.gradle/loom-cache/projects/fabric/launch.cfg -Dfabric.dli.env=client \
      -Dfabric.dli.main=net.fabricmc.loader.impl.launch.knot.KnotClient @$ROOT/$ARGS -XX:StackShadowPages=32 \
      --sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED -Dfile.encoding=UTF-8 \
      net.fabricmc.devlaunchinjector.Main --username $name > "$ROOT/$OUT/client-$role.log" 2>&1)
}
launch A Alice 101 &
PA=$!
sleep 5
launch B Bruno 102 &
PB=$!
STATUS=0
wait $PA || STATUS=1
wait $PB || STATUS=1
kill $OLD 2>/dev/null || true
pkill -f "wrangler dev" || true

# 4. Résultats.
for r in A B; do
  for f in /tmp/mcduo-run/$r/screenshots/ecran/*.png; do [ -f "$f" ] && cp "$f" "$OUT/ecran-$(basename "$f")"; done
  for f in /tmp/mcduo-run/$r/screenshots/*.png; do [ -f "$f" ] && cp "$f" "$OUT/jeu-$r-$(basename "$f")"; done
done
cp -f "$SYNC/old.log" "$OUT/old.log" 2>/dev/null || true
grep -h "\[mcphone-duo\]" "$OUT"/client-*.log | sed 's/.*\[STDOUT\]: //' || true
ok=1
grep -q "\[mcphone-duo\] A OK" "$OUT/client-A.log" || { echo "ÉCHEC : client A"; grep -m5 -A3 "AssertionError\|Exception in\|TimeoutException" "$OUT/client-A.log"; ok=0; }
grep -q "\[mcphone-duo\] B OK" "$OUT/client-B.log" || { echo "ÉCHEC : client B"; grep -m5 -A3 "AssertionError\|Exception in\|TimeoutException" "$OUT/client-B.log"; ok=0; }
grep -q ": \[Photo\]" "$OUT/old.log" && echo "Ancien client : la photo est arrivée en texte « [Photo] »" || { echo "ÉCHEC : l'ancien client n'a pas reçu « [Photo] »"; ok=0; }
echo "$(ls "$OUT"/ecran-*.png 2>/dev/null | wc -l) captures dans $OUT"
[ $ok = 1 ] && echo "TEST À DEUX CLIENTS : OK" || { echo "TEST À DEUX CLIENTS : ÉCHEC"; exit 1; }
