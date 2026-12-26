//! Messages that are only in memory and turn to dust after they were read.

use std::cell::{Cell, RefCell};
use std::collections::{HashMap, HashSet};
use std::rc::Rc;
use std::sync::Arc;

use min_ui::prelude::*;

use crate::ui::signal::Signal;

use crate::api::{Frame, Millis, Uid, VanishMessage, VanishState, VANISH_CHOICES};
use crate::media::photo;
use crate::theme;
use crate::ui::media::{Shoot, Ticker};
use crate::ui::kit::{self, icons};
use crate::ui::Sol;

/// The last moments of a message: it crumbles into dust.
const DUST_MS: i64 = 900;
/// On screen this long, it counts as read.
const READ_MS: i64 = 500;

/// "10 s", "1 min", "5 min", "1 h".
pub fn choice_name(seconds: u32) -> String {
    match seconds {
        0..=59 => format!("{seconds} s"),
        60..=3599 => format!("{} min", seconds / 60),
        _ => format!("{} h", seconds / 3600),
    }
}

/// Share of the time that is left, and what stands in the ring.
pub fn countdown(goes_at: i64, seconds: u32, up: i64) -> (f32, String) {
    let left = ((goes_at - up) as f32 / (seconds.max(1) as f32 * 1000.0)).clamp(0.0, 1.0);
    let s = (left * seconds as f32).ceil() as u32;
    (left, if s >= 60 { format!("{}m", s.div_ceil(60)) } else { s.to_string() })
}

/// When a message was first and last drawn, by uptime. A gap starts it anew.
#[derive(Debug, Default, Clone, Copy)]
struct Seen {
    first: i64,
    last: i64,
}

fn draw(seen: &mut HashMap<Uid, Seen>, id: &str, up: i64) {
    let s = seen.entry(id.to_string()).or_insert(Seen { first: up, last: up });
    if up - s.last > 1000 {
        s.first = up;
    }
    s.last = up;
}

/// Read: drawn for half a second and still on screen.
fn read(seen: &HashMap<Uid, Seen>, id: &str, up: i64) -> bool {
    seen.get(id).is_some_and(|s| up - s.first >= READ_MS && up - s.last < 400)
}

/// Unread messages of theirs, and how many wait: for the banner in the chat.
pub fn waiting(messages: &[VanishMessage]) -> usize {
    messages.iter().filter(|m| !m.from_me && m.goes_at.is_none()).count()
}

struct Photos {
    images: RefCell<HashMap<Uid, Image>>,
    loading: RefCell<HashSet<Uid>>,
    loaded: Signal<u32>,
}

pub struct VanishPage {
    offset: Signal<f32>,
    draft: Signal<String>,
    choice: Signal<usize>,
    camera: Shoot,
    viewing: Signal<Option<Uid>>,
    viewer: Signal<bool>,
    photos: Rc<Photos>,
    seen: Rc<RefCell<HashMap<Uid, Seen>>>,
    newest: RefCell<Option<Uid>>,
    ticker: Ticker,
    frames: Cell<u64>,
}

impl VanishPage {
    pub fn new(_sol: &Sol) -> Self {
        VanishPage {
            offset: Signal::new(1e9),
            draft: Signal::new(String::new()),
            choice: Signal::new(1),
            camera: Shoot::new(),
            viewing: Signal::new(None),
            viewer: Signal::new(false),
            photos: Rc::new(Photos { images: RefCell::default(), loading: RefCell::default(), loaded: Signal::new(0) }),
            seen: Rc::default(),
            newest: RefCell::new(None),
            ticker: Ticker::new(),
            frames: Cell::new(0),
        }
    }

    fn seconds(&self) -> u32 {
        VANISH_CHOICES[self.choice.get().min(VANISH_CHOICES.len() - 1)]
    }

    /// The photo, opened off the window's thread and kept only while its message lives.
    fn image(&self, m: &VanishMessage) -> Option<Image> {
        if let Some(i) = self.photos.images.borrow().get(&m.id) {
            return Some(i.clone());
        }
        let file = m.photo.clone()?;
        if self.photos.loading.borrow_mut().insert(m.id.clone()) {
            let (photos, id) = (self.photos.clone(), m.id.clone());
            // A picture that cannot be read stays in `loading`, so it is not tried again and again.
            background(move || photo::open(&file).map(|f| photo::scaled(&f, 720)).ok(), move |frame: Option<Frame>| {
                if let Some(f) = frame {
                    photos.images.borrow_mut().insert(id, Image::from_rgba(f.width, f.height, f.rgba));
                    photos.loaded.update(|n| *n += 1);
                }
            });
        }
        None
    }

