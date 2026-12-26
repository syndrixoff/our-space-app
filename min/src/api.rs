//! The contracts: the types all parts of Sol share, and the traits between them.
//!
//! Each trait has an in-memory stand-in in `api/fakes.rs`, so a screen or a rule can be built and
//! tested before the real part exists. Everything here is plain data or a trait; no screen, no file.

// The app itself uses only the scripted brain, the open ratchet and the loop transport.
#[cfg_attr(not(test), allow(dead_code))]
pub mod fakes;

use std::fmt;
use std::io::{Read, Write};
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

/// Milliseconds since 1970 by the wall clock. For what people see and what is stored.
pub type Millis = i64;
/// Text id of a message, item, event, call or device: 36 characters of `[0-9a-f-]`.
pub type Uid = String;
pub type Result<T> = std::result::Result<T, Fault>;

/// Why something did not work. `Display` gives a short sentence that may be shown to people.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Fault {
    /// The vault is locked: no data can be read.
    Locked,
    /// Nobody is paired yet.
    NotPaired,
    /// The safety number was not confirmed, or the contact's key changed.
    NotVerified,
    /// Too long or too big for one message.
    TooLarge,
    /// The bytes are not what they should be, or were made with another key.
    Damaged,
    /// The person said no to a permission.
    NotAllowed,
    /// This build or this device cannot do it. The text says what is missing, as a full sentence.
    Missing(&'static str),
    /// Anything else, as a full sentence.
    Other(String),
}

impl fmt::Display for Fault {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(match self {
            Fault::Locked => "Sol is locked.",
            Fault::NotPaired => "Pair with your contact first.",
            Fault::NotVerified => "Confirm the safety number first.",
            Fault::TooLarge => "That is too large to send.",
            Fault::Damaged => "This could not be read.",
            Fault::NotAllowed => "Sol was not given permission for that.",
            Fault::Missing(s) => s,
            Fault::Other(s) => s,
        })
    }
}

impl std::error::Error for Fault {}

impl From<std::io::Error> for Fault {
    fn from(e: std::io::Error) -> Self {
        Fault::Other(format!("The device reported: {e}."))
    }
}

/// A new random id (a version 4 UUID in lower case).
pub fn new_uid() -> Uid {
    let mut b = [0u8; 16];
    getrandom::fill(&mut b).expect("the system gives random bytes");
    b[6] = b[6] & 0x0f | 0x40;
    b[8] = b[8] & 0x3f | 0x80;
    let h: String = b.iter().map(|x| format!("{x:02x}")).collect();
    format!("{}-{}-{}-{}-{}", &h[..8], &h[8..12], &h[12..16], &h[16..20], &h[20..])
}

/// Whether `s` has the shape of an id. Check every id that comes from outside.
pub fn is_uid(s: &str) -> bool {
    s.len() == 36 && s.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f' | b'-'))
}

/// Something that goes on until this value is dropped: a recording, a position watch.
pub struct Stop(Option<Box<dyn FnOnce() + Send>>);

impl Stop {
    pub fn new(f: impl FnOnce() + Send + 'static) -> Self {
        Stop(Some(Box::new(f)))
    }
}

impl Drop for Stop {
    fn drop(&mut self) {
        if let Some(f) = self.0.take() {
            f()
        }
    }
}

// ---------------------------------------------------------------- chat

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum MessageKind {
    Text,
    Voice,
    Photo,
    /// An emergency message. It goes before everything else in the outbox.
    Sos,
}

/// How far a message has come. The order counts: a status never goes back.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum Status {
    Queued,
    Sent,
    Delivered,
    Seen,
    /// It came from the contact.
    Received,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Source {
    Sol,
    WhatsApp,
    Instagram,
}

/// Longest body loaded for a list, in characters. The rest comes with [`Store::full_body`].
pub const SHOWN_CHARS: usize = 600;

#[derive(Debug, Clone, PartialEq)]
pub struct Message {
    /// Number in this store. Together with `sent_at` it gives the order; it is not sent anywhere.
    /// Leave it 0 in a message to be added.
    pub row: u64,
    /// Id shared with the contact. `None` for imported history.
    pub uid: Option<Uid>,
    pub sent_at: Millis,
    pub from_me: bool,
    pub kind: MessageKind,
    /// At most [`SHOWN_CHARS`] characters when it comes from a list.
    pub body: String,
    /// `body` was cut.
    pub shortened: bool,
    /// Imported line whose picture or sound was not imported.
    pub media_missing: bool,
    pub source: Source,
    /// `None` for imported history and for what a restore brought back unsent.
    pub status: Option<Status>,
    pub reply_to: Option<Uid>,
}

