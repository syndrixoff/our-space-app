//! The steps of pairing as a state machine. It does no work itself: it says what to do next.
//!
//! The caller: gives its own invite with [`Flow::mine`] (and the contact it has, with
//! [`Flow::contact_is`]) before any event, adds its activation proof to the messages that come out,
//! and gives the reply to a `Do::Send` back as `Event::Heard` from the device it was sent to.
//! An incoming `Answer` gets no `Do::Reply`: the caller may answer it with an empty yes when it
//! comes from the device asked or from the contact.

use crate::api::{PairState, Uid};
use crate::pairing::code::PairCode;
use crate::pairing::invite;
use crate::pairing::request::{clean_name, PairMessage};

/// How long the asking goes on while their device cannot be reached, and the waits between tries.
const GIVE_UP: i64 = 180_000;
const FIRST_WAIT: i64 = 3_000;
const LONGEST_WAIT: i64 = 15_000;

/// What happened.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Event {
    PageOpened,
    /// Drops a waiting request and stops asking.
    PageClosed,
    /// The person scanned or pasted a code.
    Scanned(PairCode),
    /// A message came from this device; its signature and invite were checked.
    Heard { from: Uid, message: PairMessage },
    /// A normal message or ping came from the device we asked: that counts as its yes.
    SignOfLife { from: Uid },
    /// Our last `Do::Send` did not get through; `refused`: their device said no.
    NotSent { refused: bool },
    /// The person answered the question on screen.
    Answered { yes: bool, name: Option<String> },
    Cancelled,
    /// Time went by.
    Tick,
}

/// What to do now, in this order.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Do {
    /// Send this to the device of the code or of the request.
    Send(PairMessage),
    /// Answer the network request that is being handled with this; without one, refuse it.
    Reply(PairMessage),
    /// Pin them as the contact, not verified yet, in one commit with the session.
    Pin { device: Uid, name: Option<String> },
    /// Forget them again.
    Undo { device: Uid },
}

/// The other device of the exchange. Its keys are in `invite`, its address too.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Other {
    pub device: Uid,
    pub address: String,
    /// Their signed invite.
    pub invite: Vec<u8>,
    /// The name they sent.
    pub name: Option<String>,
}

enum State {
    Idle,
    /// `ours`: this exchange pinned them, so giving up forgets them again.
    Asking { code: PairCode, since: i64, ours: bool, retry: Option<i64>, wait: i64 },
    Asked,
    Compare,
    Failed(String),
}

/// `now` is always `Clock::uptime`.
pub struct Flow {
    me: Uid,
    paired: bool,
    contact: Option<Uid>,
    open: bool,
    state: State,
    invite: Vec<u8>,
    name: Option<String>,
    other: Option<Other>,
}

impl Flow {
    /// `paired`: there is a contact already, so nobody else can pair.
    pub fn new(me: Uid, paired: bool) -> Self {
        Flow { me, paired, contact: None, open: false, state: State::Idle, invite: vec![], name: None, other: None }
    }
    /// This device's signed invite and the name to send.
    pub fn mine(&mut self, invite: Vec<u8>, name: Option<String>) {
        self.invite = invite;
        self.name = name;
    }
    /// The contact there is, so that they can ask again (when our answer got lost).
    pub fn contact_is(&mut self, device: Option<Uid>) {
        self.paired = device.is_some();
        self.contact = device;
    }
    /// The other device of the last exchange: what `Do::Pin` and `Do::Send` need. Stays until the next.
    pub fn other(&self) -> Option<&Other> {
        self.other.as_ref()
    }

    pub fn state(&self) -> PairState {
        match &self.state {
            State::Idle => PairState::Idle,
            State::Asking { since, .. } => PairState::Asking { since: *since },
            State::Asked => PairState::Asked { name: self.other.as_ref().and_then(|o| o.name.clone()) },
            State::Compare => PairState::Compare,
            State::Failed(why) => PairState::Failed(why.clone()),
        }
    }

