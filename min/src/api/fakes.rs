//! Stand-ins for every trait of `api.rs`. They keep all in memory, write nothing to the disk and
//! never reach the network. Tests use them, and screens until the real part exists.

use std::collections::{HashMap, VecDeque};
use std::io::{self, Read, Write};
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicI64, AtomicU64, Ordering::SeqCst};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::time::Duration;

use super::*;

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

/// All stand-ins together. `folder` should be a fresh one.
pub fn parts(folder: PathBuf) -> Parts {
    Parts {
        folder,
        clock: Arc::new(ManualClock::new(1_767_225_600_000)),
        sealer: Arc::new(MemorySealer::default()),
        audio: Arc::new(SilentAudio::default()),
        camera: Arc::new(FakeCamera::default()),
        location: Arc::new(FakeLocation::default()),
        device: Arc::new(FakeDevice::default()),
        brain: Arc::new(ScriptedBrain::default()),
        ratchet: Arc::new(OpenRatchet),
        transport: Arc::new(LoopTransport::default()),
    }
}

// ---------------------------------------------------------------- store

#[derive(Default)]
struct Kept {
    messages: Vec<Message>,
    attachments: HashMap<Uid, Attachment>,
    outbox: Vec<OutItem>,
    envelopes: HashMap<Uid, Millis>,
    shared: Vec<SharedItem>,
    pet: Vec<PetEvent>,
    place: Option<Place>,
    contact: Option<Contact>,
    meta: HashMap<String, String>,
    ratchet: HashMap<String, Vec<u8>>,
    tiles: HashMap<(u8, u32, u32), Vec<u8>>,
    next_row: u64,
}

/// A [`Store`] that follows every rule of the contract, except that nothing outlives it. The real
/// store must give the same answers: run the same tests on both.
#[derive(Default)]
pub struct MemoryStore {
    kept: Mutex<Kept>,
    version: AtomicU64,
    closed: AtomicBool,
}

impl MemoryStore {
    fn read(&self) -> Result<MutexGuard<'_, Kept>> {
        if self.closed.load(SeqCst) { Err(Fault::Locked) } else { Ok(lock(&self.kept)) }
    }
}

fn shown(m: &Message) -> Message {
    let cut = m.body.char_indices().nth(SHOWN_CHARS).map(|(i, _)| i);
    Message { body: m.body[..cut.unwrap_or(m.body.len())].to_string(), shortened: cut.is_some(), ..m.clone() }
}

impl Kept {
    /// Whether the change did something.
    fn apply(&mut self, change: Change) -> bool {
        match change {
            Change::AddMessage(mut m) => {
                let known = self.messages.iter().any(|o| match &m.uid {
                    Some(u) => o.uid.as_ref() == Some(u),
                    None => (o.uid.is_none(), o.source, o.sent_at, o.from_me, o.media_missing, &o.body) == (true, m.source, m.sent_at, m.from_me, m.media_missing, &m.body),
                });
                if known {
                    return false;
                }
                self.next_row += 1;
                m.row = self.next_row;
                m.shortened = false;
                let at = self.messages.partition_point(|o| (o.sent_at, o.row) < (m.sent_at, m.row));
                self.messages.insert(at, m);
                true
            }
            Change::SetStatus(uid, status) => match self.messages.iter_mut().find(|m| m.uid.as_ref() == Some(&uid)) {
                Some(m) if m.status.is_some_and(|s| s < status) => {
                    m.status = Some(status);
                    true
                }
                _ => false,
            },
            Change::SeenUpTo(at) => {
                let mut any = false;
                for m in self.messages.iter_mut().filter(|m| m.from_me && m.sent_at <= at && m.status == Some(Status::Delivered)) {
                    m.status = Some(Status::Seen);
                    any = true;
                }
                any
            }
            Change::PutAttachment(a) => self.attachments.insert(a.uid.clone(), a).is_none(),
            Change::Enqueue(item) => {
                if matches!(item.kind, OutKind::Place | OutKind::Call) {
                    self.outbox.retain(|o| o.kind != item.kind);
                }
                self.outbox.push(item);
                true
            }
            Change::Dequeue(id) => {
                let before = self.outbox.len();
                self.outbox.retain(|o| o.id != id);
                self.outbox.len() < before
            }
            Change::ClearOutbox => !std::mem::take(&mut self.outbox).is_empty(),
            Change::EnvelopeSeen(id, at) => self.envelopes.insert(id, at).is_none(),
            Change::PruneEnvelopes(older) => {
                let before = self.envelopes.len();
                self.envelopes.retain(|_, at| *at >= older);
                self.envelopes.len() < before
            }
            Change::AddShared(item) => {
                let new = self.shared.iter().all(|s| s.id != item.id);
                if new {
                    self.shared.push(item);
                    self.shared.sort_by(|a, b| (a.at, &a.id).cmp(&(b.at, &b.id)));
                }
                new
            }
            Change::ForgetShared(ids) => {
                let before = self.shared.len();
                self.shared.retain(|s| !ids.contains(&s.id));
                self.shared.len() < before
            }
            Change::AddPet(event) => {
                let new = self.pet.iter().all(|e| e.id != event.id);
                if new {
                    self.pet.push(event);
                    self.pet.sort_by(|a, b| (a.at, &a.id).cmp(&(b.at, &b.id)));
                }
                new
            }
            Change::SetPlace(Some(p)) => {
                let newer = self.place.is_none_or(|old| p.at > old.at);
                if newer {
                    self.place = Some(p);
                }
                newer
            }
            Change::SetPlace(None) => self.place.take().is_some(),
            Change::SetContact(c) => {
                let new = self.contact != c;
                self.contact = c;
                new
            }
            Change::SetMeta(k, Some(v)) => self.meta.insert(k, v.clone()) != Some(v),
            Change::SetMeta(k, None) => self.meta.remove(&k).is_some(),
            Change::SetRatchet(k, Some(v)) => self.ratchet.insert(k, v.clone()) != Some(v),
            Change::SetRatchet(k, None) => self.ratchet.remove(&k).is_some(),
            Change::ClearRatchet(start) => {
                let before = self.ratchet.len();
                self.ratchet.retain(|k, _| !k.starts_with(&start));
                self.ratchet.len() < before
            }
        }
    }
}

