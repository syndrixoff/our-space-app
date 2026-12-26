//! Hold to talk: while a finger rests on the microphone it is a fluid orb that has melted into the
//! input box and shows what it hears. Lifting the finger ends it, and the words are written into the
//! text field. A short tap does something else, which the page decides.

use std::cell::{Cell, RefCell};
use std::collections::VecDeque;
use std::rc::Rc;
use std::sync::atomic::{AtomicU8, Ordering::SeqCst};
use std::sync::mpsc::Receiver;
use std::sync::{Arc, Mutex, MutexGuard};

use min_ui::prelude::*;

use crate::ui::signal::Signal;

use crate::ai::ears::{Ears, Stand};
use crate::ai::vad;
use crate::api::{Fault, Permit, BANDS};
use crate::media::audio::Decoder;
use crate::theme;
use crate::ui::media::Held;
use crate::ui::{kit::icons, language, Sol};

/// Shorter than this is a tap.
const TAP_MS: i64 = 280;
/// Whisper hears 30 seconds at a time.
const MOST_PACKETS: usize = 30 * 50;
/// Shorter holds have no words in them.
const LEAST_PACKETS: usize = 15;
/// The orb is part of the box this long after the press, in seconds.
const MELTS_IN: f32 = 0.32;
pub const HIGH: f32 = 48.0;

#[derive(Default)]
struct Heard {
    packets: Vec<Vec<u8>>,
    level: f32,
    /// The spectrum, each band falling slowly so that the eye can follow.
    bands: [f32; BANDS],
}

impl Heard {
    fn take(&mut self, opus: &[u8], level: f32, bands: &[f32; BANDS]) {
        if self.packets.len() < MOST_PACKETS {
            self.packets.push(opus.to_vec());
        }
        self.level = level.max(self.level * 0.86);
        self.bands.iter_mut().zip(bands).for_each(|(b, new)| *b = new.max(*b * 0.88));
    }
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

/// Whose turn it is while one talks without holding the microphone.
const YOURS: u8 = 0;
/// The person is done and the words are being made out.
const WRITING: u8 = 1;
/// The words wait, or the other side thinks: nothing is listened to.
const THEIRS: u8 = 2;
/// Nobody spoke for so long, or it cannot go on.
const OVER: u8 = 3;
/// Packets kept from before the first word: the model needs a moment to be sure that somebody speaks.
const BEFORE: usize = 25;
/// Packets without a word after which it stops listening by itself: 45 seconds.
const NOBODY: usize = 45 * 50;

/// A talk that goes back and forth without a finger on the microphone.
#[derive(Default)]
struct Free {
    turn: AtomicU8,
    words: Mutex<Option<String>>,
    /// Why it ended.
    fault: Mutex<Option<String>>,
}

impl Free {
    /// Finds where the person begins and is done, and writes down what they said. Ends with the microphone.
    fn follow(&self, ears: &Ears, language: Option<&str>, packets: Receiver<Vec<u8>>, wake: &min_ui::Sender<()>) -> Result<(), Fault> {
        let mut decoder = Decoder::new().ok_or(Fault::Damaged)?;
        let mut ear = ears.turns()?.listen();
        let mut before: VecDeque<Vec<i16>> = VecDeque::new();
        let (mut said, mut speaking, mut nobody): (Vec<i16>, bool, usize) = (Vec::new(), false, 0);
        for opus in packets {
            let sound = decoder.unpack(&opus);
            let events = ear.push(&sound).map_err(|_| Fault::Other("The speech model failed.".into()))?;
            if speaking {
                said.extend(&sound);
            } else {
                before.push_back(sound);
                if before.len() > BEFORE {
                    before.pop_front();
                }
            }
            nobody += 1;
            let mut done = said.len() >= MOST_PACKETS * 320;
            for e in events {
                match e {
                    vad::Heard::Started if !speaking => {
                        speaking = true;
                        said.extend(before.drain(..).flatten());
                    }
                    vad::Heard::Done => done = true,
                    _ => {}
                }
            }
            if speaking {
                nobody = 0;
            }
            if done && speaking {
                self.turn.store(WRITING, SeqCst);
                wake.send(());
                let sound: Vec<f32> = said.drain(..).map(|s| f32::from(s) / 32768.0).collect();
                let words = ears.words(&sound, language)?.trim().to_string();
                speaking = false;
                ear.reset();
                if words.is_empty() {
                    self.turn.store(YOURS, SeqCst);
                } else {
                    *lock(&self.words) = Some(words);
                    self.turn.store(THEIRS, SeqCst);
                }
                wake.send(());
            }
            if nobody >= NOBODY {
                break;
            }
        }
        Ok(())
    }
}

#[derive(Clone, Copy, PartialEq)]
enum Now {
    Resting,
    Listening,
    /// The finger is up, and the words are being made out.
    Writing,
}

struct Inner {
    now: Signal<Now>,
    since: Cell<i64>,
    microphone: RefCell<Option<Held>>,
    heard: RefCell<Arc<Mutex<Heard>>>,
    free: RefCell<Option<Arc<Free>>>,
}

#[derive(Clone)]
pub struct Talk(Rc<Inner>);

impl Talk {
    pub fn new() -> Self {
        Talk(Rc::new(Inner { now: Signal::new(Now::Resting), since: Cell::new(0), microphone: RefCell::new(None), heard: RefCell::default(), free: RefCell::default() }))
    }

