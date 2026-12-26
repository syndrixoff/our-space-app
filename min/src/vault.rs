//! The vault file: the data key, wrapped by the passphrase and sealed to this device.

use std::fs;
use std::io::ErrorKind;
use std::path::PathBuf;
use std::sync::Arc;

use zeroize::Zeroizing;

use crate::api::{Fault, Result, Sealer};
use crate::crypto::{self, Cost, Key};

pub const MIN_PASSPHRASE: usize = 8;

/// The layout, and with it the way a passphrase is normalised. Another way needs another number, so
/// that old vaults still open.
const VERSION: u8 = 1;
const SALT: usize = 16;
/// The data key (32) with its nonce (12) and tag (16).
const WRAPPED: usize = 60;
/// Version, log_n, r, p, salt, wrapped key.
const INNER: usize = 1 + 1 + 4 + 4 + SALT + WRAPPED;
const FILE_PURPOSE: &str = "sol-vault-file-v1";
const KEY_PURPOSE: &str = "sol-vault-key-v1";
const KEK_PURPOSE: &str = "sol-vault-kek-v1";

pub struct Vault {
    file: PathBuf,
    sealer: Arc<dyn Sealer>,
    /// For writing. Reading takes the cost that is in the file.
    cost: Cost,
}

impl Vault {
    pub fn new(folder: &std::path::Path, sealer: Arc<dyn Sealer>) -> Self {
        Vault { file: folder.join("v.bin"), sealer, cost: Cost::PASSPHRASE }
    }
    #[cfg(test)]
    /// Another cost for what is written from now on. Tests use a cheap one.
    pub fn with_cost(mut self, cost: Cost) -> Self {
        self.cost = cost;
        self
    }
    pub fn exists(&self) -> bool {
        !matches!(self.file.try_exists(), Ok(false))
    }
    /// What is wrong with a new passphrase, as a sentence to show, or `None`. In this order: at least
    /// 8 characters, not only digits, not blank. Quick.
    pub fn problem(passphrase: &str) -> Option<&'static str> {
        if normalise(passphrase).chars().count() < MIN_PASSPHRASE {
            Some("Use at least 8 characters.")
        } else if passphrase.chars().all(char::is_numeric) {
            Some("Use letters or words, not only numbers.")
        } else if passphrase.trim().is_empty() {
            Some("Use letters or words.")
        } else {
            None
        }
    }
    /// Makes the vault with a fresh data key. An error if there is one already. Slow.
    pub fn create(&self, passphrase: &str) -> Result<Key> {
        if self.exists() {
            return Err(Fault::Other("There is a vault already.".into()));
        }
        let key = Zeroizing::new(crypto::random::<32>());
        self.write(passphrase, &key)?;
        Ok(key)
    }
    /// `Ok(None)`: wrong passphrase. An error: this device cannot open the file at all. Slow.
    pub fn unlock(&self, passphrase: &str) -> Result<Option<Key>> {
        let bytes = fs::read(&self.file).map_err(|e| if e.kind() == ErrorKind::NotFound { Fault::Other("There is no vault yet.".into()) } else { e.into() })?;
        let inner = self.sealer.open(FILE_PURPOSE, &bytes)?;
        if inner.len() != INNER || inner[0] != VERSION {
            return Err(Fault::Damaged);
        }
        let number = |at: usize| u32::from_be_bytes(inner[at..at + 4].try_into().expect("4 bytes"));
        let cost = Cost { log_n: inner[1], r: number(2), p: number(6) };
        let (salt, wrapped) = inner[10..].split_at(SALT);
        let kek = key_for(passphrase, salt, cost)?;
        // The file itself opened, so a failure here can only be the passphrase.
        let Ok(plain) = crypto::open(&kek, KEY_PURPOSE, wrapped).map(Zeroizing::new) else { return Ok(None) };
        let mut key = Zeroizing::new([0u8; 32]);
        if plain.len() != key.len() {
            return Err(Fault::Damaged);
        }
        key.copy_from_slice(&plain);
        Ok(Some(key))
    }
    /// Wraps the same data key anew; the data stays as it is. `Ok(false)`: `old` is wrong. Slow.
    pub fn change(&self, old: &str, new: &str) -> Result<bool> {
        let Some(key) = self.unlock(old)? else { return Ok(false) };
        self.write(new, &key)?;
        Ok(true)
    }

    /// A new salt each time. The file is replaced whole: after a crash it is the old one or the new one.
    fn write(&self, passphrase: &str, key: &Key) -> Result<()> {
        if let Some(problem) = Self::problem(passphrase) {
            return Err(Fault::Other(problem.into()));
        }
        let salt = crypto::random::<SALT>();
        let wrapped = crypto::seal(&*key_for(passphrase, &salt, self.cost)?, KEY_PURPOSE, key.as_slice());
        let mut inner = vec![VERSION, self.cost.log_n];
        inner.extend_from_slice(&self.cost.r.to_be_bytes());
        inner.extend_from_slice(&self.cost.p.to_be_bytes());
        inner.extend_from_slice(&salt);
        inner.extend_from_slice(&wrapped);
        Ok(crate::files::write(&self.file, &self.sealer.seal(FILE_PURPOSE, &inner)?)?)
    }
}

