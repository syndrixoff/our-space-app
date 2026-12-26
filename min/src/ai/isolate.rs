//! Keeps the voice in a recording and takes the noise out, with Inworld's Voice Isolator v1.5 on this device.
//!
//! `tools/voice/export_isolator.py` writes the model. Its file holds the steps between the recurrences of the
//! network; the recurrences are here, and so is the order in which small parts go through: a few workers with
//! one thread each are more than twice as fast as many threads on one large multiplication.

use std::f32::consts::TAU;
use std::path::Path;
use std::sync::{Arc, Mutex};

use rten::{Model, ModelOptions, NodeId, RunOptions, ThreadPool, Value, ValueOrView};
use rten_tensor::prelude::*;
use rten_tensor::{NdTensor, NdTensorView, Tensor};

pub type Fault = Box<dyn std::error::Error + Send + Sync>;

/// Says whether to go on. Asked every few frames, from several threads.
pub type Going<'a> = &'a (dyn Fn() -> bool + Sync);

/// The file it needs, by the name it is kept under.
pub const FILE: &str = "isolator.onnx";

/// Samples a second the network works with.
const RATE: usize = 48_000;
const FFT: usize = 2048;
const HOP: usize = 480;
const BINS: usize = FFT / 2 + 1;
const BANDS: usize = 46;
/// So many of them lie below 8 kHz, and end at this bin. Sound with 16000 samples a second has nothing above.
const LOW: usize = 32;
const LOW_BINS: usize = 341;
/// Numbers for each band and frame.
const WIDE: usize = 512;
/// Channels of a recurrence, and what each remembers.
const LONG: usize = 1024;
const KEPT: usize = 16;
/// It looks at 8 seconds at a time, and two such windows share 2.
const WINDOW: usize = 8 * RATE;
const SHARED: usize = 2 * RATE;
/// The last window of a long sound has at least this much to go by.
const LEAST: usize = 4 * RATE;
/// Frames that go through together where every frame is on its own.
const FRAMES: usize = 4;
/// Tokens that go through one multiplication together: what fits the cache.
const TOKENS: usize = 128;

/// Whose voice stays.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Keep {
    /// The one in front. In a test with two voices at once neither was taken out, so do not promise that.
    Speaker,
    Everyone,
}

pub struct Isolator {
    model: Model,
    layers: Vec<Layer>,
    who: NodeId,
    turn: [NodeId; 2],
    enter: [NodeId; 2],
    leave: [NodeId; 3],
    workers: Vec<Arc<ThreadPool>>,
    fourier: Fourier,
}

/// One pass over the tokens, along time or across the bands.
struct Layer {
    kind: Kind,
    mid: NodeId,
    out: NodeId,
}

enum Kind {
    /// Tokens in; q, k and v out; these in again, for a few of the tokens; what these hear. Along time each
    /// also needs its own v.
    Attention { into: NodeId, made: [NodeId; 3], back: [NodeId; 3], own: Option<NodeId>, heard: NodeId },
    /// Forwards and backwards, and where the two come together.
    Mamba(Vec<Side>, NodeId),
}

struct Side {
    into: NodeId,
    wide: NodeId,
    u: NodeId,
    delta: [NodeId; 2],
    y: NodeId,
    out: NodeId,
    own: Own,
}

/// Numbers of a recurrence that Rust needs itself.
struct Own {
    /// For each of the 16 memories one number a channel.
    a: Vec<f32>,
    /// The convolution over the last four steps, the oldest first.
    kernel: [Vec<f32>; 4],
    bias: Vec<f32>,
    past: Vec<f32>,
}

impl Own {
    fn read(own: &[f32]) -> Option<Own> {
        (own.len() == (KEPT + 6) * LONG).then_some(())?;
        let (a, rest) = own.split_at(KEPT * LONG);
        let mut rows = rest.chunks_exact(LONG).map(<[f32]>::to_vec);
        Some(Own {
            a: a.to_vec(),
            kernel: [rows.next()?, rows.next()?, rows.next()?, rows.next()?],
            bias: rows.next()?,
            past: rows.next()?,
        })
    }
}

impl Isolator {
    pub fn open(folder: &Path) -> Result<Self, Fault> {
        let cores = std::thread::available_parallelism().map_or(2, |n| n.get());
        Self::with_workers(folder, (cores / 2).clamp(1, 4))
    }

