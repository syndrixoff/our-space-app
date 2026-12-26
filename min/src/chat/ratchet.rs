//! The real chat encryption: the Signal protocol (post-quantum start, double ratchet) from `libsignal`.
//!
//! Nothing here saves by itself. Every step reads the store through a [`Desk`], notes what it would
//! change, and gives the changes back only when all went well, so that they go into the same commit
//! as the message.

use std::cell::RefCell;
use std::future::Future;
use std::pin::pin;
use std::task::{Context, Poll, Waker};
use std::time::SystemTime;

use async_trait::async_trait;
use libsignal_protocol as signal;
use rand::rngs::OsRng;
use rand::{Rng, TryRngCore as _};
use signal::{
    kem, CiphertextMessage, CiphertextMessageType, DeviceId, Direction, Fingerprint, GenericSignedPreKey, IdentityChange, IdentityKey,
    IdentityKeyPair, IdentityKeyStore, KeyPair, KyberPreKeyId, KyberPreKeyRecord, KyberPreKeyStore, PreKeyBundle, PreKeyId, PreKeyRecord,
    PreKeySignalMessage, PreKeyStore, ProtocolAddress, PublicKey, SessionRecord, SessionStore, SignalMessage, SignalProtocolError,
    SignedPreKeyId, SignedPreKeyRecord, SignedPreKeyStore, Timestamp,
};
use zeroize::Zeroizing;

use crate::api::{Change, Contact, Fault, Ratchet, Result, Store};
use crate::crypto::{self, padding};

type Step<T> = std::result::Result<T, SignalProtocolError>;

/// Names of what the store keeps for the encryption. All that belongs to one contact starts with
/// `session.<device>`, because that is what forgetting them clears.
const IDENTITY: &str = "identity";
const NUMBER: &str = "registration";
const SIGNED: &str = "signed-key";
const KYBER: &str = "kyber-key";
const PUBLIC: &str = "public-keys";

fn session_name(device: &str) -> String {
    format!("session.{device}")
}
fn their_name(device: &str) -> String {
    format!("session.{device}.identity")
}

/// The public keys in an invite: version, registration number (4), identity (33), signed key (33) and
/// its signature (64), Kyber key (1569) and its signature (64).
const VERSION: u8 = 1;
const POINT: usize = 33;
const SIGNATURE: usize = 64;
const KYBER_KEY: usize = 1569;
const KEYS: usize = 1 + 4 + POINT + POINT + SIGNATURE + KYBER_KEY + SIGNATURE;

/// First byte of what goes over the wire.
const FIRST: u8 = 1;
const LATER: u8 = 2;

/// The stores never wait, so one look is enough.
fn now<T>(work: impl Future<Output = T>) -> T {
    match pin!(work).poll(&mut Context::from_waker(Waker::noop())) {
        Poll::Ready(v) => v,
        Poll::Pending => unreachable!("the stores answer at once"),
    }
}

/// What one step reads, and what it would change.
struct Desk<'a> {
    store: &'a dyn Store,
    device: &'a str,
    changed: RefCell<Vec<(String, Option<Vec<u8>>)>>,
    /// The store's own error, which libsignal cannot carry.
    fault: RefCell<Option<Fault>>,
}

impl<'a> Desk<'a> {
    fn new(store: &'a dyn Store, device: &'a str) -> Self {
        Desk { store, device, changed: RefCell::default(), fault: RefCell::default() }
    }
    fn get(&self, name: &str) -> Step<Option<Vec<u8>>> {
        if let Some((_, v)) = self.changed.borrow().iter().rev().find(|(n, _)| n == name) {
            return Ok(v.clone());
        }
        self.store.ratchet(name).map_err(|e| {
            *self.fault.borrow_mut() = Some(e);
            SignalProtocolError::InvalidState("store", "the store did not answer".into())
        })
    }
    fn need(&self, name: &str) -> Step<Vec<u8>> {
        self.get(name)?.ok_or_else(|| SignalProtocolError::InvalidState("store", format!("no {name}")))
    }
    fn set(&self, name: String, value: Option<Vec<u8>>) {
        let mut all = self.changed.borrow_mut();
        all.retain(|(n, _)| *n != name);
        all.push((name, value));
    }
    fn identity(&self) -> Step<IdentityKeyPair> {
        IdentityKeyPair::try_from(Zeroizing::new(self.need(IDENTITY)?).as_slice())
    }
    fn their_identity(&self) -> Step<Option<IdentityKey>> {
        self.get(&their_name(self.device))?.map(|b| IdentityKey::decode(&b)).transpose()
    }
    /// Our name and theirs. libsignal binds both into every message, and they are the identity keys
    /// themselves: no device can take part under another's name.
    fn names(&self) -> Step<(ProtocolAddress, ProtocolAddress)> {
        let theirs = self.their_identity()?.ok_or_else(|| SignalProtocolError::InvalidState("store", "no session".into()))?;
        Ok((name_of(self.identity()?.identity_key()), name_of(&theirs)))
    }
    fn changes(self) -> Vec<Change> {
        self.changed.into_inner().into_iter().map(|(n, v)| Change::SetRatchet(n, v)).collect()
    }
    /// What an error of libsignal means here.
    fn fault(&self, e: SignalProtocolError) -> Fault {
        if let Some(own) = self.fault.borrow_mut().take() {
            return own;
        }
        match e {
            SignalProtocolError::UntrustedIdentity(_) => Fault::NotVerified,
            _ => Fault::Damaged,
        }
    }
}

