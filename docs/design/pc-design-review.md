# PC client design review (You / Dig and its sub-pages)

> **Type:** review · **Status:** `working copy`, written 2026-12-20 on branch `design-direction`.
> Source: `maarse-client/index.html` (line numbers as of commit 4d2e82b) and the live client at
> http://127.0.0.1:8080/ (installed host 0.9.47, Danish UI, Advanced view on), looked at in Chrome at
> 1920 px. The window could not be resized, so the narrow-window notes (~1000 px) come from the CSS
> breakpoints, not from screenshots. Nothing was changed on the host.

Related: [android-design-direction.md](android-design-direction.md) (four places, 20 rules),
[parity-matrix.md](parity-matrix.md), [finish-plan.md](finish-plan.md).

## 0. Summary

- The **You** menu is the new design: grouped `button.si` rows with a subtitle (`#snav-main`, line 2058).
  About a third of the pages behind it are new too: they use `setPage()` (line 18713), with `.card`,
  `.card.hubs` and `h3.grp`. The rest are older pages: `.secure` (580 px, bare `h3`, rows of plain
  buttons), `.warn` boxes used as cards, `.xp`, or no wrapper at all. Moving between them feels like
  moving between two apps.
- **Radio, Tools and Help in the You menu do nothing.** The cause is in section 2, item 1.
- The Back button in the page header is hidden by CSS on every page, so no sub-page has a working
  Back.

## 1. Design rules to keep

These rules describe what already exists in the newer pages. Every page should follow them.

**Tokens** (`:root`, line 66 and 527): `--bg`, `--panel`, `--raised`, `--ink`, `--muted`, `--line`,
`--accent`/`--accent-soft`/`--accent-ink`, `--signal`/`--signal-soft`, `--warn`/`--warn-soft`, `--ok`,
`--mc`/`--mc-soft`, `--r: 10px`, `--shadow`, `--font`, `--mono`. Do not hard-code colours. Existing
hard-coded colours to replace: `.svc-log .err` `#d33`, `.svc-confirm` `#d33`, `.dot.bad` fallback.

**Page shell**
- A settings page is built with `setPage(box, title, sub, ...kids)`. It sets `#chat-title` and
  `#chat-sub` and wraps the kids in `.pad.scrolly > .setpage`, and the content box gets `.flush`.
- Width: `.setpage` max 760 px. A dashboard-like page uses `.setpage.wide` (1000 px). No other
  max-widths (580, 640, 900, 520, inline 760).
- Padding: `.pad` 16px 20px 24px (12 px under 760 px). Gap between blocks: 14 px (`.setpage` grid gap).
- Header: every page has a title and a one-line subtitle (`#chat-sub`). Never leave the subtitle empty.

**Section and card**
- Section title: `h3.grp` (11.5 px, uppercase, muted, line 666) above a card. Do not put bare `h3` or
  `h4` titles straight on the page background.
- Card: `.card` (raised, 1 px `--line`, radius 14, padding 14, gap 10). Card title: `.card h4`
  (15 px). Explanation: `.cardnote` (12.5 px muted). Small print under a control: `.hint`.
- Warning card: `.card.warnc`. MeshCore card: `.card.mcc`. Status line: `.statusline` with `.dot`
  (`.on`, `.amber`, `.mc`).

**List rows (the main pattern)**
- A group of navigation rows is `hubGroup(title, rows)` → `.hub-grp > h3.grp + .card.hubs`.
  Each row is `hubRow(icon, title, sub, fn, {value, dot, adv, disabled})` → `button.si` with
  an svg icon, `<span>` title + `<small>` subtitle, and an optional `em.hub-val` value on the right.
- Icon tile: the Profile page (`.pf-grp .card.hubs .si > svg`, line 1773) gives each row icon a 34 px
  tinted tile (`--accent-soft`). Only Profile has it. Make it the rule for every `.card.hubs`.
- A choice in a list: `button.si[role=radio]` with `i.rd` (see `renderPagesSettings`,
  `renderSoundKind`). A switch: `button.si[role=switch]` with `i.sw`.
- A key/value fact: `.drow` inside `.dgroup` (details pane) or `hub-val` in a row. Do not use old
  `table.stats` or `.row` lines.

