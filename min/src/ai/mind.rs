//! Mochi's language model for the pet house: its files, and one answer at a time.

use std::path::PathBuf;
use std::sync::{Arc, Mutex};

use crate::ai::fetch::{lock, Fetch, File, Source};
use crate::ai::mochi::{prompt, Call, Memory, Mochi, Reply, State, Turn, FILES};
use crate::ai::find::{self, Finder};
use crate::ai::recall::{self, Recall};
use crate::api::{Fault, Result, Transport};

pub static SOURCE: Source = Source {
    path: "/konradjr007/mochi-brain-onnx/resolve/main",
    files: &[
        File { kept: FILES[0], there: "mochi.onnx", size: 176_215_129, sha256: "ec6c7073cda60409e37623b3a661e95371fb32abad5c021513ced7c08ce86a95" },
        File { kept: FILES[1], there: "mochi-words.bin", size: 4_151_484, sha256: "777fa53acd2beffab656945855963ed7ce4417ffae64635db4698ea849b5283a" },
    ],
};

#[derive(Clone)]
pub struct Mind {
    /// Mochi's files, and those that find earlier talks by meaning.
    pub files: Fetch,
    /// The files that find photos by what they show. Some are the same as in `files`.
    pub sight: Fetch,
    pub finder: Finder,
    recall: Recall,
    model: Arc<Mutex<Option<Arc<Mochi>>>>,
}

impl Mind {
    pub fn new(folder: PathBuf, transport: Arc<dyn Transport>) -> Self {
        let mut sources = vec![&SOURCE];
        sources.extend(Some(&recall::SOURCE).filter(|s| s.is_out()));
        Mind { recall: Recall::new(folder.clone()), finder: Finder::new(folder.clone()), sight: Fetch::all(vec![&recall::SOURCE, &find::SOURCE], folder.clone(), transport.clone()), files: Fetch::all(sources, folder, transport), model: Arc::default() }
    }
    pub fn remove(&self) {
        self.close();
        self.files.remove_but(&[&self.sight]);
    }
    pub fn remove_sight(&self) {
        self.finder.close();
        self.sight.remove_but(&[&self.files]);
    }
    /// Gives its memory back, with all it still holds of the talk; it opens again by itself.
    pub fn close(&self) {
        self.recall.forget();
        *lock(&self.model) = None;
    }
    /// Which of `texts` (the newest last) mean something like `question`, the best first. Ask before `answer`.
    /// Its model stays open for the next question, until `close`. `None`: it could not look, go by shared words. Slow: not on
    /// the window's thread.
    pub fn nearest(&self, question: &str, texts: &[String], most: usize) -> Option<Vec<usize>> {
        self.recall.nearest(question, texts, most)
    }
    /// Slow the first time: a second or two. Not on the window's thread.
    pub fn open(&self) -> Result<Arc<Mochi>> {
        let mut kept = lock(&self.model);
        if let Some(m) = &*kept {
            return Ok(m.clone());
        }
        let bad = |_| Fault::Other("Mochi's model could not be opened. Remove it and download it again.".into());
        let m = Arc::new(Mochi::open(self.files.folder()).map_err(bad)?);
        m.warm().map_err(bad)?;
        *kept = Some(m.clone());
        Ok(m)
    }

    /// One answer to `user`. Tries once more with other dice when the first came out badly.
    pub fn answer(&self, memory: &Memory, turns: &[Turn], state: &State, user: &str, seed: u64, so_far: &mut dyn FnMut(&Call, &str) -> bool) -> Result<Option<Reply>> {
        let m = self.open()?;
        let talk = prompt(m.words(), memory, turns, state, user);
        let known = |a: &str| crate::pet::mochi::Clip::of(a).is_some();
        for again in 0..2 {
            let mut go_on = true;
            let reply = m.answer(&talk, seed.wrapping_add(again), &known, &mut |c, w| {
                go_on = so_far(c, w);
                go_on
            });
            match reply.map_err(|_| Fault::Other("Mochi could not find words.".into()))? {
                Some(r) => return Ok(Some(r)),
                None if !go_on => return Ok(None),
                None => {}
            }
        }
        Ok(None)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn without_its_files_the_talks_are_sought_by_shared_words() {
        let dir = std::env::temp_dir().join(format!("sol-mind-{}", std::process::id()));
        let mind = Mind::new(dir.join("models"), crate::api::fakes::parts(dir.clone()).transport);
        assert_eq!(mind.nearest("exam", &["my exam".into()], 8), None);
        let _ = std::fs::remove_dir_all(dir);
    }
}
