#!/usr/bin/env bash
# Deux vrais clients Minecraft (Fabric, headless sous Xvfb) qui s'appellent à travers un relais local (wrangler dev).
# Résultats dans build/duo/ : journaux, WAV de ce que chaque client entend, captures, planche, analyse audio.
# Options : DUO_CHAOS="perte%,gigue_ms" (réseau dégradé simulé côté client), DUO_SKIP_BUILD=1.
set -e
cd "$(dirname "$0")/.."
ROOT=$PWD
OUT=$ROOT/build/duo
SYNC=/tmp/duo
A=/tmp/duoA
B=/tmp/duoB
rm -rf "$OUT" "$SYNC"; mkdir -p "$OUT" "$SYNC"


if [ -z "$DUO_SKIP_BUILD" ]; then
  ./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} :fabric:compileGametestJava --no-daemon -q > "$OUT/build.log" 2>&1 || { tail -30 "$OUT/build.log"; exit 1; }
fi
# Deuxième copie du projet : chaque client a son propre dossier de jeu (et Gradle ses verrous).
# Deux copies du projet : chaque client a son propre dossier de jeu (et Gradle ses verrous) ; on peut continuer à coder pendant le test.
for d in "$A" "$B"; do mkdir -p "$d"; rsync -a --delete --exclude .git --exclude 'fabric/build/run' --exclude 'neoforge/build' --exclude '/build/' --exclude 'backend/.wrangler' "$ROOT/" "$d/"; done

# Relais lancé depuis la copie A (wrangler recharge à chaque modification du fichier : on peut coder pendant le test).
pkill -f "wrangler dev" || true
(cd "$A/backend" && npx wrangler dev --var ALLOW_OFFLINE:1 --port 8787 --ip 127.0.0.1 > "$OUT/relay.log" 2>&1 &)
for i in $(seq 1 40); do sleep 2; curl -s 127.0.0.1:8787/ >/dev/null && break; done
export MCPHONE_DUO_PHASES=${DUO_PHASES:-12345} MCPHONE_ONLY=duo MCPHONE_DIRECT_LOOPBACK=1 LIBGL_ALWAYS_SOFTWARE=1 MCPHONE_RELAY=ws://127.0.0.1:8787/ws MCPHONE_OFFLINE=1 MCPHONE_DUO_DIR=$SYNC MCPHONE_CHAOS=${DUO_CHAOS:-}
for d in "$A" "$B"; do rm -rf "$d/fabric/build/run/clientGameTest/screenshots"; done

( cd "$A" && MCPHONE_DUO=caller MCPHONE_NAME=Caller MCPHONE_FAKE_MIC=440 MCPHONE_RX_WAV="$OUT/caller-entend-{n}.wav" \
  xvfb-run -a -s "-screen 0 1280x720x24 +extension GLX" ./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} :fabric:runClientGameTest --no-daemon --no-parallel -q > "$OUT/caller.out" 2>&1 ) &
PA=$!
sleep 20
( cd "$B" && MCPHONE_DUO=callee MCPHONE_NAME=Callee MCPHONE_FAKE_MIC=660 MCPHONE_RX_WAV="$OUT/callee-entend-{n}.wav" \
  xvfb-run -a -s "-screen 0 1280x720x24 +extension GLX" ./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} :fabric:runClientGameTest --no-daemon --no-parallel -q > "$OUT/callee.out" 2>&1 ) &
PB=$!
RA=0; RB=0
wait $PA || RA=$?
wait $PB || RB=$?
pkill -f "wrangler dev" || true

cp "$A"/fabric/build/run/clientGameTest/screenshots/*duo-*.png "$OUT/" 2>/dev/null || true
cp "$B"/fabric/build/run/clientGameTest/screenshots/*duo-*.png "$OUT/" 2>/dev/null || true
cp "$SYNC"/*.log "$OUT/" 2>/dev/null || true
cat "$OUT"/caller.log "$OUT"/callee.log 2>/dev/null
grep -h "AssertionError\|Exception in\|FAILED" "$OUT/caller.out" "$OUT/callee.out" | head -20 || true
python3 tools/analyze-duo.py "$OUT" || true
echo "codes : caller=$RA callee=$RB"
[ $RA -eq 0 ] && [ $RB -eq 0 ]
