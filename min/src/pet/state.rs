//! How the pet is: never stored, but worked out from all care events, so both devices always agree.

use std::collections::{BTreeMap, BTreeSet};

use chrono::{NaiveDate, NaiveDateTime, Timelike};

use crate::api::{Care, Millis, Mood, PetEvent, Species};

/// Longest name of the pet and of a nickname, in characters.
pub const MAX_NAME: usize = 20;

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub enum Stage {
    Baby,
    Kid,
    Teen,
    Adult,
}

impl Stage {
    /// From level 1, 4, 9 and 18 on.
    pub fn at(level: u32) -> Self {
        match level {
            18.. => Stage::Adult,
            9.. => Stage::Teen,
            4.. => Stage::Kid,
            _ => Stage::Baby,
        }
    }
    /// The name in the model's data.
    pub fn id(self) -> &'static str {
        match self {
            Stage::Baby => "baby",
            Stage::Kid => "kid",
            Stage::Teen => "teen",
            Stage::Adult => "adult",
        }
    }
    /// Size on screen: 0.8, 0.87, 0.94, 1.
    pub fn scale(self) -> f32 {
        match self {
            Stage::Baby => 0.8,
            Stage::Kid => 0.87,
            Stage::Teen => 0.94,
            Stage::Adult => 1.0,
        }
    }
}

/// Today's goals of both together.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct Goals {
    pub fed: bool,
    pub played: bool,
    pub both: bool,
}

#[cfg(test)]
impl Goals {
    /// How many of the three are done.
    pub fn done(self) -> usize {
        [self.fed, self.played, self.both].iter().filter(|x| **x).count()
    }
    pub fn all(self) -> bool {
        self.done() == 3
    }
}

/// Days in a row that get a party.
pub const STREAK_MILESTONES: [u32; 7] = [3, 7, 14, 30, 50, 100, 365];
/// Most points each person can earn in one day.
pub const DAILY_CAP: u32 = 100;
/// Points for doing all of today's goals.
pub const GOALS_BONUS: u32 = 40;
const HOUR: i64 = 3_600_000;
/// The same care again within this time counts for less.
const REPEAT_MS: i64 = 10 * 60_000;
/// After this long with no care, every need has reached its end, so older hours change nothing.
const SETTLED_MS: i64 = 60 * 24 * HOUR;

/// Points needed in all to reach `level`: 40 for level 2, then 20 more for each one after.
pub fn xp_for_level(level: u32) -> u32 {
    let n = level.saturating_sub(1);
    40 * n + 10 * n * n.saturating_sub(1)
}

pub fn level_for(xp: u32) -> u32 {
    let mut level = 1;
    while xp_for_level(level + 1) <= xp {
        level += 1;
    }
    level
}

#[derive(Debug, Clone, PartialEq)]
pub struct PetState {
    pub name: String,
    pub species: Species,
    pub born_at: Millis,
    /// 0 full, 100 starving. The next three: 100 is best.
    pub hunger: u32,
    pub happiness: u32,
    pub energy: u32,
    pub bond: u32,
    pub care_days: u32,
    /// Days in a row, up to today or yesterday, on which both cared for it.
    pub streak: u32,
    pub cared_today: bool,
    pub they_cared_today: bool,
    pub xp: u32,
    pub goals: Goals,
}

impl PetState {
    pub fn level(&self) -> u32 {
        level_for(self.xp)
    }
    /// Points into this level, and how many it takes.
    pub fn progress(&self) -> (u32, u32) {
        let at = xp_for_level(self.level());
        (self.xp - at, xp_for_level(self.level() + 1) - at)
    }
    pub fn stage(&self) -> Stage {
        Stage::at(self.level())
    }
    /// `hour`: 0 to 23, local.
    pub fn mood(&self, hour: u32) -> Mood {
        if self.hunger >= 75 {
            Mood::Hungry
        } else if self.energy <= 20 || hour <= 5 {
            Mood::Sleepy
        } else if self.happiness <= 25 {
            Mood::Sad
        } else if self.bond >= 60 && self.happiness >= 65 {
            Mood::Loving
        } else if self.happiness >= 85 {
            Mood::Happy
        } else if self.energy >= 80 && self.happiness >= 60 {
            Mood::Playful
        } else {
            Mood::Calm
        }
    }
}

struct Needs {
    hunger: f64,
    happiness: f64,
    energy: f64,
    bond: f64,
    clock: Millis,
}

impl Needs {
    fn keep_in_range(&mut self) {
        for v in [&mut self.hunger, &mut self.happiness, &mut self.energy, &mut self.bond] {
            *v = v.clamp(0.0, 100.0);
        }
    }

