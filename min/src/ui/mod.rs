//! The frame around all pages: what the app knows, which page shows, the tabs, locking.
//!
//! A page is a struct that is made once per unlock and holds its own signals:
//!
//!     pub struct MapPage { offset: Signal<f32> }
//!     impl MapPage {
//!         pub fn new(sol: &Sol) -> Self { .. }
//!         pub fn view(&self, sol: &Sol) -> View { .. }
//!     }
//!
//! `view` runs again whenever a signal changes, so it must be quick. A lock drops all pages, and with
//! them what was typed or shown; only `Sol::draft` stays over a quick lock. `Sol` is cheap to clone
//! into handlers. Slow work goes to `background`.

pub mod activate;
pub mod backup;
pub mod buddy;
pub mod call;
pub mod chat;
pub mod chat_format;
pub mod chat_rows;
pub mod chats;
pub mod import;
pub mod kit;
pub mod language;
pub mod letters;
pub mod lock;
pub mod map;
pub mod me;
pub mod media;
pub mod pair;
pub mod pet;
pub mod pet_room;
pub mod pet_talk;
pub mod qr;
pub mod seek;
pub mod settings;
pub mod shared;
pub mod signal;
pub mod sos;
pub mod talk;
pub mod vanish;

use std::cell::{Cell, RefCell};
use std::rc::Rc;
use std::sync::{Arc, Mutex};

use min_ui::prelude::*;

use crate::ui::signal::Signal;

use crate::ai::ears::Ears;
use crate::ai::mind::Mind;
use crate::api::{CallState, Chat, ChatEvent, Parts, Result, Store};
use crate::files::Prefs;
use crate::guard::route::Away;
use crate::guard::route::{self, Facts, Screen};
use crate::guard::Guard;
use crate::session::Session;
use crate::theme::{self, Look};
use crate::activation;

/// Every page inside the private space. Each has a path, so the Back button works by itself.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Page {
    /// The list of rows, the first tab.
    Chats,
    /// The conversation with the contact.
    Chat,
    Vanish,
    Pair,
    Shared,
    Dates,
    Photos,
    Letters,
    Bucket,
    ThisOrThat,
    Moods,
    Pet,
    Map,
    Me,
    Settings,
    ChangeCode,
    ChangePassphrase,
    Import,
    Backup,
    About,
    Language,
}

/// The tabs: path, name, icon.
const TABS: [(&str, &str, &str); 4] = [
    ("/chats", "Chats", kit::icons::CHAT),
    ("/shared", "Shared", kit::icons::SHARED),
    ("/map", "Map", kit::icons::MAP),
    ("/me", "Me", kit::icons::ME),
];

impl Page {
    pub const ALL: [Page; 21] = [Page::Chats, Page::Chat, Page::Vanish, Page::Pair, Page::Shared, Page::Dates, Page::Photos, Page::Letters, Page::Bucket, Page::ThisOrThat, Page::Moods, Page::Pet, Page::Map, Page::Me, Page::Settings, Page::ChangeCode, Page::ChangePassphrase, Page::Import, Page::Backup, Page::About, Page::Language];

    pub fn path(self) -> &'static str {
        match self {
            Page::Chats => "/chats",
            Page::Chat => "/chats/contact",
            Page::Vanish => "/chats/vanish",
            Page::Pair => "/chats/pair",
            Page::Shared => "/shared",
            Page::Dates => "/shared/dates",
            Page::Photos => "/shared/photos",
            Page::Letters => "/shared/letters",
            Page::Bucket => "/shared/list",
            Page::ThisOrThat => "/shared/this-or-that",
            Page::Moods => "/shared/moods",
            Page::Pet => "/chats/pet",
            Page::Map => "/map",
            Page::Me => "/me",
            Page::Settings => "/me/settings",
            Page::ChangeCode => "/me/settings/code",
            Page::ChangePassphrase => "/me/settings/passphrase",
            Page::Import => "/me/settings/import",
            Page::Backup => "/me/settings/backup",
            Page::About => "/me/settings/about",
            Page::Language => "/me/settings/language",
        }
    }
    /// The list of chats for a path that is not known.
    pub fn of(path: &str) -> Self {
        Self::ALL.into_iter().find(|p| p.path() == path).unwrap_or(Page::Chats)
    }
    /// Whether it takes the whole window, without the tabs.
    pub fn full(self) -> bool {
        matches!(self, Page::Chat | Page::Vanish | Page::Pair | Page::Language)
    }
    pub fn is_tab(self) -> bool {
        TABS.iter().any(|t| t.0 == self.path())
    }
}

