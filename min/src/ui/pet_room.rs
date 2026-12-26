//! Draws the pet's room by day and by night, and the pet standing in it.

use min_ui::prelude::*;

use crate::api::Species;
use crate::pet::art::{self, fade, heart, Affine, Pen};
use crate::pet::mochi::Player;
use crate::pet::motion::Pose;
use crate::pet::svg::{self, Seg};
use crate::pet::toys::{Toy, Toys};
use crate::pet::Point;

/// Everything seen in the room at one moment.
pub struct Room<'a> {
    pub species: Species,
    pub pose: &'a Pose,
    /// The bunny is Mochi, a figure in 3D that has animations instead of a pose.
    pub mochi: &'a Player,
    /// Size by age, see `Stage::scale`.
    pub scale: f32,
    pub day: bool,
    /// An envelope beside the pet: something is hidden here.
    pub note: bool,
    pub toys: &'a Toys,
}

/// The room is a picture: its colours are its own, one set for the day and one for the night.
struct Colours {
    wall: u32,
    wood: u32,
    wainscot: u32,
    floor: u32,
    joint: u32,
    sky: u32,
    rug: u32,
    rug_dots: u32,
    jar_glass: u8,
}

const DAY: Colours = Colours { wall: 0xFBDCD2, wood: 0xFFF4EA, wainscot: 0xF4C8BC, floor: 0xD9A583, joint: 0xC99170, sky: 0xA9E0EC, rug: 0x4FA9AE, rug_dots: 0xC5ECE8, jar_glass: 0x66 };
const NIGHT: Colours = Colours { wall: 0x4A3450, wood: 0x8A6470, wainscot: 0x3D2A44, floor: 0x6A4644, joint: 0x573837, sky: 0x1F2A52, rug: 0x2F7F86, rug_dots: 0x8FD3CF, jar_glass: 0x2E };

const SUN: u32 = 0xFFD27A;
const MOON: u32 = 0xFFE9A8;
const CREAM: u32 = 0xFFF3EA;
const LEAF: u32 = 0x5FAE8E;
const POT: u32 = 0xE98A6D;
const POT_RIM: u32 = 0xD9775C;
const LID: u32 = 0xC98F62;
const JAR_RIM: u32 = 0xCFF1EE;
const PAPER: u32 = 0xFFD7DE;
const PINK: u32 = 0xFF7F98;
const BOWL: u32 = 0x7FD6CE;
const BOWL_RIM: u32 = 0x4C9FA3;
const CARROT: u32 = 0xF29457;
const BALL: u32 = 0xFF9DB0;
const ENVELOPE_LINE: u32 = 0xE8B9AC;
const ENVELOPE_HEART: u32 = 0xF0607F;

/// From the floor's back edge down to the bottom of the room.
const FLOOR: f32 = 153.0;
/// How far above the bottom of the room the pet's feet stand.
const GROUND: f32 = 72.0;
/// The pet's height when it is grown and there is room.
const PET_HEIGHT: f32 = 286.0;
pub const BALL_RADIUS: f32 = 16.5;
/// The length of a carrot from the bowl.
const CARROT_LENGTH: f32 = 34.0;

/// The carrot in the bowl, in a room of this size.
pub fn bowl_spot(width: f32, height: f32) -> Point {
    (width * 0.123, height - FLOOR + 27.0)
}

/// Where the ball lies.
pub fn ball_spot(width: f32, height: f32) -> Point {
    (width * 0.892, height - FLOOR + 51.5)
}

/// Where the pet stands and how high it is, in a room of this size.
pub fn stand(width: f32, height: f32, scale: f32) -> (Point, f32) {
    let ground = (width / 2.0, height - GROUND);
    let high = PET_HEIGHT.min(ground.1 * 0.76).min(width * 0.86).max(80.0);
    (ground, high * scale)
}

fn solid(hex: u32) -> Color {
    Color::hex(hex)
}

