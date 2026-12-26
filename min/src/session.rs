//! The open vault: holds the data key and all that works with it, and lets go of it on a full lock.

use std::sync::{Arc, Mutex, MutexGuard};

use crate::api::{Alert, CallState, Chat, Fault, Parts, Result, Sealer, Store};
use crate::call::state::Calls;
use crate::crypto::{self, Key};
use crate::files::Prefs;
use crate::guard::route::VaultState;
use crate::media::cache::Cache;
use crate::pet::keeper::PetKeeper;
use crate::vault::Vault;

/// Opens the data with its key and starts the chat on it.
type Opener = fn(&Parts, Arc<Prefs>, &Key) -> Result<(Arc<dyn Store>, Arc<dyn Chat>)>;

fn open_data(parts: &Parts, prefs: Arc<Prefs>, key: &Key) -> Result<(Arc<dyn Store>, Arc<dyn Chat>)> {
    let store: Arc<dyn Store> = Arc::from(crate::store::open(&parts.folder, key)?);
    let chat = crate::chat::messenger::start(parts, prefs, store.clone()).inspect_err(|_| store.close())?;
    Ok((store, chat))
}

struct Open {
    store: Arc<dyn Store>,
    chat: Arc<dyn Chat>,
    calls: Arc<Calls>,
    pet: Option<Arc<PetKeeper>>,
    /// The key is wiped when this is dropped.
    key: Key,
}

/// The device's sealer with a key of the vault inside it.
struct Inside {
    key: Key,
    device: Arc<dyn Sealer>,
}

impl Sealer for Inside {
    fn seal(&self, purpose: &str, plain: &[u8]) -> Result<Vec<u8>> {
        self.device.seal(purpose, &crypto::seal(&self.key, purpose, plain))
    }
    fn open(&self, purpose: &str, sealed: &[u8]) -> Result<Vec<u8>> {
        crypto::open(&self.key, purpose, &self.device.open(purpose, sealed)?)
    }
    fn bound_to_device(&self) -> bool {
        self.device.bound_to_device()
    }
}

#[derive(Default)]
struct State {
    open: Option<Open>,
    cache: Arc<Cache>,
    /// Counts the locks, so that work that began before one does not undo it.
    quick: u64,
    full: u64,
}

/// One for the whole app; every method may be called from any thread.
pub struct Session {
    parts: Parts,
    prefs: Arc<Prefs>,
    vault: Vault,
    opener: Opener,
    /// One slow step on the vault at a time.
    work: Mutex<()>,
    /// Only ever held for a moment: a view asks on the window's thread.
    state: Mutex<State>,
}

impl Session {
    pub fn new(parts: &Parts) -> Self {
        Session {
            prefs: Arc::new(Prefs::open(parts.folder.join("settings.json"))),
            vault: Vault::new(&parts.folder, parts.sealer.clone()),
            opener: open_data,
            work: Mutex::new(()),
            state: Mutex::default(),
            parts: parts.clone(),
        }
    }

    /// For tests of pages: a stand-in in place of the running chat.
    #[cfg(test)]
    pub fn put_chat(&self, chat: Arc<dyn Chat>) {
        self.state().open.as_mut().expect("open").chat = chat;
    }

    fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn working(&self) -> MutexGuard<'_, ()> {
        self.work.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn opened<R>(&self, f: impl FnOnce(&Open) -> R) -> Result<R> {
        self.state().open.as_ref().map(f).ok_or(Fault::Locked)
    }

    /// Quick: a view asks each time.
    pub fn vault(&self) -> VaultState {
        if self.state().open.is_some() {
            VaultState::Open
        } else if self.vault.exists() {
            VaultState::Locked
        } else {
            VaultState::Missing
        }
    }

    /// Makes the vault and opens it. Slow.
    pub fn create(&self, passphrase: &str) -> Result<()> {
        let _one = self.working();
        let full = self.state().full;
        let key = self.vault.create(passphrase)?;
        self.enter(key, full)
    }

    /// `Ok(false)`: wrong passphrase. The caller asks `Throttle` before and tells it after. Slow.
    pub fn unlock(&self, passphrase: &str) -> Result<bool> {
        let _one = self.working();
        let full = self.state().full;
        let Some(key) = self.vault.unlock(passphrase)? else { return Ok(false) };
        // Two stores on one log would spoil it.
        if self.state().open.is_none() {
            self.enter(key, full)?;
        }
        Ok(true)
    }

