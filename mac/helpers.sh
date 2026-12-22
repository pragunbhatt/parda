#!/bin/zsh
# Gets the two tools Parda ships with: Node (official build) and ffmpeg (built here from source).
# Everything is checked against a known checksum. The result lands in vendor/bin.
#
# ffmpeg is built small and safe: no network access, no playlist formats that can point at other
# files, and it runs on macOS 14 and later.
set -e
cd "$(dirname "$0")/.."
NODE=26.15.1
NODE_SHA=6c0bb15defe2f5ce840456c1fbb47a9e53a5783ae6a6da0014b73bb81f0d2d20
FFMPEG=9.1
FFMPEG_SHA=1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433
DAV1D=1.5.5
DAV1D_SHA=ca96b1d0ba3f01f55de7231d775892b64994ba061aaeeaaa4f662a390b3abf9e

export MACOSX_DEPLOYMENT_TARGET=14.0
V="$PWD/vendor"
mkdir -p "$V/dl" "$V/bin" "$V/licences"
JOBS=$(( $(sysctl -n hw.ncpu) - 2 )) # leaves the Mac usable while this runs
(( JOBS > 0 )) || JOBS=1

fetch() { # file, address, checksum
  [ -f "$V/dl/$1" ] || curl -fL --retry 3 -o "$V/dl/$1" "$2"
  echo "$3  $V/dl/$1" | shasum -a 256 -c - >/dev/null || {
    echo "Checksum of $1 is wrong"
    exit 1
  }
}
fetch node.tar.xz   "https://nodejs.org/dist/v$NODE/node-v$NODE-darwin-arm64.tar.xz" $NODE_SHA
fetch ffmpeg.tar.xz "https://ffmpeg.org/releases/ffmpeg-$FFMPEG.tar.xz" $FFMPEG_SHA
fetch dav1d.tar.xz  "https://downloads.videolan.org/pub/videolan/dav1d/$DAV1D/dav1d-$DAV1D.tar.xz" $DAV1D_SHA

# The build tools for dav1d dislike spaces in folder names, so build in a plain temporary folder.
T=$(mktemp -d /tmp/parda-build.XXXXXX)
trap 'rm -rf "$T"' EXIT
for x in node ffmpeg dav1d; do
  mkdir "$T/$x"
  tar -xf "$V/dl/$x.tar.xz" -C "$T/$x" --strip-components 1
done

cp "$T/node/bin/node" "$V/bin/node"
cp "$T/node/LICENSE" "$V/licences/Node.txt"

echo "Building dav1d $DAV1D"
python3 -m venv "$T/py"
"$T/py/bin/pip" -q --disable-pip-version-check install meson==1.13.0 ninja
(
  export PATH="$T/py/bin:$PATH"
  cd "$T/dav1d"
  meson setup b --prefix="$T/out" --libdir=lib --buildtype=release --default-library=static \
    -Denable_tools=false -Denable_tests=false >/dev/null
  ninja -C b -j $JOBS install >/dev/null
)
cp "$T/dav1d/COPYING" "$V/licences/dav1d.txt"

echo "Building ffmpeg $FFMPEG"
# ffmpeg asks pkg-config about dav1d; this answers for it, so pkg-config needn't be installed.
cat > "$T/pkg-config" <<P
#!/bin/sh
case "\$*" in
  *--version*) echo $DAV1D ;;
  *dav1d*)
    case "\$*" in
      *--cflags*) echo "-I$T/out/include" ;;
      *--libs*) echo "-L$T/out/lib -ldav1d" ;;
      *--modversion*) echo $DAV1D ;;
    esac ;;
  *) exit 1 ;;
esac
P
chmod +x "$T/pkg-config"
(
  cd "$T/ffmpeg"
  ./configure --prefix="$T/out" --cc=clang --arch=arm64 --pkg-config="$T/pkg-config" \
    --extra-cflags="-mmacosx-version-min=14.0" --extra-ldflags="-mmacosx-version-min=14.0" --extra-libs=-liconv \
    --enable-gpl --disable-autodetect --enable-zlib --enable-bzlib --enable-iconv \
    --enable-videotoolbox --enable-audiotoolbox --enable-libdav1d \
    --disable-network --disable-demuxer=concat,hls,dash,imf \
    --disable-indevs --disable-outdevs --enable-indev=lavfi \
    --disable-doc --disable-debug --disable-ffplay >"$T/configure.log" || {
      tail -20 "$T/configure.log"
      exit 1
    }
  make -j $JOBS >"$T/make.log" 2>&1 || {
    grep -A8 -m3 -iE "undefined|ld:|error:" "$T/make.log"
    exit 1
  }
)
cp "$T/ffmpeg/ffmpeg" "$T/ffmpeg/ffprobe" "$V/bin/"
cp "$T/ffmpeg/COPYING.GPLv2" "$V/licences/FFmpeg.txt"
strip -x "$V/bin/ffmpeg" "$V/bin/ffprobe"
for b in node ffmpeg ffprobe; do
  codesign --force --sign - "$V/bin/$b" 2>/dev/null
  echo "$b $(du -h "$V/bin/$b" | cut -f1)"
done
