# Android design review, 2026-12-20

This review covers screenshots from the real phone (TestPhoneA71, Danish UI, dark theme, real data).
Each screen was checked for text wrapping and cut-off text, too much information (about 7 things at most, with technical facts behind Details), a consistent look, plain Danish words, untranslated English, lone technical words, empty or odd screens, and tap targets.
The screenshots are in the session scratchpad (`shots/ph-*.png`, `shots/an-*.png`).
Each screenshot showed the screen its file name says.

**Result: 8 good enough, 9 not good enough** (17 screens).

## Per screen

| Screen (file) | Faults | Good enough |
|---|---|---|
| Chats (ph-chats) | Three contacts are named only "Uden navn · 4e41/af64/0000" with "?" avatars. A preview reads "[En besked fra denne kontakt kunne ikke dek…": it has brackets and is cut off. The default channel is still the English "#public". | yes |
| Open chat (ph-chat-open2) | The header says "Kan nås · 1 hop", and "hop" is a lone technical word. Every system line repeats the full "Uden navn · 4e41". The game name "Tilewords" is English. The banner icon (boxed "A") does not say "game". | yes |
| Map (ph-map3) | The filter chip "Sider" is cut at the right edge with no scroll hint. The label "~Wiwe86 Mobil" overlaps the town name ("A~Wiwe86"). Three pins at FullTurtle sit on top of each other. The sheet text "nærmeste ~dk_oe_hjermitslev, …" is cut off, and its avatar bubbles show only "~". | yes |
| Explore (ph-explore2) | The entry says "nj01 · Må:rse backbone", and "backbone" is English. The subtitle "direkte" is a lone word. The two top icons (document, sliders) have no label and their meaning is unclear. The green dot sits far from "ANNONCERET NU". | yes |
| You (ph-you) | The subtitle "Er du OK?, nødbesked" has awkward punctuation. The two chips "En beskeds rejse" and "Indstillinger for sider" break the list pattern: one is a tool shortcut with a wrench icon, and page settings live here while pages live in Udforsk. The screen has too many entries (9+), but they are grouped. | yes |
| Radio (ph-radio) | "Telefon = noden" uses an equals sign and the technical word "node". "Firmware" is English and technical, and it shows although there is no radio. "Opsæt en radio" and "Ny radio med kabel" overlap. "Læg Må:rse på et kort" is unclear ("kort" means card or map). Firmware and Ny radio share the same chip icon. | no |
| Profile and account (ph-profile2) | The diagram label "TestPhoneA…" is cut off, although the full name fits lower down. The toggle "Radioen flytter sig" (mast height) shows although the phone has no radio and is itself the node. "…om en node har det godt" uses the lone word "node". "Hvad er min adresse?" and "Din adresse" repeat the same topic. | no |
| Tools (ph-tools) | Jargon for ordinary users: "Ping-test", "Netværks-crawl", "DHT-tjek / Virker backbone-DHT'en", "Hver pakke, live". All of it belongs behind Avanceret/Details. "Netværks-crawl" and "DHT-tjek" use the identical picture. The subtitle "#nød" is a bare channel tag. | no |
| Sensors (ph-sensors-open) | The intro says "sender over LoRa", which is technical. The sparkline has no time scale or min/max values. The rest is clean. | yes |
| Network (ph-net-top) | "1 backbone" is English. The node label "Uden navn · 43" uses 2 characters where other screens use 4. The card "Du er forbundet til internettet. / Opdatér nu" repeats "Via internettet" above it. The list has 6+ entries, and "Naboer og ruter" overlaps "I nærheden". | no |
| Neighbours and routes (an-neighbours) | The main row shows "+10 dB", a technical value. The text "Spor en rute fra en kontakts side." is a dead end, not a button, and no route is shown although the title says "ruter". "Scan" should be "Søg". The screen is mostly empty and repeats I nærheden. | no |
| Nearby (an-nearby) | Bug: "for for 2 min. siden" appears on every person row, and "siden" wraps onto its own line. Each person shows "ikke hørt" under an intro that says "der høres lige nu". The repeater row packs 4 facts and "hop" is technical. | no |
| Repeaters (an-repeaters) | 11+ rows all read "Uden navn · xxxx", so the list cannot be used. Each row says "direkte · hørt 17:26" and also "ikke hørt", which contradicts itself. The intro says the ones you look after are at the top, but there is only an "I NÆRHEDEN" section, and the list has no limit. | no |
| Signal per neighbour (an-signal) | "SNR i dB" and "dBm" are technical, and the whole screen should be behind Details. "0 dBm" looks like a missing value shown as 0. The text "…for 51 s siden" wraps onto its own line, and the chart has no time axis. | no |
| Backbones (an-backbones) | The title "Backbones" is English, and "relay" and "server" are technical. The raw host name "nj01.dk.eu.maarse.dk" is shown. One row on an empty screen with no explanation. | no |
| Warnings (an-alerts) | The title "Advarsler" and the sections "Sensoralarmer" and "Officielle varsler" use three words for the same thing. The empty states do not say what would appear here or where to set it up. | yes |
| Radio setup 1/12 (an-radio-setup) | 12 steps is long. The title pill has a spinner that looks like loading. The label "FORMÅL" does not match the question. "Ja" is selected beforehand for someone who does not know. | yes |