fn key_for(passphrase: &str, salt: &[u8], cost: Cost) -> Result<Key> {
    let stretched = crypto::stretch(normalise(passphrase).as_bytes(), salt, cost)?;
    Ok(crypto::derive(stretched.as_slice(), salt, KEK_PURPOSE))
}

/// Keyboards can type the same Tamil or accented text as different code points. This joins the four
/// Tamil vowel signs that come in two parts, and the accented letters of Latin-1, as Unicode's NFC
/// does. It is not all of NFC: other scripts stay as typed, until that crate is there.
pub fn normalise(text: &str) -> Zeroizing<String> {
    // A joined letter is never longer than its parts, so the string never moves.
    let mut out = Zeroizing::new(String::with_capacity(text.len()));
    for c in text.chars() {
        match out.chars().next_back().and_then(|before| joined(before, c)) {
            Some(both) => {
                out.pop();
                out.push(both);
            }
            None => out.push(c),
        }
    }
    out
}

fn joined(base: char, mark: char) -> Option<char> {
    let (bases, both) = match mark {
        '\u{bbe}' => ("\u{bc6}\u{bc7}", "\u{bca}\u{bcb}"),
        '\u{bd7}' => ("\u{bc6}\u{b92}", "\u{bcc}\u{b94}"),
        '\u{300}' => ("AEIOUaeiou", "ÀÈÌÒÙàèìòù"),
        '\u{301}' => ("AEIOUYaeiouy", "ÁÉÍÓÚÝáéíóúý"),
        '\u{302}' => ("AEIOUaeiou", "ÂÊÎÔÛâêîôû"),
        '\u{303}' => ("ANOano", "ÃÑÕãñõ"),
        '\u{308}' => ("AEIOUaeiouy", "ÄËÏÖÜäëïöüÿ"),
        '\u{30a}' => ("Aa", "Åå"),
        '\u{327}' => ("Cc", "Çç"),
        _ => return None,
    };
    both.chars().zip(bases.chars()).find(|&(_, b)| b == base).map(|(c, _)| c)
}

