//! The Shared tab: days connected, today's question, moods, dates, photos, the list, this or that.

use std::cell::Cell;
use std::collections::BTreeMap;

use chrono::{Datelike, NaiveDate};
use min_ui::prelude::*;

use crate::ui::signal::Signal;
use serde_json::{json, Value};

use crate::api::{kinds, ChatStatus, Message, SharedItem};
use crate::theme::{self, Palette};
use crate::together::{self, insights, questions, DayMood};
use crate::ui::kit::{self, icons};
use crate::ui::media::Media;
use crate::ui::{self, Page, Sol};

/// Photos shown before "See all".
const FIRST_PHOTOS: usize = 9;

pub struct SharedPage {
    /// Where each of the pages is scrolled to.
    offsets: [Signal<f32>; 6],
    answering: Signal<bool>,
    reading: Signal<bool>,
    answer: Signal<String>,
    picking_since: Signal<bool>,
    since_day: Signal<Date>,
    adding: Signal<bool>,
    title: Signal<String>,
    date: Signal<Date>,
    yearly: Signal<bool>,
    wish: Signal<String>,
    all_photos: Signal<bool>,
    media: Media,
    /// How this person's last seven days felt; read off the window's thread.
    my_days: Signal<BTreeMap<NaiveDate, insights::Day>>,
    /// The store version and day `my_days` was read at.
    read_at: Cell<Option<(u64, NaiveDate)>>,
}

/// What every one of these pages starts from.
struct Now {
    today: NaiveDate,
    status: Option<ChatStatus>,
}

impl Now {
    /// Whether things can be shared now.
    fn can(&self) -> bool {
        self.status.as_ref().is_some_and(|s| s.blocked.is_none())
    }
    /// The contact's name, for the middle or the start of a sentence.
    fn name(&self) -> String {
        self.status.as_ref().map_or_else(|| "Your contact".into(), |s| s.name.clone())
    }
}

/// "Your contact" in the middle of a sentence.
fn mid(name: &str) -> String {
    if name == "Your contact" { "your contact".into() } else { name.into() }
}

pub(super) fn today(sol: &Sol) -> NaiveDate {
    together::day_of(sol.parts.clock.now())
}

pub(super) fn items(sol: &Sol, kind: &str) -> Vec<SharedItem> {
    sol.store().and_then(|s| s.shared(kind)).unwrap_or_default()
}

/// Sends one shared item. False, with a short message, when it could not be kept for sending.
pub(super) fn share(sol: &Sol, kind: &str, data: Value) -> bool {
    match sol.chat().and_then(|c| c.share(kind, data)) {
        Ok(_) => true,
        Err(e) => {
            toast(e.to_string());
            false
        }
    }
}

/// Why nothing can be shared, when that is so.
pub(super) fn why_not(status: Option<&ChatStatus>) -> Option<View> {
    let why = status?.blocked.as_ref()?;
    Some(text(why.to_string()).color(theme::now().warn))
}

fn to_date(d: NaiveDate) -> Date {
    Date::new(d.year(), d.month(), d.day())
}

pub(super) fn to_day(d: Date) -> NaiveDate {
    NaiveDate::from_ymd_opt(d.year, d.month, d.day).unwrap_or_default()
}

/// "3 March 2026"
fn long_day(d: NaiveDate) -> String {
    d.format("%-d %B %Y").to_string()
}

/// "3 Mar 2026"
pub(super) fn short_day(d: NaiveDate) -> String {
    d.format("%-d %b %Y").to_string()
}

/// A calendar with buttons to leap a year, for days long ago.
pub(super) fn date_chooser(day: &Signal<Date>) -> View {
    let leap = |by: i32, words: &str| {
        let day = day.clone();
        button(words).ghost().on_click(move || {
            let d = day.get();
            day.set(Date::new(d.year + by, d.month, d.day));
        })
    };
    col((row((leap(-1, "Year before"), spacer(), leap(1, "Year after"))), date_picker(day))).gap(4.0)
}

impl SharedPage {
    pub fn new(sol: &Sol) -> Self {
        let now = to_date(today(sol));
        SharedPage {
            offsets: std::array::from_fn(|_| Signal::new(0.0)),
            answering: Signal::new(false),
            reading: Signal::new(false),
            answer: Signal::new(String::new()),
            picking_since: Signal::new(false),
            since_day: Signal::new(now),
            adding: Signal::new(false),
            title: Signal::new(String::new()),
            date: Signal::new(now),
            yearly: Signal::new(true),
            wish: Signal::new(String::new()),
            all_photos: Signal::new(false),
            media: Media::new(sol),
            my_days: Signal::new(BTreeMap::new()),
            read_at: Cell::new(None),
        }
    }

