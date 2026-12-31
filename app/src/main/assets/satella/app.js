import * as THREE from './vendor/three.module.min.js';
import { OrbitControls } from './vendor/OrbitControls.js';
import { GLTFLoader } from './vendor/GLTFLoader.js';
import { CONSTELLATIONS, raDecToVec3 } from './constellations.js';
import {
  ENCKE, PLANET_IDS, cometAt, cometPath, daysSince2000, moonAt, moonPath, planetAt, planetPath, skyDirection, spinOf,
} from './orbits.js';

// ============================================================================
// Celestial Catalog (Real astronomical data + cinema-grade visual scale)
// ============================================================================
const BODIES = [
  {
    id: 'sun',
    name: 'Sun',
    type: 'G-Type Main-Sequence Star',
    color: '#ffb84d',
    radius: 5.2,
    orbitRadius: 0,
    texture: './textures/sun.jpg',
    distanceText: '0 AU',
    radiusText: '696,340 km',
    orbitText: '230M yrs',
    tempText: '5,500°C',
    desc: 'The luminous heart of our solar system, holding 99.86% of its mass in incandescent plasma.',
  },
  {
    id: 'mercury',
    name: 'Mercury',
    type: 'Terrestrial Planet',
    color: '#b8b2a6',
    radius: 0.72,
    orbitRadius: 11.5,
    texture: './textures/mercury.jpg',
    distanceText: '57.9M km',
    radiusText: '2,439 km',
    orbitText: '88 days',
    tempText: '167°C',
    desc: 'A swift, crater-scarred world racing closest to the Sun through extreme thermal swings.',
  },
  {
    id: 'venus',
    name: 'Venus',
    type: 'Terrestrial Planet',
    color: '#e8c488',
    radius: 1.15,
    orbitRadius: 16.5,
    texture: './textures/venus.jpg',
    atmosphere: { color: 0xffd28a, intensity: 0.58 },
    distanceText: '108.2M km',
    radiusText: '6,051 km',
    orbitText: '225 days',
    tempText: '464°C',
    desc: 'Shrouded in golden sulfuric clouds, the brightest planet gleaming in Earth’s twilight sky.',
  },
  {
    id: 'earth',
    name: 'Earth',
    type: 'Terrestrial Planet',
    color: '#5fa8ff',
    radius: 1.32,
    orbitRadius: 23.0,
    texture: './textures/earth.jpg',
    nightTexture: './textures/earth_night.jpg',
    cloudsTexture: './textures/earth_clouds.jpg',
    atmosphere: { color: 0x5ab8ff, intensity: 0.82 },
    distanceText: '149.6M km',
    radiusText: '6,371 km',
    orbitText: '365.25 d',
    tempText: '15°C',
    desc: 'Our pale blue dot — liquid oceans, glowing night-side cities, drifting clouds, and a sapphire sky.',
  },
  {
    id: 'moon',
    name: 'Moon',
    type: 'Natural Satellite',
    color: '#d8dde6',
    parent: 'earth',
    radius: 0.48,
    orbitRadius: 3.15,
    texture: './textures/moon.jpg',
    distanceText: '384,400 km',
    radiusText: '1,737 km',
    orbitText: '27.3 days',
    tempText: '-20°C',
    desc: 'Earth’s silver companion — ancient basaltic seas, quiet craters, and timeless tidal pull.',
  },
  {
    id: 'mars',
    name: 'Mars',
    type: 'Terrestrial Planet',
    color: '#e0724a',
    radius: 0.96,
    orbitRadius: 30.5,
    texture: './textures/mars.jpg',
    atmosphere: { color: 0xff8052, intensity: 0.44 },
    distanceText: '227.9M km',
    radiusText: '3,389 km',
    orbitText: '687 days',
    tempText: '-65°C',
    desc: 'The Red Planet — home to Olympus Mons, vast rust canyons, and shimmering polar ice caps.',
  },
  {
    id: 'jupiter',
    name: 'Jupiter',
    type: 'Gas Giant',
    color: '#e0b384',
    radius: 3.15,
    orbitRadius: 44.0,
    texture: './textures/jupiter.jpg',
    atmosphere: { color: 0xe8bc88, intensity: 0.32 },
    distanceText: '778.5M km',
    radiusText: '69,911 km',
    orbitText: '11.9 yrs',
    tempText: '-110°C',
    desc: 'Colossal king of planets, banded in swirling ammonia clouds and the centuries-old Great Red Spot.',
  },
  {
    id: 'saturn',
    name: 'Saturn',
    type: 'Gas Giant',
    color: '#ebd39e',
    radius: 2.65,
    orbitRadius: 59.5,
    texture: './textures/saturn.jpg',
    ring: { inner: 3.45, outer: 6.25, texture: './textures/saturn_ring.png' },
    atmosphere: { color: 0xf2d99d, intensity: 0.3 },
    distanceText: '1.43B km',
    radiusText: '58,232 km',
    orbitText: '29.5 yrs',
    tempText: '-140°C',
    desc: 'Adorned by luminous rings of crystalline ice and rock stretching hundreds of thousands of kilometers.',
  },
  {
    id: 'uranus',
    name: 'Uranus',
    type: 'Ice Giant',
    color: '#8ce3ec',
    radius: 1.78,
    orbitRadius: 73.5,
    texture: './textures/uranus.jpg',
    simpleRing: { inner: 2.45, outer: 2.95, color: 0x99e8f2, opacity: 0.28 },
    atmosphere: { color: 0x8ae8f5, intensity: 0.5 },
    distanceText: '2.87B km',
    radiusText: '25,362 km',
    orbitText: '84 yrs',
    tempText: '-195°C',
    desc: 'A pale cyan ice giant rolling sideways along its orbit, encircled by faint ethereal rings.',
  },
  {
    id: 'neptune',
    name: 'Neptune',
    type: 'Ice Giant',
    color: '#4e7dff',
    radius: 1.72,
    orbitRadius: 86.0,
    texture: './textures/neptune.jpg',
    atmosphere: { color: 0x4b7bff, intensity: 0.65 },
    distanceText: '4.50B km',
    radiusText: '24,622 km',
    orbitText: '164.8 yrs',
    tempText: '-200°C',
    desc: 'Deep sapphire winds whip at supersonic speeds across the farthest major world from our Sun.',
  },
];

// Named showcase bright stars for Sky Guide / Stellarium authenticity
const FEATURED_STARS = [
  { name: 'Sirius', ra: 6.75, dec: -16.72 },
  { name: 'Betelgeuse', ra: 5.92, dec: 7.41 },
  { name: 'Rigel', ra: 5.24, dec: -8.20 },
  { name: 'Vega', ra: 18.62, dec: 38.78 },
  { name: 'Polaris', ra: 2.53, dec: 89.26 },
  { name: 'Antares', ra: 16.49, dec: -26.43 },
  { name: 'Altair', ra: 19.85, dec: 8.87 },
  { name: 'Deneb', ra: 20.69, dec: 45.28 },
];

// ============================================================================
// Scene & Renderer Setup
// ============================================================================
const container = document.getElementById('canvas-wrap');
const labelsLayer = document.getElementById('labels-layer');
const infoCard = document.getElementById('info-card');
const tapRipple = document.getElementById('tap-ripple');
const loaderEl = document.getElementById('loader');
const cosmicClockEl = document.getElementById('cosmic-clock');

let secretPlanetId = 'moon';
let bunnyAwake = false;

const scene = new THREE.Scene();
scene.background = new THREE.Color(0x02040a);

const camera = new THREE.PerspectiveCamera(48, window.innerWidth / window.innerHeight, 0.02, 2600);
camera.position.set(24, 38, 76);

const renderer = new THREE.WebGLRenderer({
  antialias: true,
  powerPreference: 'high-performance',
});
renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
renderer.setSize(window.innerWidth, window.innerHeight);
renderer.toneMapping = THREE.ACESFilmicToneMapping;
renderer.toneMappingExposure = 1.04;
renderer.outputColorSpace = THREE.SRGBColorSpace;
container.appendChild(renderer.domElement);

const controls = new OrbitControls(camera, renderer.domElement);
controls.enableDamping = true;
controls.dampingFactor = 0.07;
controls.enablePan = false;
controls.rotateSpeed = 0.72;
controls.zoomSpeed = 0.95;
// The real limits are eased every frame (easeLimits), so changing them never makes the view jump.
controls.minDistance = 0.01;
controls.maxDistance = 1000;

// Balanced Solar Lighting
const ambientLight = new THREE.AmbientLight(0x5a6e9c, 0.62);
scene.add(ambientLight);

const hemiLight = new THREE.HemisphereLight(0xa4c2ff, 0x1d162c, 0.42);
scene.add(hemiLight);

const sunLight = new THREE.PointLight(0xfff0d8, 2.08, 450, 0.16);
sunLight.position.set(0, 0, 0);
scene.add(sunLight);

// Loading Manager
const loadingManager = new THREE.LoadingManager();
let initialLoaded = false;
let tourWanted = false;
const hideLoader = () => {
  if (initialLoaded) return;
  initialLoaded = true;
  loaderEl.classList.add('done');
  setTimeout(() => loaderEl.remove(), 600);
  if (tourWanted) setTimeout(() => startTour(), 650);
};
loadingManager.onLoad = () => setTimeout(hideLoader, 180);
setTimeout(hideLoader, 2600);

