//! Net document storage in one `redb` file. Written for Sol, in place of the SQLite storage of the
//! original crate, so that nothing here needs a C compiler.
//!
//! Only public directory documents are kept here. All of them can be loaded again, so a damaged file
//! is thrown away and begun anew.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use fslock_guard::LockFileGuard;
use redb::backends::InMemoryBackend;
use redb::{Database, ReadableDatabase, ReadableTable, TableDefinition};
use tor_error::into_internal;
use tor_netdoc::doc::authcert::AuthCertKeyIds;
use tor_netdoc::doc::microdesc::MdDigest;
use tor_netdoc::doc::netstatus::{ConsensusFlavor, Lifetime, ProtoStatuses};
#[cfg(feature = "routerdesc")]
use tor_netdoc::doc::routerdesc::RdDigest;
use web_time_compat::SystemTimeExt;

use super::{ExpirationConfig, InputString, Store};
#[cfg(feature = "bridge-client")]
use super::{BridgeConfig, CachedBridgeDescriptor};
use crate::docmeta::{AuthCertMeta, ConsensusMeta};
use crate::{Error, Result};

/// Flavour, valid after, fresh until, valid until, pending, digest of the signed part.
type ConsensusRow = (&'static str, i64, i64, i64, bool, [u8; 32]);

/// What is known about each consensus, by the digest of its whole text.
const CONSENSUSES: TableDefinition<[u8; 32], ConsensusRow> = TableDefinition::new("consensuses");
/// The text of each consensus, by the same digest.
const TEXTS: TableDefinition<[u8; 32], &str> = TableDefinition::new("consensus-texts");
/// Expiry and text of each authority certificate, by its two key ids.
const CERTS: TableDefinition<([u8; 20], [u8; 20]), (i64, &str)> = TableDefinition::new("authcerts");
/// When it was last listed, and the text of each microdescriptor.
const MICRODESCS: TableDefinition<[u8; 32], (i64, &str)> = TableDefinition::new("microdescs");
/// When it was published, and the text of each router descriptor.
const ROUTERDESCS: TableDefinition<[u8; 20], (i64, &str)> = TableDefinition::new("routerdescs");
/// When it was fetched, until when it is good, and the text, by bridge line.
const BRIDGEDESCS: TableDefinition<&str, (i64, i64, &str)> = TableDefinition::new("bridgedescs");
/// The time and JSON text of the recommended protocols; one row.
const PROTOCOLS: TableDefinition<u8, (i64, &str)> = TableDefinition::new("protocols");

/// Seconds since 1970.
fn seconds(t: SystemTime) -> i64 {
    match t.duration_since(UNIX_EPOCH) {
        Ok(d) => i64::try_from(d.as_secs()).unwrap_or(i64::MAX),
        Err(e) => i64::try_from(e.duration().as_secs()).map_or(i64::MIN, |s| -s),
    }
}

/// The reverse of [`seconds`].
fn time(s: i64) -> SystemTime {
    let d = Duration::from_secs(s.unsigned_abs());
    if s < 0 { UNIX_EPOCH - d } else { UNIX_EPOCH + d }
}

/// Every error of the database, as this crate's own.
fn bad(e: impl Into<redb::Error>) -> Error {
    Error::Database(Arc::new(e.into()))
}

/// Does something with a table in one write that is kept only when all of it worked.
macro_rules! write {
    ($db:expr, |$($table:ident = $def:ident),+| $work:block) => {{
        let tx = $db.begin_write().map_err(bad)?;
        {
            $(let mut $table = tx.open_table($def).map_err(bad)?;)+
            $work
        }
        tx.commit().map_err(bad)?;
    }};
}

/// Local directory cache in a `redb` file.
pub(crate) struct RedbStore {
    /// The open database. In memory and empty while another process has the lock.
    db: Database,
    /// Where the file is.
    path: PathBuf,
    /// Where the lock file is.
    lock_path: PathBuf,
    /// Held while this process may write.
    lock: Option<LockFileGuard>,
}

impl RedbStore {
    /// Opens or makes the cache in the folder `path`. The result is read-only (and empty) if asked
    /// for, or if another process holds the lock.
    pub(crate) fn from_path_and_mistrust<P: AsRef<Path>>(path: P, mistrust: &fs_mistrust::Mistrust, readonly: bool) -> Result<Self> {
        let folder = path.as_ref();
        mistrust.verifier().permit_readable().make_directory(folder)?;
        let (path, lock_path) = (folder.join("dir.redb"), folder.join("dir.lock"));
        for p in [&lock_path, &path] {
            match mistrust.verifier().permit_readable().require_file().check(p) {
                Ok(()) | Err(fs_mistrust::Error::NotFound(_)) => {}
                Err(e) => return Err(e.into()),
            }
        }
        let db = Database::builder().create_with_backend(InMemoryBackend::new()).map_err(bad)?;
        let mut store = RedbStore { db: Self::with_tables(db)?, path, lock_path, lock: None };
        if !readonly {
            store.upgrade_to_readwrite()?;
        }
        Ok(store)
    }

    /// Makes sure every table exists, so that reading an empty cache is no error.
    fn with_tables(db: Database) -> Result<Database> {
        let tx = db.begin_write().map_err(bad)?;
        tx.open_table(CONSENSUSES).map_err(bad)?;
        tx.open_table(TEXTS).map_err(bad)?;
        tx.open_table(CERTS).map_err(bad)?;
        tx.open_table(MICRODESCS).map_err(bad)?;
        tx.open_table(ROUTERDESCS).map_err(bad)?;
        tx.open_table(BRIDGEDESCS).map_err(bad)?;
        tx.open_table(PROTOCOLS).map_err(bad)?;
        tx.commit().map_err(bad)?;
        Ok(db)
    }

    /// Opens the file; one that cannot be read is begun anew.
    fn open(path: &Path) -> Result<Database> {
        if let Ok(db) = Database::create(path).map_err(bad).and_then(Self::with_tables) {
            return Ok(db);
        }
        tracing::warn!("The directory cache could not be read and is begun anew.");
        match std::fs::remove_file(path) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => return Err(bad(redb::Error::Io(e))),
            _ => {}
        }
        Self::with_tables(Database::create(path).map_err(bad)?)
    }

    /// The digest and row of the consensus that is good for the longest, among those `want` takes.
    fn newest(&self, flavor: ConsensusFlavor, want: impl Fn(bool) -> bool) -> Result<Option<([u8; 32], ConsensusMeta)>> {
        let tx = self.db.begin_read().map_err(bad)?;
        let table = tx.open_table(CONSENSUSES).map_err(bad)?;
        let mut best: Option<([u8; 32], i64, ConsensusMeta)> = None;
        for row in table.iter().map_err(bad)? {
            let (key, value) = row.map_err(bad)?;
            let (name, _, _, until, pending, _) = value.value();
            if name == flavor.name() && want(pending) && best.as_ref().is_none_or(|b| until > b.1) {
                best = Some((key.value(), until, meta(key.value(), value.value())?));
            }
        }
        Ok(best.map(|(digest, _, meta)| (digest, meta)))
    }

    /// The text of a consensus.
    fn text(&self, digest: [u8; 32]) -> Result<Option<InputString>> {
        let tx = self.db.begin_read().map_err(bad)?;
        let table = tx.open_table(TEXTS).map_err(bad)?;
        Ok(table.get(digest).map_err(bad)?.map(|t| InputString::from(t.value().to_string())))
    }
}

