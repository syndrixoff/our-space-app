//! The few crypto functions Sol uses, all from the `ring` and `scrypt` crates. No cipher is made here.

pub mod padding;
pub mod sealer;

use ring::aead::{Aad, LessSafeKey, Nonce, UnboundKey, AES_256_GCM};
use ring::rand::SystemRandom;
use ring::signature::{self, EcdsaKeyPair, Ed25519KeyPair, KeyPair, UnparsedPublicKey};
use zeroize::Zeroizing;

use crate::api::{Fault, Result};

/// A secret key. Overwritten with zeros when dropped.
///
/// `ring` keeps its own working copy of a key while it runs and does not promise to wipe that one.
pub type Key = Zeroizing<[u8; 32]>;

const NONCE: usize = 12;
const TAG: usize = 16;

/// Fresh random bytes.
pub fn random<const N: usize>() -> [u8; N] {
    let mut out = [0u8; N];
    // Going on without random bytes would make keys and nonces that repeat.
    getrandom::fill(&mut out).expect("the system gives random bytes");
    out
}

fn aes(key: &[u8; 32]) -> LessSafeKey {
    LessSafeKey::new(UnboundKey::new(&AES_256_GCM, key).expect("the key has 32 bytes"))
}

/// Puts `front`, then the sealed bytes and the tag, into one buffer that never moves, so no copy of
/// the plain bytes is left behind.
fn encrypt(key: &[u8; 32], nonce: [u8; NONCE], aad: &[u8], front: &[u8], plain: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(front.len() + plain.len() + TAG);
    out.extend_from_slice(front);
    out.extend_from_slice(plain);
    let tag = aes(key)
        .seal_in_place_separate_tag(Nonce::assume_unique_for_key(nonce), Aad::from(aad), &mut out[front.len()..])
        .expect("far below the largest size AES-GCM takes");
    out.extend_from_slice(tag.as_ref());
    out
}

fn decrypt(key: &[u8; 32], nonce: [u8; NONCE], aad: &[u8], sealed: &[u8]) -> Result<Vec<u8>> {
    let mut buf = sealed.to_vec();
    let len = aes(key)
        .open_in_place(Nonce::assume_unique_for_key(nonce), Aad::from(aad), &mut buf)
        .map_err(|_| Fault::Damaged)?
        .len();
    buf.truncate(len);
    Ok(buf)
}

/// AES-256-GCM: a fresh random nonce (12) + sealed bytes + tag (16). `purpose` is bound to it.
pub fn seal(key: &[u8; 32], purpose: &str, plain: &[u8]) -> Vec<u8> {
    let nonce = random::<NONCE>();
    encrypt(key, nonce, purpose.as_bytes(), &nonce, plain)
}

/// `Fault::Damaged` for a wrong key or purpose, changed bytes, or fewer than 28 of them.
pub fn open(key: &[u8; 32], purpose: &str, sealed: &[u8]) -> Result<Vec<u8>> {
    if sealed.len() < NONCE + TAG {
        return Err(Fault::Damaged);
    }
    let nonce = sealed[..NONCE].try_into().expect("12 bytes");
    decrypt(key, nonce, purpose.as_bytes(), &sealed[NONCE..])
}

/// AES-256-GCM with a nonce the caller counts (calls). No nonce in the output. Never use one twice with
/// a key: that gives away both texts. So each key is fresh and serves one stream, and the nonce holds
/// the direction and a number that only goes up.
pub fn seal_counted(key: &[u8; 32], nonce: [u8; 12], plain: &[u8]) -> Vec<u8> {
    encrypt(key, nonce, &[], &[], plain)
}

pub fn open_counted(key: &[u8; 32], nonce: [u8; 12], sealed: &[u8]) -> Result<Vec<u8>> {
    decrypt(key, nonce, &[], sealed)
}

/// HKDF-SHA256 with one 32-byte output.
pub fn derive(material: &[u8], salt: &[u8], info: &str) -> Key {
    expand(material, salt, info.as_bytes())
}

fn expand(material: &[u8], salt: &[u8], info: &[u8]) -> Key {
    let mut out = Zeroizing::new([0u8; 32]);
    ring::hkdf::Salt::new(ring::hkdf::HKDF_SHA256, salt)
        .extract(material)
        .expand(&[info], ring::hkdf::HKDF_SHA256)
        .and_then(|okm| okm.fill(out.as_mut_slice()))
        .expect("32 bytes are within what HKDF gives");
    out
}

/// How much work stretching a passphrase takes. Kept beside the salt, so it can grow later.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Cost {
    /// scrypt's N is two to the power of this: 14 to 20.
    pub log_n: u8,
    /// 1 to 16.
    pub r: u32,
    /// 1 to 4.
    pub p: u32,
}

