//! Draws the pets: the bunny from its pictures, the other five from simple shapes.

use std::collections::BTreeMap;
use std::sync::OnceLock;

use min_ui::{Canvas, Color};

use crate::api::Species;
use crate::pet::motion::{Face, Part, Pose};
use crate::pet::svg::{self, Paint, Seg};
use crate::pet::Point;

// ---------------------------------------------------------------- moving and drawing shapes

/// A move, turn and stretch of points: `(a, b, c, d, e, f)` gives `(ax + cy + e, bx + dy + f)`.
#[derive(Debug, Clone, Copy)]
pub struct Affine([f32; 6]);

impl Affine {
    pub const ONE: Affine = Affine([1.0, 0.0, 0.0, 1.0, 0.0, 0.0]);

    pub fn point(&self, p: Point) -> Point {
        let [a, b, c, d, e, f] = self.0;
        (a * p.0 + c * p.1 + e, b * p.0 + d * p.1 + f)
    }
    /// First `inner`, then `self`.
    pub fn with(self, inner: Affine) -> Affine {
        let [a, b, c, d, e, f] = self.0;
        let [g, h, i, j, k, l] = inner.0;
        Affine([a * g + c * h, b * g + d * h, a * i + c * j, b * i + d * j, a * k + c * l + e, b * k + d * l + f])
    }
    pub fn moved(self, x: f32, y: f32) -> Affine {
        self.with(Affine([1.0, 0.0, 0.0, 1.0, x, y]))
    }
    /// Degrees clockwise around a point.
    pub fn turned(self, degrees: f32, around: Point) -> Affine {
        let (s, c) = degrees.to_radians().sin_cos();
        let (x, y) = around;
        self.with(Affine([c, s, -s, c, x - c * x + s * y, y - s * x - c * y]))
    }
    pub fn scaled(self, sx: f32, sy: f32, around: Point) -> Affine {
        self.with(Affine([sx, 0.0, 0.0, sy, around.0 * (1.0 - sx), around.1 * (1.0 - sy)]))
    }
    /// How much lengths grow.
    fn size(&self) -> f32 {
        let [a, b, c, d, ..] = self.0;
        (a * d - b * c).abs().sqrt()
    }
    fn path(&self, segs: &[Seg]) -> String {
        svg::data(segs.iter().map(|s| match *s {
            Seg::Move(p) => Seg::Move(self.point(p)),
            Seg::Line(p) => Seg::Line(self.point(p)),
            Seg::Quad(a, p) => Seg::Quad(self.point(a), self.point(p)),
            Seg::Cubic(a, b, p) => Seg::Cubic(self.point(a), self.point(b), self.point(p)),
            Seg::Close => Seg::Close,
        }))
    }
}

pub fn fade(c: Color, alpha: f32) -> Color {
    Color::rgba(c.r, c.g, c.b, (f32::from(c.a) * alpha.clamp(0.0, 1.0)).round() as u8)
}

/// Draws on a canvas through an [`Affine`].
pub struct Pen<'a> {
    pub c: &'a mut Canvas,
    pub t: Affine,
}

impl Pen<'_> {
    pub fn at(&mut self, t: Affine) -> Pen<'_> {
        Pen { c: self.c, t }
    }
    pub fn fill(&mut self, segs: &[Seg], color: Color) {
        if color.a > 0 {
            self.c.path(&self.t.path(segs), color);
        }
    }
    pub fn line(&mut self, segs: &[Seg], width: f32, color: Color) {
        if color.a > 0 {
            self.c.stroke(&self.t.path(segs), width * self.t.size(), color);
        }
    }
    /// An open line with round ends.
    pub fn round(&mut self, segs: &[Seg], width: f32, color: Color) {
        self.line(segs, width, color);
        let ends = [segs.first(), segs.last()];
        for end in ends.into_iter().flatten() {
            if let Seg::Move(p) | Seg::Line(p) | Seg::Quad(_, p) | Seg::Cubic(_, _, p) = *end {
                let (x, y) = self.t.point(p);
                self.c.circle(x, y, width * self.t.size() / 2.0, color);
            }
        }
    }
    pub fn oval(&mut self, cx: f32, cy: f32, rx: f32, ry: f32, color: Color) {
        self.fill(&svg::oval(cx, cy, rx, ry), color);
    }
}

// ---------------------------------------------------------------- the bunny's pictures