    /// `page`: `Shared` or one of the pages below it (not `Letters`).
    pub fn view(&self, sol: &Sol, page: Page) -> View {
        let now = Now { today: today(sol), status: sol.chat().ok().map(|c| c.status()) };
        self.read_moods(sol, now.today);
        let (slot, name, inside) = match page {
            Page::Dates => (1, "Dates", self.dates(sol, &now)),
            Page::Photos => (2, "Photos", self.photos(sol)),
            Page::Bucket => (3, "Shared list", self.list(sol, &now)),
            Page::ThisOrThat => (4, "This or that", self.this_or_that(sol, &now)),
            Page::Moods => (5, "Moods", self.moods(sol, &now)),
            _ => (0, "Shared", self.hub(sol, &now)),
        };
        let note = why_not(now.status.as_ref());
        let body = ui::page(sol, &self.offsets[slot], name, (note, inside));
        match self.media.over(sol) {
            Some(over) => stack((body, over)).grow(),
            None => body,
        }
    }

    /// Reads this person's own texts of the last week (only while insights are on), and shares the
    /// daily summary of today and yesterday while both have them on and it changed.
    fn read_moods(&self, sol: &Sol, today: NaiveDate) {
        let (Ok(store), Ok(chat)) = (sol.store(), sol.chat()) else { return };
        let key = (store.version(), today);
        if self.read_at.replace(Some(key)) == Some(key) {
            return;
        }
        let (mine_on, theirs_on) = together::insights_on(&items(sol, kinds::INSIGHTS_ON));
        if !mine_on {
            return;
        }
        let out = self.my_days.clone();
        background(
            move || {
                let mut days = BTreeMap::new();
                for day in (0..7).filter_map(|ago| today.checked_sub_days(chrono::Days::new(ago))) {
                    let next = day.succ_opt().unwrap_or(day);
                    let texts = store.texts(together::day_start(day), together::day_start(next)).unwrap_or_default();
                    let texts: Vec<String> = texts.iter().map(|t| together::cut(t, together::READ_MAX).to_string()).collect();
                    if let Some(sum) = insights::summarize(&texts) {
                        days.insert(day, sum);
                    }
                }
                if theirs_on && chat.status().blocked.is_none() {
                    let sent = store.shared(kinds::INSIGHT).unwrap_or_default();
                    for data in together::to_share(&days, &sent, today) {
                        // Not sent now: it is tried again at the next change.
                        let _ = chat.share(kinds::INSIGHT, data);
                    }
                }
                days
            },
            move |days| out.set(days),
        );
    }

    // ------------------------------------------------ the first page

    fn hub(&self, sol: &Sol, now: &Now) -> View {
        col((self.counter(sol, now), self.question(sol, now), self.faces(sol, now), self.tiles(sol, now))).gap(20.0)
    }

    /// The days connected, under a small crown. A click sets the day they are counted from.
    fn counter(&self, sol: &Sol, now: &Now) -> View {
        let p = theme::now();
        let since = together::since(&items(sol, kinds::SINCE));
        let crown = canvas(move |c| c.path("M3 22L6 5 15 15 23 2 31 15 40 5 43 22Z", Color::hex(0xF2A33C))).width(46.0).height(24.0);
        let line = canvas(move |c| {
            c.line((2.0, 5.0), (150.0, 2.0), 3.0, p.accent);
            c.line((12.0, 11.0), (132.0, 9.0), 3.0, p.accent);
        })
        .width(160.0)
        .height(14.0);
        let words = match since {
            Some(day) => {
                let (days, long) = together::connected(day, now.today);
                col((
                    row((text(days.to_string()).size(72.0).bold(), crown)).gap(8.0),
                    line,
                    heading(if days == 1 { "day connected" } else { "days connected" }),
                    text(format!("since {} · {long}", long_day(day))).muted(),
                ))
            }
            None => col((row((heading("Shared days"), crown)).gap(8.0), line, text(if now.can() { "Tap to set the day it began." } else { "The day it began is not set yet." }).muted())),
        };
        let words = words.gap(4.0);
        let head = if now.can() {
            let (open, day, start) = (self.picking_since.clone(), self.since_day.clone(), to_date(since.unwrap_or(now.today)));
            words.on_click(move || {
                day.set(start);
                open.set(true);
            })
        } else {
            words
        };
        let (sol, day, open, close) = (sol.clone(), self.since_day.clone(), self.picking_since.clone(), self.picking_since.clone());
        let picker = dialog(
            &self.picking_since,
            col((
                heading("The day it began"),
                date_chooser(&self.since_day),
                row((
                    button("Cancel").ghost().on_click(move || close.set(false)),
                    spacer(),
                    button("Set this day").primary().on_click(move || {
                        if share(&sol, kinds::SINCE, together::make(kinds::SINCE, to_day(day.get()), "")) {
                            open.set(false);
                        }
                    }),
                )),
            ))
            .gap(10.0),
        );
        col((head, picker))
    }

