//! Mochi in 3D: reads the figure (`assets/pet/mochi.glb`), plays its 37 animations and draws it.

use std::sync::OnceLock;

use min_render_3d::{v3, Camera, Canvas3, Paint, V3};
use serde_json::Value;

use crate::api::Mood;
use crate::pet::acts::{Idle, Move, Rare};
use crate::pet::voice::Anim;

/// All animations of the figure, by the names that the model writes in `play_anim`.
pub const CLIPS: [&str; 37] = [
    "nuzzle", "hug", "kiss", "heart", "shy", "giggle", "cheer", "clap", "highfive", "namaste", "listen", "think", "talk", "wait", "peek", "miss_you", "sad", "cry", "pout",
    "angry", "calm", "cooloff", "comfort", "surprised", "yes", "no", "yawn", "hungry", "crawl", "shrink", "grow", "Idle", "Jump", "Wave", "Eat", "Sleep", "Dance",
];

/// One of [`CLIPS`].
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct Clip(usize);

impl Clip {
    /// By its exact name.
    pub fn of(name: &str) -> Option<Clip> {
        CLIPS.iter().position(|c| *c == name).map(Clip)
    }
    fn known(name: &str) -> Clip {
        Clip::of(name).expect("one of CLIPS")
    }
    pub fn name(self) -> &'static str {
        CLIPS[self.0]
    }
    pub fn seconds(self) -> f32 {
        figure().clips[self.0].seconds
    }

    /// The nearest move of the pets that are drawn in 2D.
    pub fn like(self) -> Option<Anim> {
        Some(match self.name() {
            "nuzzle" | "hug" | "comfort" | "miss_you" => Anim::Nuzzle,
            "kiss" | "heart" => Anim::HeartEyes,
            "shy" => Anim::Blush,
            "giggle" | "clap" | "highfive" => Anim::Wiggle,
            "cheer" | "yes" | "surprised" | "grow" => Anim::Bounce,
            "namaste" | "Wave" => Anim::Wave,
            "listen" | "think" | "wait" | "no" => Anim::LookAround,
            "peek" | "shrink" | "scared" => Anim::Hide,
            "Eat" | "hungry" => Anim::Eat,
            "yawn" => Anim::Yawn,
            "Sleep" => Anim::Sleep,
            "sad" | "cry" | "pout" => Anim::Cry,
            "Jump" => Anim::Jump,
            "Dance" => Anim::Dance,
            _ => return None,
        })
    }

    /// The animation for a move that the pet makes by itself.
    pub fn for_move(m: Move) -> Clip {
        Clip::known(match m {
            Move::Anim(Anim::Bounce) => "cheer",
            Move::Anim(Anim::Jump) => "Jump",
            Move::Anim(Anim::Spin | Anim::Dance) => "Dance",
            Move::Anim(Anim::Wiggle) => "giggle",
            Move::Anim(Anim::Nuzzle) => "nuzzle",
            Move::Anim(Anim::Blush) => "shy",
            Move::Anim(Anim::HeartEyes) => "heart",
            Move::Anim(Anim::Wave) => "Wave",
            Move::Anim(Anim::Eat) => "Eat",
            Move::Anim(Anim::Yawn) => "yawn",
            Move::Anim(Anim::Sleep) => "Sleep",
            Move::Anim(Anim::Cry) => "cry",
            Move::Anim(Anim::Hide) => "peek",
            Move::Anim(Anim::LookAround) => "listen",
            Move::Rare(Rare::Sneeze) => "surprised",
            Move::Rare(Rare::Backflip) => "Jump",
            Move::Rare(Rare::Zoomies) => "crawl",
            Move::Rare(Rare::Peekaboo) => "peek",
            Move::Rare(Rare::Hiccups) => "giggle",
            Move::Rare(Rare::Bow) => "namaste",
        })
    }

    /// What it does while nothing happens.
    pub fn at_rest(idle: Option<Idle>, mood: Mood) -> Clip {
        Clip::known(match (idle, mood) {
            (_, Mood::Sad) => "sad",
            (Some(Idle::Nap), _) | (_, Mood::Sleepy) => "Sleep",
            (Some(Idle::Daydream), _) => "think",
            (Some(Idle::Curious), _) => "listen",
            (Some(Idle::Stretch), _) => "yawn",
            (Some(Idle::Hum), _) => "calm",
            (Some(Idle::SnackHunt), _) | (_, Mood::Hungry) => "hungry",
            (_, Mood::Worried) => "wait",
            (_, Mood::Calm) => "calm",
            _ => "Idle",
        })
    }
}

