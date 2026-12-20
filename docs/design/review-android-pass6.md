# Android design review, pass 6 (2026-12-20)

Screenshots from the dev phone (Danish UI, dark theme, Simple view, real data), capture run `b4`.
The capture agent only opened pages, sheets, dialogs and the first step of guides, and went back.
Rules: [android-design-direction.md](android-design-direction.md). Checked for cut-off or wrapped text, more than about 7 things, jargon, English, raw hex, empty or odd screens.
"Radio/Repeater uden navn · xxxx" is the intended naming and is reported only where it is shown badly.
This file is separate from [review-android-2026-12-20.md](review-android-2026-12-20.md) because another agent edits that one.

**Result: 6 good enough, 13 not good enough** (19 screens, 17 log rows).

## Per screen

| Log row | Screen (file) | Faults | Good enough |
|---|---|---|---|
| 7 | Contact, person (07-contact-person) | The name shows three times: "~Hans" in the title, "Navn: Hans (deres eget)" and "Annoncerer som: ~Hans". The "~" is not explained anywhere. In the RUTE group "Spor ruten" has no tile, but "En beskeds rejse" has one (rule 12: all rows in a group have a tile, or none). | yes |
| 7 | Contact, repeater (07-contact-repeater) | The subtitle "Repeater · direkte" repeats "Repeater" from the title. The row "Administrér denne node" uses "node" and "over LoRa", and its subtitle wraps to 3 lines. The address row "Kopiér hele adressen · e5b6c553…" shows raw hex as the value. "Skriv" to a repeater is unclear: what happens when you write to a repeater? | no |
| 8 | Safety number (08-safety-number) | Nothing important. The "~" before Hans shows twice in the intro. | yes |
| 9 | Manage node (09-manage-node) | The title is English: "Manage Repeater uden navn · e5b6". It is built as `"Manage " + label` in `ManageNode.kt:80`, so it is never translated. The title is large and wraps to 2 lines, but a sub-page title is 17 sp and one line. The page says "node" 6 times ("denne node", "Hvem noden hører", "NODENS INDSTILLINGER", "Spørg efter nodens indstillinger"). Jargon in the Simple view: "Over LoRa koster hver byte sendetid", "airtime" (English) and "Kort status / Fuld status". It has 3 filled primary buttons on one screen. | no |
| 19 | Nickname dialog (19-nickname-dialog) | The title "Dit navn for 3bc51a73" is wrong and shows raw hex. It reads "your name for", but the dialog gives the contact a nickname. The source is `Chats.kt:1314` `tr("Your name for {0}", shortAddr(addr))`, which shows the address instead of the name. It should say "Giv ~Hans et kaldenavn" (rule 20: a verb and an object). | no |
| 21 | Area sheet (21-area-sheet) | It has 8 radio choices plus a text field, which is more than 7. The difference between "Overalt" and "Danmark" is not explained. The radio choices save at once, but the free field has its own "Gem" next to it, so the sheet mixes two save patterns. The footer is clear. | no |
| 22 | Node picker "Vælg en enhed" (22-node-picker) | The sheet runs under the status bar. The title and the close button sit in the clock and battery row. "17 af 70 vist" is a long list with no search. People and repeaters are mixed, with no avatars or tiles. Every name starts with "~". | no |
| 40 | Backbone (40-backbone-page) | The title "Backbone" is English jargon, although the list that leads here is called "Internetservere" (`Network.kt:78`, `BACKBONE("Backbone")`). The Simple view shows "Server (dedikeret backbone)", "Regioner: 2" and the raw "Adresse 43916f06". It also shows the call test (Musik, Ekko, "tabte pakker") and the speed test ("Fem sekunders data fra backbonen"). Info is loose text lines, not rows. The top card holds only "Må:rse-server". | no |
| 49 | MeshCore (49-meshcore-page) | "Backbone" appears 4 times: the diagram label, the violet section title, "backbone-server" and the field label "Backbone HTTPS-adresse". The raw URL `https://nj01.dk.eu.maarse.dk/` can be edited in the Simple view. The same explanation shows twice: "MeshCore er et andet radionet …" and "MeshCore er et separat radionetværk …". Below the one button the screen is empty. | no |
| 53 | Sound dialog "Grupper" (53-sound-dialog) | The sheet runs under the status bar, as row 22 does. Two groups have the same title, "PÅ TELEFONEN". "Volume" is translated as "Mængde" (`i18n/da.json:2452`); it should be "Lydstyrke". The built-in tones have no length and no play button, although the tone picker rule asks for both and the Tones page has them. It has 9 choices plus 3 navigation rows. | no |
| 58 | Tones (58-phone-tones) | The segment says "Mobil", but every other screen says "telefon". The play button is a phone handset with a play badge, which reads as "call". Otherwise clean. | yes |
| 85 | Page QR (85-page-qr) | The raw `maarse://43916f06…` link (32 hex characters) is in monospace and wraps, with a lone "6/" on the last line. The page header subtitle names the host "Repeater uden navn · 4391 · dir…", cut off, while the page itself is called nj01. The page body is English, but that is server content. | no |
| 89 | Tools, opened from the "Fejlfinding" shortcut (89-troubleshooting) | The shortcut opens the whole Tools page at the top, not the Troubleshooting section. "Forbindelsestest" wraps to 2 lines, so the two cards in that row have different heights. The rest is clean. | yes |
| 93 | Are you OK? (93-are-you-ok) | "Radio uden navn · 0000" is offered as an alarm recipient. A code of 0000 looks like an empty, all-zero address, which should never be a choice for who gets your alarm. The list shows "~hans" in lower case, but the contact card and the node picker show "~Hans", so it may be a duplicate. The third label in the chain is the fragment "får alarm" until someone is chosen. | no |
| 93 | Are you OK? guide 1/5 (93-are-you-ok-guide) | It has the same "· 0000" entry. The step has no "Hvorfor?" card (rule 13). The rest follows the guide pattern. | no |
| 109 | Found on this trip (109-found-on-trip) | The English "war driving" is in the Danish sentence "Start war driving og kør". The empty state has no button (rule 15 and the empty-state pattern: one button that starts the guide or the action). | no |
| 110 | War driving first trip guide 1/4 (110-war-first-trip-guide) | The title pill is cut off: "Din første tur med signal…". The missing radio shows as a red box with no button, and "Næste" is dimmed, so the step is a dead end. It should be an amber prerequisite line with "Forbind radio". "ankre" (anchors) is jargon. | no |
| 115 | Channel guide steps 2 and 3 (115-channel-guide-step2, 115-new-group-step3) | Good. Step 3 is mostly empty, which is fine for one field. | yes |
| 118 (+117) | Members, with the invitation (118-members) | "Invitationen indeholder ingen nøgle" is technical. The heading "Medlemmer" looks like body text. It is a dialog with a list and actions, but rule 16 says choices go in a bottom sheet. Each person has a bare "Send". The QR image has the English content description "QR code of the invitation" (`PrivateGroupsUi.kt:135`), so screen readers read it in English. | yes |