fn path(c: &mut Canvas, segs: &[Seg], color: Color) {
    c.path(&svg::data(segs.iter().copied()), color);
}

fn polygon(c: &mut Canvas, points: &[Point], color: Color) {
    let segs: Vec<Seg> = points.iter().enumerate().map(|(i, p)| if i == 0 { Seg::Move(*p) } else { Seg::Line(*p) }).chain([Seg::Close]).collect();
    path(c, &segs, color);
}

fn oval(c: &mut Canvas, x: f32, y: f32, rx: f32, ry: f32, color: Color) {
    path(c, &svg::oval(x, y, rx, ry), color);
}

/// A rounded top on straight sides.
fn arch(left: f32, top: f32, right: f32, bottom: f32) -> [Seg; 6] {
    let r = (right - left) / 2.0;
    let (mid, shoulder, k) = (left + r, top + r, r * 0.5523);
    [
        Seg::Move((left, bottom)),
        Seg::Line((left, shoulder)),
        Seg::Cubic((left, shoulder - k), (mid - k, top), (mid, top)),
        Seg::Cubic((mid + k, top), (right, shoulder - k), (right, shoulder)),
        Seg::Line((right, bottom)),
        Seg::Close,
    ]
}

fn walls(c: &mut Canvas, p: &Colours, rail: f32) {
    let (w, h) = (c.width, c.height);
    let trim = h - FLOOR;
    c.rect(0.0, 0.0, w, h, 0.0, solid(p.wall));
    c.rect(0.0, rail, w, 7.0, 0.0, solid(p.wood));
    c.rect(0.0, rail + 7.0, w, trim - rail - 7.0, 0.0, solid(p.wainscot));
    // Panels in the wainscot.
    let mut x = 22.0;
    while x < w {
        c.rect(x, rail + 18.0, 2.0, (trim - rail - 30.0).max(0.0), 1.0, fade(solid(p.wall), 0.45));
        x += 46.0;
    }
    c.rect(0.0, trim, w, 9.0, 0.0, solid(p.wood));
    c.rect(0.0, trim + 9.0, w, h - trim - 9.0, 0.0, solid(p.floor));
    let rows = [trim + 9.0, trim + 51.0, trim + 109.0, h + 4.0];
    c.rect(0.0, rows[1], w, 2.0, 0.0, solid(p.joint));
    c.rect(0.0, rows[2], w, 2.0, 0.0, solid(p.joint));
    // Where the floorboards' ends meet, row by row.
    for (i, at) in [0.18, 0.66, 0.4, 0.9, 0.12, 0.58].into_iter().enumerate() {
        c.rect(w * at, rows[i / 2], 2.0, rows[i / 2 + 1] - rows[i / 2], 0.0, solid(p.joint));
    }
}

/// The arched window with a sun and a cloud, or the moon and stars; lower when the wall is low.
fn window(c: &mut Canvas, p: &Colours, rail: f32, day: bool) {
    let high = 120.0f32.min(rail - 34.0);
    let (left, right) = (16.0, 111.0);
    let bottom = rail - 24.0;
    let top = bottom - high;
    path(c, &arch(left, top, right, bottom), solid(p.wood));
    path(c, &arch(left + 8.0, top + 8.0, right - 8.0, bottom - 5.0), solid(p.sky));
    if day {
        c.circle(left + 62.0, top + 39.0, 18.0, fade(solid(SUN), 0.35));
        c.circle(left + 62.0, top + 39.0, 13.0, solid(SUN));
        let (x, y) = (left + 39.0, top + high * 0.66);
        let white = Color::rgb(255, 255, 255);
        c.circle(x - 8.0, y + 1.0, 8.0, white);
        c.circle(x + 4.0, y - 4.0, 10.0, white);
        c.circle(x + 14.0, y + 2.0, 7.0, white);
        c.rect(x - 16.0, y + 1.0, 37.0, 8.0, 4.0, white);
    } else {
        let (x, y) = (left + 61.0, top + 38.0);
        c.circle(x, y, 13.0, solid(MOON));
        c.circle(x + 7.0, y - 5.0, 11.0, solid(p.sky));
        for (x, y) in [(28.0, 36.0), (22.0, 56.0), (36.0, 72.0), (69.0, 75.0)] {
            if y < high - 10.0 {
                c.circle(left + x, top + y, 1.7, solid(CREAM));
            }
        }
    }
    // The cross bars and the sill.
    c.rect((left + right) / 2.0 - 2.0, top + 8.0, 4.0, high - 13.0, 0.0, solid(p.wood));
    c.rect(left + 8.0, top + high * 0.5, right - left - 16.0, 4.0, 0.0, solid(p.wood));
    c.rect(8.0, bottom, 112.0, 9.0, 4.5, solid(p.wood));
}

