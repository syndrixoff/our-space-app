//! The little bars of a voice message: 40 of them, one hex digit each.

pub const BARS: usize = 40;

/// `levels`: loudness every 100 ms, 0 to 1. The loudest moment fills its bar.
pub fn encode(levels: &[f32]) -> String {
    let n = levels.len();
    if n == 0 {
        return "0".repeat(BARS);
    }
    let peak = levels.iter().copied().fold(0.0f32, f32::max).max(0.05);
    (0..BARS)
        .map(|bar| {
            let from = bar * n / BARS;
            let to = ((bar + 1) * n / BARS).max(from + 1).min(n);
            let value = levels[from..to].iter().copied().fold(0.0f32, f32::max);
            char::from_digit((value / peak * 15.0).clamp(0.0, 15.0) as u32, 16).unwrap_or('0')
        })
        .collect()
}

/// Always 40 values of 0 to 1; anything unreadable is 0, nothing at all is 0.2.
pub fn decode(wave: &str) -> Vec<f32> {
    if wave.is_empty() {
        return vec![0.2; BARS];
    }
    let values = wave.chars().map(|c| c.to_digit(16).unwrap_or(0) as f32 / 15.0);
    values.chain(std::iter::repeat(0.0)).take(BARS).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn always_forty_bars_of_hex_digits() {
        let long: Vec<f32> = (0..1200).map(|i| (i % 10) as f32 / 10.0).collect();
        let seven: Vec<f32> = (0..7).map(|i| i as f32 / 7.0).collect();
        for levels in [&[][..], &[0.5], &seven, &long] {
            let w = encode(levels);
            assert_eq!(w.len(), BARS);
            assert!(w.chars().all(|c| "0123456789abcdef".contains(c)), "{w}");
        }
    }

    #[test]
    fn the_loudest_moment_fills_the_bar() {
        let levels: Vec<f32> = (0..40).map(|i| if i == 20 { 0.8 } else { 0.1 }).collect();
        let w = encode(&levels);
        assert_eq!(w.as_bytes()[20], b'f');
        assert_eq!(decode(&w)[20], 1.0);
    }

    #[test]
    fn a_missing_or_odd_wave_still_draws() {
        assert_eq!(decode(""), vec![0.2; BARS]);
        assert_eq!(decode("fz").len(), BARS);
        assert_eq!(decode("fz")[..3], [1.0, 0.0, 0.0]);
        assert_eq!(decode(&"f".repeat(64)).len(), BARS);
        // Silence stays low: the peak never goes under 0.05.
        assert_eq!(encode(&[0.0; 3]), "0".repeat(BARS));
    }
}
