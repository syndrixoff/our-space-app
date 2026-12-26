//! Turns one event into one line: the model gets two tries within a time limit, then a built-in line speaks.

use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::SeqCst};
use std::sync::mpsc::{self, RecvTimeoutError};
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant};

use chrono::Timelike;

use crate::api::{Clock, Millis, Mood, PetAsk, PetBrain};
use crate::pet::chat_mood::ChatMood;
use crate::pet::keeper::{Names, PetKeeper};
use crate::pet::lines::{self, Rejection, Said};
use crate::pet::memory::Local;
use crate::pet::prompt::{self, prompt, time_of_day};
use crate::pet::rules::{self, Facts};
use crate::pet::state::{local_time, PetState};
use crate::pet::voice::{Anim, By, Reply};
use crate::pet::{whims, Dice};

/// Something that happened, in the model's words.
#[derive(Debug, Clone)]
pub struct Heard {
    /// `Cue::id`.
    pub kind: String,
    pub by: By,
    /// When it happened, not when it came in.
    pub at: Millis,
    pub state: PetState,
    pub names: Names,
    pub online: String,
    pub chat: Option<ChatMood>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum From {
    Model,
    /// The model's second try.
    Retried,
    BuiltIn,
    Sos,
    /// A newer event came: nothing is said to this one.
    Skipped,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Spoken {
    /// `None`: keep moving and stay quiet.
    pub reply: Option<Reply>,
    pub from: From,
    pub rejected: Vec<Rejection>,
}

/// Time to the first words elsewhere, and on the pet's page.
#[cfg(test)]
pub const LIMIT_MS: u32 = 5_000;
pub const PAGE_LIMIT_MS: u32 = 7_000;

/// The newest event wins: `next` when it happens (it stops the line being written), then hand
/// `is_newest` to `speak` as `wanted`.
#[derive(Default)]
pub struct Turns(AtomicU64);

impl Turns {
    pub fn next(&self, brain: &dyn PetBrain) -> u64 {
        // First the turn, then the stop: the older line looks at the turn after it resumed the brain.
        let turn = self.0.fetch_add(1, SeqCst) + 1;
        brain.cancel();
        turn
    }
    pub fn is_newest(&self, turn: u64) -> bool {
        self.0.load(SeqCst) == turn
    }
}

/// A model that did not stop when asked is not used again until the app restarts.
static STALLED: AtomicBool = AtomicBool::new(false);

/// What the model's thread tells while it writes.
enum Word {
    /// The checked words so far.
    Shown(String),
    /// A sentence did not pass; writing stops.
    Cut(Rejection),
    Done(Option<String>),
}

/// What a line is checked against, owned, so the model's thread can check too.
#[derive(Clone)]
struct Check {
    kind: String,
    time: &'static str,
    state: PetState,
    chat: Option<ChatMood>,
    memory: Option<String>,
    said: Said,
}

impl Check {
    fn facts(&self) -> Facts<'_> {
        let s = &self.state;
        Facts {
            kind: &self.kind,
            time: self.time,
            hunger: s.hunger,
            happiness: s.happiness,
            energy: s.energy,
            bond: s.bond,
            streak: s.streak,
            chat: self.chat,
            memory: self.memory.as_deref(),
        }
    }
    fn reject(&self, say: &str, whole: bool) -> Option<Rejection> {
        lines::reject(say, &self.facts(), &self.said, whole)
    }
}

/// Works on one event at a time; keep it on one background thread.
pub struct Speaker {
    brain: Arc<dyn PetBrain>,
    clock: Arc<dyn Clock>,
    dice: Dice,
    local: Local,
    /// Whether an SOS was a short while ago.
    calm: fn(&dyn Clock) -> bool,
    /// The last lines and the last kinds of event.
    lines: Vec<String>,
    recent: Vec<String>,
    stalled: &'static AtomicBool,
    /// How long a model gets to stop when asked.
    grace: Duration,
    /// Once words show, how much longer it may take to finish.
    write_on: Duration,
}

fn keep(list: &mut Vec<String>, item: String, most: usize) {
    list.push(item);
    let over = list.len().saturating_sub(most);
    list.drain(..over);
}

impl Speaker {
    pub fn new(brain: Arc<dyn PetBrain>, clock: Arc<dyn Clock>, dice: Dice) -> Self {
        Speaker {
            brain,
            clock,
            dice,
            local: local_time,
            calm: whims::calm,
            lines: Vec::new(),
            recent: Vec::new(),
            stalled: &STALLED,
            grace: Duration::from_secs(1),
            write_on: Duration::from_secs(12),
        }
    }

