# Repeaters and repeater administration: design and rules

> **Type:** design reference · **Status:** `working copy` (2026-12-21), not released. Built on Android and in the PC web
> client in the same piece of work. Seen with test data at 1400 px and 360 px (PC) and on a real phone (Android, side
> build); one real Må:rse repeater was asked for access from the phone and refused it, as it should. No repeater that
> this device really controls answered during the work, so the "You control" screens were checked with test data.
> Source: Android `ui/RepeatersUi.kt`, `ui/ManageNode.kt` (`RepeaterScreen`), `ui/RepeaterAdmin.kt`, `ui/SignalUi.kt`,
> `RepeaterAccess.kt`; PC `maarse-client/index.html` (`renderRepeaters`, `renderRepeater`, `renderRepeaterAdmin`,
> `signalCard`, `repAccess*`); Danish texts in `i18n/da.json`. Working notes, the inventory and the old → new table:
> [docs/maybe/repeater-admin-redesign-notes.md](../maybe/repeater-admin-redesign-notes.md).

Where you find, check and change the repeaters you look after, Må:rse and MeshCore. It follows
[the design direction](android-design-direction.md); this page says how those rules apply here.

## Rules

1. **One home.** You › Network › Repeaters is the only place that lists repeaters (two taps from You). Every other entry
   leads there or to one repeater: the Tools shortcut "My repeaters", the search, the Manage button on a node, the
   MeshCore page's "Repeaters" row, the Nearby table's "My repeaters" button (PC). The old "Repeater admin" sheet on the
   MeshCore page is gone; it keeps only MeshCore sensors, and only when one is heard.
2. **Mine first, others apart (rule 3).** "My repeaters (n)" comes first; "Other repeaters nearby (n)" is a separate
   group under it and never mixed in. Inside a group: favourites, then named ones, then the newest heard.
