//! The voice codec: 20 ms of sound to a small packet and back. Opus, 16 kHz, one channel.
//!
//! The library is the reference one, turned into Rust by a program, so its calls are still unsafe;
//! they are kept to this file.

use unsafe_libopus as opus;

use crate::api::BANDS;

/// Samples in 20 ms.
pub const SAMPLES: usize = 320;
/// Room for one packet; at 24 kbit/s it is about 60 bytes.
const MOST: usize = 1000;
const BITS_PER_SECOND: i32 = 24_000;

pub struct Encoder(*mut opus::OpusEncoder);
// SAFETY: the state is plain memory that only this value points to.
unsafe impl Send for Encoder {}

impl Encoder {
    pub fn new() -> Option<Self> {
        let mut error = 0;
        // SAFETY: a rate and channel count Opus knows; a null answer is given back as `None`.
        unsafe {
            let st = opus::opus_encoder_create(16_000, 1, opus::OPUS_APPLICATION_VOIP, &mut error);
            if st.is_null() {
                return None;
            }
            opus::opus_encoder_ctl!(st, opus::OPUS_SET_BITRATE_REQUEST, BITS_PER_SECOND);
            Some(Encoder(st))
        }
    }

    /// `None` when these are not [`SAMPLES`] samples.
    pub fn pack(&mut self, sound: &[i16]) -> Option<Vec<u8>> {
        if sound.len() != SAMPLES {
            return None;
        }
        let mut out = vec![0; MOST];
        // SAFETY: both lengths are those of the slices.
        let n = unsafe { opus::opus_encode(self.0, sound.as_ptr(), SAMPLES as i32, out.as_mut_ptr(), MOST as i32) };
        out.truncate(usize::try_from(n).ok().filter(|n| *n > 0)?);
        Some(out)
    }
}

impl Drop for Encoder {
    fn drop(&mut self) {
        // SAFETY: made by `opus_encoder_create`, and freed only here.
        unsafe { opus::opus_encoder_destroy(self.0) }
    }
}

pub struct Decoder(*mut opus::OpusDecoder);
// SAFETY: as for `Encoder`.
unsafe impl Send for Decoder {}

impl Decoder {
    pub fn new() -> Option<Self> {
        let mut error = 0;
        // SAFETY: as in `Encoder::new`.
        let st = unsafe { opus::opus_decoder_create(16_000, 1, &mut error) };
        (!st.is_null()).then_some(Decoder(st))
    }

    /// The sound of a packet. One that is empty, damaged or longer than 20 ms gives what Opus makes up for a lost one.
    pub fn unpack(&mut self, packet: &[u8]) -> Vec<i16> {
        let mut out = vec![0i16; SAMPLES];
        let mut run = |data: *const u8, len: usize| {
            // SAFETY: `len` bytes are there (or the pointer is null: a lost packet), and room for `SAMPLES`.
            unsafe { opus::opus_decode(self.0, data, len as i32, out.as_mut_ptr(), SAMPLES as i32, 0) }
        };
        let good = !packet.is_empty() && packet.len() <= MOST && run(packet.as_ptr(), packet.len()) == SAMPLES as i32;
        if !good && run(std::ptr::null(), 0) != SAMPLES as i32 {
            out.fill(0);
        }
        out
    }
}

impl Drop for Decoder {
    fn drop(&mut self) {
        // SAFETY: made by `opus_decoder_create`, and freed only here.
        unsafe { opus::opus_decoder_destroy(self.0) }
    }
}

/// Loudness of a piece for the wave, 0 to 1: quiet speech should already show.
pub fn level(sound: &[i16]) -> f32 {
    let mean = sound.iter().map(|s| f64::from(*s).powi(2)).sum::<f64>() / sound.len().max(1) as f64;
    ((mean.sqrt() / 32768.0) as f32 * 4.0).sqrt().min(1.0)
}

/// How strong 16 tones from 100 Hz to 6 kHz are, 0 to 1 each. Speech has its strength in the low
/// ones, so the high ones are lifted to be seen too.
pub fn bands(sound: &[i16]) -> [f32; BANDS] {
    std::array::from_fn(|i| {
        let part = i as f32 / (BANDS - 1) as f32;
        let hertz = 100.0 * 60f32.powf(part);
        // Goertzel's way to measure one tone.
        let turn = 2.0 * (std::f32::consts::TAU * hertz / 16_000.0).cos();
        let (mut a, mut b) = (0.0f32, 0.0f32);
        for (k, s) in sound.iter().enumerate() {
            // Fading in and out keeps one tone from showing in all bands.
            let fade = (std::f32::consts::PI * k as f32 / sound.len() as f32).sin();
            (a, b) = (f32::from(*s) / 32768.0 * fade + turn * a - b, a);
        }
        let strength = (a * a + b * b - turn * a * b).max(0.0).sqrt() / sound.len().max(1) as f32;
        (strength * (6.0 + 22.0 * part)).sqrt().min(1.0)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tone(piece: usize) -> Vec<i16> {
        (0..SAMPLES).map(|i| (((piece * SAMPLES + i) as f32 * 440.0 * std::f32::consts::TAU / 16_000.0).sin() * 12_000.0) as i16).collect()
    }

    #[test]
    fn a_tone_shows_in_its_band() {
        let b = bands(&tone(0));
        let top = (0..BANDS).max_by(|x, y| b[*x].total_cmp(&b[*y])).unwrap();
        assert!((4..=6).contains(&top), "440 Hz: {b:?}");
        assert!(b[top] > 0.5 && b[15] < 0.25 && bands(&[0; SAMPLES]) == [0.0; BANDS], "{b:?}");
    }

    #[test]
    fn a_tone_comes_back_as_the_same_tone() {
        let (mut pack, mut unpack) = (Encoder::new().unwrap(), Decoder::new().unwrap());
        let (mut heard, mut bytes) = (vec![], 0);
        for i in 0..50 {
            let packet = pack.pack(&tone(i)).unwrap();
            bytes += packet.len();
            heard.extend(unpack.unpack(&packet));
        }
        assert!((1500..5000).contains(&bytes), "a second took {bytes} bytes");
        let heard = &heard[8000..];
        let crossings = heard.windows(2).filter(|w| (w[0] < 0) != (w[1] < 0)).count();
        assert!((430..=450).contains(&crossings), "{crossings} for half a second of 440 Hz");
        assert!((level(heard) - level(&tone(0))).abs() < 0.1);
    }

    #[test]
    fn damaged_packets_do_no_harm() {
        let mut unpack = Decoder::new().unwrap();
        for bad in [&[][..], &[0xff; 3], &[0xff; 2000], b"not opus at all, but long enough to try"] {
            assert_eq!(unpack.unpack(bad).len(), SAMPLES);
        }
        for _ in 0..2000 {
            let mut junk = [0u8; 40];
            getrandom::fill(&mut junk).unwrap();
            assert_eq!(unpack.unpack(&junk).len(), SAMPLES);
        }
        assert!(Encoder::new().unwrap().pack(&[0; 100]).is_none());
        assert_eq!((level(&[]), level(&[0; 320]), level(&[i16::MIN; 320])), (0.0, 0.0, 1.0));
    }
}
