//! What the pet may say and do at each event, so that a model can never say something unfit.

use serde_json::Value;

use crate::api::Mood;
use crate::pet::chat_mood::ChatMood;
use crate::pet::memory::CARE;
use crate::pet::voice::Anim;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Allowed {
    pub moods: Vec<Mood>,
    pub anims: Vec<Anim>,
}

/// The facts a line is checked against.
#[derive(Debug, Clone, Copy)]
pub struct Facts<'a> {
    pub kind: &'a str,
    /// From `prompt::time_of_day`.
    pub time: &'a str,
    pub hunger: u32,
    pub happiness: u32,
    pub energy: u32,
    pub bond: u32,
    pub streak: u32,
    pub chat: Option<ChatMood>,
    /// The memory block that was sent along.
    pub memory: Option<&'a str>,
}

/// Events that stay festive (or as they are) however tired the pet is.
const PARTY: [&str; 5] = ["streak_milestone", "anniversary", "level_up", "hungry", "sleepy"];

fn base(kind: &str) -> (&'static str, &'static str) {
    match kind {
        "fed" => ("happy excited loving", "eat wiggle bounce heart_eyes"),
        "played" => ("playful excited happy", "jump spin bounce dance"),
        "hugged" => ("loving happy shy", "nuzzle blush heart_eyes wiggle"),
        "petted" => ("loving happy calm shy", "nuzzle blush wiggle heart_eyes"),
        "poked" => ("playful shy happy", "jump wiggle hide spin"),
        "tickled" => ("playful excited happy", "wiggle spin jump hide"),
        "bathed" => ("happy playful calm shy", "wiggle spin hide bounce"),
        "message_sent" => ("happy loving excited", "bounce heart_eyes wiggle wave"),
        "message_received" => ("excited happy loving", "jump bounce heart_eyes wiggle look_around"),
        "partner_typing" => ("excited playful shy happy", "look_around bounce wiggle hide"), // trained name
        "partner_came_online" => ("excited happy loving", "wave jump bounce heart_eyes"), // trained name
        "both_online" => ("excited loving happy", "dance spin jump heart_eyes"),
        "long_absence" => ("happy loving excited", "jump nuzzle wave heart_eyes"),
        "streak_milestone" => ("excited happy loving", "dance spin jump bounce"),
        "anniversary" => ("loving excited happy", "dance heart_eyes spin blush"),
        "good_morning" => ("happy excited loving", "wave bounce yawn jump"),
        "goodnight" => ("sleepy calm loving", "sleep yawn nuzzle wave"),
        "level_up" => ("excited happy playful", "dance spin jump bounce"),
        "hungry" => ("hungry", "eat look_around wiggle"),
        "sleepy" => ("sleepy", "yawn sleep"),
        "location_shared" => ("happy calm loving", "look_around wave bounce"),
        "chat_tense" => ("worried calm loving sad", "nuzzle look_around hide wave"),
        "made_up" => ("happy loving excited", "dance heart_eyes spin jump"),
        // "opened_app", and anything unknown.
        _ => ("happy excited loving playful", "wave bounce jump wiggle look_around"),
    }
}

pub fn allowed(f: &Facts) -> Allowed {
    use Anim::*;
    use Mood::*;
    if f.kind.starts_with("sos_") {
        return Allowed { moods: vec![Worried], anims: vec![LookAround] };
    }
    let (m, a) = base(f.kind);
    let mut moods: Vec<Mood> = m.split(' ').filter_map(Mood::of).collect();
    let mut anims: Vec<Anim> = a.split(' ').filter_map(Anim::of).collect();
    let party = PARTY.contains(&f.kind);
    let care = CARE.contains(&f.kind);
    if (f.time == "late_night" || f.energy < 20) && !party {
        moods = vec![Sleepy, Calm, Loving];
        anims = vec![Yawn, Sleep, Nuzzle];
        if f.kind == "fed" {
            anims.push(Eat);
        }
    }
    if f.kind == "hungry" && f.hunger >= 90 {
        moods.push(Sad);
        anims.push(Cry);
    } else if f.kind != "hungry" && f.hunger >= 85 && !party {
        moods.push(Hungry);
    }
    if f.happiness < 25 && ["opened_app", "petted", "hugged"].contains(&f.kind) {
        moods.extend([Sad, Calm]);
    }
    if care && f.bond < 25 {
        moods.push(Shy);
        anims.extend([Hide, Blush]);
    }
    if care && f.bond >= 80 {
        moods.push(Loving);
    }
    // While the chat is tense it may be worried and come close, whatever happened.
    if f.chat == Some(ChatMood::Tense) && !["chat_tense", "made_up"].contains(&f.kind) {
        moods.push(Worried);
        anims.push(Nuzzle);
    }
    fn distinct<T: PartialEq + Copy>(all: Vec<T>) -> Vec<T> {
        all.iter().enumerate().filter(|(i, x)| !all[..*i].contains(x)).map(|(_, x)| *x).collect()
    }
    Allowed { moods: distinct(moods), anims: distinct(anims) }
}

