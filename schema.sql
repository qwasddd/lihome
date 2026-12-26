-- zControl telemetry history schema (SQLite 3)
CREATE TABLE IF NOT EXISTS telemetry (
    mac            TEXT    NOT NULL,
    field          TEXT    NOT NULL,
    timestamp_secs INTEGER NOT NULL,
    value          REAL    NOT NULL,
    source         TEXT,
    PRIMARY KEY (mac, field, timestamp_secs)
);

CREATE INDEX IF NOT EXISTS idx_telemetry_mac_field_time
    ON telemetry (mac, field, timestamp_secs DESC);

CREATE TABLE IF NOT EXISTS device_cache (
    mac         TEXT PRIMARY KEY,
    kind        TEXT NOT NULL,
    name        TEXT NOT NULL,
    ip          TEXT,
    firmware    TEXT,
    last_seen   INTEGER NOT NULL
);
