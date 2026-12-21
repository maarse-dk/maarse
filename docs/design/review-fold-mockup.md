# Review: Z Fold 8 mockup (judging only)

Date: 2026-12-21. Reviewed file: [docs/mockups/z-fold-8/index.html](../mockups/z-fold-8/index.html) (405 lines), measured against [foldable-plan.md](foldable-plan.md), [responsive-plan.md](responsive-plan.md), [android-design-direction.md](android-design-direction.md), the palette in `android/app/src/main/java/dk/maarse/app/ui/Theme.kt`, and the phone screenshots in the b9 and b10 capture folders. Nothing in the mockup was changed.

How it was checked: I looked at all 31 screenshots. Then I opened the page in headless Edge (CDP) and clicked through the tabs, the list rows, the pins and point sheet, the Optag pill (idle, recording, no radio), the keyboard keys and Send, the quick replies, the game card, the back arrow, Fold, Rotate, the posture buttons and the device-size inputs. On every state I measured which buttons lie outside the screen or under the navigation bar and are not inside a scroll container, and which touch targets are smaller than 48 dp. I took 14 extra screenshots of states the script did not cover (font 160 to 180 %, a 320 × 568 cover, tabletop with the keyboard and 3-button bar, and a 900 dp expanded window).

**Console: no exceptions and no warnings in any state.**

## Verdict in short

The skeleton is right and works. Below 600 dp it shows one pane with a bottom bar. At 600 dp and wider it shows a rail and list/detail. Book posture splits exactly at the hinge, and tabletop puts the content above the fold and the controls below it. Folding and unfolding keep the open item. The keyboard only takes the half that has the text field. The colours are exactly the app's palette. Almost every control can be reached in almost every state.

Not good enough yet:
- In tabletop with the keyboard on, the bottom key row and the system bar are cut off.
- The Optag pill label is clipped at large font sizes.
- The conversation is not anchored to the newest message after Rotate or a posture change.
- The Tilewords board is not square.
- The unfolded game is still the phone layout stretched: there is no chat next to the board, although both plans promise it.
- The Radio page offers a "Repeater-rolle" switch while the phone is the node, which breaks the who-is-the-node rule.
- Fidelity to the real app is moderate. The colours match. Structure, headers, map, Dig and Udforsk look like a generic app, not like Må:rse today.
- Several Danish texts do not match the app's own strings.

## Verdict per screenshot / state

