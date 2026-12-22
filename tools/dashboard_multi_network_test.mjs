// Network pages across backbones: Nodes and Links (design dashboard-4a, package P8) in a real browser (headless Edge/Chrome)
// against a real, locally started maarse-server. The page is read from maarse-client/server.html on disk; the answers of
// /api/connected/backbones, read and graph, and a few nodes of this server, are MADE UP by the proxy,
// because nine backbones in every state cannot be had locally. Everything else is the real server's.
//
//   maarse-server --set-admin-password testpass123 --data <dir>
//   maarse-server --data <dir> --http 127.0.0.1:8321 --listen 127.0.0.1:4421 --public-addr 127.0.0.1:4421
//   node tools/dashboard_multi_network_test.mjs http://127.0.0.1:8321 testpass123 [screenshot folder]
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
const secretFile = join(tmpdir(), "maarse-dash-multi-net-totp-" + new URL(base).port + ".txt");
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
let fake = true, gone = false;
const gw = { total: 3, up: 2, list: [{ id: "g1", name: "Harbour", up: true, radioTime: { percent: 4.2 }, radioFresh: true, limitPercent: 10 }, { id: "g2", name: "Mill", up: true, radioTime: null, radioFresh: false, limitPercent: 10 }, { id: "g3", name: "Cellar", up: false, radioTime: null, radioFresh: false, limitPercent: 10 }] };
const link = (name, kind, up, server, rxPackets, txPackets) => ({ name, kind, up, server, lastPacket: NOW - 90, rxPackets, txPackets, rxPerMin: 1, txPerMin: 1 });
const view = (id, name, state, extra = {}) => ({
  id, name, remoteName: name, address: "0123456789abcdef0123456789abcdef", host: "bb.example", port: 44300, key: "ab".repeat(32), signedBy: "abababab",
  state, lastSeen: NOW - 40, ageS: state === "not_reached" ? 720 : state === "slow" ? 180 : 40, problem: state === "not_reached" ? { code: "timeout", message: "no answer" } : null, version: "0.9.52", uptimeS: 90000,
  ceiling: { level: "read" }, now: { packetsPerMin: 41.6, linksUp: 3, serversLinked: 2, computersLinked: 1 }, counts: { nodesHeard: 120, nodesLastHour: 37, linksKnown: 9 },
  delivery: { dataSeen: 200, dataAcked: 180, latencyP50: 2400, latencyP90: 6000, routeSearches: 10, routesFound: 8 }, alarms: [], gateways: { total: 0, up: 0, list: [] },
  maySee: { overview: true, network: true, traffic: true }, mayManage: true, mayAsk: {}, history: { bytes: 12345 }, added: NOW - 9000, addedBy: "owner", ...extra,
});
const others = () => [
  view("aarhus", "aarhus-bb", "ok", { gateways: gw, alarms: [{ kind: "gateway_down", id: "g3", text: "x" }], links: [
    link("tcp out 198.51.100.x:4242", "backbone", true, true, 1520, 990),
    link("tcp in 192.0.2.x", "backbone", true, false, 30, 20),
    link("modem COM7 " + EVIL, "modem", true, null, 5, 6),
    link("tcp out 203.0.113.x:4242 " + EVIL, "backbone", false, true, 3, 4),
  ] }),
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

const nodeAt = (id, name, role, ago, extra = {}) => ({ id, name, role, mobile: false, postOffice: false, hearsRepeater: null, firstSeen: NOW - 9e4, lastSeen: NOW - ago, announces: 5, lastHops: 2, minHops: 1, via: "radio", snr: 4, batteryMv: 3900, extPower: null, ...extra });
const READ = {
  aarhus: () => ({ total: 3214, matched: 3214, items: [nodeAt("aaaa0001", "Harbour repeater", "Repeater", 30), nodeAt("5ha4ed00", "Shared node new name", "Client", 60, { id: "5ba4ed00" }), nodeAt("e1110000", EVIL, "<img src=x onerror=window.__pwned=2>", 120, { via: "backbone" })] }),
  odense: () => ({ total: 2, matched: 2, items: [nodeAt("5ba4ed00", "Shared node old name", "Client", 3000), nodeAt("0de5e001", "Odense phone", "Client", 90)] }),
  esbjerg: () => ({ total: 1, matched: 1, stale: true, problem: { code: "timeout", message: "no answer in time" }, ageS: 700, items: [nodeAt("e5b00001", "Esbjerg mast", "Anchor", 800)] }),
  evil: () => ({ total: 0, matched: 0, items: [] }),
};
const localNodes = [
  { addr: "77317731aaaabbbbccccddddeeeeffff", name: "PLANT77317", role: "Client", first_seen: NOW - 900, last_seen: NOW - 20, announces: 3, last_hops: 0, min_hops: 0, via: "serial COM9", via_backbone: false, snr: 7, km: 3, lat: 57.0, lon: 9.9, precision: 100 },
  { addr: "5ba4ed00aaaabbbbccccddddeeeeffff", name: "Shared heard here", role: "Client", first_seen: NOW - 9000, last_seen: NOW - 7000, announces: 3, last_hops: 3, min_hops: 3, via: "tcp", via_backbone: true },
];
const requests = [];
const graph = () => ({
  nodes: [
    { id: "local", name: "localhost", kind: "backbone", computers: 2 }, { id: "aarhus", name: "aarhus-bb", kind: "backbone", computers: 4 }, { id: "odense", name: "odense-bb", kind: "backbone", computers: 1 },
    { id: "evil", name: EVIL, kind: "backbone", computers: 0 }, { id: "peer:203.0.113.x", name: "203.0.113.x", kind: "peer" },
  ],
  edges: [
    { a: "aarhus", b: "odense", reports: [{ by: "aarhus", up: true, rxPackets: 1520, txPackets: 990, rxPerMin: 12, txPerMin: 7, name: "tcp out 198.51.100.x:4242" }] },
    { a: "aarhus", b: "peer:203.0.113.x", reports: [{ by: "aarhus", up: false, rxPackets: 3, txPackets: 4, rxPerMin: null, txPerMin: null, name: "tcp out 203.0.113.x:4242 " + EVIL }] },
    { a: "aarhus", b: "evil", reports: [{ by: "evil", up: true, rxPackets: 8, txPackets: 9, rxPerMin: 1, txPerMin: 1, name: "tcp in 192.0.2.x" }] },
  ],
});
let fakeTelemetry = true;
function answer(req, res, path) {
  const send = (o) => { res.writeHead(200, { "Content-Type": "application/json", "Cache-Control": "no-store" }); res.end(JSON.stringify(o)); return true; };
  if (path === "/api/connected/backbones") return send(list());
  if (path === "/api/connected/graph") return send(graph());
  if (path === "/api/connected/overview") return send({ now: NOW, from: NOW - 3600, to: NOW, step: 60, deliveryStep: 900, backbones: [] });
  if (path === "/api/connected/series") return send({ from: NOW - 3600, to: NOW, step: 60, backbones: [] });
  if (path === "/api/connected/retry") { requests.push({ retry: true }); return send({ ok: true }); }
  if (path === "/api/connected/read") {
    let body = ""; req.on("data", (c) => (body += c)); req.on("end", () => {
      const q = JSON.parse(body);
      if (q.table !== "nodes") return send({ ok: false, id: q.id, code: "not_reached", message: "not part of this test" });
      requests.push(q);
      const make = READ[q.id];
      if (!make) return send({ ok: false, id: q.id, code: "not_reached", message: "no answer in time" });
      const a = make(), find = q.args.q.toLowerCase();
      const items = a.items.filter((x) => !find || `${x.id} ${x.name} ${x.role}`.toLowerCase().includes(find));
      send({ ok: true, id: q.id, table: "nodes", fetched: NOW, ageS: a.ageS || 1, stale: !!a.stale, problem: a.problem || null, total: a.total, matched: find ? items.length : a.matched, truncated: false, items });
    });
    return true;
  }
  return false;
}
async function telemetry(res) {
  const t = await (await fetch(base + "/api/telemetry", { headers: { cookie: "maarse_session=" + cookie } })).json();
  t.nodes = [...localNodes]; res.writeHead(200, { "Content-Type": "application/json" }); res.end(JSON.stringify(t));
}
const page = () => {
  const html = readFileSync(join(root, "maarse-client", "server.html"), "utf8"), wd = readFileSync(join(root, "maarse-host", "src", "wardriving", "dashboard.js"), "utf8");
  return html.replace("</body>", `<script>\n${wd}</script>\n</body>`);
};

const server = http.createServer((req, res) => {
  const path = req.url.split("?")[0];
  if (fake && answer(req, res, path)) return;
  if (path === "/api/telemetry") return telemetry(res);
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

  const nodesText = () => text('.page[data-page="nodes"]');
  const connsText = () => text('.page[data-page="conns"]');
  const themed = async (t) => { await theme(t); await js(`dispatchEvent(new Event("resize")); true`); await sleep(300); };
  const shots4 = async (name) => { for (const [w, h] of [[1400, 900], [360, 780]]) for (const t of ["light", "dark"]) { await view(w, h); await themed(t); await full(`${name}-${w}-${t}`); if (w === 360) check(await noOverflow(), `${name}: nothing wider than 360 px (${t})`); } await view(1400, 900); await themed("light"); };
  const tooSmall = async (p) => js(`[...document.querySelectorAll('.page[data-page="${p}"] button, .page[data-page="${p}"] select, .page[data-page="${p}"] input[type=search]')].filter(e => e.offsetParent && e.getBoundingClientRect().height < 47.5).map(e => e.id || e.className || e.innerText)`);
  const seg = async (p, id) => { await click(`.page[data-page="${p}"] [data-seg="${id}"]`); await sleep(400); };
  const safe = async (what) => check(await js(`!window.__pwned && !document.querySelector("#ds-main img[src=x], dialog img[src=x]")`), what + ": a hostile name stays text");

  console.log("Only this server");
  fake = false;
  await view(1400, 900);
  await cdp("Page.navigate", { url: url + "/#nodes" }); await ready(); await sleep(2500);
  await seg("nodes", "list");
  check(/PLANT77317/.test(await nodesText()) && !(await vis("#nb-within-l")) && await vis("#node-hero") && await vis("#node-clean"), "nodes as before, no extra controls");
  await full("only-nodes-1400-light");
  await go("conns"); await sleep(1000);
  check(await vis("#conn-hero") && !(await text("#nb-conns")) && !(await text("#nb-all-now")), "links as before");
  await full("only-conns-1400-light");

  console.log("All backbones: nodes");
  fake = true; await reload(); await sleep(3000);
  await pick("all"); await go("nodes"); await seg("nodes", "list"); await sleep(1500);
  await until(`/Odense phone/.test(document.querySelector("#node-table").innerText)`, "the merged list");
  let tx = await nodesText();
  check(/5\s*\n?\s*different nodes in the list below/i.test(tx), "five different nodes: " + (tx.match(/(\S+)\s+different nodes/i) || [])[1]);
  check(/Shared node new name/.test(tx) && !/Shared node old name|Shared heard here/.test(tx) && /heard by localhost, aarhus-bb, odense-bb|heard by 127\.0\.0\.1, aarhus-bb, odense-bb/.test(tx), "one row per short address, name from who heard it last");
  check(/Not in the list:.*esbjerg-bb \(Not reached\).*skagen-bb \(Access withdrawn\)/s.test(tx) && /locked-bb \(no access\)/.test(tx), "the left-out ones are named");
  check(/aarhus-bb: the newest 3 of 3.?214/.test(tx), "a cut list is said");
  check(requests.every((r) => !["skagen", "ribe", "vejle", "roskilde", "locked", "esbjerg"].includes(r.id)), "no read of a backbone that must not be read");
  check(requests.some((r) => r.args && r.args.within === 86400 && r.args.limit === 500 && r.table === "nodes"), "last day is the default");
  await safe("merged list");
  check(await noOverflow(), "1400 px: nothing wider than the screen");
  await click("#node-clean > summary"); await sleep(400);
  check(await js(`document.querySelectorAll("#node-table input[data-pick]").length === 2 && document.querySelectorAll("#node-table [data-node]").length === 5`), "tick boxes only on nodes this server heard");
  await click("#sel-shown"); await sleep(300);
  check(await js(`picked.size === 2`), "select all shown takes only those");
  await click("#sel-remove"); await sleep(400);
  check(/Remove 2 nodes from this server\?/.test(await text("dialog[open]")), "the dialog says from this server");
  await shot("remove-dialog-1400"); await click("dialog[open] .ds-foot button"); await click("#sel-none"); await click("#node-clean > summary"); await sleep(300);
  await click('#node-table [data-node="0de5e001"]'); await sleep(400);
  check(!(await js(`!!document.getElementById("nd-forget")`)) && /Odense phone/.test(await text("#node-detail")) && /odense-bb/i.test(await text("#node-detail")), "no Remove on a node this server has not heard");
  await click('#node-table [data-node="5ba4ed00"]'); await sleep(400);
  check(await js(`!!document.getElementById("nd-forget") && document.querySelectorAll("#node-detail .ds-facts").length === 3`), "one block per backbone, Remove for the local one");
  await shots4("all-nodes");
  await click("#nd-close");
  await js(`const s = document.getElementById("node-search"); s.value = "0de5e001ffffffffffff"; s.dispatchEvent(new Event("input")); true`); await sleep(1500);
  check(requests.at(-1).args.q === "0de5e001" && /Odense phone/.test(await nodesText()), "a full address is cut to 8 digits");
  await js(`const s2 = document.getElementById("node-search"); s2.value = ""; s2.dispatchEvent(new Event("input")); const w = document.getElementById("nb-within"); w.value = "3600"; w.dispatchEvent(new Event("change")); true`); await sleep(1200);
  check(requests.at(-1).args.within === 3600 && !/heard by[^\n]*localhost[^\n]*\n?.*Shared heard here/.test(await nodesText()), "the time filter is asked");
  await seg("nodes", "map");
  check(/positions are not shared between backbones/.test(await nodesText()) && await vis("#map"), "All: this server's map with the note");
  await full("all-map-1400-light");

  console.log("All backbones: links");
  await go("conns"); await sleep(1500); await seg("conns", "now");
  tx = await connsText();
  check(/Other backbones/i.test(tx) && /aarhus-bb/i.test(tx) && /odense-bb/.test(tx) && /Not in the list:/.test(tx) && /Computer or phone/.test(tx) && /tcp in 192\.0\.2\.x/.test(tx) && /modem COM7/.test(tx), "one group per backbone");
  await safe("link groups");
  await shots4("all-conns");
  await seg("conns", "block");
  check(/Block list is not shared between backbones/.test(await connsText()), "block list: local only, said");
  await seg("conns", "now");

  console.log("One other backbone: nodes");
  await go("nodes"); await pick("aarhus"); await seg("nodes", "list"); await sleep(1500);
  tx = await nodesText();
  check(/aarhus-bb/i.test(tx) && /37/.test(tx) && /Harbour repeater/.test(tx) && !/PLANT77317|Shared heard here|COM9/.test(tx), "its nodes, nothing of this server");
  check(!(await vis("#node-clean")) && !(await js(`!!document.querySelector("#node-table input[data-pick]")`)) && !(await vis("#node-tiles")), "no tick boxes, no clean up");
  check(/the newest 3 of 3.?214/.test(tx), "newest of how many");
  await safe("its list");
  const sm = await tooSmall("nodes"); check(!sm.length, "48 px targets " + sm.join());
  await click('#node-table [data-node="aaaa0001"]'); await sleep(400);
  check(/Harbour repeater/.test(await text("#node-detail")) && /Radio/.test(await text("#node-detail")) && !(await js(`!!document.getElementById("nd-forget")`)), "detail without Remove");
  await shots4("one-nodes");
  await click('#node-table [data-node="e1110000"]'); await sleep(400); await safe("its detail");
  await click("#nd-live"); await sleep(600);
  check(await js(`page === "live" && document.getElementById("search").value === "e1110000"`), "Show in live traffic sets the search to 8 digits");
  await go("nodes"); await seg("nodes", "map");
  check(/Positions stay on aarhus-bb\./.test(await nodesText()) && !(await vis("#map")), "no map of another backbone");
  await full("one-map-1400-light");
  await click("[data-nb-list]"); await sleep(400);
  check(await vis("#node-table"), "the button shows the list");
  await pick("esbjerg"); await sleep(1500);
  tx = await nodesText();
  check(/Last list from 1[12] min ago/.test(tx) && /Esbjerg mast/.test(tx) && await js(`getComputedStyle(document.querySelector("#node-table .ds-val")).opacity < 1`), "not reached: the kept list grey, with its age");
  await shots4("one-nodes-notreached");
  const before = requests.filter((r) => r.retry).length;
  await click("[data-nb-retry]"); await sleep(2500);
  check(requests.filter((r) => r.retry).length === before + 1, "Try now asks the hub to retry");
  for (const [id, words] of [["skagen", /stopped letting this hub see it/], ["ribe", /allows no reading/], ["vejle", /Update it first/], ["roskilde", /Waiting for the first numbers/], ["locked", /do not show its nodes/]]) {
    const had = requests.length;
    await pick(id); await sleep(500);
    tx = await nodesText();
    check(words.test(tx) && !(await vis("#node-table")) && requests.length === had && !/PLANT77317|(^|\s)0(\s|$)/.test(await text("#nb-top")), id + ": " + words.source + ", no read, no zero");
    if (id === "skagen" || id === "locked") await full("one-nodes-" + id + "-1400-light");
  }

  console.log("One other backbone: links");
  await go("conns"); await pick("aarhus"); await sleep(1000); await seg("conns", "now");
  tx = await connsText();
  check(/odense-bb/.test(tx) && !/203\.0\.113/.test(tx) && /1.?520 in/.test(tx) && /Computer or phone/.test(tx) && /Radio modem/.test(tx) && /last [^\n]*ago/.test(tx) && !/not sent to this dashboard/.test(tx), "Now: the links that are up, also radio and computers, with the last packet");
  check(!(await js(`!!document.querySelector('.page[data-page=conns] [data-close], .page[data-page=conns] [data-block]') && [...document.querySelectorAll('.page[data-page=conns] [data-close], .page[data-page=conns] [data-block]')].some(e => e.offsetParent)`)) && !(await vis("#conn-hero")) && !(await vis("#link-table")) && !(await vis("#conn-table")), "no Close or Block, nothing of this server");
  await seg("conns", "links");
  check(/203\.0\.113\.x/.test(await connsText()) && /Server not in this dashboard/.test(await connsText()), "All links: also the one that is down");
  await safe("its links");
  const sc = await tooSmall("conns"); check(!sc.length, "48 px targets " + sc.join());
  await shots4("one-conns");
  await seg("conns", "block");
  check(/Block list on aarhus-bb is not shown here/.test(await connsText()) && !(await vis("#block-input")), "block list is not shown");
  await full("one-block-1400-light");
  await pick("skagen"); await seg("conns", "now");
  check(/stopped letting this hub see it/.test(await connsText()), "withdrawn: said");
  await pick("locked");
  check(/do not show its links/.test(await connsText()), "no right: said");

  console.log("Back, reload, ids");
  await pick("local"); await sleep(600);
  check(await vis("#conn-hero") && !(await text("#nb-conns")), "links are this server's again");
  await go("nodes"); await seg("nodes", "list");
  check(/PLANT77317/.test(await nodesText()) && !/Harbour repeater/.test(await nodesText()) && await vis("#node-hero") && !(await vis("#nb-within-l")), "nodes are this server's again");
  check(await js(`["node-hero","node-tiles","node-detail","node-seg","node-p-map","map","node-p-list","node-search","node-sort","node-clean","sel-count","sel-shown","sel-old","sel-none","sel-remove","node-table","conn-hero","conn-tiles","conn-seg","conn-p-now","conn-table","conn-p-links","link-table","c-linkmix","l-linkmix","conn-p-block","block-table","block-input","block-add","ban-table"].every(id => document.getElementById(id))`), "all old ids are there");
  await pick("aarhus"); await reload(); await sleep(3000);
  check(await js(`bbSel === "aarhus"`) && /Harbour repeater|Positions stay/.test(await nodesText()), "the choice survives a reload");

  console.log("Danish");
  await js(`localStorage.setItem("test:lang", "da"); true`); await reload(); await sleep(3000);
  await seg("nodes", "list"); await sleep(1500);
  await shots4("da-one-nodes");
  await pick("all"); await sleep(2000);
  await shots4("da-all-nodes");
  const eng = (p) => js(`(document.querySelector('.page[data-page="${p}"]').innerText.match(/\\b(heard|Waiting|reached|nodes in|Not in|loading|servers linked|computers|packets|Show|Remove|shared between)\\b/g) || []).join()`);
  let e1 = await eng("nodes"); check(!e1, "no English on All nodes " + e1);
  await go("conns"); await sleep(1500); await shots4("da-all-conns"); e1 = await eng("conns"); check(!e1, "no English on All links " + e1);
  await pick("aarhus"); await sleep(1200); await shots4("da-one-conns"); e1 = await eng("conns"); check(!e1, "no English on one links " + e1);
  check(!errors.length, "no page errors " + errors.slice(0, 2).join(" | "));
} finally {
  proc.kill();
  server.close();
}
console.log(failed ? "\nFAILED" : "\nAll checks passed");
process.exit(failed ? 1 : 0);