/// Shapes of the face, in the order of the file.
const BLINK_L: usize = 0;
const BLINK_R: usize = 1;
const HAPPY_L: usize = 2;
const HAPPY_R: usize = 3;
const MOUTH_CLOSED: usize = 4;
const MOUTH_OPEN: usize = 5;
const SAD: usize = 6;
const SLEEPY: usize = 7;
const SURPRISED: usize = 8;
const SHAPES: usize = 9;

/// Most animations move the body only, so each gets a face that fits.
fn face(clip: Clip) -> [f32; SHAPES] {
    let mut f = [0.0; SHAPES];
    let set: &[(usize, f32)] = match clip.name() {
        "sad" | "miss_you" | "comfort" => &[(SAD, 0.8), (MOUTH_CLOSED, 0.8)],
        "cry" => &[(SAD, 1.0), (MOUTH_OPEN, 0.5), (SLEEPY, 0.3)],
        "pout" | "angry" | "no" => &[(SAD, 0.45), (MOUTH_CLOSED, 1.0)],
        "surprised" => &[(SURPRISED, 1.0), (MOUTH_OPEN, 0.9)],
        "yawn" => &[(SLEEPY, 0.8), (MOUTH_OPEN, 1.0)],
        "calm" | "cooloff" | "Sleep" => &[(SLEEPY, 0.6), (MOUTH_CLOSED, 0.7)],
        "listen" | "think" | "wait" | "peek" => &[(MOUTH_CLOSED, 0.7)],
        "hungry" => &[(SAD, 0.25), (MOUTH_OPEN, 0.5)],
        "nuzzle" | "hug" | "kiss" | "shy" | "namaste" => &[(HAPPY_L, 1.0), (HAPPY_R, 1.0), (MOUTH_CLOSED, 0.8)],
        _ => &[(HAPPY_L, 1.0), (HAPPY_R, 1.0), (MOUTH_OPEN, 0.7)],
    };
    for (i, w) in set {
        f[*i] = *w;
    }
    f
}

/// Rows of a matrix without its last one, which is always 0 0 0 1.
type Mat = [[f32; 4]; 3];

fn times(a: &Mat, b: &Mat) -> Mat {
    let mut out = [[0.0; 4]; 3];
    for (r, row) in out.iter_mut().enumerate() {
        for (c, x) in row.iter_mut().enumerate() {
            *x = a[r][0] * b[0][c] + a[r][1] * b[1][c] + a[r][2] * b[2][c] + if c == 3 { a[r][3] } else { 0.0 };
        }
    }
    out
}

/// Place, turn (x, y, z, w) and size of one joint.
#[derive(Clone, Copy)]
struct Joint {
    t: [f32; 3],
    r: [f32; 4],
    s: [f32; 3],
}

fn mix<const N: usize>(a: [f32; N], b: [f32; N], k: f32) -> [f32; N] {
    std::array::from_fn(|i| a[i] + (b[i] - a[i]) * k)
}

/// Between two turns, the short way round.
fn turn_mix(a: [f32; 4], b: [f32; 4], k: f32) -> [f32; 4] {
    let near = a.iter().zip(&b).map(|(x, y)| x * y).sum::<f32>() >= 0.0;
    let q = mix(a, if near { b } else { b.map(|x| -x) }, k);
    let l = q.iter().map(|x| x * x).sum::<f32>().sqrt().max(1e-9);
    q.map(|x| x / l)
}

