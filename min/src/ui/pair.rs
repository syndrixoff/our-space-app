//! Pairing: your code, theirs, waiting, their question, and comparing the safety number.
//!
//! The page only shows what `Chat` says and passes on what the person does.

use std::cell::{Cell, RefCell};
use std::sync::atomic::{AtomicU64, Ordering::SeqCst};
use std::sync::Arc;
use std::time::Duration;

use min_ui::prelude::*;

use crate::ui::signal::Signal;

use crate::api::{meta, Change, Chat, ChatStatus, Fault, LinkState, PairState};
use crate::pairing::request::{clean_name, MAX_NAME};
use crate::theme;
use crate::ui::{self, qr, Sol};

/// How long after the last key your name is saved.
const NAME_PAUSE: Duration = Duration::from_millis(400);
/// Side of the code on the page.
const CODE_SIDE: f32 = 280.0;

/// A page that scrolls, like `ui::page`, with its own way back: `None` shows no button.
pub(crate) fn frame(offset: &Signal<f32>, name: &str, back: Option<Box<dyn Fn()>>, children: impl min_ui::IntoViews) -> View {
    let back = back.map(|f| ui::ring(ui::kit::icons::BACK, "Back", f));
    scroll(offset, col((row((back, title(name))).gap(12.0), col(children).gap(12.0))).gap(18.0).pad_xy(18.0, 14.0).max_width(640.0)).grow()
}

pub struct PairPage {
    offset: Signal<f32>,
    /// The box for their code shows, not your own code.
    pasting: Signal<bool>,
    pasted: Signal<String>,
    /// What went wrong last, as a sentence.
    error: Signal<Option<String>>,
    as_text: Signal<bool>,
    my_name: Signal<String>,
    save_as: Signal<String>,
    /// The safety number, once it was worked out.
    number: Signal<Option<Result<String, String>>>,
    asked_number: Cell<bool>,
    /// The request on screen already has its name filled in.
    filled: Cell<bool>,
    saved_name: RefCell<String>,
    /// Counts the changes of the name, so that only the last one is saved.
    typed: Arc<AtomicU64>,
    /// Set while this page takes requests to pair.
    open: RefCell<Option<Arc<dyn Chat>>>,
}

/// Which part of pairing shows.
#[derive(Debug, PartialEq, Eq)]
enum Step {
    Codes,
    Paste,
    Waiting,
    Request(Option<String>),
    /// Compare the safety number.
    Compare,
    Paired,
}

fn step(status: &ChatStatus, state: &PairState, pasting: bool) -> Step {
    match state {
        PairState::Asked { name } => Step::Request(name.clone()),
        PairState::Asking { .. } => Step::Waiting,
        PairState::Compare => Step::Compare,
        _ => match &status.contact {
            Some(c) if c.trusted().is_err() => Step::Compare,
            Some(_) => Step::Paired,
            None if pasting => Step::Paste,
            None => Step::Codes,
        },
    }
}

/// The number as 4 rows of 3 groups of 5 digits.
fn groups(number: &str) -> Vec<Vec<String>> {
    let digits: Vec<char> = number.chars().filter(char::is_ascii_digit).collect();
    let fives: Vec<String> = digits.chunks(5).map(|c| c.iter().collect()).collect();
    fives.chunks(3).map(<[String]>::to_vec).collect()
}

/// The code in short lines, to read or to copy by hand. Spaces and line ends are ignored when pasted.
fn lines(code: &str) -> String {
    code.chars().collect::<Vec<_>>().chunks(35).map(|c| c.iter().collect::<String>()).collect::<Vec<_>>().join("\n")
}

fn note(words: impl Into<String>) -> View {
    text(words.into()).color(theme::now().muted)
}

impl PairPage {
    pub fn new(sol: &Sol) -> Self {
        let name = sol.store().ok().and_then(|s| s.meta(meta::MY_NAME).ok().flatten()).unwrap_or_default();
        PairPage {
            offset: Signal::new(0.0),
            pasting: Signal::new(false),
            pasted: Signal::new(String::new()),
            error: Signal::new(None),
            as_text: Signal::new(false),
            my_name: Signal::new(name.clone()),
            save_as: Signal::new(String::new()),
            number: Signal::new(None),
            asked_number: Cell::new(false),
            filled: Cell::new(false),
            saved_name: RefCell::new(name),
            typed: Arc::default(),
            open: RefCell::default(),
        }
    }

