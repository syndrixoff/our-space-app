//! Pictures for the memory search: from pixels to the numbers `see.onnx` takes (tools/memory/export_see.py).
//!
//! A picture is made as large as 70 tokens allow, the fewest the model knows, with its shape kept. A token is a square of
//! 48 x 48 pixels, 3 x 3 patches of 16 x 16. The patches go in square by square. A film is a few pictures, each by itself.

const PATCH: usize = 16;
/// Patches along one side of a token.
const POOL: usize = 3;
const SQUARE: usize = PATCH * POOL;
/// Tokens for one picture at most: 70, 140, 280, 560 or 1120. The table of places in our file ends at 512 patches, enough for 70 and 140.
const TOKENS: usize = 70;
/// Numbers in one patch: red, green and blue of each pixel.
pub const WIDE: usize = PATCH * PATCH * 3;
/// Pictures the model takes from one film at most, one a second.
pub const FRAMES: usize = 32;

/// What the graph takes. `pixels` is `[1, n, WIDE]`, `places` is `[1, n, 2]` (column, row), and n is nine times `tokens`.
pub struct Seen {
    pub pixels: Vec<f32>,
    pub places: Vec<i32>,
    pub tokens: usize,
}

/// `rgba` is four bytes a pixel, row by row, not multiplied by alpha. Alpha is dropped, as the model's own preparation does.
pub fn prepare(rgba: &[u8], width: usize, height: usize) -> Option<Seen> {
    if width == 0 || height == 0 || width.checked_mul(height)?.checked_mul(4)? != rgba.len() {
        return None;
    }
    let (across, down) = size(width, height);
    let small = shrink(rgba, width, height, across * SQUARE, down * SQUARE);
    let tokens = across * down;
    let mut seen = Seen { pixels: Vec::with_capacity(tokens * POOL * POOL * WIDE), places: Vec::with_capacity(tokens * POOL * POOL * 2), tokens };
    for square in 0..tokens {
        for patch in 0..POOL * POOL {
            let column = square % across * POOL + patch % POOL;
            let row = square / across * POOL + patch / POOL;
            seen.places.extend([column as i32, row as i32]);
            for line in 0..PATCH {
                let start = ((row * PATCH + line) * across * SQUARE + column * PATCH) * 3;
                seen.pixels.extend(small[start..start + PATCH * 3].iter().map(|&b| b as f32 / 255.0));
            }
        }
    }
    Some(seen)
}

/// Which pictures to take from a film of so many, `rate` of them a second: one a second, and evenly spread ones if that is more than `most`.
pub fn frames(count: usize, rate: f64, most: usize) -> Vec<usize> {
    let most = most.clamp(1, FRAMES);
    if count == 0 {
        return Vec::new();
    }
    let step = if rate.is_finite() && rate > 0.0 { rate } else { 1.0 };
    let seconds = ((count as f64 / step) as usize).max(1);
    let wanted = seconds.min(most);
    (0..wanted).map(|i| if seconds > most { i * (seconds - 1) / (most - 1).max(1) } else { i }).map(|i| ((i as f64 * step) as usize).min(count - 1)).collect()
}

/// Tokens across and down.
fn size(width: usize, height: usize) -> (usize, usize) {
    let (w, h) = (width as f64, height as f64);
    let factor = ((TOKENS * SQUARE * SQUARE) as f64 / (w * h)).sqrt();
    let fit = |side: f64| (factor * side / SQUARE as f64).floor() as usize;
    match (fit(w), fit(h)) {
        (_, 0) => ((width / height).clamp(1, TOKENS), 1),
        (0, _) => (1, (height / width).clamp(1, TOKENS)),
        both => both,
    }
}

const BITS: u32 = 22;

/// For each new pixel the first old one and the shares of it and those after it: bicubic, wider when it shrinks.
fn shares(old: usize, new: usize) -> Vec<(usize, Vec<i32>)> {
    let step = old as f64 / new as f64;
    let wide = step.max(1.0);
    let curve = |x: f64| match x.abs() {
        x if x < 1.0 => (1.5 * x - 2.5) * x * x + 1.0,
        x if x < 2.0 => ((-0.5 * x + 2.5) * x - 4.0) * x + 2.0,
        _ => 0.0,
    };
    (0..new)
        .map(|i| {
            let middle = (i as f64 + 0.5) * step;
            let from = (middle - 2.0 * wide + 0.5).max(0.0) as usize;
            let to = ((middle + 2.0 * wide + 0.5) as usize).min(old);
            let share: Vec<f64> = (from..to).map(|x| curve((x as f64 + 0.5 - middle) / wide)).collect();
            let sum: f64 = share.iter().sum();
            (from, share.iter().map(|s| (s / sum * f64::from(1 << BITS)).round() as i32).collect())
        })
        .collect()
}

