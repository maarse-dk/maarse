# Server dashboard shell: rules and structure

> **Type:** design reference · **Status:** `working copy` (stage 1C of the [dashboard redesign](../maybe/dashboard-concept.md), 2026-12-22). Verified in headless Edge at 1400 and 360 px, light and dark, against a local server and a fake login backend. Not tried with the real login routes of packages 1A and 1B (they were being built in parallel), not on nj01.
> Source: `maarse-client/server.html` (the shell script is `<script id="ds-shell">`), Danish texts in `i18n/da.json`, test `tools/dashboard_shell_test.mjs`.

The frame around every page of the server dashboard: the left menu, the top bar, the shared building blocks, the login
page with the code and the two-factor (2FA) guide. It follows the [design direction](android-design-direction.md) and the
approved [mockup](../mockups/dashboard-concept/index.html). The pages inside it are the old ones, moved under their new
menu entry; stage 2 ports them one by one. The [MeshCore gateways page](meshcore-gateway-page.md) is the reference for
how a finished page looks.

## Rules

1. **Nine entries, same place.** The left menu has Overview, Network, Traffic, Radios and gateways, Mail and pages,
   Backbones, People and access, Settings, Log. The entry you are in shows its pages under it. On a phone (under 900 px)
   the same menu slides in from the left.
2. **Every old page stays reachable and unchanged.** Page keys (`#nodes`, `#meshcore`, ...), element ids, handlers and
   routes are kept. A page that moved shows under its new entry (table below).
3. **Two shared controls in the top bar:** the backbone picker and the time range. Pages read `range`; the picker sends
   the `ds-backbone` event.
4. **Shared parts have one home** (`DS`, below). A page that needs a row, hero, segments, guide, confirm dialog, chip or
   empty state uses the shared one and does not invent a second.
5. **Plain words first**, technical things under Advanced (person menu switch; today it shows Counters).
6. **Honest state.** A server that stops answering shows a banner and keeps the last values (never zeros). A backbone
   picker with one entry is a plain label, not a menu with one item.
7. **Destructive or irreversible actions** get the confirm dialog that names the thing and the consequence, with a red
   button. Recovery codes are shown once and the dialog cannot be closed before "I have saved the codes" is ticked.
8. **Reachable everywhere:** 48 px targets, keyboard (Escape closes drawer, popovers and dialogs), light and dark,
   360 px to wide screens, reduced motion. Dialogs are native `<dialog>`, bounded by the viewport (`max-height` in
   `dvh`), the body scrolls and the `.ds-foot` buttons stay pinned with the safe-area inset.
9. **All new styles are prefixed `ds-`**, so the old pages keep their own. All new texts are English with Danish in
   `i18n/da.json`. No external library: the QR code is drawn by the same small encoder as the web client.
10. The same product name everywhere: **Må:rse**.

## Old to new (what the menu points to)

| Entry | Pages under it (page key) |
|---|---|
| Overview | `overview`. Overview, Settings and Log were ported in package 2A: see [the notes](../maybe/dashboard-2a-notes.md) |
| Network | `nodes` Nodes and map, `routes` Routes and repeaters, `conns` Links and connections (segments Now, All links, Block list; the old key `links` and the address `#links` open it on All links), `backbone` Directory (DHT), `wardriving` Wardriving. Ported in package 2C: see [the notes](../maybe/dashboard-2c-notes.md) |
| Traffic | `live` Live, `trail` Trail (Danish "Spor"; see [trail.md](../reference/trail.md)), `journeys` Journeys, `delivery` Delivery, `dests` Destinations, `counters` Counters (Advanced) |
| Radios and gateways | `meshcore` MeshCore gateways, `radio` Må:rse radio, `firmware` Firmware |
| Mail and pages | `post` Post office, `pages` Pages |
| Backbones | `backbones` (this backbone and an honest empty state until stage 3) |
| People and access | `people` People, `access` Groups and access (the matrix), `tokens` API tokens, `audit` Audit log, `account` My account (package 1D, `<script id="ds-people">`) |
| Settings | `settings` (the admin password section stays here until People and access takes it) |
| Log | `log` |

