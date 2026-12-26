//! Brings in a chat exported from WhatsApp or Instagram.

pub mod instagram;
pub mod whatsapp;
pub mod zip;

use std::collections::HashMap;

use chrono::{Duration, Local, NaiveDateTime, TimeZone};

use crate::api::{meta, Change, Fault, Message, MessageKind, Millis, Result, Source};
use crate::pairing::request::clean_name;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Line {
    pub at: Millis,
    pub sender: String,
    pub text: String,
    /// A picture or sound stood here; it is not imported.
    pub media: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Export {
    pub source: Source,
    pub title: String,
    /// By time.
    pub lines: Vec<Line>,
}

impl Export {
    /// Who wrote, with how many lines, most first.
    pub fn senders(&self) -> Vec<(String, usize)> {
        let mut places: HashMap<&str, usize> = HashMap::new();
        let mut found: Vec<(String, usize)> = vec![];
        for line in &self.lines {
            let i = *places.entry(&line.sender).or_insert_with(|| {
                found.push((line.sender.clone(), 0));
                found.len() - 1
            });
            found[i].1 += 1;
        }
        // Stable: of two with the same number, who wrote first stays first.
        found.sort_by(|a, b| b.1.cmp(&a.1));
        found
    }
    /// What to commit when `me` is this person: the messages, and the other's name as `imported_name`.
    pub fn changes(&self, me: &str) -> Vec<Change> {
        let message = |l: &Line| {
            Change::AddMessage(Message {
                row: 0,
                uid: None,
                sent_at: l.at,
                from_me: l.sender == me,
                kind: MessageKind::Text,
                body: l.text.clone(),
                shortened: false,
                media_missing: l.media,
                source: self.source,
                status: None,
                reply_to: None,
            })
        };
        let mut changes: Vec<Change> = self.lines.iter().map(message).collect();
        let other = self.senders().into_iter().find(|s| s.0 != me).and_then(|s| clean_name(&s.0));
        if let Some(name) = other {
            changes.push(Change::SetMeta(meta::IMPORTED_NAME.into(), Some(name)));
        }
        changes
    }
}

/// This device's time. A time that the change to summer time skipped is taken an hour later.
fn local(t: NaiveDateTime) -> Option<Millis> {
    let find = |t: NaiveDateTime| Local.from_local_datetime(&t).earliest();
    find(t).or_else(|| find(t + Duration::hours(1))).map(|t| t.timestamp_millis())
}

/// Finds out what the file is (txt, json or zip) and reads every chat in it, longest first.
/// `Fault::Damaged` when it is no export. Slow.
pub fn read(file: &[u8]) -> Result<Vec<Export>> {
    read_in(file, &local)
}

/// The conversation folder of `.../messages/inbox/<folder>/message_<n>.json`.
fn thread(name: &str) -> Option<&str> {
    let mut parts = name.rsplit('/');
    let file = parts.next()?;
    let folder = parts.next().filter(|f| !f.is_empty())?;
    let number = file.strip_prefix("message_")?.strip_suffix(".json")?;
    let kind = parts.next()?;
    let counted = !number.is_empty() && number.bytes().all(|b| b.is_ascii_digit());
    (counted && matches!(kind, "inbox" | "archived_threads") && parts.next() == Some("messages")).then_some(folder)
}

fn is_text(name: &str) -> bool {
    name.to_ascii_lowercase().ends_with(".txt")
}

fn text(bytes: &[u8]) -> String {
    String::from_utf8_lossy(bytes).into_owned()
}

fn read_in(file: &[u8], zone: &dyn Fn(NaiveDateTime) -> Option<Millis>) -> Result<Vec<Export>> {
    if !file.starts_with(b"PK") {
        if file.len() > zip::LIMIT {
            return Err(Fault::Damaged);
        }
        let all = text(file);
        let all = all.trim_start_matches('\u{FEFF}');
        let one = if all.trim_start().starts_with('{') { instagram::parse(&[all.to_string()]) } else { whatsapp::parse(all, zone) };
        return Ok(vec![one?]);
    }

    let mut chats = vec![];
    // Instagram conversations in the order they stand in the archive.
    let mut threads: Vec<(String, Vec<String>)> = vec![];
    let mut places = HashMap::new();
    for (name, bytes) in zip::read(file, &|n| thread(n).is_some() || is_text(n))? {
        match thread(&name) {
            Some(t) => {
                let i = *places.entry(t.to_string()).or_insert_with(|| {
                    threads.push((t.to_string(), vec![]));
                    threads.len() - 1
                });
                threads[i].1.push(text(&bytes));
            }
            None => chats.push(text(&bytes)),
        }
    }
    let mut found: Vec<Export> = if threads.is_empty() {
        chats.iter().filter_map(|t| whatsapp::parse(t, zone).ok()).collect()
    } else {
        threads.iter().filter_map(|t| instagram::parse(&t.1).ok()).collect()
    };
    if found.is_empty() {
        return Err(Fault::Damaged);
    }
    found.sort_by(|a, b| b.lines.len().cmp(&a.lines.len()));
    Ok(found)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::MemoryStore;
    use crate::api::Store;
    use whatsapp::tests::india;
    use zip::tests::archive;

    const CHAT: &str = "22/12/26, 9:15 pm - Priya: hi\n22/12/26, 9:16 pm - Arun: hey";

    fn chats(file: &[u8]) -> Result<Vec<Export>> {
        read_in(file, &india)
    }

    #[test]
    fn each_kind_of_file_is_known() {
        assert_eq!(chats(CHAT.as_bytes()).unwrap()[0].source, Source::WhatsApp);
        let zipped = archive(&[("WhatsApp Chat with Priya.TXT", CHAT.as_bytes()), ("IMG-001.jpg", b"binary")], true);
        assert_eq!(chats(&zipped).unwrap()[0].lines.len(), 2);
        let json = instagram::tests::json("Priya", &[r#"{"sender_name":"Priya","timestamp_ms":1000,"content":"hi"}"#]);
        assert_eq!(chats(format!("\u{FEFF}\n {json}").as_bytes()).unwrap()[0].source, Source::Instagram);
    }

    #[test]
    fn an_instagram_download_lists_the_biggest_conversation_first() {
        let small = instagram::tests::json("Friend", &[r#"{"sender_name":"Friend","timestamp_ms":1000,"content":"yo"}"#]);
        let big = instagram::tests::json("Priya", &[r#"{"sender_name":"Priya","timestamp_ms":1000,"content":"hi"}"#, r#"{"sender_name":"Arun","timestamp_ms":2000,"content":"hey"}"#]);
        let download = archive(
            &[
                ("your_instagram_activity/messages/inbox/friend_1/message_1.json", small.as_bytes()),
                ("your_instagram_activity/messages/inbox/priya_2/message_1.json", big.as_bytes()),
                ("your_instagram_activity/messages/inbox/priya_2/photos/1.jpg", b"binary"),
                ("messages/archived_threads/broken_3/message_1.json", b"{"),
                ("personal_information/profile.json", b"{}"),
                ("notes.txt", CHAT.as_bytes()),
            ],
            true,
        );
        let found = chats(&download).unwrap();
        assert_eq!(found.iter().map(|c| c.title.as_str()).collect::<Vec<_>>(), ["Priya", "Friend"]);
        assert!(found.iter().all(|c| c.source == Source::Instagram));
    }

    #[test]
    fn only_message_files_of_a_thread_count() {
        assert_eq!(thread("messages/inbox/a_1/message_12.json"), Some("a_1"));
        assert_eq!(thread("x/messages/archived_threads/b/message_1.json"), Some("b"));
        for no in ["messages/inbox/a/message_.json", "messages/inbox/a/message_x.json", "messages/requests/a/message_1.json", "xmessages/inbox/a/message_1.json", "inbox/a/message_1.json", "messages/inbox/message_1.json"] {
            assert_eq!(thread(no), None, "{no}");
        }
    }

    #[test]
    fn what_holds_no_chat_is_refused() {
        for file in [b"".to_vec(), b"just notes".to_vec(), b"PK\x03\x04 cut off".to_vec(), archive(&[("a.jpg", b"x")], false), archive(&[("a.txt", b"notes")], false)] {
            assert_eq!(chats(&file), Err(Fault::Damaged));
        }
    }

    #[test]
    fn importing_twice_adds_nothing_new() {
        let export = chats(CHAT.as_bytes()).unwrap().remove(0);
        assert_eq!(export.senders(), [("Priya".to_string(), 1), ("Arun".to_string(), 1)]);
        let store = MemoryStore::default();
        store.commit(export.changes("Arun")).unwrap();
        assert_eq!(store.count(), Ok(2));
        assert_eq!(store.meta(meta::IMPORTED_NAME).unwrap().as_deref(), Some("Priya"));
        let kept = store.latest(10).unwrap();
        assert_eq!((kept[0].from_me, kept[1].from_me, kept[0].status, kept[0].uid.clone()), (false, true, None, None));
        assert_eq!(store.commit(export.changes("Arun")), Ok(0));
        assert_eq!(store.count(), Ok(2));
    }
}
