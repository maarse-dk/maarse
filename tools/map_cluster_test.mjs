// The web client's map clustering with 100 synthetic devices in North Jutland (the same rules as MapCluster.kt).
//   node tools/map_cluster_test.mjs
import { readFileSync } from "node:fs";
import assert from "node:assert";

const html = readFileSync(new URL("../maarse-client/index.html", import.meta.url), "utf8");
const m = html.match(/\/\/ <map-cluster>([\s\S]*?)\/\/ <\/map-cluster>/);
if (!m) throw new Error("could not find the <map-cluster> block in index.html");
const C = new Function(m[1] + "\nreturn { mclCluster, mclRing, mclLayout, mclSpread, MCL_REACH, MCL_RING_MAX };")();

let checks = 0;
const test = (name, fn) => { fn(); checks++; console.log("OK  " + name); };

const towns = [[57.0488, 9.9217], [57.4407, 10.5362], [57.4585, 9.9826], [56.9573, 8.6944], [56.6383, 9.7954], [57.2668, 9.9447], [57.1157, 9.0046], [56.8031, 9.5248]];
let seed = 7;
const rand = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
const places = Array.from({ length: 100 }, (_, i) => { const [lat, lon] = towns[i % towns.length]; return { lat: lat + (rand() - 0.5) * 0.07, lon: lon + (rand() - 0.5) * 0.12 }; });
const gap = 24;
// s: screen pixels per kilometre.
const pins = s => places.map((p, i) => ({ id: "n" + String(i).padStart(3, "0"), x: p.lon * 111.32 * Math.cos(57 * Math.PI / 180) * s, y: -p.lat * 110.57 * s }));
const zooms = [0.6, 1.2, 2.5, 6, 18, 70, 400];

test("every device is counted once, and nothing is drawn aside", () => {
  for (const s of zooms) {
    const p = pins(s), at = new Map(p.map(q => [q.id, q])), marks = C.mclCluster(p, gap);
    assert.equal(marks.reduce((n, x) => n + x.ids.length, 0), 100, `at ${s}`);
    assert.equal(new Set(marks.flatMap(x => x.ids)).size, 100);
    let far = 0;
    for (const x of marks) {
      const mem = x.ids.map(id => at.get(id));
      assert(Math.abs(mem.reduce((n, q) => n + q.x, 0) / mem.length - x.x) < 1e-6, "a marker stands in the middle of its members");
      assert(Math.abs(mem.reduce((n, q) => n + q.y, 0) / mem.length - x.y) < 1e-6);
      for (const q of mem) far = Math.max(far, Math.hypot(q.x - x.x, q.y - x.y));
    }
    console.log(`      ${s} px/km: ${marks.length} markers, farthest member ${(far / gap).toFixed(2)} pin widths`);
    assert(far <= gap * C.MCL_REACH, `${far}`);
  }
});

test("zooming in splits the bubbles", () => {
  const n = zooms.map(s => C.mclCluster(pins(s), gap).length);
  assert(n.every((v, i) => !i || v >= n[i - 1]) && n[0] < 20 && n.at(-1) === 100, `${n}`);
});

test("control: the rule used before (16 px to the right until free) moved pins far from their places", () => {
  const placed = []; let far = 0;
  for (const p of pins(0.6)) {
    let x = p.x;
    while (placed.some(([a, b]) => Math.abs(a - x) < 12 && Math.abs(b - p.y) < 12)) x += 16;
    placed.push([x, p.y]); far = Math.max(far, x - p.x);
  }
  console.log(`      a pin moved ${Math.round(far)} px = ${Math.round(far / 0.6)} km`);
  assert(far > gap * 5);
});

test("me and the chosen point stand alone; a bubble that would hide one is drawn beside it", () => {
  const pts = [{ id: "me" }, { id: "a" }, { id: "b" }, { id: "c" }];
  const scr = new Map([["me", { x: 100, y: 100 }], ["a", { x: 100, y: 100 }], ["b", { x: 102, y: 101 }], ["c", { x: 104, y: 100 }]]);
  const lay = C.mclLayout(pts, scr, gap, "c", []);
  assert.deepEqual(lay.bubbles.map(b => b.ids.sort()), [["a", "b"]]);
  assert(lay.bubbles[0].dx < -gap);
  assert(!lay.cl.has("me") && !lay.cl.has("c"));
});

test("an opened ring keeps its pins apart and out of the bubbles", () => {
  for (let n = 2; n <= C.MCL_RING_MAX; n++) {
    const r = C.mclRing(n, gap);
    for (let i = 0; i < n; i++) for (let j = i + 1; j < n; j++) assert(Math.hypot(r[i].x - r[j].x, r[i].y - r[j].y) >= gap, `${n}`);
  }
  const pts = ["a", "b", "c"].map(id => ({ id })), scr = new Map(pts.map(p => [p.id, { x: 50, y: 50 }]));
  const lay = C.mclLayout(pts, scr, gap, null, ["a", "b", "c"]);
  assert.equal(lay.bubbles.length, 0); assert.equal(lay.spots.size, 3);
  assert.equal(C.mclSpread([...scr.values()]), 0);
});

console.log(`${checks} checks passed`);
