//! Settings: how Sol looks, how it hides and locks, what is shared, history, and About.


use min_ui::prelude::*;

use crate::ui::signal::Signal;
use min_ui::Field;

use crate::api::{meta, Alert, Change, Permit};
use crate::chat::live;
use crate::map::{self, EMERGENCY};
use crate::platform::{alerts, peek::{self, Peek}};
use crate::theme::{self, Look, Mode};
use crate::ai::fetch::{Fetch, Stand};
use crate::ui::kit::icons;
use crate::ui::{self, kit, Page, Sol};

/// A switch, and what was last kept of it.
#[derive(Clone)]
struct Switch {
    on: Signal<bool>,
    kept: Signal<bool>,
}

impl Switch {
    fn new(on: bool) -> Self {
        Switch { on: Signal::new(on), kept: Signal::new(on) }
    }
    /// The new value, once, after it was flipped.
    fn flipped(&self) -> Option<bool> {
        let on = self.on.get();
        (on != self.kept.get()).then(|| {
            self.kept.set(on);
            on
        })
    }
    fn view(&self, name: &str, about: &str) -> View {
        row((col((text(name).medium(), text(about).muted())).gap(2.0).grow(), toggle(&self.on).alt(name))).gap(12.0)
    }
}

pub struct SettingsPage {
    offset: Signal<f32>,
    live: Switch,
    direct: Switch,
    peek: Switch,
    number: Signal<String>,
    number_note: Signal<String>,
}

/// Writes a small value of the vault away from the window's thread.
fn keep_meta(sol: &Sol, key: &'static str, value: Option<String>) {
    let Ok(store) = sol.store() else { return toast("Unlock first.") };
    background(move || store.commit(vec![Change::SetMeta(key.into(), value)]), |kept| {
        if let Err(e) = kept {
            toast(format!("Could not keep that: {e}"));
        }
    });
}

/// A group of settings under its small name.
fn section(name: &str, children: Vec<View>) -> View {
    let p = theme::now();
    col((label(name).pad_xy(14.0, 0.0), col(children).gap(12.0).padding(14.0).bg(p.surface).radius(p.radius))).gap(6.0)
}

/// A row that leads to a page, with a line that says what is there.
fn leads(sol: &Sol, name: &str, about: &str, page: Page) -> View {
    let p = theme::now();
    let sol = sol.clone();
    let words = col((text(name).medium().color(p.text), text(about).size(13.0).color(p.muted))).gap(2.0).grow();
    row((words, icon(kit::CHEVRON).size(14.0).color(p.muted))).gap(12.0).on_click(move || sol.go(page))
}

impl SettingsPage {
    pub fn new(sol: &Sol) -> Self {
        let store = sol.store().ok();
        let small = |key| store.as_ref().and_then(|s| s.meta(key).ok().flatten());
        SettingsPage {
            offset: Signal::new(0.0),
            live: Switch::new(sol.prefs.get(live::KEY).as_deref() != Some("0")),
            direct: Switch::new(small(meta::DIRECT_CALLS).as_deref() != Some("0")),
            peek: Switch::new(sol.prefs.get(peek::KEY).as_deref() == Some("1")),
            number: Signal::new(small(meta::EMERGENCY_NUMBER).unwrap_or_default()),
            number_note: Signal::new(String::new()),
        }
    }

    /// `page` is `Settings` or `About`.
    pub fn view(&self, sol: &Sol, page: Page) -> View {
        if page == Page::About {
            return ui::page(sol, &self.offset, "About Sol", about());
        }
        self.apply(sol);
        let mut parts = vec![self.privacy(sol), self.look(sol)];
        parts.extend(sol.store().is_ok().then(|| self.sos(sol)));
        let now = crate::ui::language::chosen(sol).map_or("Not chosen yet", |l| l.2);
        parts.push(section("Language", vec![leads(sol, now, "For voice features. Sol's own words are in English for now.", Page::Language)]));
        parts.extend(all_models(sol));
        parts.push(voice_text(sol));
        parts.push(free_talk(sol));
        parts.push(less_noise(sol));
        parts.push(pet_words(sol));
        parts.push(photo_search(sol));
        parts.extend([alerts_text(), data(sol), lock(sol), section("About", vec![leads(sol, "About Sol", "Version, the people who made it, and the licence.", Page::About)])]);
        ui::page(sol, &self.offset, "Settings", parts)
    }