impl Store for MemoryStore {
    fn commit(&self, changes: Vec<Change>) -> Result<usize> {
        let mut kept = self.read()?;
        let n = changes.into_iter().filter(|c| kept.apply(c.clone())).count();
        if n > 0 {
            self.version.fetch_add(1, SeqCst);
        }
        Ok(n)
    }
    fn version(&self) -> u64 {
        self.version.load(SeqCst)
    }
    fn latest(&self, n: usize) -> Result<Vec<Message>> {
        let kept = self.read()?;
        Ok(kept.messages[kept.messages.len().saturating_sub(n)..].iter().map(shown).collect())
    }
    fn before(&self, sent_at: Millis, row: u64, n: usize) -> Result<Vec<Message>> {
        let kept = self.read()?;
        let end = kept.messages.partition_point(|m| (m.sent_at, m.row) < (sent_at, row));
        Ok(kept.messages[end.saturating_sub(n)..end].iter().map(shown).collect())
    }
    fn message(&self, uid: &str) -> Result<Option<Message>> {
        Ok(self.read()?.messages.iter().find(|m| m.uid.as_deref() == Some(uid)).map(shown))
    }
    fn count(&self) -> Result<usize> {
        Ok(self.read()?.messages.len())
    }
    fn full_body(&self, row: u64) -> Result<String> {
        self.read()?.messages.iter().find(|m| m.row == row).map(|m| m.body.clone()).ok_or(Fault::Damaged)
    }
    fn texts(&self, from: Millis, to: Millis) -> Result<Vec<String>> {
        let mine = |m: &&Message| m.from_me && m.uid.is_some() && m.kind == MessageKind::Text && (from..to).contains(&m.sent_at);
        Ok(self.read()?.messages.iter().filter(mine).map(|m| m.body.clone()).collect())
    }
    fn photos(&self) -> Result<Vec<Message>> {
        Ok(self.read()?.messages.iter().rev().filter(|m| m.kind == MessageKind::Photo && !m.media_missing).map(shown).collect())
    }
    fn attachment(&self, uid: &str) -> Result<Option<Attachment>> {
        Ok(self.read()?.attachments.get(uid).cloned())
    }
    fn outbox(&self) -> Result<Vec<OutItem>> {
        Ok(self.read()?.outbox.clone())
    }
    fn envelope_seen(&self, id: &str) -> Result<bool> {
        Ok(self.read()?.envelopes.contains_key(id))
    }
    fn shared(&self, kind: &str) -> Result<Vec<SharedItem>> {
        Ok(self.read()?.shared.iter().filter(|s| s.kind == kind).cloned().collect())
    }
    fn pet_events(&self) -> Result<Vec<PetEvent>> {
        Ok(self.read()?.pet.clone())
    }
    fn place(&self, now: Millis) -> Result<Option<Place>> {
        Ok(self.read()?.place.filter(|p| p.until > now))
    }
    fn contact(&self) -> Result<Option<Contact>> {
        Ok(self.read()?.contact.clone())
    }
    fn meta(&self, key: &str) -> Result<Option<String>> {
        Ok(self.read()?.meta.get(key).cloned())
    }
    fn ratchet(&self, key: &str) -> Result<Option<Vec<u8>>> {
        Ok(self.read()?.ratchet.get(key).cloned())
    }
    fn tile(&self, z: u8, x: u32, y: u32) -> Result<Option<Vec<u8>>> {
        Ok(self.read()?.tiles.get(&(z, x, y)).cloned())
    }
    fn put_tile(&self, z: u8, x: u32, y: u32, png: &[u8]) -> Result<()> {
        self.read()?.tiles.insert((z, x, y), png.to_vec());
        Ok(())
    }
    fn close(&self) {
        self.closed.store(true, SeqCst);
        *lock(&self.kept) = Kept::default();
    }
}

// ---------------------------------------------------------------- device parts

/// Keeps the plain bytes in memory and gives back a random ticket for them. So nothing readable ever
/// gets into a file through it, and after a restart nothing opens.
#[derive(Default)]
pub struct MemorySealer(Mutex<HashMap<Vec<u8>, (String, Vec<u8>)>>);

impl Sealer for MemorySealer {
    fn seal(&self, purpose: &str, plain: &[u8]) -> Result<Vec<u8>> {
        // As long as really sealed bytes would be.
        let mut ticket = vec![0u8; plain.len() + 28];
        getrandom::fill(&mut ticket).map_err(|e| Fault::Other(format!("No random bytes: {e}.")))?;
        lock(&self.0).insert(ticket.clone(), (purpose.to_string(), plain.to_vec()));
        Ok(ticket)
    }
    fn open(&self, purpose: &str, sealed: &[u8]) -> Result<Vec<u8>> {
        lock(&self.0).get(sealed).filter(|(p, _)| p == purpose).map(|(_, b)| b.clone()).ok_or(Fault::Damaged)
    }
    fn bound_to_device(&self) -> bool {
        false
    }
}

/// A clock that only moves when a test moves it.
pub struct ManualClock {
    now: AtomicI64,
    up: AtomicI64,
    boots: AtomicI64,
}

