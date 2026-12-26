//! Finds by meaning which earlier talks fit a message, with the text part of EmbeddingGemma 2 (a small ONNX
//! file). On this device, in Rust only; what it works out of a talk is never written to the disk.
//!
//! Who closes what: `Mind::nearest` leaves this model open, so that every answer of a talk comes at once
//! (about 300 MB while the talk page is shown):
//! - `Mind::close` (the page is left, or Sol locks) closes both and forgets the vectors as well.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use rten::{Model, NodeId};
use rten_tensor::prelude::*;
use rten_tensor::NdTensor;

use super::fetch::{lock, File, Source};
use super::whisper::Fault;
use super::words::Words;
use crate::crypto;

pub const FILES: [&str; 2] = ["memory-all.onnx", "memory-words.bin"];
/// Not offered for download while a fingerprint is missing.
pub static SOURCE: Source = Source {
    path: "/konradjr007/embeddinggemma-2-q4-ONNX/resolve/main",
    files: &[
        File { kept: FILES[0], there: "rten/memory-all.onnx", size: 189_389_522, sha256: "9e1381c168113f61a7fe83e80c1029ac66eca23efed1954d09623a0dae30796a" },
        File { kept: FILES[1], there: "rten/memory-words.bin", size: 4_151_307, sha256: "d12f42575a4cedf0b81855b5bd500f768a746361c4d49aba287145f8357dd635" },
    ],
};

/// Tokens the model takes at once, with both marks.
const LONGEST: usize = 256;
/// Numbers kept of its 768: the model is trained so that the first 256 stand alone.
const WIDE: usize = 256;
/// Talks less alike than this are seldom about the same thing. Even strangers score about 0.68 with this model.
const FLOOR: f32 = 0.70;
/// So long may new talks be read for one message. The rest is read with the next ones.
const PATIENCE: Duration = Duration::from_secs(4);

/// What turns a text into numbers; the tests have their own.
pub trait Reader: Send + Sync {
    fn read(&self, text: &str) -> Result<Vec<f32>, Fault>;
}

struct Gemma {
    model: Model,
    words: Words,
    input: NodeId,
    /// What is seen or heard goes in here; a text has none of it.
    features: NodeId,
    output: NodeId,
    start: u32,
    end: u32,
}

fn gemma(folder: &Path) -> Result<Arc<dyn Reader>, Fault> {
    let words = Words::read(&std::fs::read(folder.join(FILES[1]))?).ok_or("the word list is damaged")?;
    let model = Model::load_file(folder.join(FILES[0]))?;
    let mark = |name| words.mark(name).ok_or("a mark is missing");
    let (start, end) = (mark("<bos>")?, mark("<eos>")?);
    Ok(Arc::new(Gemma { input: model.node_id("input_ids")?, features: model.node_id("features")?, output: model.node_id("sentence_embedding")?, model, words, start, end }))
}

impl Reader for Gemma {
    fn read(&self, text: &str) -> Result<Vec<f32>, Fault> {
        let mut ids = vec![self.start];
        ids.extend(self.words.plain(text));
        ids.truncate(LONGEST - 1);
        ids.push(self.end);
        let ids = NdTensor::from_data([1, ids.len()], ids.iter().map(|i| *i as i32).collect::<Vec<_>>());
        let none = NdTensor::from_data([0, 512], Vec::<f32>::new());
        let out = self.model.run(vec![(self.input, ids.view().into()), (self.features, none.view().into())], &[self.output], None)?;
        let vector: NdTensor<f32, 2> = out.into_iter().next().ok_or("no vector")?.try_into()?;
        Ok(vector.iter().copied().collect())
    }
}

#[derive(Default)]
struct Held {
    model: Option<Arc<dyn Reader>>,
    /// By the fingerprint of the text.
    vectors: HashMap<[u8; 32], Arc<[f32]>>,
    /// Counts `forget`: work begun before it keeps nothing and ends.
    turn: u64,
}

#[derive(Clone)]
pub struct Recall {
    folder: PathBuf,
    open: fn(&Path) -> Result<Arc<dyn Reader>, Fault>,
    /// Only locked for a moment, so the window's thread may close and forget.
    held: Arc<Mutex<Held>>,
    /// Held while one message is worked on, so that the model is never opened twice.
    busy: Arc<Mutex<()>>,
}

