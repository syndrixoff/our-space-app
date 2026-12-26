//! The SOS button (two taps, so that a pocket cannot send it), its 5 second countdown to the
//! dialler, and the number for the SMS backup. The emergency number itself is set in Settings.

use std::cell::Cell;
use std::rc::{Rc, Weak};
use std::time::Duration;

use min_ui::prelude::*;

use crate::api::{meta, Change, Fault, Permit, Status, Store, Uid};
use crate::map::{clean_number, share, EMERGENCY};
use crate::pet::whims;
use crate::theme;
use crate::ui::{Page, Sol};

/// Min tells an app of no press and release, so a hold cannot be measured. A second tap within this
/// long sends.
const ARMED_MS: i64 = 4_000;
/// Time to cancel before the dialler opens.
const COUNT_MS: i64 = 5_000;

/// What runs on a clock. All times are uptimes.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
struct Timing {
    armed_until: Option<i64>,
    dial_at: Option<i64>,
}

impl Timing {
    /// A tap on the SOS button; `true` when it sends.
    fn tap(&mut self, up: i64) -> bool {
        if self.armed_until.take().is_some_and(|until| up < until) {
            return true;
        }
        self.armed_until = Some(up + ARMED_MS);
        false
    }
    /// Whole seconds until the dialler opens.
    fn left(&self, up: i64) -> Option<i64> {
        self.dial_at.map(|at| (at - up + 999).max(0) / 1000)
    }
    /// Time passes; `true` once, when the dialler is to open.
    fn pass(&mut self, up: i64) -> bool {
        self.armed_until = self.armed_until.filter(|until| up < *until);
        let due = self.dial_at.is_some_and(|at| up >= at);
        if due {
            self.dial_at = None;
        }
        due
    }
    fn idle(&self) -> bool {
        self.armed_until.is_none() && self.dial_at.is_none()
    }
}

#[derive(Default)]
struct State {
    timing: Signal<Timing>,
    /// The SOS message of this unlock.
    sent: Signal<Option<Uid>>,
    /// Why it could not be queued.
    failed: Signal<Option<String>>,
    note: Signal<Option<String>>,
    ticking: Cell<bool>,
    sms_open: Signal<bool>,
    sms: Signal<String>,
}

/// Dropped by a lock, which so also stops a countdown: the button to cancel it is gone then.
pub struct Sos(Rc<State>);

/// What the button does, as far as this device can.
fn explain(name: &str, number: &str, place: Permit) -> String {
    let start = if place == Permit::Absent {
        format!("SOS alerts {name}, without your place: this device cannot find it.")
    } else {
        format!("SOS sends {name} your place for one hour.")
    };
    format!("{start} Then it opens the dialler with {number}. In real danger, call {number} first.")
}

fn saved(sol: &Sol, key: &str) -> Option<String> {
    sol.store().ok()?.meta(key).ok()?
}

fn number(sol: &Sol) -> String {
    saved(sol, meta::EMERGENCY_NUMBER).unwrap_or_else(|| EMERGENCY.into())
}

impl State {
    fn tap(self: &Rc<Self>, sol: &Sol) {
        let mut timing = self.timing.get();
        let send = timing.tap(sol.parts.clock.uptime());
        self.timing.set(timing);
        if send {
            self.send(sol);
        }
        self.tick(sol);
    }

    /// The alert first; whatever else follows must not hold it up.
    fn send(&self, sol: &Sol) {
        let sent = sol.chat().and_then(|c| c.sos(sol.parts.location.last()));
        self.note.set(None);
        match sent {
            Ok(uid) => {
                self.sent.set(Some(uid));
                self.failed.set(None);
                share_after(sol, self.note.sender());
            }
            Err(e) => {
                let why = if e == Fault::NotPaired { "Pair with your contact first.".into() } else { e.to_string() };
                self.sent.set(None);
                self.failed.set(Some(format!("Couldn't send the SOS. {why} In danger, call {}.", number(sol))));
            }
        }
        // Whether or not the message could be kept: in danger the call matters most.
        let up = sol.parts.clock.uptime();
        self.timing.update(|t| t.dial_at = Some(up + COUNT_MS));
        // Last: the pet is the least of it.
        if self.sent.get().is_some() {
            whims::sos_happened(&*sol.parts.clock);
        }
    }

    fn dial(&self, sol: &Sol) {
        let number = number(sol);
        self.note.set(Some(match sol.parts.device.dial(&number) {
            Ok(()) => format!("The dialler is open with {number}. Press call there."),
            Err(_) => format!("This device cannot make phone calls. In danger, call {number} from a phone."),
        }));
    }

    fn cancel(&self) {
        self.timing.update(|t| t.dial_at = None);
    }