    /// Today's question. Answers stay hidden until both have answered.
    fn question(&self, sol: &Sol, now: &Now) -> View {
        let (number, question) = questions::question(now.today);
        let day = together::day_number(now.today);
        let answered = items(sol, kinds::ANSWER);
        let pair = together::answers(&answered, day);
        let theirs_there = together::they_answered(&answered, day);
        let name = mid(&now.name());
        let status = match (&pair.mine, theirs_there) {
            (None, true) => format!("{} answered. Answer yours to see it.", now.name()),
            (None, false) => format!("Answer, then see what {name} said."),
            (Some(_), false) => format!("Waiting for {name}'s answer."),
            (Some(_), true) => "You both answered.".into(),
        };
        let action = match pair.mine {
            None => {
                let open = self.answering.clone();
                button("Answer").primary().disabled(!now.can()).on_click(move || open.set(true))
            }
            Some(_) => {
                let open = self.reading.clone();
                button("Read").primary().on_click(move || open.set(true))
            }
        };
        let length = self.answer.with(|a| a.chars().count());
        let (sol, draft, open, then_read, close) = (sol.clone(), self.answer.clone(), self.answering.clone(), self.reading.clone(), self.answering.clone());
        let writing = dialog(
            &self.answering,
            col((
                heading(question),
                text(if theirs_there { format!("{} answered. Share yours to see it.", now.name()) } else { format!("{} sees it once they have answered too.", now.name()) }).muted(),
                editor(&self.answer, "Your answer").height(120.0),
                text(format!("{length} of {}", together::ANSWER_MAX)).size(12.0).color(if length > together::ANSWER_MAX { theme::now().danger } else { theme::now().muted }),
                button("Share my answer").primary().disabled(!now.can() || length > together::ANSWER_MAX || self.answer.with(|a| a.trim().is_empty())).on_click(move || {
                    let words = draft.get().trim().to_string();
                    if share(&sol, kinds::ANSWER, json!({ "day": day, "q": number, "text": words })) {
                        draft.set(String::new());
                        open.set(false);
                        then_read.set(theirs_there);
                    }
                }),
                button("Not now").ghost().on_click(move || close.set(false)),
            ))
            .gap(10.0),
        );
        let close = self.reading.clone();
        let read = pair.mine.map(|mine| {
            let theirs = match pair.theirs {
                Some(t) => col((text(now.name()).bold().color(theme::now().link), text(t))).gap(2.0),
                None => col(text(format!("Waiting for {name}'s answer.")).muted()),
            };
            dialog(
                &self.reading,
                col((
                    heading(question),
                    col((text("You").bold().color(theme::now().link), text(mine))).gap(2.0),
                    theirs,
                    button("Close").primary().on_click(move || close.set(false)),
                ))
                .gap(12.0),
            )
        });
        col((card((label("Today's question"), heading(question), text(status).muted(), action)).gap(10.0), writing, read))
    }

    /// Five faces for how today is; never scored.
    fn faces(&self, sol: &Sol, now: &Now) -> View {
        let shared = items(sol, kinds::MOOD);
        let mine = together::moods(&shared, true, now.today, 1)[0];
        let theirs = together::moods(&shared, false, now.today, 1)[0];
        let can = now.can();
        let faces = each(DayMood::ALL, |mood| {
            let p = theme::now();
            let chosen = mine == Some(mood);
            let drawn = canvas(move |c| face(c, mood, chosen, &p)).height(56.0).alt(mood.label());
            let (sol, today) = (sol.clone(), now.today);
            // The click goes on a box around it: Min gives a canvas none of its own.
            let drawn = col(drawn).disabled(!can).on_click(move || {
                share(&sol, kinds::MOOD, together::make(kinds::MOOD, today, mood.emoji()));
            });
            let name = text(mood.label()).size(13.0).center();
            col((drawn, if chosen { name.bold() } else { name })).gap(4.0)
        });
        col((
            heading("How are you today?"),
            theirs.map(|m| text(format!("{} feels {}", now.name(), m.label().to_lowercase())).muted()),
            grid(5, faces).gap(4.0),
        ))
        .gap(8.0)
    }

