//! Finds photos by what they show and voice messages by what they are about, for the search of the chats.
//!
//! Each gets a meaning: numbers that tell what it is about, made on this device while the search is open. They are kept
//! sealed with the messages, under `find:` and the message's id. The words of a voice message are not kept.

use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::SeqCst};
use std::sync::Arc;
use std::time::Duration;

use base64::engine::general_purpose::STANDARD;
use base64::Engine;
use min_ui::prelude::*;

use crate::ui::signal::Signal;

use crate::ai::ears::Ears;
use crate::ai::fetch::Stand;
use crate::ai::find::{self, Finder, Meaning, Picture};
use crate::api::{Change, Message, MessageKind, Store};
use crate::media::photo;
use crate::theme;
use crate::together::day_of;
use crate::ui::media::{loose, Media};
use crate::ui::{chat_format as format, language, Page, Sol};

/// In front of what is kept. Another model needs another mark; then all are made again.
const MARK: &str = "1:";
/// Shorter questions say too little.
const SHORT: usize = 3;
/// So long nothing was typed before it looks.
const PAUSE: Duration = Duration::from_millis(400);
/// Kept together, because every commit makes the pages read again.
const TOGETHER: usize = 8;
/// Voice messages are looked for among so many messages.
const LOOKED_AT: usize = 1000;
const PHOTOS: usize = 6;
const VOICES: usize = 4;

fn key(uid: &str) -> String {
    format!("find:{uid}")
}
fn written(all: &[Meaning]) -> String {
    let bytes: Vec<u8> = all.iter().flat_map(|m| m.bytes()).collect();
    format!("{MARK}{}", STANDARD.encode(bytes))
}
/// `None` when there is none of this model yet. Empty for what could not be read.
fn kept(store: &dyn Store, uid: &str) -> Option<Vec<Meaning>> {
    let all = store.meta(&key(uid)).ok()??;
    Meaning::read(&STANDARD.decode(all.strip_prefix(MARK)?).ok()?)
}

/// What can be looked for: photos, then voice messages, each with the newest first.
fn all(store: &dyn Store) -> (Vec<Message>, Vec<Message>) {
    let there = |m: &Message| m.uid.is_some() && !m.media_missing;
    let photos = store.photos().unwrap_or_default().into_iter().filter(there).collect();
    let voices = store.latest(LOOKED_AT).unwrap_or_default().into_iter().rev().filter(|m| m.kind == MessageKind::Voice && there(m)).collect();
    (photos, voices)
}

/// Those that fit `question`, the best first.
fn fitting(store: &dyn Store, question: &Meaning, messages: Vec<Message>, most: usize) -> Vec<Message> {
    // `nearest` takes the later one of two that fit as well: the newest has to be last.
    let known: Vec<(Message, Vec<Meaning>)> = messages.into_iter().rev().filter_map(|m| kept(store, m.uid.as_deref()?).filter(|k| !k.is_empty()).map(|k| (m, k))).collect();
    let meanings: Vec<&[Meaning]> = known.iter().map(|k| k.1.as_slice()).collect();
    find::nearest(question, &meanings, find::FLOOR, most).into_iter().map(|(i, _)| known[i].0.clone()).collect()
}

/// Gives a meaning to all that have none. `make`: `None` ends the work, an empty one is for what cannot be read.
fn learn(store: &dyn Store, messages: &[Message], going: &dyn Fn() -> bool, make: &dyn Fn(&Message) -> Option<Vec<Meaning>>) {
    let mut ready = Vec::new();
    for m in messages {
        let Some(uid) = m.uid.as_deref().filter(|u| kept(store, u).is_none()) else { continue };
        if !going() {
            break;
        }
        let Some(meaning) = make(m) else { break };
        ready.push(Change::SetMeta(key(uid), Some(written(&meaning))));
        if ready.len() == TOGETHER && store.commit(std::mem::take(&mut ready)).is_err() {
            return;
        }
    }
    if !ready.is_empty() {
        let _ = store.commit(ready);
    }
}

fn of_photo(store: &dyn Store, finder: &Finder, m: &Message) -> Option<Vec<Meaning>> {
    // The store says no when Sol was locked meanwhile: that is no fault of the photo.
    let Some(file) = store.attachment(m.uid.as_deref()?).ok()? else { return Some(Vec::new()) };
    let Ok(frame) = photo::open(&file.data) else { return Some(Vec::new()) };
    finder.picture(Picture { rgba: &frame.rgba, width: frame.width as usize, height: frame.height as usize }).ok().map(|m| vec![m])
}
fn of_voice(store: &dyn Store, finder: &Finder, ears: &Ears, language: Option<&str>, m: &Message) -> Option<Vec<Meaning>> {
    let Some(file) = store.attachment(m.uid.as_deref()?).ok()? else { return Some(Vec::new()) };
    let Some(sound) = loose(&file.data) else { return Some(Vec::new()) };
    let words = ears.words(&sound, language).ok()?;
    if words.trim().is_empty() {
        return Some(Vec::new());
    }
    finder.words(&words).ok().map(|m| vec![m])
}