    /// Keeps what was flipped since the last time.
    fn apply(&self, sol: &Sol) {
        if let Some(on) = self.live.flipped() {
            if let Err(e) = sol.prefs.set(live::KEY, (!on).then_some("0")) {
                toast(format!("Could not keep that: {e}."));
            }
        }
        if let Some(on) = self.direct.flipped() {
            keep_meta(sol, meta::DIRECT_CALLS, (!on).then(|| "0".into()));
        }
        if let Some(on) = self.peek.flipped() {
            if let Err(e) = Peek::new(&sol.parts, sol.prefs.clone()).set(on) {
                toast(format!("Could not keep that: {e}."));
            }
            if on && sol.parts.camera.permit() != Permit::Granted {
                // Without the camera it stays off.
                let off = self.peek.on.sender();
                sol.parts.camera.ask(Box::new(move |yes| {
                    if !yes {
                        off.send(false);
                    }
                }));
            }
        }
    }


    fn privacy(&self, sol: &Sol) -> View {
        let mut rows = vec![
            leads(sol, "Change code", "The digits you type to open Sol.", Page::ChangeCode),
            leads(sol, "Change passphrase", "It unlocks your messages after a restart of the phone or of Sol.", Page::ChangePassphrase),
            self.live.view("Online, typing & seen", "Share them with your contact. Off means neither of you sees the other's."),
        ];
        if sol.store().is_ok() {
            rows.push(self.direct.view("Direct calls", "Faster, but your contact can see your IP address."));
        }
        if Peek::new(&sol.parts, sol.prefs.clone()).possible() {
            rows.push(self.peek.view("Catch who's peeking", "3 wrong codes or passphrases in a row take a quiet front camera photo and send it to your contact as a warning."));
        }
        section("Privacy and security", rows)
    }

    /// Accent, light or dark, and style, with a picture of the choice. Kept and worn at once.
    fn look(&self, sol: &Sol) -> View {
        let chosen = sol.look.get();
        let take = |look: Look| {
            let sol = sol.clone();
            move || match look.save(&sol.prefs) {
                Ok(()) => {
                    sol.look.set(look);
                    min_ui::set_theme(theme::wear(look));
                }
                Err(e) => toast(format!("Could not keep the look: {e}.")),
            }
        };
        let pick = |name: &str, look: Look, on: bool| {
            let b = button(name).on_click(take(look));
            if on { b.primary() } else { b }
        };
        let accents: Vec<View> = theme::ACCENTS
            .iter()
            .enumerate()
            .map(|(i, &(name, day, night))| {
                // The first is the style's own, which is violet only in the flat one.
                let own = i == 0 && chosen.style != theme::FLAT;
                let colour = if own { theme::palette(Look { accent: 0, ..chosen }).accent } else { Color::hex(if chosen.dark() { night } else { day }) };
                let name = if own { "Own" } else { name };
                let mark = (i == chosen.accent).then(|| icon(icons::CHECK).size(18.0).color(theme::text_on(colour)));
                col((
                    col(mark).center().align(Align::Center).width(44.0).height(44.0).radius(22.0).bg(colour),
                    text(name).size(12.0).color(theme::now().muted).center(),
                ))
                .gap(4.0)
                .align(Align::Center)
                .on_click(take(Look { accent: i, ..chosen }))
            })
            .collect();
        let styles: Vec<View> = theme::STYLES.iter().map(|&(style, name)| pick(name, Look { style, ..chosen }, style == chosen.style)).collect();
        let modes: Vec<View> = theme::MODES.iter().map(|&(mode, name)| pick(name, Look { mode, ..chosen }, mode == chosen.mode).grow()).collect();
        let mut rows = vec![preview(chosen), label("Accent colour"), grid(4, accents).gap(10.0), label("Light or dark"), row(modes).gap(8.0), label("Style"), grid_fit(130.0, styles).gap(8.0)];
        if chosen.mode == Mode::System {
            rows.push(text("The app cannot see the system's setting yet, so System is dark for now.").muted());
        }
        section("Personalise", rows)
    }

