//! The call screen: ringing, talking, delay, mute, speaker, hang up. Back does nothing here.

use std::cell::Cell;
use std::rc::{Rc, Weak};
use std::sync::Arc;
use std::time::Duration;

use min_ui::prelude::*;

use crate::ui::signal::Signal;

use crate::api::{CallEnd, CallState, Millis, Permit};
use crate::call::state::Calls;
use crate::theme::{self, Palette};
use crate::ui::Sol;

/// Only phones have an ear piece to switch from.
const PHONE: bool = cfg!(target_os = "android");

pub struct CallPage {
    note: Signal<Option<String>>,
    beat: Signal<()>,
    ticking: Rc<Cell<bool>>,
}

/// "2:05".
fn length(ms: Millis) -> String {
    let s = ms.max(0) / 1000;
    format!("{}:{:02}", s / 60, s % 60)
}

fn says(state: CallState, name: &str, now: Millis) -> String {
    match state {
        CallState::Idle => String::new(),
        CallState::Calling => "Calling…".into(),
        CallState::Ringing => "Incoming call".into(),
        CallState::Connecting => "Connecting securely…".into(),
        CallState::Active { since, .. } => length(now - since),
        CallState::Ended(end) => match end {
            CallEnd::HungUp => "Call ended".into(),
            CallEnd::Declined => "Declined".into(),
            CallEnd::TheyDeclined => format!("{name} can't talk right now"),
            CallEnd::Busy => format!("{name} is on another call"),
            CallEnd::NoAnswer => "No answer".into(),
            CallEnd::Missed => "Missed call".into(),
            CallEnd::Unreachable => format!("Couldn't reach {name}"),
            CallEnd::Failed => "The connection failed".into(),
        },
    }
}

/// How far behind the voice is heard, with its colour: easy, a little patience, hard.
fn delay(rtt_ms: u32, direct: bool, p: &Palette) -> (String, Color) {
    let s = (rtt_ms / 2 + 80) as f32 / 1000.0;
    let colour = if s < 0.8 {
        p.good
    } else if s < 1.5 {
        p.warn
    } else {
        p.danger
    };
    (format!("Delay about {s:.1} s · {}", if direct { "direct" } else { "via Tor" }), colour)
}

/// The contact's initial, with rings going out while it rings and a slow glow while talking.
fn face(state: CallState, initial: String, uptime: i64, calm: bool) -> View {
    let p = theme::now();
    let phase = if calm { 0.0 } else { (uptime % 2400) as f32 / 2400.0 };
    canvas(move |c| {
        let (x, y) = (c.width / 2.0, c.height / 2.0);
        let soft = |a: f32| p.base.lerp(p.accent, a);
        match state {
            CallState::Ringing | CallState::Calling | CallState::Connecting => {
                for i in (0..3).rev() {
                    let t = (phase + i as f32 / 3.0) % 1.0;
                    let r = 62.0 + t * 40.0;
                    c.stroke(&format!("M{} {y}a{r} {r} 0 1 0 {d} 0a{r} {r} 0 1 0 -{d} 0", x - r, d = 2.0 * r), 2.0, soft((1.0 - t) * 0.6));
                }
            }
            CallState::Active { .. } => c.circle(x, y, 80.0 + 6.0 * (phase * std::f32::consts::TAU).sin(), soft(0.18)),
            _ => {}
        }
        c.circle(x, y, 60.0, p.accent);
        c.text(x - 16.0, y - 32.0, 48.0, p.on_accent, initial.clone());
    })
    .height(210.0)
}

/// Accepting asks for the microphone first; without it nothing starts.
fn accept(sol: &Sol, calls: Arc<Calls>, note: &Signal<Option<String>>) {
    let note = note.sender();
    let go = move |yes: bool| {
        let result = if yes { calls.accept().map_err(|e| e.to_string()) } else { Err("Sol was not given the microphone.".into()) };
        note.send(result.err());
    };
    match sol.parts.audio.permit() {
        Permit::Ask => sol.parts.audio.ask(Box::new(go)),
        // `accept` says what is wrong with the others.
        _ => go(true),
    }
}