    /// Forgets the recent lines and events.
    pub fn clear(&mut self) {
        self.lines.clear();
        self.recent.clear();
    }

    /// Slow. An SOS never reaches the model or the memory. `wanted` turns false when a newer event
    /// came. `on_words` gets the checked words so far while the model still writes. `limit_ms`: time to
    /// the first words, 5,000 elsewhere and 7,000 on the pet's page.
    pub fn speak(&mut self, h: &Heard, keeper: Option<&PetKeeper>, limit_ms: u32, wanted: &dyn Fn() -> bool, on_words: &mut dyn FnMut(&str)) -> Spoken {
        if h.kind.starts_with("sos_") {
            return Spoken { reply: Some(lines::sos(&h.kind, &h.names, &mut self.dice)), from: From::Sos, rejected: Vec::new() };
        }
        let now = self.clock.now();
        let hour = (self.local)(now).hour();
        let dice = &mut self.dice;
        // The memory block comes before the event is logged, or "first" and "rare" would be wrong.
        // A locked or broken memory only means the pet remembers nothing now.
        let (memory, likes) = keeper
            .and_then(|k| {
                k.with_memory(|m| {
                    let block = m.block(&h.kind, now, dice);
                    m.log(&h.kind, h.by, h.at);
                    (block, m.likes())
                })
                .ok()
            })
            .unwrap_or_default();
        let input = prompt::input(&prompt::Input {
            state: &h.state,
            names: &h.names,
            hour,
            online: &h.online,
            chat: h.chat,
            kind: &h.kind,
            by: h.by,
            recent: &self.recent,
            memory: memory.as_deref(),
        });
        keep(&mut self.recent, h.kind.clone(), 3);
        let mut own_words = likes;
        own_words.push(h.state.name.clone());
        own_words.extend([&h.names.me, &h.names.contact].into_iter().flatten().cloned());
        let check = Check {
            kind: h.kind.clone(),
            time: time_of_day(hour),
            state: h.state.clone(),
            chat: h.chat,
            memory,
            said: Said { last: self.lines.clone(), disliked: keeper.and_then(|k| k.disliked().ok()).unwrap_or_default(), own_words },
        };
        let allowed = rules::allowed(&check.facts());
        // For a while after an SOS: no model, nothing lively, nothing playful.
        let calm = (self.calm)(&*self.clock);
        // Mood and move for words that came without their own.
        let (mood, anim) = if calm { (Mood::Calm, Anim::Nuzzle) } else { (allowed.moods[0], allowed.anims[0]) };
        let dressed = |say: String| Reply { say, mood, anim, emote: String::new() };

        let mut rejected = Vec::new();
        let mut reply = None;
        if !calm && self.brain.ready() && !self.stalled.load(SeqCst) {
            let grammar = rules::grammar(&prompt().grammar, &allowed);
            let deadline = Instant::now() + Duration::from_millis(limit_ms.into());
            self.brain.resume();
            for _ in 0..2 {
                if !wanted() {
                    break;
                }
                if Instant::now() >= deadline {
                    rejected.push(Rejection::TooSlow);
                    break;
                }
                let ask = PetAsk {
                    system: prompt().system.clone(),
                    event: input.clone(),
                    grammar: grammar.clone(),
                    seed: self.dice.next() as u32,
                    temperature: prompt().temperature,
                    top_p: prompt().top_p,
                    max_tokens: prompt().max_tokens,
                };
                let (raw, words, cut, late) = self.write(ask, &check, deadline, on_words);
                if late {
                    if words.is_empty() {
                        rejected.push(Rejection::TooSlow);
                    } else {
                        reply = Some(dressed(words));
                    }
                    break;
                }
                let why = if !words.is_empty() {
                    // Already shown, each sentence checked: keep the model's mood if all of it passed.
                    let full = raw.as_deref().and_then(prompt::parse).filter(|r| r.say == words || check.reject(&r.say, false).is_none());
                    reply = Some(full.unwrap_or_else(|| dressed(words)));
                    break;
                } else {
                    match raw.as_deref().map(prompt::parse) {
                        Some(Some(r)) => match check.reject(&r.say, true) {
                            Some(why) => why,
                            None => {
                                reply = Some(r);
                                break;
                            }
                        },
                        Some(None) => Rejection::Unreadable,
                        None => cut.unwrap_or(Rejection::Unreadable),
                    }
                };
                rejected.push(why);
            }
        }

        if reply.is_none() && !wanted() {
            return Spoken { reply: None, from: From::Skipped, rejected };
        }
        let from = match &reply {
            Some(_) if rejected.is_empty() => From::Model,
            Some(_) => From::Retried,
            None => From::BuiltIn,
        };
        let reply = reply.or_else(|| {
            let mut facts = check.facts();
            if calm {
                // The quiet lines are the ones for a tired pet.
                facts.energy = 0;
            }
            lines::fallback(&facts, h.by, &h.names, h.state.species.id(), &check.said, &mut self.dice).map(dressed)
        });
        if let Some(r) = &reply {
            keep(&mut self.lines, r.say.clone(), 10);
        }
        Spoken { reply, from, rejected }
    }

