// The dashboard's MeshCore gateways page in a real browser (headless Edge/Chrome), against a running
// maarse-server that has a gateway connected (tools/fake_hybrid_gateway.py plays the hybrid gateway).
//
//   node tools/gateway_ui_test.mjs <http://127.0.0.1:port> <admin password> [screenshot folder]
//
// Widths: 1400, 390 and 360 px; every segment is checked for sideways scrolling and 48 px controls.
// Checks: the gateway list rows and the status hero, the segments (Overview, Radio, Firmware for a hybrid gateway,
// Advanced) with the arrow keys, at most one banner, the radio preset, the add guide and the confirm dialog (opened
// and cancelled, nothing is created or removed), then under Advanced: settings load and group saves work, the status
// is grouped, the terminal sends commands with history and masking, the audit log lists them. At phone width nothing
// sticks out sideways, the terminal input stays on screen and the page's controls are at least 48 px high.
// Plain modem mode: set MAARSE_GW_PLAIN=1 when the fake gateway runs with --plain. Then the Firmware segment must still be
// there, explain that a plain modem cannot be updated over the network, and have no buttons (no empty or disabled controls).
// An owner who already has two-step login (the lab script sets it up) needs the setup key in MAARSE_TOTP_SECRET.
// Requires Node 22+ (WebSocket).
import { spawn } from "node:child_process";
import { createHmac } from "node:crypto";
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
const plain = process.env.MAARSE_GW_PLAIN === "1";
const check = (c, m) => (c ? ok(m) : bad(m));