/// All pages of one unlock.
struct Pages {
    language: language::LanguagePage,
    lock: lock::LockPage,
    activate: activate::ActivatePage,
    call: call::CallPage,
    chats: chats::ChatsPage,
    chat: chat::ChatPage,
    me: me::MePage,
    vanish: vanish::VanishPage,
    pair: pair::PairPage,
    shared: shared::SharedPage,
    letters: letters::LettersPage,
    pet: pet::PetPage,
    buddy: buddy::Buddy,
    map: map::MapPage,
    settings: settings::SettingsPage,
    import: import::ImportPage,
    backup: backup::BackupPage,
}

/// Everything a page needs. Cheap to clone.
#[derive(Clone)]
pub struct Sol {
    pub parts: Parts,
    /// Small settings that are readable without the vault.
    pub prefs: Arc<Prefs>,
    pub guard: Arc<Guard>,
    pub session: Arc<Session>,
    /// Turns voice messages into words.
    pub ears: Ears,
    pub mind: Mind,
    pub nav: Nav,
    pub look: Signal<Look>,
    pub call: Signal<CallState>,
    /// The message being written. Kept over a quick lock, dropped by a full one.
    pub draft: Signal<String>,
    /// Whether the code was typed since the last lock.
    unlocked: Signal<bool>,
    /// Locks so far, so that a code answered late opens nothing.
    locks: Rc<Cell<u64>>,
    /// Whether a system window of our own is what took the person away.
    away: Rc<RefCell<Away>>,
    pages: Rc<RefCell<Option<Rc<Pages>>>>,
    /// Events of the chat on their way from its threads to this one.
    events: Arc<Mutex<Vec<ChatEvent>>>,
    /// Redraws when an event is there.
    woken: Signal<()>,
}

impl Sol {
    pub fn new(parts: Parts) -> Self {
        let prefs = Arc::new(Prefs::open(parts.folder.join("settings.json")));
        // The own welcome clip of an earlier version; nothing plays it any more.
        let _ = std::fs::remove_file(parts.folder.join("w.bin"));
        Sol {
            guard: Arc::new(Guard::new(&parts, prefs.clone())),
            session: Arc::new(Session::new(&parts)),
            ears: Ears::new(parts.folder.join("models"), parts.transport.clone()),
            mind: Mind::new(parts.folder.join("models"), parts.transport.clone()),
            nav: Nav::new(Page::Chats.path()),
            look: Signal::new(Look::load(&prefs)),
            call: Signal::new(CallState::Idle),
            draft: Signal::new(String::new()),
            unlocked: Signal::new(false),
            locks: Rc::default(),
            away: Rc::default(),
            pages: Rc::default(),
            events: Arc::default(),
            woken: Signal::new(()),
            parts,
            prefs,
        }
    }

    // ------------------------------------------------ for pages

    /// The data. Only an error while the vault is closed.
    pub fn store(&self) -> Result<Arc<dyn Store>> {
        self.session.store()
    }
    pub fn chat(&self) -> Result<Arc<dyn Chat>> {
        self.session.chat()
    }
    pub fn go(&self, page: Page) {
        self.nav.go(page.path());
    }
    /// To the page before, or to the tab this page belongs to.
    pub fn back(&self) {
        if !self.nav.back() {
            let path = self.page().path();
            self.nav.reset(path[1..].find('/').map_or(path, |i| &path[..i + 1]));
        }
    }
    pub fn page(&self) -> Page {
        Page::of(&self.nav.path())
    }

