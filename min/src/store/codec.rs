//! Changes as bytes, the same way in the log file and in a backup. Numbers are big-endian.

use crate::api::{Attachment, Care, Change, Contact, Fault, Message, MessageKind, OutItem, OutKind, PetEvent, Place, Result, SharedItem, Source, Species, Status};

const KINDS: [MessageKind; 4] = [MessageKind::Text, MessageKind::Voice, MessageKind::Photo, MessageKind::Sos];
const STATUSES: [Status; 5] = [Status::Queued, Status::Sent, Status::Delivered, Status::Seen, Status::Received];
const SOURCES: [Source; 3] = [Source::Sol, Source::WhatsApp, Source::Instagram];
const OUT_KINDS: [OutKind; 6] = [OutKind::Sos, OutKind::Message, OutKind::Shared, OutKind::Pet, OutKind::Place, OutKind::Call];

/// Writes values one after the other. The numbers in `KINDS` and the like are stored: only add at the end.
struct Out<'a>(&'a mut Vec<u8>);

impl Out<'_> {
    fn u8(&mut self, v: u8) {
        self.0.push(v)
    }
    fn u32(&mut self, v: u32) {
        self.0.extend_from_slice(&v.to_be_bytes())
    }
    fn u64(&mut self, v: u64) {
        self.0.extend_from_slice(&v.to_be_bytes())
    }
    fn i64(&mut self, v: i64) {
        self.u64(v as u64)
    }
    fn bytes(&mut self, v: &[u8]) {
        self.u32(u32::try_from(v.len()).expect("a value under 4 GiB"));
        self.0.extend_from_slice(v)
    }
    fn str(&mut self, v: &str) {
        self.bytes(v.as_bytes())
    }
    fn opt<T>(&mut self, v: Option<T>, write: impl FnOnce(&mut Self, T)) {
        self.u8(v.is_some() as u8);
        if let Some(v) = v {
            write(self, v)
        }
    }
    fn one<T: PartialEq>(&mut self, all: &[T], v: T) {
        self.u8(all.iter().position(|x| *x == v).expect("every value is listed") as u8)
    }
}

/// Reads them back. Anything that does not fit is [`Fault::Damaged`].
struct In<'a>(&'a [u8]);

impl<'a> In<'a> {
    fn take(&mut self, n: usize) -> Result<&'a [u8]> {
        if n > self.0.len() {
            return Err(Fault::Damaged);
        }
        let (head, tail) = self.0.split_at(n);
        self.0 = tail;
        Ok(head)
    }
    fn array<const N: usize>(&mut self) -> Result<[u8; N]> {
        Ok(self.take(N)?.try_into().expect("taken N"))
    }
    fn u8(&mut self) -> Result<u8> {
        Ok(self.array::<1>()?[0])
    }
    fn bool(&mut self) -> Result<bool> {
        Ok(self.u8()? != 0)
    }
    fn u32(&mut self) -> Result<u32> {
        Ok(u32::from_be_bytes(self.array()?))
    }
    fn u64(&mut self) -> Result<u64> {
        Ok(u64::from_be_bytes(self.array()?))
    }
    fn i64(&mut self) -> Result<i64> {
        Ok(self.u64()? as i64)
    }
    fn bytes(&mut self) -> Result<Vec<u8>> {
        let n = self.u32()? as usize;
        Ok(self.take(n)?.to_vec())
    }
    fn str(&mut self) -> Result<String> {
        String::from_utf8(self.bytes()?).map_err(|_| Fault::Damaged)
    }
    fn opt<T>(&mut self, read: impl FnOnce(&mut Self) -> Result<T>) -> Result<Option<T>> {
        if self.bool()? { read(self).map(Some) } else { Ok(None) }
    }
    fn one<T: Copy>(&mut self, all: &[T]) -> Result<T> {
        all.get(self.u8()? as usize).copied().ok_or(Fault::Damaged)
    }
}

