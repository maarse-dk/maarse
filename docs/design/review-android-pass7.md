# Android design review, pass 7 (2026-12-20)

Screenshots from the dev phone (Danish UI, dark theme, Simple view, real data), capture run `b6`.
The capture agent only opened pages, sheets, dialogs and guide steps, and went back. Nothing was sent, saved, joined or deleted.
The screenshots were taken **before** the sixth-pass fixes were installed, so faults marked fixed in the status table of [review-android-pass6.md](review-android-pass6.md) are not repeated here. Two examples: "Kort og war driving" on the Android Auto page is now "Kort og signalkort" through `i18n/da.json`, and the Page header "Repeater uden navn · 4391" is now "Server 4391".
Rules: [android-design-direction.md](android-design-direction.md). Checked for cut-off or wrapped text, more than about 7 things, jargon, English, raw hex, and empty or odd screens.

**Result: 11 good enough, 9 not good enough** (20 screens, 15 log rows).

## Per screen

| Log row | Screen (file) | Faults | Good enough |
|---|---|---|---|
| (6) | Chat with ~hans (14-chat-before, 113-game-picker) | A whole bubble is English: "[A message from this contact could not be decrypted. A new encryption session was started; ask them to send it again.]". It looks like a message Hans wrote, with brackets and "via 1 anden" under it, when it is really a notice from the app. The source is described under "Where the English texts come from". | no |
| 14 | Delete chat (14-delete-chat-dialog) | Good: red icon, name in the title, consequence and a red verb. "din enheds historik" is unclear: whose device, and what history? | yes |
| 25 | Welcome 1/7 (25-welcome-step1) | Mostly good. The first screen already asks about "Behold radiofirmware på telefonen": "firmware" is jargon, and the choice is too early for a beginner. The "#" picture is the channel sign, the same as in the channel guide, so it does not say "welcome". Close returns to the You root and not to Help and about. | yes |
| 29 | Connection sheet (29-connection-sheet) | The Simple view shows "Server på denne telefon … som backbone og posthus". The sheet always passes `advanced = true` (`Me.kt:327`), but the sitemap marks server mode as Advanced. "Denne telefon er noden" and "Radioen er noden" use "node". "Brug min radio som LoRa-modem" is jargon. When the phone is the node, the radio is only its modem anyway (who-is-the-node), so the switch adds nothing. "Min hjemmecomputer" shows twice, once as a choice and once as a row with "Find og par" (`Me.kt:192`). The disabled modem switch and "Radio · Vælg" are two rows for one thing. That makes 4 choices, 3 rows and 2 buttons: 9 things. | no |
| 31 | Sensor detail (31-sensor-detail) | Good graph, min/average/max and readable time. Rule 10 says no value twice on a page, but "26,2 °C" is in the hero and again in the graph header. The voltage "3,924 V" shows twice in its own card. The tile uses the green Sensors category colour on a sub-page (rule 12). | yes |
| 32/33 | Pick a starting point 2/5 (33a-sensor-start-kinds) | The guide name shows twice: the top bar says "Opsæt en sensor" and the pill under it says "Opsæt en sensor 2/5". The info banner is cut off ("Tryk her fo…"). It uses the English word "board" ("Første opsætning af et nyt board"). A banner does not belong inside a guide step. There are 8 or more starting points. | no |
| 33 | Sensor design 3/5 (33-sensor-design) | The name field is filled with the English "Frost alarm", although the card the person just tapped said "Frostalarm". The top bar title changes from "Opsæt en sensor" (step 2) to "Sensoropsætning" (steps 3-5). The Simple view shows jargon: "Forsyn en sensor fra Ve-pinnen (slukket, mens noden sover) eller 3V3", "Tilslutning af Grove-sensorer" and "INDGANGE". The sticky footer always shows "53 af 256 bytes · ≈ 55 s radio pr. dag". The board chip and the interval chip have no label, so they do not look tappable. | no |
| 33 | Rules 4/5 (33b-sensor-rules) | The rule says alarm "Frost: below 10 °C" in English. "Når Temperatur er under" has a capital T in the middle of a sentence. "Enheden gik stille · På din vært · ingen måling i 120 minutter" uses "vært" (host) and 120 minutes, which should be "2 timer". The group title "REGLER" repeats the page title "Regler". "Kopiér link" (share the setup) is a step in the guide. The footer has bytes again. | no |
| 34 | Edit a rule (34-edit-rule) | The rule name is "Frost alarm" and the alarm text is "Frost: below 10 …", both English and the alarm text cut off. "Færdig" sits in a grey text line and not in the top bar. The group title "NÅR" is followed by the row "Når", and the value is "en værdi …". "Fjern" on the alarm action is green, but rule 14 says red. | no |
| 35 | Test and send 5/5 (35-test-and-send) | "1 alarm · 96 reports" uses the English "reports". The scenario graph has no axis or labels: what are the red and green lines? The "Passer på sensoren" card uses monospace numbers ("2  af  8", "53 af 256 bytes"). Its last row "Opsætningens …" is hidden under the sticky footer, and that footer repeats the same numbers (no value twice). | no |
| 37 | Owners (37-sensor-owners) | The other owner is "Ejer 1" with the raw hex "0b9dfff4 · 3 enheder". The app does not look up the contact's name, and does not fall back to "Person uden navn · 0b9d". "Fjern" and "Fjern mig" are green text buttons, but rule 14 says red. The field placeholder "Ejerkode (maarse-owner:…)" shows the raw link scheme. The intro mentions "relæer" for a sensor that has none. | no |
| 38 | Alarm history (38-alarm-history) | Readable. The entries are not grouped by day. "Ryddet:" is an odd word for an alarm that is over; "Normal igen" would be plain. | yes |
| 55 | Firmware (55-firmware) | Clear prerequisite with "Forbind". "Se efter en ny version nu" is a bare text link and not a button. "Avanceret ▾" is a fold in the Simple view. "Opdatér en repeater" has a chevron, although its subtitle says you must connect your radio first. | yes |
| 72 | Android Auto (72-android-auto) | Short and clear. Every row has the same car tile, so the icon says nothing. The rows look like navigation rows but cannot be tapped. The intro names "position", which has no row. | yes |
| 84 | Map layers sheet (84-map-layers-sheet, 84-map-layers-try2) | The sheet is fine, and the legend has words. On the map, the "Omtrentlig position" label is drawn under the pins and cut through ("Omtren…ition"), and "~FullTurtle" overlaps the town name "BRØNDERSLEV". | yes |
| 84 | Offline map (84-offline-map) | Good empty scene with one button and a "Hvorfor?" row. The entry is called "Brug uden internet", but the page is called "Offline kort". The switch "Brug online kort" is on, but its subtitle describes the off state ("Uden kortfil viser kortet så kun et gitter"). | yes |
| 86 | Send a Page: chat chooser (86-page-send-chooser) | The list is in recent order, with "Radio uden navn · 4e41" first. Unnamed entries should come last and fold. "Radio uden navn · 0000" is still offered: the pass-6 fix for all-zero addresses was made only for alarm recipients. The list includes your own linked device "Min anden enhed". Rows have no subtitle, so "~hans" and the unnamed radios cannot be told apart. There are 9 entries and no search. | no |
| 113 | Game picker (113-game-picker) | Good: five games with tiles and chevrons. | yes |
| 116 | Channel guide 1/3, join (116-channel-guide-step1) | Good: three choice cards and "Hvorfor?". | yes |
| 116 | Join 2/3 (116-join-invitation-step2) | Clean, but it has no illustration and no "Hvorfor?" card (rule 13). The field is labelled only "Invitation". | yes |

