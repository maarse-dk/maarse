# Plan: a working Android app and PC client, tested against each other

> **Type:** plan · **Status:** `working copy`. Written on 2026-12-19 after the design direction was built on branch `design-direction`. Nothing in this plan is done yet; the [parity matrix](parity-matrix.md) says what was checked so far.

## Goal

A working Android app and a working PC client (`maarse-client` served by `maarse-host`), tested against each other with real sensors and real games, then committed and pushed.

## Rules for the whole plan

1. **One address between clients.** Where a person is shown, written to or played against, Android and the PC client use the **person (main) address**, never a device address. A chat, a game, a sensor owner and a contact are keyed by the person address. A device address is shown only in technical views (Advanced, Traffic, Network).
2. **A sensor has one address.** Its address is its own; it is not a person. The owner is the person address.
3. The sensor is an **nRF52** (XIAO). Besides the sensor reading it reports **battery voltage** and **chip temperature**. Both are used as extra test signals.
4. Android and PC stay level for every change (CLAUDE.md). English in code and docs; Danish only through i18n.
5. Test on the dev phone and with my own test host only. Never touch the user's installed Må:rse service. Check what is on top of the phone before every tap.
6. Commit on a branch, no Claude attribution, push only after the user says so.

## Phase 0. Setup of the test bench

- Test host with a **linked device** of the phone's account (the phone is the master), so both sides are the same person.
- Record the phone's person address, the test host's device address and the sensor address in the working notes.
- Build the current working copy as the `.design` side app or install over the dev app (the phone is dev).

## Phase 1. One address (code)

1. Find every place the PC client picks an address for a chat, a game, a contact, a call, a file and a reaction: use the person address when the peer has one (`nodeInfo.person`), fall back to the node address only for a peer without an account.
2. Same on Android (`Store`, `Chats`, `GamesUi`, notifications, car).
3. Merge duplicate chats: a chat started with a device address and one started with a person address are the same chat (today a game started towards a device address lands in a second chat with the same name).
4. Games: invitation and moves keyed by the person address on both sides.
5. Tests: `client_browser_test`, `games_browser_test`, Android unit tests for the address choice, a new test that a device address and its person address give one chat.

## Phase 2. Sensors, PC against Android

1. The linked PC shows **Sensor 0139** under Dig, Sensorer, with the same name, value, alarm and history as the phone.
2. Compare value, unit, alarm text, alarm time, 24 hour curve and voltage on both sides, side by side.
3. Chip temperature: shown next to the sensor reading on both sides (check where the firmware reports it, add it to the sensor detail if missing).
4. Acknowledge the alarm on one side and see it cleared on the other.
5. Raise a new alarm (warm the sensor, or lower the limit) and see the notification on both, the chat message, and the car alarm banner.
6. Rename, favourite and period choice on both sides.
7. Fix every difference found, on both sides.

## Phase 3. Games and chats, PC against Android

1. All five games (Four in a row, Rock paper scissors, Chess, Backgammon, Tilewords) started from the PC against the phone and from the phone against the PC, one full game each way, checked on the person address.
2. Give up, resend, decline and a lost message.
3. A normal message, a reply, a reaction, a picture and a voice message both ways.
4. A private group made on one side, joined and written to on the other.

## Phase 3b. The whole sitemap, on both sides

