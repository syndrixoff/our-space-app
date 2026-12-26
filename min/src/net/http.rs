//! A small HTTP/1.1 for two devices: POST only, strict limits, one warm line kept open.

use std::collections::HashMap;
use std::io;
use std::path::Path as File;
use std::sync::atomic::{AtomicU64, Ordering::SeqCst};
use std::sync::{Arc, Mutex, MutexGuard, Weak};
use std::time::{Duration, Instant};

use zeroize::Zeroize;

use crate::api::{Clock, Inbox, Line, LinkState, Me, Path, Result, SendFault, Transport};
use crate::net::journal::Journal;
use crate::net::peer_auth::{self, Bucket, Stamp};
use crate::net::Road;

/// Path and headers use Sol's own names: `/sol/v1/envelopes`, `/ping`, `/call`, `/pair` and
/// `X-Sol-Sender`, `-Time`, `-Nonce`, `-Signature`.
pub const MAX_BODY: usize = 786_432;
pub const MAX_LINE: usize = 8_192;
pub const MAX_HEAD: usize = 16_384;

const PATHS: [(Path, &str); 4] =
    [(Path::Envelope, "/sol/v1/envelopes"), (Path::Ping, "/sol/v1/ping"), (Path::Call, "/sol/v1/call"), (Path::Pair, "/sol/v1/pair")];
/// A pairing request of a stranger is small.
const MAX_STRANGER: usize = 8_192;
/// Lines from outside at the same time. More are closed at once.
const MAX_INBOUND: usize = 8;
/// A new line has this long to show who it is; a known one may stay quiet much longer.
const FIRST_WAIT: Duration = Duration::from_secs(15);
const IDLE_WAIT: Duration = Duration::from_secs(900);
/// The body of a request may take this long altogether when the sender is known.
const BODY_WAIT: Duration = Duration::from_secs(300);
/// A warm line that does not answer in this time is dead.
const WARM_WAIT: Duration = Duration::from_secs(10);

fn path_name(path: Path) -> &'static str {
    PATHS.iter().find(|p| p.0 == path).expect("every path has a name").1
}

/// One request as read from a line.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Request {
    pub method: String,
    pub path: String,
    /// Names in lower case. A name that comes twice is an error.
    pub headers: Vec<(String, String)>,
    pub body: Vec<u8>,
}

impl Request {
    fn header(&self, name: &str) -> &str {
        self.headers.iter().find(|h| h.0 == name).map_or("", |h| &h.1)
    }
}

/// Why a request could not be read; the number is the HTTP status to answer.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Bad(pub u16);

/// Reads that must all be done by one moment. A wait for each read alone would let somebody who sends
/// a byte now and then keep a line for ever, and there are only a few.
struct Until<'a> {
    line: &'a mut dyn Line,
    end: Instant,
}

impl<'a> Until<'a> {
    fn new(line: &'a mut dyn Line, wait: Duration) -> Self {
        Until { line, end: Instant::now() + wait }
    }
}

impl io::Read for Until<'_> {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        let left = self.end.saturating_duration_since(Instant::now());
        if left.is_zero() {
            return Err(io::ErrorKind::TimedOut.into());
        }
        self.line.set_timeout(Some(left))?;
        self.line.read(out)
    }
}

/// One line of text without its end. `None`: the stream ended before anything came.
/// Read byte by byte, so nothing that follows the request is swallowed.
fn text_line(from: &mut dyn io::Read) -> io::Result<Option<String>> {
    let mut out = vec![];
    let mut byte = [0u8];
    loop {
        match from.read(&mut byte) {
            Ok(0) if out.is_empty() => return Ok(None),
            Ok(0) => return Err(io::ErrorKind::UnexpectedEof.into()),
            Ok(_) if byte[0] == b'\n' => break,
            Ok(_) => out.push(byte[0]),
            Err(e) if e.kind() == io::ErrorKind::Interrupted => {}
            Err(e) => return Err(e),
        }
        if out.len() > MAX_LINE {
            return Err(io::ErrorKind::InvalidData.into());
        }
    }
    if out.last() == Some(&b'\r') {
        out.pop();
    }
    String::from_utf8(out).map(Some).map_err(|_| io::ErrorKind::InvalidData.into())
}

