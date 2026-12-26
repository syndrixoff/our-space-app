//! Texts of the conversation: *bold* and friends, day names, times, and the line under the name.

use chrono::{Datelike, NaiveDate, TimeZone};

use crate::api::{ChatStatus, Fault, LinkState, Message, MessageKind, Millis, Status};

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct Marks {
    pub bold: bool,
    pub italic: bool,
    pub strike: bool,
    pub mono: bool,
}

/// The text without its markers, in pieces of one look. A marker counts only at a word's edge and
/// never across a line.
pub fn runs(text: &str) -> Vec<(String, Marks)> {
    let chars: Vec<char> = text.chars().collect();
    let mut out = Vec::new();
    parse(&chars, 0, chars.len(), Marks::default(), &mut out);
    let mut merged: Vec<(String, Marks)> = Vec::new();
    for (piece, marks) in out {
        match merged.last_mut() {
            Some(last) if last.1 == marks => last.0.push_str(&piece),
            _ => merged.push((piece, marks)),
        }
    }
    merged
}

fn parse(text: &[char], start: usize, end: usize, marks: Marks, out: &mut Vec<(String, Marks)>) {
    let mut plain = String::new();
    let mut i = start;
    while i < end {
        let c = text[i];
        let with = match c {
            '*' => Some(Marks { bold: true, ..marks }),
            '_' => Some(Marks { italic: true, ..marks }),
            '~' => Some(Marks { strike: true, ..marks }),
            '`' => Some(Marks { mono: true, ..marks }),
            _ => None,
        };
        // Nothing nests inside mono. A marker opens at a word's start, before something that is not a space.
        let opens = i + 1 < end && !text[i + 1].is_whitespace() && (i == start || !text[i - 1].is_alphanumeric());
        if let (Some(with), false, true) = (with, marks.mono, opens) {
            let fence = c == '`' && i + 3 < end && text[i + 1] == '`' && text[i + 2] == '`';
            let marker = if fence { 3 } else { 1 };
            if let Some(close) = closing(text, i + marker, end, c, marker).filter(|close| *close > i + marker) {
                if !plain.is_empty() {
                    out.push((std::mem::take(&mut plain), marks));
                }
                if with.mono {
                    out.push((text[i + marker..close].iter().collect(), with));
                } else {
                    parse(text, i + marker, close, with, out);
                }
                i = close + marker;
                continue;
            }
        }
        plain.push(c);
        i += 1;
    }
    if !plain.is_empty() {
        out.push((plain, marks));
    }
}

/// Where the closing marker starts: on the same line, after a non-space, at a word's end.
fn closing(text: &[char], from: usize, end: usize, c: char, marker: usize) -> Option<usize> {
    let mut j = from;
    while j + marker <= end {
        if text[j] == '\n' {
            return None;
        }
        let whole = text[j] == c && (marker == 1 || text[j..j + marker].iter().all(|x| *x == c));
        if whole && j > from && !text[j - 1].is_whitespace() && (j + marker >= end || !text[j + marker].is_alphanumeric()) {
            return Some(j);
        }
        j += 1;
    }
    None
}

/// What a bubble shows, and whether in bold. Min draws one look per text, so markers are only hidden
/// when the whole message is bold; anything mixed stays as typed.
pub fn shown(body: &str) -> (String, bool) {
    match runs(body).as_slice() {
        [(piece, m)] if *m == (Marks { bold: true, ..Marks::default() }) => (piece.clone(), true),
        _ => (body.to_string(), false),
    }
}

/// Most lines of one bubble.
pub const MAX_LINES: usize = 30;

/// The first 30 lines, and whether something was left out.
pub fn clipped(body: &str) -> (&str, bool) {
    match body.match_indices('\n').nth(MAX_LINES - 1) {
        Some((at, _)) => (&body[..at], true),
        None => (body, false),
    }
}

/// "Today", "Yesterday", "Tuesday, 4 March", "4 Mar 2024".
pub fn day_name(day: NaiveDate, today: NaiveDate) -> String {
    if day == today {
        "Today".into()
    } else if Some(day) == today.pred_opt() {
        "Yesterday".into()
    } else if day.year() == today.year() {
        day.format("%A, %-d %B").to_string()
    } else {
        day.format("%-d %b %Y").to_string()
    }
}

