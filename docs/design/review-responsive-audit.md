# Responsive audit: can every control be reached?

Status: 2026-12-21, Android only (the PC web client is a later step). Rule: [rule 21 in android-design-direction.md](android-design-direction.md#the-21-design-rules). Plan: [responsive-plan.md](responsive-plan.md).

Method: `tools/reach_check.py drive` on the dev phone (`wm size`, `wm density`, `font_scale`, always restored to reset and 1.1). For every screen in `tools/reach_screens.json` it sweeps the page from the top to the end with swipes and reports **fits** (no scrolling needed, all controls inside the window), **scrolls** (everything reachable by scrolling) or **unreachable** (a control never gets fully inside the window, or an expected label never shows). `tools/reach_report.py` builds the table from two result files. The check reads the accessibility tree, so it cannot see a control that is drawn over by another (found by screenshot instead, see the game below).

## Cause of the Tilewords bug

`GameDialog` in `GamesUi.kt` let only four in a row, rock paper scissors and windows lower than 500 dp scroll. Tilewords, chess and backgammon sat in a fixed-height column with a pinned bar under it, so the buttons under the board ("Send again", the note, the rack buttons) were covered or cut off when the board, the rack and the bar did not fit (large font, tall board, short window).

## Results (dev phone, Tilewords game, Danish UI)

| Case | Before | After |
|---|---|---|
| Small 320 x 568, 1.0 | unreachable ("Send again" and its note) | scrolls |
| Compact 360 x 640, 1.3 | not measured before | scrolls |
| S25-like 360 x 780, 1.0 and 1.15 | not measured before (owner's phone: bottom buttons unreachable) | fits |
| Tall 412 x 915, 1.0 | not measured before | fits |
| Tall 412 x 915, 2.0 | fits (tool blind to overdraw) | scrolls |
| Landscape 780 x 360 | unreachable (board tiny and cut, "Send again" gone) | scrolls |
| Split 360 x 400 | not measured before | scrolls |

Chat with the keyboard open (message field reachable):

| Case | Before | After |
|---|---|---|
| Landscape 780 x 360 | **unreachable**: the title bar and game strip filled the space above the keyboard, the message field was pushed out | fits (title bar and game strip give way while the keyboard is open in a low window) |
| Split 360 x 400 | not measured before | **unreachable**: the phone's own keyboard is about 800 of 1050 px tall, only a strip is left; the field is visible but its side buttons are clipped. Cannot be solved by layout; Android would normally use a full-screen keyboard |
| All other cases | scrolls | scrolls |

All other screens (chats, map, explore, You, Radio, Radio tones, firmware, connection, Bluetooth, set-up guide, sensors, add a sensor, network pages, tools, notifications, appearance, contact card, new chat, camera): **fits** or **scrolls** in small, tall 2.0 and landscape, before and after; no screen other than the ones above was unreachable.

Counts (unique screen x case checks, merged runs): before 105 checks, 3 unreachable (small game, landscape game, landscape keyboard); after 115+ checks, 1 unreachable (split keyboard, a keyboard limit). About 22 checks per run were **not run** because the driver could not navigate to the screen (landscape You list rows, a renamed sensor, MeshCore not enabled on the phone), they are not counted as fits.

## What was changed

- `ui/Design.kt`: `Modifier.reachableBody`, `Modifier.aboveSystemBars`, `ReachScaffold`; `Sheet` content above navigation bar and keyboard; confirm dialog text scrolls.
- `GamesUi.kt` `GameDialog`: moved to `ReachScaffold`, every board scrolls when it does not fit, the board gets the space that is left.
- `AppDialog.kt`: dialog text takes what the buttons leave (weight without fill) and scrolls, so buttons stay on screen.
- `Guide.kt` `GuideScaffold`: safe-drawing insets (bars, cut-out, keyboard); in a window lower than 520 dp the buttons move into the scrolling body.
- `CallScreen.kt`, `Me.kt` (start splash), `MeshCore.kt` (login states), `PagesScreen.kt` (not-here page): scrolling bodies.
- `Chats.kt`: low window with the keyboard open hides the title bar and game strip.
- Guard: `ReachabilityRulesTest` (source checks for the known causes).

## Not covered

Fold cover and unfolded cases, the three-button against gesture bar comparison and real two-pane unfolded layouts are not measured here (the dev phone is one device; the fold is the later mockup). Games other than Tilewords have no game open on the phone: they use the same scaffold and are covered by the source test only.