## Faults in priority order

1. **Manage node** (`ManageNode.kt:80`, contact row `Chats.kt:1476`): the English title "Manage …" is not translated and wraps to 2 lines. "node", "LoRa", "byte", "sendetid" and "airtime" show in the Simple view.
2. **Nickname dialog** (`Chats.kt:1314`, `i18n/da.json:3230`): "Dit navn for 3bc51a73" has the wrong meaning and shows raw hex instead of the contact's name.
3. **Backbone page** (`Network.kt:78` and `BackbonePage` `Network.kt:550-611`): the English title, the raw address, "dedikeret backbone", "Regioner" and the call and speed tests all show in the Simple view.
4. **MeshCore page** (`Me.kt`, `MePage.MESHCORE`): "Backbone" appears 4 times, the raw URL field is in the Simple view, and the explanation is written twice.
5. **Full-height sheets run under the status bar** (shared `Sheet` in `Design.kt`; seen in `NodePickerSheet` `TripToolsScreens.kt:104` and `SoundDialog` `SoundSettings.kt:72`): the title and close button collide with the clock and battery.
6. **War driving first trip guide** (`TripGuides.kt:213`): a red box with no fix button and a dimmed Next make a dead end. The title pill is cut off, and "ankre" is jargon.
7. **"Radio uden navn · 0000" as an alarm recipient** (`AreYouOkPage` and `OkGuide`, `TripToolsScreens.kt:126-147`): an all-zero code in favourites, chats or nicknames should not be a choice. "~hans" and "~Hans" may be the same person twice.
8. **Sound dialog** (`SoundSettings.kt:94-118`): "Mængde" should be "Lydstyrke", "PÅ TELEFONEN" appears twice, and the tones have no play button or length.
9. **Found on this trip** (`WarFoundPage.kt`): "war driving" in Danish text, and the empty state has no button.
10. **Page QR** (`PagesScreen.kt:320`): the raw 32-hex link wraps with a lone "6/". The host shows as "Repeater uden navn · 4391 · dir…", cut off.
11. **Contact, repeater** (`ContactPage`, `Chats.kt:1339-1480`): "Repeater · direkte" repeats the type, "Administrér denne node" uses jargon in 3 lines, and the hex address is shown as the value.
12. **Area sheet** (`AreasUi.kt:73`): 9 choices, two save patterns, and the difference between "Overalt" and "Danmark" is not explained.
13. **Node picker** (`TripToolsScreens.kt:104`): 70 entries with no search, people and repeaters mixed, no avatars.
14. **Small faults:** in the Contact (person) RUTE group one row has a tile and one does not. The name shows 3 times with an unexplained "~". The Members dialog has the technical "nøgle" sentence, a dialog where a sheet belongs, and the English QR description. The Tones page says "Mobil" and its play icon looks like a call button. The "Fejlfinding" shortcut does not scroll to Troubleshooting. The Are you OK guide has no "Hvorfor?" card.