struct Piece {
    segs: Vec<Seg>,
    /// Left, top, width and height of the box around it.
    frame: (f32, f32, f32, f32),
    fill: Option<Paint>,
    stroke: Option<(Color, f32)>,
    alpha: f32,
}

fn sample(stops: &[(f32, Color)], t: f32) -> Color {
    let Some(first) = stops.first() else { return Color::rgba(0, 0, 0, 0) };
    let mut before = *first;
    for &(at, c) in stops {
        if t <= at {
            let k = if at > before.0 { (t - before.0) / (at - before.0) } else { 1.0 };
            let mix = |a: u8, b: u8| (f32::from(a) + (f32::from(b) - f32::from(a)) * k.clamp(0.0, 1.0)).round() as u8;
            return Color::rgba(mix(before.1.r, c.r), mix(before.1.g, c.g), mix(before.1.b, c.b), mix(before.1.a, c.a));
        }
        before = (at, c);
    }
    before.1
}

fn piece(shape: &svg::Shape) -> Piece {
    let mut segs = svg::segments(&shape.path);
    if let Some((angle, x, y)) = shape.turn {
        let t = Affine::ONE.turned(angle, (x, y));
        segs = svg::segments(&t.path(&segs));
    }
    let (mut low, mut high) = ((f32::MAX, f32::MAX), (f32::MIN, f32::MIN));
    for s in &segs {
        let points = match *s {
            Seg::Move(p) | Seg::Line(p) => vec![p],
            Seg::Quad(a, p) => vec![a, p],
            Seg::Cubic(a, b, p) => vec![a, b, p],
            Seg::Close => vec![],
        };
        for p in points {
            low = (low.0.min(p.0), low.1.min(p.1));
            high = (high.0.max(p.0), high.1.max(p.1));
        }
    }
    let solid = |p: &Paint| match p {
        Paint::Solid(c) => *c,
        Paint::Linear(_, _, stops) | Paint::Radial(_, _, stops) => sample(stops, 0.5),
    };
    Piece {
        segs,
        frame: (low.0, low.1, high.0 - low.0, high.1 - low.1),
        fill: shape.fill.clone(),
        stroke: shape.stroke.as_ref().map(|(p, w)| (solid(p), *w)),
        alpha: shape.alpha,
    }
}

type Layers = BTreeMap<String, Vec<Piece>>;

fn bunny_art() -> &'static Layers {
    static ART: OnceLock<Layers> = OnceLock::new();
    ART.get_or_init(|| {
        let groups = svg::parse(&[include_str!("../../assets/pet/bunny.svg"), include_str!("../../assets/pet/bunny_faces.svg")]);
        groups.into_iter().map(|(id, shapes)| (id, shapes.iter().map(piece).collect())).collect()
    })
}

/// The canvas has flat colours only, so a gradient is drawn as a few smaller copies of the shape, one
/// on the other, shrunk towards where the gradient starts.
fn gradient(pen: &mut Pen, p: &Piece, paint: &Paint, alpha: f32) {
    let (x, y, w, h) = p.frame;
    let t = pen.t;
    let copy = |pen: &mut Pen, to: Point, s: f32, color: Color| {
        pen.at(t.scaled(s, s, to)).fill(&p.segs, fade(color, alpha));
    };
    match paint {
        Paint::Solid(c) => pen.fill(&p.segs, fade(*c, alpha)),
        Paint::Linear(start, end, stops) => {
            // Towards the far end, in the middle across, and a little inside so nothing sticks out.
            let anchor = (x + (0.5 + (end.0 - start.0) * 0.4) * w, y + (0.5 + (end.1 - start.1) * 0.4) * h);
            for s in [1.0, 0.74, 0.5, 0.3] {
                copy(pen, anchor, s, sample(stops, 1.0 - s * 0.85));
            }
        }
        Paint::Radial(centre, radius, stops) => {
            let anchor = (x + centre.0 * w, y + centre.1 * h);
            if stops.iter().all(|s| s.1.a == 255) {
                for (s, at) in [(1.0, 0.93), (0.9, 0.74), (0.72, 0.5), (0.46, 0.2)] {
                    copy(pen, anchor, s, sample(stops, at));
                }
            } else {
                // A soft glow: each layer adds what the one below it lacks.
                let mut have = 0.0;
                for s in [0.96, 0.8, 0.64, 0.48, 0.3] {
                    let c = sample(stops, (s - 0.08) * 0.5 / radius);
                    let want = f32::from(c.a) / 255.0;
                    let add = ((want - have) / (1.0 - have)).max(0.0);
                    have = want.max(have);
                    copy(pen, anchor, s, Color::rgba(c.r, c.g, c.b, (add * 255.0).round() as u8));
                }
            }
        }
    }
}

