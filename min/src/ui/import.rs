//! Brings in an exported chat: choose the file, pick the chat, say who you are, done.

use std::cell::Cell;
use std::path::{Path, PathBuf};
use std::rc::Rc;
use std::sync::Arc;

use chrono::{DateTime, Local};
use min_ui::prelude::*;

use crate::ui::signal::Signal;

use crate::api::{Fault, Millis, Source, Store};
use crate::import::{self, Export};
use crate::theme;
use crate::ui::pair::frame;
use crate::ui::Sol;

/// File endings the picker offers.
const KINDS: &str = "txt zip json";
/// Most names offered as "which one is you".
const MOST_SENDERS: usize = 6;

const NOT_A_CHAT: &str = "That file doesn't look like a WhatsApp or Instagram chat export.";
const NOT_SAVED: &str = "Couldn't save the messages. Nothing was changed.";

#[derive(Clone)]
enum Step {
    Choose,
    Reading,
    PickChat(Arc<Vec<Export>>),
    PickMe(Arc<Export>),
    Saving,
    /// `file`: the export, where Sol could delete it.
    Done { added: usize, total: usize, file: Option<PathBuf> },
    Failed(&'static str),
}

pub struct ImportPage {
    offset: Signal<f32>,
    step: Signal<Step>,
    /// Whether deleting the export worked; `None` before it was tried.
    deleted: Signal<Option<bool>>,
    /// The export being imported, where Sol could delete it.
    chosen: Signal<Option<PathBuf>>,
    /// Goes up when the page is left, so that late answers are dropped.
    run: Rc<Cell<u64>>,
}

fn note(words: impl Into<String>) -> View {
    text(words.into()).color(theme::now().muted)
}

fn source_name(source: Source) -> &'static str {
    match source {
        Source::WhatsApp => "WhatsApp",
        Source::Instagram => "Instagram",
        Source::Sol => "Sol",
    }
}

fn day(at: Millis) -> String {
    DateTime::from_timestamp_millis(at).map_or_else(String::new, |t| t.with_timezone(&Local).format("%-d %b %Y").to_string())
}

fn messages(n: usize) -> String {
    format!("{n} {}", if n == 1 { "message" } else { "messages" })
}

/// The first and last day of a chat.
fn range(chat: &Export) -> String {
    let on = |line: Option<&import::Line>| line.map_or_else(String::new, |l| day(l.at));
    let (first, last) = (on(chat.lines.first()), on(chat.lines.last()));
    if first == last {
        first
    } else {
        format!("{first} – {last}")
    }
}

/// Sol can remove a file it has a real path to; not one behind an Android address.
fn deletable(path: Option<&Path>) -> Option<PathBuf> {
    path.filter(|p| !p.starts_with("content:") && p.is_file()).map(Path::to_path_buf)
}

/// Saves the chat and says how many messages are new, and how many there are now. Slow.
fn save(store: &dyn Store, chat: &Export, me: &str) -> Result<(usize, usize), Fault> {
    let before = store.count()?;
    store.commit(chat.changes(me))?;
    let total = store.count()?;
    Ok((total - before, total))
}

/// One choice: a title, a line under it, and the whole card can be pressed.
fn choice(title: String, detail: String, pick: impl Fn() + 'static) -> View {
    card((text(title).bold(), note(detail))).gap(4.0).on_click(pick)
}

impl ImportPage {
    pub fn new(_sol: &Sol) -> Self {
        ImportPage { offset: Signal::new(0.0), step: Signal::new(Step::Choose), deleted: Signal::new(None), chosen: Signal::new(None), run: Rc::default() }
    }

    /// Call when another page shows: the next visit starts at the beginning.
    pub fn leave(&self) {
        if !matches!(self.step.get(), Step::Choose) {
            self.run.set(self.run.get() + 1);
            self.step.set(Step::Choose);
            self.deleted.set(None);
        }
    }

    /// Reads the chosen file off the window's thread.
    fn read(step: Signal<Step>, run: Rc<Cell<u64>>, chosen: Signal<Option<PathBuf>>, file: File) {
        let now = run.get();
        step.set(Step::Reading);
        chosen.set(deletable(file.path()));
        background(
            move || file.read().ok().and_then(|bytes| import::read(&bytes).ok()),
            move |chats| {
                if run.get() == now {
                    step.set(match chats {
                        Some(mut c) if c.len() == 1 => Step::PickMe(Arc::new(c.remove(0))),
                        Some(c) => Step::PickChat(Arc::new(c)),
                        None => Step::Failed(NOT_A_CHAT),
                    });
                }
            },
        );
    }

    pub fn view(&self, sol: &Sol) -> View {
        self.body(sol, sol.store().ok())
    }

