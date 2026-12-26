//! Makes and draws QR codes: bytes, error correction L, up to version 10. Enough for a pairing code.
//!
//! Written after ISO/IEC 18004. The tests hold values printed in the standard and a whole symbol
//! made by another encoder.

use min_ui::prelude::*;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Qr {
    pub side: usize,
    /// Row by row; true is dark.
    pub dark: Vec<bool>,
}

/// Highest version made here.
const TOP: usize = 10;

/// For versions 1 to 10 at level L: error correction bytes per block, blocks, data bytes in all.
const BLOCKS: [(usize, usize, usize); TOP] = [(7, 1, 19), (10, 1, 34), (15, 1, 55), (20, 1, 80), (26, 1, 108), (18, 2, 136), (20, 2, 156), (24, 2, 194), (30, 2, 232), (18, 4, 274)];

/// Rows and columns where the small squares sit.
const ALIGN: [&[usize]; TOP] = [&[], &[6, 18], &[6, 22], &[6, 26], &[6, 30], &[6, 34], &[6, 22, 38], &[6, 24, 42], &[6, 26, 46], &[6, 28, 50]];

/// `None` when the text is too long.
pub fn encode(text: &str) -> Option<Qr> {
    let bytes = text.as_bytes();
    let version = (1..=TOP).find(|&v| 4 + count_bits(v) + 8 * bytes.len() <= 8 * BLOCKS[v - 1].2)?;
    let all = interleave(version, &data_words(version, bytes));

    let mut grid = Grid::new(version);
    grid.place(&all);
    let best = (0..8).min_by_key(|&mask| grid.masked(mask).penalty())?;
    let grid = grid.masked(best);
    Some(Qr { side: grid.side, dark: grid.dark })
}

/// Black on white in every style, with a white edge two fields wide.
pub fn view(qr: &Qr, side: f32) -> View {
    let qr = qr.clone();
    let fields = qr.side + 4;
    // Whole pixels, so that no hairline shows between two fields.
    let most = (side / fields as f32).floor().max(1.0);
    canvas(move |c| {
        let unit = (c.width / fields as f32).floor().clamp(1.0, most);
        let size = unit * fields as f32;
        let left = ((c.width - size) / 2.0).floor().max(0.0);
        c.rect(left, 0.0, size, size, 0.0, Color::WHITE);
        for y in 0..qr.side {
            let row = &qr.dark[y * qr.side..(y + 1) * qr.side];
            let mut x = 0;
            while x < qr.side {
                let run = row[x..].iter().take_while(|d| **d).count();
                if run > 0 {
                    c.rect(left + unit * (x + 2) as f32, unit * (y + 2) as f32, unit * run as f32, unit, 0.0, Color::BLACK);
                }
                x += run.max(1);
            }
        }
    })
    .height(most * fields as f32)
    .alt("QR code of your pairing code")
}

/// Bits that say how many bytes follow.
fn count_bits(version: usize) -> usize {
    if version < 10 {
        8
    } else {
        16
    }
}

/// The text as data bytes: mode, length, bytes, end mark and filling.
fn data_words(version: usize, bytes: &[u8]) -> Vec<u8> {
    let room = BLOCKS[version - 1].2;
    let mut bits: Vec<bool> = Vec::with_capacity(room * 8);
    let mut put = |value: usize, n: usize| bits.extend((0..n).rev().map(|i| value >> i & 1 == 1));
    put(0b0100, 4);
    put(bytes.len(), count_bits(version));
    bytes.iter().for_each(|&b| put(b.into(), 8));
    let end = (room * 8 - bits.len()).min(4);
    bits.resize(bits.len() + end, false);
    bits.resize(bits.len().next_multiple_of(8), false);
    let mut words: Vec<u8> = bits.chunks(8).map(|c| c.iter().fold(0, |a, &b| a << 1 | u8::from(b))).collect();
    for filler in [0xEC, 0x11].into_iter().cycle() {
        if words.len() >= room {
            break;
        }
        words.push(filler);
    }
    words
}

/// Cuts into blocks, adds the error correction of each, and takes one byte from each in turn.
fn interleave(version: usize, data: &[u8]) -> Vec<u8> {
    let (ec, count, _) = BLOCKS[version - 1];
    let mut rest = data;
    let blocks: Vec<&[u8]> = (0..count)
        .map(|i| {
            // The last blocks are one byte longer when the bytes do not divide evenly.
            let n = data.len() / count + usize::from(i >= count - data.len() % count);
            let (block, after) = rest.split_at(n);
            rest = after;
            block
        })
        .collect();
    let checks: Vec<Vec<u8>> = blocks.iter().map(|b| correction(b, ec)).collect();
    let mut out = vec![];
    for i in 0..=data.len() / count {
        out.extend(blocks.iter().filter_map(|b| b.get(i)));
    }
    for i in 0..ec {
        out.extend(checks.iter().map(|c| c[i]));
    }
    out
}