impl Message {
    /// A text written just now, still to be sent.
    pub fn mine(uid: Uid, sent_at: Millis, body: impl Into<String>) -> Self {
        Message { row: 0, uid: Some(uid), sent_at, from_me: true, kind: MessageKind::Text, body: body.into(), shortened: false, media_missing: false, source: Source::Sol, status: Some(Status::Queued), reply_to: None }
    }
    /// A text that came from the contact.
    pub fn theirs(uid: Uid, sent_at: Millis, body: impl Into<String>) -> Self {
        Message { from_me: false, status: Some(Status::Received), ..Message::mine(uid, sent_at, body) }
    }
}

/// The bytes that belong to a voice message or a photo.
#[derive(Clone, PartialEq)]
pub struct Attachment {
    /// The message it belongs to.
    pub uid: Uid,
    /// `Voice` or `Photo`.
    pub kind: MessageKind,
    pub ms: u32,
    pub width: u32,
    pub height: u32,
    /// Voice: 40 hex digits, one per bar (`media::wave`).
    pub wave: String,
    /// Voice: packets, each with a two-byte big-endian length in front. Photo: a JPEG or PNG file.
    pub data: Vec<u8>,
}

impl fmt::Debug for Attachment {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "Attachment({:?}, {} bytes)", self.kind, self.data.len())
    }
}

/// The one other person.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Contact {
    /// Their device id.
    pub device: Uid,
    /// Where they are reached: 56 characters and `.onion`.
    pub address: String,
    /// Ed25519 key that signs their requests.
    pub sign_key: [u8; 32],
    /// Public identity key of their chat encryption, as the ratchet gives it.
    pub identity: Vec<u8>,
    /// The safety number was compared.
    pub verified: bool,
    /// Another key came for the same device. Nothing is sent until the number is compared again.
    pub key_changed: bool,
    pub paired_at: Millis,
}

impl Contact {
    /// Whether messages may go to them.
    pub fn trusted(&self) -> Result<()> {
        if self.verified && !self.key_changed { Ok(()) } else { Err(Fault::NotVerified) }
    }
}

/// What waits in the outbox. The newest `Place` or `Call` replaces an unsent older one.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum OutKind {
    Sos,
    Message,
    Shared,
    Pet,
    Place,
    Call,
}

/// One sealed envelope that waits until the contact's device has it. It is sent again byte for byte.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OutItem {
    pub id: Uid,
    pub kind: OutKind,
    /// The message whose status changes when it arrives.
    pub message: Option<Uid>,
    pub sealed: Vec<u8>,
    pub created_at: Millis,
}

// ---------------------------------------------------------------- shared things

/// Kind names of [`SharedItem`]. The `data` of each is a small JSON object with the fields named.
pub mod kinds {
    /// `day` (days since 1970), `q` (question number), `text`
    pub const ANSWER: &str = "answer";
    /// `mood`: the emoji
    pub const MOOD: &str = "mood";
    /// `title`, `date` (`2026-12-31`), `yearly`
    pub const DATE: &str = "date";
    /// `of`: id of the date
    pub const DATE_REMOVED: &str = "date_removed";
    /// `date`: the day the counter starts from
    pub const SINCE: &str = "since";
    /// `of`: id of the message, `emoji` (empty takes it back)
    pub const REACTION: &str = "reaction";
    /// `text`, `opens` (`2026-12-31`)
    pub const LETTER: &str = "letter";
    /// `of`
    pub const LETTER_OPENED: &str = "letter_opened";
    /// empty object: a nudge
    pub const TOUCH: &str = "touch";
    /// `text`
    pub const BUCKET: &str = "bucket";
    /// `of`, `done`
    pub const BUCKET_DONE: &str = "bucket_done";
    /// `of`
    pub const BUCKET_GONE: &str = "bucket_gone";
    /// `day`, `pick` (0 or 1)
    pub const THIS_OR_THAT: &str = "this_or_that";
    /// `on`
    pub const INSIGHTS_ON: &str = "insights_on";
    /// `day`, `v` (-100 to 100), `top`, `n`
    pub const INSIGHT: &str = "insight";
    /// `kind`, `text`
    pub const PET_NOTE: &str = "pet_note";
    /// `note`: id of the note
    pub const PET_NOTE_FOUND: &str = "pet_note_found";
}

/// Something both devices keep. Items are only ever added; the newest one wins, and taking
/// something away is an item too.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SharedItem {
    pub id: Uid,
    pub at: Millis,
    pub by_me: bool,
    /// One of [`kinds`]. Unknown kinds are kept and not shown.
    pub kind: String,
    /// A JSON object, at most 4096 characters.
    pub data: String,
}

// ---------------------------------------------------------------- pet

