//! The pieces of the flat list layout: avatars, icon tiles, rows, groups and unread badges.

use min_ui::prelude::*;

use crate::ui::signal::Signal;

use crate::theme;

pub const CHEVRON: &str = "M8.6 5.4L10 4l8 8-8 8-1.4-1.4L13.800 12z";

pub mod icons {
    pub const BACK: &str = "M15.400 5.400L14 4l-8 8 8 8 1.400-1.400L8.800 12z";
    pub const MORE: &str = "M5 10a2 2 0 1 0 0 4a2 2 0 1 0 0-4zM12 10a2 2 0 1 0 0 4a2 2 0 1 0 0-4zM19 10a2 2 0 1 0 0 4a2 2 0 1 0 0-4z";
    pub const CHAT: &str = "M5 3h14a3 3 0 0 1 3 3v8a3 3 0 0 1-3 3h-7l-6 5v-5H5a3 3 0 0 1-3-3V6a3 3 0 0 1 3-3z";
    pub const SHARED: &str = "M4 3h6a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1zM14 3h6a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1h-6a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1zM4 13h6a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1v-6a1 1 0 0 1 1-1zM14 13h6a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1h-6a1 1 0 0 1-1-1v-6a1 1 0 0 1 1-1z";
    pub const MAP: &str = "M9 3L3 5.5V21l6-2.5zM10.5 3v15.5l4 2.5V5.5zM16 5.5V21l5-2.5V3z";
    pub const ME: &str = "M12 3a4.5 4.5 0 1 1 0 9a4.5 4.5 0 1 1 0-9zM3 21c0-4.400 4-7 9-7s9 2.600 9 7z";
    pub const PAW: &str = "M12 11c3.2 0 6.5 3.6 6.5 6.8 0 2-1.4 3.2-3.2 3.2-1.3 0-2.1-.7-3.3-.7s-2 .7-3.3 .7c-1.8 0-3.2-1.2-3.2-3.2C5.5 14.6 8.8 11 12 11zM8.5 2.5a2.2 2.9 0 1 1 0 5.8a2.2 2.9 0 1 1 0-5.8zM15.5 2.5a2.2 2.9 0 1 1 0 5.8a2.2 2.9 0 1 1 0-5.8zM4 7.8a2 2.6 0 1 1 0 5.2a2 2.6 0 1 1 0-5.2zM20 7.8a2 2.6 0 1 1 0 5.2a2 2.6 0 1 1 0-5.2z";
    pub const CLOCK: &str = "M12 2a10 10 0 1 1 0 20a10 10 0 1 1 0-20zM11 6v7.400l5 3 1-1.700-4-2.400V6z";
    pub const LETTER: &str = "M3 5h18l-9 7.500zM3 7.500l9 7.500 9-7.500V19H3z";
    pub const CALENDAR: &str = "M7 2h2v3h6V2h2v3h4v16H3V5h4zM5 10v9h14v-9z";
    pub const PHOTO: &str = "M3 4h18v16H3zM5 18h14l-4.500-6-3.500 4.500-2.500-3zM8 7a2 2 0 1 0 0 4a2 2 0 1 0 0-4z";
    pub const LIST: &str = "M3 5h3v3H3zM9 5.500h12v2H9zM3 11h3v3H3zM9 11.500h12v2H9zM3 17h3v3H3zM9 17.500h12v2H9z";
    pub const CHOICE: &str = "M3 7l5-4v3h8v2H8v3zM21 17l-5 4v-3H8v-2h8v-3z";
    pub const MOOD: &str = "M12 2a10 10 0 1 1 0 20a10 10 0 1 1 0-20zM8.500 8a1.500 1.500 0 1 0 0 3a1.500 1.500 0 1 0 0-3zM15.500 8a1.500 1.500 0 1 0 0 3a1.500 1.500 0 1 0 0-3zM7 14c1 2.500 3 3.500 5 3.500s4-1 5-3.500z";
    pub const SOS: &str = "M12 2l10 18H2zM11 9v5h2V9zM11 16v2h2v-2z";
    pub const SETTINGS: &str = "M3 5h9v2H3zM18 5h3v2h-3zM15 3a3 3 0 1 1 0 6a3 3 0 1 1 0-6zM3 11h3v2H3zM12 11h9v2h-9zM9 9a3 3 0 1 1 0 6a3 3 0 1 1 0-6zM3 17h9v2H3zM18 17h3v2h-3zM15 15a3 3 0 1 1 0 6a3 3 0 1 1 0-6z";
    pub const LOCK: &str = "M7 10V8a5 5 0 0 1 10 0v2h2v11H5V10zM9 10h6V8a3 3 0 0 0-6 0z";
    pub const INFO: &str = "M12 2a10 10 0 1 1 0 20a10 10 0 1 1 0-20zM11 10v7h2v-7zM11 6.500v2h2v-2z";
    pub const SEARCH: &str = "M10 3a7 7 0 0 1 5.600 11.200l5.400 5.400-1.400 1.400-5.400-5.400A7 7 0 1 1 10 3zm0 2a5 5 0 1 0 0 10a5 5 0 1 0 0-10z";
    pub const MIC: &str = "M12 2a3 3 0 0 1 3 3v6a3 3 0 0 1-6 0V5a3 3 0 0 1 3-3zM5 11h2a5 5 0 0 0 10 0h2a7 7 0 0 1-6 6.900V21h-2v-3.100A7 7 0 0 1 5 11z";
    pub const SMILE: &str = "M12 2a10 10 0 1 1 0 20a10 10 0 1 1 0-20zm0 2a8 8 0 1 0 0 16a8 8 0 1 0 0-16zM8.500 8.500a1.300 1.300 0 1 1 0 2.600a1.300 1.300 0 1 1 0-2.600zM15.500 8.500a1.300 1.300 0 1 1 0 2.600a1.300 1.300 0 1 1 0-2.600zM7.500 14h9c-.8 2-2.500 3.200-4.500 3.200S8.300 16 7.500 14z";
    pub const CALL: &str = "M6 3l4 1 1 5-3 1.500c1.200 2.600 3 4.400 5.500 5.500L15 13l5 1 1 4-3 3C10 21 3 14 3 6z";
    pub const CHECK: &str = "M9.500 17.200L4.300 12l1.700-1.700 3.500 3.500 8.500-8.500L19.700 7z";
    pub const GLOBE: &str = "M12 2a10 10 0 1 1 0 20a10 10 0 1 1 0-20zM8 11h8c-.1-3.600-1.900-7-4-7s-3.900 3.400-4 7zM8 13c.1 3.600 1.900 7 4 7s3.900-3.400 4-7zM4.100 11h2c.1-2.200.6-4.200 1.500-5.900A8 8 0 0 0 4.100 11zM19.900 11a8 8 0 0 0-3.500-5.900c.9 1.700 1.400 3.700 1.500 5.900zM4.100 13a8 8 0 0 0 3.500 5.900C6.700 17.200 6.200 15.200 6.100 13zM19.900 13h-2c-.1 2.200-.6 4.200-1.500 5.900a8 8 0 0 0 3.500-5.900z";
    pub const SEND: &str = "M3 4l19 8-19 8 3.500-8zM6.500 12z";
    pub const TRASH: &str = "M9 3h6l1 2h4v2H4V5h4zM6 8h12l-1 13H7z";
    pub const SUN: &str = "M12 7a5 5 0 1 1 0 10a5 5 0 1 1 0-10zM11 1.500h2v3.500h-2zM11 19h2v3.500h-2zM1.500 11H5v2H1.500zM19 11h3.500v2H19zM4.200 5.600l1.400-1.400L8 6.600 6.600 8zM16 17.400l1.400-1.400 2.400 2.400-1.400 1.400zM4.200 18.400L6.600 16 8 17.400l-2.400 2.400zM16 6.600l2.400-2.400 1.400 1.400L17.400 8z";
    pub const PLUS: &str = "M11 4h2v7h7v2h-7v7h-2v-7H4v-2h7z";
}

