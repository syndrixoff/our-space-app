//! What happens to the pet, what it answers, and the lines it says at once.

use crate::api::Mood;
use crate::pet::state::PetState;
use crate::pet::Dice;

/// How it moves with a line. The model knows these names.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Anim {
    Bounce,
    Jump,
    Spin,
    Wiggle,
    Dance,
    Nuzzle,
    Blush,
    HeartEyes,
    Wave,
    Eat,
    Yawn,
    Sleep,
    Cry,
    Hide,
    LookAround,
}

impl Anim {
    pub const ALL: [Anim; 15] = [Anim::Bounce, Anim::Jump, Anim::Spin, Anim::Wiggle, Anim::Dance, Anim::Nuzzle, Anim::Blush, Anim::HeartEyes, Anim::Wave, Anim::Eat, Anim::Yawn, Anim::Sleep, Anim::Cry, Anim::Hide, Anim::LookAround];
    /// `heart_eyes`, `look_around` and so on.
    pub fn id(self) -> &'static str {
        match self {
            Anim::Bounce => "bounce",
            Anim::Jump => "jump",
            Anim::Spin => "spin",
            Anim::Wiggle => "wiggle",
            Anim::Dance => "dance",
            Anim::Nuzzle => "nuzzle",
            Anim::Blush => "blush",
            Anim::HeartEyes => "heart_eyes",
            Anim::Wave => "wave",
            Anim::Eat => "eat",
            Anim::Yawn => "yawn",
            Anim::Sleep => "sleep",
            Anim::Cry => "cry",
            Anim::Hide => "hide",
            Anim::LookAround => "look_around",
        }
    }
    pub fn of(id: &str) -> Option<Self> {
        Anim::ALL.into_iter().find(|a| a.id() == id)
    }
}

/// Something that happened, seen from this device.
// Every event the model knows. The page raises only some of them, as the Kotlin app did.
#[allow(dead_code)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Cue {
    OpenedApp,
    Fed,
    Played,
    Hugged,
    Petted,
    Poked,
    Tickled,
    MessageReceived,
    ContactCameOnline,
    LongAbsence,
    StreakMilestone,
    GoodNight,
    GoodMorning,
    LevelUp,
    Hungry,
    Sleepy,
    SosReceived,
    SosSent,
    ChatTense,
    MadeUp,
}

impl Cue {
    /// The model's name for it (one of `lines::EVENTS`).
    pub fn id(self) -> &'static str {
        match self {
            Cue::OpenedApp => "opened_app",
            Cue::Fed => "fed",
            Cue::Played => "played",
            Cue::Hugged => "hugged",
            Cue::Petted => "petted",
            Cue::Poked => "poked",
            Cue::Tickled => "tickled",
            Cue::MessageReceived => "message_received",
            Cue::ContactCameOnline => "partner_came_online", // the model's trained name
            Cue::LongAbsence => "long_absence",
            Cue::StreakMilestone => "streak_milestone",
            Cue::GoodNight => "goodnight",
            Cue::GoodMorning => "good_morning",
            Cue::LevelUp => "level_up",
            Cue::Hungry => "hungry",
            Cue::Sleepy => "sleepy",
            Cue::SosReceived => "sos_received",
            Cue::SosSent => "sos_sent",
            Cue::ChatTense => "chat_tense",
            Cue::MadeUp => "made_up",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum By {
    Me,
    Contact,
    Nobody,
}

impl By {
    /// The model's trained name for this person. Only for the prompt, never shown.
    pub fn id(self) -> &'static str {
        match self {
            By::Me => "you",
            By::Contact => "partner",
            By::Nobody => "none",
        }
    }
}

/// One line with the way to say it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Reply {
    /// 1 to 90 characters.
    pub say: String,
    pub mood: Mood,
    pub anim: Anim,
    /// One emoji or empty.
    pub emote: String,
}

