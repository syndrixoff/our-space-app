//! Finds photos, voice notes and films by what is in them, with a few words. EmbeddingGemma 2 on this device, in Rust only:
//! `see.rs` and `hear.rs` prepare, their two graphs make rows of numbers, and the joined graph turns those rows, or words,
//! into one [`Meaning`]. Meanings of words and of pictures lie in one space, so they can be compared.
//!
//! Everything but [`nearest`] is slow: not on the window's thread. Of the two graphs that see and hear only one is open at a
//! time, to save memory. [`Finder::close`] gives all of it back.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use rten::Model;
use rten_tensor::prelude::*;
use rten_tensor::NdTensor;

use super::fetch::{lock, File, Source};
use super::hear::{self, Mel};
use super::see;
use super::whisper::Fault;
use super::words::Words;

/// The part that sees. It works together with the files of `recall.rs`.
pub static SOURCE: Source = Source {
    path: "/konradjr007/embeddinggemma-2-q4-ONNX/resolve/main",
    files: &[File { kept: FILES[2], there: "rten/see.onnx", size: 118_739_123, sha256: "6c72f4218537d8451ebddc0a1665da61a6ac09ca168b8594207393e99fbd92f9" }],
};

/// The joined graph, its word list (the same as `recall.rs` has), the one that sees and the one that hears.
pub const FILES: [&str; 4] = ["memory-all.onnx", "memory-words.bin", "see.onnx", "hear.onnx"];

/// Numbers kept of its 768: the model is trained so that the first 256 stand alone.
pub const WIDE: usize = 256;
/// Numbers in a row that stands for a piece of a picture or a sound.
const ROW: usize = 512;
/// Words of a question at most, in tokens.
const LONGEST: usize = 256;
/// A long sound is cut into pieces, each with its own meaning: about what the model expects at once.
const PIECE: usize = 10 * hear::RATE;
/// Pieces of a sound looked at; what comes after is not found.
const PIECES: usize = 6;
/// Shorter than this there is nothing to understand.
const SHORTEST: usize = hear::RATE / 5;
/// For photos, films and words. With 28 photos and films and 55 questions about them no right one was below it, and one wrong
/// one in seventeen above. About sounds that are not speech it says little.
pub const FLOOR: f32 = 0.70;
/// Pictures taken from a film.
pub const FRAMES: usize = 4;

/// What something is about, small enough to keep: a direction, 8 bits for each number.
#[derive(Clone, Copy, PartialEq, Eq)]
pub struct Meaning([i8; WIDE]);

impl Meaning {
    fn new(all: &[f32]) -> Option<Self> {
        let all = all.get(..WIDE)?;
        let top = all.iter().fold(0.0f32, |m, v| m.max(v.abs()));
        if !all.iter().all(|v| v.is_finite()) || top <= 0.0 {
            return None;
        }
        Some(Meaning(std::array::from_fn(|i| (all[i] / top * 127.0).round() as i8)))
    }
    /// To be sealed and kept: these bytes tell what a message is about.
    pub fn bytes(&self) -> [u8; WIDE] {
        self.0.map(|v| v as u8)
    }
    /// Reads back several, one after the other. `None` when it is not whole.
    pub fn read(all: &[u8]) -> Option<Vec<Meaning>> {
        let (each, rest) = all.as_chunks::<WIDE>();
        rest.is_empty().then(|| each.iter().map(|b| Meaning(b.map(|v| v as i8))).collect())
    }
    /// 1 for the same, about 0 for nothing in common.
    pub fn alike(&self, other: &Meaning) -> f32 {
        let sum = |a: &Meaning, b: &Meaning| a.0.iter().zip(&b.0).map(|(x, y)| i32::from(*x) * i32::from(*y)).sum::<i32>() as f32;
        let long = (sum(self, self) * sum(other, other)).sqrt();
        if long > 0.0 { sum(self, other) / long } else { 0.0 }
    }
}

