// The link graph under the Overview of all backbones (design dashboard-4a 3.1, package P6) in a real browser (headless
// Edge/Chrome) against a real, locally started maarse-server. The page is read from maarse-client/server.html on disk; the
// answers of /api/connected/backbones, overview and graph are MADE UP by the proxy (1, 2, 4 and 12 backbones, every line
// state), except in the first part, which asks the real server.
//
//   maarse-server --set-admin-password testpass123 --data <dir>
//   maarse-server --data <dir> --http 127.0.0.1:8331 --listen 127.0.0.1:4431 --public-addr 127.0.0.1:4431
//   node tools/dashboard_linkgraph_test.mjs http://127.0.0.1:8331 testpass123 [screenshot folder]
import { spawn } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import http from "node:http";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const [base, password, shots] = process.argv.slice(2);
if (!base || !password) { console.error("Usage: node tools/dashboard_linkgraph_test.mjs <base url of a running maarse-server> <admin password> [screenshot folder]"); process.exit(2); }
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
const secretFile = join(tmpdir(), "maarse-dash-lg-totp-" + new URL(base).port + ".txt");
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
let scene = null, graphCalls = 0, silent = false;
const NAMES = ["aarhus-bb", "odense-bb", "kbh-bb", "esbjerg-bb", "skagen-bb", "ribe-bb", "vejle-bb", "roskilde-bb", "a-backbone-with-a-very-long-name", EVIL, "herning-bb"];
const view = (id, name, state) => ({ id, name, remoteName: name, host: "bb.example", port: 44300, state, ageS: state === "not_reached" ? 720 : 40, problem: null, version: "0.9.52", uptimeS: 90000, ceiling: { level: "read" }, now: { packetsPerMin: 41, linksUp: 3 }, counts: { nodesHeard: 120, nodesLastHour: 37 }, delivery: null, alarms: [], gateways: { total: 0, up: 0, list: [] }, maySee: { overview: true, network: true, traffic: true }, history: { bytes: 1 } });
function make(n, { states = {}, peers = 0, lines = [] } = {}) {
  const views = [view("local", "localhost", "ok"), ...NAMES.slice(0, n - 1).map((name, i) => view("b" + (i + 1), name, states["b" + (i + 1)] || "ok"))];
  const nodes = views.map((v, i) => ({ id: v.id, name: v.name, kind: "backbone", connected: true, local: i === 0, state: v.state, computers: i === 0 ? 3 : i === 1 ? 1 : 0 }));
  const edges = lines.map(([a, b, ab, ba, what = "up"]) => {
    const up = what !== "down" && what !== "dis";
    const reports = [{ by: a, up: what !== "down", rxPackets: 10, txPackets: 12 }, ...(b.startsWith("peer:") ? [] : [{ by: b, up, rxPackets: 1, txPackets: 1 }])];
    return { a, b, up, disagree: what === "dis", stale: what === "stale", aToB: ab, bToA: ba, reports };
  });
  for (let i = 0; i < peers; i++) {
    const id = `peer:203.0.${i}.x`; nodes.push({ id, name: `203.0.${i}.x`, kind: "peer", connected: false, state: null });
    edges.push({ a: views[i % Math.min(2, views.length)].id, b: id, up: true, disagree: false, stale: false, aToB: 40 - i, bToA: 1, reports: [{ by: "local", up: true, rxPackets: 1, txPackets: 1 }] });
  }
  return { views, graph: { nodes, edges } };
}
const FOUR = () => make(4, { states: { b2: "not_reached", b3: "slow" }, peers: 2, lines: [["local", "b1", 46.2, 41], ["local", "b3", 22, 19], ["b1", "b3", 12, 14, "dis"], ["local", "b2", 9, 8, "stale"], ["b1", "b2", null, null, "down"]] });
const ring = (n) => { const l = []; for (let i = 1; i < n; i++) l.push(["local", "b" + i, 100 - i * 7, i * 3]); for (let i = 1; i < n - 1; i += 2) l.push(["b" + i, "b" + (i + 1), 5, 6]); return l; };
const TWELVE = () => make(12, { states: { b4: "not_reached", b5: "revoked", b6: "paused" }, peers: 14, lines: ring(12) });
function answer(req, res, path) {
  if (!scene) return false;
  const send = (o, code = 200) => { res.writeHead(code, { "Content-Type": "application/json", "Cache-Control": "no-store" }); res.end(JSON.stringify(o)); return true; };
  if (path === "/api/connected/backbones") return send({ now: NOW, backbones: scene.views.slice(1), local: scene.views[0], historyMinutes: 1440, fineDays: 7, coarseDays: 90 });
  if (path === "/api/connected/overview") return send({ now: NOW, from: NOW - 3600, to: NOW, step: 60, deliveryStep: 900, backbones: [] });
  if (path === "/api/connected/graph") { graphCalls++; return silent ? send({}, 500) : send(scene.graph); }
  return false;
}