    /// Checks the secret code off the window's thread and counts the try, wherever it was typed.
    /// `done` gets whether it was right. After too many wrong ones Sol locks fully by itself.
    pub fn try_code(&self, code: &str, done: impl FnOnce(bool) + 'static) {
        let (guard, code, sol) = (self.guard.clone(), zeroize::Zeroizing::new(code.to_string()), self.clone());
        background(move || guard.try_code(&code), move |tried| {
            if tried.lock_fully {
                sol.lock_fully();
            }
            if tried.guessing {
                lock::catch(&sol);
            }
            if tried.silent {
                min_ui::toast(sol.guard.why_not());
            }
            done(tried.right);
        });
    }

    // ------------------------------------------------ coming in and locking

    /// The code was right.
    pub fn open(&self) {
        self.nav.reset(Page::Chats.path());
        self.unlocked.set(true);
        self.vault_opened();
        if let Ok(chat) = self.chat() {
            chat.wake();
        }
    }
    /// Call after making or unlocking the vault, and after a restore: joins the chat to the pages.
    pub fn vault_opened(&self) {
        *self.pages.borrow_mut() = None;
        if let Ok(chat) = self.chat() {
            // On Android the messages would stop as soon as another app is in front.
            min_ui::keep_running("Connected");
            let (events, wake) = (self.events.clone(), self.woken.sender());
            chat.listen(Box::new(move |e| {
                events.lock().unwrap_or_else(|e| e.into_inner()).push(e);
                wake.send(());
            }));
        }
        if let Ok(calls) = self.session.calls() {
            self.call.set(calls.state());
            let call = self.call.sender();
            calls.listen(Box::new(move |s| call.send(s)));
        }
    }
    /// Does nothing. Only src/tests/shots.rs still calls it; to be removed with that call.
    #[cfg(test)]
    pub fn welcome_over(&self) {}
    /// How often Sol was locked.
    pub fn locks(&self) -> u64 {
        self.locks.get()
    }
    /// Call before opening a system window such as a file picker. On a phone it takes Sol off the
    /// screen, which must not lock it.
    pub fn picking(&self) {
        // Elsewhere the window stays, and no return would ever forget this.
        if cfg!(target_os = "android") {
            self.away.borrow_mut().picker_opened(self.parts.clock.uptime());
        }
    }
    /// Sol left the person's sight.
    pub fn left(&self) {
        let lock = self.away.borrow().left() && !crate::platform::phone::asking();
        if lock && self.unlocked.get() {
            self.lock();
        }
    }
    /// It is on screen again.
    pub fn returned(&self) {
        let lock = self.away.borrow_mut().returned(self.parts.clock.uptime());
        if lock && self.unlocked.get() {
            self.lock();
        }
    }
    /// Locks when nothing was touched for `untouched` milliseconds. A call goes on without a touch.
    pub fn left_alone(&self, untouched: i64) {
        if self.unlocked.get() && self.call.get() == CallState::Idle && route::idle(untouched, route::IDLE_LIMIT) {
            self.lock();
        }
    }
    /// Quick lock: back to the code at once.
    pub fn lock(&self) {
        self.locks.set(self.locks.get() + 1);
        self.mind.close();
        self.mind.finder.close();
        self.session.quick_lock();
        self.unlocked.set(false);
        *self.pages.borrow_mut() = None;
        self.nav.reset(Page::Chats.path());
    }
    /// Full lock: the passphrase is needed too.
    pub fn lock_fully(&self) {
        min_ui::stop_keep_running();
        self.mind.close();
        self.session.lock_fully();
        self.draft.set(String::new());
        self.call.set(CallState::Idle);
        self.lock();
    }

    // ------------------------------------------------ drawing

    /// Passes on what came from the chat since the last time.
    fn hear(&self) {
        let events = std::mem::take(&mut *self.events.lock().unwrap_or_else(|e| e.into_inner()));
        for e in events {
            if let Ok(calls) = self.session.calls() {
                calls.hear(&e);
            }
            match e {
                // On whatever page is open; the chat has made the device vibrate already.
                ChatEvent::Touch if self.unlocked.get() => {
                    if let Ok(chat) = self.chat() {
                        toast(format!("{} sent you a nudge", chat.status().name));
                    }
                }
                ChatEvent::SosNote(words) if self.unlocked.get() => toast(words),
                // The pet stays calm for a while.
                ChatEvent::SosArrived => crate::pet::whims::sos_happened(&*self.parts.clock),
                _ => {}
            }
        }
    }

