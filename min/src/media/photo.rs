//! Makes a photo ready to send: upright, smaller, and without place, time or camera in it.

use chrono::TimeZone;

use crate::api::{Fault, Frame, Millis, Result};

/// Longest side in pixels, and most bytes.
pub const MAX_SIDE: u32 = 1280;
pub const MAX_BYTES: usize = 290_000;
/// The smallest longest side a photo is shrunk to before giving up.
const MIN_SIDE: u32 = 320;
/// JPEG quality of 100: a photo of 1280 pixels then takes 150 to 280 KB.
const QUALITY: u8 = 82;
/// The most pixels of a picture that is opened.
const MAX_PIXELS: u64 = 40_000_000;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Ready {
    /// A JPEG file.
    pub file: Vec<u8>,
    pub width: u32,
    pub height: u32,
}

/// Reads a JPEG or PNG file and turns it upright. Slow.
pub fn open(file: &[u8]) -> Result<Frame> {
    if file.starts_with(&[0xff, 0xd8]) {
        return jpeg(file);
    }
    let mut decoder = png::Decoder::new(std::io::Cursor::new(file));
    decoder.set_transformations(png::Transformations::normalize_to_color8() | png::Transformations::ALPHA);
    let mut reader = decoder.read_info().map_err(|_| Fault::Damaged)?;
    // The size is only what the file claims: check it before making room.
    let (width, height) = (reader.info().width, reader.info().height);
    if u64::from(width) * u64::from(height) > MAX_PIXELS {
        return Err(Fault::TooLarge);
    }
    let size = reader.output_buffer_size().ok_or(Fault::TooLarge)?;
    let mut buf = vec![0; size];
    let info = reader.next_frame(&mut buf).map_err(|_| Fault::Damaged)?;
    buf.truncate(info.buffer_size());
    let rgba = match info.color_type {
        png::ColorType::Rgba => buf,
        png::ColorType::GrayscaleAlpha => buf.chunks(2).flat_map(|p| [p[0], p[0], p[0], p[1]]).collect(),
        _ => return Err(Fault::Damaged),
    };
    Ok(Frame { width, height, rgba })
}

fn jpeg(file: &[u8]) -> Result<Frame> {
    use zune_jpeg::zune_core::{bytestream::ZCursor, colorspace::ColorSpace, options::DecoderOptions};
    let options = DecoderOptions::default().jpeg_set_out_colorspace(ColorSpace::RGBA);
    let mut decoder = zune_jpeg::JpegDecoder::new_with_options(ZCursor::new(file), options);
    decoder.decode_headers().map_err(|_| Fault::Damaged)?;
    let info = decoder.info().ok_or(Fault::Damaged)?;
    let (width, height) = (u32::from(info.width), u32::from(info.height));
    if u64::from(width) * u64::from(height) > MAX_PIXELS {
        return Err(Fault::TooLarge);
    }
    let turn = decoder.exif().map_or(1, |e| orientation(e));
    let rgba = decoder.decode().map_err(|_| Fault::Damaged)?;
    if rgba.len() as u64 != u64::from(width) * u64::from(height) * 4 {
        return Err(Fault::Damaged);
    }
    Ok(turned(Frame { width, height, rgba }, turn))
}

/// How a camera says the picture must be turned, 1 (not at all) to 8.
fn orientation(exif: &[u8]) -> u16 {
    let exif = exif.strip_prefix(b"Exif\0\0").unwrap_or(exif);
    let little = exif.starts_with(b"II");
    let short = |at: usize| exif.get(at..at + 2).map(|b| if little { u16::from_le_bytes([b[0], b[1]]) } else { u16::from_be_bytes([b[0], b[1]]) });
    let find = || {
        let (a, b) = (usize::from(short(4)?), usize::from(short(6)?));
        let list = if little { a | b << 16 } else { a << 16 | b };
        (0..usize::from(short(list)?)).map(|i| list + 2 + i * 12).find(|&at| short(at) == Some(0x0112)).and_then(|at| short(at + 8))
    };
    find().filter(|n| (1..=8).contains(n)).unwrap_or(1)
}