const page = () => {
  const html = readFileSync(join(root, "maarse-client", "server.html"), "utf8"), wd = readFileSync(join(root, "maarse-host", "src", "wardriving", "dashboard.js"), "utf8");
  return html.replace("</body>", `<script>\n${wd}</script>\n</body>`);
};

const server = http.createServer((req, res) => {
  const path = req.url.split("?")[0];
  if (answer(req, res, path)) return;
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

const port = 9551 + Math.floor(Math.random() * 40);
const tmp = mkdtempSync(join(tmpdir(), "maarse-dslg-"));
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


  // Names, rings and hollow circles must not lie on each other or outside the drawing.
  const overlaps = () => js(`(() => { const s = document.querySelector("#lg-svg svg"); if (!s) return ["no drawing"]; const W = +s.getAttribute("width"), H = +s.getAttribute("height"); const boxes = [...s.querySelectorAll(".lg-n")].map(g => [g.querySelector("title").textContent, [...g.querySelectorAll("text, .lg-ring, .lg-hollow")].map(e => e.getBBox())]); const labs = [...s.querySelectorAll(".lg-lab")].map(e => ["label " + e.textContent, [e.getBBox()]]); const all = boxes.concat(labs), bad = []; const hit = (a, b) => a.x < b.x + b.width - 1 && b.x < a.x + a.width - 1 && a.y < b.y + b.height - 3 && b.y < a.y + a.height - 3; for (let i = 0; i < all.length; i++) { for (const r of all[i][1]) if (r.x < -1 || r.x + r.width > W + 1 || r.y < -1 || r.y + r.height > H + 1) bad.push("outside: " + all[i][0]); for (let j = i + 1; j < all.length; j++) if (all[i][1].some(a => all[j][1].some(b => hit(a, b)))) bad.push(all[i][0] + " / " + all[j][0]); } return bad; })()`);
  const shotCard = async (name) => { if (!shots) return; await js(`document.getElementById("lg-card").scrollIntoView(); true`); await sleep(200); const r = await js(`(() => { const b = document.getElementById("lg-card").getBoundingClientRect(); return [b.x, b.y + scrollY, b.width, b.height]; })()`); const s = await cdp("Page.captureScreenshot", { format: "png", captureBeyondViewport: true, clip: { x: r[0], y: r[1], width: r[2], height: r[3], scale: 1 } }); writeFileSync(join(shots, name + ".png"), Buffer.from(s.result.data, "base64")); };
  const load = async (sc, w = 1400) => { scene = sc; await view(w, w < 600 ? 780 : 900); await js(`location.hash = "#overview"; true`); await reload(); await sleep(3000); await js(`pickBackbone("all"); true`); await until(`document.querySelector("#lg-svg svg") && document.querySelectorAll("#lg-table tbody tr").length`, "the link graph"); await sleep(600); };

  console.log("The real server, alone");
  await view(1400, 900);
  await cdp("Page.navigate", { url: url + "/#overview" }); await ready();
  check(await js(`!document.getElementById("ov-linkgraph")`), "only this server: no link graph");
  const realGraph = await api("/api/connected/graph");
  check(Array.isArray(realGraph.nodes) && realGraph.nodes.some((n) => n.local && n.kind === "backbone") && Array.isArray(realGraph.edges), "the real route answers in the shape the page reads: " + JSON.stringify(realGraph.nodes.map((n) => Object.keys(n).join())));

  for (const [n, sc] of [[1, make(1)], [2, make(2, { lines: [["local", "b1", 46, 41]] })], [4, FOUR()], [12, TWELVE()]]) {
    console.log(n + " backbones");
    for (const w of [1400, 700, 360]) {
      await load(sc, w);
      check(await js(`document.querySelectorAll("#lg-svg .lg-n[data-lg]").length`) === n, `${w} px: ${n} circles`);
      const o = await overlaps(); check(!o.length, `${w} px: nothing overlaps or leaves the drawing ${o.slice(0, 6).join("; ")}`);
      check(await noOverflow(), `${w} px: nothing wider than the screen`);
      check(await js(`document.getElementById("lg-fold").open`) === (w < 620), `${w} px: the table is ${w < 620 ? "open" : "folded"} by default`);
      if (w !== 700) { await shotCard(`n${n}-${w}-light`); if (n === 4 || n === 12) { await theme("dark"); await sleep(300); await shotCard(`n${n}-${w}-dark`); await theme("light"); } }
    }
  }

  console.log("Lines, table and keyboard");
  await load(FOUR());
  for (const [c, m] of [["up", "solid"], ["dis", "the sides disagree"], ["stale", "last known values"], ["down", "both down"]]) check(await js(`!!document.querySelector("#lg-svg line.lg-e.${c}")`), "a line for: " + m);
  check(/46 ⇄ 41 \/min|41 ⇄ 46 \/min/.test(await js(`document.querySelector("#lg-svg").textContent`)), "a line label with both numbers");
  const widths = await js(`[...document.querySelectorAll("#lg-svg line")].map(l => +l.getAttribute("stroke-width"))`);
  check(Math.min(...widths) >= 2 && Math.max(...widths) <= 8, "widths 2 to 8 px " + widths.join());
  check(await js(`document.querySelector('#lg-svg [data-lg="b2"] .lg-ring').classList.contains("late") && !document.querySelector('#lg-svg [data-lg="b1"] .lg-ring').classList.contains("late")`), "dashed ring when not reached");
  check(await js(`document.querySelector('#lg-svg [data-lg="b1"] .lg-ring').getAttribute("stroke") === BBX.color("b1")`), "the ring has the backbone's colour");
  await js(`document.querySelector("#lg-fold > summary").click(); true`); await sleep(300);
  const t = await text("#lg-table");
  check(/disagree/.test(t) && /says up/.test(t) && /says down/.test(t) && /3 other computers connected/.test(t) && /1 other computer connected/.test(t) && /–/.test(t), "the table says who says what, the computers, and a dash for an unknown rate");
  check(!/\b0\b/.test(await js(`[...document.querySelectorAll("#lg-table td.num")].map(c => c.textContent).join(" ")`)), "no zero for an unknown rate");
  await shotCard("table-1400-light");
  await theme("dark"); await sleep(200); await shotCard("table-1400-dark"); await theme("light");
  const low = await js(`[...document.querySelectorAll("#lg-table button, #lg-fold > summary")].filter(e => e.getBoundingClientRect().height < 47.5).length`);
  check(low === 0, "targets in the table are 48 px high");
  await js(`document.querySelector("#lg-fold > summary").focus(); true`);
  const tab = async () => { for (const type of ["keyDown", "keyUp"]) await cdp("Input.dispatchKeyEvent", { type, key: "Tab", code: "Tab", windowsVirtualKeyCode: 9 }); };
  await tab();
  check(await js(`document.activeElement.closest("#lg-table") && !!document.activeElement.dataset.lg`), "Tab reaches the table");
  const held = await js(`document.activeElement.dataset.lg`);
  await js(`document.dispatchEvent(new CustomEvent("ds-backbones-data")); true`); await sleep(400);
  check(await js(`document.activeElement.dataset.lg`) === held && await js(`document.getElementById("lg-fold").open`), "a new load keeps focus and the open table");
  silent = true; const before = graphCalls; await sleep(5200); await js(`document.dispatchEvent(new CustomEvent("ds-backbones-data")); true`); await sleep(800);
  check(graphCalls > before && await js(`document.querySelectorAll("#lg-svg .lg-n").length`) === 6, "a server that stops answering keeps the last drawing");
  silent = false;
  for (const type of ["keyDown", "keyUp"]) await cdp("Input.dispatchKeyEvent", { type, key: "Enter", code: "Enter", windowsVirtualKeyCode: 13, text: type === "keyDown" ? "\r" : undefined });
  await sleep(600);
  check(await js(`bbSel`) === held, "Enter on a name picks that backbone");
  await js(`pickBackbone("all"); true`); await sleep(900);
  await js(`document.querySelector('#lg-svg [data-lg="b1"] circle').dispatchEvent(new MouseEvent("click", { bubbles: true })); true`); await sleep(600);
  check(await js(`bbSel`) === "b1", "a tap on a circle picks it");

  console.log("Many servers, hostile name");
  await load(TWELVE());
  check(await js(`document.querySelectorAll("#lg-svg .lg-hollow").length`) === 12 && /\+ 2 more servers/.test(await js(`document.getElementById("lg-table").textContent`)), "12 hollow circles, the rest as + 2 more");
  check(await js(`!window.__pwned && !document.querySelector("#ov-linkgraph img")`) && (await js(`document.getElementById("lg-table").textContent`)).includes("<img"), "a hostile name shows as text");
  const n0 = graphCalls; await js(`location.hash = "#log"; true`); await sleep(6000);
  check(graphCalls === n0, "not asked for while another page is open");

  console.log("Danish");
  await js(`localStorage.setItem("test:lang", "da"); true`);
  for (const w of [1400, 360]) {
    await load(FOUR(), w);
    if (w > 600) { await js(`document.querySelector("#lg-fold > summary").click(); true`); await sleep(300); }
    const d = await text("#lg-card");
    check(/Sådan taler dine backbones sammen/i.test(d) && /uenige/.test(d) && /ikke i dette dashboard/i.test(await js(`document.getElementById("lg-svg").textContent`)), w + " px: Danish");
    const en = d.match(/\b(Link is|says|disagree|other computers?|connected|Last known|Show as|servers|From|State)\b/g);
    check(!en, w + " px: no English left " + en);
    const o = await overlaps(); check(!o.length, w + " px Danish: nothing overlaps " + o.slice(0, 4).join("; "));
    check(await noOverflow(), w + " px Danish: nothing wider than the screen");
    await shotCard(`da-${w}-light`); await theme("dark"); await sleep(300); await shotCard(`da-${w}-dark`); await theme("light");
  }
  check(!errors.length, "no page errors " + errors.slice(0, 2).join(" | "));
} finally {
  proc.kill();
  server.close();
}
console.log(failed ? "\nFAILED" : "\nAll checks passed");
process.exit(failed ? 1 : 0);