3. **"You control" comes from answers, not from a claim.** See [How control is known](#how-control-is-known). A
   repeater is in My repeaters when its last answer to this device was an administrator answer. Free text such as
   MeshCore "Owner info" or a Må:rse site owner is never used. A repeater that refused is shown in the other group with a
   red dot and "Does not take orders from this device"; a MeshCore guest login with an amber dot and "Guest access:
   status only".
4. **A row says what matters:** name (with the "You control" tag), then state words when not plain control, MeshCore or
   MeshCore room, battery voltage, the noise word when a value from the last 24 hours is known ("Noise: Quiet"), hops,
   "heard … ago", and the short code for an unnamed one. Signal bars only when a signal was measured.
5. **Empty state with one button.** No repeater of yours yet: a picture, one line and "Set up a repeater", which opens
   the guided setup.
6. **On a repeater: status hero, then four segments** Overview · Radio · Neighbours · Advanced, the same for Må:rse and
   MeshCore. The hero shows the name, the access state as a chip, and one main action: "Ask for status" (control),
   "Check again" (refused), "Check my access" (not checked yet); for MeshCore the battery is the hero value. Segments
   that need control are dimmed with the reason when access is refused or guest.
7. **Plain words first, numbers under Advanced.** Overview has the signal card, battery and "In short"; Advanced has the
   short/full status, every number, the raw settings, Bluetooth code, the address, and the MeshCore console
   (terminal) as a row. Radio has the radio settings and their trial; Neighbours the list and an ask button.
8. **Destructive actions are red outlined buttons with a confirm dialog:** "Remove from My repeaters" (with Undo),
   "Restart the repeater" and "Log out" (MeshCore). Removing only forgets the local record; it changes nothing on the
   repeater.
9. **Messaging stays.** Write / Message and Trace route stay in the hero of a Må:rse repeater.
10. **The same words, order and structure on Android and PC.** One English text is the key on both sides.

### Signal values (both platforms, one presentation)

The owner wants the signal values easy to see in two places, with no separate signal page:

* **Your own radio:** the Radio page (You › Radio), under its status hero, while the radio answers.
* **A repeater you look after:** its Overview, first card under the hero (Må:rse and MeshCore).

One card, `SignalCard` (Android `ui/SignalUi.kt`) and `signalCard` (PC), titled "Signal":

| Part | Source | Words |
|---|---|---|
| Big value | noise floor, stats key 80 (Må:rse), `noise_floor` (MeshCore status) | "Noise floor (estimated)", "-114 dBm" |
| Chip | the same value | below -110 dBm "Quiet" (green), below -100 dBm "Some noise" (amber), otherwise "Noisy" (red). One function on each side: `noiseWord`. The PC Status tile uses the same function. |
| No value | the radio has not estimated one | "No packets yet" and one line that the estimate needs received packets |
| Last packet | stats keys 34 (RSSI) and 35 (SNR); MeshCore `last_rssi`, `last_snr` | "Last packet received: -96 dBm · SNR +6 dB" |
| Age | when the values arrived | "Measured 10 min. ago" or "Not measured yet" |
| Sparkline | own radio only, from the existing battery history (`History.power` / `HX.power`, one value a minute, kept 7 days when history is on) | "Noise floor, last 24 h"; shown with two or more points. No new data is collected. |
| Refresh | own radio: "Measure again" asks the radio for its numbers (no airtime) | — |
| Why? | folded card "What is the noise floor?" | says the value is estimated from received packets, the thresholds, and what RSSI and SNR mean |

For a repeater the card shows the **last known values with their age** and never polls: each fetch costs LoRa airtime.
The hero's "Ask for status" fetches; the values are stored in the access record (below) when the answer comes.
MeshCore's status tab fetches once after login, as before. The three values are not repeated as tiles in the MeshCore
status list (rule 10: no value twice); the full numbers list under Advanced is the technical exception.

## How control is known

| Kind | What the app learns | Recorded as |
|---|---|---|
| Må:rse repeater | Every remote reply from it is checked. An answer to a management request (stats, neighbours, radio, name, regions, sharing, site, Bluetooth name or code) means this device is on its administrator list. The error "not an administrator" means it is not. | `ok` or `no` with the time |
| MeshCore repeater or room | The login answer: administrator, guest, or refused | `ok`, `guest` or `no` with the time |

The newest of `ok`, `guest` and `no` decides the state (control, guest, refused; nothing = not checked yet). The record
also keeps the last signal values (`noise`, `rssi`, `snr`, `sigAt`). It is local to the device: Android preference
`repeaterAccess` (`RepeaterAccess.kt`), PC `localStorage` key `maarse:repeater-access` (`repAccess*`). Keys are the
Må:rse address, or `mc:` + the MeshCore public key. A Må:rse repeater has no owner record, and the app cannot read
another repeater's administrator list; "owned" and "can log in" are therefore the same thing here, and the page says so
in "How does the app know which ones are mine?".

"Change several repeaters" (batch) lists only repeaters in control state.

## How it is built

* Android: `RepeatersPage` (list), `RepeaterScreen` (a Må:rse repeater, used for `Screen.Manage` and from a contact
  page), `McNodeScreen` + `RepeaterAdminScreen` (MeshCore), `SignalCard`. Kit parts only: `StatusHero`,
  `SegmentedControl`, `ListRow`, `Group`, `WhyCard`, `DestructiveButton`, `ConfirmDialog`, `UndoBar`, `EmptyScene`.
* PC: views `repeaters` and `repeater`, `renderRepeaterAdmin` for MeshCore. CSS scoped to `.rpx` and `.rp-*`.
  Destructive actions use `askConfirm(…, danger)`; removing offers Undo in a toast.

## Checks

* Android: `ReachLayoutTest.repeatersPageIsReachable` renders the list at the seven window sizes and three font scales
  of rule 21 (every control reachable, at least 48 dp).
* PC: `tools/reach_lint_web.mjs`, `tools/client_browser_test.mjs`, `tools/client_syntax_test.mjs`; targets in the scoped
  CSS are at least 48 px.
* Screenshots of the work (local only): `%TEMP%\maarse-repeater-redesign\shots\`.

## Known limits

* Control is learned, so a repeater you set up yourself shows as "Not checked yet" until it has answered this device.
  "Check my access" asks once.
* The record is per device and per browser; a linked device learns on its own.
* There is no history for a repeater's signal values, only the last ones.
