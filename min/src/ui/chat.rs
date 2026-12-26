//! The conversation: header, banners, messages, and the field to write in.

use std::cell::{Cell, RefCell};
use std::rc::Rc;
use std::collections::HashSet;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::SeqCst};
use std::sync::Arc;
use std::time::Duration;

use chrono::NaiveDate;
use min_ui::prelude::*;

use crate::ui::signal::{wake, Signal};

use crate::api::{kinds, Chat, ChatStatus, Fault, Message, MessageKind, Millis, Result, Source, Store};
use crate::pairing::request::clean_name;
use crate::theme;
use crate::together::day_of;
use crate::together::words::{Moment, Moments};
use crate::ui::chat_format as format;
use crate::ui::chat_rows::{self, Around, BubbleActions, Row};
use crate::ui::chats::READ_KEY;
use crate::ui::kit::{self, icons};
use crate::ui::media::{Media, Ticker};
use crate::ui::{vanish, Page, Sol};

/// Messages loaded at once, and how many more each time.
const PAGE: usize = 300;
/// Nudges go out at most this often.
const TOUCH_GAP: i64 = 2500;
/// Two taps this close give a heart.
const DOUBLE_TAP: i64 = 400;
/// An SOS shows as a banner this long.
const SOS_SHOWN: Millis = 3_600_000;

/// Words set off their moment only while the message is this new.
const MOMENT_FRESH: Millis = 12 * 3_600_000;
/// No moments for this long after an SOS, of either side.
const SOS_CALM: Millis = 30 * 60_000;

thread_local! {
    /// Messages whose moment played: opening the chat again does not replay it.
    static PLAYED: RefCell<HashSet<String>> = RefCell::default();
}

/// What a moment says while it plays.
fn moment_words(m: Moment) -> &'static str {
    match m {
        Moment::Party => "Party",
        Moment::Night => "Good night",
        Moment::Morning => "Good morning",
        Moment::HighFive => "High five",
        Moment::Thanks => "Thanks",
        Moment::Hug => "A hug",
        Moment::Laugh => "Ha ha",
    }
}

/// The moments of messages that are new since `known` (row numbers), oldest first. With nothing known
/// yet, those of theirs that waited here since your last one.
fn new_moments(messages: &[Message], known: Option<&HashSet<u64>>, now: Millis) -> Vec<(String, Moment)> {
    if messages.iter().any(|m| m.kind == MessageKind::Sos && now - m.sent_at < SOS_CALM) {
        return Vec::new();
    }
    let since_mine = messages.iter().rposition(|m| m.from_me).map_or(0, |i| i + 1);
    let candidates: Vec<&Message> = match known {
        None => messages[since_mine..].iter().collect(),
        Some(k) => messages.iter().filter(|m| !k.contains(&m.row)).collect(),
    };
    candidates
        .into_iter()
        .filter(|m| m.kind == MessageKind::Text && m.source == Source::Sol && now - m.sent_at < MOMENT_FRESH)
        .filter_map(|m| Some((m.uid.clone()?, Moment::of(&m.body)?)))
        .collect()
}

/// What the person has to do before writing, with the word on its button.
pub fn banner(status: &ChatStatus) -> Option<(String, Option<&'static str>)> {
    let name = &status.name;
    let Some(contact) = &status.contact else { return Some(("Pair with someone you trust to chat securely.".into(), Some("Pair"))) };
    if contact.key_changed {
        Some(("Their security key changed. Compare your safety number again before sending anything.".into(), Some("Compare")))
    } else if !contact.verified {
        Some((format!("Compare your safety number with {name}, face to face, to start chatting."), Some("Compare")))
    } else {
        None
    }
}

/// Only a verified contact, and a build that can send, open the field.
pub fn can_write(status: &ChatStatus) -> bool {
    status.blocked.is_none() && status.contact.as_ref().is_some_and(|c| c.trusted().is_ok())
}

/// The words on the SOS banner. A button does not wrap, so a long name is cut short here.
fn sos_banner(name: &str) -> String {
    format!("{} sent an SOS. See where", kit::clip(name, 14))
}

/// Whether the contact asked for help within the last hour.
pub fn sos_from_them(messages: &[Message], now: Millis) -> bool {
    messages.iter().any(|m| !m.from_me && m.kind == MessageKind::Sos && now - m.sent_at < SOS_SHOWN)
}

/// How many of their messages came after the one with this row number.
fn newer(messages: &[Message], row: u64) -> usize {
    let at = messages.iter().position(|m| m.row == row).map_or(messages.len(), |i| i + 1);
    messages[at..].iter().filter(|m| !m.from_me).count()
}

/// Tells the chat that it is on screen, and takes that back soon after it is no longer drawn (another
/// page, a lock). Also redraws the page now and then, for the line under the name.
struct Presence {
    frames: Arc<AtomicU64>,
    on: Arc<AtomicBool>,
    wake: Sender<()>,
}