fn layer(pen: &mut Pen, id: &str, alpha: f32) {
    if alpha <= 0.01 {
        return;
    }
    for p in bunny_art().get(id).map_or(&[][..], |v| v) {
        let alpha = alpha * p.alpha;
        if let Some(paint) = &p.fill {
            gradient(pen, p, paint, alpha);
        }
        if let Some((color, width)) = p.stroke {
            pen.line(&p.segs, width, fade(color, alpha));
        }
    }
}

struct FaceArt {
    eyes: &'static [&'static str],
    brows: Option<&'static str>,
    mouth: &'static str,
    blush: f32,
    blinks: bool,
}

fn face_art(face: Face) -> FaceArt {
    let art = |eyes, brows, mouth, blush, blinks| FaceArt { eyes, brows, mouth, blush, blinks };
    match face {
        Face::Happy => art(&["eyes"], Some("brows"), "mouth", 1.0, true),
        Face::Excited => art(&["eyes", "eyes_excited"], Some("brows"), "mouth_excited", 1.2, true),
        Face::Loving => art(&["eyes_loving"], None, "mouth", 1.5, false),
        Face::Playful => art(&["eyes_playful"], Some("brows"), "mouth_playful", 1.0, true),
        Face::Shy => art(&["eyes_shy"], Some("brows"), "mouth_shy", 2.0, true),
        Face::Calm => art(&["eyes_calm"], Some("brows"), "mouth_calm", 1.0, false),
        Face::Sleepy => art(&["eyes_sleepy"], None, "mouth_sleepy", 0.8, false),
        Face::Hungry => art(&["eyes_hungry"], Some("brows"), "mouth_hungry", 1.0, true),
        Face::Sad => art(&["eyes_sad"], Some("brows_sad"), "mouth_sad", 0.6, true),
        Face::Worried => art(&["eyes"], Some("brows_worried"), "mouth_worried", 0.7, true),
        Face::Surprised => art(&["eyes_surprised"], Some("brows_surprised"), "mouth_surprised", 1.0, true),
        Face::Eating => art(&["eyes_eating"], Some("brows"), "mouth_chew_open", 1.0, false),
    }
}

fn eyes(pen: &mut Pen, face: Face, pose: &Pose, closing: f32) {
    let art = face_art(face);
    let blink = if art.blinks { pose.blink.max(closing) } else { closing };
    let t = pen.t.moved(pose.look.0 * 9.0, pose.look.1 * 7.0).scaled(1.0, 1.0 - blink * 0.92, (400.0, 430.0));
    for id in art.eyes {
        layer(&mut pen.at(t), id, 1.0);
    }
}

/// Brows and mouth.
fn features(pen: &mut Pen, face: Face, pose: &Pose, alpha: f32) {
    let art = face_art(face);
    let base = pen.t;
    if let Some(brows) = art.brows {
        layer(&mut pen.at(base.moved(pose.look.0 * 5.0, pose.look.1 * 4.0)), brows, alpha);
    }
    // Chewing goes between two mouths.
    let mouth = if face == Face::Eating && (pose.time_ms / 170.0) as u32 % 2 == 1 { "mouth_chew_closed" } else { art.mouth };
    let open = pose.mouth_open;
    let t = base.moved(pose.look.0 * 3.0, pose.look.1 * 2.0).scaled(1.0 + open * 0.3, 1.0 + open * 1.4, (400.0, 500.0));
    layer(&mut pen.at(t), mouth, alpha);
}