/// Adds one change to the end of `to`.
pub fn encode(change: &Change, to: &mut Vec<u8>) {
    let mut o = Out(to);
    match change {
        Change::AddMessage(m) => {
            o.u8(1);
            o.u64(m.row);
            o.opt(m.uid.as_deref(), |o, v| o.str(v));
            o.i64(m.sent_at);
            o.u8(m.from_me as u8);
            o.one(&KINDS, m.kind);
            o.str(&m.body);
            o.u8(m.media_missing as u8);
            o.one(&SOURCES, m.source);
            o.opt(m.status, |o, v| o.one(&STATUSES, v));
            o.opt(m.reply_to.as_deref(), |o, v| o.str(v));
        }
        Change::SetStatus(uid, status) => {
            o.u8(2);
            o.str(uid);
            o.one(&STATUSES, *status);
        }
        Change::SeenUpTo(at) => {
            o.u8(3);
            o.i64(*at);
        }
        Change::PutAttachment(a) => {
            o.u8(4);
            o.str(&a.uid);
            o.one(&KINDS, a.kind);
            o.u32(a.ms);
            o.u32(a.width);
            o.u32(a.height);
            o.str(&a.wave);
            o.bytes(&a.data);
        }
        Change::Enqueue(i) => {
            o.u8(5);
            o.str(&i.id);
            o.one(&OUT_KINDS, i.kind);
            o.opt(i.message.as_deref(), |o, v| o.str(v));
            o.bytes(&i.sealed);
            o.i64(i.created_at);
        }
        Change::Dequeue(id) => {
            o.u8(6);
            o.str(id);
        }
        Change::ClearOutbox => o.u8(7),
        Change::EnvelopeSeen(id, at) => {
            o.u8(8);
            o.str(id);
            o.i64(*at);
        }
        Change::PruneEnvelopes(older) => {
            o.u8(9);
            o.i64(*older);
        }
        Change::AddShared(s) => {
            o.u8(10);
            o.str(&s.id);
            o.i64(s.at);
            o.u8(s.by_me as u8);
            o.str(&s.kind);
            o.str(&s.data);
        }
        Change::ForgetShared(ids) => {
            o.u8(11);
            o.u32(ids.len() as u32);
            ids.iter().for_each(|id| o.str(id));
        }
        Change::AddPet(e) => {
            o.u8(12);
            o.str(&e.id);
            o.i64(e.at);
            o.u8(e.by_me as u8);
            o.str(e.care.id());
            o.opt(e.species, |o, v| o.str(v.id()));
            o.opt(e.name.as_deref(), |o, v| o.str(v));
        }
        Change::SetPlace(place) => {
            o.u8(13);
            o.opt(*place, |o, p| {
                o.i64(p.at);
                o.u64(p.lat.to_bits());
                o.u64(p.lon.to_bits());
                o.u32(p.accuracy.to_bits());
                o.u32(p.battery as u32);
                o.i64(p.until);
                o.u8(p.sos as u8);
            });
        }
        Change::SetContact(contact) => {
            o.u8(14);
            o.opt(contact.as_ref(), |o, c| {
                o.str(&c.device);
                o.str(&c.address);
                o.bytes(&c.sign_key);
                o.bytes(&c.identity);
                o.u8(c.verified as u8);
                o.u8(c.key_changed as u8);
                o.i64(c.paired_at);
            });
        }
        Change::SetMeta(k, v) => {
            o.u8(15);
            o.str(k);
            o.opt(v.as_deref(), |o, v| o.str(v));
        }
        Change::SetRatchet(k, v) => {
            o.u8(16);
            o.str(k);
            o.opt(v.as_deref(), |o, v| o.bytes(v));
        }
        Change::ClearRatchet(start) => {
            o.u8(17);
            o.str(start);
        }
    }
}

fn one(i: &mut In) -> Result<Change> {
    Ok(match i.u8()? {
        1 => {
            let row = i.u64()?;
            Change::AddMessage(Message {
                row,
                uid: i.opt(In::str)?,
                sent_at: i.i64()?,
                from_me: i.bool()?,
                kind: i.one(&KINDS)?,
                body: i.str()?,
                shortened: false,
                media_missing: i.bool()?,
                source: i.one(&SOURCES)?,
                status: i.opt(|i| i.one(&STATUSES))?,
                reply_to: i.opt(In::str)?,
            })
        }
        2 => Change::SetStatus(i.str()?, i.one(&STATUSES)?),
        3 => Change::SeenUpTo(i.i64()?),
        4 => Change::PutAttachment(Attachment { uid: i.str()?, kind: i.one(&KINDS)?, ms: i.u32()?, width: i.u32()?, height: i.u32()?, wave: i.str()?, data: i.bytes()? }),
        5 => Change::Enqueue(OutItem { id: i.str()?, kind: i.one(&OUT_KINDS)?, message: i.opt(In::str)?, sealed: i.bytes()?, created_at: i.i64()? }),
        6 => Change::Dequeue(i.str()?),
        7 => Change::ClearOutbox,
        8 => Change::EnvelopeSeen(i.str()?, i.i64()?),
        9 => Change::PruneEnvelopes(i.i64()?),
        10 => Change::AddShared(SharedItem { id: i.str()?, at: i.i64()?, by_me: i.bool()?, kind: i.str()?, data: i.str()? }),
        11 => {
            let n = i.u32()?;
            Change::ForgetShared((0..n).map(|_| i.str()).collect::<Result<_>>()?)
        }
        12 => Change::AddPet(PetEvent {
            id: i.str()?,
            at: i.i64()?,
            by_me: i.bool()?,
            care: Care::of(&i.str()?).ok_or(Fault::Damaged)?,
            species: i.opt(|i| Species::of(&i.str()?).ok_or(Fault::Damaged))?,
            name: i.opt(In::str)?,
        }),
        13 => Change::SetPlace(i.opt(|i| {
            Ok(Place {
                at: i.i64()?,
                lat: f64::from_bits(i.u64()?),
                lon: f64::from_bits(i.u64()?),
                accuracy: f32::from_bits(i.u32()?),
                battery: i.u32()? as i32,
                until: i.i64()?,
                sos: i.bool()?,
            })
        })?),
        14 => Change::SetContact(i.opt(|i| {
            Ok(Contact {
                device: i.str()?,
                address: i.str()?,
                sign_key: i.bytes()?.try_into().map_err(|_| Fault::Damaged)?,
                identity: i.bytes()?,
                verified: i.bool()?,
                key_changed: i.bool()?,
                paired_at: i.i64()?,
            })
        })?),
        15 => Change::SetMeta(i.str()?, i.opt(In::str)?),
        16 => Change::SetRatchet(i.str()?, i.opt(In::bytes)?),
        17 => Change::ClearRatchet(i.str()?),
        _ => return Err(Fault::Damaged),
    })
}