impl Presence {
    fn new() -> Self {
        Presence { frames: Arc::default(), on: Arc::default(), wake: wake() }
    }
    fn shown(&self, chat: &Arc<dyn Chat>) {
        self.frames.fetch_add(1, SeqCst);
        if self.on.swap(true, SeqCst) {
            return;
        }
        chat.set_active(true);
        let (frames, on, wake, chat) = (self.frames.clone(), self.on.clone(), self.wake.clone(), chat.clone());
        std::thread::spawn(move || loop {
            std::thread::sleep(Duration::from_millis(800));
            let before = frames.load(SeqCst);
            wake.send(());
            std::thread::sleep(Duration::from_millis(400));
            if frames.load(SeqCst) == before {
                on.store(false, SeqCst);
                chat.set_active(false);
                break;
            }
        });
    }
}

/// What is open under the writing bar.
#[derive(Debug, Clone, Copy, PartialEq)]
enum Panel {
    Closed,
    Emoji,
    More,
}

const EMOJI: [&str; 24] = ["🙂", "😀", "😂", "😊", "😉", "😍", "😎", "🤔", "😅", "😢", "😮", "😴", "👍", "👎", "🙏", "👏", "💪", "👋", "🎉", "🔥", "✨", "✅", "☕", "🌙"];

/// Small faces and signs that go into the message being written.
fn emoji_panel(draft: &Signal<String>) -> View {
    let choices = each(EMOJI, |e| {
        let draft = draft.clone();
        col(text(e).size(22.0).center()).center().height(36.0).radius(6.0).on_click(move || draft.update(|d| d.push_str(e)))
    });
    grid(8, choices).gap(2.0)
}

/// The page's state that handlers change.
struct State {
    offset: Signal<f32>,
    limit: Signal<usize>,
    reply: Signal<Option<Message>>,
    /// The answered message that was tapped, shown in full.
    quoted: Signal<Option<Message>>,
    quoted_open: Signal<bool>,
    renaming: Signal<bool>,
    name: Signal<String>,
    panel: Signal<Panel>,
    menu: Signal<bool>,
    last_tap: RefCell<(String, i64)>,
    last_touch: Cell<Option<i64>>,
}

/// What a bubble's handlers do.
struct Actions {
    sol: Sol,
    state: Rc<State>,
}

impl Actions {
    fn share_heart(&self, message: &Message, on: bool) {
        let Some(uid) = &message.uid else { return };
        let data = serde_json::json!({ "of": uid, "emoji": if on { "❤️" } else { "" } });
        if let Err(e) = self.sol.chat().and_then(|c| c.share(kinds::REACTION, data)) {
            toast(e.to_string());
        }
    }
}

impl BubbleActions for Actions {
    fn tap(&self, message: &Message, hearted: bool) {
        if !chat_rows::live(message) {
            return;
        }
        let uid = message.uid.clone().unwrap_or_default();
        let now = self.sol.parts.clock.uptime();
        let second = {
            let last = self.state.last_tap.borrow();
            last.0 == uid && now - last.1 < DOUBLE_TAP
        };
        *self.state.last_tap.borrow_mut() = if second { (String::new(), 0) } else { (uid, now) };
        if second {
            self.share_heart(message, !hearted);
        }
    }
    fn reply(&self, message: &Message) {
        self.state.reply.set(Some(message.clone()));
    }
    fn copy(&self, message: &Message) {
        let whole = if message.shortened { self.sol.store().and_then(|s| s.full_body(message.row)) } else { Ok(message.body.clone()) };
        match whole.and_then(|w| self.sol.parts.device.copy_secret(&w)) {
            Ok(()) => toast("Copied. It is cleared in a minute."),
            Err(e) => toast(e.to_string()),
        }
    }
    fn heart(&self, message: &Message, on: bool) {
        self.share_heart(message, on);
    }
    fn jump(&self, uid: &str) {
        match self.sol.store().and_then(|s| s.message(uid)) {
            Ok(Some(m)) => {
                self.state.quoted.set(Some(m));
                self.state.quoted_open.set(true);
            }
            _ => toast("That message is not here."),
        }
    }
}

/// What was read from the store, until it changes.
struct Loaded {
    version: u64,
    limit: usize,
    today: NaiveDate,
    messages: Vec<Message>,
    rows: Vec<Row>,
    quotes: std::collections::HashMap<String, Message>,
    total: usize,
}

fn load(store: &dyn Store, limit: usize, today: NaiveDate) -> Result<Loaded> {
    let version = store.version();
    let messages = store.latest(limit)?;
    let rows = chat_rows::rows(&messages, &store.pet_events()?, &store.shared(kinds::REACTION)?);
    let mut quotes = std::collections::HashMap::new();
    for uid in messages.iter().filter_map(|m| m.reply_to.as_ref()) {
        if let Some(m) = store.message(uid)? {
            quotes.insert(uid.clone(), m);
        }
    }
    Ok(Loaded { version, limit, today, total: store.count()?, messages, rows, quotes })
}

