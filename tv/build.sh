#!/bin/sh
# Builds the TV app. Usage: tv/build.sh [Debug|Release|Preview]
# Preview installs beside the real app, for trying things out.
set -e
cd "$(dirname "$0")"
kind=${1:-Release}
./gradlew -q ":app:assemble$kind"
ls app/build/outputs/apk/"$(echo "$kind" | tr '[:upper:]' '[:lower:]')"/*.apk
