//! One call at a time, from ringing to hanging up.

use std::sync::{Arc, Mutex, MutexGuard, Weak};
use std::time::Duration;

use zeroize::Zeroizing;

use crate::api::{is_uid, new_uid, Alert, CallEnd, CallState, Chat, ChatEvent, Fault, Line, Parts, Permit, Result, Uid};
use crate::call::session::{CallNews, CallSession};
use crate::crypto;

/// An unanswered call stops ringing after this long.
const RING_MS: i64 = 60_000;
/// How long the reason stays on screen.
const ENDED_MS: i64 = 2_000;
/// An offer this far from our clock is old or from a clock that is wrong.
const FRESH_MS: u64 = 60_000;

/// What a call needs from the chat.
trait Signals: Send + Sync {
    /// Why no call can be made.
    fn blocked(&self) -> Result<()>;
    fn offer(&self, id: &str, key: &[u8; 32]) -> Result<()>;
    fn end(&self, id: &str, reason: &str);
    fn open(&self, id: &str) -> Result<Box<dyn Line>>;
    fn on_line(&self, f: Box<dyn Fn(&str, Box<dyn Line>) -> bool + Send + Sync>);
    /// Whether this device may try the direct path.
    fn direct(&self) -> bool;
}

impl Signals for Arc<dyn Chat> {
    fn blocked(&self) -> Result<()> {
        let s = self.status();
        match (s.blocked, s.contact) {
            (Some(why), _) => Err(why),
            (None, None) => Err(Fault::NotPaired),
            (None, Some(c)) => c.trusted(),
        }
    }
    fn offer(&self, id: &str, key: &[u8; 32]) -> Result<()> {
        self.offer_call(id, key)
    }
    fn end(&self, id: &str, reason: &str) {
        // If it cannot be said, their side stops ringing by itself.
        let _ = self.end_call(id, reason);
    }
    fn open(&self, id: &str) -> Result<Box<dyn Line>> {
        self.open_call(id)
    }
    fn on_line(&self, f: Box<dyn Fn(&str, Box<dyn Line>) -> bool + Send + Sync>) {
        self.on_call_line(f)
    }
    fn direct(&self) -> bool {
        !matches!(self.store().meta(crate::api::meta::DIRECT_CALLS), Ok(Some(v)) if v == "0")
    }
}

struct Now {
    state: CallState,
    id: Option<Uid>,
    key: Option<Zeroizing<[u8; 32]>>,
    session: Option<CallSession>,
    /// Uptime at which ringing or the end began.
    since: i64,
    /// A thread looks at the clock.
    ticking: bool,
}

type Listener = Box<dyn Fn(CallState) + Send + Sync>;

struct Inner {
    parts: Parts,
    signals: Box<dyn Signals>,
    now: Mutex<Now>,
    listener: Mutex<Option<Listener>>,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

fn busy(s: CallState) -> bool {
    !matches!(s, CallState::Idle | CallState::Ended(_))
}

/// All methods may be called from any thread.
pub struct Calls(Arc<Inner>);

impl Calls {
    /// Takes `chat.on_call_line` for itself.
    pub fn new(parts: &Parts, chat: Arc<dyn Chat>) -> Self {
        Self::with(parts, Box::new(chat))
    }

    fn with(parts: &Parts, signals: Box<dyn Signals>) -> Self {
        let inner = Arc::new(Inner { parts: parts.clone(), signals, now: Mutex::new(Now { state: CallState::Idle, id: None, key: None, session: None, since: 0, ticking: false }), listener: Mutex::default() });
        let weak = Arc::downgrade(&inner);
        inner.signals.on_line(Box::new(move |id, line| weak.upgrade().is_some_and(|c| c.line_came(id, line))));
        Calls(inner)
    }

    pub fn state(&self) -> CallState {
        lock(&self.0.now).state
    }

    /// `f` runs on any thread whenever the state changes; the last one given counts.
    pub fn listen(&self, f: Listener) {
        *lock(&self.0.listener) = Some(f);
    }

