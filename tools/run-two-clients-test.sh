#!/usr/bin/env bash
# Test de bout en bout avec de VRAIS clients Minecraft (Fabric, comptes hors ligne « Alice », « Bruno » et « Chloé »),
# chacun dans son propre jeu et son propre écran virtuel, plus un ancien client simulé (mod sans messagerie pair-à-pair),
# sur le relais local (wrangler dev). Vérifie la messagerie pair-à-pair 0.14 : direct en ligne (texte, « écrit… », lu,
# photo), file locale (B hors ligne puis de retour), copie chiffrée du relais (A parti avant le retour de B), groupe à
# trois, refus d'un non-ami, ancien client qui reçoit toujours, mode sombre, écran d'accueil.
# Le cloud bloque l'UDP vers Internet : la liaison directe passe par 127.0.0.1 (MCPHONE_P2P_LOOPBACK).
# TRIO=0 pour ne lancer que deux clients (sans le groupe). Captures : build/duo/. Journaux : build/duo/*.log
set -e
cd "$(dirname "$0")/.."
ROOT=$(pwd)
[ -d /usr/lib/jvm/java-25-openjdk-amd64 ] && export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64
export PATH=$JAVA_HOME/bin:$PATH
TRIO=${TRIO:-1}
SYNC=/tmp/mcduo
OUT=build/duo
rm -rf "$SYNC" "$OUT" /tmp/mcduo-run
mkdir -p "$SYNC" "$OUT" /tmp/mcduo-run/A /tmp/mcduo-run/B /tmp/mcduo-run/C
[ "$TRIO" = 1 ] && touch "$SYNC/trio"
# Écrans virtuels restés d'un lancement interrompu (sinon « Xvfb failed to start »).
for d in 101 102 103; do pkill -f "Xvfb :$d " 2>/dev/null || true; rm -f /tmp/.X$d-lock /tmp/.X11-unix/X$d; done

# 1. Classes du mod et du test, configuration de lancement (fichier d'arguments de Loom).
./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} :fabric:classes :fabric:gametestClasses :fabric:configureClientLaunch -q --no-daemon > "$OUT/gradle.log" 2>&1 || { tail -30 "$OUT/gradle.log"; exit 1; }
ARGS=fabric/build/loom-cache/argFiles/runClientGameTest
if [ ! -f "$ARGS" ]; then
  echo "Premier lancement : création du fichier d'arguments…"
  MCPHONE_ONLY=none xvfb-run -a -s "-screen 0 1280x720x24 +extension GLX" ./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} :fabric:runClientGameTest --no-daemon -q >> "$OUT/gradle.log" 2>&1 || true
fi

# 2. Relais local (état neuf) et ancien client.
(cd backend && npx wrangler dev --var ALLOW_OFFLINE:1 --port 8787 --ip 127.0.0.1 --persist-to /tmp/mcduo-run/relay > "$ROOT/$OUT/relay.log" 2>&1 &)
for i in $(seq 1 40); do sleep 2; curl -s 127.0.0.1:8787/ >/dev/null && break; done
node tools/old-client.mjs ws://127.0.0.1:8787/ws "$SYNC/old-number.txt" "$SYNC/old.log" "$SYNC" > "$OUT/old-client.log" 2>&1 &
OLD=$!

# 3. Les jeux, en parallèle.
launch() { # rôle pseudo écran
  local role=$1 name=$2 disp=$3
  cp -f fabric/build/run/clientGameTest/options.txt /tmp/mcduo-run/$role/ 2>/dev/null || true
  (cd /tmp/mcduo-run/$role && MCPHONE_ROLE=$role MCPHONE_SYNC=$SYNC MCPHONE_ONLY=duo MCPHONE_RELAY=ws://127.0.0.1:8787/ws MCPHONE_OFFLINE=1 \
    MCPHONE_P2P_LOOPBACK=1 LIBGL_ALWAYS_SOFTWARE=1 xvfb-run -n $disp -s "-screen 0 1280x720x24 +extension GLX" \
    java -Xmx2G -Dfabric.client.gametest -Dfabric.client.gametest.testModResourcesPath=$ROOT/fabric/src/gametest/resources \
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
ROLES="A B"
if [ "$TRIO" = 1 ]; then
  sleep 5
  launch C Chloe 103 &
  PC=$!
  ROLES="A B C"
fi
STATUS=0
wait $PA || STATUS=1
wait $PB || STATUS=1
[ "$TRIO" = 1 ] && { wait $PC || STATUS=1; }
kill $OLD 2>/dev/null || true
pkill -f "wrangler dev" || true

# 4. Résultats.
for r in $ROLES; do
  for f in /tmp/mcduo-run/$r/screenshots/ecran/*.png; do [ -f "$f" ] && cp "$f" "$OUT/ecran-$(basename "$f")"; done
  for f in /tmp/mcduo-run/$r/screenshots/*.png; do [ -f "$f" ] && cp "$f" "$OUT/jeu-$r-$(basename "$f")"; done
done
cp -f "$SYNC/old.log" "$OUT/old.log" 2>/dev/null || true
grep -h "\[mcphone-duo\]" "$OUT"/client-*.log | sed 's/.*\[STDOUT\]: //' || true
ok=1
for r in $ROLES; do
  grep -q "\[mcphone-duo\] $r OK" "$OUT/client-$r.log" || { echo "ÉCHEC : client $r"; grep -m5 -A3 "AssertionError\|Exception in\|TimeoutException" "$OUT/client-$r.log"; ok=0; }
done
grep -q ": \[Photo\]" "$OUT/old.log" && echo "Ancien client : la photo est arrivée en texte « [Photo] »" || { echo "ÉCHEC : l'ancien client n'a pas reçu « [Photo] »"; ok=0; }
grep -q "ERREUR : type 0.14" "$OUT/old.log" && { echo "ÉCHEC : l'ancien client a reçu un type 0.14"; ok=0; } || echo "Ancien client : aucun type 0.14 reçu"
echo "$(ls "$OUT"/ecran-*.png 2>/dev/null | wc -l) captures dans $OUT"
[ $ok = 1 ] && echo "TEST À PLUSIEURS CLIENTS : OK" || { echo "TEST À PLUSIEURS CLIENTS : ÉCHEC"; exit 1; }