/// Builds the description of a consensus from its row.
fn meta(whole: [u8; 32], row: (&str, i64, i64, i64, bool, [u8; 32])) -> Result<ConsensusMeta> {
    let (_, after, fresh, until, _, signed) = row;
    let lifetime = Lifetime::new(time(after), time(fresh), time(until)).map_err(|_| Error::CacheCorruption("inconsistent lifetime in database"))?;
    Ok(ConsensusMeta::new(lifetime, signed, whole))
}

impl Store for RedbStore {
    fn is_readonly(&self) -> bool {
        self.lock.is_none()
    }

    fn upgrade_to_readwrite(&mut self) -> Result<bool> {
        if self.lock.is_some() {
            return Ok(true);
        }
        let Some(guard) = LockFileGuard::try_lock(&self.lock_path).map_err(Error::from_lockfile)? else {
            return Ok(false);
        };
        self.db = Self::open(&self.path)?;
        self.lock = Some(guard);
        Ok(true)
    }

    fn expire_all(&mut self, expiration: &ExpirationConfig) -> Result<()> {
        let now = seconds(SystemTime::get());
        let before = |d: time::Duration| now.saturating_sub(d.whole_seconds());
        let (certs, mds) = (before(expiration.authcerts), before(expiration.microdescs));
        let (rds, cons) = (before(expiration.router_descs), before(expiration.consensuses));
        write!(self.db, |consensuses = CONSENSUSES, texts = TEXTS, c = CERTS, m = MICRODESCS, r = ROUTERDESCS, b = BRIDGEDESCS| {
            consensuses.retain(|_, v| v.3 >= cons).map_err(bad)?;
            let mut kept = std::collections::HashSet::new();
            for row in consensuses.iter().map_err(bad)? {
                kept.insert(row.map_err(bad)?.0.value());
            }
            texts.retain(|k, _| kept.contains(&k)).map_err(bad)?;
            c.retain(|_, v| v.0 >= certs).map_err(bad)?;
            m.retain(|_, v| v.0 >= mds).map_err(bad)?;
            r.retain(|_, v| v.0 >= rds).map_err(bad)?;
            // A bridge can name any time, so one from the future goes too.
            b.retain(|_, v| v.1 >= now && v.0 <= now).map_err(bad)?;
        });
        Ok(())
    }

