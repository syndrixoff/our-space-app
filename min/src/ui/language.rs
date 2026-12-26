//! The language question at the first start, and later in Settings. Sol's own words stay English for
//! now; the choice is for listening and speaking.

use min_ui::prelude::*;

use crate::ui::signal::Signal;

use crate::theme;
use crate::ui::kit::{self, icons};
use crate::ui::Sol;

/// Where the choice is kept; readable without the vault, as the first page needs it.
pub const KEY: &str = "language";

/// Whisper's code, the name in the language itself, and in English.
pub type Language = (&'static str, &'static str, &'static str);

/// Languages of India that both speech models know.
const INDIA: [Language; 14] = [
    ("hi", "हिन्दी", "Hindi"), ("bn", "বাংলা", "Bengali"), ("te", "తెలుగు", "Telugu"), ("mr", "मराठी", "Marathi"),
    ("ta", "தமிழ்", "Tamil"), ("ur", "اردو", "Urdu"), ("gu", "ગુજરાતી", "Gujarati"), ("kn", "ಕನ್ನಡ", "Kannada"),
    ("ml", "മലയാളം", "Malayalam"), ("pa", "ਪੰਜਾਬੀ", "Punjabi"), ("as", "অসমীয়া", "Assamese"), ("ne", "नेपाली", "Nepali"),
    ("sd", "سنڌي", "Sindhi"), ("sa", "संस्कृतम्", "Sanskrit"),
];

/// The others that both Whisper (tiny) and OmniVoice list. FunctionGemma's page names no languages.
const WORLD: [Language; 82] = [
    ("en", "English", "English"), ("af", "Afrikaans", "Afrikaans"), ("sq", "Shqip", "Albanian"), ("am", "አማርኛ", "Amharic"),
    ("ar", "العربية", "Arabic"), ("hy", "Հայերեն", "Armenian"), ("az", "Azərbaycanca", "Azerbaijani"), ("ba", "Башҡортса", "Bashkir"),
    ("eu", "Euskara", "Basque"), ("be", "Беларуская", "Belarusian"), ("bs", "Bosanski", "Bosnian"), ("br", "Brezhoneg", "Breton"),
    ("bg", "Български", "Bulgarian"), ("my", "မြန်မာ", "Burmese"), ("ca", "Català", "Catalan"), ("zh", "中文", "Chinese"),
    ("hr", "Hrvatski", "Croatian"), ("cs", "Čeština", "Czech"), ("da", "Dansk", "Danish"), ("nl", "Nederlands", "Dutch"),
    ("et", "Eesti", "Estonian"), ("tl", "Filipino", "Filipino"), ("fi", "Suomi", "Finnish"), ("fr", "Français", "French"),
    ("gl", "Galego", "Galician"), ("ka", "ქართული", "Georgian"), ("de", "Deutsch", "German"), ("el", "Ελληνικά", "Greek"),
    ("ht", "Kreyòl ayisyen", "Haitian Creole"), ("ha", "Hausa", "Hausa"), ("haw", "ʻŌlelo Hawaiʻi", "Hawaiian"), ("he", "עברית", "Hebrew"),
    ("hu", "Magyar", "Hungarian"), ("is", "Íslenska", "Icelandic"), ("id", "Bahasa Indonesia", "Indonesian"), ("it", "Italiano", "Italian"),
    ("ja", "日本語", "Japanese"), ("jw", "Basa Jawa", "Javanese"), ("kk", "Қазақша", "Kazakh"), ("km", "ខ្មែរ", "Khmer"),
    ("ko", "한국어", "Korean"), ("lo", "ລາວ", "Lao"), ("lv", "Latviešu", "Latvian"), ("ln", "Lingála", "Lingala"),
    ("lt", "Lietuvių", "Lithuanian"), ("lb", "Lëtzebuergesch", "Luxembourgish"), ("mk", "Македонски", "Macedonian"), ("mg", "Malagasy", "Malagasy"),
    ("ms", "Bahasa Melayu", "Malay"), ("mt", "Malti", "Maltese"), ("mi", "Te reo Māori", "Maori"), ("mn", "Монгол", "Mongolian"),
    ("no", "Norsk", "Norwegian"), ("nn", "Nynorsk", "Norwegian Nynorsk"), ("oc", "Occitan", "Occitan"), ("ps", "پښتو", "Pashto"),
    ("fa", "فارسی", "Persian"), ("pl", "Polski", "Polish"), ("pt", "Português", "Portuguese"), ("ro", "Română", "Romanian"),
    ("ru", "Русский", "Russian"), ("sr", "Српски", "Serbian"), ("sn", "ChiShona", "Shona"), ("si", "සිංහල", "Sinhala"),
    ("sk", "Slovenčina", "Slovak"), ("sl", "Slovenščina", "Slovenian"), ("so", "Soomaali", "Somali"), ("es", "Español", "Spanish"),
    ("sw", "Kiswahili", "Swahili"), ("sv", "Svenska", "Swedish"), ("tg", "Тоҷикӣ", "Tajik"), ("tt", "Татарча", "Tatar"),
    ("th", "ไทย", "Thai"), ("bo", "བོད་སྐད་", "Tibetan"), ("tr", "Türkçe", "Turkish"), ("tk", "Türkmençe", "Turkmen"),
    ("uk", "Українська", "Ukrainian"), ("uz", "Oʻzbekcha", "Uzbek"), ("vi", "Tiếng Việt", "Vietnamese"), ("cy", "Cymraeg", "Welsh"),
    ("yi", "ייִדיש", "Yiddish"), ("yo", "Yorùbá", "Yoruba"),
];

pub fn all() -> impl Iterator<Item = &'static Language> {
    INDIA.iter().chain(&WORLD)
}