    pub fn on(&mut self, event: Event, now: i64) -> Vec<Do> {
        let mut out = vec![];
        match event {
            Event::PageOpened => {
                self.open = true;
                if matches!(self.state, State::Failed(_)) {
                    self.state = State::Idle;
                }
            }
            Event::PageClosed => {
                self.open = false;
                self.stop(&mut out);
            }
            Event::Cancelled => self.stop(&mut out),
            Event::Scanned(code) => self.scanned(code, now, &mut out),
            Event::Heard { from, message } => self.heard(from, message, &mut out),
            Event::SignOfLife { from } => {
                if self.asking(&from) && self.contact.as_ref() == Some(&from) {
                    self.state = State::Compare;
                }
            }
            Event::NotSent { refused } => self.not_sent(refused, now, &mut out),
            Event::Answered { yes, name } => self.answered(yes, name, &mut out),
            Event::Tick => {
                if let State::Asking { code, retry, .. } = &mut self.state {
                    if retry.is_some_and(|at| at <= now) {
                        *retry = None;
                        let to = code.device.clone();
                        out.push(Do::Send(self.ask(to)));
                    }
                }
            }
        }
        out
    }

    /// Uptime of the next `Event::Tick` that would do something.
    pub fn wakes_at(&self) -> Option<i64> {
        match &self.state {
            State::Asking { retry, .. } => *retry,
            _ => None,
        }
    }

    fn ask(&self, to: Uid) -> PairMessage {
        PairMessage::Ask { to, invite: self.invite.clone(), name: self.name.clone(), proof: None }
    }
    fn yes(&self, invite: bool) -> PairMessage {
        PairMessage::Answer { accepted: true, invite: invite.then(|| self.invite.clone()), name: self.name.clone(), proof: None }
    }
    fn asking(&self, device: &str) -> bool {
        matches!(&self.state, State::Asking { code, .. } if code.device == device)
    }
    fn pin(&mut self, device: Uid, name: Option<String>, out: &mut Vec<Do>) {
        self.paired = true;
        self.contact = Some(device.clone());
        out.push(Do::Pin { device, name });
    }
    /// Forgets them if the running request is what pinned them.
    fn undo(&mut self, out: &mut Vec<Do>) {
        if let State::Asking { code, ours: true, .. } = &self.state {
            out.push(Do::Undo { device: code.device.clone() });
            self.paired = false;
            self.contact = None;
        }
    }
    fn stop(&mut self, out: &mut Vec<Do>) {
        self.undo(out);
        if !matches!(self.state, State::Compare) {
            self.state = State::Idle;
        }
    }
    fn fail(&mut self, why: &str, out: &mut Vec<Do>) {
        self.undo(out);
        self.state = State::Failed(why.to_string());
    }

    fn scanned(&mut self, code: PairCode, now: i64, out: &mut Vec<Do>) {
        if self.asking(&code.device) {
            return;
        }
        self.undo(out);
        self.state = State::Idle;
        self.other = None;
        if code.device == self.me {
            return self.fail("That's your own code. Scan the other person's.", out);
        }
        if self.paired && self.contact.as_ref() != Some(&code.device) {
            return self.fail("This app is already paired with someone.", out);
        }
        if self.invite.is_empty() {
            return self.fail("Your own address is not ready yet. Try again in a moment.", out);
        }
        out.push(Do::Send(self.ask(code.device.clone())));
        self.state = State::Asking { code, since: now, ours: false, retry: None, wait: FIRST_WAIT };
    }

    fn not_sent(&mut self, refused: bool, now: i64, out: &mut Vec<Do>) {
        // Only a request is tried again. A lost answer does no harm: the next message says the same.
        let State::Asking { since, retry, wait, .. } = &mut self.state else { return };
        if refused {
            self.fail("Their device turned the request away. Make sure its Pair page is open, and that it is not paired already.", out);
        } else if now - *since + *wait <= GIVE_UP {
            *retry = Some(now + *wait);
            *wait = (*wait * 2).min(LONGEST_WAIT);
        } else {
            self.fail("Couldn't reach their device in 3 minutes. Check that Sol is open on both and that both are online.", out);
        }
    }