    fn latest_consensus(&self, flavor: ConsensusFlavor, pending: Option<bool>) -> Result<Option<InputString>> {
        match self.newest(flavor, |p| pending.is_none_or(|want| want == p))? {
            Some((digest, _)) => self.text(digest),
            None => Ok(None),
        }
    }

    fn latest_consensus_meta(&self, flavor: ConsensusFlavor) -> Result<Option<ConsensusMeta>> {
        Ok(self.newest(flavor, |pending| !pending)?.map(|(_, meta)| meta))
    }

    #[cfg(test)]
    fn consensus_by_meta(&self, cmeta: &ConsensusMeta) -> Result<InputString> {
        self.text(*cmeta.sha3_256_of_whole())?.ok_or(Error::CacheCorruption("couldn't find a consensus we thought we had."))
    }

    fn consensus_by_sha3_digest_of_signed_part(&self, d: &[u8; 32]) -> Result<Option<(InputString, ConsensusMeta)>> {
        let tx = self.db.begin_read().map_err(bad)?;
        let table = tx.open_table(CONSENSUSES).map_err(bad)?;
        for row in table.iter().map_err(bad)? {
            let (key, value) = row.map_err(bad)?;
            if value.value().5 == *d {
                let found = meta(key.value(), value.value())?;
                return Ok(self.text(key.value())?.map(|text| (text, found)));
            }
        }
        Ok(None)
    }

    fn store_consensus(&mut self, cmeta: &ConsensusMeta, flavor: ConsensusFlavor, pending: bool, contents: &str) -> Result<()> {
        let (life, whole) = (cmeta.lifetime(), *cmeta.sha3_256_of_whole());
        let row = (
            flavor.name(),
            seconds(life.valid_after()),
            seconds(life.fresh_until()),
            seconds(life.valid_until()),
            pending,
            *cmeta.sha3_256_of_signed(),
        );
        write!(self.db, |consensuses = CONSENSUSES, texts = TEXTS| {
            consensuses.insert(whole, row).map_err(bad)?;
            texts.insert(whole, contents).map_err(bad)?;
        });
        Ok(())
    }