/// The shelf with a plant and the jar of notes.
fn shelf(c: &mut Canvas, p: &Colours, rail: f32) {
    let w = c.width;
    let y = |up: f32| rail - up;
    c.rect(w - 108.0, y(58.0), 98.0, 8.5, 3.0, solid(p.wood));
    c.rect(w - 95.0, y(50.0), 4.0, 14.0, 0.0, solid(p.wood));
    c.rect(w - 24.0, y(50.0), 4.0, 14.0, 0.0, solid(p.wood));
    for (tip, a, b) in [((99.0, 113.0), (104.0, 96.0), (86.0, 100.0)), ((74.0, 119.0), (88.0, 108.0), (72.0, 96.0))] {
        let at = |(x, up): (f32, f32)| (w - x, y(up));
        path(c, &[Seg::Move(at((86.0, 85.0))), Seg::Quad(at(a), at(tip)), Seg::Quad(at(b), at((86.0, 85.0))), Seg::Close], solid(LEAF));
    }
    c.line((w - 87.0, y(84.0)), (w - 86.0, y(96.0)), 2.5, solid(LEAF));
    polygon(c, &[(w - 98.0, y(84.0)), (w - 75.0, y(84.0)), (w - 78.0, y(58.0)), (w - 95.0, y(58.0))], solid(POT));
    c.rect(w - 99.0, y(87.0), 25.0, 4.0, 0.0, solid(POT_RIM));
    // The jar with its papers and heart.
    c.rect(w - 59.0, y(97.0), 39.0, 39.0, 8.0, Color::rgba(255, 255, 255, p.jar_glass));
    let paper = |c: &mut Canvas, x: f32, up: f32, wide: f32, high: f32, turn: f32, color: Color| {
        let t = Affine::ONE.turned(turn, (x + wide / 2.0, y(up) + high / 2.0));
        polygon(c, &[(x, y(up)), (x + wide, y(up)), (x + wide, y(up) + high), (x, y(up) + high)].map(|q| t.point(q)), color);
    };
    paper(c, w - 52.0, 87.0, 13.0, 9.0, -14.0, solid(PAPER));
    paper(c, w - 54.0, 74.0, 14.0, 10.0, 9.0, Color::rgb(255, 255, 255));
    path(c, &heart((w - 33.5, y(72.5)), 5.0), solid(PINK));
    let (l, t, r, b) = (w - 59.0, y(97.0), w - 20.0, y(58.0));
    for (from, to) in [((l, t + 8.0), (l, b - 6.0)), ((r, t + 8.0), (r, b - 6.0)), ((l + 6.0, b - 1.0), (r - 6.0, b - 1.0))] {
        c.line(from, to, 2.0, solid(JAR_RIM));
    }
    c.rect(w - 61.0, y(106.0), 43.0, 9.0, 3.0, solid(LID));
}