    pub fn view(&self, sol: &Sol) -> View {
        match sol.chat() {
            Ok(chat) => self.body(sol, &chat),
            Err(why) => ui::page(sol, &self.offset, "Pair", note(why.to_string())),
        }
    }

    /// Call when another page shows: requests are no longer taken and what was waiting is dropped.
    pub fn leave(&self) {
        let Some(chat) = self.open.borrow_mut().take() else { return };
        chat.pair_open(false);
        if matches!(chat.pair_state(), PairState::Asking { .. } | PairState::Asked { .. } | PairState::Failed(_)) {
            chat.pair_cancel();
        }
    }

    fn body(&self, sol: &Sol, chat: &Arc<dyn Chat>) -> View {
        let status = chat.status();
        let state = chat.pair_state();
        // Requests are only taken while this page is open, and not once pairing is complete.
        if self.open.borrow().is_none() && status.contact.as_ref().is_none_or(|c| c.trusted().is_err()) {
            *self.open.borrow_mut() = Some(chat.clone());
            chat.pair_open(true);
        }
        self.keep_name(chat);

        let now = step(&status, &state, self.pasting.get());
        if !matches!(now, Step::Request(_)) {
            self.filled.set(false);
        }
        if now != Step::Compare && now != Step::Paired {
            self.forget_number();
        }
        let failed = match &state {
            PairState::Failed(why) => Some(why.clone()),
            _ => None,
        };
        let error = self.error.get().or(failed).map(|e| text(e).color(theme::now().danger));

        let (name, parts) = match &now {
            Step::Codes => ("Pair", self.codes(sol, chat, &status, error)),
            Step::Paste => ("Pair", self.paste(chat, &status, error)),
            Step::Waiting => ("Pair", self.waiting(chat)),
            Step::Request(sent) => ("Pair", self.request(chat, sent.as_deref())),
            Step::Compare => ("Safety number", self.compare(sol, chat, &status, error)),
            Step::Paired => ("Pair", self.paired(sol, chat, &status)),
        };
        let progress = matches!(now, Step::Codes | Step::Paste | Step::Waiting | Step::Request(_) | Step::Compare).then(|| {
            let second = now == Step::Compare;
            let mark = |s: &str, on: bool| if on { label(s).bold() } else { label(s).muted() };
            row((mark("1. Share one code", !second), mark("2. Compare", second))).gap(16.0)
        });

        // While their question shows, the answer is Accept or Decline.
        let back: Option<Box<dyn Fn()>> = (!matches!(now, Step::Request(_))).then(|| {
            let (sol, chat, pasting, error) = (sol.clone(), chat.clone(), self.pasting.clone(), self.error.clone());
            let (paste, waiting) = (now == Step::Paste, now == Step::Waiting);
            Box::new(move || {
                error.set(None);
                if waiting {
                    chat.pair_cancel();
                    pasting.set(false);
                } else if paste {
                    pasting.set(false);
                } else {
                    chat.pair_open(false);
                    sol.back();
                }
            }) as Box<dyn Fn()>
        });
        frame(&self.offset, name, back, (progress, parts))
    }

    /// Saves your name a moment after you stop typing.
    fn keep_name(&self, chat: &Arc<dyn Chat>) {
        let name = self.my_name.get();
        if *self.saved_name.borrow() == name {
            return;
        }
        self.saved_name.replace(name.clone());
        let store = chat.store();
        let (typed, mine) = (self.typed.clone(), self.typed.fetch_add(1, SeqCst) + 1);
        background(
            move || {
                std::thread::sleep(NAME_PAUSE);
                if typed.load(SeqCst) == mine {
                    let _ = store.commit(vec![Change::SetMeta(meta::MY_NAME.into(), clean_name(&name))]);
                }
            },
            |()| {},
        );
    }

    /// Saves it now: it goes with the request to pair, or with the answer to one.
    fn save_name_now(chat: &Arc<dyn Chat>, name: &Signal<String>, typed: &AtomicU64) {
        typed.fetch_add(1, SeqCst);
        if let Err(e) = chat.store().commit(vec![Change::SetMeta(meta::MY_NAME.into(), clean_name(&name.get()))]) {
            toast(e.to_string());
        }
    }

    /// Why nothing can work at all, when a part is missing.
    fn missing(status: &ChatStatus) -> Option<View> {
        match status.blocked {
            Some(Fault::Missing(why)) => Some(card((heading("Not ready yet"), text(why).color(theme::now().warn))).gap(8.0)),
            _ => None,
        }
    }