impl Joint {
    fn mix(self, to: Joint, k: f32) -> Joint {
        Joint { t: mix(self.t, to.t, k), r: turn_mix(self.r, to.r, k), s: mix(self.s, to.s, k) }
    }
    fn matrix(&self) -> Mat {
        let [x, y, z, w] = self.r;
        let r = [
            [1.0 - 2.0 * (y * y + z * z), 2.0 * (x * y - z * w), 2.0 * (x * z + y * w)],
            [2.0 * (x * y + z * w), 1.0 - 2.0 * (x * x + z * z), 2.0 * (y * z - x * w)],
            [2.0 * (x * z - y * w), 2.0 * (y * z + x * w), 1.0 - 2.0 * (x * x + y * y)],
        ];
        std::array::from_fn(|i| [r[i][0] * self.s[0], r[i][1] * self.s[1], r[i][2] * self.s[2], self.t[i]])
    }
}

enum Way {
    Place,
    Turn,
    Size,
    Face,
}

struct Channel {
    node: usize,
    way: Way,
    /// Jumps from value to value instead of gliding.
    steps: bool,
    times: Vec<f32>,
    /// `wide` numbers for each time.
    values: Vec<f32>,
    wide: usize,
}

impl Channel {
    fn at<const N: usize>(&self, time: f32) -> [f32; N] {
        let next = self.times.partition_point(|t| *t <= time);
        let value = |i: usize| -> [f32; N] { std::array::from_fn(|k| self.values[i * self.wide + k]) };
        if next == 0 || next == self.times.len() || self.steps {
            return value(next.saturating_sub(1));
        }
        let (a, b) = (self.times[next - 1], self.times[next]);
        let k = (time - a) / (b - a).max(1e-6);
        // Turns are the only values of four numbers.
        if let (true, Ok(p), Ok(q)) = (N == 4, <[f32; 4]>::try_from(value(next - 1).as_slice()), <[f32; 4]>::try_from(value(next).as_slice())) {
            let q = turn_mix(p, q, k);
            return std::array::from_fn(|i| q[i]);
        }
        mix(value(next - 1), value(next), k)
    }
}

struct Animation {
    seconds: f32,
    channels: Vec<Channel>,
}

struct Surface {
    pos: Vec<V3>,
    nrm: Vec<V3>,
    uv: Vec<[f32; 2]>,
    joints: Vec<[u8; 4]>,
    weights: Vec<[f32; 4]>,
    tris: Vec<u16>,
    /// For each shape of the face, how far each point (and its normal) moves.
    shapes: Vec<(Vec<V3>, Vec<V3>)>,
    colour: [f32; 3],
    picture: Option<usize>,
    glow: f32,
    two_sided: bool,
}

struct Picture {
    w: usize,
    h: usize,
    rgb: Vec<u8>,
}

pub struct Figure {
    rest: Vec<Joint>,
    /// Every joint with its parent, parents first.
    order: Vec<(usize, Option<usize>)>,
    /// The joints that move the skin, and how to get into each one's own space.
    skin: Vec<(usize, Mat)>,
    surfaces: Vec<Surface>,
    pictures: Vec<Picture>,
    clips: Vec<Animation>,
}

/// The parts of a GLB file.
struct Glb<'a> {
    json: Value,
    bin: &'a [u8],
}

fn list(v: &Value) -> &[Value] {
    v.as_array().map_or(&[], Vec::as_slice)
}
fn number(v: &Value) -> Option<usize> {
    v.as_u64().map(|n| n as usize)
}
fn numbers<const N: usize>(v: &Value) -> Option<[f32; N]> {
    let l: Vec<f32> = list(v).iter().filter_map(|x| x.as_f64().map(|x| x as f32)).collect();
    l.try_into().ok()
}

impl<'a> Glb<'a> {
    fn open(bytes: &'a [u8]) -> Option<Self> {
        let word = |at: usize| Some(u32::from_le_bytes(bytes.get(at..at + 4)?.try_into().ok()?) as usize);
        if bytes.get(..4)? != b"glTF" || word(16)? != 0x4E4F_534A {
            return None;
        }
        let end = 20usize.checked_add(word(12)?)?;
        let json = serde_json::from_slice(bytes.get(20..end)?).ok()?;
        Some(Glb { json, bin: bytes.get(end + 8..)? })
    }

