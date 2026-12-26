//! No wording for couples in anything of Sol: the source, the assets and the translations. Sol says
//! "contact".

use std::fs;
use std::path::Path;

/// Words that must not be anywhere people could read them.
const NEVER: [&str; 25] = [
    "partner", "partners", "couple", "couples", "romance", "romantic", "love", "loves", "loved", "lover", "lovers", "sweetheart",
    "sweethearts", "girlfriend", "boyfriend", "darling", "kiss", "kisses", "kissed", "kissing", "husband", "wife",
    "spouse", "soulmate", "valentine",
];
const PHRASES: [&str; 4] = ["us two", "you two", "two of us", "our space"];

/// Names the pet's model was trained with. They are keys and values between Sol and the model, never
/// shown; only these exact spellings pass, and only in the pet's files.
const TRAINED: [&str; 7] = ["\"kiss\"", "\"fav_partner\"", "\"loves_hugs\"", "\"partner\"", "partner_typing", "partner_came_online", "/partner\""];
/// Lines of the prompt file that the model reads word for word and nobody sees.
const TRAINED_LINES: [&str; 2] = ["\"system_prompt\":", "You are Mochi, an affectionate 3D pet companion in Our Space."];
/// Lists that are only compared with, never shown: words the pet must not say, and words people type
/// that the mood insights read. (file, start of the line).
const FILTERS: [(&str, &str); 2] = [("src/pet/lines.rs", "let trained = ["), ("src/together/insights.rs", "(Feeling::Warm, \"")];

/// The words of a line, small letters; `partnerName` and `partner_name` hold "partner".
fn words(line: &str) -> Vec<String> {
    let mut apart = String::new();
    let mut small = false;
    for c in line.chars() {
        if small && c.is_uppercase() {
            apart.push(' ');
        }
        small = c.is_lowercase();
        apart.extend(if c.is_alphabetic() { c.to_lowercase().collect() } else { String::from(" ") }.chars());
    }
    apart.split_whitespace().map(String::from).collect()
}

/// The banned word or phrase in a line of the file at `path` (with `/` between its parts).
fn banned(path: &str, line: &str) -> Option<&'static str> {
    if FILTERS.iter().any(|(file, start)| path == *file && line.trim_start().starts_with(start)) {
        return None;
    }
    let mut line = line.to_string();
    if path.contains("/pet") || path.starts_with("assets/pet") {
        if TRAINED_LINES.iter().any(|t| line.trim_start().starts_with(t)) {
            return None;
        }
        for name in TRAINED {
            line = line.replace(name, " ");
        }
    }
    let words = words(&line);
    // Phrases are looked for as written, so that a name such as `us-two-v1` in a format is not one.
    let written: String = line.to_lowercase().chars().map(|c| if c.is_alphanumeric() || c == '-' || c == '_' { c } else { ' ' }).collect();
    let joined = format!(" {} ", written.split_whitespace().collect::<Vec<_>>().join(" "));
    NEVER.into_iter().find(|w| words.iter().any(|have| have == w)).or_else(|| PHRASES.into_iter().find(|p| joined.contains(&format!(" {p} "))))
}

fn search(root: &Path, dir: &Path, found: &mut Vec<String>, seen: &mut usize) {
    let Ok(entries) = fs::read_dir(dir) else { return };
    for entry in entries.flatten() {
        let path = entry.path();
        if path.is_dir() {
            search(root, &path, found, seen);
            continue;
        }
        let name = path.strip_prefix(root).unwrap_or(&path).to_string_lossy().replace('\\', "/");
        // The list of an older test of the same kind.
        if name == "src/tests/words.rs" {
            continue;
        }
        // Pictures and other bytes are not text.
        let Ok(content) = fs::read_to_string(&path) else { continue };
        *seen += 1;
        // Tests name the words to check that they are refused; nobody sees them.
        let content = content.split("\n#[cfg(test)]\nmod tests").next().unwrap_or_default();
        if let Some(word) = banned(&name, &name) {
            found.push(format!("{name}: file name ({word})"));
        }
        for (n, line) in content.lines().enumerate() {
            if let Some(word) = banned(&name, line) {
                found.push(format!("{name}:{}: ({word}) {}", n + 1, line.trim().chars().take(120).collect::<String>()));
            }
        }
    }
}

#[test]
fn everything_speaks_of_a_contact() {
    let root = Path::new(env!("CARGO_MANIFEST_DIR"));
    let (mut found, mut seen) = (Vec::new(), 0);
    for part in ["src", "assets", "lang"] {
        search(root, &root.join(part), &mut found, &mut seen);
    }
    assert!(seen > 20, "only {seen} files were read");
    assert!(found.is_empty(), "{} places speak of a couple:\n{}", found.len(), found.join("\n"));
}

#[test]
fn the_words_are_found_and_look_alikes_are_not() {
    for line in ["Your partner is here", "PartnerName", "partner_id", "I love it", "a Kiss!", "for you two", "Our  Space", "\"partner\""] {
        assert!(banned("src/ui/chat.rs", line).is_some(), "{line}");
    }
    for line in ["a glove and a clover", "lovely weather", "with you, too", "the contact", "b\"our-space-pairing-v1\"", "a year since the anniversary of this chat"] {
        assert_eq!(banned("src/ui/chat.rs", line), None, "{line}");
    }
    assert_eq!(banned("src/pet/voice.rs", "By::Contact => \"partner\","), None);
    assert_eq!(banned("assets/pet/pet_prompt.json", "  \"fed/partner\": ["), None);
    assert_eq!(banned("src/pet/mochi.rs", "\"kiss\", \"heart\","), None);
    assert_eq!(banned("assets/pet/pet_prompt.json", "  \"system_prompt\": \"raised by a couple\","), None);
    assert_eq!(banned("assets/pet/pet_prompt.json", "  \"Your partner fed me\""), Some("partner"));
    assert_eq!(banned("src/ui/chat.rs", "\"system_prompt\": \"couple\""), Some("couple"));
}
