# PC web client review pass (pc6 screenshots, 2026-12-20)

> **Type:** review notes · **Status:** judged from screenshots; faults fixed in the PC client on 2026-12-20 (see the status table below). Not re-captured yet.

Source: the pc6 screenshot run (headless Edge, Danish, Simple view except rows 82 and 99; 1400 px and 1000 px; fresh test host with no radio, no peer and no network). Empty states are expected on that host and were judged as empty states. Rules: [android-design-direction.md](android-design-direction.md). Inventory: the PC table in [review-log.md](review-log.md) (that file is not edited here).

Danish UI text comes from `i18n/da.json` (shared with the Android app). It is keyed by the English text in `maarse-client/index.html`. Line numbers below are for `maarse-client/index.html` in the working copy of 2026-12-20.

## Fix status (2026-12-20)

"Fixed" means changed in `maarse-client/index.html` and `i18n/da.json` and checked by the automatic tests, not yet by a new screenshot run. "Android" says what was done for the shared keys or the same fault in the app.

| # | Fault | Status | Notes |
|---|---|---|---|
| 1 | English in the Danish UI | Fixed | Palette commands and places go through `t()` and the filter matches the Danish text; footer words, "Link device" (new key, Android `Account.kt` uses it too), "Download" → "Hent" (shared with Android), "Web address" label translated before the `*`, and the `*` is explained in the tooltip; Sight select texts added |
| 2 | Empty wizard icons | Fixed | `host`, `people`, `user` instead of missing symbols (also in the radio setup) |
| 3 | MeshCore error in Chats | Fixed | One amber line with "Try again", only for a person who uses MeshCore; no line when the account has no access; the MeshCore section stays out while nothing can be shown |
| 4 | Jargon in Simple view | Fixed | All eleven places reworded (node, announce, TCP, bytes, dBi, packets, zoom, 32 characters, Enter, legend). The map legend shows Strong, Medium and Weak in Simple view (PC and Android); Android "Which packets were heard" and "(32 characters)" reworded too |
| 5 | Wrong step counters | Fixed | The account step stays counted once shown; Set up a radio says "Part n of 5", matching its side list |
| 6 | Name asked three ways | Fixed | The name dialog is the one ask; the bar under the composer is removed |
| 7 | Small dialogs differ | Partly | `editDialog` has one right-aligned footer (Close, then the main button); "Gem" → "Gem navn". Pass 2 work: the picture-size dialog is now a normal dialog with one footer, the nickname dialog says Close and "Save nickname", the camera dialog opens above the guide. Not done: folding the long explanations into "Why?" cards, and the X in the offline map dialog |
| 8 | Wizard step 4 path | Fixed | Points to You in the Advanced view |
| 9 | Wizard step 5 text | Fixed | Says that Profile and account opens and links this computer |
| 10 | Sensors page without sensors | Fixed | Empty scene with "Start the guide"; USB sentence rewritten; the rules card shows only with sensors; new subtitle |
| 11 | Map | Fixed | No dangling separator, help paragraph folded, repeater letter ignores the `dk_` prefix |
| 12 | Raw hex on You pages | Fixed | The profile card shows the raw address only in the Advanced view |
| 13 | Connection popover | Partly | Shows "This computer" instead of "maarse-host"; the Chrome/Edge note is hidden where USB and Bluetooth work; the link looks tappable. Not done: Disconnect order and a radio/internet line |
| 14 | Service page | Fixed | Stop is a red outlined button, Restart confirm is primary, the confirm card sits under Control, subtitle no longer first person. "host" wording is still an open item |
| 15 | Storage and web access | Partly | Positive switches (Keep history, Let phones find this computer, Open the browser at startup); "Default x." hints no longer repeated. Page title not changed |
| 16 | Guides | Partly | No Back on step 1 of a guide; the Pages dialog has "Your Pages" as the main button. Channel guide not changed |
| 17 | Danish number format | Fixed | 22,5 MB in Danish |
| 18 | Welcome | Partly | Selected language is filled with the accent colour; the first-start card is no longer fixed height; the name field has a placeholder. Not re-captured at both widths |
| 19 | Send in a chat | Fixed | "Close" instead of "Annullér"; chat rows have an avatar (initial, or # for a channel) (pass 2 work) |
| 20 | Sound per kind | Fixed | "Lyd for denne type besked" |
| 21 | 1000 px | No change | Nothing was found |

## Capture problem first

17 of the screenshots show a stale "Send i en chat" dialog stacked on a stale page QR dialog, with the name prompt under them. The page under test is dimmed and mostly hidden. This affects rows 8, 9, 30-40, 57 and 100. Those rows are **not judged**. They need a new capture with all dialogs closed, or a page reload between shots. The run probably opened `pageQrDialog()` and `pageSendDialog()` (rows 72-73) before these shots and never closed them.

Worth checking in the app as well: an open dialog stays open when the view changes under it (for example `setView`, or Ctrl+1-4 from the keyboard). In normal use the menu is under the scrim, so this is low priority.

## Faults in priority order

### P1: must fix

1. **English in the Danish UI.**
   - Ctrl+K palette (row 61). `paintPalette()` (~19808) sets `translate: false` on the item text span, so the commands stay English even though `da.json` has them: "Map", "Explore", "You", "Settings", "New chat", "Announce now", "Sync now" and "Open the connection menu". The span is marked this way to protect chat names. Translate the command and place items with `t()` when the list is built. Keep `translate: false` only for chat, channel and node names. The filter also matches the English text only, so a Danish user who types "kort" does not find Map.
   - Palette footer `↑ ↓ move · Enter open · Esc close` (line 2260): "move", "open" and "close" are missing from `da.json`.
   - "Link" (link a device dialog, row 67, line 7440): `da.json` maps "Link" to "Link". Suggest "Forbind enheden". The same key is the primary button in Android `Account.kt:453`, so the fix in `da.json` fixes both apps.
   - "Download" (offline map dialog, row 75, line 19199; service log, line 16033): `da.json` maps "Download" to "Download". Suggest "Hent". Android `MapTilesUi.kt:174` and `OfflineMapUi.kt:88` use the same key.
   - "Web address \*" (Storage, row 82): line 15754 builds the label as `label + " *"`, so the text no longer matches the key "Web address" and stays English. The asterisk is not explained either. Translate the label first, then add the mark, and say what it means (set on the command line).
   - Sight tool select (row 32, visible behind the stale dialog): "Rough (45° to either side)", "Fairly sure (20°)" and "Very rough (70°)" (lines 10609-10610) are missing from `da.json`.
2. **Empty icon tiles in the first-start wizard (row 95, steps 3 and 5).** `opt()` asks for `#i-pc`, `#i-users` and `#i-person` (lines 8770-8790). None of these symbols exist, so "På denne computer", "Følg en anden computer", "Opret min konto" and "Knyt til min anden enhed" show empty squares. Existing symbols: `i-host`, `i-people`, `i-user`.
3. **MeshCore error in Chats on a fresh account (seen in rows 72, 73 and wizard step 7).** The line `#mc-linknote` (line 15252) says "MeshCore er ikke tilgængelig. Denne konto har … MeshCore-adgang på serveren. Prøver igen…". The MeshCore section under it repeats "MeshCore er ikke tilgængelig endnu". Problems:
   - It is in violet body text. Violet is a MeshCore marker only, and a fault is amber.
   - It breaks rule 2: only an alarm or "not connected" may sit above the chat list.
   - A Simple-view user who never asked for MeshCore sees an error with no action.
   - It says the same thing twice.

   Show nothing in Chats until the person turns MeshCore on, or show one amber line with a fix.
4. **Jargon in Simple view.**
   - New chat (row 60, line 2249): "Du kan skrive til en node, når din node har hørt dens annonce." The "node → device" sweep (1fd525a) missed this line.
   - First-start radio question (wizard step 7): "computeren er stadig noden" and "porten vælges i indstillingerne bagefter".
   - Set up a radio, step 1 (row 94, line 8313): "maarse-host" and "Radioer, rolle og regioner". This also goes against [who is the node](../concepts/who-is-the-node.md): when the computer is the node, the radio has no role.
   - Your name dialog (row 64, line 7253): "Sendes i dine annoncer", "~Kasper" and "Højst 24 bytes; tomt = intet navn".
   - Sharing in announces (row 65, line 7267): "annoncerede position" and "også over TCP". "Regnes altid som på farten…" (line 7274) is hard to follow.
   - Site of a fixed radio (row 66): "Forstærkning, dBi", "effekt" and "dækningsbilleder" all show in Simple view.
   - Wizard step 4 (line 8843): "Hvilke pakker der blev hørt".
   - Offline map (row 75): "zoom 0–10" and "zoom 0–13".
   - Link a device (row 67): "(32 tegn)", and "tryk derefter Enter" although the dialog has a button.
   - Map subtitle (line 18764): "Enheder, der deler en position i deres annoncering" is a sentence fragment and uses jargon.
   - Signal map legend (row 100, line 4655): "0 dB eller mere", "0 til -10 dB" and "under -10 dB".
5. **Wrong step counters.**
   - The first-start wizard says "Trin 5 af 6" on the account step, and then "Trin 5 af 5" on the radio question that follows.
   - Set up a radio says "Trin 1 af 9" (line 8586), but its side list shows 5 phases (`WZ_PHASES`, line 8066).
6. **The name is asked for three ways at once on a nameless host (rows 20, 60-63).**
   - A blocking modal says "Du skal have et navn for at fortsætte".
   - An inline bar under the composer offers "Ikke nu" (line 4065), which contradicts the modal.
   - The profile card says "Tilføj dit navn".

   The modal also covers popovers and pages. Keep one ask.

### P2: should fix

7. **Small dialogs are not consistent (rows 64-67, 72-75).**
   - The `editDialog` dialogs put a small primary button on the left and "Luk" alone on the row under it.
   - A long explanation sits above the fields, where a folded "Hvorfor?" card should be used.
   - Dialogs close four ways: "Luk" bottom right (60, 70, 72), "Luk" stacked under the primary button (64-67), an X top right (75) and "Annullér" (73).
   - Your name uses "Gem" while the wizard and the chat bar use "Fortsæt" and "Gem navn". Rule 20 asks for a verb with an object, for example "Gem navn".
8. **Wizard step 4 points to a place Simple view does not have:** "Du kan ændre det senere under Dig > Internet og deling". That page is Advanced, and in Advanced view the You list calls it "Tilsluttede apps og tjenester". The wizard also mixes "›" (step 5) and ">" (step 4) as path separators.
9. **Wizard step 5: "Knyt til min anden enhed – Scan koden, der vises på din telefon".** A PC usually has no camera, and the PC's own link flow (row 67) is to paste an address. Check what the PC really asks for and say that.
10. **Sensors page with no sensors (row 88).** The page opens straight into guide step 1, "Tænd sensoren · Trin 1 af 5", with "Brug denne sensor".
    - Rule 15 asks for an empty scene with one "Start guiden" button.
    - "Et nyt print gøres klar over USB … Det er det første kort på næste trin" is jargon and unclear.
    - The card "Reglerne kører på selve sensoren…" shows before any sensor exists.
    - The page subtitle "Til dig: favoritter og dine egne" (line 20569) does not say what the page is.
11. **Map (rows 75, 96).**
    - Repeater rows end in a dangling separator ("Repeater ·" with nothing after it).
    - A long help paragraph sits in the side panel ("Venner vises her … Under Profil og konto vælger du det samme for dig selv.").
    - Every repeater avatar is "D", from the `dk_` name prefix.
12. **Raw hex on every You page.** The profile card shows "ea9401f9663e7fb11df…" next to "Tilføj dit navn". On Profil og konto the address is also shown again as "dc6b…10 · tryk for at kopiere", so it appears twice in two formats (row 67). Rule 10 says no value is shown twice on the same page.
13. **Connection popover (row 62).**
    - It shows "maarse-host" (also in the pill) where people read "Må:rse" or "denne computer". See the product name rule in CLAUDE.md.
    - "USB og Bluetooth kræver Chrome eller Edge." shows even when the page runs in Edge.
    - "Afbryd" is the only action and the first one.
    - There is no line about the radio or the internet. Android's ConnectionSheet has "Vælg en radio · Min hjemmecomputer".
    - "Sådan forbinder denne computer" does not look tappable.
14. **Service page, restart confirm (row 99, Advanced).**
    - "Stop værten" is a filled orange-red button. Rule 14 asks for a red outlined button.
    - The restart confirm uses the red verb "Ja, genstart" although a restart is not destructive.
    - The confirm card appears under the "Detaljer" fold, away from the button that opened it.
    - The subtitle is in the first person ("kan jeg genstarte det?").
    - "værten" is already an open item on other rows.
15. **Storage and web access (row 82, Advanced).**
    - The checkboxes are phrased in the negative ("Gem ingen historik", "Lad ikke telefoner finde denne computer", "Åbn ikke browseren ved start"). Use positive switches.
    - The page title "Denne computer" does not match the row that opens it.
    - "Standard …" under every field adds clutter.

### P3: polish

16. **Guides without the guide component.**
    - Get started with Pages (row 74) is a text dialog with "Luk" as the primary button.
    - The Share your own Pages guide (row 96) shows "Tilbage" on step 1, has one green line, and leaves a large empty card.
    - The channel guide (row 70) has "Trin 1 af 3" as text, with no illustration and no step dots.
17. **Danish number format:** "22.5 MB" should be "22,5 MB" (row 75).
18. **Welcome (row 95).**
    - The selected language segment is not filled with the accent colour.
    - The wizard card has a fixed height, so there is a large empty area under the content on every step, at both widths.
    - The name step (93) has an empty field with no placeholder. Elsewhere the field says "Dit navn".
19. **Send i en chat (row 73).** It says "Annullér" where other dialogs say "Luk". The chat rows are bare text with no avatar.
20. **Sound per kind (row 20).** The subtitle "Lyd for en slags besked" (line 19555) is awkward Danish, for example "Lyd for denne slags besked". The tone list itself is hidden by the name prompt.
21. **1000 px.** No clipping found. The profile card name "Tilføj dit navn" wraps to two lines.

Good enough as seen: New chat (60, apart from fault 4), area sheet "Hvem får dine beskeder?" (69), channel guide (70, apart from fault 16), page QR (72), Set up a radio layout at 1000 px (94), wizard steps 1-3 layout (95, apart from faults 2, 5 and 18).

## PC inventory rows judged

| Row | Page | Verdict |
|---|---|---|
| 20 | Sound per kind | Partly: header and first two tones; list hidden by the name modal (faults 6, 20) |
| 60 | New chat (1400, 1000) | Judged: fault 4 (node) |
| 61 | Search and commands | Judged: fault 1 |
| 62 | Connection popover | Judged: fault 13 |
| 63 | Notifications popover | Judged: empty "Intet nyt." is fine |
| 64 | Your name dialog (1400, 1000) | Judged: faults 4, 7 |
| 65 | Sharing in announces (1400, 1000) | Judged: faults 4, 7 |
| 66 | Site of a fixed radio (1400, 1000) | Judged: faults 4, 7 |
| 67 | Link a device (1400, 1000) | Judged: faults 1, 4, 7, 12 |
| 69 | Who gets your messages? (area sheet) | Judged: good enough. The MeshCore send prompt was not reached |
| 70 | Channel or group guide (1400, 1000) | Judged: fault 16 |
| 72 | Show QR code | Judged: good enough (no "Copy link" in the dialog itself) |
| 73 | Send in a chat | Judged: fault 19 |
| 74 | Get started with Pages (1400, 1000) | Judged: fault 16 |
| 75 | Offline map of Denmark (1400, 1000) | Judged: faults 1, 4, 11, 17 |
| 82 | Storage and web access (page only) | Judged: faults 1, 15. File editor not reached |
| 88 | Sensors page (1400, 1000) | Judged: fault 10. Add dialog not reached |
| 93 | Wizard name step (1400, 1000) | Judged: fault 18 |
| 94 | Set up a radio, step 1 (1400, 1000) | Judged: faults 4, 5 |
| 95 | Wizard welcome and steps 3, 4, 5, radio question | Judged: faults 2, 4, 5, 8, 9, 18 |
| 96 | Guide overlay (Share your own Pages, step 1) | Judged: fault 16 |
| 99 | Service restart confirm (1400, 1000) | Judged: fault 14 |

## PC inventory rows not judged

| Row | Page | Why not | Seen with a second test host as peer? |
|---|---|---|---|
| 8 | New private group | Screenshot hidden by stale dialogs | No peer needed: recapture |
| 9 | Join via invitation | Screenshot hidden by stale dialogs | No peer needed: recapture |
| 30-40 | Tools tabs (Are you OK?, journey, Sight, aiming, range walk, fox hunt, spectrum, record, recordings, battery, signal per neighbour) | Screenshots hidden by stale dialogs (only the titles, and the English Sight select in 32, can be read) | No peer needed for the empty states: recapture. Real content (30 with chosen people, 31 a route, 40 neighbours) needs a peer, and 33-39 need a radio |
| 57 | Connect to another maarse-host | Screenshot hidden by stale dialogs | No peer needed: recapture. A second host would let the connected state be seen too |
| 100 | War driving page and delete confirm | Page hidden by stale dialog; no trip, so no delete confirm | No: a trip needs a radio and a position (or a saved trip file put into the data folder) |
| 5 | Safety number | No contact | **Yes**: add the peer as a contact |
| 6 | Invitation | No private group | No peer needed: create a private group on the test host. A peer helps to see a joined group |
| 7 | Group members | No private group | Partly: one member works alone. Join, let in and remove need the peer |
| 68 | Device name | No linked device | **Yes**: link the second host as a device of the same account |
| 71 | Give this contact a name | No contact | **Yes** |
| 76 | Picture size for LoRa | Needs a picture in the file picker | No peer needed: set the file input over CDP (`DOM.setFileInputFiles`) |
| 77 | Full-size picture | Needs a picture in a chat | **Yes** (send to the peer), or a picture on a channel |
| 78 | QR scanner | No camera | No: start Edge with `--use-fake-device-for-media-stream` |
| 79 | Pairing failed | Needs a failed Bluetooth pairing | No: hardware |
| 80 | Own Bluetooth code | Needs a radio | No: hardware |
| 81 | Update prompt | Needs a host update to be offered | No: needs an update source that offers a newer version |
| 83-87 | Games: list, play, board, how to play, word lists | Need a contact or a game in a chat | **Yes**: start a game with the peer |
| 88 dialog, 89 | Add a sensor or pin; own I2C sensor | No Add button without sensors; the page opens the guide instead | No: needs a sensor radio, or a way into the catalogue from the guide |
| 90-92 | Sensor value, send to sensor, sensor sheet | Need a sensor with values | No: needs a sensor radio |
| 97 | Account creation overlay | Gone before the first screenshot (about 120 ms) | No peer needed: capture right after Continue, or slow the CPU over CDP |
| 98 | Are you OK? alert | Needs a check-in from another person | **Yes**: the peer sets up Are you OK? with this host as receiver and lets it run out |
| 82 file editor | Storage file editor | No file in storage | No peer needed: put a file in the host's storage folder |

Rows 1-4, 10-19, 21-29 and 41-56, 58, 59 were not part of this run. Their status in review-log.md is unchanged.