    /// `workers`: how many threads it may use.
    pub fn with_workers(folder: &Path, workers: usize) -> Result<Self, Fault> {
        let model = ModelOptions::with_all_ops().prepack_weights(true).load_file(folder.join(FILE))?;
        let id = |name: String| model.node_id(&name);
        let mut layers = Vec::new();
        for i in 0..7 {
            for part in ["t", "f"] {
                let at = |what: &str| id(format!("b{i}.{part}.{what}"));
                let kind = if i % 2 == 0 {
                    let own = if part == "t" { Some(at("some_v")?) } else { None };
                    Kind::Attention { into: at("in")?, made: [at("q")?, at("k")?, at("v")?], back: [at("some_q")?, at("all_k")?, at("all_v")?], own, heard: at("heard")? }
                } else {
                    let side = |side: &str| -> Result<Side, Fault> {
                        let at = |what: &str| at(&format!("{side}.{what}"));
                        let own: NdTensor<f32, 2> = model.run(Vec::new(), &[at("own")?], None)?.remove(0).try_into()?;
                        let own = Own::read(&own.to_vec()).ok_or("not the file for this network")?;
                        Ok(Side { into: at("in")?, wide: at("wide")?, u: at("u")?, delta: [at("delta")?, at("bc")?], y: at("y")?, out: at("out")?, own })
                    };
                    Kind::Mamba(vec![side("f")?, side("b")?], at("both")?)
                };
                layers.push(Layer { kind, mid: at("mid")?, out: at("out")? });
            }
        }
        let id = |name: &str| model.node_id(name);
        Ok(Isolator {
            who: id("who")?,
            turn: [id("cos")?, id("sin")?],
            enter: [id("enc.spec")?, id("enc.out")?],
            leave: [id("dec.in")?, id("dec.spec")?, id("dec.out")?],
            workers: (0..workers.max(1)).map(|_| Arc::new(ThreadPool::with_num_threads(1))).collect(),
            fourier: Fourier::new(),
            layers,
            model,
        })
    }

    /// The voice in `sound`: one channel at `rate`, 16000 or 48000 samples a second. As long as before and at
    /// the same rate. Slow: not on the window's thread.
    pub fn clean(&self, sound: &[f32], rate: usize, keep: Keep, going: Going) -> Result<Vec<f32>, Fault> {
        match rate {
            RATE => self.whole(sound, keep, BANDS, going),
            16_000 => {
                let up = three_times(sound);
                let mut out = a_third(&self.whole(&up, keep, LOW, going)?);
                out.truncate(sound.len());
                Ok(out)
            }
            _ => Err("sound must have 16000 or 48000 samples a second".into()),
        }
    }

    fn whole(&self, sound: &[f32], keep: Keep, bands: usize, going: Going) -> Result<Vec<f32>, Fault> {
        if sound.iter().all(|s| *s == 0.0) {
            return Ok(sound.to_vec());
        }
        if sound.len() <= WINDOW {
            return self.window(sound, keep, bands, going);
        }
        let mut out = vec![0.0f32; sound.len()];
        let (mut start, mut done) = (0, 0);
        while done < sound.len() {
            let end = (start + WINDOW).min(sound.len());
            start = start.min(end - LEAST);
            let new = self.window(&sound[start..end], keep, bands, going)?;
            // From the old window over to the new one, in the last part that both have.
            let from = done.max(SHARED) - SHARED;
            for at in from.max(start)..end {
                let part = if at < done { (at - from) as f32 / (SHARED - 1) as f32 } else { 1.0 };
                out[at] = out[at] * (1.0 - part) + new[at - start] * part;
            }
            done = end;
            start = end.max(SHARED) - SHARED;
        }
        Ok(out)
    }

