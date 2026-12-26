//! Speech to words with OpenAI's Whisper (tiny, 4-bit, ONNX), on this device and in Rust only.

use std::collections::HashMap;
use std::f32::consts::TAU;
use std::path::Path;

use rten::{Model, NodeId, Value, ValueOrView};
use rten_tensor::prelude::*;
use rten_tensor::{NdTensor, Tensor};

/// Samples a second it hears.
pub const RATE: usize = 16_000;
/// It listens to pieces of half a minute.
const PIECE: usize = RATE * 30;
const FFT: usize = 400;
const HOP: usize = 160;
const MELS: usize = 80;
const FRAMES: usize = PIECE / HOP;
const LAYERS: usize = 4;
const HEADS: usize = 6;

const END: i32 = 50257;
const START: i32 = 50258;
const TRANSCRIBE: i32 = 50359;
const NO_TIMES: i32 = 50363;
/// The languages lie between these two.
const LANGUAGES: std::ops::Range<i32> = 50259..50358;
/// More than this for half a minute is the model repeating itself.
const MOST_WORDS: usize = 200;

pub type Fault = Box<dyn std::error::Error + Send + Sync>;

/// The files it needs, by the names they are kept under.
pub const FILES: [&str; 3] = ["whisper-encoder.onnx", "whisper-decoder.onnx", "whisper-words.json"];

pub struct Whisper {
    encoder: Model,
    decoder: Model,
    /// Token to its bytes.
    words: Vec<Vec<u8>>,
    /// Language code to its token.
    languages: HashMap<String, i32>,
    mel: Mel,
}

impl Whisper {
    pub fn open(folder: &Path) -> Result<Self, Fault> {
        let file = |i: usize| folder.join(FILES[i]);
        let (words, languages) = words(&std::fs::read(file(2))?)?;
        Ok(Whisper { encoder: Model::load_file(file(0))?, decoder: Model::load_file(file(1))?, words, languages, mel: Mel::new() })
    }

    /// The words in `sound` (one channel at [`RATE`]). `language` is Whisper's code; without one, or
    /// with one it does not know, it finds out by itself.
    pub fn hear(&self, sound: &[f32], language: Option<&str>) -> Result<String, Fault> {
        let language = language.and_then(|l| self.languages.get(l).copied());
        let mut bytes = Vec::new();
        for piece in sound.chunks(PIECE) {
            // A last scrap has no words in it, but the model would make some up.
            if piece.len() < RATE / 4 || piece.iter().all(|s| s.abs() < 0.003) {
                continue;
            }
            let heard = self.piece(piece, language)?;
            if !heard.is_empty() && !bytes.is_empty() {
                bytes.push(b' ');
            }
            bytes.extend(heard);
        }
        Ok(String::from_utf8_lossy(&bytes).split_whitespace().collect::<Vec<_>>().join(" "))
    }

    fn piece(&self, sound: &[f32], language: Option<i32>) -> Result<Vec<u8>, Fault> {
        let picture = NdTensor::from_data([1, MELS, FRAMES], self.mel.picture(sound));
        let heard = self.encoder.run_one(picture.view().into(), None)?;
        let language = match language {
            Some(l) => l,
            None => {
                let mut run = Run::new(&self.decoder, &heard)?;
                let scores = run.step(&[START])?;
                best(&scores, |t| LANGUAGES.contains(&t))
            }
        };
        let mut run = Run::new(&self.decoder, &heard)?;
        let mut scores = run.step(&[START, language, TRANSCRIBE, NO_TIMES])?;
        let mut said: Vec<i32> = Vec::new();
        while said.len() < MOST_WORDS {
            let first = said.is_empty();
            // Only words and the end; and not the end, or a space alone, as the very first.
            let token = best(&scores, |t| t < END || (t == END && !first));
            if token == END {
                break;
            }
            said.push(token);
            if let Some(length) = looping(&said) {
                said.truncate(said.len() - length * 2);
                break;
            }
            scores = run.step(&[token])?;
        }
        Ok(said.iter().filter_map(|t| self.words.get(*t as usize)).flatten().copied().collect())
    }
}

/// Whether the end of `said` is the same piece three times in a row; how long that piece is.
fn looping(said: &[i32]) -> Option<usize> {
    (1..=12).find(|&n| {
        let least = if n < 3 { 5 } else { 3 };
        said.len() >= n * least && (1..least).all(|i| said[said.len() - n..] == said[said.len() - n * (i + 1)..said.len() - n * i])
    })
}

fn best(scores: &[f32], allowed: impl Fn(i32) -> bool) -> i32 {
    let mut found = (END, f32::NEG_INFINITY);
    for (i, s) in scores.iter().enumerate() {
        if *s > found.1 && allowed(i as i32) {
            found = (i as i32, *s);
        }
    }
    found.0
}