/// Which of `all` fit `question`: the best first, at most `most`, none less alike than `floor`. Each has one meaning or more,
/// and its best one counts. Photos, sounds and words score differently: ask for each kind by itself, with its own floor.
/// Quick: thousands take a few milliseconds. Of two that fit as well, the later one comes first.
pub fn nearest(question: &Meaning, all: &[&[Meaning]], floor: f32, most: usize) -> Vec<(usize, f32)> {
    let best = |m: &[Meaning]| m.iter().map(|m| question.alike(m)).fold(f32::MIN, f32::max);
    let mut found: Vec<(usize, f32)> = all.iter().enumerate().map(|(i, m)| (i, best(m))).filter(|f| f.1 >= floor).collect();
    found.sort_by(|a, b| b.1.total_cmp(&a.1).then(b.0.cmp(&a.0)));
    found.truncate(most);
    found
}

/// One picture: four bytes a pixel, row by row, as in `api::Frame`.
#[derive(Clone, Copy)]
pub struct Picture<'a> {
    pub rgba: &'a [u8],
    pub width: usize,
    pub height: usize,
}

/// The marks of the model around and in place of what is not words.
struct Marks {
    start: u32,
    end: u32,
    /// Begin, one place, end.
    picture: [u32; 3],
    film: [u32; 3],
    sound: [u32; 3],
}

struct Joined {
    model: Model,
    words: Words,
    marks: Marks,
}

#[derive(Clone, Copy, PartialEq)]
enum Sense {
    See,
    Hear,
}

#[derive(Default)]
struct Held {
    joined: Option<Arc<Joined>>,
    sense: Option<(Sense, Arc<Model>)>,
    /// Counts `close`: what was being opened then is not kept.
    turn: u64,
}

#[derive(Clone)]
pub struct Finder {
    folder: PathBuf,
    /// Only locked for a moment, so the window's thread may close.
    held: Arc<Mutex<Held>>,
    /// Held while one thing is worked on, so that nothing is opened twice.
    busy: Arc<Mutex<()>>,
}

fn joined(folder: &Path) -> Result<Joined, Fault> {
    let words = Words::read(&std::fs::read(folder.join(FILES[1]))?).ok_or("the word list is damaged")?;
    let mark = |name| words.mark(name).ok_or("a mark is missing");
    let marks = Marks {
        start: mark("<bos>")?,
        end: mark("<eos>")?,
        picture: [mark("<|image>")?, mark("<|image|>")?, mark("<image|>")?],
        film: [mark("<|image>")?, mark("<|video|>")?, mark("<image|>")?],
        sound: [mark("<|audio>")?, mark("<|audio|>")?, mark("<audio|>")?],
    };
    Ok(Joined { model: Model::load_file(folder.join(FILES[0]))?, words, marks })
}

impl Joined {
    /// `rows` stand in for the places among `ids`, in the same order.
    fn read(&self, ids: Vec<u32>, rows: Vec<f32>) -> Result<Meaning, Fault> {
        let places = [self.marks.picture[1], self.marks.film[1], self.marks.sound[1]];
        // The graph itself does not notice when they do not fit together.
        if rows.len() != ids.iter().filter(|i| places.contains(i)).count() * ROW {
            return Err("the rows do not fit the places".into());
        }
        let ids = NdTensor::from_data([1, ids.len()], ids.into_iter().map(|i| i as i32).collect::<Vec<_>>());
        let rows = NdTensor::from_data([rows.len() / ROW, ROW], rows);
        let inputs = vec![(self.model.node_id("input_ids")?, ids.view().into()), (self.model.node_id("features")?, rows.view().into())];
        let out = self.model.run(inputs, &[self.model.node_id("sentence_embedding")?], None)?;
        let vector: NdTensor<f32, 2> = out.into_iter().next().ok_or("no vector")?.try_into()?;
        Meaning::new(&vector.to_vec()).ok_or_else(|| "no direction".into())
    }
    /// Start, what is kept, end.
    fn kept(&self, blocks: Vec<([u32; 3], Vec<f32>)>) -> Result<Meaning, Fault> {
        let mut ids = vec![self.marks.start];
        ids.extend(self.words.plain("title: none | text: "));
        let mut rows = Vec::new();
        for ([begin, place, end], these) in blocks {
            ids.push(begin);
            ids.extend(std::iter::repeat_n(place, these.len() / ROW));
            ids.push(end);
            rows.extend(these);
        }
        ids.push(self.marks.end);
        self.read(ids, rows)
    }
}