fn name_of(key: &IdentityKey) -> ProtocolAddress {
    let name = crypto::sha256(&key.serialize()).iter().map(|b| format!("{b:02x}")).collect();
    ProtocolAddress::new(name, DeviceId::new(1).expect("1 is a device number"))
}

/// The same desk under each of the names libsignal asks for.
struct At<'a, 'b>(&'a Desk<'b>);

#[async_trait(?Send)]
impl IdentityKeyStore for At<'_, '_> {
    async fn get_identity_key_pair(&self) -> Step<IdentityKeyPair> {
        self.0.identity()
    }
    async fn get_local_registration_id(&self) -> Step<u32> {
        let b = self.0.need(NUMBER)?;
        b.try_into().map(u32::from_be_bytes).map_err(|_| SignalProtocolError::InvalidState("store", "registration".into()))
    }
    async fn save_identity(&mut self, _: &ProtocolAddress, key: &IdentityKey) -> Step<IdentityChange> {
        // The key was fixed when they were paired; `is_trusted_identity` lets no other one pass.
        Ok(IdentityChange::from_changed(self.0.their_identity()?.is_some_and(|k| k != *key)))
    }
    async fn is_trusted_identity(&self, _: &ProtocolAddress, key: &IdentityKey, _: Direction) -> Step<bool> {
        Ok(self.0.their_identity()? == Some(*key))
    }
    async fn get_identity(&self, _: &ProtocolAddress) -> Step<Option<IdentityKey>> {
        self.0.their_identity()
    }
}

#[async_trait(?Send)]
impl SessionStore for At<'_, '_> {
    async fn load_session(&self, _: &ProtocolAddress) -> Step<Option<SessionRecord>> {
        self.0.get(&session_name(self.0.device))?.map(|b| SessionRecord::deserialize(&Zeroizing::new(b))).transpose()
    }
    async fn store_session(&mut self, _: &ProtocolAddress, record: &SessionRecord) -> Step<()> {
        self.0.set(session_name(self.0.device), Some(record.serialize()?));
        Ok(())
    }
}

/// Invites hold no keys for one use: an invite is fixed, and anyone could use such a key up.
#[async_trait(?Send)]
impl PreKeyStore for At<'_, '_> {
    async fn get_pre_key(&self, _: PreKeyId) -> Step<PreKeyRecord> {
        Err(SignalProtocolError::InvalidPreKeyId)
    }
    async fn save_pre_key(&mut self, _: PreKeyId, _: &PreKeyRecord) -> Step<()> {
        Err(SignalProtocolError::InvalidPreKeyId)
    }
    async fn remove_pre_key(&mut self, _: PreKeyId) -> Step<()> {
        Ok(())
    }
}

#[async_trait(?Send)]
impl SignedPreKeyStore for At<'_, '_> {
    async fn get_signed_pre_key(&self, _: SignedPreKeyId) -> Step<SignedPreKeyRecord> {
        SignedPreKeyRecord::deserialize(&Zeroizing::new(self.0.need(SIGNED)?))
    }
    async fn save_signed_pre_key(&mut self, _: SignedPreKeyId, record: &SignedPreKeyRecord) -> Step<()> {
        self.0.set(SIGNED.into(), Some(record.serialize()?));
        Ok(())
    }
}

