//! Choosing and changing the secret code and the passphrase, and unlocking the vault.

use std::rc::Rc;
use std::thread;
use std::time::Duration;

use min_ui::prelude::*;
use min_ui::Field;

use crate::api::Result;
use crate::guard::route::VaultState;
use crate::guard::secret;
use crate::ui::welcome::WelcomePage;
use crate::platform::peek::Peek;
use crate::theme;
use crate::ui::kit::{self, icons};
use crate::ui::{self, Page, Sol};
use crate::vault::Vault;

/// After this long, say that the work is still going on.
const SLOW: Duration = Duration::from_secs(12);

const CODE_SHAPE: &str = "Use 6 to 12 digits.";
const AVOID: &str = "Avoid birthdays and other dates people know: they are the first things someone would try.";
const NO_VAULT: &str = "Couldn't create the vault. Try again.";
const NO_SAVE: &str = "Could not save. Check the free space.";

/// The fields of one of the three forms.
#[derive(Clone)]
struct Form {
    current: Signal<String>,
    new: Signal<String>,
    again: Signal<String>,
    /// What went wrong, under the fields.
    note: Signal<String>,
    busy: Signal<bool>,
    slow: Signal<bool>,
    /// Counts the starts, so that an old timer says nothing about new work.
    turn: Signal<u64>,
}

impl Form {
    fn new() -> Self {
        let text = || Signal::new(String::new());
        Form { current: text(), new: text(), again: text(), note: text(), busy: Signal::new(false), slow: Signal::new(false), turn: Signal::new(0) }
    }
    /// Marks the start of slow work. False when some is running already.
    fn start(&self) -> bool {
        if self.busy.get() {
            return false;
        }
        self.busy.set(true);
        self.slow.set(false);
        self.note.set(String::new());
        self.turn.update(|n| *n += 1);
        let (me, turn) = (self.clone(), self.turn.get());
        background(|| thread::sleep(SLOW), move |()| {
            if me.busy.get() && me.turn.get() == turn {
                me.slow.set(true);
            }
        });
        true
    }
    fn stop(&self, note: impl Into<String>) {
        self.busy.set(false);
        self.slow.set(false);
        self.note.set(note.into());
    }
    /// Forgets all that was typed.
    fn clear(&self) {
        for s in [&self.current, &self.new, &self.again] {
            s.set(String::new());
        }
        self.stop("");
    }
    fn slow_note(&self) -> Option<View> {
        self.slow.get().then(|| text("This is taking long. The device is busy; wait a little. Nothing is lost.").color(theme::now().warn))
    }
    /// The line under the fields: what is wrong with what is typed, else what went wrong.
    fn problem(&self, typed: Option<&str>) -> View {
        text(typed.map_or_else(|| self.note.get(), str::to_string)).color(theme::now().danger)
    }
}

pub struct LockPage {
    welcome: WelcomePage,
    offset: Signal<f32>,
    /// Setup, the passphrase and unlocking.
    first: Form,
    /// Setup: the code that was chosen; it is kept only when setup ends.
    chosen: Signal<String>,
    code: Form,
    phrase: Form,
    /// The code that opens Sol.
    open: Form,
}

/// What a try of the passphrase led to.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Attempt {
    Right,
    /// Not checked and not counted: seconds still to wait.
    Waiting(u32),
    /// Counted: seconds to wait now.
    Wrong(u32),
    /// The vault cannot be opened or written at all.
    Failed,
}

/// The rule of every passphrase check: the wait first, then the check, then count it.
fn attempt(left: u32, check: impl FnOnce() -> Result<bool>, right: impl FnOnce(), wrong: impl FnOnce() -> u32) -> Attempt {
    if left > 0 {
        return Attempt::Waiting(left);
    }
    match check() {
        Ok(true) => {
            right();
            Attempt::Right
        }
        Ok(false) => Attempt::Wrong(wrong()),
        Err(_) => Attempt::Failed,
    }
}

fn seconds(n: u32) -> String {
    format!("{n} second{}", if n == 1 { "" } else { "s" })
}

fn waiting(n: u32) -> String {
    format!("Too many wrong tries. Wait {}.", seconds(n))
}

/// What is wrong with a new code as typed so far.
fn code_problem(current: &str, new: &str, again: &str) -> Option<&'static str> {
    if !new.is_empty() && !secret::is_valid(new) {
        Some(CODE_SHAPE)
    } else if !new.is_empty() && new == current {
        Some("That's the code you already have.")
    } else if !again.is_empty() && again != new {
        Some("The codes don't match.")
    } else {
        None
    }
}