| # | Screenshot (state) | Verdict | Notes |
|---|---|---|---|
| 1 | folded-chats-list | OK | Bottom bar above gesture bar. "+" is 36 dp (under 48). Filler line "Beskeder virker overalt…" not in the app. No search icon (the app has one). |
| 2 | folded-chats-conv | OK | Composer and quick replies pinned. Mic button grey (app: accent circle). Unread badge stays "2" after opening. |
| 3 | folded-game | Fault | Board 340 × 584 dp instead of square. Rows 49 and 74 dp high (letters make rows taller). Buttons reachable. Wrong buttons ("Nej tak", "Jeg giver op"). |
| 4 | folded-game-3btn-largefont | Pass (reach), fault (board) | All three buttons reachable above the 3-button bar. The board is still not square. |
| 5 | folded-kort | OK | Optag pill on the map, above the bar: what the owner asked for. No title, filter chips, "I nærheden" or teardrop pins as in the app. |
| 6 | folded-kort-pin-rec | OK | Sheet sits above the pill (11 dp gap). The sheet covers the Anders Holm pin while open. Recording trail bends back on itself (line 263). |
| 7 | folded-udforsk | Fidelity | "Sider" and chips Sider/Spil/Værktøjer. The app's Udforsk has a search, Favoritter, "Annonceret nu" and uses the word "Pages". |
| 8 | folded-dig | Fidelity | Flat list with neutral icons. The app has a search, a profile card, grouped inset cards (DIT UDSTYR, NETVÆRKET, KONTO OG APP) and coloured category tiles. |
| 9 | folded-keyboard | OK | Composer above keyboard, list scrolled to the end. No backspace key, no "hide keyboard" key. |
| 10 | folded-dark-kort-nolradio | OK | Amber "Forbind radio" pill is clear. Tapping it connects, as it should. |
| 11 | unfolded-chats | Good | Real two-pane. The crease line (drawn at 50 %) runs 20 dp inside the detail pane, through the left edge of every bubble. |
| 12 | unfolded-game | Fault | The game replaces the conversation, with no chat next to it (plans: "board and chat next to each other"). The board is stretched tall and not square. |
| 13 | unfolded-kort | Weak use of space | Map plus 290 dp panel. The panel shows 3 rows and is ~70 % empty. |
| 14 | unfolded-kort-rec | OK at 100 % | At 160 % the pill label is clipped (see P1-2). |
| 15 | unfolded-udforsk | Good | List plus page preview. "Gem" in the header plus "Hent siden"/"Del" pinned. None of them do anything. |
| 16 | unfolded-dig-radio | Rule fault | "Repeater-rolle" switch while the radio is the phone's modem over USB. "Spredningsfaktor" is a technical value (the app's string is "Spreading factor"). The filled "Afbryd radio" looks like a primary action. Crease runs through the card labels. |
| 17 | unfolded-dig-sensors | Good | Chart and history side by side, live updates every 2 s. |
| 18 | unfolded-dig-war | OK | Same Optag action as on the map, with the hint text. In the app, wardriving lives under Værktøjer, not as a Dig row. |
| 19 | unfolded-keyboard | OK | Full-width keyboard covers the list pane (realistic). The conversation is anchored correctly. |
| 20 | unfolded-dark-3btn | OK | Bars sit above the 3-button bar. Button order is back · home · recents. Samsung's default is recents (\|\|\|) · home · back. |
| 21 | unfolded-largefont | Pass | List widens with the font, labels ellipsize. The board gets narrow (≈280 dp) and its letters stay tiny (fixed `5.4cqw`). |
| 22 | unfolded-landscape | OK | 780 × 700 is still "medium". The horizontal crease line runs through the list and a bubble. |
| 23 | book-chats | Good | List left of the hinge, conversation right, nothing across the hinge. |
| 24 | book-keyboard | Good | Keyboard only in the right half, as planned. |
| 25 | book-kort | OK | Map left, point right. The pill is centred in the map half. |
| 26 | book-dig-sensors | Good | Chart above history in the right half. |
| 27 | tabletop-chats | Fault | The top half is not scrolled to the newest message: the last bubble is cut at the hinge (P1-3). |
| 28 | tabletop-keyboard | Fault | Bottom key row ("mellemrum", "Send") runs past the screen edge under the gesture bar (P1-1). |
| 29 | tabletop-kort | Good | Map on top with the pill just above the hinge. Point panel and bar below. |
| 30 | tabletop-game | Weak use of space | Board ≈220 dp in a 780 dp wide half, with lots of empty space at the sides. The rack tiles are bigger than the board cells. |
| 31 | folded-landscape-keyboard | Fault | The conversation shows the *oldest* message (scroll 232 of 300 px from the end). There is no back arrow in this short-window mode, so the only way out is the system back. |

Extra probes (my own screenshots and measurements):

| State | Result |
|---|---|
| Cover 320 × 568, game, font 100 % and 160 % | All controls reachable (zero out-of-screen buttons). |
| Cover 320 × 568, keyboard, font 160 % | Reachable, but quick replies wrap to 3 rows and leave ≈50 dp for messages. The short-window rule (< 520 dp) does not trigger at 568. |
| Tabletop + keyboard + 3-button bar | The 3-button bar is completely hidden behind the keyboard. Space/Send are 38 dp below the bar's top. |
| Tabletop game, font 180 % | Board 218 × 148 dp: wider than tall, unreadable. |
| Book game, font 180 %, 3 buttons | Reachable. List names cut to "Mette L…", "Anders …". |
| Unfolded / book Kort recording, font 130 to 180 % | Pill text clipped: scrollWidth vs clientWidth 335/295 (unfolded 160 %), 335/232 (book 160 %), 280/246 (book 130 %), 371/338 (folded 180 %). The point count is cut off. |
| Inner width 900 (expanded) | Works: wider list. The crease still runs through the bubbles. |

