//! In which order waiting envelopes go, and when to try again.

use std::collections::{HashMap, HashSet};

use crate::api::{OutItem, OutKind, Uid};

/// This many refusals in one run and the run stops: then it is likely the devices, not the items.
const PAUSE_AFTER: usize = 3;

/// Counts how often the other device refused each item. Lives as long as the messenger.
#[derive(Default)]
pub struct OutboxOrder {
    refusals: HashMap<Uid, u32>,
    /// Refused since `begin`: not offered again in this run.
    now: HashSet<Uid>,
}

impl OutboxOrder {
    /// The line now: every SOS first (known by its kind), then fewest refusals, then as given.
    /// What was refused in this run is left out until the next `begin`, so sending the first item
    /// again and again ends. Forgets the counts of items that are gone. Ask again before each item.
    pub fn line(&mut self, items: Vec<OutItem>) -> Vec<OutItem> {
        let there: HashSet<&Uid> = items.iter().map(|i| &i.id).collect();
        self.refusals.retain(|id, _| there.contains(id));
        let mut line: Vec<OutItem> = items.into_iter().filter(|i| !self.now.contains(&i.id)).collect();
        // Stable: equals stay as given.
        line.sort_by_key(|i| if i.kind == OutKind::Sos { 0 } else { 1 + self.refusals.get(&i.id).copied().unwrap_or(0) });
        line
    }
    /// Their device answered no. True after three refusals in this run: pause for 60 seconds.
    pub fn refused(&mut self, id: &str) -> bool {
        *self.refusals.entry(id.to_string()).or_insert(0) += 1;
        self.now.insert(id.to_string());
        self.now.len() >= PAUSE_AFTER
    }
    /// A new run begins.
    pub fn begin(&mut self) {
        self.now.clear();
    }
}

/// Seconds until the next try after this many failures in a row: 1, 2, 4, 8, 15, 30, 30 ...
pub fn retry_after(failures: u32) -> u32 {
    const STEPS: [u32; 6] = [1, 2, 4, 8, 15, 30];
    STEPS[(failures.max(1) as usize).min(STEPS.len()) - 1]
}

#[cfg(test)]
mod tests {
    use super::*;

    fn items(ids: &[&str]) -> Vec<OutItem> {
        ids.iter()
            .map(|id| OutItem { id: id.to_string(), kind: if *id == "sos" { OutKind::Sos } else { OutKind::Message }, message: None, sealed: vec![], created_at: 0 })
            .collect()
    }
    fn line(o: &mut OutboxOrder, ids: &[&str]) -> Vec<Uid> {
        o.line(items(ids)).into_iter().map(|i| i.id).collect()
    }

    #[test]
    fn first_in_first_out_with_only_an_sos_ahead() {
        let mut o = OutboxOrder::default();
        assert_eq!(line(&mut o, &["c", "a", "b"]), ["c", "a", "b"]);
        assert_eq!(line(&mut o, &["a", "b", "sos", "c"]), ["sos", "a", "b", "c"]);
    }

    #[test]
    fn a_refused_one_never_holds_up_the_rest() {
        let mut o = OutboxOrder::default();
        assert!(!o.refused("a"));
        assert_eq!(line(&mut o, &["a", "b", "c"]), ["b", "c"]);
        o.begin();
        assert_eq!(line(&mut o, &["a", "b", "c"]), ["b", "c", "a"]);
        o.refused("b");
        o.begin();
        o.refused("b");
        o.begin();
        assert_eq!(line(&mut o, &["a", "b", "c"]), ["c", "a", "b"]);
    }

    #[test]
    fn an_sos_stays_first_even_if_refused_before() {
        let mut o = OutboxOrder::default();
        o.refused("sos");
        o.begin();
        assert_eq!(line(&mut o, &["a", "sos"]), ["sos", "a"]);
    }

    #[test]
    fn three_refusals_in_a_run_pause_it_and_gone_items_are_forgotten() {
        let mut o = OutboxOrder::default();
        assert!(!o.refused("a") && !o.refused("b"));
        assert!(o.refused("c"));
        o.begin();
        assert!(!o.refused("a"));
        o.begin();
        line(&mut o, &["x"]);
        assert_eq!(line(&mut o, &["a", "x"]), ["a", "x"]);
    }

    #[test]
    fn the_wait_grows_to_half_a_minute() {
        assert_eq!([1, 2, 3, 4, 5, 6, 7, 1000].map(retry_after), [1, 2, 4, 8, 15, 30, 30, 30]);
        assert_eq!(retry_after(0), 1);
    }
}
