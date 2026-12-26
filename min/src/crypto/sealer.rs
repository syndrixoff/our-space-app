//! The device key: in the key store of the system, or in a file where there is none.

use std::fs;
use std::io::ErrorKind;
use std::path::PathBuf;
use std::sync::Mutex;

use zeroize::Zeroizing;

use crate::api::{Fault, Result, Sealer};
use crate::crypto::{self, Key};

/// Two threads must not both make the key.
static MAKING: Mutex<()> = Mutex::new(());

/// Keeps a random key in `device.key` in Sol's folder, made at the first use. Someone who copies the
/// whole folder has the key too, so `bound_to_device` is false.
pub struct FileSealer {
    file: PathBuf,
}

impl FileSealer {
    pub fn new(folder: &std::path::Path) -> Self {
        FileSealer { file: folder.join("device.key") }
    }

    /// The key in the file, or `None` when there is no file. A file of another size is damage and is
    /// never written over: all that was sealed depends on it.
    fn read(&self) -> Result<Option<Key>> {
        match fs::read(&self.file).map(Zeroizing::new) {
            Ok(bytes) => {
                let mut key = Zeroizing::new([0u8; 32]);
                if bytes.len() != key.len() {
                    return Err(Fault::Damaged);
                }
                key.copy_from_slice(&bytes);
                Ok(Some(key))
            }
            Err(e) if e.kind() == ErrorKind::NotFound => Ok(None),
            Err(e) => Err(e.into()),
        }
    }

    fn read_or_make(&self) -> Result<Key> {
        let _one = MAKING.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(key) = self.read()? {
            return Ok(key);
        }
        let key = Zeroizing::new(crypto::random::<32>());
        crate::files::write(&self.file, key.as_slice())?;
        Ok(key)
    }
}

impl Sealer for FileSealer {
    fn seal(&self, purpose: &str, plain: &[u8]) -> Result<Vec<u8>> {
        Ok(crypto::seal(&*self.read_or_make()?, purpose, plain))
    }
    fn open(&self, purpose: &str, sealed: &[u8]) -> Result<Vec<u8>> {
        // Opening never makes a key: a new one could open nothing.
        crypto::open(&*self.read()?.ok_or(Fault::Damaged)?, purpose, sealed)
    }
    fn bound_to_device(&self) -> bool {
        false
    }
}

/// Where the system keeps a small secret. Only [`min_ui::Secret`] and the tests' stand-in are one.
pub trait Safe: Send + Sync {
    /// `None`: nothing was kept. An error: it cannot be had now.
    fn get(&self) -> std::result::Result<Option<Zeroizing<Vec<u8>>>, String>;
    fn set(&self, bytes: &[u8]) -> std::result::Result<(), String>;
    fn delete(&self);
    /// Whether the system's key store guards what was set, and not a plain file.
    fn protected(&self) -> bool;
}

impl Safe for min_ui::Secret {
    fn get(&self) -> std::result::Result<Option<Zeroizing<Vec<u8>>>, String> {
        min_ui::Secret::get(self).map(|b| b.map(Zeroizing::new))
    }
    fn set(&self, bytes: &[u8]) -> std::result::Result<(), String> {
        min_ui::Secret::set(self, bytes)
    }
    fn delete(&self) {
        let _ = min_ui::Secret::delete(self);
    }
    fn protected(&self) -> bool {
        min_ui::Secret::protected(self)
    }
}

/// Files that nobody can open without the key they were sealed with.
const SEALED: [&str; 2] = ["v.bin", "settings.dat"];
const LOST: &str = "This device's key for Sol is gone, so what is kept here cannot be opened. A backup can be restored on a fresh install.";

/// Keeps the key in the system's key store: the Keystore on Android, the Keychain, DPAPI or the
/// keyring on computers. Where there is none it stays in `device.key`, as [`FileSealer`] does. A key
/// found there moves to the key store, and its file goes only once the store gave the same key back.
pub struct StoreSealer<S = min_ui::Secret> {
    safe: S,
    file: FileSealer,
    folder: PathBuf,
    /// Asking the store takes time and may ask the person, so once is enough.
    key: Mutex<Option<Key>>,
}

impl StoreSealer {
    pub fn new(folder: &std::path::Path) -> Self {
        Self::with(min_ui::secret("device-key"), folder)
    }
}

impl<S: Safe> StoreSealer<S> {
    fn with(safe: S, folder: &std::path::Path) -> Self {
        StoreSealer { safe, file: FileSealer::new(folder), folder: folder.into(), key: Mutex::new(None) }
    }

