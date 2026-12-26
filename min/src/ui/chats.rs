//! The first tab: a list of rows. The contact, the vanish room, the pet and the letters.

use std::cell::RefCell;
use std::rc::Rc;

use min_ui::prelude::*;

use crate::ui::signal::Signal;

use crate::api::{kinds, meta, ChatStatus, Message, MessageKind, Source};
use crate::theme;
use crate::together::{self, day_of};
use crate::ui::chat_format as format;
use crate::ui::kit::{self, icons};
use crate::ui::seek::Seek;
use crate::ui::{self, shared, vanish, Page, Sol};

/// Where the row number of the newest message that was on screen is kept.
pub const READ_KEY: &str = "ui_read_row";
/// Messages looked at for the unread count and for a search.
const LOOKED_AT: usize = 1000;
/// Messages shown for a search.
const FOUND: usize = 20;
/// The tabs above the list.
const KINDS: [&str; 3] = ["All", "Messages", "Shared"];

/// Their messages that were not on screen yet. `read` is the row of the newest one that was; with
/// none kept yet, what came after this person's last message counts.
pub fn unread(messages: &[Message], read: Option<u64>) -> usize {
    // History brought in from another app is old news, not something new.
    let news = |m: &&Message| !m.from_me && m.source == Source::Sol;
    match read {
        Some(row) => messages.iter().filter(news).filter(|m| m.row > row).count(),
        None => messages.iter().rev().take_while(|m| !m.from_me).filter(news).count(),
    }
}

/// The line under a name in the list.
pub fn last_line(last: &Message) -> String {
    let words = match last.kind {
        MessageKind::Voice => "[Voice message]".into(),
        MessageKind::Photo => "[Photo]".into(),
        _ => format::preview(last),
    };
    if last.from_me { format!("You: {words}") } else { words }
}

pub struct ChatsPage {
    offset: Signal<f32>,
    searching: Signal<bool>,
    query: Signal<String>,
    adding: Signal<bool>,
    /// Which of `KINDS` is listed.
    kind: Signal<usize>,
    /// The newest messages, and the store version they were read at.
    messages: RefCell<Option<(u64, Rc<Vec<Message>>)>>,
    /// Photos and voice messages by what they are about.
    seek: Seek,
}

/// One row of the list.
struct Line {
    picture: View,
    name: String,
    last: String,
    when: String,
    count: usize,
    page: Page,
}

impl Line {
    fn matches(&self, query: &str) -> bool {
        query.is_empty() || self.name.to_lowercase().contains(query) || self.last.to_lowercase().contains(query)
    }

    fn view(self, sol: &Sol) -> View {
        let p = theme::now();
        let sol = sol.clone();
        let page = self.page;
        let top = row((text(kit::clip(&self.name, 20)).size(17.0).bold().color(p.text).grow(), (!self.when.is_empty()).then(|| text(self.when).size(12.0).color(p.muted))))
            .gap(8.0);
        let under = row((text(kit::clip(&self.last, 28)).size(14.0).color(p.muted).grow(), kit::badge(self.count))).gap(8.0).height(20.0);
        row((self.picture, col((top, under)).gap(3.0).grow())).gap(14.0).pad_xy(20.0, 11.0).on_click(move || sol.go(page))
    }
}

impl ChatsPage {
    pub fn new(sol: &Sol) -> Self {
        ChatsPage { offset: Signal::new(0.0), searching: Signal::new(false), query: Signal::new(String::new()), adding: Signal::new(false), kind: Signal::new(0), messages: RefCell::default(), seek: Seek::new(sol) }
    }
    /// Another page shows.
    pub fn leave(&self) {
        self.seek.rest();
    }

