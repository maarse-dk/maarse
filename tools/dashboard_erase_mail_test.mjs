// "Erase waiting mail" on the Post office page of the server dashboard, in a real browser (headless Edge/Chrome)
// against a real, locally started maarse-server with two maarse-host processes linked to it. Two letters are left at
// the hub's post office while the receiver is offline. Checked: a person without the "Erase data" row is refused, an
// old 2FA code is not enough, the dialog names how much goes, the mailbox on disk is empty afterwards (also after a
// restart) and the audit log holds counts only. Test data only; no radio.
//
//   node tools/dashboard_erase_mail_test.mjs <maarse-server exe> <maarse-host exe> [screenshot folder]
// Everything runs on its own ports in a fresh temp data folder; only the processes started here are stopped.
// Requires Node 22+ (WebSocket).
import { spawn, spawnSync } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, statSync, writeFileSync } from "node:fs";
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
const tmp = mkdtempSync(join(tmpdir(), "maarse-erase-"));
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


function totp(secret, counter) {
  const A = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"; let bits = "";
  for (const ch of secret.replace(/[\s=]/g, "").toUpperCase()) bits += A.indexOf(ch).toString(2).padStart(5, "0");
  const key = Buffer.from(bits.match(/.{8}/g).map((b) => parseInt(b, 2)));
  const c = Buffer.alloc(8); c.writeBigUInt64BE(BigInt(counter));
  const h = createHmac("sha1", key).update(c).digest(), o = h[h.length - 1] & 15;
  return String(((h.readUInt32BE(o) & 0x7fffffff) % 1000000)).padStart(6, "0");
}
// ---------- signing in ----------
const base = `http://127.0.0.1:${P.http}`;
async function call(path, body, cookie, method = "POST") {
  const r = await fetch(base + path, { method, headers: { ...(body === undefined ? {} : { "Content-Type": "application/json" }), ...(cookie ? { Cookie: cookie } : {}) }, body: body === undefined ? undefined : JSON.stringify(body) });
  const set = Object.fromEntries(r.headers.getSetCookie().map((c) => c.split(";")[0].split(/=(.*)/s).slice(0, 2)));
  return { status: r.status, j: await r.json().catch(() => ({})), session: set.maarse_session && "maarse_session=" + set.maarse_session, trust: set.maarse_trust && "maarse_trust=" + set.maarse_trust };
}
const step = () => Math.floor(Date.now() / 30000);
let used = 0;
async function nextCode(secret) { while (step() + 1 <= used) await sleep(1000); used = Math.max(used + 1, step() - 1); return totp(secret, used); }
async function ownerSetUp() {
  const a = await call("/api/auth/login", { login: "owner", password: PASSWORD });
  if (a.j.step !== "setup") throw new Error("unexpected login answer " + JSON.stringify(a.j));
  const secret = (await call("/api/account/2fa/begin", {}, a.session)).j.secret;
  const conf = await call("/api/account/2fa/confirm", { code: await nextCode(secret) }, a.session);
  if (!conf.j.recovery_codes) throw new Error("2FA confirm failed: " + JSON.stringify(conf.j));
  return { secret, cookie: a.session };
}

