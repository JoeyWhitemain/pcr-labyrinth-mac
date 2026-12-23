#!/bin/bash
# Recreate build dependencies in the project directory on Apple Silicon.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .build/{jdk,native}
cd .build
fetch() {
    local hash
    hash=$(awk -v f="$1" '$2 == f {print $1}' ../Mac/SHA256SUMS)
    [[ ${#hash} -eq 64 ]] || exit 1
    if [[ ! -s "$1" ]]; then
        curl --proto '=https' --proto-redir '=https' -fsSL --retry 2 "$2" -o "$1.part"
        printf '%s  %s\n' "$hash" "$1.part" | shasum -a 256 -c -
        mv "$1.part" "$1"
    fi
    printf '%s  %s\n' "$hash" "$1" | shasum -a 256 -c -
}
fetch src.tgz https://codeload.github.com/Flysky701/LimingjieDesktop/tar.gz/refs/tags/desktop-v2.1.2
archive=LimingjieAssistant-desktop-2.1.2-win-x64.zip
fetch "$archive" "https://github.com/Flysky701/LimingjieDesktop/releases/download/desktop-v2.1.2/$archive"
unzip -qo "$archive" '*/app/*.jar' '*/models/*' '*/licenses/*' '*/LICENSE' '*/THIRD*'
if [ ! -x jdk/Contents/Home/bin/javac ]; then
    fetch jdk.tgz https://corretto.aws/downloads/resources/21.0.13.1.2/amazon-corretto-21.0.13.1.2-macosx-aarch64.tar.gz
    tar -xzf jdk.tgz -C jdk --strip-components=1
fi
if [ ! -x runtime/bin/java ]; then
    jdk/Contents/Home/bin/jlink --add-modules java.desktop,java.logging,java.net.http,java.sql,java.naming,jdk.httpserver,jdk.unsupported,jdk.crypto.ec,jdk.charsets,jdk.localedata,jdk.crypto.cryptoki,jdk.management,java.management,jdk.security.auth --include-locales=en,zh --strip-debug --no-header-files --no-man-pages --compress=zip-6 --output runtime
fi
maven=https://repo.maven.apache.org/maven2
fetch ort.jar "$maven/com/microsoft/onnxruntime/onnxruntime/1.21.0/onnxruntime-1.21.0.jar"
fetch skiko.jar "$maven/org/jetbrains/skiko/skiko-awt-runtime-macos-arm64/0.9.4.2/skiko-awt-runtime-macos-arm64-0.9.4.2.jar"
fetch sqlite.jar https://dl.google.com/dl/android/maven2/androidx/sqlite/sqlite-bundled-jvm/2.5.2/sqlite-bundled-jvm-2.5.2.jar
unzip -qjo ort.jar ai/onnxruntime/native/osx-aarch64/libonnxruntime.dylib ai/onnxruntime/native/osx-aarch64/libonnxruntime4j_jni.dylib -d native
unzip -qjo skiko.jar 'libskiko-macos-arm64.dylib*' -d native
unzip -qjo sqlite.jar natives/osx_arm64/libsqliteJni.dylib -d native
unzip -p LimingjieAssistant/app/app-2*.jar desktop/app.png > icon.png
mkdir -p kotlin
install_jar() {
    fetch "kotlin/$2.jar" "$maven/$1/$2/$3/$2-$3.jar"
}
install_jar org/jetbrains/kotlin kotlin-compiler-embeddable 2.1.20
install_jar org/jetbrains/kotlin kotlin-reflect 1.6.10
install_jar org/jetbrains/intellij/deps trove4j 1.0.20200330
install_jar org/jetbrains/kotlin kotlin-script-runtime 2.1.20
install_jar org/jetbrains/kotlin kotlin-stdlib 2.1.21
install_jar org/jetbrains/kotlinx kotlinx-coroutines-core-jvm 1.10.2
