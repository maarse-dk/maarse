// The Overview of several backbones and the picker (design dashboard-4a, package P5) in a real browser (headless Edge/Chrome)
// against a real, locally started maarse-server. The page is read from maarse-client/server.html on disk; the answers of
// /api/connected/backbones, overview and series are MADE UP by the proxy (one backbone per state, one with a hostile name),
// because nine backbones in every state cannot be had locally. Everything else is the real server's.
//
//   maarse-server --set-admin-password testpass123 --data <dir>
//   maarse-server --data <dir> --http 127.0.0.1:8321 --listen 127.0.0.1:4421 --public-addr 127.0.0.1:4421
//   node tools/dashboard_multi_overview_test.mjs http://127.0.0.1:8321 testpass123 [screenshot folder]
import { spawn } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import http from "node:http";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const [base, password, shots] = process.argv.slice(2);
if (!base || !password) { console.error("Usage: node tools/dashboard_multi_overview_test.mjs <base url of a running maarse-server> <admin password> [screenshot folder]"); process.exit(2); }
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
const secretFile = join(tmpdir(), "maarse-dash-multi-ov-totp-" + new URL(base).port + ".txt");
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
const NOW = Math.floor(Date.now() / 1000);
const EVIL = "<img src=x onerror=window.__pwned=1>";
let fake = false, gone = false;
const gw = { total: 3, up: 2, list: [{ id: "g1", name: "Harbour", up: true, radioTime: { percent: 4.2 }, radioFresh: true, limitPercent: 10 }, { id: "g2", name: "Mill", up: true, radioTime: null, radioFresh: false, limitPercent: 10 }, { id: "g3", name: "Cellar", up: false, radioTime: null, radioFresh: false, limitPercent: 10 }] };
const view = (id, name, state, extra = {}) => ({
  id, name, remoteName: name, address: "0123456789abcdef0123456789abcdef", host: "bb.example", port: 44300, key: "ab".repeat(32), signedBy: "abababab",
  state, lastSeen: NOW - 40, ageS: state === "not_reached" ? 720 : state === "slow" ? 180 : 40, problem: state === "not_reached" ? { code: "timeout", message: "no answer" } : null, version: "0.9.52", uptimeS: 90000,
  ceiling: { level: "read" }, now: { packetsPerMin: 41.6, linksUp: 3, serversLinked: 2, computersLinked: 1 }, counts: { nodesHeard: 120, nodesLastHour: 37, linksKnown: 9 },
  delivery: { dataSeen: 200, dataAcked: 180, latencyP50: 2400, latencyP90: 6000, routeSearches: 10, routesFound: 8 }, alarms: [], gateways: { total: 0, up: 0, list: [] },
  maySee: { overview: true, network: true, traffic: true }, mayManage: true, mayAsk: {}, history: { bytes: 12345 }, added: NOW - 9000, addedBy: "owner", ...extra,
});
const others = () => [
  view("aarhus", "aarhus-bb", "ok", { gateways: gw, alarms: [{ kind: "gateway_down", id: "g3", text: "x" }] }),
  view("odense", "odense-bb", "slow"),
  view("esbjerg", "esbjerg-bb", "not_reached"),
  view("skagen", "skagen-bb", "revoked"),
  view("ribe", "ribe-bb", "paused"),
  view("vejle", "vejle-bb", "too_old", { version: "0.9.30" }),
  view("roskilde", "roskilde-bb", "connecting", { lastSeen: null, ageS: null, now: { packetsPerMin: null, linksUp: null }, counts: null, delivery: null, gateways: { total: 0, up: 0, list: null }, ceiling: null }),
  view("evil", EVIL, "ok", { alarms: [{ kind: "worker_down", id: "g9", text: "x" }] }),
  view("locked", "locked-bb", "ok", { maySee: { overview: false }, now: null, counts: null, delivery: null, alarms: null, gateways: null }),
].filter((b) => !(gone && b.id === "aarhus"));
const local = () => view("local", "localhost", "ok", { host: null, port: null, key: null, ceiling: null, gateways: { total: 0, up: 0, list: [] } });
const list = () => ({ now: NOW, hubName: "hub", hubKey: "00".repeat(32), backbones: others(), local: local(), historyMinutes: 50000, historyBytes: 100000, fineDays: 7, coarseDays: 90 });
const STEP = { 60: [60, 900], 360: [300, 900], 1440: [900, 900], 10080: [7200, 7200], 43200: [28800, 28800] };
function overviewAnswer(minutes) {
  const [step, ds] = STEP[minutes], to = NOW - NOW % 60, from = to - minutes * 60;
  const ids = [local(), ...others()].filter((v) => v.maySee.overview);
  return { now: NOW, from, to, step, deliveryStep: ds, backbones: ids.map((v, i) => {
    const points = [], delivery = [];
    const end = v.state === "connecting" ? from : v.state === "not_reached" ? to - minutes * 20 : to, start = v.id === "odense" ? from + minutes * 30 : from;
    for (let t = start - start % step + step; t < end; t += step) if (!(i === 1 && t > from + minutes * 24 && t < from + minutes * 36)) points.push([t, +(20 + i * 8 + 6 * Math.sin(t / step / 3 + i)).toFixed(1), 10 + i * 6 + Math.round(3 * Math.sin(t / step / 5)), v.id === "aarhus" ? +(30 + 15 * Math.sin(t / step / 4)).toFixed(1) : null]);
    for (let t = start - start % ds + ds; t < end; t += ds) delivery.push([t, +(70 + i * 3 + 8 * Math.sin(t / ds / 2)).toFixed(1), 12]);
    return { id: v.id, name: v.name, local: v.id === "local", state: v.state, historyFrom: start, points, delivery };
  }) };
}
function seriesAnswer(id, minutes) {
  const step = minutes > 2880 ? 600 : 60, to = NOW - NOW % step, rows = [];
  for (let t = to - minutes * 60; t < to; t += step) { const n = step / 60, k = 5 + Math.round(4 * Math.sin(t / 3600)); rows.push({ t, n, rx: 6 * k * n, tx: 3 * k * n, unique: 4 * k * n, nodes: k, announces: 2 * n, dataSeen: 3 * n, acksMatched: 2 * n, routesFound: n, radioRx: 4 * n, backboneRx: 2 * n, forwarded: n, delivered: n, dht: 2 * n, mail: 0, ...(minutes <= 1440 ? { byType: [k * n, 2 * n, 3 * n, n] } : {}) }); }
  return { from: to - minutes * 60, to, step, backbones: [{ id, name: id, rows, gaps: [] }], ...(minutes <= 1440 ? { typeNames: ["Data", "Ack", "Announce", "PathRequest"] } : {}) };
}
function answer(req, res, path) {
  const q = new URL(req.url, "http://x").searchParams, send = (o) => { res.writeHead(200, { "Content-Type": "application/json", "Cache-Control": "no-store" }); res.end(JSON.stringify(o)); return true; };
  if (path === "/api/connected/backbones") return send(list());
  if (path === "/api/connected/overview") return send(overviewAnswer(+q.get("minutes")));
  if (path === "/api/connected/series") return send(seriesAnswer(q.get("backbone"), +q.get("minutes")));
  return false;
}
const page = () => {
  const html = readFileSync(join(root, "maarse-client", "server.html"), "utf8"), wd = readFileSync(join(root, "maarse-host", "src", "wardriving", "dashboard.js"), "utf8");
  return html.replace("</body>", `<script>\n${wd}</script>\n</body>`);
};