## Where the English texts come from

### "[A message from this contact could not be decrypted …]"

- **Origin:** the host writes this text into the conversation as the body of a received message when a direct message cannot be decrypted. It is `UNREADABLE_NOTICE` in `maarse-host/src/node.rs:386-387`. A radio that is the node has the same constant in `firmware/common/src/node.rs:70-71`. It is stored in English and arrives in the app as an ordinary message from the contact.
- **Android:** `fileLabelShown` (`android/app/src/main/java/dk/maarse/app/ui/Chats.kt:244`) maps it to `tr("This message could not be read")` = "Beskeden kunne ikke læses". That mapping is used only for the chat list preview (`Chats.kt:233`) and for a voice message label (`Chats.kt:1059`). The bubble prints the raw text: `MessageText(m.text, …)` at `Chats.kt:1197` (short messages) and `MessageText(body, …)` with `body = m.text` at `Chats.kt:1158/1201`. So the list is Danish and the open chat is English.
- **PC client:** `gmShown` (`maarse-client/index.html:16920`) translates the full sentence through `i18n/da.json:6525`, so the PC shows it in Danish. This is an Android-only fault.
- **Fix:** pass the bubble text through the same mapping. Better, show it as a centred system line in the chat and not as a bubble from the contact, with a plain sentence such as "En besked fra ~hans kunne ikke læses. Bed dem sende den igen." The Danish text in `da.json:6525` still has "dekrypteres" and "krypteret session". Do both sides.

### "Frost: below 10 °C" (and "Frost alarm")