/// The rug, the bowl (with its carrot unless that one is flying).
fn floor_things(c: &mut Canvas, p: &Colours, carrot_in_bowl: bool) {
    let (w, h) = (c.width, c.height);
    let trim = h - FLOOR;
    let rx = 172.0f32.min(w * 0.44);
    let (x, y) = (w / 2.0, trim + 76.0);
    oval(c, x, y + 3.0, rx + 1.0, 37.0, Color::rgba(0, 0, 0, 0x14));
    oval(c, x, y, rx, 37.0, solid(p.rug));
    let dots = ((rx - 24.0) * 4.6 / 11.0) as usize;
    for i in 0..dots {
        let (s, co) = (i as f32 / dots as f32 * std::f32::consts::TAU).sin_cos();
        c.circle(x + co * (rx - 16.0), y + s * 27.0, 1.6, solid(p.rug_dots));
    }
    let (bx, _) = bowl_spot(w, h);
    c.line((bx - 8.0, trim + 19.0), (bx - 12.0, trim + 8.0), 2.5, solid(LEAF));
    c.line((bx + 2.0, trim + 22.0), (bx + 6.0, trim + 11.0), 2.5, solid(LEAF));
    if carrot_in_bowl {
        polygon(c, &[(bx - 16.0, trim + 33.0), (bx - 6.0, trim + 15.0), (bx + 4.0, trim + 33.0)], solid(CARROT));
        polygon(c, &[(bx - 4.0, trim + 33.0), (bx + 5.0, trim + 19.0), (bx + 13.0, trim + 33.0)], solid(CARROT));
    }
    oval(c, bx, trim + 63.0, 24.0, 4.0, Color::rgba(0, 0, 0, 0x22));
    polygon(c, &[(bx - 26.0, trim + 33.0), (bx + 26.0, trim + 33.0), (bx + 20.0, trim + 63.0), (bx - 20.0, trim + 63.0)], solid(BOWL));
    oval(c, bx, trim + 33.5, 26.0, 3.5, solid(BOWL_RIM));
}

/// Pink with two cream stripes, turned as it rolls.
fn ball(c: &mut Canvas, ball: Toy) {
    let (x, y) = ball.at;
    let r = BALL_RADIUS;
    c.circle(x, y, r, solid(BALL));
    let mut pen = Pen { c, t: Affine::ONE.turned(ball.turn, ball.at) };
    for side in [-1.0, 1.0] {
        let stripe = [Seg::Move((x + side * r * 0.86, y - r * 0.42)), Seg::Quad((x + side * r * 0.1, y), (x + side * r * 0.42, y + r * 0.86))];
        pen.round(&stripe, 2.5, solid(CREAM));
    }
    pen.oval(x - r * 0.35, y - r * 0.45, r * 0.22, r * 0.14, Color::rgba(255, 255, 255, 0x80));
}

/// A carrot from the bowl in the air.
fn carrot(c: &mut Canvas, toy: Toy) {
    let (x, y) = toy.at;
    let length = CARROT_LENGTH * toy.scale;
    let half = length / 2.0;
    let mut pen = Pen { c, t: Affine::ONE.turned(toy.turn, toy.at) };
    pen.fill(&[Seg::Move((x - length * 0.2, y - half * 0.55)), Seg::Line((x + length * 0.2, y - half * 0.55)), Seg::Line((x, y + half)), Seg::Close], solid(CARROT));
    for (side, up) in [(-0.12, 1.0), (0.12, 0.95)] {
        pen.round(&[Seg::Move((x, y - half * 0.55)), Seg::Line((x + length * side, y - half * up))], length * 0.09, solid(LEAF));
    }
}