fn turned(f: Frame, orientation: u16) -> Frame {
    if orientation <= 1 {
        return f;
    }
    let (w, h) = (f.width as usize, f.height as usize);
    let (ow, oh) = if orientation >= 5 { (h, w) } else { (w, h) };
    let mut rgba = Vec::with_capacity(f.rgba.len());
    for y in 0..oh {
        for x in 0..ow {
            let (sx, sy) = match orientation {
                2 => (w - 1 - x, y),
                3 => (w - 1 - x, h - 1 - y),
                4 => (x, h - 1 - y),
                5 => (y, x),
                6 => (y, h - 1 - x),
                7 => (w - 1 - y, h - 1 - x),
                _ => (w - 1 - y, x),
            };
            rgba.extend_from_slice(&f.rgba[(sy * w + sx) * 4..][..4]);
        }
    }
    Frame { width: ow as u32, height: oh as u32, rgba }
}

/// Writes a JPEG with nothing in it but the pixels. Clear parts become white.
fn write(frame: &Frame) -> Result<Vec<u8>> {
    let rgb: Vec<u8> = frame.rgba.chunks_exact(4).flat_map(|p| [p[0], p[1], p[2]].map(|c| ((u32::from(c) * u32::from(p[3]) + 255 * (255 - u32::from(p[3])) + 127) / 255) as u8)).collect();
    let side = |n: u32| u16::try_from(n).map_err(|_| Fault::TooLarge);
    let mut file = Vec::new();
    jpeg_encoder::Encoder::new(&mut file, QUALITY).encode(&rgb, side(frame.width)?, side(frame.height)?, jpeg_encoder::ColorType::Rgb).map_err(|_| Fault::Damaged)?;
    Ok(file)
}

/// Never makes it larger; steps down until it fits, `Fault::TooLarge` when nothing helps. Slow.
pub fn prepare(frame: &Frame) -> Result<Ready> {
    if frame.width == 0 || frame.height == 0 || frame.rgba.len() as u64 != u64::from(frame.width) * u64::from(frame.height) * 4 {
        return Err(Fault::Damaged);
    }
    let mut side = MAX_SIDE;
    loop {
        let small = scaled(frame, side);
        let file = write(&small)?;
        if file.len() <= MAX_BYTES {
            return Ok(Ready { file, width: small.width, height: small.height });
        }
        if side <= MIN_SIDE {
            return Err(Fault::TooLarge);
        }
        side = (side * 4 / 5).max(MIN_SIDE);
    }
}

/// Scaled so that the longest side is at most `side`.
pub fn scaled(frame: &Frame, side: u32) -> Frame {
    let long = frame.width.max(frame.height);
    if long <= side || side == 0 {
        return frame.clone();
    }
    let size = |n: u32| ((u64::from(n) * u64::from(side) + u64::from(long) / 2) / u64::from(long)).max(1) as u32;
    let (width, height) = (size(frame.width), size(frame.height));
    let (w, h) = (frame.width as usize, frame.height as usize);
    let mut rgba = Vec::with_capacity(width as usize * height as usize * 4);
    for y in 0..height as usize {
        let (top, bottom) = (y * h / height as usize, ((y + 1) * h).div_ceil(height as usize));
        for x in 0..width as usize {
            let (left, right) = (x * w / width as usize, ((x + 1) * w).div_ceil(width as usize));
            // The mean of the pixels this one stands for.
            let mut sum = [0u64; 4];
            for row in top..bottom {
                for p in frame.rgba[(row * w + left) * 4..(row * w + right) * 4].chunks_exact(4) {
                    sum.iter_mut().zip(p).for_each(|(s, v)| *s += u64::from(*v));
                }
            }
            let n = ((bottom - top) * (right - left)) as u64;
            rgba.extend(sum.map(|s| ((s + n / 2) / n) as u8));
        }
    }
    Frame { width, height, rgba }
}