    fn lines(&self, sol: &Sol, status: Option<&ChatStatus>, messages: &[Message]) -> Vec<Line> {
        let p = theme::now();
        let store = sol.store().ok();
        let today = day_of(sol.parts.clock.now());
        let mut lines = Vec::new();
        let paired = status.filter(|s| s.contact.is_some() || !messages.is_empty());
        match paired {
            Some(status) => {
                let read = store.as_ref().and_then(|s| s.meta(READ_KEY).ok().flatten()).and_then(|r| r.parse().ok());
                let last = messages.last();
                let when = last.map_or_else(String::new, |m| {
                    let day = day_of(m.sent_at);
                    if day == today { format::time(m.sent_at) } else { format::day_name(day, today) }
                });
                lines.push(Line {
                    picture: kit::avatar(&status.name, 54.0),
                    name: status.name.clone(),
                    last: last.map_or_else(|| "Say hi".into(), last_line),
                    when,
                    count: unread(messages, read),
                    page: Page::Chat,
                });
                let waiting = sol.chat().map_or(0, |c| vanish::waiting(&c.vanishing()));
                lines.push(Line {
                    picture: kit::tile(icons::CLOCK, kit::hue(6), 54.0),
                    name: "Vanish room".into(),
                    last: match waiting {
                        0 => "Messages that disappear".into(),
                        1 => "1 message is waiting".into(),
                        n => format!("{n} messages are waiting"),
                    },
                    when: String::new(),
                    count: waiting,
                    page: Page::Vanish,
                });
            }
            None => lines.push(Line {
                picture: kit::tile(icons::PLUS, kit::hue(0), 54.0),
                name: "Add your contact".into(),
                last: "Pair with someone you trust".into(),
                when: String::new(),
                count: 0,
                page: Page::Pair,
            }),
        }
        let pet = store.as_ref().and_then(|s| s.pet_events().ok()).unwrap_or_default();
        let pet_name = pet.iter().rev().find_map(|e| e.name.clone());
        lines.push(Line {
            picture: kit::tile(icons::PAW, kit::hue(2), 54.0),
            name: pet_name.clone().unwrap_or_else(|| "Pet".into()),
            last: if pet_name.is_some() { if status.is_some_and(|s| s.contact.is_some()) { "Your shared pet".into() } else { "Your pet".into() } } else { "Adopt a pet".into() },
            when: String::new(),
            count: 0,
            page: Page::Pet,
        });
        let letters = together::letters(&shared::items(sol, kinds::LETTER), &shared::items(sol, kinds::LETTER_OPENED));
        lines.push(Line {
            picture: kit::tile(icons::LETTER, p.accent, 54.0),
            name: "Letters".into(),
            last: shared::letters_line(&letters, today),
            when: String::new(),
            count: 0,
            page: Page::Letters,
        });
        lines
    }

    fn messages(&self, sol: &Sol) -> Rc<Vec<Message>> {
        let Ok(store) = sol.store() else { return Rc::default() };
        let version = store.version();
        if let Some((_, kept)) = self.messages.borrow().as_ref().filter(|k| k.0 == version) {
            return kept.clone();
        }
        let read = Rc::new(store.latest(LOOKED_AT).unwrap_or_default());
        *self.messages.borrow_mut() = Some((version, read.clone()));
        read
    }

    pub fn view(&self, sol: &Sol) -> View {
        let p = theme::now();
        let status = sol.chat().ok().map(|c| c.status());
        let messages = self.messages(sol);
        let searching = self.searching.get();
        let query = if searching { self.query.get().trim().to_lowercase() } else { String::new() };

        let lines = self.lines(sol, status.as_ref(), &messages);
        let kind = if searching { 0 } else { self.kind.get() };
        let private = |l: &Line| matches!(l.page, Page::Chat | Page::Vanish | Page::Pair);
        let rows: Vec<View> = lines.into_iter().filter(|l| l.matches(&query) && (kind == 0 || private(l) == (kind == 1))).map(|l| l.view(sol)).collect();
        let found: Vec<View> = (!query.is_empty())
            .then(|| {
                let today = day_of(sol.parts.clock.now());
                messages.iter().rev().filter(|m| m.kind == MessageKind::Text && m.body.to_lowercase().contains(&query)).take(FOUND).map(|m| {
                    let sol = sol.clone();
                    let who = if m.from_me { "You".to_string() } else { status.as_ref().map_or_else(|| "Your contact".into(), |s| s.name.clone()) };
                    let head = row((text(kit::clip(&who, 24)).size(13.0).bold().color(p.text).grow(), text(format::day_name(day_of(m.sent_at), today)).size(12.0).color(p.muted)));
                    col((head, text(kit::clip(&m.body, 36)).size(14.0).color(p.text))).gap(2.0).pad_xy(14.0, 8.0).on_click(move || sol.go(Page::Chat))
                })
                .collect()
            })
            .unwrap_or_default();
        if !searching {
            self.seek.rest();
        }
        let alike = searching.then(|| self.seek.view(sol, self.query.get().trim())).flatten();
        let nothing = (rows.is_empty() && found.is_empty() && alike.is_none()).then(|| text("Nothing found.").color(p.muted).center().pad_xy(14.0, 24.0));
        let found = (!found.is_empty()).then(|| col((label("Messages").pad_xy(14.0, 8.0), col(found))));

        let list = col((col(rows).gap(0.0), found, alike, nothing)).gap(0.0);
        // Room at the end, so that the round button never lies on the last row.
        let list = scroll(&self.offset, col((list, col(()).height(84.0)))).grow();
        let above = if searching { col(search(&self.query, "Search chats and messages")).pad_xy(20.0, 0.0) } else { self.kinds() };
        let page = col((self.top(sol), above, list)).gap(14.0).grow();
        let page = stack((page, self.floating(sol, status.as_ref()))).max_width(640.0).grow();
        match self.seek.over(sol) {
            Some(over) => stack((page, over)).grow(),
            None => page,
        }
    }