    /// The other pages, each with a line on how it stands.
    fn tiles(&self, sol: &Sol, now: &Now) -> View {
        let today = now.today;
        let dates = together::dates(&items(sol, kinds::DATE), &items(sol, kinds::DATE_REMOVED), today);
        let dates_line = match dates.first() {
            None => "Add the days that matter".into(),
            Some(d) => match together::countdown(d.date, d.yearly, today).as_str() {
                "Today!" => format!("{} today!", d.title),
                "Tomorrow" => format!("{} tomorrow", d.title),
                left => left.strip_suffix(" to go").map_or_else(|| d.title.clone(), |n| format!("{} in {n}", d.title)),
            },
        };
        let photos = sol.store().and_then(|s| s.photos()).map_or(0, |p| p.len());
        let photos_line = if photos == 0 { "None yet".into() } else { format!("{photos} kept private") };
        let letters = together::letters(&items(sol, kinds::LETTER), &items(sol, kinds::LETTER_OPENED));
        let letters_line = letters_line(&letters, today);
        let wishes = wishes(sol);
        let list_line = if wishes.is_empty() { "Dream up a few".into() } else { format!("{} of {} done", wishes.iter().filter(|w| w.done).count(), wishes.len()) };
        let day = together::day_number(today);
        let picked = items(sol, kinds::THIS_OR_THAT);
        let (mine, theirs) = together::picks(&picked, day);
        let [a, b] = questions::choice(today).1;
        let choice_line = match (mine, theirs) {
            (None, _) if together::they_picked(&picked, day) => "1 waiting for you".into(),
            (None, _) => format!("{a} or {b}?"),
            (Some(_), None) => format!("Waiting for {}", mid(&now.name())),
            (Some(m), Some(t)) if m == t => "You matched today".into(),
            _ => "You differ today".into(),
        };
        let tile = |page: Page, path: &str, hue: u32, name: &str, line: String| {
            let sol = sol.clone();
            kit::entry(path, kit::hue(hue), name, &line, None).on_click(move || sol.go(page))
        };
        col((
            kit::group(vec![
                tile(Page::Dates, icons::CALENDAR, 2, "Dates", kit::clip(&dates_line, 34)),
                tile(Page::Photos, icons::PHOTO, 1, "Photos", photos_line),
                tile(Page::Letters, icons::LETTER, 0, "Letters", letters_line),
            ]),
            kit::group(vec![
                tile(Page::Bucket, icons::LIST, 5, "Shared list", list_line),
                tile(Page::ThisOrThat, icons::CHOICE, 3, "This or that", kit::clip(&choice_line, 34)),
                tile(Page::Moods, icons::MOOD, 4, "Moods", "The last 30 days".into()),
            ]),
        ))
        .gap(12.0)
    }

    // ------------------------------------------------ dates

    fn dates(&self, sol: &Sol, now: &Now) -> View {
        let can = now.can();
        let dates = together::dates(&items(sol, kinds::DATE), &items(sol, kinds::DATE_REMOVED), now.today);
        let empty = dates.is_empty().then(|| text("Birthdays, trips, deadlines: add the days that matter to you both.").muted());
        let rows = each(dates, |d| {
            let (sol, id, today) = (sol.clone(), d.id.clone(), now.today);
            let remove = button("Remove").ghost().disabled(!can).on_click(move || {
                share(&sol, kinds::DATE_REMOVED, together::make(kinds::DATE_REMOVED, today, &id));
            });
            let when = format!("{}{}", short_day(d.date), if d.yearly { " · every year" } else { "" });
            let words = col((text(d.title).bold(), text(together::countdown(d.date, d.yearly, now.today)).color(theme::now().good), text(when).size(13.0).muted())).gap(2.0).grow();
            row((words, remove)).gap(8.0).surface().pad_xy(14.0, 10.0).key(d.id)
        });
        let add = if self.adding.get() {
            let length = self.title.with(|t| t.trim().chars().count());
            let (sol, title, date, yearly, adding, close) = (sol.clone(), self.title.clone(), self.date.clone(), self.yearly.clone(), self.adding.clone(), self.adding.clone());
            card((
                input(&self.title, "What is it? (for example Launch day)"),
                (length > together::TITLE_MAX).then(|| text(format!("At most {} characters.", together::TITLE_MAX)).color(theme::now().danger)),
                date_chooser(&self.date),
                checkbox(&self.yearly, "Every year"),
                row((
                    button("Cancel").ghost().on_click(move || close.set(false)),
                    spacer(),
                    button("Add").primary().disabled(!can || length == 0 || length > together::TITLE_MAX).on_click(move || {
                        let data = json!({ "title": title.get().trim(), "date": to_day(date.get()).to_string(), "yearly": yearly.get() });
                        if share(&sol, kinds::DATE, data) {
                            title.set(String::new());
                            adding.set(false);
                        }
                    }),
                )),
            ))
            .gap(10.0)
        } else {
            let adding = self.adding.clone();
            button("Add a date").primary().disabled(!can).on_click(move || adding.set(true))
        };
        col((empty, rows, add)).gap(10.0)
    }

    // ------------------------------------------------ photos

