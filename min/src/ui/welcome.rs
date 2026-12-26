//! The welcome after the first unlock, and the page to choose an own one.

use std::cell::Cell;
use std::rc::Rc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

use min_ui::prelude::*;

use crate::api::{Fault, Frame, Result};
use crate::intro::builder::{self, Grey, COLS};
use crate::intro::clip::{self, Clip};
use crate::intro::eyes;
use crate::intro::play::{self, Player};
use crate::theme;
use crate::ui::{self, Sol};

/// Most pictures in one welcome.
const MAX_PICTURES: usize = 60;
/// Tallest grid made, however narrow the window is.
const MAX_ROWS: u16 = 400;
/// The window Sol opens with, used when no welcome has told its real size yet.
const USUAL_SHAPE: (f32, f32) = (360.0, 640.0);
/// Tests of other pages open Sol and expect the page itself: in tests the welcome plays only when
/// this setting is there.
#[cfg(test)]
const IN_TESTS: &str = "welcome-in-tests";

pub struct WelcomePage {
    offset: Signal<f32>,
    ticker: Ticker,
    /// The window's size, as the welcome last saw it.
    shape: Rc<Cell<(f32, f32)>>,
    /// The loaded welcome and the uptime at which it began.
    show: Signal<Option<(Arc<Player>, i64)>>,
    loading: Cell<bool>,
    // The page to choose pictures.
    pictures: Signal<Option<Arc<Vec<Grey>>>>,
    /// The clip made of them and the uptime at which its preview began.
    made: Signal<Option<(Arc<Clip>, i64)>>,
    turns: Rc<Cell<i32>>,
    busy: Signal<bool>,
    error: Signal<String>,
    /// Counts the picks and turns, so that a late answer to an earlier one is passed over.
    request: Rc<Cell<u64>>,
}

/// Redraws about 30 times a second for as long as the pictures are being asked for.
struct Ticker {
    tick: Signal<u32>,
    alive: Arc<AtomicBool>,
    running: Arc<AtomicBool>,
}

impl Ticker {
    fn new() -> Self {
        Ticker { tick: Signal::new(0), alive: Arc::default(), running: Arc::default() }
    }

    /// Call from `view` while something moves. Stops by itself about a second after the last call.
    fn keep(&self) {
        self.alive.store(true, Ordering::Relaxed);
        #[cfg(not(target_arch = "wasm32"))]
        if !self.running.swap(true, Ordering::Relaxed) {
            let (tx, alive, running) = (self.tick.sender(), self.alive.clone(), self.running.clone());
            std::thread::spawn(move || {
                let (mut n, mut missed) = (0u32, 0);
                while missed < 30 {
                    std::thread::sleep(std::time::Duration::from_millis(33));
                    missed = if alive.swap(false, Ordering::Relaxed) { 0 } else { missed + 1 };
                    n = n.wrapping_add(1);
                    tx.send(n);
                }
                running.store(false, Ordering::Relaxed);
            });
        }
    }
}

/// Whether there is a welcome to play. It then shows once per start and after a full lock, until
/// `Sol::welcome_over`.
pub fn plays(_sol: &Sol) -> bool {
    #[cfg(test)]
    if _sol.prefs.get(IN_TESTS).is_none() {
        return false;
    }
    // A web page has no second thread to move it with.
    !cfg!(target_arch = "wasm32")
}

/// An empty picture to draw into, for a place this large. Twice as fine on small windows, which are
/// mostly on dense screens.
fn blank(width: f32, height: f32) -> Frame {
    let fine = if width <= 600.0 { 2.0 } else { 1.0 };
    let side = |v: f32| ((v * fine) as u32).clamp(1, 2560);
    let (width, height) = (side(width), side(height));
    Frame { width, height, rgba: vec![0; width as usize * height as usize * 4] }
}

fn picture(frame: Frame) -> Image {
    Image::from_rgba(frame.width, frame.height, frame.rgba)
}

/// The grid that fills a window of this shape.
fn grid((width, height): (f32, f32)) -> u16 {
    builder::rows_for(width.max(1.0) as u32, height.max(1.0) as u32, COLS).min(MAX_ROWS)
}

