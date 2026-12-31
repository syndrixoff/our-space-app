// Makes app/src/main/assets/map/world.bin, the world map that shows without any internet.
//   node tools/world_map.mjs <folder with the three Natural Earth files below>
// Natural Earth 5.1.2 (naturalearthdata.com) is in the public domain. Coasts, big lakes and names only: borders are left
// out on purpose, since which ones are right is disputed and depends on where the reader lives.
import fs from "node:fs";

const from = process.argv[2];
const read = (name) => JSON.parse(fs.readFileSync(`${from}/${name}.geojson`)).features;
const x = (lon) => ((lon + 180) / 360) * 256;
const y = (lat) => {
  const r = (Math.max(-85.05, Math.min(85.05, lat)) * Math.PI) / 180;
  return ((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2) * 256;
};
const rings = (f) => (f.geometry.type === "Polygon" ? [f.geometry.coordinates] : f.geometry.coordinates).flat();

// Douglas-Peucker: drops points that move the line less than half a pixel at zoom 3 and 512 px a tile.
function simpler(p, most = 0.03) {
  const keep = new Uint8Array(p.length);
  keep[0] = keep[p.length - 1] = 1;
  const todo = [[0, p.length - 1]];
  while (todo.length) {
    const [a, b] = todo.pop();
    const [dx, dy] = [p[b][0] - p[a][0], p[b][1] - p[a][1]];
    const long = Math.hypot(dx, dy);
    let far = 0, at = -1;
    for (let i = a + 1; i < b; i++) {
      const [ex, ey] = [p[i][0] - p[a][0], p[i][1] - p[a][1]];
      const d = long < 1e-9 ? Math.hypot(ex, ey) : Math.abs(ex * dy - ey * dx) / long;
      if (d > far) [far, at] = [d, i];
    }
    if (far > most) { keep[at] = 1; todo.push([a, at], [at, b]); }
  }
  return p.filter((_, i) => keep[i]);
}

const parts = [];
const u8 = (v) => parts.push(Buffer.from([v]));
const u16 = (v) => { const b = Buffer.alloc(2); b.writeUInt16BE(Math.max(0, Math.min(65535, Math.round(v)))); parts.push(b); };
function shapes(features) {
  const all = features.flatMap(rings).map((r) => simpler(r.map(([lon, lat]) => [x(lon), y(lat)]))).filter((r) => {
    const xs = r.map((p) => p[0]), ys = r.map((p) => p[1]);
    return r.length > 3 && Math.max(Math.max(...xs) - Math.min(...xs), Math.max(...ys) - Math.min(...ys)) > 0.09;
  });
  u16(all.length);
  for (const r of all) { u16(r.length); for (const [px, py] of r) { u16(px * 256); u16(py * 256); } }
  console.log(all.length, "shapes,", all.reduce((n, r) => n + r.length, 0), "points");
}
shapes(read("ne_50m_land"));
shapes(read("ne_50m_lakes").filter((f) => f.properties.scalerank <= 1));
const names = read("ne_110m_admin_0_countries").map((f) => f.properties).filter((p) => p.MIN_LABEL <= 5).sort((a, b) => a.MIN_LABEL - b.MIN_LABEL || b.POP_EST - a.POP_EST);
u16(names.length);
for (const p of names) {
  const name = Buffer.from({ "United States of America": "United States", "Dem. Rep. Congo": "DR Congo" }[p.NAME] ?? p.NAME);
  u16(x(p.LABEL_X) * 256); u16(y(p.LABEL_Y) * 256); u8(Math.round(p.MIN_LABEL * 10)); u8(name.length); parts.push(name);
}
fs.mkdirSync("app/src/main/assets/map", { recursive: true });
fs.writeFileSync("app/src/main/assets/map/world.bin", Buffer.concat(parts));
console.log(names.length, "names,", Buffer.concat(parts).length, "bytes");
