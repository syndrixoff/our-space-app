//! The real [`Chat`](crate::api::Chat): joins the store, the encryption, the network, pairing and the
//! vanish room. Each step is one commit, so a crash can neither lose nor double a message.
//!
//! Two threads: one sends what waits and may sit in a slow send for a long time; the other keeps the
//! time (pings, pairing retries, the SOS clock, vanishing). No lock is held while something is sent.

use std::collections::HashSet;
use std::sync::{Arc, Condvar, Mutex, MutexGuard, OnceLock};
use std::time::Duration;

use base64::engine::general_purpose::STANDARD;
use base64::Engine;
use serde_json::{json, Value};
use zeroize::Zeroizing;

use crate::activation;
use crate::api::*;
use crate::chat::live::{self, LiveSignals};
use crate::chat::outbox::{retry_after, OutboxOrder};
use crate::chat::vanish_room::VanishRoom;
use crate::chat::wire::{self, Payload, Ping};
use crate::files::Prefs;
use crate::map;
use crate::pairing::code::PairCode;
use crate::pairing::flow::{Do, Event, Flow};
use crate::pairing::invite::Invite;
use crate::pairing::request::{self, PairMessage};

const ENVELOPE_WAIT: Duration = Duration::from_secs(90);
const PING_WAIT: Duration = Duration::from_secs(30);
const CALL_WAIT: Duration = Duration::from_secs(60);
/// A ping this often keeps a warm line; a warm line makes a message arrive in seconds.
const PING_EVERY: i64 = 75_000;
const SMS_AFTER: i64 = 15_000;
/// A nudge older than this is kept but not felt.
const TOUCH_FRESH: u64 = 600_000;
/// A ring further off than this from now is stale.
const CALL_FRESH: u64 = 60_000;
const SOS_PLACE_FOR: i64 = 3_600_000;
const MAX_SHARED: usize = 4096;
const SOS_TEXT: &str = "SOS: I need help now.";
const BUZZ: [u32; 8] = [0, 70, 110, 90, 520, 70, 110, 90];
/// Own small values: who this device is on the network.
const DEVICE: &str = "device_id";
const SEED: &str = "device_seed";

const PONG: &[u8] = br#"{"online":true}"#;
const ACCEPTED: &[u8] = br#"{"accepted":true}"#;

const NO_RATCHET: Fault = Fault::Missing("This version of Sol has no real encryption, so it sends nothing.");
const NOT_ACTIVATED: &str = "Their copy of the app isn't activated, or it's an older version. You each need your own download of the current version from syndrix.tech.";
const BAD_KEYS: &str = "Their device answered with different keys from its code. Pair again, face to face.";
const BAD_ANSWER: &str = "Their device's answer was damaged. Try again.";

/// Starts the network and the worker threads. While `parts.ratchet` is a stand-in and the transport
/// leaves this device, nothing is sent and `status().blocked` says which part is missing.
///
/// Besides the stored outbox and the vanish room it keeps the SOS clock: 15 seconds after an SOS that
/// was not delivered, the text goes out through `parts.device.send_sms` (`map::sos_text`).
pub fn start(parts: &Parts, prefs: Arc<Prefs>, store: Arc<dyn Store>) -> Result<Arc<dyn Chat>> {
    let messenger = Messenger::open(parts, prefs, store, true)?;
    let core = messenger.0.clone();
    spawn("sol-send", move || core.send_loop())?;
    let core = messenger.0.clone();
    spawn("sol-time", move || core.time_loop())?;
    Ok(Arc::new(messenger))
}

