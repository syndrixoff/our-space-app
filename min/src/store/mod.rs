//! The real [`Store`](crate::api::Store): one log of sealed records, one sealed file per attachment.
//!
//! In the folder: `h.bin` the log, `a/` voice messages and photos, `t/` map pictures, `h.lock` held
//! while the store is open. All text and lists are in memory while it is open; the bytes of photos,
//! voice messages and map pictures are read when asked for.

pub mod codec;
pub mod log;

use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering::SeqCst};
use std::sync::{Mutex, MutexGuard, RwLock, RwLockReadGuard};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use zeroize::Zeroize;

use crate::api::{Attachment, Change, Contact, Fault, Message, MessageKind, Millis, OutItem, OutKind, PetEvent, Place, Result, SharedItem, Source, Status, Store, Uid, SHOWN_CHARS};
use crate::crypto::{self, Key};
use log::Log;

/// Map pictures kept.
const TILES: usize = 4000;
/// The log is written anew when at least this much of it, and half of it, is out of date.
const WASTE: u64 = 1 << 20;
/// About how large one batch of a log written anew gets.
const BATCH: usize = 1 << 20;

/// Opens the data in `folder`, or makes it. Reads the whole log: slow with years of messages.
/// A half-written last batch (power cut) is cut off; damage anywhere else is `Fault::Damaged` and
/// nothing is deleted.
pub fn open(folder: &Path, key: &Key) -> Result<Box<dyn Store>> {
    Ok(Box::new(DiskStore::open(folder, key)?))
}

// ---------------------------------------------------------------- what is in memory

/// Everything in the log, ready to be asked for.
#[derive(Default)]
struct State {
    messages: BTreeMap<(Millis, u64), Message>,
    by_uid: HashMap<Uid, (Millis, u64)>,
    by_row: HashMap<u64, Millis>,
    /// Fingerprints of the imported lines, so a second import adds nothing.
    imported: HashSet<[u8; 32]>,
    next_row: u64,
    /// Without their bytes: those are in the files.
    attachments: HashMap<Uid, Attachment>,
    outbox: Vec<OutItem>,
    envelopes: HashMap<Uid, Millis>,
    shared: BTreeMap<(Millis, Uid), SharedItem>,
    shared_at: HashMap<Uid, Millis>,
    pet: BTreeMap<(Millis, Uid), PetEvent>,
    pet_ids: HashSet<Uid>,
    place: Option<Place>,
    contact: Option<Contact>,
    meta: BTreeMap<String, String>,
    ratchet: BTreeMap<String, Vec<u8>>,
    /// About how many bytes of the log no longer count.
    waste: u64,
}

fn fingerprint(m: &Message) -> [u8; 32] {
    let source = match m.source {
        Source::Sol => 0,
        Source::WhatsApp => 1,
        Source::Instagram => 2,
    };
    let mut all = vec![source, m.from_me as u8, m.media_missing as u8];
    all.extend_from_slice(&m.sent_at.to_be_bytes());
    all.extend_from_slice(m.body.as_bytes());
    let print = crypto::sha256(&all);
    all.zeroize();
    print
}

fn shown(m: &Message) -> Message {
    let cut = m.body.char_indices().nth(SHOWN_CHARS).map(|(i, _)| i);
    Message { body: m.body[..cut.unwrap_or(m.body.len())].to_string(), shortened: cut.is_some(), ..m.clone() }
}

