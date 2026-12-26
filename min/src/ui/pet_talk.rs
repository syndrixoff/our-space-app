//! Talking with the pet in its house: a line to type in, a microphone to hold, and Mochi's own model that
//! answers and picks one of its animations.

use std::cell::{Cell, RefCell};
use std::rc::Rc;
use std::sync::{Arc, Mutex};

use min_ui::prelude::*;

use crate::ui::signal::Signal;

use crate::ai::fetch::{lock, Stand};
use crate::ai::mind::Mind;
use crate::ai::mochi::{Memory, Reply, State, Turn};
use crate::pet::keeper::PetKeeper;
use crate::pet::mochi::Clip;
use crate::pet::prompt::time_of_day;
use crate::pet::state::PetState;
use crate::pet::{diary, Dice};
use crate::theme;
use crate::ui::talk::Talk;
use crate::ui::{self, kit, language, Sol};

/// Turns kept word for word; the prompt takes as many of the newest as fit.
const LIVE: usize = 12;
/// Pieces of earlier talks that are looked at for the prompt.
const EARLIER: usize = 8;

/// What came from the model, for the page to take up at its next drawing.
#[derive(Debug, Clone, PartialEq)]
pub enum Said {
    /// The call: it comes before the words.
    Play(Clip),
    /// All words so far, and whether more come.
    Words(String, bool),
    Nothing(String),
}

pub struct PetTalk {
    draft: Signal<String>,
    talk: Talk,
    turns: Rc<RefCell<Vec<Turn>>>,
    /// Counts questions: an answer to an older one is thrown away.
    asked: Rc<Cell<u64>>,
    thinking: Signal<bool>,
    said: Arc<Mutex<Vec<Said>>>,
    dice: RefCell<Dice>,
}

impl PetTalk {
    pub fn new() -> Self {
        PetTalk { draft: Signal::new(String::new()), talk: Talk::new(), turns: Rc::default(), asked: Rc::default(), thinking: Signal::new(false), said: Arc::default(), dice: RefCell::new(Dice::fresh()) }
    }

    pub fn thinking(&self) -> bool {
        self.thinking.get()
    }
    /// What the model said since the last look.
    pub fn take(&self) -> Vec<Said> {
        std::mem::take(&mut *lock(&self.said))
    }
    /// The live talk is over: what was said stays in the diary.
    pub fn forget(&self) {
        self.turns.borrow_mut().clear();
        self.asked.set(self.asked.get() + 1);
        self.thinking.set(false);
        lock(&self.said).clear();
    }