/// `21:04`, by local time.
pub fn time(at: Millis) -> String {
    chrono::Local.timestamp_millis_opt(at).single().unwrap_or_default().format("%H:%M").to_string()
}

/// Under your own message: only what became of it.
pub fn state(message: &Message) -> Option<&'static str> {
    match message.status.filter(|_| message.from_me)? {
        Status::Queued => Some("Waiting to send"),
        Status::Sent => Some("Sent"),
        Status::Delivered => Some("Delivered"),
        Status::Seen => Some("Seen"),
        _ => None,
    }
}

/// First line of an answered message, at most 80 characters.
pub fn preview(message: &Message) -> String {
    match message.kind {
        MessageKind::Voice => "Voice message".into(),
        MessageKind::Photo => "Photo".into(),
        _ => {
            let line = message.body.lines().next().unwrap_or("");
            let mut short: String = line.chars().take(80).collect();
            if short.len() < line.len() {
                short.push('…');
            }
            short
        }
    }
}

/// Waiting this long, the line says that their device is not reachable.
const WAITING: Millis = 20_000;

/// The line under the contact's name: the first that fits, as `target/work/maps/chat.md` lists them.
pub fn status_line(status: &ChatStatus, now: Millis) -> String {
    let Some(contact) = &status.contact else { return "Not paired yet".into() };
    if contact.key_changed {
        return "Their security key changed".into();
    }
    if !contact.verified {
        return "Confirm your safety number".into();
    }
    // Never speak of encryption while this build cannot send.
    if matches!(status.blocked, Some(Fault::Missing(_))) {
        return "Messaging is not possible yet".into();
    }
    match status.link {
        LinkState::Off => "Not connected".into(),
        LinkState::Starting(p) => format!("Connecting securely… {p}%"),
        LinkState::Ready if status.online && status.typing => "typing…".into(),
        LinkState::Ready if status.online && status.pending == 0 => "Online".into(),
        LinkState::Ready if status.pending > 0 && status.pending_since.is_some_and(|since| now - since > WAITING) => {
            let last = status.last_heard.map_or("not reached yet since you opened the app".into(), |at| format!("last reached at {}", time(at)));
            format!("Their device isn't reachable right now ({last}). Messages go the moment it is.")
        }
        LinkState::Ready if status.pending > 0 => "Encrypted · sending…".into(),
        LinkState::Ready => "End-to-end encrypted".into(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::Contact;

    fn marks(bold: bool, italic: bool, strike: bool, mono: bool) -> Marks {
        Marks { bold, italic, strike, mono }
    }
    const PLAIN: Marks = Marks { bold: false, italic: false, strike: false, mono: false };

    fn check(text: &str, want: &[(&str, Marks)]) {
        assert_eq!(runs(text), want.iter().map(|(s, m)| (s.to_string(), *m)).collect::<Vec<_>>(), "{text}");
    }

    #[test]
    fn the_four_styles_hide_their_markers() {
        check("I *like* it", &[("I ", PLAIN), ("like", marks(true, false, false, false)), (" it", PLAIN)]);
        check("_so_ much", &[("so", marks(false, true, false, false)), (" much", PLAIN)]);
        check("~late~ early", &[("late", marks(false, false, true, false)), (" early", PLAIN)]);
        check("run `ls -a`", &[("run ", PLAIN), ("ls -a", marks(false, false, false, true))]);
        check("```a *b*```", &[("a *b*", marks(false, false, false, true))]);
    }

    #[test]
    fn styles_nest() {
        check("*very _much_*", &[("very ", marks(true, false, false, false)), ("much", marks(true, true, false, false))]);
        check("(*yes*)!", &[("(", PLAIN), ("yes", marks(true, false, false, false)), (")!", PLAIN)]);
    }

    #[test]
    fn ordinary_text_stays_as_typed() {
        for text in ["2*3*4", "snake_case_name", "a * b", "* not bold *", "*open", "price ~ 5", "_", "", "line*\nbreak*", "é*è*"] {
            let out = runs(text);
            assert_eq!(out.iter().map(|r| r.0.as_str()).collect::<String>(), text);
            assert!(out.iter().all(|r| r.1 == PLAIN), "{text}");
        }
    }

    #[test]
    fn only_a_wholly_bold_message_hides_its_markers() {
        assert_eq!(shown("*yes*"), ("yes".into(), true));
        assert_eq!(shown("a *b*"), ("a *b*".into(), false));
        assert_eq!(shown("_so_"), ("_so_".into(), false));
    }

    #[test]
    fn long_messages_are_clipped_to_thirty_lines() {
        let thirty = vec!["x"; 30].join("\n");
        assert_eq!(clipped(&thirty), (thirty.as_str(), false));
        assert_eq!(clipped(&format!("{thirty}\ny")), (thirty.as_str(), true));
    }

    #[test]
    fn days_are_named() {
        let d = |y, m, day| NaiveDate::from_ymd_opt(y, m, day).unwrap();
        let today = d(2026, 3, 10);
        assert_eq!(day_name(today, today), "Today");
        assert_eq!(day_name(d(2026, 3, 9), today), "Yesterday");
        assert_eq!(day_name(d(2026, 3, 3), today), "Tuesday, 3 March");
        assert_eq!(day_name(d(2024, 3, 4), today), "4 Mar 2024");
        assert_eq!(day_name(d(2025, 12, 31), d(2026, 1, 1)), "Yesterday");
    }

    #[test]
    fn your_own_message_says_how_far_it_got() {
        let mine = Message::mine("a".into(), 1_767_225_600_000, "hi");
        assert_eq!(time(mine.sent_at).len(), 5);
        assert_eq!(state(&mine), Some("Waiting to send"));
        for (status, word) in [(Status::Sent, "Sent"), (Status::Delivered, "Delivered"), (Status::Seen, "Seen")] {
            assert_eq!(state(&Message { status: Some(status), ..mine.clone() }), Some(word));
        }
        assert_eq!(state(&Message { status: None, ..mine.clone() }), None);
        assert_eq!(state(&Message::theirs("b".into(), mine.sent_at, "yo")), None);
    }

    #[test]
    fn previews_are_one_short_line() {
        let m = Message::mine("a".into(), 0, format!("{}\nsecond", "é".repeat(100)));
        // Cut after 80 letters, and marked as cut.
        assert_eq!(preview(&m).chars().count(), 81);
        assert!(preview(&m).ends_with('…'));
        assert_eq!(preview(&Message { kind: MessageKind::Voice, ..m.clone() }), "Voice message");
        assert_eq!(preview(&Message { kind: MessageKind::Photo, ..m }), "Photo");
    }

    #[test]
    fn the_line_under_the_name_takes_the_first_that_fits() {
        let contact = Contact { device: "d".into(), address: String::new(), sign_key: [0; 32], identity: vec![], verified: true, key_changed: false, paired_at: 0 };
        let mut s = ChatStatus { contact: None, name: "Ann".into(), link: LinkState::Ready, online: false, typing: false, pending: 0, pending_since: None, last_heard: None, can_vanish: true, blocked: None };
        let line = |s: &ChatStatus| status_line(s, 100_000);
        assert_eq!(line(&s), "Not paired yet");
        s.contact = Some(Contact { key_changed: true, verified: false, ..contact.clone() });
        assert_eq!(line(&s), "Their security key changed");
        s.contact = Some(Contact { verified: false, ..contact.clone() });
        assert_eq!(line(&s), "Confirm your safety number");
        s.contact = Some(contact);
        s.blocked = Some(Fault::Missing("No."));
        assert_eq!(line(&s), "Messaging is not possible yet");
        s.blocked = None;
        assert_eq!(line(&s), "End-to-end encrypted");
        s.typing = true;
        assert_eq!(line(&s), "End-to-end encrypted", "typing needs online");
        s.online = true;
        assert_eq!(line(&s), "typing…");
        s.typing = false;
        assert_eq!(line(&s), "Online");
        (s.pending, s.pending_since) = (1, Some(90_000));
        assert_eq!(line(&s), "Encrypted · sending…");
        s.pending_since = Some(80_000);
        assert_eq!(line(&s), "Encrypted · sending…", "20 s is not yet too long");
        s.pending_since = Some(79_999);
        assert!(line(&s).contains("not reached yet since you opened the app"));
        s.last_heard = Some(50_000);
        assert!(line(&s).contains(&format!("last reached at {}", time(50_000))));
        s.link = LinkState::Starting(40);
        assert_eq!(line(&s), "Connecting securely… 40%");
        s.link = LinkState::Off;
        assert_eq!(line(&s), "Not connected");
    }
}
