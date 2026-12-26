//! What travels inside the encryption: JSON with strict limits. Anything out of bounds is refused.

use base64::{engine::general_purpose::STANDARD as B64, Engine};
use serde_json::{json, Map, Value};

use crate::api::{is_uid, Fault, MessageKind, Millis, Result, Uid};

/// Longest text in characters.
pub const MAX_TEXT: usize = 65_536;
/// Largest picture or sound in bytes (420,000 characters of base64).
pub const MAX_MEDIA: usize = 315_000;
/// Longest pet name, data of a shared item and waveform, in characters.
const MAX_PET_NAME: usize = 40;
const MAX_SHARED: usize = 4_096;
const MAX_WAVE: usize = 64;
/// Nothing longer is even read.
const MAX_JSON: usize = 786_432;
const MAX_READ: usize = 100;
const MAX_REASON: usize = 16;

#[derive(Debug, Clone, PartialEq)]
pub enum Payload {
    Text { id: Uid, at: Millis, body: String, reply_to: Option<Uid> },
    /// `kind`: `Voice` or `Photo`.
    Media { id: Uid, at: Millis, kind: MessageKind, ms: u32, width: u32, height: u32, wave: String, data: Vec<u8> },
    Place { id: Uid, at: Millis, lat: f64, lon: f64, accuracy: f32, battery: i32, until: Millis },
    PlaceStop { id: Uid, at: Millis },
    Sos { id: Uid, at: Millis, place: Option<(f64, f64, f32)> },
    /// Words as sent: an unknown `care` is skipped later, not refused.
    Pet { id: Uid, at: Millis, care: String, species: Option<String>, name: Option<String> },
    /// `data`: a JSON object as text, at most 4096 characters.
    Shared { id: Uid, at: Millis, kind: String, data: String },
    Vanish { id: Uid, at: Millis, seconds: u32, body: String, photo: Option<Vec<u8>>, width: u32, height: u32 },
    VanishRead { id: Uid, at: Millis, of: Vec<Uid> },
    Call { id: Uid, at: Millis, key: [u8; 32] },
    CallEnd { id: Uid, at: Millis, reason: String },
    /// A kind this version does not know: acknowledged and skipped. Never sent.
    Unknown { id: Uid, kind: String },
}

fn longer(text: &str, most: usize) -> bool {
    text.chars().nth(most).is_some()
}

/// `Fault::TooLarge` or `Fault::Damaged` when a limit is broken.
pub fn encode(p: &Payload) -> Result<Vec<u8>> {
    use Payload as P;
    let too_large = match p {
        P::Text { body, .. } => longer(body, MAX_TEXT),
        P::Media { data, .. } => data.len() > MAX_MEDIA,
        P::Vanish { body, photo, .. } => longer(body, MAX_TEXT) || photo.as_ref().is_some_and(|p| p.len() > MAX_MEDIA),
        P::Pet { name, .. } => name.as_ref().is_some_and(|n| longer(n, MAX_PET_NAME)),
        P::Shared { data, .. } => longer(data, MAX_SHARED),
        _ => false,
    };
    if too_large {
        return Err(Fault::TooLarge);
    }
    let value = match p {
        P::Text { id, at, body, reply_to } => {
            let mut v = json!({"t": "text", "id": id, "at": at, "body": body});
            if let Some(re) = reply_to {
                v["re"] = json!(re);
            }
            v
        }
        P::Media { id, at, kind, ms, width, height, wave, data } => {
            let kind = match kind {
                MessageKind::Voice => "voice",
                MessageKind::Photo => "photo",
                _ => return Err(Fault::Damaged),
            };
            json!({"t": "media", "id": id, "at": at, "kind": kind, "ms": ms, "w": width, "h": height, "wave": wave, "data": B64.encode(data)})
        }
        P::Place { id, at, lat, lon, accuracy, battery, until } => {
            json!({"t": "loc", "id": id, "at": at, "lat": lat, "lon": lon, "acc": accuracy, "bat": battery, "until": until})
        }
        P::PlaceStop { id, at } => json!({"t": "loc-stop", "id": id, "at": at}),
        P::Sos { id, at, place } => {
            let mut v = json!({"t": "sos", "id": id, "at": at});
            if let Some((lat, lon, accuracy)) = place {
                v["lat"] = json!(lat);
                v["lon"] = json!(lon);
                v["acc"] = json!(accuracy);
            }
            v
        }
        P::Pet { id, at, care, species, name } => {
            let mut v = json!({"t": "pet", "id": id, "at": at, "care": care});
            if let Some(s) = species {
                v["species"] = json!(s);
            }
            if let Some(n) = name {
                v["name"] = json!(n);
            }
            v
        }
        P::Shared { id, at, kind, data } => json!({"t": "shared", "id": id, "at": at, "kind": kind, "data": data}),
        P::Vanish { id, at, seconds, body, photo, width, height } => {
            let mut v = json!({"t": "vanish", "id": id, "at": at, "s": seconds, "body": body});
            if let Some(photo) = photo {
                v["data"] = json!(B64.encode(photo));
                v["w"] = json!(width);
                v["h"] = json!(height);
            }
            v
        }
        P::VanishRead { id, at, of } => {
            if of.len() > MAX_READ {
                return Err(Fault::TooLarge);
            }
            json!({"t": "vanish-read", "id": id, "at": at, "of": of})
        }
        P::Call { id, at, key } => json!({"t": "call", "id": id, "at": at, "key": B64.encode(key)}),
        P::CallEnd { id, at, reason } => json!({"t": "call-end", "id": id, "at": at, "reason": reason}),
        P::Unknown { .. } => return Err(Fault::Damaged),
    };
    let out = value.to_string().into_bytes();
    // What the other side would refuse is not sent.
    decode(&out)?;
    Ok(out)
}

