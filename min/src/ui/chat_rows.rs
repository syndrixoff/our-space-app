//! Turns messages into the lines of the conversation, and draws each kind of line.

use std::collections::HashMap;
use std::rc::Rc;

use chrono::NaiveDate;
use min_ui::prelude::*;

use crate::api::{Care, Message, MessageKind, Millis, PetEvent, SharedItem, Uid};
use crate::theme;
use crate::together::day_of;
use crate::ui::chat_format as format;
use crate::ui::kit;
use crate::ui::media::Media;
use crate::ui::{Page, Sol};

#[derive(Debug, Clone, PartialEq)]
pub enum Row {
    Day(NaiveDate),
    Bubble {
        message: Message,
        /// First and last of a run: same person, same day, under 3 minutes apart. The time shows under the last.
        first: bool,
        last: bool,
        /// Whether its time shows above it: the first one, or the first after a pause.
        timed: bool,
        /// Who gave a heart: (this person, the contact).
        hearts: (bool, bool),
    },
    /// The contact cared for the pet: one per day, the newest.
    PetCare { care: Care, pet: String, at: Millis },
}

/// Messages this far apart start a new run.
const RUN: Millis = 3 * 60_000;
/// After a pause this long the time is shown again.
const PAUSE: Millis = 5 * 60_000;

fn together(a: &Message, b: &Message) -> bool {
    a.from_me == b.from_me && b.sent_at - a.sent_at < RUN && day_of(a.sent_at) == day_of(b.sent_at)
}

fn done_to_the_pet(care: Care) -> Option<&'static str> {
    match care {
        Care::Feed => Some("fed"),
        Care::Play => Some("played with"),
        Care::Hug => Some("hugged"),
        Care::Pet => Some("petted"),
        Care::Adopt | Care::Rename => None,
    }
}

/// "Ann fed Mochi".
pub fn care_words(name: &str, care: Care, pet: &str) -> String {
    format!("{name} {} {pet}", done_to_the_pet(care).unwrap_or("looked after"))
}

/// Whose hearts each message has: (mine, theirs). The newest item of each person counts; an empty
/// emoji takes the heart back. `items` oldest first, as the store gives them.
pub fn hearts(items: &[SharedItem]) -> HashMap<Uid, (bool, bool)> {
    let mut all: HashMap<Uid, (bool, bool)> = HashMap::new();
    for item in items {
        let data: serde_json::Value = serde_json::from_str(&item.data).unwrap_or_default();
        let Some(of) = data["of"].as_str() else { continue };
        let on = data["emoji"].as_str().is_some_and(|e| !e.is_empty());
        let entry = all.entry(of.to_string()).or_default();
        if item.by_me {
            entry.0 = on;
        } else {
            entry.1 = on;
        }
    }
    all.retain(|_, h| h.0 || h.1);
    all
}

/// `reactions`: items of `kinds::REACTION`. `messages` are in order; pet events older than the first
/// message are left out.
pub fn rows(messages: &[Message], pet: &[PetEvent], reactions: &[SharedItem]) -> Vec<Row> {
    let hearts = hearts(reactions);
    let name = pet.iter().rev().find_map(|e| e.name.clone()).unwrap_or_else(|| "your pet".into());
    let oldest = messages.first().map_or(Millis::MAX, |m| m.sent_at);
    // The newest of each day.
    let mut cards: Vec<&PetEvent> = Vec::new();
    for e in pet.iter().filter(|e| !e.by_me && done_to_the_pet(e.care).is_some() && e.at >= oldest) {
        match cards.last_mut() {
            Some(last) if day_of(last.at) == day_of(e.at) => *last = e,
            _ => cards.push(e),
        }
    }
    let mut cards = cards.into_iter().peekable();
    let mut out = Vec::new();
    let mut day = None;
    let mut date = |out: &mut Vec<Row>, at: Millis| {
        let d = day_of(at);
        if day != Some(d) {
            day = Some(d);
            out.push(Row::Day(d));
        }
    };
    for (i, message) in messages.iter().enumerate() {
        while let Some(c) = cards.next_if(|c| c.at <= message.sent_at) {
            date(&mut out, c.at);
            out.push(Row::PetCare { care: c.care, pet: name.clone(), at: c.at });
        }
        date(&mut out, message.sent_at);
        out.push(Row::Bubble {
            first: i == 0 || !together(&messages[i - 1], message),
            last: messages.get(i + 1).is_none_or(|next| !together(message, next)),
            timed: i == 0 || message.sent_at - messages[i - 1].sent_at >= PAUSE || day_of(messages[i - 1].sent_at) != day_of(message.sent_at),
            hearts: message.uid.as_ref().and_then(|u| hearts.get(u)).copied().unwrap_or_default(),
            message: message.clone(),
        });
    }
    for c in cards {
        date(&mut out, c.at);
        out.push(Row::PetCare { care: c.care, pet: name.clone(), at: c.at });
    }
    out
}

