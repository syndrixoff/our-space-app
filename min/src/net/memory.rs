//! A [`Road`] inside this process, to test real requests between two peers without a network.

use std::collections::HashMap;
use std::io;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

use crate::api::fakes::line_pair;
use crate::api::{Fault, Line, LinkState, Result};
use crate::net::Road;

type Door = Arc<dyn Fn(Box<dyn Line>) + Send + Sync>;
type Doors = Arc<Mutex<HashMap<String, Door>>>;

struct MemoryRoad {
    address: String,
    doors: Doors,
}

impl MemoryRoad {
    fn doors(&self) -> MutexGuard<'_, HashMap<String, Door>> {
        self.doors.lock().unwrap_or_else(|e| e.into_inner())
    }
}

impl Road for MemoryRoad {
    fn state(&self) -> LinkState {
        if self.doors().contains_key(&self.address) { LinkState::Ready } else { LinkState::Off }
    }
    fn leaves_device(&self) -> bool {
        false
    }
    fn address(&self) -> Option<String> {
        Some(self.address.clone())
    }
    fn open(&self, _: &[u8; 32], on_line: Box<dyn Fn(Box<dyn Line>) + Send + Sync>) -> Result<()> {
        self.doors().insert(self.address.clone(), Arc::from(on_line));
        Ok(())
    }
    fn dial(&self, address: &str, _: Duration) -> io::Result<Box<dyn Line>> {
        let door = self.doors().get(address).cloned().ok_or(io::ErrorKind::ConnectionRefused)?;
        let (mine, theirs) = line_pair();
        std::thread::spawn(move || door(Box::new(theirs)));
        Ok(Box::new(mine))
    }
    fn fetch(&self, _: &str, _: &str, _: Option<&[u8]>, _: usize) -> Result<(u16, Vec<u8>)> {
        Err(Fault::Missing("The internet needs a network part that is still to come."))
    }
    fn new_way(&self) {}
    fn close(&self) {
        self.doors().remove(&self.address);
    }
}

/// Two that reach each other through `api::fakes::line_pair`.
pub fn roads() -> (Arc<dyn Road>, Arc<dyn Road>) {
    let doors = Doors::default();
    let one = |c: &str| Arc::new(MemoryRoad { address: c.repeat(56) + ".onion", doors: doors.clone() });
    (one("a"), one("b"))
}

#[cfg(test)]
mod tests {
    use std::io::{Read, Write};

    use super::*;

    #[test]
    fn a_dialled_line_reaches_the_other_only_while_it_is_open() {
        let (a, b) = roads();
        assert_eq!(b.state(), LinkState::Off);
        assert!(a.dial(&b.address().unwrap(), Duration::ZERO).is_err());
        b.open(&[0; 32], Box::new(|mut l| {
            let mut got = [0; 2];
            l.read_exact(&mut got).unwrap();
            l.write_all(&got).unwrap();
        }))
        .unwrap();
        assert_eq!(b.state(), LinkState::Ready);
        let mut line = a.dial(&b.address().unwrap(), Duration::ZERO).unwrap();
        line.write_all(b"hi").unwrap();
        let mut got = [0; 2];
        line.read_exact(&mut got).unwrap();
        assert_eq!(&got, b"hi");
        b.close();
        assert!(a.dial(&b.address().unwrap(), Duration::ZERO).is_err());
    }
}
