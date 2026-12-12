#!/usr/bin/env bash
# Test en ligne : relais local (wrangler dev) + faux joueur + client Fabric headless.
set -e
cd "$(dirname "$0")/.."
(cd backend && npx wrangler dev --var ALLOW_OFFLINE:1 --port 8787 --ip 127.0.0.1 > ../build-relay.log 2>&1 &)
for i in $(seq 1 40); do sleep 2; curl -s 127.0.0.1:8787/ >/dev/null && break; done
rm -f /tmp/bot-number.txt
node backend/test/bot.mjs ws://127.0.0.1:8787/ws "${BOT_IMAGE:-/tmp/bot-frame.jpg}" > build-bot.log 2>&1 &
rm -f /tmp/bot2-number.txt
python3 -c "from PIL import Image, ImageOps; im=Image.open('${BOT_IMAGE:-/tmp/bot-frame.jpg}').convert('RGB'); ImageOps.mirror(ImageOps.invert(im)).save('/tmp/bot2-frame.jpg')"
node backend/test/bot.mjs ws://127.0.0.1:8787/ws /tmp/bot2-frame.jpg Alex 6 /tmp/bot2-number.txt 660 > build-bot2.log 2>&1 &
sleep 2
export MCPHONE_RELAY=ws://127.0.0.1:8787/ws MCPHONE_OFFLINE=1
bash tools/run-visual-test.sh || true
pkill -f "test/bot.mjs" || true
pkill -f "wrangler dev" || true
