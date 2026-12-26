//! The only place that knows on which system Sol runs. Gives the real device parts where they exist.

pub mod alerts;
pub mod clock;
pub mod peek;
pub mod phone;

use std::path::{Path, PathBuf};
use std::sync::Arc;

use crate::api::*;
use crate::chat::ratchet::SignalRatchet;
use crate::crypto::sealer::StoreSealer;
use crate::net::http::Peer;
use crate::net::tor::TorRoad;

/// The parts of this device. What does not exist yet says so (`Permit::Absent`, `Fault::Missing`,
/// `LinkState::Off`); no stand-in pretends to work.
pub fn parts() -> Parts {
    let folder = crate::files::folder();
    let sealer = Arc::new(StoreSealer::new(&folder));
    let device = Arc::new(System);
    let clock = Arc::new(clock::SystemClock::default());
    let road = Arc::new(TorRoad::new(folder.join("tor")));
    let transport: Arc<dyn Transport> = match Peer::new(road, clock.clone(), &folder) {
        Ok(peer) => Arc::new(peer),
        // The folder cannot be used; then nothing else works either, and the screens say why.
        Err(_) => Arc::new(fakes::LoopTransport::default()),
    };
    Parts {
        folder,
        clock,
        sealer,
        audio: Arc::new(phone::Sound),
        camera: Arc::new(phone::Lens::default()),
        location: Arc::new(phone::Whereabouts),
        device,
        // Never ready: the built-in lines speak.
        brain: Arc::new(fakes::ScriptedBrain::default()),
        ratchet: Arc::new(SignalRatchet),
        transport,
    }
}

/// What this system can do besides sound, camera and position.
pub struct System;

/// Charge in percent from the system's power list (Linux and Android), or -1.
fn battery_in(supplies: &Path) -> i32 {
    let read = |p: PathBuf| std::fs::read_to_string(p).map(|s| s.trim().to_string()).ok();
    std::fs::read_dir(supplies)
        .into_iter()
        .flatten()
        .flatten()
        // Mice and keyboards have batteries too: theirs say "Device".
        .filter(|e| read(e.path().join("type")).as_deref() == Some("Battery") && read(e.path().join("scope")).as_deref() != Some("Device"))
        .find_map(|e| read(e.path().join("capacity"))?.parse().ok().filter(|n| (0..=100).contains(n)))
        .unwrap_or(-1)
}

/// A buzz every two seconds for as long as a call rings: 60 seconds.
fn ringing() -> Vec<u32> {
    [0, 800].into_iter().chain([1200, 800].into_iter().cycle().take(58)).collect()
}

impl Device for System {
    fn alert(&self, alert: Alert) {
        let (title, text) = alerts::words(alert);
        let note = min_ui::notification(title, text).id(alerts::id(alert));
        match alert {
            Alert::Message => note.channel("Messages").urgent().show(),
            Alert::Sos => note.channel("Urgent").urgent().show(),
            Alert::Call => note.channel("Calls").urgent().ongoing().show(),
            Alert::InCall | Alert::Sharing { .. } => note.channel("Running").silent().ongoing().show(),
        }
        match alert {
            Alert::Call => self.buzz(&ringing()),
            Alert::Sos => self.buzz(&[0, 700, 200, 700, 200, 700]),
            _ => {}
        }
    }
    fn clear(&self, alert: Alert) {
        min_ui::cancel_notification(alerts::id(alert));
        if alert == Alert::Call {
            // A new pattern ends the one before.
            self.buzz(&[0, 1]);
        }
    }
    fn battery(&self) -> i32 {
        min_ui::phone::battery().map_or_else(|| battery_in(Path::new("/sys/class/power_supply")), i32::from)
    }
    fn sms(&self) -> Permit {
        phone::permit("sms")
    }
    fn ask_sms(&self, done: Answer) {
        phone::ask("sms", done)
    }
    fn send_sms(&self, number: &str, text: &str) -> Result<()> {
        match self.sms() {
            Permit::Granted => min_ui::phone::send_sms(number, text).map_err(Fault::Other),
            Permit::Absent => Err(Fault::Missing("This device cannot send an SMS.")),
            _ => Err(Fault::NotAllowed),
        }
    }
    fn dial(&self, number: &str) -> Result<()> {
        if !cfg!(target_os = "android") {
            return Err(Fault::Missing("This device cannot make phone calls."));
        }
        min_ui::open_url(&format!("tel:{number}"));
        Ok(())
    }
    fn copy_secret(&self, text: &str) -> Result<()> {
        min_ui::copy_secret(text);
        Ok(())
    }
    fn buzz(&self, pattern: &[u32]) {
        min_ui::phone::vibrate_pattern(pattern);
    }
    fn calm(&self) -> bool {
        min_ui::reduced_motion()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_is_missing_says_so() {
        let p = parts();
        assert_eq!((p.camera.permit(), p.location.permit(), p.device.sms()), (Permit::Absent, Permit::Absent, Permit::Absent));
        // Linux has sound where a sound server runs.
        assert!(cfg!(target_os = "linux") || p.audio.permit() == Permit::Absent);
        assert_eq!(p.transport.state(), LinkState::Off);
        assert!(p.ratchet.is_real() && p.transport.leaves_device() && !p.brain.ready());
    }

    #[test]
    fn the_battery_is_the_devices_own() {
        let dir = crate::files::test_folder("battery");
        assert_eq!(battery_in(&dir), -1);
        let supply = |name: &str, files: &[(&str, &str)]| {
            for (file, text) in files {
                crate::files::write(&dir.join(name).join(file), text.as_bytes()).unwrap();
            }
        };
        supply("mouse", &[("type", "Battery\n"), ("scope", "Device\n"), ("capacity", "10\n")]);
        supply("AC", &[("type", "Mains\n")]);
        assert_eq!(battery_in(&dir), -1);
        supply("BAT0", &[("type", "Battery\n"), ("capacity", "83\n")]);
        assert_eq!(battery_in(&dir), 83);
        std::fs::remove_dir_all(dir).unwrap();
    }
}
