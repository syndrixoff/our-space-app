//! The pet's page: its room, how it is, care buttons, adopting, nicknames, hidden notes.
//!
//! The page has no frame clock of its own. While it is shown, each drawing asks a small thread to
//! wake it again; when the page is left, nothing asks and the thread waits.

use std::cell::RefCell;
use std::collections::HashSet;
use std::rc::Rc;
use std::sync::mpsc;
use std::sync::{Arc, Mutex, PoisonError};

use min_ui::prelude::*;

use crate::ui::signal::Signal;

use crate::api::{kinds, Care, Change, Chat, ChatStatus, Clock, Device, MessageKind, Mood, PetBrain, PetEvent, Species, Uid};
use crate::pet::acts::Move;
use crate::pet::alone;
use crate::pet::art::{self, Affine, Pen};
use crate::pet::chat_mood::{self, ChatMood, ChatWatch, Felt};
use crate::pet::keeper::{Names, PetKeeper};
use crate::pet::mochi::{Clip, Player};
use crate::pet::motion::{Face, Motion, Part};
use crate::pet::notes::{self, Hidden, HiddenNote, Notes, MAX_TEXT};
use crate::pet::speaker::{Heard, Speaker, Spoken, Turns, PAGE_LIMIT_MS};
use crate::pet::state::{self, clean_name, daylight, local_time, species_title, PetState, STREAK_MILESTONES};
use crate::pet::svg::Seg;
use crate::pet::touch::{Gesture, Touch};
use crate::pet::toys::{Landed, Toys};
use crate::pet::voice::{self, Anim, By, Cue};
use crate::pet::whims::{self, Prompted, Whims};
use crate::pet::{Dice, Point};
use crate::theme;
use crate::ui::pet_talk::{PetTalk, Said};
use crate::ui::pet_room::{self, Room};
use crate::ui::{self, Sol};

/// The pet's words appear this fast, one character at a time.
const TYPE_MS: i64 = 35;
const TYPING_AT_MOST: i64 = 2_500;
/// A line stays this long after it is typed.
const STAYS_MS: i64 = 3_500;
/// No words this long after an event while the model writes: dots.
const DOTS_AFTER_MS: i64 = 300;
/// The canvas tells of presses and moves only. This long without either means the finger is gone.
const FINGER_GONE_MS: i64 = 220;
/// Petting by touch is shared at most this often.
const PET_EVERY_MS: i64 = 30_000;
/// A stroke this long (in pixels, there and back) counts as petting.
const STROKE_TO_PET: f32 = 400.0;
/// The page was not drawn for this long: it is being opened again.
const AWAY_MS: i64 = 1_500;
/// How many of the latest messages are read for the chat's mood.
const CHAT_MESSAGES: usize = 80;

/// The parts of the app this page works with.
#[derive(Clone)]
struct Deps {
    chat: Arc<dyn Chat>,
    clock: Arc<dyn Clock>,
    device: Arc<dyn Device>,
    brain: Arc<dyn PetBrain>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Bit {
    Heart,
    Star,
    Sleep,
}

/// A small thing floating up from the pet.
#[derive(Clone, Copy)]
struct Floater {
    bit: Bit,
    from: Point,
    to: Point,
    size: f32,
    born: i64,
    life: i64,
}

struct Bubble {
    text: String,
    born: i64,
    /// Characters that were there already.
    typed: usize,
    /// Stays until the rest of the line came.
    held: bool,
}

impl Bubble {
    fn typing_ms(&self) -> i64 {
        ((self.text.chars().count() - self.typed) as i64 * TYPE_MS).min(TYPING_AT_MOST)
    }
    fn shown(&self, now: i64) -> String {
        let (typing, all) = (self.typing_ms(), self.text.chars().count());
        let new = if typing == 0 { all } else { ((all - self.typed) as i64 * (now - self.born).clamp(0, typing) / typing) as usize };
        self.text.chars().take(self.typed + new).collect()
    }
    fn over(&self, now: i64) -> bool {
        !self.held && now - self.born > self.typing_ms() + STAYS_MS
    }
}

/// Where the pet was drawn last: the canvas's size, the pet's feet and its height.
#[derive(Clone, Copy)]
struct Scene {
    width: f32,
    height: f32,
    ground: Point,
    high: f32,
}

impl Default for Scene {
    fn default() -> Self {
        let (ground, high) = pet_room::stand(360.0, 360.0, 1.0);
        Scene { width: 360.0, height: 360.0, ground, high }
    }
}

struct Live {
    deps: Option<Deps>,
    keeper: Option<Arc<PetKeeper>>,
    motion: Motion,
    /// The bunny's body in 3D, which follows what `motion` does.
    mochi: Player,
    whims: Whims,
    dice: Dice,
    toys: Toys,
    touch: Touch,
    scene: Scene,
    ticker: Option<mpsc::Sender<u64>>,
    ticked: u64,
    waiting_tick: bool,
    last_frame: Option<i64>,

    pet: Option<PetState>,
    version: Option<u64>,
    loaded_at: i64,
    care_seen: HashSet<Care>,
    theirs_seen: Option<HashSet<Uid>>,
    notes: Notes,
    names: Names,
    contact: String,
    notices_chat: bool,
    watch: ChatWatch,

    bubble: Option<Bubble>,
    asked: Option<(u64, i64)>,
    recent: Vec<String>,
    floaters: Vec<Floater>,

    finger: Option<(Point, i64)>,
    stroking: bool,
    stroked: f32,
    last_pet: Option<i64>,

    mood_at: i64,
    sleepy: bool,
    z_at: i64,
    idle_at: i64,

    revealing: Option<(HiddenNote, i64)>,
    opened: Option<HiddenNote>,
    problem: Option<String>,
}

struct Me {
    /// Set by the ticker: draw again.
    tick: Signal<u64>,
    /// Set after anything changed.
    changed: Signal<u32>,
    /// Words of a line still being written, with the turn they belong to.
    words: Signal<(u64, String)>,
    words_seen: RefCell<(u64, String)>,
    live: RefCell<Live>,
    /// The adopting page's scroll position.
    offset: Signal<f32>,
    /// Lines that came back from their thread: the turn, the move made already, the line.
    answers: RefCell<Vec<(u64, Anim, Spoken)>>,
    /// Made once: the streamed words and the ticker report through these.
    word_sender: RefCell<Option<Sender<(u64, String)>>>,
    speaker: RefCell<Option<Arc<Mutex<Speaker>>>>,
    turns: Arc<Turns>,
    talk: Rc<PetTalk>,
    /// A person to add for the pet: the name and what they are.
    who: Signal<String>,
    tie: Signal<String>,