    fn mark_consensus_usable(&mut self, cmeta: &ConsensusMeta) -> Result<()> {
        let whole = *cmeta.sha3_256_of_whole();
        write!(self.db, |consensuses = CONSENSUSES| {
            let old = consensuses.get(whole).map_err(bad)?.map(|v| {
                let (name, after, fresh, until, _, signed) = v.value();
                (name.to_string(), after, fresh, until, signed)
            });
            if let Some((name, after, fresh, until, signed)) = old {
                consensuses.insert(whole, (name.as_str(), after, fresh, until, false, signed)).map_err(bad)?;
            }
        });
        Ok(())
    }

    fn delete_consensus(&mut self, cmeta: &ConsensusMeta) -> Result<()> {
        let whole = *cmeta.sha3_256_of_whole();
        write!(self.db, |consensuses = CONSENSUSES, texts = TEXTS| {
            consensuses.remove(whole).map_err(bad)?;
            texts.remove(whole).map_err(bad)?;
        });
        Ok(())
    }

    fn authcerts(&self, certs: &[AuthCertKeyIds]) -> Result<HashMap<AuthCertKeyIds, String>> {
        let tx = self.db.begin_read().map_err(bad)?;
        let table = tx.open_table(CERTS).map_err(bad)?;
        let mut found = HashMap::new();
        for ids in certs {
            if let Some(v) = table.get(cert_key(ids)).map_err(bad)? {
                found.insert(*ids, v.value().1.to_string());
            }
        }
        Ok(found)
    }

    fn store_authcerts(&mut self, certs: &[(AuthCertMeta, &str)]) -> Result<()> {
        write!(self.db, |table = CERTS| {
            for (meta, text) in certs {
                table.insert(cert_key(meta.key_ids()), (seconds(meta.expires()), *text)).map_err(bad)?;
            }
        });
        Ok(())
    }

    fn microdescs(&self, digests: &[MdDigest]) -> Result<HashMap<MdDigest, String>> {
        let tx = self.db.begin_read().map_err(bad)?;
        let table = tx.open_table(MICRODESCS).map_err(bad)?;
        let mut found = HashMap::new();
        for d in digests {
            if let Some(v) = table.get(*d).map_err(bad)? {
                found.insert(*d, v.value().1.to_string());
            }
        }
        Ok(found)
    }

    fn store_microdescs(&mut self, digests: &[(&str, &MdDigest)], when: SystemTime) -> Result<()> {
        write!(self.db, |table = MICRODESCS| {
            for (text, d) in digests {
                table.insert(**d, (seconds(when), *text)).map_err(bad)?;
            }
        });
        Ok(())
    }

    fn update_microdescs_listed(&mut self, digests: &[MdDigest], when: SystemTime) -> Result<()> {
        let when = seconds(when);
        write!(self.db, |table = MICRODESCS| {
            for d in digests {
                let old = table.get(*d).map_err(bad)?.filter(|v| v.value().0 < when).map(|v| v.value().1.to_string());
                if let Some(text) = old {
                    table.insert(*d, (when, text.as_str())).map_err(bad)?;
                }
            }
        });
        Ok(())
    }

    #[cfg(feature = "routerdesc")]
    fn routerdescs(&self, digests: &[RdDigest]) -> Result<HashMap<RdDigest, String>> {
        let tx = self.db.begin_read().map_err(bad)?;
        let table = tx.open_table(ROUTERDESCS).map_err(bad)?;
        let mut found = HashMap::new();
        for d in digests {
            if let Some(v) = table.get(*d).map_err(bad)? {
                found.insert(*d, v.value().1.to_string());
            }
        }
        Ok(found)
    }

    #[cfg(feature = "routerdesc")]
    fn store_routerdescs(&mut self, digests: &[(&str, SystemTime, &RdDigest)]) -> Result<()> {
        write!(self.db, |table = ROUTERDESCS| {
            for (text, when, d) in digests {
                table.insert(**d, (seconds(*when), *text)).map_err(bad)?;
            }
        });
        Ok(())
    }

