//! Hides how long a message is: every envelope is filled up to a multiple of 256 bytes.

use zeroize::Zeroizing;

use crate::api::{Fault, Result};

pub const BLOCK: usize = 256;
const VERSION: u8 = 1;
const HEADER: usize = 5;

fn size(len: usize) -> usize {
    (len + HEADER).div_ceil(BLOCK) * BLOCK
}

/// Version 1 (1 byte), length (4, big-endian), the bytes, zeros. Empty gives 256, 252 bytes give 512.
pub fn pad(plain: &[u8]) -> Zeroizing<Vec<u8>> {
    let len = u32::try_from(plain.len()).expect("a message is far below 4 GiB");
    let mut out = Zeroizing::new(vec![0; size(plain.len())]);
    out[0] = VERSION;
    out[1..HEADER].copy_from_slice(&len.to_be_bytes());
    out[HEADER..HEADER + plain.len()].copy_from_slice(plain);
    out
}

/// `Fault::Damaged` for another version, a wrong length or any filling byte that is not zero.
pub fn unpad(padded: &[u8]) -> Result<Vec<u8>> {
    let [VERSION, a, b, c, d, rest @ ..] = padded else { return Err(Fault::Damaged) };
    let len = u32::from_be_bytes([*a, *b, *c, *d]) as usize;
    if len > rest.len() || size(len) != padded.len() || rest[len..].iter().any(|&x| x != 0) {
        return Err(Fault::Damaged);
    }
    Ok(rest[..len].to_vec())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_size_comes_back_and_fills_whole_blocks() {
        for (len, padded) in [(0, 256), (1, 256), (250, 256), (251, 256), (252, 512), (1000, 1024)] {
            let plain = vec![9; len];
            let out = pad(&plain);
            assert_eq!(out.len(), padded, "{len}");
            assert_eq!(unpad(&out).unwrap(), plain);
        }
    }

    #[test]
    fn a_wrong_frame_is_refused() {
        let good = pad(b"hi").to_vec();
        let with = |i: usize, v: u8| {
            let mut x = good.clone();
            x[i] = v;
            x
        };
        for bad in [vec![], vec![1, 0, 0, 0], with(0, 2), with(1, 0xff), with(4, 252), with(255, 1), with(7, 1), good[..255].to_vec(), [good.clone(), vec![0; 256]].concat()] {
            assert_eq!(unpad(&bad), Err(Fault::Damaged), "{} bytes", bad.len());
        }
    }
}