impl Cost {
    pub const PASSPHRASE: Cost = Cost { log_n: 17, r: 8, p: 1 };
}

/// Makes a key from a passphrase, slowly (about half a second and 128 MiB): never on the window's
/// thread. The one place to change when Argon2id takes over. `Fault::Damaged` for a cost out of range.
pub fn stretch(secret: &[u8], salt: &[u8], cost: Cost) -> Result<Key> {
    if !(14..=20).contains(&cost.log_n) || !(1..=16).contains(&cost.r) || !(1..=4).contains(&cost.p) {
        return Err(Fault::Damaged);
    }
    let params = scrypt::Params::new(cost.log_n, cost.r, cost.p).map_err(|_| Fault::Damaged)?;
    let mut out = Zeroizing::new([0u8; 32]);
    scrypt::scrypt(secret, salt, &params, out.as_mut_slice()).map_err(|_| Fault::Damaged)?;
    Ok(out)
}

pub fn sha256(bytes: &[u8]) -> [u8; 32] {
    let digest = ring::digest::digest(&ring::digest::SHA256, bytes);
    digest.as_ref().try_into().expect("SHA-256 has 32 bytes")
}

/// Compares without telling by its time where the difference is.
pub fn same(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && std::hint::black_box(a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y))) == 0
}

fn ed25519(seed: &[u8; 32]) -> Ed25519KeyPair {
    Ed25519KeyPair::from_seed_unchecked(seed).expect("any 32 bytes are a seed")
}

/// Ed25519: the public key of a 32-byte seed.
pub fn public_key(seed: &[u8; 32]) -> [u8; 32] {
    ed25519(seed).public_key().as_ref().try_into().expect("32 bytes")
}

pub fn sign(seed: &[u8; 32], message: &[u8]) -> [u8; 64] {
    ed25519(seed).sign(message).as_ref().try_into().expect("64 bytes")
}

/// False, never an error, for a key or signature of the wrong length.
pub fn signed_by(public: &[u8], message: &[u8], signature: &[u8]) -> bool {
    public.len() == 32 && signature.len() == 64 && UnparsedPublicKey::new(&signature::ED25519, public).verify(message, signature).is_ok()
}

/// What stands before the 65-byte point in a P-256 SubjectPublicKeyInfo.
const SPKI: [u8; 26] = [0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01, 0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00];

/// A P-256 key pair for activation. Keep `pkcs8` sealed.
pub struct P256 {
    pub pkcs8: Zeroizing<Vec<u8>>,
}

impl P256 {
    pub fn new() -> Result<Self> {
        let made = EcdsaKeyPair::generate_pkcs8(&signature::ECDSA_P256_SHA256_ASN1_SIGNING, &SystemRandom::new())
            .map_err(|_| Fault::Other("Sol could not make a key.".into()))?;
        Ok(P256 { pkcs8: Zeroizing::new(made.as_ref().to_vec()) })
    }
    fn pair(&self) -> Result<EcdsaKeyPair> {
        EcdsaKeyPair::from_pkcs8(&signature::ECDSA_P256_SHA256_ASN1_SIGNING, &self.pkcs8, &SystemRandom::new()).map_err(|_| Fault::Damaged)
    }
    /// The public half as SubjectPublicKeyInfo DER, 91 bytes.
    pub fn public(&self) -> Result<Vec<u8>> {
        Ok([&SPKI[..], self.pair()?.public_key().as_ref()].concat())
    }
    /// ECDSA with SHA-256, DER.
    pub fn sign(&self, message: &[u8]) -> Result<Vec<u8>> {
        let signed = self.pair()?.sign(&SystemRandom::new(), message).map_err(|_| Fault::Other("Sol could not sign.".into()))?;
        Ok(signed.as_ref().to_vec())
    }
}

