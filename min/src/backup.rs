//! One file with the history, opened by passphrase and secret code on any device.
//!
//! The file is 16 random bytes and then one sealed block: no name and no header, so it says nothing
//! about itself. Inside is a version number and the history as store changes. No key of this device
//! takes part (it would be lost with the device), so the passphrase is stretched harder than the
//! one of the vault.

use std::collections::HashSet;
use std::sync::atomic::{AtomicUsize, Ordering::SeqCst};

use zeroize::{Zeroize, Zeroizing};

use crate::api::{kinds, meta, Change, Fault, Message, MessageKind, Millis, Result, Status, Store};
use crate::crypto::{self, Cost, Key};
use crate::store::codec;

const VERSION: u8 = 1;
const SALT: usize = 16;
/// Twice the work of the vault.
const COST: Cost = Cost { log_n: 17, r: 8, p: 2 };
const PURPOSE: &str = "sol-backup-v1";

/// The small values that are history too: the names and the pet's memory. Settings of this device
/// (the number for SOS, direct calls and the like) stay here.
const NAMES: [&str; 3] = [meta::MY_NAME, meta::CONTACT_NAME, meta::IMPORTED_NAME];
const PET: [&str; 7] = ["pet_memory", "pet_diary", "pet_ratings", "pet_nick_you", "pet_nick_contact", "pet_view_3d", "pet_notices_chat"];
const SHARED: [&str; 17] = [
    kinds::ANSWER, kinds::MOOD, kinds::DATE, kinds::DATE_REMOVED, kinds::SINCE, kinds::REACTION, kinds::LETTER, kinds::LETTER_OPENED, kinds::TOUCH,
    kinds::BUCKET, kinds::BUCKET_DONE, kinds::BUCKET_GONE, kinds::THIS_OR_THAT, kinds::INSIGHTS_ON, kinds::INSIGHT, kinds::PET_NOTE, kinds::PET_NOTE_FOUND,
];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Restored {
    pub messages: usize,
    pub media: usize,
}

static BUSY: AtomicUsize = AtomicUsize::new(0);

#[allow(dead_code)] // for the lock on leaving, which waits for Min's events
/// A backup is being made or read, so Sol should not lock for lying still.
pub fn running() -> bool {
    BUSY.load(SeqCst) > 0
}

struct Busy;

impl Busy {
    fn start() -> Self {
        BUSY.fetch_add(1, SeqCst);
        Busy
    }
}

impl Drop for Busy {
    fn drop(&mut self) {
        BUSY.fetch_sub(1, SeqCst);
    }
}

/// `sol-backup-20261231.bin`, by the local date.
pub fn file_name(now: Millis) -> String {
    let day = chrono::DateTime::from_timestamp_millis(now).unwrap_or_default().with_timezone(&chrono::Local);
    day.format("sol-backup-%Y%m%d.bin").to_string()
}

fn key_for(passphrase: &str, code: &str, salt: &[u8], cost: Cost) -> Result<Key> {
    let secret = Zeroizing::new(format!("{}\n{code}", *crate::vault::normalise(passphrase)));
    let stretched = crypto::stretch(secret.as_bytes(), salt, cost)?;
    Ok(crypto::derive(&stretched[..], salt, PURPOSE))
}

/// The whole backup as bytes: messages, attachments, pet events, shared items, and the small values
/// `pet_*`, `my_name`, `contact_name`, `imported_name`. No keys, contact, outbox, places or tiles. Slow.
pub fn write(store: &dyn Store, passphrase: &str, code: &str) -> Result<Vec<u8>> {
    write_with(store, passphrase, code, COST)
}

