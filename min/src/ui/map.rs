//! The map: both people's places while they are shared, with the buttons and the round SOS lying on
//! it, and below it a sheet to share for a set time.

use std::cell::{Cell, RefCell};
use std::rc::{Rc, Weak};
use std::time::{Duration, Instant};

use min_ui::prelude::*;

use crate::ui::signal::Signal;
use min_ui::{Canvas, Image};

use crate::api::{Fix, LinkState, Millis, MessageKind, Permit, Place, Stop, Store};
use crate::map::geo::{self, MapView};
use crate::map::share::{self, CHOICES};
use crate::map::tiles::{Tiles, CREDIT};
use crate::map::ink;
use crate::theme::{self, Look, Mode, Palette};
use crate::ui::kit::icons;
use crate::ui::sos::Sos;
use crate::ui::{Page, Sol};

/// How high the sheet below the map is, closed and open.
const SHEET: (f32, f32) = (200.0, 300.0);
/// The map picture is made this much finer than the screen's units: a tile then keeps its 256 pixels.
const FINE: f32 = 1.28;
const SOS_SHOWN_MS: Millis = 60 * 60_000;
const REDRAW: Duration = Duration::from_secs(15);
/// Left alone this long after a finger moved it, the map goes back to following.
const FOLLOW_AFTER: Duration = Duration::from_secs(15);
/// The map moves along when someone is this many metres away from where it last looked.
const MOVED: f64 = 30.0;
/// A place not older than this pulses.
const LIVE_MS: Millis = 2 * 60_000;

const MINUS: &str = "M4 11h16v2H4z";
const FIT: &str = "M3 3h6v2H5v4H3zM15 3h6v6h-2V5h-4zM3 15h2v4h4v2H3zM19 15h2v6h-6v-2h4z";
const TARGET: &str = "M12 8a4 4 0 1 0 0 8a4 4 0 0 0 0-8zM20.940 11A9 9 0 0 0 13 3.060V1h-2v2.060A9 9 0 0 0 3.060 11H1v2h2.060A9 9 0 0 0 11 20.940V23h2v-2.060A9 9 0 0 0 20.940 13H23v-2zM12 19a7 7 0 1 1 0-14a7 7 0 0 1 0 14z";
const MOON: &str = "M20 14.500A8.500 8.500 0 0 1 9.500 4A8.500 8.500 0 1 0 20 14.500z";
const UP: &str = "M5.400 15.400L4 14l8-8 8 8-1.400 1.400L12 8.800z";
const DOWN: &str = "M5.400 8.600L4 10l8 8 8-8-1.400-1.400L12 15.200z";

type Spot = Option<(f64, f64)>;

/// Whom the map follows.
#[derive(Clone, Copy, PartialEq, Debug)]
enum Focus {
    Both,
    Me,
    Them,
}

/// Where the map looks.
struct Shown {
    view: Cell<MapView>,
    size: Cell<(f32, f32)>,
    focus: Cell<Focus>,
    /// The places it was last moved to show.
    framed: Cell<Option<(Spot, Spot)>>,
    /// When a finger last moved it. It does not follow for a while then.
    touched: Cell<Option<Instant>>,
    /// The last point of a drag, and when.
    finger: Cell<Option<(f32, f32, Instant)>>,
    /// Redraws after a change of the above.
    changed: Signal<()>,
}