#[derive(Default, Clone)]
struct Found {
    query: String,
    photos: Vec<Message>,
    voices: Vec<Message>,
}

pub struct Seek {
    media: Media,
    found: Signal<Found>,
    /// The number of the newest question; an older one ends.
    asked: Arc<AtomicU64>,
    /// What was asked last, and the store it was asked of.
    last: std::cell::RefCell<(String, u64)>,
    /// A question waits: the work on new photos lets it go first.
    waiting: Arc<AtomicBool>,
    /// Taken back when the search is closed: the work ends.
    learning: std::cell::RefCell<Option<Arc<AtomicBool>>>,
}

impl Drop for Seek {
    fn drop(&mut self) {
        self.rest();
    }
}

impl Seek {
    pub fn new(sol: &Sol) -> Self {
        Seek { media: Media::new(sol), found: Signal::new(Found::default()), asked: Arc::default(), last: Default::default(), waiting: Arc::default(), learning: Default::default() }
    }

    /// The search is closed: all work for it ends after the photo it is at.
    pub fn rest(&self) {
        if let Some(going) = self.learning.take() {
            going.store(false, SeqCst);
        }
        self.asked.fetch_add(1, SeqCst);
        self.last.take();
        if !self.found.with(|f| f.query.is_empty()) {
            self.found.set(Found::default());
        }
    }

    /// An opened photo.
    pub fn over(&self, sol: &Sol) -> Option<View> {
        self.media.over(sol)
    }

    fn learn(&self, sol: &Sol) {
        if self.learning.borrow().is_some() {
            return;
        }
        let Ok(store) = sol.store() else { return };
        let on = Arc::new(AtomicBool::new(true));
        *self.learning.borrow_mut() = Some(on.clone());
        let (finder, waiting) = (sol.mind.finder.clone(), self.waiting.clone());
        let ears = (sol.ears.stand() == Stand::Ready).then(|| (sol.ears.clone(), language::chosen(sol).map(|l| l.0)));
        std::thread::spawn(move || {
            let going = || {
                while waiting.load(SeqCst) && on.load(SeqCst) {
                    std::thread::sleep(Duration::from_millis(30));
                }
                on.load(SeqCst)
            };
            let (photos, voices) = all(&*store);
            learn(&*store, &photos, &going, &|m| of_photo(&*store, &finder, m));
            if let Some((ears, language)) = ears {
                learn(&*store, &voices, &going, &|m| of_voice(&*store, &finder, &ears, language, m));
            }
            if !on.load(SeqCst) {
                finder.close();
            }
        });
    }

    fn ask(&self, sol: &Sol, query: &str) {
        let Ok(store) = sol.store() else { return };
        let now = (query.to_string(), store.version());
        if *self.last.borrow() == now {
            return;
        }
        *self.last.borrow_mut() = now;
        let turn = self.asked.fetch_add(1, SeqCst) + 1;
        let (finder, asked, waiting, newest, found, query) = (sol.mind.finder.clone(), self.asked.clone(), self.waiting.clone(), self.asked.clone(), self.found.clone(), query.to_string());
        background(
            move || {
                std::thread::sleep(PAUSE);
                if asked.load(SeqCst) != turn {
                    return None;
                }
                waiting.store(true, SeqCst);
                let question = finder.question(&query);
                waiting.store(false, SeqCst);
                let question = question.ok()?;
                let (photos, voices) = all(&*store);
                Some(Found { photos: fitting(&*store, &question, photos, PHOTOS), voices: fitting(&*store, &question, voices, VOICES), query })
            },
            move |got| {
                if let Some(got) = got.filter(|_| newest.load(SeqCst) == turn) {
                    found.set(got);
                }
            },
        );
    }

    /// What fits the search, or nothing when the model is not there.
    pub fn view(&self, sol: &Sol, query: &str) -> Option<View> {
        if sol.mind.sight.stand() != Stand::Ready {
            return None;
        }
        self.learn(sol);
        if query.chars().count() < SHORT {
            return None;
        }
        self.ask(sol, query);
        // The last answer stays while the next one is looked for, so that nothing flickers.
        self.shown(sol, &self.found.get())
    }

