//! The pet outside of its house: it stands at the top right of a conversation, and on the other pages
//! it walks between the lower corners and the top right one. A tap brings one to its house.

use std::cell::RefCell;
use std::rc::Rc;

use min_ui::prelude::*;

use crate::api::{Millis, Species};
use crate::pet::mochi::{Clip, Player};
use crate::pet::motion::Pose;
use crate::pet::state::{self, local_time};
use crate::pet::{Dice, Point};
use crate::ui::media::Ticker;
use crate::ui::{pet_room, Page, Sol};

/// Height of a grown pet.
const HIGH: f32 = 84.0;
/// It stays at one place for this long, and up to as long again.
const STAYS_MS: i64 = 18_000;
/// Pixels a second.
const PACE: f32 = 150.0;
/// From the lower edge of the window to just above the round button on Chats.
const ABOVE_NEW: f32 = 150.0;
const RESTING_MS: u64 = 80;
const WALKING_MS: u64 = 33;

#[derive(Debug, Clone, Copy, PartialEq)]
enum Spot {
    LowLeft,
    LowRight,
    TopRight,
}

impl Spot {
    /// Where its feet are, in a window of this size.
    fn feet(self, (w, h): (f32, f32), page: Page) -> Point {
        let side = HIGH * 0.42;
        match self {
            Spot::LowLeft => (side, h - 84.0),
            // On top of the round button that starts something new, not over it.
            Spot::LowRight if page == Page::Chats => (w - 50.0, h - ABOVE_NEW),
            Spot::LowRight => (w - side, h - 84.0),
            // Below the name and the buttons.
            Spot::TopRight => (w - side, if page == Page::Chat { 94.0 } else { 66.0 } + HIGH),
        }
    }
    /// The corners are taken in turn, never the longest way across.
    fn next(self, dice: &mut Dice) -> Spot {
        match self {
            Spot::LowRight => [Spot::LowLeft, Spot::TopRight][dice.below(2)],
            _ => Spot::LowRight,
        }
    }
}

struct Pet {
    species: Species,
    scale: f32,
    rest: Clip,
}

struct Live {
    player: Player,
    dice: Dice,
    spot: Spot,
    at: Option<Point>,
    /// The window's, as the last drawing found it.
    size: Option<(f32, f32)>,
    leaves: i64,
    last: Option<i64>,
    /// The store's version and the time of the last look at the pet.
    looked: Option<(u64, i64)>,
    pet: Option<Pet>,
    newest: Option<Millis>,
}

pub struct Buddy {
    live: Rc<RefCell<Live>>,
    ticker: Ticker,
}

impl Buddy {
    pub fn new() -> Self {
        let live = Live { player: Player::default(), dice: Dice::fresh(), spot: Spot::LowRight, at: None, size: None, leaves: 0, last: None, looked: None, pet: None, newest: None };
        Buddy { live: Rc::new(RefCell::new(live)), ticker: Ticker::new() }
    }