impl Shown {
    fn new() -> Self {
        Shown {
            view: Cell::new(MapView::new(20.59, 78.96, 4.0)),
            size: Cell::new((320.0, 380.0)),
            focus: Cell::new(Focus::Both),
            framed: Cell::new(None),
            touched: Cell::new(None),
            finger: Cell::new(None),
            changed: Signal::new(()),
        }
    }
    /// Moved by hand.
    fn go(&self, view: MapView) {
        if self.view.replace(view) != view {
            self.touched.set(Some(Instant::now()));
            self.changed.set(());
        }
    }
    /// A pause starts a new drag.
    fn drag(&self, x: f32, y: f32) {
        let now = Instant::now();
        if let Some((px, py, at)) = self.finger.replace(Some((x, y, now))) {
            if now - at < Duration::from_millis(150) {
                self.go(self.view.get().dragged(x - px, y - py));
            }
        }
    }
    fn zoom(&self, by: f64, x: f32, y: f32) {
        self.go(self.view.get().zoomed(by, x, y, self.size.get()));
    }
    /// Follows them from now on, wherever a finger had moved the map.
    fn follow(&self, whom: Focus) {
        self.focus.set(whom);
        self.touched.set(None);
        self.framed.set(None);
        self.changed.set(());
    }
    /// The map was moved by hand and has been left alone long enough.
    fn rested(&self, now: Instant) -> bool {
        self.touched.get().is_some_and(|t| now.saturating_duration_since(t) >= FOLLOW_AFTER)
    }
    /// Called with every redraw: moves the map along with the people on it.
    fn keep_up(&self, me: Spot, them: Spot, now: Instant) {
        let rested = self.rested(now);
        if (me.is_none() && them.is_none()) || (self.touched.get().is_some() && !rested) {
            return;
        }
        let far = |a: Spot, b: Spot| match (a, b) {
            (Some(a), Some(b)) => geo::distance(a, b) > MOVED,
            (a, b) => a.is_some() != b.is_some(),
        };
        if !rested && self.framed.get().is_some_and(|(m, t)| !far(m, me) && !far(t, them)) {
            return;
        }
        self.touched.set(None);
        self.framed.set(Some((me, them)));
        let one = |p: (f64, f64)| MapView::new(p.0, p.1, 16.0);
        self.view.set(match (self.focus.get(), me, them) {
            (Focus::Me, Some(p), _) | (Focus::Them, _, Some(p)) => one(p),
            (_, Some(a), Some(b)) => MapView::fit(a, b, self.size.get()),
            (_, Some(p), None) | (_, None, Some(p)) => one(p),
            (_, None, None) => return,
        });
    }
}

pub struct MapPage {
    offset: Signal<f32>,
    sos: Sos,
    shown: Rc<Shown>,
    tiles: RefCell<Option<Rc<Tiles>>>,
    /// The picture of the tiles, and what it was made for.
    picture: RefCell<Option<(PictureKey, Option<Image>)>>,
    arrived: Signal<()>,
    me: Signal<Option<Fix>>,
    watch: Rc<RefCell<Option<Stop>>>,
    /// Keeps the clock of this page going; dropped with it.
    alive: Rc<Cell<bool>>,
    /// The choice that runs, to light its button.
    picked: Signal<Option<i64>>,
    note: Signal<Option<String>>,
    /// The map is dark in a light look, or light in a dark one.
    flipped: Signal<bool>,
    /// The sheet is open.
    more: Signal<bool>,
}

type PictureKey = (MapView, (f32, f32), u64, Palette);

/// Copies the square piece (sx, sy, side) of `src` onto (x, y, size) of `dst`, stretched.
fn blit(dst: &mut [u8], dst_size: (usize, usize), src: &crate::api::Frame, piece: (u32, u32, u32), to: (i32, i32, i32)) {
    let (sx, sy, side) = piece;
    let (x, y, size) = to;
    if size <= 0 || side == 0 || sx + side > src.width || sy + side > src.height {
        return;
    }
    for row in y.max(0)..(y + size).min(dst_size.1 as i32) {
        let from_y = sy + ((row - y) as u32 * side) / size as u32;
        for col in x.max(0)..(x + size).min(dst_size.0 as i32) {
            let from_x = sx + ((col - x) as u32 * side) / size as u32;
            let s = ((from_y * src.width + from_x) * 4) as usize;
            let d = (row as usize * dst_size.0 + col as usize) * 4;
            dst[d..d + 4].copy_from_slice(&src.rgba[s..s + 4]);
        }
    }
}

/// The tiles in view as one picture, or `None` when not one of them is there. While a tile loads, a
/// piece of a coarser one (up to 4 levels up) stands in.
fn picture(tiles: &Tiles, view: MapView, size: (f32, f32), p: &Palette) -> Option<Image> {
    let (w, h) = ((size.0 * FINE).round() as usize, (size.1 * FINE).round() as usize);
    let land = ink::land(p);
    let mut out = [land.r, land.g, land.b, 255].repeat(w * h);
    let mut any = false;
    for (z, x, y, left, top, side) in view.tiles(size) {
        let at = |v: f32| (v * FINE).round() as i32;
        let to = (at(left), at(top), at(left + side) - at(left));
        if let Some(f) = tiles.get(z, x, y, p) {
            blit(&mut out, (w, h), &f, (0, 0, f.width.min(f.height)), to);
            any = true;
            continue;
        }
        for up in 1..=4u8.min(z) {
            if let Some(f) = tiles.peek(z - up, x >> up, y >> up) {
                let piece = f.width.min(f.height) >> up;
                let mask = (1 << up) - 1;
                blit(&mut out, (w, h), &f, ((x & mask) * piece, (y & mask) * piece, piece), to);
                any = true;
                break;
            }
        }
    }
    any.then(|| Image::from_rgba(w as u32, h as u32, out))
}