    pub fn screen(&self) -> Screen {
        route::screen(&Facts {
            code_set: self.guard.code.is_set(),
            unlocked: self.unlocked.get(),
            vault: self.session.vault(),
            activation: self.store().map_or(activation::Need::Fine, |s| activation::need(&*s)),
            in_call: self.call.get() != CallState::Idle,
        })
    }

    fn pages(&self) -> Rc<Pages> {
        let made = self.pages.borrow().clone();
        made.unwrap_or_else(|| {
            let p = Rc::new(Pages {
                language: language::LanguagePage::new(self),
                lock: lock::LockPage::new(self),
                activate: activate::ActivatePage::new(self),
                call: call::CallPage::new(self),
                chats: chats::ChatsPage::new(self),
                chat: chat::ChatPage::new(self),
                me: me::MePage::new(self),
                vanish: vanish::VanishPage::new(self),
                pair: pair::PairPage::new(self),
                shared: shared::SharedPage::new(self),
                letters: letters::LettersPage::new(self),
                pet: pet::PetPage::new(self),
                buddy: buddy::Buddy::new(),
                map: map::MapPage::new(self),
                settings: settings::SettingsPage::new(self),
                import: import::ImportPage::new(self),
                backup: backup::BackupPage::new(self),
            });
            *self.pages.borrow_mut() = Some(p.clone());
            p
        })
    }

    /// The whole window.
    pub fn view(&self) -> View {
        signal::new_picture();
        self.hear();
        let alone = self.clone();
        min_ui::every(5_000, move || alone.left_alone(min_ui::idle().as_millis() as i64));
        let screen = self.screen();
        let p = self.pages();
        match screen {
            Screen::Code => p.lock.enter_code(self),
            Screen::Setup if language::chosen(self).is_none() => {
                let woken = self.woken.clone();
                p.language.view(self, "Continue", move || woken.set(()))
            }
            Screen::Setup => p.lock.setup(self),
            Screen::MakePassphrase => p.lock.make_passphrase(self),
            Screen::Unlock => p.lock.unlock(self),
            Screen::Activate => p.activate.view(self),
            Screen::Call => p.call.view(self),
            Screen::Home => {
                let page = self.page();
                // What a page started is stopped when another one shows.
                if page != Page::Pair {
                    p.pair.leave();
                }
                if page != Page::Pet {
                    self.mind.close();
                }
                if page != Page::Chats {
                    p.chats.leave();
                    self.mind.finder.close();
                }
                if page != Page::Import {
                    p.import.leave();
                }
                let inside = match page {
                    Page::Chats => p.chats.view(self),
                    Page::Chat => p.chat.view(self),
                    Page::Me => p.me.view(self),
                    Page::Vanish => {
                        // The room lies over the chat: it stays "on screen", so no alert comes for it.
                        p.chat.on_screen(self);
                        p.vanish.view(self)
                    }
                    Page::Pair => p.pair.view(self),
                    Page::Shared | Page::Dates | Page::Photos | Page::Bucket | Page::ThisOrThat | Page::Moods => p.shared.view(self, page),
                    Page::Letters => p.letters.view(self),
                    Page::Pet => p.pet.view(self),
                    Page::Map => p.map.view(self),
                    Page::Settings | Page::About => p.settings.view(self, page),
                    Page::ChangeCode => p.lock.change_code(self),
                    Page::ChangePassphrase => p.lock.change_passphrase(self),
                    Page::Import => p.import.view(self),
                    Page::Backup => p.backup.view(self),
                    Page::Language => {
                        let sol = self.clone();
                        p.language.view(self, "Save", move || sol.back())
                    }
                };
                let whole = if page.full() { inside } else { nav_bar(&self.nav, TABS, inside) };
                match p.buddy.over(self, page) {
                    Some(buddy) => stack((whole, buddy)),
                    None => whole,
                }
            }
        }
    }
}

// ---------------------------------------------------------------- pieces for all pages