/// `words`, at most `most` characters: the last one is "…" when some were left out. Names and last
/// lines stay on one line this way.
pub fn clip(words: &str, most: usize) -> String {
    let line = words.lines().next().unwrap_or("");
    if line.chars().count() <= most && line.len() == words.len() {
        return line.into();
    }
    let kept: String = line.chars().take(most.saturating_sub(1)).collect();
    format!("{}…", kept.trim_end())
}

/// The picture of someone: the first letter of their name in a circle of one plain colour.
pub fn avatar(name: &str, size: f32) -> View {
    let grounds = [0x5B4BCB, 0xB43A68, 0x1F6F75, 0xA85F1C, 0x2D5DB8, 0x7038A8];
    let ground = Color::hex(grounds[name.chars().map(|c| c as usize).sum::<usize>() % grounds.len()]);
    let letter: String = name.chars().find(|c| c.is_alphanumeric()).map_or_else(|| "?".into(), |c| c.to_uppercase().collect());
    col(text(letter).size(size * 0.42).bold().color(Color::WHITE).center()).center().width(size).height(size).radius(size * 0.5).bg(ground)
}

/// An icon on a soft circle of its colour, for the rows that are not a person.
pub fn tile(path: &str, ground: Color, size: f32) -> View {
    let p = theme::now();
    // By night from the row it stands on; on a coloured page (Retro) from white.
    let soft = if p.dark { p.surface.lerp(ground, 0.24) } else if p.base.relative_luminance() < 0.7 { Color::WHITE.lerp(ground, 0.14) } else { p.base.lerp(ground, 0.14) };
    let ink = theme::readable(ground, soft, 4.5);
    col(icon(path).size(size * 0.5).color(ink)).center().align(Align::Center).width(size).height(size).radius(size * 0.5).bg(soft)
}