fn bunny(pen: &mut Pen, pose: &Pose) {
    let world = pen.t;
    // The shadow stays on the ground and shrinks in a jump.
    let shrink = (1.0 - pose.lift / 260.0).clamp(0.55, 1.0);
    layer(&mut pen.at(world.scaled(shrink * pose.spin_x.max(0.6), shrink, (400.0, 835.0))), "shadow", 1.0);

    let feet = (400.0, 835.0);
    let body = world
        .moved(pose.shift_x, -pose.lift)
        .turned(pose.flip, (400.0, 520.0))
        .turned(pose.tilt, feet)
        .scaled(pose.squash_x * (1.0 - pose.inhale * 0.006) * pose.spin_x, pose.squash_y * (1.0 + pose.inhale * 0.016), feet);
    let head = body
        .moved(pose.head_x + pose.gaze.0 * 4.0, pose.head_nod + pose.head_bob * 3.5 + pose.gaze.1 * 2.0)
        .turned(pose.head_tilt + pose.gaze.0 * 2.5 + (pose.time_ms / 1900.0).sin() * 1.2, (400.0, 575.0));
    let arms = |pen: &mut Pen| {
        for (id, angle, up, shoulder, inward) in [("arm_left", pose.arm_left, pose.arm_up_left, 300.0, 1.0), ("arm_right", -pose.arm_right, pose.arm_up_right, 500.0, -1.0)] {
            let t = body.moved(inward * 14.0 * up, -245.0 * up).turned(angle - inward * 18.0 * up, (shoulder, 648.0));
            layer(&mut pen.at(t), id, 1.0);
        }
    };

    layer(&mut pen.at(body.turned(pose.tail, (530.0, 762.0))), "tail", 1.0);
    layer(&mut pen.at(head.turned(-pose.ear_left, (322.0, 262.0))), "ear_left", 1.0);
    layer(&mut pen.at(head.turned(pose.ear_right, (478.0, 262.0))), "ear_right", 1.0);
    // Hands behind the back go behind the body.
    let behind = pose.arms_behind > 0.5;
    if behind {
        arms(pen);
    }
    layer(&mut pen.at(body), "body", 1.0);
    layer(&mut pen.at(body), "feet", 1.0);
    layer(&mut pen.at(body.turned(pose.scarf, (400.0, 600.0))), "scarf", 1.0);

    let pen = &mut pen.at(head);
    layer(pen, "head", 1.0);
    let glow = (pose.blush * face_art(pose.face).blush).clamp(0.0, 2.2);
    let cheeks = 1.0 + (glow - 1.0).max(0.0) * 0.25;
    layer(&mut pen.at(head.scaled(cheeks, cheeks, (400.0, 506.0))), "cheeks", glow.min(1.0));
    // A new face comes behind a quick blink; brows and mouth fade across.
    if pose.change < 0.5 {
        eyes(pen, pose.prev_face, pose, pose.change * 2.0);
    } else {
        eyes(pen, pose.face, pose, (1.0 - pose.change) * 2.0);
    }
    if pose.change < 1.0 {
        features(pen, pose.prev_face, pose, 1.0 - pose.change);
    }
    features(pen, pose.face, pose, pose.change);
    layer(&mut pen.at(head.moved(pose.look.0 * 3.0, pose.look.1 * 2.0)), "nose", 1.0);
    if !behind {
        arms(&mut pen.at(world));
    }
}

// ---------------------------------------------------------------- the other five

#[derive(Debug, Clone, Copy, PartialEq)]
enum Eyes {
    Open,
    Happy,
    Closed,
    Sad,
    Heart,
    Surprised,
}

#[derive(Debug, Clone, Copy, PartialEq)]
enum Mouth {
    Smile,
    Cat,
    Open,
    O,
    Flat,
}

fn expression(pose: &Pose, species: Species) -> (Eyes, Mouth) {
    use Eyes as E;
    use Mouth as M;
    match pose.face {
        Face::Happy => (E::Open, if species == Species::Cat { M::Cat } else { M::Smile }),
        Face::Excited => (E::Open, M::Open),
        Face::Loving => (E::Heart, M::Cat),
        Face::Playful => (E::Happy, M::Open),
        Face::Shy | Face::Calm => (E::Happy, M::Cat),
        Face::Sleepy => (E::Closed, M::Smile),
        Face::Hungry => (E::Open, M::O),
        Face::Sad => (E::Sad, M::Flat),
        Face::Worried => (E::Sad, M::O),
        Face::Surprised => (E::Surprised, M::O),
        Face::Eating => (E::Happy, if (pose.time_ms / 180.0) as u32 % 2 == 0 { M::Open } else { M::Cat }),
    }
}

const INK: Color = Color::rgb(0x3B, 0x2F, 0x2F);
const WHITE: Color = Color::rgb(255, 255, 255);
const ORANGE: Color = Color::rgb(0xFF, 0xA5, 0x3B);
const PINK: Color = Color::rgb(0xFF, 0x7F, 0x98);
const LINE: f32 = 0.034;
const THIN: f32 = 0.026;