const texLoader = new THREE.TextureLoader(loadingManager);
function loadTex(url) {
  const t = texLoader.load(url);
  t.colorSpace = THREE.SRGBColorSpace;
  t.anisotropy = Math.min(8, renderer.capabilities.getMaxAnisotropy());
  return t;
}

// ============================================================================
// 1. Volumetric Milky Way Galaxy + Nebula GLSL Skydome + Spectral Stars
// ============================================================================
const milkyWayTex = loadTex('./textures/milkyway.jpg');
const skyGeo = new THREE.SphereGeometry(980, 64, 48);
const skyMat = new THREE.ShaderMaterial({
  uniforms: {
    uTex: { value: milkyWayTex },
  },
  vertexShader: `
    varying vec2 vUv;
    varying vec3 vDir;
    void main() {
      vUv = uv;
      vDir = normalize(position);
      gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
    }
  `,
  fragmentShader: `
    uniform sampler2D uTex;
    varying vec2 vUv;
    varying vec3 vDir;

    float hash(vec3 p) {
      p = fract(p * 0.3183099 + 0.1);
      p *= 17.0;
      return fract(p.x * p.y * p.z * (p.x + p.y + p.z));
    }

    float noise(vec3 x) {
      vec3 i = floor(x);
      vec3 f = fract(x);
      f = f * f * (3.0 - 2.0 * f);
      return mix(
        mix(mix(hash(i + vec3(0,0,0)), hash(i + vec3(1,0,0)), f.x),
            mix(hash(i + vec3(0,1,0)), hash(i + vec3(1,1,0)), f.x), f.y),
        mix(mix(hash(i + vec3(0,0,1)), hash(i + vec3(1,0,1)), f.x),
            mix(hash(i + vec3(0,1,1)), hash(i + vec3(1,1,1)), f.x), f.y),
        f.z
      );
    }

    float fbm(vec3 p) {
      float v = 0.0;
      float a = 0.5;
      for (int i = 0; i < 4; i++) {
        v += a * noise(p);
        p = p * 2.04 + vec3(13.1, 7.7, 5.3);
        a *= 0.5;
      }
      return v;
    }

    void main() {
      vec3 texCol = texture2D(uTex, vUv).rgb * 1.45;

      // Tilted galactic plane for rich volumetric Milky Way band
      vec3 d = normalize(vDir);
      float plane = abs(dot(d, normalize(vec3(0.45, 0.78, -0.43))));
      float band = exp(-plane * plane * 13.5);

      float n1 = fbm(d * 5.2);
      float n2 = fbm(d * 11.5 + vec3(n1 * 1.8));
      float dustRift = smoothstep(0.36, 0.68, fbm(d * 8.5 + vec3(2.4)));

      vec3 coreGold = vec3(0.38, 0.28, 0.20);
      vec3 nebulaBlue = vec3(0.10, 0.20, 0.44);
      vec3 nebulaViolet = vec3(0.24, 0.11, 0.36);

      vec3 galaxyGlow = mix(nebulaBlue, coreGold, smoothstep(0.35, 0.85, n1));
      galaxyGlow = mix(galaxyGlow, nebulaViolet, smoothstep(0.55, 0.92, n2) * 0.55);
      galaxyGlow *= band * (0.45 + 0.9 * n2) * (1.0 - 0.52 * dustRift * exp(-plane * plane * 55.0));

      // Subtle deep-space cosmic ambient nebula pockets
      vec3 deepPocket = mix(vec3(0.015, 0.028, 0.075), vec3(0.06, 0.03, 0.11), n1) * smoothstep(0.48, 0.88, n2) * 0.45;

      vec3 finalCol = texCol + galaxyGlow * 0.85 + deepPocket;
      gl_FragColor = vec4(finalCol, 1.0);
    }
  `,
  side: THREE.BackSide,
  depthWrite: false,
});
const skyMesh = new THREE.Mesh(skyGeo, skyMat);
skyMesh.rotation.y = 0.85;
scene.add(skyMesh);

// 6,000 Procedural Spectral Twinkling Stars
function createStarfield() {
  const count = 6000;
  const positions = new Float32Array(count * 3);
  const colors = new Float32Array(count * 3);
  const sizes = new Float32Array(count);
  const phases = new Float32Array(count);

  const spectralColors = [
    new THREE.Color(0x9bb8ff),
    new THREE.Color(0xcad8ff),
    new THREE.Color(0xffffff),
    new THREE.Color(0xfff4d8),
    new THREE.Color(0xffd2a1),
    new THREE.Color(0xffb58a),
  ];

  for (let i = 0; i < count; i++) {
    const r = 420 + Math.random() * 480;
    const u = Math.random();
    const v = Math.random();
    const theta = u * 2.0 * Math.PI;
    const phi = Math.acos(2.0 * v - 1.0);

    positions[i * 3] = r * Math.sin(phi) * Math.cos(theta);
    positions[i * 3 + 1] = r * Math.cos(phi);
    positions[i * 3 + 2] = r * Math.sin(phi) * Math.sin(theta);

    const col = spectralColors[Math.floor(Math.pow(Math.random(), 0.9) * spectralColors.length)];
    const brightness = 0.62 + Math.random() * 0.38;
    colors[i * 3] = col.r * brightness;
    colors[i * 3 + 1] = col.g * brightness;
    colors[i * 3 + 2] = col.b * brightness;

    sizes[i] = Math.pow(Math.random(), 3.2) * 5.6 + 1.2;
    phases[i] = Math.random() * Math.PI * 2;
  }

  const geo = new THREE.BufferGeometry();
  geo.setAttribute('position', new THREE.BufferAttribute(positions, 3));
  geo.setAttribute('color', new THREE.BufferAttribute(colors, 3));
  geo.setAttribute('aSize', new THREE.BufferAttribute(sizes, 1));
  geo.setAttribute('aPhase', new THREE.BufferAttribute(phases, 1));

  const mat = new THREE.ShaderMaterial({
    uniforms: {
      uTime: { value: 0 },
      uPixelRatio: { value: Math.min(window.devicePixelRatio || 1, 2) },
    },
    vertexShader: `
      attribute float aSize;
      attribute float aPhase;
      varying vec3 vColor;
      varying float vTwinkle;
      uniform float uTime;
      uniform float uPixelRatio;
      void main() {
        vColor = color;
        vTwinkle = 0.70 + 0.30 * sin(uTime * 1.9 + aPhase);
        vec4 mvPosition = modelViewMatrix * vec4(position, 1.0);
        gl_PointSize = aSize * uPixelRatio * (350.0 / -mvPosition.z);
        gl_PointSize = clamp(gl_PointSize, 1.1, 13.0);
        gl_Position = projectionMatrix * mvPosition;
      }
    `,
    fragmentShader: `
      varying vec3 vColor;
      varying float vTwinkle;
      void main() {
        float d = length(gl_PointCoord - vec2(0.5));
        if (d > 0.5) discard;
        float core = exp(-d * d * 26.0);
        float halo = smoothstep(0.5, 0.0, d) * 0.45;
        gl_FragColor = vec4(vColor, (core + halo) * vTwinkle);
      }
    `,
    transparent: true,
    depthWrite: false,
    blending: THREE.AdditiveBlending,
    vertexColors: true,
  });

  scene.add(new THREE.Points(geo, mat));
  return mat;
}
const starMaterial = createStarfield();

// ============================================================================
// 2. 14 Authentic 3D Constellations + Named Bright Stars
// ============================================================================
const constellationGroup = new THREE.Group();
const constellationLabels = [];
const starLabels = [];
scene.add(constellationGroup);

function buildConstellations() {
  const domeR = 540;
  const linePositions = [];
  const starPositions = [];

  for (const c of CONSTELLATIONS) {
    const pts = c.stars.map(([ra, dec]) => raDecToVec3(ra, dec, domeR));
    let cx = 0, cy = 0, cz = 0;
    for (const p of pts) {
      starPositions.push(p.x, p.y, p.z);
      cx += p.x; cy += p.y; cz += p.z;
    }
    cx /= pts.length; cy /= pts.length; cz /= pts.length;

    for (const [a, b] of c.lines) {
      const pa = pts[a];
      const pb = pts[b];
      linePositions.push(pa.x, pa.y, pa.z, pb.x, pb.y, pb.z);
    }

    const el = document.createElement('div');
    el.className = 'sky-label';
    el.textContent = c.name;
    labelsLayer.appendChild(el);
    constellationLabels.push({ name: c.name, el, pos: new THREE.Vector3(cx, cy, cz) });
  }

  for (const s of FEATURED_STARS) {
    const p = raDecToVec3(s.ra, s.dec, domeR);
    const el = document.createElement('div');
    el.className = 'star-name-label';
    el.textContent = s.name;
    labelsLayer.appendChild(el);
    starLabels.push({ el, pos: new THREE.Vector3(p.x, p.y, p.z) });
  }

  const lineGeo = new THREE.BufferGeometry();
  lineGeo.setAttribute('position', new THREE.Float32BufferAttribute(linePositions, 3));
  const lineMat = new THREE.LineBasicMaterial({
    color: 0x7cb8ff,
    transparent: true,
    opacity: 0.34,
    blending: THREE.AdditiveBlending,
    depthWrite: false,
  });
  constellationGroup.add(new THREE.LineSegments(lineGeo, lineMat));

  const starTexCanvas = document.createElement('canvas');
  starTexCanvas.width = 64;
  starTexCanvas.height = 64;
  const sCtx = starTexCanvas.getContext('2d');
  const sGrad = sCtx.createRadialGradient(32, 32, 1, 32, 32, 30);
  sGrad.addColorStop(0.0, 'rgba(255,255,255,1)');
  sGrad.addColorStop(0.24, 'rgba(210,235,255,0.92)');
  sGrad.addColorStop(0.6, 'rgba(130,185,255,0.28)');
  sGrad.addColorStop(1.0, 'rgba(0,0,0,0)');
  sCtx.fillStyle = sGrad;
  sCtx.fillRect(0, 0, 64, 64);

  const starGeo = new THREE.BufferGeometry();
  starGeo.setAttribute('position', new THREE.Float32BufferAttribute(starPositions, 3));
  const starMat = new THREE.PointsMaterial({
    color: 0xeaf5ff,
    map: new THREE.CanvasTexture(starTexCanvas),
    size: 14.0,
    sizeAttenuation: true,
    transparent: true,
    opacity: 0.96,
    blending: THREE.AdditiveBlending,
    depthWrite: false,
  });
  constellationGroup.add(new THREE.Points(starGeo, starMat));
}
buildConstellations();

