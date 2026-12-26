//! The pet without a contact: every care is kept on this device and told to the contact later, when
//! there is one, with the time at which it really happened. So both devices count the same.

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

use serde_json::{json, Value};

use crate::api::{new_uid, Care, Change, Chat, Clock, PetEvent, Result, SharedItem, Species};
use crate::pet::state::clean_name;

/// Kind of the shared items that carry earlier care. `e`: a list of `[id, at, care, species, name]`.
const EARLIER: &str = "pet_earlier";
/// "1" while there is care that the contact was not told of.
const UNTOLD: &str = "pet_untold";
/// That many fit into one shared item.
const AT_ONCE: usize = 25;

/// Feeds, names or adopts the pet: together with the contact, or on this device alone while nothing
/// can be sent.
pub fn care(chat: &dyn Chat, clock: &dyn Clock, care: Care, species: Option<Species>, name: Option<&str>) -> Result<PetEvent> {
    if chat.status().blocked.is_none() {
        return chat.care(care, species, name);
    }
    let event = PetEvent { id: new_uid(), at: clock.now(), by_me: true, care, species, name: name.map(Into::into) };
    chat.store().commit(vec![Change::AddPet(event.clone()), Change::SetMeta(UNTOLD.into(), Some("1".into()))])?;
    Ok(event)
}

/// Tells the contact what happened before they were there, and takes over what they tell. Telling it
/// twice does no harm: every care has its own id.
pub fn join(chat: &dyn Chat) -> Result<()> {
    let store = chat.store();
    let known = store.pet_events()?;
    let new: Vec<Change> = store.shared(EARLIER)?.iter().filter(|i| !i.by_me).flat_map(read).filter(|e| known.iter().all(|k| k.id != e.id)).map(Change::AddPet).collect();
    if !new.is_empty() {
        store.commit(new)?;
    }
    if chat.status().blocked.is_none() && store.meta(UNTOLD)?.is_some() {
        let mine: Vec<Value> = known.iter().filter(|e| e.by_me).map(|e| json!([e.id, e.at, e.care.id(), e.species.map(|s| s.id()), e.name])).collect();
        for part in mine.chunks(AT_ONCE) {
            chat.share(EARLIER, json!({ "e": part }))?;
        }
        store.commit(vec![Change::SetMeta(UNTOLD.into(), None)])?;
    }
    Ok(())
}

/// `join` on its own thread, one at a time: a long history takes a moment.
pub fn join_soon(chat: Arc<dyn Chat>) {
    static BUSY: AtomicBool = AtomicBool::new(false);
    if !waits(&*chat) || BUSY.swap(true, Ordering::SeqCst) {
        return;
    }
    std::thread::spawn(move || {
        // Should it fail, the next look at the pet tries again.
        let _ = join(&*chat);
        BUSY.store(false, Ordering::SeqCst);
    });
}

/// Whether `join` has something to do. Quick.
fn waits(chat: &dyn Chat) -> bool {
    let store = chat.store();
    let told = || store.shared(EARLIER).is_ok_and(|items| items.iter().any(|i| !i.by_me));
    told() || (chat.status().blocked.is_none() && store.meta(UNTOLD).is_ok_and(|m| m.is_some()))
}

/// What is not right in it is left out.
fn read(item: &SharedItem) -> Vec<PetEvent> {
    let data: Value = serde_json::from_str(&item.data).unwrap_or_default();
    let one = |v: &Value| {
        let id = v[0].as_str().filter(|id| (1..=64).contains(&id.len()))?;
        // Nothing can have happened after it was told.
        let at = v[1].as_i64().filter(|at| (0..=item.at).contains(at))?;
        let name = v[4].as_str().and_then(clean_name);
        Some(PetEvent { id: id.into(), at, by_me: false, care: Care::of(v[2].as_str()?)?, species: v[3].as_str().and_then(Species::of), name })
    };
    data["e"].as_array().map(|all| all.iter().take(AT_ONCE).filter_map(one).collect()).unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::{ManualClock, MemoryChat, MemoryStore};
    use crate::api::Store;

    #[test]
    fn care_without_a_contact_is_kept_and_told_once_there_is_one() {
        let (clock, store) = (Arc::new(ManualClock::new(1_767_225_600_000)), Arc::new(MemoryStore::default()));
        let alone = MemoryChat::new(store.clone(), clock.clone());
        care(&alone, &*clock, Care::Adopt, Some(Species::Bunny), Some("Mochi")).unwrap();
        for _ in 0..30 {
            clock.pass(1000);
            care(&alone, &*clock, Care::Feed, None, None).unwrap();
        }
        join(&alone).unwrap();
        assert!(store.shared(EARLIER).unwrap().is_empty() && store.outbox().unwrap().is_empty());

        let paired = MemoryChat::with_contact(store.clone(), clock.clone(), "Ann");
        join(&paired).unwrap();
        join(&paired).unwrap();
        let told = store.shared(EARLIER).unwrap();
        assert_eq!(told.len(), 2, "all of it, and only once");

        // On the contact's side.
        let theirs = Arc::new(MemoryStore::default());
        theirs.commit(told.into_iter().map(|i| Change::AddShared(SharedItem { by_me: false, ..i })).collect()).unwrap();
        let other = MemoryChat::with_contact(theirs.clone(), clock.clone(), "Bo");
        join(&other).unwrap();
        join(&other).unwrap();
        let want: Vec<PetEvent> = store.pet_events().unwrap().into_iter().map(|e| PetEvent { by_me: false, ..e }).collect();
        assert_eq!(theirs.pet_events().unwrap(), want);
    }

    #[test]
    fn what_is_not_right_is_left_out() {
        let item = |data: Value| SharedItem { id: "i".into(), at: 10, by_me: false, kind: EARLIER.into(), data: data.to_string() };
        let bad = json!({ "e": [["", 1, "feed", null, null], ["a", 11, "feed", null, null], ["a", 1, "dance", null, null], "x", 3] });
        assert!(read(&item(bad)).is_empty() && read(&item(json!({}))).is_empty());
    }
}
