//! WhatsApp's text export, from Android and iPhone, in every order of day and month.
//!
//!     Android: `22/12/26, 9:15 pm - Priya: see you soon`
//!     iPhone:  `[22/12/2026, 21:15:03] Priya: see you soon`
//!
//! The order of day and month is written nowhere, so it is worked out from the whole file: a first
//! number over 12 means day first, a second one over 12 means month first, else day first.

use chrono::{NaiveDate, NaiveDateTime};

use crate::api::{Fault, Millis, Result, Source};
use crate::import::{Export, Line};

const EDITED: &str = "<This message was edited>";

/// One message as written, before the order of day and month is known.
struct Entry {
    first: u32,
    second: u32,
    year: i32,
    hour: u32,
    minute: u32,
    seconds: u32,
    /// `Some(true)` for pm, `Some(false)` for am.
    pm: Option<bool>,
    rest: String,
}

/// `zone` turns a local time into milliseconds, so tests can use a fixed one. `Fault::Damaged` when
/// there is not one message in it.
pub fn parse(text: &str, zone: &dyn Fn(NaiveDateTime) -> Option<Millis>) -> Result<Export> {
    let text = text.replace("\r\n", "\n").replace('\r', "\n");
    let mut entries: Vec<Entry> = vec![];
    for raw in text.split('\n') {
        let line = clean(raw);
        match head(&line) {
            Some(e) => entries.push(e),
            // A line break inside the message before.
            None => {
                if let Some(e) = entries.last_mut() {
                    e.rest.push('\n');
                    e.rest.push_str(&line);
                }
            }
        }
    }
    let day_first = entries.iter().any(|e| e.first > 12) || !entries.iter().any(|e| e.second > 12);

    let mut lines = vec![];
    for e in &entries {
        // "Name: text". Without it the line is a notice of WhatsApp itself.
        let Some((sender, body)) = e.rest.split_once(": ") else { continue };
        if !(1..=80).contains(&sender.chars().count()) {
            continue;
        }
        let body = body.trim_end();
        let body = body.strip_suffix(EDITED).unwrap_or(body).trim_end();
        let media = is_media(body);

        let (day, month) = if day_first { (e.first, e.second) } else { (e.second, e.first) };
        let year = if e.year < 100 { 2000 + e.year } else { e.year };
        let mut hour = e.hour;
        match e.pm {
            Some(true) if hour < 12 => hour += 12,
            Some(false) if hour == 12 => hour = 0,
            _ => {}
        }
        // A date that cannot be means the file was read wrongly: take none of it.
        let at = NaiveDate::from_ymd_opt(year, month, day).and_then(|d| d.and_hms_opt(hour, e.minute, e.seconds)).and_then(zone).ok_or(Fault::Damaged)?;
        lines.push(Line { at, sender: sender.trim().to_string(), text: if media { String::new() } else { body.to_string() }, media });
    }
    if lines.is_empty() {
        return Err(Fault::Damaged);
    }
    lines.sort_by_key(|l| l.at);
    Ok(Export { source: Source::WhatsApp, title: "WhatsApp chat".into(), lines })
}

/// Drops the invisible marks for the writing direction and makes special spaces plain ones.
fn clean(line: &str) -> String {
    let mark = |c: char| matches!(c, '\u{200E}' | '\u{200F}' | '\u{202A}'..='\u{202E}' | '\u{FEFF}');
    line.chars().filter(|&c| !mark(c)).map(|c| if matches!(c, '\u{202F}' | '\u{00A0}') { ' ' } else { c }).collect()
}

/// The rest of a line, read from the left.
struct Reader<'a>(&'a str);

