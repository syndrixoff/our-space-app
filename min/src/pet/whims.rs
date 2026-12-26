//! What the pet does of its own will, and when it speaks. Also: calm for 30 minutes after an SOS.

use std::sync::atomic::{AtomicI64, Ordering::SeqCst};

use crate::api::{Clock, Mood};
use crate::pet::acts::{Idle, Rare};
use crate::pet::prompt::time_of_day;
use crate::pet::voice::Anim;
use crate::pet::Dice;

/// Why it might say something.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Prompted {
    Touch,
    /// The contact did something.
    Contact,
    First,
    Milestone,
}

const RARE: [Rare; 6] = [Rare::Sneeze, Rare::Backflip, Rare::Zoomies, Rare::Peekaboo, Rare::Hiccups, Rare::Bow];
const IDLE: [Idle; 8] = [Idle::Daydream, Idle::Groom, Idle::HopAbout, Idle::Nap, Idle::Hum, Idle::Curious, Idle::Stretch, Idle::SnackHunt];

pub struct Whims {
    dice: Dice,
    last: Option<Rare>,
}

impl Whims {
    pub fn new(dice: Dice) -> Self {
        Whims { dice, last: None }
    }
    /// One time in 30, and never the same twice running.
    pub fn rare(&mut self) -> Option<Rare> {
        if self.dice.below(30) != 0 {
            return None;
        }
        let others: Vec<Rare> = RARE.into_iter().filter(|r| Some(*r) != self.last).collect();
        self.last = self.dice.pick(&others).copied();
        self.last
    }
    /// One touch in three; everything else always.
    pub fn speaks(&mut self, why: Prompted) -> bool {
        why != Prompted::Touch || self.dice.below(3) == 0
    }
    /// An activity that suits the hour, the energy and the mood.
    pub fn idle(&mut self, hour: u32, energy: u32, mood: Mood) -> Idle {
        let time = time_of_day(hour);
        let late = time == "late_night" || time == "night";
        let tired = energy < 30 || mood == Mood::Sleepy;
        let lively = energy >= 65 && matches!(mood, Mood::Playful | Mood::Excited | Mood::Happy);
        let weight = |i: Idle| -> f32 {
            match i {
                Idle::Nap if tired || time == "late_night" => 6.0,
                Idle::Nap if late => 2.0,
                Idle::Nap => 0.2,
                Idle::Stretch if time == "morning" => 3.0,
                Idle::Stretch if tired => 1.5,
                Idle::Stretch => 0.6,
                Idle::Groom if time == "morning" || time == "evening" => 2.0,
                Idle::Groom => 1.0,
                Idle::HopAbout if lively && !late => 3.0,
                Idle::HopAbout if tired => 0.1,
                Idle::HopAbout => 0.6,
                Idle::Hum if matches!(mood, Mood::Happy | Mood::Loving) => 2.5,
                Idle::Hum if time == "evening" => 1.5,
                Idle::Hum => 0.8,
                Idle::Curious => 1.5,
                Idle::Daydream if matches!(mood, Mood::Calm | Mood::Sad | Mood::Loving) => 2.5,
                Idle::Daydream => 1.0,
                Idle::SnackHunt if mood == Mood::Hungry => 8.0,
                Idle::SnackHunt => 0.15,
            }
        };
        let mut pick = self.dice.unit() * IDLE.into_iter().map(weight).sum::<f32>();
        for i in IDLE {
            pick -= weight(i);
            if pick <= 0.0 {
                return i;
            }
        }
        Idle::Curious
    }
    /// How long to stay at it: 2 to 4 minutes.
    pub fn idle_ms(&mut self) -> i64 {
        120_000 + self.dice.below(120_001) as i64
    }
}

/// How long the pet stays calm after an SOS.
pub const CALM_MS: i64 = 30 * 60_000;

/// Until when (by uptime, which nobody can set back) the pet is calm.
struct Calm(AtomicI64);

