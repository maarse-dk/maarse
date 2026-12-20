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