    fn view(&self, i: usize) -> Option<&'a [u8]> {
        let v = &self.json["bufferViews"][i];
        let at = number(&v["byteOffset"]).unwrap_or(0);
        self.bin.get(at..at.checked_add(number(&v["byteLength"])?)?)
    }

    /// All numbers of an accessor, and how many belong together. Whole numbers that stand for 0 to 1
    /// come out as that.
    fn read(&self, i: usize) -> Option<(Vec<f32>, usize)> {
        let a = &self.json["accessors"][i];
        let wide = match a["type"].as_str()? {
            "SCALAR" => 1,
            "VEC2" => 2,
            "VEC3" => 3,
            "VEC4" => 4,
            "MAT4" => 16,
            _ => return None,
        };
        let count = number(&a["count"])?.checked_mul(wide)?;
        let even = a["normalized"].as_bool().unwrap_or(false);
        let mut out = vec![0.0; count];
        if let Some(view) = number(&a["bufferView"]) {
            // Sol's own file has its numbers close together.
            if !self.json["bufferViews"][view]["byteStride"].is_null() {
                return None;
            }
            let b = self.view(view)?.get(number(&a["byteOffset"]).unwrap_or(0)..)?;
            self.numbers_of(b, number(&a["componentType"])?, even, &mut out)?;
        }
        let sparse = &a["sparse"];
        if let Some(n) = number(&sparse["count"]) {
            let part = |v: &Value| self.view(number(&v["bufferView"])?)?.get(number(&v["byteOffset"]).unwrap_or(0)..);
            let mut at = vec![0.0; n];
            self.numbers_of(part(&sparse["indices"])?, number(&sparse["indices"]["componentType"])?, false, &mut at)?;
            let mut values = vec![0.0; n * wide];
            self.numbers_of(part(&sparse["values"])?, number(&a["componentType"])?, even, &mut values)?;
            for (k, at) in at.iter().enumerate() {
                out.get_mut(*at as usize * wide..(*at as usize + 1) * wide)?.copy_from_slice(&values[k * wide..(k + 1) * wide]);
            }
        }
        Some((out, wide))
    }

    fn numbers_of(&self, b: &[u8], kind: usize, even: bool, out: &mut [f32]) -> Option<()> {
        let n = out.len();
        let mut fill = |size: usize, f: &dyn Fn(&[u8]) -> f32| {
            let b = b.get(..n * size)?;
            out.iter_mut().zip(b.chunks_exact(size)).for_each(|(o, b)| *o = f(b));
            Some(())
        };
        match kind {
            5121 => fill(1, &|b| b[0] as f32 / if even { 255.0 } else { 1.0 }),
            5123 => fill(2, &|b| u16::from_le_bytes([b[0], b[1]]) as f32 / if even { 65535.0 } else { 1.0 }),
            5125 => fill(4, &|b| u32::from_le_bytes([b[0], b[1], b[2], b[3]]) as f32),
            5126 => fill(4, &|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]])),
            _ => None,
        }
    }

    fn points(&self, v: &Value) -> Option<Vec<V3>> {
        let (n, 3) = self.read(number(v)?)? else { return None };
        Some(n.chunks_exact(3).map(|p| v3(p[0], p[1], p[2])).collect())
    }
}

fn picture(png: &[u8]) -> Option<Picture> {
    let mut r = png::Decoder::new(std::io::Cursor::new(png)).read_info().ok()?;
    let mut rgb = vec![0; r.output_buffer_size()?];
    let info = r.next_frame(&mut rgb).ok()?;
    if (info.color_type, info.bit_depth) != (png::ColorType::Rgb, png::BitDepth::Eight) {
        return None;
    }
    rgb.truncate(info.buffer_size());
    Some(Picture { w: info.width as usize, h: info.height as usize, rgb })
}

/// From light to the colour on the screen.
fn screen(c: f32) -> f32 {
    if c <= 0.003_130_8 { c * 12.92 } else { 1.055 * c.powf(1.0 / 2.4) - 0.055 }
}

