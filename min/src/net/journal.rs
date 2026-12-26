//! Remembers used one-time numbers on the disk, so that a recorded request cannot be sent again, not
//! even after a restart.

use std::collections::HashMap;
use std::fs::{self, File, OpenOptions};
use std::io::{Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};

use crate::api::{Fault, Millis, Result};
use crate::crypto;
use crate::net::peer_auth::{in_window, WINDOW};

/// Expiry (8 bytes, big-endian) and SHA-256 of `sender:nonce` (32).
const RECORD: usize = 40;
const MOST: usize = 65_536;

pub struct Journal {
    file: PathBuf,
    seen: HashMap<[u8; 32], Millis>,
    /// Records in the file, dead ones too.
    records: usize,
    /// When the dead ones were last dropped.
    pruned: Millis,
}

impl Journal {
    /// Cuts off a torn last record and drops the ones that are over.
    pub fn open(file: &Path, now: Millis) -> Result<Self> {
        if let Some(dir) = file.parent() {
            fs::create_dir_all(dir)?;
        }
        let bytes = match fs::read(file) {
            Ok(b) => b,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => vec![],
            Err(e) => return Err(e.into()),
        };
        if bytes.len() > MOST * RECORD {
            return Err(Fault::Damaged);
        }
        let mut seen = HashMap::new();
        for record in bytes.as_chunks::<RECORD>().0 {
            let expiry = Millis::from_be_bytes(record[..8].try_into().expect("8 bytes"));
            let digest: [u8; 32] = record[8..].try_into().expect("32 bytes");
            if expiry >= now {
                let kept = seen.entry(digest).or_insert(expiry);
                *kept = (*kept).max(expiry);
            }
        }
        let mut journal = Journal { file: file.to_path_buf(), seen, records: bytes.len() / RECORD, pruned: now };
        if journal.records != journal.seen.len() || bytes.len() % RECORD != 0 {
            journal.rewrite()?;
        }
        Ok(journal)
    }

    /// `Ok(true)` once per sender and nonce, within the time window; on the disk when it returns.
    /// An error when 65,536 are remembered: then refuse the request.
    pub fn claim(&mut self, sender: &str, nonce: &str, time: Millis, now: Millis) -> Result<bool> {
        if !in_window(now, time) {
            return Ok(false);
        }
        let digest = crypto::sha256(format!("{sender}:{nonce}").as_bytes());
        if self.seen.get(&digest).is_some_and(|expiry| *expiry >= now) {
            return Ok(false);
        }
        // Now and then, and when the file is full.
        if now - self.pruned >= WINDOW || self.records >= MOST {
            self.prune(now)?;
        }
        if self.records >= self.seen.len() + 256 || self.records >= MOST {
            self.rewrite()?;
        }
        if self.records >= MOST {
            return Err(Fault::Other("Too many requests to remember.".into()));
        }
        let expiry = now + 2 * WINDOW;
        let mut f = private(OpenOptions::new().write(true).create(true).truncate(false)).open(&self.file)?;
        f.seek(SeekFrom::Start((self.records * RECORD) as u64))?;
        f.write_all(&record(&digest, expiry))?;
        f.sync_data()?;
        self.seen.insert(digest, expiry);
        self.records += 1;
        Ok(true)
    }

    pub fn prune(&mut self, now: Millis) -> Result<()> {
        self.pruned = now;
        let before = self.seen.len();
        self.seen.retain(|_, expiry| *expiry >= now);
        if self.seen.len() < before {
            self.rewrite()?;
        }
        Ok(())
    }

    /// Writes what is remembered to a new file and puts it in the old one's place.
    fn rewrite(&mut self) -> Result<()> {
        let part = self.file.with_extension("part");
        let bytes: Vec<u8> = self.seen.iter().flat_map(|(d, e)| record(d, *e)).collect();
        let _ = fs::remove_file(&part);
        let mut f: File = private(OpenOptions::new().write(true).create_new(true)).open(&part)?;
        f.write_all(&bytes)?;
        f.sync_all()?;
        drop(f);
        fs::rename(&part, &self.file)?;
        self.records = self.seen.len();
        Ok(())
    }
}

/// Only the owner can read a new file.
fn private(options: &mut OpenOptions) -> &mut OpenOptions {
    #[cfg(unix)]
    std::os::unix::fs::OpenOptionsExt::mode(options, 0o600);
    options
}

fn record(digest: &[u8; 32], expiry: Millis) -> [u8; RECORD] {
    let mut out = [0; RECORD];
    out[..8].copy_from_slice(&expiry.to_be_bytes());
    out[8..].copy_from_slice(digest);
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::files::test_folder;

    const NOW: Millis = 1_766_418_000_000;

    #[test]
    fn a_repeat_is_refused_even_after_a_restart() {
        let file = test_folder("journal").join("nonces.bin");
        let mut j = Journal::open(&file, NOW).unwrap();
        assert!(j.claim("a", "n", NOW, NOW).unwrap());
        assert!(!j.claim("a", "n", NOW, NOW + 1_000).unwrap());
        assert!(j.claim("b", "n", NOW, NOW).unwrap(), "another sender is another request");
        let mut again = Journal::open(&file, NOW + 2_000).unwrap();
        assert!(!again.claim("a", "n", NOW, NOW + 2_000).unwrap());
        assert!(!again.claim("a", "m", NOW - WINDOW - 1, NOW).unwrap(), "outside the window");
    }

    #[test]
    fn a_torn_end_is_cut_and_old_ones_go() {
        let file = test_folder("journal_torn").join("nonces.bin");
        let mut j = Journal::open(&file, NOW).unwrap();
        j.claim("a", "1", NOW, NOW).unwrap();
        j.claim("a", "2", NOW, NOW).unwrap();
        fs::OpenOptions::new().append(true).open(&file).unwrap().write_all(&[1, 2, 3]).unwrap();
        let mut j = Journal::open(&file, NOW).unwrap();
        assert_eq!(fs::metadata(&file).unwrap().len(), 80);
        assert!(!j.claim("a", "1", NOW, NOW).unwrap());
        let later = NOW + 2 * WINDOW + 1;
        j.prune(later).unwrap();
        assert_eq!(fs::metadata(&file).unwrap().len(), 0);
        assert_eq!(Journal::open(&file, later).unwrap().seen.len(), 0);
    }

    #[test]
    fn dead_records_go_by_themselves_and_a_full_one_refuses() {
        let file = test_folder("journal_full").join("nonces.bin");
        let mut j = Journal::open(&file, NOW).unwrap();
        for n in 0..256u32 {
            j.claim("a", &n.to_string(), NOW, NOW).unwrap();
        }
        let later = NOW + 2 * WINDOW + 1;
        for n in 0..3u32 {
            j.claim("b", &n.to_string(), later, later).unwrap();
        }
        assert!(j.records <= 4 && fs::metadata(&file).unwrap().len() <= 160);
        // A full file of living records: nothing more is taken.
        for n in 0..MOST as u32 {
            j.seen.insert(crypto::sha256(&n.to_be_bytes()), later + 2 * WINDOW);
        }
        j.records = MOST;
        j.pruned = later;
        assert!(j.claim("c", "x", later, later).is_err());
        fs::write(&file, vec![0; (MOST + 1) * RECORD]).unwrap();
        assert!(Journal::open(&file, later).is_err());
    }
}
