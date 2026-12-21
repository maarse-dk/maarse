// Reachability audit for the PC web client (maarse-client, also the phone web client).
// Opens pages and dialogs at several window sizes in headless Edge/Chrome and reports every
// interactive element that cannot be reached: outside the viewport after scrolling, clipped by
// overflow hidden, or covered by another element (elementFromPoint).
//
//   cargo build -p maarse-host
//   node tools/reach_check_web.mjs <path to maarse-host> [--out report.json] [--only text] [--size WxH[@zoom]]
//   node tools/reach_check_web.mjs <host> --eval "<js>" [--size 390x844]   (probe: run JS and print the result)
//
// Run a copy of the host from a scratch folder (the build folder is locked by the linker). Uses ports
// 8094/8095 (web), 4594 (peer link) and 9394 (browser) on 127.0.0.1, a fresh data folder and no serial
// ports. "1400x900@2" is browser zoom 200 percent (a 700x450 page). Requires Node 22+.
import { spawn } from "node:child_process";
import { existsSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const args = process.argv.slice(2);
const flag = (n) => { const i = args.indexOf(n); return i < 0 ? null : args[i + 1]; };
const valueArgs = new Set(["--out", "--only", "--size", "--eval"].map(flag).filter(Boolean));
const host = args.find((a) => !a.startsWith("--") && !valueArgs.has(a));
if (!host) { console.error("Usage: node tools/reach_check_web.mjs <path to maarse-host> [--out file.json] [--only text] [--size WxH[@zoom]] [--eval js]"); process.exit(2); }
const browser = [process.env.BROWSER, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome", "/usr/bin/microsoft-edge"].filter(Boolean).find((b) => existsSync(b));
if (!browser) { console.log("SKIPPED: no Edge/Chrome/Chromium found (set BROWSER=<path>)"); process.exit(0); }

const SIZES = ["360x640", "390x844", "412x915", "700x780", "1000x500", "1400x900", "1400x900@2", "700x780@2"];
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const tmp = mkdtempSync(join(tmpdir(), "maarse-reach-"));
const procs = [];
const start = (name, a) => { const p = spawn(host, ["--no-browser", "--no-observe", "--data", join(tmp, name), ...a], { stdio: "ignore" }); procs.push(p); return p; };
const DEBUG = 9394;

async function open(port) {
  const made = await (await fetch(`http://127.0.0.1:${DEBUG}/json/new?about:blank`, { method: "PUT" })).json();
  const ws = new WebSocket(made.webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  let id = 0;
  const waiting = new Map(), errors = [];
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.id && waiting.has(m.id)) { waiting.get(m.id)(m); waiting.delete(m.id); }
    if (m.method === "Runtime.exceptionThrown") errors.push(m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text);
  };
  const cdp = (method, params = {}) => new Promise((r) => { const i = ++id; waiting.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });
  const ev = async (expr) => { const r = (await cdp("Runtime.evaluate", { expression: expr, awaitPromise: true, returnByValue: true })).result; if (r?.exceptionDetails) return { __error: r.exceptionDetails.exception?.description || r.exceptionDetails.text }; return r?.result?.value; };
  const until = async (expr, what, secs = 15) => {
    for (let i = 0; i < secs * 5; i++) { const v = await ev(expr); if (v && !v.__error) return v; await sleep(200); }
    throw new Error(`waited in vain for ${what} (page: ${JSON.stringify(await ev("typeof transport + ' ' + typeof gm + ' ' + document.title + ' ' + document.body.innerText.slice(0, 120)"))})` + (errors.length ? ": " + errors.slice(0, 2).join(" | ").slice(0, 400) : ""));
  };
  await cdp("Runtime.enable"); await cdp("Page.enable");
  const size = async (spec) => {
    const [dims, z = "1"] = spec.split("@"); const [w, h] = dims.split("x").map(Number); const zoom = Number(z);
    await cdp("Emulation.setDeviceMetricsOverride", { width: Math.round(w / zoom), height: Math.round(h / zoom), deviceScaleFactor: zoom === 1 && w < 600 ? 2 : zoom, mobile: w < 600 && zoom === 1 });
  };
  const load = async () => {
    await cdp("Page.navigate", { url: `http://127.0.0.1:${port}/` });
    await sleep(1200);
    await until("typeof transport !== 'undefined' && transport && state.me && gm.ready", "the connection");
  };
  return { ev, until, load, size, errors, cdp };
}

// The check, run inside the page. Returns one entry per element that cannot be reached.
const CHECK = `(() => {
  const SEL = 'button, a[href], input:not([type=hidden]), select, textarea, summary, [role=button], [role=tab], [role=menuitem], [role=switch], [onclick], [tabindex]:not([tabindex="-1"])';
  const vw = document.documentElement.clientWidth, vh = innerHeight;
  const vis = (e) => { const cs = getComputedStyle(e); return cs.visibility !== "hidden" && cs.display !== "none" && e.getClientRects().length > 0; };
  const modals = [...document.querySelectorAll('.scrim:not([hidden]), .wz-ov, [aria-modal="true"]')].filter((m) => vis(m) && m.getBoundingClientRect().width > 0);
  const z = (m) => parseInt(getComputedStyle(m.closest('.scrim') || m).zIndex) || 0;
  modals.sort((a, b) => z(a) - z(b));
  const top = modals.length ? modals[modals.length - 1] : null;
  const ctx = document.getElementById("ctx");
  const root = ctx && !ctx.hidden && vis(ctx) ? ctx : top ? (top.closest('.scrim') || top) : document.body;
  const name = (e) => (e.getAttribute("aria-label") || e.title || e.textContent || e.value || e.placeholder || "").trim().replace(/\\s+/g, " ").slice(0, 40) || e.className.toString().slice(0, 30);
  const out = [], seen = new Set();
  // Content of a closed <details> is not shown (only its summary is).
  const ancestorsClosed = (e) => { for (let p = e.parentElement; p; p = p.parentElement) if (p.tagName === "DETAILS" && !p.open) { const sm = [...p.children].find((c) => c.tagName === "SUMMARY"); if (!(sm && sm.contains(e))) return true; } return false; };
  const ancestors = (e) => { const a = []; for (let p = e.parentElement; p; p = p.parentElement) a.push(p); return a; };
  const hiddenClip = (cs) => cs.overflowX === "hidden" || cs.overflowY === "hidden" || cs.overflowX === "clip" || cs.overflowY === "clip";
  const hitOk = (e, x, y) => { const h = document.elementFromPoint(x, y); return !!h && (e.contains(h) || h.contains(e) || (e.labels && [...e.labels].some((l) => l.contains(h))) || e.closest("label")?.contains(h)); };
  const visibleRect = (r) => { const l = Math.max(r.left, 0), t = Math.max(r.top, 0), rr = Math.min(r.right, vw), b = Math.min(r.bottom, vh); return { l, t, w: rr - l, h: b - t }; };
  const test = (e) => {
    const r = e.getBoundingClientRect(); const v = visibleRect(r);
    if (v.w < Math.min(r.width, 12) || v.h < Math.min(r.height, 12)) return "outside";
    let cl = v; for (const p of ancestors(e)) { const cs = getComputedStyle(p); if (cs.overflowX !== "visible" || cs.overflowY !== "visible") { const pr = p.getBoundingClientRect(); const l = Math.max(cl.l, pr.left), t = Math.max(cl.t, pr.top), rr = Math.min(cl.l + cl.w, pr.right), b = Math.min(cl.t + cl.h, pr.bottom); cl = { l, t, w: rr - l, h: b - t }; } }
    if (cl.w < Math.min(r.width, 12) || cl.h < Math.min(r.height, 12)) return "clipped";
    // Big surfaces (the map, a board) are fine if any part of them can be hit; controls are tested at their centre.
    const pts = cl.w > 100 && cl.h > 100 ? [0.5, 0.2, 0.8].flatMap((fx) => [0.5, 0.2, 0.8].map((fy) => [cl.l + cl.w * fx, cl.t + cl.h * fy])) : [[cl.l + cl.w / 2, cl.t + cl.h / 2]];
    return pts.some(([x, y]) => hitOk(e, x, y)) ? "ok" : "covered";
  };
  for (const e of root.querySelectorAll(SEL)) {
    if (seen.has(e) || !vis(e) || e.closest("[inert], [hidden], [aria-hidden=true]")) continue;
    const cs = getComputedStyle(e); if (cs.pointerEvents === "none" || parseFloat(cs.opacity) === 0) continue;
    const r0 = e.getBoundingClientRect(); if (r0.width < 2 || r0.height < 2) continue;
    if (e.type === "file") continue;
    if (ancestorsClosed(e)) continue;
    if (e.closest(".sr-only, .visually-hidden")) continue;
    seen.add(e);
    const anc = ancestors(e).map((p) => [p, p.scrollTop, p.scrollLeft, hiddenClip(getComputedStyle(p))]);
    let state = test(e);
    if (state !== "ok") {
      for (const mode of ["nearest", "center"]) {
        e.scrollIntoView({ block: mode, inline: mode }); state = test(e);
        const moved = anc.filter(([p, t, l, hid]) => hid && (p.scrollTop !== t || p.scrollLeft !== l));
        if (moved.length) { for (const [p, t, l] of anc) { p.scrollTop = t; p.scrollLeft = l; } if (state === "ok") state = "clipped"; }
        if (state === "ok") break;
      }
    }
    if (state !== "ok") { const r = e.getBoundingClientRect(); out.push({ kind: state, tag: e.tagName.toLowerCase(), name: name(e), rect: [Math.round(r.left), Math.round(r.top), Math.round(r.width), Math.round(r.height)], hit: state === "covered" ? (() => { const h = document.elementFromPoint(Math.min(Math.max(r.left + r.width / 2, 0), vw - 1), Math.min(Math.max(r.top + r.height / 2, 0), vh - 1)); return h ? h.tagName.toLowerCase() + "." + h.className.toString().slice(0, 30) : ""; })() : "" }); }
  }
  const hscroll = document.documentElement.scrollWidth > vw + 1;
  return { layer: root === ctx ? "menu" : top ? (top.className.toString().slice(0, 40) || top.tagName) : "page", viewport: [vw, vh], checked: seen.size, bad: out, hscroll };
})()`;

const closeAll = `(() => { document.querySelectorAll(".scrim:not([hidden])").forEach((s) => { if (s.id) s.hidden = true; else s.remove(); }); document.querySelectorAll(".wz-ov").forEach((s) => s.remove()); try { WZ.open = false; FS.open = false; GD.spec = null; ACR.open = false; } catch {} document.querySelectorAll("#ctx").forEach((c) => c.hidden = true); try { fsClose(); } catch {} })()`;
const tab = (t) => `(() => { document.querySelector('.rb[data-tab="${t}"]')?.click(); })()`;
const openChat = (peer) => `(() => { const peer = ${JSON.stringify(peer)}; if (!state.contacts.has(peer)) state.contacts.set(peer, { heard: true }); state.active = "dm:" + peer; markTab("chats"); setView("chat"); mobileSide(false); renderSide(); renderChat(); })()`;

// Plain scenarios: [name, async (p, ctx) => open it]. More are added by the discovery code below.
const scenarios = [];
const add = (name, setup) => scenarios.push({ name, setup });
for (const t of ["chats", "map", "explore", "settings"]) add("tab " + t, async (p) => { await p.ev(closeAll); await p.ev(tab(t)); });
add("chat open (message field)", async (p, c) => { await p.ev(closeAll); await p.ev(openChat(c.peer)); });
add("chat More menu", async (p, c) => { await p.ev(closeAll); await p.ev(openChat(c.peer)); await p.ev(`[...document.querySelectorAll('button[aria-label="More"]')].find((b) => b.getClientRects().length)?.click()`); });
add("new chat dialog", async (p) => { await p.ev(closeAll); await p.ev(tab("chats")); await p.ev(`(() => { const d = document.getElementById("dlg-new"); if (d) d.hidden = false; })()`); });
add("command palette", async (p) => { await p.ev(closeAll); await p.ev(`(() => { const d = document.getElementById("palette"); if (d) d.hidden = false; })()`); });
// Floating Record button on the map in its three states (no radio, ready, recording).
add("map record: no radio", async (p) => { await p.ev(closeAll); await p.ev(tab("map")); await p.ev(`(() => { try { wdStartPressed; } catch {} paintMapRecord(); })()`); });
add("map record: ready", async (p) => { await p.ev(closeAll); await p.ev(tab("map")); await p.ev(`(() => { window.__wc = wdCanDrive; window.__rs = radioState; wdCanDrive = () => true; radioState = () => ({ ok: true }); paintMapRecord(); })()`); });
add("map record: recording", async (p) => { await p.ev(closeAll); await p.ev(tab("map")); await p.ev(`(() => { wdCanDrive = () => true; radioState = () => ({ ok: true }); wd.active = true; wd.saved = 12; paintMapRecord(); })()`); });
add("map selected card", async (p, c) => { await p.ev(closeAll); await p.ev(`(() => { wd.active = false; try { wdCanDrive = window.__wc || wdCanDrive; radioState = window.__rs || radioState; } catch {} })()`); await p.ev(tab("map")); await p.ev(`(() => { const pt = mapPoints()[0]; if (pt) { state.mapSel = pt.id; paintMapCard(); paintMapPanel(); } })()`); });
// Every You page (and sub page) opened by name, plus the editors and designers.
for (const v of ["activity", "alerts", "announces", "backup", "bluetooth", "computer", "connect", "connections", "diag", "emergency", "experimental", "firmware", "group", "invite", "mcnodes", "meshcore", "myqr", "node", "notifs", "overview", "pages", "pagesettings", "profile", "radio", "radiohome", "remote", "sensors", "service", "shortcuts", "soundkind", "tones", "traffic", "verify", "wardriving", "sharepages"])
  add("view " + v, async (p) => { await p.ev(closeAll); await p.ev(`(() => { try { setView(${JSON.stringify(v)}); } catch (e) { return String(e); } })()`); });
add("edit dialog (long)", async (p) => { await p.ev(closeAll); await p.ev(`editDialog("A long dialog", ...Array.from({ length: 40 }, (_, i) => el("p", { textContent: "Line " + i })), el("div", { className: "row" }, el("button", { className: "primary", textContent: "Save" })))`); });
add("edit dialog with input", async (p) => { await p.ev(closeAll); await p.ev(`editDialog("Name", el("input", { placeholder: "Name" }), el("div", { className: "row" }, el("button", { className: "primary", textContent: "Save" })))`); });
add("question dialog", async (p) => { await p.ev(closeAll); await p.ev(`void uiDialog({ title: "Sure?", text: "This cannot be undone. ".repeat(20), ok: "Delete", danger: true })`); });
add("text dialog", async (p) => { await p.ev(closeAll); await p.ev(`void askText("Nickname", "Bo")`); });
add("sensor designer", async (p) => { await p.ev(closeAll); await p.ev(`snOpenDesigner(null, "blank")`); await sleep(600); });
add("pages editor", async (p) => { await p.ev(closeAll); await p.ev(`(() => { setView("sharepages"); try { spEdit("index.mu"); } catch (e) { return String(e); } })()`); await sleep(400); });
add("pages get started", async (p) => { await p.ev(closeAll); await p.ev(tab("explore")); await p.ev(`[...document.querySelectorAll("button")].find((b) => b.textContent.trim() === "Get started with Pages")?.click()`); });
for (const st of ["role", "link", "place", "region", "run", "done", "fail"]) add("wizard radio step " + st, async (p) => { await p.ev(closeAll); await p.ev(`(() => { try { wzOpen(); wzGo(${JSON.stringify(st)}); } catch (e) { return String(e); } })()`); await sleep(500); });
for (const st of ["welcome", "uname", "use", "share", "acct", "phrase", "radioask", "protect"]) add("first start " + st, async (p) => { await p.ev(closeAll); await p.ev(`(() => { try { FS.open = false; fsOpen(); fsGo(${JSON.stringify(st)}); } catch (e) { return String(e); } })()`); await sleep(400); });
for (const [g, n] of [["okGuide", 5], ["wdGuide", 5], ["spGuide", 4]]) for (let i = 0; i < n; i++) add(`guide ${g} step ${i + 1}`, async (p) => { await p.ev(closeAll); await p.ev(`(() => { try { GD.spec = null; ${g}(); gdGo(${i}); } catch (e) { return String(e); } })()`); await sleep(400); });
for (const extra of (process.env.REACH_EXTRA ? JSON.parse(process.env.REACH_EXTRA) : [])) add(extra[0], async (p) => { await p.ev(closeAll); await p.ev(extra[1]); });

const report = [];
let kinds = [], run, want, B;
try {
  start("a", ["--http", "127.0.0.1:8094", "--listen", "127.0.0.1:4594"]);
  await sleep(800);
  start("b", ["--http", "127.0.0.1:8095", "--listen", "off", "--peer", "127.0.0.1:4594"]);
  await sleep(1500);
  procs.push(spawn(browser, ["--headless=new", `--remote-debugging-port=${DEBUG}`, `--user-data-dir=${join(tmp, "browser")}`, "--no-first-run", "about:blank"], { stdio: "ignore" }));
  for (let i = 0; i < 40; i++) { await sleep(300); try { await fetch(`http://127.0.0.1:${DEBUG}/json`); break; } catch {} }
  const a = await open(8094), b = await open(8095);
  await a.size("1400x900"); await b.size("1400x900");
  await a.load(); await b.load();
  B = await b.ev("state.me");
  for (const [p, name] of [[a, "Anna"], [b, "Bo"]]) await p.ev(`I18N.setLanguage("en"); transport.send(Cmd.setName(${JSON.stringify(name)})); transport.send(Cmd.announce())`);
  await sleep(1500);
  if (flag("--eval")) {
    await a.size(flag("--size") || "390x844"); await a.load(); await sleep(300);
    console.log(JSON.stringify(await a.ev(flag("--eval")), null, 1));
  } else {
    const ctx = { peer: B };
    const sizes = flag("--size") ? [flag("--size")] : SIZES;
    kinds = (await a.ev(`gm.catalog.map((k) => ({ game: k.game, choices: (k.choices || []).map((c) => c.key) }))`)) || [];
    console.log("games:", kinds.map((k) => k.game).join(", "));
    const only = flag("--only");
    want = (n) => !only || n.includes(only);
    run = async (label, setup, sz) => {
      await a.size(sz); await sleep(250);
      await setup(); await sleep(450);
      const res = await a.ev(CHECK);
      const e = res?.__error ? { layer: "ERROR " + res.__error.slice(0, 120), viewport: [0, 0], checked: 0, bad: [], hscroll: false } : res;
      report.push({ scenario: label, size: sz, ...e });
      const n = e.bad.length;
      console.log(`${n ? "FAIL" : "ok  "} ${label.padEnd(40)} ${sz.padEnd(11)} layer=${e.layer.slice(0, 14).padEnd(14)} checked=${String(e.checked).padStart(3)} bad=${n}${e.hscroll ? " hscroll" : ""}`);
      for (const x of e.bad.slice(0, 6)) console.log(`      ${x.kind} <${x.tag}> "${x.name}" @${x.rect.join(",")} ${x.hit ? "under " + x.hit : ""}`);
    };
    // Entries of a list: click each by index; the list is read again after every close.
    const listEntries = async (tabName, sel, sz) => {
      await a.ev(closeAll); await a.ev(tab(tabName)); await sleep(400);
      const labels = (await a.ev(`[...document.querySelectorAll(${JSON.stringify(sel)})].map((e) => e.textContent.trim().replace(/\\s+/g, " ").slice(0, 28))`)) || [];
      for (let i = 0; i < Math.min(labels.length, 40); i++) {
        const nm = `${tabName} entry ${i + 1}: ${labels[i]}`;
        if (!want(nm)) continue;
        await run(nm, async () => { await a.ev(closeAll); await a.ev(tab(tabName)); await sleep(250); await a.ev(`document.querySelectorAll(${JSON.stringify(sel)})[${i}]?.click()`); }, sz);
      }
    };
    for (const sz of sizes) {
      await a.size(sz); await a.load(); await a.ev(`I18N.setLanguage("en")`);
      for (const s of scenarios) if (want(s.name)) await run(s.name, () => s.setup(a, ctx), sz);
      await listEntries("settings", process.env.REACH_YOU_SEL || "#listpane .si, #listpane .me-t", sz);
      if (want("game pick")) await run("game pick list", async () => { await a.ev(closeAll); await a.ev(`gmPick(${JSON.stringify(B)})`); }, sz);
    }
  }
  if (!flag("--eval")) {
    // One game at a time (a person can only have a few running): challenge, check at every size, remove.
    const sizes = flag("--size") ? [flag("--size")] : SIZES;
    for (const k of kinds) {
      if (!want("game " + k.game)) continue;
      await a.ev(`(async () => { for (const g of gm.games.slice()) { await gmCall({ op: "resign", peer: g.peer, id: g.id }).catch(() => {}); await gmCall({ op: "remove", peer: g.peer, id: g.id }).catch(() => {}); } })()`); await sleep(600);
      let made = false;
      for (const choice of k.choices.length ? ["en", "test", "da"].filter((c) => k.choices.includes(c)) : k.game === "rps" ? ["r"] : [undefined]) {
        made = await a.ev(`gmCall({ op: "challenge", peer: ${JSON.stringify(B)}, game: ${JSON.stringify(k.game)}, choice: ${JSON.stringify(choice)} }).then((j) => j?.ok ? "ok" : (j?.error || "no")).catch((e) => String(e))`);
        if (made === "ok") break;
      }
      if (made !== "ok") console.log(`  (could not start ${k.game}: ${made})`);
      await sleep(800);
      for (const sz of sizes) await run("game " + k.game, async () => { await a.ev(closeAll); await a.ev(`(() => { const g = gm.games.find((x) => x.game === ${JSON.stringify(k.game)}); if (g) gmOpen(g); })()`); }, sz);
    }
    const total = report.reduce((n, r) => n + r.bad.length, 0);
    console.log(`\nTOTAL unreachable: ${total} in ${report.filter((r) => r.bad.length).length} of ${report.length} checks`);
    if (flag("--out")) writeFileSync(flag("--out"), JSON.stringify(report, null, 1));
    process.exitCode = total ? 1 : 0;
  }
} catch (e) { console.error("ERROR: " + e.message); process.exitCode = 3; }
finally { for (const p of procs) { try { p.kill(); } catch {} } }
