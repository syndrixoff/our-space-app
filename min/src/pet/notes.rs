//! Small things hidden with the pet for the other person, and the ones already found.

use std::collections::BTreeMap;

use serde_json::{json, Value};

use crate::api::{Millis, SharedItem, Uid};

/// Longest note in characters.
pub const MAX_TEXT: usize = 200;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Hidden {
    Note,
    HighFive,
    Hug,
    Flower,
}

impl Hidden {
    pub const ALL: [Hidden; 4] = [Hidden::Note, Hidden::HighFive, Hidden::Hug, Hidden::Flower];
    pub fn id(self) -> &'static str {
        match self {
            Hidden::Note => "note",
            Hidden::HighFive => "high_five",
            Hidden::Hug => "hug",
            Hidden::Flower => "flower",
        }
    }
    pub fn emoji(self) -> &'static str {
        match self {
            Hidden::Note => "💌",
            Hidden::HighFive => "🙌",
            Hidden::Hug => "🤗",
            Hidden::Flower => "🌸",
        }
    }
    pub fn title(self) -> &'static str {
        match self {
            Hidden::Note => "a note",
            Hidden::HighFive => "a high five",
            Hidden::Hug => "a hug",
            Hidden::Flower => "a flower",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HiddenNote {
    pub id: Uid,
    pub at: Millis,
    pub by_me: bool,
    pub kind: Hidden,
    pub text: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Notes {
    /// The next one to find here, oldest first.
    pub for_me: Option<HiddenNote>,
    /// Ours that still waits. While it does, no other can be hidden.
    pub mine: Option<HiddenNote>,
    /// When they found our newest one.
    pub mine_found_at: Option<Millis>,
    /// What was found here, newest first, with the time.
    pub keepsakes: Vec<(HiddenNote, Millis)>,
}

/// Trimmed, no control characters but line breaks, at most 200 characters; `None` when blank.
pub fn clean(text: &str) -> Option<String> {
    let plain: String = text.replace("\r\n", "\n").chars().filter(|c| *c == '\n' || !c.is_control()).collect();
    let cut: String = plain.trim().chars().take(MAX_TEXT).collect();
    let cut = cut.trim_end();
    (!cut.is_empty()).then(|| cut.to_string())
}

/// A shared item as a hidden thing; `None` when this version does not understand it.
fn parse(item: &SharedItem) -> Option<HiddenNote> {
    if item.kind != crate::api::kinds::PET_NOTE {
        return None;
    }
    let data: Value = serde_json::from_str(&item.data).ok()?;
    let kind = data.get("kind")?.as_str()?;
    let kind = Hidden::ALL.into_iter().find(|k| k.id() == kind)?;
    let text = match kind {
        Hidden::Note => Some(clean(data.get("text")?.as_str()?)?),
        _ => None,
    };
    Some(HiddenNote { id: item.id.clone(), at: item.at, by_me: item.by_me, kind, text })
}

/// Which note a "found" mark is about.
fn about(item: &SharedItem) -> Option<Uid> {
    if item.kind != crate::api::kinds::PET_NOTE_FOUND {
        return None;
    }
    let data: Value = serde_json::from_str(&item.data).ok()?;
    data.get("note")?.as_str().filter(|s| !s.is_empty()).map(str::to_string)
}

/// Note id to the first time it was found by this side.
fn found_times(founds: &[SharedItem], by_me: bool) -> BTreeMap<Uid, Millis> {
    let mut times = BTreeMap::new();
    for f in founds.iter().filter(|f| f.by_me == by_me) {
        if let Some(note) = about(f) {
            let at = times.entry(note).or_insert(f.at);
            *at = f.at.min(*at);
        }
    }
    times
}

/// From the items of `kinds::PET_NOTE` and `PET_NOTE_FOUND`.
pub fn notes(notes: &[SharedItem], founds: &[SharedItem]) -> Notes {
    let mut all: Vec<HiddenNote> = notes.iter().filter_map(parse).collect();
    all.sort_by(|a, b| (a.at, &a.id).cmp(&(b.at, &b.id)));
    let (mine_found, theirs_found) = (found_times(founds, true), found_times(founds, false));
    let latest = all.iter().rev().find(|n| n.by_me);
    let mut keepsakes: Vec<(HiddenNote, Millis)> =
        all.iter().filter(|n| !n.by_me).filter_map(|n| mine_found.get(&n.id).map(|at| (n.clone(), *at))).collect();
    keepsakes.sort_by_key(|k| std::cmp::Reverse(k.1));
    Notes {
        for_me: all.iter().find(|n| !n.by_me && !mine_found.contains_key(&n.id)).cloned(),
        mine: latest.filter(|n| !theirs_found.contains_key(&n.id)).cloned(),
        mine_found_at: latest.and_then(|n| theirs_found.get(&n.id).copied()),
        keepsakes,
    }
}

/// The `data` to share. `None` for an empty note.
pub fn data(kind: Hidden, text: &str) -> Option<Value> {
    match kind {
        Hidden::Note => Some(json!({ "kind": kind.id(), "text": clean(text)? })),
        _ => Some(json!({ "kind": kind.id() })),
    }
}

/// The `data` of a `PET_NOTE_FOUND` item: only now does the other side see that it was found.
pub fn found_data(note: &str) -> Value {
    json!({ "note": note })
}

/// Ids to give to `Change::ForgetShared` to forget all keepsakes on this device.
pub fn keepsake_ids(note_items: &[SharedItem], founds: &[SharedItem]) -> Vec<Uid> {
    let mut ids: Vec<Uid> = notes(note_items, founds).keepsakes.into_iter().map(|k| k.0.id).collect();
    // Also this side's "found" marks, so nothing comes back as waiting.
    let marks: Vec<Uid> = founds.iter().filter(|f| f.by_me && about(f).is_some_and(|n| ids.contains(&n))).map(|f| f.id.clone()).collect();
    ids.extend(marks);
    ids
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::{kinds, new_uid};

    fn note(at: Millis, by_me: bool, kind: Hidden, text: &str) -> SharedItem {
        SharedItem { id: new_uid(), at, by_me, kind: kinds::PET_NOTE.into(), data: data(kind, text).unwrap().to_string() }
    }
    fn found(of: &SharedItem, at: Millis, by_me: bool) -> SharedItem {
        SharedItem { id: new_uid(), at, by_me, kind: kinds::PET_NOTE_FOUND.into(), data: found_data(&of.id).to_string() }
    }

    #[test]
    fn a_note_is_trimmed_cleaned_and_at_most_200_characters() {
        assert_eq!(clean("  see you at 8 \n").as_deref(), Some("see you at 8"));
        assert_eq!(clean("   \n  "), None);
        assert_eq!(clean("line one\r\nline two").as_deref(), Some("line one\nline two"));
        assert_eq!(clean("no\u{7} bell").as_deref(), Some("no bell"));
        assert_eq!(clean(&"a".repeat(250)).unwrap().len(), 200);
        // An emoji is one character.
        let flowers = "🌸".repeat(200);
        assert_eq!(clean(&flowers).as_deref(), Some(flowers.as_str()));
        assert_eq!(clean(&format!("{flowers}🌸")).unwrap().chars().count(), 200);
        assert_eq!(data(Hidden::Note, "   "), None);
    }

    #[test]
    fn every_kind_goes_and_comes_back() {
        for kind in Hidden::ALL {
            let item = note(1, false, kind, "you're the best");
            let got = parse(&item).unwrap();
            assert_eq!((got.kind, got.by_me), (kind, false));
            assert_eq!(got.text.as_deref(), (kind == Hidden::Note).then_some("you're the best"));
            assert!(item.data.len() <= 4096);
        }
        assert!(data(Hidden::Note, &"🌸".repeat(MAX_TEXT)).unwrap().to_string().len() <= 4096);
    }

    #[test]
    fn what_is_not_understood_is_ignored() {
        let item = |kind: &str, data: &str| SharedItem { id: new_uid(), at: 1, by_me: false, kind: kind.into(), data: data.into() };
        for bad in [r#"{"kind":"rocket"}"#, "{}", r#"{"kind":"note","text":"  "}"#, r#"{"kind":"note"}"#, "no json"] {
            assert_eq!(parse(&item(kinds::PET_NOTE, bad)), None, "{bad}");
        }
        assert_eq!(parse(&item("letter", r#"{"kind":"note","text":"hi"}"#)), None);
        let long = item(kinds::PET_NOTE, &format!(r#"{{"kind":"note","text":"{}"}}"#, "b".repeat(500)));
        assert_eq!(parse(&long).unwrap().text.unwrap().len(), 200);
    }

    #[test]
    fn what_they_hid_waits_one_at_a_time_oldest_first() {
        let (first, second) = (note(10, false, Hidden::Note, "first"), note(20, false, Hidden::Note, "second"));
        let both = [second.clone(), first.clone()];
        let text = |s: Notes| s.for_me.and_then(|n| n.text);
        assert_eq!(text(notes(&both, &[])).as_deref(), Some("first"));
        assert_eq!(text(notes(&both, &[found(&first, 30, true)])).as_deref(), Some("second"));
        assert_eq!(notes(&both, &[found(&first, 30, true), found(&second, 40, true)]).for_me, None);
    }

    #[test]
    fn one_waiting_per_person_until_they_open_it() {
        let mine = note(10, true, Hidden::Flower, "");
        let all = std::slice::from_ref(&mine);
        let s = notes(all, &[]);
        assert_eq!((s.mine.unwrap().id, s.mine_found_at), (mine.id.clone(), None));
        let s = notes(all, &[found(&mine, 70, false), found(&mine, 50, false)]);
        assert_eq!((s.mine, s.mine_found_at), (None, Some(50)), "the earliest time counts");
        // A mark of one's own on one's own note means nothing.
        assert!(notes(all, &[found(&mine, 60, true)]).mine.is_some());
    }

    #[test]
    fn keepsakes_are_newest_first_and_can_be_forgotten() {
        let a = note(10, false, Hidden::Note, "a");
        let b = note(20, false, Hidden::HighFive, "");
        let waiting = note(30, false, Hidden::Note, "not yet");
        let mine = note(40, true, Hidden::Note, "mine");
        let all = [a.clone(), b.clone(), waiting.clone(), mine.clone()];
        let founds = [found(&a, 100, true), found(&b, 200, true), found(&mine, 300, false)];
        let s = notes(&all, &founds);
        assert_eq!(s.keepsakes.iter().map(|k| (k.0.id.clone(), k.1)).collect::<Vec<_>>(), [(b.id.clone(), 200), (a.id.clone(), 100)]);
        let gone = keepsake_ids(&all, &founds);
        assert_eq!(gone.len(), 4);
        assert!(!gone.contains(&founds[2].id) && !gone.contains(&waiting.id) && !gone.contains(&mine.id));
        let keep = |items: &[SharedItem]| items.iter().filter(|i| !gone.contains(&i.id)).cloned().collect::<Vec<_>>();
        let left = notes(&keep(&all), &keep(&founds));
        assert!(left.keepsakes.is_empty());
        assert_eq!(left.for_me.unwrap().text.as_deref(), Some("not yet"));
    }

    #[test]
    fn a_notes_words_never_reach_the_model_or_the_memory() {
        let code = include_str!("notes.rs").split("#[cfg(test)]").next().unwrap();
        for part in ["memory", "keeper", "speaker", "prompt::", "PetBrain", "println", "Alert"] {
            assert!(!code.contains(part), "{part}");
        }
    }
}