// ============================================================================
// 3. Shaders: Atmosphere Fresnel, Earth Day/Night City Lights, Animated Sun
// ============================================================================
function createAtmosphereMesh(radius, hexColor, intensity = 0.6) {
  const geo = new THREE.SphereGeometry(radius * 1.055, 48, 32);
  const mat = new THREE.ShaderMaterial({
    uniforms: {
      uColor: { value: new THREE.Color(hexColor) },
      uIntensity: { value: intensity },
    },
    vertexShader: `
      varying vec3 vNormal;
      varying vec3 vViewDir;
      void main() {
        vec4 mvPos = modelViewMatrix * vec4(position, 1.0);
        vNormal = normalize(normalMatrix * normal);
        vViewDir = normalize(-mvPos.xyz);
        gl_Position = projectionMatrix * mvPos;
      }
    `,
    fragmentShader: `
      uniform vec3 uColor;
      uniform float uIntensity;
      varying vec3 vNormal;
      varying vec3 vViewDir;
      void main() {
        float fresnel = pow(1.0 - max(dot(vNormal, vViewDir), 0.0), 3.0);
        gl_FragColor = vec4(uColor, fresnel * uIntensity);
      }
    `,
    transparent: true,
    blending: THREE.AdditiveBlending,
    side: THREE.FrontSide,
    depthWrite: false,
  });
  return new THREE.Mesh(geo, mat);
}

function createEarthMaterial(dayTex, nightTex) {
  return new THREE.ShaderMaterial({
    uniforms: {
      uDayTex: { value: dayTex },
      uNightTex: { value: nightTex },
      uSunPos: { value: new THREE.Vector3(0, 0, 0) },
    },
    vertexShader: `
      varying vec2 vUv;
      varying vec3 vWorldNormal;
      varying vec3 vWorldPos;
      void main() {
        vUv = uv;
        vec4 wp = modelMatrix * vec4(position, 1.0);
        vWorldPos = wp.xyz;
        vWorldNormal = normalize(mat3(modelMatrix) * normal);
        gl_Position = projectionMatrix * viewMatrix * wp;
      }
    `,
    fragmentShader: `
      uniform sampler2D uDayTex;
      uniform sampler2D uNightTex;
      uniform vec3 uSunPos;
      varying vec2 vUv;
      varying vec3 vWorldNormal;
      varying vec3 vWorldPos;
      void main() {
        vec3 N = normalize(vWorldNormal);
        vec3 L = normalize(uSunPos - vWorldPos);
        float ndotl = dot(N, L);
        float dayFactor = smoothstep(-0.18, 0.28, ndotl);
        float nightFactor = smoothstep(0.12, -0.25, ndotl);

        vec3 dayCol = texture2D(uDayTex, vUv).rgb * (0.28 + 0.92 * max(ndotl, 0.0));
        vec3 nightCol = texture2D(uNightTex, vUv).rgb * vec3(1.15, 0.95, 0.72) * 1.15;

        // Subtle warm twilight band at the day/night terminator
        float twilight = exp(-ndotl * ndotl * 28.0) * 0.16;
        vec3 col = mix(nightCol * nightFactor + dayCol * 0.18, dayCol, dayFactor) + vec3(0.95, 0.45, 0.22) * twilight;
        gl_FragColor = vec4(col, 1.0);
      }
    `,
  });
}

let sunShaderMat = null;
function createSunMaterial(sunTex) {
  sunShaderMat = new THREE.ShaderMaterial({
    uniforms: {
      uTex: { value: sunTex },
      uTime: { value: 0 },
    },
    vertexShader: `
      varying vec2 vUv;
      varying vec3 vNormal;
      varying vec3 vViewDir;
      void main() {
        vUv = uv;
        vec4 mvPos = modelViewMatrix * vec4(position, 1.0);
        vNormal = normalize(normalMatrix * normal);
        vViewDir = normalize(-mvPos.xyz);
        gl_Position = projectionMatrix * mvPos;
      }
    `,
    fragmentShader: `
      uniform sampler2D uTex;
      uniform float uTime;
      varying vec2 vUv;
      varying vec3 vNormal;
      varying vec3 vViewDir;
      void main() {
        vec2 uv1 = vUv + vec2(uTime * 0.008, sin(vUv.y * 12.0 + uTime * 0.7) * 0.003);
        vec2 uv2 = vUv - vec2(uTime * 0.005, cos(vUv.x * 10.0 - uTime * 0.5) * 0.003);
        vec3 c1 = texture2D(uTex, uv1).rgb;
        vec3 c2 = texture2D(uTex, uv2).rgb;
        vec3 base = mix(c1, c2, 0.42);
        float limb = pow(1.0 - max(dot(vNormal, vViewDir), 0.0), 2.1);
        vec3 plasma = base * 1.12 + vec3(1.0, 0.52, 0.14) * limb * 0.75;
        gl_FragColor = vec4(plasma, 1.0);
      }
    `,
  });
  return sunShaderMat;
}

function createGlowSprite(colorInner, colorOuter, size) {
  const c = document.createElement('canvas');
  c.width = 256;
  c.height = 256;
  const ctx = c.getContext('2d');
  const g = ctx.createRadialGradient(128, 128, 4, 128, 128, 128);
  g.addColorStop(0.0, colorInner);
  g.addColorStop(0.26, colorOuter);
  g.addColorStop(0.62, 'rgba(255, 138, 38, 0.12)');
  g.addColorStop(1.0, 'rgba(0, 0, 0, 0)');
  ctx.fillStyle = g;
  ctx.fillRect(0, 0, 256, 256);

  const sp = new THREE.Sprite(
    new THREE.SpriteMaterial({
      map: new THREE.CanvasTexture(c),
      blending: THREE.AdditiveBlending,
      transparent: true,
      depthWrite: false,
    })
  );
  sp.scale.set(size, size, 1);
  return sp;
}

// ============================================================================
// 4. Solar System Bodies, 3D Instanced Asteroid Belt, Halley Comet & Meteors
// ============================================================================
const bodyMap = new Map();
const orbitLinesGroup = new THREE.Group();
scene.add(orbitLinesGroup);
const clickableBodies = [];
const planetLabels = [];

// The real distances wouldn't fit on a screen, so each orbit is drawn at a size of its own; its shape, slant and timing are real.
const Y_AXIS = new THREE.Vector3(0, 1, 0);
const along = (p, length) => new THREE.Vector3(...p.dir).multiplyScalar(length);
const poleOf = (id) => {
  const [ra, dec] = spinOf(id) ?? [270, 66.56]; // the Moon's axis stands nearly straight on the Earth's path
  return new THREE.Vector3(...skyDirection(ra, dec)).normalize();
};

function createOrbitRing(points, color = 0x5d88d6, opacity = 0.22) {
  return new THREE.LineLoop(
    new THREE.BufferGeometry().setFromPoints(points),
    new THREE.LineBasicMaterial({ color, transparent: true, opacity, depthWrite: false })
  );
}

