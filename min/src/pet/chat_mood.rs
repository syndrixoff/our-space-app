//! What the pet may notice of the chat: one word for the last hour, never a text.

use std::collections::BTreeSet;

use crate::api::Millis;
use crate::pet::voice::Cue;
use crate::together::insights::Feeling;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ChatMood {
    Tense,
    Low,
    Loving,
    Cheerful,
}

impl ChatMood {
    /// The word in the model's data.
    pub fn id(self) -> &'static str {
        match self {
            ChatMood::Tense => "tense",
            ChatMood::Low => "low",
            ChatMood::Loving => "loving",
            ChatMood::Cheerful => "cheerful",
        }
    }
}

/// The feelings in one message.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Felt {
    pub from_me: bool,
    pub at: Millis,
    pub feelings: BTreeSet<Feeling>,
}

impl Felt {
    /// Keeps only the feelings of a text, never its words.
    pub fn of(from_me: bool, at: Millis, text: &str) -> Self {
        Felt { from_me, at, feelings: crate::together::insights::feelings(text).into_keys().collect() }
    }
}

/// How far back the mood looks.
pub const WINDOW_MS: i64 = 60 * 60_000;
const QUIET_MS: i64 = 20 * 60_000;
const MADE_UP_MS: i64 = 3 * 60 * 60_000;

/// `None` for fewer than 4 messages in the last hour, or when nothing stands out. Each message counts
/// once for each feeling, so one long message cannot tip it.
pub fn mood(messages: &[Felt], now: Millis) -> Option<ChatMood> {
    let recent: Vec<&Felt> = messages.iter().filter(|m| (now - WINDOW_MS..=now).contains(&m.at)).collect();
    if recent.len() < 4 {
        return None;
    }
    let upset = |mine: bool| recent.iter().filter(|m| m.from_me == mine && (m.feelings.contains(&Feeling::Angry) || m.feelings.contains(&Feeling::Stress))).count();
    let count = |f: Feeling| recent.iter().filter(|m| m.feelings.contains(&f)).count();
    let (mine, theirs) = (upset(true), upset(false));
    let (sad, warm, joy) = (count(Feeling::Sad), count(Feeling::Warm), count(Feeling::Joy));
    // Upset words on both sides, and more of them than warm ones.
    if mine >= 1 && theirs >= 1 && mine + theirs >= 3 && mine + theirs > warm {
        Some(ChatMood::Tense)
    } else if sad >= 2 && sad > joy + warm {
        Some(ChatMood::Low)
    } else if warm >= 3 && warm >= joy {
        Some(ChatMood::Loving)
    } else if joy >= 3 {
        Some(ChatMood::Cheerful)
    } else {
        None
    }
}

/// Turns changes of the mood into cues: tense once and then 20 quiet minutes, made up within 3 hours.
/// In memory only: nothing of a tense chat is stored.
#[derive(Default)]
pub struct ChatWatch {
    last: Option<ChatMood>,
    tense_at: Option<Millis>,
    spoke_at: Option<Millis>,
}

impl ChatWatch {
    pub fn next(&mut self, mood: Option<ChatMood>, now: Millis) -> Option<Cue> {
        let before = std::mem::replace(&mut self.last, mood);
        match mood {
            Some(ChatMood::Tense) => {
                self.tense_at = Some(now);
                if before == mood || self.spoke_at.is_some_and(|at| now - at < QUIET_MS) {
                    return None;
                }
                self.spoke_at = Some(now);
                Some(Cue::ChatTense)
            }
            Some(ChatMood::Loving | ChatMood::Cheerful) if self.tense_at.is_some_and(|at| now - at <= MADE_UP_MS) => {
                self.tense_at = None;
                self.spoke_at = Some(now);
                Some(Cue::MadeUp)
            }
            _ => None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const NOW: Millis = 1_766_000_000_000;

    fn msg(from_me: bool, ago: i64, feelings: &[Feeling]) -> Felt {
        Felt { from_me, at: NOW - ago * 60_000, feelings: feelings.iter().copied().collect() }
    }
    fn chat(of: &[(bool, &[Feeling])]) -> Option<ChatMood> {
        mood(&of.iter().map(|(me, f)| msg(*me, 5, f)).collect::<Vec<_>>(), NOW)
    }

    #[test]
    fn upset_words_on_both_sides_make_it_tense() {
        use Feeling::*;
        assert_eq!(chat(&[(true, &[Angry]), (false, &[Stress]), (true, &[Angry]), (false, &[])]), Some(ChatMood::Tense));
        assert_eq!(chat(&[(true, &[Angry]), (true, &[Angry]), (false, &[]), (false, &[]), (true, &[Angry])]), None, "one side only");
        // As many warm words as upset ones.
        assert_eq!(chat(&[(true, &[Angry, Warm]), (false, &[Angry, Warm]), (true, &[Angry, Warm]), (false, &[])]), Some(ChatMood::Loving));
    }

    #[test]
    fn low_warm_and_cheerful() {
        use Feeling::*;
        assert_eq!(chat(&[(true, &[Sad]), (false, &[Sad]), (true, &[]), (false, &[])]), Some(ChatMood::Low));
        assert_eq!(chat(&[(true, &[Warm]), (false, &[Warm]), (true, &[Warm]), (false, &[])]), Some(ChatMood::Loving));
        assert_eq!(chat(&[(true, &[Joy]), (false, &[Joy]), (true, &[Joy]), (false, &[])]), Some(ChatMood::Cheerful));
        assert_eq!(chat(&[(true, &[Calm]), (false, &[]), (true, &[]), (false, &[])]), None);
    }

    #[test]
    fn too_little_or_too_long_ago_says_nothing() {
        let angry = |me, ago| msg(me, ago, &[Feeling::Angry]);
        assert_eq!(mood(&[angry(true, 5), angry(false, 5), angry(true, 5)], NOW), None);
        let old = [angry(true, 90), angry(false, 90), angry(true, 61), angry(false, 90)];
        assert_eq!(mood(&old, NOW), None);
        assert_eq!(mood(&[angry(true, 60), angry(false, 0), angry(true, 1), angry(false, 2)], NOW), Some(ChatMood::Tense));
    }

    #[test]
    fn it_speaks_up_once_and_again_when_all_is_warm() {
        let mut w = ChatWatch::default();
        let (tense, warm) = (Some(ChatMood::Tense), Some(ChatMood::Loving));
        assert_eq!(w.next(tense, NOW), Some(Cue::ChatTense));
        assert_eq!(w.next(tense, NOW + 60_000), None);
        assert_eq!(w.next(None, NOW + 120_000), None);
        assert_eq!(w.next(warm, NOW + 30 * 60_000), Some(Cue::MadeUp));
        assert_eq!(w.next(Some(ChatMood::Cheerful), NOW + 40 * 60_000), None);
    }

    #[test]
    fn a_quick_second_time_waits_and_made_up_only_counts_soon() {
        let mut w = ChatWatch::default();
        let tense = Some(ChatMood::Tense);
        let min = |m: i64| NOW + m * 60_000;
        assert_eq!(w.next(tense, NOW), Some(Cue::ChatTense));
        assert_eq!(w.next(None, min(1)), None);
        assert_eq!(w.next(tense, min(5)), None);
        assert_eq!(w.next(None, min(21)), None);
        assert_eq!(w.next(tense, min(26)), Some(Cue::ChatTense));
        assert_eq!(w.next(Some(ChatMood::Loving), min(26 + 4 * 60)), None);
    }
}