## Notes on the log rows

- Row 115: `NewGroupDialog` (`PrivateGroupsUi.kt:39`) and `JoinInvitationDialog` (`PrivateGroupsUi.kt:63`) are never called. Making a group and joining by invitation both go through the channel guide (steps 2 and 3), so row 115 counts as seen through the guide.
- Row 117: the invitation (QR, Copy link, Send as a message) was seen inside the Members dialog. `InviteDialog` itself is only offered for key-based private groups (`Chats.kt:687`, `Node.inviteLink`), so the row stays not seen.
- Row 46 (Pages in network) opens the Explore tab (`Shell.kt:232`). It is the same screen as row 3.

## Rows still not seen, and how to reach them

Traced in the code under `android/app/src/main/java/dk/maarse/app`. Only taps that navigate are listed. Each route stops before a send, start, connect or delete.

**(a) Reachable in the Simple view**

| Row | Route |
|---|---|
| 14 Delete chat | Chat > ⋮ > "Slet chatten". This only opens the confirm (`Chats.kt:694`, `DeleteChatDialog`); tap Annullér. |
| 25 Welcome | You > Hjælp og om > "Vis velkomsten igen" (`YouPages.kt:855`). Step 1 only; Back returns home. |
| 29 Connection sheet | You > Radio > tap the status hero > "Forbind" (`YouPages.kt:640`). Also Radio > Forbindelse when a radio is set (`:658`), or the "Ikke forbundet" banner. |
| 31 Sensor detail | You > Sensorer > "Sensor 0139". |
| 33 Sensor design | You > Sensorer > Ny > pick a kind (`Shell.kt:444`). |
| 34 Edit a rule | Sensor design > tap a rule (`SensorsUi.kt:1087`). |
| 35 Test and send | Sensor design > Test og send (opens the page; do not send). |
| 37 Owners, 38 Alarm history | Sensor detail > Ejere / Alarmhistorik (`SensorsUi.kt:456/465`). |
| 51 Role and regions | You > Netværk > "Rolle og regioner" (`Network.kt:173`, no Advanced check). |
| 55 Firmware | You > Netværk > Repeatere > "Opdatér en repeater" (`Nodes.kt:189`; it only opens the page), or search "Firmware" in You. |
| 56 New radio by cable | Search "kabel" / "Ny radio med kabel" in You (`YouPages.kt:278`; not marked Advanced in search). |
| 57 Radio tones, 59 Bluetooth, 105 Battery and temperature | Search in You ("Radiotoner", "Bluetooth", "Batteri"). Without a radio only the empty or prerequisite state shows (`Experimental.kt:130` for battery). The full content needs a radio (c). |
| 70 Following this phone | Profil og konto > "Følger denne telefon", only when this phone is the node or a server (`Account.kt:374-378`, `Node.hostBase()`). The capture skipped the Profile area by instruction. |
| 72 Android Auto | You > Hjælp og om > Android Auto (`YouPages.kt:856`). |
| 73 Backup and restore | Profil og konto > Backup og gendannelse (`Account.kt:364`). Skipped by instruction. |
| 75 Link this device | Profil og konto > Enheder > Tilknyt (`Account.kt:360`). This only opens the guide. Skipped by instruction. |
| 84 Offline map | Kort > layers button > "Brug uden internet" (`Map.kt:280`), or the same chip above the map (`Map.kt:205`). |
| 86 Page send | Udforsk > a page > ⋮ > "Send i en chat" (`PagesScreen.kt:316`). This opens the chat list sheet; do not pick a chat. |
| 113 Game picker | A direct chat with a person > ⋮ > "Spil et spil", or the game icon in the empty message field (`Chats.kt:685/913`). Opening it does not start a game. |
| 116 Join via invitation | `JoinInvitationDialog` is never called. Joining is New chat > Kanal eller gruppe > "Deltag med en invitation" > Næste, which only shows the paste field. |

