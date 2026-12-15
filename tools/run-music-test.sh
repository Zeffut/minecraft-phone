#!/usr/bin/env bash
# Test de l'app Musique avec deux VRAIS clients Fabric en parallèle (xvfb) + relais local :
# l'hôte joue un son perso et lance une écoute en groupe, l'invité la rejoint et doit rester synchronisé.
set -e
cd "$(dirname "$0")/.."
ROOT=$(pwd)
export LIBGL_ALWAYS_SOFTWARE=1
rm -rf /tmp/mcphone-music; mkdir -p /tmp/mcphone-music
AUDIO="/tmp/mcphone-music-test/Testeur - Balade de test.mp3"
mkdir -p /tmp/mcphone-music-test
[ -f "$AUDIO" ] || ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=440:duration=45" -f lavfi -i "sine=frequency=554:duration=45" \
  -filter_complex amerge -ac 2 -metadata title="Balade de test" -metadata artist="Testeur" -c:a libmp3lame -b:a 128k "$AUDIO"
# Son du PC : sortie PulseAudio fictive qui joue une tonalité 440 Hz (capturée par l'hôte avec parec).
pulseaudio --kill 2>/dev/null || true
pulseaudio -D --exit-idle-time=-1 -n --load="module-null-sink sink_name=mcphone" --load="module-native-protocol-unix" 2>/dev/null
sleep 1; pactl set-default-sink mcphone
[ -f /tmp/tone440.wav ] || ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=440:duration=900" -ac 2 -ar 48000 /tmp/tone440.wav
[ -f /tmp/tone1000.wav ] || ffmpeg -loglevel error -y -f lavfi -i "sine=frequency=1000:duration=900" -ac 2 -ar 48000 /tmp/tone1000.wav
# La musique (440 Hz) et un « Discord » (1000 Hz) jouent en même temps : seul le flux de l'appli de musique doit partir.
paplay --client-name=musique /tmp/tone440.wav & TONE=$!
paplay --client-name=discord /tmp/tone1000.wav & NOISE=$!
export MCPHONE_FAKE_PC_APP=musique
# Le jeu lui-même ne sort aucun son (sinon il se mélangerait à la tonalité).
export ALSOFT_DRIVERS=null MCPHONE_FAKE_PC=1 MCPHONE_ONLY=music
pkill -f "wrangler dev" || true
(cd backend && npx wrangler dev --var ALLOW_OFFLINE:1 --port 8787 --ip 127.0.0.1 > ../build-relay.log 2>&1 &)
for i in $(seq 1 40); do sleep 2; curl -s 127.0.0.1:8787/ >/dev/null && break; done
./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} :fabric:downloadAssets -q # une seule fois (les deux clients partagent le cache)
# 2e copie du projet pour le 2e client (dossier de jeu séparé, gradle indépendant).
G=/tmp/mcphone-guest
rm -rf "$G"; mkdir -p "$G"
tar -C "$ROOT" --exclude=./fabric/build/run --exclude=./neoforge/build --exclude=./backend/node_modules --exclude='./build-*.log' -cf - . | tar -C "$G" -xf -
export MCPHONE_RELAY=ws://127.0.0.1:8787/ws MCPHONE_OFFLINE=1 MCPHONE_TEST_AUDIO="$AUDIO"
rm -rf fabric/build/run/clientGameTest/screenshots "$G/fabric/build/run/clientGameTest/screenshots"
(MCPHONE_MUSIC_ROLE=host MCPHONE_MC_NAME=Hote xvfb-run -a -s "-screen 0 1280x720x24 +extension GLX" ./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} :fabric:runClientGameTest --no-daemon --no-parallel -q > build-music-host.log 2>&1; echo $? > /tmp/mcphone-music/host-exit) &
H=$!
(cd "$G" && MCPHONE_MUSIC_ROLE=guest MCPHONE_MC_NAME=Invite xvfb-run -a -s "-screen 0 1280x720x24 +extension GLX" ./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} :fabric:runClientGameTest --no-daemon --no-parallel -q > "$ROOT/build-music-guest.log" 2>&1; echo $? > /tmp/mcphone-music/guest-exit) &
GP=$!
wait $H $GP
grep -h "\[mcphone-music" build-music-host.log build-music-guest.log || true
echo "host exit $(cat /tmp/mcphone-music/host-exit), guest exit $(cat /tmp/mcphone-music/guest-exit)"
python3 - "$ROOT" "$G" <<'PY'
from PIL import Image
import glob, sys
fs=sorted(glob.glob(sys.argv[1]+'/fabric/build/run/clientGameTest/screenshots/*music-*.png'))+sorted(glob.glob(sys.argv[2]+'/fabric/build/run/clientGameTest/screenshots/*music-*.png'))
if fs:
    ims=[Image.open(f).convert('RGB') for f in fs]
    w,h=ims[0].size; tw,th=w//2,h//2
    sheet=Image.new('RGB',(tw*3,th*((len(ims)+2)//3)),'white')
    for i,im in enumerate(ims): sheet.paste(im.resize((tw,th)),((i%3)*tw,(i//3)*th))
    sheet.save(sys.argv[1]+'/build/music-sheet.png'); print(len(ims),'captures')
PY
pkill -f "wrangler dev" || true
kill $TONE $NOISE 2>/dev/null || true