for (const cfg of BODIES) {
  const pivot = new THREE.Group();
  const group = new THREE.Group();
  pivot.add(group);

  const geo = new THREE.SphereGeometry(cfg.radius, 64, 48);
  let mat;
  if (cfg.id === 'sun') {
    mat = createSunMaterial(loadTex(cfg.texture));
  } else if (cfg.id === 'earth' && cfg.nightTexture) {
    mat = createEarthMaterial(loadTex(cfg.texture), loadTex(cfg.nightTexture));
  } else {
    mat = new THREE.MeshStandardMaterial({
      map: loadTex(cfg.texture),
      roughness: cfg.id === 'moon' || cfg.id === 'mercury' || cfg.id === 'mars' ? 0.92 : 0.72,
      metalness: 0.04,
    });
  }

  const mesh = new THREE.Mesh(geo, mat);
  mesh.userData.bodyId = cfg.id;
  group.add(mesh);
  clickableBodies.push(mesh);

  if (cfg.id === 'sun') {
    group.add(createGlowSprite('rgba(255,250,224,0.95)', 'rgba(255,180,72,0.48)', cfg.radius * 5.8));
    group.add(createAtmosphereMesh(cfg.radius * 1.04, 0xffaa44, 0.8));
  }

  let cloudsMesh = null;
  if (cfg.cloudsTexture) {
    const cGeo = new THREE.SphereGeometry(cfg.radius * 1.016, 56, 40);
    const cMat = new THREE.MeshStandardMaterial({
      alphaMap: loadTex(cfg.cloudsTexture),
      color: 0xffffff,
      transparent: true,
      opacity: 0.68,
      depthWrite: false,
    });
    cloudsMesh = new THREE.Mesh(cGeo, cMat);
    group.add(cloudsMesh);
  }

  if (cfg.atmosphere) {
    group.add(createAtmosphereMesh(cfg.radius, cfg.atmosphere.color, cfg.atmosphere.intensity));
  }

  if (cfg.ring) {
    const rGeo = new THREE.RingGeometry(cfg.ring.inner, cfg.ring.outer, 128);
    const pos = rGeo.attributes.position;
    const uv = rGeo.attributes.uv;
    for (let i = 0; i < pos.count; i++) {
      const dist = Math.hypot(pos.getX(i), pos.getY(i));
      uv.setXY(i, (dist - cfg.ring.inner) / (cfg.ring.outer - cfg.ring.inner), 0.5);
    }
    const ringMesh = new THREE.Mesh(
      rGeo,
      new THREE.MeshStandardMaterial({
        map: loadTex(cfg.ring.texture),
        side: THREE.DoubleSide,
        transparent: true,
        opacity: 0.92,
        roughness: 0.85,
        depthWrite: false,
      })
    );
    // Rings lie over the equator.
    ringMesh.quaternion.setFromUnitVectors(new THREE.Vector3(0, 0, 1), poleOf(cfg.id));
    group.add(ringMesh);
  }

  if (cfg.simpleRing) {
    const ringMesh = new THREE.Mesh(
      new THREE.RingGeometry(cfg.simpleRing.inner, cfg.simpleRing.outer, 96),
      new THREE.MeshBasicMaterial({
        color: cfg.simpleRing.color,
        side: THREE.DoubleSide,
        transparent: true,
        opacity: cfg.simpleRing.opacity,
        depthWrite: false,
      })
    );
    // Rings lie over the equator.
    ringMesh.quaternion.setFromUnitVectors(new THREE.Vector3(0, 0, 1), poleOf(cfg.id));
    group.add(ringMesh);
  }

  if (!cfg.parent) {
    scene.add(pivot);
    if (cfg.orbitRadius > 0) orbitLinesGroup.add(createOrbitRing(planetPath(cfg.id, 256).map((p) => along(p, p.near * cfg.orbitRadius))));
  }

  const labelEl = document.createElement('div');
  labelEl.className = 'planet-label';
  labelEl.textContent = cfg.name;
  labelsLayer.appendChild(labelEl);
  planetLabels.push({ id: cfg.id, el: labelEl });

  bodyMap.set(cfg.id, {
    cfg,
    pivot,
    group,
    mesh,
    cloudsMesh,
    upright: new THREE.Quaternion().setFromUnitVectors(Y_AXIS, poleOf(cfg.id)),
    turned: 0,
    worldPos: new THREE.Vector3(),
  });
}

// Attach Moon to Earth
const earthEntry = bodyMap.get('earth');
const moonEntry = bodyMap.get('moon');
if (earthEntry && moonEntry) {
  earthEntry.group.add(moonEntry.pivot);
  const moonOrbit = createOrbitRing([Y_AXIS], 0x9ec0ff, 0.32);
  earthEntry.group.add(moonOrbit);
  moonEntry.orbitLine = moonOrbit;
}

// 3D Instanced Rocky Asteroid Belt (SpaceEngine / Solar Walk 2 feel)
function createInstancedAsteroidBelt() {
  const count = 150;
  const rockGeo = new THREE.DodecahedronGeometry(0.14, 0);
  const rockMat = new THREE.MeshStandardMaterial({
    color: 0xa49b92,
    roughness: 0.94,
    metalness: 0.08,
  });
  const dummy = new THREE.Object3D();
  const color = new THREE.Color();

  // Six rings, each at its own pace: the inner rocks overtake the outer ones.
  return Array.from({ length: 6 }, (_, ring) => {
    const inst = new THREE.InstancedMesh(rockGeo, rockMat, count);
    for (let i = 0; i < count; i++) {
      const a = Math.random() * Math.PI * 2;
      const r = 34.4 + ((ring + Math.random()) / 6) * 5.6;
      const y = (Math.random() - 0.5) * 1.5;
      dummy.position.set(Math.cos(a) * r, y, Math.sin(a) * r);
      dummy.rotation.set(Math.random() * 6, Math.random() * 6, Math.random() * 6);
      const sx = 0.55 + Math.random() * 1.15;
      const sy = 0.45 + Math.random() * 0.95;
      const sz = 0.55 + Math.random() * 1.15;
      dummy.scale.set(sx, sy, sz);
      dummy.updateMatrix();
      inst.setMatrixAt(i, dummy.matrix);

      const shade = 0.55 + Math.random() * 0.38;
      color.setRGB(shade * 1.05, shade * 0.98, shade * 0.92);
      inst.setColorAt(i, color);
    }
    inst.instanceMatrix.needsUpdate = true;
    if (inst.instanceColor) inst.instanceColor.needsUpdate = true;
    scene.add(inst);
    return { inst, days: 365.25 * (2.2 + ring * 0.2) ** 1.5 };
  });
}
const asteroidBelt = createInstancedAsteroidBelt();

// Comets: Encke's, and two visitors from far out. They fall towards the Sun, swing round it and climb away, and their
// tails always point away from it: sunlight and solar wind push the tail, not the flight.
const KNOTS = [[0, 5.2], ...PLANET_IDS.map((id) => [planetPath(id, 2).reduce((s, p) => s + p.r / 2, 0), bodyMap.get(id).cfg.orbitRadius])];
const steep = (k) => (KNOTS[k + 1][1] - KNOTS[k][1]) / (KNOTS[k + 1][0] - KNOTS[k][0]);
/** How steeply the scale rises at a knot: between the two sides, so that it bends smoothly and never turns back. */
const slope = (k) => {
  if (k === 0) return steep(0);
  if (k === KNOTS.length - 1) return steep(k - 1);
  return (2 * steep(k - 1) * steep(k)) / (steep(k - 1) + steep(k));
};
/** How far out something at r AU is drawn, between the planets it is between. */
function drawnAt(r) {
  const k = Math.min(Math.max(KNOTS.findIndex(([au]) => au > r), 1), KNOTS.length - 1) - 1;
  const [[r0, d0], [r1, d1]] = [KNOTS[k], KNOTS[k + 1]];
  const w = r1 - r0, t = (r - r0) / w;
  return d0 + (d1 - d0) * t * t * (3 - 2 * t) + w * t * (1 - t) * (slope(k) * (1 - t) - slope(k + 1) * t);
}

const tailGeo = new THREE.ConeGeometry(0.7, 1, 32, 1, true);
tailGeo.translate(0, -0.5, 0);
tailGeo.rotateX(-Math.PI / 2);
// Bright at the head, gone at the end.
const tailFade = (() => {
  const c = document.createElement('canvas');
  c.width = 4;
  c.height = 128;
  const ctx = c.getContext('2d');
  const g = ctx.createLinearGradient(0, 0, 0, 128);
  for (let i = 0; i <= 10; i++) g.addColorStop(i / 10, `rgba(150, 215, 255, ${(1 - i / 10) ** 2.5})`);
  ctx.fillStyle = g;
  ctx.fillRect(0, 0, 4, 128);
  return new THREE.CanvasTexture(c);
})();

function createComet(orbit, returns) {
  const group = new THREE.Group();
  const core = createGlowSprite('rgba(235,250,255,0.95)', 'rgba(110,205,255,0.45)', 1);
  const tail = new THREE.Mesh(tailGeo, new THREE.MeshBasicMaterial({
    map: tailFade,
    transparent: true,
    blending: THREE.AdditiveBlending,
    depthWrite: false,
  }));
  group.add(core, tail);
  scene.add(group);
  return { orbit, returns, group, core, tail };
}

const COMET_DAYS = 280; // from too faint to see to its nearest point
function visitor(nearestOn) {
  return { q: 0.35 + Math.random() * 0.9, e: 0.985, i: Math.random() * 180, node: Math.random() * 360, peri: Math.random() * 360, at: nearestOn };
}

const comets = [createComet(ENCKE, true), createComet(null, false), createComet(null, false)];
/** The two visitors arrive a while after now, one after the other. */
function sendVisitors() {
  const today = daysSince2000(Date.now());
  comets[1].orbit = visitor(today + 60);
  comets[2].orbit = visitor(today + 260);
}
sendVisitors();
orbitLinesGroup.add(createOrbitRing(cometPath(ENCKE, 256).map((p) => along(p, drawnAt(p.r))), 0x7fd4ff, 0.12));

