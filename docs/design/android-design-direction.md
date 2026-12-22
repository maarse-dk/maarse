# Android design direction

> **Type:** reference · **Status:** Android app: theme, shared components, the tabs, Chats, You, Radio, Network, Tools and Explore are `working copy` (built, seen on a phone); some deeper pages and guides keep their old layout with the new rows. Where this page and the v8.1 menu mockup differ, the mockup wins. See the [migration plan](android-migration-plan.md). The PC web client follows later; see [Web client parity](android-migration-plan.md#web-client-parity).

This page is the agreed design direction for the Må:rse Android app. It
describes how the app should look, feel and be organised. Use it for new
screens, for changes to existing ones, and for reviews. The step-by-step move
from today's code to this design is in the
[migration plan](android-migration-plan.md).

The clickable prototypes this direction was taken from are the design
reference. They are kept outside the repository. Where this page and the
prototype disagree, this page wins.

## Contents

1. [Principles](#principles)
2. [Foundations](#foundations): colour, type, spacing, shape, depth, motion, icons, touch targets
3. [The 21 design rules](#the-21-design-rules)
4. [Components](#components)
5. [Navigation](#navigation)
6. [Sitemap](#sitemap)
7. [Patterns](#patterns)
8. [Writing](#writing)
9. [Accessibility](#accessibility)
10. [Light and dark](#light-and-dark)
11. [Sound model](#sound-model)
12. [Pages](#pages)

## Principles

1. **Calm and clean.** One accent colour, quiet surfaces and few lines. A screen shows what you came for first. Explanations are folded away until you ask.
2. **One thread through everything.** Every screen uses the same skeleton, row, sheet, dialog and guide. Once you have learned one screen, you can use them all.
3. **Information with a natural visual form is not plain text.** Signal is shown as bars, battery as a ring, history as a graph, a route as a chain, a position on a map, and an update as before and after.
4. **Every function has one home.** Other places link to it with a shortcut, marked ↗. If two entries lead to the same guide, they become one entry, and the choice is made inside the guide.
5. **Messages are the core.** Chats is the first tab and shows only conversations. Nothing may hide or crowd out messaging. In the car, the message list, reading aloud and replies are always there.

Two more principles follow from these:

- **Plain words first, jargon on request.** Simple view is the default. Advanced view adds technical tools and numbers.
- **Honest state.** The app says what is true now, for example "Not connected", "Waiting for a route" or "Sent to the radio…". It does not say "Done" before something is done.

## Foundations

### Colour

The theme is green on calm grey-green grounds. Each colour means one thing, in both themes.

| Token | Dark | Light | Meaning |
| --- | --- | --- | --- |
| `bg` (screen) | `#0F1513` | `#EEF2F0` | Screen background |
| `surface` (card, group) | `#151D1A` | `#FFFFFF` | Groups, cards, rows |
| `surface2` | `#1B2521` | `#E9EFEC` | Inner fields, segmented track, play buttons |
| `surface3` | `#26332E` | `#D8E0DC` | Switch track off, raised neutral |
| `line` | `#26332E` | `#D8E0DC` | Dividers |
| `text` | `#E3EBE7` | `#14201B` | Primary text |
| `textSub` | `#98AAA2` | `#52625B` | Secondary text, captions, group titles |
| `textMute` | `#6C7F77` | `#7D8C85` | Disabled text and decoration only, never for content |
| `accent` | `#5CC0A0` | `#1F6F5C` | Action, selected, OK, links |
| `accentContainer` | `#1D3A31` | `#DCECE6` | Selected backgrounds, info icon ground |
| `onAccent` | `#08130F` | `#FFFFFF` | Text on filled accent buttons |
| `ok` / `okContainer` | `#6FD29F` / `#17331F` | `#256B43` / `#DCEFE3` | Status OK |
| `warn` / `warnContainer` | `#F0B252` / `#352A15` | `#8A5607` / `#FBEFD9` | Warning, waiting (message in a post office, quiet sensor, not connected) |
| `bad` / `badContainer` | `#EC8E70` / `#3A211A` | `#A33D22` / `#F8E3DC` | Danger, alarm, destructive |
| `meshcore` / `meshcoreContainer` | `#B3A8FF` / `#2A2650` | `#5B4FC4` / `#EBE8FB` | MeshCore marker **only** |

The rules for colour:

- Green means action, selected and OK. Primary buttons are filled green. OK is shown as a dot or an icon, not as a filled block.
- Amber means warning and waiting. Red means danger, alarm and destructive actions.
- Violet appears only on MeshCore items: the small `MeshCore` tag, a section title and an unread badge. MeshCore is a marker, never a theme.
- Category tile colours are used only on the You front page and in search results, where they help people find their way. They never mean state.

| Category | Colour |
| --- | --- |
| Radio | `#C2410C` |
| Network | `#2563EB` |
| Tools | `#0F766E` |
| Safety | `#DC2626` |
| Account | `#0369A1` |
| People | `#DB2777` |
| Sensors | `#4D7C0F` |
| Pages | `#A16207` |
| App and general | `#64748B` |

Avatars use a fixed set of eight colours per theme. The colour is picked from the contact's address, so a person keeps the same colour everywhere.

### Typography

The app uses the system font (Roboto or the device font) with Material 3 type roles.

| Use | Size | Weight |
| --- | --- | --- |
| Large title on a tab's root (shrinks into the top bar on scroll) | 32 sp | 750 |
| Top bar title of a sub-page | 17 sp | 600 |
| Big value (sensor reading, status hero) | 28–40 sp | 700 |
| Row title | 16 sp | 500 |
| Body text, buttons | 15–16 sp | 400 / 600 |
| Row subtitle, notes | 13–14 sp | 400 |
| Group title (UPPERCASE, letter-spaced 0.05 em) | 12.5 sp | 600 |
| Tags and badges | 11–12 sp | 700 |

All text scales with the system font size. Rows grow in height and never clip.

### Spacing and layout

- 4 dp grid. Screen side margin 16 dp. Groups are inset cards, 16 dp from the screen edge.
- Rows: at least 52 dp high, 16 dp side padding and 14 dp between the tile and the text.
- Group titles sit 22 dp above their group, with the text indented to line up with the row text.
- Content scrolls under a transparent top bar. On sub-pages, the bottom navigation bar is hidden.

### Shape

| Element | Corner radius |
| --- | --- |
| Group card, banner, info card | 16 dp |
| Buttons (52 dp high) | 14 dp |
| Inner fields, segmented buttons | 11–12 dp |
| Tiles (icon squares) | 8 dp (30 dp tile) |
| Bottom sheet | 28 dp (top corners) |
| Dialog | 28 dp |
| Chips, pills, tags | full |

### Depth

- **Dark:** surfaces get lighter as they rise (`#0F1513` → `#151D1A` → `#1B2521`), with no shadows.
- **Light:** white cards on `#EEF2F0` with a soft shadow, 1–2 dp blur at low opacity.
- Glass (a blurred, translucent background) is used only on the top bar and the bottom bar.

### Motion

| Token | Duration | Use |
| --- | --- | --- |
| `t1` | 140 ms | Press feedback, small state changes (switch, radio button, colour) |
| `t2` | 220 ms | Content changes inside a screen, segmented indicator, top bar glass |
| `t3` | 320 ms | Screen push and pop, sheets and dialogs in and out |

- Every animation uses one easing, `cubic-bezier(0.2, 0.8, 0.2, 1)` (Compose: `CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)`).
- Animate only transform and opacity.
- When the system asks for reduced motion (animator duration scale 0, or remove animations), nothing moves. State still changes at once.

### Icons

- Use outlined icons from one set (Material Symbols Outlined), with a 2 dp stroke look, 20–24 dp in rows and 18 dp inside tiles.
- An icon at the top of a page is either an action or carries status. It is never decoration.
- Use the same icon for the same thing everywhere, for example `radio` for the radio, `phone` for this phone and `↗` for a shortcut to a function's home.

### Touch targets

Every tappable element is at least **48 × 48 dp**. Primary buttons are 52 dp high. Play buttons are 48 dp circles. Grid cells in the tone designer are at least 48 dp high.

## The 21 design rules

1. **Four fixed tabs: Chats · Map · Explore · You.** People are found with Search and + New chat in Chats. Explore is Pages: search, favourites and Announced now. The bottom bar is shown only on a tab's root.
2. **Chats is the main function.** It shows only conversations, with at most one banner. There is one slim top bar with a large title, search and +. Above the list there is at most one line, in this order: alarm, then not connected, then nothing. Filters and people live in Search. Everything else is added from You and Explore.
3. **The name is the content.** A tab or menu contains only what its name promises. Pages is called Pages everywhere. Sensors and repeaters are equipment, not people. Screens that change a repeater show only the repeaters you control. Screens that only show information list all of them and mark yours "You control".
4. **Thumbnails and favourites.**
   - A Page is always shown with its thumbnail in the Page's own colour, so you can recognise it.
   - Favourites are large cards in one horizontal row at the top, in the order you choose.
   - The star sits in the same place everywhere: at the right of the row, and in the top bar of an open Page.
   - "New" is a green tag. "Saved offline" is an icon.
   - Long press a Page for more choices.
5. **One screen skeleton.**
   - The top bar is transparent and turns to glass when the content scrolls under it.
   - A tab's root has a large title that shrinks into the top bar.
   - Sub-pages have a back arrow and a title.
   - Groups are inset cards.
6. **One row type.** A row has a tile, a title, a subtitle and one trailing element: a chevron, a value, a switch, a radio button, a signal badge, a sparkline or play buttons.
7. **Colours.** See [Colour](#colour). Green is action, amber is warning, red is danger, and violet is MeshCore only.
8. **Headers and alarms.**
   - An icon at the top of a page is either an action or carries status.
   - A sensor shows its reading as the big number.
   - An active alarm always has one filled, full-width primary button right under the value (Acknowledge, red). After you acknowledge, it turns green.
   - Alarms are also shown at the top of Chats.
9. **Not only text.** Information with a natural form is shown in that form. See [Principles](#principles).
10. **Status inside the page.** Radio shows the connection as the page's own top: Phone ⇄ Radio as a small diagram with signal and battery. It has no frame of its own and no explaining text; the explanation is in "Why?". A tap folds out the details. No value is shown twice on the same page.
11. **One function, one entry.** Every function has one home, and other entries are shortcuts marked ↗. If two rows lead to the same guide, they become one row, and the choice is made inside the guide. For example, Update firmware asks "My radio or a repeater?". + in Chats opens New chat.
12. **Tiles.**
    - Category colours are used only on the You front page and in search results.
    - On sub-pages, tiles are neutral: a muted ground with the icon in text colour.
    - In a group, either every row has a tile or none has.
    - Orange and red are never tile colours, because they mean warning and danger.
13. **Guides.** Everything that has to be set up is set up in a guide. A guide:
    - shows one thing at a time, with an illustration per step, step dots and a "Why?" card
    - finds equipment by itself
    - lets you go back and skip
    - ends with a progress ring and a checklist, and a drawn tick or a shaking cross
    - asks only what fits the earlier answers: a radio that moves gets no mast height, fixed place or Wi-Fi
    - skips advanced steps in Simple view

    The first time, the empty state says "Start the guide". Later, the page has "Run the guide again". If something needs a radio, the internet or GPS, the page says so with a button that fixes it.
14. **Destructive actions.**
    - Delete, remove, forget, leave and log out are always a red outlined button (at least 52 dp), or a red "Remove" button in the row.
    - The button opens a dialog with the name, the consequence and the red verb.
    - Afterwards the result is shown, with "Undo" for 5 seconds where the action can be undone.
15. **Empty states and explanations.** An empty state has a small illustration, a title, one sentence and at most one button. Explanations are folded "Why?" cards with a diagram.
16. **Sheets.** Choices are made in bottom sheets with a grab handle and a close button. A radio choice is saved at once. Fields are saved with Save.
17. **Sound.** See [Sound model](#sound-model).
    - Sound has one home: Notifications and sounds.
    - At the top is one choice, "Who makes the sound?": Phone, Radio or Both. Every kind of message follows it.
    - Each kind has its own page with a tone and the same three choices. A kind's own choice is marked "Own choice".
    - One tone picker is used everywhere.
    - Alarms cannot be turned off and always sound on the phone as well.
    - Without a radio, Radio is dimmed.
18. **Depth, surfaces and motion.** See [Depth](#depth) and [Motion](#motion).
19. **Contrast and touch targets.** WCAG AA in both themes: 4.5:1 for text and 3:1 for icons and large text. Every touch target is at least 48 dp.
20. **Language and Simple/Advanced.**
    - Plain words, the informal "you", and verbs on buttons.
    - Every action has its own verb and object ("Give a nickname", "Name the sensor", "Remove from the network"), never "Rename" or "OK".
    - Jargon appears only in Advanced view, which is turned on at the bottom of You.
    - Search finds everything and shows the path.
21. **Everything is reachable.** Every control on every screen can be reached and operated at any window size, font size and system-bar setup. A screen either fits or scrolls; there is no third case.
    - A full screen, guide step, board or dialog body is built with `ReachScaffold` or `Modifier.reachableBody(minHeight)` in `ui/Design.kt`: it fills the height when its content fits and scrolls when it does not. Never use a fixed height or `fillMaxHeight()` for a body that holds controls.
    - A primary action that must stay visible sits in the bottom bar of the scaffold (`aboveSystemBars()`): above the navigation bar and the keyboard, clear of a cut-out at the sides. In a window that is too short for a pinned bar (landscape, split screen), the bar moves into the scrolling body.
    - No screen decides its layout from the window height alone (`screenHeightDp >= 500` and the like). Fixed-aspect content (boards, map) takes the space that is left, and the buttons under it stay inside the scroll.
    - Dialog text scrolls and never pushes the buttons out of the window. Large fonts grow the controls and wrap the text; nothing is clipped.
    - Windows: a full-screen window is opened only with `AppWindow(onDismiss, fullScreen = true)` (`ui/AppDialog.kt`). It makes the dialog window edge to edge (`decorFitsSystemWindows = false`, full-size layout, cut-out mode) and ALSO measures where the window really is and how far the status bar, navigation bar and cut-out of the activity reach into it (`WindowOverlap`, provided as `LocalWindowOverlap`); `safeInsets` uses the larger of that and what the dialog window reports. A dialog window can report no or too small insets (Android 15+; the owner's Samsung S26 with three-button navigation put the Tilewords buttons half under the bar in 0.9.50 although `decorFitsSystemWindows = false` was already set), so the geometry, not the report, is what keeps a bar clear. The setup guide's primary button had the same fault first. Cards use `AlertDialog`/`ConfirmDialog`; sheets use `Sheet` or `BareSheet`. Raw `Dialog`, `ModalBottomSheet`, `Popup` are not used outside the wrappers.
    - Gestures: a viewport that takes gestures (a zoomable board, a picture, a map, a chart) inside a scrolling parent owns every finger that starts on it. A drag past the touch slop and every second finger are taken (consumed) by the viewport, so the parent never scrolls under it. Zoomable boards do this in `ZoomBox`; boards without their own gestures (chess, four in a row, backgammon) get `Modifier.holdDrags()` from `GameScaffold`; a map view asks its parent to stop intercepting (`keepGesturesFromScrollingParents`). A gesture handler ends only when a child took the finger's MOVEMENT. A consumed DOWN (a second finger landing on a square that listens for taps) is not a reason to give up: that was the 0.9.50 pinch bug. `BoardGestureTest` and `GameFrameTest` run real pointer input (drag, pinch, double tap) against a scrolling parent, and each has a negative control.
    - Insets: every bottom bar and every floating control clears `safeInsets` (system bars + tappable elements + cut-out + keyboard), through `aboveSystemBars()` or `ReachScaffold`. `navigationBarsPadding()` is not used. The arithmetic (`SafeInsets`) is a plain function with a unit test.
    - A board game is built on `GameScaffold` (`ui/Design.kt`): title bar and players fixed at the top, the board takes all the height that is left, the dock (notes, tiles, buttons) is pinned above the bars. Only a window too small for the header, a minimum board and the dock scrolls, with the dock after the board.
    - Proof without a device: `ReachabilityRulesTest` (source rules over all of `ui/`), `SafeInsetsTest`, and `ReachLayoutTest`, which renders the scaffolds, the dialog card, the sheet and the guide on the JVM at seven window sizes and three font scales, with three-button (48 dp), gesture (24 dp) and keyboard insets, and fails if any clickable node cannot be brought wholly inside the window or is under 48 dp. `node tools/reach_lint_web.mjs` does the source check for the PC client and `tools/reach_check_web.mjs` audits rendered pages. All run in CI (`.github/workflows/reach.yml`). `tools/reach_check.py` on a phone remains the last, optional proof.

### How a new screen stays reachable

1. Is it a full screen, a guide step or a board? Build it on `ReachScaffold` (top bar, scrolling body, pinned bottom bar) or `GuideScaffold`. Do not write your own `Column(fillMaxSize())` with a fixed bar.
2. Is it a dialog? `AlertDialog` (text scrolls, buttons wrap), `ConfirmDialog`, `Sheet`/`BareSheet`, or `AppWindow(fullScreen = true)` + `ReachScaffold`. Never `Dialog(...)`.
3. A floating control (a pill, a zoom button, a FAB)? Put it in a `Box` whose parent already sits inside the safe area, or add `windowInsetsPadding(safeInsets)`; never an absolute offset.
4. Fixed heights only for content that has no controls (a chart, a map) and sits inside a scrolling body; a button never gets a fixed container height of 200 dp or more.
5. Touch targets are at least 48 dp. Run `./gradlew :app:testDebugUnitTest --tests 'dk.maarse.app.Reach*'`; if the source rules flag your function, fix the layout, and only add an allow-list entry (with a reason) when the content really scrolls elsewhere.
6. On the PC client: dialogs are `.dlg` with the sticky `.foot` for buttons (a game dialog has its own Back/Close in the bar and hides the foot); `node tools/reach_lint_web.mjs` fails on a new kind of dialog container.
7. Does a finger that starts on it do something other than scroll (a board, a picture, a map, a chart)? It must own that finger: pan and pinch in the viewport itself (`ZoomBox`), `Modifier.holdDrags()` around boards without gestures, `keepGesturesFromScrollingParents()` on a map view. Never rely on a parent noticing that a child is busy. Add a test next to `BoardGestureTest`: a parent that scrolls, a swipe and a pinch on the viewport, and a control without the fix.


## Components

All components live in shared Compose files (see the [migration plan](android-migration-plan.md#shared-components)). Screens compose them; screens do not restyle them.

### Row

A tile or avatar, a title, an optional subtitle, and one trailing element:

- chevron (opens a page)
- `↗` (shortcut to another home)
- value text
- switch
- radio button
- signal badge
- sparkline
- one or two 48 dp play buttons

An optional tag after the title can say `MeshCore`, `Advanced`, `You control`, `Own choice` or `New`. A status dot before the subtitle can be OK, warn or bad. The whole row is the touch target. Rows are grouped in an inset card with dividers.

### Tile

A 30 dp rounded square with an icon. Coloured by category on the You front page and in search results. Everywhere else it is neutral: `surface2` ground and the icon in text colour.

### Banner

One line, 64 dp, a full-width tappable card with an icon, a title and one sentence. A tap opens the fix. There is at most one banner per screen.

| Kind | Colour |
| --- | --- |
| Alarm | Red |
| Not connected, no radio | Amber |
| Information | Accent container |

### Prerequisite line

A slim line inside a page: "The radio is not connected · Connect radio". The button on the right fixes it. Use it when a page needs a radio, the internet or GPS.

### Status hero

The top of a status page, for example Radio, Network or a sensor. It shows the state as a picture or a big value (Phone ⇄ Radio diagram, the sensor reading, an airtime bar), a one-line state chip, and at most one primary action. It has no frame and no explaining text.

### Guide (stepper)

A full screen, one step at a time:

- **Top bar:** back and the guide title with "2/5". No ring there: it looked like a loading spinner.
- **Under it:** step dots.
- **Step:** an illustration, the question, choice cards (illustration, title, one line and a radio mark) or fields, and a "Why?" card.
- **Bottom:** the primary button, plus Skip where a step can be skipped.

The guide ends with a progress step (ring and checklist) and a result: a drawn tick for success, or a shaking cross with "Try again".

Steps can depend on earlier answers. A skipped step is never shown, and Back never lands on it.

### Destructive button and confirm dialog

- **Button:** a red outlined button, 52 dp high and full width, with a trash icon and the verb.
- **Dialog:** a 28 dp card with a red icon, the title "Delete Coffee?", the consequence in one or two sentences, Cancel and the red verb.
- **After the action:** a snackbar with the result, and "Undo" for 5 seconds where the action can be undone.

### Empty scene

A small line illustration (about 170 × 120 dp), a title, one sentence and at most one button. The first-time empty state of a feature that needs setting up has the button "Start the guide".

### Bottom sheet

A grab handle, a title, a close button and the content (rows, choices or quick actions). Radio choices save at once and close the sheet. Fields are saved with Save.

### Segmented control

Two to four equal segments, each at least 48 dp high, on a `surface2` track. The selected segment is filled with the accent colour. A segment that cannot be used right now is dimmed and struck through. A tap on it explains why, for example "Connect the radio first".

### Search bar

A rounded field at the top of a list or tab. Search filters as you type. Results are grouped, and the matching text is highlighted. Settings search results show their path ("You › Radio › Firmware"). An empty result has a sentence with examples of what to search for.

### Tone picker

One screen used everywhere a tone is chosen:

1. "Play on: Phone | Radio" at the top.
2. My tones (n of 5), with an edit button per tone and "+ New tone". At 5 of 5, the row says "delete one to make a new one".
3. Built in (5).
4. From the phone (phone targets only): "Phone sounds", which opens Android's own picker, and "Choose a sound file".
5. Silent (not for alarms).

Each row has the name, the length, one 48 dp play button and a radio mark.

Opened from "My tones" without a target, the same screen manages tones. Tapping a tone edits it. A built-in tone opens as a new copy.

### Who makes the sound

A segmented control with Phone | Radio | Both. Alarms have Phone | Both only. Under it is one note line, for example:

- "Same as on Notifications and sounds"
- "Own choice. Choose Both to follow the front page again"
- "The radio is not connected, so the phone makes the sound"

A row with an own choice carries the tag "Own choice".

### Play button

A 48 dp circle with a phone or radio icon and a small play badge. The row subtitle reports the state:

- "Playing on the phone…"
- "Sending to the radio…" (amber) → "Played on the radio" → back to the normal subtitle
- "The radio did not answer · try again" (red) on error

### Tone designer grid

- 8 pitch rows. Columns are steps.
- 6 steps per page, so cells are at least 48 dp; turn pages with ‹ ›.
- One cell per column, because the radio plays one note at a time.
- The column that is playing lights up.
- A limit meter shows "1.0 of 5.0 s · 5 of 64 notes" and turns amber above 90 %.

### Page thumbnail and favourite card

- **Thumbnail:** a small card in the Page's own colour (from the Page's background colour, or from its address) with its first letter. 40 dp in rows.
- **Favourite card:** about 120 × 72 dp thumbnail with the title and host, and the star in the corner.

## Navigation

### Tabs

| Tab | What it holds |
| --- | --- |
| **Chats** | Conversations only. The top bar has Search (chats and people, with filters All, Unread, Direct and Channels) and + (New chat). At most one banner. |
| **Map** | The offline map with layers: people, repeaters, sensors, coverage, wardriving and offline maps. |
| **Explore** | Pages: search, Favourites, Announced now. Your Pages and Pages settings are in the top bar. |
| **You** | Your profile, equipment (Radio, Sensors), the network (Network, Tools), account and app settings, sharing and help, and the Advanced switch. |

- The bottom bar is visible only on a tab's root.
- Back goes one step back. From a tab's root it goes to Chats, and from Chats it leaves the app.
- A tap on the current tab goes to its top.

### New chat (the + in Chats)

The + in Chats opens one sheet, **New chat**:

- quick actions: Scan QR, Channel or group (a guide), Link or address, My contact card
- under them, your people

Everything else is added in its home:

- a sensor: You › Sensors
- a radio: You › Radio › Set up a radio
- a Page: Explore › Your Pages › + New Page
- a device on your account: You › Account and devices

### Simple and Advanced

- Simple is the default. Advanced is a switch at the bottom of You.
- Advanced adds technical pages (for example All numbers, Log, Spectrum, GPS, Administrators, Connected apps), extra steps in guides, numbers in subtitles and the 8 message kinds under sounds.
- Simple never hides a function a beginner needs: messaging, connecting a radio, sensors, Pages, safety tools and backup.
- An advanced row carries the `Advanced` tag in search results.

## Sitemap

In this tree:

- `(A)` = Advanced view only
- `guide:` = a guide (stepper)
- `↗` = a shortcut to another home

```text
Chats
├─ Search chats and people (filters: All, Unread, Direct, Channels; Mark all as read)
├─ + New chat (sheet): Scan QR · guide: Channel or group · Link or address · My contact card · people
└─ Conversation (Må:rse or MeshCore)
   ├─ Name → Contact (trust/safety number, nickname, route, position, groups)
   ├─ Call
   └─ ⋮ Play a game · Members · Invite · Who gets your messages (area) · Delete chat

Map
├─ Layers (sheet): people, repeaters, sensors, coverage, wardriving
├─ Point card (sheet)
├─ Offline map → guide: Get maps for offline use
└─ Wardriving map (started from You › Tools › Wardriving)

Explore (Pages)
├─ Search Pages (Favourites, Announced, Saved; recent before you type; maarse:// address)
├─ A Page (star, ⋮ share: link, QR code, send in chat; save offline; fetch again)
├─ Your Pages (top bar)
│  ├─ guide: Share your own Pages
│  └─ Edit Page (editor, preview, save and publish, copy address, Remove from the network)
├─ Pages settings (top bar): what to show, save favourites offline, notify, hidden Pages, clear recent
└─ guide: Get started with Pages

You
├─ Profile → Name and position · My QR code
├─ Your equipment
│  ├─ Radio (status hero Phone ⇄ Radio)
│  │  ├─ Connection (sheet) → Pick a radio · My home computer
│  │  ├─ Battery and temperature · GPS (A) · Bluetooth (code and name)
│  │  ├─ Radio tones (the beeper: volume, turn off, try) ↗ Notifications and sounds
│  │  ├─ Firmware → guide: Update firmware (my radio or a repeater) · Advanced (A)
│  │  └─ guide: Set up a radio (→ New radio by cable when the radio has no Må:rse)
│  └─ Sensors → a sensor (outputs and relays, owners) · guide: Set up a sensor
├─ The network
│  ├─ Network (status hero)
│  │  ├─ Role and regions · Internet and sharing (A) · Administrators (A) · Server on this phone (A)
│  │  ├─ Repeaters (you control / nearby) → repeater → Manage · Change several repeaters (A)
│  │  ├─ Nearby (announces) ↗ Explore for Pages
│  │  ├─ Neighbours and routes · Signal per neighbour (A)
│  │  ├─ Backbones → a backbone
│  │  ├─ Alerts
│  │  ├─ MeshCore (setup, sending, advert) → guide: Import from MeshCore
│  │  └─ For technicians (A): All numbers · Log
│  └─ Tools
│     ├─ Safety: Are you OK? (guide) · Emergency message
│     ├─ Troubleshooting: A message's journey · Ping test · Traffic (A) · Network crawl (A) · DHT check (A)
│     ├─ Find radios: Sight · Fox hunt · Antenna aiming (A)
│     └─ Coverage and air: Range walk · Wardriving (guide, Found on this trip, Sharing) · Spectrum (A) · Recordings (A)
├─ Account and app
│  ├─ Account and devices → guides: Get started with an account, Add a device · Backup and restore (backup, 24 words, restore) · Followers (A)
│  ├─ Notifications and sounds → a kind of message → tone picker → tone designer
│  ├─ Appearance and language
│  └─ Connected apps and services (A): ATAK · APRS · MQTT / Home Assistant · Satellite link
├─ Share and help: Share Må:rse · Help and about (Android Auto, Welcome guide)
└─ View: Advanced switch
```

The first start runs the Welcome guide, then account and the radio question, and ends in Chats. For connection modes and roles, follow
[who is the node](../concepts/who-is-the-node.md). When the phone or computer is the node, the radio is only its modem and has no role to choose.

## Patterns

### Empty states

Show the empty scene with one button that starts the right guide or action. Do not show an empty list with only a hint.

### Offline and prerequisites

If a page needs something that is missing, say so at the top with a prerequisite line and a button that fixes it, for example "The radio is not connected · Connect radio". The page still shows what it can, such as saved Pages or the last known values.

### Progress

- Long work shows a progress ring with a checklist.
- Transfers over LoRa show "1.4 of 3.1 KB · about 6 s left" and a Stop button.
- Partial content is shown as it arrives, with a skeleton for the rest.

### Errors

Say what happened and what to do, in one sentence, with one button: Try again, Open saved version or Connect. Errors in guides go back to the step that can fix them.

### Confirmations

Only destructive or costly actions ask first, for example sending a large picture over LoRa. Everything else acts at once and offers Undo.

### Guides with conditional steps

A guide asks only what applies:

- When this phone is the node, the radio is a modem: there is no role step.
- A radio that moves gets no mast height or fixed place.
- Wi-Fi is asked only for a radio that stays put.

Choices that change the route through the guide are made at the start: "My radio or a repeater?" and "Does the radio have Må:rse?".

## Writing

- Use plain, friendly English with the informal "you" and short sentences. The Danish translation uses "du".
- Buttons are verbs with an object: "Connect radio", "Save and publish", "Remove from the network". Never use "OK", "Submit" or "Rename".
- Write the product name **Må:rse**. The feature is **Pages**, never "Sider" or "BBS". In Danish it stays "Pages".
- Write numbers with units: "3 min ago", "2 hops", "1.3 KB", "87 %".
- A node without a name is "Unnamed repeater", "Unnamed person" or "Unnamed radio", with its four-character code in the subtitle, or after the name where there is one line ("Unnamed repeater · 4e41"). Unnamed entries come last and fold behind "Show all N"; their avatar is "?".
- Say what is true now: "Waiting for a route", "Sent to the radio…", "Played on the radio".
- Keep explanations in "Why?" cards, not on the page.

## Accessibility

- Contrast is WCAG AA in both themes: 4.5:1 for text and 3:1 for icons, large text and control borders. `textMute` is never used for content.
- Touch targets are at least 48 × 48 dp.
- Every icon-only button has a content description ("Play on the radio: Hello"). A switch and a radio button expose their role and state. A segmented control is a radio group.
- Status changes that matter, such as "Sent to the radio…" or an alarm, are announced politely. Alarms are announced assertively.
- Colour is never the only signal: state is also said in words or with an icon.
- Text scales with the system font. Layouts wrap and never clip.
- Reduced motion turns animations off. See [Motion](#motion).

### Reachability and the test matrix

Rule 21 is checked on the dev phone with `adb shell wm size`, `wm density` and `settings put system font_scale`, always restored afterwards (`tools/reach_check.py drive` does this in a `finally` block; the phone's normal font scale is 1.1).

| Case | Window (dp) | Font scale | Why |
|---|---|---|---|
| Small phone | 320 × 568 | 1.0 | smallest realistic phone |
| Compact phone | 360 × 640 | 1.3 | common small phone with a large font |
| S25-like | 360 × 780 | 1.0 and 1.15 | the owner's phone, where the bug was seen |
| Tall phone (S26 Ultra class) | 412 × 915 | 1.0 and 2.0 | very tall, very large font |
| Landscape phone | 780 × 360 | 1.0 | short window, keyboard covers most of it |
| Split screen / small window | 360 × 400 | 1.0 | multi-window |
| Fold cover screen | about 360 × 840 | 1.0 | narrow and tall |
| Fold unfolded | about 700 × 780 | 1.0 | near square, two panes |
| Navigation | gesture bar and three-button bar | | the bottom inset differs |
| Keyboard open | every screen with a text field | | the keyboard inset |

A control is reachable when, at some scroll position, it lies completely inside the window and not under the status bar or the navigation bar. Results per screen and case are in [review-responsive-audit.md](review-responsive-audit.md).

## Map markers in a crowd

The Map never moves a pin away from its place. The same rules hold in the PC web client (`MapCluster.kt`, the `<map-cluster>` block of `index.html`).

- Pins that would cover each other become one **bubble**: the count, in the middle of its members, 48 dp to hit. The ring round the count shows the share of each kind; an alarm inside makes the bubble the alarm colour. Bubbles carry no name.
- **You** and the chosen point always stand alone. A bubble they would hide is drawn beside them with a line to its true place. APRS stations are a layer of their own and are not gathered.
- A tap on a bubble zooms until its members stand apart. Members of one place (still on top of each other at the deepest zoom) open as a **ring** with thin lines to the true point (up to 8), or as a **list** sheet. On a map that cannot zoom that far (the plain grid on the phone) the list opens.
- What a filter hides is a faint dot on the phone and not drawn on the PC.

## Zoomable boards

A board with many small squares (Tilewords, 13 x 13) sits in a zoomable viewport instead of being scaled to the width, so every screen size works. Zoom 1 is "fit" and the limit is 3 x. It opens at fit when squares are at least 28 dp and otherwise zoomed in (squares of about 34 dp) on the last played word. Pinch, drag with inertia and clamping, and double tap to toggle; a tap on a square that is too small zooms in to it first.

**Layout (Wordfeud).** The title bar and the players (names, scores, whose turn) are fixed at the top. The viewport takes ALL the height that is left, at the full width; at fit the square board is centred and letterboxed in it. The dock is pinned at the bottom above the navigation bar and the keyboard: the note line (last move, bags), the hint, the tile rack and the action buttons, at a constant size, never scaled by the board zoom. "Give up" is in the overflow menu at the top. On Android this is `GameScaffold`; on the PC client the dialog gets the class `gm-fill` (flex column, the viewport `flex: 1 1 0`). Only a window too small for the header, a viewport of at least 160 dp and the dock makes the whole body scroll, with the dock after the board.

**Gesture capture.** A drag or a pinch that starts on the viewport never scrolls the dialog. Android: `ZoomBox` takes a finger's movement once it is past the touch slop and every gesture with two fingers, and gives up only when a lifted tile below it took the movement (a consumed DOWN of a second finger is ignored). Web: `touch-action: none` and `overscroll-behavior: contain` on the viewport, `preventDefault` on `touchmove`, pointer capture once a drag starts. Chess, four in a row and backgammon have the same rule (`holdDrags()` / `touch-action: none`). A lifted tile sits above the finger, the board pans at the viewport edge, and a tile dragged out of the viewport returns to the rack. Reduced motion turns the gliding and the animated zoom off. The PC client behaves the same (`gmZoomable`). The math is `BoardZoom.kt`, unit tested; the gestures are tested by `BoardGestureTest` and `GameFrameTest` (Android, real pointer input on the JVM) and `tools/games_browser_test.mjs` (PC, real touch input in a browser).

## Light and dark

- The theme follows the system by default. Appearance and language can force Light or Dark.
- Both themes use the same tokens, as described in [Colour](#colour). Dark gets depth from lighter surfaces, and light gets depth from soft shadows.
- Every screen is checked in both themes before it is done.

## Sound model

### Who makes the sound

- **Notifications and sounds** has one choice at the top: **Who makes the sound? Phone | Radio | Both.** At first it is Both when a radio with a beeper is connected, and Phone otherwise.
- Every kind of message inherits that choice. A kind's own page shows the same three choices, with the inherited value selected. Choosing another value stores an own choice for that kind. The kind's row then shows "Own choice", and the front page offers "Reset all to [choice]". Choosing the inherited value again removes the own choice.
- **Alarms** (sensor alarm, official warning, Are you OK?) offer **Phone | Both** only, so an alarm can always be seen and heard on the phone. If the front page says Radio, alarms use Both.
- **Phone** sets the radio's tone for that kind to silent. **Radio** makes the phone's notification silent, but the message is still shown. **Both** plays on both.
- **When the radio is not connected,** or its beeper is turned off, the phone makes the sound. Choices that need the radio are sent to it at the next connection.

### Kinds

- **Simple** shows four groups: People (direct message, mentioned), Groups (private group, channel), Alarms (sensor alarm, official warning, Are you OK?) and MeshCore.
- **Advanced** shows the 8 kinds the radio knows.
- **Calls** have their own row. They ring on the phone only, and the default is the phone's ringtone.

### Tones

| Built-in tone | Notes (MIDI/ms, 0 = pause) | Used for |
| --- | --- | --- |
| Hello | 91/100, 96/200 | People |
| Dot | 93/100, 0/100, 93/100 | Groups |
| Echo | 96/100, 91/100, 88/200 | MeshCore |
| Ask | 89/100, 0/100, 89/100, 96/300 | Are you OK? |
| Alarm | (96/200, 91/200) × 3, 0/200, (96/200, 91/200) × 3 | Sensor alarm, official warning |

- The five built-in tones above are told apart by rhythm and direction. All are in the beeper's clear range (MIDI 88–96, about 1.3–2.1 kHz).
- The tones fit the radio's rules: at most 5 s, 64 notes and a 16-byte name, and every note is MIDI 48 or higher. They also open exactly in the designer grid.
- You can keep up to **5 own tones**. They are drawn in the tone designer (grid, speed Slow/Normal/Fast, name, play on phone or radio, limit meter, Save, Save as copy, Delete), or brought in as ringtone text (RTTTL) or a MIDI file.
- **On the phone only,** a kind can use the phone's own sounds (Android's ringtone picker) or a sound file (MP3, OGG or WAV, at most 10 s and 1 MB). The file is copied into the phone's Notifications folder. The radio cannot play files, so it uses a Må:rse tone instead. This shows as the row "On the radio: Dot", which you can change.
- **Deleting a tone that is in use** names who uses it. Those kinds get their built-in tone back, and Undo is offered.
- **Alarms cannot be silenced.** Alarms have "Sound even when Do not disturb is on" (on by default; needs Android's permission). Messages follow Do not disturb and the phone's volume. Every kind has a Vibrate switch.

## Pages

- **Explore** is one scrolling page with no segments:
  - the search bar "Search Pages or type an address"
  - at most one banner
  - **Favourites**, as large cards in one row, in your order
  - **Announced now**, a live list
- Each row in Announced now shows the thumbnail, title, a one-line description, "host · hops · 3 min ago", a `New` tag, a saved-offline icon and the star.
- Tap a row to open the Page. Long press for: Open, Favourite, Save offline, Move first, Share, Not interested. "Not interested" hides the Page and offers Undo.
- **Search** filters as you type. Results are grouped as Favourites, Announced and Saved (found in the text), with the matching text highlighted. A `maarse://` address gives an "Open address" row.
- **A Page** has a slim top bar with back, thumbnail, title, "host · hops · fetched 09:40", the star and ⋮. The ⋮ menu has: Copy link, QR code, Send in chat, Save offline and Fetch again. Links to other Pages are listed under "Other Pages". Pictures over LoRa wait for a tap and show their size and time.
- **Page states:**

  | State | What the page shows |
  | --- | --- |
  | Saved | Shown at once |
  | Loading | Ring, "Fetching from X · 2 hops", bytes and time left, partial content, Stop |
  | Unreachable | Try again, Open saved version |
  | Too big | "180 KB takes about 12 min over LoRa", Fetch anyway, Not now |

- **Your Pages** shows the sharing status (sharing, needs the repeater or anchor role, or off), the list with Published or Draft, Copy address, Import and "+ New Page". Edit Page ends with the red "Remove from the network" and a confirm dialog. If this phone cannot share Pages, the page shows an empty state that leads to the guide.
- **The guide "Share your own Pages"** asks, in order:
  1. Host: this phone or a computer
  2. Write or import
  3. Editor or files
  4. Where to share from
  5. Preview
  6. Publish
  7. Done

  A radio does not store Pages. A host does: the phone as an anchor, or a computer.
- **Pages settings** has: what to show under Announced now (everyone nearby, favourites and contacts only, or off), save new versions of favourites offline, notify about new Pages from favourites, hidden Pages, and clear recent.
- **Other entries are shortcuts to Explore:**
  - a `maarse://` link in a chat opens the Page itself
  - Network › Nearby links to Explore
  - search in You finds Pages
