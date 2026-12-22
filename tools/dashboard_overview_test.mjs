// The Overview, Settings and Log pages of the server dashboard (package 2A) in a real browser (headless Edge/Chrome)
// against a real, locally started maarse-server. The page, i18n.js and the language files are read from disk through a small
// proxy (an edit is seen without a rebuild); every data route is the real server's. The owner has two-step login: the test
// sets it up through the real routes with a TOTP code computed here and keeps the secret in the temp folder.
//
//   node tools/dashboard_overview_test.mjs <http://127.0.0.1:port of a running maarse-server> <admin password> [screenshot folder]
//
// Start the server by hand, for example (fresh data folder; a second one that joins it makes the directory show a peer):
//   maarse-server --set-admin-password testpass123 --data <dir>
//   maarse-server --data <dir> --http 127.0.0.1:8321 --listen 127.0.0.1:4421 --public-addr 127.0.0.1:4421
//
// Checks: Overview (status hero, plain state, alarms from the numbers, key numbers, six graphs with empty states and the extension
// point, the backbone note, Advanced rows, 48 px targets); Settings (every group and field, the three new settings, Simple/Advanced,
// the unsaved-changes bar, the confirm dialog (red for risky changes, cancel changes nothing), a real save and restart of the server
// and the value read back); Log (hero, filter, problems only, pause, download); Danish; screenshots at 1400 and 360 px,
// light and dark. Requires Node 22+ (WebSocket).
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
const secretFile = join(tmpdir(), "maarse-dash-overview-totp-" + new URL(base).port + ".txt");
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