## How it is built

| Piece | Where |
|---|---|
| Markup | `<header class="ds-top">`, `<nav id="nav" class="ds-side">`, the person and backbone popovers, `#ds-main` with `#ds-phead` (eyebrow, title, one line) and `#ds-offline` |
| Styles | `<style id="ds-style">` after the old styles; tokens `--ok-bg --red-bg --mc-bg --pop --top-h --side-w` for light and dark |
| Menu | `DS_MENU` (entries and their page keys), `PAGE_LABEL`, `PAGE_TAG`, `buildMenu()`, `shellSync()` (called by `show()`), `shellRefresh()` |
| Adding a page | `PAGES.key = "Label"`; push the key into the entry's `pages`; `PAGE_LABEL.key`; `shellRefresh()`. Optional `PAGE_HOOKS.key = { onShow }` |
| Time range | `DS_RANGES`, `setHistoryMinutes(n)` (7 d and 30 d appear when the history is longer), choice kept in `localStorage` |
| Backbone picker | `setBackbones([{id, name, state, word}], selected)`, `pickBackbone(id)`; one entry = label, more = list with "All backbones" ("2 of 4 connected"), each with its state in words; the choice is kept and read back at start, a gone one falls back to this server; event `ds-backbone` |
| Several backbones | `BBX` (`<script id="ds-backbones">`): `views()`, `info(id)`, `may(id, what)`, `stateWord`, `sentence`, `color(id)`, `dashed(id)`; `localOnly(pageElement, label)` for every page that shows this server only (with one other backbone picked it shows a note instead of the page, and `render()` does not draw it); `open(id, segment)` |
| Overview of several | `multi()` in `<script id="ds-ovs">`: all backbones (banner, alarms, cards, four graphs and, in `#ov-linkgraph`, the link graph) or one other one (hero, key numbers, the six graphs from the hub's rows). Test: `tools/dashboard_multi_overview_test.mjs` |
| Network of several | `NB` (`<script id="ds-netbb">`): Nodes and map and Links and connections. All backbones: one merged node list (by the first 8 address digits) and a link group per backbone. One other: its nodes (read on demand) and its links (`links` in `/api/connected/backbones`: radio, trunk, server and computer links with packets and last packet; names of known backbones from the link graph); no positions, Remove, Close, Block or block list. Links need `network` and `overview` view there. Test: `tools/dashboard_multi_network_test.mjs` |
| Link graph | `<script id="ds-graph">` and `<style id="ds-graph-style">`, prefix `lg-`: `GET /api/connected/graph` as a fixed SVG (ellipse; a tall one under 620 px of card width) and as a table (open by default under 620 px); a tap on a circle or a name in the table picks the backbone. Test: `tools/dashboard_linkgraph_test.mjs` |
| Traffic of several | `<script id="ds-traffic">`: Live, Journeys and Delivery show one other backbone or all. Live and Journeys ask `POST /api/connected/read` only while open and visible (Live also not while paused; every 3 s and 10 s). Another backbone's text is always escaped, its times are corrected by `clockSkewS`; a revoked, paused or too old one leaves no old list. Delivery uses the hub's numbers and `overview`; the dots per message stay local. Test: `tools/dashboard_multi_traffic_test.mjs` |
| Shared parts | `DS.row` (optional `attrs`: extra attributes like `data-j="..."`, makes the row a button), `DS.rows`, `DS.hero`, `DS.seg`, `DS.chip`, `DS.banner`, `DS.empty`, `DS.unreachable`, `DS.confirm()`, `DS.popover()`, `DS.guideDots`, `DS.tabs()`, `DS.put()` |
| Segments for a page | `DS.tabs(el, key, [[id, label], ...], onChange)` draws `DS.seg` into `el`, keeps the choice in `DS_SEL[key]` (also `DS.segSel`), moves it with the arrow keys and calls `onChange(id)`; the page shows the panel of `DS_SEL[key]` and hides the others. A page draws only the visible panel (graphs need a visible canvas) |
| Quiet redraw | `DS.put(el, html)` replaces the content only when it changed, so focus, typing and a keyboard-chosen segment survive the refresh of the data |
| Advanced | any element with class `ds-adv-only` is shown only while the person menu's Advanced view is on (`body[data-adv="1"]`). `DS.row({adv})` adds a second small line that is Advanced only; `DS.row({actions})` puts buttons on the right (under the text on a phone). `DS.confirm({fields: [{value}]})` can prefill a field |
| Dots line | `<span class="ds-dots"><span>a</span><span>b</span></span>` is a small line "a · b" whose parts are translated one by one |
| Api module | `AuthApi` (one place for the login and account routes; the assumed contract is in its comment) |
| Login | `showLogin()` / `renderLogin()` (name and password, then the code or a recovery code), `enterApp()` |
| 2FA guide | `startGuide()` / `renderGuide()` (5 steps), `showRecovery(codes)` (the recovery codes screen), `QR.svg()` |
| Mode | `MODE` is `"unknown"` until the server says how the login stands, then `"accounts"`. `probeSession()` asks again every 5 s while there is no answer; there is no single-password mode |

## Checks

```powershell
node tools\dashboard_shell_test.mjs http://127.0.0.1:<port of a running maarse-server> <admin password> [screenshot folder]
python tools\i18n_check.py
node tools\reach_lint_web.mjs
python tools\docs_check.py
```

The test reads `server.html` from disk (no rebuild) through two small proxies and needs a running `maarse-server` with a
fresh data folder. It logs in as the owner with password and TOTP code (setting up two-step login the first time) and
opens every page against that server; the login page and the 2FA guide run against a fake login backend in the test.

## Known limits

* The login and account routes of packages 1A and 1B are assumed (see `AuthApi`); adjust there when they differ.
* In accounts mode the server must serve this page also to a person who is not logged in (for example at `/login`); the
  page then shows the login view itself. Today `/login` is a separate server-made page.
* Old pages keep their old controls (32 px rows, small buttons) until stage 2 ports them.
* Backbones is a placeholder until stage 3.

## People and access (package 1D)

Source: `<script id="ds-people">` and `<style id="ds-people-style">` at the end of `server.html` (prefixes `pp-`, `mx-`,
`tk-`, `au-`); routes in [dashboard-access.md](../reference/dashboard-access.md); test `tools/dashboard_people_test.mjs`.

* **People** (`#people-root`): list and person page (two columns from 900 px, list then page with a Back button below).
  Groups per backbone (one select per backbone and one for "all backbones"), the plain-words summary "What can X do?", a
  dialog "What would X see?", two-step login with Reset, sessions with End, set a password, rename, disable, remove (red
  confirm). "Require two-step login for everyone" is the Owner's switch. Add a person is a dialog with a password maker.
* **Groups and access**: permission rows by group columns; a cell cycles none, view, change (only the levels a row has);
  dangerous rows carry a warning icon; the Owner column is locked; edits wait in the save bar ("N changes are not saved"
  with the list) until "Save with code". Under 900 px one group is shown at a time with three level buttons per row. The
  top card describes a chosen person live, also after the unsaved changes. Groups can be copied, renamed and deleted.
* **API tokens**: list (never the secret), make (scope, rows, backbone, expiry), shown once with a Copy button and a
  tick before the dialog closes, revoke with a red confirm.
* **Audit log**: search, person, action prefix and result filters, entries with before and after, "Check the chain".
* **My account** adds change password, turn 2FA off (only offered when no group needs it), own sessions with End.
* **Step-up**: every call goes through `PX` `api()`. A 403 with `step_up_required` (or `code_needed` from the account routes)
  opens the code dialog, sends `/api/account/reauth` and repeats the call once.
* The menu entries of this section follow the person's rights (`/api/access/me`): People, Groups, Tokens and Audit show
  only with at least view on their row; My account always.