    /// All chat photos, newest first, three to a row.
    fn photos(&self, sol: &Sol) -> View {
        let photos: Vec<Message> = sol.store().and_then(|s| s.photos()).unwrap_or_default();
        if photos.is_empty() {
            return col(text("Photos you send each other in the chat gather here: your private album.").muted());
        }
        let count = photos.len();
        let all = self.all_photos.get();
        let thumbs = each(photos.iter().take(if all { count } else { FIRST_PHOTOS }), |m| self.media.thumbnail(sol, m));
        let more = (count > FIRST_PHOTOS).then(|| {
            let all_photos = self.all_photos.clone();
            button(if all { "Show fewer".to_string() } else { format!("See all {count}") }).on_click(move || all_photos.toggle())
        });
        col((text(if count == 1 { "1 photo".to_string() } else { format!("{count} photos") }).muted(), grid(3, thumbs).gap(6.0), more)).gap(10.0)
    }

    // ------------------------------------------------ the list

    fn list(&self, sol: &Sol, now: &Now) -> View {
        let can = now.can();
        let wishes = wishes(sol);
        let head = if wishes.is_empty() {
            text("Trips, food to try, things to build: dream them up together.").muted()
        } else {
            text(format!("{} of {} done", wishes.iter().filter(|w| w.done).count(), wishes.len())).muted()
        };
        let rows = each(wishes, |w| {
            let p = theme::now();
            let done = w.done;
            let (toggle, id) = (sol.clone(), w.id.clone());
            let drawn = canvas(move |c| {
                c.circle(14.0, 14.0, 13.0, if done { p.good } else { p.muted });
                if done {
                    c.polyline(&[(8.0, 14.0), (12.5, 18.5), (20.5, 10.0)], 2.5, p.base);
                } else {
                    c.circle(14.0, 14.0, 11.0, p.base);
                }
            })
            .width(28.0)
            .height(28.0);
            let said = format!("{} {}", if done { "Not done:" } else { "Done:" }, w.text);
            let tick = col(drawn).alt(&said).disabled(!can).on_click(move || {
                share(&toggle, kinds::BUCKET_DONE, json!({ "of": id, "done": !done }));
            });
            let (gone, id, today) = (sol.clone(), w.id.clone(), now.today);
            let remove = button("Remove").ghost().disabled(!can).on_click(move || {
                share(&gone, kinds::BUCKET_GONE, together::make(kinds::BUCKET_GONE, today, &id));
            });
            let words = text(w.text.clone()).grow();
            row((tick, if done { words.muted() } else { words }, remove)).gap(10.0).surface().pad_xy(12.0, 8.0).key(w.id)
        });
        let length = self.wish.with(|t| t.trim().chars().count());
        let ready = can && length > 0 && length <= together::WISH_MAX;
        let add = {
            let (sol, wish, today) = (sol.clone(), self.wish.clone(), now.today);
            move || {
                let words = wish.get().trim().to_string();
                if ready && share(&sol, kinds::BUCKET, together::make(kinds::BUCKET, today, &words)) {
                    wish.set(String::new());
                }
            }
        };
        let entry = row((input(&self.wish, "Add something to do").on_submit(add.clone()).grow(), button("Add").primary().disabled(!ready).on_click(add))).gap(8.0);
        let long = (length > together::WISH_MAX).then(|| text(format!("At most {} characters.", together::WISH_MAX)).color(theme::now().danger));
        col((head, rows, entry, long)).gap(10.0)
    }

    // ------------------------------------------------ this or that

    fn this_or_that(&self, sol: &Sol, now: &Now) -> View {
        let (number, options) = questions::choice(now.today);
        let day = together::day_number(now.today);
        let picked = items(sol, kinds::THIS_OR_THAT);
        let (mine, theirs) = together::picks(&picked, day);
        let name = now.name();
        let choice = |i: usize| {
            let sol = sol.clone();
            let b = button(options[i]).disabled(!now.can() || mine.is_some()).on_click(move || {
                share(&sol, kinds::THIS_OR_THAT, json!({ "day": day, "q": number, "pick": i }));
            });
            let b = if mine == Some(i) { b.primary() } else { b };
            let yours = (mine == Some(i)).then(|| text("Your pick").size(12.0).center());
            let their = (theirs == Some(i)).then(|| text(format!("{name}'s pick")).size(12.0).center().color(theme::now().good));
            col((b, yours, their)).gap(4.0).grow()
        };
        let said = match (mine, theirs) {
            (None, _) if together::they_picked(&picked, day) => format!("{name} picked. Your turn!"),
            (None, _) => format!("Pick one: you see what {} picked once you both have.", mid(&name)),
            (Some(_), None) => format!("Waiting for {} to pick.", mid(&name)),
            (Some(m), Some(t)) if m == t => "You matched!".into(),
            _ => "You differ today.".into(),
        };
        card((label("Today's pair"), row((choice(0), text("or").muted(), choice(1))).gap(10.0).align(Align::Start), text(said).muted())).gap(12.0)
    }

    // ------------------------------------------------ moods