macro_rules! named {
    ($(#[$m:meta])* $name:ident { $($v:ident = $s:literal),+ $(,)? }) => {
        $(#[$m])*
        #[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
        pub enum $name { $($v),+ }
        impl $name {
            pub const ALL: &'static [$name] = &[$($name::$v),+];
            /// The name in messages and stored data. Never shown.
            pub fn id(self) -> &'static str {
                match self { $($name::$v => $s),+ }
            }
            pub fn of(id: &str) -> Option<Self> {
                Self::ALL.iter().copied().find(|x| x.id() == id)
            }
        }
    };
}

named!(Species { Cat = "cat", Bunny = "bunny", Bear = "bear", Penguin = "penguin", Fox = "fox", Duckling = "duckling" });
named!(
    /// Everything either person can do that changes the pet.
    Care { Adopt = "adopt", Feed = "feed", Play = "play", Hug = "hug", Pet = "pet", Rename = "rename" }
);
named!(Mood { Happy = "happy", Excited = "excited", Loving = "loving", Playful = "playful", Shy = "shy", Calm = "calm", Sleepy = "sleepy", Hungry = "hungry", Sad = "sad", Worried = "worried" });

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PetEvent {
    pub id: Uid,
    pub at: Millis,
    pub by_me: bool,
    pub care: Care,
    /// Only with `Adopt`.
    pub species: Option<Species>,
    /// Only with `Adopt` and `Rename`.
    pub name: Option<String>,
}

// ---------------------------------------------------------------- places

/// A position of this device.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Fix {
    pub at: Millis,
    pub lat: f64,
    pub lon: f64,
    /// Metres; 0 when unknown.
    pub accuracy: f32,
}

/// Where the contact is, for as long as they share it.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Place {
    pub at: Millis,
    pub lat: f64,
    pub lon: f64,
    pub accuracy: f32,
    /// 0 to 100, or -1 when unknown.
    pub battery: i32,
    /// Forgotten after this time.
    pub until: Millis,
    /// It came with an SOS.
    pub sos: bool,
}

