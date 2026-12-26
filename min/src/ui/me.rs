//! The last tab: who you are here, then SOS, settings and locking as grouped rows.

use min_ui::prelude::*;

use crate::api::meta;
use crate::theme;
use crate::ui::kit::{self, icons};
use crate::ui::{Page, Sol};

pub struct MePage {
    offset: Signal<f32>,
}

impl MePage {
    pub fn new(_sol: &Sol) -> Self {
        MePage { offset: Signal::new(0.0) }
    }

    pub fn view(&self, sol: &Sol) -> View {
        let p = theme::now();
        let name = sol.store().ok().and_then(|s| s.meta(meta::MY_NAME).ok().flatten()).filter(|n| !n.trim().is_empty()).unwrap_or_else(|| "Me".into());
        let status = sol.chat().ok().map(|c| c.status());
        let paired = status.as_ref().filter(|s| s.contact.is_some());
        let about = paired.map_or_else(|| "No contact yet".into(), |s| format!("Connected with {}", kit::clip(&s.name, 18)));
        let go = |page: Page| {
            let sol = sol.clone();
            move || sol.go(page)
        };
        let profile = row((
            kit::avatar(&name, 56.0),
            col((text(kit::clip(&name, 20)).size(19.0).bold().color(p.text), text(about).size(13.0).color(p.muted))).gap(3.0).grow(),
            icon(kit::CHEVRON).size(14.0).color(p.muted),
        ))
        .gap(14.0)
        .pad_xy(14.0, 14.0)
        .bg(p.surface)
        .radius(p.radius)
        .on_click(go(Page::Pair));
        let (now, fully) = (sol.clone(), sol.clone());
        let body = col((
            row((col(()).width(0.0), title("Me"))),
            profile,
            kit::group(vec![kit::entry(icons::SOS, p.sos, "SOS", "Hold to call for help", None).on_click(go(Page::Map))]),
            kit::group(vec![
                kit::entry(icons::SETTINGS, kit::hue(6), "Settings", "Colours, privacy, history", None).on_click(go(Page::Settings)),
                kit::entry(icons::INFO, kit::hue(0), "About Sol", "", None).on_click(go(Page::About)),
            ]),
            kit::group(vec![
                kit::entry(icons::LOCK, kit::hue(1), "Lock now", "Your code opens it again", None).on_click(move || now.lock()),
                kit::entry(icons::LOCK, p.sos, "Lock fully", "Needs the passphrase next time", None).on_click(move || fully.lock_fully()),
            ]),
        ))
        .gap(14.0)
        .pad_xy(18.0, 14.0)
        .max_width(640.0);
        scroll(&self.offset, body).grow()
    }
}