/// Product in the field of 256 bytes with the polynomial x^8 + x^4 + x^3 + x^2 + 1.
fn times(a: u8, b: u8) -> u8 {
    (0..8).rev().fold(0u8, |p, i| (p << 1) ^ ((p >> 7) * 0x1D) ^ ((b >> i & 1) * a))
}

/// Reed-Solomon: the `n` check bytes of `data`.
fn correction(data: &[u8], n: usize) -> Vec<u8> {
    // The divisor: the product of (x - 2^i) for i below n, without its leading 1.
    let mut divisor = vec![0u8; n];
    divisor[n - 1] = 1;
    let mut root = 1;
    for _ in 0..n {
        for i in 0..n {
            divisor[i] = times(divisor[i], root) ^ divisor.get(i + 1).copied().unwrap_or(0);
        }
        root = times(root, 2);
    }
    let mut rest = vec![0u8; n];
    for &byte in data {
        let factor = byte ^ rest.remove(0);
        rest.push(0);
        for (r, &d) in rest.iter_mut().zip(&divisor) {
            *r ^= times(d, factor);
        }
    }
    rest
}

/// `value` followed by its check bits (a BCH code with generator `poly` of degree `n`).
fn with_check(value: u32, n: u32, poly: u32) -> u32 {
    let rest = (0..n).fold(value, |r, _| (r << 1) ^ ((r >> (n - 1)) * poly));
    value << n | rest
}

/// The 15 bits for level L and a mask.
fn format_word(mask: u32) -> u32 {
    with_check(0b01 << 3 | mask, 10, 0x537) ^ 0x5412
}

/// The 18 bits for a version of 7 or more.
fn version_word(version: u32) -> u32 {
    with_check(version, 12, 0x1F25)
}

#[derive(Clone)]
struct Grid {
    side: usize,
    dark: Vec<bool>,
    /// Patterns and notes about the code: no data and no mask there.
    fixed: Vec<bool>,
}

impl Grid {
    /// All that does not depend on the data.
    fn new(version: usize) -> Self {
        let side = 17 + 4 * version;
        let mut g = Grid { side, dark: vec![false; side * side], fixed: vec![false; side * side] };
        for i in 0..side {
            g.set(6, i, i % 2 == 0);
            g.set(i, 6, i % 2 == 0);
        }
        let far = side as isize - 4;
        for (cx, cy) in [(3, 3), (far, 3), (3, far)] {
            for dy in -4isize..=4 {
                for dx in -4isize..=4 {
                    let (x, y) = (cx + dx, cy + dy);
                    let ring = dx.abs().max(dy.abs());
                    if x >= 0 && y >= 0 && x < side as isize && y < side as isize {
                        g.set(x as usize, y as usize, ring != 2 && ring != 4);
                    }
                }
            }
        }
        let at = ALIGN[version - 1];
        for &cx in at {
            for &cy in at {
                let corner = |a: usize, b: usize| a == 6 && (b == 6 || b == side - 7);
                if corner(cx, cy) || corner(cy, cx) {
                    continue;
                }
                for dy in 0..5 {
                    for dx in 0..5 {
                        let ring = (dx as isize - 2).abs().max((dy as isize - 2).abs());
                        g.set(cx + dx - 2, cy + dy - 2, ring != 1);
                    }
                }
            }
        }
        g.format(0);
        if version >= 7 {
            let word = version_word(version as u32);
            for i in 0..18 {
                let (a, b) = (side - 11 + i % 3, i / 3);
                g.set(a, b, word >> i & 1 == 1);
                g.set(b, a, word >> i & 1 == 1);
            }
        }
        g
    }

    fn set(&mut self, x: usize, y: usize, dark: bool) {
        self.dark[y * self.side + x] = dark;
        self.fixed[y * self.side + x] = true;
    }

