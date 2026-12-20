// Takes a screenshot of every view of the web client against a running maarse-host, at two widths, and measures
// two things that tests do not see: elements that overflow sideways, and elements that move when the page refreshes.
//   node tools/design_shots.mjs <port> <out dir> <label: before|after> [view,view,...]
import { spawn } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
const [port, out, label, only] = process.argv.slice(2);
if (!port || !out || !label) { console.error("usage: design_shots.mjs <port> <out dir> <label> [views]"); process.exit(2); }
mkdirSync(out, { recursive: true });
const browser = ["C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe"].find(existsSync);
const views = (only ? only.split(",") : ["chat", "meshcore", "mcnodes", "meshcore-setup", "myqr", "profile", "backup", "overview", "radiohome", "radio", "connect", "bluetooth", "firmware", "tones", "notifs", "appearance", "help", "shareapp", "shortcuts", "wardriving", "batch", "mcgateway", "experimental", "toolshome", "emergency", "traffic", "network", "node", "announces", "alerts", "activity", "status", "sensors", "map", "pages", "pagesettings", "sharepages", "connections", "computer", "service", "diag"]);
const sleep = ms => new Promise(r => setTimeout(r, ms));
const prof = mkdtempSync(join(tmpdir(), "maarse-shots-"));
const b = spawn(browser, ["--headless=new", "--remote-debugging-port=9397", `--user-data-dir=${prof}`, "--no-first-run", "about:blank"], { stdio: "ignore" });
let targets;
for (let i = 0; i < 30 && !targets; i++) { await sleep(300); try { targets = await (await fetch("http://127.0.0.1:9397/json")).json(); } catch {} }
const ws = new WebSocket(targets.find(t => t.type === "page").webSocketDebuggerUrl);
await new Promise(r => ws.onopen = r);
let id = 0; const waiting = new Map(), errors = [];
ws.onmessage = e => { const m = JSON.parse(e.data); if (m.id && waiting.has(m.id)) { waiting.get(m.id)(m); waiting.delete(m.id); } if (m.method === "Runtime.exceptionThrown") errors.push(m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text); };
const cdp = (method, params = {}) => new Promise(r => { const i = ++id; waiting.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });
const ev = async x => (await cdp("Runtime.evaluate", { expression: x, awaitPromise: true, returnByValue: true })).result?.result?.value;
await cdp("Runtime.enable"); await cdp("Page.enable");
await cdp("Page.navigate", { url: `http://127.0.0.1:${port}/` });
for (let i = 0; i < 40; i++) { if (await ev("typeof transport !== 'undefined' && !!transport")) break; await sleep(250); }
await sleep(2500);
const SNAP = `(() => { const r = [], seen = {}; for (const e of document.querySelectorAll("main *, #pane-settings *, .pane *")) { const b = e.getBoundingClientRect(); if (b.width < 4 || b.height < 4 || e.offsetParent === null || !(e.textContent || "").trim() || e instanceof SVGElement) continue; if (e.children.length > 3) continue; const k = e.tagName + "." + (e.className||"").toString().slice(0,30) + ":" + (e.textContent||"").trim().slice(0,20); seen[k] = (seen[k]||0) + 1; r.push([k + "#" + seen[k], Math.round(b.top + scrollY), Math.round(b.left), Math.round(b.height)]); if (r.length >= 250) break; } return r; })()`;
const OVER = `(() => { const bad = []; for (const e of document.querySelectorAll("*")) { if (e.offsetParent === null) continue; const b = e.getBoundingClientRect(); if (b.width && b.right > innerWidth + 2 && getComputedStyle(e).position !== "fixed") bad.push(e.tagName + "." + (e.className||"").toString().slice(0,30)); } return bad.slice(0, 5); })()`;
const report = [];
for (const w of [1400, 1000]) {
  await cdp("Emulation.setDeviceMetricsOverride", { width: w, height: 900, deviceScaleFactor: 1, mobile: false });
  for (const v of views) {
    await ev(`setView(${JSON.stringify(v)})`); await sleep(1300);
    const shot = await cdp("Page.captureScreenshot", { format: "png" });
    writeFileSync(join(out, `${v}-${w}-${label}.png`), Buffer.from(shot.result.data, "base64"));
    const over = await ev(OVER);
    const before = await ev(SNAP);
    if (w === 1400) await ev(`window.__mut = 0; window.__mo?.disconnect(); window.__mo = new MutationObserver(l => { for (const m of l) window.__mut += m.addedNodes.length; }); window.__mo.observe(document.body, { childList: true, subtree: true }); 1`);
    await sleep(w === 1400 ? 16000 : 100);
    const after = await ev(SNAP);
    let moved = 0;
    if (w === 1400 && before && after) { const m = new Map(after.map(x => [x[0], x])); for (const x of before) { const y = m.get(x[0]); if (y && (Math.abs(y[1] - x[1]) > 1 || Math.abs(y[3] - x[3]) > 1)) { moved++; (globalThis.mv ??= {})[v] = (globalThis.mv[v] || []).concat([x[0] + " " + x[1] + "->" + y[1] + " h" + x[3] + "->" + y[3]]).slice(0, 6); } } }
    const rebuilt = w === 1400 ? await ev("window.__mut") : null;
    report.push({ view: v, w, rebuilt, state: await ev("state.view"), overflow: over, moved: w === 1400 ? moved : null, n: before?.length });
  }
}
writeFileSync(join(out, `report-${label}.json`), JSON.stringify({ report, errors }, null, 1));
console.log(JSON.stringify(report.filter(r => r.overflow?.length || r.moved > 0 || r.rebuilt > 30 || r.state !== r.view).map(r => [r.view, r.w, r.state !== r.view ? "->" + r.state : "", r.overflow?.join(","), r.moved, "rebuilt", r.rebuilt])));
console.log("errors:", errors.length); if (process.env.SHOWMOVED) console.log(JSON.stringify(globalThis.mv, null, 1));
b.kill();
