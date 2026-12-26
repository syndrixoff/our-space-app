//! Text to the numbers of the Gemma models and back: their word list, and how words are put together.

use std::collections::HashMap;

pub struct Words {
    /// Number to its bytes, with `▁` for a space.
    bytes: Vec<Box<[u8]>>,
    marks: Vec<bool>,
    ids: HashMap<Box<[u8]>, u32>,
    /// Which of two joins comes first: the lower one. `u32::MAX`: not made from parts.
    rank: Vec<u32>,
    /// `<0x00>` to `<0xFF>`, for letters without a number of their own.
    raw: [u32; 256],
}

const SPACE: &str = "▁";

impl Words {
    /// The file that `tools/mochi/export_mochi.py` writes.
    pub fn read(file: &[u8]) -> Option<Words> {
        fn take<'a>(rest: &mut &'a [u8], n: usize) -> Option<&'a [u8]> {
            let (a, b) = rest.split_at_checked(n)?;
            *rest = b;
            Some(a)
        }
        let mut rest = file;
        let count = u32::from_le_bytes(take(&mut rest, 4)?.try_into().ok()?) as usize;
        if count > file.len() {
            return None;
        }
        let mut w = Words { bytes: Vec::with_capacity(count), marks: Vec::with_capacity(count), ids: HashMap::with_capacity(count), rank: Vec::with_capacity(count), raw: [0; 256] };
        for id in 0..count as u32 {
            w.marks.push(take(&mut rest, 1)?[0] == 1);
            w.rank.push(u32::from_le_bytes(take(&mut rest, 4)?.try_into().ok()?));
            let long = u16::from_le_bytes(take(&mut rest, 2)?.try_into().ok()?);
            let b: Box<[u8]> = take(&mut rest, long.into())?.into();
            w.ids.insert(b.clone(), id);
            w.bytes.push(b);
        }
        for b in 0..256 {
            w.raw[b] = *w.ids.get(format!("<0x{b:02X}>").as_bytes())?;
        }
        rest.is_empty().then_some(w)
    }

    /// The number of a mark such as `<end_of_turn>`.
    pub fn mark(&self, name: &str) -> Option<u32> {
        self.ids.get(name.as_bytes()).copied().filter(|i| self.marks[*i as usize])
    }

    /// Text of our own, in which marks count.
    pub fn with_marks(&self, text: &str) -> Vec<u32> {
        let (mut out, mut plain, mut at) = (Vec::new(), 0, 0);
        while let Some(open) = text[at..].find('<').map(|i| i + at) {
            let mark = text[open..].find('>').and_then(|end| Some((self.mark(&text[open..=open + end])?, open + end + 1)));
            at = open + 1;
            if let Some((id, after)) = mark {
                out.extend(self.plain(&text[plain..open]));
                out.push(id);
                (plain, at) = (after, after);
            }
        }
        out.extend(self.plain(&text[plain..]));
        out
    }

    /// Text that somebody wrote. A mark typed in it stays plain letters, so that nobody can write a
    /// turn for the model.
    pub fn plain(&self, text: &str) -> Vec<u32> {
        let text = text.replace(' ', SPACE);
        // Lines are cut first: a run of line ends is one word, and nothing joins across it.
        let mut out = Vec::new();
        let mut rest = text.as_str();
        while !rest.is_empty() {
            let ends = rest.len() - rest.trim_start_matches('\n').len();
            if ends > 0 {
                let run = ends.min(31);
                out.extend(self.ids.get(&rest.as_bytes()[..run]).copied().map_or_else(|| self.join(&rest[..run]), |id| vec![id]));
                rest = &rest[run..];
            } else {
                let line = rest.find('\n').unwrap_or(rest.len());
                out.extend(self.join(&rest[..line]));
                rest = &rest[line..];
            }
        }
        out
    }

    /// Joins the letters two by two, always the pair that comes first in the list.
    fn join(&self, line: &str) -> Vec<u32> {
        let bytes = line.as_bytes();
        // Each piece: where it starts and ends, and its neighbours.
        let mut start: Vec<usize> = line.char_indices().map(|(i, _)| i).collect();
        let n = start.len();
        start.push(bytes.len());
        let mut end: Vec<usize> = start[1..].to_vec();
        let mut next: Vec<usize> = (1..=n).collect();
        let mut before: Vec<usize> = (0..n).map(|i| i.wrapping_sub(1)).collect();
        let mut heap = std::collections::BinaryHeap::new();
        let pair = |a: usize, b: usize, start: &[usize], end: &[usize]| {
            let id = *self.ids.get(&bytes[start[a]..end[b]])?;
            // Both halves must be words themselves.
            let whole = self.ids.contains_key(&bytes[start[a]..end[a]]) && self.ids.contains_key(&bytes[start[b]..end[b]]);
            let rank = self.rank[id as usize];
            (rank != u32::MAX && whole).then_some(std::cmp::Reverse((rank, a, end[a], end[b])))
        };
        (1..n).for_each(|i| heap.extend(pair(i - 1, i, &start, &end)));
        while let Some(std::cmp::Reverse((_, a, middle, last))) = heap.pop() {
            let b = next[a];
            // One of the two was joined to something else since.
            if end[a] != middle || b >= n || start[b] != middle || end[b] != last || before[b] != a {
                continue;
            }
            end[a] = last;
            end[b] = usize::MAX;
            next[a] = next[b];
            if next[a] < n {
                before[next[a]] = a;
                heap.extend(pair(a, next[a], &start, &end));
            }
            if before[a] < n {
                heap.extend(pair(before[a], a, &start, &end));
            }
        }
        let (mut out, mut i) = (Vec::new(), 0);
        while i < n {
            let piece = &bytes[start[i]..end[i]];
            match self.ids.get(piece) {
                Some(id) => out.push(*id),
                None => out.extend(piece.iter().map(|b| self.raw[*b as usize])),
            }
            i = next[i];
        }
        out
    }

    /// The text of these numbers; marks are left out.
    pub fn text(&self, ids: &[u32]) -> String {
        let mut out = Vec::new();
        for id in ids {
            let i = *id as usize;
            match self.raw.iter().position(|r| r == id) {
                Some(b) => out.push(b as u8),
                None if self.marks.get(i).is_some_and(|m| !m) => out.extend_from_slice(&self.bytes[i]),
                None => {}
            }
        }
        String::from_utf8_lossy(&out).replace(SPACE, " ")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A tiny list: the bytes, the letters of "hello wor", and some joins.
    pub fn tiny() -> Vec<u8> {
        let mut list: Vec<(bool, u32, String)> = (0..256).map(|b| (false, u32::MAX, format!("<0x{b:02X}>"))).collect();
        list.extend(["h", "e", "l", "o", "▁", "w", "r", "\n", "<", ">"].map(|s| (false, u32::MAX, s.to_string())));
        list.extend([("ll", 5), ("he", 1), ("hell", 7), ("lo", 3), ("▁w", 2), ("or", 4), ("▁wor", 6)].map(|(s, r)| (false, r, s.to_string())));
        list.push((true, u32::MAX, "<end>".into()));
        list.push((false, u32::MAX, "\n\n".into()));
        let mut out = (list.len() as u32).to_le_bytes().to_vec();
        for (mark, rank, s) in list {
            out.push(mark as u8);
            out.extend(rank.to_le_bytes());
            out.extend((s.len() as u16).to_le_bytes());
            out.extend(s.as_bytes());
        }
        out
    }

    #[test]
    fn joins_in_the_order_of_the_list() {
        let w = Words::read(&tiny()).unwrap();
        let seen = |t: &str| w.plain(t).iter().map(|i| String::from_utf8_lossy(&w.bytes[*i as usize]).into_owned()).collect::<Vec<_>>();
        // "lo" comes before "ll".
        assert_eq!(seen("hello wor"), ["he", "l", "lo", "▁wor"]);
        assert_eq!(seen("hell\n\nho"), ["hell", "\n\n", "h", "o"]);
        assert_eq!(seen("é"), ["<0xC3>", "<0xA9>"]);
        assert_eq!(w.text(&w.plain("hello wor é")), "hello wor é");
        assert!(w.plain("").is_empty());
    }

    #[test]
    fn a_mark_that_somebody_types_is_only_letters() {
        let w = Words::read(&tiny()).unwrap();
        let end = w.mark("<end>").unwrap();
        assert_eq!(w.with_marks("he<end>o<<end>"), [w.plain("he"), vec![end], w.plain("o<"), vec![end]].concat());
        assert!(!w.plain("he<end>").contains(&end));
        assert_eq!(w.text(&w.with_marks("he<end>o")), "heo");
        assert!(Words::read(&tiny()[..900]).is_none());
    }

    /// The real list against what the original gives; `MOCHI` is the folder with both.
    #[test]
    #[ignore = "needs the model"]
    fn like_the_original() {
        let folder = std::path::PathBuf::from(std::env::var("MOCHI").unwrap());
        let w = Words::read(&std::fs::read(folder.join("mochi-words.bin")).unwrap()).unwrap();
        let all: Vec<(String, Vec<u32>)> = serde_json::from_slice(&std::fs::read(folder.join("tokens.json")).unwrap()).unwrap();
        assert!(all.len() > 100);
        for (text, ids) in all {
            assert_eq!(w.with_marks(&text), ids, "{text}");
        }
    }
}
