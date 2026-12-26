//! The log file: sealed batches one after the other. A batch is there whole or not at all.
//!
//! The file starts with 16 random bytes that name this log and a small sealed check of the key.
//! Each batch is: its length (4 bytes), a check of that length (8 bytes), the sealed bytes. Both
//! the check and the seal hold the number of the batch, so batches cannot be moved or repeated.

use std::fs::{self, File};
use std::io::{self, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};

use zeroize::Zeroize;

use crate::api::{Fault, Result};
use crate::crypto::{self, Key};

const ID: usize = 16;
/// The key check: nonce, three bytes, tag.
const CHECK: &[u8] = b"log";
const HEAD: usize = ID + 12 + 3 + 16;
/// Length and its check, in front of each batch.
const FRONT: usize = 4 + 8;

pub struct Log {
    path: PathBuf,
    file: File,
    key: Key,
    id: [u8; ID],
    /// Number of the next batch.
    next: u64,
    /// Bytes of whole batches and the head: where the next one goes.
    end: u64,
    /// A write failed and could not be taken back: nothing more may be added.
    broken: bool,
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn purpose(id: &[u8; ID], number: u64) -> String {
    format!("sol-log-v1 {} {number}", hex(id))
}

fn head_purpose(id: &[u8; ID]) -> String {
    format!("sol-log-head-v1 {}", hex(id))
}

fn length_check(id: &[u8; ID], number: u64, length: &[u8]) -> [u8; 8] {
    let all = [&b"sol-log-length"[..], id, &number.to_be_bytes(), length].concat();
    crypto::sha256(&all)[..8].try_into().expect("eight of 32")
}

/// The length of the batch that starts here, if its front is as written.
fn length_at(bytes: &[u8], at: usize, id: &[u8; ID], number: u64) -> Option<usize> {
    let front = bytes.get(at..at + FRONT)?;
    (front[4..] == length_check(id, number, &front[..4])).then(|| u32::from_be_bytes(front[..4].try_into().expect("four")) as usize)
}

/// Makes the change of a file's name last through a power cut.
pub fn sync_folder(file: &Path) -> io::Result<()> {
    #[cfg(unix)]
    if let Some(dir) = file.parent() {
        File::open(dir)?.sync_all()?;
    }
    let _ = file;
    Ok(())
}

fn head(key: &Key) -> ([u8; ID], Vec<u8>) {
    let id: [u8; ID] = crypto::random();
    let mut bytes = id.to_vec();
    bytes.extend_from_slice(&crypto::seal(key, &head_purpose(&id), CHECK));
    (id, bytes)
}

fn frame(key: &Key, id: &[u8; ID], number: u64, batch: &[u8]) -> Result<Vec<u8>> {
    let sealed = crypto::seal(key, &purpose(id, number), batch);
    let length = u32::try_from(sealed.len()).map_err(|_| Fault::TooLarge)?.to_be_bytes();
    let mut frame = Vec::with_capacity(FRONT + sealed.len());
    frame.extend_from_slice(&length);
    frame.extend_from_slice(&length_check(id, number, &length));
    frame.extend_from_slice(&sealed);
    Ok(frame)
}

fn writer(path: &Path) -> io::Result<File> {
    fs::OpenOptions::new().write(true).open(path)
}

impl Log {
    /// Gives every batch in order to `each`, cuts off a torn last one, and is then ready for more.
    /// A wrong key or damage before the last batch is [`Fault::Damaged`] and changes nothing.
    pub fn open(path: &Path, key: &Key, each: &mut dyn FnMut(&[u8]) -> Result<()>) -> Result<Log> {
        if !path.try_exists()? {
            crate::files::write(path, &head(key).1)?;
            sync_folder(path)?;
        }
        let bytes = fs::read(path)?;
        if bytes.len() < HEAD {
            return Err(Fault::Damaged);
        }
        let id: [u8; ID] = bytes[..ID].try_into().expect("checked length");
        if crypto::open(key, &head_purpose(&id), &bytes[ID..HEAD])? != CHECK {
            return Err(Fault::Damaged);
        }
        let (mut at, mut number) = (HEAD, 0);
        while at < bytes.len() {
            let Some(length) = length_at(&bytes, at, &id, number) else {
                // Torn only if nothing was written after it: a later batch starts only when this one is safe.
                let later = (at..bytes.len()).any(|i| (1..=3).any(|k| length_at(&bytes, i, &id, number + k).is_some()));
                if later {
                    return Err(Fault::Damaged);
                }
                break;
            };
            let Some(sealed) = bytes.get(at + FRONT..at + FRONT + length) else { break };
            match crypto::open(key, &purpose(&id, number), sealed) {
                Ok(mut batch) => {
                    let done = each(&batch);
                    batch.zeroize();
                    done?;
                }
                // Parts of the last write may be missing, shown as zeros.
                Err(_) if bytes[at + FRONT + length..].iter().all(|b| *b == 0) => break,
                Err(e) => return Err(e),
            }
            at += FRONT + length;
            number += 1;
        }
        let file = writer(path)?;
        if at < bytes.len() {
            file.set_len(at as u64)?;
            file.sync_all()?;
        }
        Ok(Log { path: path.to_path_buf(), file, key: key.clone(), id, next: number, end: at as u64, broken: false })
    }

    /// Bytes in the file.
    pub fn size(&self) -> u64 {
        self.end
    }

