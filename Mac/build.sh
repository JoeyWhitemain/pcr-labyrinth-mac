#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
dir='黎明界助手.app/Contents'
res="$dir/Resources"
lib=".build/LimingjieAssistant"
bash Mac/compile.sh
bash Mac/visual.sh
swiftc -parse-as-library -module-cache-path .build/SwiftCache Mac/App.swift Mac/ChannelInput.swift Mac/Guilds.swift -o .build/Dawn
mkdir -p "$dir/MacOS" "$res/native" .build/Dawn.iconset
cp Mac/Info.plist "$dir"
cp .build/Dawn "$dir/MacOS/Dawn.next"
mv -f "$dir/MacOS/Dawn.next" "$dir/MacOS/Dawn"
for n in 16 32 128 256 512; do
  sips -z $n $n .build/icon.png --out ".build/Dawn.iconset/icon_${n}x${n}.png" >/dev/null
  sips -z $((n*2)) $((n*2)) .build/icon.png --out ".build/Dawn.iconset/icon_${n}x${n}@2x.png" >/dev/null
done
python3 Mac/icon.py "$res/Dawn.icns"
cp -R "$lib/app" "$lib/models" "$lib/licenses" "$lib/LICENSE" "$lib/THIRD_PARTY_NOTICES.md" "$res/"
if [ ! -x "$res/runtime/bin/java" ]; then cp -R .build/runtime "$res/"; fi
cp .build/native/{libonnxruntime*.dylib,libsqliteJni.dylib,libskiko-macos-arm64.dylib*} "$res/native/"
cp .build/Strategy.json .build/Visual .build/mac.jar "$res/"
adb_path=$(python3 -c 'import os,sys;print(os.path.realpath(sys.argv[1]))' "$(command -v adb)")
cp "$adb_path" "$res/adb"
cp "$(dirname "$adb_path")/NOTICE.txt" "$res/platform-tools-NOTICE.txt"
cp LICENSE "$res/LICENSE-Mac"
cp SOURCES.md "$res/SOURCES-Mac.md"
codesign --force --sign - "黎明界助手.app"
codesign --verify --strict --verbose=2 "黎明界助手.app"
