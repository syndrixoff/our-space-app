//! Draws one moment of the welcome into a picture.
//!
//! First the characters of the first frame fly from random places to their cells, then the clip
//! plays once, and from 3 seconds the name forms over it in the same characters.

use crate::api::Frame;
use crate::intro::builder::CELL;
use crate::intro::clip::{Clip, RAMP};

const NAME: &str = "Sol";
const CLIP_IN_MS: u32 = 2_500;
const NAME_START_MS: u32 = 3_000;
const NAME_IN_MS: u32 = 1_500;
const HOLD_MS: u32 = 700;
const NAME_ROWS: u16 = 16;
/// Where the name's middle sits, as a part of the height.
const NAME_CENTRE: f32 = 0.72;

/// Near-black, and the light grey of the characters.
const BACK: u8 = 0x05;
const INK: u8 = 0xF0;

pub struct Player {
    clip: Clip,
    /// The clip with a dark outline cut around the name.
    behind: Clip,
    /// The name, one frame of `clip.cols` × `name_rows`.
    name: Clip,
    name_top: u16,
    seed: u64,
}

impl Player {
    /// The clip, and after 3 seconds the name "Sol" over it from a ready-made mask.
    pub fn new(clip: Clip) -> Self {
        let rows = NAME_ROWS.min(clip.rows);
        let name_top = ((f32::from(clip.rows) * NAME_CENTRE) as i32 - i32::from(rows) / 2).clamp(0, i32::from(clip.rows - rows)) as u16;
        let (w, h) = (usize::from(clip.cols) * usize::from(CELL.0), usize::from(rows) * usize::from(CELL.1));
        let cells = cells_from_coverage(&name_mask(w, h), w, CELL.0.into(), CELL.1.into(), clip.cols.into(), rows.into());
        let halo = halo(&cells, clip.cols.into(), rows.into(), 1);
        let behind = clip.cleared(|row, col| row >= name_top && row < name_top + rows && halo[usize::from(row - name_top) * usize::from(clip.cols) + usize::from(col)]);
        let name = Clip { cols: clip.cols, rows, frames: 1, frame_ms: 1, cells };
        let mut seed = [0; 8];
        // Without random bytes the characters only fly from the same places each time.
        let _ = getrandom::fill(&mut seed);
        Player { clip, behind, name, name_top, seed: u64::from_le_bytes(seed) }
    }

    /// Milliseconds from the start until Sol opens.
    pub fn ends_at(&self) -> u32 {
        let clip = u32::from(self.clip.frames) * u32::from(self.clip.frame_ms);
        (CLIP_IN_MS.saturating_add(clip)).max(NAME_START_MS + NAME_IN_MS).saturating_add(HOLD_MS)
    }

    /// The picture at `ms`. Writes into `out`, whose size it keeps.
    pub fn draw(&self, ms: u32, out: &mut Frame) {
        let Some(mut page) = Page::new(out, self.clip.cols, self.clip.rows) else { return };
        let frame = (ms.saturating_sub(CLIP_IN_MS) / u32::from(self.clip.frame_ms)).min(u32::from(self.clip.frames) - 1) as u16;
        if ms < CLIP_IN_MS {
            self.fly(&mut page, &self.clip, 0, ms as f32 / CLIP_IN_MS as f32, 0);
        } else {
            page.put(if ms < NAME_START_MS { &self.clip } else { &self.behind }, frame, 0);
        }
        if ms >= NAME_START_MS {
            let progress = ((ms - NAME_START_MS) as f32 / NAME_IN_MS as f32).min(1.0);
            if progress < 1.0 {
                self.fly(&mut page, &self.name, self.name_top, progress, 1);
            } else {
                page.put(&self.name, 0, self.name_top);
            }
        }
    }