impl Reader<'_> {
    fn one(&mut self, of: &[char]) -> Option<char> {
        let c = self.0.chars().next().filter(|c| of.contains(c))?;
        self.0 = &self.0[c.len_utf8()..];
        Some(c)
    }
    /// From `least` to `most` digits.
    fn number(&mut self, least: usize, most: usize) -> Option<u32> {
        let n = self.0.bytes().take(most).take_while(u8::is_ascii_digit).count();
        if n < least {
            return None;
        }
        let value = self.0[..n].parse().ok()?;
        self.0 = &self.0[n..];
        Some(value)
    }
    /// How many white spaces were there.
    fn spaces(&mut self) -> usize {
        let before = self.0.len();
        self.0 = self.0.trim_start_matches([' ', '\t', '\x0B', '\x0C']);
        before - self.0.len()
    }
    /// `am`, `PM`, `a.m.`, `p. m.`; nothing is read when there is none.
    fn meridiem(&mut self) -> Option<bool> {
        let mut r = Reader(self.0);
        let half = r.one(&['a', 'A', 'p', 'P'])?;
        r.one(&['.']);
        r.one(&[' ', '\t']);
        r.one(&['m', 'M'])?;
        r.one(&['.']);
        self.0 = r.0;
        Some(matches!(half, 'p' | 'P'))
    }
}

/// The start of a message: date, time, and what follows.
fn head(line: &str) -> Option<Entry> {
    let mut r = Reader(line);
    let iphone = r.one(&['[']).is_some();
    let first = r.number(1, 2)?;
    r.one(&['/', '.', '-'])?;
    let second = r.number(1, 2)?;
    r.one(&['/', '.', '-'])?;
    let year = r.number(2, 4)? as i32;
    r.one(&[',']);
    if r.spaces() == 0 {
        return None;
    }
    let hour = r.number(1, 2)?;
    r.one(&[':', '.'])?;
    let minute = r.number(2, 2)?;
    let mut with_seconds = Reader(r.0);
    let seconds = with_seconds.one(&[':', '.']).and_then(|_| with_seconds.number(2, 2));
    if seconds.is_some() {
        r.0 = with_seconds.0;
    }
    let before = r.spaces();
    let pm = r.meridiem();
    if iphone {
        r.one(&[']'])?;
        r.one(&[' ', '\t'])?;
    } else {
        let after = if pm.is_some() { r.spaces() } else { before };
        if after == 0 {
            return None;
        }
        r.one(&['-'])?;
        r.one(&[' ', '\t'])?;
    }
    Some(Entry { first, second, year, hour, minute, seconds: seconds.unwrap_or(0), pm, rest: r.0.to_string() })
}

/// Whether the text only says that a picture, sound or file stood here.
fn is_media(body: &str) -> bool {
    if body.contains('\n') {
        return false;
    }
    let low = body.to_ascii_lowercase();
    low == "<media omitted>"
        || ["image", "video", "audio", "sticker", "gif", "document", "contact card"].iter().any(|k| low.strip_suffix(" omitted") == Some(*k))
        || body.strip_prefix("<attached: ").and_then(|b| b.strip_suffix('>')).is_some_and(|b| !b.is_empty())
        || body.strip_suffix(" (file attached)").is_some_and(|b| !b.is_empty())
}

#[cfg(test)]
pub(crate) mod tests {
    use chrono::{FixedOffset, TimeZone};

    use super::*;

    /// India's time, five and a half hours ahead, so results do not depend on this computer.
    pub(crate) fn india(t: NaiveDateTime) -> Option<Millis> {
        FixedOffset::east_opt(19_800)?.from_local_datetime(&t).single().map(|t| t.timestamp_millis())
    }

    fn at(y: i32, mo: u32, d: u32, h: u32, mi: u32, s: u32) -> Millis {
        india(NaiveDate::from_ymd_opt(y, mo, d).unwrap().and_hms_opt(h, mi, s).unwrap()).unwrap()
    }

    fn line(at: Millis, sender: &str, text: &str) -> Line {
        Line { at, sender: sender.into(), text: text.into(), media: false }
    }