impl State {
    /// Does one change and tells whether it did something; if not, nothing at all is different.
    /// `bytes` is the size of the change in the log.
    fn apply(&mut self, change: Change, bytes: usize) -> bool {
        let bytes = bytes as u64;
        match change {
            Change::AddMessage(mut m) => {
                let print = match &m.uid {
                    Some(uid) if self.by_uid.contains_key(uid) => return false,
                    Some(_) => None,
                    None => Some(fingerprint(&m)),
                };
                if print.is_some_and(|p| !self.imported.insert(p)) {
                    return false;
                }
                if m.row == 0 {
                    m.row = self.next_row + 1;
                }
                self.next_row = self.next_row.max(m.row);
                m.shortened = false;
                let place = (m.sent_at, m.row);
                if let Some(uid) = &m.uid {
                    self.by_uid.insert(uid.clone(), place);
                }
                self.by_row.insert(m.row, m.sent_at);
                self.messages.insert(place, m);
                true
            }
            Change::SetStatus(uid, status) => {
                let found = self.by_uid.get(&uid).and_then(|place| self.messages.get_mut(place));
                match found {
                    Some(m) if m.status.is_some_and(|s| s < status) => {
                        m.status = Some(status);
                        self.waste += bytes;
                        true
                    }
                    _ => false,
                }
            }
            Change::SeenUpTo(at) => {
                let mut any = false;
                for m in self.messages.range_mut(..=(at, u64::MAX)).map(|x| x.1).filter(|m| m.from_me && m.status == Some(Status::Delivered)) {
                    m.status = Some(Status::Seen);
                    any = true;
                }
                if any {
                    self.waste += bytes;
                }
                any
            }
            Change::PutAttachment(mut a) => {
                if self.attachments.contains_key(&a.uid) {
                    return false;
                }
                a.data = vec![];
                self.attachments.insert(a.uid.clone(), a);
                true
            }
            Change::Enqueue(item) => {
                if matches!(item.kind, OutKind::Place | OutKind::Call) {
                    self.drop_waiting(|o| o.kind == item.kind);
                }
                self.outbox.push(item);
                true
            }
            Change::Dequeue(id) => {
                let any = self.drop_waiting(|o| o.id == id);
                if any {
                    self.waste += bytes;
                }
                any
            }
            Change::ClearOutbox => {
                let any = self.drop_waiting(|_| true);
                if any {
                    self.waste += bytes;
                }
                any
            }
            Change::EnvelopeSeen(id, at) => match self.envelopes.entry(id) {
                std::collections::hash_map::Entry::Occupied(_) => false,
                std::collections::hash_map::Entry::Vacant(free) => {
                    free.insert(at);
                    true
                }
            },
            Change::PruneEnvelopes(older) => {
                let before = self.envelopes.len();
                self.envelopes.retain(|_, at| *at >= older);
                let gone = (before - self.envelopes.len()) as u64;
                if gone > 0 {
                    self.waste += bytes + gone * 49;
                }
                gone > 0
            }
            Change::AddShared(item) => {
                if self.shared_at.contains_key(&item.id) {
                    return false;
                }
                self.shared_at.insert(item.id.clone(), item.at);
                self.shared.insert((item.at, item.id.clone()), item);
                true
            }
            Change::ForgetShared(ids) => {
                let mut any = false;
                for id in ids {
                    if let Some(at) = self.shared_at.remove(&id) {
                        let gone = self.shared.remove(&(at, id));
                        self.waste += gone.map_or(0, |s| (s.id.len() + s.kind.len() + s.data.len()) as u64);
                        any = true;
                    }
                }
                if any {
                    self.waste += bytes;
                }
                any
            }
            Change::AddPet(event) => {
                if !self.pet_ids.insert(event.id.clone()) {
                    return false;
                }
                self.pet.insert((event.at, event.id.clone()), event);
                true
            }
            Change::SetPlace(Some(p)) => {
                if self.place.is_some_and(|old| p.at <= old.at) {
                    return false;
                }
                if self.place.replace(p).is_some() {
                    self.waste += bytes;
                }
                true
            }
            Change::SetPlace(None) => {
                let any = self.place.take().is_some();
                if any {
                    self.waste += bytes + 48;
                }
                any
            }
            Change::SetContact(c) => {
                if self.contact == c {
                    return false;
                }
                if std::mem::replace(&mut self.contact, c).is_some() {
                    self.waste += bytes;
                }
                true
            }
            Change::SetMeta(k, v) => {
                if self.meta.get(&k) == v.as_ref() {
                    return false;
                }
                let old = match v {
                    Some(v) => self.meta.insert(k, v),
                    None => {
                        self.waste += bytes;
                        self.meta.remove(&k)
                    }
                };
                if let Some(mut old) = old {
                    self.waste += old.len() as u64;
                    old.zeroize();
                }
                true
            }
            Change::SetRatchet(k, v) => {
                if self.ratchet.get(&k) == v.as_ref() {
                    return false;
                }
                let old = match v {
                    Some(v) => self.ratchet.insert(k, v),
                    None => {
                        self.waste += bytes;
                        self.ratchet.remove(&k)
                    }
                };
                if let Some(mut old) = old {
                    self.waste += old.len() as u64;
                    old.zeroize();
                }
                true
            }
            Change::ClearRatchet(start) => {
                let before = self.ratchet.len();
                let waste = &mut self.waste;
                self.ratchet.retain(|k, v| {
                    let gone = k.starts_with(&start);
                    if gone {
                        *waste += v.len() as u64;
                        v.zeroize();
                    }
                    !gone
                });
                let any = self.ratchet.len() < before;
                if any {
                    self.waste += bytes;
                }
                any
            }
        }
    }

    fn drop_waiting(&mut self, mut which: impl FnMut(&OutItem) -> bool) -> bool {
        let before = self.outbox.len();
        let waste = &mut self.waste;
        self.outbox.retain(|o| {
            let gone = which(o);
            if gone {
                *waste += o.sealed.len() as u64 + 60;
            }
            !gone
        });
        self.outbox.len() < before
    }

