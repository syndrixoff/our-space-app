//! Photos and voice messages in the chat: bubbles, the viewer, taking, recording, saving a copy.

use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::rc::Rc;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::SeqCst};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

use min_ui::prelude::*;

use crate::ui::signal::{wake, Signal};

use crate::api::{Attachment, Facing, Fault, Frame, Message, MessageKind, Packet, Permit, Result, Stop};
use crate::ai::ears::{Ears, Stand};
use crate::guard::secret;
use crate::media::audio::{bands, level, Decoder, Encoder, SAMPLES};
use crate::media::cache::Cache;
use crate::media::{photo, wave};
use crate::theme;
use crate::ui::kit::icons;
use crate::ui::{language, Sol};

/// Longest sides of the pictures shown: in a bubble, in the viewer. `SQUARE` is the album's square.
const IN_BUBBLE: u32 = 520;
const LARGE: u32 = 1280;
const SQUARE: u32 = 192;
/// Voice limits: longest, shortest, most bytes.
const MAX_MS: u32 = 120_000;
const MIN_MS: u32 = 600;
const MAX_BYTES: usize = 290_000;
/// Length of one packet of sound.
const PACKET_MS: u32 = 20;

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

/// Draws the app again after a while. Ask from a view each time: when the page is gone, nobody asks
/// and it rests.
#[derive(Clone)]
pub struct Ticker {
    wake: Sender<()>,
    waiting: Arc<AtomicU64>,
}

impl Ticker {
    pub fn new() -> Self {
        Ticker { wake: wake(), waiting: Arc::default() }
    }
    pub fn after(&self, ms: u64) {
        let now = self.waiting.load(SeqCst);
        if now != 0 && now <= ms {
            return;
        }
        self.waiting.store(ms, SeqCst);
        let me = self.clone();
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(ms));
            me.waiting.store(0, SeqCst);
            me.wake.send(());
        });
    }
}

/// Holds something that goes on (microphone, camera) and lets go of it as soon as its view is no
/// longer drawn: nothing listens or looks behind a page that was left.
pub struct Held {
    seen: Arc<AtomicU64>,
    stop: Arc<Mutex<Option<Stop>>>,
}

impl Held {
    pub fn new(going: Stop) -> Self {
        let held = Held { seen: Arc::default(), stop: Arc::new(Mutex::new(Some(going))) };
        let (seen, stop, wake) = (held.seen.clone(), held.stop.clone(), wake());
        std::thread::spawn(move || loop {
            let before = seen.load(SeqCst);
            std::thread::sleep(Duration::from_millis(400));
            // Ask for a redraw: the view then says that it is still there.
            wake.send(());
            std::thread::sleep(Duration::from_millis(600));
            if lock(&stop).is_none() {
                break;
            }
            if seen.load(SeqCst) == before {
                let going = lock(&stop).take();
                drop(going);
                break;
            }
        });
        held
    }
    pub fn still_shown(&self) {
        self.seen.fetch_add(1, SeqCst);
    }
    pub fn stopped(&self) -> bool {
        lock(&self.stop).is_none()
    }
}

impl Drop for Held {
    fn drop(&mut self) {
        let going = lock(&self.stop).take();
        drop(going);
    }
}

/// A voice message as it is being recorded.
#[derive(Default)]
pub struct Take {
    data: Vec<u8>,
    levels: Vec<f32>,
    /// Loudness of the packets since the last bar.
    part: Vec<f32>,
    packets: u32,
    /// The time or size limit was reached: send it.
    pub full: bool,
}

impl Take {
    pub fn push(&mut self, packet: &Packet) {
        if self.full || packet.opus.is_empty() || packet.opus.len() > 0xffff {
            return;
        }
        if self.data.len() + 2 + packet.opus.len() > MAX_BYTES {
            self.full = true;
            return;
        }
        self.data.extend((packet.opus.len() as u16).to_be_bytes());
        self.data.extend(&packet.opus);
        self.packets += 1;
        self.part.push(packet.level.clamp(0.0, 1.0));
        // One bar per 100 ms.
        if self.part.len() == 5 {
            self.levels.push(self.part.drain(..).sum::<f32>() / 5.0);
        }
        self.full = self.ms() >= MAX_MS;
    }
    pub fn ms(&self) -> u32 {
        self.packets * PACKET_MS
    }
    /// `None`: too short to have been meant.
    pub fn finish(mut self) -> Option<Attachment> {
        if self.ms() < MIN_MS {
            return None;
        }
        if !self.part.is_empty() {
            self.levels.push(self.part.iter().sum::<f32>() / self.part.len() as f32);
        }
        Some(Attachment { uid: String::new(), kind: MessageKind::Voice, ms: self.ms(), width: 0, height: 0, wave: wave::encode(&self.levels), data: self.data })
    }
}

/// The packets of a voice message; a torn end is left out.
pub fn packets(mut data: &[u8]) -> Vec<Vec<u8>> {
    let mut out = Vec::new();
    while let [a, b, rest @ ..] = data {
        let len = usize::from(u16::from_be_bytes([*a, *b]));
        if len == 0 || len > rest.len() {
            break;
        }
        out.push(rest[..len].to_vec());
        data = &rest[len..];
    }
    out
}

/// The sound of a voice message as the models want it: one channel at 16 kHz, from -1 to 1.
pub fn loose(data: &[u8]) -> Option<Vec<f32>> {
    let mut decoder = Decoder::new()?;
    Some(packets(data).iter().flat_map(|p| decoder.unpack(p)).map(|s| f32::from(s) / 32768.0).collect())
}

