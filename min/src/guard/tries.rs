//! Counting wrong codes and passphrases, and making guessing slow.

use std::sync::{Arc, Mutex, MutexGuard};

use crate::api::Clock;
use crate::files::Prefs;

/// Wrong secret codes in a row, since the app started.
#[derive(Default)]
pub struct WrongCodes(u32);

impl WrongCodes {
    pub const LIMIT: u32 = 5;
    /// How many more wrong ones until the full lock.
    pub fn left(&self) -> u32 {
        Self::LIMIT - self.0
    }
    /// True at the fifth wrong one in a row; the count then begins again. A right one clears it.
    pub fn record(&mut self, right: bool) -> bool {
        self.0 = if right { 0 } else { self.0 + 1 };
        let full = self.0 == Self::LIMIT;
        if full {
            self.0 = 0;
        }
        full
    }
}

/// Notices someone who guesses: three wrong codes or passphrases in a row within ten minutes.
#[derive(Default)]
pub struct PeekWatch {
    wrong: Vec<i64>,
    quiet_until: Option<i64>,
}

impl PeekWatch {
    pub const LIMIT: usize = 3;
    pub const WINDOW: i64 = 10 * 60_000;
    /// `now` is `Clock::uptime`. True once at the third wrong one, then quiet for ten minutes.
    pub fn record(&mut self, right: bool, now: i64) -> bool {
        if right {
            self.wrong.clear();
            return false;
        }
        self.wrong.retain(|t| now - t <= Self::WINDOW);
        self.wrong.push(now);
        if self.wrong.len() < Self::LIMIT {
            return false;
        }
        self.wrong.clear();
        let quiet = self.quiet_until.is_some_and(|t| now < t);
        if !quiet {
            self.quiet_until = Some(now + Self::WINDOW);
        }
        !quiet
    }
}

/// Key in `Prefs`: the count, the uptime of the last wrong one and the boot it was in.
const KEY: &str = "throttle";

#[derive(Clone, Default)]
struct Wrong {
    failures: u32,
    at: i64,
    boot: String,
}

impl Wrong {
    fn read(text: &str) -> Option<Wrong> {
        let mut parts = text.splitn(3, ' ');
        Some(Wrong { failures: parts.next()?.parse().ok()?, at: parts.next()?.parse().ok()?, boot: parts.next()?.into() })
    }
}

/// Waiting time after wrong passphrases. It outlives a restart of the app and of the device, and
/// setting the clock does not shorten it. Shared by unlocking and by changing the passphrase.
pub struct Throttle {
    prefs: Arc<Prefs>,
    clock: Arc<dyn Clock>,
    /// The count of this run, so that a disk that cannot be written does not let guessing go free.
    now: Mutex<Option<Wrong>>,
}