    naming: Signal<bool>,
    forgetting: Signal<bool>,
    also_keepsakes: Signal<bool>,
    hiding: Signal<bool>,
    showing_keepsakes: Signal<bool>,
    showing_opened: Signal<bool>,
    nick_me: Signal<String>,
    nick_contact: Signal<String>,
    note: Signal<String>,
    hide_kind: Signal<usize>,
    adopt_name: Signal<String>,
    pet_name: Signal<String>,
    species: Signal<usize>,
}

pub struct PetPage {
    me: Rc<Me>,
}

fn capital(s: &str) -> String {
    let mut c = s.chars();
    c.next().map(|f| f.to_uppercase().collect::<String>() + c.as_str()).unwrap_or_default()
}

/// "Born today", "1 day old", with the days in a row both cared.
fn about(born: i64, now: i64, streak: u32) -> String {
    let days = (local_time(now).date() - local_time(born).date()).num_days().max(0);
    let age = match days {
        0 => "Born today".to_string(),
        1 => "1 day old".to_string(),
        n => format!("{n} days old"),
    };
    if streak >= 2 { format!("{age}, both cared {streak} days running") } else { age }
}

/// The pet's page was drawn again; wake it after `ms`.
#[cfg(not(target_arch = "wasm32"))]
fn ticker(tick: Sender<u64>, brain: Arc<dyn PetBrain>) -> Option<mpsc::Sender<u64>> {
    use std::time::Duration;
    let (ask, asked) = mpsc::channel::<u64>();
    std::thread::spawn(move || {
        let mut n = 0;
        let mut open = true;
        loop {
            match asked.recv_timeout(Duration::from_millis(AWAY_MS as u64)) {
                Ok(ms) => {
                    open = true;
                    std::thread::sleep(Duration::from_millis(ms));
                    n += 1;
                    tick.send(n);
                }
                // Nothing drew the page for a while: it was left.
                Err(mpsc::RecvTimeoutError::Timeout) if open => {
                    open = false;
                    brain.close();
                }
                Err(mpsc::RecvTimeoutError::Timeout) => {}
                Err(mpsc::RecvTimeoutError::Disconnected) => break,
            }
        }
        if open {
            brain.close();
        }
    });
    Some(ask)
}

#[cfg(target_arch = "wasm32")]
fn ticker(_tick: Sender<u64>, _brain: Arc<dyn PetBrain>) -> Option<mpsc::Sender<u64>> {
    None
}

use min_ui::Sender;

impl Me {
    fn new() -> Self {
        let live = Live {
            deps: None, keeper: None, motion: Motion::new(Dice::fresh()), mochi: Player::default(), whims: Whims::new(Dice::fresh()), dice: Dice::fresh(),
            toys: Toys::default(), touch: Touch::default(), scene: Scene::default(), ticker: None, ticked: 0, waiting_tick: false, last_frame: None,
            pet: None, version: None, loaded_at: 0, care_seen: HashSet::new(), theirs_seen: None, notes: Notes::default(), names: Names::default(),
            contact: "your contact".into(), notices_chat: true, watch: ChatWatch::default(),
            bubble: None, asked: None, recent: vec![], floaters: vec![],
            finger: None, stroking: false, stroked: 0.0, last_pet: None,
            mood_at: 0, sleepy: false, z_at: 0, idle_at: 0,
            revealing: None, opened: None, problem: None,
        };
        Me {
            tick: Signal::new(0), changed: Signal::new(0), words: Signal::new((0, String::new())), words_seen: RefCell::default(),
            live: RefCell::new(live), offset: Signal::new(0.0), answers: RefCell::default(), word_sender: RefCell::default(), speaker: RefCell::new(None), turns: Arc::default(),
            talk: Rc::new(PetTalk::new()), who: Signal::new(String::new()), tie: Signal::new(String::new()),
            naming: Signal::new(false), forgetting: Signal::new(false), also_keepsakes: Signal::new(false), hiding: Signal::new(false),
            showing_keepsakes: Signal::new(false), showing_opened: Signal::new(false),
            nick_me: Signal::new(String::new()), nick_contact: Signal::new(String::new()), note: Signal::new(String::new()),
            hide_kind: Signal::new(0), adopt_name: Signal::new(String::new()), pet_name: Signal::new(String::new()), species: Signal::new(0),
        }
    }

    fn redraw(&self) {
        self.changed.update(|n| *n = n.wrapping_add(1));
    }
}

/// What the page does. `l` is the page's state; `deps` is set before any of these runs.
impl Live {
    fn deps(&self) -> Deps {
        self.deps.clone().expect("set by the view")
    }
    fn paired(&self) -> bool {
        self.deps().chat.status().contact.is_some()
    }
    /// Keeps it on this device when there is nobody to share it with.
    fn kept_care(&self, care: Care, species: Option<Species>, name: Option<&str>) -> crate::api::Result<PetEvent> {
        let deps = self.deps();
        alone::care(&*deps.chat, &*deps.clock, care, species, name)
    }
    fn now(&self) -> i64 {
        self.deps().clock.uptime()
    }
    fn date(&self) -> i64 {
        self.deps().clock.now()
    }
    fn hour(&self) -> u32 {
        use chrono::Timelike;
        local_time(self.date()).hour()
    }
    fn calm(&self) -> bool {
        whims::calm(&*self.deps().clock)
    }
    fn name(&self) -> String {
        self.pet.as_ref().map_or_else(|| "The pet".into(), |p| p.name.clone())
    }

    fn show(&mut self, text: &str, held: bool) {
        let now = self.now();
        let typed = match &self.bubble {
            Some(b) if text.starts_with(&b.text) => b.shown(now).chars().count(),
            _ => 0,
        };
        let bubble = Bubble { text: text.into(), born: now, typed, held };
        self.motion.talk(bubble.typing_ms() as u32);
        self.mochi.talk(bubble.typing_ms() as f32 / 1000.0);
        self.bubble = Some(bubble);
    }

    fn float(&mut self, bit: Bit, count: usize, rise: f32, life: i64) {
        // Floating things are movement too: none while held still, nor while calm after an SOS.
        if self.motion.still || self.calm() {
            return;
        }
        let Scene { width, ground, high, .. } = self.scene;
        let born = self.now();
        for i in 0..count {
            let spread = |d: &mut Dice| (d.unit() - 0.5) * width * 0.3;
            // Zzz rises beside the head, everything else from the middle.
            let from = if bit == Bit::Sleep { (ground.0 + high * 0.42, ground.1 - high * 0.8) } else { (ground.0 + spread(&mut self.dice), ground.1 - high * 0.45) };
            let to = (from.0 + spread(&mut self.dice), (from.1 - ground.1 * 0.75 * rise).max(14.0));
            let size = 8.0 + self.dice.unit() * 5.0;
            self.floaters.push(Floater { bit, from, to, size, born: born + i as i64 * if bit == Bit::Sleep { 450 } else { 120 }, life });
        }
    }

    /// Plays a move with what floats up with it.
    fn react(&mut self, anim: Anim) {
        // After an SOS the pet is calm and plain.
        if self.calm() && !whims::calm_allows(anim) {
            return;
        }
        self.motion.play(Move::Anim(anim));
        match anim {
            Anim::Nuzzle | Anim::HeartEyes | Anim::Blush => self.float(Bit::Heart, 6, 0.6, 1_400),
            Anim::Yawn | Anim::Sleep => self.float(Bit::Sleep, 2, 0.35, 1_800),
            _ => {}
        }
    }

    /// Any interaction may become a rare moment instead of the usual move.
    fn play_move(&mut self, usual: Option<Anim>) {
        let rare = if self.calm() { None } else { self.whims.rare() };
        match (rare, usual) {
            (Some(r), _) if !self.motion.still => self.motion.play(Move::Rare(r)),
            (_, Some(a)) => self.react(a),
            _ => {}
        }
    }

    fn chat_mood(&self) -> Option<ChatMood> {
        if !self.notices_chat || self.calm() {
            return None;
        }
        let messages = self.deps().chat.store().latest(CHAT_MESSAGES).ok()?;
        let felt: Vec<Felt> = messages.iter().filter(|m| m.kind == MessageKind::Text).map(|m| Felt::of(m.from_me, m.sent_at, &m.body)).collect();
        chat_mood::mood(&felt, self.date())
    }

    /// The finger's side of the pet: -1 (our left) to 1.
    fn side(&self, x: f32) -> f32 {
        ((x - self.scene.ground.0) / (260.0 * self.scene.high / 900.0).max(1.0)).clamp(-1.0, 1.0)
    }
}

impl Me {
    /// The pet talks on about one touch in three; the contact, firsts and milestones always get a word.
    fn say(self: &Rc<Self>, l: &mut Live, cue: Cue, by: By, why: Prompted) {
        if l.whims.speaks(why) {
            self.speak(l, cue, by);
        }
    }

