//! Where Sol keeps its files. The folder is called after the app.

use std::collections::BTreeMap;
use std::fs;
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, Weak};

/// The app's own folder. On Android `HOME` already is one that no other app can read.
pub fn folder() -> PathBuf {
    let var = |k: &str| std::env::var_os(k).filter(|v| !v.is_empty()).map(PathBuf::from);
    let home = || var("HOME").unwrap_or_default();
    if cfg!(target_os = "android") {
        home().join("sol")
    } else if cfg!(windows) {
        var("LOCALAPPDATA").unwrap_or_default().join("Sol")
    } else if cfg!(target_os = "macos") {
        home().join("Library/Application Support/Sol")
    } else {
        var("XDG_DATA_HOME").unwrap_or_else(|| home().join(".local/share")).join("sol")
    }
}

/// Writes a whole file or leaves the old one as it was, also when the power goes in the middle.
/// Only the owner can read it.
pub fn write(path: &Path, bytes: &[u8]) -> io::Result<()> {
    static COUNT: AtomicU64 = AtomicU64::new(0);
    let dir = path.parent().filter(|d| !d.as_os_str().is_empty()).unwrap_or(Path::new("."));
    fs::create_dir_all(dir)?;
    #[cfg(unix)]
    fs::set_permissions(dir, std::os::unix::fs::PermissionsExt::from_mode(0o700))?;
    // A name of its own for every write, so two writers never share a half-written file.
    let mut name = path.file_name().ok_or(io::ErrorKind::InvalidInput)?.to_os_string();
    name.push(format!(".{}-{}.part", std::process::id(), COUNT.fetch_add(1, Ordering::Relaxed)));
    let part = dir.join(name);
    let done = write_new(&part, bytes).and_then(|()| fs::rename(&part, path));
    if done.is_err() {
        let _ = fs::remove_file(&part);
    } else {
        // So that the new name is on the disk too. Not every system can do this.
        #[cfg(unix)]
        let _ = fs::File::open(dir).and_then(|d| d.sync_all());
    }
    done
}

fn write_new(path: &Path, bytes: &[u8]) -> io::Result<()> {
    let _ = fs::remove_file(path);
    let mut open = fs::OpenOptions::new();
    open.write(true).create_new(true);
    #[cfg(unix)]
    std::os::unix::fs::OpenOptionsExt::mode(&mut open, 0o600);
    let mut f = open.open(path)?;
    f.write_all(bytes)?;
    f.sync_all()
}

type Values = Arc<Mutex<BTreeMap<String, String>>>;

/// The values of every open file, so that two `Prefs` of one file never write over each other.
static OPEN: Mutex<Vec<(PathBuf, Weak<Mutex<BTreeMap<String, String>>>)>> = Mutex::new(Vec::new());

/// Small settings that are needed before the vault is open: the look, the counted
/// wrong tries. Anyone with the folder can read them, so nothing private goes in here. Each part of
/// Sol keeps its own key names.
pub struct Prefs {
    file: PathBuf,
    values: Values,
}

impl Prefs {
    /// Reads the file; a missing or damaged one counts as empty.
    pub fn open(file: PathBuf) -> Self {
        let mut open = OPEN.lock().unwrap_or_else(|e| e.into_inner());
        open.retain(|(_, v)| v.strong_count() > 0);
        let values = open.iter().find(|(f, _)| *f == file).and_then(|(_, v)| v.upgrade()).unwrap_or_else(|| {
            let v = Values::default();
            open.push((file.clone(), Arc::downgrade(&v)));
            v
        });
        // Held while reading: a value set in between would be taken back by what was read before it.
        let mut held = values.lock().unwrap_or_else(|e| e.into_inner());
        *held = fs::read(&file).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
        drop(held);
        Prefs { file, values }
    }
    pub fn get(&self, key: &str) -> Option<String> {
        self.values.lock().unwrap_or_else(|e| e.into_inner()).get(key).cloned()
    }
    /// Sets or (`None`) removes a value. It is on the disk when this returns `Ok`.
    pub fn set(&self, key: &str, value: Option<&str>) -> io::Result<()> {
        let mut values = self.values.lock().unwrap_or_else(|e| e.into_inner());
        let mut next = values.clone();
        match value {
            Some(v) => next.insert(key.into(), v.into()),
            None => next.remove(key),
        };
        if next != *values {
            write(&self.file, &serde_json::to_vec(&next)?)?;
            *values = next;
        }
        Ok(())
    }
}

