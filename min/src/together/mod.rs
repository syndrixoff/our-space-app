//! Small things the two people share: dates, answers, moods, a list, letters. All from shared items.

pub mod insights;
pub mod questions;
pub mod words;

use std::collections::{BTreeMap, HashMap, HashSet};

use chrono::{Datelike, Months, NaiveDate, TimeDelta};
use serde_json::{json, Value};

use crate::api::{kinds, Millis, SharedItem, Uid};

/// Longest answer to the daily question, title of a date, list entry and letter, in characters.
pub const ANSWER_MAX: usize = 500;
pub const TITLE_MAX: usize = 60;
pub const WISH_MAX: usize = 120;
pub const LETTER_MAX: usize = 1_500;
/// How much of one sent text is read for mood insights, in characters.
pub const READ_MAX: usize = 2_000;

/// The local day of a time. One place, so that all of Sol agrees where a day ends.
pub fn day_of(at: Millis) -> NaiveDate {
    use chrono::TimeZone;
    chrono::Local.timestamp_millis_opt(at).single().unwrap_or_default().date_naive()
}

/// The first moment of a local day (an hour later where the clocks jump over midnight).
pub fn day_start(day: NaiveDate) -> Millis {
    use chrono::TimeZone;
    let at = |hour| day.and_hms_opt(hour, 0, 0).and_then(|t| chrono::Local.from_local_datetime(&t).earliest());
    at(0).or_else(|| at(1)).map_or(0, |t| t.timestamp_millis())
}

/// Days since 1970, as shared items count them.
pub fn day_number(day: NaiveDate) -> i64 {
    (day - NaiveDate::default()).num_days()
}

/// The newest item for one person, if there is one. `items` as `Store::shared` gives them.
pub fn newest(items: &[SharedItem], by_me: bool) -> Option<&SharedItem> {
    items.iter().rev().find(|i| i.by_me == by_me)
}

/// The fields of an item; an item with broken data has none.
fn data(item: &SharedItem) -> Value {
    serde_json::from_str(&item.data).unwrap_or_default()
}

fn words_of(v: &Value, key: &str) -> String {
    v[key].as_str().unwrap_or_default().to_string()
}

fn date_of(v: &Value, key: &str) -> Option<NaiveDate> {
    v[key].as_str()?.parse().ok()
}

/// The first `max` characters.
pub fn cut(s: &str, max: usize) -> &str {
    s.char_indices().nth(max).map_or(s, |(i, _)| &s[..i])
}

/// The newest item of one person for the day with this number.
fn of_day(items: &[SharedItem], by_me: bool, day: i64) -> Option<Value> {
    items.iter().rev().filter(|i| i.by_me == by_me).map(data).find(|v| v["day"].as_i64() == Some(day))
}

/// Both people's answer of one day (`kinds::ANSWER`, or `THIS_OR_THAT` with the number as text).
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Pair {
    pub mine: Option<String>,
    /// Only shown when `mine` is there too.
    pub theirs: Option<String>,
}

pub fn answers(items: &[SharedItem], day: i64) -> Pair {
    let get = |by_me| of_day(items, by_me, day).and_then(|v| v["text"].as_str().map(String::from));
    let mine = get(true);
    let theirs = mine.as_ref().and_then(|_| get(false));
    Pair { mine, theirs }
}

/// Whether the contact has answered that day, without showing what.
pub fn they_answered(items: &[SharedItem], day: i64) -> bool {
    of_day(items, false, day).is_some_and(|v| v["text"].is_string())
}

fn pick(items: &[SharedItem], by_me: bool, day: i64) -> Option<usize> {
    of_day(items, by_me, day)?["pick"].as_u64().filter(|p| *p < 2).map(|p| p as usize)
}

/// This or that: (mine, theirs). Theirs stays hidden until mine is there.
pub fn picks(items: &[SharedItem], day: i64) -> (Option<usize>, Option<usize>) {
    let mine = pick(items, true, day);
    (mine, mine.and_then(|_| pick(items, false, day)))
}

/// Whether the contact has picked that day, without showing what.
pub fn they_picked(items: &[SharedItem], day: i64) -> bool {
    pick(items, false, day).is_some()
}

/// The first day of the counter (`kinds::SINCE`): the newest item of either person.
pub fn since(items: &[SharedItem]) -> Option<NaiveDate> {
    items.iter().rev().find_map(|i| date_of(&data(i), "date"))
}