/// Reads the chosen files, in the order of their names.
fn read(mut files: Vec<(String, std::result::Result<Vec<u8>, String>)>) -> Result<Vec<Grey>> {
    if files.len() > MAX_PICTURES {
        return Err(Fault::Other(format!("Choose {MAX_PICTURES} pictures or fewer.")));
    }
    files.sort_by(|a, b| a.0.cmp(&b.0));
    files.into_iter().map(|(_, bytes)| Grey::from_file(&bytes.map_err(Fault::Other)?)).collect()
}

/// A few pictures stay up to a second each; many play like a film.
fn frame_ms(pictures: usize) -> u16 {
    (4000 / pictures.max(1)).clamp(100, 1000) as u16
}

fn convert(pictures: &[Grey], turns: i32, rows: u16) -> Result<Clip> {
    let turned: Vec<Grey> = pictures.iter().map(|p| p.turned(turns)).collect();
    builder::full_screen(&turned, COLS, rows, frame_ms(turned.len()))
}

impl WelcomePage {
    pub fn new(_sol: &Sol) -> Self {
        WelcomePage {
            offset: Signal::new(0.0),
            ticker: Ticker::new(),
            shape: Rc::default(),
            show: Signal::new(None),
            loading: Cell::new(false),
            pictures: Signal::new(None),
            made: Signal::new(None),
            turns: Rc::default(),
            busy: Signal::new(false),
            error: Signal::new(String::new()),
            request: Rc::default(),
        }
    }

    /// Gets the own clip, or draws the eyes, for a window of this shape.
    fn load(&self, sol: &Sol) {
        let (folder, sealer, rows) = (sol.parts.folder.clone(), sol.session.sealer().ok(), grid(self.shape.get()));
        let (show, clock) = (self.show.clone(), sol.parts.clock.clone());
        background(
            move || Arc::new(Player::new(sealer.and_then(|s| clip::load(&folder, &*s)).unwrap_or_else(|| eyes::clip(COLS, rows)))),
            move |player| show.set(Some((player, clock.uptime()))),
        );
    }

    /// Plays over the whole window. A click ends it.
    pub fn view(&self, sol: &Sol) -> View {
        self.ticker.keep();
        let (width, height) = self.shape.get();
        // The size is known from the second time on; the clip is made for it.
        if width >= 1.0 && height >= 1.0 && !self.loading.replace(true) {
            self.load(sol);
        }
        let shown = self.show.get().map(|(player, since)| {
            let ms = (sol.parts.clock.uptime() - since).clamp(0, u32::MAX.into()) as u32;
            if ms >= player.ends_at() {
                sol.welcome_over();
            }
            let mut frame = blank(width, height);
            player.draw(ms, &mut frame);
            // The stack gives it the whole window; its own size must not push anything.
            image(&picture(frame)).width(1.0).height(1.0).alt("Welcome to Sol. Click to skip.")
        });
        let (seen, sol) = (self.shape.clone(), sol.clone());
        let ground = canvas(move |c| {
            seen.set((c.width, c.height));
            c.rect(0.0, 0.0, c.width, c.height, 0.0, Color::hex(0x050505));
        });
        stack((ground, shown)).grow().on_click(move || sol.welcome_over())
    }

    /// Makes the clip again from the chosen pictures, off the window's thread.
    fn make(&self, sol: &Sol, files: Option<Vec<min_ui::File>>) {
        let asked = self.request.get() + 1;
        self.request.set(asked);
        let (turns, rows) = (self.turns.get(), grid(Some(self.shape.get()).filter(|s| s.0 >= 1.0).unwrap_or(USUAL_SHAPE)));
        let have = self.pictures.get();
        self.busy.set(true);
        self.error.set(String::new());
        self.made.set(None);
        let (pictures, made, busy, error) = (self.pictures.clone(), self.made.clone(), self.busy.clone(), self.error.clone());
        let (request, clock) = (self.request.clone(), sol.parts.clock.clone());
        background(
            move || -> Result<(Arc<Vec<Grey>>, Arc<Clip>)> {
                let chosen = match files {
                    Some(files) => Arc::new(read(files.iter().map(|f| (f.name().to_string(), f.read())).collect())?),
                    None => have.ok_or(Fault::Other("Choose pictures first.".into()))?,
                };
                let clip = convert(&chosen, turns, rows)?;
                Ok((chosen, Arc::new(clip)))
            },
            move |result| {
                if request.get() != asked {
                    return;
                }
                busy.set(false);
                match result {
                    Ok((chosen, clip)) => {
                        pictures.set(Some(chosen));
                        made.set(Some((clip, clock.uptime())));
                    }
                    Err(e) => error.set(e.to_string()),
                }
            },
        );
    }

