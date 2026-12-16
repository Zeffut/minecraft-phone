#!/usr/bin/env bash
# Test de bout en bout de la mise à jour automatique (Linux, headless) :
#  1. compile une « nouvelle » version 0.99.0 du mod et la sert avec une fausse liste de releases GitHub ;
#  2. lance le jeu avec un faux dossier mods contenant l'« ancien » jar ;
#  3. le mod doit télécharger le jar fabric +mc de la bonne version du jeu (pas le neoforge, pas une autre version) ;
#  4. à la fermeture du jeu, le processus de remplacement doit supprimer l'ancien jar et installer le nouveau.
set -e
cd "$(dirname "$0")/.."
T=/tmp/mcphone-update-test
rm -rf "$T"; mkdir -p "$T/srv" "$T/mods"
MC=$(grep '^minecraft_version=' gradle.properties | cut -d= -f2)
./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} :fabric:build :neoforge:build -x test -q -Pmod_version=0.99.0
cp "fabric/build/libs/mcphone-fabric-0.99.0+mc$MC.jar" "$T/srv/"
cp "neoforge/build/libs/mcphone-neoforge-0.99.0+mc$MC.jar" "$T/srv/"
cp "fabric/build/libs/mcphone-fabric-0.99.0+mc$MC.jar" "$T/srv/mcphone-fabric-0.99.0+mc1.0.jar" # autre version du jeu : à ignorer
./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} :fabric:build -x test -q
cp "fabric/build/libs/mcphone-fabric-$(grep '^mod_version=' gradle.properties | cut -d= -f2)+mc$MC.jar" "$T/mods/"
OLD=$(ls "$T/mods")
# Copie désactivée laissée par un launcher type OneClient : le mod doit la retirer au démarrage.
cp "$T/mods/$OLD" "$T/mods/mcphone-fabric-0.1.0+mc$MC.jar.disabled"
python3 - "$T/srv" "$MC" <<'PY'
import json, os, sys
d, mc = sys.argv[1], sys.argv[2]
def asset(n): return {"name": n, "size": os.path.getsize(os.path.join(d, n)), "browser_download_url": "http://127.0.0.1:8765/" + n}
rels = [
  {"tag_name": "v0.99.0", "draft": False, "prerelease": True, "assets": [asset(n) for n in sorted(os.listdir(d)) if n.endswith(".jar")]},
  {"tag_name": "v0.5.0", "draft": False, "prerelease": True, "assets": []},
  {"tag_name": "v9.9.9", "draft": True, "prerelease": False, "assets": [asset("mcphone-fabric-0.99.0+mc%s.jar" % mc)]},
]
json.dump(rels, open(os.path.join(d, "releases.json"), "w"))
PY
# Serveur volontairement lent (~250 Ko/s) pour voir la fenêtre de progression avancer.
cat > "$T/slow.py" <<'PY'
import http.server, time, sys, os
class H(http.server.SimpleHTTPRequestHandler):
    def copyfile(self, src, dst):
        while True:
            b = src.read(16384)
            if not b: break
            dst.write(b); dst.flush(); time.sleep(0.06)
os.chdir(sys.argv[1])
http.server.ThreadingHTTPServer(("127.0.0.1", 8765), H).serve_forever()
PY
python3 "$T/slow.py" "$T/srv" > "$T/http.log" 2>&1 &
sleep 1
export MCPHONE_ONLY=update MCPHONE_UPDATE_URL=http://127.0.0.1:8765/releases.json MCPHONE_UPDATE_SELF="$T/mods/$OLD"
bash tools/run-visual-test.sh > "$T/game.log" 2>&1 || true
pkill -f "slow.py" || true
grep -h "mcphone-update\]" fabric/build/run/clientGameTest/logs/latest.log || true
for i in $(seq 1 30); do [ -f "$T/mods/mcphone-fabric-0.99.0+mc$MC.jar" ] && break; sleep 1; done
echo "--- dossier mods après fermeture du jeu :"; ls "$T/mods"
echo "--- journal :"; cat fabric/build/run/clientGameTest/config/mcphone/update/update.log 2>/dev/null || true
[ -f fabric/build/run/clientGameTest/config/mcphone/update/swapper/fr/zeffut/mcphone/update/Swapper.class ] && echo "--- programme de remplacement lancé hors du jar : oui"
echo "--- téléchargé :"; grep -o '"GET [^"]*' "$T/http.log" | sort | uniq
mkdir -p build && cp fabric/build/run/clientGameTest/screenshots/*update-*.png build/ 2>/dev/null || true
[ ! -f "$T/mods/$OLD" ] && [ -f "$T/mods/mcphone-fabric-0.99.0+mc$MC.jar" ] && [ "$(ls "$T/mods" | wc -l)" = 1 ] && echo "MISE A JOUR OK" || { echo "ECHEC"; exit 1; }
