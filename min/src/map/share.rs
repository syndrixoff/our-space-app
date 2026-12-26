//! Sharing this device's position, always until a set time. It goes on over a quick lock and ends
//! by Stop, when the time is up, or when the vault is closed.

use std::sync::{Arc, Mutex, MutexGuard, Weak};
use std::time::Duration;

use crate::api::{Alert, Chat, Clock, Device, Fault, Fix, Location, Millis, Parts, Permit, Result, Stop};
use crate::map::geo;

/// The choices, with how long each lasts.
pub const CHOICES: [(&str, i64); 3] = [("15 min", 15 * 60_000), ("1 hour", 60 * 60_000), ("8 hours", 8 * 60 * 60_000)];
/// After an SOS the place stays shared this long.
pub const AFTER_SOS_MS: i64 = 60 * 60_000;

const EVERY: Duration = Duration::from_secs(10);
const METRES: f32 = 10.0;
/// A small move within this long is not worth sending.
const MIN_GAP_MS: i64 = 5_000;
/// Standing still, the last position is said again this often.
const AGAIN_MS: i64 = 60_000;

/// What to send and when. Times are uptimes.
#[derive(Default)]
struct Rules {
    last: Option<Fix>,
    sent: Option<(Fix, i64)>,
}

impl Rules {
    fn moved(&mut self, fix: Fix, up: i64) -> Option<Fix> {
        self.last = Some(fix);
        if self.sent.is_some_and(|(s, at)| up - at < MIN_GAP_MS && geo::distance((s.lat, s.lon), (fix.lat, fix.lon)) < METRES.into()) {
            return None;
        }
        self.sent = Some((fix, up));
        Some(fix)
    }
    fn beat(&mut self, up: i64) -> Option<Fix> {
        match (self.last, self.sent) {
            (Some(last), Some((_, at))) if up - at >= AGAIN_MS => {
                self.sent = Some((last, up));
                Some(last)
            }
            _ => None,
        }
    }
}

struct State {
    /// 0 when nothing is shared.
    until: Millis,
    rules: Rules,
    watch: Option<Stop>,
}

struct Inner {
    clock: Arc<dyn Clock>,
    location: Arc<dyn Location>,
    device: Arc<dyn Device>,
    chat: Arc<dyn Chat>,
    state: Mutex<State>,
}

#[derive(Clone)]
pub struct Share(Arc<Inner>);

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

static CURRENT: Mutex<Option<Share>> = Mutex::new(None);

/// The sharing that goes on, if any.
pub fn current() -> Option<Share> {
    lock(&CURRENT).clone().filter(|s| s.until() > 0)
}

/// Shares for `ms` from now, in place of what was chosen before.
pub fn begin(parts: &Parts, chat: Arc<dyn Chat>, ms: i64) -> Result<()> {
    let mut slot = lock(&CURRENT);
    match slot.as_ref().filter(|s| s.until() > 0 && Arc::ptr_eq(&s.0.chat, &chat)) {
        Some(s) => s.lasts(ms),
        None => {
            end_in(&mut slot);
            *slot = Some(Share::start(parts, chat, ms)?);
        }
    }
    Ok(())
}

/// Stop. Also call it before the vault is closed, so that the contact hears of it.
pub fn end() {
    end_in(&mut lock(&CURRENT));
}

fn end_in(slot: &mut Option<Share>) {
    if let Some(s) = slot.take() {
        s.stop();
    }
}

impl Share {
    fn start(parts: &Parts, chat: Arc<dyn Chat>, ms: i64) -> Result<Share> {
        match parts.location.permit() {
            Permit::Granted => {}
            Permit::Absent => return Err(Fault::Missing("This device cannot find its position.")),
            Permit::Ask | Permit::Denied => return Err(Fault::NotAllowed),
        }
        let status = chat.status();
        match (status.blocked, status.contact) {
            (Some(why), _) => return Err(why),
            (None, None) => return Err(Fault::NotPaired),
            (None, Some(c)) => c.trusted()?,
        }
        let share = Share(Arc::new(Inner {
            clock: parts.clock.clone(),
            location: parts.location.clone(),
            device: parts.device.clone(),
            chat,
            state: Mutex::new(State { until: 0, rules: Rules::default(), watch: None }),
        }));
        let weak = Arc::downgrade(&share.0);
        let watch = parts.location.watch(EVERY, METRES, Box::new(move |fix| {
            if let Some(inner) = weak.upgrade() {
                Share(inner).moved(fix);
            }
        }))?;
        lock(&share.0.state).watch = Some(watch);
        share.lasts(ms);
        let weak = Arc::downgrade(&share.0);
        std::thread::spawn(move || beat(weak));
        Ok(share)
    }

    /// When it ends by itself; 0 when it has ended.
    pub fn until(&self) -> Millis {
        lock(&self.0.state).until
    }

    /// A new end, and the position is said again with it.
    fn lasts(&self, ms: i64) {
        let until = self.0.clock.now() + ms;
        let fix = {
            let mut s = lock(&self.0.state);
            s.until = until;
            s.rules.sent = None;
            s.rules.last.or_else(|| self.0.location.last())
        };
        self.0.device.alert(Alert::Sharing { until });
        if let Some(fix) = fix {
            self.moved(fix);
        }
    }

    fn moved(&self, fix: Fix) {
        let (send, until) = {
            let mut s = lock(&self.0.state);
            if s.until == 0 {
                return;
            }
            (s.rules.moved(fix, self.0.clock.uptime()), s.until)
        };
        if let Some(fix) = send {
            self.send(fix, until);
        }
    }

