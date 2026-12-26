//! "One download, one device": checks the receipt of this copy. Off in a build without the website's key.
//!
//! The first time, this device sends the code of its download and the public half of a key of its own
//! to the website. The answer is a receipt: the website's signature over that key. When two devices
//! pair, each shows its receipt and signs its invite for the one other device with the same key.

use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::time::Duration;

use base64::engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD};
use base64::Engine;
use zeroize::Zeroizing;

use crate::api::{meta, Change, Fault, LinkState, Parts, Result, Store, Uid};
use crate::crypto::{self, P256};
pub use crate::guard::route::Activation as Need;

/// The website's Ed25519 public key in base64, set when building the APK for the website. Without it
/// everything is allowed.
pub const WEBSITE_KEY: Option<&str> = option_env!("SOL_WEBSITE_KEY");

const HOST: &str = "www.syndrix.tech";
const PATH: &str = "/api/apps/sol/activate";
const SEAL: &str = "sol-activation-key-v1";
const TRIES: u32 = 4;
const MAX_REPLY: usize = 64 * 1024;
const FAILED: &str = "Couldn't finish. Check that this device is online, then try again.";

/// What a receipt and a proof are checked against.
struct Site {
    key: Vec<u8>,
    receipt: &'static [u8],
    pairing: &'static [u8],
}

impl Site {
    fn with(key: Vec<u8>) -> Self {
        Site { key, receipt: b"sol-activation-v1\0", pairing: b"sol-pairing-v1\0" }
    }

    /// This build's; `None` when activation is off. A key that cannot be read fits nothing. Only the
    /// website's APKs carry a code, so on a computer it is always off.
    fn built() -> Option<Self> {
        if !cfg!(target_os = "android") {
            return None;
        }
        let text = WEBSITE_KEY.filter(|k| !k.is_empty())?;
        Some(Site::with(STANDARD.decode(text).unwrap_or_default()))
    }

    /// Whether `receipt` was given to the device with this public key.
    fn fits(&self, receipt: &[u8], phone_key: &[u8]) -> bool {
        receipt.len() == 64 && crypto::signed_by(&self.key, &[self.receipt, &crypto::sha256(phone_key)].concat(), receipt)
    }

    /// What is signed for one invite and one receiving device. `None` when `to` is no device id.
    fn pairing_words(&self, invite: &[u8], to: &str) -> Option<Vec<u8>> {
        Some([self.pairing, &crypto::sha256(invite), &id_bytes(to)?].concat())
    }

    fn proof(&self, receipt: &[u8], phone_key: &[u8], invite: &[u8], to: &str, sign: impl FnOnce(&[u8]) -> Result<Vec<u8>>) -> Result<String> {
        let signature = sign(&self.pairing_words(invite, to).ok_or(Fault::Damaged)?)?;
        Ok([receipt, phone_key, &signature].map(|part| URL_SAFE_NO_PAD.encode(part)).join("."))
    }

    fn check(&self, proof: Option<&str>, invite: &[u8], me: &str) -> bool {
        let parts: Vec<_> = proof.unwrap_or("").split('.').map(|p| URL_SAFE_NO_PAD.decode(p)).collect();
        let [Ok(receipt), Ok(phone_key), Ok(signature)] = parts.as_slice() else { return false };
        self.fits(receipt, phone_key) && self.pairing_words(invite, me).is_some_and(|words| crypto::p256_signed_by(phone_key, &words, signature))
    }
}

/// The 16 bytes of a device id.
fn id_bytes(uid: &str) -> Option<[u8; 16]> {
    let hex: Vec<u8> = uid.bytes().filter(|b| *b != b'-').collect();
    let mut out = [0; 16];
    if hex.len() != 32 {
        return None;
    }
    for (byte, pair) in out.iter_mut().zip(hex.chunks(2)) {
        *byte = u8::from_str_radix(std::str::from_utf8(pair).ok()?, 16).ok()?;
    }
    Some(out)
}

