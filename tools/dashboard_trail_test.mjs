// The Trail page of the server dashboard (tracker step 2) in a real browser (headless Edge/Chrome) against a real,
// locally started maarse-server with generated traffic from two maarse-host processes, one of which is away while a
// message is sent (post office). A few old lines are synthetic (marked below).
//
//   node tools/dashboard_trail_test.mjs <maarse-server exe> <maarse-host exe> [screenshot folder]
//
// Everything runs on its own ports in a fresh temp data folder; only the processes started here are stopped.
// Checks: the search and its answer; step-up (the 403 is faked once, the code is real); IP shortening; 24 h and 14 days;
// 48 px targets and no sideways scroll at 1400 and 360 px; light, dark, Danish; a person without the Personal data row.
import { spawn, spawnSync } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, writeFileSync } from "node:fs";
import { createHmac } from "node:crypto";
import { tmpdir } from "node:os";
import { join } from "node:path";

const [serverExe, hostExe, shots] = process.argv.slice(2);
if (!serverExe || !hostExe) { console.error("Usage: node tools/dashboard_trail_test.mjs <maarse-server exe> <maarse-host exe> [screenshot folder]"); process.exit(2); }
const browser = [process.env.BROWSER, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome", "/usr/bin/microsoft-edge"].filter(Boolean).find((b) => existsSync(b));
if (!browser) { console.log("SKIPPED: no Edge/Chrome/Chromium found (set BROWSER=<path>)"); process.exit(0); }
if (shots) mkdirSync(shots, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let failed = false, secret = "", usedStep = 0;
const ok = (m) => console.log("  OK  " + m);
const bad = (m) => { failed = true; console.log("  FAIL " + m); };
const check = (c, m) => (c ? ok(m) : bad(m));

// ---------- processes: a hub and two hosts ----------
const tmp = mkdtempSync(join(tmpdir(), "maarse-trail-"));
const base0 = 7600 + Math.floor(Math.random() * 200) * 3, P = { http: base0, listen: base0 + 1, a: base0 + 2, b: base0 + 3 };
const procs = new Map();
const PASSWORD = "testpass123";
const launch = (name, exe, args) => { const p = spawn(exe, args, { stdio: "ignore", env: { ...process.env, MAARSE_DEPOSIT_AFTER_S: "3" } }); procs.set(name, p); return p; };
const stop = (name) => { const p = procs.get(name); if (p) { p.kill(); procs.delete(name); } };
const hubAddr = `127.0.0.1:${P.listen}`;
spawnSync(serverExe, ["--set-admin-password", PASSWORD, "--data", join(tmp, "hub")], { stdio: "ignore" });
const startHub = () => launch("hub", serverExe, ["--data", join(tmp, "hub"), "--http", `127.0.0.1:${P.http}`, "--listen", hubAddr, "--public-addr", hubAddr, "--dht-allow-private", hubAddr]);
const startHost = (name, http) => launch(name, hostExe, ["--no-browser", "--no-observe", "--data", join(tmp, name), "--http", `127.0.0.1:${http}`, "--listen", "off", "--peer", hubAddr]);

// SYNTHETIC: a few old lines written before the hub starts, so that the 14 day view and the shortening of a public
// IP address can be checked (a real run cannot produce yesterday's traffic or a public address).
const OLD = "7a1e5c02aabbccddeeff001122334455", FULL_IP = "92.43.75.48", OLDPID = "00000000deadbeef";
const dayFile = (ms) => "trail-" + new Date(ms).toISOString().slice(0, 10).replace(/-/g, "") + ".jsonl";
const seedAt = Date.now() - 3 * 86400000;
mkdirSync(join(tmp, "hub"), { recursive: true });
writeFileSync(join(tmp, "hub", dayFile(seedAt)), [0, 1, 2].map((i) => JSON.stringify({ w: seedAt + i * 60000, k: "mail", op: "stored", r: OLD, pid: OLDPID, l: `tcp in ${FULL_IP}:5131`, lk: "internet", h: 1, v: "0.9.51" })).join("\n") + "\n");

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
  secret = begin.j.secret; if (!secret) throw new Error("no 2FA secret: " + JSON.stringify(begin.j));
  const now = Math.floor(Date.now() / 30000);
  const conf = await call("/api/account/2fa/confirm", { code: totp(secret, now) }, a.cookie);
  if (!conf.j.recovery_codes) throw new Error("2FA confirm failed: " + JSON.stringify(conf.j));
  await call("/api/auth/logout", {}, a.cookie);
  a = await call("/api/auth/login", { login: "owner", password: PASSWORD });
  if (a.j.step !== "code") throw new Error("expected the code step: " + JSON.stringify(a.j));
  for (const d of [1, 2, 0, -1]) { const c = await call("/api/auth/code", { ticket: a.j.ticket, code: totp(secret, now + d), remember: false }); if (c.j.step === "done" && c.cookie) { usedStep = now + d; return c.cookie; } a = await call("/api/auth/login", { login: "owner", password: PASSWORD }); }
  throw new Error("the two-step code was not accepted");
}

// ---------- the browser ----------
const bport = 9521 + Math.floor(Math.random() * 40);
const btmp = mkdtempSync(join(tmpdir(), "maarse-trail-b-"));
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
  const text = (sel) => js(`document.querySelector(${JSON.stringify(sel)})?.textContent || ""`);
  const dark = (on) => js(`document.documentElement.dataset.theme = ${JSON.stringify(on ? "dark" : "light")}; true`);
  const goPage = async (p) => { await js(`show(${JSON.stringify(p)}); true`); await sleep(500); };
  const overflow = () => js(`document.documentElement.scrollWidth > innerWidth + 1`);
  const small = () => js(`(() => { const out = []; for (const e of document.querySelectorAll('.page.on button, .page.on input[type=search], .page.on summary')) { const r = e.getBoundingClientRect(); if (!r.width || !r.height) continue; if (e.closest('.leaflet-container')) continue; if (r.height < 47.5) out.push((e.id || e.className || e.tagName) + ":" + Math.round(r.height)); } return out.slice(0, 6); })()`);
  const search = async (q) => {
    await js(`(() => { const e = document.getElementById("tl-q"); e.value = ${JSON.stringify(q)}; document.getElementById("tl-go").click(); return true; })()`);
    await until(`!document.getElementById("tl-go").disabled && (!document.getElementById("tl-result").hidden || /Nothing found|did not work|Intet/.test(document.getElementById("tl-state").textContent))`, "the answer for " + q);
    await sleep(200);
  };

  await cdp("Network.enable"); await cdp("Page.enable"); await cdp("Runtime.enable");
  await cdp("Network.setCookie", { name: "maarse_session", value: cookie, url: base });
  await cdp("Emulation.setEmulatedMedia", { features: [{ name: "prefers-reduced-motion", value: "reduce" }] });
  const boot = await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang','en'); localStorage.removeItem('maarse.ds.adv'); } catch {} true" });
  await view(1400, 900);
  await cdp("Page.navigate", { url: base + "/#trail" });
  await until(`typeof TL === "object"`, "the script");
  await dark(false);
  await until(`typeof TL === "object" && !!T`, "the page script", 25000);
  await sleep(1000);

  // ---------- the empty page ----------
  console.log("Start");
  check(await js(`document.getElementById("ds-title").textContent === "Trail" && document.getElementById("ds-eyebrow").textContent === "Traffic"`), "opening #trail directly: page head Traffic, Trail");
  check((await text("#tl-state")).includes("Search the trail"), "nothing is read before a search is made");
  check(await js(`getComputedStyle(document.getElementById("ds-range")).display === "none"`), "the top bar's time range is hidden here (the page has its own span)");
  await shot("trail-empty-1400-light");

  // ---------- the step-up: the first request is answered with 403 step_up_required by a wrapper, the code is real ----------
  console.log("Step-up");
  await js(`(() => { const real = window.fetch.bind(window); let once = true; window.fetch = (u, o) => { if (once && String(u).startsWith("/api/trail/search")) { once = false; return Promise.resolve(new Response(JSON.stringify({ code: "step_up_required" }), { status: 403 })); } return real(u, o); }; return true; })()`);
  const A = addrB.toString("hex");
  await js(`(() => { document.getElementById("tl-q").value = ${JSON.stringify(A)}; document.getElementById("tl-go").click(); return true; })()`);
  await until(`document.querySelector("#ds-confirm")?.open === true`, "the code dialog");
  check((await text("#ds-confirm")).includes("Type a code"), "a stale code opens the code dialog");
  await click("#ds-confirm-no"); await sleep(400);
  check((await text("#tl-state")).includes("A fresh code is needed") && await js(`document.getElementById("tl-result").hidden`), "cancelled: the page says a code is needed and shows no answer");
  await shot("trail-stepup-1400-light");
  await js(`(() => { const real = window.fetch.bind(window); let once = true; window.fetch = (u, o) => { if (once && String(u).startsWith("/api/trail/search")) { once = false; return Promise.resolve(new Response(JSON.stringify({ code: "step_up_required" }), { status: 403 })); } return real(u, o); }; return true; })()`);
  await click("#tl-code");
  await until(`document.querySelector("#ds-confirm")?.open === true`, "the code dialog again");
  // A code is good once and the login used one: wait until the server takes a newer one (at most a minute).
  while (Math.floor(Date.now() / 30000) < usedStep) await sleep(1000);
  const code = totp(secret, usedStep + 1);
  await js(`(() => { document.getElementById("ds-cf-code").value = ${JSON.stringify(code)}; document.getElementById("ds-confirm-yes").click(); return true; })()`);
  if (!await until(`!document.getElementById("tl-result").hidden`, "the answer after the code"))
    console.log("  state: " + await text("#tl-state") + " | dialog: " + (await js(`document.querySelector("#ds-confirm")?.open ? document.querySelector("#ds-confirm").textContent : "closed"`)));
  check(await js(`!document.getElementById("tl-result").hidden`), "after a real code the search is repeated and answered");

  // ---------- the answer for the receiver of the post office letter (real traffic) ----------
  console.log("Answer (real traffic)");
  check(await js(`+document.querySelector("#tl-hero .ds-big")?.textContent === [...document.querySelectorAll("#tl-who .ds-val small")].reduce((n, e) => n + parseInt(e.textContent, 10), 0) && +document.querySelector("#tl-hero .ds-big").textContent > 0`), "hero counts arrivals, the same as the link rows: " + await text("#tl-hero .ds-big") + " times, " + await text("#tl-hero .ds-chip"));
  const who = await js(`document.querySelectorAll("#tl-who .ds-row").length`);
  check(who > 0, "who handed it in: " + who + " link rows; first: " + (await text("#tl-who .ds-row")).slice(0, 140));
  check(await js(`document.querySelectorAll("#tl-often .ds-tl-bars i").length === 24 && [...document.querySelectorAll("#tl-often .ds-tl-bars i")].some(i => parseFloat(i.style.height) > 0)`), "24 hourly bars, at least one filled");
  check((await text("#tl-where")).includes("Came in over"), "where: " + (await text("#tl-where")).slice(0, 140));
  check((await text("#tl-wait")).includes("Route searches"), "waiting now is listed");
  const crumbs = await js(`[...document.querySelectorAll("#tl-crumbs .ds-row b")].map(b => b.textContent)`);
  check(crumbs.includes("Letter stored for later"), "breadcrumbs show the stored letter: " + [...new Set(crumbs)].join(" | "));
  check(crumbs.some((c) => c === "Post office packet came in"), "and the deposit packet that carried it");
  const stored = await js(`[...document.querySelectorAll("#tl-crumbs .ds-row")].filter(r => /Letter stored|handed in again/.test(r.textContent)).map(r => r.textContent)`);
  check(stored.length > 0 && stored.every((s) => !s.includes("not recorded")), "every stored letter (real traffic) says where it came from: " + stored.join(" / ").slice(0, 300));
  check(await js(`document.getElementById("tl-map").hidden`), "no map for a node without a position");
  await shot("trail-answer-1400-light");
  await js(`[...document.querySelectorAll("#tl-crumbs .ds-row")].find(r => r.textContent.includes("Letter stored")).click(); true`); await sleep(200);
  check(await js(`document.querySelector("#tl-detail dl") !== null && !document.querySelector("#tl-detail details").open`), "a click shows the event; the raw data stays behind Details");
  await js(`document.querySelector("#tl-detail details summary").click(); true`); await sleep(200);
  check((await text("#tl-detail details")).includes(A), "Details shows the full address and packet id");
  await shot("trail-detail-1400-light");
  await click('#tl-detail [data-act="close"]'); await sleep(150);
  check(await js(`document.querySelector("#tl-detail .ds-empty") !== null`), "Close empties the panel");
  check((await text("#tl-recent")).includes(A), "the search is listed under recent searches");

  // ---------- the synthetic old lines: span, IP shortening ----------
  console.log("Span and addresses (synthetic old lines)");
  await search("7a1e5c02");
  check((await text("#tl-state")).includes("Nothing found"), "three days old: not in the last 24 hours");
  await click('#tl-span [data-seg="14d"]');
  await until(`!document.getElementById("tl-result").hidden`, "the 14 day answer");
  check(await js(`document.querySelectorAll("#tl-often .ds-tl-bars i").length === 14`), "14 daily bars");
  const lists = await js(`["tl-who", "tl-crumbs", "tl-where", "tl-hero"].map(i => document.getElementById(i).textContent).join(" ")`);
  check(lists.includes("92.43.75.x") && !lists.includes(FULL_IP), "lists show the public address shortened");
  await js(`document.querySelector("#tl-crumbs .ds-row").click(); true`); await sleep(200);
  check(!(await js(`document.querySelector("#tl-detail > dl").textContent`)).includes(FULL_IP), "the plain part of the detail is shortened too");
  check((await text("#tl-detail details")).includes(FULL_IP), "the full address is in Details only");
  await shot("trail-14d-1400-light");
  await search("92.43.75");
  check(await js(`!document.getElementById("tl-result").hidden`), "searching an IP address finds its traffic");
  check(!(await js(`localStorage.getItem("maarse.ds.trail.recent") || ""`)).includes("92.43"), "an IP search is not kept in the browser");
  await search("zzzz-nothing");
  check((await text("#tl-state")).includes("Nothing found") && await js(`document.getElementById("tl-result").hidden`), "no match: a plain empty state");
  await search("");
  check(await js(`!document.getElementById("tl-result").hidden && document.getElementById("tl-wait-card").hidden`), "an empty box shows all traffic, without the waiting card");
  await click("#tl-recent [data-forget]"); await sleep(150);
  check(await js(`document.getElementById("tl-recent").textContent === ""`), "recent searches can be forgotten");

  // ---------- fit and screenshots ----------
  console.log("Fit, 48 px, screenshots");
  await click('#tl-span [data-seg="24h"]'); await sleep(300);
  for (const [w, h] of [[1400, 1100], [360, 800]]) {
    await view(w, h);
    for (const dk of [false, true]) {
      await dark(dk); await search(A);
      await js(`[...document.querySelectorAll("#tl-crumbs .ds-row")].find(r => r.textContent.includes("Letter stored"))?.click(); scrollTo(0, 0); true`); await sleep(300);
      check(!(await overflow()), `${w} px ${dk ? "dark" : "light"}: no sideways scroll`);
      const sm = await small(); check(sm.length === 0, `${w} px ${dk ? "dark" : "light"}: targets at least 48 px` + (sm.length ? ": " + sm.join(", ") : ""));
      await shot(`trail-${w}-${dk ? "dark" : "light"}`);
    }
  }

  // ---------- Danish ----------
  console.log("Danish");
  await dark(false); await cdp("Page.removeScriptToEvaluateOnNewDocument", { identifier: boot.result.identifier });
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang','da'); } catch {} true" });
  for (const [w, h] of [[1400, 1100], [360, 800]]) {
    await view(w, h);
    await cdp("Page.navigate", { url: base + "/?l=" + w + "#trail" });
    await until(`typeof TL === "object" && !!T && document.getElementById("ds-title").textContent === "Spor"`, "the Danish page", 25000);
    await sleep(800); await search(A);
    const da = await js(`document.querySelector('.page[data-page="trail"]').innerText`);
    const english = da.match(/Who handed|How often|came in|sent on|Waiting now|Breadcrumbs|Came in over|Route searches|times|first |latest |Letter stored|Recent searches|link handed|Events per|not recorded|address |Last 24/g);
    check(!english, `${w} px: no English text left on the Danish page` + (english ? ": " + [...new Set(english)].join(", ") : ""));
    check(!(await overflow()), `${w} px Danish: no sideways scroll`);
    await shot(`trail-${w}-da`);
  }

  // ---------- Clear the trail ----------
  console.log("Clear the trail");
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang','en'); } catch {} true" });
  await view(360, 800);
  await cdp("Page.navigate", { url: base + "/?c=1#trail" });
  await until(`typeof TL === "object" && !!T && !document.getElementById("tl-clear-card").hidden`, "the Clear the trail card for the Owner", 25000);
  await sleep(500); await search(A);
  check((await small()).length === 0 && !(await overflow()), "360 px: the red button is at least 48 px, no sideways scroll");
  const days = () => readdirSync(join(tmp, "hub")).filter((f) => f.startsWith("trail-"));
  const oldFile = dayFile(seedAt);
  check(days().includes(oldFile), "before: the trail files are on disk: " + days().join(", "));
  await click("#tl-clear"); await until(`document.querySelector("#ds-confirm")?.open === true`, "the confirm dialog");
  const dlg = await text("#ds-confirm");
  check(dlg.includes("Clear the trail?") && dlg.includes("whole trail") && dlg.includes("cannot be undone"), "the dialog names what is removed and the consequence");
  check(await js(`[...document.querySelectorAll("#ds-confirm button")].every(b => { const r = b.getBoundingClientRect(); return r.bottom <= innerHeight && r.height >= 47.5; })`), "both dialog buttons are on screen and 48 px");
  await shot("trail-clear-dialog-360");
  await click("#ds-confirm-no"); await sleep(300);
  check(days().includes(oldFile) && await js(`!document.getElementById("tl-result").hidden`), "cancelled: nothing removed");
  await click("#tl-clear"); await until(`document.querySelector("#ds-confirm")?.open === true`, "the confirm dialog again");
  const clearedAt = Date.now();
  await click("#ds-confirm-yes");
  await until(`/Cleared\./.test(document.getElementById("tl-clear-msg").textContent)`, "the answer to clearing");
  check(true, "answer: " + await text("#tl-clear-msg"));
  check(!days().includes(oldFile), "the old day file is gone; left: " + (days().join(", ") || "none"));
  check(await js(`document.getElementById("tl-result").hidden && document.getElementById("tl-recent").textContent === ""`), "the old answer and the recent searches are gone");
  await shot("trail-cleared-360");
  await click('#tl-span [data-seg="14d"]'); await search("7a1e5c02");
  check((await text("#tl-state")).includes("Nothing found"), "the old lines are not found any more");
  // The answer itself: hidden lists keep their old text. New traffic of the running hosts may be there.
  const after = await (await fetch(base + "/api/trail/search?q=" + A + "&since=14d", { headers: { Cookie: "maarse_session=" + cookie } })).json();
  const older = after.events.filter((e) => e.w <= clearedAt);
  check(older.length === 0, "nothing from before the clearing, also not from the memory ring: " + older.length + " older, " + after.events.length + " new");
  const audit = readFileSync(join(tmp, "hub", "audit.jsonl"), "utf8").split("\n").filter((l) => l.includes("trail.clear"));
  check(audit.length === 1 && /"events":\d+/.test(audit[0]) && audit[0].includes('"owner"'), "one audit entry: " + audit[0]?.slice(0, 220));
  const bare = (c, origin) => fetch(base + "/api/trail/clear", { method: "POST", headers: { "Content-Type": "application/json", ...(c ? { Cookie: "maarse_session=" + c } : {}), ...(origin ? { Origin: origin } : {}) }, body: "{}" });
  check((await bare()).status === 401, "without a login: 401");
  check((await bare(cookie, "http://evil.example")).status === 403, "with a foreign Origin: 403");

  // ---------- a person without the Personal data row ----------
  console.log("No access");
  const post = (path, body, c) => fetch(base + path, { method: "POST", headers: { "Content-Type": "application/json", ...(c ? { Cookie: "maarse_session=" + c } : {}) }, body: JSON.stringify(body) });
  const made2 = await post("/api/access/people/create", { login: "vera", display: "Vera", password: "viewer-password-1", groups: ["viewer"] }, cookie);
  check(made2.status === 200, "a Viewer was made: " + made2.status);
  const vl = await post("/api/auth/login", { login: "vera", password: "viewer-password-1" });
  const vc = (vl.headers.get("set-cookie") || "").match(/maarse_session=([^;]+)/)?.[1];
  check(!!vc, "the Viewer can log in");
  check((await fetch(base + "/api/trail/clear", { method: "POST", headers: { "Content-Type": "application/json", Cookie: "maarse_session=" + vc }, body: "{}" })).status === 403, "the server refuses the Viewer to clear: 403");
  check((await fetch(base + "/api/trail/search?q=a", { headers: { Cookie: "maarse_session=" + vc } })).status === 403, "negative control: the server refuses the Viewer with 403");
  await cdp("Network.setCookie", { name: "maarse_session", value: vc, url: base });
  await view(1400, 900);
  await cdp("Page.navigate", { url: base + "/?v=1#trail" });
  await until(`typeof TL === "object" && /omfatter ikke|do not include/.test(document.getElementById("tl-state")?.textContent || "")`, "the no-access state", 25000);
  check(await js(`document.getElementById("tl-form").hidden && document.getElementById("tl-result").hidden && document.getElementById("tl-clear-card").hidden`), "no search box, no data and no clear button for a Viewer");
  await shot("trail-noaccess-1400-da");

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