/// Reads every change in `bytes`, giving each with the number of bytes it took.
pub fn decode(bytes: &[u8], each: &mut dyn FnMut(Change, usize)) -> Result<()> {
    let mut i = In(bytes);
    while !i.0.is_empty() {
        let before = i.0.len();
        let change = one(&mut i)?;
        each(change, before - i.0.len());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    /// One of every change, with every optional part both there and not.
    pub(crate) fn one_of_each() -> Vec<Change> {
        let message = Message { reply_to: Some("r".into()), ..Message::mine("u".into(), -5, "héllo") };
        let imported = Message { uid: None, status: None, source: Source::Instagram, media_missing: true, kind: MessageKind::Sos, ..message.clone() };
        let contact = Contact { device: "d".into(), address: "a.onion".into(), sign_key: [7; 32], identity: vec![1, 2], verified: true, key_changed: false, paired_at: 3 };
        vec![
            Change::AddMessage(message),
            Change::AddMessage(imported),
            Change::SetStatus("u".into(), Status::Seen),
            Change::SeenUpTo(9),
            Change::PutAttachment(Attachment { uid: "u".into(), kind: MessageKind::Voice, ms: 1, width: 2, height: 3, wave: "ab".into(), data: vec![4, 5] }),
            Change::Enqueue(OutItem { id: "i".into(), kind: OutKind::Call, message: None, sealed: vec![0], created_at: 1 }),
            Change::Dequeue("i".into()),
            Change::ClearOutbox,
            Change::EnvelopeSeen("e".into(), 4),
            Change::PruneEnvelopes(5),
            Change::AddShared(SharedItem { id: "s".into(), at: 1, by_me: true, kind: "mood".into(), data: "{}".into() }),
            Change::ForgetShared(vec!["s".into(), "t".into()]),
            Change::AddPet(PetEvent { id: "p".into(), at: 2, by_me: false, care: Care::Adopt, species: Some(Species::Fox), name: Some("Pip".into()) }),
            Change::AddPet(PetEvent { id: "q".into(), at: 2, by_me: false, care: Care::Feed, species: None, name: None }),
            Change::SetPlace(Some(Place { at: 1, lat: -1.5, lon: 180.0, accuracy: 2.5, battery: -1, until: 2, sos: true })),
            Change::SetPlace(None),
            Change::SetContact(Some(contact)),
            Change::SetContact(None),
            Change::SetMeta("k".into(), Some("v".into())),
            Change::SetMeta("k".into(), None),
            Change::SetRatchet("k".into(), Some(vec![9])),
            Change::SetRatchet("k".into(), None),
            Change::ClearRatchet("k".into()),
        ]
    }

    #[test]
    fn every_change_comes_back_as_it_was() {
        let changes = one_of_each();
        let mut bytes = vec![];
        changes.iter().for_each(|c| encode(c, &mut bytes));
        let mut back = vec![];
        decode(&bytes, &mut |c, _| back.push(c)).unwrap();
        assert_eq!(format!("{back:?}"), format!("{changes:?}"));
        // `Debug` hides the bytes of an attachment.
        assert!(matches!(&back[4], Change::PutAttachment(a) if a.data == [4, 5]));
    }

    #[test]
    fn cut_or_unknown_bytes_are_damage_not_a_crash() {
        for c in one_of_each() {
            let mut bytes = vec![];
            encode(&c, &mut bytes);
            for end in 1..bytes.len() {
                assert_eq!(decode(&bytes[..end], &mut |_, _| {}), Err(Fault::Damaged), "{c:?} cut at {end}");
            }
        }
        assert_eq!(decode(&[99], &mut |_, _| {}), Err(Fault::Damaged));
        assert_eq!(decode(&[6, 255, 255, 255, 255], &mut |_, _| {}), Err(Fault::Damaged));
    }
}
