//! Notifications: they never name a person or a message.

use chrono::{DateTime, Local};

use crate::api::{Alert, Millis};

/// `14:30`, by local time.
pub fn clock_time(at: Millis) -> String {
    DateTime::from_timestamp_millis(at).map_or_else(String::new, |t| t.with_timezone(&Local).format("%H:%M").to_string())
}

/// Title and text of an alert.
pub fn words(alert: Alert) -> (&'static str, String) {
    let text = match alert {
        Alert::Message => "New message".into(),
        Alert::Sos => "Urgent: open now".into(),
        Alert::Call => "Incoming call".into(),
        Alert::InCall => "Call in progress".into(),
        Alert::Sharing { until } => format!("Location on until {}", clock_time(until)),
    };
    ("Sol", text)
}

/// One of each kind shows at a time.
pub fn id(alert: Alert) -> &'static str {
    match alert {
        Alert::Message => "message",
        Alert::Sos => "sos",
        Alert::Call => "call",
        Alert::InCall => "in-call",
        Alert::Sharing { .. } => "sharing",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn alerts_name_nobody() {
        for a in [Alert::Message, Alert::Sos, Alert::Call, Alert::InCall, Alert::Sharing { until: 0 }] {
            let (title, text) = words(a);
            assert_eq!(title, "Sol");
            assert!(!text.is_empty() && !text.contains("contact"), "{text}");
        }
        assert_eq!(words(Alert::Sharing { until: 0 }).1.len(), "Location on until 00:00".len());
    }
}
