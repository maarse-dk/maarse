// The multi-backbone pages of the server dashboard against REAL servers only (no made-up answers): three local
// maarse-server processes (a hub and two backbones, "aarhus-bb" and "odense-bb"), paired with real pairing codes over
// TLS, with real traffic between three maarse-host processes (one on each server) without any radio.
//
//   node tools/dashboard_multi_test.mjs <maarse-server exe> <maarse-host exe> [screenshot folder]
//
// What it does: the pairing guide with its text about node names; Overview (all and one backbone), link graph, Live,
// Journeys, Delivery, Nodes and Links at 1400 and 360 px, light, dark and Danish; a backbone stopped ("not reached")
// and started again (gap in the graphs); revoked; ceiling none (paused); a person with limited rights; and a scan of
// the hub's data folder for the node names. Takes about 22 minutes (minute rows need real time, and "not reached" is 10 minutes).
// Runs on its own ports in a fresh temp folder, removed at the end; only the processes started here are stopped.
// Requires Node 22+ (WebSocket).
import { spawn, spawnSync } from "node:child_process";
import { createHmac } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const [serverExe, hostExe, shots] = process.argv.slice(2);
if (!serverExe || !hostExe) { console.error("Usage: node tools/dashboard_multi_test.mjs <maarse-server exe> <maarse-host exe> [screenshot folder]"); process.exit(2); }
const browser = [process.env.BROWSER, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome", "/usr/bin/microsoft-edge"].filter(Boolean).find((b) => existsSync(b));
if (!browser) { console.log("SKIPPED: no Edge/Chrome/Chromium found (set BROWSER=<path>)"); process.exit(0); }
if (shots) mkdirSync(shots, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let failed = false;
const ok = (m) => console.log("  OK  " + m);
const bad = (m) => { failed = true; console.log("  FAIL " + m); };
const check = (c, m) => (c ? ok(m) : bad(m));
const PASSWORD = "testpass123";

// ---------- processes ----------
const tmp = mkdtempSync(join(tmpdir(), "maarse-dsmulti-"));
const base = 9100 + Math.floor(Math.random() * 30) * 20;
const S = {
  hub: { http: base, listen: base + 1 },
  b: { http: base + 2, listen: base + 3, feed: base + 4, name: "aarhus-bb" },
  c: { http: base + 5, listen: base + 6, feed: base + 7, name: "odense-bb" },
};
for (const s of Object.values(S)) { s.url = `http://127.0.0.1:${s.http}`; s.addr = `127.0.0.1:${s.listen}`; }
const HOSTS = { anna: { http: base + 10, on: "b", name: "Annas phone zq" }, bo: { http: base + 11, on: "c", name: "<img src=x onerror=window.pwned=1>" }, carl: { http: base + 12, on: "hub", name: "Carls cabin zq" } };
const procs = new Map();
const launch = (key, exe, args) => procs.set(key, spawn(exe, args, { stdio: "ignore", env: { ...process.env, MAARSE_DEPOSIT_AFTER_S: "3" } }));
const stop = (key) => { const p = procs.get(key); if (p) { p.kill(); procs.delete(key); } };
function startServer(key) {
  const s = S[key], others = Object.entries(S).filter(([k]) => k !== key).flatMap(([, o]) => ["--dht-allow-private", o.addr]);
  launch(key, serverExe, ["--data", join(tmp, key), "--no-observe", "--http", `127.0.0.1:${s.http}`, "--listen", s.addr, "--public-addr", s.addr, ...others,
    ...(s.feed ? ["--hub-feed", `127.0.0.1:${s.feed}`, "--peer", S.hub.addr] : ["--hub-feed", "off"])]);
}
const startHost = (key) => launch(key, hostExe, ["--no-browser", "--no-observe", "--data", join(tmp, key), "--http", `127.0.0.1:${HOSTS[key].http}`, "--listen", "off", "--peer", S[HOSTS[key].on].addr]);
async function waitHttp(port) { for (let i = 0; i < 150; i++) { try { await fetch(`http://127.0.0.1:${port}/`); return; } catch { await sleep(200); } } throw new Error("nothing answers on " + port); }

class Client {
  constructor(port) { this.port = port; this.events = []; this.buf = Buffer.alloc(0); }
  async open() {
    this.ws = new WebSocket(`ws://127.0.0.1:${this.port}/ws`); this.ws.binaryType = "arraybuffer";
    await new Promise((r, j) => { this.ws.onopen = r; this.ws.onerror = () => j(new Error("websocket")); });
    this.ws.onmessage = (e) => { this.buf = Buffer.concat([this.buf, Buffer.from(e.data)]); while (this.buf.length >= 2) { const n = this.buf.readUInt16LE(0); if (this.buf.length < 2 + n) break; this.events.push(this.buf.subarray(2, 2 + n)); this.buf = this.buf.subarray(2 + n); } };
  }
  async wait(pred, ms, what) { for (let t = 0; t < ms; t += 200) { const f = this.events.find(pred); if (f) return f; await sleep(200); } throw new Error("waited in vain: " + what); }
  async info() { return Buffer.from((await this.wait((f) => f[0] === 0x81, 15000, "info")).subarray(1, 17)); }
  frame(body) { const h = Buffer.alloc(2); h.writeUInt16LE(body.length); this.ws.send(Buffer.concat([h, body])); }
  setName(name) { this.frame(Buffer.concat([Buffer.from([0x24]), Buffer.from(name)])); }
  send(dest, words) { this.frame(Buffer.concat([Buffer.from([2, 7, 0]), dest, Buffer.from(words)])); }
  close() { try { this.ws.close(); } catch {} }
}

// ---------- accounts ----------
function base32(text) { const a = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"; let bits = ""; for (const c of text.replace(/[\s=]/g, "").toUpperCase()) bits += a.indexOf(c).toString(2).padStart(5, "0"); const out = []; for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); }
function totp(secret, offset = 0) { const b = Buffer.alloc(8); b.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000) + offset)); const h = createHmac("sha1", base32(secret)).update(b).digest(); const o = h[19] & 15; return String((h.readUInt32BE(o) & 0x7fffffff) % 1000000).padStart(6, "0"); }
const caller = (url, cookie) => async (method, path, body) => { const r = await fetch(url + path, { method, redirect: "manual", headers: { "Content-Type": "application/json", ...(cookie ? { Cookie: "maarse_session=" + cookie } : {}) }, body: body === undefined ? undefined : JSON.stringify(body) }); let json = null; try { json = await r.json(); } catch {} return { status: r.status, json, cookie: (r.headers.get("set-cookie") || "").match(/maarse_session=([^;]+)/)?.[1] }; };
async function owner(url) {
  const login = await caller(url)("POST", "/api/auth/login", { login: "owner", password: PASSWORD });
  if (login.status !== 200) throw new Error("login failed: " + JSON.stringify(login.json));
  let cookie = login.cookie;
  const begin = await caller(url, cookie)("POST", "/api/account/2fa/begin", { password: PASSWORD });
  const secret = begin.json.secret;
  let confirm = await caller(url, cookie)("POST", "/api/account/2fa/confirm", { code: totp(secret) });
  if (confirm.status !== 200) { await sleep(31000); confirm = await caller(url, cookie)("POST", "/api/account/2fa/confirm", { code: totp(secret) }); }
  if (confirm.status !== 200) throw new Error("2fa confirm: " + JSON.stringify(confirm.json));
  if (confirm.cookie) cookie = confirm.cookie;
  const who = { url, secret, cookie, call: (m, p, b) => caller(url, cookie)(m, p, b) };
  who.reauth = async () => { for (let round = 0; round < 3; round++) { for (const off of [0, 1]) { const r = await who.call("POST", "/api/account/reauth", { code: totp(secret, off) }); if (r.status === 200) return; } await sleep(31000); } throw new Error("reauth failed"); };
  return who;
}
/** A call that may ask for a fresh code first. */
async function sure(who, method, path, body) { let r = await who.call(method, path, body); if (r.status === 403 && r.json?.code === "step_up_required") { await who.reauth(); r = await who.call(method, path, body); } return r; }

