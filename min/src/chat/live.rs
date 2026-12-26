//! Online, typing and seen: only the newest state counts, and only if both people share it.

use crate::chat::wire::{Live, Ping};

/// Key in `Prefs`; "0" switches it off for both directions.
pub const KEY: &str = "live";

/// How long a sign of life counts, in milliseconds.
pub const ONLINE_FOR: i64 = 150_000;
pub const TYPING_FOR: i64 = 6_000;
/// While someone types it is said again this often.
pub const TYPING_AGAIN: i64 = 3_000;

/// Both sides' signals. All times are `Clock::uptime`.
#[derive(Default)]
pub struct LiveSignals {
    active: bool,
    /// Last key press.
    typed: Option<i64>,
    seen: Option<String>,
    /// What the last ping said, and when.
    said: Option<(Ping, i64)>,
    their_active: bool,
    their_typing: Option<i64>,
    heard: i64,
    their_seen: Option<String>,
}

impl LiveSignals {
    /// The chat is on screen, or not any more.
    pub fn set_active(&mut self, on: bool) {
        self.active = on;
        if !on {
            self.typed = None;
        }
    }
    pub fn set_typing(&mut self, on: bool, now: i64) {
        self.typed = on.then_some(now);
    }
    /// Their newest message that was on screen. Counts only while the chat is.
    pub fn set_seen(&mut self, uid: &str) {
        if self.active {
            self.seen = Some(uid.to_string());
        }
    }
    /// The ping to send now if something changed since the last one, or a typing sign is due.
    /// Without `share` it only says what this version can do.
    pub fn next(&mut self, share: bool, now: i64) -> Option<Ping> {
        if !share {
            self.forget_theirs();
        }
        let ping = Ping { can_vanish: true, live: share.then(|| self.mine(now)) };
        let due = match &self.said {
            None => true,
            Some((said, at)) => *said != ping || ping.live.as_ref().is_some_and(|l| l.typing) && now - at >= TYPING_AGAIN,
        };
        due.then(|| {
            self.said = Some((ping.clone(), now));
            ping
        })
    }
    /// A ping came in. Gives the message they have seen, if that is new.
    pub fn heard(&mut self, ping: &Ping, share: bool, now: i64) -> Option<String> {
        if !share {
            self.forget_theirs();
            return None;
        }
        let live = ping.live.clone().unwrap_or_default();
        self.heard = now;
        self.their_active = live.active;
        self.their_typing = live.typing.then_some(now);
        let seen = live.seen.filter(|s| self.their_seen.as_ref() != Some(s))?;
        self.their_seen = Some(seen.clone());
        Some(seen)
    }
    fn forget_theirs(&mut self) {
        self.their_active = false;
        self.their_typing = None;
        self.their_seen = None;
    }
    pub fn online(&self, now: i64) -> bool {
        self.their_active && now - self.heard < ONLINE_FOR
    }
    pub fn typing(&self, now: i64) -> bool {
        self.their_typing.is_some_and(|at| now - at < TYPING_FOR)
    }
    /// What we say of ourselves now.
    pub fn mine(&self, now: i64) -> Live {
        Live { active: self.active, typing: self.typed.is_some_and(|at| now - at < TYPING_FOR), seen: self.seen.clone() }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ping(active: bool, typing: bool, seen: Option<&str>) -> Ping {
        Ping { can_vanish: true, live: Some(Live { active, typing, seen: seen.map(str::to_string) }) }
    }

    #[test]
    fn a_ping_goes_only_when_something_changed() {
        let mut l = LiveSignals::default();
        assert!(l.next(true, 0).is_some());
        assert_eq!(l.next(true, 1_000), None);
        l.set_active(true);
        assert_eq!(l.next(true, 2_000), Some(ping(true, false, None)));
        l.set_seen("m1");
        assert_eq!(l.next(true, 2_500), Some(ping(true, false, Some("m1"))));
        l.set_seen("m1");
        assert_eq!(l.next(true, 2_600), None);
    }

    #[test]
    fn typing_is_said_again_every_three_seconds_and_ends_after_six() {
        let mut l = LiveSignals::default();
        l.set_active(true);
        l.set_typing(true, 0);
        assert!(l.next(true, 0).unwrap().live.unwrap().typing);
        for t in [500, 1_000, 2_999] {
            l.set_typing(true, t);
            assert_eq!(l.next(true, t), None);
        }
        assert!(l.next(true, 3_000).is_some());
        assert!(l.mine(8_998).typing);
        assert!(!l.mine(8_999).typing);
        assert_eq!(l.next(true, 9_000), Some(ping(true, false, None)));
        l.set_typing(true, 10_000);
        l.next(true, 10_000);
        l.set_typing(false, 10_100);
        assert_eq!(l.next(true, 10_100), Some(ping(true, false, None)));
    }

    #[test]
    fn leaving_stops_typing_and_seeing() {
        let mut l = LiveSignals::default();
        l.set_seen("never on screen");
        assert_eq!(l.mine(0).seen, None);
        l.set_active(true);
        l.set_typing(true, 0);
        l.set_active(false);
        l.set_seen("m2");
        assert_eq!(l.mine(1), Live::default());
    }

    #[test]
    fn theirs_run_out() {
        let mut l = LiveSignals::default();
        assert_eq!(l.heard(&ping(true, true, Some("m1")), true, 0), Some("m1".into()));
        assert!(l.online(ONLINE_FOR - 1) && !l.online(ONLINE_FOR));
        assert!(l.typing(TYPING_FOR - 1) && !l.typing(TYPING_FOR));
        assert_eq!(l.heard(&ping(true, false, Some("m1")), true, 10), None);
        assert!(!l.typing(11));
        l.heard(&ping(false, false, None), true, 20);
        assert!(!l.online(21));
    }

    #[test]
    fn without_sharing_nothing_goes_out_and_nothing_is_taken() {
        let mut l = LiveSignals::default();
        l.set_active(true);
        l.set_typing(true, 0);
        assert_eq!(l.next(false, 0), Some(Ping { can_vanish: true, live: None }));
        assert_eq!(l.next(false, 9_000), None);
        assert_eq!(l.heard(&ping(true, true, Some("m")), false, 0), None);
        assert!(!l.online(1) && !l.typing(1));
        l.heard(&ping(true, true, None), true, 0);
        l.next(false, 1);
        assert!(!l.online(2) && !l.typing(2));
    }
}
