//! Persistent telemetry history storage.
//!
//! The controller keeps a bounded in-memory ring for live charts. A
//! [`HistoryStore`] archives samples to disk so the UI can query 24h / 7d /
//! 30d trends and the history feed after a restart. The `sqlite` feature enables
//! [`SqliteStore`]; [`MemoryStore`] is always available for offline use and tests.

#[cfg(feature = "sqlite")]
use std::path::Path;

use crate::device::MacAddress;
#[cfg(feature = "sqlite")]
use crate::device::DeviceState;
#[cfg(feature = "sqlite")]
use crate::error::Error;
use crate::error::Result;
use crate::protocol::MAX_FRAME_BYTES;

/// Time window for a history query.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HistoryRange {
    /// Last N hours.
    Hours(u64),
    /// Last N days.
    Days(u64),
    /// Entire retained history.
    All,
}

impl HistoryRange {
    /// Parse the range codes used by the UI (`24h`, `7d`, `30d`, `all`).
    #[must_use]
    pub fn from_code(code: &str) -> Option<Self> {
        match code {
            "24h" => Some(Self::Hours(24)),
            "7d" => Some(Self::Days(7)),
            "30d" => Some(Self::Days(30)),
            "all" => Some(Self::All),
            _ => None,
        }
    }

    /// Lower bound in Unix seconds relative to `now`.
    #[must_use]
    pub const fn from_secs(self, now: u64) -> u64 {
        match self {
            Self::Hours(h) => now.saturating_sub(h * 3600),
            Self::Days(d) => now.saturating_sub(d * 86_400),
            Self::All => 0,
        }
    }
}

/// One persisted telemetry sample.
#[derive(Debug, Clone, PartialEq, serde::Serialize)]
pub struct HistoryRecord {
    /// Device that produced the sample.
    pub mac: MacAddress,
    /// Dotted telemetry field, e.g. `power`, `temperature`, `plug_0.on`.
    pub field: String,
    /// Unix timestamp in seconds.
    pub timestamp_secs: u64,
    /// Numeric value.
    pub value: f64,
    /// Frame category that produced the sample (`state`, `sensor`, `udp`).
    pub source: Option<String>,
}

/// Filter for a telemetry query.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HistoryQuery {
    /// Target device.
    pub mac: MacAddress,
    /// Field name.
    pub field: String,
    /// Inclusive lower bound in Unix seconds.
    pub from_secs: u64,
    /// Inclusive upper bound in Unix seconds.
    pub to_secs: u64,
    /// Maximum number of newest samples to return.
    pub limit: usize,
}

impl HistoryQuery {
    /// Build a query for a device/field/range at `now`.
    #[must_use]
    pub fn new(mac: MacAddress, field: impl Into<String>, range: HistoryRange, now: u64) -> Self {
        Self {
            mac,
            field: field.into(),
            from_secs: range.from_secs(now),
            to_secs: now,
            limit: 720,
        }
    }
}

/// Storage backend for telemetry samples.
pub trait HistoryStore: Send {
    /// Insert or replace one sample.
    fn append(&mut self, record: &HistoryRecord) -> Result<()>;

    /// Return matching samples ordered oldest to newest.
    fn query(&self, query: &HistoryQuery) -> Result<Vec<HistoryRecord>>;

    /// Return the newest sample per field for one device.
    fn latest(&self, mac: &MacAddress) -> Result<Vec<HistoryRecord>>;

    /// Delete samples older than `before_secs` and return the removed count.
    fn prune(&mut self, before_secs: u64) -> Result<usize>;
}

/// In-memory history store (bounded to keep tests and offline previews light).
#[derive(Debug, Default)]
pub struct MemoryStore {
    records: Vec<HistoryRecord>,
}

impl MemoryStore {
    /// Create an empty store.
    #[must_use]
    pub fn new() -> Self {
        Self::default()
    }

    /// Number of retained samples.
    #[must_use]
    pub fn len(&self) -> usize {
        self.records.len()
    }

    /// Whether the store has no samples.
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.records.is_empty()
    }
}

impl HistoryStore for MemoryStore {
    fn append(&mut self, record: &HistoryRecord) -> Result<()> {
        if let Some(existing) = self.records.iter_mut().find(|r| {
            r.mac == record.mac
                && r.field == record.field
                && r.timestamp_secs == record.timestamp_secs
        }) {
            *existing = record.clone();
        } else {
            self.records.push(record.clone());
        }
        Ok(())
    }

