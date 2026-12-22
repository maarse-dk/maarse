# MeshCore gateways page: design and rules

> **Type:** design reference · **Status:** approved by the owner on 2026-12-21; on nj01 as a preview build.
> Verified with the local gateway lab (fake gateway, hybrid and plain-modem mode) at 1400, 390 and 360 px, light and dark. Not tried with a real plain radio modem.
> Source: `maarse-client/server.html` (`data-page="meshcore"`), Danish texts in `i18n/da.json`.

The page in the server dashboard where the administrator runs the MeshCore gateway radios. It follows
[the design direction](android-design-direction.md); this document says how those rules apply here. What the page can
do with a hybrid gateway is described in
[How to manage a hybrid gateway](../guides/hybrid-gateway-management.md).

## Rules

Keep these when the page changes.

1. **One home per function.** Do not add a second button or form for something that already has a place.
2. **Plain words first.** Terminal, all settings, live status, audit log, token and manual setup belong under
   **Advanced**.
3. **Never show an empty part.** The Firmware segment is always shown, for every gateway, because firmware belongs under
   MeshCore. A hybrid gateway gets the update panel. A plain modem gets a calm panel that explains itself (version and
   board only when the modem reports them, "Cannot be updated over the network", why, and a folded how-to with the
   release link) and has no update controls. A gateway that is not connected says "Not connected: version unknown".
   The management block under Advanced still appears only for a hybrid gateway.
4. **One status hero** per gateway: state, radio time against the 10 % limit, and battery, signal and noise when
   known. No value is shown twice in the hero.
5. **At most one banner**, in this order: firmware on test, settings on trial, restart needed.
6. **Honest state.** Say what is true now. Nothing says done before it is done.
7. **Setting up is a guide.** A new gateway and a new pairing use the same guide. A pairing code gives the gateway a new
   token, so making one needs **Gateway terminal** and a fresh 2FA code. The guide asks for the code itself; cancelled or
   refused, it says that no pairing code was made and offers to try again.
8. **Destructive actions** are red outlined buttons with a dialog that names the thing and the consequence.
9. **Everything that applies to all gateways is marked "All gateways"** and sits outside the selected gateway.
10. **Reachable everywhere:** 48 px targets, keyboard use, light and dark, 360 px to wide screens, reduced motion.
11. **Colours:** green is action, amber warning, red danger. Violet is reserved for MeshCore.
12. **Every new text is translated** in `i18n/da.json`.
13. **Styles stay scoped to `.mcx`**, so other dashboard pages do not change.

## Layout

From 1100 px: a left column and the selected gateway on the right. Narrower: one column.

| Order when narrow | Card | Content |
|---|---|---|
| 1 | **Gateways** (left) | one row per gateway (name, state, people, radio time); **Add gateway** |
| 2 | **Selected gateway** (right) | status hero, banner, segments |
| 3 | **People**, all gateways (left) | give access, a row per person with gateway choice and Remove, identity import |
| 4 | **Server connection**, all gateways (left) | what is true now; the form is folded |

| Segment | Content |
|---|---|
| **Overview** | radio worker, connected since, people, radio time in detail, rename, remove (not the first gateway) |
| **Radio** | preset (EU narrow or own numbers), power, save, restart, values in the radio now, radio health |
| **Firmware** | hybrid: running version, check or upload, install, progress, keep or go back. Plain modem: explanation and how to move to the hybrid firmware (no controls) |
| **Advanced** | settings, live status, terminal, audit log, pair again, token and manual setup |

## How it is built

The page is plain HTML, CSS and JavaScript in one file, compiled into `maarse-server` (`include_str!`). A change needs
a rebuild and restart of the server.

| Piece | Where |
|---|---|
| Markup | the `data-page="meshcore"` block; ids start with `mc-` (page) and `hy-` (hybrid management) |
| Styles | rules starting with `.mcx` |
| Drawing | `renderMeshcore()`; `mcHtml()` replaces a block only when it changed, so focus and input survive a refresh |
| Segments | `#mc-tabs` (`role="tablist"`, arrow keys), `mcShowTab()`, which sends the `mc-tab` event; Firmware loads on it |
| Hybrid switch | `mcSetHybrid()` picks the Firmware panel (`#hy-fw-details` hybrid, `#mc-p-fwplain` plain modem, drawn by `renderFwPlain()`) and shows or hides the management box |
| Dialogs | `#mc-add-dlg` (guide), `#mc-confirm` (`mcConfirm()`), `#mc-rename-dlg`; native `<dialog>` |

The data comes from the routes under `/api/meshcore/`; see the guide linked above.

## Checks

```powershell
powershell -ExecutionPolicy Bypass -File tools\run_local_gateway_lab.ps1 -FakeGateway -NoBrowser
# the lab signs in as "owner" with two-step login: give the test the setup key it prints (also in lab-totp.txt)
$env:MAARSE_TOTP_SECRET = "<setup key printed by the lab>"
node tools\gateway_ui_test.mjs http://127.0.0.1:8097 <admin password printed by the lab> [screenshot folder]
# plain modem: start the lab with -FakeArgs --plain, then set MAARSE_GW_PLAIN=1 for the test
python tools\i18n_check.py
node tools\reach_lint_web.mjs
python tools\docs_check.py
```

The test runs at 1400, 390 and 360 px. Use the dashboard address the lab prints: it takes the next free port when 8097
is busy.

## Known limits

* Install firmware, go back, restart, save the server connection and import of an identity still use the browser's
  own confirm box.
* A removal cannot be undone.
* Percentages are written with a decimal point also in Danish.