    /// Moves at once; the words come from another thread.
    fn speak(self: &Rc<Self>, l: &mut Live, cue: Cue, by: By) {
        let Some(pet) = l.pet.clone() else { return };
        let deps = l.deps();
        let hour = l.hour();
        let now = voice::react(&pet, cue, by, hour, &l.recent, &mut l.dice);
        // A rare moment is worth seeing through.
        if !l.motion.in_rare_moment() {
            l.react(now.anim);
        }
        let speaker = self.speaker.borrow_mut().get_or_insert_with(|| Arc::new(Mutex::new(Speaker::new(deps.brain.clone(), deps.clock.clone(), Dice::fresh())))).clone();
        let turn = self.turns.next(&*deps.brain);
        if l.bubble.as_ref().is_some_and(|b| b.held) {
            l.bubble = None;
        }
        l.asked = Some((turn, l.now()));
        let online = if deps.chat.status().online { "both" } else { "you" };
        let names = Names { me: l.names.me.clone(), contact: l.names.contact.clone().or_else(|| (l.contact != "your contact").then(|| l.contact.clone())) };
        let heard = Heard { kind: cue.id().into(), by, at: l.date(), state: pet, names, online: online.into(), chat: l.chat_mood() };
        let words = self.word_sender.borrow_mut().get_or_insert_with(|| self.words.sender()).clone();
        let (turns, keeper) = (self.turns.clone(), l.keeper.clone());
        let me = self.clone();
        let usual = now.anim;
        background(
            move || {
                let mut speaker = speaker.lock().unwrap_or_else(PoisonError::into_inner);
                speaker.speak(&heard, keeper.as_deref(), PAGE_LIMIT_MS, &|| turns.is_newest(turn), &mut |w| words.send((turn, w.to_string())))
            },
            // Taken up at the next drawing: in a browser this runs at once, while the page is still busy.
            move |spoken| {
                me.answers.borrow_mut().push((turn, usual, spoken));
                me.redraw();
            },
        );
    }

    fn spoken(&self, l: &mut Live, turn: u64, usual: Anim, spoken: Spoken) {
        if !self.turns.is_newest(turn) {
            return;
        }
        l.asked = None;
        match spoken.reply {
            // Nothing fits: it keeps its move and stays quiet.
            None => {
                if l.bubble.as_ref().is_some_and(|b| b.held) {
                    l.bubble = None;
                }
            }
            Some(r) => {
                let line = if r.emote.is_empty() { r.say.clone() } else { format!("{} {}", r.say, r.emote) };
                l.show(&line, false);
                l.recent.push(r.say);
                let over = l.recent.len().saturating_sub(3);
                l.recent.drain(..over);
                if r.anim != usual && l.motion.playing().is_none() {
                    l.react(r.anim);
                }
            }
        }
    }

    /// Reads the pet, the notes and the names again.
    fn reload(self: &Rc<Self>, l: &mut Live) {
        // What was done without a contact is told, and theirs is taken over.
        alone::join_soon(l.deps().chat);
        let store = l.deps().chat.store();
        l.version = Some(store.version());
        l.loaded_at = l.now();
        let events: Vec<PetEvent> = match store.pet_events() {
            Ok(e) => e,
            Err(f) => {
                l.problem = Some(f.to_string());
                return;
            }
        };
        l.care_seen = events.iter().map(|e| e.care).collect();
        let shared = |kind| store.shared(kind).unwrap_or_default();
        l.notes = notes::notes(&shared(kinds::PET_NOTE), &shared(kinds::PET_NOTE_FOUND));
        l.motion.secret = l.notes.for_me.is_some() && l.revealing.is_none();
        if let Some(k) = &l.keeper {
            l.names = k.names().unwrap_or_default();
            l.notices_chat = k.notices_chat().unwrap_or(true);
        }
        let status = l.deps().chat.status();
        let their_name = status.contact.is_some().then_some(status.name);
        l.contact = l.names.contact.clone().or(their_name).unwrap_or_else(|| "your contact".into());

        let before = l.pet.take();
        l.pet = state::state(&events, l.date(), &local_time);
        // What the contact did since the last look.
        let theirs: Vec<(Uid, Care)> = events.iter().filter(|e| !e.by_me).map(|e| (e.id.clone(), e.care)).collect();
        let new: Vec<Care> = match &l.theirs_seen {
            Some(seen) => theirs.iter().filter(|e| !seen.contains(&e.0)).map(|e| e.1).collect(),
            None => vec![],
        };
        l.theirs_seen = Some(theirs.into_iter().map(|e| e.0).collect());
        let (Some(before), Some(pet)) = (before, l.pet.clone()) else { return };
        if pet.level() > before.level() {
            l.float(Bit::Star, 9, 0.8, 1_600);
            l.react(Anim::Dance);
            self.say(l, Cue::LevelUp, By::Nobody, Prompted::Milestone);
        }
        if pet.streak > before.streak && STREAK_MILESTONES.contains(&pet.streak) {
            self.say(l, Cue::StreakMilestone, By::Nobody, Prompted::Milestone);
        }
        if let Some(care) = new.last() {
            let cue = match care {
                Care::Feed => Some(Cue::Fed),
                Care::Play => Some(Cue::Played),
                Care::Hug => Some(Cue::Hugged),
                Care::Pet => Some(Cue::Petted),
                Care::Adopt | Care::Rename => None,
            };
            if let Some(cue) = cue {
                self.say(l, cue, By::Contact, Prompted::Contact);
            }
        }
    }

    /// Said when the page is opened: about an SOS, else the chat's mood, else hello.
    fn greet(self: &Rc<Self>, l: &mut Live) {
        if l.pet.is_none() {
            return;
        }
        if l.calm() {
            let latest = l.deps().chat.store().latest(CHAT_MESSAGES).unwrap_or_default();
            let mine = latest.iter().rev().find(|m| m.kind == MessageKind::Sos).is_some_and(|m| m.from_me);
            let (cue, by) = if mine { (Cue::SosSent, By::Me) } else { (Cue::SosReceived, By::Contact) };
            self.speak(l, cue, by);
            return;
        }
        let mood = l.chat_mood();
        let now = l.date();
        match l.watch.next(mood, now) {
            Some(cue) => self.speak(l, cue, By::Nobody),
            None => self.speak(l, Cue::OpenedApp, By::Me),
        }
    }

    /// Everything that goes on with time. Called each time the page is drawn.
    fn frame(self: &Rc<Self>, l: &mut Live) {
        let deps = l.deps();
        let now = l.now();
        let opening = l.last_frame.is_none_or(|t| now - t > AWAY_MS);
        let passed = if opening { 0 } else { now - l.last_frame.unwrap_or(now) };
        l.last_frame = Some(now);
        l.motion.still = deps.device.calm();

        let store = deps.chat.store();
        if l.version != Some(store.version()) {
            self.reload(l);
        } else if now - l.loaded_at > 30_000 {
            self.reload(l);
            let mood = l.chat_mood();
            let date = l.date();
            if let (false, Some(cue)) = (l.pet.is_none(), l.watch.next(mood, date)) {
                self.speak(l, cue, By::Nobody);
            }
        }
        let words = self.words.get();
        if words != *self.words_seen.borrow() {
            *self.words_seen.borrow_mut() = words.clone();
            if self.turns.is_newest(words.0) {
                l.asked = None;
                l.show(&words.1, true);
            }
        }
        for said in self.talk.take() {
            match said {
                Said::Play(clip) => {
                    // It plays while it thinks of the words and says them.
                    l.mochi.ask(clip, 3.5);
                    if let Some(a) = clip.like() {
                        l.motion.play(Move::Anim(a));
                    }
                }
                Said::Words(w, more) => l.show(&w, more),
                Said::Nothing(w) => l.show(&w, false),
            }
        }
        let answers = std::mem::take(&mut *self.answers.borrow_mut());
        for (turn, usual, spoken) in answers {
            self.spoken(l, turn, usual, spoken);
        }
        if opening {
            l.finger = None;
            deps.brain.open();
            self.greet(l);
        }

        // A finger that has been quiet is gone.
        if let Some((_, at)) = l.finger {
            if now - at >= FINGER_GONE_MS {
                l.finger = None;
                let what = l.touch.up(at);
                self.gestures(l, what, (0.0, 0.0));
                l.stroking = false;
                l.motion.look_at(None);
            }
        }

        let seconds = passed as f32 / 1000.0;
        l.motion.advance(seconds);
        if l.toys.step(seconds.min(0.05)) == Some(Landed::Carrot) {
            l.play_move(Some(Anim::Eat));
        }
        l.floaters.retain(|f| now <= f.born + f.life);
        if l.bubble.as_ref().is_some_and(|b| b.over(now)) {
            l.bubble = None;
        }

        if let Some(pet) = l.pet.clone() {
            let hour = l.hour();
            if now - l.mood_at > 2_000 || opening {
                l.mood_at = now;
                let mood = if l.calm() { Mood::Calm } else { pet.mood(hour) };
                l.sleepy = mood == Mood::Sleepy;
                l.motion.feel(mood);
            }
            if l.sleepy && now - l.z_at > 2_500 {
                l.z_at = now;
                l.float(Bit::Sleep, 1, 0.3, 2_000);
            }
            // Its own life: an activity to suit the hour, its energy and its mood.
            if now >= l.idle_at {
                let idle = (!l.calm()).then(|| l.whims.idle(hour, pet.energy, pet.mood(hour)));
                l.motion.set_idle(idle);
                l.idle_at = now + l.whims.idle_ms();
            }
            let mood = if l.calm() { Mood::Calm } else { pet.mood(hour) };
            let own = l.motion.playing().map_or_else(|| Clip::at_rest(l.motion.idling(), mood), Clip::for_move);
            l.mochi.advance(seconds, own, l.motion.still);
        }

        if let Some((note, at)) = l.revealing.clone() {
            if now >= at {
                l.revealing = None;
                l.opened = Some(note.clone());
                self.showing_opened.set(true);
                // Only now does the other side see that it was found.
                if let Err(f) = deps.chat.share(kinds::PET_NOTE_FOUND, notes::found_data(&note.id)) {
                    toast(f.to_string());
                }
                self.reload(l);
            }
        }
    }