    fn body(&self, sol: &Sol, store: Option<Arc<dyn Store>>) -> View {
        let parts: Vec<View> = match self.step.get() {
            Step::Choose => self.choose(sol),
            Step::Reading => vec![row((spinner(), text("Reading the export...").grow())).gap(12.0)],
            Step::Saving => vec![row((spinner(), text("Encrypting and saving...").grow())).gap(12.0)],
            Step::PickChat(chats) => {
                let mut all = vec![heading("Which conversation?"), note("Pick the conversation to bring in.")];
                for (i, chat) in chats.iter().enumerate() {
                    let (step, chats) = (self.step.clone(), chats.clone());
                    let detail = format!("{} · {}", messages(chat.lines.len()), range(chat));
                    all.push(choice(chat.title.clone(), detail, move || step.set(Step::PickMe(Arc::new(chats[i].clone())))));
                }
                all
            }
            Step::PickMe(chat) => self.pick_me(&chat, store),
            Step::Done { added, total, file } => self.done(added, total, file),
            Step::Failed(why) => {
                let step = self.step.clone();
                vec![text(why).color(theme::now().danger), button("Try again").primary().on_click(move || step.set(Step::Choose))]
            }
        };
        let (sol, step, run, deleted) = (sol.clone(), self.step.clone(), self.run.clone(), self.deleted.clone());
        let back = Box::new(move || {
            run.set(run.get() + 1);
            step.set(Step::Choose);
            deleted.set(None);
            sol.back();
        });
        frame(&self.offset, "Import a chat", Some(back), parts)
    }

    fn choose(&self, sol: &Sol) -> Vec<View> {
        let sol = sol.clone();
        let (step, run, deleted, chosen) = (self.step.clone(), self.run.clone(), self.deleted.clone(), self.chosen.clone());
        let pick = button("Choose export file").primary().on_click(move || {
            let (step, run, chosen) = (step.clone(), run.clone(), chosen.clone());
            deleted.set(None);
            sol.picking();
            open_file(KINDS, move |file| Self::read(step, run, chosen, file));
        });
        let mut all = vec![note("Bring an old conversation in. Every message keeps its date and time.")];
        all.extend([
            heading("From WhatsApp"),
            note("Open the chat, then the menu > More > Export chat > Without media (on iPhone: tap the name at the top > Export chat). Save the file, then choose it here."),
            heading("From Instagram"),
            note("Settings > Accounts Center > Your information and permissions > Download your information. Choose only Messages, format JSON. Instagram tells you when the download is ready, which can take days. Choose the .zip here."),
            pick,
            label("Text only for now: photos, videos and voice notes show as \"media not imported\".").muted(),
        ]);
        all
    }

    fn pick_me(&self, chat: &Arc<Export>, store: Option<Arc<dyn Store>>) -> Vec<View> {
        let mut all = vec![
            text(format!("{} from {}, {}.", messages(chat.lines.len()), source_name(chat.source), range(chat))),
            heading("Which one is you?"),
            note("Your messages go on the right, the other person's on the left."),
        ];
        for (sender, count) in chat.senders().into_iter().take(MOST_SENDERS) {
            let (store, chat, step, run, chosen) = (store.clone(), chat.clone(), self.step.clone(), self.run.clone(), self.chosen.clone());
            all.push(choice(sender.clone(), messages(count), move || {
                let Some(store) = store.clone() else { return step.set(Step::Failed(NOT_SAVED)) };
                step.set(Step::Saving);
                let (chat, me, step, run, now, chosen) = (chat.clone(), sender.clone(), step.clone(), run.clone(), run.get(), chosen.clone());
                background(
                    move || save(&*store, &chat, &me),
                    move |saved| {
                        if run.get() == now {
                            step.set(match saved {
                                Ok((added, total)) => Step::Done { added, total, file: chosen.get() },
                                Err(_) => Step::Failed(NOT_SAVED),
                            });
                        }
                    },
                );
            }));
        }
        all
    }

    fn done(&self, added: usize, total: usize, file: Option<PathBuf>) -> Vec<View> {
        let result = if added == 0 {
            "These messages were already here, so nothing was added.".to_string()
        } else {
            format!("Added {}. Your chat now holds {total}.", messages(added))
        };
        let mut all = vec![heading("Imported"), text(result)];
        all.extend(self.remove_offer(file));
        let (step, deleted) = (self.step.clone(), self.deleted.clone());
        all.push(button("Import another").on_click(move || {
            step.set(Step::Choose);
            deleted.set(None);
        }));
        all
    }