#[async_trait(?Send)]
impl KyberPreKeyStore for At<'_, '_> {
    async fn get_kyber_pre_key(&self, _: KyberPreKeyId) -> Step<KyberPreKeyRecord> {
        KyberPreKeyRecord::deserialize(&Zeroizing::new(self.0.need(KYBER)?))
    }
    async fn save_kyber_pre_key(&mut self, _: KyberPreKeyId, record: &KyberPreKeyRecord) -> Step<()> {
        self.0.set(KYBER.into(), Some(record.serialize()?));
        Ok(())
    }
    /// The same Kyber key serves every first message, so each start is remembered for good: a first
    /// message recorded by someone cannot start the session a second time, even after unpairing.
    async fn mark_kyber_pre_key_used(&mut self, _: KyberPreKeyId, _: SignedPreKeyId, base: &PublicKey) -> Step<()> {
        let name = format!("used.{}", crypto::sha256(&base.serialize()).iter().map(|b| format!("{b:02x}")).collect::<String>());
        if self.0.get(&name)?.is_some() {
            return Err(SignalProtocolError::InvalidMessage(CiphertextMessageType::PreKey, "a first message came twice".into()));
        }
        self.0.set(name, Some(vec![1]));
        Ok(())
    }
}

struct Public {
    number: u32,
    identity: IdentityKey,
    signed: PublicKey,
    signed_by: Vec<u8>,
    kyber: kem::PublicKey,
    kyber_by: Vec<u8>,
}

/// Reads public keys and checks that their owner signed them.
fn read_public(keys: &[u8]) -> Result<Public> {
    let bad = |_| Fault::Damaged;
    if keys.len() != KEYS || keys[0] != VERSION {
        return Err(Fault::Damaged);
    }
    let mut rest = &keys[1..];
    let mut take = |n: usize| {
        let (now, later) = rest.split_at(n);
        rest = later;
        now
    };
    let number = u32::from_be_bytes(take(4).try_into().map_err(|_| Fault::Damaged)?);
    let identity = IdentityKey::decode(take(POINT)).map_err(bad)?;
    let (signed, signed_by) = (take(POINT), take(SIGNATURE).to_vec());
    let (kyber, kyber_by) = (take(KYBER_KEY), take(SIGNATURE).to_vec());
    if !identity.public_key().verify_signature(signed, &signed_by) || !identity.public_key().verify_signature(kyber, &kyber_by) {
        return Err(Fault::Damaged);
    }
    let signed = PublicKey::deserialize(signed).map_err(|_| Fault::Damaged)?;
    let kyber = kem::PublicKey::deserialize(kyber).map_err(bad)?;
    Ok(Public { number, identity, signed, signed_by, kyber, kyber_by })
}

/// Makes this device's keys, once.
fn make(desk: &Desk) -> Step<Vec<u8>> {
    let mut random = OsRng.unwrap_err();
    let me = IdentityKeyPair::generate(&mut random);
    let number: u32 = random.random_range(1..16_380);
    let at = Timestamp::from_epoch_millis(0);
    let signed = KeyPair::generate(&mut random);
    let signed_public = signed.public_key.serialize();
    let signed_by = me.private_key().calculate_signature(&signed_public, &mut random)?;
    let kyber = kem::KeyPair::generate(kem::KeyType::Kyber1024, &mut random);
    let kyber_public = kyber.public_key.serialize();
    let kyber_by = me.private_key().calculate_signature(&kyber_public, &mut random)?;

    let mut public = vec![VERSION];
    public.extend(number.to_be_bytes());
    public.extend(me.identity_key().serialize());
    public.extend(&signed_public);
    public.extend(&signed_by);
    public.extend(&kyber_public);
    public.extend(&kyber_by);

    desk.set(IDENTITY.into(), Some(me.serialize().into()));
    desk.set(NUMBER.into(), Some(number.to_be_bytes().to_vec()));
    desk.set(SIGNED.into(), Some(SignedPreKeyRecord::new(1.into(), at, &signed, &signed_by).serialize()?));
    desk.set(KYBER.into(), Some(KyberPreKeyRecord::new(1.into(), at, &kyber, &kyber_by).serialize()?));
    desk.set(PUBLIC.into(), Some(public.clone()));
    Ok(public)
}

/// The Signal protocol, as [`Ratchet`].
pub struct SignalRatchet;

impl Ratchet for SignalRatchet {
    fn is_real(&self) -> bool {
        true
    }

    fn keys(&self, store: &dyn Store) -> Result<(Vec<u8>, Vec<Change>)> {
        if let Some(public) = store.ratchet(PUBLIC)? {
            return Ok((public, vec![]));
        }
        let desk = Desk::new(store, "");
        let public = make(&desk).map_err(|_| Fault::Other("Sol could not make its keys.".into()))?;
        Ok((public, desk.changes()))
    }

