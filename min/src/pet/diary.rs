//! What the pet remembers of its talks with this person, and the people the person told it about.

use serde::{Deserialize, Serialize};

use crate::api::{Millis, Uid};

/// Talks kept; the oldest go first.
const MOST: usize = 400;
/// Longer lines are kept cut.
const LONG: usize = 160;
pub const PEOPLE: usize = 24;

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct Diary {
    /// Name, and what they are to the person: "sister", "colleague".
    #[serde(default)]
    pub people: Vec<(String, String)>,
    #[serde(default)]
    pub talks: Vec<Talk>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Talk {
    pub id: Uid,
    pub at: Millis,
    pub user: String,
    pub words: String,
    pub anim: String,
}

fn short(s: &str) -> String {
    let s = s.split_whitespace().collect::<Vec<_>>().join(" ");
    s.chars().take(LONG).collect()
}

impl Diary {
    pub fn read(saved: Option<&str>) -> Diary {
        saved.and_then(|s| serde_json::from_str(s).ok()).unwrap_or_default()
    }
    pub fn text(&self) -> String {
        serde_json::to_string(self).unwrap_or_default()
    }
    pub fn add(&mut self, at: Millis, user: &str, words: &str, anim: &str) {
        self.talks.push(Talk { id: crate::api::new_uid(), at, user: short(user), words: short(words), anim: anim.into() });
        let over = self.talks.len().saturating_sub(MOST);
        self.talks.drain(..over);
    }
    /// Adds or changes a person; a blank name changes nothing.
    pub fn know(&mut self, name: &str, tie: &str) -> bool {
        let clean = |s: &str| s.split_whitespace().collect::<Vec<_>>().join(" ").chars().filter(|c| !"[]();,".contains(*c)).take(24).collect::<String>();
        let (name, tie) = (clean(name), clean(tie));
        if name.is_empty() {
            return false;
        }
        match self.people.iter().position(|p| p.0.to_lowercase() == name.to_lowercase()) {
            Some(i) => self.people[i].1 = tie,
            None if self.people.len() < PEOPLE => self.people.push((name, tie)),
            None => return false,
        }
        true
    }
    pub fn forget(&mut self, name: &str) {
        self.people.retain(|p| p.0 != name);
    }
}

/// The language tag of a message where its script tells it: `hi`, `ta` and so on. Latin letters say
/// nothing, since many languages are typed with them. `chosen` decides between languages of one script.
pub fn script(text: &str, chosen: Option<&str>) -> Option<String> {
    let of = |c: char| -> &[&str] { match c as u32 {
        0x0900..=0x097F => &["hi", "mr", "ne", "sa"],
        0x0980..=0x09FF => &["bn", "as"],
        0x0A00..=0x0A7F => &["pa"],
        0x0A80..=0x0AFF => &["gu"],
        0x0B80..=0x0BFF => &["ta"],
        0x0C00..=0x0C7F => &["te"],
        0x0C80..=0x0CFF => &["kn"],
        0x0D00..=0x0D7F => &["ml"],
        0x0D80..=0x0DFF => &["si"],
        0x0600..=0x06FF => &["ur", "ar", "fa", "sd"],
        0x0E00..=0x0E7F => &["th"],
        0x3040..=0x30FF => &["ja"],
        0xAC00..=0xD7AF => &["ko"],
        0x4E00..=0x9FFF => &["zh", "ja"],
        0x0400..=0x04FF => &["ru", "uk"],
        _ => &[],
    } };
    let list = text.chars().map(of).find(|l| !l.is_empty())?;
    Some(chosen.filter(|c| list.contains(c)).unwrap_or(list[0]).into())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_people_and_the_newest_talks() {
        let mut d = Diary::default();
        assert!(d.know(" Asha ", "sister") && d.know("asha", "best friend (school)") && !d.know("  ", "x"));
        assert_eq!(d.people, [("Asha".to_string(), "best friend school".to_string())]);
        for i in 0..MOST + 3 {
            d.add(i as i64, &format!("message {i}"), &"long ".repeat(80), "hug");
        }
        assert_eq!((d.talks.len(), d.talks[0].at), (MOST, 3));
        assert!(d.talks[0].words.chars().count() <= LONG);
        assert_eq!(Diary::read(Some(&d.text())), d);
        d.forget("Asha");
        assert!(d.people.is_empty() && Diary::read(Some("{broken")) == Diary::default() && Diary::read(None) == Diary::default());
    }

    #[test]
    fn the_script_tells_the_language() {
        assert_eq!(script("ரொம்ப நன்றி", None).as_deref(), Some("ta"));
        assert_eq!(script("ok खूप छान", Some("mr")).as_deref(), Some("mr"));
        assert_eq!(script("बहुत अच्छा", Some("ta")).as_deref(), Some("hi"));
        assert_eq!(script("romba nandri 🙂", Some("ta")), None);
    }
}