## Faults, in priority order

### P1: must fix before the mockup is used as the target

1. **Tabletop + keyboard overflows the bottom half** (`build()` tabletop branch, line 311–315; `kbH()` line 234; `chatCtrl()` line 254). The bottom half is ≈317 dp high, but quick replies (≈44) + composer (≈56) + keyboard (252) need ≈352 dp. The last key row runs under the gesture bar and past the screen edge. With the 3-button bar on, the bar disappears entirely. This breaks the reachability rule. Fix: in tabletop, give the keyboard the bottom half minus the composer (`kbH = min(kbH(), half − composer)`). Hide the quick replies while the keyboard is open, as the short-window rule already does. Keep the navbar outside the overflowing pane (`overflow:hidden` on the pane).
2. **Optag pill label clipped at large font** (`.optag` line 106: `white-space:nowrap; max-width:94%`; label line 262). From 130 % (book) and 160 % (unfolded), "Stop optagelse · 42 punkter" is cut, including the count. The plan's risk list says the pill must always work on the map. Fix: allow two lines, or shorten while recording to "Stop · 42" with the full text as `aria-label`. Use the app's strings ("Optager · {0} punkter" plus a stop icon).
3. **Conversation not anchored to the newest message after Rotate, posture change or switching to the short layout.** `render()` sets `scrollTop = scrollHeight` (line 353) while `#dev` is still animating its size (`transition` line 27). The value is clamped to the old, smaller overflow and stays there. Measured: 232/300 px from the end after Rotate with the keyboard on, and 36 px after Tabletop. Fix: re-apply after `transitionend` on `#dev`, or with a `ResizeObserver` on `.msc`, or build the message list with `flex-direction:column-reverse`. The same requirement belongs in foldable-plan step 6 for the real app: keep the scroll anchored at the bottom across a configuration change.
4. **Tilewords board not square, rows uneven** (`.board` line 88, `.boardwrap` line 87, `board()` line 246). With `height:100%` plus `max-width:100%`, `aspect-ratio:1` loses. There is no `grid-template-rows`, so rows with tiles grow to 74 dp while empty rows are 49 dp. Results: 340 × 584 folded, 218 × 148 in tabletop at 180 %. Fix: `grid-template-rows:repeat(9,1fr)`, and size the board as `min(100cqw,100cqh)` of a container-query wrapper. This is the very bug the responsive plan was written for ("boards scale to the space left"), so the mockup must show it right.
5. **"Repeater-rolle" switch on the phone's radio** (`detailDig('radio')` line 284). The radio is "Forbundet · USB" to the phone, so the phone is the node and the radio is only its modem with no role (CLAUDE.md, [who-is-the-node](../concepts/who-is-the-node.md) rule 2). Remove the switch. If a role is shown, it is the *phone's* role in Dig › Netværk, and only as an active choice.
6. **Unfolded game does not use the space** (`paneParts('chats')` line 296, `chatBody()` line 249). Both plans promise "board and chat next to each other". The mockup replaces the conversation with the board and drops the composer, so you cannot write to Anders while playing. Fix: on medium and expanded, the detail pane becomes board + a narrow chat column, or a chat strip under the board with the composer. In book posture, put the board on one half and the chat on the other.

### P2: should fix

