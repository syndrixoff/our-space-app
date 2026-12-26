//! Sol's looks: Min's 12 styles, light and dark, and the few extra colours the pages need. The first
//! look is the flattest one, tuned to be calm. A view takes colours only from here: `theme::now().danger`.

use std::cell::Cell;

use min_ui::prelude::*;

use crate::files::Prefs;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Mode {
    Light,
    Dark,
    /// As the system is set. Min does not tell an app yet which that is: dark until it does.
    System,
}

/// What the person chose in Settings.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Look {
    pub style: StyleId,
    pub mode: Mode,
    /// Place in [`ACCENTS`].
    pub accent: usize,
}

/// Every style with the name shown in Settings.
pub const STYLES: [(StyleId, &str); 12] = [
    (StyleId::LiquidGlass, "Liquid glass"),
    (StyleId::Neumorphism, "Soft relief"),
    (StyleId::NeoBrutalism, "Bold blocks"),
    (StyleId::Claymorphism, "Clay"),
    (StyleId::PlasmaGlow, "Plasma"),
    (StyleId::SkeuomorphicHardware, "Hardware"),
    (StyleId::RetroOs, "Retro computer"),
    (StyleId::HandDrawnSketch, "Hand-drawn"),
    (StyleId::Bauhaus, "Bauhaus"),
    (StyleId::CrtTerminal, "Terminal"),
    (StyleId::SwissEditorial, "Plain"),
    (StyleId::Risograph, "Risograph"),
];
pub const MODES: [(Mode, &str); 3] = [(Mode::Light, "Light"), (Mode::Dark, "Dark"), (Mode::System, "System")];

/// Accent colours: name, by day, by night. White words read well on all of them. The first is the
/// flat style's own; every other style then keeps the accent it comes with.
pub const ACCENTS: [(&str, u32, u32); 8] = [
    ("Violet", 0x5443D0, 0x6A5AE4),
    ("Blue", 0x1F56C9, 0x2F66DB),
    ("Teal", 0x0B6A6E, 0x13777B),
    ("Green", 0x1D6F41, 0x247A49),
    ("Orange", 0xA8480C, 0xB5500F),
    ("Rose", 0xB02459, 0xC23468),
    ("Plum", 0x862B91, 0x9A3DA6),
    ("Graphite", 0x3B4150, 0x5B6374),
];

/// The flattest style, worn until another is chosen.
pub const FLAT: StyleId = StyleId::SwissEditorial;

const STYLE_KEY: &str = "style";
const MODE_KEY: &str = "mode";
const ACCENT_KEY: &str = "accent";

impl Default for Look {
    fn default() -> Self {
        Look { style: FLAT, mode: Mode::Light, accent: 0 }
    }
}

impl Look {
    pub fn load(prefs: &Prefs) -> Self {
        let first = Look::default();
        let style = prefs.get(STYLE_KEY).and_then(|s| STYLES.iter().find(|x| x.1 == s)).map_or(first.style, |x| x.0);
        let mode = prefs.get(MODE_KEY).and_then(|s| MODES.iter().find(|x| x.1 == s)).map_or(first.mode, |x| x.0);
        let accent = prefs.get(ACCENT_KEY).and_then(|s| ACCENTS.iter().position(|x| x.0 == s)).unwrap_or(first.accent);
        Look { style, mode, accent }
    }
    pub fn save(self, prefs: &Prefs) -> std::io::Result<()> {
        prefs.set(STYLE_KEY, Some(STYLES[self.style_index()].1))?;
        prefs.set(MODE_KEY, Some(MODES[self.mode_index()].1))?;
        prefs.set(ACCENT_KEY, Some(ACCENTS[self.accent.min(ACCENTS.len() - 1)].0))
    }
    /// Place in [`STYLES`].
    pub fn style_index(self) -> usize {
        STYLES.iter().position(|x| x.0 == self.style).unwrap_or(0)
    }
    /// Place in [`MODES`].
    pub fn mode_index(self) -> usize {
        MODES.iter().position(|x| x.0 == self.mode).unwrap_or(1)
    }
    pub fn dark(self) -> bool {
        self.mode != Mode::Light
    }
}