    /// At most 8 seconds. `bands` is all of them, or [`LOW`]: then what lies above comes out silent.
    fn window(&self, sound: &[f32], keep: Keep, bands: usize, going: Going) -> Result<Vec<f32>, Fault> {
        let frames = sound.len() / HOP + 1;
        let mut picture = self.fourier.picture(sound, frames);
        let who = NdTensor::from_data([1], vec![(keep == Keep::Everyone) as i32]);
        // [frames, bands, WIDE]
        let mut tokens = vec![0.0f32; frames * bands * WIDE];
        self.share(going, tokens.chunks_mut(FRAMES * bands * WIDE).zip(picture.chunks(FRAMES * BINS * 2)), |pool, (out, spec)| {
            let spec = NdTensorView::from_data([spec.len() / BINS / 2, BINS, 2], spec);
            let made = self.run(pool, vec![(self.enter[0], spec.into()), (self.who, who.view().into())], &[self.enter[1]])?;
            let made = one(made)?;
            for (to, from) in out.chunks_mut(bands * WIDE).zip(made.chunks(BANDS * WIDE)) {
                to.copy_from_slice(&from[..bands * WIDE]);
            }
            Ok(())
        })?;
        let angle = |f: fn(f64) -> f64| NdTensor::from_fn([frames, 32], |[t, i]| f(t as f64 * 10000f64.powf(-(i as f64) / 32.0)) as f32);
        let turn = [angle(f64::cos), angle(f64::sin)];
        let mut other = vec![0.0f32; tokens.len()];
        for pair in self.layers.chunks(2) {
            swap(&tokens, &mut other, bands);
            self.share(going, other.chunks_mut(frames * WIDE), |pool, x| self.layer(&pair[0], pool, x, frames, &turn))?;
            swap(&other, &mut tokens, frames);
            self.share(going, tokens.chunks_mut(FRAMES * bands * WIDE), |pool, x| self.layer(&pair[1], pool, x, bands, &turn))?;
        }
        drop(other);
        self.share(going, picture.chunks_mut(FRAMES * BINS * 2).zip(tokens.chunks(FRAMES * bands * WIDE)), |pool, (spec, tokens)| {
            let n = spec.len() / BINS / 2;
            let mut all = vec![0.0f32; n * BANDS * WIDE];
            for (to, from) in all.chunks_mut(BANDS * WIDE).zip(tokens.chunks(bands * WIDE)) {
                to[..bands * WIDE].copy_from_slice(from);
            }
            let all = NdTensor::from_data([n, BANDS, WIDE], all);
            let made = {
                let spec = NdTensorView::from_data([n, BINS, 2], &*spec);
                self.run(pool, vec![(self.leave[0], all.view().into()), (self.leave[1], spec.into())], &[self.leave[2]])?
            };
            spec.copy_from_slice(&one(made)?);
            if bands == LOW {
                spec.chunks_mut(BINS * 2).for_each(|frame| frame[LOW_BINS * 2..].fill(0.0));
            }
            Ok(())
        })?;
        Ok(self.fourier.sound(&picture, sound.len()))
    }

    /// Rows of `x`, each `long` tokens, through one layer.
    fn layer(&self, layer: &Layer, pool: &Arc<ThreadPool>, x: &mut [f32], long: usize, turn: &[NdTensor<f32, 2>; 2]) -> Result<(), Fault> {
        match &layer.kind {
            Kind::Attention { into, made, back, own, heard } => {
                let count = x.len() / long / WIDE;
                let [q, k, v] = {
                    let mut inputs: Vec<(NodeId, ValueOrView)> = vec![(*into, NdTensorView::from_data([count, long, WIDE], &*x).into())];
                    if own.is_some() {
                        inputs.extend(self.turn.iter().zip(turn).map(|(id, t)| (*id, t.view().into())));
                    }
                    let mut made = self.run(pool, inputs, made)?.into_iter();
                    let mut next = || -> Result<NdTensor<f32, 4>, Fault> { Ok(made.next().ok_or("no answer")?.try_into()?) };
                    [next()?, next()?, next()?]
                };
                // A long row goes in parts; short rows go together.
                let some = if count == 1 { TOKENS } else { long };
                for from in (0..long).step_by(some) {
                    let to = (from + some).min(long);
                    let mut inputs: Vec<(NodeId, ValueOrView)> = vec![(back[0], q.slice((.., .., from..to)).into()), (back[1], k.view().into()), (back[2], v.view().into())];
                    if let Some(own) = own {
                        inputs.push((*own, v.slice((.., .., from..to)).into()));
                    }
                    let more = one(self.run(pool, inputs, &[*heard])?)?;
                    x[from * WIDE..].iter_mut().zip(more).for_each(|(x, more)| *x += more);
                }
                for part in x.chunks_mut(TOKENS * WIDE) {
                    let made = one(self.run(pool, vec![(layer.mid, rows(part, WIDE).into())], &[layer.out])?)?;
                    part.copy_from_slice(&made);
                }
            }
            Kind::Mamba(sides, both) => {
                let mut two = vec![0.0f32; 2 * x.len()];
                for (backwards, side) in sides.iter().enumerate() {
                    self.recur(side, pool, x, &mut two, long, backwards)?;
                }
                for (part, two) in x.chunks_mut(TOKENS * WIDE).zip(two.chunks(TOKENS * 2 * WIDE)) {
                    let made = one(self.run(pool, vec![(layer.mid, rows(part, WIDE).into()), (*both, rows(two, 2 * WIDE).into())], &[layer.out])?)?;
                    part.copy_from_slice(&made);
                }
            }
        }
        Ok(())
    }