// ---------------------------------------------------------------- calls

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CallEnd {
    HungUp,
    /// This person said no.
    Declined,
    /// The contact said no.
    TheyDeclined,
    /// The contact is in another call.
    Busy,
    NoAnswer,
    Missed,
    /// Their device could not be reached.
    Unreachable,
    /// The line could not be made or was lost.
    Failed,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum CallState {
    Idle,
    /// We called and wait.
    Calling,
    /// They call us.
    Ringing,
    Connecting,
    Active { since: Millis, muted: bool, speaker: bool, /// 0 while unknown.
        rtt_ms: u32, direct: bool },
    Ended(CallEnd),
}

// ---------------------------------------------------------------- store

/// One change to the stored data. See [`Store::commit`].
#[derive(Debug, Clone)]
pub enum Change {
    /// Left out if its `uid` is known, or for imported lines if the same line is there already
    /// (same source, time, side, text and `media_missing`).
    AddMessage(Message),
    /// Never sets a lower status than there is.
    SetStatus(Uid, Status),
    /// All own delivered messages sent up to this time were seen.
    SeenUpTo(Millis),
    PutAttachment(Attachment),
    /// Adds to the end. An item of kind `Place` or `Call` first removes the waiting one of its kind.
    Enqueue(OutItem),
    /// Id of the outbox item.
    Dequeue(Uid),
    ClearOutbox,
    /// An envelope from the contact was handled, at this time.
    EnvelopeSeen(Uid, Millis),
    /// Forgets handled envelopes older than this.
    PruneEnvelopes(Millis),
    /// Left out if the id is known.
    AddShared(SharedItem),
    /// Removes them on this device only.
    ForgetShared(Vec<Uid>),
    /// Left out if the id is known.
    AddPet(PetEvent),
    /// Kept only if newer than the place there is. `None` removes it.
    SetPlace(Option<Place>),
    SetContact(Option<Contact>),
    /// A small value by name (see [`meta`]); `None` removes it.
    SetMeta(String, Option<String>),
    /// State of the chat encryption; `None` removes it.
    SetRatchet(String, Option<Vec<u8>>),
    /// Removes all encryption state whose key starts with this.
    ClearRatchet(String),
}

/// Names of the small values. Keys that start with `pet_` go into backups too.
pub mod meta {
    /// Name sent when pairing.
    pub const MY_NAME: &str = "my_name";
    /// What the contact is called on this device.
    pub const CONTACT_NAME: &str = "contact_name";
    /// Name found in an imported chat, used when there is no other.
    pub const IMPORTED_NAME: &str = "imported_name";
    /// "0" when calls must not try a direct path.
    pub const DIRECT_CALLS: &str = "direct_calls";
    /// Phone number that gets an SOS by SMS.
    pub const SOS_NUMBER: &str = "sos_sms_number";
    /// Emergency number to dial; 112 when not set.
    pub const EMERGENCY_NUMBER: &str = "sos_dial_number";
    /// "1" when the contact's version can do vanishing messages.
    pub const CAN_VANISH: &str = "can_vanish";
    /// The activation receipt, base64.
    pub const ACTIVATION: &str = "activation";
}

/// The private data of one unlocked vault. Every method may be called from any thread; reads are
/// quick enough for a view, except `attachment`, `full_body` and `texts`.
///
/// Built so that sending and receiving can never lose or double anything: all writes of one step go
/// into one `commit`, and either all of them are there after a crash or none.
pub trait Store: Send + Sync {
    /// Does all changes or none, and returns how many of them changed something. It is on the disk
    /// when this returns.
    fn commit(&self, changes: Vec<Change>) -> Result<usize>;
    /// Goes up with every commit that changed something. Cheap: a view may ask each time.
    fn version(&self) -> u64;

    /// The newest `n` messages, oldest first, ordered by (`sent_at`, `row`).
    fn latest(&self, n: usize) -> Result<Vec<Message>>;
    #[cfg_attr(not(test), allow(dead_code))] // pages ask for a larger `latest` instead
    /// Up to `n` messages just before the one at (`sent_at`, `row`), oldest first.
    fn before(&self, sent_at: Millis, row: u64, n: usize) -> Result<Vec<Message>>;
    fn message(&self, uid: &str) -> Result<Option<Message>>;
    fn count(&self) -> Result<usize>;
    /// The whole text of a shortened message, by its `row`.
    fn full_body(&self, row: u64) -> Result<String>;
    /// Whole texts this person sent from `from` up to but not including `to`; no imported ones.
    fn texts(&self, from: Millis, to: Millis) -> Result<Vec<String>>;
    /// All photos of the chat, newest first.
    fn photos(&self) -> Result<Vec<Message>>;
    fn attachment(&self, uid: &str) -> Result<Option<Attachment>>;

    /// What waits to be sent, in the order it was added.
    fn outbox(&self) -> Result<Vec<OutItem>>;
    fn envelope_seen(&self, id: &str) -> Result<bool>;

    /// Items of one kind, oldest first by (`at`, `id`).
    fn shared(&self, kind: &str) -> Result<Vec<SharedItem>>;
    /// All events, oldest first by (`at`, `id`).
    fn pet_events(&self) -> Result<Vec<PetEvent>>;
    /// The contact's place, or `None` when there is none or its time is over at `now`.
    fn place(&self, now: Millis) -> Result<Option<Place>>;
    fn contact(&self) -> Result<Option<Contact>>;
    fn meta(&self, key: &str) -> Result<Option<String>>;
    fn ratchet(&self, key: &str) -> Result<Option<Vec<u8>>>;

    /// Map pictures (PNG files). Not part of a commit: losing one only means loading it again.
    fn tile(&self, z: u8, x: u32, y: u32) -> Result<Option<Vec<u8>>>;
    /// Keeps the 4,000 used last.
    fn put_tile(&self, z: u8, x: u32, y: u32, png: &[u8]) -> Result<()>;

    /// Wipes the key and what is in memory. Everything answers [`Fault::Locked`] from then on.
    fn close(&self);
}

// ---------------------------------------------------------------- device parts

/// Seals bytes so that only this device opens them. The hardware or system key store when there is
/// one. The output is nonce (12) + sealed bytes + tag (16).
pub trait Sealer: Send + Sync {
    /// `purpose` (for example `sol-vault-file-v1`) must be the same when opening.
    fn seal(&self, purpose: &str, plain: &[u8]) -> Result<Vec<u8>>;
    /// [`Fault::Damaged`] when it was sealed elsewhere, for another purpose, or was changed.
    fn open(&self, purpose: &str, sealed: &[u8]) -> Result<Vec<u8>>;
    /// Whether the key sits in a chip or system store that copying Sol's folder does not copy.
    /// When not, the UI must say that the passphrase alone protects a copied folder.
    fn bound_to_device(&self) -> bool;
}

/// Time. Never call the system's clock directly in a rule: tests need to turn this one.
pub trait Clock: Send + Sync {
    fn now(&self) -> Millis;
    /// Milliseconds since the device started, sleep included. People cannot set it back.
    fn uptime(&self) -> i64;
    /// Another text after each restart of the device; empty when the system does not tell.
    fn boot(&self) -> String;
}

/// Whether a device part may be used.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Permit {
    Granted,
    /// Not asked yet; call `ask`.
    Ask,
    /// For systems that tell a "no" from "not asked yet". Android does not.
    #[allow(dead_code)]
    Denied,
    /// This device or this build has none. Hide the control or say so.
    Absent,
}

/// Answer to a permission question. May come on any thread.
pub type Answer = Box<dyn FnOnce(bool) + Send>;