    fn in_store(&self) -> Result<Option<Key>> {
        let kept = self.safe.get().map_err(|why| Fault::Other(format!("The device's key store did not answer: {why}")))?;
        kept.map(|bytes| <[u8; 32]>::try_from(bytes.as_slice()).map(Zeroizing::new).map_err(|_| Fault::Damaged)).transpose()
    }

    /// Puts the key in the store. False when it is not surely there and guarded.
    fn move_in(&self, key: &Key) -> bool {
        // Another key in there belongs to other data: it is not written over.
        match self.in_store() {
            Ok(None) => {}
            Ok(Some(there)) => return self.safe.protected() && there == *key,
            Err(_) => return false,
        }
        let safe = self.safe.set(key.as_slice()).is_ok() && self.safe.protected() && self.in_store().is_ok_and(|k| k.as_ref() == Some(key));
        if !safe && !self.safe.protected() {
            // An unguarded copy elsewhere helps nobody.
            self.safe.delete();
        }
        safe
    }

    fn key(&self, make: bool) -> Result<Key> {
        let mut held = self.key.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(key) = &*held {
            return Ok(key.clone());
        }
        let key = match self.file.read()? {
            Some(key) => {
                if self.move_in(&key) {
                    let _ = fs::remove_file(&self.file.file);
                }
                key
            }
            None => match self.in_store()? {
                Some(key) => key,
                // A new key could open none of what is there.
                None if SEALED.iter().any(|f| !matches!(self.folder.join(f).try_exists(), Ok(false))) => return Err(Fault::Other(LOST.into())),
                None if !make => return Err(Fault::Damaged),
                None => {
                    let key = Zeroizing::new(crypto::random::<32>());
                    if !self.move_in(&key) {
                        crate::files::write(&self.file.file, key.as_slice())?;
                    }
                    key
                }
            },
        };
        *held = Some(key.clone());
        Ok(key)
    }
}

