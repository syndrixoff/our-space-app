//! The pet both people look after. It works with built-in words alone; `pet/brain.rs` (a model that
//! writes on this device) is still to come, see `api::PetBrain`.
//!
//! The words "you" and "partner" are the model's trained names for this person and the contact. They
//! stay inside the prompt data (`voice::By::id`) and are never shown.

pub mod acts;
pub mod alone;
pub mod art;
pub mod chat_mood;
pub mod diary;
pub mod keeper;
pub mod lines;
pub mod memory;
pub mod mochi;
pub mod motion;
pub mod notes;
pub mod prompt;
pub mod rules;
pub mod speaker;
pub mod state;
pub mod svg;
pub mod touch;
pub mod toys;
pub mod tuning;
pub mod voice;
pub mod whims;

/// Chance for the pet's play, repeatable in tests. Never for anything secret.
#[derive(Debug, Clone)]
pub struct Dice(u64);

impl Dice {
    pub fn new(seed: u64) -> Self {
        // Any seed is fine, also 0.
        Dice(seed.wrapping_mul(0x9E37_79B9_7F4A_7C15) | 1)
    }
    /// Another one at each start.
    pub fn fresh() -> Self {
        let mut b = [0; 8];
        let _ = getrandom::fill(&mut b);
        Dice::new(u64::from_le_bytes(b))
    }
    pub fn next(&mut self) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0.wrapping_mul(0x2545_F491_4F6C_DD1D)
    }
    /// 0 up to but not including `n`; 0 when `n` is 0.
    pub fn below(&mut self, n: usize) -> usize {
        if n == 0 { 0 } else { (self.next() >> 16) as usize % n }
    }
    /// 0.0 up to but not including 1.0.
    pub fn unit(&mut self) -> f32 {
        (self.next() >> 40) as f32 / (1u64 << 24) as f32
    }
    pub fn pick<'a, T>(&mut self, from: &'a [T]) -> Option<&'a T> {
        from.get(self.below(from.len()))
    }
}

/// A point on the pet's canvas, in logical pixels.
pub type Point = (f32, f32);

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dice_repeat_with_a_seed_and_stay_in_range() {
        let (mut a, mut b) = (Dice::new(7), Dice::new(7));
        let mut seen = [0; 6];
        for _ in 0..6000 {
            let n = a.below(6);
            assert_eq!(n, b.below(6));
            seen[n] += 1;
            assert!((0.0..1.0).contains(&a.unit()));
            b.unit();
        }
        assert!(seen.iter().all(|n| (800..1200).contains(n)), "{seen:?}");
        assert_eq!(a.pick::<u8>(&[]), None);
    }
}