/// 20 ms of voice.
#[derive(Debug, Clone, PartialEq)]
pub struct Packet {
    /// Opus, 16 kHz, one channel, 320 samples.
    pub opus: Vec<u8>,
    /// Loudness, 0 to 1.
    pub level: f32,
    /// Strength of the tones from low to high, 0 to 1 each, for a moving picture of the sound.
    pub bands: [f32; BANDS],
}
/// Parts of the spectrum in a [`Packet`].
pub const BANDS: usize = 16;

/// Microphone and loudspeaker.
pub trait Audio: Send + Sync {
    fn permit(&self) -> Permit;
    fn ask(&self, done: Answer);
    /// Records until the value is dropped. `on_packet` runs on another thread every 20 ms.
    fn record(&self, on_packet: Box<dyn FnMut(Packet) + Send>) -> Result<Stop>;
    /// Opens the loudspeaker. For a call it uses the ear piece and cancels echo.
    fn speaker(&self, for_call: bool) -> Result<Box<dyn Speaker>>;
}

/// An open loudspeaker. Dropping it closes it.
pub trait Speaker: Send {
    /// Adds 20 ms to what is to be played.
    fn push(&mut self, opus: &[u8]);
    /// How many packets still wait.
    fn waiting(&self) -> usize;
    /// Loudspeaker instead of the ear piece.
    fn set_loud(&mut self, on: bool);
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Facing {
    Front,
    Back,
}

/// A picture as rows of red, green, blue, alpha bytes.
#[derive(Clone, PartialEq, Eq)]
pub struct Frame {
    pub width: u32,
    pub height: u32,
    pub rgba: Vec<u8>,
}

impl fmt::Debug for Frame {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "Frame({}x{})", self.width, self.height)
    }
}

pub trait Camera: Send + Sync {
    fn permit(&self) -> Permit;
    fn ask(&self, done: Answer);
    /// Takes one upright photo without a preview. Slow (up to 8 seconds): call it in `background`.
    fn photo(&self, facing: Facing) -> Result<Frame>;
    /// Gives upright preview pictures on another thread until the value is dropped. Skips pictures
    /// when `on_frame` is slow.
    fn watch(&self, facing: Facing, on_frame: Box<dyn FnMut(Frame) + Send>) -> Result<Stop>;
}

pub trait Location: Send + Sync {
    fn permit(&self) -> Permit;
    fn ask(&self, done: Answer);
    /// The last position the system knows. It may be old: see its `at`.
    fn last(&self) -> Option<Fix>;
    /// Gives positions at most this often, and only after this many metres, until dropped.
    fn watch(&self, every: Duration, metres: f32, on_fix: Box<dyn FnMut(Fix) + Send>) -> Result<Stop>;
}

/// A system notification. None of them names Sol, a person or a text: the title is the app's name.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Alert {
    /// "History synced" or "Notes synced".
    Message,
    /// "Urgent: open now", with the alarm sound.
    Sos,
    /// "Incoming call"; rings until it is cleared.
    Call,
    /// "Call in progress".
    InCall,
    /// "Location on until 14:30".
    Sharing { until: Millis },
}

/// What else the device can do.
pub trait Device: Send + Sync {
    /// Shows it, in place of an earlier one of the same kind.
    fn alert(&self, alert: Alert);
    /// Takes away the alert of this kind (the time in `Sharing` does not matter).
    fn clear(&self, alert: Alert);
    /// 0 to 100, or -1 when unknown.
    fn battery(&self) -> i32;
    /// Whether an SMS can be sent. Computers: `Absent`.
    fn sms(&self) -> Permit;
    fn ask_sms(&self, done: Answer);
    /// Hands the text to the phone. `Ok` does not mean that it arrived.
    fn send_sms(&self, number: &str, text: &str) -> Result<()>;
    /// Opens the dialler with the number filled in. Nothing calls by itself.
    /// [`Fault::Missing`] on a computer: then show the number as text.
    fn dial(&self, number: &str) -> Result<()>;
    /// Copies text that is private: marked so where the system can, and gone after 60 seconds.
    fn copy_secret(&self, text: &str) -> Result<()>;
    /// Vibrates: pause, on, pause, on, in milliseconds. Does nothing on computers.
    fn buzz(&self, pattern: &[u32]);
    /// The system's "remove animations" setting.
    fn calm(&self) -> bool;
}

/// Writes for the pet. Slow: only call `write` in `background`.
pub trait PetBrain: Send + Sync {
    /// The model is loaded and can write now. When false, the built-in lines speak.
    fn ready(&self) -> bool;
    /// The pet's page was opened: starts loading if there is a model. Returns at once.
    fn open(&self);
    /// The page was left: the model goes from memory a minute later.
    fn close(&self);
    /// Writes one reply. `on_text` gets the whole text so far after each piece and returns false to
    /// stop. `None` when it was stopped, failed, or did not come to its own end.
    fn write(&self, ask: &PetAsk, on_text: &mut dyn FnMut(&str) -> bool) -> Option<String>;
    /// Stops the reply being written, from any thread. A stop that comes just before `write` counts too.
    fn cancel(&self);
    /// Allows writing again after `cancel`.
    fn resume(&self);
}

