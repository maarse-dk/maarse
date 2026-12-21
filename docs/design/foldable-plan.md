# Foldable plan: Må:rse on a Samsung Galaxy Z Fold 8

Status: plan and mockup, 2026-12-21. Nothing here is built into the app yet; building it is a later step the owner decides.

Mockup: [docs/mockups/z-fold-8/index.html](../mockups/z-fold-8/index.html), one self-contained file (open it in a browser). It shows the target: folded cover screen, unfolded inner screen, half-open book and tabletop, rotation, light and dark, font size, keyboard, and gesture or 3-button navigation. The device sizes are constants at the top of the file, because the Z Fold 8 data sheet is not known here: they start from Z Fold 7 class values (cover about 360 x 840 dp, inner about 700 x 780 dp, hinge 14 dp) and can be changed live in the mockup panel.

## Layout rule (the same on Android and in the PC web client)

| Window width | Class | Layout |
|---|---|---|
| under 600 dp | compact | one pane, bottom bar with Chats / Kort / Udforsk / Dig, detail screens replace the list and have a back arrow |
| 600 to 840 dp | medium | navigation rail on the left, list and detail side by side (list about 260 dp) |
| over 840 dp | expanded | rail, wider list (about 330 dp), detail |

The rule uses the window size, not the device type. Split screen, a small floating window, and a landscape phone follow the same rule. Reachability rule from [responsive-plan.md](responsive-plan.md) holds in every class: content scrolls, pinned bars sit above the navigation bar and the keyboard.

Unfolded layouts in the mockup:
- Chats: list and open conversation (bubbles, game card, quick replies). The Tilewords board scales to the space left, its buttons stay pinned under it.
- Kort: map with the floating Optag pill on the map (accent "Optag", red "Stop optagelse", amber "Forbind radio"), and a side panel for the selected repeater or person.
- Udforsk: page list and page preview.
- Dig: settings list and detail (Radio, Sensorer with chart and history next to each other, Wardriving, Udseende).

Half-open postures (nothing across the hinge):
- Book (hinge vertical, portrait): list or map on the left half, conversation or panel on the right half; the keyboard opens in the half that has the text field only.
- Tabletop (hinge horizontal, landscape): content in the top half; controls (quick replies, composer, keyboard, list, bottom bar) in the bottom half. On Kort the map is on top and the point panel below.

Short windows (under about 520 dp high) with the keyboard open show only the conversation above the keyboard, and quick replies are hidden to keep the message list visible.

## How to build it in the real app

1. **Window size class.** Add `androidx.compose.material3.adaptive` (or `material3-window-size-class`) and compute `currentWindowAdaptiveInfo().windowSizeClass` in `Shell.kt`. Replace the current `isWide` / `isShort` checks with the three classes above. Keep one function `layoutFor(windowSizeClass, foldingFeature)` that returns `SinglePane`, `RailTwoPane` or `RailTwoPaneOnHinge`, so the rule lives in one place.
2. **Adaptive list and detail.** Use `ListDetailPaneScaffold` (or a small own two-pane composable) for Chats, Udforsk and Dig, and a map plus supporting pane for Kort. Pane widths: list 260 to 330 dp, side panel 290 dp. Compact keeps today's behaviour (open item replaces the list).
3. **Navigation.** `NavigationSuiteScaffold` or the existing bar in `Shell.kt` plus a rail composable, chosen by the size class. The Optag pill stays a child of the map composable in all classes.
4. **Hinge and posture.** Add `androidx.window:window` and collect `WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity)`. A `FoldingFeature` with `state == HALF_OPENED` and `orientation == VERTICAL` is book, `HORIZONTAL` is tabletop. Use `occlusionType == FULL` or the bounds to reserve the hinge width. Put the two panes on either side of `foldingFeature.bounds`, never a control across it. When the fold is `FLAT`, ignore the hinge.
5. **Manifest and activity.** `resizeableActivity` and the needed `configChanges` (screenSize, smallestScreenSize, screenLayout, orientation, keyboardHidden) are already in the manifest, so folding does not recreate the activity. Verify that, and keep the foreground service and the radio link unaffected by a fold or unfold.
6. **State across fold and unfold.** Selected conversation, selected page, selected setting, map camera, selected point, open game, draft text and scroll positions live in a `ViewModel` or `rememberSaveable` state, not in composition-local state of one layout. Compact after unfold-then-fold must show the open detail screen of the item that was selected on the inner screen. Wide mode shows a default selection (first item) only when none is chosen.
7. **Insets and keyboard.** One shared scaffold (phase 2 of responsive-plan) puts bottom bars above `navigationBars` and `ime`. In book posture the keyboard is the pane's own inset, not the whole window's: test with the real IME.
8. **Text size.** Rail width and list pane width grow a little with the font scale (the mockup does this); labels never clip; lists ellipsize, detail text wraps.
9. **Android Auto and calls** are not affected; messaging stays in every layout.
10. **PC web client (maarse-client).** Same breakpoints in CSS: `max-width: 599px` compact, `600px to 840px` medium, above 840px expanded. Below 600 px one pane with a bottom bar; above, a rail, list and detail. Use `@media (horizontal-viewport-segments: 2)` and `env(viewport-segment-*)` for dual-screen browsers where available; otherwise no hinge logic is needed on the PC. A narrowed browser window must behave like the phone.