    /// All there is, as the fewest changes, in batches.
    fn snapshot(&self) -> impl Iterator<Item = Vec<u8>> + '_ {
        let changes = (self.messages.values().map(|m| Change::AddMessage(m.clone())))
            .chain(self.attachments.values().map(|a| Change::PutAttachment(a.clone())))
            .chain(self.outbox.iter().map(|o| Change::Enqueue(o.clone())))
            .chain(self.envelopes.iter().map(|(id, at)| Change::EnvelopeSeen(id.clone(), *at)))
            .chain(self.shared.values().map(|s| Change::AddShared(s.clone())))
            .chain(self.pet.values().map(|e| Change::AddPet(e.clone())))
            .chain(self.place.map(|p| Change::SetPlace(Some(p))))
            .chain(self.contact.iter().map(|c| Change::SetContact(Some(c.clone()))))
            .chain(self.meta.iter().map(|(k, v)| Change::SetMeta(k.clone(), Some(v.clone()))))
            .chain(self.ratchet.iter().map(|(k, v)| Change::SetRatchet(k.clone(), Some(v.clone()))));
        let mut changes = changes.peekable();
        std::iter::from_fn(move || {
            changes.peek()?;
            let mut batch = vec![];
            while batch.len() < BATCH {
                let Some(c) = changes.next() else { break };
                codec::encode(&c, &mut batch);
            }
            Some(batch)
        })
    }
}

impl Drop for State {
    fn drop(&mut self) {
        self.messages.values_mut().for_each(|m| m.body.zeroize());
        self.meta.values_mut().for_each(Zeroize::zeroize);
        self.ratchet.values_mut().for_each(Zeroize::zeroize);
        self.shared.values_mut().for_each(|s| s.data.zeroize());
    }
}

/// Reads the log into memory.
fn load(file: &Path, key: &Key) -> Result<(Log, State)> {
    let mut state = State::default();
    let log = Log::open(file, key, &mut |batch| {
        codec::decode(batch, &mut |change, bytes| {
            state.apply(change, bytes);
        })
    })?;
    Ok((log, state))
}

// ---------------------------------------------------------------- the files beside the log

/// A file name that tells nothing about what is inside and cannot leave the folder.
fn name(key: &Key, of: &str) -> String {
    let secret = crypto::derive(&key[..], b"", "sol-file-names-v1");
    let all = [&secret[..], of.as_bytes()].concat();
    crypto::sha256(&all)[..16].iter().map(|b| format!("{b:02x}")).collect()
}

fn read_sealed(file: &Path, key: &Key, purpose: &str) -> Result<Vec<u8>> {
    crypto::open(key, purpose, &fs::read(file)?)
}

fn write_sealed(file: &Path, key: &Key, purpose: &str, plain: &[u8]) -> Result<()> {
    crate::files::write(file, &crypto::seal(key, purpose, plain))?;
    Ok(())
}

fn attachment_purpose(uid: &str) -> String {
    format!("sol-attachment-v1 {uid}")
}

/// Which map pictures there are and when each was used last (the time of its file).
struct Tiles {
    folder: PathBuf,
    used: HashMap<String, u128>,
    last: u128,
}

impl Tiles {
    fn open(folder: PathBuf) -> Self {
        let mut used = HashMap::new();
        for entry in fs::read_dir(&folder).into_iter().flatten().flatten() {
            let time = entry.metadata().and_then(|m| m.modified()).ok().and_then(|t| t.duration_since(UNIX_EPOCH).ok());
            let name = entry.file_name().to_string_lossy().into_owned();
            if !name.ends_with(".part") {
                used.insert(name, time.map_or(0, |t| t.as_nanos()));
            }
        }
        let last = used.values().copied().max().unwrap_or(0);
        Tiles { folder, used, last }
    }

    /// Marks a picture as used now. Each mark is later than the one before, also within one tick.
    fn mark(&mut self, name: &str) {
        let now = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |t| t.as_nanos());
        self.last = now.max(self.last + 1000);
        self.used.insert(name.to_string(), self.last);
        if let Ok(file) = fs::OpenOptions::new().write(true).open(self.folder.join(name)) {
            // Only the order of use depends on it, so failing is no harm.
            let _ = file.set_modified(UNIX_EPOCH + Duration::from_nanos(self.last as u64));
        }
    }

    fn keep(&mut self, most: usize) {
        while self.used.len() > most {
            let Some(oldest) = self.used.iter().min_by_key(|x| x.1).map(|x| x.0.clone()) else { break };
            let _ = fs::remove_file(self.folder.join(&oldest));
            self.used.remove(&oldest);
        }
    }
}

// ---------------------------------------------------------------- the store

/// What a commit needs to hold, one at a time.
struct Writer {
    log: Log,
    /// Held so that no second Sol writes into the same files.
    _lock: fs::File,
}