    /// Time passes, hour by hour, because the pet sleeps from 23:00 to 7:00 and needs less then.
    fn pass(&mut self, to: Millis, local: &dyn Fn(Millis) -> NaiveDateTime) {
        let mut t = self.clock.max(to.saturating_sub(SETTLED_MS));
        while t < to {
            let step = (to - t).min(HOUR - t.rem_euclid(HOUR)).max(1);
            let hours = step as f64 / HOUR as f64;
            let hour = local(t).hour();
            let night = !(7..23).contains(&hour);
            self.hunger += if night { 1.5 } else { 5.0 } * hours;
            self.happiness -= if night { 0.5 } else { 2.0 } * hours;
            self.energy += 10.0 * hours;
            self.bond -= 0.1 * hours;
            t += step;
        }
        self.keep_in_range();
    }
}

fn days_ending(days: &BTreeSet<NaiveDate>, mut day: NaiveDate) -> u32 {
    let mut n = 0;
    while days.contains(&day) {
        n += 1;
        match day.pred_opt() {
            Some(d) => day = d,
            None => break,
        }
    }
    n
}

/// The pet at `now`, or `None` when nobody has adopted one. `local` turns a time into the local date
/// and hour (`local_time`; tests give a fixed zone). The order of `events` does not matter.
pub fn state(events: &[PetEvent], now: Millis, local: &dyn Fn(Millis) -> NaiveDateTime) -> Option<PetState> {
    let mut sorted: Vec<&PetEvent> = events.iter().collect();
    sorted.sort_by(|a, b| (a.at, &a.id).cmp(&(b.at, &b.id)));
    // When both adopted, the earlier one wins on both devices.
    let adoption = sorted.iter().find(|e| e.care == Care::Adopt && e.species.is_some())?;
    let (born_at, species) = (adoption.at, adoption.species?);
    let mut name = adoption.name.as_deref().and_then(clean_name).unwrap_or_else(|| species_title(species).into());
    let mut needs = Needs { hunger: 20.0, happiness: 70.0, energy: 80.0, bond: 10.0, clock: born_at };
    let mut last_of_kind: Vec<(Care, Millis)> = Vec::new();
    let (mut mine, mut theirs) = (BTreeSet::new(), BTreeSet::new());
    let (mut fed, mut played, mut bonus, mut both) = (BTreeSet::new(), BTreeSet::new(), BTreeSet::new(), BTreeSet::new());
    let mut earned: BTreeMap<(NaiveDate, bool), u32> = BTreeMap::new();
    let mut xp = 0u32;

    for event in sorted.iter().filter(|e| e.at >= born_at && e.care != Care::Adopt) {
        needs.pass(event.at, local);
        needs.clock = event.at;
        let last = last_of_kind.iter().position(|(c, _)| *c == event.care);
        let repeat = last.is_some_and(|i| event.at - last_of_kind[i].1 < REPEAT_MS);
        match last {
            Some(i) => last_of_kind[i].1 = event.at,
            None => last_of_kind.push((event.care, event.at)),
        }
        let k = if repeat { 0.4 } else { 1.0 };
        let points = match event.care {
            Care::Feed => {
                needs.hunger -= 35.0 * k;
                needs.happiness += 4.0 * k;
                10.0
            }
            Care::Play => {
                needs.happiness += 14.0 * k;
                needs.energy -= 15.0;
                needs.hunger += 6.0;
                12.0
            }
            Care::Hug => {
                needs.happiness += 9.0 * k;
                needs.bond += 3.0 * k;
                12.0
            }
            Care::Pet => {
                needs.happiness += 5.0 * k;
                needs.bond += 1.5 * k;
                4.0
            }
            Care::Rename => {
                if let Some(n) = event.name.as_deref().and_then(clean_name) {
                    name = n;
                }
                needs.keep_in_range();
                continue;
            }
            Care::Adopt => continue,
        };
        needs.keep_in_range();
        let day = local(event.at).date();
        if event.by_me { mine.insert(day) } else { theirs.insert(day) };
        let had = earned.entry((day, event.by_me)).or_insert(0);
        let gain = ((points * k) as u32).min(DAILY_CAP.saturating_sub(*had));
        *had += gain;
        xp += gain;
        match event.care {
            Care::Feed => _ = fed.insert(day),
            Care::Play => _ = played.insert(day),
            _ => {}
        }
        // The first time in a day that both have come by: a bonus for the days in a row.
        if mine.contains(&day) && theirs.contains(&day) && both.insert(day) {
            xp += 3 * days_ending(&both, day).min(10);
        }
        if fed.contains(&day) && played.contains(&day) && both.contains(&day) && bonus.insert(day) {
            xp += GOALS_BONUS;
        }
    }
    needs.pass(now, local);

    let today = local(now).date();
    // A streak still counts until the end of today, so it does not break at midnight.
    let from = if both.contains(&today) { Some(today) } else { today.pred_opt() };
    Some(PetState {
        name,
        species,
        born_at,
        hunger: needs.hunger as u32,
        happiness: needs.happiness as u32,
        energy: needs.energy as u32,
        bond: needs.bond as u32,
        care_days: mine.union(&theirs).count() as u32,
        streak: from.map_or(0, |d| days_ending(&both, d)),
        cared_today: mine.contains(&today),
        they_cared_today: theirs.contains(&today),
        xp,
        goals: Goals { fed: fed.contains(&today), played: played.contains(&today), both: both.contains(&today) },
    })
}

