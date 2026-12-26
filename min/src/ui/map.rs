//! The map: both people's places while they are shared, sharing for a set time, and the SOS button.

use std::cell::{Cell, RefCell};
use std::rc::{Rc, Weak};
use std::time::{Duration, Instant};

use min_ui::prelude::*;
use min_ui::{Canvas, Image};

use crate::api::{Fix, LinkState, Millis, MessageKind, Permit, Place, Stop, Store};
use crate::map::geo::{self, MapView};
use crate::map::share::{self, CHOICES};
use crate::map::tiles::{Tiles, CREDIT};
use crate::map::ink;
use crate::theme::{self, Palette};
use crate::ui::sos::Sos;
use crate::ui::{self, Page, Sol};

const HEIGHT: f32 = 300.0;
/// The map picture is made this much finer than the screen's units: a tile then keeps its 256 pixels.
const FINE: f32 = 1.28;
const SOS_SHOWN_MS: Millis = 60 * 60_000;
const REDRAW: Duration = Duration::from_secs(15);

/// Where the map looks.
struct Shown {
    view: Cell<MapView>,
    size: Cell<(f32, f32)>,
    /// It has moved to the first position there was.
    centred: Cell<bool>,
    /// The last point of a drag, and when.
    finger: Cell<Option<(f32, f32, Instant)>>,
    /// Redraws after a change of the above.
    changed: Signal<()>,
}