    fn identity_in(&self, keys: &[u8]) -> Result<Vec<u8>> {
        Ok(read_public(keys)?.identity.serialize().into())
    }

    fn start(&self, store: &dyn Store, device: &str, keys: &[u8]) -> Result<Vec<Change>> {
        let p = read_public(keys)?;
        // Our own keys must be there first: pairing may begin with their request.
        let (_, made) = self.keys(store)?;
        let desk = Desk::new(store, device);
        for change in made {
            if let Change::SetRatchet(name, value) = change {
                desk.set(name, value);
            }
        }
        let work = || -> Step<()> {
            if desk.identity()?.identity_key() == &p.identity {
                return Err(SignalProtocolError::InvalidArgument("a device cannot talk to itself".into()));
            }
            if desk.their_identity()? != Some(p.identity) {
                // A session with other keys is of no use any more.
                desk.set(session_name(device), None);
                desk.set(their_name(device), Some(p.identity.serialize().into()));
            }
            let (me, them) = desk.names()?;
            let one = DeviceId::new(1).expect("1 is a device number");
            let bundle = PreKeyBundle::new(p.number, one, None, 1.into(), p.signed, p.signed_by, 1.into(), p.kyber, p.kyber_by, p.identity)?;
            now(signal::process_prekey_bundle(&them, &me, &mut At(&desk), &mut At(&desk), &bundle, SystemTime::now(), &mut OsRng.unwrap_err()))
        };
        work().map_err(|e| desk.fault(e))?;
        Ok(desk.changes())
    }

    fn encrypt(&self, store: &dyn Store, device: &str, plain: &[u8]) -> Result<(Vec<u8>, Vec<Change>)> {
        store.ratchet(&session_name(device))?.ok_or(Fault::NotPaired)?;
        let desk = Desk::new(store, device);
        let padded = padding::pad(plain);
        let work = || -> Step<Vec<u8>> {
            let (me, them) = desk.names()?;
            let sealed = now(signal::message_encrypt(&padded, &them, &me, &mut At(&desk), &mut At(&desk), SystemTime::now(), &mut OsRng.unwrap_err()))?;
            let kind = match sealed.message_type() {
                CiphertextMessageType::PreKey => FIRST,
                _ => LATER,
            };
            Ok([&[kind], sealed.serialize()].concat())
        };
        let sealed = work().map_err(|e| desk.fault(e))?;
        Ok((sealed, desk.changes()))
    }

    fn decrypt(&self, store: &dyn Store, device: &str, sealed: &[u8]) -> Result<(Vec<u8>, Vec<Change>)> {
        store.ratchet(&session_name(device))?.ok_or(Fault::NotPaired)?;
        let desk = Desk::new(store, device);
        let work = || -> Step<Zeroizing<Vec<u8>>> {
            let message = match sealed.split_first() {
                Some((&FIRST, rest)) => CiphertextMessage::PreKeySignalMessage(PreKeySignalMessage::try_from(rest)?),
                Some((&LATER, rest)) => CiphertextMessage::SignalMessage(SignalMessage::try_from(rest)?),
                _ => return Err(SignalProtocolError::InvalidArgument("not a message".into())),
            };
            let (me, them) = desk.names()?;
            let (mut a, mut b, mut c, d, mut e) = (At(&desk), At(&desk), At(&desk), At(&desk), At(&desk));
            now(signal::message_decrypt(&message, &them, &me, &mut a, &mut b, &mut c, &d, &mut e, &mut OsRng.unwrap_err())).map(Zeroizing::new)
        };
        let padded = work().map_err(|e| desk.fault(e))?;
        Ok((padding::unpad(&padded)?, desk.changes()))
    }

