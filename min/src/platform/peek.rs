//! Photos of someone who guesses the code: off by default, only on phones, sealed at once, at most five.

use std::fs;
use std::path::PathBuf;
use std::sync::{mpsc, Arc, Mutex};
use std::thread;
use std::time::Duration;

use chrono::{DateTime, Local};

use crate::api::{Attachment, Camera, Chat, Clock, Facing, Fault, Frame, MessageKind, Millis, Parts, Permit, Result, Sealer};
use crate::files::Prefs;
use crate::guard::tries::PeekWatch;
use crate::media::photo::{self, Ready};

/// Key in `Prefs`; "1" is on.
pub const KEY: &str = "peek";
/// Most that wait. The first ones are the ones worth having.
const MOST: usize = 5;
const PURPOSE: &str = "sol-peek-v1";
const CAMERA_WAIT: Duration = Duration::from_secs(8);
/// Time, width, height in front of the picture.
const HEAD: usize = 16;

/// One at a time may write or send, so nothing goes out twice.
static BUSY: Mutex<()> = Mutex::new(());

pub struct Peek {
    folder: PathBuf,
    prefs: Arc<Prefs>,
    clock: Arc<dyn Clock>,
    camera: Arc<dyn Camera>,
    sealer: Arc<dyn Sealer>,
}

impl Peek {
    pub fn new(parts: &Parts, prefs: Arc<Prefs>) -> Self {
        Peek { folder: parts.folder.join("pk"), prefs, clock: parts.clock.clone(), camera: parts.camera.clone(), sealer: parts.sealer.clone() }
    }
    /// Whether this device can do it at all. Computers cannot: hide the setting.
    pub fn possible(&self) -> bool {
        cfg!(target_os = "android")
    }
    /// Switched on, and the camera is still allowed.
    pub fn on(&self) -> bool {
        self.prefs.get(KEY).as_deref() == Some("1") && self.camera.permit() == Permit::Granted
    }
    pub fn set(&self, on: bool) -> std::io::Result<()> {
        self.prefs.set(KEY, on.then_some("1"))
    }
    /// Someone is guessing: takes one photo and keeps it sealed. Without a photo if the camera does
    /// not answer in 8 seconds. Does nothing when switched off. Slow.
    pub fn take(&self) -> Result<()> {
        if !self.possible() || !self.on() {
            return Ok(());
        }
        let at = self.clock.now();
        let photo = self.photograph().and_then(|frame| photo::prepare(&frame).ok());
        self.keep(at, photo.as_ref())
    }

    fn photograph(&self) -> Option<Frame> {
        let (send, got) = mpsc::channel();
        let camera = self.camera.clone();
        // A camera that never answers must not swallow the warning.
        thread::spawn(move || {
            let _ = send.send(camera.photo(Facing::Front));
        });
        got.recv_timeout(CAMERA_WAIT).ok()?.ok()
    }

    /// The waiting files, oldest first: `.pk` waits whole, `.told` waits with its photo only.
    fn files(&self) -> Vec<(Millis, PathBuf)> {
        let mut found: Vec<(Millis, PathBuf)> = fs::read_dir(&self.folder).into_iter().flatten().flatten().filter_map(|entry| {
            let path = entry.path();
            let kind = path.extension()?.to_str()?;
            if kind != "pk" && kind != "told" {
                return None;
            }
            Some((path.file_stem()?.to_str()?.parse().ok()?, path))
        }).collect();
        found.sort();
        found
    }

    fn keep(&self, at: Millis, photo: Option<&Ready>) -> Result<()> {
        let _one = BUSY.lock().unwrap_or_else(|e| e.into_inner());
        // Left half written by a crash.
        for path in fs::read_dir(&self.folder).into_iter().flatten().flatten().map(|e| e.path()) {
            if path.extension().is_some_and(|e| e == "part") {
                let _ = fs::remove_file(path);
            }
        }
        if self.files().len() >= MOST {
            return Ok(());
        }
        let mut plain = zeroize::Zeroizing::new(at.to_be_bytes().to_vec());
        plain.extend(photo.map_or(0, |p| p.width).to_be_bytes());
        plain.extend(photo.map_or(0, |p| p.height).to_be_bytes());
        plain.extend(photo.map_or(&[][..], |p| &p.file));
        let sealed = self.sealer.seal(PURPOSE, &plain)?;
        crate::files::write(&self.folder.join(format!("{at}.pk")), &sealed).map_err(|e| Fault::Other(format!("Could not save: {e}.")))
    }

