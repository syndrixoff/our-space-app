//! Sound to the rows of numbers that EmbeddingGemma 2's sound part looks at.

use std::f32::consts::TAU;

pub const RATE: usize = 16_000;
/// Pitches in a row.
pub const MELS: usize = 128;
/// What the model hears at most; the rest is left out.
pub const LONGEST: usize = 30 * RATE;
/// A row every 10 ms, each from 20 ms of sound.
const HOP: usize = 160;
const FRAME: usize = 320;
const FFT: usize = 512;
const FLOOR: f64 = 0.001;

/// How many rows `sound` gives. Only those made of sound alone count.
pub fn rows(samples: usize) -> usize {
    samples.min(LONGEST).saturating_sub(1) / HOP
}

/// How many places the model's answer takes among the words, one every 40 ms.
pub fn places(samples: usize) -> usize {
    rows(samples).div_ceil(4)
}

pub struct Mel {
    window: Vec<f32>,
    turn: Vec<(f32, f32)>,
    /// For each pitch the first frequency and the weights from there.
    filters: Vec<(usize, Vec<f32>)>,
}

impl Default for Mel {
    fn default() -> Self {
        Self::new()
    }
}

impl Mel {
    pub fn new() -> Self {
        // Even steps on the HTK scale; the triangles are not evened out by their width.
        let top = 2595.0 * (1.0 + RATE as f64 / 2.0 / 700.0).log10();
        let edges: Vec<f64> = (0..MELS + 2).map(|i| 700.0 * (10f64.powf(top * i as f64 / (MELS + 1) as f64 / 2595.0) - 1.0)).collect();
        let step = RATE as f64 / FFT as f64;
        let filters = edges
            .windows(3)
            .map(|e| {
                let weight = |k: usize| {
                    let hz = k as f64 * step;
                    ((hz - e[0]) / (e[1] - e[0])).min((e[2] - hz) / (e[2] - e[1])).max(0.0) as f32
                };
                let first = (e[0] / step) as usize;
                (first, (first..=((e[2] / step) as usize).min(FFT / 2)).map(weight).collect())
            })
            .collect();
        Mel {
            window: (0..FRAME).map(|i| 0.5 - 0.5 * (TAU * i as f32 / FRAME as f32).cos()).collect(),
            turn: (0..FFT / 2).map(|i| (TAU * i as f32 / FFT as f32).sin_cos()).map(|(s, c)| (c, -s)).collect(),
            filters,
        }
    }

    /// `sound` is one channel at [`RATE`], from -1 to 1. The answer has [`rows`] times [`MELS`] numbers, row by row.
    pub fn picture(&self, sound: &[f32]) -> Vec<f32> {
        let count = rows(sound.len());
        let mut out = Vec::with_capacity(count * MELS);
        let mut strength = [0.0f32; FFT / 2 + 1];
        for row in 0..count {
            // The first row starts 10 ms before the sound, in silence.
            let mut x = [(0.0f32, 0.0f32); FFT];
            for (i, w) in self.window.iter().enumerate() {
                if let Some(at) = (row * HOP + i).checked_sub(FRAME / 2) {
                    x[i].0 = sound[at] * w;
                }
            }
            self.transform(&mut x);
            for (s, (re, im)) in strength.iter_mut().zip(&x) {
                *s = re.hypot(*im);
            }
            out.extend(self.filters.iter().map(|(first, weights)| {
                let sum: f64 = weights.iter().zip(&strength[*first..]).map(|(w, s)| f64::from(w * s)).sum();
                (sum + FLOOR).ln() as f32
            }));
        }
        out
    }

    /// The fast Fourier transform, in place.
    fn transform(&self, x: &mut [(f32, f32); FFT]) {
        for i in 0..FFT {
            let j = i.reverse_bits() >> (usize::BITS - FFT.trailing_zeros());
            if i < j {
                x.swap(i, j);
            }
        }
        let mut half = 1;
        while half < FFT {
            for group in x.chunks_exact_mut(2 * half) {
                let (low, high) = group.split_at_mut(half);
                for (k, (a, b)) in low.iter_mut().zip(high).enumerate() {
                    let (c, s) = self.turn[k * (FFT / 2 / half)];
                    let t = (b.0 * c - b.1 * s, b.0 * s + b.1 * c);
                    *b = (a.0 - t.0, a.1 - t.1);
                    *a = (a.0 + t.0, a.1 + t.1);
                }
            }
            half *= 2;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_counts_are_right() {
        assert_eq!((rows(0), rows(160), rows(161), rows(16_000), rows(160_000)), (0, 0, 1, 99, 999));
        assert_eq!((places(161), places(16_000), places(160_000), places(usize::MAX)), (1, 25, 250, 750));
    }

    #[test]
    fn silence_is_the_floor_and_a_tone_shows_at_its_pitch() {
        let mel = Mel::new();
        assert!(mel.picture(&[0.0; 1000]).iter().all(|v| (v - 0.001f32.ln()).abs() < 1e-5));
        let tone: Vec<f32> = (0..4000).map(|i| (TAU * 1000.0 * i as f32 / RATE as f32).sin()).collect();
        let picture = mel.picture(&tone);
        let row = &picture[10 * MELS..11 * MELS];
        let top = (0..MELS).max_by(|a, b| row[*a].total_cmp(&row[*b])).unwrap();
        // 1000 Hz is 1000 on the scale, of 2840 in 129 steps.
        assert!((44..=45).contains(&top), "{top}");
    }

    /// Needs the folder that `tools/memory/export_hear.py --check --keep` writes, named in SOL_HEAR.
    #[test]
    #[ignore]
    fn the_rows_are_those_of_the_original() {
        let folder = std::path::PathBuf::from(std::env::var("SOL_HEAR").unwrap());
        let read = |name: String| -> Vec<f32> { std::fs::read(folder.join(name)).unwrap().chunks_exact(4).map(|b| f32::from_le_bytes(b.try_into().unwrap())).collect() };
        let mel = Mel::new();
        for name in ["voice", "climb", "noise", "quiet", "short", "odd", "tiny"] {
            let (ours, theirs) = (mel.picture(&read(format!("{name}.sound.f32"))), read(format!("{name}.rows.f32")));
            assert_eq!(ours.len(), theirs.len(), "{name}");
            let worst = ours.iter().zip(&theirs).map(|(a, b)| (a - b).abs()).fold(0.0, f32::max);
            println!("{name}: {} rows, at most {worst} apart", ours.len() / MELS);
            assert!(worst < 0.01, "{name}: {worst}");
        }
    }
}
