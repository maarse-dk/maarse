# PC web client: sensor screens on a real sensor (2026-12-21)

Judged against [android-design-direction.md](android-design-direction.md). Test host: debug maarse-host 0.9.48 copy, port 8093, fresh data folder, radio COM27 (a test radio); sensor 0139 (XIAO nRF52840, COM28) claimed as owner slot 2 and reporting every minute. Edge headless, Danish, Simple view at 1400 and 1000 px, Advanced at 1400 (and 1000 for the detail). Screenshots: `scratchpad\shots\pc9\` (`NN-name-s1400.png`, `-s1000`, `-adv1400`).

The sensor page itself looks good on the real sensor: list card with value, state chip and alarm ring, detail with the big value, min/avg/max, chart and period chips, alarm card with "Kvittér alarmen", owners, rename dialog, alarm history, rule editor, threshold popover, add-sensor catalogue, send dialog with a "what changes" list. Rows seen: 36, 37, 51, 90, 92 (PC table).

Wiring note: the sensor was written over USB through the real UI (Web Serial replaced by a local bridge to COM28 in the test browser). A real alarm was raised by setting "battery under 4,5 V" and the alarm showed on the list, in the detail and in the alarm history; it was then set back to 3,5 V.

## Faults

P1 = wrong or lost data, P2 = visible defect or wrong text, P3 = polish.

### Sensor designer
1. P1. The "Who gets it" boxes (readings, alarms) show only "Mig", unchecked, until the owner list has arrived (1000 px and Advanced shots). "Mig" stands for owner slot 0 while the sensor's own slot for this account was 2, so a setup loaded before the owners are known looks as if nobody gets the data. Wait for the owner list before drawing the boxes, and map "Mig" to the account's own slot.
2. P1. A new setup from the guide stores `report_to` and `alarm_to` as owner slot 0. Sending it by USB to a sensor that already has other owners (slot 0, 1) wrote the readings to the other people and not to the sender. No reading reached this host until slot 2 was set by hand. After a USB claim the owner slot of this account must be used.
3. P2. "Done. Sensor 0139 is set up and you are its owner." stays English in the Danish UI (the line after a USB send). Also "Not done:" and the other lines of that function.
4. P2. Sending a setup by USB writes the setup name over a name the person has just given in the sensor's rename dialog ("Kælder 0139" became "Sensor 0139" again). Send the name only if the person changed it in the designer.
5. P2. "Add a sensor or pin" dialog: footer "This program cannot check for newer lists." is English.
6. P2. The board is not named for a new sensor: the select reads "Hvilken enhed?" (Simple and Advanced, also when the host's own radio is the XIAO on COM28). The Advanced pill on an existing sensor says "Seeed XIAO nRF52840 · Denne computer er forbundet", but the new-sensor designer finds no board (`wd.board` stays empty over the host). No Heltec is named wrongly; the board is just not found.
7. P3. The send dialog has an empty bordered box (the log line) above the buttons before anything is sent.
8. P3. "Hvad ændres" does not list a change of who gets the data (readings/alarms recipients); sending only that change shows "2 regler er uændrede".
9. P3. Who-gets-it boxes read "Ejer 1", "Ejer 2" while the owner page shows the names (~FullTurtlePC, ~TestPhoneA71).
10. P3. Simple view: the pill says only "Denne computer er forbundet"; the board is missing there (Advanced has it).

### Sensor list and detail
11. P2. A sensor never heard shows "Hørt for 20808 dage siden" (list card, detail). Should read "Ikke hørt endnu".
12. P2. The chart with the default 24 hours squeezes a sensor with minutes of history into a vertical line at the right edge (1400 and 1000). Start with the range that holds the data (1 hour) or zoom to the data.
13. P3. "1 i orden" chip while the sensor has no reading yet.
14. P3. The sensor name appears three times in the detail header (page title, panel title, card label).
15. P3. At 1000 px the owner page can show "EJERE (0 AF 4) · Spørger sensoren …" for a long time while the 1400 shot of the same page already had the list.

### Record and Spectrum (with a radio)
16. P2. Record: the progress line says "0 sweeps" in Danish.
17. P3. Spectrum: "Det kræver en radio, der er sluttet til denne computer …" is shown even when a radio is connected and the live view runs.
18. P3. Record: "Start optagelse" is clickable on the host's own radio, and the radio is then silent for the recording; Stop works. No fault in the layout at 1400 or 1000.

### Looked good
Sensors list (1400, 1000, Advanced), alarm state, detail with alarm and acknowledge, owner page, rename dialog, alarm history, threshold popover, catalogue dialog, template dialog, send dialog with the what-changes list, Spectrum live waterfall (both widths).

## Sensor state at the end
Name "Sensor 0139", XIAO nRF52840, owners: two other accounts in slots 0 and 1, the test account "Tester" (000d242e…) in slot 2 (added by me). Setup written by USB: battery input, report every 5 minutes (sleep off), "Batteriet er lavt" alarm under 3,5 V (clear 3,7 V), readings and alarms to owners 0, 1 and 2. Awake while on USB. The test host on port 8093 (COM27, data folder pc9\data) is still running so it can be reached.

## Status of the fixes (2026-12-21)

All changes are in `maarse-client/index.html` (copied to `docs/denmark/client.html`) and `i18n/da.json`. `client_syntax_test`, `client_browser_test`, `phone_parity_test`, `i18n_check` pass. The USB write itself could not be run here (no serial ports allowed), so items 2 and 6 are checked by reading the code only.

| # | State | What was done / why not |
|---|---|---|
| 1 | fixed | An existing sensor shows "Spørger sensoren …" until its owner list has arrived, then redraws; "Mig" is the account's own slot. |
| 2 | fixed (code only) | After a USB claim the default "me" lists (slot 0) become the account's own slot and the setup is compiled again before writing. |
| 3 | fixed | "Færdig. … er sat op …", "Fundet node …", "Ikke gjort:" and the thrown messages go through `t()`. |
| 4 | fixed | The name is sent only if the designer changed it or the host has no name yet (also on "Gem"). |
| 5 | fixed | The footer is translated. |
| 6 | fixed (code only) | The designer still asks "Hvilken enhed?"; a send by USB asks the plugged-in board for its type and names it (XIAO nRF52840 or Heltec) before compiling. |
| 7 | fixed | Empty log box hidden. |
| 8 | fixed | The diff lists "Hvem der får målingerne/alarmerne, er ændret". |
| 9 | fixed | Names of the owners instead of "Ejer 1". |
| 10 | decided, left | Decision: the Simple pill stays without the board name (ordinary people do not need it; Advanced names it). |
| 11 | fixed | "Ikke hørt endnu" in list, detail header and detail body. |
| 12 | fixed | A history shorter than an eighth of the period starts where the data starts. |
| 13 | fixed | "i orden" counts only sensors that have a reading. |
| 14 | decided, left | Decision: the page title, panel title and card label are three different places (title bar, panel, card); the name stays. |
| 15 | fixed | The owner list is asked for again every 4 s, up to four times, while it has not come. |
| 16 | fixed | "{0} målinger" and the progress line through `t()`. |
| 17 | fixed | The note shows only when no radio is connected. |
| 18 | fixed | Decision: not blocked (Stop works); the page says "Radioen hører ingen beskeder, mens den optager." under the button, as the phone does. |