/// The colours of the look being shown. All texts read well on the ground they are named after.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Palette {
    pub dark: bool,
    /// The page behind everything.
    pub base: Color,
    /// Texts on the page.
    pub text: Color,
    pub muted: Color,
    pub accent: Color,
    pub on_accent: Color,
    /// The accent for words and small marks on the page: some accents are too pale there.
    pub link: Color,
    /// Thin lines and quiet fills on the page.
    pub line: Color,
    /// The ground of list rows and bars, a step away from the page. `text` and `muted` read on it.
    pub surface: Color,
    /// How round this style's corners are.
    pub radius: f32,
    /// Bubbles of this person and of the contact, with their texts.
    /// Flat look: the chat has a coloured ground of its own.
    pub flat: bool,
    /// The ground of the conversation, and the words that stand on it outside of bubbles.
    pub room: Color,
    pub on_room: Color,
    pub room_muted: Color,
    pub mine: Color,
    pub on_mine: Color,
    pub theirs: Color,
    pub on_theirs: Color,
    /// Words, icons and small marks on the page: all well, attention, trouble.
    pub good: Color,
    pub warn: Color,
    pub danger: Color,
    /// The SOS button and banner, with the text on them.
    pub sos: Color,
    pub on_sos: Color,
    /// Accepting a call, with the text on it.
    pub answer: Color,
    pub on_answer: Color,
}

/// `c`, moved towards white or black until it stands out from `ground` by at least `ratio`.
pub fn readable(c: Color, ground: Color, ratio: f32) -> Color {
    let end = if ground.relative_luminance() < 0.18 { Color::WHITE } else { Color::BLACK };
    (0..=20).map(|i| c.lerp(end, i as f32 / 20.0)).find(|c| Color::contrast_ratio(*c, ground) >= ratio).unwrap_or(end)
}

/// Black or white, whichever reads better on `ground`.
pub fn text_on(ground: Color) -> Color {
    if Color::contrast_ratio(Color::WHITE, ground) >= Color::contrast_ratio(Color::BLACK, ground) { Color::WHITE } else { Color::BLACK }
}

fn solid(c: Color) -> Color {
    Color { a: 255, ..c }
}

/// Night grounds of the styles that would bring a haze of violet, blue or green: page, surface, quiet
/// fill and line. All plain greys; the surface is one clear step lighter than the page.
fn night(style: StyleId) -> Option<(u32, u32, u32, u32)> {
    Some(match style {
        FLAT => (0x101113, 0x1E2024, 0x2A2D32, 0x3A3E45),
        StyleId::LiquidGlass => (0x101215, 0x202328, 0x2C3036, 0x434850),
        StyleId::Claymorphism => (0x151517, 0x242528, 0x323438, 0x4A4D53),
        StyleId::PlasmaGlow => (0x0C0D0F, 0x1A1C1F, 0x282A2F, 0x6B5A9A),
        StyleId::NeoBrutalism => (0x121213, 0x222224, 0x313134, 0x74777E),
        StyleId::Risograph => (0x141414, 0x222224, 0x323235, 0x6D88FF),
        StyleId::SkeuomorphicHardware => (0x15171A, 0x25282D, 0x32363D, 0x596170),
        _ => return None,
    })
}

/// Styles whose controls Min shades or doubles, with the colour of their cards by day.
fn flattened(style: StyleId) -> Option<u32> {
    Some(match style {
        StyleId::SkeuomorphicHardware => 0xE3E7ED,
        StyleId::Claymorphism => 0xF8F6FF,
        StyleId::PlasmaGlow => 0xF5F2FD,
        StyleId::Risograph => 0xFBF8F1,
        _ => return None,
    })
}

