//! Hears whether somebody is speaking and when they are done, with SAVA by Inworld AI (ONNX), on this device.

use std::ops::Range;
use std::path::Path;
use std::sync::Arc;

use rten::{Model, NodeId, Value, ValueOrView};
use rten_tensor::prelude::*;
use rten_tensor::{NdTensor, Tensor};

pub type Fault = Box<dyn std::error::Error + Send + Sync>;

/// Samples a second it hears.
pub const RATE: usize = 16_000;
/// The name its file is kept under.
pub const FILE: &str = "sava.onnx";
/// The model takes 40 ms at a time.
const FRAME: usize = 640;
/// Its surer answer is about the sound of three frames ago.
const LATE: usize = 3;

/// The limits below were chosen by thought and tried on synthetic speech only.
const SPEECH: f32 = 0.5;
/// Below this it is quiet. Between the two all stays as it was.
const QUIET: f32 = 0.35;
/// So sure that the person is done.
const TURN: f32 = 0.5;
/// Frames of speech in a row that make a start (80 ms), and of quiet that make an end (320 ms).
const START: usize = 2;
const END: usize = 8;
/// So long without sure speech (1 s) is a pause too, though noise keeps it from being quiet.
const UNSURE: usize = 25;
/// After this long without speech (2 s) the person is done, whatever the model says and whatever rustles.
const LONGEST_WAIT: usize = 50;
/// Left standing around the speech when a recording is cut: 240 ms.
const EDGE: usize = 6 * FRAME;

const KEYS: &[usize] = &[1, 512, 2, 64];
const CONV: &[usize] = &[1, 3, 1280];
const SSM: &[usize] = &[1, 16, 64, 128];
/// What the model remembers, in the order of `state_spec.json`; all zeros at first. A shape without sides is a counter.
const STATES: [&[usize]; 19] = [&[1, 240], &[1, 1, 513], CONV, SSM, CONV, SSM, CONV, SSM, KEYS, KEYS, &[], KEYS, KEYS, &[], KEYS, KEYS, &[], &[1], &[]];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Heard {
    /// Somebody began to speak, also when they go on after a pause.
    Started,
    /// They stopped speaking; maybe only for a moment.
    Ended,
    /// They are done and wait for an answer. Comes once, after `Ended`.
    Done,
}

/// The model. One for the whole app; each [`Listener`] has its own memory.
pub struct Vad {
    model: Model,
    sound: NodeId,
    states: Vec<NodeId>,
    /// The surer speech answer, the turn answer, then the new memory.
    outputs: Vec<NodeId>,
}

impl Vad {
    pub fn open(folder: &Path) -> Result<Arc<Self>, Fault> {
        let model = Model::load_file(folder.join(FILE))?;
        let mut outputs = vec![model.node_id("lookahead")?, model.node_id("turn")?];
        let mut states = Vec::new();
        for i in 0..STATES.len() {
            states.push(model.node_id(&format!("state_in_{i}"))?);
            outputs.push(model.node_id(&format!("state_out_{i}"))?);
        }
        Ok(Arc::new(Vad { sound: model.node_id("pcm")?, model, states, outputs }))
    }

    /// Listens live. Slow work: not on the window's thread.
    pub fn listen(self: &Arc<Self>) -> Listener {
        Listener { memory: Memory::new(), vad: self.clone(), waiting: Vec::with_capacity(FRAME), rule: Rule::default() }
    }

    /// Where the speech lies in a recording, with a little room around it. Empty if nobody speaks.
    /// Runs over the whole recording, so its time grows with it; stops with an error when `going` says no.
    pub fn trim(&self, sound: &[f32], going: &dyn Fn() -> bool) -> Result<Range<usize>, Fault> {
        let mut memory = Memory::new();
        let mut speech = Vec::new();
        let frames = sound.len().div_ceil(FRAME);
        // The answers come late, so some silence goes in after the end.
        for i in 0..frames + if frames > 0 { LATE } else { 0 } {
            if !going() {
                return Err("Stopped.".into());
            }
            let rest = sound.get(i * FRAME..).unwrap_or(&[]);
            let mut frame = [0.0; FRAME];
            let n = rest.len().min(FRAME);
            frame[..n].copy_from_slice(&rest[..n]);
            let (now, _) = memory.step(self, &frame)?;
            if i >= LATE {
                speech.push(now);
            }
        }
        Ok(around(&speech, sound.len()))
    }
}