    /// One try on its own thread, so a stuck model cannot hold the pet up. Gives the whole reply, the
    /// words shown, why it was cut, and whether time ran out.
    fn write(&self, ask: PetAsk, check: &Check, deadline: Instant, on_words: &mut dyn FnMut(&str)) -> (Option<String>, String, Option<Rejection>, bool) {
        let (tell, told) = mpsc::channel();
        let (brain, check) = (self.brain.clone(), check.clone());
        thread::spawn(move || {
            let mut shown = 0;
            let raw = brain.write(&ask, &mut |so_far| {
                let Some(ready) = prompt::ready_words(so_far).filter(|r| r.len() > shown) else { return true };
                if let Some(why) = check.reject(&ready, false) {
                    let _ = tell.send(Word::Cut(why));
                    return false;
                }
                shown = ready.len();
                tell.send(Word::Shown(ready)).is_ok()
            });
            let _ = tell.send(Word::Done(raw));
        });
        let (mut words, mut cut) = (String::new(), None);
        let (mut until, mut extended) = (deadline, false);
        loop {
            match told.recv_timeout(until.saturating_duration_since(Instant::now())) {
                Ok(Word::Shown(w)) => {
                    on_words(&w);
                    words = w;
                }
                Ok(Word::Cut(why)) => cut = Some(why),
                Ok(Word::Done(raw)) => return (raw, words, cut, false),
                Err(RecvTimeoutError::Disconnected) => return (None, words, cut, false),
                // Words are showing: let it finish, within reason.
                Err(RecvTimeoutError::Timeout) if !words.is_empty() && !extended => {
                    extended = true;
                    until = Instant::now() + self.write_on;
                }
                Err(RecvTimeoutError::Timeout) => break,
            }
        }
        self.brain.cancel();
        let stop_by = Instant::now() + self.grace;
        loop {
            match told.recv_timeout(stop_by.saturating_duration_since(Instant::now())) {
                Ok(Word::Done(_)) | Err(RecvTimeoutError::Disconnected) => break,
                Ok(_) => {}
                Err(RecvTimeoutError::Timeout) => {
                    self.stalled.store(true, SeqCst);
                    break;
                }
            }
        }
        (None, words, cut, true)
    }
}

#[cfg(test)]
mod tests {
    use std::collections::VecDeque;
    use std::sync::{Condvar, Mutex};