/// A recorded message once more, without its noise.
fn cleaned(ears: &Ears, data: &[u8], going: &(dyn Fn() -> bool + Sync)) -> Result<Attachment> {
    let sound = loose(data).ok_or(Fault::Damaged)?;
    pack(&ears.clean(&sound, going)?).ok_or(Fault::Damaged)
}

/// Makes a voice message of sound at 16 kHz.
fn pack(sound: &[f32]) -> Option<Attachment> {
    let (mut encoder, mut take) = (Encoder::new()?, Take::default());
    for part in sound.chunks_exact(SAMPLES) {
        let part: Vec<i16> = part.iter().map(|s| (s * 32768.0).clamp(-32768.0, 32767.0) as i16).collect();
        take.push(&Packet { opus: encoder.pack(&part)?, level: level(&part), bands: bands(&part) });
    }
    take.finish()
}

/// `1:05`
pub fn clock(ms: u32) -> String {
    let s = ms / 1000;
    format!("{}:{:02}", s / 60, s % 60)
}

/// The middle of the picture as a square.
fn square(frame: &Frame) -> Frame {
    let side = frame.width.min(frame.height);
    let (x, y) = ((frame.width - side) / 2, (frame.height - side) / 2);
    let row = |r: u32| &frame.rgba[((y + r) * frame.width + x) as usize * 4..][..side as usize * 4];
    photo::scaled(&Frame { width: side, height: side, rgba: (0..side).flat_map(|r| row(r).to_vec()).collect() }, SQUARE)
}

fn picture(frame: &Frame) -> Image {
    Image::from_rgba(frame.width, frame.height, frame.rgba.clone())
}

struct Playing {
    uid: String,
    number: u64,
    total: usize,
    stop: Arc<AtomicBool>,
}

impl Drop for Playing {
    fn drop(&mut self) {
        self.stop.store(true, SeqCst);
    }
}

struct Recording {
    take: Arc<Mutex<Take>>,
    held: Held,
}

/// A message whose noise is being taken out before it is sent.
struct Cleaning {
    original: Attachment,
    going: Arc<AtomicBool>,
}

impl Drop for Cleaning {
    fn drop(&mut self) {
        self.going.store(false, SeqCst);
    }
}

// ---------------------------------------------------------------- camera

/// The in-app camera: a preview, a button, "Retake" and "Send". The picture is only ever in memory.
#[derive(Clone)]
pub struct Shoot(Rc<ShootState>);

struct ShootState {
    open: Signal<bool>,
    preview: Signal<Option<Frame>>,
    taken: Signal<Option<Arc<Frame>>>,
    busy: Signal<bool>,
    live: RefCell<Option<Held>>,
}

impl Shoot {
    pub fn new() -> Self {
        Shoot(Rc::new(ShootState { open: Signal::new(false), preview: Signal::new(None), taken: Signal::new(None), busy: Signal::new(false), live: RefCell::new(None) }))
    }

    pub fn start(&self, sol: &Sol) {
        let camera = sol.parts.camera.clone();
        match camera.permit() {
            Permit::Absent => toast("This device has no camera that Sol can use."),
            Permit::Denied => toast(Fault::NotAllowed.to_string()),
            Permit::Ask => {
                camera.ask(Box::new(|_| ()));
                toast("Allow the camera, then try again.");
            }
            Permit::Granted => {
                let s = &self.0;
                s.taken.set(None);
                s.preview.set(None);
                s.busy.set(false);
                s.open.set(true);
                let show = s.preview.sender();
                match camera.watch(Facing::Back, Box::new(move |f| show.send(Some(photo::scaled(&f, 360))))) {
                    Ok(going) => *s.live.borrow_mut() = Some(Held::new(going)),
                    Err(e) => toast(e.to_string()),
                }
            }
        }
    }

    fn close(&self) {
        self.0.open.set(false);
        self.0.live.borrow_mut().take();
        self.0.taken.set(None);
        self.0.preview.set(None);
    }

    /// The camera over the page while it is open; `done` gets the picture to send.
    pub fn view(&self, sol: &Sol, done: Rc<dyn Fn(Frame)>) -> Option<View> {
        let s = &self.0;
        if !s.open.get() {
            if s.live.borrow().is_some() {
                self.close();
            }
            return None;
        }
        if let Some(live) = &*s.live.borrow() {
            live.still_shown();
        }
        let taken = s.taken.get();
        let shown = match &taken {
            Some(f) => image(&picture(&photo::scaled(f, 360))).width(270.0).alt("The photo"),
            None => s.preview.with(|p| p.as_ref().map(|f| image(&picture(f)).width(270.0).alt("Camera preview"))).unwrap_or_else(|| text("Starting the camera…").muted()),
        };
        let close = self.clone();
        let cancel = button("Cancel").ghost().on_click(move || close.close());
        let buttons = match taken {
            Some(frame) => {
                let (again, send) = (s.taken.clone(), self.clone());
                row((
                    cancel,
                    spacer(),
                    button("Retake").on_click(move || again.set(None)),
                    button("Send").primary().on_click(move || {
                        send.close();
                        done((*frame).clone());
                    }),
                ))
            }
            None => {
                let (camera, taken, busy, open) = (sol.parts.camera.clone(), s.taken.clone(), s.busy.clone(), s.open.clone());
                row((
                    cancel,
                    spacer(),
                    button("Take a photo").primary().busy(s.busy.get()).on_click(move || {
                        busy.set(true);
                        let (camera, taken, busy, open) = (camera.clone(), taken.clone(), busy.clone(), open.clone());
                        background(move || camera.photo(Facing::Back), move |got| {
                            busy.set(false);
                            match got {
                                Ok(frame) if open.get() => taken.set(Some(Arc::new(frame))),
                                Ok(_) => {}
                                Err(e) => toast(e.to_string()),
                            }
                        });
                    }),
                ))
            }
        };
        Some(dialog(&s.open, (heading("Camera"), col(shown).align(Align::Center), buttons.gap(8.0))))
    }
}