    /// The line below the pet, or the offer to get the model.
    pub fn view(self: &Rc<Self>, sol: &Sol, pet: &PetState, keeper: Option<Arc<PetKeeper>>, contact: Option<String>, hour: u32) -> View {
        let p = theme::now();
        let mind = &sol.mind;
        let (get, wake) = (mind.files.clone(), sol.woken.sender());
        let start = move || {
            let wake = wake.clone();
            get.get(move || wake.send(()));
        };
        match mind.files.stand() {
            Stand::Missing => return button(format!("Talk with {}: download {} MB", pet.name, mind.files.megabytes())).on_click(start),
            Stand::Getting(done) => return col((text(format!("{} is learning to talk… {done}%", pet.name)).size(13.0).muted(), progress(f32::from(done) / 100.0))).gap(6.0),
            Stand::Stopped(why) => return row((text(format!("The download stopped. {why}")).size(13.0).color(p.warn).grow(), button("Go on").on_click(start))).gap(8.0),
            Stand::Ready => {}
        }
        let ask: Rc<dyn Fn(String)> = {
            let (me, sol) = (self.clone(), sol.clone());
            let (affection, energy) = (pet.bond as f32 / 100.0, pet.energy as f32 / 100.0);
            Rc::new(move |words: String| me.ask(&sol, keeper.clone(), contact.clone(), (affection, energy, time_of_day(hour)), words))
        };
        let (heard, typed, entered) = (ask.clone(), ask.clone(), ask);
        if let Some(words) = self.talk.free_words() {
            heard(words);
        } else if !self.thinking.get() {
            self.talk.listen_again();
        }
        // What is spoken goes straight to the pet: while the microphone is held, or after a tap in turns.
        let (free, s) = (self.talk.clone(), sol.clone());
        let tap = move || toast(if free.begin_free(&s) { "Just talk. Tap the microphone again to stop." } else { "Hold the microphone while you talk." });
        let mic = self.talk.microphone(sol, !self.thinking.get() || self.talk.free(), tap, move |w| heard(w));
        if let Some(orb) = self.talk.orb(sol) {
            return stack((orb, row((mic, spacer())).pad_xy(6.0, 0.0).height(48.0)));
        }
        let (d1, d2) = (self.draft.clone(), self.draft.clone());
        let send = move |d: &Signal<String>, ask: &Rc<dyn Fn(String)>| {
            let words = d.get().trim().to_string();
            if !words.is_empty() {
                d.set(String::new());
                ask(words);
            }
        };
        let field = input(&self.draft, format!("Say something to {}", pet.name)).on_submit(move || send(&d1, &entered)).grow();
        let go = ui::ring(kit::icons::SEND, "Send", move || send(&d2, &typed));
        row((mic, field, go)).gap(6.0).align(Align::Center)
    }

