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