**Buttons**: `dbtn(text, fn, cls)`. Use `primary` for the single main action of a card, a plain button
for secondary actions, `ghost` for in-row and back actions, `danger` for destructive ones (only
after a confirm card), and `sm` in headers. Buttons go in `.btnrow`. The page must never have a
full-width or oversized primary button (Tools "Find repeaters" in `.xp` is one).

**Segmented choice**: `.seg` with `aria-pressed` (Notifications). Do not use rows of pill buttons that
look like tabs (`.xp` tab row).

**States**
- Empty: a `.card` with a `.cardnote` sentence and, if there is one, a button that solves it (see
  `renderBluetooth`, `renderTones` with no radio). Do not show a bare `.muted` line.
- Loading: a `.cardnote` "Fetching …" inside the card that will hold the data, never the whole page.
  A page must start its own loading when it opens (in `setView` or in its renderer), not only in a
  menu button's click handler.
- Error: `.card.warnc` with the message and a "Try again" button.
- Not connected / no radio: the `radioState()` sentence plus `dot amber`, and the row is disabled with
  "Needs a radio" (pattern in `renderToolsHome`).

**Navigation**
- The left pane (`#pane-settings`) holds the You menu. The active row is highlighted (`button.si.active`),
  and a sub-page highlights the menu row it belongs to.
- Every page below a hub page shows `‹ <parent>` in the header (`#btn-back-view`, chosen by `backFor`).
  The hub pages (radiohome, toolshome, network, notifs, help, profile) are the parents.
- Simple vs Advanced: technical rows carry `.adv`. Hub pages count what they hide with `hubAdvNote`.

**Words**: plain words, one name per page everywhere. The menu row, the hub row, the page title and the
palette entry must use the same name ("Tools" is not "Experiments").

## 2. Change list

Severity: **bug** (does not work), **consistency** (works, breaks the shared look or rules), **polish**.

### Bugs

1. **You › Radio, Tools, Help do nothing** (`nv-radio`, `nv-tools`, `nv-help`). Root cause: line 17293
   gives every `#pane-settings button[data-view]` a click handler, but it runs **before** line
   19040-19042, which is where these three buttons first get their `data-view` (`radiohome`, `toolshome`,
   `help`). They never get a handler. Checked live: clicking them leaves `state.view` unchanged, and
   `onclick` is null on the three (Sensors and Apps have their own handlers and work). The Ctrl K
   palette (line 19066) and the settings search lead to the same dead buttons.
   Fix: put `data-view="radiohome|toolshome|help"` straight into the HTML at lines 2060, 2064 and 2071,
   and delete lines 19040-19042. Or move the generic binding loop (17293) below 19046. Both together is
   safest. Add a check to `client_browser_test` that every visible `#snav-main .si` changes the view.
2. **The Back button never shows.** Line 677 sets `#btn-back-view { display: none; }`, so
   `decorateHead()` (17974) changes `hidden` with no effect. Checked live on `diag`: `hidden=false`,
   computed `display:none`. Fix: change the rule to `#btn-back-view[hidden] { display: none; }`. Then
   extend `backFor()` (17966) so that every sub-page has a parent: radio, bluetooth, tones, firmware,
   mcgateway → Radio (radiohome); experimental, diag, traffic, emergency, wardriving, batch → Tools;
   soundkind, tones (from Notifications) → Notifications; backup, myqr, meshcore-setup → Profile;
   connections, computer, service → You (overview). The label goes through `t()`.
3. **The You column is too narrow.** `body[data-tab="settings"] main` gives the list 280 px (line 614),
   while Chats has 330 px (611). After the 8 px pane padding and the scrollbar about 248 px is left.
   Two-line rows crowd together, and the "Advanced view" subtitle and long Danish subtitles are cut
   off. Fix: 340 px (and 300 px under 1100 px), and make `.snav h3.grp` margin 16px 8px 4px.
   `button.si` in `#snav-main` gets padding 9px 12px, min-height 44 px, `gap: 2px` between rows and a
   20 px icon in a 32 px tile (the same tile as rule 1, row icon).
