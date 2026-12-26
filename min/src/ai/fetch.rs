//! Gets a model's files when the person asks for them: in small pieces, going on where it stopped, and each
//! file is checked against its fingerprint before it is used.

use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering::SeqCst};
use std::sync::{Arc, Mutex, MutexGuard};
use std::thread;

use crate::api::{Fault, Result, Transport};
use crate::crypto;

const HOST: &str = "huggingface.co";

/// One file of a model.
pub struct File {
    /// The name it is kept under.
    pub kept: &'static str,
    pub there: &'static str,
    pub size: usize,
    pub sha256: &'static str,
}

/// Where a model lies, with one fixed version in the path, so that the fingerprints stay right.
pub struct Source {
    pub path: &'static str,
    pub files: &'static [File],
}

impl Source {
    fn size(&self) -> usize {
        self.files.iter().map(|f| f.size).sum()
    }
    /// Whether all its fingerprints are known: without them nothing of it could be checked.
    pub fn is_out(&self) -> bool {
        self.files.iter().all(|f| !f.sha256.is_empty())
    }
}

/// Asked for at once: small enough that a broken line costs little.
const PIECE: usize = 2 * 1024 * 1024;
/// Tries in a row that may fail before it stops.
const TRIES: u32 = 5;

#[derive(Debug, Clone, PartialEq)]
pub enum Stand {
    Missing,
    /// Percent so far.
    Getting(u8),
    Ready,
    /// It stopped, and why. What came is kept, and asking again goes on from there.
    Stopped(String),
}

struct Inner {
    /// Models that are loaded and removed together.
    sources: Vec<&'static Source>,
    folder: PathBuf,
    transport: Arc<dyn Transport>,
    stand: Mutex<Stand>,
    /// Counts starts and stops: an older download that sees a new number ends.
    turn: AtomicU64,
}

#[derive(Clone)]
pub struct Fetch(Arc<Inner>);

/// One file at a time: two models may need the same one, and the line is not faster for two.
static ONE: Mutex<()> = Mutex::new(());

pub fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

impl Fetch {
    pub fn new(source: &'static Source, folder: PathBuf, transport: Arc<dyn Transport>) -> Self {
        Self::all(vec![source], folder, transport)
    }
    /// Several models as one: ready when all are there.
    pub fn all(sources: Vec<&'static Source>, folder: PathBuf, transport: Arc<dyn Transport>) -> Self {
        // A file gets its last name only once it is whole and checked.
        let there = sources.iter().flat_map(|s| s.files).all(|f| fs::metadata(folder.join(f.kept)).is_ok_and(|m| m.len() == f.size as u64));
        let stand = Mutex::new(if there { Stand::Ready } else { Stand::Missing });
        Fetch(Arc::new(Inner { sources, folder, transport, stand, turn: AtomicU64::new(0) }))
    }

    pub fn folder(&self) -> &Path {
        &self.0.folder
    }
    /// What is still to be loaded for all of them, in MB. A file that two of them need counts once.
    pub fn megabytes_of(all: &[&Fetch]) -> usize {
        let mut files: Vec<&File> = Vec::new();
        for (fetch, f) in all.iter().flat_map(|a| a.0.sources.iter().flat_map(|s| s.files).map(move |f| (a, f))) {
            if !files.iter().any(|o| o.kept == f.kept) && !fs::metadata(fetch.0.folder.join(f.kept)).is_ok_and(|m| m.len() == f.size as u64) {
                files.push(f);
            }
        }
        files.iter().map(|f| f.size).sum::<usize>().div_ceil(1_000_000)
    }
    /// What is still to be loaded, in MB, for the question.
    pub fn megabytes(&self) -> usize {
        Fetch::megabytes_of(&[self])
    }
    fn size(&self) -> usize {
        self.0.sources.iter().map(|s| s.size()).sum()
    }

    pub fn stand(&self) -> Stand {
        lock(&self.0.stand).clone()
    }

    /// Starts or goes on with the download. `changed` runs on another thread whenever `stand` did.
    pub fn get(&self, changed: impl Fn() + Send + 'static) {
        if matches!(self.stand(), Stand::Getting(_) | Stand::Ready) {
            return;
        }
        let (me, turn) = (self.clone(), self.0.turn.fetch_add(1, SeqCst) + 1);
        *lock(&self.0.stand) = Stand::Getting(0);
        thread::spawn(move || {
            let mine = || me.0.turn.load(SeqCst) == turn;
            let end = match me.download(&mine, &changed) {
                Ok(()) => Stand::Ready,
                Err(e) => Stand::Stopped(e.to_string()),
            };
            let mut stand = lock(&me.0.stand);
            if mine() {
                *stand = end;
                drop(stand);
                changed();
            }
        });
    }