    #[cfg(feature = "bridge-client")]
    fn lookup_bridgedesc(&self, bridge: &BridgeConfig) -> Result<Option<CachedBridgeDescriptor>> {
        let tx = self.db.begin_read().map_err(bad)?;
        let table = tx.open_table(BRIDGEDESCS).map_err(bad)?;
        let found = table.get(bridge.to_string().as_str()).map_err(bad)?;
        Ok(found.map(|v| CachedBridgeDescriptor { fetched: time(v.value().0), document: v.value().2.to_string() }))
    }

    #[cfg(feature = "bridge-client")]
    fn store_bridgedesc(&mut self, bridge: &BridgeConfig, entry: CachedBridgeDescriptor, until: SystemTime) -> Result<()> {
        if !self.is_readonly() {
            write!(self.db, |table = BRIDGEDESCS| {
                table.insert(bridge.to_string().as_str(), (seconds(entry.fetched), seconds(until), entry.document.as_str())).map_err(bad)?;
            });
        }
        Ok(())
    }

    #[cfg(feature = "bridge-client")]
    fn delete_bridgedesc(&mut self, bridge: &BridgeConfig) -> Result<()> {
        if !self.is_readonly() {
            write!(self.db, |table = BRIDGEDESCS| {
                table.remove(bridge.to_string().as_str()).map_err(bad)?;
            });
        }
        Ok(())
    }

    fn update_protocol_recommendations(&mut self, valid_after: SystemTime, protocols: &ProtoStatuses) -> Result<()> {
        let json = serde_json::to_string(protocols).map_err(into_internal!("Cannot encode protocols"))?;
        write!(self.db, |table = PROTOCOLS| {
            table.insert(0, (seconds(valid_after), json.as_str())).map_err(bad)?;
        });
        Ok(())
    }

    fn cached_protocol_recommendations(&self) -> Result<Option<(SystemTime, ProtoStatuses)>> {
        let tx = self.db.begin_read().map_err(bad)?;
        let table = tx.open_table(PROTOCOLS).map_err(bad)?;
        let Some(row) = table.get(0).map_err(bad)? else { return Ok(None) };
        let (when, json) = row.value();
        let protocols = serde_json::from_str(json).map_err(|e| Error::BadJsonInCache(Arc::new(e)))?;
        Ok(Some((time(when), protocols)))
    }
}

/// The two key ids of a certificate, as bytes.
fn cert_key(ids: &AuthCertKeyIds) -> ([u8; 20], [u8; 20]) {
    let bytes = |id: &tor_llcrypto::pk::rsa::RsaIdentity| <[u8; 20]>::try_from(id.as_bytes()).expect("an RSA id has 20 bytes");
    (bytes(&ids.id_fingerprint), bytes(&ids.sk_fingerprint))
}

#[cfg(test)]
mod test {
    #![allow(clippy::unwrap_used)]
    use super::*;
    use crate::storage::EXPIRATION_DEFAULTS;

    const HOUR: Duration = Duration::from_secs(3600);

    fn open(folder: &Path) -> RedbStore {
        RedbStore::from_path_and_mistrust(folder, &fs_mistrust::Mistrust::new_dangerously_trust_everyone(), false).unwrap()
    }

    /// A consensus that begins `ago` before now and is good for three hours.
    fn consensus(ago: Duration, id: u8) -> ConsensusMeta {
        let start = SystemTime::now() - ago;
        ConsensusMeta::new(Lifetime::new(start, start + HOUR, start + 3 * HOUR).unwrap(), [id; 32], [id + 100; 32])
    }