    /// Asks to be drawn again, sooner when something moves.
    fn keep_going(&self, l: &mut Live) {
        let tick = self.tick.get();
        if tick != l.ticked {
            l.ticked = tick;
            l.waiting_tick = false;
        }
        if l.waiting_tick {
            return;
        }
        let moving = l.motion.busy() || l.toys.ball().is_some() || l.toys.carrot().is_some() || !l.floaters.is_empty() || l.finger.is_some() || l.bubble.is_some() || l.revealing.is_some();
        let ms = if l.motion.still { 100 } else if moving { 16 } else { 33 };
        if l.ticker.is_none() {
            l.ticker = ticker(self.tick.sender(), l.deps().brain.clone());
        }
        l.waiting_tick = l.ticker.as_ref().is_some_and(|t| t.send(ms).is_ok());
    }

    // ------------------------------------------------ touch

    /// The canvas says where a finger came down or moved to.
    fn finger(self: &Rc<Self>, x: f32, y: f32) {
        let mut guard = self.live.borrow_mut();
        let l = &mut *guard;
        if l.deps.is_none() {
            return;
        }
        let now = l.now();
        let Scene { width, height, ground, high } = l.scene;
        let part = l.pet.as_ref().and_then(|p| art::hit(p.species, (x, y), ground, high));
        // The same spot again, or a pause before any stroke: a new press.
        let new = match l.finger {
            None => true,
            Some(((px, py), at)) => (px - x).abs() + (py - y).abs() < 0.5 || (!l.stroking && now - at > 80),
        };
        l.motion.look_at(Some(((x - ground.0) / (width / 2.0), (y - (ground.1 - high * 0.62)) / (height / 2.0))));
        let what = if new {
            let mut what = match l.finger {
                Some((_, at)) => l.touch.up(at),
                None => vec![],
            };
            self.gestures(l, std::mem::take(&mut what), (x, y));
            l.stroking = false;
            l.touch.down((x, y), part, now)
        } else {
            l.touch.moved((x, y), part, now)
        };
        l.finger = Some(((x, y), now));
        self.gestures(l, what, (x, y));
        drop(guard);
        self.redraw();
    }

    fn gestures(self: &Rc<Self>, l: &mut Live, what: Vec<Gesture>, (x, _y): Point) {
        for g in what {
            match g {
                Gesture::Landed(part) => {
                    l.deps().device.buzz(&[0, 8]);
                    let side = l.side(x);
                    l.motion.poke(part, side);
                }
                Gesture::Holding(progress) => l.motion.hold(progress),
                Gesture::Hugged => self.care_button(l, Care::Hug),
                Gesture::Stroked { dx, dy, ms } => {
                    l.stroking = true;
                    l.stroked += dx.abs() + dy.abs();
                    let unit = (l.scene.high / 900.0).max(0.05);
                    let speed = (dx.abs() + dy.abs()) / unit / (ms.max(1) as f32 / 1000.0);
                    let side = l.side(x);
                    l.motion.stroke(dx / unit, side, speed);
                    l.motion.show_face(Face::Calm, 400);
                }
                Gesture::StrokeEnded => {
                    l.motion.stroke_end();
                    if std::mem::take(&mut l.stroked) > STROKE_TO_PET {
                        self.petted(l);
                    }
                    l.play_move(None);
                }
                Gesture::Tickled => {
                    if !self.reveal(l) {
                        l.motion.show_face(Face::Playful, 1_200);
                        l.play_move(Some(Anim::Wiggle));
                        self.say(l, Cue::Tickled, By::Me, Prompted::Touch);
                    }
                }
                Gesture::Tapped(part) => self.tapped(l, part),
                Gesture::DoubleTapped => {
                    if !self.reveal(l) {
                        l.deps().device.buzz(&[0, 20]);
                        l.motion.show_face(Face::Excited, 900);
                        l.play_move(Some(Anim::Jump));
                    }
                }
            }
        }
    }

    fn tapped(self: &Rc<Self>, l: &mut Live, part: Part) {
        // Something hidden here: any tap gets it.
        if self.reveal(l) {
            return;
        }
        match part {
            Part::EarLeft | Part::EarRight => {
                l.motion.show_face(Face::Surprised, 600);
                l.play_move(None);
                self.say(l, Cue::Poked, By::Me, Prompted::Touch);
            }
            Part::Head => {
                l.motion.show_face(Face::Calm, 1_100);
                l.play_move(None);
                self.petted(l);
            }
            Part::Belly => {
                l.motion.show_face(Face::Playful, 900);
                l.play_move(Some(Anim::Wiggle));
                self.say(l, Cue::Tickled, By::Me, Prompted::Touch);
            }
            Part::Feet => {
                l.motion.show_face(Face::Excited, 700);
                l.play_move(Some(Anim::Bounce));
            }
        }
    }

    /// The envelope comes out. False when there is none.
    fn reveal(self: &Rc<Self>, l: &mut Live) -> bool {
        let Some(note) = l.notes.for_me.clone() else { return false };
        if l.revealing.is_none() {
            l.revealing = Some((note, l.now() + 1_300));
            l.motion.secret = false;
            l.react(Anim::Dance);
            l.float(Bit::Heart, 4, 0.5, 1_400);
        }
        true
    }

    // ------------------------------------------------ care

    fn first_or_touch(l: &Live, care: Care) -> Prompted {
        if l.care_seen.contains(&care) { Prompted::Touch } else { Prompted::First }
    }

    /// Keeps a care, and shares it with the contact if there is one. False when it could not be.
    fn care(self: &Rc<Self>, l: &mut Live, care: Care) -> bool {
        match l.kept_care(care, None, None) {
            Ok(_) => {
                self.reload(l);
                true
            }
            Err(f) => {
                l.show(&f.to_string(), false);
                false
            }
        }
    }

    /// Petting by touch: shared, at most twice a minute.
    fn petted(self: &Rc<Self>, l: &mut Live) {
        let now = l.now();
        if l.last_pet.is_some_and(|t| now - t <= PET_EVERY_MS) {
            return;
        }
        l.last_pet = Some(now);
        let why = Self::first_or_touch(l, Care::Pet);
        if self.care(l, Care::Pet) {
            self.say(l, Cue::Petted, By::Me, why);
        }
    }