// ---------------------------------------------------------------- the chat's media

struct Inner {
    cache: Arc<Cache>,
    images: RefCell<HashMap<(String, u32), Image>>,
    loading: RefCell<HashSet<(String, u32)>>,
    /// Why a picture or a sound cannot be shown, by message id.
    failed: RefCell<HashMap<String, String>>,
    /// Something was loaded: draw again.
    loaded: Signal<u32>,
    ticker: Ticker,
    playing: RefCell<Option<Playing>>,
    /// Which playing (its number) has sent how many packets.
    progress: Signal<(u64, usize)>,
    played: std::cell::Cell<u64>,
    recording: RefCell<Option<Recording>>,
    cleaning: RefCell<Option<Cleaning>>,
    asking_photo: Signal<bool>,
    camera: Shoot,
    viewing: Signal<Option<String>>,
    viewer: Signal<bool>,
    zoomed: Signal<bool>,
    sideways: Signal<f32>,
    saving: Signal<bool>,
    code: Signal<String>,
    wrong: Signal<bool>,
    checking: Signal<bool>,
    /// Words made out of voice messages, by message id; `None` while it listens. Never kept on disk.
    words: Signal<HashMap<String, Option<String>>>,
    /// A picked file whose picture is now in Sol.
    original: Signal<Option<PathBuf>>,
    asking_original: Signal<bool>,
}

/// Held by the chat page and by the photo album. Dropping it stops playing and recording.
#[derive(Clone)]
pub struct Media(Rc<Inner>);

/// Sends a voice message or a photo; false with a note when it could not be.
fn send(sol: &Sol, attachment: Attachment) -> bool {
    match sol.chat().and_then(|c| c.send_media(attachment)) {
        Ok(_) => true,
        Err(e) => {
            toast(format!("Couldn't send that. {e}"));
            false
        }
    }
}

/// Makes a picture ready off the window's thread and sends it; `sent` runs when it is stored.
fn send_photo(sol: &Sol, frame: impl FnOnce() -> Result<Frame> + Send + 'static, sent: impl FnOnce() + 'static) {
    toast("Preparing photo…");
    let sol = sol.clone();
    background(move || frame().and_then(|f| photo::prepare(&f)), move |ready| match ready {
        Ok(r) => {
            let a = Attachment { uid: String::new(), kind: MessageKind::Photo, ms: 0, width: r.width, height: r.height, wave: String::new(), data: r.file };
            if send(&sol, a) {
                sent();
            }
        }
        Err(e) => toast(format!("Couldn't open that photo. {e}")),
    });
}

impl Media {
    pub fn new(sol: &Sol) -> Self {
        Media(Rc::new(Inner {
            cache: sol.session.cache(),
            images: RefCell::default(),
            loading: RefCell::default(),
            failed: RefCell::default(),
            loaded: Signal::new(0),
            ticker: Ticker::new(),
            playing: RefCell::new(None),
            progress: Signal::new((0, 0)),
            played: Default::default(),
            recording: RefCell::new(None),
            cleaning: RefCell::new(None),
            asking_photo: Signal::new(false),
            camera: Shoot::new(),
            viewing: Signal::new(None),
            viewer: Signal::new(false),
            zoomed: Signal::new(false),
            sideways: Signal::new(0.0),
            saving: Signal::new(false),
            code: Signal::new(String::new()),
            wrong: Signal::new(false),
            checking: Signal::new(false),
            words: Signal::new(HashMap::new()),
            original: Signal::new(None),
            asking_original: Signal::new(false),
        }))
    }

    /// Reads the file of a message, and opens its picture when `side` is not 0, off the window's thread.
    fn load(&self, sol: &Sol, uid: &str, side: u32) {
        let key = (uid.to_string(), side);
        if self.0.failed.borrow().contains_key(uid) || !self.0.loading.borrow_mut().insert(key.clone()) {
            return;
        }
        let Ok(store) = sol.store() else { return };
        let have = self.0.cache.attachment(uid);
        let me = self.clone();
        let id = key.0.clone();
        background(
            move || {
                let file = match have {
                    Some(a) => a,
                    None => Arc::new(store.attachment(&id)?.ok_or(Fault::Other("It is not here.".into()))?),
                };
                let frame = match side {
                    0 => None,
                    SQUARE => Some(square(&photo::open(&file.data)?)),
                    _ => Some(photo::scaled(&photo::open(&file.data)?, side)),
                };
                Ok::<_, Fault>((file, frame))
            },
            move |got| {
                let s = &me.0;
                s.loading.borrow_mut().remove(&key);
                match got {
                    Ok((file, frame)) => {
                        s.cache.put_attachment(file);
                        if let Some(f) = frame {
                            s.cache.put_picture(&key.0, key.1, Arc::new(f));
                        }
                    }
                    Err(e) => {
                        s.failed.borrow_mut().insert(key.0, e.to_string());
                    }
                }
                s.loaded.update(|n| *n += 1);
            },
        );
    }