const server = http.createServer((req, res) => {
  const path = req.url.split("?")[0];
  if (fake && answer(req, res, path)) return;
  if (req.method === "GET" && path === "/") { res.writeHead(200, { "Content-Type": "text/html; charset=utf-8" }); res.end(page()); return; }
  const file = path === "/i18n.js" ? join(root, "maarse-client", "i18n.js") : /^\/i18n\/[a-z-]+\.json$/.test(path) ? join(root, path.slice(1)) : null;
  if (req.method === "GET" && file && existsSync(file)) { res.writeHead(200, { "Content-Type": file.endsWith(".js") ? "text/javascript; charset=utf-8" : "application/json; charset=utf-8", "Cache-Control": "no-store" }); res.end(readFileSync(file)); return; }
  const headers = { ...req.headers, host: real.host, cookie: "maarse_session=" + cookie, origin: real.origin, referer: real.origin + "/" }; delete headers["accept-encoding"];
  const up = http.request({ host: real.hostname, port: real.port, path: req.url, method: req.method, headers }, (r) => { res.writeHead(r.statusCode, r.headers); r.pipe(res); });
  up.on("error", () => { res.writeHead(502); res.end(); });
  req.pipe(up);
});
await new Promise((r) => server.listen(0, "127.0.0.1", r));
const url = `http://127.0.0.1:${server.address().port}`;