    fn safety_number(&self, store: &dyn Store, contact: &Contact) -> Result<String> {
        let desk = Desk::new(store, &contact.device);
        let me = store.ratchet(IDENTITY)?.ok_or(Fault::NotPaired).map(Zeroizing::new)?;
        let me = IdentityKeyPair::try_from(me.as_slice()).map_err(|e| desk.fault(e))?;
        let them = IdentityKey::decode(&contact.identity).map_err(|_| Fault::Damaged)?;
        let mine = me.identity_key().serialize();
        Fingerprint::new(2, 5200, &mine, me.identity_key(), &contact.identity, &them)
            .and_then(|f| f.display_string())
            .map_err(|_| Fault::Damaged)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::MemoryStore;
    use crate::crypto::Cost;

    const A: &str = "aaaaaaaa-0000-4000-8000-000000000001";
    const B: &str = "bbbbbbbb-0000-4000-8000-000000000002";

    /// Two devices, paired in both directions as Sol does it.
    fn pair() -> (MemoryStore, MemoryStore) {
        let (a, b) = (MemoryStore::default(), MemoryStore::default());
        let (ka, kb) = (keys(&a), keys(&b));
        a.commit(SignalRatchet.start(&a, B, &kb).unwrap()).unwrap();
        b.commit(SignalRatchet.start(&b, A, &ka).unwrap()).unwrap();
        (a, b)
    }

    fn keys(s: &MemoryStore) -> Vec<u8> {
        let (keys, changes) = SignalRatchet.keys(s).unwrap();
        s.commit(changes).unwrap();
        keys
    }

    fn seal(s: &MemoryStore, to: &str, text: &str) -> Vec<u8> {
        let (sealed, changes) = SignalRatchet.encrypt(s, to, text.as_bytes()).unwrap();
        s.commit(changes).unwrap();
        sealed
    }

    fn open(s: &MemoryStore, from: &str, sealed: &[u8]) -> Result<String> {
        let (plain, changes) = SignalRatchet.decrypt(s, from, sealed)?;
        s.commit(changes)?;
        Ok(String::from_utf8(plain).unwrap())
    }

    fn contact(device: &str, keys: &[u8]) -> Contact {
        let identity = SignalRatchet.identity_in(keys).unwrap();
        Contact { device: device.into(), address: String::new(), sign_key: [0; 32], identity, verified: true, key_changed: false, paired_at: 0 }
    }

    #[test]
    fn both_talk_whoever_writes_first() {
        let (a, b) = pair();
        // Both write before either has read: both began a session.
        let (from_a, from_b) = (seal(&a, B, "hello"), seal(&b, A, "hi"));
        assert_eq!(open(&b, A, &from_a).unwrap(), "hello");
        assert_eq!(open(&a, B, &from_b).unwrap(), "hi");
        for i in 0..20 {
            let (x, y) = (format!("a{i}"), format!("b{i}"));
            assert_eq!(open(&b, A, &seal(&a, B, &x)).unwrap(), x);
            assert_eq!(open(&a, B, &seal(&b, A, &y)).unwrap(), y);
        }
        assert_eq!(open(&b, A, &seal(&a, B, "")).unwrap(), "");
    }

    #[test]
    fn late_messages_open_and_a_repeated_one_does_not() {
        let (a, b) = pair();
        let first = seal(&a, B, "one");
        let more: Vec<_> = (0..5).map(|i| seal(&a, B, &format!("m{i}"))).collect();
        for i in [4, 1, 3, 0, 2] {
            assert_eq!(open(&b, A, &more[i]).unwrap(), format!("m{i}"));
        }
        assert_eq!(open(&b, A, &first).unwrap(), "one");
        for sealed in more.iter().chain([&first]) {
            assert_eq!(open(&b, A, sealed), Err(Fault::Damaged));
        }
        // After an answer the session goes on without the first message's extra keys.
        assert_eq!(open(&a, B, &seal(&b, A, "back")).unwrap(), "back");
        let later = seal(&a, B, "later");
        assert_eq!((first[0], later[0]), (FIRST, LATER));
        assert_eq!(open(&b, A, &later).unwrap(), "later");
        assert_eq!(open(&b, A, &later), Err(Fault::Damaged));
    }

    #[test]
    fn a_step_that_was_not_saved_changes_nothing() {
        let (a, b) = pair();
        let sealed = seal(&a, B, "x");
        // Read once without saving, as when the disk is full: it can still be read.
        assert!(SignalRatchet.decrypt(&b, A, &sealed).is_ok());
        assert_eq!(open(&b, A, &sealed).unwrap(), "x");
    }

    #[test]
    fn changed_bytes_and_strangers_are_refused() {
        let (a, b) = pair();
        let (c, _) = pair();
        let sealed = seal(&a, B, "x");
        // Byte 1 is libsignal's own version note, which changes nothing in what is read.
        for at in [0, 5, sealed.len() / 2, sealed.len() - 1] {
            let mut bad = sealed.clone();
            bad[at] ^= 1;
            assert!(open(&b, A, &bad).is_err(), "byte {at}");
        }
        for bad in [&[][..], &[FIRST], &[LATER, 1, 2], &[9; 300]] {
            assert_eq!(open(&b, A, bad), Err(Fault::Damaged));
        }
        // Someone else with a session of their own to b, under a's name.
        c.commit(SignalRatchet.start(&c, B, &keys(&b)).unwrap()).unwrap();
        assert_eq!(open(&b, A, &seal(&c, B, "it's a")), Err(Fault::NotVerified));
        assert_eq!(open(&b, A, &sealed).unwrap(), "x", "the real one still opens");
    }

    #[test]
    fn nothing_works_without_a_session_and_forgetting_ends_it() {
        let (a, b) = pair();
        let sealed = seal(&a, B, "x");
        assert_eq!(SignalRatchet.encrypt(&a, A, b"x").unwrap_err(), Fault::NotPaired);
        b.commit(vec![Change::ClearRatchet(format!("session.{A}"))]).unwrap();
        assert_eq!(open(&b, A, &sealed), Err(Fault::NotPaired));
        // Paired again: a recorded first message cannot start the old session a second time.
        let (a, b) = pair();
        let first = seal(&a, B, "x");
        open(&b, A, &first).unwrap();
        b.commit(vec![Change::ClearRatchet(format!("session.{A}"))]).unwrap();
        b.commit(SignalRatchet.start(&b, A, &keys(&a)).unwrap()).unwrap();
        assert_eq!(open(&b, A, &first), Err(Fault::Damaged));
    }

    #[test]
    fn the_safety_number_is_the_same_on_both_and_changes_with_the_keys() {
        let (a, b) = pair();
        let (ka, kb) = (keys(&a), keys(&b));
        let one = SignalRatchet.safety_number(&a, &contact(B, &kb)).unwrap();
        assert_eq!(one, SignalRatchet.safety_number(&b, &contact(A, &ka)).unwrap());
        assert!(one.len() == 60 && one.bytes().all(|b| b.is_ascii_digit()));
        let (c, _) = pair();
        assert_ne!(one, SignalRatchet.safety_number(&a, &contact(B, &keys(&c))).unwrap());
    }

    #[test]
    fn public_keys_are_made_once_and_any_change_is_seen() {
        let a = MemoryStore::default();
        let k = keys(&a);
        assert_eq!((k.len(), keys(&a)), (KEYS, k.clone()));
        assert!(k.len() < crate::pairing::invite::MAX_SIGNED - 200);
        for at in [0, 6, 40, 80, 150, 1000, KEYS - 1] {
            let mut bad = k.clone();
            bad[at] ^= 1;
            assert_eq!(SignalRatchet.identity_in(&bad), Err(Fault::Damaged), "byte {at}");
        }
        assert_eq!(SignalRatchet.identity_in(&k[1..]), Err(Fault::Damaged));
        // Oneself is not a contact.
        assert!(SignalRatchet.start(&a, A, &k).is_err());
    }

    #[test]
    fn it_goes_on_after_a_restart_with_the_real_store() {
        let (da, db) = (crate::files::test_folder("ratchet-a"), crate::files::test_folder("ratchet-b"));
        let key = crypto::stretch(b"x", &[1; 16], Cost { log_n: 14, r: 1, p: 1 }).unwrap();
        let open_both = || (crate::store::open(&da, &key).unwrap(), crate::store::open(&db, &key).unwrap());
        let (a, b) = open_both();
        let (ka, ca) = SignalRatchet.keys(&*a).unwrap();
        a.commit(ca).unwrap();
        let (kb, cb) = SignalRatchet.keys(&*b).unwrap();
        b.commit(cb).unwrap();
        a.commit(SignalRatchet.start(&*a, B, &kb).unwrap()).unwrap();
        b.commit(SignalRatchet.start(&*b, A, &ka).unwrap()).unwrap();
        drop((a, b));
        for i in 0..6u8 {
            let (a, b) = open_both();
            let (from, to, me, them) = if i % 2 == 0 { (&a, &b, A, B) } else { (&b, &a, B, A) };
            let (sealed, c) = SignalRatchet.encrypt(&**from, them, &[i]).unwrap();
            from.commit(c).unwrap();
            let (plain, c) = SignalRatchet.decrypt(&**to, me, &sealed).unwrap();
            to.commit(c).unwrap();
            assert_eq!(plain, [i]);
        }
        std::fs::remove_dir_all(da).unwrap();
        std::fs::remove_dir_all(db).unwrap();
    }
}