    fn codes(&self, sol: &Sol, chat: &Arc<dyn Chat>, status: &ChatStatus, error: Option<View>) -> Vec<View> {
        let your_name = card((heading("Your name"), note("They see it when you pair."), input(&self.my_name, "Your name"))).gap(8.0);

        let code: Vec<View> = match chat.my_code() {
            Some(code) => {
                let picture = qr::encode(&code).map(|q| qr::view(&q, CODE_SIDE));
                let (device, copied) = (sol.parts.device.clone(), code.clone());
                let copy = button("Copy").primary().on_click(move || match device.copy_secret(&copied) {
                    Ok(()) => toast("Copied. It is cleared after 60 seconds."),
                    Err(e) => toast(e.to_string()),
                });
                let shown = self.as_text.clone();
                let as_text = button(if shown.get() { "Hide text" } else { "Show as text" }).on_click(move || shown.toggle());
                let written = self.as_text.get().then(|| text(lines(&code)).size(13.0));
                vec![
                    col((picture,)),
                    row((copy.grow(), as_text.grow())).gap(10.0),
                    note("Show them the code, or copy it and send it to them. Keep this screen open until their device asks to pair."),
                    col((written,)),
                ]
            }
            None => match status.link {
                LinkState::Off => vec![note("There is no code to show: this version of Sol has no network part yet.")],
                LinkState::Starting(percent) => vec![
                    row((spinner(), text(format!("Preparing your private address... {percent}%")).grow())).gap(12.0),
                    progress(f32::from(percent) / 100.0),
                ],
                LinkState::Ready => vec![row((spinner(), text("Preparing your code...").grow())).gap(12.0)],
            },
        };

        let pasting = self.pasting.clone();
        let error_now = self.error.clone();
        let chat = chat.clone();
        let theirs = card((
            heading("Or use theirs"),
            button("Paste their code").primary().on_click(move || {
                error_now.set(None);
                chat.pair_cancel();
                pasting.set(true);
            }),
            note("Scanning with the camera is not possible yet."),
        ))
        .gap(8.0);

        let intro = note("Do this together if you can. One of you shows or sends a code, the other pastes it, and the first one taps Accept. There is no server.");
        let mut all = vec![intro];
        all.extend(error);
        all.extend(Self::missing(status));
        all.extend([your_name, card((heading("Your code"), code)).gap(8.0), theirs]);
        all
    }

    fn paste(&self, chat: &Arc<dyn Chat>, status: &ChatStatus, error: Option<View>) -> Vec<View> {
        let chat = chat.clone();
        let (pasted, error_now, pasting) = (self.pasted.clone(), self.error.clone(), self.pasting.clone());
        let (name, typed) = (self.my_name.clone(), self.typed.clone());
        let ask = button("Send request").primary().disabled(self.pasted.get().trim().is_empty()).on_click(move || {
            error_now.set(None);
            Self::save_name_now(&chat, &name, &typed);
            match chat.pair_with(pasted.get().trim()) {
                Ok(()) => {
                    pasting.set(false);
                    pasted.set(String::new());
                }
                Err(e) => error_now.set(Some(e.to_string())),
            }
        });
        let cancel = self.pasting.clone();
        let mut all = vec![note("Paste the code they sent you.")];
        all.extend(error);
        all.extend(Self::missing(status));
        all.extend([editor(&self.pasted, "Their code").height(120.0), ask, button("Cancel").ghost().on_click(move || cancel.set(false))]);
        all
    }

    fn waiting(&self, chat: &Arc<dyn Chat>) -> Vec<View> {
        let chat = chat.clone();
        vec![
            card((
                row((spinner(), text("Asking their device...").bold().grow())).gap(12.0),
                note("Ask them to tap Accept, and keep both Pair screens open. The first time, finding their device can take a few minutes: Sol keeps trying."),
            ))
            .gap(8.0),
            button("Cancel").on_click(move || chat.pair_cancel()),
        ]
    }

    fn request(&self, chat: &Arc<dyn Chat>, sent: Option<&str>) -> Vec<View> {
        if !self.filled.replace(true) {
            self.save_as.set(sent.unwrap_or_default().to_string());
        }
        let question = match sent {
            Some(name) => format!("{name} wants to pair"),
            None => "Pair with this device?".into(),
        };
        let answer = |yes: bool| {
            let (chat, save_as) = (chat.clone(), self.save_as.clone());
            let (name, typed, error) = (self.my_name.clone(), self.typed.clone(), self.error.clone());
            move || {
                error.set(None);
                Self::save_name_now(&chat, &name, &typed);
                let called = save_as.get().chars().take(2 * MAX_NAME).collect::<String>();
                chat.pair_answer(yes, yes.then(|| clean_name(&called)).flatten().as_deref());
            }
        };
        vec![card((
            heading(question),
            note("A device that has your code is asking to pair. Only accept if you know who is asking. Then you both compare the safety number."),
            label("Save as"),
            input(&self.save_as, "Their name"),
            button("Accept").primary().on_click(answer(true)),
            button("Decline").on_click(answer(false)),
        ))
        .gap(10.0)]
    }