    /// It listens, or writes: the text field gives way to the wave.
    pub fn busy(&self) -> bool {
        self.0.now.get() != Now::Resting
    }

    fn press(&self, sol: &Sol) {
        if self.busy() {
            return;
        }
        let audio = &sol.parts.audio;
        self.0.since.set(sol.parts.clock.uptime());
        match audio.permit() {
            Permit::Absent => return toast("This device cannot record sound."),
            Permit::Denied => return toast(Fault::NotAllowed.to_string()),
            Permit::Ask => {
                audio.ask(Box::new(|_| ()));
                return toast("Allow the microphone, then hold it again.");
            }
            Permit::Granted => {}
        }
        // It listens from the first moment, or the first word would be lost.
        let heard = Arc::new(Mutex::new(Heard::default()));
        let into = heard.clone();
        match audio.record(Box::new(move |p| lock(&into).take(&p.opus, p.level, &p.bands))) {
            Ok(going) => {
                *self.0.microphone.borrow_mut() = Some(Held::new(going));
                *self.0.heard.borrow_mut() = heard;
                self.0.now.set(Now::Listening);
            }
            Err(e) => toast(e.to_string()),
        }
    }

    /// Stops the microphone and throws away what it heard.
    pub fn stop(&self) {
        drop(self.0.microphone.borrow_mut().take());
        *self.0.free.borrow_mut() = None;
        if self.0.now.get() == Now::Listening {
            self.0.now.set(Now::Resting);
        }
    }

    /// Whether a talk without holding the microphone goes on.
    pub fn free(&self) -> bool {
        self.0.free.borrow().is_some()
    }

    /// Begins to listen without a finger on the microphone; `false` when the models for it are not there.
    pub fn begin_free(&self, sol: &Sol) -> bool {
        if self.busy() || sol.ears.stand() != Stand::Ready || sol.ears.turn_files.stand() != Stand::Ready {
            return false;
        }
        let (free, heard) = (Arc::new(Free::default()), Arc::new(Mutex::new(Heard::default())));
        let (send, packets) = std::sync::mpsc::channel();
        let (into, turn) = (heard.clone(), free.clone());
        let record = sol.parts.audio.record(Box::new(move |p| {
            let mut h = lock(&into);
            if turn.turn.load(SeqCst) == YOURS {
                h.take(&[], p.level, &p.bands);
                h.packets.clear();
                let _ = send.send(p.opus.to_vec());
            }
        }));
        match record {
            Ok(going) => *self.0.microphone.borrow_mut() = Some(Held::new(going)),
            Err(e) => {
                toast(e.to_string());
                return true;
            }
        }
        let (ears, language, wake) = (sol.ears.clone(), language::chosen(sol).map(|l| l.0), crate::ui::signal::wake());
        let worker = free.clone();
        std::thread::spawn(move || {
            if let Err(e) = worker.follow(&ears, language, packets, &wake) {
                *lock(&worker.fault) = Some(e.to_string());
            }
            worker.turn.store(OVER, SeqCst);
            wake.send(());
        });
        *self.0.heard.borrow_mut() = heard;
        *self.0.free.borrow_mut() = Some(free);
        self.0.since.set(sol.parts.clock.uptime());
        self.0.now.set(Now::Listening);
        true
    }