## Task list

| # | Task | Where | Check |
|---|---|---|---|
| 1 | Size class helper and `layoutFor` | Shell.kt | unit test of the thresholds 599, 600, 840, 841 |
| 2 | Rail and two-pane for Chats | Chats.kt, Shell.kt | emulator unfolded: list and conversation side by side |
| 3 | Two-pane for Udforsk and Dig, supporting pane for Kort | PagesScreen.kt, Me.kt, Map.kt | each tab on medium and expanded |
| 4 | Games and sensors use the extra width (board next to chat, chart next to history) | GamesUi.kt, SensorsUi.kt | Tilewords buttons reachable in every class |
| 5 | FoldingFeature observer, book and tabletop layouts | Shell.kt | foldable emulator posture control |
| 6 | State kept across fold and unfold | ViewModels | fold, unfold, fold: same open item and draft |
| 7 | Keyboard and 3-button bar insets per pane | shared scaffold | `reach_check.py` on all classes |
| 8 | Large font checks | all | font scale 1.0 to 2.0 |
| 9 | PC web client breakpoints | maarse-client/index.html | Edge at 360, 700, 900 and 1400 px |
| 10 | Real device test on a Z Fold 7 or 8 | device | fold, unfold, half-open, split screen |

## Risks

- The Z Fold 8 data sheet (dp sizes, hinge, aspect ratio) is not known; the mockup values are Z Fold 7 class guesses. Layout must not depend on exact numbers: use the size classes and the reported `FoldingFeature` bounds.
- The emulator or the real device may report a hinge occlusion that differs from the mockup's simple gap.
- The book layout puts the keyboard in one half, which depends on Samsung's IME and one-handed modes; may need a fallback to full-window keyboard.
- Two panes double the screens that are alive at once: map and charts must not redraw twice or leak when the layout changes.
- The Optag pill must stay on the map in every class; it must not hide behind the side panel or the bottom bar.
- Android and the PC web client must stay level: a layout change on one side needs the same change on the other in the same piece of work (CLAUDE.md).
- A mockup is not a measurement: the real app must be re-checked with `tools/reach_check.py` and screenshots on a real fold.

## Mockup status (2026-12-21, second pass)

The mockup [docs/mockups/z-fold-8/index.html](../mockups/z-fold-8/index.html) now follows these decisions, and the real app must do the same (details in [review-fold-mockup.md](review-fold-mockup.md)):

- Medium window flat: the list/detail split falls on the crease (list width = half of the window minus the rail). Above 840 dp the chats screen has three panes (list, conversation, info) and the crease is not drawn.
- An open game on a wide window hides the list and shows the Tilewords board (square, 13 x 13, scaled to the free space) next to the conversation with its composer. In book posture the board is one half and the chat the other; in tabletop the board is on top and rack, buttons and chat below.
- Keyboard: in tabletop the keyboard takes what is left of the bottom half after the composer; quick replies are hidden while it is open if less than about 230 dp is left for messages.
- The conversation stays anchored at the newest message after rotate, posture and fold changes (re-applied while the frame resizes). The real app needs the same: keep the scroll position at the end across a configuration change.
- The Optag pill floats on the map, wraps instead of clipping at large font sizes, and sits in a bottom stack together with the point sheet so the two never overlap.
- Touch targets are at least 48 dp everywhere except the keyboard keys, the board squares and, on the narrowest cover, the rack tiles (about 40 dp).
- While the phone is the node, the Radio page shows no role switch; it says the radio is the phone's modem.
