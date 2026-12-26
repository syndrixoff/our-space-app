//! Checks a line before it is shown, and gives a built-in one when there is no good other.

use crate::api::Mood;
use crate::pet::keeper::Names;
use crate::pet::prompt::{is_repeat, prompt};
use crate::pet::rules::{fits_state, is_grounded, says, takes_sides, Facts};
use crate::pet::voice::{Anim, By, Reply};
use crate::pet::Dice;

/// All kinds of event the model knows, as in the prompt data.
pub fn events() -> &'static [String] {
    &prompt().events
}

/// Why a line was not shown.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Rejection {
    /// Nothing came, or not the JSON it should be.
    Unreadable,
    NotGrounded,
    AgainstState,
    Repeat,
    OddCharacters,
    Banned,
    TooSlow,
}

/// What was said lately, what was not liked, and words that may have any letters (names, likes).
#[derive(Debug, Clone, Default)]
pub struct Said {
    pub last: Vec<String>,
    pub disliked: Vec<String>,
    pub own_words: Vec<String>,
}

/// `say` without the pet's own words, whatever their case.
fn without_own(say: &str, own_words: &[String]) -> String {
    let low = |c: char| c.to_lowercase().next().unwrap_or(c);
    let mut words: Vec<Vec<char>> = own_words.iter().map(|w| w.chars().map(low).collect()).filter(|w: &Vec<char>| !w.is_empty()).collect();
    words.sort_by_key(|w| std::cmp::Reverse(w.len()));
    let mut text: Vec<char> = say.chars().collect();
    for w in words {
        let mut i = 0;
        while i + w.len() <= text.len() {
            if text[i..i + w.len()].iter().map(|c| low(*c)).eq(w.iter().copied()) {
                text.splice(i..i + w.len(), [' ']);
            }
            i += 1;
        }
    }
    text.into_iter().collect()
}

/// Says it knows what it cannot know, or uses wording the model was trained with that Sol does not.
fn banned(say: &str, own_words: &[String]) -> bool {
    let low = without_own(say, own_words).to_lowercase();
    // Wording from the trained data that is never shown.
    let trained = ["partner*", "couple*", "love*", "loving", "kiss*", "romance", "romantic", "sweetheart*", "darling", "you two"]; // trained wording
    say.to_lowercase().contains("knows you're okay") || says(&low, &trained)
}

/// `whole`: false for the first sentences of a line that is not finished; then repeats are not judged.
pub fn reject(say: &str, f: &Facts, said: &Said, whole: bool) -> Option<Rejection> {
    let recent = &said.last[said.last.len().saturating_sub(10)..];
    if !is_grounded(say, f) {
        Some(Rejection::NotGrounded)
    } else if !fits_state(say, f) {
        Some(Rejection::AgainstState)
    } else if whole && (is_repeat(say, recent) || is_repeat(say, &said.disliked)) {
        Some(Rejection::Repeat)
    } else if !without_own(say, &said.own_words).is_ascii() {
        Some(Rejection::OddCharacters)
    } else if banned(say, &said.own_words) || takes_sides(say) {
        Some(Rejection::Banned)
    } else {
        None
    }
}

/// {P} and {p}: the contact's nickname, or "Your contact" / "your contact" ({P} has the capital only
/// where a sentence starts). {Y}: your nickname. {S}: the days in a row. {A}: the kind of pet.
fn fill(line: &str, names: &Names, streak: u32, species: &str) -> String {
    let mut out = String::new();
    let mut rest = line;
    while let Some(at) = rest.find('{') {
        out += &rest[..at];
        let key = rest[at..].get(..3).unwrap_or_default();
        match key {
            "{P}" | "{p}" => match &names.contact {
                Some(n) => out += n,
                None => {
                    let before = out.trim_end();
                    let start = key == "{P}" && (before.is_empty() || before.ends_with(['.', '!', '?']));
                    out += if start { "Your contact" } else { "your contact" };
                }
            },
            "{Y}" => out += names.me.as_deref().unwrap_or_default(),
            "{S}" => out += &streak.to_string(),
            "{A}" => out += species,
            _ => {
                out.push('{');
                rest = &rest[at + 1..];
                continue;
            }
        }
        rest = &rest[at + 3..];
    }
    out + rest
}

/// A built-in line for this event, filled in; `None` when none fits. Never one that was disliked.
pub fn fallback(f: &Facts, by: By, names: &Names, species: &str, said: &Said, dice: &mut Dice) -> Option<String> {
    let tired = f.time == "late_night" || f.energy < 20;
    let fitting: Vec<String> = prompt()
        .fallback
        .get(&format!("{}/{}", f.kind, by.id()))?
        .iter()
        .filter(|l| !(l.contains("{Y}") && names.me.is_none()))
        .filter(|l| !(tired && l.starts_with('*')))
        .map(|l| fill(l.strip_prefix('*').unwrap_or(l), names, f.streak, species))
        .filter(|l| !is_repeat(l, &said.disliked))
        .collect();
    // A recent one only when nothing else is left.
    let recent = &said.last[said.last.len().saturating_sub(10)..];
    let fresh: Vec<&String> = fitting.iter().filter(|l| !is_repeat(l, recent)).collect();
    match fresh.is_empty() {
        true => dice.pick(&fitting).cloned(),
        false => dice.pick(&fresh).map(|l| (*l).clone()),
    }
}