impl ManualClock {
    pub fn new(now: Millis) -> Self {
        ManualClock { now: AtomicI64::new(now), up: AtomicI64::new(3_600_000), boots: AtomicI64::new(1) }
    }
    /// Time passes: both clocks go on.
    pub fn pass(&self, ms: i64) {
        self.now.fetch_add(ms, SeqCst);
        self.up.fetch_add(ms, SeqCst);
    }
    /// Someone sets the wall clock; the uptime stays.
    pub fn set(&self, now: Millis) {
        self.now.store(now, SeqCst);
    }
    /// The device restarts: the uptime begins again.
    pub fn restart(&self) {
        self.up.store(0, SeqCst);
        self.boots.fetch_add(1, SeqCst);
    }
}

impl Clock for ManualClock {
    fn now(&self) -> Millis {
        self.now.load(SeqCst)
    }
    fn uptime(&self) -> i64 {
        self.up.load(SeqCst)
    }
    fn boot(&self) -> String {
        self.boots.load(SeqCst).to_string()
    }
}

type Listener<T> = Arc<Mutex<Option<Box<dyn FnMut(T) + Send>>>>;

fn listen<T: 'static>(slot: &Listener<T>, f: Box<dyn FnMut(T) + Send>) -> Stop {
    *lock(slot) = Some(f);
    let slot = slot.clone();
    Stop::new(move || *lock(&slot) = None)
}

fn tell<T>(slot: &Listener<T>, value: T) -> bool {
    lock(slot).as_mut().map(|f| f(value)).is_some()
}

/// Records only what a test feeds in, and counts what is played.
#[derive(Default)]
pub struct SilentAudio {
    mic: Listener<Packet>,
    /// Every packet that was played, from all speakers.
    pub played: Arc<Mutex<Vec<Vec<u8>>>>,
}

impl SilentAudio {
    /// The microphone hears this. False when nothing records.
    pub fn hear(&self, packet: Packet) -> bool {
        tell(&self.mic, packet)
    }
}

struct SilentSpeaker(Arc<Mutex<Vec<Vec<u8>>>>);

impl Speaker for SilentSpeaker {
    fn push(&mut self, opus: &[u8]) {
        lock(&self.0).push(opus.to_vec());
    }
    fn waiting(&self) -> usize {
        0
    }
    fn set_loud(&mut self, _: bool) {}
}

impl Audio for SilentAudio {
    fn permit(&self) -> Permit {
        Permit::Granted
    }
    fn ask(&self, done: Answer) {
        done(true)
    }
    fn record(&self, on_packet: Box<dyn FnMut(Packet) + Send>) -> Result<Stop> {
        Ok(listen(&self.mic, on_packet))
    }
    fn speaker(&self, _: bool) -> Result<Box<dyn Speaker>> {
        Ok(Box::new(SilentSpeaker(self.played.clone())))
    }
}

/// Sees a small grey picture, or what a test shows it.
#[derive(Default)]
pub struct FakeCamera {
    seen: Listener<Frame>,
    /// The next `photo` fails, as a camera in use does.
    pub broken: AtomicBool,
}

impl FakeCamera {
}

impl Camera for FakeCamera {
    fn permit(&self) -> Permit {
        Permit::Granted
    }
    fn ask(&self, done: Answer) {
        done(true)
    }
    fn photo(&self, _: Facing) -> Result<Frame> {
        if self.broken.load(SeqCst) {
            return Err(Fault::Other("This camera won't open.".into()));
        }
        Ok(Frame { width: 8, height: 6, rgba: vec![128; 8 * 6 * 4] })
    }
    fn watch(&self, _: Facing, on_frame: Box<dyn FnMut(Frame) + Send>) -> Result<Stop> {
        Ok(listen(&self.seen, on_frame))
    }
}

/// Is where a test puts it.
#[derive(Default)]
pub struct FakeLocation {
    at: Mutex<Option<Fix>>,
    watcher: Listener<Fix>,
}

impl FakeLocation {
    pub fn go(&self, fix: Fix) {
        *lock(&self.at) = Some(fix);
        tell(&self.watcher, fix);
    }
}

impl Location for FakeLocation {
    fn permit(&self) -> Permit {
        Permit::Granted
    }
    fn ask(&self, done: Answer) {
        done(true)
    }
    fn last(&self) -> Option<Fix> {
        *lock(&self.at)
    }
    fn watch(&self, _: Duration, _: f32, on_fix: Box<dyn FnMut(Fix) + Send>) -> Result<Stop> {
        Ok(listen(&self.watcher, on_fix))
    }
}

/// Writes down what it was asked to do.
pub struct FakeDevice {
    pub shown: Mutex<Vec<Alert>>,
    pub sms_sent: Mutex<Vec<(String, String)>>,
    pub dialled: Mutex<Vec<String>>,
    pub copied: Mutex<Option<String>>,
    pub battery: AtomicI32,
    pub calm: AtomicBool,
    /// Sending an SMS fails, as on a computer.
    pub no_sms: AtomicBool,
    /// How often it vibrated.
    pub buzzed: AtomicI32,
}

impl Default for FakeDevice {
    fn default() -> Self {
        FakeDevice { shown: Mutex::default(), sms_sent: Mutex::default(), dialled: Mutex::default(), copied: Mutex::default(), battery: AtomicI32::new(-1), calm: AtomicBool::new(false), no_sms: AtomicBool::new(false), buzzed: AtomicI32::new(0) }
    }
}

impl Device for FakeDevice {
    fn alert(&self, alert: Alert) {
        self.clear(alert);
        lock(&self.shown).push(alert);
    }
    fn clear(&self, alert: Alert) {
        lock(&self.shown).retain(|a| std::mem::discriminant(a) != std::mem::discriminant(&alert));
    }
    fn battery(&self) -> i32 {
        self.battery.load(SeqCst)
    }
    fn sms(&self) -> Permit {
        if self.no_sms.load(SeqCst) { Permit::Absent } else { Permit::Granted }
    }
    fn ask_sms(&self, done: Answer) {
        done(self.sms() == Permit::Granted)
    }
    fn send_sms(&self, number: &str, text: &str) -> Result<()> {
        if self.no_sms.load(SeqCst) {
            return Err(Fault::Missing("This device cannot send an SMS."));
        }
        lock(&self.sms_sent).push((number.into(), text.into()));
        Ok(())
    }
    fn dial(&self, number: &str) -> Result<()> {
        lock(&self.dialled).push(number.into());
        Ok(())
    }
    fn copy_secret(&self, text: &str) -> Result<()> {
        *lock(&self.copied) = Some(text.into());
        Ok(())
    }
    fn buzz(&self, _: &[u32]) {
        self.buzzed.fetch_add(1, SeqCst);
    }
    fn calm(&self) -> bool {
        self.calm.load(SeqCst)
    }
}