## Worst faults (fix first)

1. **"Uden navn · xxxx" everywhere** (Chats, Network, Neighbours, Nearby, Repeaters, Signal): lists of hex codes cannot be used. A fallback name is needed, for example the type plus a place or the last time it was heard.
2. **Contradictory or wrong text:** "for for 2 min. siden" (Nearby), "hørt 17:26" next to "ikke hørt" (Repeaters, Nearby), "0 dBm" (Signal).
3. **English and jargon in plain view:** backbone/Backbones, relay, server, Firmware, Ping-test, Netværks-crawl, DHT-tjek, SNR/dB/dBm, LoRa, hop, node, "Telefon = noden", Scan, #public, Tilewords.
4. **Network area is too technical and splits one topic:** Naboer og ruter, I nærheden, Repeatere, Signal pr. nabo and Backbones overlap. Merge them into one "who is near" list and put signal, backbones and routes behind Details/Avanceret.
5. **Radio items with no radio:** Firmware (Radio) and "Radioen flytter sig" (Profile) show while the phone is the node and has no radio. This goes against docs/concepts/who-is-the-node.md.
6. **Cut-off text:** "TestPhoneA…" (Profile), "Sider" chip (Map), the map sheet line, the Chats preview with brackets.

The look is consistent across all screens (dark cards, round icon tiles, section headings in small capitals), and tap targets are large enough everywhere.

## Second pass

New screenshots were taken on the same phone with real data at 18:18–18:20 (`shots/s-*.png`, `shots/an7-repeaters*.png`).
Two files do not show the screen their name says. `s-appearance.png` shows the You screen scrolled down, so Appearance was not reviewed. `an7-repeaters-all.png` shows the Repeaters list after "Vis alle 23" was tapped.
Open chat, Signal per neighbour, Warnings and Radio setup were not captured again, so they keep their first-pass verdicts and are not counted below.

**Result: 8 good enough, 6 not good enough** (14 screens). In the first pass the count was 8 yes and 9 no out of 17. Radio and Nearby went from no to yes. Notifications is new.