    fn bubble(&self, sol: &Sol, m: &VanishMessage) -> View {
        let p = theme::now();
        let (bg, ink) = if m.from_me { (p.accent, p.on_accent) } else { (p.surface, p.text) };
        let up = sol.parts.clock.uptime();
        let left_ms = m.goes_at.map(|at| at - up);
        let dusting = left_ms.is_some_and(|ms| ms < DUST_MS) && !sol.parts.device.calm();
        let inside = if dusting {
            let ms = left_ms.unwrap_or(0).max(0);
            let height = if m.photo.is_some() { 200.0 } else { 22.0 * (1 + m.body.chars().count() / 26) as f32 + 18.0 };
            dust(&m.id, 1.0 - ms as f32 / DUST_MS as f32, bg, p.text).width(220.0).height(height)
        } else if m.photo.is_some() {
            let shown = match self.image(m) {
                Some(img) => {
                    let (w, h) = img.size();
                    let width = 200.0f32.min(240.0 * w as f32 / h.max(1) as f32);
                    let (viewing, viewer, id) = (self.viewing.clone(), self.viewer.clone(), m.id.clone());
                    col(image(&img).width(width).radius(12.0).alt("Vanishing photo")).align(Align::Center).on_click(move || {
                        viewing.set(Some(id.clone()));
                        viewer.set(true);
                    })
                }
                None => col(spinner()).center().width(160.0).height(120.0),
            };
            col(shown).pad_xy(6.0, 6.0).radius(18.0).bg(bg)
        } else {
            col(text(m.body.clone()).size(16.0).color(ink)).pad_xy(14.0, 9.0).radius(18.0).bg(bg)
        };
        let ring = match m.goes_at {
            Some(at) => {
                let (left, words) = countdown(at, m.seconds, up);
                Some(ring(left, words, at - up <= 5000).width(34.0).height(34.0))
            }
            None if m.from_me => Some(label(if m.state == VanishState::Waiting { "waiting" } else { "not read yet" }).muted()),
            None => {
                // A mark that is only drawn when it is on screen: that is how reading is noticed.
                let (seen, id, clock) = (self.seen.clone(), m.id.clone(), sol.parts.clock.clone());
                Some(canvas(move |c| {
                    draw(&mut seen.borrow_mut(), &id, clock.uptime());
                    c.circle(c.width / 2.0, c.height / 2.0, 3.0, theme::now().text);
                })
                .width(10.0)
                .height(20.0))
            }
        };
        let mine = m.from_me;
        let content = col((inside, ring)).gap(2.0).align(if mine { Align::End } else { Align::Start });
        let ground = if mine { theme::now().mine } else { theme::now().theirs };
        crate::ui::chat_rows::side(mine, Some(ground), content).key(&m.id)
    }

