#!/bin/sh
# Makes everything a release needs, in build/release: both apps and their checksums.
# First set the new number in VERSION and describe the changes in CHANGELOG.md. docs/building.md has the other steps.
set -e
cd "$(dirname "$0")"
version=$(cat VERSION)
out=build/release
# The certificate of the official TV app. An app signed with any other key can't update it.
official=284b4d46ba21f2abc38517a91a8982d7c0e8e30f02d8fb4eb0fc883bae997e43

grep -q "^## $version" CHANGELOG.md || { echo "CHANGELOG.md has nothing about $version yet."; exit 1; }

mac/build.sh dmg
(cd tv && ./gradlew -q --no-build-cache clean :app:assembleRelease)
apk=tv/app/build/outputs/apk/release/app-release.apk

sdk=${ANDROID_HOME:-$(sed -n 's/^sdk\.dir=//p' tv/local.properties)}
apksigner=$(ls "$sdk"/build-tools/*/apksigner | tail -1)
"$apksigner" verify --print-certs "$apk" | grep -q "SHA-256 digest: $official" || {
  echo "The TV app isn't signed with the official key. See docs/building.md."
  exit 1
}

test/all.sh

rm -rf "$out"
mkdir -p "$out"
mv build/Parda-mac.dmg "$out/"
cp "$apk" "$out/Parda-tv.apk"
(cd "$out" && shasum -a 256 Parda-mac.dmg Parda-tv.apk | tee SHA256SUMS.txt)
echo "Parda $version is ready in $out"