/// From the first frame with speech to the last. Unsure frames count: a lost word is worse than some silence.
fn around(speech: &[f32], samples: usize) -> Range<usize> {
    let some = |s: &f32| *s >= QUIET;
    match (speech.iter().position(some), speech.iter().rposition(some)) {
        (Some(first), Some(last)) => (first * FRAME).saturating_sub(EDGE)..((last + 1) * FRAME + EDGE).min(samples),
        _ => 0..0,
    }
}

struct Memory(Vec<Value>);

impl Memory {
    fn new() -> Self {
        Memory(STATES.iter().map(|s| if s.is_empty() { Tensor::<i32>::zeros(s).into() } else { Tensor::<f32>::zeros(s).into() }).collect())
    }

    /// Takes one frame in: how likely speech is (three frames ago), and how likely it is that the turn is over.
    fn step(&mut self, vad: &Vad, sound: &[f32; FRAME]) -> Result<(f32, f32), Fault> {
        let sound = NdTensor::from_data([1, FRAME], sound.to_vec());
        let mut inputs: Vec<(NodeId, ValueOrView)> = vec![(vad.sound, sound.view().into())];
        inputs.extend(vad.states.iter().zip(&self.0).map(|(id, v)| (*id, v.into())));
        let mut out = vad.model.run(inputs, &vad.outputs, None)?.into_iter();
        let mut first = || -> Result<f32, Fault> {
            let all: Tensor<f32> = out.next().ok_or("no answer")?.try_into()?;
            let first = all.iter().next().copied();
            Ok(first.filter(|p| p.is_finite()).ok_or("no number")?)
        };
        // The turn has four answers: over now, or within 200, 400 or 800 ms.
        let answer = (first()?, first()?);
        self.0 = out.collect();
        Ok(answer)
    }
}

/// Fed with the microphone's sound; tells what it hears.
pub struct Listener {
    vad: Arc<Vad>,
    memory: Memory,
    /// Sound that does not fill a frame yet.
    waiting: Vec<f32>,
    rule: Rule,
}

impl Listener {
    /// Takes the next sound in, 20 ms or any other length. Every second packet of 20 ms runs the model.
    pub fn push(&mut self, sound: &[i16]) -> Result<Vec<Heard>, Fault> {
        let mut heard = Vec::new();
        for s in sound {
            self.waiting.push(f32::from(*s) / 32768.0);
            if let Ok(frame) = <&[f32; FRAME]>::try_from(&self.waiting[..]) {
                let answer = self.memory.step(&self.vad, frame);
                self.waiting.clear();
                let (speech, turn) = answer?;
                heard.extend(self.rule.next(speech, turn));
            }
        }
        Ok(heard)
    }

    /// Forgets all it heard. For the next talk, or after the pet itself spoke.
    pub fn reset(&mut self) {
        self.memory = Memory::new();
        self.waiting.clear();
        self.rule = Rule::default();
    }
}

/// Makes calm events out of the numbers of each frame.
#[derive(Default)]
struct Rule {
    speaking: bool,
    /// They spoke, and `Done` is still to come.
    open: bool,
    /// Frames of speech, and of quiet, in a row.
    loud: usize,
    quiet: usize,
    /// Frames since the last real speech, and how sure the model was since then that they are done.
    since: usize,
    over: f32,
}