impl Shown {
    fn go(&self, view: MapView) {
        if self.view.replace(view) != view {
            self.changed.set(());
        }
    }
    /// Min tells of no release, so a pause starts a new drag.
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
    /// Both, or the one there is, closely enough.
    fn show(&self, me: Option<(f64, f64)>, them: Option<(f64, f64)>) {
        let zoom = self.view.get().zoom.max(15.0);
        match (me, them) {
            (Some(a), Some(b)) => self.go(MapView::fit(a, b, self.size.get())),
            (Some(p), None) | (None, Some(p)) => self.go(MapView::new(p.0, p.1, zoom)),
            (None, None) => {}
        }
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

/// A pin whose tip stands on (x, y), with a short word on its head.
fn pin(c: &mut Canvas, (x, y): (f32, f32), word: &str, fill: Color, ink: Color, p: &Palette) {
    let head = y - 26.0;
    c.path(&format!("M{x} {y} L{} {} L{} {} Z", x - 12.0, head + 8.0, x + 12.0, head + 8.0), fill);
    c.circle(x, head, 17.0, p.base);
    c.circle(x, head, 15.0, fill);
    let size = if word.chars().count() > 1 { 11.0 } else { 16.0 };
    c.text(x - word.chars().count() as f32 * size * 0.3, head - size * 0.7, size, ink, word);
}

struct Pins {
    me: Option<(f64, f64)>,
    them: Option<(f64, f64)>,
    initial: String,
    label: String,
    sos: bool,
}

fn draw_pins(c: &mut Canvas, view: MapView, pins: &Pins, p: &Palette) {
    let size = (c.width, c.height);
    let at = |place: (f64, f64)| view.to_screen(place.0, place.1, size);
    let (me, them) = (pins.me.map(at), pins.them.map(at));
    if let (Some(a), Some(b)) = (me, them) {
        let length = (b.0 - a.0).hypot(b.1 - a.1);
        if length >= 90.0 {
            let dots = (length / 14.0) as u32;
            for i in 1..dots.min(200) {
                let t = i as f32 / dots as f32;
                c.circle(a.0 + (b.0 - a.0) * t, a.1 + (b.1 - a.1) * t, 2.5, p.accent);
            }
        }
    }
    if let Some(me) = me {
        pin(c, me, "You", p.accent, p.on_accent, p);
    }
    if let Some(them) = them {
        let (fill, ink) = if pins.sos { (p.sos, p.on_sos) } else { (p.answer, p.on_answer) };
        pin(c, them, &pins.initial, fill, ink, p);
        let width = pins.label.chars().count() as f32 * 6.6 + 12.0;
        // Beside the pin, on the side that has room.
        let left = if them.0 + 18.0 + width > c.width { them.0 - 18.0 - width } else { them.0 + 18.0 };
        c.rect(left, them.1 - 8.0, width, 20.0, 6.0, p.base);
        c.text(left + 6.0, them.1 - 6.0, 12.0, p.text, pins.label.clone());
    }
}

impl MapPage {
    pub fn new(sol: &Sol) -> Self {
        MapPage {
            offset: Signal::new(0.0),
            sos: Sos::new(sol),
            shown: Rc::new(Shown {
                view: Cell::new(MapView::new(20.59, 78.96, 4.0)),
                size: Cell::new((320.0, HEIGHT)),
                centred: Cell::new(false),
                finger: Cell::new(None),
                changed: Signal::new(()),
            }),
            tiles: RefCell::new(None),
            picture: RefCell::new(None),
            arrived: Signal::new(()),
            me: Signal::new(None),
            watch: Rc::default(),
            alive: Rc::default(),
            picked: Signal::new(None),
            note: Signal::new(None),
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
            next(Rc::downgrade(&self.alive), Rc::downgrade(&self.watch), sol.clone(), self.shown.changed.clone(), Instant::now());
        }
    }

    fn map(&self, sol: &Sol, pins: Pins) -> View {
        let p = theme::now();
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
        let (draw, drag, pinch) = (self.shown.clone(), self.shown.clone(), self.shown.clone());
        let filled = image.is_some();
        let overlay = canvas(move |c| {
            // The width is only known here; a change draws the picture anew.
            if draw.size.replace((c.width, c.height)) != (c.width, c.height) {
                draw.changed.set(());
            }
            if !filled {
                c.rect(0.0, 0.0, c.width, c.height, 0.0, ink::land(&p));
            }
            draw_pins(c, draw.view.get(), &pins, &p);
            c.rect(0.0, c.height - 16.0, CREDIT.len() as f32 * 5.0 + 8.0, 16.0, 0.0, p.base);
            c.text(4.0, c.height - 15.0, 10.0, p.muted, CREDIT);
        })
        .height(HEIGHT)
        .alt("Map with both positions")
        .on_drag(move |x, y| drag.drag(x, y))
        .on_pinch(move |scale, x, y| pinch.zoom((scale as f64).log2(), x, y));
        match image {
            Some(i) => stack((image_view(&i), overlay)),
            None => overlay,
        }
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
        card((heading(head), text(sub).muted(), row(choices).gap(8.0), stop, why.map(|w| text(w).color(p.danger)))).gap(10.0)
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

        let me = self.me.get().map(|f| (f.lat, f.lon));
        let them = place.map(|p| (p.lat, p.lon));
        if !self.shown.centred.get() && (me.is_some() || them.is_some()) {
            self.shown.show(me, them);
            self.shown.centred.set(true);
        }

        let banner = sos_at.map(|at| {
            let shown = self.shown.clone();
            button(format!("{name} sent an SOS at {}", clock(at))).bg(p.sos).color(p.on_sos).on_click(move || {
                if let Some((lat, lon)) = them {
                    shown.go(MapView::new(lat, lon, 16.0));
                }
            })
        });
        let apart = match (place, me) {
            _ if !paired => "Not paired yet".into(),
            (Some(_), Some(me)) => geo::distance_text(them.map_or(0.0, |t| geo::distance(me, t))),
            (Some(_), None) => format!("{name} is sharing"),
            (None, _) => format!("{name} isn't sharing"),
        };
        let pins = Pins {
            me,
            them,
            initial: name.chars().next().filter(|_| paired).map_or_else(|| "?".into(), |c| c.to_uppercase().collect()),
            label: place.map_or_else(String::new, |p| format!("{name}, {}", ago(now - p.at))),
            sos: sos_at.is_some() || place.is_some_and(|p| p.sos),
        };

        let zoom = |label: &str, by: f64| {
            let shown = self.shown.clone();
            button(label).on_click(move || {
                let (w, h) = shown.size.get();
                shown.zoom(by, w / 2.0, h / 2.0);
            })
        };
        let shown = self.shown.clone();
        let mut controls = vec![zoom("+", 1.0), zoom("-", -1.0), button("Show both").disabled(me.is_none() && them.is_none()).on_click(move || shown.show(me, them))];
        if sol.parts.location.permit() == Permit::Ask {
            let (location, note) = (sol.parts.location.clone(), self.note.sender());
            let redraw = self.shown.changed.sender();
            controls.push(button("Show my position").on_click(move || {
                let (note, redraw) = (note.clone(), redraw.clone());
                location.ask(Box::new(move |yes| {
                    if !yes {
                        note.send(Some("Location is off for this app, so your position can't be shown or shared.".into()));
                    }
                    redraw.send(());
                }));
            }));
        }
        let offline = (sol.parts.transport.state() == LinkState::Off).then(|| text("Street pictures come once Sol is connected.").muted());

        ui::page(sol, &self.offset, "Map", (
            banner,
            text(apart).medium(),
            self.map(sol, pins),
            row(controls).gap(8.0),
            offline,
            self.sos.view(sol),
            self.sharing(sol, &name),
        ))
    }
}

fn image_view(i: &Image) -> View {
    min_ui::image(i).height(HEIGHT)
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
fn next(alive: Weak<Cell<bool>>, watch: Weak<RefCell<Option<Stop>>>, sol: Sol, redraw: Signal<()>, drawn: Instant) {
    background(
        || std::thread::sleep(Duration::from_secs(1)),
        move |()| {
            let (Some(alive), Some(watch)) = (alive.upgrade(), watch.upgrade()) else { return };
            if sol.page() != Page::Map {
                watch.borrow_mut().take();
                alive.set(false);
                return;
            }
            let drawn = if drawn.elapsed() >= REDRAW {
                redraw.set(());
                Instant::now()
            } else {
                drawn
            };
            next(Rc::downgrade(&alive), Rc::downgrade(&watch), sol, redraw, drawn);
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
}