    fn query(&self, query: &HistoryQuery) -> Result<Vec<HistoryRecord>> {
        let mut matched: Vec<HistoryRecord> = self
            .records
            .iter()
            .filter(|r| {
                r.mac == query.mac
                    && r.field == query.field
                    && r.timestamp_secs >= query.from_secs
                    && r.timestamp_secs <= query.to_secs
            })
            .cloned()
            .collect();
        matched.sort_by_key(|r| r.timestamp_secs);
        if matched.len() > query.limit {
            matched.drain(..matched.len() - query.limit);
        }
        Ok(matched)
    }

    fn latest(&self, mac: &MacAddress) -> Result<Vec<HistoryRecord>> {
        let mut by_field = std::collections::BTreeMap::new();
        for record in self.records.iter().filter(|r| &r.mac == mac) {
            let entry = by_field
                .entry(record.field.clone())
                .or_insert_with(|| record.clone());
            if record.timestamp_secs > entry.timestamp_secs {
                *entry = record.clone();
            }
        }
        Ok(by_field.into_values().collect())
    }

    fn prune(&mut self, before_secs: u64) -> Result<usize> {
        let before = self.records.len();
        self.records.retain(|r| r.timestamp_secs >= before_secs);
        Ok(before - self.records.len())
    }
}

/// SQLite-backed history store (enabled by the `sqlite` feature).
#[cfg(feature = "sqlite")]
pub struct SqliteStore {
    conn: rusqlite::Connection,
}

#[cfg(feature = "sqlite")]
impl SqliteStore {
    /// Open or create a database file, creating parent directories as needed.
    pub fn open(path: impl AsRef<Path>) -> Result<Self> {
        let path = path.as_ref();
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                std::fs::create_dir_all(parent).map_err(|e| {
                    Error::Transport(format!("cannot create database directory: {e}"))
                })?;
            }
        }
        let conn = rusqlite::Connection::open(path)
            .map_err(|e| Error::Transport(format!("sqlite open failed: {e}")))?;
        Self::from_connection(conn)
    }

    /// Open an ephemeral in-memory database.
    pub fn in_memory() -> Result<Self> {
        let conn = rusqlite::Connection::open_in_memory()
            .map_err(|e| Error::Transport(format!("sqlite open failed: {e}")))?;
        Self::from_connection(conn)
    }

    fn from_connection(conn: rusqlite::Connection) -> Result<Self> {
        conn.execute_batch(include_str!("../schema.sql"))
            .map_err(|e| Error::Transport(format!("sqlite schema failed: {e}")))?;
        Ok(Self { conn })
    }

    /// Persist a device snapshot into the `device_cache` table.
    pub fn upsert_device(&mut self, device: &DeviceState) -> Result<()> {
        self.conn
            .execute(
                "INSERT INTO device_cache (mac, kind, name, ip, firmware, last_seen)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6)
                 ON CONFLICT(mac) DO UPDATE SET
                     kind = excluded.kind, name = excluded.name, ip = excluded.ip,
                     firmware = excluded.firmware, last_seen = excluded.last_seen",
                rusqlite::params![
                    device.mac.as_str(),
                    device.kind.code(),
                    device.name,
                    device.ip,
                    device.firmware,
                    crate::controller::now_secs(),
                ],
            )
            .map_err(|e| Error::Transport(format!("sqlite device upsert failed: {e}")))?;
        Ok(())
    }

    /// Load cached devices (marked offline until a live frame arrives).
    pub fn cached_devices(&self) -> Result<Vec<DeviceState>> {
        let mut stmt = self
            .conn
            .prepare("SELECT mac, kind, name, ip, firmware FROM device_cache ORDER BY mac")
            .map_err(|e| Error::Transport(format!("sqlite query failed: {e}")))?;
        let rows = stmt
            .query_map([], |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, String>(2)?,
                    row.get::<_, Option<String>>(3)?,
                    row.get::<_, Option<String>>(4)?,
                ))
            })
            .map_err(|e| Error::Transport(format!("sqlite query failed: {e}")))?;
        let mut out = Vec::new();
        for row in rows {
            let (mac, kind, name, ip, firmware) =
                row.map_err(|e| Error::Transport(format!("sqlite row failed: {e}")))?;
            let mac = MacAddress::parse(&mac)?;
            let kind = crate::device::DeviceKind::from_code(&kind)?;
            let mut state = DeviceState::new(mac, kind);
            state.name = kind.canonical_name(&name);
            state.ip = ip;
            state.firmware = firmware;
            out.push(state);
        }
        Ok(out)
    }
}

