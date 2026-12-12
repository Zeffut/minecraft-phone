#!/usr/bin/env bash
# Test à plusieurs VRAIS clients : relais local (wrangler dev, base neuve) + 2 clients Fabric lancés en parallèle
# sous Xvfb (rôles A et B, PhoneFriendsTest). Captures dans build/friends/<rôle>/screenshots, journaux dans build/friends/<rôle>.log.
set -e
cd "$(dirname "$0")/.."
ROOT=$PWD
OUT=$ROOT/build/friends
rm -rf "$OUT" /tmp/mp /tmp/relay-friends && mkdir -p "$OUT" /tmp/mp
export JAVA_HOME=${MCPHONE_JAVA:-/usr/lib/jvm/java-25-openjdk-amd64}

# 1) Compilation + ligne de commande exacte du client de test (sans le lancer).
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
DUMP_DIR="$OUT" ./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} -q -I "$OUT/dump.gradle" :fabric:runClientGameTest > "$OUT/gradle.log" 2>&1 || { tail -30 "$OUT/gradle.log"; exit 1; }

# 2) Relais local.
(cd backend && npx wrangler dev --var ALLOW_OFFLINE:1 --port 8788 --ip 127.0.0.1 --persist-to /tmp/relay-friends > "$OUT/relay.log" 2>&1 &)
for i in $(seq 1 40); do sleep 2; curl -s 127.0.0.1:8788/ >/dev/null && break; done

# 3) Deux clients, chacun dans son dossier de jeu, sur le même serveur X virtuel.
Xvfb :77 -screen 0 1280x720x24 +extension GLX > "$OUT/xvfb.log" 2>&1 &
XPID=$!
sleep 2
mapfile -t JVM < "$OUT/jvm.txt"
pids=()
for role in A B; do
  name=$([ $role = A ] && echo Ann || echo Ben)
  dir="$OUT/$role"; mkdir -p "$dir"; echo "eula=true" > "$dir/eula.txt"
  (cd "$dir" && DISPLAY=:77 LIBGL_ALWAYS_SOFTWARE=1 MCPHONE_ROLE=$role MCPHONE_ONLY=friends MCPHONE_SYNC=/tmp/mp \
     MCPHONE_RELAY=ws://127.0.0.1:8788/ws MCPHONE_OFFLINE=1 \
     "$JAVA_HOME/bin/java" -Xmx2G "${JVM[@]}" -cp "$(cat "$OUT/cp.txt")" "$(cat "$OUT/main.txt")" --username $name > "$OUT/$role.log" 2>&1) &
  pids+=($!)
  sleep 20
done
fail=0
for p in "${pids[@]}"; do wait $p || fail=1; done
kill $XPID 2>/dev/null || true
pkill -f "port 8788" || true
grep -h "mcphone-friends" "$OUT"/A.log "$OUT"/B.log || true
for role in A B; do grep -q "\[mcphone-friends $role\] TERMINÉ OK" "$OUT/$role.log" || { echo "ÉCHEC rôle $role"; grep -iE "AssertionError|Exception" "$OUT/$role.log" | head -5; fail=1; }; done
exit $fail