/// Gives the replies a test has put in, one after the other. Not ready while there is none.
#[derive(Default)]
pub struct ScriptedBrain {
    pub replies: Mutex<VecDeque<String>>,
    /// Everything it was asked.
    pub asked: Mutex<Vec<PetAsk>>,
    stopped: AtomicBool,
}

impl PetBrain for ScriptedBrain {
    fn ready(&self) -> bool {
        !lock(&self.replies).is_empty()
    }
    fn open(&self) {}
    fn close(&self) {}
    fn write(&self, ask: &PetAsk, on_text: &mut dyn FnMut(&str) -> bool) -> Option<String> {
        lock(&self.asked).push(ask.clone());
        let reply = lock(&self.replies).pop_front()?;
        for (i, c) in reply.char_indices() {
            if self.stopped.load(SeqCst) || !on_text(&reply[..i + c.len_utf8()]) {
                return None;
            }
        }
        Some(reply)
    }
    fn cancel(&self) {
        self.stopped.store(true, SeqCst);
    }
    fn resume(&self) {
        self.stopped.store(false, SeqCst);
    }
}

// ---------------------------------------------------------------- encryption and network

/// NOT encryption: the text stays readable. It has the shape of the real thing (state in the store,
/// repeats refused) for tests on one computer. `is_real` is false, so nothing may leave the device.
pub struct OpenRatchet;

const OPEN: &[u8] = b"open";

impl Ratchet for OpenRatchet {
    fn is_real(&self) -> bool {
        false
    }
    fn keys(&self, store: &dyn Store) -> Result<(Vec<u8>, Vec<Change>)> {
        if let Some(k) = store.ratchet("identity")? {
            return Ok((k, vec![]));
        }
        let k = [OPEN, new_uid().as_bytes()].concat();
        Ok((k.clone(), vec![Change::SetRatchet("identity".into(), Some(k))]))
    }
    fn identity_in(&self, keys: &[u8]) -> Result<Vec<u8>> {
        if keys.starts_with(OPEN) { Ok(keys.to_vec()) } else { Err(Fault::Damaged) }
    }
    fn start(&self, _: &dyn Store, device: &str, keys: &[u8]) -> Result<Vec<Change>> {
        self.identity_in(keys)?;
        Ok(vec![Change::SetRatchet(format!("session.{device}"), Some(keys.to_vec()))])
    }
    fn encrypt(&self, store: &dyn Store, device: &str, plain: &[u8]) -> Result<(Vec<u8>, Vec<Change>)> {
        store.ratchet(&format!("session.{device}"))?.ok_or(Fault::NotPaired)?;
        let once = new_uid();
        Ok(([OPEN, once.as_bytes(), plain].concat(), vec![Change::SetRatchet("last".into(), Some(once.into_bytes()))]))
    }
    fn decrypt(&self, store: &dyn Store, device: &str, sealed: &[u8]) -> Result<(Vec<u8>, Vec<Change>)> {
        store.ratchet(&format!("session.{device}"))?.ok_or(Fault::NotPaired)?;
        let rest = sealed.strip_prefix(OPEN).filter(|r| r.len() >= 36).ok_or(Fault::Damaged)?;
        let (once, plain) = rest.split_at(36);
        let key = format!("got.{}", std::str::from_utf8(once).map_err(|_| Fault::Damaged)?);
        if store.ratchet(&key)?.is_some() {
            return Err(Fault::Damaged);
        }
        Ok((plain.to_vec(), vec![Change::SetRatchet(key, Some(vec![1]))]))
    }
    fn safety_number(&self, store: &dyn Store, contact: &Contact) -> Result<String> {
        let mine = store.ratchet("identity")?.ok_or(Fault::NotPaired)?;
        // The same sum on both sides; only good for tests.
        let sum = mine.iter().zip(contact.identity.iter().chain(std::iter::repeat(&0))).fold(7u64, |s, (a, b)| s * 31 % 99_991 + u64::from(a ^ b));
        Ok(format!("{sum:05}").repeat(12))
    }
}

#[derive(Default)]
struct Pipe {
    bytes: Mutex<(VecDeque<u8>, bool)>,
    more: Condvar,
}

/// One end of a [`Line`] inside this process.
pub struct MemoryLine {
    from: Arc<Pipe>,
    to: Arc<Pipe>,
    wait: Arc<Mutex<Option<Duration>>>,
}

/// Two ends joined to each other.
pub fn line_pair() -> (MemoryLine, MemoryLine) {
    let (a, b) = (Arc::new(Pipe::default()), Arc::new(Pipe::default()));
    let end = |from: &Arc<Pipe>, to: &Arc<Pipe>| MemoryLine { from: from.clone(), to: to.clone(), wait: Arc::default() };
    (end(&a, &b), end(&b, &a))
}

impl Read for MemoryLine {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        let wait = *lock(&self.wait);
        let mut b = lock(&self.from.bytes);
        while b.0.is_empty() && !b.1 {
            b = match wait {
                None => self.from.more.wait(b).unwrap_or_else(|e| e.into_inner()),
                Some(t) => {
                    let (b, late) = self.from.more.wait_timeout(b, t).unwrap_or_else(|e| e.into_inner());
                    if late.timed_out() && b.0.is_empty() && !b.1 {
                        return Err(io::ErrorKind::TimedOut.into());
                    }
                    b
                }
            };
        }
        let n = out.len().min(b.0.len());
        out.iter_mut().zip(b.0.drain(..n)).for_each(|(o, x)| *o = x);
        Ok(n)
    }
}

