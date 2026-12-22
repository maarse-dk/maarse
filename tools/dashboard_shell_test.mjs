// The server dashboard's new shell (menu, top bar, shared parts, login with the code, 2FA guide) in a real browser
// (headless Edge/Chrome). It needs a running maarse-server for the data of the pages; the page itself is read
// from maarse-client/server.html on disk (so no rebuild is needed) by two small proxies started here:
//   * real proxy: every route is the real server's, with the session of the owner (the test logs in with password and
//     TOTP code, setting up two-step login the first time, like the other dashboard tests);
//   * accounts proxy: fakes /api/auth/* and /api/account/* (login name and password, the code 123456, recovery code
//     AAAA-BBBBB, a 2FA setup that hands out ten codes) to test the login page, the 2FA guide and the recovery screen.
//
//   node tools/dashboard_shell_test.mjs <http://127.0.0.1:port of a running maarse-server> <admin password> [screenshot folder]
//
// Use a fresh data folder (maarse-server --set-admin-password <password> --data <dir>, then start it).
//
// Checks: nine menu entries in the right order; every page (with Trail and Wardriving) reachable from the menu, its old ids
// still in the page, no script error; the sub-menu shows the pages of the open entry; the time range and its memory;
// the backbone picker (single entry now, a list when more are set); the phone drawer; 48 px targets of the shell;
// person menu (sound panel, appearance, advanced view); login in two steps with wrong password, wrong code,
// recovery code and log out; the 2FA guide in 5 steps (QR code decoded by OpenCV when python and cv2 exist), the
// recovery codes screen that cannot be closed before "saved" is ticked, new recovery codes behind a confirm dialog;
// dialogs bounded by the viewport with the pinned footer in view at a small height; Danish menu text.
// Requires Node 22+ (WebSocket).
import { spawn, spawnSync } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import http from "node:http";
import { createHmac } from "node:crypto";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import zlib from "node:zlib";