    fn file(&self, sol: &Sol, uid: &str) -> Option<Arc<Attachment>> {
        let file = self.0.cache.attachment(uid);
        if file.is_none() {
            self.load(sol, uid, 0);
        }
        file
    }

    fn image(&self, sol: &Sol, uid: &str, side: u32) -> Option<Image> {
        let key = (uid.to_string(), side);
        match self.0.cache.picture(uid, side) {
            Some(f) => Some(self.0.images.borrow_mut().entry(key).or_insert_with(|| picture(&f)).clone()),
            None => {
                self.0.images.borrow_mut().remove(&key);
                self.load(sol, uid, side);
                None
            }
        }
    }

    fn why_not(&self, uid: &str) -> Option<String> {
        self.0.failed.borrow().get(uid).cloned()
    }

    fn open_viewer(&self, uid: &str) {
        self.0.viewing.set(Some(uid.to_string()));
        self.0.zoomed.set(false);
        self.0.sideways.set(0.0);
        self.0.viewer.set(true);
    }

    /// Starts the message, or stops it when it is the one playing.
    fn toggle(&self, sol: &Sol, file: &Attachment) {
        let same = self.0.playing.borrow().as_ref().is_some_and(|p| p.uid == file.uid && !self.over_at(p));
        self.stop_playing();
        if same {
            return;
        }
        let packets = packets(&file.data);
        let mut speaker = match sol.parts.audio.speaker(false) {
            Ok(s) => s,
            Err(e) => return toast(e.to_string()),
        };
        let number = self.0.played.get() + 1;
        self.0.played.set(number);
        let stop = Arc::new(AtomicBool::new(false));
        *self.0.playing.borrow_mut() = Some(Playing { uid: file.uid.clone(), number, total: packets.len(), stop: stop.clone() });
        self.0.progress.set((number, 0));
        let tell = self.0.progress.sender();
        std::thread::spawn(move || {
            for (i, p) in packets.iter().enumerate() {
                while speaker.waiting() > 5 && !stop.load(SeqCst) {
                    std::thread::sleep(Duration::from_millis(10));
                }
                if stop.load(SeqCst) {
                    return;
                }
                speaker.push(p);
                std::thread::sleep(Duration::from_millis(u64::from(PACKET_MS)));
                if !stop.load(SeqCst) && (i % 5 == 4 || i + 1 == packets.len()) {
                    tell.send((number, i + 1));
                }
            }
            while speaker.waiting() > 0 && !stop.load(SeqCst) {
                std::thread::sleep(Duration::from_millis(10));
            }
        });
    }

    fn over_at(&self, p: &Playing) -> bool {
        let (number, sent) = self.0.progress.get();
        number == p.number && sent >= p.total
    }

    pub fn stop_playing(&self) {
        self.0.playing.borrow_mut().take();
    }

    /// How far the message has played, 0 to 1; `None` when it is not playing.
    fn played(&self, uid: &str) -> Option<f32> {
        let playing = self.0.playing.borrow();
        let p = playing.as_ref().filter(|p| p.uid == uid && !self.over_at(p))?;
        let (number, sent) = self.0.progress.get();
        Some(if number == p.number { sent as f32 / p.total.max(1) as f32 } else { 0.0 })
    }

    fn voice(&self, sol: &Sol, uid: &str, ink: Color) -> View {
        let file = self.file(sol, uid);
        if let Some(why) = self.why_not(uid) {
            return text(why).size(14.0).color(ink);
        }
        let done = self.played(uid);
        let bars = wave::decode(file.as_ref().map_or("", |f| &f.wave));
        let ms = file.as_ref().map_or(0, |f| f.ms);
        let left = done.map_or(ms, |d| (ms as f32 * (1.0 - d)) as u32);
        let play = match file {
            Some(file) => {
                let (me, sol, name) = (self.clone(), sol.clone(), if done.is_some() { "Pause" } else { "Play" });
                let shape = if done.is_some() { "M7 5h3v14H7zM14 5h3v14h-3z" } else { "M8 5v14l11-7z" };
                col(icon(shape).size(22.0).color(ink).alt(name)).center().width(40.0).height(40.0).radius(20.0).bg(Color { a: 36, ..ink }).on_click(move || me.toggle(&sol, &file))
            }
            None => col(spinner()).center().width(40.0).height(40.0),
        };
        let wave = canvas(move |c| {
            let step = c.width / bars.len() as f32;
            for (i, level) in bars.iter().enumerate() {
                let h = (0.12 + 0.88 * level) * (c.height - 3.0);
                let x = i as f32 * step + step / 2.0;
                let played = (i as f32 + 0.5) / bars.len() as f32 <= done.unwrap_or(0.0);
                let colour = if played { ink } else { Color { a: 110, ..ink } };
                c.line((x, (c.height - h) / 2.0), (x, (c.height + h) / 2.0), 2.5, colour);
            }
        });
        let line = row((play, wave.height(28.0).width(140.0), text(clock(left)).size(13.0).color(ink).width(34.0))).gap(8.0);
        col((line, self.words(sol, uid, ink))).gap(4.0)
    }

