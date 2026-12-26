//! The real [`Road`]: every line goes through the Tor network, built into Sol (Arti, in Rust).
//!
//! Each device is an onion service, so neither side learns where the other is, and nobody between
//! them learns that they talk. The key of the address comes from the vault's own seed and is never
//! written to disk. No port is opened on the device or the home network.

use std::collections::HashMap;
use std::io::{self, Read, Write};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, MutexGuard, OnceLock};
use std::time::Duration;

use arti_client::config::onion_service::OnionServiceConfigBuilder;
use arti_client::config::TorClientConfigBuilder;
use arti_client::{IsolationToken, StreamPrefs, TorClient};
use futures::{AsyncReadExt, AsyncWriteExt, StreamExt};
use safelog::DisplayRedacted;
use tokio::runtime::Runtime;
use tokio::sync::watch;
use tor_cell::relaycell::msg::{Connected, End};
use tor_hscrypto::pk::{HsId, HsIdKey, HsIdKeypair};
use tor_llcrypto::pk::ed25519;
use tor_proto::client::stream::{DataReader, DataStream, DataWriter};
use tor_rtcompat::tokio::TokioRustlsRuntime;

use crate::api::{Fault, Line, LinkState, Piece, Result};
use crate::crypto;
use crate::net::Road;

type Client = Arc<TorClient<TokioRustlsRuntime>>;
type OnLine = Arc<dyn Fn(Box<dyn Line>) + Send + Sync>;

/// The only port of the onion service.
const PORT: u16 = 80;
/// Lines from outside being set up at the same time; `http` has its own, lower limit for used ones.
const AT_ONCE: usize = 32;
/// Once connected, how long to wait for our own address to be known before saying "ready" anyway.
const PUBLISH_WAIT: Duration = Duration::from_secs(60);
const LOOK_EVERY: Duration = Duration::from_millis(500);
/// Between two tries to start, when Tor could not even begin.
const START_AGAIN: Duration = Duration::from_secs(10);
const WEB_WAIT: Duration = Duration::from_secs(40);

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

/// The ciphers of the TLS around it all. They are not made for quantum computers, and need not be: the
/// messages inside are sealed by `chat::ratchet`, which is. The other choice brings a C library.
#[allow(deprecated)]
fn tls() -> rustls::crypto::CryptoProvider {
    rustls::crypto::ring::default_provider()
}

/// The threads Tor runs on. They live as long as the app, so that a line may be used at any time.
fn threads() -> &'static Runtime {
    static THREADS: OnceLock<Runtime> = OnceLock::new();
    THREADS.get_or_init(|| {
        // An error means that someone chose one before us, which is as good.
        let _ = tls().install_default();
        tokio::runtime::Builder::new_multi_thread().worker_threads(2).thread_name("sol-net").enable_all().build().expect("the system gives threads")
    })
}

/// The address key of a device, always the same for the same seed.
fn address_key(seed: &[u8; 32]) -> HsIdKeypair {
    let own = crypto::derive(seed, b"", "sol-onion-v1");
    HsIdKeypair::from(ed25519::ExpandedKeypair::from(&ed25519::Keypair::from_bytes(&own)))
}

fn address_of(key: &HsIdKeypair) -> String {
    HsId::from(HsIdKey::from(key)).display_unredacted().to_string()
}

/// One time that the road is open, from `open` to `close`.
struct Run {
    address: String,
    state: Mutex<LinkState>,
    client: Mutex<Option<Client>>,
    /// Becomes true at the end: every line and task of this run then stops.
    over: watch::Sender<bool>,
    /// Requests to one website share a way through the network, and different ones never do.
    ways: Mutex<HashMap<String, IsolationToken>>,
}

/// Connects this device to Tor. Keeps Tor's own notes (which relays it uses) in `folder`.
pub struct TorRoad {
    folder: PathBuf,
    run: Mutex<Option<Arc<Run>>>,
}

impl TorRoad {
    pub fn new(folder: PathBuf) -> Self {
        TorRoad { folder, run: Mutex::default() }
    }

    fn running(&self) -> Option<Arc<Run>> {
        lock(&self.run).clone()
    }

    fn client(&self) -> Option<(Arc<Run>, Client)> {
        let run = self.running()?;
        let client = lock(&run.client).clone()?;
        Some((run, client))
    }
}