/// One pass of the decoder over a piece, with what it remembers.
struct Run<'a> {
    model: &'a Model,
    heard: &'a Value,
    /// Inputs and values of the memory: for each layer the key and value of what was said, then of what was heard.
    memory: Vec<(NodeId, Value)>,
    outputs: Vec<NodeId>,
    ids: [NodeId; 3],
    first: bool,
}

impl<'a> Run<'a> {
    fn new(model: &'a Model, heard: &'a Value) -> Result<Self, Fault> {
        let mut memory = Vec::new();
        let mut outputs = vec![model.node_id("logits")?];
        for layer in 0..LAYERS {
            for part in ["decoder.key", "decoder.value", "encoder.key", "encoder.value"] {
                memory.push((model.node_id(&format!("past_key_values.{layer}.{part}"))?, Tensor::<f32>::zeros(&[1, HEADS, 0, 64]).into()));
                outputs.push(model.node_id(&format!("present.{layer}.{part}"))?);
            }
        }
        let ids = [model.node_id("input_ids")?, model.node_id("encoder_hidden_states")?, model.node_id("use_cache_branch")?];
        Ok(Run { model, heard, memory, outputs, ids, first: true })
    }

    /// Takes the next tokens in and gives the scores of the one that follows.
    fn step(&mut self, tokens: &[i32]) -> Result<Vec<f32>, Fault> {
        let tokens = NdTensor::from_data([1, tokens.len()], tokens.to_vec());
        let again = Tensor::from_data(&[1], vec![!self.first as i32]);
        let mut inputs: Vec<(NodeId, ValueOrView)> = vec![(self.ids[0], tokens.view().into()), (self.ids[1], self.heard.into()), (self.ids[2], again.view().into())];
        inputs.extend(self.memory.iter().map(|(id, v)| (*id, v.into())));
        let mut out = self.model.run(inputs, &self.outputs, None)?.into_iter();
        let scores: NdTensor<f32, 3> = out.next().ok_or("no scores")?.try_into()?;
        for (i, (slot, new)) in self.memory.iter_mut().zip(out).enumerate() {
            // What was heard stays as it was after the first step; later ones give an empty copy.
            if i % 4 < 2 || self.first {
                slot.1 = new;
            }
        }
        self.first = false;
        let last = scores.size(1) - 1;
        Ok(scores.slice((0, last)).iter().copied().collect())
    }
}

/// The word list: a token's bytes, and the token of each language.
fn words(file: &[u8]) -> Result<(Vec<Vec<u8>>, HashMap<String, i32>), Fault> {
    #[derive(serde::Deserialize)]
    struct File {
        model: Inner,
        added_tokens: Vec<Added>,
    }
    #[derive(serde::Deserialize)]
    struct Inner {
        vocab: HashMap<String, usize>,
    }
    #[derive(serde::Deserialize)]
    struct Added {
        id: i32,
        content: String,
    }
    let file: File = serde_json::from_slice(file)?;
    // Bytes that cannot be printed are written as letters from 256 on.
    let plain = |b: u32| (33..=126).contains(&b) || (161..=172).contains(&b) || (174..=255).contains(&b);
    let mut byte_of: HashMap<char, u8> = (0..256).filter(|b| plain(*b)).filter_map(|b| Some((char::from_u32(b)?, b as u8))).collect();
    byte_of.extend((0..256u32).filter(|b| !plain(*b)).zip(256u32..).filter_map(|(b, c)| Some((char::from_u32(c)?, b as u8))));
    let mut words = vec![Vec::new(); END as usize];
    for (word, id) in file.model.vocab {
        if let Some(slot) = words.get_mut(id) {
            *slot = word.chars().filter_map(|c| byte_of.get(&c).copied()).collect();
        }
    }
    let languages = file.added_tokens.into_iter().filter(|t| LANGUAGES.contains(&t.id)).map(|t| (t.content.trim_matches(['<', '|', '>']).to_string(), t.id)).collect();
    Ok((words, languages))
}

/// Turns sound into the picture the model looks at: how loud each of 80 pitches is, every 10 ms.
struct Mel {
    window: Vec<f32>,
    turn: Vec<(f32, f32)>,
    /// For each pitch the first frequency and the weights from there.
    filters: Vec<(usize, Vec<f32>)>,
}

