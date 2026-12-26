//! Microphone, loudspeaker, camera, position and SMS through Min. Linux has the first two; for what a
//! computer lacks Min says so, and `permit` is `Absent`.

use std::sync::atomic::{AtomicUsize, Ordering::SeqCst};
use std::sync::mpsc::{channel, RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

use min_ui::phone;

use crate::api::*;
use crate::media::audio::{bands, level, Decoder, Encoder, SAMPLES};

/// Pictures this wide: a photo is sent with at most this many pixels on its longer side.
const WIDE: u32 = crate::media::photo::MAX_SIDE;
/// The first pictures of a camera that has just started are dark.
const SETTLE: usize = 12;
const PATIENCE: Duration = Duration::from_secs(8);

pub fn permit(what: &str) -> Permit {
    match phone::permit(what) {
        phone::Permit::Yes => Permit::Granted,
        phone::Permit::Ask => Permit::Ask,
        phone::Permit::Absent => Permit::Absent,
    }
}

/// Permission questions on screen now. They cover Sol, which must not lock it.
static ASKING: AtomicUsize = AtomicUsize::new(0);

pub fn asking() -> bool {
    ASKING.load(SeqCst) > 0
}

/// Only from a handler. The answer comes on the window's thread.
pub fn ask(what: &'static str, done: Answer) {
    if permit(what) == Permit::Absent {
        return done(false);
    }
    ASKING.fetch_add(1, SeqCst);
    min_ui::allow(what, move |yes| {
        ASKING.fetch_sub(1, SeqCst);
        done(yes)
    });
}

fn fault(why: String) -> Fault {
    Fault::Other(why)
}

fn stop(running: phone::Running) -> Stop {
    Stop::new(move || drop(running))
}

pub struct Sound;

impl Audio for Sound {
    fn permit(&self) -> Permit {
        permit("microphone")
    }
    fn ask(&self, done: Answer) {
        ask("microphone", done)
    }
    fn record(&self, mut on_packet: Box<dyn FnMut(Packet) + Send>) -> Result<Stop> {
        let mut encoder = Encoder::new().ok_or(Fault::Missing("This device cannot pack sound."))?;
        // Always as for a call: a voice message is better without echo and noise too.
        phone::record(true, move |sound| {
            if let Some(opus) = encoder.pack(sound) {
                on_packet(Packet { opus, level: level(sound), bands: bands(sound) });
            }
        })
        .map(stop)
        .map_err(fault)
    }
    fn speaker(&self, for_call: bool) -> Result<Box<dyn Speaker>> {
        let mut out = phone::Speaker::open(for_call).map_err(fault)?;
        let mut decoder = Decoder::new().ok_or(Fault::Missing("This device cannot unpack sound."))?;
        let (send, orders) = channel::<Order>();
        let (queued, inside) = (Arc::new(AtomicUsize::new(0)), Arc::new(AtomicUsize::new(0)));
        let (q, i) = (queued.clone(), inside.clone());
        // Handing sound over can wait for the phone, which no caller should.
        std::thread::spawn(move || loop {
            match orders.recv_timeout(Duration::from_millis(20)) {
                Ok(Order::Play(packet)) => {
                    out.play(&decoder.unpack(&packet));
                    i.store(out.waiting().div_ceil(SAMPLES), SeqCst);
                    q.fetch_sub(1, SeqCst);
                }
                Ok(Order::Loud(on)) => out.loud(on),
                Err(RecvTimeoutError::Timeout) => i.store(out.waiting().div_ceil(SAMPLES), SeqCst),
                Err(RecvTimeoutError::Disconnected) => return,
            }
        });
        Ok(Box::new(Playing { send, queued, inside }))
    }
}

enum Order {
    Play(Vec<u8>),
    Loud(bool),
}

struct Playing {
    send: Sender<Order>,
    /// Packets not yet handed to the phone, and those it has not played.
    queued: Arc<AtomicUsize>,
    inside: Arc<AtomicUsize>,
}

impl Speaker for Playing {
    fn push(&mut self, opus: &[u8]) {
        self.queued.fetch_add(1, SeqCst);
        let _ = self.send.send(Order::Play(opus.to_vec()));
    }
    fn waiting(&self) -> usize {
        self.queued.load(SeqCst) + self.inside.load(SeqCst)
    }
    fn set_loud(&mut self, on: bool) {
        let _ = self.send.send(Order::Loud(on));
    }
}

/// The camera. A photo taken while its preview runs is the preview's next picture: a phone opens a
/// camera only once.
#[derive(Default)]
pub struct Lens(Arc<Mutex<Watching>>);

#[derive(Default)]
struct Watching {
    /// Previews running now.
    count: usize,
    waiting: Vec<Sender<Frame>>,
}

fn lock(w: &Mutex<Watching>) -> MutexGuard<'_, Watching> {
    w.lock().unwrap_or_else(|e| e.into_inner())
}

fn frame(p: &min_ui::Image) -> Frame {
    let (width, height, rgba) = p.pixels();
    Frame { width, height, rgba: rgba.to_vec() }
}

impl Camera for Lens {
    fn permit(&self) -> Permit {
        permit("camera")
    }
    fn ask(&self, done: Answer) {
        ask("camera", done)
    }
    fn photo(&self, facing: Facing) -> Result<Frame> {
        let (send, got) = channel();
        let watched = {
            let mut w = lock(&self.0);
            if w.count > 0 {
                w.waiting.push(send.clone());
            }
            w.count > 0
        };
        let mut left = SETTLE;
        let _camera = if watched {
            None
        } else {
            Some(
                phone::camera(facing == Facing::Front, WIDE, move |p| {
                    left = left.saturating_sub(1);
                    if let Some(p) = p.filter(|_| left == 0) {
                        let _ = send.send(frame(&p));
                    }
                })
                .map_err(fault)?,
            )
        };
        got.recv_timeout(PATIENCE).map_err(|_| Fault::Other("The camera gave no picture. Another app may be using it.".into()))
    }
    fn watch(&self, facing: Facing, mut on_frame: Box<dyn FnMut(Frame) + Send>) -> Result<Stop> {
        let all = self.0.clone();
        let running = phone::camera(facing == Facing::Front, WIDE, move |p| {
            let Some(p) = p else { return };
            let frame = frame(&p);
            for w in std::mem::take(&mut lock(&all).waiting) {
                let _ = w.send(frame.clone());
            }
            on_frame(frame);
        })
        .map_err(fault)?;
        lock(&self.0).count += 1;
        let all = self.0.clone();
        Ok(Stop::new(move || {
            drop(running);
            let mut w = lock(&all);
            w.count -= 1;
            w.waiting.clear();
        }))
    }
}

pub struct Whereabouts;

fn fix(p: phone::Place) -> Fix {
    Fix { lat: p.lat, lon: p.lon, accuracy: p.accuracy, at: p.at }
}

impl Location for Whereabouts {
    fn permit(&self) -> Permit {
        permit("location")
    }
    fn ask(&self, done: Answer) {
        ask("location", done)
    }
    fn last(&self) -> Option<Fix> {
        phone::last_position().map(fix)
    }
    fn watch(&self, every: Duration, metres: f32, mut on_fix: Box<dyn FnMut(Fix) + Send>) -> Result<Stop> {
        phone::positions(every, metres, move |p| on_fix(fix(p))).map(stop).map_err(fault)
    }
}