    fn send(&self, fix: Fix, until: Millis) {
        // A newer position follows soon if this one cannot be kept.
        let _ = self.0.chat.share_place(fix, self.0.device.battery(), until);
    }

    /// What time alone does; `false` when the sharing is over.
    fn tick(&self) -> bool {
        // A closed vault: nothing can be said any more.
        if self.0.chat.store().meta("") == Err(Fault::Locked) {
            self.off();
            return false;
        }
        let (again, until) = {
            let mut s = lock(&self.0.state);
            if s.until == 0 {
                return false;
            }
            if self.0.clock.now() >= s.until {
                drop(s);
                self.stop();
                return false;
            }
            (s.rules.beat(self.0.clock.uptime()), s.until)
        };
        if let Some(fix) = again {
            self.send(fix, until);
        }
        true
    }

    /// Ends the watching; `true` if it was on.
    fn off(&self) -> bool {
        let (was, watch) = {
            let mut s = lock(&self.0.state);
            (std::mem::take(&mut s.until) > 0, s.watch.take())
        };
        drop(watch);
        if was {
            self.0.device.clear(Alert::Sharing { until: 0 });
        }
        was
    }

    fn stop(&self) {
        if self.off() {
            // Waits behind any position, so their device ends up forgetting it.
            let _ = self.0.chat.stop_place();
        }
    }
}

fn beat(weak: Weak<Inner>) {
    loop {
        std::thread::sleep(Duration::from_secs(1));
        if !weak.upgrade().is_some_and(|i| Share(i).tick()) {
            return;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::{self, FakeDevice, FakeLocation, ManualClock, MemoryChat, MemoryStore};
    use crate::api::{OutKind, Store};

    fn fix(lat: f64) -> Fix {
        Fix { at: 0, lat, lon: 10.0, accuracy: 5.0 }
    }

    #[test]
    fn small_quick_moves_are_skipped_and_standing_still_is_said_each_minute() {
        let mut r = Rules::default();
        assert_eq!(r.beat(1_000_000), None);
        assert!(r.moved(fix(1.0), 0).is_some());
        // About 1 metre, 4.9 s later: skipped. The same after 5 s, or far at once: sent.
        assert!(r.moved(fix(1.000_01), 4_999).is_none());
        assert!(r.moved(fix(1.001), 4_999).is_some());
        assert!(r.moved(fix(1.001_01), 9_999).is_some());
        assert_eq!(r.beat(69_998), None);
        assert_eq!(r.beat(69_999), Some(fix(1.001_01)));
        assert_eq!(r.beat(70_000), None);
    }

    struct Rig {
        parts: Parts,
        clock: Arc<ManualClock>,
        at: Arc<FakeLocation>,
        device: Arc<FakeDevice>,
        store: Arc<MemoryStore>,
        chat: Arc<dyn Chat>,
    }

    fn rig() -> Rig {
        let mut parts = fakes::parts(std::env::temp_dir());
        let (clock, at, device) = (Arc::new(ManualClock::new(1000)), Arc::new(FakeLocation::default()), Arc::new(FakeDevice::default()));
        (parts.clock, parts.location, parts.device) = (clock.clone(), at.clone(), device.clone());
        let store = Arc::new(MemoryStore::default());
        let chat: Arc<dyn Chat> = Arc::new(MemoryChat::with_contact(store.clone(), clock.clone(), "Ann"));
        Rig { parts, clock, at, device, store, chat }
    }

    impl Rig {
        fn waiting(&self) -> usize {
            self.store.outbox().unwrap().iter().filter(|o| o.kind == OutKind::Place).count()
        }
        fn clear(&self) {
            self.store.commit(vec![crate::api::Change::ClearOutbox]).unwrap();
        }
    }

    #[test]
    fn it_sends_until_the_time_is_up_and_then_says_stop() {
        let r = rig();
        r.at.go(fix(1.0));
        let s = Share::start(&r.parts, r.chat.clone(), CHOICES[0].1).unwrap();
        assert_eq!((s.until(), r.waiting()), (901_000, 1));
        assert_eq!(*lock(&r.device.shown), [Alert::Sharing { until: 901_000 }]);
        r.clear();
        r.at.go(fix(2.0));
        assert_eq!(r.waiting(), 1);
        r.clear();
        r.clock.pass(AGAIN_MS);
        assert!(s.tick());
        assert_eq!(r.waiting(), 1);
        r.clear();
        r.clock.pass(CHOICES[0].1);
        assert!(!s.tick());
        // The stop message, and no position after it.
        assert_eq!((s.until(), r.waiting()), (0, 1));
        assert!(lock(&r.device.shown).is_empty());
        r.clear();
        r.at.go(fix(3.0));
        assert_eq!(r.waiting(), 0);
    }

    #[test]
    fn closing_the_vault_ends_it() {
        let r = rig();
        let s = Share::start(&r.parts, r.chat.clone(), AFTER_SOS_MS).unwrap();
        r.store.close();
        assert!(!s.tick());
        assert_eq!(s.until(), 0);
    }

    #[test]
    fn it_needs_a_contact_and_a_position() {
        let mut r = rig();
        let alone: Arc<dyn Chat> = Arc::new(MemoryChat::new(Arc::new(MemoryStore::default()), r.clock.clone()));
        assert!(Share::start(&r.parts, alone, 1000).is_err());
        r.parts.location = Arc::new(crate::platform::phone::Whereabouts);
        assert!(matches!(Share::start(&r.parts, r.chat.clone(), 1000), Err(Fault::Missing(_))));
        assert_eq!(r.waiting(), 0);
    }
}
