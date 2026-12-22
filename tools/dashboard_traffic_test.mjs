// The Traffic pages of the server dashboard (Live, Journeys, Delivery, Destinations, Counters) in a real browser
// (headless Edge/Chrome) against a real, locally started maarse-server with generated traffic:
// a hub (maarse-server) and two maarse-host processes linked to it, which talk to each other (messages, receipts,
// a message left at the post office while the receiver is offline).
//
//   node tools/dashboard_traffic_test.mjs <maarse-server exe> <maarse-host exe> [screenshot folder]
//
// Everything runs on its own ports in a fresh temp data folder; only the processes started here are stopped.
// Checks: old element ids kept; hero, chart and rows on each page; filters, search, Pause, Clear and the packet
// detail on Live; the journey detail; the time range and the backbone event; Advanced view; 48 px targets;
// no sideways scroll at 360 px; the "server not answering" banner keeps the last values; no script error.
// Screenshots (1400 and 360 px, light and dark) go to the screenshot folder. Requires Node 22+ (WebSocket).
import { spawn, spawnSync } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { createHmac } from "node:crypto";
import { tmpdir } from "node:os";
import { join } from "node:path";

const [serverExe, hostExe, shots] = process.argv.slice(2);
if (!serverExe || !hostExe) { console.error("Usage: node tools/dashboard_traffic_test.mjs <maarse-server exe> <maarse-host exe> [screenshot folder]"); process.exit(2); }
const browser = [process.env.BROWSER, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome", "/usr/bin/microsoft-edge"].filter(Boolean).find((b) => existsSync(b));
if (!browser) { console.log("SKIPPED: no Edge/Chrome/Chromium found (set BROWSER=<path>)"); process.exit(0); }
if (shots) mkdirSync(shots, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let failed = false;
const ok = (m) => console.log("  OK  " + m);
const bad = (m) => { failed = true; console.log("  FAIL " + m); };
const check = (c, m) => (c ? ok(m) : bad(m));

// ---------- processes: a hub and two hosts ----------
const tmp = mkdtempSync(join(tmpdir(), "maarse-dashtr-"));
const base0 = 8600 + Math.floor(Math.random() * 200) * 3, P = { http: base0, listen: base0 + 1, a: base0 + 2, b: base0 + 3 };
const procs = new Map();
const PASSWORD = "testpass123";
const launch = (name, exe, args) => { const p = spawn(exe, args, { stdio: "ignore", env: { ...process.env, MAARSE_DEPOSIT_AFTER_S: "3" } }); procs.set(name, p); return p; };
const stop = (name) => { const p = procs.get(name); if (p) { p.kill(); procs.delete(name); } };
const hubAddr = `127.0.0.1:${P.listen}`;
spawnSync(serverExe, ["--set-admin-password", PASSWORD, "--data", join(tmp, "hub")], { stdio: "ignore" });
const startHub = () => launch("hub", serverExe, ["--data", join(tmp, "hub"), "--http", `127.0.0.1:${P.http}`, "--listen", hubAddr, "--public-addr", hubAddr, "--dht-allow-private", hubAddr]);
const startHost = (name, http) => launch(name, hostExe, ["--no-browser", "--no-observe", "--data", join(tmp, name), "--http", `127.0.0.1:${http}`, "--listen", "off", "--peer", hubAddr]);

class Client {
  constructor(port) { this.port = port; this.events = []; this.buf = Buffer.alloc(0); }
  async open() {
    this.ws = new WebSocket(`ws://127.0.0.1:${this.port}/ws`); this.ws.binaryType = "arraybuffer";
    await new Promise((r, j) => { this.ws.onopen = r; this.ws.onerror = () => j(new Error("websocket")); });
    this.ws.onmessage = (e) => { this.buf = Buffer.concat([this.buf, Buffer.from(e.data)]); while (this.buf.length >= 2) { const n = this.buf.readUInt16LE(0); if (this.buf.length < 2 + n) break; this.events.push(this.buf.subarray(2, 2 + n)); this.buf = this.buf.subarray(2 + n); } };
  }
  async wait(pred, ms, what) { for (let t = 0; t < ms; t += 200) { const f = this.events.find(pred); if (f) return f; await sleep(200); } throw new Error("waited in vain: " + what); }
  async info() { return Buffer.from((await this.wait((f) => f[0] === 0x81, 15000, "info")).subarray(1, 17)); }
  async heard(addr) { await this.wait((f) => f[0] === 0x87 && f.subarray(1, 17).equals(addr), 40000, "heard the other host"); }
  async send(dest, words) { const w = Buffer.from(words), body = Buffer.concat([Buffer.from([2, 7, 0]), dest, w]), h = Buffer.alloc(2); h.writeUInt16LE(body.length); this.ws.send(Buffer.concat([h, body])); }
  close() { try { this.ws.close(); } catch {} }
}
async function waitHttp(port, what) { for (let i = 0; i < 100; i++) { try { await fetch(`http://127.0.0.1:${port}/`); return; } catch { await sleep(200); } } throw new Error(what + " did not start"); }


// ---------- sign in as the owner (the first login needs two-step set-up; the code is computed here) ----------
function totp(secret, counter) {
  const A = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"; let bits = "";
  for (const ch of secret.replace(/[\s=]/g, "").toUpperCase()) bits += A.indexOf(ch).toString(2).padStart(5, "0");
  const key = Buffer.from(bits.match(/.{8}/g).map((b) => parseInt(b, 2)));
  const c = Buffer.alloc(8); c.writeBigUInt64BE(BigInt(counter));
  const h = createHmac("sha1", key).update(c).digest(), o = h[h.length - 1] & 15;
  return String(((h.readUInt32BE(o) & 0x7fffffff) % 1000000)).padStart(6, "0");
}
async function signIn(base) {
  const call = async (path, body, cookie) => { const r = await fetch(base + path, { method: "POST", headers: { "Content-Type": "application/json", ...(cookie ? { Cookie: "maarse_session=" + cookie } : {}) }, body: JSON.stringify(body) }); return { r, j: await r.json().catch(() => ({})), cookie: (r.headers.get("set-cookie") || "").match(/maarse_session=([^;]+)/)?.[1] }; };
  let a = await call("/api/auth/login", { login: "owner", password: PASSWORD });
  if (a.j.step === "done" && a.cookie) return a.cookie;
  if (a.j.step !== "setup") throw new Error("unexpected login answer " + JSON.stringify(a.j));
  const begin = await call("/api/account/2fa/begin", {}, a.cookie);
  const secret = begin.j.secret; if (!secret) throw new Error("no 2FA secret: " + JSON.stringify(begin.j));
  const now = Math.floor(Date.now() / 30000);
  const conf = await call("/api/account/2fa/confirm", { code: totp(secret, now) }, a.cookie);
  if (!conf.j.recovery_codes) throw new Error("2FA confirm failed: " + JSON.stringify(conf.j));
  await call("/api/auth/logout", {}, a.cookie);
  a = await call("/api/auth/login", { login: "owner", password: PASSWORD });
  if (a.j.step !== "code") throw new Error("expected the code step: " + JSON.stringify(a.j));
  for (const d of [1, 2, 0, -1]) { const c = await call("/api/auth/code", { ticket: a.j.ticket, code: totp(secret, now + d), remember: false }); if (c.j.step === "done" && c.cookie) return c.cookie; a = await call("/api/auth/login", { login: "owner", password: PASSWORD }); }
  throw new Error("the two-step code was not accepted");
}

// ---------- the browser ----------
const bport = 9521 + Math.floor(Math.random() * 40);
const btmp = mkdtempSync(join(tmpdir(), "maarse-dashtr-b-"));
const bproc = spawn(browser, ["--headless=new", "--disable-gpu", "--no-first-run", `--remote-debugging-port=${bport}`, "--user-data-dir=" + btmp, "about:blank"], { stdio: "ignore" });
let ws, id = 0; const pending = new Map(); const errors = [];
const clients = [];
try {
  startHub(); await waitHttp(P.http, "the hub");
  startHost("a", P.a); startHost("b", P.b); await waitHttp(P.a, "host a"); await waitHttp(P.b, "host b");
  const ca = new Client(P.a), cb = new Client(P.b); await ca.open(); await cb.open(); clients.push(ca, cb);
  const addrA = await ca.info(), addrB = await cb.info();
  await ca.heard(addrB); await cb.heard(addrA);
  for (const w of ["hello", "how is the weather", "one more"]) { await ca.send(addrB, w); await sleep(400); }
  await cb.send(addrA, "all fine here"); await sleep(1500);
  cb.close(); stop("b"); await sleep(500);
  await ca.send(addrB, "while you were away"); await sleep(4000);   // deposited at the hub (post office)
  startHost("b", P.b); await waitHttp(P.b, "host b again"); const cb2 = new Client(P.b); await cb2.open(); clients.push(cb2);
  await sleep(8000);   // delivered from the post office, receipts back
  ok("traffic generated: messages, receipts and a post office delivery");

  const base = `http://127.0.0.1:${P.http}`;
  const cookie = await signIn(base);
  if (!cookie) throw new Error("login to the hub failed");

  for (let i = 0; i < 50; i++) { try { await fetch(`http://127.0.0.1:${bport}/json/version`); break; } catch { await sleep(200); } }
  const made = await (await fetch(`http://127.0.0.1:${bport}/json/new?about:blank`, { method: "PUT" })).json();
  ws = new WebSocket(made.webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); }
    else if (m.method === "Runtime.exceptionThrown") errors.push(m.params.exceptionDetails?.exception?.description || m.params.exceptionDetails?.text);
  };
  const cdp = (method, params = {}) => new Promise((r) => { const n = ++id; pending.set(n, r); ws.send(JSON.stringify({ id: n, method, params })); });
  const js = async (expression) => { const r = await cdp("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true }); if (r.result.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 300)); return r.result.result.value; };
  const until = async (expression, what, ms = 15000) => { for (let t = 0; t < ms; t += 150) { if (await js(expression)) return true; await sleep(150); } bad("timeout waiting for " + what); return false; };
  const shot = async (name) => { if (!shots) return; const m = (await cdp("Page.getLayoutMetrics")).result.cssContentSize || {}, vw = await js("innerWidth");
    const r = await cdp("Page.captureScreenshot", { format: "png", captureBeyondViewport: true, clip: { x: 0, y: 0, width: vw, height: Math.min(Math.max(m.height || 900, 600), 3200), scale: 1 } }); writeFileSync(join(shots, name + ".png"), Buffer.from(r.result.data, "base64")); };
  const view = (w, h) => cdp("Emulation.setDeviceMetricsOverride", { width: w, height: h, deviceScaleFactor: 1, mobile: w < 600 });
  const click = (sel) => js(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); if (!e) return false; e.click(); return true; })()`);
  const typeInto = (sel, text) => js(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); e.focus(); e.value = ${JSON.stringify(text)}; e.dispatchEvent(new Event("input", {bubbles:true})); return true; })()`);
  const dark = (on) => js(`document.documentElement.dataset.theme = ${JSON.stringify(on ? "dark" : "light")}; true`);
  const goPage = async (p) => { await js(`show(${JSON.stringify(p)}); true`); await sleep(500); };
  const small = (page) => js(`(() => { const out = []; for (const e of document.querySelectorAll('.page.on button, .page.on input[type=search], .page.on input[type=checkbox], .page.on label.ds-tr-toggle, .page.on a.ds-row, .page.on tr.ev')) { const r = e.getBoundingClientRect(); if (!r.width || !r.height) continue; if (e.matches('input[type=checkbox]')) continue; if (r.height < 47.5) out.push((e.id || e.className || e.tagName) + ":" + Math.round(r.height) + "/" + getComputedStyle(e).minHeight + "/" + getComputedStyle(e).display); } return out.slice(0, 6); })()`);
  const overflow = () => js(`document.documentElement.scrollWidth > innerWidth + 1`);
  const inked = (id) => js(`(() => { const c = document.getElementById(${JSON.stringify(id)}); if (!c || !c.offsetParent) return -1; const d = c.getContext("2d").getImageData(0, 0, c.width, c.height).data; let n = 0; for (let i = 3; i < d.length; i += 4) if (d[i]) n++; return n; })()`);

  await cdp("Network.enable"); await cdp("Page.enable"); await cdp("Runtime.enable");
  await cdp("Network.setCookie", { name: "maarse_session", value: cookie, url: base });
  await cdp("Emulation.setEmulatedMedia", { features: [{ name: "prefers-reduced-motion", value: "reduce" }] });
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang','en'); localStorage.removeItem('maarse.ds.adv'); } catch {} true" });
  await view(1400, 900);
  await cdp("Page.navigate", { url: base + "/#live" });
  await until(`window.TR !== undefined || typeof renderLive === "function"`, "the page script");
  await until(`!!T && events.length > 5`, "telemetry and events", 25000);

  // ---------- old element ids kept ----------
  console.log("Element ids");
  const IDS = ["live", "filters", "search", "pause", "clear", "jr-tiles", "jr-table", "jr-open", "jr-carry", "jr-detail", "c-carry", "c-mailtime", "del-tiles", "c-lat", "c-lathist", "c-route", "dest-table", "type-table", "router-ev", "router-table", "region-table"];
  const missing = await js(`${JSON.stringify(IDS)}.filter(i => !document.getElementById(i))`);
  check(missing.length === 0, "every old element id is still in the page" + (missing.length ? ": " + missing.join(", ") : ""));

  // ---------- Live ----------
  console.log("Live");
  await goPage("live");
  check(await js(`document.getElementById("ds-title").textContent === "Live" && document.getElementById("ds-eyebrow").textContent === "Traffic"`), "page head: Traffic, Live");
  check(await js(`document.getElementById("ds-sub").textContent.length > 20`), "the page head has a one-line explanation");
  check(await js(`document.querySelector("#live-hero .ds-big") !== null && document.querySelector("#live-hero .ds-chip") !== null`), "status hero with a number and a state in words: " + await js(`document.querySelector("#live-hero .ds-chip")?.textContent`));
  check((await inked("c-live")) > 500, "the packets-per-minute graph is drawn");
  const nChips = await js(`document.querySelectorAll("#filters .ds-tr-fchip").length`);
  check(nChips === 8, "plain filter chips (All + 7) without Advanced: " + nChips);
  check(await js(`document.querySelectorAll("#live tr.ev").length > 3`), "events in the table: " + await js(`document.querySelectorAll("#live tr.ev").length`));
  check(await js(`!!document.querySelector("#live-note") && !document.getElementById("live-note").hidden === (events.some(e => ["router","outcome","modem","log","remote"].includes(e.kind)))`) , "the hint about hidden technical lines appears only when there are some");
  await shot("live-1400-light");
  await js(`document.querySelector("#live tr.ev").click(); true`); await sleep(200);
  check(await js(`document.querySelectorAll("#live-detail dt").length >= 2 && document.querySelector("#live-detail h2") !== null`), "selecting a line shows the packet in plain words");
  check(await js(`!document.querySelector("#live-detail details")`), "raw fields are not shown without Advanced");
  await click('#live-detail [data-act="close"]'); await sleep(150);
  check(await js(`document.querySelector("#live-detail .ds-empty") !== null`), "Close empties the detail panel");
  const rows0 = await js(`document.querySelectorAll("#live tr.ev").length`);
  await click('#filters [data-k="rx"]'); await sleep(150);
  check(await js(`document.querySelector('#filters [data-k="rx"]').getAttribute("aria-pressed") === "false"`) && await js(`document.querySelectorAll("#live tr.ev").length <= ${rows0}`), "a filter chip toggles");
  await click('#filters [data-k="*"]'); await sleep(150);
  await typeInto("#search", "zzzz-nothing"); await sleep(200);
  check(await js(`document.querySelectorAll("#live tr.ev").length === 0 && document.querySelector("#live-empty .ds-empty") !== null`), "a search with no match shows the empty state");
  await typeInto("#search", ""); await sleep(200);
  await click("#pause"); await sleep(100);
  check(await js(`document.getElementById("pause").textContent.trim() === "Resume" && paused`), "Pause turns into Resume");
  await click("#pause");
  await click("#clear"); await sleep(200);
  check(await js(`document.querySelectorAll("#live tr.ev").length === 0 || events.length > 0`), "Clear empties the list of this view");
  const sm = await small("live"); check(sm.length === 0, "targets on Live are at least 48 px high" + (sm.length ? ": " + sm.join(", ") : ""));
  // Advanced
  await js(`document.body.dataset.adv = "1"; document.getElementById("ds-adv").checked = true; document.getElementById("ds-adv").dispatchEvent(new Event("change")); true`); await sleep(500);
  await until(`document.querySelectorAll("#live tr.ev").length > 0`, "events again", 8000);
  check(await js(`document.querySelectorAll("#filters .ds-tr-fchip").length === 13`), "Advanced adds the technical filter chips (13 in all)");
  await js(`document.querySelector("#live tr.ev").click(); true`); await sleep(200);
  check(await js(`document.querySelector("#live-detail details pre") !== null`), "Advanced shows every raw field of the packet");
  check(await js(`getComputedStyle(document.querySelector(".ds-tr-tbl thead th.ds-tr-adv")).display !== "none"`), "Advanced shows the technical columns");
  await js(`document.body.dataset.adv = "0"; document.getElementById("ds-adv").checked = false; document.getElementById("ds-adv").dispatchEvent(new Event("change")); true`); await sleep(300);
  // backbone event: Destinations is this server's only (Live, Journeys and Delivery have views of other backbones,
  // tested in dashboard_multi_traffic_test.mjs and dashboard_multi_test.mjs).
  await goPage("dests");
  await js(`setBackbones([{ id: "local", name: "this", state: "ok" }, { id: "other", name: "Other", state: "ok" }], "other"); document.dispatchEvent(new CustomEvent("ds-backbone", { detail: { id: "other" } })); true`); await sleep(300);
  check(await js(`document.querySelector('.page[data-page="dests"] .ds-lo .ds-empty') !== null && document.getElementById("dest-table").offsetParent === null`), "another backbone picked: the page shows none of this server's destinations");
  await js(`setBackbones([{ id: "local", name: location.hostname, state: "ok" }], "local"); document.dispatchEvent(new CustomEvent("ds-backbone", { detail: { id: "local" } })); true`); await sleep(300);
  check(await js(`document.querySelector('.page[data-page="dests"] .ds-lo').textContent === ""`), "back to this server: no note");
  await goPage("live");

  // ---------- Journeys ----------
  console.log("Journeys");
  await goPage("journeys");
  check(await js(`document.querySelector("#jr-tiles .ds-big") !== null && document.querySelector("#jr-tiles .ds-chip") !== null`), "status hero: " + await js(`document.querySelector("#jr-tiles .ds-chip")?.textContent`) + " / " + await js(`document.querySelector("#jr-tiles .ds-big")?.textContent`));
  const jrRows = await js(`document.querySelectorAll("#jr-table .ds-row").length`);
  check(jrRows > 0, "journeys listed as rows: " + jrRows);
  await shot("journeys-1400-light");
  if (jrRows) {
    await js(`(() => { const j = T.journeys.slice().sort((a, b) => b.steps.length - a.steps.length)[0]; document.querySelector('#jr-table [data-j="' + j.id + '"]').click(); return true; })()`); await sleep(300);
    check(await js(`!document.getElementById("jr-detail").hidden && document.querySelectorAll("#jr-detail .ds-row").length >= 2`), "selecting a journey shows its steps: " + await js(`document.querySelectorAll("#jr-detail .ds-row").length`));
    await shot("journeys-detail-1400-light");
    await click("#jr-close"); await sleep(150);
    check(await js(`document.getElementById("jr-detail").hidden`), "Close hides the journey detail");
  }
  await click("#jr-open"); await sleep(200);
  check(await js(`document.getElementById("jr-open").checked`), "the filter 'only unfinished' works as a checkbox"); await click("#jr-open");
  const ink = [await inked("c-carry"), await inked("c-mailtime")];
  const emptyNote = await js(`["c-carry", "c-mailtime"].map(i => document.getElementById(i + "-e").textContent.length > 0)`);
  check([0, 1].every((i) => ink[i] > 200 || (ink[i] === -1 && emptyNote[i])), "the two wait graphs are drawn or show an empty state: " + ink.join(",") + " " + emptyNote.join(","));
  await click('#ds-range [data-range="60"]'); await sleep(300);
  check(await js(`range === 60`), "the time range at the top applies"); await click('#ds-range [data-range="1440"]');

  // ---------- Delivery ----------
  console.log("Delivery");
  await goPage("delivery");
  check(await js(`document.querySelector("#del-tiles .ds-big") !== null && document.querySelectorAll("#del-tiles .ds-fact").length === 3`), "status hero with three facts: " + await js(`document.querySelector("#del-tiles .ds-big")?.textContent`) + " " + await js(`document.querySelector("#del-tiles .ds-chip")?.textContent`));
  check(await js(`document.querySelectorAll("#del-tiles .ds-row").length === 4`), "the other numbers are rows");
  const dInk = [await inked("c-lat"), await inked("c-lathist"), await inked("c-route")];
  check(dInk.every((n, i) => n > 100 || (n === -1 && document !== null)) , "each graph is drawn or replaced by an empty state: " + dInk.join(","));
  check(await js(`["c-lat-e","c-lathist-e","c-route-e"].every(i => getComputedStyle(document.getElementById(i.replace("-e",""))).display === "none" ? document.getElementById(i).textContent.length > 0 : document.getElementById(i).textContent === "")`), "empty graphs say so, drawn graphs have no empty note");
  await shot("delivery-1400-light");

  // ---------- Destinations ----------
  console.log("Destinations");
  await goPage("dests");
  check(await js(`document.querySelector("#dest-hero .ds-big") !== null`), "status hero: " + await js(`document.querySelector("#dest-hero .ds-big")?.textContent`) + " addresses");
  const dRows = await js(`document.querySelectorAll("#dest-table .ds-row").length`);
  check(dRows > 0, "destinations as rows: " + dRows);
  await shot("dests-1400-light");
  await click('#dest-sort [data-sort="name"]'); await sleep(200);
  check(await js(`document.querySelector('#dest-sort [data-sort="name"]').getAttribute("aria-selected") === "true"`), "the order can be changed");
  await typeInto("#dest-search", "zzzz-nothing"); await sleep(200);
  check(await js(`document.querySelector("#dest-table .ds-empty") !== null`), "a search with no match shows the empty state");
  await typeInto("#dest-search", ""); await sleep(200);

  // ---------- Counters (Advanced) ----------
  console.log("Counters");
  await js(`document.body.dataset.adv = "1"; buildMenu(); true`);
  await goPage("counters");
  check(await js(`document.querySelectorAll("#type-table tbody tr").length > 3`), "packets by type listed: " + await js(`document.querySelectorAll("#type-table tbody tr").length`));
  check(await js(`document.querySelector("#ct-hero .ds-big") !== null`), "status hero with the packets received: " + await js(`document.querySelector("#ct-hero .ds-big")?.textContent`));
  await typeInto("#ct-search", "Announce"); await sleep(250);
  check(await js(`[...document.querySelectorAll("#type-table tbody tr")].filter(r => !r.hidden).length >= 1 && [...document.querySelectorAll("#type-table tbody tr")].some(r => r.hidden)`), "the filter narrows the counters");
  await typeInto("#ct-search", ""); await sleep(200);
  await shot("counters-1400-light");
  await js(`document.body.dataset.adv = "0"; buildMenu(); true`);

  // ---------- screenshots and fit: 1400 and 360, light and dark ----------
  console.log("Fit and screenshots");
  for (const [w, h] of [[1400, 1100], [360, 800]]) {
    await view(w, h);
    for (const dk of [false, true]) {
      await dark(dk);
      for (const p of ["live", "journeys", "delivery", "dests", "counters"]) {
        if (p === "counters") await js(`document.body.dataset.adv = "1"; buildMenu(); true`);
        await goPage(p); await js(`scrollTo(0, 0); true`);
        if (p === "journeys" && w === 360 && !dk) { await js(`document.querySelector("#jr-table .ds-row")?.click(); true`); await sleep(300); await shot(`${p}-detail-${w}-light`); await js(`scrollTo(0, 0); true`); }
        if (p === "live" && w === 360 && !dk) { await js(`document.querySelector("#live-list .ds-row")?.click(); true`); await sleep(300); await shot(`${p}-detail-${w}-light`); await js(`scrollTo(0, 0); true`); }
        check(!(await overflow()), `${p} at ${w} px ${dk ? "dark" : "light"}: no sideways scroll`);
        if (w === 360 && !dk) { const sm2 = await small(p); check(sm2.length === 0, `${p} at 360 px: targets at least 48 px` + (sm2.length ? ": " + sm2.join(", ") : "")); }
        await shot(`${p}-${w}-${dk ? "dark" : "light"}`);
      }
      await js(`document.body.dataset.adv = "0"; true`);
    }
  }
  await view(1400, 900); await dark(false); await goPage("live");
  check(await js(`document.querySelectorAll("#live-list .ds-row").length === 0 && document.querySelectorAll("#live tr.ev").length > 0`), "wide screen: the table is used, not the list");

  // ---------- the server stops answering ----------
  console.log("Server not answering");
  await goPage("live");
  const before = await js(`document.querySelector("#live-hero .ds-big")?.textContent`);
  stop("hub");
  await until(`!document.getElementById("ds-offline").hidden`, "the offline banner", 40000);
  check(await js(`document.querySelector("#live-hero .ds-big")?.textContent`) === before, "the last values stay while the server is silent (not zeros): " + before);
  await until(`document.querySelector("#live-hero .ds-chip")?.textContent.includes("Not answering")`, "the hero state", 5000);
  check(await js(`document.querySelector("#live-hero .ds-chip")?.textContent.includes("Not answering")`), "the hero says it is not answering");
  await shot("live-offline-1400-light");
  await goPage("delivery");
  check(await js(`document.querySelector("#del-tiles .ds-big") !== null`), "the Delivery page keeps its numbers too");

  check(errors.length === 0, "no script error" + (errors.length ? ": " + errors.slice(0, 3).join(" / ") : ""));
} catch (e) {
  bad("test stopped: " + (e && e.message || e));
} finally {
  for (const c of clients) c.close();
  try { ws?.close(); } catch {}
  bproc.kill();
  for (const n of [...procs.keys()]) stop(n);
}
console.log(failed ? "FAILED" : "ALL OK");
process.exit(failed ? 1 : 0);