// Sign in as the owner. A fresh data folder asks for two-step login first: set it up through the real routes; an
// owner who has it needs the setup key. The confirmed code is fresh for ten minutes, which the dangerous actions on this page need.
const b32 = (str) => { let bits = ""; for (const c of str.replace(/[\s=]/g, "").toUpperCase()) bits += "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c).toString(2).padStart(5, "0"); const out = []; for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2)); return Buffer.from(out); };
const totp = (secret) => { const c = Buffer.alloc(8); c.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000))); const h = createHmac("sha1", b32(secret)).update(c).digest(); const o = h[19] & 15; return String((h.readUInt32BE(o) & 0x7fffffff) % 1000000).padStart(6, "0"); };
const post = async (path, body, ck) => { const r = await fetch(base + path, { method: "POST", headers: { "Content-Type": "application/json", ...(ck ? { cookie: "maarse_session=" + ck } : {}) }, body: JSON.stringify(body) }); let j = {}; try { j = await r.json(); } catch {} return { j, ck: (r.headers.get("set-cookie") || "").match(/maarse_session=([^;]+)/)?.[1] }; };
const first = await post("/api/auth/login", { login: "owner", password });
let cookie = first.ck;
if (first.j.step === "setup") {
  const begun = await post("/api/account/2fa/begin", {}, first.ck);
  cookie = (await post("/api/account/2fa/confirm", { code: totp(begun.j.secret) }, first.ck)).ck || first.ck;
} else if (first.j.step === "code") {
  const secret = process.env.MAARSE_TOTP_SECRET;
  if (!secret) { console.error("the owner has two-step login: set MAARSE_TOTP_SECRET to the setup key the lab printed, or use a fresh data folder"); process.exit(1); }
  await sleep(30000 - (Date.now() % 30000) + 500); // a code works once: the next one is certainly unused
  cookie = (await post("/api/auth/code", { ticket: first.j.ticket, code: totp(secret) })).ck;
}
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

  // Nothing sticks out sideways and every visible control is at least 48 px high, on each segment.
  const fits = async (tag, segment) => {
    await js(`mcShowTab(${JSON.stringify(segment)}); true`); await sleep(300);
    const over = await js("document.documentElement.scrollWidth - innerWidth");
    const small = await js(`(()=>{const out=[]; for (const e of document.querySelectorAll('[data-page=meshcore] button, [data-page=meshcore] select, [data-page=meshcore] input:not([type=checkbox]):not([type=radio]):not([type=file]), [data-page=meshcore] summary')) { const r=e.getBoundingClientRect(); if (r.width && r.height && r.height < 47.5) out.push((e.id||e.textContent.trim().slice(0,20))+':'+Math.round(r.height)); } return out})()`);
    check(over <= 1 && small.length === 0, `${tag}: ${segment} fits the width and its controls are 48 px${over > 1 ? " (overflow " + over + ")" : ""}${small.length ? " (" + small.slice(0, 8).join(", ") + ")" : ""}`);
    await js("scrollTo(0, 0); true"); await shot(`${tag}-${segment}`);
  };

  for (const [w, h, tag] of [[1400, 900, "desktop"], [390, 844, "phone"], [360, 740, "narrow"]]) {
    await view(w, h);
    await cdp("Page.navigate", { url: base + "/#meshcore" });
    await sleep(1200);
    await js("show('meshcore'); true");
    await until("document.querySelectorAll('#mc-gw-list [data-gw]').length >= 1", `${tag}: the gateway list has rows`);
    check(await js("document.querySelector('#mc-gw-list [data-gw][aria-current=\"true\"]') !== null"), `${tag}: the selected gateway row is marked`);
    check(await js("document.getElementById('mc-state-text').textContent.length > 0 && document.getElementById('mc-air-value').textContent.length > 0"), `${tag}: the status hero has a state and a radio time`);
    if (plain) {
      await until("typeof mcHybrid !== 'undefined' && mcHybrid === false", `${tag}: the plain modem is recognised`);
      check(await js("!document.getElementById('mc-tab-firmware').hidden"), `${tag}: a plain modem still has the Firmware segment`);
      await js("mcShowTab('firmware'); true");
      check(await js("!document.getElementById('mc-p-fwplain').hidden && document.getElementById('hy-fw-details').hidden"), `${tag}: the plain Firmware panel shows, the update panel does not`);
      check(await js("/over the network|over netværket/.test(document.getElementById('mc-fwp-chip').textContent)"), `${tag}: the status chip says it cannot be updated over the network`);
      check(await js("/hybrid/i.test(document.getElementById('mc-fwp-why').textContent) && document.getElementById('mc-fwp-how').querySelectorAll('li').length === 3"), `${tag}: the explanation and the three steps are shown`);
      check(await js("document.querySelectorAll('#mc-p-fwplain button').length === 0 && document.querySelector('#mc-p-fwplain a[href*=\"releases\"]') !== null"), `${tag}: no update buttons, only the release link`);
      check(await js("document.getElementById('hy-box').hidden"), `${tag}: no management block for a plain modem`);
      await js("document.getElementById('mc-fwp-how').open = true; true"); await sleep(200); await shot(`${tag}-fw-plain`);
      await js("document.documentElement.dataset.theme = 'light'; true"); await sleep(200); await shot(`${tag}-fw-plain-light`);
      await js("delete document.documentElement.dataset.theme; true");
      await js("document.getElementById('mc-fwp-how').open = false; mcShowTab('overview'); true");
      const lay = await js("document.documentElement.scrollWidth - innerWidth");
      check(lay <= 1, `${tag}: no sideways scrolling on the plain Firmware panel`);
      for (const segment of ["overview", "radio", "firmware", "advanced"]) await fits(tag, segment);
      await js("mcShowTab('overview'); true");
      continue;
    }
    check(await js("!document.getElementById('mc-tab-firmware').hidden"), `${tag}: the Firmware segment is always shown`);
    await js("mcShowTab('firmware'); true");
    check(await js("document.getElementById('mc-p-fwplain').hidden && !document.getElementById('hy-fw-details').hidden"), `${tag}: a hybrid gateway gets the update panel`);
    await sleep(500); await shot(`${tag}-fw-hybrid`);
    await js("document.documentElement.dataset.theme = 'light'; true"); await sleep(200); await shot(`${tag}-fw-hybrid-light`);
    await js("delete document.documentElement.dataset.theme; true");
    await js("mcShowTab('overview'); true");
    for (const segment of ["overview", "radio", "firmware", "advanced"]) await fits(tag, segment);
    // segments: click and arrow keys
    await js("mcShowTab('overview'); document.getElementById('mc-tab-overview').focus(); document.getElementById('mc-tabs').dispatchEvent(new KeyboardEvent('keydown',{key:'ArrowRight',bubbles:true})); true");
    check(await js("mcTab === 'radio' && !document.getElementById('mc-p-radio').hidden && document.getElementById('mc-p-overview').hidden && document.activeElement.id === 'mc-tab-radio'"), `${tag}: arrow right moves to Radio`);
    // radio preset: EU narrow fills the numbers and hides them, Own numbers shows them
    await js("document.getElementById('mc-r-own').click(); true");
    check(await js("!document.getElementById('mc-r-fields').hidden"), `${tag}: Own numbers shows the radio fields`);
    await js("document.getElementById('mc-r-eu').click(); true");
    check(await js("document.getElementById('mc-r-fields').hidden && document.getElementById('mc-r-freq').value === '869.618' && document.getElementById('mc-r-sf').value === '8' && document.getElementById('mc-r-cr').value === '8'"), `${tag}: EU narrow fills 869.618 / SF8 / 4/8`);
    await js("radioDirty = false; fillRadioForm(); true");
    // at most one banner at a time
    await js("document.getElementById('hy-trial').hidden = false; document.getElementById('hy-reboot').hidden = false; true");
    check(await js("getComputedStyle(document.getElementById('hy-trial')).display !== 'none' && getComputedStyle(document.getElementById('hy-reboot')).display === 'none'"), `${tag}: only one banner shows`);
    await js("document.getElementById('hy-trial').hidden = true; document.getElementById('hy-reboot').hidden = true; true");
    // the add guide opens at the name step and closes without creating anything
    const before = await js("gatewayList().length");
    await js("document.getElementById('mc-add').click(); true");
    check(await js("document.getElementById('mc-add-dlg').open && !document.querySelector('#mc-add-dlg [data-step=\"1\"]').hidden && document.getElementById('mc-add-count').textContent === '1/4'"), `${tag}: the add guide opens at step 1 of 4`);
    await js("document.getElementById('mc-add-next').click(); true"); await sleep(300);
    check(await js("document.getElementById('mc-add-msg').textContent.length > 0 && !document.querySelector('#mc-add-dlg [data-step=\"1\"]').hidden"), `${tag}: the guide asks for a name before it goes on`);
    await js("document.getElementById('mc-add-close').click(); true");
    check(await js(`!document.getElementById('mc-add-dlg').open && gatewayList().length === ${before}`), `${tag}: closing the guide creates nothing`);
    // a pairing code is a dangerous action: the guide asks for a fresh code (stepFetch), and says so when none was made
    const pairing = async (answers, codeGiven) => js(`(async()=>{ const real = window.fetch, realStep = PX.stepUp; let asked = 0, sent = 0; const answers = ${JSON.stringify(answers)};
      window.fetch = (u, o) => String(u).includes("/api/meshcore/gateway/pairing") ? Promise.resolve(new Response(JSON.stringify(answers[sent][1]), { status: answers[sent++][0] })) : real(u, o);
      PX.stepUp = async () => { asked++; return ${codeGiven}; };
      try { addOpen(gwId); await new Promise(r => setTimeout(r, 300));
        const out = { asked, sent, code: document.getElementById("mc-pair-code").value, msg: document.getElementById("mc-pair-msg").textContent, next: document.getElementById("mc-add-next").textContent };
        document.getElementById("mc-add-close").click(); return out;
      } finally { window.fetch = real; PX.stepUp = realStep; } })()`);
    const need = [403, { code: "step_up_required" }], made = [200, { code: "TESTCODE", expires: Math.floor(Date.now() / 1000) + 600 }];
    let p = await pairing([need, made], true);
    check(p.asked === 1 && p.sent === 2 && p.code === "TESTCODE", `${tag}: pairing asks for a fresh code and then makes the pairing code`);
    p = await pairing([need], false);
    check(p.asked === 1 && p.sent === 1 && p.code === "" && p.msg.length > 0 && /Make a new code|Lav en ny kode/.test(p.next), `${tag}: cancelling the fresh code says no code was made and offers to try again`);
    p = await pairing([[403, { code: "forbidden" }]], true);
    check(p.asked === 0 && p.code === "" && /terminal/i.test(p.msg), `${tag}: without the right the guide says who may pair`);
    // and once against the real server: the sign-in's code is fresh, so a real pairing code is made
    await js("addOpen(gwId); true");
    if (await until("document.getElementById('mc-pair-code').value.startsWith('MP1;')", `${tag}: the real server makes a pairing code`)) ok(`${tag}: the real server makes a pairing code`);
    await js("document.getElementById('mc-add-close').click(); true");
    // destructive: the first gateway has no remove button; the token dialog names the gateway and has a red verb
    if (await js("gwId === 'g1'")) check(await js("document.getElementById('mc-remove').hidden"), `${tag}: the first gateway cannot be removed`);
    await js("mcShowTab('advanced'); document.getElementById('mc-connect-details').open = true; document.getElementById('mc-newtoken-btn').click(); true"); await sleep(300);
    check(await js("document.getElementById('mc-confirm').open && document.getElementById('mc-confirm-title').textContent.includes(selectedGateway().name) && document.getElementById('mc-confirm-ok').classList.contains('mcx-red')"), `${tag}: the new-token dialog names the gateway and has the red verb`);
    const tokenBefore = await js("document.getElementById('mc-token').value");
    await js("document.getElementById('mc-confirm-cancel').click(); true"); await sleep(300);
    check(await js(`!document.getElementById('mc-confirm').open && document.getElementById('mc-token').value === ${JSON.stringify(tokenBefore)}`), `${tag}: Cancel keeps the token`);
    await js("document.getElementById('mc-connect-details').open = false; true");
    await until("!document.getElementById('hy-box').hidden", `${tag}: the management block shows under Advanced`);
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
    check(await js("(()=>{const g=[...document.querySelectorAll('#hy-status .hy-group')].find(x=>/MQTT[ -]broker 4/.test(x.querySelector('h4')?.textContent || '')); return !!g && /Secure connection \\(TLS\\)|Sikker forbindelse/.test(g.textContent) && g.textContent.includes('0x7F00') && g.textContent.includes('tls_-0x7F00')})()"), `${tag}: a failed broker shows the stage in words, the reason and the error code`);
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
    await until("document.getElementById('hy-out').textContent.match(/serial console|serielle konsol/) !== null", `${tag}: a blocked command says why`);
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
    const small = await js(`(()=>{const out=[]; for (const e of document.querySelectorAll('[data-page=meshcore] button, [data-page=meshcore] select, [data-page=meshcore] input:not([type=checkbox]):not([type=radio]):not([type=file]), [data-page=meshcore] summary')) { const r=e.getBoundingClientRect(); if (r.width && r.height && r.height < 47.5) out.push((e.id||e.textContent.trim().slice(0,20))+':'+Math.round(r.height)); } return out})()`);
    check(small.length === 0, `${tag}: every control on the page is at least 48 px high${small.length ? " (" + small.slice(0, 8).join(", ") + ")" : ""}`);
    await js("document.getElementById('hy-audit-details').open = false; true");
  }
} catch (e) { bad("exception: " + e.message); }
finally { try { ws?.close(); } catch {} proc.kill(); await sleep(300); try { rmSync(tmp, { recursive: true, force: true }); } catch {} }
console.log(failed ? "FAILED" : "all checks passed");
process.exit(failed ? 1 : 0);