#[cfg(test)]
pub fn test_folder(name: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!("sol-test-{}-{name}", std::process::id()));
    let _ = fs::remove_dir_all(&dir);
    dir
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_file_is_replaced_whole_and_only_the_owner_reads_it() {
        let dir = test_folder("write");
        let file = dir.join("a.dat");
        write(&file, b"one").unwrap();
        write(&file, b"two").unwrap();
        assert_eq!(fs::read(&file).unwrap(), b"two");
        assert_eq!(fs::read_dir(&dir).unwrap().count(), 1);
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            assert_eq!(fs::metadata(&file).unwrap().permissions().mode() & 0o777, 0o600);
        }
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_write_that_fails_or_stops_half_way_leaves_the_old_file() {
        let dir = test_folder("half");
        let file = dir.join("a.dat");
        write(&file, b"old").unwrap();
        // What a power cut leaves behind: a part file beside the good one.
        fs::write(dir.join("a.dat.1-0.part"), b"ne").unwrap();
        assert_eq!(fs::read(&file).unwrap(), b"old");
        write(&file, b"new").unwrap();
        assert_eq!(fs::read(&file).unwrap(), b"new");
        // A target that cannot be replaced: nothing of the try stays.
        fs::create_dir(dir.join("taken")).unwrap();
        fs::write(dir.join("taken/x"), b"x").unwrap();
        let before = fs::read_dir(&dir).unwrap().count();
        assert!(write(&dir.join("taken"), b"data").is_err());
        assert_eq!(fs::read_dir(&dir).unwrap().count(), before);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn two_files_written_at_once_keep_their_own_bytes() {
        let dir = test_folder("together");
        std::thread::scope(|s| {
            for name in ["settings.dat", "settings.json"] {
                let file = dir.join(name);
                s.spawn(move || (0..50).for_each(|_| write(&file, name.as_bytes()).unwrap()));
            }
        });
        assert_eq!(fs::read(dir.join("settings.dat")).unwrap(), b"settings.dat");
        assert_eq!(fs::read(dir.join("settings.json")).unwrap(), b"settings.json");
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn prefs_survive_a_restart_and_a_damaged_file() {
        let dir = test_folder("prefs");
        let file = dir.join("p.json");
        let p = Prefs::open(file.clone());
        p.set("a", Some("1")).unwrap();
        p.set("b", Some("2")).unwrap();
        p.set("a", None).unwrap();
        let again = Prefs::open(file.clone());
        assert_eq!((again.get("a"), again.get("b").as_deref()), (None, Some("2")));
        // Two of one file see each other's values.
        again.set("c", Some("3")).unwrap();
        p.set("d", Some("4")).unwrap();
        assert_eq!((p.get("c").as_deref(), again.get("d").as_deref()), (Some("3"), Some("4")));
        write(&file, b"{oops").unwrap();
        assert_eq!(Prefs::open(file).get("b"), None);
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn reading_the_file_again_never_takes_back_a_value_just_set() {
        let dir = test_folder("prefs-race");
        let file = dir.join("p.json");
        let p = Prefs::open(file.clone());
        let done = std::sync::atomic::AtomicBool::new(false);
        let lost = std::thread::scope(|s| {
            // What a notification does: it opens the settings to read a setting.
            s.spawn(|| {
                while !done.load(Ordering::Relaxed) {
                    let _ = Prefs::open(file.clone());
                }
            });
            let lost = (0..400).filter(|i| {
                let now = i.to_string();
                p.set("n", Some(&now)).unwrap();
                (0..20).any(|_| p.get("n").as_deref() != Some(now.as_str()))
            });
            let lost = lost.count();
            done.store(true, Ordering::Relaxed);
            lost
        });
        assert_eq!(lost, 0);
        fs::remove_dir_all(dir).unwrap();
    }
}