    fn heard(&mut self, from: Uid, message: PairMessage, out: &mut Vec<Do>) {
        match message {
            PairMessage::Ask { to, invite, name, .. } => {
                if to != self.me || from == self.me {
                    return;
                }
                let Ok((address, device)) = invite::start(&invite) else { return };
                if device != from {
                    return;
                }
                let name = name.as_deref().and_then(clean_name);
                let other = Other { device: from.clone(), address, invite, name: name.clone() };
                let scanned = match &self.state {
                    State::Asking { code, .. } if code.device == from => Some(code.matches(&other.invite)),
                    _ => None,
                };
                if self.contact.as_ref() == Some(&from) {
                    // Both scanned, or our answer got lost: yes again.
                    out.push(Do::Reply(self.yes(true)));
                    if scanned.is_some() {
                        self.state = State::Compare;
                    }
                } else if self.paired {
                    // Someone else: refused.
                } else if let Some(matches) = scanned {
                    // Both scanned each other: each has said yes by that.
                    if !matches {
                        return self.fail(OTHER_KEYS, out);
                    }
                    self.other = Some(other);
                    self.pin(from, name, out);
                    out.push(Do::Reply(self.yes(true)));
                    self.state = State::Compare;
                } else {
                    let taken = match &self.state {
                        State::Asking { .. } => true,
                        // One at a time: a second device cannot slip in over the first.
                        State::Asked => self.other.as_ref().is_some_and(|o| o.device != from),
                        _ => false,
                    };
                    if self.open && !taken && !self.invite.is_empty() {
                        self.other = Some(other);
                        self.state = State::Asked;
                        out.push(Do::Reply(PairMessage::Waiting { invite: self.invite.clone(), name: self.name.clone(), proof: None }));
                    }
                }
            }
            PairMessage::Waiting { invite, name, .. } => {
                if self.asking(&from) {
                    self.their_reply(from, Some(invite), name, false, out);
                }
            }
            PairMessage::Answer { accepted, invite, name, .. } => {
                if !self.asking(&from) {
                } else if accepted {
                    self.their_reply(from, invite, name, true, out);
                } else {
                    self.fail("They declined.", out);
                }
            }
        }
    }

    /// Their device answered our request: with "waiting", or (`done`) with yes.
    fn their_reply(&mut self, from: Uid, invite: Option<Vec<u8>>, name: Option<String>, done: bool, out: &mut Vec<Do>) {
        let State::Asking { code, .. } = &self.state else { return };
        let name = name.as_deref().and_then(clean_name);
        if let Some(invite) = invite {
            // Only the very invite that the code was made from.
            if !code.matches(&invite) {
                return self.fail(OTHER_KEYS, out);
            }
            self.other = Some(Other { device: from.clone(), address: code.address.clone(), invite, name: name.clone() });
        }
        if self.contact.as_ref() != Some(&from) {
            if self.other.as_ref().is_none_or(|o| o.device != from) {
                return self.fail("Their device's answer was damaged. Try again.", out);
            }
            self.pin(from, name, out);
            if let State::Asking { ours, .. } = &mut self.state {
                *ours = true;
            }
        }
        if done {
            self.state = State::Compare;
        } else if let State::Asking { retry, .. } = &mut self.state {
            *retry = None;
        }
    }

    fn answered(&mut self, yes: bool, name: Option<String>, out: &mut Vec<Do>) {
        if !matches!(self.state, State::Asked) {
            return;
        }
        let Some(other) = &self.other else { return };
        if !yes {
            self.state = State::Idle;
            out.push(Do::Send(PairMessage::Answer { accepted: false, invite: None, name: None, proof: None }));
            return;
        }
        let device = other.device.clone();
        let name = name.as_deref().and_then(clean_name).or_else(|| other.name.clone());
        self.pin(device, name, out);
        out.push(Do::Send(self.yes(false)));
        self.state = State::Compare;
    }
}

const OTHER_KEYS: &str = "Their device answered with different keys from its code. Pair again, face to face.";

#[cfg(test)]
mod tests {
    use std::sync::atomic::{AtomicBool, Ordering::SeqCst};
    use std::sync::{Arc, Mutex, MutexGuard};
    use std::time::Duration;

    use super::*;
    use crate::api::fakes::{ManualClock, MemoryStore, OpenRatchet};
    use crate::api::{new_uid, Inbox, Line, Me, Path, Ratchet, SendFault, Transport};
    use crate::crypto;
    use crate::files::test_folder;
    use crate::net::http::Peer;
    use crate::net::memory::roads;
    use crate::net::Road;
    use crate::pairing::invite::Invite;
    use crate::pairing::request::{decode, encode};

    fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
        m.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// A device: the flow, what it has pinned, and the real transport over a memory road.
    struct Device {
        me: Me,
        flow: Mutex<Flow>,
        peer: Peer,
        /// Who is pinned: id, signing key, name.
        contact: Mutex<Option<Pinned>>,
        scanned: Mutex<String>,
        /// Answers are lost on the way.
        lose: AtomicBool,
    }

    type Pinned = (Uid, [u8; 32], Option<String>);

    struct Desk(Arc<Device>);

    impl Inbox for Desk {
        fn key_of(&self, sender: &str, path: Path, body: &[u8]) -> Option<[u8; 32]> {
            if let Some((_, key, _)) = lock(&self.0.contact).as_ref().filter(|c| c.0 == sender) {
                return Some(*key);
            }
            match (path, decode(body)?) {
                (Path::Pair, PairMessage::Ask { invite, .. }) => Invite::parse(&invite, &OpenRatchet).ok().map(|i| i.sign_key),
                _ => None,
            }
        }
        fn receive(&self, sender: &str, path: Path, body: &[u8]) -> Option<Vec<u8>> {
            if path != Path::Pair {
                self.0.run(Event::SignOfLife { from: sender.into() });
                return Some(vec![1]);
            }
            let message = decode(body)?;
            let answer = matches!(message, PairMessage::Answer { .. });
            let done = self.0.run(Event::Heard { from: sender.into(), message });
            match done {
                Some(reply) => Some(encode(&reply)),
                None => answer.then(|| vec![1]),
            }
        }
        fn wants_line(&self, _: &str, _: &[u8]) -> bool {
            false
        }
        fn take_line(&self, _: &str, _: &[u8], _: Box<dyn Line>) {}
    }

    impl Device {
        fn new(road: Arc<dyn Road>, name: &str) -> Arc<Device> {
            let me = Me { device: new_uid(), seed: crypto::random() };
            let peer = Peer::new(road, Arc::new(ManualClock::new(1_000_000)), &test_folder(&format!("flow_{name}"))).unwrap();
            let device = Arc::new(Device { flow: Mutex::new(Flow::new(me.device.clone(), false)), me, peer, contact: Mutex::default(), scanned: Mutex::default(), lose: AtomicBool::new(false) });
            device.peer.start(device.me.clone(), Arc::new(Desk(device.clone()))).unwrap();
            let invite = Invite { address: device.peer.address().unwrap(), device: device.me.device.clone(), sign_key: crypto::public_key(&device.me.seed), keys: OpenRatchet.keys(&MemoryStore::default()).unwrap().0 };
            lock(&device.flow).mine(invite.sign(&device.me.seed).unwrap(), Some(name.into()));
            device.run(Event::PageOpened);
            device
        }

        /// Runs an event and does what the flow says. Gives the reply to the request in hand.
        fn run(&self, event: Event) -> Option<PairMessage> {
            let (todo, other) = {
                let mut flow = lock(&self.flow);
                let todo = flow.on(event, 0);
                (todo, flow.other().cloned())
            };
            let mut reply = None;
            for d in todo {
                match d {
                    Do::Reply(m) => reply = Some(m),
                    Do::Pin { device, name } => {
                        let invite = Invite::parse(&other.as_ref().unwrap().invite, &OpenRatchet).unwrap();
                        assert_eq!(invite.device, device);
                        *lock(&self.contact) = Some((device, invite.sign_key, name));
                    }
                    Do::Undo { .. } => *lock(&self.contact) = None,
                    Do::Send(m) => {
                        let (to, address) = match (&m, &other) {
                            (PairMessage::Ask { to, .. }, _) => (to.clone(), self.address_of()),
                            (_, Some(o)) => (o.device.clone(), o.address.clone()),
                            _ => unreachable!("nobody to send to"),
                        };
                        let lost = self.lose.load(SeqCst) && matches!(m, PairMessage::Answer { .. });
                        let sent = if lost { Err(SendFault::Unreachable) } else { self.peer.send(&address, Path::Pair, &encode(&m), Duration::from_secs(5)) };
                        match sent {
                            Ok(bytes) => {
                                if let Some(message) = decode(&bytes) {
                                    self.run(Event::Heard { from: to, message });
                                }
                            }
                            Err(e) => {
                                self.run(Event::NotSent { refused: e == SendFault::Refused });
                            }
                        }
                    }
                }
            }
            reply
        }

