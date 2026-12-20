#!/usr/bin/env sh
set -eu

: "${JUNIT_JAR:?Set JUNIT_JAR to your JUnit 4 jar}"
: "${HAMCREST_JAR:?Set HAMCREST_JAR to your Hamcrest Core jar}"
JAVA=java
JAVAC=javac
if [ -n "${JAVA_HOME:-}" ]; then
    JAVA="$JAVA_HOME/bin/java"
    JAVAC="$JAVA_HOME/bin/javac"
fi
DIR="$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)"
CLASSES="$(mktemp -d)"
trap 'rm -rf "$CLASSES"' EXIT HUP INT TERM
CP="$JUNIT_JAR:$HAMCREST_JAR"

"$JAVAC" --release 17 -cp "$CP" -d "$CLASSES" \
    "$DIR/app/src/main/java/com/example/dpadplayer/playback/MediaBrowsePolicy.java" \
    "$DIR/app/src/test/java/com/example/dpadplayer/playback/MediaBrowsePolicyTest.java"
"$JAVA" -cp "$CLASSES:$CP" org.junit.runner.JUnitCore com.example.dpadplayer.playback.MediaBrowsePolicyTest