/// What the vault keeps: the receipt (empty until there is one), the public key, and the private key
/// sealed by this device. Three base64 texts joined by dots.
struct Saved {
    receipt: Vec<u8>,
    public: Vec<u8>,
    sealed: Vec<u8>,
}

impl Saved {
    fn load(store: &dyn Store) -> Result<Option<Saved>> {
        let Some(text) = store.meta(meta::ACTIVATION)? else { return Ok(None) };
        let parts: Vec<_> = text.split('.').map(|p| STANDARD.decode(p)).collect();
        Ok(match <[_; 3]>::try_from(parts) {
            Ok([Ok(receipt), Ok(public), Ok(sealed)]) => Some(Saved { receipt, public, sealed }),
            _ => None,
        })
    }

    fn save(&self, store: &dyn Store) -> Result<()> {
        let text = [&self.receipt, &self.public, &self.sealed].map(|p| STANDARD.encode(p)).join(".");
        store.commit(vec![Change::SetMeta(meta::ACTIVATION.into(), Some(text))]).map(drop)
    }
}

/// This device's key pair, made and kept at the first call. A key that this device cannot open (the
/// data came from elsewhere) is replaced, and its receipt with it.
fn device_key(parts: &Parts, store: &dyn Store) -> Result<(Saved, P256)> {
    if let Some(saved) = Saved::load(store)? {
        if let Ok(pkcs8) = parts.sealer.open(SEAL, &saved.sealed) {
            return Ok((saved, P256 { pkcs8: Zeroizing::new(pkcs8) }));
        }
    }
    let key = P256::new()?;
    let saved = Saved { receipt: vec![], public: key.public()?, sealed: parts.sealer.seal(SEAL, &key.pkcs8)? };
    saved.save(store)?;
    Ok((saved, key))
}

/// Whether this copy must still be activated. Quick. Someone who is paired is never held up, and a
/// vault that cannot be read holds nobody up.
pub fn need(store: &dyn Store) -> Need {
    need_at(Site::built().as_ref(), store)
}