/// Whole years, months and days from `from` to the later day `to`.
fn period(from: NaiveDate, to: NaiveDate) -> (i32, i32, i64) {
    let mut months = (to.year() - from.year()) * 12 + to.month() as i32 - from.month() as i32;
    let mut days = i64::from(to.day()) - i64::from(from.day());
    if months > 0 && days < 0 {
        months -= 1;
        let there = from.checked_add_months(Months::new(months as u32)).unwrap_or(from);
        days = (to - there).num_days();
    }
    (months / 12, months % 12, days)
}

fn count(n: i64, what: &str) -> String {
    format!("{n} {what}{}", if n == 1 { "" } else { "s" })
}

/// "1 year 3 months"; with nothing so big, the days.
fn long_time(from: NaiveDate, to: NaiveDate, days: i64) -> String {
    let (years, months, _) = period(from, to);
    let parts: Vec<String> = [(years, "year"), (months, "month")].iter().filter(|p| p.0 > 0).map(|p| count(p.0.into(), p.1)).collect();
    if parts.is_empty() { count(days, "day") } else { parts.join(" ") }
}

/// Days connected, never below 0, and in words: "1 year 3 months", or "12 days" under a month.
pub fn connected(since: NaiveDate, today: NaiveDate) -> (i64, String) {
    let days = (today - since).num_days().max(0);
    (days, if days == 0 { count(0, "day") } else { long_time(since, today, days) })
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SharedDate {
    pub id: Uid,
    pub title: String,
    pub date: NaiveDate,
    pub yearly: bool,
}

/// The same day in another year; 29 February becomes the 28th where there is none.
fn in_year(date: NaiveDate, year: i32) -> NaiveDate {
    date.with_year(year).or_else(|| NaiveDate::from_ymd_opt(year, date.month(), 28)).unwrap_or(date)
}

/// The day that counts: for a yearly date the next time it comes round.
fn next_time(date: NaiveDate, yearly: bool, today: NaiveDate) -> NaiveDate {
    if !yearly {
        return date;
    }
    let this = in_year(date, today.year());
    if this < today { in_year(date, today.year() + 1) } else { this }
}

/// The ids named by the `of` field of these items.
fn named(items: &[SharedItem]) -> HashSet<String> {
    items.iter().map(|i| words_of(&data(i), "of")).collect()
}

/// Next one first, past ones last (the latest of them first).
pub fn dates(items: &[SharedItem], removed: &[SharedItem], today: NaiveDate) -> Vec<SharedDate> {
    let removed = named(removed);
    let mut all: Vec<SharedDate> = items
        .iter()
        .filter(|i| !removed.contains(&i.id))
        .filter_map(|i| {
            let v = data(i);
            Some(SharedDate { id: i.id.clone(), title: cut(&words_of(&v, "title"), TITLE_MAX).to_string(), date: date_of(&v, "date")?, yearly: v["yearly"].as_bool().unwrap_or(false) })
        })
        .collect();
    all.sort_by_key(|d| {
        let left = (next_time(d.date, d.yearly, today) - today).num_days();
        (left < 0, left.abs())
    });
    all
}

/// "Today!", "Tomorrow", "12 days to go", "1 year 2 months ago".
pub fn countdown(date: NaiveDate, yearly: bool, today: NaiveDate) -> String {
    let target = next_time(date, yearly, today);
    match (target - today).num_days() {
        0 => "Today!".into(),
        1 => "Tomorrow".into(),
        n if n > 0 => format!("{n} days to go"),
        _ => {
            let (years, months, days) = period(target, today);
            format!("{} ago", long_time(target, today, if years == 0 && months == 0 { days } else { 0 }))
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Wish {
    pub id: Uid,
    pub text: String,
    pub by_me: bool,
    pub done: bool,
}

/// The list; done ones last.
pub fn wishes(items: &[SharedItem], done: &[SharedItem], gone: &[SharedItem]) -> Vec<Wish> {
    let gone = named(gone);
    // The newest tick or un-tick of each entry wins: later ones overwrite.
    let ticks: HashMap<String, bool> = done.iter().map(data).map(|v| (words_of(&v, "of"), v["done"].as_bool().unwrap_or(false))).collect();
    let mut all: Vec<Wish> = items
        .iter()
        .filter(|i| !gone.contains(&i.id))
        .map(|i| Wish { id: i.id.clone(), text: cut(&words_of(&data(i), "text"), WISH_MAX).to_string(), by_me: i.by_me, done: ticks.get(&i.id) == Some(&true) })
        .filter(|w| !w.text.is_empty())
        .collect();
    all.sort_by_key(|w| w.done);
    all
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Letter {
    pub id: Uid,
    pub at: Millis,
    pub by_me: bool,
    pub text: String,
    pub opens: NaiveDate,
    /// When the reader opened it.
    pub opened: Option<Millis>,
}

impl Letter {
    /// Whether its day has come.
    pub fn ready(&self, today: NaiveDate) -> bool {
        self.opens <= today
    }
}

/// All letters, the one that opens first at the top.
pub fn letters(items: &[SharedItem], opened: &[SharedItem]) -> Vec<Letter> {
    let mut all: Vec<Letter> = items
        .iter()
        .filter_map(|i| {
            let v = data(i);
            // Only the reader's note counts, not one from the writer.
            let at = opened.iter().find(|o| o.by_me != i.by_me && words_of(&data(o), "of") == i.id).map(|o| o.at);
            Some(Letter { id: i.id.clone(), at: i.at, by_me: i.by_me, text: cut(&words_of(&v, "text"), LETTER_MAX).to_string(), opens: date_of(&v, "opens")?, opened: at })
        })
        .collect();
    all.sort_by_key(|l| l.opens);
    all
}

/// How a day was, from best to worst.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DayMood {
    Great,
    Good,
    Okay,
    Low,
    Upset,
}

impl DayMood {
    pub const ALL: [DayMood; 5] = [DayMood::Great, DayMood::Good, DayMood::Okay, DayMood::Low, DayMood::Upset];
    pub fn label(self) -> &'static str {
        match self {
            DayMood::Great => "Great",
            DayMood::Good => "Good",
            DayMood::Okay => "Okay",
            DayMood::Low => "Low",
            DayMood::Upset => "Upset",
        }
    }
    pub fn emoji(self) -> &'static str {
        match self {
            DayMood::Great => "😄",
            DayMood::Good => "😊",
            DayMood::Okay => "😐",
            DayMood::Low => "😔",
            DayMood::Upset => "😤",
        }
    }
    /// Older versions had more faces: they read as the nearest of the five.
    pub fn of(emoji: &str) -> Option<Self> {
        Some(match emoji {
            "😄" | "😍" | "🥰" | "😁" => DayMood::Great,
            "😊" | "😌" => DayMood::Good,
            "😐" | "🥱" => DayMood::Okay,
            "😔" | "😰" | "🤒" | "😢" => DayMood::Low,
            "😤" | "😠" => DayMood::Upset,
            _ => return None,
        })
    }
}

/// One person's mood for each of the last `days` days, oldest first; the newest of a day counts.
pub fn moods(items: &[SharedItem], by_me: bool, today: NaiveDate, days: usize) -> Vec<Option<DayMood>> {
    let mut out = vec![None; days];
    for item in items.iter().filter(|i| i.by_me == by_me) {
        let v = data(item);
        let day = v["day"].as_i64().unwrap_or_else(|| day_number(day_of(item.at)));
        let ago = day_number(today) - day;
        if (0..days as i64).contains(&ago) {
            out[days - 1 - ago as usize] = DayMood::of(v["mood"].as_str().unwrap_or_default());
        }
    }
    out
}

/// Whether mood insights are switched on: (mine, theirs). `items` are of `kinds::INSIGHTS_ON`.
pub fn insights_on(items: &[SharedItem]) -> (bool, bool) {
    let on = |by_me| newest(items, by_me).is_some_and(|i| data(i)["on"] == true);
    (on(true), on(false))
}

/// One person's daily summaries (`kinds::INSIGHT`); the newest of a day counts.
pub fn insight_days(items: &[SharedItem], by_me: bool) -> BTreeMap<NaiveDate, insights::Day> {
    let mut out = BTreeMap::new();
    for v in items.iter().filter(|i| i.by_me == by_me).map(data) {
        let Some(day) = v["day"].as_i64().and_then(TimeDelta::try_days).and_then(|d| NaiveDate::default().checked_add_signed(d)) else { continue };
        let valence = v["v"].as_i64().unwrap_or(0).clamp(-100, 100) as i32;
        let top = v["top"].as_str().and_then(insights::Feeling::of);
        out.insert(day, insights::Day { valence, top, messages: v["n"].as_u64().unwrap_or(0) as usize });
    }
    out
}

/// What is to be shared now: today's and yesterday's summary, each only if it changed.
pub fn to_share(mine: &BTreeMap<NaiveDate, insights::Day>, sent: &[SharedItem], today: NaiveDate) -> Vec<Value> {
    let sent = insight_days(sent, true);
    [today.pred_opt().unwrap_or(today), today]
        .iter()
        .filter_map(|day| {
            let d = mine.get(day)?;
            (sent.get(day) != Some(d)).then(|| json!({ "day": day_number(*day), "v": d.valence, "top": d.top.map_or("", |f| f.id()), "n": d.messages }))
        })
        .collect()
}

/// The data of each shared item this tab makes, as `api::kinds` names it.
pub fn make(kind: &str, day: NaiveDate, value: &str) -> Value {
    match kind {
        kinds::MOOD => json!({ "day": day_number(day), "mood": value }),
        kinds::SINCE => json!({ "date": day.to_string() }),
        kinds::DATE_REMOVED | kinds::LETTER_OPENED | kinds::BUCKET_GONE => json!({ "of": value }),
        kinds::BUCKET => json!({ "text": value }),
        _ => json!({}),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn date(s: &str) -> NaiveDate {
        s.parse().unwrap()
    }
    fn item(id: &str, at: Millis, by_me: bool, v: Value) -> SharedItem {
        SharedItem { id: id.into(), at, by_me, kind: String::new(), data: v.to_string() }
    }

    #[test]
    fn the_counter_counts_and_says_it_in_words() {
        let today = date("2026-12-22");
        assert_eq!(connected(date("2025-09-22"), today), (456, "1 year 3 months".into()));
        assert_eq!(connected(date("2026-12-10"), today), (12, "12 days".into()));
        assert_eq!(connected(date("2026-12-21"), today), (1, "1 day".into()));
        assert_eq!(connected(today, today), (0, "0 days".into()));
        assert_eq!(connected(date("2027-03-01"), today), (0, "0 days".into()));
        assert_eq!(connected(date("2026-01-31"), date("2026-03-01")).1, "1 month");
        let items = [item("a", 1, true, json!({"date": "2020-01-01"})), item("b", 2, false, json!({"date": "2021-05-05"})), item("c", 3, true, json!({"date": "soon"}))];
        assert_eq!(since(&items), Some(date("2021-05-05")));
        assert_eq!(since(&[]), None);
    }

    #[test]
    fn countdowns() {
        let today = date("2026-12-22");
        let say = |d: &str, yearly| countdown(date(d), yearly, today);
        assert_eq!(say("2026-12-22", false), "Today!");
        assert_eq!(say("2026-12-23", false), "Tomorrow");
        assert_eq!(say("2027-02-14", false), "54 days to go");
        assert_eq!(say("2023-02-14", true), "54 days to go");
        assert_eq!(say("2024-09-22", false), "2 years 3 months ago");
        assert_eq!(say("2026-12-17", false), "5 days ago");
        // 29 February comes on the 28th in other years, and on the 29th again in a leap year.
        assert_eq!(countdown(date("2024-02-29"), true, date("2027-02-28")), "Today!");
        assert_eq!(countdown(date("2024-02-29"), true, date("2028-02-28")), "Tomorrow");
    }

    #[test]
    fn dates_put_the_next_first_and_past_ones_last() {
        let today = date("2026-12-22");
        let d = |id: &str, on: &str, yearly| item(id, 1, true, json!({"title": id, "date": on, "yearly": yearly}));
        let items = [d("old", "2020-01-01", false), d("far", "2027-06-01", false), d("birthday", "1998-01-05", true), d("recent", "2026-12-01", false), d("gone", "2026-12-25", false), item("bad", 1, true, json!({"title": "x"}))];
        let removed = [item("r", 2, false, json!({"of": "gone"}))];
        let got: Vec<String> = dates(&items, &removed, today).into_iter().map(|d| d.title).collect();
        assert_eq!(got, ["birthday", "far", "recent", "old"]);
        let long = item("l", 1, true, json!({"title": "x".repeat(99), "date": "2027-01-01"}));
        assert_eq!(dates(&[long], &[], today)[0].title.len(), TITLE_MAX);
    }

    #[test]
    fn answers_and_picks_stay_hidden_until_both_are_there() {
        let theirs = item("a", 1, false, json!({"day": 10, "q": 1, "text": "tea", "pick": 1}));
        let mine = item("b", 2, true, json!({"day": 10, "q": 1, "text": "coffee", "pick": 0}));
        let only = [theirs.clone()];
        assert_eq!(answers(&only, 10), Pair::default());
        assert!(they_answered(&only, 10) && !they_answered(&only, 11) && they_picked(&only, 10));
        assert_eq!(picks(&only, 10), (None, None));
        let both = [theirs, mine];
        assert_eq!(answers(&both, 10), Pair { mine: Some("coffee".into()), theirs: Some("tea".into()) });
        assert_eq!(picks(&both, 10), (Some(0), Some(1)));
        assert_eq!(answers(&both, 9), Pair::default());
    }

    #[test]
    fn the_list_ticks_unticks_and_removes() {
        let w = |id: &str| item(id, 1, true, json!({"text": id}));
        let tick = |of: &str, done| item("t", 2, false, json!({"of": of, "done": done}));
        let got = wishes(&[w("a"), w("b"), w("c"), w("d")], &[tick("a", true), tick("b", true), tick("b", false)], &[item("g", 3, true, json!({"of": "c"}))]);
        let got: Vec<(&str, bool)> = got.iter().map(|w| (w.text.as_str(), w.done)).collect();
        assert_eq!(got, [("b", false), ("d", false), ("a", true)]);
    }

    #[test]
    fn letters_open_on_their_day_and_tell_when_read() {
        let l = |id: &str, by_me, opens: &str| item(id, 1, by_me, json!({"text": "hi", "opens": opens}));
        let notes = [item("n", 50, false, json!({"of": "mine"})), item("o", 60, false, json!({"of": "theirs"}))];
        let got = letters(&[l("mine", true, "2027-01-02"), l("theirs", false, "2027-01-01"), l("bad", true, "never")], &notes);
        assert_eq!(got.iter().map(|l| (l.id.as_str(), l.opened)).collect::<Vec<_>>(), [("theirs", None), ("mine", Some(50))]);
        assert!(!got[0].ready(date("2026-12-31")) && got[0].ready(date("2027-01-01")));
    }

    #[test]
    fn the_five_moods_read_their_own_face_and_the_old_ones() {
        for mood in DayMood::ALL {
            assert_eq!(DayMood::of(mood.emoji()), Some(mood));
        }
        for (emoji, mood) in [("😍", DayMood::Great), ("😌", DayMood::Good), ("🥱", DayMood::Okay), ("😰", DayMood::Low), ("🤒", DayMood::Low), ("😠", DayMood::Upset)] {
            assert_eq!(DayMood::of(emoji), Some(mood), "{emoji}");
        }
        assert_eq!(DayMood::of("x"), None);
        let today = date("2026-12-22");
        let n = day_number(today);
        let m = |by_me, day: i64, e: &str| item("m", 1, by_me, json!({"day": day, "mood": e}));
        let items = [m(true, n - 2, "😊"), m(true, n, "😔"), m(true, n, "😄"), m(false, n, "😤"), m(true, n - 9, "😊"), m(true, n + 1, "😊")];
        assert_eq!(moods(&items, true, today, 3), [Some(DayMood::Good), None, Some(DayMood::Great)]);
        assert_eq!(moods(&items, false, today, 2), [None, Some(DayMood::Upset)]);
    }

    #[test]
    fn insights_go_out_only_when_they_changed() {
        let on = |by_me, on| item("s", 1, by_me, json!({"on": on}));
        assert_eq!(insights_on(&[on(true, true), on(false, true), on(true, false)]), (false, true));
        let today = date("2026-12-22");
        let yesterday = date("2026-12-21");
        let day = insights::Day { valence: 40, top: Some(insights::Feeling::Warm), messages: 3 };
        let mine = BTreeMap::from([(today, day), (yesterday, day), (date("2026-12-20"), day)]);
        let first = to_share(&mine, &[], today);
        assert_eq!(first.len(), 2);
        let sent: Vec<SharedItem> = first.into_iter().map(|v| item("i", 1, true, v)).collect();
        assert_eq!(to_share(&mine, &sent, today), Vec::<Value>::new());
        assert_eq!(insight_days(&sent, true)[&today], day);
        let more = BTreeMap::from([(today, insights::Day { messages: 4, ..day })]);
        assert_eq!(to_share(&more, &sent, today).len(), 1);
    }

    #[test]
    fn a_day_starts_in_that_day() {
        for d in ["2026-01-01", "2026-03-29", "2026-12-22"] {
            assert_eq!(day_of(day_start(date(d))), date(d));
            assert_eq!(day_of(day_start(date(d)) - 1), date(d).pred_opt().unwrap());
        }
    }
}
