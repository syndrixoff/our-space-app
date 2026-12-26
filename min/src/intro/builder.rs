//! Turns pictures into a clip of characters.

#[cfg(test)]
use crate::api::Frame;
use crate::api::{Fault, Result};
use crate::intro::clip::{Clip, MAX_CELLS, RAMP};

pub const COLS: u16 = 120;
/// Width of a character cell to its height.
pub const CELL: (u16, u16) = (8, 12);
/// Longest side a chosen picture is brought down to: enough for every character.
const WORK_SIZE: u32 = 720;
/// Most pixels in a picture that is read at all.
const MAX_PIXELS: u64 = 40_000_000;
// Around the pictures their edges carry on for this many cells, fading into the background.
const BLEND: i32 = 6;
// The background is the brighter end of the picture's border.
const BACKGROUND_PERCENTILE: f32 = 75.0;

/// Grey values, row by row.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Grey {
    pub width: u32,
    pub height: u32,
    pub pixels: Vec<u8>,
}

/// Brightness as the eye sees it (BT.601).
fn luma(r: u8, g: u8, b: u8) -> u8 {
    ((u32::from(r) * 299 + u32::from(g) * 587 + u32::from(b) * 114 + 500) / 1000) as u8
}

impl Grey {
    #[cfg(test)]
    pub fn of(frame: &Frame) -> Self {
        let pixels = frame.rgba.chunks_exact(4).map(|p| luma(p[0], p[1], p[2])).collect();
        Grey { width: frame.width, height: frame.height, pixels }
    }

    /// A PNG or JPEG file, made small enough to work with. Clear parts count as black.
    pub fn from_file(bytes: &[u8]) -> Result<Self> {
        if bytes.starts_with(&[0xff, 0xd8]) {
            let f = crate::media::photo::open(bytes)?;
            let pixels = f.rgba.chunks_exact(4).map(|p| luma(p[0], p[1], p[2])).collect();
            return Ok(Grey { width: f.width, height: f.height, pixels }.within(WORK_SIZE));
        }
        let bad = |_| Fault::Other("This is not a PNG or JPEG picture that can be read.".into());
        let mut decoder = png::Decoder::new(std::io::Cursor::new(bytes));
        decoder.set_transformations(png::Transformations::normalize_to_color8() | png::Transformations::ALPHA);
        let mut reader = decoder.read_info().map_err(bad)?;
        let (width, height) = (reader.info().width, reader.info().height);
        let fits = width > 0 && height > 0 && u64::from(width) * u64::from(height) <= MAX_PIXELS;
        let size = reader.output_buffer_size().filter(|_| fits).ok_or_else(|| Fault::Other("This picture is too large.".into()))?;
        let mut buf = vec![0; size];
        let info = reader.next_frame(&mut buf).map_err(bad)?;
        buf.truncate(info.buffer_size());
        let with_alpha = |v: u8, a: u8| (u32::from(v) * u32::from(a) / 255) as u8;
        let pixels: Vec<u8> = match info.color_type {
            png::ColorType::Rgba => buf.chunks_exact(4).map(|p| with_alpha(luma(p[0], p[1], p[2]), p[3])).collect(),
            png::ColorType::GrayscaleAlpha => buf.chunks_exact(2).map(|p| with_alpha(p[0], p[1])).collect(),
            _ => return Err(Fault::Other("This kind of PNG picture cannot be read.".into())),
        };
        Ok(Grey { width: info.width, height: info.height, pixels }.within(WORK_SIZE))
    }

    /// The same picture with its longer side at most `most`.
    fn within(self, most: u32) -> Self {
        let long = self.width.max(self.height);
        if long <= most {
            return self;
        }
        let scaled = |side: u32| (u64::from(side) * u64::from(most) / u64::from(long)).max(1) as u32;
        let (width, height) = (scaled(self.width), scaled(self.height));
        let xs = cell_bounds(0, self.width as usize, width as usize);
        let ys = cell_bounds(0, self.height as usize, height as usize);
        let pixels = ys.iter().flat_map(|y| xs.iter().map(|x| average(&self, *x, *y).round() as u8)).collect();
        Grey { width, height, pixels }
    }