pub struct ChatPage {
    state: Rc<State>,
    media: Media,
    talk: crate::ui::talk::Talk,
    presence: Presence,
    loaded: RefCell<Option<Rc<Loaded>>>,
    /// Number of the last drawing, and of the last one that had the end of the list on screen.
    frame: Cell<u64>,
    bottom: Rc<Cell<u64>>,
    /// Row of the newest message there was, and of the newest that was on screen.
    newest: Cell<u64>,
    read: Cell<u64>,
    kept: Cell<u64>,
    seen_sent: RefCell<String>,
    typed: RefCell<String>,
    /// The one "page" of the frame that holds the column to the window.
    only: Signal<usize>,
    /// Where the list stood at the last drawing.
    stood: Cell<f32>,
    ticker: Ticker,
    /// Rows seen by this page; nothing before the first load.
    known: RefCell<Option<HashSet<u64>>>,
    moments: RefCell<Moments>,
    /// The one that plays, and since when.
    playing: Cell<Option<(Moment, i64)>>,
}

impl ChatPage {
    pub fn new(sol: &Sol) -> Self {
        ChatPage {
            state: Rc::new(State {
                offset: Signal::new(1e9),
                limit: Signal::new(PAGE),
                reply: Signal::new(None),
                quoted: Signal::new(None),
                quoted_open: Signal::new(false),
                renaming: Signal::new(false),
                name: Signal::new(String::new()),
                panel: Signal::new(Panel::Closed),
                menu: Signal::new(false),
                last_tap: RefCell::default(),
                last_touch: Cell::new(None),
            }),
            media: Media::new(sol),
            talk: crate::ui::talk::Talk::new(),
            presence: Presence::new(),
            loaded: RefCell::new(None),
            frame: Cell::new(1),
            bottom: Rc::new(Cell::new(1)),
            newest: Cell::new(0),
            read: Cell::new(0),
            kept: Cell::new(0),
            seen_sent: RefCell::default(),
            typed: RefCell::new(sol.draft.get()),
            only: Signal::new(0),
            stood: Cell::new(1e9),
            ticker: Ticker::new(),
            known: RefCell::new(None),
            moments: RefCell::default(),
            playing: Cell::new(None),
        }
    }

    fn loaded(&self, store: &dyn Store, today: NaiveDate) -> Result<Rc<Loaded>> {
        let limit = self.state.limit.get();
        if let Some(l) = self.loaded.borrow().as_ref() {
            if l.version == store.version() && l.limit == limit && l.today == today {
                return Ok(l.clone());
            }
        }
        let l = Rc::new(load(store, limit, today)?);
        *self.loaded.borrow_mut() = Some(l.clone());
        Ok(l)
    }

    fn header(&self, sol: &Sol, status: &ChatStatus) -> View {
        let p = theme::now();
        let line = format::status_line(status, sol.parts.clock.now());
        // The header has room for a few words; the whole of it stands over the messages.
        let line = if line.chars().count() > 30 { "Not reachable right now".to_string() } else { line };
        let rename = {
            let (renaming, name, current) = (self.state.renaming.clone(), self.state.name.clone(), status.name.clone());
            move || {
                name.set(current.clone());
                renaming.set(true);
            }
        };
        let who = col((text(kit::clip(&status.name, 16)).size(17.0).bold().color(p.on_room), text(line).size(12.0).color(p.room_muted))).gap(1.0);
        let mut who = row((kit::avatar(&status.name, 40.0), who.grow())).gap(10.0);
        if status.contact.is_some() {
            who = who.on_click(rename.clone());
        }
        let go = |to: Page| -> Box<dyn Fn()> {
            let sol = sol.clone();
            Box::new(move || sol.go(to))
        };
        let mut choices: Vec<(&str, Box<dyn Fn()>)> = Vec::new();
        if can_write(status) {
            choices.push(("Vanishing messages", go(Page::Vanish)));
        }
        if status.contact.is_some() {
            choices.push(("Contact name", Box::new(rename)));
        }
        choices.push((if status.contact.is_some() { "Safety number" } else { "Pair" }, go(Page::Pair)));
        let (back, open) = (sol.clone(), self.state.menu.clone());
        let back = col(icon(icons::BACK).size(20.0).color(p.on_room)).center().align(Align::Center).width(36.0).height(44.0).alt("Back").tooltip("Back").on_click(move || back.back());
        let more = crate::ui::ring_on(icons::MORE, "More", (p.on_room, p.room), move || open.set(true));
        let call = can_write(status).then(|| {
            let sol = sol.clone();
            crate::ui::ring_on(icons::CALL, "Call", (p.on_room, p.room), move || start_call(&sol))
        });
        let buttons = row((call, more)).gap(6.0).height(44.0);
        let line = row((back, who.grow(), buttons)).gap(6.0).pad_xy(8.0, 6.0).align(Align::Center).bg(p.room).radius(0.0).to_edges();
        col((line, kit::sheet(&self.state.menu, choices))).gap(0.0)
    }