7. **Wrong game actions** (`chatCtrl()` line 252). "Nej tak" belongs to an invitation only. "Jeg giver op" is not an app string (the app says "Giv op", behind a confirmation, in the menu or a red row). The real Tilewords actions are Byt, Pas, Bland and Ryd (`GamesUi.kt` lines 1350–1359, `da.json` "Swap"/"Pass"). Also missing: the app's player pills ("Dig 0 vs …"), the status chip ("Venter på …") and "Send igen".
8. **Touch targets under 48 dp** (design direction, touch targets section and rule 19). Measured: `.ib` 36 × 36 (line 51: back, "+", radio icon, ✕), `.fab` 38 × 38 (line 105), quick replies 31 dp high (line 76), `.send` 40 × 40 (line 82), `.btn` 38–39 dp (line 70: the app's primary buttons are 52 dp), `.sw2` 42 × 24 (line 118), rail and bar pills fine. Fix the sizes in the CSS so the mockup does not set a smaller target than the app.
9. **Flat unfolded crease runs through content** (`.crease` lines 131–133, `build()` line 329 list width 262). The list/detail divider sits at 330 dp and the crease at 350 dp, so the line cuts every bubble, card label and board column. It looks like a rendering fault. Fix: in flat posture make the list pane `half − rail` (≈275 dp, which is inside the plan's 260–330 range), so the divider falls on the crease. Also lower the crease opacity (a real crease is barely visible head-on).
10. **Short-window keyboard mode has no back arrow and no navigation** (line 339; `paneParts` passes `back:!wide`, and the window is "wide"). Fix: show the back arrow whenever the list pane is not visible.
11. **Map side panel is mostly empty** (line 332). With a point it shows 3 rows. Without one it shows a legend. See suggestion 2.
12. **Short-window threshold too strict for small covers.** The 320 × 568 cover at 160 % with the keyboard leaves ≈50 dp of messages because 568 > 520 (line 254 `G.h<520`). Use the space left above the keyboard, not the window height: hide the quick replies when less than ≈200 dp remains for messages, or show them as one horizontally scrolling row.
13. **No camera cut-out drawn** (status bar line 306). The cover screen has a centre punch hole, and the inner screen an under-display camera at the top right. The reachability rule names cut-outs, so the mockup should show them to prove nothing sits under them.

### P3: polish

14. 3-button bar order and icons (line 305): Samsung default is \|\|\| · ○ · ‹, as in the b10 phone screenshots.
15. The recording trail polyline bends back on itself (line 263, last point `46+N*.4, 56−N*.2`).
16. Unread badges never clear when a conversation is opened (`openC` line 386).
17. `html lang="da"` while the panel is English (line 2). Put `lang="da"` on `#scr` and `lang="en"` on the page.
18. The avatar colour for "Din enhed" is keyed by a hard-coded first name (line 277). Key it by the device name like every other avatar.

## Interactions that do not work (dead controls)

Working:
- tabs (bar and rail), list rows, pins, point ✕
- "Send besked" from a pin (switches to Chats with the conversation)
- the Optag pill (idle → recording with a live count → stop), and "Forbind radio" (connects)
- quick replies, keyboard letters, space, Send
- the game card "Åbn", the back arrow
- Fold (with a fade), Rotate
- posture buttons (correctly disabled while folded)
- dark/light, the font slider, nav bar, radio toggle
- the size inputs (change event re-renders; 320 × 568 tested)
- the live sensor chart

No handler (looks clickable, does nothing):
- Chats "+", the mic button, the header radio icon
- map zoom +/− and locate (`.fab`, line 265)
- the tile rack and the board
- "Mit træk", "Nej tak", "Jeg giver op"
- Udforsk chips, "Gem", "Hent siden", "Del"
- Dig switches with an empty `onclick` ("Repeater-rolle", "Indstilling 1/2")

Missing interactions:
- Tapping the message field does not open the keyboard: `.comp .in` is a plain div (line 254). The keyboard can only be opened from the side panel.
- The keyboard has no backspace and no hide key.

The dead controls are acceptable in a mockup, but the message field and keyboard closing are central to the reachability story and should work from inside the phone.

## Fidelity to the real app

- **Colours: exact.** All light and dark values in lines 31–32 equal `Theme.kt` lines 41–52.
- **Structure: does not match the current app** (b9/b10):
  - Headers are white surface bars with a divider and a small title. The app uses the background colour with a large title (Dig, Udforsk) and action icons with labels ("Dine Pages", "Indstillinger").
  - Lists are full-bleed rows with 40 dp avatars. The app uses inset grouped cards ([design direction](android-design-direction.md) rule 6 and the row section) with 56 dp avatars and inset dividers.
  - Dig lacks the search, the profile card with QR, the section groups and the coloured category tiles (Radio orange, Sensorer green, Netværk blue, Værktøjer teal).
  - Udforsk lacks the search, Favoritter and "Annonceret nu", and says "Sider" where the app says "Pages".
  - Kort lacks the title with search, the filter chips (Alle, Personer, Repeatere, Sensorer, Pages), the "I nærheden" sheet, the teardrop pins (people pink, repeaters blue) and the locate/layers buttons. It adds zoom buttons and coverage blobs the app does not have.
  - The Udforsk tab icon is a compass. The app uses a globe.
  - Composer: the app has "+", a "Besked" field with a game icon inside, and an accent mic circle. The mockup has "Skriv en besked…" and a grey mic.
  - Tilewords: the app's board is 13 × 13 with 2L/3L/2W/3W labels and a star, on its own screen titled "Tilewords". The mockup has 9 × 9 without labels, inside the chat.
- **Optag:** the current app (b10) has a full-width "Optag" button under the map chips. The mockup proposes a floating pill on the map, which fits the owner's request ("ude på kortet"). This is a design change, so it must be decided and then built on both Android and the PC client.

## Danish wording

| Mockup | Problem | Use |
|---|---|---|
| "Jeg giver op" | not an app string | "Giv op" (with "Vil du give op i dette spil?") |
| "Nej tak" (running game) | means "decline invitation" | "Byt" / "Pas" |
| "Mit træk" | not an app action | the app places tiles and confirms; use its labels |
| "Spredningsfaktor" | app says "Spreading factor"; too technical for Simple view | hide in Simple, or "Spreading factor" in Advanced |
| "Sider" (Udforsk, chips, subtitles) | app calls them Pages | "Pages" |
| "Beskeder og lyde" | app: "Notifikationer og lyd" | "Notifikationer og lyd" |
| "set for 2 min siden" | app uses "hørt" ("Ikke hørt endnu") | "hørt for 2 min siden" |
| "Skriv en besked…" | the chat field in the app says "Besked" | "Besked" |
| "Stop optagelse · 42 punkter" | too long for the pill; app has "Optager · {0} punkter" | "Stop · 42 punkter" (icon ■) or two lines |
| "Beskeder virker overalt: i bilen, på kortet og her." | filler/marketing, not in the app | remove |
| "Din enhed" / "DE" | app shows the person's name with "Navn, adresse, position og konto" | the person's name |
| "Indstilling 1 / 2" | placeholder text visible | mark as placeholder or use real rows |

Correct and plain: "Optag", "Forbind radio", "Valgt punkt", "Kort uden internet", "Hop", "Batteri", "Send besked", "Din tur", "Afbryd radio", "Om Må:rse" (product name spelled right everywhere a person reads it; `maarse://` only in the URL).

## Five suggestions for better use of the large screen

1. **Game + chat side by side.** On the unfolded screen the detail pane splits into the board (square, as large as the height allows) and a 260 dp chat column with the composer. In book posture the board takes one half and the chat the other. In tabletop the board sits on top and rack + actions + chat sit below. This is what both plans promise. It is also the case where the inner screen earns its keep: you play and talk without switching.
2. **Make the map's side panel useful.** Put the app's filter chips (Alle, Personer, Repeatere, Sensorer, Pages) at the top of the panel, then "I nærheden" as a list (tap a row to centre and select the pin), and the selected point's card on top of the list, not instead of it. While recording, show the live count, distance and coverage split (the Wardriving card) in the panel. That way the map stays clear and the pill stays short.
3. **Three panes when expanded, and a hinge-aligned two-pane when medium.** Above 840 dp (unfolded landscape on a real Fold may reach this): rail + list + conversation + a contact/channel info pane (members, last heard, signal, shared position, games with this person). On medium, align the list/detail divider with the crease (suggestion for fault 9), so flat and book use the same split and nothing jumps when the phone is half opened.
4. **Rail with a primary action and status.** Put a "Ny chat" button (FAB style) at the top of the rail and the radio status (connected, battery, Optag state as a red dot while recording) at the bottom. That gives the rail a job beyond four icons, keeps "Forbind radio" one tap away on every tab, and frees the list headers.
5. **Dig and Udforsk as real two-level layouts.** Dig: the grouped list (Dit udstyr, Netværket, Konto og app) on the left, and on the right the selected page with *its* sub-pages as a second list where needed (Værktøjer › Wardriving, Spektrum, Repeatere). Udforsk: Favoritter and "Annonceret nu" on the left, the Page on the right, with "Gem" as a star and "Del" sending into a chat chosen from a sheet. Settings that are long (Radio, Netværk) can use two columns of cards on expanded widths, as Sensorer already does.

## Files

- Reviewed: `docs/mockups/z-fold-8/index.html`
- Screenshots judged: the 31 PNGs from the capture script, plus 14 extra probes in the session scratchpad (not kept in the repository)

## Status after the second pass (2026-12-21)

All faults below were fixed in `docs/mockups/z-fold-8/index.html` and checked in headless Edge (35 state screenshots plus 10 interaction screenshots, all looked at; probe over 4 font scales x 5 postures x 4 tabs x 4 states: no control outside the screen or clipped, no touch target under 48 dp except the exceptions listed, Optag pill never clipped, conversation anchored at the end, keyboard inside the screen; no console errors).

| Item | Status | Note |
|---|---|---|
| P1-1 Tabletop keyboard overflow | Done | Keyboard flexes into the bottom half minus the composer; quick replies hidden; 3-button bar visible |
| P1-2 Optag pill clipped | Done | Label wraps, pill is in a bottom stack with the sheet, "Optager · N punkter" |
| P1-3 Conversation anchor | Done | Re-anchored by a ResizeObserver and on the frame transition end |
| P1-4 Board not square | Done | 13 x 13, equal rows, `min(100cqw,100cqh)`, centred in the free space |
| P1-5 Repeater switch | Done | Removed; text says the radio is the phone's modem; Spreading factor only under "Vis avanceret" |
| P1-6 Game with chat | Done | Medium flat: board + chat; book: board half + chat half; tabletop: board on top, chat below |
| P2-7 Game buttons | Done | Byt, Pas, Bland; Fortryd, Ryd, Send træk; Giv op in the header menu with the app's confirmation |
| P2-8 Touch targets | Done | 48 dp for buttons, switches, chips, quick replies; exceptions: keyboard keys, board squares, map pins have a 50 dp hit area, rack tiles about 40 dp on the 320 dp cover |
| P2-9 Crease | Done | List = half minus rail; crease faint; not drawn above 840 dp |
| P2-10 Back arrow in short landscape | Done | |
| P2-11 Map side panel | Done | Filter chips, selected card above "I nærheden", live recording stats |
| P2-12 Small-cover quick replies | Done | Hidden when less than about 230 dp is left for messages |
| P2-13 Camera cut-out | Done | Cover punch hole at the top centre; inner under-display camera at the top right (top left when rotated); status bar avoids it |
| P3-14..18 | Done | 3-button order, monotonic trail, unread cleared on open, language attributes, no hard-coded name |
| Dead controls | Done | Message field, mic, hide and backspace keys, zoom and locate, Gem/Hent/Del, game buttons, "+", radio icon, chips, switches; the header search icon on Kort only shows a hint |
| Fidelity | Done | Large titles, grouped cards, coloured tiles in Dig, teardrop pins, "Pages", wording from `i18n/da.json` |
| Suggestions 1-5 | Done | Game + chat; map side panel; three panes above 840 dp (panel button "Inner screen: wide"); rail with "Ny chat" and radio/recording status; two-level Dig (Værktøjer > Wardriving, Spektrum, Repeatere) and Udforsk (Favoritter, Annonceret nu, Pages/Spil/Værktøjer) |

Open: the Z Fold 8 data sheet is still unknown; the mockup is not a measurement of the real app.