    /// Quarter turns clockwise; negative ones turn back.
    pub fn turned(&self, quarters: i32) -> Self {
        let (w, h) = (self.width as usize, self.height as usize);
        let p = &self.pixels;
        let count = p.len();
        let (width, height, pixels) = match quarters.rem_euclid(4) {
            0 => (self.width, self.height, p.clone()),
            1 => (self.height, self.width, (0..count).map(|i| p[(h - 1 - i % h) * w + i / h]).collect()),
            2 => (self.width, self.height, p.iter().rev().copied().collect()),
            _ => (self.height, self.width, (0..count).map(|i| p[(i % h) * w + (w - 1 - i / h)]).collect()),
        };
        Grey { width, height, pixels }
    }
}

/// Rows for a picture of this shape at `cols` columns; at least 1.
pub fn rows_for(width: u32, height: u32, cols: u16) -> u16 {
    let rows = f32::from(cols) * height as f32 / width.max(1) as f32 * f32::from(CELL.0) / f32::from(CELL.1);
    (rows.round() as u32).clamp(1, 0xFFFF) as u16
}

/// The largest grid inside `cols` × `rows` that shows the whole picture.
fn fit_grid(width: u32, height: u32, cols: u16, rows: u16) -> (u16, u16) {
    let per_col = height as f32 / width as f32 * f32::from(CELL.0) / f32::from(CELL.1);
    let at_full_width = ((f32::from(cols) * per_col).round() as u32).max(1);
    if at_full_width <= u32::from(rows) {
        return (cols, at_full_width as u16);
    }
    (((f32::from(rows) / per_col).round() as u32).clamp(1, u32::from(cols)) as u16, rows)
}

/// The frames' common size; an error for none, broken ones or unlike ones.
fn check_frames(frames: &[Grey], cols: u16, rows: u16, frame_ms: u16) -> Result<(u32, u32)> {
    let fail = |words: &str| Err(Fault::Other(words.into()));
    let Some(first) = frames.first() else { return fail("There are no pictures.") };
    let size = (first.width, first.height);
    if size.0 == 0 || size.1 == 0 || frames.iter().any(|f| (f.width, f.height) != size || f.pixels.len() as u64 != u64::from(size.0) * u64::from(size.1)) {
        return fail("The pictures must all have the same size.");
    }
    let cells = u64::from(cols) * u64::from(rows) * frames.len() as u64;
    if cells == 0 || cells > MAX_CELLS as u64 || frames.len() > 0xFFFF || frame_ms == 0 {
        return fail("That is too many pictures for one clip.");
    }
    Ok(size)
}

/// Start and end pixel of each of `count` cells across `length` pixels; each gets at least one.
fn cell_bounds(origin: usize, length: usize, count: usize) -> Vec<(usize, usize)> {
    (0..count).map(|i| {
        let start = (origin + i * length / count).min(origin + length - 1);
        (start, (start + 1).max(origin + (i + 1) * length / count))
    }).collect()
}

fn average(frame: &Grey, x: (usize, usize), y: (usize, usize)) -> f32 {
    let mut sum = 0u64;
    for row in y.0..y.1 {
        let at = row * frame.width as usize;
        sum += frame.pixels[at + x.0..at + x.1].iter().map(|p| u64::from(*p)).sum::<u64>();
    }
    sum as f32 / ((x.1 - x.0) * (y.1 - y.0)) as f32
}

