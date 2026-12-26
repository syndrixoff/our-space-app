//! Reads the mood of texts from word lists, on this device only.

use std::collections::BTreeMap;

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum Feeling {
    Joy,
    /// Warmth of any kind. Its id in shared items is the one of the Kotlin app.
    Warm,
    Calm,
    Tired,
    Stress,
    Sad,
    Angry,
}

impl Feeling {
    pub const ALL: [Feeling; 7] = [Feeling::Joy, Feeling::Warm, Feeling::Calm, Feeling::Tired, Feeling::Stress, Feeling::Sad, Feeling::Angry];
    /// The name in shared items.
    pub fn id(self) -> &'static str {
        match self {
            Feeling::Joy => "joy",
            Feeling::Warm => "warm",
            Feeling::Calm => "calm",
            Feeling::Tired => "tired",
            Feeling::Stress => "stress",
            Feeling::Sad => "sad",
            Feeling::Angry => "angry",
        }
    }
    pub fn of(id: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|f| f.id() == id)
    }
    /// The word shown.
    pub fn label(self) -> &'static str {
        match self {
            Feeling::Joy => "joyful",
            Feeling::Warm => "warm",
            Feeling::Calm => "calm",
            Feeling::Tired => "tired",
            Feeling::Stress => "stressed",
            Feeling::Sad => "low",
            Feeling::Angry => "upset",
        }
    }
    /// 1 bright to -1 dark.
    pub fn weight(self) -> f64 {
        match self {
            Feeling::Joy | Feeling::Warm => 1.0,
            Feeling::Calm => 0.5,
            Feeling::Tired => -0.3,
            Feeling::Stress => -0.8,
            Feeling::Sad | Feeling::Angry => -1.0,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Day {
    /// -100 to 100.
    pub valence: i32,
    pub top: Option<Feeling>,
    pub messages: usize,
}

/// English and Tamil written in Latin letters. Whole words.
const WORDS: [(Feeling, &str); 7] = [
    (Feeling::Joy, "happy glad yay yayy great awesome amazing fun lol haha hahaha hehe excited best nice super semma sema jolly santhosham sandhosham santhoshama magizhchi magilchi mass wow cool perfect"),
    (Feeling::Warm, "love luv lub miss missing darling dear baby babe honey cutie cute kiss hug hugs kadhal kaadhal anbu chellam chella kutty kutti kannu thangam uyir ammu adore"),
    (Feeling::Calm, "okay ok fine relaxed peaceful chill calm alright seri sari paravala parava nimmathi"),
    (Feeling::Tired, "tired sleepy sleep exhausted bored thookam thukkam tukkam tharuthu dull lazy yawn"),
    (Feeling::Stress, "stress stressed tension worried worry scared afraid anxious nervous pressure bayam bayama panic deadline exam busy kashtam kastam problem"),
    (Feeling::Sad, "sad cry crying upset hurt lonely alone depressed sogam kavalai azhuga aluga azhugai pain vali broken"),
    (Feeling::Angry, "angry mad annoyed irritated hate kovam kobam kovama kadupu erichal furious"),
];

/// Tamil script: the start of a word is enough, because Tamil words take many endings.
const TAMIL: [(&str, Feeling); 21] = [
    ("சந்தோஷ", Feeling::Joy), ("மகிழ்", Feeling::Joy), ("சூப்பர்", Feeling::Joy),
    ("காதல்", Feeling::Warm), ("அன்பு", Feeling::Warm), ("செல்ல", Feeling::Warm), ("முத்த", Feeling::Warm), ("தங்க", Feeling::Warm),
    ("நிம்மதி", Feeling::Calm), ("பரவாயில்ல", Feeling::Calm),
    ("தூக்க", Feeling::Tired), ("களைப்", Feeling::Tired),
    ("பய", Feeling::Stress), ("கஷ்ட", Feeling::Stress), ("டென்ஷன்", Feeling::Stress),
    ("சோக", Feeling::Sad), ("கவலை", Feeling::Sad), ("அழு", Feeling::Sad), ("வலி", Feeling::Sad),
    ("கோப", Feeling::Angry), ("எரிச்சல்", Feeling::Angry),
];

/// One character each; a variation selector after it does not matter.
const EMOJI: [(Feeling, &str); 7] = [
    (Feeling::Joy, "😂🤣😊😁😄😃😆🥳🎉😎👍✨"),
    (Feeling::Warm, "❤😍🥰😘💕💖💗💓💞💘😙🤗💋♥"),
    (Feeling::Calm, "🙂😌☺🙏"),
    (Feeling::Tired, "😴🥱😪"),
    (Feeling::Stress, "😰😟😥😨😬😓"),
    (Feeling::Sad, "😢😭😔😞💔🥺😿☹🙁"),
    (Feeling::Angry, "😡😤🤬😠👿"),
];

const NEGATIONS: [&str; 12] = ["not", "no", "never", "dont", "don't", "isnt", "isn't", "illa", "illai", "ille", "venam", "vendam"];
const NEGATIONS_AFTER: [&str; 3] = ["illa", "illai", "ille"];

/// Letters, the marks on them (Tamil vowel signs and dots, accents) and apostrophes make words.
pub(super) fn word_char(c: char) -> bool {
    c.is_alphabetic() || c == '\'' || ('\u{0B80}'..='\u{0BFF}').contains(&c) || ('\u{0300}'..='\u{036F}').contains(&c)
}

fn feeling_of(word: &str) -> Option<Feeling> {
    let listed = WORDS.iter().find(|(_, list)| list.split(' ').any(|w| w == word)).map(|w| w.0);
    listed.or_else(|| TAMIL.iter().find(|(stem, _)| word.starts_with(stem)).map(|t| t.1))
}

/// How often each feeling is in a text.
pub fn feelings(text: &str) -> BTreeMap<Feeling, u32> {
    let mut counts = BTreeMap::new();
    // Phones type a curly apostrophe.
    let lower = text.to_lowercase().replace('’', "'");
    let words: Vec<&str> = lower.split(|c| !word_char(c)).filter(|w| !w.is_empty()).collect();
    for (i, word) in words.iter().enumerate() {
        let Some(feeling) = feeling_of(word) else { continue };
        // "not happy", "happy illa": a denied bright word counts as a low one, a denied low word for nothing.
        let denied = (i > 0 && NEGATIONS.contains(&words[i - 1])) || words.get(i + 1).is_some_and(|w| NEGATIONS_AFTER.contains(w));
        let counted = match denied {
            false => Some(feeling),
            true => (feeling.weight() > 0.0).then_some(Feeling::Sad),
        };
        if let Some(f) = counted {
            *counts.entry(f).or_insert(0) += 1;
        }
    }
    for c in text.chars() {
        if let Some((f, _)) = EMOJI.iter().find(|(_, list)| list.contains(c)) {
            *counts.entry(*f).or_insert(0) += 1;
        }
    }
    counts
}

/// `None` without texts.
pub fn summarize(texts: &[String]) -> Option<Day> {
    if texts.is_empty() {
        return None;
    }
    let mut total: BTreeMap<Feeling, u32> = BTreeMap::new();
    for text in texts {
        for (f, n) in feelings(text) {
            *total.entry(f).or_insert(0) += n;
        }
    }
    let hits: u32 = total.values().sum();
    if hits == 0 {
        return Some(Day { valence: 0, top: None, messages: texts.len() });
    }
    let valence = total.iter().map(|(f, n)| f.weight() * f64::from(*n)).sum::<f64>() / f64::from(hits);
    // The most frequent; of two as frequent, the first in the list above.
    let top = total.iter().max_by_key(|(f, n)| (**n, std::cmp::Reverse(**f))).map(|x| *x.0);
    Some(Day { valence: ((valence * 100.0) as i32).clamp(-100, 100), top, messages: texts.len() })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn of(text: &str) -> Vec<(Feeling, u32)> {
        feelings(text).into_iter().collect()
    }

    #[test]
    fn english_tanglish_tamil_and_emoji() {
        assert_eq!(of("I'm so happy today"), [(Feeling::Joy, 1)]);
        assert_eq!(of("love you chellam"), [(Feeling::Warm, 2)]);
        assert_eq!(of("romba kovama iruku"), [(Feeling::Angry, 1)]);
        assert_eq!(of("எனக்கு சோகமா இருக்கு"), [(Feeling::Sad, 1)]);
        assert_eq!(of("😍😂"), [(Feeling::Joy, 1), (Feeling::Warm, 1)]);
        assert_eq!(of("❤️"), [(Feeling::Warm, 1)]);
        assert_eq!(of("reached office, call later"), []);
    }

    #[test]
    fn denied_bright_words_turn_low() {
        assert_eq!(of("not happy with this"), [(Feeling::Sad, 1)]);
        assert_eq!(of("happy illa da"), [(Feeling::Sad, 1)]);
        assert_eq!(of("I don’t love it"), [(Feeling::Sad, 1)]);
        assert_eq!(of("I'm not angry"), []);
    }

    #[test]
    fn a_day_is_summed_up() {
        let day = |texts: &[&str]| summarize(&texts.iter().map(|t| t.to_string()).collect::<Vec<_>>());
        assert_eq!(day(&[]), None);
        assert_eq!(day(&["see you at 5"]), Some(Day { valence: 0, top: None, messages: 1 }));
        assert_eq!(day(&["ok reached", "where are you"]).unwrap().top, Some(Feeling::Calm));
        let bright = day(&["miss you baby ❤️ love you", "semma happy today 😂", "so tired"]).unwrap();
        assert_eq!(bright.top, Some(Feeling::Warm));
        assert!(bright.valence > 50);
        assert!(day(&["so much tension", "exam stress", "sad 😢"]).unwrap().valence < -50);
        // A tie goes to the first of the list.
        assert_eq!(day(&["happy sad"]).unwrap().top, Some(Feeling::Joy));
    }

    #[test]
    fn ids_are_read_back() {
        for f in Feeling::ALL {
            assert_eq!(Feeling::of(f.id()), Some(f));
        }
        assert_eq!(Feeling::of(""), None);
    }
}
