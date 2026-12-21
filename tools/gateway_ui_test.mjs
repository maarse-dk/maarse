// The dashboard's "Manage this gateway" block in a real browser (headless Edge/Chrome), against a running
// maarse-server that has a gateway connected (tools/fake_hybrid_gateway.py plays the hybrid gateway).
//
//   node tools/gateway_ui_test.mjs <http://127.0.0.1:port> <admin password> [screenshot folder]
//
// Checks: the block shows for a hybrid gateway, settings load and group saves work, the status is grouped,
// the terminal sends commands with history and masking, the audit log lists them, and at phone width nothing
// sticks out sideways and the terminal input stays on screen. Requires Node 22+ (WebSocket).
import { spawn } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const [base, password, shots] = process.argv.slice(2);
if (!base || !password) { console.error("Usage: node tools/gateway_ui_test.mjs <base url> <admin password> [screenshot folder]"); process.exit(2); }
const browser = [process.env.BROWSER, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome", "/usr/bin/microsoft-edge"].filter(Boolean).find((b) => existsSync(b));
if (!browser) { console.log("SKIPPED: no Edge/Chrome/Chromium found (set BROWSER=<path>)"); process.exit(0); }
if (shots) mkdirSync(shots, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let failed = false;
const ok = (m) => console.log("  OK  " + m);
const bad = (m) => { failed = true; console.log("  FAIL " + m); };
const check = (c, m) => (c ? ok(m) : bad(m));

const login = await fetch(base + "/login", { method: "POST", redirect: "manual", headers: { "Content-Type": "application/x-www-form-urlencoded" }, body: "password=" + encodeURIComponent(password) });
const cookie = (login.headers.get("set-cookie") || "").match(/maarse_session=([^;]+)/)?.[1];
if (!cookie) { console.error("login failed"); process.exit(1); }

const tmp = mkdtempSync(join(tmpdir(), "maarse-gwui-"));
const proc = spawn(browser, ["--headless=new", "--disable-gpu", "--no-first-run", "--remote-debugging-port=9411", "--user-data-dir=" + tmp, "about:blank"], { stdio: "ignore" });
let ws, id = 0; const pending = new Map();
try {
  for (let i = 0; i < 50; i++) { try { await fetch("http://127.0.0.1:9411/json/version"); break; } catch { await sleep(200); } }
  const made = await (await fetch("http://127.0.0.1:9411/json/new?about:blank", { method: "PUT" })).json();
  ws = new WebSocket(made.webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  ws.onmessage = (e) => { const m = JSON.parse(e.data); if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); } };
  const cdp = (method, params = {}) => new Promise((r) => { const n = ++id; pending.set(n, r); ws.send(JSON.stringify({ id: n, method, params })); });
  const js = async (expression) => { const r = await cdp("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true }); if (r.result.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 300)); return r.result.result.value; };
  const until = async (expression, what, ms = 15000) => { for (let t = 0; t < ms; t += 200) { if (await js(expression)) return true; await sleep(200); } bad("timeout waiting for " + what); return false; };
  const shot = async (name) => { if (!shots) return; const r = await cdp("Page.captureScreenshot", { format: "png" }); writeFileSync(join(shots, name + ".png"), Buffer.from(r.result.data, "base64")); };
  const view = (w, h) => cdp("Emulation.setDeviceMetricsOverride", { width: w, height: h, deviceScaleFactor: 1, mobile: w < 600 });
  const scrollTo = (sel) => js(`document.querySelector(${JSON.stringify(sel)}).scrollIntoView({block:"start"}); true`);

  await cdp("Network.enable");
  await cdp("Network.setCookie", { name: "maarse_session", value: cookie, url: base });
  await cdp("Page.enable");

  for (const [w, h, tag] of [[1400, 900, "desktop"], [390, 844, "phone"]]) {
    await view(w, h);
    await cdp("Page.navigate", { url: base + "/#meshcore" });
    await sleep(1200);
    await js("show('meshcore'); true");
    await until("!document.getElementById('hy-box').hidden", `${tag}: the management block shows`);
    check(await js("document.getElementById('hy-state').textContent.length > 0"), `${tag}: state text`);

    // settings
    await js("document.getElementById('hy-settings-details').open = true; true");
    await until("document.querySelectorAll('#hy-settings details.hy-set').length > 5", `${tag}: settings loaded`);
    await js("document.querySelector('#hy-settings details[data-g=\"mqtt1\"]').open = true; document.querySelector('#hy-settings details[data-g=\"wifi\"]').open = true; true");
    check(await js("!!document.querySelector('#hy-settings [data-k=\"mqtt1.server\"]') && document.querySelector('#hy-settings [data-k=\"mqtt1.server\"]').value.includes('meshview')"), `${tag}: mqtt1.server shows its value`);
    check(await js("document.querySelector('#hy-settings [data-k=\"wifi.pwd\"]').value === ''"), `${tag}: the Wi-Fi password is never filled in`);
    check(await js("document.querySelector('#hy-settings [data-k=\"tunnel.pair\"]').disabled"), `${tag}: a local-only setting is locked`);
    if (tag === "desktop") {
      await js("(()=>{const e=document.querySelector('#hy-settings [data-k=\"mqtt1.audience\"]'); e.value='mqtt.meshview.dk'; e.dispatchEvent(new Event('input',{bubbles:true})); const k=document.querySelector('#hy-settings [data-k=\"mqtt1.keepalive\"]'); k.value=String(100 + Math.floor(Math.random()*400)); k.dispatchEvent(new Event('input',{bubbles:true})); return true})()");
      check(await js("!document.querySelector('#hy-settings details[data-g=\"mqtt1\"] [data-save]').disabled"), "desktop: Save turns on when a field changes");
      await js("document.querySelector('#hy-settings details[data-g=\"mqtt1\"] [data-save]').click(); true");
      await until("document.getElementById('hy-settings-msg').className.includes('good')", "desktop: a group saves");
      console.log("      message: " + (await js("document.getElementById('hy-settings-msg').textContent")));
    }
    await scrollTo("#hy-box"); await sleep(300); await shot(`${tag}-settings`);
    await js("document.getElementById('hy-settings-details').open = false; true");

    // status
    await js("document.getElementById('hy-status-details').open = true; true");
    await until("document.querySelectorAll('#hy-status .hy-group').length >= 5", `${tag}: status groups`);
    check(await js("document.querySelectorAll('#hy-status .dot.ok').length > 3"), `${tag}: traffic lights shown`);
    check(await js("document.querySelectorAll('#hy-status .dot.warn, #hy-status .dot.bad').length >= 1"), `${tag}: a problem shows amber or red (broker 4 retries)`);
    check(await js("(()=>{const g=[...document.querySelectorAll('#hy-status .hy-group')].find(x=>x.querySelector('h4')?.textContent.includes('MQTT broker 4')); return !!g && /Secure connection \\(TLS\\)|Sikker forbindelse/.test(g.textContent) && g.textContent.includes('0x7F00') && g.textContent.includes('tls_-0x7F00')})()"), `${tag}: a failed broker shows the stage in words, the reason and the error code`);
    await scrollTo("#hy-status-details"); await sleep(300); await shot(`${tag}-status`);
    await js("document.getElementById('hy-status-details').open = false; true");

    // terminal
    await js("document.getElementById('hy-terminal-details').open = true; true");
    await js("document.querySelector('#hy-quick [data-cmd=\"ver\"]').click(); true");
    await until("document.getElementById('hy-out').textContent.includes('Fake MeshCore')", `${tag}: ver answered`);
    await until("!document.getElementById('hy-send').disabled", `${tag}: ready`);
    await js("(()=>{const c=document.getElementById('hy-cmd'); c.value='get radio'; c.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',bubbles:true})); return true})()");
    await until("document.getElementById('hy-out').textContent.includes('869.618')", `${tag}: get radio answered`);
    await until("!document.getElementById('hy-send').disabled", `${tag}: ready`);
    await js("(()=>{const c=document.getElementById('hy-cmd'); c.value='password hunter2'; c.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',bubbles:true})); return true})()");
    await until("document.getElementById('hy-out').textContent.includes('password ***')", `${tag}: a password is shown masked`);
    check(!(await js("document.getElementById('hy-out').textContent.includes('hunter2')")), `${tag}: the secret is not on screen`);
    await until("!document.getElementById('hy-send').disabled", `${tag}: ready`);
    await js("(()=>{const c=document.getElementById('hy-cmd'); c.value='erase'; c.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',bubbles:true})); return true})()");
    await until("document.getElementById('hy-out').textContent.includes('serial console')", `${tag}: a blocked command says why`);
    await until("!document.getElementById('hy-send').disabled", `${tag}: ready`);
    await js("(()=>{const c=document.getElementById('hy-cmd'); c.dispatchEvent(new KeyboardEvent('keydown',{key:'ArrowUp',bubbles:true})); return true})()");
    check(await js("document.getElementById('hy-cmd').value === 'erase'"), `${tag}: arrow up brings back the last command`);
    await js("document.getElementById('hy-templates').value = document.getElementById('hy-templates').options[1].value; document.getElementById('hy-templates').dispatchEvent(new Event('change')); true");
    check(await js("document.getElementById('hy-cmd').value.startsWith('set mqtt1.server wss://mqtt.meshview.dk')"), `${tag}: the meshview.dk template fills the input`);
    await scrollTo("#hy-terminal-details"); await sleep(300); await shot(`${tag}-terminal`);

    // audit log
    await js("document.getElementById('hy-audit-details').open = true; true");
    await until("document.querySelectorAll('#hy-audit tbody tr').length >= 3", `${tag}: audit rows`);
    check(!(await js("document.getElementById('hy-audit').textContent.includes('hunter2')")), `${tag}: the audit log has no secrets`);

    // layout
    const layout = await js(`(()=>{const de=document.documentElement; const inp=document.getElementById('hy-cmd').getBoundingClientRect(); return {over: de.scrollWidth - innerWidth, vw: innerWidth, inputRight: inp.right}})()`);
    check(layout.over <= 1, `${tag}: no sideways scrolling (overflow ${layout.over})`);
    check(layout.inputRight <= layout.vw, `${tag}: the terminal input is inside the screen`);
    await js("document.getElementById('hy-audit-details').open = false; true");
  }
} catch (e) { bad("exception: " + e.message); }
finally { try { ws?.close(); } catch {} proc.kill(); await sleep(300); try { rmSync(tmp, { recursive: true, force: true }); } catch {} }
console.log(failed ? "FAILED" : "all checks passed");
process.exit(failed ? 1 : 0);