function moveComets(day) {
  for (const c of comets) {
    if (!c.returns && day - c.orbit.at > COMET_DAYS) c.orbit = visitor(day + COMET_DAYS + Math.random() * 200);
    const p = cometAt(c.orbit, day);
    // The Sun's warmth makes the glow and the tail, so far out there is neither.
    const warmth = THREE.MathUtils.clamp(1.25 / p.r - 0.3, 0, 1);
    c.group.visible = warmth > 0;
    c.group.position.copy(along(p, drawnAt(p.r)));
    c.core.scale.setScalar(0.8 + 1.7 * warmth);
    c.core.material.opacity = Math.min(1, warmth * 3);
    c.tail.scale.set(0.5 + warmth * 0.5, 0.5 + warmth * 0.5, 1 + 9 * warmth);
    c.tail.material.opacity = 0.6 * warmth;
    c.tail.lookAt(c.group.position.x * 2, c.group.position.y * 2, c.group.position.z * 2);
  }
}

// Shooting stars are grains burning up in air, so there are none in empty space: they fall into the Earth's, and show when
// you are close to it.
const meteors = [];
function spawnMeteor() {
  const r = earthEntry.cfg.radius;
  earthEntry.group.getWorldPosition(earthEntry.worldPos);
  const toCamera = camera.position.clone().sub(earthEntry.worldPos);
  if (toCamera.length() > r * 12) return;
  // Somewhere on the side you see, coming down at a slant.
  const up = toCamera.normalize().add(new THREE.Vector3().randomDirection().multiplyScalar(0.8)).normalize();
  const dir = new THREE.Vector3().randomDirection().cross(up).normalize().addScaledVector(up, -0.35).normalize();
  const start = up.clone().multiplyScalar(r * 1.09);
  const pts = [start.clone().addScaledVector(dir, -r * 0.09), start];
  const geo = new THREE.BufferGeometry().setFromPoints(pts);
  const mat = new THREE.LineBasicMaterial({
    color: 0xdff2ff,
    transparent: true,
    opacity: 0.9,
    blending: THREE.AdditiveBlending,
    depthWrite: false,
  });
  const line = new THREE.Line(geo, mat);
  earthEntry.group.add(line);
  meteors.push({ line, dir, life: 0, maxLife: 0.35 + Math.random() * 0.25 });
}
let nextMeteorIn = 3.5;

// ============================================================================
// 5. Hidden-in-Plain-Sight Mochi 3D Bunny Mascot (mochi.glb)
// ============================================================================
const mochiAnchor = new THREE.Group();
let mochiMixer = null;
let mochiActions = {};
let currentMochiAnim = '';
let mochiHitbox = null;
let mochiLoaded = false;
let mochiMeshes = [];
let unlockTriggered = false;

function createShadowDisc() {
  const c = document.createElement('canvas');
  c.width = 128;
  c.height = 128;
  const ctx = c.getContext('2d');
  const g = ctx.createRadialGradient(64, 64, 8, 64, 64, 60);
  g.addColorStop(0.0, 'rgba(8, 10, 20, 0.55)');
  g.addColorStop(0.6, 'rgba(8, 10, 20, 0.22)');
  g.addColorStop(1.0, 'rgba(8, 10, 20, 0)');
  ctx.fillStyle = g;
  ctx.fillRect(0, 0, 128, 128);
  const m = new THREE.Mesh(
    new THREE.PlaneGeometry(1.75, 1.75),
    new THREE.MeshBasicMaterial({ map: new THREE.CanvasTexture(c), transparent: true, depthWrite: false })
  );
  m.rotation.x = -Math.PI / 2;
  m.position.y = 0.03;
  return m;
}
mochiAnchor.add(createShadowDisc());

function playMochiAnim(name, fade = 0.3, loopOnce = false) {
  if (!mochiMixer || !mochiActions[name] || currentMochiAnim === name) return;
  const next = mochiActions[name];
  const prev = mochiActions[currentMochiAnim];
  next.reset();
  if (loopOnce) {
    next.setLoop(THREE.LoopOnce, 1);
    next.clampWhenFinished = true;
  } else {
    next.setLoop(THREE.LoopRepeat, Infinity);
  }
  next.play();
  if (prev && prev !== next) prev.crossFadeTo(next, fade, true);
  currentMochiAnim = name;
}

function attachMochiToPlanet(planetId) {
  const targetId = bodyMap.has(planetId) && planetId !== 'sun' ? planetId : 'moon';
  secretPlanetId = targetId;
  const entry = bodyMap.get(targetId);
  if (!entry) return;

  if (mochiAnchor.parent) mochiAnchor.parent.remove(mochiAnchor);

  const r = entry.cfg.radius;
  const lat = THREE.MathUtils.degToRad(74);
  const lon = THREE.MathUtils.degToRad(20);
  const normal = new THREE.Vector3(
    Math.cos(lat) * Math.sin(lon),
    Math.sin(lat),
    Math.cos(lat) * Math.cos(lon)
  ).normalize();

  mochiAnchor.position.copy(normal).multiplyScalar(r * 0.996);
  mochiAnchor.quaternion.setFromUnitVectors(new THREE.Vector3(0, 1, 0), normal);
  mochiAnchor.scale.setScalar(r * 0.102);

  // On the ground, so she turns with the planet.
  entry.mesh.add(mochiAnchor);
}

const gltfLoader = new GLTFLoader(loadingManager);
gltfLoader.load(
  '/assets/pet/mochi.glb',
  (gltf) => {
    const model = gltf.scene;
    model.traverse((obj) => {
      if (obj.isMesh) {
        obj.userData.isMochi = true;
        mochiMeshes.push(obj);
        if (obj.material) obj.material.roughness = Math.min(obj.material.roughness ?? 0.65, 0.75);
      }
    });
    mochiAnchor.add(model);

    // Extra-generous invisible 3D hitbox around Mochi for effortless touch detection
    mochiHitbox = new THREE.Mesh(
      new THREE.SphereGeometry(3.2, 16, 12),
      new THREE.MeshBasicMaterial({ visible: false })
    );
    mochiHitbox.position.set(0, 1.0, 0);
    mochiHitbox.userData.isMochi = true;
    mochiAnchor.add(mochiHitbox);

    if (gltf.animations && gltf.animations.length > 0) {
      mochiMixer = new THREE.AnimationMixer(model);
      for (const clip of gltf.animations) mochiActions[clip.name] = mochiMixer.clipAction(clip);
      playMochiAnim('Idle', 0.1);
    }

    mochiLoaded = true;
    attachMochiToPlanet(secretPlanetId);
  },
  undefined,
  () => {}
);

// ============================================================================
// 6. Camera Focus, Time-Travel Simulation & Ultra-Responsive Mochi Hit-Test
// ============================================================================
let focusedId = null;
let infoDismissed = false;
// Flying somewhere by itself (a tapped planet, the overview button).
let isTransitioning = false;
let transitionProgress = 0;
// The point looked at slides to where it belongs while the fingers keep the distance and the angle.
let gliding = false;
// Has the camera been close to the focused planet yet? Only then does moving away mean leaving it.
let arrived = false;
const OVERVIEW = { min: 8, max: 280 };
let wantMin = OVERVIEW.min;
let wantMax = OVERVIEW.max;
let startCamPos = new THREE.Vector3();
let startTarget = new THREE.Vector3();
let desiredOffset = new THREE.Vector3();
let showConstellations = true;
let showOrbits = true;
let showLabels = true;
let timePaused = false;
let timeSpeed = 1;
let simEpochMs = Date.now();

function updateInfoCard(cfg) {
  if (!cfg || infoDismissed) {
    infoCard.classList.add('hidden');
    return;
  }
  document.getElementById('info-name').textContent = cfg.name;
  document.getElementById('info-type').textContent = cfg.type;
  document.getElementById('info-desc').textContent = cfg.desc;
  document.getElementById('stat-dist').textContent = cfg.distanceText;
  document.getElementById('stat-radius').textContent = cfg.radiusText;
  document.getElementById('stat-orbit').textContent = cfg.orbitText;
  document.getElementById('stat-temp').textContent = cfg.tempText;
  infoCard.classList.remove('hidden');
}

function updateActivePill(id) {
  document.querySelectorAll('.planet-pill').forEach((btn) => {
    btn.classList.toggle('active', btn.dataset.id === id);
  });
}

function focusBody(id, closeZoom = false) {
  const entry = bodyMap.get(id);
  if (!entry) return;
  focusedId = id;
  infoDismissed = false;
  updateActivePill(id);
  updateInfoCard(entry.cfg);

  entry.group.getWorldPosition(entry.worldPos);
  startCamPos.copy(camera.position);
  startTarget.copy(controls.target);

  const r = entry.cfg.radius;
  const dist = closeZoom ? r * 1.9 : Math.max(r * 3.65, 1.75);
  desiredOffset.set(0.32, 0.44, 0.84).normalize();
  // Always with the north pole in view, also of Uranus, which lies on its side.
  const pole = poleOf(id);
  const seen = desiredOffset.dot(pole);
  if (seen < 0.4) desiredOffset.addScaledVector(pole, 0.6 - seen).normalize();
  desiredOffset.multiplyScalar(dist);

  limitTo(entry);
  startFlight();
}

function limitTo(entry) {
  arrived = false;
  // No near limit on the way out: past leaveDistance() the view simply becomes the whole system again.
  wantMin = Math.max(entry.cfg.radius * 1.38, 0.65);
  wantMax = OVERVIEW.max;
}

function leaveDistance(entry) {
  return Math.max(entry.cfg.radius * 16, 24);
}

function startFlight() {
  isTransitioning = true;
  gliding = false;
  transitionProgress = 0;
}

