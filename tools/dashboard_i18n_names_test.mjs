// Names that people chose are never translated: the server dashboard and the PC web client, in Danish, in a real browser
// (headless Edge/Chrome). The pages, i18n.js and the language files are read from disk through a small proxy; the data routes
// are a locally started maarse-server's, and the proxy adds two made-up nodes to its telemetry (synthetic data).
//
//   node tools/dashboard_i18n_names_test.mjs <path of a built maarse-server> [screenshot folder]
//
// The test starts the server itself (fresh temp data folder, ports 8347/4447) and stops what it started. Requires Node 22+.
import { spawn, spawnSync } from "node:child_process";
import { createHmac } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import http from "node:http";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const [server_exe, shots] = process.argv.slice(2);
if (!server_exe || !existsSync(server_exe)) { console.error("Usage: node tools/dashboard_i18n_names_test.mjs <maarse-server> [screenshot folder]"); process.exit(2); }
const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const browser = [process.env.BROWSER, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/google-chrome"].filter(Boolean).find((b) => existsSync(b));
if (!browser) { console.log("SKIPPED: no Edge/Chrome/Chromium found (set BROWSER=<path>)"); process.exit(0); }
if (shots) mkdirSync(shots, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let failed = false;
const check = (c, m) => { console.log((c ? "  OK  " : "  FAIL ") + m); if (!c) failed = true; };

const data = mkdtempSync(join(tmpdir(), "maarse-names-"));
const base = "http://127.0.0.1:8347", password = "testpass123";
spawnSync(server_exe, ["--set-admin-password", password, "--data", data], { stdio: "ignore" });
const host = spawn(server_exe, ["--data", data, "--http", "127.0.0.1:8347", "--listen", "127.0.0.1:4447", "--public-addr", "127.0.0.1:4447"], { stdio: "ignore" });
let server, proc;
try {
  for (let i = 0; i < 50; i++) { try { await fetch(base + "/api/auth/state"); break; } catch { await sleep(200); } }
  const b32 = (str) => { const A = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"; let bits = ""; for (const c of str.replace(/[\s=]/g, "").toUpperCase()) bits += A.indexOf(c).toString(2).padStart(5, "0"); const out = []; for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); };
  const totp = (secret) => { const c = Buffer.alloc(8); c.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000))); const h = createHmac("sha1", b32(secret)).update(c).digest(); const o = h[19] & 15; return String((h.readUInt32BE(o) & 0x7fffffff) % 1000000).padStart(6, "0"); };
  const post = async (path, body, ck) => { const r = await fetch(base + path, { method: "POST", headers: { "Content-Type": "application/json", ...(ck ? { cookie: "maarse_session=" + ck } : {}) }, body: JSON.stringify(body) }); let j = {}; try { j = await r.json(); } catch {} return { j, ck: (r.headers.get("set-cookie") || "").match(/maarse_session=([^;]+)/)?.[1] }; };
  const a = await post("/api/auth/login", { login: "owner", password });
  const begin = await post("/api/account/2fa/begin", {}, a.ck);
  const done = await post("/api/account/2fa/confirm", { code: totp(begin.j.secret) }, a.ck);
  const cookie = done.ck || a.ck;

  const EVIL = '<img src=x onerror="window.pwned=1">';
  const now = () => Math.floor(Date.now() / 1000);
  const node = (addr, name) => ({ addr: addr.repeat(16), name, role: "node", last_seen: now() - 30, first_seen: now() - 900, last_hops: 1, min_hops: 1, via: "modem", announces: 3 });
  server = http.createServer((req, res) => {
    const path = req.url.split("?")[0];
    const file = path === "/" ? join(root, "maarse-client", "server.html") : path === "/client" ? join(root, "maarse-client", "index.html")
      : path === "/i18n.js" ? join(root, "maarse-client", "i18n.js") : /^\/i18n\/[a-z-]+\.json$/.test(path) ? join(root, path.slice(1)) : null;
    if (req.method === "GET" && file && existsSync(file)) {
      let body = readFileSync(file);
      if (path === "/") body = body.toString("utf8").replace("</body>", `<script>\n${readFileSync(join(root, "maarse-host", "src", "wardriving", "dashboard.js"), "utf8")}</script>\n</body>`);
      res.writeHead(200, { "Content-Type": file.endsWith(".js") ? "text/javascript; charset=utf-8" : file.endsWith(".json") ? "application/json; charset=utf-8" : "text/html; charset=utf-8", "Cache-Control": "no-store" }); res.end(body); return;
    }
    const headers = { ...req.headers, host: "127.0.0.1:8347", cookie: "maarse_session=" + cookie, origin: base, referer: base + "/" }; delete headers["accept-encoding"];
    const up = http.request({ host: "127.0.0.1", port: 8347, path: req.url, method: req.method, headers }, (r) => {
      if (path !== "/api/telemetry") { res.writeHead(r.statusCode, r.headers); r.pipe(res); return; }
      const parts = []; r.on("data", (d) => parts.push(d)); r.on("end", () => {
        const t = JSON.parse(Buffer.concat(parts));
        t.nodes = [node("a1", "Test node"), node("b2", "Settings"), node("c3", EVIL), ...(t.nodes || [])];
        const h = { ...r.headers }; delete h["content-length"]; delete h["transfer-encoding"];
        res.writeHead(r.statusCode, h); res.end(JSON.stringify(t));
      });
    });
    up.on("error", () => { res.writeHead(502); res.end(); });
    req.pipe(up);
  });
  await new Promise((r) => server.listen(0, "127.0.0.1", r));
  const url = `http://127.0.0.1:${server.address().port}`;

  const port = 9551 + Math.floor(Math.random() * 30);
  proc = spawn(browser, ["--headless=new", "--disable-gpu", "--no-first-run", `--remote-debugging-port=${port}`, "--user-data-dir=" + mkdtempSync(join(tmpdir(), "maarse-names-b-")), "about:blank"], { stdio: "ignore" });
  for (let i = 0; i < 50; i++) { try { await fetch(`http://127.0.0.1:${port}/json/version`); break; } catch { await sleep(200); } }
  const made = await (await fetch(`http://127.0.0.1:${port}/json/new?about:blank`, { method: "PUT" })).json();
  const ws = new WebSocket(made.webSocketDebuggerUrl); let id = 0; const pending = new Map();
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  ws.onmessage = (e) => { const m = JSON.parse(e.data); if (pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); } };
  const cdp = (method, params = {}) => new Promise((r) => { const n = ++id; pending.set(n, r); ws.send(JSON.stringify({ id: n, method, params })); });
  const js = async (expression) => { const r = await cdp("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true }); if (r.result.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 400)); return r.result.result.value; };
  const until = async (expression, what) => { for (let t = 0; t < 80; t++) { if (await js(expression).catch(() => false)) return; await sleep(150); } check(false, "timeout waiting for " + what); };
  const shot = async (name) => { if (!shots) return; const r = await cdp("Page.captureScreenshot", { format: "png" }); writeFileSync(join(shots, name + ".png"), Buffer.from(r.result.data, "base64")); };
  await cdp("Page.enable"); await cdp("Runtime.enable");
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang', 'da'); localStorage.setItem('maarse.ds.adv', '0'); } catch {} true" });
  await cdp("Emulation.setDeviceMetricsOverride", { width: 1400, height: 900, deviceScaleFactor: 1, mobile: false });

  console.log("Server dashboard, Danish");
  await cdp("Page.navigate", { url: url + "/#nodes" });
  await until(`window.I18N && I18N.current() === "da" && typeof T !== "undefined" && T && typeof DS !== "undefined"`, "the dashboard in Danish");
  await js(`I18N.ready`);
  await js(`DS.segSel.nodes = "list"; render(); true`);
  await until(`[...document.querySelectorAll('[data-node] b')].length >= 3`, "the node rows");
  await sleep(500);
  const bare = await js(`(async () => { const d = document.createElement("p"); d.textContent = "Test node"; document.body.appendChild(d); await new Promise(r => setTimeout(r, 100)); const s = d.textContent; d.remove(); return s; })()`);
  check(bare !== "Test node", `control: the same words outside a name element are translated ("${bare}")`);
  const names = await js(`[...document.querySelectorAll('[data-node] b')].map(b => b.textContent)`);
  check(names.includes("Test node"), "the node row keeps \"Test node\": " + JSON.stringify(names));
  check(names.includes("Settings"), "the node row keeps \"Settings\"");
  check(await js(`[...document.querySelectorAll('#nav a span')].some(s => s.textContent === "Indstillinger")`), "control: the menu word Settings is still translated");
  await js(`nodeDetail("a1".repeat(16)); true`); await sleep(300);
  check(await js(`document.querySelector("#node-detail h2").textContent`) === "Test node", "the node panel keeps the name");
  await shot("dashboard-node");
  await js(`document.getElementById("nd-forget").click(); true`); await sleep(300);
  const title = await js(`document.querySelector("#ds-confirm h2").textContent`);
  check(/Test node/.test(title) && !/enhed/.test(title), "the remove dialog keeps the name: " + title);
  await js(`document.getElementById("ds-confirm-no").click(); true`);
  await js(`nodeDetail("c3".repeat(16)); document.getElementById("nd-forget").click(); true`); await sleep(400);
  check(!(await js(`!!window.pwned`)) && /<img/.test(await js(`document.querySelector("#ds-confirm h2").textContent`)), "a name with markup is shown as text, never run");
  await js(`document.getElementById("ds-confirm-no").click(); true`);
  const filled = await js(`(async () => { const d = document.createElement("p"); d.textContent = t("Remove {0}?", "Test node"); document.body.appendChild(d); await new Promise(r => setTimeout(r, 100)); const s = d.textContent; d.remove(); return s; })()`);
  check(/Test node/.test(filled) && filled !== "Remove Test node?", "a name filled in by t() stays while the sentence is translated: " + filled);

  console.log("PC web client, Danish");
  await cdp("Page.navigate", { url: url + "/client" });
  await until(`window.I18N && I18N.current() === "da" && typeof listRow === "function"`, "the client in Danish");
  await js(`I18N.ready`);
  const got = await js(`(async () => {
    const a = "d4".repeat(16); nicknames[a] = "Test node";
    const box = document.createElement("div"); document.body.appendChild(box);
    const row = listRow({ glyph: "T", title: label(a), sub: "", onClick() {} }); box.append(row);
    const opt = userOption(label(a), a); const sel = document.createElement("select"); sel.append(opt); box.append(sel);
    const sentence = el("p", { textContent: "Remove " + label(a) + "?" }); box.append(sentence);
    const head = headBlock("T", label(a)); box.append(head);
    const bare = el("p", { textContent: "Test node" }); box.append(bare);
    await new Promise(r => setTimeout(r, 200));
    const out = { row: row.querySelector(".name").textContent, hover: row.title, option: opt.textContent, sentence: sentence.textContent, head: head.querySelector("h3").textContent, bare: bare.textContent };
    box.remove(); delete nicknames[a]; return out; })()`);
  check(got.bare !== "Test node", `control: the same words outside a name element are translated ("${got.bare}")`);
  for (const k of ["row", "hover", "option", "head"]) check(got[k] === "Test node", `${k} keeps the name: ${got[k]}`);
  check(/Test node/.test(got.sentence) && got.sentence !== "Remove Test node?", "a sentence around the name is translated, the name is not: " + got.sentence);
  ws.close();
} finally {
  proc?.kill(); host.kill(); server?.closeAllConnections(); server?.close();
}
console.log(failed ? "FAILED" : "ALL OK");
process.exit(failed ? 1 : 0);
