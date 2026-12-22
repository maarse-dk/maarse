// Markup in names and other data from outside never becomes markup on the server dashboard or the PC web client, in a real
// browser (headless Edge/Chrome). The pages, i18n.js and the language files are read from disk through a small proxy, so
// nothing has to be rebuilt after a page change.
//
//   node tools/dashboard_injection_test.mjs <folder or path of a built maarse-server> [screenshot folder]
//
// Real data: a locally started maarse-server and a locally started maarse-host whose node name is markup; the server hears
// it over the backbone and the dashboard shows what the server reports. Synthetic data: the proxy adds hostile strings to
// the server's answers (links, mail, events, the block list, another backbone, wardriving contributors, a gateway's list
// of settings). Controls: the detector must fire on raw markup, and on a page copy with one escape taken out.
// The test starts its processes itself (fresh temp data folders, ports 8367/4467) and stops what it started. Node 22+.
import { spawn, spawnSync } from "node:child_process";
import { createHmac } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, statSync, writeFileSync } from "node:fs";
import http from "node:http";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const [arg, shots] = process.argv.slice(2);
if (!arg || !existsSync(arg)) { console.error("Usage: node tools/dashboard_injection_test.mjs <maarse-server or its folder> [screenshot folder]"); process.exit(2); }
const exe = process.platform === "win32" ? ".exe" : "";
const bin = statSync(arg).isDirectory() ? arg : dirname(arg);
const server_exe = join(bin, "maarse-server" + exe), host_exe = join(bin, "maarse-host" + exe);
if (!existsSync(server_exe) || !existsSync(host_exe)) { console.error("maarse-server and maarse-host must both be in " + bin); process.exit(2); }
const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const browser = [process.env.BROWSER, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/google-chrome"].filter(Boolean).find((b) => existsSync(b));
if (!browser) { console.log("SKIPPED: no Edge/Chrome/Chromium found (set BROWSER=<path>)"); process.exit(0); }
if (shots) mkdirSync(shots, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let failed = false;
const check = (c, m) => { console.log((c ? "  OK  " : "  FAIL ") + m); if (!c) failed = true; };

// A node name holds 24 bytes, so the name sent over the backbone is short. The longer one also breaks out of an attribute.
const NAME = "<img src=x onerror=P()>";
const EVIL = "\"'><img src=x onerror=P()>";

const data = mkdtempSync(join(tmpdir(), "maarse-inj-")), peerData = mkdtempSync(join(tmpdir(), "maarse-inj-peer-"));
writeFileSync(join(peerData, "name.txt"), NAME + "\n");
const base = "http://127.0.0.1:8367", password = "testpass123";
spawnSync(server_exe, ["--set-admin-password", password, "--data", data], { stdio: "ignore" });
const children = [spawn(server_exe, ["--data", data, "--http", "127.0.0.1:8367", "--listen", "127.0.0.1:4467", "--public-addr", "127.0.0.1:4467", "--no-observe", "--no-lan-announce"], { stdio: "ignore" })];
let server;
let mutate = null;   // the control run takes one escape out of the served page

const A = "e5".repeat(16), B = "f6".repeat(16);
const now = () => Math.floor(Date.now() / 1000);
const node = (addr, name) => ({ addr, name, role: EVIL, via: EVIL, last_seen: now() - 30, first_seen: now() - 900, last_hops: 1, min_hops: 1, lat: 55.6, lon: 12.5, precision: 3, announces: 3 });
const backbone = () => ({
  id: "bb1", name: EVIL, remoteName: EVIL, address: "ab".repeat(32), host: EVIL, port: 4250, state: "ok", lastSeen: now() - 20, ageS: 20, fails: 0,
  version: EVIL, uptimeS: 500, ceiling: { level: "everything" }, counts: { nodesHeard: EVIL, linksKnown: EVIL }, alarms: [{ text: EVIL }],
  gateways: { total: 1, up: 1, list: [{ id: EVIL, name: EVIL, up: true }] }, signedBy: EVIL, key: "cd".repeat(32), mayManage: true,
  mayAsk: { "settings.set": true, "gateway.config": true, restart: true, "radio.firmware": true, "gateway.firmware": true, "gateway.terminal": true },
});

// What the proxy answers itself (null = ask the server).
function fake(method, path) {
  if (path === "/api/connected/backbones") return { backbones: [backbone()], capBytes: 1e8, fineDays: 7, coarseDays: 90, historyMinutes: 1440 };
  if (path === "/api/connected/command") return { outcome: "done", result: { devices: [{ id: EVIL, name: EVIL, board_name: EVIL, current_text: EVIL, can_update: true, local_newer: EVIL }] } };
  if (path === "/api/wardriving/contributors") return { contributors: [{ id: "c1".repeat(8), nickname: EVIL, points: 5, blocked: false }] };
  if (/^\/api\/meshcore\/gateway\/[^/]+\/schema$/.test(path)) return { schema: { settings: [
    { key: "a.text", type: "string", maxLen: EVIL, group: EVIL, label: EVIL, help: EVIL },
    { key: "a.num", type: "int", min: EVIL, max: EVIL, group: EVIL, label: EVIL },
    { key: "a.pick", type: "enum", enum: [EVIL], group: EVIL, label: EVIL }] } };
  if (/^\/api\/meshcore\/gateway\/[^/]+\/config$/.test(path)) return { values: { "a.text": EVIL, "a.num": EVIL, "a.pick": EVIL }, secrets: {} };
  return null;
}

// What the proxy adds to the server's own answers.
function add(path, j) {
  if (path === "/api/telemetry" && j.types) {
    j.nodes = [node(A, EVIL), ...(j.nodes || [])];
    j.links = { ...(j.links || {}), [EVIL]: { kind: EVIL, rx: j.types.map(() => 1), tx: j.types.map(() => 0), rx_bytes: 9, tx_bytes: 0, first: now() - 60, last: now() - 5 } };
    j.dests = { ...(j.dests || {}), [B]: { data: 2, bytes: 40, path_requests: 0, key_requests: 0, acks: 0, other: 0, last: now() - 5, last_path: [EVIL], last_hops: 1 } };
    j.journeys = [{ id: "0123456789abcdef", dest: A, first: Date.now() - 4000, done: null, steps: [{ t: Date.now() - 3000, what: EVIL, link: EVIL, note: EVIL, path: [EVIL], hops: 1 }] }];
  }
  if (path === "/api/debug/snapshot" && j.me) {
    Object.assign(j.me, { version: EVIL, public_ep: EVIL });
    j.mailbox = [{ recipient: A, name: EVIL, count: 2, bytes: 100, oldest_s: 30, replicas: [EVIL] }];
    j.routes = [{ dest: B, path: [EVIL], cost: 1, age_s: 5, last_used_s: 4, confirmed_s: null }];
    j.neighbors = [{ id: 7, addr: B, name: EVIL, role: EVIL, mail_class: EVIL, heard_s: 5, count: 3, snr: 4, rssi: -90 }];
  }
  if (path === "/api/debug/events" && Array.isArray(j.events) && !j.injected) {
    const at = Date.now();
    j.events.push(
      { seq: 900001, wall: at, kind: "rx", ptype: "Data", dest: A, link: EVIL, why: EVIL, size: 20, path: [EVIL] },
      { seq: 900002, wall: at, kind: "log", text: "link up " + EVIL },
      { seq: 900003, wall: at, kind: "send", what: EVIL, name: EVIL, channel: EVIL },
      { seq: 900004, wall: at, kind: "admin", op: EVIL, ip: EVIL },
      { seq: 900005, wall: at, kind: "mail", op: "stored", recipient: A, link: EVIL, link_kind: EVIL, version: EVIL, mail: EVIL, from_link: EVIL });
    j.injected = true;
  }
  if (path === "/api/guard" && j.guard) {
    j.links = [{ id: 1, name: EVIL, kind: EVIL, peer: EVIL, up_s: 60, last_rx_s: 2, rx: 1, tx: 1, can_close: true }, ...(j.links || [])];
    j.guard.blocked = [EVIL]; j.guard.blockedRefs = [EVIL]; j.guard.bans = [{ ip: EVIL, why: EVIL, left_s: 60 }];
  }
  return j;
}

try {
  for (let i = 0; i < 50; i++) { try { await fetch(base + "/api/auth/state"); break; } catch { await sleep(200); } }
  children.push(spawn(host_exe, ["--data", peerData, "--http", "off", "--listen", "off", "--peer", "127.0.0.1:4467", "--no-observe", "--no-lan-announce", "--no-history"], { stdio: "ignore" }));
  const b32 = (str) => { const al = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"; let bits = ""; for (const c of str.replace(/[\s=]/g, "").toUpperCase()) bits += al.indexOf(c).toString(2).padStart(5, "0"); const out = []; for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); };
  const totp = (secret) => { const c = Buffer.alloc(8); c.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000))); const h = createHmac("sha1", b32(secret)).update(c).digest(); const o = h[19] & 15; return String((h.readUInt32BE(o) & 0x7fffffff) % 1000000).padStart(6, "0"); };
  const post = async (path, body, ck) => { const r = await fetch(base + path, { method: "POST", headers: { "Content-Type": "application/json", ...(ck ? { cookie: "maarse_session=" + ck } : {}) }, body: JSON.stringify(body) }); let j = {}; try { j = await r.json(); } catch {} return { j, ck: (r.headers.get("set-cookie") || "").match(/maarse_session=([^;]+)/)?.[1] }; };
  const a = await post("/api/auth/login", { login: "owner", password });
  const begin = await post("/api/account/2fa/begin", {}, a.ck);
  const done = await post("/api/account/2fa/confirm", { code: totp(begin.j.secret) }, a.ck);
  const cookie = done.ck || a.ck;
  let heard = false;
  for (let i = 0; i < 100 && !heard; i++) {
    const t = await (await fetch(base + "/api/telemetry", { headers: { cookie: "maarse_session=" + cookie } })).json().catch(() => ({}));
    heard = (t.nodes || []).some((n) => n.name === NAME);
    if (!heard) await sleep(300);
  }
  check(heard, "real data: the server heard the node whose name is markup");

  server = http.createServer((req, res) => {
    const [path] = req.url.split("?");
    const file = path === "/" ? join(root, "maarse-client", "server.html") : path === "/client" ? join(root, "maarse-client", "index.html")
      : path === "/i18n.js" ? join(root, "maarse-client", "i18n.js") : /^\/i18n\/[a-z-]+\.json$/.test(path) ? join(root, path.slice(1)) : null;
    const json = (body) => { res.writeHead(200, { "Content-Type": "application/json", "Cache-Control": "no-store" }); res.end(JSON.stringify(body)); };
    if (req.method === "GET" && file && existsSync(file)) {
      let body = readFileSync(file);
      if (path === "/") {
        let page = body.toString("utf8");
        if (mutate) { if (!page.includes(mutate[0])) check(false, "control: the text to take out is in the page"); page = page.replace(mutate[0], () => mutate[1]); }
        body = page.replace("</body>", () => `<script>\n${readFileSync(join(root, "maarse-host", "src", "wardriving", "dashboard.js"), "utf8")}</script>\n</body>`);
      }
      res.writeHead(200, { "Content-Type": file.endsWith(".js") ? "text/javascript; charset=utf-8" : file.endsWith(".json") ? "application/json; charset=utf-8" : "text/html; charset=utf-8", "Cache-Control": "no-store" }); res.end(body); return;
    }
    if (path === "/api/forget-node") { req.resume(); res.writeHead(500, { "Content-Type": "text/plain" }); res.end(EVIL); return; }
    const own = fake(req.method, path);
    if (own) { req.resume(); json(own); return; }
    const headers = { ...req.headers, host: "127.0.0.1:8367", cookie: "maarse_session=" + cookie, origin: base, referer: base + "/" }; delete headers["accept-encoding"];
    const up = http.request({ host: "127.0.0.1", port: 8367, path: req.url, method: req.method, headers }, (r) => {
      if (!["/api/telemetry", "/api/debug/snapshot", "/api/debug/events", "/api/guard"].includes(path)) { res.writeHead(r.statusCode, r.headers); r.pipe(res); return; }
      const parts = []; r.on("data", (d) => parts.push(d)); r.on("end", () => {
        const text = Buffer.concat(parts).toString("utf8");
        const h = { ...r.headers }; delete h["content-length"]; delete h["transfer-encoding"];
        let out = text; try { out = JSON.stringify(add(path, JSON.parse(text))); } catch {}
        res.writeHead(r.statusCode, h); res.end(out);
      });
    });
    up.on("error", () => { res.writeHead(502); res.end(); });
    req.pipe(up);
  });
  await new Promise((r) => server.listen(0, "127.0.0.1", r));
  const url = `http://127.0.0.1:${server.address().port}`;

  const port = 9581 + Math.floor(Math.random() * 30);
  children.push(spawn(browser, ["--headless=new", "--disable-gpu", "--no-first-run", `--remote-debugging-port=${port}`, "--user-data-dir=" + mkdtempSync(join(tmpdir(), "maarse-inj-b-")), "about:blank"], { stdio: "ignore" }));
  for (let i = 0; i < 50; i++) { try { await fetch(`http://127.0.0.1:${port}/json/version`); break; } catch { await sleep(200); } }
  const made = await (await fetch(`http://127.0.0.1:${port}/json/new?about:blank`, { method: "PUT" })).json();
  const ws = new WebSocket(made.webSocketDebuggerUrl); let id = 0; const pending = new Map();
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  ws.onmessage = (e) => { const m = JSON.parse(e.data); if (pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); } };
  const cdp = (method, params = {}) => new Promise((r) => { const n = ++id; pending.set(n, r); ws.send(JSON.stringify({ id: n, method, params })); });
  const js = async (expression) => { const r = await cdp("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true }); if (r.result.exceptionDetails) throw new Error(expression.slice(0, 120) + " -> " + JSON.stringify(r.result.exceptionDetails).slice(0, 300)); return r.result.result.value; };
  const until = async (expression, what) => { for (let t = 0; t < 80; t++) { if (await js(expression).catch(() => false)) return true; await sleep(150); } check(false, "timeout waiting for " + what); return false; };
  const shot = async (name) => { if (!shots) return; const r = await cdp("Page.captureScreenshot", { format: "png" }); writeFileSync(join(shots, name + ".png"), Buffer.from(r.result.data, "base64")); };
  await cdp("Page.enable"); await cdp("Runtime.enable");
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "window.pwned = 0; window.P = () => { window.pwned++; }; try { localStorage.setItem('maarse.ds.adv', '1'); } catch {}" });
  await cdp("Emulation.setDeviceMetricsOverride", { width: 1400, height: 900, deviceScaleFactor: 1, mobile: false });

  // Elements that only exist when data was read as markup, anywhere in the document (hidden parts and dialogs too).
  const FOUND = `(document.querySelectorAll('img[src="x"], [onerror*="P("]').length + (window.pwned || 0))`;
  // One view: wait until the hostile text is there as text (else the check would prove nothing), then look for elements.
  const clean = async (what, within = "body", needle = "onerror=P()") => {
    await until(`[...document.querySelectorAll(${JSON.stringify(within)})].some(e => (e.textContent + [e, ...e.querySelectorAll('input, textarea')].map(x => x.value || '').join(' ')).includes(${JSON.stringify(needle)}))`, "the data in " + what);
    await sleep(250);
    const found = await js(`[...document.querySelectorAll('img[src="x"], [onerror*="P("]')].slice(0, 3).map(e => (e.parentElement?.closest('[id]')?.id || '') + ': ' + e.parentElement?.outerHTML.slice(0, 200))`);
    check((await js(FOUND)) === 0, what + ": the data is text, not markup " + (found.length ? JSON.stringify(found) : ""));
  };
  const open = async (page) => {
    await cdp("Page.navigate", { url: url + "/?" + Math.random() + "#overview" });
    await until(`typeof DS !== "undefined" && typeof T !== "undefined" && T && S`, "the dashboard");
    await js(`location.hash = ${JSON.stringify("#" + page)}; true`);
    await sleep(700);
  };
  const closeDialogs = () => js(`document.querySelectorAll('dialog[open]').forEach(d => d.close()); true`);

  console.log("Server dashboard");
  await open("overview");
  check((await js(FOUND)) === 0, "control: no hit before the detector is tried");
  await js(`(() => { const d = document.createElement("div"); d.id = "ctl"; d.innerHTML = ${JSON.stringify(NAME)}; document.body.appendChild(d); return true; })()`);
  check(await until(`window.pwned > 0 && !!document.querySelector('#ctl img')`, "the control to fire"), "control: raw markup is detected and runs");
  await js(`document.getElementById("ctl").remove(); window.pwned = 0; true`);
  await clean("overview", '.page[data-page="overview"]');

  await open("nodes");
  await js(`DS.segSel.nodes = "list"; render(); true`);
  await until(`[...document.querySelectorAll('[data-node] b')].some(b => b.textContent === ${JSON.stringify(NAME)})`, "the real node's row");
  await clean("node list (real and synthetic names)", "#node-table");
  const real = await js(`T.nodes.find(n => n.name === ${JSON.stringify(NAME)}).addr`);
  await js(`nodeDetail(${JSON.stringify(real)}); true`);
  await clean("node panel of the real node", "#node-detail");
  await js(`document.getElementById("nd-forget").click(); true`);
  await clean("remove-node dialog, real node", "#ds-confirm"); await shot("remove-node");
  await js(`document.getElementById("ds-confirm-yes").click(); true`);
  await clean("the server's error text in the dialog", "#ds-confirm p", "onerror=P()"); await closeDialogs();
  await js(`DS.segSel.nodes = "map"; render(); true`); await sleep(800);
  if (await js(`!!window.L && !!markers`)) {
    // One popup is open at a time: open each in turn and look while it is on the page.
    const popups = await js(`(() => { const seen = []; let hits = 0; markers.eachLayer(l => { if (!l.getPopup || !l.getPopup()) return; l.openPopup(); const c = l.getPopup().getElement(); if (c) { seen.push(c.textContent); hits += c.querySelectorAll("img").length; } }); return { text: seen.join(" "), hits }; })()`);
    check(popups.text.includes("onerror=P()") && popups.hits === 0 && (await js(FOUND)) === 0, "map popups: the data is text, not markup (" + popups.hits + " hits, " + popups.text.length + " characters)");
  } else console.log("  --  map popups not checked: Leaflet did not load (no internet)");

  for (const [page, seg, within] of [
    ["routes", "routes:mine", "#route-table"], ["routes", "routes:rep", '.page[data-page="routes"]'], ["conns", "conns:now", "#conn-table"],
    ["conns", "conns:block", '.page[data-page="conns"]'], ["conns", "conns:links", "#link-table"], ["dests", "", "#dest-table"],
    ["radio", "radio:nb", '.page[data-page="radio"]'], ["post", "post:wait", "#mail-table"], ["post", "post:act", "#mail-recent"],
    ["journeys", "", "#jr-table"], ["live", "", '.page[data-page="live"]'], ["backbone", "dht:over", '.page[data-page="backbone"]']]) {
    await open(page);
    if (seg) { const [k, v] = seg.split(":"); await js(`DS.segSel.${k} = ${JSON.stringify(v)}; render(); true`); }
    await js(`render(); true`);
    if (page === "backbone") { check((await js(FOUND)) === 0, page + ": no markup from data"); continue; }
    if (seg === "routes:rep") { check((await js(FOUND)) === 0, "repeaters: no markup from data"); continue; }
    await clean(seg || page, within);
    if (page === "journeys") { await js(`document.querySelector('#jr-table [data-j]').click(); true`); await clean("one journey", '.page[data-page="journeys"]'); }
    if (page === "live") { await js(`document.querySelector('#live tr.ev[data-seq="900001"]')?.click(); true`); await clean("one packet", '.page[data-page="live"]'); }
    if (page === "conns" && seg === "conns:now") {
      for (const what of ["close", "block"]) {
        await js(`document.querySelector('#conn-table [data-${what}="1"]').click(); true`);
        await clean(what + "-link dialog", "#ds-confirm"); await closeDialogs();
      }
    }
  }

  await open("wardriving");
  await clean("wardriving contributors", "#wd-table");
  for (const what of ["rename", "delete"]) {
    await js(`document.querySelector('#wd-table [data-wd="${what}"]').click(); true`);
    await clean("wardriving " + what + " dialog", "#ds-confirm"); await closeDialogs();
  }

  await open("backbones");
  await clean("another backbone", "#bb-detail");
  await js(`document.getElementById("bb-disconnect").click(); true`); await clean("disconnect dialog", "#ds-confirm"); await closeDialogs();
  await js(`document.getElementById("bb-rename").click(); true`); await clean("rename-backbone dialog", "#ds-confirm"); await closeDialogs();
  await js(`[...document.querySelectorAll('#bb-detail [data-seg]')].find(b => b.dataset.seg === "remote").click(); true`); await sleep(300);
  await clean("remote control", "#bb-detail");
  await js(`document.querySelector('#bb-cmds [data-cmd="term"]').click(); true`); await clean("terminal dialog", "#bb-cmd"); await closeDialogs();
  await js(`document.querySelector('[data-cmd="radiocheck"]').click(); true`);
  await clean("radios of another backbone", "#bb-result");
  await js(`document.querySelector('#bb-result [data-cmd="radioupdate"]').click(); true`); await clean("update dialog", "#ds-confirm"); await closeDialogs();
  await shot("backbone");

  await open("meshcore");
  await js(`document.getElementById("hy-settings-details").open = true; true`);
  await clean("a gateway's list of settings", "#hy-settings");

  console.log("Control: one escape taken out of a copy of the page");
  mutate = ["esc(c.nodesHeard)", "String(c.nodesHeard)"];
  await open("backbones");
  check(await until(`${FOUND} > 0`, "the unescaped count to be noticed"), "control: the test sees a missing escape");
  mutate = null;

  console.log("PC web client");
  await cdp("Page.navigate", { url: url + "/client" });
  await until(`typeof listRow === "function"`, "the client");
  const got = await js(`(async () => {
    const a = "d4".repeat(16), evil = ${JSON.stringify(EVIL)}; nicknames[a] = evil;
    const box = document.createElement("div"); box.id = "probe"; document.body.appendChild(box);
    box.append(listRow({ glyph: "T", title: label(a), sub: evil, onClick() {} }), userOption(label(a), a), headBlock("T", label(a)), el("p", { textContent: evil }));
    await new Promise(r => setTimeout(r, 300));
    return box.textContent; })()`);
  check(got.includes("onerror=P()") && (await js(FOUND)) === 0, "client: list row, choice and heading keep markup as text");
  ws.close();
} finally {
  for (const c of children.reverse()) c.kill();
  server?.closeAllConnections(); server?.close();
}
console.log(failed ? "FAILED" : "ALL OK");
process.exit(failed ? 1 : 0);