    pub fn view(&self, sol: &Sol) -> View {
        let p = theme::now();
        let chat = match sol.chat() {
            Ok(c) => c,
            Err(e) => return crate::ui::coming("Vanishing messages", &e.to_string()),
        };
        let status = chat.status();
        let up = sol.parts.clock.uptime();
        let mut messages = chat.vanishing();
        // What was drawn for long enough is read; then its time starts on both devices.
        let due: Vec<Uid> = messages.iter().filter(|m| !m.from_me && m.goes_at.is_none() && read(&self.seen.borrow(), &m.id, up)).map(|m| m.id.clone()).collect();
        if !due.is_empty() {
            due.iter().for_each(|id| chat.vanish_read(id));
            messages = chat.vanishing();
        }
        messages.retain(|m| m.goes_at.is_none_or(|at| at > up));
        let alive = |id: &str| messages.iter().any(|m| m.id == id);
        // Nothing of a message that is gone stays here.
        self.photos.images.borrow_mut().retain(|id, _| alive(id));
        self.photos.loading.borrow_mut().retain(|id| alive(id));
        self.seen.borrow_mut().retain(|id, _| alive(id));

        let newest = messages.last().map(|m| m.id.clone());
        if *self.newest.borrow() != newest {
            *self.newest.borrow_mut() = newest;
            self.offset.set(1e9);
        }
        self.frames.set(self.frames.get() + 1);
        // How soon something here changes by itself.
        let dust_near = messages.iter().any(|m| m.goes_at.is_some_and(|at| at - up < DUST_MS + 100));
        if dust_near {
            self.ticker.after(33);
        } else if messages.iter().any(|m| m.goes_at.is_some() || !m.from_me) {
            self.ticker.after(100);
        }

        let able = status.can_vanish && status.blocked.is_none();
        let name = &status.name;
        let note = match &status.blocked {
            Some(why) => why.to_string(),
            None if !status.can_vanish => format!("{name}'s app can't do this yet. It needs this version, and to have been online once since."),
            None => format!("Never saved: not on this device, not on {name}'s. Your pet can't read it."),
        };
        let back = sol.clone();
        let head = row((crate::ui::ring(icons::BACK, "Back", move || back.back()), heading("Vanishing messages"))).gap(12.0);
        let list = if messages.is_empty() {
            vec![col(text(format!("Say something.\nIt's gone {} after it's read.", choice_name(self.seconds()))).muted().center()).pad_xy(0.0, 60.0)]
        } else {
            messages.iter().map(|m| self.bubble(sol, m)).collect()
        };
        let secs = self.seconds();
        let (draft, chat_send) = (self.draft.clone(), chat.clone());
        let send = move || {
            let words = draft.get().trim().to_string();
            if !able || words.is_empty() {
                return;
            }
            match chat_send.send_vanish(&words, None, secs) {
                Ok(()) => draft.set(String::new()),
                Err(e) => toast(format!("Couldn't send that. {e}")),
            }
        };
        let (camera, sol_camera) = (self.camera.clone(), sol.clone());
        let enter = send.clone();
        let field = row((
            col(icon(icons::PHOTO).size(20.0).color(p.muted)).center().align(Align::Center).width(40.0).height(44.0).alt("Photo").tooltip("Photo").disabled(!able).on_click(move || camera.start(&sol_camera)),
            input(&self.draft, "Say it, then it's gone").ghost().on_submit(enter).disabled(!able).grow(),
        ))
        .gap(2.0)
        .pad_xy(6.0, 0.0)
        .height(48.0)
        .radius(if p.flat { 24.0 } else { p.radius })
        .bg(p.surface);
        let send = col(icon(icons::SEND).size(22.0).color(p.on_accent)).center().align(Align::Center).width(48.0).height(48.0).radius(24.0).bg(p.accent).alt("Send").tooltip("Send").disabled(!able || self.draft.get().trim().is_empty()).on_click(send);
        let composer = row((field.grow(), send)).gap(8.0);

        let chat_photo = chat.clone();
        let shoot = self.camera.view(sol, Rc::new(move |frame: Frame| {
            let chat = chat_photo.clone();
            background(move || photo::prepare(&frame), move |ready| match ready.and_then(|r| chat.send_vanish("", Some((r.file, r.width, r.height)), secs)) {
                Ok(()) => {}
                Err(e) => toast(format!("Couldn't send that. {e}")),
            });
        }));
        // Gone while you look at it: the viewer closes too.
        let open = self.viewing.get().filter(|_| self.viewer.get());
        let viewer = open.and_then(|id| messages.iter().find(|m| m.id == id && m.photo.is_some())).and_then(|m| self.image(m)).map(|img| {
            let close = self.viewer.clone();
            dialog(&self.viewer, (button("Close").ghost().on_click(move || close.set(false)), col(image(&img).width(280.0).alt("Vanishing photo")).align(Align::Center)))
        });
        if viewer.is_none() && self.viewer.get() {
            self.viewer.set(false);
            self.viewing.set(None);
        }

        col((
            head,
            text(note).size(13.0).color(if able { p.muted } else { p.warn }),
            tabs(&self.choice, VANISH_CHOICES.map(choice_name)),
            // Lines off screen are not drawn, so a message there is not counted as read.
            scroll(&self.offset, list).gap(10.0).grow(),
            composer,
            shoot,
            viewer,
        ))
        .gap(10.0)
        .padding(14.0)
        .max_width(640.0)
        .grow()
    }
}

