//! The digits that open Sol.
//!
//! This is a door, not a lock: it hides the app. Only a random salt and a scrypt digest are kept,
//! sealed to this device, so the file does not show the code. Where the device key is only a file,
//! someone who copies the whole folder can still try all codes in time. What is behind the door
//! needs its own passphrase.

use std::io;
use std::path::PathBuf;
use std::sync::Arc;

use scrypt::{scrypt, Params};
use zeroize::Zeroizing;

use crate::api::{Fault, Sealer};
use crate::crypto;

pub const MIN_LENGTH: usize = 6;
pub const MAX_LENGTH: usize = 12;
const SALT: usize = 32;
const DIGEST: usize = 32;
const PURPOSE: &str = "sol-door-v1";

/// Whether the code has the right shape: 6 to 12 digits and nothing else.
pub fn is_valid(code: &str) -> bool {
    (MIN_LENGTH..=MAX_LENGTH).contains(&code.len()) && code.bytes().all(|b| b.is_ascii_digit())
}

/// The chosen code, kept in one file: the salt and the digest, sealed.
pub struct SecretCode {
    file: PathBuf,
    sealer: Arc<dyn Sealer>,
}

impl SecretCode {
    pub fn new(file: PathBuf, sealer: Arc<dyn Sealer>) -> Self {
        SecretCode { file, sealer }
    }

    /// Only a file that is surely not there counts as "no code yet". One that is damaged or
    /// cannot be read must ask for a code, never the setup screen.
    pub fn is_set(&self) -> bool {
        !matches!(self.file.try_exists(), Ok(false))
    }

    /// Slow.
    pub fn set(&self, code: &str) -> io::Result<()> {
        if !is_valid(code) {
            return Err(io::ErrorKind::InvalidInput.into());
        }
        let mut bytes = crypto::random::<SALT>().to_vec();
        let digest = digest(code, &bytes);
        bytes.extend_from_slice(&digest);
        let sealed = self.sealer.seal(PURPOSE, &bytes).map_err(io::Error::other)?;
        crate::files::write(&self.file, &sealed)
    }

    /// Slow. An error only when the device's key store does not answer: then nobody can tell.
    pub fn check(&self, code: &str) -> crate::api::Result<bool> {
        if !is_valid(code) {
            return Ok(false);
        }
        let Ok(sealed) = std::fs::read(&self.file) else { return Ok(false) };
        match self.sealer.open(PURPOSE, &sealed) {
            Ok(b) if b.len() == SALT + DIGEST => Ok(crypto::same(&b[SALT..], &digest(code, &b[..SALT]))),
            Ok(_) | Err(Fault::Damaged) => Ok(false),
            Err(silent) => Err(silent),
        }
    }

    #[cfg(test)]
    pub fn matches(&self, code: &str) -> bool {
        self.check(code).unwrap()
    }
}

fn digest(code: &str, salt: &[u8]) -> [u8; DIGEST] {
    // Slow and memory-hungry on purpose: six digits are only a million guesses.
    let params = Params::new(14, 8, 1).expect("valid scrypt parameters");
    let mut out = [0u8; DIGEST];
    let secret = Zeroizing::new(format!("{PURPOSE}:{code}"));
    scrypt(secret.as_bytes(), salt, &params, &mut out).expect("32-byte output");
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::sealer::FileSealer;
    use crate::files::test_folder;
    use std::path::Path;

    fn at(dir: &Path, name: &str) -> SecretCode {
        SecretCode::new(dir.join(name), Arc::new(FileSealer::new(dir)))
    }

    #[test]
    fn the_code_is_still_there_after_a_restart() {
        let dir = test_folder("restart");
        let code = at(&dir, "c.dat");
        assert!(!code.is_set());
        assert!(!code.matches("482913"));
        code.set("482913").unwrap();
        let again = at(&dir, "c.dat");
        assert!(again.is_set());
        assert!(again.matches("482913"));
        assert!(!again.matches("482914"));
        assert!(!again.matches("4829130"));
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn the_file_does_not_show_the_code_and_differs_each_time() {
        let dir = test_folder("salt");
        at(&dir, "a.dat").set("482913").unwrap();
        at(&dir, "b.dat").set("482913").unwrap();
        let (a, b) = (std::fs::read(dir.join("a.dat")).unwrap(), std::fs::read(dir.join("b.dat")).unwrap());
        assert!(!a.windows(6).any(|w| w == b"482913"));
        assert_ne!(a, b);
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_file_from_another_device_opens_for_nobody() {
        let (a, b) = (test_folder("door-a"), test_folder("door-b"));
        at(&a, "c.dat").set("482913").unwrap();
        at(&b, "c.dat").set("111111").unwrap();
        std::fs::copy(a.join("c.dat"), b.join("c.dat")).unwrap();
        assert!(at(&b, "c.dat").is_set());
        assert!(!at(&b, "c.dat").matches("482913"));
        std::fs::remove_dir_all(a).unwrap();
        std::fs::remove_dir_all(b).unwrap();
    }

    #[test]
    fn a_damaged_file_shows_the_cover_and_opens_for_nobody() {
        let dir = test_folder("damaged");
        for bytes in [&b""[..], b"short", &[0; 92]] {
            crate::files::write(&dir.join("c.dat"), bytes).unwrap();
            assert!(at(&dir, "c.dat").is_set());
            assert!(!at(&dir, "c.dat").matches("482913"));
        }
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn rejects_codes_that_are_too_short_long_or_not_digits() {
        for bad in ["12345", "1234567890123", "12a456", "", "١٢٣٤٥٦"] {
            assert!(!is_valid(bad));
        }
        let dir = test_folder("shape");
        let code = at(&dir, "c.dat");
        assert!(code.set("123").is_err());
        assert!(!code.is_set());
    }
}
