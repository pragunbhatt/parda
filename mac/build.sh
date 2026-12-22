#!/bin/zsh
# Builds the Mac app. Usage: mac/build.sh [dmg]
# With "dmg" it also packs the app into a disk image for sharing.
set -e
cd "$(dirname "$0")/.."
version=$(cat VERSION)
# Spotlight skips folders ending in .noindex, so this copy isn't listed as a second Parda beside the installed one.
app=build/mac.noindex/Parda.app
inside=$app/Contents

# Node and ffmpeg travel inside the app. They are only made the first time.
[ -x vendor/bin/ffprobe ] || mac/helpers.sh

rm -rf "$app"
mkdir -p "$inside/MacOS" "$inside/Helpers" "$inside/Resources/Licences"
swiftc -swift-version 5 -O -parse-as-library -target arm64-apple-macosx14.0 mac/*.swift -o "$inside/MacOS/Parda"
cp vendor/bin/{node,ffmpeg,ffprobe} "$inside/Helpers/"
cp server/*.mjs mac/Parda.icns "$inside/Resources/"
cp vendor/licences/*.txt THIRD-PARTY.md "$inside/Resources/Licences/"
cp LICENSE "$inside/Resources/Licences/Parda.txt"
cp mac/Info.plist "$inside/Info.plist"
for key in CFBundleShortVersionString CFBundleVersion; do
  plutil -replace $key -string "$version" "$inside/Info.plist"
done

# Signed without an Apple account. macOS asks people to confirm once before it opens such an app.
for tool in "$inside"/Helpers/*; do codesign --force --sign - "$tool" 2>/dev/null; done
codesign --force --sign - "$app" 2>/dev/null
codesign --verify --deep --strict "$app"
echo "Built $app ($version)"

if [ "$1" = dmg ]; then
  dmg=build/Parda-mac.dmg
  disk=$(mktemp -d)
  rm -f "$dmg"
  ditto "$app" "$disk/Parda.app"
  ln -s /Applications "$disk/Applications"
  cp mac/first-open.txt "$disk/Opening Parda the first time.txt"
  hdiutil create -quiet -volname "Parda $version" -srcfolder "$disk" -fs HFS+ -format ULFO "$dmg"
  rm -rf "$disk"
  hdiutil verify -quiet "$dmg"
  echo "Built $dmg"
fi