fn code_ready(current: &str, new: &str, again: &str) -> bool {
    secret::is_valid(new) && new == again && new != current
}

/// What is wrong with a new passphrase as typed so far.
fn phrase_problem(new: &str, again: &str) -> Option<&'static str> {
    if new.is_empty() {
        return None;
    }
    Vault::problem(new).or_else(|| (!again.is_empty() && again != new).then_some("The passphrases don't match."))
}

fn phrase_ready(new: &str, again: &str) -> bool {
    !new.is_empty() && new == again && Vault::problem(new).is_none()
}

/// A field for a code: dots, and the number keys on a phone.
fn code_field(value: &Signal<String>, hint: &str) -> View {
    password(value, hint).field(Field::Number)
}

/// A field for a passphrase. Not marked as a password, so no password manager offers to keep it.
fn phrase_field(value: &Signal<String>, hint: &str) -> View {
    password(value, hint).field(Field::Text)
}

/// Takes the quiet photo when someone is guessing. Does nothing while switched off.
pub(super) fn catch(sol: &Sol) {
    let peek = Peek::new(&sol.parts, sol.prefs.clone());
    let chat = sol.chat().ok();
    background(move || {
        let _ = peek.take();
        if let Some(chat) = chat {
            let _ = peek.send(&*chat);
        }
    }, |()| ());
}

/// Sends the photos that waited for the vault.
fn send_waiting(sol: &Sol) {
    if let Ok(chat) = sol.chat() {
        let peek = Peek::new(&sol.parts, sol.prefs.clone());
        background(move || { let _ = peek.send(&*chat); }, |()| ());
    }
}

/// Keeps the vault (when there is a passphrase to make it with) and then the code. Slow.
fn keep(sol: &Sol, code: Option<String>, passphrase: Option<String>, form: Form) {
    if !form.start() {
        return;
    }
    let (session, guard, sol) = (sol.session.clone(), sol.guard.clone(), sol.clone());
    background(
        move || {
            if let Some(p) = passphrase {
                session.create(&p).map_err(|_| NO_VAULT)?;
            }
            // The code last: until it is kept, the next start begins setup again.
            if let Some(c) = code {
                guard.code.set(&c).map_err(|_| NO_SAVE)?;
            }
            Ok::<(), &str>(())
        },
        move |kept| match kept {
            Ok(()) => {
                form.clear();
                // In the middle of setup the pages stay: they remember the chosen code.
                if sol.guard.code.is_set() {
                    sol.vault_opened();
                }
            }
            Err(why) => form.stop(why),
        },
    );
}

/// The page around a form that stands alone, before the tabs: what it is for on top, the form below.
fn alone(offset: &Signal<f32>, mark: &str, name: &str, about: &str, children: Vec<View>) -> View {
    scroll(offset, col((kit::hero(mark, name, about), col(children).gap(14.0).pad_xy(24.0, 24.0))).gap(0.0).max_width(560.0)).grow()
}

impl LockPage {
    pub fn new(sol: &Sol) -> Self {
        LockPage { welcome: WelcomePage::new(sol), offset: Signal::new(0.0), first: Form::new(), chosen: Signal::new(String::new()), code: Form::new(), phrase: Form::new(), open: Form::new() }
    }

    /// First start: the code, then the passphrase (unless there is a vault already). The code is kept
    /// only at the very end; then Sol asks for it, and the welcome plays when it is first opened.
    pub fn setup(&self, sol: &Sol) -> View {
        let chosen = self.chosen.get();
        if !chosen.is_empty() {
            match sol.session.vault() {
                VaultState::Missing => return self.new_passphrase(sol, false),
                // The last step: the person's own welcome, or the default eyes.
                VaultState::Open => {
                    let (sol2, f) = (sol.clone(), self.first.clone());
                    let done = Rc::new(move || keep(&sol2, Some(chosen.clone()), None, f.clone()));
                    return col((self.welcome.setup_step(sol, done), self.first.problem(None))).grow();
                }
                VaultState::Locked => {}
            }
        }
        let f = &self.first;
        let (new, again) = (f.new.get(), f.again.get());
        let ready = code_ready("", &new, &again);
        let (sol2, f2, chosen) = (sol.clone(), f.clone(), self.chosen.clone());
        let set = move || {
            let (new, again) = (f2.new.get(), f2.again.get());
            if !code_ready("", &new, &again) {
                f2.note.set(code_problem("", &new, &again).unwrap_or(CODE_SHAPE).into());
            } else if sol2.session.vault() == VaultState::Missing {
                f2.clear();
                chosen.set(new);
            } else {
                keep(&sol2, Some(new), None, f2.clone());
            }
        };
        let enter = set.clone();
        alone(&self.offset, icons::LOCK, "Choose your secret code", "You type this code every time you open Sol.", vec![
            code_field(&f.new, "Secret code"),
            code_field(&f.again, "Repeat code").on_submit(enter),
            f.problem(code_problem("", &new, &again)),
            text(AVOID).muted(),
            button("Set code").primary().busy(f.busy.get()).disabled(!ready).on_click(set),
        ])
    }