/** A finger took over mid-flight: finish centring, and leave distance and angle to the finger. */
function yieldFlight() {
  if (!isTransitioning) return;
  isTransitioning = false;
  gliding = true;
}

/** Pinched towards a planet: it slides to the centre and becomes the focus, with no jump in distance. */
function adoptBody(id) {
  const entry = bodyMap.get(id);
  if (!entry || focusedId === id) return;
  focusedId = id;
  infoDismissed = false;
  updateActivePill(id);
  updateInfoCard(entry.cfg);
  limitTo(entry);
  isTransitioning = false;
  gliding = true;
}

/** Pinched far enough out of a planet: back to the whole system, from exactly where the camera is. */
function releaseBody() {
  focusedId = null;
  infoDismissed = false;
  updateActivePill(null);
  updateInfoCard(null);
  wantMin = OVERVIEW.min;
  wantMax = OVERVIEW.max;
  isTransitioning = false;
  gliding = true;
}

const ORIGIN = new THREE.Vector3(0, 0, 0);
const glideStep = new THREE.Vector3();

function easeGlide(dt) {
  if (!gliding) return;
  const entry = focusedId ? bodyMap.get(focusedId) : null;
  glideStep.copy(entry ? entry.worldPos : ORIGIN).sub(controls.target);
  const left = glideStep.length();
  if (left < 0.002) gliding = false;
  else glideStep.multiplyScalar(1 - Math.exp(-dt * 7));
  controls.target.add(glideStep);
  camera.position.add(glideStep);
}

/** Outside a new limit? Drift back inside it instead of snapping. */
function easeLimits(dt) {
  if (isTransitioning) {
    controls.minDistance = 0.01;
    controls.maxDistance = 1000;
    return;
  }
  const d = camera.position.distanceTo(controls.target);
  const k = Math.exp(-dt * 6);
  controls.minDistance = d < wantMin ? wantMin + (d - wantMin) * k : wantMin;
  controls.maxDistance = d > wantMax ? wantMax + (d - wantMax) * k : wantMax;
}

/** Near and far follow the distance, so surfaces close up don't flicker and the sky stays whole. */
function fitDepth() {
  const entry = focusedId ? bodyMap.get(focusedId) : null;
  const d = camera.position.distanceTo(controls.target);
  const near = THREE.MathUtils.clamp((d - (entry ? entry.cfg.radius : 5.2)) * 0.15, 0.02, 1);
  if (Math.abs(near - camera.near) > camera.near * 0.15) {
    camera.near = near;
    camera.updateProjectionMatrix();
  }
}

function focusConstellation(cName) {
  const item = constellationLabels.find((c) => c.name === cName);
  if (!item) return;
  focusedId = null;
  updateActivePill(null);
  updateInfoCard(null);
  startCamPos.copy(camera.position);
  startTarget.copy(controls.target);
  // Look outward from solar system center toward the constellation
  const lookDir = item.pos.clone().normalize();
  desiredOffset.copy(lookDir).multiplyScalar(-46);
  desiredOffset.y += 12;
  wantMin = OVERVIEW.min;
  wantMax = OVERVIEW.max;
  startFlight();
}

function resetView() {
  focusedId = null;
  infoDismissed = false;
  updateActivePill(null);
  updateInfoCard(null);
  startCamPos.copy(camera.position);
  startTarget.copy(controls.target);
  desiredOffset.set(24, 38, 76);
  wantMin = OVERVIEW.min;
  wantMax = OVERVIEW.max;
  startFlight();
}

function isZoomedIntoSecretPlanet() {
  if (!mochiLoaded || focusedId !== secretPlanetId) return false;
  const entry = bodyMap.get(secretPlanetId);
  if (!entry) return false;
  entry.group.getWorldPosition(entry.worldPos);
  const camDist = camera.position.distanceTo(entry.worldPos);
  // Responsive threshold: active as soon as Mochi is clearly visible on the focused secret planet!
  return camDist <= entry.cfg.radius * 5.2;
}

const mochiCenterWorld = new THREE.Vector3();
const mochiProj = new THREE.Vector3();

function getMochiScreenPosition() {
  if (!mochiLoaded) return null;
  const entry = bodyMap.get(secretPlanetId);
  if (!entry) return null;

  mochiCenterWorld.set(0, 1.0, 0);
  mochiAnchor.localToWorld(mochiCenterWorld);

  // Check Mochi is on the camera-facing hemisphere of the planet (not hidden behind it)
  entry.group.getWorldPosition(entry.worldPos);
  const planetToMochi = mochiCenterWorld.clone().sub(entry.worldPos).normalize();
  const planetToCam = camera.position.clone().sub(entry.worldPos).normalize();
  if (planetToMochi.dot(planetToCam) < -0.15) return null;

  mochiProj.copy(mochiCenterWorld).project(camera);
  if (mochiProj.z < -1 || mochiProj.z > 1) return null;

  return {
    x: (mochiProj.x * 0.5 + 0.5) * window.innerWidth,
    y: (-mochiProj.y * 0.5 + 0.5) * window.innerHeight,
  };
}

function triggerBunnyUnlock(tapX, tapY) {
  if (unlockTriggered || !bunnyAwake) return;
  unlockTriggered = true;

  // Instant zero-latency visual feedback at tap point
  const pos = getMochiScreenPosition();
  const rx = pos ? pos.x : tapX;
  const ry = pos ? pos.y : tapY;
  tapRipple.style.left = `${rx}px`;
  tapRipple.style.top = `${ry}px`;
  tapRipple.classList.remove('burst');
  void tapRipple.offsetWidth;
  tapRipple.classList.add('burst');

  playMochiAnim('Jump', 0.08, true);

  setTimeout(() => window.SatellaBridge?.onBunnyTapped?.(), 260);
}

// ============================================================================
// 7. Ultra-Responsive Touch & Pointer Tap Detection
// ============================================================================
const raycaster = new THREE.Raycaster();
const pointer = new THREE.Vector2();
let downX = 0;
let downY = 0;
let downTime = 0;
// By id, not counted by hand: a lost "up" can't leave a finger behind.
const fingers = new Map();
let wasPinching = false;
let pinchStart = 0;
let pinchBody = null;

function pinchSpan() {
  const [a, b] = [...fingers.values()];
  return Math.hypot(a.x - b.x, a.y - b.y);
}

/** The planet nearest the middle of the two fingers, if there is one close by. */
function bodyBetweenFingers() {
  const [a, b] = [...fingers.values()];
  const mx = (a.x + b.x) / 2;
  const my = (a.y + b.y) / 2;
  let best = null;
  let bestGap = Math.max(90, pinchSpan() * 0.6);
  for (const [id, entry] of bodyMap) {
    if (id === 'sun') continue;
    entry.group.getWorldPosition(entry.worldPos);
    tmpVec.copy(entry.worldPos).project(camera);
    if (tmpVec.z > 1 || tmpVec.z < -1) continue;
    const gap = Math.hypot((tmpVec.x * 0.5 + 0.5) * window.innerWidth - mx, (-tmpVec.y * 0.5 + 0.5) * window.innerHeight - my);
    if (gap < bestGap) {
      bestGap = gap;
      best = id;
    }
  }
  return best;
}

renderer.domElement.addEventListener('pointerdown', (e) => {
  if (e.isPrimary) fingers.clear();
  fingers.set(e.pointerId, { x: e.clientX, y: e.clientY });
  if (fingers.size === 2) {
    wasPinching = true;
    yieldFlight();
    pinchStart = Math.max(pinchSpan(), 1);
    pinchBody = focusedId ? null : bodyBetweenFingers();
    return;
  }
  if (fingers.size > 2) return;
  wasPinching = false;
  downX = e.clientX;
  downY = e.clientY;
  downTime = performance.now();
});

renderer.domElement.addEventListener('pointermove', (e) => {
  const finger = fingers.get(e.pointerId);
  if (!finger) return;
  finger.x = e.clientX;
  finger.y = e.clientY;
  // A touch alone doesn't stop a flight; a real drag does.
  if (fingers.size === 1 && Math.hypot(e.clientX - downX, e.clientY - downY) > 12) yieldFlight();
  if (fingers.size === 2 && pinchBody && pinchSpan() > pinchStart * 1.12) {
    adoptBody(pinchBody);
    pinchBody = null;
  }
});

renderer.domElement.addEventListener('pointercancel', (e) => {
  fingers.delete(e.pointerId);
  if (fingers.size === 0) wasPinching = false;
});

renderer.domElement.addEventListener('pointerup', (e) => {
  fingers.delete(e.pointerId);
  if (wasPinching) {
    if (fingers.size === 0) wasPinching = false;
    return;
  }

  const dx = e.clientX - downX;
  const dy = e.clientY - downY;
  const dt = performance.now() - downTime;
  // Generous mobile touch tolerance (32px drift, 700ms duration)
  if (Math.hypot(dx, dy) > 32 || dt > 700) return;

  // 1. Check Mochi FIRST with BOTH 2D screen-space proximity (68px radius) AND 3D raycast!
  if (isZoomedIntoSecretPlanet()) {
    const mochiScreen = getMochiScreenPosition();
    if (mochiScreen && Math.hypot(e.clientX - mochiScreen.x, e.clientY - mochiScreen.y) <= 68) {
      triggerBunnyUnlock(e.clientX, e.clientY);
      return;
    }

    pointer.x = (e.clientX / window.innerWidth) * 2 - 1;
    pointer.y = -(e.clientY / window.innerHeight) * 2 + 1;
    raycaster.setFromCamera(pointer, camera);
    const mochiTargets = mochiHitbox ? [mochiHitbox, ...mochiMeshes] : mochiMeshes;
    if (raycaster.intersectObjects(mochiTargets, true).length > 0) {
      triggerBunnyUnlock(e.clientX, e.clientY);
      return;
    }
  }

  // 2. Otherwise check planet tap to fly-to & focus
  pointer.x = (e.clientX / window.innerWidth) * 2 - 1;
  pointer.y = -(e.clientY / window.innerHeight) * 2 + 1;
  raycaster.setFromCamera(pointer, camera);
  const planetHits = raycaster.intersectObjects(clickableBodies, false);
  if (planetHits.length > 0) {
    const hitId = planetHits[0].object.userData.bodyId;
    if (hitId) focusBody(hitId, false);
  }
});

