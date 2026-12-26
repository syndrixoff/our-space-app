//! Voice messages to words: gets the model's files when the person asks for them, and runs it.

use std::fs;
use std::io::Write;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering::SeqCst};
use std::sync::{Arc, Mutex, MutexGuard};
use std::thread;

use crate::ai::whisper::{Whisper, FILES};
use crate::api::{Fault, Result, Transport};
use crate::crypto;

const HOST: &str = "huggingface.co";
/// One fixed version, so that the fingerprints below stay right.
const FOLDER: &str = "/onnx-community/whisper-tiny/resolve/ff4177021cc41f7db950912b73ea4fdf7d01d8e7";
/// Name there, size and SHA-256, in the order of `FILES`.
const SOURCE: [(&str, usize, &str); 3] = [
    ("onnx/encoder_model_q4.onnx", 9_020_667, "45a55cedf1ff46606520f5938ed40c94bd4f6b38beb2a646eed8636225342488"),
    ("onnx/decoder_model_merged_q4.onnx", 86_713_702, "a7573efde84f7d018d59e50e7f860c03e26623d68e23eb6037b76135367e72eb"),
    ("tokenizer.json", 2_480_466, "27fc476bfe7f17299480be2273fc0608e4d5a99aba2ab5dec5374b4482d1a566"),
];
/// Asked for at once: small enough that a broken line costs little.
const PIECE: usize = 2 * 1024 * 1024;
/// Tries in a row that may fail before it stops.
const TRIES: u32 = 5;

/// All of it, in MB, for the question.
pub fn megabytes() -> usize {
    SOURCE.iter().map(|s| s.1).sum::<usize>().div_ceil(1_000_000)
}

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
    folder: PathBuf,
    transport: Arc<dyn Transport>,
    stand: Mutex<Stand>,
    /// Counts starts and stops: an older download that sees a new number ends.
    turn: AtomicU64,
    /// Opened at the first use.
    model: Mutex<Option<Arc<Whisper>>>,
}

#[derive(Clone)]
pub struct Ears(Arc<Inner>);

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

impl Ears {
    pub fn new(folder: PathBuf, transport: Arc<dyn Transport>) -> Self {
        // A file gets its last name only once it is whole and checked.
        let there = FILES.iter().zip(SOURCE).all(|(f, s)| fs::metadata(folder.join(f)).is_ok_and(|m| m.len() == s.1 as u64));
        let stand = Mutex::new(if there { Stand::Ready } else { Stand::Missing });
        Ears(Arc::new(Inner { folder, transport, stand, turn: AtomicU64::new(0), model: Mutex::default() }))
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
        self.0.turn.fetch_add(1, SeqCst);
        *lock(&self.0.model) = None;
        *lock(&self.0.stand) = Stand::Missing;
        for f in FILES {
            let _ = fs::remove_file(self.0.folder.join(f));
            let _ = fs::remove_file(self.0.folder.join(format!("{f}.part")));
        }
    }

    fn download(&self, mine: &dyn Fn() -> bool, changed: &dyn Fn()) -> Result<()> {
        let kept = |_| Fault::Other("Could not save it. Check the free space.".into());
        fs::create_dir_all(&self.0.folder).map_err(kept)?;
        let all: usize = SOURCE.iter().map(|s| s.1).sum();
        let mut before = 0;
        for (file, (name, size, print)) in FILES.iter().zip(SOURCE) {
            let whole = self.0.folder.join(file);
            if fs::metadata(&whole).is_ok_and(|m| m.len() == size as u64) {
                before += size;
                continue;
            }
            let part = self.0.folder.join(format!("{file}.part"));
            let mut out = fs::OpenOptions::new().create(true).append(true).open(&part).map_err(kept)?;
            let mut have = out.metadata().map_err(kept)?.len() as usize;
            let mut place = (HOST.to_string(), format!("{FOLDER}/{name}"));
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
                        place = (HOST.to_string(), format!("{FOLDER}/{name}"));
                        self.0.transport.new_way();
                    }
                }
            }
            drop(out);
            let right = have == size && fs::read(&part).is_ok_and(|all| hex(&crypto::sha256(&all)) == print);
            if !right {
                let _ = fs::remove_file(&part);
                return Err(Fault::Damaged);
            }
            fs::rename(&part, &whole).map_err(kept)?;
            before += size;
        }
        Ok(())
    }

    /// The words of a sound at 16 kHz. `language` is Whisper's code. Slow: not on the window's thread.
    pub fn words(&self, sound: &[f32], language: Option<&str>) -> Result<String> {
        let model = {
            let mut kept = lock(&self.0.model);
            match &*kept {
                Some(m) => m.clone(),
                None => {
                    let m = Arc::new(Whisper::open(&self.0.folder).map_err(|_| Fault::Other("The model could not be opened. Remove it and download it again.".into()))?);
                    *kept = Some(m.clone());
                    m
                }
            }
        };
        model.hear(sound, language).map_err(|_| Fault::Other("The words could not be made out.".into()))
    }
}

