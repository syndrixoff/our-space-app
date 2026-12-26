//! Reads the files in a zip archive.

use std::io::Read;

use flate2::read::DeflateDecoder;

use crate::api::{Fault, Result};

/// Most bytes one file may unpack to.
pub const LIMIT: usize = 64 << 20;
/// Most bytes all chosen files may unpack to together, so that a made-up archive cannot fill the memory.
const ALL_LIMIT: usize = 8 * LIMIT;

/// Little-endian number of `n` bytes at `at`.
fn number(b: &[u8], at: usize, n: usize) -> Result<u64> {
    let part = at.checked_add(n).and_then(|end| b.get(at..end)).ok_or(Fault::Damaged)?;
    Ok(part.iter().rev().fold(0, |a, &x| a << 8 | u64::from(x)))
}

fn place(b: &[u8], at: usize, n: usize) -> Result<usize> {
    usize::try_from(number(b, at, n)?).map_err(|_| Fault::Damaged)
}

/// Number of entries and start of the table of contents.
fn contents(a: &[u8]) -> Result<(usize, usize)> {
    // The end record has 22 bytes and may have a comment of up to 65535 behind it.
    let end = (a.len().saturating_sub(22 + 0xFFFF)..=a.len().checked_sub(22).ok_or(Fault::Damaged)?)
        .rev()
        .find(|&i| a[i..].starts_with(b"PK\x05\x06"))
        .ok_or(Fault::Damaged)?;
    let (count, start) = (place(a, end + 10, 2)?, place(a, end + 16, 4)?);
    // Very large archives keep the true numbers in a second end record (zip64).
    match end.checked_sub(20) {
        Some(at) if a[at..].starts_with(b"PK\x06\x07") => {
            let big = place(a, at + 8, 8)?;
            if !a.get(big..).is_some_and(|r| r.starts_with(b"PK\x06\x06")) {
                return Err(Fault::Damaged);
            }
            Ok((place(a, big + 32, 8)?, place(a, big + 48, 8)?))
        }
        _ => Ok((count, start)),
    }
}

/// Gives each file whose name `wanted` accepts, with `/` in names. `Fault::Damaged` for a broken
/// archive or a file over the limit; unpacking stops at the limit.
pub fn read(archive: &[u8], wanted: &dyn Fn(&str) -> bool) -> Result<Vec<(String, Vec<u8>)>> {
    let a = archive;
    let (count, mut at) = contents(a)?;
    let mut found = vec![];
    let mut total = 0;
    for _ in 0..count {
        if !a.get(at..).is_some_and(|r| r.starts_with(b"PK\x01\x02")) {
            return Err(Fault::Damaged);
        }
        let (flags, method) = (number(a, at + 8, 2)?, number(a, at + 10, 2)?);
        let crc = number(a, at + 16, 4)? as u32;
        let (mut packed, size) = (place(a, at + 20, 4)?, place(a, at + 24, 4)?);
        let (name_len, extra_len, note_len) = (place(a, at + 28, 2)?, place(a, at + 30, 2)?, place(a, at + 32, 2)?);
        let mut local = place(a, at + 42, 4)?;
        let name = a.get(at + 46..at + 46 + name_len).ok_or(Fault::Damaged)?;
        let name = String::from_utf8_lossy(name).replace('\\', "/");
        let extra = at + 46 + name_len;
        at = extra + extra_len + note_len;
        if name.ends_with('/') || !wanted(&name) {
            continue;
        }

        // Numbers that do not fit in four bytes stand in the extra field, in this order.
        let mut big = size;
        let mut e = extra;
        while e + 4 <= extra + extra_len {
            let (id, len) = (number(a, e, 2)?, place(a, e + 2, 2)?);
            if id == 1 {
                let mut p = e + 4;
                for value in [&mut big, &mut packed, &mut local] {
                    if *value == 0xFFFF_FFFF {
                        *value = place(a, p, 8)?;
                        p += 8;
                    }
                }
            }
            e += 4 + len;
        }

        // Bit 0: locked with a password.
        if flags & 1 != 0 || big > LIMIT {
            return Err(Fault::Damaged);
        }
        if !a.get(local..).is_some_and(|r| r.starts_with(b"PK\x03\x04")) {
            return Err(Fault::Damaged);
        }
        let start = local + 30 + place(a, local + 26, 2)? + place(a, local + 28, 2)?;
        let data = start.checked_add(packed).and_then(|end| a.get(start..end)).ok_or(Fault::Damaged)?;
        let bytes = match method {
            0 => data.to_vec(),
            8 => {
                let mut out = vec![];
                DeflateDecoder::new(data).take(LIMIT as u64 + 1).read_to_end(&mut out).map_err(|_| Fault::Damaged)?;
                out
            }
            _ => return Err(Fault::Damaged),
        };
        total += bytes.len();
        let mut check = flate2::Crc::new();
        check.update(&bytes);
        if bytes.len() > LIMIT || total > ALL_LIMIT || check.sum() != crc {
            return Err(Fault::Damaged);
        }
        found.push((name, bytes));
    }
    Ok(found)
}