- **Origin:** the starting point "Frost alarm" in the host's sensor catalogue, `sensors/catalog.json:1276-1297` (copy in `sensors/templates/frost.json:4-49`). Its `setup` has `"name": "Frost alarm"`, a rule `"name": "Frost alarm"`, and an alarm action `"text": "Frost: below 10 °C"`.
- **Android:** the starting-point card is translated (`SensorsUi.kt:713`, `tr(t.title)` → "Frostalarm"). `Sensors.newSetup` (`android/app/src/main/java/dk/maarse/app/Sensors.kt:194-200`) copies the template's `setup` JSON raw into the new setup, so the name field, the rule name and the alarm text stay English. They are then shown as they are: the rule sentence `tr("alarm “{0}”", it.optString("text"))` at `SensorsUi.kt:870`, and the edit-rule rows. `i18n/da.json:3511-3512` already has "Frostalarm" and "Frost: under 10 °C", but nothing uses them for the setup.
- **PC client:** the same. `snNewSetup` (`maarse-client/index.html:21003-21006`) copies the template raw, and `t("alarm “{0}”", a.text)` (`:21610`) prints the stored text.
- **Why it matters:** the alarm text is stored on the sensor and sent with every alarm, so the person's alarm notification would also say "Frost: below 10 °C". `docs/user/da/sensors.md:6` promises "Frost: under 10 °C".
- **Fix:** when a template is used, translate the setup name, the rule names, the alarm texts and the source names once, in the language of the person creating it, on Android and PC. Existing sensors keep their text.

## Faults in priority order

1. **English sensor template texts** (`Sensors.kt:194-200`; PC `index.html:21003`; source `sensors/catalog.json:1276-1297`): the name, rule name and alarm text stay English and go into real alarm notifications. See above.
2. **English decrypt notice in the open chat** (`Chats.kt:1197/1201`; text from `maarse-host/src/node.rs:387`): the bubble does not use the mapping that the chat list already has. Android only. See above.
3. **Connection sheet** (`Me.kt:327`, `Me.kt:113-131`, `Me.kt:182-193`): server mode shows in the Simple view, and "node", "backbone og posthus" and "LoRa-modem" are jargon. "Min hjemmecomputer" shows twice, the disabled modem switch and "Radio · Vælg" are two rows for one thing, and the sheet has 9 things.
4. **Sensor owners** (`SensorsUi.kt:607-611`, `:620`): raw hex instead of the contact's name (or "Person uden navn · 0b9d"). "Fjern" and "Fjern mig" are green, and the placeholder shows the raw "maarse-owner:".
5. **Send a Page: chat chooser** (`PagesScreen.kt:344-363`): unnamed entries come first, "· 0000" is offered, your own device is in the list, rows have no subtitles, and there is no search. Apply the pass-6 recipient rules (no all-zero addresses, unnamed last and folded) to this list too.
6. **Jargon and English in sensor guide steps 3-5:** the footer "bytes · ≈ s radio pr. dag" is always visible (`SensorsUi.kt:921`). Other jargon: "Ve-pinnen … noden … 3V3" (`sensors/catalog.json:50`), "Grove" (`SensorsUi.kt:1032`), "På din vært · 120 minutter" (`SensorsUi.kt:1107`), and the capital source name inside the sentence (`SensorsUi.kt:863`). "96 reports" comes from `SensorsUi.kt:1704` through `plural()` in `NodeKit.kt:37`. That helper never translates and has 32 callers, for example `Network.kt:304-307`, `MeshCore.kt:164/258/321/600` and `Common.kt:136`. On step 5, the fit card uses monospace numbers, its last row is hidden under the sticky footer, and the footer repeats the card. PC: the sentence ". This is what the sensor will do." is outside `t()` (`index.html:21567`).
7. **Sensor guide skeleton** (`SensorsUi.kt:699` and the design screen): the top bar title and the FlowIsland pill repeat the guide name, and the top bar changes from "Opsæt en sensor" to "Sensoropsætning". The step 2 banner is cut off ("Tryk her fo…") and says "board".
8. **Edit a rule** (`SensorsUi.kt:1554-1590`): "Færdig" sits in a text line and not in the top bar. "NÅR" and "Når" both show, the value is "en værdi …", the alarm text is cut off, and "Fjern" is green.
9. **Map "Omtrentlig position" label** (`Map.kt:712-717`): it is drawn before the pins and is not added to the `taken` label boxes. It ends up under the pins and is cut through, and two people give two labels. The pin labels themselves were changed in `ebd0251`. It is not known whether the captured build had that commit (the debug APK is from 20:54, the capture from 20:49-21:06).
10. **Small faults:**
    - Sensor detail: values shown twice, and a category-coloured tile on a sub-page.
    - Alarm history: "Ryddet:" should be "Normal igen", and the entries are not grouped by day.
    - Firmware: "Se efter en ny version nu" is a text link, and "Avanceret ▾" is a fold in the Simple view.
    - Android Auto: the same car tile on every row, rows that cannot be tapped, and no "position" row.
    - Offline map: the page title "Offline kort" does not match the entry "Brug uden internet", and the switch subtitle describes the off state.
    - Join step 2: no illustration and no "Hvorfor?" card.
    - Welcome step 1: the firmware switch is too early, Close goes to the You root, and the "#" picture is the channel sign.
    - Delete dialog: "din enheds historik" is unclear.