/// The picture of a round button: an icon in a thin circle. `ui::ring` makes it a button.
pub fn ring(path: &str, ink: Color, ground: Color) -> View {
    let edge = ground.lerp(ink, 0.55);
    let around = canvas(move |c| c.stroke(format!("M{r} 1a{k} {k} 0 1 1 0 {d}a{k} {k} 0 1 1 0-{d}z", r = 20.0, k = 19.0, d = 38.0).as_str(), 1.3, edge));
    stack((around.width(40.0).height(40.0), col(icon(path).size(20.0).color(ink)).center().align(Align::Center).width(40.0).height(40.0))).width(40.0).height(40.0)
}

/// The main button of a form. Until it is `ready` it is a quiet flat field with words that can still
/// be read, as a faded accent cannot.
pub fn main_button(name: &str, ready: bool, busy: bool, act: impl Fn() + 'static) -> View {
    if ready {
        return button(name).primary().busy(busy).height(44.0).on_click(act);
    }
    let p = theme::now();
    col(text(name.to_string()).medium().color(theme::readable(p.muted, p.line, 4.5)).center()).center().height(44.0).radius(p.radius.min(22.0)).bg(p.line)
}

/// The top of a page that stands alone: a rounded panel in the accent colour with a mark and a title.
pub fn hero(path: &str, name: &str, about: &str) -> View {
    let p = theme::now();
    let ink = p.on_accent;
    let mark = col(icon(path).size(28.0).color(p.accent)).center().align(Align::Center).width(56.0).height(56.0).radius(28.0).bg(ink);
    col((mark, col((title(name).color(ink), text(about).size(14.0).color(theme::readable(ink.lerp(p.accent, 0.15), p.accent, 4.5)))).gap(4.0)))
        .gap(16.0)
        .align(Align::Start)
        .pad_xy(24.0, 24.0)
        .bg(p.accent)
        .corners(0.0, 0.0, 40.0, 40.0)
}

