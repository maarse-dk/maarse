# MeshCore gateway firmware

This project turns a Heltec V4 into a remote LoRa radio for the Må:rse backbone. For first boot, Wi-Fi recovery, button behavior and TLS configuration, see [gateway setup](firmware/kiss_modem_wifi/BACKBONE.md). The [host guide](../../docs/GUIDE.md#connect-a-heltec-v4-radio) describes the listener and radio worker.

## Flash from the browser

Releases from v0.7.6 build both display variants. Open the web flasher (`flash.html`, published with each release), choose **Heltec V4 MeshCore gateway (OLED)** or **(TFT)** and press **Flash**. The file is `maarse-heltec-v4-gateway.bin` or `maarse-heltec-v4-tft-gateway.bin`: one merged image with bootloader, partition table, `boot_app0` and the app, written from 0x0.

The flasher first reads the partition table on the board. When it matches the new image, the NVS partition is skipped, so the gateway keeps its Wi-Fi and backbone settings. Otherwise, for example when the board ran Må:rse firmware before, everything is written and the gateway starts in setup mode. The MeshCore LoRa identity lives in a separate partition beyond the written part. **Erase the whole flash first** removes the settings and the identity. MeshCore's MIT license is published next to the images as `meshcore-license.txt`.

The flasher also lists the two hybrid repeater images, `maarse-heltec-v4-hybrid.bin` and
`maarse-heltec-v4-hybrid-tft.bin` (from the first release after 0.9.51; the TFT image has not run on a board). The
hybrid uses the same partition table, so NVS (the plain gateway's settings) is skipped there too, and the hybrid's
settings in SPIFFS are beyond the written part. What that means when switching:
[How to flash a board](../../docs/guides/flash-a-board.md#meshcore-gateway-and-hybrid-repeater-heltec-v4).

## Build on Linux

`build.sh <environment> <output.bin>` builds one variant and writes the merged image; the release workflow uses it. It needs Git, PlatformIO and esptool 4.x.

```sh
firmware/meshcore-gateway/build.sh heltec_v4_kiss_backbone dist/maarse-heltec-v4-gateway.bin
```

## Build on Windows

Install Git and PlatformIO CLI and make both available on `PATH`. From this directory, run the following in PowerShell to build both display variants.

```powershell
.\build.ps1
```

Use `-Environment heltec_v4_kiss_backbone` for OLED or `-Environment heltec_v4_kiss_backbone_tft` for TFT. Both scripts fetch the upstream MeshCore revision pinned in `MESHCORE_REVISION` into the local `src` checkout on first run. The gateway configuration lives in `platformio.gateway.ini`. The application binaries are written to `src/.pio/build/<environment>/firmware.bin`.

The gateway can be configured through the setup portal after flashing. If a private `firmware/kiss_modem_wifi/backbone_config.h` is used for build-time defaults, keep it outside version control.

## Hybrid repeater: remote management over the tunnel

The hybrid repeater (`firmware/maarse_repeater/`) can be configured, monitored and given MeshCore CLI commands from the
backbone server over its tunnel (control subtypes 0x20..0x26, version 0.3.0). See
[config-over-tunnel.md](../../docs/maybe/hybrid-repeater/config-over-tunnel.md). Native tests: `tests/ctl/build_and_run.bat`.

## Hybrid repeater: signed firmware update over the tunnel

Status: built and natively tested (version in `HYBRID_VERSION`), not yet released. Update, keep and revert run on a Heltec V4 (OLED); the TFT build has not run on a board.

The first image is flashed over USB (the merged `maarse-heltec-v4-hybrid[-tft].bin`). Later updates are signed with the
release key and pulled by the radio over the tunnel. The radio refuses a wrong signature, another board, the same or an
older version and a wrong SHA-256. A new image runs on trial: without a confirmation from the server within 15 minutes,
after any restart or on `REVERT`, the previous firmware is back. `ota.allow_remote off` (local setting) refuses remote
updates. MeshCore's `start ota` (open Wi-Fi access point, unsigned upload) is disabled in this firmware.

```sh
# merged image + bare application (the file to sign)
firmware/meshcore-gateway/build.sh heltec_v4_maarse_repeater dist/maarse-heltec-v4-hybrid.bin dist/app.bin
```

`MAARSE_RELEASE_PUBKEY` (64 hex) builds in the update key; without it the image refuses every remote update.
`MAARSE_OTA_DEV_KEY=1` makes a test image for the public development key. Bump `HYBRID_VERSION` for every release,
otherwise radios refuse the update as not newer. Wire format and limits are
described in the working notes `ota-over-tunnel.md` and `ota-security-parity.md` (local, not in the repository).
Native tests: `tests/ota/build_and_run.bat`.
