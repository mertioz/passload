#!/usr/bin/env bash
set -euo pipefail

ios_dir=$(cd -- "$(dirname -- "$0")" && pwd)
repo=$(dirname -- "$ios_dir")
engine="$ios_dir/Generated/Engine"
languages="$ios_dir/Generated/Languages"
mkdir -p "$engine" "$languages"

cp "$repo"/src/Passload.Core/Locales/*.json "$languages"
cp "$repo"/docs/recevoir/{language.js,locales.json,wire.js,pipe.js,socket-meeting.js} "$engine"
cp "$repo/src/Passload.Core/Peer/host.js" "$engine/host.js"
cp "$repo/android/app/src/main/assets/engine/index.html" "$engine/index.html"
cp "$ios_dir/engine/bridge.js" "$engine/bridge.js"

cd "$ios_dir"
xcodegen generate