    /// What Sol shows until the code is typed.
    pub fn enter_code(&self, sol: &Sol) -> View {
        let f = &self.open;
        let typed = f.current.get();
        let (sol2, f2) = (sol.clone(), f.clone());
        let enter = move || {
            let code = f2.current.get();
            if code.is_empty() || !f2.start() {
                return;
            }
            let (sol3, f3, locks) = (sol2.clone(), f2.clone(), sol2.locks());
            sol2.try_code(&code, move |right| {
                if right && sol3.locks() == locks {
                    f3.clear();
                    sol3.open();
                } else {
                    f3.current.set(String::new());
                    f3.stop(if right { "" } else { "Wrong code." });
                }
            });
        };
        let submit = enter.clone();
        alone(&self.offset, icons::SUN, "Sol", "Type your code.", vec![
            code_field(&f.current, "Code").on_submit(submit),
            f.problem(None),
            button("Open").primary().busy(f.busy.get()).disabled(typed.is_empty()).on_click(enter),
        ])
    }

    /// The fields to choose a passphrase with, in setup and when the vault is gone.
    fn new_passphrase(&self, sol: &Sol, can_lock: bool) -> View {
        let f = &self.first;
        let (new, again) = (f.new.get(), f.again.get());
        let ready = phrase_ready(&new, &again);
        let (sol2, f2) = (sol.clone(), f.clone());
        let create = move || {
            let new = f2.new.get();
            if !phrase_ready(&new, &f2.again.get()) {
                return;
            }
            // In setup the code is kept after the welcome step, so that it comes last.
            let phrase = (sol2.session.vault() == VaultState::Missing).then_some(new);
            keep(&sol2, None, phrase, f2.clone());
        };
        let enter = create.clone();
        let lock = sol.clone();
        alone(&self.offset, icons::LOCK, "Choose a passphrase", "It protects everything here. You type it only after a restart or a full lock; the rest of the time your code is enough.", vec![
            phrase_field(&f.new, "Passphrase"),
            phrase_field(&f.again, "Repeat passphrase").on_submit(enter),
            f.problem(phrase_problem(&new, &again)),
            text("If you forget it, nobody can recover your messages. A short sentence is easier to remember than a word.").muted(),
            col((!sol.parts.sealer.bound_to_device()).then(|| text("On this device, someone who copies the app's folder has only your passphrase to guess. Make it long.").muted())),
            button("Create vault").primary().busy(f.busy.get()).disabled(!ready).on_click(create),
            col(f.slow_note()),
            col(can_lock.then(|| button("Lock").ghost().on_click(move || lock.lock()))),
        ])
    }

    /// The code is set but there is no vault.
    pub fn make_passphrase(&self, sol: &Sol) -> View {
        self.new_passphrase(sol, true)
    }

    /// The code was right and the vault is locked.
    pub fn unlock(&self, sol: &Sol) -> View {
        let f = &self.first;
        let (sol2, f2) = (sol.clone(), f.clone());
        let open = move || {
            let typed = f2.current.get();
            if typed.is_empty() || !f2.start() {
                return;
            }
            let (session, guard, sol3, f3) = (sol2.session.clone(), sol2.guard.clone(), sol2.clone(), f2.clone());
            background(
                move || {
                    let mut guessing = false;
                    let got = attempt(
                        guard.throttle.seconds_left(),
                        || session.unlock(&typed),
                        || {
                            guard.throttle.reset();
                            guard.tried(true);
                        },
                        || {
                            guessing = guard.tried(false);
                            guard.throttle.failed()
                        },
                    );
                    (got, guessing)
                },
                move |(got, guessing)| {
                    if guessing {
                        catch(&sol3);
                    }
                    match got {
                        Attempt::Right => {
                            f3.clear();
                            sol3.vault_opened();
                            send_waiting(&sol3);
                        }
                        Attempt::Waiting(n) => f3.stop(waiting(n)),
                        Attempt::Wrong(n) => {
                            f3.current.set(String::new());
                            f3.stop(if n == 0 { "Wrong passphrase.".into() } else { format!("Wrong passphrase. Wait {} before trying again.", seconds(n)) });
                        }
                        Attempt::Failed => f3.stop("This device can't open the vault."),
                    }
                },
            );
        };
        let enter = open.clone();
        let lock = sol.clone();
        alone(&self.offset, icons::LOCK, "Welcome back", "Your passphrase opens your messages after a restart or a full lock.", vec![
            phrase_field(&f.current, "Passphrase").on_submit(enter),
            f.problem(None),
            button("Unlock").primary().busy(f.busy.get()).disabled(f.current.get().is_empty()).on_click(open),
            col(f.slow_note()),
            button("Lock").ghost().on_click(move || lock.lock()),
        ])
    }

