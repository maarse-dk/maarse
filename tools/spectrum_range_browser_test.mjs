// The spectrum scan's frequency range in the web client, in a real browser (headless Edge/Chrome) with a mock radio
// that reports its limits and answers sweeps. No radio, no host, no network.
//
//   node tools/spectrum_range_browser_test.mjs [folder for screenshots]
//
// Checks: the slider, presets and number fields, what is sent to the radio, the sweep times (the same numbers as
// maarse-core/src/spectrum.rs), 360 px width, 48 px targets and the Danish texts. Requires Node 22+.
import { spawn } from "node:child_process";
import { existsSync, mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import http from "node:http";
import { tmpdir } from "node:os";
import { join, extname } from "node:path";
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("../maarse-client/", import.meta.url));
const shots = process.argv[2];
if (shots) mkdirSync(shots, { recursive: true });
const browsers = [process.env.BROWSER, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome", "/usr/bin/microsoft-edge"].filter(Boolean);
const browser = browsers.find((b) => existsSync(b));
if (!browser) { console.log("SKIPPED: no Edge/Chrome/Chromium found (set BROWSER=<path>)"); process.exit(0); }
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let failed = 0;
const check = (c, m) => { console.log((c ? "  OK  " : "  FAIL ") + m); if (!c) failed++; };

const types = { ".html": "text/html", ".js": "text/javascript", ".json": "application/json", ".svg": "image/svg+xml", ".png": "image/png", ".css": "text/css" };
const da = readFileSync(join(root, "..", "i18n", "da.json"), "utf8");
const srv = http.createServer((q, r) => {
  const p = q.url.split("?")[0] === "/" ? "/index.html" : q.url.split("?")[0];
  const f = join(root, p.replace(/\.\./g, ""));
  if (p === "/i18n/index.json") { r.setHeader("content-type", "application/json"); r.end(JSON.stringify([{ code: "da", name: "Dansk" }])); return; }
  if (p === "/i18n/da.json") { r.setHeader("content-type", "application/json"); r.end(da); return; }
  if (!existsSync(f) || p.startsWith("/i18n/")) { r.statusCode = 404; r.end(); return; }
  r.setHeader("content-type", types[extname(f)] || "application/octet-stream"); r.end(readFileSync(f));
}).listen(0, "127.0.0.1");
await sleep(200);
const port = srv.address().port, dbg = 9700 + Math.floor(Math.random() * 200);
const tmp = mkdtempSync(join(tmpdir(), "maarse-spectrum-"));
const b = spawn(browser, ["--headless=new", `--remote-debugging-port=${dbg}`, `--user-data-dir=${tmp}`, "--no-first-run",
  "--use-angle=swiftshader", "--enable-unsafe-swiftshader", "--autoplay-policy=no-user-gesture-required", "about:blank"], { stdio: "ignore" });
const cleanup = async () => { try { b.kill(); } catch {} srv.close(); await sleep(1000); try { rmSync(tmp, { recursive: true, force: true }); } catch {} };

const MOCK = `
window.M = { sent: [] };
window.MockT = class { constructor() { this.name = "Mock USB"; }
  async send(f) {
    const k = f[2], d = [...f.slice(3)];
    M.sent.push([k, d]);
    if (k === 0x54) setTimeout(() => onEvent({ type: "spectrumInfo", minKhz: 150000, maxKhz: 960000, designLoKhz: 863000, designHiKhz: 928000 }), 50);
    if (k === 0x3d && d[7]) setTimeout(() => onEvent({ type: "sweep", seq: 0, startKhz: rd32(d, 0), stepKhz: d[4] | d[5] << 8, rssi: Array.from({ length: 64 }, (_, i) => i === 20 ? 140 : 220) }), 100);
  } };
state.me = "aa".repeat(16);
store.set("first-start-done", true); store.set("map-online", false);
transport = new MockT(); setConnected(true, "Mock USB"); state.nameKnown = true; state.myName = "Test"; state.codeAsked = true;
onEvent({ type: "stats", items: [[1, 1], [46, 9]] });
"ok"`;
// The last sweep command as [startKhz, stepKhz, count, sweeps].
const LAST = `(() => { const s = M.sent.filter(x => x[0] === 0x3d).pop(); if (!s) return null; const d = s[1]; return [rd32(d, 0), d[4] | d[5] << 8, d[6], d[7]].join(); })()`;
try {
  let targets;
  for (let i = 0; i < 40 && !targets; i++) { await sleep(300); try { targets = await (await fetch(`http://127.0.0.1:${dbg}/json`)).json(); } catch {} }
  const page = targets?.find((t) => t.type === "page");
  if (!page) throw new Error("could not control the browser");
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  let id = 0; const waiting = new Map(), errors = [];
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.id && waiting.has(m.id)) { waiting.get(m.id)(m); waiting.delete(m.id); }
    if (m.method === "Runtime.exceptionThrown") errors.push(m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text);
  };
  const cdp = (method, params = {}) => new Promise((r) => { const i = ++id; waiting.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });
  const ev = async (expr) => { const m = await cdp("Runtime.evaluate", { expression: expr, awaitPromise: true, returnByValue: true }); if (m.result?.exceptionDetails) throw new Error(m.result.exceptionDetails.exception?.description || "eval failed: " + expr.slice(0, 80)); return m.result?.result?.value; };
  const shot = async (name) => { if (!shots) return; const m = await cdp("Page.captureScreenshot", { format: "png" }); writeFileSync(join(shots, name + ".png"), Buffer.from(m.result.data, "base64")); };
  const click = (t) => ev(`(() => { const b = [...document.querySelectorAll('.xp button, .xp summary')].find(x => x.offsetParent && x.textContent.trim().replace(/^~/, "").startsWith(${JSON.stringify(t)}) && !x.disabled); if (!b) return false; b.click(); return true; })()`);
  const text = () => ev(`document.querySelector('.xp').innerText`);
  await cdp("Runtime.enable"); await cdp("Page.enable");
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: `try { if (!localStorage.getItem("maarse:lang")) localStorage.setItem("maarse:lang", "en"); } catch {}` });

  const open = async (w, h, lang) => {
    await cdp("Emulation.setDeviceMetricsOverride", { width: w, height: h, deviceScaleFactor: 1, mobile: w < 700 });
    await cdp("Page.navigate", { url: `http://127.0.0.1:${port}/index.html` });
    await sleep(1800);
    if (lang) { await ev(`localStorage.setItem("maarse:lang", "${lang}"); "ok"`); await cdp("Page.navigate", { url: `http://127.0.0.1:${port}/index.html` }); await sleep(2500); }
    await ev(MOCK);
    await ev(`$("btn-experimental").click(); xp.tab = "spectrum"; renderChat(); "ok"`);
    await sleep(600);
  };
  const field = (i, v) => ev(`(() => { const f = document.querySelectorAll('.xp-fields input')[${i}]; f.value = "${v}"; f.dispatchEvent(new Event("change")); return "ok"; })()`);
  const preset = (i) => ev(`(document.querySelectorAll('.xp-chip')[${i}].click(), "ok")`);
  const values = () => ev(`[...document.querySelectorAll('.xp-fields input')].map(x => x.value).join()`);
  const live = () => ev(`(() => { if (xp.live) xpStopLive(); xpStartLive(); return "ok"; })()`);

  for (const [name, w, h] of [["phone-360", 360, 800], ["pc", 1200, 1000]]) {
    console.log("== " + name + " ==");
    await ev(`localStorage.clear(); localStorage.setItem("maarse:lang", "en"); "ok"`).catch(() => {});
    await open(w, h);
    check((await ev(`M.sent.some(x => x[0] === 0x54)`)), "the radio is asked for its limits");
    await live(); await sleep(400);
    check((await ev(LAST)) === "863000,110,64,255", "the default sweep is the normal band (" + await ev(LAST) + ")");
    check((await values()) === "863,870", "the fields show the normal band");
    check(!/not made for the frequency/.test(await text()), "no warning inside the designed band");
    await preset(2); await sleep(400);
    check((await ev(LAST)) === "430000,157,64,255", "433 preset restarts the sweep with the new range (" + await ev(LAST) + ")");
    check(/signals read much weaker/.test(await text()), "outside the designed band it is said");
    check(/This radio can scan 150–960 MHz/.test(await text()), "the radio's limits are shown");
    check(/strongest 4\d\d\.\d\d MHz/.test(await text()), "the reading is in the new range");
    await preset(3); await sleep(300);
    check((await values()) === "150,960" && /takes about 5 s/.test(await text()), "everything: limits and about 5 s");
    check((await ev(LAST)).startsWith("150000,12657,64"), "everything: what is sent");
    await field(0, "400"); await field(1, "470"); await sleep(300);
    check((await values()) === "400,470" && (await ev(LAST)).startsWith("400000,1094,64"), "exact numbers (" + await values() + ")");
    await field(1, "2000"); check((await values()) === "400,960", "a number above the radio's limit is cut");
    await field(0, "10"); check((await values()) === "150,960", "a number below the radio's limit is cut");
    await field(0, "959.9"); check((await values()) === "959,960", "at least 1 MHz wide");
    await preset(0); await sleep(300);
    check((await ev(LAST)) === "863000,110,64,255" && (await ev(`xp.range === null`)), "normal preset goes back to the default");
    // Keyboard: the arrow moves a handle 100 kHz.
    await ev(`document.querySelector('.xp-lo').focus(); "ok"`);
    for (const type of ["keyDown", "keyUp"]) await cdp("Input.dispatchKeyEvent", { type, key: "ArrowLeft", code: "ArrowLeft", windowsVirtualKeyCode: 37 });
    await sleep(200);
    check((await values()) === "862.9,870", "arrow key moves the lower handle (" + await values() + ")");
    await preset(2); await sleep(200);
    check((await ev(`(() => { const [a, b] = [...document.querySelectorAll('.xp-dual input')].map(x => { const r = x.getBoundingClientRect(); return r.left + 24 + (x.value - x.min) / (x.max - x.min) * (r.width - 48); }); return b - a >= 47; })()`)), "both handles stay apart and can be taken");
    check((await ev(`[...document.querySelectorAll('.xp-chip, .xp-fields input, .xp-dual input')].every(x => x.getBoundingClientRect().height >= 47.5)`)), "targets are at least 48 px high");
    check((await ev(`document.documentElement.scrollWidth <= innerWidth && [...document.querySelectorAll('.xp-range *')].every(x => x.getBoundingClientRect().right <= innerWidth + 1)`)), "nothing sticks out at this width");
    check(JSON.stringify(await ev(`[[863000,110],[863000,1016],[430000,157],[400000,1094],[150000,12657]].map(([s, k]) => XR.estimateMs(xp.limits[""], { startKhz: s, stepKhz: k, count: 64 }))`)) === "[107,515,134,526,5049]", "sweep times as in the Rust code");
    await preset(2); await ev(`document.querySelector('.xp-range').scrollIntoView(); "ok"`); await sleep(300);
    await shot(name + "-range");
    await ev(`xpStartRec(60); "ok"`); await sleep(500);
    check((await ev(`document.querySelector('.xp-lo').disabled`)) && (await ev(`xp.rec.r.cfg.startKhz`)) === 430000, "a recording uses the range and locks it");
    await ev(`xpFinishRec(); "ok"`); await sleep(500);
    check((await ev(`(() => { const r = SR.parse(xpUnB64(xp.recs[0].b64)); return [r.startKhz, r.stepKhz].join(); })()`)) === "430000,157", "the file has the range and plays");
    await ev(`xp.tab = "remote"; renderChat(); xpRecStart(); "ok"`); await sleep(300);
    check((await ev(`(() => { const s = M.sent.filter(x => x[0] === 0x3e).pop(); return s && [rd32(s[1], 0), s[1][4] | s[1][5] << 8].join(); })()`)) === "430000,157", "record on the radio uses the range");
  }

  console.log("== leaving the page during Live ==");
  await open(1200, 1000);
  const stopped = () => ev(`(() => { const s = M.sent.filter(x => x[0] === 0x3d).pop(); return !!s && s[1][7] === 0 && s[1][6] === 0; })()`);
  await live(); await sleep(300);
  check(!(await stopped()), "Live is running (a sweep command was sent)");
  await ev(`dispatchEvent(new Event("pagehide")); "ok"`);
  check(await stopped() && (await ev(`xp.live === false`)), "closing the page sends the stop");
  await live(); await sleep(300);
  await ev(`Object.defineProperty(document, "visibilityState", { value: "hidden", configurable: true }); document.dispatchEvent(new Event("visibilitychange")); "ok"`);
  check(await stopped() && (await ev(`xp.live === false`)), "hiding the tab ends a live view");
  await ev(`delete document.visibilityState; "ok"`);
  await live(); await sleep(300);
  await ev(`store.set("settingsAdvanced", true); renderChat(); "ok"`);
  await ev(`xp.tab === "spectrum" && [...document.querySelectorAll('.xp-tabs button')].find(b => b.textContent.startsWith("Recordings")).click(); "ok"`);
  check(await stopped(), "switching to another tab of the page sends the stop");
  await ev(`xp.tab = "spectrum"; renderChat(); xpStartRec(60); "ok"`); await sleep(300);
  await ev(`Object.defineProperty(document, "visibilityState", { value: "hidden", configurable: true }); document.dispatchEvent(new Event("visibilitychange")); "ok"`);
  check(await ev(`!!xp.rec`) && !(await stopped()), "a recording goes on when the tab is only hidden");
  await ev(`delete document.visibilityState; dispatchEvent(new Event("pagehide")); "ok"`);
  check(await stopped() && (await ev(`!xp.rec`)), "closing the page ends a recording");

  console.log("== factory Bluetooth code ==");
  await open(360, 800);
  await ev(`transport = Object.assign(Object.create(BleTransport.prototype), { send: MockT.prototype.send }); state.ble = { own: false }; xp.tab = "spectrum"; renderChat(); "ok"`);
  await sleep(300);
  check(/factory Bluetooth code/.test(await text()), "the page says why it stays quiet with the factory Bluetooth code");
  check(await ev(`[...document.querySelectorAll('.xp-bar button')].slice(0, 2).every(b => b.disabled)`), "Live and Record are off meanwhile");
  await shot("owncode-360");
  await ev(`state.ble = { own: true }; renderChat(); "ok"`);
  check(!/factory Bluetooth code/.test(await text()), "the notice goes away with an own code");
  await ev(`state.ble = { own: false }; renderChat(); "ok"`);
  check(await click("Open Radio") && (await ev(`state.view === "radio"`)), "the button opens the Radio page");

  console.log("== Dansk ==");
  await open(360, 800, "da");
  await preset(2); await sleep(400); await live(); await sleep(600);
  const missing = await ev(`I18N.untranslated()`);
  const mine = await ev(`document.querySelector('.xp-range').innerText`);
  await ev(`transport = Object.assign(Object.create(BleTransport.prototype), { send: MockT.prototype.send }); state.ble = { own: false }; xp.tab = "spectrum"; renderChat(); "ok"`); await sleep(300);
  check(/fabrikkens Bluetooth-kode/.test(await text()) && /Åbn Radio/.test(await text()), "the Bluetooth code notice is in Danish");
  check(/Frekvenser/i.test(mine) && /svagere/.test(mine) && /Én skanning/.test(mine), "the range part is in Danish");
  check(!missing.some((x) => mine.includes(x) && /[a-z]{4}/i.test(x) && !/MHz$/.test(x)), "no untranslated text in the range part: " + JSON.stringify(missing.filter((x) => mine.includes(x))));
  await shot("da-range");
  check(errors.length === 0, "no script errors" + (errors.length ? ": " + errors.join(" | ") : ""));
} catch (e) {
  console.log("  FAIL " + e.stack);
  failed++;
}
await cleanup();
console.log(failed ? `${failed} problem(s)` : "OK  spectrum range in the browser");
process.exit(failed ? 1 : 0);
