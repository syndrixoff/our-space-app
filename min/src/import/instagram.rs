//! Instagram's JSON export.

use std::collections::HashSet;

use serde_json::Value;

use crate::api::{Fault, Result, Source};
use crate::import::{Export, Line};

/// Under one of these names an entry holds pictures, sound or files.
const MEDIA: [&str; 6] = ["photos", "videos", "audio_files", "gifs", "sticker", "files"];

/// The `message_N.json` files of one chat, in any order.
pub fn parse(files: &[String]) -> Result<Export> {
    let mut title = String::new();
    let mut lines: Vec<Line> = vec![];
    let mut seen = HashSet::new();
    for file in files {
        let json: Value = serde_json::from_str(file.trim_start_matches('\u{FEFF}')).map_err(|_| Fault::Damaged)?;
        if title.is_empty() {
            title = repair(word(&json, "title"));
        }
        for item in json.get("messages").and_then(Value::as_array).into_iter().flatten() {
            if !item.is_object() {
                return Err(Fault::Damaged);
            }
            let sender = repair(word(item, "sender_name"));
            let Some(at) = item.get("timestamp_ms").and_then(Value::as_i64).filter(|at| *at >= 0) else { continue };
            if sender.is_empty() {
                continue;
            }
            let content = repair(word(item, "content"));
            let link = item.get("share").map_or("", |s| word(s, "link"));
            let (text, media) = if !content.is_empty() && !is_notice(&content) {
                (content, false)
            } else if MEDIA.iter().any(|k| item.get(k).is_some()) {
                (String::new(), true)
            } else if !link.is_empty() {
                (link.to_string(), false)
            } else {
                continue;
            };
            // A chat cut into several files can repeat itself.
            if seen.insert((at, sender.clone(), text.clone(), media)) {
                lines.push(Line { at, sender, text, media });
            }
        }
    }
    if lines.is_empty() {
        return Err(Fault::Damaged);
    }
    lines.sort_by_key(|l| l.at);
    if title.is_empty() {
        title = "Instagram chat".into();
    }
    Ok(Export { source: Source::Instagram, title, lines })
}

fn word<'a>(v: &'a Value, key: &str) -> &'a str {
    v.get(key).and_then(Value::as_str).unwrap_or("")
}

/// Instagram writes each byte of the text as a letter of its own. Puts the bytes together again,
/// and leaves a text that was written properly as it is.
fn repair(text: &str) -> String {
    let bytes: Option<Vec<u8>> = text.chars().map(|c| u8::try_from(u32::from(c)).ok()).collect();
    match bytes.and_then(|b| String::from_utf8(b).ok()) {
        Some(fixed) if !fixed.contains('\u{FFFD}') => fixed,
        _ => text.to_string(),
    }
}

/// Instagram's own notes, not things that someone wrote.
fn is_notice(text: &str) -> bool {
    if text.contains('\n') {
        return false;
    }
    let reacted = text.strip_prefix("Reacted ").is_some_and(|rest| [" to your message", " to their message", " to a message"].iter().any(|end| rest.strip_suffix(end).is_some_and(|what| !what.is_empty())));
    let attached = text.strip_suffix('.').unwrap_or(text).strip_suffix(" sent an attachment").is_some_and(|who| !who.is_empty());
    text == "Liked a message" || reacted || attached
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    pub(crate) fn json(title: &str, messages: &[&str]) -> String {
        format!(r#"{{"participants":[{{"name":"Priya"}},{{"name":"Arun"}}],"title":"{title}","messages":[{}]}}"#, messages.join(","))
    }

    #[test]
    fn emoji_are_repaired_and_notices_left_out() {
        let file = json(
            "Priya",
            &[
                r#"{"sender_name":"Priya","timestamp_ms":1766418000000,"content":"hi da \u00f0\u009f\u0098\u008a"}"#,
                r#"{"sender_name":"Arun","timestamp_ms":1766418060000,"content":"Liked a message"}"#,
                r#"{"sender_name":"Arun","timestamp_ms":1766418070000,"content":"Reacted x to your message"}"#,
                r#"{"sender_name":"Arun","timestamp_ms":1766418080000,"content":"Arun sent an attachment."}"#,
                r#"{"sender_name":"Arun","timestamp_ms":1766418120000,"photos":[{"uri":"x.jpg"}]}"#,
                r#"{"sender_name":"Priya","timestamp_ms":1766417940000,"share":{"link":"https://example.com/song"}}"#,
                r#"{"sender_name":"","timestamp_ms":1,"content":"nobody"}"#,
                r#"{"sender_name":"Priya","content":"no time"}"#,
            ],
        );
        let chat = parse(&[file]).unwrap();
        assert_eq!((chat.title.as_str(), chat.lines.len()), ("Priya", 3));
        assert_eq!(chat.lines[0].text, "https://example.com/song");
        assert_eq!(chat.lines[1], Line { at: 1766418000000, sender: "Priya".into(), text: "hi da 😊".into(), media: false });
        assert!(chat.lines[2].media);
    }

    #[test]
    fn split_files_are_joined_without_repeats() {
        let a = json("", &[r#"{"sender_name":"Priya","timestamp_ms":2000,"content":"two"}"#, r#"{"sender_name":"Arun","timestamp_ms":1000,"content":"one"}"#]);
        let b = json("", &[r#"{"sender_name":"Arun","timestamp_ms":1000,"content":"one"}"#, r#"{"sender_name":"Arun","timestamp_ms":500,"content":"zero"}"#]);
        let chat = parse(&[a, b]).unwrap();
        assert_eq!(chat.lines.iter().map(|l| l.text.as_str()).collect::<Vec<_>>(), ["zero", "one", "two"]);
        assert_eq!(chat.title, "Instagram chat");
    }

    #[test]
    fn proper_text_is_left_alone() {
        for text in ["வணக்கம் 😊", "café", "", "plain"] {
            assert_eq!(repair(text), text);
        }
    }

    #[test]
    fn what_has_no_messages_is_refused() {
        for bad in ["not json", "{}", r#"{"messages":[1]}"#, r#"{"messages":[]}"#] {
            assert_eq!(parse(&[bad.to_string()]), Err(Fault::Damaged), "{bad}");
        }
        assert_eq!(parse(&[]), Err(Fault::Damaged));
    }
}