    /// To be laid over the page. `None` where there is no pet, or no place for it.
    pub fn over(&self, sol: &Sol, page: Page) -> Option<View> {
        // It has a house of its own; lists that fill the page, maps, codes and vanishing messages are not to be covered.
        let chat = page == Page::Chat;
        if !(chat || matches!(page, Page::Chats | Page::Me)) {
            return None;
        }
        let now = sol.parts.clock.uptime();
        let still = sol.parts.device.calm();
        let mut guard = self.live.borrow_mut();
        let l = &mut *guard;
        self.look(l, sol, now);
        let pet = l.pet.as_ref()?;
        let (species, high, rest) = (pet.species, HIGH * pet.scale, pet.rest);

        let passed = l.last.map_or(0, |t| (now - t).clamp(0, 200)) as f32 / 1000.0;
        // Away for a moment: it is where it should be, without a walk through the page.
        if l.last.is_none_or(|t| now - t > 1_500) {
            l.at = None;
        }
        l.last = Some(now);
        if chat {
            l.spot = Spot::TopRight;
        } else if now >= l.leaves {
            if l.leaves != 0 && !still {
                l.spot = l.spot.next(&mut l.dice);
            }
            l.leaves = now + STAYS_MS + l.dice.below(STAYS_MS as usize) as i64;
        }
        let known = l.size.is_some();
        let goal = l.spot.feet(l.size.unwrap_or((360.0, 640.0)), page);
        let at = l.at.unwrap_or(goal);
        let way = (goal.0 - at.0, goal.1 - at.1);
        let far = way.0.hypot(way.1);
        let step = (PACE * passed).max(if still { far } else { 0.0 });
        let (at, walks) = if far <= step.max(0.5) { (goal, false) } else { ((at.0 + way.0 / far * step, at.1 + way.1 / far * step), true) };
        l.at = known.then_some(at);
        // Over the floor it crawls, up and down it jumps.
        let own = if !walks { rest } else if way.0.abs() > way.1.abs() { Clip::of("crawl").unwrap_or(rest) } else { Clip::of("Jump").unwrap_or(rest) };
        l.player.advance(passed, own, still);
        self.ticker.after(if walks { WALKING_MS } else { RESTING_MS });

        let live = self.live.clone();
        let draw = canvas(move |c| {
            let mut l = live.borrow_mut();
            l.size = Some((c.width, c.height));
            if !known {
                return;
            }
            pet_room::pet(c, species, &Pose::default(), &l.player, at, high);
        });
        let go = sol.clone();
        let (left, top) = ((at.0 - high * 0.4).max(0.0), (at.1 - high).max(0.0));
        let tap = col(()).width(high * 0.8).height(high).alt("Your pet. Opens its house.").on_click(move || go.go(Page::Pet)).key("buddy");
        // Room above and beside puts the part that can be tapped where the pet is.
        let place = col((col(()).height(top), row((col(()).width(left), tap)))).align(Align::Start);
        Some(stack((draw, place)))
    }

    /// Reads the pet again when something changed, and now and then for its needs.
    fn look(&self, l: &mut Live, sol: &Sol, now: i64) {
        let Ok(store) = sol.store() else {
            l.pet = None;
            return;
        };
        let version = store.version();
        if l.looked.is_some_and(|(v, at)| v == version && now - at < 30_000) {
            return;
        }
        l.looked = Some((version, now));
        if let Ok(chat) = sol.chat() {
            crate::pet::alone::join_soon(chat);
        }
        let date = sol.parts.clock.now();
        let hour = {
            use chrono::Timelike;
            local_time(date).hour()
        };
        l.pet = store.pet_events().ok().and_then(|e| state::state(&e, date, &local_time)).map(|p| Pet { species: p.species, scale: p.stage().scale(), rest: Clip::at_rest(None, p.mood(hour)) });
        // A message that came just now is noticed.
        let newest = store.latest(1).ok().and_then(|m| m.last().map(|m| (m.sent_at, m.from_me)));
        if let Some((at, from_me)) = newest {
            if l.newest.is_some_and(|old| at > old) {
                l.player.ask(Clip::of(if from_me { "yes" } else { "surprised" }).unwrap_or(Clip::at_rest(None, crate::api::Mood::Happy)), 1.0);
            }
            l.newest = Some(at);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn it_stays_inside_the_window_and_goes_by_the_lower_right() {
        for size in [(360.0, 640.0), (412.0, 915.0), (1200.0, 700.0)] {
            for (spot, page) in [(Spot::LowLeft, Page::Me), (Spot::LowRight, Page::Me), (Spot::LowRight, Page::Chats), (Spot::TopRight, Page::Me), (Spot::TopRight, Page::Chat)] {
                let (x, y) = spot.feet(size, page);
                assert!(x - HIGH * 0.42 >= 0.0 && x + HIGH * 0.42 <= size.0 && y - HIGH > 0.0 && y < size.1, "{spot:?} {size:?}");
            }
        }
        // The round button on Chats reaches 142 px up.
        let (x, y) = Spot::LowRight.feet((390.0, 800.0), Page::Chats);
        assert!(y <= 800.0 - 142.0 && x == 390.0 - 50.0);
        let mut dice = Dice::new(3);
        assert!((0..20).all(|_| Spot::LowLeft.next(&mut dice) == Spot::LowRight && Spot::TopRight.next(&mut dice) == Spot::LowRight));
        let seen: Vec<Spot> = (0..40).map(|_| Spot::LowRight.next(&mut dice)).collect();
        assert!(seen.contains(&Spot::LowLeft) && seen.contains(&Spot::TopRight) && !seen.contains(&Spot::LowRight));
    }
}
