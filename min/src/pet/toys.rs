//! A carrot that flies to the pet and a ball that rolls and bounces. Distances in logical pixels.

use crate::pet::Point;

const GRAVITY: f32 = 2600.0;
/// Seconds the carrot is in the air.
pub const FLIGHT: f32 = 0.62;
const RESTITUTION: f32 = 0.6;
const ROLLING: f32 = 1.6;
const HOMING_AFTER: f32 = 1.1;
const HOME_STIFFNESS: f32 = 24.0;
const HOME_DAMPING: f32 = 8.0;
const GIVE_UP: f32 = 6.0;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Toy {
    pub at: Point,
    /// Degrees.
    pub turn: f32,
    pub scale: f32,
}

#[derive(Clone, Copy)]
struct Carrot {
    from: Point,
    speed: Point,
    age: f32,
}

#[derive(Clone, Copy)]
struct Ball {
    at: Point,
    speed: Point,
    home: Point,
    radius: f32,
    width: f32,
    turn: f32,
    age: f32,
}

#[derive(Default)]
pub struct Toys {
    carrot: Option<Carrot>,
    ball: Option<Ball>,
}

/// What happened during a step.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Landed {
    Carrot,
    BallHome,
}

impl Toys {
    /// Lands at `to` after [`FLIGHT`] seconds.
    pub fn throw_carrot(&mut self, from: Point, to: Point) {
        let speed = ((to.0 - from.0) / FLIGHT, (to.1 - from.1) / FLIGHT - 0.5 * GRAVITY * FLIGHT);
        self.carrot = Some(Carrot { from, speed, age: 0.0 });
    }

    /// Up from where it rests (`home`, on the floor) towards `toward`, `height` high, in a room `width` wide.
    pub fn throw_ball(&mut self, home: Point, toward: Point, radius: f32, width: f32, height: f32) {
        let at = self.ball.map_or(home, |b| b.at);
        let turn = self.ball.map_or(0.0, |b| b.turn);
        let speed = ((toward.0 - at.0) / FLIGHT, -(2.0 * GRAVITY * height).sqrt());
        self.ball = Some(Ball { at, speed, home, radius, width, turn, age: 0.0 });
    }

    /// Moves everything in the air on. A carrot that arrives is told before a ball that comes home.
    pub fn step(&mut self, seconds: f32) -> Option<Landed> {
        let mut landed = None;
        if let Some(b) = &mut self.ball {
            if b.step(seconds) {
                self.ball = None;
                landed = Some(Landed::BallHome);
            }
        }
        if let Some(c) = &mut self.carrot {
            c.age += seconds;
            if c.age >= FLIGHT {
                self.carrot = None;
                landed = Some(Landed::Carrot);
            }
        }
        landed
    }

    pub fn carrot(&self) -> Option<Toy> {
        self.carrot.map(|c| {
            let t = c.age.min(FLIGHT);
            let p = t / FLIGHT;
            let grow = if p < 0.5 { p * 2.0 } else { 2.0 - p * 2.0 };
            Toy {
                at: (c.from.0 + c.speed.0 * t, c.from.1 + c.speed.1 * t + 0.5 * GRAVITY * t * t),
                turn: 260.0 * p,
                scale: 1.0 + 0.15 * grow - 0.55 * p * p,
            }
        })
    }

    pub fn ball(&self) -> Option<Toy> {
        self.ball.map(|b| Toy { at: b.at, turn: b.turn, scale: 1.0 })
    }
}

impl Ball {
    /// True when it is home again.
    fn step(&mut self, dt: f32) -> bool {
        self.age += dt;
        let (mut vx, mut vy) = (self.speed.0, self.speed.1 + GRAVITY * dt);
        // After its flight a spring along the floor brings it home.
        if self.age > HOMING_AFTER {
            vx += (-HOME_STIFFNESS * (self.at.0 - self.home.0) - HOME_DAMPING * vx) * dt;
        }
        let (mut x, mut y) = (self.at.0 + vx * dt, self.at.1 + vy * dt);
        let floor = self.home.1;
        if y >= floor {
            y = floor;
            if vy.abs() > GRAVITY * 0.06 {
                vy = -vy * RESTITUTION;
                vx *= 0.9;
            } else {
                vy = 0.0;
            }
        }
        if y >= floor - 0.5 && vy == 0.0 {
            vx *= (-ROLLING * dt).exp();
        }
        let r = self.radius;
        if x < r && vx < 0.0 {
            x = r;
            vx = -vx * 0.7;
        } else if x > self.width - r && vx > 0.0 {
            x = self.width - r;
            vx = -vx * 0.7;
        }
        self.turn += (vx * dt / r).to_degrees();
        self.at = (x, y);
        self.speed = (vx, vy);
        let settled = self.age > HOMING_AFTER && (x - self.home.0).abs() < 1.5 && vx.abs() < 12.0 && y >= floor && vy == 0.0;
        settled || self.age > GIVE_UP
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const STEP: f32 = 1.0 / 120.0;

    #[test]
    fn a_thrown_carrot_lands_where_aimed_on_time() {
        let mut toys = Toys::default();
        let (from, to) = ((50.0, 550.0), (200.0, 400.0));
        toys.throw_carrot(from, to);
        let (mut t, mut highest, mut last, mut arrived) = (0.0, from.1, from, 0);
        while let Some(c) = toys.carrot() {
            (highest, last) = (f32::min(highest, c.at.1), c.at);
            arrived += (toys.step(STEP) == Some(Landed::Carrot)) as u32;
            t += STEP;
            assert!(t < 2.0);
        }
        assert!((t - FLIGHT).abs() < 0.02, "{t}");
        assert_eq!(arrived, 1);
        assert!((last.0 - to.0).abs() < 6.0 && (last.1 - to.1).abs() < 12.0, "{last:?}");
        assert!(highest < to.1 - 20.0, "{highest}");
    }

    #[test]
    fn the_ball_bounces_rolls_and_comes_home() {
        let mut toys = Toys::default();
        let home = (320.0, 560.0);
        toys.throw_ball(home, (180.0, 470.0), 16.0, 360.0, 150.0);
        let (mut t, mut bounces, mut up, mut high, mut came) = (0.0, 0, false, false, false);
        while let Some(b) = toys.ball() {
            up |= b.at.1 < home.1 - 8.0;
            if up && b.at.1 >= home.1 - 0.5 {
                bounces += 1;
                up = false;
            }
            high |= b.at.1 < home.1 - 100.0;
            came |= toys.step(STEP) == Some(Landed::BallHome);
            t += STEP;
            assert!(t < 8.0);
        }
        assert!(high && came && bounces >= 2 && t < 6.0, "{high} {came} {bounces} {t}");
    }

    #[test]
    fn the_ball_stays_inside_the_room() {
        let mut toys = Toys::default();
        let home = (40.0, 560.0);
        toys.throw_ball(home, (-1200.0, 470.0), 16.0, 360.0, 110.0);
        let mut t = 0.0;
        while let Some(b) = toys.ball() {
            assert!(b.at.0 >= 16.0 - 1e-3 && b.at.0 <= 344.0 + 1e-3, "{b:?}");
            assert!(b.at.1 <= home.1 + 1e-3);
            toys.step(STEP);
            t += STEP;
            assert!(t < 8.0);
        }
    }
}
