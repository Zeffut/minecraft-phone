#!/usr/bin/env bash
# Lance le test visuel Fabric en headless (Xvfb) et assemble les captures dans build/visual-sheet.png
set -e
cd "$(dirname "$0")/.."
export LIBGL_ALWAYS_SOFTWARE=1
rm -rf fabric/build/run/clientGameTest/screenshots
xvfb-run -a -s "-screen 0 1280x720x24 +extension GLX" ./gradlew ${MCPHONE_MC:+-Pmc=$MCPHONE_MC} :fabric:runClientGameTest --no-daemon --no-parallel -q > build-visual.log 2>&1 || { tail -40 build-visual.log; exit 1; }
python3 - <<'PY'
from PIL import Image
import glob
fs=sorted(glob.glob('fabric/build/run/clientGameTest/screenshots/*.png'))
ims=[Image.open(f).convert('RGB') for f in fs]
w,h=ims[0].size; tw,th=w*2//3,h*2//3
sheet=Image.new('RGB',(tw*3,th*((len(ims)+2)//3)),'white')
for i,im in enumerate(ims): sheet.paste(im.resize((tw,th)),((i%3)*tw,(i//3)*th))
sheet.save('build/visual-sheet.png'); print(len(ims),'captures')
PY
