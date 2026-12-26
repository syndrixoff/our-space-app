//! What a language model keeps of a talk between two answers, small: 8 bits for each number of the keys and
//! 4 bits for the values, instead of 32 for both. It is unpacked while the model writes.

use rten::Value;
use rten_tensor::prelude::*;
use rten_tensor::Tensor;

use super::mochi::WIDE;
use super::whisper::Fault;

/// Values are measured in groups of this many, so that one large number does not blur the rest.
const GROUP: usize = 32;

/// Of each layer the keys, then the values; a row of `WIDE` numbers for each token.
pub struct Kept {
    keys: Vec<Keys>,
    values: Vec<Values>,
}

#[derive(Default)]
struct Keys {
    scale: Vec<f32>,
    steps: Vec<i8>,
}

#[derive(Default)]
struct Values {
    scale: Vec<f32>,
    /// Two numbers in a byte, the first in its lower half.
    steps: Vec<u8>,
}

impl Keys {
    fn pack(all: &[f32]) -> Self {
        let mut k = Keys::default();
        for row in all.chunks(WIDE) {
            let scale = row.iter().fold(0.0f32, |m, v| m.max(v.abs())) / 127.0;
            k.scale.push(scale);
            k.steps.extend(row.iter().map(|v| if scale > 0.0 { (v / scale).round() as i8 } else { 0 }));
        }
        k
    }
    fn unpack(&self, tokens: usize) -> Vec<f32> {
        self.steps.chunks(WIDE).zip(&self.scale).take(tokens).flat_map(|(row, s)| row.iter().map(move |v| f32::from(*v) * s)).collect()
    }
}

impl Values {
    fn pack(all: &[f32]) -> Self {
        let mut p = Values::default();
        for group in all.chunks(GROUP) {
            // The largest number gets the step -8, of which there is no +8.
            let top = group.iter().fold(0.0f32, |m, v| if v.abs() > m.abs() { *v } else { m });
            let scale = top / -8.0;
            p.scale.push(scale);
            let step = |v: f32| if scale != 0.0 { ((v / scale).round().clamp(-8.0, 7.0) + 8.0) as u8 } else { 8 };
            p.steps.extend(group.chunks(2).map(|two| step(two[0]) | step(two[1]) << 4));
        }
        p
    }
    fn unpack(&self, tokens: usize) -> Vec<f32> {
        let groups = tokens * WIDE / GROUP;
        self.steps.chunks(GROUP / 2).zip(&self.scale).take(groups).flat_map(|(g, s)| g.iter().flat_map(move |b| [(f32::from(b & 15) - 8.0) * s, (f32::from(b >> 4) - 8.0) * s])).collect()
    }
}

impl Kept {
    /// `past`: key and value of each layer in turn, `[1, 1, tokens, WIDE]`.
    pub fn pack(past: Vec<Value>) -> Result<Self, Fault> {
        let mut kept = Kept { keys: Vec::new(), values: Vec::new() };
        for (i, v) in past.into_iter().enumerate() {
            let t: Tensor<f32> = v.try_into()?;
            if t.shape().last() != Some(&WIDE) {
                return Err("another shape than expected".into());
            }
            let all = t.to_vec();
            if i % 2 == 0 { kept.keys.push(Keys::pack(&all)) } else { kept.values.push(Values::pack(&all)) }
        }
        Ok(kept)
    }

    /// The state after the first `tokens` of it.
    pub fn unpack(&self, tokens: usize) -> Vec<Value> {
        let whole = |v: Vec<f32>| Tensor::from_data(&[1, 1, v.len() / WIDE, WIDE], v).into();
        self.keys.iter().zip(&self.values).flat_map(|(k, v)| [whole(k.unpack(tokens)), whole(v.unpack(tokens))]).collect()
    }

    #[cfg(test)]
    pub fn bytes(&self) -> usize {
        self.keys.iter().map(|k| k.scale.len() * 4 + k.steps.len()).sum::<usize>() + self.values.iter().map(|v| v.scale.len() * 4 + v.steps.len()).sum::<usize>()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn small_and_close_to_what_it_was() {
        let mut x = 1u32;
        let mut some = || (0..5 * WIDE).map(|_| { x = x.wrapping_mul(1_664_525).wrapping_add(1_013_904_223); (x >> 8) as f32 / (1 << 23) as f32 - 1.0 }).collect::<Vec<f32>>();
        let (k, v) = (some(), some());
        let value = |d: &[f32]| Value::from(Tensor::from_data(&[1, 1, 5, WIDE], d.to_vec()));
        let kept = Kept::pack(vec![value(&k), value(&v)]).unwrap();
        assert!(kept.bytes() * 24 < 5 * 2 * 5 * WIDE * 4, "{}", kept.bytes());
        let back: Vec<Vec<f32>> = kept.unpack(3).into_iter().map(|v| Tensor::<f32>::try_from(v).unwrap().to_vec()).collect();
        assert_eq!((back[0].len(), back[1].len()), (3 * WIDE, 3 * WIDE));
        let worst = |a: &[f32], b: &[f32]| a.iter().zip(b).map(|(a, b)| (a - b).abs()).fold(0.0, f32::max);
        assert!(worst(&k, &back[0]) < 0.005 && worst(&v, &back[1]) < 0.13, "{} {}", worst(&k, &back[0]), worst(&v, &back[1]));
        // Nothing but zeros stays that, and nothing at all is fine.
        assert!(Values::pack(&[0.0; WIDE]).unpack(1).iter().chain(&Keys::pack(&[0.0; WIDE]).unpack(1)).all(|v| *v == 0.0));
        assert_eq!(kept.unpack(0).len(), 2);
    }
}