4. **The me-card wraps.** `.me-card` (line 986) has 3 grid columns but 4 children (avatar, name, QR,
   copy). The copy button drops to a second row under the avatar (measured at y 186 vs 125), and the
   name gets only 136 px. Fix: `grid-template-columns: 44px minmax(0,1fr) auto auto`, or put QR and
   copy in a `.btnrow` cell. Also make the name block a single click target to Profile with a
   chevron.
5. **Service and log stays on "Fetching …"** when it is opened any other way than its own menu button
   (palette, a hub row, `setView("service")`). Polling starts only in `$("btn-service").onclick`
   (15524). The same goes for `traffic` (`trStart` in 16098) and `connections`/`computer` (`hsLoad` in
   15343-15344). Checked live: `/api/service/status` answers, but the page kept "Fetching …". Fix:
   start the loading in `setView()` (8724, next to the `status`/`radio` blocks) when `v` is
   service/traffic/connections/computer, and make the button handlers plain `setView`.
6. **The `account` view renders a chat.** It is in `VIEW_TAB` (17180), but `renderChatInner` has no
   branch for it, so it falls through to the conversation code (the live sweep showed the "public" area
   filter). Fix: remove `account` from `VIEW_TAB`, or send it to `profile`.
7. **The shortcuts page is out of date.** `SHORTCUTS` (18856) says "Ctrl 1 … 4: Chats, Map, Nodes,
   Mesh". The places are Chats, Map, Explore, You. Also "Ctrl ,: Settings" should be "You".
8. **The sub-page does not highlight its menu row.** `setView` (8733) only marks the row whose
   `data-view` equals the view. On bluetooth, radio, tones, firmware, experimental, diag and soundkind,
   nothing in the menu is active. Fix: a small `PARENT_VIEW` map (the same as the one used by
   `backFor`), and mark `PARENT_VIEW[v] || v`.

### Consistency: old pages to move onto `setPage` + cards

Each item: rebuild the page with `setPage(box, title, sub, ...)`. Turn each bare `h3` section into
`hubGroup` or `.card` with `h4`. Put buttons in `.btnrow` and inputs in `.card`. Keep every function
and every id that tests use.

9. **radio** "Radioer, rolle og regioner", `renderRadio` 5990: `.secure` 580 px, empty subtitle, form
   rows with labels on the left, bare `h3`, raw text "Options on the command line (marked *) win over …
   --service --data C:\ProgramData\Maarse\data" shown to ordinary users, "Everything ›" not translated.
   Split it into cards: Connected radios, LoRa radio, Administrators and Regions. Move the command-line
   note behind Advanced or Details. **Check [who-is-the-node](../concepts/who-is-the-node.md) before
   you touch it:** when the computer is the node the radio is a modem, and the title must not offer a
   "role".
10. **firmware** `renderFirmware` 7623: no subtitle. Its cards are custom, not `.card`, and an
    `Advanced` `<details>` floats in space. Use `setPage("Firmware", "Update your radio or a repeater")`,
    two `hubRow`s ("Update my radio", "Update a repeater") in a `.card.hubs`, and Advanced as a
    `hubGroup`.
11. **backup** `renderBackup` 13615: `.secure`, no subtitle, bare headings, the browser's default file
    input, tiny text. Use three cards: Your account (state + phrase), Export, Import. Hide the file input
    behind a `dbtn("Choose a file …")`.
12. **experimental** `renderExperimental` 10708 (`.xp`, 1000 px): titled "Eksperimenter" but reached
    from "Tools". A second set of 12 pill tabs repeats the Tools hub. The "Find repeaters" primary
    button is oversized. Fix: the title is the tool's own name ("Antenna aiming", "Fox hunt" …) and
    Back goes to Tools (item 2). Drop the pill row when you arrive from the Tools hub, or turn it into
    `.seg` only for Advanced. Use `setPage` (760) and normal `dbtn` sizes.
13. **diag** `renderDiag` 6743: uses `.warn` boxes (line 294, a misnamed card), `table.stats`, mixed
    English ("every", "Sends a trace route again and again …"). Fix: `diagSec` creates `.card` + `h4` +
    `.cardnote`. Tables become `.drow` lists, and the text goes through `t()`.