struct Open {
    key: Key,
    state: State,
}

pub struct DiskStore {
    folder: PathBuf,
    /// Taken before `open` by whoever takes both. Readers only take `open`, so they never wait for the disk.
    writer: Mutex<Option<Writer>>,
    open: RwLock<Option<Open>>,
    tiles: Mutex<Option<Tiles>>,
    version: AtomicU64,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

/// The open data, or [`Fault::Locked`].
struct Read<'a>(RwLockReadGuard<'a, Option<Open>>);

impl std::ops::Deref for Read<'_> {
    type Target = Open;
    fn deref(&self) -> &Open {
        self.0.as_ref().expect("checked when taken")
    }
}

impl DiskStore {
    pub fn open(folder: &Path, key: &Key) -> Result<Self> {
        fs::create_dir_all(folder)?;
        #[cfg(unix)]
        fs::set_permissions(folder, std::os::unix::fs::PermissionsExt::from_mode(0o700))?;
        let held = fs::OpenOptions::new().write(true).create(true).truncate(false).open(folder.join("h.lock"))?;
        match held.try_lock() {
            Ok(()) => {}
            Err(fs::TryLockError::WouldBlock) => return Err(Fault::Other("Sol's data is already open in another window.".into())),
            // A file system without locks: carry on.
            Err(fs::TryLockError::Error(e)) if e.kind() == std::io::ErrorKind::Unsupported => {}
            Err(fs::TryLockError::Error(e)) => return Err(e.into()),
        }
        let file = folder.join("h.bin");
        // The log is made before the first attachment. Attachments without it mean it was lost, and a
        // new empty one would have them all removed as strays.
        if !file.try_exists()? && fs::read_dir(folder.join("a")).is_ok_and(|mut d| d.next().is_some()) {
            return Err(Fault::Damaged);
        }
        let (log, state) = load(&file, key)?;
        let _ = fs::remove_file(file.with_extension("new"));
        let _ = fs::remove_file(file.with_extension("part"));
        let store = DiskStore {
            folder: folder.to_path_buf(),
            writer: Mutex::new(Some(Writer { log, _lock: held })),
            open: RwLock::new(Some(Open { key: key.clone(), state })),
            tiles: Mutex::new(None),
            version: AtomicU64::new(0),
        };
        // Files of a commit that never finished.
        store.remove_strays()?;
        store.tidy(&mut lock(&store.writer));
        Ok(store)
    }

    fn remove_strays(&self) -> Result<()> {
        let open = self.read()?;
        let wanted: HashSet<String> = open.state.attachments.keys().map(|uid| name(&open.key, uid)).collect();
        for entry in fs::read_dir(self.folder.join("a")).into_iter().flatten().flatten() {
            if !wanted.contains(entry.file_name().to_string_lossy().as_ref()) {
                let _ = fs::remove_file(entry.path());
            }
        }
        Ok(())
    }

    fn read(&self) -> Result<Read<'_>> {
        let open = self.open.read().unwrap_or_else(|e| e.into_inner());
        if open.is_none() { Err(Fault::Locked) } else { Ok(Read(open)) }
    }

    /// Writes the log anew when much of it no longer counts. If that fails, the old one stays in use.
    fn tidy(&self, writer: &mut Option<Writer>) {
        let Some(writer) = writer else { return };
        // Views go on reading meanwhile; nothing can change, as the writer is ours.
        let done = self.read().is_ok_and(|open| {
            let waste = open.state.waste;
            waste >= WASTE && waste >= writer.log.size() / 2 && writer.log.rewrite(&mut open.state.snapshot()).is_ok()
        });
        if done {
            if let Some(open) = self.open.write().unwrap_or_else(|e| e.into_inner()).as_mut() {
                open.state.waste = 0;
            }
        }
    }

    /// Writes the files of new attachments and builds the batch of what changes something.
    fn apply(&self, open: &mut Open, changes: Vec<Change>, batch: &mut Vec<u8>) -> Result<usize> {
        let mut n = 0;
        for mut change in changes {
            if let Change::PutAttachment(a) = &mut change {
                if open.state.attachments.contains_key(&a.uid) {
                    continue;
                }
                let file = self.folder.join("a").join(name(&open.key, &a.uid));
                write_sealed(&file, &open.key, &attachment_purpose(&a.uid), &a.data)?;
                log::sync_folder(&file)?;
                a.data = vec![];
            }
            let from = batch.len();
            codec::encode(&change, batch);
            if open.state.apply(change, batch.len() - from) {
                n += 1;
            } else {
                batch.truncate(from);
            }
        }
        Ok(n)
    }
}