impl Finder {
    /// `folder` holds [`FILES`].
    pub fn new(folder: PathBuf) -> Self {
        Finder { folder, held: Arc::default(), busy: Arc::default() }
    }
    /// Gives the memory back; it opens again by itself.
    pub fn close(&self) {
        let mut held = lock(&self.held);
        *held = Held { turn: held.turn + 1, ..Held::default() };
    }

    fn joined(&self) -> Result<Arc<Joined>, Fault> {
        let turn = {
            let held = lock(&self.held);
            if let Some(j) = &held.joined {
                return Ok(j.clone());
            }
            held.turn
        };
        let new = Arc::new(joined(&self.folder)?);
        let mut held = lock(&self.held);
        if held.turn == turn {
            held.joined = Some(new.clone());
        }
        Ok(new)
    }
    fn sense(&self, which: Sense) -> Result<Arc<Model>, Fault> {
        let turn = {
            let mut held = lock(&self.held);
            match &held.sense {
                Some((s, m)) if *s == which => return Ok(m.clone()),
                // The other one goes before this one comes.
                _ => held.sense = None,
            }
            held.turn
        };
        let new = Arc::new(Model::load_file(self.folder.join(FILES[if which == Sense::See { 2 } else { 3 }]))?);
        let mut held = lock(&self.held);
        if held.turn == turn {
            held.sense = Some((which, new.clone()));
        }
        Ok(new)
    }

    fn see(&self, picture: Picture) -> Result<Vec<f32>, Fault> {
        let seen = see::prepare(picture.rgba, picture.width, picture.height).ok_or("not a picture")?;
        let model = self.sense(Sense::See)?;
        let patches = seen.pixels.len() / see::WIDE;
        let pixels = NdTensor::from_data([1, patches, see::WIDE], seen.pixels);
        let places = NdTensor::from_data([1, patches, 2], seen.places);
        let inputs = vec![(model.node_id("pixel_values")?, pixels.view().into()), (model.node_id("pixel_position_ids")?, places.view().into())];
        rows(&model, inputs, "image_features", seen.tokens)
    }
    fn hear(&self, sound: &[f32]) -> Result<Vec<f32>, Fault> {
        let heard = Mel::new().picture(sound);
        let model = self.sense(Sense::Hear)?;
        let heard = NdTensor::from_data([1, heard.len() / hear::MELS, hear::MELS], heard);
        rows(&model, vec![(model.node_id("input_features")?, heard.view().into())], "audio_features", hear::places(sound.len()))
    }

    /// What a person looks for.
    pub fn question(&self, words: &str) -> Result<Meaning, Fault> {
        self.read("task: search result | query: ", words)
    }
    /// Words that are kept: a message, or what `Ears::words` made out of a voice note.
    pub fn words(&self, words: &str) -> Result<Meaning, Fault> {
        self.read("title: none | text: ", words)
    }
    fn read(&self, front: &str, words: &str) -> Result<Meaning, Fault> {
        let _one = lock(&self.busy);
        let joined = self.joined()?;
        // More letters than this never fit in.
        let words: String = words.split_whitespace().collect::<Vec<_>>().join(" ").chars().take(LONGEST * 8).collect();
        let mut ids = vec![joined.marks.start];
        ids.extend(joined.words.plain(&format!("{front}{words}")));
        ids.truncate(LONGEST - 1);
        ids.push(joined.marks.end);
        joined.read(ids, Vec::new())
    }
    pub fn picture(&self, picture: Picture) -> Result<Meaning, Fault> {
        let _one = lock(&self.busy);
        let rows = self.see(picture)?;
        let joined = self.joined()?;
        joined.kept(vec![(joined.marks.picture, rows)])
    }
    /// One channel at 16 kHz, from -1 to 1. A meaning for every ten seconds of the first minute; none for next to no sound.
    pub fn sound(&self, sound: &[f32]) -> Result<Vec<Meaning>, Fault> {
        let _one = lock(&self.busy);
        self.pieces(sound)
    }
    fn pieces(&self, sound: &[f32]) -> Result<Vec<Meaning>, Fault> {
        let mut all = Vec::new();
        for piece in sound.chunks(PIECE).take(PIECES).filter(|p| p.len() >= SHORTEST) {
            let rows = self.hear(piece)?;
            let joined = self.joined()?;
            all.push(joined.kept(vec![(joined.marks.sound, rows)])?);
        }
        Ok(all)
    }
    /// A film: a few pictures of it (choose them with `see::frames` and [`FRAMES`]) and its sound, which may be empty. The
    /// first meaning is that of the pictures together, the others are those of the sound.
    pub fn film(&self, pictures: &[Picture], sound: &[f32]) -> Result<Vec<Meaning>, Fault> {
        if pictures.is_empty() {
            return Err("no pictures".into());
        }
        let _one = lock(&self.busy);
        let seen = pictures.iter().take(see::FRAMES).map(|p| self.see(*p)).collect::<Result<Vec<_>, _>>()?;
        let joined = self.joined()?;
        let mut all = vec![joined.kept(seen.into_iter().map(|rows| (joined.marks.film, rows)).collect())?];
        all.extend(self.pieces(sound)?);
        Ok(all)
    }
}