/// When their SOS of the last hour came, if one did.
fn their_sos(store: &dyn Store, now: Millis) -> Option<Millis> {
    let mut n = 50;
    loop {
        let messages = store.latest(n).ok()?;
        if let Some(m) = messages.iter().rev().find(|m| m.kind == MessageKind::Sos && !m.from_me) {
            return (now - m.sent_at < SOS_SHOWN_MS).then_some(m.sent_at);
        }
        // Further back only while what was read is all from the last hour.
        if messages.len() < n || messages.first().is_none_or(|m| now - m.sent_at >= SOS_SHOWN_MS) {
            return None;
        }
        n *= 4;
    }
}

fn ago(ms: Millis) -> String {
    match ms.max(0) / 1000 {
        s if s < 60 => "just now".into(),
        s if s < 3600 => format!("{} min ago", s / 60),
        s => format!("{} h ago", s / 3600),
    }
}

/// The time of day on this device, "14:05".
fn clock(at: Millis) -> String {
    chrono::DateTime::from_timestamp_millis(at).map_or_else(String::new, |t| t.with_timezone(&chrono::Local).format("%H:%M").to_string())
}

/// The colours of the map: those of the look, or its other half by day or night.
fn map_colours(look: Look, flipped: bool) -> Palette {
    if !flipped {
        return theme::palette(look);
    }
    theme::palette(Look { mode: if look.dark() { Mode::Light } else { Mode::Dark }, ..look })
}

/// The first letters of at most two words of a name.
fn initials(name: &str) -> String {
    let letters: String = name.split_whitespace().filter_map(|w| w.chars().find(|c| c.is_alphanumeric())).take(2).flat_map(char::to_uppercase).collect();
    if letters.is_empty() { "?".into() } else { letters }
}

/// Someone on the map.
struct Mark {
    at: (f64, f64),
    /// Metres; 0 when unknown.
    accuracy: f32,
    name: String,
    initials: String,
    fill: Color,
    ink: Color,
    /// The place is new: the marker pulses.
    live: bool,
}

/// A round marker with the name above it, a soft glow around it, and how exact the place is.
fn draw_mark(c: &mut Canvas, view: MapView, m: &Mark, p: &Palette) {
    let (x, y) = view.to_screen(m.at.0, m.at.1, (c.width, c.height));
    // Off the map nothing is drawn, and nothing has to move.
    if x < -80.0 || y < -80.0 || x > c.width + 80.0 || y > c.height + 80.0 {
        return;
    }
    let around = view.metres(m.accuracy).min(c.width.max(c.height));
    if around > 24.0 {
        c.opacity(0.12, |c| c.circle(x, y, around, m.fill));
    }
    if m.live {
        c.opacity(0.18, |c| c.circle(x, y, 38.0, m.fill));
        c.opacity(0.22, |c| c.circle(x, y, 29.0, m.fill));
        if !reduced_motion() {
            let t = (c.time() % 2.0) / 2.0;
            c.opacity((1.0 - t) * 0.4, |c| c.circle(x, y, 20.0 + t * 34.0, m.fill));
        }
    }
    c.circle(x, y, 21.0, m.fill);
    c.circle(x, y, 18.5, p.surface);
    c.circle(x, y, 16.5, m.fill);
    let size = 14.0;
    c.text(x - m.initials.chars().count() as f32 * size * 0.33, y - size * 0.66, size, m.ink, m.initials.clone());
    let width = m.name.chars().count() as f32 * 7.0 + 18.0;
    let left = (x - width / 2.0).clamp(4.0, (c.width - width - 4.0).max(4.0));
    c.rect(left, y - 49.0, width, 23.0, 11.5, p.surface);
    c.text(left + 9.0, y - 45.0, 12.0, p.text, m.name.clone());
}

