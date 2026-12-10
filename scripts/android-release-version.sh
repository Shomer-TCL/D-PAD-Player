#!/usr/bin/env sh
set -eu
DIR="$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)"
if [ "$#" -gt 1 ]; then
    printf 'Usage: %s [app/build.gradle]\n' "$0" >&2
    exit 2
fi
VERSION="$(sed -nE 's/^[[:space:]]*versionName[[:space:]]+"([0-9]+\.[0-9]+\.[0-9]+)"[[:space:]]*$/\1/p' "${1:-$DIR/app/build.gradle}")"
case "$VERSION" in
    ''|*'
'*)
        printf 'Expected one numeric Android versionName (X.Y.Z).\n' >&2
        exit 1
        ;;
esac
printf '%s\n' "$VERSION"
