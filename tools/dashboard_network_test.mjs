// The Network pages of the server dashboard (package 2C) in a real browser (headless Edge/Chrome) against a real,
// locally started maarse-server. The page itself, i18n.js and the language files are read from disk through a small proxy
// (so an edit is seen without a rebuild); every data route is the real server's, with one exception: the wardriving
// contributor list and its actions are faked by the proxy so the populated page can be seen.
//
//   node tools/dashboard_network_test.mjs <http://127.0.0.1:port of a running maarse-server> <admin password> [screenshot folder]
//
// Start a server (and, for links, directory and nodes, two more that connect to it) by hand, for example:
//   maarse-server --set-admin-password testpass123 --data <dir>
//   maarse-server --data <dir> --http 127.0.0.1:8311 --listen 127.0.0.1:4411 --public-addr 127.0.0.1:4411 --dht-allow-private 127.0.0.1:4411 --dht-allow-private 127.0.0.1:4412
//   maarse-server --data <dir2> --http 127.0.0.1:8312 --listen 127.0.0.1:4412 --public-addr 127.0.0.1:4412 --dht 127.0.0.1:4411 --dht-allow-private 127.0.0.1:4411 --dht-allow-private 127.0.0.1:4412
//
// Checks per page: status hero with a plain-words state, segments (keyboard), old element ids kept, nothing raw
// (ids, addresses) outside the Advanced switch, 48 px targets, the red confirm dialogs (cancel changes nothing), the
// alias #links, the block list round trip on the real server, the Signal card (shown only when a radio answered),
// Danish text, and screenshots at 1400 and 360 px, light and dark. Requires Node 22+ (WebSocket).
import { spawn } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import http from "node:http";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const [base, password, shots] = process.argv.slice(2);
if (!base || !password) { console.error("Usage: node tools/dashboard_network_test.mjs <base url of a running maarse-server> <admin password> [screenshot folder]"); process.exit(2); }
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

const real = new URL(base);
// The server has accounts: the owner (login "owner", the password set with --set-admin-password) must have two-step login. The test
// sets it up once through the real routes (a TOTP code computed here) and keeps the secret in the temp folder for the next run.
import { createHmac } from "node:crypto";
const b32 = (str) => { const A = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"; let bits = ""; for (const c of str.replace(/[\s=]/g, "").toUpperCase()) bits += A.indexOf(c).toString(2).padStart(5, "0"); const out = []; for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); };
const totp = (secret) => { const c = Buffer.alloc(8); c.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000))); const h = createHmac("sha1", b32(secret)).update(c).digest(); const o = h[19] & 15; return String(((h.readUInt32BE(o) & 0x7fffffff) % 1000000)).padStart(6, "0"); };
const post = async (path, body, ck) => { const r = await fetch(base + path, { method: "POST", headers: { "Content-Type": "application/json", ...(ck ? { cookie: "maarse_session=" + ck } : {}) }, body: JSON.stringify(body) }); let j = {}; try { j = await r.json(); } catch {} return { r, j, ck: (r.headers.get("set-cookie") || "").match(/maarse_session=([^;]+)/)?.[1] }; };
const secretFile = join(tmpdir(), "maarse-dash-network-totp-" + new URL(base).port + ".txt");
let cookie = null;
{
  const a = await post("/api/auth/login", { login: "owner", password });
  if (a.j.step === "setup") {
    const b = await post("/api/account/2fa/begin", {}, a.ck);
    const secret = b.j.secret; if (!secret) { console.error("two-step setup did not start: " + JSON.stringify(b.j)); process.exit(1); }
    const c = await post("/api/account/2fa/confirm", { code: totp(secret) }, a.ck);
    if (!c.r.ok) { console.error("two-step setup failed: " + JSON.stringify(c.j)); process.exit(1); }
    writeFileSync(secretFile, secret); cookie = c.ck || a.ck;
  } else if (a.j.step === "code") {
    if (!existsSync(secretFile)) { console.error("the owner has two-step login, but this test has no saved secret (" + secretFile + "): use a fresh data folder"); process.exit(1); }
    const c = await post("/api/auth/code", { ticket: a.j.ticket, code: totp(readFileSync(secretFile, "utf8").trim()) });
    cookie = c.ck;
  } else cookie = a.ck;
}
if (!cookie) { console.error("login to the server failed"); process.exit(1); }
const state = await (await fetch(base + "/api/auth/state", { headers: { cookie: "maarse_session=" + cookie } })).json();
if (!state.logged_in) { console.error("the session is not fully logged in: " + JSON.stringify(state)); process.exit(1); }
const page = () => {
  const html = readFileSync(join(root, "maarse-client", "server.html"), "utf8"), wd = readFileSync(join(root, "maarse-host", "src", "wardriving", "dashboard.js"), "utf8");
  return html.replace("</body>", `<script>\n${wd}</script>\n</body>`);
};
const fakeWd = { contributors: [
  { id: "a1b2c3d4e5f60718293a4b5c6d7e8f90", nickname: "Skovturen", points: 18432, blocked: false },
  { id: "0f1e2d3c4b5a69788796a5b4c3d2e1f0", nickname: null, points: 211, blocked: false },
  { id: "99aa88bb77cc66dd55ee44ff33001122", nickname: "Spammer", points: 4, blocked: true } ], calls: [] };