    fn banners(&self, sol: &Sol, status: &ChatStatus, loaded: &Loaded) -> Vec<View> {
        let p = theme::now();
        let mut out = Vec::new();
        let go = |to: Page| {
            let sol = sol.clone();
            move || sol.go(to)
        };
        // With nothing written yet, the empty page itself asks to pair.
        if let Some((words, action)) = banner(status).filter(|_| status.contact.is_some() || !loaded.messages.is_empty()) {
            let action = action.map(|a| button(a).primary().on_click(go(Page::Pair)));
            out.push(card(row((text(words).size(13.0).grow(), action)).gap(8.0)));
        }
        let whole = format::status_line(status, sol.parts.clock.now());
        if whole.chars().count() > 30 {
            out.push(text(whole).size(13.0).color(p.room_muted).center());
        }
        if let Some(why @ Fault::Missing(_)) = &status.blocked {
            out.push(text(why.to_string()).size(13.0).color(p.on_room));
        }
        let waiting = sol.chat().map_or(0, |c| vanish::waiting(&c.vanishing()));
        if waiting > 0 {
            let words = if waiting == 1 { "A vanishing message is waiting".into() } else { format!("{waiting} vanishing messages are waiting") };
            out.push(button(words).primary().on_click(go(Page::Vanish)));
        }
        if sos_from_them(&loaded.messages, sol.parts.clock.now()) {
            out.push(button(sos_banner(&status.name)).bg(p.sos).on_click(go(Page::Map)));
        }
        out
    }

    /// Follows new messages, counts what was not seen, and tells the contact what was.
    fn follow(&self, chat: &Arc<dyn Chat>, messages: &[Message]) -> (bool, usize) {
        let at_bottom = self.bottom.get() == self.frame.get();
        let newest = messages.last().map_or(0, |m| m.row);
        if newest != self.newest.get() {
            let mine = messages.last().is_some_and(|m| m.from_me);
            if at_bottom || mine {
                self.state.offset.set(1e9);
                self.read.set(newest);
            }
            self.newest.set(newest);
        }
        if at_bottom {
            self.read.set(newest);
            self.keep_read(chat.store(), newest);
            let theirs = messages.iter().rev().find(|m| !m.from_me && m.uid.is_some()).and_then(|m| m.uid.as_deref());
            if let Some(uid) = theirs.filter(|u| *u != self.seen_sent.borrow().as_str()) {
                chat.seen(uid);
                *self.seen_sent.borrow_mut() = uid.to_string();
            }
        }
        (at_bottom, newer(messages, self.read.get()))
    }

    /// Remembers how far the conversation was seen, for the count in the list of chats.
    fn keep_read(&self, store: Arc<dyn Store>, row: u64) {
        if self.kept.replace(row) != row {
            // Writing takes a moment: not on the window's thread. A lost count is not worth a message.
            background(move || store.commit(vec![crate::api::Change::SetMeta(READ_KEY.into(), Some(row.to_string()))]), |_| {});
        }
    }

    /// The end of the list; drawn only while it is on screen.
    fn sentinel(&self) -> View {
        let (bottom, frame) = (self.bottom.clone(), self.frame.get() + 1);
        canvas(move |_| bottom.set(frame)).height(1.0)
    }

    fn list(&self, sol: &Sol, status: &ChatStatus, loaded: &Loaded, actions: Rc<dyn BubbleActions>) -> View {
        let p = theme::now();
        let mut lines: Vec<View> = Vec::new();
        if loaded.messages.is_empty() {
            let paired = status.contact.is_some();
            let go = sol.clone();
            lines.push(col((
                title(if paired { "Say hi" } else { "Your private space" }).color(p.on_room).center(),
                text("Everything you send stays between your two devices.").color(p.room_muted).center(),
                (!paired).then(|| button("Pair").primary().on_click(move || go.go(Page::Pair))),
            ))
            .gap(12.0)
            .pad_xy(16.0, 48.0));
        } else if loaded.total > loaded.messages.len() {
            let limit = self.state.limit.clone();
            let offset = self.state.offset.clone();
            lines.push(button("Earlier messages").ghost().on_click(move || {
                limit.update(|n| *n += PAGE);
                offset.set(0.0);
            }));
        }
        let around = Around { name: &status.name, today: loaded.today, quotes: loaded.quotes.clone(), media: &self.media };
        // "At the bottom" means that one of the last three lines, or the end, is on screen.
        let near = loaded.rows.len().saturating_sub(3);
        for (i, r) in loaded.rows.iter().enumerate() {
            if i == near {
                lines.push(self.sentinel());
            }
            let view = chat_rows::view(sol, r, &around, actions.clone());
            lines.push(match r {
                Row::Bubble { message, .. } => view.key(message.row),
                _ => view,
            });
        }
        if status.typing && status.online {
            lines.push(typing_dots(sol));
        }
        lines.push(self.sentinel());
        // The lines are the scroll's own children: only those are left out when they are off screen,
        // which the two marks above need.
        // Room on the right for the scroll bar, so that it does not cover the bubbles.
        scroll(&self.state.offset, lines).gap(3.0).pad_xy(8.0, 6.0).grow()
    }

