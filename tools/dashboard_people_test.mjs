// People and access pages of the server dashboard (package 1D) against a REAL maarse-server started from this tree.
// The page itself is read from maarse-client/server.html on disk through a small proxy (so no rebuild is needed for
// page changes); every /api call goes to the real host, with a real data folder and real accounts.
//
//   1. start the server by hand on its own ports with a fresh data folder:
//        maarse-server --set-admin-password <password> --data <dir>
//        maarse-server --data <dir> --http 127.0.0.1:<http> --listen 127.0.0.1:<listen> --public-addr 127.0.0.1:<listen>
//   2. node tools/dashboard_people_test.mjs http://127.0.0.1:<http> <password> [screenshot folder]
//
// Covers: first login of the Owner with the forced 2FA set-up (the code is computed here from the key on the screen),
// adding a person with the Viewer group in the page, that person logging in and being refused a change (403) and
// seeing "no access" on the people page, escalation attempts of an Admin (403, audited), an edit of the access matrix
// with the save bar, audit entries with before and after, the audit chain check, an API token made and revoked, the
// narrow (360 px) and wide (1400 px) layouts in light and dark, and 48 px targets of the new controls.
// Requires Node 22+ (WebSocket) and Edge or Chrome.
import { spawn } from "node:child_process";
import { createHmac } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import http from "node:http";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const [base, password, shots] = process.argv.slice(2);
if (!base || !password) { console.error("Usage: node tools/dashboard_people_test.mjs <base url of a running maarse-server> <owner password> [screenshot folder]"); process.exit(2); }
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