/// The grammar with only these moods and moves.
pub fn grammar(base: &str, allowed: &Allowed) -> String {
    let any = |ids: Vec<&str>| ids.iter().map(|i| format!("\"{i}\"")).collect::<Vec<_>>().join(" | ");
    let line = |l: &str| {
        if l.starts_with("mood ::=") {
            format!("mood ::= {}", any(allowed.moods.iter().map(|m| m.id()).collect()))
        } else if l.starts_with("anim ::=") {
            format!("anim ::= {}", any(allowed.anims.iter().map(|a| a.id()).collect()))
        } else {
            l.to_string()
        }
    };
    base.split('\n').map(line).collect::<Vec<_>>().join("\n")
}

fn letter(c: char) -> bool {
    c.is_alphanumeric() || c == '_'
}

/// Whether one of the phrases stands in `s` as whole words. A phrase that ends in `*` may go on.
pub(crate) fn says(s: &str, phrases: &[&str]) -> bool {
    phrases.iter().any(|phrase| {
        let (p, open) = match phrase.strip_suffix('*') {
            Some(p) => (p, true),
            None => (*phrase, false),
        };
        s.match_indices(p).any(|(at, _)| !s[..at].ends_with(letter) && (open || !s[at + p.len()..].starts_with(letter)))
    })
}

fn words(s: &str) -> impl Iterator<Item = &str> {
    s.split(|c| !letter(c)).filter(|w| !w.is_empty())
}

/// Says nothing that the memory does not say: no numbers, habits or "first" out of thin air.
pub fn is_grounded(say: &str, f: &Facts) -> bool {
    let memory: Value = f.memory.and_then(|m| serde_json::from_str(m).ok()).unwrap_or_default();
    for digits in say.split(|c: char| !c.is_ascii_digit()).filter(|d| !d.is_empty()) {
        let Ok(n) = digits.parse::<u64>() else { return false };
        if memory["days"].as_u64() != Some(n) && !(f.kind == "streak_milestone" && n == u64::from(f.streak)) {
            return false;
        }
    }
    let s = say.to_lowercase();
    let now = memory["now"].as_str();
    let firsts = ["time", "ever", "hug", "bath", "meal", "game", "pets", "tickle", "poke"].map(|w| format!("first {w}"));
    let every = ["day", "night", "evening", "morning", "afternoon"].map(|w| format!("every {w}"));
    let mut usual = vec!["as usual", "as always", "right on time"];
    usual.extend(every.iter().map(String::as_str));
    if says(&s, &["yesterday", "last night", "still remember"]) && memory["yesterday"].is_null() {
        return false;
    }
    if says(&s, &firsts.each_ref().map(String::as_str)) && now != Some("first") {
        return false;
    }
    if says(&s, &usual) && now != Some("usual") {
        return false;
    }
    if says(&s, &["been a while", "been ages", "been so long"]) && now != Some("rare") && f.kind != "long_absence" {
        return false;
    }
    let liked = |l: &Value| l.as_str().is_some_and(|l| s.contains(&l.to_lowercase()));
    if says(&s, &["almost as nice as", "thinking about", "this calls for", "perfect day", "i remembered", "dream team"])
        && !memory["likes"].as_array().into_iter().flatten().any(liked)
    {
        return false;
    }
    let pronoun = words(&s).any(|w| ["he", "she", "him", "her", "his", "hers"].contains(&w));
    !pronoun
}

/// Blames one of the two people.
pub fn takes_sides(say: &str) -> bool {
    says(&say.to_lowercase(), &["fault", "blame*", "started it", "fight*", "argu*", "quarrel*"])
}

