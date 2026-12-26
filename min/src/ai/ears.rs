//! Voice messages to words, with Whisper on this device.

use std::path::PathBuf;
use std::sync::{Arc, Mutex};

use crate::ai::fetch::{lock, Fetch, File, Source};
pub use crate::ai::fetch::Stand;
use crate::ai::isolate::{self, Isolator, Keep};
use crate::ai::vad::{self, Vad};
use crate::ai::whisper::{Whisper, FILES};
use crate::api::{Fault, Result, Transport};

pub static SOURCE: Source = Source {
    path: "/onnx-community/whisper-tiny/resolve/ff4177021cc41f7db950912b73ea4fdf7d01d8e7",
    files: &[
        File { kept: FILES[0], there: "onnx/encoder_model_q4.onnx", size: 9_020_667, sha256: "45a55cedf1ff46606520f5938ed40c94bd4f6b38beb2a646eed8636225342488" },
        File { kept: FILES[1], there: "onnx/decoder_model_merged_q4.onnx", size: 86_713_702, sha256: "a7573efde84f7d018d59e50e7f860c03e26623d68e23eb6037b76135367e72eb" },
        File { kept: FILES[2], there: "tokenizer.json", size: 2_480_466, sha256: "27fc476bfe7f17299480be2273fc0608e4d5a99aba2ab5dec5374b4482d1a566" },
    ],
};

/// Hears when somebody is done speaking.
pub static TURNS: Source = Source {
    path: "/konradjr007/sava-ONNX/resolve/main",
    files: &[File { kept: vad::FILE, there: "onnx/model_int8.onnx", size: 28_556_930, sha256: "9bcd2abc22e444ca84e6205bb4ddcd27d8e14023956868c16307389eeab15b3d" }],
};

/// Takes noise out of a recording.
pub static CLEANER: Source = Source {
    path: "/konradjr007/voice-isolator-v1.5-q8-ONNX/resolve/main",
    files: &[File { kept: isolate::FILE, there: "rten/isolator.onnx", size: 75_502_999, sha256: "1fecefe31bf0047299d53c850953c55d8324745843738faf5053d8838f48fc2a" }],
};

#[derive(Clone)]
pub struct Ears {
    pub files: Fetch,
    pub turn_files: Fetch,
    pub cleaner_files: Fetch,
    turns: Arc<Mutex<Option<Arc<Vad>>>>,
    /// Opened at the first use.
    model: Arc<Mutex<Option<Arc<Whisper>>>>,
}

impl Ears {
    pub fn new(folder: PathBuf, transport: Arc<dyn Transport>) -> Self {
        Ears { cleaner_files: Fetch::new(&CLEANER, folder.clone(), transport.clone()), turn_files: Fetch::new(&TURNS, folder.clone(), transport.clone()), turns: Arc::default(), files: Fetch::new(&SOURCE, folder, transport), model: Arc::default() }
    }
    pub fn stand(&self) -> Stand {
        self.files.stand()
    }
    /// Stops the download and deletes all of it.
    pub fn remove(&self) {
        *lock(&self.model) = None;
        self.files.remove();
        *lock(&self.turns) = None;
        self.turn_files.remove();
    }

    /// A recording at 16 kHz without its noise. Slow, and it takes a lot of memory, so the model is not kept.
    pub fn clean(&self, sound: &[f32], going: isolate::Going) -> Result<Vec<f32>> {
        let model = Isolator::open(self.cleaner_files.folder()).map_err(|_| Fault::Other("The model could not be opened. Remove it and download it again.".into()))?;
        model.clean(sound, crate::ai::vad::RATE, Keep::Everyone, going).map_err(|_| Fault::Other("The noise could not be taken out.".into()))
    }

    /// The model that hears who is done speaking. Slow at the first use.
    pub fn turns(&self) -> Result<Arc<Vad>> {
        let mut kept = lock(&self.turns);
        if kept.is_none() {
            *kept = Some(Vad::open(self.turn_files.folder()).map_err(|_| Fault::Other("The speech model could not be opened. Remove it and download it again.".into()))?);
        }
        kept.clone().ok_or(Fault::Damaged)
    }

    /// The words of a sound at 16 kHz. `language` is Whisper's code. Slow: not on the window's thread.
    pub fn words(&self, sound: &[f32], language: Option<&str>) -> Result<String> {
        let model = {
            let mut kept = lock(&self.model);
            match &*kept {
                Some(m) => m.clone(),
                None => {
                    let m = Arc::new(Whisper::open(self.files.folder()).map_err(|_| Fault::Other("The model could not be opened. Remove it and download it again.".into()))?);
                    *kept = Some(m.clone());
                    m
                }
            }
        };
        model.hear(sound, language).map_err(|_| Fault::Other("The words could not be made out.".into()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{fs, thread};

    const PIECE: usize = 2 * 1024 * 1024;

    #[test]
    fn without_a_network_it_stops_and_says_so() {
        let dir = crate::files::test_folder("ears");
        let ears = Ears::new(dir.join("models"), crate::api::fakes::parts(dir.clone()).transport);
        assert_eq!(ears.stand(), Stand::Missing);
        let (told, wait) = std::sync::mpsc::channel();
        ears.files.get(move || told.send(()).unwrap());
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
        let first = road.piece("huggingface.co", &format!("{}/{}", SOURCE.path, SOURCE.files[0].there), 0, 1000).unwrap();
        assert_eq!(first.status, 302);
        let (host, path) = crate::ai::fetch::address(first.moved.as_deref().unwrap(), "huggingface.co").unwrap();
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
