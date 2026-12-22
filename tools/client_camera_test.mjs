// Drives the web client's Attach choices and the webcam dialog in a real browser (headless Edge/Chrome with the fake
// camera: --use-fake-device-for-media-stream --use-fake-ui-for-media-stream), and checks that no picture leaves with
// hidden data (EXIF with GPS, XMP, comments, trailers).
//
//   cargo build --release -p maarse-host
//   node tools/client_camera_test.mjs target/release/maarse-host[.exe]
import { spawn } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync } from "node:fs";
import { createServer, request as httpRequest } from "node:http";
import { connect } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";

const host = process.argv[2];
if (!host) { console.error("Usage: node tools/client_camera_test.mjs <path to maarse-host>"); process.exit(2); }
const browsers = [
  process.env.BROWSER,
  "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
  "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome", "/usr/bin/microsoft-edge",
].filter(Boolean);
const browser = browsers.find((b) => existsSync(b));
if (!browser) { console.log("SKIPPED: no Edge/Chrome/Chromium found (set BROWSER=<path>)"); process.exit(0); }

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const tmp = mkdtempSync(join(tmpdir(), "maarse-cam-"));
const procs = [];
let proxyServer;
let failed = false;
const ok = (m) => console.log("  OK  " + m);
const fail = (m) => { console.log("  FAIL " + m); failed = true; };
const check = (cond, good, bad) => (cond ? ok(good) : fail(bad));

function start(name, args) {
  const p = spawn(host, ["--data", join(tmp, name), ...args], { stdio: ["ignore", "pipe", "pipe"] });
  let out = "";
  p.stdout.on("data", (d) => (out += d));
  p.stderr.on("data", (d) => (out += d));
  procs.push(p);
  return { p, out: () => out };
}

