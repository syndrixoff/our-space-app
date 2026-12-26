//! The map: where both are, only for as long as someone shares it, and the SOS text.

pub mod geo;
pub mod ink;
pub mod share;
pub mod tiles;

use crate::api::Fix;

/// The number SOS dials unless another is set.
pub const EMERGENCY: &str = "112";

/// The SMS that backs up an SOS. It names neither the app nor a person.
pub fn sos_text(at: Option<Fix>) -> String {
    let mut s = String::from("SOS: I need you now.");
    match at {
        Some(f) => {
            s += &format!(" I'm here: https://maps.google.com/?q={:.5},{:.5}", f.lat, f.lon);
            // Cut to whole metres; 0 means unknown.
            if f.accuracy >= 1.0 {
                s += &format!(" (within {} m)", f.accuracy as u32);
            }
        }
        None => s += " My location isn't known.",
    }
    s
}

/// A phone number as digits, with a leading + if there was one. `None` unless 6 to 15 digits (or,
/// with `short`, 3 to 15: an emergency number).
pub fn clean_number(text: &str, short: bool) -> Option<String> {
    let text = text.trim();
    let digits: String = text.chars().filter(char::is_ascii_digit).collect();
    let least = if short { 3 } else { 6 };
    (least..=15).contains(&digits.len()).then(|| if text.starts_with('+') { format!("+{digits}") } else { digits })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn numbers_are_cleaned_or_refused() {
        assert_eq!(clean_number(" +91 98765-43210 ", false).as_deref(), Some("+919876543210"));
        assert_eq!(clean_number("098765 43210", false).as_deref(), Some("09876543210"));
        for bad in ["12", "call me", "", "12345", "1234567890123456"] {
            assert_eq!(clean_number(bad, false), None, "{bad}");
        }
        assert_eq!(clean_number("123456", false).as_deref(), Some("123456"));
        assert_eq!(clean_number("112", true).as_deref(), Some("112"));
        assert_eq!(clean_number("11", true), None);
    }

    #[test]
    fn the_text_says_sos_and_where_but_not_which_app() {
        let fix = Fix { at: 0, lat: 12.97162, lon: 77.59456, accuracy: 18.9 };
        assert_eq!(sos_text(Some(fix)), "SOS: I need you now. I'm here: https://maps.google.com/?q=12.97162,77.59456 (within 18 m)");
        assert!(!sos_text(Some(Fix { accuracy: 0.0, ..fix })).contains("within"));
        let none = sos_text(None);
        assert_eq!(none, "SOS: I need you now. My location isn't known.");
        for text in [none, sos_text(Some(fix))] {
            let t = text.to_lowercase();
            assert!(!t.contains("calc") && !t.contains("sol"));
        }
    }
}