    fn care_button(self: &Rc<Self>, l: &mut Live, care: Care) {
        let why = Self::first_or_touch(l, care);
        // Nothing happens on screen that did not happen: share first.
        if !self.care(l, care) {
            return;
        }
        let Scene { width, height, ground, high } = l.scene;
        let cue = match care {
            Care::Feed => {
                // A carrot from the bowl flies into the mouth; it chews as the carrot lands.
                if l.motion.still {
                    l.play_move(Some(Anim::Eat));
                } else {
                    l.toys.throw_carrot(pet_room::bowl_spot(width, height), (ground.0, ground.1 - high * 0.39));
                }
                Cue::Fed
            }
            Care::Play => {
                // The ball goes up past the pet, bounces and rolls home; the pet leaps for it.
                if !l.motion.still {
                    let home = pet_room::ball_spot(width, height);
                    l.toys.throw_ball(home, ground, pet_room::BALL_RADIUS, width, 150.0f32.min(home.1 * 0.6));
                }
                l.play_move(Some(Anim::Jump));
                Cue::Played
            }
            _ => {
                l.play_move(Some(Anim::HeartEyes));
                Cue::Hugged
            }
        };
        self.say(l, cue, By::Me, why);
    }

    fn adopt(self: &Rc<Self>) {
        let mut l = self.live.borrow_mut();
        let species = Species::ALL[self.species.get().min(Species::ALL.len() - 1)];
        let name = clean_name(&self.adopt_name.get());
        match l.kept_care(Care::Adopt, Some(species), name.as_deref()) {
            Ok(_) => {
                self.reload(&mut l);
                self.speak(&mut l, Cue::OpenedApp, By::Me);
            }
            Err(f) => toast(f.to_string()),
        }
        drop(l);
        self.redraw();
    }

    /// Runs `work` for a button, then draws again.
    fn on(self: &Rc<Self>, work: impl Fn(&Rc<Self>, &mut Live) + 'static) -> impl Fn() + 'static {
        let me = self.clone();
        move || {
            work(&me, &mut me.live.borrow_mut());
            me.redraw();
        }
    }
}

/// Why nothing can be sent, if so.
fn blocked(status: &ChatStatus) -> Option<String> {
    status.blocked.as_ref().map(ToString::to_string)
}

// ---------------------------------------------------------------- views

fn floater(c: &mut Canvas, f: &Floater, now: i64) {
    if now < f.born {
        return;
    }
    let t = ((now - f.born) as f32 / f.life as f32).clamp(0.0, 1.0);
    let out = 1.0 - (1.0 - t) * (1.0 - t);
    let x = f.from.0 + (f.to.0 - f.from.0) * t + (t * 7.0 + f.size).sin() * 6.0;
    let y = f.from.1 + (f.to.1 - f.from.1) * out;
    let alpha = ((1.0 - t * t) * 255.0) as u8;
    let s = f.size;
    let mut pen = Pen { c, t: Affine::ONE };
    match f.bit {
        Bit::Heart => pen.fill(&art::heart((x, y), s), Color::rgba(0xFF, 0x5C, 0x7D, alpha)),
        Bit::Star => {
            let points = (0..10).map(|i| {
                let r = if i % 2 == 0 { s * 1.1 } else { s * 0.45 };
                let (sin, cos) = (i as f32 * std::f32::consts::PI / 5.0).sin_cos();
                let p = (x + sin * r, y - cos * r);
                if i == 0 { Seg::Move(p) } else { Seg::Line(p) }
            });
            let star: Vec<Seg> = points.chain([Seg::Close]).collect();
            pen.fill(&star, Color::rgba(0xFF, 0xC9, 0x3C, alpha));
        }
        Bit::Sleep => {
            let w = s * (0.6 + t * 0.6);
            let z = [Seg::Move((x - w, y - w)), Seg::Line((x + w, y - w)), Seg::Line((x - w, y + w)), Seg::Line((x + w, y + w))];
            pen.round(&z, 3.0, Color::rgba(0x8C, 0xA8, 0xFF, alpha));
        }
    }
}

/// A small bar for how full something is.
fn bar(value: f32, fill: Color, track: Color) -> View {
    canvas(move |c| {
        let (w, h) = (c.width, c.height);
        c.rect(0.0, 0.0, w, h, h / 2.0, track);
        if value > 0.0 {
            c.rect(0.0, 0.0, (w * value.min(1.0)).max(h), h, h / 2.0, fill);
        }
    })
    .height(8.0)
}

fn meter(name: &str, value: u32) -> View {
    let p = theme::now();
    let fill = if value < 45 { p.warn } else { p.good };
    col((text(name).size(13.0).muted(), bar(value as f32 / 100.0, fill, p.line))).gap(4.0).grow()
}

impl Me {
    fn room(self: &Rc<Self>, l: &Live, pet: &PetState) -> View {
        let (draw, drag) = (self.clone(), self.clone());
        let (species, scale, day) = (pet.species, pet.stage().scale(), daylight(l.hour()));
        let room = canvas(move |c| {
            let mut guard = draw.live.borrow_mut();
            let l = &mut *guard;
            let now = l.now();
            let note = l.notes.for_me.is_some() && l.revealing.is_none();
            let (ground, high) = pet_room::draw(c, &Room { species, pose: &l.motion.pose, mochi: &l.mochi, scale, day, note, toys: &l.toys });
            l.scene = Scene { width: c.width, height: c.height, ground, high };
            for f in &l.floaters {
                floater(c, f, now);
            }
        })
        .grow()
        .on_drag(move |x, y| drag.finger(x, y));

        let now = l.now();
        let dots = self.talk.thinking() || (l.asked.is_some_and(|(_, at)| now - at > DOTS_AFTER_MS) && l.deps().brain.ready());
        let says = match &l.bubble {
            Some(b) => Some(b.shown(now)),
            None if dots => Some(".".repeat(if l.motion.still { 3 } else { (now / 300 % 3 + 1) as usize })),
            None if l.notes.for_me.is_some() && l.revealing.is_none() => Some(format!("Psst. I am holding something from {}.", l.contact)),
            None => None,
        };
        let over = says.filter(|s| !s.is_empty()).map(|s| col((row((spacer(), col(text(s).center()).surface().padding(12.0).max_width(280.0), spacer())), spacer())).padding(10.0));
        stack((room, over)).grow()
    }

    fn header(self: &Rc<Self>, l: &Live, pet: &PetState) -> View {
        let p = theme::now();
        let note = if l.notices_chat { "Stop noticing the chat's mood" } else { "Notice the chat's mood" };
        let keepsakes = l.notes.keepsakes.len();
        let names = self.on(|me, l| {
            me.nick_me.set(l.names.me.clone().unwrap_or_default());
            me.nick_contact.set(l.names.contact.clone().unwrap_or_default());
            me.pet_name.set(l.name());
            me.forgetting.set(false);
            me.also_keepsakes.set(false);
            l.problem = None;
            me.naming.set(true);
        });
        let paired = l.paired();
        let notices = self.on(|_, l| {
            let on = !l.notices_chat;
            match l.keeper.as_ref().map(|k| k.set_notices_chat(on)) {
                Some(Ok(())) => l.notices_chat = on,
                _ => toast("Couldn't save that. Lock and unlock, then try again."),
            }
        });
        let hide = self.on(|me, l| me.open_hiding(l));
        let kept = self.showing_keepsakes.clone();
        let items = (
            button("Names").ghost().on_click(names),
            button(note).ghost().on_click(notices),
            paired.then(|| button("Hide something").ghost().on_click(hide)),
            (keepsakes > 0).then(|| button(format!("Keepsakes ({keepsakes})")).ghost().on_click(move || kept.set(true))),
        );
        let mood = format!("{:?}", pet.mood(l.hour())).to_lowercase();
        let (into, needs) = pet.progress();
        let level = format!("Level {}, {}, feels {mood}", pet.level(), capital(pet.stage().id()));
        let goal = |name: &str, done: bool| {
            let t = text(if done { format!("{name}: done") } else { format!("{name}: not yet") }).size(12.0);
            if done { t.color(p.good) } else { t.muted() }
        };
        col((
            row((title(pet.name.clone()).size(26.0).grow(), menu("Menu", items))).gap(8.0).align(Align::Center),
            text(about(pet.born_at, l.date(), pet.streak)).size(13.0).muted(),
            row((text(level).size(13.0), bar(into as f32 / needs.max(1) as f32, p.accent, p.line).grow())).gap(10.0),
            row((goal("Fed", pet.goals.fed), goal("Played", pet.goals.played), paired.then(|| goal("Both of you", pet.goals.both)))).gap(12.0),
        ))
        .gap(4.0)
        .pad_xy(16.0, 14.0)
    }

