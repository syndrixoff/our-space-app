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
use rten_tensor::{NdTensor, NdTensorView};

pub type Fault = Box<dyn std::error::Error + Send + Sync>;

/// The file it needs, by the name it is kept under.
pub const FILE: &str = "isolator.onnx";

/// Samples a second the network works with.
const RATE: usize = 48_000;
const FFT: usize = 2048;
const HOP: usize = 480;
const BINS: usize = FFT / 2 + 1;
const BANDS: usize = 46;
/// Numbers for each band and frame.
const WIDE: usize = 512;
/// Channels of a recurrence, and what each remembers.
const LONG: usize = 1024;
const KEPT: usize = 16;
/// It looks at 8 seconds at a time, and two such windows share 2.
const WINDOW: usize = 8 * RATE;
const SHARED: usize = 2 * RATE;
/// Frames that go through together where every frame is on its own.
const FRAMES: usize = 4;

/// Whose voice stays.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Keep {
    /// The one that speaks loudest.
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
    across: bool,
    input: NodeId,
    output: NodeId,
    /// The recurrences forwards and backwards; attention has none.
    sides: Vec<Side>,
}

struct Side {
    /// u, gate, delta, bc
    made: [NodeId; 4],
    /// u, gate, y
    back: [NodeId; 3],
    a: Vec<f32>,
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
            for (part, across) in [("t", false), ("f", true)] {
                let mut sides = Vec::new();
                for side in ["f", "b"].iter().filter(|_| i % 2 == 1) {
                    let at = |what: &str| id(format!("b{i}.{part}.{side}.{what}"));
                    let a: NdTensor<f32, 2> = model.run(Vec::new(), &[at("a")?], None)?.remove(0).try_into()?;
                    if a.shape() != [LONG, KEPT] {
                        return Err("not the file for this network".into());
                    }
                    sides.push(Side { made: [at("u")?, at("gate")?, at("delta")?, at("bc")?], back: [at("u2")?, at("gate2")?, at("y")?], a: a.to_vec() });
                }
                layers.push(Layer { across, input: id(format!("b{i}.{part}.in"))?, output: id(format!("b{i}.{part}.out"))?, sides });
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
    pub fn clean(&self, sound: &[f32], rate: usize, keep: Keep) -> Result<Vec<f32>, Fault> {
        match rate {
            RATE => self.whole(sound, keep, BANDS),
            16_000 => {
                let up = three_times(sound);
                Ok(a_third(&self.whole(&up, keep, BANDS)?))
            }
            _ => Err("sound must have 16000 or 48000 samples a second".into()),
        }
    }

    fn whole(&self, sound: &[f32], keep: Keep, bands: usize) -> Result<Vec<f32>, Fault> {
        if sound.iter().all(|s| *s == 0.0) {
            return Ok(sound.to_vec());
        }
        if sound.len() <= WINDOW {
            return self.window(sound, keep, bands);
        }
        let last = sound.len() - WINDOW;
        let starts: Vec<usize> = (0..last).step_by(WINDOW - SHARED).chain([last]).collect();
        let mut out = vec![0.0f32; sound.len()];
        let mut done = 0;
        for start in starts {
            let new = self.window(&sound[start..start + WINDOW], keep, bands)?;
            // From the old window over to the new one, in the last part that both have.
            let from = done.max(SHARED) - SHARED;
            for (i, v) in new.iter().enumerate().skip(from.max(start) - start) {
                let at = start + i;
                let new_part = if at < done { (at - from) as f32 / (SHARED - 1) as f32 } else { 1.0 };
                out[at] = out[at] * (1.0 - new_part) + v * new_part;
            }
            done = start + WINDOW;
        }
        Ok(out)
    }

    /// At most 8 seconds. Only the lowest `bands` of the 46 go through the network, the rest comes out silent.
    fn window(&self, sound: &[f32], keep: Keep, bands: usize) -> Result<Vec<f32>, Fault> {
        let frames = sound.len() / HOP + 1;
        let mut picture = self.fourier.picture(sound, frames);
        let who = NdTensor::from_data([1], vec![(keep == Keep::Everyone) as i32]);
        // [frames, bands, WIDE]
        let mut tokens = vec![0.0f32; frames * bands * WIDE];
        self.share(tokens.chunks_mut(FRAMES * bands * WIDE).zip(picture.chunks(FRAMES * BINS * 2)), |pool, (out, spec)| {
            let spec = NdTensorView::from_data([spec.len() / BINS / 2, BINS, 2], spec);
            let made = self.run(pool, vec![(self.enter[0], spec.into()), (self.who, who.view().into())], &[self.enter[1]])?;
            let made: NdTensor<f32, 3> = one(made)?;
            for (to, from) in out.chunks_mut(bands * WIDE).zip(numbers(&made)?.chunks(BANDS * WIDE)) {
                to.copy_from_slice(&from[..bands * WIDE]);
            }
            Ok(())
        })?;
        let angle = |f: fn(f64) -> f64| NdTensor::from_fn([frames, 32], |[t, i]| f(t as f64 * 10000f64.powf(-(i as f64) / 32.0)) as f32);
        let turn = [angle(f64::cos), angle(f64::sin)];
        let mut other = vec![0.0f32; tokens.len()];
        for pair in self.layers.chunks(2) {
            swap(&tokens, &mut other, bands);
            self.share(other.chunks_mut(frames * WIDE), |pool, x| self.layer(&pair[0], pool, x, frames, &turn))?;
            swap(&other, &mut tokens, frames);
            self.share(tokens.chunks_mut(FRAMES * bands * WIDE), |pool, x| self.layer(&pair[1], pool, x, bands, &turn))?;
        }
        drop(other);
        self.share(picture.chunks_mut(FRAMES * BINS * 2).zip(tokens.chunks(FRAMES * bands * WIDE)), |pool, (spec, tokens)| {
            let n = spec.len() / BINS / 2;
            let mut all = vec![0.0f32; n * BANDS * WIDE];
            for (to, from) in all.chunks_mut(BANDS * WIDE).zip(tokens.chunks(bands * WIDE)) {
                to[..bands * WIDE].copy_from_slice(from);
            }
            let all = NdTensor::from_data([n, BANDS, WIDE], all);
            let made = {
                let spec = NdTensorView::from_data([n, BINS, 2], &*spec);
                self.run(pool, vec![(self.leave[0], all.view().into()), (self.leave[1], spec.into()), (self.who, who.view().into())], &[self.leave[2]])?
            };
            let made: NdTensor<f32, 3> = one(made)?;
            spec.copy_from_slice(numbers(&made)?);
            Ok(())
        })?;
        Ok(self.fourier.sound(&picture, sound.len()))
    }

    /// Rows of `x`, each `long` tokens, through one layer.
    fn layer(&self, layer: &Layer, pool: &Arc<ThreadPool>, x: &mut [f32], long: usize, turn: &[NdTensor<f32, 2>; 2]) -> Result<(), Fault> {
        let rows = x.len() / long / WIDE;
        let made = {
            let tokens = NdTensorView::from_data([rows, long, WIDE], &*x);
            let mut inputs: Vec<(NodeId, ValueOrView)> = vec![(layer.input, tokens.into())];
            if layer.sides.is_empty() {
                if !layer.across {
                    inputs.extend(self.turn.iter().zip(turn).map(|(id, t)| (*id, t.view().into())));
                }
            } else {
                let wanted: Vec<NodeId> = layer.sides.iter().flat_map(|s| s.made).collect();
                let mut parts = self.run(pool, inputs.clone(), &wanted)?.into_iter();
                for (backwards, side) in layer.sides.iter().enumerate() {
                    let mut next = || -> Result<NdTensor<f32, 3>, Fault> { Ok(parts.next().ok_or("a part is missing")?.try_into()?) };
                    let (u, gate, delta, bc) = (next()?, next()?, next()?, next()?);
                    let mut y = NdTensor::<f32, 3>::zeros([rows, long, LONG]);
                    let whole = y.data_mut().ok_or("not in one piece")?;
                    remember(numbers(&u)?, numbers(&delta)?, numbers(&bc)?, &side.a, whole, long, backwards == 1);
                    inputs.extend([(side.back[0], u.into()), (side.back[1], gate.into()), (side.back[2], y.into())]);
                }
            }
            self.run(pool, inputs, &[layer.output])?
        };
        let made: NdTensor<f32, 3> = one(made)?;
        x.copy_from_slice(numbers(&made)?);
        Ok(())
    }

    fn run(&self, pool: &Arc<ThreadPool>, inputs: Vec<(NodeId, ValueOrView)>, outputs: &[NodeId]) -> Result<Vec<Value>, Fault> {
        Ok(self.model.run(inputs, outputs, Some(RunOptions::default().with_thread_pool(Some(pool.clone()))))?)
    }

    /// Gives the parts of a job to the workers, one after the other.
    fn share<P: Send>(&self, parts: impl Iterator<Item = P> + Send, work: impl Fn(&Arc<ThreadPool>, P) -> Result<(), Fault> + Sync) -> Result<(), Fault> {
        let parts = Mutex::new(parts);
        let next = || parts.lock().unwrap_or_else(|p| p.into_inner()).next();
        std::thread::scope(|s| {
            let all: Vec<_> = self.workers.iter().map(|pool| s.spawn(|| std::iter::from_fn(next).try_for_each(|p| work(pool, p)))).collect();
            all.into_iter().try_for_each(|w| w.join().unwrap_or_else(|_| Err("a worker broke off".into())))
        })
    }
}

fn one(mut made: Vec<Value>) -> Result<NdTensor<f32, 3>, Fault> {
    Ok(made.pop().ok_or("no answer")?.try_into()?)
}

fn numbers(t: &NdTensor<f32, 3>) -> Result<&[f32], Fault> {
    t.data().ok_or_else(|| "not in one piece".into())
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

/// The recurrence of Mamba over rows of `long` steps:
/// `h = exp(delta a) h + delta u b`, `y = h . c`, for each channel with a memory of its own.
fn remember(u: &[f32], delta: &[f32], bc: &[f32], a: &[f32], y: &mut [f32], long: usize, backwards: bool) {
    #[cfg(target_arch = "x86_64")]
    {
        #[target_feature(enable = "avx2,fma")]
        fn wide(u: &[f32], delta: &[f32], bc: &[f32], a: &[f32], y: &mut [f32], long: usize, backwards: bool) {
            steps::<true>(u, delta, bc, a, y, long, backwards)
        }
        if std::arch::is_x86_feature_detected!("avx2") && std::arch::is_x86_feature_detected!("fma") {
            // Safety: the processor has both.
            return unsafe { wide(u, delta, bc, a, y, long, backwards) };
        }
    }
    steps::<{ cfg!(target_arch = "aarch64") }>(u, delta, bc, a, y, long, backwards)
}

#[inline(always)]
fn steps<const FUSED: bool>(u: &[f32], delta: &[f32], bc: &[f32], a: &[f32], y: &mut [f32], long: usize, backwards: bool) {
    let mut memory = vec![[0.0f32; KEPT]; LONG];
    let (a, _) = a.as_chunks::<KEPT>();
    for row in 0..y.len() / long / LONG {
        memory.fill([0.0; KEPT]);
        for step in 0..long {
            let at = row * long + if backwards { long - 1 - step } else { step };
            let (b, c) = bc[at * 2 * KEPT..][..2 * KEPT].split_at(KEPT);
            let (Some(b), Some(c)) = (b.first_chunk::<KEPT>(), c.first_chunk::<KEPT>()) else { return };
            let (u, delta, y) = (&u[at * LONG..][..LONG], &delta[at * LONG..][..LONG], &mut y[at * LONG..][..LONG]);
            for ((((h, a), u), d), y) in memory.iter_mut().zip(a).zip(u).zip(delta).zip(y) {
                let new = d * u;
                let mut sum = [0.0f32; KEPT];
                for i in 0..KEPT {
                    h[i] = fused::<FUSED>(shrink::<FUSED>(d * a[i]), h[i], new * b[i]);
                    sum[i] = h[i] * c[i];
                }
                for half in [8, 4, 2, 1] {
                    for i in 0..half {
                        sum[i] += sum[i + half];
                    }
                }
                *y = sum[0];
            }
        }
    }
}

/// a b + c
#[inline(always)]
fn fused<const FUSED: bool>(a: f32, b: f32, c: f32) -> f32 {
    if FUSED { a.mul_add(b, c) } else { a * b + c }
}

/// e to the power of `x`, for x up to 0.
#[inline(always)]
fn shrink<const FUSED: bool>(x: f32) -> f32 {
    let x = if x > -87.0 { x } else { -87.0 };
    // Adding this leaves the nearest whole number in the lowest bits.
    const ROUND: f32 = 12_582_912.0;
    let turns = fused::<FUSED>(x, std::f32::consts::LOG2_E, ROUND);
    let whole = turns - ROUND;
    let r = fused::<FUSED>(whole, -1.428_606_8e-6, fused::<FUSED>(whole, -0.693_145_75, x));
    let mut p = 1.0 / 720.0;
    for c in [1.0 / 120.0, 1.0 / 24.0, 1.0 / 6.0, 0.5, 1.0, 1.0] {
        p = fused::<FUSED>(p, r, c);
    }
    p * f32::from_bits((turns.to_bits().wrapping_add(127)) << 23)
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
    fn the_recurrence_is_right_both_ways() {
        let long = 5;
        let wave = |n: usize, by: f32| (0..n).map(|i| (i as f32 * by).sin()).collect::<Vec<_>>();
        let (u, bc) = (wave(2 * long * LONG, 0.37), wave(2 * long * 2 * KEPT, 0.71));
        let delta: Vec<f32> = wave(2 * long * LONG, 0.13).iter().map(|v| v * v * 0.2).collect();
        let a: Vec<f32> = (0..LONG * KEPT).map(|i| -((i % KEPT) as f32 + 1.0)).collect();
        for backwards in [false, true] {
            let mut y = vec![0.0; u.len()];
            remember(&u, &delta, &bc, &a, &mut y, long, backwards);
            for (row, channel) in [(0, 0), (1, 700)] {
                let mut h = [0.0f64; KEPT];
                for step in 0..long {
                    let at = row * long + if backwards { long - 1 - step } else { step };
                    let (d, u) = (delta[at * LONG + channel] as f64, u[at * LONG + channel] as f64);
                    let mut sum = 0.0;
                    for (i, h) in h.iter_mut().enumerate() {
                        *h = (d * a[channel * KEPT + i] as f64).exp() * *h + d * u * bc[at * 32 + i] as f64;
                        sum += *h * bc[at * 32 + 16 + i] as f64;
                    }
                    assert!((y[at * LONG + channel] as f64 - sum).abs() < 1e-5, "{} {sum}", y[at * LONG + channel]);
                }
            }
        }
        for x in [0.0f32, -0.001, -0.5, -3.0, -20.0, -86.0] {
            assert!((shrink::<false>(x) / x.exp() - 1.0).abs() < 1e-5, "{x}");
        }
        assert!(shrink::<false>(-1e9) < 1e-37);
    }

    /// Against what PyTorch gives with full numbers. `ISOLATOR` is the folder with the model and, as f32 in
    /// little endian, `noisy.f32` and `clean.f32` at 48 kHz.
    #[test]
    #[ignore = "needs the model"]
    fn like_the_original() {
        let folder = std::path::PathBuf::from(std::env::var("ISOLATOR").unwrap());
        let read = |name: &str| -> Vec<f32> { std::fs::read(folder.join(name)).unwrap().as_chunks::<4>().0.iter().map(|b| f32::from_le_bytes(*b)).collect() };
        let isolator = Isolator::open(&folder).unwrap();
        let (noisy, want) = (read("noisy.f32"), read("clean.f32"));
        let got = isolator.clean(&noisy, 48_000, Keep::Speaker).unwrap();
        assert_eq!(got.len(), noisy.len());
        assert!(decibels(&want, &got) > 25.0, "{} dB", decibels(&want, &got));
        assert!(decibels(&want, &noisy) < 15.0, "nothing was taken out");
        assert!(isolator.clean(&noisy, 44_100, Keep::Speaker).is_err());
    }
}
