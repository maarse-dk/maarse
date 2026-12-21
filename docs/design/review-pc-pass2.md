# PC web client review, pass 2 (pc7 screenshots, 2026-12-20)

> **Type:** review notes · **Status:** judged from screenshots; faults fixed in the PC client on 2026-12-20 where the table below says so. Not re-captured yet.

Source: the pc7 screenshot run. Two test hosts (A on 127.0.0.1:8091 with a XIAO, B on :8092 with a Tag) had real radio traffic. A and B were contacts, shared a private group, and were linked to one account for a while and then unlinked again. Headless Edge, dark theme, Danish, Simple view, 1400 px and 1000 px. Rules: [android-design-direction.md](android-design-direction.md). Pass 1 and its fix table: [review-pc-pass.md](review-pc-pass.md). Items marked fixed there are not repeated here.

Line numbers are for `maarse-client/index.html` and `i18n/da.json` in the working copy at 23:10 on 2026-12-20.

## Capture notes

- **Two builds.** Rows 8, 9, 30-40 and 57 were taken at 21:24-21:27 with the exe built before 22:18. Those shots still show "maarse-host" in the pill and the raw address in the You card. Both were fixed in pass 1 (items 12 and 13), and the later shots show the fix. These two items are not repeated.
- **Danish texts added after the capture.** The test exe (22:20) has `index.html` and `da.json` built in (`maarse-host/src/web.rs:16`, `maarse-host/src/i18n.rs`). Both files changed again at 23:08-23:09, so some English texts in the shots already have a Danish key in the working copy: the Sensors subtitle, the empty scene, the step 1 hint and the Sight select texts. They are listed as **recheck** below, not as faults.
- **How I traced English text.** I ran each text through a copy of the lookup in `maarse-client/i18n.js` (`compile`/`core`) with the working-copy `da.json`. "No key" means the text stays English with today's files.
- **Not reached:** row 90 (value pop) and row 92 (sensor sheet). Both need a sensor that this host owns: Sensor 0139 is only heard, and claiming it would change it. Row 91 was seen only in the designer's own "Send til sensoren" dialog. In `07-group-join-request-1400.png` no join request is waiting; it shows the same state as `07-group-members-1400.png`.

## Fix status (2026-12-20)

"Fixed" means changed in `maarse-client/index.html` and `i18n/da.json` and checked by the automatic tests, not by a new screenshot run. Android: shared texts follow `da.json`; Android-only changes are named.

| # | Fault | Status | Notes |
|---|---|---|---|
| 1 | Camera dialog behind the guide | Fixed | The scanner scrim is z-index 100, above the guide (90). The other dialogs that open from a z-index 90 dialog are already at 94 or 95 |
| 2 | Epoch date in the contact panel | Fixed | `firstAt * 1000`. Android computes its date from milliseconds already |
| 3 | MeshCore notice mixes languages | Fixed | Each piece goes through `t()`, the generic `"MeshCore {0}{1}"` key is replaced by exact keys for node, chat, repeater, room, sensor; the MeshCore cache is cleared when the device leaves the account |
| 4 | English with no path to Danish | Fixed | "My sensor", the catalogue date line, "Chip" + catalogue name, the sent-file bubble, the Sight select, error and placeholder |
| 5 | Designer names the wrong board | Partly | A new sensor starts with the board of the radio found over USB (XIAO or Heltec); the pill says "This computer is connected" and names the board in Advanced view only; the board note in the catalogue is Advanced only. The designer asks "Which board?" in a select when no radio is found (no separate step) |
| 6 | Stale games and chats after unlinking | Partly | Done: an invitation nobody has answered for 7 days is dropped by the shared games code (host and Android, with a test). Not done: removing chats with the account's old address after an unlink |
| 7 | "maarse-host" and "vært" | Fixed | Page title "Another computer", buttons "Connect" and "Forget this computer", Spectrum text says what is missing, pill reworded. Other `maarse-host` words in Advanced titles remain |
| 8 | Sight called camera on a PC | Fixed | Simple name "Which way is it?", hub subtitle "Cross bearings to find a radio"; the "No position" line is amber, not a red box. Android keeps the camera wording (it has a camera) |
| 9 | Destructive buttons filled | Fixed | `danger outline` for Remove from the account, Delete/Leave group, Remove member (now red), Delete my data, Delete the map, Delete (Pages), Remove device and the danger confirm button. Android already used the outlined `DestructiveButton` |
| 10 | Jargon in Simple view | Partly | Done: contact panel (Type and Open in Nodes only in Advanced; "Trace route" → "Vis ruten"), neighbour names and axis, Record and Spectrum texts, picture size title, send-to-sensor byte line (Advanced only), invitation placeholder, safety-number text, click instead of tap on the PC. Not done: Record dialog labels "administratorer"/".msr" in every place |
| 11 | Two entries to one function | Fixed (PC) | Decision: the guide "Kanal eller gruppe" is the one entry (link or QR by camera or picture); the unreachable pages `joininvite` and `newprivate` are removed |
| 12 | Sensor guide crowded | Partly | Step 1 button is "Next" (PC and Android). Step dots added (steps 1 and 2); splitting step 2 not done |
| 13 | Dialogs close in different ways | Partly | Picture dialog is a normal dialog with one Close footer; nickname dialog "Close" + "Save nickname"; camera keeps Cancel (it stops the camera). Game board X and I²C dialog not done |
| 14 | Image viewer small | Fixed | The picture is scaled to fill the window (up to 4 times) when it opens |
| 15 | KB with a dot | Fixed | `toLocaleString` with one decimal |
| 16-25 | P3 polish | Partly | Fixed: 17 (spelling "Jeg er OK", "om 4 min 45 s"), 18 (points to New chat), 24 (no tilde in the nickname title). Not done: 16, 19, 20, 21, 22, 23, 25 |