    fn composer(&self, sol: &Sol, status: &ChatStatus) -> View {
        let p = theme::now();
        if let Some(bar) = self.media.recording(sol) {
            return col(bar).pad_xy(12.0, 10.0);
        }
        let enabled = can_write(status);
        let hint = if enabled { "Say something" } else if status.contact.is_none() { "Pair first" } else { "Cannot send yet" };
        let draft = sol.draft.clone();
        let typed = draft.get();
        // The field has no "changed" handler: compare with the last drawing.
        if *self.typed.borrow() != typed {
            *self.typed.borrow_mut() = typed.clone();
            if let Ok(chat) = sol.chat() {
                chat.set_typing(!typed.trim().is_empty());
            }
        }
        let (s, state) = (sol.clone(), self.state.clone());
        let send = move || send_text(&s, &state);
        let enter = send.clone();
        let round = |path: &str, name: &str| {
            col(icon(path).size(22.0).color(p.muted))
                .center()
                .align(Align::Center)
                .width(36.0)
                .height(36.0)
                .radius(18.0)
                .alt(name)
                .tooltip(name)
                .disabled(!enabled)
        };
        // White on the violet of the flat look, and the accent on every other.
        let (disc, mark) = if p.flat && !p.dark { (p.surface, p.accent) } else { (p.accent, p.on_accent) };
        let big = |path: &str, name: &str| col(icon(path).size(22.0).color(mark)).center().align(Align::Center).width(48.0).height(48.0).radius(24.0).bg(disc).alt(name).tooltip(name).disabled(!enabled);
        let (media, s) = (self.media.clone(), sol.clone());
        let into = draft.clone();
        let mic = self.talk.microphone(sol, enabled, move || media.start_recording(&s), move |words| {
            into.update(|d| {
                if !d.is_empty() && !d.ends_with(char::is_whitespace) {
                    d.push(' ');
                }
                d.push_str(&words);
            })
        });
        let panel = self.state.panel.clone();
        let open = |which: Panel| {
            let panel = panel.clone();
            move || panel.set(if panel.get() == which { Panel::Closed } else { which })
        };
        let emoji = round(icons::SMILE, "Emoji").on_click(open(Panel::Emoji));
        let last = if typed.trim().is_empty() {
            big(icons::PLUS, "More").on_click(open(Panel::More))
        } else {
            big(icons::SEND, "Send").on_click(send)
        };
        let split = col(()).width(1.0).height(22.0).bg(p.line);
        if let Some(orb) = self.talk.orb(sol) {
            // The same row with the same microphone, so that the finger on it is still felt.
            let held = stack((orb, row((mic, spacer())).pad_xy(6.0, 0.0).height(48.0)));
            return col((row((held.grow(), last)).gap(8.0), None::<View>)).gap(8.0).pad_xy(12.0, 10.0);
        }
        let field = row((mic, split, input(&draft, hint).ghost().on_submit(enter).disabled(!enabled).grow(), emoji)).gap(2.0).pad_xy(6.0, 0.0).height(48.0).radius(if p.flat { 24.0 } else { p.radius }).bg(if p.flat && p.dark { p.theirs } else { p.surface });
        let bar = row((field.grow(), last)).gap(8.0);
        let tray = |inside: View| col(inside).padding(12.0).radius(24.0).bg(p.surface);
        let shown = match self.state.panel.get() {
            _ if !enabled => None,
            Panel::Closed => None,
            Panel::Emoji => Some(tray(emoji_panel(&draft))),
            Panel::More => Some(tray(self.more_panel(sol))),
        };
        col((bar, shown)).gap(8.0).pad_xy(12.0, 10.0)
    }

    /// What "+" opens.
    fn more_panel(&self, sol: &Sol) -> View {
        let p = theme::now();
        let choice = |path: &str, name: &str| {
            col((kit::tile(path, p.line, 52.0), text(name).size(12.0).color(p.muted).center())).gap(4.0).align(Align::Center)
        };
        let close = |panel: &Signal<Panel>| panel.set(Panel::Closed);
        let (media, s, panel) = (self.media.clone(), sol.clone(), self.state.panel.clone());
        let photo = choice(icons::PHOTO, "Photo").on_click(move || {
            close(&panel);
            media.add_photo(&s);
        });
        let (s, state) = (sol.clone(), self.state.clone());
        let buzz = choice(icons::PAW, "Nudge").on_click(move || {
            close(&state.panel);
            nudge(&s, &state);
        });
        let (s, panel) = (sol.clone(), self.state.panel.clone());
        let call = choice(icons::CALL, "Call").on_click(move || {
            close(&panel);
            start_call(&s);
        });
        let (s, panel) = (sol.clone(), self.state.panel.clone());
        let vanishing = choice(icons::CLOCK, "Vanish").on_click(move || {
            close(&panel);
            s.go(Page::Vanish);
        });
        grid(4, (photo, buzz, call, vanishing)).gap(8.0).pad_xy(0.0, 6.0)
    }

    fn reply_bar(&self, status: &ChatStatus) -> Option<View> {
        let quoted = self.state.reply.get()?;
        let who = if quoted.from_me { "Replying to yourself".into() } else { format!("Replying to {}", status.name) };
        let reply = self.state.reply.clone();
        Some(card(row((
            col((text(who).size(13.0).bold(), text(format::preview(&quoted)).size(13.0).muted())).gap(2.0).grow(),
            button("Cancel").ghost().on_click(move || reply.set(None)),
        ))))
    }

