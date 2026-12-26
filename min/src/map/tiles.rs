//! Map pictures: from memory, from the store, or through the private network. Never directly.

use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::atomic::{AtomicU64, Ordering::SeqCst};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use crate::api::{Fault, Frame, LinkState, Store, Transport};
use crate::map::ink;
use crate::theme::Palette;

/// Must stay on the map.
pub const CREDIT: &str = "© OpenStreetMap contributors";

const HOST: &str = "tile.openstreetmap.org";
/// Largest tile file that is taken.
const MOST_BYTES: usize = 512 * 1024;
const MEMORY: usize = 48 * 1024 * 1024;
const AT_ONCE: usize = 2;
const PNG: [u8; 8] = [0x89, b'P', b'N', b'G', 13, 10, 26, 10];

type Key = (u8, u32, u32);

#[derive(Default)]
struct State {
    /// The colours the tiles in `ready` are painted in.
    colours: Option<Palette>,
    ready: HashMap<Key, Arc<Frame>>,
    oldest: VecDeque<Key>,
    bytes: usize,
    waiting: VecDeque<Key>,
    /// Waiting or being loaded.
    pending: HashSet<Key>,
    failed: HashMap<Key, Instant>,
    workers: usize,
}

struct Inner {
    store: Arc<dyn Store>,
    transport: Arc<dyn Transport>,
    on_ready: Box<dyn Fn() + Send + Sync>,
    state: Mutex<State>,
    came: AtomicU64,
    again_after: Duration,
}

pub struct Tiles(Arc<Inner>);

impl Tiles {
    /// `on_ready` runs on another thread when a tile has come.
    pub fn new(store: Arc<dyn Store>, transport: Arc<dyn Transport>, on_ready: Box<dyn Fn() + Send + Sync>) -> Self {
        Self::retrying(store, transport, on_ready, Duration::from_secs(4))
    }

    fn retrying(store: Arc<dyn Store>, transport: Arc<dyn Transport>, on_ready: Box<dyn Fn() + Send + Sync>, again_after: Duration) -> Self {
        Tiles(Arc::new(Inner { store, transport, on_ready, state: Mutex::default(), came: AtomicU64::new(0), again_after }))
    }

    /// Goes up with every tile that came.
    pub fn came(&self) -> u64 {
        self.0.came.load(SeqCst)
    }

    /// The tile if it is in memory. Loads nothing: for a coarser stand-in.
    pub fn peek(&self, z: u8, x: u32, y: u32) -> Option<Arc<Frame>> {
        self.0.lock().ready.get(&(z, x, y)).cloned()
    }

    /// The tile in the colours of the look if it is here. If not, starts loading it (at most two at a
    /// time, a failed one again after 4 seconds) and returns `None`.
    pub fn get(&self, z: u8, x: u32, y: u32, colours: &Palette) -> Option<Arc<Frame>> {
        let key = (z, x, y);
        let mut s = self.0.lock();
        if s.colours != Some(*colours) {
            s.colours = Some(*colours);
            s.ready.clear();
            s.oldest.clear();
            s.bytes = 0;
        }
        if let Some(f) = s.ready.get(&key) {
            return Some(f.clone());
        }
        if s.pending.contains(&key) || s.failed.get(&key).is_some_and(|t| t.elapsed() < self.0.again_after) {
            return None;
        }
        s.pending.insert(key);
        s.waiting.push_back(key);
        if s.workers < AT_ONCE {
            s.workers += 1;
            let inner = self.0.clone();
            std::thread::spawn(move || inner.work());
        }
        None
    }
}

impl Drop for Tiles {
    fn drop(&mut self) {
        self.0.lock().waiting.clear();
    }
}