/// The average brightness of each cell over the middle of each frame, cut to the grid's shape.
fn cell_levels(frames: &[Grey], cols: u16, rows: u16) -> Vec<f32> {
    let (width, height) = (frames[0].width as usize, frames[0].height as usize);
    let shape = f32::from(rows) * f32::from(CELL.1) / (f32::from(cols) * f32::from(CELL.0));
    let (crop_w, crop_h) = if height as f32 / width as f32 > shape {
        (width, ((width as f32 * shape).round() as usize).clamp(1, height))
    } else {
        (((height as f32 / shape).round() as usize).clamp(1, width), height)
    };
    let xs = cell_bounds((width - crop_w) / 2, crop_w, cols.into());
    let ys = cell_bounds((height - crop_h) / 2, crop_h, rows.into());
    let mut levels = Vec::with_capacity(frames.len() * xs.len() * ys.len());
    for frame in frames {
        for y in &ys {
            levels.extend(xs.iter().map(|x| average(frame, *x, *y)));
        }
    }
    levels
}

/// Percentile of values of 0 to 255, by counting them.
fn percentile(values: impl ExactSizeIterator<Item = f32>, percent: f32) -> f32 {
    let target = percent / 100.0 * (values.len() as f32 - 1.0);
    let mut counts = [0usize; 256];
    values.for_each(|v| counts[(v as usize).min(255)] += 1);
    let mut seen = 0;
    for (level, n) in counts.iter().enumerate() {
        seen += n;
        if seen as f32 > target {
            return level as f32;
        }
    }
    255.0
}

/// One contrast range for the whole clip (5th to 95th percentile of `from`), then onto the ramp.
fn quantize(levels: &[f32], from: &[f32]) -> Vec<u8> {
    let low = percentile(from.iter().copied(), 5.0);
    let high = percentile(from.iter().copied(), 95.0).max(low + 1.0);
    let top = (RAMP.len() - 1) as f32;
    levels.iter().map(|v| (((v - low) / (high - low)).clamp(0.0, 1.0) * top) as u8).collect()
}

#[cfg(test)]
/// A clip of exactly `cols` × `rows`, cutting each frame down to its middle if the shape differs.
pub fn build(frames: &[Grey], cols: u16, rows: u16, frame_ms: u16) -> Result<Clip> {
    check_frames(frames, cols, rows, frame_ms)?;
    let levels = cell_levels(frames, cols, rows);
    Ok(Clip { cols, rows, frames: frames.len() as u16, frame_ms, cells: quantize(&levels, &levels) })
}

