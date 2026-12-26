//! Letters that open on a chosen day.

use min_ui::prelude::*;

use crate::ui::signal::Signal;
use serde_json::json;

use crate::api::kinds;
use crate::theme;
use crate::together::{self, Letter, LETTER_MAX};
use crate::ui::shared::{date_chooser, items, share, short_day, to_day, today, why_not};
use crate::ui::{self, Sol};

pub struct LettersPage {
    offset: Signal<f32>,
    writing: Signal<bool>,
    draft: Signal<String>,
    /// The day the letter being written opens; `chosen` says whether one was picked.
    day: Signal<Date>,
    chosen: Signal<bool>,
    choosing: Signal<bool>,
    reading: Signal<bool>,
    /// Id of the letter being read.
    read: Signal<String>,
    reading_offset: Signal<f32>,
}

impl LettersPage {
    pub fn new(sol: &Sol) -> Self {
        let now = today(sol);
        LettersPage {
            offset: Signal::new(0.0),
            writing: Signal::new(false),
            draft: Signal::new(String::new()),
            day: Signal::new(Date::new(chrono::Datelike::year(&now), chrono::Datelike::month(&now), chrono::Datelike::day(&now))),
            chosen: Signal::new(false),
            choosing: Signal::new(false),
            reading: Signal::new(false),
            read: Signal::new(String::new()),
            reading_offset: Signal::new(0.0),
        }
    }

    pub fn view(&self, sol: &Sol) -> View {
        let status = sol.chat().ok().map(|c| c.status());
        let can = status.as_ref().is_some_and(|s| s.blocked.is_none());
        let name = status.as_ref().map_or_else(|| "Your contact".into(), |s| s.name.clone());
        let all = together::letters(&items(sol, kinds::LETTER), &items(sol, kinds::LETTER_OPENED));
        let empty = (all.is_empty() && !self.writing.get()).then(|| text("Write a letter that can only be opened on a day you choose.").muted());
        // The ones for this person first, then their own.
        let order: Vec<&Letter> = all.iter().filter(|l| !l.by_me).chain(all.iter().filter(|l| l.by_me)).collect();
        let envelopes = each(order, |l| self.envelope(sol, l, &name));
        let reading = all.iter().find(|l| l.id == self.read.get()).map(|l| self.letter(l, &name));
        let write = if self.writing.get() {
            self.paper(sol, can)
        } else {
            let writing = self.writing.clone();
            button("Write a letter").primary().disabled(!can).on_click(move || writing.set(true))
        };
        ui::page(sol, &self.offset, "Letters", (why_not(status.as_ref()), empty, envelopes, write, reading))
    }

    /// One letter in the list. A sealed one for this person cannot be opened yet.
    fn envelope(&self, sol: &Sol, l: &Letter, name: &str) -> View {
        let now = today(sol);
        let ready = l.ready(now);
        let left = together::countdown(l.opens, false, now);
        let fresh = !l.by_me && ready && l.opened.is_none();
        let (heading_words, detail) = match (l.by_me, ready) {
            (false, false) => (format!("Sealed until {}", short_day(l.opens)), left),
            (false, true) => ("A letter for you".into(), if fresh { "Tap to open" } else { "Read again" }.into()),
            (true, _) => (
                format!("Your letter · opens {}", short_day(l.opens)),
                match l.opened {
                    Some(at) => format!("Opened on {}", short_day(together::day_of(at))),
                    None if !ready => left,
                    None => format!("Ready for {}", if name == "Your contact" { "your contact" } else { name }),
                },
            ),
        };
        let p = theme::now();
        let detail = text(detail).size(13.0).color(if fresh { p.link } else { p.muted });
        let envelope = col((text(heading_words).bold(), detail)).gap(2.0).surface().pad_xy(14.0, 12.0).key(l.id.clone());
        if !l.by_me && !ready {
            return envelope;
        }
        let (sol, id, first, open, read, top) = (sol.clone(), l.id.clone(), fresh, self.reading.clone(), self.read.clone(), self.reading_offset.clone());
        envelope.on_click(move || {
            read.set(id.clone());
            top.set(0.0);
            open.set(true);
            if first {
                share(&sol, kinds::LETTER_OPENED, together::make(kinds::LETTER_OPENED, today(&sol), &id));
            }
        })
    }