    /// One direction of Mamba. What it says goes to the first or the second half of each token of `two`.
    fn recur(&self, side: &Side, pool: &Arc<ThreadPool>, x: &[f32], two: &mut [f32], long: usize, backwards: usize) -> Result<(), Fault> {
        let count = x.len() / WIDE;
        let mut state = State::new();
        let mut parts: Vec<usize> = (0..count).step_by(TOKENS).collect();
        if backwards == 1 {
            parts.reverse();
        }
        for from in parts {
            let n = TOKENS.min(count - from);
            // In the order of the walk, and whether a row begins there.
            let mut walk: Vec<(usize, bool)> = (0..n).map(|i| (i, (from + i) % long == if backwards == 1 { long - 1 } else { 0 })).collect();
            if backwards == 1 {
                walk.reverse();
            }
            let x = &x[from * WIDE..][..n * WIDE];
            let mut wide = one(self.run(pool, vec![(side.into, rows(x, WIDE).into())], &[side.wide])?)?;
            let mut u = vec![0.0f32; n * LONG];
            state.blend(&side.own, &mut wide, &mut u, &walk);
            let mut made = self.run(pool, vec![(side.u, rows(&u, LONG).into())], &side.delta)?;
            let (bc, delta) = (one(made.split_off(1))?, one(made)?);
            state.remember(&side.own, &wide, &mut u, &delta, &bc, &walk);
            let said = one(self.run(pool, vec![(side.y, rows(&u, LONG).into())], &[side.out])?)?;
            for ((two, said), x) in two[from * 2 * WIDE..].chunks_mut(2 * WIDE).zip(said.chunks(WIDE)).zip(x.chunks(WIDE)) {
                for ((to, said), x) in two[backwards * WIDE..][..WIDE].iter_mut().zip(said).zip(x) {
                    *to = said + x;
                }
            }
        }
        Ok(())
    }

    fn run(&self, pool: &Arc<ThreadPool>, inputs: Vec<(NodeId, ValueOrView)>, outputs: &[NodeId]) -> Result<Vec<Value>, Fault> {
        Ok(self.model.run(inputs, outputs, Some(RunOptions::default().with_thread_pool(Some(pool.clone()))))?)
    }

    /// Gives the parts of a job to the workers, one after the other.
    fn share<P: Send>(&self, going: Going, parts: impl Iterator<Item = P> + Send, work: impl Fn(&Arc<ThreadPool>, P) -> Result<(), Fault> + Sync) -> Result<(), Fault> {
        let parts = Mutex::new(parts);
        let next = || parts.lock().unwrap_or_else(|p| p.into_inner()).next();
        std::thread::scope(|s| {
            let all: Vec<_> = self.workers.iter().map(|pool| s.spawn(|| std::iter::from_fn(next).try_for_each(|p| if going() { work(pool, p) } else { Err("Stopped.".into()) }))).collect();
            all.into_iter().try_for_each(|w| w.join().unwrap_or_else(|_| Err("a worker broke off".into())))
        })
    }
}

fn one(mut made: Vec<Value>) -> Result<Vec<f32>, Fault> {
    let made: Tensor<f32> = made.pop().ok_or("no answer")?.try_into()?;
    Ok(made.into_data())
}

fn rows(x: &[f32], wide: usize) -> NdTensorView<'_, f32, 2> {
    NdTensorView::from_data([x.len() / wide, wide], x)
}

/// Rows of `row` tokens become columns.
fn swap(from: &[f32], to: &mut [f32], row: usize) {
    let rows = from.len() / row / WIDE;
    for (r, line) in from.chunks(row * WIDE).enumerate() {
        for (c, token) in line.chunks(WIDE).enumerate() {
            to[(c * rows + r) * WIDE..][..WIDE].copy_from_slice(token);
        }
    }
}

/// Channels that go through a recurrence together.
const SOME: usize = 64;

/// What a direction of Mamba keeps from step to step.
struct State {
    /// Laid out like `Own::a`.
    memory: Vec<f32>,
    /// The three steps before, the oldest first.
    before: [Vec<f32>; 3],
}

impl State {
    fn new() -> Self {
        State { memory: vec![0.0; KEPT * LONG], before: std::array::from_fn(|_| vec![0.0; LONG]) }
    }

    /// Each token of `wide` is two halves. The first goes through the convolution into `u`; the second stays, as the gate.
    fn blend(&mut self, own: &Own, wide: &mut [f32], u: &mut [f32], walk: &[(usize, bool)]) {
        #[cfg(target_arch = "x86_64")]
        if wide::there() {
            // Safety: the processor has what it needs.
            return unsafe { wide::blend(self, own, wide, u, walk) };
        }
        self.blend_with(own, wide, u, walk, FUSED)
    }

