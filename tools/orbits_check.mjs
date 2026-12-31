// Checks the solar system's physics: node tools/orbits_check.mjs
import assert from "node:assert";
import fs from "node:fs";
const code = fs.readFileSync(new URL("../app/src/main/assets/satella/orbits.js", import.meta.url));
const o = await import("data:text/javascript;base64," + code.toString("base64"));
const day = (y, m, d) => o.daysSince2000(Date.UTC(y, m - 1, d));
const lon = (p) => ((Math.atan2(-p.dir[2], p.dir[0]) * 180) / Math.PI + 360) % 360;
const gap = (a, b) => Math.abs(((a - b + 540) % 360) - 180);
const cross = (a, b) => [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]];
const dot = (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
const times = (p) => p.dir.map((v) => v * p.r);
const norm = (v) => Math.hypot(...v);

for (const id of o.PLANET_IDS) {
  const at = (t) => times(o.planetAt(id, t));
  const speed = (t) => at(t + 0.5).map((v, i) => v - at(t - 0.5)[i]);
  // Second law: the same area every day. Anticlockwise seen from the north.
  const areas = [0, 40, 200, 3000].map((t) => cross(at(t), speed(t)));
  for (const a of areas) { assert(a[1] > 0, id); assert(Math.abs(norm(a) / norm(areas[0]) - 1) < 1e-2, id); }
  // The Sun's pull: the path bends towards the Sun by 1/r².
  const pull = at(11).map((v, i) => v - 2 * at(10)[i] + at(9)[i]);
  const r = norm(at(10));
  assert(Math.abs((-dot(pull, at(10)) / r) / (2.9591e-4 / r ** 2) - 1) < 0.02, `${id} pull`);
}
// Known days: equinox, solstice, Earth nearest the Sun, new and full moons with eclipses, and Mars opposite the Sun.
assert(gap(lon(o.planetAt("earth", day(2026, 3, 20) + 0.6)), 180) < 0.6, "equinox");
assert(o.planetAt("earth", day(2027, 1, 3)).r < 0.9835, "Earth nearest");
const sunFromEarth = (t) => (lon(o.planetAt("earth", t)) + 180) % 360;
assert(gap(lon(o.moonAt(day(2026, 8, 12) + 0.74)), sunFromEarth(day(2026, 8, 12) + 0.74)) < 2, "eclipse of the Sun");
assert(gap(lon(o.moonAt(day(2026, 3, 3) + 0.48)), sunFromEarth(day(2026, 3, 3) + 0.48) + 180) < 2, "eclipse of the Moon");
assert(gap(lon(o.planetAt("mars", day(2027, 2, 19) + 0.6)), lon(o.planetAt("earth", day(2027, 2, 19) + 0.6))) < 1, "Mars");
// Poles: how far each leans from its own orbit's pole.
const lean = { mercury: 0.03, venus: 2.64, earth: 23.44, mars: 25.19, jupiter: 3.13, saturn: 26.73, uranus: 82.23, neptune: 28.32 };
for (const [id, want] of Object.entries(lean)) {
  const n = cross(times(o.planetAt(id, 0)), times(o.planetAt(id, 0.2 * 365 * o.planetAt(id, 0).r ** 1.5)));
  const [ra, dec] = o.spinOf(id);
  const got = (Math.acos(dot(n, o.skyDirection(ra, dec)) / norm(n)) * 180) / Math.PI;
  assert(Math.abs(got - want) < 0.6, `${id} leans ${got}`);
}
// December: the north leans away from the Sun.
assert(dot(o.planetAt("earth", day(2026, 12, 21)).dir, o.skyDirection(0, 90)) > 0.39, "winter");
// Comets fall faster the nearer they are, and swing out again.
const visitor = { q: 0.5, e: 0.985, i: 120, node: 40, peri: 70, at: 0 };
const near = (c, t) => o.cometAt(c, t).r;
const pace = (t) => norm(times(o.cometAt(visitor, t + 0.5)).map((v, i) => v - times(o.cometAt(visitor, t - 0.5))[i]));
assert(pace(0) > pace(-20) && pace(-20) > pace(-200) * 1.5 && Math.abs(pace(60) / pace(-60) - 1) < 1e-6);
assert(Math.abs(near(visitor, 0) - 0.5) < 1e-6 && Math.abs(near(visitor, 90) - near(visitor, -90)) < 1e-6);
assert(Math.abs(near(o.ENCKE, o.ENCKE.at + 603.9) - 4.1) < 0.1, "Encke farthest");
console.log("orbits: all right");
