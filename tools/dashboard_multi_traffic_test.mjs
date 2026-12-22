// The Traffic pages (Live, Journeys, Delivery) across backbones (design dashboard-4a 3.3, package P7) in a real browser (headless Edge/Chrome)
// against a real, locally started maarse-server. The page is read from maarse-client/server.html on disk; the answers of
// /api/connected/backbones, overview, series and read are MADE UP by the proxy (one backbone per state, hostile names and
// texts), and it counts the read requests. Everything else is the real server's.
//
//   maarse-server --set-admin-password testpass123 --data <dir>
//   maarse-server --data <dir> --http 127.0.0.1:8321 --listen 127.0.0.1:4421 --public-addr 127.0.0.1:4421
//   node tools/dashboard_multi_traffic_test.mjs http://127.0.0.1:8321 testpass123 [screenshot folder]
import { spawn } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import http from "node:http";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const [base, password, shots] = process.argv.slice(2);
if (!base || !password) { console.error("Usage: node tools/dashboard_multi_traffic_test.mjs <base url of a running maarse-server> <admin password> [screenshot folder]"); process.exit(2); }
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
const secretFile = join(tmpdir(), "maarse-dash-multi-tr-totp-" + new URL(base).port + ".txt");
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
let fake = false, evilText = true;
const reads = [];   // {t, id, table, args}
const view = (id, name, state, extra = {}) => ({
  id, name, state, lastSeen: NOW - 40, ageS: state === "not_reached" ? 720 : state === "slow" ? 180 : 40, problem: state === "not_reached" ? { code: "timeout", message: "no answer" } : null, version: "0.9.52", uptimeS: 90000,
  clockSkewS: 0, ceiling: { level: "read" }, now: { packetsPerMin: 41.6, linksUp: 3 }, counts: { nodesHeard: 120, nodesLastHour: 37, linksKnown: 9 },
  delivery: { dataSeen: 200, dataAcked: 180, latencyP50: 2400, latencyP90: 6000, routeSearches: 10, routesFound: 8 }, alarms: [], gateways: { total: 0, up: 0, list: [] },
  maySee: { overview: true, network: true, traffic: true }, mayManage: true, history: { bytes: 12345 }, ...extra,
});
const others = () => [
  view("aarhus", "aarhus-bb", "ok", { clockSkewS: 120 }),
  view("odense", "odense-bb", "slow"),
  view("esbjerg", "esbjerg-bb", "not_reached"),
  view("skagen", "skagen-bb", "revoked"),
  view("ribe", "ribe-bb", "paused"),
  view("vejle", "vejle-bb", "too_old", { version: "0.9.30" }),
  view("roskilde", "roskilde-bb", "connecting", { lastSeen: null, ageS: null, now: { packetsPerMin: null }, counts: null, delivery: null }),
  view("evil", EVIL, "ok"),
  view("locked", "locked-bb", "ok", { maySee: { overview: false, traffic: false }, now: null, counts: null, delivery: null }),
  view("fyn", "fyn-empty", "not_reached"),
];
const local = () => view("local", "localhost", "ok", { ceiling: null });
const list = () => ({ now: NOW, hubName: "hub", hubKey: "00".repeat(32), backbones: others(), local: local(), historyMinutes: 50000, historyBytes: 100000, fineDays: 7, coarseDays: 90 });
const STEP = { 60: [60, 900], 360: [300, 900], 1440: [900, 900], 10080: [7200, 7200], 43200: [28800, 28800] };
function overviewAnswer(minutes) {
  const [step, ds] = STEP[minutes], to = NOW - NOW % 60, from = to - minutes * 60;
  const ids = [local(), ...others()].filter((v) => v.maySee.overview);
  return { now: NOW, from, to, step, deliveryStep: ds, backbones: ids.map((v, i) => {
    const points = [], delivery = [], end = v.state === "connecting" ? from : v.state === "not_reached" ? to - minutes * 20 : to;
    for (let t = from - from % step + step; t < end; t += step) points.push([t, +(20 + i * 8 + 6 * Math.sin(t / step / 3 + i)).toFixed(1), 10, null]);
    for (let t = from - from % ds + ds; t < end; t += ds) delivery.push([t, +(60 + i * 4 + 6 * Math.sin(t / ds / 2)).toFixed(1), 12]);
    return { id: v.id, name: v.name, local: v.id === "local", state: v.state, historyFrom: from, points, delivery };
  }) };
}
function seriesAnswer(id, minutes) {
  const step = minutes > 2880 ? 600 : 60, to = NOW - NOW % step, rows = [];
  for (let t = to - minutes * 60; t <= to; t += step) { const n = step / 60, k = 5 + Math.round(4 * Math.sin(t / 3600)); rows.push({ t, n, rx: 6 * k * n, tx: 3 * k * n }); }
  return { from: to - minutes * 60, to, step, backbones: [{ id, name: id, rows, gaps: [] }] };
}
const PID = "aabbccddeeff0011", PID2 = "1122334455667788";
const seqs = {};
function eventsAnswer(id, args) {
  const base = (seqs[id] ||= { n: 0 });
  const ev = (o) => ({ seq: ++base.n, wall: Date.now() - (id === "aarhus" ? 0 : 1000) + (id === "aarhus" ? 120000 : 0), ...o });
  const link = { kind: "radio", name: evilText ? EVIL : "868 MHz", peerTag: null };
  const first = args.since === 0 || args.session !== "s-" + id;
  const items = first
    ? [ev({ kind: "rx", ptype: "Data", hops: 2, dest: "77317731", size: 48, pid: PID, snr: 7, link, path: ["0a1b", "2c3d"] }),
      ev({ kind: "tx", ptype: "Announce", hops: 1, dest: "0badf00d", size: 90, links: [{ kind: "backbone", name: null }] }),
      ev({ kind: "rx", ptype: evilText ? EVIL : "Ack", hops: 1, dest: evilText ? EVIL : "12345678", link }),
      ev({ kind: "mail", op: evilText ? EVIL : "stored", recipient: "12345678", waiting: 2 })]
    : [ev({ kind: "rx", ptype: "Hello", hops: 0, size: 12, link })];
  return { ok: true, id, table: "events", fetched: Math.floor(Date.now() / 1000), ageS: 0, stale: false, problem: null, total: base.n, matched: items.length, truncated: false, items, session: "s-" + id, next: base.n, skipped: first && id === "aarhus" ? 7 : 0 };
}
function journeysAnswer(id) {
  const t = Date.now() - 600000 + (id === "aarhus" ? 120000 : 0);
  const step = (dt, what, extra = {}) => ({ t: t + dt, what, hops: 1, path: ["0a1b"], note: "", links: [{ kind: "radio", name: evilText ? EVIL : "868 MHz" }], ...extra });
  const items = [{ id: PID, to: "77317731", first: t, last: t + 5000, done: id === "aarhus" ? null : t + 9000, steps: [step(0, "data"), step(5000, "carried to " + id, { note: evilText ? EVIL : "a note" })] }];
  if (id === "aarhus") items.push({ id: PID2, to: null, first: t + 1000, last: t + 1000, done: null, steps: [step(1000, evilText ? EVIL : "data")] });
  return { ok: true, id, table: "journeys", fetched: Math.floor(Date.now() / 1000), ageS: 0, stale: false, problem: null, total: items.length, matched: items.length, truncated: false, items };
}
function readAnswer(body) {
  const { id, table, args } = body, v = others().find((x) => x.id === id);
  reads.push({ t: Date.now(), id, table, args });
  if (id === "fyn") return { ok: false, id, table, code: "not_reached", message: "fyn-empty is not reached." };
  const a = table === "events" ? eventsAnswer(id, args) : journeysAnswer(id);
  if (v?.state === "not_reached") { a.stale = true; a.fetched = NOW - 700; a.problem = { code: "timeout", message: "no answer" }; }
  return a;
}
function answer(req, res, path) {
  const q = new URL(req.url, "http://x").searchParams, send = (o) => { res.writeHead(200, { "Content-Type": "application/json", "Cache-Control": "no-store" }); res.end(JSON.stringify(o)); return true; };
  if (path === "/api/connected/backbones") return send(list());
  if (path === "/api/connected/overview") return send(overviewAnswer(+q.get("minutes")));
  if (path === "/api/connected/series") return send(seriesAnswer(q.get("backbone"), +q.get("minutes")));
  if (path === "/api/connected/read") { let b = ""; req.on("data", (d) => (b += d)); req.on("end", () => send(readAnswer(JSON.parse(b)))); return true; }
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

const port = 9441 + Math.floor(Math.random() * 40);
const tmp = mkdtempSync(join(tmpdir(), "maarse-dstr7-"));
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

  const reqs = (table, from) => reads.filter((r) => r.table === table && r.t >= from).length;
  const act = (name) => text(`.page[data-page="${name}"]`);
  const clean = () => js(`!window.__pwned && !document.querySelector("#ds-main img[src=x]")`);
  const local = () => js(`(() => { const now = Date.now(); events.push({ seq: 900001, wall: now - 2000, kind: "rx", ptype: "Data", dest: "99999999", hops: 1, size: 30, link: "LOCALLINK" }, { seq: 900002, wall: now - 1500, kind: "log", text: "a local log line" }); T.journeys = [{ id: "${"aabbccddeeff0011"}", dest: "77317731", first: now - 500000, last: now - 490000, done: null, steps: [{ t: now - 500000, what: "data", link: "LOCALLINK" }] }, { id: "feedfeedfeedfeed", dest: "55555555", first: now - 300000, last: now - 300000, done: now - 290000, steps: [{ t: now - 300000, what: "data", link: "LOCALLINK" }] }]; T.delivery.data_seen = 10; T.delivery.data_acked = 9; T.delivery.latency = [[Math.floor(now / 1000) - 100, 1500, 2]]; return true; })()`);
  const both = async (name) => { await theme("light"); await js(`dispatchEvent(new Event("resize")); true`); await sleep(500); await full(name + "-light"); await theme("dark"); await js(`dispatchEvent(new Event("resize")); true`); await sleep(500); await full(name + "-dark"); await theme("light"); };
  const narrowShot = async (name) => { await view(360, 780); await sleep(700); check(await noOverflow(), "360 px: nothing wider than the screen (" + name + ")"); await both(name + "-360"); await view(1400, 900); await sleep(400); };

  console.log("Only this server");
  await view(1400, 900);
  await cdp("Page.navigate", { url: url + "/#live" }); await ready();
  await sleep(2500);
  check(await js(`["live-hero","c-live","filters","search","pause","clear","live","live-list","live-empty","live-detail"].every(id => !!document.getElementById(id)) && getComputedStyle(document.querySelector(".ds-tr-bbcol")).display === "none"`), "old ids, no Backbone column");

  console.log("Live, all backbones");
  fake = true; await reload();
  await until(`document.querySelectorAll("#ds-bb-pop [data-pick]").length === 12`, "the picker");
  await go("live"); await pick("all"); await local(); await sleep(4000);
  const live = () => act("live");
  check(/aarhus-bb/.test(await live()) && /LOCALLINK/.test(await live()) && /odense-bb/.test(await live()), "events of this server and of others, with their backbone");
  check(await js(`[...document.querySelectorAll("#live tr.ev")].length > 4 && getComputedStyle(document.querySelector("th.ds-tr-bbcol")).display !== "none"`), "Backbone column");
  check(!reads.some((r) => ["skagen", "ribe", "vejle", "roskilde", "locked", "esbjerg", "fyn"].includes(r.id)), "no request for a closed, unreached or forbidden backbone");
  check(/Not included:/.test(await live()) && /skagen-bb/.test(await live()), "the left-out ones are named");
  check(/7 packets from aarhus-bb are not shown/.test(await live()), "skipped line");
  check(await js(`[...document.querySelectorAll("#live-hero .ds-fact")].length === 11 && !document.querySelector("#live-hero .ds-big")`), "hero: one number per backbone, no sum");
  check(await js(`document.querySelector("#tr-live-lg").offsetParent !== null && document.getElementById("c-live").offsetParent !== null`), "one graph with a legend of backbones");
  check(await clean() && (await live()).includes("<img"), "hostile names and texts show as text");
  check(await js(`[...document.querySelectorAll("#live tr.ev")].every(tr => !/NaN|undefined|null/.test(tr.innerText))`), "no undefined, null or NaN in the lines");
  // Time correction: aarhus' clock is 120 s ahead, so its events are shown at this hub's time.
  check(await js(`(() => { const tr = [...document.querySelectorAll("#live tr.ev")].find(r => r.dataset.seq.startsWith("aarhus#")); const [h, m, s] = tr.cells[0].textContent.match(/[0-9]+/g).map(Number), d = new Date(); return Math.abs((h * 3600 + m * 60 + s) - (d.getHours() * 3600 + d.getMinutes() * 60 + d.getSeconds())) < 60; })()`), "the other clock is corrected");
  check(await noOverflow() && await js(`!document.querySelector('.page[data-page="live"] .legend:not(.ds-tr-bblegend)').offsetParent`) && /not reached/i.test(await text("#tr-live-lg")), "1400 px: fits, one legend, which says why a line stops");
  check(await vis("#ds-sub"), "the page keeps its one-line description");
  await both("live-all-1400");
  await js(`[...document.querySelectorAll("#live tr.ev")].find(r => r.dataset.seq.startsWith("aarhus#") && /Message/.test(r.cells[2].textContent)).click(); true`); await sleep(400);
  check(/aarhus-bb/.test(await text("#live-detail")) && /77317731/.test(await text("#live-detail")) && await clean(), "detail of a remote packet");
  await shot("live-all-detail-1400");
  await narrowShot("live-all");

  console.log("Pause and leaving stop the requests");
  let from = Date.now(); await sleep(7000);
  check(reqs("events", from) >= 4, "about every 3 s per backbone while open (" + reqs("events", from) + " in 7 s for 3 backbones)");
  const per = reads.filter((r) => r.table === "events" && r.id === "aarhus" && r.t >= from);
  check(per.length >= 2 && per.length <= 3 && per[per.length - 1].args.since > 0 && per[0].args.session === "s-aarhus", "continues from session and since");
  await click("#pause"); await sleep(800); from = Date.now(); await sleep(7000);
  check(reqs("events", from) === 0, "Pause: no requests");
  await click("#pause"); await sleep(4000); check(reqs("events", from) > 0, "Resume asks again");
  await go("overview"); await sleep(800); from = Date.now(); await sleep(7000);
  check(reqs("events", from) === 0, "leaving Live: no requests");
  await go("live");
  await click("#clear"); await sleep(200);
  check(await js(`!document.querySelector("#live tr.ev")`), "Clear empties the list");

  console.log("Live, one other backbone");
  await js(`paused = false; true`); await reload(); await go("live"); await pick("aarhus"); await sleep(4000);
  check(/Traffic on aarhus-bb/i.test(await act("live")) && /42/.test(await text("#live-hero")) && !/LOCALLINK/.test(await act("live")), "its numbers and list, nothing of this server");
  check(await js(`!document.querySelector('#filters [data-k="log"], #filters [data-k="modem"], #filters [data-k="admin"]') && !!document.querySelector('#filters [data-k="rx"]')`), "only the kinds that leave a backbone");
  check(await js(`document.getElementById("c-live").offsetParent !== null`), "graph from its series");
  await both("live-one-1400"); await narrowShot("live-one");
  await pick("esbjerg"); await sleep(3500);
  check(/Not reached for 12 min/.test(await act("live")) && /Answer from/.test(await act("live")) && await js(`document.querySelectorAll("#live tr.ev").length > 0 && +getComputedStyle(document.querySelector("#live tr.ev")).opacity < 1`), "not reached: the last answer, grey, with its time");
  await both("live-notreached-1400");
  await pick("fyn"); await sleep(3500);
  check(/Not reached/.test(await text("#live-empty")) && /Try now/.test(await text("#live-empty")), "not reached and nothing kept: says so, with Try now");
  from = Date.now(); await js(`document.querySelector('#live-empty [data-tr="try"]').click(); true`); await sleep(400); check(reqs("events", from) >= 1, "Try now asks at once");
  await shot("live-fyn-1400");
  for (const [id, words, name] of [["skagen", /stopped letting this hub see it/, "revoked"], ["ribe", /allows no reading/, "paused"], ["vejle", /Update it first/, "too_old"], ["roskilde", /Waiting for the first numbers/, "connecting"], ["locked", /do not show its traffic/, "norights"]]) {
    from = Date.now(); await pick(id); await sleep(3500);
    check(words.test(await act("live")) && reqs("events", from) === 0 && await js(`!document.querySelector("#live tr.ev")`), name + ": said, no request, no old answer");
    await shot("live-" + name + "-1400");
  }

  console.log("Journeys");
  await pick("all"); await go("journeys"); await local(); await sleep(4000); await js(`render(); true`); await sleep(500);
  const jr = () => act("journeys");
  await local(); await js(`render(); true`); await sleep(300);
  check(/seen on/.test(await jr()) && await js(`document.querySelectorAll("#jr-table [data-j]").length`) === 3, "one row per packet ID (3)");
  check(await js(`(() => { const r = document.querySelector('#jr-table [data-j="aabbccddeeff0011"]').innerText; return /aarhus-bb/.test(r) && /localhost|127/.test(r) && /done/.test(r); })()`), "done when any backbone saw it done; names who saw it");
  check(await js(`!document.querySelector('.page[data-page="journeys"] .ds-tr-grid2').offsetParent`), "the waiting-time graphs are left out");
  await click('#jr-table [data-j="aabbccddeeff0011"]'); await sleep(500);
  check(await js(`document.querySelectorAll("#jr-detail .ds-tr-jblock").length`) >= 3, "one block of steps per backbone");
  check(await clean(), "hostile texts in journeys show as text");
  await both("journeys-all-1400"); await narrowShot("journeys-all");
  await click("#jr-carry"); await sleep(500); check(await js(`document.querySelectorAll("#jr-table [data-j]").length`) === 1, "Only carried");
  await click("#jr-carry"); await click("#jr-open"); await sleep(500); check(await js(`document.querySelectorAll("#jr-table [data-j]").length`) === 1, "Only unfinished"); await click("#jr-open");
  await pick("aarhus"); await sleep(3000);
  check(/Messages followed on aarhus-bb/i.test(await jr()) && !/LOCALLINK/.test(await jr()) && await js(`document.querySelectorAll("#jr-table [data-j]").length`) === 2, "one other: its journeys only");
  await click('#jr-table [data-j="aabbccddeeff0011"]'); await sleep(500);
  await both("journeys-one-1400"); await narrowShot("journeys-one");
  from = Date.now(); await go("overview"); await sleep(12000); check(reqs("journeys", from) === 0, "leaving Journeys: no requests");
  await go("journeys"); await pick("ribe"); await sleep(1500);
  check(/allows no reading/.test(await jr()) && await js(`!document.querySelector("#jr-table [data-j]")`), "paused: no journeys");

  console.log("Delivery");
  await pick("all"); await go("delivery"); await local(); await js(`render(); true`); await sleep(1500);
  const del = () => act("delivery");
  check(await js(`document.querySelectorAll("#del-tiles .ds-row").length`) === 4 && /90 %/.test(await text("#del-tiles")), "one row per backbone that answers");
  check(await js(`document.getElementById("c-tr-dg").offsetParent !== null && document.getElementById("c-lat").offsetParent !== null`) && /every message/i.test(await del()), "combined graph, then this server's own graphs under its name");
  check(/Not included:/.test(await del()) && await clean(), "left out named, hostile name as text");
  await both("delivery-all-1400"); await narrowShot("delivery-all");
  await pick("aarhus"); await sleep(1500);
  check(/Delivery on aarhus-bb/i.test(await del()) && /90 %/.test(await text("#del-tiles")) && /stays on that backbone/.test(await del()) && !(await vis("#c-lat")), "one other: its numbers and graph, no dots");
  await both("delivery-one-1400"); await narrowShot("delivery-one");
  await pick("esbjerg"); await sleep(1500); check(/Not reached/.test(await del()) && await js(`+getComputedStyle(document.querySelector("#del-tiles .ds-big")).opacity < 1`), "not reached: grey"); await shot("delivery-notreached-1400");
  await pick("roskilde"); await sleep(1000); check(/–/.test(await text("#del-tiles")) && !/\b0 %/.test(await text("#del-tiles")), "connecting: dashes"); 
  await pick("local"); await sleep(800); await local(); await js(`render(); true`); await sleep(300);
  check(await js(`document.getElementById("tr-dg").hidden && document.getElementById("c-lat").offsetParent !== null`) && /Delivery on this server/i.test(await del()), "back to this server: as before");
  await go("journeys"); await sleep(500); check(await js(`document.querySelectorAll("#jr-table [data-j]").length`) >= 0 && /Time carried/i.test(await act("journeys")), "journeys as before");
  await go("live"); await sleep(500); check(await js(`getComputedStyle(document.querySelector("th.ds-tr-bbcol")).display === "none" && document.getElementById("tr-live-lg").hidden`), "live as before");

  console.log("Danish");
  evilText = false;
  await js(`localStorage.setItem("test:lang", "da"); true`); await reload(); await sleep(2500);
  await pick("all"); await go("live"); await local(); await sleep(4000);
  check(/Trafik på alle backbones/i.test(await act("live")) && /Ikke med:/.test(await act("live")), "Danish: live");
  await both("live-all-da"); await narrowShot("live-all-da");
  await go("journeys"); await sleep(3000); await click('#jr-table [data-j]'); await sleep(500); check(/set på/.test(await act("journeys")), "Danish: journeys"); await both("journeys-all-da"); await narrowShot("journeys-all-da");
  await go("delivery"); await sleep(1500); check(/hver besked/.test(await act("delivery")), "Danish: delivery"); await both("delivery-all-da"); await narrowShot("delivery-all-da");
  await pick("esbjerg"); await go("live"); await sleep(3500); await full("live-notreached-da"); await narrowShot("live-notreached-da");
  await go("delivery"); await sleep(1000); await full("delivery-one-da"); await narrowShot("delivery-one-da");
  const english = await js(`(document.querySelector(".page.on").innerText.match(/\\b(Waiting|reached|Delivery|Route searches|every message|not shown)\\b/g) || []).join()`);
  check(!english, "no English words left " + english);
  check(!errors.length, "no page errors " + errors.slice(0, 2).join(" | "));
} finally {
  proc.kill();
  server.close();
}
console.log(failed ? "\nFAILED" : "\nAll checks passed");
process.exit(failed ? 1 : 0);