## Rows still not seen (43)

- **Need a connected radio** (the dev phone has none, so the Radio page hides them): 51 Role and regions, 57 Radio tones, 59 Bluetooth, 105 Battery and temperature. 56 New radio by cable is reachable only through search, which needs typing. 60 Own code and pairing failed and 61 Radio picker over Bluetooth need a Bluetooth pairing or scan.
- **Advanced view only:** 44 All numbers, 45 Log, 62 Internet and sharing, 63-67 Connected apps, apps guide, APRS, MQTT and Satellite, 68 ATAK, 69 Server on this phone, 71 Administrators, 96 Network crawl, 97 DHT check, 99 Antenna aiming, 102 Spectrum, 103 Recordings, 104 GPS, 107 Traffic, 111 Change several repeaters.
- **Profile and account, skipped by instruction or needing an action:** 70 Following this phone, 73 Backup and restore, 75 Link this device, 74 Backup dialogs (need the backup action), 76 Device sheet (needs a linked device).
- **Need a message, a person or hardware:** 10 MeshCore nodes (needs MeshCore access), 17 Picture choice and 18 Full image (need a picture), 23 Call, 26-28 Welcome account, share and radio (only after "Forbind" in the welcome flow), 36 Outputs and relays (needs a sensor with outputs), 92 Check-in dialog (needs a running check-in), 114 Game board (needs a game), 117 Invite (needs a key-based private group).
- **46 Pages in network:** opens the Explore tab (`Shell.kt:232`), which is the same screen as row 3, already seen. It can be marked seen without a new screenshot.

## Status (2026-12-20, working copy)

Built and checked by the automated tests only. Nothing was installed on a phone, so none of the screens has been looked at again.

| Fault | Android | PC web client |
|---|---|---|
| 1 Sensor template texts | Fixed: translated when the setup is made (`Sensors.newSetup`) | Fixed (`snNewSetup`) |
| 2 Decrypt notice | Fixed: a centred system line with the contact's name; also translated in the list, notifications and the car | Fixed: system line |
| 3 Connection sheet | Fixed: server mode only in the Advanced view (or while in use), no jargon, one radio row | Not present |
| 4 Sensor owners | Fixed: names, red Remove, plain "Owner code", relays only when there are outputs | Fixed |
| 5 Send a Page chooser | Fixed: no own devices or empty addresses, unnamed last and folded, subtitles, search | Fixed |
| 6 Jargon in the sensor guide | Fixed: bytes, radio time and board notes only in the Advanced view, `plural()` translates, graph legend and hours | Fixed: the same for fit card, board note and sentences |
| 7 Guide skeleton | Fixed: one title, no pill (step dots), banner is now a row, six starting points and "More" | Not present |
| 8 Edit a rule | Fixed: Done in the top bar, "Trigger", alarm text on its own line, red Remove | Not present |
| 9 Rough position label | Fixed: drawn after the pins, never over a name or pin; pins no longer stack | Not changed |
| 10 Sensor detail | Fixed: graph shows a value only when touched, neutral tile | Not changed |
| 10 Alarm history | Fixed: "Normal igen", grouped by day | Fixed |
| 10 Firmware | Fixed: button, Advanced only in the Advanced view, no chevron without a radio | Fixed: Advanced only in the Advanced view |
| 10 Android Auto page | Fixed: own icon per row, Position added (the rows are information and stay untappable) | Not present |
| 10 Offline map | Fixed: entry is "Offline map", switch text follows the switch | Fixed: entry name |
| 10 Join step 2 | Fixed: illustration and "Why?" card | Not changed |
| 10 Welcome | Fixed: radio software question moved to the radio step, Close returns, new picture | Not present |
| 10 Delete dialog | Fixed: "your own saved history" | Fixed |
| Guide pill ring (earlier recheck) | Fixed: ring removed from the pill | Not present |

Existing sensors keep their English texts.