#[cfg(test)]
pub(crate) mod tests {
    use std::io::Write;

    use super::*;

    /// An archive of these files; `packed` uses deflate, else they are stored as they are.
    pub(crate) fn archive(files: &[(&str, &[u8])], packed: bool) -> Vec<u8> {
        let (mut out, mut table) = (vec![], vec![]);
        for (name, body) in files {
            let data = if packed {
                let mut e = flate2::write::DeflateEncoder::new(vec![], flate2::Compression::fast());
                e.write_all(body).unwrap();
                e.finish().unwrap()
            } else {
                body.to_vec()
            };
            let mut crc = flate2::Crc::new();
            crc.update(body);
            // The fields shared by both headers, from "version needed" to the length of the extra field.
            let mut shared = vec![];
            for (value, n) in [(20, 2), (0, 2), (if packed { 8 } else { 0 }, 2), (0, 4), (u64::from(crc.sum()), 4), (data.len() as u64, 4), (body.len() as u64, 4), (name.len() as u64, 2), (0, 2)] {
                shared.extend_from_slice(&u64::to_le_bytes(value)[..n]);
            }
            let at = out.len() as u32;
            out.extend_from_slice(b"PK\x03\x04");
            out.extend_from_slice(&shared);
            out.extend_from_slice(name.as_bytes());
            out.extend_from_slice(&data);
            table.extend_from_slice(b"PK\x01\x02\x14\x00");
            table.extend_from_slice(&shared);
            table.extend_from_slice(&[0; 10]);
            table.extend_from_slice(&at.to_le_bytes());
            table.extend_from_slice(name.as_bytes());
        }
        let start = out.len() as u32;
        out.extend_from_slice(&table);
        out.extend_from_slice(b"PK\x05\x06\0\0\0\0");
        out.extend_from_slice(&(files.len() as u16).to_le_bytes());
        out.extend_from_slice(&(files.len() as u16).to_le_bytes());
        out.extend_from_slice(&(table.len() as u32).to_le_bytes());
        out.extend_from_slice(&start.to_le_bytes());
        out.extend_from_slice(&[0, 0]);
        out
    }

    #[test]
    fn stored_and_packed_files_come_out() {
        for packed in [false, true] {
            let a = archive(&[("a.txt", b"hello hello hello"), ("dir/", b""), ("dir\\b.json", b"{}"), ("c.jpg", b"x")], packed);
            let got = read(&a, &|n| !n.ends_with(".jpg")).unwrap();
            assert_eq!(got, [("a.txt".to_string(), b"hello hello hello".to_vec()), ("dir/b.json".to_string(), b"{}".to_vec())]);
        }
    }

    #[test]
    fn broken_archives_are_refused() {
        let good = archive(&[("a.txt", b"hello hello hello")], true);
        let all = |_: &str| true;
        assert_eq!(read(b"PK", &all), Err(Fault::Damaged));
        assert_eq!(read(&good[..good.len() - 4], &all), Err(Fault::Damaged));
        for at in 0..good.len() {
            let mut bad = good.clone();
            bad[at] ^= 0x55;
            // Never a crash, and never other bytes than were put in.
            if let Ok(files) = read(&bad, &all) {
                assert!(files.iter().all(|f| f.1 == b"hello hello hello"), "byte {at}");
            }
            let _ = read(&good[at..], &all);
        }
    }

    #[test]
    fn a_file_over_the_limit_is_refused() {
        let big = vec![0u8; LIMIT + 1];
        let mut a = archive(&[("a.txt", &big)], true);
        assert_eq!(read(&a, &|_| true), Err(Fault::Damaged));
        assert_eq!(read(&a, &|_| false), Ok(vec![]));
        // An archive that names a small size still stops at the limit.
        let at = a.windows(4).position(|w| w == b"PK\x01\x02").unwrap();
        a[at + 24..at + 28].copy_from_slice(&5u32.to_le_bytes());
        assert_eq!(read(&a, &|_| true), Err(Fault::Damaged));
    }

    #[test]
    fn the_second_end_record_of_large_archives_is_read() {
        let mut a = archive(&[("a.txt", b"hi")], false);
        let end = a.len() - 22;
        let start = u32::from_le_bytes(a[end + 16..end + 20].try_into().unwrap());
        let mut old = a.split_off(end);
        old[8..12].fill(0xFF);
        old[10..12].fill(0xFF);
        old[16..20].fill(0xFF);
        a.extend_from_slice(b"PK\x06\x06");
        a.extend_from_slice(&44u64.to_le_bytes());
        a.extend_from_slice(&[45, 0, 45, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
        for value in [1u64, 1, 0, u64::from(start)] {
            a.extend_from_slice(&value.to_le_bytes());
        }
        a.extend_from_slice(b"PK\x06\x07\0\0\0\0");
        a.extend_from_slice(&(end as u64).to_le_bytes());
        a.extend_from_slice(&1u32.to_le_bytes());
        a.extend_from_slice(&old);
        assert_eq!(read(&a, &|_| true).unwrap()[0].1, b"hi");
    }
}