impl Write for MemoryLine {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        let mut b = lock(&self.to.bytes);
        if b.1 {
            return Err(io::ErrorKind::BrokenPipe.into());
        }
        b.0.extend(bytes);
        self.to.more.notify_all();
        Ok(bytes.len())
    }
    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

impl Line for MemoryLine {
    fn set_timeout(&self, t: Option<Duration>) -> io::Result<()> {
        *lock(&self.wait) = t;
        Ok(())
    }
    fn split(&self) -> io::Result<Box<dyn Line>> {
        Ok(Box::new(MemoryLine { from: self.from.clone(), to: self.to.clone(), wait: self.wait.clone() }))
    }
    fn close(&self) {
        for p in [&self.from, &self.to] {
            lock(&p.bytes).1 = true;
            p.more.notify_all();
        }
    }
}

type Desks = Arc<Mutex<HashMap<String, (Uid, Arc<dyn Inbox>)>>>;

/// A [`Transport`] between peers in this process, without HTTP and signatures. Requests are handled
/// on the caller's thread. Alone (`default`) it stays [`LinkState::Off`].
#[derive(Default)]
pub struct LoopTransport {
    desks: Desks,
    address: Option<String>,
    me: Mutex<Option<Uid>>,
    /// The other side cannot be reached for now.
    pub cut: Arc<AtomicBool>,
}

impl LoopTransport {
    /// Two that reach each other.
    pub fn pair() -> (Arc<Self>, Arc<Self>) {
        let (desks, cut) = (Desks::default(), Arc::<AtomicBool>::default());
        let one = |c: &str| Arc::new(LoopTransport { desks: desks.clone(), address: Some(c.repeat(56) + ".onion"), me: Mutex::default(), cut: cut.clone() });
        (one("a"), one("b"))
    }

    fn reach(&self, to: &str) -> std::result::Result<(Uid, Arc<dyn Inbox>), SendFault> {
        let me = lock(&self.me).clone().ok_or(SendFault::NotReady)?;
        if self.cut.load(SeqCst) {
            return Err(SendFault::Unreachable);
        }
        let inbox = lock(&self.desks).get(to).map(|d| d.1.clone()).ok_or(SendFault::Unreachable)?;
        Ok((me, inbox))
    }
}

impl Transport for LoopTransport {
    fn state(&self) -> LinkState {
        if lock(&self.me).is_some() { LinkState::Ready } else { LinkState::Off }
    }
    fn leaves_device(&self) -> bool {
        false
    }
    fn address(&self) -> Option<String> {
        self.address.clone()
    }
    fn start(&self, me: Me, inbox: Arc<dyn Inbox>) -> Result<()> {
        let address = self.address.clone().ok_or(Fault::Missing("Messaging needs a network part that is still to come."))?;
        lock(&self.desks).insert(address, (me.device.clone(), inbox));
        *lock(&self.me) = Some(me.device);
        Ok(())
    }
    fn send(&self, to: &str, path: Path, body: &[u8], _: Duration) -> std::result::Result<Vec<u8>, SendFault> {
        let (me, inbox) = self.reach(to)?;
        inbox.key_of(&me, path, body).ok_or(SendFault::Refused)?;
        inbox.receive(&me, path, body).ok_or(SendFault::Refused)
    }
    fn open_line(&self, to: &str, body: &[u8], _: Duration) -> std::result::Result<Box<dyn Line>, SendFault> {
        let (me, inbox) = self.reach(to)?;
        inbox.key_of(&me, Path::Call, body).ok_or(SendFault::Refused)?;
        if !inbox.wants_line(&me, body) {
            return Err(SendFault::Refused);
        }
        let (mine, theirs) = line_pair();
        inbox.take_line(&me, body, Box::new(theirs));
        Ok(Box::new(mine))
    }
    fn fetch(&self, _: &str, _: &str, _: Option<&[u8]>, _: usize) -> Result<(u16, Vec<u8>)> {
        Err(Fault::Missing("The internet needs a network part that is still to come."))
    }
    fn new_way(&self) {}
    fn close(&self) {
        if let Some(a) = &self.address {
            lock(&self.desks).remove(a);
        }
        *lock(&self.me) = None;
    }
}

// ---------------------------------------------------------------- chat

type Hearer = Box<dyn Fn(ChatEvent) + Send + Sync>;

/// A [`Chat`] without a network. As made by `new` nobody is paired and it says what is missing; with
/// [`with_contact`](Self::with_contact) screens and tests can use every page. What is sent waits as
/// "queued" until a test calls [`arrive`](Self::arrive).
pub struct MemoryChat {
    store: Arc<dyn Store>,
    clock: Arc<dyn Clock>,
    status: Mutex<ChatStatus>,
    vanish: Mutex<Vec<VanishMessage>>,
    pair: Mutex<PairState>,
    hearer: Mutex<Option<Hearer>>,
    /// What `set_active` was told last.
    pub active: AtomicBool,
}

impl MemoryChat {
    pub fn new(store: Arc<dyn Store>, clock: Arc<dyn Clock>) -> Self {
        let status = ChatStatus {
            contact: None,
            name: "Your contact".into(),
            link: LinkState::Off,
            online: false,
            typing: false,
            pending: 0,
            pending_since: None,
            last_heard: None,
            can_vanish: false,
            blocked: Some(Fault::Missing("Messages need the encryption and network parts, which are still to come.")),
        };
        MemoryChat { store, clock, status: Mutex::new(status), vanish: Mutex::default(), pair: Mutex::new(PairState::Idle), hearer: Mutex::default(), active: AtomicBool::new(false) }
    }