/// The time left, as a ring that closes.
fn ring(left: f32, words: String, soon: bool) -> View {
    canvas(move |c| {
        let p = theme::now();
        let (x, y, r) = (c.width / 2.0, c.height / 2.0, c.width.min(c.height) / 2.0 - 2.0);
        let arc = |share: f32| -> Vec<(f32, f32)> {
            let steps = (share * 40.0).ceil() as usize;
            (0..=steps).map(|i| {
                let a = (i as f32 / steps.max(1) as f32) * share * std::f32::consts::TAU - std::f32::consts::FRAC_PI_2;
                (x + r * a.cos(), y + r * a.sin())
            }).collect()
        };
        c.polyline(&arc(1.0), 2.4, p.line);
        if left > 0.0 {
            c.polyline(&arc(left), 2.4, if soon { p.danger } else { p.text });
        }
        c.text(x - words.len() as f32 * 3.2, y - 7.5, 11.0, p.text, words.clone());
    })
}

/// Grains that drift off, up and to the side, the right edge first. `t`: 0 to 1.
fn dust(id: &str, t: f32, one: Color, other: Color) -> View {
    let seed = id.bytes().fold(Millis::from(17), |h, b| h.wrapping_mul(31).wrapping_add(Millis::from(b))) as u64;
    let text = Arc::new((one, other));
    canvas(move |c| {
        let mut s = seed | 1;
        let mut next = move || {
            s ^= s << 13;
            s ^= s >> 7;
            s ^= s << 17;
            (s % 1000) as f32 / 1000.0
        };
        for i in 0..110 {
            let (x, y, far, size, phase) = (next(), next(), 20.0 + next() * 60.0, 1.2 + next() * 2.4, next() * 6.28);
            let own = ((t - (1.0 - x) * 0.35) / 0.65).clamp(0.0, 1.0);
            if own >= 1.0 {
                continue;
            }
            let colour = if i % 3 == 0 { text.1 } else { text.0 };
            let at = (x * c.width + far * own + (phase + own * 6.0).sin() * 6.0 * own, y * c.height - far * own * own);
            c.circle(at.0, at.1, size * (1.0 - own * 0.6), Color { a: ((1.0 - own) * 255.0) as u8, ..colour });
        }
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn times_have_names() {
        assert_eq!(VANISH_CHOICES.map(choice_name), ["10 s", "1 min", "5 min", "1 h"]);
    }

    #[test]
    fn the_ring_closes() {
        assert_eq!(countdown(10_000, 10, 0), (1.0, "10".into()));
        assert_eq!(countdown(10_000, 10, 9_500), (0.05, "1".into()));
        assert_eq!(countdown(10_000, 10, 20_000), (0.0, "0".into()));
        assert_eq!(countdown(300_000, 300, 0).1, "5m");
        assert_eq!(countdown(60_000, 60, 0).1, "1m");
        assert_eq!(countdown(3_600_000, 3600, 1).1, "60m");
    }

    #[test]
    fn read_only_after_half_a_second_on_screen() {
        let mut seen = HashMap::new();
        draw(&mut seen, "a", 1000);
        assert!(!read(&seen, "a", 1000) && !read(&seen, "b", 9000));
        draw(&mut seen, "a", 1300);
        assert!(!read(&seen, "a", 1300));
        draw(&mut seen, "a", 1500);
        assert!(read(&seen, "a", 1500));
        assert!(!read(&seen, "a", 3000), "no longer on screen");
        // Away and back: the half second starts again.
        draw(&mut seen, "a", 9000);
        assert!(!read(&seen, "a", 9000));
    }

    #[test]
    fn only_their_unread_ones_wait() {
        let m = |from_me, goes_at| VanishMessage { id: "x".into(), sent_at: 0, from_me, body: String::new(), photo: None, width: 0, height: 0, seconds: 10, state: VanishState::Delivered, goes_at };
        assert_eq!(waiting(&[m(false, None), m(false, Some(1)), m(true, None)]), 1);
    }
}
