// Drives the web client's part of "one name per account" in a headless Edge/Chrome against two real hosts linked to one
// account: the question after two minutes, the 24-byte limit, device names, and the MeshCore name with its version.
// The test waits the two minutes the host waits before it asks, so it takes about three.
//
//   cargo build -p maarse-host
//   node tools/account_name_test.mjs target/debug/maarse-host[.exe]
import { spawn } from "node:child_process";
import { existsSync, mkdtempSync, readFileSync, rmSync } from "node:fs";
import { createServer, request as httpRequest } from "node:http";
import { connect } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";

const host = process.argv[2];
if (!host) { console.error("Usage: node tools/account_name_test.mjs <path to maarse-host>"); process.exit(2); }
const browser = [
  process.env.BROWSER,
  "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
  "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome", "/usr/bin/microsoft-edge",
].filter(Boolean).find((b) => existsSync(b));
if (!browser) { console.log("SKIPPED: no Edge/Chrome/Chromium found (set BROWSER=<path>)"); process.exit(0); }

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const tmp = mkdtempSync(join(tmpdir(), "maarse-name-"));
const procs = [];
let proxy, failed = false;
const check = (cond, good, detail = "") => { console.log((cond ? "  OK   " : "  FAIL ") + good + (cond ? "" : " " + detail)); if (!cond) failed = true; };

const start = (name, args) => procs.push(spawn(host, ["--data", join(tmp, name), "--no-browser", ...args], { stdio: "ignore" }));

// A plain client of a host, to link the two and to give them device names.
async function client(port) {
  let ws;
  for (let i = 0; i < 50 && !ws; i++) {
    const s = new WebSocket(`ws://127.0.0.1:${port}/ws`, { headers: { Origin: `http://127.0.0.1:${port}` } });
    s.binaryType = "arraybuffer";
    if (await new Promise((r) => { s.onopen = () => r(true); s.onerror = () => r(false); })) ws = s; else await sleep(200);
  }
  if (!ws) throw new Error("no host on port " + port);
  const frames = [];
  let buf = Buffer.alloc(0);
  ws.onmessage = (e) => {
    buf = Buffer.concat([buf, Buffer.from(e.data)]);
    while (buf.length >= 2 && buf.length >= 2 + buf.readUInt16LE(0)) { const n = buf.readUInt16LE(0); frames.push(buf.subarray(2, 2 + n)); buf = buf.subarray(2 + n); }
  };
  const send = (kind, ...parts) => { const body = Buffer.concat([Buffer.from([kind]), ...parts.map((p) => Buffer.from(p))]); const len = Buffer.alloc(2); len.writeUInt16LE(body.length); ws.send(Buffer.concat([len, body])); };
  const wait = async (pred, what, secs = 30) => {
    for (let i = 0; i < secs * 10; i++) { const k = frames.findIndex(pred); if (k >= 0) return frames.splice(k, 1)[0]; await sleep(100); }
    throw new Error("waited in vain for " + what);
  };
  send(0x01);
  const addr = (await wait((f) => f[0] === 0x81, "Info")).subarray(1, 17);
  return { send, wait, addr, hex: addr.toString("hex"), ws };
}