impl Recall {
    pub fn new(folder: PathBuf) -> Self {
        Self::with(folder, gemma)
    }
    fn with(folder: PathBuf, open: fn(&Path) -> Result<Arc<dyn Reader>, Fault>) -> Self {
        Recall { folder, open, held: Arc::default(), busy: Arc::default() }
    }

    /// Gives the model's memory back. The vectors stay (1 KB for each talk); it opens again by itself.
    pub fn close(&self) {
        lock(&self.held).model = None;
    }
    /// Closes it and drops all it knows of the talks. Work under way ends without a result.
    pub fn forget(&self) {
        let mut held = lock(&self.held);
        *held = Held { turn: held.turn + 1, ..Held::default() };
    }

    /// The model, opened at the first use. `None` when the files are not there, or it was told to forget.
    fn model(&self, turn: u64) -> Option<Arc<dyn Reader>> {
        if let Some(m) = lock(&self.held).model.clone() {
            return Some(m);
        }
        let new = (self.open)(&self.folder).ok()?;
        let mut held = lock(&self.held);
        (held.turn == turn).then(|| held.model.insert(new).clone())
    }

    fn embed(&self, text: &str, asked: bool, turn: u64) -> Option<Arc<[f32]>> {
        let front = if asked { "task: search result | query: " } else { "title: none | text: " };
        // More letters than this never fit in; the marks of the model stay plain letters.
        let text: String = text.split_whitespace().collect::<Vec<_>>().join(" ").chars().take(LONGEST * 8).collect();
        let mut v = self.model(turn)?.read(&format!("{front}{text}")).ok()?;
        v.truncate(WIDE);
        let long = v.iter().map(|x| x * x).sum::<f32>().sqrt();
        if v.len() < WIDE || !long.is_finite() || long <= 0.0 {
            return None;
        }
        Some(v.into_iter().map(|x| x / long).collect())
    }

    /// The meaning of a text as 256 numbers of length 1: `asked` for a message, otherwise for something kept.
    /// Slow the first time: not on the window's thread. Close it afterwards.
    pub fn vector(&self, text: &str, asked: bool) -> Option<Arc<[f32]>> {
        let _one = lock(&self.busy);
        let turn = lock(&self.held).turn;
        self.embed(text, asked, turn)
    }

    /// Which of `texts` (the newest last) mean something like `question`: at most `most`, the best first.
    /// `None` when it could not look: then go by shared words. Slow: not on the window's thread.
    pub fn nearest(&self, question: &str, texts: &[String], most: usize) -> Option<Vec<usize>> {
        if texts.is_empty() || most == 0 || question.trim().is_empty() {
            return Some(Vec::new());
        }
        let _one = lock(&self.busy);
        let turn = lock(&self.held).turn;
        let asked = self.embed(question, true, turn)?;
        let start = Instant::now();
        let prints: Vec<[u8; 32]> = texts.iter().map(|t| crypto::sha256(t.as_bytes())).collect();
        // What was deleted from the diary is not kept here either.
        let now: HashSet<_> = prints.iter().collect();
        lock(&self.held).vectors.retain(|p, _| now.contains(p));
        let mut found = Vec::new();
        for (i, print) in prints.iter().enumerate().rev() {
            let known = {
                let held = lock(&self.held);
                if held.turn != turn {
                    return None;
                }
                held.vectors.get(print).cloned()
            };
            let vector = match known {
                Some(v) => v,
                None if start.elapsed() > PATIENCE || texts[i].trim().is_empty() => continue,
                None => {
                    let v = self.embed(&texts[i], false, turn)?;
                    let mut held = lock(&self.held);
                    if held.turn != turn {
                        return None;
                    }
                    held.vectors.insert(*print, v.clone());
                    v
                }
            };
            let alike: f32 = asked.iter().zip(vector.iter()).map(|(a, b)| a * b).sum();
            if alike >= FLOOR {
                found.push((alike, i));
            }
        }
        // Of two that fit as well, the newer one.
        found.sort_by(|a, b| b.0.total_cmp(&a.0).then(b.1.cmp(&a.1)));
        Some(found.into_iter().take(most).map(|f| f.1).collect())
    }
}