    fn step(&self, sol: &Sol) {
        let up = sol.parts.clock.uptime();
        let mut timing = self.timing.get();
        let due = timing.pass(up);
        let before = self.timing.get().left(up);
        // Every step redraws, so that the seconds count down.
        self.timing.set(timing);
        if due {
            self.dial(sol);
        } else if let Some(left) = before.filter(|_| sol.page() != Page::Map) {
            toast(format!("Calling {} in {left} s. Open Map to cancel.", number(sol)));
        }
    }

    /// Looks at the clock five times a second while something counts.
    fn tick(self: &Rc<Self>, sol: &Sol) {
        if self.timing.get().idle() || self.ticking.replace(true) {
            return;
        }
        next(Rc::downgrade(self), sol.clone());
    }

    fn save_sms(&self, sol: &Sol) {
        let kept = sol.store().map_err(|e| e.to_string()).and_then(|s| keep_number(&*s, &self.sms.get()));
        self.note.set(kept.as_ref().err().cloned());
        if matches!(kept, Ok(Some(_))) && sol.parts.device.sms() == Permit::Ask {
            let note = self.note.sender();
            sol.parts.device.ask_sms(Box::new(move |yes| {
                if !yes {
                    note.send(Some("SMS is off for this app, so an SOS can't also go by SMS.".into()));
                }
            }));
        }
        self.sms_open.set(false);
    }
}

/// Keeps the number for the SMS backup; an empty text removes it. A text that is no number changes
/// nothing.
fn keep_number(store: &dyn Store, typed: &str) -> Result<Option<String>, String> {
    let number = clean_number(typed, false);
    if number.is_none() && !typed.trim().is_empty() {
        return Err("That doesn't look like a phone number.".into());
    }
    store.commit(vec![Change::SetMeta(meta::SOS_NUMBER.into(), number.clone())]).map_err(|e| e.to_string())?;
    Ok(number)
}

fn next(state: Weak<State>, sol: Sol) {
    background(
        || std::thread::sleep(Duration::from_millis(200)),
        move |()| {
            let Some(s) = state.upgrade() else { return };
            s.step(&sol);
            if s.timing.get().idle() {
                s.ticking.set(false);
            } else {
                next(Rc::downgrade(&s), sol);
            }
        },
    );
}

/// After the SOS went into the outbox: the place is shared for an hour, unless it already is longer.
fn share_after(sol: &Sol, note: min_ui::Sender<Option<String>>) {
    let Ok(chat) = sol.chat() else { return };
    let until = sol.parts.clock.now() + share::AFTER_SOS_MS;
    if share::current().is_some_and(|s| s.until() >= until) {
        return;
    }
    let parts = sol.parts.clone();
    let begin = move |yes: bool| {
        if !yes {
            note.send(Some("Location is off for this app, so your position can't be shared.".into()));
        } else if let Err(e) = share::begin(&parts, chat, share::AFTER_SOS_MS) {
            note.send(Some(e.to_string()));
        }
    };
    match sol.parts.location.permit() {
        Permit::Granted => begin(true),
        Permit::Ask => sol.parts.location.ask(Box::new(begin)),
        Permit::Denied => begin(false),
        Permit::Absent => {}
    }
}

impl Sos {
    pub fn new(_sol: &Sol) -> Self {
        Sos(Rc::default())
    }

    /// "Queued" until the message is delivered, never "sent" before that.
    pub fn view(&self, sol: &Sol) -> View {
        let p = theme::now();
        let s = &self.0;
        let number = number(sol);
        let paired = sol.chat().ok().map(|c| c.status()).filter(|s| s.contact.is_some());
        let name = paired.map_or_else(|| "your contact".into(), |s| s.name);
        let timing = s.timing.get();
        let red = |label: &str| button(label).bg(p.sos).color(p.on_sos);

        let action = match timing.left(sol.parts.clock.uptime()) {
            Some(left) => {
                let s = s.clone();
                col((heading(format!("Calling {number} in {left} s")).color(p.danger), button("Cancel the call").on_click(move || s.cancel()))).gap(8.0)
            }
            None => {
                let label = if timing.armed_until.is_some() { "Tap again to send SOS" } else { "SOS" };
                let (s, sol) = (s.clone(), sol.clone());
                red(label).height(62.0).on_click(move || s.tap(&sol))
            }
        };
        let status = s.sent.get().map(|uid| {
            let delivered = sol.store().ok().and_then(|st| st.message(&uid).ok().flatten()).is_some_and(|m| m.status >= Some(Status::Delivered));
            if delivered {
                text(format!("SOS delivered to {name}.")).color(p.good)
            } else {
                text(format!("SOS queued. It has not reached {name} yet, and goes as soon as it can.")).color(p.warn)
            }
        });
        let (dialler, at) = (s.clone(), sol.clone());
        let call = button(format!("Call {number}")).on_click(move || dialler.dial(&at));

        let (sms, saved_sms) = (s.clone(), saved(sol, meta::SOS_NUMBER));
        let sms_line = if sol.parts.device.sms() == Permit::Absent {
            col(text("This device cannot send an SMS, so there is no SMS backup for SOS.").muted())
        } else {
            let (line, label) = match &saved_sms {
                Some(n) => (format!("If the internet is slow, SOS also goes by SMS to {n}."), "Change SMS number"),
                None => ("SOS has no SMS backup yet, for when the internet is slow.".into(), "Add SMS backup"),
            };
            col((
                text(line).muted(),
                button(label).ghost().on_click(move || {
                    sms.sms.set(saved_sms.clone().unwrap_or_default());
                    sms.sms_open.set(true);
                }),
            ))
        };
        card((
            heading("SOS"),
            action,
            s.failed.get().map(|w| text(w).color(p.danger)),
            status,
            s.note.get().map(|w| text(w).color(p.danger)),
            call,
            text(explain(&name, &number, sol.parts.location.permit())).muted(),
            sms_line,
            self.sms_dialog(sol, saved(sol, meta::SOS_NUMBER).is_some()),
        ))
        .gap(10.0)
    }