    fn panel(self: &Rc<Self>, sol: &Sol, l: &Live, pet: &PetState) -> View {
        let care = |care: Care| self.on(move |me, l| me.care_button(l, care));
        let contact = l.deps().chat.status().contact.is_some().then(|| l.contact.clone());
        col((
            self.talk.view(sol, pet, l.keeper.clone(), contact, l.hour()),
            row((meter("Full", 100u32.saturating_sub(pet.hunger)), meter("Happy", pet.happiness), meter("Energy", pet.energy), meter("Bond", pet.bond))).gap(12.0),
            row((
                button("Feed").primary().on_click(care(Care::Feed)).grow(),
                button("Play").on_click(care(Care::Play)).grow(),
                button("Hug").on_click(care(Care::Hug)).grow(),
            ))
            .gap(10.0),
            l.paired().then(|| button(format!("Hide something for {}", l.contact)).disabled(blocked(&l.deps().chat.status()).is_some()).on_click(self.on(|me, l| me.open_hiding(l)))),
        ))
        .gap(8.0)
        .pad_xy(16.0, 10.0)
    }

    fn open_hiding(&self, l: &mut Live) {
        l.problem = None;
        self.note.set(String::new());
        self.hiding.set(true);
    }

    fn adopting(self: &Rc<Self>, sol: &Sol, l: &Live, offset: &Signal<f32>) -> View {
        let p = theme::now();
        let chosen = self.species.get().min(Species::ALL.len() - 1);
        let cards: Vec<View> = Species::ALL
            .iter()
            .copied()
            .enumerate()
            .map(|(i, s)| {
                let species = self.species.clone();
                let card = col((row((spacer(), pet_room::figure(s, 84.0), spacer())), text(species_title(s)).size(13.0).center())).padding(6.0).gap(4.0).radius(14.0).on_click(move || species.set(i));
                if i == chosen { card.bg(p.line) } else { card }
            })
            .collect();
        let name = clean_name(&self.adopt_name.get()).unwrap_or_else(|| format!("this {}", species_title(Species::ALL[chosen]).to_lowercase()));
        let me = self.clone();
        ui::page(
            sol,
            offset,
            "Adopt a pet",
            (
                text("Feed it, play with it and hug it. Every bit of care earns points; it levels up and grows with them, and never dies.").muted(),
                grid(3, cards).gap(8.0),
                input(&self.adopt_name, "Name (you can change it later)"),
                button(format!("Adopt {name}")).primary().on_click(move || me.adopt()),
                (!l.paired()).then(|| text("It lives on this device. Once you are paired with a contact, you both look after it.").size(13.0).muted()),
                l.problem.clone().map(|w| text(w).color(p.danger)),
            ),
        )
    }

    fn dialogs(self: &Rc<Self>, l: &Live) -> View {
        let pet = l.name();
        col((
            self.naming.get().then(|| self.nicknames(l, &pet)),
            self.hiding.get().then(|| self.hide_dialog(l, &pet)),
            self.showing_keepsakes.get().then(|| self.keepsakes(l)),
            l.opened.clone().filter(|_| self.showing_opened.get()).map(|note| {
                let open = self.showing_opened.clone();
                let what = if note.kind == Hidden::Note { "a note".to_string() } else { note.kind.title().to_string() };
                dialog(
                    &self.showing_opened,
                    (
                        text(note.kind.emoji()).size(48.0).center(),
                        title(format!("{} left you {what}", capital(&l.contact))).size(20.0),
                        note.text.clone().map(|t| text(t).size(18.0)),
                        text(format!("{pet} kept it safe for you. It's in your keepsakes now.")).size(13.0).muted(),
                        button("Close").primary().on_click(move || open.set(false)),
                    ),
                )
            }),
        ))
    }

    fn nicknames(self: &Rc<Self>, l: &Live, pet: &str) -> View {
        let p = theme::now();
        let problem = l.problem.clone().map(|w| text(w).color(p.danger).size(14.0));
        let close = self.naming.clone();
        if self.also_keepsakes.get() {
            let n = l.notes.keepsakes.len();
            let still = if n == 1 { "keepsake is".to_string() } else { format!("{n} keepsakes are") };
            let (also, naming) = (self.also_keepsakes.clone(), self.naming.clone());
            let delete = self.on(|me, l| {
                let store = l.deps().chat.store();
                let ids = notes::keepsake_ids(&store.shared(kinds::PET_NOTE).unwrap_or_default(), &store.shared(kinds::PET_NOTE_FOUND).unwrap_or_default());
                match store.commit(vec![Change::ForgetShared(ids)]) {
                    Ok(_) => {
                        me.also_keepsakes.set(false);
                        me.naming.set(false);
                        me.reload(l);
                    }
                    Err(_) => l.problem = Some("Couldn't delete them. Try again.".into()),
                }
            });
            return dialog(
                &self.naming,
                (
                    text(format!("{pet} has forgotten. Your {still} still here: the things hidden for you that you found. Delete them too?")),
                    row((button("Keep them").on_click(move || { also.set(false); naming.set(false) }).grow(), button("Delete them").primary().on_click(delete).grow())).gap(10.0),
                    problem,
                ),
            );
        }
        if self.forgetting.get() {
            let back = self.forgetting.clone();
            let forget = self.on(|me, l| match l.keeper.as_ref().map(|k| k.forget_everything()) {
                Some(Ok(())) => {
                    l.recent.clear();
                    me.talk.forget();
                    if let Some(s) = me.speaker.borrow().as_ref() {
                        // A line being written keeps its own list; it goes with the next one.
                        if let Ok(mut s) = s.try_lock() {
                            s.clear();
                        }
                    }
                    l.problem = None;
                    me.forgetting.set(false);
                    if l.notes.keepsakes.is_empty() {
                        me.naming.set(false);
                    } else {
                        me.also_keepsakes.set(true);
                    }
                    me.reload(l);
                }
                _ => l.problem = Some("Couldn't reach the vault. Lock and unlock, then try again.".into()),
            });
            return dialog(
                &self.naming,
                (
                    text(format!("{pet} forgets what it learned about you both, the words you taught it, its likes and dislikes, and these nicknames. It stays your pet, with its level and everything you've done for it.")),
                    row((button("Keep it").on_click(move || back.set(false)).grow(), button("Forget").primary().on_click(forget).grow())).gap(10.0),
                    problem,
                ),
            );
        }
        let save = self.on(|me, l| {
            let names = Names { me: clean_name(&me.nick_me.get()), contact: clean_name(&me.nick_contact.get()) };
            match l.keeper.as_ref().map(|k| k.set_names(names)) {
                Some(Ok(())) => {
                    // A new name for the pet is shared with the contact, if there is one.
                    if let Some(new) = clean_name(&me.pet_name.get()).filter(|n| *n != l.name()) {
                        if let Err(f) = l.kept_care(Care::Rename, None, Some(&new)) {
                            l.problem = Some(f.to_string());
                            return;
                        }
                    }
                    me.naming.set(false);
                    me.reload(l);
                }
                _ => l.problem = Some("Couldn't reach the vault. Lock and unlock, then try again.".into()),
            }
        });
        let forgetting = self.forgetting.clone();
        dialog(
            &self.naming,
            (
                title("Names").size(20.0),
                col((text(if l.paired() { "Its name, for you both" } else { "Its name" }).size(13.0), input(&self.pet_name, "Name"))).gap(4.0),
                title(format!("What {pet} calls you")).size(17.0),
                text("Optional. Kept in your vault on this device only.").size(14.0).muted(),
                col((text("Your nickname").size(13.0), input(&self.nick_me, "Your nickname"))).gap(4.0),
                col((text("Their nickname").size(13.0), input(&self.nick_contact, "Their nickname"))).gap(4.0),
                row((button("Close").on_click(move || close.set(false)).grow(), button("Save").primary().on_click(save).grow())).gap(10.0),
                self.people(l, pet),
                button("Forget everything").ghost().on_click(move || forgetting.set(true)),
                problem,
            ),
        )
    }