fn headers(from: &mut dyn io::Read) -> io::Result<Vec<(String, String)>> {
    let bad = || io::Error::from(io::ErrorKind::InvalidData);
    let mut all: Vec<(String, String)> = vec![];
    let mut size = 0;
    loop {
        let line = text_line(from)?.ok_or(io::ErrorKind::UnexpectedEof)?;
        if line.is_empty() {
            return Ok(all);
        }
        size += line.len();
        let (name, value) = line.split_once(':').ok_or_else(bad)?;
        let name = name.trim().to_ascii_lowercase();
        if size > MAX_HEAD || name.is_empty() || all.iter().any(|h| h.0 == name) {
            return Err(bad());
        }
        all.push((name, value.trim().to_string()));
    }
}

/// The length in `content-length`, digits only.
fn length(headers: &[(String, String)]) -> Option<usize> {
    let text = &headers.iter().find(|h| h.0 == "content-length")?.1;
    if text.is_empty() || !text.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    Some(text.parse().unwrap_or(usize::MAX))
}

/// The request without its body, and how long the body is.
fn read_head(line: &mut dyn io::Read) -> std::result::Result<Option<(Request, usize)>, Bad> {
    let first = match text_line(line) {
        Ok(Some(first)) => first,
        Ok(None) => return Ok(None),
        // Nothing came at all for too long: the line is simply closed.
        Err(e) if matches!(e.kind(), io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock) => return Ok(None),
        Err(_) => return Err(Bad(400)),
    };
    let parts: Vec<&str> = first.split(' ').collect();
    let &[method, path, version] = parts.as_slice() else { return Err(Bad(404)) };
    if method != "POST" || version != "HTTP/1.1" || !PATHS.iter().any(|p| p.1 == path) {
        return Err(Bad(404));
    }
    let headers = headers(line).map_err(|_| Bad(400))?;
    if headers.iter().any(|h| h.0 == "transfer-encoding") {
        return Err(Bad(400));
    }
    let size = length(&headers).ok_or(Bad(411))?;
    if !(1..=MAX_BODY).contains(&size) {
        return Err(Bad(413));
    }
    Ok(Some((Request { method: method.into(), path: path.into(), headers, body: vec![] }, size)))
}

fn read_body(line: &mut dyn io::Read, size: usize) -> io::Result<Vec<u8>> {
    let mut body = vec![0; size];
    line.read_exact(&mut body)?;
    Ok(body)
}

#[cfg(test)]
/// `Ok(None)`: the line ended between two requests.
pub fn read_request(line: &mut dyn Line) -> std::result::Result<Option<Request>, Bad> {
    let Some((mut request, size)) = read_head(line)? else { return Ok(None) };
    request.body = read_body(line, size).map_err(|_| Bad(400))?;
    Ok(Some(request))
}

/// Head and body go out in one write.
pub fn write_request(line: &mut dyn Line, request: &Request) -> io::Result<()> {
    let mut out = format!("{} {} HTTP/1.1\r\n", request.method, request.path);
    for (name, value) in &request.headers {
        if name != "content-length" {
            out += &format!("{name}: {value}\r\n");
        }
    }
    out += &format!("content-length: {}\r\n\r\n", request.body.len());
    let mut out = out.into_bytes();
    out.extend(&request.body);
    line.write_all(&out)?;
    line.flush()
}

struct Reply {
    status: u16,
    body: Vec<u8>,
    close: bool,
}

fn read_full_reply(line: &mut dyn Line, max: usize) -> io::Result<Reply> {
    let bad = || io::Error::from(io::ErrorKind::InvalidData);
    let first = text_line(line)?.ok_or(io::ErrorKind::UnexpectedEof)?;
    let mut parts = first.splitn(3, ' ');
    if !matches!(parts.next(), Some("HTTP/1.1" | "HTTP/1.0")) {
        return Err(bad());
    }
    let status = parts.next().filter(|s| s.len() == 3).and_then(|s| s.parse().ok()).ok_or_else(bad)?;
    let headers = headers(line)?;
    let size = length(&headers).ok_or_else(bad)?;
    if size > max {
        return Err(bad());
    }
    let close = headers.iter().any(|h| h.0 == "connection" && h.1.eq_ignore_ascii_case("close"));
    Ok(Reply { status, body: read_body(line, size)?, close })
}

#[cfg(test)]
/// Status and body.
pub fn read_reply(line: &mut dyn Line, max: usize) -> io::Result<(u16, Vec<u8>)> {
    read_full_reply(line, max).map(|r| (r.status, r.body))
}

