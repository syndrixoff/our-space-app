//! Reads fingers: tap, stroke, tickle, hold for a hug. Fed with places and times, so it needs no screen.

use crate::pet::motion::Part;
use crate::pet::Point;

#[cfg_attr(not(test), allow(dead_code))] // waits for a finger-up event in Min
/// Held this long without moving: a hug.
pub const HUG_MS: i64 = 450;
/// Two taps this close together are a double tap.
pub const DOUBLE_TAP_MS: i64 = 320;
/// A finger may wander this far and still be a tap.
const SLOP: f32 = 8.0;
/// Three changes of direction within this time tickle.
const TICKLE_MS: i64 = 700;

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Gesture {
    /// A finger came down here: react at once.
    Landed(Part),
    /// 0 to 1 on the way to a hug; 0 when that is over.
    Holding(f32),
    Hugged,
    Stroked { dx: f32, dy: f32, ms: i64 },
    StrokeEnded,
    /// Quick back and forth on the belly; again while it goes on.
    Tickled,
    Tapped(Part),
    /// Two taps within 320 ms.
    DoubleTapped,
}

#[derive(Clone, Copy)]
struct Press {
    part: Part,
    at: Point,
    since: i64,
    last_move: i64,
    travelled: f32,
    stroking: bool,
    hugged: bool,
    sign: f32,
    flips: u32,
    flips_since: i64,
}

#[derive(Default)]
pub struct Touch {
    press: Option<Press>,
    last_tap: Option<i64>,
}

/// Times are `Clock::uptime`. Each call gives what it meant, in order.
impl Touch {
    /// `on`: the part under the finger; `None` beside the pet.
    pub fn down(&mut self, at: Point, on: Option<Part>, now: i64) -> Vec<Gesture> {
        self.press = on.map(|part| Press { part, at, since: now, last_move: now, travelled: 0.0, stroking: false, hugged: false, sign: 0.0, flips: 0, flips_since: now });
        on.map(|part| vec![Gesture::Landed(part)]).unwrap_or_default()
    }

    pub fn moved(&mut self, at: Point, _on: Option<Part>, now: i64) -> Vec<Gesture> {
        let Some(p) = &mut self.press else { return vec![] };
        let (dx, dy) = (at.0 - p.at.0, at.1 - p.at.1);
        p.at = at;
        p.travelled += dx.abs() + dy.abs();
        let mut out = vec![];
        if !p.stroking {
            if p.travelled <= SLOP {
                return out;
            }
            p.stroking = true;
            out.push(Gesture::Holding(0.0));
        }
        out.push(Gesture::Stroked { dx, dy, ms: (now - p.last_move).max(1) });
        p.last_move = now;
        if p.part == Part::Belly && dx.abs() > 1.5 {
            let sign = dx.signum();
            if p.sign != 0.0 && sign != p.sign {
                if now - p.flips_since > TICKLE_MS {
                    (p.flips, p.flips_since) = (0, now);
                }
                p.flips += 1;
                if p.flips >= 3 {
                    (p.flips, p.flips_since) = (0, now);
                    out.push(Gesture::Tickled);
                }
            }
            p.sign = sign;
        }
        out
    }

    pub fn up(&mut self, now: i64) -> Vec<Gesture> {
        let Some(p) = self.press.take() else { return vec![] };
        let mut out = vec![Gesture::Holding(0.0)];
        if p.stroking {
            out.push(Gesture::StrokeEnded);
        } else if !p.hugged {
            match self.last_tap {
                Some(t) if now - t < DOUBLE_TAP_MS => {
                    self.last_tap = None;
                    out.push(Gesture::DoubleTapped);
                }
                _ => {
                    self.last_tap = Some(now);
                    out.push(Gesture::Tapped(p.part));
                }
            }
        }
        out
    }

    #[cfg_attr(not(test), allow(dead_code))] // waits for a finger-up event in Min
    /// Time goes by with the finger still down.
    pub fn tick(&mut self, now: i64) -> Vec<Gesture> {
        let Some(p) = &mut self.press else { return vec![] };
        if p.stroking || p.hugged {
            return vec![];
        }
        let held = now - p.since;
        if held < HUG_MS {
            return vec![Gesture::Holding(held as f32 / HUG_MS as f32)];
        }
        p.hugged = true;
        vec![Gesture::Holding(0.0), Gesture::Hugged]
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use Gesture as G;

    #[test]
    fn a_tap_and_a_double_tap() {
        let mut t = Touch::default();
        assert_eq!(t.down((0.0, 0.0), Some(Part::Head), 0), [G::Landed(Part::Head)]);
        assert_eq!(t.up(100), [G::Holding(0.0), G::Tapped(Part::Head)]);
        t.down((0.0, 0.0), Some(Part::Head), 200);
        assert_eq!(t.up(300), [G::Holding(0.0), G::DoubleTapped]);
        // A third one starts again, and a slow second one is just a tap.
        t.down((0.0, 0.0), Some(Part::Feet), 350);
        assert_eq!(t.up(400)[1], G::Tapped(Part::Feet));
        t.down((0.0, 0.0), Some(Part::Feet), 800);
        assert_eq!(t.up(900)[1], G::Tapped(Part::Feet));
    }

    #[test]
    fn holding_still_builds_to_one_hug() {
        let mut t = Touch::default();
        t.down((5.0, 5.0), Some(Part::Belly), 1000);
        assert_eq!(t.tick(1225), [G::Holding(0.5)]);
        assert_eq!(t.moved((7.0, 5.0), None, 1300), []);
        assert_eq!(t.tick(1449), [G::Holding(449.0 / 450.0)]);
        assert_eq!(t.tick(1450), [G::Holding(0.0), G::Hugged]);
        assert_eq!(t.tick(1600), []);
        assert_eq!(t.up(1700), [G::Holding(0.0)]);
    }

    #[test]
    fn a_move_past_the_slop_is_a_stroke() {
        let mut t = Touch::default();
        t.down((0.0, 0.0), Some(Part::Head), 0);
        assert_eq!(t.moved((20.0, 0.0), None, 50), [G::Holding(0.0), G::Stroked { dx: 20.0, dy: 0.0, ms: 50 }]);
        assert_eq!(t.moved((20.0, 9.0), None, 66), [G::Stroked { dx: 0.0, dy: 9.0, ms: 16 }]);
        assert_eq!(t.tick(900), [], "no hug while stroking");
        assert_eq!(t.up(1000), [G::Holding(0.0), G::StrokeEnded]);
    }

    fn rub(part: Part, gap: i64) -> usize {
        let mut t = Touch::default();
        t.down((0.0, 0.0), Some(part), 0);
        (1..9).map(|i| t.moved((if i % 2 == 0 { 0.0 } else { 20.0 }, 0.0), None, i * gap).iter().filter(|g| **g == G::Tickled).count()).sum()
    }

    #[test]
    fn three_turns_on_the_belly_tickle() {
        assert_eq!(rub(Part::Belly, 100), 2);
        assert_eq!(rub(Part::Head, 100), 0, "only the belly");
        assert_eq!(rub(Part::Belly, 400), 0, "too slow");
    }

    #[test]
    fn beside_the_pet_means_nothing() {
        let mut t = Touch::default();
        assert_eq!(t.down((0.0, 0.0), None, 0), []);
        assert_eq!(t.moved((50.0, 0.0), Some(Part::Head), 10), []);
        assert_eq!(t.tick(900), []);
        assert_eq!(t.up(900), []);
    }
}