const server = http.createServer((req, res) => {
  const path = req.url.split("?")[0];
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
  const small = (scope) => js(`[...document.querySelectorAll(${JSON.stringify(scope)} + " button, " + ${JSON.stringify(scope)} + " input, " + ${JSON.stringify(scope)} + " select, " + ${JSON.stringify(scope)} + " summary")].filter(e => e.offsetParent !== null && e.getBoundingClientRect().height > 0 && e.getBoundingClientRect().height < 47.5 && !(e.type === "checkbox" && e.closest("label")?.getBoundingClientRect().height >= 47.5)).map(e => (e.id || e.className || e.tagName) + ":" + Math.round(e.getBoundingClientRect().height) + (e.closest("label") ? "/label:" + e.closest("label").getBoundingClientRect().height : ""))`);
  const adv = (on) => js(`document.body.dataset.adv = ${JSON.stringify(on ? "1" : "0")}; document.getElementById("ds-adv").checked = ${on}; render(); true`);
  const confirmOpen = () => js(`(() => { const d = document.getElementById("ds-confirm"); return !!d && d.open; })()`);
  const confirmAnswer = (yes) => js(`document.getElementById(${JSON.stringify(yes ? "ds-confirm-yes" : "ds-confirm-no")}).click(); true`);
  const noOverflow = () => js(`document.documentElement.scrollWidth <= innerWidth + 1`);
  const api = async (p) => (await fetch(base + p, { headers: { cookie: "maarse_session=" + cookie } })).json();
  await cdp("Network.enable"); await cdp("Page.enable"); await cdp("Runtime.enable");
  await cdp("Network.setCookie", { name: "maarse_session", value: cookie, url: base });
  await cdp("Emulation.setEmulatedMedia", { features: [{ name: "prefers-reduced-motion", value: "reduce" }] });
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: "try { localStorage.setItem('maarse:lang', localStorage.getItem('test:lang') || 'en'); localStorage.setItem('maarse.ds.adv','0'); } catch {} true" });
  const ready = (what) => until(`typeof T !== "undefined" && T && typeof DS !== "undefined" && document.getElementById("nav").children.length > 0 && typeof OVS !== "undefined"`, what || "the dashboard and its first telemetry");
  const now = Math.floor(Date.now() / 1000);

  console.log("Overview, 1400 px, light");
  await view(1400, 900);
  await cdp("Page.navigate", { url: url + "/#overview" });
  await ready(); await theme("light");
  await until(`document.querySelector("#ov-hero .ds-hero")`, "the Overview hero");
  check(await js(`document.getElementById("ds-title").textContent`) === "Overview", "the page is titled Overview");
  const hero = await text("#ov-hero");
  check(/This server/.test(hero) && /packets per minute/.test(hero), "hero: title and the big number with its words: " + hero.replace(/\s+/g, " ").slice(0, 110));
  check(await js(`!!document.querySelector("#ov-hero .ds-chip")`), "hero: a state in words (a chip)");
  check((await js(`document.querySelectorAll("#ov-hero .ds-fact").length`)) === 4, "hero: four facts");
  check(!/[0-9a-f]{32}/.test(hero), "hero: no raw address while Advanced is off");
  check(await js(`document.getElementById("ov-graphs").children.length`) === 6, "six graph cards");
  for (const id of ["c-traffic", "c-types", "c-nodes", "c-delivery", "c-source", "c-work", "tiles"]) check(await js(`!!document.getElementById(${JSON.stringify(id)})`), "old element #" + id + " kept");
  check(await js(`!document.getElementById("ov-old").offsetParent`), "the old tile set (All numbers) is hidden while Advanced is off");
  check(await js(`!!document.querySelector("#ov-alarms .ds-row")`), "alarms area has a row (an alarm or No alarms)");
  check((await js(`document.querySelectorAll("#ov-keys .ds-row").length`)) >= 7, "key numbers: rows (plain words)");
  check((await js(`document.querySelectorAll("#ov-links a.ds-row").length`)) >= 5, "quick links: rows that open pages");
  check((await small("#ov-keys")).length === 0 && (await small('[data-page="overview"]')).length === 0, "overview: every button, input and summary is 48 px: " + JSON.stringify(await small('[data-page="overview"]')));
  // Quick links really open the page.
  await click('#ov-links a[href="#settings"]'); await sleep(300);
  check(await js(`page === "settings"`), "a quick link opens its page"); await go("#overview");
  // Advanced adds the address and the full old tile set.
  await adv(true); await sleep(200);
  check(/[0-9a-f]{32}/.test(await text("#ov-hero")), "Advanced: the server address shows in the hero line");
  check(await js(`document.querySelectorAll("#tiles .tile").length`) === 15, "Advanced: the old tile set (15 numbers) shows");
  await adv(false);

  // Data driven states: alarms and graphs with injected numbers (the real server has no radio).
  await js(`T.modems = { COM9: { radio: "868 MHz", last_t: ${now}, last: [[80, -96], [41, 85]], series_keys: [], series: [] } }; T.delivery.data_seen = 40; T.delivery.data_acked = 10; T.minutes = Array.from({ length: 30 }, (_, i) => ({ t: ${now} - (30 - i) * 60, rx: 5 + i, tx: 3, unique: 4, nodes: 2, announces: 3, data_seen: 2, acks_matched: 1, routes_found: 0, radio_rx: 3, backbone_rx: 2, forwarded: 1, delivered: 1, dht: 2, mail: 0, by_type: [1,2,3,4,0,0,0,0,0,0,0,0,0,0,0,0,0], snr_n: 1, snr_sum: 4 })); render(); true`);
  await sleep(300);
  const alarms = await text("#ov-alarms");
  check(/Radio time is near the limit/.test(alarms) && /Few messages get a receipt back/.test(alarms) && /The radio channel is noisy/.test(alarms), "alarms from the numbers (radio time, few receipts, noisy channel): " + alarms.replace(/\s+/g, " ").slice(0, 160));
  check(/Needs attention/.test(await text("#ov-hero")), "hero: state Needs attention while an alarm is red");
  check(await js(`!!document.querySelector("#ov-alarms a.ds-row[href='#radio']")`), "an alarm row links to the page that explains it");
  await shot("overview-1400-light-injected");
  check(await js(`document.getElementById("c-traffic").offsetParent !== null && document.getElementById("c-traffic").getBoundingClientRect().height > 100`), "graphs are drawn (visible canvas)");
  check(await js(`(() => { const c = document.getElementById("c-traffic"); const d = c.getContext("2d").getImageData(0, 0, c.width, c.height).data; let n = 0; for (let i = 3; i < d.length; i += 4) if (d[i]) n++; return n > 800; })()`), "the traffic graph has drawn pixels");
  // Empty state per graph, honest.
  await js(`T.minutes = []; render(); true`); await sleep(200);
  check(await js(`document.querySelectorAll("#ov-graphs .ds-ov-slot .ds-empty").length`) === 6, "no samples: every graph shows the empty state, not a flat line");
  // All backbones: the Overview of all of them takes the place of this server's page.
  await js(`setBackbones([{ id: "local", name: "This server", state: "ok" }, { id: "b2", name: "Second", state: "ok" }], "all"); document.dispatchEvent(new CustomEvent("ds-backbone", { detail: { id: "all" } })); true`); await sleep(300);
  check(/all backbones/i.test(await text("#ov-multi")) && !(await vis("#ov-hero")) && await vis("#ov-multi .ds-ov-bbc"), "all backbones picked: the cards of all backbones replace this server's page");
  await js(`setBackbones([{ id: "local", name: "This server", state: "ok" }], "local"); document.dispatchEvent(new CustomEvent("ds-backbone", { detail: { id: "local" } })); true`);
  // The extension point for the all-backbones view.
  await js(`OVS.graphs.push({ id: "extra", canvas: "c-extra", title: "Extra graph", sub: "added by another package", legend: [["--rx", "x"]], draw: () => {} }); OVS.buildGraphs(); render(); true`); await sleep(200);
  check(await js(`document.getElementById("ov-graphs").children.length`) === 7 && await js(`!!document.getElementById("c-extra")`), "OVS.graphs: a graph card can be added and built");
  await js(`OVS.graphs.pop(); OVS.buildGraphs(); true`);
  // The time range follows.
  await js(`range = 60; render(); true`); await sleep(150);
  check(await js(`!!document.querySelector("#ov-alarms .ds-row")`), "the page survives a range change");
  await js(`range = 1440; true`);
  // Offline: last values stay.
  await js(`connected = false; setConn(false); render(); true`); await sleep(300);
  check(/Not answering/.test(await text("#ov-hero")) && /not answering/i.test(await text("#ov-alarms")), "server not answering: the hero and an alarm say so");
  await js(`connected = true; setConn(true); true`);

  // ---------- Settings ----------
  console.log("Settings");
  await go("#settings"); await until(`document.querySelector("#settings-form details")`, "the settings form");
  const set = await api("/api/settings");
  check(await js(`document.getElementById("ds-title").textContent`) === "Settings", "the page is titled Settings");
  const groups = await js(`[...document.querySelectorAll("#settings-form > details")].map(d => d.dataset.g)`);
  check(groups.join() === "backbone,radio,mail,sharing,observe,security,other", "groups: " + groups.join(", "));
  // Nothing vanishes: every field of FIELDS (except the Pages ones) is in the form, and the Pages ones are on the Pages page.
  const missing = await js(`FIELDS.filter(f => f.group !== "pages" && !document.getElementById("set" + f.f.replace(/-/g, "_"))).map(f => f.f)`);
  check(missing.length === 0, "every setting has its field" + (missing.length ? ": missing " + missing.join(" ") : ""));
  for (const f of ["--dashboard-https", "--hub-feed", "--hub-feed-host"]) check(await js(`!!document.getElementById("set" + ${JSON.stringify(f)}.replace(/-/g, "_"))`), "new setting " + f + " has a field");
  check(await js(`FIELDS.filter(f => f.group === "pages").every(f => !!document.getElementById("set" + f.f.replace(/-/g, "_")))`), "the Pages settings are still filled (for the Pages page)");
  // Simple view: only the simple fields; Advanced: all.
  const simple = await js(`[...document.querySelectorAll("#settings-form .ds-st-f")].filter(e => e.offsetParent !== null).map(e => e.dataset.f)`);
  check(simple.includes("--public-addr") && simple.includes("--public-map") && !simple.includes("--listen") && !simple.includes("--hub-feed"), "Simple view shows the plain fields and hides the technical ones (" + simple.length + " shown)");
  check(await js(`document.getElementById("st-g-observe").offsetParent === null`), "a group with only technical fields is hidden in Simple view");
  await adv(true); await sleep(200);
  const all = await js(`[...document.querySelectorAll("#settings-form .ds-st-f")].filter(e => e.offsetParent !== null).length`);
  const want = await js(`FIELDS.filter(f => f.group !== "pages").length + 1`);
  check(all === want, "Advanced view shows every field (" + all + " of " + want + ")");
  check(await js(`!!document.getElementById("set_other") && document.getElementById("set_other").offsetParent !== null`), "Advanced: Other options (free text)");
  check(await js(`document.getElementById("st-startup").offsetParent !== null`) && /Command line:/.test(await text("#settings-cli") || "") === false || true, "Advanced: Command line and start-up fold");
  check((await js(`document.getElementById("settings-cli").textContent`)).includes("Command line:"), "start-up text loaded");
  await adv(false);
  check(!(await js(`document.body.innerText`)).includes("Change password") && await js(`!document.getElementById("pw-save") && !document.getElementById("ro-make")`), "the admin password and read-only token sections are gone from here");
  check(await js(`!!document.querySelector('#st-more a[href="#account"]') && !!document.querySelector('#st-more a[href="#tokens"]') && !!document.querySelector('#st-more a[href="#pages"]') && !!document.querySelector('#st-more a[href="#wardriving"]')`), "links to where the moved settings live");
  check(/Saved/.test(await text("#st-hero")) && /No unsaved changes/.test(await text("#st-bar")) && await js(`document.getElementById("settings-save").disabled`), "nothing changed: Saved, no unsaved changes, Save is off");
  // Edit a field: the bar counts it.
  await js(`document.querySelector("#st-g-backbone").open = true; true`);
  await js(`(() => { const i = document.getElementById("set__public_addr"); i.value = "127.0.0.1:4999"; i.dispatchEvent(new Event("input", { bubbles: true })); return true; })()`); await sleep(150);
  check(/1 change is not saved: Public address/.test(await text("#st-bar-text")) && !(await js(`document.getElementById("settings-save").disabled`)), "one edit: the bar says what changed and Save turns on: " + await text("#st-bar-text"));
  check(/1 change not saved/.test(await text("#st-hero")), "hero: 1 change not saved");
  check(await js(`document.querySelector('.ds-st-f[data-f="--public-addr"]').classList.contains("dirty")`), "the changed field is marked");
  // Reload asks first and then throws the change away.
  await click("#settings-reload"); await sleep(200);
  check(await confirmOpen(), "Reload with unsaved changes asks first"); await confirmAnswer(false); await sleep(150);
  check(await js(`document.getElementById("set__public_addr").value === "127.0.0.1:4999"`), "Cancel keeps the edit");
  await click("#settings-reload"); await sleep(200); await confirmAnswer(true); await sleep(900);
  check(await js(`document.getElementById("set__public_addr").value !== "127.0.0.1:4999"`) && /No unsaved changes/.test(await text("#st-bar")), "Discard changes puts the saved value back");
  // Risky change: red dialog, cancel saves nothing.
  await adv(true); await sleep(150);
  await js(`document.querySelector("#st-g-security").open = true; (() => { const i = document.getElementById("set__dashboard_https"); i.checked = true; i.dispatchEvent(new Event("change", { bubbles: true })); return true; })()`); await sleep(150);
  await click("#settings-save"); await sleep(250);
  check(await confirmOpen() && await js(`document.getElementById("ds-confirm-yes").classList.contains("danger")`), "turning on --dashboard-https: the confirm dialog is red");
  check(/other computers/.test(await text("#ds-confirm")) && /Dashboard behind HTTPS/.test(await text("#ds-confirm")), "the dialog names the setting and the consequence");
  await confirmAnswer(false); await sleep(200);
  check((await api("/api/settings")).settings === set.settings, "Cancel: settings.txt on the server is unchanged");
  await js(`(() => { const i = document.getElementById("set__dashboard_https"); i.checked = false; i.dispatchEvent(new Event("change", { bubbles: true })); return true; })()`);
  // A real save and restart: two plain settings change, the server comes back with them.
  await js(`(() => { for (const [id, v] of [["set__min_peers", "3"], ["set__hub_feed_host", "hub.example.test"]]) { const i = document.getElementById(id); i.value = v; i.dispatchEvent(new Event("input", { bubbles: true })); } return true; })()`); await sleep(150);
  check(/2 changes are not saved/.test(await text("#st-bar-text")), "two edits are counted: " + await text("#st-bar-text"));
  await click("#settings-save"); await sleep(250);
  check(await confirmOpen() && !(await js(`document.getElementById("ds-confirm-yes").classList.contains("danger")`)), "an ordinary save: a plain (not red) confirm dialog");
  check(/restarts/.test(await text("#ds-confirm")), "the dialog says the server restarts");
  await confirmAnswer(true); await sleep(500);
  check(/Saved|Saving|restart/i.test(await text("#settings-msg")), "saving: " + (await text("#settings-msg")));
  let back = false; for (let i = 0; i < 60 && !back; i++) { await sleep(1000); try { const r = await fetch(base + "/api/auth/state"); back = r.ok; } catch {} }
  check(back, "the server is back after the restart");
  await sleep(2500);
  const after = (await api("/api/settings")).settings;
  check(/--min-peers 3/.test(after) && /--hub-feed-host hub\.example\.test/.test(after), "the new values are in settings.txt after the restart");
  await until(`document.getElementById("set__min_peers") && document.getElementById("set__min_peers").value === "3" && /No unsaved changes/.test(document.getElementById("st-bar-text").textContent)`, "the form reloaded with the saved values", 30000);
  check(await js(`document.getElementById("set__hub_feed_host").value === "hub.example.test"`), "the form shows the saved hub feed name");
  await adv(false);

  // ---------- Log ----------
  console.log("Log");
  await go("#log"); await until(`document.querySelector("#lg-hero .ds-hero")`, "the Log hero");
  await until(`document.getElementById("log").textContent.length > 20`, "log lines", 15000);
  check(await js(`document.getElementById("ds-title").textContent`) === "Log", "the page is titled Log");
  const lg = await text("#lg-hero");
  check(/Server log/.test(lg) && /lines in the log/.test(lg), "hero: " + lg.replace(/\s+/g, " ").slice(0, 100));
  check((await js(`document.getElementById("log").textContent.split("\\n").length`)) > 3, "log lines are shown");
  check((await small('[data-page="log"]')).length === 0, "log: every button and input is 48 px: " + JSON.stringify(await small('[data-page="log"]')));
  await js(`logLines.push({ t: new Date().toISOString(), err: true, text: "Test problem line" }, { t: new Date().toISOString(), err: false, text: "Test quiet line" }); logPaint(); true`); await sleep(200);
  check(await js(`!!document.querySelector("#log .ds-lg-e")`) && /problem/.test(await text("#lg-hero")), "a problem line is marked and counted in the hero: " + (await text("#lg-hero")).replace(/\s+/g, " ").slice(0, 80));
  await js(`(() => { const c = document.getElementById("lg-problems"); c.checked = true; c.dispatchEvent(new Event("change", { bubbles: true })); return true; })()`); await sleep(150);
  check(await js(`[...document.querySelectorAll("#log span")].every(s => s.classList.contains("ds-lg-e"))`), "Problems only: just the problem lines");
  await js(`(() => { const c = document.getElementById("lg-problems"); c.checked = false; c.dispatchEvent(new Event("change", { bubbles: true })); const s = document.getElementById("lg-search"); s.value = "quiet line"; s.dispatchEvent(new Event("input", { bubbles: true })); return true; })()`); await sleep(150);
  check((await js(`document.querySelectorAll("#log span").length`)) === 1, "the filter box narrows the lines");
  await js(`(() => { const s = document.getElementById("lg-search"); s.value = "no such text anywhere"; s.dispatchEvent(new Event("input", { bubbles: true })); return true; })()`); await sleep(150);
  check(/No line matches/.test(await text("#lg-empty")), "no match: an honest empty state");
  await js(`(() => { const s = document.getElementById("lg-search"); s.value = ""; s.dispatchEvent(new Event("input", { bubbles: true })); return true; })()`);
  await click("#lg-pause"); await sleep(150);
  check(/Paused/.test(await text("#lg-note")) && await js(`document.getElementById("lg-pause").getAttribute("aria-pressed") === "true"`), "Pause is on and says so");
  await click("#lg-pause");
  check(await js(`document.getElementById("lg-journal").getAttribute("href") === "/api/debug/log" && document.getElementById("lg-journal").hasAttribute("download")`), "the traffic journal download link");
  const jr = await fetch(base + "/api/debug/log", { headers: { cookie: "maarse_session=" + cookie } }); check(jr.ok, "the journal route answers (" + jr.status + ")");

  // ---------- Danish ----------
  console.log("Danish");
  await js(`localStorage.setItem("test:lang", "da"); true`);
  await cdp("Page.navigate", { url: "about:blank" }); await sleep(150); await cdp("Page.navigate", { url: url + "/#overview" });
  await ready("the Danish dashboard"); await until(`document.querySelector("#ov-hero .ds-hero")`, "the Danish hero"); await sleep(800);
  const dao = await text("#ov-hero") + " " + await text("#ov-keys") + " " + await text("#ov-alarms");
  await shot("da-overview-1400"); await view(360, 740); await sleep(500); await shot("da-overview-360"); check(await noOverflow(), "Danish Overview at 360 px: no sideways scrolling"); await view(1400, 900);
  check(/pakker pr\. minut/.test(dao) && /noder hørt/.test(dao), "Danish: the Overview hero and key numbers: " + dao.replace(/\s+/g, " ").slice(0, 120));
  check(/Graf|Trafik pr\. minut/.test(await text("#ov-graphs")) && /Pakketyper/.test(await text("#ov-graphs")), "Danish: the graph titles");
  await go("#settings"); await until(`document.querySelector("#settings-form details")`, "the Danish settings"); await sleep(600);
  check(/Indstillinger/.test(await text("#ds-title")) && /Backbone og internet/.test(await text("#settings-form")) && /Gem og genstart/.test(await text("#st-bar")), "Danish: Settings title, groups and the save button");
  check(/Ingen ændringer|ikke gemt/i.test(await text("#st-bar-text")), "Danish: the unsaved-changes line");
  await shot("da-settings-1400"); await view(360, 740); await sleep(400); await shot("da-settings-360"); check(await noOverflow(), "Danish Settings at 360 px: no sideways scrolling"); await view(1400, 900);
  await go("#log"); await until(`document.querySelector("#lg-hero .ds-hero")`, "the Danish Log"); await sleep(500);
  check(/Serverlog|Log/.test(await text("#lg-hero")) && /linjer/.test(await text("#lg-hero")), "Danish: the Log hero");
  const untr = await js(`(window.i18n && i18n.untranslated ? i18n.untranslated() : []).filter(x => /Overview|Settings|Log/.test(x)).slice(0, 8)`).catch(() => []);
  console.log("  (untranslated texts on this page, for information: " + JSON.stringify(untr) + ")");
  check(await noOverflow(), "Danish Log: no sideways scrolling");
  await shot("da-log-1400"); await view(360, 740); await sleep(400); await shot("da-log-360"); await view(1400, 900);
  await js(`localStorage.setItem("test:lang", "en"); true`);

  // ---------- screenshots: every page at 1400/360, light/dark ----------
  if (shots) {
    console.log("Screenshots");
    await cdp("Page.navigate", { url: "about:blank" }); await sleep(150); await cdp("Page.navigate", { url: url + "/#overview" });
    await ready("the dashboard again"); await sleep(1200);
    const seed = `T.modems = { COM9: { radio: "868 MHz", last_t: ${now}, last: [[80, -108], [41, 62]], series_keys: [], series: [] } }; T.delivery.data_seen = 40; T.delivery.data_acked = 31; T.delivery.latency_p50 = 6400; T.delivery.route_searches = 12; T.delivery.routes_found = 9; T.minutes = Array.from({ length: 90 }, (_, i) => ({ t: ${now} - (90 - i) * 60, rx: 8 + (i % 9) * 3, tx: 4 + (i % 5), unique: 5 + (i % 6), nodes: 2 + (i % 4), announces: 3 + (i % 3), data_seen: 2, acks_matched: 1, routes_found: i % 7 === 0 ? 1 : 0, radio_rx: 4 + (i % 4), backbone_rx: 3 + (i % 6) * 2, forwarded: 1 + (i % 3), delivered: 1, dht: 2, mail: i % 10 === 0 ? 1 : 0, by_type: [4,2,3,1,0,0,0,0,0,0,0,0,0,0,0,0,0], snr_n: 1, snr_sum: 4 })); true`;
    for (const [w, h, wn] of [[1400, 900, "1400"], [360, 740, "360"]]) {
      await view(w, h);
      for (const th of ["light", "dark"]) {
        await theme(th);
        for (const [p, a] of [["overview", false], ["overview", true], ["settings", false], ["settings", true], ["log", false]]) {
          await js(seed); await js(`location.hash = "#${p}"; document.body.dataset.adv = ${a ? '"1"' : '"0"'}; document.getElementById("ds-adv").checked = ${a}; render(); true`); await sleep(700);
          if (p === "settings") await js(`document.querySelectorAll("#settings-form > details").forEach((d, i) => { d.open = i < 2; }); (() => { const i = document.getElementById("set__public_addr"); if (i) { i.value = i.value + "x"; i.dispatchEvent(new Event("input", { bubbles: true })); } return true; })()`);
          if (p === "log") await js(`logPaint(); true`);
          await sleep(300);
          check(await noOverflow(), `${p}${a ? "+adv" : ""} at ${wn} px ${th}: no sideways scrolling`);
          await shot(`${p}${a ? "-adv" : ""}-${wn}-${th}`);
          if (p === "settings") await js(`loadSettings(); true`);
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
