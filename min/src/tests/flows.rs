//! Whole ways through Sol with stand-in parts: set up, lock, and later two peers that pair and chat.

use std::sync::Arc;
use std::time::{Duration, Instant};

use min_ui::App;

use crate::api::fakes::{self, LoopTransport, MemoryStore};
use crate::api::{kinds, meta, new_uid, Change, Chat, LinkState, Message, MessageKind, PairState, Parts, SharedItem, Status, Store, VanishState};
use crate::chat::ratchet::SignalRatchet;
use crate::crypto::sealer::FileSealer;
use crate::net::http::Peer;
use crate::net::Road;
use crate::guard::route::VaultState;
use crate::chat::messenger;
use crate::files::Prefs;
use crate::guard::route::Screen;
use crate::theme::{self, Look};
use crate::ui::{Page, Sol};

#[test]
fn what_was_chosen_is_there_at_the_next_start() {
    let dir = crate::files::test_folder("flow-restart");
    let sol = Sol::new(fakes::parts(dir.clone()));
    assert_eq!(sol.screen(), Screen::Setup);
    sol.guard.code.set("482913").unwrap();
    let light = Look { mode: theme::Mode::Light, ..Look::default() };
    light.save(&sol.prefs).unwrap();
    drop(sol);

    let again = Sol::new(fakes::parts(dir.clone()));
    assert_eq!(again.screen(), Screen::Code);
    assert_eq!(again.look.get(), light);
    std::fs::remove_dir_all(dir).unwrap();
}

/// The code screen, used like the owner and like a stranger.
#[test]
fn only_the_code_opens() {
    for (name, code, opens) in [("right", "482913", true), ("wrong", "482914", false), ("shape", "12ab", false)] {
        let dir = crate::files::test_folder(&format!("flow-code-{name}"));
        let sol = Sol::new(fakes::parts(dir.clone()));
        sol.guard.code.set("482913").unwrap();
        let run = |script: &str| {
            let view = sol.clone();
            App::new("t").size(360.0, 640.0).theme(theme::wear(sol.look.get())).nav(&sol.nav).render_after(move || view.view(), script).unwrap();
        };
        run(&format!("click:Code; type:{code}; click:Open"));
        // The code is checked on another thread; its answer arrives with a later picture.
        let start = Instant::now();
        while sol.screen() == Screen::Code && start.elapsed() < Duration::from_millis(if opens { 20_000 } else { 1_500 }) {
            std::thread::sleep(Duration::from_millis(50));
            run("");
        }
        assert_eq!(sol.screen() != Screen::Code, opens, "{name}");
        std::fs::remove_dir_all(dir).unwrap();
    }
}

#[test]
fn leaving_the_app_locks_it() {
    let dir = crate::files::test_folder("flow-leave");
    let sol = Sol::new(fakes::parts(dir.clone()));
    sol.guard.code.set("482913").unwrap();
    sol.left();
    sol.returned();
    assert_eq!(sol.locks(), 0, "nothing to lock yet");
    sol.open();
    sol.left();
    assert_eq!((sol.locks(), sol.screen()), (1, Screen::Code));
    std::fs::remove_dir_all(dir).unwrap();
}

/// Does `script` on the whole app and then draws until `done`.
fn play(sol: &Sol, script: &str, what: &str, done: impl Fn() -> bool) {
    let run = |script: &str| {
        let view = sol.clone();
        App::new("t").size(360.0, 740.0).theme(theme::wear(sol.look.get())).nav(&sol.nav).render_after(move || view.view(), script).unwrap_or_else(|e| panic!("{what}: {e}"));
    };
    run(script);
    let start = Instant::now();
    while !done() {
        assert!(start.elapsed() < Duration::from_secs(30), "never happened: {what}");
        std::thread::sleep(Duration::from_millis(20));
        run("");
    }
}

/// Inside Sol, without a contact.
fn inside(name: &str) -> (Sol, std::path::PathBuf) {
    let dir = crate::files::test_folder(name);
    let sol = Sol::new(fakes::parts(dir.clone()));
    sol.guard.code.set("482913").unwrap();
    sol.session.create("seven quiet green lamps").unwrap();
    sol.open();
    (sol, dir)
}

