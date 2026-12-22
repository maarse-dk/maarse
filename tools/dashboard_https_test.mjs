// The dashboard's own HTTPS (maarse-host/src/dashboard_tls.rs) against a real maarse-server that this test starts
// (fresh data folder, removed again) and a headless Edge/Chrome.
//
//   node tools/dashboard_https_test.mjs <path to maarse-server(.exe)> [screenshot folder]
//
// "Another computer" is this computer's own LAN address: the server sees a connection that is not from localhost.
// The test trusts nothing on this computer: Node checks the certificate chain against the downloaded authority, and
// the browser is told to continue past the warning (as a person would). Windows may ask about the firewall for the
// test server; the answer does not matter here. Requires Node 22+.
import { spawn, spawnSync } from "node:child_process";
import { createHmac } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import http from "node:http";
import https from "node:https";
import net from "node:net";
import { networkInterfaces, tmpdir } from "node:os";
import { join } from "node:path";

const [server, shots] = process.argv.slice(2);
if (!server || !existsSync(server)) { console.error("Usage: node tools/dashboard_https_test.mjs <path to maarse-server> [screenshot folder]"); process.exit(2); }
const browser = [process.env.BROWSER, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome", "/usr/bin/microsoft-edge"].filter(Boolean).find((b) => existsSync(b));
const lan = Object.values(networkInterfaces()).flat().find((a) => a.family === "IPv4" && !a.internal && !a.address.startsWith("169.254."))?.address;
if (!browser || !lan) { console.log("SKIPPED: needs Edge/Chrome and a LAN address"); process.exit(0); }
if (shots) mkdirSync(shots, { recursive: true });

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let failed = false;
const check = (c, m, detail = "") => { if (!c) failed = true; console.log((c ? "  OK   " : "  FAIL ") + m + (c || !detail ? "" : " [" + detail + "]")); };
const until = async (what, f, ms = 15000) => { const end = Date.now() + ms; for (;;) { try { const v = await f(); if (v) return v; } catch {} if (Date.now() > end) throw new Error("timed out: " + what); await sleep(150); } };

const PASSWORD = "a long test password";
const CERT = "dashboard-tls-cert.pem", KEY = "dashboard-tls-key.pem";
const work = mkdtempSync(join(tmpdir(), "maarse-https-test-"));
const data = join(work, "data");
mkdirSync(data);
const port = await new Promise((r) => { const s = net.createServer().listen(0, "127.0.0.1", () => { const p = s.address().port; s.close(() => r(p)); }); });
{
  const set = spawnSync(server, ["--set-admin-password-stdin", "--data", data], { input: PASSWORD + "\n", encoding: "utf8" });
  if (set.status !== 0) { console.error("could not set the password: " + set.stderr); process.exit(1); }
}
let proc = null, log = "";
async function startServer() {
  log = "";
  proc = spawn(server, ["--data", data, "--http", "0.0.0.0:" + port, "--listen", "off", "--hub-feed", "off", "--public-addr", "backbone.test:4242", "--no-observe", "--no-lan-announce"], { stdio: ["ignore", "pipe", "pipe"] });
  proc.stdout.on("data", (d) => (log += d));
  proc.stderr.on("data", (d) => (log += d));
  await until("the server", () => ask(http, "127.0.0.1", "/api/auth/state"), 30000);
}
const stopServer = async () => { if (proc && proc.exitCode === null) { const gone = new Promise((r) => proc.once("exit", r)); proc.kill(); await gone; } };

function ask(lib, host, path, { method = "GET", headers = {}, body, ca } = {}) {
  return new Promise((resolve, reject) => {
    const r = lib.request({ host, port, path, method, headers: { ...headers, ...(body ? { "Content-Length": Buffer.byteLength(body) } : {}) }, ca, agent: false, timeout: 8000 }, (res) => {
      let text = "";
      res.on("data", (d) => (text += d));
      res.on("end", () => resolve({ status: res.statusCode, headers: res.headers, text }));
    });
    r.on("timeout", () => r.destroy(new Error("timeout")));
    r.on("error", reject);
    r.end(body);
  });
}
const loginBody = JSON.stringify({ login: "owner", password: PASSWORD });
const totp = (secret) => {
  const A = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  let bits = ""; for (const c of secret.replace(/[\s=]/g, "")) bits += A.indexOf(c).toString(2).padStart(5, "0");
  const key = []; for (let i = 0; i + 8 <= bits.length; i += 8) key.push(parseInt(bits.slice(i, i + 8), 2));
  const t = Buffer.alloc(8); t.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000)));
  const h = createHmac("sha1", Buffer.from(key)).update(t).digest(), o = h[19] & 15;
  return String((h.readUInt32BE(o) & 0x7fffffff) % 1000000).padStart(6, "0");
};