    use super::*;
    use crate::api::fakes::{ManualClock, MemoryStore};
    use crate::api::{Species, Store};
    use crate::pet::memory::tests::{at, zone};

    /// Answers from a script; `Hang` waits until it is cancelled, or for `stuck` whatever happens.
    #[derive(Default)]
    struct Fake {
        script: Mutex<VecDeque<Act>>,
        asked: Mutex<Vec<PetAsk>>,
        cancelled: (Mutex<bool>, Condvar),
        /// Writes a character at a time.
        live: bool,
        off: bool,
    }
    enum Act {
        Say(String),
        Nothing,
        Hang,
        Stuck,
        /// Writes this far, then hangs.
        Partly(String),
    }
    impl Fake {
        fn hang(&self) {
            let (lock, wake) = &self.cancelled;
            let mut stop = lock.lock().unwrap();
            while !*stop {
                stop = wake.wait(stop).unwrap();
            }
        }
    }
    impl PetBrain for Fake {
        fn ready(&self) -> bool {
            !self.off
        }
        fn open(&self) {}
        fn close(&self) {}
        fn write(&self, ask: &PetAsk, on_text: &mut dyn FnMut(&str) -> bool) -> Option<String> {
            self.asked.lock().unwrap().push(ask.clone());
            let act = self.script.lock().unwrap().pop_front().unwrap_or(Act::Nothing);
            match act {
                Act::Say(raw) => {
                    if self.live {
                        for (i, c) in raw.char_indices() {
                            if !on_text(&raw[..i + c.len_utf8()]) {
                                return None;
                            }
                        }
                    }
                    Some(raw)
                }
                Act::Nothing => None,
                Act::Hang => {
                    self.hang();
                    None
                }
                Act::Stuck => {
                    thread::sleep(Duration::from_secs(3));
                    None
                }
                Act::Partly(raw) => {
                    on_text(&raw);
                    self.hang();
                    None
                }
            }
        }
        fn cancel(&self) {
            *self.cancelled.0.lock().unwrap() = true;
            self.cancelled.1.notify_all();
        }
        fn resume(&self) {
            *self.cancelled.0.lock().unwrap() = false;
        }
    }

    fn reply(say: &str) -> String {
        format!("{{\"say\":\"{say}\",\"mood\":\"loving\",\"anim\":\"nuzzle\",\"emote\":\"\"}}")
    }
    fn brain(acts: Vec<Act>) -> Arc<Fake> {
        Arc::new(Fake { script: Mutex::new(acts.into()), ..Fake::default() })
    }
    fn good() -> Act {
        Act::Say(reply("Kiwi's hugs are the coziest."))
    }
    fn speaker(brain: Arc<Fake>) -> Speaker {
        let mut s = Speaker::new(brain, Arc::new(ManualClock::new(at(20, 19, 0))), Dice::new(1));
        s.local = zone;
        s.calm = |_| false;
        s.stalled = Box::leak(Box::default());
        s.grace = Duration::from_millis(200);
        s.write_on = Duration::from_millis(300);
        s
    }
    fn heard(kind: &str) -> Heard {
        Heard {
            kind: kind.into(),
            by: By::Contact,
            at: at(20, 18, 30),
            state: PetState { name: "Mochi".into(), species: Species::Bunny, born_at: 0, hunger: 30, happiness: 70, energy: 80, bond: 50, care_days: 5, streak: 3, cared_today: true, they_cared_today: true, xp: 0, goals: Default::default() },
            names: Names { me: Some("Sunny".into()), contact: Some("Kiwi".into()) },
            online: "both".into(),
            chat: None,
        }
    }
    fn say(s: &mut Speaker, h: &Heard, keeper: Option<&PetKeeper>, limit: u32) -> (Spoken, Vec<String>) {
        let mut shown = Vec::new();
        let spoken = s.speak(h, keeper, limit, &|| true, &mut |w| shown.push(w.to_string()));
        (spoken, shown)
    }
    fn words(s: &Spoken) -> &str {
        &s.reply.as_ref().expect("a line").say
    }
    fn keeper() -> (Arc<MemoryStore>, PetKeeper) {
        let store = Arc::new(MemoryStore::default());
        let keeper = PetKeeper::open_in(store.clone(), zone).unwrap();
        (store, keeper)
    }