/// The round buttons at the top are pressed with the pointer, as a finger does.
#[test]
fn the_round_buttons_at_the_top_work() {
    let (sol, dir) = inside("flow-round");
    let view = sol.clone();
    let found = |script: &str| {
        let view = view.clone();
        App::new("t").size(360.0, 740.0).theme(theme::wear(sol.look.get())).nav(&sol.nav).render_after(move || view.view(), script)
    };
    // The search box is there only after the first press, and it narrows the list.
    const FIND: &str = "click:272,34";
    const LOCK: &str = "click:320,34";
    assert!(found("click:Search chats and messages").is_err());
    found(FIND).unwrap();
    found("click:Search chats and messages; type:lett; click:Letters").unwrap();
    assert_eq!(sol.page(), Page::Letters);
    found("click:38,34").unwrap();
    assert_eq!(sol.page(), Page::Chats);
    assert!(found("click:Adopt a pet").is_err());
    // With the pet walking over the page they work as well.
    let chat = sol.chat().unwrap();
    crate::pet::alone::care(&*chat, &*sol.parts.clock, crate::api::Care::Adopt, Some(crate::api::Species::Bunny), Some("Mochi")).unwrap();
    found("").unwrap();
    found(LOCK).unwrap();
    assert_eq!((sol.locks(), sol.screen()), (1, Screen::Code));
    std::fs::remove_dir_all(dir).unwrap();
}

/// Adopted and fed by hand while nobody is paired.
#[test]
fn a_pet_needs_no_contact() {
    use crate::api::Care;
    let (sol, dir) = inside("flow-pet-alone");
    let cares = || sol.store().unwrap().pet_events().unwrap().iter().map(|e| e.care).collect::<Vec<_>>();
    sol.go(Page::Pet);
    play(&sol, "click:Name (you can change it later); type:Mochi; click:Adopt Mochi", "it is adopted", || cares() == [Care::Adopt]);
    play(&sol, "click:Feed", "it is fed", || cares().len() == 2 && cares().contains(&Care::Feed));
    assert!(sol.store().unwrap().outbox().unwrap().is_empty());
    std::fs::remove_dir_all(dir).unwrap();
}

