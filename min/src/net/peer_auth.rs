//! Every request is signed by its sender's device key, over its content, a time and a one-time number.

use base64::{engine::general_purpose::STANDARD as B64, Engine};

use crate::api::{Me, Millis};
use crate::crypto;

/// A request is good for ten minutes before and after its time.
pub const WINDOW: Millis = 600_000;

const DOMAIN: &str = "sol-request-v1";

/// The four signed headers.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Stamp {
    pub sender: String,
    pub time: Millis,
    /// 32 lower-case hex digits.
    pub nonce: String,
    /// Standard base64 of 64 bytes.
    pub signature: String,
}

/// The bytes that get signed. Every text has its length in front, so no two requests read the same.
fn signed_bytes(sender: &str, time: Millis, nonce: &str, method: &str, path: &str, body: &[u8]) -> Vec<u8> {
    let mut out = vec![];
    let text = |out: &mut Vec<u8>, s: &str| {
        out.extend((s.len() as u32).to_be_bytes());
        out.extend(s.as_bytes());
    };
    text(&mut out, DOMAIN);
    text(&mut out, sender);
    out.extend(time.to_be_bytes());
    text(&mut out, nonce);
    text(&mut out, method);
    text(&mut out, path);
    out.extend(crypto::sha256(body));
    out
}

/// Signs, with a fresh nonce. The signed text starts with `sol-request-v1`.
pub fn sign(me: &Me, now: Millis, method: &str, path: &str, body: &[u8]) -> Stamp {
    let nonce: String = crypto::random::<16>().iter().map(|b| format!("{b:02x}")).collect();
    let signature = B64.encode(crypto::sign(&me.seed, &signed_bytes(&me.device, now, &nonce, method, path, body)));
    Stamp { sender: me.device.clone(), time: now, nonce, signature }
}

/// False, never a panic, for anything malformed. Does not look at the time.
pub fn check(key: &[u8; 32], stamp: &Stamp, method: &str, path: &str, body: &[u8]) -> bool {
    let hex = |b: u8| matches!(b, b'0'..=b'9' | b'a'..=b'f');
    if stamp.nonce.len() != 32 || !stamp.nonce.bytes().all(hex) || stamp.signature.len() != 88 {
        return false;
    }
    let Ok(signature) = B64.decode(&stamp.signature) else { return false };
    signature.len() == 64 && crypto::signed_by(key, &signed_bytes(&stamp.sender, stamp.time, &stamp.nonce, method, path, body), &signature)
}

pub fn in_window(now: Millis, time: Millis) -> bool {
    time >= now.saturating_sub(WINDOW) && time <= now.saturating_add(WINDOW)
}

/// Allows `burst` at once and then `per_second`. `now` is `Clock::uptime`.
pub struct Bucket {
    burst: f64,
    per_second: f64,
    tokens: f64,
    last: Option<i64>,
}

impl Bucket {
    pub fn new(burst: u32, per_second: u32) -> Self {
        Bucket { burst: burst.into(), per_second: per_second.into(), tokens: burst.into(), last: None }
    }
    pub fn take(&mut self, now: i64) -> bool {
        let passed = self.last.map_or(0, |l| now.saturating_sub(l).max(0));
        self.tokens = (self.tokens + passed as f64 * self.per_second / 1000.0).min(self.burst);
        self.last = Some(now);
        let ok = self.tokens >= 1.0;
        if ok {
            self.tokens -= 1.0;
        }
        ok
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const NOW: Millis = 1_766_418_000_000;
    const PATH: &str = "/sol/v1/envelopes";

    fn me() -> Me {
        Me { device: "6f1b2c3d-1111-4222-8333-444455556666".into(), seed: crypto::random() }
    }

    #[test]
    fn a_signed_request_verifies_and_any_change_breaks_it() {
        let me = me();
        let key = crypto::public_key(&me.seed);
        let body = br#"{"x":1}"#;
        let s = sign(&me, NOW, "POST", PATH, body);
        assert!(check(&key, &s, "POST", PATH, body));
        assert!(!check(&key, &Stamp { sender: "someone".into(), ..s.clone() }, "POST", PATH, body));
        assert!(!check(&key, &Stamp { time: NOW + 1, ..s.clone() }, "POST", PATH, body));
        assert!(!check(&key, &Stamp { nonce: sign(&me, NOW, "POST", PATH, body).nonce, ..s.clone() }, "POST", PATH, body));
        assert!(!check(&key, &s, "GET", PATH, body));
        assert!(!check(&key, &s, "POST", "/sol/v1/ping", body));
        assert!(!check(&key, &s, "POST", PATH, b"{\"x\":2}"));
        assert!(!check(&crypto::public_key(&crypto::random()), &s, "POST", PATH, body));
        for signature in ["", "not-a-signature", &"A".repeat(88), &s.signature[..87]] {
            assert!(!check(&key, &Stamp { signature: signature.into(), ..s.clone() }, "POST", PATH, body));
        }
        for nonce in ["short", &"G".repeat(32), &s.nonce.to_uppercase().replace(char::is_numeric, "A")] {
            assert!(!check(&key, &Stamp { nonce: nonce.into(), ..s.clone() }, "POST", PATH, body));
        }
    }

    #[test]
    fn the_window_is_ten_minutes_both_ways() {
        assert!(in_window(NOW, NOW - WINDOW) && in_window(NOW, NOW + WINDOW));
        assert!(!in_window(NOW, NOW - WINDOW - 1) && !in_window(NOW, NOW + WINDOW + 1));
        assert!(!in_window(NOW, i64::MIN) && !in_window(NOW, i64::MAX));
    }

    #[test]
    fn a_bucket_allows_a_burst_and_refills() {
        let mut b = Bucket::new(3, 1);
        assert!(b.take(0) && b.take(0) && b.take(0));
        assert!(!b.take(0));
        assert!(!b.take(999));
        assert!(b.take(1_000));
        assert!(!b.take(500), "time going back adds nothing");
        assert!(b.take(100_000) && b.take(100_000) && b.take(100_000) && !b.take(100_000));
    }
}