fn draw_marks(c: &mut Canvas, view: MapView, marks: &[Mark], p: &Palette) {
    if let [a, b] = marks {
        let size = (c.width, c.height);
        let (a, b) = (view.to_screen(a.at.0, a.at.1, size), view.to_screen(b.at.0, b.at.1, size));
        let length = (b.0 - a.0).hypot(b.1 - a.1);
        if length >= 90.0 {
            let dots = ((length / 14.0) as u32).min(200);
            for i in 1..dots {
                let t = i as f32 / dots as f32;
                c.circle(a.0 + (b.0 - a.0) * t, a.1 + (b.1 - a.1) * t, 2.5, p.link);
            }
        }
    }
    marks.iter().for_each(|m| draw_mark(c, view, m, p));
}

/// A round button that lies on the map.
fn control(path: &str, name: &str, lit: bool, p: &Palette, act: impl Fn() + 'static) -> View {
    let (ground, ink, edge) = if lit { (p.accent, p.on_accent, p.accent) } else { (p.surface, p.text, p.surface.lerp(p.text, 0.25)) };
    let disc = canvas(move |c| {
        c.circle(22.0, 22.0, 22.0, edge);
        c.circle(22.0, 22.0, 21.0, ground);
    });
    let sign = col(icon(path).size(20.0).color(ink)).center().align(Align::Center).width(44.0).height(44.0);
    // The area that takes the tap lies on top.
    let area = col(()).width(44.0).height(44.0).radius(22.0).alt(name).tooltip(name).on_click(act);
    stack((disc.width(44.0).height(44.0), sign, area)).width(44.0).height(44.0)
}

/// Words that lie on the map.
fn chip(words: String, p: &Palette) -> View {
    col(text(words).size(13.0).medium().color(p.text)).pad_xy(13.0, 8.0).bg(p.surface).radius(17.0)
}

/// Someone in the sheet: their colour on the map, and since when the place is.
fn person(colour: Color, name: &str, about: String) -> View {
    let p = theme::now();
    row((col(()).width(12.0).height(12.0).radius(6.0).bg(colour), text(name.to_string()).medium().color(p.text).grow(), text(about).size(13.0).color(p.muted))).gap(10.0)
}

impl MapPage {
    pub fn new(sol: &Sol) -> Self {
        MapPage {
            offset: Signal::new(0.0),
            sos: Sos::new(sol),
            shown: Rc::new(Shown::new()),
            tiles: RefCell::new(None),
            picture: RefCell::new(None),
            arrived: Signal::new(()),
            me: Signal::new(None),
            watch: Rc::default(),
            alive: Rc::default(),
            picked: Signal::new(None),
            note: Signal::new(None),
            flipped: Signal::new(false),
            more: Signal::new(false),
        }
    }

    /// Watches this device's position while the map is the page shown, and redraws now and then for
    /// the ages of positions.
    fn keep_going(&self, sol: &Sol) {
        if sol.parts.location.permit() == Permit::Granted && self.watch.borrow().is_none() {
            let me = self.me.sender();
            *self.watch.borrow_mut() = sol.parts.location.watch(Duration::from_secs(5), 5.0, Box::new(move |f| me.send(Some(f)))).ok();
            if let Some(last) = sol.parts.location.last() {
                if self.me.get().is_none() {
                    self.me.set(Some(last));
                }
            }
        }
        if !self.alive.replace(true) {
            next(Rc::downgrade(&self.alive), Rc::downgrade(&self.watch), sol.clone(), Rc::downgrade(&self.shown), Instant::now());
        }
    }

    /// The streets with everyone on them.
    fn map(&self, sol: &Sol, marks: Vec<Mark>, p: Palette) -> View {
        let (view, size) = (self.shown.view.get(), self.shown.size.get());
        let made = self.tiles.borrow().clone();
        let tiles = made.or_else(|| {
            let ready = self.arrived.sender();
            let tiles = Rc::new(Tiles::new(sol.store().ok()?, sol.parts.transport.clone(), Box::new(move || ready.send(()))));
            *self.tiles.borrow_mut() = Some(tiles.clone());
            Some(tiles)
        });
        let image = tiles.and_then(|t| {
            let key = (view, size, t.came(), p);
            if let Some((k, image)) = &*self.picture.borrow() {
                if *k == key {
                    return image.clone();
                }
            }
            let image = picture(&t, view, size, &p);
            *self.picture.borrow_mut() = Some((key, image.clone()));
            image
        });
        let at = || self.shown.clone();
        let (draw, drag, up, pinch, wheel, double) = (at(), at(), at(), at(), at(), at());
        let streets = canvas(move |c| {
            // The size is only known here; a change draws the picture anew.
            if draw.size.replace((c.width, c.height)) != (c.width, c.height) {
                draw.framed.set(None);
                draw.changed.set(());
            }
            match &image {
                Some(i) => c.image(i, 0.0, 0.0, c.width, c.height),
                None => c.rect(0.0, 0.0, c.width, c.height, 0.0, ink::land(&p)),
            }
        })
        .alt("Map with both positions")
        .on_drag(move |x, y| drag.drag(x, y))
        .on_release(move |_, _| up.finger.set(None))
        .on_pinch(move |scale, x, y| pinch.zoom((scale as f64).log2(), x, y))
        .on_wheel(move |_, dy, x, y| wheel.zoom((-dy as f64 / 200.0).clamp(-1.0, 1.0), x, y))
        .on_double_tap(move |x, y| double.zoom(1.0, x, y));
        let people = canvas(move |c| {
            draw_marks(c, view, &marks, &p);
            c.rect(0.0, c.height - 16.0, CREDIT.chars().count() as f32 * 5.3 + 10.0, 16.0, 0.0, p.surface);
            c.text(5.0, c.height - 14.5, 10.0, p.muted, CREDIT);
        });
        stack((streets, people))
    }