/// A line for "sos_sent" or "sos_received": worried, looking around.
pub fn sos(kind: &str, names: &Names, dice: &mut Dice) -> Reply {
    let sent = kind == "sos_sent";
    let group = prompt().sos.get(if sent { "sos_sent" } else { "sos_received" });
    let line = group.and_then(|g| dice.pick(g)).map_or("I'm right here.", String::as_str);
    Reply { say: fill(line, names, 0, ""), mood: Mood::Worried, anim: Anim::LookAround, emote: String::new() }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::pet::rules::tests::facts;
    use std::collections::BTreeSet;

    fn names(me: Option<&str>, contact: Option<&str>) -> Names {
        Names { me: me.map(String::from), contact: contact.map(String::from) }
    }
    fn all(f: &Facts, by: By, n: &Names, said: &Said) -> BTreeSet<String> {
        let mut dice = Dice::new(2);
        (0..400).filter_map(|_| fallback(f, by, n, "bunny", said, &mut dice)).collect()
    }

    #[test]
    fn placeholders_are_filled() {
        let none = names(None, None);
        for (line, want) in [
            ("Guess who fed me? {P}! So tasty.", "Guess who fed me? Your contact! So tasty."),
            ("{P} fed me!", "Your contact fed me!"),
            ("You and {P} did it. {S} days!", "You and your contact did it. 7 days!"),
            ("It's me, your {A}. Call {p} {now}", "It's me, your fox. Call your contact {now}"),
        ] {
            assert_eq!(fill(line, &none, 7, "fox"), want);
        }
        assert_eq!(fill("Hi {Y}. {P} and {p}.", &names(Some("Sunny"), Some("Kiwi")), 0, ""), "Hi Sunny. Kiwi and Kiwi.");
    }

    #[test]
    fn every_built_in_line_passes_as_clean() {
        let n = names(Some("Sunny"), Some("Kiwi"));
        for (key, lines) in &prompt().fallback {
            for line in lines {
                let shown = fill(line.trim_start_matches('*'), &n, 7, "bunny");
                assert!(!shown.contains(['{', '*']) && shown.chars().count() <= 100 && !banned(&shown, &[]), "{key}: {shown}");
            }
        }
    }

    #[test]
    fn nickname_lines_need_the_nickname_and_lively_ones_rest_when_tired() {
        let without = all(&facts("opened_app"), By::Me, &names(None, None), &Said::default());
        assert!(!without.is_empty() && without.iter().all(|l| !l.contains("Sunny")));
        let n = names(Some("Sunny"), None);
        assert!(all(&facts("opened_app"), By::Me, &n, &Said::default()).iter().any(|l| l.contains("Sunny")));
        let lively: Vec<&str> = prompt().fallback[&format!("played/{}", By::Me.id())].iter().filter_map(|l| l.strip_prefix('*')).collect();
        let tired = all(&Facts { energy: 19, ..facts("played") }, By::Me, &n, &Said::default());
        assert!(!tired.is_empty() && tired.iter().all(|l| !lively.contains(&l.as_str())));
        assert!(all(&facts("played"), By::Me, &n, &Said::default()).iter().any(|l| lively.contains(&l.as_str())));
    }

    #[test]
    fn disliked_never_and_recent_only_when_nothing_else() {
        let n = names(None, None);
        let every = all(&facts("fed"), By::Me, &n, &Said::default());
        let one = every.iter().next().unwrap().clone();
        let said = Said { disliked: vec![one.clone()], ..Said::default() };
        assert!(!all(&facts("fed"), By::Me, &n, &said).contains(&one));
        let said = Said { last: every.iter().take(10).cloned().collect(), ..Said::default() };
        assert!(all(&facts("fed"), By::Me, &n, &said).iter().all(|l| !said.last.contains(l)));
        assert_eq!(fallback(&facts("fed"), By::Nobody, &n, "bunny", &Said::default(), &mut Dice::new(1)), None);
    }

    #[test]
    fn a_line_is_turned_down_for_each_reason() {
        let f = facts("hugged");
        let said = Said { last: vec!["Warm hugs are the best hugs.".into()], disliked: vec!["What a cozy time that was!".into()], own_words: vec!["Zoë".into(), "Love".into()] };
        let why = |say: &str| reject(say, &f, &said, true);
        assert_eq!(why("That was our 99th hug!"), Some(Rejection::NotGrounded));
        assert_eq!(why("I'm so sleepy."), Some(Rejection::AgainstState));
        assert_eq!(why("Warm hugs are the best hugs!"), Some(Rejection::Repeat));
        assert_eq!(why("What a cozy time that was."), Some(Rejection::Repeat));
        assert_eq!(reject("Warm hugs are the best hugs!", &f, &said, false), None);
        assert_eq!(why("Hugs make me très happy."), Some(Rejection::OddCharacters));
        assert_eq!(why("zoë hugged me so softly."), None);
        assert_eq!(why("Kiwi knows you're okay now."), Some(Rejection::Banned));
        assert_eq!(why("Love hugged me!"), None, "a name of their own");
        assert_eq!(reject("I love you both.", &f, &Said::default(), true), Some(Rejection::Banned));
        assert_eq!(why("Stop the fight."), Some(Rejection::Banned));
        assert_eq!(why("A glove for my paw."), None);
    }

    #[test]
    fn sos_lines_are_worried_and_filled() {
        let mut dice = Dice::new(1);
        for kind in ["sos_sent", "sos_received"] {
            for _ in 0..200 {
                let r = sos(kind, &names(None, None), &mut dice);
                assert_eq!((r.mood, r.anim, r.emote.as_str()), (Mood::Worried, Anim::LookAround, ""));
                assert!(!r.say.contains('{'), "{}", r.say);
            }
        }
    }
}
