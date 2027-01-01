#!/bin/zsh
# Renders the Tauri player effects to PNG without a browser: the shipping GLSL and
# the shipping effect models, driven by a synthetic song, composited onto mock
# player screens. Output lands in .build/out (macOS only: it uses the system OpenGL).
set -e
HERE=${0:A:h}
B=$HERE/.build
cd $HERE/../..
mkdir -p $B/js $B/out
[[ -x $B/glrender ]] || xcrun clang -O2 $HERE/glrender.c -framework OpenGL -o $B/glrender
npx --no-install esbuild web/src/effects/effectModels.ts --bundle --format=esm --outfile=$B/js/effectModels.js --log-level=warning
npx --no-install esbuild web/src/effects/stageLightsShader.ts web/src/effects/discFxShader.ts --bundle --format=esm --outdir=$B/js --log-level=warning
node -e "
const fs = require('fs');
Promise.all([import('$B/js/stageLightsShader.js'), import('$B/js/discFxShader.js')]).then(([stage, disc]) => {
  fs.writeFileSync('$B/stage.glsl', stage.STAGE_LIGHTS_FRAGMENT);
  fs.writeFileSync('$B/disc.glsl', disc.DISC_FX_FRAGMENT);
});"
find $B/out -type f -delete
python3 $HERE/cover.py
node $HERE/scenes.mjs 2> >(grep -v "^warn: uniform\|UNSUPPORTED" >&2)
python3 $HERE/compose.py
echo "Previews in $B/out"