impl Figure {
    fn parse(bytes: &[u8]) -> Option<Figure> {
        let g = Glb::open(bytes)?;
        let nodes = list(&g.json["nodes"]);
        let rest: Vec<Joint> = nodes
            .iter()
            .map(|n| Joint { t: numbers(&n["translation"]).unwrap_or([0.0; 3]), r: numbers(&n["rotation"]).unwrap_or([0.0, 0.0, 0.0, 1.0]), s: numbers(&n["scale"]).unwrap_or([1.0; 3]) })
            .collect();
        let mut parents = vec![None; nodes.len()];
        for (i, n) in nodes.iter().enumerate() {
            for kid in list(&n["children"]).iter().filter_map(number) {
                *parents.get_mut(kid)? = Some(i);
            }
        }
        let mut order: Vec<(usize, Option<usize>)> = vec![];
        while order.len() < nodes.len() {
            let before = order.len();
            for (i, p) in parents.iter().enumerate() {
                let placed = |i: usize| order.iter().any(|o| o.0 == i);
                if !placed(i) && p.is_none_or(placed) {
                    order.push((i, *p));
                }
            }
            if order.len() == before {
                return None;
            }
        }
        let skin = &g.json["skins"][0];
        let (into, 16) = g.read(number(&skin["inverseBindMatrices"])?)? else { return None };
        // Matrices are written column by column.
        let into = into.chunks_exact(16).map(|m| std::array::from_fn(|r| std::array::from_fn(|c| m[c * 4 + r])));
        let skin: Vec<(usize, Mat)> = list(&skin["joints"]).iter().filter_map(number).zip(into).collect();

        let pictures = list(&g.json["images"]).iter().map(|i| picture(g.view(number(&i["bufferView"])?)?)).collect::<Option<Vec<_>>>()?;
        let mut surfaces = vec![];
        for p in list(&g.json["meshes"]).iter().flat_map(|m| list(&m["primitives"])) {
            let a = &p["attributes"];
            let m = &g.json["materials"][number(&p["material"])?];
            let base = &m["pbrMetallicRoughness"];
            let (uv, 2) = g.read(number(&a["TEXCOORD_0"])?)? else { return None };
            let (joints, 4) = g.read(number(&a["JOINTS_0"])?)? else { return None };
            let (weights, 4) = g.read(number(&a["WEIGHTS_0"])?)? else { return None };
            let (tris, 1) = g.read(number(&p["indices"])?)? else { return None };
            let mut shapes = vec![];
            for t in list(&p["targets"]) {
                shapes.push((g.points(&t["POSITION"])?, g.points(&t["NORMAL"])?));
            }
            let s = Surface {
                pos: g.points(&a["POSITION"])?,
                nrm: g.points(&a["NORMAL"])?,
                uv: uv.chunks_exact(2).map(|u| [u[0], u[1]]).collect(),
                joints: joints.chunks_exact(4).map(|j| std::array::from_fn(|k| j[k] as u8)).collect(),
                weights: weights.chunks_exact(4).map(|w| std::array::from_fn(|k| w[k])).collect(),
                tris: tris.iter().map(|i| *i as u16).collect(),
                shapes,
                colour: numbers::<4>(&base["baseColorFactor"]).map_or([1.0; 3], |c| [screen(c[0]), screen(c[1]), screen(c[2])]),
                picture: number(&base["baseColorTexture"]["index"]).and_then(|t| number(&g.json["textures"][t]["source"])),
                glow: numbers::<3>(&m["emissiveFactor"]).map_or(0.0, |e| screen(e[0])),
                // The fur is closed, so its inside is never seen.
                two_sided: m["name"] != "Mochi_Fur",
            };
            let n = s.pos.len();
            let fits = n <= 1 << 16 && [s.nrm.len(), s.uv.len(), s.joints.len(), s.weights.len()] == [n; 4] && s.shapes.iter().all(|t| (t.0.len(), t.1.len()) == (n, n));
            if !fits || s.joints.iter().flatten().any(|j| *j as usize >= skin.len()) || s.picture.is_some_and(|p| p >= pictures.len()) {
                return None;
            }
            surfaces.push(s);
        }

        let mut clips = vec![];
        for name in CLIPS {
            let a = list(&g.json["animations"]).iter().find(|a| a["name"] == name)?;
            let mut channels = vec![];
            for c in list(&a["channels"]) {
                let s = &a["samplers"][number(&c["sampler"])?];
                let (way, want) = match c["target"]["path"].as_str()? {
                    "translation" => (Way::Place, 3),
                    "rotation" => (Way::Turn, 4),
                    "scale" => (Way::Size, 3),
                    "weights" => (Way::Face, SHAPES),
                    _ => return None,
                };
                let (times, _) = g.read(number(&s["input"])?)?;
                let (values, _) = g.read(number(&s["output"])?)?;
                let node = number(&c["target"]["node"])?;
                if times.is_empty() || values.len() != times.len() * want || node >= nodes.len() {
                    return None;
                }
                channels.push(Channel { node, way, steps: s["interpolation"] == "STEP", times, values, wide: want });
            }
            let seconds = channels.iter().filter_map(|c| c.times.last()).fold(0.1, |a: f32, b| a.max(*b));
            clips.push(Animation { seconds, channels });
        }
        Some(Figure { rest, order, skin, surfaces, pictures, clips })
    }

