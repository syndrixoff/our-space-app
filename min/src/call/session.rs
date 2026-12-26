//! The encrypted voice line of one call. Every frame is sealed with the call's own key and a counter,
//! so a lost, repeated or turned-round frame ends the call.

use std::io::{self, Read, Write};
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering::SeqCst};
use std::sync::{mpsc, Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use zeroize::Zeroizing;

use crate::api::{Audio, Line, Packet, Result};
use crate::call::cushion::Cushion;
use crate::call::direct::{self, DirectPath};
use crate::crypto;

const AUDIO: u8 = 1;
const PING: u8 = 2;
const PONG: u8 = 3;
const BYE: u8 = 4;
/// This device's direct addresses (slow line only).
const ADDRESSES: u8 = 5;

/// A sealed frame: at least the kind and the tag.
const LEAST: usize = 17;
const MOST: usize = 4096;
/// Packets in a bundle on the slow line, more when the round trip shows that it struggles.
const BUNDLE: usize = 3;
const BIG_BUNDLE: usize = 4;
const SLOW_MS: u32 = 1500;
/// A send that blocks this long means the line is backed up: the next two bundles are dropped.
const STALL: Duration = Duration::from_millis(150);
const PING_EVERY: Duration = Duration::from_secs(1);
const DIRECT_PING_EVERY: Duration = Duration::from_millis(250);
const PUNCH_MS: u32 = 8000;
/// Nothing at all for this long: the other side is gone.
const SILENCE: Duration = Duration::from_secs(10);
/// How long a goodbye may take before the line is cut.
const GOODBYE: Duration = Duration::from_millis(500);
/// An Opus packet of 20 ms of nothing.
const QUIET: [u8; 3] = [0xF8, 0xFF, 0xFE];

/// The nonce of frame number `n` going one way. Slow line: caller 1, called 2. Direct: 3 and 4.
pub(super) fn nonce(way: u32, n: u64) -> [u8; 12] {
    let mut out = [0; 12];
    out[..4].copy_from_slice(&way.to_be_bytes());
    out[4..].copy_from_slice(&n.to_be_bytes());
    out
}

fn write_frame(w: &mut dyn Write, key: &[u8; 32], way: u32, n: u64, kind: u8, body: &[u8]) -> io::Result<()> {
    let mut plain = vec![kind];
    plain.extend_from_slice(body);
    let sealed = crypto::seal_counted(key, nonce(way, n), &plain);
    if sealed.len() > MOST {
        return Err(io::ErrorKind::InvalidInput.into());
    }
    let mut frame = (sealed.len() as u16).to_be_bytes().to_vec();
    frame.extend(sealed);
    w.write_all(&frame)?;
    w.flush()
}

fn read_frame(r: &mut dyn Read, key: &[u8; 32], way: u32, n: u64) -> Option<(u8, Vec<u8>)> {
    let mut len = [0; 2];
    r.read_exact(&mut len).ok()?;
    let len = usize::from(u16::from_be_bytes(len));
    if !(LEAST..=MOST).contains(&len) {
        return None;
    }
    let mut sealed = vec![0; len];
    r.read_exact(&mut sealed).ok()?;
    let plain = crypto::open_counted(key, nonce(way, n), &sealed).ok()?;
    let (&kind, body) = plain.split_first()?;
    Some((kind, body.to_vec()))
}

/// Count, then each packet with its length in two bytes in front.
fn pack(packets: &[Vec<u8>]) -> Vec<u8> {
    let mut out = vec![packets.len() as u8];
    for p in packets {
        out.extend((p.len() as u16).to_be_bytes());
        out.extend_from_slice(p);
    }
    out
}

/// A cut bundle gives the packets before the cut.
fn unpack(body: &[u8]) -> Vec<Vec<u8>> {
    let mut out = Vec::new();
    let Some((&count, mut rest)) = body.split_first() else { return out };
    for _ in 0..count {
        let Some((len, after)) = rest.split_first_chunk::<2>() else { break };
        let len = usize::from(u16::from_be_bytes(*len));
        let Some((packet, after)) = after.split_at_checked(len) else { break };
        out.push(packet.to_vec());
        rest = after;
    }
    out
}

/// Gathers packets for the slow line.
#[derive(Default)]
struct Bundles {
    held: Vec<Vec<u8>>,
    skip: u32,
}

impl Bundles {
    /// The bundle to send, when one is full and not to be thrown away.
    fn add(&mut self, packet: Vec<u8>, rtt_ms: u32) -> Option<Vec<u8>> {
        self.held.push(packet);
        if self.held.len() < if rtt_ms > SLOW_MS { BIG_BUNDLE } else { BUNDLE } {
            return None;
        }
        let ready = std::mem::take(&mut self.held);
        if self.skip > 0 {
            self.skip -= 1;
            return None;
        }
        Some(pack(&ready))
    }
    fn took(&mut self, send: Duration) {
        if send > STALL {
            self.skip = 2;
        }
    }
}

/// What the running call reports, on its own threads.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CallNews {
    Connected,
    RoundTrip(u32),
    /// Now on the direct path, or back on the slow one.
    Direct(bool),
    /// Over: they hung up, or the line was lost.
    Over { lost: bool },
}

