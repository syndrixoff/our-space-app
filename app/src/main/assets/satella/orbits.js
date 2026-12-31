// Where everything is on a given day, from Kepler's laws and published orbits. No drawing here, so it can be checked by
// itself: node tools/orbits_check.mjs
//
// Directions are ecliptic (x to the March equinox, z to the north), turned into three.js's (x, z, -y): seen from the
// north, everything goes round anticlockwise. Angles are in degrees, distances in AU, days count from J2000.

const RAD = Math.PI / 180;
export const daysSince2000 = (epochMs) => epochMs / 86400000 - 10957.5;

// a, e, inclination, mean longitude, longitude of perihelion, node, and degrees a century (Standish, J2000).
const PLANETS = {
  mercury: [0.38709927, 0.20563593, 7.00497902, 252.2503235, 77.45779628, 48.33076593, 149472.67411175],
  venus: [0.72333566, 0.00677672, 3.39467605, 181.9790995, 131.60246718, 76.67984255, 58517.81538729],
  earth: [1.00000261, 0.01671123, -0.00001531, 100.46457166, 102.93768193, 0, 35999.37244981],
  mars: [1.52371034, 0.0933941, 1.84969142, -4.55343205, -23.94362959, 49.55953891, 19140.30268499],
  jupiter: [5.202887, 0.04838624, 1.30439695, 34.39644051, 14.72847983, 100.47390909, 3034.74612775],
  saturn: [9.53667594, 0.05386179, 2.48599187, 49.95424423, 92.59887831, 113.66242448, 1222.49362201],
  uranus: [19.18916464, 0.04725744, 0.77263783, 313.23810451, 170.9542763, 74.01692503, 428.48202785],
  neptune: [30.06992276, 0.00859048, 1.77004347, -55.12002969, 44.96476227, 131.78422574, 218.45945325],
};

// The north pole's right ascension and declination, and days for one turn; negative turns the other way (IAU).
const SPINS = {
  sun: [286.13, 63.87, 25.38],
  mercury: [281.01, 61.41, 58.646],
  venus: [272.76, 67.16, -243.02],
  earth: [0, 90, 0.99727],
  mars: [317.68, 52.89, 1.02596],
  jupiter: [268.06, 64.5, 0.41354],
  saturn: [40.59, 83.54, 0.44401],
  uranus: [257.31, -15.18, -0.71833],
  neptune: [299.36, 43.46, 0.67125],
};

/** Encke's comet: once round in 3.3 years, nearest the Sun in February 2027. */
export const ENCKE = { q: 0.338, e: 0.8477, i: 11.5, node: 334.0, peri: 187.3, at: daysSince2000(Date.UTC(2027, 1, 10)) };

export const PLANET_IDS = Object.keys(PLANETS);
export const spinOf = (id) => SPINS[id];

/** A direction in the sky (right ascension and declination in degrees) as x, y, z. */
export function skyDirection(ra, dec) {
  const tilt = 23.43928 * RAD;
  const [x, y, z] = [Math.cos(dec * RAD) * Math.cos(ra * RAD), Math.cos(dec * RAD) * Math.sin(ra * RAD), Math.sin(dec * RAD)];
  return [x, z * Math.cos(tilt) - y * Math.sin(tilt), -(y * Math.cos(tilt) + z * Math.sin(tilt))];
}

/** Kepler's equation: how far round the oval (E) after a share of the time (M). Radians. */
function anomaly(M, e) {
  M = ((((M + Math.PI) % (2 * Math.PI)) + 2 * Math.PI) % (2 * Math.PI)) - Math.PI;
  // Halving always gets there, also for comets, whose ovals are so long that quicker ways can miss.
  let low = Math.min(M, 0) - e - 0.01, high = Math.max(M, 0) + e + 0.01;
  for (let n = 0; n < 48; n++) {
    const E = (low + high) / 2;
    if (E - e * Math.sin(E) < M) low = E; else high = E;
  }
  return (low + high) / 2;
}

/** The point of an orbit at E: its direction, and how far from the Sun. */
function point(E, a, e, i, node, peri) {
  const x = a * (Math.cos(E) - e), y = a * Math.sqrt(1 - e * e) * Math.sin(E);
  const r = Math.hypot(x, y);
  const u = Math.atan2(y, x) + peri * RAD;
  const [cu, su, cn, sn] = [Math.cos(u), Math.sin(u), Math.cos(node * RAD), Math.sin(node * RAD)];
  const ci = Math.cos(i * RAD), si = Math.sin(i * RAD);
  return { dir: [cn * cu - sn * su * ci, su * si, -(sn * cu + cn * su * ci)], r };
}

/** A planet on a day: direction from the Sun, r in AU, and near = r / its average distance. */
export function planetAt(id, day) {
  const [a, e, i, L, w, node, rate] = PLANETS[id];
  const p = point(anomaly((L + (rate * day) / 36525 - w) * RAD, e), a, e, i, node, w - node);
  return { ...p, near: p.r / a };
}

export function planetPath(id, steps) {
  const [a, e, i, , w, node] = PLANETS[id];
  return Array.from({ length: steps }, (_, n) => {
    const p = point((n / steps) * 2 * Math.PI, a, e, i, node, w - node);
    return { ...p, near: p.r / a };
  });
}

/** A comet by its nearest distance q and the day it is there. */
export function cometAt(c, day) {
  const a = c.q / (1 - c.e);
  return point(anomaly((2 * Math.PI * (day - c.at)) / (365.25636 * a ** 1.5), c.e), a, c.e, c.i, c.node, c.peri);
}

export function cometPath(c, steps) {
  return Array.from({ length: steps }, (_, n) => point((n / steps) * 2 * Math.PI, c.q / (1 - c.e), c.e, c.i, c.node, c.peri));
}

/** The Moon from the Earth. Its oval turns slowly, so the path is the one of that day. near = 1 on average. */
function moonOn(day, longitude) {
  const M = (134.963 + 13.064993 * day) * RAD;
  const mean = 218.316 + 13.176396 * day;
  const lon = longitude ?? (mean + 6.289 * Math.sin(M) + 0.214 * Math.sin(2 * M)) * RAD;
  const nearest = mean * RAD - M;
  const node = (mean - 93.272 - 13.22935 * day) * RAD;
  const lat = 5.128 * RAD * Math.sin(lon - node);
  return {
    dir: [Math.cos(lat) * Math.cos(lon), Math.sin(lat), -Math.cos(lat) * Math.sin(lon)],
    near: (1 - 0.0549 ** 2) / (1 + 0.0549 * Math.cos(lon - nearest)),
    lon,
  };
}
export const moonAt = (day) => moonOn(day);
export const moonPath = (day, steps) => Array.from({ length: steps }, (_, n) => moonOn(day, (n / steps) * 2 * Math.PI));
