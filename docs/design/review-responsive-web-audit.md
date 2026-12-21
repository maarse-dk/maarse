# Responsive audit: PC web client (2026-12-21)

Rule: every control is reachable at any window size and zoom (see `responsive-plan.md`, rule 21 in `android-design-direction.md`).
Tool: `node tools/reach_check_web.mjs <maarse-host> [--out file.json] [--only text] [--size WxH[@zoom]]`. It starts two hosts (ports 8094/8095), headless Edge/Chrome, and for each page and dialog reports every interactive element that is outside the viewport after scrolling, clipped by overflow hidden, or covered by another element (`elementFromPoint`). Content of closed `<details>` is not counted.

Sizes: 360x640, 390x844, 412x915, 700x780, 1000x500, 1400x900, 1400x900 at browser zoom 200 percent (a 700x450 page), 700x780 at zoom 200 percent (a 350x390 page).
Pages and dialogs: the four tabs, an open chat and its More menu, new chat, command palette, the map (card, record button in three states), every You page and sub page (about 65), sensors and the sensor designer, the pages editor and "get started", the five games (Four in a row, Rock paper scissors, Chess, Backgammon, Tilewords) and the game list, the radio wizard, the first-start steps, the three guides (Are you OK?, wardriving, share pages), and the shared dialogs (edit, question, text, long content).

## Counts

| | Checks | Checks with a problem | Unreachable controls |
|---|---|---|---|
| Before | 896 | 39 | 59 |
| After | 944 (adds 48 dialog checks) | 0 | 0 |

## What was found and fixed

| Finding | Where | Fix |
|---|---|---|
| Zoom buttons, the selected-device card and the record pill covered each other (3 absolute boxes at the bottom of the map) | Map, all widths up to 1100 px | One `.mstack` column at the bottom left (card, record pill, legend); desktop layout unchanged (`display: contents`); legend hidden in short windows; card scrolls |
| Chess "Close" button under the board | Game dialog 600 to 760 px and zoom | The game body no longer shrinks below its content (`flex: 1 0 auto`), so the dialog scrolls |
| Wardriving map, layer select and legend overlap in small windows | Wardriving page 350x390 | Map row at least 340 px, page scrolls |
| Dialog footers scrolled away with long content | all `.dlg` dialogs | Footer is `position: sticky` at the bottom of the dialog |
| Dialogs used `vh` and ignored the keyboard and safe areas | all dialogs | `dvh`, `--kb` (set from `visualViewport` while the keyboard is open, not while pinch-zoomed), `env(safe-area-inset-*)`, `viewport-fit=cover` |

Not changed: the window size classes (compact below 600, medium 600 to 840, expanded above) already exist in the client as the one-pane / rail plus list / rail plus list plus detail layouts (media queries at 599.98, 600 to 1100 and 1100 px, `body[data-tab]` grids); the existing layouts were kept.

## Limits

The on-screen keyboard and large system text cannot be emulated in headless Edge: `--kb` and `dvh` are checked by reading the code, not by a test. The last fix (map card in a 350x390 page) was re-run on the map pages at 700x780 zoom 200, 1000x500 and 1400x900 zoom 200 only; the full run before it had 3 findings, all that one.