## Faults in priority order

### P1: must fix

1. **The camera dialog opens behind the guide (row 78).** From New chat › Kanal eller gruppe › "Deltag med en invitation" › "Scan med kameraet", the scanner opens under the guide, and only its bottom edge with "Annullér" shows (`78-qr-scanner-behind-guide-1000.png`).
   - Cause: `scanInvitationCamera()` (line 20027) uses a plain `.scrim`, which is z-index 70 (line 1077). The channel guide scrim is z-index 90 (line 19911).
   - Fix: give the scanner scrim a z-index above 90, or hide the guide while scanning.
   - Check the other dialogs that open from a z-index 90 dialog (lines 2760, 3508, 19911) for the same fault.
2. **The epoch date "21.1.1970" in the contact panel (rows 83 and 85, and on B).** "Beskeder: 5 beskeder siden 21.1.1970".
   - Cause: line 18562 does `new Date(firstAt)`, but `m.ts` is in seconds (line 3661 uses `m.ts * 1000`).
   - Fix: `new Date(firstAt * 1000)`.
3. **The MeshCore notice mixes English and Danish (B's chat list; rows 85 and 98).** It reads "MeshCore is not available. MeshCore kræver en konto. Create one, or link this device to the account on your other device, first." with "Prøv igen" under it.
   - Cause 1: line 15285 builds the line as `"MeshCore is not available. " + mc.link.note`.
   - Cause 2: `da.json` line 3018 has the key `"MeshCore {0}{1}"`. It counts as a generic pattern, so it matches any text that starts with "MeshCore ". {0} becomes "i", the first sentence is never looked up, and the rest is split into sentences.
   - Cause 3: "Create one, or link this device to the account on your other device, first." has no key of its own. Only the whole note from `accountNeededNote()` (line 15311) has one.
   - Fix: translate each piece (`t("MeshCore is not available.") + " " + t(note)`). Replace `"MeshCore {0}{1}"` with exact keys for the `"MeshCore " + kind + " node"` texts (lines 14821, 15236). The same pattern can swallow other MeshCore texts.
   - Also: B used MeshCore only while it was linked to A's account. After unlinking, the line still shows, because `known` comes from `mc.cached` (line 15276). Clear the MeshCore cache when the device leaves an account.
4. **English in the Danish UI that has no working path to Danish:**
   - **"My sensor"** (row 89, the Navn field). Line 21461 puts it in an input value, and `i18n.js` never touches inputs. The key exists (`da.json` 1381). Use `t("My sensor")`.
   - **"(came with this program)"** (row 88, under the catalogue). Line 21376 joins "Sensor list from " + date + " (came with this program)". The pattern "Sensor list from {0}" takes the rest as the variable part, so the bracket stays English. Translate the pieces separately: `t("Sensor list from {0}", day)` and `t("(came with this program)")` / `t("(updated from GitHub)")`.
   - **"Chip TMP117 temperature"** (row 88, catalogue subtitles). Line 21297 builds `window.t("Chip") + " " + sx.name` with the English catalogue name. Use `t(sx.name)` (the key "TMP117 temperature" exists).
   - **Sent-file bubble** "demo-picture.webp (2 KB, image/webp) – the file is not stored in the history" (rows 83 and 84, sender side). Line 16774 builds it in English. Message bodies are drawn with `translate="no"` (line 3902), so the existing key (`da.json` 2140) is never used. Build it with `t(...)`.
   - **Sight** (row 32): the option "Choose a radio" (line 10676), the error "Choose a radio." (line 10635) and the placeholder "135 or SE" (line 10623) have no keys.
   - **Recheck only** (the key was added after the capture): "Readings and alarms from your sensors" (line 20633; in HEAD the generic "{0} sensors" pattern swallowed it), "A sensor sends readings…" and "Start the guide" (lines 20644-20647), "If the sensor is new, the next step prepares it over USB." (line 20948), and the Sight select texts (line 10624).
5. **The sensor designer names the wrong board (rows 88, 89 and 91).** The catalogue card says "Heltec WiFi LoRa 32 V4. Forsyn en sensor fra Ve-pinnen (slukket, mens noden sover) eller 3V3". The designer pill says "Heltec WiFi LoRa 32 V4 · vært forbundet". A's radio is a XIAO.
   - Cause: the new sensor always starts with `board: "heltec_v4"` (line 21091; the select at line 21212 also falls back to it). The pill (line 21189) puts the board name next to "host connected", so it reads as if a Heltec is connected.
   - Fix: take the board from the radio found over USB in step 2 ("Forbind over USB"). If no radio is found, ask "Which board is the sensor?" as a step. Show "Denne computer er forbundet" apart from the board name, or leave it out.
   - The board note uses "noden", "Ve-pinnen" and "3V3", which is jargon in Simple view. Show it only in Advanced view, as line 21215 already does for the designer.

### P2: should fix

6. **Stale games and chats after linking and unlinking (rows 83, 85 and 98).**
   - A's chat with Test B says "3 spil i gang eller inviterede", but the chat shows one chess game and one four-in-a-row invitation. `gmOrdered()` (line 17022) counts every game with that peer, and the strip (line 17038) counts every game that is not finished. Invitations that nobody answers never expire.
   - A also keeps a chat "Radio uden navn · 35f5 vil spille Fire på stribe" from the old account address, and the run log says the remove operation does not remove it.
   - B keeps two "Test A" chats and "Radio uden navn · 89aa" (its own group invitation) after unlinking.
   - Needed: an expiry or a "Remove" for invitations nobody answered, and a clean-up of chats with the account's old address when the device leaves the account.
7. **"maarse-host" and "vært" are still visible.** These go against the product name rule and pass-1 item 14:
   - Row 57: the page title is "maarse-host" (line 13809). The card is "Forbind til maarse-host" (line 13766), and the buttons are "Forbind til denne computer" (although it connects to *another* computer) and "Glem vært" (line 13800). Suggest the title "En anden computer", the button "Forbind" and "Glem computeren".
   - Spectrum (row 36): "Dette kræver en radio forbundet til maarse-host med USB eller Bluetooth." (line 11165). It shows while A's radio *is* connected to the host, so it is wrong as well as worded in jargon. Say what is actually missing.
   - Sensor designer pill "vært forbundet" (line 21189).
8. **Sight on a PC is called "Find med kameraet / Peg med kameraet" (row 32).** Lines 11088, 11099 (`plainToolName`) and 19745 do this. The page then says that a computer has no compass. In the PC client, use the Simple name "Se hvilken vej" (the hub subtitle already says "See which way it is").
   - The "Ingen position…" line is a filled red box. Red is for danger (rule 7). Use the amber prerequisite line, with "Brug denne computers position" as its button.
9. **Destructive buttons are filled (rule 14).**
   - "Fjern fra kontoen" (row 68, line 7442) and "Slet gruppen" (rows 6 and 7, line 12227) use `button.danger`, which is filled (lines 537 and 1359). Use `danger outline` (line 1360), as the service page does since pass 1.
   - In the group, "Fjern" next to a member is a grey button. Rule 14 asks for a red "Remove" in the row.
   - `button.danger` is coloured with `var(--warn)`, so danger and warning share one colour. Rule 7 keeps them apart.
10. **Jargon in Simple view:**
    - Contact panel (rows 83 and 85): "Åbn i Noder" (line 18575; Simple view has no Noder place), "Spor rute", and "Type: Repeater" for Test B, a person's computer with a Tag as modem. `nodeKindOf()` (line 18335) takes the routing role. Per [who is the node](../concepts/who-is-the-node.md), a computer that is the node is the person's own device.
    - Signal per neighbour (row 40): "SNR i dB…" (line 11064). Neighbours without a name show as a raw prefix: "00000000" and "43916f06" (line 11076, `prefix.slice(0, 8)`). Use the unnamed-radio label ("Radio uden navn · xxxx"). The y axis reads 20 / 8 / -5, because the middle tick is not rounded (line 11066).
    - Record on a radio (row 37): "10 fejninger i sekundet", "bytes", "over LoRa", "administratorer". Spectrum (row 36): "mens den fejer". Recordings (row 38): ".msr-fil".
    - Picture size (row 76): "Dette billede går over LoRa" (line 5813). Use "over radio".
    - Send to the sensor (row 91): "18 af 256 byte", and "0 regler, 1 indgang og udgang" is shown twice in one dialog (rule 10).
    - Join via invitation (row 9): the placeholder "maarse:group?… / maarse:channel?…".
    - Safety number (row 5): "indsætte linket i Tilføj-feltet for at få din nøgle direkte". Simple view has no field called Tilføj, and "nøgle" is jargon.
    - On a PC it is "klik", not "tryk": "tryk for at kopiere" (lines 7181 and 7438), and "Tryk Forbind…" in sensor guide step 2.
11. **Two entries to the same function (rule 11), and pages that are too bare.**
    - Joining with an invitation has its own page `joininvite` (row 9) and also a step in the channel guide ("Indsæt invitationen", seen under row 78). The new private group page (row 8) also duplicates the guide's "Ny privat gruppe".
    - Both pages are one field with "Tilbage" under the card. Keep the guide as the only entry.
    - On these pages and on the group page (rows 6 and 7), the chat list keeps "public" highlighted, so the selection does not follow the page.
12. **The sensor guide is crowded (row 88).**
    - Step 2 holds three numbered sections, 9 starting points and 4 more buttons on one screen. Rule 13 asks for one thing at a time, with an illustration and step dots; there are no dots on any step.
    - Step 1 asks for battery or plug power, but its button says "Brug denne sensor". Use "Næste".
13. **Dialogs still close in different ways** (continues pass-1 item 7):
    - "Annullér" in the nickname dialog (line 18534; "Gem" should be "Gem kaldenavn"), the picture dialog (line 5827), the camera dialog (line 20030), the safety number card (line 13945, next to "Ja, tallene er ens") and the own I²C sensor dialog.
    - The picture dialog is a hand-built overlay (lines 5809-5812), not `.dlg`.
    - The game board has both an X and "Luk".
14. **The image viewer shows the picture small (row 77).** A 256 px picture sits at its own size in the middle of a 94 % black screen. Line 16818 only sets an upper limit (`maxWidth: 96vw`). Fit the picture to the window when it opens.
15. **Danish number format, again:** "7.3 KB", "1.4 KB", "1.1 KB" in the picture dialog (line 5823, `toFixed(1)`). Use the same locale formatting as the pass-1 fix.

### P3: polish

16. Tools tab cards have two widths at 1400 px. Are you OK?, Journey, Sight, Aiming and Fox hunt are about 760 px; Range walk, Spectrum, Record, Recordings, Battery and Neighbours are full width.
17. Are you OK? alert (row 98):
    - The title says "Er du OK?" but the button says "Jeg er okay" (`da.json` 5421). Use one spelling.
    - "en alarm om 4:45" can be read as a clock time. Say "om 4 min 45 s".
    - "Luk" under the big button does not say that the alarm still goes off.
18. The Tools contact pickers (rows 30 and 31) say "tilføj dem under Kontakter" (line 10218). The PC has no place called Kontakter. Point to Chats › Ny.
19. The Backgammon text in the game picker (row 84) runs to four lines. Cut it to one sentence, like the other games.
20. The pending-move board (row 85, 1400×900) needs scrolling: the line under "Send træk" is cut off. Shrink the board to fit the height.
21. Safety number (row 5): the label "Dine tal = Deres tal" sits over a single grid, and the explanation sits above the numbers. Fold it into a "Hvorfor?" card.
22. The group page footnote about "ikke bekræftet" (rows 6 and 7) is technical. Fold it away.
23. The device dialog (row 68) can only remove a device. Android's DeviceSheet can also rename it, so this is a parity gap.
24. The nickname dialog title shows the tilde: "Kaldenavn til ~Test B" (row 71).
25. Private groups and open channels both get a "#" tile; only the lock in the name tells them apart (chat list, rows 6 and 7).

## Per-screen verdicts

| Row | Page | Verdict |
|---|---|---|
| 5 | Safety number | Usable; faults 10, 13, 21 |
| 6 | Invitation (on the group page) | Usable; faults 9, 11, 22, 25. PC has no separate invitation screen: the group page holds members, invitation and "Send som besked til" |
| 7 | Group members | Usable; faults 9, 11, 22. Join request waiting not captured |
| 8 | New private group | Faults 11 (duplicate of the guide, bare page) |
| 9 | Join via invitation | Faults 10, 11 |
| 30 | Tools: Are you OK? | Good enough; fault 18. "5 trin" floats next to the button |
| 31 | Tools: A message's journey | Good enough (empty state); fault 18 |
| 32 | Tools: Sight | Faults 4, 8 |
| 33 | Tools: Antenna aiming | Good enough |
| 34 | Tools: Range walk | Good enough; fault 16 |
| 35 | Tools: Fox hunt | Good enough; Test B listed as Repeater (fault 10) |
| 36 | Tools: Spectrum | Faults 7, 10 |
| 37 | Tools: Record on a radio | Fault 10 (long jargon paragraph) |
| 38 | Tools: Recordings | Good enough; ".msr-fil" (fault 10) |
| 39 | Tools: Battery | Good enough |
| 40 | Tools: Signal per neighbour | Fault 10 (raw names, SNR, axis) |
| 57 | Another maarse-host | Fault 7 |
| 68 | Device name | Faults 9, 10, 23 |
| 71 | Give this contact a name | Faults 13, 24 |
| 76 | Picture size for LoRa | Faults 10, 13, 15 |
| 77 | Full-size picture | Fault 14 |
| 78 | QR scanner | Fault 1 (behind the guide); the scanner itself is fine once visible |
| 82 | File editor (Pages editor) | Good enough. The only file editor on PC is in Dine Pages |
| 83 | Games in a chat | Faults 2, 4 (file bubble), 6, 10 |
| 84 | Play with a contact | Good enough; fault 19 |
| 85 | Game board (and pending move) | Good enough; faults 13, 20 |
| 86 | How to play | Good enough |
| 87 | Word lists | Good enough |
| 88 | Sensors page, guide steps 1-2, Add a sensor or pin | Faults 4, 5, 12 |
| 89 | Your own I²C sensor | Faults 4 ("My sensor"), 13. Expert form, reached in Simple view from the "Din egen" chip |
| 91 | Send to the sensor (designer dialog) | Faults 5, 10. The sensor-sheet form needs a sensor |
| 98 | Are you OK? alert | Good enough; faults 3 (behind it), 17 |

Not judged: 90 and 92 (need an owned sensor), 79-81, 97 and 100 (not in this run).

## Counts

32 PC rows judged. 13 are good enough apart from small polish (30, 31, 33, 34, 35, 38, 39, 82, 84, 85, 86, 87, 98), and 19 have faults to fix. Faults: 5 P1, 10 P2, 10 P3.