    /// `Fault::Locked` when a full lock came in between.
    fn enter(&self, key: Key, full: u64) -> Result<()> {
        let (store, chat) = (self.opener)(&self.parts, self.prefs.clone(), &key)?;
        let calls = Arc::new(Calls::new(&self.parts, chat.clone()));
        let open = Open { store, chat, calls, pet: None, key };
        let mut state = self.state();
        if state.full != full {
            drop(state);
            self.close(open);
            return Err(Fault::Locked);
        }
        state.open = Some(open);
        Ok(())
    }

    /// Whether this is the passphrase; changes nothing. Slow.
    pub fn check(&self, passphrase: &str) -> Result<bool> {
        let _one = self.working();
        Ok(self.vault.unlock(passphrase)?.is_some())
    }

    /// `Ok(false)`: `old` is wrong. Slow.
    pub fn change_passphrase(&self, old: &str, new: &str) -> Result<bool> {
        let _one = self.working();
        self.vault.change(old, new)
    }

    /// `Fault::Locked` while the vault is not open. So do the next three.
    pub fn store(&self) -> Result<Arc<dyn Store>> {
        self.opened(|o| o.store.clone())
    }
    pub fn chat(&self) -> Result<Arc<dyn Chat>> {
        self.opened(|o| o.chat.clone())
    }
    pub fn calls(&self) -> Result<Arc<Calls>> {
        self.opened(|o| o.calls.clone())
    }

    /// For files that are read only while the vault is open: copying the folder, device key and all,
    /// does not open them.
    pub fn sealer(&self) -> Result<Arc<dyn Sealer>> {
        let key = self.opened(|o| crypto::derive(&o.key[..], b"", "sol-inside-v1"))?;
        Ok(Arc::new(Inside { key, device: self.parts.sealer.clone() }))
    }

    /// Made at the first call after an unlock, dropped by both locks.
    pub fn pet(&self) -> Result<Arc<PetKeeper>> {
        let (store, quick) = {
            let state = self.state();
            let open = state.open.as_ref().ok_or(Fault::Locked)?;
            if let Some(pet) = &open.pet {
                return Ok(pet.clone());
            }
            (open.store.clone(), state.quick)
        };
        // Reading the memory can take a moment, so the state is not held meanwhile.
        let pet = Arc::new(PetKeeper::open(store)?);
        let mut state = self.state();
        let same = state.quick == quick;
        match &mut state.open {
            Some(open) if same => Ok(open.pet.get_or_insert(pet).clone()),
            _ => Err(Fault::Locked),
        }
    }

    /// Where opened pictures and sounds wait. Each lock puts an empty one in its place.
    pub fn cache(&self) -> Arc<Cache> {
        self.state().cache.clone()
    }

    /// Empties decrypted pictures and the pet's memory. The key, the chat and a call go on.
    pub fn quick_lock(&self) {
        let chat = {
            let mut state = self.state();
            state.quick += 1;
            state.cache = Arc::default();
            state.open.as_mut().map(|open| {
                open.pet = None;
                open.chat.clone()
            })
        };
        if let Some(chat) = chat {
            // Nothing is on screen any more: no "online", no "seen".
            chat.set_typing(false);
            chat.set_active(false);
        }
    }

    /// Hangs up, stops everything, closes the store and wipes the key. The passphrase is needed again.
    pub fn lock_fully(&self) {
        let open = {
            let mut state = self.state();
            state.quick += 1;
            state.full += 1;
            state.cache = Arc::default();
            state.open.take()
        };
        if let Some(open) = open {
            self.close(open);
        }
    }

    fn close(&self, open: Open) {
        if open.calls.state() != CallState::Idle {
            open.calls.hang_up();
        }
        // Tells the contact that sharing stopped, while the chat can still carry it.
        crate::map::share::end();
        open.chat.close();
        open.store.close();
        for alert in [Alert::Call, Alert::InCall, Alert::Sharing { until: 0 }] {
            self.parts.device.clear(alert);
        }
    }
}