let edge = null, ws = null;
try {
  await startServer();
  check(/Dashboard HTTPS: on the same port/.test(log), "the start messages say HTTPS is on and give the fingerprint");

  // ---- without a browser ----
  const plain = await ask(http, lan, "/api/auth/login", { method: "POST", body: loginBody });
  check(plain.status === 403 && plain.text.includes("https_required") && !plain.headers["set-cookie"], "control: password over plain HTTP from another computer is refused", plain.status + " " + plain.text);
  const spoof = await ask(http, lan, "/api/auth/login", { method: "POST", body: loginBody, headers: { "X-Forwarded-Proto": "https", "X-Forwarded-For": "127.0.0.1", Forwarded: "proto=https" } });
  check(spoof.status === 403 && !spoof.headers["set-cookie"], "a header that claims HTTPS changes nothing", spoof.status);
  const ca = (await ask(http, lan, "/dashboard-ca.crt")).text;
  check(ca.includes("BEGIN CERTIFICATE") && !ca.includes("PRIVATE KEY"), "the authority certificate can be downloaded");
  for (const host of [lan, "localhost", "127.0.0.1"]) {
    const r = await ask(https, host, "/api/auth/state", { ca }).catch((e) => ({ status: 0, text: e.message }));
    check(r.status === 200 && r.text.includes('"password_login_allowed":true'), `HTTPS verifies against the authority for ${host === lan ? "the LAN address" : host}`, r.text);
  }
  const named = await new Promise((r) => { const q = https.get({ host: lan, port, path: "/api/auth/state", ca, servername: "backbone.test", agent: false }, (res) => { res.resume(); r(res.statusCode); }); q.on("error", (e) => r(e.code || e.message)); });
  check(named === 200, "the certificate names the public host from the settings", named);
  const untrusted = await ask(https, lan, "/api/auth/state").then(() => "accepted", (e) => e.code || e.message);
  check(untrusted !== "accepted", "control: without the authority the certificate is not trusted", untrusted);

  // ---- the browser ----
  edge = spawn(browser, ["--headless=new", "--disable-gpu", "--no-first-run", "--no-default-browser-check", "--remote-debugging-port=0", "--user-data-dir=" + join(work, "profile"), "about:blank"], { stdio: "ignore" });
  const devtools = await until("the browser", () => readFileSync(join(work, "profile", "DevToolsActivePort"), "utf8").split("\n")[0], 30000);
  const target = await until("a tab", async () => (await (await fetch(`http://127.0.0.1:${devtools}/json/list`)).json()).find((t) => t.type === "page"));
  ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  let id = 0; const waiting = new Map(), errors = [];
  ws.onmessage = (m) => {
    const d = JSON.parse(m.data);
    if (d.id && waiting.has(d.id)) { waiting.get(d.id)(d); waiting.delete(d.id); }
    else if (d.method === "Runtime.exceptionThrown") errors.push(d.params.exceptionDetails.exception?.description || d.params.exceptionDetails.text);
  };
  const cdp = (method, params = {}) => new Promise((r) => { waiting.set(++id, (d) => r(d.result || { error: d.error })); ws.send(JSON.stringify({ id, method, params })); });
  const js = async (expression) => (await cdp("Runtime.evaluate", { expression, returnByValue: true, awaitPromise: true })).result?.value;
  const shot = async (name) => { if (shots) writeFileSync(join(shots, name + ".png"), Buffer.from((await cdp("Page.captureScreenshot")).data, "base64")); };
  await cdp("Runtime.enable"); await cdp("Page.enable"); await cdp("Network.enable");
  await cdp("Emulation.setDeviceMetricsOverride", { width: 360, height: 780, deviceScaleFactor: 1, mobile: true });

  await cdp("Page.navigate", { url: `http://${lan}:${port}/` });
  await until("the login page", () => js(`!!document.getElementById("ds-login-insecure")`));
  check(!(await js(`!!document.getElementById("ds-login-pass")`)), "plain HTTP from another computer: no password field");
  const href = await js(`document.getElementById("ds-login-https").href`);
  check(new URL(href).origin === `https://${lan}:${port}`, "a button leads to https:// on the same host and port", href);
  check(await js(`(() => { const b = document.getElementById("ds-login-https").getBoundingClientRect(); return b.height >= 48 && b.right <= innerWidth && b.bottom <= innerHeight; })()`), "the button is 48 px high and on the screen at 360 px");
  await js(`document.getElementById("ds-login-trust").open = true`);
  check(await js(`document.getElementById("ds-login-ca").getAttribute("href") === "/dashboard-ca.crt" && document.documentElement.scrollWidth <= innerWidth`), "the certificate link and the trust text fit at 360 px");
  await shot("https-1-plain-remote");

  const refused = await cdp("Page.navigate", { url: `https://${lan}:${port}/` });
  check(/ERR_CERT/.test(refused.errorText || ""), "control: the browser warns about the server's own certificate", refused.errorText);
  await cdp("Security.setIgnoreCertificateErrors", { ignore: true }); // the person chooses to continue
  await cdp("Page.navigate", { url: `http://${lan}:${port}/` });
  await until("the button", () => js(`!!document.getElementById("ds-login-https")`));
  await js(`document.getElementById("ds-login-https").click()`);
  await until("the secure login page", () => js(`location.protocol === "https:" && !!document.getElementById("ds-login-pass")`));
  check(await js(`!!document.getElementById("ds-login-trust") && !document.getElementById("ds-login-insecure")`), "over HTTPS: the password form, with the trust help below");
  await shot("https-2-secure-login");
  await js(`(() => { document.getElementById("ds-login-user").value = "owner"; document.getElementById("ds-login-pass").value = ${JSON.stringify(PASSWORD)}; document.getElementById("ds-login-go").click(); })()`);
  const cookie = await until("the session cookie", async () => (await cdp("Network.getCookies", { urls: [`https://${lan}:${port}/`] })).cookies.find((c) => c.name === "maarse_session"));
  check(cookie.secure && cookie.httpOnly, "the password is accepted over HTTPS and the cookie is Secure and HttpOnly");

  // Two-step login, then the Settings page has the switch.
  const login = await ask(https, lan, "/api/auth/login", { method: "POST", body: loginBody, ca });
  let session = login.headers["set-cookie"][0].split(";")[0];
  const begin = await ask(https, lan, "/api/account/2fa/begin", { method: "POST", body: "{}", headers: { Cookie: session }, ca });
  const confirm = await ask(https, lan, "/api/account/2fa/confirm", { method: "POST", body: JSON.stringify({ code: totp(JSON.parse(begin.text).secret) }), headers: { Cookie: session }, ca });
  session = confirm.headers["set-cookie"]?.[0].split(";")[0] || session;
  await cdp("Network.setCookie", { name: "maarse_session", value: session.split("=")[1], url: `https://${lan}:${port}/`, secure: true, httpOnly: true });
  await cdp("Emulation.setDeviceMetricsOverride", { width: 1200, height: 900, deviceScaleFactor: 1, mobile: false });
  await cdp("Page.navigate", { url: `https://${lan}:${port}/#settings` });
  await until("the settings field", () => js(`!!document.getElementById("set__dashboard_tls")`));
  check((await js(`document.getElementById("set__dashboard_tls").value`)) === "", "the Settings page has HTTPS on the dashboard, on by default");
  check(errors.length === 0, "no script errors", errors.join(" | "));

  // ---- the owner's setup: a proxy on another machine ends HTTPS and passes plain HTTP on ----
  // The proxy connects from the LAN address, so the server sees another computer, as with nginx elsewhere.
  const front = https.createServer({ cert: readFileSync(join(data, CERT)), key: readFileSync(join(data, KEY)) }, (req, res) => {
    const headers = { ...req.headers, "x-forwarded-proto": "https", "x-forwarded-for": "203.0.113.7" };
    const up = http.request({ host: lan, port, localAddress: lan, path: req.url, method: req.method, headers, agent: false }, (r) => { res.writeHead(r.statusCode, r.headers); r.pipe(res); });
    up.on("error", () => res.destroy());
    req.pipe(up);
  });
  await new Promise((r) => front.listen(0, "127.0.0.1", r));
  const via = `https://localhost:${front.address().port}`;
  try {
    await cdp("Network.clearBrowserCookies");
    await cdp("Emulation.setDeviceMetricsOverride", { width: 360, height: 780, deviceScaleFactor: 1, mobile: true });
    await stopServer();
    await startServer();
    await cdp("Page.navigate", { url: via + "/" });
    await until("what to set", () => js(`!!document.getElementById("ds-login-proxy")`));
    check(await js(`(() => { const t = document.getElementById("ds-login-proxy").textContent; return t.includes("--dashboard-https") && t.includes("--dashboard-proxy") && !document.getElementById("ds-login-pass") && !document.getElementById("ds-login-https") && document.documentElement.scrollWidth <= innerWidth; })()`), "proxy not set up: the page says which settings to add, with no password field and no button leading back to itself");
    await shot("https-3-proxy-not-set-up");
    check(log.includes("--dashboard-proxy " + lan), "the server's log names the proxy's address");
    await stopServer();
    writeFileSync(join(data, "settings.txt"), `--dashboard-https\n--dashboard-proxy ${lan}\n`);
    await startServer();
    await cdp("Page.navigate", { url: via + "/?set" });
    await until("the password form", () => js(`!!document.getElementById("ds-login-pass")`));
    await js(`(() => { document.getElementById("ds-login-user").value = "owner"; document.getElementById("ds-login-pass").value = ${JSON.stringify(PASSWORD)}; document.getElementById("ds-login-go").click(); })()`);
    await until("the code step", () => js(`!!document.getElementById("ds-login-code")`));
    check(true, "with --dashboard-https and --dashboard-proxy the password is taken through the proxy (two-step code asked)");
    const direct = await ask(http, lan, "/api/auth/login", { method: "POST", body: loginBody });
    check(direct.status === 403, "control: plain HTTP from that address without the proxy's headers is still refused", direct.status);
  } finally {
    front.closeAllConnections();
    front.close();
    writeFileSync(join(data, "settings.txt"), "");
  }

  // ---- switched off in settings.txt ----
  await stopServer();
  writeFileSync(join(data, "settings.txt"), "--dashboard-tls off\n");
  await startServer();
  const off = await ask(https, lan, "/api/auth/state", { ca }).then(() => "answered", (e) => e.code || e.message);
  check(off !== "answered", "settings.txt '--dashboard-tls off': no TLS on the port", off);
  const state = await ask(http, lan, "/api/auth/state");
  check(state.text.includes('"https_available":false'), "and the login page is not offered the https:// address", state.text);
  check((await ask(http, lan, "/dashboard-ca.crt")).status === 404, "nor the certificate");
  const local = await ask(http, "127.0.0.1", "/api/auth/login", { method: "POST", body: loginBody });
  check(local.status === 200, "localhost over plain HTTP signs in as before", local.status);
} catch (e) {
  failed = true;
  console.log("  FAIL " + e.message + "\n" + log.slice(-2000));
} finally {
  ws?.close();
  edge?.kill();
  await stopServer();
  await sleep(800);
  try { rmSync(work, { recursive: true, force: true }); } catch {}
}
console.log(failed ? "FAILED" : "All HTTPS checks passed.");
process.exit(failed ? 1 : 0);