try {
  mkdirSync(join(tmp, "srv"), { recursive: true });
  const srv = start("srv", ["--http", "127.0.0.1:8295", "--listen", "127.0.0.1:4395"]);
  await sleep(1500);
  const addr = srv.out().match(/Address:\s+([0-9a-f]{32})/)?.[1];
  if (!addr) throw new Error("the server host showed no address:\n" + srv.out());
  start("cli", ["--http", "127.0.0.1:8296", "--listen", "off", "--peer", "127.0.0.1:4395"]);
  await sleep(2500);

  const prof = join(tmp, "browser");
  const b = spawn(browser, ["--headless=new", "--remote-debugging-port=9495", `--user-data-dir=${prof}`, "--no-first-run", "--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream", "--window-size=1280,900", "about:blank"], { stdio: "ignore" });
  procs.push(b);
  let targets;
  for (let i = 0; i < 30 && !targets; i++) {
    await sleep(300);
    try { targets = await (await fetch("http://127.0.0.1:9495/json")).json(); } catch {}
  }
  const page = targets?.find((t) => t.type === "page");
  if (!page) throw new Error("could not control the browser");
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  let id = 0;
  // The host binary carries the client it was built with. A small proxy serves "/" from the working tree and passes everything
  // else (also the WebSocket) to the host, so the test always runs the client as it is on disk, on the same origin.
  const indexHtml = readFileSync(new URL("../maarse-client/index.html", import.meta.url));
  const proxy = createServer((req, res) => {
    if (req.url === "/" || req.url === "/index.html") { res.writeHead(200, { "Content-Type": "text/html; charset=utf-8" }); return res.end(indexHtml); }
    const up = httpRequest({ host: "127.0.0.1", port: 8296, path: req.url, method: req.method, headers: req.headers }, (r) => { res.writeHead(r.statusCode, r.headers); r.pipe(res); });
    up.on("error", () => res.destroy());
    req.pipe(up);
  });
  proxy.on("upgrade", (req, socket, head) => {
    const up = connect(8296, "127.0.0.1", () => {
      up.write(`${req.method} ${req.url} HTTP/1.1\r\n` + Object.entries(req.headers).map(([k, v]) => `${k}: ${v}`).join("\r\n") + "\r\n\r\n");
      if (head?.length) up.write(head);
      up.pipe(socket); socket.pipe(up);
    });
    up.on("error", () => socket.destroy()); socket.on("error", () => up.destroy());
  });
  await new Promise((r) => proxy.listen(8297, "127.0.0.1", r));
  proxyServer = proxy;
  const waiting = new Map(), errors = [];
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.id && waiting.has(m.id)) { waiting.get(m.id)(m); waiting.delete(m.id); }
    if (m.method === "Runtime.exceptionThrown") { const d = m.params.exceptionDetails; errors.push(d.exception?.description || d.text); }
  };
  const cdp = (method, params = {}) => new Promise((r) => { const i = ++id; waiting.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });
  const ev = async (expr) => { const r = (await cdp("Runtime.evaluate", { expression: expr, awaitPromise: true, returnByValue: true })).result; if (r?.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description || r.exceptionDetails.text); return r?.result?.value; };
  const until = async (expr, secs) => { for (let i = 0; i < secs * 4; i++) { const v = await ev(expr); if (v) return v; await sleep(250); } return null; };

  await cdp("Runtime.enable");
  await cdp("Page.navigate", { url: "http://127.0.0.1:8297/" });
  await sleep(1500);
  check(!errors.length, "the script loads without errors", "script errors on load: " + errors.join(" | "));
  check(await until("transport && transport.name === 'maarse-host'", 10), "the client connects to maarse-host", "the client did not connect: " + await ev(`JSON.stringify([typeof transport, transport && transport.name, document.querySelector("#log")?.textContent?.slice(-400), location.href])`));

  // ---- 1. Hidden data: a JPEG, PNG and WebP that carry GPS, XMP and a comment come out clean ----
  const meta = JSON.parse(await ev(`(async () => {
    const SECRET = s => new TextEncoder().encode(s);
    const u16 = v => [v >> 8, v & 255], le16 = v => [v & 255, v >> 8], le32 = v => [v & 255, (v >> 8) & 255, (v >> 16) & 255, (v >> 24) & 255];
    const cat = (...p) => { const o = new Uint8Array(p.reduce((n, x) => n + x.length, 0)); let q = 0; for (const x of p) { o.set(x, q); q += x.length; } return o; };
    const exif = orient => {   // little endian: Make, Orientation, GPS pointer, GPS IFD with a latitude
      const make = SECRET("SECRET-PHONE-MODEL\\0"), ifdEnd = 8 + 2 + 36 + 4, gpsAt = ifdEnd + make.length;
      const t = cat(SECRET("II"), Uint8Array.from([...le16(42), ...le32(8), ...le16(3),
        ...le16(0x10f), ...le16(2), ...le32(make.length), ...le32(ifdEnd), ...le16(0x112), ...le16(3), ...le32(1), ...le16(orient), 0, 0,
        ...le16(0x8825), ...le16(4), ...le32(1), ...le32(gpsAt), ...le32(0)]), make,
        Uint8Array.from([...le16(2), ...le16(1), ...le16(2), ...le32(2), 78, 0, 0, 0, ...le16(2), ...le16(5), ...le32(3), ...le32(gpsAt + 2 + 24 + 4), ...le32(0)]),
        Uint8Array.from([55, 0, 0, 0, 1, 0, 0, 0, 40, 0, 0, 0, 1, 0, 0, 0, 12, 0, 0, 0, 1, 0, 0, 0]));
      const body = cat(SECRET("Exif\\0\\0"), t); return cat(Uint8Array.from([0xff, 0xe1, ...u16(body.length + 2)]), body);
    };
    const seg = (m, p) => cat(Uint8Array.from([0xff, m, ...u16(p.length + 2)]), p);
    const canvas = (w, h) => { const c = document.createElement("canvas"); c.width = w; c.height = h; const g = c.getContext("2d");
      g.fillStyle = "#f00"; g.fillRect(0, 0, w / 2, h); g.fillStyle = "#00f"; g.fillRect(w / 2, 0, w / 2, h); return c; };
    const bytes = async (c, type) => new Uint8Array(await (await new Promise(r => c.toBlob(r, type, 0.9))).arrayBuffer());
    const dirtyOf = (j, orient) => cat(j.subarray(0, 2), exif(orient), seg(0xe1, SECRET("http://ns.adobe.com/xap/1.0/\\0SECRET-XMP")), seg(0xfe, SECRET("SECRET-COMMENT")), j.subarray(2), SECRET("SECRET-TRAILER"));
    const dirty = bytes => { const s = new TextDecoder("latin1").decode(bytes); return ["Exif", "SECRET", "GPS", "xmpmeta"].some(k => s.includes(k)); };
    const r = {};
    const jpg = await bytes(canvas(40, 20), "image/jpeg");
    const dj = dirtyOf(jpg, 1);
    r.jpegDirty = dirty(dj);
    const c1 = await cleanPicture(new File([dj], "p.jpg", { type: "image/jpeg" }));
    const cb = new Uint8Array(await c1.arrayBuffer());
    r.jpegClean = !dirty(cb); r.jpegType = c1.type; r.jpegNoTrailer = !new TextDecoder("latin1").decode(cb).includes("TRAILER");
    const bm = await createImageBitmap(c1); r.jpegSize = bm.width + "x" + bm.height;
    // Rotated photo (orientation 6): comes out upright (20x40), without the tag, as a JPEG.
    const c2 = await cleanPicture(new File([dirtyOf(jpg, 6)], "r.jpg", { type: "image/jpeg" }));
    const b2 = await createImageBitmap(c2); r.rotSize = b2.width + "x" + b2.height; r.rotClean = !dirty(new Uint8Array(await c2.arrayBuffer())); r.rotOrient = pictureOrientation(new Uint8Array(await c2.arrayBuffer()));
    // PNG with eXIf and tEXt chunks.
    const png = await bytes(canvas(8, 8), "image/png");
    const crc = u8 => crc32(u8);
    const chunk = (type, data) => { const td = cat(SECRET(type), data); return cat(Uint8Array.from([data.length >>> 24, (data.length >> 16) & 255, (data.length >> 8) & 255, data.length & 255]), td, Uint8Array.from([crc(td) >>> 24, (crc(td) >> 16) & 255, (crc(td) >> 8) & 255, crc(td) & 255])); };
    const dp = cat(png.subarray(0, png.length - 12), chunk("eXIf", SECRET("SECRET-GPS")), chunk("tEXt", SECRET("Comment\\0SECRET")), png.subarray(png.length - 12));
    r.pngDirty = dirty(dp);
    const c3 = await cleanPicture(new File([dp], "p.png", { type: "image/png" }));
    r.pngClean = !dirty(new Uint8Array(await c3.arrayBuffer())); r.pngType = c3.type; await createImageBitmap(c3);
    // WebP with EXIF and XMP chunks.
    const webp = await bytes(canvas(8, 8), "image/webp");
    const wchunk = (tag, data) => cat(SECRET(tag), Uint8Array.from(le32(data.length)), data, data.length % 2 ? Uint8Array.of(0) : new Uint8Array(0));
    const wbody = cat(webp.subarray(12), wchunk("EXIF", SECRET("SECRET-GPS")), wchunk("XMP ", SECRET("SECRET-XMP!")));
    const dw = cat(SECRET("RIFF"), Uint8Array.from(le32(4 + wbody.length)), SECRET("WEBP"), wbody);
    r.webpDirty = dirty(dw);
    const c4 = await cleanPicture(new File([dw], "p.webp", { type: "image/webp" }));
    r.webpClean = !dirty(new Uint8Array(await c4.arrayBuffer())); r.webpType = c4.type; await createImageBitmap(c4);
    return JSON.stringify(r);
  })()`));
  check(meta.jpegDirty && meta.pngDirty && meta.webpDirty, "the test pictures carry EXIF/GPS/XMP/comment before cleaning", "the test pictures were not dirty: " + JSON.stringify(meta));
  check(meta.jpegClean && meta.jpegNoTrailer && meta.jpegType === "image/jpeg" && meta.jpegSize === "40x20", "JPEG: EXIF, GPS, XMP, comment and trailer removed, same size", "JPEG clean: " + JSON.stringify(meta));
  check(meta.rotClean && meta.rotSize === "20x40" && meta.rotOrient === 1, "JPEG with orientation 6: upright 20x40, no tag, no hidden data", "rotated JPEG: " + JSON.stringify(meta));
  check(meta.pngClean && meta.pngType === "image/png", "PNG: eXIf and text chunks removed", "PNG clean: " + JSON.stringify(meta));
  check(meta.webpClean && meta.webpType === "image/webp", "WebP: EXIF and XMP chunks removed", "WebP clean: " + JSON.stringify(meta));

  // ---- 2. The paperclip opens Attach; Add a picture or file still opens the file chooser ----
  await ev(`openChat("dm:${addr}"); true`);
  check(await until(`!$("btn-file").disabled`, 15), "the attach button is ready in a person chat", "the attach button stayed disabled");
  await ev(`window.__fileClicks = 0; $("file").click = () => { window.__fileClicks++; }; $("btn-file").click(); true`);
  const rows = await ev(`JSON.stringify({ title: document.querySelector('.dlg[aria-label="Attach"] h3')?.textContent, file: $("attach-file")?.innerText.replace(/\\s+/g, " "), cam: $("attach-camera")?.innerText.replace(/\\s+/g, " "), h: [$("attach-file"), $("attach-camera")].map(b => Math.round(b.getBoundingClientRect().height)) })`);
  const rr = JSON.parse(rows);
  check(rr.title === "Attach" && /Add a picture or file/.test(rr.file) && /Take a picture/.test(rr.cam) && rr.h.every((h) => h >= 48), "Attach shows Add a picture or file, then Take a picture, both at least 48 px tall", "Attach rows: " + rows);
  await ev(`$("attach-file").click(); true`);
  check(await ev("window.__fileClicks === 1 && !document.querySelector('.dlg[aria-label=\"Attach\"]')"), "Add a picture or file still opens the file chooser", "the file chooser was not opened");

  // ---- 3. The camera dialog with the fake camera, end to end ----
  await ev(`window.__streams = []; const gum = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
    navigator.mediaDevices.getUserMedia = async c => { const s = await gum(c); window.__streams.push(s); return s; }; $("btn-file").click(); $("attach-camera").click(); true`);
  check(await until(`document.querySelector('.cam-dlg') && $("cam-shot") && !$("cam-shot").disabled && document.querySelector('.cam-dlg video').videoWidth > 0`, 15), "the camera dialog opens and the live preview runs", "the camera preview did not start: " + await ev(`document.querySelector('.cam-msg')?.textContent`));
  const live = JSON.parse(await ev(`(() => { const d = document.querySelector('.cam-dlg'), v = d.querySelector('video'), r = d.getBoundingClientRect(); return JSON.stringify({ mirror: getComputedStyle(v).transform, labelled: d.getAttribute("aria-label"), fits: r.left >= 0 && r.right <= innerWidth && r.bottom <= innerHeight, foot: !!d.querySelector('.foot'),
      buttons: [...d.querySelectorAll('.foot button')].filter(b => !b.hidden).map(b => b.id), small: [...d.querySelectorAll('.foot button')].filter(b => !b.hidden).map(b => Math.round(b.getBoundingClientRect().height)).every(h => h >= 48) }); })()`));
  check(live.mirror === "matrix(-1, 0, 0, 1, 0, 0)" && live.foot && live.fits && live.buttons.join() === "cam-cancel,cam-shot" && live.small, "live preview is mirrored; footer shows Cancel and Take picture, 48 px tall", "live dialog: " + JSON.stringify(live));
  await ev(`$("cam-shot").click(); true`);
  check(await until(`!$("cam-use").hidden`, 10), "Take picture shows the still with Retake and Use this picture", "no review state after Take picture");
  const rev = JSON.parse(await ev(`(() => { const d = document.querySelector('.cam-dlg'); return JSON.stringify({ still: !d.querySelector('img').hidden && d.querySelector('img').naturalWidth > 0, stillMirror: getComputedStyle(d.querySelector('img')).transform, live: window.__streams.every(s => s.getTracks().every(t => t.readyState === "ended")) }); })()`));
  check(rev.still && rev.stillMirror === "none" && rev.live, "the still is not mirrored and the camera is released while it is looked at", "review: " + JSON.stringify(rev));
  await ev(`$("cam-retake").click(); true`);
  check(await until(`$("cam-shot") && !$("cam-shot").disabled && document.querySelector('.cam-dlg video').videoWidth > 0`, 15), "Retake restarts the preview", "Retake did not restart the camera");
  await ev(`$("cam-shot").click(); true`);
  await until(`!$("cam-use").hidden`, 10);
  const before = await ev(`conv("dm:${addr}").length`);
  await ev(`$("cam-use").click(); true`);
  check(await until(`conv("dm:${addr}").length > ${before} && !document.querySelector('.cam-dlg')`, 15), "Use this picture closes the dialog and sends the picture through the normal flow", "the picture was not sent");
  const sent = JSON.parse(await ev(`(async () => { const m = conv("dm:${addr}").at(-1); const d = new Uint8Array(await (await fetch(m.url)).arrayBuffer()); const s = new TextDecoder("latin1").decode(d);
    return JSON.stringify({ mime: m.mime, name: m.name, kind: pictureKind(d), exif: s.includes("Exif"), size: d.length, tracks: window.__streams.every(s => s.getTracks().every(t => t.readyState === "ended")), n: window.__streams.length }); })()`));
  check(sent.mime === "image/jpeg" && sent.kind === "jpeg" && !sent.exif && sent.tracks && sent.n >= 2, `the sent picture is a JPEG without EXIF (${sent.size} bytes) and every camera track is stopped (${sent.n} streams)`, "sent picture: " + JSON.stringify(sent));

  // Cancel stops the camera and sends nothing; Escape too.
  const n1 = await ev(`conv("dm:${addr}").length`);
  await ev(`$("btn-file").click(); $("attach-camera").click(); true`);
  await until(`$("cam-shot") && !$("cam-shot").disabled`, 15);
  await ev(`$("cam-cancel").click(); true`);
  check(await ev(`!document.querySelector('.cam-dlg') && window.__streams.every(s => s.getTracks().every(t => t.readyState === "ended")) && conv("dm:${addr}").length === ${n1}`), "Cancel closes the dialog, stops the camera and sends nothing", "Cancel left something behind");
  await ev(`$("btn-file").click(); $("attach-camera").click(); true`);
  await until(`$("cam-shot") && !$("cam-shot").disabled`, 15);
  await ev(`document.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape" })); true`);
  check(await ev(`!document.querySelector('.cam-dlg') && window.__streams.every(s => s.getTracks().every(t => t.readyState === "ended"))`), "Escape closes the dialog and stops the camera", "Escape left the camera running");

  // ---- 4. Only the preview is mirrored: a camera whose left half is red gives a picture whose left half is red ----
  await ev(`(() => { const c = document.createElement("canvas"); c.width = 320; c.height = 240; const g = c.getContext("2d"); g.fillStyle = "#f00"; g.fillRect(0, 0, 160, 240); g.fillStyle = "#00f"; g.fillRect(160, 0, 160, 240);
    setInterval(() => g.fillRect(160, 0, 160, 240), 50); window.__stream = c.captureStream(15);
    navigator.mediaDevices.getUserMedia = async () => window.__stream; })(); true`);
  await ev(`$("btn-file").click(); $("attach-camera").click(); true`);
  await until(`$("cam-shot") && !$("cam-shot").disabled && document.querySelector('.cam-dlg video').videoWidth > 0`, 15);
  await ev(`$("cam-shot").click(); true`);
  await until(`!$("cam-use").hidden`, 10);
  const px = await ev(`(async () => { const f = await (async () => { const img = document.querySelector('.cam-dlg img'); const b = await createImageBitmap(await (await fetch(img.src)).blob()); const c = document.createElement("canvas"); c.width = b.width; c.height = b.height; const g = c.getContext("2d"); g.drawImage(b, 0, 0);
    const l = g.getImageData(10, 10, 1, 1).data, r = g.getImageData(b.width - 10, 10, 1, 1).data; return { l: [l[0], l[2]], r: [r[0], r[2]] }; })(); return JSON.stringify(f); })()`);
  const pp = JSON.parse(px);
  check(pp.l[0] > 150 && pp.l[1] < 100 && pp.r[1] > 150 && pp.r[0] < 100, "the picture is not mirrored (left stays left)", "mirrored picture: " + px);
  await ev(`$("cam-cancel").click(); true`);

  // ---- 5. Plain messages when the camera is blocked, missing, busy or not available ----
  const msgFor = async (name) => {
    await ev(`navigator.mediaDevices.getUserMedia = async () => { throw new DOMException("x", ${JSON.stringify(name)}); }; $("btn-file").click(); $("attach-camera").click(); true`);
    await until(`!$("cam-retry").hidden`, 5);
    const r = JSON.parse(await ev(`JSON.stringify({ msg: document.querySelector('.cam-msg').textContent, retry: !$("cam-retry").hidden, shot: $("cam-shot").hidden })`));
    await ev(`$("cam-cancel").click(); true`);
    return r;
  };
  const denied = await msgFor("NotAllowedError");
  check(/blocked/.test(denied.msg) && /allow the camera/i.test(denied.msg) && denied.retry && denied.shot, "a blocked camera is explained with how to allow it, and Try again is offered", "denied: " + JSON.stringify(denied));
  const none = await msgFor("NotFoundError");
  check(/No camera was found/.test(none.msg) && none.retry, "a missing camera is explained", "missing: " + JSON.stringify(none));
  const busy = await msgFor("NotReadableError");
  check(/in use by another program/.test(busy.msg), "a busy camera is explained", "busy: " + JSON.stringify(busy));

  check(!errors.length, "no script errors along the way", "script errors: " + errors.join(" | "));
  ws.close();
} catch (e) {
  fail(e.message);
} finally {
  for (const p of procs) { try { p.kill(); } catch {} }
  proxyServer?.close();
  await sleep(500);
  try { rmSync(tmp, { recursive: true, force: true }); } catch {}
}
console.log(failed ? "FAILED" : "All camera tests passed");
process.exit(failed ? 1 : 0);