14. **service** `renderService` 15474: `.secure.svc` 900 px, bare `h3` "Status/Control/Log", buttons in
    `.row`, "0 af 0 lines" in mixed languages, hard-coded `#d33`. Fix: cards Status, Control and Log on
    `setPage(...).classList.add("wide")`. Restart/Stop use `dbtn` (Stop as `danger` inside the confirm
    `.card.warnc`). Use tokens for the colours.
15. **connections / settings / computer** `renderSettings` 15230: `.secure` form pages. Same treatment
    as item 9: one card per block, `h3.grp` above each.
16. **traffic** `renderTraffic` 16079, **batch** 16046, **sharepages** 15957, **shareapp** 15907,
    **mcgateway** 15801, **myqr** and **meshcore-setup** (3593, 14976): all `.secure` 580 px with bare
    headings. Move them to `setPage` and cards. For meshcore-setup, set the subtitle and use a `.card.mcc`.
17. **remote** `renderRemote` 13330: `.warn` 560 px box with bold text as the title. Use a card with
    `h4` "Connect to maarse-host" on `setPage`.
18. **alerts** `renderAlerts` 19466: inline `maxWidth:760px` and `cssText` lists, "No alerts …" as a
    bare `.muted` line. Use `setPage`, an empty state card, and one `.card` per alert.
19. **status** `renderStatus` 5876: `.row` 520 px and an old table. Use `.tiles`/`.tile` inside
    `setPage(... wide)`.
20. **Hub rows without icon tiles.** radiohome, toolshome, help, notifs and pagesettings use
    `.card.hubs` with a bare 16 px muted icon, and Profile uses tinted tiles (`.pf-grp`, line 1773, added
    only at line 6878). Fix: move the tile rule to `.card.hubs .si > svg` and drop the `.pf-grp`
    special case, so that every hub page looks like Profile.
21. **Two CSS definitions of `.si`** (978-985 as `button.si`, and 1461-1468 as `.si`), of `.hint`
    (236 and 661) and of `.empty` (272 and 795). Keep one of each, next to the Settings block at 975.
22. **Help › Licences** opens `github.com/dh-maarse/maarse`. Check the repository URL (the project notes
    name `trixxor/maarse`). The Version row is a `div.si` with inline `cursor:default`. Make it a
    `hub-val` row.
23. **Notifications page**: the "Radio tones" card holds a bare `el("button")` (18804), and
    `#btn-notify` is moved in as a raw button. Use `hubRow("bell", "Radio tones", …)` inside the "Sound
    for each kind" group, and a `hubRow` for browser notifications.
24. **Overview**: the page uses inline styles for the profile card (18721-18723). The MeshCore card
    shows English "Connected · 0 nodes heard" in the Danish UI: it is a template string that does not go
    through `t()` (18734). Move the inline styles to a class (`.ov-me`) and translate the string.
25. **Mixed language seen live**: "MQTT, APRS and the internet link" (`nv-apps` subtitle, 2068),
    "2 other enheder" (Profile devices strip), "0 af 0 lines" (service), "Everything ›" (radio
    regions), diag help text. Run `i18n_check` after the fixes and add the missing keys.

### Polish

26. The You menu subtitles are a different colour weight from the hub rows. Use the same
    `button.si small` everywhere (11.5 px muted). Let the subtitle wrap to 2 lines in the menu instead
    of an ellipsis once the column is 340 px.
27. The "Advanced view" switch row looks like a menu entry. Put it in its own card at the bottom of the
    menu with a short sentence, like the phone.
28. The "This computer" group (Storage and web access, Service and log, Keyboard shortcuts) has no
    subtitles, while the other groups do. Add one line each.
29. `.hint` has `margin: 4px 8px`. Inside `.card` that gives an odd indent. Set `.card .hint { margin: 0 }`.
30. The narrow window (≤1100 px): the rail shrinks to 60 px, but the content has only about 660 px with
    a 340 px list. `.grid2` stays two columns until 760 px. Switch `.grid2` and `.setpage .two` to one
    column at 1100 px when `body[data-tab=settings]`.

## 3. Batches

Four independent batches. Each owns its regions of `index.html` and does not edit the regions of
another. Shared helpers (`setPage`, `hubRow`, `hubGroup`, `dbtn`) are **only read** by batches 2-4.
Only batch 1 may change them.