    #[test]
    fn a_good_reply_is_said_as_it_is() {
        let fake = brain(vec![good()]);
        let (spoken, shown) = say(&mut speaker(fake.clone()), &heard("hugged"), None, LIMIT_MS);
        assert_eq!((spoken.from, spoken.rejected.len(), words(&spoken)), (From::Model, 0, "Kiwi's hugs are the coziest."));
        assert!(shown.is_empty());
        let asked = fake.asked.lock().unwrap();
        assert!(asked[0].event.contains("\"time\":\"evening\""), "{}", asked[0].event);
        assert!(asked[0].grammar.contains("mood ::= \"loving\" | \"happy\" | \"shy\""));
        assert_eq!((asked[0].max_tokens, asked[0].system.as_str()), (80, prompt().system.as_str()));
    }

    #[test]
    fn a_bad_reply_is_tried_again_once() {
        for (bad, why) in [
            (Act::Say("hugs!!".into()), Rejection::Unreadable),
            (Act::Say(reply("That was our 99th hug!")), Rejection::NotGrounded),
            (Act::Say(reply("I'm so sleepy.")), Rejection::AgainstState),
            (Act::Say(reply("Hugs make me très happy.")), Rejection::OddCharacters),
            (Act::Say(reply("Kiwi knows you're okay now.")), Rejection::Banned),
            (Act::Nothing, Rejection::Unreadable),
        ] {
            let (spoken, _) = say(&mut speaker(brain(vec![bad, good()])), &heard("hugged"), None, LIMIT_MS);
            assert_eq!((spoken.from, spoken.rejected), (From::Retried, vec![why]));
        }
        let fake = brain(vec![Act::Nothing, Act::Say("no".into()), good()]);
        let (spoken, _) = say(&mut speaker(fake.clone()), &heard("hugged"), None, LIMIT_MS);
        assert_eq!((spoken.from, spoken.rejected.len(), fake.asked.lock().unwrap().len()), (From::BuiltIn, 2, 2));
        let r = spoken.reply.unwrap();
        assert!(!r.say.is_empty() && r.mood == crate::api::Mood::Loving);
    }