    /// Give it every `CallOffer` and `CallEnded`; it ignores the others.
    pub fn hear(&self, event: &ChatEvent) {
        match event {
            ChatEvent::CallOffer { id, key, at } => self.0.offered(id, key, *at),
            ChatEvent::CallEnded { id, reason } => {
                let c = &self.0;
                let end = match reason.as_str() {
                    "busy" => CallEnd::Busy,
                    "declined" => CallEnd::TheyDeclined,
                    "timeout" if c.state_of(id) == Some(CallState::Ringing) => CallEnd::Missed,
                    "timeout" => CallEnd::NoAnswer,
                    "failed" => CallEnd::Failed,
                    _ => CallEnd::HungUp,
                };
                c.finish(id, end);
            }
            _ => {}
        }
    }

    /// Calls the contact. Ask for the microphone first.
    pub fn start(&self) -> Result<()> {
        let c = &self.0;
        c.signals.blocked()?;
        c.microphone()?;
        let (id, key) = (new_uid(), Zeroizing::new(crypto::random::<32>()));
        {
            let mut now = lock(&c.now);
            if busy(now.state) {
                return Ok(());
            }
            c.begin(&mut now, CallState::Calling, id.clone(), key.clone());
        }
        c.parts.device.alert(Alert::InCall);
        c.changed();
        if c.signals.offer(&id, &key).is_err() {
            c.finish(&id, CallEnd::Unreachable);
        }
        Ok(())
    }

    pub fn accept(&self) -> Result<()> {
        let c = &self.0;
        let (id, key) = {
            let mut now = lock(&c.now);
            let (CallState::Ringing, Some(id), Some(key)) = (now.state, now.id.clone(), now.key.clone()) else { return Ok(()) };
            c.microphone()?;
            now.state = CallState::Connecting;
            (id, key)
        };
        c.parts.device.clear(Alert::Call);
        c.parts.device.alert(Alert::InCall);
        c.changed();
        let c = c.clone();
        std::thread::spawn(move || match c.signals.open(&id) {
            Ok(line) => c.run(&id, *key, line, false),
            Err(_) => {
                c.signals.end(&id, "failed");
                c.finish(&id, CallEnd::Failed);
            }
        });
        Ok(())
    }

    pub fn decline(&self) {
        self.0.end("declined", CallEnd::Declined);
    }

    pub fn hang_up(&self) {
        self.0.end("hangup", CallEnd::HungUp);
    }

    pub fn set_muted(&self, on: bool) {
        self.0.set(|s, state| {
            if let CallState::Active { muted, .. } = state {
                *muted = on;
                s.set_muted(on);
            }
        });
    }

    pub fn set_speaker(&self, on: bool) {
        self.0.set(|s, state| {
            if let CallState::Active { speaker, .. } = state {
                *speaker = on;
                s.set_speaker(on);
            }
        });
    }
}

impl Inner {
    fn microphone(&self) -> Result<()> {
        match self.parts.audio.permit() {
            Permit::Granted => Ok(()),
            Permit::Absent => Err(Fault::Missing("This device has no sound that Sol can use, so it cannot call.")),
            Permit::Ask | Permit::Denied => Err(Fault::NotAllowed),
        }
    }

    fn state_of(&self, id: &str) -> Option<CallState> {
        let now = lock(&self.now);
        (now.id.as_deref() == Some(id)).then_some(now.state)
    }

    fn changed(&self) {
        // The listener's lock keeps the order: the last one told is the state that holds.
        let listener = lock(&self.listener);
        let state = lock(&self.now).state;
        if let Some(f) = &*listener {
            f(state);
        }
    }

    fn begin(self: &Arc<Self>, now: &mut Now, state: CallState, id: Uid, key: Zeroizing<[u8; 32]>) {
        (now.state, now.id, now.key, now.since) = (state, Some(id), Some(key), self.parts.clock.uptime());
        if !std::mem::replace(&mut now.ticking, true) {
            let weak = Arc::downgrade(self);
            std::thread::spawn(move || watch_clock(weak));
        }
    }