/// The device's local time.
pub fn local_time(at: Millis) -> NaiveDateTime {
    use chrono::TimeZone;
    chrono::Local.timestamp_millis_opt(at).single().unwrap_or_default().naive_local()
}

/// The word shown for a species: "Cat", "Bear cub".
pub fn species_title(s: Species) -> &'static str {
    match s {
        Species::Cat => "Cat",
        Species::Bunny => "Bunny",
        Species::Bear => "Bear cub",
        Species::Penguin => "Penguin",
        Species::Fox => "Fox",
        Species::Duckling => "Duckling",
    }
}

/// Trimmed, without control characters, at most 20 characters; `None` when nothing is left.
pub fn clean_name(name: &str) -> Option<String> {
    let plain: String = name.chars().filter(|c| !c.is_control()).collect();
    let cut: String = plain.trim().chars().take(MAX_NAME).collect();
    (!cut.is_empty()).then_some(cut)
}

/// Whether the pet's room shows the day: 6:00 to 18:59.
pub fn daylight(hour: u32) -> bool {
    (6..19).contains(&hour)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 5 hours 30 ahead of UTC, so local days and hours differ from UTC ones.
    fn zone(at: Millis) -> NaiveDateTime {
        chrono::DateTime::from_timestamp_millis(at.saturating_add(19_800_000)).unwrap_or_default().naive_utc()
    }
    fn at(day: u32, hour: u32, minute: u32) -> Millis {
        NaiveDate::from_ymd_opt(2026, 12, day).unwrap().and_hms_opt(hour, minute, 0).unwrap().and_utc().timestamp_millis() - 19_800_000
    }
    fn ev(at: Millis, care: Care, by_me: bool) -> PetEvent {
        PetEvent { id: format!("e{at}-{}-{by_me}", care.id()), at, by_me, care, species: None, name: None }
    }
    fn adopt(at: Millis, species: Species) -> PetEvent {
        PetEvent { species: Some(species), ..ev(at, Care::Adopt, true) }
    }
    fn get(events: &[PetEvent], now: Millis) -> PetState {
        state(events, now, &zone).expect("adopted")
    }

    #[test]
    fn no_pet_until_adopted() {
        assert_eq!(state(&[ev(at(1, 9, 0), Care::Feed, true)], at(1, 10, 0), &zone), None);
        let no_species = ev(at(1, 9, 0), Care::Adopt, true);
        assert_eq!(state(&[no_species], at(1, 10, 0), &zone), None);
    }

    #[test]
    fn both_devices_agree_whatever_order_events_arrive() {
        let mut events = vec![
            PetEvent { name: Some("Mochi".into()), ..adopt(at(1, 9, 0), Species::Bunny) },
            ev(at(1, 10, 0), Care::Feed, true),
            ev(at(1, 11, 0), Care::Hug, false),
            ev(at(1, 12, 0), Care::Play, true),
        ];
        let forward = get(&events, at(1, 13, 0));
        events.reverse();
        assert_eq!(get(&events, at(1, 13, 0)), forward);
        assert_eq!((forward.name.as_str(), forward.species), ("Mochi", Species::Bunny));
    }

    #[test]
    fn the_earlier_adoption_wins() {
        let s = get(
            &[
                PetEvent { name: Some("Pori".into()), by_me: false, ..adopt(at(1, 9, 1), Species::Fox) },
                PetEvent { name: Some("Kutty".into()), ..adopt(at(1, 9, 0), Species::Cat) },
            ],
            at(1, 10, 0),
        );
        assert_eq!((s.species, s.name.as_str()), (Species::Cat, "Kutty"));
    }

    #[test]
    fn time_makes_it_hungry_and_food_helps() {
        let a = adopt(at(1, 8, 0), Species::Bear);
        let hungry = get(std::slice::from_ref(&a), at(1, 20, 0));
        assert!(hungry.hunger >= 75);
        assert_eq!(hungry.mood(20), Mood::Hungry);
        assert_eq!(hungry.name, "Bear cub", "no name: the kind");
        assert!(get(&[a, ev(at(1, 20, 0), Care::Feed, true)], at(1, 20, 0)).hunger < hungry.hunger);
    }

    #[test]
    fn the_same_care_again_counts_for_less() {
        let a = adopt(at(1, 8, 0), Species::Duckling);
        let spaced = get(&[a.clone(), ev(at(1, 9, 0), Care::Hug, true), ev(at(1, 10, 0), Care::Hug, true)], at(1, 10, 0));
        let quick = get(&[a, ev(at(1, 9, 0), Care::Hug, true), ev(at(1, 9, 1), Care::Hug, true)], at(1, 10, 0));
        assert!(spaced.bond > quick.bond);
    }

    #[test]
    fn a_streak_counts_days_both_cared() {
        let mut events = vec![adopt(at(1, 8, 0), Species::Penguin)];
        for day in 2..=4 {
            events.push(ev(at(day, 9, 0), Care::Feed, true));
            events.push(ev(at(day, 21, 0), Care::Hug, false));
        }
        events.push(ev(at(5, 9, 0), Care::Feed, true));
        let s = get(&events, at(5, 12, 0));
        assert_eq!((s.streak, s.care_days), (3, 4));
        assert!(s.cared_today && !s.they_cared_today);
        assert_eq!(s.xp, 3 * 22 + 18 + 10);
        assert_eq!((s.level(), s.stage()), (2, Stage::Baby));
        assert_eq!(s.goals, Goals { fed: true, played: false, both: false });
        assert_eq!(get(&events, at(7, 12, 0)).streak, 0, "a whole day missed");
    }

    #[test]
    fn levels_need_more_each_time() {
        assert_eq!([xp_for_level(1), xp_for_level(2), xp_for_level(3)], [0, 40, 100]);
        assert_eq!([level_for(39), level_for(40), level_for(100)], [1, 2, 3]);
        assert_eq!([Stage::at(3), Stage::at(4), Stage::at(9), Stage::at(18), Stage::at(40)], [Stage::Baby, Stage::Kid, Stage::Teen, Stage::Adult, Stage::Adult]);
        assert_eq!([Stage::Baby.scale(), Stage::Adult.scale()], [0.8, 1.0]);
        let s = PetState { xp: 50, ..get(&[adopt(0, Species::Cat)], 0) };
        assert_eq!(s.progress(), (10, 60));
    }

    #[test]
    fn all_three_goals_give_a_bonus_once() {
        let s = get(
            &[
                adopt(at(1, 8, 0), Species::Bunny),
                ev(at(1, 9, 0), Care::Feed, true),
                ev(at(1, 10, 0), Care::Play, false),
                ev(at(1, 18, 0), Care::Feed, false),
            ],
            at(1, 19, 0),
        );
        assert!(s.goals.all());
        assert_eq!(s.xp, 10 + 12 + 10 + 3 + GOALS_BONUS);
    }

    #[test]
    fn tapping_all_day_cannot_rush_it() {
        let mut events = vec![adopt(at(1, 8, 0), Species::Fox)];
        events.extend((0..600).step_by(11).map(|m| ev(at(1, 9, 0) + m * 60_000, Care::Hug, true)));
        assert_eq!(get(&events, at(1, 20, 0)).xp, DAILY_CAP);
    }

    #[test]
    fn a_night_alone_is_fine() {
        let events = [
            adopt(at(1, 8, 0), Species::Bunny),
            ev(at(1, 9, 0), Care::Feed, true),
            ev(at(1, 14, 0), Care::Feed, true),
            ev(at(1, 22, 0), Care::Feed, true),
        ];
        assert!(get(&events, at(2, 7, 0)).hunger < 50);
    }

    #[test]
    fn years_away_and_clocks_that_are_wrong_stay_in_range() {
        let a = adopt(at(1, 8, 0), Species::Cat);
        let long = get(std::slice::from_ref(&a), at(1, 8, 0) + 4000 * 24 * HOUR);
        assert_eq!((long.hunger, long.happiness, long.energy, long.bond), (100, 0, 100, 0));
        let early = get(&[a.clone()], at(1, 1, 0));
        assert_eq!((early.hunger, early.bond), (20, 10), "now before the adoption changes nothing");
        let renamed = get(&[a, PetEvent { name: Some("  ".into()), ..ev(at(1, 9, 0), Care::Rename, true) }], at(1, 9, 0));
        assert_eq!((renamed.name.as_str(), renamed.xp, renamed.cared_today), ("Cat", 0, false));
    }

    #[test]
    fn names_are_cleaned_and_capped() {
        assert_eq!(clean_name("  Mo\u{0}chi ").as_deref(), Some("Mochi"));
        assert_eq!(clean_name(&"x".repeat(50)).unwrap().len(), MAX_NAME);
        assert_eq!(clean_name("   "), None);
        assert!(daylight(6) && daylight(18) && !daylight(19) && !daylight(5));
    }
}