    /// Both copies of the format bits, and the one field that is always dark.
    fn format(&mut self, mask: u32) {
        let (word, side) = (format_word(mask), self.side);
        for i in 0..15 {
            let dark = word >> i & 1 == 1;
            let (x, y) = match i {
                0..=5 => (8, i),
                6 => (8, 7),
                7 => (8, 8),
                8 => (7, 8),
                _ => (14 - i, 8),
            };
            self.set(x, y, dark);
            if i < 8 {
                self.set(side - 1 - i, 8, dark);
            } else {
                self.set(8, side - 15 + i, dark);
            }
        }
        self.set(8, side - 8, true);
    }

    /// Lays the bits in two columns at a time, from the right, up and down in turn.
    fn place(&mut self, words: &[u8]) {
        let mut bit = 0;
        let mut right = self.side - 1;
        let mut up = true;
        while right > 0 {
            if right == 6 {
                right -= 1;
            }
            for i in 0..self.side {
                let y = if up { self.side - 1 - i } else { i };
                for x in [right, right - 1] {
                    let at = y * self.side + x;
                    if !self.fixed[at] && bit < words.len() * 8 {
                        self.dark[at] = words[bit / 8] >> (7 - bit % 8) & 1 == 1;
                        bit += 1;
                    }
                }
            }
            up = !up;
            right = right.saturating_sub(2);
        }
    }

    fn masked(&self, mask: u32) -> Grid {
        let mut g = self.clone();
        for y in 0..g.side {
            for x in 0..g.side {
                let turn = match mask {
                    0 => (x + y) % 2 == 0,
                    1 => y % 2 == 0,
                    2 => x % 3 == 0,
                    3 => (x + y) % 3 == 0,
                    4 => (x / 3 + y / 2) % 2 == 0,
                    5 => x * y % 2 + x * y % 3 == 0,
                    6 => (x * y % 2 + x * y % 3) % 2 == 0,
                    _ => ((x + y) % 2 + x * y % 3) % 2 == 0,
                };
                g.dark[y * g.side + x] ^= turn && !g.fixed[y * g.side + x];
            }
        }
        g.format(mask);
        g
    }

