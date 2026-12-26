//! The direct path: sealed UDP packets between the two devices, for less delay. The other side
//! learns this device's address, so it can be switched off.

use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, UdpSocket};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::SeqCst};
use std::sync::{mpsc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use zeroize::Zeroizing;

use crate::api::{Fault, Result};
use crate::call::session::nonce;
use crate::crypto;

const PROBE: u8 = 10;
const PROBE_ACK: u8 = 11;
/// Not heard for this long: the voice goes the slow way again.
const HEALTHY: Duration = Duration::from_millis(1500);
/// How often a waiting read looks whether the path was closed.
const LOOK: Duration = Duration::from_millis(50);

#[derive(Default)]
struct Heard {
    peer: Option<SocketAddr>,
    last: Option<Instant>,
    /// The newest counter seen.
    newest: Option<u64>,
}

pub struct DirectPath {
    /// One socket for each kind of address that this device has.
    sockets: Vec<UdpSocket>,
    key: Zeroizing<[u8; 32]>,
    send_way: u32,
    receive_way: u32,
    sent: AtomicU64,
    heard: Mutex<Heard>,
    closed: AtomicBool,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

impl DirectPath {
    /// Opens a socket on a free port.
    pub fn open(key: [u8; 32], caller: bool) -> Result<Self> {
        let mut sockets = Vec::new();
        for any in [IpAddr::V4(Ipv4Addr::UNSPECIFIED), IpAddr::V6(Ipv6Addr::UNSPECIFIED)] {
            if let Ok(s) = UdpSocket::bind((any, 0)) {
                s.set_read_timeout(Some(LOOK))?;
                sockets.push(s);
            }
        }
        if sockets.is_empty() {
            return Err(Fault::Other("No network socket could be opened.".into()));
        }
        let (send_way, receive_way) = if caller { (3, 4) } else { (4, 3) };
        Ok(DirectPath { sockets, key: Zeroizing::new(key), send_way, receive_way, sent: AtomicU64::new(0), heard: Mutex::default(), closed: AtomicBool::new(false) })
    }

    fn socket(&self, v4: bool) -> Option<&UdpSocket> {
        self.sockets.iter().find(|s| s.local_addr().is_ok_and(|a| a.is_ipv4() == v4))
    }

    fn port(&self, v4: bool) -> Option<u16> {
        self.socket(v4)?.local_addr().ok().map(|a| a.port())
    }

    /// Where this device may be reached, to be sent over the call's line. This is the address the
    /// system would use to reach the internet, one of each kind; asking sends nothing.
    pub fn addresses(&self) -> Vec<SocketAddr> {
        let mut out: Vec<SocketAddr> = [("0.0.0.0:0", "192.0.2.1:9"), ("[::]:0", "[2001:db8::1]:9")]
            .iter()
            .filter_map(|(here, there)| {
                let s = UdpSocket::bind(here).ok()?;
                s.connect(there).ok()?;
                let ip = s.local_addr().ok()?.ip();
                (usable(ip)).then_some(SocketAddr::new(ip, self.port(ip.is_ipv4())?))
            })
            .collect();
        // Tests run on one computer without a network.
        if cfg!(test) {
            out.extend(self.port(true).map(|p| SocketAddr::from((Ipv4Addr::LOCALHOST, p))));
        }
        out
    }

    /// Tries them all for `ms`; true when one answered. Slow.
    pub fn punch(&self, theirs: &[SocketAddr], ms: u32) -> bool {
        let end = Instant::now() + Duration::from_millis(ms.into());
        while !self.closed.load(SeqCst) && lock(&self.heard).peer.is_none() && Instant::now() < end {
            theirs.iter().for_each(|a| self.send_to(*a, PROBE, &[]));
            std::thread::sleep(Duration::from_millis(100));
        }
        lock(&self.heard).peer.is_some()
    }

    /// False while there is no path.
    pub fn send(&self, kind: u8, body: &[u8]) -> bool {
        let peer = lock(&self.heard).peer;
        match peer {
            Some(to) if !self.closed.load(SeqCst) => {
                self.send_to(to, kind, body);
                true
            }
            _ => false,
        }
    }

    fn send_to(&self, to: SocketAddr, kind: u8, body: &[u8]) {
        let Some(socket) = self.socket(to.is_ipv4()) else { return };
        let n = self.sent.fetch_add(1, SeqCst);
        let mut plain = vec![kind];
        plain.extend_from_slice(body);
        let mut bytes = n.to_be_bytes().to_vec();
        bytes.extend(crypto::seal_counted(&self.key, nonce(self.send_way, n), &plain));
        let _ = socket.send_to(&bytes, to);
    }

    /// Takes one datagram: kind and body if it is sealed with our key and newer than all before.
    fn open_datagram(&self, bytes: &[u8], from: SocketAddr) -> Option<(u8, Vec<u8>)> {
        // 8 of counter, at least 1 of kind and 16 of tag.
        if bytes.len() < 25 {
            return None;
        }
        let n = u64::from_be_bytes(bytes[..8].try_into().ok()?);
        if lock(&self.heard).newest.is_some_and(|newest| n <= newest) {
            return None;
        }
        let plain = crypto::open_counted(&self.key, nonce(self.receive_way, n), &bytes[8..]).ok()?;
        let (&kind, body) = plain.split_first()?;
        let mut h = lock(&self.heard);
        h.newest = Some(n);
        h.last = Some(Instant::now());
        // The first address heard from stays the peer.
        h.peer.get_or_insert(from);
        Some((kind, body.to_vec()))
    }

    /// Gives every good packet to `on_packet` until `close`.
    pub fn receive(&self, on_packet: &mut dyn FnMut(u8, &[u8])) {
        let (tx, rx) = mpsc::channel::<(Vec<u8>, SocketAddr)>();
        std::thread::scope(|scope| {
            for socket in &self.sockets {
                let tx = tx.clone();
                scope.spawn(move || {
                    let mut buf = [0u8; 2048];
                    while !self.closed.load(SeqCst) {
                        match socket.recv_from(&mut buf) {
                            Ok((n, from)) => {
                                if tx.send((buf[..n].to_vec(), from)).is_err() {
                                    return;
                                }
                            }
                            // Nothing yet, or an earlier packet of ours was turned away.
                            Err(_) => std::thread::sleep(Duration::from_millis(1)),
                        }
                    }
                });
            }
            drop(tx);
            for (bytes, from) in rx {
                match self.open_datagram(&bytes, from) {
                    // The answer goes back the way the probe came.
                    Some((PROBE, _)) => self.send_to(from, PROBE_ACK, &[]),
                    Some((PROBE_ACK, _)) | None => {}
                    Some((kind, body)) => on_packet(kind, &body),
                }
            }
        });
    }

    /// Something came within the last 1.5 seconds.
    pub fn healthy(&self) -> bool {
        !self.closed.load(SeqCst) && lock(&self.heard).last.is_some_and(|t| t.elapsed() < HEALTHY)
    }

    pub fn close(&self) {
        self.closed.store(true, SeqCst);
    }
}

fn usable(ip: IpAddr) -> bool {
    let local = match ip {
        IpAddr::V4(a) => a.is_link_local() || a.is_broadcast(),
        IpAddr::V6(a) => a.segments()[0] & 0xffc0 == 0xfe80,
    };
    !local && !ip.is_loopback() && !ip.is_unspecified() && !ip.is_multicast()
}

/// "address port" lines; reading takes at most 16 and no names.
pub fn encode(addresses: &[SocketAddr]) -> Vec<u8> {
    addresses.iter().map(|a| format!("{} {}", a.ip(), a.port())).collect::<Vec<_>>().join("\n").into_bytes()
}

pub fn decode(body: &[u8]) -> Vec<SocketAddr> {
    String::from_utf8_lossy(body)
        .lines()
        .filter_map(|line| {
            let (host, port) = line.split_once(' ')?;
            // Parsing never asks a name server.
            Some(SocketAddr::new(host.parse().ok()?, port.parse().ok()?))
        })
        .take(16)
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    const KEY: [u8; 32] = [3; 32];

    type Got = Arc<Mutex<Vec<(u8, Vec<u8>)>>>;

    fn listening(key: [u8; 32], caller: bool) -> (Arc<DirectPath>, Got) {
        let path = Arc::new(DirectPath::open(key, caller).unwrap());
        let got = Got::default();
        let (p, g) = (path.clone(), got.clone());
        std::thread::spawn(move || p.receive(&mut |k, b| lock(&g).push((k, b.to_vec()))));
        (path, got)
    }

    fn here(p: &DirectPath) -> SocketAddr {
        SocketAddr::from((Ipv4Addr::LOCALHOST, p.port(true).unwrap()))
    }

    fn settle(mut done: impl FnMut() -> bool) {
        for _ in 0..400 {
            if done() {
                return;
            }
            std::thread::sleep(Duration::from_millis(5));
        }
        panic!("nothing arrived");
    }

    #[test]
    fn both_ends_find_each_other_and_audio_goes_straight() {
        let (a, heard_a) = listening(KEY, true);
        let (b, heard_b) = listening(KEY, false);
        assert!(!a.send(1, b"early") && !a.healthy());
        std::thread::scope(|s| {
            s.spawn(|| a.punch(&[here(&b)], 3000));
            s.spawn(|| b.punch(&[here(&a)], 3000));
        });
        assert!(a.healthy() && b.healthy());
        assert!(a.send(1, &[1, 2, 3]) && b.send(1, &[9, 8]));
        settle(|| !lock(&heard_a).is_empty() && !lock(&heard_b).is_empty());
        assert_eq!(*lock(&heard_b), [(1, vec![1, 2, 3])]);
        assert_eq!(*lock(&heard_a), [(1, vec![9, 8])]);
        a.close();
        b.close();
        assert!(!a.healthy() && !a.send(1, b"late"));
    }

    #[test]
    fn forged_reflected_and_replayed_datagrams_are_dropped() {
        let (b, heard) = listening(KEY, false);
        let (stranger, _) = listening([7; 32], true);
        assert!(!stranger.punch(&[here(&b)], 250));
        assert_eq!(lock(&b.heard).peer, None);

        let from = here(&b);
        let datagram = |key: [u8; 32], way: u32, n: u64| {
            let mut d = n.to_be_bytes().to_vec();
            d.extend(crypto::seal_counted(&key, nonce(way, n), &[1, 42]));
            d
        };
        let good = datagram(KEY, 3, 5);
        assert_eq!(b.open_datagram(&good, from), Some((1, vec![42])));
        assert_eq!(b.open_datagram(&good, from), None, "sent again");
        assert_eq!(b.open_datagram(&datagram(KEY, 3, 4), from), None, "older");
        assert_eq!(b.open_datagram(&datagram(KEY, 4, 9), from), None, "our own, turned round");
        assert_eq!(b.open_datagram(&good[..24], from), None);
        let mut bent = datagram(KEY, 3, 9);
        *bent.last_mut().unwrap() ^= 1;
        assert_eq!(b.open_datagram(&bent, from), None);
        // The peer stays the first one heard from.
        let other = SocketAddr::from((Ipv4Addr::LOCALHOST, 9));
        assert!(b.open_datagram(&datagram(KEY, 3, 10), other).is_some());
        assert_eq!(lock(&b.heard).peer, Some(from));
        assert!(lock(&heard).is_empty());
        b.close();
        stranger.close();
    }

    #[test]
    fn addresses_travel_as_literals_only() {
        let sent: Vec<SocketAddr> = ["[2401:4900:cb50:d2c9::12]:40001", "127.0.0.1:5"].map(|a| a.parse().unwrap()).to_vec();
        assert_eq!(decode(&encode(&sent)), sent);
        assert!(decode(b"example.com 443\nabc 1\n1.2.3 4\nnot an address\n1.2.3.4 99999").is_empty());
        assert_eq!(decode("1.2.3.4 5\n".repeat(40).as_bytes()).len(), 16);
    }

    #[test]
    fn local_only_addresses_are_never_offered() {
        for ip in ["127.0.0.1", "0.0.0.0", "169.254.1.1", "fe80::1", "::1", "ff02::1", "224.0.0.1"] {
            assert!(!usable(ip.parse().unwrap()), "{ip}");
        }
        assert!(usable("192.168.1.4".parse().unwrap()) && usable("2001:db8::1".parse().unwrap()));
    }
}
