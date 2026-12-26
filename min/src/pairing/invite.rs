//! The invite: a device's address and public keys, signed by the device.

use crate::api::{is_uid, Fault, Ratchet, Result, Uid};
use crate::crypto;

const VERSION: u8 = 1;
const DOMAIN: &[u8] = b"sol-invite-v1";
/// Characters of an address before `.onion`.
pub const HOST: usize = 56;
const SIGNATURE: usize = 64;
/// Everything but the keys and the signature: version, address, id, signing key, length of the keys.
const HEAD: usize = 1 + HOST + 16 + 32 + 2;
/// Largest signed invite, so that it fits into a pairing request.
pub const MAX_SIGNED: usize = 4_096;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Invite {
    pub address: String,
    pub device: Uid,
    /// Ed25519 key that signs this and every request.
    pub sign_key: [u8; 32],
    /// Public keys of the chat encryption, as `Ratchet::keys` gives them.
    pub keys: Vec<u8>,
}

fn host(address: &str) -> Option<&str> {
    address.strip_suffix(".onion").filter(|h| h.len() == HOST && h.bytes().all(|b| matches!(b, b'a'..=b'z' | b'2'..=b'7')))
}

/// The 16 bytes of an id of the usual 8-4-4-4-12 form.
fn id_bytes(id: &str) -> Option<[u8; 16]> {
    let hex: String = id.chars().filter(|c| *c != '-').collect();
    let n = u128::from_str_radix(&hex, 16).ok().filter(|_| is_uid(id) && hex.len() == 32)?;
    let bytes = n.to_be_bytes();
    (id_text(&bytes) == id).then_some(bytes)
}

fn id_text(bytes: &[u8]) -> String {
    let h: String = bytes.iter().map(|x| format!("{x:02x}")).collect();
    format!("{}-{}-{}-{}-{}", &h[..8], &h[8..12], &h[12..16], &h[16..20], &h[20..])
}

/// Address and id as bytes (56 + 16). Both must be checked before.
pub(super) fn put_start(out: &mut Vec<u8>, address: &str, device: &str) {
    out.extend(host(address).unwrap_or_default().bytes());
    out.extend(id_bytes(device).unwrap_or_default());
}

/// The reverse of `put_start`, from the start of `bytes`.
pub(super) fn read_start(bytes: &[u8]) -> Option<(String, Uid)> {
    let name = std::str::from_utf8(bytes.get(..HOST)?).ok()?;
    let address = format!("{name}.onion");
    host(&address)?;
    Some((address, id_text(bytes.get(HOST..HOST + 16)?)))
}

/// Address and id of a signed invite, without checking the signature.
pub(super) fn start(signed: &[u8]) -> Result<(String, Uid)> {
    signed.split_first().filter(|(v, _)| **v == VERSION).and_then(|(_, rest)| read_start(rest)).ok_or(Fault::Damaged)
}

impl Invite {
    /// The signed bytes. An error when `seed` does not belong to `sign_key`. Domain: `sol-invite-v1`.
    pub fn sign(&self, seed: &[u8; 32]) -> Result<Vec<u8>> {
        let size = HEAD + self.keys.len() + SIGNATURE;
        let fits = !self.keys.is_empty() && size <= MAX_SIGNED;
        if !fits || host(&self.address).is_none() || id_bytes(&self.device).is_none() || crypto::public_key(seed) != self.sign_key {
            return Err(Fault::Damaged);
        }
        let mut out = vec![VERSION];
        put_start(&mut out, &self.address, &self.device);
        out.extend(self.sign_key);
        out.extend((self.keys.len() as u16).to_be_bytes());
        out.extend(&self.keys);
        let signature = crypto::sign(seed, &[DOMAIN, &out].concat());
        out.extend(signature);
        Ok(out)
    }
    /// Checks the size, version, address, id, device signature, and the encryption keys through
    /// `ratchet.identity_in`. `Fault::Damaged` otherwise.
    pub fn parse(signed: &[u8], ratchet: &dyn Ratchet) -> Result<Self> {
        if signed.len() <= HEAD + SIGNATURE || signed.len() > MAX_SIGNED {
            return Err(Fault::Damaged);
        }
        let (address, device) = start(signed)?;
        let (body, signature) = signed.split_at(signed.len() - SIGNATURE);
        let at = 1 + HOST + 16;
        let sign_key: [u8; 32] = body[at..at + 32].try_into().map_err(|_| Fault::Damaged)?;
        let size = usize::from(u16::from_be_bytes([body[HEAD - 2], body[HEAD - 1]]));
        let keys = &body[HEAD..];
        if keys.len() != size || !crypto::signed_by(&sign_key, &[DOMAIN, body].concat(), signature) {
            return Err(Fault::Damaged);
        }
        ratchet.identity_in(keys).map_err(|_| Fault::Damaged)?;
        Ok(Invite { address, device, sign_key, keys: keys.to_vec() })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::{MemoryStore, OpenRatchet};
    use crate::api::new_uid;

    fn invite(seed: &[u8; 32]) -> Invite {
        let (keys, _) = OpenRatchet.keys(&MemoryStore::default()).unwrap();
        Invite { address: "a".repeat(56) + ".onion", device: new_uid(), sign_key: crypto::public_key(seed), keys }
    }

    #[test]
    fn a_signed_invite_comes_back() {
        let seed = crypto::random();
        let i = invite(&seed);
        let signed = i.sign(&seed).unwrap();
        assert_eq!(Invite::parse(&signed, &OpenRatchet), Ok(i.clone()));
        assert_eq!(start(&signed), Ok((i.address, i.device)));
    }

    #[test]
    fn any_changed_byte_is_refused() {
        let seed = crypto::random();
        let signed = invite(&seed).sign(&seed).unwrap();
        for at in 0..signed.len() {
            let mut bad = signed.clone();
            bad[at] ^= 1;
            assert_eq!(Invite::parse(&bad, &OpenRatchet), Err(Fault::Damaged), "byte {at}");
        }
        assert!(Invite::parse(&signed[..signed.len() - 1], &OpenRatchet).is_err());
        assert!(Invite::parse(&[], &OpenRatchet).is_err());
        assert!(Invite::parse(&vec![VERSION; MAX_SIGNED + 1], &OpenRatchet).is_err());
    }

    #[test]
    fn keys_the_encryption_does_not_take_are_refused() {
        let seed = crypto::random();
        let bad = Invite { keys: b"forged".to_vec(), ..invite(&seed) };
        assert_eq!(Invite::parse(&bad.sign(&seed).unwrap(), &OpenRatchet), Err(Fault::Damaged));
    }

    #[test]
    fn it_is_not_signed_with_a_wrong_seed_or_bad_parts() {
        let seed = crypto::random();
        let i = invite(&seed);
        assert!(i.sign(&crypto::random()).is_err());
        for bad in [
            Invite { address: "a.onion".into(), ..i.clone() },
            Invite { address: "A".repeat(56) + ".onion", ..i.clone() },
            Invite { device: "x".into(), ..i.clone() },
            Invite { keys: vec![], ..i.clone() },
            Invite { keys: vec![0; MAX_SIGNED], ..i.clone() },
        ] {
            assert!(bad.sign(&seed).is_err());
        }
    }
}