struct Fields(Map<String, Value>);

impl Fields {
    fn text(&self, key: &str) -> Result<&str> {
        self.0.get(key).and_then(Value::as_str).ok_or(Fault::Damaged)
    }
    /// A text that may be left out; then it is empty.
    fn optional(&self, key: &str) -> Result<&str> {
        match self.0.get(key) {
            None => Ok(""),
            Some(v) => v.as_str().ok_or(Fault::Damaged),
        }
    }
    fn at_most(&self, text: &str, most: usize) -> Result<String> {
        if longer(text, most) { Err(Fault::Damaged) } else { Ok(text.to_string()) }
    }
    fn int(&self, key: &str) -> Result<i64> {
        self.0.get(key).and_then(Value::as_i64).ok_or(Fault::Damaged)
    }
    /// A whole number from `low` to `high`; `or` when left out.
    fn within(&self, key: &str, low: u32, high: u32, or: Option<u32>) -> Result<u32> {
        match (self.0.get(key), or) {
            (None, Some(n)) => Ok(n),
            _ => u32::try_from(self.int(key)?).ok().filter(|n| (low..=high).contains(n)).ok_or(Fault::Damaged),
        }
    }
    fn number(&self, key: &str) -> Result<f64> {
        self.0.get(key).and_then(Value::as_f64).filter(|n| n.is_finite()).ok_or(Fault::Damaged)
    }
    fn degrees(&self, key: &str, most: f64) -> Result<f64> {
        Some(self.number(key)?).filter(|n| n.abs() <= most).ok_or(Fault::Damaged)
    }
    fn accuracy(&self) -> Result<f32> {
        Some(self.number("acc")?).filter(|n| *n >= 0.0).map(|n| n.min(100_000.0) as f32).ok_or(Fault::Damaged)
    }
    /// `[a-z_]`, 1 to 16 letters.
    fn word(&self, text: &str) -> Result<String> {
        let ok = (1..=MAX_REASON).contains(&text.len()) && text.bytes().all(|b| b == b'_' || b.is_ascii_lowercase());
        if ok { Ok(text.to_string()) } else { Err(Fault::Damaged) }
    }
    fn bytes(&self, text: &str) -> Result<Vec<u8>> {
        if text.len() > MAX_MEDIA / 3 * 4 {
            return Err(Fault::Damaged);
        }
        B64.decode(text).ok().filter(|b| !b.is_empty()).ok_or(Fault::Damaged)
    }
}