    /// What was said in the free talk since the last look. Asked at every drawing.
    pub fn free_words(&self) -> Option<String> {
        let free = self.0.free.borrow().clone()?;
        if free.turn.load(SeqCst) == OVER {
            if let Some(why) = lock(&free.fault).take() {
                toast(why);
            }
            self.stop();
            return None;
        }
        let words = lock(&free.words).take();
        words
    }

    /// The other side has answered: the person may speak again.
    pub fn listen_again(&self) {
        if let Some(free) = &*self.0.free.borrow() {
            if lock(&free.words).is_none() {
                let _ = free.turn.compare_exchange(THEIRS, YOURS, SeqCst, SeqCst);
            }
        }
    }

    fn release(&self, sol: &Sol, on_tap: &dyn Fn(), on_words: Rc<dyn Fn(String)>) {
        if self.0.now.get() != Now::Listening {
            return;
        }
        if self.free() {
            return self.stop();
        }
        drop(self.0.microphone.borrow_mut().take());
        let packets = std::mem::take(&mut lock(&self.0.heard.borrow()).packets);
        if sol.parts.clock.uptime() - self.0.since.get() < TAP_MS {
            self.0.now.set(Now::Resting);
            return on_tap();
        }
        if sol.ears.stand() != Stand::Ready {
            self.0.now.set(Now::Resting);
            return toast("To write what you say, download the speech model first: Settings, Voice messages as text.");
        }
        if packets.len() < LEAST_PACKETS {
            return self.0.now.set(Now::Resting);
        }
        self.0.now.set(Now::Writing);
        let (ears, language, now) = (sol.ears.clone(), language::chosen(sol).map(|l| l.0), self.0.now.clone());
        background(
            move || {
                let mut decoder = Decoder::new().ok_or(Fault::Damaged)?;
                let sound: Vec<f32> = packets.iter().flat_map(|p| decoder.unpack(p)).map(|s| f32::from(s) / 32768.0).collect();
                ears.words(&sound, language)
            },
            move |words| {
                now.set(Now::Resting);
                match words {
                    Ok(w) if w.trim().is_empty() => toast("No words were heard."),
                    Ok(w) => on_words(w.trim().to_string()),
                    Err(e) => toast(e.to_string()),
                }
            },
        );
    }

    /// The microphone. It must be drawn at the same place while it is held, with the same `key`.
    pub fn microphone(&self, sol: &Sol, enabled: bool, on_tap: impl Fn() + 'static, on_words: impl Fn(String) + 'static) -> View {
        let p = theme::now();
        let ink = if self.busy() { p.on_accent } else { p.muted };
        let mic = canvas(move |c| {
            let (x, y) = (c.width / 2.0 - 11.0, c.height / 2.0 - 11.0);
            c.translate(x, y, |c| c.scale(22.0 / 24.0, |c| c.path(icons::MIC, ink)));
        })
        .width(36.0)
        .height(HIGH)
        .alt("Hold to talk, tap for a voice message")
        .key("talk");
        if !enabled {
            return mic.disabled(true);
        }
        let (me, s) = (self.clone(), sol.clone());
        let (up, s2, words): (_, _, Rc<dyn Fn(String)>) = (self.clone(), sol.clone(), Rc::new(on_words));
        mic.on_press(move |_, _| me.press(&s)).on_release(move |_, _| up.release(&s2, &on_tap, words.clone()))
    }