    fn sms_dialog(&self, sol: &Sol, has: bool) -> View {
        let s = &self.0;
        let (save, at, cancel) = (s.clone(), sol.clone(), s.clone());
        let remove = has.then(|| {
            let (s, sol) = (s.clone(), sol.clone());
            button("Remove").danger().on_click(move || {
                s.sms.set(String::new());
                s.save_sms(&sol);
            })
        });
        dialog(&s.sms_open, (
            heading("SMS backup for SOS"),
            text("If your SOS hasn't arrived over the internet within 15 seconds, it also goes as a plain SMS with your location to this number. The phone company can read that SMS."),
            input(&s.sms, "Your contact's phone number, e.g. +91 98765 43210"),
            button("Save").primary().on_click(move || save.save_sms(&at)),
            remove,
            button("Cancel").ghost().on_click(move || cancel.sms_open.set(false)),
        ))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::{self, FakeDevice, ManualClock, MemoryStore};
    use std::sync::Arc;

    #[test]
    fn one_tap_only_arms_and_the_second_sends() {
        let mut t = Timing::default();
        assert!(!t.tap(0));
        assert!(t.tap(3_999));
        assert!(!t.tap(4_000));
        assert!(!t.tap(8_000), "too late: armed again");
        t.pass(12_000);
        assert!(t.idle());
    }

    #[test]
    fn the_dialler_opens_once_after_five_seconds() {
        let mut t = Timing { dial_at: Some(COUNT_MS), ..Timing::default() };
        assert_eq!(t.left(0), Some(5));
        assert_eq!(t.left(4_001), Some(1));
        assert!(!t.pass(4_999));
        assert!(t.pass(5_000));
        assert!(!t.pass(6_000) && t.idle());
    }

    fn rig(name: &str) -> (Sol, Arc<ManualClock>, Arc<FakeDevice>, std::path::PathBuf) {
        let dir = crate::files::test_folder(name);
        let mut parts = fakes::parts(dir.clone());
        let (clock, device) = (Arc::new(ManualClock::new(1_000)), Arc::new(FakeDevice::default()));
        (parts.clock, parts.device) = (clock.clone(), device.clone());
        (Sol::new(parts), clock, device, dir)
    }

    #[test]
    fn an_sos_that_cannot_be_kept_still_counts_down_to_the_emergency_number() {
        let (sol, clock, device, dir) = rig("sos-alone");
        let s = Sos::new(&sol).0;
        s.tap(&sol);
        assert!(s.failed.get().is_none());
        s.tap(&sol);
        assert!(s.failed.get().unwrap().starts_with("Couldn't send the SOS."));
        clock.pass(4_999);
        s.step(&sol);
        assert!(device.dialled.lock().unwrap().is_empty());
        clock.pass(1);
        s.step(&sol);
        clock.pass(5_000);
        s.step(&sol);
        assert_eq!(*device.dialled.lock().unwrap(), ["112"]);
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn no_place_is_promised_where_there_is_none() {
        assert!(explain("Sam", "112", Permit::Absent).contains("without your place"));
        assert!(explain("Sam", "112", Permit::Ask).contains("your place for one hour"));
    }

    #[test]
    fn a_cancelled_countdown_dials_nothing() {
        let (sol, clock, device, dir) = rig("sos-cancel");
        let s = Sos::new(&sol).0;
        s.tap(&sol);
        s.tap(&sol);
        s.cancel();
        clock.pass(10_000);
        s.step(&sol);
        assert!(device.dialled.lock().unwrap().is_empty());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn the_sms_number_is_cleaned_kept_and_removed() {
        let store = MemoryStore::default();
        let kept = || store.meta(meta::SOS_NUMBER).unwrap();
        assert_eq!(keep_number(&store, " +91 98765-43210 "), Ok(Some("+919876543210".into())));
        // A bad new number leaves the old one.
        assert!(keep_number(&store, "call me").is_err());
        assert_eq!(kept().as_deref(), Some("+919876543210"));
        assert_eq!(keep_number(&store, "  "), Ok(None));
        assert_eq!(kept(), None);
    }
}