impl Store for DiskStore {
    fn commit(&self, changes: Vec<Change>) -> Result<usize> {
        let mut writer = lock(&self.writer);
        let Some(held) = writer.as_mut() else { return Err(Fault::Locked) };
        let mut batch = vec![];
        let done = {
            let mut open = self.open.write().unwrap_or_else(|e| e.into_inner());
            let open = open.as_mut().ok_or(Fault::Locked)?;
            self.apply(open, changes, &mut batch)
        };
        let done = done.and_then(|n| {
            if n > 0 {
                held.log.append(&batch)?;
            }
            Ok(n)
        });
        batch.zeroize();
        match done {
            Ok(n) => {
                if n > 0 {
                    self.version.fetch_add(1, SeqCst);
                    self.tidy(&mut writer);
                }
                Ok(n)
            }
            // Memory is ahead of the disk: read the disk again. If even that fails, close.
            Err(e) => {
                let mut open = self.open.write().unwrap_or_else(|e| e.into_inner());
                if let Some(now) = open.as_mut() {
                    match load(&self.folder.join("h.bin"), &now.key) {
                        Ok((log, state)) => {
                            held.log = log;
                            now.state = state;
                        }
                        Err(_) => {
                            *open = None;
                            *writer = None;
                        }
                    }
                }
                Err(e)
            }
        }
    }

    fn version(&self) -> u64 {
        self.version.load(SeqCst)
    }

    fn latest(&self, n: usize) -> Result<Vec<Message>> {
        let open = self.read()?;
        let mut newest: Vec<Message> = open.state.messages.values().rev().take(n).map(shown).collect();
        newest.reverse();
        Ok(newest)
    }

    fn before(&self, sent_at: Millis, row: u64, n: usize) -> Result<Vec<Message>> {
        let open = self.read()?;
        let mut older: Vec<Message> = open.state.messages.range(..(sent_at, row)).rev().take(n).map(|x| shown(x.1)).collect();
        older.reverse();
        Ok(older)
    }

    fn message(&self, uid: &str) -> Result<Option<Message>> {
        let open = self.read()?;
        Ok(open.state.by_uid.get(uid).and_then(|place| open.state.messages.get(place)).map(shown))
    }

    fn count(&self) -> Result<usize> {
        Ok(self.read()?.state.messages.len())
    }

    fn full_body(&self, row: u64) -> Result<String> {
        let open = self.read()?;
        let at = open.state.by_row.get(&row).ok_or(Fault::Damaged)?;
        open.state.messages.get(&(*at, row)).map(|m| m.body.clone()).ok_or(Fault::Damaged)
    }

    fn texts(&self, from: Millis, to: Millis) -> Result<Vec<String>> {
        let open = self.read()?;
        if from >= to {
            return Ok(vec![]);
        }
        let mine = |m: &&Message| m.from_me && m.uid.is_some() && m.kind == MessageKind::Text;
        Ok(open.state.messages.range((from, 0)..(to, 0)).map(|x| x.1).filter(mine).map(|m| m.body.clone()).collect())
    }

    fn photos(&self) -> Result<Vec<Message>> {
        let open = self.read()?;
        Ok(open.state.messages.values().rev().filter(|m| m.kind == MessageKind::Photo && !m.media_missing).map(shown).collect())
    }

    fn attachment(&self, uid: &str) -> Result<Option<Attachment>> {
        // Reading the file needs no lock: it never changes once written.
        let (mut found, key) = {
            let open = self.read()?;
            let Some(a) = open.state.attachments.get(uid) else { return Ok(None) };
            (a.clone(), open.key.clone())
        };
        found.data = read_sealed(&self.folder.join("a").join(name(&key, uid)), &key, &attachment_purpose(uid))?;
        Ok(Some(found))
    }

    fn outbox(&self) -> Result<Vec<OutItem>> {
        Ok(self.read()?.state.outbox.clone())
    }

    fn envelope_seen(&self, id: &str) -> Result<bool> {
        Ok(self.read()?.state.envelopes.contains_key(id))
    }

    fn shared(&self, kind: &str) -> Result<Vec<SharedItem>> {
        Ok(self.read()?.state.shared.values().filter(|s| s.kind == kind).cloned().collect())
    }

    fn pet_events(&self) -> Result<Vec<PetEvent>> {
        Ok(self.read()?.state.pet.values().cloned().collect())
    }

    fn place(&self, now: Millis) -> Result<Option<Place>> {
        Ok(self.read()?.state.place.filter(|p| p.until > now))
    }

    fn contact(&self) -> Result<Option<Contact>> {
        Ok(self.read()?.state.contact.clone())
    }

    fn meta(&self, key: &str) -> Result<Option<String>> {
        Ok(self.read()?.state.meta.get(key).cloned())
    }

