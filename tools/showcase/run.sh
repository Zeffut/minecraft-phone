#!/usr/bin/env bash
# Captures Modrinth : relais local (wrangler dev, base neuve) + bots amis + 2 VRAIS clients Fabric sous Xvfb
# (A = joueur filmé en 1920x1080, B = « Steve » pour l'appel vidéo). Résultats dans build/showcase/.
set -e
cd "$(dirname "$0")/../.."
ROOT=$PWD
OUT=$ROOT/build/showcase
export SC=/tmp/sc
rm -rf "$OUT" "$SC" /tmp/relay-sc && mkdir -p "$OUT" "$SC"
export JAVA_HOME=${MCPHONE_JAVA:-/usr/lib/jvm/java-25-openjdk-amd64}

# Commande exacte du client de test (sans le lancer).
cat > "$OUT/dump.gradle" <<'G'
allprojects {
  tasks.withType(JavaExec).configureEach { t ->
    t.doFirst {
      def out = System.getenv("DUMP_DIR")
      new File(out, "jvm.txt").text = t.allJvmArgs.findAll { !it.startsWith("@") }.join("\n")
      new File(out, "cp.txt").text = t.classpath.files.join(":")
      new File(out, "main.txt").text = t.mainClass.get()
      throw new StopExecutionException()
    }
  }
}
G
DUMP_DIR="$OUT" ./gradlew -q -I "$OUT/dump.gradle" :fabric:runClientGameTest > "$OUT/gradle.log" 2>&1 || { tail -30 "$OUT/gradle.log"; exit 1; }

# Relais local + bots.
(cd backend && npx wrangler dev --var ALLOW_OFFLINE:1 --port 8788 --ip 127.0.0.1 --persist-to /tmp/relay-sc > "$OUT/relay.log" 2>&1 &)
for i in $(seq 1 40); do sleep 2; curl -s 127.0.0.1:8788/ >/dev/null && break; done
mkdir -p /tmp/scbots && cp tools/showcase/bots.mjs /tmp/scbots/ && ln -sfn "$ROOT/backend/node_modules" /tmp/scbots/node_modules
node /tmp/scbots/bots.mjs ws://127.0.0.1:8788/ws > "$OUT/bots.log" 2>&1 &
BOTS=$!

# « Musique du PC » : faux playerctl (même chemin de code que sur un vrai Linux avec Spotify).
mkdir -p /tmp/scbin
python3 tools/showcase/cover.py "$SC/cover.png"
cat > /tmp/scbin/playerctl <<P
#!/bin/sh
[ "\$1" = "--version" ] && { echo v2.4.1; exit 0; }
[ "\$1" = "metadata" ] || exit 0
pos=\$(( (\$(date +%s) % 200 + 60) * 1000000 ))
printf 'Playing\037spotify\037Sakura Sunset\037Lofi Blocks\037Chill Builds\037%s\037%s\037file://$SC/cover.png\n' \$pos 214000000
P
chmod +x /tmp/scbin/playerctl

Xvfb :78 -screen 0 1920x1080x24 +extension GLX > "$OUT/xvfb.log" 2>&1 &
XPID=$!
sleep 2
mapfile -t JVM < "$OUT/jvm.txt"
pids=()
for role in B A; do
  name=$([ $role = A ] && echo Zeffut || echo Steve)
  w=$([ $role = A ] && echo 1920 || echo 960); h=$([ $role = A ] && echo 1080 || echo 540)
  dir="$OUT/$role"; mkdir -p "$dir"
  echo "lang:${MCPHONE_SC_LANG:-en_us}" > "$dir/options.txt"
  (cd "$dir" && PATH=/tmp/scbin:$PATH DISPLAY=:78 LIBGL_ALWAYS_SOFTWARE=1 MCPHONE_ONLY=showcase MCPHONE_SC_ROLE=$role \
     MCPHONE_SC_W=$w MCPHONE_SC_H=$h MCPHONE_RELAY=ws://127.0.0.1:8788/ws MCPHONE_OFFLINE=1 \
     "$JAVA_HOME/bin/java" -Xmx3G "${JVM[@]}" -cp "$(cat "$OUT/cp.txt")" "$(cat "$OUT/main.txt")" --username $name > "$OUT/$role.log" 2>&1) &
  pids+=($!)
  sleep 25
done
fail=0
for p in "${pids[@]}"; do wait $p || fail=1; done
kill $XPID $BOTS 2>/dev/null || true
pkill -f "port 8788" || true
grep -h "mcphone-sc" "$OUT"/A.log "$OUT"/B.log | grep -v '^\s*$' | tail -80
exit $fail
