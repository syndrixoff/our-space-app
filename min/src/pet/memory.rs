//! What the pet learns about habits, as a small text for the model. Data and rules only.

use std::collections::BTreeSet;

use chrono::{NaiveDate, NaiveDateTime, Timelike};
use serde_json::{json, Map, Value};

use crate::api::{Fault, Millis, Result};
use crate::pet::prompt::{quote, time_of_day};
use crate::pet::voice::By;
use crate::pet::Dice;

/// Turns a time into local time; see `pet::state::local_time`.
pub type Local = fn(Millis) -> NaiveDateTime;

/// Things done to the pet.
pub const CARE: [&str; 7] = ["fed", "played", "hugged", "petted", "poked", "tickled", "bathed"];
/// Never kept.
const NOT_KEPT: [&str; 4] = ["sos_sent", "sos_received", "chat_tense", "made_up"];
const NO_FAMILIARITY: [&str; 4] = ["long_absence", "anniversary", "streak_milestone", "level_up"];
const DAY: i64 = 86_400_000;
const KEEP_DAYS: usize = 60;
const MAX_EVENTS: usize = 3000;
const HABIT_DAYS: usize = 14;
#[cfg(test)]
const MAX_LIKES: usize = 20;

#[derive(Debug, Clone, PartialEq, Eq)]
struct Ev {
    kind: String,
    by: String,
    at: Millis,
}

#[derive(Debug, Clone, Default)]
struct Habits {
    traits: Vec<&'static str>,
    fav_me: Option<String>,
    fav_contact: Option<String>,
    yesterday: Option<String>,
}

pub struct Memory {
    local: Local,
    /// Sorted by time.
    events: Vec<Ev>,
    /// The first time anything happened.
    born: Option<Millis>,
    /// The first time of each kind.
    seen: Map<String, Value>,
    likes: Vec<String>,
    habits: Option<(NaiveDate, Habits)>,
}

fn read(text: &str, memory: &mut Memory) -> Option<()> {
    let all: Value = serde_json::from_str(text).ok()?;
    let meta = all.get("meta")?.as_object()?;
    memory.born = meta.get("born").and_then(Value::as_i64);
    memory.seen = meta.get("seen").and_then(Value::as_object).cloned().unwrap_or_default();
    memory.likes = meta.get("likes").and_then(Value::as_array).into_iter().flatten().filter_map(|v| v.as_str().map(str::to_string)).collect();
    for e in all.get("events")?.as_array()? {
        memory.events.push(Ev { kind: e.get(0)?.as_str()?.into(), by: e.get(1)?.as_str()?.into(), at: e.get(2)?.as_i64()? });
    }
    memory.events.sort_by_key(|e| e.at);
    Some(())
}

/// The kind that came most often, at least `min` times; on a tie the one that came first.
fn top<'a>(events: impl Iterator<Item = &'a Ev>, min: usize) -> Option<String> {
    let mut counts: Vec<(&str, usize)> = Vec::new();
    for e in events {
        match counts.iter_mut().find(|c| c.0 == e.kind) {
            Some(c) => c.1 += 1,
            None => counts.push((&e.kind, 1)),
        }
    }
    let mut best: Option<(&str, usize)> = None;
    for c in counts {
        if best.is_none_or(|b| c.1 > b.1) {
            best = Some(c);
        }
    }
    best.filter(|b| b.1 >= min).map(|b| b.0.to_string())
}

fn list<'a>(items: impl IntoIterator<Item = &'a str>) -> String {
    format!("[{}]", items.into_iter().map(quote).collect::<Vec<_>>().join(","))
}

impl Memory {
    /// Reads what `text` gave. `Fault::Damaged` for anything unreadable: then never save over it.
    pub fn open(saved: Option<&str>, local: Local) -> Result<Self> {
        let mut memory = Memory { local, events: Vec::new(), born: None, seen: Map::new(), likes: Vec::new(), habits: None };
        if let Some(text) = saved {
            read(text, &mut memory).ok_or(Fault::Damaged)?;
        }
        Ok(memory)
    }

    /// The whole memory as one text, to be saved after each change.
    pub fn text(&self) -> String {
        let mut meta = Map::new();
        if let Some(born) = self.born {
            meta.insert("born".into(), born.into());
        }
        if !self.seen.is_empty() {
            meta.insert("seen".into(), self.seen.clone().into());
        }
        if !self.likes.is_empty() {
            meta.insert("likes".into(), self.likes.clone().into());
        }
        let events: Vec<Value> = self.events.iter().map(|e| json!([e.kind, e.by, e.at])).collect();
        json!({ "meta": meta, "events": events }).to_string()
    }

    fn day(&self, at: Millis) -> NaiveDate {
        (self.local)(at).date()
    }