fn need_at(site: Option<&Site>, store: &dyn Store) -> Need {
    let Some(site) = site else { return Need::Fine };
    let fine = match (store.contact(), Saved::load(store)) {
        (Ok(None), Ok(saved)) => saved.is_some_and(|s| site.fits(&s.receipt, &s.public)),
        _ => true,
    };
    if fine {
        Need::Fine
    } else {
        Need::Needed
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Outcome {
    Done,
    /// The code in this download was used on another device.
    Used,
    /// The program file has no code in it.
    NoCode,
}

/// Asks the website for a receipt, up to four times. Slow. `Err` when the website could not be asked.
pub fn activate(parts: &Parts, store: &dyn Store) -> Result<Outcome> {
    let Some(site) = Site::built() else { return Ok(Outcome::Done) };
    activate_at(&site, parts, store, program().as_deref(), &std::thread::sleep)
}

/// The file this program was installed from.
fn program() -> Option<PathBuf> {
    if cfg!(target_os = "android") {
        // The app's own APK is mapped into the process.
        let maps = std::fs::read_to_string("/proc/self/maps").ok()?;
        maps.lines().filter_map(|l| l.find('/').map(|i| &l[i..])).find(|p| p.starts_with("/data/app/") && p.ends_with("/base.apk")).map(PathBuf::from)
    } else {
        std::env::current_exe().ok()
    }
}

fn activate_at(site: &Site, parts: &Parts, store: &dyn Store, file: Option<&Path>, wait: &dyn Fn(Duration)) -> Result<Outcome> {
    if Saved::load(store)?.is_some_and(|s| site.fits(&s.receipt, &s.public) && parts.sealer.open(SEAL, &s.sealed).is_ok()) {
        return Ok(Outcome::Done);
    }
    let Some(code) = file.and_then(code_in) else { return Ok(Outcome::NoCode) };
    let (mut saved, _) = device_key(parts, store)?;
    let body = serde_json::json!({ "code": code, "key": STANDARD.encode(&saved.public) }).to_string();
    for attempt in 0..TRIES {
        // Some websites turn some ways through the network away: each new try takes another.
        if attempt > 0 {
            parts.transport.new_way();
            wait(Duration::from_secs(3) * attempt);
        }
        // Up to a minute for the network to come up.
        for _ in 0..120 {
            if !matches!(parts.transport.state(), LinkState::Starting(_)) {
                break;
            }
            wait(Duration::from_millis(500));
        }
        let (status, reply) = match parts.transport.fetch(HOST, PATH, Some(body.as_bytes()), MAX_REPLY) {
            Ok(answer) => answer,
            Err(missing @ Fault::Missing(_)) => return Err(missing),
            Err(_) => continue,
        };
        let reply: serde_json::Value = serde_json::from_slice(&reply).unwrap_or_default();
        let receipt = reply["receipt"].as_str().and_then(|r| STANDARD.decode(r).ok());
        if let Some(receipt) = receipt.filter(|r| status == 200 && site.fits(r, &saved.public)) {
            saved.receipt = receipt;
            saved.save(store)?;
            return Ok(Outcome::Done);
        }
        // Only the website's own answer counts, not a page put in between.
        if status == 409 && reply["error"] == "used" {
            return Ok(Outcome::Used);
        }
    }
    Err(Fault::Other(FAILED.into()))
}

/// Proves to the device `to` that this copy is activated, for this one invite. `None` when off, or
/// when there is no receipt.
pub fn proof(parts: &Parts, store: &dyn Store, invite: &[u8], to: &Uid) -> Result<Option<String>> {
    match Site::built() {
        None => Ok(None),
        Some(site) => proof_at(&site, parts, store, invite, to),
    }
}

fn proof_at(site: &Site, parts: &Parts, store: &dyn Store, invite: &[u8], to: &str) -> Result<Option<String>> {
    if Saved::load(store)?.is_none() {
        return Ok(None);
    }
    let (saved, key) = device_key(parts, store)?;
    if !site.fits(&saved.receipt, &saved.public) {
        return Ok(None);
    }
    site.proof(&saved.receipt, &saved.public, invite, to, |words| key.sign(words)).map(Some)
}

/// Checks the other device's proof. True when activation is off.
pub fn check(proof: Option<&str>, their_invite: &[u8], me: &Uid) -> bool {
    Site::built().is_none_or(|site| site.check(proof, their_invite, me))
}

/// The code inside a downloaded APK: 32 hex digits in its signing block. `None` for any other file.
pub fn code_in(apk: &Path) -> Option<String> {
    const ENTRY: u64 = 0x53594e31;
    const END_RECORD: u64 = 0x06054b50;
    const END_SIZE: usize = 22;
    let mut file = File::open(apk).ok()?;
    let length = file.metadata().ok()?.len();
    let mut read = |at: u64, size: usize| {
        let mut out = vec![0; size];
        file.seek(SeekFrom::Start(at)).ok()?;
        file.read_exact(&mut out).ok()?;
        Some(out)
    };
    let number = |bytes: &[u8]| bytes.iter().rev().fold(0u64, |n, b| n << 8 | u64::from(*b));
    let end = read(length.checked_sub(END_SIZE as u64)?, END_SIZE)?;
    if number(&end[..4]) != END_RECORD {
        return None;
    }
    let directory = number(&end[16..20]);
    let footer = read(directory.checked_sub(24)?, 24)?;
    let size = number(&footer[..8]);
    if &footer[8..] != b"APK Sig Block 42" || !(24..=1 << 20).contains(&size) {
        return None;
    }
    let block = read(directory.checked_sub(size)?, size as usize - 24)?;
    let mut rest = &block[..];
    while rest.len() >= 12 {
        let size = number(&rest[..8]);
        if size < 4 || size > rest.len() as u64 - 8 {
            return None;
        }
        let (pair, after) = rest[8..].split_at(size as usize);
        if number(&pair[..4]) == ENTRY {
            let code = std::str::from_utf8(&pair[4..]).ok()?;
            let hex = code.len() == 32 && code.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'));
            return hex.then(|| code.to_string());
        }
        rest = after;
    }
    None
}

#[cfg(test)]
mod tests {
    use std::sync::{Arc, Mutex};

    use super::*;
    use crate::api::fakes::{self, MemoryStore};
    use crate::api::{new_uid, Contact, Inbox, Line, Me, Path as Route, SendFault, Transport};

    /// The source app's activation fixtures, made by the website's own code with keys used nowhere
    /// else. They are read where they are; that app signed other words than Sol does.
    fn file(name: &str) -> PathBuf {
        let home = Path::new(env!("CARGO_MANIFEST_DIR"));
        // Also from a builder's copy, which sits in target/work/<name>.
        ["../app", "../../../../app"].iter().map(|up| home.join(up).join("src/test/resources/activation").join(name)).find(|p| p.exists()).expect("the source app's activation fixtures")
    }

    struct Vector {
        json: serde_json::Value,
    }

    impl Vector {
        fn bytes(&self, name: &str) -> Vec<u8> {
            let value = if name == "receipt" { &self.json["reply"]["receipt"] } else { &self.json[name] };
            STANDARD.decode(value.as_str().unwrap()).unwrap()
        }
        fn site(&self) -> Site {
            Site { key: self.bytes("server"), receipt: b"our-space-activation-v1\0", pairing: b"our-space-pairing-v1\0" }
        }
        fn key(&self) -> P256 {
            P256 { pkcs8: Zeroizing::new(self.bytes("phonePrivate")) }
        }
    }

    fn vector() -> Vector {
        Vector { json: serde_json::from_slice(&std::fs::read(file("vector.json")).unwrap()).unwrap() }
    }

    fn parts() -> Parts {
        fakes::parts(crate::files::test_folder("activation"))
    }

    #[test]
    fn reads_the_code_the_website_put_in_and_only_that() {
        assert_eq!(code_in(&file("stamped.bin")).as_deref(), vector().json["code"].as_str());
        assert_eq!(code_in(&file("plain.bin")), None);
        assert_eq!(code_in(&file("vector.json")), None);
        assert_eq!(code_in(Path::new("nowhere")), None);
    }

    #[test]
    fn a_cut_or_bent_file_has_no_code_and_breaks_nothing() {
        let whole = std::fs::read(file("stamped.bin")).unwrap();
        let dir = crate::files::test_folder("activation-bent");
        let at = dir.join("a.apk");
        for cut in [0, 10, 21, 22, 23, 100, whole.len() - 1] {
            crate::files::write(&at, &whole[..cut]).unwrap();
            assert_eq!(code_in(&at), None, "{cut}");
        }
        for i in (0..whole.len()).step_by(37).chain(whole.len() - 22..whole.len()) {
            let mut bent = whole.clone();
            bent[i] ^= 0xff;
            std::fs::write(&at, &bent).unwrap();
            code_in(&at);
        }
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_receipt_fits_its_own_device_only() {
        let v = vector();
        let (site, receipt, mut key) = (v.site(), v.bytes("receipt"), v.bytes("phonePublic"));
        assert!(site.fits(&receipt, &key));
        assert!(!site.fits(&[0; 64], &key) && !site.fits(&[0; 3], &key));
        assert!(!Site::with(v.bytes("server")).fits(&receipt, &key), "another product's receipt");
        key[60] = key[60].wrapping_add(1);
        assert!(!site.fits(&receipt, &key));
    }

    #[test]
    fn a_proof_holds_for_one_invite_and_one_other_device() {
        let v = vector();
        let (site, receipt, public, key) = (v.site(), v.bytes("receipt"), v.bytes("phonePublic"), v.key());
        let (me, invite): (Uid, Vec<u8>) = (new_uid(), (0..1900).map(|i| i as u8).collect());
        let proof = site.proof(&receipt, &public, &invite, &me, |w| key.sign(w)).unwrap();
        assert!(site.check(Some(&proof), &invite, &me));
        assert!(!site.check(Some(&proof), &invite, &new_uid()), "shown to another device");
        assert!(!site.check(Some(&proof), &invite.iter().rev().copied().collect::<Vec<_>>(), &me), "with another invite");
        let copied = site.proof(&receipt, &public, &invite, &me, |_| key.sign(&[1])).unwrap();
        assert!(!site.check(Some(&copied), &invite, &me), "receipt copied without its key");
        let elsewhere = site.proof(&[0; 64], &public, &invite, &me, |w| key.sign(w)).unwrap();
        assert!(!site.check(Some(&elsewhere), &invite, &me), "receipt from elsewhere");
        for bad in [None, Some(""), Some("a.b"), Some("a.b.c"), Some(&*format!("{proof}.x"))] {
            assert!(!site.check(bad, &invite, &me), "{bad:?}");
        }
        assert!(proof.len() < 600, "it leaves room in a pairing message");
    }

    #[test]
    fn a_build_without_a_website_key_asks_for_nothing() {
        if WEBSITE_KEY.is_some() {
            return;
        }
        let store = MemoryStore::default();
        assert_eq!(need(&store), Need::Fine);
        assert!(check(None, b"invite", &new_uid()));
        assert_eq!(activate(&parts(), &store), Ok(Outcome::Done));
        assert_eq!(proof(&parts(), &store, b"invite", &new_uid()), Ok(None));
        assert_eq!(store.meta(meta::ACTIVATION), Ok(None), "nothing is kept when off");
    }

    /// A website that gives these answers one after the other.
    #[derive(Default)]
    struct Website {
        answers: Mutex<Vec<(u16, Vec<u8>)>>,
        asked: Mutex<Vec<(String, String, Vec<u8>)>>,
        new_ways: Mutex<u32>,
    }

    impl Transport for Website {
        fn state(&self) -> LinkState {
            LinkState::Ready
        }
        fn leaves_device(&self) -> bool {
            false
        }
        fn address(&self) -> Option<String> {
            None
        }
        fn start(&self, _: Me, _: Arc<dyn Inbox>) -> Result<()> {
            Ok(())
        }
        fn send(&self, _: &str, _: Route, _: &[u8], _: Duration) -> std::result::Result<Vec<u8>, SendFault> {
            Err(SendFault::Unreachable)
        }
        fn open_line(&self, _: &str, _: &[u8], _: Duration) -> std::result::Result<Box<dyn Line>, SendFault> {
            Err(SendFault::Unreachable)
        }
        fn fetch(&self, host: &str, path: &str, body: Option<&[u8]>, _: usize) -> Result<(u16, Vec<u8>)> {
            self.asked.lock().unwrap().push((host.into(), path.into(), body.unwrap_or_default().to_vec()));
            let mut answers = self.answers.lock().unwrap();
            if answers.is_empty() {
                Err(Fault::Other("no answer".into()))
            } else {
                Ok(answers.remove(0))
            }
        }
        fn new_way(&self) {
            *self.new_ways.lock().unwrap() += 1;
        }
        fn close(&self) {}
    }

    /// The parts of `base`, with a website in place of the network.
    fn website(base: &Parts, answers: Vec<(u16, Vec<u8>)>) -> (Arc<Website>, Parts) {
        let site = Arc::new(Website { answers: Mutex::new(answers), ..Website::default() });
        (site.clone(), Parts { transport: site, ..base.clone() })
    }

    #[test]
    fn asking_tries_four_times_and_hears_used() {
        let v = vector();
        let (store, base, stamped) = (MemoryStore::default(), parts(), file("stamped.bin"));
        let wait = |_: Duration| {};

        let (web, p) = website(&base, vec![(500, vec![]), (409, b"<html>".to_vec())]);
        assert_eq!(activate_at(&v.site(), &p, &store, Some(&stamped), &wait), Err(Fault::Other(FAILED.into())));
        assert_eq!((web.asked.lock().unwrap().len(), *web.new_ways.lock().unwrap()), (4, 3));
        assert_eq!(need_at(Some(&v.site()), &store), Need::Needed);

        let (web, p) = website(&base, vec![(409, br#"{"error":"used"}"#.to_vec())]);
        assert_eq!(activate_at(&v.site(), &p, &store, Some(&stamped), &wait), Ok(Outcome::Used));
        let asked = web.asked.lock().unwrap();
        let body: serde_json::Value = serde_json::from_slice(&asked[0].2).unwrap();
        assert_eq!((asked[0].0.as_str(), asked[0].1.as_str()), (HOST, PATH));
        assert_eq!(body["code"], v.json["code"]);
        assert_eq!(STANDARD.decode(body["key"].as_str().unwrap()).unwrap().len(), 91);
    }

    #[test]
    fn without_a_code_or_a_network_nothing_is_pretended() {
        let v = vector();
        let store = MemoryStore::default();
        let (web, p) = website(&parts(), vec![]);
        assert_eq!(activate_at(&v.site(), &p, &store, Some(&file("plain.bin")), &|_| {}), Ok(Outcome::NoCode));
        assert_eq!(activate_at(&v.site(), &p, &store, None, &|_| {}), Ok(Outcome::NoCode));
        assert!(web.asked.lock().unwrap().is_empty());
        // Without a network part it says which part is missing.
        assert!(matches!(activate_at(&v.site(), &parts(), &store, Some(&file("stamped.bin")), &|_| {}), Err(Fault::Missing(_))));
    }

    #[test]
    fn a_receipt_is_kept_and_then_nothing_is_asked() {
        // A website of our own: the receipt has to fit the key this device makes.
        let seed = [7u8; 32];
        let site = Site::with(crypto::public_key(&seed).to_vec());
        let (store, base) = (MemoryStore::default(), parts());
        let (saved, _) = device_key(&base, &store).unwrap();
        let receipt = crypto::sign(&seed, &[site.receipt, &crypto::sha256(&saved.public)].concat());
        let reply = serde_json::json!({ "receipt": STANDARD.encode(receipt) }).to_string().into_bytes();
        let (web, p) = website(&base, vec![(200, reply)]);

        assert_eq!(need_at(Some(&site), &store), Need::Needed);
        assert_eq!(proof_at(&site, &p, &store, b"invite", &new_uid()), Ok(None));
        assert_eq!(activate_at(&site, &p, &store, Some(&file("stamped.bin")), &|_| {}), Ok(Outcome::Done));
        assert_eq!(need_at(Some(&site), &store), Need::Fine);
        assert_eq!(activate_at(&site, &p, &store, None, &|_| {}), Ok(Outcome::Done));
        assert_eq!(web.asked.lock().unwrap().len(), 1);

        let (me, to) = (new_uid(), new_uid());
        let proof = proof_at(&site, &p, &store, b"invite", &to).unwrap().unwrap();
        assert!(site.check(Some(&proof), b"invite", &to) && !site.check(Some(&proof), b"invite", &me));

        // Carried to a device that cannot open the key: a new key, and it must be activated again.
        assert_eq!(proof_at(&site, &parts(), &store, b"invite", &to), Ok(None));
        assert_eq!(need_at(Some(&site), &store), Need::Needed);
    }

    #[test]
    fn a_paired_device_and_a_locked_vault_are_never_held_up() {
        let site = vector().site();
        let store = MemoryStore::default();
        assert_eq!(need_at(Some(&site), &store), Need::Needed);
        let contact = Contact { device: new_uid(), address: String::new(), sign_key: [0; 32], identity: vec![], verified: false, key_changed: false, paired_at: 0 };
        store.commit(vec![Change::SetContact(Some(contact))]).unwrap();
        assert_eq!(need_at(Some(&site), &store), Need::Fine);
        store.close();
        assert_eq!(need_at(Some(&site), &store), Need::Fine);
    }
}
