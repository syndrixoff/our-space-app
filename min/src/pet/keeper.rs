//! Keeps the pet's memory, nicknames and choices in the store, under `pet_` names.

use std::sync::{Arc, Mutex, MutexGuard, PoisonError};

use serde_json::Value;

use crate::api::{Change, Result, Store};
#[cfg(test)]
use crate::api::PetEvent;
use crate::pet::diary::Diary;
use crate::pet::memory::{Local, Memory};
use crate::pet::state::{clean_name, local_time};
#[cfg(test)]
use crate::pet::voice::By;

const MEMORY: &str = "pet_memory";
const RATINGS: &str = "pet_ratings";
const NICK_ME: &str = "pet_nick_you";
const NICK_CONTACT: &str = "pet_nick_contact";
const DIARY: &str = "pet_diary";
const NOTICES: &str = "pet_notices_chat";

/// What the pet calls the two people.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Names {
    pub me: Option<String>,
    pub contact: Option<String>,
}

/// Made after unlocking and dropped by every lock. May be used from any thread.
pub struct PetKeeper {
    store: Arc<dyn Store>,
    memory: Mutex<Memory>,
    local: Local,
}

impl PetKeeper {
    /// An error when the memory cannot be read; nothing is written then.
    pub fn open(store: Arc<dyn Store>) -> Result<Self> {
        Self::open_in(store, local_time)
    }

    /// The same with another local time, for tests.
    pub fn open_in(store: Arc<dyn Store>, local: Local) -> Result<Self> {
        let memory = Memory::open(store.meta(MEMORY)?.as_deref(), local)?;
        Ok(PetKeeper { store, memory: Mutex::new(memory), local })
    }

    fn memory(&self) -> MutexGuard<'_, Memory> {
        self.memory.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// Works with the memory and saves it.
    pub fn with_memory<R>(&self, f: impl FnOnce(&mut Memory) -> R) -> Result<R> {
        let mut memory = self.memory();
        // Fails when the vault is locked, before anything is done.
        let saved = self.store.meta(MEMORY)?;
        let before = memory.text();
        let out = f(&mut memory);
        let after = memory.text();
        if after != before {
            if let Err(e) = self.store.commit(vec![Change::SetMeta(MEMORY.into(), Some(after))]) {
                *memory = Memory::open(saved.as_deref(), self.local)?;
                return Err(e);
            }
        }
        Ok(out)
    }

    /// Puts a care event into the memory.
    #[cfg(test)]
    pub fn log(&self, event: &PetEvent) -> Result<()> {
        use crate::api::Care;
        let kind = match event.care {
            Care::Feed => "fed",
            Care::Play => "played",
            Care::Hug => "hugged",
            Care::Pet => "petted",
            Care::Adopt | Care::Rename => return Ok(()),
        };
        let by = if event.by_me { By::Me } else { By::Contact };
        self.with_memory(|m| m.log(kind, by, event.at))
    }

    pub fn names(&self) -> Result<Names> {
        Ok(Names { me: self.store.meta(NICK_ME)?, contact: self.store.meta(NICK_CONTACT)? })
    }

    /// Cleans them first; blank removes one.
    pub fn set_names(&self, names: Names) -> Result<()> {
        let clean = |n: Option<String>| n.as_deref().and_then(clean_name);
        self.store.commit(vec![Change::SetMeta(NICK_ME.into(), clean(names.me)), Change::SetMeta(NICK_CONTACT.into(), clean(names.contact))])?;
        Ok(())
    }

    pub fn diary(&self) -> Result<Diary> {
        Ok(Diary::read(self.store.meta(DIARY)?.as_deref()))
    }

    /// Changes the diary and saves it. One after the other: two threads may both write.
    pub fn with_diary<R>(&self, f: impl FnOnce(&mut Diary) -> R) -> Result<R> {
        let _one = self.memory();
        let mut diary = self.diary()?;
        let before = diary.clone();
        let out = f(&mut diary);
        if diary != before {
            self.store.commit(vec![Change::SetMeta(DIARY.into(), Some(diary.text()))])?;
        }
        Ok(out)
    }