fn byte(sum: i32) -> u8 {
    (sum >> BITS).clamp(0, 255) as u8
}

/// Red, green and blue in the new size: first along the rows, then down the columns, with whole numbers, as Pillow does it.
fn shrink(rgba: &[u8], width: usize, height: usize, across: usize, down: usize) -> Vec<u8> {
    let columns = shares(width, across);
    let mut flat = Vec::with_capacity(across * height * 3);
    for row in rgba.chunks_exact(width * 4) {
        for (from, share) in &columns {
            let mut sum = [1 << (BITS - 1); 3];
            for (pixel, s) in row[from * 4..].chunks_exact(4).zip(share) {
                for c in 0..3 {
                    sum[c] += i32::from(pixel[c]) * s;
                }
            }
            flat.extend(sum.map(byte));
        }
    }
    let line = across * 3;
    let mut small = Vec::with_capacity(line * down);
    let mut sums = vec![0; line];
    for (from, share) in shares(height, down) {
        sums.fill(1 << (BITS - 1));
        for (row, s) in flat[from * line..].chunks_exact(line).zip(&share) {
            for (sum, &b) in sums.iter_mut().zip(row) {
                *sum += i32::from(b) * s;
            }
        }
        small.extend(sums.iter().map(|&s| byte(s)));
    }
    small
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sizes_are_the_models_own() {
        // Worked out with get_aspect_ratio_preserving_size of transformers for 630 patches.
        for (width, height, across, down) in SIZES {
            assert_eq!(size(width, height), (across, down), "{width} x {height}");
        }
        for width in 1..90 {
            for height in 1..90 {
                let (across, down) = size(width * 37, height * 41);
                assert!(across * down <= TOKENS && across * down > 0);
            }
        }
    }

    #[test]
    fn patches_go_square_by_square() {
        // Already in the right size, so every pixel stays: red tells the column, green the row.
        let (width, height) = (8 * SQUARE, 8 * SQUARE);
        let rgba: Vec<u8> = (0..width * height).flat_map(|i| [(i % width / PATCH) as u8, (i / width / PATCH) as u8, (i % PATCH) as u8, 9]).collect();
        let seen = prepare(&rgba, width, height).unwrap();
        assert_eq!((seen.tokens, seen.places.len(), seen.pixels.len()), (64, 64 * 9 * 2, 64 * 9 * WIDE));
        assert_eq!(seen.places[..20], [0, 0, 1, 0, 2, 0, 0, 1, 1, 1, 2, 1, 0, 2, 1, 2, 2, 2, 3, 0]);
        for (patch, place) in seen.pixels.chunks(WIDE).zip(seen.places.chunks(2)) {
            for (i, pixel) in patch.chunks(3).enumerate() {
                assert_eq!(pixel, [place[0] as f32 / 255.0, place[1] as f32 / 255.0, (i % PATCH) as f32 / 255.0]);
            }
        }
    }

    #[test]
    fn plain_stays_plain_and_wrong_is_refused() {
        for (width, height) in [(1, 1), (3, 500), (500, 3), (1234, 777)] {
            let seen = prepare(&[200, 100, 0, 255].repeat(width * height), width, height).unwrap();
            assert!(seen.pixels.chunks(3).all(|p| p == [200.0 / 255.0, 100.0 / 255.0, 0.0]));
        }
        assert!(prepare(&[], 0, 0).is_none() && prepare(&[0; 15], 2, 2).is_none() && prepare(&[0; 4], usize::MAX, 2).is_none());
    }

    #[test]
    fn a_film_gives_one_picture_a_second() {
        assert_eq!(frames(90, 30.0, 32), [0, 30, 60]);
        assert_eq!(frames(3000, 30.0, 4), [0, 990, 1980, 2970]);
        assert_eq!(frames(10, 30.0, 4), [0]);
        assert_eq!(frames(90_000, 30.0, 99).len(), FRAMES);
        assert!(frames(0, 30.0, 4).is_empty());
    }

    const SIZES: [(usize, usize, usize, usize); 15] = [(4000, 3000, 9, 7), (3000, 4000, 7, 9), (1080, 1920, 6, 11), (1080, 2400, 5, 12), (1, 1, 8, 8), (48, 48, 8, 8), (90, 200, 5, 12), (640, 640, 8, 8), (384, 384, 8, 8), (5000, 60, 70, 1), (60, 5000, 1, 70), (9000, 60, 70, 1), (30, 9000, 1, 70), (1280, 720, 11, 6), (3024, 4032, 7, 9)];
}
