#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]
//! Sol: a private space for you and one contact, locked by your code.

mod activation;
mod api;
mod ai;
mod backup;
mod call;
mod chat;
mod crypto;
mod files;
mod guard;
mod import;
mod intro;
mod map;
mod media;
mod net;
mod pairing;
mod pet;
mod platform;
mod session;
mod store;
#[cfg(test)]
mod tests;
mod theme;
mod together;
mod ui;
mod vault;

fn main() {
    ui::run(platform::parts());
}