/// Runs a graph that sees or hears and gives its rows, `count` of them.
fn rows(model: &Model, inputs: Vec<(rten::NodeId, rten::ValueOrView)>, output: &str, count: usize) -> Result<Vec<f32>, Fault> {
    let out = model.run(inputs, &[model.node_id(output)?], None)?;
    let rows: NdTensor<f32, 2> = out.into_iter().next().ok_or("no rows")?.try_into()?;
    if rows.shape() != [count, ROW] {
        return Err("rows of another shape".into());
    }
    Ok(rows.to_vec())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn towards(i: usize, more: f32) -> Meaning {
        let mut v = vec![0.0; 768];
        (v[i], v[9], v[700]) = (1.0, more, 50.0);
        Meaning::new(&v).unwrap()
    }

    #[test]
    fn a_meaning_comes_back_from_its_bytes() {
        let (a, b) = (towards(0, -0.5), towards(1, 0.25));
        let all = [a.bytes(), b.bytes()].concat();
        assert!(Meaning::read(&all).unwrap() == [a, b] && Meaning::read(&all[1..]).is_none() && Meaning::read(&[]).unwrap().is_empty());
        assert!((a.alike(&a) - 1.0).abs() < 1e-6);
        assert!(Meaning::new(&[0.0; 768]).is_none() && Meaning::new(&[f32::NAN; 768]).is_none() && Meaning::new(&[1.0; 9]).is_none());
    }

    #[test]
    fn the_best_comes_first_and_the_rest_stays_out() {
        let q = towards(0, 0.0);
        let (near, far, other) = ([towards(0, 0.2)], [towards(0, 0.9)], [towards(1, 0.0)]);
        // The best meaning of several counts.
        let two = [towards(1, 0.0), towards(0, 0.0)];
        let all: [&[Meaning]; 6] = [&far, &near, &other, &two, &near, &[]];
        let found = |floor, most| nearest(&q, &all, floor, most).into_iter().map(|f| f.0).collect::<Vec<_>>();
        assert_eq!(found(0.5, 9), [3, 4, 1, 0]);
        assert_eq!((found(0.5, 2), found(0.9, 9)), (vec![3, 4], vec![3, 4, 1]));
    }

    #[test]
    fn without_its_files_it_says_so() {
        let f = Finder::new("/nowhere".into());
        let grey = Picture { rgba: &[90; 16], width: 2, height: 2 };
        assert!(f.question("a dog").is_err() && f.picture(grey).is_err() && f.film(&[grey], &[]).is_err() && f.film(&[], &[]).is_err());
        assert!(f.sound(&[0.0; 16_000]).is_err() && f.sound(&[0.0; 100]).unwrap().is_empty());
        assert!(f.picture(Picture { width: 3, ..grey }).is_err());
    }
}