    /// How hard the symbol is to read, by the four rules of the standard.
    fn penalty(&self) -> usize {
        let n = self.side;
        let mut score = 0;
        for across in [true, false] {
            for i in 0..n {
                let line: Vec<bool> = (0..n).map(|j| self.dark[if across { i * n + j } else { j * n + i }]).collect();
                // Rows of five or more of one colour.
                let mut run = 1;
                for j in 1..=n {
                    if j < n && line[j] == line[j - 1] {
                        run += 1;
                    } else {
                        if run >= 5 {
                            score += run - 2;
                        }
                        run = 1;
                    }
                }
                // What looks like the corner squares, with light on one side.
                for w in line.windows(11) {
                    let bits = w.iter().fold(0u32, |a, &b| a << 1 | u32::from(b));
                    if bits == 0b101_1101_0000 || bits == 0b000_0101_1101 {
                        score += 40;
                    }
                }
            }
        }
        // Blocks of two by two.
        for y in 0..n - 1 {
            for x in 0..n - 1 {
                let d = self.dark[y * n + x];
                if [y * n + x + 1, (y + 1) * n + x, (y + 1) * n + x + 1].iter().all(|&i| self.dark[i] == d) {
                    score += 3;
                }
            }
        }
        // Too far from half dark.
        let dark = self.dark.iter().filter(|d| **d).count();
        score + (dark * 20).abs_diff(n * n * 10) / (n * n) * 10
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The worked example of the standard (Annex I): "01234567" at version 1, level M.
    #[test]
    fn check_bytes_of_the_standard_example() {
        let data = [0x10, 0x20, 0x0C, 0x56, 0x61, 0x80, 0xEC, 0x11, 0xEC, 0x11, 0xEC, 0x11, 0xEC, 0x11, 0xEC, 0x11];
        assert_eq!(correction(&data, 10), [0xA5, 0x24, 0xD4, 0xC1, 0xED, 0x36, 0xC7, 0x87, 0x2C, 0x55]);
        // A second known one: "HELLO WORLD" at version 1, level M.
        let data = [32, 91, 11, 120, 209, 114, 220, 77, 67, 64, 236, 17, 236, 17, 236, 17];
        assert_eq!(correction(&data, 10), [196, 35, 39, 119, 235, 215, 231, 226, 93, 23]);
    }

    /// Tables C.1 and D.1 of the standard.
    #[test]
    fn format_and_version_bits_of_the_standard() {
        let l = [0b111011111000100, 0b111001011110011, 0b111110110101010, 0b111100010011101, 0b110011000101111, 0b110001100011000, 0b110110001000001, 0b110100101110110];
        assert_eq!((0..8).map(format_word).collect::<Vec<_>>(), l);
        assert_eq!([7, 8, 9, 10].map(version_word), [0x07C94, 0x085BC, 0x09A99, 0x0A4D3]);
    }

    /// The table of block sizes must fill each symbol exactly.
    #[test]
    fn the_blocks_fill_every_symbol() {
        for v in 1..=TOP {
            let g = Grid::new(v);
            let free = g.fixed.iter().filter(|f| !**f).count();
            let (ec, blocks, data) = BLOCKS[v - 1];
            assert_eq!(free / 8, data + ec * blocks, "version {v}");
        }
    }

    #[test]
    fn sizes_at_the_edges() {
        let side = |n: usize| encode(&"a".repeat(n)).map(|q| q.side);
        // Capacities in bytes at level L, from table 7 of the standard.
        for (v, most) in [17, 32, 53, 78, 106, 134, 154, 192, 230, 271].into_iter().enumerate() {
            assert_eq!(side(most), Some(21 + 4 * v), "{most}");
            assert_eq!(side(most + 1), (v + 1 < TOP).then(|| 25 + 4 * v), "{most}");
        }
        assert_eq!(side(0), Some(21));
        assert_eq!(side(140), Some(45), "a pairing code");
    }

    fn hex(q: &Qr) -> String {
        let row = |r: &[bool]| format!("{:x}", r.iter().fold(0u128, |a, &b| a << 1 | u128::from(b)));
        q.dark.chunks(q.side).map(row).collect::<Vec<_>>().join(" ")
    }

    /// Whole symbols made by libqrencode 4 (`qrencode -l L -8`).
    #[test]
    fn whole_symbols_match_another_encoder() {
        assert_eq!(hex(&encode("Sol pairs two phones.").unwrap()), REFERENCE_SHORT);
        assert_eq!(hex(&encode(&sample()).unwrap()), REFERENCE_CODE);
    }

    /// Text shaped like a pairing code.
    fn sample() -> String {
        "Ag0bQz7-kLmN_3pR".chars().cycle().take(140).collect()
    }

    const REFERENCE_SHORT: &str = "1fc597f 1054f41 174115d 175dc5d 174815d 105b641 1fd557f e600 1f7acaa 625504 16f4a7b 100164a 6cdbfe 17a89a8 11e7edb 1622242 11e23f5 1db1b 1fdcd5b 1041b13 17517ff 175c1fb 175b1a1 10527e1 1fde09f";
    const REFERENCE_CODE: &str = "1fc3a088717f 105a0bb5ba41 1748a6359a5d 175f8c14e35d 1745c3f0cf5d 1054f91e7841 1fd55555557f e6f176900 1f70effeaaaa 2b21129d185 12eb7b70be1e 1db55ca88b7c 13ef3d5c23c0 1ca1c593f384 f5f21f6dd12 1a24aa0d49fd 1df80e926c4c 1115a7abe3af 8c68b97f398 911e22f91f7 15f61ff8a7fa d196d1a6b16 1b5cd956b75e 519451d591c 19fbedf823f8 130112e8c325 1173f9b27596 f3d9b35584e 95bb51e89e0 32f49d9f3c3 1ec008b0ac12 1226aefc4ff7 1af10d04ecd8 1e96a62bfaa4 154442a16b2 f02ea7f783c 1361aff04dff 130918d11f 1fd3fb56d158 1046631fd117 1753e5fca5f3 175114a26b34 1757f45ebfcd 1059179e788c 1fd88e3822da";

    /// Writes pictures for a check with a reader program. `QR_OUT=<folder> cargo test -- --ignored`
    #[test]
    #[ignore]
    fn write_pictures() {
        let Ok(dir) = std::env::var("QR_OUT") else { return };
        for (i, text) in ["Sol pairs two phones.".to_string(), sample(), "x".repeat(271), "q7".repeat(60)].iter().enumerate() {
            let q = encode(text).unwrap();
            let n = q.side + 8;
            let mut pgm = format!("P2 {} {} 1\n", n * 4, n * 4);
            for y in 0..n * 4 {
                for x in 0..n * 4 {
                    let (fx, fy) = ((x / 4).wrapping_sub(4), (y / 4).wrapping_sub(4));
                    pgm += if fx < q.side && fy < q.side && q.dark[fy * q.side + fx] { "0 " } else { "1 " };
                }
            }
            std::fs::write(format!("{dir}/{i}.pgm"), pgm).unwrap();
            std::fs::write(format!("{dir}/{i}.txt"), text).unwrap();
        }
    }
}