#[cfg(test)]
pub const CHEAP: Cost = Cost { log_n: 14, r: 1, p: 1 };

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::sealer::FileSealer;
    use crate::files::test_folder;
    use std::path::Path;

    fn vault(dir: &Path) -> Vault {
        Vault::new(dir, Arc::new(FileSealer::new(dir))).with_cost(CHEAP)
    }

    #[test]
    fn the_right_passphrase_opens_and_a_wrong_one_does_not() {
        let dir = test_folder("vault");
        assert!(!vault(&dir).exists());
        assert!(vault(&dir).unlock("anything at all").is_err());
        let key = vault(&dir).create("kadal karai sunset").unwrap();
        assert!(vault(&dir).exists());
        assert_eq!(vault(&dir).unlock("kadal karai sunset").unwrap(), Some(key));
        assert_eq!(vault(&dir).unlock("kadal karai sunrise").unwrap(), None);
        assert_eq!(vault(&dir).unlock("").unwrap(), None);
        assert!(vault(&dir).create("another passphrase").is_err(), "never written over");
        assert!(vault(&dir).unlock("kadal karai sunset").unwrap().is_some());
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn changing_the_passphrase_keeps_the_data_key() {
        let dir = test_folder("vault-change");
        let v = vault(&dir);
        let key = v.create("old passphrase here").unwrap();
        assert!(!v.change("wrong passphrase", "another passphrase").unwrap());
        assert!(v.change("old passphrase here", "short").is_err());
        assert!(v.unlock("old passphrase here").unwrap().is_some());
        assert!(v.change("old passphrase here", "new passphrase here").unwrap());
        assert_eq!(v.unlock("old passphrase here").unwrap(), None);
        assert_eq!(v.unlock("new passphrase here").unwrap(), Some(key));
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_crash_while_writing_leaves_a_vault_that_opens() {
        let dir = test_folder("vault-crash");
        let key = vault(&dir).create("kadal karai sunset").unwrap();
        std::fs::write(dir.join("v.bin.77-3.part"), [1, 2, 3]).unwrap();
        assert_eq!(vault(&dir).unlock("kadal karai sunset").unwrap(), Some(key));
        // A crash during the very first write: there is no vault, and one can be made.
        let other = test_folder("vault-first");
        std::fs::create_dir_all(&other).unwrap();
        std::fs::write(other.join("v.bin.77-0.part"), [1, 2, 3]).unwrap();
        assert!(!vault(&other).exists());
        vault(&other).create("kadal karai sunset").unwrap();
        std::fs::remove_dir_all(dir).unwrap();
        std::fs::remove_dir_all(other).unwrap();
    }

    #[test]
    fn tamil_and_accents_typed_by_different_keyboards_open_the_same_vault() {
        let dir = test_folder("vault-tamil");
        // The vowel sign can arrive as one code point (U+0BCA) or as two (U+0BC6 U+0BBE).
        let composed = "க\u{bca}ஞ்சம் மழை café";
        let decomposed = "க\u{bc6}\u{bbe}ஞ்சம் மழை cafe\u{301}";
        assert_ne!(composed, decomposed);
        let key = vault(&dir).create(decomposed).unwrap();
        assert_eq!(vault(&dir).unlock(composed).unwrap(), Some(key));
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_damaged_or_foreign_file_is_an_error_and_not_a_wrong_passphrase() {
        let dir = test_folder("vault-damaged");
        vault(&dir).create("kadal karai sunset").unwrap();
        let file = dir.join("v.bin");
        let good = std::fs::read(&file).unwrap();
        for bad in [vec![], good[..20].to_vec(), good[..good.len() - 1].to_vec(), {
            let mut x = good.clone();
            *x.last_mut().unwrap() ^= 1;
            x
        }] {
            std::fs::write(&file, &bad).unwrap();
            assert_eq!(vault(&dir).unlock("kadal karai sunset").err(), Some(Fault::Damaged));
            assert_eq!(std::fs::read(&file).unwrap(), bad, "left as it is");
        }
        std::fs::write(&file, &good).unwrap();
        let other = test_folder("vault-other-device");
        FileSealer::new(&other).seal("x", b"makes its key").unwrap();
        std::fs::copy(&file, other.join("v.bin")).unwrap();
        assert_eq!(vault(&other).unlock("kadal karai sunset").err(), Some(Fault::Damaged));
        // Sealed by this device, but not a vault: another version, size or a wild cost.
        let sealer = FileSealer::new(&dir);
        let inner = sealer.open(FILE_PURPOSE, &good).unwrap();
        for (at, value) in [(0, 2), (1, 40), (2, 255), (6, 255)] {
            let mut x = inner.clone();
            x[at] = value;
            std::fs::write(&file, sealer.seal(FILE_PURPOSE, &x).unwrap()).unwrap();
            assert_eq!(vault(&dir).unlock("kadal karai sunset").err(), Some(Fault::Damaged), "byte {at}");
        }
        std::fs::write(&file, sealer.seal(FILE_PURPOSE, &inner[..40]).unwrap()).unwrap();
        assert_eq!(vault(&dir).unlock("kadal karai sunset").err(), Some(Fault::Damaged));
        std::fs::remove_dir_all(dir).unwrap();
        std::fs::remove_dir_all(other).unwrap();
    }

    #[test]
    fn weak_passphrases_are_refused_in_order() {
        assert_eq!(Vault::problem("short"), Some("Use at least 8 characters."));
        assert_eq!(Vault::problem("e\u{301}e\u{301}e\u{301}e\u{301}"), Some("Use at least 8 characters."));
        assert_eq!(Vault::problem("1234567890"), Some("Use letters or words, not only numbers."));
        assert_eq!(Vault::problem("১২৩৪৫৬৭৮"), Some("Use letters or words, not only numbers."));
        assert_eq!(Vault::problem("        "), Some("Use letters or words."));
        assert_eq!(Vault::problem("kadal karai sunset"), None);
        assert_eq!(Vault::problem("மழை நாள் மாலை"), None);
    }
}
