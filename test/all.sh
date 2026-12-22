#!/bin/sh
# Runs every test, using the Node and ffmpeg that ship inside the Mac app.
# Build the app first (mac/build.sh), and have ffmpeg installed: the tests make their own short clips with it.
set -e
cd "$(dirname "$0")/.."
tools="$PWD/build/mac.noindex/Parda.app/Contents/Helpers"
PARDA_FFMPEG="$tools/ffmpeg" PARDA_FFPROBE="$tools/ffprobe" "$tools/node" --test test/*.test.mjs
test/keepawake.test.sh