    fn offered(self: &Arc<Self>, id: &str, key: &[u8; 32], at: i64) {
        if !is_uid(id) || self.parts.clock.now().abs_diff(at) > FRESH_MS {
            return;
        }
        {
            let mut now = lock(&self.now);
            if now.id.as_deref() == Some(id) {
                return;
            }
            if busy(now.state) {
                drop(now);
                self.signals.end(id, "busy");
                return;
            }
            self.begin(&mut now, CallState::Ringing, id.into(), Zeroizing::new(*key));
        }
        self.parts.device.alert(Alert::Call);
        self.changed();
    }

    /// Their device opened a line for our call.
    fn line_came(self: &Arc<Self>, id: &str, line: Box<dyn Line>) -> bool {
        let key = {
            let mut now = lock(&self.now);
            if now.id.as_deref() != Some(id) || now.state != CallState::Calling {
                return false;
            }
            let Some(key) = now.key.clone() else { return false };
            now.state = CallState::Connecting;
            key
        };
        self.changed();
        self.run(id, *key, line, true);
        true
    }

    fn run(self: &Arc<Self>, id: &str, key: [u8; 32], line: Box<dyn Line>, caller: bool) {
        // Hung up while the line was being made.
        if self.state_of(id) != Some(CallState::Connecting) {
            line.close();
            return;
        }
        let (weak, of) = (Arc::downgrade(self), id.to_string());
        let news = Box::new(move |news| {
            let Some(c) = weak.upgrade() else { return };
            match news {
                CallNews::Connected => {}
                CallNews::RoundTrip(ms) => c.update(&of, |s| {
                    if let CallState::Active { rtt_ms, .. } = s {
                        *rtt_ms = ms;
                    }
                }),
                CallNews::Direct(on) => c.update(&of, |s| {
                    if let CallState::Active { direct, .. } = s {
                        *direct = on;
                    }
                }),
                CallNews::Over { lost } => c.finish(&of, if lost { CallEnd::Failed } else { CallEnd::HungUp }),
            }
        });
        match CallSession::start(line, key, caller, self.signals.direct(), self.parts.audio.clone(), news) {
            Ok(session) => {
                let mut now = lock(&self.now);
                if now.id.as_deref() != Some(id) {
                    return;
                }
                now.session = Some(session);
                now.state = CallState::Active { since: self.parts.clock.now(), muted: false, speaker: false, rtt_ms: 0, direct: false };
                drop(now);
                self.changed();
            }
            Err(_) => {
                self.signals.end(id, "failed");
                self.finish(id, CallEnd::Failed);
            }
        }
    }

    /// Changes the running call `id`.
    fn update(&self, id: &str, f: impl FnOnce(&mut CallState)) {
        {
            let mut now = lock(&self.now);
            if now.id.as_deref() != Some(id) {
                return;
            }
            f(&mut now.state);
        }
        self.changed();
    }

    fn set(&self, f: impl FnOnce(&CallSession, &mut CallState)) {
        {
            let mut now = lock(&self.now);
            let Now { session: Some(session), state, .. } = &mut *now else { return };
            f(session, state);
        }
        self.changed();
    }

    /// This person ends the call.
    fn end(&self, reason: &str, shown: CallEnd) {
        let Some(id) = lock(&self.now).id.clone() else { return };
        self.signals.end(&id, reason);
        self.finish(&id, shown);
    }

    fn finish(&self, id: &str, end: CallEnd) {
        let session = {
            let mut now = lock(&self.now);
            if now.id.as_deref() != Some(id) {
                return;
            }
            // Dropping the key wipes it.
            (now.id, now.key) = (None, None);
            (now.state, now.since) = (CallState::Ended(end), self.parts.clock.uptime());
            now.session.take()
        };
        drop(session);
        self.parts.device.clear(Alert::Call);
        self.parts.device.clear(Alert::InCall);
        self.changed();
    }