// ---------- the browser ----------
const bport = 9521 + Math.floor(Math.random() * 40);
const btmp = mkdtempSync(join(tmpdir(), "maarse-erase-b-"));
const bproc = spawn(browser, ["--headless=new", "--disable-gpu", "--no-first-run", `--remote-debugging-port=${bport}`, "--user-data-dir=" + btmp, "about:blank"], { stdio: "ignore" });
let ws, id = 0; const pending = new Map(); const errors = [];
const clients = [];
try {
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
  startHub(); await waitHttp(P.http, "the hub");
  startHost("a", P.a); startHost("b", P.b); await waitHttp(P.a, "host a"); await waitHttp(P.b, "host b");
  const ca = new Client(P.a), cb = new Client(P.b); await ca.open(); await cb.open(); clients.push(ca, cb);
  const addrA = await ca.info(), addrB = await cb.info();
  await ca.heard(addrB); await cb.heard(addrA);
  for (const w of ["hello", "how is the weather"]) { await ca.send(addrB, w); await sleep(400); }
  await sleep(1500);
  cb.close(); stop("b"); await sleep(500);
  await ca.send(addrB, "while you were away"); await sleep(500); await ca.send(addrB, "are you there"); await sleep(5000);   // deposited at the hub (post office)
  ok("traffic generated: messages, and two letters left at the post office while the receiver is away");

  const letters = async (cookie) => ((await call("/api/debug/snapshot", undefined, cookie, "GET")).j.mailbox || []).reduce((n, m) => n + m.count, 0);
  const owner = await ownerSetUp();

  // ---------- refusals ----------
  console.log("Refusals");
  check((await call("/api/post-office/erase", {})).status === 401, "without a login: 401");
  const added = await call("/api/access/people/create", { login: "vera", password: "viewer-password-1", groups: ["viewer"] }, owner.cookie);
  check(added.status === 200, "a Viewer is made for the test: " + added.status);
  const vera = await call("/api/auth/login", { login: "vera", password: "viewer-password-1" });
  for (let i = 0; i < 40 && !(await letters(owner.cookie)); i++) await sleep(500);
  const before = await letters(owner.cookie);
  check(before === 2, "two letters wait at the post office: " + before);
  const no = await call("/api/post-office/erase", {}, vera.session);
  check(no.status === 403 && no.j.code === "forbidden", "a person without the Erase data row is refused: " + no.status + " " + no.j.code);
  check(await letters(owner.cookie) === before, "the letters are still there");

  // The Owner cannot use a remembered browser, and ten minutes is long to wait: the time of the last 2FA code in
  // the test server's own session file is moved back instead.
  stop("hub"); await sleep(800);
  const file = join(tmp, "hub", "dashboard-sessions.json"), sessions = JSON.parse(readFileSync(file, "utf-8"));
  for (const x of sessions) if (x.last_code) x.last_code -= 700;
  writeFileSync(file, JSON.stringify(sessions));
  startHub(); await waitHttp(P.http, "the hub again");
  const stale = { session: owner.cookie };
  for (let i = 0; i < 40 && !(await letters(owner.cookie)); i++) await sleep(500);
  const early = await call("/api/post-office/erase", {}, stale.session);
  check(early.status === 403 && early.j.code === "step_up_required", "with a 2FA code older than 10 minutes: " + early.status + " " + early.j.code);
  check(await letters(owner.cookie) === before, "the letters are still there");

  // ---------- the page ----------
  console.log("Page");
  const open = async (cookie, width, lang) => {
    await cdp("Network.clearBrowserCookies");
    const [name, value] = cookie.split("=");
    await cdp("Network.setCookie", { name, value, url: base });
    await cdp("Page.addScriptToEvaluateOnNewDocument", { source: `try { localStorage.setItem('maarse:lang','${lang}'); localStorage.removeItem('maarse.ds.adv'); } catch {} true` });
    await view(width, 800);
    await cdp("Page.navigate", { url: "about:blank" }); await cdp("Page.navigate", { url: base + "/#post" });
    await until(`typeof RD !== "undefined" && !!S && (S.mailbox || []).length > 0 && document.querySelectorAll("#mail-table .ds-row").length > 0`, "the Post office page", 25000);
    await sleep(800);
  };
  const shown = () => js(`document.getElementById("mail-erase").offsetParent !== null`);
  await cdp("Network.enable"); await cdp("Page.enable"); await cdp("Runtime.enable");
  await open(vera.session, 1400, "en");
  check(!(await shown()), "a Viewer is not offered the button");
  await open(stale.session, 360, "en");
  check(await shown(), "the Owner is offered the button");
  check(await js(`document.getElementById("mail-erase").getBoundingClientRect().height >= 47.5 && document.getElementById("mail-erase").classList.contains("danger")`), "red button, at least 48 px");
  check(!(await overflow()), "360 px: nothing overflows");
  await click("#mail-erase"); await until(`!!document.querySelector("#ds-confirm[open]")`, "the dialog");
  const text = await js(`document.querySelector("#ds-confirm").innerText`);
  check(/Letters that are erased: 2\. People they are for: 1\./.test(text) && /cannot be undone/.test(text), "the dialog names how much is erased and the consequence");
  await shot("erase-dialog-360");
  await click("#ds-confirm-no"); await sleep(500);
  check(await letters(owner.cookie) === before, "Cancel erases nothing");
  await click("#mail-erase"); await until(`!!document.querySelector("#ds-confirm[open]")`, "the dialog again");
  await click("#ds-confirm-yes");
  check(await until(`!!document.querySelector("#ds-confirm[open] #ds-cf-code")`, "the code dialog"), "a fresh 2FA code is asked for");
  check(await letters(owner.cookie) === before, "nothing is erased before the code");
  await typeInto("#ds-cf-code", await nextCode(owner.secret)); await click("#ds-confirm-yes");
  await until(`/Erased\./.test(document.getElementById("mail-msg").textContent)`, "the result");
  const result = await js(`document.getElementById("mail-msg").textContent`);
  check(/Letters: 2\. People: 1\./.test(result), "the page says what was erased: " + result);
  for (let i = 0; i < 40 && await letters(owner.cookie); i++) await sleep(500);
  check(await letters(owner.cookie) === 0, "no letter waits any more");
  check(await until(`document.querySelectorAll("#mail-table .ds-row").length === 0 && document.getElementById("mail-erase").offsetParent === null`, "the empty list"), "the list is empty and the button is gone");
  await shot("erased-360");
  check(statSync(join(tmp, "hub", "mailbox.bin")).size === 0, "mailbox.bin on disk is empty");

  // ---------- audit ----------
  console.log("Audit log");
  const audit = (await call("/api/audit?action=post_office", undefined, owner.cookie, "GET")).j;
  const entry = (audit.entries || [])[0] || {};
  check(entry.action === "post_office.erase" && entry.actor === "owner" && entry.outcome === "ok", "the erase is written: " + JSON.stringify([entry.action, entry.actor, entry.outcome]));
  check(entry.before?.letters === 2 && entry.before?.people === 1 && entry.before?.bytes > 0, "with counts: " + JSON.stringify(entry.before));
  check(!/away|hello|weather/.test(JSON.stringify(audit)), "and no contents");
  const denied = (await call("/api/audit?action=request.denied", undefined, owner.cookie, "GET")).j.entries || [];
  check(denied.some((e) => e.actor === "vera" && /post-office\/erase/.test(e.target)), "the refusal is written too");
  check((await call("/api/audit/verify", undefined, owner.cookie, "GET")).j.ok === true, "the audit chain verifies");

  console.log("Restart");
  stop("hub"); await sleep(800); startHub(); await waitHttp(P.http, "the hub again"); await sleep(2000);
  check(statSync(join(tmp, "hub", "mailbox.bin")).size === 0, "still empty after a restart");

  check(errors.length === 0, "no script errors" + (errors.length ? ": " + errors.slice(0, 3).join(" | ") : ""));
} catch (e) {
  bad(String(e.stack || e));
} finally {
  for (const c of clients) c.close();
  for (const n of [...procs.keys()]) stop(n);
  try { ws && ws.close(); } catch {}
  bproc.kill();
}
console.log(failed ? "FAILED" : "ok");
process.exit(failed ? 1 : 0);