    /// Paired with a made-up, verified contact.
    pub fn with_contact(store: Arc<dyn Store>, clock: Arc<dyn Clock>, name: &str) -> Self {
        let chat = Self::new(store, clock);
        let contact = Contact { device: new_uid(), address: "c".repeat(56) + ".onion", sign_key: [1; 32], identity: vec![1], verified: true, key_changed: false, paired_at: chat.clock.now() };
        let _ = chat.store.commit(vec![Change::SetContact(Some(contact.clone())), Change::SetMeta(meta::CONTACT_NAME.into(), Some(name.into()))]);
        chat.set(|s| {
            s.contact = Some(contact);
            s.name = name.into();
            s.link = LinkState::Ready;
            s.can_vanish = true;
            s.blocked = None;
        });
        *lock(&chat.pair) = PairState::Done;
        chat
    }

    /// Changes what `status` says.
    pub fn set(&self, f: impl FnOnce(&mut ChatStatus)) {
        f(&mut lock(&self.status));
        self.tell(ChatEvent::Changed);
    }
    pub fn set_pair(&self, state: PairState) {
        *lock(&self.pair) = state;
        self.tell(ChatEvent::Changed);
    }
    /// Passes an event on, as the network would.
    pub fn tell(&self, event: ChatEvent) {
        if let Some(f) = &*lock(&self.hearer) {
            f(event)
        }
    }
    /// The contact writes this.
    pub fn hear(&self, text: &str) -> Uid {
        let uid = new_uid();
        let _ = self.store.commit(vec![Change::AddMessage(Message::theirs(uid.clone(), self.clock.now(), text))]);
        self.tell(ChatEvent::Changed);
        uid
    }
    /// All that waits reaches the contact.
    pub fn arrive(&self) -> Result<()> {
        let mut changes = vec![];
        for o in self.store.outbox()? {
            changes.extend(o.message.map(|m| Change::SetStatus(m, Status::Delivered)));
            changes.push(Change::Dequeue(o.id));
        }
        self.store.commit(changes)?;
        self.tell(ChatEvent::Changed);
        Ok(())
    }

    fn put(&self, kind: OutKind, message: Option<Uid>, mut changes: Vec<Change>) -> Result<()> {
        if let Some(why) = lock(&self.status).blocked.clone() {
            return Err(why);
        }
        changes.push(Change::Enqueue(OutItem { id: new_uid(), kind, message, sealed: vec![], created_at: self.clock.now() }));
        self.store.commit(changes)?;
        self.tell(ChatEvent::Changed);
        Ok(())
    }
}

impl Chat for MemoryChat {
    fn store(&self) -> Arc<dyn Store> {
        self.store.clone()
    }
    fn status(&self) -> ChatStatus {
        let mut s = lock(&self.status).clone();
        if let Ok(out) = self.store.outbox() {
            s.pending = out.len();
            s.pending_since = out.first().map(|o| o.created_at);
        }
        s
    }
    fn listen(&self, f: Hearer) {
        *lock(&self.hearer) = Some(f);
    }
    fn send(&self, text: &str, reply_to: Option<Uid>) -> Result<Uid> {
        if text.trim().is_empty() {
            return Err(Fault::Other("There is nothing to send.".into()));
        }
        let uid = new_uid();
        let m = Message { reply_to, ..Message::mine(uid.clone(), self.clock.now(), text.trim()) };
        self.put(OutKind::Message, Some(uid.clone()), vec![Change::AddMessage(m)])?;
        Ok(uid)
    }
    fn send_media(&self, a: Attachment) -> Result<Uid> {
        let uid = new_uid();
        let body = if a.kind == MessageKind::Voice { "Voice message" } else { "Photo" };
        let m = Message { kind: a.kind, ..Message::mine(uid.clone(), self.clock.now(), body) };
        self.put(OutKind::Message, Some(uid.clone()), vec![Change::AddMessage(m), Change::PutAttachment(Attachment { uid: uid.clone(), ..a })])?;
        Ok(uid)
    }
    fn share(&self, kind: &str, data: serde_json::Value) -> Result<SharedItem> {
        let item = SharedItem { id: new_uid(), at: self.clock.now(), by_me: true, kind: kind.into(), data: data.to_string() };
        self.put(OutKind::Shared, None, vec![Change::AddShared(item.clone())])?;
        Ok(item)
    }
    fn care(&self, care: Care, species: Option<Species>, name: Option<&str>) -> Result<PetEvent> {
        let e = PetEvent { id: new_uid(), at: self.clock.now(), by_me: true, care, species, name: name.map(Into::into) };
        self.put(OutKind::Pet, None, vec![Change::AddPet(e.clone())])?;
        Ok(e)
    }
    fn sos(&self, _: Option<Fix>) -> Result<Uid> {
        let uid = new_uid();
        let m = Message { kind: MessageKind::Sos, ..Message::mine(uid.clone(), self.clock.now(), "SOS: I need help now.") };
        self.put(OutKind::Sos, Some(uid.clone()), vec![Change::AddMessage(m)])?;
        Ok(uid)
    }
    fn share_place(&self, _: Fix, _: i32, _: Millis) -> Result<()> {
        self.put(OutKind::Place, None, vec![])
    }
    fn stop_place(&self) -> Result<()> {
        self.put(OutKind::Place, None, vec![])
    }
    fn set_active(&self, on: bool) {
        self.active.store(on, SeqCst);
    }
    fn set_typing(&self, _: bool) {}
    fn seen(&self, _: &str) {}
    fn wake(&self) {}
    fn vanishing(&self) -> Vec<VanishMessage> {
        lock(&self.vanish).clone()
    }
    fn send_vanish(&self, body: &str, photo: Option<(Vec<u8>, u32, u32)>, seconds: u32) -> Result<()> {
        if let Some(why) = lock(&self.status).blocked.clone() {
            return Err(why);
        }
        let (photo, width, height) = photo.map_or((None, 0, 0), |(b, w, h)| (Some(Arc::new(b)), w, h));
        lock(&self.vanish).push(VanishMessage { id: new_uid(), sent_at: self.clock.now(), from_me: true, body: body.into(), photo, width, height, seconds, state: VanishState::Waiting, goes_at: None });
        self.tell(ChatEvent::Changed);
        Ok(())
    }
    fn vanish_read(&self, id: &str) {
        let up = self.clock.uptime();
        for m in lock(&self.vanish).iter_mut().filter(|m| m.id == id && m.goes_at.is_none()) {
            m.state = VanishState::Read;
            m.goes_at = Some(up + i64::from(m.seconds) * 1000);
        }
        self.tell(ChatEvent::Changed);
    }
    fn offer_call(&self, _: &str, _: &[u8; 32]) -> Result<()> {
        self.put(OutKind::Call, None, vec![])
    }
    fn end_call(&self, _: &str, _: &str) -> Result<()> {
        self.put(OutKind::Call, None, vec![])
    }
    fn open_call(&self, _: &str) -> Result<Box<dyn Line>> {
        Err(Fault::Missing("Calls need a network part that is still to come."))
    }
    fn on_call_line(&self, _: Box<dyn Fn(&str, Box<dyn Line>) -> bool + Send + Sync>) {}
    fn my_code(&self) -> Option<String> {
        None
    }
    fn pair_open(&self, _: bool) {}
    fn pair_with(&self, _: &str) -> Result<()> {
        Err(Fault::Missing("Pairing needs the encryption and network parts, which are still to come."))
    }
    fn pair_state(&self) -> PairState {
        lock(&self.pair).clone()
    }
    fn pair_cancel(&self) {
        self.set_pair(PairState::Idle);
    }
    fn pair_answer(&self, yes: bool, _: Option<&str>) {
        self.set_pair(if yes { PairState::Compare } else { PairState::Idle });
    }
    fn safety_number(&self) -> Result<String> {
        lock(&self.status).contact.as_ref().map(|_| "12345".repeat(12)).ok_or(Fault::NotPaired)
    }
    fn confirm_safety(&self) -> Result<()> {
        self.set_pair(PairState::Done);
        Ok(())
    }
    fn unpair(&self) -> Result<()> {
        self.store.commit(vec![Change::SetContact(None), Change::ClearOutbox])?;
        lock(&self.vanish).clear();
        self.set(|s| {
            s.contact = None;
            s.blocked = Some(Fault::NotPaired);
        });
        self.set_pair(PairState::Idle);
        Ok(())
    }
    fn close(&self) {
        lock(&self.vanish).clear();
        *lock(&self.hearer) = None;
    }
}

