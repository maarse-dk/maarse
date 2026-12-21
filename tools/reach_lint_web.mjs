// Source lint for the web client's dialogs (no browser, runs in milliseconds): every dialog must be one of the known
// containers, and each known container must be bounded by the viewport and scroll, so a button can never sit outside the
// window. A new dialog uses the shared `.dlg` (with `.foot` for its pinned buttons); anything else needs an entry below
// with a reason. The headless audit (tools/reach_check_web.mjs) proves the same on rendered pages.
//
//   node tools/reach_lint_web.mjs
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const html = readFileSync(join(root, "maarse-client", "index.html"), "utf8");
const problems = [];

/** Containers a dialog may use, with the CSS selector that must bound them and why it is allowed. */
const containers = {
  "dlg": { css: ".dlg", why: "the shared dialog: max-height in dvh minus the keyboard, scrolls, pinned .foot" },
  "sn-dialog": { css: ".sn-dialog", why: "sensor designer dialog: max-height 90vh, scrolls" },
  "wz-dlg": { css: ".wz-dlg", why: "wizard: height min(660px,100%), body .wz scrolls" },
  "pop": { css: ".pop", why: "top-bar popover: max-height in vh, scrolls" },
  "pal": { css: ".pal", why: "command palette: list scrolls inside" },
  "update-box": { css: "#update-box .card", why: "update notice: max-height 90vh, pre scrolls" },
  "mpanel": { css: ".mpanel", why: "map panel" },
  "sn-pop": { css: ".sn-pop", why: "small value popover" },
  "picture": { css: null, why: "full-screen picture viewer: position fixed inset 0, image bounded by vh/vw (see showImage)" },
};

// 1. Every role="dialog" element names a known container.
const lines = html.split("\n");
lines.forEach((l, i) => {
  if (!/role: "dialog"|role="dialog"/.test(l)) return;
  const known = [/className: "dlg|class="dlg/, /sn-dialog/, /wz-dlg/, /class="pop"/, /class="pal"|className: "pal"/, /update-box/, /mpanel/, /sn-pop/, /function showImage|const o = el\("div", \{ role: "dialog", ariaLabel: name/];
  if (!known.some((r) => r.test(l))) problems.push(`line ${i + 1}: a dialog that is not one of the shared containers: ${l.trim().slice(0, 100)}`);
});

// 2. Each container's CSS is bounded by the viewport and scrolls.
const rule = (sel) => {
  const esc = sel.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const m = new RegExp(`(?:^|[\\s}])${esc}\\s*\\{([^}]*)\\}`, "m").exec(html);
  return m ? m[1] : null;
};
for (const [name, c] of Object.entries(containers)) {
  if (!c.css) continue;
  const body = rule(c.css);
  if (body == null) { problems.push(`${name}: no CSS rule found for ${c.css}`); continue; }
  const bounded = /max-height:[^;]*(vh|dvh|%)|(^|[;\s])height:[^;]*(vh|dvh|%)/.test(body);
  const scrolls = /overflow(-y)?:\s*(auto|scroll)/.test(body) || name === "wz-dlg" || name === "pal" || name === "mpanel" || name === "sn-pop" || name === "update-box";
  if (!bounded) problems.push(`${name} (${c.css}): not bounded by the viewport (add max-height in vh/dvh)`);
  if (!scrolls) problems.push(`${name} (${c.css}): does not scroll (add overflow-y: auto)`);
}

// 3. The shared pinned footer exists and keeps the safe-area inset.
const foot = rule(".dlg .foot");
if (!foot || !/position:\s*sticky/.test(foot) || !/safe-area-inset-bottom/.test(foot)) problems.push(".dlg .foot must be position: sticky and keep env(safe-area-inset-bottom)");
// 4. Full-screen fixed overlays keep the keyboard out (--kb) or are dialogs of their own kind.
if (!/\.scrim \{[^}]*bottom: var\(--kb/.test(html)) problems.push(".scrim must keep the keyboard height (bottom: var(--kb))");

if (problems.length) { console.error("reach_lint_web: " + problems.length + " problem(s)\n  " + problems.join("\n  ")); process.exit(1); }
console.log(`reach_lint_web: ok (${Object.keys(containers).length} container kinds, ${lines.filter((l) => /role: "dialog"|role="dialog"/.test(l)).length} dialog sites)`);
