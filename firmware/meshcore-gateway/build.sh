#!/usr/bin/env bash
# Builds the gateway firmware on Linux (used by the release workflow) and
# writes one merged image for the web flasher: bootloader at 0x0, partition
# table at 0x8000, boot_app0 at 0xe000 and the app at 0x10000.
#
#   firmware/meshcore-gateway/build.sh heltec_v4_kiss_backbone dist/maarse-heltec-v4-gateway.bin
#   firmware/meshcore-gateway/build.sh heltec_v4_maarse_repeater dist/maarse-heltec-v4-hybrid.bin dist/hybrid-app.bin
#
# The hybrid repeater (environment ending in maarse_repeater) also builds in the update key and version:
#   MAARSE_RELEASE_PUBKEY  (64 hex, the same variable as every other board) is built in as the key that
#                          remote updates are checked against; without it the image refuses all remote updates.
#                          MAARSE_OTA_DEV_KEY must not be set then (the build stops).
#   the version comes from firmware/meshcore-gateway/HYBRID_VERSION unless MAARSE_HYBRID_VERSION is set.
# The optional third argument receives the bare application image (the update file, to be signed with
# maarse-sign sign --board heltec-v4-hybrid[-tft]); the second one is the merged image for first flashing.
#
# Needs git, PlatformIO (pio) and esptool 4.x. Set ESPTOOL to another command
# to run esptool differently (default: python3 -m esptool).
set -euo pipefail

ENVIRONMENT="$1"
OUT="$2"
APP_OUT="${3:-}"
HERE="$(cd "$(dirname "$0")" && pwd)"
REVISION="$(tr -d '[:space:]' < "$HERE/MESHCORE_REVISION")"
SRC="$HERE/src"
ESPTOOL="${ESPTOOL:-python3 -m esptool}"

if [ ! -d "$SRC/.git" ]; then
  git init -q "$SRC"
  git -C "$SRC" fetch -q --depth 1 https://github.com/meshcore-dev/meshcore "$REVISION"
  git -C "$SRC" checkout -q --detach FETCH_HEAD
fi
if [ "$(git -C "$SRC" rev-parse HEAD)" != "$REVISION" ]; then
  echo "Expected MeshCore revision $REVISION in $SRC." >&2
  exit 1
fi

case "$ENVIRONMENT" in
  *maarse_repeater)
    if [ -n "${MAARSE_RELEASE_PUBKEY:-}" ]; then
      if [ -n "${MAARSE_OTA_DEV_KEY:-}" ]; then echo "MAARSE_OTA_DEV_KEY must not be set in a release build." >&2; exit 1; fi
      export MAARSE_OTA_PUBKEY="$MAARSE_RELEASE_PUBKEY"
    fi
    export MAARSE_HYBRID_VERSION="${MAARSE_HYBRID_VERSION:-$(tr -d '[:space:]' < "$HERE/HYBRID_VERSION")}"
    if [ -n "${MAARSE_OTA_PUBKEY:-}" ]; then KEYKIND=release; elif [ -n "${MAARSE_OTA_DEV_KEY:-}" ]; then KEYKIND="DEV (test only)"; else KEYKIND="none (remote updates refused)"; fi
    echo "Hybrid version $MAARSE_HYBRID_VERSION, update key: $KEYKIND"
    ;;
esac

cp "$HERE/platformio.gateway.ini" "$SRC/platformio.local.ini"
pio run -d "$SRC" -e "$ENVIRONMENT"

BUILD="$SRC/.pio/build/$ENVIRONMENT"
# A release image must carry the release key and never the public development key (maarse-sign --dev-key).
case "$ENVIRONMENT" in
  *maarse_repeater)
    if [ -n "${MAARSE_RELEASE_PUBKEY:-}" ]; then
      DEV_PUBKEY="$(sed -n 's/^DEV_PUBKEY_HEX = "\([0-9a-f]*\)".*/\1/p' "$HERE/firmware/maarse_repeater/platformio_sources.py")"
      WANT="$(printf '%s' "$MAARSE_RELEASE_PUBKEY" | tr -d '[:space:]' | tr 'A-F' 'a-f')"
      [ "${#DEV_PUBKEY}" = 64 ] || { echo "Development key not found in platformio_sources.py" >&2; exit 1; }
      if grep -aqF "$DEV_PUBKEY" "$BUILD/firmware.bin"; then echo "The image contains the development key." >&2; exit 1; fi
      grep -aqF "$WANT" "$BUILD/firmware.bin" || { echo "The image does not contain the release key." >&2; exit 1; }
    fi
    ;;
esac
BOOT_APP0="$(find "${PLATFORMIO_CORE_DIR:-$HOME/.platformio}/packages/framework-arduinoespressif32/tools/partitions" -name boot_app0.bin | head -1)"
[ -f "$BOOT_APP0" ] || { echo "boot_app0.bin not found" >&2; exit 1; }

mkdir -p "$(dirname "$OUT")"
$ESPTOOL --chip esp32s3 merge_bin -o "$OUT" \
  --flash_mode keep --flash_freq keep --flash_size keep \
  0x0 "$BUILD/bootloader.bin" \
  0x8000 "$BUILD/partitions.bin" \
  0xe000 "$BOOT_APP0" \
  0x10000 "$BUILD/firmware.bin"
if [ -n "$APP_OUT" ]; then mkdir -p "$(dirname "$APP_OUT")"; cp "$BUILD/firmware.bin" "$APP_OUT"; fi
cp "$SRC/license.txt" "$(dirname "$OUT")/meshcore-license.txt"
echo "Wrote $OUT ($(wc -c < "$OUT") bytes)"