        /// The address in the code that was scanned last.
        fn address_of(&self) -> String {
            lock(&self.scanned).clone()
        }

        fn code(&self) -> PairCode {
            PairCode { address: self.peer.address().unwrap(), device: self.me.device.clone(), fingerprint: crypto::sha256(&lock(&self.flow).invite) }
        }
        fn scan(&self, code: PairCode) {
            *lock(&self.scanned) = code.address.clone();
            self.run(Event::Scanned(code));
        }
        fn state(&self) -> PairState {
            lock(&self.flow).state()
        }
        fn pinned(&self) -> Option<(Uid, Option<String>)> {
            lock(&self.contact).as_ref().map(|c| (c.0.clone(), c.2.clone()))
        }
    }

    fn two(name: &str) -> (Arc<Device>, Arc<Device>) {
        let (a, b) = roads();
        (Device::new(a, &format!("A{name}")), Device::new(b, &format!("B{name}")))
    }

    fn failed(d: &Device, part: &str) {
        assert!(matches!(d.state(), PairState::Failed(why) if why.contains(part)), "{:?}", d.state());
    }

    #[test]
    fn scan_accept_and_both_are_paired() {
        let (a, b) = two("yes");
        a.scan(b.code());
        assert!(matches!(a.state(), PairState::Asking { .. }));
        assert_eq!(b.state(), PairState::Asked { name: Some("Ayes".into()) });
        assert!(b.pinned().is_none(), "nothing is kept before the yes");
        b.run(Event::Answered { yes: true, name: Some("  My friend ".into()) });
        assert_eq!((a.state(), b.state()), (PairState::Compare, PairState::Compare));
        assert_eq!(a.pinned(), Some((b.me.device.clone(), Some("Byes".into()))));
        assert_eq!(b.pinned(), Some((a.me.device.clone(), Some("My friend".into()))));
    }

    #[test]
    fn a_no_is_told_and_forgotten() {
        let (a, b) = two("no");
        a.scan(b.code());
        b.run(Event::Answered { yes: false, name: None });
        assert_eq!(b.state(), PairState::Idle);
        failed(&a, "declined");
        assert!(a.pinned().is_none() && b.pinned().is_none());
    }

    #[test]
    fn cancelling_or_leaving_forgets_them() {
        let (a, b) = two("cancel");
        a.scan(b.code());
        assert!(a.pinned().is_some(), "pinned while waiting, so their answer is taken");
        a.run(Event::Cancelled);
        assert_eq!((a.state(), a.pinned()), (PairState::Idle, None));
        b.run(Event::PageClosed);
        assert_eq!(b.state(), PairState::Idle);
        a.scan(b.code());
        failed(&a, "turned the request away");
        assert!(a.pinned().is_none());
    }

    #[test]
    fn a_second_stranger_cannot_slip_in() {
        let (a, b) = two("second");
        a.scan(b.code());
        // A third device, given to B's flow by hand.
        let third = new_uid();
        let ask = Event::Heard { from: third.clone(), message: PairMessage::Ask { to: b.me.device.clone(), invite: lock(&a.flow).invite.clone(), name: None, proof: None } };
        assert!(lock(&b.flow).on(ask, 0).is_empty(), "an invite that is not the sender's");
        let seed = crypto::random();
        let invite = Invite { address: "c".repeat(56) + ".onion", device: third.clone(), sign_key: crypto::public_key(&seed), keys: OpenRatchet.keys(&MemoryStore::default()).unwrap().0 };
        let ask = Event::Heard { from: third, message: PairMessage::Ask { to: b.me.device.clone(), invite: invite.sign(&seed).unwrap(), name: None, proof: None } };
        assert!(lock(&b.flow).on(ask, 0).is_empty());
        assert_eq!(b.state(), PairState::Asked { name: Some("Asecond".into()) });
    }