const [base, password, shots] = process.argv.slice(2);
if (!base || !password) { console.error("Usage: node tools/dashboard_shell_test.mjs <base url of a running maarse-server> <admin password> [screenshot folder]"); process.exit(2); }
const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const browser = [process.env.BROWSER, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome", "/usr/bin/microsoft-edge"].filter(Boolean).find((b) => existsSync(b));
if (!browser) { console.log("SKIPPED: no Edge/Chrome/Chromium found (set BROWSER=<path>)"); process.exit(0); }
if (shots) mkdirSync(shots, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let failed = false;
const ok = (m) => console.log("  OK  " + m);
const bad = (m) => { failed = true; console.log("  FAIL " + m); };
const check = (c, m) => (c ? ok(m) : bad(m));

// ---------- source checks (no browser): the shell's dialogs stay inside the window and keep the footer pinned ----------
{
  const src = readFileSync(join(root, "maarse-client", "server.html"), "utf8");
  const rule = (sel) => { const e = sel.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"); const m = new RegExp(`(?:^|[\\s}])${e}\\s*\\{([^}]*)\\}`, "m").exec(src); return m ? m[1] : ""; };
  const dlg = rule(".ds-dlg"), foot = rule(".ds-foot");
  check(/max-height:[^;]*d?vh/.test(dlg) && /overflow-y:\s*auto/.test(dlg), ".ds-dlg is bounded by the viewport and scrolls");
  check(/position:\s*sticky/.test(foot) && /safe-area-inset-bottom/.test(foot), ".ds-foot is sticky and keeps the safe-area inset");
  const dialogs = [...src.matchAll(/createElement\("dialog"\)[^;]*;\s*[a-zA-Z]+\.className = "([^"]+)"/g)].map((m) => m[1]);
  check(dialogs.length >= 2 && dialogs.every((c) => c.startsWith("ds-dlg")), "every dialog the shell creates is a .ds-dlg: " + dialogs.join(", "));
  check(!/\bcdn\.|https?:\/\/(?!127|localhost|www\.w3\.org)[^"'\s]*qr/i.test(src.slice(src.indexOf('<script id="ds-shell">'))), "the shell script loads nothing from outside (QR code drawn here)");
}

// ---------- the two proxies ----------
const real = new URL(base);
// The server has accounts: the owner (login "owner", the password set with --set-admin-password) must have two-step login. The test
// sets it up once through the real routes (a TOTP code computed here) and keeps the secret in the temp folder for the next run.
const b32 = (str) => { const A = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"; let bits = ""; for (const c of str.replace(/[\s=]/g, "").toUpperCase()) bits += A.indexOf(c).toString(2).padStart(5, "0"); const out = []; for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); };
const totp = (secret) => { const c = Buffer.alloc(8); c.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000))); const h = createHmac("sha1", b32(secret)).update(c).digest(); const o = h[19] & 15; return String(((h.readUInt32BE(o) & 0x7fffffff) % 1000000)).padStart(6, "0"); };
const post = async (path, body, ck) => { const r = await fetch(base + path, { method: "POST", headers: { "Content-Type": "application/json", ...(ck ? { cookie: "maarse_session=" + ck } : {}) }, body: JSON.stringify(body) }); let j = {}; try { j = await r.json(); } catch {} return { r, j, ck: (r.headers.get("set-cookie") || "").match(/maarse_session=([^;]+)/)?.[1] }; };
const secretFile = join(tmpdir(), "maarse-dash-shell-totp-" + real.port + ".txt");
let realCookie = null;
{
  const a = await post("/api/auth/login", { login: "owner", password });
  if (a.j.step === "setup") {
    const b = await post("/api/account/2fa/begin", {}, a.ck);
    if (!b.j.secret) { console.error("two-step setup did not start: " + JSON.stringify(b.j)); process.exit(1); }
    const c = await post("/api/account/2fa/confirm", { code: totp(b.j.secret) }, a.ck);
    if (!c.r.ok) { console.error("two-step setup failed: " + JSON.stringify(c.j)); process.exit(1); }
    writeFileSync(secretFile, b.j.secret); realCookie = c.ck || a.ck;
  } else if (a.j.step === "code") {
    if (!existsSync(secretFile)) { console.error("the owner has two-step login, but this test has no saved secret (" + secretFile + "): use a fresh data folder"); process.exit(1); }
    realCookie = (await post("/api/auth/code", { ticket: a.j.ticket, code: totp(readFileSync(secretFile, "utf8").trim()) })).ck;
  } else realCookie = a.ck;
}
if (!realCookie) { console.error("login to the server failed"); process.exit(1); }
const page = () => {
  const html = readFileSync(join(root, "maarse-client", "server.html"), "utf8"), wd = readFileSync(join(root, "maarse-host", "src", "wardriving", "dashboard.js"), "utf8");
  return html.replace("</body>", `<script>\n${wd}</script>\n</body>`);
};
// The language files and i18n.js come from disk, like the page, so a new text is seen without a rebuild.
function disk(req, res) {
  const path = req.url.split("?")[0];
  const file = path === "/i18n.js" ? join(root, "maarse-client", "i18n.js") : /^\/i18n\/[a-z-]+\.json$/.test(path) ? join(root, path.slice(1)) : null;
  if (!file || !existsSync(file)) return false;
  res.writeHead(200, { "Content-Type": file.endsWith(".js") ? "text/javascript; charset=utf-8" : "application/json; charset=utf-8", "Cache-Control": "no-store" });
  res.end(readFileSync(file)); return true;
}
function forward(req, res, cookie) {
  if (req.method === "GET" && disk(req, res)) return;
  const headers = { ...req.headers, host: real.host }; delete headers["accept-encoding"];
  if (cookie) Object.assign(headers, { cookie: "maarse_session=" + cookie, origin: real.origin, referer: real.origin + "/" });
  const up = http.request({ host: real.hostname, port: real.port, path: req.url, method: req.method, headers }, (r) => { res.writeHead(r.statusCode, r.headers); r.pipe(res); });
  up.on("error", () => { res.writeHead(502); res.end(); });
  req.pipe(up);
}
const body = (req) => new Promise((r) => { const c = []; req.on("data", (d) => c.push(d)); req.on("end", () => { try { r(JSON.parse(Buffer.concat(c).toString() || "{}")); } catch { r({}); } }); });
const json = (res, status, obj, extra = {}) => { res.writeHead(status, { "Content-Type": "application/json", ...extra }); res.end(JSON.stringify(obj)); };

const owner = http.createServer((req, res) => {
  if (req.url === "/" && req.method === "GET") { res.writeHead(200, { "Content-Type": "text/html; charset=utf-8" }); res.end(page()); return; }
  forward(req, res, realCookie);
});

const fake = { sessions: new Map(), tickets: new Map(), wrong: 0, twofa: false, forceSetup: false, recoveryLeft: 10, codes: [], calls: [], passwordLogin: true };
const newCodes = () => Array.from({ length: 10 }, (_, i) => `K${i}Q4-M2X${i}P`);
// Stands in for packages 1A routes (maarse-host/src/accounts_http.rs): same paths, same answers.
const accounts = http.createServer(async (req, res) => {
  const path = req.url.split("?")[0], tok = /maarse_session=([a-z0-9]+)/.exec(req.headers.cookie || "")?.[1], s = tok && fake.sessions.get(tok);
  fake.calls.push(req.method + " " + path);
  if (req.method === "GET" && path === "/") { res.writeHead(200, { "Content-Type": "text/html; charset=utf-8" }); res.end(page()); return; }
  const full = s && !s.setup, any = !!s;
  if (path === "/api/auth/state") return json(res, 200, { logged_in: !!full, setup_only: !!(s && s.setup), login: s ? "morgan" : null, password_login_allowed: fake.passwordLogin });
  if (path === "/api/auth/login") {
    const b = await body(req);
    if (!fake.passwordLogin) return json(res, 403, { error: "Passwords are only accepted over HTTPS.", code: "https_required" });
    if (fake.wrong >= 5) return json(res, 429, { error: "Too many wrong attempts: locked for 15 more minutes.", retry_after: 900 });
    if (b.login !== "morgan" || b.password !== "correct horse") { fake.wrong++; return json(res, 401, { error: "Wrong login name or password." }); }
    fake.wrong = 0; const t = Math.random().toString(36).slice(2) + Date.now().toString(36);
    if (fake.twofa) { fake.tickets.set(t, true); return json(res, 200, { step: "code", ticket: t }); }
    fake.sessions.set(t, { setup: fake.forceSetup, fresh: Date.now() });
    return json(res, 200, { step: fake.forceSetup ? "setup" : "done", remembered: false }, { "Set-Cookie": `maarse_session=${t}; Path=/; HttpOnly` });
  }
  if (path === "/api/auth/code") {
    const b = await body(req); fake.lastCode = b;
    if (!fake.tickets.has(b.ticket)) return json(res, 401, { error: "The login has expired: start again." });
    let used = false;
    if (b.code !== "123456") { if (b.code === "AAAA-BBBBB") { used = true; fake.recoveryLeft--; } else return json(res, 401, { error: "Wrong code." }); }
    fake.tickets.delete(b.ticket); const t = Math.random().toString(36).slice(2) + Date.now().toString(36);
    fake.sessions.set(t, { setup: false, fresh: Date.now() });
    return json(res, 200, { step: "done", recovery_left: fake.recoveryLeft, used_recovery: used }, { "Set-Cookie": `maarse_session=${t}; Path=/; HttpOnly` });
  }
  if (path === "/api/auth/logout") { if (tok) fake.sessions.delete(tok); return json(res, 200, { ok: true }, { "Set-Cookie": "maarse_session=; Max-Age=0; Path=/" }); }
  if (path.startsWith("/api/account/")) {
    if (!any) return json(res, 401, { error: "Login required." });
    const b = await body(req);
    if (path === "/api/account/me") return json(res, 200, { login: "morgan", display: "Morgan", groups: [{ backbone: "*", group: "owner" }], setup_only: !!s.setup, totp_enabled: fake.twofa, recovery_left: fake.twofa ? fake.recoveryLeft : 0, requires_2fa: true, must_setup_2fa: fake.forceSetup && !fake.twofa });
    if (path === "/api/account/2fa/begin") {
      if (fake.twofa && (Date.now() - s.fresh > 600000 || b.password !== "correct horse")) return json(res, 403, { error: "A fresh 2FA code is needed.", code: "code_needed" });
      return json(res, 200, { secret: "JBSWY3DPEHPK3PXP", secret_grouped: "JBSW Y3DP EHPK 3PXP", otpauth: "otpauth://totp/M%C3%A5%3Arse%20localhost:morgan?secret=JBSWY3DPEHPK3PXP&issuer=M%C3%A5%3Arse&algorithm=SHA1&digits=6&period=30" });
    }
    if (path === "/api/account/2fa/confirm") { if (b.code !== "123456") return json(res, 400, { error: "Wrong code. Check the clock of your phone and try the next code." }); fake.twofa = true; fake.recoveryLeft = 10; fake.codes = newCodes(); s.setup = false; return json(res, 200, { recovery_codes: fake.codes, shown_once: true }); }
    if (s.setup) return json(res, 403, { error: "Finish the two-step set-up first." });
    if (path === "/api/account/reauth") { if (b.code !== "123456") return json(res, 401, { error: "Wrong code." }); s.fresh = Date.now(); s.reauthed = true; return json(res, 200, { ok: true }); }
    if (path === "/api/account/recovery/new") {
      if (fake.needCode && !s.reauthed) return json(res, 403, { error: "A fresh 2FA code is needed.", code: "code_needed" });
      if (b.password !== "correct horse") return json(res, 401, { error: "The password is wrong." });
      fake.recoveryLeft = 10; fake.codes = newCodes(); return json(res, 200, { recovery_codes: fake.codes, shown_once: true });
    }
    return json(res, 404, { error: "no such route" });
  }
  if (path.startsWith("/api/")) { if (!full) return json(res, 401, { error: "login required" }); return forward(req, res, realCookie); }
  forward(req, res, realCookie);
});
fake.needCode = false;
await new Promise((r) => owner.listen(0, "127.0.0.1", r));
await new Promise((r) => accounts.listen(0, "127.0.0.1", r));
const ownerUrl = `http://127.0.0.1:${owner.address().port}`, accountsUrl = `http://127.0.0.1:${accounts.address().port}`;

// ---------- the browser ----------
const port = 9421 + Math.floor(Math.random() * 40);
const tmp = mkdtempSync(join(tmpdir(), "maarse-dsshell-"));
const proc = spawn(browser, ["--headless=new", "--disable-gpu", "--no-first-run", `--remote-debugging-port=${port}`, "--user-data-dir=" + tmp, "about:blank"], { stdio: "ignore" });
let ws, id = 0; const pending = new Map(); const errors = [];
try {
  for (let i = 0; i < 50; i++) { try { await fetch(`http://127.0.0.1:${port}/json/version`); break; } catch { await sleep(200); } }
  const made = await (await fetch(`http://127.0.0.1:${port}/json/new?about:blank`, { method: "PUT" })).json();
  ws = new WebSocket(made.webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); }
    else if (m.method === "Runtime.exceptionThrown") errors.push(m.params.exceptionDetails?.exception?.description || m.params.exceptionDetails?.text);
  };
  const cdp = (method, params = {}) => new Promise((r) => { const n = ++id; pending.set(n, r); ws.send(JSON.stringify({ id: n, method, params })); });
  const js = async (expression) => { const r = await cdp("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true }); if (r.result.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 300)); return r.result.result.value; };
  const until = async (expression, what, ms = 12000) => { for (let t = 0; t < ms; t += 150) { if (await js(expression)) return true; await sleep(150); } bad("timeout waiting for " + what + (errors.length ? " (page error: " + errors[errors.length - 1].slice(0, 200) + ")" : "") + " [last calls: " + fake.calls.filter((c) => /auth|account/.test(c)).slice(-6).join(", ") + "]"); return false; };
  const shot = async (name) => { if (!shots) return; const r = await cdp("Page.captureScreenshot", { format: "png" }); writeFileSync(join(shots, name + ".png"), Buffer.from(r.result.data, "base64")); };
  const view = (w, h) => cdp("Emulation.setDeviceMetricsOverride", { width: w, height: h, deviceScaleFactor: 1, mobile: w < 600 });
  const theme = (t) => js(`localStorage.setItem("maarse.ds.theme", ${JSON.stringify(t)}); document.querySelector('[data-theme-set="${t}"]')?.click(); true`);
  const click = (sel) => js(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); if (!e) return false; e.click(); return true; })()`);
  const typeInto = (sel, text) => js(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); e.focus(); e.value = ${JSON.stringify(text)}; e.dispatchEvent(new Event("input", {bubbles:true})); return true; })()`);
  const submit = (sel) => js(`(() => { const f = document.querySelector(${JSON.stringify(sel)}); f.requestSubmit(); return true; })()`);
  const go = async (url, wait = "window.shellSync && document.getElementById('nav')?.children.length > 0") => { await cdp("Page.navigate", { url: "about:blank" }); await sleep(100); await cdp("Page.navigate", { url }); await sleep(500); await until(wait, "the page " + url); await sleep(300); };

  await cdp("Network.enable"); await cdp("Page.enable"); await cdp("Runtime.enable");
  await cdp("Network.setCookie", { name: "maarse_session", value: realCookie, url: base });
  await cdp("Emulation.setEmulatedMedia", { features: [{ name: "prefers-reduced-motion", value: "reduce" }] });
  const english = await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang','en'); } catch {} true" });

  // ================= the owner against the real server =================
  console.log("Logged in as the owner, 1400 px");
  await view(1400, 900);
  await go(ownerUrl + "/#overview");
  await until(`MODE === "accounts" && document.getElementById("ds-person-sub").textContent.length > 0 && !!document.querySelector('#nav a[data-entry="people"]')`, "the owner session");
  check(await js(`MODE === "accounts" && !document.body.classList.contains("ds-locked")`), "the owner is logged in and the dashboard is open");
  const entries = await js(`[...document.querySelectorAll("#nav > a.ds-nav-item")].map(a => a.textContent.trim())`);
  check(JSON.stringify(entries) === JSON.stringify(["Overview", "Network", "Traffic", "Radios and gateways", "Mail and pages", "Backbones", "People and access", "Settings", "Log"]), "nine menu entries in order: " + entries.join(" | "));
  check(await js(`document.querySelector(".ds-top .ds-brand").textContent.includes("Må:rse")`), "the product name has the å and the colon");
  check(await js(`document.getElementById("ds-person-sub").textContent === "Owner"`), "the person menu shows the group Owner");

  // every old page reachable from the menu, old ids kept
  const OLD = { overview: "tiles", live: "live", nodes: "map", dests: "dest-table", routes: "rep-table", delivery: "c-lat", journeys: "c-carry", trail: "tl-q", radio: "c-snr", backbone: "announce-now", post: "mail-ops", pages: "pg-table", counters: "type-table", meshcore: "mc-gw-list", conns: "conn-table", firmware: "fw-body", settings: "settings-save", log: "log", wardriving: "wd-table", backbones: "bb-root", people: "people-root", access: "access-root", tokens: "tokens-root", audit: "audit-root", account: "account-root" };
  const where = { overview: "overview", live: "traffic", nodes: "network", dests: "traffic", routes: "network", delivery: "traffic", journeys: "traffic", trail: "traffic", radio: "radios", backbone: "network", post: "mail", pages: "mail", counters: "traffic", meshcore: "radios", conns: "network", firmware: "radios", settings: "settings", log: "log", wardriving: "network", backbones: "backbones", people: "people", access: "people", tokens: "people", audit: "people", account: "people" };
  await click("#ds-person"); await click("#ds-adv"); await js(`document.getElementById("ds-adv").checked || document.getElementById("ds-adv").click(); document.body.dataset.adv = "1"; buildMenu(); true`); await click("#ds-person");
  for (const [key, idOld] of Object.entries(OLD)) {
    // from the menu: click the entry, then the page in the sub-menu (single page entries have no sub-menu)
    await js(`location.hash = ""; true`);
    const entryId = where[key];
    await js(`document.querySelector('#nav a[data-entry="${entryId}"]').click(); true`);
    await sleep(120);
    if (!(await js(`page === ${JSON.stringify(key)}`))) await js(`(() => { const a = document.querySelector('#nav .ds-nav-sub a[data-p="${key}"]'); if (a) a.click(); return true; })()`);
    await sleep(150);
    const r = await js(`({ page, on: !!document.querySelector('.page.on[data-page="${key}"]'), id: !!document.getElementById(${JSON.stringify(idOld)}), cur: !!document.querySelector('#nav [aria-current="page"]'), entry: document.querySelector('#nav .ds-nav-item.open, #nav .ds-nav-item[aria-current="page"]')?.dataset.entry, title: document.getElementById("ds-title").textContent })`);
    check(r.page === key && r.on && r.id && r.cur && r.entry === entryId, `page "${key}" reachable from the menu under ${entryId}, element #${idOld} kept (title "${r.title}")`);
  }
  check(errors.length === 0, "no script error while visiting every page" + (errors.length ? ": " + errors.slice(0, 3).join(" / ") : ""));

  // sub-menu of the open entry
  await js(`show("nodes"); true`); await sleep(150);
  const subs = await js(`[...document.querySelectorAll("#nav .ds-nav-sub a")].map(a => a.textContent.trim())`);
  check(subs.join("|") === "Nodes and map|Routes and repeaters|Links and connections|Directory (DHT)|Wardriving", "Network shows its five pages: " + subs.join(", "));
  check(await js(`document.getElementById("ds-eyebrow").textContent === "Network" && document.getElementById("ds-title").textContent === "Nodes and map"`), "page head shows the entry above the page title");
  await js(`show("overview"); true`);

  for (const [entry, want] of [["traffic", "Live|Trail|Journeys|Delivery|Destinations|Counters Advanced"], ["radios", "MeshCore gateways MeshCore|Må:rse radio|Firmware"], ["mail", "Post office|Pages"], ["people", "People|Groups and access|API tokens|Audit log|My account"]]) {
    await js(`show(entryOf(page).id === ${JSON.stringify(entry)} ? page : DS_MENU.find(e => e.id === ${JSON.stringify(entry)}).pages[0]); true`); await sleep(120);
    const got = await js(`[...document.querySelectorAll("#nav .ds-nav-sub a")].map(a => a.textContent.trim()).join("|")`);
    check(got === want, "the sub-menu of " + entry + ": " + got);
  }
  await js(`show("links"); true`); await sleep(150);
  check(await js(`page === "conns" && DS_SEL.conns === "links"`), "the old address #links opens All links under Links and connections");
  await js(`show("overview"); true`);

  // time range
  const rb = await js(`[...document.querySelectorAll("#ds-range button")].map(b => b.textContent + ":" + b.getAttribute("aria-pressed"))`);
  check(rb.join(",") === "1 h:false,6 h:false,24 h:true", "three time ranges while the server keeps 24 h: " + rb.join(" "));
  await click('#ds-range [data-range="60"]');
  check(await js(`range === 60 && localStorage.getItem("maarse.ds.range") === "60"`), "choosing 1 h sets the range and remembers it");
  await js(`setHistoryMinutes(43200); true`);
  check(await js(`document.querySelectorAll("#ds-range button").length === 5`), "7 d and 30 d appear when the history is longer");
  await js(`setHistoryMinutes(1440); range = 1440; buildRange(); true`);

  // backbone picker
  check(await js(`document.getElementById("ds-bb").classList.contains("static") && document.getElementById("ds-bb-chev").hidden`), "one backbone: the picker is a plain label");
  await click("#ds-bb");
  check(await js(`document.getElementById("ds-bb-pop").hidden`), "one backbone: clicking it opens nothing");
  await js(`setBackbones([{id:"local",name:"nj01",state:"ok"},{id:"b2",name:"aarhus-bb",state:"warn"}]); true`);
  check(await js(`!document.getElementById("ds-bb").classList.contains("static") && !document.getElementById("ds-bb-chev").hidden`), "two backbones: the picker gets a list");
  await click("#ds-bb");
  const opts = await js(`[...document.querySelectorAll("#ds-bb-pop [role=option]")].map(o => (o.querySelector(".ds-opt-t > span, .ds-opt-t > bdi") || o).textContent.trim())`);
  check(opts.join("|") === "All backbones|nj01|aarhus-bb", "the list: " + opts.join(", "));
  await shot("shell-picker-1400");
  await js(`window.__picked = null; document.addEventListener("ds-backbone", e => window.__picked = e.detail.id); true`);
  await click('#ds-bb-pop [data-pick="b2"]');
  check(await js(`window.__picked === "b2" && document.getElementById("ds-bb-name").textContent === "aarhus-bb" && document.getElementById("ds-bb-pop").hidden`), "picking a backbone sends the ds-backbone event and closes the list");
  await js(`setBackbones([{id:"local",name:location.hostname,state:"ok"}], "local"); true`);

  // person menu
  await click("#ds-person");
  check(await js(`!document.getElementById("ds-person-pop").hidden`), "the person menu opens");
  await click("#bib");
  check(await js(`!document.getElementById("bibpanel").hidden && document.getElementById("bib-types").children.length > 0`), "Sounds in this browser: the old sound panel opens inside the menu");
  await click("#bib");
  await click('[data-theme-set="dark"]');
  check(await js(`document.documentElement.dataset.theme === "dark"`), "appearance: Dark");
  await click('[data-theme-set="auto"]');
  check(await js(`!document.documentElement.dataset.theme`), "appearance: Auto");
  await click("#ds-person");

  // screenshots at 1400, light and dark
  await js(`show("overview"); true`); await sleep(700);
  await theme("light"); await shot("shell-overview-1400-light");
  await theme("dark"); await sleep(200); await shot("shell-overview-1400-dark");
  await js(`show("meshcore"); true`); await sleep(900); await shot("shell-meshcore-1400-dark");
  await theme("light"); await sleep(200); await shot("shell-meshcore-1400-light");
  await js(`show("backbones"); true`); await sleep(300); await shot("shell-backbones-1400-light");
  await js(`show("people"); true`); await sleep(300); await shot("shell-people-1400-light");
  await js(`show("account"); true`); await sleep(400); await shot("shell-account-1400-light");
  await js(`show("nodes"); true`); await sleep(600); await shot("shell-nodes-1400-light");
  await js(`show("settings"); true`); await sleep(600); await shot("shell-settings-1400-light");

  // ================= the same on a phone =================
  console.log("Owner, 360 px");
  await view(360, 740);
  await go(ownerUrl + "/#overview");
  const side0 = await js(`(() => { const r = document.getElementById("nav").getBoundingClientRect(); return { right: r.right, inert: document.getElementById("nav").inert }; })()`);
  check(side0.right <= 1 && side0.inert, "phone: the menu is off screen and inert while closed");
  check(await js(`document.documentElement.scrollWidth <= innerWidth + 1`), "phone: nothing sticks out sideways on Overview");
  await shot("phone-closed-360-light");
  await click("#ds-menu-btn"); await sleep(150);
  const side1 = await js(`(() => { const r = document.getElementById("nav").getBoundingClientRect(); return { left: r.left, w: r.width, inert: document.getElementById("nav").inert, exp: document.getElementById("ds-menu-btn").getAttribute("aria-expanded") }; })()`);
  check(side1.left >= -1 && side1.w >= 240 && !side1.inert && side1.exp === "true", "phone: the menu button opens the drawer");
  await shot("phone-drawer-360-light");
  await js(`document.querySelector('#nav a[data-entry="network"]').click(); true`); await sleep(250);
  check(await js(`!document.body.classList.contains("ds-menu-open") && page === "nodes"`), "phone: choosing an entry closes the drawer and shows its first page");
  await click("#ds-menu-btn"); await sleep(150);
  await js(`document.dispatchEvent(new KeyboardEvent("keydown", {key:"Escape", bubbles:true})); true`); await sleep(150);
  check(await js(`!document.body.classList.contains("ds-menu-open")`), "phone: Escape closes the drawer");
  await click("#ds-menu-btn"); await sleep(150); await theme("dark"); await sleep(150); await shot("phone-drawer-360-dark"); await click("#ds-scrim");
  check(await js(`!document.body.classList.contains("ds-menu-open")`), "phone: a tap on the dark area closes the drawer");
  await shot("phone-nodes-360-dark"); await theme("light");
  // 48 px targets of the shell
  await click("#ds-menu-btn"); await sleep(250);
  const small = await js(`[...document.querySelectorAll(".ds-top button, .ds-range button, .ds-nav-item, .ds-nav-sub a")].filter(e => e.offsetParent !== null && e.getBoundingClientRect().height < 47.5).map(e => (e.id || e.className) + " " + Math.round(e.getBoundingClientRect().height))`);
  check(small.length === 0, "phone: every shell control is at least 48 px high" + (small.length ? ": " + small.join(", ") : ""));
  await click("#ds-scrim");
  for (const p of ["meshcore", "settings", "nodes", "live"]) { await js(`show(${JSON.stringify(p)}); true`); await sleep(500); }
  await js(`show("meshcore"); true`); await sleep(500); await shot("phone-meshcore-360-light");
  await js(`show("backbones"); true`); await sleep(300); await shot("phone-backbones-360-light");

  // ================= accounts mode: login, code, 2FA guide =================
  console.log("Accounts mode (fake login routes)");
  fake.twofa = true; fake.forceSetup = false;
  for (const [w, h, tag] of [[1400, 900, "1400"], [360, 740, "360"]]) {
    await view(w, h);
    await js(`localStorage.clear(); localStorage.setItem("maarse:lang", "en"); true`);
    await cdp("Network.clearBrowserCookies"); await cdp("Network.setCookie", { name: "maarse_session", value: realCookie, url: base });
    await go(accountsUrl + "/#overview", "document.getElementById('ds-login') && !document.getElementById('ds-login').hidden");
    if (tag === "1400") {
      check(await js(`MODE === "accounts" && document.body.classList.contains("ds-locked")`), "not logged in: the login page covers the dashboard");
      check(await js(`document.getElementById("ds-login-user") === document.activeElement`), "the login name has focus");
    }
    await theme("light"); await shot(`login-${tag}-light`);
    await theme("dark"); await shot(`login-${tag}-dark`); await theme("light");
    await typeInto("#ds-login-user", "morgan"); await typeInto("#ds-login-pass", "wrong"); await submit("#ds-login-form");
    await until(`document.getElementById("ds-login-msg")?.textContent.length > 0`, "the error for a wrong password");
    check(/wrong/i.test(await js(`document.getElementById("ds-login-msg").textContent`)), "wrong password: " + await js(`document.getElementById("ds-login-msg").textContent`));
    await typeInto("#ds-login-pass", "correct horse"); await submit("#ds-login-form");
    await until(`document.getElementById("ds-login-code")`, "the code step");
    check(await js(`document.querySelector(".ds-login h1").textContent === "Code from your app" && document.getElementById("ds-login-code").getAttribute("autocomplete") === "one-time-code" && document.getElementById("ds-login-code").inputMode === "numeric"`), "step 2 asks for the code with the numeric keyboard");
    await theme("light"); await shot(`login-code-${tag}-light`); await theme("dark"); await shot(`login-code-${tag}-dark`); await theme("light");
    await typeInto("#ds-login-code", "000000"); await submit("#ds-login-form");
    await until(`/not right|Wrong code/.test(document.getElementById("ds-login-msg")?.textContent || "")`, "the error for a wrong code");
    ok("wrong code: " + await js(`document.getElementById("ds-login-msg").textContent`));
    await click("#ds-login-rec"); await until(`document.querySelector(".ds-login h1")?.textContent === "Recovery code"`, "the recovery code step");
    await typeInto("#ds-login-code", "AAAA-BBBBB"); await submit("#ds-login-form");
    await until(`document.getElementById("ds-login").hidden`, "log in with a recovery code");
    check(await js(`!document.body.classList.contains("ds-locked") && document.getElementById("ds-person-name").textContent === "Morgan" && ME.recovery_left === 9`), "a recovery code logs in; 9 of 10 left");
    check(await js(`document.getElementById("ds-person-sub").textContent === "Owner"`), "the person menu shows the group");
    if (tag === "1400") {
      // log out and in with the code
      await click("#ds-person"); await click("#ds-logout");
      await until(`!document.getElementById("ds-login").hidden`, "the login page after Log out");
      ok("Log out shows the login page again");
      await typeInto("#ds-login-user", "morgan"); await typeInto("#ds-login-pass", "correct horse"); await submit("#ds-login-form");
      await until(`document.getElementById("ds-login-code")`, "the code step again");
      await typeInto("#ds-login-code", "123 456"); await submit("#ds-login-form");
      await until(`document.getElementById("ds-login").hidden`, "log in with the code");
      ok("the code (typed with a space) logs in");
    }
    // account page and the 2FA guide
    await js(`show("account"); true`); await sleep(600);
    await theme("light"); await shot(`account-${tag}-light`);
    check(await js(`document.getElementById("ds-acc-2fa") && /On/.test(document.getElementById("ds-acc-2fa").textContent)`), "My account: two-step login is on");
    // turn it off in the fake backend to run the full set-up
    fake.twofa = false; await js(`probeSession().then(() => drawAccount()); true`); await sleep(400);
    check(await js(`/Off/.test(document.getElementById("ds-acc-2fa").textContent)`), "My account: two-step login is off after the reset");
    await click("#ds-acc-2fa"); await until(`document.getElementById("ds-guide")?.open`, "the guide");
    check(await js(`document.querySelector("#ds-guide .ds-count").textContent === "1/5"`), "the guide starts at step 1 of 5");
    await shot(`twofa-1-${tag}-light`);
    await click("#ds-guide-next"); await until(`document.querySelector("#ds-qr-img svg")`, "the QR code");
    check(await js(`document.querySelector("#ds-guide .ds-count").textContent === "2/5" && document.getElementById("ds-secret").textContent === "JBSW Y3DP EHPK 3PXP"`), "step 2 shows the QR code and the key in groups of four");
    await theme("light"); await shot(`twofa-2-${tag}-light`); await theme("dark"); await shot(`twofa-2-${tag}-dark`); await theme("light");
    // decode the QR code with OpenCV when possible
    const matrix = await js(`JSON.stringify(QR.encode(new TextEncoder().encode(GD.uri)))`);
    const uri = await js(`GD.uri`);
    const decoded = decodeQr(JSON.parse(matrix));
    if (decoded === null) console.log("  skip: python with cv2 not found, QR code not decoded");
    else check(decoded === uri, "the QR code decodes (OpenCV) to the otpauth address: " + decoded.slice(0, 60) + "...");
    check(uri.startsWith("otpauth://totp/M%C3%A5%3Arse") && uri.includes("secret=JBSWY3DPEHPK3PXP"), "the address names Må:rse and carries the key");
    await click("#ds-guide-next"); await until(`document.getElementById("ds-otp")`, "step 3");
    await shot(`twofa-3-${tag}-light`);
    await typeInto("#ds-otp", "111111"); await click("#ds-guide-next");
    await until(`/not right|Wrong code/.test(document.getElementById("ds-guide-msg")?.textContent || "")`, "the error for a wrong code in the guide");
    ok("step 3: a wrong code is refused and the guide stays on step 3");
    await click("#ds-guide-back"); await until(`document.querySelector("#ds-qr-img svg")`, "the QR code kept");
    ok("going back keeps the QR code"); await click("#ds-guide-next"); await until(`document.getElementById("ds-otp")`, "step 3 again");
    await typeInto("#ds-otp", "123456"); await click("#ds-guide-next");
    await until(`document.querySelector("#ds-guide .ds-count")?.textContent === "4/5"`, "step 4");
    check(await js(`document.querySelectorAll("#ds-codes span").length === 10 && document.getElementById("ds-guide-next").disabled && !document.getElementById("ds-guide-x")`), "step 4: ten codes, Next is off until saved is ticked, no close button");
    await theme("light"); await shot(`twofa-4-${tag}-light`); await theme("dark"); await shot(`twofa-4-${tag}-dark`); await theme("light");
    await js(`document.getElementById("ds-guide").dispatchEvent(new Event("cancel", {cancelable:true})); true`); await sleep(100);
    check(await js(`document.getElementById("ds-guide").open`), "Escape does not close the dialog before the codes are saved");
    check(await js(`!!document.getElementById("ds-codes-copy") && !!document.getElementById("ds-codes-dl") && !!document.getElementById("ds-codes-print")`), "Copy, Download as text and Print are there");
    await click("#ds-codes-saved"); check(await js(`!document.getElementById("ds-guide-next").disabled`), "ticking saved turns Next on");
    await click("#ds-guide-next"); await until(`document.querySelector("#ds-guide .ds-count")?.textContent === "5/5"`, "step 5");
    await shot(`twofa-5-${tag}-light`);
    await click("#ds-guide-next"); await until(`!document.getElementById("ds-guide").open`, "the guide closing");
    await until(`/On/.test(document.getElementById("ds-acc-2fa")?.textContent || "")`, "My account showing two-step login on");
    ok("finishing closes the guide and My account shows two-step login on");
    // new recovery codes behind a confirm dialog with the password (and a fresh code when the server asks for one)
    await click("#ds-acc-rec"); await until(`document.getElementById("ds-confirm")?.open`, "the confirm dialog");
    check(await js(`/old recovery codes stop working/.test(document.getElementById("ds-confirm").textContent) && document.getElementById("ds-confirm-yes").classList.contains("danger") && !!document.getElementById("ds-cf-pw")`), "new recovery codes: the confirm dialog names the consequence, asks for the password, red button");
    await shot(`confirm-${tag}-light`);
    const calls0 = fake.calls.filter((c) => c.endsWith("/recovery/new")).length;
    await click("#ds-confirm-no"); await sleep(200);
    check(fake.calls.filter((c) => c.endsWith("/recovery/new")).length === calls0, "Cancel makes no new codes");
    await click("#ds-acc-rec"); await until(`document.getElementById("ds-confirm")?.open`, "the confirm dialog again");
    await click("#ds-confirm-yes");
    check(/Fill in every field/.test(await js(`document.getElementById("ds-confirm-msg").textContent`)), "an empty password is not sent");
    fake.needCode = true; delete fake.sessions.get(/maarse_session=([a-z0-9]+)/.exec(await js(`document.cookie`) || "")?.[1] || "")?.reauthed;
    await typeInto("#ds-cf-pw", "correct horse"); await click("#ds-confirm-yes");
    await until(`document.getElementById("ds-cf-code")`, "the dialog asking for a fresh code");
    ok("the server asks for a fresh code: the shell asks for it");
    await shot(`confirm-code-${tag}-light`);
    await typeInto("#ds-cf-code", "123 456"); await click("#ds-confirm-yes");
    await until(`document.querySelector("#ds-guide .ds-bar h2")?.textContent.includes("New recovery codes")`, "the new codes screen");
    fake.needCode = false;
    check(await js(`document.querySelectorAll("#ds-codes span").length === 10`), "the new codes screen shows ten codes");
    await click("#ds-codes-saved"); await click("#ds-guide-next"); await until(`!document.getElementById("ds-guide").open`, "closing the codes screen");
    // set it up again while it is on: password and a code first
    await click("#ds-acc-2fa"); await until(`document.getElementById("ds-redo-pass")`, "the set-up-again fields");
    await typeInto("#ds-redo-pass", "correct horse"); await typeInto("#ds-redo-code", "123456"); await click("#ds-guide-next");
    await until(`document.querySelector("#ds-qr-img svg")`, "the QR code after reauth");
    ok("set up again: password and code first, then the QR code");
    await js(`closeGuide(); true`); await sleep(100);
    fake.twofa = true; fake.recoveryLeft = 10;
    await js(`ME.recovery_left = 2; drawNotice(); true`);
    check(await js(`!document.getElementById("ds-notice").hidden && /Only 2 recovery codes left/.test(document.getElementById("ds-notice").textContent)`), "under 3 recovery codes: a banner asks for new ones");
    await shot(`notice-${tag}-light`);
    await js(`ME.recovery_left = 10; drawNotice(); true`);
    // reach: dialogs bounded by the viewport, footer in view even at a very small height
    await view(w, 360);
    await js(`startGuide({}); true`); await sleep(200); await js(`GD.step = 4; GD.codes = ["AAAA-1111","BBBB-2222","CCCC-3333","DDDD-4444","EEEE-5555","FFFF-6666","GGGG-7777","HHHH-8888","IIII-9999","JJJJ-0000"]; renderGuide(); true`); await sleep(150);
    const geo = await js(`(() => { const d = document.getElementById("ds-guide").getBoundingClientRect(), f = document.querySelector("#ds-guide .ds-foot").getBoundingClientRect(), b = document.getElementById("ds-guide-next").getBoundingClientRect(); return { top: d.top, bottom: d.bottom, fb: f.bottom, bb: b.bottom, bh: b.height, h: innerHeight }; })()`);
    check(geo.bottom <= geo.h + 1 && geo.top >= -1 && geo.bb <= geo.h && geo.bh >= 47.5, `dialog at ${w}x360: inside the window, the button is reachable (button bottom ${Math.round(geo.bb)} of ${geo.h}, ${Math.round(geo.bh)} px high)`);
    await js(`GD.saved = true; GD.codes = null; GD.step = 1; closeGuide(); true`); await sleep(100);
    await view(w, w === 360 ? 740 : 900);
    await js(`show("overview"); true`);
    fake.twofa = true;
    await js(`probeSession(); true`);
  }
  check(errors.length === 0, "no script error in the whole run" + (errors.length ? ": " + errors.slice(0, 3).join(" / ") : ""));

  // forced set-up: the first login after the migration has to set up 2FA (a set-up-only session: the dashboard stays closed)
  console.log("Forced 2FA set-up");
  fake.twofa = false; fake.forceSetup = true; fake.sessions.clear(); fake.wrong = 0;
  await view(1400, 900); await cdp("Network.clearBrowserCookies");
  await go(accountsUrl + "/#overview", "document.getElementById('ds-login') && !document.getElementById('ds-login').hidden");
  await typeInto("#ds-login-user", "morgan"); await typeInto("#ds-login-pass", "correct horse"); await submit("#ds-login-form");
  await until(`document.getElementById("ds-guide")?.open`, "the forced guide");
  check(await js(`document.body.classList.contains("ds-locked") && !document.getElementById("ds-guide-x")`), "forced: the dashboard stays closed behind the guide and there is no close button");
  await js(`document.getElementById("ds-guide").dispatchEvent(new Event("cancel", {cancelable:true})); true`); await sleep(100);
  check(await js(`document.getElementById("ds-guide").open`), "forced: Escape does not close the guide");
  await click("#ds-guide-next"); await until(`document.querySelector("#ds-qr-img svg")`, "forced: the QR code");
  await click("#ds-guide-next"); await until(`document.getElementById("ds-otp")`, "forced: step 3");
  await typeInto("#ds-otp", "123456"); await click("#ds-guide-next"); await until(`document.querySelector("#ds-guide .ds-count")?.textContent === "4/5"`, "forced: step 4");
  await click("#ds-codes-saved"); await click("#ds-guide-next"); await until(`document.querySelector("#ds-guide .ds-count")?.textContent === "5/5"`, "forced: step 5");
  await click("#ds-guide-next"); await until(`!document.getElementById("ds-guide").open && !document.body.classList.contains("ds-locked")`, "forced: the dashboard opening after the guide");
  ok("forced: finishing the guide opens the dashboard");
  // a server that takes passwords only over HTTPS
  fake.forceSetup = false; fake.passwordLogin = false; fake.sessions.clear(); fake.twofa = false;
  await cdp("Network.clearBrowserCookies");
  await go(accountsUrl + "/#overview", "document.getElementById('ds-login') && !document.getElementById('ds-login').hidden");
  check(await js(`/only takes passwords over HTTPS/.test(document.querySelector(".ds-login .ds-banner")?.textContent || "")`), "plain HTTP: the login page says passwords need HTTPS (PW_OK=" + await js(`PW_OK`) + ", calls " + fake.calls.slice(-4).join(", ") + ")");
  await typeInto("#ds-login-user", "morgan"); await typeInto("#ds-login-pass", "correct horse"); await submit("#ds-login-form");
  await until(`/HTTPS/.test(document.getElementById("ds-login-msg")?.textContent || "")`, "the https_required message");
  ok("plain HTTP: the 403 answer is explained");
  await shot("login-https-1400-light");
  fake.passwordLogin = true;

  // ================= Danish =================
  console.log("Danish");
  await cdp("Page.removeScriptToEvaluateOnNewDocument", { identifier: english.result.identifier });
  await view(1400, 900);
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang','da'); } catch {} true" });
  await cdp("Network.clearBrowserCookies"); await cdp("Network.setCookie", { name: "maarse_session", value: realCookie, url: base });
  await go(ownerUrl + "/#overview"); await sleep(1200);
  const da = await js(`[...document.querySelectorAll("#nav > a.ds-nav-item")].map(a => a.textContent.trim())`);
  console.log("  menu in Danish: " + da.join(" | "));
  check(da[0] === "Overblik" && da.length === 9, "the menu is translated (Danish)");
  await until(`/oppe/.test(document.getElementById("who").textContent)`, "the menu foot in Danish");
  check(await js(`!/Anchor/.test(document.getElementById("who").textContent)`), "the menu foot shows the role in Danish: " + await js(`document.getElementById("who").textContent`));
  await shot("shell-overview-da-1400-light");
  fake.twofa = true; fake.forceSetup = false; fake.sessions.clear(); fake.tickets.clear(); fake.wrong = 0;
  await view(360, 740); await cdp("Network.clearBrowserCookies");
  await go(accountsUrl + "/#overview", "document.getElementById('ds-login') && !document.getElementById('ds-login').hidden"); await sleep(600);
  check(await js(`document.querySelector(".ds-login h1").textContent === "Log ind"`), "the login page is in Danish");
  await shot("da-login-360-light");
  await typeInto("#ds-login-user", "morgan"); await typeInto("#ds-login-pass", "correct horse"); await submit("#ds-login-form");
  await until(`document.getElementById("ds-login-code")`, "the Danish code step"); await sleep(300);
  await shot("da-login-code-360-light");
  await typeInto("#ds-login-code", "123456"); await submit("#ds-login-form");
  await until(`document.getElementById("ds-login").hidden`, "the Danish login"); await js(`show("account"); true`); await sleep(500);
  fake.twofa = false; await js(`probeSession().then(() => drawAccount()); true`); await sleep(400);
  await click("#ds-acc-2fa"); await until(`document.getElementById("ds-guide")?.open`, "the Danish guide"); await sleep(200);
  await shot("da-twofa-1-360-light");
  await click("#ds-guide-next"); await until(`document.querySelector("#ds-qr-img svg")`, "the Danish QR step"); await sleep(200);
  await shot("da-twofa-2-360-light");
} finally {
  try { ws?.close(); } catch {}
  proc.kill(); owner.close(); accounts.close();
}
function decodeQr(matrix) {
  // Writes the matrix as a PNG (module = 4 px, 4 modules of quiet zone) and lets OpenCV read it.
  const n = matrix.length, q = 4, s = 4, W = (n + 2 * q) * s, raw = Buffer.alloc((W + 1) * W, 255);
  for (let y = 0; y < W; y++) { raw[y * (W + 1)] = 0; for (let x = 0; x < W; x++) { const my = Math.floor(y / s) - q, mx = Math.floor(x / s) - q; raw[y * (W + 1) + 1 + x] = my >= 0 && mx >= 0 && my < n && mx < n && matrix[my][mx] ? 0 : 255; } }
  const crc = (buf) => { let c, t = []; for (let i = 0; i < 256; i++) { c = i; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; t[i] = c >>> 0; } let r = 0xffffffff; for (const b of buf) r = t[(r ^ b) & 255] ^ (r >>> 8); return (r ^ 0xffffffff) >>> 0; };
  const chunk = (type, data) => { const len = Buffer.alloc(4); len.writeUInt32BE(data.length); const td = Buffer.concat([Buffer.from(type), data]), c = Buffer.alloc(4); c.writeUInt32BE(crc(td)); return Buffer.concat([len, td, c]); };
  const ihdr = Buffer.alloc(13); ihdr.writeUInt32BE(W, 0); ihdr.writeUInt32BE(W, 4); ihdr[8] = 8; ihdr[9] = 0;
  const png = Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk("IHDR", ihdr), chunk("IDAT", zlib.deflateSync(raw)), chunk("IEND", Buffer.alloc(0))]);
  const file = join(tmpdir(), `maarse-qr-${process.pid}.png`); writeFileSync(file, png);
  for (const py of ["python", "python3"]) {
    const r = spawnSync(py, ["-I", "-c", "import sys,cv2\nd,_,_=cv2.QRCodeDetector().detectAndDecode(cv2.imread(sys.argv[1]))\nprint(d)", file], { encoding: "utf8" });
    if (r.status === 0) return r.stdout.trim();
  }
  return null;
}
console.log(failed ? "\nFAILED" : "\nAll checks passed");
process.exit(failed ? 1 : 0);
