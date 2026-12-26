//! Words in a chat that set off a small effect: party, laugh, good night, good morning, high five, thanks.

use std::collections::VecDeque;

use super::insights::word_char;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Moment {
    Party,
    Night,
    Morning,
    HighFive,
    Thanks,
    Hug,
    Laugh,
}

/// Longest message that can set off a moment, in characters.
const MOST_CHARS: usize = 80;

/// Looked for in this order, the rarest first: "good night, thanks" is a good night. Whole words.
const PHRASES: [(Moment, &[&str]); 6] = [
    (Moment::Party, &["happy birthday", "happy bday", "happy anniversary", "happy work anniversary", "happy new year", "merry christmas", "congrats", "congratulations", "piranthanaal", "பிறந்தநாள்", "வாழ்த்து"]),
    (Moment::Night, &["good night", "goodnight", "gud nite", "gud night", "gudnight", "gudnite", "good nite", "goodnite", "gud nit", "sweet dreams", "sleep well", "sleep tight", "sleepwell", "sleeptight", "இனிய இரவு"]),
    (Moment::Morning, &["good morning", "goodmorning", "gud mrng", "gudmrng", "gud morning", "gm", "rise and shine", "காலை வணக்கம்"]),
    (Moment::HighFive, &["high five", "high-five", "highfive", "hi5", "nailed it"]),
    (Moment::Hug, &["hug", "hugs", "hugging", "cuddle", "cuddles", "kattipudi", "அணைப்பு"]),
    (Moment::Thanks, &["thanks", "thank you", "thank u", "thankyou", "thx", "tysm", "nandri", "நன்றி"]),
];

const EMOJI: [(Moment, &str); 7] = [
    (Moment::Party, "🎉🥳🎂"),
    (Moment::Night, "🌙😴"),
    (Moment::Morning, "🌞☀"),
    (Moment::HighFive, "🙌"),
    (Moment::Hug, "🤗🫂"),
    (Moment::Thanks, "💐"),
    (Moment::Laugh, "😂🤣"),
];

/// A message with one of these sets off nothing: confetti over bad news would spoil it.
const SPOILERS: [&str; 18] = ["not", "don't", "dont", "never", "no", "hate", "angry", "mad", "stop", "annoyed", "sorry", "sad", "cry", "crying", "illa", "illai", "venam", "vendam"];
const SPOILER_EMOJI: &str = "😡😠😢😭💔⚠";

/// Whether `phrase` is in `text` with no letter right before or after it.
fn has(text: &str, phrase: &str) -> bool {
    text.match_indices(phrase).any(|(i, _)| {
        let before = text[..i].chars().next_back();
        let after = text[i + phrase.len()..].chars().next();
        !before.is_some_and(word_char) && !after.is_some_and(word_char)
    })
}

/// "haha", "hehehe", "lol", "looool", "lmaooo", "rofl".
fn laughs(word: &str) -> bool {
    let pairs = |p: &str| {
        let rest = word.trim_start_matches(p);
        word.len() - rest.len() >= 2 * p.len() && (rest.is_empty() || rest == "h")
    };
    // An l, one o or more, one l or more.
    let lol = word.strip_prefix("lo").map(|r| r.trim_start_matches('o')).is_some_and(|r| !r.is_empty() && r.chars().all(|c| c == 'l'));
    pairs("ha") || pairs("he") || lol || word.strip_prefix("lmao").is_some_and(|r| r.chars().all(|c| c == 'o')) || word == "rofl"
}

impl Moment {
    /// Whole words of a message of at most 80 characters; nothing if a sad or denying word is in it.
    pub fn of(text: &str) -> Option<Self> {
        if text.chars().count() > MOST_CHARS || text.chars().any(|c| SPOILER_EMOJI.contains(c)) {
            return None;
        }
        let lower = text.to_lowercase().replace('’', "'");
        if SPOILERS.iter().any(|w| has(&lower, w)) {
            return None;
        }
        let found = |m: Moment| {
            PHRASES.iter().any(|(k, list)| *k == m && list.iter().any(|p| has(&lower, p)))
                || EMOJI.iter().any(|(k, list)| *k == m && lower.chars().any(|c| list.contains(c)))
                || m == Moment::Laugh && lower.split(|c| !word_char(c)).any(laughs)
        };
        [Moment::Party, Moment::Night, Moment::Morning, Moment::HighFive, Moment::Hug, Moment::Thanks, Moment::Laugh].into_iter().find(|m| found(*m))
    }
    /// How long it plays, in milliseconds.
    pub fn ms(self) -> u32 {
        match self {
            Moment::Night | Moment::Morning => 3_600,
            Moment::Party => 3_200,
            _ => 2_600,
        }
    }
}

/// How many wait behind the one that plays.
const MOST_WAITING: usize = 3;

/// One at a time, the same one twice in a row once, at most three waiting. The first one in the
/// line is the one that plays.
#[derive(Default)]
pub struct Moments(VecDeque<Moment>);

impl Moments {
    /// True when nothing plays now, so this one can start.
    pub fn add(&mut self, m: Moment) -> bool {
        if self.0.is_empty() {
            self.0.push_back(m);
            return true;
        }
        if self.0.back() != Some(&m) && self.0.len() <= MOST_WAITING {
            self.0.push_back(m);
        }
        false
    }
    /// The one that plays is over: the next.
    pub fn next(&mut self) -> Option<Moment> {
        self.0.pop_front();
        self.0.front().copied()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn words_set_off_their_moment() {
        for (text, m) in [
            ("Good night, thanks", Moment::Night),
            ("gm!", Moment::Morning),
            ("sending hugs", Moment::Hug),
            ("high-five", Moment::HighFive),
            ("you nailed it 🙌", Moment::HighFive),
            ("Thank you so much", Moment::Thanks),
            ("நன்றி", Moment::Thanks),
            ("Happy birthday kutty", Moment::Party),
            ("congrats!!", Moment::Party),
            ("hahahaha", Moment::Laugh),
            ("hehe", Moment::Laugh),
            ("looool", Moment::Laugh),
            ("lol", Moment::Laugh),
            ("lmaooo", Moment::Laugh),
            ("😂", Moment::Laugh),
        ] {
            assert_eq!(Moment::of(text), Some(m), "{text}");
        }
    }

    #[test]
    fn upset_or_plain_words_set_off_nothing() {
        let long = format!("had a long day and {} thanks", "x".repeat(80));
        for text in ["I don't need thanks", "no thanks", "I hate you lol", "stop laughing haha", "sorry, hugs", "ok", "the programmer", "shugs", "ogm", "ha", "lo", "hall", "⚠️ a threat to hug", "thanks 😢", &long] {
            assert_eq!(Moment::of(text), None, "{text}");
        }
    }

    #[test]
    fn one_at_a_time_and_three_waiting() {
        use Moment::*;
        let mut q = Moments::default();
        assert!(q.add(Laugh));
        assert!(!q.add(Laugh) && !q.add(Party) && !q.add(Party) && !q.add(Hug) && !q.add(Night) && !q.add(Morning));
        assert_eq!([q.next(), q.next(), q.next(), q.next()], [Some(Party), Some(Hug), Some(Night), None]);
        assert!(q.add(Thanks));
        assert_eq!((Night.ms(), Party.ms(), Hug.ms()), (3600, 3200, 2600));
    }
}
