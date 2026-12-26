//! The welcome everyone starts with: two eyes that open and look around. Drawn by arithmetic.
//!
//! All places are in screen widths: x runs 0..1 across, y runs 0..`aspect` down, where `aspect` is
//! height over width, so shapes stay round on every screen.

use crate::intro::clip::{Clip, MAX_CELLS};

pub const FRAMES: u16 = 40;
pub const FRAME_MS: u16 = 100;

const EYE_SPACING: f32 = 0.235; // eye centre from the middle
const EYE_HALF_WIDTH: f32 = 0.2;
const UPPER_LID: f32 = 0.118; // at its peak, fully open
const LOWER_LID: f32 = 0.085;
const IRIS: f32 = 0.08;
const PUPIL: f32 = 0.034;
const LOOK: f32 = 0.06; // how far the gaze moves sideways
/// Below this height (a wide window) the eyes are drawn smaller, so that the brows stay in view.
const TALL_ENOUGH: f32 = 0.6;

/// 40 frames of 100 ms. Slow: make it in `background`.
pub fn clip(cols: u16, rows: u16) -> Clip {
    let cols = cols.max(1);
    let most = (MAX_CELLS / usize::from(FRAMES) / usize::from(cols)).clamp(1, 0xFFFF) as u16;
    let rows = rows.clamp(1, most);
    let aspect = f32::from(rows) * 12.0 / (f32::from(cols) * 8.0);
    let small = (aspect / TALL_ENOUGH).min(1.0);
    let eye_y = aspect * 0.42;
    let mut cells = Vec::with_capacity(usize::from(FRAMES) * usize::from(rows) * usize::from(cols));
    for frame in 0..FRAMES {
        let (open, gaze, t) = (openness(frame), gaze(frame), f32::from(frame) / f32::from(FRAMES));
        for row in 0..rows {
            let y = (f32::from(row) + 0.5) / f32::from(rows) * aspect;
            for col in 0..cols {
                let x = (f32::from(col) + 0.5) / f32::from(cols);
                // The field drifts; the eyes sit in the middle of it.
                let mut value = 222.0 + 9.0 * noise(x * 9.0 + t * 0.8, y * 9.0 - t * 0.5);
                let (ex, ey) = (0.5 + (x - 0.5) / small, eye_y + (y - eye_y) / small);
                for side in [-1.0, 1.0] {
                    let cx = 0.5 + side * EYE_SPACING;
                    let u = (ex - cx) / EYE_HALF_WIDTH;
                    if u.abs() <= 1.25 {
                        value = eye(value, ex, ey - eye_y, u, cx, open, gaze);
                    }
                }
                cells.push(((value / 255.0 * 9.0).round() as i32).clamp(0, 9) as u8);
            }
        }
    }
    Clip { cols, rows, frames: FRAMES, frame_ms: FRAME_MS, cells }
}

/// 0 closed, 1 open: opens over the first frames, one blink in the middle.
fn openness(frame: u16) -> f32 {
    match frame {
        0..=2 => 0.0,
        3..=8 => ease(f32::from(frame - 3) / 6.0),
        20 => 0.55,
        21 => 0.08,
        22 => 0.45,
        23 => 0.85,
        _ => 1.0,
    }
}

/// Sideways gaze, -1..1: left, hold, back through the blink, right, then straight ahead.
fn gaze(frame: u16) -> f32 {
    let f = |from: u16, len: f32| ease(f32::from(frame - from) / len);
    match frame {
        0..=9 => 0.0,
        10..=14 => -f(10, 5.0),
        15..=19 => -1.0,
        20..=26 => -1.0 + 2.0 * f(20, 7.0),
        27..=30 => 1.0,
        31..=35 => 1.0 - f(31, 5.0),
        _ => 0.0,
    }
}