#[cfg(feature = "sqlite")]
fn row_to_record(row: &rusqlite::Row<'_>) -> rusqlite::Result<HistoryRecord> {
    let mac: String = row.get(0)?;
    let mac = MacAddress::parse(&mac)
        .map_err(|e| rusqlite::Error::FromSqlConversionFailure(0, rusqlite::types::Type::Text, Box::new(e)))?;
    Ok(HistoryRecord {
        mac,
        field: row.get(1)?,
        timestamp_secs: row.get::<_, i64>(2)? as u64,
        value: row.get(3)?,
        source: row.get(4)?,
    })
}

#[cfg(feature = "sqlite")]
impl HistoryStore for SqliteStore {
    fn append(&mut self, record: &HistoryRecord) -> Result<()> {
        self.conn
            .execute(
                "INSERT INTO telemetry (mac, field, timestamp_secs, value, source)
                 VALUES (?1, ?2, ?3, ?4, ?5)
                 ON CONFLICT(mac, field, timestamp_secs) DO UPDATE SET
                     value = excluded.value, source = excluded.source",
                rusqlite::params![
                    record.mac.as_str(),
                    record.field,
                    record.timestamp_secs as i64,
                    record.value,
                    record.source,
                ],
            )
            .map_err(|e| Error::Transport(format!("sqlite insert failed: {e}")))?;
        Ok(())
    }

    fn query(&self, query: &HistoryQuery) -> Result<Vec<HistoryRecord>> {
        let mut stmt = self
            .conn
            .prepare(
                "SELECT mac, field, timestamp_secs, value, source FROM telemetry
                 WHERE mac = ?1 AND field = ?2 AND timestamp_secs BETWEEN ?3 AND ?4
                 ORDER BY timestamp_secs DESC LIMIT ?5",
            )
            .map_err(|e| Error::Transport(format!("sqlite query failed: {e}")))?;
        let rows = stmt
            .query_map(
                rusqlite::params![
                    query.mac.as_str(),
                    query.field,
                    query.from_secs as i64,
                    query.to_secs as i64,
                    query.limit as i64,
                ],
                row_to_record,
            )
            .map_err(|e| Error::Transport(format!("sqlite query failed: {e}")))?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row.map_err(|e| Error::Transport(format!("sqlite row failed: {e}")))?);
        }
        out.reverse();
        Ok(out)
    }

    fn latest(&self, mac: &MacAddress) -> Result<Vec<HistoryRecord>> {
        let mut stmt = self
            .conn
            .prepare(
                "SELECT t.mac, t.field, t.timestamp_secs, t.value, t.source
                 FROM telemetry t
                 INNER JOIN (
                     SELECT field, MAX(timestamp_secs) AS ts
                     FROM telemetry WHERE mac = ?1 GROUP BY field
                 ) m ON t.field = m.field AND t.timestamp_secs = m.ts
                 WHERE t.mac = ?1",
            )
            .map_err(|e| Error::Transport(format!("sqlite query failed: {e}")))?;
        let rows = stmt
            .query_map([mac.as_str()], row_to_record)
            .map_err(|e| Error::Transport(format!("sqlite query failed: {e}")))?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row.map_err(|e| Error::Transport(format!("sqlite row failed: {e}")))?);
        }
        Ok(out)
    }

    fn prune(&mut self, before_secs: u64) -> Result<usize> {
        let count = self
            .conn
            .execute(
                "DELETE FROM telemetry WHERE timestamp_secs < ?1",
                [before_secs as i64],
            )
            .map_err(|e| Error::Transport(format!("sqlite prune failed: {e}")))?;
        Ok(count)
    }
}

/// Enforce the firmware frame budget on serialized history payloads.
#[must_use]
pub fn within_frame_budget(payload: &serde_json::Value) -> bool {
    serde_json::to_vec(payload).map_or(false, |bytes| bytes.len() <= MAX_FRAME_BYTES)
}
