//! Messages that are only ever in memory: never in a file, a log, an alert, a backup or for the pet.
//! A test reads this file's source to make sure of it.

use std::sync::{Arc, Mutex, MutexGuard};

use zeroize::Zeroize;

use crate::api::{Clock, OutItem, Uid, VanishMessage, VanishState};
use crate::chat::wire::Payload;

/// One that was not read goes after a day.
pub const UNREAD_FOR: i64 = 86_400_000;
const MOST: usize = 100;

struct Kept {
    message: VanishMessage,
    /// Uptime when it came in here.
    since: i64,
}

impl Kept {
    fn due(&self) -> i64 {
        self.message.goes_at.unwrap_or(self.since + UNREAD_FOR)
    }
    fn start(&mut self, now: i64) {
        self.message.state = VanishState::Read;
        self.message.goes_at = Some(now + i64::from(self.message.seconds) * 1_000);
    }
    /// Overwrites the text, and the picture unless a screen still holds it.
    fn wipe(mut self) {
        self.message.body.zeroize();
        if let Some(bytes) = self.message.photo.as_mut().and_then(Arc::get_mut) {
            bytes.zeroize();
        }
    }
}

#[derive(Default)]
struct Room {
    kept: Vec<Kept>,
    waiting: Vec<OutItem>,
}

impl Room {
    fn add(&mut self, payload: &Payload, from_me: bool, now: i64) {
        let Payload::Vanish { id, at, seconds, body, photo, width, height } = payload else { return };
        if self.kept.iter().any(|k| k.message.id == *id) {
            return;
        }
        let message = VanishMessage {
            id: id.clone(),
            sent_at: *at,
            from_me,
            body: body.clone(),
            photo: photo.clone().map(Arc::new),
            width: *width,
            height: *height,
            seconds: *seconds,
            state: if from_me { VanishState::Waiting } else { VanishState::Delivered },
            goes_at: None,
        };
        self.kept.push(Kept { message, since: now });
        while self.kept.len() > MOST {
            self.kept.remove(0).wipe();
        }
    }

    fn drop_over(&mut self, now: i64) {
        for i in (0..self.kept.len()).rev() {
            if self.kept[i].due() <= now {
                let gone = self.kept.remove(i);
                // One that never got out is not sent after its time either.
                self.waiting.retain_mut(|w| {
                    let same = w.message.as_ref() == Some(&gone.message.id);
                    if same {
                        w.sealed.zeroize();
                    }
                    !same
                });
                gone.wipe();
            }
        }
    }
}

/// Wiped by `clear` and when dropped. All methods may be called from any thread.
pub struct VanishRoom {
    clock: Arc<dyn Clock>,
    room: Mutex<Room>,
}

impl VanishRoom {
    pub fn new(clock: Arc<dyn Clock>) -> Self {
        VanishRoom { clock, room: Mutex::default() }
    }
    fn room(&self) -> MutexGuard<'_, Room> {
        self.room.lock().unwrap_or_else(|e| e.into_inner())
    }
    /// Oldest first, without those whose time is over. At most 100.
    pub fn messages(&self) -> Vec<VanishMessage> {
        let now = self.clock.uptime();
        let mut room = self.room();
        room.drop_over(now);
        room.kept.iter().map(|k| k.message.clone()).collect()
    }
    /// We wrote `payload` (a `Payload::Vanish`); `envelope` waits in `line`.
    pub fn sent(&self, payload: &Payload, envelope: OutItem) {
        let now = self.clock.uptime();
        let mut room = self.room();
        room.waiting.push(envelope);
        room.add(payload, true, now);
    }
    /// It came from the contact. The same id twice counts once.
    pub fn received(&self, payload: &Payload) {
        let now = self.clock.uptime();
        self.room().add(payload, false, now);
    }
    /// It was on screen here. True the first time: then tell the contact.
    pub fn read(&self, id: &str) -> bool {
        let now = self.clock.uptime();
        let mut room = self.room();
        room.drop_over(now);
        let theirs = room.kept.iter_mut().find(|k| k.message.id == id && !k.message.from_me && k.message.goes_at.is_none());
        theirs.map(|k| k.start(now)).is_some()
    }
    /// The contact read these of ours.
    pub fn read_by_them(&self, ids: &[Uid]) {
        let now = self.clock.uptime();
        for k in &mut self.room().kept {
            if k.message.from_me && k.message.goes_at.is_none() && ids.contains(&k.message.id) {
                k.start(now);
            }
        }
    }
    /// Envelopes that wait, in order; they go into one line with the stored outbox.
    pub fn line(&self) -> Vec<OutItem> {
        let now = self.clock.uptime();
        let mut room = self.room();
        room.drop_over(now);
        room.waiting.clone()
    }
    /// One more envelope without a message of its own (`VanishRead`).
    pub fn queue(&self, envelope: OutItem) {
        self.room().waiting.push(envelope);
    }
    /// Their device has the envelope with this id.
    pub fn delivered(&self, envelope: &str) {
        let mut room = self.room();
        let Some(i) = room.waiting.iter().position(|w| w.id == envelope) else { return };
        let mut sent = room.waiting.remove(i);
        sent.sealed.zeroize();
        for k in &mut room.kept {
            if Some(&k.message.id) == sent.message.as_ref() && k.message.state == VanishState::Waiting {
                k.message.state = VanishState::Delivered;
            }
        }
    }
    /// Removes what is over (its time, or 24 hours unread) and gives the milliseconds to the next one.
    pub fn sweep(&self) -> Option<i64> {
        let now = self.clock.uptime();
        let mut room = self.room();
        room.drop_over(now);
        room.kept.iter().map(|k| k.due() - now).min()
    }
    pub fn clear(&self) {
        let mut room = self.room();
        room.kept.drain(..).for_each(Kept::wipe);
        room.waiting.iter_mut().for_each(|w| w.sealed.zeroize());
        room.waiting.clear();
    }
}

