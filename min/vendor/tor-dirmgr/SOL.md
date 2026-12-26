tor-dirmgr 0.49.0 from crates.io (MIT OR Apache-2.0, The Tor Project), changed for Sol:
the SQLite storage (`src/storage/sqlite.rs`) is replaced by `src/storage/redb_store.rs`, so that no C
compiler is needed. The error type names the new database, and one test file that opened the SQLite
file itself was taken out. When Arti is updated, copy the new version here and do the same again.