impl Mel {
    fn new() -> Self {
        // Even steps up to 1000 Hz, then even ratios (Slaney's scale).
        let to_mel = |hz: f32| if hz < 1000.0 { hz * 3.0 / 200.0 } else { 15.0 + (hz / 1000.0).ln() * 27.0 / 6.4f32.ln() };
        let to_hz = |mel: f32| if mel < 15.0 { mel * 200.0 / 3.0 } else { 1000.0 * ((mel - 15.0) * 6.4f32.ln() / 27.0).exp() };
        let top = to_mel(RATE as f32 / 2.0);
        let edges: Vec<f32> = (0..MELS + 2).map(|i| to_hz(top * i as f32 / (MELS + 1) as f32)).collect();
        let step = RATE as f32 / FFT as f32;
        let filters = edges
            .windows(3)
            .map(|e| {
                let weight = |k: usize| {
                    let hz = k as f32 * step;
                    ((hz - e[0]) / (e[1] - e[0])).min((e[2] - hz) / (e[2] - e[1])).max(0.0) * 2.0 / (e[2] - e[0])
                };
                let first = (e[0] / step) as usize;
                (first, (first..=((e[2] / step) as usize).min(FFT / 2)).map(weight).collect())
            })
            .collect();
        Mel {
            window: (0..FFT).map(|i| 0.5 - 0.5 * (TAU * i as f32 / FFT as f32).cos()).collect(),
            turn: (0..FFT).map(|i| (TAU * i as f32 / FFT as f32).sin_cos()).map(|(s, c)| (c, s)).collect(),
            filters,
        }
    }

    fn picture(&self, sound: &[f32]) -> Vec<f32> {
        let at = |i: isize| sound.get(i.unsigned_abs()).copied().unwrap_or(0.0);
        let mut out = vec![0.0f32; MELS * FRAMES];
        let mut power = [0.0f32; FFT / 2 + 1];
        // Beyond the sound there is silence, and nothing to work out.
        let heard = (sound.len() / HOP + 3).min(FRAMES);
        for frame in 0..heard {
            let from = (frame * HOP) as isize - (FFT / 2) as isize;
            let piece: [f32; FFT] = std::array::from_fn(|i| at(from + i as isize) * self.window[i]);
            self.power(&piece, &mut power);
            for (m, (first, weights)) in self.filters.iter().enumerate() {
                out[m * FRAMES + frame] = weights.iter().zip(&power[*first..]).map(|(w, p)| w * p).sum();
            }
        }
        out.iter_mut().for_each(|v| *v = v.max(1e-10).log10());
        let loudest = out.iter().copied().fold(f32::NEG_INFINITY, f32::max);
        out.iter_mut().for_each(|v| *v = (v.max(loudest - 8.0) + 4.0) / 4.0);
        out
    }

    /// The strength of each frequency: 16 transforms of 25 samples, put together. 400 is no power of two.
    fn power(&self, x: &[f32; FFT], out: &mut [f32; FFT / 2 + 1]) {
        const A: usize = 16;
        const B: usize = FFT / A;
        let mut part = [(0.0f32, 0.0f32); FFT];
        for a in 0..A {
            for k in 0..B {
                let mut sum = (0.0, 0.0);
                for b in 0..B {
                    let (c, s) = self.turn[(b * k * A) % FFT];
                    let v = x[a + b * A];
                    sum = (sum.0 + v * c, sum.1 - v * s);
                }
                part[a * B + k] = sum;
            }
        }
        for (k, out) in out.iter_mut().enumerate() {
            let mut sum = (0.0f32, 0.0f32);
            for a in 0..A {
                let (re, im) = part[a * B + k % B];
                let (c, s) = self.turn[(a * k) % FFT];
                sum = (sum.0 + re * c + im * s, sum.1 + im * c - re * s);
            }
            *out = sum.0 * sum.0 + sum.1 * sum.1;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_tone_shows_at_its_own_frequency() {
        let mel = Mel::new();
        let tone: [f32; FFT] = std::array::from_fn(|i| (TAU * 1000.0 * i as f32 / RATE as f32).sin() * mel.window[i]);
        let mut power = [0.0; FFT / 2 + 1];
        mel.power(&tone, &mut power);
        let top = (0..power.len()).max_by(|a, b| power[*a].total_cmp(&power[*b])).unwrap();
        assert_eq!(top, 25, "1000 Hz in steps of 40 Hz");
        assert!((power[25] - 10_000.0).abs() < 10.0, "{}", power[25]);
        assert!(power[100] < 0.01);
    }

    #[test]
    fn repeating_is_noticed() {
        assert_eq!(looping(&[1, 2, 3, 4]), None);
        assert_eq!(looping(&[9, 1, 2, 3, 1, 2, 3, 1, 2, 3]), Some(3));
        assert_eq!(looping(&[7, 7, 7]), None, "\"no no no\" is fine");
        assert_eq!(looping(&[7, 7, 7, 7, 7]), Some(1));
    }
}