    /// The orb with its box, to be drawn behind the microphone over the whole width of the box.
    /// `None` at rest.
    pub fn orb(&self, sol: &Sol) -> Option<View> {
        let mut now = self.0.now.get();
        if now == Now::Resting {
            return None;
        }
        if self.0.free.borrow().as_ref().is_some_and(|f| f.turn.load(SeqCst) != YOURS) {
            now = Now::Writing;
        }
        let gone = self.0.microphone.borrow().as_ref().is_some_and(|h| {
            h.still_shown();
            h.stopped()
        });
        if gone {
            // The page was left while the finger was down.
            self.stop();
            return None;
        }
        let p = theme::now();
        let (heard, clock, since) = (self.0.heard.borrow().clone(), sol.parts.clock.clone(), self.0.since.get());
        let (body, ink) = (p.accent, p.on_accent);
        Some(
            canvas(move |c| {
                let (level, bands) = {
                    let h = lock(&heard);
                    (h.level, h.bands)
                };
                let held = (clock.uptime() - since) as f32 / 1000.0;
                let melted = if reduced_motion() { 1.0 } else { smooth(held / MELTS_IN) };
                let time = c.time();
                let (w, h) = (c.width, c.height);
                c.path(shape(w, h, melted, if now == Now::Listening { level } else { 0.0 }, if reduced_motion() { 0.0 } else { time }).as_str(), body);
                let (from, to) = (HIGH + 14.0, w - 18.0);
                if melted < 0.6 || to <= from {
                    return;
                }
                c.opacity((melted - 0.6) / 0.4, |c| {
                    let bars = ((to - from) / 7.0) as usize;
                    for i in 0..bars {
                        let x = from + (i as f32 + 0.5) * (to - from) / bars as f32;
                        let v = match now {
                            Now::Listening => bar(&bands, i, bars),
                            // A calm wave runs along while the words are made out.
                            _ => 0.12 + 0.12 * (time * 5.0 - i as f32 * 0.45).sin().max(0.0),
                        };
                        let high = 3.0 + v * (h - 20.0);
                        c.line((x, (h - high) / 2.0), (x, (h + high) / 2.0), 3.0, ink);
                    }
                });
            })
            .height(HIGH)
            .alt(if now == Now::Listening { "Listening" } else { "Writing down what you said" }),
        )
    }
}

fn smooth(x: f32) -> f32 {
    let x = x.clamp(0.0, 1.0);
    x * x * (3.0 - 2.0 * x)
}

/// Height of a bar, 0 to 1: low tones in the middle, high ones to both sides.
fn bar(bands: &[f32; BANDS], i: usize, bars: usize) -> f32 {
    let from_middle = (2.0 * (i as f32 + 0.5) / bars as f32 - 1.0).abs() * (BANDS - 1) as f32;
    let (low, k) = (from_middle as usize, from_middle.fract());
    bands[low] * (1.0 - k) + bands[(low + 1).min(BANDS - 1)] * k
}

/// The outline of orb and box as one drop: how far a round body reaches up and down at each place
/// along the width, with a waist between the orb and the box that closes as they melt together.
fn shape(w: f32, h: f32, melted: f32, level: f32, time: f32) -> String {
    let middle = h / 2.0;
    let orb = (middle - 1.0) * (0.78 + 0.16 * melted + 0.06 * level);
    let centre = 24.0;
    // The box flows out of the orb to the right.
    let end = centre + orb + (w - centre - orb) * melted;
    let half = (middle - 4.0) * melted;
    let reach = |x: f32, top: bool| {
        let d = (x - centre) / orb;
        let round = if d.abs() < 1.0 { orb * (1.0 - d * d).sqrt() } else { 0.0 };
        let left = x - (centre + orb * 0.55);
        let right = end - x;
        let mut flat = if left > 0.0 && right > 0.0 { half } else { 0.0 };
        // Its far end is round, its near end widens softly.
        if right < half && right > 0.0 {
            flat = (half * half - (half - right).powi(2)).max(0.0).sqrt();
        }
        flat *= smooth(left / 26.0) * 0.45 + 0.55;
        // Both together, with a soft fillet where they meet.
        let k = 7.0;
        let joined = if round > 0.0 && flat > 0.0 { let m = (k - (round - flat).abs()).max(0.0) / k; round.max(flat) + m * m * k * 0.25 } else { round.max(flat) };
        let side = if top { 0.0 } else { 2.1 };
        let ripple = ((x * 0.055 - time * 5.2 + side).sin() + 0.6 * (x * 0.11 + time * 3.7 + side).sin()) * (0.5 + 3.2 * level);
        (joined + if joined > 6.0 { ripple } else { 0.0 }).clamp(0.0, middle)
    };
    let (from, steps) = (centre - orb, ((end - centre + orb) / 3.0).ceil().max(8.0) as usize);
    let x = |i: usize| from + (end - from) * i as f32 / steps as f32;
    let mut d = format!("M{:.1} {:.1}", from, middle);
    for i in 1..steps {
        d += &format!("L{:.1} {:.1}", x(i), middle - reach(x(i), true));
    }
    d += &format!("L{:.1} {:.1}", end, middle);
    for i in (1..steps).rev() {
        d += &format!("L{:.1} {:.1}", x(i), middle + reach(x(i), false));
    }
    d + "Z"
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_shape_stays_in_its_box_and_grows_to_the_right() {
        let far = |d: &str| d.split(['M', 'L', 'Z']).filter(|s| !s.is_empty()).map(|p| p.split_once(' ').unwrap()).map(|(x, y)| (x.parse::<f32>().unwrap(), y.parse::<f32>().unwrap())).fold((0.0f32, 48.0f32, 0.0f32), |a, p| (a.0.max(p.0), a.1.min(p.1), a.2.max(p.1)));
        for (level, time) in [(0.0, 0.0), (1.0, 3.3), (0.4, 100.0)] {
            let (small, whole) = (far(&shape(300.0, 48.0, 0.0, level, time)), far(&shape(300.0, 48.0, 1.0, level, time)));
            assert!(small.0 < 48.0 && (whole.0 - 300.0).abs() < 0.2, "{small:?} {whole:?}");
            assert!(small.1 >= 0.0 && whole.1 >= 0.0 && whole.2 <= 48.0);
        }
    }

    #[test]
    fn low_tones_are_in_the_middle_and_bands_fall_slowly() {
        let mut bands = [0.0; BANDS];
        bands[0] = 1.0;
        assert!(bar(&bands, 20, 41) > 0.9 && bar(&bands, 0, 41) < 0.1 && bar(&bands, 40, 41) < 0.1);
        let mut h = Heard::default();
        h.take(&[1], 1.0, &[1.0; BANDS]);
        h.take(&[2], 0.0, &[0.0; BANDS]);
        assert!((0.8..1.0).contains(&h.level) && (0.8..1.0).contains(&h.bands[3]));
        (0..MOST_PACKETS + 9).for_each(|_| h.take(&[3], 0.0, &[0.0; BANDS]));
        assert_eq!(h.packets.len(), MOST_PACKETS);
    }

    /// With the real files in `target/work/whisper` and `target/work/voice/vad`, and `speech.wav` there: a
    /// question, a pause, and a sentence. Sound that comes while the other side has its turn is not heard.
    #[test]
    #[ignore = "needs the models"]
    fn two_things_are_said_without_holding_the_microphone() {
        let work = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("target/work");
        let dir = crate::files::test_folder("free-talk");
        std::fs::create_dir_all(&dir).unwrap();
        for (from, name) in crate::ai::whisper::FILES.iter().map(|f| (work.join("whisper"), *f)).chain([(work.join("voice/vad"), vad::FILE)]) {
            std::os::unix::fs::symlink(from.join(name), dir.join(name)).unwrap();
        }
        let ears = Ears::new(dir.clone(), crate::api::fakes::parts(dir.clone()).transport);
        assert_eq!((ears.stand(), ears.turn_files.stand()), (Stand::Ready, Stand::Ready));
        let wav = std::fs::read(work.join("voice/vad/speech.wav")).unwrap();
        let at = wav.windows(4).position(|w| w == b"data").unwrap() + 8;
        let mut sound: Vec<i16> = wav[at..].chunks_exact(2).map(|b| i16::from_le_bytes([b[0], b[1]])).collect();
        sound.extend([0; 3 * 16_000]);
        let mut pack = crate::media::audio::Encoder::new().unwrap();
        let (free, (send, packets), wake) = (Arc::new(Free::default()), std::sync::mpsc::channel(), crate::ui::signal::wake());
        let (follower, listening) = (free.clone(), ears.clone());
        let worker = std::thread::spawn(move || follower.follow(&listening, Some("en"), packets, &wake).map_err(|e| e.to_string()));
        let mut said = Vec::new();
        for c in sound.chunks_exact(320) {
            // As fast as it can listen, but never while it writes.
            let _ = send.send(pack.pack(c).unwrap());
            std::thread::sleep(std::time::Duration::from_millis(8));
            while free.turn.load(SeqCst) == WRITING {
                std::thread::sleep(std::time::Duration::from_millis(5));
            }
            if let Some(w) = lock(&free.words).take() {
                said.push(w);
                free.turn.store(YOURS, SeqCst);
            }
        }
        drop(send);
        worker.join().unwrap().unwrap();
        println!("{said:?}");
        assert_eq!(said.len(), 2);
        assert!(said[0].to_lowercase().contains("how are you") && said[1].to_lowercase().contains("mango"), "{said:?}");
        let _ = std::fs::remove_dir_all(dir);
    }
}