    fn dialogs(&self, sol: &Sol) -> Vec<View> {
        let mut out = Vec::new();
        if self.state.renaming.get() {
            let (renaming, name) = (self.state.renaming.clone(), self.state.name.clone());
            let sol = sol.clone();
            let save = move || {
                let Some(new) = clean_name(&name.get()) else { return };
                renaming.set(false);
                if let Err(e) = sol.store().and_then(|s| s.commit(vec![crate::api::Change::SetMeta(crate::api::meta::CONTACT_NAME.into(), Some(new))])) {
                    toast(e.to_string());
                }
            };
            let close = self.state.renaming.clone();
            let enter = save.clone();
            out.push(dialog(&self.state.renaming, (
                heading("Contact name"),
                text("What you call them on this device. Only you see it."),
                input(&self.state.name, "Their name").on_submit(enter),
                row((
                    button("Cancel").ghost().on_click(move || close.set(false)),
                    spacer(),
                    button("Save").primary().disabled(clean_name(&self.state.name.get()).is_none()).on_click(save),
                )),
            )));
        }
        if let Some(m) = self.state.quoted.get().filter(|_| self.state.quoted_open.get()) {
            let close = self.state.quoted_open.clone();
            let body = if m.kind == MessageKind::Text { m.body.clone() } else { format::preview(&m) };
            out.push(dialog(&self.state.quoted_open, (
                label(format!("{} {}", format::day_name(day_of(m.sent_at), day_of(sol.parts.clock.now())), format::time(m.sent_at))).muted(),
                text(body),
                button("Close").primary().on_click(move || close.set(false)),
            )));
        }
        out
    }

    /// The strip in which words of new messages have their short moment, one after the other.
    fn moment(&self, sol: &Sol, messages: &[Message]) -> Option<View> {
        let up = sol.parts.clock.uptime();
        let found = new_moments(messages, self.known.borrow().as_ref(), sol.parts.clock.now());
        self.known.borrow_mut().get_or_insert_with(HashSet::new).extend(messages.iter().map(|m| m.row));
        for (uid, m) in found {
            if !sol.parts.device.calm() && PLAYED.with(|p| p.borrow_mut().insert(uid)) && self.moments.borrow_mut().add(m) {
                self.playing.set(Some((m, up)));
            }
        }
        let (mut now, mut since) = self.playing.get()?;
        if up - since >= i64::from(now.ms()) {
            let Some(next) = self.moments.borrow_mut().next() else {
                self.playing.set(None);
                return None;
            };
            (now, since) = (next, up);
            self.playing.set(Some((now, since)));
        }
        self.ticker.after(40);
        let t = (up - since) as f32 / now.ms() as f32;
        Some(burst(now, t))
    }

    /// The chat, or a room that lies over it, is being drawn.
    pub fn on_screen(&self, sol: &Sol) {
        if let Ok(chat) = sol.chat() {
            self.presence.shown(&chat);
        }
    }

    pub fn view(&self, sol: &Sol) -> View {
        let chat = match sol.chat() {
            Ok(c) => c,
            Err(e) => return crate::ui::coming("Chat", &e.to_string()),
        };
        let store = chat.store();
        self.presence.shown(&chat);
        let status = chat.status();
        let loaded = match self.loaded(&*store, day_of(sol.parts.clock.now())) {
            Ok(l) => l,
            Err(e) => return crate::ui::coming("Chat", &e.to_string()),
        };
        // Whether the end is on screen is known only after drawing: once the list moved, draw once more.
        let stands = self.state.offset.get();
        if stands != self.stood.replace(stands) {
            self.ticker.after(30);
        }
        let (at_bottom, unseen) = self.follow(&chat, &loaded.messages);
        let actions: Rc<dyn BubbleActions> = Rc::new(Actions { sol: sol.clone(), state: self.state.clone() });
        let list = self.list(sol, &status, &loaded, actions);
        let jump = (!at_bottom && !loaded.messages.is_empty()).then(|| {
            let offset = self.state.offset.clone();
            let words = if unseen == 0 { "Newest messages".to_string() } else { format!("Newest messages ({unseen})") };
            col(button(words).on_click(move || offset.set(1e9))).align(Align::End)
        });
        let moment = self.moment(sol, &loaded.messages);
        let composer = self.composer(sol, &status);
        // Built after the lines: drawing them is what noticed the end of the list.
        self.frame.set(self.frame.get() + 1);
        let banners = self.banners(sol, &status, &loaded);
        let banners = (!banners.is_empty()).then(|| col(banners).gap(6.0).pad_xy(10.0, 0.0));
        let p = theme::now();
        let inside = col((
            banners,
            list,
            jump.map(|j| j.pad_xy(10.0, 0.0)),
            moment,
            self.reply_bar(&status).map(|r| col(r).pad_xy(10.0, 0.0)),
            composer,
            self.media.over(sol),
            self.dialogs(sol),
        ))
        .gap(6.0)
        .bg(p.room)
        .radius(0.0)
        .to_edges()
        .grow();
        let page = col((self.header(sol, &status), inside))
        .gap(0.0)
        .max_width(720.0);
        // Under the tabs only a few kinds of view are held to the window's height, `pages` among them.
        // Without it the whole column would grow past the screen and take the field with it.
        pages(&self.only, page).grow()
    }
}