/// Starts Tor and the onion service, and keeps `run.state` right until the run is over.
async fn keep(run: Arc<Run>, folder: PathBuf, key: [u8; 32], on_line: OnLine) {
    let mut over = run.over.subscribe();
    let work = async {
        loop {
            match live(&run, &folder, &key, &on_line).await {
                Ok(never) => match never {},
                // Another start may work: the lock of a run before this one may only now be free.
                Err(_) => {
                    *lock(&run.client) = None;
                    *lock(&run.state) = LinkState::Starting(0);
                    tokio::time::sleep(START_AGAIN).await;
                }
            }
        }
    };
    tokio::select! {
        _ = over.wait_for(|o| *o) => {}
        () = work => {}
    }
    *lock(&run.client) = None;
    *lock(&run.state) = LinkState::Off;
}

/// Goes on until something breaks for good.
async fn live(run: &Arc<Run>, folder: &std::path::Path, seed: &[u8; 32], on_line: &OnLine) -> std::result::Result<std::convert::Infallible, Box<dyn std::error::Error + Send + Sync>> {
    let mut config = TorClientConfigBuilder::from_directories(folder.join("state"), folder.join("cache"));
    // On phones and shared disks the folders above Sol's own may belong to others. What is kept here
    // is no secret, and Sol's folder is closed to other users as far as the system allows it.
    config.storage().permissions().dangerously_trust_everyone();
    // No key on the disk: they are made from the vault's seed, or anew at each start.
    config.storage().keystore().primary().kind(tor_config::ExplicitOrAuto::Explicit(tor_keymgr::config::ArtiKeystoreKind::Ephemeral));
    let client = TorClient::with_runtime(TokioRustlsRuntime::current()?)
        .config(config.build()?)
        .local_resource_timeout(Duration::from_secs(5))
        .create_unbootstrapped_async()
        .await?;
    *lock(&run.client) = Some(client.clone());

    let progress = async {
        loop {
            let done = (client.bootstrap_status().as_frac() * 90.0).clamp(0.0, 90.0) as u8;
            *lock(&run.state) = LinkState::Starting(done);
            tokio::time::sleep(LOOK_EVERY).await;
        }
    };
    tokio::select! {
        done = client.bootstrap() => done?,
        never = progress => never,
    }

    let service = OnionServiceConfigBuilder::default().nickname("sol".parse()?).build()?;
    let (service, asked) = client.launch_onion_service_with_hsid(service, address_key(seed))?.ok_or("the service is switched off")?;
    let places = Arc::new(tokio::sync::Semaphore::new(AT_ONCE));
    let mut streams = Box::pin(tor_hsservice::handle_rend_requests(asked));
    let began = tokio::time::Instant::now();
    let mut known = false;
    let mut tick = tokio::time::interval(LOOK_EVERY);
    loop {
        tokio::select! {
            _ = tick.tick() => {
                known = known || began.elapsed() > PUBLISH_WAIT || service.status().state().is_fully_reachable();
                *lock(&run.state) = match client.bootstrap_status().ready_for_traffic() {
                    true if known => LinkState::Ready,
                    true => LinkState::Starting(95),
                    false => LinkState::Starting(50),
                };
            }
            next = streams.next() => {
                let request = next.ok_or("the service ended")?;
                let Ok(place) = places.clone().try_acquire_owned() else {
                    let _ = request.shutdown_circuit();
                    continue;
                };
                let (over, on_line) = (run.over.subscribe(), on_line.clone());
                tokio::spawn(async move {
                    let wanted = matches!(request.request(), tor_proto::stream::IncomingStreamRequest::Begin(b) if b.port().get() == PORT);
                    if !wanted {
                        let _ = request.reject(End::new_misc()).await;
                        return;
                    }
                    if let Ok(stream) = request.accept(Connected::new_empty()).await {
                        let line = TorLine::new(stream, over);
                        // The reader of a line waits for it, so it gets a thread of its own.
                        let _ = std::thread::Builder::new().name("sol-line".into()).spawn(move || {
                            on_line(Box::new(line));
                            drop(place);
                        });
                    }
                });
            }
        }
    }
}

const NO_WEB: &str = "The website could not be reached.";