    fn moods(&self, sol: &Sol, now: &Now) -> View {
        col((self.month(sol, now), self.insights(sol, now))).gap(16.0)
    }

    /// The last 30 days, a bar a day for each: the taller, the better the day.
    fn month(&self, sol: &Sol, now: &Now) -> View {
        let shared = items(sol, kinds::MOOD);
        let p = theme::now();
        let strip = |who: String, by_me: bool| {
            let days = together::moods(&shared, by_me, now.today, 30);
            let marked = days.iter().flatten().count();
            let drawn = canvas(move |c| {
                let step = c.width / days.len() as f32;
                for (i, day) in days.iter().enumerate() {
                    let x = i as f32 * step;
                    match day {
                        Some(mood) => {
                            let h = 40.0 - 8.0 * *mood as u8 as f32;
                            c.rect(x + 1.0, 42.0 - h, (step - 2.0).max(1.0), h, 3.0, mood_colour(*mood, &p));
                        }
                        None => c.circle(x + step / 2.0, 40.0, 2.0, p.line),
                    }
                }
            })
            .height(44.0)
            .alt(&format!("{who}: {marked} of the last 30 days marked"));
            col((text(who).size(13.0).bold().muted(), drawn)).gap(2.0)
        };
        let legend = each(DayMood::ALL, |mood| {
            // A small bar as tall as in the strips, so that it reads without the colours too.
            let h = 16.0 - 3.0 * mood as u8 as f32;
            let dot = canvas(move |c| c.rect(1.0, 16.0 - h, 6.0, h, 2.0, mood_colour(mood, &p))).width(8.0).height(16.0);
            row((dot, text(mood.label()).size(12.0))).gap(4.0)
        });
        card((heading("How you have both been"), strip("You".into(), true), strip(now.name(), false), grid(3, legend).gap(4.0))).gap(10.0)
    }

    /// A week of how the sent words have felt, shown only while both have it switched on.
    fn insights(&self, sol: &Sol, now: &Now) -> View {
        let (mine_on, theirs_on) = together::insights_on(&items(sol, kinds::INSIGHTS_ON));
        let switch = |on: bool, words: String| {
            let sol = sol.clone();
            button(words).disabled(!now.can()).on_click(move || {
                share(&sol, kinds::INSIGHTS_ON, json!({ "on": on }));
            })
        };
        let name = now.name();
        let body = if !mine_on {
            let words = if theirs_on { format!("Turn on ({} has)", mid(&name)) } else { "Turn on".into() };
            col((
                text("See how you have both been feeling this week, from the words you each send. Your device reads only your own messages, right here. Only a one-line daily summary is shared, and only while you both have this on. No scores, no judging.").muted(),
                switch(true, words).primary(),
            ))
        } else if !theirs_on {
            col((
                text(format!("You're in. Waiting for {} to turn it on too. Until then, nothing is shared.", mid(&name))).muted(),
                switch(false, "Turn off".into()).ghost(),
            ))
        } else {
            let p = theme::now();
            let week: Vec<NaiveDate> = (0..7).rev().filter_map(|ago| now.today.checked_sub_days(chrono::Days::new(ago))).collect();
            let mine = self.my_days.get();
            let theirs = together::insight_days(&items(sol, kinds::INSIGHT), false);
            let legend = |who: &str, colour: Color, days: &BTreeMap<NaiveDate, insights::Day>| {
                let said = mostly(&week, days).map_or_else(|| "not enough yet".to_string(), |f| format!("mostly {}", f.label()));
                let dot = canvas(move |c| c.circle(5.0, 9.0, 5.0, colour)).width(10.0).height(18.0);
                row((dot, text(format!("{who}: {said}")).grow())).gap(8.0)
            };
            let legends = col((legend("You", p.link, &mine), legend(&name, p.good, &theirs))).gap(4.0);
            col((
                chart(week.clone(), mine, theirs, p),
                legends,
                text("A weather report, not a judge: words don't always say how someone feels. Ask each other.").size(12.0).muted(),
                switch(false, "Turn off".into()).ghost(),
            ))
        };
        card((heading("Mood insights"), body.gap(10.0))).gap(10.0)
    }
}

fn wishes(sol: &Sol) -> Vec<together::Wish> {
    together::wishes(&items(sol, kinds::BUCKET), &items(sol, kinds::BUCKET_DONE), &items(sol, kinds::BUCKET_GONE))
}

/// How the letters stand, for their tile.
pub(super) fn letters_line(letters: &[together::Letter], today: NaiveDate) -> String {
    let waiting: Vec<&together::Letter> = letters.iter().filter(|l| !l.by_me && l.opened.is_none()).collect();
    let ready = waiting.iter().filter(|l| l.ready(today)).count();
    match waiting.first() {
        _ if ready > 0 => format!("{ready} ready to open"),
        Some(first) => format!("{} sealed, next {}", waiting.len(), first.opens.format("%-d %B")),
        None if letters.is_empty() => "Write one for later".into(),
        None => "All opened".into(),
    }
}