struct Shared {
    key: Zeroizing<[u8; 32]>,
    send_way: u32,
    /// The writing half and the number of the next frame.
    out: Mutex<(Box<dyn Line>, u64)>,
    bundles: Mutex<Bundles>,
    cushion: Mutex<Cushion>,
    path: Option<DirectPath>,
    closed: AtomicBool,
    muted: AtomicBool,
    loud: AtomicBool,
    rtt_ms: AtomicU32,
    born: Instant,
    news: Box<dyn Fn(CallNews) + Send + Sync>,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

impl Shared {
    fn open(&self) -> bool {
        !self.closed.load(SeqCst)
    }
    fn send(&self, kind: u8, body: &[u8]) -> bool {
        let mut out = lock(&self.out);
        let (line, n) = &mut *out;
        let ok = write_frame(line, &self.key, self.send_way, *n, kind, body).is_ok();
        *n += 1;
        ok
    }
    /// The time of this moment, to come back in the answer.
    fn stamp(&self) -> [u8; 8] {
        (self.born.elapsed().as_micros() as u64).to_be_bytes()
    }
    fn round_trip(&self, stamp: &[u8]) -> Option<u32> {
        let sent = u64::from_be_bytes(stamp.try_into().ok()?);
        Some(((self.born.elapsed().as_micros() as u64).saturating_sub(sent) / 1000).clamp(1, u32::MAX.into()) as u32)
    }
    /// From the microphone, every 20 ms.
    fn speak(&self, packet: Packet) {
        if !self.open() {
            return;
        }
        let opus = if self.muted.load(SeqCst) { QUIET.to_vec() } else { packet.opus };
        if let Some(path) = &self.path {
            // Direct: each packet on its own, at once.
            if path.healthy() && path.send(AUDIO, &opus) {
                return;
            }
        }
        let Some(body) = lock(&self.bundles).add(opus, self.rtt_ms.load(SeqCst)) else { return };
        let start = Instant::now();
        self.send(AUDIO, &body);
        lock(&self.bundles).took(start.elapsed());
    }
    fn on_direct(&self, kind: u8, body: &[u8]) {
        match kind {
            AUDIO => lock(&self.cushion).push(body.to_vec()),
            PING => {
                self.path.as_ref().map(|p| p.send(PONG, body));
            }
            PONG => {
                if let Some(ms) = self.round_trip(body) {
                    (self.news)(CallNews::RoundTrip(ms));
                }
            }
            _ => {}
        }
    }
    /// Reads until the other side says goodbye or the line breaks; true if it broke.
    fn read(self: &Arc<Self>, mut line: Box<dyn Line>) -> bool {
        let way = 3 - self.send_way;
        for n in 0.. {
            let Some((kind, body)) = read_frame(&mut line, &self.key, way, n) else { return true };
            if !self.open() {
                break;
            }
            match kind {
                AUDIO => unpack(&body).into_iter().for_each(|p| lock(&self.cushion).push(p)),
                PING => {
                    self.send(PONG, &body);
                }
                PONG => {
                    if let Some(ms) = self.round_trip(&body) {
                        self.rtt_ms.store(ms, SeqCst);
                        if !self.path.as_ref().is_some_and(|p| p.healthy()) {
                            (self.news)(CallNews::RoundTrip(ms));
                        }
                    }
                }
                ADDRESSES => {
                    let theirs = direct::decode(&body);
                    if self.path.is_some() && !theirs.is_empty() {
                        let s = self.clone();
                        std::thread::spawn(move || s.path.as_ref().map(|p| p.punch(&theirs, PUNCH_MS)));
                    }
                }
                BYE => return false,
                _ => {}
            }
        }
        false
    }
}

/// A running call. Dropping it says goodbye and stops the sound.
pub struct CallSession {
    shared: Arc<Shared>,
    mic: Option<crate::api::Stop>,
    /// A handle that cuts the line even while a write is stuck.
    cut: Option<Box<dyn Line>>,
}

impl CallSession {
    /// `caller`: we started the call. `direct`: may try a path past the private network, which shows
    /// each device's address to the other.
    pub fn start(line: Box<dyn Line>, key: [u8; 32], caller: bool, direct: bool, audio: Arc<dyn Audio>, news: Box<dyn Fn(CallNews) + Send + Sync>) -> Result<Self> {
        line.set_timeout(Some(SILENCE))?;
        let (writer, cut) = (line.split()?, line.split()?);
        let shared = Arc::new(Shared {
            key: Zeroizing::new(key),
            send_way: if caller { 1 } else { 2 },
            out: Mutex::new((writer, 0)),
            bundles: Mutex::default(),
            cushion: Mutex::default(),
            // Without a socket the call simply stays on the slow line.
            path: direct.then(|| DirectPath::open(key, caller).ok()).flatten(),
            closed: AtomicBool::new(false),
            muted: AtomicBool::new(false),
            loud: AtomicBool::new(false),
            rtt_ms: AtomicU32::new(0),
            born: Instant::now(),
            news,
        });
        (shared.news)(CallNews::Connected);

        // A microphone or loudspeaker that fails leaves that direction silent; the call goes on.
        let s = shared.clone();
        let mic = audio.record(Box::new(move |p| s.speak(p))).ok();
        if let Ok(mut speaker) = audio.speaker(true) {
            let s = shared.clone();
            std::thread::spawn(move || {
                let mut loud = false;
                while s.open() {
                    if s.loud.load(SeqCst) != loud {
                        loud = !loud;
                        speaker.set_loud(loud);
                    }
                    if speaker.waiting() < 2 {
                        if let Some(p) = lock(&s.cushion).next() {
                            speaker.push(&p);
                        }
                    }
                    std::thread::sleep(Duration::from_millis(20));
                }
            });
        }

        let s = shared.clone();
        std::thread::spawn(move || {
            let lost = s.read(line);
            if !s.closed.swap(true, SeqCst) {
                s.path.as_ref().map(DirectPath::close);
                (s.news)(CallNews::Over { lost });
            }
        });
        let s = shared.clone();
        std::thread::spawn(move || {
            while s.open() && s.send(PING, &s.stamp()) {
                std::thread::sleep(PING_EVERY);
            }
        });
        if shared.path.is_some() {
            let s = shared.clone();
            std::thread::spawn(move || s.path.as_ref().map(|p| p.receive(&mut |kind, body| s.on_direct(kind, body))));
            let s = shared.clone();
            std::thread::spawn(move || {
                let mut was = false;
                while let Some(path) = s.path.as_ref().filter(|_| s.open()) {
                    // Pings hold the way through the routers open and show when it goes quiet.
                    path.send(PING, &s.stamp());
                    if path.healthy() != was {
                        was = !was;
                        (s.news)(CallNews::Direct(was));
                    }
                    std::thread::sleep(DIRECT_PING_EVERY);
                }
            });
            let s = shared.clone();
            std::thread::spawn(move || s.path.as_ref().map(|p| s.send(ADDRESSES, &direct::encode(&p.addresses()))));
        }
        Ok(CallSession { shared, mic, cut: Some(cut) })
    }