    #[test]
    fn an_android_export_keeps_the_original_times() {
        let export = "22/12/26, 9:15\u{202F}pm - Messages and calls are end-to-end encrypted. Tap to learn more.\n\
                      22/12/26, 9:15\u{202F}pm - Priya: hi da 😊\n\
                      22/12/26, 9:16\u{202F}pm - Arun: hey!\n\
                      how are you?\n\
                      22/12/26, 9:17\u{202F}pm - Priya: <Media omitted>\n\
                      13/01/27, 12:05\u{202F}am - Arun: happy new month <This message was edited>";
        let chat = parse(export, &india).unwrap();
        assert_eq!(chat.lines.len(), 4);
        assert_eq!(chat.lines[0], line(at(2026, 12, 22, 21, 15, 0), "Priya", "hi da 😊"));
        assert_eq!(chat.lines[1].text, "hey!\nhow are you?");
        assert!(chat.lines[2].media && chat.lines[2].text.is_empty());
        assert_eq!(chat.lines[3], line(at(2027, 1, 13, 0, 5, 0), "Arun", "happy new month"));
    }

    #[test]
    fn an_iphone_export_is_month_first_when_the_date_says_so() {
        let export = "\u{200E}[12/22/26, 9:15:03 PM] Priya: hi\r\n\
                      [12/22/26, 9:16:10 PM] Arun: \u{200E}image omitted\r\n\
                      [12/23/26, 7:00:00 AM] Arun: good morning\r\n";
        let chat = parse(export, &india).unwrap();
        assert_eq!(chat.lines.len(), 3);
        assert_eq!(chat.lines[0].at, at(2026, 12, 22, 21, 15, 3));
        assert!(chat.lines[1].media);
        assert_eq!(chat.lines[2], line(at(2026, 12, 23, 7, 0, 0), "Arun", "good morning"));
    }

    #[test]
    fn unclear_dates_are_day_first_and_lines_are_put_in_order() {
        let chat = parse("05/06/2026, 21:41 - Arun: hello\n05/06/2026, 21:40 - Priya: hi", &india).unwrap();
        assert_eq!(chat.lines[0], line(at(2026, 6, 5, 21, 40, 0), "Priya", "hi"));
    }

    #[test]
    fn other_ways_of_writing_the_time_are_read() {
        for (head, h) in [("1.2.26 9.05 -", 9), ("1-2-2026, 12:05 a.m. -", 0), ("1/2/26, 12:05 P. M. -", 12), ("1/2/26, 9:05pm  -", 21)] {
            let chat = parse(&format!("{head} A: x"), &india).unwrap();
            assert_eq!(chat.lines[0].at, at(2026, 2, 1, h, 5, 0), "{head}");
        }
        assert_eq!(parse("[1/2/26 9:05:07] A: x", &india).unwrap().lines[0].at, at(2026, 2, 1, 9, 5, 7));
    }

    #[test]
    fn each_placeholder_counts_as_media() {
        for body in ["<media omitted>", "Video omitted", "GIF omitted", "Contact card omitted", "<attached: 0001.jpg>", "IMG.jpg (file attached)"] {
            assert!(parse(&format!("1/2/26, 9:05 - A: {body}\n"), &india).unwrap().lines[0].media, "{body}");
        }
        for body in ["image omitted by me", "<attached: >", "see (file attached)\nmore"] {
            assert!(!parse(&format!("1/2/26, 9:05 - A: {body}"), &india).unwrap().lines[0].media, "{body}");
        }
    }

    #[test]
    fn what_is_not_an_export_is_refused() {
        for text in ["just some notes\nnothing here", "", "1/2/26, 9:05 - a notice", "31/2/26, 9:05 - A: no such day", "1/2/26, 29:05 - A: no such hour", "1/2/26, 9:05- A: x"] {
            assert_eq!(parse(text, &india), Err(Fault::Damaged), "{text}");
        }
        let long = format!("1/2/26, 9:05 - {}: x", "n".repeat(81));
        assert_eq!(parse(&long, &india), Err(Fault::Damaged));
    }
}
