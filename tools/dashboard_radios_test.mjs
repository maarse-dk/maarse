// The Radios and Mail pages of the server dashboard (Ma:rse radio, Firmware, Post office, Pages) in a real browser
// (headless Edge/Chrome) against a real, locally started maarse-server with two maarse-host processes linked to it.
// One letter is left at the hub's post office while the receiver is offline, so the Post office page has real mail,
// a real "arrived via" event and a real delivery. There is no radio modem and no radio in the test: the modem,
// neighbour, signal, page-load and firmware views are filled with SYNTHETIC data placed in the page (T, S and a
// replaced fetch), and are marked as such below. They check layout and wording, not radio behaviour.
//
//   node tools/dashboard_radios_test.mjs <maarse-server exe> <maarse-host exe> [screenshot folder]
//
// Everything runs on its own ports in a fresh temp data folder; only the processes started here are stopped.
// Requires Node 22+ (WebSocket).
import { spawn, spawnSync } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { createHmac } from "node:crypto";
import { tmpdir } from "node:os";
import { join } from "node:path";

const [serverExe, hostExe, shots] = process.argv.slice(2);
if (!serverExe || !hostExe) { console.error("Usage: node tools/dashboard_radios_test.mjs <maarse-server exe> <maarse-host exe> [screenshot folder]"); process.exit(2); }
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
const tmp = mkdtempSync(join(tmpdir(), "maarse-dashrd-"));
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
const btmp = mkdtempSync(join(tmpdir(), "maarse-dashrd-b-"));
const bproc = spawn(browser, ["--headless=new", "--disable-gpu", "--no-first-run", `--remote-debugging-port=${bport}`, "--user-data-dir=" + btmp, "about:blank"], { stdio: "ignore" });
let ws, id = 0; const pending = new Map(); const errors = [];
const clients = [];
try {
  startHub(); await waitHttp(P.http, "the hub");
  startHost("a", P.a); startHost("b", P.b); await waitHttp(P.a, "host a"); await waitHttp(P.b, "host b");
  const ca = new Client(P.a), cb = new Client(P.b); await ca.open(); await cb.open(); clients.push(ca, cb);
  const addrA = await ca.info(), addrB = await cb.info();
  await ca.heard(addrB); await cb.heard(addrA);
  for (const w of ["hello", "how is the weather"]) { await ca.send(addrB, w); await sleep(400); }
  await sleep(1500);
  cb.close(); stop("b"); await sleep(500);
  await ca.send(addrB, "while you were away"); await sleep(5000);   // deposited at the hub (post office)
  ok("traffic generated: messages, and one letter left at the post office while the receiver is away");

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
  await until(`typeof RD !== "undefined"`, "the page script");
  await until(`!!T && events.length > 5`, "telemetry and events", 25000);
  // ---------- synthetic data layer (no radio in the test): only on the three views that need a modem or a firmware radio ----------
  const SYNTHETIC = `(() => {
    const now = Date.now() / 1000, of = window.fetch.bind(window);
    window.__syn = null;
    window.fetch = async (u, o) => {
      const url = String(u), s = window.__syn;
      if (s && url.includes("/api/telemetry")) { const r = await of(u, o); const j = await r.json(); Object.assign(j, s.tele); j.minutes = (j.minutes || []).map(m => ({ ...m, snr_n: 3, snr_sum: 3 * (4 + 5 * Math.sin(m.t / 400)) })); return new Response(JSON.stringify(j), { status: 200 }); }
      if (s && url.includes("/api/debug/snapshot")) { const r = await of(u, o); const j = await r.json(); Object.assign(j, s.snap); return new Response(JSON.stringify(j), { status: 200 }); }
      if (s && s.fw && url.startsWith("/api/firmware")) { if (o && o.method === "POST") s.fwPosts.push(url); return new Response(JSON.stringify(s.fw), { status: 200 }); }
      return of(u, o);
    };
    const series = []; for (let i = 0; i < 60; i++) series.push([now - (60 - i) * 30, 1000 + i * 12, 5 + i, 300 + i * 3, -92 + (i % 5), 6 + (i % 4), 20 + i, 25 + (i % 6), 0, -104]);
    const hours = []; const h0 = Math.floor(now / 3600); for (let i = 0; i < 40; i++) hours.push([h0 - i, (i * 7) % 23 + 1]);
    window.__synData = {
      tele: {
        modems: { "COM-synthetic": { last: [[30, 1450], [31, 12], [32, 410], [36, -92], [37, 6], [41, 31], [44, 0], [80, -104]], last_t: now - 5, radio: "868.1 MHz SF7 BW125 (synthetic)", series, series_keys: [30, 31, 32, 36, 37, 38, 41, 44, 80] } },
        snr_hist: Array.from({ length: 18 }, (_, i) => Math.round(40 * Math.exp(-((i - 11) ** 2) / 12))), size_hist: Array.from({ length: 8 }, (_, i) => 30 - i * 3),
        pages: [{ path: "index.mu", served: 120, lora: 40, net: 80, pictures: 3, notes: 2, readers: 17, refused: 0, last: now - 300 }, { path: "news/today.mu", served: 31, lora: 10, net: 21, pictures: 0, notes: 0, readers: 9, refused: 4, last: now - 4000 }, { path: "cat.png", served: 12, lora: 0, net: 12, pictures: 12, notes: 0, readers: 5, refused: 0, last: now - 90 }],
        page_hours: hours,
      },
      snap: { neighbors: [{ id: "1a2b", addr: null, name: "", snr: 8, rssi: -91, heard_s: 14, count: 220, role: "Repeater", hears_repeater: true, mail_class: "" }, { id: "0c3d", addr: "ab".repeat(16), name: "Test node", snr: -3, rssi: -108, heard_s: 900, count: 4, role: "Client", hears_repeater: null, mail_class: "keeps" }] },
    };
    window.__synFw = { devices: [
      { id: "usb1", kind: "usb-modem", board_name: "Heltec V3", name: "COM9", state: 0, board: 1, current_text: "0.9.50", github_newer: "0.9.51", local_newer: null, can_update: true, trial: false },
      { id: "wifi1", kind: "wifi-modem", board_name: "XIAO nRF52840", name: "192.168.1.5", state: 0, board: 2, current_text: "0.9.51", can_update: true, trial: true, trial_left: 240 } ],
      github: { boards: [{ name: "Heltec V3", version_text: "0.9.51" }], checked_at: now - 120, error: null }, local: [{ name: "Heltec V3", version_text: "0.9.52", image: true }], job: null, message: "" };
    return true; })()`;
  await js(SYNTHETIC);
  // The page polls telemetry every 10 s: wait until the data on screen is (or is no longer) the synthetic data.
  const synOn = async (fw) => { await js(`window.__syn = { ...window.__synData, fw: ${fw ? "window.__synFw" : "null"}, fwPosts: [] }; true`); await until(`!!T && !!T.modems && !!T.modems["COM-synthetic"] && !!S && S.neighbors.length === 2`, "synthetic data on screen", 35000); await sleep(300); };
  const synOff = async () => { await js(`window.__syn = null; true`); await until(`!!T && !(T.modems && T.modems["COM-synthetic"]) && !!S && !S.neighbors.some(n => n.id === "1a2b")`, "real data back on screen", 35000); await sleep(300); };

  // ---------- element ids kept ----------
  console.log("Element ids");
  const IDS = ["modems", "c-snr", "c-size", "nb-table", "fw-body", "fw-pick", "mail-ops", "mail-table", "pg-tiles", "pg-hours", "pg-table", "pg-new", "pg-dir", "pg-up", "pg-file", "pg-drop", "pg-files", "pg-editor", "pg-ed-title", "pages-settings", "pages-save", "pages-msg"];
  const missing = await js(`${JSON.stringify(IDS)}.filter(i => !document.getElementById(i))`);
  check(missing.length === 0, "every old element id is still in the page" + (missing.length ? ": " + missing.join(", ") : ""));
  const seg = async (key, k) => { await js(`DS.segSel[${JSON.stringify(key)}] = ${JSON.stringify(k)}; render(); true`); await sleep(350); };
  const head = (t, e) => js(`document.getElementById("ds-title").textContent === ${JSON.stringify(t)} && document.getElementById("ds-eyebrow").textContent === ${JSON.stringify(e)}`);

  // ---------- Post office (real mail left at the hub) ----------
  console.log("Post office");
  await goPage("post"); await until(`!!S && S.mailbox.length > 0`, "the letter at the post office", 20000);
  check(await head("Post office", "Mail and pages"), "page head: Mail and pages, Post office");
  check(await js(`document.getElementById("ds-sub").textContent.length > 20`), "the page head has a one-line explanation");
  check(await js(`document.querySelector("#mail-hero .ds-big")?.textContent === "1" && document.querySelector("#mail-hero .ds-chip") !== null`), "status hero: " + await js(`document.querySelector("#mail-hero .ds-chip")?.textContent`) + " / " + await js(`document.querySelector("#mail-hero .ds-big")?.textContent`) + " letter waiting");
  check(await js(`document.querySelectorAll("#mail-table .ds-row").length === 1`), "one waiting recipient as a row");
  console.log("  real mail events: " + await js(`JSON.stringify(events.filter(e => e.kind === "mail").slice(-3))`));
  const viaTxt = await js(`document.querySelector("#mail-table .ds-row small")?.textContent`);
  check(/Received from another post office/.test(viaTxt || ""), "real letter (a copy pushed by another server): the row says so in plain words: " + viaTxt);
  await js(`events.push({ kind: "mail", op: "stored", recipient: S.mailbox[0].recipient, link_kind: "radio", hops: 2, snr: 9, from_link: "serial COM-synthetic", version: null, fetched: false, wall: Date.now(), seq: 999999, t: 0 }); render(); true`); await sleep(300);
  const viaSyn = await js(`document.querySelector("#mail-table .ds-row small")?.textContent`);
  check(/Arrived via radio, 2 hops, signal 9 dB/.test(viaSyn || ""), "SYNTHETIC stored event: the row shows kind, hops and signal: " + viaSyn);
  check(!/COM-synthetic/.test(await js(`document.querySelector("#mail-table").innerText`)), "the link's own label stays hidden without Advanced");
  await js(`events.pop(); render(); true`);
  check(await js(`getComputedStyle(document.querySelector("#mail-table .ds-row small.ds-adv-only")).display === "none"`), "recipient address and copies are under Advanced");
  await shot("post-1400-light");
  await seg("post", "act");
  check(await js(`document.querySelectorAll("#mail-recent .ds-row").length >= 1`), "recently stored letters listed: " + await js(`document.querySelectorAll("#mail-recent .ds-row").length`));
  check(/Link not known|Arrived via|Received from another post office|Written on this server/.test(await js(`document.querySelector("#mail-recent .ds-row small")?.textContent`) || ""), "each stored letter says where it came from, or that it is not known");
  check(!(await js(`/\\d+\\.\\d+\\.\\d+\\.\\d+/.test(document.querySelector("#mail-recent").innerText.replace(/v?\\d+\\.\\d+\\.\\d+(?!\\.)/g, ""))`)), "no IP address is shown without Advanced");
  check(await js(`document.getElementById("mail-ops").innerHTML.length > 0`), "operations area present: " + await js(`document.querySelectorAll("#mail-ops .ds-row").length`) + " rows");
  await shot("post-activity-1400-light");
  await seg("post", "wait");

  // ---------- Må:rse radio ----------
  console.log("Radio");
  await goPage("radio");
  check(await head("Må:rse radio", "Radios and gateways"), "page head: Radios and gateways, Må:rse radio");
  check(await js(`document.querySelector("#modems .ds-empty") !== null && document.querySelector("#modems .ds-empty h3").textContent.includes("No LoRa modem")`), "no modem: an honest empty state (real data)");
  await shot("radio-empty-1400-light");
  await synOn(false);
  console.log("  (the next checks use SYNTHETIC modem and neighbour data)");
  check(await js(`document.querySelector("#modems .ds-hero .ds-big") !== null && document.querySelector("#modems .ds-chip")?.textContent.includes("Radio working")`), "modem: status hero with a state in words: " + await js(`document.querySelector("#modems .ds-chip")?.textContent`) + " / " + await js(`document.querySelector("#modems .ds-big")?.textContent`));
  check((await inked("mCOMsynthetic-a")) > 300 && (await inked("mCOMsynthetic-b")) > 300, "the two modem graphs are drawn");
  check(await js(`getComputedStyle(document.querySelector("#modems .ds-adv-only")).display === "none"`), "all counters are under Advanced");
  await shot("radio-1400-light");
  await seg("radio", "signal");
  check((await inked("c-snr")) > 300 && (await inked("c-size")) > 300 && (await inked("c-snr-t")) > 300, "signal tab: three graphs drawn");
  await shot("radio-signal-1400-light");
  await seg("radio", "nb");
  check(await js(`document.querySelectorAll("#nb-table .ds-row").length === 2`), "neighbours as rows: 2");
  await js(`(() => { const s = document.getElementById("nb-sort"); s.value = "count"; s.dispatchEvent(new Event("change")); return true; })()`); await sleep(300);
  check(await js(`document.querySelector("#nb-table .ds-row").textContent.includes("220")`), "the neighbours can be sorted (by packets)");
  await shot("radio-nb-1400-light");
  await synOff();

  // ---------- Firmware ----------
  console.log("Firmware");
  await goPage("firmware"); await until(`document.querySelector("#fw-hero .ds-big") !== null`, "firmware hero", 8000);
  check(await head("Firmware", "Radios and gateways"), "page head: Radios and gateways, Firmware");
  check(await js(`document.querySelector('a[href="#meshcore"]') !== null && document.querySelector('[data-page="firmware"] .ds-banner').textContent.includes("MeshCore gateways")`), "the pointer to MeshCore gateways is kept");
  check(await js(`document.querySelector("#fw-body .ds-empty") !== null`), "no radio attached: an honest empty state (real data): " + await js(`document.querySelector("#fw-hero .ds-chip")?.textContent`));
  await shot("firmware-empty-1400-light");
  await synOn(true); await js(`PAGE_HOOKS.firmware.onShow(); true`); await until(`document.querySelectorAll("#fw-body .ds-row").length === 2`, "synthetic radios", 8000);
  console.log("  (the next checks use SYNTHETIC radios; the update is not sent)");
  check(await js(`document.querySelector("#fw-hero .ds-chip")?.textContent.includes("Testing")`), "hero state in words: " + await js(`document.querySelector("#fw-hero .ds-chip")?.textContent`));
  check(await js(`document.querySelectorAll('#fw-body [data-fw="update"]').length === 1 && document.querySelectorAll('#fw-body [data-fw="keep"]').length === 1`), "an update button and Keep for the radio on trial");
  await shot("firmware-1400-light");
  await click('#fw-body [data-fw="update"]'); await sleep(300);
  check(await js(`document.getElementById("ds-confirm")?.open === true && document.getElementById("ds-confirm-yes").classList.contains("primary")`), "the update asks first (a plain confirm, not red)");
  await click("#ds-confirm-no"); await sleep(200);
  check(await js(`window.__syn.fwPosts.length === 0`), "Cancel sends nothing");
  await synOff(); await js(`PAGE_HOOKS.firmware.onShow(); true`);

  // ---------- Pages ----------
  console.log("Pages");
  await goPage("pages");
  check(await head("Pages", "Mail and pages"), "page head: Mail and pages, Pages");
  check(await js(`document.querySelector("#pg-hero .ds-big") !== null && document.querySelector("#pg-hero .ds-chip") !== null`), "status hero: " + await js(`document.querySelector("#pg-hero .ds-chip")?.textContent`));
  console.log("  real page list: " + await js(`JSON.stringify((T.pages || []).map(p => p.path))`));
  check(await js(`(T.pages || []).length > 0 ? document.querySelectorAll("#pg-table .ds-row").length === T.pages.length : document.querySelector("#pg-table .ds-empty") !== null`), "the page list shows what the server really read (or an honest empty state)");
  await shot("pages-empty-1400-light");
  await synOn(false);
  console.log("  (the next checks use SYNTHETIC page loads)");
  check(await js(`document.querySelectorAll("#pg-table .ds-row").length === 3 && document.querySelectorAll("#pg-hours i").length === 48`), "pages as rows and 48 hour bars");
  await js(`(() => { const s = document.getElementById("pg-sort"); s.value = "name"; s.dispatchEvent(new Event("change")); return true; })()`); await sleep(300);
  check(await js(`[...document.querySelectorAll("#pg-table .ds-row .mono")].map(e => e.textContent).join() === "cat.png,index.mu,news/today.mu"`), "the pages can be sorted (by name)");
  await js(`(() => { const s = document.getElementById("pg-sort"); s.value = "served"; s.dispatchEvent(new Event("change")); return true; })()`); await sleep(300);
  await shot("pages-1400-light");
  await synOff();
  await seg("pages", "files");
  await js(`PAGE_HOOKS.pages.onShow(); true`); await sleep(500);
  await click("#pg-new"); await sleep(300);
  check(await js(`document.getElementById("ds-confirm")?.open === true && !!document.getElementById("ds-cf-name")`), "New page asks for a name in a dialog");
  await typeInto("#ds-cf-name", "radiotest"); await click("#ds-confirm-yes");
  await until(`document.querySelector("#pg-editor textarea") !== null`, "the editor opens", 8000);
  check(await js(`document.querySelectorAll("#pg-files .ds-rd-file").length >= 1 && document.getElementById("pg-ed-title").textContent.includes("radiotest.mu")`), "the new page is listed and open in the editor");
  await js(`(() => { const t = document.querySelector("#pg-editor textarea"); t.value += "\\nHello from the test."; t.dispatchEvent(new Event("input")); return true; })()`);
  await click("#pg-editor .ds-btn.primary"); await sleep(600);
  check(await js(`document.getElementById("pg-msg").textContent.startsWith("Saved")`), "Save works: " + await js(`document.getElementById("pg-msg").textContent`));
  check(await js(`(async () => (await (await fetch("/api/pages/file?path=radiotest.mu", { credentials: "same-origin" })).text()).includes("Hello from the test."))()`), "the saved text is on the server");
  await shot("pages-files-1400-light");
  await click('#pg-files [data-del="radiotest.mu"]'); await sleep(300);
  check(await js(`document.getElementById("ds-confirm")?.open === true && document.getElementById("ds-confirm-yes").classList.contains("danger")`), "Delete asks in a red confirm that names the file: " + await js(`document.querySelector("#ds-confirm-title")?.textContent`));
  await click("#ds-confirm-no"); await sleep(200);
  check(await js(`!!document.querySelector('#pg-files [data-file="radiotest.mu"]')`), "Cancel keeps the page");
  await click('#pg-files [data-del="radiotest.mu"]'); await sleep(300); await click("#ds-confirm-yes"); await sleep(800);
  check(await js(`!document.querySelector('#pg-files [data-file="radiotest.mu"]')`), "after the red confirm the page is deleted");
  await seg("pages", "set"); await sleep(300);
  check(await js(`document.querySelectorAll("#pages-settings input, #pages-settings select, #pages-settings textarea").length >= 3`), "page server settings listed: " + await js(`document.querySelectorAll("#pages-settings input, #pages-settings select, #pages-settings textarea").length`));
  await shot("pages-settings-1400-light");
  await click("#pages-save"); await sleep(300);
  check(await js(`document.getElementById("ds-confirm")?.open === true && document.getElementById("ds-confirm-title").textContent.includes("restart")`), "Save and restart asks first");
  await click("#ds-confirm-no"); await sleep(200);
  check(await js(`!document.getElementById("settings-msg").textContent.includes("Saving")`), "Cancel does not save or restart");
  await seg("pages", "over");

  // ---------- Advanced ----------
  console.log("Advanced and time range");
  await goPage("post");
  await js(`document.body.dataset.adv = "1"; document.getElementById("ds-adv").checked = true; document.getElementById("ds-adv").dispatchEvent(new Event("change")); true`); await sleep(500);
  check(await js(`getComputedStyle(document.querySelector("#mail-table .ds-row small.ds-adv-only")).display !== "none"`), "Advanced shows the raw address and copies of a waiting recipient");
  await js(`document.body.dataset.adv = "0"; document.getElementById("ds-adv").checked = false; document.getElementById("ds-adv").dispatchEvent(new Event("change")); true`);
  await goPage("radio"); await seg("radio", "signal"); await synOn(false);
  console.log("  signal graph before: " + await inked("c-snr-t") + " range " + await js(`range`));
  await js(`document.querySelector('#ds-range button:nth-child(1)')?.click(); true`); await sleep(500);
  console.log("  after: " + await inked("c-snr-t") + " range " + await js(`range`) + " snr minutes " + await js(`T.minutes.filter(m => m.snr_n).length + "/" + T.minutes.length + " seg " + DS.segSel.radio + " display " + document.getElementById("c-snr-t").style.display`));
  check((await inked("c-snr-t")) > 0, "the signal graph follows the time range (still drawn after a change)");
  await js(`document.querySelector('#ds-range button:nth-child(3)')?.click(); true`); await sleep(300);
  await js(`setBackbones([{ id: "local", name: "this", state: "ok" }, { id: "other", name: "Other", state: "ok" }], "other"); document.dispatchEvent(new CustomEvent("ds-backbone", { detail: { id: "other" } })); true`); await sleep(400);
  check(await js(`document.querySelector('.page[data-page="radio"] .ds-lo .ds-empty') !== null && document.getElementById("rd-scope").offsetParent === null`), "another backbone picked: the radio page shows none of this server's numbers");
  await js(`setBackbones([{ id: "local", name: location.hostname, state: "ok" }], "local"); document.dispatchEvent(new CustomEvent("ds-backbone", { detail: { id: "local" } })); true`); await sleep(300);
  await seg("radio", "modem");
  await synOff();

  // ---------- delivered: the post office is empty again ----------
  console.log("Delivery");
  startHost("b", P.b); await waitHttp(P.b, "host b again"); const cb2 = new Client(P.b); await cb2.open(); clients.push(cb2);
  await goPage("post"); await seg("post", "wait");
  await until(`S && S.mailbox.length === 0`, "the letter being delivered", 40000);
  await sleep(1500);
  check(await js(`document.querySelector("#mail-hero .ds-big")?.textContent === "0" && document.querySelector("#mail-table .ds-empty") !== null`), "after the receiver came back the post office is empty: " + await js(`document.querySelector("#mail-hero .ds-chip")?.textContent`));
  await shot("post-empty-1400-light");

  // ---------- fit and screenshots: 1400 and 360, light and dark ----------
  console.log("Fit and screenshots");
  const VIEWS = [["radio", "modem"], ["radio", "signal"], ["radio", "nb"], ["firmware"], ["post", "wait"], ["post", "act"], ["pages", "over"], ["pages", "files"], ["pages", "set"]];
  for (const [w, h] of [[1400, 1100], [360, 800]]) {
    await view(w, h);
    for (const dk of [false, true]) {
      await dark(dk);
      await synOn(true);
      for (const [p, sgm] of VIEWS) {
        if (sgm) await js(`DS.segSel[${JSON.stringify(p)}] = ${JSON.stringify(sgm)}; true`);
        await goPage(p); await js(`scrollTo(0, 0); true`); await sleep(300);
        check(!(await overflow()), `${p}${sgm ? "/" + sgm : ""} at ${w} px ${dk ? "dark" : "light"}: no sideways scroll`);
        if (w === 360 && !dk) { const sm2 = await small(p); check(sm2.length === 0, `${p}${sgm ? "/" + sgm : ""} at 360 px: targets at least 48 px` + (sm2.length ? ": " + sm2.join(", ") : "")); }
        await shot(`${p}${sgm ? "-" + sgm : ""}-${w}-${dk ? "dark" : "light"}`);
      }
      await synOff();
    }
  }
  await view(1400, 900); await dark(false);

  // ---------- Danish: the same views, to read the texts and check that longer words still fit ----------
  console.log("Danish");
  await js(`I18N.setLanguage("da").then(() => true)`); await js(`I18N.ready.then(() => true)`); await sleep(800);
  await until(`typeof RD !== "undefined" && !!T`, "the page after the language change", 25000);
  if (!(await js(`!!window.__synData`))) await js(SYNTHETIC);
  for (const [w, h] of [[1400, 1100], [360, 800]]) {
    await view(w, h); await synOn(true);
    for (const [p, sgm] of VIEWS) {
      if (sgm) await js(`DS.segSel[${JSON.stringify(p)}] = ${JSON.stringify(sgm)}; true`);
      await goPage(p); await js(`scrollTo(0, 0); true`); await sleep(400);
      check(!(await overflow()), `${p}${sgm ? "/" + sgm : ""} at ${w} px Danish: no sideways scroll`);
      await shot(`da-${p}${sgm ? "-" + sgm : ""}-${w}`);
    }
    await synOff();
  }
  check(await js(`document.getElementById("ds-title").textContent !== "Pages" || document.getElementById("ds-eyebrow").textContent !== "Mail and pages"`), "the page head is in Danish: " + await js(`document.getElementById("ds-eyebrow").textContent`));
  await js(`I18N.setLanguage("en").then(() => true)`); await sleep(500); await view(1400, 900);

  // ---------- the server stops answering ----------
  console.log("Server not answering");
  await goPage("pages");
  const before = await js(`document.querySelector("#pg-hero .ds-big")?.textContent`);
  stop("hub");
  await until(`!document.getElementById("ds-offline").hidden`, "the offline banner", 40000);
  check(await js(`document.querySelector("#pg-hero .ds-big")?.textContent`) === before, "the last values stay while the server is silent (not zeros): " + before);
  await goPage("firmware"); await until(`document.querySelector("#fw-hero .ds-chip")?.textContent.includes("Not answering")`, "the Firmware hero state", 20000);
  check(await js(`document.querySelector("#fw-hero .ds-chip.bad") !== null && document.querySelector("#fw-hero .ds-big") !== null`), "the Firmware page says it is not answering and keeps its numbers");
  await shot("firmware-offline-1400-light");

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