impl<S: Safe> Sealer for StoreSealer<S> {
    fn seal(&self, purpose: &str, plain: &[u8]) -> Result<Vec<u8>> {
        Ok(crypto::seal(&*self.key(true)?, purpose, plain))
    }
    fn open(&self, purpose: &str, sealed: &[u8]) -> Result<Vec<u8>> {
        crypto::open(&*self.key(false)?, purpose, sealed)
    }
    fn bound_to_device(&self) -> bool {
        self.safe.protected() && matches!(self.file.file.try_exists(), Ok(false))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::files::test_folder;

    #[test]
    fn what_was_sealed_opens_after_a_restart_and_not_elsewhere() {
        let (a, b) = (test_folder("sealer-a"), test_folder("sealer-b"));
        let sealed = FileSealer::new(&a).seal("p", b"data").unwrap();
        assert_eq!(FileSealer::new(&a).open("p", &sealed).unwrap(), b"data");
        assert_eq!(FileSealer::new(&a).open("q", &sealed), Err(Fault::Damaged));
        assert_eq!(FileSealer::new(&b).open("p", &sealed), Err(Fault::Damaged));
        assert!(!b.join("device.key").exists(), "opening makes no key");
        FileSealer::new(&b).seal("p", b"other").unwrap();
        assert_eq!(FileSealer::new(&b).open("p", &sealed), Err(Fault::Damaged));
        assert!(!FileSealer::new(&a).bound_to_device());
        fs::remove_dir_all(a).unwrap();
        fs::remove_dir_all(b).unwrap();
    }

    #[test]
    fn a_damaged_key_file_is_left_alone() {
        let dir = test_folder("sealer-damaged");
        crate::files::write(&dir.join("device.key"), b"short").unwrap();
        let sealer = FileSealer::new(&dir);
        assert_eq!(sealer.seal("p", b"data"), Err(Fault::Damaged));
        assert_eq!(sealer.open("p", &[0; 40]), Err(Fault::Damaged));
        assert_eq!(fs::read(dir.join("device.key")).unwrap(), b"short");
        fs::remove_dir_all(dir).unwrap();
    }

    /// A key store in memory that can be missing, silent or lose what it was given.
    #[derive(Clone, Default)]
    struct Shelf(std::sync::Arc<Mutex<Inside>>);
    #[derive(Default)]
    struct Inside {
        kept: Option<Vec<u8>>,
        absent: bool,
        silent: bool,
        forgets: bool,
    }
    impl Shelf {
        fn is(f: impl FnOnce(&mut Inside)) -> Self {
            let b = Self::default();
            f(&mut b.0.lock().unwrap());
            b
        }
    }
    impl Safe for Shelf {
        fn get(&self) -> std::result::Result<Option<Zeroizing<Vec<u8>>>, String> {
            let i = self.0.lock().unwrap();
            if i.silent { Err("locked".into()) } else { Ok(i.kept.clone().map(Zeroizing::new)) }
        }
        fn set(&self, bytes: &[u8]) -> std::result::Result<(), String> {
            let mut i = self.0.lock().unwrap();
            if i.silent {
                return Err("locked".into());
            }
            i.kept = (!i.forgets).then(|| bytes.to_vec());
            Ok(())
        }
        fn delete(&self) {
            self.0.lock().unwrap().kept = None;
        }
        fn protected(&self) -> bool {
            let i = self.0.lock().unwrap();
            i.kept.is_some() && !i.absent
        }
    }

    #[test]
    fn a_new_key_goes_to_the_key_store_and_to_no_file() {
        let (dir, safe) = (test_folder("store-new"), Shelf::default());
        let sealer = StoreSealer::with(safe.clone(), &dir);
        assert!(sealer.open("p", &[0; 40]).is_err() && safe.0.lock().unwrap().kept.is_none(), "opening makes no key");
        let sealed = sealer.seal("p", b"data").unwrap();
        assert!(sealer.bound_to_device() && !dir.join("device.key").exists());
        assert_eq!(StoreSealer::with(safe, &dir).open("p", &sealed).unwrap(), b"data", "after a restart");
        // The copied folder, on a device with another key store.
        assert!(StoreSealer::with(Shelf::default(), &dir).open("p", &sealed).is_err());
        assert!(!dir.exists(), "nothing was written to the disk");
    }

    #[test]
    fn an_old_key_file_moves_in_and_still_opens_everything() {
        let (dir, safe) = (test_folder("store-move"), Shelf::default());
        let sealed = FileSealer::new(&dir).seal("p", b"data").unwrap();
        crate::files::write(&dir.join("v.bin"), &sealed).unwrap();
        assert_eq!(StoreSealer::with(safe.clone(), &dir).open("p", &sealed).unwrap(), b"data");
        assert!(!dir.join("device.key").exists());
        assert_eq!(StoreSealer::with(safe, &dir).open("p", &sealed).unwrap(), b"data");
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn the_key_file_stays_when_the_store_does_not_surely_have_it() {
        for (n, safe) in [Shelf::is(|i| i.absent = true), Shelf::is(|i| i.silent = true), Shelf::is(|i| i.forgets = true), Shelf::is(|i| i.kept = Some(vec![7; 32]))].into_iter().enumerate() {
            let dir = test_folder(&format!("store-stays-{n}"));
            let sealed = FileSealer::new(&dir).seal("p", b"data").unwrap();
            for _ in 0..2 {
                let sealer = StoreSealer::with(safe.clone(), &dir);
                assert_eq!(sealer.open("p", &sealed).unwrap(), b"data", "{n}");
                assert!(!sealer.bound_to_device() && dir.join("device.key").exists(), "{n}");
            }
            fs::remove_dir_all(dir).unwrap();
        }
    }

    #[test]
    fn no_new_key_is_made_over_data_that_is_there() {
        let dir = test_folder("store-lost");
        let safe = Shelf::default();
        let sealed = StoreSealer::with(safe.clone(), &dir).seal("p", b"data").unwrap();
        crate::files::write(&dir.join("v.bin"), &sealed).unwrap();
        // Silent is not gone: it says so, and works again later.
        safe.0.lock().unwrap().silent = true;
        let sealer = StoreSealer::with(safe.clone(), &dir);
        assert!(matches!(sealer.open("p", &sealed), Err(Fault::Other(w)) if w.contains("did not answer")));
        assert!(sealer.seal("p", b"x").is_err() && !dir.join("device.key").exists());
        safe.0.lock().unwrap().silent = false;
        assert_eq!(sealer.open("p", &sealed).unwrap(), b"data");
        safe.delete();
        let sealer = StoreSealer::with(safe, &dir);
        assert_eq!(sealer.seal("p", b"x"), Err(Fault::Other(LOST.into())));
        assert_eq!(sealer.open("p", &sealed), Err(Fault::Other(LOST.into())));
        fs::remove_dir_all(dir).unwrap();
    }
}
