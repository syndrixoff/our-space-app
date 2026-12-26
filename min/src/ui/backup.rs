//! Makes and restores the backup file. Both ask for the passphrase and the secret code.

use min_ui::prelude::*;

use crate::ui::signal::Signal;
use zeroize::Zeroizing;

use crate::api::Fault;
use crate::backup::{self, Restored};
use crate::crypto;
use crate::guard::route::Screen;
use crate::guard::secret;
use crate::theme;
use crate::ui::{self, Sol};

#[derive(Clone)]
pub struct BackupPage {
    offset: Signal<f32>,
    /// The dialog that asks for passphrase and code.
    asking: Signal<bool>,
    /// The file to restore from; `None` while a backup is to be made.
    chosen: Signal<Option<File>>,
    passphrase: Signal<String>,
    code: Signal<String>,
    /// Why the dialog did not go on.
    wrong: Signal<String>,
    /// How the last backup went.
    note: Signal<String>,
    busy: Signal<bool>,
}

/// What to say after a backup was written and read back, and whether the file is to be removed.
fn verdict(read: std::result::Result<Vec<u8>, String>, written: [u8; 32]) -> (&'static str, bool) {
    match read {
        Ok(bytes) if crypto::sha256(&bytes) == written => ("Backup saved. It opens only in this app, with your passphrase and code.", false),
        Ok(_) => ("Couldn't make the backup: the copy differs from what was written. Try another place.", true),
        Err(_) => ("Backup saved, but it could not be read back to check it.", false),
    }
}

fn restored(n: Restored) -> String {
    let s = |n: usize| if n == 1 { "" } else { "s" };
    format!("Restored {} message{} and {} photo{} and voice note{}.", n.messages, s(n.messages), n.media, s(n.media), s(n.media))
}

impl BackupPage {
    pub fn new(_sol: &Sol) -> Self {
        BackupPage {
            offset: Signal::new(0.0),
            asking: Signal::new(false),
            chosen: Signal::new(None),
            passphrase: Signal::new(String::new()),
            code: Signal::new(String::new()),
            wrong: Signal::new(String::new()),
            note: Signal::new(String::new()),
            busy: Signal::new(false),
        }
    }

    fn ask(&self, file: Option<File>) {
        self.clear();
        self.wrong.set(String::new());
        self.note.set(String::new());
        self.chosen.set(file);
        self.asking.set(true);
    }

    fn clear(&self) {
        self.passphrase.set(String::new());
        self.code.set(String::new());
    }

    fn ready(&self) -> bool {
        !self.busy.get() && self.passphrase.with(|p| !p.is_empty()) && self.code.with(|c| secret::is_valid(c))
    }

    fn fail(&self, why: impl Into<String>) {
        self.busy.set(false);
        self.wrong.set(why.into());
    }

    fn submit(&self, sol: &Sol) {
        if !self.ready() {
            return;
        }
        let (passphrase, code) = (Zeroizing::new(self.passphrase.get()), Zeroizing::new(self.code.get()));
        match self.chosen.get() {
            Some(file) => self.restore(sol, file, passphrase, code),
            None => self.check(sol, passphrase, code),
        }
    }

    /// A backup only for who knows both: a backup made with a mistyped one would never open.
    fn check(&self, sol: &Sol, passphrase: Zeroizing<String>, code: Zeroizing<String>) {
        let wait = sol.guard.throttle.seconds_left();
        if wait > 0 {
            return self.fail(format!("Wait {wait} seconds before you try the passphrase again."));
        }
        self.busy.set(true);
        self.wrong.set(String::new());
        let (session, typed) = (sol.session.clone(), passphrase.clone());
        let (page, sol) = (self.clone(), sol.clone());
        background(
            move || session.check(&typed),
            move |right| match right {
                // Closed while it was checked: the person does not want it any more.
                _ if !page.asking.get() => page.busy.set(false),
                Err(e) => page.fail(e.to_string()),
                Ok(false) => {
                    sol.guard.throttle.failed();
                    page.fail("That's not your passphrase.");
                }
                Ok(true) => {
                    sol.guard.throttle.reset();
                    let (page, after) = (page.clone(), sol.clone());
                    sol.try_code(&code.clone(), move |right| if right { page.make(&after, passphrase, code) } else { page.fail("That's not the code.") });
                }
            },
        );
    }