    #[test]
    fn a_recent_or_disliked_line_is_not_said_again() {
        let mut s = speaker(brain(vec![good(), good(), Act::Say(reply("A soft squeeze, thank you."))]));
        say(&mut s, &heard("hugged"), None, LIMIT_MS);
        let (spoken, _) = say(&mut s, &heard("hugged"), None, LIMIT_MS);
        assert_eq!((spoken.from, spoken.rejected.clone()), (From::Retried, vec![Rejection::Repeat]));
        let (store, k) = keeper();
        store.commit(vec![crate::api::Change::SetMeta("pet_ratings".into(), Some(r#"{"disliked":["Kiwi's hugs are the coziest!"]}"#.into()))]).unwrap();
        let (spoken, _) = say(&mut speaker(brain(vec![good()])), &heard("hugged"), Some(&k), LIMIT_MS);
        assert_eq!(spoken.rejected, [Rejection::Repeat, Rejection::Unreadable], "no second line in the script");
    }

    #[test]
    fn no_model_means_a_built_in_line_at_once() {
        let fake = Arc::new(Fake { off: true, ..Fake::default() });
        let mut h = heard("fed");
        h.by = By::Me;
        let (spoken, _) = say(&mut speaker(fake.clone()), &h, None, LIMIT_MS);
        assert_eq!((spoken.from, spoken.rejected.len(), fake.asked.lock().unwrap().len()), (From::BuiltIn, 0, 0));
        let r = spoken.reply.unwrap();
        assert_eq!((r.mood.id(), r.anim.id()), ("happy", "eat"));
    }

    #[test]
    fn after_an_sos_no_model_and_nothing_playful() {
        let fake = brain(vec![good()]);
        let mut s = speaker(fake.clone());
        s.calm = |_| true;
        let (spoken, _) = say(&mut s, &heard("hugged"), None, LIMIT_MS);
        assert_eq!((spoken.from, fake.asked.lock().unwrap().len()), (From::BuiltIn, 0));
        let r = spoken.reply.unwrap();
        assert!(whims::calm_allows(r.anim) && r.mood == Mood::Calm);
    }

    #[test]
    fn the_memory_is_read_before_the_event_is_logged_at_its_own_time() {
        let (store, k) = keeper();
        k.with_memory(|m| m.log("fed", By::Me, at(18, 9, 0))).unwrap();
        let fake = brain(vec![good(), Act::Say(reply("Another cozy hug from Kiwi."))]);
        let mut s = speaker(fake.clone());
        say(&mut s, &heard("hugged"), Some(&k), LIMIT_MS);
        say(&mut s, &heard("hugged"), Some(&k), LIMIT_MS);
        let asked = fake.asked.lock().unwrap();
        assert!(asked[0].event.contains("\"now\":\"first\""), "{}", asked[0].event);
        assert!(!asked[1].event.contains("\"now\":\"first\""));
        assert!(asked[1].event.contains("\"recent\":[\"hugged\"]"));
        let text = store.meta("pet_memory").unwrap().unwrap();
        assert!(text.contains(&format!("[\"hugged\",\"{}\",{}]", By::Contact.id(), at(20, 18, 30))), "{text}");
    }

    #[test]
    fn a_tense_chat_is_never_kept() {
        let (store, k) = keeper();
        k.with_memory(|m| m.log("fed", By::Me, at(18, 9, 0))).unwrap();
        let before = store.version();
        let fake = brain(vec![Act::Say(reply("Hey you both, a hug for me?"))]);
        say(&mut speaker(fake.clone()), &heard("chat_tense"), Some(&k), LIMIT_MS);
        assert_eq!(store.version(), before);
        assert!(fake.asked.lock().unwrap()[0].event.ends_with("\"memory\":{\"days\":3}}"));
    }

    #[test]
    fn an_sos_never_reaches_the_model_or_the_memory() {
        let (store, k) = keeper();
        let fake = brain(vec![good()]);
        let mut s = speaker(fake.clone());
        for kind in ["sos_sent", "sos_received"] {
            let spoken = s.speak(&heard(kind), Some(&k), LIMIT_MS, &|| false, &mut |_| {});
            assert_eq!(spoken.from, From::Sos);
            assert!(spoken.reply.is_some());
        }
        assert_eq!((fake.asked.lock().unwrap().len(), store.version()), (0, 0));
        say(&mut s, &heard("hugged"), None, LIMIT_MS);
        assert!(fake.asked.lock().unwrap()[0].event.contains("\"recent\":[]"));
    }

    #[test]
    fn a_slow_model_gives_a_built_in_line() {
        let fake = brain(vec![Act::Hang, good()]);
        let mut s = speaker(fake.clone());
        let start = Instant::now();
        let (spoken, _) = say(&mut s, &heard("hugged"), None, 150);
        assert_eq!((spoken.from, spoken.rejected), (From::BuiltIn, vec![Rejection::TooSlow]));
        assert!(start.elapsed() < Duration::from_secs(2));
        assert_eq!(fake.asked.lock().unwrap().len(), 1, "no retry once time is up");
        assert!(!s.stalled.load(SeqCst), "it stopped when asked");
    }

    #[test]
    fn a_stuck_model_is_not_used_again() {
        let fake = brain(vec![Act::Stuck, good()]);
        let mut s = speaker(fake.clone());
        let start = Instant::now();
        let (spoken, _) = say(&mut s, &heard("hugged"), None, 100);
        assert_eq!(spoken.from, From::BuiltIn);
        assert!(start.elapsed() < Duration::from_secs(2), "{:?}", start.elapsed());
        assert!(s.stalled.load(SeqCst));
        let (spoken, _) = say(&mut s, &heard("fed"), None, 100);
        assert_eq!((spoken.from, fake.asked.lock().unwrap().len()), (From::BuiltIn, 1));
    }

    #[test]
    fn a_newer_event_takes_over() {
        let (store, k) = keeper();
        let fake = brain(vec![good()]);
        let spoken = speaker(fake.clone()).speak(&heard("hugged"), Some(&k), LIMIT_MS, &|| false, &mut |_| {});
        assert_eq!((spoken.from, spoken.reply), (From::Skipped, None));
        assert_eq!(fake.asked.lock().unwrap().len(), 0);
        assert!(store.meta("pet_memory").unwrap().unwrap().contains("hugged"), "still remembered");

        let fake = brain(vec![Act::Hang, good()]);
        let turns = Arc::new(Turns::default());
        let turn = turns.next(&*fake);
        let other = (turns.clone(), fake.clone());
        let newer = thread::spawn(move || {
            thread::sleep(Duration::from_millis(100));
            other.0.next(&*other.1);
        });
        let start = Instant::now();
        let spoken = speaker(fake.clone()).speak(&heard("hugged"), None, LIMIT_MS, &|| turns.is_newest(turn), &mut |_| {});
        newer.join().unwrap();
        assert_eq!((spoken.from, spoken.reply), (From::Skipped, None));
        assert!(start.elapsed() < Duration::from_secs(2));
        assert_eq!(fake.asked.lock().unwrap().len(), 1);
    }

    fn live(acts: Vec<Act>) -> Speaker {
        speaker(Arc::new(Fake { script: Mutex::new(acts.into()), live: true, ..Fake::default() }))
    }

    #[test]
    fn words_show_a_checked_sentence_at_a_time() {
        let line = "Kiwi hugged me! Sunny, your turn next?";
        let (spoken, shown) = say(&mut live(vec![Act::Say(reply(line))]), &heard("hugged"), None, LIMIT_MS);
        assert_eq!(shown, ["Kiwi hugged me!", line]);
        assert_eq!((words(&spoken), spoken.from), (line, From::Model));
    }

    #[test]
    fn a_later_bad_sentence_is_cut_and_the_shown_ones_stay() {
        let (spoken, shown) = say(&mut live(vec![Act::Say(reply("Kiwi hugged me! No more fighting, please."))]), &heard("hugged"), None, LIMIT_MS);
        assert_eq!(shown, ["Kiwi hugged me!"]);
        assert_eq!(words(&spoken), "Kiwi hugged me!");
    }

    #[test]
    fn a_bad_first_sentence_is_never_shown() {
        let acts = vec![Act::Say(reply("Stop the fight, Kiwi. Hug Sunny.")), Act::Say(reply("Kiwi hugged me! So warm."))];
        let (spoken, shown) = say(&mut live(acts), &heard("hugged"), None, LIMIT_MS);
        assert_eq!(shown, ["Kiwi hugged me!", "Kiwi hugged me! So warm."]);
        assert_eq!((spoken.from, spoken.rejected), (From::Retried, vec![Rejection::Banned]));
    }

    #[test]
    fn words_that_stop_coming_are_kept() {
        let part = "{\"say\":\"Kiwi hugged me! And th".to_string();
        let (spoken, shown) = say(&mut speaker(brain(vec![Act::Partly(part)])), &heard("hugged"), None, 150);
        assert_eq!(shown, ["Kiwi hugged me!"]);
        assert_eq!((spoken.from, words(&spoken)), (From::Model, "Kiwi hugged me!"));
    }
}