type Way = (Mood, Anim, &'static str);

/// The built-in answer, at once. Repeats none of `recent` unless all were used. After an SOS and in a
/// tense chat it is never playful.
pub fn react(state: &PetState, cue: Cue, by: By, hour: u32, recent: &[String], dice: &mut Dice) -> Reply {
    let (lines, (mood, anim, emote)) = answers(state, cue, by, hour);
    let fresh: Vec<&String> = lines.iter().filter(|l| !recent.contains(l)).collect();
    let say = match fresh.is_empty() {
        true => dice.pick(&lines).cloned(),
        false => dice.pick(&fresh).map(|l| (*l).clone()),
    };
    Reply { say: say.unwrap_or_default(), mood, anim, emote: emote.into() }
}

fn answers(state: &PetState, cue: Cue, by: By, hour: u32) -> (Vec<String>, Way) {
    let them = by == By::Contact;
    let say = |lines: &[&str], way: Way| (lines.iter().map(|l| l.to_string()).collect(), way);
    match cue {
        Cue::Fed => {
            let eat = |mood| (mood, Anim::Eat, "🍓");
            if them {
                say(&["Your contact fed me! Yum yum!", "Snack from your contact! Best day!", "Tummy happy! Your contact fed me."], eat(Mood::Happy))
            } else if state.hunger > 60 {
                say(&["Finally, food! Thank you!", "I was SO hungry. You're my hero!", "Nom nom nom... more please?"], eat(Mood::Excited))
            } else {
                say(&["Yummy! Thank you!", "Nom nom! Tasty!", "Mmm, my favourite!"], eat(Mood::Happy))
            }
        }
        Cue::Played if state.energy < 25 => say(&["So fun... but I'm getting sleepy.", "One more... *yawn*... maybe later?"], (Mood::Sleepy, Anim::Yawn, "💤")),
        Cue::Played if them => say(&["Your contact played with me! Wheee!", "We played tag! Your contact is fast!"], (Mood::Playful, Anim::Dance, "✨")),
        Cue::Played => say(&["Wheee! Again, again!", "Catch! Haha, I win!", "Best game ever!"], (Mood::Playful, Anim::Jump, "✨")),
        Cue::Hugged if them => say(&["Your contact just hugged me! Hug them back?", "Warm hug from your contact!", "Your contact says hi with a hug!"], (Mood::Loving, Anim::Nuzzle, "🤗")),
        Cue::Hugged => say(&["Squeeeze! Best hug!", "Warm and cozy... don't let go!", "Hugs make me float!"], (Mood::Loving, Anim::HeartEyes, "🤗")),
        Cue::Petted => say(&["Hehe, that's the spot!", "Soft pats... so nice.", "More pats please!"], (Mood::Happy, Anim::Nuzzle, "✨")),
        Cue::Poked => say(&["Hey! Hehe!", "Boop!", "That tickles!", "Eep!"], (Mood::Playful, Anim::Wiggle, "")),
        Cue::Tickled => say(&["Hahaha stop! No, don't stop!", "Tickle attack! Hehe!"], (Mood::Playful, Anim::Wiggle, "😆")),
        Cue::MessageReceived => say(&["Ooh, a message from your contact!", "Your contact wrote to you!"], (Mood::Excited, Anim::Bounce, "💌")),
        Cue::ContactCameOnline => say(&["Your contact is here! Yay!", "Look who's online!"], (Mood::Excited, Anim::Wave, "👋")),
        Cue::LongAbsence => say(&["You're back! I missed you!", "Yay, you came! I saved you a spot."], (Mood::Excited, Anim::Jump, "🥺")),
        Cue::StreakMilestone => (
            vec![format!("{} days in a row! Great teamwork!", state.streak), format!("Streak power! {} days!", state.streak)],
            (Mood::Excited, Anim::Dance, "🔥"),
        ),
        Cue::LevelUp => (
            vec![
                format!("Level {}! I'm growing up thanks to you both!", state.level()),
                format!("Look, level {}! All that care is working!", state.level()),
                "Level up! You both are the best!".into(),
            ],
            (Mood::Excited, Anim::Spin, "🎉"),
        ),
        Cue::GoodNight => say(&["Goodnight... sweet dreams...", "Time to sleep... *yawn*"], (Mood::Sleepy, Anim::Sleep, "🌙")),
        Cue::GoodMorning => say(&["Good morning! Breakfast?", "Rise and shine!"], (Mood::Happy, Anim::Wave, "🌞")),
        Cue::Hungry => say(&["My tummy is rumbling...", "Is it snack time? Please?"], (Mood::Hungry, Anim::LookAround, "🍓")),
        Cue::Sleepy => say(&["So... sleepy...", "Can we nap a little?"], (Mood::Sleepy, Anim::Yawn, "💤")),
        // Never playful from here to the SOS lines.
        Cue::ChatTense => say(&["Soft voices, please? I'm right here.", "A short break? I'll wait right here.", "Can we all be gentle for a bit?"], (Mood::Worried, Anim::Nuzzle, "💛")),
        Cue::MadeUp => say(&["All calm again! My ears are so happy.", "Yay, friendly again!", "That's better! I like it when it's cozy."], (Mood::Happy, Anim::Dance, "✨")),
        Cue::SosReceived => say(&["I'm right here. Check the map and reach them now."], (Mood::Worried, Anim::LookAround, "")),
        // An SOS is only queued here: the chat says whether it went out.
        Cue::SosSent => say(&["I'm right here. Call emergency services if you need them."], (Mood::Worried, Anim::LookAround, "")),
        Cue::OpenedApp => match state.mood(hour) {
            Mood::Hungry => say(&["Hi! My tummy is empty...", "Food? Pretty please?"], (Mood::Hungry, Anim::LookAround, "🍓")),
            Mood::Sleepy => say(&["*yawn* Hi there...", "Sleepy hello..."], (Mood::Sleepy, Anim::Yawn, "💤")),
            Mood::Sad => say(&["I missed you! Play with me?", "Hi... can I have a hug?"], (Mood::Sad, Anim::LookAround, "🥺")),
            Mood::Loving => say(&["Hi! So glad to see you!", "You're here! My favourite person!"], (Mood::Loving, Anim::HeartEyes, "💛")),
            _ => (vec![format!("Hi! I'm {}!", state.name), "Yay, you're here!".into(), "Hello hello!".into()], (Mood::Happy, Anim::Wave, "👋")),
        },
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::Species;
    use crate::pet::prompt::prompt;

    const CUES: [Cue; 20] = [Cue::OpenedApp, Cue::Fed, Cue::Played, Cue::Hugged, Cue::Petted, Cue::Poked, Cue::Tickled, Cue::MessageReceived, Cue::ContactCameOnline, Cue::LongAbsence, Cue::StreakMilestone, Cue::GoodNight, Cue::GoodMorning, Cue::LevelUp, Cue::Hungry, Cue::Sleepy, Cue::SosReceived, Cue::SosSent, Cue::ChatTense, Cue::MadeUp];

    fn state(hunger: u32, energy: u32) -> PetState {
        PetState { name: "Mochi".into(), species: Species::Bunny, born_at: 0, hunger, happiness: 70, energy, bond: 50, care_days: 1, streak: 7, cared_today: true, they_cared_today: false, xp: 40, goals: Default::default() }
    }

    #[test]
    fn names_the_model_knows() {
        assert!(CUES.iter().all(|c| prompt().events.iter().any(|e| e == c.id())));
        assert!(Anim::ALL.iter().all(|a| Anim::of(a.id()) == Some(*a) && prompt().grammar.contains(a.id())));
        assert_eq!(Anim::of("fly"), None);
    }

    #[test]
    fn every_cue_has_a_line_for_everyone_and_every_state() {
        let mut dice = Dice::new(1);
        for cue in CUES {
            for by in [By::Me, By::Contact, By::Nobody] {
                for (hunger, energy, hour) in [(10, 80, 12), (90, 80, 12), (10, 10, 3)] {
                    let r = react(&state(hunger, energy), cue, by, hour, &[], &mut dice);
                    assert!((1..=90).contains(&r.say.chars().count()), "{cue:?}: {}", r.say);
                    assert!(prompt().emotes.contains(&r.emote), "{}", r.emote);
                }
            }
        }
    }

    #[test]
    fn a_line_is_not_repeated_until_all_were_used() {
        let (s, mut dice) = (state(10, 80), Dice::new(4));
        let mut used = Vec::new();
        for _ in 0..3 {
            used.push(react(&s, Cue::Fed, By::Me, 12, &used, &mut dice).say);
        }
        let mut sorted = used.clone();
        sorted.sort();
        sorted.dedup();
        assert_eq!(sorted.len(), 3);
        assert!(used.contains(&react(&s, Cue::Fed, By::Me, 12, &used, &mut dice).say));
    }

    #[test]
    fn who_and_how_it_is_change_the_answer() {
        let mut dice = Dice::new(1);
        let mut get = |s: PetState, cue, by| react(&s, cue, by, 12, &[], &mut dice);
        assert!(get(state(10, 80), Cue::Fed, By::Contact).say.contains("contact"));
        assert_eq!(get(state(70, 80), Cue::Fed, By::Me).mood, Mood::Excited);
        assert_eq!(get(state(10, 20), Cue::Played, By::Me).anim, Anim::Yawn);
        assert!(get(state(10, 80), Cue::StreakMilestone, By::Nobody).say.contains("7 days"));
        for cue in [Cue::SosReceived, Cue::SosSent, Cue::ChatTense] {
            let r = get(state(10, 80), cue, By::Nobody);
            assert_eq!(r.mood, Mood::Worried);
            assert!(matches!(r.anim, Anim::Nuzzle | Anim::LookAround));
        }
    }
}
