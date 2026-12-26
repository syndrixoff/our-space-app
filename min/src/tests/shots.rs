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

/// Saves pictures of the main pages to `target/work/shots`, to look at. Not a check.
#[test]
#[ignore]
fn pictures() {
    let out = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("target/work/shots");
    std::fs::create_dir_all(&out).unwrap();
    let save = |name: &str, (pixels, w, h): (Vec<u32>, usize, usize)| {
        let mut ppm = format!("P6 {w} {h} 255\n").into_bytes();
        ppm.extend(pixels.iter().flat_map(|p| [(p >> 16) as u8, (p >> 8) as u8, *p as u8]));
        std::fs::write(out.join(format!("{name}.ppm")), ppm).unwrap();
    };
    let start = |sol: &Sol, look: Look, script: &str| {
        let (nav, sol) = (sol.nav.clone(), sol.clone());
        App::new("t").size(390.0, 800.0).theme(theme::wear(look)).nav(&nav).render_after(move || sol.view(), script).unwrap()
    };
    for mode in [Mode::Light, Mode::Dark] {
        let look = Look { mode, ..Look::default() };
        let dir = crate::files::test_folder(&format!("pictures-{mode:?}"));
        let sol = Sol::new(fakes::parts(dir.clone()));
        save(&format!("{mode:?}-0-language"), start(&sol, look, "click:Hindi"));
        sol.prefs.set(crate::ui::language::KEY, Some("hi")).unwrap();
        save(&format!("{mode:?}-1-code"), start(&sol, look, ""));
        sol.guard.code.set("482913").unwrap();
        save(&format!("{mode:?}-2-enter"), start(&sol, look, ""));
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
        for page in [Page::Chats, Page::Chat, Page::Me, Page::Shared, Page::Settings, Page::Vanish, Page::Pet, Page::Map] {
            sol.go(page);
            save(&format!("{mode:?}-3-{page:?}"), start(&sol, Look { accent: if page == Page::Settings { 2 } else { 0 }, ..look }, ""));
        }
        std::fs::remove_dir_all(dir).unwrap();
    }
}