    fn ratchet(&self, key: &str) -> Result<Option<Vec<u8>>> {
        Ok(self.read()?.state.ratchet.get(key).cloned())
    }

    fn tile(&self, z: u8, x: u32, y: u32) -> Result<Option<Vec<u8>>> {
        let key = self.read()?.key.clone();
        let of = format!("sol-tile-v1 {z} {x} {y}");
        let name = name(&key, &of);
        let mut tiles = lock(&self.tiles);
        let tiles = tiles.get_or_insert_with(|| Tiles::open(self.folder.join("t")));
        if !tiles.used.contains_key(&name) {
            return Ok(None);
        }
        // A picture that cannot be read is only loaded again.
        let png = read_sealed(&tiles.folder.join(&name), &key, &of).ok();
        if png.is_some() {
            tiles.mark(&name);
        }
        Ok(png)
    }

    fn put_tile(&self, z: u8, x: u32, y: u32, png: &[u8]) -> Result<()> {
        let key = self.read()?.key.clone();
        let of = format!("sol-tile-v1 {z} {x} {y}");
        let name = name(&key, &of);
        let mut tiles = lock(&self.tiles);
        let tiles = tiles.get_or_insert_with(|| Tiles::open(self.folder.join("t")));
        write_sealed(&tiles.folder.join(&name), &key, &of, png)?;
        tiles.mark(&name);
        tiles.keep(TILES);
        Ok(())
    }