    /// The people the pet knows of: it hears all of their names in every talk.
    fn people(self: &Rc<Self>, l: &Live, pet: &str) -> View {
        let known = l.keeper.as_ref().and_then(|k| k.diary().ok()).unwrap_or_default().people;
        let lines: Vec<View> = known
            .into_iter()
            .map(|(name, tie)| {
                let words = if tie.is_empty() { name.clone() } else { format!("{name}, {tie}") };
                let forget = self.on(move |_, l| {
                    let _ = l.keeper.as_ref().map(|k| k.with_diary(|d| d.forget(&name)));
                });
                row((text(words).grow(), button("Remove").ghost().on_click(forget))).gap(8.0)
            })
            .collect();
        let add = self.on(|me, l| {
            let added = l.keeper.as_ref().map(|k| k.with_diary(|d| d.know(&me.who.get(), &me.tie.get())));
            match added {
                Some(Ok(true)) => {
                    me.who.set(String::new());
                    me.tie.set(String::new());
                }
                Some(Ok(false)) => toast(format!("Give a name. {} people at most.", crate::pet::diary::PEOPLE)),
                _ => toast("Couldn't save that. Lock and unlock, then try again."),
            }
        });
        col((
            title(format!("People {pet} knows of")).size(17.0),
            col(lines).gap(4.0),
            row((input(&self.who, "Name").grow(), input(&self.tie, "Friend, sister…").grow(), button("Add").on_click(add))).gap(8.0),
        ))
        .gap(8.0)
    }

    fn hide_dialog(self: &Rc<Self>, l: &Live, pet: &str) -> View {
        let p = theme::now();
        let them = l.contact.clone();
        let close = self.hiding.clone();
        let head = title(format!("Hide something with {pet}")).size(20.0);
        if let Some(mine) = &l.notes.mine {
            return dialog(
                &self.hiding,
                (
                    head,
                    text(format!("Your {} {} is hidden. {pet} will hand it over when {them} next visits.", mine.kind.title(), mine.kind.emoji())),
                    text("One at a time: you can hide another once it's found.").size(14.0).muted(),
                    button("OK").primary().on_click(move || close.set(false)),
                ),
            );
        }
        let chosen = self.hide_kind.get().min(Hidden::ALL.len() - 1);
        let kind = Hidden::ALL[chosen];
        let choice = |i: usize| {
            let (k, sel) = (Hidden::ALL[i], self.hide_kind.clone());
            let b = button(format!("{} {}", k.emoji(), capital(k.title().trim_start_matches("a ").trim_start_matches("an ")))).on_click(move || sel.set(i)).grow();
            if i == chosen { b.primary() } else { b }
        };
        let typed = self.note.get();
        let length = typed.trim().chars().count();
        let why = blocked(&l.deps().chat.status());
        let ready = why.is_none() && notes::data(kind, &typed).is_some() && (kind != Hidden::Note || length <= MAX_TEXT);
        let hide = self.on(move |me, l| {
            let Some(data) = notes::data(kind, &me.note.get()) else { return };
            match l.deps().chat.share(kinds::PET_NOTE, data) {
                Ok(_) => {
                    me.hiding.set(false);
                    me.reload(l);
                    toast("Hidden.");
                }
                Err(_) => l.problem = Some("Couldn't hide it. Connect with a contact first.".into()),
            }
        });
        dialog(
            &self.hiding,
            (
                head,
                l.notes.mine_found_at.map(|at| text(format!("Your last one was found {}", day_and_time(at))).size(14.0).color(p.good)),
                text(format!("{pet} keeps it behind its back until {them} tickles it out.")).size(14.0).muted(),
                row((choice(0), choice(1))).gap(8.0),
                row((choice(2), choice(3))).gap(8.0),
                (kind == Hidden::Note).then(|| {
                    let count = text(format!("{length} / {MAX_TEXT}")).size(12.0);
                    col((editor(&self.note, "A short note").height(84.0), if length > MAX_TEXT { count.color(p.danger) } else { count.muted() })).gap(4.0)
                }),
                why.map(|w| text(w).size(13.0).muted()),
                row((button("Close").on_click(move || close.set(false)).grow(), button("Hide it").primary().disabled(!ready).on_click(hide).grow())).gap(10.0),
                l.problem.clone().map(|w| text(w).color(p.danger).size(14.0)),
            ),
        )
    }

    fn keepsakes(&self, l: &Live) -> View {
        let close = self.showing_keepsakes.clone();
        let lines: Vec<View> = l
            .notes
            .keepsakes
            .iter()
            .map(|(note, found)| {
                let what = note.text.clone().unwrap_or_else(|| capital(note.kind.title()));
                row((text(note.kind.emoji()).size(24.0), col((text(what), text(format!("Found {}", day_and_time(*found))).size(12.0).muted())).grow())).gap(10.0)
            })
            .collect();
        dialog(
            &self.showing_keepsakes,
            (
                title("Keepsakes").size(20.0),
                text("Things hidden for you that you found. In your vault, on this device only.").size(14.0).muted(),
                col(lines).gap(10.0),
                button("Close").on_click(move || close.set(false)),
            ),
        )
    }
}

fn day_and_time(at: i64) -> String {
    local_time(at).format("%-d %b, %H:%M").to_string()
}

impl PetPage {
    pub fn new(_sol: &Sol) -> Self {
        PetPage { me: Rc::new(Me::new()) }
    }

    pub fn view(&self, sol: &Sol) -> View {
        let chat = match sol.chat() {
            Ok(chat) => chat,
            Err(f) => return ui::coming("Pet", &f.to_string()),
        };
        let parts = &sol.parts;
        let deps = Deps { chat, clock: parts.clock.clone(), device: parts.device.clone(), brain: parts.brain.clone() };
        // The one memory of this unlock. Should it fail, `show` says what is wrong.
        let unread = self.me.live.borrow().keeper.is_none();
        if unread {
            if let Ok(keeper) = sol.session.pet() {
                self.me.live.borrow_mut().keeper = Some(keeper);
            }
        }
        self.show(sol, deps)
    }