impl Inner {
    fn lock(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn work(&self) {
        loop {
            let (key, colours) = {
                let mut s = self.lock();
                // The newest first: it is what is on screen now.
                match (s.waiting.pop_back(), s.colours) {
                    (Some(k), Some(c)) => (k, c),
                    _ => {
                        s.workers -= 1;
                        return;
                    }
                }
            };
            let frame = self.load(key).map(|mut f| {
                ink::repaint(&mut f, &colours);
                Arc::new(f)
            });
            let mut s = self.lock();
            s.pending.remove(&key);
            match frame {
                Some(f) if s.colours == Some(colours) => {
                    s.failed.remove(&key);
                    s.bytes += f.rgba.len();
                    s.ready.insert(key, f);
                    s.oldest.push_back(key);
                    while s.bytes > MEMORY {
                        let Some(old) = s.oldest.pop_front() else { break };
                        if let Some(f) = s.ready.remove(&old) {
                            s.bytes -= f.rgba.len();
                        }
                    }
                }
                Some(_) => continue,
                None => {
                    s.failed.insert(key, Instant::now());
                    continue;
                }
            }
            drop(s);
            self.came.fetch_add(1, SeqCst);
            (self.on_ready)();
        }
    }

    fn load(&self, (z, x, y): Key) -> Option<Frame> {
        match self.store.tile(z, x, y) {
            Ok(Some(png)) => return decode(&png),
            // A locked vault: nothing may be fetched either.
            Err(Fault::Locked) => return None,
            _ => {}
        }
        if self.transport.state() != LinkState::Ready {
            return None;
        }
        let (status, png) = self.transport.fetch(HOST, &format!("/{z}/{x}/{y}.png"), None, MOST_BYTES).ok()?;
        if status != 200 || png.len() > MOST_BYTES || !png.starts_with(&PNG) {
            return None;
        }
        let frame = decode(&png)?;
        let _ = self.store.put_tile(z, x, y, &png);
        Some(frame)
    }
}

/// A PNG as RGBA; nothing larger than 1024 pixels a side.
fn decode(bytes: &[u8]) -> Option<Frame> {
    let mut dec = png::Decoder::new(std::io::Cursor::new(bytes));
    dec.set_transformations(png::Transformations::normalize_to_color8() | png::Transformations::ALPHA);
    let mut reader = dec.read_info().ok()?;
    let (width, height) = (reader.info().width, reader.info().height);
    if width == 0 || height == 0 || width > 1024 || height > 1024 {
        return None;
    }
    let mut buf = vec![0; reader.output_buffer_size()?];
    let info = reader.next_frame(&mut buf).ok()?;
    buf.truncate(info.buffer_size());
    let rgba = match info.color_type {
        png::ColorType::Rgba => buf,
        png::ColorType::GrayscaleAlpha => buf.chunks(2).flat_map(|p| [p[0], p[0], p[0], p[1]]).collect(),
        _ => return None,
    };
    Some(Frame { width: info.width, height: info.height, rgba })
}

#[cfg(test)]
pub fn test_png(side: u32, rgb: [u8; 3]) -> Vec<u8> {
    let mut out = Vec::new();
    let mut e = png::Encoder::new(&mut out, side, side);
    e.set_color(png::ColorType::Rgb);
    e.write_header().unwrap().write_image_data(&rgb.repeat((side * side) as usize)).unwrap();
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::{LoopTransport, MemoryStore};
    use crate::theme::{palette, Look};

    fn settle(mut done: impl FnMut() -> bool) {
        for _ in 0..400 {
            if done() {
                return;
            }
            std::thread::sleep(Duration::from_millis(5));
        }
        panic!("nothing came");
    }

    fn tiles(store: Arc<MemoryStore>) -> Tiles {
        Tiles::retrying(store, Arc::new(LoopTransport::default()), Box::new(|| ()), Duration::ZERO)
    }

    #[test]
    fn a_kept_tile_comes_painted_in_the_look() {
        let store = Arc::new(MemoryStore::default());
        store.put_tile(3, 1, 2, &test_png(4, [0xF2, 0xEF, 0xE9])).unwrap();
        let t = tiles(store);
        let colours = palette(Look::default());
        assert!(t.get(3, 1, 2, &colours).is_none());
        settle(|| t.came() == 1);
        let f = t.get(3, 1, 2, &colours).unwrap();
        assert_eq!((f.width, f.rgba.len()), (4, 64));
        assert_ne!(&f.rgba[..3], &[0xF2, 0xEF, 0xE9]);
    }

    #[test]
    fn without_a_network_or_after_a_lock_nothing_comes() {
        let store = Arc::new(MemoryStore::default());
        let t = tiles(store.clone());
        let colours = palette(Look::default());
        assert!(t.get(3, 0, 0, &colours).is_none());
        settle(|| t.0.lock().workers == 0);
        assert_eq!((t.came(), t.0.lock().failed.len()), (0, 1));
        // A failed one is tried again, and a kept one is then found.
        store.put_tile(3, 0, 0, &test_png(2, [0, 0, 0])).unwrap();
        t.get(3, 0, 0, &colours);
        settle(|| t.came() == 1);
        store.close();
        t.get(4, 0, 0, &colours);
        settle(|| t.0.lock().workers == 0);
        assert_eq!(t.came(), 1);
    }

    #[test]
    fn what_is_not_a_picture_is_refused() {
        assert!(decode(b"<html>API key required</html>").is_none());
        assert!(decode(&test_png(2000, [1, 2, 3])).is_none());
    }
}