    /// Under a voice message: its words, or the way to them once the model is there.
    fn words(&self, sol: &Sol, uid: &str, ink: Color) -> Option<View> {
        if sol.ears.stand() != Stand::Ready {
            return None;
        }
        let small = |words: &str| text(words).size(13.0).color(ink);
        match self.0.words.with(|w| w.get(uid).cloned()) {
            Some(Some(words)) => Some(text(if words.is_empty() { "No words in it.".into() } else { words }).size(15.0).color(ink).width(230.0)),
            Some(None) => Some(small("Listening…")),
            None => {
                let (sol, uid, all) = (sol.clone(), uid.to_string(), self.0.words.clone());
                Some(small("Show words").underline().on_click(move || {
                    let Ok(store) = sol.store() else { return };
                    all.update(|w| {
                        w.insert(uid.clone(), None);
                    });
                    let (ears, language) = (sol.ears.clone(), language::chosen(&sol).map(|l| l.0));
                    let (all, id, file) = (all.clone(), uid.clone(), uid.clone());
                    background(
                        move || {
                            let file = store.attachment(&file)?.ok_or(Fault::Damaged)?;
                            ears.words(&loose(&file.data).ok_or(Fault::Damaged)?, language)
                        },
                        move |heard| match heard {
                            Ok(words) => all.update(|w| {
                                w.insert(id, Some(words));
                            }),
                            Err(e) => {
                                all.update(|w| {
                                    w.remove(&id);
                                });
                                toast(e.to_string());
                            }
                        },
                    );
                }))
            }
        }
    }

    /// What is inside the bubble of a voice message or a photo.
    pub fn inside(&self, sol: &Sol, message: &Message) -> View {
        let p = theme::now();
        let ink = if message.from_me { p.on_mine } else { p.on_theirs };
        let Some(uid) = message.uid.as_deref().filter(|_| !message.media_missing) else {
            return text("Media not imported").size(14.0).color(ink);
        };
        if message.kind == MessageKind::Voice {
            return self.voice(sol, uid, ink);
        }
        let image_there = self.image(sol, uid, IN_BUBBLE);
        match (image_there, self.why_not(uid)) {
            (Some(img), _) => {
                let (w, h) = img.size();
                // At most 220 wide and 260 high.
                let width = 220.0f32.min(260.0 * w as f32 / h.max(1) as f32);
                let (me, uid) = (self.clone(), uid.to_string());
                col(image(&img).width(width).radius(12.0).alt("Photo")).align(Align::Center).on_click(move || me.open_viewer(&uid))
            }
            (None, Some(why)) => text(why).size(14.0).color(ink),
            (None, None) => col(spinner()).center().width(160.0).height(120.0),
        }
    }

    /// A small square picture for the album; a click opens the viewer.
    pub fn thumbnail(&self, sol: &Sol, message: &Message) -> View {
        let Some(uid) = message.uid.as_deref().filter(|_| !message.media_missing) else {
            return text("Media not imported").muted();
        };
        let image_there = self.image(sol, uid, SQUARE);
        let inside = match (image_there, self.why_not(uid)) {
            (Some(img), _) => image(&img).width(96.0).radius(10.0).alt("Photo"),
            (None, Some(why)) => text(why).size(11.0).muted().width(96.0),
            (None, None) => col(spinner()).center().width(96.0).height(96.0),
        };
        let (me, uid) = (self.clone(), uid.to_string());
        col(inside).on_click(move || me.open_viewer(&uid))
    }

    fn viewer(&self, sol: &Sol) -> Option<View> {
        let s = &self.0;
        let uid = s.viewing.get()?;
        if !s.viewer.get() {
            s.viewing.set(None);
            s.saving.set(false);
            return None;
        }
        let zoomed = s.zoomed.get();
        let shown = match (self.image(sol, &uid, LARGE), self.why_not(&uid)) {
            (Some(img), _) => {
                let zoom = s.zoomed.clone();
                let width = if zoomed { 700.0 } else { 280.0 };
                scroll_x(&s.sideways, image(&img).width(width).alt("Photo").on_click(move || zoom.toggle()))
            }
            (None, Some(why)) => text(why),
            (None, None) => col(spinner()).center().height(200.0),
        };
        let (close, zoom, saving, code, wrong) = (s.viewer.clone(), s.zoomed.clone(), s.saving.clone(), s.code.clone(), s.wrong.clone());
        let buttons = row((
            button("Close").ghost().on_click(move || close.set(false)),
            spacer(),
            button(if zoomed { "Smaller" } else { "Larger" }).ghost().on_click(move || zoom.toggle()),
            button("Save a copy").on_click(move || {
                code.set(String::new());
                wrong.set(false);
                saving.set(true);
            }),
        ));
        Some(dialog(&s.viewer, (buttons.gap(8.0), shown)))
    }