    /// On the disk when it returns.
    pub fn append(&mut self, batch: &[u8]) -> Result<()> {
        if self.broken {
            return Err(Fault::Other("Sol could not save. Close it and open it again.".into()));
        }
        let frame = frame(&self.key, &self.id, self.next, batch)?;
        let written = (|| {
            self.file.seek(SeekFrom::Start(self.end))?;
            self.file.write_all(&frame)?;
            self.file.sync_data()
        })();
        if let Err(e) = written {
            self.broken = self.file.set_len(self.end).and_then(|()| self.file.sync_data()).is_err();
            return Err(e.into());
        }
        self.end += frame.len() as u64;
        self.next += 1;
        Ok(())
    }

    /// Writes a new log with only these batches and puts it in place of the old one in one step.
    pub fn rewrite(&mut self, batches: &mut dyn Iterator<Item = Vec<u8>>) -> Result<()> {
        let part = self.path.with_extension("new");
        let _ = fs::remove_file(&part);
        let (id, head) = head(&self.key);
        let (mut number, mut end) = (0, head.len() as u64);
        let written = (|| -> Result<File> {
            let mut open = fs::OpenOptions::new();
            open.write(true).create_new(true);
            #[cfg(unix)]
            std::os::unix::fs::OpenOptionsExt::mode(&mut open, 0o600);
            let mut file = open.open(&part)?;
            file.write_all(&head)?;
            for mut batch in batches {
                let frame = frame(&self.key, &id, number, &batch)?;
                batch.zeroize();
                file.write_all(&frame)?;
                number += 1;
                end += frame.len() as u64;
            }
            file.sync_all()?;
            fs::rename(&part, &self.path)?;
            Ok(file)
        })();
        match written {
            Ok(file) => {
                (self.file, self.id, self.next, self.end, self.broken) = (file, id, number, end, false);
                sync_folder(&self.path)?;
                Ok(())
            }
            Err(e) => {
                let _ = fs::remove_file(&part);
                Err(e)
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::files::test_folder;

    fn key(n: u8) -> Key {
        Key::new([n; 32])
    }

    fn read(path: &Path, key: &Key) -> Result<(Log, Vec<Vec<u8>>)> {
        let mut all = vec![];
        let log = Log::open(path, key, &mut |b| {
            all.push(b.to_vec());
            Ok(())
        })?;
        Ok((log, all))
    }

    /// A log with three batches, and where each ends.
    fn three(path: &Path) -> Vec<usize> {
        let (mut log, _) = read(path, &key(1)).unwrap();
        [&b"one"[..], b"two two", b"three"]
            .iter()
            .map(|b| {
                log.append(b).unwrap();
                log.size() as usize
            })
            .collect()
    }

    #[test]
    fn batches_come_back_in_order_and_nothing_is_readable() {
        let dir = test_folder("log-order");
        let path = dir.join("l");
        three(&path);
        let bytes = fs::read(&path).unwrap();
        assert!(!bytes.windows(3).any(|w| w == b"two"));
        let (mut log, all) = read(&path, &key(1)).unwrap();
        assert_eq!(all, [&b"one"[..], b"two two", b"three"]);
        log.append(b"four").unwrap();
        assert_eq!(read(&path, &key(1)).unwrap().1.len(), 4);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_torn_last_batch_is_cut_off_wherever_it_tore() {
        let dir = test_folder("log-torn");
        let path = dir.join("l");
        let ends = three(&path);
        let whole = fs::read(&path).unwrap();
        for cut in ends[1] + 1..ends[2] {
            // Cut short, and the same length with the rest never written.
            for torn in [whole[..cut].to_vec(), [&whole[..cut], &vec![0; ends[2] - cut][..]].concat()] {
                fs::write(&path, &torn).unwrap();
                if torn == whole {
                    continue;
                }
                let (mut log, all) = read(&path, &key(1)).unwrap();
                assert_eq!((all.len(), log.size() as usize), (2, ends[1]), "cut at {cut}");
                log.append(b"again").unwrap();
                assert_eq!(read(&path, &key(1)).unwrap().1.len(), 3);
            }
        }
        // Only the front of the last batch lost.
        let mut lost = whole.clone();
        lost[ends[1]..ends[1] + FRONT].fill(0);
        fs::write(&path, &lost).unwrap();
        assert_eq!(read(&path, &key(1)).unwrap().1.len(), 2);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn damage_before_the_end_and_a_wrong_key_delete_nothing() {
        let dir = test_folder("log-damage");
        let path = dir.join("l");
        let ends = three(&path);
        let whole = fs::read(&path).unwrap();
        let fails = |bytes: &[u8], k: u8| {
            fs::write(&path, bytes).unwrap();
            assert_eq!(read(&path, &key(k)).err(), Some(Fault::Damaged));
            assert_eq!(fs::read(&path).unwrap(), bytes);
        };
        fails(&whole, 2);
        // The head, the length, the check of the length and the sealed bytes of the first two batches.
        for at in [3, ID + 1, HEAD, HEAD + 5, HEAD + FRONT + 2, ends[0] + 1, ends[1] - 1] {
            let mut bad = whole.clone();
            bad[at] ^= 0x40;
            fails(&bad, 1);
        }
        // A batch taken out, or put there twice.
        fails(&[&whole[..ends[0]], &whole[ends[1]..]].concat(), 1);
        fails(&[&whole[..ends[0]], &whole[HEAD..]].concat(), 1);
        fails(&whole[..HEAD - 1], 1);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_rewrite_replaces_everything_at_once() {
        let dir = test_folder("log-rewrite");
        let path = dir.join("l");
        three(&path);
        let (mut log, _) = read(&path, &key(1)).unwrap();
        log.rewrite(&mut [b"only".to_vec()].into_iter()).unwrap();
        log.append(b"more").unwrap();
        assert_eq!(read(&path, &key(1)).unwrap().1, [&b"only"[..], b"more"]);
        assert_eq!(fs::read_dir(&dir).unwrap().count(), 1);
        fs::remove_dir_all(dir).unwrap();
    }
}