/// Host and path of where an answer sends one on to: a whole `https` address, or a path on the same host.
fn address(to: &str, host: &str) -> Option<(String, String)> {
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
    fn without_a_network_it_stops_and_says_so() {
        let dir = crate::files::test_folder("ears");
        let ears = Ears::new(dir.join("models"), crate::api::fakes::parts(dir.clone()).transport);
        assert_eq!(ears.stand(), Stand::Missing);
        let (told, wait) = std::sync::mpsc::channel();
        ears.get(move || told.send(()).unwrap());
        wait.recv_timeout(std::time::Duration::from_secs(20)).unwrap();
        assert!(matches!(ears.stand(), Stand::Stopped(_)));
        assert!(ears.words(&[0.0; 16_000], None).is_err());
        ears.remove();
        assert_eq!(ears.stand(), Stand::Missing);
        fs::remove_dir_all(dir).unwrap();
    }

    /// Needs the files in `target/work/whisper` and a recording in `target/work/voice`.
    #[test]
    #[ignore]
    fn it_hears_a_real_voice_through_the_real_codec() {
        let work = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("target/work");
        let wav = fs::read(work.join("voice/jfk.wav")).unwrap();
        let at = wav.windows(4).position(|w| w == b"data").unwrap() + 8;
        let sound: Vec<i16> = wav[at..].chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]])).collect();
        let (mut pack, mut unpack) = (crate::media::audio::Encoder::new().unwrap(), crate::media::audio::Decoder::new().unwrap());
        let after: Vec<f32> = sound.chunks_exact(320).flat_map(|c| unpack.unpack(&pack.pack(c).unwrap())).map(|s| f32::from(s) / 32768.0).collect();
        let ears = Ears::new(work.join("whisper"), crate::api::fakes::parts(work.clone()).transport);
        assert_eq!(ears.stand(), Stand::Ready);
        let words = ears.words(&after, Some("en")).unwrap().to_lowercase();
        assert!(words.contains("ask not what your country can do for you"), "{words}");
    }

    /// Downloads the smallest file and the start of the others over the real Tor network.
    #[test]
    #[ignore]
    fn it_downloads_over_the_real_tor() {
        let dir = crate::files::test_folder("ears-tor");
        let road = Arc::new(crate::net::tor::TorRoad::new(dir.join("tor")));
        use crate::net::Road;
        road.open(&[7; 32], Box::new(|_| ())).unwrap();
        let start = std::time::Instant::now();
        while road.state() != crate::api::LinkState::Ready {
            assert!(start.elapsed().as_secs() < 180, "no connection");
            thread::sleep(std::time::Duration::from_millis(300));
        }
        let first = road.piece(HOST, &format!("{FOLDER}/{}", SOURCE[0].0), 0, 1000).unwrap();
        assert_eq!(first.status, 302);
        let (host, path) = address(first.moved.as_deref().unwrap(), HOST).unwrap();
        let begin = std::time::Instant::now();
        let piece = road.piece(&host, &path, PIECE, PIECE).unwrap();
        println!("2 MB in {:?}", begin.elapsed());
        assert_eq!((piece.status, piece.body.len()), (206, PIECE));
        let real = fs::read(std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("target/work/whisper").join(FILES[0])).unwrap();
        assert!(piece.body == real[PIECE..2 * PIECE]);
        road.close();
        let _ = fs::remove_dir_all(dir);
    }
}