**(b) Advanced view only**

44 All numbers, 45 Log (`Network.kt:185-186`); 62 Internet and sharing (`Network.kt:175`, also needs phone or server mode); 63-67 Connected apps, apps guide, APRS, MQTT, Satellite (`YouPages.kt:341`); 68 ATAK (`AppsUi.kt:49`); 69 Server on this phone (`Network.kt:176`); 71 Administrators (`Network.kt:174`); 96 Network crawl, 97 DHT check, 99 Antenna aiming, 102 Spectrum, 103 Recordings, 104 GPS, 107 Traffic (`ADVANCED_PAGES`, `YouPages.kt:359`); 111 Change several repeaters (`Nodes.kt:188`; "Opdatér en repeater" opens Firmware, not this page).

**(c) Needs hardware, a message or an action**

- 10 MeshCore nodes: needs MeshCore access. Then You > Repeatere > a row with the violet MeshCore tag (`Nodes.kt:181`), or Chats > Search > a MeshCore node (`Chats.kt:455`). The MeshCore page on the phone shows no access yet.
- 17 Picture choice: needs a picture attached and sent over LoRa (`Chats.kt:844`).
- 18 Full image: needs a picture in a chat.
- 23 Call: needs a call.
- 26-28 Welcome account, share and radio: they only come after "Forbind" in the welcome flow (`Me.kt:569-575`).
- 36 Outputs and relays: needs a sensor with outputs (`SensorsUi.kt:455`).
- 60 Own code and pairing failed: needs Bluetooth pairing with a radio (`Shell.kt:294-295`).
- 61 Radio picker over Bluetooth: Connection sheet > choose a radio starts a Bluetooth scan (`Me.kt:231`).
- 74 Backup dialogs: need the backup action.
- 76 Device sheet: needs a linked device (`Account.kt:349`).
- 92 Check-in dialog: needs a running "Er du OK?" check-in (`Shell.kt:296`).
- 114 Game board: needs a game in a chat.
- 117 Invite dialog: needs a key-based private group (`Chats.kt:687`).

## Status (2026-12-20, working copy)

Built and tested with unit, browser, translation and documentation checks. Not yet seen on a phone.

| Fault | Android | PC client |
|---|---|---|
| 1 Manage node | Fixed: translated 17 sp title, plain words, one filled button; Short/Full and radio settings in Advanced or Details | Fixed (Details, Advanced, wording) |
| 2 Nickname dialog | Fixed: "Nickname for {name}" | Fixed |
| 3 Backbone page | Fixed: "Internet server"; address, version, regions, call and speed tests under Details | Fixed (card: version, roles, tests under Details) |
| 4 MeshCore page | Fixed: one explanation, no "Backbone" on the page, address under Details | Fixed |
| 5 Sheets under status bar | Shared sheet and the four other sheets have status bar padding; not checked on a phone | Not applicable |
| 6 War driving guide | Fixed: amber line with Connect radio, shorter title, no "anchors" | Fixed (Connect radio button) |
| 7 Alarm recipient | All-zero addresses are not offered; unnamed last and folded. "~hans"/"~Hans" not changed (different addresses) | Same |
| 8 Sound dialog | Fixed: Lydstyrke, headings, length and play button | Not present |
| 9 Found on this trip | Fixed: "Signalkort" everywhere in Danish; empty state has a button | Fixed (shared translation); no empty page |
| 10 Page QR | Fixed: link under Details; unnamed host is "Server 4391" | Fixed (link under Details) |
| 11 Contact, repeater | Fixed: no repeated type, one-line manage row, hex in Advanced only. "Write" kept | Fixed |
| 12 Area sheet | Fixed: 3 choices with notes, the rest and the free field under More areas | Fixed |
| 13 Node picker | Fixed: search, people first, unnamed folded, avatars | Fixed for the people picker |
| 14 Small faults | Fixed: tiles, name once and "~" explained, Members sheet, Phone and phone icon, shortcut to Troubleshooting, "Why?" card | Fixed where present ("~", invitation text, "Why?" card) |

- `NewGroupDialog` and `JoinInvitationDialog` had no callers and are deleted.
- "Radio uden navn · 0000" is a direct chat on the dev phone (a game invitation that ended with "address not found"). Only the first four characters are visible on screen, so it is not confirmed that the address is all zeros.