    /// The letter itself, over the page.
    fn letter(&self, l: &Letter, name: &str) -> View {
        let close = self.reading.clone();
        dialog(
            &self.reading,
            col((
                text(if l.by_me { "Your letter".to_string() } else { format!("From {}", if name == "Your contact" { "your contact" } else { name }) }).bold().color(theme::now().link),
                scroll(&self.reading_offset, text(l.text.clone()).size(18.0)).height(360.0),
                button("Close").primary().on_click(move || close.set(false)),
            ))
            .gap(14.0),
        )
    }

    /// Where a new one is written.
    fn paper(&self, sol: &Sol, can: bool) -> View {
        let length = self.draft.with(|d| d.trim().chars().count());
        let chosen = self.chosen.get();
        let choose = {
            let (choosing, chosen) = (self.choosing.clone(), self.chosen.clone());
            let words = if chosen.get() { format!("Opens {}", short_day(to_day(self.day.get()))) } else { "Choose the day".into() };
            button(words).on_click(move || {
                choosing.toggle();
                chosen.set(true);
            })
        };
        let calendar = self.choosing.get().then(|| {
            let choosing = self.choosing.clone();
            col((date_chooser(&self.day), button("That day").on_click(move || choosing.set(false)))).gap(6.0)
        });
        let seal = {
            let (sol, draft, day, chosen, writing) = (sol.clone(), self.draft.clone(), self.day.clone(), self.chosen.clone(), self.writing.clone());
            button("Seal it").primary().disabled(!can || !chosen.get() || length == 0 || length > LETTER_MAX).on_click(move || {
                // Line ends stay; other control characters would only make the letter too big to send.
                let words: String = draft.get().trim().chars().filter(|c| *c == '\n' || !c.is_control()).collect();
                if share(&sol, kinds::LETTER, json!({ "text": words, "opens": to_day(day.get()).to_string() })) {
                    draft.set(String::new());
                    chosen.set(false);
                    writing.set(false);
                    toast("Sealed");
                }
            })
        };
        let (writing, choosing) = (self.writing.clone(), self.choosing.clone());
        let cancel = button("Cancel").ghost().on_click(move || {
            writing.set(false);
            choosing.set(false);
        });
        let p = theme::now();
        card((
            editor(&self.draft, "Write your letter…").height(160.0),
            text(format!("{length} of {LETTER_MAX}")).size(12.0).color(if length > LETTER_MAX { p.danger } else { p.muted }),
            choose,
            calendar,
            (!chosen).then(|| text("Pick the day it opens to seal it.").size(12.0).muted()),
            row((cancel, spacer(), seal)),
        ))
        .gap(10.0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::{new_uid, Change, SharedItem};
    use crate::ui::Page;

    #[test]
    fn the_page_draws_with_letters_on_it() {
        let dir = crate::files::test_folder("ui-letters");
        let sol = Sol::new(crate::api::fakes::parts(dir.clone()));
        sol.guard.code.set("482913").unwrap();
        sol.session.create("seven quiet green lamps").unwrap();
        sol.open();
        let item = |by_me, opens: &str| Change::AddShared(SharedItem { id: new_uid(), at: 0, by_me, kind: kinds::LETTER.into(), data: json!({ "text": "Good luck", "opens": opens }).to_string() });
        sol.store().unwrap().commit(vec![item(false, "2020-01-01"), item(false, "2099-01-01"), item(true, "2099-01-01")]).unwrap();
        sol.go(Page::Letters);
        let view = sol.clone();
        let (pixels, ..) = min_ui::App::new("t").size(360.0, 740.0).theme(theme::wear(sol.look.get())).nav(&sol.nav.clone()).render(move || view.view(), 1.0);
        assert!(pixels.iter().collect::<std::collections::HashSet<_>>().len() > 20);
        std::fs::remove_dir_all(dir).unwrap();
    }
}