    /// The number SOS opens the dialler with.
    fn sos(&self, sol: &Sol) -> View {
        let (sol2, number, note) = (sol.clone(), self.number.clone(), self.number_note.clone());
        let save = move || {
            let typed = number.get().trim().to_string();
            let clean = if typed.is_empty() { None } else { map::clean_number(&typed, true) };
            if !typed.is_empty() && clean.is_none() {
                return note.set("Type a phone number of 3 to 15 digits.".into());
            }
            number.set(clean.clone().unwrap_or_default());
            note.set(format!("SOS will use {}.", clean.as_deref().unwrap_or(EMERGENCY)));
            keep_meta(&sol2, meta::EMERGENCY_NUMBER, clean);
        };
        let enter = save.clone();
        section("SOS", vec![
            text(format!("The emergency number. Empty means {EMERGENCY}. An SOS opens the phone's dialler with it after 5 seconds; you press call.")).muted(),
            row((input(&self.number, EMERGENCY).field(Field::Phone).grow().on_submit(enter), button("Save number").on_click(save))).gap(8.0),
            col(Some(self.number_note.get()).filter(|n| !n.is_empty()).map(|n| text(n).muted())),
        ])
    }
}

/// A small picture of a look: the page, two messages and a button, in its colours and shapes.
fn preview(look: Look) -> View {
    let p = theme::palette(look);
    let name = theme::STYLES[look.style_index()].1;
    canvas(move |c| {
        let w = c.width;
        c.rect(0.0, 0.0, w, 150.0, p.radius, p.room);
        c.text(14.0, 12.0, 17.0, p.on_room, name);
        c.text(14.0, 34.0, 12.0, p.room_muted, "Preview");
        let r = p.radius.min(16.0);
        let mut bubble = |x: f32, y: f32, width: f32, fill: Color, ink: Color, words: &str| {
            c.rect(x, y, width, 30.0, r, fill);
            c.text(x + 12.0, y + 6.0, 13.0, ink, words);
        };
        bubble(14.0, 62.0, 114.0, p.theirs, p.on_theirs, "See you at six?");
        bubble(w - 94.0, 102.0, 80.0, p.mine, p.on_mine, "Yes, sure");
    })
    .height(150.0)
    .alt("Preview of the chosen look")
}

fn alerts_text() -> View {
    let (_, words) = alerts::words(Alert::Message);
    section("Messages and alerts", vec![
        text(format!("An alert only says \"{words}\". It never names a person or a message.")).muted(),
        text("Messages arrive while Sol runs, also locked and out of sight. After a restart they wait until you enter your passphrase.").muted(),
    ])
}

/// All models at once, while one of them is not there.
fn all_models(sol: &Sol) -> Option<View> {
    let all = [sol.ears.files.clone(), sol.ears.turn_files.clone(), sol.ears.cleaner_files.clone(), sol.mind.files.clone(), sol.mind.sight.clone()];
    let waiting: Vec<Fetch> = all.iter().filter(|f| matches!(f.stand(), Stand::Missing | Stand::Stopped(_))).cloned().collect();
    if waiting.len() < 2 {
        return None;
    }
    let size = Fetch::megabytes_of(&waiting.iter().collect::<Vec<_>>());
    let wake = sol.woken.sender();
    let start = move || {
        for f in &waiting {
            let wake = wake.clone();
            f.get(move || wake.send(()));
        }
        wake.send(());
    };
    Some(section("Models on this device", vec![
        text("Speech to text, taking out noise, the pet's words and memory, and the search in photos. They run on this device; nothing is sent anywhere. Best on Wi-Fi.").muted(),
        button(format!("Download all, {size} MB")).primary().on_click(start),
    ]))
}