    pub fn set_muted(&self, on: bool) {
        self.shared.muted.store(on, SeqCst);
    }
    pub fn set_speaker(&self, on: bool) {
        self.shared.loud.store(on, SeqCst);
    }
}

impl Drop for CallSession {
    fn drop(&mut self) {
        self.mic = None;
        let was_closed = self.shared.closed.swap(true, SeqCst);
        self.shared.path.as_ref().map(DirectPath::close);
        let (s, cut) = (self.shared.clone(), self.cut.take());
        // Never on the caller's thread: a stuck line must not stop the window.
        std::thread::spawn(move || {
            if !was_closed {
                let (done, said) = mpsc::channel();
                std::thread::spawn(move || done.send(s.send(BYE, &[])));
                let _ = said.recv_timeout(GOODBYE);
            }
            cut.map(|c| c.close());
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::{line_pair, MemoryLine, SilentAudio};

    const KEY: [u8; 32] = [9; 32];

    fn settle(mut done: impl FnMut() -> bool) {
        for _ in 0..800 {
            if done() {
                return;
            }
            std::thread::sleep(Duration::from_millis(5));
        }
        panic!("nothing happened");
    }

    type News = Arc<Mutex<Vec<CallNews>>>;

    fn side(line: MemoryLine, caller: bool, direct: bool, audio: &Arc<SilentAudio>) -> (CallSession, News) {
        let news = News::default();
        let n = news.clone();
        let s = CallSession::start(Box::new(line), KEY, caller, direct, audio.clone(), Box::new(move |x| lock(&n).push(x))).unwrap();
        (s, news)
    }

    fn voice(n: u8) -> Packet {
        Packet { opus: vec![n; 40], level: 0.5, bands: Default::default() }
    }

    fn played(a: &SilentAudio) -> Vec<Vec<u8>> {
        lock(&a.played).clone()
    }

    #[test]
    fn voice_goes_both_ways_muting_sends_quiet_and_hanging_up_ends_the_other_side() {
        let (x, y) = line_pair();
        let (ear_a, ear_b) = (Arc::new(SilentAudio::default()), Arc::new(SilentAudio::default()));
        let (a, news_a) = side(x, true, false, &ear_a);
        let (b, news_b) = side(y, false, false, &ear_b);
        (0..3).for_each(|i| assert!(ear_a.hear(voice(i))));
        settle(|| played(&ear_b).len() == 3);
        assert_eq!(played(&ear_b)[2], vec![2; 40]);
        b.set_muted(true);
        (0..3).for_each(|i| assert!(ear_b.hear(voice(i))));
        settle(|| played(&ear_a).len() == 3);
        assert!(played(&ear_a).iter().all(|p| p[..] == QUIET));
        settle(|| lock(&news_a).iter().any(|n| matches!(n, CallNews::RoundTrip(_))));
        a.set_speaker(true);
        drop(a);
        settle(|| lock(&news_b).contains(&CallNews::Over { lost: false }));
        // The one who hung up hears no news of it, and its microphone is let go.
        assert!(!lock(&news_a).iter().any(|n| matches!(n, CallNews::Over { .. })));
        assert!(!ear_a.hear(voice(0)));
        drop(b);
    }

    /// One side of the line, read by hand.
    fn lone(caller: bool) -> (CallSession, News, MemoryLine) {
        let (x, y) = line_pair();
        let (s, news) = side(x, caller, false, &Arc::new(SilentAudio::default()));
        (s, news, y)
    }

    fn lost_after(bytes: &[u8]) {
        let (_s, news, mut far) = lone(true);
        far.write_all(bytes).unwrap();
        settle(|| lock(&news).contains(&CallNews::Over { lost: true }));
    }

    #[test]
    fn a_changed_repeated_or_turned_round_frame_ends_the_call() {
        let frame = |way, n| {
            let mut out = Vec::new();
            write_frame(&mut out, &KEY, way, n, PING, &[0; 8]).unwrap();
            out
        };
        let mut bent = frame(2, 0);
        *bent.last_mut().unwrap() ^= 1;
        lost_after(&bent);
        lost_after(&[frame(2, 0), frame(2, 0)].concat());
        lost_after(&frame(2, 1));
        lost_after(&frame(1, 0));
        // Too short and too long.
        lost_after(&[&16u16.to_be_bytes()[..], &[0; 16]].concat());
        lost_after(&4097u16.to_be_bytes());
    }

    #[test]
    fn a_frame_opens_again_and_holds_at_most_4096_bytes() {
        let mut out = Vec::new();
        write_frame(&mut out, &KEY, 1, 7, AUDIO, b"hello").unwrap();
        assert_eq!(out.len(), 2 + 1 + 5 + 16);
        assert_eq!(read_frame(&mut &out[..], &KEY, 1, 7), Some((AUDIO, b"hello".to_vec())));
        assert!(write_frame(&mut Vec::new(), &KEY, 1, 0, AUDIO, &[0; MOST - 16]).is_err());
        assert!(write_frame(&mut Vec::new(), &KEY, 1, 0, AUDIO, &[0; MOST - 17]).is_ok());
    }

    #[test]
    fn the_nonce_is_the_way_then_the_count() {
        assert_eq!(nonce(3, 258), [0, 0, 0, 3, 0, 0, 0, 0, 0, 0, 1, 2]);
    }

    #[test]
    fn bundles_go_out_and_come_apart() {
        let packets = vec![vec![1, 2], vec![], vec![3; 300]];
        assert_eq!(unpack(&pack(&packets)), packets);
        assert_eq!(unpack(&pack(&packets)[..8]), packets[..2]);
        assert!(unpack(&[]).is_empty() && unpack(&[5]).is_empty());
    }

    #[test]
    fn three_to_a_bundle_four_when_slow_and_two_dropped_after_a_stall() {
        let mut b = Bundles::default();
        let fill = |b: &mut Bundles, rtt| (1..).find_map(|i| b.add(vec![i], rtt).map(|out| (i, out[0]))).unwrap();
        assert_eq!(fill(&mut b, 1500), (3, 3));
        assert_eq!(fill(&mut b, 1501), (4, 4));
        b.took(Duration::from_millis(150));
        assert_eq!(fill(&mut b, 0), (3, 3));
        b.took(Duration::from_millis(151));
        // Two full bundles are thrown away, the third goes.
        assert_eq!(fill(&mut b, 0), (9, 3));
    }

    #[test]
    fn with_direct_calls_the_voice_finds_the_short_way() {
        let (x, y) = line_pair();
        let (ear_a, ear_b) = (Arc::new(SilentAudio::default()), Arc::new(SilentAudio::default()));
        let (_a, news_a) = side(x, true, true, &ear_a);
        let (_b, news_b) = side(y, false, true, &ear_b);
        for n in [&news_a, &news_b] {
            settle(|| lock(n).contains(&CallNews::Direct(true)));
        }
        // One packet is enough: no bundle is waited for.
        ear_a.hear(voice(1));
        ear_a.hear(voice(2));
        ear_a.hear(voice(3));
        settle(|| played(&ear_b).len() == 3);
    }
}