    #[inline(always)]
    fn blend_with(&mut self, own: &Own, wide: &mut [f32], u: &mut [f32], walk: &[(usize, bool)], fused: bool) {
        for &(at, first) in walk {
            if first {
                self.before.iter_mut().for_each(|b| b.fill(0.0));
            }
            let (x, gate) = wide[at * 2 * LONG..][..2 * LONG].split_at_mut(LONG);
            let u = &mut u[at * LONG..][..LONG];
            let [k0, k1, k2, k3] = own.kernel.each_ref().map(|k| &k[..LONG]);
            let [b0, b1, b2] = self.before.each_ref().map(|b| &b[..LONG]);
            let bias = &own.bias[..LONG];
            for i in 0..LONG {
                u[i] = silu(k0[i] * b0[i] + k1[i] * b1[i] + k2[i] * b2[i] + k3[i] * x[i] + bias[i], fused);
            }
            for g in gate {
                *g = silu(*g, fused);
            }
            self.before.rotate_left(1);
            self.before[2].copy_from_slice(x);
        }
    }

    /// `h = exp(delta a) h + delta u b` and `y = h . c` for each channel; `u` becomes (y + past u) gate.
    fn remember(&mut self, own: &Own, wide: &[f32], u: &mut [f32], delta: &[f32], bc: &[f32], walk: &[(usize, bool)]) {
        #[cfg(target_arch = "x86_64")]
        if wide::there() {
            // Safety: the processor has what it needs.
            return unsafe { wide::remember(self, own, wide, u, delta, bc, walk) };
        }
        self.remember_with(own, wide, u, delta, bc, walk, FUSED)
    }

    #[inline(always)]
    #[allow(clippy::too_many_arguments)]
    fn remember_with(&mut self, own: &Own, wide: &[f32], u: &mut [f32], delta: &[f32], bc: &[f32], walk: &[(usize, bool)], fused: bool) {
        for &(at, first) in walk {
            if first {
                self.memory.fill(0.0);
            }
            let (b, c) = bc[at * 2 * KEPT..][..2 * KEPT].split_at(KEPT);
            let gate = &wide[(at * 2 + 1) * LONG..][..LONG];
            let (u, delta) = (&mut u[at * LONG..][..LONG], &delta[at * LONG..][..LONG]);
            // A few channels at a time, so that all their memories stay in the nearest cache.
            for from in (0..LONG).step_by(SOME) {
                let (Some(d), Some(u)) = (delta[from..].first_chunk::<SOME>(), u[from..].first_chunk_mut::<SOME>()) else { return };
                let new: [f32; SOME] = std::array::from_fn(|i| d[i] * u[i]);
                let mut y: [f32; SOME] = std::array::from_fn(|i| own.past[from + i] * u[i]);
                for k in 0..KEPT {
                    let start = k * LONG + from;
                    let (Some(a), Some(h)) = (own.a[start..].first_chunk::<SOME>(), self.memory[start..].first_chunk_mut::<SOME>()) else { return };
                    let (b, c) = (b[k], c[k]);
                    for i in 0..SOME {
                        h[i] = add(power(d[i] * a[i], fused), h[i], new[i] * b, fused);
                        y[i] = add(h[i], c, y[i], fused);
                    }
                }
                for i in 0..SOME {
                    u[i] = y[i] * gate[from + i];
                }
            }
        }
    }
}

/// The two loops with the widest instructions of this processor. Each must be compiled for them as a whole,
/// or a b + c becomes a call into a library.
#[cfg(target_arch = "x86_64")]
mod wide {
    use super::{Own, State};

    pub fn there() -> bool {
        std::arch::is_x86_feature_detected!("avx2") && std::arch::is_x86_feature_detected!("fma")
    }
    #[target_feature(enable = "avx2,fma")]
    pub fn blend(state: &mut State, own: &Own, wide: &mut [f32], u: &mut [f32], walk: &[(usize, bool)]) {
        state.blend_with(own, wide, u, walk, true)
    }
    #[target_feature(enable = "avx2,fma")]
    pub fn remember(state: &mut State, own: &Own, wide: &[f32], u: &mut [f32], delta: &[f32], bc: &[f32], walk: &[(usize, bool)]) {
        state.remember_with(own, wide, u, delta, bc, walk, true)
    }
}

const FUSED: bool = cfg!(target_arch = "aarch64");

/// a b + c
#[inline(always)]
fn add(a: f32, b: f32, c: f32, fused: bool) -> f32 {
    if fused { a.mul_add(b, c) } else { a * b + c }
}

#[inline(always)]
fn silu(x: f32, fused: bool) -> f32 {
    x / (1.0 + power(-x, fused))
}