    /// Every character of the first frame of `clip`, on its way from its own place to its cell.
    fn fly(&self, page: &mut Page, clip: &Clip, top: u16, progress: f32, salt: u64) {
        let ease = 1.0 - (1.0 - progress).powi(3);
        let (width, height) = (page.width as f32, page.height as f32);
        for row in 0..clip.rows {
            for col in 0..clip.cols {
                let value = clip.cell(0, row, col);
                if value == 0 {
                    continue;
                }
                let mixed = mix(self.seed ^ (salt << 62) ^ (u64::from(row) << 20) ^ u64::from(col));
                // From -5% to 105% of the picture.
                let spot = |bits: u64| (bits & 0xFFFF) as f32 / 65535.0 * 1.1 - 0.05;
                let (from_x, from_y) = (spot(mixed) * width, spot(mixed >> 16) * height);
                let x = from_x + (page.x(col) as f32 - from_x) * ease;
                let y = from_y + (page.y(top + row) as f32 - from_y) * ease;
                page.glyph(value, x.round() as i32, y.round() as i32);
            }
        }
    }
}

/// One frame of a clip filling the whole of `out`, for a preview. Where the cells are too small to
/// read as characters, each is a flat grey as bright as its character.
pub fn draw_frame(clip: &Clip, frame: u16, out: &mut Frame) {
    let Some(mut page) = Page::new(out, clip.cols, clip.rows) else { return };
    let frame = frame.min(clip.frames.saturating_sub(1));
    if page.width >= u32::from(clip.cols) * 5 {
        page.put(clip, frame, 0);
        return;
    }
    let tones: Vec<u8> = (0..RAMP.len()).map(|i| (glyph(i, 8, 12).iter().map(|v| usize::from(*v)).sum::<usize>() / 96) as u8).collect();
    // The fullest character covers about half its cell: make that the brightest grey.
    let most = usize::from(tones.iter().copied().max().unwrap_or(1).max(1));
    for y in 0..page.height {
        let row = (u64::from(y) * u64::from(page.rows) / u64::from(page.height)) as u16;
        for x in 0..page.width {
            let col = (u64::from(x) * u64::from(page.cols) / u64::from(page.width)) as u16;
            let tone = usize::from(tones[usize::from(clip.cell(frame, row, col))]);
            let grey = (usize::from(BACK) + usize::from(INK - BACK) * tone / most) as u8;
            let at = (y as usize * page.width as usize + x as usize) * 4;
            page.rgba[at..at + 3].fill(grey);
        }
    }
}

