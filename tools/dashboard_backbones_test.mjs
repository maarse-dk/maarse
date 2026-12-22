// The Backbones page of the server dashboard (work package 3B, the hub side) in a real browser (headless Edge/Chrome),
// against two real, locally started maarse-server programs: a HUB (the dashboard under test) and a SEEN backbone with the
// hub feed switched on. Start both by hand on their own ports with fresh data folders (see docs/maybe/dashboard-3b-notes.md):
//
//   maarse-server --set-admin-password testpass123 --data <dir>      (once per folder; the account is called "owner")
//   maarse-server --data <dirA> --http 127.0.0.1:8231 --listen 127.0.0.1:4331 --public-addr 127.0.0.1:4331 --hub-feed off
//   maarse-server --data <dirB> --http 127.0.0.1:8232 --listen 127.0.0.1:4332 --public-addr 127.0.0.1:4332 --hub-feed 127.0.0.1:44332 --peer 127.0.0.1:4331
//
// The seen backbone peers with the hub so that there is traffic: a server without traffic has no minute rows yet.
//   node tools/dashboard_backbones_test.mjs http://127.0.0.1:8231 http://127.0.0.1:8232 testpass123 [screenshot folder]
//
// The test sets up two-step login for the owner of both (the way a real owner does), makes a pairing code on the seen
// backbone through its API, then in the browser (hub): opens Backbones, connects from the code through the guide (a wrong
// code and a wrong fingerprint first), checks that the picker lists both, the card says Connected, the numbers and the
// ceiling are shown, renames, disconnects with the red confirm and checks that the picker is back to one entry. It also
// checks, through the API, that the seen backbone drops the hub. It then opens the page of the SEEN backbone and drives
// the other side: the "Let a hub see this server" guide (code shown once), cancel, the ceiling picker and revoke. The page is read from maarse-client/server.html on disk.
// Requires Node 22+ (WebSocket).
import { spawn } from "node:child_process";
import { createHmac } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import http from "node:http";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const [hubBase, seenBase, password, shots] = process.argv.slice(2);
if (!hubBase || !seenBase || !password) { console.error("Usage: node tools/dashboard_backbones_test.mjs <hub url> <seen url> <owner password> [screenshot folder]"); process.exit(2); }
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
const hubOwner = await owner(hubBase), seenOwner = await owner(seenBase);
await seenOwner.reauth();
const pairing = await seenOwner.call("POST", "/api/backbones/pairing", { name: "seen-bb", host: "localhost" });
if (pairing.status !== 200) { console.error("pairing code failed: " + JSON.stringify(pairing.json)); process.exit(1); }
const code = pairing.json.code;
check(/^MHUB1;localhost;\d+;[0-9a-f]{32};[0-9a-f]{64};[0-9a-f]{32};seen-bb$/.test(code), "the seen backbone made a pairing code");
const wrongPin = code.replace(/;[0-9a-f]{64};/, ";" + "0".repeat(64) + ";");

// ---------- the page, served from disk, for the hub; everything else forwarded with the owner's session ----------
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
const { proxy, url: proxyUrl } = await proxyFor(hubBase, hubOwner);
const { proxy: seenProxy, url: seenUrl } = await proxyFor(seenBase, seenOwner);

