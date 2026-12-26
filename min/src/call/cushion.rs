//! Keeps a few packets back so that voice plays evenly, but never so many that the delay grows.

use std::collections::VecDeque;

/// Wait for this many packets before playing starts, and again after it ran dry.
pub const FIRST: usize = 3;
/// More than this are too old: the oldest go.
pub const MOST: usize = 15;
/// This many empty turns (100 ms) count as run dry.
const DRY: u32 = 5;

#[derive(Default)]
pub struct Cushion {
    waiting: VecDeque<Vec<u8>>,
    playing: bool,
    empty: u32,
}

impl Cushion {
    pub fn push(&mut self, packet: Vec<u8>) {
        self.waiting.push_back(packet);
        while self.waiting.len() > MOST {
            self.waiting.pop_front();
        }
    }
    /// The next packet to play, once every 20 ms; `None` is silence.
    pub fn next(&mut self) -> Option<Vec<u8>> {
        if !self.playing {
            if self.waiting.len() < FIRST {
                return None;
            }
            self.playing = true;
        }
        match self.waiting.pop_front() {
            Some(p) => {
                self.empty = 0;
                Some(p)
            }
            None => {
                self.empty += 1;
                self.playing = self.empty < DRY;
                None
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn it_starts_at_three() {
        let mut c = Cushion::default();
        c.push(vec![1]);
        c.push(vec![2]);
        assert_eq!(c.next(), None);
        c.push(vec![3]);
        assert_eq!((c.next(), c.next(), c.next(), c.next()), (Some(vec![1]), Some(vec![2]), Some(vec![3]), None));
    }

    #[test]
    fn it_never_holds_more_than_fifteen_and_drops_the_oldest() {
        let mut c = Cushion::default();
        (0..40).for_each(|i| c.push(vec![i]));
        assert_eq!(c.waiting.len(), MOST);
        assert_eq!(c.next(), Some(vec![25]));
    }

    #[test]
    fn after_running_dry_it_waits_again() {
        let mut c = Cushion::default();
        (0..3).for_each(|i| c.push(vec![i]));
        while c.next().is_some() {}
        // A short gap: the next packet plays at once.
        c.push(vec![9]);
        assert_eq!(c.next(), Some(vec![9]));
        (0..DRY).for_each(|_| assert_eq!(c.next(), None));
        c.push(vec![10]);
        assert_eq!(c.next(), None);
        c.push(vec![11]);
        c.push(vec![12]);
        assert_eq!(c.next(), Some(vec![10]));
    }
}