// ---------- the browser ----------
const bport = 9561 + Math.floor(Math.random() * 30);
const btmp = mkdtempSync(join(tmpdir(), "maarse-dsmulti-b-"));
const bproc = spawn(browser, ["--headless=new", "--disable-gpu", "--no-first-run", `--remote-debugging-port=${bport}`, "--user-data-dir=" + btmp, "about:blank"], { stdio: "ignore" });
let ws, id = 0; const pending = new Map(); const errors = [];
const clients = [];

try {
  for (const k of Object.keys(S)) { spawnSync(serverExe, ["--set-admin-password", PASSWORD, "--data", join(tmp, k)], { stdio: "ignore" }); startServer(k); }
  for (const s of Object.values(S)) await waitHttp(s.http);
  for (const k of Object.keys(HOSTS)) { startHost(k); await waitHttp(HOSTS[k].http); }
  const C = {}, addr = {};
  for (const k of Object.keys(HOSTS)) { C[k] = new Client(HOSTS[k].http); await C[k].open(); clients.push(C[k]); addr[k] = await C[k].info(); C[k].setName(HOSTS[k].name); }
  await sleep(5000);
  let n = 0;
  const talk = () => { n++; C.anna.send(addr.bo, "secretword one " + n); C.bo.send(addr.anna, "secretword two " + n); C.carl.send(addr.anna, "secretword three " + n); C.anna.send(addr.carl, "secretword four " + n); };
  talk();
  const chatter = setInterval(() => { try { talk(); } catch {} }, 9000);
  clients.push({ close: () => clearInterval(chatter) });

  console.log("Accounts");
  const O = { hub: await owner(S.hub.url), b: await owner(S.b.url), c: await owner(S.c.url) };
  ok("two-step login set up on all three servers");

  // ---------- browser set-up ----------
  for (let i = 0; i < 50; i++) { try { await fetch(`http://127.0.0.1:${bport}/json/version`); break; } catch { await sleep(200); } }
  const made = await (await fetch(`http://127.0.0.1:${bport}/json/new?about:blank`, { method: "PUT" })).json();
  ws = new WebSocket(made.webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); }
    else if (m.method === "Runtime.exceptionThrown") errors.push(m.params.exceptionDetails?.exception?.description || m.params.exceptionDetails?.text);
  };
  const cdp = (method, params = {}) => new Promise((r) => { const k = ++id; pending.set(k, r); ws.send(JSON.stringify({ id: k, method, params })); });
  const js = async (expression) => { const r = await cdp("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true }); if (r.result.exceptionDetails) throw new Error(expression.slice(0, 80) + " -> " + JSON.stringify(r.result.exceptionDetails).slice(0, 300)); return r.result.result.value; };
  const until = async (expression, what, ms = 20000) => { for (let t = 0; t < ms; t += 200) { if (await js(expression)) return true; await sleep(200); } bad("timeout waiting for " + what + (errors.length ? " (page error: " + String(errors.at(-1)).slice(0, 200) + ")" : "")); return false; };
  const view = (w) => cdp("Emulation.setDeviceMetricsOverride", { width: w, height: w < 600 ? 800 : 900, deviceScaleFactor: 1, mobile: w < 600 });
  const theme = (t) => js(`document.documentElement.dataset.theme = ${JSON.stringify(t)}; dispatchEvent(new Event("resize")); true`);
  const shot = async (name) => { if (!shots) return; const h = await js(`Math.max(document.documentElement.scrollHeight, innerHeight)`), w = await js("innerWidth");
    const r = await cdp("Page.captureScreenshot", { format: "png", captureBeyondViewport: true, clip: { x: 0, y: 0, width: w, height: Math.min(h, 3600), scale: 1 } }); writeFileSync(join(shots, name + ".png"), Buffer.from(r.result.data, "base64")); };
  const text = () => js(`document.querySelector(".page.on").innerText`);
  const click = (sel) => js(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); if (!e) return false; e.click(); return true; })()`);
  let langScript = null;
  const open = async (who, hash, lang = "en") => {
    if (langScript) await cdp("Page.removeScriptToEvaluateOnNewDocument", { identifier: langScript });
    langScript = (await cdp("Page.addScriptToEvaluateOnNewDocument", { source: `try { localStorage.setItem('maarse:lang','${lang}'); localStorage.removeItem('maarse.ds.adv'); } catch {} true` })).result.identifier;
    await cdp("Network.clearBrowserCookies");
    await cdp("Network.setCookie", { name: "maarse_session", value: who.cookie, url: who.url });
    await cdp("Page.navigate", { url: "about:blank" });
    await cdp("Page.navigate", { url: who.url + "/#" + hash });
    await until(`typeof BBX !== "undefined" && typeof show === "function" && typeof pickBackbone === "function"`, "the page script");
  };
  const go = async (bb, page, wait = 2500) => { await js(`pickBackbone(${JSON.stringify(bb)}); show(${JSON.stringify(page)}); scrollTo(0, 0); true`); await sleep(wait); };
  const noOverflow = async (what) => check(await js(`document.documentElement.scrollWidth <= innerWidth + 1`), "no sideways scroll: " + what);
  await cdp("Network.enable"); await cdp("Page.enable"); await cdp("Runtime.enable");
  await cdp("Emulation.setEmulatedMedia", { features: [{ name: "prefers-reduced-motion", value: "reduce" }] });

  // ---------- the pairing guide on a backbone ----------
  console.log("The pairing guide says what a hub sees");
  await O.b.reauth();
  for (const [lang, words, later] of [["en", /names and short addresses of the nodes/, /names and short addresses while a page is open/], ["da", /navne og korte adresser på noderne/, /nodenavne og korte adresser, mens en side er åben/]]) {
    await view(360); await open(O.b, "backbones", lang);
    await until(`!!document.getElementById("bb-allow")`, "the button");
    await click("#bb-allow"); await sleep(500);
    const t1 = await js(`document.querySelector("#bb-allow-guide").innerText`);
    check(words.test(t1), `${lang}: step 1 says the hub sees node names and short addresses`);
    await shot(`guide-1-360-${lang}`);
    await click("#bb-a-next"); await sleep(300);
    await js(`document.getElementById("bb-a-host").value = "127.0.0.1"; true`);
    await click("#bb-a-next");
    await until(`!!document.getElementById("bb-a-code")`, "the code");
    check(later.test(await js(`document.querySelector("#bb-allow-guide").innerText`)), `${lang}: the code step says it too`);
    await shot(`guide-3-360-${lang}`);
    await js(`document.getElementById("bb-allow-guide").close(); true`);
    await O.b.call("POST", "/api/backbones/pairing/cancel", {});
  }

  console.log("Pairing");
  const ids = {};
  for (const k of ["b", "c"]) {
    await O[k].reauth();
    const p = await sure(O[k], "POST", "/api/backbones/pairing", { name: S[k].name, host: "127.0.0.1" });
    if (p.status !== 200) throw new Error("pairing code: " + JSON.stringify(p.json));
    const r = await sure(O.hub, "POST", "/api/connected/connect", { code: p.json.code, name: S[k].name });
    check(r.status === 200, `the hub connected ${S[k].name} with a real code over TLS` + (r.status === 200 ? "" : ": " + JSON.stringify(r.json)));
  }
  const list = async () => (await O.hub.call("GET", "/api/connected/backbones")).json;
  for (const b of (await list()).backbones) ids[b.name === S.b.name ? "b" : "c"] = b.id;

  console.log("Collecting about 4 minutes of traffic");
  await sleep(240000);
  let L = await list();
  check(L.backbones.every((b) => b.state === "ok"), "both backbones are ok: " + L.backbones.map((b) => b.state).join(","));
  check(L.backbones.every((b) => b.counts.nodesLastHour > 0 && b.now && b.now.packetsPerMin > 0), "numbers from both: " + JSON.stringify(L.backbones.map((b) => [b.counts.nodesLastHour, b.now.packetsPerMin, b.now.linksUp])));
  const graph = (await O.hub.call("GET", "/api/connected/graph")).json;
  console.log("    graph " + JSON.stringify(graph).slice(0, 900));
  const pair = (x, y) => graph.edges.some((e) => [e.a ?? e.from, e.b ?? e.to].sort().join() === [x, y].sort().join());
  check(pair("local", ids.b) && pair("local", ids.c), "the link graph joins this server with both backbones");
  const reads = {};
  for (const t of ["nodes", "journeys", "events"]) { const r = await O.hub.call("POST", "/api/connected/read", { id: ids.b, table: t, args: {} }); reads[t] = r.json; check(r.status === 200 && r.json.ok && r.json.items.length > 0, `read ${t} over TLS from the running backbone: ${r.json?.items?.length} items ${r.json?.ok ? "" : JSON.stringify(r.json)}`); }
  const readText = JSON.stringify(reads);
  check(!readText.includes("secretword") && !readText.includes("127.0.0.") && !Object.values(addr).some((a) => readText.includes(a.toString("hex"))), "the real reads hold no message text, no IP address and no full node address");

  // ---------- every multi-backbone page ----------
  const PAGES = ["overview", "live", "journeys", "delivery", "nodes", "conns"];
  const tour = async (who, tag, lang, width, mode, picks, pages = PAGES) => {
    await view(width); await open(who, "overview", lang); await theme(mode); await sleep(3000);
    const out = {};
    for (const [pickName, pick] of picks) for (const p of pages) {
      await go(pick, p, p === "overview" ? 4000 : 4500);
      // The node list is the second choice on the Nodes page (the map is first).
      if (p === "nodes") { await js(`[...document.querySelectorAll(".page.on button, .page.on [role=tab]")].find(b => b.offsetParent && /^(Every node heard|Hver node hørt)/.test(b.textContent.trim()))?.click(); true`); await sleep(1500); }
      await theme(mode);
      out[`${pickName}-${p}`] = await text();
      await noOverflow(`${tag} ${pickName} ${p}`);
      await shot(`${tag}-${pickName}-${p}-${width}-${mode}-${lang}`);
    }
    return out;
  };
  const picks = [["all", "all"], ["aarhus", ids.b]];
  console.log("Pages, 1400 px light");
  const t1 = await tour(O.hub, "live3", "en", 1400, "light", picks);
  for (const [k, v] of Object.entries(t1)) check(v.length > 60 && !/undefined|NaN|\[object/.test(v), `${k} has content and no broken value`);
  check(t1["all-nodes"].includes("Annas phone zq") && t1["all-nodes"].includes("Carls cabin zq"), "the merged node list has names from the backbones");
  check(t1["aarhus-nodes"].includes("Annas phone zq"), "the node list of one backbone has its names");
  check(await js(`window.pwned === undefined`), "a node name with markup from another backbone is only text");
  console.log("Node detail and link graph table");
  await go("all", "nodes", 4000);
  await js(`[...document.querySelectorAll(".page.on button, .page.on [role=tab]")].find(b => b.textContent.trim() === "Every node heard")?.click(); true`); await sleep(1500);
  await js(`[...document.querySelectorAll(".page.on .ds-nw-open")].find(r => r.textContent.includes("Annas phone zq"))?.click(); true`); await sleep(1000);
  check(await js(`[...document.querySelectorAll(".page.on [id*=node-detail]")].some(e => e.offsetParent && e.textContent.includes("Annas phone zq") && e.textContent.includes("aarhus-bb"))`), "the node detail has a block per backbone");
  await shot("live3-node-detail-1400-light-en");
  await go("all", "overview", 4000);
  await js(`document.querySelectorAll("#ov-linkgraph details").forEach(d => d.open = true); true`);
  check(await js(`document.querySelectorAll("#ov-linkgraph svg circle").length >= 3`), "the link graph draws the three servers");
  const crossing = () => js(`(() => { const c = [...document.querySelectorAll("#ov-linkgraph .lg-ring")].map(e => [+e.getAttribute("cx"), +e.getAttribute("cy")]); return [...document.querySelectorAll("#ov-linkgraph line.lg-e[data-a]")].filter(l => { const [x1, y1, x2, y2] = ["x1", "y1", "x2", "y2"].map(k => +l.getAttribute(k)); return c.some(([x, y]) => { if (Math.hypot(x - x1, y - y1) < 2 || Math.hypot(x - x2, y - y2) < 2) return false; const dx = x2 - x1, dy = y2 - y1, t = Math.max(0, Math.min(1, ((x - x1) * dx + (y - y1) * dy) / (dx * dx + dy * dy))); return Math.hypot(x1 + t * dx - x, y1 + t * dy - y) < 22; }); }).length; })()`);
  check(await crossing() === 0, "no line runs through a circle it does not end at");
  await shot("live3-linkgraph-1400-light-en");
  await go("all", "journeys", 6000);
  await click("#jr-table .ds-row"); await sleep(1000);
  check(await js(`!document.getElementById("jr-detail").hidden && document.getElementById("jr-detail").getBoundingClientRect().top < innerHeight`), "a selected journey brings its detail into view");
  if (shots) writeFileSync(join(shots, "live3-journey-detail-1400-light-en.png"), Buffer.from((await cdp("Page.captureScreenshot", { format: "png" })).result.data, "base64"));
  console.log("Pages, 360 px dark, Danish");
  await tour(O.hub, "live3", "da", 360, "dark", picks);
  console.log("Pages, 360 px light and 1400 px dark");
  await tour(O.hub, "live3", "en", 360, "light", picks, ["overview", "live", "nodes", "conns"]);
  await tour(O.hub, "live3", "da", 1400, "dark", [["all", "all"]], ["overview", "journeys", "delivery"]);

  // ---------- states ----------
  console.log("A backbone is stopped");
  const stoppedAt = Math.floor(Date.now() / 1000);
  stop("c");
  // The hub calls it late after 2 minutes and not reached after 10.
  const stateC = async () => (await list()).backbones.find((b) => b.id === ids.c).state;
  await sleep(150000);
  check(await stateC() === "slow", "after 150 s odense-bb is late");
  await tour(O.hub, "late", "en", 1400, "light", [["all", "all"], ["odense", ids.c]], ["overview", "nodes", "journeys"]);
  for (let i = 0; i < 100 && await stateC() !== "not_reached"; i++) await sleep(5000);
  check(await stateC() === "not_reached", "odense-bb is 'not reached' after 10 minutes");
  const t2 = await tour(O.hub, "down", "en", 1400, "light", [["all", "all"], ["odense", ids.c]]);
  check(/Not reached/.test(t2["all-overview"]) && /Not reached/.test(t2["odense-overview"]), "the overview says not reached");
  await tour(O.hub, "down", "da", 360, "dark", [["all", "all"], ["odense", ids.c]], ["overview", "nodes", "live", "conns"]);
  console.log("It comes back");
  startServer("c"); await waitHttp(S.c.http);
  for (let i = 0; i < 40; i++) { await O.hub.call("POST", "/api/connected/retry", { id: ids.c }); await sleep(5000); L = await list(); if (L.backbones.find((b) => b.id === ids.c).state === "ok") break; }
  check(L.backbones.find((b) => b.id === ids.c).state === "ok", "odense-bb is ok again after a restart");
  await sleep(150000);
  const ov = (await O.hub.call("GET", "/api/connected/overview?minutes=60")).json;
  const pts = ov.backbones.find((b) => b.id === ids.c).points;
  const jump = pts.slice(1).map((p, i) => p[0] - pts[i][0]);
  console.log("    delivery of odense-bb [t, percent, seen]: " + JSON.stringify(ov.backbones.find((b) => b.id === ids.c).delivery));
  check(Math.max(...jump) >= 180 && pts.at(-1)[0] > stoppedAt, "its history has a gap and goes on after it: longest step " + Math.max(...jump) + " s");
  await view(1400); await open(O.hub, "overview"); await sleep(2000); await js(`document.querySelector('#ds-range [data-range="60"]')?.click(); true`); await go("all", "overview", 4000); await shot("back-all-overview-1400-light-en");

  console.log("Revoked and paused");
  const hubRec = async (k) => (await O[k].call("GET", "/api/backbones/hubs")).json.hubs.find((h) => h.state === "active");
  await O.c.reauth();   // the session is still good after the restart, or a new code is asked for
  const rv = await sure(O.c, "POST", "/api/backbones/hubs/revoke", { id: (await hubRec("c")).id });
  check(rv.status === 200, "odense-bb revoked the hub");
  const lc = await sure(O.b, "POST", "/api/backbones/hubs/ceiling", { id: (await hubRec("b")).id, level: "none", duration: "" });
  check(lc.status === 200, "aarhus-bb set the ceiling to none" + (lc.status === 200 ? "" : ": " + JSON.stringify(lc.json)));
  for (let i = 0; i < 30; i++) { for (const k of ["b", "c"]) await O.hub.call("POST", "/api/connected/retry", { id: ids[k] }); await sleep(4000); L = await list(); if (L.backbones.map((b) => b.state).sort().join() === "paused,revoked") break; }
  check(L.backbones.find((b) => b.id === ids.b).state === "paused" && L.backbones.find((b) => b.id === ids.c).state === "revoked", "states: " + L.backbones.map((b) => b.name + " " + b.state).join(", "));
  for (const k of ["b", "c"]) { const r = (await O.hub.call("POST", "/api/connected/read", { id: ids[k], table: "nodes", args: {} })).json; check(r.ok === false && !r.items?.length, `no node names from ${S[k].name} any more (${r.code})`); }
  const t3 = await tour(O.hub, "stopped", "en", 1400, "light", [["all", "all"], ["aarhus", ids.b], ["odense", ids.c]]);
  check(!t3["aarhus-nodes"].includes("Annas phone zq") && !t3["odense-nodes"].includes("img src"), "no kept names are shown after revoke and ceiling none");
  await tour(O.hub, "stopped", "da", 360, "dark", [["all", "all"], ["aarhus", ids.b]], ["overview", "nodes", "live"]);

  // ---------- limited rights ----------
  console.log("A person with limited rights");
  await O.b.reauth();
  await sure(O.b, "POST", "/api/backbones/hubs/ceiling", { id: (await hubRec("b")).id, level: "read", duration: "" });
  for (let i = 0; i < 30; i++) { await O.hub.call("POST", "/api/connected/retry", { id: ids.b }); await sleep(4000); L = await list(); if (L.backbones.find((b) => b.id === ids.b).state === "ok") break; }
  check(L.backbones.find((b) => b.id === ids.b).state === "ok", "aarhus-bb is ok again with ceiling read");
  await O.hub.reauth();
  const g = await sure(O.hub, "POST", "/api/access/groups", { name: "No traffic", copyOf: "viewer" });
  const gid = g.json?.id ?? g.json?.group?.id ?? g.json?.group;
  const cell = await sure(O.hub, "POST", "/api/access/cell", { group: gid, row: "traffic", level: "none" });
  const mk = await sure(O.hub, "POST", "/api/access/people/create", { login: "lina", password: "limited-pass-123", groups: ["viewer"] });
  const lina = (await O.hub.call("GET", "/api/access/people")).json.people.find((p) => p.login === "lina");
  const as = await sure(O.hub, "POST", "/api/access/assign", { account: lina.id, backbone: ids.b, groups: [gid] });
  check([g, cell, mk, as].every((r) => r.status === 200), "person made: viewer here, 'No traffic' on aarhus-bb, nothing on odense-bb " + JSON.stringify([g.status, cell.status, mk.status, as.status, g.json]));
  const li = await caller(S.hub.url)("POST", "/api/auth/login", { login: "lina", password: "limited-pass-123" });
  check(li.status === 200 && li.cookie, "she can sign in: " + JSON.stringify(li.json));
  const LINA = { url: S.hub.url, cookie: li.cookie };
  const as1 = caller(S.hub.url, li.cookie);
  const no = await as1("POST", "/api/connected/read", { id: ids.b, table: "events", args: {} });
  check(no.status === 403, "she may not read the traffic of aarhus-bb: " + no.status);
  const t4 = await tour(LINA, "limited", "en", 1400, "light", [["all", "all"], ["aarhus", ids.b]]);
  check(t4["aarhus-nodes"].includes("Annas phone zq"), "she sees the nodes of aarhus-bb");
  check(await js(`document.getElementById("ds-person-sub").textContent === "Viewer"`), "her menu names her group on this server, no group ids");
  check(!t4["aarhus-live"].includes("Annas phone zq"), "and none of its traffic");
  await go("all", "overview", 4000);
  check(await crossing() === 0, "also with two backbones: no line runs through a circle");
  await shot("limited-all-overview-check");
  await tour(LINA, "limited", "da", 360, "dark", [["aarhus", ids.b]], ["overview", "live", "journeys", "delivery"]);

  // ---------- nothing from a read on the hub's disk ----------
  console.log("The hub's data folder");
  const files = [];
  const walk = (d) => { for (const f of readdirSync(d)) { const p = join(d, f); if (statSync(p).isDirectory()) walk(p); else files.push(p); } };
  walk(join(tmp, "hub"));
  // carl is the hub's own node, so only the names of the two other backbones' nodes are looked for, in the hub's own files.
  const holds = files.filter((f) => /hub-/.test(f) && /Annas phone zq|onerror=window/.test(readFileSync(f, "latin1")));
  check(holds.length === 0, "no node name in the files of the hub part" + (holds.length ? ": " + holds.join(", ") : ""));
  console.log("    other files of the hub that hold the name (its own node table, telemetry, trail): " + files.filter((f) => /Annas phone zq/.test(readFileSync(f, "latin1"))).map((f) => f.slice(tmp.length + 5)).join(", "));
  check(errors.length === 0, "no script error" + (errors.length ? ": " + errors.slice(0, 3).join(" / ") : ""));
} catch (e) {
  bad("test stopped: " + (e && e.stack || e));
} finally {
  for (const c of clients) c.close();
  try { ws?.close(); } catch {}
  bproc.kill();
  for (const k of [...procs.keys()]) stop(k);
  await sleep(1500);
  for (const d of [tmp, btmp]) { try { rmSync(d, { recursive: true, force: true }); } catch {} }
}
console.log(failed ? "FAILED" : "ALL OK");
process.exit(failed ? 1 : 0);
