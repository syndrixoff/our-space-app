//! Notices from the motion sensor that the phone was held and then laid down. No sensor here, only the rule.
//
// Waits for a motion sensor in Min.
#![cfg_attr(not(test), allow(dead_code))]

use std::collections::VecDeque;

/// Within about 10 degrees of level.
const FLAT: f32 = 0.985;
/// Tilted this long counts as held.
const HELD: i64 = 1_000;
const WAIT: i64 = 5_000;
const WAIT_TYPING: i64 = 20_000;
/// Largest spread in m/s². On a table 0.01 to 0.03, in a hand 0.06 to 3.7; a noisier sensor never locks.
const STILL: f64 = 0.04;
const MIN_SAMPLES: usize = 20;

/// Feed it readings; it says once when the phone was put down. In doubt: no.
#[derive(Default)]
pub struct PutDown {
    window: VecDeque<(i64, [f32; 3])>,
    tilted_since: Option<i64>,
    held: bool,
    touched_at: Option<i64>,
}

impl PutDown {
    /// Starts anew: it must be held again before it can fire.
    pub fn reset(&mut self) {
        self.window.clear();
        self.tilted_since = None;
        self.held = false;
    }
    /// The screen was touched at this `Clock::uptime`.
    pub fn touched(&mut self, at: i64) {
        self.touched_at = Some(at);
    }
    /// One reading in m/s² at this uptime. `typing`: the keyboard is open or a dialog has the focus,
    /// so wait 20 seconds of stillness and not 5. True: lock.
    pub fn moved(&mut self, x: f32, y: f32, z: f32, at: i64, typing: bool) -> bool {
        if ![x, y, z].iter().all(|v| v.is_finite()) {
            self.window.clear();
            return false;
        }
        let g = (x * x + y * y + z * z).sqrt();
        if !(g > 1.0 && z.abs() / g >= FLAT) {
            self.window.clear();
            let since = *self.tilted_since.get_or_insert(at);
            self.held |= at - since >= HELD;
            return false;
        }
        self.tilted_since = None;
        let wait = if typing { WAIT_TYPING } else { WAIT };
        self.window.push_back((at, [x, y, z]));
        while self.window.front().is_some_and(|s| at - s.0 > wait) {
            self.window.pop_front();
        }
        let untouched = self.touched_at.is_none_or(|t| at - t >= wait);
        let long_enough = self.window.front().is_some_and(|s| at - s.0 >= wait * 9 / 10);
        if !self.held || !untouched || !long_enough || self.window.len() < MIN_SAMPLES || self.shake() > STILL {
            return false;
        }
        self.reset();
        true
    }
    /// The largest standard deviation of the three axes over the window.
    fn shake(&self) -> f64 {
        let n = self.window.len() as f64;
        (0..3)
            .map(|axis| {
                let values = self.window.iter().map(|s| f64::from(s.1[axis]));
                let (sum, squares) = values.fold((0.0, 0.0), |(a, b), v| (a + v, b + v * v));
                (squares / n - (sum / n) * (sum / n)).max(0.0).sqrt()
            })
            .fold(0.0, f64::max)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A phone that gives readings every 60 ms, with noise that is the same on every run.
    struct Phone {
        down: PutDown,
        t: i64,
        seed: u64,
    }

    impl Phone {
        fn new() -> Self {
            Phone { down: PutDown::default(), t: 0, seed: 7 }
        }
        fn uniform(&mut self) -> f64 {
            self.seed = self.seed.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(1_442_695_040_888_963_407);
            ((self.seed >> 11) as f64 + 1.0) / ((1u64 << 53) as f64 + 1.0)
        }
        /// Noise with a normal spread of `shake`.
        fn noise(&mut self, shake: f32) -> f32 {
            let (a, b) = (self.uniform(), self.uniform());
            ((-2.0 * a.ln()).sqrt() * (std::f64::consts::TAU * b).cos()) as f32 * shake
        }
        /// Feeds `ms` of readings; after how long it locked, if it did.
        fn feed(&mut self, ms: i64, y: f32, z: f32, shake: f32, typing: bool) -> Option<i64> {
            let start = self.t;
            while self.t < start + ms {
                self.t += 60;
                let (a, b, c) = (self.noise(shake), y + self.noise(shake), z + self.noise(shake));
                if self.down.moved(a, b, c, self.t, typing) {
                    return Some(self.t - start);
                }
            }
            None
        }
        fn hold(&mut self) {
            assert_eq!(self.feed(3_000, 6.0, 7.7, 0.2, false), None);
        }
        fn table(&mut self, ms: i64) -> Option<i64> {
            self.feed(ms, 0.0, 9.8, 0.02, false)
        }
    }

    #[test]
    fn put_down_on_a_table_it_locks_after_about_five_seconds_and_only_once() {
        let mut p = Phone::new();
        p.hold();
        let at = p.table(20_000).expect("locks");
        assert!((4_500..6_500).contains(&at), "{at}");
        assert_eq!(p.table(60_000), None);
    }

    #[test]
    fn in_a_hand_tilted_or_never_held_it_stays() {
        let mut p = Phone::new();
        p.hold();
        assert_eq!(p.feed(120_000, 0.0, 9.8, 0.12, false), None, "flat in a hand");
        assert_eq!(Phone::new().table(120_000), None, "used on a table from the start");
        assert_eq!(Phone::new().feed(120_000, 4.0, 8.9, 0.01, false), None, "resting tilted");
        let mut p = Phone::new();
        p.hold();
        p.down.reset();
        assert_eq!(p.table(60_000), None, "after a reset it must be held again");
    }

    #[test]
    fn a_touch_or_a_nudge_starts_the_wait_again() {
        let mut p = Phone::new();
        p.hold();
        assert_eq!(p.table(4_000), None);
        p.down.touched(p.t);
        assert_eq!(p.table(4_000), None);
        assert_eq!(p.feed(300, 0.0, 9.8, 1.0, false), None);
        assert_eq!(p.table(4_000), None);
        assert!(p.table(5_000).is_some());
    }

    #[test]
    fn with_the_keyboard_open_it_waits_longer() {
        let mut p = Phone::new();
        p.hold();
        assert_eq!(p.feed(15_000, 0.0, 9.8, 0.02, true), None);
        assert!(p.feed(10_000, 0.0, 9.8, 0.02, true).is_some());
    }

    #[test]
    fn broken_readings_do_not_lock() {
        let mut p = Phone::new();
        p.hold();
        for i in 0..1000 {
            assert!(!p.down.moved(f32::NAN, 0.0, f32::INFINITY, p.t + i * 60, false));
            assert!(!p.down.moved(0.0, 0.0, 0.0, p.t + i * 60, false), "falling");
        }
    }
}