/// Min's theme for a look, with flat colours only: no style keeps a gradient on its page or its
/// controls. The flat style gets calm colours of Sol's own.
fn tokens(look: Look) -> Theme {
    let dark = look.dark();
    let (_, day, evening) = ACCENTS[look.accent.min(ACCENTS.len() - 1)];
    let accent = Color::hex(if dark { evening } else { day });
    let flat = look.style == FLAT;
    let mut theme = Theme::new(look.style, dark);
    if flat || look.accent != 0 {
        theme = theme.accent(accent, Color::WHITE);
    }
    if look.style == StyleId::Bauhaus && look.accent == 0 {
        // Min draws its main buttons blue and the rest red: one main colour for both.
        theme = theme.accent(Color::hex(0x1D4ED8), Color::WHITE);
    }
    if let Some(card) = flattened(look.style) {
        // Shaded metal, clay, glow and doubled ink: one colour instead. Min picks the material of
        // fields, switches and choices by the style's id, so these wear the id of the flat one.
        let ink = theme.0.accent;
        theme = theme.accent(ink, text_on(ink)).surface(Color::hex(card));
        theme.0.style_id = FLAT;
    }
    let mut ground = solid(theme.0.canvas_bg.sample(0.5, 0.75));
    if let Some((page, surface, quiet, line)) = night(look.style).filter(|_| dark) {
        ground = Color::hex(page);
        theme = theme.surface(Color::hex(surface));
        (theme.0.secondary_fill, theme.0.border) = (Color::hex(quiet), Color::hex(line));
        (theme.0.text_primary, theme.0.text_muted) = (Color::hex(0xF1F2F4), Color::hex(0xA9ADB5));
    } else if dark && look.style == StyleId::RetroOs {
        ground = Color::hex(0x1B1D20);
    } else if flat {
        // Everything quiet has a breath of the accent in it.
        let tint = |step: f32| Color::WHITE.lerp(accent, step);
        ground = tint(0.045);
        theme = theme.surface(Color::WHITE);
        (theme.0.secondary_fill, theme.0.border) = (tint(0.11), tint(0.18));
        (theme.0.text_primary, theme.0.text_muted) = (Color::hex(0x1C1930), Color::hex(0x64616F));
    }
    if flat {
        (theme.0.radius_sm, theme.0.radius_md, theme.0.radius_lg) = (20.0, 22.0, 26.0);
    }
    theme.glow(ground, &[])
}

/// The colours of a look.
pub fn palette(look: Look) -> Palette {
    let t = tokens(look).0;
    let base = solid(t.canvas_bg.sample(0.5, 0.75));
    let text = readable(solid(t.text_primary), base, 7.0);
    let accent = solid(t.accent);
    // On a middle grey page (Retro) a full step would cost its text too much contrast.
    let theirs = [0.14, 0.12, 0.10, 0.08].map(|step| base.lerp(text, step)).into_iter().find(|g| Color::contrast_ratio(readable(text, *g, 7.0), *g) >= 7.0).unwrap_or(base);
    let flat = look.style == FLAT;
    // Away from the page: lighter where that still reads, else the other way.
    let surface = if flat || (look.dark() && night(look.style).is_some()) {
        solid(t.surface_fill_hint())
    } else {
        let towards = |end: Color, step: f32| base.lerp(end, step);
        let reads = |g: &Color| Color::contrast_ratio(readable(text, *g, 7.0), *g) >= 7.0 && Color::contrast_ratio(text, *g) >= 4.5;
        // A page that is nearly white has no room above it: there the step goes down.
        let apart = |g: &Color| Color::contrast_ratio(*g, base) >= 1.06;
        [towards(Color::WHITE, if look.dark() { 0.06 } else { 0.6 }), towards(text, 0.06), towards(text, 0.04)].into_iter().find(|g| reads(g) && apart(g)).unwrap_or(base)
    };
    let room = match (flat, look.dark()) {
        (true, false) => accent,
        (true, true) => base,
        _ => base,
    };
    let on_room = if flat { Color::WHITE } else { text };
    // Their bubbles are a lighter piece of the room, or a darker one where white would not read.
    let theirs = if !flat {
        theirs
    } else if look.dark() {
        solid(t.secondary_fill)
    } else {
        [0.15, 0.10].map(|step| room.lerp(Color::WHITE, step)).into_iter().find(|g| Color::contrast_ratio(Color::WHITE, *g) >= 4.6).unwrap_or(room.lerp(Color::BLACK, 0.18))
    };
    let mine = if flat && !look.dark() { Color::WHITE } else { accent };
    let mark = |c| readable(Color::hex(c), base, 4.5);
    let (sos, answer) = (Color::hex(0xC42F3E), Color::hex(0x1E7D46));
    Palette {
        dark: look.dark(),
        base,
        text,
        muted: readable(solid(t.text_muted), base, 4.5),
        accent,
        on_accent: text_on(accent),
        link: readable(accent, base, 4.5),
        line: base.lerp(text, 0.14),
        surface,
        radius: t.radius_md.min(22.0),
        flat,
        room,
        on_room,
        room_muted: readable(on_room.lerp(room, 0.3), room, 4.5),
        mine,
        on_mine: if flat && !look.dark() { text } else { text_on(mine) },
        theirs,
        on_theirs: if flat { Color::WHITE } else { readable(text, theirs, 7.0) },
        good: mark(0x34C77B),
        warn: mark(0xF2A33C),
        danger: mark(0xF0525F),
        sos,
        on_sos: text_on(sos),
        answer,
        on_answer: text_on(answer),
    }
}

thread_local! {
    static NOW: Cell<Option<Palette>> = const { Cell::new(None) };
}