/// Fur, patch, inner ear, feet, nose.
fn colours(species: Species) -> [Color; 5] {
    let c = Color::hex;
    match species {
        Species::Cat => [c(0xD9D2E6), c(0xF6F2FA), c(0xFFB6C4), c(0xD9D2E6), c(0xFF8FA3)],
        Species::Bunny => [WHITE, c(0xFFEEF2), c(0xFFB6C4), WHITE, c(0xFF8FA3)],
        Species::Bear => [c(0xC8976A), c(0xEFD8BA), c(0xEFD8BA), c(0xB98559), INK],
        Species::Penguin => [c(0x55638A), WHITE, c(0x55638A), ORANGE, ORANGE],
        Species::Fox => [c(0xF2884B), WHITE, c(0xFFE6D6), c(0x3B2F2F), INK],
        Species::Duckling => [c(0xFFD95A), c(0xFFF1A8), c(0xFFD95A), ORANGE, ORANGE],
    }
}

/// An oval with a dark outline, turned around its middle.
fn blob(pen: &mut Pen, (cx, cy): Point, rx: f32, ry: f32, fill: Color, outline: bool, turn: f32) {
    let pen = &mut pen.at(pen.t.turned(turn, (cx, cy)));
    let shape = svg::oval(cx, cy, rx, ry);
    pen.fill(&shape, fill);
    if outline {
        pen.line(&shape, LINE, INK);
    }
}

/// Part of an oval's edge; degrees clockwise from the right.
fn arc(cx: f32, cy: f32, rx: f32, ry: f32, from: f32, sweep: f32) -> Vec<Seg> {
    (0..=8)
        .map(|i| {
            let (s, c) = (from + sweep * i as f32 / 8.0).to_radians().sin_cos();
            let p = (cx + rx * c, cy + ry * s);
            if i == 0 { Seg::Move(p) } else { Seg::Line(p) }
        })
        .collect()
}

/// A pointed ear with a soft tip.
fn ear(a: Point, tip: Point, b: Point) -> [Seg; 5] {
    let toward = |p: Point| (p.0 + (tip.0 - p.0) * 0.82, p.1 + (tip.1 - p.1) * 0.82);
    [Seg::Move(a), Seg::Line(toward(a)), Seg::Quad(tip, toward(b)), Seg::Line(b), Seg::Close]
}

pub fn heart(c: Point, s: f32) -> [Seg; 6] {
    let (x, y) = c;
    [
        Seg::Move((x, y + s * 0.9)),
        Seg::Cubic((x - s * 1.5, y - s * 0.1), (x - s * 0.6, y - s * 1.2), (x, y - s * 0.35)),
        Seg::Cubic((x + s * 0.6, y - s * 1.2), (x + s * 1.5, y - s * 0.1), (x, y + s * 0.9)),
        Seg::Close,
        Seg::Move((x, y + s * 0.9)),
        Seg::Close,
    ]
}

fn ears(pen: &mut Pen, species: Species, droop: f32) {
    let [fur, _, inner, ..] = colours(species);
    let pointed = match species {
        Species::Cat => Some(((-0.47, -0.06), (-0.4, -0.56), (-0.1, -0.33), false)),
        Species::Fox => Some(((-0.48, -0.04), (-0.44, -0.66), (-0.08, -0.33), true)),
        _ => None,
    };
    let t = pen.t;
    if let Some((a, p, b, dark_tip)) = pointed {
        for side in [1.0, -1.0] {
            let m = |q: (f32, f32)| (q.0 * side, q.1);
            let (a, p, b): (Point, Point, Point) = (m(a), m(p), m(b));
            // Drooping ears fold outward around their base.
            let pen = &mut pen.at(t.turned(-side * droop * 28.0, ((a.0 + b.0) / 2.0, (a.1 + b.1) / 2.0)));
            let outer = ear(a, p, b);
            pen.fill(&outer, fur);
            let in_a = (a.0 + (p.0 - a.0) * 0.18 + (b.0 - a.0) * 0.22, a.1 + (p.1 - a.1) * 0.18);
            pen.fill(&ear(in_a, (p.0 + (b.0 - p.0) * 0.15, p.1 + 0.1), (b.0 + (a.0 - b.0) * 0.2, b.1 - 0.02)), inner);
            if dark_tip {
                let near = |q: Point| (p.0 + (q.0 - p.0) * 0.3, p.1 + (q.1 - p.1) * 0.3);
                pen.fill(&ear(near(a), p, near(b)), INK);
            }
            pen.line(&outer, LINE, INK);
        }
        return;
    }
    match species {
        Species::Bear => {
            for x in [-0.35, 0.35] {
                blob(pen, (x, -0.28), 0.15, 0.15, fur, true, 0.0);
                blob(pen, (x, -0.27), 0.075, 0.075, inner, false, 0.0);
            }
        }
        Species::Bunny => {
            for side in [-1.0, 1.0] {
                let pen = &mut pen.at(t.turned(side * (10.0 + droop * 55.0), (side * 0.17, -0.3)));
                blob(pen, (side * 0.17, -0.62), 0.105, 0.32, fur, true, 0.0);
                blob(pen, (side * 0.17, -0.6), 0.05, 0.22, inner, false, 0.0);
            }
        }
        _ => {}
    }
}

