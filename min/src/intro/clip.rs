//! A clip made of characters, and its file.

use std::io::{Read, Write};
use std::path::{Path, PathBuf};

use flate2::read::GzDecoder;
use flate2::write::GzEncoder;
use flate2::Compression;

use crate::api::{Fault, Result, Sealer};

/// From dark to bright; index 0 is empty.
pub const RAMP: &str = " .:-=+*#%@";
/// Most cells in a clip. Unpacking stops there, whatever the file says.
pub const MAX_CELLS: usize = 4_000_000;

const MAGIC: &[u8; 4] = b"SOL1";
const HEADER: usize = 12;
const FILE: &str = "w.bin";
const PURPOSE: &str = "sol-welcome-v1";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Clip {
    pub cols: u16,
    pub rows: u16,
    pub frames: u16,
    pub frame_ms: u16,
    /// frames × rows × cols values of 0 to 9.
    pub cells: Vec<u8>,
}

impl Clip {
    /// Whether the sizes fit the cells and every cell is on the ramp.
    pub fn check(&self) -> Result<()> {
        let count = usize::from(self.cols) * usize::from(self.rows);
        let count = count.checked_mul(usize::from(self.frames));
        let whole = self.cols > 0 && self.rows > 0 && self.frames > 0 && self.frame_ms > 0;
        if whole && count == Some(self.cells.len()) && self.cells.len() <= MAX_CELLS && self.cells.iter().all(|c| usize::from(*c) < RAMP.len()) {
            Ok(())
        } else {
            Err(Fault::Damaged)
        }
    }

    /// Packed: `SOL1`, four big-endian numbers (cols, rows, frames, ms per frame), the cells; all gzip.
    pub fn encode(&self) -> Vec<u8> {
        let mut out = GzEncoder::new(Vec::new(), Compression::default());
        let mut head = MAGIC.to_vec();
        for n in [self.cols, self.rows, self.frames, self.frame_ms] {
            head.extend_from_slice(&n.to_be_bytes());
        }
        // Writing into memory does not fail.
        let _ = out.write_all(&head).and_then(|()| out.write_all(&self.cells));
        out.finish().unwrap_or_default()
    }

    pub fn parse(file: &[u8]) -> Result<Self> {
        let mut raw = Vec::new();
        GzDecoder::new(file).take((HEADER + MAX_CELLS + 1) as u64).read_to_end(&mut raw).map_err(|_| Fault::Damaged)?;
        if raw.len() < HEADER || &raw[..4] != MAGIC {
            return Err(Fault::Damaged);
        }
        let n = |i: usize| u16::from_be_bytes([raw[i], raw[i + 1]]);
        let clip = Clip { cols: n(4), rows: n(6), frames: n(8), frame_ms: n(10), cells: raw[HEADER..].to_vec() };
        clip.check()?;
        Ok(clip)
    }

    pub fn cell(&self, frame: u16, row: u16, col: u16) -> u8 {
        self.cells[(usize::from(frame) * usize::from(self.rows) + usize::from(row)) * usize::from(self.cols) + usize::from(col)]
    }

    /// A copy without the cells for which `masked(row, col)` is true, in every frame.
    pub fn cleared(&self, masked: impl Fn(u16, u16) -> bool) -> Self {
        let mut copy = self.clone();
        let (cols, size) = (usize::from(self.cols), usize::from(self.cols) * usize::from(self.rows));
        for row in 0..self.rows {
            for col in 0..self.cols {
                if !masked(row, col) {
                    continue;
                }
                for frame in 0..usize::from(self.frames) {
                    copy.cells[frame * size + usize::from(row) * cols + usize::from(col)] = 0;
                }
            }
        }
        copy
    }
}

fn file(folder: &Path) -> PathBuf {
    folder.join(FILE)
}

/// The person's own clip, sealed in `w.bin`. `None` when there is none or it does not open.
pub fn load(folder: &Path, sealer: &dyn Sealer) -> Option<Clip> {
    let mut sealed = Vec::new();
    // Packed cells never grow much beyond their own size; a bigger file is not one of ours.
    std::fs::File::open(file(folder)).ok()?.take(2 * MAX_CELLS as u64).read_to_end(&mut sealed).ok()?;
    Clip::parse(&sealer.open(PURPOSE, &sealed).ok()?).ok()
}

