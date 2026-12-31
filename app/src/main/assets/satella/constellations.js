// Authentic major constellations with J2000-style celestial coordinates (RA in hours, Dec in degrees)
// Converted to 3D unit-sphere vectors on the celestial dome.

import { skyDirection } from './orbits.js';

export const CONSTELLATIONS = [
  {
    name: "Orion",
    stars: [
      [5.92, 7.41, "Betelgeuse"],
      [5.42, 6.35, "Bellatrix"],
      [5.53, -0.30, "Mintaka"],
      [5.60, -1.20, "Alnilam"],
      [5.68, -1.94, "Alnitak"],
      [5.79, -9.67, "Saiph"],
      [5.24, -8.20, "Rigel"],
    ],
    lines: [[0,1],[0,4],[1,2],[2,3],[3,4],[2,6],[4,5],[5,6]],
  },
  {
    name: "Ursa Major",
    stars: [
      [11.06, 61.75, "Dubhe"],
      [11.03, 56.38, "Merak"],
      [11.90, 53.69, "Phecda"],
      [12.26, 57.03, "Megrez"],
      [12.90, 55.96, "Alioth"],
      [13.40, 54.93, "Mizar"],
      [13.79, 49.31, "Alkaid"],
    ],
    lines: [[0,1],[1,2],[2,3],[3,0],[3,4],[4,5],[5,6]],
  },
  {
    name: "Cassiopeia",
    stars: [
      [0.15, 59.15, "Caph"],
      [0.68, 56.54, "Schedar"],
      [0.95, 60.72, "Gamma Cas"],
      [1.43, 60.24, "Ruchbah"],
      [1.91, 63.67, "Segin"],
    ],
    lines: [[0,1],[1,2],[2,3],[3,4]],
  },
  {
    name: "Scorpius",
    stars: [
      [16.01, -22.62, "Dschubba"],
      [16.09, -19.81, "Acrab"],
      [16.49, -26.43, "Antares"],
      [16.84, -34.29, "Epsilon Sco"],
      [17.20, -43.24, "Sargas"],
      [17.56, -37.10, "Shaula"],
    ],
    lines: [[1,0],[0,2],[2,3],[3,4],[4,5]],
  },
  {
    name: "Cygnus",
    stars: [
      [20.69, 45.28, "Deneb"],
      [20.37, 40.26, "Sadr"],
      [19.51, 27.96, "Albireo"],
      [19.75, 45.13, "Delta Cyg"],
      [20.77, 33.97, "Gienah"],
    ],
    lines: [[0,1],[1,2],[3,1],[1,4]],
  },
  {
    name: "Lyra",
    stars: [
      [18.62, 38.78, "Vega"],
      [18.83, 33.36, "Sheliak"],
      [18.98, 32.69, "Sulafat"],
      [18.91, 36.90, "Delta Lyr"],
      [18.74, 37.60, "Zeta Lyr"],
    ],
    lines: [[0,4],[4,1],[1,2],[2,3],[3,4]],
  },
  {
    name: "Leo",
    stars: [
      [10.14, 11.97, "Regulus"],
      [10.33, 19.84, "Algieba"],
      [9.76, 23.77, "Algenubi"],
      [11.24, 20.52, "Zosma"],
      [11.82, 14.57, "Denebola"],
      [11.24, 15.43, "Chertan"],
    ],
    lines: [[2,1],[1,0],[0,5],[5,4],[4,3],[3,1]],
  },
  {
    name: "Taurus",
    stars: [
      [4.60, 16.51, "Aldebaran"],
      [5.44, 28.61, "Elnath"],
      [5.63, 21.14, "Tianguan"],
      [4.33, 15.63, "Hyadum I"],
      [3.79, 24.11, "Alcyone"],
    ],
    lines: [[1,0],[0,3],[3,4],[0,2]],
  },
  {
    name: "Gemini",
    stars: [
      [7.58, 31.89, "Castor"],
      [7.76, 28.03, "Pollux"],
      [6.63, 16.40, "Alhena"],
      [6.38, 22.51, "Tejat"],
      [7.07, 20.57, "Mekbuda"],
    ],
    lines: [[0,1],[0,3],[1,4],[4,2]],
  },
  {
    name: "Pegasus",
    stars: [
      [23.08, 15.21, "Markab"],
      [23.06, 28.08, "Scheat"],
      [0.14, 29.09, "Alpheratz"],
      [0.22, 15.18, "Algenib"],
      [21.74, 9.88, "Enif"],
    ],
    lines: [[0,1],[1,2],[2,3],[3,0],[0,4]],
  },
  {
    name: "Aquila",
    stars: [
      [19.85, 8.87, "Altair"],
      [19.77, 10.61, "Tarazed"],
      [19.92, 6.41, "Alshain"],
      [19.09, 13.86, "Deneb el Okab"],
      [19.42, 3.11, "Delta Aql"],
    ],
    lines: [[1,0],[0,2],[3,0],[0,4]],
  },
  {
    name: "Canis Major",
    stars: [
      [6.75, -16.72, "Sirius"],
      [6.38, -17.96, "Mirzam"],
      [6.98, -28.97, "Adhara"],
      [7.14, -26.39, "Wezen"],
      [7.40, -29.30, "Aludra"],
    ],
    lines: [[1,0],[0,3],[3,2],[3,4]],
  },
  {
    name: "Crux",
    stars: [
      [12.44, -63.10, "Acrux"],
      [12.52, -57.11, "Gacrux"],
      [12.80, -59.69, "Mimosa"],
      [12.25, -58.75, "Imai"],
    ],
    lines: [[0,1],[2,3]],
  },
  {
    name: "Ursa Minor",
    stars: [
      [2.53, 89.26, "Polaris"],
      [14.85, 74.16, "Kochab"],
      [15.35, 71.83, "Pherkad"],
      [16.77, 82.04, "Yildun"],
      [15.73, 77.79, "Zeta UMi"],
    ],
    lines: [[0,3],[3,4],[4,1],[1,2],[2,4]],
  },
];

/** In the planets' own frame, so the Earth's axis points at Polaris and nothing is mirrored. */
export function raDecToVec3(raHours, decDeg, radius) {
  const [x, y, z] = skyDirection(raHours * 15, decDeg);
  return { x: x * radius, y: y * radius, z: z * radius };
}