/// `Fault::Damaged` for everything that is not exactly right, except an unknown kind and a bad
/// `reply_to`, which is dropped.
pub fn decode(json: &[u8]) -> Result<Payload> {
    use Payload as P;
    if json.len() > MAX_JSON {
        return Err(Fault::Damaged);
    }
    let f = Fields(serde_json::from_slice(json).map_err(|_| Fault::Damaged)?);
    let id = f.text("id")?;
    if !is_uid(id) {
        return Err(Fault::Damaged);
    }
    let id = id.to_string();
    let t = f.text("t")?;
    let at = || f.int("at");
    Ok(match t {
        "text" => P::Text {
            at: at()?,
            body: f.at_most(f.text("body")?, MAX_TEXT)?,
            // A bad reference is no reason to lose the message.
            reply_to: f.0.get("re").and_then(Value::as_str).filter(|s| is_uid(s)).map(str::to_string),
            id,
        },
        "media" => {
            let kind = match f.text("kind")? {
                "voice" => MessageKind::Voice,
                "photo" => MessageKind::Photo,
                _ => return Err(Fault::Damaged),
            };
            let wave = f.optional("wave")?;
            if wave.len() > MAX_WAVE || !wave.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f')) {
                return Err(Fault::Damaged);
            }
            P::Media {
                at: at()?,
                kind,
                ms: f.within("ms", 0, 180_000, Some(0))?,
                width: f.within("w", 0, 8_192, Some(0))?,
                height: f.within("h", 0, 8_192, Some(0))?,
                wave: wave.to_string(),
                data: f.bytes(f.text("data")?)?,
                id,
            }
        }
        "loc" => P::Place {
            at: at()?,
            lat: f.degrees("lat", 90.0)?,
            lon: f.degrees("lon", 180.0)?,
            accuracy: f.accuracy()?,
            battery: f.int("bat")?.clamp(-1, 100) as i32,
            until: f.int("until")?,
            id,
        },
        "loc-stop" => P::PlaceStop { at: at()?, id },
        "sos" => {
            let place = if f.0.contains_key("lat") && f.0.contains_key("lon") {
                let accuracy = if f.0.contains_key("acc") { f.accuracy()? } else { 0.0 };
                Some((f.degrees("lat", 90.0)?, f.degrees("lon", 180.0)?, accuracy))
            } else {
                None
            };
            P::Sos { at: at()?, place, id }
        }
        "pet" => {
            let species = f.optional("species")?;
            let name = f.optional("name")?;
            P::Pet {
                at: at()?,
                care: f.word(f.text("care")?)?,
                species: if species.is_empty() { None } else { Some(f.word(species)?) },
                name: if name.is_empty() { None } else { Some(f.at_most(name, MAX_PET_NAME)?) },
                id,
            }
        }
        "shared" => {
            let data = f.at_most(f.text("data")?, MAX_SHARED)?;
            serde_json::from_str::<Map<String, Value>>(&data).map_err(|_| Fault::Damaged)?;
            P::Shared { at: at()?, kind: f.word(f.text("kind")?)?, data, id }
        }
        "vanish" => {
            let photo = f.optional("data")?;
            P::Vanish {
                at: at()?,
                seconds: f.within("s", 1, 86_400, None)?,
                body: f.at_most(f.optional("body")?, MAX_TEXT)?,
                photo: if photo.is_empty() { None } else { Some(f.bytes(photo)?) },
                width: f.within("w", 0, 8_192, Some(0))?,
                height: f.within("h", 0, 8_192, Some(0))?,
                id,
            }
        }
        "vanish-read" => {
            let of = f.0.get("of").and_then(Value::as_array).ok_or(Fault::Damaged)?;
            let of = of.iter().take(MAX_READ).filter_map(Value::as_str).filter(|s| is_uid(s)).map(str::to_string).collect();
            P::VanishRead { at: at()?, of, id }
        }
        "call" => {
            let key = B64.decode(f.text("key")?).ok().and_then(|k| <[u8; 32]>::try_from(k).ok()).ok_or(Fault::Damaged)?;
            P::Call { at: at()?, key, id }
        }
        "call-end" => P::CallEnd { at: at()?, reason: f.word(f.text("reason")?)?, id },
        other => P::Unknown { id, kind: other.chars().take(32).collect() },
    })
}

/// Body of a ping: what the version can do and, if shared, the live signals.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Ping {
    pub can_vanish: bool,
    /// `None` when the person does not share them.
    pub live: Option<Live>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Live {
    pub active: bool,
    pub typing: bool,
    /// Newest message of theirs that was on screen.
    pub seen: Option<Uid>,
}

pub fn encode_ping(p: &Ping) -> Vec<u8> {
    let mut v = Map::new();
    if p.can_vanish {
        v.insert("can".into(), json!("vanish"));
    }
    if let Some(live) = &p.live {
        v.insert("active".into(), json!(live.active));
        v.insert("typing".into(), json!(live.typing));
        if let Some(seen) = &live.seen {
            v.insert("seen".into(), json!(seen));
        }
    }
    Value::Object(v).to_string().into_bytes()
}

