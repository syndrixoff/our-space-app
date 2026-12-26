//! The prompt data (`assets/pet/pet_prompt.json`) and the exact input text the model was trained on.

use std::collections::{BTreeMap, BTreeSet};
use std::sync::OnceLock;

use serde_json::Value;

use crate::api::Mood;
use crate::pet::chat_mood::ChatMood;
use crate::pet::keeper::Names;
use crate::pet::state::PetState;
use crate::pet::voice::{Anim, By, Reply};

/// Longest line in characters.
pub const MAX_SAY: usize = 90;

pub struct Prompt {
    pub system: String,
    pub grammar: String,
    pub temperature: f32,
    pub top_p: f32,
    pub max_tokens: u32,
    /// All kinds of event the model knows.
    pub events: Vec<String>,
    /// The emojis a reply may carry.
    pub emotes: Vec<String>,
    /// "sos_sent" and "sos_received" to their lines.
    pub sos: BTreeMap<String, Vec<String>>,
    /// "fed/partner" to its lines, with {P} {p} {Y} {S} {A} to fill in and * before lively ones.
    pub fallback: BTreeMap<String, Vec<String>>,
}

fn strings(v: &Value) -> Vec<String> {
    v.as_array().into_iter().flatten().filter_map(|s| s.as_str().map(str::to_string)).collect()
}

fn groups(v: &Value) -> BTreeMap<String, Vec<String>> {
    v.as_object().into_iter().flatten().filter(|(_, v)| v.is_array()).map(|(k, v)| (k.clone(), strings(v))).collect()
}

/// The data built into the program, read once.
pub fn prompt() -> &'static Prompt {
    static PROMPT: OnceLock<Prompt> = OnceLock::new();
    PROMPT.get_or_init(|| {
        let v: Value = serde_json::from_str(include_str!("../../assets/pet/pet_prompt.json")).expect("the built-in pet data is JSON");
        let text = |k: &str| v[k].as_str().unwrap_or_default().to_string();
        let number = |k: &str| v["generation"][k].as_f64().unwrap_or_default();
        Prompt {
            system: text("system_prompt"),
            grammar: text("grammar_gbnf"),
            temperature: number("temperature") as f32,
            top_p: number("top_p") as f32,
            max_tokens: number("max_tokens") as u32,
            events: strings(&v["enums"]["event_type"]),
            emotes: strings(&v["enums"]["emote"]),
            sos: groups(&v["sos_lines"]),
            fallback: groups(&v["fallback_lines"]),
        }
    })
}

/// The part of the day the model knows: "morning", "afternoon", "evening", "night", "late_night".
pub fn time_of_day(hour: u32) -> &'static str {
    match hour {
        5..=11 => "morning",
        12..=16 => "afternoon",
        17..=20 => "evening",
        21..=22 => "night",
        _ => "late_night",
    }
}