    /// Saving takes a copy out of Sol, so it asks for the secret code first.
    fn save_question(&self, sol: &Sol) -> Option<View> {
        let s = &self.0;
        let uid = s.viewing.get()?;
        if !s.saving.get() {
            return None;
        }
        let typed = s.code.get();
        let (me, sol, close) = (self.clone(), sol.clone(), s.saving.clone());
        let save = move || {
            let typed = me.0.code.get();
            if !secret::is_valid(&typed) || me.0.checking.get() {
                return;
            }
            me.0.checking.set(true);
            let (me, sol_now, uid) = (me.clone(), sol.clone(), uid.clone());
            sol.try_code(&typed, move |right| {
                let s = &me.0;
                s.checking.set(false);
                s.code.set(String::new());
                s.wrong.set(!right);
                if right {
                    s.saving.set(false);
                    match me.file(&sol_now, &uid) {
                        Some(file) => {
                            sol_now.picking();
                            save_file(&photo::copy_name(sol_now.parts.clock.now()), file.data.clone(), |_| toast("Saved."))
                        }
                        None => toast("Couldn't save it."),
                    }
                }
            });
        };
        let enter = save.clone();
        Some(dialog(&s.saving, (
            heading("Save a copy?"),
            text("The copy leaves Sol: anyone who opens the folder you save it in can see it, and so can other apps. Type your secret code to save it."),
            password(&s.code, "Secret code").on_submit(enter),
            s.wrong.get().then(|| text("That's not the code.").color(theme::now().danger)),
            row((
                button("Cancel").ghost().on_click(move || close.set(false)),
                spacer(),
                button("Save").primary().busy(s.checking.get()).disabled(!secret::is_valid(&typed)).on_click(save),
            )),
        )))
    }

    fn photo_question(&self, sol: &Sol) -> Option<View> {
        let s = &self.0;
        if !s.asking_photo.get() {
            return None;
        }
        let camera = (sol.parts.camera.permit() != Permit::Absent).then(|| {
            let (ask, shoot, sol) = (s.asking_photo.clone(), s.camera.clone(), sol.clone());
            button("Take a photo").primary().on_click(move || {
                ask.set(false);
                shoot.start(&sol);
            })
        });
        let why = if camera.is_some() { "Take it here and it's only ever in this app, never in your gallery." } else { "This device has no camera that Sol can use." };
        let (ask, me, sol) = (s.asking_photo.clone(), self.clone(), sol.clone());
        let gallery = button("From the gallery").on_click(move || {
            ask.set(false);
            let (me, sol) = (me.clone(), sol.clone());
            sol.picking();
            open_file("png jpg jpeg", move |file| {
                let path = file.path().map(PathBuf::from);
                let me = me.clone();
                send_photo(&sol, move || photo::open(&file.read().map_err(Fault::Other)?), move || {
                    if let Some(path) = path {
                        me.0.original.set(Some(path));
                        me.0.asking_original.set(true);
                    }
                });
            });
        });
        Some(dialog(&s.asking_photo, (heading("Add a photo"), text(why), camera, gallery)))
    }

    fn original_question(&self) -> Option<View> {
        let s = &self.0;
        let path = s.original.get()?;
        if !s.asking_original.get() {
            s.original.set(None);
            return None;
        }
        let (keep, delete) = (s.asking_original.clone(), s.asking_original.clone());
        Some(dialog(&s.asking_original, (
            heading("Delete the original?"),
            text("The photo is kept in this app now. Delete the file you picked, so it is only here? This cannot be undone."),
            row((
                button("Keep it").ghost().on_click(move || keep.set(false)),
                spacer(),
                button("Delete original").danger().on_click(move || {
                    delete.set(false);
                    match std::fs::remove_file(&path) {
                        Ok(()) => toast("Original deleted."),
                        Err(_) => toast("Sol could not delete it. You can delete it yourself."),
                    }
                }),
            )),
        )))
    }

    /// Lies over the page while a photo or a question is open. Put it last in the page.
    pub fn over(&self, sol: &Sol) -> Option<View> {
        let shot = {
            let sol_now = sol.clone();
            self.0.camera.view(sol, Rc::new(move |frame: Frame| send_photo(&sol_now, move || Ok(frame), || ())))
        };
        let open: Vec<View> = [self.viewer(sol), self.save_question(sol), self.photo_question(sol), shot, self.original_question()].into_iter().flatten().collect();
        (!open.is_empty()).then(|| col(open))
    }

    /// The recording bar while recording, in place of the text field.
    pub fn recording(&self, sol: &Sol) -> Option<View> {
        if self.0.cleaning.borrow().is_some() {
            return Some(self.cleaning(sol));
        }
        let (ms, full, levels) = {
            let recording = self.0.recording.borrow();
            let r = recording.as_ref()?;
            if r.held.stopped() {
                drop(recording);
                // The page was left: what was recorded is thrown away.
                self.0.recording.borrow_mut().take();
                return None;
            }
            r.held.still_shown();
            let take = lock(&r.take);
            (take.ms(), take.full, take.levels[take.levels.len().saturating_sub(28)..].to_vec())
        };
        if full {
            self.finish_recording(sol);
            return None;
        }
        self.0.ticker.after(100);
        let p = theme::now();
        let meter = canvas(move |c| {
            for (i, v) in levels.iter().rev().enumerate() {
                let x = c.width - (i as f32 + 0.5) * 6.0;
                if x < 0.0 {
                    break;
                }
                let h = (0.12 + 0.88 * v) * (c.height - 3.0);
                c.line((x, (c.height - h) / 2.0), (x, (c.height + h) / 2.0), 3.0, if p.flat { p.on_theirs } else { p.on_accent });
            }
        });
        let (me, me_send, me_clean, sol_clean, sol) = (self.clone(), self.clone(), self.clone(), sol.clone(), sol.clone());
        let (ground, ink) = if p.flat { (p.theirs, p.on_theirs) } else { (p.accent, p.on_accent) };
        let round = |path: &str, name: &str, ink: Color| col(icon(path).size(20.0).color(ink)).center().align(Align::Center).width(40.0).height(40.0).radius(20.0).alt(name).tooltip(name);
        let discard = round(icons::TRASH, "Discard", ink).on_click(move || {
            me.0.recording.borrow_mut().take();
        });
        let send = round(icons::SEND, "Send", ground).bg(ink).on_click(move || me_send.finish_recording(&sol));
        let clean = (sol_clean.ears.cleaner_files.stand() == Stand::Ready).then(|| {
            text("Clean").size(14.0).color(ink).pad_xy(8.0, 10.0).alt("Take out the noise, then send").on_click(move || me_clean.clean_and_send(&sol_clean))
        });
        Some(row((discard, meter.height(28.0).grow(), text(clock(ms)).size(14.0).color(ink).width(40.0), clean, send)).gap(8.0).pad_xy(6.0, 4.0).height(48.0).radius(24.0).bg(ground))
    }