    fn choose_files(self: &Rc<Self>, sol: &Sol) {
        let (page, sol) = (self.clone(), sol.clone());
        sol.picking();
        open_files("png jpg jpeg", move |files| {
            page.turns.set(0);
            page.pictures.set(None);
            page.make(&sol, Some(files));
        });
    }

    /// Seals the clip and keeps it, then calls `done`.
    fn save(&self, sol: &Sol, clip: Arc<Clip>, done: Rc<dyn Fn()>) {
        let (folder, sealer) = (sol.parts.folder.clone(), sol.session.sealer());
        let (pictures, made, busy, error) = (self.pictures.clone(), self.made.clone(), self.busy.clone(), self.error.clone());
        busy.set(true);
        background(move || clip::save(&folder, &*sealer?, &clip), move |saved| {
            busy.set(false);
            match saved {
                Ok(()) => {
                    pictures.set(None);
                    made.set(None);
                    toast("Saved. It plays the next time you open your space.");
                    done();
                }
                Err(e) => error.set(format!("Could not save it. Try again. {e}")),
            }
        });
    }

    /// Choosing, looking at and saving the pictures; for the settings page and for setup.
    fn chooser(&self, sol: &Sol, done: Rc<dyn Fn()>) -> View {
        // Handlers need the page's own signals, not the page: a second handle to the same state.
        let page = Rc::new(self.share());
        let (busy, made) = (self.busy.get(), self.made.get());
        let error = self.error.get();
        let preview = made.as_ref().map(|(clip, since)| {
            if clip.frames > 1 {
                self.ticker.keep();
            }
            let passed = (sol.parts.clock.uptime() - since).max(0) / i64::from(clip.frame_ms.max(1));
            let width = 360.0_f32.min(1440.0 * f32::from(clip.cols) * 8.0 / (f32::from(clip.rows) * 12.0));
            let height = width * f32::from(clip.rows) * 12.0 / (f32::from(clip.cols) * 8.0);
            let mut frame = Frame { width: width.max(1.0) as u32, height: height.max(1.0) as u32, rgba: Vec::new() };
            frame.rgba = vec![0; frame.width as usize * frame.height as usize * 4];
            play::draw_frame(clip, (passed % i64::from(clip.frames.max(1))) as u16, &mut frame);
            let shown = image(&picture(frame)).alt("How your welcome looks").radius(8.0);
            row(if height > width { shown.height(320.0) } else { shown.width(300.0) }).justify(Justify::Center)
        });
        let ready = made.map(|(clip, _)| {
            let (turner, saver) = (page.clone(), page.clone());
            let (turn_sol, save_sol) = (sol.clone(), sol.clone());
            row((
                button("Turn").disabled(busy).on_click(move || {
                    turner.turns.set((turner.turns.get() + 1) % 4);
                    turner.make(&turn_sol, None);
                }),
                button("Use this").primary().busy(busy).on_click(move || saver.save(&save_sol, clip.clone(), done.clone())),
            ))
            .gap(12.0)
        });
        let (pick_page, pick_sol) = (page.clone(), sol.clone());
        let words = if ready.is_some() { "Choose other pictures" } else { "Choose pictures" };
        let own = clip::has_own(&sol.parts.folder).then(|| {
            let (folder, error) = (sol.parts.folder.clone(), self.error.clone());
            button("Use the default eyes").on_click(move || match clip::reset(&folder) {
                Ok(()) => toast("The eyes are back."),
                Err(e) => error.set(e.to_string()),
            })
        });
        col((
            text("Pick one or more pictures (JPEG or PNG): your eyes, or any moment you like. When you open your space they play as moving characters, then the name Sol. Several pictures play one after another, in the order of their names."),
            text("Videos cannot be read.").muted(),
            text("Only the characters are kept, locked with your passphrase like your messages. The pictures are not copied.").muted(),
            busy.then(|| row((spinner(), text("Turning your pictures into characters…"))).gap(8.0)),
            (!error.is_empty()).then(|| text(error).color(theme::now().danger)),
            preview,
            ready,
            button(words).busy(busy).on_click(move || pick_page.choose_files(&pick_sol)),
            own,
        ))
        .gap(12.0)
    }