// ============================================================================
// 8. HUD Controls, Search Sheet, Night Vision & Time Speed
// ============================================================================
const stripEl = document.getElementById('planet-strip');
for (const cfg of BODIES) {
  const btn = document.createElement('button');
  btn.className = 'planet-pill';
  btn.dataset.id = cfg.id;
  btn.innerHTML = `<span class="planet-dot" style="background:${cfg.color};color:${cfg.color}"></span><span>${cfg.name}</span>`;
  btn.addEventListener('click', () => focusBody(cfg.id, false));
  stripEl.appendChild(btn);
}

const btnConstellations = document.getElementById('btn-constellations');
const btnOrbits = document.getElementById('btn-orbits');
const btnLabels = document.getElementById('btn-labels');
const btnNight = document.getElementById('btn-night');
const btnReset = document.getElementById('btn-reset');
const btnOverview = document.getElementById('btn-overview');
const btnInfoClose = document.getElementById('btn-info-close');

btnConstellations.addEventListener('click', () => {
  showConstellations = !showConstellations;
  constellationGroup.visible = showConstellations;
  btnConstellations.classList.toggle('active', showConstellations);
});

btnOrbits.addEventListener('click', () => {
  showOrbits = !showOrbits;
  orbitLinesGroup.visible = showOrbits;
  if (moonEntry && moonEntry.orbitLine) moonEntry.orbitLine.visible = showOrbits;
  btnOrbits.classList.toggle('active', showOrbits);
});

btnLabels.classList.add('active');
btnLabels.addEventListener('click', () => {
  showLabels = !showLabels;
  labelsLayer.style.display = showLabels ? 'block' : 'none';
  btnLabels.classList.toggle('active', showLabels);
});

btnNight.addEventListener('click', () => {
  const on = document.body.classList.toggle('night-vision');
  btnNight.classList.toggle('active', on);
});

btnReset.addEventListener('click', () => {
  resetView();
  resetTime();
});
btnOverview.addEventListener('click', resetView);
btnInfoClose.addEventListener('click', () => {
  infoDismissed = true;
  infoCard.classList.add('hidden');
});

/** Back to this moment, running at 1×: everything stands where it really is today. */
function resetTime() {
  simEpochMs = Date.now();
  clockTick = 1; // shows the date with the next picture
  sendVisitors();
  document.querySelector('.speed-chip[data-speed="1"]').click();
}

// Time speed controls
const btnPause = document.getElementById('btn-time-pause');
const iconPause = document.getElementById('icon-pause');
const iconPlay = document.getElementById('icon-play');
btnPause.addEventListener('click', () => {
  timePaused = !timePaused;
  iconPause.style.display = timePaused ? 'none' : 'block';
  iconPlay.style.display = timePaused ? 'block' : 'none';
});

document.querySelectorAll('.speed-chip').forEach((chip) => {
  chip.addEventListener('click', () => {
    timeSpeed = Number(chip.dataset.speed) || 1;
    timePaused = false;
    iconPause.style.display = 'block';
    iconPlay.style.display = 'none';
    document.querySelectorAll('.speed-chip').forEach((c) => c.classList.toggle('active', c === chip));
  });
});

// Celestial Search Modal
const searchSheet = document.getElementById('search-sheet');
const searchInput = document.getElementById('search-input');
const searchResults = document.getElementById('search-results');

const searchableItems = [
  ...BODIES.map((b) => ({ kind: 'body', id: b.id, name: b.name, sub: b.type, color: b.color })),
  ...CONSTELLATIONS.map((c) => ({ kind: 'constellation', id: c.name, name: c.name, sub: 'Constellation', color: '#7cc6ff' })),
];

function renderSearch(query = '') {
  const q = query.trim().toLowerCase();
  const list = q
    ? searchableItems.filter((i) => i.name.toLowerCase().includes(q) || i.sub.toLowerCase().includes(q))
    : searchableItems;
  searchResults.innerHTML = '';
  for (const item of list) {
    const row = document.createElement('button');
    row.className = 'search-item';
    row.innerHTML = `
      <span class="search-item-left">
        <span class="planet-dot" style="background:${item.color};color:${item.color}"></span>
        <span class="search-item-name">${item.name}</span>
      </span>
      <span class="search-item-kind">${item.sub}</span>
    `;
    row.addEventListener('click', () => {
      closeSearch();
      if (item.kind === 'body') focusBody(item.id, false);
      else focusConstellation(item.id);
    });
    searchResults.appendChild(row);
  }
}

function openSearch() {
  searchInput.value = '';
  renderSearch('');
  searchSheet.classList.remove('hidden');
  setTimeout(() => searchInput.focus(), 60);
}
function closeSearch() {
  searchSheet.classList.add('hidden');
  searchInput.blur();
}

document.getElementById('btn-search').addEventListener('click', openSearch);
document.getElementById('search-close').addEventListener('click', closeSearch);
document.getElementById('search-backdrop').addEventListener('click', closeSearch);
searchInput.addEventListener('input', (e) => renderSearch(e.target.value));

// ============================================================================
// 9. Animation Loop
// ============================================================================
const clock = new THREE.Clock();
const prevFocusPos = new THREE.Vector3();
const tmpVec = new THREE.Vector3();
let clockTick = 1; // the date shows with the first picture

const placed = [];

function projectLabel(worldPos, el, visible) {
  const hide = () => { el.style.opacity = '0'; };
  if (!visible || !showLabels) return hide();
  tmpVec.copy(worldPos).project(camera);
  if (tmpVec.z > 1 || tmpVec.z < -1) return hide();
  const x = (tmpVec.x * 0.5 + 0.5) * window.innerWidth;
  const y = (-tmpVec.y * 0.5 + 0.5) * window.innerHeight;
  if (x < -40 || x > window.innerWidth + 40 || y < -30 || y > window.innerHeight + 30) return hide();
  el._w ??= el.offsetWidth || 60;
  const half = el._w / 2 + 6;
  if (placed.some((p) => Math.abs(p.x - x) < p.half + half && Math.abs(p.y - y) < 22)) return hide();
  placed.push({ x, y, half });
  el.style.left = `${x}px`;
  el.style.top = `${y}px`;
  el.style.opacity = '1';
}

// One clock for everything. At 1× a second is two days: a year takes three minutes. Turning is slowed 130 times more, or the
// Earth would spin twice a second; how the planets compare stays right. Close to a planet, time itself slows down.
const DAYS_A_SECOND = 2;
const SLOWER_SPIN = 1 / 130;
let pace = 1;
let moonPathDay = -Infinity;
const spinStep = new THREE.Quaternion();

function moveBodies(days) {
  const day = daysSince2000(simEpochMs);
  for (const [id, entry] of bodyMap) {
    const c = entry.cfg;
    if (id === 'moon') {
      const m = moonAt(day);
      entry.group.position.copy(along(m, m.near * c.orbitRadius));
      // Always the same side towards the Earth.
      entry.turned = m.lon + Math.PI;
    } else {
      if (c.orbitRadius > 0) {
        const p = planetAt(id, day);
        entry.group.position.copy(along(p, p.near * c.orbitRadius));
      }
      entry.turned = (entry.turned + (days * SLOWER_SPIN * Math.PI * 2) / spinOf(id)[2]) % (Math.PI * 2);
    }
    entry.mesh.quaternion.copy(entry.upright).multiply(spinStep.setFromAxisAngle(Y_AXIS, entry.turned));
    // Clouds go round with the ground, drifting a little.
    if (entry.cloudsMesh) {
      entry.drift = ((entry.drift ?? 0) + days * 0.004) % (Math.PI * 2);
      entry.cloudsMesh.quaternion.copy(entry.upright).multiply(spinStep.setFromAxisAngle(Y_AXIS, entry.turned + entry.drift));
    }
  }
  if (Math.abs(day - moonPathDay) > 10) {
    moonPathDay = day;
    moonEntry.orbitLine.geometry.dispose();
    moonEntry.orbitLine.geometry = new THREE.BufferGeometry().setFromPoints(moonPath(day, 160).map((p) => along(p, p.near * moonEntry.cfg.orbitRadius)));
  }
  for (const { inst, days: year } of asteroidBelt) inst.rotation.y = (inst.rotation.y + (days / year) * Math.PI * 2) % (Math.PI * 2);
  moveComets(day);
}