    fn finish_recording(&self, sol: &Sol) {
        if let Some(a) = self.recorded() {
            send(sol, a);
        }
    }

    /// Ends the recording and gives what was said.
    fn recorded(&self) -> Option<Attachment> {
        let r = self.0.recording.borrow_mut().take()?;
        // The microphone stops first.
        drop(r.held);
        let said = std::mem::take(&mut *lock(&r.take)).finish();
        if said.is_none() {
            toast("Too short. Tap the mic and talk.");
        }
        said
    }

    fn clean_and_send(&self, sol: &Sol) {
        let Some(original) = self.recorded() else { return };
        let (going, data, ears) = (Arc::new(AtomicBool::new(true)), original.data.clone(), sol.ears.clone());
        *self.0.cleaning.borrow_mut() = Some(Cleaning { original, going: going.clone() });
        self.0.loaded.update(|n| *n += 1);
        let (go, inner, sol) = (going.clone(), Rc::downgrade(&self.0), sol.clone());
        background(
            move || cleaned(&ears, &data, &|| go.load(SeqCst)),
            move |made| {
                // Sent as it was, thrown away, or the page is gone.
                let Some(inner) = inner.upgrade().filter(|_| going.load(SeqCst)) else { return };
                let Some(waiting) = inner.cleaning.borrow_mut().take() else { return };
                inner.loaded.update(|n| *n += 1);
                match made {
                    Ok(a) => {
                        send(&sol, a);
                    }
                    Err(e) => {
                        toast(format!("{e} It was sent as you recorded it."));
                        send(&sol, waiting.original.clone());
                    }
                }
            },
        );
    }

    /// The bar while noise is taken out: the message can still go as it is, or not at all.
    fn cleaning(&self, sol: &Sol) -> View {
        let p = theme::now();
        let (ground, ink) = if p.flat { (p.theirs, p.on_theirs) } else { (p.accent, p.on_accent) };
        let (me, me_now, sol) = (self.clone(), self.clone(), sol.clone());
        let end = |m: &Media| {
            let waiting = m.0.cleaning.borrow_mut().take();
            m.0.loaded.update(|n| *n += 1);
            waiting
        };
        let discard = col(icon(icons::TRASH).size(20.0).color(ink)).center().align(Align::Center).width(40.0).height(40.0).alt("Discard").on_click(move || drop(end(&me)));
        let now = text("Send as it is").size(14.0).color(ink).pad_xy(8.0, 10.0).on_click(move || {
            if let Some(w) = end(&me_now) {
                send(&sol, w.original.clone());
            }
        });
        row((discard, text("Taking out the noise…").size(14.0).color(ink).grow(), now)).gap(8.0).pad_xy(6.0, 4.0).height(48.0).radius(24.0).bg(ground).align(Align::Center)
    }

    pub fn start_recording(&self, sol: &Sol) {
        if self.0.recording.borrow().is_some() {
            return;
        }
        let audio = sol.parts.audio.clone();
        match audio.permit() {
            Permit::Absent => return toast("This device cannot record sound."),
            Permit::Denied => return toast(Fault::NotAllowed.to_string()),
            Permit::Ask => {
                audio.ask(Box::new(|_| ()));
                return toast("Allow the microphone, then tap it again.");
            }
            Permit::Granted => {}
        }
        self.stop_playing();
        let take = Arc::new(Mutex::new(Take::default()));
        let into = take.clone();
        match audio.record(Box::new(move |p| lock(&into).push(&p))) {
            Ok(going) => {
                *self.0.recording.borrow_mut() = Some(Recording { take, held: Held::new(going) });
                self.0.ticker.after(100);
            }
            Err(e) => toast(e.to_string()),
        }
    }