| Screen (file) | Fixed since first pass | Remaining faults | Good enough |
|---|---|---|---|
| Chats (s-chats) | The bracketed, cut-off preview now reads "Beskeden kunne ikke læses". | Three rows are still "Uden navn · 4e41/af64/0000" with "?" avatars. The previews repeat that label and are cut off ("…spille Sten…", "…spille Tile…"). "#public" is still English. | yes |
| Map (s-map) | Nothing. | The "Sider" chip is still cut at the right edge. "~Wiwe86 Mobil" still overlaps the town name, and the FullTurtle pins are still stacked. The sheet line "nærmeste ~dk_oe_hjermitslev, …" is still cut off, and its bubbles still show only "~". | yes |
| Explore (s-explore) | Nothing. | "nj01 · Må:rse backbone" still uses the English word "backbone", and the subtitle "direkte" is still a lone word. The two top icons have no label. The green dot sits far from "ANNONCERET NU". | yes |
| You (s-you) | The "En beskeds rejse" and "Indstillinger for sider" chips are gone. The groups are now Dit udstyr, Netværket, Konto og app, and Del og hjælp. | A lone "Repeatere" chip now breaks the list pattern. It is missing in the scrolled shot, so it may only show after a visit. "Er du OK?, nødbesked" still has awkward punctuation. | yes |
| Radio (s-radio) | "Telefon = noden" now reads "Telefon er din node". Firmware, "Ny radio med kabel" and "Læg Må:rse på et kort" are gone, and so is the shared chip icon. | The lone word "node" is still there. The "+ Tilføj en radio" tile and the "Opsæt en radio" row do the same thing. Below that the screen is empty. | **yes** (was no) |
| Sensors (s-sensors) | Nothing. | "sender over LoRa" is still technical. The sparkline still has no time scale or min/max values. The default name "Sensor 0139" is a bare number. | yes |
| Tools (s-tools) | Ping-test, Netværks-crawl, DHT-tjek and "Hver pakke, live" are gone, and "Forbindelsestest" is clear. | Two titles are English: "Sight" and "War driving" (jargon even in English). "#nød" is still a bare channel tag. | no |
| Network (s-network) | "1 backbone" now reads "1 internetserver". | The diagram still shows "Uden navn · 43" with 2 characters. The card "Du er forbundet til internettet. / Opdatér nu" still repeats "Via internettet". A "DIN RADIO" section shows although there is no radio. Naboer og ruter, I nærheden and Repeatere still overlap. | no |
| Neighbours and routes (s-neighbours) | "+10 dB" is now a "Godt" signal pill, and "Scan" is now "Led efter radioer i nærheden". | The only row is "Uden navn · 4391". "Spor en rute fra en kontakts side." is still a dead end with no route shown. The screen is mostly empty and repeats the Repeaters list. | no |
| Nearby (s-nearby) | "for for … siden" is gone, the text no longer wraps, the contradicting "ikke hørt" is gone, and the 4-fact repeater row is gone. | The intro uses "Noder" and promises repeaters, but none are listed. The screen is mostly empty. | **yes** (was no) |
| Internet servers (s-servers, was Backbones) | The title is now Danish, and "relay" is gone. | The raw host name "nj01.dk.eu.maarse.dk" is the title. The lowercase "server" and the uptime word "oppe 2 min" are technical. One row on an empty screen, with no line saying what a server does for you. | no |
| Profile and account (s-profile) | The "Radioen flytter sig" toggle no longer shows in the Position group. | "TestPhoneA…" is still cut off in the diagram. "…om en node har det godt" still uses "node". "Hvad er min adresse?" and "Din adresse" still repeat each other. | no |
| Notifications and sound (s-notifs, new) | – | "Alarmer · Deres egen høje kanal" mixes an Android channel with a Må:rse channel. "Skjul den faste meddelelse" wraps next to "Androids indstilling". "0 af 5 egne · 5 indbyggede" is hard to read. | yes |
| Repeaters (an7-repeaters, an7-repeaters-all) | The contradicting "ikke hørt" is gone. The list is capped at 6 with "6 af 23 vist" and "Vis alle 23". | 5 of the 6 rows, and almost all 23, are still "Uden navn · xxxx", so the list cannot be used. The intro "Dem du passer, står øverst" still has no such section. | no |

### Worst remaining faults

1. **"Uden navn · xxxx"** is still the main fault, on Chats, Network, Neighbours and Repeaters. Repeaters, with 22 of 23 rows unnamed, is the worst. No fallback name has been added yet.
2. **English and jargon** still show in plain view: "Sight", "War driving", "backbone" (Explore), "#public", "node"/"Noder" (Radio, Profile, Nearby), "LoRa" (Sensors), the raw host name and "server · oppe" (Internet servers).
3. **Radio items without a radio:** the Network screen shows a "DIN RADIO" section while the phone is the node and has no radio (docs/concepts/who-is-the-node.md).
4. **The network area still splits one topic** across Naboer og ruter, I nærheden and Repeatere, and two of these screens are mostly empty.
5. **Map cut-offs are unchanged:** the "Sider" chip, the sheet line, the overlapping labels and the stacked pins.

## Third pass

New screenshots were taken on the same phone with real data at 18:31–18:34 (`shots/u-*.png`, `shots/t-*.png`).
Some files show the same screen. `u-sensor-detail.png` and `u-sensor-add.png` both show step 1 of sensor setup, so the sensor detail screen was not reviewed. `u-explore2.png` and `t-explore.png` are the same Explore screen.
Five screens were reviewed for the first time: Are you OK, Emergency message, A message's journey, Connection test and Sensor setup.

**Result: 7 good enough, 3 not good enough** (10 screens). Profile went from no to yes.

