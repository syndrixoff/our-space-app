//! What the two devices say to each other while pairing, as small JSON bodies (at most 8 KiB).

use base64::{engine::general_purpose::URL_SAFE_NO_PAD as B64, Engine};
use serde_json::{json, Map, Value};

use crate::api::{is_uid, Uid};

/// Longest name in characters.
pub const MAX_NAME: usize = 30;
const MAX_BODY: usize = 8_192;
const MAX_PROOF: usize = 1_024;

/// Asks to pair, or answers.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PairMessage {
    /// The asker's first message. `to` is the device in the scanned code.
    Ask { to: Uid, invite: Vec<u8>, name: Option<String>, proof: Option<String> },
    /// At once from the other side: seen, the person is being asked.
    Waiting { invite: Vec<u8>, name: Option<String>, proof: Option<String> },
    /// The person's answer. With the invite when both were paired already.
    Answer { accepted: bool, invite: Option<Vec<u8>>, name: Option<String>, proof: Option<String> },
}

pub fn encode(m: &PairMessage) -> Vec<u8> {
    let (mut v, invite, name, proof) = match m {
        PairMessage::Ask { to, invite, name, proof } => (json!({"to": to}), Some(invite), name, proof),
        PairMessage::Waiting { invite, name, proof } => (json!({"pending": true}), Some(invite), name, proof),
        PairMessage::Answer { accepted, invite, name, proof } => (json!({"accepted": accepted}), invite.as_ref(), name, proof),
    };
    if let Some(invite) = invite {
        v["invite"] = json!(B64.encode(invite));
    }
    if let Some(name) = name.as_deref().and_then(clean_name) {
        v["name"] = json!(name);
    }
    if let Some(proof) = proof {
        v["act"] = json!(proof);
    }
    v.to_string().into_bytes()
}

/// `None` when it is none of the three. Names come out clean.
pub fn decode(body: &[u8]) -> Option<PairMessage> {
    if body.len() > MAX_BODY {
        return None;
    }
    let v: Map<String, Value> = serde_json::from_slice(body).ok()?;
    let text = |k: &str| v.get(k).and_then(Value::as_str);
    let name = text("name").and_then(clean_name);
    let proof = text("act").filter(|p| p.len() <= MAX_PROOF).map(str::to_string);
    let invite = match v.get("invite") {
        None => None,
        Some(i) => Some(B64.decode(i.as_str()?).ok()?),
    };
    if let Some(accepted) = v.get("accepted") {
        Some(PairMessage::Answer { accepted: accepted.as_bool()?, invite, name, proof })
    } else if v.get("pending") == Some(&Value::Bool(true)) {
        Some(PairMessage::Waiting { invite: invite?, name, proof })
    } else {
        let to = text("to").filter(|to| is_uid(to))?.to_string();
        Some(PairMessage::Ask { to, invite: invite?, name, proof })
    }
}

/// Characters that turn the writing direction: with them one name could look like another.
fn turns(c: char) -> bool {
    matches!(c, '\u{200E}' | '\u{200F}' | '\u{061C}' | '\u{202A}'..='\u{202E}' | '\u{2066}'..='\u{2069}')
}

/// Whether `b` belongs to the same picture as the `a` before it.
fn joined(before: &[char], b: char) -> bool {
    let Some(&a) = before.last() else { return false };
    let flag = |c: &char| matches!(c, '\u{1F1E6}'..='\u{1F1FF}');
    a == '\u{200D}'
        || matches!(b, '\u{200D}' | '\u{FE0F}' | '\u{20E3}' | '\u{0300}'..='\u{036F}' | '\u{1F3FB}'..='\u{1F3FF}' | '\u{E0020}'..='\u{E007F}')
        // A flag is two letters.
        || flag(&b) && before.iter().rev().take_while(|c| flag(c)).count() % 2 == 1
}

/// Without control and direction characters, spaces joined, at most 30 characters, emoji kept whole.
/// `None` when nothing is left.
pub fn clean_name(name: &str) -> Option<String> {
    let kept: String = name.chars().filter(|c| !c.is_control() && !turns(*c)).collect();
    let chars: Vec<char> = kept.split_whitespace().collect::<Vec<_>>().join(" ").chars().collect();
    let mut end = chars.len().min(MAX_NAME);
    while end > 0 && end < chars.len() && joined(&chars[..end], chars[end]) {
        end -= 1;
    }
    let cut: String = chars[..end].iter().collect();
    let cut = cut.trim_end();
    let seen = cut.chars().any(|c| !c.is_whitespace() && !matches!(c, '\u{200B}'..='\u{200D}' | '\u{2060}' | '\u{FE0F}' | '\u{FEFF}'));
    seen.then(|| cut.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::new_uid;

    #[test]
    fn the_three_are_told_apart() {
        let to = new_uid();
        for m in [
            PairMessage::Ask { to, invite: vec![1, 2, 3], name: Some("Sunny".into()), proof: Some("p.q.r".into()) },
            PairMessage::Waiting { invite: vec![4], name: None, proof: None },
            PairMessage::Answer { accepted: true, invite: Some(vec![5]), name: Some("Kiwi".into()), proof: None },
            PairMessage::Answer { accepted: false, invite: None, name: None, proof: None },
        ] {
            assert_eq!(decode(&encode(&m)), Some(m));
        }
    }

    #[test]
    fn anything_else_is_none() {
        for body in ["", "junk", "{}", "[]", "{\"pending\":true}", "{\"accepted\":\"yes\"}", "{\"to\":\"x\",\"invite\":\"AA\"}", "{\"invite\":\"AA\"}", "{\"accepted\":true,\"invite\":\"!\"}"] {
            assert_eq!(decode(body.as_bytes()), None, "{body}");
        }
        assert_eq!(decode(&[b' '; MAX_BODY + 1]), None);
        let big = PairMessage::Waiting { invite: vec![0; crate::pairing::invite::MAX_SIGNED], name: Some("n".repeat(30)), proof: Some("p".repeat(MAX_PROOF)) };
        assert!(encode(&big).len() <= MAX_BODY, "the largest still fits");
    }

    #[test]
    fn names_are_tidied() {
        assert_eq!(clean_name("  Kiwi \n").as_deref(), Some("Kiwi"));
        assert_eq!(clean_name("Kiwi   Bear").as_deref(), Some("Kiwi Bear"));
        assert_eq!(clean_name("   "), None);
        assert_eq!(clean_name("\u{200D}\u{FE0F}"), None);
        assert_eq!(clean_name("\u{202E}Kiwi\u{202C}").as_deref(), Some("Kiwi"));
        let family = "\u{1F469}\u{200D}\u{1F469}\u{200D}\u{1F467}";
        assert_eq!(clean_name(family).as_deref(), Some(family));
        assert_eq!(clean_name(&"a".repeat(80)).unwrap().len(), MAX_NAME);
        assert_eq!(clean_name(&"\u{1F496}".repeat(40)).unwrap().chars().count(), MAX_NAME);
        // Nothing is cut through: not a family, a skin tone or a flag.
        let a = "a".repeat(27);
        assert_eq!(clean_name(&format!("{a}{family}")), Some(a.clone()));
        let a = "a".repeat(29);
        assert_eq!(clean_name(&format!("{a}\u{1F44D}\u{1F3FD}")), Some(a.clone()));
        assert_eq!(clean_name(&format!("{a}\u{1F1EE}\u{1F1F3}")), Some(a.clone()));
        let b = "a".repeat(28);
        assert_eq!(clean_name(&format!("{b}\u{1F1EE}\u{1F1F3}x")).unwrap().chars().count(), MAX_NAME);
    }
}