### Batch 1: Navigation and the You column (bugs)
Items **1, 2, 3, 4, 5, 6, 7, 8, 20, 21, 26, 27, 28, 29, 30**.
Owns:
- the HTML of `#pane-settings` (lines 2049-2097);
- CSS lines 595-625 (pane widths), 666-677 (`.grp`, `#btn-back-view`), 970-999 (Settings block),
  1302-1328 (breakpoints), 1457-1469 (duplicate `.si`), 1753-1775 (`.card.hubs`, `.pf-grp`);
- `setView` (8724-8772), `backFor`/`decorateHead` (17966-17981), `markTab`/`tabOfView`/`setTab`/`VIEW_TAB`
  (17176-17257), the binding loop at 17289-17293, lines 19040-19054 and `paletteItems` (19058-19074);
- `SHORTCUTS` (18856), and the helpers `setPage`/`hubRow`/`hubGroup`/`hubAdvNote` (18713, 18890-18919);
- the service/traffic/hs loading moved into `setView`. Only the button handlers at 15343-15344, 15524
  and 16098 are touched, not the renderers;
- tests: `client_browser_test` check that every visible You row opens a page and that Back is visible
  on sub-pages.

### Batch 2: Radio and Firmware pages
Items **9, 10, 22, 23, 24**.
Owns `renderRadio` and its helpers (5990 to about 6187, not `renderBluetooth`), `renderFirmware` and the
`ff`/firmware helpers (7623 to the end of that block), `renderOverview` (18719-18740), `renderNotifsPage`
(18787-18806), `renderHelp` (19028-19038) and `renderRadioHome` (18925-18954). Read
`docs/concepts/who-is-the-node.md` first. Check the Android Radio page, the Firmware page and the
Overview at the same time (CLAUDE.md parity).

### Batch 3: Tools and diagnostics pages
Items **12, 13, 17, 18, 19**.
Owns `renderExperimental` and `.xp` CSS (1546 and the 10708 block), `renderDiag`/`diagSec` (6743-6826),
`renderStatus` (5876-5989), `renderRemote` (13330-13469), `renderAlerts` (19466 to the end of that
function) and `renderToolsHome` (18958-18992). Keep the tool tabs (`xp.tab`) working from the Tools hub
(`toolGo`).

### Batch 4: Account, host and sharing pages (`.secure` family)
Items **11, 14, 15, 16, 25**.
Owns `renderBackup` (13615-), `renderSecurityView` (13470-13614, myqr), `appendMeshcoreAccess` and the
meshcore-setup branch (3593-3605, 14976-), `renderSettings` (15230-15322), `renderService`/`svc*`
(15403-15523), `renderMcGateway`, `renderShareApp`, `renderSharePages`, `renderBatch` and `renderTraffic`
(15801-16097), and the CSS `.secure`/`.svc`/`.warn` (294-296, 483-489, 1832). Item 25 (i18n keys) is
done by each batch for its own strings, and batch 4 runs `i18n_check` last.

**Order:** batch 1 first, since it changes the shared helpers and the Back/parent map. Batches 2-4
can then run in parallel. Each batch ends with `client_syntax_test`, `client_browser_test` and
`i18n_check`, and states which Android screen it checked for parity.

## 4. Batch 1 done (2026-12-20)

Fixed in `maarse-client/index.html`: items 1 (`data-view` now in the HTML for Radio, Tools, Help; late assignment removed),
2 (`#btn-back-view[hidden]`, plus `PARENT_VIEW`/`PARENT_LABEL` so every sub-page has a Back), 3 (You column 340 px, 300 px under
1100 px, roomier rows with icon tiles, subtitles wrap to two lines), 4 (me-card has four columns), 5 (`setView` starts the
loading of service, traffic, connections and computer; the button handlers are plain `setView`), 6 (`account` removed from
`VIEW_TAB`), 7 (shortcuts text: Chats, Map, Explore, You), 8 (sub-pages light their parent row; Tones from Notifications
goes back to Notifications), 20 (icon tiles on every `.card.hubs`), 21 (one `.si`, `.hint`, `.empty`), 26-30 (subtitle wrap,
Advanced switch in its own card at the bottom, subtitles for the "This computer" rows, `.card .hint` margin, one-column
grids under 1100 px). Licences link now points to `maarse-dk/maarse` (the git remote). New da.json keys added for four new
strings. `tools/client_browser_test.mjs` has a new check: every enabled You row opens its page, Back shows on a sub-page and
its parent row is lit.