fn mix(mut x: u64) -> u64 {
    x = (x ^ (x >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    x = (x ^ (x >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
    x ^ (x >> 31)
}

/// The picture being drawn, with the ten characters ready at its cell size.
struct Page<'a> {
    rgba: &'a mut [u8],
    width: u32,
    height: u32,
    cols: u32,
    rows: u32,
    tile: (usize, usize),
    /// Coverage 0 to 255 of each character of the ramp.
    glyphs: Vec<Vec<u8>>,
}

impl<'a> Page<'a> {
    /// Clears the picture. `None` when there is nothing to draw on.
    fn new(out: &'a mut Frame, cols: u16, rows: u16) -> Option<Self> {
        let (width, height) = (out.width, out.height);
        if width == 0 || height == 0 || cols == 0 || rows == 0 || out.rgba.len() as u64 != u64::from(width) * u64::from(height) * 4 {
            return None;
        }
        for p in out.rgba.chunks_exact_mut(4) {
            p.copy_from_slice(&[BACK, BACK, BACK, 255]);
        }
        let (cols, rows) = (u32::from(cols), u32::from(rows));
        let tile = ((width.div_ceil(cols)) as usize, (height.div_ceil(rows)) as usize);
        let glyphs = (0..RAMP.len()).map(|i| glyph(i, tile.0, tile.1)).collect();
        Some(Page { rgba: &mut out.rgba, width, height, cols, rows, tile, glyphs })
    }

    fn x(&self, col: u16) -> i32 {
        (u64::from(col) * u64::from(self.width) / u64::from(self.cols)) as i32
    }

    fn y(&self, row: u16) -> i32 {
        (u64::from(row) * u64::from(self.height) / u64::from(self.rows)) as i32
    }

    /// Draws one character with its top-left corner there; what falls outside is left out.
    fn glyph(&mut self, value: u8, x: i32, y: i32) {
        let (tw, th) = self.tile;
        let tile = &self.glyphs[usize::from(value)];
        for dy in 0..th {
            let py = y + dy as i32;
            if py < 0 || py >= self.height as i32 {
                continue;
            }
            for dx in 0..tw {
                let (px, cover) = (x + dx as i32, u32::from(tile[dy * tw + dx]));
                if cover == 0 || px < 0 || px >= self.width as i32 {
                    continue;
                }
                let at = (py as usize * self.width as usize + px as usize) * 4;
                let ink = (u32::from(BACK) + u32::from(INK - BACK) * cover / 255) as u8;
                let grey = ink.max(self.rgba[at]);
                self.rgba[at..at + 3].fill(grey);
            }
        }
    }

    /// One frame of `clip` with its first row at `top`.
    fn put(&mut self, clip: &Clip, frame: u16, top: u16) {
        for row in 0..clip.rows {
            for col in 0..clip.cols {
                let value = clip.cell(frame, row, col);
                if value != 0 {
                    let (x, y) = (self.x(col), self.y(top + row));
                    self.glyph(value, x, y);
                }
            }
        }
    }
}

type Line = ((f32, f32), (f32, f32));

/// The strokes of the ramp's characters in a cell 8 wide and 12 tall, and their thickness.
/// A stroke from a point to itself is a dot.
fn strokes(index: usize) -> (&'static [Line], f32) {
    const DOT: &[Line] = &[((4.0, 8.8), (4.0, 8.8))];
    const COLON: &[Line] = &[((4.0, 4.8), (4.0, 4.8)), ((4.0, 8.8), (4.0, 8.8))];
    const MINUS: &[Line] = &[((1.8, 6.4), (6.2, 6.4))];
    const EQUALS: &[Line] = &[((1.4, 5.0), (6.6, 5.0)), ((1.4, 7.8), (6.6, 7.8))];
    const PLUS: &[Line] = &[((1.2, 6.4), (6.8, 6.4)), ((4.0, 3.4), (4.0, 9.4))];
    const STAR: &[Line] = &[((4.0, 2.8), (4.0, 8.4)), ((1.6, 4.2), (6.4, 7.0)), ((6.4, 4.2), (1.6, 7.0))];
    const HASH: &[Line] = &[((3.0, 2.2), (2.2, 9.8)), ((5.8, 2.2), (5.0, 9.8)), ((1.0, 4.6), (7.2, 4.6)), ((0.8, 7.6), (7.0, 7.6))];
    const PERCENT: &[Line] = &[
        ((6.8, 2.2), (1.2, 9.8)),
        ((1.2, 3.0), (3.0, 3.0)), ((3.0, 3.0), (3.0, 5.0)), ((3.0, 5.0), (1.2, 5.0)), ((1.2, 5.0), (1.2, 3.0)),
        ((5.0, 7.0), (6.8, 7.0)), ((6.8, 7.0), (6.8, 9.0)), ((6.8, 9.0), (5.0, 9.0)), ((5.0, 9.0), (5.0, 7.0)),
    ];
    const AT: &[Line] = &[
        ((5.8, 9.8), (2.4, 9.8)), ((2.4, 9.8), (0.9, 8.2)), ((0.9, 8.2), (0.9, 3.8)), ((0.9, 3.8), (2.4, 2.2)),
        ((2.4, 2.2), (5.6, 2.2)), ((5.6, 2.2), (7.1, 3.8)), ((7.1, 3.8), (7.1, 7.8)), ((7.1, 7.8), (4.0, 7.8)),
        ((4.0, 7.8), (3.0, 6.8)), ((3.0, 6.8), (3.0, 5.4)), ((3.0, 5.4), (4.0, 4.6)), ((4.0, 4.6), (5.3, 4.6)), ((5.3, 4.6), (5.3, 7.8)),
    ];
    match index {
        1 => (DOT, 2.0),
        2 => (COLON, 2.0),
        3 => (MINUS, 1.6),
        4 => (EQUALS, 1.5),
        5 => (PLUS, 1.6),
        6 => (STAR, 1.6),
        7 => (HASH, 1.1),
        8 => (PERCENT, 1.5),
        9 => (AT, 1.7),
        _ => (&[], 0.0),
    }
}

fn near(p: (f32, f32), line: Line, half: f32) -> bool {
    let ((ax, ay), (bx, by)) = line;
    let (dx, dy) = (bx - ax, by - ay);
    let long = dx * dx + dy * dy;
    let t = if long > 0.0 { (((p.0 - ax) * dx + (p.1 - ay) * dy) / long).clamp(0.0, 1.0) } else { 0.0 };
    (p.0 - ax - t * dx).hypot(p.1 - ay - t * dy) <= half
}

/// How much of each pixel of a `w` × `h` cell the character covers.
fn glyph(index: usize, w: usize, h: usize) -> Vec<u8> {
    let (lines, thick) = strokes(index);
    let samples = [0.125, 0.375, 0.625, 0.875];
    let mut out = vec![0; w * h];
    for (i, pixel) in out.iter_mut().enumerate() {
        let hit = samples.iter().flat_map(|sy| samples.iter().map(move |sx| (*sx, *sy))).filter(|(sx, sy)| {
            let p = (((i % w) as f32 + sx) / w as f32 * 8.0, ((i / w) as f32 + sy) / h as f32 * 12.0);
            lines.iter().any(|l| near(p, *l, thick / 2.0))
        });
        *pixel = (hit.count() * 255 / 16) as u8;
    }
    out
}

/// The name as a ready-made shape, `w` × `h` pixels, 255 inside the letters, centred.
fn name_mask(w: usize, h: usize) -> Vec<u8> {
    debug_assert_eq!(NAME, "Sol");
    // In units of the capital's height: the letters' left edge, top, width, height, and line.
    const S: [(f32, f32); 15] = [
        (0.95, 0.17), (0.77, 0.04), (0.50, 0.0), (0.23, 0.04), (0.07, 0.17), (0.08, 0.33), (0.24, 0.44), (0.50, 0.50),
        (0.76, 0.56), (0.93, 0.68), (0.93, 0.83), (0.76, 0.96), (0.50, 1.0), (0.23, 0.96), (0.04, 0.82),
    ];
    const THICK: f32 = 0.19;
    const S_W: f32 = 0.64;
    const O_W: f32 = 0.72;
    const GAP: f32 = 0.17;
    const O_TOP: f32 = 0.28;
    let total = S_W + GAP + O_W + GAP + THICK;
    let cap = (h as f32 * 0.6).min(w as f32 * 0.9 / total);
    let (left, top) = ((w as f32 - total * cap) / 2.0, (h as f32 - cap) / 2.0);
    let half = THICK * cap / 2.0;

    let mut lines: Vec<Line> = Vec::new();
    // The middle of each stroke stays half a line inside its letter's box.
    let s = |p: (f32, f32)| (left + half + p.0 * (S_W * cap - 2.0 * half), top + half + p.1 * (cap - 2.0 * half));
    lines.extend(S.windows(2).map(|p| (s(p[0]), s(p[1]))));
    let ox = left + (S_W + GAP + O_W / 2.0) * cap;
    let oy = top + (O_TOP + 1.0) / 2.0 * cap;
    let (rx, ry) = (O_W * cap / 2.0 - half, (1.0 - O_TOP) * cap / 2.0 - half);
    let ring = |i: usize| {
        let a = i as f32 / 32.0 * std::f32::consts::TAU;
        (ox + rx * a.cos(), oy + ry * a.sin())
    };
    lines.extend((0..32).map(|i| (ring(i), ring(i + 1))));
    let lx = left + (S_W + GAP + O_W + GAP) * cap + half;
    lines.push(((lx, top + half), (lx, top + cap - half)));

    (0..w * h).map(|i| {
        let p = ((i % w) as f32 + 0.5, (i / w) as f32 + 0.5);
        if lines.iter().any(|l| near(p, *l, half)) { 255 } else { 0 }
    }).collect()
}

/// Each cell's average coverage (0 to 255, rows `stride` apart) put onto the ramp.
fn cells_from_coverage(alpha: &[u8], stride: usize, cell_w: usize, cell_h: usize, cols: usize, rows: usize) -> Vec<u8> {
    let top = RAMP.len() - 1;
    (0..cols * rows).map(|i| {
        let (row, col) = (i / cols, i % cols);
        let mut sum = 0;
        for y in row * cell_h..(row + 1) * cell_h {
            let at = y * stride + col * cell_w;
            sum += alpha[at..at + cell_w].iter().map(|a| usize::from(*a)).sum::<usize>();
        }
        (sum * top / (cell_w * cell_h * 255)).min(top) as u8
    }).collect()
}

/// Every cell within `radius` of a cell that is not empty.
fn halo(cells: &[u8], cols: usize, rows: usize, radius: usize) -> Vec<bool> {
    (0..cols * rows).map(|i| {
        let (row, col) = (i / cols, i % cols);
        (row.saturating_sub(radius)..=(row + radius).min(rows - 1))
            .any(|r| (col.saturating_sub(radius)..=(col + radius).min(cols - 1)).any(|c| cells[r * cols + c] != 0))
    }).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::intro::eyes;

    fn picture(width: u32, height: u32) -> Frame {
        Frame { width, height, rgba: vec![0; (width * height * 4) as usize] }
    }

    fn lit(f: &Frame) -> usize {
        f.rgba.chunks_exact(4).filter(|p| p[0] > 100).count()
    }

    #[test]
    fn coverage_maps_onto_the_ramp_per_cell() {
        let alpha = [255, 255, 255, 0, 255, 255, 255, 0];
        assert_eq!(cells_from_coverage(&alpha, 4, 2, 2, 2, 1), [9, 4]);
    }

    #[test]
    fn the_halo_surrounds_letters_by_one_cell() {
        let mut cells = [0; 15];
        cells[7] = 9;
        let (no, yes) = (false, true);
        assert_eq!(halo(&cells, 5, 3, 1), [no, yes, yes, yes, no, no, yes, yes, yes, no, no, yes, yes, yes, no]);
    }

    #[test]
    fn rows_that_are_padded_are_stepped_over() {
        assert_eq!(cells_from_coverage(&[0, 255, 7, 7], 4, 1, 1, 2, 1), [0, 9]);
    }

    #[test]
    fn the_ramp_goes_from_empty_to_full() {
        let ink: Vec<u32> = (0..RAMP.len()).map(|i| glyph(i, 16, 24).iter().map(|v| u32::from(*v)).sum()).collect();
        assert_eq!(ink[0], 0);
        assert!(ink.windows(2).all(|p| p[0] < p[1]), "{ink:?}");
    }

    #[test]
    fn the_name_is_three_letters_in_the_middle() {
        let (w, h) = (960, 192);
        let mask = name_mask(w, h);
        let columns: Vec<bool> = (0..w).map(|x| (0..h).any(|y| mask[y * w + x] != 0)).collect();
        let letters = columns.windows(2).filter(|p| !p[0] && p[1]).count();
        assert_eq!(letters, 3);
        let (first, last) = (columns.iter().position(|c| *c).unwrap(), columns.iter().rposition(|c| *c).unwrap());
        assert!(first.abs_diff(w - 1 - last) <= 2, "not centred: {first} {last}");
        // A narrow place makes the letters smaller, never wider than it.
        assert!(name_mask(80, 192).chunks(80).all(|r| r[0] == 0 && r[79] == 0));
    }

    #[test]
    fn the_end_waits_for_the_clip_and_for_the_name() {
        let short = Clip { cols: 8, rows: 4, frames: 1, frame_ms: 100, cells: vec![9; 32] };
        assert_eq!(Player::new(short).ends_at(), 5_200);
        assert_eq!(Player::new(eyes::clip(120, 40)).ends_at(), 2_500 + 4_000 + 700);
    }

    #[test]
    fn characters_fly_in_then_play_then_the_name_stands_over_them() {
        let player = Player::new(eyes::clip(120, 164));
        let mut out = picture(360, 740);
        let mut at = |ms| {
            player.draw(ms, &mut out);
            out.clone()
        };
        let (start, landed, early, named) = (at(0), at(2_499), at(2_999), at(player.ends_at()));
        assert!(lit(&start) > 0 && start.rgba != landed.rgba);
        assert!(start.rgba.chunks_exact(4).all(|p| p[3] == 255 && p[0] >= BACK && p[0] == p[2]));
        assert!(lit(&early) > lit(&start) / 2);
        // The name's rows change when it forms; the rows far above do not get its outline.
        let rows = |f: &Frame, from: usize, to: usize| f.rgba[from * 360 * 4..to * 360 * 4].to_vec();
        assert!(rows(&early, 500, 560) != rows(&named, 500, 560));
    }

    #[test]
    fn a_small_preview_is_flat_greys_and_a_large_one_characters() {
        let clip = Clip { cols: 4, rows: 1, frames: 1, frame_ms: 100, cells: vec![0, 3, 6, 9] };
        let mut small = picture(4, 1);
        draw_frame(&clip, 7, &mut small);
        let greys: Vec<u8> = small.rgba.chunks_exact(4).map(|p| p[0]).collect();
        assert_eq!((greys[0], greys[3]), (BACK, INK));
        assert!(greys.windows(2).all(|p| p[0] < p[1]), "{greys:?}");
        let mut large = picture(32, 12);
        draw_frame(&clip, 0, &mut large);
        assert!(lit(&large) > 0 && lit(&large) < 32 * 12 / 2);
    }

    #[test]
    fn odd_sizes_do_not_break_it() {
        let player = Player::new(Clip { cols: 3, rows: 2, frames: 2, frame_ms: 1, cells: vec![9; 12] });
        for (w, h) in [(1, 1), (2, 500), (500, 2), (7, 11)] {
            for ms in [0, 2_600, 3_500, 9_999] {
                player.draw(ms, &mut picture(w, h));
            }
        }
        player.draw(0, &mut Frame { width: 4, height: 4, rgba: vec![0; 3] });
        player.draw(0, &mut picture(0, 0));
    }

    /// With SOL_PREVIEW set to a folder, writes moments of the welcome there as pictures to look at.
    #[test]
    fn preview() {
        let Some(dir) = std::env::var_os("SOL_PREVIEW") else { return };
        for (name, w, h) in [("phone", 720, 1480), ("desk", 1000, 640)] {
            let player = Player::new(eyes::clip(120, crate::intro::builder::rows_for(w, h, 120)));
            let mut out = picture(w, h);
            for ms in [800, 2_700, 3_600, 6_000] {
                player.draw(ms, &mut out);
                let file = std::fs::File::create(std::path::Path::new(&dir).join(format!("{name}-{ms}.png"))).unwrap();
                let mut enc = png::Encoder::new(file, w, h);
                enc.set_color(png::ColorType::Rgba);
                enc.write_header().unwrap().write_image_data(&out.rgba).unwrap();
            }
        }
    }
}