fn pet(pen: &mut Pen, species: Species, pose: &Pose) {
    let [fur, patch, _, feet, nose] = colours(species);
    let lift = pose.lift / 420.0;
    let droop = ((pose.ear_left + pose.ear_right) / 68.0).clamp(0.0, 1.0);
    let ground = pen.t;
    let shadow = (1.0 - lift * 0.6).clamp(0.5, 1.0);
    pen.oval(0.0, 1.0, 0.46 * shadow, 0.065, Color::rgba(0x12, 0x0A, 0x24, 0x50));

    let sx = (pose.squash_x - pose.inhale * 0.013) * pose.spin_x;
    let sy = pose.squash_y + pose.inhale * 0.022;
    let body = ground.moved(pose.shift_x / 700.0, -lift).scaled(sx, sy, (0.0, 1.0)).turned(pose.tilt + pose.flip, (0.0, 0.45));
    let pen = &mut pen.at(body);

    // The tail.
    if species == Species::Fox {
        let pen = &mut pen.at(body.turned(pose.tail, (0.26, 0.82)));
        blob(pen, (0.48, 0.56), 0.16, 0.33, fur, true, 32.0);
        pen.at(pen.t.turned(32.0, (0.48, 0.56))).oval(0.48, 0.32, 0.09, 0.085, WHITE);
    } else if species == Species::Cat {
        let pen = &mut pen.at(body.turned(pose.tail, (0.28, 0.86)));
        let path = [Seg::Move((0.26, 0.86)), Seg::Cubic((0.62, 0.9), (0.62, 0.5), (0.52, 0.36))];
        pen.round(&path, 0.15, INK);
        pen.round(&path, 0.09, fur);
    }
    ears(pen, species, droop);

    // Feet, body, arms.
    for x in [-0.15, 0.15] {
        blob(pen, (x, 0.95), 0.11, 0.055, feet, true, 0.0);
    }
    blob(pen, (0.0, 0.68), 0.34, 0.29, fur, true, 0.0);
    let (wide, high) = if species == Species::Penguin { (0.24, 0.23) } else { (0.19, 0.17) };
    blob(pen, (0.0, 0.72), wide, high, patch, false, 0.0);
    let up = |lift: f32| -245.0 * lift / 500.0;
    blob(pen, (-0.33, 0.64 + up(pose.arm_up_left)), 0.075, 0.12, fur, true, 25.0 + pose.arm_left);
    let t = pen.t;
    blob(&mut pen.at(t.turned(-pose.arm_right, (0.27, 0.54))), (0.33, 0.64 + up(pose.arm_up_right)), 0.075, 0.12, fur, true, -25.0);

    // The head, with a soft light on it.
    let pen = &mut pen.at(t.moved(pose.head_x / 500.0, pose.head_nod / 500.0).turned(pose.head_tilt, (0.0, 0.45)));
    blob(pen, (0.0, 0.06), 0.5, 0.43, fur, true, 0.0);
    pen.at(pen.t.turned(-25.0, (-0.2, -0.17))).oval(-0.2, -0.17, 0.17, 0.1, Color::rgba(255, 255, 255, 0x4A));
    match species {
        Species::Penguin => [-0.16, 0.16].into_iter().for_each(|x| blob(pen, (x, 0.12), 0.24, 0.27, patch, false, 0.0)),
        Species::Fox => [-0.2, 0.2].into_iter().for_each(|x| blob(pen, (x, 0.24), 0.21, 0.15, patch, false, 0.0)),
        Species::Bear => blob(pen, (0.0, 0.24), 0.17, 0.12, patch, true, 0.0),
        Species::Duckling => [-0.05, 0.0, 0.05].into_iter().for_each(|dx| pen.round(&arc(dx, -0.39, 0.05, 0.06, 180.0, 120.0), THIN, INK)),
        _ => {}
    }

    // The face.
    let (look, mouth) = expression(pose, species);
    for side in [-1.0, 1.0] {
        eye(pen, (side * 0.19, 0.1), look, pose, side);
        pen.oval(side * 0.32, 0.22, 0.075, 0.042, fade(PINK, 0.55 * (0.45 * pose.blush).min(1.0) * 1.6));
    }
    if matches!(species, Species::Duckling | Species::Penguin) {
        let open = matches!(mouth, Mouth::Open | Mouth::O) || pose.mouth_open > 0.25;
        if species == Species::Duckling {
            if open {
                blob(pen, (0.0, 0.19), 0.12, 0.04, ORANGE, true, 0.0);
                blob(pen, (0.0, 0.27), 0.1, 0.035, ORANGE, true, 0.0);
            } else {
                blob(pen, (0.0, 0.21), 0.13, 0.055, ORANGE, true, 0.0);
                pen.round(&[Seg::Move((-0.09, 0.21)), Seg::Line((0.09, 0.21))], 0.018, INK);
            }
        } else {
            let beak = [Seg::Move((-0.06, 0.18)), Seg::Line((0.06, 0.18)), Seg::Line((0.0, if open { 0.28 } else { 0.25 })), Seg::Close];
            pen.fill(&beak, ORANGE);
            pen.line(&beak, THIN, INK);
        }
        return;
    }
    let y = if species == Species::Bear { 0.19 } else { 0.18 };
    blob(pen, (0.0, y), 0.04, 0.028, nose, !matches!(species, Species::Bear | Species::Fox), 0.0);
    let mouth = if pose.mouth_open > 0.25 { Mouth::Open } else { mouth };
    let y = y + 0.07;
    match mouth {
        Mouth::Smile => pen.round(&arc(0.0, y - 0.01, 0.05, 0.035, 20.0, 140.0), THIN, INK),
        Mouth::Cat => [-0.035, 0.035].into_iter().for_each(|x| pen.round(&arc(x, y - 0.005, 0.035, 0.025, 0.0, 180.0), THIN, INK)),
        Mouth::Open => {
            pen.oval(0.0, y + 0.01, 0.055, 0.045, Color::hex(0x5A2630));
            pen.oval(0.0, y + 0.03, 0.035, 0.02, Color::hex(0xFF8FA3));
        }
        Mouth::O => pen.line(&svg::oval(0.0, y + 0.01, 0.03, 0.03), THIN, INK),
        Mouth::Flat => pen.round(&[Seg::Move((-0.04, y)), Seg::Line((0.04, y))], THIN, INK),
    }
    if species == Species::Cat {
        for side in [-1.0, 1.0] {
            for dy in [-0.02, 0.03] {
                pen.round(&[Seg::Move((side * 0.36, 0.2 + dy)), Seg::Line((side * 0.5, 0.18 + dy * 2.0))], 0.018, INK);
            }
        }
    }
}