let useFakeWd = true;
const server = http.createServer((req, res) => {
  const path = req.url.split("?")[0];
  if (req.method === "GET" && path === "/") { res.writeHead(200, { "Content-Type": "text/html; charset=utf-8" }); res.end(page()); return; }
  const file = path === "/i18n.js" ? join(root, "maarse-client", "i18n.js") : /^\/i18n\/[a-z-]+\.json$/.test(path) ? join(root, path.slice(1)) : null;
  if (req.method === "GET" && file && existsSync(file)) { res.writeHead(200, { "Content-Type": file.endsWith(".js") ? "text/javascript; charset=utf-8" : "application/json; charset=utf-8", "Cache-Control": "no-store" }); res.end(readFileSync(file)); return; }
  if (useFakeWd && path === "/api/wardriving/contributors") { res.writeHead(200, { "Content-Type": "application/json" }); res.end(JSON.stringify({ contributors: fakeWd.contributors })); return; }
  if (useFakeWd && path === "/api/wardriving/contributor" && req.method === "POST") {
    const c = []; req.on("data", (d) => c.push(d)); req.on("end", () => { const b = JSON.parse(Buffer.concat(c).toString() || "{}"); fakeWd.calls.push(b); const x = fakeWd.contributors.find((y) => y.id === b.id);
      if (x && b.action === "block") x.blocked = true; if (x && b.action === "unblock") x.blocked = false; if (x && b.action === "rename") x.nickname = b.nickname; if (x && b.action === "delete") fakeWd.contributors = fakeWd.contributors.filter((y) => y !== x);
      res.writeHead(200, { "Content-Type": "application/json" }); res.end("{}"); }); return;
  }
  const headers = { ...req.headers, host: real.host, cookie: "maarse_session=" + cookie, origin: real.origin, referer: real.origin + "/" }; delete headers["accept-encoding"];
  const up = http.request({ host: real.hostname, port: real.port, path: req.url, method: req.method, headers }, (r) => { res.writeHead(r.statusCode, r.headers); r.pipe(res); });
  up.on("error", () => { res.writeHead(502); res.end(); });
  req.pipe(up);
});
await new Promise((r) => server.listen(0, "127.0.0.1", r));
const url = `http://127.0.0.1:${server.address().port}`;

