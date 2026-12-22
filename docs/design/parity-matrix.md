# Android and PC web client parity

> **Type:** reference · **Status:** `working copy`. Made on 2026-12-19 by reading the code of both sides (screens, menu entries, render functions). **Nothing in this table was tried in the running apps yet.** "Found" means the feature has code on that side, not that it looks or behaves the same. See the [design direction](android-design-direction.md) and the [migration plan](android-migration-plan.md).

CLAUDE.md requires the Android app and the PC web client (`maarse-client`) to stay level. ATAK is **Android only** by the owner's decision (2026-12-19).

## Reading the table

- **Found / Found**: both sides have code for it.
- **Check**: found on one side; the other side is not found or looks thinner. It has to be looked at in the running app.
- **Android only**: by nature or by decision. Not a gap.

## Places and chat

| Feature | Android | PC | Verdict |
| --- | --- | --- | --- |
| Four places: Chats, Map, Explore, You | found (seen on the phone, 2026-12-19) | found (seen in Chrome, 2026-12-19) | level |
| Search, Ctrl+K palette | found (Chat search) | found | check look |
| New chat sheet | found | found (`openNewChat`) | check |
| Channel or group guide (3 steps: kind, name or invitation, result) | found (`GuideId.CHANNEL`) | found (`openChannelGuide`, built 2026-12-19, tried in Chrome; scanning an invitation QR with the camera or from a picture file, built 2026-12-19, reader tested in Node and in Chrome; the live camera is untried) | check look |
| Private groups with members | found (`PrivateGroups.kt`) | found (`btn-private-new`, `group.rs`) | check look |
| Reply, forward, poll | found | found | check |
| Game shortcut in the message field (person chats, empty field) and "Play a game" in the ⋮ menu | found | found (shortcut added 2026-12-19, tested in `games_browser_test`) | level |
| Private group page: members, ask to join, let in or refuse, remove, invite link and QR, leave or delete, "not confirmed" note | found (`MembersDialog`) | found (`groupPage`) | level in code; the web leave confirmation was added 2026-12-19|
| Disappearing messages | found | found | check |
| Voice messages, files, pictures | found | found (browser test passes) | level |
| Attach choices in a person chat: "Add a picture or file" and "Take a picture" (the phone's camera app; the computer's webcam in a dialog), sent through the same picture flow; every picture is cleaned of EXIF/GPS before it leaves (built 2026-12-21) | found (`Chats.kt`, `ImageMeta.kt`; JVM test `ImageMetaTest`) | found (`attachChoice`, `cameraDialog`, `cleanPicture`; `tools/client_camera_test.mjs`) | level in code; real camera capture on the phone: see docs/maybe/camera-chat-notes.md |
| Calls | found | found (browser test passes) | level |
| Linked devices | found | found | check |
| Pictures with dithering | found | found | check |
| Archive chats | one mention | none | **check** (maybe not a feature) |
| Games (Four in a row, Rock paper scissors, Chess, Backgammon, Tilewords) | found (`GameModel.kt`, `GamesUi.kt`; `GameModelTest` passes; the game list, game strip and chat lines seen on the phone 2026-12-19; a board was not opened) | found and played through by `tools/games_browser_test.mjs` (all five, pressing the buttons, 2026-12-19) | texts and rules level; Android screens still to look at on the phone |
| MeshCore chats and nodes | found | found | level |

## Map and Explore

| Feature | Android | PC | Verdict |
| --- | --- | --- | --- |
| Map with layers and filters | found | found | check look |
| Map with many devices: pins that would cover each other become a bubble with a count at their middle; tap zooms in, members of one place open as a ring (up to 8) or a list | built 2026-12-22 (`MapCluster.kt`, seen on the phone with 100 synthetic devices) | built 2026-12-22 (`<map-cluster>` in index.html, plain grid and MapLibre, headless Edge) | level. Android Auto and the server dashboard draw true places without moving pins, no bubbles |
| Offline map (download, installed file) | found (`OfflineMap*.kt`) | found (download panel, PMTiles) | check |
| Wardriving on the map and found-on-trip | found | found | check |
| Explore: Pages search, Favourites, Announced now | found | found (seen in Chrome) | level |
| Your Pages, Pages settings, publish | found | found | check |

## You