/// A round button with a thin circle that does `act`. The area that takes the tap lies on top.
pub fn ring(path: &str, name: &str, act: impl Fn() + 'static) -> View {
    let p = theme::now();
    ring_on(path, name, (p.text, p.base), act)
}

/// The same in other colours: the icon and what it stands on.
pub fn ring_on(path: &str, name: &str, (ink, ground): (Color, Color), act: impl Fn() + 'static) -> View {
    let area = col(()).width(40.0).height(40.0).radius(20.0).alt(name).tooltip(name).on_click(act);
    stack((kit::ring(path, ink, ground), area)).width(40.0).height(40.0)
}

/// A page that scrolls, with its title and, below a tab, a way back. At most 640 wide on a computer.
pub fn page(sol: &Sol, offset: &Signal<f32>, name: &str, children: impl min_ui::IntoViews) -> View {
    let back = (!sol.page().is_tab()).then(|| {
        let sol = sol.clone();
        ring(kit::icons::BACK, "Back", move || sol.back())
    });
    scroll(offset, col((row((back, title(name))).gap(12.0), col(children).gap(14.0))).gap(18.0).pad_xy(18.0, 14.0).max_width(640.0)).grow()
}

/// Says plainly that a part is not there yet.
pub fn coming(name: &str, what: &str) -> View {
    col((title(name), text(what).color(theme::now().muted))).gap(12.0).padding(20.0).max_width(640.0)
}