/// The model that writes down what voice messages say.
fn voice_text(sol: &Sol) -> View {
    let ears = sol.ears.clone();
    let about = "The Whisper model writes them down on this device; nothing is sent anywhere.";
    let ready = "Ready. Tap \"Show words\" under a voice message, or hold the microphone while you talk. It listens for the language you chose, and can be wrong: least often in English, more often in Indian languages.";
    model(sol, "Voice messages as text", about, ready, &sol.ears.files, move || ears.remove())
}

/// The model that hears when somebody is done speaking.
fn free_talk(sol: &Sol) -> View {
    let files = sol.ears.turn_files.clone();
    let about = "Hears when you begin to speak and when you are done, on this device; nothing is sent anywhere. With it and \"Voice messages as text\" you can talk with the pet without holding the microphone.";
    let ready = "Ready. In the pet's house, tap the microphone and just talk; tap it again to stop.";
    model(sol, "Talking without holding the button", about, ready, &sol.ears.turn_files, move || files.remove())
}

/// The model that takes noise out of recordings.
fn less_noise(sol: &Sol) -> View {
    let files = sol.ears.cleaner_files.clone();
    let about = "Takes noise out of a voice message before you send it, on this device; nothing is sent anywhere.";
    let ready = "Ready. While you record a voice message, tap \"Clean\" instead of the send button. A long message takes a while.";
    model(sol, "Voice messages without noise", about, ready, &sol.ears.cleaner_files, move || files.remove())
}

/// The model with which the pet talks.
fn pet_words(sol: &Sol) -> View {
    let mind = sol.mind.clone();
    let about = "A small language model of its own lets the pet answer you and choose its animations, on this device; nothing is sent anywhere.";
    model(sol, "Talking with the pet", about, "Ready. Open the pet's house and say something. It can be wrong, and it is no help in an emergency.", &sol.mind.files, move || mind.remove())
}

/// The model that finds photos by what they show.
fn photo_search(sol: &Sol) -> View {
    let mind = sol.mind.clone();
    let about = "Type what a photo shows, like \"blue flowers\", into the search of your chats. The model looks at your photos on this device; nothing is sent anywhere.";
    let ready = "Ready. New photos are looked at while the search is open, the newest first. With \"Voice messages as text\" it finds voice messages by what they are about, too.";
    model(sol, "Search photos by what they show", about, ready, &sol.mind.sight, move || mind.remove_sight())
}

/// Getting and removing one of the models that run on this device.
fn model(sol: &Sol, name: &str, about: &str, ready: &str, files: &Fetch, remove: impl Fn() + Clone + 'static) -> View {
    let (get, wake) = (files.clone(), sol.woken.sender());
    let start = move || {
        let wake = wake.clone();
        get.get(move || wake.send(()));
    };
    let again = sol.woken.clone();
    let remove = move || {
        remove();
        again.set(());
    };
    let size = files.megabytes();
    let below = match files.stand() {
        Stand::Missing => col((text(format!("{about} Downloading it takes {size} MB, best on Wi-Fi.")).muted(), button(format!("Download {size} MB")).primary().on_click(start))),
        Stand::Getting(done) => col((
            text(format!("Downloading… {done}%. Sol must stay connected; it goes on where it stopped.")).muted(),
            progress(f32::from(done) / 100.0),
            button("Cancel").on_click(remove),
        )),
        Stand::Stopped(why) => col((text(format!("The download stopped. {why}")).color(theme::now().warn), row((button("Go on").primary().grow().on_click(start), button("Remove").grow().on_click(remove))).gap(8.0))),
        Stand::Ready => col((text(ready).muted(), button("Remove").on_click(remove))),
    };
    section(name, vec![below.gap(12.0)])
}

fn data(sol: &Sol) -> View {
    section("History", vec![
        leads(sol, "Import a chat", "From WhatsApp or Instagram, each message at its own time.", Page::Import),
        leads(sol, "Back up or restore", "One encrypted file that you can keep anywhere.", Page::Backup),
    ])
}