fn next(ticking: Weak<Cell<bool>>, sol: Sol, beat: Signal<()>) {
    background(
        || std::thread::sleep(Duration::from_millis(200)),
        move |()| {
            let Some(t) = ticking.upgrade() else { return };
            if sol.call.get() == CallState::Idle {
                t.set(false);
                return;
            }
            beat.set(());
            next(Rc::downgrade(&t), sol, beat);
        },
    );
}

impl CallPage {
    pub fn new(_sol: &Sol) -> Self {
        CallPage { note: Signal::new(None), beat: Signal::new(()), ticking: Rc::default() }
    }

    pub fn view(&self, sol: &Sol) -> View {
        let p = theme::now();
        let state = sol.call.get();
        if state != CallState::Idle && !self.ticking.replace(true) {
            next(Rc::downgrade(&self.ticking), sol.clone(), self.beat.clone());
        }
        let name = sol.chat().map_or_else(|_| "Your contact".into(), |c| c.status().name);
        let calls = sol.session.calls().ok();
        let on = |label: &str, f: fn(&Calls)| {
            let calls = calls.clone();
            button(label).height(56.0).on_click(move || {
                if let Some(c) = &calls {
                    f(c)
                }
            })
        };
        let buttons: Vec<View> = match state {
            CallState::Ringing => {
                let (sol, calls, note) = (sol.clone(), calls.clone(), self.note.clone());
                let yes = button("Accept").height(56.0).bg(p.answer).color(p.on_answer).on_click(move || {
                    if let Some(c) = &calls {
                        accept(&sol, c.clone(), &note)
                    }
                });
                vec![on("Decline", Calls::decline).bg(p.sos).color(p.on_sos), yes]
            }
            CallState::Active { muted, speaker, .. } => {
                let mute = if muted { on("Unmute", |c| c.set_muted(false)).primary() } else { on("Mute", |c| c.set_muted(true)) };
                let mut all = vec![mute, on("Hang up", Calls::hang_up).bg(p.sos).color(p.on_sos)];
                if PHONE {
                    all.push(if speaker { on("Earpiece", |c| c.set_speaker(false)).primary() } else { on("Speaker", |c| c.set_speaker(true)) });
                }
                all
            }
            CallState::Calling | CallState::Connecting => vec![on("Cancel", Calls::hang_up).bg(p.sos).color(p.on_sos)],
            CallState::Idle | CallState::Ended(_) => vec![],
        };
        let chip = match state {
            CallState::Active { rtt_ms: rtt @ 1.., direct, .. } => {
                let (words, colour) = delay(rtt, direct, &p);
                Some(text(words).color(colour).center())
            }
            _ => None,
        };
        let privacy = if matches!(state, CallState::Active { direct: true, .. }) { "End-to-end encrypted, phone to phone" } else { "End-to-end encrypted over Tor" };
        let initial = name.chars().next().map_or_else(|| "?".into(), |c| c.to_uppercase().collect());
        col((
            spacer(),
            face(state, initial, sol.parts.clock.uptime(), sol.parts.device.calm()),
            title(name.clone()).center(),
            text(says(state, &name, sol.parts.clock.now())).muted().center(),
            chip,
            text(privacy).muted().center(),
            self.note.get().map(|w| text(w).color(p.danger).center()),
            spacer(),
            row(buttons).gap(12.0).justify(Justify::Center),
        ))
        .gap(12.0)
        .padding(24.0)
        .max_width(640.0)
        .grow()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::theme::Look;

    #[test]
    fn the_screen_says_where_the_call_is() {
        let active = CallState::Active { since: 1_000, muted: false, speaker: false, rtt_ms: 0, direct: false };
        assert_eq!(says(active, "Ann", 126_999), "2:05");
        assert_eq!(says(CallState::Ended(CallEnd::Busy), "Ann", 0), "Ann is on another call");
        assert_eq!(says(CallState::Ended(CallEnd::Unreachable), "Ann", 0), "Couldn't reach Ann");
    }

    #[test]
    fn the_delay_turns_amber_at_0_8_and_red_at_1_5_seconds() {
        let p = theme::palette(Look::default());
        assert_eq!(delay(1438, false, &p), ("Delay about 0.8 s · via Tor".into(), p.good));
        assert_eq!(delay(1440, true, &p).1, p.warn);
        assert_eq!(delay(2838, false, &p).1, p.warn);
        assert_eq!(delay(2840, false, &p).1, p.danger);
    }
}
