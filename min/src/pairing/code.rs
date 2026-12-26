//! The short code (140 characters) that one person shows or sends to the other.

use base64::{engine::general_purpose::URL_SAFE_NO_PAD as B64, Engine};

use crate::api::Uid;
use crate::crypto;
use crate::pairing::invite;

/// Version, address without `.onion`, device id, fingerprint.
const VERSION: u8 = 1;
const SIZE: usize = 1 + invite::HOST + 16 + 32;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PairCode {
    pub address: String,
    pub device: Uid,
    /// SHA-256 of the whole signed invite, which comes over the network later.
    pub fingerprint: [u8; 32],
}

impl PairCode {
    /// The code for an invite. The caller made or checked it: only its start is read here.
    pub fn of(signed_invite: &[u8]) -> crate::api::Result<Self> {
        let (address, device) = invite::start(signed_invite)?;
        Ok(PairCode { address, device, fingerprint: crypto::sha256(signed_invite) })
    }
    /// Base64 for addresses, without filling characters.
    pub fn encode(&self) -> String {
        let mut bytes = vec![VERSION];
        invite::put_start(&mut bytes, &self.address, &self.device);
        bytes.extend(self.fingerprint);
        B64.encode(bytes)
    }
    /// White space is ignored. `None` for anything else than a code of this version.
    pub fn decode(text: &str) -> Option<Self> {
        let text: String = text.chars().filter(|c| !c.is_whitespace()).collect();
        if text.len() > SIZE * 2 {
            return None;
        }
        let bytes = B64.decode(text).ok()?;
        if bytes.len() != SIZE || bytes[0] != VERSION {
            return None;
        }
        let (address, device) = invite::read_start(&bytes[1..])?;
        Some(PairCode { address, device, fingerprint: bytes[SIZE - 32..].try_into().ok()? })
    }
    /// Whether this is the invite that the code speaks of.
    pub fn matches(&self, signed_invite: &[u8]) -> bool {
        crypto::same(&self.fingerprint, &crypto::sha256(signed_invite))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::new_uid;

    fn code() -> PairCode {
        PairCode { address: "b".repeat(56) + ".onion", device: new_uid(), fingerprint: [7; 32] }
    }

    #[test]
    fn it_comes_back_and_is_short_enough_for_a_small_qr_code() {
        let c = code();
        let text = c.encode();
        assert_eq!(text.len(), 140);
        assert_eq!(PairCode::decode(&text), Some(c.clone()));
        let spaced = format!("  {}\n{} ", &text[..70], &text[70..]);
        assert_eq!(PairCode::decode(&spaced), Some(c));
    }

    #[test]
    fn junk_is_not_a_code() {
        let text = code().encode();
        assert_eq!(PairCode::decode("hello"), None);
        assert_eq!(PairCode::decode(""), None);
        assert_eq!(PairCode::decode(&text[..136]), None);
        assert_eq!(PairCode::decode(&format!("{text}AAAA")), None);
        assert_eq!(PairCode::decode(&"A".repeat(5_000)), None);
        let mut bytes = B64.decode(&text).unwrap();
        bytes[0] = 2;
        assert_eq!(PairCode::decode(&B64.encode(&bytes)), None, "another version");
        bytes[0] = VERSION;
        bytes[1] = b'!';
        assert_eq!(PairCode::decode(&B64.encode(&bytes)), None, "not an address");
    }
}
