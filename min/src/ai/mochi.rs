//! Mochi's own small language model (FunctionGemma 270M, trained for Sol, a small ONNX file): it reads the talk so
//! far, picks one of the animations and answers in two short lines. On this device, in Rust only.

use std::path::Path;
use std::sync::{Mutex, OnceLock};

use rten::{Model, NodeId, Value, ValueOrView};
use rten_tensor::prelude::*;
use rten_tensor::{NdTensor, Tensor};

use super::whisper::Fault;
use super::cache::Kept;
use super::fetch::lock;
use super::words::Words;

pub const FILES: [&str; 2] = ["mochi.onnx", "mochi-words.bin"];
/// What stands in front of every talk: who Mochi is, and the call it can make.
const HEAD: &str = include_str!("../../assets/pet/mochi-head.txt");
const LAYERS: usize = 18;
/// Numbers that a layer keeps of a token, for its key and for its value.
pub const WIDE: usize = 256;
/// Tokens a reply may have; two short lines need about 60, more in scripts that are cut finely.
const MOST: usize = 130;
/// Tokens of the talk itself, after `HEAD`. Short, so that a phone answers in a few seconds.
pub const ROOM: usize = 480;
/// Of that, for what was said in earlier talks.
const FOR_EARLIER: usize = ROOM / 5;

const TURN: &str = "<start_of_turn>";
const END: &str = "<end_of_turn>";
const CALL: &str = "<start_function_call>call:play_anim{anim:<escape>";

/// What the pet knows about the moment.
#[derive(Debug, Clone, PartialEq)]
pub struct State {
    /// The tag of the language, where the script tells it.
    pub lang: Option<String>,
    pub affection: f32,
    pub energy: f32,
    /// `morning`, `afternoon`, `evening` or `night`.
    pub time: &'static str,
}

impl State {
    fn line(&self) -> String {
        let lang = self.lang.as_ref().map(|l| format!("lang={l} ")).unwrap_or_default();
        format!("[EMOTION_STATE {lang}affection={:.2} energy={:.2} time={}]\n", self.affection, self.energy, self.time)
    }
}

/// The call that starts an animation, as the model writes it.
#[derive(Debug, Clone, PartialEq)]
pub struct Call {
    pub anim: String,
    pub arousal: f32,
    pub score: f32,
    pub valence: f32,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Reply {
    pub call: Call,
    pub words: String,
}

impl Reply {
    fn turn(&self) -> (String, &str) {
        let c = &self.call;
        (format!("{CALL}{}<escape>,arousal:{},emotion_score:{},valence:{}}}<end_function_call>\n", c.anim, c.arousal, c.score, c.valence), &self.words)
    }
}

/// One message to the pet with its answer.
#[derive(Debug, Clone, PartialEq)]
pub struct Turn {
    pub state: State,
    pub user: String,
    pub reply: Reply,
}

/// What it remembers beside the live talk.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct Memory {
    /// Everybody the person knows, with what they are: always all of them.
    pub friends: Vec<(String, String)>,
    /// Pieces of earlier talks, the most fitting first.
    pub earlier: Vec<String>,
}