/// The whole picture in the middle, the rest filled with its own edge brightness. An error for no
/// frames or frames of different sizes.
pub fn full_screen(frames: &[Grey], cols: u16, rows: u16, frame_ms: u16) -> Result<Clip> {
    let (width, height) = check_frames(frames, cols, rows, frame_ms)?;
    let (fit_cols, fit_rows) = fit_grid(width, height, cols, rows);
    let inner = cell_levels(frames, fit_cols, fit_rows);
    let (fc, fr) = (usize::from(fit_cols), usize::from(fit_rows));
    let size = fc * fr;

    // Where the background shows: every cell along the edges of each frame.
    let mut border = Vec::new();
    for f in 0..frames.len() {
        let base = f * size;
        for col in 0..fc {
            border.extend([inner[base + col], inner[base + (fr - 1) * fc + col]]);
        }
        for row in 1..fr.saturating_sub(1) {
            border.extend([inner[base + row * fc], inner[base + row * fc + fc - 1]]);
        }
    }
    let background = percentile(border.iter().copied(), BACKGROUND_PERCENTILE);
    // Each edge's own brightness over the clip; what is darker than the background gives way to it.
    let edge = |count: usize, cell: &dyn Fn(usize) -> usize| -> Vec<f32> {
        (0..count).map(|i| background.max((0..frames.len()).map(|f| inner[f * size + cell(i)]).sum::<f32>() / frames.len() as f32)).collect()
    };
    let top_fill = edge(fc, &|c| c);
    let bottom_fill = edge(fc, &|c| (fr - 1) * fc + c);
    let left_fill = edge(fr, &|r| r * fc);
    let right_fill = edge(fr, &|r| r * fc + fc - 1);

    let (rows_i, cols_i, fr_i, fc_i) = (i32::from(rows), i32::from(cols), i32::from(fit_rows), i32::from(fit_cols));
    let (top, left) = ((rows_i - fr_i) / 2, (cols_i - fc_i) / 2);
    let mut levels = Vec::with_capacity(frames.len() * usize::from(cols) * usize::from(rows));
    for f in 0..frames.len() {
        let at = |row: i32, col: i32| inner[f * size + row as usize * fc + col as usize];
        for row in 0..rows_i {
            for col in 0..cols_i {
                let (r, c) = (row - top, col - left);
                let (edge_row, edge_col) = (r.clamp(0, fr_i - 1), c.clamp(0, fc_i - 1));
                let (rows_away, cols_away) = ((r - edge_row).abs(), (c - edge_col).abs());
                let away = rows_away.max(cols_away);
                let flat = rows_away >= cols_away;
                let fill = match (flat, r < 0, c < 0) {
                    (true, true, _) => top_fill[edge_col as usize],
                    (true, false, _) => bottom_fill[edge_col as usize],
                    (false, _, true) => left_fill[edge_row as usize],
                    (false, _, false) => right_fill[edge_row as usize],
                };
                levels.push(if away == 0 {
                    at(r, c)
                } else if away > BLEND {
                    fill
                } else {
                    // The nearest edge of the picture, blurred along it, fading to the background.
                    let radius = away / 2;
                    let (mid, last) = if flat { (edge_col, fc_i - 1) } else { (edge_row, fr_i - 1) };
                    let span = (mid - radius).max(0)..=(mid + radius).min(last);
                    let count = span.clone().count() as f32;
                    let sum: f32 = span.map(|i| if flat { at(edge_row, i) } else { at(i, edge_col) }).sum();
                    fill + (sum / count - fill) * (BLEND - away) as f32 / BLEND as f32
                });
            }
        }
    }
    // Contrast from the pictures alone; the filled page follows the same mapping.
    Ok(Clip { cols, rows, frames: frames.len() as u16, frame_ms, cells: quantize(&levels, &inner) })
}

#[cfg(test)]
mod tests {
    use super::*;

    const BRIGHT: u8 = 9;

    fn frame(width: u32, height: u32, value: impl Fn(u32, u32) -> u32) -> Grey {
        Grey { width, height, pixels: (0..width * height).map(|i| value(i % width, i / width) as u8).collect() }
    }

    #[test]
    fn the_grid_covers_a_phone_screen() {
        assert_eq!(rows_for(1080, 2400, COLS), 178);
        assert_eq!(rows_for(1200, 900, COLS), 60);
        assert_eq!(rows_for(5000, 1, COLS), 1);
        assert_eq!(rows_for(0, 0, COLS), 1);
    }

    #[test]
    fn the_fitted_grid_shows_the_whole_frame() {
        assert_eq!(fit_grid(848, 480, 120, 178), (120, 45));
        assert_eq!(fit_grid(1080, 1920, 120, 178), (120, 142));
        assert_eq!(fit_grid(100, 500, 120, 178), (53, 178));
    }

    #[test]
    fn full_screen_keeps_the_whole_picture_and_fills_with_its_background() {
        let wide = frame(848, 480, |x, _| if x < 424 { 0 } else { 255 });
        let c = full_screen(&[wide], 120, 178, 100).unwrap();
        assert_eq!((c.cols, c.rows), (120, 178));
        assert_eq!((c.cell(0, 89, 0), c.cell(0, 89, 119)), (0, BRIGHT));
        for row in [0, 177] {
            for col in [0, 59, 119] {
                assert_eq!(c.cell(0, row, col), BRIGHT, "{row},{col}");
            }
        }
        assert!((1..BRIGHT).contains(&c.cell(0, 65, 0)), "no hard line");
    }

    #[test]
    fn full_screen_fills_the_sides_of_tall_pictures() {
        let tall = frame(100, 500, |_, y| if y < 250 { 0 } else { 255 });
        let c = full_screen(&[tall], 120, 178, 100).unwrap();
        assert_eq!((c.cell(0, 10, 60), c.cell(0, 10, 0), c.cell(0, 170, 119)), (0, BRIGHT, BRIGHT));
    }