    fn make(&self, sol: &Sol, passphrase: Zeroizing<String>, code: Zeroizing<String>) {
        let store = match sol.store() {
            Ok(store) => store,
            Err(e) => return self.fail(e.to_string()),
        };
        self.asking.set(false);
        self.clear();
        self.note.set("Making the backup…".into());
        let (page, sol) = (self.clone(), sol.clone());
        let name = backup::file_name(sol.parts.clock.now());
        background(
            move || backup::write(&*store, &passphrase, &code),
            move |made| {
                page.busy.set(false);
                let bytes = match made {
                    Ok(bytes) => bytes,
                    Err(e) => return page.note.set(format!("Couldn't make the backup. {e}")),
                };
                // Sol was locked meanwhile: no window of the system may come up over the code screen.
                if sol.screen() != Screen::Home {
                    return;
                }
                let written = crypto::sha256(&bytes);
                // Nothing tells when the person cancels, so this note has to be true then too.
                page.note.set("Choose where to keep the backup. Nothing is saved until you do.".into());
                sol.picking();
                save_file(&name, bytes, move |file| {
                    if file.path().is_none() {
                        return page.note.set("Backup downloaded. It opens only in this app, with your passphrase and code.".into());
                    }
                    let path = file.path().map(|p| p.to_path_buf());
                    background(
                        move || verdict(file.read(), written),
                        move |(words, remove)| {
                            if let Some(path) = path.filter(|_| remove) {
                                // A path the system only lends (Android) cannot be removed this way.
                                let _ = std::fs::remove_file(path);
                            }
                            page.note.set(words.into());
                        },
                    );
                });
            },
        );
    }

    fn restore(&self, sol: &Sol, file: File, passphrase: Zeroizing<String>, code: Zeroizing<String>) {
        let store = match sol.store() {
            Ok(store) => store,
            Err(e) => return self.fail(e.to_string()),
        };
        self.busy.set(true);
        self.wrong.set(String::new());
        let (page, sol) = (self.clone(), sol.clone());
        background(
            move || {
                let bytes = file.read().map_err(|_| Fault::Other("That file could not be read.".into()))?;
                backup::restore(&*store, &bytes, &passphrase, &code)
            },
            move |done| match done {
                Ok(None) => page.fail("That passphrase and code don't open this file."),
                Err(e) => page.fail(e.to_string()),
                Ok(Some(n)) => {
                    page.busy.set(false);
                    page.asking.set(false);
                    page.clear();
                    if sol.screen() == Screen::Home {
                        toast(restored(n));
                        // The pet reads its memory again, and all pages read the history again.
                        sol.session.quick_lock();
                        sol.vault_opened();
                    }
                }
            },
        );
    }

    pub fn view(&self, sol: &Sol) -> View {
        let restoring = self.chosen.with(Option::is_some);
        let (start, open, cancel) = (self.clone(), self.clone(), self.asking.clone());
        let (go, enter, inside, inside_too) = (self.clone(), self.clone(), sol.clone(), sol.clone());
        let busy = self.busy.get();
        let form = col((
            heading(if restoring { "Restore" } else { "Back up" }),
            text(if restoring {
                "The passphrase and code you had when you made this backup. What is here stays; the history in the backup is added to it."
            } else {
                "Your passphrase and secret code, as they are now. The backup opens only with these two."
            })
            .muted(),
            password(&self.passphrase, "Passphrase"),
            password(&self.code, "Secret code").on_submit(move || enter.submit(&inside)),
            self.wrong.with(|w| (!w.is_empty()).then(|| text(w.clone()).color(theme::now().danger))),
            button(if restoring { "Restore" } else { "Choose a place" })
                .primary()
                .busy(busy)
                .disabled(!self.ready())
                .on_click(move || go.submit(&inside_too)),
            button("Cancel").ghost().disabled(busy).on_click(move || cancel.set(false)),
        ))
        .gap(12.0);
        let picker = sol.clone();
        ui::page(
            sol,
            &self.offset,
            "Back up and restore",
            (
                text("Your messages, photos, voice notes, shared things and your pet's memory, in one file that only this app can open, with your passphrase and code. Forget them and nobody can ever open it."),
                text("It holds no keys and no pairing: on a new device you pair again, then restore.").muted(),
                button("Back up").primary().disabled(busy).on_click(move || start.ask(None)),
                button("Restore from a backup").disabled(busy).on_click(move || {
                    let page = open.clone();
                    picker.picking();
                    open_file("", move |file| page.ask(Some(file)));
                }),
                self.note.with(|n| (!n.is_empty()).then(|| text(n.clone()))),
                dialog(&self.asking, form),
            ),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_an_equal_copy_counts_as_saved() {
        let written = crypto::sha256(b"backup");
        assert!(matches!(verdict(Ok(b"backup".to_vec()), written), (w, false) if w.starts_with("Backup saved.")));
        assert!(verdict(Ok(b"backu".to_vec()), written).1);
        assert!(!verdict(Err("gone".into()), written).1);
    }

    #[test]
    fn the_button_waits_for_a_passphrase_and_a_whole_code() {
        let dir = crate::files::test_folder("ui-backup");
        let sol = Sol::new(crate::api::fakes::parts(dir));
        let page = BackupPage::new(&sol);
        page.ask(None);
        page.passphrase.set("something".into());
        page.code.set("12345".into());
        assert!(!page.ready());
        page.code.set("123456".into());
        assert!(page.ready());
        page.ask(None);
        assert!(!page.ready() && page.passphrase.get().is_empty());
        assert_eq!(restored(Restored { messages: 1, media: 2 }), "Restored 1 message and 2 photos and voice notes.");
    }
}