#[derive(Debug, Clone, PartialEq)]
pub struct PetAsk {
    pub system: String,
    /// The JSON line about the event.
    pub event: String,
    /// GBNF grammar the reply must follow.
    pub grammar: String,
    pub seed: u32,
    pub temperature: f32,
    pub top_p: f32,
    pub max_tokens: u32,
}

// ---------------------------------------------------------------- encryption and network

/// The chat encryption between the two devices. It keeps no state itself: it reads from the store and
/// returns what has to change, and the caller puts that into the SAME commit as the message.
/// Calls for one store must come one after another.
pub trait Ratchet: Send + Sync {
    /// False for a stand-in. Then nothing may leave this device: see [`Transport::leaves_device`].
    fn is_real(&self) -> bool;
    /// This device's public keys for the invite, made at the first call. Opaque bytes.
    fn keys(&self, store: &dyn Store) -> Result<(Vec<u8>, Vec<Change>)>;
    /// The identity key inside someone's public keys, after checking their signatures.
    fn identity_in(&self, keys: &[u8]) -> Result<Vec<u8>>;
    /// Starts a session with the device those keys belong to.
    fn start(&self, store: &dyn Store, device: &str, keys: &[u8]) -> Result<Vec<Change>>;
    /// Pads (`crypto::padding`) and encrypts.
    fn encrypt(&self, store: &dyn Store, device: &str, plain: &[u8]) -> Result<(Vec<u8>, Vec<Change>)>;
    /// The reverse. A message that comes twice is [`Fault::Damaged`]; a changed key is [`Fault::NotVerified`].
    fn decrypt(&self, store: &dyn Store, device: &str, sealed: &[u8]) -> Result<(Vec<u8>, Vec<Change>)>;
    /// 60 digits, the same on both devices.
    fn safety_number(&self, store: &dyn Store, contact: &Contact) -> Result<String>;
}

/// A two-way line of bytes. `close` ends reads and writes on both sides, from any thread.
pub trait Line: Read + Write + Send {
    /// Longest time a read may wait; it then fails with `TimedOut` or `WouldBlock`.
    fn set_timeout(&self, t: Option<Duration>) -> std::io::Result<()>;
    /// A second handle, so that one thread reads while another writes.
    fn split(&self) -> std::io::Result<Box<dyn Line>>;
    fn close(&self);
}

/// Where the network is.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LinkState {
    /// This build has no network part, or it is switched off.
    Off,
    /// Connecting, in percent.
    Starting(u8),
    Ready,
}

/// The kinds of request between two devices.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Path {
    Envelope,
    Ping,
    Call,
    Pair,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SendFault {
    /// Our own network is not up yet. Try again soon.
    NotReady,
    /// No answer from their device. Try again later.
    Unreachable,
    /// Their device answered no (403 or 413).
    Refused,
}

/// Carries signed requests to the contact's device and brings theirs in.
pub trait Transport: Send + Sync {
    fn state(&self) -> LinkState;
    /// Whether bytes really leave this device. True together with a stand-in ratchet is forbidden:
    /// the messenger then refuses to send.
    fn leaves_device(&self) -> bool;
    /// This device's address, once known. It never changes.
    fn address(&self) -> Option<String>;
    /// Starts connecting and gives what comes in to `inbox`. `me` signs our requests.
    fn start(&self, me: Me, inbox: Arc<dyn Inbox>) -> Result<()>;
    /// Sends one request and waits for the answer. Slow.
    fn send(&self, to: &str, path: Path, body: &[u8], timeout: Duration) -> std::result::Result<Vec<u8>, SendFault>;
    /// Sends a `Path::Call` request on its own line. After the yes, the line belongs to the call.
    fn open_line(&self, to: &str, body: &[u8], timeout: Duration) -> std::result::Result<Box<dyn Line>, SendFault>;
    /// Fetches `https://host/path` (GET, or POST when there is a body) without telling the host who
    /// asks. Returns the status and at most `max` bytes. Slow.
    fn fetch(&self, host: &str, path: &str, body: Option<&[u8]>, max: usize) -> Result<(u16, Vec<u8>)>;
    /// Fetches `len` bytes from `from` on of a large file, or says where it has moved to. Slow.
    fn piece(&self, _host: &str, _path: &str, _from: usize, _len: usize) -> Result<Piece> {
        Err(Fault::Missing("Downloads need the network part."))
    }
    /// Uses another way through the network for the next `fetch`.
    fn new_way(&self);
    fn close(&self);
}