| Screen (file) | Fixed since earlier passes | Remaining faults | Good enough |
|---|---|---|---|
| Er du OK? (u-areyouok, new) | – | You pick who gets your safety alarm from rows that include "Uden navn · 0000" and "Uden navn · 4e41". Their "UN" avatars are made from the words "Uden navn", so they look like real initials. "Hver 1 t." should read "Hver time". The tall battery banner pushes the Start button below the screen edge. | no |
| Nødbesked (u-emergency, new) | – | The bare tag "#nød" appears three times. "0 favoritter" does not say how to add one, so the message may only reach the channel. Otherwise it is clear, and it has a plain warning to call 112. | yes |
| En beskeds rejse (u-journey, new) | The wrench chip on You is gone, and the tool now has a plain title and intro. | The screen has one "Hvem? Vælg" row and is otherwise empty. A short example of the result, or a few recent contacts, would help. | yes |
| Forbindelsestest (u-connection-test, new) | The title is Danish and clear. | "Ping" and "Links pings må bruge" are English jargon. "Mål" means target here, but the row above ("Hvad måler den?") uses "måle" as in measure. Ping count, interval and links belong behind Avanceret. | no |
| Opsæt en sensor 1/5 (u-sensor-add, u-sensor-detail) | – | The title shows twice: in the top bar and in the step pill, whose spinner looks like loading. "Nyt board?" is English, and its text is cut off with "…". The button "Brug denne sensor" does not fit the step "Tænd sensoren". | yes |
| Radio setup 1/12 (u-radio-setup2) | Nothing since the first pass. | There are still 12 steps and a spinner in the title pill. "FORMÅL" does not match the question. "Ja" is selected beforehand for someone who answers "ved ikke". | yes |
| Udforsk (u-explore2, t-explore) | "nj01 · Må:rse backbone" now reads "Må:rse-server". | "direkte" is still a lone word. The two top icons still have no label. The green dot still sits far from "ANNONCERET NU". | yes |
| Kort (u-map2) | The sheet line now reads "6 på kortet · nærmeste ~Designtest, 0 m" and is no longer cut off. | The "Sider" chip is still cut off. "~Wiwe86 Mobil" still overlaps the town label ("A~Wiwe86"), and the pins at Hjermitslev are still stacked. The sheet bubbles still show only "~". | yes |
| Profil og konto (t-profile) | "TestPhoneA71" now shows in full in the diagram. "node" now reads "enhed". The radio toggle is gone. | "Hvad er min adresse?" and "Din adresse" still repeat the same topic. "Del batteri og oppetid" sits under POSITION. The address is a bare hex string ("ac68ca66…"). | **yes** (was no) |
| Netværk (t-network) | The "DIN RADIO" section with no radio is gone. "Repeatere" now has the subtitle "Dem du styrer, og dem du ser". | The diagram still shows "Uden navn · 43" with 2 characters. The card "Du er forbundet til internettet. / Opdatér nu" still repeats "Via internettet". Naboer og ruter, I nærheden and Repeatere still overlap. | no |

### Worst remaining faults

1. **"Uden navn · xxxx" has spread to Er du OK?**, where the person picks who gets the safety alarm. That makes it the most serious place it appears. The "UN" avatars make it worse.
2. **Jargon in the Connection test:** "Ping", "Links pings må bruge", and "Mål" used in two senses.
3. **The Network screen is unchanged apart from the radio section:** the 2-character label, the repeated internet card and three overlapping entries.
4. **Small wording faults remain:** "board" is English (sensor setup), "direkte" is a lone word (Explore), and "#nød" shows as a bare tag on Nødbesked.
5. **The map is unchanged** apart from the sheet line.

## Fourth pass