const port = 9501 + Math.floor(Math.random() * 40);
const tmp = mkdtempSync(join(tmpdir(), "maarse-dsov-"));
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
  const noOverflow = () => js(`document.documentElement.scrollWidth <= innerWidth + 1`);
  const api = async (p) => (await fetch(base + p, { headers: { cookie: "maarse_session=" + cookie } })).json();
  await cdp("Network.enable"); await cdp("Page.enable"); await cdp("Runtime.enable");
  await cdp("Network.setCookie", { name: "maarse_session", value: cookie, url: base });
  await cdp("Emulation.setEmulatedMedia", { features: [{ name: "prefers-reduced-motion", value: "reduce" }] });
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang', localStorage.getItem('test:lang') || 'en'); localStorage.setItem('maarse.ds.adv','0'); } catch {} true" });
  const ready = (what) => until(`typeof T !== "undefined" && T && typeof DS !== "undefined" && document.getElementById("nav").children.length > 0 && typeof OVS !== "undefined"`, what || "the dashboard and its first telemetry");
  const full = async (name) => { if (!shots) return; const h = await js(`Math.max(document.documentElement.scrollHeight, innerHeight)`), w = await js(`innerWidth`); await view(w, Math.min(h, 6000)); await sleep(500); await shot(name); await view(w, w < 600 ? 780 : 900); };
  const reload = async () => { await cdp("Page.reload"); await sleep(600); await ready("the page after a reload"); };
  const pick = async (id) => { await js(`document.querySelector('#ds-bb-pop [data-pick="${id}"]').click(); true`); await sleep(900); };
  const overviewText = () => text('.page[data-page="overview"]');

  console.log("Only this server");
  await view(1400, 900);
  await cdp("Page.navigate", { url: url + "/#overview" }); await ready();
  await sleep(3000);
  check(await js(`document.getElementById("ds-bb").classList.contains("static")`), "the picker is a plain label");
  check(await vis("#ov-hero") && await vis("#ov-keys") && !(await vis("#ov-multi .ds-card")), "the Overview is this server's page");
  await full("only-this-1400-light");

  console.log("All backbones");
  fake = true; await reload();
  await until(`document.querySelectorAll("#ds-bb-pop [data-pick]").length === 11`, "the picker with nine backbones");
  await pick("all");
  await until(`document.querySelectorAll(".ds-ov-bbc").length === 10 && document.querySelectorAll("#ovm-legend [data-ov-line]").length > 0`, "the cards and the graphs");
  check(/of 10 connected/.test(await text("#ds-bb")), "the picker says how many are connected: " + (await text("#ds-bb")).replace(/\n/g, " "));
  check(await js(`document.getElementById("ds-bb-dot").classList.contains("warn")`), "its dot is amber while not all are connected");
  check(await js(`document.querySelectorAll(".page[data-page=overview] .ds-banner:not([hidden])").length`) === 1, "one banner");
  check(/cannot be read/.test(await text("#ovm-top .ds-banner")), "it counts the backbones that cannot be read");
  check(await js(`document.querySelectorAll("#ovm-alarms .ds-row").length`) === 2, "two alarms, each with its backbone");
  check(/MeshCore gateway Cellar is not connected/.test(await text("#ovm-alarms")) && /Not included:/.test(await text("#ovm-alarms")), "alarm text is made from its kind; the left-out ones are named");
  const card = (id) => text(`.ds-ov-bbc[data-ov-pick="${id}"]`);
  check(/This server/i.test(await card("local")), "this server's card says it is the hub");
  check(/2 of 3/.test(await card("aarhus")), "gateways 2 of 3 when one is down");
  const wait = await card("roskilde");
  check((await js(`[...document.querySelectorAll('.ds-ov-bbc[data-ov-pick="roskilde"] .ds-ov-vals b')].map(b => b.textContent).join()`)) === "–,–,–,–" && /Waiting/.test(wait), "connecting: dashes, never zeros");
  check(/do not show its numbers/.test(await card("locked")), "no right there: said, no numbers");
  check(/Not reached for 12 min/.test(await card("esbjerg")) && await js(`getComputedStyle(document.querySelector('.ds-ov-bbc[data-ov-pick="esbjerg"] .ds-ov-vals')).opacity < 1 && getComputedStyle(document.querySelector('.ds-ov-bbc[data-ov-pick="esbjerg"] .h')).opacity === "1"`), "not reached: grey values, clear name and reason");
  check(await js(`!window.__pwned && !document.querySelector("#ds-main img[src=x], #ds-bb-pop img[src=x]")`) && (await card("evil")).includes("<img"), "a hostile name shows as text");
  check(await js(`["ovm-c-packets","ovm-c-nodes","ovm-c-delivery","ovm-c-radio"].every(id => document.getElementById(id).offsetParent)`), "four graphs");
  const same = await js(`(() => { const c = document.querySelector('.ds-ov-bbc[data-ov-pick="aarhus"]').style.getPropertyValue("--c"), l = document.querySelector('[data-ov-line="aarhus"]').style.getPropertyValue("--c"), p = document.querySelector('.ds-ov-bbc[data-ov-pick="aarhus"] path').getAttribute("stroke"); const cv = document.getElementById("ovm-c-packets"), d = cv.getContext("2d").getImageData(0, 0, cv.width, cv.height).data, rgb = [1,3,5].map(i => parseInt(c.slice(i, i+2), 16)); let n = 0; for (let i = 0; i < d.length; i += 4) if (d[i+3] > 200 && rgb.every((x, k) => Math.abs(d[i+k] - x) < 3)) n++; return [c === l && c === p, n]; })()`);
  check(same[0] && same[1] > 50, "one colour for a backbone on card, small line, legend and graph (" + same[1] + " pixels)");
  check(await js(`document.querySelector('[data-ov-line="locked"]') === null && /not reached for 12 min/.test(document.getElementById("ovm-legend").textContent) && /access withdrawn/.test(document.getElementById("ovm-legend").textContent) && /history from/.test(document.getElementById("ovm-legend").textContent)`), "the legend says why a line is short, and has no line without the right");
  check(await js(`[...document.querySelectorAll("#ovm-legend [data-ov-line]")].filter(b => b.getAttribute("aria-pressed") === "true").length`) === 8, "the first eight lines are on");
  check((await text("#ovm-legend")).includes("None"), "with more than eight there is All and None");
  await js(`document.querySelector('[data-ov-line="aarhus"]').focus(); document.querySelector('[data-ov-line="aarhus"]').click(); true`); await sleep(300);
  check(await js(`document.querySelector('[data-ov-line="aarhus"]').getAttribute("aria-pressed") === "false" && document.activeElement.dataset.ovLine === "aarhus"`), "a legend entry switches its line off and keeps the focus");
  check(await js(`document.getElementById("ovm-card-radio").hidden === false`), "the radio card is there while a backbone has radio numbers");
  await click('[data-ov-line="aarhus"]');
  const tooSmall = await js(`[...document.querySelectorAll("#ov-multi button, #ds-bb, #ds-bb-pop button")].filter(e => e.offsetParent && e.getBoundingClientRect().height < 47.5).map(e => e.className || e.id)`);
  check(!tooSmall.length, "every button is at least 48 px high " + tooSmall.join());
  await theme("light"); await js(`dispatchEvent(new Event("resize")); true`); await full("all-1400-light");
  await theme("dark"); await js(`dispatchEvent(new Event("resize")); true`); await sleep(400); await full("all-1400-dark");
  await click("#ds-bb"); await sleep(300); await shot("picker-1400-dark"); await click("#ds-bb");
  await view(360, 780); await sleep(600);
  check(await noOverflow(), "360 px: nothing wider than the screen (all)");
  await full("all-360-dark");
  await theme("light"); await js(`dispatchEvent(new Event("resize")); true`); await sleep(400); await full("all-360-light");

  console.log("One other backbone");
  await view(1400, 900); await sleep(400);
  await click('.ds-ov-bbc[data-ov-pick="aarhus"]'); await sleep(1500);
  check(await js(`bbSel === "aarhus" && page === "overview"`), "a card picks its backbone and stays on the Overview");
  check(/aarhus-bb/i.test(await overviewText()) && /2 of 3/.test(await text("#ovm-hero")) && /90 %/.test(await text("#ovm-hero")), "hero: its numbers");
  check(/Radio time of Harbour/.test(await text("#ovm-keys")) && /4\.2 %/.test(await text("#ovm-keys")) && /37 in the last hour, 120 ever/.test(await text("#ovm-keys")), "key numbers, radio time per gateway");
  check(!/Mail waiting|Forwarded for others|noise/i.test(await text("#ovm-top")), "what is not sent is left out, not shown empty");
  await until(`document.getElementById("c-traffic").offsetParent !== null`, "the graphs");
  check(await js(`document.querySelectorAll("#ov-graphs canvas").length === 6 && [...document.querySelectorAll("#ov-graphs canvas")].every(c => c.offsetParent)`), "six graphs");
  check(/Announce/.test(await text("#l-types")), "packet types with the hub's names");
  await full("one-1400-light");
  await theme("dark"); await js(`dispatchEvent(new Event("resize")); true`); await sleep(400); await full("one-1400-dark"); await theme("light");
  check(await js(`document.querySelectorAll("#ds-range button").length === 5`), "7 d and 30 d are offered");
  await click('#ds-range [data-range="10080"]'); await sleep(1500);
  check(/kept for 24 hours/.test(await text("#ov-slot-types")), "7 days: packet types are kept for 24 hours");
  await view(360, 780); await sleep(600); check(await noOverflow(), "360 px: nothing wider than the screen (one)"); await full("one-360-light");
  await theme("dark"); await js(`dispatchEvent(new Event("resize")); true`); await sleep(400); await full("one-360-dark"); await theme("light");
  await view(1400, 900);
  for (const [id, words] of [["esbjerg", /Not reached for 12 min/], ["skagen", /stopped letting this hub see it/], ["ribe", /allows no reading/], ["vejle", /Update it first/], ["roskilde", /Waiting for the first numbers/], ["odense", /3 min old/], ["locked", /do not show its numbers/]]) {
    await pick(id);
    check(words.test(await overviewText()), id + ": " + words.source);
    if (id === "skagen" || id === "roskilde" || id === "esbjerg") await full("one-" + id + "-1400-light");
  }

  console.log("Pages that cannot combine");
  await pick("aarhus");
  await js(`T.nodes.push({ addr: "77317731", name: "PLANT77317", role: "Client", last_seen: Date.now() / 1000, first_seen: Date.now() / 1000, announces: 1 }); NAMES.set("77317731", "PLANT77317"); true`);
  const keys = await js(`Object.keys(PAGES).filter(k => !["overview","backbones","people","access","tokens","audit","account","nodes","conns","links","live","journeys","delivery"].includes(k))`);
  const leaks = [];
  for (const k of keys) {
    await go(k); await sleep(200);
    const r = await js(`(() => { const p = document.querySelector('.page.on'); if (!p) return "no page"; const vis = [...p.children].filter(c => !c.classList.contains("ds-lo") && getComputedStyle(c).display !== "none"); return vis.length ? "shows " + vis.length : p.innerText.includes("PLANT77317") ? "planted" : p.querySelector(".ds-lo .ds-empty") ? "" : "no note"; })()`);
    if (r) leaks.push(k + ": " + r);
  }
  check(!leaks.length, "one other backbone: " + keys.length + " pages show nothing of this server " + leaks.join("; "));
  await go("settings"); await sleep(300);
  check(/Settings on aarhus-bb is not shown here/.test(await text('.page.on .ds-lo')) && /Remote control of aarhus-bb/.test(await text('.page.on .ds-lo')), "Settings: says so, with the way to remote control");
  await full("local-only-settings-1400");
  await click('.page.on [data-lo="remote"]'); await sleep(900);
  check(await js(`page === "backbones" && /aarhus-bb/.test(document.querySelector("#bb-detail")?.textContent || "") && !!document.querySelector('#bb-detail [data-seg="remote"][aria-selected="true"]')`), "the row opens its remote control");
  await go("trail"); await click('.page.on [data-lo="here"]'); await sleep(600);
  check(await js(`bbSel === "local" && !document.querySelector(".page.on").classList.contains("ds-notlocal")`), "Show this server picks this server");
  await pick("all");
  await go("trail"); await sleep(300);
  check(/Showing .* only\./.test(await text('.page.on .ds-lo')) && /not shared between backbones/.test(await text('.page.on .ds-lo')), "All: this server's page with the banner");
  await go("overview");

  console.log("Kept over a reload, and a choice that is gone");
  await pick("odense"); await reload(); await sleep(3500);
  check(await js(`bbSel === "odense" && range === 10080 && document.getElementById("ds-bb-name").textContent === "odense-bb"`), "backbone and range survive a reload");
  await pick("aarhus"); gone = true; await reload(); await sleep(3500);
  check(await js(`bbSel === "local" && localStorage.getItem("maarse.ds.backbone") === "local"`) && await vis("#ov-hero"), "a disconnected choice falls back to this server");
  gone = false;

  console.log("Danish");
  await js(`localStorage.setItem("test:lang", "da"); localStorage.setItem("maarse.ds.range", "1440"); true`); await reload(); await sleep(3500);
  await pick("all"); await sleep(1500);
  check(/Alle backbones/i.test(await overviewText()) && /Pakker pr\. minut/i.test(await overviewText()) && /Kræver din opmærksomhed/i.test(await overviewText()), "Danish: all backbones");
  const english = await js(`(document.querySelector(".page[data-page=overview]").innerText.match(/\\b(Waiting|reached|connected|packets|nodes|links up|gateways alarm|This server|history from|access withdrawn)\\b/gi) || []).join()`);
  check(!english, "no English words left " + english);
  await full("all-1400-da");
  await view(360, 780); await sleep(600); await full("all-360-da");
  await view(1400, 900); await pick("aarhus"); await sleep(1500); await full("one-1400-da");
  await view(360, 780); await sleep(600); await full("one-360-da");
  check(await noOverflow(), "360 px Danish: nothing wider than the screen");
  check(!errors.length, "no page errors " + errors.slice(0, 2).join(" | "));
} finally {
  proc.kill();
  server.close();
}
console.log(failed ? "\nFAILED" : "\nAll checks passed");
process.exit(failed ? 1 : 0);
