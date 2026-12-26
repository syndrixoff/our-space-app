//! Draws the pages without a window, on a phone and a computer, and checks that nothing is empty.

use min_ui::prelude::*;

use crate::api::fakes;
use crate::theme::{self, Look, Mode, STYLES};
use crate::ui::{Page, Sol};

/// Draws Sol at `page` in a look and gives the pixels.
fn draw(name: &str, look: Look, size: (f32, f32), page: Page) -> (Vec<u32>, usize, usize) {
    let dir = crate::files::test_folder(&format!("shot-{name}"));
    let sol = Sol::new(fakes::parts(dir.clone()));
    sol.guard.code.set("482913").unwrap();
    sol.session.create("seven quiet green lamps").unwrap();
    sol.open();
    sol.welcome_over();
    sol.go(page);
    let drawn = App::new("t").size(size.0, size.1).theme(theme::wear(look)).nav(&sol.nav.clone()).render(move || sol.view(), 1.0);
    std::fs::remove_dir_all(dir).unwrap();
    drawn
}

fn colours(pixels: &[u32]) -> usize {
    pixels.iter().collect::<std::collections::HashSet<_>>().len()
}

#[test]
fn every_page_draws_on_a_phone() {
    for page in Page::ALL {
        let (pixels, w, h) = draw(&format!("{page:?}"), Look::default(), (360.0, 740.0), page);
        assert_eq!((w, h), (360, 740));
        assert!(colours(&pixels) > 20, "{page:?} is empty");
    }
}

#[test]
fn the_settings_draw_in_every_style_on_a_computer() {
    for (i, (style, name)) in STYLES.into_iter().enumerate() {
        let mode = if i % 2 == 0 { Mode::Light } else { Mode::Dark };
        let (pixels, ..) = draw(name, Look { style, mode, accent: i % theme::ACCENTS.len() }, (1000.0, 640.0), Page::Settings);
        assert!(colours(&pixels) > 8, "{name} is empty");
    }
}

/// Saves pictures of the main pages in every look to `target/work/shots`, to look at: two sheets a
/// look, `<Style>-<Mode>-a.jpg` and `-b.jpg`. `SHOTS=LiquidGlass-Dark` draws only the looks whose
/// name has these letters. Needs ImageMagick. Not a check.
#[test]
#[ignore]
fn pictures() {
    let out = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("target/work/shots");
    std::fs::create_dir_all(&out).unwrap();
    let only = std::env::var("SHOTS").unwrap_or_default();
    let looks: Vec<Look> = STYLES.iter().flat_map(|(style, _)| [Mode::Light, Mode::Dark].map(|mode| Look { style: *style, mode, accent: 0 })).filter(|l| format!("{:?}-{:?}", l.style, l.mode).contains(&only)).collect();
    let next = std::sync::atomic::AtomicUsize::new(0);
    std::thread::scope(|s| {
        for _ in 0..3 {
            s.spawn(|| {
                while let Some(look) = looks.get(next.fetch_add(1, std::sync::atomic::Ordering::SeqCst)) {
                    sheets(*look, &out);
                }
            });
        }
    });
}

/// The two sheets of one look. From the left, a: Chats, Chat, Me, Shared, Settings, the code that
/// opens the app. b: Vanish, Pet, Map, Pair, Letters, choosing a code.
fn sheets(look: Look, out: &std::path::Path) {
    let name = format!("{:?}-{:?}", look.style, look.mode);
    let dir = crate::files::test_folder(&format!("pictures-{name}"));
    let sol = Sol::new(fakes::parts(dir.clone()));
    sol.look.set(look);
    let picture = |part: &str| {
        let (nav, sol) = (sol.nav.clone(), sol.clone());
        let (pixels, w, h) = App::new("t").size(390.0, 800.0).theme(theme::wear(look)).nav(&nav).render_after(move || sol.view(), "").unwrap();
        let mut ppm = format!("P6 {w} {h} 255\n").into_bytes();
        ppm.extend(pixels.iter().flat_map(|p| [(p >> 16) as u8, (p >> 8) as u8, *p as u8]));
        std::fs::write(out.join(format!("{name}-{part}.ppm")), ppm).unwrap();
    };
    sol.prefs.set(crate::ui::language::KEY, Some("en")).unwrap();
    picture("b6");
    sol.guard.code.set("482913").unwrap();
    picture("a6");
    sol.session.create("seven quiet green lamps").unwrap();
    let chat = std::sync::Arc::new(fakes::MemoryChat::with_contact(sol.store().unwrap(), sol.parts.clock.clone(), "Mithu"));
    sol.session.put_chat(chat.clone());
    sol.open();
    sol.welcome_over();
    sol.store().unwrap().commit(vec![crate::api::Change::SetMeta(crate::api::meta::MY_NAME.into(), Some("Johan".into()))]).unwrap();
    chat.hear("Hey! Did you get the files for tomorrow?");
    crate::api::Chat::send(&*chat, "Yes, all of them. Looks good to me.", None).unwrap();
    chat.hear("Great. Ten o'clock then?");
    chat.hear("I'll bring the slides and two coffees, so don't stop on the way.");
    crate::api::Chat::care(&*chat, crate::api::Care::Adopt, Some(crate::api::Species::Bunny), Some("Mochi")).unwrap();
    // The pet beside the pages learns the size of the window from a first drawing.
    picture("a1");
    let pages = [("a1", Page::Chats), ("a2", Page::Chat), ("a3", Page::Me), ("a4", Page::Shared), ("a5", Page::Settings), ("b1", Page::Vanish), ("b2", Page::Pet), ("b3", Page::Map), ("b4", Page::Pair), ("b5", Page::Letters)];
    for (part, page) in pages {
        sol.go(page);
        picture(part);
    }
    for sheet in ["a", "b"] {
        let parts: Vec<_> = (1..=6).map(|i| out.join(format!("{name}-{sheet}{i}.ppm"))).collect();
        let done = std::process::Command::new("montage").args(&parts).args(["-tile", "6x1", "-geometry", "+8+8", "-background", "#888", "-quality", "92"]).arg(out.join(format!("{name}-{sheet}.jpg"))).status();
        assert!(done.is_ok_and(|s| s.success()), "montage of {name}-{sheet}");
        parts.iter().for_each(|p| std::fs::remove_file(p).unwrap());
    }
    std::fs::remove_dir_all(dir).unwrap();
}