    /// The tabs as pills: the chosen one filled.
    fn kinds(&self) -> View {
        let p = theme::now();
        let pills: Vec<View> = KINDS
            .iter()
            .enumerate()
            .map(|(i, name)| {
                let (kind, on) = (self.kind.clone(), self.kind.get() == i);
                let pill = col(text(*name).size(14.0).medium().color(if on { p.on_accent } else { p.muted }).center()).center().height(36.0).radius(if p.flat { 18.0 } else { (p.radius - 4.0).max(0.0) });
                let pill = if on { pill.bg(p.accent) } else { pill };
                pill.grow().on_click(move || kind.set(i))
            })
            .collect();
        col(row(pills).gap(4.0).padding(4.0).radius(if p.flat { 22.0 } else { p.radius }).bg(p.line)).pad_xy(20.0, 0.0)
    }

    /// The person's name and the buttons beside it.
    fn top(&self, sol: &Sol) -> View {
        let p = theme::now();
        let (searching, query) = (self.searching.clone(), self.query.clone());
        let find = ui::ring(icons::SEARCH, "Search", move || {
            query.set(String::new());
            searching.toggle();
        });
        let locked = sol.clone();
        let lock = ui::ring(icons::LOCK, "Lock now", move || locked.lock());
        let name = sol.store().ok().and_then(|s| s.meta(meta::MY_NAME).ok().flatten()).filter(|n| !n.trim().is_empty());
        let hello = name.map_or_else(|| "Hello".into(), |n| format!("Hello, {}", kit::clip(n.trim(), 12)));
        row((title(hello).color(p.text).grow(), find, lock)).gap(8.0).pad_xy(20.0, 14.0)
    }

    /// The round button that starts something new.
    fn floating(&self, sol: &Sol, status: Option<&ChatStatus>) -> View {
        let p = theme::now();
        let paired = status.is_some_and(|s| s.contact.is_some());
        let go = |page: Page| -> Box<dyn Fn()> {
            let sol = sol.clone();
            Box::new(move || sol.go(page))
        };
        let mut choices = vec![(if paired { "Safety number" } else { "Pair with your contact" }, go(Page::Pair)), ("Write a letter", go(Page::Letters))];
        if status.is_some_and(crate::ui::chat::can_write) {
            choices.push(("Vanishing message", go(Page::Vanish)));
        }
        let adding = self.adding.clone();
        let add = col(icon(icons::PLUS).size(26.0).color(p.on_accent)).center().align(Align::Center).width(60.0).height(60.0).radius(30.0).bg(p.accent).alt("New").tooltip("New").on_click(move || adding.set(true));
        col((spacer(), row((spacer(), add)), kit::sheet(&self.adding, choices))).pad_xy(20.0, 18.0).grow()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::new_uid;

    #[test]
    fn unread_counts_what_came_after_the_last_one_seen() {
        let msg = |row, mine| Message { row, ..if mine { Message::mine(new_uid(), 1, "a") } else { Message::theirs(new_uid(), 1, "b") } };
        let m = [msg(1, false), msg(2, true), msg(3, false), msg(4, false)];
        assert_eq!(unread(&m, None), 2);
        assert_eq!(unread(&m, Some(3)), 1);
        assert_eq!(unread(&m, Some(4)), 0);
        assert_eq!(unread(&m, Some(0)), 3);
        assert_eq!(unread(&[], None), 0);
        let old = [Message { source: Source::WhatsApp, ..msg(5, false) }];
        assert_eq!((unread(&old, None), unread(&old, Some(1))), (0, 0));
    }

    #[test]
    fn the_last_line_says_who_and_what() {
        let m = Message::mine(new_uid(), 1, "see you\nlater");
        assert_eq!(last_line(&m), "You: see you");
        let p = Message { kind: MessageKind::Photo, ..Message::theirs(new_uid(), 1, "x") };
        assert_eq!(last_line(&p), "[Photo]");
    }
}