    /// Stops the download and deletes all of it.
    pub fn remove(&self) {
        self.remove_but(&[]);
    }
    /// The same, but leaves the files that one of `others` has or is getting.
    pub fn remove_but(&self, others: &[&Fetch]) {
        let needed = |f: &&File| others.iter().filter(|o| o.stand() != Stand::Missing).flat_map(|o| &o.0.sources).flat_map(|s| s.files).any(|o| o.kept == f.kept);
        self.0.turn.fetch_add(1, SeqCst);
        *lock(&self.0.stand) = Stand::Missing;
        for f in self.0.sources.iter().flat_map(|s| s.files).filter(|f| !needed(f)) {
            let _ = fs::remove_file(self.0.folder.join(f.kept));
            let _ = fs::remove_file(self.0.folder.join(format!("{}.part", f.kept)));
        }
    }

    fn download(&self, mine: &dyn Fn() -> bool, changed: &dyn Fn()) -> Result<()> {
        let kept = |_| Fault::Other("Could not save it. Check the free space.".into());
        fs::create_dir_all(&self.0.folder).map_err(kept)?;
        let all = self.size();
        let mut before = 0;
        for (path, File { kept: file, there: name, size, sha256: print }) in self.0.sources.iter().flat_map(|s| s.files.iter().map(|f| (s.path, f))) {
            let size = *size;
            let whole = self.0.folder.join(file);
            let _one = lock(&ONE);
            // It may have been given up while it waited.
            if !mine() {
                return Err(Fault::Other("Stopped.".into()));
            }
            if fs::metadata(&whole).is_ok_and(|m| m.len() == size as u64) {
                before += size;
                continue;
            }
            let part = self.0.folder.join(format!("{file}.part"));
            let mut out = fs::OpenOptions::new().create(true).append(true).open(&part).map_err(kept)?;
            let mut have = out.metadata().map_err(kept)?.len() as usize;
            let mut place = (HOST.to_string(), format!("{}/{name}", path));
            let mut failed = 0;
            while have < size {
                if !mine() {
                    return Err(Fault::Other("Stopped.".into()));
                }
                let piece = self.0.transport.piece(&place.0, &place.1, have, PIECE.min(size - have));
                match piece {
                    Ok(p) if (300..400).contains(&p.status) => {
                        // The site sends one on to where its files lie.
                        match p.moved.as_deref().and_then(|to| address(to, &place.0)) {
                            Some(to) if failed < TRIES => place = to,
                            _ => return Err(Fault::Other("The website gave no file.".into())),
                        }
                        failed += 1;
                        continue;
                    }
                    Ok(p) if p.status == 206 && !p.body.is_empty() && p.body.len() <= size - have => {
                        out.write_all(&p.body).map_err(kept)?;
                        have += p.body.len();
                        failed = 0;
                        let mut stand = lock(&self.0.stand);
                        if mine() {
                            *stand = Stand::Getting(((before + have) * 100 / all) as u8);
                        }
                        drop(stand);
                        changed();
                    }
                    other => {
                        failed += 1;
                        if failed >= TRIES {
                            return Err(other.err().unwrap_or(Fault::Other("The website gave no file.".into())));
                        }
                        // The place it was sent on to is only good for a while; and another way may be faster.
                        place = (HOST.to_string(), format!("{}/{name}", path));
                        self.0.transport.new_way();
                    }
                }
            }
            drop(out);
            let right = have == size && fs::read(&part).is_ok_and(|all| hex(&crypto::sha256(&all)) == *print);
            if !right {
                let _ = fs::remove_file(&part);
                return Err(Fault::Damaged);
            }
            fs::rename(&part, &whole).map_err(kept)?;
            before += size;
        }
        Ok(())
    }
}

/// Host and path of where an answer sends one on to: a whole `https` address, or a path on the same host.
pub fn address(to: &str, host: &str) -> Option<(String, String)> {
    if to.starts_with('/') && !to.starts_with("//") {
        return Some((host.into(), to.into()));
    }
    let (host, path) = to.strip_prefix("https://")?.split_once('/')?;
    let plain = !host.is_empty() && host.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'-');
    plain.then(|| (host.into(), format!("/{path}")))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_new_address_is_only_taken_when_it_is_safe() {
        assert_eq!(address("https://cdn.hf.co/a/b?c=%2F", "x.y"), Some(("cdn.hf.co".into(), "/a/b?c=%2F".into())));
        assert_eq!(address("/other", "x.y"), Some(("x.y".into(), "/other".into())));
        for bad in ["http://cdn.hf.co/a", "https://a@b.co/c", "https://b.co:81/c", "//b.co/c", "ftp://x/y", ""] {
            assert_eq!(address(bad, "x.y"), None, "{bad}");
        }
    }

    #[test]
    fn a_file_that_two_models_need_counts_once() {
        let dir = crate::files::test_folder("fetch-size");
        let line = crate::api::fakes::parts(dir.clone()).transport;
        let (mind, sight) = {
            let mind = crate::ai::mind::Mind::new(dir.join("models"), line);
            (mind.files.clone(), mind.sight.clone())
        };
        let both = Fetch::megabytes_of(&[&mind, &sight]);
        assert!(both >= mind.megabytes().max(sight.megabytes()));
        assert!(both <= mind.megabytes() + sight.megabytes());
        assert_eq!(Fetch::megabytes_of(&[&mind, &mind]), mind.megabytes());
        let _ = fs::remove_dir_all(dir);
    }
}
