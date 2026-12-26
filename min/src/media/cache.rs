//! Opened pictures and sounds, in memory only, and none after a lock.

use std::sync::{Arc, Mutex};

use crate::api::{Attachment, Frame};

const FILES: usize = 6 * 1024 * 1024;
const PICTURES: usize = 32 * 1024 * 1024;

/// Entries with their size; the one used last is at the end.
struct Lru<K, V> {
    most: usize,
    size: usize,
    items: Vec<(K, V, usize)>,
}

impl<K: PartialEq, V: Clone> Lru<K, V> {
    fn new(most: usize) -> Self {
        Lru { most, size: 0, items: Vec::new() }
    }
    fn get(&mut self, found: impl Fn(&K) -> bool) -> Option<V> {
        let i = self.items.iter().position(|x| found(&x.0))?;
        let item = self.items.remove(i);
        let value = item.1.clone();
        self.items.push(item);
        Some(value)
    }
    fn put(&mut self, key: K, value: V, size: usize) {
        if let Some(i) = self.items.iter().position(|x| x.0 == key) {
            self.size -= self.items.remove(i).2;
        }
        // One that can never fit is not kept, and pushes nothing out.
        if size > self.most {
            return;
        }
        while self.size + size > self.most {
            self.size -= self.items.remove(0).2;
        }
        self.size += size;
        self.items.push((key, value, size));
    }
}

struct Kept {
    files: Lru<String, Arc<Attachment>>,
    pictures: Lru<(String, u32), Arc<Frame>>,
}

/// Holds at most 6 MiB of files and 32 MiB of pictures; those not used for longest go first.
pub struct Cache(Mutex<Kept>);

impl Default for Cache {
    fn default() -> Self {
        Cache(Mutex::new(Kept { files: Lru::new(FILES), pictures: Lru::new(PICTURES) }))
    }
}

impl Cache {
    fn kept(&self) -> std::sync::MutexGuard<'_, Kept> {
        self.0.lock().unwrap_or_else(|e| e.into_inner())
    }
    pub fn attachment(&self, uid: &str) -> Option<Arc<Attachment>> {
        self.kept().files.get(|k| k == uid)
    }
    pub fn put_attachment(&self, a: Arc<Attachment>) {
        let size = a.data.len() + 256;
        self.kept().files.put(a.uid.clone(), a, size);
    }
    /// The picture of a message scaled to `side`.
    pub fn picture(&self, uid: &str, side: u32) -> Option<Arc<Frame>> {
        self.kept().pictures.get(|k| k.0 == uid && k.1 == side)
    }
    pub fn put_picture(&self, uid: &str, side: u32, frame: Arc<Frame>) {
        let size = frame.rgba.len();
        self.kept().pictures.put((uid.to_string(), side), frame, size);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::MessageKind;

    fn file(uid: &str, len: usize) -> Arc<Attachment> {
        Arc::new(Attachment { uid: uid.into(), kind: MessageKind::Voice, ms: 0, width: 0, height: 0, wave: String::new(), data: vec![0; len] })
    }

    #[test]
    fn the_least_used_goes_first() {
        let c = Cache::default();
        for uid in ["a", "b", "c"] {
            c.put_attachment(file(uid, 2 * 1024 * 1024 - 256));
        }
        assert!(c.attachment("a").is_some());
        c.put_attachment(file("d", 1024));
        assert!(c.attachment("b").is_none(), "b was used longest ago");
        assert!(["a", "c", "d"].iter().all(|u| c.attachment(u).is_some()));
    }

    #[test]
    fn too_large_is_not_kept() {
        let c = Cache::default();
        c.put_attachment(file("a", 10));
        c.put_attachment(file("big", FILES));
        assert!(c.attachment("big").is_none() && c.attachment("a").is_some());
        let frame = Arc::new(Frame { width: 1, height: 1, rgba: vec![0; 4] });
        c.put_picture("a", 100, frame);
        assert!(c.picture("a", 100).is_some() && c.picture("a", 200).is_none());
    }
}