const port = 9501 + Math.floor(Math.random() * 40);
const tmp = mkdtempSync(join(tmpdir(), "maarse-dsnet-"));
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
  const until = async (expression, what, ms = 12000) => { for (let t = 0; t < ms; t += 150) { if (await js(expression)) return true; await sleep(150); } bad("timeout waiting for " + what + (errors.length ? " (page error: " + errors[errors.length - 1].slice(0, 200) + ")" : "")); return false; };
  const shot = async (name) => { if (!shots) return; const r = await cdp("Page.captureScreenshot", { format: "png" }); writeFileSync(join(shots, name + ".png"), Buffer.from(r.result.data, "base64")); };
  const view = (w, h) => cdp("Emulation.setDeviceMetricsOverride", { width: w, height: h, deviceScaleFactor: 1, mobile: w < 600 });
  const theme = (t) => js(`localStorage.setItem("maarse.ds.theme", ${JSON.stringify(t)}); document.documentElement.dataset.theme = ${JSON.stringify(t)}; true`);
  const click = (sel) => js(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); if (!e) return false; e.click(); return true; })()`);
  const go = async (hash) => { await js(`location.hash = ${JSON.stringify(hash)}; true`); await sleep(500); };
  const vis = (sel) => js(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); return !!e && e.offsetParent !== null; })()`);
  const text = (sel) => js(`document.querySelector(${JSON.stringify(sel)})?.innerText || ""`);
  // Every visible button, input, select and summary inside the page must be 48 px high (checkbox targets 48 px wide too).
  const small = (scope) => js(`[...document.querySelectorAll(${JSON.stringify(scope)} + " button, " + ${JSON.stringify(scope)} + " input, " + ${JSON.stringify(scope)} + " select, " + ${JSON.stringify(scope)} + " summary")].filter(e => e.offsetParent !== null && e.getBoundingClientRect().height > 0 && e.getBoundingClientRect().height < 47.5).map(e => (e.id || e.className || e.tagName) + ":" + Math.round(e.getBoundingClientRect().height))`);
  const noOverflow = () => js(`document.documentElement.scrollWidth <= innerWidth + 1`);
  const adv = (on) => js(`document.body.dataset.adv = ${JSON.stringify(on ? "1" : "0")}; document.getElementById("ds-adv").checked = ${on}; render(); true`);
  const confirmOpen = () => js(`(() => { const d = document.getElementById("ds-confirm"); return !!d && d.open; })()`);
  const confirmAnswer = (yes) => js(`document.getElementById(${JSON.stringify(yes ? "ds-confirm-yes" : "ds-confirm-no")}).click(); true`);

  await cdp("Network.enable"); await cdp("Page.enable"); await cdp("Runtime.enable");
  await cdp("Network.setCookie", { name: "maarse_session", value: cookie, url: base });
  await cdp("Emulation.setEmulatedMedia", { features: [{ name: "prefers-reduced-motion", value: "reduce" }] });
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang', localStorage.getItem('test:lang') || 'en'); localStorage.setItem('maarse.ds.adv','0'); } catch {} true" });

  console.log("Network pages, 1400 px, light");
  await view(1400, 900);
  await cdp("Page.navigate", { url: url + "/#nodes" });
  await until(`typeof T !== "undefined" && T && typeof DS !== "undefined" && document.getElementById("nav").children.length > 0`, "the dashboard and its first telemetry");
  await theme("light");

  // ---------- Nodes and map ----------
  await go("#nodes"); await until(`document.querySelector("#node-hero .ds-hero, #node-hero .ds-empty")`, "the nodes hero");
  const hadNodes = await js(`T.nodes.length > 0`);
  if (!hadNodes) {
    // a server with no neighbours yet: the honest empty state, then fake a few nodes for the populated page
    check(await js(`!!document.querySelector("#node-hero .ds-empty") && document.getElementById("node-seg").hidden`), "no nodes heard: an empty state, no segments");
  }
  const now = Math.floor(Date.now() / 1000);
  const fakeNodes = [
    { addr: "a1b2c3d4e5f60718293a4b5c6d7e8f90", name: "Skagen repeater", role: "Repeater", last_seen: now - 120, first_seen: now - 86400 * 9, announces: 212, min_hops: 0, last_hops: 0, via: "radio", snr: 7, km: 41.2, lat: 57.72, lon: 10.58, precision: 2, battery_mv: 4012, uptime_s: 86400 * 3, temp_c: 14.5, ext_power: true },
    { addr: "0f1e2d3c4b5a69788796a5b4c3d2e1f0", name: "Lars' phone", role: "Client", last_seen: now - 3000, first_seen: now - 86400, announces: 14, min_hops: 2, last_hops: 2, via: "radio", snr: -3, km: 12.4, lat: 57.1, lon: 10.1, precision: 2, mobile: true },
    { addr: "99aa88bb77cc66dd55ee44ff33001122", name: "", role: "Relay", last_seen: now - 86400 * 5, first_seen: now - 86400 * 20, announces: 3, min_hops: 3, last_hops: 4, via: "backbone", via_backbone: true, mail_class: 2 },
    { addr: "5566778899aabbccddeeff0011223344", name: "Kyst-anker", role: "Anchor", last_seen: now - 40, first_seen: now - 86400 * 40, announces: 900, min_hops: 0, last_hops: 1, via: "radio", snr: 11, km: 80.1, lat: 56.5, lon: 9.9, precision: 3 },
  ];
  const inject = async () => js(`(() => { if (!window.__fakeNodes) { window.__fakeNodes = ${JSON.stringify(fakeNodes)}; } T.nodes = (T.nodes.length ? T.nodes : []).concat(window.__fakeNodes.filter(f => !T.nodes.some(x => x.addr === f.addr))); render(); return T.nodes.length; })()`);
  await inject();
  check(await vis("#node-hero .ds-hero") && /Hearing nodes|Quiet for the last hour/.test(await text("#node-hero .ds-dhead")), "Nodes: status hero with a state in plain words");
  check(await vis("#node-seg .ds-seg") && (await js(`document.querySelectorAll("#node-seg [role=tab]").length`)) === 2, "Nodes: two segments Map and Every node heard");
  check(await js(`!!document.getElementById("map") && !document.getElementById("node-p-map").hidden`), "Nodes: the map (#map) is the first segment");
  check(!(await vis("#node-hero .ds-adv-only")), "Nodes: no technical number is shown without the Advanced switch");
  check(!(await js(`!!document.querySelector("#node-hero .ds-nw-sig, #node-hero h3.ds-nw-h")`)) , "Nodes: no Signal card while no radio has answered (nothing invented)");
  // the Signal card, with a radio that has answered
  await js(`T.modems = { "COM9": { radio: "868 MHz", last_t: ${now}, last: [[80, -112], [41, 22]], series_keys: [], series: [] } }; T.minutes = (T.minutes || []).concat([{ t: ${now - 60}, snr_sum: 60, snr_n: 10 }]); render(); true`);
  check(/Quiet/.test(await text("#node-hero")) && /Good/.test(await text("#node-hero")) && /Plenty of room/.test(await text("#node-hero")), "Signal card: noise, signal and radio time in plain words");
  check(!/dBm|SNR|%/.test((await js(`[...document.querySelectorAll("#node-hero h3.ds-nw-h ~ .ds-rows .ds-rt small")].filter(e => e.offsetParent !== null).map(e => e.innerText).join(" ")`))), "Signal card: the numbers are hidden without Advanced");
  await adv(true);
  check(/-112 dBm/.test(await text("#node-hero")) && /SNR 6\.0 dB/.test(await text("#node-hero")) && /2\.2 % of 10 %/.test(await text("#node-hero")), "Signal card: the numbers appear under Advanced");
  await adv(false);
  await shot("nodes-map-1400-light");
  await click('#node-seg [data-seg="list"]'); await sleep(300);
  check(await vis("#node-p-list") && !(await vis("#node-p-map")), "Nodes: choosing Every node heard shows the list");
  check((await js(`document.querySelectorAll("#node-table .ds-nw-node").length`)) >= 4 && (await js(`document.getElementById("node-table").textContent.includes("Skagen repeater")`)), "Nodes: one row per node with its name");
  check(!(await vis("#node-table .mono")), "Nodes: raw addresses are hidden without Advanced");
  await adv(true); check(await vis("#node-table .mono"), "Nodes: the short address appears under Advanced"); await adv(false);
  await js(`(() => { const s = document.getElementById("node-search"); s.value = "skagen"; s.dispatchEvent(new Event("input")); return true; })()`); await sleep(200);
  check((await js(`document.querySelectorAll("#node-table .ds-nw-node").length`)) === 1, "Nodes: the filter narrows the list");
  await js(`(() => { const s = document.getElementById("node-search"); s.value = ""; s.dispatchEvent(new Event("input")); return true; })()`);
  await js(`(() => { const s = document.getElementById("node-sort"); s.value = "name"; s.dispatchEvent(new Event("change")); return true; })()`); await sleep(150);
  check(await js(`document.querySelector("#node-table .ds-nw-node b").textContent.startsWith("Kyst")`), "Nodes: sorting by name works");
  // detail
  await click('#node-table [data-node="a1b2c3d4e5f60718293a4b5c6d7e8f90"]'); await sleep(200);
  check(await vis("#node-detail") && (await text("#node-detail")).includes("Skagen repeater") && await vis("#nd-live") && await vis("#nd-forget") && await vis("#nd-close"), "Node panel: name, Show in live traffic, Remove node, Close");
  check(!(await vis("#node-detail .ds-fact.ds-adv-only")), "Node panel: technical facts (first heard, SNR, uptime ...) only under Advanced");
  await adv(true); check(await js(`[...document.querySelectorAll("#node-detail .ds-fact")].some(e => e.innerText.includes("Uptime") && e.offsetParent !== null)`), "Node panel: uptime appears under Advanced"); await adv(false);
  await click("#nd-forget"); await sleep(200);
  check(await confirmOpen() && /Skagen repeater/.test(await text("#ds-confirm")) && await js(`document.getElementById("ds-confirm-yes").classList.contains("danger")`), "Remove node: a red confirm dialog names the node");
  await confirmAnswer(false); await sleep(100);
  check(await js(`T.nodes.some(x => x.name === "Skagen repeater")`), "Remove node: Cancel removes nothing");
  await click("#nd-close");
  // cleaning up the list
  await click("#node-clean summary"); await sleep(200);
  check(await vis("#node-table .ds-nw-pick") && await vis("#sel-shown") && await vis("#sel-old") && await vis("#sel-none") && await vis("#sel-remove"), "Clean up: select boxes and the four buttons appear");
  check(await js(`document.getElementById("sel-remove").disabled`), "Clean up: Remove selected is off until something is selected");
  await click("#sel-old"); await sleep(200);
  check(/1 selected/.test(await text("#node-clean summary")) && !(await js(`document.getElementById("sel-remove").disabled`)), "Clean up: not heard for 3 days selects the old node and counts it");
  await click("#sel-remove"); await sleep(200);
  check(await confirmOpen() && /Remove 1 nodes\?/.test(await text("#ds-confirm")), "Remove selected: a confirm dialog with the count");
  await confirmAnswer(false); await sleep(100);
  check(await js(`picked.size === 1 && T.nodes.length >= 4`), "Remove selected: Cancel keeps the choice and the nodes");
  await click("#sel-none");
  check(!(await small("#node-p-list")).length && !(await small("#node-detail")).length, "Nodes: every button, field and select is at least 48 px high" + JSON.stringify(await small("#node-p-list")));
  await shot("nodes-list-1400-light");

  // ---------- Routes and repeaters ----------
  await go("#routes"); await until(`document.querySelector("#route-hero .ds-hero, #route-hero .ds-empty")`, "the routes hero");
  await js(`T.path_len_hist = [0,12,30,9,2,0,0,0,0,0,0,0,0]; T.hops_hist = [40,22,9,3,1,0,0,0,0,0,0,0,0,0,0,0,0]; T.repeaters = { "6513": { addr: "a1b2c3d4e5f60718293a4b5c6d7e8f90", seen: 31, first_hop: 12, positions: 40, last: ${now - 90} }, "2571": { seen: 6, first_hop: 0, positions: 12, last: ${now - 4000} } }; NAMES.set("a1b2c3d4e5f60718293a4b5c6d7e8f90", "Skagen repeater"); render(); true`);
  check(await vis("#route-hero .ds-hero") && /Repeaters on routes/.test(await text("#route-hero")), "Routes: status hero with plain words");
  check((await js(`document.querySelectorAll("#route-seg [role=tab]").length`)) === 3 && await vis("#c-pathlen") && await vis("#c-hops"), "Routes: three segments, the two graphs in Overview");
  await shot("routes-over-1400-light");
  await click('#route-seg [data-seg="rep"]'); await sleep(250);
  check((await js(`document.querySelectorAll("#rep-table .ds-row").length`)) === 2 && (await text("#rep-table")).includes("Skagen repeater"), "Routes: a row per repeater, named when its announce was heard");
  check(/Repeater 0a0b/.test(await text("#rep-table")), "Routes: an unnamed repeater shows its short code");
  check(!/Path ID/.test(await text("#rep-table")), "Routes: the path ID is only under Advanced");
  await adv(true); check(/Path ID 1971/.test(await text("#rep-table")), "Routes: the path ID appears under Advanced"); await adv(false);
  await shot("routes-repeaters-1400-light");
  await click('#route-seg [data-seg="mine"]'); await sleep(250);
  check(await vis("#route-table .ds-rows, #route-table .ds-empty"), "Routes: This server's routes shows rows or an honest empty state");
  // keyboard on the segments
  await js(`document.querySelector('#route-seg [aria-selected="true"]').focus(); true`);
  await js(`document.querySelector('#route-seg').dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowLeft", bubbles: true })); true`); await sleep(200);
  check(await js(`DS.segSel.routes === "rep" && document.activeElement?.dataset.seg === "rep"`), "Segments: the arrow keys move the choice and the focus");

  // ---------- Links and connections ----------
  await go("#conns"); await until(`document.querySelector("#conn-hero .ds-hero")`, "the connections hero", 15000);
  check(await vis("#conn-hero .ds-hero") && /Connected|No links up/.test(await text("#conn-hero .ds-dhead")), "Links: status hero with a state in plain words");
  check((await js(`document.querySelectorAll("#conn-seg [role=tab]").length`)) === 3, "Links: segments Now, All links, Block list");
  const haveLinks = await js(`(G.links || []).length > 0`);
  if (haveLinks) {
    check(await vis("#conn-table .ds-row") && await vis("#conn-table [data-close]") && await vis("#conn-table [data-block]"), "Links: a row per link with Close and Block");
    check(await js(`document.querySelector("#conn-table [data-block]").classList.contains("danger")`), "Links: Block is a red button");
    await click("#conn-table [data-block]"); await sleep(200);
    check(await confirmOpen() && await js(`document.getElementById("ds-confirm-yes").classList.contains("danger")`), "Links: Block asks first in a red confirm dialog");
    await confirmAnswer(false); await sleep(200);
    check((await js(`G.links.length`)) === (await js(`document.querySelectorAll("#conn-table [data-close]").length`)), "Links: Cancel changes nothing");
  } else bad("no link is up: start a second server with --peer or --dht pointing at this one to test the rows");
  check(!(await small("#conn-p-now")).length, "Links: 48 px targets in Now" + JSON.stringify(await small("#conn-p-now")));
  await shot("links-now-1400-light");
  await click('#conn-seg [data-seg="links"]'); await sleep(300);
  check(await vis("#link-table") && await vis("#c-linkmix") && !(await vis("#conn-table")), "Links: All links lists the links with the packet mix graph");
  await click('#conn-seg [data-seg="block"]'); await sleep(300);
  check(await vis("#block-input") && await vis("#block-add") && await vis("#ban-table"), "Links: Block list has the form and the bans");
  await js(`(() => { const i = document.getElementById("block-input"); i.value = "203.0.113.9"; return true; })()`); await click("#block-add"); await sleep(1200);
  check((await text("#block-table")).includes("203.0.113.9"), "Block list: an address added is listed (real server): " + await text("#conn-msg"));
  await click('#block-table [data-unblock="203.0.113.9"]'); await sleep(1200);
  check(!(await text("#block-table")).includes("203.0.113.9"), "Block list: Remove takes it off again (real server)");
  check(!(await small("#conn-p-block")).length, "Links: 48 px targets in Block list" + JSON.stringify(await small("#conn-p-block")));
  await shot("links-block-1400-light");
  // the old key #links opens the same page on All links
  await js(`location.hash = "#overview"; true`); await sleep(300); await js(`location.hash = "#links"; true`); await sleep(500);
  check(await js(`page === "conns" && DS_SEL.conns === "links" && !document.getElementById("conn-p-links").hidden && !!document.getElementById("link-table")`), "The old #links address opens Links and connections on All links");
  check((await js(`[...document.querySelectorAll("#nav .ds-nav-sub a")].map(a => a.textContent.trim()).join("|")`)) === "Nodes and map|Routes and repeaters|Links and connections|Directory (DHT)|Wardriving", "Menu: Network lists five pages with the new names");
  check((await js(`document.querySelector('#nav .ds-nav-sub a[aria-current="page"]')?.textContent.trim()`)) === "Links and connections", "Menu: Links and connections is marked while on All links");

  // ---------- Directory (DHT) ----------
  await go("#backbone"); await until(`document.querySelector("#dht-hero .ds-hero")`, "the directory hero", 15000);
  check(await vis("#dht-hero .ds-hero") && /Directory/.test(await text("#ds-title")) && /Directory working|No other servers known/.test(await text("#dht-hero .ds-dhead")), "Directory: renamed page with a status hero in plain words");
  check((await js(`document.querySelectorAll("#dht-seg [role=tab]").length`)) === 2, "Directory: segments Overview and Servers (Advanced only with the switch)");
  check(await vis("#my-caps .ds-row") && await vis("#announce-now") && await vis("#linkcaps-table"), "Directory: what this server offers, Announce now, directly connected");
  await click("#announce-now"); await until(`document.getElementById("announce-msg").textContent.length > 0`, "the announce answer", 6000);
  check(/good/.test(await js(`document.getElementById("announce-msg").className`)), "Directory: Announce now answers in green: " + await text("#announce-msg"));
  await shot("directory-1400-light");
  await click('#dht-seg [data-seg="servers"]'); await sleep(300);
  check(await vis("#caps-table .ds-row, #caps-table .ds-empty"), "Directory: Servers lists the servers or says there are none");
  check(!(await vis("#caps-table .mono")), "Directory: node ids only under Advanced");
  await adv(true); await sleep(3500);
  check((await js(`document.querySelectorAll("#dht-seg [role=tab]").length`)) === 3, "Directory: the Advanced segment appears with the switch");
  await click('#dht-seg [data-seg="adv"]'); await sleep(400);
  check(await vis("#dht-ops table") && await vis("#dht-tiles .tile") && (await js(`!!document.getElementById("dht-records")`)), "Directory: Advanced has the operations, numbers, nodes known and records (old ids kept)");
  await shot("directory-adv-1400-light");
  await adv(false); await js(`DS_SEL.dht = "over"; render(); true`);
  check(!(await small("#dht-p-over")).length, "Directory: 48 px targets" + JSON.stringify(await small("#dht-p-over")));

  // ---------- Wardriving ----------
  await go("#wardriving"); await until(`document.querySelector("#wd-hero .ds-hero")`, "the wardriving hero");
  check(await vis("#wd-hero .ds-hero") && /18[,.\s]?647/.test(await text("#wd-hero")) && /points shared/.test(await text("#wd-hero")), "Wardriving: status hero with the points shared");
  check(await js(`document.querySelectorAll("#wd-table .ds-row").length`) === 3 && (await text("#wd-table")).includes("Skovturen") && (await text("#wd-table")).includes("Anonymous"), "Wardriving: a row per contributor, nameless ones are Anonymous");
  check(!(await vis("#wd-table .mono")), "Wardriving: contributor ids only under Advanced");
  check(await vis("#wd-table [data-wd=rename]") && await vis("#wd-table [data-wd=block]") && await vis("#wd-table [data-wd=delete]") && await vis("#wd-table [data-wd=unblock]"), "Wardriving: Rename, Block/Unblock, Delete on each row");
  check(await js(`document.querySelector("#wd-table [data-wd=delete]").classList.contains("danger")`), "Wardriving: Delete is red");
  await shot("wardriving-1400-light");
  await click('#wd-table [data-wd=delete]'); await sleep(200);
  check(await confirmOpen() && /Skovturen/.test(await text("#ds-confirm")) && /cannot be undone/.test(await text("#ds-confirm")), "Wardriving: Delete asks in a red dialog that names the contributor");
  await confirmAnswer(false); await sleep(200);
  check(fakeWd.calls.length === 0 && fakeWd.contributors.length === 3, "Wardriving: Cancel deletes nothing");
  await click('#wd-table [data-wd=rename]'); await sleep(200);
  check(await confirmOpen() && (await js(`document.getElementById("ds-cf-nick").value`)) === "Skovturen", "Wardriving: Rename shows the current nickname in a dialog");
  await js(`document.getElementById("ds-cf-nick").value = "Nordkyst"; true`); await js(`document.getElementById("ds-confirm-yes").click(); true`); await sleep(500);
  check(fakeWd.calls.some((c) => c.action === "rename" && c.nickname === "Nordkyst") && (await text("#wd-table")).includes("Nordkyst"), "Wardriving: Rename sends the new nickname and the row changes");
  await click('#wd-seg [data-seg="settings"]'); await sleep(800);
  check(await vis("#wd-form") && (await js(`document.querySelectorAll("#wd-form .ds-field").length`)) === 4 && await vis("#wd-save"), "Wardriving: Settings shows the four settings and Save and restart");
  check(!(await small("#wd-p-settings")).length, "Wardriving: 48 px targets in Settings" + JSON.stringify(await small("#wd-p-settings")));
  await shot("wardriving-settings-1400-light");
  useFakeWd = false;
  await click('#wd-seg [data-seg="people"]'); await click("#wd-reload"); await sleep(600);
  check(await vis("#wd-table .ds-empty") && /No contributors yet/.test(await text("#wd-table")), "Wardriving: the real server answers with an honest empty state");
  useFakeWd = true;
  check(errors.length === 0, "no script error on the Network pages" + (errors.length ? ": " + errors.slice(0, 3).join(" / ") : ""));

  // ---------- Danish ----------
  console.log("Danish");
  await js(`localStorage.setItem("test:lang", "da"); true`);
  await cdp("Page.navigate", { url: "about:blank" }); await sleep(150); await cdp("Page.navigate", { url: url + "/#nodes" });
  await until(`typeof T !== "undefined" && T && document.querySelector("#node-hero .ds-hero, #node-hero .ds-empty")`, "the Danish dashboard");
  await sleep(800); await inject();
  const da = await text("#node-hero");
  check(/Hører noder|Stille den seneste time/.test(da) && /noder hørt|heard/.test(da) === true, "Danish: the Nodes hero is translated: " + da.replace(/\s+/g, " ").slice(0, 90));
  await go("#backbone"); await sleep(1500);
  check(/Katalog \(DHT\)/.test(await text("#ds-title")), "Danish: Directory (DHT) is Katalog (DHT)");
  await go("#conns"); await sleep(1200);
  check(/Forbundet|Ingen forbindelser oppe/.test(await text("#conn-hero")), "Danish: Links hero is translated");
  await go("#wardriving"); await sleep(1200);
  check(/punkter delt/.test(await text("#wd-hero")), "Danish: the Wardriving hero is translated");
  await js(`localStorage.setItem("test:lang", "en"); true`);

  // ---------- screenshots: every page and segment at 1400/360, light/dark ----------
  if (shots) {
    console.log("Screenshots");
    await cdp("Page.navigate", { url: "about:blank" }); await sleep(150); await cdp("Page.navigate", { url: url + "/#nodes" });
    await until(`typeof T !== "undefined" && T && document.querySelector("#node-hero .ds-hero, #node-hero .ds-empty")`, "the dashboard again");
    await sleep(600); await inject();
    await js(`T.modems = { "COM9": { radio: "868 MHz", last_t: ${now}, last: [[80, -108], [41, 62]], series_keys: [], series: [] } }; T.minutes = (T.minutes || []).concat([{ t: ${now - 60}, snr_sum: -30, snr_n: 10 }]); T.path_len_hist = [0,12,30,9,2,0,0,0,0,0,0,0,0]; T.hops_hist = [40,22,9,3,1,0,0,0,0,0,0,0,0,0,0,0,0]; T.repeaters = { "6513": { addr: "a1b2c3d4e5f60718293a4b5c6d7e8f90", seen: 31, first_hop: 12, positions: 40, last: ${now - 90} }, "2571": { seen: 6, first_hop: 0, positions: 12, last: ${now - 4000} } }; true`);
    const steps = [["nodes", "map"], ["nodes", "list"], ["routes", "over"], ["routes", "rep"], ["routes", "mine"], ["conns", "now"], ["conns", "links"], ["conns", "block"], ["backbone", "over"], ["backbone", "servers"], ["wardriving", "people"], ["wardriving", "settings"]];
    for (const [w, h, wn] of [[1400, 900, "1400"], [360, 740, "360"]]) {
      await view(w, h);
      for (const th of ["light", "dark"]) {
        await theme(th);
        for (const [p, s] of steps) {
          const key = { nodes: "nodes", routes: "routes", conns: "conns", backbone: "dht", wardriving: "wardriving" }[p];
          await js(`DS_SEL[${JSON.stringify(key)}] = ${JSON.stringify(s)}; location.hash = "#${p}"; true`); await sleep(700);
          if (p === "nodes") await inject();
          await js(`render(); true`); await sleep(500);
          check(await noOverflow(), `${p}/${s} at ${wn} px ${th}: no sideways scrolling`);
          await shot(`${p}-${s}-${wn}-${th}`);
        }
      }
    }
  }
} finally {
  try { ws.close(); } catch {}
  proc.kill(); server.close();
}
console.log(failed ? "\nFAILED" : "\nAll checks passed");
process.exit(failed ? 1 : 0);