impl Rule {
    fn next(&mut self, speech: f32, turn: f32) -> Vec<Heard> {
        self.loud = if speech >= SPEECH { self.loud + 1 } else { 0 };
        self.quiet = if speech < QUIET { self.quiet + 1 } else { 0 };
        if self.loud >= START || self.speaking && self.loud > 0 {
            (self.since, self.over) = (0, 0.0);
        } else {
            (self.since, self.over) = (self.since + 1, self.over.max(turn));
        }
        let mut heard = Vec::new();
        if !self.speaking && self.loud >= START {
            (self.speaking, self.open) = (true, true);
            heard.push(Heard::Started);
        } else if self.speaking && (self.quiet >= END || self.since >= UNSURE) {
            self.speaking = false;
            heard.push(Heard::Ended);
        }
        if self.open && !self.speaking && (self.over >= TURN || self.since >= LONGEST_WAIT) {
            self.open = false;
            heard.push(Heard::Done);
        }
        heard
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use Heard::*;

    /// Runs the rule over (speech, turn, how many frames); gives each event with its frame.
    fn events(parts: &[(f32, f32, usize)]) -> Vec<(usize, Heard)> {
        let mut rule = Rule::default();
        let frames = parts.iter().flat_map(|(s, t, n)| std::iter::repeat_n((*s, *t), *n));
        frames.enumerate().flat_map(|(i, (s, t))| rule.next(s, t).into_iter().map(move |h| (i, h))).collect()
    }

    #[test]
    fn a_pause_is_not_the_end_of_the_turn() {
        let heard = events(&[(0.0, 0.9, 20), (0.9, 0.0, 10), (0.1, 0.1, 15), (0.9, 0.0, 10), (0.1, 0.8, 30)]);
        assert_eq!(heard, [(21, Started), (37, Ended), (46, Started), (62, Ended), (62, Done)]);
    }

    #[test]
    fn long_quiet_ends_the_turn_by_itself_and_only_once() {
        assert_eq!(events(&[(0.9, 0.0, 10), (0.0, 0.0, 200)]), [(1, Started), (17, Ended), (59, Done)]);
    }

    #[test]
    fn a_click_and_a_dip_change_nothing() {
        assert_eq!(events(&[(0.0, 0.9, 5), (0.9, 0.0, 1), (0.0, 0.9, 80)]), []);
        assert_eq!(events(&[(0.9, 0.0, 5), (0.1, 0.9, 7), (0.9, 0.0, 5), (0.4, 0.9, 20)]), [(1, Started)]);
    }

    #[test]
    fn noise_cannot_keep_a_turn_open_for_ever() {
        assert_eq!(events(&[(0.9, 0.0, 10), (0.4, 0.0, 1500)]), [(1, Started), (34, Ended), (59, Done)]);
        let mut rustling = vec![(0.9, 0.0, 10)];
        rustling.extend([(0.1, 0.0, 39), (0.45, 0.0, 1), (0.6, 0.0, 1)].repeat(20));
        assert_eq!(events(&rustling), [(1, Started), (17, Ended), (59, Done)]);
    }

    #[test]
    fn an_early_sure_answer_is_remembered() {
        assert_eq!(events(&[(0.9, 0.0, 10), (0.1, 0.95, 4), (0.1, 0.2, 60)]), [(1, Started), (17, Ended), (17, Done)]);
    }

    #[test]
    fn a_recording_is_cut_with_room_around_the_speech() {
        let mut speech = vec![0.0; 100];
        assert_eq!(around(&speech, 64_000), 0..0);
        assert_eq!(around(&[], 0), 0..0);
        speech[40..50].fill(0.9);
        assert_eq!(around(&speech, 64_000), 34 * FRAME..56 * FRAME);
        speech[0] = 0.4;
        speech[99] = 0.4;
        assert_eq!(around(&speech, 63_500), 0..63_500, "never beyond the sound");
    }

    /// Needs the real file in `target/work/voice/vad`, and `speech.wav` there: 16 kHz, one channel, 16 bits,
    /// with speech that has at least a second of silence before and after it.
    #[test]
    #[ignore]
    fn the_real_model_hears_speech() {
        let work = Path::new(env!("CARGO_MANIFEST_DIR")).join("target/work/voice/vad");
        let vad = Vad::open(&work).unwrap();
        let wav = std::fs::read(work.join("speech.wav")).unwrap();
        let at = wav.windows(4).position(|w| w == b"data").unwrap() + 8;
        let mut sound: Vec<i16> = wav[at..].chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]])).collect();
        let whole: Vec<f32> = sound.iter().map(|s| f32::from(*s) / 32768.0).collect();
        let kept = vad.trim(&whole, &|| true).unwrap();
        assert!(!kept.is_empty() && kept.start > 0 && kept.end < whole.len(), "{kept:?}");
        sound.extend([0; 3 * RATE]);
        let (mut listener, begin) = (vad.listen(), std::time::Instant::now());
        let heard: Vec<Heard> = sound.chunks(320).flat_map(|p| listener.push(p).unwrap()).collect();
        println!("{heard:?}, {:.1} ms a frame", begin.elapsed().as_secs_f64() * 1000.0 / (sound.len() / FRAME) as f64);
        assert_eq!((heard.first(), heard.last()), (Some(&Started), Some(&Done)));
        assert!(vad.trim(&vec![0.0; 2 * RATE], &|| true).unwrap().is_empty());
    }
}