#[cfg(test)]
pub mod tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering::SeqCst};

    /// Knows three meanings: exams, food and sleep.
    struct Pretend;
    static READ: AtomicUsize = AtomicUsize::new(0);

    impl Reader for Pretend {
        fn read(&self, text: &str) -> Result<Vec<f32>, Fault> {
            assert_ne!(text.starts_with("title: none | text: "), text.starts_with("task: search result | query: "));
            if text.contains("counted") {
                READ.fetch_add(1, SeqCst);
            }
            if text.contains("broken") {
                return Err("broken".into());
            }
            let mut v = vec![0.0; 768];
            for (i, group) in [["exam", "test", "marks"], ["mango", "hungry", "rice"], ["sleep", "tired", "night"]].iter().enumerate() {
                v[i] = group.iter().filter(|w| text.contains(*w)).count() as f32 * 3.0;
            }
            v[3] = 1.0;
            v[4 + text.len() % 200] = 1.0;
            v[700] = 50.0; // cut off
            Ok(v)
        }
    }
    pub fn pretend() -> Recall {
        Recall::with(PathBuf::new(), |_| Ok(Arc::new(Pretend)))
    }
    fn texts(all: &[&str]) -> Vec<String> {
        all.iter().map(|t| t.to_string()).collect()
    }

    #[test]
    fn the_best_come_first_and_the_rest_stays_out() {
        let r = pretend();
        let all = texts(&["my exam test is on friday", "I ate mango", "good night", "exam marks and a mango", "hello"]);
        assert_eq!(r.nearest("how were your marks?", &all, 8), Some(vec![0, 3]));
        assert_eq!(r.nearest("how were your marks?", &all, 1), Some(vec![0]));
        assert_eq!(r.nearest("so hungry", &all, 8), Some(vec![1]));
        assert_eq!(r.nearest("what a day", &all[..3], 8), Some(vec![]));
        // The same twice: the newer one first.
        assert_eq!(r.nearest("rice", &texts(&["mango", "mango"]), 8), Some(vec![1, 0]));
        assert_eq!((r.nearest("x", &[], 8), r.nearest(" ", &all, 8)), (Some(vec![]), Some(vec![])));
        let v = r.vector("exam", false).unwrap();
        assert!(v.len() == WIDE && (v.iter().map(|x| x * x).sum::<f32>() - 1.0).abs() < 1e-5);
    }

    #[test]
    fn a_talk_is_read_once_until_it_is_forgotten() {
        let r = pretend();
        let all = texts(&["counted exam", "counted mango"]);
        r.nearest("exam", &all, 8).unwrap();
        r.close();
        assert!(lock(&r.held).model.is_none());
        r.nearest("mango", &all, 8).unwrap();
        assert_eq!(READ.load(SeqCst), 2);
        // Gone from the diary, gone from here.
        r.nearest("mango", &all[1..], 8).unwrap();
        assert_eq!(lock(&r.held).vectors.len(), 1);
        r.forget();
        assert!(lock(&r.held).vectors.is_empty() && lock(&r.held).model.is_none());
        r.nearest("mango", &all, 8).unwrap();
        assert_eq!(READ.load(SeqCst), 4);
    }

    #[test]
    fn when_it_cannot_look_it_says_so() {
        let all = texts(&["my exam", "broken"]);
        assert_eq!(Recall::new(PathBuf::from("/nowhere")).nearest("exam", &all, 8), None);
        assert_eq!(pretend().nearest("exam", &all, 8), None);
        assert_eq!(pretend().nearest("broken", &all[..1], 8), None);
        // Told to forget while it opened: nothing is kept.
        let r = pretend();
        let turn = lock(&r.held).turn;
        assert!(r.model(turn + 1).is_none());
        assert!(lock(&r.held).model.is_none());
    }

    /// Needs the real files; `MEMORY` is their folder. Says how fast and how sure it is, too.
    #[test]
    #[ignore = "needs the model"]
    fn it_finds_the_right_talk_by_meaning() {
        let r = Recall::new(PathBuf::from(std::env::var("MEMORY").unwrap()));
        let all = texts(&[
            "my maths exam is on friday and I am scared",
            "I ate too many mangoes today",
            "my sister moved to Chennai for work",
            "I broke my leg playing football",
            "we adopted a small brown puppy",
            "मेरे दादाजी अस्पताल में हैं",
            "मैंने नई साइकिल खरीदी",
            "आज बहुत बारिश हुई और मैं भीग गया",
            "எனக்கு புதிய வேலை கிடைத்தது",
            "நான் கிட்டார் வாசிக்க கற்றுக்கொள்கிறேன்",
            "அடுத்த வாரம் டெல்லிக்கு ரயிலில் போகிறேன்",
            "my phone screen cracked again",
        ]);
        let start = Instant::now();
        r.vector("hello", true).expect("it opens and reads");
        println!("opened and read in {:?}", start.elapsed());
        let start = Instant::now();
        let kept: Vec<_> = all.iter().map(|t| r.vector(t, false).unwrap()).collect();
        println!("{:?} for each talk", start.elapsed() / all.len() as u32);
        let ask = [
            ("did I tell you about the test at school?", 0), ("which fruit did I have?", 1), ("where does my sibling live now?", 2),
            ("why can't I walk well?", 3), ("do you remember my dog?", 4), ("how is grandpa doing?", 5), ("मेरे पास कौन सी सवारी है?", 6),
            ("क्या मेरी नौकरी के बारे में याद है?", 8), ("which instrument am I learning?", 9), ("நான் எங்கே பயணம் செய்கிறேன்?", 10),
            ("என் நாய் எப்படி இருக்கிறது?", 4), ("मेरी परीक्षा कब है?", 0), ("the weather was so bad", 7), ("I need to get my mobile repaired", 11),
        ];
        let (mut right, mut above, mut wrong) = (0, 0, Vec::new());
        for (question, talk) in ask {
            let q = r.vector(question, true).unwrap();
            let mut scores: Vec<(f32, usize)> = kept.iter().enumerate().map(|(i, k)| (q.iter().zip(k.iter()).map(|(a, b)| a * b).sum(), i)).collect();
            wrong.extend(scores.iter().filter(|s| s.1 != talk).map(|s| s.0));
            let own = scores[talk].0;
            scores.sort_by(|a, b| b.0.total_cmp(&a.0));
            println!("{question} => {} at {:.3}, the right one at {own:.3}, next {:.3}", scores[0].1, scores[0].0, scores[1].0);
            right += usize::from(scores[0].1 == talk);
            above += usize::from(r.nearest(question, &all, 8).unwrap().contains(&talk));
        }
        wrong.sort_by(f32::total_cmp);
        println!("{right} right and {above} above the floor, of {}; wrong ones: middle {:.3}, nine of ten below {:.3}, most {:.3}", ask.len(), wrong[wrong.len() / 2], wrong[wrong.len() * 9 / 10], wrong[wrong.len() - 1]);
        assert!(right + 2 >= ask.len() && above + 2 >= ask.len());
        // Others than those the floor was chosen with.
        let all = texts(&["my best friend is angry with me", "I got a new red guitar", "we are flying to Goa in May", "मुझे बुखार है", "मेरी बिल्ली खो गई", "இன்று என் பிறந்தநாள்", "I cannot sleep at night", "எனக்கு கணக்கு பாடம் பிடிக்காது"]);
        let ask = [("someone I am close to is upset", 0), ("which instrument did I buy?", 1), ("where is my holiday?", 2), ("am I still ill?", 3), ("did we find my pet?", 4), ("how old did I turn?", 5), ("मुझे नींद नहीं आती", 6), ("which school subject do I hate?", 7)];
        let (mut first, mut above) = (0, 0);
        for (question, talk) in ask {
            let found = r.nearest(question, &all, 8).unwrap();
            println!("{question} => {found:?}, right is {talk}");
            first += usize::from(found.first() == Some(&talk));
            above += usize::from(found.contains(&talk));
        }
        println!("fresh: {first} first and {above} above the floor, of {}", ask.len());
        for question in ["hi", "tell me a joke", "what is two plus two?"] {
            println!("about nothing kept: {question} => {:?}", r.nearest(question, &all, 8).unwrap());
        }
        assert!(first + 2 >= ask.len());
    }
}