    /// Sets the joints and the face as they are at this moment of a clip.
    fn sample(&self, clip: Clip, time: f32) -> (Vec<Joint>, [f32; SHAPES]) {
        let a = &self.clips[clip.0];
        let time = time.rem_euclid(a.seconds);
        let (mut joints, mut shape) = (self.rest.clone(), face(clip));
        for c in &a.channels {
            match c.way {
                Way::Place => joints[c.node].t = c.at(time),
                Way::Turn => joints[c.node].r = c.at(time),
                Way::Size => joints[c.node].s = c.at(time),
                Way::Face => shape = c.at(time),
            }
        }
        (joints, shape)
    }
}

/// The built-in figure, read at its first use.
pub fn figure() -> &'static Figure {
    static FIGURE: OnceLock<Figure> = OnceLock::new();
    FIGURE.get_or_init(|| Figure::parse(include_bytes!("../../assets/pet/mochi.glb")).expect("the built-in figure can be read"))
}

/// How long one animation takes to become the next.
const BLEND: f32 = 0.25;
/// Metres that the picture shows from top to bottom: the ears end at 2.0, the rest is room to jump.
const SPAN: f32 = 3.5;
/// Height of the figure in metres.
const TALL: f32 = 2.05;

/// A drawn Mochi: RGBA pixels, and where its feet are in them.
pub struct Drawn {
    pub side: usize,
    pub rgba: Vec<u8>,
    pub feet: (f32, f32),
}

/// Plays one animation after the other.
#[derive(Debug, Clone)]
pub struct Player {
    clip: Clip,
    time: f32,
    /// What it did before, and its time then.
    before: Option<(Clip, f32)>,
    since: f32,
    /// An animation that was asked for, and the seconds left of it.
    asked: Option<(Clip, f32)>,
    total: f32,
    /// The mouth moves for this many seconds.
    talking: f32,
}

impl Default for Player {
    fn default() -> Self {
        let clip = Clip::known("Idle");
        Player { clip, time: 0.0, before: None, since: BLEND, asked: None, total: 0.0, talking: 0.0 }
    }
}

impl Player {
    /// Plays this clip for about so long, in whole rounds, whatever the pet would do by itself.
    pub fn ask(&mut self, clip: Clip, seconds: f32) {
        let round = clip.seconds();
        self.asked = Some((clip, (seconds / round).ceil().max(1.0) * round));
        self.go(clip, true);
    }
    pub fn talk(&mut self, seconds: f32) {
        self.talking = seconds;
    }
    pub fn clip(&self) -> Clip {
        self.clip
    }

    fn go(&mut self, clip: Clip, again: bool) {
        if clip != self.clip || again {
            self.before = Some((self.clip, self.time));
            (self.clip, self.time, self.since) = (clip, 0.0, 0.0);
        }
    }

    /// Goes on by this much time. `own` is what the pet does by itself. When it is to keep still,
    /// only the face changes.
    pub fn advance(&mut self, seconds: f32, own: Clip, still: bool) {
        self.asked = self.asked.map(|(c, left)| (c, left - seconds)).filter(|(_, left)| *left > 0.0);
        self.go(self.asked.map_or(own, |a| a.0), false);
        self.total += seconds;
        self.talking = (self.talking - seconds).max(0.0);
        if still {
            (self.time, self.before) = (0.0, None);
            return;
        }
        self.time += seconds;
        self.since += seconds;
        if self.since >= BLEND {
            self.before = None;
        }
    }