fn spawn(name: &str, f: impl FnOnce() + Send + 'static) -> Result<()> {
    std::thread::Builder::new().name(name.into()).spawn(f).map(drop).map_err(Fault::from)
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

struct Messenger(Arc<Core>);

type Hearer = Arc<dyn Fn(ChatEvent) + Send + Sync>;
type CallLine = Arc<dyn Fn(&str, Box<dyn Line>) -> bool + Send + Sync>;

/// A pairing message that is to be sent.
struct PairSend {
    address: String,
    message: PairMessage,
    attempt: u64,
}

/// What the screens last saw of the things that change by themselves.
#[derive(Default, PartialEq)]
struct Shown {
    link: Option<LinkState>,
    online: bool,
    typing: bool,
    vanishing: usize,
}

struct State {
    flow: Flow,
    live: LiveSignals,
    pair_page: bool,
    /// The code that was scanned.
    code: Option<PairCode>,
    my_invite: Option<Vec<u8>>,
    /// Goes up with each start and cancel, so that a late answer is dropped.
    attempt: u64,
    pair_error: Option<String>,
    pair_sends: Vec<PairSend>,
    /// Uptime of the next delivery run.
    flush_at: Option<i64>,
    failures: u32,
    /// SOS messages whose SMS clock runs: id, uptime, position.
    sos: Vec<(Uid, i64, Option<Fix>)>,
    ping_wanted: bool,
    pinging: bool,
    /// Uptime of the last ping we sent.
    last_ping: Option<i64>,
    last_heard: Option<Millis>,
    ready: bool,
    active: bool,
    closed: bool,
    shown: Shown,
}

struct Core {
    parts: Parts,
    prefs: Arc<Prefs>,
    store: Arc<dyn Store>,
    me: Uid,
    seed: Zeroizing<[u8; 32]>,
    /// Why nothing at all can be sent with these parts.
    missing: OnceLock<Fault>,
    /// Also keeps the steps of the encryption one after another.
    state: Mutex<State>,
    bell: Condvar,
    order: Mutex<OutboxOrder>,
    room: VanishRoom,
    hearer: Mutex<Option<Hearer>>,
    call_line: Mutex<Option<CallLine>>,
    threads: bool,
}

/// Who this device is, made at the first start.
fn identity(store: &dyn Store) -> Result<(Uid, Zeroizing<[u8; 32]>)> {
    let seed = store.meta(SEED)?.and_then(|s| STANDARD.decode(s).ok()).and_then(|b| <[u8; 32]>::try_from(b).ok());
    if let (Some(me), Some(seed)) = (store.meta(DEVICE)?.filter(|d| is_uid(d)), seed) {
        return Ok((me, Zeroizing::new(seed)));
    }
    let me = new_uid();
    let mut seed = Zeroizing::new([0; 32]);
    getrandom::fill(&mut *seed).map_err(|e| Fault::Other(format!("No random bytes: {e}.")))?;
    store.commit(vec![Change::SetMeta(DEVICE.into(), Some(me.clone())), Change::SetMeta(SEED.into(), Some(STANDARD.encode(*seed)))])?;
    Ok((me, seed))
}

impl Messenger {
    /// Without threads nothing happens by itself: a test calls `step` and `deliver_due`.
    fn open(parts: &Parts, prefs: Arc<Prefs>, store: Arc<dyn Store>, threads: bool) -> Result<Self> {
        let (me, seed) = identity(&*store)?;
        let state = State {
            flow: Flow::new(me.clone(), store.contact()?.is_some()),
            live: LiveSignals::default(),
            pair_page: false,
            code: None,
            my_invite: None,
            attempt: 0,
            pair_error: None,
            pair_sends: vec![],
            flush_at: Some(parts.clock.uptime()),
            failures: 0,
            sos: vec![],
            ping_wanted: false,
            pinging: false,
            last_ping: None,
            last_heard: None,
            ready: false,
            active: false,
            closed: false,
            shown: Shown::default(),
        };
        let core = Arc::new(Core {
            room: VanishRoom::new(parts.clock.clone()),
            parts: parts.clone(),
            prefs,
            store,
            me,
            seed,
            missing: OnceLock::new(),
            state: Mutex::new(state),
            bell: Condvar::new(),
            order: Mutex::default(),
            hearer: Mutex::default(),
            call_line: Mutex::default(),
            threads,
        });
        let started = if !parts.ratchet.is_real() && parts.transport.leaves_device() {
            Err(NO_RATCHET)
        } else {
            parts.transport.start(Me { device: core.me.clone(), seed: *core.seed }, core.clone())
        };
        if let Err(why) = started {
            let _ = core.missing.set(why);
        }
        Ok(Messenger(core))
    }
}

impl Inbox for Core {
    fn key_of(&self, sender: &str, path: Path, body: &[u8]) -> Option<[u8; 32]> {
        match self.store.contact().ok()? {
            Some(c) => (sender == c.device).then_some(c.sign_key),
            // A stranger: only a request to pair, while the pair page is open.
            None if path == Path::Pair && lock(&self.state).pair_page => match request::decode(body)? {
                PairMessage::Ask { to, invite, .. } if to == self.me => {
                    let invite = Invite::parse(&invite, &*self.parts.ratchet).ok()?;
                    (invite.device == sender && sender != self.me).then_some(invite.sign_key)
                }
                _ => None,
            },
            None => None,
        }
    }

    fn receive(&self, sender: &str, path: Path, body: &[u8]) -> Option<Vec<u8>> {
        let mut st = lock(&self.state);
        if st.closed {
            return None;
        }
        if path == Path::Pair {
            let reply = self.pair_request(&mut st, sender, body);
            self.bell.notify_all();
            drop(st);
            self.changed();
            return reply;
        }
        let contact = self.store.contact().ok()??;
        if sender != contact.device {
            return None;
        }
        st.last_heard = Some(self.now());
        // Hearing from them at all means they accepted, even if their answer got lost on the way.
        if matches!(st.flow.state(), PairState::Asking { .. }) {
            self.pair_event(&mut st, Event::SignOfLife { from: sender.into() });
        }
        match path {
            Path::Ping => {
                self.hear_ping(&mut st, body);
                drop(st);
                self.changed();
                Some(PONG.to_vec())
            }
            Path::Envelope => {
                // As their key changed, nothing is taken until the numbers are compared again.
                let events = if contact.key_changed { None } else { self.envelope(&mut st, &contact, body) };
                if events.is_some() {
                    self.flush_in(&mut st, 0);
                }
                drop(st);
                let reply = events.is_some().then(|| ACCEPTED.to_vec());
                // Emitted with no lock held: a refused one may have marked their key as changed.
                self.emit(events.unwrap_or_else(|| vec![ChatEvent::Changed]));
                reply
            }
            Path::Call | Path::Pair => None,
        }
    }

    fn wants_line(&self, sender: &str, body: &[u8]) -> bool {
        self.call_id(sender, body).is_some()
    }

    fn take_line(&self, sender: &str, body: &[u8], line: Box<dyn Line>) {
        let take = lock(&self.call_line).clone();
        match (self.call_id(sender, body), take) {
            // A refused line is dropped by whoever refused it.
            (Some(id), Some(take)) => {
                take(&id, line);
            }
            _ => line.close(),
        }
    }
}

impl Core {
    fn now(&self) -> Millis {
        self.parts.clock.now()
    }
    fn up(&self) -> i64 {
        self.parts.clock.uptime()
    }
    fn share_live(&self) -> bool {
        self.prefs.get(live::KEY).as_deref() != Some("0")
    }
    fn link(&self) -> LinkState {
        if self.missing.get().is_some() {
            LinkState::Off
        } else {
            self.parts.transport.state()
        }
    }

    fn emit(&self, events: impl IntoIterator<Item = ChatEvent>) {
        let hearer = lock(&self.hearer).clone();
        if let Some(f) = hearer {
            events.into_iter().for_each(|e| f(e));
        }
    }
    fn changed(&self) {
        self.emit([ChatEvent::Changed]);
    }

    /// A delivery run is due in `ms`, unless one is due sooner.
    fn flush_in(&self, st: &mut State, ms: i64) {
        let at = self.up() + ms;
        st.flush_at = Some(st.flush_at.map_or(at, |old| old.min(at)));
        self.bell.notify_all();
    }

    /// The contact that messages may go to.
    fn trusted(&self) -> Result<Contact> {
        if let Some(why) = self.missing.get() {
            return Err(why.clone());
        }
        let contact = self.store.contact()?.ok_or(Fault::NotPaired)?;
        contact.trusted()?;
        Ok(contact)
    }

    /// Encrypts `payload` for the contact. The ratchet's step is returned, not yet saved.
    fn seal(&self, contact: &Contact, payload: &Payload) -> Result<(Vec<u8>, Vec<Change>)> {
        let plain = Zeroizing::new(wire::encode(payload)?);
        self.parts.ratchet.encrypt(&*self.store, &contact.device, &plain)
    }

    /// Stores `changes` and the sealed `payload` in one commit, and wakes the sender.
    fn enqueue(&self, kind: OutKind, message: Option<Uid>, payload: &Payload, mut changes: Vec<Change>) -> Result<()> {
        {
            let mut st = lock(&self.state);
            let contact = self.trusted()?;
            let (sealed, step) = self.seal(&contact, payload)?;
            changes.extend(step);
            changes.push(Change::Enqueue(OutItem { id: new_uid(), kind, message, sealed, created_at: self.now() }));
            self.store.commit(changes)?;
            self.flush_in(&mut st, 0);
        }
        self.changed();
        Ok(())
    }

    // ------------------------------------------------ sending

    fn send_loop(&self) {
        let mut st = lock(&self.state);
        while !st.closed {
            let left = st.flush_at.map(|at| at - self.up());
            if left.is_some_and(|ms| ms <= 0) {
                drop(st);
                self.deliver_due();
                st = lock(&self.state);
                continue;
            }
            let wait = Duration::from_millis(left.unwrap_or(1000).clamp(10, 1000) as u64);
            st = self.bell.wait_timeout(st, wait).unwrap_or_else(|e| e.into_inner()).0;
        }
    }

    /// Runs the delivery if it is due.
    fn deliver_due(&self) -> bool {
        {
            let mut st = lock(&self.state);
            if st.closed || st.flush_at.is_none_or(|at| at > self.up()) {
                return false;
            }
            st.flush_at = None;
        }
        self.deliver();
        true
    }

    /// Sends everything that waits, one at a time, looking again each time: an SOS written meanwhile
    /// goes next. Stops at the first failure and asks for another run later.
    fn deliver(&self) {
        let Ok(mut order) = self.order.try_lock() else { return };
        order.begin();
        let mut skip: HashSet<Uid> = HashSet::new();
        loop {
            if lock(&self.state).closed {
                return;
            }
            let Ok(contact) = self.trusted() else { return };
            let Ok(mut items) = self.store.outbox() else { return };
            let vanishing = self.room.line();
            let in_memory: HashSet<Uid> = vanishing.iter().map(|o| o.id.clone()).collect();
            items.extend(vanishing);
            if items.is_empty() {
                break;
            }
            if self.parts.transport.state() != LinkState::Ready {
                return self.flush_in(&mut lock(&self.state), 2000);
            }
            items.sort_by_key(|o| o.created_at);
            let Some(item) = order.line(items).into_iter().find(|o| !skip.contains(&o.id)) else { break };
            let body = json!({ "envelopeId": item.id, "ciphertext": STANDARD.encode(&item.sealed) }).to_string();
            let answer = self.parts.transport.send(&contact.address, Path::Envelope, body.as_bytes(), ENVELOPE_WAIT);
            let mut st = lock(&self.state);
            if st.closed {
                return;
            }
            match answer {
                // Their device answers only after storing it, so this answer is the delivery receipt.
                Ok(reply) if serde_json::from_slice::<Value>(&reply).is_ok_and(|v| v["accepted"] == true) => {
                    st.failures = 0;
                    st.last_heard = Some(self.now());
                    if in_memory.contains(&item.id) {
                        self.room.delivered(&item.id);
                    } else {
                        let mut changes = vec![Change::Dequeue(item.id.clone())];
                        changes.extend(item.message.map(|m| Change::SetStatus(m, Status::Delivered)));
                        if self.store.commit(changes).is_err() {
                            return;
                        }
                    }
                    drop(st);
                    self.changed();
                }
                // Their device is there but won't take this one: it steps back, and the rest go on.
                Err(SendFault::Refused) => {
                    st.last_heard = Some(self.now());
                    let pause = order.refused(&item.id);
                    skip.insert(item.id);
                    if pause {
                        break;
                    }
                }
                Err(SendFault::NotReady) => return self.flush_in(&mut st, 2000),
                Ok(_) | Err(SendFault::Unreachable) => {
                    st.failures += 1;
                    let wait = i64::from(retry_after(st.failures)) * 1000;
                    return self.flush_in(&mut st, wait);
                }
            }
        }
        if !skip.is_empty() {
            self.flush_in(&mut lock(&self.state), 60_000);
        }
    }

    // ------------------------------------------------ keeping time

    fn time_loop(self: &Arc<Self>) {
        loop {
            self.step();
            let st = lock(&self.state);
            if st.closed {
                return;
            }
            drop(self.bell.wait_timeout(st, Duration::from_millis(100)));
        }
    }

    /// Does everything that is due now. True when something was sent or done.
    fn step(self: &Arc<Self>) -> bool {
        let mut did = false;
        let up = self.up();
        let contact = self.store.contact().ok().flatten();
        let link = self.link();
        let share = self.share_live();
        self.room.sweep();
        let vanishing = self.room.messages().len();
        let (due, ping, pairs, redraw) = {
            let mut st = lock(&self.state);
            if st.closed {
                return false;
            }
            // The network has just come up: send what waits and say that we are here.
            let ready = link == LinkState::Ready;
            if ready && !st.ready {
                st.ping_wanted = true;
                self.flush_in(&mut st, 0);
                did = true;
            }
            st.ready = ready;

            let (due, waiting): (Vec<_>, Vec<_>) = std::mem::take(&mut st.sos).into_iter().partition(|(_, at, _)| *at <= up);
            st.sos = waiting;

            if st.flow.wakes_at().is_some_and(|at| at <= up) {
                self.pair_event(&mut st, Event::Tick);
                did = true;
            }
            let pairs = std::mem::take(&mut st.pair_sends);

            let mut ping = None;
            if let Some(c) = contact.filter(|_| ready && !st.pinging) {
                if st.last_ping.is_some_and(|at| up - at >= PING_EVERY) {
                    st.ping_wanted = true;
                }
                let body = if std::mem::take(&mut st.ping_wanted) {
                    let live = share.then(|| st.live.mine(up));
                    Some(wire::encode_ping(&Ping { can_vanish: true, live }))
                } else {
                    st.live.next(share, up).map(|p| wire::encode_ping(&p))
                };
                if let Some(body) = body {
                    st.pinging = true;
                    st.last_ping = Some(up);
                    ping = Some((c.address, body));
                }
            }

            let shown = Shown { link: Some(link), online: share && st.live.online(up), typing: share && st.live.typing(up), vanishing };
            let redraw = shown != st.shown;
            st.shown = shown;
            (due, ping, pairs, redraw)
        };
        for (id, _, at) in due {
            self.sms_backup(&id, at);
            did = true;
        }
        if let Some((address, body)) = ping {
            did = true;
            self.apart(move |core| {
                let arrived = core.parts.transport.send(&address, Path::Ping, &body, PING_WAIT).is_ok();
                let mut st = lock(&core.state);
                st.pinging = false;
                if arrived {
                    st.last_heard = Some(core.now());
                }
            });
        }
        for send in pairs {
            did = true;
            self.apart(move |core| core.pair_send(send));
        }
        if redraw {
            self.changed();
        }
        did
    }

    /// Runs a slow send away from the clock, so that a device that is off holds nothing up.
    fn apart(self: &Arc<Self>, f: impl FnOnce(&Core) + Send + 'static) {
        if self.threads {
            let core = self.clone();
            // Without a thread to run it, it is dropped and tried again by its own retry.
            let _ = spawn("sol-net", move || f(&core));
        } else {
            f(self)
        }
    }

    /// An SOS that has not arrived goes out by SMS too, once.
    fn sms_backup(&self, id: &str, at: Option<Fix>) {
        let Ok(Some(message)) = self.store.message(id) else { return };
        if message.status.is_some_and(|s| s >= Status::Delivered) {
            return;
        }
        let meta = |key| self.store.meta(key).ok().flatten();
        let call = meta(meta::EMERGENCY_NUMBER).unwrap_or_else(|| map::EMERGENCY.into());
        let note = match meta(meta::SOS_NUMBER).and_then(|n| map::clean_number(&n, false)) {
            None => format!("Your SOS hasn't arrived yet and there's no number for an SMS backup. In danger, call {call}."),
            Some(number) => match self.parts.device.send_sms(&number, &map::sos_text(at)) {
                Ok(()) => "Your SOS hasn't arrived over the internet yet: it was also sent by SMS.".into(),
                Err(_) => format!("Your SOS hasn't arrived yet and the SMS backup couldn't be sent. In danger, call {call}."),
            },
        };
        self.emit([ChatEvent::SosNote(note)]);
    }

    // ------------------------------------------------ receiving

    fn call_id(&self, sender: &str, body: &[u8]) -> Option<String> {
        if self.store.contact().ok()??.device != sender {
            return None;
        }
        let body: Value = serde_json::from_slice(body).ok()?;
        body["call"].as_str().filter(|id| is_uid(id)).map(String::from)
    }

    fn hear_ping(&self, st: &mut State, body: &[u8]) {
        let ping = wire::decode_ping(body);
        let up = self.up();
        let mut changes = vec![];
        if ping.can_vanish {
            changes.push(Change::SetMeta(meta::CAN_VANISH.into(), Some("1".into())));
        }
        if let Some(uid) = st.live.heard(&ping, self.share_live(), up) {
            if let Ok(Some(m)) = self.store.message(&uid) {
                if m.from_me {
                    changes.push(Change::SeenUpTo(m.sent_at));
                }
            }
        }
        // Nothing to answer with when it cannot be saved: the next ping says it again.
        let _ = self.store.commit(changes);
        // They are there: send what waits, and open our own line back.
        if st.last_ping.is_none_or(|at| up - at >= PING_EVERY - 5_000) {
            st.ping_wanted = true;
        }
        self.flush_in(st, 0);
    }

    /// Takes one envelope in: decrypt, apply and remember it in one commit. `None` refuses it, so that
    /// the sender keeps it.
    fn envelope(&self, st: &mut State, contact: &Contact, body: &[u8]) -> Option<Vec<ChatEvent>> {
        let body: Value = serde_json::from_slice(body).ok()?;
        let id = body["envelopeId"].as_str().filter(|id| is_uid(id))?;
        let sealed = STANDARD.decode(body["ciphertext"].as_str()?).ok()?;
        // Sent again because our answer got lost: say yes again, show nothing twice.
        if self.store.envelope_seen(id).ok()? {
            return Some(vec![]);
        }
        let (plain, mut changes) = match self.parts.ratchet.decrypt(&*self.store, &contact.device, &sealed) {
            Ok((plain, step)) => (Zeroizing::new(plain), step),
            Err(Fault::NotVerified) => {
                // Their key changed: nothing more goes until the numbers are compared again.
                let _ = self.store.commit(vec![Change::SetContact(Some(Contact { key_changed: true, verified: false, ..contact.clone() }))]);
                return None;
            }
            Err(_) => return None,
        };
        let payload = wire::decode(&plain).ok()?;
        let now = self.now();
        let mut events = vec![ChatEvent::Changed];
        let mut vanishing = None;
        let (mut arrived, mut sos, mut nudge) = (false, false, false);
        match payload {
            Payload::Text { id, at, body, reply_to } => {
                changes.push(Change::AddMessage(Message { reply_to, ..Message::theirs(id, at, body) }));
                arrived = true;
            }
            Payload::Media { id, at, kind, ms, width, height, wave, data } => {
                let body = if kind == MessageKind::Voice { "Voice message" } else { "Photo" };
                if self.store.message(&id).ok()?.is_none() {
                    changes.push(Change::AddMessage(Message { kind, ..Message::theirs(id.clone(), at, body) }));
                    changes.push(Change::PutAttachment(Attachment { uid: id, kind, ms, width, height, wave, data }));
                    arrived = true;
                }
            }
            Payload::Place { at, lat, lon, accuracy, battery, until, .. } => {
                changes.push(Change::SetPlace(Some(Place { at, lat, lon, accuracy, battery, until, sos: false })));
            }
            Payload::PlaceStop { at, .. } => {
                if self.store.place(Millis::MIN).ok()?.is_some_and(|p| p.at < at) {
                    changes.push(Change::SetPlace(None));
                }
            }
            Payload::Sos { id, at, place } => {
                changes.push(Change::AddMessage(Message { kind: MessageKind::Sos, ..Message::theirs(id, at, SOS_TEXT) }));
                if let Some((lat, lon, accuracy)) = place {
                    changes.push(Change::SetPlace(Some(Place { at, lat, lon, accuracy, battery: -1, until: at.saturating_add(SOS_PLACE_FOR), sos: true })));
                }
                sos = true;
            }
            Payload::Pet { id, at, care, species, name } => {
                // Care this version doesn't know is skipped, but still acknowledged.
                if let Some(care) = Care::of(&care) {
                    let species = species.as_deref().and_then(Species::of);
                    changes.push(Change::AddPet(PetEvent { id, at, by_me: false, care, species, name }));
                }
            }
            Payload::Shared { id, at, kind, data } => {
                nudge = kind == kinds::TOUCH && now.abs_diff(at) < TOUCH_FRESH;
                changes.push(Change::AddShared(SharedItem { id, at, by_me: false, kind, data }));
            }
            Payload::Call { id, at, key } => {
                if now.abs_diff(at) < CALL_FRESH {
                    events.push(ChatEvent::CallOffer { id, key, at });
                }
            }
            Payload::CallEnd { id, reason, .. } => events.push(ChatEvent::CallEnded { id, reason }),
            // Never stored: into memory once the envelope counts as received.
            p @ (Payload::Vanish { .. } | Payload::VanishRead { .. }) => vanishing = Some(p),
            Payload::Unknown { .. } => {}
        }
        changes.push(Change::EnvelopeSeen(id.into(), now));
        self.store.commit(changes).ok()?;
        match &vanishing {
            Some(p @ Payload::Vanish { .. }) => {
                self.room.received(p);
                arrived = true;
            }
            Some(Payload::VanishRead { of, .. }) => self.room.read_by_them(of),
            _ => {}
        }
        if sos {
            self.parts.device.alert(Alert::Sos);
            events.push(ChatEvent::SosArrived);
        } else if arrived && !st.active {
            self.parts.device.alert(Alert::Message);
        }
        if nudge {
            self.parts.device.buzz(&BUZZ);
            events.push(ChatEvent::Touch);
        }
        Some(events)
    }

    // ------------------------------------------------ pairing

    /// This device's signed invite. `None` while the address is not known.
    fn my_invite(&self, st: &mut State) -> Option<Vec<u8>> {
        if st.my_invite.is_none() && self.missing.get().is_none() {
            let address = self.parts.transport.address()?;
            let (keys, changes) = self.parts.ratchet.keys(&*self.store).ok()?;
            self.store.commit(changes).ok()?;
            let sign_key = crate::crypto::public_key(&self.seed);
            st.my_invite = Invite { address, device: self.me.clone(), sign_key, keys }.sign(&self.seed).ok();
        }
        st.my_invite.clone()
    }

    fn my_name(&self) -> Option<String> {
        request::clean_name(&self.store.meta(meta::MY_NAME).ok()??)
    }

    /// Puts this device's proof for `to` beside the invite in a message.
    fn prove(&self, mut message: PairMessage, to: &Uid) -> PairMessage {
        if let PairMessage::Ask { invite, proof, .. } | PairMessage::Waiting { invite, proof, .. } | PairMessage::Answer { invite: Some(invite), proof, .. } = &mut message {
            *proof = activation::proof(&self.parts, &*self.store, invite, to).ok().flatten();
        }
        message
    }

    /// Feeds the steps of pairing and does what they say. Gives the reply to a request being handled.
    fn pair_event(&self, st: &mut State, event: Event) -> Option<PairMessage> {
        // The steps work with this device's invite and the contact as they are now.
        st.flow.contact_is(self.store.contact().ok().flatten().map(|c| c.device));
        if let Some(mine) = self.my_invite(st) {
            st.flow.mine(mine, self.my_name());
        }
        let from = match &event {
            Event::Heard { from, .. } => Some(from.clone()),
            _ => None,
        };
        let mut reply = None;
        for action in st.flow.on(event, self.up()) {
            match action {
                Do::Send(message) => {
                    let to = match &message {
                        PairMessage::Ask { to, .. } => st.code.as_ref().map(|c| (to.clone(), c.address.clone())),
                        _ => st.flow.other().map(|o| (o.device.clone(), o.address.clone())),
                    };
                    if let Some((to, address)) = to {
                        st.pair_sends.push(PairSend { address, message: self.prove(message, &to), attempt: st.attempt });
                    }
                }
                Do::Reply(message) => reply = from.as_ref().map(|to| self.prove(message, to)),
                Do::Pin { device, name } => {
                    if let Err(e) = self.pin(st, &device, name) {
                        st.pair_error = Some(e.to_string());
                    }
                }
                Do::Undo { device } => {
                    if self.store.contact().ok().flatten().is_some_and(|c| c.device == device) {
                        if let Err(e) = self.forget(st) {
                            st.pair_error = Some(e.to_string());
                        }
                    }
                }
            }
        }
        reply
    }

    /// Makes them the contact, not verified yet, in one commit with the session.
    fn pin(&self, st: &mut State, device: &str, name: Option<String>) -> Result<()> {
        let signed = st.flow.other().filter(|o| o.device == device).map(|o| o.invite.clone()).ok_or(Fault::Damaged)?;
        let invite = Invite::parse(&signed, &*self.parts.ratchet)?;
        let identity = self.parts.ratchet.identity_in(&invite.keys)?;
        let name = name.filter(|_| self.store.meta(meta::CONTACT_NAME).is_ok_and(|n| n.is_none()));
        let mut changes: Vec<Change> = name.map(|n| Change::SetMeta(meta::CONTACT_NAME.into(), Some(n))).into_iter().collect();
        if !self.store.contact()?.is_some_and(|c| c.device == device && c.identity == identity) {
            changes.extend(self.parts.ratchet.start(&*self.store, device, &invite.keys)?);
            let contact = Contact { device: invite.device, address: invite.address, sign_key: invite.sign_key, identity, verified: false, key_changed: false, paired_at: self.now() };
            changes.push(Change::SetContact(Some(contact)));
            st.ping_wanted = true;
        }
        self.store.commit(changes).map(drop)
    }

    /// Forgets the contact, the keys and all that waits. Messages stay.
    fn forget(&self, st: &mut State) -> Result<()> {
        let mut changes = vec![
            Change::SetContact(None),
            Change::ClearOutbox,
            Change::SetMeta(meta::CONTACT_NAME.into(), None),
            Change::SetMeta(meta::CAN_VANISH.into(), None),
        ];
        if let Some(c) = self.store.contact()? {
            changes.push(Change::ClearRatchet(format!("session.{}", c.device)));
        }
        self.store.commit(changes)?;
        self.room.clear();
        st.live = LiveSignals::default();
        st.live.set_active(st.active);
        st.sos.clear();
        st.last_ping = None;
        st.ping_wanted = false;
        Ok(())
    }

    /// Ready for a new pairing.
    fn restart_flow(&self, st: &mut State) {
        st.flow = Flow::new(self.me.clone(), false);
        st.code = None;
        if st.pair_page {
            self.pair_event(st, Event::PageOpened);
        }
    }

    fn pair_fail(&self, st: &mut State, why: &str) {
        st.attempt += 1;
        self.pair_event(st, Event::Cancelled);
        st.pair_error = Some(why.into());
    }

    /// A request on the pairing path: someone asks, or answers.
    fn pair_request(&self, st: &mut State, sender: &str, body: &[u8]) -> Option<Vec<u8>> {
        let message = request::decode(body)?;
        let contact = self.store.contact().ok()?;
        if contact.as_ref().is_some_and(|c| c.device != sender) {
            return None;
        }
        match &message {
            PairMessage::Answer { .. } => {
                contact.as_ref()?;
                st.last_heard = Some(self.now());
                self.pair_event(st, Event::Heard { from: sender.into(), message });
                return Some(PONG.to_vec());
            }
            PairMessage::Waiting { .. } => return None,
            PairMessage::Ask { to, invite, proof, .. } => {
                if *to != self.me || sender == self.me || Invite::parse(invite, &*self.parts.ratchet).ok()?.device != sender {
                    return None;
                }
                // A stranger must be activated, and so must this device.
                if contact.is_none() && st.pair_page && (activation::need(&*self.store) != activation::Need::Fine || !activation::check(proof.as_deref(), invite, &self.me)) {
                    st.pair_error = Some(format!("A device asked to pair and was turned away. {NOT_ACTIVATED}"));
                    return None;
                }
            }
        }
        st.pair_error = None;
        self.pair_event(st, Event::Heard { from: sender.into(), message }).map(|m| request::encode(&m))
    }

    /// Sends one pairing message and takes in what comes back. Slow.
    fn pair_send(&self, send: PairSend) {
        let answer = self.parts.transport.send(&send.address, Path::Pair, &request::encode(&send.message), ENVELOPE_WAIT);
        {
            let mut st = lock(&self.state);
            if st.closed || st.attempt != send.attempt {
                return;
            }
            match answer {
                Err(fault) => {
                    self.pair_event(&mut st, Event::NotSent { refused: fault == SendFault::Refused });
                }
                // Only the request has an answer worth reading.
                Ok(reply) if matches!(send.message, PairMessage::Ask { .. }) => self.pair_reply(&mut st, &reply),
                Ok(_) => {}
            }
            self.bell.notify_all();
        }
        self.changed();
    }

    /// What their device answered to our request.
    fn pair_reply(&self, st: &mut State, reply: &[u8]) {
        let Some(code) = st.code.clone() else { return };
        let Some(message) = request::decode(reply) else { return self.pair_fail(st, BAD_ANSWER) };
        match &message {
            PairMessage::Waiting { invite, proof, .. } | PairMessage::Answer { accepted: true, invite: Some(invite), proof, .. } => {
                if !code.matches(invite) {
                    return self.pair_fail(st, BAD_KEYS);
                }
                if !Invite::parse(invite, &*self.parts.ratchet).is_ok_and(|i| i.device == code.device && i.address == code.address) {
                    return self.pair_fail(st, BAD_ANSWER);
                }
                if self.store.contact().is_ok_and(|c| c.is_none()) && !activation::check(proof.as_deref(), invite, &self.me) {
                    return self.pair_fail(st, NOT_ACTIVATED);
                }
            }
            PairMessage::Answer { .. } => {}
            PairMessage::Ask { .. } => return self.pair_fail(st, BAD_ANSWER),
        }
        self.pair_event(st, Event::Heard { from: code.device, message });
    }
}

impl Chat for Messenger {
    fn store(&self) -> Arc<dyn Store> {
        self.0.store.clone()
    }

    fn status(&self) -> ChatStatus {
        let core = &self.0;
        let contact = core.store.contact().ok().flatten();
        let meta = |key| core.store.meta(key).ok().flatten();
        let name = meta(meta::CONTACT_NAME).or_else(|| meta(meta::IMPORTED_NAME)).unwrap_or_else(|| "Your contact".into());
        let mut waiting = core.store.outbox().unwrap_or_default();
        waiting.extend(core.room.line());
        let blocked = match (core.missing.get(), &contact) {
            (Some(why), _) => Some(why.clone()),
            (None, None) => Some(Fault::NotPaired),
            (None, Some(c)) => c.trusted().err(),
        };
        let (link, up, share) = (core.link(), core.up(), core.share_live());
        let st = lock(&core.state);
        ChatStatus {
            name,
            link,
            online: share && contact.is_some() && st.live.online(up),
            typing: share && contact.is_some() && st.live.typing(up),
            pending: waiting.len(),
            pending_since: waiting.iter().map(|o| o.created_at).min(),
            last_heard: st.last_heard,
            can_vanish: meta(meta::CAN_VANISH).as_deref() == Some("1"),
            contact,
            blocked,
        }
    }

    fn listen(&self, f: Box<dyn Fn(ChatEvent) + Send + Sync>) {
        *lock(&self.0.hearer) = Some(Arc::from(f));
    }

    fn send(&self, text: &str, reply_to: Option<Uid>) -> Result<Uid> {
        let text = text.trim();
        if text.is_empty() {
            return Err(Fault::Other("There is nothing to send.".into()));
        }
        let (core, uid) = (&self.0, new_uid());
        let at = core.now();
        let message = Message { reply_to: reply_to.clone(), ..Message::mine(uid.clone(), at, text) };
        let payload = Payload::Text { id: uid.clone(), at, body: text.into(), reply_to };
        core.enqueue(OutKind::Message, Some(uid.clone()), &payload, vec![Change::AddMessage(message)])?;
        Ok(uid)
    }

    fn send_media(&self, a: Attachment) -> Result<Uid> {
        if !matches!(a.kind, MessageKind::Voice | MessageKind::Photo) || a.data.is_empty() {
            return Err(Fault::Other("There is nothing to send.".into()));
        }
        if a.data.len() > wire::MAX_MEDIA {
            return Err(Fault::TooLarge);
        }
        let (core, uid) = (&self.0, new_uid());
        let at = core.now();
        let body = if a.kind == MessageKind::Voice { "Voice message" } else { "Photo" };
        let message = Message { kind: a.kind, ..Message::mine(uid.clone(), at, body) };
        let a = Attachment { uid: uid.clone(), ..a };
        let payload = Payload::Media { id: uid.clone(), at, kind: a.kind, ms: a.ms, width: a.width, height: a.height, wave: a.wave.clone(), data: a.data.clone() };
        core.enqueue(OutKind::Message, Some(uid.clone()), &payload, vec![Change::AddMessage(message), Change::PutAttachment(a)])?;
        Ok(uid)
    }

    fn share(&self, kind: &str, data: Value) -> Result<SharedItem> {
        if !data.is_object() {
            return Err(Fault::Damaged);
        }
        let text = data.to_string();
        if text.chars().count() > MAX_SHARED {
            return Err(Fault::TooLarge);
        }
        let core = &self.0;
        let item = SharedItem { id: new_uid(), at: core.now(), by_me: true, kind: kind.into(), data: text };
        let payload = Payload::Shared { id: item.id.clone(), at: item.at, kind: item.kind.clone(), data: item.data.clone() };
        core.enqueue(OutKind::Shared, None, &payload, vec![Change::AddShared(item.clone())])?;
        Ok(item)
    }

    fn care(&self, care: Care, species: Option<Species>, name: Option<&str>) -> Result<PetEvent> {
        let core = &self.0;
        let event = PetEvent { id: new_uid(), at: core.now(), by_me: true, care, species, name: name.map(Into::into) };
        let payload = Payload::Pet { id: event.id.clone(), at: event.at, care: care.id().into(), species: species.map(|s| s.id().into()), name: event.name.clone() };
        core.enqueue(OutKind::Pet, None, &payload, vec![Change::AddPet(event.clone())])?;
        Ok(event)
    }

    fn sos(&self, at: Option<Fix>) -> Result<Uid> {
        let (core, uid) = (&self.0, new_uid());
        let now = core.now();
        let message = Message { kind: MessageKind::Sos, ..Message::mine(uid.clone(), now, SOS_TEXT) };
        let payload = Payload::Sos { id: uid.clone(), at: now, place: at.map(|f| (f.lat, f.lon, f.accuracy)) };
        core.enqueue(OutKind::Sos, Some(uid.clone()), &payload, vec![Change::AddMessage(message)])?;
        lock(&core.state).sos.push((uid.clone(), core.up() + SMS_AFTER, at));
        Ok(uid)
    }

    fn share_place(&self, at: Fix, battery: i32, until: Millis) -> Result<()> {
        let core = &self.0;
        let payload = Payload::Place { id: new_uid(), at: core.now(), lat: at.lat, lon: at.lon, accuracy: at.accuracy, battery: battery.clamp(-1, 100), until };
        core.enqueue(OutKind::Place, None, &payload, vec![])
    }

    fn stop_place(&self) -> Result<()> {
        let core = &self.0;
        core.enqueue(OutKind::Place, None, &Payload::PlaceStop { id: new_uid(), at: core.now() }, vec![])
    }

    fn set_active(&self, on: bool) {
        let core = &self.0;
        let up = core.up();
        let mut st = lock(&core.state);
        st.active = on;
        st.live.set_active(on);
        if on {
            core.parts.device.clear(Alert::Message);
            // Open the line now, so that the first message is quick.
            if st.last_ping.is_none_or(|at| up - at >= PING_EVERY) {
                st.ping_wanted = true;
            }
        } else {
            st.live.set_typing(false, up);
        }
        core.bell.notify_all();
    }

    fn set_typing(&self, on: bool) {
        let core = &self.0;
        lock(&core.state).live.set_typing(on, core.up());
        core.bell.notify_all();
    }

    fn seen(&self, uid: &str) {
        let core = &self.0;
        let mut st = lock(&core.state);
        if st.active {
            st.live.set_seen(uid);
            core.bell.notify_all();
        }
    }

    fn wake(&self) {
        let core = &self.0;
        let mut st = lock(&core.state);
        st.ping_wanted = true;
        core.flush_in(&mut st, 0);
    }

    fn vanishing(&self) -> Vec<VanishMessage> {
        self.0.room.messages()
    }

    fn send_vanish(&self, body: &str, photo: Option<(Vec<u8>, u32, u32)>, seconds: u32) -> Result<()> {
        let body = body.trim();
        if body.is_empty() && photo.is_none() {
            return Err(Fault::Other("There is nothing to send.".into()));
        }
        if photo.as_ref().is_some_and(|p| p.0.len() > wire::MAX_MEDIA) {
            return Err(Fault::TooLarge);
        }
        let core = &self.0;
        let (photo, width, height) = photo.map_or((None, 0, 0), |(data, w, h)| (Some(data), w, h));
        let (id, at) = (new_uid(), core.now());
        let payload = Payload::Vanish { id: id.clone(), at, seconds: seconds.clamp(1, 86_400), body: body.into(), photo, width, height };
        {
            let mut st = lock(&core.state);
            let contact = core.trusted()?;
            if core.store.meta(meta::CAN_VANISH)?.as_deref() != Some("1") {
                return Err(Fault::Other("Their version of Sol can't do vanishing messages yet.".into()));
            }
            // Only the ratchet's own step is saved: nothing of the message ever is.
            let (sealed, step) = core.seal(&contact, &payload)?;
            core.store.commit(step)?;
            core.room.sent(&payload, OutItem { id: new_uid(), kind: OutKind::Message, message: Some(id), sealed, created_at: at });
            core.flush_in(&mut st, 0);
        }
        core.changed();
        Ok(())
    }

    fn vanish_read(&self, id: &str) {
        let core = &self.0;
        {
            let mut st = lock(&core.state);
            if !core.room.read(id) {
                return;
            }
            let at = core.now();
            let report = Payload::VanishRead { id: new_uid(), at, of: vec![id.into()] };
            // When this cannot be told, their copy still goes by itself after a day.
            if let Ok((sealed, step)) = core.trusted().and_then(|c| core.seal(&c, &report)) {
                if core.store.commit(step).is_ok() {
                    core.room.queue(OutItem { id: new_uid(), kind: OutKind::Message, message: None, sealed, created_at: at });
                    core.flush_in(&mut st, 0);
                }
            }
        }
        core.changed();
    }

    fn offer_call(&self, id: &str, key: &[u8; 32]) -> Result<()> {
        let core = &self.0;
        core.enqueue(OutKind::Call, None, &Payload::Call { id: id.into(), at: core.now(), key: *key }, vec![])
    }

    fn end_call(&self, id: &str, reason: &str) -> Result<()> {
        let core = &self.0;
        core.enqueue(OutKind::Call, None, &Payload::CallEnd { id: id.into(), at: core.now(), reason: reason.into() }, vec![])
    }

    fn open_call(&self, id: &str) -> Result<Box<dyn Line>> {
        let core = &self.0;
        let contact = core.trusted()?;
        let body = json!({ "call": id }).to_string();
        core.parts.transport.open_line(&contact.address, body.as_bytes(), CALL_WAIT).map_err(|_| Fault::Other("Their device couldn't be reached.".into()))
    }

    fn on_call_line(&self, f: Box<dyn Fn(&str, Box<dyn Line>) -> bool + Send + Sync>) {
        *lock(&self.0.call_line) = Some(Arc::from(f));
    }

    fn my_code(&self) -> Option<String> {
        let invite = self.0.my_invite(&mut lock(&self.0.state))?;
        Some(PairCode::of(&invite).ok()?.encode())
    }

    fn pair_open(&self, on: bool) {
        let core = &self.0;
        {
            let mut st = lock(&core.state);
            st.pair_page = on;
            st.pair_error = None;
            if !on {
                st.attempt += 1;
            }
            core.pair_event(&mut st, if on { Event::PageOpened } else { Event::PageClosed });
            core.bell.notify_all();
        }
        core.changed();
    }

    fn pair_with(&self, code: &str) -> Result<()> {
        let core = &self.0;
        if let Some(why) = core.missing.get() {
            return Err(why.clone());
        }
        let code = PairCode::decode(code).ok_or_else(|| Fault::Other("That isn't a pairing code.".into()))?;
        if code.device == core.me {
            return Err(Fault::Other("That's your own code. Scan the other person's.".into()));
        }
        match core.store.contact()? {
            Some(c) if c.device != code.device => return Err(Fault::Other("This app is already paired with someone.".into())),
            None if activation::need(&*core.store) != activation::Need::Fine => {
                return Err(Fault::Other("This copy isn't activated yet. Lock the app, open it again and let it finish.".into()));
            }
            _ => {}
        }
        {
            let mut st = lock(&core.state);
            st.attempt += 1;
            st.pair_error = None;
            st.code = Some(code.clone());
            core.pair_event(&mut st, Event::Scanned(code));
            core.bell.notify_all();
        }
        core.changed();
        Ok(())
    }

    fn pair_state(&self) -> PairState {
        let contact = self.0.store.contact().ok().flatten();
        let st = lock(&self.0.state);
        if let Some(why) = &st.pair_error {
            return PairState::Failed(why.clone());
        }
        match (st.flow.state(), contact) {
            (state @ (PairState::Asking { .. } | PairState::Asked { .. } | PairState::Failed(_)), _) => state,
            (_, Some(c)) if c.trusted().is_ok() => PairState::Done,
            (_, Some(_)) => PairState::Compare,
            (_, None) => PairState::Idle,
        }
    }

    fn pair_cancel(&self) {
        let core = &self.0;
        {
            let mut st = lock(&core.state);
            st.attempt += 1;
            st.pair_error = None;
            core.pair_event(&mut st, Event::Cancelled);
        }
        core.changed();
    }

    fn pair_answer(&self, yes: bool, name: Option<&str>) {
        let core = &self.0;
        {
            let mut st = lock(&core.state);
            if !matches!(st.flow.state(), PairState::Asked { .. }) {
                return;
            }
            let typed = name.and_then(request::clean_name);
            core.pair_event(&mut st, Event::Answered { yes, name: typed.clone() });
            // What was typed here counts over a name given before.
            if let Some(name) = typed.filter(|_| yes && core.store.contact().is_ok_and(|c| c.is_some())) {
                if let Err(e) = core.store.commit(vec![Change::SetMeta(meta::CONTACT_NAME.into(), Some(name))]) {
                    st.pair_error = Some(e.to_string());
                }
            }
            core.bell.notify_all();
        }
        core.changed();
    }

    fn safety_number(&self) -> Result<String> {
        let contact = self.0.store.contact()?.ok_or(Fault::NotPaired)?;
        self.0.parts.ratchet.safety_number(&*self.0.store, &contact)
    }

    fn confirm_safety(&self) -> Result<()> {
        let core = &self.0;
        {
            let mut st = lock(&core.state);
            let contact = core.store.contact()?.ok_or(Fault::NotPaired)?;
            core.store.commit(vec![Change::SetContact(Some(Contact { verified: true, key_changed: false, ..contact }))])?;
            core.flush_in(&mut st, 0);
        }
        core.changed();
        Ok(())
    }

    fn unpair(&self) -> Result<()> {
        let core = &self.0;
        {
            let mut st = lock(&core.state);
            st.attempt += 1;
            st.pair_error = None;
            core.forget(&mut st)?;
            core.restart_flow(&mut st);
        }
        core.changed();
        Ok(())
    }

    fn close(&self) {
        let core = &self.0;
        {
            let mut st = lock(&core.state);
            st.closed = true;
            st.sos.clear();
            st.pair_sends.clear();
        }
        core.bell.notify_all();
        core.parts.transport.close();
        core.room.clear();
        *lock(&core.hearer) = None;
        *lock(&core.call_line) = None;
    }
}

#[cfg(test)]
mod tests {
    use std::io::Read;
    use std::sync::atomic::Ordering::SeqCst;

    use super::*;
    use crate::api::fakes::{self, FakeDevice, LoopTransport, ManualClock, MemoryStore};

    struct End {
        chat: Messenger,
        store: Arc<MemoryStore>,
        device: Arc<FakeDevice>,
        events: Arc<Mutex<Vec<ChatEvent>>>,
    }

    struct Two {
        a: End,
        b: End,
        clock: Arc<ManualClock>,
        cut: Arc<std::sync::atomic::AtomicBool>,
    }

    fn open(clock: &Arc<ManualClock>, transport: Arc<dyn Transport>, store: Arc<MemoryStore>) -> End {
        let folder = crate::files::test_folder(&format!("messenger-{}", new_uid()));
        let device = Arc::new(FakeDevice::default());
        let parts = Parts { clock: clock.clone(), device: device.clone(), transport, ..fakes::parts(folder.clone()) };
        let chat = Messenger::open(&parts, Arc::new(Prefs::open(folder.join("p.json"))), store.clone(), false).unwrap();
        let events = Arc::new(Mutex::new(vec![]));
        let heard = events.clone();
        chat.listen(Box::new(move |e| lock(&heard).push(e)));
        End { chat, store, device, events }
    }

    /// The contact record of the device whose store is `theirs`, as pairing would leave it.
    fn pin(mine: &MemoryStore, theirs: &MemoryStore, address: String, verified: bool) {
        let r = fakes::OpenRatchet;
        let (device, _) = identity(theirs).unwrap();
        let (keys, changes) = r.keys(theirs).unwrap();
        theirs.commit(changes).unwrap();
        let mut changes = r.start(mine, &device, &keys).unwrap();
        changes.push(Change::SetContact(Some(Contact { device, address, sign_key: [0; 32], identity: keys, verified, key_changed: false, paired_at: 0 })));
        mine.commit(changes).unwrap();
    }

    fn two_with(paired: bool, verified: bool) -> Two {
        let clock = Arc::new(ManualClock::new(1_767_225_600_000));
        let (ta, tb) = LoopTransport::pair();
        let cut = ta.cut.clone();
        let (sa, sb) = (Arc::new(MemoryStore::default()), Arc::new(MemoryStore::default()));
        identity(&*sa).unwrap();
        identity(&*sb).unwrap();
        if paired {
            let (ka, c) = fakes::OpenRatchet.keys(&*sa).unwrap();
            assert!(!ka.is_empty());
            sa.commit(c).unwrap();
            pin(&sa, &sb, tb.address().unwrap(), verified);
            pin(&sb, &sa, ta.address().unwrap(), verified);
        }
        let a = open(&clock, ta, sa);
        let b = open(&clock, tb, sb);
        Two { a, b, clock, cut }
    }

    fn two() -> Two {
        let t = two_with(true, true);
        t.settle();
        t
    }

    impl Two {
        /// Runs both until nothing more is due.
        fn settle(&self) {
            for _ in 0..100 {
                let mut did = false;
                for end in [&self.a, &self.b] {
                    did |= end.chat.0.step();
                    did |= end.chat.0.deliver_due();
                }
                if !did {
                    return;
                }
            }
            panic!("it never gets quiet");
        }
        fn pass(&self, ms: i64) {
            self.clock.pass(ms);
            self.settle();
        }
    }

    impl End {
        fn events(&self) -> Vec<ChatEvent> {
            std::mem::take(&mut *lock(&self.events))
        }
        fn texts(&self) -> Vec<(String, Option<Status>)> {
            self.store.latest(50).unwrap().into_iter().map(|m| (m.body, m.status)).collect()
        }
        /// Hands a payload to this end as if the contact had sent it.
        fn hear(&self, from: &End, payload: &Payload) -> Option<Vec<u8>> {
            let (sealed, changes) = from.chat.0.seal(&from.store.contact().unwrap().unwrap(), payload).unwrap();
            from.store.commit(changes).unwrap();
            let body = json!({ "envelopeId": new_uid(), "ciphertext": STANDARD.encode(sealed) }).to_string();
            self.chat.0.receive(&from.chat.0.me, Path::Envelope, body.as_bytes())
        }
    }

    #[test]
    fn a_text_arrives_once_and_its_answer_is_the_receipt() {
        let t = two();
        let first = t.a.chat.send("  hello  ", None).unwrap();
        assert_eq!(t.a.chat.status().pending, 1);
        assert_eq!(t.a.texts(), [("hello".into(), Some(Status::Queued))]);
        t.settle();
        assert_eq!(t.a.texts(), [("hello".into(), Some(Status::Delivered))]);
        assert_eq!(t.b.texts(), [("hello".into(), Some(Status::Received))]);
        assert_eq!(t.a.chat.status().pending, 0);
        assert!(t.a.chat.status().last_heard.is_some());
        assert_eq!(*lock(&t.b.device.shown), [Alert::Message]);
        t.b.chat.set_active(true);
        assert!(lock(&t.b.device.shown).is_empty());
        t.b.chat.send("hi", Some(first.clone())).unwrap();
        t.a.chat.send("how are you", None).unwrap();
        t.settle();
        assert_eq!(t.a.texts().len(), 3);
        assert_eq!(t.b.store.latest(10).unwrap()[1].reply_to, Some(first));
        assert!(lock(&t.b.device.shown).is_empty(), "no alert while the chat is on screen");
    }

    #[test]
    fn blank_and_too_long_are_refused_and_nothing_is_kept() {
        let t = two();
        assert!(t.a.chat.send("  \n ", None).is_err());
        assert_eq!(t.a.chat.send(&"x".repeat(wire::MAX_TEXT + 1), None), Err(Fault::TooLarge));
        let photo = Attachment { uid: String::new(), kind: MessageKind::Photo, ms: 0, width: 1, height: 1, wave: String::new(), data: vec![0; wire::MAX_MEDIA + 1] };
        assert_eq!(t.a.chat.send_media(photo.clone()), Err(Fault::TooLarge));
        assert!(t.a.chat.send_media(Attachment { data: vec![], ..photo }).is_err());
        assert_eq!((t.a.store.count(), t.a.store.outbox().unwrap().len()), (Ok(0), 0));
    }

    #[test]
    fn a_voice_message_brings_its_bytes() {
        let t = two();
        let voice = Attachment { uid: String::new(), kind: MessageKind::Voice, ms: 1200, width: 0, height: 0, wave: "0f".repeat(20), data: vec![7; wire::MAX_MEDIA] };
        let uid = t.a.chat.send_media(voice.clone()).unwrap();
        t.settle();
        assert_eq!(t.b.texts(), [("Voice message".into(), Some(Status::Received))]);
        assert_eq!(t.b.store.attachment(&uid).unwrap().unwrap(), Attachment { uid, ..voice });
    }

    #[test]
    fn what_cannot_be_delivered_waits_and_is_tried_again_later_and_later() {
        let t = two();
        t.cut.store(true, SeqCst);
        t.a.chat.send("one", None).unwrap();
        t.settle();
        for wait in [1, 2, 4, 8, 15, 30, 30] {
            let due = lock(&t.a.chat.0.state).flush_at.unwrap();
            assert_eq!(due - t.clock.uptime(), wait * 1000);
            t.pass(wait * 1000);
        }
        assert_eq!(t.a.texts(), [("one".into(), Some(Status::Queued))]);
        t.cut.store(false, SeqCst);
        t.pass(30_000);
        assert_eq!(t.a.texts(), [("one".into(), Some(Status::Delivered))]);
        assert_eq!(lock(&t.a.chat.0.state).failures, 0);
    }

    #[test]
    fn a_ping_from_them_sends_what_waits_at_once() {
        let t = two();
        t.cut.store(true, SeqCst);
        t.a.chat.send("one", None).unwrap();
        t.settle();
        t.cut.store(false, SeqCst);
        t.b.chat.wake();
        t.settle();
        assert_eq!(t.b.texts().len(), 1);
    }

    #[test]
    fn a_repeat_is_acknowledged_again_and_shown_once_and_strangers_are_refused() {
        let t = two();
        t.a.chat.send("once", None).unwrap();
        let item = t.a.store.outbox().unwrap().remove(0);
        let body = json!({ "envelopeId": item.id, "ciphertext": STANDARD.encode(&item.sealed) }).to_string();
        let (b, me) = (&t.b.chat.0, t.a.chat.0.me.clone());
        assert_eq!(b.receive(&new_uid(), Path::Envelope, body.as_bytes()), None);
        assert_eq!(b.key_of(&new_uid(), Path::Envelope, body.as_bytes()), None);
        assert_eq!(b.receive(&me, Path::Envelope, b"{}"), None);
        assert_eq!(b.receive(&me, Path::Envelope, br#"{"envelopeId":"nope","ciphertext":""}"#), None);
        let bad = json!({ "envelopeId": new_uid(), "ciphertext": "AAAA" }).to_string();
        assert_eq!(b.receive(&me, Path::Envelope, bad.as_bytes()), None, "not acknowledged: they keep it");
        assert_eq!(b.receive(&me, Path::Envelope, body.as_bytes()).as_deref(), Some(ACCEPTED));
        assert_eq!(b.receive(&me, Path::Envelope, body.as_bytes()).as_deref(), Some(ACCEPTED));
        assert_eq!(t.b.store.count(), Ok(1));
        t.settle();
    }

    /// The stand-in, but their key looks changed.
    struct Changed;

    impl Ratchet for Changed {
        fn is_real(&self) -> bool {
            false
        }
        fn keys(&self, s: &dyn Store) -> Result<(Vec<u8>, Vec<Change>)> {
            fakes::OpenRatchet.keys(s)
        }
        fn identity_in(&self, k: &[u8]) -> Result<Vec<u8>> {
            fakes::OpenRatchet.identity_in(k)
        }
        fn start(&self, s: &dyn Store, d: &str, k: &[u8]) -> Result<Vec<Change>> {
            fakes::OpenRatchet.start(s, d, k)
        }
        fn encrypt(&self, s: &dyn Store, d: &str, p: &[u8]) -> Result<(Vec<u8>, Vec<Change>)> {
            fakes::OpenRatchet.encrypt(s, d, p)
        }
        fn decrypt(&self, _: &dyn Store, _: &str, _: &[u8]) -> Result<(Vec<u8>, Vec<Change>)> {
            Err(Fault::NotVerified)
        }
        fn safety_number(&self, s: &dyn Store, c: &Contact) -> Result<String> {
            fakes::OpenRatchet.safety_number(s, c)
        }
    }

    #[test]
    fn a_changed_key_stops_both_ways() {
        let clock = Arc::new(ManualClock::new(1000));
        let (ta, _) = LoopTransport::pair();
        let (sa, sb) = (Arc::new(MemoryStore::default()), Arc::new(MemoryStore::default()));
        identity(&*sa).unwrap();
        identity(&*sb).unwrap();
        pin(&sa, &sb, "b".repeat(56) + ".onion", true);
        let folder = crate::files::test_folder("messenger-changed");
        let parts = Parts { clock, transport: ta, ratchet: Arc::new(Changed), ..fakes::parts(folder.clone()) };
        let chat = Messenger::open(&parts, Arc::new(Prefs::open(folder.join("p.json"))), sa.clone(), false).unwrap();
        let device = sa.contact().unwrap().unwrap().device;
        let body = json!({ "envelopeId": new_uid(), "ciphertext": "AAAA" }).to_string();
        assert_eq!(chat.0.receive(&device, Path::Envelope, body.as_bytes()), None);
        assert!(sa.contact().unwrap().unwrap().key_changed);
        assert_eq!(chat.send("hi", None), Err(Fault::NotVerified));
        assert_eq!(chat.0.receive(&device, Path::Envelope, body.as_bytes()), None);
        chat.confirm_safety().unwrap();
        assert_eq!(chat.status().blocked, None);
    }

    #[test]
    fn nothing_goes_before_the_safety_number_is_confirmed() {
        let t = two_with(true, false);
        t.settle();
        assert_eq!(t.a.chat.status().blocked, Some(Fault::NotVerified));
        assert_eq!(t.a.chat.send("hi", None), Err(Fault::NotVerified));
        assert_eq!(t.a.chat.share(kinds::MOOD, json!({ "mood": "ok" })).unwrap_err(), Fault::NotVerified);
        assert_eq!(t.a.chat.pair_state(), PairState::Compare);
        assert_eq!(t.a.chat.safety_number(), t.b.chat.safety_number());
        t.a.chat.confirm_safety().unwrap();
        assert_eq!(t.a.chat.pair_state(), PairState::Done);
        assert_eq!(t.a.chat.status().blocked, None);
        t.a.chat.send("hi", None).unwrap();
        t.settle();
        assert_eq!(t.b.texts().len(), 1, "they take it in; only their own sending waits for the number");
    }

    /// A transport that leaves the device, so that the stand-in ratchet must not use it.
    struct Outward(LoopTransport);

    impl Transport for Outward {
        fn state(&self) -> LinkState {
            LinkState::Ready
        }
        fn leaves_device(&self) -> bool {
            true
        }
        fn address(&self) -> Option<String> {
            Some("d".repeat(56) + ".onion")
        }
        fn start(&self, _: Me, _: Arc<dyn Inbox>) -> Result<()> {
            panic!("it must not be started")
        }
        fn send(&self, _: &str, _: Path, _: &[u8], _: Duration) -> std::result::Result<Vec<u8>, SendFault> {
            panic!("nothing may be sent")
        }
        fn open_line(&self, _: &str, _: &[u8], _: Duration) -> std::result::Result<Box<dyn Line>, SendFault> {
            panic!("nothing may be sent")
        }
        fn fetch(&self, a: &str, b: &str, c: Option<&[u8]>, d: usize) -> Result<(u16, Vec<u8>)> {
            self.0.fetch(a, b, c, d)
        }
        fn new_way(&self) {}
        fn close(&self) {}
    }

    #[test]
    fn a_stand_in_encryption_never_leaves_the_device() {
        let clock = Arc::new(ManualClock::new(1000));
        let (sa, sb) = (Arc::new(MemoryStore::default()), Arc::new(MemoryStore::default()));
        identity(&*sa).unwrap();
        pin(&sa, &sb, "b".repeat(56) + ".onion", true);
        let a = open(&clock, Arc::new(Outward(LoopTransport::default())), sa);
        a.chat.0.step();
        assert_eq!(a.chat.status().blocked, Some(NO_RATCHET));
        assert_eq!(a.chat.status().link, LinkState::Off);
        assert_eq!(a.chat.send("hi", None), Err(NO_RATCHET));
        assert_eq!(a.chat.sos(None), Err(NO_RATCHET));
        assert_eq!(a.chat.send_vanish("hi", None, 60), Err(NO_RATCHET));
        assert_eq!(a.chat.pair_with("x"), Err(NO_RATCHET));
        assert_eq!(a.chat.my_code(), None);
        a.chat.wake();
        a.chat.0.step();
        a.chat.0.deliver_due();
        assert_eq!(a.store.count(), Ok(0));
    }

    #[test]
    fn a_missing_network_is_said_plainly() {
        let clock = Arc::new(ManualClock::new(1000));
        let a = open(&clock, Arc::new(LoopTransport::default()), Arc::new(MemoryStore::default()));
        assert!(matches!(a.chat.status().blocked, Some(Fault::Missing(_))));
        assert!(matches!(a.chat.send("hi", None), Err(Fault::Missing(_))));
        assert_eq!(a.chat.status().name, "Your contact");
    }

    #[test]
    fn an_sos_that_does_not_arrive_goes_by_sms_after_15_seconds() {
        let t = two();
        t.a.store.commit(vec![Change::SetMeta(meta::SOS_NUMBER.into(), Some("+491701234567".into()))]).unwrap();
        t.cut.store(true, SeqCst);
        let at = Fix { at: t.clock.now(), lat: 52.5, lon: 13.4, accuracy: 8.0 };
        t.a.chat.sos(Some(at)).unwrap();
        t.a.events();
        t.pass(14_999);
        assert!(lock(&t.a.device.sms_sent).is_empty());
        t.pass(1);
        assert_eq!(*lock(&t.a.device.sms_sent), [("+491701234567".to_string(), map::sos_text(Some(at)))]);
        assert!(t.a.events().iter().any(|e| matches!(e, ChatEvent::SosNote(n) if n.contains("SMS"))));
        t.pass(60_000);
        assert_eq!(lock(&t.a.device.sms_sent).len(), 1, "once");
    }

    #[test]
    fn an_sos_that_arrives_sends_no_sms_and_shows_where() {
        let t = two();
        let at = Fix { at: t.clock.now(), lat: 52.5, lon: 13.4, accuracy: 8.0 };
        t.b.chat.set_active(true);
        t.a.chat.sos(Some(at)).unwrap();
        t.settle();
        t.pass(20_000);
        assert!(lock(&t.a.device.sms_sent).is_empty());
        assert!(t.b.events().contains(&ChatEvent::SosArrived));
        assert!(lock(&t.b.device.shown).contains(&Alert::Sos), "also while the chat is open");
        assert_eq!(t.b.store.latest(1).unwrap()[0].kind, MessageKind::Sos);
        let place = t.b.store.place(t.clock.now()).unwrap().unwrap();
        assert!(place.sos && place.battery == -1 && place.lat == 52.5);
        assert_eq!(t.b.store.place(t.clock.now() + SOS_PLACE_FOR).unwrap(), None);
    }

    #[test]
    fn without_a_number_or_sms_the_note_says_to_call() {
        for number in [None, Some("+491701234567")] {
            let t = two();
            t.a.device.no_sms.store(true, SeqCst);
            t.a.store.commit(vec![Change::SetMeta(meta::SOS_NUMBER.into(), number.map(Into::into)), Change::SetMeta(meta::EMERGENCY_NUMBER.into(), Some("999".into()))]).unwrap();
            t.cut.store(true, SeqCst);
            t.a.chat.sos(None).unwrap();
            t.pass(15_000);
            assert!(t.a.events().iter().any(|e| matches!(e, ChatEvent::SosNote(n) if n.contains("call 999"))), "{number:?}");
        }
    }

    #[test]
    fn a_nudge_is_felt_only_while_it_is_fresh() {
        let t = two();
        t.a.chat.share(kinds::TOUCH, json!({})).unwrap();
        t.settle();
        assert!(t.b.events().contains(&ChatEvent::Touch));
        assert!(lock(&t.b.device.shown).is_empty(), "no notification");
        t.cut.store(true, SeqCst);
        t.a.chat.share(kinds::TOUCH, json!({})).unwrap();
        t.settle();
        t.cut.store(false, SeqCst);
        t.pass(TOUCH_FRESH as i64);
        assert_eq!(t.b.store.shared(kinds::TOUCH).unwrap().len(), 2);
        assert!(!t.b.events().contains(&ChatEvent::Touch));
    }

    #[test]
    fn shared_things_and_pet_care_reach_the_other_side() {
        let t = two();
        let item = t.a.chat.share(kinds::MOOD, json!({ "mood": "ok" })).unwrap();
        let event = t.a.chat.care(Care::Adopt, Some(Species::Fox), Some("Kiwi")).unwrap();
        t.settle();
        assert_eq!(t.b.store.shared(kinds::MOOD).unwrap(), [SharedItem { by_me: false, ..item }]);
        assert_eq!(t.b.store.pet_events().unwrap(), [PetEvent { by_me: false, ..event }]);
        assert_eq!(t.a.chat.share(kinds::MOOD, json!("text")).unwrap_err(), Fault::Damaged);
        assert_eq!(t.a.chat.share(kinds::MOOD, json!({ "x": "y".repeat(5000) })).unwrap_err(), Fault::TooLarge);
        // Care from a newer version is taken in and skipped.
        let new = Payload::Pet { id: new_uid(), at: 1, care: "dance".into(), species: None, name: None };
        assert_eq!(t.b.hear(&t.a, &new).as_deref(), Some(ACCEPTED));
        assert_eq!(t.b.store.pet_events().unwrap().len(), 1);
    }

    #[test]
    fn only_the_newest_place_waits_and_stopping_forgets_it() {
        let t = two();
        let until = t.clock.now() + 900_000;
        let at = |lat| Fix { at: 0, lat, lon: 2.0, accuracy: 0.0 };
        t.cut.store(true, SeqCst);
        t.a.chat.share_place(at(1.0), 50, until).unwrap();
        t.clock.pass(1000);
        t.a.chat.share_place(at(3.0), 500, until).unwrap();
        assert_eq!(t.a.store.outbox().unwrap().len(), 1);
        t.cut.store(false, SeqCst);
        t.pass(60_000);
        let place = t.b.store.place(t.clock.now()).unwrap().unwrap();
        assert_eq!((place.lat, place.battery, place.sos), (3.0, 100, false));
        t.a.chat.stop_place().unwrap();
        t.settle();
        assert_eq!(t.b.store.place(t.clock.now()).unwrap(), None);
    }

    #[test]
    fn a_ring_is_passed_on_only_while_it_is_fresh() {
        let t = two();
        let (id, key) = (new_uid(), [9u8; 32]);
        t.a.chat.offer_call(&id, &key).unwrap();
        t.settle();
        assert!(t.b.events().contains(&ChatEvent::CallOffer { id: id.clone(), key, at: t.clock.now() }));
        let old = Payload::Call { id: id.clone(), at: t.clock.now() - 60_000, key };
        t.b.hear(&t.a, &old).unwrap();
        assert_eq!(t.b.events(), [ChatEvent::Changed]);
        t.a.chat.end_call(&id, "hangup").unwrap();
        t.settle();
        assert!(t.b.events().contains(&ChatEvent::CallEnded { id, reason: "hangup".into() }));
    }

    #[test]
    fn a_call_line_goes_to_whoever_waits_for_it() {
        let t = two();
        let id = new_uid();
        let mut unheard = t.b.chat.open_call(&id).unwrap_or_else(|e| panic!("{e}"));
        assert_eq!(unheard.read(&mut [0]).unwrap(), 0, "nobody waits for it: closed");
        let taken = Arc::new(Mutex::new(None));
        let slot = taken.clone();
        t.a.chat.on_call_line(Box::new(move |id, line| {
            *lock(&slot) = Some((id.to_string(), line));
            true
        }));
        let mut mine = t.b.chat.open_call(&id).unwrap_or_else(|e| panic!("{e}"));
        let (got, mut theirs) = lock(&taken).take().unwrap();
        assert_eq!(got, id);
        std::io::Write::write_all(&mut theirs, b"x").unwrap();
        let mut one = [0];
        mine.read_exact(&mut one).unwrap();
        assert_eq!(&one, b"x");
        assert!(!t.a.chat.0.wants_line(&new_uid(), json!({ "call": id }).to_string().as_bytes()));
    }

    #[test]
    fn vanishing_messages_are_only_ever_in_memory() {
        let t = two();
        assert!(t.a.chat.status().can_vanish, "their ping said so");
        t.a.chat.send_vanish("soon gone", None, 10).unwrap();
        assert_eq!((t.a.store.count(), t.a.store.outbox().unwrap().len(), t.a.chat.status().pending), (Ok(0), 0, 1));
        t.settle();
        assert_eq!((t.a.chat.status().pending, t.a.chat.vanishing()[0].state), (0, VanishState::Delivered));
        let got = t.b.chat.vanishing();
        assert_eq!((got[0].body.as_str(), got[0].from_me, t.b.store.count()), ("soon gone", false, Ok(0)));
        t.b.chat.vanish_read(&got[0].id);
        t.settle();
        assert_eq!(t.a.chat.vanishing()[0].state, VanishState::Read);
        t.pass(10_000);
        assert!(t.a.chat.vanishing().is_empty() && t.b.chat.vanishing().is_empty());
        assert!(t.b.store.latest(10).unwrap().is_empty());
    }

    #[test]
    fn vanishing_needs_a_version_that_can() {
        let t = two_with(true, true);
        assert!(matches!(t.a.chat.send_vanish("x", None, 60), Err(Fault::Other(_))));
    }

    #[test]
    fn online_typing_and_seen_count_only_when_shared() {
        let t = two();
        t.a.chat.set_active(true);
        t.b.chat.set_active(true);
        t.a.chat.send("read me", None).unwrap();
        t.settle();
        t.pass(1000);
        assert!(t.a.chat.status().online && t.b.chat.status().online);
        t.a.chat.set_typing(true);
        t.settle();
        assert!(t.b.chat.status().typing);
        t.clock.pass(live::TYPING_FOR);
        assert!(!t.b.chat.status().typing);
        let uid = t.b.store.latest(1).unwrap()[0].uid.clone().unwrap();
        t.b.chat.seen(&uid);
        t.settle();
        assert_eq!(t.a.texts(), [("read me".into(), Some(Status::Seen))]);
        t.a.chat.0.prefs.set(live::KEY, Some("0")).unwrap();
        assert!(!t.a.chat.status().online, "off: neither is shown");
    }

    #[test]
    fn a_ping_keeps_the_line_warm() {
        let t = two();
        let before = lock(&t.a.chat.0.state).last_ping;
        t.pass(PING_EVERY);
        assert!(lock(&t.a.chat.0.state).last_ping > before);
    }

    #[test]
    fn unpairing_forgets_the_contact_and_keeps_the_messages() {
        let t = two();
        t.a.chat.send("kept", None).unwrap();
        t.settle();
        t.cut.store(true, SeqCst);
        t.a.chat.send("never goes", None).unwrap();
        t.a.chat.send_vanish("nor this", None, 60).unwrap();
        let device = t.a.store.contact().unwrap().unwrap().device;
        t.a.chat.unpair().unwrap();
        assert_eq!(t.a.store.contact(), Ok(None));
        assert_eq!((t.a.store.count(), t.a.store.outbox().unwrap().len(), t.a.chat.vanishing().len()), (Ok(2), 0, 0));
        assert_eq!(t.a.store.ratchet(&format!("session.{device}")), Ok(None));
        assert_eq!(t.a.chat.status().blocked, Some(Fault::NotPaired));
        assert_eq!(t.a.chat.pair_state(), PairState::Idle);
        assert_eq!(t.a.chat.send("x", None), Err(Fault::NotPaired));
    }

    #[test]
    fn closing_stops_everything() {
        let t = two();
        t.b.chat.close();
        t.a.chat.send("too late", None).unwrap();
        t.settle();
        assert_eq!(t.b.store.count(), Ok(0));
        assert_eq!(t.a.texts()[0].1, Some(Status::Queued));
        t.a.chat.close();
        assert!(!t.a.chat.0.step() && !t.a.chat.0.deliver_due());
    }

    // ------------------------------------------------ pairing

    fn strangers() -> Two {
        let t = two_with(false, false);
        t.settle();
        t.a.store.commit(vec![Change::SetMeta(meta::MY_NAME.into(), Some("Ann".into()))]).unwrap();
        t.b.store.commit(vec![Change::SetMeta(meta::MY_NAME.into(), Some("Bo".into()))]).unwrap();
        t
    }

    /// `a` scans the code of `b`, which has its pair page open.
    fn scan(t: &Two) {
        t.a.chat.pair_open(true);
        t.b.chat.pair_open(true);
        let code = t.b.chat.my_code().unwrap();
        t.a.chat.pair_with(&format!(" {code}\n")).unwrap();
        t.settle();
    }

    #[test]
    fn two_devices_pair_compare_and_talk() {
        let t = strangers();
        scan(&t);
        assert!(matches!(t.a.chat.pair_state(), PairState::Asking { .. }));
        assert_eq!(t.b.chat.pair_state(), PairState::Asked { name: Some("Ann".into()) });
        assert_eq!(t.b.store.contact(), Ok(None), "nothing is kept before the yes");
        t.b.chat.pair_answer(true, Some("Annie"));
        t.settle();
        assert_eq!((t.a.chat.pair_state(), t.b.chat.pair_state()), (PairState::Compare, PairState::Compare));
        assert_eq!((t.a.chat.status().name, t.b.chat.status().name), ("Bo".into(), "Annie".into()));
        assert_eq!(t.a.chat.safety_number(), t.b.chat.safety_number());
        t.a.chat.confirm_safety().unwrap();
        t.b.chat.confirm_safety().unwrap();
        t.a.chat.send("hello", None).unwrap();
        t.b.chat.send("hi", None).unwrap();
        t.settle();
        assert_eq!((t.a.texts().len(), t.b.texts().len()), (2, 2));
        assert_eq!((t.a.chat.pair_state(), t.b.chat.pair_state()), (PairState::Done, PairState::Done));
    }

    #[test]
    fn a_no_leaves_nothing_behind() {
        let t = strangers();
        scan(&t);
        t.b.chat.pair_answer(false, None);
        t.settle();
        assert_eq!((t.a.store.contact(), t.b.store.contact()), (Ok(None), Ok(None)));
        assert!(!matches!(t.a.chat.pair_state(), PairState::Asking { .. }));
    }

    #[test]
    fn cancelling_forgets_them() {
        let t = strangers();
        scan(&t);
        t.a.chat.pair_cancel();
        t.settle();
        assert_eq!((t.a.store.contact(), t.a.chat.pair_state()), (Ok(None), PairState::Idle));
    }

    #[test]
    fn a_request_is_only_taken_on_the_pair_page() {
        let t = strangers();
        t.b.chat.pair_open(true);
        let code = t.b.chat.my_code().unwrap();
        t.b.chat.pair_open(false);
        t.a.chat.pair_open(true);
        t.a.chat.pair_with(&code).unwrap();
        t.settle();
        assert_eq!(t.b.chat.pair_state(), PairState::Idle);
        assert!(matches!(t.a.chat.pair_state(), PairState::Failed(_)), "{:?}", t.a.chat.pair_state());
        assert_eq!(t.a.store.contact(), Ok(None));
    }

    #[test]
    fn wrong_codes_are_refused_at_once() {
        let t = strangers();
        t.a.chat.pair_open(true);
        let own = t.a.chat.my_code().unwrap();
        assert!(t.a.chat.pair_with(&own).unwrap_err().to_string().contains("your own code"));
        assert!(t.a.chat.pair_with("hello").unwrap_err().to_string().contains("isn't a pairing code"));
        let paired = two();
        assert!(paired.a.chat.pair_with(&own).unwrap_err().to_string().contains("already paired"));
    }
}