New screenshots were taken on the same phone with real data at 19:34–19:44 (`shots/b1/*.png`), in Simple view.
Some files show the same screen. `99-antenna-aiming.png` is the same "Find med kameraet" page as `98-sight.png`: Antenna aiming is an Advanced-only tool, so it has no tile in Simple view. `79-licences-2.png` and `108-war-driving-2.png` are byte-identical to their first shots (nothing to scroll).
Not captured: Backup and restore (the wizard's close button did nothing, see the faults below), Network crawl, DHT check, Spectrum, Recordings and the other Advanced-only tools.
"Uden navn · xxxx" is left out of this pass: the naming was just changed in code and is not installed yet.
Nine screens were reviewed for the first time: Range walk, Fox hunt, Signal map, Find with the camera, Appearance and language, Help and about, Licences, Share Må:rse and My contact card.

**Result: 10 good enough, 4 not good enough** (14 screens). Er du OK? and Connection test went from no to yes.

| Screen (file) | Fixed since earlier passes | Remaining faults | Good enough |
|---|---|---|---|
| Værktøjer (88-tools-hub, -2) | "Sight" now reads "Find med kameraet" and "War driving" reads "Signalkort". The safety card says "Sender til nødkanalen" instead of "#nød". | The subtitle "Peg med kameraet" repeats the title. The option "Gem historik" (battery, noise and neighbours) is a setting with no link to the tools around it. "Vis alle" turns on Advanced view for the whole app (`SettingsView.set(true)`), but the button does not say so. The two-line subtitle on Forbindelsestest makes that card taller than the card beside it. | yes |
| Nødbesked (90-emergency-message) | "Går til" now says "Nødkanalen" in plain words. | The intro and the chain still show the bare tag "#nød". "0 favoritter" still does not say how to add one. | yes |
| Er du OK? (91-are-you-ok) | Start is now on screen. | Start is greyed out and nothing says why ("Vælg en person først"). "Hver 1 t." and "1 t." should read "Hver time". The battery banner sits between Start and the line "De får besked, når den starter…", which belongs to the list. | **yes** (was no) |
| En beskeds rejse (94-message-journey) | Nothing. | The page has one "Hvem? Vælg" row and is otherwise empty. | yes |
| Forbindelsestest (95-ping-test) | "Ping" and "Links pings må bruge" are gone. The rows now read "Hvor mange testbeskeder", "Sekunder imellem" and "Hvilken vej testene må gå". | Count, interval and route still belong behind Avanceret. "Gem min position" has no tile, while the other rows in the group have one (rule 12). Start is active before anyone is chosen. | **yes** (was no) |
| Find med kameraet (98-sight, 99-antenna-aiming, new) | – | **Back loops:** Back from this page opens the Tools page on top of it, so Back from Tools brings the camera back (see the cause below). Two back arrows show: the greyed top bar behind and the overlay button. "125° left" is English, and the degrees are jargon. The compass strip shows the English "W" (Danish: V). The name is cut off ("~dk_oe_hje…"). The fourth chip is cut at the right edge with no scroll hint. Both buttons wrap onto two lines. | no |
| Rækkeviddetur (100-range-walk, new) | – | "Needs a radio" is shown as a red/brown block (the danger colour) with no button that fixes it. Rule 13 and the prerequisite line call for amber and "Forbind radio". "Find repeatere" is greyed out, and "Andre repeatere, du kender ▾" is a text link, not a row. Below that the screen is empty. | no |
| Rævejagt (101-fox-hunt, new) | – | The list shows raw 8-character addresses ("067086c8", "07d2013c"). This is not the "Uden navn" label: these rows skip the naming code entirely. There are 30 rows, each in its own card instead of one group, and with no signal or last-heard time to tell them apart. Unnamed rows come first, where the Writing rule puts them last behind "Vis alle N". It has the same red "needs a radio" block with no button as Rækkeviddetur. | no |
| Signalkort (108-war-driving, new) | The title is plain. | The page still says "war driving" four times ("Start war driving", "Din første war driving-tur", "Scan under war driving", "Gem war driving-rapport"), and "Scan" is English. The hub card says "Kræver radio", but here Start is active and the page does not say a radio is missing until you press it. "Start war driving" and "Din første war driving-tur" are two ways in (rule 11). "Gem war driving-rapport" is greyed out with no reason. The note "Udfyld dit udstyr før den første tur." sits under the wrong group. | no |
| Udseende og sprog (80-appearance-language, new) | – | Both rows say "Følg telefonen", while the You row says "Dansk · Mørkt". The page does not show what "Følg telefonen" means right now, so the two screens seem to disagree. | yes |
| Hjælp og om (78-help-and-about, new) | – | Clean. "Android Auto" has no subtitle that says what the row is for. | yes |
| Licenser (79-licences, new) | – | "OpenStreetMap map data", "ZXing (QR codes)" and "Rust crates of the Må:rse node" are English, although Danish texts exist. The rows are drawn untranslated (`raw = true`). The Danish text "Rust-pakker i Må:rse-noden" uses "node". | yes |
| Del Må:rse (81-share-app, new) | – | The group title "APPKODE: SKAL VÆRE ENS PÅ BEGGE TELEFONER" is a whole sentence in capitals. Otherwise it is clear: a chain picture, one button and three numbered steps. | yes |
| Mit kontaktkort (77-contact-card, new) | – | The sheet does not show your name, so you cannot see whose card it is. There is only "Kopiér link", with no Share button. | yes |

### Worst remaining faults

1. **Back loops on Find med kameraet.** Once someone has opened the camera page, they cannot leave the tools area with Back. Cause: `SightScreens.kt` line 468 passes `{ go(MePage.EXPERIMENTAL) }` as the full-screen dialog's `onBack`. This pushes a new Tools page instead of going back, and system Back inside the `Dialog` calls the same function. Fix: pass `onBack` from `MePageContent` (which is `nav.back()`) into `SightPage` and use it there.
2. **Fox hunt and Range walk show raw addresses.** `SignalToolsScreens.kt` `NameRow` (line 101) and `TargetName` (line 106) use `Node.label(addr)` without `friendlyName`/`listName`, so the new naming does not reach them. Fox hunt also needs one grouped list with unnamed rows last.
3. **The radio prerequisite is inconsistent.** Range walk and Fox hunt show a red block with no button (`Warn` = `GuideNote(bad = true)` in `SignalToolsScreens.kt`). Signal map shows nothing until Start is pressed. All three should use the amber prerequisite line with "Forbind radio".
4. **English in plain view:** "war driving" and "Scan" (Signalkort; `WarDrivingPage.kt` and da.json "Start war driving" is untranslated), "{0}° left/right" (missing from da.json; `SightScreens.kt` line 159) and the compass letters N/NE/E/W (`SightRules.SHORT`, not translated), and the Licences rows (`YouPages.kt` `LicencesPage`, `raw = true`).
5. **The You row and Appearance disagree.** `YouPages.kt` line 256 builds the You subtitle from the resolved language and `Palette.c.dark`, while `AppearancePage` (line 819–820) shows the choice ("Følg telefonen"). Show the same thing in both places, for example "Følger telefonen · dansk, mørkt" on You, or put the current value under "Følg telefonen" on the page.
6. **The backup wizard cannot be closed on step 1.** `Account.kt` line 560 has `onBack = { if (step > 0) step = 0 }`, so the close button does nothing on the first step. Either hide it there or ask "You have not saved the code. Close anyway?".
7. **Small faults:** Er du OK? gives no reason why Start is greyed out and still says "Hver 1 t.". The Tools hub subtitle repeats its title. "Vis alle" silently switches the whole app to Advanced view.

### Status of the fourth-pass faults (working copy, 2026-12-20)

Built and checked with unit tests, a debug build and browser tests; nothing was installed or seen on a phone.

| Fault | Android | PC web client |
|---|---|---|
| 1. Back loop on the camera page | Fixed: Back is `nav.back()` | Did not have it |
| Camera page: two back arrows, cut-off name and chips, two-line buttons | Changed (window covers the camera-hole strip and hides the page behind, chips wrap, buttons stacked); needs a look on the phone | No camera page |
| 2. Raw addresses in Fox hunt and Range walk | Fixed: friendly names, one group, unnamed last, "Show all N" in the Simple view | Fixed |
| 3. Radio prerequisite | Fixed: amber line with "Connect radio"; signal map Start is off without a radio (the map's own start button is unchanged) | Fixed |
| 4. English and jargon (signal map wording, left/right, compass letters, licences) | Fixed on the signal map page and its guide; other places (map layer, car) still say "war driving" | Fixed on the same page; no licence list or left/right |
| 5. You row and Appearance | Fixed: one shared line | No such row |
| 6. Backup guide cannot be closed | Fixed: close leaves without marking the backup done | No guide to close |
| 7. Are you OK? reason and "Every hour" | Fixed | Fixed (Start only shows once a person is chosen) |
| 7. Tools hub subtitle, "Turn on Advanced view" (Tools and Radio), own name on the contact card, plain words and favourite hint for the emergency message | Fixed | Fixed |
| 8. Chat list repeats the name in game previews | Fixed | Fixed |

Not done: Share button on the contact card, the Signal map page's second way in (guide row) and the reason under the greyed report row, and the other faults in the table above that are not listed here.

Browser tests `signal_tools_browser_test` and `trip_tools_browser_test` fail the same lines with and without these changes.

## Fifth pass

New screenshots were taken on the same phone with real data at 20:14–20:18 (`shots/b3/*.png`), in Simple view.
Every file showed the screen its name says. `07-group-options-sheet.png` is the chat options sheet of a private group, so it is judged with row 13. `12-map-layers.png` is the map layers sheet, which has no row of its own.
"Radio uden navn · xxxx" and "Repeater uden navn · xxxx" are the intended naming. They are reported only where they are shown badly.
Thirteen screens were reviewed for the first time: Chat search, Chat options, Message menu, Message details, New chat, Add address, Channel guide, Map point card, Map layers, Pages settings, Your Pages and the Pages guide. The open chat was the own-account chat, not a chat with another person.

**Result: 12 good enough, 4 not good enough** (16 screens).

| Screen (file) | Fixed since earlier passes | Remaining faults | Good enough |
|---|---|---|---|
| Chats (01-chats-tab) | Unnamed contacts show "Radio uden navn · 4e41" with a "?" avatar. The game previews no longer repeat the name. | "#public" and the game name "Tilewords" are English. The preview "Har spillet i Sten, saks, papir" does not say who played, while the open chat says "Du spillede i…". | yes |
| Chat search (02-chat-search, new) | – | Under PERSONER two people both read "~Wiwe86 …": the name column is 76 dp wide with one line, so "Mobil" and "PC" are cut off and the two cannot be told apart. The last avatar is cut at the right edge. This is acceptable as a scroll hint. | yes |
| Open chat, own account (03-chat-open) | Game events are short lines. | The header says "Ikke hørt endnu" under your own other device, although that device sent a game invitation on 19 Dec. The footer is a three-line explanation on the page in place of the composer. It is clear, but it is the kind of text the Writing rules put in a "Why?" card. | yes |
| Chat options (04-chat-more-menu, 07-group-options-sheet, new) | – | "Slet chatten" is a red row with a red tile. Rule 12 says red is never a tile colour, and rule 14 asks for the red outlined button that the message menu already uses. In a group the row "Medlemmer" has the subtitle "Privat gruppe", which repeats the header and does not say how many members there are. In the own-account chat the sheet holds only a Tools shortcut and Delete. | yes |
| Message menu (05-message-menu, new) | – | Two entries lead to the route: "Detaljer · Hvordan den rejste" and "Vis ruten" (rule 11). "Vis ruten" belongs to Traffic and debugging, an Advanced tool, but it shows in Simple view because that tool's switch is still on. "Kopiér" has no object (rule 20: "Kopiér teksten"). | no |
| Message details (06-message-details, new) | – | The sheet says "Ingen rutedetaljer for denne besked." and then offers "Se hele rejsen", which contradicts it. For a group message it shows nothing useful, such as when the message was sent or who got it. The sheet is almost empty. | no |
| New chat (08-new-chat-sheet, new) | – | Two wordings for reach: "Kan nås · 1 hop" and "I nærheden · direkte". "hop" is the word the Simple view replaced elsewhere: the map card calls the same person (~Wiwe86 Mobil) "via 1 anden". The people you can reach directly are listed after those one stop away. The line "12 af 12 vist" shows although nothing is hidden. The expanded sheet runs up under the status bar: the grab handle sits among the status icons, and the title "Ny chat" is pressed against them. | yes |
| Add address (09-add-address, new) | – | The field hint "Deres link eller adresse (32 tegn)" wraps onto two lines. "Deres" reads as the formal "your", although the app says "du". "(32 tegn)" is a technical detail. The same "Deres" appears in the other address fields in da.json. | yes |
| Channel guide (10-channel-guide, new) | – | **Wrong step counter:** the first step ("Hvad vil du starte?") shows "2/3" and the second dot. The next step and the result will both show "3/3". There is no "Why?" card. | yes |
| Map (11-map-tab) | The chips fit, "Sider" is no longer cut off, and the sheet bubbles show letters (D, D, F) instead of "~". | "~Wiwe86 Mobil" still runs into the town label ("A~Wiwe86"). The pins at FullTurtle are still stacked. A large dashed brown-orange circle has no explanation on the map. Only the pin card says it is the rough position, and orange is the warning colour family. The chip "Sider" goes against the Writing rule that the feature is called "Pages" in Danish too. | yes |
| Map point card (13-map-point-card, new) | – | Clear: "Person · via 1 anden · hørt 20:10" and "Deler omtrent hvor de er (ca. 10 km)". The buttons "Skriv" and "Åbn" have no object (rule 20: "Skriv besked", "Åbn kontakten"). | yes |
| Map layers (12-map-layers, new, no row) | – | Four of the five switches cannot be used in Simple view, and all five look greyed out. "War driving" is "I Avanceret visning", "Delt kort" is off without a reason, and "Felter" and "Rute" need war driving. Their on/off state cannot be read: a dark knob on a dark track. "War driving" and "War driving-indstillinger" are English and belong to an Advanced feature. "APRS-stationer · Kræver en APRS-gateway på værten" is jargon. "Felter" has no subtitle. Both link rows use the same layers icon. | no |
| Udforsk (14-explore-tab) | Nothing since the third pass. | The subtitle "Repeater uden navn · 4391 · direkte" wraps, and "direkte" stands alone on the second line. The same device is called "Må:rse-server" in the title and "Repeater uden navn" under it, so it reads as two different things. "direkte" is still a lone word. The two top icons still have no label, and the green dot still sits far from "ANNONCERET NU". "Kom i gang med sider" has an orange category tile on a tab page (rule 12). | yes |
| Pages settings (15-pages-settings, new) | – | "Ryd Senest besøgt" has a capital S mid-sentence and is greyed out with no reason. It sits between the two groups, although the design puts "clear recent" last. The title "Giv besked om nye sider fra favoritter" wraps, and its subtitle adds "eller en kontakt", which the title does not promise. | yes |
| Your Pages (16-your-pages, new) | – | The empty scene is well built. Its sentence sends you to "Rolle og regioner" by name with no button that goes there (rule 13). "Giv den" does not say which device. The button "Del dine egne sider" and the "+" in the top bar are two ways in (rule 11). | yes |
| Pages guide 1/4 (17-pages-guide, new) | – | The first sentence an ordinary person reads is "En side er en .mu-fil. Du åbner den med en maarse://-adresse": a file extension and an address scheme. The ring in the title pill still looks like a loading spinner. There is no "Why?" card, and the step is mostly empty. | no |

### Worst remaining faults

1. **The Channel guide counts one step too many.** `ui/Guide.kt` line 352 takes a 1-based position from `steps.position(step)` and passes it to `GuideScaffold` (line 367), which counts from 0 and adds 1 (lines 155–156). Step 1 shows 2/3, and steps 2 and 3 both show 3/3. It is the only caller of `position()`.
2. **The map layers sheet is mostly dead in Simple view.** `ui/Map.kt` lines 263–273: War driving, Shared map, Cells and Route are disabled in Simple view but still listed, with no reason and with an unreadable switch state. "War driving", "War driving settings" and the APRS row bring English and jargon into Simple view. Hide them in Simple view, or keep one row that says why.
3. **The route of a message has three ways in and one of them is empty.** `ui/Chats.kt` line 1016 has "Details · How it travelled". Line 1018 adds "Show the route" when the Traffic switch is on, also in Simple view: gate it on `SettingsView.advanced`. `MessageDetailsSheet` (line 1282 onward) says "No route details" and still offers "See the whole journey". Show the send time and the delivery state instead.
4. **Reach is worded three ways.** The map card uses `hopsText` from `ui/NodeKit.kt` line 45 ("via 1 anden"). New chat builds its own "Reachable · 1 hop" / "Nearby · direct" (`ui/Chats.kt` lines 557–558 and 602–603). Explore builds "direct" / "N hops" (`ui/PagesScreen.kt` lines 443 and 565). Use `hopsText` everywhere. In Explore, also keep the host and reach on one line.
5. **Jargon in the Pages area:** ".mu-fil" and "maarse://" in the guide (`ui/PagesGuide.kt` line 75). The role sentence with no button on Your Pages (`ui/SharePages.kt` line 105). The orange tile on Explore (`ui/PagesScreen.kt` line 448, `Category.PAGES`).
6. **Small faults:**
   - The two "~Wiwe86 …" in search (`ui/Chats.kt`, people strip, 76 dp and one line).
   - "12 af 12 vist" and "Vis alle 12" when nothing is hidden (`ui/Kit.kt` `CappedGroup`, lines 389 and 392: show them only when rows are hidden).
   - The New chat sheet under the status bar (`NewChatSheet` / `Sheet` in `ui/Design.kt`).
   - "Deres" in the address hints (da.json: "Their link or address", "Their address…").
   - Delete chat as a red tile row (`ui/Chats.kt` line 694).
   - "Ryd Senest besøgt" (`ui/PagesScreen.kt` line 605).
   - "Write" and "Open" on the map card (`ui/Map.kt` lines 803–805).
   - "Ikke hørt endnu" on the own-account chat.
   - The map label running into the town name, and the unexplained circle.
   - "#public" and "Tilewords".
7. **The rule and the app disagree on "Pages".** The Writing section says the feature stays "Pages" in Danish. The app says "Sider" on the map chip and "sider" throughout Explore, Pages settings, Your Pages and the guide. Change the rule or the texts so they agree.

### Fifth pass: status

`working copy`: built and tested by `assembleDebug`, `testDebugUnitTest` and the web client tests. **Not seen on a phone or judged on new screenshots.**

| Fault | Android | PC web client |
|---|---|---|
| 1. Channel guide step counter, "Why?" card | Fixed | Counter was right; "Why?" added |
| 2. Map layers in Simple view | Fixed: only usable layers, own icon for the settings row | Coverage and APRS controls hidden in Simple view when off |
| 3. Message route: three ways in, empty details | Fixed: send time and state; journey only with route data | Send or receive time added |
| 4. Reach wording | Fixed | Fixed |
| 5. Pages jargon, role button, orange tile | Fixed | Fixed |
| 6. Small faults (search, counts, sheet, address hints, delete, clear recent, map buttons, own account) | Fixed | Fixed where the fault existed |
| Map: town names, stacked pins, circle | Fixed | Legend entry and offline grid fanned out; pins on the tile map can still stack |
| 7. "Pages" in Danish | Fixed (shared `i18n/da.json`) | Fixed |
| Game preview says who played; "Tilewords" is "Ordbrikker" in Danish | Fixed | Fixed |
| Explore subtitle, dot, icon labels; guide progress ring; group member count | Fixed | Host name fixed; the rest did not apply |
| Fox hunt tag; Start and Find repeaters without a radio | Fixed | Fixed (also Signal map Start) |
| "#public" is English | Not changed: it is the channel's real name on the network | Not changed |

`signal_tools_browser_test` (3 range walk lines) and `trip_tools_browser_test` (7 lines) fail the same lines as before these changes. The signal tools test now reports a spreading factor, because Start and Find are off without a radio.