/// A part of a file on the web.
#[derive(Debug, Clone, PartialEq)]
pub struct Piece {
    /// 206 when `body` is the part that was asked for.
    pub status: u16,
    /// The address it was sent on to, as the host wrote it.
    pub moved: Option<String>,
    pub body: Vec<u8>,
}

/// Who this device is on the network.
#[derive(Clone)]
pub struct Me {
    pub device: Uid,
    /// Ed25519 seed. Wipe it after use.
    pub seed: [u8; 32],
}

/// Takes what comes in from the network. Runs on network threads.
pub trait Inbox: Send + Sync {
    /// The Ed25519 key a request from `sender` must be signed with; `None` refuses it. For
    /// `Path::Pair` from a stranger the key comes out of the body.
    fn key_of(&self, sender: &str, path: Path, body: &[u8]) -> Option<[u8; 32]>;
    /// Handles a request with a good signature. `None` refuses it.
    fn receive(&self, sender: &str, path: Path, body: &[u8]) -> Option<Vec<u8>>;
    /// Whether this call may start. The answer goes out first; then `take_line` gets the line.
    fn wants_line(&self, sender: &str, body: &[u8]) -> bool;
    fn take_line(&self, sender: &str, body: &[u8], line: Box<dyn Line>);
}

// ---------------------------------------------------------------- what screens can ask the chat to do

/// Longest vanishing time and the choices, in seconds.
pub const VANISH_CHOICES: [u32; 4] = [10, 60, 300, 3600];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum VanishState {
    Waiting,
    Delivered,
    Read,
}

/// A message that is only ever in memory.
#[derive(Clone, PartialEq)]
pub struct VanishMessage {
    pub id: Uid,
    pub sent_at: Millis,
    pub from_me: bool,
    pub body: String,
    /// A JPEG or PNG file.
    pub photo: Option<Arc<Vec<u8>>>,
    pub width: u32,
    pub height: u32,
    /// How long it stays once read.
    pub seconds: u32,
    pub state: VanishState,
    /// `Clock::uptime` at which it goes; `None` until it was read.
    pub goes_at: Option<i64>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PairState {
    Idle,
    /// We asked and wait for their yes. Holds the `Clock::uptime` of the start.
    Asking { since: i64 },
    /// Their device asks us, under this name.
    Asked { name: Option<String> },
    /// Paired, but the safety number is still to be compared.
    Compare,
    Done,
    /// A sentence that says why.
    Failed(String),
}

/// All that the chat's header, banners and buttons need.
#[derive(Debug, Clone, PartialEq)]
pub struct ChatStatus {
    pub contact: Option<Contact>,
    /// The name to show: the one given here, else the imported one, else "Your contact".
    pub name: String,
    pub link: LinkState,
    /// They have Sol open. Only when both share live signals.
    pub online: bool,
    pub typing: bool,
    /// Things not delivered yet.
    pub pending: usize,
    /// When the oldest of them was added.
    pub pending_since: Option<Millis>,
    /// Last time anything came from them since Sol was opened.
    pub last_heard: Option<Millis>,
    /// Their version can do vanishing messages.
    pub can_vanish: bool,
    /// Why nothing can be sent, or `None` when all is well. Show its text.
    pub blocked: Option<Fault>,
}

/// What the running chat tells the screens. Runs on any thread: only pass it on.
#[derive(Debug, Clone, PartialEq)]
pub enum ChatEvent {
    /// Something shown may have changed: read again.
    Changed,
    /// The contact's nudge came in.
    Touch,
    SosArrived,
    /// How the SMS that backs up an SOS went. A full sentence.
    SosNote(String),
    CallOffer { id: Uid, key: [u8; 32], at: Millis },
    CallEnded { id: Uid, reason: String },
}

/// The private space at work: everything a screen can do with the contact. The real one is
/// `chat::messenger::Messenger`; [`fakes::MemoryChat`] stands in for it.
///
/// `Ok` from a sending method means "stored and waiting", never "arrived": the message's status says
/// that. Methods return quickly unless marked slow, and may be called from any thread.
pub trait Chat: Send + Sync {
    fn store(&self) -> Arc<dyn Store>;
    fn status(&self) -> ChatStatus;
    /// Who gets the events. The last one given counts.
    fn listen(&self, f: Box<dyn Fn(ChatEvent) + Send + Sync>);

    /// Sends a text. Blank text is refused.
    fn send(&self, text: &str, reply_to: Option<Uid>) -> Result<Uid>;
    /// Sends a voice message or a photo. The `uid` in it is replaced by a new one, which is returned.
    fn send_media(&self, attachment: Attachment) -> Result<Uid>;
    /// Adds a shared item (`kind` of [`kinds`], `data` a JSON object) and sends it.
    fn share(&self, kind: &str, data: serde_json::Value) -> Result<SharedItem>;
    fn care(&self, care: Care, species: Option<Species>, name: Option<&str>) -> Result<PetEvent>;