// ---------- the browser ----------
const port = 9461 + Math.floor(Math.random() * 40);
const tmp = mkdtempSync(join(tmpdir(), "maarse-dsbb-"));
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
  const until = async (expression, what, ms = 15000) => { for (let t = 0; t < ms; t += 150) { if (await js(expression)) return true; await sleep(150); } bad("timeout waiting for " + what + (errors.length ? " (page error: " + String(errors[errors.length - 1]).slice(0, 200) + ")" : "")); return false; };
  const shot = async (name) => { if (!shots) return; const r = await cdp("Page.captureScreenshot", { format: "png" }); writeFileSync(join(shots, name + ".png"), Buffer.from(r.result.data, "base64")); };
  const view = (w, h) => cdp("Emulation.setDeviceMetricsOverride", { width: w, height: h, deviceScaleFactor: 1, mobile: w < 600 });
  const click = (sel) => js(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); if (!e) return false; e.click(); return true; })()`);
  const typeInto = (sel, text) => js(`(() => { const e = document.querySelector(${JSON.stringify(sel)}); e.focus(); e.value = ${JSON.stringify(text)}; e.dispatchEvent(new Event("input", {bubbles:true})); return true; })()`);
  const theme = (t) => js(`localStorage.setItem("maarse.ds.theme", ${JSON.stringify(t)}); document.querySelector('[data-theme-set="${t}"]')?.click(); true`);
  // The code dialog of a dangerous action: type a fresh code from the owner's app.
  const answerCode = async (who = hubOwner) => { const open = `!!document.querySelector("#ds-confirm[open] #ds-cf-code")`; let shown = false; for (let t = 0; t < 3000 && !shown; t += 150) { shown = await js(open); if (!shown) await sleep(150); } if (!shown) return false; for (const off of [0, 1, "wait", 1]) { if (off === "wait") { await sleep(31000); continue; } await typeInto("#ds-cf-code", totp(who.secret, off)); await click("#ds-confirm-yes"); await sleep(700); if (!(await js(open))) return true; } return true; };

  await cdp("Network.enable"); await cdp("Page.enable"); await cdp("Runtime.enable");
  await cdp("Emulation.setEmulatedMedia", { features: [{ name: "prefers-reduced-motion", value: "reduce" }] });
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang','en'); } catch {} true" });
  await view(1400, 900);
  await cdp("Page.navigate", { url: proxyUrl + "/#backbones" });
  await until(`typeof BBX !== "undefined" && !!document.getElementById("bb-root")`, "the Backbones page");
  await until(`document.querySelector('.page[data-page="backbones"].on, .page[data-page="backbones"]:not([hidden])') && document.getElementById("bb-connect")`, "the empty state with the connect button");

  console.log("Empty state");
  check(await js(`document.querySelectorAll("#ds-bb-pop [data-pick]").length === 0 && document.getElementById("ds-bb").classList.contains("static")`), "the picker is a plain label while no other backbone is connected");
  check(await js(`document.getElementById("bb-root").textContent.includes("No other backbone is connected")`), "the page says no other backbone is connected");
  check(await js(`document.getElementById("bb-root").getBoundingClientRect().height > 100`), "and the page is visible when the address opens it directly");
  await shot("1400-light-empty");

  console.log("Connect guide");
  await click("#bb-connect");
  await until(`!!document.querySelector("#bb-guide[open]")`, "the guide");
  check(await js(`document.querySelector("#bb-guide .ds-count").textContent.trim() === "1/4"`), "the guide starts at step 1 of 4");
  await click("#bb-g-next");
  await typeInto("#bb-code", "this is not a code");
  await click("#bb-g-next"); await sleep(500);
  check(await js(`document.querySelector("#bb-g-msg").textContent.includes("pairing code")`), "a wrong text is refused in words and stays on step 2: " + await js(`document.querySelector("#bb-g-msg").textContent`));
  await typeInto("#bb-code", code);
  await click("#bb-g-next");
  await until(`document.querySelector("#bb-guide .ds-count")?.textContent.trim() === "3/4"`, "step 3");
  check(await js(`document.querySelector("#bb-guide").textContent.includes("localhost:")`), "step 3 shows the address from the code");
  check(await js(`document.getElementById("bb-name").value === "seen-bb"`), "step 3 suggests the name from the code");
  await shot("1400-light-guide-check");
  // A wrong fingerprint: nothing is sent, the code stays usable.
  await click("#bb-g-back"); await typeInto("#bb-code", wrongPin); await click("#bb-g-next");
  await until(`document.querySelector("#bb-guide .ds-count")?.textContent.trim() === "3/4"`, "step 3 again");
  await click("#bb-g-next");
  await until(`document.querySelector("#bb-g-msg")?.textContent.length > 5`, "the answer to a wrong fingerprint");
  check(await js(`document.querySelector("#bb-g-msg").textContent.includes("not the one in the code")`), "a wrong fingerprint is refused before anything is sent");
  await click("#bb-g-back"); await typeInto("#bb-code", code); await click("#bb-g-next");
  await until(`document.querySelector("#bb-guide .ds-count")?.textContent.trim() === "3/4"`, "step 3, right code");
  await click("#bb-g-next");
  await answerCode();
  await until(`document.querySelector("#bb-guide .ds-count")?.textContent.trim() === "4/4"`, "step 4 (connected)", 25000);
  check(await js(`document.querySelector("#bb-guide").textContent.includes("seen-bb is connected")`), "step 4 says the backbone is connected");
  await shot("1400-light-guide-done");
  await click("#bb-g-next");

  console.log("The list and the picker");
  await until(`document.querySelectorAll("#ds-bb-pop [data-pick]").length === 3`, "the picker list (all, this server, the new one)");
  const entries = await js(`[...document.querySelectorAll("#ds-bb-pop [data-pick]")].map(b => b.dataset.pick)`);
  check(entries.length === 3 && entries[0] === "all" && entries[1] === "local" && entries[2].startsWith("bb"), "the picker lists All backbones, this server and the connected backbone: " + entries.join(","));
  check(await js(`document.getElementById("bb-root").textContent.includes("seen-bb") && document.getElementById("bb-root").textContent.includes("Connected")`), "the card says Connected");
  await until(`document.getElementById("bb-detail")?.textContent.includes("Nodes heard")`, "the details");
  check(await js(`document.getElementById("bb-detail").textContent.includes("Last numbers received")`), "details: last numbers received");
  await click('#bb-detail [data-seg="remote"]');
  check(await js(`document.getElementById("bb-seg-body").textContent.includes("Read only")`), "remote control: the ceiling the backbone reported is Read only");
  await shot("1400-light-remote");
  await click('#bb-detail [data-seg="adv"]');
  check(await js(`document.getElementById("bb-seg-body").textContent.includes("localhost:")`), "advanced: the address");
  await click('#bb-detail [data-seg="over"]');
  const api = await hubOwner.call("GET", "/api/connected/backbones");
  check(api.status === 200 && api.json.backbones.length === 1 && api.json.backbones[0].state === "ok", "the API lists one backbone in state ok");
  const bbid = api.json.backbones[0].id;
  const seen = await seenOwner.call("GET", "/api/backbones/hubs");
  check(seen.json.hubs.length === 1 && seen.json.hubs[0].state === "active" && seen.json.hubs[0].ceiling === "read", "the seen backbone lists the hub with ceiling read");
  let series = await hubOwner.call("GET", "/api/connected/series?backbone=" + bbid + "&minutes=60");
  check(series.status === 200 && Array.isArray(series.json.backbones[0].rows) && Array.isArray(series.json.combined.gaps), "the series answer has rows and gaps (rows may still be empty on a backbone that is a few seconds old)");
  const graph = await hubOwner.call("GET", "/api/connected/graph");
  check(graph.status === 200 && graph.json.nodes.some((n) => n.id === bbid), "the graph data lists the backbone");
  const over = await hubOwner.call("GET", "/api/connected/overview?minutes=60");
  check(over.status === 200 && over.json.backbones.length === 2 && over.json.backbones[0].id === "local" && over.json.backbones[1].id === bbid, "the overview answer lists this server first, then the backbone");
  check(api.json.local && api.json.local.id === "local" && api.json.local.host === null && api.json.backbones[0].maySee.overview === true, "the list has this server in its own field, and says what may be seen");
  check(await js(`document.getElementById("ds-bb-pop").textContent.includes("seen-bb")`), "the picker names the backbone");
  await click('#ds-bb-pop [data-pick="' + bbid + '"]') || await js(`document.getElementById("ds-bb").click(), true`);
  await js(`document.getElementById("ds-bb").click(); true`); await click('#ds-bb-pop [data-pick="' + bbid + '"]');
  check(await js(`document.getElementById("ds-bb-name").textContent.includes("seen-bb")`), "picking it shows its name in the top bar");

  console.log("Rename and look");
  await click("#bb-rename");
  await until(`!!document.querySelector("#ds-confirm[open] #ds-cf-name")`, "the rename dialog");
  await typeInto("#ds-cf-name", "Seen North"); await click("#ds-confirm-yes");
  await until(`document.getElementById("bb-root").textContent.includes("Seen North")`, "the new name");
  check(true, "renamed to Seen North");
  for (const [w, h, t, n] of [[1400, 900, "dark", "1400-dark-detail"], [360, 740, "light", "360-light-detail"], [360, 740, "dark", "360-dark-detail"], [1400, 900, "light", "1400-light-detail"]]) {
    await view(w, h); await theme(t); await sleep(500); await shot(n);
    check(await js(`document.documentElement.scrollWidth <= innerWidth + 1`), `no sideways scroll at ${w} px ${t}`);
  }
  await view(360, 740); await click("#bb-connect"); await sleep(300);
  await until(`!!document.querySelector("#bb-guide[open]")`, "the guide at 360"); await shot("360-light-guide"); await js(`document.getElementById("bb-guide").close(); true`);
  await view(1400, 900); await theme("light");

  console.log("History");
  for (let t = 0; t < 150000 && !(series.json.backbones[0].rows.length >= 1); t += 5000) { await sleep(5000); series = await hubOwner.call("GET", "/api/connected/series?backbone=" + bbid + "&minutes=60"); }
  check(series.json.backbones[0].rows.length >= 1, "a history row has been stored for the backbone (" + series.json.backbones[0].rows.length + " rows)");
  check(series.json.backbones[0].rows.every((r) => Number.isInteger(r.rx) && r.n >= 1), "every stored row has counted numbers and the minutes it covers");

  console.log("Overview with the real answers of the hub");
  await js(`location.hash = "overview"; pickBackbone("all"); true`);
  await until(`document.querySelectorAll("#ov-multi .ds-ov-bbc").length === 2 && !!document.querySelector("#ovm-legend [data-ov-line]")`, "the cards and graphs of both backbones", 40000);
  check(await js(`document.querySelectorAll("#ovm-legend [data-ov-line]").length === 2 && !!document.getElementById("ovm-c-packets")`), "all backbones: two cards and two lines from the real list and overview");
  await shot("1400-light-overview-all-real");
  await js(`pickBackbone(${JSON.stringify(bbid)}); true`);
  await until(`!!document.querySelector("#ovm-hero") && !!document.getElementById("c-traffic").offsetParent`, "the hero and graphs of the other backbone", 40000);
  check(await js(`document.querySelector("#ovm-hero").textContent.includes("packets per minute") && !!document.querySelector("#ovm-keys .ds-row")`), "one other backbone: hero, key numbers and graphs from real answers");
  await shot("1400-light-overview-one-real");
  await js(`pickBackbone("local"); location.hash = "backbones"; true`); await sleep(500);

  console.log("The seen side: let a hub see this server");
  await seenOwner.reauth();
  await cdp("Page.navigate", { url: seenUrl + "/#backbones" });
  await until(`!!document.querySelector('#bb-seen button[id^="bb-hub-"]')`, "the list of hubs on the seen backbone", 20000);
  check(await js(`document.getElementById("bb-seen").textContent.includes("Read only")`), "the connected hub is listed as Read only");
  check(await js(`document.getElementById("bb-seen").getBoundingClientRect().height > 100`), "the list of hubs is visible");
  await click("#bb-allow");
  await until(`!!document.querySelector("#bb-allow-guide[open]")`, "the guide");
  await shot("1400-light-allow-1");
  await click("#bb-a-next");
  await until(`!!document.getElementById("bb-a-host")`, "step 2");
  await typeInto("#bb-a-name", "seen-two"); await typeInto("#bb-a-host", "localhost");
  await click("#bb-a-next"); await answerCode(seenOwner);
  await until(`!!document.getElementById("bb-a-code")`, "the code");
  const shown = await js(`document.getElementById("bb-a-code").value`);
  check(/^MHUB1;localhost;\d+;[0-9a-f]{32};[0-9a-f]{64};[0-9a-f]{32};seen-two$/.test(shown), "the guide shows the pairing code");
  check(await js(`!!document.querySelector("#bb-a-qr svg")`), "and a QR code of it");
  await shot("1400-light-allow-code");
  await view(360, 740); await sleep(300); await shot("360-light-allow-code");
  check(await js(`(() => { const d = document.getElementById("bb-allow-guide"); return d.scrollWidth <= d.clientWidth + 1; })()`), "the guide has no sideways scroll at 360 px");
  await theme("dark"); await sleep(300); await shot("360-dark-allow-code"); await theme("light"); await view(1400, 900);
  await click("#bb-a-next");
  await until(`!document.querySelector("#bb-allow-guide[open]") && !!document.getElementById("bb-code-cancel")`, "the waiting code");
  check(await js(`!document.body.innerHTML.includes(${JSON.stringify(shown.split(";")[3])})`), "after closing, the secret is nowhere in the page");
  await click("#bb-code-cancel");
  await until(`!document.getElementById("bb-code-cancel")`, "the code cancelled");
  check((await seenOwner.call("GET", "/api/backbones/hubs")).json.pending === null, "no code is waiting after cancel");
  await click('#bb-seen button[id^="bb-hub-"]');
  await until(`!!document.getElementById("bb-ceiling")`, "the hub's details");
  await click("#bb-ceiling");
  await until(`!!document.querySelector("#bb-ceil[open]")`, "the ceiling picker");
  check(await js(`document.querySelectorAll('#bb-ceil input[name="bb-level"]').length === 5`), "five levels");
  await click('#bb-ceil input[value="settings"]');
  await until(`!!document.querySelector('#bb-ceil [data-seg="1d"]')`, "the durations");
  check(await js(`document.querySelector('#bb-ceil [data-seg="1h"]').getAttribute("aria-selected") === "true" && document.getElementById("bb-c-save").classList.contains("danger")`), "1 hour is preselected and raising has a red button");
  await click('#bb-ceil [data-seg="1d"]');
  await shot("1400-light-ceiling");
  await view(360, 740); await sleep(300); await shot("360-light-ceiling");
  check(await js(`(() => { const d = document.getElementById("bb-ceil"), r = document.getElementById("bb-c-save").getBoundingClientRect(); d.scrollTop = d.scrollHeight; const r2 = document.getElementById("bb-c-save").getBoundingClientRect(); return d.scrollWidth <= d.clientWidth + 1 && r2.bottom <= innerHeight + 1; })()`), "the picker fits 360 px and its button can be reached");
  await theme("dark"); await sleep(300); await shot("360-dark-ceiling"); await theme("light"); await view(1400, 900);
  await click("#bb-c-save"); await answerCode(seenOwner);
  await until(`!document.querySelector("#bb-ceil[open]") && document.getElementById("bb-hub-detail")?.textContent.includes("then read only")`, "the raised ceiling");
  const raised = (await seenOwner.call("GET", "/api/backbones/hubs")).json.hubs.find((h) => h.state === "active");
  check(raised.effectiveCeiling === "settings" && raised.until - Date.now() / 1000 > 80000, "the server has ceiling settings for one day");
  await shot("1400-light-seen");
  await theme("dark"); await sleep(300); await shot("1400-dark-seen"); await view(360, 740); await sleep(300); await shot("360-dark-seen");
  check(await js(`document.documentElement.scrollWidth <= innerWidth + 1`), "no sideways scroll on the seen side at 360 px");
  await theme("light"); await sleep(300); await shot("360-light-seen");
  // Danish
  await js(`localStorage.setItem("maarse:lang", "da"); true`);
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang','da'); } catch {} true" });
  await cdp("Page.reload");
  await until(`!!document.querySelector('#bb-seen button[id^="bb-hub-"]')`, "the Danish page", 20000);
  await shot("360-light-da-seen");
  check(await js(`document.documentElement.scrollWidth <= innerWidth + 1`), "no sideways scroll in Danish at 360 px");
  await click('#bb-seen button[id^="bb-hub-"]'); await click("#bb-ceiling"); await sleep(300); await shot("360-light-da-ceiling"); await js(`document.getElementById("bb-ceil").close(); true`);
  await click("#bb-allow"); await sleep(300); await shot("360-light-da-allow"); await js(`document.getElementById("bb-allow-guide").close(); true`);
  await view(1400, 900); await sleep(300); await shot("1400-light-da-seen");
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang','en'); } catch {} true" });
  await cdp("Page.reload");
  await until(`!!document.querySelector('#bb-seen button[id^="bb-hub-"]')`, "the English page again", 20000);
  await click('#bb-seen button[id^="bb-hub-"]');
  await click("#bb-revoke");
  await until(`!!document.querySelector("#ds-confirm[open]")`, "the revoke dialog");
  check(await js(`document.querySelector("#ds-confirm-yes").classList.contains("danger")`), "revoke asks with a red button");
  await shot("1400-light-revoke");
  await click("#ds-confirm-yes"); await answerCode(seenOwner);
  await until(`!document.querySelector('#bb-seen button[id^="bb-hub-"]')`, "the hub gone from the list");
  check((await seenOwner.call("GET", "/api/backbones/hubs")).json.hubs.every((h) => h.state === "revoked"), "the server has the hub as revoked");

  console.log("Honest state when the backbone stops letting this hub see it");
  await cdp("Page.navigate", { url: proxyUrl + "/#backbones" });
  await until(`!!document.getElementById("bb-retry")`, "the hub page again", 20000);
  await click("#bb-retry");
  await until(`document.getElementById("bb-root").textContent.includes("Access withdrawn")`, "the state Access withdrawn", 20000);
  check(await js(`document.getElementById("bb-detail").textContent.includes("has stopped letting this hub see it")`), "the sentence names the backbone and says it stopped letting this hub see it");
  await shot("1400-light-revoked");

  console.log("Disconnect");
  await click("#bb-disconnect");
  await until(`!!document.querySelector("#ds-confirm[open]")`, "the disconnect dialog");
  check(await js(`document.querySelector("#ds-confirm-yes").classList.contains("danger") && document.querySelector("#ds-confirm").textContent.includes("is deleted")`), "the confirm is red and names the consequence");
  await shot("1400-light-disconnect");
  await click("#ds-confirm-yes");
  await answerCode();
  await until(`document.querySelectorAll("#ds-bb-pop [data-pick]").length === 0`, "the picker back to one entry");
  check(await js(`document.getElementById("bb-root").textContent.includes("No other backbone is connected")`), "the page is empty again");
  const after = await hubOwner.call("GET", "/api/connected/backbones");
  check(after.json.backbones.length === 0, "the API lists nothing after the disconnect");
  const audit = await hubOwner.call("GET", "/api/audit?limit=50");
  const text = JSON.stringify(audit.json || {});
  check(["hub.connect", "hub.rename", "hub.disconnect"].every((a) => text.includes(a)), "the audit log has connect, rename and disconnect");
  check(!text.includes(code.split(";")[3]), "the pairing secret is not in the audit log");
  check(errors.length === 0, "no script error in the page" + (errors.length ? ": " + String(errors[0]).slice(0, 200) : ""));
} finally {
  try { ws?.close(); } catch {}
  proc.kill();
  proxy.close();
  seenProxy.close();
}
console.log(failed ? "FAILED" : "PASSED");
process.exit(failed ? 1 : 0);