    /// Sends what waits, oldest first, each as a warning with its time and then the photo. Slow.
    pub fn send(&self, chat: &dyn Chat) -> Result<()> {
        let _one = BUSY.lock().unwrap_or_else(|e| e.into_inner());
        for (at, path) in self.files() {
            let sealed = fs::read(&path).map_err(|e| Fault::Other(format!("Could not read: {e}.")))?;
            let plain = match self.sealer.open(PURPOSE, &sealed) {
                Ok(p) if p.len() >= HEAD => zeroize::Zeroizing::new(p),
                // Nobody can ever read it.
                Ok(_) | Err(Fault::Damaged) => {
                    let _ = fs::remove_file(&path);
                    continue;
                }
                Err(e) => return Err(e),
            };
            let number = |from: usize| u32::from_be_bytes([plain[from], plain[from + 1], plain[from + 2], plain[from + 3]]);
            let picture = &plain[HEAD..];
            let mut waits = path.clone();
            if path.extension().is_some_and(|e| e == "pk") {
                chat.send(&warning(at, !picture.is_empty()), None)?;
                // The words are on their way: if the photo fails now, only the photo is tried again.
                waits = path.with_extension("told");
                if fs::rename(&path, &waits).is_err() {
                    waits = path;
                }
            }
            if !picture.is_empty() {
                chat.send_media(Attachment { uid: String::new(), kind: MessageKind::Photo, ms: 0, width: number(8), height: number(12), wave: String::new(), data: picture.to_vec() })?;
            }
            let _ = fs::remove_file(&waits);
        }
        Ok(())
    }

    #[cfg(test)]
    /// Times of those that wait.
    pub fn waiting(&self) -> Vec<Millis> {
        self.files().into_iter().map(|f| f.0).collect()
    }
}

fn warning(at: Millis, with_photo: bool) -> String {
    let time = DateTime::from_timestamp_millis(at).map_or_else(String::new, |t| t.with_timezone(&Local).format("%H:%M on %-d %B").to_string());
    let photo = if with_photo { "This is who was holding it:" } else { "The camera couldn't take a photo." };
    format!("Warning: someone tried to get into Sol on my device at {time}, with {} wrong tries. {photo}", PeekWatch::LIMIT)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::{self, MemoryChat, MemoryStore};
    use crate::api::Store;

    fn made(name: &str) -> (Peek, Parts) {
        let parts = fakes::parts(crate::files::test_folder(name));
        let prefs = Arc::new(Prefs::open(parts.folder.join("settings.json")));
        (Peek::new(&parts, prefs), parts)
    }

    fn picture() -> Ready {
        Ready { file: b"\x89PNG-picture".to_vec(), width: 4, height: 3 }
    }

    #[test]
    fn off_by_default_and_at_most_five_wait() {
        let (peek, parts) = made("peek-five");
        assert!(!peek.on());
        peek.take().unwrap();
        assert!(peek.waiting().is_empty());
        peek.set(true).unwrap();
        assert!(peek.on());
        crate::files::write(&parts.folder.join("pk/1.pk"), b"x").unwrap();
        fs::write(parts.folder.join("pk/2.part"), b"half").unwrap();
        for at in 2..=9 {
            peek.keep(at, None).unwrap();
        }
        assert_eq!(peek.waiting(), [1, 2, 3, 4, 5]);
        assert!(!parts.folder.join("pk/2.part").exists());
        fs::remove_dir_all(&parts.folder).unwrap();
    }

    #[test]
    fn sent_oldest_first_as_words_and_then_the_photo() {
        let (peek, parts) = made("peek-send");
        peek.keep(2000, None).unwrap();
        peek.keep(1000, Some(&picture())).unwrap();
        assert!(!fs::read(parts.folder.join("pk/1000.pk")).unwrap().windows(7).any(|w| w == b"picture"));
        // Nobody paired: everything stays.
        let alone = MemoryChat::new(Arc::new(MemoryStore::default()), parts.clock.clone());
        assert!(peek.send(&alone).is_err());
        assert_eq!(peek.waiting(), [1000, 2000]);
        crate::files::write(&parts.folder.join("pk/500.pk"), b"rubbish").unwrap();

        let store = Arc::new(MemoryStore::default());
        let chat = MemoryChat::with_contact(store.clone(), parts.clock.clone(), "Ann");
        peek.send(&chat).unwrap();
        assert!(peek.waiting().is_empty());
        let sent = store.latest(9).unwrap();
        assert_eq!(sent.iter().map(|m| m.kind).collect::<Vec<_>>(), [MessageKind::Text, MessageKind::Photo, MessageKind::Text]);
        assert!(sent[0].body.starts_with("Warning: someone tried to get into Sol") && sent[0].body.ends_with("This is who was holding it:"), "{}", sent[0].body);
        assert!(sent[2].body.ends_with("The camera couldn't take a photo."));
        fs::remove_dir_all(&parts.folder).unwrap();
    }

    #[test]
    fn a_photo_left_behind_goes_without_the_words_again() {
        let (peek, parts) = made("peek-told");
        peek.keep(1000, Some(&picture())).unwrap();
        fs::rename(parts.folder.join("pk/1000.pk"), parts.folder.join("pk/1000.told")).unwrap();
        let store = Arc::new(MemoryStore::default());
        let chat = MemoryChat::with_contact(store.clone(), parts.clock.clone(), "Ann");
        peek.send(&chat).unwrap();
        assert_eq!(store.latest(9).unwrap().iter().map(|m| m.kind).collect::<Vec<_>>(), [MessageKind::Photo]);
        assert!(peek.waiting().is_empty());
        fs::remove_dir_all(&parts.folder).unwrap();
    }
}
