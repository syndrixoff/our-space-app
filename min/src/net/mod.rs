//! Requests between the two devices over any two-way line of bytes. `tor` makes such lines without
//! telling anyone who talks to whom; it is a [`Road`].

pub mod http;
pub mod journal;
#[cfg(test)]
pub mod memory;
pub mod peer_auth;
pub mod tor;

use std::time::Duration;

use crate::api::{Line, LinkState, Result};

/// Makes lines to other devices and takes theirs. `http::Peer` turns one into a `Transport`.
pub trait Road: Send + Sync {
    fn state(&self) -> LinkState;
    fn leaves_device(&self) -> bool;
    fn address(&self) -> Option<String>;
    /// Starts it, again after a `close` too. The address belongs to `seed` alone. `on_line` gets every
    /// line from outside, each on a thread of its own.
    fn open(&self, seed: &[u8; 32], on_line: Box<dyn Fn(Box<dyn Line>) + Send + Sync>) -> Result<()>;
    /// A new line to another device's address. Slow.
    fn dial(&self, address: &str, timeout: Duration) -> std::io::Result<Box<dyn Line>>;
    /// See `Transport::fetch`.
    fn fetch(&self, host: &str, path: &str, body: Option<&[u8]>, max: usize) -> Result<(u16, Vec<u8>)>;
    /// See `Transport::piece`.
    fn piece(&self, _host: &str, _path: &str, _from: usize, _len: usize) -> Result<crate::api::Piece> {
        Err(crate::api::Fault::Missing("Downloads need the network part."))
    }
    fn new_way(&self);
    fn close(&self);
}