/// The whole prompt after `HEAD`: a fifth for earlier talks, all friends, and in the rest as many of the
/// newest turns as fit. The new message always is in it, cut when it is endless.
pub fn prompt(w: &Words, memory: &Memory, turns: &[Turn], state: &State, user: &str) -> Vec<u32> {
    let clean = |s: &str| s.split_whitespace().collect::<Vec<_>>().join(" ").replace(['[', ']'], "");
    let mut about = Vec::new();
    if !memory.friends.is_empty() {
        let all: Vec<String> = memory.friends.iter().map(|(n, t)| if t.is_empty() { clean(n) } else { format!("{} ({})", clean(n), clean(t)) }).collect();
        about.extend(w.plain(&format!("Friends: {}.", all.join(", "))));
    }
    let mut earlier = Vec::new();
    for piece in &memory.earlier {
        let more = w.plain(&format!("{}{}", if earlier.is_empty() { " Earlier: " } else { "; " }, clean(piece)));
        if earlier.len() + more.len() <= FOR_EARLIER {
            earlier.extend(more);
        }
    }
    about.extend(earlier);

    let open = w.with_marks(&format!("{TURN}user\n"));
    let answer = w.with_marks(&format!("{END}\n{TURN}model\n"));
    let mut now = w.plain(&state.line());
    let mut said = w.plain(user.trim());
    said.truncate(ROOM / 2);
    now.extend(said);
    let mut left = ROOM.saturating_sub(about.len() + now.len());
    let mut live: Vec<Vec<u32>> = Vec::new();
    for t in turns.iter().rev() {
        let (call, words) = t.reply.turn();
        let mut ids = w.plain(&t.state.line());
        ids.extend(w.plain(t.user.trim()));
        ids.extend(&answer);
        ids.extend(w.with_marks(&call));
        ids.extend(w.plain(words));
        ids.extend(w.with_marks(&format!("{END}\n")));
        if ids.len() + open.len() > left {
            break;
        }
        left -= ids.len() + open.len();
        live.push(ids);
    }
    let mut out = Vec::new();
    for (i, turn) in live.into_iter().rev().chain([now]).enumerate() {
        out.extend(&open);
        if i == 0 && !about.is_empty() {
            out.extend(w.plain("[MEMORY_CONSOLIDATED] "));
            out.extend(&about);
            out.extend(w.plain("\n"));
        }
        out.extend(turn);
    }
    out.extend(answer);
    out
}

/// The call and the words in what the model wrote after `CALL`. `None` when it is not of that form.
fn parse(text: &str) -> Option<Reply> {
    let (anim, rest) = text.split_once("<escape>")?;
    let (numbers, words) = rest.split_once('}')?;
    let number = |name: &str| numbers.split(',').find_map(|p| p.trim().strip_prefix(name)?.strip_prefix(':')?.parse::<f32>().ok()).filter(|n| n.is_finite());
    let call = Call { anim: anim.into(), arousal: number("arousal")?.clamp(0.0, 1.0), score: number("emotion_score")?.clamp(0.0, 1.0), valence: number("valence")?.clamp(-1.0, 1.0) };
    Some(Reply { call, words: words.trim().into() })
}

pub struct Mochi {
    model: Model,
    words: Words,
    input: NodeId,
    memory: Vec<NodeId>,
    outputs: Vec<NodeId>,
    /// `HEAD` and the model's state after it, worked out once.
    head: OnceLock<(Vec<u32>, Kept)>,
    /// The same after the last answer: the next one starts where the two talks part.
    last: Mutex<Option<(Vec<u32>, Kept)>>,
}

impl Mochi {
    pub fn open(folder: &Path) -> Result<Self, Fault> {
        let model = Model::load_file(folder.join(FILES[0]))?;
        let words = Words::read(&std::fs::read(folder.join(FILES[1]))?).ok_or("the word list is damaged")?;
        let (mut memory, mut outputs) = (Vec::new(), vec![model.node_id("logits")?]);
        for i in 0..LAYERS {
            for part in ["key", "value"] {
                memory.push(model.node_id(&format!("past_key_values.{i}.{part}"))?);
                outputs.push(model.node_id(&format!("present.{i}.{part}"))?);
            }
        }
        Ok(Mochi { input: model.node_id("input_ids")?, memory, outputs, model, words, head: OnceLock::new(), last: Mutex::default() })
    }

    pub fn words(&self) -> &Words {
        &self.words
    }

    /// Reads on from `past`; gives the scores of the next token and what to read on from.
    fn step(&self, past: Vec<Value>, ids: &[u32]) -> Result<(Vec<f32>, Vec<Value>), Fault> {
        let ids = NdTensor::from_data([1, ids.len()], ids.iter().map(|i| *i as i32).collect::<Vec<_>>());
        let mut inputs: Vec<(NodeId, ValueOrView)> = vec![(self.input, ids.view().into())];
        inputs.extend(self.memory.iter().copied().zip(past.into_iter().map(ValueOrView::Value)));
        let mut out = self.model.run(inputs, &self.outputs, None)?.into_iter();
        let scores: NdTensor<f32, 2> = out.next().ok_or("no scores")?.try_into()?;
        Ok((scores.iter().copied().collect(), out.collect()))
    }