/// What a bubble can do. The page gives the handlers.
pub trait BubbleActions {
    /// A tap; two quick ones give a heart.
    fn tap(&self, message: &Message, hearted: bool);
    fn reply(&self, message: &Message);
    fn copy(&self, message: &Message);
    fn heart(&self, message: &Message, on: bool);
    /// Goes to the message with this id.
    fn jump(&self, uid: &str);
}

/// What the lines need to know about their surroundings.
pub struct Around<'a> {
    pub name: &'a str,
    pub today: NaiveDate,
    /// The answered messages, by id.
    pub quotes: HashMap<Uid, Message>,
    pub media: &'a Media,
}

const HEART: &str = "M12 20S3 14.5 3 8.6C3 5.9 5.1 4 7.6 4c1.800 0 3.4 1 4.4 2.6C13 5 14.600 4 16.4 4C18.9 4 21 5.9 21 8.6C21 14.5 12 20 12 20z";

/// Whether it can be answered and hearted: it went between the two devices.
pub fn live(m: &Message) -> bool {
    m.uid.is_some() && m.status.is_some()
}

fn quote(uid: &str, mine: bool, around: &Around, actions: &Rc<dyn BubbleActions>) -> View {
    let p = theme::now();
    let (ground, ink) = if mine { (p.on_mine, p.on_mine) } else { (p.on_theirs, p.on_theirs) };
    let quoted = around.quotes.get(uid);
    let name = kit::clip(around.name, 24);
    let who = match quoted {
        None => "Earlier message",
        Some(m) if m.from_me => "You",
        Some(_) => &name,
    };
    let (actions, uid) = (actions.clone(), uid.to_string());
    col((text(who).size(12.0).bold().color(ink), quoted.map(|m| text(format::preview(m)).size(13.0).color(ink))))
        .gap(2.0)
        .pad_xy(10.0, 6.0)
        .radius(10.0)
        .bg(Color { a: 30, ..ground })
        .on_click(move || actions.jump(&uid))
}

fn bubble(sol: &Sol, message: &Message, hearted: bool, around: &Around, actions: &Rc<dyn BubbleActions>) -> View {
    let p = theme::now();
    let mine = message.from_me;
    let ink = if mine { p.on_mine } else { p.on_theirs };
    let media = message.kind == MessageKind::Voice || message.kind == MessageKind::Photo || message.media_missing;
    let inside: View = if media {
        around.media.inside(sol, message)
    } else {
        let (body, cut) = format::clipped(&message.body);
        let cut = cut || message.shortened;
        let (mut words, bold) = format::shown(body);
        if cut {
            words.push('…');
        }
        let mut words = text(words).size(16.0).color(ink);
        if bold {
            words = words.bold();
        }
        if message.kind == MessageKind::Sos {
            words = words.bold();
        }
        col((words, cut.then(|| text("Long message, shortened here").size(12.0).color(ink)))).gap(4.0)
    };
    let (bg, label) = if message.kind == MessageKind::Sos { (p.sos, p.on_sos) } else if mine { (p.mine, ink) } else { (p.theirs, ink) };
    let inside = if message.kind == MessageKind::Sos { col(text(message.body.clone()).size(16.0).bold().color(label)) } else { inside };
    let mut bubble = col((message.reply_to.as_ref().map(|uid| quote(uid, mine, around, actions)), inside)).gap(6.0).pad_xy(14.0, 10.0).radius(p.radius).bg(bg);
    if p.flat {
        // The corner on the side of whoever said it is sharp.
        let r = p.radius;
        bubble = if mine { bubble.corners(r, 4.0, r, r) } else { bubble.corners(4.0, r, r, r) };
    }
    // Two taps give a heart, on everything but a photo, where a tap opens it.
    if message.kind != MessageKind::Photo && !message.media_missing {
        let (a, m) = (actions.clone(), message.clone());
        bubble = bubble.on_click(move || a.tap(&m, hearted)).feedback(Feedback::None);
    }
    let mut menu = Vec::new();
    if live(message) {
        let (a, m) = (actions.clone(), message.clone());
        menu.push(button("Reply").on_click(move || a.reply(&m)));
    }
    if message.kind == MessageKind::Text && !message.media_missing {
        let (a, m) = (actions.clone(), message.clone());
        menu.push(button("Copy").on_click(move || a.copy(&m)));
    }
    if live(message) {
        let (a, m) = (actions.clone(), message.clone());
        menu.push(button(if hearted { "Remove heart" } else { "Heart" }).on_click(move || a.heart(&m, !hearted)));
    }
    if menu.is_empty() { bubble } else { bubble.context_menu(menu) }
}