    fn shown(&self, sol: &Sol, found: &Found) -> Option<View> {
        let p = theme::now();
        let today = day_of(sol.parts.clock.now());
        let photos = (!found.photos.is_empty()).then(|| {
            let lines: Vec<View> = found.photos.chunks(3).map(|three| row(three.iter().map(|m| self.media.thumbnail(sol, m)).collect::<Vec<_>>()).gap(8.0)).collect();
            col((label("Photos").pad_xy(0.0, 8.0), col(lines).gap(8.0))).pad_xy(14.0, 0.0)
        });
        let voices = (!found.voices.is_empty()).then(|| {
            let lines: Vec<View> = found
                .voices
                .iter()
                .map(|m| {
                    let sol = sol.clone();
                    let who = if m.from_me { "Voice message from you" } else { "Voice message to you" };
                    row((text(who).size(14.0).color(p.text).grow(), text(format::day_name(day_of(m.sent_at), today)).size(12.0).color(p.muted))).pad_xy(14.0, 10.0).on_click(move || sol.go(Page::Chat))
                })
                .collect();
            col((label("Voice messages").pad_xy(14.0, 8.0), col(lines)))
        });
        (photos.is_some() || voices.is_some()).then(|| col((photos, voices)).gap(6.0))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::MemoryStore;
    use crate::api::{new_uid, Attachment};
    use std::cell::Cell;

    /// A meaning that points along one of its numbers.
    fn along(i: usize) -> Meaning {
        let mut bytes = [0u8; find::WIDE];
        bytes[i] = 127;
        Meaning::read(&bytes).unwrap()[0]
    }
    fn photo_at(at: i64) -> Message {
        Message { kind: MessageKind::Photo, ..Message::theirs(new_uid(), at, "") }
    }

    #[test]
    fn a_meaning_is_kept_and_read_back() {
        let s = MemoryStore::default();
        assert_eq!(kept(&s, "a").map(|k| k.len()), None);
        s.commit(vec![Change::SetMeta(key("a"), Some(written(&[along(3), along(4)])))]).unwrap();
        assert!(kept(&s, "a").unwrap() == [along(3), along(4)]);
        s.commit(vec![Change::SetMeta(key("a"), Some(written(&[])))]).unwrap();
        assert_eq!(kept(&s, "a").map(|k| k.len()), Some(0));
        // Of another model, or damaged: made again.
        for other in ["2:AAAA", "1:AAAA", "1:%"] {
            s.commit(vec![Change::SetMeta(key("a"), Some(other.into()))]).unwrap();
            assert!(kept(&s, "a").is_none(), "{other}");
        }
    }

    #[test]
    fn each_photo_is_looked_at_once_and_the_fitting_ones_come_out() {
        let s = MemoryStore::default();
        let photos: Vec<Message> = (1..=20).map(photo_at).collect();
        s.commit(photos.iter().cloned().map(Change::AddMessage).collect()).unwrap();
        let made = Cell::new(0);
        let make = |m: &Message| {
            made.set(made.get() + 1);
            Some(if m.sent_at == 9 { Vec::new() } else { vec![along(m.sent_at as usize % 5)] })
        };
        // Stopped after ten: those are not lost.
        let left = Cell::new(10);
        learn(&s, &all(&s).0, &|| left.replace(left.get() - 1) > 0, &make);
        assert_eq!(made.get(), 10);
        learn(&s, &all(&s).0, &|| true, &make);
        learn(&s, &all(&s).0, &|| true, &make);
        assert_eq!(made.get(), 20);
        let found = fitting(&s, &along(4), all(&s).0, 3);
        // 9 could not be read; of those that fit as well the newest come first.
        assert_eq!(found.iter().map(|m| m.sent_at).collect::<Vec<_>>(), [19, 14, 4]);
        assert!(fitting(&s, &along(77), all(&s).0, 3).is_empty());
    }

    #[test]
    fn a_fault_of_the_model_marks_nothing() {
        let s = MemoryStore::default();
        s.commit(vec![Change::AddMessage(photo_at(1))]).unwrap();
        learn(&s, &all(&s).0, &|| true, &|_| None);
        assert!(kept(&s, all(&s).0[0].uid.as_deref().unwrap()).is_none());
    }

    /// With the real files: `SIGHT=<folder> PHOTO=<picture> cargo test --release real_photo -- --ignored --nocapture`.
    #[test]
    #[ignore]
    fn a_real_photo_is_found_through_the_store() {
        let finder = Finder::new(std::env::var("SIGHT").unwrap().into());
        let data = std::fs::read(std::env::var("PHOTO").unwrap()).unwrap();
        let s = MemoryStore::default();
        let m = photo_at(1);
        let ready = photo::prepare(&photo::open(&data).unwrap()).unwrap();
        let file = Attachment { uid: m.uid.clone().unwrap(), kind: MessageKind::Photo, ms: 0, width: ready.width, height: ready.height, wave: String::new(), data: ready.file };
        s.commit(vec![Change::AddMessage(m), Change::PutAttachment(file)]).unwrap();
        learn(&s, &all(&s).0, &|| true, &|m| of_photo(&s, &finder, m));
        for q in std::env::var("ASK").unwrap_or_else(|_| "purple flowers|a contract".into()).split('|') {
            println!("{q}: {}", fitting(&s, &finder.question(q).unwrap(), all(&s).0, 3).len());
        }
    }
}