/// e to the power of `x`.
#[inline(always)]
fn power(x: f32, fused: bool) -> f32 {
    let x = if x > -87.0 { x } else { -87.0 };
    let x = if x < 87.0 { x } else { 87.0 };
    // Adding this leaves the nearest whole number in the lowest bits.
    const ROUND: f32 = 12_582_912.0;
    let turns = add(x, std::f32::consts::LOG2_E, ROUND, fused);
    let whole = turns - ROUND;
    let r = add(whole, -1.428_606_8e-6, add(whole, -0.693_145_75, x, fused), fused);
    let mut p = 1.0 / 120.0;
    for c in [1.0 / 24.0, 1.0 / 6.0, 0.5, 1.0, 1.0] {
        p = add(p, r, c, fused);
    }
    p * f32::from_bits(turns.to_bits().wrapping_add(127) << 23)
}

/// Sound to its spectrum every 10 ms and back.
struct Fourier {
    window: Vec<f32>,
    turn: Vec<(f32, f32)>,
}

impl Fourier {
    fn new() -> Self {
        let angle = |i: usize| std::f64::consts::TAU * i as f64 / FFT as f64;
        Fourier {
            window: (0..FFT).map(|i| (0.5 - 0.5 * angle(i).cos()) as f32).collect(),
            turn: (0..FFT / 2).map(|i| (angle(i).cos() as f32, -angle(i).sin() as f32)).collect(),
        }
    }

    /// [frames, BINS, 2]. Beyond its ends the sound is mirrored, or silent if it is too short for that.
    fn picture(&self, sound: &[f32], frames: usize) -> Vec<f32> {
        let half = (FFT / 2) as isize;
        let (n, mirrored) = (sound.len() as isize, sound.len() > FFT / 2);
        let at = |i: isize| match i {
            i if (0..n).contains(&i) => sound[i as usize],
            i if !mirrored => { let _ = i; 0.0 }
            i if i < 0 => sound[-i as usize],
            i => sound[(2 * (n - 1) - i) as usize],
        };
        let mut out = vec![0.0f32; frames * BINS * 2];
        let mut x = vec![(0.0f32, 0.0f32); FFT];
        for (pair, out) in out.chunks_mut(2 * BINS * 2).enumerate() {
            // Two frames at once: one as the real part, one as the imaginary part.
            let from = (pair * 2 * HOP) as isize - half;
            let two = out.len() > BINS * 2;
            for (i, x) in x.iter_mut().enumerate() {
                let second = if two { at(from + (HOP + i) as isize) } else { 0.0 };
                *x = (at(from + i as isize) * self.window[i], second * self.window[i]);
            }
            self.transform(&mut x);
            let (a, b) = out.split_at_mut(BINS * 2);
            for k in 0..BINS {
                let (p, q) = (x[k], x[(FFT - k) % FFT]);
                (a[2 * k], a[2 * k + 1]) = ((p.0 + q.0) / 2.0, (p.1 - q.1) / 2.0);
                if two {
                    (b[2 * k], b[2 * k + 1]) = ((p.1 + q.1) / 2.0, (q.0 - p.0) / 2.0);
                }
            }
        }
        out
    }

    fn sound(&self, picture: &[f32], length: usize) -> Vec<f32> {
        let frames = picture.len() / BINS / 2;
        let mut out = vec![0.0f32; FFT + HOP * frames + length];
        let mut weight = out.clone();
        let mut x = vec![(0.0f32, 0.0f32); FFT];
        for (pair, two) in picture.chunks(2 * BINS * 2).enumerate() {
            let (a, b) = two.split_at(BINS * 2);
            let bin = |s: &[f32], k: usize| {
                let (m, sign) = if k < BINS { (k, 1.0) } else { (FFT - k, -1.0) };
                // The lowest and the highest have no imaginary part in real sound.
                let im = if m == 0 || m == BINS - 1 { 0.0 } else { sign };
                s.get(2 * m..2 * m + 2).map_or((0.0, 0.0), |v| (v[0], v[1] * im))
            };
            for (k, x) in x.iter_mut().enumerate() {
                let (p, q) = (bin(a, k), bin(b, k));
                // a + i b, and turned round for the way back.
                *x = (p.0 - q.1, -(p.1 + q.0));
            }
            self.transform(&mut x);
            for (i, (v, w)) in x.iter().zip(&self.window).enumerate() {
                let at = pair * 2 * HOP + i;
                out[at] += v.0 / FFT as f32 * w;
                weight[at] += w * w;
                if !b.is_empty() {
                    out[at + HOP] -= v.1 / FFT as f32 * w;
                    weight[at + HOP] += w * w;
                }
            }
        }
        out[FFT / 2..][..length].iter().zip(&weight[FFT / 2..]).map(|(v, w)| v / w.max(1e-11)).collect()
    }