    #[test]
    fn both_scanning_each_other_pairs_without_a_question() {
        let (a, b) = two("both");
        a.scan(b.code());
        // B was asked, and scans A's code in place of answering.
        b.scan(a.code());
        assert_eq!((a.state(), b.state()), (PairState::Compare, PairState::Compare));
        assert!(a.pinned().is_some() && b.pinned().is_some());
    }

    #[test]
    fn crossing_requests_pair_too() {
        let (a, b) = two("cross");
        let mut flow = Flow::new(a.me.device.clone(), false);
        flow.mine(lock(&a.flow).invite.clone(), None);
        flow.on(Event::Scanned(b.code()), 0);
        // B's request comes before A heard anything from B.
        let ask = PairMessage::Ask { to: a.me.device.clone(), invite: lock(&b.flow).invite.clone(), name: None, proof: None };
        let todo = flow.on(Event::Heard { from: b.me.device.clone(), message: ask }, 1);
        assert!(matches!(todo.as_slice(), [Do::Pin { .. }, Do::Reply(PairMessage::Answer { accepted: true, invite: Some(_), .. })]));
        assert_eq!(flow.state(), PairState::Compare);
    }

    #[test]
    fn a_lost_answer_is_made_up_for_by_any_message() {
        let (a, b) = two("lost");
        a.scan(b.code());
        b.lose.store(true, SeqCst);
        b.run(Event::Answered { yes: true, name: None });
        assert_eq!(b.state(), PairState::Compare);
        assert!(matches!(a.state(), PairState::Asking { .. }));
        assert_eq!(b.peer.send(&a.peer.address().unwrap(), Path::Ping, b"{}", Duration::from_secs(5)), Ok(vec![1]));
        assert_eq!(a.state(), PairState::Compare);
    }

    #[test]
    fn an_unreachable_device_is_tried_for_three_minutes() {
        let (a, b) = two("retry");
        let mut flow = Flow::new(a.me.device.clone(), false);
        flow.mine(vec![1; 9], None);
        assert!(matches!(flow.on(Event::Scanned(b.code()), 0).as_slice(), [Do::Send(PairMessage::Ask { .. })]));
        let mut now = 0;
        let mut waits = vec![];
        loop {
            assert!(flow.on(Event::NotSent { refused: false }, now).is_empty());
            let Some(at) = flow.wakes_at() else { break };
            waits.push(at - now);
            assert!(flow.on(Event::Tick, at - 1).is_empty());
            now = at;
            assert!(matches!(flow.on(Event::Tick, now).as_slice(), [Do::Send(_)]));
        }
        assert_eq!(waits[..5], [3_000, 6_000, 12_000, 15_000, 15_000]);
        assert!(now <= GIVE_UP && now > GIVE_UP - LONGEST_WAIT);
        assert!(matches!(flow.state(), PairState::Failed(why) if why.contains("3 minutes")));
        flow.on(Event::PageOpened, now);
        assert_eq!(flow.state(), PairState::Idle);
    }

    #[test]
    fn wrong_codes_and_wrong_keys_say_why() {
        let (a, b) = two("wrong");
        a.scan(a.code());
        failed(&a, "your own code");
        let mut other = b.code();
        other.fingerprint = [0; 32];
        a.scan(other);
        failed(&a, "different keys");
        assert!(a.pinned().is_none());
        let mut paired = Flow::new(a.me.device.clone(), true);
        paired.on(Event::Scanned(b.code()), 0);
        assert!(matches!(paired.state(), PairState::Failed(why) if why.contains("already paired")));
        // And a paired device takes no requests, except again from its contact.
        paired.mine(vec![2], None);
        paired.on(Event::PageOpened, 0);
        let ask = |b: &Device| Event::Heard { from: b.me.device.clone(), message: PairMessage::Ask { to: a.me.device.clone(), invite: lock(&b.flow).invite.clone(), name: None, proof: None } };
        assert!(paired.on(ask(&b), 0).is_empty());
        paired.contact_is(Some(b.me.device.clone()));
        assert!(matches!(paired.on(ask(&b), 0).as_slice(), [Do::Reply(PairMessage::Answer { accepted: true, invite: Some(_), .. })]));
        // Cancelling a repeat request to the contact does not forget them.
        assert_eq!(paired.on(Event::Scanned(b.code()), 0).len(), 1);
        assert!(paired.on(Event::Cancelled, 0).is_empty());
    }
}