    /// Another handle to the same state, for handlers that outlive this call of `view`.
    fn share(&self) -> WelcomePage {
        WelcomePage {
            offset: self.offset.clone(),
            ticker: Ticker { tick: self.ticker.tick.clone(), alive: self.ticker.alive.clone(), running: self.ticker.running.clone() },
            shape: self.shape.clone(),
            show: self.show.clone(),
            loading: self.loading.clone(),
            pictures: self.pictures.clone(),
            made: self.made.clone(),
            turns: self.turns.clone(),
            busy: self.busy.clone(),
            error: self.error.clone(),
            request: self.request.clone(),
        }
    }

    /// The page under Settings.
    pub fn choose(&self, sol: &Sol) -> View {
        ui::page(sol, &self.offset, "Welcome", self.chooser(sol, Rc::new(|| {})))
    }

    /// The same as a step of the first setup; `done` goes on, with or without pictures.
    pub fn setup_step(&self, sol: &Sol, done: Rc<dyn Fn()>) -> View {
        let skip = done.clone();
        scroll(&self.offset, col((
            title("Your welcome"),
            self.chooser(sol, done),
            button("Skip: use the default eyes").ghost().on_click(move || skip()),
        ))
        .gap(12.0)
        .padding(24.0)
        .max_width(480.0))
        .grow()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::{self, ManualClock};
    use crate::guard::route::Screen;

    fn sol(name: &str) -> (Sol, Arc<ManualClock>) {
        let dir = crate::files::test_folder(name);
        let clock = Arc::new(ManualClock::new(1_767_225_600_000));
        let mut parts = fakes::parts(dir);
        parts.clock = clock.clone();
        let sol = Sol::new(parts);
        sol.prefs.set(IN_TESTS, Some("1")).unwrap();
        sol.guard.code.set("482913").unwrap();
        (sol, clock)
    }

    const PASS: &str = "seven green paper boats";

    /// The code and then the passphrase, as after a start or a full lock.
    fn come_in(sol: &Sol) {
        sol.open();
        if sol.screen() == Screen::MakePassphrase {
            sol.session.create(PASS).unwrap();
            sol.vault_opened();
        } else if sol.screen() == Screen::Unlock {
            assert!(sol.session.unlock(PASS).unwrap());
            sol.vault_opened();
        }
    }

    fn shot(page: &Rc<WelcomePage>, sol: &Sol) {
        let (page, sol) = (page.clone(), sol.clone());
        let (pixels, ..) = App::new("t").size(360.0, 640.0).render(move || page.view(&sol), 1.0);
        assert!(!pixels.is_empty());
    }

    #[test]
    fn it_plays_after_the_first_unlock_and_again_after_a_full_lock_only() {
        let (sol, _) = sol("welcome-when");
        come_in(&sol);
        assert_eq!(sol.screen(), Screen::Welcome);
        sol.welcome_over();
        assert_eq!(sol.screen(), Screen::Home);
        sol.lock();
        come_in(&sol);
        assert_eq!(sol.screen(), Screen::Home);
        sol.lock_fully();
        come_in(&sol);
        assert_eq!(sol.screen(), Screen::Welcome);
        std::fs::remove_dir_all(&sol.parts.folder).unwrap();
    }

    #[test]
    fn it_learns_the_window_and_ends_by_itself() {
        let (sol, clock) = sol("welcome-end");
        come_in(&sol);
        let page = Rc::new(WelcomePage::new(&sol));
        shot(&page, &sol);
        assert_eq!(page.shape.get(), (360.0, 640.0));
        let player = Arc::new(Player::new(eyes::clip(COLS, grid(page.shape.get()))));
        let end = i64::from(player.ends_at());
        page.loading.set(true);
        page.show.set(Some((player, sol.parts.clock.uptime())));
        clock.pass(end - 1);
        let _ = page.view(&sol);
        assert_eq!(sol.screen(), Screen::Welcome);
        clock.pass(1);
        let _ = page.view(&sol);
        assert_eq!(sol.screen(), Screen::Home);
        std::fs::remove_dir_all(&sol.parts.folder).unwrap();
    }

    #[test]
    fn chosen_pictures_become_a_clip_in_the_order_of_their_names() {
        let png = |value: u8| {
            let mut out = Vec::new();
            let mut enc = png::Encoder::new(&mut out, 2, 2);
            enc.set_color(png::ColorType::Rgba);
            enc.write_header().unwrap().write_image_data(&[value, value, value, 255].repeat(4)).unwrap();
            out
        };
        let chosen = read(vec![("b.png".into(), Ok(png(200))), ("a.png".into(), Ok(png(10)))]).unwrap();
        assert_eq!((chosen[0].pixels[0], chosen[1].pixels[0]), (10, 200));
        let clip = convert(&chosen, 1, 40).unwrap();
        assert_eq!((clip.cols, clip.rows, clip.frames, clip.frame_ms), (COLS, 40, 2, 1000));
        clip.check().unwrap();
        assert_eq!((frame_ms(1), frame_ms(4), frame_ms(60)), (1000, 1000, 100));
        assert!(read(vec![("a.png".into(), Err("cannot read a.png".into()))]).is_err());
        assert!(read(vec![(String::new(), Ok(Vec::new())); MAX_PICTURES + 1]).is_err());
        assert!(convert(&[], 0, 40).is_err());
    }

    #[test]
    fn the_choose_page_draws_with_and_without_a_clip() {
        let (sol, _) = sol("welcome-choose");
        come_in(&sol);
        let page = Rc::new(WelcomePage::new(&sol));
        for made in [None, Some((Arc::new(eyes::clip(COLS, 178)), 0)), Some((Arc::new(eyes::clip(COLS, 40)), 0))] {
            page.made.set(made);
            let (p, s) = (page.clone(), sol.clone());
            let (pixels, ..) = App::new("t").size(360.0, 740.0).render(move || p.setup_step(&s, Rc::new(|| {})), 1.0);
            assert!(pixels.iter().any(|p| *p != pixels[0]));
        }
        std::fs::remove_dir_all(&sol.parts.folder).unwrap();
    }

    #[test]
    fn a_copied_folder_does_not_show_the_own_welcome() {
        let (sol, _) = sol("welcome-copied");
        come_in(&sol);
        let page = Rc::new(WelcomePage::new(&sol));
        let mine = Arc::new(eyes::clip(COLS, 40));
        page.save(&sol, mine.clone(), Rc::new(|| {}));
        let folder = sol.parts.folder.clone();
        let start = std::time::Instant::now();
        while !clip::has_own(&folder) && start.elapsed() < std::time::Duration::from_secs(20) {
            std::thread::sleep(std::time::Duration::from_millis(20));
        }
        assert!(clip::has_own(&folder));
        // All that whoever copies the folder has: the files and the device key lying in them.
        assert_eq!(clip::load(&folder, &*sol.parts.sealer), None);
        assert_eq!(clip::load(&folder, &*sol.session.sealer().unwrap()), Some((*mine).clone()));
        // And the vault alone does not do either: it is sealed to the device too.
        let kept = std::fs::read(folder.join("w.bin")).unwrap();
        assert!(sol.parts.sealer.open("sol-welcome-v1", &kept).is_ok());
        sol.lock_fully();
        assert!(sol.session.sealer().is_err());
        std::fs::remove_dir_all(&folder).unwrap();
    }
}