impl Calm {
    const fn new() -> Self {
        Calm(AtomicI64::new(0))
    }
    fn raise(&self, clock: &dyn Clock) {
        self.0.store(clock.uptime() + CALM_MS, SeqCst);
    }
    fn active(&self, clock: &dyn Clock) -> bool {
        let left = self.0.load(SeqCst) - clock.uptime();
        left > 0 && left <= CALM_MS
    }
}

static CALM: Calm = Calm::new();

/// An SOS was sent or came in: call this. In memory only.
pub fn sos_happened(clock: &dyn Clock) {
    CALM.raise(clock)
}

/// While true: no games, no rare moments, no word effects, no model.
pub fn calm(clock: &dyn Clock) -> bool {
    CALM.active(clock)
}

/// The only moves while calm: nothing playful.
pub fn calm_allows(anim: Anim) -> bool {
    matches!(anim, Anim::LookAround | Anim::Nuzzle)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::ManualClock;

    #[test]
    fn a_rare_moment_is_about_one_in_thirty_and_never_twice_running() {
        let mut w = Whims::new(Dice::new(1));
        let seen: Vec<Rare> = (0..30_000).filter_map(|_| w.rare()).collect();
        assert!((850..1150).contains(&seen.len()), "{}", seen.len());
        assert!(seen.windows(2).all(|p| p[0] != p[1]));
        assert!(RARE.iter().all(|r| seen.contains(r)));
    }

    #[test]
    fn it_talks_on_one_touch_in_three_and_always_for_the_rest() {
        let mut w = Whims::new(Dice::new(3));
        let n = (0..9000).filter(|_| w.speaks(Prompted::Touch)).count();
        assert!((2700..3300).contains(&n), "{n}");
        for why in [Prompted::Contact, Prompted::First, Prompted::Milestone] {
            assert!((0..1000).all(|_| w.speaks(why)), "{why:?}");
        }
    }

    fn most(hour: u32, energy: u32, mood: Mood) -> Idle {
        let mut w = Whims::new(Dice::new(5));
        let got: Vec<Idle> = (0..4000).map(|_| w.idle(hour, energy, mood)).collect();
        IDLE.into_iter().max_by_key(|i| got.iter().filter(|g| *g == i).count()).unwrap()
    }

    #[test]
    fn activities_suit_the_hour_energy_and_mood() {
        assert_eq!(most(1, 20, Mood::Sleepy), Idle::Nap);
        assert_eq!(most(15, 60, Mood::Hungry), Idle::SnackHunt);
        assert_eq!(most(14, 90, Mood::Playful), Idle::HopAbout);
        assert_eq!(most(8, 50, Mood::Calm), Idle::Stretch);
    }

    #[test]
    fn all_eight_can_happen_and_last_two_to_four_minutes() {
        let mut w = Whims::new(Dice::new(6));
        let mut seen = std::collections::HashSet::new();
        for hour in 0..24 {
            for &mood in Mood::ALL {
                for energy in [10, 50, 90] {
                    seen.extend((0..20).map(|_| w.idle(hour, energy, mood)));
                }
            }
        }
        assert_eq!(seen.len(), 8);
        assert!((0..1000).all(|_| (120_000..=240_000).contains(&w.idle_ms())));
    }

    #[test]
    fn an_sos_keeps_it_calm_for_half_an_hour() {
        let (calm, clock) = (Calm::new(), ManualClock::new(1000));
        assert!(!calm.active(&clock));
        calm.raise(&clock);
        clock.set(0);
        clock.pass(29 * 60_000);
        assert!(calm.active(&clock), "setting the clock changes nothing");
        clock.pass(2 * 60_000);
        assert!(!calm.active(&clock));
        calm.raise(&clock);
        clock.restart();
        assert!(!calm.active(&clock));
        assert!(Anim::ALL.into_iter().filter(|a| calm_allows(*a)).eq([Anim::Nuzzle, Anim::LookAround]));
    }
}