fn send_text(sol: &Sol, state: &State) {
    let words = sol.draft.get().trim().to_string();
    if words.is_empty() {
        return;
    }
    let Ok(chat) = sol.chat() else { return };
    let reply_to = state.reply.get().and_then(|m| m.uid);
    match chat.send(&words, reply_to) {
        Ok(_) => {
            sol.draft.set(String::new());
            state.reply.set(None);
            chat.set_typing(false);
            state.offset.set(1e9);
        }
        Err(e) => toast(e.to_string()),
    }
}

/// A short "thinking of you" buzz on their device; many taps send one.
fn nudge(sol: &Sol, state: &State) {
    let now = sol.parts.clock.uptime();
    if state.last_touch.get().is_some_and(|last| now - last <= TOUCH_GAP) {
        return;
    }
    match sol.chat().and_then(|c| c.share(kinds::TOUCH, serde_json::json!({}))) {
        Ok(_) => {
            state.last_touch.set(Some(now));
            toast("Nudge sent");
        }
        Err(e) => toast(e.to_string()),
    }
}

fn start_call(sol: &Sol) {
    let audio = sol.parts.audio.clone();
    if audio.permit() == crate::api::Permit::Ask {
        audio.ask(Box::new(|_| ()));
        return toast("Allow the microphone, then call again.");
    }
    if let Err(e) = sol.session.calls().and_then(|c| c.start()) {
        toast(e.to_string());
    }
}

/// Bits that rise through a strip with the moment's words in the middle. `t`: 0 to 1.
fn burst(m: Moment, t: f32) -> View {
    let words = moment_words(m);
    canvas(move |c| {
        let p = theme::now();
        let colours = [p.accent, p.good, p.warn, p.danger];
        for i in 0..28u32 {
            let spread = |k: u32| (i.wrapping_mul(k) % 101) as f32 / 101.0;
            let rise = (t * (1.0 + spread(37)) + spread(53)).fract();
            let x = spread(61) * c.width + (rise * 9.0 + i as f32).sin() * 6.0;
            c.circle(x, c.height * (1.0 - rise), 1.5 + spread(29) * 2.5, colours[i as usize % colours.len()]);
        }
        c.text(c.width / 2.0 - words.len() as f32 * 4.0, c.height / 2.0 - 10.0, 16.0, p.text, words);
    })
    .height(44.0)
}