/// The envelope the pet is hiding something in, leaning against it.
fn envelope(c: &mut Canvas, (x, y): Point, wide: f32) {
    let high = wide * 0.68;
    let (l, t, r, b) = (x - wide / 2.0, y - high / 2.0, x + wide / 2.0, y + high / 2.0);
    let mut pen = Pen { c, t: Affine::ONE.turned(17.0, (x, y)) };
    let body = [Seg::Move((l, t)), Seg::Line((r, t)), Seg::Line((r, b)), Seg::Line((l, b)), Seg::Close];
    pen.fill(&body, solid(CREAM));
    pen.line(&body, 2.0, solid(ENVELOPE_LINE));
    for from in [l + wide * 0.04, r - wide * 0.04] {
        pen.round(&[Seg::Move((from, t + high * 0.06)), Seg::Line((x, y + high * 0.06))], 2.0, solid(ENVELOPE_LINE));
    }
    pen.fill(&heart((x, y + high * 0.22), wide * 0.11), solid(ENVELOPE_HEART));
}

/// Draws the room over the whole canvas and gives where the pet stands and how high it is, for `art::hit`.
pub fn draw(c: &mut Canvas, room: &Room) -> (Point, f32) {
    let p = if room.day { &DAY } else { &NIGHT };
    let (w, h) = (c.width, c.height);
    let trim = h - FLOOR;
    let rail = (trim - 80.0).max((h - GROUND) * 0.45).min(trim - 24.0);
    walls(c, p, rail);
    // The window and shelf hang no higher than the room allows.
    let hung = rail.max(124.0);
    window(c, p, hung, room.day);
    shelf(c, p, hung);
    let flying = room.toys.carrot();
    floor_things(c, p, flying.is_none());
    let rolling = room.toys.ball();
    if rolling.is_none() {
        let spot = ball_spot(w, h);
        oval(c, spot.0, spot.1 + BALL_RADIUS, BALL_RADIUS * 0.8, 3.0, Color::rgba(0, 0, 0, 0x22));
        ball(c, Toy { at: spot, turn: 0.0, scale: 1.0 });
    }
    let (ground, high) = stand(w, h, room.scale);
    pet(c, room.species, room.pose, room.mochi, ground, high);
    if room.note {
        envelope(c, (ground.0 + high * 0.3, ground.1 - high * 0.16), high * 0.196);
    }
    if let Some(toy) = rolling {
        ball(c, toy);
    }
    if let Some(toy) = flying {
        carrot(c, toy);
    }
    (ground, high)
}

/// Draws a pet standing at `ground`: the bunny in 3D, the others from their pose.
pub fn pet(c: &mut Canvas, species: Species, pose: &Pose, mochi: &Player, ground: Point, high: f32) {
    if species != Species::Bunny {
        return art::draw(c, species, pose, ground, high);
    }
    // Finer than the logical pixels, as phones are, but not so fine that it gets slow.
    let fine = (high * 2.0).min(420.0);
    let d = mochi.draw(fine);
    let (k, side) = (high / fine, d.side as f32);
    c.image(&Image::from_rgba(d.side as u32, d.side as u32, d.rgba), ground.0 - d.feet.0 * k, ground.1 - d.feet.1 * k, side * k, side * k);
}

/// A resting pet for other pages, this high.
pub fn figure(species: Species, height: f32) -> View {
    canvas(move |c| {
        let feet = (c.width / 2.0, c.height * 0.96);
        pet(c, species, &Pose::default(), &Player::default(), feet, height * 0.96);
    })
    .width(height * 0.8)
    .height(height)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_pet_fits_small_and_big_rooms() {
        for (w, h) in [(360.0, 330.0), (360.0, 600.0), (640.0, 420.0), (300.0, 200.0)] {
            for scale in [0.8, 1.0] {
                let (ground, high) = stand(w, h, scale);
                assert_eq!(ground, (w / 2.0, h - 72.0));
                assert!(high >= 60.0 && high * 0.86 <= ground.1 && high <= 286.0, "{w}x{h}: {high}");
                let (bowl, ball) = (bowl_spot(w, h), ball_spot(w, h));
                assert!(bowl.0 > 0.0 && ball.0 < w && ball.1 < h && bowl.1 < h);
            }
        }
    }
}
