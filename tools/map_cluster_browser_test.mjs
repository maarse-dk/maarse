// Drives the web client's map with 100 synthetic devices in North Jutland in a real browser (headless Edge/Chrome), on
// the plain grid and on MapLibre (a blank style, no tiles, no internet): counts, tapping a bubble, ring and list.
//   node tools/map_cluster_browser_test.mjs [--shots <dir>] [--index <other index.html, pictures only>]
import { spawn } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";

const arg = n => { const i = process.argv.indexOf(n); return i > 0 ? process.argv[i + 1] : null; };
const shots = arg("--shots"), other = arg("--index"), prefix = other ? "before" : "after";
if (shots) mkdirSync(shots, { recursive: true });
const browsers = [process.env.BROWSER, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome", "/usr/bin/microsoft-edge"].filter(Boolean);
const browser = browsers.find(existsSync);
if (!browser) { console.log("SKIPPED: no Edge/Chrome/Chromium found (set BROWSER=<path>)"); process.exit(0); }

const root = new URL("../", import.meta.url);
const sleep = ms => new Promise(r => setTimeout(r, ms));
const types = { html: "text/html; charset=utf-8", js: "text/javascript", css: "text/css", json: "application/json" };
const server = createServer((req, res) => {
  const path = decodeURIComponent(req.url.split("?")[0]).replace(/^\/$/, "/index.html");
  if (path.includes("..")) { res.writeHead(404); return res.end(); }
  const file = path === "/index.html" && other ? other : new URL(path.startsWith("/i18n/") ? "." + path : "maarse-client" + path, root);
  try { const body = readFileSync(file); res.writeHead(200, { "Content-Type": types[path.split(".").pop()] || "application/octet-stream" }); res.end(body); }
  catch { res.writeHead(404); res.end(); }
});
await new Promise(r => server.listen(8391, "127.0.0.1", r));
const tmp = mkdtempSync(join(tmpdir(), "maarse-cluster-"));
const proc = spawn(browser, ["--headless=new", "--remote-debugging-port=9491", `--user-data-dir=${tmp}`, "--no-first-run", "--use-angle=swiftshader", "--enable-unsafe-swiftshader", "--window-size=1100,800", "about:blank"], { stdio: "ignore" });
let failed = false;
const check = (c, text, detail = "") => { console.log((c ? "  OK  " : "  FAIL ") + text + (c ? "" : " " + detail)); if (!c) failed = true; };

try {
  let targets;
  for (let i = 0; i < 40 && !targets; i++) { await sleep(300); try { targets = await (await fetch("http://127.0.0.1:9491/json")).json(); } catch {} }
  const ws = new WebSocket(targets.find(t => t.type === "page").webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  let id = 0; const waiting = new Map(), errors = [];
  ws.onmessage = e => { const m = JSON.parse(e.data); if (waiting.has(m.id)) { waiting.get(m.id)(m); waiting.delete(m.id); }
    if (m.method === "Runtime.exceptionThrown") errors.push(m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text); };
  const cdp = (method, params = {}) => new Promise(r => { const i = ++id; waiting.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });
  const ev = async expr => { const r = (await cdp("Runtime.evaluate", { expression: expr, awaitPromise: true, returnByValue: true })).result; if (r?.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description || r.exceptionDetails.text); return r?.result?.value; };
  const shot = async name => { if (!shots) return; const r = await cdp("Page.captureScreenshot", { format: "png" }); writeFileSync(join(shots, `${prefix}-${name}.png`), Buffer.from(r.result.data, "base64")); };
  await cdp("Runtime.enable");
  await cdp("Page.enable");

  const setup = `(() => {
    const towns = [[57.0488, 9.9217], [57.4407, 10.5362], [57.4585, 9.9826], [56.9573, 8.6944], [56.6383, 9.7954], [57.2668, 9.9447], [57.1157, 9.0046], [56.8031, 9.5248]];
    let seed = 7; const rand = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
    const kinds = ["Person", "Repeater", "Sensor", "Node", "Person", "Person", "Person"];
    const fake = Array.from({ length: 100 }, (_, i) => {
      let [lat, lon] = towns[i % towns.length]; lat += (rand() - .5) * .07; lon += (rand() - .5) * .12;
      if (i >= 80 && i <= 84) { lat = 57.05; lon = 9.93; }      // five at one place
      if (i >= 85 && i <= 96) { lat = 57.44; lon = 10.54; }     // twelve at another
      return { id: i.toString(16).padStart(32, "0"), name: "Test " + i, kind: kinds[i % 7], lat, lon, prec: 3 };
    });
    fake.push({ id: "me", name: "You", kind: "Me", lat: 57.052, lon: 9.915, prec: 3 });
    mapPoints = () => fake.map(p => Object.assign({}, p, kmOf(p.lat, p.lon, 56)));
    SN.list = [{ node: fake[58].id, alarm: true }]; knownRefresh = () => {};
    mapStyle = async () => ({ version: 8, glyphs: location.origin + "/map/fonts/{fontstack}/{range}.pbf", sources: {}, layers: [{ id: "bg", type: "background", paint: { "background-color": mapDark() ? "#1b1d20" : "#e9e6df" } }] });
    return true; })()`;
  // What is drawn: the pins that stand alone plus the counts in the bubbles.
  const countGrid = `JSON.stringify({ alone: document.querySelectorAll("#mapc [data-pt]").length, counts: [...document.querySelectorAll("#mapc [data-cl] text")].map(t => +t.textContent) })`;
  const countGl = `JSON.stringify({ alone: MAPG.map.getSource("nodes")._data.features?.filter(f => !f.properties.cl).length ?? MAPG.map.getSource("nodes")._data.geojson.features.filter(f => !f.properties.cl).length, counts: [...document.querySelectorAll(".mbub b")].map(t => +t.textContent) })`;
  const total = c => c.alone + c.counts.reduce((a, b) => a + b, 0);

  async function open(theme, size, gl) {
    await cdp("Emulation.setDeviceMetricsOverride", { width: size[0], height: size[1], deviceScaleFactor: 1, mobile: size[0] < 600 });
    await cdp("Emulation.setEmulatedMedia", { features: [{ name: "prefers-color-scheme", value: theme }] });
    await cdp("Page.navigate", { url: "http://127.0.0.1:8391/?t=" + Math.random() });
    await sleep(1200);
    await ev(setup);
    if (!gl) await ev(`store.set("map-online", false); true`); else await ev(`store.set("map-online", true); true`);
    await ev(`setTab("map"); if (state.view !== "map") setView("map"); true`);
    await sleep(gl ? 2500 : 900);
  }

  for (const [gl, name] of [[false, "grid"], [true, "tiles"]]) {
    console.log(gl ? "MapLibre" : "Plain grid");
    await open("light", [1100, 800], gl);
    if (gl) check(await ev("!!(MAPG.gl && MAPG.map && MAPG.map.getSource('nodes'))"), "the map library draws");
    await shot(name + "-fit");
    const zoomOut = gl ? `MAPG.map.jumpTo({ center: [9.8, 57.0], zoom: 6 }); true` : `MAPV.s = 1.2; paintMap(); true`;
    await ev(zoomOut); await sleep(700);
    await shot(name + "-zoomed-out");
    if (other) continue;
    let c = JSON.parse(await ev(gl ? countGl : countGrid));
    check(total(c) === 101 && c.counts.length >= 1 && c.counts.length < 12, `zoomed out: ${c.counts.length} bubbles and ${c.alone} pins add up to 100 devices and me`, JSON.stringify(c));
    if (gl) {
      const s = JSON.parse(await ev(`JSON.stringify([...document.querySelectorAll(".mbub")].map(e => { const r = e.getBoundingClientRect(); return { w: r.width, h: r.height, alarm: e.classList.contains("alarm"), label: e.getAttribute("aria-label") }; }))`));
      check(s.every(b => b.w === 48 && b.h === 48 && /^\d+ devices here$/.test(b.label)) && s.filter(b => b.alarm).length === 1, "bubbles are 48 px buttons with a label; the one with the alarm shows it", JSON.stringify(s));
    }
    // Tap the biggest bubble until the members of one place open: each tap comes closer.
    const zoom = gl ? "MAPG.map.getZoom()" : "MAPV.s";
    const tap = gl ? `[...document.querySelectorAll(".mbub")].sort((a, b) => b.textContent - a.textContent)[0].click(); true`
      : `[...document.querySelectorAll("#mapc [data-cl]")].sort((a, b) => b.textContent - a.textContent)[0].onclick(); true`;
    const before = await ev(zoom);
    await ev(tap); await sleep(1000);
    check(await ev(zoom) > before, "a tap on a bubble zooms in");
    await shot(name + "-after-tap");
    // Five devices at one place: a ring.
    const at = (lat, lon) => gl ? `MAPG.map.jumpTo({ center: [${lon}, ${lat}], zoom: 15 }); true` : `(() => { const k = kmOf(${lat}, ${lon}, 56); MAPV.cx = k.x; MAPV.cy = k.y; MAPV.s = 90; paintMap(); return true; })()`;
    const tapCount = n => gl ? `[...document.querySelectorAll(".mbub")].find(e => e.textContent === "${n}").click(); true` : `[...document.querySelectorAll("#mapc [data-cl]")].find(e => e.textContent === "${n}").onclick(); true`;
    await ev(at(57.05, 9.93)); await sleep(700);
    await ev(tapCount(5)); await sleep(500);
    check(await ev(`MAPG.ring.length === 5`) && (gl || await ev(`document.querySelectorAll("#mapc .ringline").length === 5`)), "five at one place open as a ring with lines", await ev(`JSON.stringify(MAPG.ring)`));
    await shot(name + "-ring");
    // Twelve at one place: a list.
    await ev(at(57.44, 10.54)); await sleep(700);
    await ev(tapCount(12)); await sleep(500);
    check(await ev(`document.querySelector(".mlisted b")?.textContent === "12 devices here" && document.querySelectorAll(".mlisted-rows > *").length === 12`), "twelve at one place open as a list");
    await shot(name + "-list");
    await ev(`document.querySelector(".mlisted-rows > *").click(); true`); await sleep(900);
    check(await ev(`!!state.mapSel && !MAPG.listed`), "choosing from the list selects that device");
    await shot(name + "-selected");
  }

  // Dark, and a phone-sized window.
  await open("dark", [390, 780], true);
  if (!other) { await ev(`MAPG.map.jumpTo({ center: [9.8, 57.0], zoom: 6.5 }); true`); await sleep(700); }
  await shot("tiles-dark-phone-size");
  check(!errors.length, "no script errors", errors.join(" | "));
} finally {
  proc.kill();
  server.close();
  await sleep(500);
  try { rmSync(tmp, { recursive: true, force: true }); } catch {}
}
process.exit(failed ? 1 : 0);