fn lock(sol: &Sol) -> View {
    let now = sol.clone();
    section("Lock", vec![
        button("Lock now").primary().on_click(move || now.lock()),
        text("Your code opens it again. Sol also locks when you leave it, and when nothing was touched for two minutes.").muted(),
    ])
}

/// Who made it, and the licence. These stay.
const ABOUT: [&str; 8] = [
    "By Mithun Kumar, with Haripriyan R and SYNDRIX.",
    "Author: Mithun Kumar (github.com/Mithunjagan).",
    "Co-author: Haripriyan R (github.com/haripriyanr).",
    "Contributor and publisher: SYNDRIX (github.com/syndrixoff, www.syndrix.tech).",
    "Its locks and the way two devices talk follow Crypto Pigeon.",
    "Free software under the GNU General Public License, version 3 (GPL v3). The Signal libraries inside it are under the GNU Affero GPL, version 3 (AGPL v3), so its terms hold for the whole app too. You may use, study, change and share it under those licences. It comes with no warranty.",
    "Whoever gives you this app must also give you its source code. Ask them, or see www.syndrix.tech.",
    "It has not had an outside security review.",
];

fn about() -> Vec<View> {
    let mut lines = vec![text(concat!("Version ", env!("CARGO_PKG_VERSION"), ". Built with the Min UI SDK."))];
    lines.extend(ABOUT.map(text));
    lines
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes;

    fn open(name: &str) -> (Sol, std::path::PathBuf) {
        let dir = crate::files::test_folder(name);
        let sol = Sol::new(fakes::parts(dir.clone()));
        sol.guard.code.set("482913").unwrap();
        sol.open();
        sol.go(Page::Settings);
        (sol, dir)
    }

    /// The settings alone, so that no vault is needed to tap on them.
    fn draw(sol: &Sol, script: &str) {
        let (page, view) = (SettingsPage::new(sol), sol.clone());
        App::new("t").size(360.0, 4000.0).theme(theme::wear(sol.look.get())).render_after(move || page.view(&view, Page::Settings), script).unwrap();
    }

    #[test]
    fn the_credits_and_the_licence_stay() {
        let all = ABOUT.join(" ");
        for must in ["Mithun Kumar", "Haripriyan R", "SYNDRIX", "(GPL v3)", "AGPL v3", "source code"] {
            assert!(all.contains(must), "{must}");
        }
    }

    #[test]
    fn a_style_is_chosen_by_tapping() {
        let (sol, dir) = open("settings-look");
        draw(&sol, "click:Teal; click:Bauhaus; click:Light");
        assert_eq!(sol.look.get(), Look { style: StyleId::Bauhaus, mode: Mode::Light, accent: 2 });
        assert_eq!(Look::load(&sol.prefs), sol.look.get());
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_flipped_switch_is_kept_once() {
        let (sol, dir) = open("settings-switch");
        let page = SettingsPage::new(&sol);
        page.apply(&sol);
        assert_eq!(sol.prefs.get(live::KEY), None);
        page.live.on.set(false);
        page.peek.on.set(true);
        page.apply(&sol);
        assert_eq!(sol.prefs.get(live::KEY).as_deref(), Some("0"));
        assert_eq!(sol.prefs.get(peek::KEY).as_deref(), Some("1"));
        assert_eq!(page.live.flipped(), None);
        let again = SettingsPage::new(&sol);
        assert_eq!((again.live.on.get(), again.peek.on.get(), again.direct.on.get()), (false, true, true));
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn the_one_lock_from_settings() {
        let (sol, dir) = open("settings-lock");
        sol.draft.set("half".into());
        draw(&sol, "click:Lock now");
        assert_eq!(sol.draft.get(), "half", "the keys stay, so the code is enough to come back");
        assert_eq!(sol.screen(), crate::guard::route::Screen::Code);
        std::fs::remove_dir_all(dir).unwrap();
    }
}
