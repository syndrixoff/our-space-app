//! Which screen shows: one pure function, so that no path around the code can hide somewhere.

/// The vault on this device.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum VaultState {
    /// Never made (or its file is gone).
    Missing,
    /// Made, and the passphrase is needed.
    Locked,
    Open,
}

/// Whether this copy must be activated first.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Activation {
    Fine,
    Needed,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Facts {
    /// A secret code was chosen.
    pub code_set: bool,
    /// It was typed since the last lock.
    pub unlocked: bool,
    pub vault: VaultState,
    /// The welcome played, was skipped, or is not to play.
    pub welcomed: bool,
    pub activation: Activation,
    /// A call rings, runs or has just ended.
    pub in_call: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Screen {
    Setup,
    Code,
    MakePassphrase,
    Unlock,
    Welcome,
    Activate,
    Call,
    /// The tabs and their pages; `Sol::page` says which.
    Home,
}

impl Facts {
    #[cfg(test)]
    /// After a quick lock the code opens Sol again.
    pub fn quick_locked(self) -> Facts {
        Facts { unlocked: false, ..self }
    }
    #[cfg(test)]
    /// After a full lock: the key is gone, so the passphrase is needed too, and a call is over.
    pub fn fully_locked(self) -> Facts {
        let vault = if self.vault == VaultState::Open { VaultState::Locked } else { self.vault };
        Facts { vault, welcomed: false, in_call: false, ..self.quick_locked() }
    }
}

/// How long a system window that Sol opened itself (a file picker, a permission question) may keep
/// the person away before coming back locks.
pub const PICKER_GRACE: i64 = 120_000;
/// Without a touch or a key for this long, Sol locks.
pub const IDLE_LIMIT: i64 = 120_000;

/// Leaving the app locks it at once, except while such a window is open. All times are `Clock::uptime`.
#[derive(Debug, Default)]
pub struct Away {
    picker: Option<i64>,
}

impl Away {
    /// Sol is about to open a system window.
    pub fn picker_opened(&mut self, now: i64) {
        self.picker = Some(now);
    }
    /// It answered, or could not be opened, without Sol having been left.
    #[cfg(test)]
    pub fn picker_closed(&mut self) {
        self.picker = None;
    }
    /// Sol is no longer on screen. True: lock now.
    pub fn left(&self) -> bool {
        self.picker.is_none()
    }
    /// Sol is on screen again. True: the system window kept them too long, lock.
    pub fn returned(&mut self, now: i64) -> bool {
        self.picker.take().is_some_and(|at| now - at > PICKER_GRACE)
    }
}

/// Whether nothing was touched for too long. A `limit` of 0 means never.
pub fn idle(untouched: i64, limit: i64) -> bool {
    limit > 0 && untouched >= limit
}

/// The first that fits wins. A call never shows over the code screen.
pub fn screen(f: &Facts) -> Screen {
    match f {
        Facts { code_set: false, .. } => Screen::Setup,
        Facts { unlocked: false, .. } => Screen::Code,
        Facts { vault: VaultState::Missing, .. } => Screen::MakePassphrase,
        Facts { vault: VaultState::Locked, .. } => Screen::Unlock,
        Facts { welcomed: false, .. } => Screen::Welcome,
        Facts { activation: Activation::Needed, .. } => Screen::Activate,
        Facts { in_call: true, .. } => Screen::Call,
        _ => Screen::Home,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nothing_private_shows_before_code_and_passphrase() {
        let open = Facts { code_set: true, unlocked: true, vault: VaultState::Open, welcomed: true, activation: Activation::Fine, in_call: false };
        assert_eq!(screen(&open), Screen::Home);
        assert_eq!(screen(&Facts { in_call: true, ..open }), Screen::Call);
        assert_eq!(screen(&Facts { in_call: true, unlocked: false, ..open }), Screen::Code);
        assert_eq!(screen(&Facts { in_call: true, vault: VaultState::Locked, ..open }), Screen::Unlock);
        assert_eq!(screen(&Facts { vault: VaultState::Missing, ..open }), Screen::MakePassphrase);
        assert_eq!(screen(&Facts { code_set: false, ..open }), Screen::Setup);
        assert_eq!(screen(&Facts { welcomed: false, activation: Activation::Needed, ..open }), Screen::Welcome);
        assert_eq!(screen(&Facts { activation: Activation::Needed, ..open }), Screen::Activate);
    }

    #[test]
    fn both_locks_show_the_cover_and_only_the_full_one_asks_for_the_passphrase() {
        let open = Facts { code_set: true, unlocked: true, vault: VaultState::Open, welcomed: true, activation: Activation::Fine, in_call: true };
        let quick = open.quick_locked();
        assert_eq!(screen(&quick), Screen::Code);
        assert_eq!(screen(&Facts { unlocked: true, ..quick }), Screen::Call);
        let full = open.fully_locked();
        assert_eq!(screen(&full), Screen::Code);
        assert_eq!(screen(&Facts { unlocked: true, ..full }), Screen::Unlock);
        assert!(!full.in_call && !full.welcomed);
        assert_eq!(Facts { vault: VaultState::Missing, ..open }.fully_locked().vault, VaultState::Missing);
    }

    #[test]
    fn leaving_locks_except_for_a_short_visit_to_a_system_window() {
        let mut away = Away::default();
        assert!(away.left());
        assert!(!away.returned(5));
        away.picker_opened(1_000);
        assert!(!away.left());
        assert!(!away.returned(1_000 + PICKER_GRACE));
        assert!(away.left(), "the grace is used up");
        away.picker_opened(1_000);
        assert!(away.returned(1_001 + PICKER_GRACE));
        away.picker_opened(1_000);
        away.picker_closed();
        assert!(away.left());
        assert!(!idle(IDLE_LIMIT - 1, IDLE_LIMIT) && idle(IDLE_LIMIT, IDLE_LIMIT) && !idle(i64::MAX, 0));
    }
}