impl Throttle {
    pub fn new(prefs: Arc<Prefs>, clock: Arc<dyn Clock>) -> Self {
        Throttle { prefs, clock, now: Mutex::new(None) }
    }
    /// Seconds to wait after this many wrong ones in a row: 0, 0, 0, 1, 2, 4 ... at most 300.
    pub fn wait_for(failures: u32) -> u32 {
        if failures < 3 { 0 } else { (1u32 << (failures - 3).min(9)).min(300) }
    }
    fn state(&self) -> MutexGuard<'_, Option<Wrong>> {
        let mut now = self.now.lock().unwrap_or_else(|e| e.into_inner());
        if now.is_none() {
            *now = Some(self.prefs.get(KEY).and_then(|t| Wrong::read(&t)).unwrap_or_default());
        }
        now
    }
    /// Seconds still to wait, rounded up. Look before each check: a try during the wait is not
    /// checked and not counted.
    pub fn seconds_left(&self) -> u32 {
        let state = self.state();
        let wrong = state.as_ref().expect("read above");
        let wait = i64::from(Self::wait_for(wrong.failures)) * 1000;
        if wait == 0 {
            return 0;
        }
        let up = self.clock.uptime();
        // Since the wrong try, or since the start of the device when it was restarted after it.
        let waited = if wrong.boot == self.clock.boot() && up >= wrong.at { up - wrong.at } else { up };
        ((wait - waited.max(0) + 999) / 1000).max(0) as u32
    }
    /// Counts a wrong one (on the disk when it returns) and gives the seconds to wait now.
    pub fn failed(&self) -> u32 {
        let mut state = self.state();
        let wrong = state.as_mut().expect("read above");
        *wrong = Wrong { failures: wrong.failures.saturating_add(1), at: self.clock.uptime(), boot: self.clock.boot() };
        let _ = self.prefs.set(KEY, Some(&format!("{} {} {}", wrong.failures, wrong.at, wrong.boot)));
        Self::wait_for(wrong.failures)
    }
    /// The passphrase was right.
    pub fn reset(&self) {
        *self.now.lock().unwrap_or_else(|e| e.into_inner()) = Some(Wrong::default());
        let _ = self.prefs.set(KEY, None);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::ManualClock;
    use crate::files::test_folder;

    #[test]
    fn a_right_code_clears_the_count() {
        let mut w = WrongCodes::default();
        assert!((0..4).all(|_| !w.record(false)));
        assert!(!w.record(true));
        assert!((0..4).all(|_| !w.record(false)));
        assert!(w.record(false));
        assert!(!w.record(false));
    }

    #[test]
    fn three_wrong_in_a_row_is_someone_trying() {
        let now = 1_000_000;
        let mut watch = PeekWatch::default();
        assert!(!watch.record(false, now) && !watch.record(false, now + 1) && watch.record(false, now + 2));

        let mut watch = PeekWatch::default();
        watch.record(false, now);
        watch.record(false, now + 1);
        watch.record(true, now + 2);
        assert!(!watch.record(false, now + 3) && !watch.record(false, now + 4), "a right one starts again");

        let mut watch = PeekWatch::default();
        assert!((0..6).all(|i| !watch.record(false, now + i * 6 * 60_000)), "far apart");

        let mut watch = PeekWatch::default();
        assert_eq!((0..60).filter(|i| watch.record(false, now + i * 1000)).count(), 1, "one photo, not twenty");
        let later = now + 12 * 60_000;
        assert_eq!((0..3).filter(|i| watch.record(false, later + i)).count(), 1, "again after the quiet time");
    }

    fn throttle(name: &str) -> (Arc<Prefs>, Arc<ManualClock>, Throttle, std::path::PathBuf) {
        let dir = test_folder(name);
        let prefs = Arc::new(Prefs::open(dir.join("p.json")));
        let clock = Arc::new(ManualClock::new(1_767_225_600_000));
        (prefs.clone(), clock.clone(), Throttle::new(prefs, clock), dir)
    }

    #[test]
    fn three_wrong_tries_then_the_wait_doubles() {
        let (_, clock, t, dir) = throttle("throttle");
        assert_eq!((0..5).map(|_| t.failed()).collect::<Vec<_>>(), [0, 0, 1, 2, 4]);
        // The third and later: 1, 2, 4 seconds.
        assert_eq!(t.seconds_left(), 4);
        clock.pass(3_000);
        assert_eq!(t.seconds_left(), 1);
        clock.pass(999);
        assert_eq!(t.seconds_left(), 1, "rounded up");
        clock.pass(1);
        assert_eq!(t.seconds_left(), 0);
        (0..40).for_each(|_| {
            t.failed();
        });
        assert_eq!(t.seconds_left(), 300, "never more than five minutes");
        assert_eq!(Throttle::wait_for(u32::MAX), 300);
        t.reset();
        assert_eq!(t.seconds_left(), 0);
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn the_clock_does_nothing_and_a_restart_never_shortens_the_wait() {
        let (prefs, clock, t, dir) = throttle("restart-wait");
        (0..10).for_each(|_| {
            t.failed();
        });
        let wait = Throttle::wait_for(10);
        clock.set(0);
        assert_eq!(t.seconds_left(), wait);
        // The app starts again: the count is read from the disk.
        let again = Throttle::new(prefs.clone(), clock.clone());
        assert_eq!(again.seconds_left(), wait);
        clock.restart();
        clock.pass(5_000);
        assert_eq!(again.seconds_left(), wait - 5);
        clock.pass(i64::from(wait) * 1000);
        assert_eq!(again.seconds_left(), 0);
        again.reset();
        assert_eq!(Throttle::new(prefs.clone(), clock.clone()).seconds_left(), 0);
        prefs.set(KEY, Some("rubbish")).unwrap();
        assert_eq!(Throttle::new(prefs, clock).seconds_left(), 0);
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_disk_that_cannot_be_written_still_counts() {
        let dir = test_folder("throttle-disk");
        std::fs::create_dir_all(dir.join("p.json/in-the-way")).unwrap();
        let t = Throttle::new(Arc::new(Prefs::open(dir.join("p.json"))), Arc::new(ManualClock::new(0)));
        (0..4).for_each(|_| {
            t.failed();
        });
        assert_eq!(t.seconds_left(), 2);
        std::fs::remove_dir_all(dir).unwrap();
    }
}