    fn slot(&self, at: Millis) -> &'static str {
        time_of_day((self.local)(at).hour())
    }

    /// Days, before `before`, on which a person did something. The pet's own events do not count.
    fn active_days(&self, before: NaiveDate) -> Vec<NaiveDate> {
        let days: BTreeSet<NaiveDate> = self.events.iter().filter(|e| e.by != By::Nobody.id()).map(|e| self.day(e.at)).filter(|d| *d < before).collect();
        days.into_iter().collect()
    }

    /// Counts an event of the model's kind (`lines::EVENTS`) at the time it happened. SOS and
    /// chat-mood events are never kept, and the same event twice counts once.
    pub fn log(&mut self, kind: &str, by: By, at: Millis) {
        if NOT_KEPT.contains(&kind) || !crate::pet::lines::events().iter().any(|k| k == kind) {
            return;
        }
        let event = Ev { kind: kind.into(), by: by.id().into(), at };
        let place = self.events.partition_point(|e| e.at <= at);
        if self.events[..place].iter().rev().take_while(|e| e.at == at).any(|e| *e == event) {
            return;
        }
        self.events.insert(place, event);
        self.born = Some(self.born.map_or(at, |b| b.min(at)));
        let first = self.seen.get(kind).and_then(Value::as_i64).map_or(at, |s| s.min(at));
        self.seen.insert(kind.into(), first.into());
        self.habits = None;
        if self.events.len() > 500 {
            let active = self.active_days(NaiveDate::MAX);
            // Keep the last 60 active days, however long ago they were.
            if active.len() > KEEP_DAYS + 7 {
                let from = active[active.len() - KEEP_DAYS];
                let local = self.local;
                self.events.retain(|e| local(e.at).date() >= from);
            }
        }
        let over = self.events.len().saturating_sub(MAX_EVENTS);
        self.events.drain(..over);
    }

    /// From the last 14 days on which people did something, so a break never erases a habit.
    fn learn(&self, today: NaiveDate) -> Habits {
        let active = self.active_days(today);
        let window: BTreeSet<NaiveDate> = active[active.len().saturating_sub(HABIT_DAYS)..].iter().copied().collect();
        let recent: Vec<&Ev> = self.events.iter().filter(|e| e.by != By::Nobody.id() && window.contains(&self.day(e.at))).collect();
        let care: Vec<&Ev> = recent.iter().copied().filter(|e| CARE.contains(&e.kind.as_str())).collect();
        let by = |who: By| top(care.iter().copied().filter(|e| e.by == who.id()), 3);
        let yesterday = today.pred_opt();
        let mut score: Vec<(&'static str, f64)> = Vec::new();
        if care.len() >= 10 {
            let share = |kinds: &[&str]| care.iter().filter(|e| kinds.contains(&e.kind.as_str())).count() as f64 / care.len() as f64;
            score.push(("loves_hugs", share(&["hugged", "petted"]) / 0.40));
            score.push(("foodies", share(&["fed"]) / 0.35));
            score.push(("playful", share(&["played", "tickled", "poked"]) / 0.45));
            score.push(("splashy", share(&["bathed"]) / 0.20));
        }
        if recent.len() >= 20 {
            let at = |slot: &str| recent.iter().filter(|e| self.slot(e.at) == slot).count() as f64 / recent.len() as f64;
            score.push(("night_owls", at("late_night") / 0.25));
            score.push(("early_birds", at("morning") / 0.40));
            let days: BTreeSet<NaiveDate> = recent.iter().map(|e| self.day(e.at)).collect();
            let messages = recent.iter().filter(|e| e.kind == "message_sent" || e.kind == "message_received").count();
            score.push(("chatty", messages as f64 / days.len() as f64 / 10.0));
        }
        score.retain(|s| s.1 >= 1.0);
        score.sort_by(|a, b| b.1.total_cmp(&a.1));
        Habits {
            traits: score.into_iter().take(3).map(|s| s.0).collect(),
            fav_me: by(By::Me),
            fav_contact: by(By::Contact),
            yesterday: top(care.iter().copied().filter(|e| Some(self.day(e.at)) == yesterday), 1),
        }
    }

    /// "first": never happened. "rare": not in 7 days or more. "usual": at this time of day on 4 or
    /// more of the last 7 days.
    fn familiarity(&self, kind: &str, now: Millis) -> Option<&'static str> {
        if NO_FAMILIARITY.contains(&kind) {
            return None;
        }
        if !self.seen.contains_key(kind) {
            return Some("first");
        }
        let Some(last) = self.events.iter().rev().find(|e| e.kind == kind) else { return Some("rare") };
        if now - last.at >= 7 * DAY {
            return Some("rare");
        }
        let (slot, today) = (self.slot(now), self.day(now));
        let days: BTreeSet<NaiveDate> = self
            .events
            .iter()
            .filter(|e| e.kind == kind && self.slot(e.at) == slot)
            .map(|e| self.day(e.at))
            .filter(|d| (1..=7).contains(&(today - *d).num_days()))
            .collect();
        (days.len() >= 4).then_some("usual")
    }

    /// The memory part of the prompt, as JSON in the trained order. Ask before `log`, or "first" is
    /// wrong. `None` when there is nothing to say.
    pub fn block(&mut self, kind: &str, now: Millis, dice: &mut Dice) -> Option<String> {
        if kind.starts_with("sos_") {
            return None;
        }
        let today = self.day(now);
        let days = ((today - self.day(self.born?)).num_days() + 1).max(1);
        // A tense chat is never "usual" or "first": no count is kept of those.
        if NOT_KEPT.contains(&kind) {
            return Some(format!("{{\"days\":{days}}}"));
        }
        if self.habits.as_ref().is_none_or(|h| h.0 != today) {
            self.habits = Some((today, self.learn(today)));
        }
        let habits = &self.habits.as_ref()?.1;
        let mut parts = vec![format!("\"days\":{days}")];
        if !habits.traits.is_empty() {
            parts.push(format!("\"traits\":{}", list(habits.traits.iter().copied())));
        }
        for (who, fav) in [(By::Me, &habits.fav_me), (By::Contact, &habits.fav_contact)] {
            if let Some(fav) = fav {
                parts.push(format!("\"fav_{}\":{}", who.id(), quote(fav)));
            }
        }
        if let Some(now) = self.familiarity(kind, now) {
            parts.push(format!("\"now\":\"{now}\""));
        }
        if let Some(y) = &habits.yesterday {
            parts.push(format!("\"yesterday\":{}", quote(y)));
        }
        let mut likes: Vec<&str> = self.likes.iter().map(String::as_str).collect();
        let picked: Vec<&str> = (0..likes.len().min(3)).map(|_| likes.swap_remove(dice.below(likes.len()))).collect();
        if !picked.is_empty() {
            parts.push(format!("\"likes\":{}", list(picked)));
        }
        Some(format!("{{{}}}", parts.join(",")))
    }

    #[cfg(test)]
    fn word(word: &str) -> String {
        word.split_whitespace().collect::<Vec<_>>().join(" ").to_lowercase()
    }

    #[cfg(test)]
    /// Teaches a word the person likes; false when it cannot be used or there are 20 already.
    pub fn teach(&mut self, word: &str) -> bool {
        let w = Self::word(word);
        let ok = (2..=20).contains(&w.len())
            && w.starts_with(|c: char| c.is_ascii_lowercase() || c.is_ascii_digit())
            && w.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || " '-".contains(c));
        let known = self.likes.contains(&w);
        if !ok || (!known && self.likes.len() >= MAX_LIKES) {
            return false;
        }
        self.likes.retain(|l| *l != w);
        self.likes.push(w);
        true
    }
    #[cfg(test)]
    pub fn unteach(&mut self, word: &str) {
        let w = Self::word(word);
        self.likes.retain(|l| *l != w);
    }
    pub fn likes(&self) -> Vec<String> {
        self.likes.clone()
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// 5 hours 30 ahead of UTC.
    pub(crate) fn zone(at: Millis) -> NaiveDateTime {
        chrono::DateTime::from_timestamp_millis(at + 19_800_000).unwrap_or_default().naive_utc()
    }
    pub(crate) fn at(day: u32, hour: u32, minute: u32) -> Millis {
        NaiveDate::from_ymd_opt(2026, 12, day).unwrap().and_hms_opt(hour, minute, 0).unwrap().and_utc().timestamp_millis() - 19_800_000
    }
    fn new() -> Memory {
        Memory::open(None, zone).unwrap()
    }
    fn block(m: &mut Memory, kind: &str, now: Millis) -> Value {
        serde_json::from_str(&m.block(kind, now, &mut Dice::new(1)).expect("a block")).unwrap()
    }

    #[test]
    fn nothing_to_say_at_first_and_never_for_an_sos() {
        let mut m = new();
        assert_eq!(m.block("fed", at(1, 9, 0), &mut Dice::new(1)), None);
        m.log("sos_sent", By::Me, at(1, 9, 0));
        m.log("chat_tense", By::Nobody, at(1, 9, 0));
        m.log("nonsense", By::Me, at(1, 9, 0));
        assert_eq!(m.text(), new().text());
        m.log("fed", By::Me, at(1, 9, 0));
        assert_eq!(m.block("sos_received", at(2, 9, 0), &mut Dice::new(1)), None);
        assert_eq!(m.block("chat_tense", at(3, 9, 0), &mut Dice::new(1)).as_deref(), Some("{\"days\":3}"));
    }

    #[test]
    fn saved_and_read_back_and_the_same_event_counts_once() {
        let mut m = new();
        m.log("hugged", By::Contact, at(2, 8, 0));
        m.log("fed", By::Me, at(1, 9, 0));
        m.log("hugged", By::Contact, at(2, 8, 0));
        assert!(m.teach("  Green   Mango "));
        let back = Memory::open(Some(&m.text()), zone).unwrap();
        assert_eq!(back.text(), m.text());
        assert_eq!(back.events.len(), 2);
        assert_eq!(back.events[0].kind, "fed", "sorted by when it happened");
        assert_eq!(back.born, Some(at(1, 9, 0)));
        assert_eq!(back.likes(), ["green mango"]);
    }

    #[test]
    fn a_damaged_memory_is_refused() {
        for text in ["{not json", "{}", r#"{"meta":{},"events":[["fed"]]}"#, "[]"] {
            assert_eq!(Memory::open(Some(text), zone).err(), Some(Fault::Damaged), "{text}");
        }
    }

    #[test]
    fn first_rare_and_usual() {
        let mut m = new();
        m.log("fed", By::Me, at(1, 9, 0));
        assert_eq!(block(&mut m, "hugged", at(2, 9, 0))["now"], "first");
        for day in 2..=5 {
            m.log("fed", By::Me, at(day, 9, 0));
        }
        assert_eq!(block(&mut m, "fed", at(6, 10, 0))["now"], "usual");
        assert_eq!(block(&mut m, "fed", at(6, 20, 0)).get("now"), None, "another time of day");
        assert_eq!(block(&mut m, "fed", at(13, 10, 0))["now"], "rare");
        assert_eq!(block(&mut m, "level_up", at(6, 10, 0)).get("now"), None);
    }

    #[test]
    fn habits_come_in_the_trained_order() {
        let mut m = new();
        for day in 1..=5 {
            m.log("fed", By::Me, at(day, 8, 0));
            m.log("hugged", By::Contact, at(day, 8, 1));
            m.log("hugged", By::Contact, at(day, 9, 0));
            m.log("petted", By::Contact, at(day, 9, 1));
            m.log("opened_app", By::Me, at(day, 9, 2));
        }
        m.teach("mango");
        let text = m.block("fed", at(6, 8, 0), &mut Dice::new(1)).unwrap();
        let v: Value = serde_json::from_str(&text).unwrap();
        assert_eq!(v["days"], 6);
        assert_eq!(v["traits"], json!(["early_birds", "loves_hugs"]));
        assert_eq!(v[format!("fav_{}", By::Me.id()).as_str()], "fed");
        assert_eq!(v[format!("fav_{}", By::Contact.id()).as_str()], "hugged");
        assert_eq!(v["now"], "usual");
        assert_eq!(v["yesterday"], "hugged");
        assert_eq!(v["likes"], json!(["mango"]));
        let at_of = |key: &str| text.find(key).unwrap_or_else(|| panic!("{key}"));
        let order = ["\"days\"", "\"traits\"", "\"fav_you\"", "\"fav_", "\"now\"", "\"yesterday\"", "\"likes\""];
        assert!(order[..2].iter().map(|k| at_of(k)).is_sorted());
        assert!([at_of(order[2]), at_of(order[4]), at_of(order[5]), at_of(order[6])].is_sorted(), "{text}");
    }

    #[test]
    fn words_that_can_be_taught() {
        let mut m = new();
        for bad in ["a", "", "-ab", "émoji", "way too long a word to keep", "a\"b"] {
            assert!(!m.teach(bad), "{bad}");
        }
        for n in 0..20 {
            assert!(m.teach(&format!("word {n}")));
        }
        assert!(!m.teach("one more"));
        assert!(m.teach("WORD 0"), "a known one moves to the end");
        assert_eq!(m.likes().last().unwrap(), "word 0");
        m.unteach("Word 0");
        assert_eq!(m.likes().len(), 19);
    }

    #[test]
    fn old_days_and_too_many_events_are_let_go() {
        let mut m = new();
        for n in 0..600i64 {
            m.log("fed", By::Me, at(1, 9, 0) + n * DAY / 6);
        }
        let days = m.active_days(NaiveDate::MAX).len();
        assert!((KEEP_DAYS..100).contains(&days), "{days}");
        assert!(m.events.len() <= 500, "{}", m.events.len());
        assert_eq!(block(&mut m, "fed", at(1, 9, 0) + 101 * DAY)["days"], 102, "the first day is not forgotten");
        let mut m = new();
        for n in 0..3100 {
            m.log("poked", By::Me, at(1, 9, 0) + n);
        }
        assert_eq!(m.events.len(), MAX_EVENTS);
    }
}