/// `IMG_20261231_235959.jpg`, by local time.
pub fn copy_name(now: Millis) -> String {
    let at = chrono::Local.timestamp_millis_opt(now).single().unwrap_or_default();
    format!("IMG_{}.jpg", at.format("%Y%m%d_%H%M%S"))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn flat(width: u32, height: u32) -> Frame {
        Frame { width, height, rgba: [10, 200, 30, 255].repeat((width * height) as usize) }
    }

    /// Noise does not pack at all.
    fn noise(width: u32, height: u32) -> Frame {
        let mut rgba = vec![0; (width * height * 4) as usize];
        getrandom::fill(&mut rgba).unwrap();
        rgba.chunks_exact_mut(4).for_each(|p| p[3] = 255);
        Frame { width, height, rgba }
    }

    #[test]
    fn it_shrinks_to_the_longest_side_and_never_grows() {
        let ready = prepare(&flat(2000, 1000)).unwrap();
        assert_eq!((ready.width, ready.height), (1280, 640));
        let back = open(&ready.file).unwrap();
        assert_eq!((back.width, back.height), (1280, 640));
        assert!(back.rgba.iter().zip([10u8, 200, 30, 255].iter().cycle()).all(|(a, b)| a.abs_diff(*b) <= 4));
        let small = prepare(&flat(30, 20)).unwrap();
        assert_eq!((small.width, small.height), (30, 20));
        assert_eq!(scaled(&flat(5000, 1), 100).height, 1);
    }

    #[test]
    fn it_steps_down_until_it_fits_or_says_too_large() {
        let ready = prepare(&noise(1280, 720)).unwrap();
        assert!(ready.file.len() <= MAX_BYTES && ready.width < 1280 && ready.width >= MIN_SIDE);
        assert_eq!(prepare(&Frame { width: 4, height: 4, rgba: vec![0; 3] }), Err(Fault::Damaged));
        assert_eq!(prepare(&flat(0, 4)), Err(Fault::Damaged));
    }

    #[test]
    fn the_file_holds_only_the_picture() {
        let file = prepare(&flat(8, 8)).unwrap().file;
        let (mut at, mut marks) = (2, vec![]);
        while file[at + 1] != 0xda {
            marks.push(file[at + 1]);
            at += 2 + usize::from(u16::from_be_bytes([file[at + 2], file[at + 3]]));
        }
        // JFIF header, tables and size: no Exif (0xe1), no other camera data, no comment (0xfe).
        assert!(marks.iter().all(|m| [0xe0, 0xdb, 0xc0, 0xc2, 0xc4, 0xdd].contains(m)), "{marks:x?}");
    }

    #[test]
    fn a_camera_file_is_turned_upright() {
        // Left half dark, right half light; the camera says: turn it to the right.
        let sideways = Frame { width: 32, height: 16, rgba: (0..32 * 16).flat_map(|i| if i % 32 < 16 { [0, 0, 0, 255] } else { [255; 4] }).collect() };
        let plain = write(&sideways).unwrap();
        for (order, tag) in [(&b"MM\0\x2a\0\0\0\x08"[..], &b"\0\x01\x01\x12\0\x03\0\0\0\x01\0\x06\0\0\0\0\0\0"[..]), (b"II\x2a\0\x08\0\0\0", b"\x01\0\x12\x01\x03\0\x01\0\0\0\x06\0\0\0\0\0\0\0")] {
            let exif = [b"Exif\0\0", order, tag].concat();
            let mut file = plain[..2].to_vec();
            file.extend([0xff, 0xe1]);
            file.extend((exif.len() as u16 + 2).to_be_bytes());
            file.extend(&exif);
            file.extend(&plain[2..]);
            let up = open(&file).unwrap();
            assert_eq!((up.width, up.height), (16, 32));
            assert!(up.rgba[0] < 60 && up.rgba[up.rgba.len() - 4] > 200);
        }
        let dots = Frame { width: 2, height: 1, rgba: vec![1, 1, 1, 1, 2, 2, 2, 2] };
        let seen: Vec<_> = (1..=8).map(|o| turned(dots.clone(), o)).map(|f| (f.width, f.rgba[0])).collect();
        assert_eq!(seen, [(2, 1), (2, 2), (2, 2), (2, 1), (1, 1), (1, 1), (1, 2), (1, 2)]);
    }

    #[test]
    fn what_cannot_be_read_says_so() {
        assert_eq!(open(&[0xff, 0xd8, 0xff]), Err(Fault::Damaged));
        assert_eq!(open(b"not a picture"), Err(Fault::Damaged));
        let half = write(&flat(64, 64)).unwrap();
        assert_eq!(open(&half[..40]), Err(Fault::Damaged));
    }

    #[test]
    fn a_copy_is_named_like_a_camera_photo() {
        let name = copy_name(1_767_225_600_000);
        assert!(name.starts_with("IMG_20") && name.ends_with(".jpg") && name.len() == 23, "{name}");
    }
}