function animate() {
  requestAnimationFrame(animate);
  const dt = Math.min(clock.getDelta(), 0.05);
  const elapsed = clock.elapsedTime;
  pace += ((focusedId && focusedId !== 'sun' ? 0.25 : 1) - pace) * (1 - Math.exp(-dt * 2));
  const days = timePaused ? 0 : dt * timeSpeed * pace * DAYS_A_SECOND;

  starMaterial.uniforms.uTime.value = elapsed;
  if (sunShaderMat) sunShaderMat.uniforms.uTime.value = elapsed;

  // Update simulated cosmic date display
  simEpochMs += days * 86400_000;
  clockTick += dt;
  if (clockTick > 0.35) {
    clockTick = 0;
    const d = new Date(simEpochMs);
    const mon = d.toLocaleString('en-US', { month: 'short' }).toUpperCase();
    cosmicClockEl.textContent = `${mon} ${d.getDate()}, ${d.getFullYear()} · ${timePaused ? 'PAUSED' : timeSpeed + '×'}`;
  }

  // Update shooting stars
  nextMeteorIn -= dt;
  if (nextMeteorIn <= 0) {
    spawnMeteor();
    nextMeteorIn = 4.0 + Math.random() * 6.0;
  }
  for (let i = meteors.length - 1; i >= 0; i--) {
    const m = meteors[i];
    m.life += dt;
    m.line.position.addScaledVector(m.dir, dt * earthEntry.cfg.radius * 1.1);
    m.line.material.opacity = Math.max(0, 1 - m.life / m.maxLife);
    if (m.life >= m.maxLife) {
      m.line.removeFromParent();
      m.line.geometry.dispose();
      m.line.material.dispose();
      meteors.splice(i, 1);
    }
  }

  // Track focused body position
  let focusEntry = focusedId ? bodyMap.get(focusedId) : null;
  if (focusEntry) focusEntry.group.getWorldPosition(prevFocusPos);

  moveBodies(days);

  if (focusEntry) {
    focusEntry.group.getWorldPosition(focusEntry.worldPos);
    if (isTransitioning) {
      transitionProgress = Math.min(1, transitionProgress + dt * 1.75);
      const t = transitionProgress;
      const ease = t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
      controls.target.lerpVectors(startTarget, focusEntry.worldPos, ease);
      const destCam = tmpVec.copy(focusEntry.worldPos).add(desiredOffset);
      camera.position.lerpVectors(startCamPos, destCam, ease);
      if (transitionProgress >= 1) isTransitioning = false;
    } else {
      const delta = tmpVec.copy(focusEntry.worldPos).sub(prevFocusPos);
      controls.target.add(delta);
      camera.position.add(delta);
    }
  } else if (isTransitioning) {
    transitionProgress = Math.min(1, transitionProgress + dt * 1.5);
    const t = transitionProgress;
    const ease = t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
    controls.target.lerpVectors(startTarget, new THREE.Vector3(0, 0, 0), ease);
    camera.position.lerpVectors(startCamPos, desiredOffset, ease);
    if (transitionProgress >= 1) isTransitioning = false;
  }

  easeGlide(dt);
  easeLimits(dt);
  controls.update();
  if (focusEntry && !isTransitioning) {
    const far = camera.position.distanceTo(controls.target) > leaveDistance(focusEntry);
    if (!far) arrived = true;
    else if (arrived || (fingers.size === 2 && pinchSpan() < pinchStart * 0.9)) releaseBody();
  }
  fitDepth();

  // Mochi skeletal animation
  if (mochiMixer) {
    mochiMixer.update(dt);
    if (!unlockTriggered) {
      if (isZoomedIntoSecretPlanet()) playMochiAnim('Wave', 0.35);
      else playMochiAnim('Idle', 0.35);
    }
  }

  // Auto-hide info card when zoomed super close so surface & Mochi are unobstructed
  if (focusedId && !infoDismissed) {
    const e = bodyMap.get(focusedId);
    if (e) {
      e.group.getWorldPosition(e.worldPos);
      const d = camera.position.distanceTo(e.worldPos);
      infoCard.classList.toggle('hidden', d < e.cfg.radius * 2.25);
    }
  }

  // Project 2D labels
  placed.length = 0;
  for (const item of planetLabels) {
    const e = bodyMap.get(item.id);
    if (!e) continue;
    e.group.getWorldPosition(e.worldPos);
    const hideSelf = focusedId === item.id;
    const hideMoonFar = item.id === 'moon' && focusedId !== 'earth' && focusedId !== 'moon' && camera.position.length() > 38;
    const labelPos = e.worldPos.clone();
    labelPos.y += e.cfg.radius * 1.25;
    projectLabel(labelPos, item.el, !hideSelf && !hideMoonFar);
  }

  for (const item of constellationLabels) {
    projectLabel(item.pos, item.el, showConstellations && !focusedId);
  }

  for (const item of starLabels) {
    projectLabel(item.pos, item.el, showConstellations && !focusedId);
  }

  renderer.render(scene, camera);
}

animate();

// ============================================================================
// 11. Guided tour: only when the app asks for it (setup, or Settings), never on the cover
// ============================================================================
const tourEl = document.getElementById('tour');
const tourRing = document.getElementById('tour-ring');
const tourDots = document.getElementById('tour-dots');
let tourStep = -1;

const TOUR_STEPS = [
  {
    tag: 'WELCOME',
    title: () => 'Welcome to Satella',
    body: () => 'A live 3D atlas of our solar system. Drag to look around, pinch to zoom in and out.',
  },
  {
    tag: 'EXPLORE',
    title: () => 'Tap any world',
    body: () => 'Tap a planet, or use the strip below, to fly there. Search finds planets and constellations; the pill sets the speed of time.',
    glowNav: true,
  },
  {
    tag: 'YOUR WAY IN',
    title: () => 'A bunny sleeps on ' + (secretPlanetId === 'moon' ? 'the Moon' : bodyMap.get(secretPlanetId)?.cfg.name),
    body: () => 'She is tiny, near the top. Zoom in, tap her, then type your secret code. Only you see this tip.',
    focusSecret: true,
  },
];

function renderTourStep() {
  const step = TOUR_STEPS[tourStep];
  document.getElementById('tour-tag').textContent = step.tag;
  document.getElementById('tour-title').textContent = step.title();
  document.getElementById('tour-body').textContent = step.body();
  document.getElementById('tour-next').textContent = tourStep === TOUR_STEPS.length - 1 ? "Let's go" : 'Next';
  document.getElementById('tour-skip').style.visibility = tourStep === TOUR_STEPS.length - 1 ? 'hidden' : 'visible';
  tourDots.innerHTML = TOUR_STEPS.map((_, i) => `<span class="tour-dot${i === tourStep ? ' on' : ''}"></span>`).join('');
  document.body.classList.toggle('tour-glow-nav', Boolean(step.glowNav));
  if (step.focusSecret) {
    focusBody(secretPlanetId, false);
    infoDismissed = true;
    infoCard.classList.add('hidden');
  }
}

function startTour() {
  tourStep = 0;
  infoDismissed = true;
  tourEl.classList.remove('hidden');
  renderTourStep();
}

function endTour() {
  tourStep = -1;
  tourEl.classList.add('hidden');
  tourRing.classList.remove('show');
  document.body.classList.remove('tour-glow-nav');
  infoDismissed = false;
  if (window.SatellaBridge && typeof window.SatellaBridge.onTourDone === 'function') {
    window.SatellaBridge.onTourDone();
  }
}

document.getElementById('tour-next').addEventListener('click', () => {
  if (tourStep < TOUR_STEPS.length - 1) {
    tourStep++;
    renderTourStep();
  } else {
    endTour();
  }
});
document.getElementById('tour-skip').addEventListener('click', endTour);

// Keeps the pointer ring on the sleeping bunny while the last tour step is up.
setInterval(() => {
  if (tourStep === TOUR_STEPS.length - 1 && !unlockTriggered) {
    const p = getMochiScreenPosition();
    if (p) {
      tourRing.style.left = `${p.x}px`;
      tourRing.style.top = `${p.y}px`;
      tourRing.classList.add('show');
      return;
    }
  }
  tourRing.classList.remove('show');
}, 60);

// ============================================================================
// 10. Resize & External Android Bridge API
// ============================================================================
window.addEventListener('resize', () => {
  camera.aspect = window.innerWidth / window.innerHeight;
  camera.updateProjectionMatrix();
  renderer.setSize(window.innerWidth, window.innerHeight);
});

window.SatellaApp = {
  /** From the app once the page is up: where the bunny sleeps, and whether to show the tour. */
  begin(id, tour) {
    attachMochiToPlanet(String(id).toLowerCase());
    bunnyAwake = !tour;
    tourWanted = Boolean(tour);
    if (tourWanted && initialLoaded) startTour();
  },
  setSecretPlanet(id) {
    if (!id) return;
    attachMochiToPlanet(String(id).toLowerCase());
  },
  focusBody(id, closeZoom = false) {
    focusBody(String(id).toLowerCase(), Boolean(closeZoom));
  },
  resetView() {
    resetView();
  },
  resetUnlockState() {
    unlockTriggered = false;
    tapRipple.classList.remove('burst');
    if (mochiLoaded) playMochiAnim('Idle', 0.2);
  },
  getState() {
    return {
      secretPlanetId,
      focusedId,
      mochiLoaded,
      zoomedIntoSecret: isZoomedIntoSecretPlanet(),
      unlockTriggered,
      distance: camera.position.distanceTo(controls.target),
    };
  },
};