fn write_with(store: &dyn Store, passphrase: &str, code: &str, cost: Cost) -> Result<Vec<u8>> {
    let _busy = Busy::start();
    let mut inside = Zeroizing::new(vec![VERSION]);
    let mut add = |change: Change| codec::encode(&change, &mut inside);
    for mut message in store.latest(usize::MAX)? {
        if message.shortened {
            message.body = store.full_body(message.row)?;
        }
        let media = matches!(message.kind, MessageKind::Voice | MessageKind::Photo);
        let attachment = match &message.uid {
            Some(uid) if media => store.attachment(uid)?,
            _ => None,
        };
        // The numbers of this store mean nothing in another.
        add(Change::AddMessage(Message { row: 0, shortened: false, ..message }));
        if let Some(a) = attachment {
            add(Change::PutAttachment(a));
        }
    }
    for event in store.pet_events()? {
        add(Change::AddPet(event));
    }
    for kind in SHARED {
        for item in store.shared(kind)? {
            add(Change::AddShared(item));
        }
    }
    for key in NAMES.into_iter().chain(PET) {
        if let Some(value) = store.meta(key)? {
            add(Change::SetMeta(key.into(), Some(value)));
        }
    }
    let salt: [u8; SALT] = crypto::random();
    let key = key_for(passphrase, code, &salt, cost)?;
    let mut file = salt.to_vec();
    file.extend_from_slice(&crypto::seal(&key, PURPOSE, &inside));
    Ok(file)
}

/// Adds what is missing; a second time adds nothing. Unsent messages come back as history.
/// `Ok(None)`: wrong passphrase or code, or not a backup; nothing was added. Slow.
pub fn restore(store: &dyn Store, file: &[u8], passphrase: &str, code: &str) -> Result<Option<Restored>> {
    restore_with(store, file, passphrase, code, COST)
}

fn restore_with(store: &dyn Store, file: &[u8], passphrase: &str, code: &str, cost: Cost) -> Result<Option<Restored>> {
    let _busy = Busy::start();
    let Some((salt, sealed)) = file.split_at_checked(SALT) else { return Ok(None) };
    let key = key_for(passphrase, code, salt, cost)?;
    // The seal covers the whole file: a damaged copy gives nothing, not a part.
    let Ok(mut inside) = crypto::open(&key, PURPOSE, sealed) else { return Ok(None) };
    let done = merge(store, &inside);
    inside.zeroize();
    done.map(Some)
}