pub fn save(folder: &Path, sealer: &dyn Sealer, clip: &Clip) -> Result<()> {
    clip.check()?;
    let sealed = sealer.seal(PURPOSE, &clip.encode())?;
    crate::files::write(&file(folder), &sealed).map_err(|e| Fault::Other(format!("Could not save: {e}.")))
}

/// Whether there is an own clip.
pub fn has_own(folder: &Path) -> bool {
    file(folder).exists()
}

/// Back to the eyes.
pub fn reset(folder: &Path) -> Result<()> {
    match std::fs::remove_file(file(folder)) {
        Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(Fault::Other(format!("Could not remove it: {e}."))),
        _ => Ok(()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::MemorySealer;

    fn packed(cols: u16, rows: u16, frames: u16, cells: &[u8], magic: &[u8]) -> Vec<u8> {
        let mut raw = magic.to_vec();
        for n in [cols, rows, frames, 100] {
            raw.extend_from_slice(&n.to_be_bytes());
        }
        raw.extend_from_slice(cells);
        let mut out = GzEncoder::new(Vec::new(), Compression::default());
        out.write_all(&raw).unwrap();
        out.finish().unwrap()
    }

    fn row(c: &Clip, frame: u16, row: u16) -> String {
        (0..c.cols).map(|col| RAMP.as_bytes()[usize::from(c.cell(frame, row, col))] as char).collect()
    }

    #[test]
    fn decodes_cells_and_rows() {
        let c = Clip::parse(&packed(3, 2, 2, &[0, 1, 9, 2, 3, 4, 1, 2, 9, 3, 4, 5], MAGIC)).unwrap();
        assert_eq!((c.cols, c.rows, c.frames, c.frame_ms), (3, 2, 2, 100));
        assert_eq!(c.cell(0, 0, 2), 9);
        assert_eq!((row(&c, 0, 0), row(&c, 0, 1), row(&c, 1, 1)), (" .@".into(), ":-=".into(), "-=+".into()));
        assert_eq!(Clip::parse(&c.encode()), Ok(c));
    }

    #[test]
    fn rejects_bad_magic_size_cells_and_bombs() {
        for bad in [
            packed(1, 1, 1, &[0], b"NOPE"),
            packed(2, 1, 1, &[0], MAGIC),
            packed(1, 1, 1, &[10], MAGIC),
            packed(0, 1, 1, &[], MAGIC),
            packed(1, 1, 1, &vec![0; MAX_CELLS + 100], MAGIC),
            packed(65535, 65535, 65535, &[0], MAGIC),
            b"not gzip".to_vec(),
            Vec::new(),
        ] {
            assert_eq!(Clip::parse(&bad), Err(Fault::Damaged));
        }
    }

    #[test]
    fn clearing_blanks_the_mask_in_every_frame() {
        let c = Clip { cols: 2, rows: 3, frames: 2, frame_ms: 100, cells: vec![9; 12] };
        let cleared = c.cleared(|r, col| r == 1 && col == 1);
        for f in 0..2 {
            assert_eq!([row(&cleared, f, 0), row(&cleared, f, 1), row(&cleared, f, 2)], ["@@", "@ ", "@@"]);
        }
        assert_eq!(row(&c, 0, 1), "@@");
    }

    #[test]
    fn an_own_clip_is_kept_sealed_and_a_damaged_one_is_passed_over() {
        let dir = crate::files::test_folder("clip");
        let sealer = MemorySealer::default();
        assert_eq!((load(&dir, &sealer), has_own(&dir)), (None, false));
        reset(&dir).unwrap();
        let c = Clip { cols: 2, rows: 1, frames: 1, frame_ms: 100, cells: vec![3, 7] };
        save(&dir, &sealer, &c).unwrap();
        assert!(has_own(&dir));
        assert_eq!(load(&dir, &sealer), Some(c));
        std::fs::write(file(&dir), b"changed").unwrap();
        assert_eq!((load(&dir, &sealer), has_own(&dir)), (None, true));
        reset(&dir).unwrap();
        assert!(!has_own(&dir));
        std::fs::remove_dir_all(dir).unwrap();
    }
}