Left: the Android parity of the Back/parent behaviour was not looked at. The Overview/Profile rows that are not `button.si`
(`#btn-profile`) also get the `active` class, which has no styling. The name block in the me-card has no chevron yet.

## 5. Batch 2 done (2026-12-20)

Radio and Firmware pages moved onto `setPage` with cards, in `maarse-client/index.html`:
- **radio** (item 9): title and subtitle set; one card per block (Connected radios and host options, LoRa radio with the
  main fields and the rest under More, Role, Administrators, Regions, Bluetooth code and name, Wi-Fi backbone). The remote
  "Manage <node>" view uses the same cards and a `card warnc` trial banner. The command-line note of the service is now behind
  Details. Who-is-the-node: when the computer is the node the title is "Radios", the role card is called "Role of this computer"
  and says the radio is only its antenna; no step changes the mode. The `renderSettings` "radio" part (owned by batch 4) is
  re-wrapped into cards in `renderHostRadios`, so batch 4 can restyle it without breaking this page.
- **firmware** (item 10): subtitle, two hub rows under "Update", the guided flow inside a card, shared loading and error
  cards, Advanced as a card with the file picker behind a button.
- **help** (item 22): Version is a static `hub-val` row. **notifications** (item 23): Radio tones and browser notifications are hub rows.
  **overview** (item 24): inline styles moved to `.ov-me`, MeshCore line translated.
- New da.json keys added for the new strings; `i18n_check` clean. Remaining: the old `valueRow`/`editDialog` helpers are now
  unused by Radio; Android parity of these pages was not checked.

## Batch 3 done (2026-12-20)

Items 12, 13, 17, 18, 19 in `maarse-client/index.html`. Tools pages: `renderExperimental` now uses `setPage` and takes the title and
subtitle of the tool that was opened (same names as the Tools hub rows; 760 px, or wide for spectrum, recordings, battery, walk, remote
and neighbours). The row of 11 pill tabs is only shown in the Advanced view, as a wrapping `.seg`. The `.xp` max-width and padding are
gone, and `.sg-btn` ("Find repeaters" and the other tool buttons) has normal size (the big "I am OK" button keeps its size on purpose).
`renderDiag`/`diagSec`: cards with `h4` + `.cardnote`, power facts as `.drow` rows, tables in a scroll box, empty states as cards, number
inputs no longer stretch. `renderStatus` and its helpers (`statusCard`, `batteryCard`, `targetPicker`, `remoteWaiting`): `setPage` wide,
cards, `.dgroup` rows, Short/Full status as `.seg`, "Details" as a card, "Fetching…" inside a card. `renderRemote`: card plus a card
with the emergency key behind a details row. `renderAlerts`: `setPage`, "Received" and "Issue an alert" groups, empty-state card, issue
form in a card. `renderToolsHome` already followed the rules (no change). Four new da.json keys. `client_syntax_test`,
`i18n_check` and `client_browser_test` pass.

Left: the inner content of the tool tabs (`tripRender`, `sigRender`, spectrum, recordings, battery, neighbours) still has its own bare
`h3` sections and `.muted` empty lines; the panels `pingPanel`, `crawlPanel` and `dhtPanel` keep their `.row` layout and two
hard-coded colours; the Tools rows marked "Needs a radio" are not disabled. Android parity was not checked.

## Batch 4 done (2026-12-20)