    /// Whether it may notice the chat's mood. On unless switched off.
    pub fn notices_chat(&self) -> Result<bool> {
        Ok(self.store.meta(NOTICES)?.as_deref() != Some("0"))
    }

    pub fn set_notices_chat(&self, on: bool) -> Result<()> {
        self.store.commit(vec![Change::SetMeta(NOTICES.into(), (!on).then(|| "0".into()))])?;
        Ok(())
    }

    /// Lines the person did not like.
    pub fn disliked(&self) -> Result<Vec<String>> {
        let ratings: Value = self.store.meta(RATINGS)?.and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default();
        Ok(ratings["disliked"].as_array().into_iter().flatten().filter_map(|v| v.as_str().map(str::to_string)).collect())
    }

    /// Memory, taught words, likes and nicknames. Not the level, and not the choices.
    pub fn forget_everything(&self) -> Result<()> {
        let mut memory = self.memory();
        let empty = Memory::open(None, self.local)?;
        self.store.commit(vec![
            Change::SetMeta(MEMORY.into(), Some(empty.text())),
            Change::SetMeta(DIARY.into(), None),
            Change::SetMeta(RATINGS.into(), None),
            Change::SetMeta(NICK_ME.into(), None),
            Change::SetMeta(NICK_CONTACT.into(), None),
        ])?;
        *memory = empty;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::fakes::MemoryStore;
    use crate::api::{Care, Fault, Millis};
    use crate::pet::memory::tests::{at, zone};
    use crate::pet::Dice;

    fn care(care: Care, at: Millis, by_me: bool) -> PetEvent {
        PetEvent { id: crate::api::new_uid(), at, by_me, care, species: None, name: None }
    }
    fn open(store: &Arc<MemoryStore>) -> PetKeeper {
        PetKeeper::open_in(store.clone(), zone).unwrap()
    }
    fn saved(store: &MemoryStore) -> Vec<Value> {
        let text = store.meta(MEMORY).unwrap().unwrap();
        serde_json::from_str::<Value>(&text).unwrap()["events"].as_array().unwrap().clone()
    }

    #[test]
    fn the_memory_is_kept_and_comes_back_after_the_next_unlock() {
        let store = Arc::new(MemoryStore::default());
        let keeper = open(&store);
        assert_eq!(keeper.with_memory(|m| m.block("fed", at(20, 9, 0), &mut Dice::new(1))).unwrap(), None);
        assert_eq!(store.version(), 0, "reading writes nothing");
        keeper.log(&care(Care::Hug, at(18, 21, 0), false)).unwrap();
        keeper.with_memory(|m| m.teach("mango")).unwrap();
        keeper.set_names(Names { me: Some("Sunny".into()), contact: Some("Kiwi".into()) }).unwrap();
        drop(keeper);
        let again = open(&store);
        assert_eq!(again.with_memory(|m| m.likes()).unwrap(), ["mango"]);
        assert_eq!(again.names().unwrap(), Names { me: Some("Sunny".into()), contact: Some("Kiwi".into()) });
        let block = again.with_memory(|m| m.block("hugged", at(20, 21, 0), &mut Dice::new(1))).unwrap().unwrap();
        assert!(block.contains("\"days\":3"), "{block}");
        assert_eq!(saved(&store)[0], serde_json::json!(["hugged", By::Contact.id(), at(18, 21, 0)]));
    }

    #[test]
    fn events_count_once_and_adopting_is_no_memory() {
        let store = Arc::new(MemoryStore::default());
        let keeper = open(&store);
        keeper.log(&care(Care::Adopt, at(20, 9, 0), true)).unwrap();
        keeper.log(&care(Care::Rename, at(20, 9, 1), false)).unwrap();
        assert_eq!(store.meta(MEMORY).unwrap(), None);
        let hug = care(Care::Hug, at(20, 8, 15), false);
        for _ in 0..3 {
            keeper.log(&hug).unwrap();
        }
        assert_eq!(saved(&store).len(), 1);
        keeper.log(&care(Care::Hug, at(20, 8, 16), false)).unwrap();
        assert_eq!(saved(&store).len(), 2);
    }

    #[test]
    fn a_locked_vault_gives_an_error_not_an_empty_memory() {
        let store = Arc::new(MemoryStore::default());
        let keeper = open(&store);
        keeper.log(&care(Care::Feed, at(20, 9, 0), true)).unwrap();
        store.close();
        assert_eq!(PetKeeper::open(store.clone()).err(), Some(Fault::Locked));
        assert_eq!(keeper.names(), Err(Fault::Locked));
        assert_eq!(keeper.set_names(Names::default()), Err(Fault::Locked));
        assert_eq!(keeper.log(&care(Care::Hug, at(20, 10, 0), true)), Err(Fault::Locked));
        assert_eq!(keeper.forget_everything(), Err(Fault::Locked));
        assert_eq!(keeper.notices_chat(), Err(Fault::Locked));
    }

    #[test]
    fn a_damaged_memory_is_not_overwritten() {
        let store = Arc::new(MemoryStore::default());
        store.commit(vec![Change::SetMeta(MEMORY.into(), Some("{not json".into()))]).unwrap();
        assert_eq!(PetKeeper::open(store.clone()).err(), Some(Fault::Damaged));
        assert_eq!(store.meta(MEMORY).unwrap().as_deref(), Some("{not json"));
    }

    #[test]
    fn nicknames_are_kept_clean() {
        let store = Arc::new(MemoryStore::default());
        let keeper = open(&store);
        let names = |me: &str, contact: &str| Names { me: Some(me.into()), contact: Some(contact.into()) };
        keeper.set_names(names("  Sunny  ", "Ki\u{7}wi")).unwrap();
        assert_eq!(keeper.names().unwrap(), names("Sunny", "Kiwi"));
        keeper.set_names(names("A really very long nickname indeed", "Zoë")).unwrap();
        assert_eq!(keeper.names().unwrap(), names("A really very long n", "Zoë"));
        keeper.set_names(names("   ", "Kiwi")).unwrap();
        assert_eq!(keeper.names().unwrap().me, None);
        assert_eq!(store.meta(NICK_ME).unwrap(), None);
    }

    #[test]
    fn forgetting_clears_all_but_the_choices_and_stays_so() {
        let store = Arc::new(MemoryStore::default());
        let keeper = open(&store);
        assert!(keeper.notices_chat().unwrap());
        keeper.set_notices_chat(false).unwrap();
        keeper.log(&care(Care::Feed, at(19, 9, 0), true)).unwrap();
        keeper.with_memory(|m| m.teach("mango")).unwrap();
        keeper.set_names(Names { me: Some("Sunny".into()), contact: None }).unwrap();
        store.commit(vec![Change::SetMeta(RATINGS.into(), Some(r#"{"liked":["So cozy."],"disliked":["Yawn."]}"#.into()))]).unwrap();
        assert_eq!(keeper.disliked().unwrap(), ["Yawn."]);
        keeper.forget_everything().unwrap();
        for k in [keeper, open(&store)] {
            assert!(k.with_memory(|m| m.likes()).unwrap().is_empty());
            assert_eq!(k.with_memory(|m| m.block("fed", at(20, 9, 0), &mut Dice::new(1))).unwrap(), None);
            assert_eq!(k.names().unwrap(), Names::default());
            assert!(k.disliked().unwrap().is_empty());
            assert!(!k.notices_chat().unwrap());
        }
        assert!(saved(&store).is_empty());
    }

    #[test]
    fn every_key_is_the_pets_own() {
        for key in [MEMORY, RATINGS, NICK_ME, NICK_CONTACT, NOTICES] {
            assert!(key.starts_with("pet_"), "so it goes into backups: {key}");
        }
    }
}