fn eye(pen: &mut Pen, (x, y): Point, kind: Eyes, pose: &Pose, side: f32) {
    match kind {
        Eyes::Happy => pen.round(&arc(x, y + 0.025, 0.065, 0.055, 200.0, 140.0), LINE, INK),
        Eyes::Closed => pen.round(&arc(x, y - 0.01, 0.065, 0.05, 20.0, 140.0), LINE, INK),
        Eyes::Heart => pen.fill(&heart((x, y), 0.07), Color::hex(0xFF4D6D)),
        Eyes::Open | Eyes::Sad | Eyes::Surprised => {
            let big = if kind == Eyes::Surprised { 1.2 } else { 1.0 };
            let open = (1.0 - pose.blink).clamp(0.0, 1.0);
            let (rx, ry) = (0.066 * big, 0.088 * big * open);
            if ry < 0.012 {
                pen.round(&[Seg::Move((x - rx, y)), Seg::Line((x + rx, y))], 0.03, INK);
            } else {
                let (ex, ey) = (x + pose.look.0 * 0.03, y + pose.look.1 * 0.025);
                pen.oval(ex, ey, rx, ry, INK);
                pen.oval(ex - 0.022, ey - 0.035 * open, 0.027 * big, 0.027 * big, WHITE);
                pen.oval(ex + 0.022, ey + 0.028 * open, 0.012 * big, 0.012 * big, WHITE);
            }
            if kind == Eyes::Sad {
                pen.round(&[Seg::Move((x - side * 0.02, y - 0.16)), Seg::Line((x + side * 0.07, y - 0.12))], THIN, INK);
            }
        }
    }
}

