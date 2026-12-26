//! Who gets in: the secret code, counted wrong tries, and which screen may show.

pub mod putdown;
pub mod route;
pub mod secret;
pub mod tries;

use std::sync::{Arc, Mutex};

use crate::api::{Clock, Parts};
use crate::files::Prefs;
use crate::platform::peek;
use secret::SecretCode;
use tries::{PeekWatch, Throttle, WrongCodes};

/// Everything that decides about a try. One for the whole app; all calls may come from any thread.
pub struct Guard {
    pub code: SecretCode,
    /// Waiting time after wrong passphrases.
    pub throttle: Throttle,
    wrong: Mutex<WrongCodes>,
    peek: Mutex<PeekWatch>,
    prefs: Arc<Prefs>,
    clock: Arc<dyn Clock>,
}

/// What a try of the secret code led to.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Tried {
    pub right: bool,
    /// The fifth wrong one in a row: lock fully, and show nothing of it.
    pub lock_fully: bool,
    /// The third wrong one within ten minutes: someone is guessing.
    pub guessing: bool,
}

impl Guard {
    pub fn new(parts: &Parts, prefs: Arc<Prefs>) -> Self {
        Guard {
            code: SecretCode::new(parts.folder.join("settings.dat"), parts.sealer.clone()),
            throttle: Throttle::new(prefs.clone(), parts.clock.clone()),
            prefs,
            wrong: Mutex::default(),
            peek: Mutex::default(),
            clock: parts.clock.clone(),
        }
    }

    /// Checks a code and counts it, wherever it was typed. Slow: views use `Sol::try_code`.
    /// Text that has not the shape of a code is wrong and is not counted.
    pub fn try_code(&self, code: &str) -> Tried {
        if !secret::is_valid(code) {
            return Tried { right: false, lock_fully: false, guessing: false };
        }
        let right = self.code.matches(code);
        Tried { right, lock_fully: self.wrong.lock().unwrap_or_else(|e| e.into_inner()).record(right), guessing: self.tried(right) }
    }

    /// How many more wrong codes, typed anywhere, until Sol locks fully.
    pub fn tries_left(&self) -> u32 {
        self.wrong.lock().unwrap_or_else(|e| e.into_inner()).left()
    }

    /// Tells the peek watch about a passphrase (or code) that was right or wrong. True: someone is guessing.
    /// While the watch is switched off, wrong ones are not counted.
    pub fn tried(&self, right: bool) -> bool {
        if !right && self.prefs.get(peek::KEY).as_deref() != Some("1") {
            return false;
        }
        self.peek.lock().unwrap_or_else(|e| e.into_inner()).record(right, self.clock.uptime())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn five_wrong_codes_lock_fully_and_the_third_is_noticed() {
        let dir = crate::files::test_folder("guard");
        let prefs = Arc::new(Prefs::open(dir.join("p.json")));
        let guard = Guard::new(&crate::api::fakes::parts(dir.clone()), prefs.clone());
        guard.code.set("482913").unwrap();
        assert!((0..4).all(|_| !guard.tried(false)), "not counted while the watch is off");
        prefs.set(peek::KEY, Some("1")).unwrap();
        assert!(!guard.try_code("1+1").right);
        let tries: Vec<Tried> = (0..5).map(|_| guard.try_code("000000")).collect();
        assert_eq!(tries.iter().map(|t| t.guessing).collect::<Vec<_>>(), [false, false, true, false, false]);
        assert_eq!(tries.iter().map(|t| t.lock_fully).collect::<Vec<_>>(), [false, false, false, false, true]);
        assert!(guard.try_code("482913").right);
        std::fs::remove_dir_all(dir).unwrap();
    }
}