#[cfg(test)]
pub mod tests {
    use super::*;

    /// What every store must do. Call it from the real store's tests too.
    pub fn check_store(s: &dyn Store) {
        let imported = |body: &str| Message { uid: None, source: Source::WhatsApp, status: None, ..Message::mine(new_uid(), 5, body) };
        let (a, b) = (new_uid(), new_uid());
        let first = Message::mine(a.clone(), 10, "one");
        assert_eq!(s.commit(vec![Change::AddMessage(first.clone()), Change::AddMessage(first)]), Ok(1));
        assert_eq!(s.commit(vec![Change::AddMessage(Message::theirs(b.clone(), 7, "ü".repeat(700))), Change::AddMessage(imported("old")), Change::AddMessage(imported("old"))]), Ok(2));
        let all = s.latest(10).unwrap();
        assert_eq!(all.iter().map(|m| m.sent_at).collect::<Vec<_>>(), [5, 7, 10]);
        assert_eq!((all[1].body.chars().count(), all[1].shortened), (600, true));
        assert_eq!(s.full_body(all[1].row).unwrap().chars().count(), 700);
        assert_eq!(s.before(all[2].sent_at, all[2].row, 1).unwrap(), [all[1].clone()]);
        assert_eq!(s.texts(0, 100).unwrap(), ["one"]);

        assert_eq!(s.commit(vec![Change::SetStatus(a.clone(), Status::Delivered), Change::SetStatus(a.clone(), Status::Sent)]), Ok(1));
        assert_eq!(s.commit(vec![Change::SeenUpTo(10)]), Ok(1));
        assert_eq!(s.message(&a).unwrap().unwrap().status, Some(Status::Seen));
        assert_eq!(s.message(&b).unwrap().unwrap().status, Some(Status::Received));

        let out = |kind| Change::Enqueue(OutItem { id: new_uid(), kind, message: None, sealed: vec![1], created_at: 1 });
        s.commit(vec![out(OutKind::Place), out(OutKind::Message), out(OutKind::Place)]).unwrap();
        assert_eq!(s.outbox().unwrap().iter().map(|o| o.kind).collect::<Vec<_>>(), [OutKind::Message, OutKind::Place]);

        let place = |at, until| Place { at, lat: 1.0, lon: 2.0, accuracy: 0.0, battery: -1, until, sos: false };
        assert_eq!(s.commit(vec![Change::SetPlace(Some(place(5, 50))), Change::SetPlace(Some(place(4, 90)))]), Ok(1));
        assert_eq!((s.place(49).unwrap().map(|p| p.at), s.place(50).unwrap()), (Some(5), None));

        let version = s.version();
        assert_eq!(s.commit(vec![Change::SetMeta("k".into(), None)]), Ok(0));
        assert_eq!(s.version(), version);
        s.commit(vec![Change::SetMeta("k".into(), Some("v".into()))]).unwrap();
        assert!(s.version() > version);
        s.close();
        assert_eq!(s.meta("k"), Err(Fault::Locked));
    }