/// The room kept for the little tail at the side of a bubble.
const TAIL: f32 = 7.0;

/// The row of one bubble: at its side, with a little room kept on the other. `tail`: its colour, on
/// the first of a run.
pub fn side(mine: bool, tail: Option<Color>, inside: View) -> View {
    let gap = col(()).width(48.0);
    let point = match tail {
        Some(colour) => canvas(move |c| c.path(if mine { "M0 11L7 17L0 23Z" } else { "M7 11L0 17L7 23Z" }, colour)).height(26.0).width(TAIL),
        None => col(()).width(TAIL),
    };
    let inside = col(inside).grow();
    let line = if mine { row((gap, inside, point)) } else { row((point, inside, gap)) };
    line.gap(0.0).align(Align::Start)
}

/// A small grey line in the middle: a day or a time.
fn centred(words: String) -> View {
    col(text(words).size(12.0).color(theme::now().room_muted).center()).pad_xy(0.0, 6.0)
}

pub fn view(sol: &Sol, row_of: &Row, around: &Around, actions: Rc<dyn BubbleActions>) -> View {
    let p = theme::now();
    match row_of {
        Row::Day(day) => centred(format::day_name(*day, around.today)),
        Row::PetCare { care, pet, at } => {
            let today = if day_of(*at) == around.today { " today" } else { "" };
            let sol = sol.clone();
            col(text(format!("{}{today}", care_words(around.name, *care, pet))).size(13.0).color(p.room_muted).center())
                .pad_xy(0.0, 6.0)
                .on_click(move || sol.go(Page::Pet))
        }
        Row::Bubble { message, first, last, timed, hearts } => {
            let mine = message.from_me;
            let heart = || icon(HEART).size(16.0).color(theme::readable(p.danger, p.room, 3.0)).alt("Heart");
            let count = usize::from(hearts.0) + usize::from(hearts.1);
            let marks = (count > 0).then(|| {
                let marks = row((0..count).map(|_| heart()).collect::<Vec<_>>()).gap(2.0);
                if mine { marks.justify(Justify::End) } else { marks }
            });
            // What became of your own message; the time is above the run.
            let under = (*last && mine).then(|| format::state(message)).flatten().map(|words| text(words).size(12.0).color(p.room_muted).right());
            let content = col((bubble(sol, message, hearts.0, around, &actions), marks, under)).gap(2.0).align(if mine { Align::End } else { Align::Start });
            let ground = if message.kind == MessageKind::Sos { p.sos } else if mine { p.mine } else { p.theirs };
            let time = timed.then(|| centred(format::time(message.sent_at)));
            col((time, side(mine, (*first && !p.flat).then_some(ground), content))).pad_xy(0.0, if *first { 3.0 } else { 0.0 })
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::{kinds, new_uid, Status};

    /// Noon of 2026-03-10 by local time, plus minutes.
    fn at(day: u32, minutes: i64) -> Millis {
        use chrono::TimeZone;
        chrono::Local.with_ymd_and_hms(2026, 3, day, 12, 0, 0).unwrap().timestamp_millis() + minutes * 60_000
    }

    fn msg(mine: bool, when: Millis) -> Message {
        if mine { Message::mine(new_uid(), when, "x") } else { Message::theirs(new_uid(), when, "y") }
    }

    fn runs_of(rows: &[Row]) -> Vec<(bool, bool)> {
        rows.iter().filter_map(|r| match r {
            Row::Bubble { first, last, .. } => Some((*first, *last)),
            _ => None,
        }).collect()
    }

    #[test]
    fn days_and_runs() {
        let m = [msg(true, at(10, 0)), msg(true, at(10, 2)), msg(true, at(10, 5)), msg(false, at(10, 5)), msg(false, at(11, 0))];
        let rows = rows(&m, &[], &[]);
        let days: Vec<usize> = rows.iter().enumerate().filter(|r| matches!(r.1, Row::Day(_))).map(|r| r.0).collect();
        assert_eq!(days, [0, 5]);
        // 2 minutes join, 3 minutes do not, the other side starts anew.
        assert_eq!(runs_of(&rows), [(true, false), (false, true), (true, true), (true, true), (true, true)]);
        assert!(super::rows(&[], &[], &[]).is_empty());
    }

    #[test]
    fn a_run_ends_at_midnight() {
        let night = [msg(true, at(10, 11 * 60 + 59)), msg(true, at(10, 12 * 60 + 1))];
        assert_eq!(runs_of(&rows(&night, &[], &[])), [(true, true), (true, true)]);
    }

    fn event(by_me: bool, when: Millis, care: Care, name: Option<&str>) -> PetEvent {
        PetEvent { id: new_uid(), at: when, by_me, care, species: None, name: name.map(Into::into) }
    }

    #[test]
    fn the_pet_shows_once_a_day_and_only_what_the_contact_did() {
        let m = [msg(true, at(10, 0)), msg(true, at(10, 10))];
        let pet = [
            event(true, at(9, 0), Care::Adopt, Some("Mochi")),
            event(false, at(9, 1), Care::Feed, None),
            event(false, at(10, 1), Care::Feed, None),
            event(false, at(10, 2), Care::Hug, None),
            event(true, at(10, 3), Care::Play, None),
            event(false, at(11, 0), Care::Pet, None),
        ];
        let rows = rows(&m, &pet, &[]);
        let cards: Vec<_> = rows.iter().enumerate().filter_map(|(i, r)| match r {
            Row::PetCare { care, pet, .. } => Some((i, *care, pet.as_str())),
            _ => None,
        }).collect();
        // Between the two messages, and after them on the next day; the one before the history is left out.
        assert_eq!(cards, [(2, Care::Hug, "Mochi"), (5, Care::Pet, "Mochi")]);
        assert!(matches!(rows[4], Row::Day(_)));
        assert!(!super::rows(&[], &pet, &[]).iter().any(|r| matches!(r, Row::PetCare { .. })));
        assert_eq!(care_words("Ann", Care::Play, "Mochi"), "Ann played with Mochi");
    }

    #[test]
    fn the_newest_reaction_of_each_person_counts() {
        let item = |by_me, at, of: &str, emoji: &str| SharedItem { id: new_uid(), at, by_me, kind: kinds::REACTION.into(), data: serde_json::json!({ "of": of, "emoji": emoji }).to_string() };
        let items = [item(true, 1, "a", "❤"), item(false, 2, "a", "❤"), item(true, 3, "a", ""), item(true, 4, "b", "❤"), item(true, 5, "b", ""), SharedItem { data: "junk".into(), ..item(true, 6, "c", "❤") }];
        let h = hearts(&items);
        assert_eq!(h.get("a"), Some(&(false, true)));
        assert_eq!((h.get("b"), h.get("c"), h.len()), (None, None, 1));
        let m = Message { uid: Some("a".into()), status: Some(Status::Seen), ..msg(true, at(10, 0)) };
        assert!(matches!(rows(&[m], &[], &items)[1], Row::Bubble { hearts: (false, true), .. }));
    }

    #[test]
    fn imported_history_cannot_be_answered() {
        assert!(live(&msg(false, 0)));
        assert!(!live(&Message { uid: None, ..msg(false, 0) }));
        assert!(!live(&Message { status: None, ..msg(true, 0) }));
    }

    #[test]
    fn a_voice_message_can_be_tapped_for_a_heart() {
        #[derive(Default)]
        struct Taps(std::cell::Cell<u32>);
        impl BubbleActions for Taps {
            fn tap(&self, _: &Message, _: bool) {
                self.0.set(self.0.get() + 1);
            }
            fn reply(&self, _: &Message) {}
            fn copy(&self, _: &Message) {}
            fn heart(&self, _: &Message, _: bool) {}
            fn jump(&self, _: &str) {}
        }
        let sol = Sol::new(crate::api::fakes::parts(crate::files::test_folder("rows-voice-tap")));
        sol.session.create("seven quiet green lamps").unwrap();
        let message = Message { kind: MessageKind::Voice, ..Message::theirs(new_uid(), at(10, 0), "Voice message") };
        let uid = message.uid.clone().unwrap();
        sol.session.cache().put_attachment(std::sync::Arc::new(crate::api::Attachment { uid, kind: MessageKind::Voice, ms: 1000, width: 0, height: 0, wave: "0f".repeat(20), data: vec![0, 1, 7] }));
        let media = Media::new(&sol);
        let taps = Rc::new(Taps::default());
        let row_of = Row::Bubble { message, first: true, last: true, timed: false, hearts: (false, false) };
        let (s, t) = (sol.clone(), taps.clone());
        App::new("t")
            .size(360.0, 640.0)
            .render_after(
                move || {
                    let around = Around { name: "Ann", today: day_of(at(10, 0)), quotes: HashMap::new(), media: &media };
                    col(view(&s, &row_of, &around, t.clone()))
                },
                "click:0:01; click:0:01",
            )
            .unwrap();
        assert_eq!(taps.0.get(), 2);
    }
}