    fn sharing(&self, sol: &Sol, name: &str) -> View {
        let p = theme::now();
        let can = sol.chat().is_ok_and(|c| {
            let s = c.status();
            s.blocked.is_none() && s.contact.is_some_and(|c| c.trusted().is_ok())
        });
        let permit = sol.parts.location.permit();
        let running = share::current().map(|s| s.until()).filter(|u| *u > sol.parts.clock.now());
        let (head, sub) = match running {
            Some(until) => (format!("{name} can see you"), format!("It stops by itself at {}", clock(until))),
            None if can => ("You are not sharing".into(), format!("Pick how long {name} can see you")),
            None => ("Not paired yet".into(), "Pair with your contact to share places".into()),
        };
        let choices = each(CHOICES, |(label, ms)| {
            let (sol, note, picked) = (sol.clone(), self.note.clone(), self.picked.clone());
            let b = button(label).disabled(!can || permit == Permit::Absent).on_click(move || start_sharing(&sol, ms, &note, &picked));
            if running.is_some() && self.picked.get() == Some(ms) { b.primary() } else { b }
        });
        let stop = running.map(|_| {
            let picked = self.picked.clone();
            button("Stop sharing").danger().on_click(move || {
                share::end();
                picked.set(None);
            })
        });
        let why = self.note.get().or_else(|| (permit == Permit::Absent).then(|| "This device cannot find its position.".into()));
        let open = self.more.get();
        let more = self.more.clone();
        let toggle = control(if open { DOWN } else { UP }, if open { "Less" } else { "More" }, false, &p, move || more.set(!open));
        let head = row((col((text(head).size(17.0).bold().color(p.text), text(sub).size(13.0).color(p.muted))).gap(2.0).grow(), toggle)).gap(10.0);
        col((head, row(choices).gap(8.0), stop, why.map(|w| text(w).color(p.danger)))).gap(10.0)
    }