The [design direction](android-design-direction.md#sitemap) lists every page. Each one is opened on Android **and** on the PC client, checked against the 20 rules, and written down in the parity matrix as `seen` with the date. Nothing is skipped; a page that does not exist on one side is either built or marked Android only (ATAK) with a reason.

- **Chats:** search and its filters, Mark all as read, New chat (Scan QR, Channel or group guide, Link or address, My contact card, people), a conversation (name to Contact: trust, safety number, nickname, route, position, groups; Call; Play a game, Members, Invite, Who gets your messages, Delete chat), the one-banner rule with a real alarm and a lost connection, message bubbles with real messages, the MeshCore conversation.
- **Map:** Layers (people, repeaters, sensors, coverage, war driving), Point card, Offline map and its guide, War driving map.
- **Explore:** search (Favourites, Announced, Saved, `maarse://` address), a Page (star, share link and QR, save offline, fetch again), Your Pages, Edit Page and Remove from the network, the Share guide, Pages settings, Get started with Pages. A `maarse://` link in a chat opens the Page and Back returns to the chat.
- **You > Equipment:** Radio (Connection sheet, Battery and temperature, GPS, Bluetooth, Radio tones, Firmware and its guide, Set up a radio, New radio by cable), Sensors (a sensor, outputs and relays, owners, Set up a sensor).
- **You > Network:** Role and regions, Internet and sharing, Administrators, Server on this phone, Repeaters and Manage, Change several repeaters, Nearby, Neighbours and routes, Signal per neighbour, Backbones, Alerts, MeshCore and Import, For technicians.
- **You > Tools:** Are you OK?, Emergency message, a message's journey, Ping, Traffic, Crawl, DHT, Sight, Fox hunt, Aiming, Range walk, War driving, Spectrum, Recordings.
- **You > Account and app:** Account and devices (get started, add a device, backup, the 24 words, restore, followers), Notifications and sounds (Who makes the sound, a kind, tone picker, tone designer), Appearance and language, Connected apps (ATAK Android only, APRS, MQTT and Home Assistant, Satellite link), Share and help, Welcome guide, Advanced switch.
- **The 20 rules:** one pass over each rule, with a short list of screens that break it.
- **Who is the node:** every guide step checked so that no step switches the mode as a side effect, on Android and on the PC.

## Phase 3c. Checks the migration plan says are open

- Largest system font on every stage, TalkBack labels on icon-only buttons, 48 dp touch targets (layout inspector), reduced motion.
- Unit tests for the step order of each guide and each answer path (stage 4).
- `Dest` tree with parent chains: today pages are still `MePage` values. Decide: build it, or accept the flat enum and change the plan text.
- The "later" items of the migration plan are listed once, each marked `in this release` or `after`; the control of an item that is not built stays hidden.

## Phase 4. Android: still not seen on the phone

- Danish text on every new screen (walk through Chats, Map, Explore, You and each sub page).
- Light theme and font 1.5 for the sub pages (only the four places were seen).
- Android Auto: sensors panel, messages, reply (real car is not available; use the desktop head unit if it exists).

## Phase 5. PC: still not seen

- History charts with a real radio (needs a radio on the host for some hours).
- Invitation QR scanned with a live camera.
- The installed PC app (service, tray, installer): not reinstalled in this work.

## Phase 5b. Documentation (AGENTS.md rule)

Update to the new design: `docs/user` (tab names, where things are), `docs/GUIDE.md` (Android sections), the HTML manual `docs/manual/index.html`, the README where it names tabs, the migration plan (its parity table still says "not started", its statuses, and the web client parity section), the design direction status line, and a note in `docs/redesign-c-spec.md` that it is replaced. Run `docs_check` and the generated settings reference.

## Phase 6. Close

1. Update the simulated phone in `docs/denmark/phone-app` only if the user wants it (it follows the old design).
2. Update the parity matrix (every row `seen` or `Android only`) with what was run, `docs_check`, `i18n_check`, all browser tests, Android build and unit tests, `phone_parity_test`.
3. One commit per topic on `design-direction`, a short summary, push after the user says so, then the merge decision.

## Decisions taken without asking (2026-12-19)

- The test host is linked to the phone's account as a second device and stays linked (dev only). One person address between all clients.
- A contact without an account is addressed by its node address; a chat started on a device address is merged into the person's chat at start. No old-data upgrade work beyond that (no real users).
- The sensor view shows battery voltage and chip temperature, plus last heard and signal where the data exists.
- The test alarm of Sensor 0139 may be acknowledged and raised again; the limit may be changed for tests and put back.
- Games and messages between the test host and the phone run over nj01.
- Android Auto is tested on the desktop head unit (`extras/google/auto/desktop-head-unit.exe` is installed).
- The flat `MePage` enum is kept (185 uses). The plan text is corrected instead of building a `Dest` tree.
- Every "later" item of the migration plan is `after`; its control stays hidden.
- The six remaining "Sider" texts in `da.json` are checked and fixed to "Pages".
- The simulated phone is not brought to the new design (the owner said no).
- Documentation is updated without asking per file.

## Questions kept for the end

1. Replace the old installed PC app (port 8080) with the new build? 2. A radio on the host for the history charts: when? 3. Merge `design-direction` into `main` after the push, or stay on the branch?