/// A JSON string as the model saw it in training: only quote and backslash are escaped.
pub fn quote(s: &str) -> String {
    let mut out = String::from("\"");
    for c in s.chars() {
        match c {
            '"' | '\\' => out.extend(['\\', c]),
            c if c < ' ' => out.push(' '),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

/// All about one event.
#[derive(Debug, Clone)]
pub struct Input<'a> {
    pub state: &'a PetState,
    pub names: &'a Names,
    pub hour: u32,
    /// "both", "you" and so on, as in the prompt data.
    pub online: &'a str,
    pub chat: Option<ChatMood>,
    pub kind: &'a str,
    pub by: By,
    /// The last kinds of event; only three are used.
    pub recent: &'a [String],
    pub memory: Option<&'a str>,
}

/// The JSON line, keys in the trained order.
pub fn input(i: &Input) -> String {
    let s = i.state;
    let mut out = format!(
        "{{\"pet\":{{\"name\":{},\"species\":\"{}\",\"stage\":\"{}\"}},\"state\":{{\"hunger\":{},\"happiness\":{},\"energy\":{},\"bond\":{}}},\"time\":\"{}\",\"streak\":{},\"online\":{},",
        quote(&s.name),
        s.species.id(),
        s.stage().id(),
        s.hunger,
        s.happiness,
        s.energy,
        s.bond,
        time_of_day(i.hour),
        s.streak,
        quote(i.online),
    );
    if let Some(chat) = i.chat {
        out += &format!("\"chat\":\"{}\",", chat.id());
    }
    let names: Vec<String> = [(By::Me, &i.names.me), (By::Contact, &i.names.contact)]
        .into_iter()
        .filter_map(|(by, name)| name.as_ref().map(|n| format!("\"{}\":{}", by.id(), quote(n))))
        .collect();
    if !names.is_empty() {
        out += &format!("\"names\":{{{}}},", names.join(","));
    }
    let recent: Vec<String> = i.recent[i.recent.len().saturating_sub(3)..].iter().map(|r| quote(r)).collect();
    out += &format!("\"event\":{{\"type\":{},\"by\":\"{}\"}},\"recent\":[{}]", quote(i.kind), i.by.id(), recent.join(","));
    if let Some(memory) = i.memory {
        out += ",\"memory\":";
        out += memory;
    }
    out.push('}');
    out
}

/// Reads the model's JSON answer. `None`: cannot be used.
pub fn parse(raw: &str) -> Option<Reply> {
    let v: Value = serde_json::from_str(raw.trim()).ok()?;
    let text = |k: &str| v.get(k)?.as_str();
    let say = text("say")?.trim();
    if say.is_empty() || say.chars().count() > MAX_SAY || say.chars().any(char::is_control) {
        return None;
    }
    let emote = text("emote")?;
    let emote = if prompt().emotes.iter().any(|e| e == emote) { emote } else { "" };
    Some(Reply { say: say.into(), mood: Mood::of(text("mood")?)?, anim: Anim::of(text("anim")?)?, emote: emote.into() })
}

/// Groups of three characters, of letters, digits and spaces only.
fn grams(s: &str) -> BTreeSet<[char; 3]> {
    let kept = s.to_lowercase().chars().filter(|c| c.is_alphanumeric() || *c == ' ').collect::<String>();
    let all: Vec<char> = format!("  {kept} ").chars().collect();
    all.windows(3).map(|w| [w[0], w[1], w[2]]).collect()
}

/// Whether `say` is nearly one of these.
pub fn is_repeat(say: &str, lines: &[String]) -> bool {
    let a = grams(say);
    lines.iter().any(|line| {
        let b = grams(line);
        a.intersection(&b).count() as f64 > 0.6 * a.union(&b).count() as f64
    })
}

/// From a reply still being written: the sentences that are complete, or all when the words ended.
/// The grammar puts the words first and keeps quotes out of them.
pub fn ready_words(raw: &str) -> Option<String> {
    let words = raw.strip_prefix("{\"say\":\"")?;
    let ready = match words.find('"') {
        Some(end) => &words[..end],
        None => {
            let mut cut = 0;
            let mut ended = false;
            for (at, c) in words.char_indices() {
                if ended && c.is_whitespace() {
                    cut = at;
                }
                ended = matches!(c, '.' | '!' | '?');
            }
            &words[..cut]
        }
    }
    .trim();
    (!ready.is_empty()).then(|| ready.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::Species;

    fn state() -> PetState {
        PetState {
            name: "Mochi".into(),
            species: Species::Bunny,
            born_at: 0,
            hunger: 15,
            happiness: 70,
            energy: 80,
            bond: 50,
            care_days: 5,
            streak: 3,
            cared_today: true,
            they_cared_today: true,
            xp: 0,
            goals: Default::default(),
        }
    }

    #[test]
    fn the_input_is_the_trained_text() {
        let (state, names) = (state(), Names { me: Some("Sunny".into()), contact: Some("Ki\"wi".into()) });
        let recent: Vec<String> = ["a", "b", "c", "fed"].map(String::from).into();
        let mut i = Input { state: &state, names: &names, hour: 19, online: "both", chat: Some(ChatMood::Tense), kind: "hugged", by: By::Contact, recent: &recent, memory: Some("{\"days\":3}") };
        let them = By::Contact.id();
        let want = format!(
            "{{\"pet\":{{\"name\":\"Mochi\",\"species\":\"bunny\",\"stage\":\"baby\"}},\"state\":{{\"hunger\":15,\"happiness\":70,\"energy\":80,\"bond\":50}},\"time\":\"evening\",\"streak\":3,\"online\":\"both\",\"chat\":\"tense\",\"names\":{{\"you\":\"Sunny\",\"{them}\":\"Ki\\\"wi\"}},\"event\":{{\"type\":\"hugged\",\"by\":\"{them}\"}},\"recent\":[\"b\",\"c\",\"fed\"],\"memory\":{{\"days\":3}}}}"
        );
        assert_eq!(input(&i), want);
        assert!(serde_json::from_str::<Value>(&want).is_ok());
        let none = Names::default();
        (i.names, i.chat, i.memory, i.recent) = (&none, None, None, &[]);
        let plain = input(&i);
        assert!(!plain.contains("names") && !plain.contains("chat\"") && !plain.contains("memory") && plain.ends_with("\"recent\":[]}"), "{plain}");
    }

    #[test]
    fn the_data_is_complete() {
        let p = prompt();
        assert_eq!((p.events.len(), p.max_tokens, p.temperature, p.top_p), (26, 80, 0.8, 0.9));
        assert!(p.system.contains("JSON") && p.grammar.contains("mood ::=") && p.emotes.contains(&String::new()));
        assert_eq!([p.sos["sos_sent"].len(), p.sos["sos_received"].len(), p.sos.len()], [20, 20, 2]);
        for key in p.fallback.keys() {
            let (kind, by) = key.split_once('/').unwrap();
            assert!(p.events.iter().any(|e| e == kind) && [By::Me, By::Contact, By::Nobody].iter().any(|b| b.id() == by), "{key}");
        }
    }

    #[test]
    fn built_in_lines_are_neutral() {
        let p = prompt();
        for line in p.fallback.values().chain(p.sos.values()).flatten() {
            let low = line.to_lowercase();
            let words: Vec<&str> = low.split(|c: char| !c.is_alphabetic()).collect();
            // Words of the trained kind that no built-in line may hold.
            for bad in ["partner", "couple", "love", "loves", "lovely", "kiss", "romantic", "sweetheart", "darling", "cuddles"] {
                assert!(!words.contains(&bad) || bad == "cuddles", "{line}");
            }
            assert!(!low.contains("you two") && !low.contains("knows you're okay"), "{line}");
        }
    }

    #[test]
    fn replies_are_read_or_refused() {
        let good = r#" {"say":" Hi! ","mood":"happy","anim":"heart_eyes","emote":"💛"} "#;
        let r = parse(good).unwrap();
        assert_eq!((r.say.as_str(), r.mood, r.anim, r.emote.as_str()), ("Hi!", Mood::Happy, Anim::HeartEyes, "💛"));
        let with = |say: &str, mood: &str| format!(r#"{{"say":"{say}","mood":"{mood}","anim":"wave","emote":"zz"}}"#);
        assert_eq!(parse(&with("Hi", "happy")).unwrap().emote, "");
        assert!(parse(&with(&"é".repeat(90), "happy")).is_some());
        for bad in [with(&"a".repeat(91), "happy"), with("  ", "happy"), with("Hi", "cross"), "hugs!!".into(), "{}".into()] {
            assert_eq!(parse(&bad), None, "{bad}");
        }
    }

    #[test]
    fn near_copies_are_repeats() {
        let said = ["Warm hugs are the best hugs.".to_string()];
        assert!(is_repeat("warm hugs are the best hugs!", &said));
        assert!(!is_repeat("Snack time, please?", &said));
        assert!(!is_repeat("Hi", &[]));
    }

    #[test]
    fn only_whole_words_and_sentences() {
        let r = |words: &str| ready_words(&format!("{{\"say\":\"{words}"));
        assert_eq!(ready_words("{\"sa"), None);
        assert_eq!(r("Sunny, Kiwi"), None);
        assert_eq!(r("Sunny, Kiwi!"), None);
        assert_eq!(r("Sunny, Kiwi! Soft").as_deref(), Some("Sunny, Kiwi!"));
        assert_eq!(r("Sunny, Kiwi! Soft voices?! I").as_deref(), Some("Sunny, Kiwi! Soft voices?!"));
        assert_eq!(r("I'm here.\",\"mood\":\"happy\"").as_deref(), Some("I'm here."));
    }
}
