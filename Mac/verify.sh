#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
res="$PWD/黎明界助手.app/Contents/Resources"
jar="$res/mac.jar"
(cd "$res/models/r3_v3_a128_b128_dist4_s45" && shasum -a 256 -c SHA256SUMS.txt)
"$res/Visual" --test
check=$(mktemp -d "$PWD/.build/local.XXXXXX")
swiftc -module-cache-path .build/SwiftCache Mac/ChannelInput.swift Mac/tests/InputCheck.swift -o "$check/InputCheck"
"$check/InputCheck"
.build/jdk/Contents/Home/bin/javac -proc:none -cp "$jar:$res/app/*" -d "$check" Mac/tests/*.java
"$res/runtime/bin/java" -cp "$check:$jar:$res/app/*" BatchCheck
"$res/runtime/bin/java" -cp "$check:$jar:$res/app/*" RosterCheck
"$res/runtime/bin/java" -cp "$check:$jar:$res/app/*" ReleaseCheck "$check"
offline=("$res/runtime/bin/java" -Xmx1536m -Djava.awt.headless=true "-Duser.home=$check" "-Dskiko.library.path=$res/native" "-Donnxruntime.native.path=$res/native" "-Dandroidx.sqlite.driver.bundled.path=$res/native" "-Dlimingjie.nn.bundle=$res/models/r3_v3_a128_b128_dist4_s45" -cp "$check:$jar:$res/app/*")
"${offline[@]}" PerformanceCheck
for scenario in reject idle active weighted large; do
    if [ "$scenario" = large ]; then "$check/InputCheck" --fixture; fi |
    "${offline[@]}" ChannelCheck "$check/$scenario" "$scenario"
done
exec "${offline[@]}" Main "$check/data" /usr/bin/false