/// First start to the last lock, by hand, with the real vault, store and chat; then a restart.
#[test]
fn set_up_use_restart_and_everything_is_still_there() {
    const PASS: &str = "seven quiet green lamps";
    let dir = crate::files::test_folder("flow-whole");
    let parts = || Parts { sealer: Arc::new(FileSealer::new(&dir)), ..fakes::parts(dir.clone()) };
    let code_keys = "click:Code; type:482913; click:Open";

    let sol = Sol::new(parts());
    play(&sol, "click:Hindi; click:Continue", "the language is asked first", || crate::ui::language::chosen(&sol).is_some_and(|l| l.0 == "hi"));
    play(&sol, "click:Secret code; type:482913; click:Repeat code; type:482913; click:Set code", "the passphrase is asked", || {
        sol.session.vault() == VaultState::Missing
    });
    play(&sol, &format!("click:Passphrase; type:{PASS}; click:Repeat passphrase; type:{PASS}; click:Create vault"), "the vault is made", || {
        sol.screen() == Screen::Code
    });
    play(&sol, code_keys, "the code opens", || sol.screen() != Screen::Code);
    assert_eq!(sol.screen(), Screen::Home);

    let item = SharedItem { id: new_uid(), at: 7, by_me: true, kind: kinds::LETTER.into(), data: r#"{"text":"owl-under-the-stairs"}"#.into() };
    sol.store()
        .unwrap()
        .commit(vec![Change::AddMessage(Message::mine(new_uid(), 5, "owl-on-the-roof")), Change::AddShared(item), Change::SetMeta(meta::MY_NAME.into(), Some("owl-the-name".into()))])
        .unwrap();
    sol.lock();
    assert_eq!(sol.screen(), Screen::Code);
    drop(sol);

    // Nothing that was written can be read in the folder.
    let mut folders = vec![dir.clone()];
    while let Some(folder) = folders.pop() {
        for entry in std::fs::read_dir(folder).unwrap().flatten() {
            if entry.path().is_dir() {
                folders.push(entry.path());
            } else {
                let bytes = std::fs::read(entry.path()).unwrap();
                for word in [&b"owl-"[..], b"482913", PASS.as_bytes()] {
                    assert!(!bytes.windows(word.len()).any(|w| w == word), "{:?}", entry.path());
                }
            }
        }
    }

    let sol = Sol::new(parts());
    assert_eq!(sol.screen(), Screen::Code);
    play(&sol, code_keys, "the passphrase is asked after a restart", || sol.screen() == Screen::Unlock);
    play(&sol, &format!("click:Passphrase; type:{PASS}; click:Unlock"), "the vault opens", || sol.session.vault() == VaultState::Open);
    let store = sol.store().unwrap();
    assert_eq!(store.latest(9).unwrap()[0].body, "owl-on-the-roof");
    assert_eq!(store.shared(kinds::LETTER).unwrap().len(), 1);
    assert_eq!(store.meta(meta::MY_NAME).unwrap().as_deref(), Some("owl-the-name"));
    sol.lock_fully();
    assert_eq!((sol.screen(), sol.session.vault()), (Screen::Code, VaultState::Locked));
    drop(store);
    drop(sol);
    std::fs::remove_dir_all(dir).unwrap();
}

/// Waits for what the chat's own threads do; a few milliseconds when all is well.
fn until(what: &str, done: impl FnMut() -> bool) {
    within(20, what, done);
}

fn within(seconds: u64, what: &str, mut done: impl FnMut() -> bool) {
    let start = Instant::now();
    while !done() {
        assert!(start.elapsed() < Duration::from_secs(seconds), "never happened: {what}");
        std::thread::sleep(Duration::from_millis(5));
    }
}

/// Two running chats with the real encryption and signed requests, over `roads`.
fn two_real_chats(name: &str, roads: [Arc<dyn Road>; 2]) -> [(Arc<dyn Chat>, Arc<dyn Store>, std::path::PathBuf); 2] {
    let mut sides = roads.into_iter().zip(["a", "b"]).map(|(road, side)| {
        let folder = crate::files::test_folder(&format!("real-{name}-{side}"));
        let clock: Arc<dyn crate::api::Clock> = Arc::new(crate::platform::clock::SystemClock::default());
        let transport = Arc::new(Peer::new(road, clock.clone(), &folder).unwrap());
        let parts = Parts { transport, clock, ratchet: Arc::new(SignalRatchet), ..fakes::parts(folder.clone()) };
        let store: Arc<dyn Store> = Arc::from(crate::store::open(&folder, &crate::crypto::Key::new([side.as_bytes()[0]; 32])).unwrap());
        let chat = messenger::start(&parts, Arc::new(Prefs::open(folder.join("prefs.json"))), store.clone()).unwrap();
        (chat, store, folder)
    });
    [sides.next().unwrap(), sides.next().unwrap()]
}

/// Two running chats that reach each other in this process, with the stand-in encryption.
fn two_chats(name: &str) -> [(Arc<dyn Chat>, Arc<dyn Store>); 2] {
    let (a, b) = LoopTransport::pair();
    [(a, "a"), (b, "b")].map(|(transport, side)| {
        let folder = crate::files::test_folder(&format!("flow-{name}-{side}"));
        let parts = Parts { transport, ..fakes::parts(folder.clone()) };
        let store: Arc<dyn Store> = Arc::new(MemoryStore::default());
        let chat = messenger::start(&parts, Arc::new(Prefs::open(folder.join("prefs.json"))), store.clone()).unwrap();
        (chat, store)
    })
}

/// From two strangers to a conversation and back to strangers.
#[test]
fn two_people_pair_talk_and_part() {
    let [(a, a_store), (b, b_store)] = two_chats("talk");
    a.pair_open(true);
    b.pair_open(true);
    a.pair_with(&b.my_code().expect("the other has an address")).unwrap();
    until("they are asked", || matches!(b.pair_state(), PairState::Asked { .. }));
    b.pair_answer(true, Some("Ann"));
    until("both compare", || a.pair_state() == PairState::Compare && b.pair_state() == PairState::Compare);
    assert_eq!(a.safety_number(), b.safety_number());
    a.confirm_safety().unwrap();
    b.confirm_safety().unwrap();

    let uid = a.send("hello", None).unwrap();
    let status = |store: &Arc<dyn Store>| store.message(&uid).unwrap().and_then(|m| m.status);
    until("delivered", || status(&a_store) == Some(Status::Delivered));
    assert_eq!(status(&b_store), Some(Status::Received));
    b.set_active(true);
    b.seen(&uid);
    until("seen", || status(&a_store) == Some(Status::Seen));

    b.share(kinds::MOOD, serde_json::json!({ "mood": "ok" })).unwrap();
    until("the mood arrived", || a_store.shared(kinds::MOOD).unwrap().len() == 1);
    let sos = b.sos(None).unwrap();
    until("the SOS arrived", || a_store.message(&sos).unwrap().is_some_and(|m| m.kind == MessageKind::Sos));

    until("they can do vanishing messages", || a.status().can_vanish);
    a.send_vanish("only now", None, 60).unwrap();
    until("it arrived", || !b.vanishing().is_empty());
    b.vanish_read(&b.vanishing()[0].id);
    until("read", || a.vanishing().first().is_some_and(|m| m.state == VanishState::Read));
    assert_eq!((a_store.count(), b_store.count()), (Ok(2), Ok(2)), "a vanishing message is never stored");

    a.unpair().unwrap();
    assert!(a.status().contact.is_none() && a.vanishing().is_empty());
    assert_eq!(a_store.count(), Ok(2));
    a.close();
    b.close();
}

/// Everything two people do with each other, with the real encryption. `wait` is how long one step may take.
fn everything_between_two([(a, a_store, a_dir), (b, b_store, b_dir)]: [(Arc<dyn Chat>, Arc<dyn Store>, std::path::PathBuf); 2], wait: u64) {
    let began = Instant::now();
    let step = |what: &str, done: &mut dyn FnMut() -> bool| {
        within(wait, what, done);
        eprintln!("{:6.1} s  {what}", began.elapsed().as_secs_f32());
    };
    a.pair_open(true);
    b.pair_open(true);
    step("both are connected", &mut || a.status().link == LinkState::Ready && b.status().link == LinkState::Ready);
    // A device that has only just come up may not be found at the first try, as people see it too.
    let code = b.my_code().expect("the other has an address");
    let mut tried = Instant::now();
    a.pair_with(&code).unwrap();
    step("they are asked", &mut || {
        if matches!(a.pair_state(), PairState::Idle | PairState::Failed(_)) && tried.elapsed() > Duration::from_secs(5) {
            tried = Instant::now();
            a.pair_with(&code).unwrap();
        }
        matches!(b.pair_state(), PairState::Asked { .. })
    });
    assert!(a.send("too early", None).is_err(), "nothing goes to someone who has not said yes");
    b.pair_answer(true, Some("Ann"));
    step("both compare", &mut || a.pair_state() == PairState::Compare && b.pair_state() == PairState::Compare);
    let number = a.safety_number().unwrap();
    assert_eq!(number, b.safety_number().unwrap());
    assert!(number.len() == 60 && number.bytes().all(|d| d.is_ascii_digit()));
    assert!(a.send("too early", None).is_err(), "nothing goes before the numbers are compared");
    a.confirm_safety().unwrap();
    b.confirm_safety().unwrap();

    let status = |store: &Arc<dyn Store>, uid: &str| store.message(uid).unwrap().and_then(|m| m.status);
    let hello = a.send("hello 👋 from a", None).unwrap();
    step("a text is delivered", &mut || status(&a_store, &hello) == Some(Status::Delivered));
    assert_eq!(b_store.message(&hello).unwrap().unwrap().body, "hello 👋 from a");
    let answer = b.send("an answer", Some(hello.clone())).unwrap();
    step("the answer is delivered", &mut || status(&b_store, &answer) == Some(Status::Delivered));
    assert_eq!(a_store.message(&answer).unwrap().unwrap().reply_to.as_deref(), Some(hello.as_str()));
    b.set_active(true);
    b.seen(&hello);
    step("it was seen", &mut || status(&a_store, &hello) == Some(Status::Seen));

    let many: Vec<_> = (0..20).map(|i| a.send(&format!("number {i}"), None).unwrap()).collect();
    step("twenty in a row are delivered", &mut || many.iter().all(|m| status(&a_store, m) >= Some(Status::Delivered)));
    let bodies: Vec<_> = b_store.latest(20).unwrap().into_iter().map(|m| m.body).collect();
    assert_eq!(bodies, (0..20).map(|i| format!("number {i}")).collect::<Vec<_>>());
    let long = "x".repeat(9000);
    let uid = b.send(&long, None).unwrap();
    step("a long text is delivered", &mut || status(&b_store, &uid) >= Some(Status::Delivered));
    let there = a_store.message(&uid).unwrap().unwrap();
    assert_eq!(a_store.full_body(there.row).unwrap(), long);

    b.share(kinds::MOOD, serde_json::json!({ "mood": "ok" })).unwrap();
    step("a shared item arrived", &mut || a_store.shared(kinds::MOOD).unwrap().len() == 1);
    let sos = b.sos(None).unwrap();
    step("an SOS arrived", &mut || a_store.message(&sos).unwrap().is_some_and(|m| m.kind == MessageKind::Sos));
    step("they can do vanishing messages", &mut || a.status().can_vanish);
    let before = (a_store.count(), b_store.count());
    a.send_vanish("only now", None, 60).unwrap();
    step("a vanishing one arrived", &mut || !b.vanishing().is_empty());
    b.vanish_read(&b.vanishing()[0].id);
    step("it was read", &mut || a.vanishing().first().is_some_and(|m| m.state == VanishState::Read));
    assert_eq!((a_store.count(), b_store.count()), before, "a vanishing message is never stored");

    // Nothing of it can be read in the files of either device.
    for dir in [&a_dir, &b_dir] {
        let mut folders = vec![dir.clone()];
        while let Some(folder) = folders.pop() {
            for entry in std::fs::read_dir(folder).unwrap().flatten() {
                match entry.path() {
                    path if path.is_dir() => folders.push(path),
                    path => {
                        let bytes = std::fs::read(&path).unwrap();
                        for word in [&b"from a"[..], b"only now", b"an answer"] {
                            assert!(!bytes.windows(word.len()).any(|w| w == word), "{path:?}");
                        }
                    }
                }
            }
        }
    }
    a.unpair().unwrap();
    assert!(a.status().contact.is_none());
    a.close();
    b.close();
    drop((a, b, a_store, b_store));
    std::fs::remove_dir_all(a_dir).unwrap();
    std::fs::remove_dir_all(b_dir).unwrap();
}

#[test]
fn two_people_talk_with_the_real_encryption() {
    let (a, b) = crate::net::memory::roads();
    everything_between_two(two_real_chats("inside", [a, b]), 20);
}

/// `cargo test two_people_talk_over_the_real_tor -- --ignored --nocapture`, with internet, a few minutes.
#[test]
#[ignore = "uses the real Tor network"]
fn two_people_talk_over_the_real_tor() {
    let dir = crate::files::test_folder("real-tor-roads");
    let road = |name: &str| -> Arc<dyn Road> { Arc::new(crate::net::tor::TorRoad::new(dir.join(name))) };
    everything_between_two(two_real_chats("tor", [road("a"), road("b")]), 180);
    let _ = std::fs::remove_dir_all(dir);
}
