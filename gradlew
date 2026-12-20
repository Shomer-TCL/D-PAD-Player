#!/usr/bin/env sh
set -eu
DIR="$(cd "$(dirname "$0")" && pwd)"
JAVA=java
if [ -n "${JAVA_HOME:-}" ]; then
    JAVA="$JAVA_HOME/bin/java"
fi
exec "$JAVA" -jar "$DIR/gradle/wrapper/gradle-wrapper.jar" "$@"