/// The theme for `App::new(..).theme(..)`; from now on [`now`] gives its colours.
pub fn wear(look: Look) -> Theme {
    NOW.set(Some(palette(look)));
    tokens(look)
}

/// The colours to draw with.
pub fn now() -> Palette {
    NOW.get().unwrap_or_else(|| palette(Look::default()))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Every style by day and night, in every accent.
    fn looks() -> impl Iterator<Item = Look> {
        STYLES.iter().flat_map(|_| [Mode::Light, Mode::Dark]).enumerate().flat_map(|(i, mode)| (0..ACCENTS.len()).map(move |accent| Look { style: STYLES[i / 2].0, mode, accent }))
    }

    #[test]
    fn every_colour_reads_well_in_all_24_looks() {
        for look in looks() {
            let p = palette(look);
            for (name, c, ground, least) in [
                ("text", p.text, p.base, 7.0),
                ("muted", p.muted, p.base, 4.5),
                ("mine", p.on_mine, p.mine, 4.5),
                ("theirs", p.on_theirs, p.theirs, if p.flat { 4.5 } else { 7.0 }),
                ("room", p.on_room, p.room, 4.5),
                ("room_muted", p.room_muted, p.room, 4.5),
                ("link", p.link, p.base, 4.5),
                ("good", p.good, p.base, 4.5),
                ("warn", p.warn, p.base, 4.5),
                ("danger", p.danger, p.base, 4.5),
                ("sos", p.on_sos, p.sos, 4.5),
                ("answer", p.on_answer, p.answer, 4.5),
            ] {
                let got = Color::contrast_ratio(c, ground);
                assert!(got >= least, "{look:?} {name}: {got}");
            }
            assert_eq!(p.base.relative_luminance() < 0.18, look.dark(), "{look:?} {:?}", p.base);
        }
    }

    #[test]
    fn no_look_has_a_gradient_on_its_page() {
        for look in looks() {
            let t = tokens(look).0;
            for (u, v) in [(0.0, 0.0), (0.4, 0.1), (1.0, 0.1), (0.5, 1.0)] {
                assert_eq!(t.canvas_bg.sample(u, v), t.canvas_bg.sample(0.5, 0.5), "{look:?}");
            }
        }
    }

    /// Only the pet's own drawing is shaded.
    #[test]
    fn no_page_draws_a_gradient() {
        let ui = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("src/ui");
        for file in std::fs::read_dir(ui).unwrap().map(|f| f.unwrap().path()) {
            let words = std::fs::read_to_string(&file).unwrap_or_default();
            assert!(!words.contains(".gradient("), "{file:?}");
        }
    }

    #[test]
    fn the_first_look_is_plain_grey_by_night_with_clear_surfaces() {
        let p = palette(Look { mode: Mode::Dark, ..Look::default() });
        for c in [p.base, p.surface, p.theirs, p.room] {
            assert!(c.r.abs_diff(c.b) <= 10, "{c:?}");
        }
        assert!(Color::contrast_ratio(p.surface, p.base) >= 1.15);
    }

    #[test]
    fn rows_read_well_on_their_surface_in_all_24_looks() {
        for look in looks() {
            let p = palette(look);
            for (name, c, least) in [("text", p.text, 6.0), ("muted", p.muted, 4.0)] {
                let got = Color::contrast_ratio(c, p.surface);
                assert!(got >= least, "{look:?} {name}: {got}");
            }
        }
    }

    #[test]
    fn groups_and_fields_stand_out_from_the_page() {
        for look in looks() {
            let p = palette(look);
            assert!(Color::contrast_ratio(p.surface, p.base) >= 1.05, "{look:?} {:?} {:?}", p.surface, p.base);
        }
    }

    /// Min shades the controls of these styles by their id.
    #[test]
    fn shaded_styles_wear_flat_controls() {
        for look in looks().filter(|l| flattened(l.style).is_some()) {
            assert_eq!(tokens(look).0.style_id, FLAT, "{look:?}");
        }
    }

    #[test]
    fn the_choice_is_kept() {
        let dir = crate::files::test_folder("look");
        let prefs = Prefs::open(dir.join("p.json"));
        assert_eq!(Look::load(&prefs), Look::default());
        let look = Look { style: StyleId::Bauhaus, mode: Mode::Light, accent: 3 };
        look.save(&prefs).unwrap();
        assert_eq!(Look::load(&Prefs::open(dir.join("p.json"))), look);
        std::fs::remove_dir_all(dir).unwrap();
    }
}