    fn ask(self: &Rc<Self>, sol: &Sol, keeper: Option<Arc<PetKeeper>>, contact: Option<String>, (affection, energy, time): (f32, f32, &'static str), user: String) {
        if self.thinking.get() {
            return;
        }
        self.thinking.set(true);
        let turn = self.asked.get() + 1;
        self.asked.set(turn);
        let chosen = language::chosen(sol).map(|l| l.0);
        let state = State { lang: diary::script(&user, chosen), affection, energy, time };
        let turns = self.turns.borrow().clone();
        let (mind, said, wake, seed) = (sol.mind.clone(), self.said.clone(), sol.woken.sender(), self.dice.borrow_mut().next());
        let (kept, question, then) = (keeper.clone(), user.clone(), state.clone());
        let tell = move |s: Said| {
            let mut all = lock(&said);
            // Only the newest words matter.
            if matches!((&s, all.last()), (Said::Words(..), Some(Said::Words(..)))) {
                all.pop();
            }
            all.push(s);
            drop(all);
            wake.send(());
        };
        let done = tell.clone();
        let (me, now) = (self.clone(), sol.parts.clock.now());
        background(
            move || {
                let memory = remember(&mind, kept.as_deref(), contact, turns.len(), &question);
                let mut called = false;
                mind.answer(&memory, &turns, &then, &question, seed, &mut |call, words| {
                    if !called {
                        called = true;
                        if let Some(c) = Clip::of(&call.anim) {
                            tell(Said::Play(c));
                        }
                    }
                    if !words.is_empty() {
                        tell(Said::Words(words.into(), true));
                    }
                    true
                })
            },
            move |reply| {
                if me.asked.get() != turn {
                    return;
                }
                me.thinking.set(false);
                match reply {
                    Ok(Some(r)) => {
                        done(Said::Words(r.words.clone(), false));
                        if let Some(k) = &keeper {
                            let _ = k.with_diary(|d| d.add(now, &user, &r.words, &r.call.anim));
                        }
                        me.keep(state, user, r);
                    }
                    Ok(None) => done(Said::Nothing("…".into())),
                    Err(e) => done(Said::Nothing(e.to_string())),
                }
            },
        );
    }

    fn keep(&self, state: State, user: String, reply: Reply) {
        let mut turns = self.turns.borrow_mut();
        turns.push(Turn { state, user, reply });
        let over = turns.len().saturating_sub(LIVE);
        turns.drain(..over);
    }
}

/// Letters below which a message is not looked up by meaning.
const SHORT: usize = 8;

/// Everybody the person knows, and the earlier talks that fit the question. The live ones are not repeated.
fn remember(mind: &Mind, keeper: Option<&PetKeeper>, contact: Option<String>, live: usize, question: &str) -> Memory {
    let diary = keeper.and_then(|k| k.diary().ok()).unwrap_or_default();
    let mut friends = diary.people.clone();
    if let Some(c) = contact.filter(|c| !friends.iter().any(|f| f.0.to_lowercase() == c.to_lowercase())) {
        friends.insert(0, (c, "contact".into()));
    }
    let old = &diary.talks[..diary.talks.len().saturating_sub(live)];
    let texts: Vec<String> = old.iter().map(|t| t.user.clone()).collect();
    // By meaning, or by shared words when that model is not there.
    // A "hi" or an "ok" means nothing by itself, and need not wait for a search.
    let found = if question.trim().chars().count() < SHORT { None } else { mind.nearest(question, &texts, EARLIER) };
    let fit: Vec<&diary::Talk> = match found {
        Some(found) => found.into_iter().map(|i| &old[i]).collect(),
        None => fitting(old, question),
    };
    Memory { friends, earlier: fit.into_iter().map(|t| format!("User said {}", t.user)).collect() }
}

/// The talks that share the rarest words with the question, then the newest.
fn fitting<'a>(old: &'a [diary::Talk], question: &str) -> Vec<&'a diary::Talk> {
    let words = |s: &str| s.to_lowercase().split(|c: char| !c.is_alphanumeric()).filter(|w| w.chars().count() > 2).map(str::to_string).collect::<std::collections::HashSet<_>>();
    let all: Vec<_> = old.iter().map(|t| words(&t.user)).collect();
    let asked = words(question);
    let score = |i: usize| -> f32 { asked.iter().filter(|w| all[i].contains(*w)).map(|w| 1.0 / all.iter().filter(|a| a.contains(w)).count() as f32).sum() };
    let mut order: Vec<(f32, usize)> = (0..old.len()).map(|i| (score(i), i)).collect();
    order.sort_by(|a, b| b.0.total_cmp(&a.0).then(b.1.cmp(&a.1)));
    order.into_iter().take(EARLIER).map(|(_, i)| &old[i]).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn earlier_talks_that_fit_come_first() {
        let mut d = diary::Diary::default();
        for (i, t) in ["my exam is on friday", "I ate mango", "good night", "hello there", "hello again"].iter().enumerate() {
            d.add(i as i64, t, "ok", "yes");
        }
        let seen: Vec<&str> = fitting(&d.talks, "how was the exam?").iter().map(|t| t.user.as_str()).collect();
        assert_eq!(seen, ["my exam is on friday", "hello again", "hello there", "good night", "I ate mango"]);
    }

    /// Needs the real files; `MEMORY` is their folder.
    #[test]
    #[ignore = "needs the model"]
    fn what_the_pet_is_told_is_chosen_by_meaning() {
        let store = Arc::new(crate::api::fakes::MemoryStore::default());
        let keeper = PetKeeper::open(store).unwrap();
        let said = ["we adopted a small brown puppy", "I ate too many mangoes today", "my sister moved to Chennai for work", "just now"];
        for (i, t) in said.iter().enumerate() {
            keeper.with_diary(|d| d.add(i as i64, t, "ok", "yes")).unwrap();
        }
        let transport = crate::api::fakes::parts(std::env::temp_dir()).transport;
        let mind = Mind::new(std::env::var("MEMORY").unwrap().into(), transport);
        // No word of it is shared; the last talk is still live and not repeated.
        let told = remember(&mind, Some(&keeper), None, 1, "where does my sibling live now?").earlier;
        assert_eq!(told.first().map(String::as_str), Some("User said my sister moved to Chennai for work"));
        assert!(!told.iter().any(|t| t.contains("just now")));
    }
}