/// Three dots that bob while the contact types.
fn typing_dots(sol: &Sol) -> View {
    let p = theme::now();
    let t = if sol.parts.device.calm() { 0 } else { sol.parts.clock.uptime() };
    let dots = canvas(move |c| {
        for i in 0..3 {
            let phase = (t as f32 / 800.0 - i as f32 * 0.175) * std::f32::consts::TAU;
            let up = if t == 0 { 0.0 } else { (1.0 - phase.cos()) * 3.0 };
            c.circle(8.0 + i as f32 * 15.0, c.height / 2.0 + 3.0 - up, 4.5, p.on_theirs);
        }
    });
    chat_rows::side(false, (!p.flat).then_some(p.theirs), col(col(dots.width(48.0).height(20.0)).pad_xy(12.0, 8.0).radius(p.radius).bg(p.theirs).width(72.0)).align(Align::Start))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::{self, MemoryChat, MemoryStore};
    use crate::api::{new_uid, Change, Contact};

    fn chat() -> (MemoryChat, Arc<fakes::ManualClock>) {
        let clock = Arc::new(fakes::ManualClock::new(1_767_225_600_000));
        (MemoryChat::with_contact(Arc::new(MemoryStore::default()), clock.clone(), "Ann"), clock)
    }

    #[test]
    fn the_banner_and_the_field_follow_the_contact() {
        let (chat, _) = chat();
        let mut s = chat.status();
        assert!(banner(&s).is_none() && can_write(&s));
        let contact: Contact = s.contact.clone().unwrap();
        s.contact = Some(Contact { verified: false, ..contact.clone() });
        assert_eq!(banner(&s).unwrap().1, Some("Compare"));
        assert!(!can_write(&s));
        s.contact = Some(Contact { key_changed: true, ..contact });
        assert!(banner(&s).unwrap().0.contains("security key changed") && !can_write(&s));
        s.contact = None;
        assert_eq!(banner(&s).unwrap().1, Some("Pair"));
        let (other, _) = self::chat();
        let mut s = other.status();
        s.blocked = Some(Fault::Missing("No."));
        assert!(!can_write(&s));
    }

    #[test]
    fn a_long_name_keeps_the_sos_banner_readable() {
        assert_eq!(sos_banner("Ann"), "Ann sent an SOS. See where");
        assert!(sos_banner("Alexandra Venkataraghavan-Montgomery the Third").chars().count() <= 37);
    }

    #[test]
    fn an_sos_of_theirs_shows_for_an_hour() {
        let theirs = Message { kind: MessageKind::Sos, ..Message::theirs(new_uid(), 1000, "SOS") };
        assert!(sos_from_them(std::slice::from_ref(&theirs), 1000 + SOS_SHOWN - 1));
        assert!(!sos_from_them(std::slice::from_ref(&theirs), 1000 + SOS_SHOWN));
        assert!(!sos_from_them(&[Message { from_me: true, ..theirs }], 1000));
    }

    #[test]
    fn a_load_has_rows_quotes_and_older_pages() {
        let (chat, clock) = chat();
        let first = chat.hear("one");
        clock.pass(1000);
        let second = chat.send("two", Some(first.clone())).unwrap();
        let store = chat.store();
        let today = day_of(crate::api::Clock::now(clock.as_ref()));
        let l = load(&*store, PAGE, today).unwrap();
        assert_eq!((l.messages.len(), l.total, l.rows.len()), (2, 2, 3));
        assert_eq!(l.quotes[&first].body, "one");
        assert_eq!(load(&*store, 1, today).unwrap().messages[0].uid.as_deref(), Some(second.as_str()));
        assert_eq!(newer(&l.messages, l.messages[0].row), 0);
        let third = Message { row: 9, ..Message::theirs(new_uid(), 0, "x") };
        assert_eq!(newer(&[l.messages[0].clone(), third], l.messages[0].row), 1);
        store.commit(vec![Change::SetMeta("k".into(), Some("v".into()))]).unwrap();
        assert_ne!(store.version(), l.version);
    }

    fn page(name: &str) -> (Sol, ChatPage, std::path::PathBuf) {
        let dir = crate::files::test_folder(name);
        let sol = Sol::new(fakes::parts(dir.clone()));
        sol.session.create("seven quiet green lamps").unwrap();
        let page = ChatPage::new(&sol);
        (sol, page, dir)
    }

    #[test]
    fn words_of_new_fresh_messages_set_off_moments() {
        let now = 100 * MOMENT_FRESH;
        let theirs = |row, at, body: &str| Message { row, ..Message::theirs(new_uid(), at, body) };
        let mine = Message { row: 2, ..Message::mine(new_uid(), now, "thanks") };
        let all = [theirs(1, now, "good night"), mine, theirs(3, now, "haha"), theirs(4, now - MOMENT_FRESH, "congrats")];
        let what = |known: Option<&HashSet<u64>>| new_moments(&all, known, now).into_iter().map(|f| f.1).collect::<Vec<_>>();
        assert_eq!(what(None), [Moment::Laugh]);
        assert_eq!(what(Some(&HashSet::from([1, 3]))), [Moment::Thanks]);
        assert_eq!(what(Some(&HashSet::from([1, 2, 3, 4]))), []);
        let sos = Message { row: 5, kind: MessageKind::Sos, ..Message::theirs(new_uid(), now - 1000, "SOS") };
        assert!(new_moments(&[theirs(1, now, "haha"), sos], None, now).is_empty());
    }

    #[test]
    fn two_quick_taps_give_a_heart_and_a_third_does_not() {
        let (sol, page, dir) = page("ui-chat-taps");
        let chat = sol.chat().unwrap();
        // Nobody is paired, so sharing is refused; the taps are still counted.
        let m = Message::theirs(new_uid(), 1, "hi");
        let actions = Actions { sol: sol.clone(), state: page.state.clone() };
        actions.tap(&m, false);
        assert_eq!(page.state.last_tap.borrow().0, m.uid.clone().unwrap());
        actions.tap(&m, false);
        assert_eq!(page.state.last_tap.borrow().0, "");
        assert!(chat.store().shared(kinds::REACTION).unwrap().is_empty());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn a_refused_send_keeps_the_text_and_a_reply() {
        let (sol, page, dir) = page("ui-chat-send");
        sol.draft.set("  hello  ".into());
        page.state.reply.set(Some(Message::theirs(new_uid(), 1, "q")));
        send_text(&sol, &page.state);
        assert_eq!(sol.draft.get(), "  hello  ");
        assert!(page.state.reply.get().is_some());
        nudge(&sol, &page.state);
        assert_eq!(page.state.last_touch.get(), None);
        let _ = std::fs::remove_dir_all(dir);
    }

    /// Draws a page without a window, so that a mistake in the layout or a panic shows.
    fn drawn(view: impl FnMut() -> View) -> usize {
        App::new("t").size(360.0, 640.0).render(view, 1.0).0.len()
    }

    #[test]
    fn the_pages_draw() {
        let (sol, page, dir) = page("ui-chat-draw");
        assert_eq!(drawn(|| page.view(&sol)), 360 * 640);
        let chat = sol.chat().unwrap();
        let store = chat.store();
        let voice = crate::api::Attachment { uid: "v".into(), kind: MessageKind::Voice, ms: 1000, width: 0, height: 0, wave: "0f".repeat(20), data: vec![0, 1, 7] };
        store.commit(vec![
            Change::AddMessage(Message::theirs(new_uid(), 1, "*bold*\n".repeat(40))),
            Change::AddMessage(Message { kind: MessageKind::Voice, ..Message::mine("v".into(), 2, "Voice message") }),
            Change::AddMessage(Message { kind: MessageKind::Photo, media_missing: true, ..Message::theirs(new_uid(), 3, "Photo") }),
            Change::PutAttachment(voice),
        ])
        .unwrap();
        assert_eq!(drawn(|| page.view(&sol)), 360 * 640);
        let vanishing = crate::ui::vanish::VanishPage::new(&sol);
        assert_eq!(drawn(|| vanishing.view(&sol)), 360 * 640);
        let _ = std::fs::remove_dir_all(dir);
    }
}