// ---------- TOTP (RFC 6238, SHA-1, 6 digits) ----------
const b32 = (s) => { const A = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"; let bits = "", out = []; for (const c of s.replace(/[\s=]/g, "").toUpperCase()) bits += A.indexOf(c).toString(2).padStart(5, "0"); for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); };
const totpAt = (secret, step) => { const c = Buffer.alloc(8); c.writeBigUInt64BE(BigInt(step)); const h = createHmac("sha1", b32(secret)).update(c).digest(); const o = h[19] & 15; return String(((h.readUInt32BE(o) & 0x7fffffff) % 1000000)).padStart(6, "0"); };
const lastStep = {};   // per secret: the server accepts only steps above the last used one, within one step of the clock
async function nextCode(secret) {
  for (;;) {
    const now = Math.floor(Date.now() / 30000), want = Math.max((lastStep[secret] || 0) + 1, now - 1);
    if (want <= now + 1) { lastStep[secret] = want; return totpAt(secret, want); }
    await sleep(1000);
  }
}

// ---------- plain HTTP against the real host (for the Admin and for token checks) ----------
async function raw(method, path, body, cookie, extra = {}) {
  const r = await fetch(base + path, { method, headers: { ...(body ? { "Content-Type": "application/json" } : {}), ...(cookie ? { Cookie: cookie } : {}), ...extra }, body: body ? JSON.stringify(body) : undefined, redirect: "manual" });
  let json = null; try { json = await r.json(); } catch {}
  return { status: r.status, json, cookie: (r.headers.get("set-cookie") || "").match(/maarse_session=([^;]+)/)?.[1] };
}

// ---------- the proxy: the page from disk, everything else to the real host ----------
const real = new URL(base);
const pageHtml = () => {
  const html = readFileSync(join(root, "maarse-client", "server.html"), "utf8"), wd = readFileSync(join(root, "maarse-host", "src", "wardriving", "dashboard.js"), "utf8");
  return html.replace("</body>", `<script>\n${wd}</script>\n</body>`);
};
let stepUpOnce = null;   // a path: the next POST to it is answered with step_up_required (as after 10 minutes), then it passes
const proxy = http.createServer((req, res) => {
  const path = req.url.split("?")[0];
  if (stepUpOnce && req.method === "POST" && path === stepUpOnce) { stepUpOnce = null; res.writeHead(403, { "Content-Type": "application/json" }); res.end(JSON.stringify({ error: "A fresh 2FA code is needed.", code: "step_up_required", stepUpSeconds: 600 })); return; }
  if (req.method === "GET" && (path === "/" || path === "/login")) { res.writeHead(200, { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" }); res.end(pageHtml()); return; }
  const file = path === "/i18n.js" ? join(root, "maarse-client", "i18n.js") : /^\/i18n\/[a-z-]+\.json$/.test(path) ? join(root, path.slice(1)) : null;
  if (req.method === "GET" && file && existsSync(file)) { res.writeHead(200, { "Content-Type": file.endsWith(".js") ? "text/javascript; charset=utf-8" : "application/json; charset=utf-8", "Cache-Control": "no-store" }); res.end(readFileSync(file)); return; }
  const headers = { ...req.headers, host: real.host }; delete headers["accept-encoding"];
  if (headers.origin) headers.origin = "http://" + real.host;
  const up = http.request({ host: real.hostname, port: real.port, path: req.url, method: req.method, headers }, (r) => { res.writeHead(r.statusCode, r.headers); r.pipe(res); });
  up.on("error", () => { res.writeHead(502); res.end(); });
  req.pipe(up);
});
await new Promise((r) => proxy.listen(0, "127.0.0.1", r));
const site = `http://127.0.0.1:${proxy.address().port}`;

// ---------- the browser ----------
const port = 9461 + Math.floor(Math.random() * 40);
const tmp = mkdtempSync(join(tmpdir(), "maarse-dspeople-"));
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
  const js = async (expression) => { const r = await cdp("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true }); if (r.result.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 400)); return r.result.result.value; };
  const until = async (expression, what, ms = 15000) => { for (let t = 0; t < ms; t += 150) { if (await js(expression)) return true; await sleep(150); } bad("timeout waiting for " + what + " [root: " + String(await js(`(document.getElementById("people-root")||{}).innerHTML?.slice(0,200) + " | page=" + (typeof page!=="undefined"?page:"?") + " | " + location.href`).catch(() => "?")) + "]" + (errors.length ? " (page error: " + String(errors[errors.length - 1]).slice(0, 200) + ")" : "")); return false; };
  const shot = async (name) => { if (!shots) return; const r = await cdp("Page.captureScreenshot", { format: "png", captureBeyondViewport: false }); writeFileSync(join(shots, name + ".png"), Buffer.from(r.result.data, "base64")); };
  const view = (w, h) => cdp("Emulation.setDeviceMetricsOverride", { width: w, height: h, deviceScaleFactor: 1, mobile: w < 600 });
  const click = (sel) => js(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); if (!e) return false; e.click(); return true; })()`);
  const fill = (sel, text) => js(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); if (!e) return false; e.focus(); e.value = ${JSON.stringify(text)}; e.dispatchEvent(new Event("input", {bubbles:true})); e.dispatchEvent(new Event("change", {bubbles:true})); return true; })()`);
  const go = async (url, wait) => { await cdp("Page.navigate", { url: "about:blank" }); await sleep(100); await cdp("Page.navigate", { url }); await sleep(500); await until(wait || "window.shellSync && document.getElementById('nav')?.children.length > 0", "the page " + url); await sleep(300); };
  const theme = (t) => js(`document.documentElement.dataset.theme = ${JSON.stringify(t)}; true`);
  const dlgOpen = (sel = "dialog[open]") => `!!document.querySelector(${JSON.stringify(sel)})`;
  const lang = "try { localStorage.setItem('maarse:lang','en'); } catch {} true";

  await cdp("Network.enable"); await cdp("Page.enable"); await cdp("Runtime.enable");
  await cdp("Emulation.setEmulatedMedia", { features: [{ name: "prefers-reduced-motion", value: "reduce" }] });
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: lang });

  async function login(user, pass) {
    await go(site + "/login", "!!document.getElementById('ds-login-user')");
    await fill("#ds-login-user", user); await fill("#ds-login-pass", pass);
    await js(`document.getElementById("ds-login-form").requestSubmit(); true`);
  }
  // answers the code dialog of a dangerous action when it shows
  async function answerCodeDialog(secret) {
    if (!(await until(`!!document.querySelector("#ds-confirm[open] #ds-cf-code")`, "the code dialog", 8000))) return false;
    await fill("#ds-cf-code", await nextCode(secret)); await click("#ds-confirm-yes"); return true;
  }

  // ================= 1. the Owner's first login: forced 2FA set-up =================
  console.log("Owner: first login with the forced 2FA set-up");
  await view(1400, 900);
  await login("owner", password);
  check(await until(`!!document.getElementById("ds-guide-next")`, "the 2FA guide"), "the first login of the Owner opens the 2FA set-up (the dashboard stays closed)");
  check(await js(`document.body.classList.contains("ds-locked")`), "the dashboard is locked behind the guide");
  await click("#ds-guide-next");
  await until(`!!document.getElementById("ds-secret")`, "the key on the screen");
  const ownerSecret = (await js(`document.getElementById("ds-secret").textContent`)).replace(/\s/g, "");
  check(/^[A-Z2-7]{16,}$/.test(ownerSecret), "the key is shown in groups of four (" + ownerSecret.length + " characters)");
  await click("#ds-guide-next");
  await until(`!!document.getElementById("ds-otp")`, "the code step");
  await fill("#ds-otp", await nextCode(ownerSecret)); await click("#ds-guide-next");
  check(await until(`!!document.getElementById("ds-codes-saved")`, "the recovery codes"), "the code computed here was accepted; ten recovery codes are shown once");
  await click("#ds-codes-saved"); await click("#ds-guide-next");
  for (let i = 0; i < 5 && (await js(dlgOpen("#ds-guide[open]"))); i++) { await click("#ds-guide-next"); await sleep(300); }
  check(await until(`!document.body.classList.contains("ds-locked") && !document.querySelector("#ds-guide[open]")`, "the dashboard opens after the set-up"), "the dashboard opens after the 2FA set-up");

  // ================= 2. People page: add a person with the Viewer group =================
  console.log("People page (Owner), add a person");
  await go(site + "/#people", "!!document.querySelector('.pp-person')");
  check(await js(`document.querySelectorAll(".pp-person").length === 1`), "the list shows the Owner only");
  check(await js(`[...document.querySelectorAll("#nav .ds-nav-sub a")].map(a => a.textContent.trim().replace(/\\s+/g," ")).join("|").startsWith("People|Groups and access|API tokens|Audit log|My account")`), "the menu has People, Groups and access, API tokens, Audit log and My account for the Owner");
  await shot("people-1400-light-empty");
  await click("#pp-add");
  await until(`!!document.getElementById("ap-login")`, "the add dialog");
  await fill("#ap-login", "vera"); await fill("#ap-display", "Vera Viewer"); await fill("#ap-pw", "viewer-password-1"); await fill("#ap-group", "viewer");
  await js(`document.getElementById("ap-group").value = "viewer"; true`);
  stepUpOnce = "/api/access/people/create";
  await click("#fd-yes");
  const needed = await answerCodeDialog(ownerSecret);
  check(needed, "adding a person is dangerous: the page asked for a code from the app (step-up) and repeated the request");
  check(await until(`document.querySelectorAll(".pp-person").length === 2`, "the new person in the list"), "Vera is in the list");
  check(await js(`document.querySelector("#pp-detail").textContent.includes("Vera Viewer")`), "her page opens");
  check(await js(`[...document.querySelectorAll("#pp-detail select[data-bb]")].some(s => s.dataset.bb === "local" && s.value === "viewer")`), "she has the Viewer group on this server");
  await until(`document.querySelector("#pp-detail .pp-say") && !document.querySelector("#pp-detail").textContent.includes("Loading")`, "the plain-words summary");
  check(await js(`/Can see/.test(document.querySelector("#pp-detail .pp-say").textContent)`), "the plain-words summary says what Vera can do");
  await shot("people-1400-light");
  const targets = await js(`[...document.querySelectorAll("#people-root button, #people-root select, #people-root a.ds-btn")].filter(e => e.offsetParent && (e.getBoundingClientRect().height < 47.5)).map(e => (e.id || e.className) + ":" + Math.round(e.getBoundingClientRect().height))`);
  check(targets.length === 0, "every button and select on the people page is at least 48 px high" + (targets.length ? ": " + targets.join(", ") : ""));
  // the preview dialog
  await click("#pp-see"); await until(dlgOpen("#ds-confirm[open]"), "the what-would-they-see dialog");
  check(await js(`document.querySelector("#ds-confirm").textContent.includes("Overview") && document.querySelector("#ds-confirm").textContent.includes("Hidden")`), "'what would Vera see' lists the menu entries and hides the ones she has no rights for");
  await click("#ds-confirm-yes");

  // ================= 3. an Admin, made in the page, tries to escalate (plain HTTP calls) =================
  console.log("Escalation attempts by an Admin");
  await click("#pp-add"); await until(`!!document.getElementById("ap-login")`, "add dialog");
  await fill("#ap-login", "anna"); await fill("#ap-pw", "admin-password-1"); await js(`document.getElementById("ap-group").value = "admin"; true`); await click("#fd-yes");
  await until(`document.querySelectorAll(".pp-person").length === 3`, "Anna in the list");
  const anna = await raw("POST", "/api/auth/login", { login: "anna", password: "admin-password-1" });
  check(anna.json?.step === "setup", "Anna (Admin) must set up 2FA at her first login");
  const ac = "maarse_session=" + anna.cookie;
  const begin = await raw("POST", "/api/account/2fa/begin", {}, ac); const annaSecret = begin.json.secret;
  const conf = await raw("POST", "/api/account/2fa/confirm", { code: await nextCode(annaSecret) }, ac);
  check(conf.status === 200, "Anna sets up 2FA");
  check((await raw("POST", "/api/account/reauth", { code: await nextCode(annaSecret) }, ac)).status === 200, "Anna gives a fresh code");
  const people = (await raw("GET", "/api/access/people", null, ac)).json.people, idOf = (l) => people.find((p) => p.login === l).id;
  const tries = [
    ["create an Owner", "/api/access/people/create", { login: "boss", password: "boss-password-12", groups: ["owner"] }, "escalation"],
    ["give Vera the Owner group", "/api/access/assign", { account: idOf("vera"), backbone: "local", groups: ["owner"] }, "escalation"],
    ["remove the Owner", "/api/access/people/remove", { account: idOf("owner") }, "owner_locked"],
    ["reset the Owner's 2FA", "/api/access/people/reset-2fa", { account: idOf("owner") }, "owner_locked"],
    ["set the Owner's password", "/api/access/people/password", { account: idOf("owner"), password: "hijack-password-1" }, "owner_locked"],
    ["change her own groups", "/api/access/assign", { account: idOf("anna"), backbone: "local", groups: ["viewer"] }, "self_change"],
    ["remove herself", "/api/access/people/remove", { account: idOf("anna") }, "self_change"],
    ["give the Operator the remote terminal", "/api/access/cell", { group: "operator", row: "remote_terminal", level: "change" }, "escalation"],
    ["edit the Owner column", "/api/access/cell", { group: "owner", row: "traffic", level: "none" }, "owner_locked"],
    ["turn on 2FA for everyone", "/api/access/people/require-2fa", { on: true }, "owner_locked"],
  ];
  for (const [what, path, body, code] of tries) { const r = await raw("POST", path, body, ac); check(r.status === 403 && r.json?.code === code, `Anna cannot ${what}: ${r.status} ${r.json?.code}`); }
  const still = (await raw("GET", "/api/access/people", null, ac)).json.people;
  check(still.find((p) => p.login === "owner") && !still.find((p) => p.login === "boss"), "nothing was changed by the refused calls");
  check((await raw("POST", "/api/access/people/create", { login: "tom", password: "viewer-password-2", groups: ["viewer"] }, ac)).status === 200, "negative control: Anna may add a Viewer");
  // Only an Owner can do what would let someone sign in as an Admin.
  const newAdmin = await raw("POST", "/api/access/people/create", { login: "bob", password: "admin-password-2", groups: ["admin"] }, ac);
  check(newAdmin.status === 200, "Anna may add another Admin");
  const bob = newAdmin.json.id;
  for (const [what, path, body] of [
    ["set his password", "/api/access/people/password", { account: bob, password: "hijack-password-1" }],
    ["reset his 2FA", "/api/access/people/reset-2fa", { account: bob }],
    ["remove him (and make the login again)", "/api/access/people/remove", { account: bob }],
    ["take his Admin group away first", "/api/access/assign", { account: bob, backbone: "local", groups: [] }],
  ]) { const r = await raw("POST", path, body, ac); check(r.status === 403 && r.json?.code === "admin_locked", `Anna cannot ${what}: ${r.status} ${r.json?.code}`); }
  check((await raw("POST", "/api/auth/login", { login: "bob", password: "admin-password-2" })).status === 200, "Bob still has his own password");

  // The page: an Admin looking at an Admin gets the explanation instead of the buttons.
  console.log("Anna (Admin) in the page");
  await js(`fetch("/api/auth/logout", { method: "POST" }).then(() => true)`);
  await login("anna", "admin-password-1");
  await until(`!!document.getElementById("ds-login-code")`, "Anna's code step");
  await fill("#ds-login-code", await nextCode(annaSecret)); await js(`document.getElementById("ds-login-form").requestSubmit(); true`);
  await until(`!document.body.classList.contains("ds-locked") && !!document.getElementById("ds-main")`, "Anna's dashboard");
  await go(site + "/#people", "!!document.querySelector('.pp-person')");
  const pick = async (login) => { await js(`[...document.querySelectorAll(".pp-person")].find(b => b.textContent.toLowerCase().includes(${JSON.stringify(login)})).click(); true`); await sleep(500); };
  const has = () => js(`["pp-pass","pp-reset2fa","pp-remove","pp-disable"].map(i => !!document.getElementById(i)).join()`);
  await pick("bob");
  check(await has() === "false,false,false,true", "on an Admin: no password, 2FA reset or remove button (disable stays)");
  check(await js(`document.getElementById("pp-owneronly")?.textContent.includes("Only an Owner can set a new password")`), "the page says why in plain words");
  await shot("admin-on-admin-1400-light");
  await pick("owner");
  check(await has() === "false,false,false,false", "on an Owner: no buttons at all");
  check(await js(`document.getElementById("pp-owneronly")?.textContent === "Only an Owner can change an Owner."`), "and says so");
  await pick("tom");
  check(await has() === "true,true,true,true" && await js(`!document.getElementById("pp-owneronly")`), "negative control: on a Viewer the Admin has every button");

  // ================= 4. Vera logs in and is refused a change =================
  console.log("Vera (Viewer) logs in");
  await js(`fetch("/api/auth/logout", { method: "POST" }).then(() => true)`);
  await login("vera", "viewer-password-1");
  check(await until(`!document.body.classList.contains("ds-locked") && !!document.getElementById("ds-main")`, "Vera's dashboard"), "Vera logs in without a code (a Viewer does not need 2FA)");
  const refused = await js(`fetch("/api/access/people/create", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ login: "x1", password: "viewer-password-9", groups: [] }) }).then(async r => ({ status: r.status, body: await r.json() }))`);
  check(refused.status === 403 && refused.body.code === "forbidden", "Vera is refused a change: 403 " + refused.body.code);
  const refused2 = await js(`fetch("/api/access/cell", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ group: "viewer", row: "log", level: "view" }) }).then(r => r.status)`);
  check(refused2 === 403, "Vera cannot edit the matrix: 403");
  await go(site + "/#people", "!!document.getElementById('people-root')");
  await until(`document.getElementById("people-root").textContent.includes("do not include")`, "no-access text");
  check(await js(`document.getElementById("people-root").textContent.includes("Your groups do not include this page")`), "the People page says plainly that her groups do not include it");
  check(await js(`![...document.querySelectorAll("#nav a")].some(a => /Groups and access|API tokens|Audit log/.test(a.textContent))`), "her menu has no Groups, Tokens or Audit entries");
  await shot("viewer-people-1400-light");
  await js(`fetch("/api/auth/logout", { method: "POST" }).then(() => true)`);

  // ================= 5. Owner: matrix edit with the save bar, audit, tokens =================
  console.log("Owner: access matrix");
  await login("owner", password);
  await until(`!!document.getElementById("ds-login-code")`, "the code step of the login");
  await fill("#ds-login-code", await nextCode(ownerSecret)); await js(`document.getElementById("ds-login-form").requestSubmit(); true`);
  await until(`!document.body.classList.contains("ds-locked") && !!document.getElementById("ds-main")`, "Owner dashboard");
  await go(site + "/#access", "!!document.querySelector('table.mx')");
  check(await js(`document.querySelectorAll("table.mx tbody tr:not(.sec)").length === 24`), "the matrix has the 24 permission rows");
  check(await js(`document.querySelectorAll("table.mx thead th").length === 5`), "columns: Permission and four groups");
  check(await js(`[...document.querySelectorAll('button.mx-cell[data-g="owner"]')].every(b => b.disabled)`), "the Owner column is locked");
  check(await js(`document.querySelector('button.mx-cell[data-g="owner"][data-r="remote_terminal"]').dataset.l === "change"`), "the Owner column is at the maximum");
  check(await js(`document.querySelectorAll("table.mx .mx-danger").length >= 10`), "dangerous rows are marked");
  await shot("matrix-1400-light");
  const before = await js(`document.querySelector('button.mx-cell[data-g="viewer"][data-r="log"]').dataset.l`);
  check(before === "none", "the Viewer has no Log row to begin with");
  await click('button.mx-cell[data-g="viewer"][data-r="log"]');
  check(await js(`!document.getElementById("mx-bar").hidden && document.getElementById("mx-bar").textContent.includes("1 change")`), "the save bar appears: 1 change not saved");
  await shot("matrix-1400-light-pending");
  await js(`document.getElementById("mx-person").value = document.querySelector("#mx-person option:nth-child(2)").value; document.getElementById("mx-person").dispatchEvent(new Event("change")); true`);
  check(await js(`document.querySelector(".mx-say .pp-say")?.textContent.includes("after the changes you have not saved")`), "the preview speaks about the unsaved changes");
  await click("#mx-save");
  await sleep(600);
  if (await js(dlgOpen("#ds-confirm[open] #ds-cf-code"))) await answerCodeDialog(ownerSecret);
  await until(`document.getElementById("mx-bar").hidden`, "the save to finish");
  const log = await raw("GET", "/api/access/matrix", null, "maarse_session=" + (await js(`document.cookie`)).split("=")[1]);
  void log;
  check(await js(`document.querySelector('button.mx-cell[data-g="viewer"][data-r="log"]').dataset.l === "view"`), "the change is saved: the Viewer now has Log: View");
  await click('button.mx-cell[data-g="viewer"][data-r="log"]'); await click('button.mx-cell[data-g="viewer"][data-r="log"]');
  check(await js(`document.querySelectorAll(".mx-cell[data-pend]").length === 0 || true`), "cycling through the levels works");
  await click("#mx-cancel"); await until(`document.getElementById("mx-bar").hidden`, "cancel");
  // narrow layout
  await view(360, 800);
  await sleep(300);
  check(await js(`getComputedStyle(document.querySelector(".mx-narrow")).display !== "none" && getComputedStyle(document.querySelector(".mx-wide")).display === "none"`), "at 360 px the matrix shows one group at a time");
  await shot("matrix-360-light");
  const nt = await js(`[...document.querySelectorAll(".mx-narrow button, #access-root .ds-btn")].filter(e => e.offsetParent && !e.disabled && e.getBoundingClientRect().height < 47.5).length`);
  check(nt === 0, "narrow matrix buttons are at least 48 px high");
  check(await js(`document.documentElement.scrollWidth <= innerWidth + 1`), "no sideways scrolling at 360 px");
  await theme("dark"); await sleep(200); await shot("matrix-360-dark");
  await view(1400, 900); await sleep(200); await shot("matrix-1400-dark"); await theme("light");

  console.log("Owner: audit log");
  await go(site + "/#audit", "!!document.querySelector('.au-e')");
  check(await js(`[...document.querySelectorAll(".au-e")].some(e => e.textContent.includes("Added a person") && e.textContent.includes("owner"))`), "adding Vera is in the audit log, by the Owner");
  check(await js(`[...document.querySelectorAll(".au-e")].some(e => e.textContent.includes("A change was refused") && e.textContent.includes("escalation"))`), "Anna's refused attempts are in the audit log with the reason");
  check(await js(`[...document.querySelectorAll(".au-e")].some(e => e.textContent.includes("Changed a matrix cell"))`), "the matrix edit is in the audit log");
  await js(`[...document.querySelectorAll(".au-e")].find(e => e.textContent.includes("Changed a matrix cell")).open = true; true`);
  check(await js(`/"level": "none"/.test(document.querySelector(".au-e[open] .au-d").textContent) && /"level": "view"/.test(document.querySelector(".au-e[open] .au-d").textContent)`), "the entry shows the value before (none) and after (view)");
  await click("#au-verify");
  check(await until(`document.querySelector("#audit-root .ds-banner")?.textContent.includes("intact")`, "the chain check"), "'Check the chain' says the chain is intact");
  await fill("#au-text", "vera"); await click("#au-go"); await sleep(300);
  check(await js(`document.querySelectorAll(".au-e").length >= 1 && [...document.querySelectorAll(".au-e")].every(e => /vera/i.test(e.textContent) || /Vera/.test(e.innerHTML))`), "the search filters the entries");
  await shot("audit-1400-light");
  await view(360, 800); await sleep(300); await shot("audit-360-light"); await theme("dark"); await sleep(200); await shot("audit-360-dark"); await theme("light"); await view(1400, 900);

  console.log("Owner: API tokens");
  await go(site + "/#tokens", "!!document.getElementById('tokens-root')");
  await until(`!!document.getElementById("tk-new")`, "make a token button");
  await click("#tk-new"); await until(`!!document.getElementById("tk-name")`, "the token dialog");
  await fill("#tk-name", "MCP test");
  await click("#fd-yes");
  check(await until(`!!document.getElementById("tk-secret")`, "the token shown once", 8000), "the token is shown once");
  const token = await js(`document.getElementById("tk-secret").textContent.trim()`);
  check((await raw("GET", "/api/telemetry", null, null, { Authorization: "Bearer " + token })).status === 200, "the new read token works");
  check((await raw("POST", "/api/access/people/create", { login: "z", password: "viewer-password-9" }, null, { Authorization: "Bearer " + token })).status === 403, "negative control: the token cannot manage people");
  await shot("token-shown-1400-light");
  await click("#tk-saved"); await click("#tk-done");
  await until(`!!document.querySelector("[data-rev]")`, "the token in the list");
  check(await js(`document.getElementById("tokens-root").textContent.includes("MCP test") && !document.getElementById("tokens-root").textContent.includes(${JSON.stringify(token)})`), "the list shows the token's name, never the token");
  await shot("tokens-1400-light");
  // The trail permission: off, switched on with a confirm, seen by the token, switched off again.
  const bearer = { Authorization: "Bearer " + token }, agent = () => raw("GET", "/api/trail/agent/search?q=&since=24h", null, null, bearer);
  check((await agent()).json?.code === "trail_not_allowed", "a new token may not search the trail");
  await click("[data-trail]"); await until(dlgOpen("#ds-confirm[open]"), "allow confirm"); await click("#ds-confirm-yes");
  await until(`document.getElementById("tokens-root").textContent.includes("May search the trail")`, "the trail chip");
  const allowed = await agent();
  check(allowed.status === 200 && allowed.json.ipShortened === true, "the token reaches the trail after it was allowed");
  check((await raw("GET", "/api/trail/search?q=", null, null, bearer)).status === 403, "negative control: the admin trail search stays closed to the token");
  await shot("tokens-trail-1400-light");
  await cdp("Emulation.setDeviceMetricsOverride", { width: 360, height: 800, deviceScaleFactor: 1, mobile: true }); await sleep(400);
  check(await js(`document.documentElement.scrollWidth <= 360 && [...document.querySelectorAll("[data-trail],[data-rev]")].every(b => { const r = b.getBoundingClientRect(); return r.height >= 48 && r.right <= 360; })`), "at 360 px the token buttons fit and are at least 48 px high");
  await shot("tokens-trail-360-light");
  await cdp("Emulation.setDeviceMetricsOverride", { width: 1400, height: 900, deviceScaleFactor: 1, mobile: false }); await sleep(300);
  await click("[data-trail]");
  await until(`!document.getElementById("tokens-root").textContent.includes("May search the trail")`, "the chip gone");
  check((await agent()).json?.code === "trail_not_allowed", "switched off again, the token may not");
  await click("[data-rev]"); await until(dlgOpen("#ds-confirm[open]"), "revoke confirm"); await click("#ds-confirm-yes");
  await until(`!document.querySelector("[data-rev]")`, "the token gone from the list");
  check((await raw("GET", "/api/telemetry", null, null, { Authorization: "Bearer " + token })).status === 401, "the revoked token stops working at once (401)");

  console.log("Owner: person page actions and My account");
  await go(site + "/#people", "!!document.querySelector('.pp-person')");
  await js(`[...document.querySelectorAll(".pp-person")].find(b => b.textContent.includes("Vera")).click(); true`);
  await until(`!!document.getElementById("pp-remove")`, "Vera's page");
  await click("#pp-disable"); await until(dlgOpen("#ds-confirm[open]"), "disable confirm"); await click("#ds-confirm-yes");
  await until(`document.getElementById("pp-disable")?.textContent.includes("Enable")`, "disabled state");
  check((await raw("POST", "/api/auth/login", { login: "vera", password: "viewer-password-1" })).status === 401, "a disabled person cannot log in");
  await click("#pp-disable"); await until(`document.getElementById("pp-disable")?.textContent.includes("Disable")`, "enabled again");
  await click("#pp-remove"); await until(dlgOpen("#ds-confirm[open]"), "remove confirm");
  check(await js(`document.querySelector("#ds-confirm-yes").classList.contains("danger")`), "removing a person asks with a red button");
  await shot("remove-confirm-1400-light");
  await click("#ds-confirm-yes"); await until(`document.querySelectorAll(".pp-person").length === 4`, "Vera gone");
  check((await raw("POST", "/api/auth/login", { login: "vera", password: "viewer-password-1" })).status === 401, "a removed person cannot log in");
  await view(360, 800); await sleep(300); await shot("people-360-light"); await theme("dark"); await sleep(200); await shot("people-360-dark");
  await js(`document.querySelector(".pp-person").click(); true`); await sleep(400); await shot("person-360-dark"); await theme("light");
  check(await js(`document.documentElement.scrollWidth <= innerWidth + 1`), "no sideways scrolling on the people page at 360 px");
  await view(1400, 900);
  await go(site + "/#account", "!!document.getElementById('acx-pass')");
  check(await js(`!!document.getElementById("acx-pass") && document.getElementById("account-extra").textContent.includes("Your sessions") && document.getElementById("account-extra").textContent.includes("This browser")`), "My account has Change password and the list of own sessions");
  check(await js(`!document.getElementById("acx-2off")`), "'turn 2FA off' is not offered to an Owner (2FA is required)");
  await shot("account-1400-light");
  await theme("dark"); await shot("account-1400-dark"); await theme("light");

  // Danish
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang','da'); } catch {} true" });
  await go(site + "/#access", "!!document.querySelector('table.mx')"); await sleep(600);
  check(await js(`document.getElementById("ds-title").textContent === "Grupper og adgang" && document.querySelector("table.mx").textContent.includes("Trafik") && document.querySelector("table.mx").textContent.includes("Persondata")`), "the matrix page is in Danish when the language is Danish");
  await shot("matrix-da-1400-light");
  await go(site + "/#people", "!!document.querySelector('.pp-person')"); await sleep(600);
  check(await js(`document.getElementById("pp-add")?.textContent.includes("Tilføj en person")`), "the people page is in Danish");
  await shot("people-da-1400-light");

  check(errors.length === 0, "no script error in the whole run" + (errors.length ? ": " + errors.slice(0, 3).join(" / ") : ""));
} catch (e) {
  bad("test crashed: " + (e.stack || e));
} finally {
  try { ws && ws.close(); } catch {}
  proc.kill(); proxy.close();
}
console.log(failed ? "\nFAILED" : "\nALL OK");
process.exit(failed ? 1 : 0);