    /// The emergency message, with a position if there is one. It goes before everything else, and by
    /// SMS after 15 seconds if it was not delivered and a number is saved.
    fn sos(&self, at: Option<Fix>) -> Result<Uid>;
    /// Shares a position until `until`. A newer one replaces one that still waits.
    fn share_place(&self, at: Fix, battery: i32, until: Millis) -> Result<()>;
    fn stop_place(&self) -> Result<()>;

    /// The chat is on screen, or not any more.
    fn set_active(&self, on: bool);
    /// Call with every key press; stops by itself after 6 seconds or with `false`.
    fn set_typing(&self, on: bool);
    /// Their newest message that was on screen.
    fn seen(&self, uid: &str);
    /// Tries to reach them now, and sends what waits.
    fn wake(&self);

    fn vanishing(&self) -> Vec<VanishMessage>;
    /// `photo`: a picture file with its width and height.
    fn send_vanish(&self, body: &str, photo: Option<(Vec<u8>, u32, u32)>, seconds: u32) -> Result<()>;
    /// It was on screen for half a second: its time starts on both devices.
    fn vanish_read(&self, id: &str);

    fn offer_call(&self, id: &str, key: &[u8; 32]) -> Result<()>;
    /// `reason`: `[a-z_]`, up to 16 letters.
    fn end_call(&self, id: &str, reason: &str) -> Result<()>;
    /// Accepts the contact's call `id`. Slow.
    fn open_call(&self, id: &str) -> Result<Box<dyn Line>>;
    /// Lines the contact opens for a call of ours go here; false refuses one.
    fn on_call_line(&self, f: Box<dyn Fn(&str, Box<dyn Line>) -> bool + Send + Sync>);

    /// This device's code to show, or `None` while the address is not known yet.
    fn my_code(&self) -> Option<String>;
    /// The pair page is open. Requests are only taken while it is.
    fn pair_open(&self, on: bool);
    /// Starts asking the owner of this code. Follow `pair_state`.
    fn pair_with(&self, code: &str) -> Result<()>;
    fn pair_state(&self) -> PairState;
    fn pair_cancel(&self);
    /// Answers `PairState::Asked`. `name` is what they are called here.
    fn pair_answer(&self, yes: bool, name: Option<&str>);
    fn safety_number(&self) -> Result<String>;
    /// The numbers are the same.
    fn confirm_safety(&self) -> Result<()>;
    /// Forgets the contact and the keys, keeps the history.
    fn unpair(&self) -> Result<()>;

    /// Stops all work and wipes what is only in memory. The store is closed by the session.
    fn close(&self);
}

// ---------------------------------------------------------------- all parts together

/// The device parts and network that Sol runs on. `platform::parts()` gives the real ones where they
/// exist; `fakes::parts()` gives stand-ins.
#[derive(Clone)]
pub struct Parts {
    /// Sol's own folder.
    pub folder: PathBuf,
    pub clock: Arc<dyn Clock>,
    pub sealer: Arc<dyn Sealer>,
    pub audio: Arc<dyn Audio>,
    pub camera: Arc<dyn Camera>,
    pub location: Arc<dyn Location>,
    pub device: Arc<dyn Device>,
    pub brain: Arc<dyn PetBrain>,
    pub ratchet: Arc<dyn Ratchet>,
    pub transport: Arc<dyn Transport>,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ids_have_their_shape_and_differ() {
        let (a, b) = (new_uid(), new_uid());
        assert!(is_uid(&a) && is_uid(&b) && a != b);
        assert_eq!(a.as_bytes()[14], b'4');
        assert!(!is_uid("x") && !is_uid(&a.to_uppercase().replace('-', "G")));
    }

    #[test]
    fn names_are_read_back() {
        for c in Care::ALL {
            assert_eq!(Care::of(c.id()), Some(*c));
        }
        assert_eq!(Species::of("dragon"), None);
    }

    #[test]
    fn a_changed_key_is_not_trusted() {
        let c = Contact { device: new_uid(), address: String::new(), sign_key: [0; 32], identity: vec![], verified: true, key_changed: false, paired_at: 0 };
        assert!(c.trusted().is_ok());
        assert_eq!(Contact { key_changed: true, ..c }.trusted(), Err(Fault::NotVerified));
    }

    #[test]
    fn stop_runs_once_when_dropped() {
        let n = Arc::new(std::sync::atomic::AtomicU32::new(0));
        let m = n.clone();
        drop(Stop::new(move || { m.fetch_add(1, std::sync::atomic::Ordering::SeqCst); }));
        assert_eq!(n.load(std::sync::atomic::Ordering::SeqCst), 1);
    }
}