/// Opens the window and runs Sol.
pub fn run(parts: Parts) {
    let sol = Sol::new(parts);
    let (leaving, back) = (sol.clone(), sol.clone());
    App::new("Sol").private().on_leave(move || leaving.left()).on_return(move || back.returned()).size(360.0, 640.0).theme(theme::wear(sol.look.get())).nav(&sol.nav).run(move || sol.view());
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes;

    #[test]
    fn every_page_has_its_own_path() {
        for p in Page::ALL {
            assert_eq!(Page::of(p.path()), p);
        }
        assert_eq!(Page::of("/nowhere"), Page::Chats);
        assert_eq!(Page::ALL.iter().filter(|p| p.is_tab()).count(), TABS.len());
    }

    #[test]
    fn locking_goes_back_to_the_cover_and_forgets_the_page() {
        let dir = crate::files::test_folder("ui-lock");
        let sol = Sol::new(fakes::parts(dir.clone()));
        assert_eq!(sol.screen(), Screen::Setup);
        sol.guard.code.set("482913").unwrap();
        assert_eq!(sol.screen(), Screen::Code);
        sol.open();
        assert_eq!(sol.screen(), Screen::MakePassphrase);
        sol.session.create("seven quiet green lamps").unwrap();
        sol.vault_opened();
        assert_eq!(sol.screen(), Screen::Home);
        sol.go(Page::ChangeCode);
        sol.draft.set("half a sentence".into());
        sol.lock();
        assert_eq!((sol.screen(), sol.page(), sol.nav.can_go_back()), (Screen::Code, Page::Chats, false));
        assert_eq!(sol.draft.get(), "half a sentence");
        sol.lock_fully();
        assert_eq!(sol.draft.get(), "");
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn four_tabs_and_the_conversation_has_the_window_to_itself() {
        assert_eq!(TABS.map(|t| t.1), ["Chats", "Shared", "Map", "Me"]);
        assert!(Page::Chat.full() && !Page::Chats.full() && !Page::Settings.full());
    }

    #[test]
    fn the_rows_lead_to_their_pages_and_the_count_goes_once_seen() {
        let (sol, chat, _) = with_contact("ui-rows");
        chat.hear("are you there?");
        let read = || sol.store().unwrap().meta(chats::READ_KEY).unwrap();
        let tap = |script: &str| {
            let view = sol.clone();
            App::new("t").size(360.0, 740.0).theme(theme::wear(sol.look.get())).nav(&sol.nav).render_after(move || view.view(), script).unwrap();
        };
        assert_eq!(read(), None);
        tap("click:Ann");
        assert_eq!(sol.page(), Page::Chat);
        // Drawing it with the end on screen is what counts as seen.
        tap("wait:30");
        tap("wait:30");
        // Written on another thread.
        let newest = sol.store().unwrap().latest(1).unwrap()[0].row.to_string();
        for _ in 0..500 {
            if read().as_ref() == Some(&newest) {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(10));
        }
        assert_eq!(read(), Some(newest));
        sol.back();
        assert_eq!(sol.page(), Page::Chats);
        tap("click:Letters");
        assert_eq!(sol.page(), Page::Letters);
    }

    #[test]
    fn the_keyboard_alone_opens_a_chat_and_goes_back() {
        let tap = |sol: &Sol, script: &str| {
            let view = sol.clone();
            App::new("t").size(360.0, 740.0).theme(theme::wear(sol.look.get())).nav(&sol.nav).render_after(move || view.view(), script).unwrap();
        };
        // A fresh start each time: other stops on the way search or lock.
        let found = (1..12).find_map(|n| {
            let (sol, _, _) = with_contact(&format!("ui-keys-{n}"));
            tap(&sol, &format!("{}key:Enter", "key:Tab; ".repeat(n)));
            (sol.page() == Page::Chat).then_some(sol)
        });
        let sol = found.expect("Tab never reaches the contact's row");
        // Back is the first thing on the page.
        tap(&sol, "key:Tab; key:Enter");
        assert_eq!(sol.page(), Page::Chats);
    }

    #[test]
    fn back_without_history_leads_to_the_tab() {
        let dir = crate::files::test_folder("ui-back");
        let sol = Sol::new(fakes::parts(dir));
        sol.nav.reset(Page::Letters.path());
        sol.back();
        assert_eq!(sol.page(), Page::Shared);
        sol.back();
        assert_eq!(sol.page(), Page::Shared);
    }

    /// Inside, with a made-up verified contact in place of the chat.
    fn with_contact(name: &str) -> (Sol, Arc<fakes::MemoryChat>, Arc<fakes::FakeDevice>) {
        let device = Arc::new(fakes::FakeDevice::default());
        let parts = Parts { device: device.clone(), ..fakes::parts(crate::files::test_folder(name)) };
        let sol = Sol::new(parts);
        sol.guard.code.set("482913").unwrap();
        sol.session.create("seven quiet green lamps").unwrap();
        let chat = Arc::new(fakes::MemoryChat::with_contact(sol.store().unwrap(), sol.parts.clock.clone(), "Ann"));
        sol.session.put_chat(chat.clone());
        sol.open();
        (sol, chat, device)
    }

    fn draw(sol: &Sol) -> Vec<u32> {
        let view = sol.clone();
        App::new("t").size(360.0, 740.0).theme(theme::wear(sol.look.get())).nav(&sol.nav).render(move || view.view(), 1.0).0
    }

    #[test]
    fn a_nudge_shows_on_any_page_and_is_not_felt_twice() {
        let (sol, _, device) = with_contact("ui-nudge");
        sol.go(Page::About);
        let before = draw(&sol);
        sol.events.lock().unwrap().push(ChatEvent::Touch);
        assert!(draw(&sol) != before, "nothing showed the nudge");
        sol.go(Page::Chat);
        draw(&sol);
        // The chat vibrates when the nudge comes in; the screens must not do it again.
        assert_eq!(device.buzzed.load(std::sync::atomic::Ordering::SeqCst), 0);
    }

    #[test]
    fn the_vanish_room_counts_as_the_chat_being_on_screen() {
        let (sol, chat, _) = with_contact("ui-vanish-active");
        let on = || chat.active.load(std::sync::atomic::Ordering::SeqCst);
        // The list of chats is not the chat: a message there may still raise an alert.
        draw(&sol);
        assert!(!on());
        sol.go(Page::Chat);
        draw(&sol);
        assert!(on());
        sol.go(Page::Vanish);
        // Longer than it takes to notice that a page is gone.
        for _ in 0..20 {
            draw(&sol);
            std::thread::sleep(std::time::Duration::from_millis(100));
            assert!(on(), "the chat took the vanish room for being away");
        }
        sol.go(Page::About);
        for _ in 0..20 {
            draw(&sol);
            std::thread::sleep(std::time::Duration::from_millis(100));
        }
        assert!(!on());
    }
}