| Feature | Android | PC | Verdict |
| --- | --- | --- | --- |
| Profile and account, QR | found | found | level |
| One name per account: name dialog, question and banner ("What should others call you?"), device names in the Devices list and administrator rows, MeshCore name with version ([design](../maybe/account-name-design.md), 2026-12-22) | built (Android part of the same job; not checked from the PC side) | built (`index.html`; event decoding and host events tested, screens not looked at) | check |
| You front page: the same groups (Your equipment, The network, Account and app, Share and help) | found (seen on the phone) | found (seen in Chrome) | level |
| Radio, role and regions | found | found | check |
| New radio by cable (flash) | found | found (`renderFirmware`) | check |
| Firmware update | found | found | level |
| Bluetooth, Administrators, Backup | found | found | level |
| Repeaters, repeater admin, change several (batch), signal card | found | found | level (2026-12-21, [repeater-admin.md](repeater-admin.md); seen on both with test data) |
| Sensors: start, designer, rules, send | found | found (`renderSensors`, `renderSensorDesigner`) | check |
| Sensors: outputs and relays, owners, alarm history | found | found (`snDetail` has all three sub pages; read in code 2026-12-19) | check |
| Network, backbones, alerts, neighbours, numbers, log | found | found | check |
| Traffic and debugging | found | found | level |
| Notifications and sound, tones designer | found | found | check |
| Phone ringtones ("Tones") | found | none by design (plan: "Choose a sound file") | by design |
| Appearance and language, Simple and Advanced | found | found | level |
| Connected apps: MQTT, Home Assistant, APRS, satellite | found | found | check |
| Share Må:rse, Help and about, Licences | found | found | level |
| Emergency message | found | found (`renderEmergency`) | check |
| Tools: spectrum, recordings, GPS, ping, crawl, DHT, sight, aiming, range walk, fox hunt, Are you OK?, message journey | found | found (`renderToolsHome`, `renderExperimental`) | check |
| Tool: Signal per neighbour (signal over time, one line per neighbour) | found (`X_NEIGHBOURS`) | found (tab in Tools, button under Network details in Advanced; built 2026-12-19, tried in Chrome with sample data) | check with a real radio |
| Tool: Battery and temperature, with 24 h / 7 day history | found (`X_POWER`) | found (history added 2026-12-19, tried in Chrome with sample data) | check with a real radio |
| ATAK bridge | found | none | **Android only (decision)** |
| Server on this phone, Following this phone | found | none (the PC is the host itself) | Android only by nature |
| Android Auto | found | none | Android only |
| Android Auto: Pages | found on the phone | none | Android Auto: not offered (decided 2026-12-20: tried as text, unusable) |
| Android Auto: Menu > Map (switches: shared map, wardriving cells, route; Start/Stop wardriving; Wardriving options). The strip has only Messages and Menu; the record button and the "Show on the map" row are gone | found (layer sheet; the car list flips the same shared-map and wardriving settings) | none (Android Auto only) | built 2026-12-20, not seen on a head unit |
| First-start screens (welcome, account, share, radio) | found (4 screens) | found (name dialog, connect page) | check |

## What this means

- Structure and menu names are level.
- Gaps found and closed on 2026-12-19: the channel guide, Signal per neighbour and the battery and temperature history. The sensor sub pages were not a gap.
- Still open: archive (probably not a feature on either side) and the live camera scan of an invitation on the web (the reader itself is tested).
- Checked by hand on 2026-12-19 on the dev phone and the web client (host with a real radio): all five games with a second host (invitation, play, decline, give up, play again; Rock, paper, scissors from both of the person's devices), messages and games on the person address (a device chat moves into the person's chat on both sides), the whole Android sitemap in Danish (dark, light, font 1.5) and all 33 web views opening without errors. Touch targets and unnamed buttons on the four main Android screens were measured.
- Not checked: the web client's sitemap by eye against the rules, TalkBack, Android Auto on a head unit, the sensor pages side by side with live data (the PC has not received a reading yet), the tray menu and the installer.
- Every "check" row needs one run on both sides before it can be called level: same texts, same steps, same states, light and dark, large text.
- Games, sensors and groups are the largest to check by hand.

## Not covered

- Look and behaviour of any screen.
- Light theme, narrow windows, large text, TalkBack.
- Danish texts (`i18n/da.json`) on the new screens.
