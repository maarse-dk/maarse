# Every button reachable on every screen size, then a Z Fold 8 mockup

Status: plan written 2026-12-21. Owner request: on a Samsung S25 the bottom button of the Tilewords board cannot be reached. Make sure this is not a problem on any other screen, and make every screen fit any phone: a smaller phone, an S26 Ultra, large font, foldables. After that, a working mockup for a Samsung Z Fold 8, folded and unfolded.

## Rule (added to the design rules)

**Reachability rule.** Every control on every screen can be reached and operated at any window size, font size and system-bar setup. A screen either fits, or it scrolls. A primary action that must stay visible sits in a bottom bar that is placed above the system navigation bar and above the keyboard. Nothing important is ever hidden under a system bar, a camera cut-out, a fold or the keyboard. This holds on the Android app and the PC web client.

## Test matrix (all on the dev phone with `adb shell wm size` / `wm density` / `settings put system font_scale`, then restored)

| Case | Window (dp) | Font scale | Why |
|---|---|---|---|
| Small phone | 320 x 568 | 1.0 | oldest/smallest realistic phone |
| Compact phone | 360 x 640 | 1.3 | common small phone with large font |
| S25-like | 360 x 780 | 1.0 and 1.15 | the owner's phone; bug seen here |
| Tall phone (S26 Ultra class) | 412 x 915 | 1.0 and 2.0 | very tall and very large font |
| Landscape phone | 780 x 360 | 1.0 | short window, keyboard covers most of it |
| Split screen / small window | 360 x 400 | 1.0 | multi-window |
| Fold cover screen | about 360 x 840 | 1.0 | narrow and tall |
| Fold unfolded | about 700 x 780 | 1.0 | near square, two panes |
| Navigation | gesture bar and 3-button bar | | bottom inset differs |
| Keyboard open | on every screen with a text field | | IME inset |

PC web client: headless Edge at 360x640, 390x844, 412x915, 1000x500, 1400x900, plus browser zoom 200 percent.

## Phase 1: find every unreachable control (audit)

1. Read how insets and sizes are handled today: `MainActivity.kt` (edge to edge), `Shell.kt` (bottom bar, `isWide`, `isShort`), `Design.kt` (Sheet, Dialog, FullGuide, GuideScaffold), `GamesUi.kt` (the board screen decides scroll on screen height only: `screenHeightDp >= 500`).
2. Find the cause of the Tilewords bug and list every other screen built the same way: a column of fixed height content with a button at the bottom that is not inside a scroll container, and any bottom bar that ignores the navigation bar or keyboard.
3. Build `tools/reach_check.py`: for a screen, dump the view tree with `uiautomator dump`, list every clickable node, and report nodes that are outside the visible window, under the status or navigation bar, or not reachable by scrolling (scroll to the end and look again). Run it on every screen in the matrix.
4. Output: `docs/design/review-responsive-audit.md`: one row per screen and per case: fits / scrolls / **unreachable**.

## Phase 2: fix it once, in the shared pieces

1. One shared scaffold for full screens, sheets, dialogs and guides: content scrolls, a bottom action bar sits above `navigationBars` and `ime` insets, system bars and display cut-outs are respected, and a tall window does not stretch controls.
2. Replace the per screen height checks (`screenHeightDp >= 500`) with the shared behaviour: if the content does not fit, it scrolls.
3. Boards and other fixed-aspect content (chess, four in a row, Tilewords, map) scale to the space left, and the buttons under them stay reachable.
4. Large font: no clipped text, buttons grow, rows wrap.
5. The same on the PC web client: dialogs scroll with their footer buttons pinned and reachable at small heights and 200 percent zoom.

## Phase 3: prove it

1. Re-run `reach_check.py` on every screen and case: zero **unreachable**.
2. Screens captured on the phone (Haiku), judged (Opus), faults fixed (Sonnet) until clean. Browser sizes the same way.
3. Add the matrix and the rule to `docs/design/android-design-direction.md`, and a unit/UI test for the shared scaffold so it cannot regress.
4. No commit or push before the owner says so.

## Phase 4: Z Fold 8 mockup (after phases 1 to 3 pass)

Working, interactive mockup in `docs/mockups/z-fold-8/index.html` (one file, no server):
- A device frame for the Z Fold 8 with a **fold button**: folded (cover screen, narrow and tall, normal phone layout with the bottom bar) and unfolded (large inner screen, near square).
- Unfolded layouts use the space: navigation rail instead of the bottom bar; Chats as list plus conversation side by side; Map with a side panel for the selected point; Explore/Pages as list plus page; You as settings list plus detail; games with the board and the chat next to each other; sensors with the chart and the history next to each other.
- Half-open posture (book and tabletop): content on one side of the fold, controls on the other, nothing across the hinge.
- Rotation toggle, light and dark, font size slider, and a fake keyboard to show the layout reacting.
- Uses the app's real design tokens and Danish texts. Sizes are parameters at the top of the file, because the Z Fold 8 data sheet is not known here: it starts from Z Fold 7 class values (cover about 360 x 840 dp, inner about 700 x 780 dp) and the owner can change them.
- Written down as the target for the real app (window size classes and a list/detail layout, `WindowInfoTracker` for the fold) in `docs/design/foldable-plan.md`; building it into the app is a later step the owner decides.

## Work split (agent rules: at most 2 agents, Sonnet medium for code, Haiku for capture, Opus for judging, notes in files)

| Step | Who |
|---|---|
| Audit script and audit report | Sonnet |
| Shared scaffold and fixes, Android | Sonnet |
| Shared fixes, PC web client | Sonnet |
| Capture on the matrix (phone, Edge) | Haiku |
| Judge captures | Opus |
| Mockup | Sonnet (build), Opus (judge the screenshots) |

## Cause found for the Tilewords bug (2026-12-21)

`GamesUi.kt` (game screen, about line 1432): only four in a row, rock paper scissors and very short windows (`screenHeightDp < 500`) get a scrolling column. Tilewords, chess and backgammon sit in `Modifier.fillMaxHeight()` with no scrolling, so when the board plus the tile rack and the buttons under it are taller than the space left (large font, a narrow board that is taller than wide, a bar above), the lower buttons are cut off and cannot be reached. Fix: every game body gets `heightIn(min = maxHeight).verticalScroll(...)` (it fills the height when it fits and scrolls when it does not), and the bottom buttons of each board are inside that scroll. The same pattern must be searched for in every other full screen (grep `fillMaxHeight()` with no `verticalScroll`).