    #[test]
    fn the_memory_store_keeps_the_contract() {
        check_store(&MemoryStore::default());
    }

    #[test]
    fn a_sealed_ticket_opens_only_for_its_purpose() {
        let s = MemorySealer::default();
        let t = s.seal("a", b"hello").unwrap();
        assert!(!t.windows(5).any(|w| w == b"hello"));
        assert_eq!(s.open("a", &t).unwrap(), b"hello");
        assert_eq!(s.open("b", &t), Err(Fault::Damaged));
        assert_eq!(MemorySealer::default().open("a", &t), Err(Fault::Damaged));
    }

    #[test]
    fn a_line_carries_bytes_both_ways_and_ends() {
        let (mut a, mut b) = line_pair();
        a.write_all(b"hi").unwrap();
        let mut two = [0; 2];
        b.read_exact(&mut two).unwrap();
        assert_eq!(&two, b"hi");
        b.set_timeout(Some(Duration::from_millis(1))).unwrap();
        assert_eq!(b.read(&mut two).unwrap_err().kind(), io::ErrorKind::TimedOut);
        let mut half = b.split().unwrap();
        half.write_all(b"yo").unwrap();
        b.close();
        let mut rest = vec![];
        a.read_to_end(&mut rest).unwrap();
        assert_eq!(rest, b"yo");
        assert!(a.write_all(b"x").is_err());
    }

    #[test]
    fn peers_reach_each_other_until_the_line_is_cut() {
        struct Echo;
        impl Inbox for Echo {
            fn key_of(&self, _: &str, path: Path, _: &[u8]) -> Option<[u8; 32]> {
                (path != Path::Pair).then_some([0; 32])
            }
            fn receive(&self, sender: &str, _: Path, body: &[u8]) -> Option<Vec<u8>> {
                Some([sender.as_bytes(), body].concat())
            }
            fn wants_line(&self, _: &str, _: &[u8]) -> bool {
                true
            }
            fn take_line(&self, _: &str, _: &[u8], mut line: Box<dyn Line>) {
                line.write_all(b"call").unwrap();
            }
        }
        let (a, b) = LoopTransport::pair();
        let t = Duration::from_secs(1);
        let to = b.address().unwrap();
        assert_eq!(a.send(&to, Path::Ping, b"", t), Err(SendFault::NotReady));
        a.start(Me { device: "me".into(), seed: [0; 32] }, Arc::new(Echo)).unwrap();
        assert_eq!(a.send(&to, Path::Ping, b"", t), Err(SendFault::Unreachable));
        b.start(Me { device: "you".into(), seed: [0; 32] }, Arc::new(Echo)).unwrap();
        assert_eq!(a.send(&to, Path::Envelope, b"!", t).unwrap(), b"me!");
        assert_eq!(a.send(&to, Path::Pair, b"!", t), Err(SendFault::Refused));
        let mut four = [0; 4];
        a.open_line(&to, b"", t).unwrap_or_else(|_| panic!("no line")).read_exact(&mut four).unwrap();
        assert_eq!(&four, b"call");
        a.cut.store(true, SeqCst);
        assert_eq!(a.send(&to, Path::Ping, b"", t), Err(SendFault::Unreachable));
    }

    #[test]
    fn the_open_ratchet_needs_a_session_and_refuses_repeats() {
        let (s, r) = (MemoryStore::default(), OpenRatchet);
        assert!(!r.is_real());
        let (keys, c) = r.keys(&s).unwrap();
        s.commit(c).unwrap();
        assert_eq!(r.keys(&s).unwrap().0, keys);
        assert_eq!(r.encrypt(&s, "d", b"x").unwrap_err(), Fault::NotPaired);
        s.commit(r.start(&s, "d", &keys).unwrap()).unwrap();
        let (sealed, _) = r.encrypt(&s, "d", b"x").unwrap();
        let (plain, c) = r.decrypt(&s, "d", &sealed).unwrap();
        assert_eq!(plain, b"x");
        s.commit(c).unwrap();
        assert!(r.decrypt(&s, "d", &sealed).is_err());
    }

    #[test]
    fn the_memory_chat_says_what_is_missing_and_queues_with_a_contact() {
        let clock: Arc<dyn Clock> = Arc::new(ManualClock::new(1000));
        let alone = MemoryChat::new(Arc::new(MemoryStore::default()), clock.clone());
        assert!(matches!(alone.send("hi", None), Err(Fault::Missing(_))));
        assert_eq!(alone.store().count(), Ok(0));

        let chat = MemoryChat::with_contact(Arc::new(MemoryStore::default()), clock, "Ann");
        let heard = Arc::new(AtomicI32::new(0));
        let h = heard.clone();
        chat.listen(Box::new(move |_| { h.fetch_add(1, SeqCst); }));
        assert!(chat.send("  ", None).is_err());
        let uid = chat.send("hi", None).unwrap();
        assert_eq!(chat.status().pending, 1);
        assert_eq!(chat.store().message(&uid).unwrap().unwrap().status, Some(Status::Queued));
        chat.arrive().unwrap();
        assert_eq!(chat.store().message(&uid).unwrap().unwrap().status, Some(Status::Delivered));
        assert_eq!(heard.load(SeqCst), 2);
    }

    #[test]
    fn a_microphone_is_heard_only_while_recording() {
        let mic = SilentAudio::default();
        let p = Packet { opus: vec![1], level: 0.5, bands: [0.0; BANDS] };
        assert!(!mic.hear(p.clone()));
        let n = Arc::new(AtomicI32::new(0));
        let m = n.clone();
        let going = mic.record(Box::new(move |_| { m.fetch_add(1, SeqCst); })).unwrap();
        assert!(mic.hear(p.clone()));
        drop(going);
        assert!(!mic.hear(p));
        assert_eq!(n.load(SeqCst), 1);
    }
}