/// The strongest feeling on most days of the week.
fn mostly(week: &[NaiveDate], days: &BTreeMap<NaiveDate, insights::Day>) -> Option<insights::Feeling> {
    let mut count: BTreeMap<insights::Feeling, usize> = BTreeMap::new();
    for f in week.iter().filter_map(|d| days.get(d)?.top) {
        *count.entry(f).or_insert(0) += 1;
    }
    count.into_iter().max_by_key(|(f, n)| (*n, std::cmp::Reverse(*f))).map(|x| x.0)
}

fn mood_colour(mood: DayMood, p: &Palette) -> Color {
    match mood {
        DayMood::Great => p.warn,
        DayMood::Good => p.good,
        DayMood::Okay => p.muted,
        DayMood::Low => p.link,
        DayMood::Upset => p.danger,
    }
}

/// One face, drawn on a grid of 32 units in the middle of the canvas.
fn face(c: &mut Canvas, mood: DayMood, chosen: bool, p: &Palette) {
    let middle = c.width / 2.0;
    let at = move |x: f32, y: f32| (middle + (x - 16.0) * 1.5, 28.0 + (y - 16.0) * 1.5);
    let (ground, ink) = if chosen { (p.accent, p.on_accent) } else { (p.line, p.text) };
    c.circle(middle, 28.0, 26.0, ground);
    // A bend from `a` to `d`, pulled towards `b` and `c`.
    let bend = |a: (f32, f32), b: (f32, f32), c: (f32, f32), d: (f32, f32)| {
        let [a, b, c, d] = [a, b, c, d].map(|q| at(q.0, q.1));
        format!("M{} {}C{} {} {} {} {} {}", a.0, a.1, b.0, b.1, c.0, c.1, d.0, d.1)
    };
    let line = |c: &mut Canvas, a: (f32, f32), b: (f32, f32)| c.line(at(a.0, a.1), at(b.0, b.1), 2.5, ink);
    let eyes = |c: &mut Canvas| {
        line(c, (10.5, 12.0), (10.5, 14.0));
        line(c, (21.5, 12.0), (21.5, 14.0));
    };
    match mood {
        DayMood::Great => {
            c.stroke(&bend((8.0, 14.0), (9.0, 11.0), (13.0, 11.0), (14.0, 14.0)), 2.5, ink);
            c.stroke(&bend((18.0, 14.0), (19.0, 11.0), (23.0, 11.0), (24.0, 14.0)), 2.5, ink);
            c.path(&(bend((9.0, 20.0), (12.0, 28.0), (20.0, 28.0), (23.0, 20.0)) + "Z"), ink);
        }
        DayMood::Good => {
            eyes(c);
            c.stroke(&bend((10.0, 20.0), (13.0, 25.0), (19.0, 25.0), (22.0, 20.0)), 2.5, ink);
        }
        DayMood::Okay => {
            eyes(c);
            line(c, (11.0, 22.0), (21.0, 22.0));
        }
        DayMood::Low => {
            eyes(c);
            c.stroke(&bend((10.0, 24.0), (13.0, 19.0), (19.0, 19.0), (22.0, 24.0)), 2.5, ink);
        }
        DayMood::Upset => {
            line(c, (8.0, 10.0), (14.0, 13.0));
            line(c, (24.0, 10.0), (18.0, 13.0));
            line(c, (11.0, 15.0), (11.0, 16.0));
            line(c, (21.0, 15.0), (21.0, 16.0));
            c.polyline(&[at(10.0, 24.0), at(13.0, 22.0), at(16.0, 24.0), at(19.0, 22.0), at(22.0, 24.0)], 2.5, ink);
        }
    }
}