/// Checks an ECDSA P-256 signature (DER) against a SubjectPublicKeyInfo DER key.
pub fn p256_signed_by(public: &[u8], message: &[u8], signature: &[u8]) -> bool {
    public.len() == 91 && public.starts_with(&SPKI) && UnparsedPublicKey::new(&signature::ECDSA_P256_SHA256_ASN1, &public[SPKI.len()..]).verify(message, signature).is_ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hex(s: &str) -> Vec<u8> {
        (0..s.len()).step_by(2).map(|i| u8::from_str_radix(&s[i..i + 2], 16).unwrap()).collect()
    }

    #[test]
    fn hkdf_matches_rfc_5869_and_keeps_purposes_apart() {
        let info = hex("f0f1f2f3f4f5f6f7f8f9");
        let okm = expand(&[0x0b; 22], &hex("000102030405060708090a0b0c"), &info);
        assert_eq!(okm.to_vec(), hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf"));
        assert_ne!(*derive(b"m", b"s", "one"), *derive(b"m", b"s", "two"));
        // No salt is the same as 32 zero bytes.
        assert_eq!(*derive(b"m", &[], "i"), *derive(b"m", &[0; 32], "i"));
    }

    #[test]
    fn what_is_sealed_opens_only_with_the_same_key_and_purpose() {
        let key = random::<32>();
        for plain in [&b""[..], b"hello", &[7; 5000]] {
            let sealed = seal(&key, "test", plain);
            assert_eq!(sealed.len(), plain.len() + 28);
            assert_eq!(open(&key, "test", &sealed).unwrap(), plain);
            assert_eq!(open(&key, "other", &sealed), Err(Fault::Damaged));
            assert_eq!(open(&random(), "test", &sealed), Err(Fault::Damaged));
        }
        let sealed = seal(&key, "test", b"hello");
        for i in 0..sealed.len() {
            let mut bad = sealed.clone();
            bad[i] ^= 1;
            assert_eq!(open(&key, "test", &bad), Err(Fault::Damaged), "byte {i}");
            assert_eq!(open(&key, "test", &sealed[..i]), Err(Fault::Damaged), "cut to {i}");
        }
        assert_ne!(seal(&key, "test", b"hello")[..12], seal(&key, "test", b"hello")[..12]);
    }

    #[test]
    fn a_counted_frame_opens_only_under_its_own_number() {
        let key = random::<32>();
        let n = [3; 12];
        let sealed = seal_counted(&key, n, b"x");
        assert_eq!(sealed.len(), 17);
        assert_eq!(open_counted(&key, n, &sealed).unwrap(), b"x");
        assert_eq!(open_counted(&key, [4; 12], &sealed), Err(Fault::Damaged));
        assert!(open_counted(&key, n, b"short").is_err());
    }

    #[test]
    fn stretching_depends_on_the_salt_and_refuses_a_wild_cost() {
        let cheap = Cost { log_n: 14, r: 1, p: 1 };
        let a = stretch(b"secret", &[1; 16], cheap).unwrap();
        assert_eq!(*a, *stretch(b"secret", &[1; 16], cheap).unwrap());
        assert_ne!(*a, *stretch(b"secret", &[2; 16], cheap).unwrap());
        for bad in [Cost { log_n: 13, ..cheap }, Cost { log_n: 21, ..cheap }, Cost { r: 0, ..cheap }, Cost { r: 17, ..cheap }, Cost { p: 0, ..cheap }, Cost { p: 5, ..cheap }] {
            assert_eq!(stretch(b"secret", &[1; 16], bad).err(), Some(Fault::Damaged), "{bad:?}");
        }
    }

    #[test]
    fn sha256_and_same() {
        assert_eq!(sha256(b"abc").to_vec(), hex("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));
        assert!(same(b"ab", b"ab") && !same(b"ab", b"ac") && !same(b"ab", b"a"));
    }

    #[test]
    fn ed25519_matches_rfc_8032() {
        let seed: [u8; 32] = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60").try_into().unwrap();
        let public = public_key(&seed);
        assert_eq!(public.to_vec(), hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"));
        let signed = sign(&seed, b"");
        assert_eq!(signed.to_vec(), hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b"));
        assert!(signed_by(&public, b"", &signed));
        assert!(!signed_by(&public, b"x", &signed));
        assert!(!signed_by(&public[..31], b"", &signed));
        assert!(!signed_by(&public, b"", &signed[..63]));
    }

    #[test]
    fn p256_signs_and_checks() {
        let key = P256::new().unwrap();
        let public = key.public().unwrap();
        assert_eq!(public.len(), 91);
        let again = P256 { pkcs8: key.pkcs8.clone() };
        let signed = again.sign(b"message").unwrap();
        assert!(p256_signed_by(&public, b"message", &signed));
        assert!(!p256_signed_by(&public, b"other", &signed));
        assert!(!p256_signed_by(&P256::new().unwrap().public().unwrap(), b"message", &signed));
        assert!(!p256_signed_by(&public[..90], b"message", &signed));
        assert!(!p256_signed_by(&public, b"message", &[]));
        let damaged = P256 { pkcs8: Zeroizing::new(vec![1, 2, 3]) };
        assert_eq!((damaged.public().err(), damaged.sign(b"m").err()), (Some(Fault::Damaged), Some(Fault::Damaged)));
    }
}