Items 11, 14, 15, 16, 25 in `maarse-client/index.html`. Moved onto `setPage` with cards, `dbtn` buttons and shared empty/loading/error cards:
**backup** (warning card, create/restore/export/import cards, file input behind a button), **service** (wide page: Status with `.drow` facts,
Control, confirm card, Log; colours from tokens; "{0} of {1} lines" translated), **connections / computer** (`renderSettings`: one card per
block, command-line note behind Details, error card with Try again; the "radio" part stays a flat list so the Radio page wrapper
`renderHostRadios` still works, re-checked on screen), **traffic** (wide, `.seg` tabs), **batch**, **sharepages**, **shareapp**, **mcgateway**,
**myqr** and **meshcore-setup** (`.card.mcc`; the Profile fold-out of the same code is unchanged). 35 new da.json keys; `i18n_check` clean.
Left: the chat-related security views (verify, invite, new private group, join) still use the old `.secure` wrapper; Profile's approved-devices
list and the MeshCore inner sections (public, channels, repeater admin) keep their raw layout; Android parity not checked.

## Batch 6 done (2026-12-20)

Leftovers of batch 4 in `maarse-client/index.html`. The chat security views (safety number, invitation, new private group, join via
invitation, group members) are built on `setPage` with cards and `dbtn` buttons; the shown content, the verification and the crypto/key
flows are unchanged, and a Back button stays at the bottom (these views live in the Chats tab, which has no header Back). `inviteRows`
and `groupPage` render cards and `.drow` rows. Profile's approved-devices list is one card (title, note, rows with a Remove button, pairing
code panel, Add a device). Profile's takeover and notice blocks (24 words, backup made, link requests) are cards instead of `.secure`.
MeshCore: the "start a conversation / sending settings" page, the node detail and the repeater login/wait/failed states use `setPage` and
cards; the repeater settings sections use the shared section title. No MeshCore request, refresh or cache code was touched. Inputs inside
page cards got a clearer border (they were nearly invisible on the dark card). Service, My QR code and Storage/web access were screenshotted
after the spacing fix and look right. `.secure` CSS stays because the flat radio part of `renderSettings` still uses it; no new strings
(`i18n_check` clean).

Left: the logged-in repeater admin (Status/Command Line/Settings tabs) keeps its MeshCore-app look on purpose; `appendMeshcoreAccess` with
`setup=false` is dead code and was left alone; the MeshCore node list (`mcnodes`) immediately redirects to Nearby so it is never seen;
Android parity of these views was not checked.

## Batch 5 done (2026-12-20)

Leftovers of batches 1-3, all in `maarse-client/index.html` (PC client):
- **Tool tabs** (journey, Are you OK?, sight, walk, aim, fox, spectrum, record on a radio, recordings, battery, neighbours): the content now sits in one
  `.card` (`.xp-body`) under the tab row, section titles are `h3.grp`, explanatory and empty lines are `.cardnote`, warnings are a scoped warn-soft line,
  `.sg` no longer has its own 640 px width. `sigText(..., "muted")` maps to `cardnote`.
- **Ping, crawl, DHT panels**: field rows are `.btnrow.xp-form` (number inputs 70 px), summary lines are `.cardnote`, the two hard-coded colours
  (`#d1453b`, `#b8860b`) and the SVG fills are theme variables (`--warn`, `--signal`, `--ok`).
- **Tools hub**: rows marked "Needs a radio" are now disabled and say "Needs a radio. Connect one under Radio." when no radio answers.
- **Radio page**: the second "LoRa radio" empty card on a host is gone. **Firmware**: the Advanced card is as wide as the page (the 640 px rule is removed);
  the firmware help text is split into separate paragraphs so every sentence translates. `valueRow` is removed. `editDialog` stays: it is still used
  by the profile, link-device, pages and games dialogs.
- **Me-card**: the name block has a chevron; `#btn-profile.active` colours the name with the accent.
- Danish: sight texts, ping help, firmware paragraph, the maarse-host connect text (split in two paragraphs) now translate.
- Narrow window: reasoned from CSS only (Chrome cannot go below ~1936 px): under 760 px the Spectrum "Now" grid is one column, the tool card has 12 px padding and
  form fields take a full row.

Not done / for batch 4 (not edited here): in the Radio page "Details", the service command-line note is built in `renderSettings` as one concatenated string
("Options on the command line (marked *) win over the ones here: --data ...") and shows in English in the Danish UI. The "MQTT, APRS and the internet link"
subtitle of the You menu row is English too. The Overview tip still says "for settings" for Ctrl , (it is "You" now). Android parity of the Radio, Firmware, Tools
and Back behaviour was not checked.