fn reply(line: &mut dyn Line, status: u16, body: &[u8], keep: bool) -> io::Result<()> {
    let name = match status {
        200 => "OK",
        400 => "Bad Request",
        403 => "Forbidden",
        404 => "Not Found",
        411 => "Length Required",
        413 => "Content Too Large",
        422 => "Unprocessable Content",
        429 => "Too Many Requests",
        _ => "Error",
    };
    let connection = if keep { "keep-alive" } else { "close" };
    let mut out = format!(
        "HTTP/1.1 {status} {name}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: {connection}\r\n\r\n",
        body.len()
    )
    .into_bytes();
    out.extend(body);
    line.write_all(&out)?;
    line.flush()
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

struct Shared {
    road: Arc<dyn Road>,
    clock: Arc<dyn Clock>,
    /// Set by `start`, taken by `close`.
    me: Mutex<Option<(Me, Arc<dyn Inbox>)>>,
    journal: Mutex<Journal>,
    all: Mutex<Bucket>,
    strangers: Mutex<Bucket>,
    known: Mutex<HashMap<String, Bucket>>,
    /// Our open line to each address.
    warm: Mutex<HashMap<String, Box<dyn Line>>>,
    /// A handle on each line from outside, to close it.
    inbound: Mutex<HashMap<u64, Box<dyn Line>>>,
    next: AtomicU64,
}

/// The [`Transport`] over a [`Road`]: signs and checks requests, limits rates and lines, keeps the
/// replay journal, and uses the warm line first (10 seconds) before it dials a new one.
pub struct Peer {
    shared: Arc<Shared>,
}

impl Peer {
    /// `folder` keeps the replay journal.
    pub fn new(road: Arc<dyn Road>, clock: Arc<dyn Clock>, folder: &File) -> Result<Self> {
        let journal = Journal::open(&folder.join("nonces.bin"), clock.now())?;
        let shared = Shared {
            road,
            clock,
            me: Mutex::default(),
            journal: Mutex::new(journal),
            all: Mutex::new(Bucket::new(192, 128)),
            strangers: Mutex::new(Bucket::new(4, 1)),
            known: Mutex::default(),
            warm: Mutex::default(),
            inbound: Mutex::default(),
            next: AtomicU64::new(0),
        };
        Ok(Peer { shared: Arc::new(shared) })
    }
}

impl Shared {
    /// Takes a line from outside, within the limit, until it ends or becomes a call.
    fn accept(&self, line: Box<dyn Line>) {
        let n = self.next.fetch_add(1, SeqCst);
        {
            let mut inbound = lock(&self.inbound);
            let Ok(handle) = line.split() else { return line.close() };
            if inbound.len() >= MAX_INBOUND {
                return line.close();
            }
            inbound.insert(n, handle);
        }
        let call = self.serve(line);
        lock(&self.inbound).remove(&n);
        if let Some((inbox, sender, body, line)) = call {
            inbox.take_line(&sender, &body, line);
        }
    }

    /// Answers requests one after another. Gives the line back when it now belongs to a call.
    #[allow(clippy::type_complexity)]
    fn serve(&self, mut line: Box<dyn Line>) -> Option<(Arc<dyn Inbox>, String, Vec<u8>, Box<dyn Line>)> {
        let mut wait = FIRST_WAIT;
        loop {
            match self.one(line.as_mut(), wait) {
                Next::Wait => wait = IDLE_WAIT,
                Next::Refuse(status) => {
                    let _ = reply(line.as_mut(), status, b"", false);
                    break;
                }
                Next::Close => break,
                Next::Call(inbox, sender, body) => {
                    line.set_timeout(None).ok()?;
                    return Some((inbox, sender, body, line));
                }
            }
        }
        line.close();
        None
    }

    /// One request, whose head must be there within `wait`. The order of the checks decides which
    /// status an outsider sees.
    fn one(&self, line: &mut dyn Line, wait: Duration) -> Next {
        let head = read_head(&mut Until::new(line, wait));
        if matches!(head, Ok(None)) {
            return Next::Close;
        }
        if !lock(&self.all).take(self.clock.uptime()) {
            return Next::Refuse(429);
        }
        let (mut request, size) = match head {
            Ok(Some(head)) => head,
            Ok(None) => return Next::Close,
            Err(Bad(status)) => return Next::Refuse(status),
        };
        let Some(inbox) = lock(&self.me).as_ref().map(|m| m.1.clone()) else { return Next::Close };
        let Some(path) = PATHS.iter().find(|p| p.1 == request.path).map(|p| p.0) else { return Next::Refuse(404) };
        let sender = request.header("x-sol-sender").to_string();
        // Only the contact has a key for a ping, so this asks "do we know them?" before any body is read.
        let known = inbox.key_of(&sender, Path::Ping, b"").is_some();
        if !known {
            if path != Path::Pair || size > MAX_STRANGER {
                return Next::Refuse(403);
            }
            if !lock(&self.strangers).take(self.clock.uptime()) {
                return Next::Refuse(429);
            }
        }
        let Ok(time) = request.header("x-sol-time").parse() else { return Next::Refuse(403) };
        match read_body(&mut Until::new(line, if known { BODY_WAIT } else { wait }), size) {
            Ok(body) => request.body = body,
            Err(_) => return Next::Close,
        }
        let Some(key) = inbox.key_of(&sender, path, &request.body) else { return Next::Refuse(403) };
        let stamp = Stamp {
            sender: sender.clone(),
            time,
            nonce: request.header("x-sol-nonce").to_string(),
            signature: request.header("x-sol-signature").to_string(),
        };
        if !peer_auth::check(&key, &stamp, "POST", &request.path, &request.body) {
            return Next::Refuse(403);
        }
        if known && !lock(&self.known).entry(sender.clone()).or_insert_with(|| Bucket::new(64, 32)).take(self.clock.uptime()) {
            return Next::Refuse(429);
        }
        let now = self.clock.now();
        if !peer_auth::in_window(now, time) {
            return Next::Refuse(422);
        }
        if !matches!(lock(&self.journal).claim(&sender, &stamp.nonce, time, now), Ok(true)) {
            return Next::Refuse(403);
        }
        if path == Path::Call {
            if !inbox.wants_line(&sender, &request.body) || reply(line, 200, b"", true).is_err() {
                return Next::Refuse(403);
            }
            return Next::Call(inbox, sender, request.body);
        }
        let Some(answer) = inbox.receive(&sender, path, &request.body) else { return Next::Refuse(403) };
        // A stranger gets its answer and nothing more.
        match reply(line, 200, &answer, known) {
            Ok(()) if known => Next::Wait,
            _ => Next::Close,
        }
    }

    /// Signs one request, sends it over `line` and reads the reply.
    fn exchange(&self, line: &mut dyn Line, to: &str, path: Path, body: &[u8]) -> io::Result<Reply> {
        let Some((mut me, _)) = lock(&self.me).clone() else { return Err(io::ErrorKind::NotConnected.into()) };
        let stamp = peer_auth::sign(&me, self.clock.now(), "POST", path_name(path), body);
        me.seed.zeroize();
        let header = |n: &str, v: String| (n.to_string(), v);
        let request = Request {
            method: "POST".into(),
            path: path_name(path).into(),
            headers: vec![
                header("host", to.into()),
                header("content-type", "application/json".into()),
                header("x-sol-sender", stamp.sender),
                header("x-sol-time", stamp.time.to_string()),
                header("x-sol-nonce", stamp.nonce),
                header("x-sol-signature", stamp.signature),
            ],
            body: body.to_vec(),
        };
        write_request(line, &request)?;
        read_full_reply(line, MAX_BODY)
    }

    fn ready(&self, body: &[u8]) -> std::result::Result<(), SendFault> {
        if lock(&self.me).is_none() || self.road.state() != LinkState::Ready {
            return Err(SendFault::NotReady);
        }
        if body.is_empty() || body.len() > MAX_BODY {
            return Err(SendFault::Refused);
        }
        Ok(())
    }

    fn dial(&self, to: &str, timeout: Duration) -> std::result::Result<Box<dyn Line>, SendFault> {
        let line = self.road.dial(to, timeout).map_err(|_| SendFault::Unreachable)?;
        line.set_timeout(Some(timeout)).map_err(|_| SendFault::Unreachable)?;
        Ok(line)
    }

    fn close_lines(&self) {
        lock(&self.warm).drain().for_each(|(_, l)| l.close());
        lock(&self.inbound).values().for_each(|l| l.close());
    }
}

enum Next {
    Wait,
    Refuse(u16),
    Close,
    Call(Arc<dyn Inbox>, String, Vec<u8>),
}

/// Their "no" to this very request, as opposed to "slow down" or "your clock is off".
fn fault(status: u16) -> SendFault {
    if status == 403 || status == 413 { SendFault::Refused } else { SendFault::Unreachable }
}

impl Transport for Peer {
    fn state(&self) -> LinkState {
        self.shared.road.state()
    }
    fn leaves_device(&self) -> bool {
        self.shared.road.leaves_device()
    }
    fn address(&self) -> Option<String> {
        self.shared.road.address()
    }
    fn start(&self, me: Me, inbox: Arc<dyn Inbox>) -> Result<()> {
        let mut seed = me.seed;
        *lock(&self.shared.me) = Some((me, inbox));
        // Weak: the road must not keep the peer alive.
        let shared: Weak<Shared> = Arc::downgrade(&self.shared);
        let opened = self.shared.road.open(&seed, Box::new(move |line| match shared.upgrade() {
            Some(shared) => shared.accept(line),
            None => line.close(),
        }));
        seed.zeroize();
        opened
    }
    fn send(&self, to: &str, path: Path, body: &[u8], timeout: Duration) -> std::result::Result<Vec<u8>, SendFault> {
        let s = &self.shared;
        s.ready(body)?;
        let warm = lock(&s.warm).remove(to);
        let used = warm.and_then(|mut line| {
            line.set_timeout(Some(WARM_WAIT.min(timeout))).ok()?;
            // A stale line fails here; then a new one is dialled.
            s.exchange(line.as_mut(), to, path, body).ok().map(|r| (line, r))
        });
        let (line, got) = match used {
            Some(used) => used,
            None => {
                let mut line = s.dial(to, timeout)?;
                let got = s.exchange(line.as_mut(), to, path, body).map_err(|_| SendFault::Unreachable)?;
                (line, got)
            }
        };
        if got.status != 200 || got.close {
            line.close();
        } else if let Some(old) = lock(&s.warm).insert(to.to_string(), line) {
            old.close();
        }
        if got.status == 200 { Ok(got.body) } else { Err(fault(got.status)) }
    }
    fn open_line(&self, to: &str, body: &[u8], timeout: Duration) -> std::result::Result<Box<dyn Line>, SendFault> {
        let s = &self.shared;
        s.ready(body)?;
        let mut line = s.dial(to, timeout)?;
        let got = s.exchange(line.as_mut(), to, Path::Call, body).map_err(|_| SendFault::Unreachable)?;
        if got.status != 200 || got.close {
            line.close();
            return Err(if got.status == 200 { SendFault::Refused } else { fault(got.status) });
        }
        line.set_timeout(None).map_err(|_| SendFault::Unreachable)?;
        Ok(line)
    }
    fn fetch(&self, host: &str, path: &str, body: Option<&[u8]>, max: usize) -> Result<(u16, Vec<u8>)> {
        self.shared.road.fetch(host, path, body, max)
    }
    fn piece(&self, host: &str, path: &str, from: usize, len: usize) -> Result<crate::api::Piece> {
        self.shared.road.piece(host, path, from, len)
    }
    fn new_way(&self) {
        self.shared.road.new_way()
    }
    fn close(&self) {
        self.shared.road.close();
        if let Some((mut me, _)) = lock(&self.shared.me).take() {
            me.seed.zeroize();
        }
        self.shared.close_lines();
    }
}

impl Drop for Peer {
    fn drop(&mut self) {
        self.close();
    }
}

#[cfg(test)]
mod tests {
    use std::io::{Read, Write};

    use super::*;
    use crate::api::fakes::{line_pair, ManualClock, MemoryLine};
    use crate::api::new_uid;
    use crate::crypto;
    use crate::files::test_folder;
    use crate::net::memory::roads;

    const SECOND: Duration = Duration::from_secs(5);
    const NOW: i64 = 1_766_418_000_000;

    /// Knows one contact; a stranger may pair while `open`, with the key at the start of the body.
    #[derive(Default)]
    struct Desk {
        contact: Mutex<Option<(String, [u8; 32])>>,
        open: std::sync::atomic::AtomicBool,
        got: Mutex<Vec<(Path, Vec<u8>)>>,
        lines: Mutex<Vec<Box<dyn Line>>>,
    }

    impl Inbox for Desk {
        fn key_of(&self, sender: &str, path: Path, body: &[u8]) -> Option<[u8; 32]> {
            match lock(&self.contact).clone() {
                Some((id, key)) if id == sender => Some(key),
                _ if path == Path::Pair && self.open.load(SeqCst) => body.get(..32)?.try_into().ok(),
                _ => None,
            }
        }
        fn receive(&self, _: &str, path: Path, body: &[u8]) -> Option<Vec<u8>> {
            if body == b"no" {
                return None;
            }
            lock(&self.got).push((path, body.to_vec()));
            Some(b"yes".to_vec())
        }
        fn wants_line(&self, _: &str, body: &[u8]) -> bool {
            body == b"ring"
        }
        fn take_line(&self, _: &str, _: &[u8], line: Box<dyn Line>) {
            lock(&self.lines).push(line);
        }
    }

    struct Side {
        me: Me,
        desk: Arc<Desk>,
        peer: Peer,
        clock: Arc<ManualClock>,
    }

    fn side(road: Arc<dyn Road>, name: &str) -> Side {
        let clock = Arc::new(ManualClock::new(NOW));
        let desk = Arc::new(Desk::default());
        let me = Me { device: new_uid(), seed: crypto::random() };
        let peer = Peer::new(road, clock.clone(), &test_folder(name)).unwrap();
        peer.start(me.clone(), desk.clone()).unwrap();
        Side { me, desk, peer, clock }
    }

    /// Two that are each other's contact.
    fn two(name: &str) -> (Side, Side) {
        let (a, b) = roads();
        let (a, b) = (side(a, &format!("{name}_a")), side(b, &format!("{name}_b")));
        *lock(&a.desk.contact) = Some((b.me.device.clone(), crypto::public_key(&b.me.seed)));
        *lock(&b.desk.contact) = Some((a.me.device.clone(), crypto::public_key(&a.me.seed)));
        (a, b)
    }

    fn address(s: &Side) -> String {
        s.peer.address().unwrap()
    }

    /// A signed request from `me`, ready to be changed before it is written.
    fn request(me: &Me, path: Path, time: i64, body: &[u8]) -> Request {
        let s = peer_auth::sign(me, time, "POST", path_name(path), body);
        let h = |n: &str, v: String| (n.to_string(), v);
        Request {
            method: "POST".into(),
            path: path_name(path).into(),
            headers: vec![h("x-sol-sender", s.sender), h("x-sol-time", s.time.to_string()), h("x-sol-nonce", s.nonce), h("x-sol-signature", s.signature)],
            body: body.to_vec(),
        }
    }

    /// Sends raw bytes to `to` on a fresh line, gives the status and waits until the line is gone.
    fn raw(road: &Arc<dyn Road>, to: &Side, sent: &[u8]) -> u16 {
        let mut line = road.dial(&address(to), SECOND).unwrap();
        line.set_timeout(Some(SECOND)).unwrap();
        line.write_all(sent).unwrap();
        let status = read_reply(line.as_mut(), MAX_BODY).unwrap().0;
        line.close();
        while !lock(&to.peer.shared.inbound).is_empty() {
            std::thread::yield_now();
        }
        status
    }

    fn bytes(r: &Request) -> Vec<u8> {
        let (mut a, mut b) = line_pair();
        write_request(&mut a, r).unwrap();
        a.close();
        let mut out = vec![];
        b.read_to_end(&mut out).unwrap();
        out
    }

    fn pipe(sent: &[u8]) -> MemoryLine {
        let (mut a, b) = line_pair();
        a.write_all(sent).unwrap();
        a.close();
        b
    }

    #[test]
    fn a_request_reads_back_and_bad_ones_name_their_status() {
        let me = Me { device: new_uid(), seed: crypto::random() };
        let sent = request(&me, Path::Ping, NOW, b"{}");
        let mut line = pipe(&bytes(&sent));
        let got = read_request(&mut line).unwrap().unwrap();
        assert_eq!((got.path.as_str(), got.body.as_slice(), got.header("x-sol-sender")), ("/sol/v1/ping", &b"{}"[..], me.device.as_str()));
        assert_eq!(read_request(&mut line), Ok(None));
        let bad = |text: &str| read_request(&mut pipe(text.as_bytes())).unwrap_err().0;
        let p = "POST /sol/v1/ping HTTP/1.1\r\n";
        assert_eq!(bad("GET /sol/v1/ping HTTP/1.1\r\n\r\n"), 404);
        assert_eq!(bad("POST /other HTTP/1.1\r\n\r\n"), 404);
        assert_eq!(bad("POST /sol/v1/ping HTTP/1.0\r\n\r\n"), 404);
        assert_eq!(bad("nonsense\r\n\r\n"), 404);
        assert_eq!(bad(&format!("{p}transfer-encoding: chunked\r\ncontent-length: 1\r\n\r\nx")), 400);
        assert_eq!(bad(&format!("{p}a: 1\r\nA: 2\r\n\r\n")), 400);
        assert_eq!(bad(&format!("{p}no colon\r\n\r\n")), 400);
        assert_eq!(bad(&format!("{p}a: {}\r\n\r\n", "x".repeat(MAX_LINE))), 400);
        let many: String = (0..3).map(|i| format!("h{i}: {}\r\n", "x".repeat(6_000))).collect();
        assert_eq!(bad(&format!("{p}{many}\r\n")), 400);
        assert_eq!(bad(&format!("{p}content-length: 5\r\n\r\nab")), 400);
        assert_eq!(bad(&format!("{p}\r\n")), 411);
        assert_eq!(bad(&format!("{p}content-length: +1\r\n\r\nx")), 411);
        assert_eq!(bad(&format!("{p}content-length: 0\r\n\r\n")), 413);
        assert_eq!(bad(&format!("{p}content-length: {}\r\n\r\n", MAX_BODY + 1)), 413);
        assert_eq!(bad(&format!("{p}content-length: {}\r\n\r\n", "9".repeat(40))), 413);
    }

    #[test]
    fn requests_go_both_ways_over_one_warm_line() {
        let (a, b) = two("warm");
        for n in 0..3 {
            assert_eq!(a.peer.send(&address(&b), Path::Envelope, &[b'a', n], SECOND), Ok(b"yes".to_vec()));
        }
        assert_eq!(b.peer.send(&address(&a), Path::Ping, b"{}", SECOND), Ok(b"yes".to_vec()));
        assert_eq!(lock(&b.desk.got).len(), 3);
        assert_eq!(lock(&b.peer.shared.inbound).len(), 1, "one line carried all three");
        // The warm line went stale: a new one is dialled without anyone noticing.
        lock(&a.peer.shared.warm).values().for_each(|l| l.close());
        assert!(a.peer.send(&address(&b), Path::Envelope, b"again", SECOND).is_ok());
    }

    #[test]
    fn each_refusal_has_its_status() {
        let (a, b) = two("status");
        let road = a.peer.shared.road.clone();
        let send = |sent: &[u8]| raw(&road, &b, sent);
        let ok = request(&a.me, Path::Ping, NOW, b"{}");
        assert_eq!(send(&bytes(&ok)), 200);
        assert_eq!(send(&bytes(&ok)), 403, "a replay");
        assert_eq!(send(b"GET / HTTP/1.1\r\n\r\n"), 404);
        assert_eq!(send(b"POST /sol/v1/ping HTTP/1.1\r\nbad\r\n\r\n"), 400);
        assert_eq!(send(b"POST /sol/v1/ping HTTP/1.1\r\n\r\n"), 411);
        assert_eq!(send(b"POST /sol/v1/ping HTTP/1.1\r\ncontent-length: 786433\r\n\r\n"), 413);
        assert_eq!(send(&bytes(&request(&a.me, Path::Ping, NOW - peer_auth::WINDOW - 1, b"{}"))), 422);
        let mut changed = request(&a.me, Path::Ping, NOW, b"{}");
        changed.body = b"[]".to_vec();
        assert_eq!(send(&bytes(&changed)), 403);
        let stranger = Me { device: new_uid(), seed: crypto::random() };
        assert_eq!(send(&bytes(&request(&stranger, Path::Envelope, NOW, b"{}"))), 403);
        assert_eq!(send(&bytes(&request(&a.me, Path::Envelope, NOW, b"no"))), 403);
        // Too many at once: the contact's bucket holds 64.
        let statuses: Vec<u16> = (0..80).map(|_| send(&bytes(&request(&a.me, Path::Ping, NOW, b"{}")))).collect();
        assert!(statuses.contains(&429));
        b.clock.pass(10_000);
        assert_eq!(send(&bytes(&request(&a.me, Path::Ping, NOW, b"{}"))), 200);
    }

    #[test]
    fn a_stranger_may_only_ask_to_pair_while_open_small_and_slowly() {
        let (a, b) = roads();
        let (a, b) = (side(a, "stranger_a"), side(b, "stranger_b"));
        let mut body = crypto::public_key(&a.me.seed).to_vec();
        body.extend(b"hello");
        let to = address(&b);
        assert_eq!(a.peer.send(&to, Path::Pair, &body, SECOND), Err(SendFault::Refused), "not open");
        b.desk.open.store(true, SeqCst);
        assert_eq!(a.peer.send(&to, Path::Envelope, &body, SECOND), Err(SendFault::Refused));
        assert_eq!(a.peer.send(&to, Path::Pair, &body, SECOND), Ok(b"yes".to_vec()));
        assert!(lock(&a.peer.shared.warm).is_empty(), "a stranger's line is closed");
        let big = [&body[..], &[0; MAX_STRANGER]].concat();
        assert_eq!(a.peer.send(&to, Path::Pair, &big, SECOND), Err(SendFault::Refused));
        let results: Vec<_> = (0..6).map(|_| a.peer.send(&to, Path::Pair, &body, SECOND)).collect();
        assert!(results.contains(&Err(SendFault::Unreachable)), "slowed down, not refused for good");
    }

    #[test]
    fn a_call_takes_the_line_after_a_yes() {
        let (a, b) = two("call");
        assert!(matches!(a.peer.open_line(&address(&b), b"not this", SECOND), Err(SendFault::Refused)));
        let mut line = a.peer.open_line(&address(&b), b"ring", SECOND).unwrap();
        line.write_all(b"voice").unwrap();
        let mut theirs = loop {
            if let Some(l) = lock(&b.desk.lines).pop() {
                break l;
            }
            std::thread::yield_now();
        };
        let mut got = [0; 5];
        theirs.read_exact(&mut got).unwrap();
        assert_eq!(&got, b"voice");
    }

    #[test]
    fn faults_say_what_to_do_next() {
        let (a, b) = two("faults");
        let to = address(&b);
        assert_eq!(a.peer.send(&to, Path::Envelope, b"", SECOND), Err(SendFault::Refused));
        assert_eq!(a.peer.send(&to, Path::Envelope, &vec![0; MAX_BODY + 1], SECOND), Err(SendFault::Refused));
        assert_eq!(a.peer.send("nowhere", Path::Envelope, b"x", SECOND), Err(SendFault::Unreachable));
        b.clock.set(NOW + 3 * peer_auth::WINDOW);
        assert_eq!(a.peer.send(&to, Path::Envelope, b"x", SECOND), Err(SendFault::Unreachable), "a clock that is off is tried again");
        b.peer.close();
        assert_eq!(a.peer.send(&to, Path::Envelope, b"x", SECOND), Err(SendFault::Unreachable));
        a.peer.close();
        assert_eq!(a.peer.send(&to, Path::Envelope, b"x", SECOND), Err(SendFault::NotReady));
    }

    #[test]
    fn only_eight_lines_from_outside_are_held() {
        let (a, b) = two("eight");
        let road = a.peer.shared.road.clone();
        let held: Vec<_> = (0..8).map(|_| road.dial(&address(&b), SECOND).unwrap()).collect();
        while lock(&b.peer.shared.inbound).len() < 8 {
            std::thread::yield_now();
        }
        let mut ninth = road.dial(&address(&b), SECOND).unwrap();
        ninth.set_timeout(Some(SECOND)).unwrap();
        assert_eq!(ninth.read(&mut [0; 1]).unwrap(), 0);
        held.iter().for_each(|l| l.close());
    }

    #[test]
    fn a_byte_now_and_then_does_not_keep_a_line() {
        let (mut slow, mut line) = line_pair();
        let sender = std::thread::spawn(move || {
            for byte in b"POST /sol/v1/pair HTTP/1.1".iter().cycle() {
                if slow.write_all(&[*byte]).is_err() {
                    return;
                }
                std::thread::sleep(Duration::from_millis(20));
            }
        });
        let start = Instant::now();
        assert_eq!(read_head(&mut Until::new(&mut line, Duration::from_millis(200))), Ok(None));
        assert!((200..2_000).contains(&start.elapsed().as_millis()), "{:?}", start.elapsed());
        line.close();
        sender.join().unwrap();
    }
}