impl TorRoad {
    /// A line to a website, on a way of its own for each site.
    fn web_line(&self, host: &str) -> Result<Box<dyn Line>> {
        let failed = || Fault::Other(NO_WEB.into());
        let (run, client) = self.client().ok_or(Fault::Other("Sol is not connected yet.".into()))?;
        let mut prefs = StreamPrefs::new();
        prefs.set_isolation(*lock(&run.ways).entry(host.into()).or_insert_with(IsolationToken::new));
        let connect = async { tokio::time::timeout(WEB_WAIT, client.connect_with_prefs((host, 443), &prefs)).await };
        let stream = threads().block_on(connect).map_err(|_| failed())?.map_err(|_| failed())?;
        let line = TorLine::new(stream, run.over.subscribe());
        line.set_timeout(Some(WEB_WAIT)).map_err(|_| failed())?;
        Ok(Box::new(line))
    }
}

impl Road for TorRoad {
    fn state(&self) -> LinkState {
        self.running().map_or(LinkState::Off, |r| *lock(&r.state))
    }
    fn leaves_device(&self) -> bool {
        true
    }
    fn address(&self) -> Option<String> {
        self.running().map(|r| r.address.clone())
    }

    fn open(&self, seed: &[u8; 32], on_line: Box<dyn Fn(Box<dyn Line>) + Send + Sync>) -> Result<()> {
        self.close();
        let run = Arc::new(Run {
            address: address_of(&address_key(seed)),
            state: Mutex::new(LinkState::Starting(0)),
            client: Mutex::default(),
            over: watch::Sender::new(false),
            ways: Mutex::default(),
        });
        *lock(&self.run) = Some(run.clone());
        threads().spawn(keep(run, self.folder.clone(), *seed, Arc::from(on_line)));
        Ok(())
    }

    fn dial(&self, address: &str, timeout: Duration) -> io::Result<Box<dyn Line>> {
        let (run, client) = self.client().ok_or(io::ErrorKind::NotConnected)?;
        let mut over = run.over.subscribe();
        let stream = threads().block_on(async {
            tokio::select! {
                _ = over.wait_for(|o| *o) => Err(io::ErrorKind::NotConnected.into()),
                got = tokio::time::timeout(timeout, client.connect((address, PORT))) => match got {
                    Ok(Ok(stream)) => Ok(stream),
                    Ok(Err(_)) => Err(io::Error::from(io::ErrorKind::ConnectionRefused)),
                    Err(_) => Err(io::ErrorKind::TimedOut.into()),
                },
            }
        })?;
        Ok(Box::new(TorLine::new(stream, over)))
    }

    fn fetch(&self, host: &str, path: &str, body: Option<&[u8]>, max: usize) -> Result<(u16, Vec<u8>)> {
        let line = self.web_line(host)?;
        web::ask(line, host, path, body, max).map_err(|_| Fault::Other(NO_WEB.into()))
    }

    fn piece(&self, host: &str, path: &str, from: usize, len: usize) -> Result<Piece> {
        let line = self.web_line(host)?;
        web::piece(line, host, path, from, len).map_err(|_| Fault::Other(NO_WEB.into()))
    }

    fn new_way(&self) {
        if let Some(run) = self.running() {
            lock(&run.ways).clear();
        }
    }

    fn close(&self) {
        if let Some(run) = lock(&self.run).take() {
            run.over.send_replace(true);
            *lock(&run.client) = None;
            *lock(&run.state) = LinkState::Off;
        }
    }
}

impl Drop for TorRoad {
    fn drop(&mut self) {
        self.close();
    }
}

/// What the handles on one line share.
struct Ends {
    reader: tokio::sync::Mutex<DataReader>,
    writer: tokio::sync::Mutex<DataWriter>,
    timeout: Mutex<Option<Duration>>,
    /// Becomes true when any handle closes the line.
    closed: watch::Sender<bool>,
}

/// One line through Tor, used from ordinary threads.
struct TorLine {
    ends: Arc<Ends>,
    /// The end of the run it belongs to.
    over: watch::Receiver<bool>,
}

impl TorLine {
    fn new(stream: DataStream, over: watch::Receiver<bool>) -> Self {
        let (reader, writer) = stream.split();
        let ends = Ends {
            reader: tokio::sync::Mutex::new(reader),
            writer: tokio::sync::Mutex::new(writer),
            timeout: Mutex::default(),
            closed: watch::Sender::new(false),
        };
        TorLine { ends: Arc::new(ends), over }
    }