/// The one that was chosen, if any.
pub fn chosen(sol: &Sol) -> Option<&'static Language> {
    let code = sol.prefs.get(KEY)?;
    all().find(|l| l.0 == code)
}

pub struct LanguagePage {
    offset: Signal<f32>,
    query: Signal<String>,
    picked: Signal<Option<&'static str>>,
}

impl LanguagePage {
    pub fn new(sol: &Sol) -> Self {
        LanguagePage { offset: Signal::new(0.0), query: Signal::new(String::new()), picked: Signal::new(chosen(sol).map(|l| l.0)) }
    }

    fn list(&self) -> Vec<View> {
        let p = theme::now();
        let query = self.query.get().trim().to_lowercase();
        let fits = |l: &&Language| query.is_empty() || l.1.to_lowercase().contains(&query) || l.2.to_lowercase().starts_with(&query);
        let picked = self.picked.get();
        let row_of = |l: &'static Language| {
            let on = picked == Some(l.0);
            let mark = if on { col(icon(icons::CHECK).size(14.0).color(p.on_accent)).center().align(Align::Center).bg(p.accent) } else { col(()).bg(p.line) };
            let pick = self.picked.clone();
            row((
                col((text(l.1).size(17.0).medium().color(p.text), (l.1 != l.2).then(|| text(l.2).size(13.0).color(p.muted)))).gap(1.0).grow(),
                mark.width(22.0).height(22.0).radius(11.0),
            ))
            .gap(12.0)
            .pad_xy(16.0, 10.0)
            .radius(p.radius)
            .bg(if on { p.base.lerp(p.accent, 0.12) } else { p.surface })
            .on_click(move || pick.set(Some(l.0)))
            .key(l.0)
        };
        let mut out = Vec::new();
        for (name, group) in [("India", &INDIA[..]), ("World", &WORLD[..])] {
            let found: Vec<View> = group.iter().filter(fits).map(row_of).collect();
            if !found.is_empty() {
                out.push(text(name).size(13.0).bold().color(p.muted).pad_xy(4.0, 6.0));
                out.extend(found);
            }
        }
        if out.is_empty() {
            out.push(text("No language of that name.").color(p.muted).center().pad_xy(0.0, 24.0));
        }
        out
    }

    /// `done` runs once the choice is kept.
    pub fn view(&self, sol: &Sol, action: &str, done: impl Fn() + 'static) -> View {
        let (picked, prefs) = (self.picked.clone(), sol.prefs.clone());
        let go = button(action).primary().disabled(picked.get().is_none()).on_click(move || {
            let Some(code) = picked.get() else { return };
            match prefs.set(KEY, Some(code)) {
                Ok(()) => done(),
                Err(e) => toast(format!("Could not keep that: {e}.")),
            }
        });
        col((
            kit::hero(icons::GLOBE, "Choose your language", "For voice features. Sol's own words are in English for now."),
            col(search(&self.query, "Search languages")).pad_xy(20.0, 0.0),
            scroll(&self.offset, self.list()).gap(4.0).pad_xy(16.0, 4.0).grow(),
            col(go).pad_xy(20.0, 12.0),
        ))
        .gap(10.0)
        .max_width(560.0)
        .grow()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_language_is_there_once() {
        let codes: std::collections::HashSet<_> = all().map(|l| l.0).collect();
        assert_eq!(codes.len(), INDIA.len() + WORLD.len());
        assert!(all().all(|l| !l.1.is_empty() && l.2.is_ascii()));
        assert!(WORLD[1..].windows(2).all(|w| w[0].2 < w[1].2), "by English name");
    }

    #[test]
    fn the_first_start_asks_once() {
        let dir = crate::files::test_folder("language");
        let sol = Sol::new(crate::api::fakes::parts(dir.clone()));
        assert!(chosen(&sol).is_none());
        sol.prefs.set(KEY, Some("ta")).unwrap();
        assert_eq!(chosen(&sol).unwrap().2, "Tamil");
        assert_eq!(LanguagePage::new(&sol).picked.get(), Some("ta"));
        std::fs::remove_dir_all(dir).unwrap();
    }
}