    #[test]
    fn a_consensus_is_pending_until_marked_and_the_newest_counts() {
        let dir = tempfile::tempdir().unwrap();
        let mut s = open(dir.path());
        let flavor = ConsensusFlavor::Microdesc;
        assert!(s.latest_consensus(flavor, None).unwrap().is_none());
        let (old, new) = (consensus(HOUR, 1), consensus(Duration::ZERO, 2));
        s.store_consensus(&old, flavor, false, "old").unwrap();
        s.store_consensus(&new, flavor, true, "new").unwrap();
        let text = |s: &RedbStore, p| s.latest_consensus(flavor, p).unwrap().map(|t| t.as_str().unwrap().to_string());
        assert_eq!(text(&s, None).as_deref(), Some("new"));
        assert_eq!(text(&s, Some(false)).as_deref(), Some("old"));
        assert_eq!(s.latest_consensus_meta(flavor).unwrap().unwrap().sha3_256_of_signed(), &[1; 32]);
        s.mark_consensus_usable(&new).unwrap();
        assert_eq!(text(&s, Some(false)).as_deref(), Some("new"));
        assert!(text(&s, Some(true)).is_none());
        assert!(s.latest_consensus(ConsensusFlavor::Plain, None).unwrap().is_none());
        assert_eq!(s.consensus_by_sha3_digest_of_signed_part(&[1; 32]).unwrap().unwrap().0.as_str().unwrap(), "old");
        assert!(s.consensus_by_sha3_digest_of_signed_part(&[9; 32]).unwrap().is_none());
        // All of it is there after a restart.
        drop(s);
        let mut s = open(dir.path());
        assert_eq!(text(&s, None).as_deref(), Some("new"));
        s.delete_consensus(&new).unwrap();
        assert_eq!(text(&s, None).as_deref(), Some("old"));
    }

    #[test]
    fn what_is_too_old_goes() {
        let dir = tempfile::tempdir().unwrap();
        let mut s = open(dir.path());
        let now = SystemTime::now();
        s.store_consensus(&consensus(100 * HOUR, 1), ConsensusFlavor::Microdesc, false, "old").unwrap();
        s.store_microdescs(&[("old", &[1; 32]), ("listed", &[2; 32])], now - 24 * 8 * HOUR).unwrap();
        s.store_microdescs(&[("new", &[3; 32])], now).unwrap();
        s.update_microdescs_listed(&[[2; 32], [9; 32]], now).unwrap();
        // An earlier time never counts back.
        s.update_microdescs_listed(&[[3; 32]], now - 24 * 9 * HOUR).unwrap();
        let ids = |n: u8| AuthCertKeyIds { id_fingerprint: [n; 20].into(), sk_fingerprint: [n; 20].into() };
        s.store_authcerts(&[(AuthCertMeta::new(ids(1), now - HOUR, now - HOUR), "old"), (AuthCertMeta::new(ids(2), now, now + HOUR), "new")]).unwrap();
        s.expire_all(&EXPIRATION_DEFAULTS).unwrap();
        assert!(s.latest_consensus(ConsensusFlavor::Microdesc, None).unwrap().is_none());
        let mds = s.microdescs(&[[1; 32], [2; 32], [3; 32]]).unwrap();
        assert_eq!((mds.len(), mds[&[2; 32]].as_str(), mds[&[3; 32]].as_str()), (2, "listed", "new"));
        let certs = s.authcerts(&[ids(1), ids(2)]).unwrap();
        assert_eq!((certs.len(), certs[&ids(2)].as_str()), (1, "new"));
    }

    #[test]
    fn a_second_one_reads_nothing_until_the_first_is_gone_and_damage_is_begun_anew() {
        let dir = tempfile::tempdir().unwrap();
        let mut a = open(dir.path());
        a.store_microdescs(&[("x", &[1; 32])], SystemTime::now()).unwrap();
        assert!(!a.is_readonly());
        drop(a);
        std::fs::write(dir.path().join("dir.redb"), b"not a database at all").unwrap();
        let mut b = open(dir.path());
        assert!(!b.is_readonly() && b.microdescs(&[[1; 32]]).unwrap().is_empty());
        b.store_microdescs(&[("y", &[1; 32])], SystemTime::now()).unwrap();
        assert_eq!(b.microdescs(&[[1; 32]]).unwrap().len(), 1);
    }
}
