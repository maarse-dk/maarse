// Checks the QR reader of the web client (QRS) against the client's own QR writer (QR.encode):
// every size, a turned and a tilted picture, noise, and some damaged modules.
// Run: node tools/qrscan_test.mjs
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
const html = readFileSync(join(dirname(fileURLToPath(import.meta.url)), "..", "maarse-client", "index.html"), "utf8");
const cut = (a, b) => { const i = html.indexOf(a), j = html.indexOf(b); if (i < 0 || j < 0) throw new Error("marker missing: " + a); return html.slice(i, j); };
const QR = new Function(cut("const QR = (() => {", "// </qr>") + "; return QR;")();
const QRS = new Function(cut("// <qrscan>", "// </qrscan>") + "; return QRS;")();

let fails = 0, n = 0;
const check = (ok, what) => { n++; if (!ok) { fails++; console.log("  FAIL", what); } };
let seed = 12345; const rnd = () => (seed = (seed * 1103515245 + 12345) & 0x7fffffff) / 0x7fffffff;

// A picture (RGBA) of a matrix: scale px per module, a quiet zone, then a turn, a tilt and noise.
function picture(m, { scale = 4, quiet = 4, angle = 0, shear = 0, persp = 0, noise = 0, flip = false } = {}) {
  const size = m.length, side = (size + 2 * quiet) * scale, w = Math.ceil(side * 1.5), h = w, rgba = new Uint8ClampedArray(w * h * 4);
  const ca = Math.cos(angle), sa = Math.sin(angle);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    let dx = x - w / 2, dy = y - h / 2;
    const k = 1 + persp * dy / h; dx /= k; dy /= k;
    let u = (ca * dx + sa * dy) / scale + size / 2, v = (-sa * dx + ca * dy) / scale + size / 2 + shear * ((ca * dx + sa * dy) / scale) / size;
    let dark = 0;
    if (u >= 0 && v >= 0 && u < size && v < size) { const mx = Math.floor(u), my = Math.floor(v); dark = (flip ? m[mx][my] : m[my][mx]) ? 1 : 0; }
    let g = dark ? 25 : 235; g += (rnd() - 0.5) * noise; g = Math.max(0, Math.min(255, g));
    const o = (y * w + x) * 4; rgba[o] = rgba[o + 1] = rgba[o + 2] = g; rgba[o + 3] = 255;
  }
  return { rgba, w, h };
}
const text = (len, i) => { let s = "maarse:channel?name=T" + i + "&key="; while (s.length < len) s += "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"[Math.floor(rnd() * 32)]; return s; };
const dec = (pic) => QRS.decode(pic.rgba, pic.w, pic.h);

// 1. The matrix itself, every size, straight from the writer (no picture).
for (const len of [5, 40, 80, 120, 200, 400, 800, 1500, 2300]) {
  const t = text(len, len), m = QR.encode(new TextEncoder().encode(t)), v = (m.length - 17) / 4;
  const out = QRS.decodeMatrix(m, v);
  check(out && new TextDecoder().decode(out) === t, `matrix, version ${v}, ${len} characters`);
}
// 2. As a picture.
for (const len of [60, 100, 160, 300]) {
  const t = text(len, len), m = QR.encode(new TextEncoder().encode(t));
  check(dec(picture(m, { scale: 5 })) === t, `picture ${len} characters, straight`);
  check(dec(picture(m, { scale: 4, angle: 0.5 })) === t, `picture ${len} characters, turned 29 degrees`);
  check(dec(picture(m, { scale: 4, angle: Math.PI })) === t, `picture ${len} characters, upside down`);
  // Invitations are about 100 to 160 characters; a very big code seen at a steep angle is not promised.
  if (len <= 160) check(dec(picture(m, { scale: 5, angle: -0.3, persp: 0.12 })) === t, `picture ${len} characters, seen at an angle`);
  check(dec(picture(m, { scale: 5, noise: 90 })) === t, `picture ${len} characters, noisy`);
}
// 3. Damage: some modules turned the wrong way (the code repairs a few).
{
  const t = text(120, 7), m = QR.encode(new TextEncoder().encode(t)), size = m.length;
  for (let k = 0; k < 14; k++) { const x = 10 + Math.floor(rnd() * (size - 20)), y = 10 + Math.floor(rnd() * (size - 20)); m[y][x] = !m[y][x]; }
  check(dec(picture(m, { scale: 5 })) === t, "14 damaged modules are repaired");
}
// 4. No code, a blank picture and a different picture must give null, not a guess.
{
  const w = 200, h = 200, a = new Uint8ClampedArray(w * h * 4).fill(255);
  check(QRS.decode(a, w, h) === null, "a blank picture gives nothing");
  for (let i = 0; i < w * h; i++) { const g = rnd() * 255; a[i * 4] = a[i * 4 + 1] = a[i * 4 + 2] = g; }
  check(QRS.decode(a, w, h) === null, "noise gives nothing");
}
console.log(fails ? `${fails} of ${n} checks failed` : `all ${n} checks passed`);
process.exit(fails ? 1 : 0);