fn merge(store: &dyn Store, inside: &[u8]) -> Result<Restored> {
    match inside.split_first() {
        Some((&VERSION, rest)) => {
            let mut theirs = vec![];
            codec::decode(rest, &mut |change, _| theirs.push(change))?;
            let (mut changes, mut new_media) = (vec![], HashSet::new());
            for change in theirs {
                match change {
                    Change::AddMessage(m) => {
                        // Waiting to be sent on the old device: it has no outbox here, so it is history now.
                        let status = m.status.filter(|s| *s != Status::Queued);
                        changes.push(Change::AddMessage(Message { row: 0, status, ..m }));
                    }
                    Change::PutAttachment(a) => {
                        if store.attachment(&a.uid).map_or(true, |there| there.is_none()) {
                            new_media.insert(a.uid.clone());
                        }
                        changes.push(Change::PutAttachment(a));
                    }
                    Change::AddPet(_) | Change::AddShared(_) => changes.push(change),
                    Change::SetMeta(ref key, Some(_)) if NAMES.contains(&key.as_str()) || key.starts_with("pet_") => changes.push(change),
                    // Nothing else may come out of a backup.
                    _ => {}
                }
            }
            let before = store.count()?;
            store.commit(changes)?;
            Ok(Restored { messages: store.count()?.saturating_sub(before), media: new_media.len() })
        }
        Some((&v, _)) if v > VERSION => Err(Fault::Other("This backup was made by a newer version. Update the app first.".into())),
        _ => Err(Fault::Damaged),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::MemoryStore;
    use crate::api::{Attachment, Care, Contact, OutItem, OutKind, PetEvent, SharedItem, Source};
    use crate::files::test_folder;

    /// Little work, so that the tests are quick.
    const CHEAP: Cost = Cost { log_n: 14, r: 8, p: 1 };
    const PASS: &str = "a long test passphrase";
    const CODE: &str = "739148";

    fn old() -> MemoryStore {
        let s = MemoryStore::default();
        let photo = Message { kind: MessageKind::Photo, status: Some(Status::Delivered), ..Message::mine("m3".into(), 30, "") };
        s.commit(vec![
            Change::AddMessage(Message { status: Some(Status::Delivered), ..Message::mine("m1".into(), 10, "hello from the old phone") }),
            Change::AddMessage(Message::mine("m2".into(), 20, format!("still waiting to send {}", "x".repeat(900)))),
            Change::AddMessage(photo),
            Change::AddMessage(Message { uid: None, status: None, source: Source::WhatsApp, ..Message::mine("x".into(), 5, "imported line") }),
            Change::PutAttachment(Attachment { uid: "m3".into(), kind: MessageKind::Photo, ms: 0, width: 4, height: 3, wave: String::new(), data: vec![1, 2, 3, 4] }),
            Change::AddPet(PetEvent { id: "p".into(), at: 1, by_me: true, care: Care::Feed, species: None, name: None }),
            Change::AddShared(SharedItem { id: "s".into(), at: 1, by_me: false, kind: kinds::MOOD.into(), data: "{}".into() }),
            Change::SetMeta("pet_memory".into(), Some("{\"days\":40}".into())),
            Change::SetMeta(meta::CONTACT_NAME.into(), Some("Kiwi".into())),
            Change::SetMeta(meta::SOS_NUMBER.into(), Some("+911234567890".into())),
            Change::Enqueue(OutItem { id: "o".into(), kind: OutKind::Message, message: Some("m2".into()), sealed: vec![9], created_at: 1 }),
            Change::SetContact(Some(Contact { device: "d".into(), address: String::new(), sign_key: [1; 32], identity: vec![2], verified: true, key_changed: false, paired_at: 3 })),
            Change::SetRatchet("session".into(), Some(vec![5])),
        ])
        .unwrap();
        s
    }

    fn backup() -> Vec<u8> {
        write_with(&old(), PASS, CODE, CHEAP).unwrap()
    }

    fn back(s: &dyn Store, file: &[u8], pass: &str, code: &str) -> Result<Option<Restored>> {
        restore_with(s, file, pass, code, CHEAP)
    }

    #[test]
    fn a_backup_brings_back_the_history_and_nothing_else() {
        let file = backup();
        for secret in ["hello from the old phone", "Kiwi", "pet_memory", "sol", "Sol"] {
            assert!(!file.windows(secret.len()).any(|w| w == secret.as_bytes()), "{secret}");
        }
        let dir = test_folder("backup-new");
        let new = crate::store::open(&dir, &Key::new([4; 32])).unwrap();
        assert_eq!(back(&*new, &file, PASS, CODE), Ok(Some(Restored { messages: 4, media: 1 })));
        let all = new.latest(10).unwrap();
        assert_eq!(all.iter().map(|m| m.sent_at).collect::<Vec<_>>(), [5, 10, 20, 30]);
        assert_eq!(new.full_body(all[2].row).unwrap().chars().count(), 922);
        // What never left the old device is history now, not something to send.
        assert_eq!(all.iter().map(|m| m.status).collect::<Vec<_>>(), [None, Some(Status::Delivered), None, Some(Status::Delivered)]);
        assert_eq!(new.attachment("m3").unwrap().unwrap().data, [1, 2, 3, 4]);
        assert_eq!((new.pet_events().unwrap().len(), new.shared(kinds::MOOD).unwrap().len()), (1, 1));
        assert_eq!(new.meta("pet_memory").unwrap().as_deref(), Some("{\"days\":40}"));
        assert_eq!(new.meta(meta::CONTACT_NAME).unwrap().as_deref(), Some("Kiwi"));
        // Settings, keys, the outbox and the contact stay behind.
        assert_eq!((new.meta(meta::SOS_NUMBER), new.contact(), new.ratchet("session")), (Ok(None), Ok(None), Ok(None)));
        assert_eq!(new.outbox(), Ok(vec![]));
        assert_eq!(back(&*new, &file, PASS, CODE), Ok(Some(Restored { messages: 0, media: 0 })));
        assert_eq!(new.count(), Ok(4));
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn what_is_here_stays_and_the_names_and_the_pet_come_from_the_backup() {
        let file = backup();
        let new = MemoryStore::default();
        new.commit(vec![
            Change::AddMessage(Message::mine("own".into(), 15, "written here")),
            Change::AddMessage(Message { status: Some(Status::Seen), ..Message::mine("m1".into(), 10, "hello from the old phone") }),
            Change::SetMeta(meta::CONTACT_NAME.into(), Some("Plum".into())),
            Change::SetMeta(meta::SOS_NUMBER.into(), Some("112233".into())),
        ])
        .unwrap();
        assert_eq!(back(&new, &file, PASS, CODE), Ok(Some(Restored { messages: 3, media: 1 })));
        assert_eq!(new.message("m1").unwrap().unwrap().status, Some(Status::Seen));
        assert_eq!(new.meta(meta::CONTACT_NAME).unwrap().as_deref(), Some("Kiwi"));
        assert_eq!(new.meta(meta::SOS_NUMBER).unwrap().as_deref(), Some("112233"));
    }

    #[test]
    fn a_damaged_file_adds_nothing_at_all() {
        let file = backup();
        let new = MemoryStore::default();
        for at in [20, file.len() / 2, file.len() - 5, 0] {
            let mut broken = file.clone();
            broken[at] ^= 1;
            assert_eq!(back(&new, &broken, PASS, CODE), Ok(None), "{at}");
        }
        for short in [&file[..file.len() * 2 / 3], &file[..10], &[]] {
            assert_eq!(back(&new, short, PASS, CODE), Ok(None));
        }
        assert_eq!((new.count(), new.version()), (Ok(0), 0));
    }

    #[test]
    fn the_wrong_passphrase_or_code_opens_nothing() {
        let file = backup();
        let new = MemoryStore::default();
        assert_eq!(back(&new, &file, "a long test passphrasE", CODE), Ok(None));
        assert_eq!(back(&new, &file, PASS, "739149"), Ok(None));
        assert_eq!(new.version(), 0);
    }

    #[test]
    fn a_newer_format_says_so() {
        let salt = [0; SALT];
        let key = key_for(PASS, CODE, &salt, CHEAP).unwrap();
        let file = [&salt[..], &crypto::seal(&key, PURPOSE, &[VERSION + 1])].concat();
        assert!(matches!(back(&MemoryStore::default(), &file, PASS, CODE), Err(Fault::Other(_))));
    }

    #[test]
    fn the_real_cost_works_and_the_name_has_the_date() {
        let file = write(&old(), PASS, CODE).unwrap();
        assert!(restore(&MemoryStore::default(), &file, PASS, CODE).unwrap().is_some());
        let name = file_name(1_767_225_600_000);
        assert!(name.len() == "sol-backup-20260101.bin".len() && name.starts_with("sol-backup-202") && name.ends_with(".bin"), "{name}");
    }

    #[test]
    fn another_keyboards_spelling_of_the_passphrase_opens_the_backup() {
        // The same words as one code point per letter and as letters followed by their marks.
        let (composed, decomposed) = ("க\u{bca}ஞ்சம் café", "க\u{bc6}\u{bbe}ஞ்சம் cafe\u{301}");
        for (made, typed) in [(composed, decomposed), (decomposed, composed)] {
            let file = write_with(&old(), made, CODE, CHEAP).unwrap();
            assert!(back(&MemoryStore::default(), &file, typed, CODE).unwrap().is_some());
        }
    }
}