impl Drop for Session {
    fn drop(&mut self) {
        self.lock_fully();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::{self, MemoryChat, MemoryStore};
    use crate::api::{Change, Message};
    use crate::crypto::sealer::FileSealer;
    use crate::files::test_folder;
    use std::path::PathBuf;

    fn in_memory(parts: &Parts, _: Arc<Prefs>, _: &Key) -> Result<(Arc<dyn Store>, Arc<dyn Chat>)> {
        let store: Arc<dyn Store> = Arc::new(MemoryStore::default());
        Ok((store.clone(), Arc::new(MemoryChat::new(store, parts.clock.clone()))))
    }

    fn session_with(name: &str, opener: Opener) -> (Session, PathBuf) {
        let dir = test_folder(name);
        let mut parts = fakes::parts(dir.clone());
        parts.sealer = Arc::new(FileSealer::new(&dir));
        (again(&parts, opener), dir)
    }

    fn again(parts: &Parts, opener: Opener) -> Session {
        let mut s = Session::new(parts);
        s.vault = Vault::new(&parts.folder, parts.sealer.clone()).with_cost(crate::vault::CHEAP);
        s.opener = opener;
        s
    }

    #[test]
    fn nothing_is_open_before_the_passphrase_or_after_a_full_lock() {
        let (s, dir) = session_with("session", in_memory);
        assert_eq!(s.vault(), VaultState::Missing);
        assert!(matches!((s.store(), s.chat(), s.calls(), s.pet()), (Err(Fault::Locked), Err(Fault::Locked), Err(Fault::Locked), Err(Fault::Locked))));
        s.create("kadal karai sunset").unwrap();
        assert_eq!(s.vault(), VaultState::Open);
        assert!(s.create("another passphrase").is_err());
        let store = s.store().unwrap();
        store.commit(vec![Change::AddMessage(Message::mine(crate::api::new_uid(), 1, "hello"))]).unwrap();
        let (pet, cache) = (s.pet().unwrap(), s.cache());
        assert!(Arc::ptr_eq(&pet, &s.pet().unwrap()));

        s.quick_lock();
        assert_eq!(s.vault(), VaultState::Open);
        assert_eq!(s.store().unwrap().count(), Ok(1));
        assert!(!Arc::ptr_eq(&pet, &s.pet().unwrap()), "the pet's memory was dropped");
        assert!(!Arc::ptr_eq(&cache, &s.cache()));

        s.lock_fully();
        s.lock_fully();
        assert_eq!(s.vault(), VaultState::Locked);
        assert_eq!(store.count(), Err(Fault::Locked), "handles kept by others are closed too");
        assert!(matches!(s.chat(), Err(Fault::Locked)));

        assert_eq!(s.unlock("wrong passphrase"), Ok(false));
        assert_eq!(s.vault(), VaultState::Locked);
        assert_eq!(s.unlock("kadal karai sunset"), Ok(true));
        assert_eq!(s.vault(), VaultState::Open);
        let first = s.store().unwrap();
        assert_eq!(s.unlock("kadal karai sunset"), Ok(true));
        assert!(Arc::ptr_eq(&first, &s.store().unwrap()), "not opened twice");
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn the_passphrase_can_be_checked_and_changed() {
        let (s, dir) = session_with("session-change", in_memory);
        s.create("old passphrase here").unwrap();
        assert_eq!(s.check("old passphrase here"), Ok(true));
        assert_eq!(s.check("not this one"), Ok(false));
        assert_eq!(s.change_passphrase("not this one", "new passphrase here"), Ok(false));
        assert_eq!(s.change_passphrase("old passphrase here", "new passphrase here"), Ok(true));
        s.lock_fully();
        assert_eq!(s.unlock("old passphrase here"), Ok(false));
        assert_eq!(s.unlock("new passphrase here"), Ok(true));
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn data_that_does_not_open_leaves_the_vault_locked_and_nothing_deleted() {
        fn damaged(_: &Parts, _: Arc<Prefs>, _: &Key) -> Result<(Arc<dyn Store>, Arc<dyn Chat>)> {
            Err(Fault::Damaged)
        }
        let (s, dir) = session_with("session-damaged", damaged);
        assert_eq!(s.create("kadal karai sunset"), Err(Fault::Damaged));
        assert_eq!(s.vault(), VaultState::Locked);
        assert_eq!(s.unlock("kadal karai sunset"), Err(Fault::Damaged));
        assert!(dir.join("v.bin").exists());
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_full_lock_while_opening_stays_locked() {
        static LOCK: Mutex<Option<Arc<Session>>> = Mutex::new(None);
        fn slow(parts: &Parts, prefs: Arc<Prefs>, key: &Key) -> Result<(Arc<dyn Store>, Arc<dyn Chat>)> {
            // The person presses "Lock fully" while the data is being read.
            if let Some(s) = LOCK.lock().unwrap().take() {
                s.lock_fully();
            }
            in_memory(parts, prefs, key)
        }
        let (s, dir) = session_with("session-race", slow);
        let s = Arc::new(s);
        *LOCK.lock().unwrap() = Some(s.clone());
        assert_eq!(s.create("kadal karai sunset"), Err(Fault::Locked));
        assert_eq!(s.vault(), VaultState::Locked);
        assert_eq!(s.unlock("kadal karai sunset"), Ok(true));
        std::fs::remove_dir_all(dir).unwrap();
    }
}