/// Never fails: what cannot be read counts as not said.
pub fn decode_ping(json: &[u8]) -> Ping {
    let v: Value = serde_json::from_slice(json).unwrap_or_default();
    let flag = |k: &str| v.get(k).and_then(Value::as_bool);
    let seen = v.get("seen").and_then(Value::as_str).filter(|s| is_uid(s)).map(str::to_string);
    let shared = flag("active").is_some() || flag("typing").is_some() || seen.is_some();
    Ping {
        can_vanish: v.get("can").and_then(Value::as_str) == Some("vanish"),
        live: shared.then(|| Live { active: flag("active").unwrap_or(false), typing: flag("typing").unwrap_or(false), seen }),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::new_uid;

    fn back(p: Payload) {
        assert_eq!(decode(&encode(&p).unwrap()).unwrap(), p);
    }
    fn raw(rest: &str) -> Result<Payload> {
        let id = "00000000-0000-4000-8000-000000000001";
        decode(format!("{{\"id\":\"{id}\",{rest}}}").as_bytes())
    }
    fn text(body: String, reply_to: Option<Uid>) -> Payload {
        Payload::Text { id: new_uid(), at: 1_766_418_000_000, body, reply_to }
    }

    #[test]
    fn every_kind_comes_back_the_same() {
        let id = new_uid;
        back(text("hi \u{1F60A}".into(), None));
        back(text("yes!".into(), Some(id())));
        back(Payload::Place { id: id(), at: 1, lat: 13.0827, lon: 80.2707, accuracy: 12.5, battery: 54, until: 900 });
        back(Payload::PlaceStop { id: id(), at: 5 });
        back(Payload::Sos { id: id(), at: 7, place: Some((13.0827, 80.2707, 30.0)) });
        back(Payload::Sos { id: id(), at: 7, place: None });
        back(Payload::Pet { id: id(), at: 9, care: "adopt".into(), species: Some("bunny".into()), name: Some("Mochi".into()) });
        back(Payload::Pet { id: id(), at: 9, care: "hug".into(), species: None, name: None });
        back(Payload::Shared { id: id(), at: 5, kind: "mood".into(), data: "{\"mood\":\"ok\"}".into() });
        back(Payload::Call { id: id(), at: 3, key: [7; 32] });
        back(Payload::CallEnd { id: id(), at: 4, reason: "busy".into() });
        back(Payload::Media { id: id(), at: 6, kind: MessageKind::Voice, ms: 4_200, width: 0, height: 0, wave: "0123456789abcdef".into(), data: vec![9; 900] });
        back(Payload::Media { id: id(), at: 6, kind: MessageKind::Photo, ms: 0, width: 1280, height: 960, wave: String::new(), data: vec![0, 0, 0] });
        back(Payload::Vanish { id: id(), at: 5, seconds: 10, body: "hi".into(), photo: None, width: 0, height: 0 });
        back(Payload::Vanish { id: id(), at: 5, seconds: 60, body: String::new(), photo: Some(b"hello".to_vec()), width: 4, height: 3 });
        back(Payload::VanishRead { id: id(), at: 6, of: vec![id(), id()] });
    }

    #[test]
    fn a_bad_reference_is_dropped_but_a_bad_id_refused() {
        let got = raw("\"t\":\"text\",\"at\":5,\"body\":\"hi\",\"re\":\"x'; DROP\"").unwrap();
        assert!(matches!(got, Payload::Text { reply_to: None, .. }));
        assert_eq!(decode(br#"{"t":"text","id":"x","at":1,"body":"b"}"#), Err(Fault::Damaged));
        assert_eq!(decode(b"[1]"), Err(Fault::Damaged));
        assert_eq!(decode(b"junk"), Err(Fault::Damaged));
    }

    #[test]
    fn an_unknown_kind_is_skipped_and_never_sent() {
        let got = raw("\"t\":\"something-new\",\"at\":1").unwrap();
        assert!(matches!(&got, Payload::Unknown { kind, .. } if kind == "something-new"));
        assert_eq!(encode(&got), Err(Fault::Damaged));
        let long = raw(&format!("\"t\":\"{}\"", "k".repeat(90))).unwrap();
        assert!(matches!(&long, Payload::Unknown { kind, .. } if kind.len() == 32));
    }

    #[test]
    fn limits_hold_on_both_edges() {
        back(text("a".repeat(MAX_TEXT), None));
        assert_eq!(encode(&text("a".repeat(MAX_TEXT + 1), None)), Err(Fault::TooLarge));
        let media = |data: usize, wave: String, ms: u32, width: u32| Payload::Media {
            id: new_uid(), at: 1, kind: MessageKind::Voice, ms, width, height: 0, wave, data: vec![1; data],
        };
        back(media(MAX_MEDIA, "f".repeat(64), 180_000, 8_192));
        assert_eq!(encode(&media(MAX_MEDIA + 1, String::new(), 0, 0)), Err(Fault::TooLarge));
        assert_eq!(encode(&media(0, String::new(), 0, 0)), Err(Fault::Damaged));
        assert_eq!(encode(&media(1, "f".repeat(65), 0, 0)), Err(Fault::Damaged));
        assert_eq!(encode(&media(1, "<script>".into(), 0, 0)), Err(Fault::Damaged));
        assert_eq!(encode(&media(1, String::new(), 180_001, 0)), Err(Fault::Damaged));
        assert_eq!(encode(&media(1, String::new(), 0, 8_193)), Err(Fault::Damaged));
        assert!(raw("\"t\":\"media\",\"at\":1,\"kind\":\"video\",\"data\":\"AAAA\"").is_err());
        assert!(raw("\"t\":\"loc\",\"at\":1,\"lat\":91.0,\"lon\":0.0,\"acc\":1.0,\"bat\":5,\"until\":2").is_err());
        assert!(raw("\"t\":\"loc\",\"at\":1,\"lat\":0,\"lon\":181,\"acc\":1,\"bat\":5,\"until\":2").is_err());
        assert!(raw("\"t\":\"loc\",\"at\":1,\"lat\":0,\"lon\":0,\"acc\":-1,\"bat\":5,\"until\":2").is_err());
        let clamped = raw("\"t\":\"loc\",\"at\":1,\"lat\":-90,\"lon\":180,\"acc\":1e9,\"bat\":400,\"until\":2").unwrap();
        assert!(matches!(clamped, Payload::Place { accuracy, battery: 100, .. } if accuracy == 100_000.0));
        assert!(raw("\"t\":\"pet\",\"at\":1,\"care\":\"DROP TABLE\"").is_err());
        assert!(raw(&format!("\"t\":\"pet\",\"at\":1,\"care\":\"hug\",\"name\":\"{}\"", "n".repeat(41))).is_err());
        assert!(raw("\"t\":\"shared\",\"at\":1,\"kind\":\"mood\",\"data\":\"not json\"").is_err());
        assert!(raw("\"t\":\"shared\",\"at\":1,\"kind\":\"mood\",\"data\":\"[1]\"").is_err());
        assert!(raw("\"t\":\"call\",\"at\":1,\"key\":\"short\"").is_err());
        assert!(raw("\"t\":\"call-end\",\"at\":1,\"reason\":\"Bad Word\"").is_err());
        assert!(raw("\"t\":\"vanish\",\"at\":1,\"s\":0").is_err());
        assert!(raw("\"t\":\"vanish\",\"at\":1,\"s\":86401").is_err());
        assert!(raw("\"t\":\"vanish\",\"at\":1,\"s\":86400").is_ok());
        assert!(raw("\"t\":\"text\",\"at\":1.5,\"body\":\"\"").is_err());
    }

    #[test]
    fn only_the_first_hundred_read_ids_count_and_bad_ones_drop() {
        let ids: Vec<String> = (0..120).map(|_| format!("\"{}\"", new_uid())).collect();
        let got = raw(&format!("\"t\":\"vanish-read\",\"at\":1,\"of\":[\"x\",{}]", ids.join(","))).unwrap();
        assert!(matches!(got, Payload::VanishRead { of, .. } if of.len() == 99));
    }

    #[test]
    fn a_ping_says_what_is_shared() {
        let all = Ping { can_vanish: true, live: Some(Live { active: true, typing: false, seen: Some(new_uid()) }) };
        assert_eq!(decode_ping(&encode_ping(&all)), all);
        let quiet = Ping { can_vanish: true, live: None };
        assert_eq!(encode_ping(&quiet), br#"{"can":"vanish"}"#);
        assert_eq!(decode_ping(&encode_ping(&quiet)), quiet);
        assert_eq!(decode_ping(b"junk"), Ping::default());
        assert!(!encode_ping(&Ping::default()).is_empty());
        assert_eq!(decode_ping(br#"{"seen":"nope"}"#), Ping::default());
    }
}