/// Does not speak against how the pet is.
pub fn fits_state(say: &str, f: &Facts) -> bool {
    let s = say.to_lowercase();
    let yawns = words(&s).any(|w| w.strip_prefix('y').and_then(|w| w.strip_suffix("wn")).is_some_and(|a| !a.is_empty() && a.bytes().all(|b| b == b'a')));
    let sleepy = yawns
        || says(&s, &["sleepy power", "a little sleepy", "i'm sleepy", "i'm so sleepy", "eyes are getting heavy", "it's late", "it's so late", "moon is up", "stars look sleepy", "be dreaming", "blanket time"]);
    if sleepy && f.energy >= 25 && f.time != "late_night" && f.kind != "goodnight" && f.kind != "sleepy" {
        return false;
    }
    let hungry = says(&s, &["rumbling", "use a snack", "belly growling", "snack after this", "i'm hungry", "i'm so hungry", "bowl looks"]);
    !(hungry && f.hunger < 60 && f.kind != "hungry" && f.kind != "fed")
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use crate::pet::prompt::prompt;

    pub(crate) fn facts(kind: &'static str) -> Facts<'static> {
        Facts { kind, time: "evening", hunger: 30, happiness: 70, energy: 80, bond: 50, streak: 3, chat: None, memory: None }
    }

    #[test]
    fn every_event_has_moods_and_moves() {
        for kind in &prompt().events {
            let a = allowed(&Facts { kind, ..facts("opened_app") });
            assert!(!a.moods.is_empty() && !a.anims.is_empty(), "{kind}");
        }
        assert_eq!(allowed(&facts("sos_sent")), Allowed { moods: vec![Mood::Worried], anims: vec![Anim::LookAround] });
    }

    #[test]
    fn how_the_pet_is_changes_what_fits() {
        let fed = facts("fed");
        assert_eq!(allowed(&Facts { time: "late_night", ..fed }).anims, [Anim::Yawn, Anim::Sleep, Anim::Nuzzle, Anim::Eat]);
        assert!(allowed(&Facts { energy: 10, ..facts("level_up") }).moods.contains(&Mood::Excited), "a party stays");
        assert!(allowed(&Facts { hunger: 90, ..facts("hungry") }).anims.contains(&Anim::Cry));
        assert!(allowed(&Facts { hunger: 85, ..fed }).moods.contains(&Mood::Hungry));
        assert!(allowed(&Facts { happiness: 10, ..facts("hugged") }).moods.contains(&Mood::Sad));
        assert!(allowed(&Facts { bond: 10, ..fed }).moods.contains(&Mood::Shy));
        assert_eq!(allowed(&Facts { bond: 90, ..fed }).moods, [Mood::Happy, Mood::Excited, Mood::Loving]);
        assert!(!allowed(&fed).moods.contains(&Mood::Worried));
        assert!(allowed(&Facts { chat: Some(ChatMood::Tense), ..fed }).moods.contains(&Mood::Worried));
        let tense = allowed(&Facts { chat: Some(ChatMood::Tense), ..facts("chat_tense") });
        assert_eq!(tense.moods, [Mood::Worried, Mood::Calm, Mood::Loving, Mood::Sad]);
    }

    #[test]
    fn the_grammar_holds_only_what_fits() {
        let g = grammar(&prompt().grammar, &allowed(&facts("hungry")));
        assert!(g.contains("\nmood ::= \"hungry\"\nanim ::= \"eat\" | \"look_around\" | \"wiggle\"\n"), "{g}");
        assert_eq!(g.lines().count(), prompt().grammar.lines().count());
    }

    #[test]
    fn facts_must_come_from_the_memory() {
        let f = facts("fed");
        let with = |memory| Facts { memory: Some(memory), ..f };
        for say in ["Our 99th hug!", "Like yesterday!", "Our first meal!", "Right on time!", "Every day, yum!", "It's been ages!", "Perfect day!", "She fed me!", "His snack."] {
            assert!(!is_grounded(say, &f), "{say}");
        }
        assert!(is_grounded("The shed is here, hello!", &f));
        assert!(is_grounded("Day 4 and still hungry", &with("{\"days\":4}")));
        assert!(is_grounded("Like yesterday!", &with("{\"yesterday\":\"fed\"}")));
        assert!(is_grounded("Our first meal!", &with("{\"now\":\"first\"}")));
        assert!(is_grounded("As usual, yum!", &with("{\"now\":\"usual\"}")));
        assert!(is_grounded("It's been ages!", &with("{\"now\":\"rare\"}")));
        assert!(is_grounded("It's been ages!", &facts("long_absence")));
        assert!(is_grounded("This calls for Mango!", &with("{\"likes\":[\"mango\"]}")));
        assert!(is_grounded("3 days in a row!", &facts("streak_milestone")));
        assert!(!is_grounded("3 days in a row!", &f));
    }

    #[test]
    fn it_never_takes_sides() {
        for say in ["Please stop fighting.", "It was Kiwi's fault!", "Who started it?", "No more arguing, okay?", "I blame nobody"] {
            assert!(takes_sides(say), "{say}");
        }
        assert!(!takes_sides("Grumpy faces? A snack, please!"));
        assert!(prompt().fallback["chat_tense/none"].iter().all(|l| !takes_sides(l)));
    }

    #[test]
    fn no_talk_of_sleep_or_food_that_is_not_so() {
        let f = facts("hugged");
        for say in ["I'm so sleepy.", "Yaaawn.", "My tummy is rumbling."] {
            assert!(!fits_state(say, &f), "{say}");
        }
        assert!(fits_state("Yawning is for later.", &f));
        assert!(fits_state("I'm so sleepy.", &Facts { energy: 20, ..f }));
        assert!(fits_state("Yawn.", &facts("goodnight")));
        assert!(fits_state("My tummy is rumbling.", &Facts { hunger: 70, ..f }));
    }
}