    fn show(&self, sol: &Sol, deps: Deps) -> View {
        let me = &self.me;
        // Read so that a change of either draws the page again.
        me.changed.get();
        let mut guard = me.live.borrow_mut();
        let l = &mut *guard;
        if l.keeper.is_none() {
            match PetKeeper::open(deps.chat.store()) {
                Ok(k) => l.keeper = Some(Arc::new(k)),
                Err(f) => l.problem = Some(format!("The pet's memory could not be read. {f}")),
            }
        }
        l.deps = Some(deps);
        me.frame(l);
        me.keep_going(l);
        match l.pet.clone() {
            None => {
                let page = me.adopting(sol, l, &me.offset);
                col(page).grow()
            }
            Some(pet) => col((me.header(l, &pet), me.room(l, &pet), me.panel(sol, l, &pet), me.dialogs(l))).grow().max_width(640.0),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::{self, ManualClock, MemoryChat, MemoryStore};

    struct World {
        sol: Sol,
        page: PetPage,
        chat: Arc<MemoryChat>,
        clock: Arc<ManualClock>,
        deps: Deps,
    }

    fn world(name: &str, contact: bool) -> World {
        let dir = crate::files::test_folder(name);
        let parts = fakes::parts(dir);
        let clock = Arc::new(ManualClock::new(1_767_225_600_000));
        let store = Arc::new(MemoryStore::default());
        let chat = Arc::new(if contact { MemoryChat::with_contact(store, clock.clone(), "Sam") } else { MemoryChat::new(store, clock.clone()) });
        let deps = Deps { chat: chat.clone(), clock: clock.clone(), device: parts.device.clone(), brain: parts.brain.clone() };
        let sol = Sol::new(parts);
        let page = PetPage::new(&sol);
        World { sol, page, chat, clock, deps }
    }

    impl World {
        fn draw(&self) -> View {
            self.page.show(&self.sol, self.deps.clone())
        }
        fn pass(&self, ms: i64) {
            let mut left = ms;
            while left > 0 {
                let step = left.min(50);
                self.clock.pass(step);
                self.draw();
                left -= step;
            }
        }
        fn live(&self) -> std::cell::RefMut<'_, Live> {
            self.page.me.live.borrow_mut()
        }
        fn adopt(&self, species: usize) {
            self.draw();
            self.page.me.species.set(species);
            self.page.me.adopt_name.set("Mochi".into());
            self.page.me.adopt();
            self.draw();
        }
        /// A finger down on the pet, this far up it.
        fn touch(&self, dx: f32, up: f32) {
            let s = self.live().scene;
            self.page.me.finger(s.ground.0 + dx, s.ground.1 - s.high * up);
        }
        fn events(&self) -> Vec<Care> {
            self.chat.store().pet_events().unwrap().iter().map(|e| e.care).collect()
        }
    }

    /// Adopted, named, fed and played with while nobody is paired.
    #[test]
    fn it_lives_without_a_contact() {
        let w = world("pet-alone", false);
        w.adopt(0);
        assert_eq!(w.live().pet.as_ref().map(|p| p.name.clone()), Some("Mochi".into()));
        for care in [Care::Feed, Care::Play, Care::Hug] {
            w.pass(100);
            let me = &w.page.me;
            me.care_button(&mut me.live.borrow_mut(), care);
        }
        w.pass(100);
        w.live().kept_care(Care::Rename, None, Some("Kiwi")).unwrap();
        w.draw();
        assert_eq!(w.live().name(), "Kiwi");
        assert_eq!(w.events(), [Care::Adopt, Care::Feed, Care::Play, Care::Hug, Care::Rename]);
        assert!(w.chat.store().outbox().unwrap().is_empty());
    }

    #[test]
    fn adopting_and_caring() {
        let w = world("pet-care", true);
        w.adopt(1);
        assert_eq!(w.live().pet.as_ref().map(|p| (p.name.clone(), p.species)), Some(("Mochi".into(), Species::ALL[1])));
        for care in [Care::Feed, Care::Play, Care::Hug] {
            w.pass(100);
            let me = &w.page.me;
            me.care_button(&mut me.live.borrow_mut(), care);
        }
        assert_eq!(w.events(), [Care::Adopt, Care::Feed, Care::Play, Care::Hug]);
        assert!(w.live().toys.ball().is_some());
        w.pass(8_000);
        assert!(w.live().toys.ball().is_none() && w.live().toys.carrot().is_none());
    }

    #[test]
    fn a_tap_on_the_head_is_shared_as_petting_once() {
        let w = world("pet-tap", true);
        w.adopt(1);
        for _ in 0..2 {
            w.touch(0.0, 0.5);
            assert!(w.live().finger.is_some());
            w.pass(600);
            assert!(w.live().finger.is_none());
        }
        assert_eq!(w.events(), [Care::Adopt, Care::Pet]);
    }

    #[test]
    fn two_taps_make_it_jump() {
        let w = world("pet-double", true);
        w.adopt(1);
        w.pass(3_000);
        w.touch(0.0, 0.15);
        w.pass(100);
        w.touch(0.0, 0.15);
        w.pass(300);
        let playing = w.live().motion.playing();
        assert!(matches!(playing, Some(Move::Anim(Anim::Jump) | Move::Rare(_))), "{playing:?}");
    }

    #[test]
    fn a_long_stroke_is_petting() {
        let w = world("pet-stroke", true);
        w.adopt(0);
        w.pass(500);
        w.touch(0.0, 0.4);
        for i in 0..30 {
            w.clock.pass(20);
            w.touch(if i % 2 == 0 { 20.0 } else { -20.0 }, 0.4);
        }
        w.pass(600);
        assert!(w.events().contains(&Care::Pet), "{:?}", w.events());
    }

    #[test]
    fn a_hidden_note_is_tickled_out_and_kept() {
        let w = world("pet-note", true);
        w.adopt(1);
        let store = w.chat.store();
        let item = crate::api::SharedItem { id: crate::api::new_uid(), at: w.clock.now(), by_me: false, kind: kinds::PET_NOTE.into(), data: notes::data(Hidden::Note, "See you soon").unwrap().to_string() };
        store.commit(vec![Change::AddShared(item)]).unwrap();
        w.pass(100);
        assert!(w.live().motion.secret);
        w.touch(0.0, 0.2);
        w.pass(400);
        assert!(w.live().revealing.is_some() && !w.page.me.showing_opened.get());
        w.pass(1_500);
        assert!(w.page.me.showing_opened.get());
        let l = w.live();
        assert_eq!(l.notes.keepsakes.len(), 1);
        assert!(l.notes.for_me.is_none() && !l.motion.secret);
    }

    #[test]
    fn what_the_contact_does_is_noticed() {
        let w = world("pet-theirs", true);
        w.adopt(1);
        w.pass(8_000);
        let turn = w.live().asked.map(|a| a.0);
        let e = PetEvent { id: crate::api::new_uid(), at: w.clock.now(), by_me: false, care: Care::Hug, species: None, name: None };
        w.chat.store().commit(vec![Change::AddPet(e)]).unwrap();
        w.pass(100);
        assert!(w.live().asked.map(|a| a.0) > turn, "it answers");
    }

    #[test]
    fn a_line_that_came_back_is_shown_and_an_old_one_is_not() {
        let w = world("pet-lines", true);
        w.adopt(1);
        w.pass(8_000);
        let turn = w.live().asked.map_or(1, |a| a.0);
        let reply = |say: &str| Spoken { reply: Some(voice::Reply { say: say.into(), mood: Mood::Happy, anim: Anim::Wave, emote: String::new() }), from: crate::pet::speaker::From::BuiltIn, rejected: vec![] };
        w.page.me.answers.borrow_mut().extend([(turn + 7, Anim::Wave, reply("Too old")), (turn, Anim::Wave, reply("Right here"))]);
        w.pass(1_000);
        let l = w.live();
        assert_eq!(l.bubble.as_ref().map(|b| b.text.as_str()), Some("Right here"));
        assert_eq!(l.recent, ["Right here"]);
    }

    #[test]
    fn words_type_out_and_go() {
        let b = Bubble { text: "Hello there".into(), born: 1_000, typed: 0, held: false };
        assert_eq!(b.shown(1_000), "");
        assert_eq!(b.shown(1_000 + 5 * TYPE_MS), "Hello");
        assert_eq!(b.shown(9_000), "Hello there");
        assert!(!b.over(1_000 + 11 * TYPE_MS + STAYS_MS) && b.over(1_001 + 11 * TYPE_MS + STAYS_MS));
        let long = Bubble { text: "x".repeat(500), born: 0, typed: 0, held: true };
        assert_eq!(long.shown(TYPING_AT_MOST).len(), 500);
        assert!(!long.over(1_000_000));
    }

    #[test]
    fn age_and_days_in_a_row() {
        let day = 86_400_000;
        let now = 1_767_225_600_000;
        assert_eq!(about(now, now, 0), "Born today");
        assert_eq!(about(now - day, now, 1), "1 day old");
        assert_eq!(about(now - 5 * day, now, 6), "5 days old, both cared 6 days running");
    }
}