    fn close(&self) {
        let mut writer = lock(&self.writer);
        *self.open.write().unwrap_or_else(|e| e.into_inner()) = None;
        *lock(&self.tiles) = None;
        *writer = None;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::tests::check_store;
    use crate::api::{new_uid, Care};
    use crate::files::test_folder;
    use std::time::Instant;

    fn key(n: u8) -> Key {
        Key::new([n; 32])
    }

    fn disk(dir: &Path) -> DiskStore {
        DiskStore::open(dir, &key(1)).unwrap()
    }

    fn photo(uid: &str, data: Vec<u8>) -> Change {
        Change::PutAttachment(Attachment { uid: uid.into(), kind: MessageKind::Photo, ms: 0, width: 4, height: 3, wave: String::new(), data })
    }

    #[test]
    fn it_keeps_the_same_contract_as_the_memory_store() {
        let dir = test_folder("store-contract");
        check_store(&*open(&dir, &key(1)).unwrap());
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn everything_is_there_again_after_a_restart() {
        let dir = test_folder("store-restart");
        let s = disk(&dir);
        let changes: Vec<Change> = vec![
            Change::AddMessage(Message::mine("m".into(), 10, "ü".repeat(700))),
            Change::AddMessage(Message { uid: None, status: None, source: Source::WhatsApp, ..Message::mine("x".into(), 5, "old") }),
            Change::SetStatus("m".into(), Status::Delivered),
            photo("m", vec![7; 100]),
            Change::Enqueue(OutItem { id: "o".into(), kind: OutKind::Sos, message: None, sealed: vec![1], created_at: 2 }),
            Change::EnvelopeSeen("e".into(), 4),
            Change::AddShared(SharedItem { id: "s".into(), at: 1, by_me: true, kind: "mood".into(), data: "{}".into() }),
            Change::AddPet(PetEvent { id: "p".into(), at: 2, by_me: false, care: Care::Hug, species: None, name: None }),
            Change::SetPlace(Some(Place { at: 1, lat: 1.0, lon: 2.0, accuracy: 3.0, battery: 4, until: 5, sos: false })),
            Change::SetContact(Some(Contact { device: "d".into(), address: String::new(), sign_key: [1; 32], identity: vec![2], verified: true, key_changed: false, paired_at: 3 })),
            Change::SetMeta("my_name".into(), Some("Ann".into())),
            Change::SetRatchet("session/d".into(), Some(vec![5])),
        ];
        assert_eq!(s.commit(changes.clone()), Ok(12));
        let same = |s: &dyn Store| {
            format!(
                "{:?}{:?}{:?}{:?}{:?}{:?}{:?}{:?}{:?}{:?}",
                s.latest(9).unwrap(),
                s.attachment("m").unwrap().map(|a| a.data),
                s.outbox().unwrap(),
                s.envelope_seen("e").unwrap(),
                s.shared("mood").unwrap(),
                s.pet_events().unwrap(),
                s.place(0).unwrap(),
                s.contact().unwrap(),
                s.meta("my_name").unwrap(),
                s.ratchet("session/d").unwrap(),
            )
        };
        let before = same(&s);
        drop(s);
        let s = disk(&dir);
        assert_eq!(same(&s), before);
        // All of it a second time changes only the outbox, which takes what it is given.
        assert_eq!(s.commit(changes), Ok(1));
        // A new message goes on with a new row.
        s.commit(vec![Change::AddMessage(Message::mine("n".into(), 1, "new"))]).unwrap();
        assert_eq!(s.message("n").unwrap().unwrap().row, 3);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn nothing_on_the_disk_can_be_read_without_the_key() {
        let dir = test_folder("store-sealed");
        let s = disk(&dir);
        let uid = new_uid();
        s.commit(vec![Change::AddMessage(Message::mine(uid.clone(), 1, "very private words")), photo(&uid, b"picture bytes here".to_vec())]).unwrap();
        s.put_tile(3, 1, 2, b"map picture bytes").unwrap();
        let mut files = vec![dir.clone()];
        while let Some(path) = files.pop() {
            if path.is_dir() {
                files.extend(fs::read_dir(path).unwrap().map(|e| e.unwrap().path()));
                continue;
            }
            assert!(!path.to_string_lossy().contains(&uid));
            let bytes = fs::read(&path).unwrap();
            for secret in [&b"private words"[..], b"picture bytes", uid.as_bytes()] {
                assert!(!bytes.windows(secret.len()).any(|w| w == secret), "{path:?}");
            }
        }
        drop(s);
        assert!(matches!(DiskStore::open(&dir, &key(2)), Err(Fault::Damaged)));
        assert_eq!(disk(&dir).count(), Ok(1));
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_torn_commit_leaves_nothing_of_itself() {
        let dir = test_folder("store-torn");
        let s = disk(&dir);
        s.commit(vec![Change::AddMessage(Message::mine("a".into(), 1, "first"))]).unwrap();
        let good = fs::read(dir.join("h.bin")).unwrap().len();
        s.commit(vec![Change::AddMessage(Message::mine("b".into(), 2, "second")), photo("b", vec![1; 50]), Change::SetMeta("my_name".into(), Some("Bo".into()))]).unwrap();
        drop(s);
        let whole = fs::read(dir.join("h.bin")).unwrap();
        fs::write(dir.join("h.bin"), &whole[..(good + whole.len()) / 2]).unwrap();
        let s = disk(&dir);
        assert_eq!((s.count(), s.meta("my_name"), s.attachment("b")), (Ok(1), Ok(None), Ok(None)));
        // The picture of the lost commit is cleared away.
        assert_eq!(fs::read_dir(dir.join("a")).unwrap().count(), 0);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_commit_that_cannot_be_written_changes_nothing() {
        let dir = test_folder("store-full");
        let s = disk(&dir);
        s.commit(vec![Change::SetMeta("k".into(), Some("old".into()))]).unwrap();
        // A file where the folder of pictures should be: writing a picture fails.
        fs::write(dir.join("a"), b"in the way").unwrap();
        let version = s.version();
        assert!(s.commit(vec![Change::SetMeta("k".into(), Some("new".into())), photo("p", vec![1])]).is_err());
        assert_eq!((s.meta("k").unwrap().as_deref(), s.version()), (Some("old"), version));
        fs::remove_file(dir.join("a")).unwrap();
        s.commit(vec![photo("p", vec![1])]).unwrap();
        drop(s);
        let s = disk(&dir);
        assert_eq!((s.meta("k").unwrap().as_deref(), s.attachment("p").unwrap().unwrap().data), (Some("old"), vec![1]));
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_damaged_or_moved_picture_is_not_shown() {
        let dir = test_folder("store-pictures");
        let s = disk(&dir);
        s.commit(vec![photo("one", vec![1; 20]), photo("two", vec![2; 20])]).unwrap();
        let of = |uid: &str| dir.join("a").join(name(&key(1), uid));
        fs::copy(of("two"), of("one")).unwrap();
        assert_eq!(s.attachment("one"), Err(Fault::Damaged));
        assert_eq!(s.attachment("two").unwrap().unwrap().data, vec![2; 20]);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn only_one_window_writes_and_closing_frees_it() {
        let dir = test_folder("store-one");
        let s = disk(&dir);
        assert!(matches!(DiskStore::open(&dir, &key(1)), Err(Fault::Other(_))));
        s.close();
        assert_eq!(s.commit(vec![]), Err(Fault::Locked));
        assert_eq!(s.latest(1), Err(Fault::Locked));
        assert_eq!(s.attachment("x"), Err(Fault::Locked));
        assert_eq!(s.tile(1, 1, 1), Err(Fault::Locked));
        assert_eq!(s.put_tile(1, 1, 1, b"x"), Err(Fault::Locked));
        disk(&dir);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn out_of_date_records_are_cleared_from_the_log() {
        let dir = test_folder("store-compact");
        let s = disk(&dir);
        s.commit(vec![Change::AddMessage(Message::mine("a".into(), 1, "stays")), Change::SetStatus("a".into(), Status::Sent)]).unwrap();
        s.commit(vec![Change::EnvelopeSeen("e".into(), 5), Change::Enqueue(OutItem { id: "o".into(), kind: OutKind::Message, message: Some("a".into()), sealed: vec![3; 9], created_at: 1 })]).unwrap();
        let big = |n: u8| Change::SetRatchet("session".into(), Some(vec![n; 200_000]));
        for n in 0..40 {
            s.commit(vec![big(n)]).unwrap();
        }
        // 8 MB were written; only the last state is worth keeping.
        let size = fs::metadata(dir.join("h.bin")).unwrap().len();
        assert!(size < 2 * WASTE, "{size}");
        drop(s);
        let s = disk(&dir);
        assert_eq!(s.ratchet("session").unwrap().unwrap(), vec![39; 200_000]);
        assert_eq!(s.message("a").unwrap().map(|m| (m.row, m.body, m.status)), Some((1, "stays".into(), Some(Status::Sent))));
        assert_eq!((s.outbox().unwrap().len(), s.envelope_seen("e")), (1, Ok(true)));
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn old_envelopes_are_forgotten_when_asked() {
        let dir = test_folder("store-prune");
        let s = disk(&dir);
        s.commit(vec![Change::EnvelopeSeen("old".into(), 1), Change::EnvelopeSeen("new".into(), 9)]).unwrap();
        assert_eq!(s.commit(vec![Change::EnvelopeSeen("old".into(), 100)]), Ok(0));
        assert_eq!(s.commit(vec![Change::PruneEnvelopes(5)]), Ok(1));
        drop(s);
        let s = disk(&dir);
        assert_eq!((s.envelope_seen("old"), s.envelope_seen("new")), (Ok(false), Ok(true)));
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn the_map_pictures_used_longest_ago_go_first() {
        let dir = test_folder("store-tiles");
        let s = disk(&dir);
        for x in 0..3 {
            s.put_tile(1, x, 0, &[x as u8]).unwrap();
        }
        assert_eq!(s.tile(1, 0, 0).unwrap(), Some(vec![0]));
        drop(s);
        // The order of use is kept over a restart.
        let s = disk(&dir);
        assert_eq!(s.tile(2, 0, 0).unwrap(), None);
        lock(&s.tiles).as_mut().unwrap().keep(2);
        assert_eq!((s.tile(1, 0, 0).unwrap(), s.tile(1, 1, 0).unwrap(), s.tile(1, 2, 0).unwrap()), (Some(vec![0]), None, Some(vec![2])));
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn twenty_thousand_messages_are_quick() {
        let dir = test_folder("store-speed");
        let s = disk(&dir);
        let words = "a few ordinary words that make a message of a usual length ";
        // Newest first, as some exports are.
        let changes: Vec<Change> = (0..20_000i64)
            .rev()
            .map(|i| Change::AddMessage(Message { uid: None, status: None, source: Source::Instagram, ..Message::mine(new_uid(), i * 1000, format!("{words}{i}")) }))
            .collect();
        let t = Instant::now();
        assert_eq!(s.commit(changes.clone()), Ok(20_000));
        let written = t.elapsed();
        assert_eq!(s.commit(changes), Ok(0));
        drop(s);
        let t = Instant::now();
        let s = disk(&dir);
        let opened = t.elapsed();
        let t = Instant::now();
        for _ in 0..100 {
            s.commit(vec![Change::AddMessage(Message::mine(new_uid(), 30_000_000, "one more"))]).unwrap();
        }
        let added = t.elapsed();
        let t = Instant::now();
        let mut page = s.latest(100).unwrap();
        let mut seen = 0;
        while let Some(first) = page.first() {
            seen += page.len();
            page = s.before(first.sent_at, first.row, 100).unwrap();
        }
        let paged = t.elapsed();
        assert_eq!((seen, s.count()), (20_100, Ok(20_100)));
        eprintln!("20,000 messages: written {written:?}, opened {opened:?}, 100 commits {added:?}, all pages {paged:?}");
        for time in [written, opened, paged] {
            assert!(time < Duration::from_secs(5), "{time:?}");
        }
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_lost_log_beside_photos_is_damage_and_nothing_is_deleted() {
        let dir = test_folder("store-lost-log");
        let s = disk(&dir);
        s.commit(vec![photo("a", vec![1; 50])]).unwrap();
        s.close();
        fs::remove_file(dir.join("h.bin")).unwrap();
        assert_eq!(DiskStore::open(&dir, &key(1)).err(), Some(Fault::Damaged));
        assert_eq!(fs::read_dir(dir.join("a")).unwrap().count(), 1);
        assert!(!dir.join("h.bin").exists(), "an empty log would let the next start delete them");
        fs::remove_dir_all(dir).unwrap();
    }
}