    /// Makes the first answer fast: reads what stands in front of every talk.
    pub fn warm(&self) -> Result<&(Vec<u32>, Kept), Fault> {
        if self.head.get().is_none() {
            let none = (0..LAYERS * 2).map(|_| Tensor::<f32>::zeros(&[1, 1, 0, WIDE]).into()).collect();
            let ids = self.words.with_marks(HEAD);
            let (_, past) = self.step(none, &ids)?;
            let _ = self.head.set((ids, Kept::pack(past)?));
        }
        self.head.get().ok_or_else(|| "not read".into())
    }

    /// Writes one answer. `so_far` gets the call as soon as it stands, then the words each time there are
    /// more, and stops the writing with false. `None` when it was stopped or wrote no proper answer.
    pub fn answer(&self, talk: &[u32], seed: u64, allowed: &dyn Fn(&str) -> bool, so_far: &mut dyn FnMut(&Call, &str) -> bool) -> Result<Option<Reply>, Fault> {
        let end = self.words.mark(END).ok_or("no end mark")?;
        let shut = self.words.mark("<end_function_call>").ok_or("no call mark")?;
        let escape = self.words.mark("<escape>").ok_or("no text mark")?;
        let head = self.warm()?;
        let mut read = [&head.0[..], talk, &self.words.with_marks(CALL)].concat();
        let (mut past, known) = {
            let last = lock(&self.last);
            let same = last.as_ref().map_or(0, |l| l.0.iter().zip(&read).take_while(|(a, b)| a == b).count());
            // At least one token must be read to get scores.
            let same = same.min(read.len() - 1);
            match &*last {
                Some(l) if same > head.0.len() => (l.1.unpack(same), same),
                _ => (head.1.unpack(head.0.len()), head.0.len()),
            }
        };
        let mut ids = read[known..].to_vec();
        let (mut call, mut written, mut text) = (None::<Call>, Vec::new(), String::new());
        let mut dice = seed | 1;
        for _ in 0..MOST {
            let (mut scores, now) = self.step(past, &ids)?;
            past = now;
            let token = if call.is_none() {
                // The call is a matter of fact: always the likeliest.
                top(&scores)
            } else {
                for t in &written {
                    // Fewer lines that say the same word again and again.
                    let s: &mut f32 = &mut scores[*t as usize];
                    *s = if *s > 0.0 { *s / 1.1 } else { *s * 1.1 };
                }
                pick(&scores, 0.7, 0.9, &mut dice)
            };
            if token == end {
                break;
            }
            read.push(token);
            ids = vec![token];
            match &call {
                None if token == escape => {
                    // The movement is known before its numbers are: it can begin already.
                    let early = Call { anim: text.trim().into(), arousal: 0.0, score: 0.0, valence: 0.0 };
                    if !allowed(&early.anim) || !so_far(&early, "") {
                        return Ok(None);
                    }
                    text.push_str("<escape>");
                }
                None if token == shut => {
                    let Some(r) = parse(&text).filter(|r| allowed(&r.call.anim)) else { return Ok(None) };
                    if !so_far(&r.call, "") {
                        return Ok(None);
                    }
                    call = Some(r.call);
                }
                None => text.push_str(&self.words.text(&[token])),
                Some(c) => {
                    written.push(token);
                    let words = self.words.text(&written);
                    // Half a letter is not shown yet.
                    if !words.ends_with('\u{FFFD}') && !so_far(c, words.trim()) {
                        return Ok(None);
                    }
                }
            }
        }
        // The last token was chosen but not read.
        read.truncate(past.first().and_then(|v| v.shape().get(2).copied()).unwrap_or(0));
        *lock(&self.last) = Some((read, Kept::pack(past)?));
        let words = self.words.text(&written).trim().to_string();
        Ok(call.filter(|_| !words.is_empty()).map(|call| Reply { call, words }))
    }
}

fn top(scores: &[f32]) -> u32 {
    scores.iter().enumerate().max_by(|a, b| a.1.total_cmp(b.1)).map_or(0, |(i, _)| i as u32)
}

