#!/bin/bash
set -eu
cd "$(dirname "$0")/.."
export JAVA_HOME="$PWD/.build/jdk/Contents/Home"
# Avoid shipping abandoned classes from previous incremental builds.
if [[ -d .build/classes ]]; then mv .build/classes "$(mktemp -d .build/previous.XXXXXX)/classes"; fi
mkdir -p .build/classes
if [[ -d .build/kclasses ]]; then mv .build/kclasses "$(mktemp -d .build/previous.XXXXXX)/kclasses"; fi
mkdir -p .build/kclasses
deps=$(printf '%s:' .build/kotlin/kotlin-stdlib.jar .build/kotlin/kotlinx-coroutines-core-jvm.jar .build/LimingjieAssistant/app/core-2.1.2-*.jar .build/LimingjieAssistant/app/annotations-*.jar)
deps+=$(printf '%s:' .build/LimingjieAssistant/app/device-2.1.2-*.jar)
if [ ! -s .build/kotlin/kotlinx-coroutines-core-jvm.jar ]; then bash Mac/prepare.sh; fi
"$JAVA_HOME/bin/java" -cp '.build/kotlin/*:.build/LimingjieAssistant/app/*' org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -jvm-target 21 -module-name macbatch \
    -classpath "${deps%:}" -d .build/kclasses Mac/compileOnly/*.kt Mac/LabyrinthBatchController.kt Mac/LabyrinthBossTabReceipt.kt Mac/TransitionCapture.kt
for module in core device; do
    files=(Mac/engine/Labyrinth*.kt)
    if [[ "$module" = device ]]; then files=(Mac/engine/{ScreenCapturer,AdbServerClient}.kt); fi
    "$JAVA_HOME/bin/java" -cp '.build/kotlin/*:.build/LimingjieAssistant/app/*' org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
        -no-stdlib -no-reflect -jvm-target 21 -module-name "$module" \
        -classpath "${deps%:}" -d .build/classes "${files[@]}"
done
cp .build/kclasses/TransitionCapture*.class .build/classes/
"$JAVA_HOME/bin/javac" -proc:none -cp '.build/kotlin/*' -d .build/kclasses Mac/compileOnly/*.java
"$JAVA_HOME/bin/java" -cp '.build/kclasses:.build/kotlin/*' PerformanceAdapter .build/LimingjieAssistant/app/core-2.1.2-*.jar .build/LimingjieAssistant/app/device-2.1.2-*.jar
"$JAVA_HOME/bin/java" -cp '.build/kclasses:.build/kotlin/*' SettlementAdapter .build/LimingjieAssistant/app/core-2.1.2-*.jar
"$JAVA_HOME/bin/java" -cp '.build/kclasses:.build/kotlin/*' RecognitionAdapter .build/LimingjieAssistant/app/core-2.1.2-*.jar
batch=com/landosol/toolbox/labyrinth/batch
mkdir -p ".build/classes/$batch"
cp .build/kclasses/"$batch"/LabyrinthBatchController*.class ".build/classes/$batch/"
cp .build/kclasses/"${batch%/*}"/LabyrinthBossTabReceipt*.class ".build/classes/${batch%/*}/"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -proc:none -cp '.build/classes:.build/LimingjieAssistant/app/*' -d .build/classes Mac/*.java
"$JAVA_HOME/bin/jar" cf .build/mac.jar -C .build/classes .