    pub fn change_code(&self, sol: &Sol) -> View {
        let f = &self.code;
        let (current, new, again) = (f.current.get(), f.new.get(), f.again.get());
        let ready = !current.is_empty() && code_ready(&current, &new, &again);
        let (sol2, f2) = (sol.clone(), f.clone());
        let change = move || {
            let (current, new, again) = (f2.current.get(), f2.new.get(), f2.again.get());
            if current.is_empty() || !code_ready(&current, &new, &again) {
                return;
            }
            if !secret::is_valid(&current) {
                // Not a code at all: nothing to check or count.
                f2.current.set(String::new());
                f2.note.set("Current code is wrong.".into());
                return;
            }
            if !f2.start() {
                return;
            }
            let (sol3, f3) = (sol2.clone(), f2.clone());
            sol2.try_code(&current, move |right| {
                if !right {
                    let left = sol3.guard.tries_left();
                    f3.current.set(String::new());
                    f3.stop(format!("Current code is wrong ({left} {} left).", if left == 1 { "try" } else { "tries" }));
                    return;
                }
                let guard = sol3.guard.clone();
                background(move || guard.code.set(&new).is_ok(), move |saved| {
                    if !saved {
                        return f3.stop(NO_SAVE);
                    }
                    f3.clear();
                    toast("Code changed.");
                    if sol3.page() == Page::ChangeCode {
                        sol3.back();
                    }
                });
            });
        };
        let enter = change.clone();
        ui::page(sol, &self.offset, "Secret code", vec![
            text("What you type to open Sol.").muted(),
            code_field(&f.current, "Current code"),
            code_field(&f.new, "New code"),
            code_field(&f.again, "Repeat new code").on_submit(enter),
            f.problem(code_problem(&current, &new, &again)),
            text(AVOID).muted(),
            button("Change code").primary().busy(f.busy.get()).disabled(!ready).on_click(change),
        ])
    }

