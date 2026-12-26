//! A device key in a file: the [`Sealer`] for systems whose key store Sol cannot use yet.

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
}