try {
  start("a", ["--http", "127.0.0.1:8396", "--listen", "127.0.0.1:4396"]);
  await sleep(800);
  start("b", ["--http", "127.0.0.1:8397", "--listen", "off", "--peer", "127.0.0.1:4396"]);
  const a = await client(8396), b = await client(8397);
  // An account without a name (version 0): A creates it unnamed, B brings a device name with it.
  b.send(0x24, "PocketBox");
  a.send(0x37, [1, 0, 1]);
  await a.wait((f) => f[0] === 0xb6 && f[1] === 2, "account");
  // A device name is refused while the account has no name (it would be what others see).
  a.send(0x37, [2, 0, 12], "DeskBox");
  await a.wait((f) => f[0] === 0x8f, "the refusal");
  b.send(0x37, [3, 0, 3]);
  await b.wait((f) => f[0] === 0xb6 && f[1] === 1, "B waiting");
  await sleep(2000);
  a.send(0x35, [4, 0], b.addr);
  await b.wait((f) => f[0] === 0xb6 && f[1] === 2, "B linked");
  const linkedAt = Date.now();

  const b_ = spawn(browser, ["--headless=new", "--remote-debugging-port=9496", `--user-data-dir=${join(tmp, "browser")}`, "--no-first-run", "--window-size=1280,900", "about:blank"], { stdio: "ignore" });
  procs.push(b_);
  let page;
  for (let i = 0; i < 30 && !page; i++) {
    await sleep(300);
    try { page = (await (await fetch("http://127.0.0.1:9496/json")).json()).find((t) => t.type === "page"); } catch {}
  }
  if (!page) throw new Error("could not control the browser");
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });

  // Serves the client and the Danish texts from the working tree, everything else from host A.
  const tree = (p) => readFileSync(new URL(p, import.meta.url));
  proxy = createServer((req, res) => {
    if (req.url === "/" || req.url === "/index.html") { res.writeHead(200, { "Content-Type": "text/html; charset=utf-8" }); return res.end(tree("../maarse-client/index.html")); }
    if (req.url.startsWith("/i18n/da.json")) { res.writeHead(200, { "Content-Type": "application/json" }); return res.end(tree("../i18n/da.json")); }
    const up = httpRequest({ host: "127.0.0.1", port: 8396, path: req.url, method: req.method, headers: req.headers }, (r) => { res.writeHead(r.statusCode, r.headers); r.pipe(res); });
    up.on("error", () => res.destroy());
    req.pipe(up);
  });
  proxy.on("upgrade", (req, socket, head) => {
    const up = connect(8396, "127.0.0.1", () => {
      up.write(`${req.method} ${req.url} HTTP/1.1\r\n` + Object.entries(req.headers).map(([k, v]) => `${k}: ${v}`).join("\r\n") + "\r\n\r\n");
      if (head?.length) up.write(head);
      up.pipe(socket); socket.pipe(up);
    });
    up.on("error", () => socket.destroy()); socket.on("error", () => up.destroy());
  });
  await new Promise((r) => proxy.listen(8398, "127.0.0.1", r));

  let id = 0;
  const waiting = new Map(), errors = [];
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.id && waiting.has(m.id)) { waiting.get(m.id)(m); waiting.delete(m.id); }
    if (m.method === "Runtime.exceptionThrown") { const d = m.params.exceptionDetails; errors.push(d.exception?.description || d.text); }
  };
  const cdp = (method, params = {}) => new Promise((r) => { const i = ++id; waiting.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });
  const ev = async (expr) => { const r = (await cdp("Runtime.evaluate", { expression: expr, awaitPromise: true, returnByValue: true })).result; if (r?.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description || r.exceptionDetails.text); return r?.result?.value; };
  const until = async (expr, secs) => { for (let i = 0; i < secs * 4; i++) { const v = await ev(expr); if (v) return v; await sleep(250); } return null; };
  // The newest dialog (the page holds others that are hidden).
  const dlg = `[...document.querySelectorAll(".dlg")].at(-1)`;
  const open = `[...document.querySelectorAll(".dlg h3")].some(h => h.textContent === "What should others call you?")`;
  const button = (text) => `[...${dlg}.querySelectorAll("button")].find(x => x.textContent === ${JSON.stringify(text)})`;

  await cdp("Runtime.enable");
  await cdp("Page.enable");
  // No first-start screens in the way; MeshCore requests are recorded instead of sent.
  await cdp("Page.addScriptToEvaluateOnNewDocument", { source: `localStorage.setItem("maarse:first-start-done","true");localStorage.setItem("maarse-account-asked","1");localStorage.setItem("maarse:lang","en");` });
  await cdp("Page.navigate", { url: "http://127.0.0.1:8398/" });
  await sleep(1500);
  check(await until("transport && transport.name === 'maarse-host'", 15), "the client connects to the host");
  await ev(`window.asked = []; mcAsk = p => asked.push(p); Object.defineProperty(mc, "link", { get: () => ({ state: 2, note: "" }), set() {} }); true`);

  check(await until("state.names && state.names.devices.length === 2 && state.names.devices.every(d => d.name)", 30), "the names event is read: both devices with their names", await ev("JSON.stringify(state.names)"));
  check(await ev("state.names.version === 0 && state.names.name === ''"), "no account name yet (version 0)");
  check(await ev(`label(${JSON.stringify(b.hex)}) === "PocketBox"`), "another own device is shown by its device name", await ev(`label(${JSON.stringify(b.hex)})`));
  check(await ev(`mcSyncName(); asked.filter(x => x.startsWith("set-name")).length === 0`), "no MeshCore name is sent at version 0");
  if (Date.now() - linkedAt < 100000) check(await ev("$('name-ask').hidden"), "the question is not shown at once");

  console.log("  ...  waiting for the two minutes the host waits before it asks");
  check(await until("!$('name-ask').hidden", 150), "the question is shown after two minutes");
  await ev("$('name-ask').click(); true");
  const deskName = await ev(`deviceName(state.me)`);   // the system's name: none can be set before the account has a name
  check(await ev(`${dlg}.querySelector("input").value === ${JSON.stringify(deskName)} && !!${button(deskName)} && !!${button("PocketBox")}`), "the field holds the main device's name, the others are buttons");
  await ev(`${button("Later")}.click(); true`);
  check(await ev(`$('name-ask').hidden && !${open}`), "Later hides the question");
  await ev("state.nameAskLater = false; renderNameAsk(); true");

  // "Name of this device" before the account has a name opens the question first.
  await ev("deviceNameDialog(() => { window.sentEarly = true; }, () => 9); true");
  check(await ev(`${open} && !window.sentEarly`), "a device name cannot be set before the account has a name: the question is asked");
  await ev("state.nameAskClose(); true");

  check(await ev(`sendName("å".repeat(13)) === false && sendName("   ") === false`), "26 bytes (13 times å) and an empty name are refused");

  // Danish at 360 px: the dialog and its buttons stay on the screen.
  await cdp("Emulation.setDeviceMetricsOverride", { width: 360, height: 700, deviceScaleFactor: 1, mobile: false });
  await ev(`I18N.setLanguage("da").then(() => true)`);
  await sleep(500);
  await ev("$('name-ask').click(); true");
  await sleep(500);
  check(await ev(`${dlg}.querySelector("h3").textContent === "Hvad skal andre kalde dig?" && !!${button("Brug dette navn")} && !!${button("Senere")}`), "the question is in Danish", await ev(`${dlg}.textContent`));
  check(await ev(`[...${dlg}.querySelectorAll("button, input")].every(x => { const r = x.getBoundingClientRect(); return r.left >= 0 && r.right <= 360 && r.bottom <= 700; })`), "at 360 px every button and the field are on the screen");
  await ev(`I18N.setLanguage("en").then(() => true)`);
  await sleep(300);
  // The dialog is opened afresh in English, for the next step to close it.
  await ev(`state.nameAskClose(); $('name-ask').click(); true`);
  await sleep(300);

  // Saved on the other device: the open question goes away here.
  b.send(0x24, "Måarse Turtle");
  check(await until(`state.names.version > 0 && $('name-ask').hidden && !${open}`, 30), "a name saved on another device removes the question and closes the dialog");
  check(await until(`state.myName === "Måarse Turtle"`, 10), "the name shown is the account's");
  check(await ev(`asked.length === 1 && asked[0] === "set-name:" + hex(enc.encode("Måarse Turtle")) + ":" + state.names.version`), "MeshCore gets the name with its version, once", await ev("JSON.stringify(asked)"));
  await ev("mcSyncName(); true");
  check(await ev("asked.length === 1"), "an unchanged name is not sent again");
  check(await ev(`label(${JSON.stringify(b.hex)}) === "PocketBox"`), "own devices keep their device names");
  // Profile: the devices by device name, and the dialog that names this one.
  await ev(`state.nameAskClose?.(); setView("profile"); true`);
  await sleep(500);
  const rows = await ev(`[...document.querySelectorAll(".pf-grp button.si")].map(x => x.textContent).join(" / ")`);
  check(rows.includes(deskName) && rows.includes("PocketBox") && rows.includes("This device"), "Profile lists the devices by device name", rows);
  await ev(`[...document.querySelectorAll(".pf-grp button.si")].find(x => x.textContent.includes(${JSON.stringify(deskName)})).click(); true`);
  await ev(`${button("Name of this device")}.click(); true`);
  await ev(`${dlg}.querySelector("input").value = "Desk two"; ${button("Save name")}.click(); true`);
  check(await until(`deviceName(state.me) === "Desk two"`, 10), "this device is renamed from its own sheet");
  check(await ev(`state.myName === "Måarse Turtle"`), "the account name is unchanged by that");
  // A mention of another own device uses the account name, never its private device name (it goes into the channel).
  check(await ev(`mentionName(${JSON.stringify(b.hex)}) === "Måarse Turtle"`), "another own device is mentioned by the account name", await ev(`mentionName(${JSON.stringify(b.hex)})`));
  check(!errors.length, "no script errors", errors.join(" | "));
} catch (e) {
  console.log("  FAIL " + e.message);
  failed = true;
} finally {
  proxy?.close();
  for (const p of procs) p.kill();
  await sleep(1000);
  try { rmSync(tmp, { recursive: true, force: true }); } catch {}
}
console.log(failed ? "FAILED" : "PASSED");
process.exit(failed ? 1 : 0);