    /// Asks "Take a photo" or "From the gallery" and sends it.
    pub fn add_photo(&self, _sol: &Sol) {
        self.0.asking_photo.set(true);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::{self, MemoryChat, SilentAudio};
    use crate::api::{Audio, Chat};

    fn packet(level: f32, len: usize) -> Packet {
        Packet { opus: vec![7; len], level, bands: Default::default() }
    }

    #[test]
    fn a_recording_is_cut_into_packets_and_bars() {
        let mic = SilentAudio::default();
        let take = Arc::new(Mutex::new(Take::default()));
        let into = take.clone();
        let going = mic.record(Box::new(move |p| lock(&into).push(&p))).unwrap();
        for i in 0..40 {
            assert!(mic.hear(packet(if i < 20 { 0.1 } else { 0.8 }, 3)));
        }
        drop(going);
        assert!(!mic.hear(packet(1.0, 3)));
        let a = std::mem::take(&mut *lock(&take)).finish().unwrap();
        assert_eq!((a.kind, a.ms, a.wave.len(), a.data.len()), (MessageKind::Voice, 800, 40, 200));
        assert!(a.wave.starts_with('1') && a.wave.ends_with('f'), "{}", a.wave);
        assert_eq!(packets(&a.data), vec![vec![7; 3]; 40]);
    }

    #[test]
    fn too_short_is_nothing_and_the_limits_end_it() {
        let mut t = Take::default();
        (0..29).for_each(|_| t.push(&packet(0.5, 1)));
        assert_eq!(t.ms(), 580);
        assert!(t.finish().is_none());

        let mut long = Take::default();
        (0..7000).for_each(|_| long.push(&packet(0.5, 1)));
        assert_eq!((long.ms(), long.full), (MAX_MS, true));

        let mut big = Take::default();
        (0..200).for_each(|_| big.push(&packet(0.5, 2000)));
        assert!(big.full && big.data.len() <= MAX_BYTES);

        let mut odd = Take::default();
        odd.push(&packet(0.5, 0));
        odd.push(&packet(0.5, 70_000));
        assert_eq!(odd.ms(), 0);
    }

    #[test]
    fn torn_sound_stops_at_the_last_whole_packet() {
        assert_eq!(packets(&[0, 1, 9, 0, 2, 9]), vec![vec![9]]);
        assert_eq!(packets(&[0]), Vec::<Vec<u8>>::new());
        assert_eq!(packets(&[0, 0, 1]), Vec::<Vec<u8>>::new());
        assert_eq!(clock(0), "0:00");
        assert_eq!(clock(65_999), "1:05");
    }

    #[test]
    fn the_album_square_is_the_middle() {
        let frame = Frame { width: 4, height: 2, rgba: (0..8u8).flat_map(|i| [i, 0, 0, 255]).collect() };
        let s = square(&frame);
        assert_eq!((s.width, s.height), (2, 2));
        assert_eq!(s.rgba.chunks(4).map(|p| p[0]).collect::<Vec<_>>(), [1, 2, 5, 6]);
    }

    #[test]
    fn a_held_thing_stops_when_it_is_dropped() {
        let n = Arc::new(AtomicU64::new(0));
        let m = n.clone();
        let held = Held::new(Stop::new(move || {
            m.fetch_add(1, SeqCst);
        }));
        assert!(!held.stopped());
        drop(held);
        assert_eq!(n.load(SeqCst), 1);
    }

    #[test]
    fn sound_becomes_a_message_of_the_same_length() {
        let tone: Vec<f32> = (0..16_000).map(|i| (i as f32 * 0.2).sin() * if i < 8000 { 1.8 } else { 0.0 }).collect();
        let a = pack(&tone).unwrap();
        assert_eq!((a.kind, a.ms, packets(&a.data).len()), (MessageKind::Voice, 1000, 50));
        assert!(a.wave.starts_with(|c| c != '0') && a.wave.ends_with('0'), "{}", a.wave);
        assert!(pack(&tone[..3200]).is_none(), "too short");
    }

    /// `ISOLATOR` is the folder with the model and `noisy16.f32`.
    #[test]
    #[ignore = "needs the model"]
    fn noise_is_taken_out_of_a_message() {
        let folder = PathBuf::from(std::env::var("ISOLATOR").unwrap());
        let noisy: Vec<f32> = std::fs::read(folder.join("noisy16.f32")).unwrap().as_chunks::<4>().0.iter().map(|b| f32::from_le_bytes(*b)).collect();
        let ears = Ears::new(folder.clone(), fakes::parts(folder).transport);
        assert_eq!(ears.cleaner_files.stand(), Stand::Ready);
        let before = pack(&noisy).unwrap();
        let start = std::time::Instant::now();
        let after = cleaned(&ears, &before.data, &|| true).unwrap();
        println!("{} ms of sound in {:?}\n{}\n{}", before.ms, start.elapsed(), before.wave, after.wave);
        assert_eq!(after.ms, before.ms);
        let quietest = |a: &Attachment| {
            let mut parts: Vec<f32> = loose(&a.data).unwrap().chunks(1600).map(|c| c.iter().map(|s| s * s).sum::<f32>()).collect();
            parts.sort_by(f32::total_cmp);
            parts[parts.len() / 10]
        };
        assert!(quietest(&after) < quietest(&before) / 4.0, "the pauses are quieter");
        assert!(cleaned(&ears, &before.data, &|| false).is_err());
    }

    #[test]
    fn recording_and_sending_goes_through_the_chat() {
        let dir = crate::files::test_folder("ui-media");
        let parts = fakes::parts(dir.clone());
        let chat = MemoryChat::with_contact(Arc::new(fakes::MemoryStore::default()), parts.clock.clone(), "Ann");
        let mut take = Take::default();
        (0..40).for_each(|_| take.push(&packet(0.5, 4)));
        let uid = chat.send_media(take.finish().unwrap()).unwrap();
        let kept = chat.store().attachment(&uid).unwrap().unwrap();
        assert_eq!((kept.ms, packets(&kept.data).len()), (800, 40));
        let _ = std::fs::remove_dir_all(dir);
    }
}