    /// Does `work` until it is done, the line is closed (`ended`) or, with `limit`, time is up.
    fn wait<T>(&self, limit: Option<Duration>, ended: io::Result<T>, work: impl std::future::Future<Output = io::Result<T>>) -> io::Result<T> {
        let (mut closed, mut over) = (self.ends.closed.subscribe(), self.over.clone());
        let late = async {
            match limit {
                Some(t) => tokio::time::sleep(t).await,
                None => std::future::pending().await,
            }
        };
        threads().block_on(async {
            tokio::select! {
                biased;
                _ = closed.wait_for(|c| *c) => ended,
                _ = over.wait_for(|o| *o) => ended,
                done = work => done,
                () = late => Err(io::ErrorKind::TimedOut.into()),
            }
        })
    }
}

impl Read for TorLine {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let limit = *lock(&self.ends.timeout);
        let ends = self.ends.clone();
        self.wait(limit, Ok(0), async move { ends.reader.lock().await.read(buf).await })
    }
}

impl Write for TorLine {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        let ends = self.ends.clone();
        // A write only waits when the other side takes nothing for a long time.
        self.wait(Some(WRITE_WAIT), Err(io::ErrorKind::BrokenPipe.into()), async move { ends.writer.lock().await.write(buf).await })
    }
    fn flush(&mut self) -> io::Result<()> {
        let ends = self.ends.clone();
        self.wait(Some(WRITE_WAIT), Err(io::ErrorKind::BrokenPipe.into()), async move { ends.writer.lock().await.flush().await })
    }
}

const WRITE_WAIT: Duration = Duration::from_secs(90);

impl Line for TorLine {
    fn set_timeout(&self, t: Option<Duration>) -> io::Result<()> {
        *lock(&self.ends.timeout) = t;
        Ok(())
    }
    fn split(&self) -> io::Result<Box<dyn Line>> {
        Ok(Box::new(TorLine { ends: self.ends.clone(), over: self.over.clone() }))
    }
    fn close(&self) {
        if self.ends.closed.send_replace(true) {
            return;
        }
        // Tells the other side, so that its reads end too.
        let ends = self.ends.clone();
        threads().spawn(async move {
            let _ = tokio::time::timeout(Duration::from_secs(10), async { ends.writer.lock().await.close().await }).await;
        });
    }
}

/// HTTPS to websites, over a line that is already there.
mod web {
    use std::io::{self, Read, Write};
    use std::sync::{Arc, OnceLock};

    use rustls::pki_types::ServerName;
    use rustls::{ClientConfig, ClientConnection, RootCertStore, StreamOwned};

    use crate::api::{Line, Piece};

    /// Largest head of an answer.
    const MAX_HEAD: usize = 32 * 1024;

    fn config() -> Arc<ClientConfig> {
        static CONFIG: OnceLock<Arc<ClientConfig>> = OnceLock::new();
        CONFIG
            .get_or_init(|| {
                let roots = RootCertStore { roots: webpki_roots::TLS_SERVER_ROOTS.to_vec() };
                let provider = Arc::new(super::tls());
                let versions = ClientConfig::builder_with_provider(provider).with_safe_default_protocol_versions().expect("the provider has TLS 1.2 and 1.3");
                Arc::new(versions.with_root_certificates(roots).with_no_client_auth())
            })
            .clone()
    }

    fn bad() -> io::Error {
        io::ErrorKind::InvalidData.into()
    }

    /// One request and its answer; the line is closed after it.
    pub fn ask(line: Box<dyn Line>, host: &str, path: &str, body: Option<&[u8]>, max: usize) -> io::Result<(u16, Vec<u8>)> {
        request(line, host, path, body, "", max).map(|p| (p.status, p.body))
    }

    /// A part of a file, or where it is now.
    pub fn piece(line: Box<dyn Line>, host: &str, path: &str, from: usize, len: usize) -> io::Result<Piece> {
        let range = format!("Range: bytes={from}-{}\r\n", from + len.max(1) - 1);
        // The page that comes with "moved" may be longer than a small part.
        request(line, host, path, None, &range, len.max(64 * 1024))
    }