    pub fn change_passphrase(&self, sol: &Sol) -> View {
        let f = &self.phrase;
        let (current, new, again) = (f.current.get(), f.new.get(), f.again.get());
        let ready = !current.is_empty() && phrase_ready(&new, &again);
        let (sol2, f2) = (sol.clone(), f.clone());
        let change = move || {
            let (current, new) = (f2.current.get(), f2.new.get());
            if current.is_empty() || !phrase_ready(&new, &f2.again.get()) || !f2.start() {
                return;
            }
            let (session, guard, sol3, f3) = (sol2.session.clone(), sol2.guard.clone(), sol2.clone(), f2.clone());
            background(
                move || attempt(guard.throttle.seconds_left(), || session.change_passphrase(&current, &new), || guard.throttle.reset(), || guard.throttle.failed()),
                move |got| match got {
                    Attempt::Right => {
                        f3.clear();
                        toast("Passphrase changed.");
                        if sol3.page() == Page::ChangePassphrase {
                            sol3.back();
                        }
                    }
                    Attempt::Waiting(n) => f3.stop(waiting(n)),
                    Attempt::Wrong(n) => {
                        f3.current.set(String::new());
                        f3.stop(if n == 0 { "Current passphrase is wrong.".into() } else { format!("Current passphrase is wrong. Wait {}.", seconds(n)) });
                    }
                    Attempt::Failed => f3.stop("Couldn't change the passphrase. Try again."),
                },
            );
        };
        let enter = change.clone();
        ui::page(sol, &self.offset, "Passphrase", vec![
            text("Your messages stay as they are; only the passphrase that unlocks them changes.").muted(),
            phrase_field(&f.current, "Current passphrase"),
            phrase_field(&f.new, "New passphrase"),
            phrase_field(&f.again, "Repeat new passphrase").on_submit(enter),
            f.problem(phrase_problem(&new, &again)),
            button("Change passphrase").primary().busy(f.busy.get()).disabled(!ready).on_click(change),
            col(f.slow_note()),
        ])
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::{fakes, Fault};
    use std::time::Instant;

    #[test]
    fn the_rules_for_a_new_code() {
        assert_eq!(code_problem("", "", ""), None);
        assert_eq!(code_problem("", "12345", ""), Some(CODE_SHAPE));
        assert_eq!(code_problem("", "1234567890123", ""), Some(CODE_SHAPE));
        assert_eq!(code_problem("", "48291a", ""), Some(CODE_SHAPE));
        assert_eq!(code_problem("482913", "482913", ""), Some("That's the code you already have."));
        assert_eq!(code_problem("", "482913", "48291"), Some("The codes don't match."));
        assert_eq!(code_problem("", "482913", "482913"), None);
        assert!(code_ready("", "123456", "123456") && code_ready("123456", "123456789012", "123456789012"));
        assert!(!code_ready("", "123456", "") && !code_ready("123456", "123456", "123456"));
    }

    #[test]
    fn a_wait_is_neither_checked_nor_counted() {
        let got = attempt(4, || panic!("checked"), || panic!("right"), || panic!("counted"));
        assert_eq!(got, Attempt::Waiting(4));
        let mut counted = 0;
        assert_eq!(attempt(0, || Ok(false), || panic!("right"), || { counted += 1; 2 }), Attempt::Wrong(2));
        assert_eq!(counted, 1);
        let mut reset = false;
        assert_eq!(attempt(0, || Ok(true), || reset = true, || panic!("counted")), Attempt::Right);
        assert!(reset);
        // A vault that cannot be opened is not a wrong passphrase.
        assert_eq!(attempt(0, || Err(Fault::Damaged), || panic!("right"), || panic!("counted")), Attempt::Failed);
        assert_eq!((waiting(1), waiting(300)), ("Too many wrong tries. Wait 1 second.".into(), "Too many wrong tries. Wait 300 seconds.".into()));
    }

    fn until(sol: &Sol, done: impl Fn() -> bool) {
        let start = Instant::now();
        while !done() && start.elapsed() < Duration::from_secs(30) {
            thread::sleep(Duration::from_millis(30));
            draw(sol, "");
        }
        assert!(done());
    }

    fn draw(sol: &Sol, script: &str) {
        let view = sol.clone();
        App::new("t").size(360.0, 740.0).theme(theme::wear(sol.look.get())).nav(&sol.nav).render_after(move || view.view(), script).unwrap();
    }

    #[test]
    fn five_wrong_current_codes_lock_fully() {
        let dir = crate::files::test_folder("lock-change");
        let sol = Sol::new(fakes::parts(dir.clone()));
        sol.guard.code.set("482913").unwrap();
        sol.open();
        sol.draft.set("kept until a full lock".into());
        sol.go(Page::ChangeCode);
        for _ in 0..5 {
            let done = std::rc::Rc::new(std::cell::Cell::new(false));
            let d = done.clone();
            sol.try_code("000000", move |right| {
                assert!(!right);
                d.set(true);
            });
            until(&sol, || done.get());
        }
        assert_eq!(sol.draft.get(), "");
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn the_tries_left_count_those_made_elsewhere_too() {
        let sol = Sol::new(fakes::parts(crate::files::test_folder("lock-tries-left")));
        sol.guard.code.set("482913").unwrap();
        sol.session.create("seven quiet green lamps").unwrap();
        sol.open();
        // Two wrong codes where a copy of a photo or a backup asks for the code.
        sol.guard.try_code("111111");
        sol.guard.try_code("222222");
        let page = LockPage::new(&sol);
        page.code.current.set("333333".into());
        page.code.new.set("765432".into());
        page.code.again.set("765432".into());
        let start = Instant::now();
        let mut script = "click:Change code";
        while page.code.note.get().is_empty() {
            assert!(start.elapsed() < Duration::from_secs(30), "no answer");
            let (p, s) = (&page, &sol);
            App::new("t").size(360.0, 900.0).render_after(|| p.change_code(s), script).unwrap();
            script = "";
            std::thread::sleep(Duration::from_millis(20));
        }
        assert_eq!(page.code.note.get(), "Current code is wrong (2 tries left).");
    }
}
