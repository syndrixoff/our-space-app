//! The system's clocks.

use std::time::{Instant, SystemTime, UNIX_EPOCH};

use crate::api::{Clock, Millis};

pub struct SystemClock {
    started: Instant,
}

impl Default for SystemClock {
    fn default() -> Self {
        SystemClock { started: Instant::now() }
    }
}

impl Clock for SystemClock {
    fn now(&self) -> Millis {
        SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as Millis)
    }
    /// Since the device started on Linux and Android; elsewhere since Sol started, which only makes a
    /// waiting time longer.
    fn uptime(&self) -> i64 {
        let system = std::fs::read_to_string("/proc/uptime").ok().and_then(|s| s.split(' ').next()?.parse::<f64>().ok());
        system.map_or_else(|| self.started.elapsed().as_millis() as i64, |s| (s * 1000.0) as i64)
    }
    fn boot(&self) -> String {
        std::fs::read_to_string("/proc/sys/kernel/random/boot_id").map(|s| s.trim().to_string()).unwrap_or_default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn time_goes_on() {
        let c = SystemClock::default();
        assert!(c.now() > 1_700_000_000_000);
        assert!(c.uptime() <= c.uptime());
        assert_eq!(c.boot(), c.boot());
    }
}