    fn request(line: Box<dyn Line>, host: &str, path: &str, body: Option<&[u8]>, extra: &str, max: usize) -> io::Result<Piece> {
        let plain = |s: &str| s.bytes().all(|b| (0x21..0x7f).contains(&b));
        if !plain(host) || !plain(path) || !path.starts_with('/') {
            return Err(io::ErrorKind::InvalidInput.into());
        }
        let ending = line.split()?;
        let name = ServerName::try_from(host.to_string()).map_err(|_| bad())?;
        let tls = ClientConnection::new(config(), name).map_err(io::Error::other)?;
        let mut stream = StreamOwned::new(tls, line);
        let mut head = format!("{} {path} HTTP/1.1\r\nHost: {host}\r\nUser-Agent: Sol/{}\r\nAccept: */*\r\nConnection: close\r\n{extra}", if body.is_some() { "POST" } else { "GET" }, env!("CARGO_PKG_VERSION"));
        if let Some(body) = body {
            head += &format!("Content-Type: application/json\r\nContent-Length: {}\r\n", body.len());
        }
        let mut out = (head + "\r\n").into_bytes();
        out.extend(body.unwrap_or_default());
        let answer = stream.write_all(&out).and_then(|()| stream.flush()).and_then(|()| answer(&mut stream, max));
        ending.close();
        answer
    }

    /// The status and at most `max` bytes of the body, sized or in chunks.
    pub(super) fn answer(from: &mut dyn Read, max: usize) -> io::Result<Piece> {
        let mut head = vec![];
        let mut byte = [0];
        while !head.ends_with(b"\r\n\r\n") {
            from.read_exact(&mut byte)?;
            head.push(byte[0]);
            if head.len() > MAX_HEAD {
                return Err(bad());
            }
        }
        let head = String::from_utf8_lossy(&head).into_owned();
        let mut lines = head.split("\r\n");
        let first = lines.next().filter(|l| l.starts_with("HTTP/1.")).ok_or_else(bad)?;
        let status = first.split(' ').nth(1).and_then(|s| s.parse().ok()).ok_or_else(bad)?;
        let header = |name: &str| lines.clone().filter_map(|l| l.split_once(':')).find(|(n, _)| n.eq_ignore_ascii_case(name)).map(|(_, v)| v.trim().to_ascii_lowercase());
        let moved = lines.clone().filter_map(|l| l.split_once(':')).find(|(n, _)| n.eq_ignore_ascii_case("location")).map(|(_, v)| v.trim().to_string());
        let mut body = vec![];
        if header("transfer-encoding").is_some_and(|v| v.contains("chunked")) {
            loop {
                let mut line = vec![];
                while !line.ends_with(b"\r\n") {
                    from.read_exact(&mut byte)?;
                    line.push(byte[0]);
                    if line.len() > 256 {
                        return Err(bad());
                    }
                }
                let size = std::str::from_utf8(&line).ok().and_then(|l| usize::from_str_radix(l.split(';').next()?.trim(), 16).ok()).ok_or_else(bad)?;
                if size == 0 {
                    return Ok(Piece { status, moved, body });
                }
                if size > max - body.len() {
                    return Err(bad());
                }
                let at = body.len();
                body.resize(at + size, 0);
                from.read_exact(&mut body[at..])?;
                from.read_exact(&mut [0; 2])?;
            }
        }
        match header("content-length") {
            Some(size) => {
                let size: usize = size.parse().map_err(|_| bad())?;
                if size > max {
                    return Err(bad());
                }
                body.resize(size, 0);
                from.read_exact(&mut body)?;
            }
            None => {
                from.take(max as u64 + 1).read_to_end(&mut body)?;
                if body.len() > max {
                    return Err(bad());
                }
            }
        }
        Ok(Piece { status, moved, body })
    }
}

#[cfg(test)]
mod tests {
    use std::time::Instant;

    use super::*;

    #[test]
    fn the_address_depends_only_on_the_seed() {
        let (a, b) = (address_of(&address_key(&[1; 32])), address_of(&address_key(&[2; 32])));
        assert_eq!(a, address_of(&address_key(&[1; 32])));
        assert_ne!(a, b);
        assert!(a.ends_with(".onion") && a.len() == 62 && a[..56].bytes().all(|c| matches!(c, b'a'..=b'z' | b'2'..=b'7')), "{a}");
    }