    #[test]
    fn wide_and_tall_pictures_are_cut_to_the_middle() {
        let band = |v: u32| match v {
            100..=149 => 0,
            150..=199 => 255,
            _ => 128,
        };
        let wide = build(&[frame(300, 100, |x, _| band(x))], 12, 8, 100).unwrap();
        assert!(wide.cells.iter().all(|c| *c == 0 || *c == BRIGHT));
        assert_eq!((wide.cell(0, 0, 0), wide.cell(0, 7, 11)), (0, BRIGHT));
        let tall = build(&[frame(100, 300, |_, y| band(y))], 12, 8, 100).unwrap();
        assert!(tall.cells.iter().all(|c| *c == 0 || *c == BRIGHT));
    }

    #[test]
    fn small_pictures_still_fill_every_cell() {
        let c = build(&[frame(4, 4, |x, y| (x + y) * 30)], 10, 15, 100).unwrap();
        assert_eq!(c.cells.len(), 150);
        assert!(c.cells.iter().any(|v| *v != c.cells[0]));
    }

    #[test]
    fn turning_moves_the_corners() {
        let image = Grey { width: 3, height: 2, pixels: vec![0, 1, 2, 3, 4, 5] };
        let clockwise = image.turned(1);
        assert_eq!((clockwise.width, clockwise.height, clockwise.pixels), (2, 3, vec![3, 0, 4, 1, 5, 2]));
        assert_eq!(image.turned(2).pixels, [5, 4, 3, 2, 1, 0]);
        assert_eq!(image.turned(-1).pixels, [2, 5, 1, 4, 0, 3]);
        assert_eq!(image.turned(4), image);
    }

    #[test]
    fn built_clips_survive_packing() {
        let frames = [frame(64, 96, |x, y| (x * 4 + y) % 256), frame(64, 96, |x, _| x * 3)];
        let c = build(&frames, 20, 20, 100).unwrap();
        assert_eq!(Clip::parse(&c.encode()), Ok(c));
    }

    #[test]
    fn empty_unlike_or_too_many_frames_are_refused() {
        let a = frame(10, 10, |_, _| 0);
        let b = frame(12, 10, |_, _| 0);
        assert!(build(&[], 10, 10, 100).is_err());
        assert!(build(&[a.clone(), b], 10, 10, 100).is_err());
        assert!(full_screen(&[], 10, 10, 100).is_err());
        assert!(build(&[a.clone()], 0, 10, 100).is_err());
        assert!(full_screen(&vec![a; 200], 200, 200, 100).is_err());
    }

    #[test]
    fn grey_of_a_picture_and_of_a_png() {
        let colours = Frame { width: 4, height: 1, rgba: vec![255, 0, 0, 255, 0, 255, 0, 255, 0, 0, 255, 255, 255, 255, 255, 255] };
        assert_eq!(Grey::of(&colours).pixels, [76, 150, 29, 255]);

        let png = |w: u32, h: u32, rgba: &[u8]| {
            let mut out = Vec::new();
            let mut enc = png::Encoder::new(&mut out, w, h);
            enc.set_color(png::ColorType::Rgba);
            enc.write_header().unwrap().write_image_data(rgba).unwrap();
            out
        };
        assert_eq!(Grey::from_file(&png(4, 1, &colours.rgba)).unwrap().pixels, [76, 150, 29, 255]);
        assert_eq!(Grey::from_file(&png(1, 1, &[255, 255, 255, 0])).unwrap().pixels, [0]);
        let big = Grey::from_file(&png(1440, 360, &vec![255; 1440 * 360 * 4])).unwrap();
        assert_eq!((big.width, big.height, big.pixels.len()), (720, 180, 720 * 180));
        assert!(Grey::from_file(b"GIF89a").is_err());
        assert!(Grey::from_file(&png(4, 1, &colours.rgba)[..20]).is_err());
    }
}