    fn pose(&self) -> (Vec<Joint>, [f32; SHAPES]) {
        let f = figure();
        let (mut joints, mut shape) = f.sample(self.clip, self.time);
        if let Some((clip, time)) = self.before {
            let k = (self.since / BLEND).clamp(0.0, 1.0);
            let k = k * k * (3.0 - 2.0 * k);
            let (from, face) = f.sample(clip, time);
            joints.iter_mut().zip(from).for_each(|(j, f)| *j = f.mix(*j, k));
            shape = mix(face, shape, k);
        }
        // The six long animations blink by themselves.
        let blinks = f.clips[self.clip.0].channels.iter().any(|c| matches!(c.way, Way::Face));
        let blink = (self.total % 3.7 - 3.5).max(0.0) / 0.2;
        if !blinks && blink > 0.0 {
            let shut = 1.0 - (blink * 2.0 - 1.0).abs();
            for (eye, happy) in [(BLINK_L, HAPPY_L), (BLINK_R, HAPPY_R)] {
                shape[eye] = shape[eye].max(shut);
                shape[happy] *= 1.0 - shut;
            }
        }
        if self.talking > 0.0 {
            shape[MOUTH_OPEN] = 0.35 + 0.35 * (self.total * 17.0).sin();
            shape[MOUTH_CLOSED] = 0.0;
        }
        (joints, shape)
    }

    /// Draws it so that the figure is `high` pixels tall. `size` is 1 for a grown pet.
    pub fn draw(&self, high: f32) -> Drawn {
        let f = figure();
        let (joints, shape) = self.pose();
        let mut world = vec![[[0.0; 4]; 3]; joints.len()];
        for (i, parent) in &f.order {
            let own = joints[*i].matrix();
            world[*i] = parent.map_or(own, |p| times(&world[p], &own));
        }
        let bones: Vec<Mat> = f.skin.iter().map(|(j, into)| times(&world[*j], into)).collect();

        let side = (high * SPAN / TALL).ceil().clamp(16.0, 1024.0) as usize;
        const FOV: f32 = 24.0;
        let dist = SPAN * 0.5 / (FOV * 0.5).to_radians().tan();
        let camera = Camera { target: v3(0.0, 0.0, SPAN * 0.5 - 0.35), yaw: 0.0, pitch: 5.0, dist, fov: FOV };
        let mut c = Canvas3::new(side, side, 2, camera);
        c.floor(0.0);
        for s in &f.surfaces {
            let moved: Vec<&(Vec<V3>, Vec<V3>)> = s.shapes.iter().collect();
            let (mut pos, mut nrm) = (Vec::with_capacity(s.pos.len()), Vec::with_capacity(s.pos.len()));
            for i in 0..s.pos.len() {
                let (mut p, mut n) = (s.pos[i], s.nrm[i]);
                for (m, w) in moved.iter().zip(shape).filter(|(_, w)| w.abs() > 0.001) {
                    p += m.0[i] * w;
                    n += m.1[i] * w;
                }
                let mut b = [[0.0; 4]; 3];
                for k in 0..4 {
                    let w = s.weights[i][k];
                    if w > 0.0 {
                        let from = &bones[s.joints[i][k] as usize];
                        b.iter_mut().zip(from).for_each(|(b, f)| b.iter_mut().zip(f).for_each(|(b, f)| *b += f * w));
                    }
                }
                let at = |r: &[f32; 4], v: V3| r[0] * v.x + r[1] * v.y + r[2] * v.z;
                // The file has y up and looks along z; the renderer has z up and looks along -y.
                pos.push(v3(at(&b[0], p) + b[0][3], -(at(&b[2], p) + b[2][3]), at(&b[1], p) + b[1][3]));
                nrm.push(v3(at(&b[0], n), -at(&b[2], n), at(&b[1], n)));
            }
            let picture = s.picture.map(|p| (f.pictures[p].w, f.pictures[p].h, f.pictures[p].rgb.as_slice()));
            c.surface(&pos, &nrm, &s.uv, &s.tris, Paint { colour: s.colour.map(|c| c * LIGHT), picture, glow: s.glow, two_sided: s.two_sided });
        }
        let feet = c.project(V3::ZERO).unwrap_or((side as f32 / 2.0, side as f32));
        Drawn { side, rgba: c.finish(), feet }
    }
}