    #[test]
    fn a_road_that_is_not_open_says_so() {
        let dir = crate::files::test_folder("tor-off");
        let road = TorRoad::new(dir.join("tor"));
        assert_eq!((road.state(), road.address()), (LinkState::Off, None));
        assert!(road.dial(&("a".repeat(56) + ".onion"), Duration::ZERO).is_err());
        assert!(road.fetch("example.com", "/", None, 10).is_err());
        assert!(road.leaves_device());
        road.close();
        assert!(!dir.join("tor").exists());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn answers_of_websites_are_read_in_every_form() {
        let read = |text: &str, max| web::answer(&mut text.as_bytes(), max).ok().map(|p| (p.status, p.body));
        let yes = Some((200, b"hello".to_vec()));
        assert_eq!(read("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello", 5), yes);
        assert_eq!(read("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nhe\r\n3;x=1\r\nllo\r\n0\r\n\r\n", 5), yes);
        assert_eq!(read("HTTP/1.0 200 OK\r\n\r\nhello", 5), yes);
        assert_eq!(read("HTTP/1.1 404 No\r\ncontent-length: 0\r\n\r\n", 5), Some((404, vec![])));
        for bad in [
            "",
            "nonsense\r\n\r\n",
            "HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhell",
            "HTTP/1.1 200 OK\r\nContent-Length: 6\r\n\r\nhello!",
            "HTTP/1.1 200 OK\r\n\r\nhello!",
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n6\r\nhello!\r\n0\r\n\r\n",
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nffffffffffffffff\r\nx",
        ] {
            assert_eq!(read(bad, 5), None, "{bad:?}");
        }
    }

    /// Needs the internet and takes a minute or two:
    /// `cargo test --release two_roads_meet_over_the_real_tor -- --ignored --nocapture`
    #[test]
    #[ignore = "uses the real Tor network"]
    fn two_roads_meet_over_the_real_tor() {
        let dir = crate::files::test_folder("tor-live");
        let start = Instant::now();
        let road = |name: &str, seed: u8| {
            let road = TorRoad::new(dir.join(name));
            road.open(
                &[seed; 32],
                Box::new(|mut line| {
                    let mut got = [0; 5];
                    while line.read_exact(&mut got).is_ok() {
                        line.write_all(&got).and_then(|()| line.flush()).unwrap();
                    }
                }),
            )
            .unwrap();
            road
        };
        // Seeds nobody else uses; the addresses are thrown away.
        let seeds = crypto::random::<2>();
        let (a, b) = (road("a", seeds[0]), road("b", seeds[1].wrapping_add(1)));
        let until = |what: &str, done: &dyn Fn() -> bool| {
            while !done() {
                assert!(start.elapsed() < Duration::from_secs(300), "never: {what}");
                std::thread::sleep(Duration::from_millis(500));
            }
            eprintln!("{what}: {:.1} s", start.elapsed().as_secs_f32());
        };
        until("both ready", &|| a.state() == LinkState::Ready && b.state() == LinkState::Ready);
        let to = b.address().unwrap();
        let line = std::cell::RefCell::new(None);
        until("connected", &|| {
            *line.borrow_mut() = a.dial(&to, Duration::from_secs(60)).ok();
            line.borrow().is_some()
        });
        let mut line = line.into_inner().unwrap();
        line.set_timeout(Some(Duration::from_secs(30))).unwrap();
        for _ in 0..3 {
            let round = Instant::now();
            line.write_all(b"hello").and_then(|()| line.flush()).unwrap();
            let mut got = [0; 5];
            line.read_exact(&mut got).unwrap();
            assert_eq!(&got, b"hello");
            eprintln!("round trip {} ms", round.elapsed().as_millis());
        }
        line.set_timeout(Some(Duration::from_millis(100))).unwrap();
        assert_eq!(line.read(&mut [0; 5]).unwrap_err().kind(), io::ErrorKind::TimedOut);
        let (status, page) = a.fetch("check.torproject.org", "/api/ip", None, 10_000).unwrap();
        assert!(status == 200 && String::from_utf8_lossy(&page).contains(r#""IsTor":true"#));
        b.close();
        assert_eq!(b.state(), LinkState::Off);
        assert_eq!(line.read(&mut [0; 5]).unwrap_or(0), 0);
        drop((a, b));
        std::fs::remove_dir_all(dir).unwrap();
    }
}