/// The brightness at one point of one eye; `dy` is down from the eye's centre line.
fn eye(field: f32, x: f32, dy: f32, u: f32, cx: f32, open: f32, gaze: f32) -> f32 {
    // Brow: a soft dark arc above.
    let brow = -0.185 + 0.05 * u * u;
    if u.abs() < 1.1 && (dy - brow).abs() < 0.018 * (1.1 - u.abs()) {
        return 85.0 + 30.0 * u.abs();
    }
    if u.abs() >= 1.0 {
        return field;
    }
    let shape = 1.0 - u * u;
    let upper = -UPPER_LID * open.max(0.02) * shape;
    let lower = LOWER_LID * open.max(0.02) * shape;
    let lid = 0.009 + 0.006 * shape;
    // Lashes: short dark strokes rising from the upper lid.
    let above = upper - dy;
    if above >= 0.0 && above <= 0.03 * shape && (u * 34.0).sin() > 0.45 {
        return 18.0;
    }
    if (dy - upper).abs() < lid {
        return 12.0;
    }
    if (dy - lower).abs() < lid * 0.6 {
        return 70.0;
    }
    if dy < upper || dy > lower {
        return field;
    }
    // Inside: iris, pupil and a catch-light, following the gaze.
    let dx = x - (cx + gaze * LOOK);
    let d = dx.hypot(dy);
    if (dx + 0.022).hypot(dy + 0.022) < 0.012 {
        return 255.0;
    }
    if d < PUPIL {
        return 0.0;
    }
    if d < IRIS {
        let ring = d / IRIS;
        let streaks = 0.5 + 0.5 * (dy.atan2(dx) * 14.0).cos();
        return if ring > 0.86 { 45.0 } else { 95.0 + 55.0 * streaks * ring };
    }
    // The white, a little shaded towards the lids.
    let depth = (dy - upper).min(lower - dy) / (lower - upper);
    205.0 + 50.0 * (depth * 3.0).min(1.0)
}

fn ease(p: f32) -> f32 {
    p * p * (3.0 - 2.0 * p)
}

/// Smooth value noise in -1..1.
fn noise(x: f32, y: f32) -> f32 {
    let (x0, y0) = (x.floor() as i32, y.floor() as i32);
    let (fx, fy) = (ease(x - x0 as f32), ease(y - y0 as f32));
    let corner = |i: i32, j: i32| {
        let h = i.wrapping_mul(374_761_393).wrapping_add(j.wrapping_mul(668_265_263)) as u32;
        let h = (h ^ (h >> 13)).wrapping_mul(1_274_126_177);
        ((h ^ (h >> 16)) & 0xFFFF) as f32 / 32767.5 - 1.0
    };
    let top = corner(x0, y0) + (corner(x0 + 1, y0) - corner(x0, y0)) * fx;
    let bottom = corner(x0, y0 + 1) + (corner(x0 + 1, y0 + 1) - corner(x0, y0 + 1)) * fx;
    top + (bottom - top) * fy
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::intro::builder::{rows_for, COLS};

    fn blank(c: &Clip, frame: u16) -> usize {
        (0..c.rows).map(|r| (0..c.cols).filter(|col| c.cell(frame, r, *col) == 0).count()).sum()
    }

    #[test]
    fn fills_the_whole_screen_edge_to_edge() {
        let rows = rows_for(1080, 2400, COLS);
        let c = clip(COLS, rows);
        assert_eq!((c.cols, c.rows, c.frames), (COLS, rows, FRAMES));
        c.check().unwrap();
        for frame in [0, FRAMES - 1] {
            for row in [0, rows - 1] {
                assert!((0..COLS).all(|col| c.cell(frame, row, col) != 0));
            }
        }
    }

    #[test]
    fn the_eyes_open_blink_and_settle() {
        let c = clip(COLS, rows_for(1080, 2400, COLS));
        assert!(blank(&c, 15) > blank(&c, 0), "open eyes show dark pupils");
        assert!(blank(&c, 21) < blank(&c, 15), "a blink hides them");
        assert_eq!((gaze(FRAMES - 1), openness(FRAMES - 1)), (0.0, 1.0));
        assert_eq!((openness(0), gaze(17), gaze(28)), (0.0, -1.0, 1.0));
    }

    #[test]
    fn scales_to_other_screens_wide_ones_too() {
        for (w, h) in [(720, 1600), (1440, 3200), (1080, 1920), (1920, 1080), (1000, 640), (3000, 600)] {
            let rows = rows_for(w, h, COLS);
            let c = clip(COLS, rows);
            assert_eq!(c.rows, rows);
            assert!(blank(&c, 15) > 0, "no pupils at {w}x{h}");
        }
        clip(0, 0).check().unwrap();
        clip(COLS, u16::MAX).check().unwrap();
    }
}