    /// What time alone does. `false` when there is nothing left to wait for.
    fn tick(&self) -> bool {
        let up = self.parts.clock.uptime();
        let (state, since, id) = {
            let mut now = lock(&self.now);
            if now.state == CallState::Idle {
                now.ticking = false;
                return false;
            }
            (now.state, now.since, now.id.clone())
        };
        match (state, id) {
            (CallState::Calling | CallState::Ringing, Some(id)) if up - since >= RING_MS => {
                self.signals.end(&id, "timeout");
                self.finish(&id, if state == CallState::Ringing { CallEnd::Missed } else { CallEnd::NoAnswer });
            }
            (CallState::Ended(_), _) if up - since >= ENDED_MS => {
                {
                    let mut now = lock(&self.now);
                    // A new call may have begun just now.
                    if matches!(now.state, CallState::Ended(_)) {
                        now.state = CallState::Idle;
                    }
                }
                self.changed();
            }
            _ => {}
        }
        true
    }
}

fn watch_clock(weak: Weak<Inner>) {
    loop {
        std::thread::sleep(Duration::from_millis(200));
        if !weak.upgrade().is_some_and(|c| c.tick()) {
            return;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::{self, line_pair, FakeDevice, ManualClock, MemoryChat, MemoryLine, MemoryStore};

    fn settle(mut done: impl FnMut() -> bool) {
        for _ in 0..800 {
            if done() {
                return;
            }
            std::thread::sleep(Duration::from_millis(5));
        }
        panic!("nothing happened");
    }

    type OnLine = Box<dyn Fn(&str, Box<dyn Line>) -> bool + Send + Sync>;

    /// Writes down what was signalled, and gives the line it was handed.
    #[derive(Default, Clone)]
    struct Fake {
        said: Arc<Mutex<Vec<String>>>,
        offered: Arc<Mutex<Option<(Uid, [u8; 32])>>>,
        line: Arc<Mutex<Option<MemoryLine>>>,
        on_line: Arc<Mutex<Option<OnLine>>>,
        no_offer: bool,
    }

    impl Signals for Fake {
        fn blocked(&self) -> Result<()> {
            Ok(())
        }
        fn offer(&self, id: &str, key: &[u8; 32]) -> Result<()> {
            *lock(&self.offered) = Some((id.into(), *key));
            if self.no_offer { Err(Fault::NotPaired) } else { Ok(()) }
        }
        fn end(&self, id: &str, reason: &str) {
            lock(&self.said).push(format!("{} {reason}", &id[..4]));
        }
        fn open(&self, _: &str) -> Result<Box<dyn Line>> {
            lock(&self.line).take().map(|l| Box::new(l) as Box<dyn Line>).ok_or(Fault::NotPaired)
        }
        fn on_line(&self, f: OnLine) {
            *lock(&self.on_line) = Some(f);
        }
        fn direct(&self) -> bool {
            false
        }
    }

    struct Side {
        calls: Calls,
        fake: Fake,
        clock: Arc<ManualClock>,
        device: Arc<FakeDevice>,
        seen: Arc<Mutex<Vec<CallState>>>,
    }

    fn side(fake: Fake) -> Side {
        let clock = Arc::new(ManualClock::new(1_000_000));
        let device = Arc::new(FakeDevice::default());
        let mut parts = fakes::parts(std::env::temp_dir());
        parts.clock = clock.clone();
        parts.device = device.clone();
        let calls = Calls::with(&parts, Box::new(fake.clone()));
        let seen = Arc::new(Mutex::new(Vec::new()));
        let s = seen.clone();
        calls.listen(Box::new(move |x| lock(&s).push(x)));
        Side { calls, fake, clock, device, seen }
    }

    impl Side {
        fn offer(&self, id: &str, at: i64) {
            self.calls.hear(&ChatEvent::CallOffer { id: id.into(), key: [5; 32], at });
        }
        fn ended(&self, id: &str, reason: &str) {
            self.calls.hear(&ChatEvent::CallEnded { id: id.into(), reason: reason.into() });
        }
        fn pass(&self, ms: i64) {
            self.clock.pass(ms);
            self.calls.0.tick();
        }
        fn state(&self) -> CallState {
            self.calls.state()
        }
        fn id(&self) -> Uid {
            lock(&self.calls.0.now).id.clone().unwrap()
        }
        fn alerts(&self) -> Vec<Alert> {
            lock(&self.device.shown).clone()
        }
    }

    const ONE: &str = "11111111-1111-4111-8111-111111111111";
    const TWO: &str = "22222222-2222-4222-8222-222222222222";

    #[test]
    fn an_offer_rings_and_stops_after_a_minute() {
        let s = side(Fake::default());
        s.offer(ONE, 1_000_000);
        assert_eq!((s.state(), s.alerts()), (CallState::Ringing, vec![Alert::Call]));
        s.pass(59_999);
        assert_eq!(s.state(), CallState::Ringing);
        s.pass(1);
        assert_eq!((s.state(), s.alerts()), (CallState::Ended(CallEnd::Missed), vec![]));
        assert_eq!(*lock(&s.fake.said), ["1111 timeout"]);
        assert!(lock(&s.calls.0.now).key.is_none());
        s.pass(1_999);
        assert_eq!(s.state(), CallState::Ended(CallEnd::Missed));
        s.pass(1);
        assert_eq!(s.state(), CallState::Idle);
        assert_eq!(*lock(&s.seen), [CallState::Ringing, CallState::Ended(CallEnd::Missed), CallState::Idle]);
    }

    #[test]
    fn an_old_offer_or_a_bad_id_does_not_ring() {
        let s = side(Fake::default());
        s.offer(ONE, 1_000_000 - 60_001);
        s.offer(ONE, 1_000_000 + 60_001);
        s.offer("not an id", 1_000_000);
        assert_eq!(s.state(), CallState::Idle);
        s.offer(ONE, 1_000_000 - 60_000);
        assert_eq!(s.state(), CallState::Ringing);
    }

    #[test]
    fn a_second_call_is_told_we_are_busy_and_signals_for_other_calls_are_ignored() {
        let s = side(Fake::default());
        s.offer(ONE, 1_000_000);
        s.offer(ONE, 1_000_000);
        s.offer(TWO, 1_000_000);
        assert_eq!(*lock(&s.fake.said), ["2222 busy"]);
        s.ended(TWO, "hangup");
        assert_eq!(s.state(), CallState::Ringing);
        // The one who ended it may already call again.
        s.ended(ONE, "hangup");
        assert_eq!(s.state(), CallState::Ended(CallEnd::HungUp));
        s.offer(TWO, 1_000_000);
        assert_eq!(s.state(), CallState::Ringing);
    }

    #[test]
    fn our_call_ends_by_their_no_their_other_call_or_silence() {
        for (reason, end) in [("declined", CallEnd::TheyDeclined), ("busy", CallEnd::Busy), ("timeout", CallEnd::NoAnswer), ("hangup", CallEnd::HungUp)] {
            let s = side(Fake::default());
            s.calls.start().unwrap();
            assert_eq!((s.state(), s.alerts()), (CallState::Calling, vec![Alert::InCall]));
            s.ended(&s.id(), reason);
            assert_eq!((s.state(), s.alerts()), (CallState::Ended(end), vec![]), "{reason}");
        }
        let s = side(Fake::default());
        s.calls.start().unwrap();
        s.pass(60_000);
        assert_eq!(s.state(), CallState::Ended(CallEnd::NoAnswer));
        let s = side(Fake { no_offer: true, ..Fake::default() });
        s.calls.start().unwrap();
        assert_eq!(s.state(), CallState::Ended(CallEnd::Unreachable));
    }

    #[test]
    fn declining_and_hanging_up_say_so() {
        let s = side(Fake::default());
        s.offer(ONE, 1_000_000);
        s.calls.decline();
        assert_eq!(s.state(), CallState::Ended(CallEnd::Declined));
        s.calls.hang_up();
        assert_eq!(*lock(&s.fake.said), ["1111 declined"]);
        s.calls.start().unwrap();
        s.calls.hang_up();
        assert_eq!(s.state(), CallState::Ended(CallEnd::HungUp));
        assert!(lock(&s.fake.said)[1].ends_with(" hangup"));
    }

    #[test]
    fn a_line_that_cannot_be_opened_ends_the_call() {
        let s = side(Fake::default());
        s.offer(ONE, 1_000_000);
        s.calls.accept().unwrap();
        settle(|| s.state() == CallState::Ended(CallEnd::Failed));
        assert_eq!(*lock(&s.fake.said), ["1111 failed"]);
    }

    #[test]
    fn two_devices_talk_until_one_hangs_up() {
        let (a, b) = (side(Fake::default()), side(Fake::default()));
        a.calls.start().unwrap();
        let (id, key) = lock(&a.fake.offered).clone().unwrap();
        b.calls.hear(&ChatEvent::CallOffer { id: id.clone(), key, at: 1_000_000 });
        let (near, far) = line_pair();
        *lock(&b.fake.line) = Some(far);
        {
            let on_line = lock(&a.fake.on_line);
            let take = on_line.as_ref().unwrap();
            assert!(!take(TWO, Box::new(line_pair().0)), "a line for another call");
            assert!(take(&id, Box::new(near)));
            assert!(!take(&id, Box::new(line_pair().0)), "a second line");
        }
        b.calls.accept().unwrap();
        for s in [&a, &b] {
            settle(|| matches!(s.state(), CallState::Active { rtt_ms: 1.., muted: false, direct: false, .. }));
        }
        a.calls.set_muted(true);
        a.calls.set_speaker(true);
        assert!(matches!(a.state(), CallState::Active { muted: true, speaker: true, .. }));
        // No end by time while talking.
        a.pass(600_000);
        assert!(matches!(a.state(), CallState::Active { .. }));
        b.calls.hang_up();
        settle(|| a.state() == CallState::Ended(CallEnd::HungUp));
        assert_eq!(b.state(), CallState::Ended(CallEnd::HungUp));
        assert!(a.alerts().is_empty() && b.alerts().is_empty());
    }

    #[test]
    fn without_a_contact_or_sound_no_call_starts() {
        struct NoSound;
        impl crate::api::Audio for NoSound {
            fn permit(&self) -> crate::api::Permit {
                crate::api::Permit::Absent
            }
            fn ask(&self, done: crate::api::Answer) {
                done(false)
            }
            fn record(&self, _: Box<dyn FnMut(crate::api::Packet) + Send>) -> Result<crate::api::Stop> {
                Err(Fault::Other("none".into()))
            }
            fn speaker(&self, _: bool) -> Result<Box<dyn crate::api::Speaker>> {
                Err(Fault::Other("none".into()))
            }
        }
        let parts = fakes::parts(std::env::temp_dir());
        let chat: Arc<dyn Chat> = Arc::new(MemoryChat::new(Arc::new(MemoryStore::default()), parts.clock.clone()));
        let calls = Calls::new(&parts, chat);
        assert!(matches!(calls.start(), Err(Fault::Missing(_))));
        assert_eq!(calls.state(), CallState::Idle);

        let mut silent = fakes::parts(std::env::temp_dir());
        silent.audio = Arc::new(NoSound);
        let chat: Arc<dyn Chat> = Arc::new(MemoryChat::with_contact(Arc::new(MemoryStore::default()), silent.clock.clone(), "Ann"));
        let calls = Calls::new(&silent, chat);
        assert!(matches!(calls.start(), Err(Fault::Missing(_))));
        assert_eq!(calls.state(), CallState::Idle);
    }
}