/// The renderer's lamps are made for skin; pale fur needs less, or its shape is lost in white.
const LIGHT: f32 = 0.86;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_figure_has_every_animation() {
        let f = figure();
        assert_eq!((f.clips.len(), f.skin.len(), f.surfaces.len()), (37, 18, 13));
        assert!(CLIPS.iter().all(|c| (1.0..5.0).contains(&Clip::known(c).seconds())));
        assert!(Clip::of("idle").is_none() && Clip::of("Idle").is_some(), "names are exact");
        assert!(Figure::parse(b"glTF").is_none() && Figure::parse(&include_bytes!("../../assets/pet/mochi.glb")[..200_000]).is_none());
    }

    #[test]
    fn it_stands_in_the_middle_and_every_clip_stays_in_the_picture() {
        for name in CLIPS {
            let mut p = Player::default();
            p.ask(Clip::known(name), 1.0);
            for _ in 0..4 {
                p.advance(0.37, Clip::known("Idle"), false);
                let d = p.draw(60.0);
                let solid = |i: usize| d.rgba[i * 4 + 3] == 255;
                let seen = (0..d.side * d.side).filter(|i| solid(*i)).count();
                assert!(seen > d.side * d.side / 20, "{name}: {seen}");
                assert!((0..d.side).all(|i| !solid(i) && !solid(i * d.side) && !solid(i * d.side + d.side - 1)), "{name} is cut off");
            }
        }
    }

    #[test]
    fn what_was_asked_for_ends_and_its_own_life_goes_on() {
        let (idle, hug) = (Clip::known("Idle"), Clip::known("hug"));
        let mut p = Player::default();
        p.ask(hug, 3.0);
        p.advance(3.5, idle, false);
        assert_eq!(p.clip(), hug, "whole rounds: 2 of 2 seconds");
        p.advance(0.6, idle, false);
        assert_eq!(p.clip(), idle);
        // Held still, it shows the face but no movement.
        p.ask(hug, 3.0);
        p.advance(1.0, idle, true);
        assert_eq!((p.clip(), p.time), (hug, 0.0));
    }

    /// `cargo test -- --ignored mochi::tests::sheet`: all animations in one picture, and the time for one.
    #[test]
    #[ignore = "writes a picture"]
    fn sheet() {
        let (columns, high) = (8, 150.0);
        let side = Player::default().draw(high).side;
        let (w, h) = (side * columns, side * CLIPS.len().div_ceil(columns));
        let mut all = vec![205u8; w * h * 3];
        for (i, name) in CLIPS.iter().enumerate() {
            let mut p = Player::default();
            p.ask(Clip::known(name), 9.0);
            p.advance(Clip::known(name).seconds() * 0.45, Clip::known("Idle"), false);
            let d = p.draw(high);
            for y in 0..side {
                for x in 0..side {
                    let from = &d.rgba[(y * side + x) * 4..][..4];
                    let to = &mut all[((i / columns * side + y) * w + i % columns * side + x) * 3..][..3];
                    let a = from[3] as f32 / 255.0;
                    to.iter_mut().zip(from).for_each(|(t, f)| *t = (*t as f32 * (1.0 - a) + *f as f32 * a) as u8);
                }
            }
        }
        let path = std::env::temp_dir().join("mochi.png");
        let mut e = png::Encoder::new(std::fs::File::create(&path).unwrap(), w as u32, h as u32);
        e.set_color(png::ColorType::Rgb);
        e.write_header().unwrap().write_image_data(&all).unwrap();
        let start = std::time::Instant::now();
        (0..20).for_each(|_| drop(Player::default().draw(420.0)));
        println!("{} | {:?} for one of 420", path.display(), start.elapsed() / 20);
    }
}