    /// The export is readable by anyone, so Sol offers to delete it.
    fn remove_offer(&self, file: Option<PathBuf>) -> Vec<View> {
        let warning = note("The export file is not encrypted. Delete it so that no readable copy is left.");
        let after = match (self.deleted.get(), file) {
            (Some(true), _) => text("Export file deleted.").color(theme::now().good),
            (Some(false), _) | (None, None) => text("Sol can't delete it from here. Delete it in your Files app.").color(theme::now().warn),
            (None, Some(path)) => {
                let deleted = self.deleted.clone();
                button("Delete the export file for good").danger().on_click(move || {
                    let (path, deleted) = (path.clone(), deleted.clone());
                    background(move || std::fs::remove_file(path).is_ok(), move |ok| deleted.set(Some(ok)));
                })
            }
        };
        vec![warning, after]
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes;
    use crate::import::Line;

    fn chat(title: &str) -> Export {
        let line = |at, sender: &str| Line { at, sender: sender.into(), text: "hi".into(), media: false };
        Export { source: Source::WhatsApp, title: title.into(), lines: vec![line(1_000_000_000_000, "Priya"), line(1_000_000_060_000, "Arun"), line(1_000_600_000_000, "Priya")] }
    }

    fn sol(name: &str) -> Sol {
        Sol::new(fakes::parts(crate::files::test_folder(name)))
    }

    fn show(sol: &Sol, page: &ImportPage, store: &Arc<dyn Store>, script: &str) {
        let (sol, store) = (sol.clone(), store.clone());
        let (pixels, w, _) = App::new("t").size(360.0, 740.0).theme(theme::wear(Default::default())).render_after(move || page.body(&sol, Some(store.clone())), script).unwrap();
        assert_eq!(w, 360);
        assert!(pixels.iter().any(|p| *p != pixels[0]));
    }

    #[test]
    fn choosing_a_chat_and_a_name_saves_it() {
        let sol = sol("import-steps");
        let page = ImportPage::new(&sol);
        let store: Arc<dyn Store> = Arc::new(fakes::MemoryStore::default());
        show(&sol, &page, &store, "");
        page.step.set(Step::PickChat(Arc::new(vec![chat("Priya"), chat("Friend")])));
        show(&sol, &page, &store, "click:Priya");
        assert!(matches!(page.step.get(), Step::PickMe(c) if c.title == "Priya"));
        show(&sol, &page, &store, "click:Arun; wait:60");
        assert!(matches!(page.step.get(), Step::Done { added: 3, total: 3, file: None }));
        show(&sol, &page, &store, "click:Import another");
        assert!(matches!(page.step.get(), Step::Choose));
        page.step.set(Step::Failed(NOT_A_CHAT));
        show(&sol, &page, &store, "click:Try again");
        assert!(matches!(page.step.get(), Step::Choose));
    }

    #[test]
    fn the_same_chat_twice_adds_nothing() {
        let store = fakes::MemoryStore::default();
        assert_eq!(save(&store, &chat("x"), "Arun"), Ok((3, 3)));
        assert_eq!(save(&store, &chat("x"), "Arun"), Ok((0, 3)));
        store.close();
        assert_eq!(save(&store, &chat("x"), "Arun"), Err(Fault::Locked));
    }

    #[test]
    fn leaving_starts_over() {
        let page = ImportPage::new(&sol("import-leave"));
        page.step.set(Step::Saving);
        page.leave();
        assert!(matches!(page.step.get(), Step::Choose));
        assert_eq!(page.run.get(), 1);
    }

    #[test]
    fn only_a_real_file_can_be_deleted() {
        let dir = crate::files::test_folder("import-delete");
        std::fs::create_dir_all(&dir).unwrap();
        let file = dir.join("chat.txt");
        assert_eq!(deletable(Some(&file)), None);
        std::fs::write(&file, "x").unwrap();
        assert_eq!(deletable(Some(&file)), Some(file.clone()));
        assert_eq!(deletable(Some(Path::new("content://provider/1"))), None);
        assert_eq!(deletable(None), None);
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn the_export_can_be_deleted() {
        let sol = sol("import-remove");
        let page = ImportPage::new(&sol);
        let dir = crate::files::test_folder("import-remove-file");
        std::fs::create_dir_all(&dir).unwrap();
        let file = dir.join("chat.txt");
        std::fs::write(&file, "x").unwrap();
        let (p, f) = (&page, file.clone());
        App::new("t").size(360.0, 500.0).render_after(move || col(p.remove_offer(Some(f.clone()))), "click:Delete the export file for good; wait:60").unwrap();
        assert!(!file.exists());
        assert_eq!(page.deleted.get(), Some(true));
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn the_range_names_one_day_once() {
        let mut c = chat("x");
        assert!(range(&c).contains('–'));
        c.lines.truncate(2);
        assert!(!range(&c).contains('–'));
    }
}