// ---------------------------------------------------------------- all of them

/// Draws a pet standing at `ground` (the middle between its feet), `height` pixels high (the bunny's
/// ears reach nearly that high, and so do the others').
pub fn draw(c: &mut Canvas, species: Species, pose: &Pose, ground: Point, height: f32) {
    if species == Species::Bunny {
        let t = Affine::ONE.moved(ground.0, ground.1).scaled(height / 900.0, height / 900.0, (0.0, 0.0)).moved(-400.0, -835.0);
        bunny(&mut Pen { c, t }, pose);
    } else {
        let unit = height / 2.05;
        let t = Affine::ONE.moved(ground.0, ground.1).scaled(unit, unit, (0.0, 0.0)).moved(0.0, -1.0);
        pet(&mut Pen { c, t }, species, pose);
    }
}

/// The part under a point for a pet drawn like that. The other five count as belly all over.
pub fn hit(species: Species, point: Point, ground: Point, height: f32) -> Option<Part> {
    if species != Species::Bunny {
        let dx = (point.0 - ground.0) / (height * 0.35);
        let dy = (point.1 - (ground.1 - height * 0.43)) / (height * 0.46);
        return (dx * dx + dy * dy <= 1.0).then_some(Part::Belly);
    }
    let s = height / 900.0;
    let x = (point.0 - ground.0) / s + 400.0;
    let y = (point.1 - ground.1) / s + 835.0;
    if !(40.0..=880.0).contains(&y) || !(140.0..=690.0).contains(&x) {
        None
    } else if y < 290.0 {
        Some(if x < 400.0 { Part::EarLeft } else { Part::EarRight })
    } else if y < 590.0 {
        Some(Part::Head)
    } else if y < 770.0 {
        (240.0..=620.0).contains(&x).then_some(Part::Belly)
    } else {
        (230.0..=570.0).contains(&x).then_some(Part::Feet)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn affines_compose_from_the_inside_out() {
        let t = Affine::ONE.moved(10.0, 0.0).scaled(2.0, 2.0, (0.0, 0.0));
        assert_eq!(t.point((1.0, 1.0)), (12.0, 2.0));
        let r = Affine::ONE.turned(90.0, (1.0, 1.0)).point((2.0, 1.0));
        assert!((r.0 - 1.0).abs() < 1e-5 && (r.1 - 2.0).abs() < 1e-5, "{r:?}");
        assert_eq!(t.size(), 2.0);
    }

    #[test]
    fn colours_between_stops() {
        let stops = [(0.0, Color::rgb(0, 0, 0)), (0.5, Color::rgb(100, 100, 100)), (1.0, Color::rgba(100, 100, 100, 0))];
        assert_eq!(sample(&stops, 0.25), Color::rgb(50, 50, 50));
        assert_eq!(sample(&stops, 0.75).a, 128);
        assert_eq!(sample(&stops, 2.0).a, 0);
        assert_eq!(sample(&[], 0.5).a, 0);
    }

    #[test]
    fn a_touch_finds_the_right_part() {
        // 900 high with the feet at (400, 835): the screen is the picture.
        let at = |x, y| hit(Species::Bunny, (x, y), (400.0, 835.0), 900.0);
        assert_eq!(at(300.0, 150.0), Some(Part::EarLeft));
        assert_eq!(at(500.0, 150.0), Some(Part::EarRight));
        assert_eq!(at(400.0, 450.0), Some(Part::Head));
        assert_eq!(at(400.0, 700.0), Some(Part::Belly));
        assert_eq!(at(400.0, 810.0), Some(Part::Feet));
        assert_eq!(at(200.0, 810.0), None);
        assert_eq!(at(50.0, 450.0), None);
        assert_eq!(hit(Species::Fox, (100.0, 60.0), (100.0, 100.0), 100.0), Some(Part::Belly));
        assert_eq!(hit(Species::Fox, (180.0, 60.0), (100.0, 100.0), 100.0), None);
    }

    #[test]
    fn every_face_has_its_pictures() {
        let faces = [Face::Happy, Face::Excited, Face::Loving, Face::Playful, Face::Shy, Face::Calm, Face::Sleepy, Face::Hungry, Face::Sad, Face::Worried, Face::Surprised, Face::Eating];
        for f in faces {
            let art = face_art(f);
            for id in art.eyes.iter().chain(art.brows.iter()).chain([&art.mouth]) {
                assert!(bunny_art().contains_key(*id), "{f:?} {id}");
            }
        }
    }
}