/// The list of things to do that a "+" or "..." button opens: from below on a phone. Each choice
/// closes it first. Escape or a click outside closes it too.
pub fn sheet(open: &Signal<bool>, choices: Vec<(&str, Box<dyn Fn()>)>) -> View {
    let buttons: Vec<View> = choices
        .into_iter()
        .map(|(name, act)| {
            let open = open.clone();
            button(name).ghost().on_click(move || {
                open.set(false);
                act();
            })
        })
        .collect();
    let close = open.clone();
    dialog(open, col((col(buttons).gap(4.0), button("Cancel").on_click(move || close.set(false)))).gap(12.0))
}

/// A count of things not seen yet; nothing for none.
pub fn badge(count: usize) -> Option<View> {
    (count > 0).then(|| {
        let words = if count > 99 { "99+".to_string() } else { count.to_string() };
        let width = 11.0 + 8.0 * words.len() as f32;
        col(text(words).size(12.0).bold().color(theme::now().on_accent).center()).center().width(width.max(19.0)).height(19.0).radius(9.5).bg(theme::now().accent).alt(&format!("{count} new"))
    })
}

/// A thin line under a row, starting where its words do.
pub fn line(indent: f32) -> View {
    row((col(()).width(indent).height(1.0), col(()).height(1.0).bg(theme::now().line).grow())).gap(0.0).height(1.0)
}

/// One line of a settings-like list: icon, name, a short line that says how it stands, chevron.
pub fn entry(path: &str, ground: Color, name: &str, about: &str, extra: Option<View>) -> View {
    let p = theme::now();
    let about = (!about.is_empty()).then(|| text(about.to_string()).size(13.0).color(p.muted));
    row((
        tile(path, ground, 34.0),
        col((text(name).medium().color(p.text), about)).gap(1.0).grow(),
        extra,
        icon(CHEVRON).size(14.0).color(p.muted),
    ))
    .gap(12.0)
    .pad_xy(14.0, 10.0)
}

/// Rows that belong together, on one surface, with thin lines between.
pub fn group(rows: Vec<View>) -> View {
    let p = theme::now();
    let mut out = Vec::new();
    for (i, r) in rows.into_iter().enumerate() {
        if i > 0 {
            out.push(line(60.0));
        }
        out.push(r);
    }
    col(out).gap(0.0).bg(p.surface).radius(p.radius)
}

/// A colour for the icon tiles, the same in every look.
pub fn hue(of: u32) -> Color {
    Color::hex([0x2D63C8, 0x2E7D5B, 0xB4632A, 0x8A4FB0, 0xB0475A, 0x2F7F86, 0x5D6B7A][of as usize % 7])
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Pixels far from the button's ground, which only the words draw.
    #[test]
    fn a_main_button_that_is_not_ready_can_still_be_read() {
        use crate::theme::{Look, Mode, STYLES};
        for (style, _) in STYLES {
            for mode in [Mode::Light, Mode::Dark] {
                let look = Look { style, mode, accent: 0 };
                let (pixels, w, h) = App::new("t").size(200.0, 60.0).theme(theme::wear(look)).render(|| col(main_button("Open", false, false, || ())), 1.0);
                let ground = theme::now().line;
                let best = pixels[w * 4..w * h.min(40)].iter().map(|p| Color::contrast_ratio(Color::hex(p & 0xFFFFFF), ground)).fold(0.0, f32::max);
                assert!(best >= 4.0, "{look:?}: {best}");
            }
        }
    }

    #[test]
    fn long_and_many_line_words_stay_on_one_line() {
        assert_eq!(clip("Ann", 8), "Ann");
        assert_eq!(clip("Alexandra Venkataraghavan", 12), "Alexandra V…");
        assert_eq!(clip("Alexandra  X", 11), "Alexandra…");
        assert_eq!(clip("one\ntwo", 20), "one…");
        assert_eq!(clip("தமிழ் தமிழ் தமிழ்", 6).chars().count(), 6);
    }
}