    /// The Fourier transform in place, by halves.
    fn transform(&self, x: &mut [(f32, f32)]) {
        let bits = FFT.trailing_zeros();
        for i in 0..FFT {
            let j = i.reverse_bits() >> (usize::BITS - bits);
            if i < j {
                x.swap(i, j);
            }
        }
        let mut half = 1;
        while half < FFT {
            for part in x.chunks_mut(2 * half) {
                let (low, high) = part.split_at_mut(half);
                for (i, (p, q)) in low.iter_mut().zip(high).enumerate() {
                    let (c, s) = self.turn[i * (FFT / 2 / half)];
                    let t = (q.0 * c - q.1 * s, q.0 * s + q.1 * c);
                    (*p, *q) = ((p.0 + t.0, p.1 + t.1), (p.0 - t.0, p.1 - t.1));
                }
            }
            half *= 2;
        }
    }
}

/// Zero crossings to each side in the filter between 16 and 48 kHz.
const REACH: usize = 32;

/// A low pass just under 8 kHz at 48 kHz, for each distance in samples.
fn filter() -> Vec<f32> {
    let size = (3 * REACH) as f32;
    let raw = |i: usize| {
        let t = i as f32;
        let edge = 0.965 / 3.0;
        let wave = if i == 0 { edge } else { (std::f32::consts::PI * t * edge).sin() / (std::f32::consts::PI * t) };
        wave * (0.42 + 0.5 * (TAU * t / 2.0 / size).cos() + 0.08 * (TAU * t / size).cos())
    };
    (0..3 * REACH).map(raw).collect()
}

fn three_times(sound: &[f32]) -> Vec<f32> {
    let f = filter();
    let reach = REACH as isize;
    (0..sound.len() as isize * 3)
        .map(|i| {
            let near = i / 3;
            let part = |j: isize| Some(sound.get(usize::try_from(j).ok()?)? * f.get((i - 3 * j).unsigned_abs())?);
            (near - reach..=near + reach).filter_map(part).sum::<f32>() * 3.0
        })
        .collect()
}