/// One of the likeliest tokens that together have `share` of the chance.
fn pick(scores: &[f32], heat: f32, share: f32, dice: &mut u64) -> u32 {
    let mut best: Vec<(u32, f32)> = Vec::with_capacity(41);
    for (i, s) in scores.iter().enumerate() {
        if best.len() < 40 || *s > best[best.len() - 1].1 {
            let at = best.partition_point(|b| b.1 >= *s);
            best.insert(at, (i as u32, *s));
            best.truncate(40);
        }
    }
    let Some(most) = best.first().map(|b| b.1) else { return 0 };
    best.iter_mut().for_each(|b| b.1 = ((b.1 - most) / heat).exp());
    let all: f32 = best.iter().map(|b| b.1).sum();
    let (mut sum, mut keep) = (0.0, 0);
    while keep < best.len() && sum < share * all {
        sum += best[keep].1;
        keep += 1;
    }
    *dice ^= *dice << 13;
    *dice ^= *dice >> 7;
    *dice ^= *dice << 17;
    let mut at = (*dice >> 40) as f32 / (1u64 << 24) as f32 * sum;
    for (id, chance) in &best[..keep] {
        at -= chance;
        if at <= 0.0 {
            return *id;
        }
    }
    best[0].0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_a_call() {
        let r = parse("hug<escape>,arousal:0.32,emotion_score:0.8,valence:-0.57}\nI am here.\nCome close.").unwrap();
        assert_eq!(r.call, Call { anim: "hug".into(), arousal: 0.32, score: 0.8, valence: -0.57 });
        assert_eq!(r.words, "I am here.\nCome close.");
        assert_eq!(parse("hug<escape>,arousal:9,emotion_score:0.8,valence:-7}").unwrap().call.valence, -1.0);
        assert!(parse("hug,arousal:1").is_none() && parse("hug<escape>,arousal:1}").is_none() && parse("hug<escape>,arousal:NaN,emotion_score:1,valence:1}").is_none());
    }

    #[test]
    fn picks_only_what_is_likely() {
        let mut dice = 77;
        let scores = [0.0, 9.0, 8.8, -3.0, 1.0];
        let seen: Vec<u32> = (0..200).map(|_| pick(&scores, 0.7, 0.9, &mut dice)).collect();
        assert!(seen.contains(&1) && seen.contains(&2) && seen.iter().all(|t| [1, 2].contains(t)));
        assert_eq!(top(&scores), 1);
    }

    /// Needs the trained files; `MOCHI` is their folder. Says how fast it is, too.
    #[test]
    #[ignore = "needs the model"]
    fn a_real_talk() {
        let folder = std::path::PathBuf::from(std::env::var("MOCHI").unwrap());
        let start = std::time::Instant::now();
        let m = Mochi::open(&folder).unwrap();
        println!("open {:?}", start.elapsed());
        m.warm().unwrap();
        println!("warm {:?}, head {} tokens, kept in {} KB", start.elapsed(), m.warm().unwrap().0.len(), m.warm().unwrap().1.bytes() / 1024);
        let state = |lang: Option<&str>| State { lang: lang.map(String::from), affection: 0.7, energy: 0.6, time: "evening" };
        let memory = Memory { friends: vec![("Asha".into(), "sister".into()), ("Ravi".into(), "friend".into())], earlier: vec!["User has an exam on friday".into()] };
        let mut turns: Vec<Turn> = Vec::new();
        let mut fine = 0;
        let talk = [(None, "i passed my exam!!"), (None, "but now i am so tired"), (Some("hi"), "मुझे भूख लगी है"), (Some("ta"), "ரொம்ப நன்றி"), (None, "can you dance for me?"), (None, "good night mochi")];
        for (lang, user) in talk {
            let ids = prompt(m.words(), &memory, &turns, &state(lang), user);
            assert!(ids.len() <= ROOM + 40, "{}", ids.len());
            let start = std::time::Instant::now();
            let mut first = None;
            let reply = m.answer(&ids, 7, &|a| crate::pet::mochi::Clip::of(a).is_some(), &mut |_, _| { first.get_or_insert(start.elapsed()); true }).unwrap();
            println!("{user} [{} tokens] => {reply:?} | call after {first:?}, whole {:?}", ids.len(), start.elapsed());
            if let Some(reply) = reply {
                fine += 1;
                turns.push(Turn { state: state(lang), user: user.into(), reply });
            }
        }
        assert!(fine >= 5, "{fine} of {} answered in the right form", talk.len());
    }
}