/// Two smooth lines over seven days, bright at the top, heavy at the bottom, the days underneath.
fn chart(week: Vec<NaiveDate>, mine: BTreeMap<NaiveDate, insights::Day>, theirs: BTreeMap<NaiveDate, insights::Day>, p: Palette) -> View {
    canvas(move |c| {
        let step = c.width / week.len().max(1) as f32;
        let y = |valence: i32| 110.0 * (0.5 - valence as f32 / 200.0 * 0.9);
        c.line((0.0, 55.0), (c.width, 55.0), 1.0, p.line);
        for (series, colour) in [(&theirs, p.good), (&mine, p.link)] {
            let points: Vec<Option<(f32, f32)>> = week.iter().enumerate().map(|(i, d)| series.get(d).map(|s| ((i as f32 + 0.5) * step, y(s.valence)))).collect();
            let known: Vec<(f32, f32)> = points.into_iter().flatten().collect();
            if let Some(first) = known.first() {
                let mut path = format!("M{} {}", first.0, first.1);
                for pair in known.windows(2) {
                    let (a, b) = (pair[0], pair[1]);
                    let half = (a.0 + b.0) / 2.0;
                    path += &format!("C{half} {} {half} {} {} {}", a.1, b.1, b.0, b.1);
                }
                if known.len() > 1 {
                    c.stroke(&path, 3.0, colour);
                }
            }
            for (x, y) in known {
                c.circle(x, y, 5.0, p.base);
                c.circle(x, y, 3.5, colour);
            }
        }
        for (i, day) in week.iter().enumerate() {
            let letter = &day.format("%a").to_string()[..1];
            c.text((i as f32 + 0.5) * step - 4.0, 116.0, 11.0, p.muted, letter);
        }
    })
    .height(132.0)
    .alt("How the last seven days felt, one line for each of you")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::together::Letter;

    fn date(s: &str) -> NaiveDate {
        s.parse().unwrap()
    }

    #[test]
    fn the_letter_tile_says_what_waits() {
        let today = date("2026-12-22");
        let letter = |by_me, opens: &str, opened| Letter { id: String::new(), at: 0, by_me, text: String::new(), opens: date(opens), opened };
        assert_eq!(letters_line(&[], today), "Write one for later");
        assert_eq!(letters_line(&[letter(false, "2027-01-01", None)], today), "1 sealed, next 1 January");
        assert_eq!(letters_line(&[letter(false, "2026-12-01", None), letter(false, "2027-01-01", None)], today), "1 ready to open");
        assert_eq!(letters_line(&[letter(false, "2026-12-01", Some(1)), letter(true, "2027-01-01", None)], today), "All opened");
    }

    #[test]
    fn the_week_says_what_it_mostly_was() {
        use insights::Feeling::{Calm, Joy, Tired};
        let week = [date("2026-12-20"), date("2026-12-21"), date("2026-12-22")];
        let day = |top| insights::Day { valence: 0, top, messages: 1 };
        let days = BTreeMap::from([(week[0], day(Some(Calm))), (week[1], day(Some(Tired))), (week[2], day(Some(Tired))), (date("2026-12-01"), day(Some(Joy)))]);
        assert_eq!(mostly(&week, &days), Some(Tired));
        assert_eq!(mostly(&week, &BTreeMap::new()), None);
        assert_eq!(mid("Your contact"), "your contact");
        assert_eq!(mid("Asha"), "Asha");
    }

    #[test]
    fn every_page_draws_with_things_on_it() {
        let dir = crate::files::test_folder("ui-shared");
        let sol = Sol::new(crate::api::fakes::parts(dir.clone()));
        sol.guard.code.set("482913").unwrap();
        sol.session.create("seven quiet green lamps").unwrap();
        sol.open();
        let today = today(&sol);
        let item = |by_me, kind: &str, data: Value| crate::api::Change::AddShared(SharedItem { id: crate::api::new_uid(), at: sol.parts.clock.now(), by_me, kind: kind.into(), data: data.to_string() });
        let day = together::day_number(today);
        let mut changes = vec![
            item(true, kinds::SINCE, json!({ "date": "2025-03-04" })),
            item(true, kinds::ANSWER, json!({ "day": day, "q": 1, "text": "Tea" })),
            item(false, kinds::ANSWER, json!({ "day": day, "q": 1, "text": "Coffee" })),
            item(false, kinds::MOOD, json!({ "day": day, "mood": "😊" })),
            item(true, kinds::DATE, json!({ "title": "Launch day", "date": "2027-02-01", "yearly": false })),
            item(true, kinds::BUCKET, json!({ "text": "Night train" })),
            item(false, kinds::THIS_OR_THAT, json!({ "day": day, "pick": 1 })),
            item(false, kinds::INSIGHT, json!({ "day": day - 1, "v": 60, "top": "joy", "n": 2 })),
            item(false, kinds::INSIGHT, json!({ "day": day, "v": -20, "top": "tired", "n": 2 })),
        ];
        changes.push(item(true, kinds::INSIGHTS_ON, json!({ "on": true })));
        changes.push(item(false, kinds::INSIGHTS_ON, json!({ "on": true })));
        sol.store().unwrap().commit(changes).unwrap();
        for page in [Page::Shared, Page::Dates, Page::Photos, Page::Bucket, Page::ThisOrThat, Page::Moods] {
            sol.go(page);
            let view = sol.clone();
            let (pixels, ..) = min_ui::App::new("t").size(360.0, 740.0).theme(theme::wear(sol.look.get())).nav(&sol.nav.clone()).render(move || view.view(), 1.0);
            assert!(pixels.iter().collect::<std::collections::HashSet<_>>().len() > 20, "{page:?} is empty");
        }
        std::fs::remove_dir_all(dir).unwrap();
    }
}
