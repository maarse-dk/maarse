// Remote control from the hub to a connected backbone (work package 3C of the dashboard redesign), end to end with two
// real maarse-server programs that this script starts itself (fresh data folders, loopback only) and stops again:
//
//   cargo build -p maarse-host --bin maarse-server
//   node tools/dashboard_remote_test.mjs <path to maarse-server(.exe)> [screenshot folder]
//
// Through the API: the second key (ceiling read only refuses, raised ceiling accepts, lowered refuses again), the first key
// (a viewer of that backbone, and a person with no group there), a real restart and a real settings file replaced on the
// backbone, actions that fail there, and the audit log of both sides. In headless Edge/Chrome: the Remote control controls
// (greyed out with the reason, a restart with the red dialog, the terminal dialog), 1400 and 360 px, light, dark, Danish.
// No radio, no MeshCore gateway and no internet: firmware installs and terminal output are not exercised here.
// Requires Node 22+ (WebSocket).
import { spawn, spawnSync } from "node:child_process";
import { createHmac } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import http from "node:http";
import net from "node:net";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const [exeArg, shots] = process.argv.slice(2);
if (!exeArg || !existsSync(exeArg)) { console.error("Usage: node tools/dashboard_remote_test.mjs <maarse-server> [screenshot folder]"); process.exit(2); }
const exe = resolve(exeArg);
const password = "testpass123";
const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const browser = [process.env.BROWSER, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome", "/usr/bin/microsoft-edge"].filter(Boolean).find((b) => existsSync(b));
if (shots) mkdirSync(shots, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let failed = false;
const ok = (m) => console.log("  OK  " + m);
const bad = (m) => { failed = true; console.log("  FAIL " + m); };
const check = (c, m) => (c ? ok(m) : bad(m));

// ---------- the two servers ----------
const freePort = () => new Promise((r) => { const s = net.createServer(); s.listen(0, "127.0.0.1", () => { const p = s.address().port; s.close(() => r(p)); }); });
const work = mkdtempSync(join(tmpdir(), "maarse-dsrc-"));
const servers = [];
let stopping = false;
async function server(name, extra) {
  const dir = join(work, name), http_ = await freePort(), mesh = await freePort();
  mkdirSync(dir, { recursive: true });
  const made = spawnSync(exe, ["--set-admin-password", password, "--data", dir], { encoding: "utf8" });
  if (made.status !== 0) throw new Error("could not set the password: " + made.stderr);
  // --service: a restart ends the program with code 75 and this script starts it again, as a service manager would.
  const args = ["--data", dir, "--http", `127.0.0.1:${http_}`, "--listen", `127.0.0.1:${mesh}`, "--public-addr", `127.0.0.1:${mesh}`, "--service", ...extra];
  const s = { name, dir, base: `http://127.0.0.1:${http_}`, mesh: `127.0.0.1:${mesh}`, child: null, restarts: 0 };
  const start = () => {
    s.child = spawn(exe, args, { stdio: "ignore" });
    s.child.on("exit", (code) => { if (!stopping && code === 75) { s.restarts++; start(); } });
  };
  start();
  servers.push(s);
  await up(s);
  return s;
}
async function up(s) { for (let i = 0; i < 150; i++) { try { await fetch(s.base + "/login"); return; } catch { await sleep(200); } } throw new Error(s.name + " did not start"); }

// ---------- two-step login of an owner, over the API ----------
function base32(text) { const a = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"; let bits = ""; for (const c of text.replace(/[\s=]/g, "").toUpperCase()) bits += a.indexOf(c).toString(2).padStart(5, "0"); const out = []; for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); }
function totp(secret, offset = 0) { const counter = Math.floor(Date.now() / 30000) + offset; const b = Buffer.alloc(8); b.writeBigUInt64BE(BigInt(counter)); const h = createHmac("sha1", base32(secret)).update(b).digest(); const o = h[19] & 15; return String((h.readUInt32BE(o) & 0x7fffffff) % 1000000).padStart(6, "0"); }
async function owner(base) {
  const call = async (cookie, method, path, body) => { const r = await fetch(base + path, { method, redirect: "manual", headers: { "Content-Type": "application/json", ...(cookie ? { Cookie: "maarse_session=" + cookie } : {}) }, body: body === undefined ? undefined : JSON.stringify(body) }); let json = null; try { json = await r.json(); } catch {} return { status: r.status, json, cookie: (r.headers.get("set-cookie") || "").match(/maarse_session=([^;]+)/)?.[1] }; };
  const login = await call(null, "POST", "/api/auth/login", { login: "owner", password });
  if (login.status !== 200) throw new Error("login failed: " + base + " " + JSON.stringify(login.json));
  let cookie = login.cookie;
  const begin = await call(cookie, "POST", "/api/account/2fa/begin", { password });
  if (begin.status !== 200) throw new Error("2fa begin: " + JSON.stringify(begin.json));
  const secret = begin.json.secret;
  let confirm = await call(cookie, "POST", "/api/account/2fa/confirm", { code: totp(secret) });
  if (confirm.status !== 200) { await sleep(31000); confirm = await call(cookie, "POST", "/api/account/2fa/confirm", { code: totp(secret) }); }
  if (confirm.status !== 200) throw new Error("2fa confirm: " + JSON.stringify(confirm.json));
  if (confirm.cookie) cookie = confirm.cookie;
  return { cookie, secret, call: (m, p, b) => call(cookie, m, p, b), // A code works once, so a second reauth in the same 30 s waits for the next one.
    reauth: async () => { for (let round = 0; round < 3; round++) { for (const off of [0, 1]) { const r = await call(cookie, "POST", "/api/account/reauth", { code: totp(secret, off) }); if (r.status === 200) return r; } await sleep(31000); } throw new Error("reauth failed"); } };
}
const proxyFor = async (base, who) => { const real = new URL(base); const proxy = http.createServer((req, res) => {
  const path = req.url.split("?")[0];
  if (req.method === "GET" && (path === "/" || path === "/login")) { res.writeHead(200, { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" }); res.end(readFileSync(join(root, "maarse-client", "server.html"), "utf8").replace("</body>", `<script>\n${readFileSync(join(root, "maarse-host", "src", "wardriving", "dashboard.js"), "utf8")}</script>\n</body>`)); return; }
  const file = path === "/i18n.js" ? join(root, "maarse-client", "i18n.js") : /^\/i18n\/[a-z-]+\.json$/.test(path) ? join(root, path.slice(1)) : null;
  if (req.method === "GET" && file && existsSync(file)) { res.writeHead(200, { "Content-Type": file.endsWith(".js") ? "text/javascript; charset=utf-8" : "application/json; charset=utf-8", "Cache-Control": "no-store" }); res.end(readFileSync(file)); return; }
  const headers = { ...req.headers, host: real.host }; delete headers["accept-encoding"]; headers.cookie = "maarse_session=" + who.cookie; if (headers.origin) headers.origin = "http://" + real.host;
  const up = http.request({ host: real.hostname, port: real.port, path: req.url, method: req.method, headers }, (r) => { res.writeHead(r.statusCode, r.headers); r.pipe(res); });
  up.on("error", () => { res.writeHead(502); res.end(); });
  req.pipe(up);
  });
  await new Promise((r) => proxy.listen(0, "127.0.0.1", r));
  return { proxy, url: `http://127.0.0.1:${proxy.address().port}` };
};

let proxy, proc, ws;
try {
  const hub = await server("hub", ["--hub-feed", "off"]);
  const feedPort = await freePort();
  const seen = await server("seen", ["--hub-feed", `127.0.0.1:${feedPort}`, "--peer", hub.mesh]);
  const hubOwner = await owner(hub.base), seenOwner = await owner(seen.base);
  await seenOwner.reauth(); await hubOwner.reauth();
  const pairing = await seenOwner.call("POST", "/api/backbones/pairing", { name: "seen-bb", host: "localhost" });
  if (pairing.status !== 200) throw new Error("pairing code: " + JSON.stringify(pairing.json));
  const connected = await hubOwner.call("POST", "/api/connected/connect", { code: pairing.json.code, name: "North" });
  check(connected.status === 200 && connected.json.visibleToYou === true, "connected, and the Owner of all backbones sees it");
  const bb = connected.json.backbone.id;
  const hubId = (await seenOwner.call("GET", "/api/backbones/hubs")).json.hubs[0].id;
  const send = (who, action, args = {}) => who.call("POST", "/api/connected/command", { id: bb, action, args });
  const ceiling = async (level) => { const r = await seenOwner.call("POST", "/api/backbones/hubs/ceiling", { id: hubId, level, duration: level === "read" ? "" : "1h" }); if (r.status !== 200) bad("ceiling " + level + ": " + JSON.stringify(r.json)); };
  const restarted = async (before) => { for (let i = 0; i < 100 && seen.restarts === before; i++) await sleep(200); await up(seen); return seen.restarts > before; };

  console.log("The second key: the ceiling of the backbone");
  let r = await send(hubOwner, "restart");
  check(r.status === 200 && r.json.outcome === "refused" && r.json.code === "ceiling" && r.json.needs === "restart_firmware", "read only refuses a restart: " + JSON.stringify(r.json));
  check(seen.restarts === 0, "and nothing restarted");
  await ceiling("settings");
  r = await send(hubOwner, "restart");
  check(r.json.outcome === "refused" && r.json.ceiling === "settings", "ceiling settings still refuses a restart");
  r = await send(hubOwner, "settings.set", { text: "--block 10.9.9.9\n" });
  check(r.json.outcome === "refused" && r.json.code === "protected_option" && r.json.needs === "everything", "ceiling settings refuses an option that is not harmless: " + r.json.message);
  await ceiling("everything");
  r = await send(hubOwner, "restart");
  check(r.status === 200 && r.json.outcome === "done", "raised: the restart is accepted: " + JSON.stringify(r.json));
  check(await restarted(0), "and the backbone really restarted");
  r = await send(hubOwner, "settings.set", { text: "--admin-bogus\n" });
  check(r.json.outcome === "refused" && seen.restarts === 1, "a settings file the backbone cannot read is refused there: " + r.json.message);
  r = await send(hubOwner, "settings.set", { text: "# written by the hub\n" });
  check(r.json.outcome === "done", "a settings file is accepted: " + JSON.stringify(r.json));
  check(await restarted(1), "the backbone restarted with it");
  check(readFileSync(join(seen.dir, "settings.txt"), "utf8").includes("written by the hub"), "settings.txt on the backbone holds it");
  r = await send(hubOwner, "radio.firmware", { op: "stop" });
  check(r.json.outcome === "done", "a radio firmware action reaches the firmware code: " + JSON.stringify(r.json).slice(0, 120));
  r = await send(hubOwner, "gateway.terminal", { gateway: "g1", command: "set wifi.pwd hunter2secret" });
  check(r.status === 200 && r.json.outcome === "refused" && !!r.json.message, "a gateway that is not there is said as it is: " + r.json.message);
  await ceiling("read");
  r = await send(hubOwner, "restart");
  check(r.json.code === "ceiling", "lowered again: refused at once");

  console.log("The first key: the groups on that backbone");
  const person = async (login, onBackbone) => {
    const made = await hubOwner.call("POST", "/api/access/people/create", { login, display: login, password: "a long test password 1", groups: ["viewer"] });
    if (made.status !== 200) throw new Error("create " + login + ": " + JSON.stringify(made.json));
    if (onBackbone) { const a = await hubOwner.call("POST", "/api/access/assign", { account: made.json.id, backbone: bb, groups: [onBackbone] }); if (a.status !== 200) throw new Error("assign: " + JSON.stringify(a.json)); }
    const login_ = await fetch(hub.base + "/api/auth/login", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ login, password: "a long test password 1" }) });
    const cookie = (login_.headers.get("set-cookie") || "").match(/maarse_session=([^;]+)/)?.[1];
    return { call: async (method, path, body) => { const res = await fetch(hub.base + path, { method, headers: { "Content-Type": "application/json", Cookie: "maarse_session=" + cookie }, body: body === undefined ? undefined : JSON.stringify(body) }); let json = null; try { json = await res.json(); } catch {} return { status: res.status, json }; } };
  };
  const vera = await person("vera", "viewer"), lone = await person("lone", null);
  let list = await vera.call("GET", "/api/connected/backbones");
  check(list.json.backbones.length === 1 && Object.values(list.json.backbones[0].mayAsk).every((v) => v === false) && !list.json.backbones[0].mayManage, "a viewer of that backbone sees it and may ask for nothing");
  r = await send(vera, "restart");
  check(r.status === 403 && r.json.code === "forbidden", "her command is refused by the hub");
  list = await lone.call("GET", "/api/connected/backbones");
  check(list.status === 200 && list.json.backbones.length === 0, "a viewer of this server only sees no connected backbone");
  check((await lone.call("GET", "/api/connected/series?backbone=" + bb + "&minutes=60")).status === 404, "not its series either");
  check(!JSON.stringify((await lone.call("GET", "/api/connected/graph")).json).includes(bb), "nor in the link graph");
  check((await send(lone, "restart")).status === 404, "and cannot command it");

  console.log("The audit logs of both sides");
  const hubLog = readFileSync(join(hub.dir, "audit.jsonl"), "utf8"), seenLog = readFileSync(join(seen.dir, "audit.jsonl"), "utf8");
  check(["hub.command.restart", "hub.command.settings.set", "hub.command.gateway.terminal"].every((a) => hubLog.includes(a)), "the hub has its entries");
  check(hubLog.includes('"outcome":"denied"') && hubLog.includes('"actor":"vera"'), "also the refused one, with the person's name");
  check(seenLog.includes("remote.restart") && /hub [^"]+ states this was owner/.test(seenLog), "the backbone has its entries with the person's name");
  check(!hubLog.includes("hunter2secret") && !seenLog.includes("hunter2secret"), "the password in the terminal line is in neither");

  if (!browser) { console.log("SKIPPED: the browser part (set BROWSER=<path>)"); } else {
  const made_ = await proxyFor(hub.base, hubOwner); proxy = made_.proxy; const url = made_.url;
const port = 9461 + Math.floor(Math.random() * 40);
const tmp = mkdtempSync(join(tmpdir(), "maarse-dsrc-br-"));
proc = spawn(browser, ["--headless=new", "--disable-gpu", "--no-first-run", `--remote-debugging-port=${port}`, "--user-data-dir=" + tmp, "about:blank"], { stdio: "ignore" });
let id = 0; const pending = new Map(); const errors = [];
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
  const until = async (expression, what, ms = 15000) => { for (let t = 0; t < ms; t += 150) { if (await js(expression)) return true; await sleep(150); } bad("timeout waiting for " + what + (errors.length ? " (page error: " + String(errors[errors.length - 1]).slice(0, 200) + ")" : "")); return false; };
  const shot = async (name) => { if (!shots) return; const r = await cdp("Page.captureScreenshot", { format: "png" }); writeFileSync(join(shots, name + ".png"), Buffer.from(r.result.data, "base64")); };
  const view = (w, h) => cdp("Emulation.setDeviceMetricsOverride", { width: w, height: h, deviceScaleFactor: 1, mobile: w < 600 });
  const click = (sel) => js(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); if (!e) return false; e.click(); return true; })()`);
  const typeInto = (sel, text) => js(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); e.focus(); e.value = ${JSON.stringify(text)}; e.dispatchEvent(new Event("input", {bubbles:true})); return true; })()`);
  const theme = (t) => js(`localStorage.setItem("maarse.ds.theme", ${JSON.stringify(t)}); document.querySelector('[data-theme-set="${t}"]')?.click(); true`);
  await cdp("Network.enable"); await cdp("Page.enable"); await cdp("Runtime.enable");
  await cdp("Emulation.setEmulatedMedia", { features: [{ name: "prefers-reduced-motion", value: "reduce" }] });
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang','en'); } catch {} true" });
  const remoteTab = async () => { await until(`!!document.querySelector('#bb-detail [data-seg="remote"]')`, "the backbone's details", 20000); await click('#bb-detail [data-seg="remote"]'); await until(`!!document.getElementById("bb-cmds")`, "the controls"); };
  const restartBtn = `#bb-cmds [data-cmd="restart"]`;
  await view(1400, 900);
  await cdp("Page.navigate", { url: url + "/#backbones" });
  await remoteTab();
  await click("#bb-retry"); await sleep(2500);
  check(await js(`document.querySelector('${restartBtn}').disabled && document.getElementById("bb-cmds").textContent.includes("This needs")`), "read only: the buttons are greyed out and say why");
  await shot("1400-light-greyed");
  await ceiling("everything");
  await click("#bb-retry");
  await until(`!document.querySelector('${restartBtn}').disabled`, "the raised ceiling reaching the page", 30000);
  const before = seen.restarts;
  await click(restartBtn);
  await until(`!!document.querySelector("#ds-confirm[open]")`, "the restart dialog");
  check(await js(`document.querySelector("#ds-confirm-yes").classList.contains("danger") && document.querySelector("#ds-confirm").textContent.includes("North")`), "a red button, and the dialog names the backbone");
  await shot("1400-light-restart-confirm");
  await click("#ds-confirm-yes");
  // The session's code is still fresh from the connect above, so no code dialog is expected.
  await until(`document.getElementById("bb-result")?.dataset.outcome === "done"`, "the result", 30000);
  check(await js(`document.getElementById("bb-result").textContent.includes("accepted the restart")`), "the page says it was accepted (not that it has happened)");
  check(await restarted(before), "the backbone restarted");
  await shot("1400-light-result");
  await click("#bb-retry"); await sleep(2500);
  await until(`!document.querySelector('${restartBtn}').disabled`, "the controls again", 30000);
  await ceiling("read");
  // The page has not heard of it yet: the backbone itself refuses.
  await click(restartBtn); await until(`!!document.querySelector("#ds-confirm[open]")`, "the dialog"); await click("#ds-confirm-yes");
  await until(`document.getElementById("bb-result")?.dataset.outcome === "refused"`, "the refusal", 30000);
  check(await js(`document.getElementById("bb-result").textContent.includes("refused it") && document.getElementById("bb-result").textContent.includes("Read only")`), "the refusal is said with what the backbone allows");
  await shot("1400-light-refused");
  await ceiling("everything"); await click("#bb-retry"); await sleep(2500);
  await until(`!!document.querySelector('#bb-cmds [data-cmd="radiocheck"]:not([disabled])')`, "the controls", 30000);
  await js(`document.querySelector('[data-cmd="radiostop"]').click(); true`);
  await until(`document.getElementById("bb-result")?.textContent.includes("accepted it")`, "stop accepted", 30000);
  for (const [w, h, t, lang] of [[1400, 900, "dark", "en"], [360, 740, "light", "en"], [360, 740, "dark", "en"], [360, 740, "light", "da"]]) {
    await cdp("Page.addScriptToEvaluateOnNewDocument", { source: `try { localStorage.setItem('maarse:lang','${lang}'); } catch {} true` });
    await view(w, h); await theme(t); await cdp("Page.reload"); await remoteTab(); await theme(t); await sleep(500);
    await js(`document.getElementById("bb-cmds").scrollIntoView(); true`); await sleep(300);
    await shot(`${w}-${t}-${lang}-controls`);
    check(await js(`document.documentElement.scrollWidth <= innerWidth + 1`), `no sideways scroll at ${w} px ${t} ${lang}`);
    check(await js(`[...document.querySelectorAll("#bb-cmds .ds-btn")].every(b => !b.offsetParent || b.getBoundingClientRect().height >= 48)`), "every button is 48 px high");
  }
  // The settings dialog (Advanced only) at 360 px: its buttons stay reachable.
  await js(`document.body.dataset.adv = "1"; document.querySelector('[data-cmd="settings"]').click(); true`);
  await until(`!!document.querySelector("#bb-cmd[open]")`, "the settings dialog"); await shot("360-light-da-settings");
  check(await js(`(() => { const d = document.getElementById("bb-cmd"), r = d.querySelector(".ds-foot .danger").getBoundingClientRect(); return r.bottom <= innerHeight + 1 && d.scrollWidth <= d.clientWidth + 1; })()`), "the red button is on screen and the dialog does not scroll sideways");
  await js(`document.getElementById("bb-cmd").close(); true`);
  check(errors.length === 0, "no script error in the page" + (errors.length ? ": " + String(errors[0]).slice(0, 200) : ""));
  }
} finally {
  stopping = true;
  try { ws?.close(); } catch {}
  proc?.kill();
  proxy?.close();
  for (const s of servers) s.child?.kill();
  await sleep(500);
  try { rmSync(work, { recursive: true, force: true }); } catch {}
}
console.log(failed ? "FAILED" : "PASSED");
process.exit(failed ? 1 : 0);