    fn forget_number(&self) {
        if self.asked_number.replace(false) {
            self.number.set(None);
        }
    }

    /// The number in its groups; asks the chat for it the first time, off the window's thread.
    fn number(&self, chat: &Arc<dyn Chat>) -> View {
        if !self.asked_number.replace(true) {
            let (chat, number) = (chat.clone(), self.number.clone());
            background(move || chat.safety_number().map_err(|e| e.to_string()), move |n| number.set(Some(n)));
        }
        match self.number.get() {
            None => row((spinner(), text("Working out the number...").grow())).gap(12.0),
            Some(Err(why)) => text(why).color(theme::now().danger),
            Some(Ok(n)) => {
                let line = |g: Vec<String>| row(each(g, |five| text(five).size(20.0).medium().center().width(80.0))).gap(12.0).justify(Justify::Center);
                card((label("Your safety number"), col(each(groups(&n), line)).gap(8.0))).gap(10.0)
            }
        }
    }

    fn compare(&self, sol: &Sol, chat: &Arc<dyn Chat>, status: &ChatStatus, error: Option<View>) -> Vec<View> {
        let changed = status.contact.as_ref().is_some_and(|c| c.key_changed);
        let warning = changed.then(|| text("Their security key changed. Compare the number again before you send anything.").color(theme::now().warn));

        let (s, c, e) = (sol.clone(), chat.clone(), self.error.clone());
        let yes = button("They match").primary().on_click(move || match c.confirm_safety() {
            Ok(()) => {
                e.set(None);
                c.pair_open(false);
                s.back();
            }
            Err(why) => e.set(Some(why.to_string())),
        });
        let (c, e) = (chat.clone(), self.error.clone());
        let no = button("They don't match").danger().on_click(move || match c.unpair() {
            Ok(()) => e.set(Some("Pairing cancelled. Someone may have swapped the codes. Pair again, face to face.".into())),
            Err(why) => e.set(Some(why.to_string())),
        });
        let number = self.number(chat);
        let ready = matches!(self.number.get(), Some(Ok(_)));

        let mut all = vec![note("Hold your two screens side by side, or read the number out on a call you trust. Every digit must be the same. If it is, nobody swapped your codes.")];
        all.extend(warning);
        all.extend(error);
        all.extend([number, yes.disabled(!ready), no]);
        all
    }

    fn paired(&self, sol: &Sol, chat: &Arc<dyn Chat>, status: &ChatStatus) -> Vec<View> {
        let sol = sol.clone();
        vec![
            text(format!("You are paired with {}.", status.name)).bold(),
            note("The safety number was compared. You can check it again at any time."),
            self.number(chat),
            button("Done").primary().on_click(move || sol.back()),
        ]
    }
}