fn a_third(sound: &[f32]) -> Vec<f32> {
    let f = filter();
    let reach = f.len() as isize;
    (0..sound.len() as isize / 3)
        .map(|i| (1 - reach..reach).filter_map(|j| Some(sound.get(usize::try_from(3 * i + j).ok()?)? * f[j.unsigned_abs()])).sum())
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tones(rate: f32, n: usize) -> Vec<f32> {
        (0..n).map(|i| [220.0, 1250.0, 5100.0].iter().map(|f| (TAU * f * i as f32 / rate).sin() * 0.2).sum()).collect()
    }
    fn decibels(want: &[f32], got: &[f32]) -> f32 {
        let gap: f32 = want.iter().zip(got).map(|(a, b)| (a - b) * (a - b)).sum();
        10.0 * (want.iter().map(|a| a * a).sum::<f32>() / gap.max(1e-20)).log10()
    }

    #[test]
    fn the_spectrum_goes_back_to_the_sound() {
        let f = Fourier::new();
        for n in [1, 479, 480, 1024, 1025, 5000, 48_000] {
            let sound = tones(48_000.0, n);
            let frames = n / HOP + 1;
            let picture = f.picture(&sound, frames);
            assert_eq!(picture.len(), frames * BINS * 2);
            let back = f.sound(&picture, n);
            assert_eq!(back.len(), n);
            assert!(n == 1 || decibels(&sound, &back) > 90.0, "{n}: {}", decibels(&sound, &back));
        }
    }

    #[test]
    fn the_spectrum_is_the_spectrum() {
        let sound = tones(48_000.0, 6000);
        let f = Fourier::new();
        let picture = f.picture(&sound, 13);
        for (frame, bin) in [(4, 9), (5, 53), (7, 218)] {
            let (mut re, mut im) = (0.0f64, 0.0f64);
            for i in 0..FFT {
                let v = (sound[frame * HOP - FFT / 2 + i] * f.window[i]) as f64;
                let (s, c) = (std::f64::consts::TAU * (i * bin % FFT) as f64 / FFT as f64).sin_cos();
                (re, im) = (re + v * c, im - v * s);
            }
            let got = &picture[(frame * BINS + bin) * 2..][..2];
            assert!((got[0] as f64 - re).abs() < 1e-3 && (got[1] as f64 - im).abs() < 1e-3, "{got:?} {re} {im}");
        }
    }

    #[test]
    fn three_times_and_a_third_leave_speech_as_it_was() {
        let sound = tones(16_000.0, 16_000);
        let up = three_times(&sound);
        assert_eq!(up.len(), 48_000);
        assert!(decibels(&tones(48_000.0, 48_000)[600..47_400], &up[600..47_400]) > 60.0);
        let back = a_third(&up);
        assert!(decibels(&sound[200..15_800], &back[200..15_800]) > 60.0);
    }

    #[test]
    fn a_recurrence_goes_on_over_the_parts() {
        let long = 5;
        let wave = |n: usize, by: f32| (0..n).map(|i| (i as f32 * by).sin()).collect::<Vec<_>>();
        let own = Own::read(&wave(22 * LONG, 0.77).iter().enumerate().map(|(i, v)| if i < 16 * LONG { -v.abs() * 9.0 } else { *v }).collect::<Vec<_>>()).unwrap();
        let (wide, bc) = (wave(2 * long * 2 * LONG, 0.37), wave(2 * long * 2 * KEPT, 0.71));
        let delta: Vec<f32> = wave(2 * long * LONG, 0.13).iter().map(|v| v * v * 0.2).collect();
        // Two rows of five, in parts of seven and three.
        let (mut state, mut out) = (State::new(), Vec::new());
        for part in [0..7, 7..10] {
            let (n, from) = (part.len(), part.start);
            let mut wide = wide[from * 2 * LONG..part.end * 2 * LONG].to_vec();
            let mut u = vec![0.0; n * LONG];
            let walk: Vec<_> = (0..n).map(|i| (i, (from + i) % long == 0)).collect();
            state.blend(&own, &mut wide, &mut u, &walk);
            state.remember(&own, &wide, &mut u, &delta[from * LONG..], &bc[from * 2 * KEPT..], &walk);
            out.extend(u);
        }
        let silu = |x: f64| x / (1.0 + (-x).exp());
        for (row, channel) in [(0, 0), (1, 700)] {
            let mut h = [0.0f64; KEPT];
            for step in 0..long {
                let at = row * long + step;
                let x = |back: usize| if back > step { 0.0 } else { wide[(at - back) * 2 * LONG + channel] as f64 };
                let u = silu((0..4).map(|k| own.kernel[k][channel] as f64 * x(3 - k)).sum::<f64>() + own.bias[channel] as f64);
                let d = delta[at * LONG + channel] as f64;
                let mut y = own.past[channel] as f64 * u;
                for (i, h) in h.iter_mut().enumerate() {
                    *h = (d * own.a[i * LONG + channel] as f64).exp() * *h + d * u * bc[at * 32 + i] as f64;
                    y += *h * bc[at * 32 + 16 + i] as f64;
                }
                let want = y * silu(wide[(at * 2 + 1) * LONG + channel] as f64);
                assert!((out[at * LONG + channel] as f64 - want).abs() < 1e-5, "{} {want}", out[at * LONG + channel]);
            }
        }
        for x in [0.0f32, -0.001, -0.5, -3.0, -20.0, -86.0, 0.7, 12.0, 80.0] {
            assert!((power(x, false) / x.exp() - 1.0).abs() < 1e-5, "{x}");
        }
        assert!(power(-1e9, false) < 1e-37);
    }

    /// Against what the original gives with full numbers. `ISOLATOR` is the folder with the model and, as f32 in
    /// little endian, `noisy.f32` and `clean.f32` at 48 kHz, `noisy16.f32` and `clean16.f32` at 16 kHz.
    #[test]
    #[ignore = "needs the model"]
    fn like_the_original() {
        let folder = std::path::PathBuf::from(std::env::var("ISOLATOR").unwrap());
        let read = |name: &str| -> Vec<f32> { std::fs::read(folder.join(name)).unwrap().as_chunks::<4>().0.iter().map(|b| f32::from_le_bytes(*b)).collect() };
        let isolator = Isolator::open(&folder).unwrap();
        for (rate, noisy, want) in [(48_000, "noisy.f32", "clean.f32"), (16_000, "noisy16.f32", "clean16.f32")] {
            let (noisy, want) = (read(noisy), read(want));
            let got = isolator.clean(&noisy, rate, Keep::Speaker, &|| true).unwrap();
            assert_eq!(got.len(), noisy.len());
            println!("{rate}: {} dB", decibels(&want, &got));
            assert!(decibels(&want, &got) > 25.0, "{} dB", decibels(&want, &got));
            assert!(decibels(&want, &noisy) < 15.0, "nothing was taken out");
        }
        assert!(isolator.clean(&read("noisy16.f32"), 16_000, Keep::Speaker, &|| false).is_err());
        let noise = tones(16_000.0, 3000);
        for n in [0, 1, 159, 160, 500, 3000] {
            let got = isolator.clean(&noise[..n], 16_000, Keep::Everyone, &|| true).unwrap();
            assert!(got.len() == n && got.iter().all(|v| v.is_finite()), "{n}");
        }
        assert_eq!(isolator.clean(&[0.0; 700], 16_000, Keep::Speaker, &|| true).unwrap(), [0.0; 700]);
        assert!(isolator.clean(&noise, 44_100, Keep::Speaker, &|| true).is_err());
    }
}