impl Drop for VanishRoom {
    fn drop(&mut self) {
        self.clear();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::ManualClock;
    use crate::api::{new_uid, OutKind};

    fn room() -> (Arc<ManualClock>, VanishRoom) {
        let clock = Arc::new(ManualClock::new(0));
        (clock.clone(), VanishRoom::new(clock))
    }
    fn message(body: &str) -> (Uid, Payload) {
        let id = new_uid();
        (id.clone(), Payload::Vanish { id, at: 5, seconds: 10, body: body.into(), photo: None, width: 0, height: 0 })
    }
    fn envelope(id: &str, message: Option<Uid>) -> OutItem {
        OutItem { id: id.into(), kind: OutKind::Message, message, sealed: vec![1, 2], created_at: 7 }
    }
    fn texts(r: &VanishRoom) -> Vec<String> {
        r.messages().into_iter().map(|m| m.body).collect()
    }

    #[test]
    fn its_time_starts_only_when_it_is_read() {
        let (clock, r) = room();
        let (id, m) = message("psst");
        r.received(&m);
        clock.pass(3_600_000);
        r.sweep();
        assert_eq!(texts(&r), ["psst"]);
        assert!(r.read(&id));
        assert!(!r.read(&id), "only told once");
        clock.pass(9_999);
        assert_eq!(r.sweep(), Some(1));
        clock.pass(1);
        assert_eq!(r.sweep(), None);
        assert!(texts(&r).is_empty());
    }

    #[test]
    fn ours_goes_when_they_have_read_it() {
        let (clock, r) = room();
        let (id, m) = message("mine");
        r.sent(&m, envelope("e1", Some(id.clone())));
        assert_eq!(r.messages()[0].state, VanishState::Waiting);
        assert!(!r.read(&id), "one's own is not read here");
        r.delivered("e1");
        assert_eq!(r.messages()[0].state, VanishState::Delivered);
        assert!(r.line().is_empty());
        r.read_by_them(&[id]);
        assert_eq!(r.sweep(), Some(10_000));
        assert_eq!(r.messages()[0].state, VanishState::Read);
        clock.pass(10_000);
        assert!(r.messages().is_empty());
    }

    #[test]
    fn a_picture_is_wiped_or_let_go_when_it_goes() {
        let (_, r) = room();
        r.received(&Payload::Vanish { id: new_uid(), at: 0, seconds: 10, body: String::new(), photo: Some(vec![9; 3]), width: 1, height: 1 });
        let held = r.messages()[0].photo.clone().unwrap();
        r.clear();
        assert_eq!(Arc::strong_count(&held), 1, "the room lets go of it");
    }

    #[test]
    fn unread_ones_go_after_a_day_and_an_unsent_one_is_never_sent_then() {
        let (clock, r) = room();
        let (id, m) = message("late");
        r.sent(&m, envelope("e1", Some(id)));
        r.queue(envelope("e2", None));
        clock.pass(UNREAD_FOR - 1);
        assert_eq!(texts(&r), ["late"]);
        clock.pass(1);
        assert_eq!(r.sweep(), None);
        assert!(texts(&r).is_empty());
        assert_eq!(r.line().iter().map(|w| w.id.clone()).collect::<Vec<_>>(), ["e2"], "the read notice still goes");
    }

    #[test]
    fn setting_the_wall_clock_changes_nothing() {
        let (clock, r) = room();
        let (id, m) = message("a");
        r.received(&m);
        r.read(&id);
        clock.set(1_000_000_000);
        assert_eq!(texts(&r), ["a"]);
    }

    #[test]
    fn a_full_lock_ends_everything() {
        let (_, r) = room();
        r.received(&message("a").1);
        let (id, m) = message("b");
        r.sent(&m, envelope("e", Some(id)));
        r.clear();
        assert!(r.messages().is_empty() && r.line().is_empty());
    }

    #[test]
    fn the_same_one_twice_counts_once_and_only_a_hundred_stay() {
        let (_, r) = room();
        let (_, m) = message("first");
        r.received(&m);
        r.received(&m);
        assert_eq!(r.messages().len(), 1);
        for _ in 0..100 {
            r.received(&message("more").1);
        }
        assert_eq!(r.messages().len(), 100);
        assert!(!texts(&r).contains(&"first".to_string()));
    }

    #[test]
    fn nothing_that_stores_or_learns_from_the_chat_knows_about_it() {
        let src = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("src");
        fn walk(dir: &std::path::Path, found: &mut Vec<String>) {
            for path in std::fs::read_dir(dir).into_iter().flatten().flatten().map(|e| e.path()) {
                if path.is_dir() {
                    walk(&path, found);
                } else if std::fs::read_to_string(&path).is_ok_and(|s| s.to_lowercase().contains("vanish")) {
                    found.push(path.display().to_string());
                }
            }
        }
        let mut found = vec![];
        for part in ["store", "together", "pet", "import", "platform", "media", "map"] {
            walk(&src.join(part), &mut found);
        }
        for file in ["backup.rs", "files.rs", "vault.rs", "session.rs"] {
            let text = std::fs::read_to_string(src.join(file)).unwrap();
            if text.to_lowercase().contains("vanish") {
                found.push(file.into());
            }
        }
        assert!(found.is_empty(), "disappearing messages are known to: {found:?}");
        // And the room itself has no way to write anything down.
        let room = include_str!("vanish_room.rs").split("#[cfg(test)]").next().unwrap();
        for word in ["std::fs", "File::", "Store", "Prefs", "println", "eprintln", "log::", "dbg!"] {
            assert!(!room.contains(word), "{word}");
        }
    }
}