/// A lock drops the pages: pairing stops with them.
impl Drop for PairPage {
    fn drop(&mut self) {
        self.leave();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::{self, MemoryChat};
    use crate::api::{Clock, Contact};

    fn sol(name: &str) -> Sol {
        Sol::new(fakes::parts(crate::files::test_folder(name)))
    }

    fn chats() -> (Arc<MemoryChat>, Arc<dyn Chat>) {
        let clock: Arc<dyn Clock> = Arc::new(fakes::ManualClock::new(1000));
        let chat = Arc::new(MemoryChat::new(Arc::new(fakes::MemoryStore::default()), clock));
        (chat.clone(), chat)
    }

    fn contact(verified: bool, key_changed: bool) -> Contact {
        Contact { device: crate::api::new_uid(), address: String::new(), sign_key: [0; 32], identity: vec![], verified, key_changed, paired_at: 0 }
    }

    /// Draws the page at 360 wide after `script`.
    fn show(sol: &Sol, page: &PairPage, chat: &Arc<dyn Chat>, script: &str) {
        let (sol, chat) = (sol.clone(), chat.clone());
        let (pixels, w, _) = App::new("t").size(360.0, 740.0).theme(theme::wear(Default::default())).render_after(move || page.body(&sol, &chat), script).unwrap();
        assert_eq!(w, 360);
        assert!(pixels.iter().any(|p| *p != pixels[0]));
    }

    #[test]
    fn the_step_follows_the_chat() {
        let (memory, chat) = chats();
        let mut status = chat.status();
        let at = |status: &ChatStatus, state: PairState| step(status, &state, false);
        assert_eq!(at(&status, PairState::Idle), Step::Codes);
        assert_eq!(step(&status, &PairState::Idle, true), Step::Paste);
        assert_eq!(at(&status, PairState::Failed("They declined.".into())), Step::Codes);
        assert_eq!(at(&status, PairState::Asking { since: 0 }), Step::Waiting);
        assert_eq!(at(&status, PairState::Asked { name: Some("Ann".into()) }), Step::Request(Some("Ann".into())));
        assert_eq!(at(&status, PairState::Compare), Step::Compare);
        for (c, want) in [(contact(false, false), Step::Compare), (contact(true, true), Step::Compare), (contact(true, false), Step::Paired)] {
            status.contact = Some(c);
            assert_eq!(at(&status, PairState::Done), want);
        }
        memory.close();
    }

    #[test]
    fn the_number_is_shown_in_twelve_groups() {
        let g = groups(&"1234567890".repeat(6));
        assert_eq!((g.len(), g.iter().all(|r| r.len() == 3)), (4, true));
        assert_eq!(g[0], ["12345", "67890", "12345"]);
        assert_eq!(lines(&"x".repeat(140)).split('\n').count(), 4);
    }

    #[test]
    fn every_step_draws_and_the_answers_reach_the_chat() {
        let sol = sol("pair-steps");
        let (memory, chat) = chats();
        let page = PairPage::new(&sol);
        show(&sol, &page, &chat, "");
        show(&sol, &page, &chat, "click:Paste their code");
        assert!(page.pasting.get());
        page.pasted.set("abc".into());
        show(&sol, &page, &chat, "click:Send request");
        // The stand-in chat has no network: the page says why and stays.
        assert!(page.error.get().is_some_and(|e| e.contains("still to come")));
        assert!(page.pasting.get());
        page.pasting.set(false);
        page.error.set(None);

        memory.set_pair(PairState::Asking { since: 0 });
        show(&sol, &page, &chat, "click:Cancel");
        assert_eq!(chat.pair_state(), PairState::Idle);

        memory.set_pair(PairState::Asked { name: Some("Ann".into()) });
        show(&sol, &page, &chat, "");
        assert_eq!(page.save_as.get(), "Ann");
        show(&sol, &page, &chat, "click:Decline");
        assert_eq!(chat.pair_state(), PairState::Idle);

        memory.set(|s| s.contact = Some(contact(false, false)));
        memory.set_pair(PairState::Compare);
        show(&sol, &page, &chat, "wait:30");
        assert_eq!(page.number.get(), Some(Ok("12345".repeat(12))));
        show(&sol, &page, &chat, "wait:30; click:They match");
        assert_eq!(chat.pair_state(), PairState::Done);
    }

    #[test]
    fn a_number_that_differs_ends_the_pairing() {
        let sol = sol("pair-differ");
        let clock: Arc<dyn Clock> = Arc::new(fakes::ManualClock::new(1000));
        let memory = Arc::new(MemoryChat::with_contact(Arc::new(fakes::MemoryStore::default()), clock, "Ann"));
        memory.set(|s| s.contact = Some(contact(false, false)));
        let chat: Arc<dyn Chat> = memory.clone();
        let page = PairPage::new(&sol);
        show(&sol, &page, &chat, "wait:30; click:They don't match");
        assert_eq!(chat.status().contact, None);
        assert_eq!(memory.store().contact(), Ok(None));
        assert!(page.error.get().is_some_and(|e| e.starts_with("Pairing cancelled.")));
    }

    #[test]
    fn your_name_is_saved_clean_and_leaving_drops_the_request() {
        let sol = sol("pair-name");
        let (memory, chat) = chats();
        let page = PairPage::new(&sol);
        page.my_name.set("  Ann \n Lee ".into());
        PairPage::save_name_now(&chat, &page.my_name, &page.typed);
        assert_eq!(chat.store().meta(meta::MY_NAME).unwrap().as_deref(), Some("Ann Lee"));
        memory.set_pair(PairState::Asked { name: None });
        show(&sol, &page, &chat, "");
        assert!(page.open.borrow().is_some());
        drop(page);
        assert_eq!(chat.pair_state(), PairState::Idle);
    }
}