    pub fn view(&self, sol: &Sol) -> View {
        let p = theme::now();
        self.keep_going(sol);
        let now = sol.parts.clock.now();
        let status = sol.chat().ok().map(|c| c.status());
        let paired = status.as_ref().is_some_and(|s| s.contact.is_some());
        let name = status.map_or_else(|| "Your contact".into(), |s| s.name);
        let store = sol.store().ok();
        let place: Option<Place> = store.as_ref().and_then(|s| s.place(now).ok().flatten());
        let sos_at = store.and_then(|s| their_sos(&*s, now));

        let fix = self.me.get();
        let me = fix.map(|f| (f.lat, f.lon));
        let them = place.map(|p| (p.lat, p.lon));
        self.shown.keep_up(me, them, Instant::now());

        let look = sol.look.get();
        let flipped = self.flipped.get();
        let on_map = map_colours(look, flipped);
        let sharing = share::current().is_some_and(|s| s.until() > now);
        let alarm = sos_at.is_some() || place.is_some_and(|p| p.sos);
        let (their_fill, their_ink) = if alarm { (p.sos, p.on_sos) } else { (p.answer, p.on_answer) };
        let mut marks = Vec::new();
        let mut people = Vec::new();
        if let Some(f) = fix {
            marks.push(Mark { at: (f.lat, f.lon), accuracy: f.accuracy, name: "You".into(), initials: "Me".into(), fill: on_map.accent, ink: on_map.on_accent, live: sharing });
            people.push(person(on_map.accent, "You", if sharing { "shared".into() } else { "only seen by you".into() }));
        }
        if let Some(at) = place {
            let short = crate::ui::kit::clip(&name, 18);
            let battery = if at.battery >= 0 { format!(", battery {}%", at.battery) } else { String::new() };
            people.push(person(their_fill, &short, format!("{}{battery}", ago(now - at.at))));
            marks.push(Mark { at: (at.lat, at.lon), accuracy: at.accuracy, name: short, initials: initials(&name), fill: their_fill, ink: their_ink, live: alarm || now - at.at < LIVE_MS });
        }

        let banner = sos_at.map(|at| {
            let shown = self.shown.clone();
            button(format!("{} sent an SOS at {}", crate::ui::kit::clip(&name, 12), clock(at))).bg(p.sos).color(p.on_sos).on_click(move || shown.follow(Focus::Them))
        });
        let apart = match (them, me) {
            _ if !paired => "Not paired yet".into(),
            (Some(t), Some(me)) => geo::distance_text(geo::distance(me, t)),
            (Some(_), None) => format!("{name} is sharing"),
            (None, _) => format!("{name} isn't sharing"),
        };
        let offline = (sol.parts.transport.state() == LinkState::Off).then(|| chip("Streets come once Sol is connected".into(), &on_map));

        let zoom = |path: &str, label: &str, by: f64| {
            let shown = self.shown.clone();
            control(path, label, false, &on_map, move || {
                let (w, h) = shown.size.get();
                shown.zoom(by, w / 2.0, h / 2.0);
            })
        };
        let follow = |path: &str, label: &str, whom: Focus| {
            let shown = self.shown.clone();
            control(path, label, shown.focus.get() == whom && shown.touched.get().is_none(), &on_map, move || shown.follow(whom))
        };
        let flip = self.flipped.clone();
        let recentre = if sol.parts.location.permit() == Permit::Ask {
            let (location, note, shown) = (sol.parts.location.clone(), self.note.sender(), self.shown.clone());
            control(TARGET, "Show my position", false, &on_map, move || {
                shown.follow(Focus::Me);
                let (note, redraw) = (note.clone(), shown.changed.sender());
                location.ask(Box::new(move |yes| {
                    if !yes {
                        note.send(Some("Location is off for this app, so your position can't be shown or shared.".into()));
                    }
                    redraw.send(());
                }));
            })
        } else {
            follow(TARGET, "Follow me", Focus::Me)
        };
        let controls = col((
            zoom(icons::PLUS, "Zoom in", 1.0),
            zoom(MINUS, "Zoom out", -1.0),
            follow(FIT, "Show both", Focus::Both),
            recentre,
            control(if on_map.dark { icons::SUN } else { MOON }, if on_map.dark { "Light map" } else { "Dark map" }, false, &on_map, move || flip.set(!flipped)),
        ))
        .gap(8.0);
        let top = row((col((banner, chip(apart, &on_map), offline)).align(Align::Start).gap(8.0).grow(), controls)).align(Align::Start).gap(10.0);
        // The credit line stays free below the SOS button.
        let over = col((top, spacer(), self.sos.round(sol), col(()).height(12.0))).gap(0.0).padding(12.0);

        let sheet = col((self.sos.news(sol), self.sharing(sol, &name), col(people).gap(8.0), self.sos.about(sol))).gap(14.0).pad_xy(16.0, 14.0).max_width(640.0);
        let height = if self.more.get() { SHEET.1 } else { SHEET.0 };
        col((stack((self.map(sol, marks, on_map), over)).grow(), scroll(&self.offset, sheet).height(height))).gap(0.0).grow()
    }
}

fn start_sharing(sol: &Sol, ms: i64, note: &Signal<Option<String>>, picked: &Signal<Option<i64>>) {
    let Ok(chat) = sol.chat() else { return };
    let parts = sol.parts.clone();
    let (note, picked) = (note.sender(), picked.sender());
    let begin = move |yes: bool| match yes.then(|| share::begin(&parts, chat, ms)) {
        Some(Ok(())) => {
            picked.send(Some(ms));
            note.send(None);
        }
        Some(Err(e)) => note.send(Some(e.to_string())),
        None => note.send(Some("Location is off for this app, so your position can't be shown or shared.".into())),
    };
    match sol.parts.location.permit() {
        Permit::Granted => begin(true),
        Permit::Ask => sol.parts.location.ask(Box::new(begin)),
        Permit::Denied | Permit::Absent => begin(false),
    }
}

