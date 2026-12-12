#!/usr/bin/env bash
# Test de bout en bout de la mise à jour AU LANCEMENT (comme Essential), Linux headless :
#  1. fausse release 0.99.0 servie en local, faux dossier mods avec l'« ancien » jar ;
#  2. le jeu démarre : avant Minecraft (pre-launch), le mod télécharge la 0.99.0, se ferme tout seul ;
#  3. le programme de remplacement installe la 0.99.0 et relance le jeu à l'identique ;
#  4. le jeu relancé démarre normalement (pas de nouvelle tentative grâce au garde-fou).
set -e
cd "$(dirname "$0")/.."
T=/tmp/mcphone-early-test
RUN=fabric/build/run/clientGameTest
rm -rf "$T"; mkdir -p "$T/srv" "$T/mods"
rm -rf "$RUN/config/mcphone/update"
MC=$(grep '^minecraft_version=' gradle.properties | cut -d= -f2)
./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} :fabric:build -x test -q -Pmod_version=0.99.0
cp "fabric/build/libs/mcphone-fabric-0.99.0+mc$MC.jar" "$T/srv/"
./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} :fabric:build -x test -q
cp "fabric/build/libs/mcphone-fabric-$(grep '^mod_version=' gradle.properties | cut -d= -f2)+mc$MC.jar" "$T/mods/"
OLD=$(ls "$T/mods")
python3 - "$T/srv" <<'PY'
import json, os, sys
d = sys.argv[1]
rels = [{"tag_name": "v0.99.0", "draft": False, "assets": [{"name": n, "size": os.path.getsize(os.path.join(d, n)),
         "browser_download_url": "http://127.0.0.1:8766/" + n} for n in os.listdir(d) if n.endswith(".jar")]}]
json.dump(rels, open(os.path.join(d, "releases.json"), "w"))
PY
(cd "$T/srv" && python3 -m http.server 8766 --bind 127.0.0.1 > "$T/http.log" 2>&1 &)
Xvfb :77 -screen 0 1280x720x24 +extension GLX > /dev/null 2>&1 &
XV=$!
sleep 1
export DISPLAY=:77 LIBGL_ALWAYS_SOFTWARE=1 MCPHONE_ONLY=update
export MCPHONE_UPDATE_URL=http://127.0.0.1:8766/releases.json MCPHONE_UPDATE_SELF="$T/mods/$OLD" MCPHONE_UPDATE_EXPECT=READY
START=$(date +%s)
./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} :fabric:runClientGameTest --no-daemon --no-parallel -q > "$T/first.log" 2>&1 || true
echo "--- 1er lancement terminé en $(( $(date +%s) - START )) s"
grep -h "mcphone-update" "$RUN/logs/latest.log" | head -5 || true
# Attente de la relance puis de la fin du jeu relancé.
for i in $(seq 1 60); do grep -q "jeu relancé" "$RUN/config/mcphone/update/update.log" 2>/dev/null && break; sleep 1; done
sleep 5
for i in $(seq 1 400); do pgrep -f "KnotClient|net.fabricmc.devlaunchinjector" > /dev/null || break; sleep 1; done
echo "--- journal de mise à jour :"; cat "$RUN/config/mcphone/update/update.log" || true
echo "--- jeu relancé :"; grep -h "mcphone-update\|Mise à jour au lancement" "$RUN/logs/latest.log" | head -5 || true
echo "--- dossier mods :"; ls "$T/mods"
pkill -f "http.server 8766" || true; kill $XV || true
[ ! -f "$T/mods/$OLD" ] && [ -f "$T/mods/mcphone-fabric-0.99.0+mc$MC.jar" ] && grep -q "jeu relancé" "$RUN/config/mcphone/update/update.log" \
  && [ "$(grep -c "avec relance" "$RUN/config/mcphone/update/update.log")" = 1 ] && grep -q "mcphone-update] READY" "$RUN/logs/latest.log" && echo "MISE A JOUR AU LANCEMENT OK" || { echo "ECHEC"; exit 1; }