/// Once a second while the map shows; leaving it stops the position watch.
fn next(alive: Weak<Cell<bool>>, watch: Weak<RefCell<Option<Stop>>>, sol: Sol, shown: Weak<Shown>, drawn: Instant) {
    background(
        || std::thread::sleep(Duration::from_secs(1)),
        move |()| {
            let (Some(alive), Some(watch), Some(map)) = (alive.upgrade(), watch.upgrade(), shown.upgrade()) else { return };
            if sol.page() != Page::Map {
                watch.borrow_mut().take();
                alive.set(false);
                return;
            }
            let drawn = if drawn.elapsed() >= REDRAW || map.rested(Instant::now()) {
                map.changed.set(());
                Instant::now()
            } else {
                drawn
            };
            next(Rc::downgrade(&alive), Rc::downgrade(&watch), sol, shown, drawn);
        },
    );
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::{Frame, Store, Transport};
    use crate::theme::Look;
    use std::sync::Arc;

    #[test]
    fn ages_read_well() {
        for (ms, says) in [(-5, "just now"), (59_999, "just now"), (60_000, "1 min ago"), (3_599_999, "59 min ago"), (7_200_000, "2 h ago")] {
            assert_eq!(ago(ms), says);
        }
    }

    #[test]
    fn a_piece_is_stretched_and_cut_off_at_the_edges() {
        // Four pixels: 1 2 / 3 4.
        let src = Frame { width: 2, height: 2, rgba: [1u8, 2, 3, 4].iter().flat_map(|v| [*v; 4]).collect() };
        let mut out = vec![0; 3 * 3 * 4];
        blit(&mut out, (3, 3), &src, (0, 0, 2), (-1, -1, 4));
        assert_eq!(out.iter().step_by(4).copied().collect::<Vec<_>>(), [1, 2, 2, 3, 4, 4, 3, 4, 4]);
        let mut out = vec![0; 4];
        blit(&mut out, (1, 1), &src, (1, 1, 1), (0, 0, 1));
        assert_eq!(out, [4; 4]);
        blit(&mut out, (1, 1), &src, (1, 1, 2), (0, 0, 1));
        assert_eq!(out, [4; 4], "a piece outside the tile is left out");
    }

    #[test]
    fn the_picture_is_made_from_the_tiles_there_are() {
        let store = Arc::new(crate::api::fakes::MemoryStore::default());
        let view = MapView::new(0.0, 0.0, 2.0);
        for (z, x, y, ..) in view.tiles((300.0, 200.0)) {
            store.put_tile(z, x, y, &crate::map::tiles::test_png(8, [0xAA, 0xD3, 0xDF])).unwrap();
        }
        let transport: Arc<dyn Transport> = Arc::new(crate::api::fakes::LoopTransport::default());
        let tiles = Tiles::new(store, transport, Box::new(|| ()));
        let p = theme::palette(Look::default());
        assert!(picture(&tiles, view, (300.0, 200.0), &p).is_none());
        for _ in 0..400 {
            if tiles.came() == view.tiles((300.0, 200.0)).len() as u64 {
                break;
            }
            std::thread::sleep(Duration::from_millis(5));
        }
        assert_eq!(picture(&tiles, view, (300.0, 200.0), &p).unwrap().size(), (384, 256));
        // Closer in, the coarser tiles stand in while the new ones load.
        assert!(picture(&tiles, view.zoomed(1.0, 150.0, 100.0, (300.0, 200.0)), (300.0, 200.0), &p).is_some());
    }

    #[test]
    fn an_sos_stays_on_the_map_for_an_hour_however_much_is_said() {
        use crate::api::{new_uid, Change, Message};
        let store = crate::api::fakes::MemoryStore::default();
        let sos = Message { kind: MessageKind::Sos, ..Message::theirs(new_uid(), 1_000, "SOS") };
        let mut changes = vec![Change::AddMessage(sos)];
        changes.extend((0..400).map(|i| Change::AddMessage(Message::theirs(new_uid(), 2_000 + i, "talk"))));
        store.commit(changes).unwrap();
        assert_eq!(their_sos(&store, 5_000), Some(1_000));
        assert_eq!(their_sos(&store, 1_000 + SOS_SHOWN_MS), None);
    }

    #[test]
    fn the_map_follows_until_a_finger_moves_it_and_again_after_a_rest() {
        let (s, now) = (Shown::new(), Instant::now());
        let (me, them) = (Some((52.52, 13.40)), Some((52.53, 13.41)));
        s.keep_up(None, None, now);
        assert_eq!(s.view.get().zoom, 4.0);
        s.keep_up(me, None, now);
        assert_eq!(s.view.get(), MapView::new(52.52, 13.40, 16.0));
        // A few metres do not move it; a second person does.
        s.keep_up(Some((52.5201, 13.40)), None, now);
        assert_eq!(s.view.get().lat, 52.52);
        s.keep_up(me, them, now);
        let both = s.view.get();
        assert_eq!(both, MapView::fit(me.unwrap(), them.unwrap(), s.size.get()));
        s.zoom(1.0, 10.0, 10.0);
        let by_hand = s.view.get();
        s.keep_up(me, Some((52.60, 13.50)), Instant::now());
        assert_eq!(s.view.get(), by_hand);
        let later = Instant::now() + FOLLOW_AFTER;
        assert!(s.rested(later));
        s.keep_up(me, them, later);
        assert_eq!(s.view.get(), both);
        s.follow(Focus::Them);
        s.keep_up(me, them, later);
        assert_eq!(s.view.get(), MapView::new(52.53, 13.41, 16.0));
    }

    #[test]
    fn the_map_turns_dark_or_light_by_itself_and_by_its_button() {
        for mode in [Mode::Light, Mode::Dark] {
            let look = Look { mode, ..Look::default() };
            assert_eq!(map_colours(look, false).dark, look.dark());
            assert_eq!(map_colours(look, true).dark, !look.dark());
        }
    }

    #[test]
    fn a_marker_shows_at_most_two_letters() {
        for (name, says) in [("sam", "S"), ("Ann Lee Roy", "AL"), ("", "?"), ("(x) y", "XY")] {
            assert_eq!(initials(name), says);
        }
    }

    /// Draws the page; with `MAP_SHOTS` set it is also written there, to look at.
    fn draw(name: &str, look: Look, script: &str) -> Vec<u32> {
        let dir = crate::files::test_folder(&format!("map-{name}"));
        let sol = Sol::new(crate::api::fakes::parts(dir.clone()));
        sol.guard.code.set("482913").unwrap();
        sol.session.create("seven quiet green lamps").unwrap();
        sol.open();
        sol.welcome_over();
        sol.look.set(look);
        sol.go(Page::Map);
        let page = Rc::new(MapPage::new(&sol));
        page.me.set(Some(Fix { at: 0, lat: 52.52, lon: 13.405, accuracy: 60.0 }));
        let (at, view) = (sol.clone(), page.clone());
        let (pixels, w, h) = App::new("t").size(360.0, 580.0).theme(theme::wear(look)).render_after(move || view.view(&at), script).unwrap();
        if let Ok(to) = std::env::var("MAP_SHOTS") {
            let mut out = format!("P6 {w} {h} 255\n").into_bytes();
            out.extend(pixels.iter().flat_map(|c| [(c >> 16) as u8, (c >> 8) as u8, *c as u8]));
            std::fs::write(std::path::Path::new(&to).join(format!("{name}.ppm")), out).unwrap();
        }
        let _ = std::fs::remove_dir_all(dir);
        pixels
    }

    #[test]
    fn the_buttons_on_the_map_can_be_tapped_and_the_map_is_the_main_thing() {
        let look = Look::default();
        let light = draw("light", look, "wait:2");
        // The dark button is the fifth round one at the right edge.
        let dark = draw("flipped", look, "click:326,242; wait:2");
        let land = ink::land(&theme::palette(look));
        let of = |c: Color| (c.r as u32) << 16 | (c.g as u32) << 8 | c.b as u32;
        let share = |pixels: &[u32], c: u32| pixels.iter().filter(|x| **x & 0xFF_FFFF == c).count() * 100 / pixels.len();
        assert!(share(&light, of(land)) > 35, "{}", share(&light, of(land)));
        assert!(share(&dark, of(ink::land(&map_colours(look, true)))) > 35);
    }

    #[test]
    #[ignore]
    fn pictures_in_every_look() {
        for (style, name) in theme::STYLES {
            for mode in [Mode::Light, Mode::Dark] {
                draw(&format!("{name}-{mode:?}").replace(' ', "_"), Look { style, mode, accent: 0 }, "wait:2");
            }
        }
    }
}
