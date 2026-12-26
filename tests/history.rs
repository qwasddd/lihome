use zcontrol_core::{
    Controller, DeviceKind, Frame, HistoryQuery, HistoryRange, HistoryRecord, HistoryStore,
    Inbound, MacAddress, MemoryStore,
};

fn mac() -> MacAddress {
    MacAddress::parse("b4e2d0093b1a").expect("valid mac")
}

#[test]
fn range_codes_and_bounds() {
    assert_eq!(HistoryRange::from_code("24h"), Some(HistoryRange::Hours(24)));
    assert_eq!(HistoryRange::from_code("7d"), Some(HistoryRange::Days(7)));
    assert_eq!(HistoryRange::from_code("30d"), Some(HistoryRange::Days(30)));
    assert_eq!(HistoryRange::from_code("all"), Some(HistoryRange::All));
    assert_eq!(HistoryRange::from_code("1y"), None);
    assert_eq!(HistoryRange::Hours(24).from_secs(100_000), 13_600);
    assert_eq!(HistoryRange::All.from_secs(100_000), 0);
}

#[test]
fn memory_store_append_query_latest_prune() -> Result<(), zcontrol_core::Error> {
    let mut store = MemoryStore::new();
    let m = mac();
    for (ts, value) in [(100, 21.0), (200, 22.5), (300, 24.0)] {
        store.append(&HistoryRecord {
            mac: m.clone(),
            field: "temperature".to_owned(),
            timestamp_secs: ts,
            value,
            source: Some("sensor".to_owned()),
        })?;
    }
    store.append(&HistoryRecord {
        mac: m.clone(),
        field: "humidity".to_owned(),
        timestamp_secs: 300,
        value: 46.0,
        source: None,
    })?;
    // Duplicate (mac, field, timestamp) replaces the value.
    store.append(&HistoryRecord {
        mac: m.clone(),
        field: "temperature".to_owned(),
        timestamp_secs: 200,
        value: 23.0,
        source: None,
    })?;
    assert_eq!(store.len(), 4);

    let query = HistoryQuery::new(m.clone(), "temperature", HistoryRange::All, 1000);
    let rows = store.query(&query)?;
    assert_eq!(rows.len(), 3);
    assert!((rows[1].value - 23.0).abs() < f64::EPSILON);
    assert_eq!(rows[0].timestamp_secs, 100);

    let bounded = HistoryQuery {
        from_secs: 200,
        to_secs: 300,
        limit: 1,
        ..query
    };
    let rows = store.query(&bounded)?;
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].timestamp_secs, 300);

    let latest = store.latest(&m)?;
    assert_eq!(latest.len(), 2);
    assert_eq!(store.prune(200)?, 1);
    assert_eq!(store.len(), 3);
    Ok(())
}

#[test]
fn controller_persists_ingested_samples() -> Result<(), zcontrol_core::Error> {
    let mut ctrl = Controller::new();
    let m = mac();
    ctrl.register(m.clone(), DeviceKind::Zm1, None);
    ctrl.attach_store(Box::new(MemoryStore::new()))?;
    assert!(ctrl.has_store());

    let raw = br#"{"name":"zM1_1234","mac":"b4e2d0093b1a","temperature":"24.6","humidity":46,"pm25":18}"#;
    ctrl.ingest(Inbound::Sensor(Frame::decode(raw, DeviceKind::Zm1)?))?;

    let query = HistoryQuery::new(m.clone(), "temperature", HistoryRange::All, u64::MAX / 2);
    let rows = ctrl.history_from_store(&query)?;
    assert_eq!(rows.len(), 1);
    assert!((rows[0].value - 24.6).abs() < f64::EPSILON);
    assert_eq!(rows[0].source.as_deref(), Some("sensor"));
    Ok(())
}

#[cfg(feature = "sqlite")]
#[test]
fn sqlite_store_roundtrip() -> Result<(), zcontrol_core::Error> {
    use zcontrol_core::SqliteStore;
    let mut store = SqliteStore::in_memory()?;
    let m = mac();
    let mut device = zcontrol_core::DeviceState::new(m.clone(), DeviceKind::Zm1);
    device.name = "悟空空气检测仪".to_owned();
    store.upsert_device(&device)?;
    assert_eq!(store.cached_devices()?.len(), 1);

    for ts in [100, 200, 300] {
        store.append(&HistoryRecord {
            mac: m.clone(),
            field: "pm25".to_owned(),
            timestamp_secs: ts,
            value: (ts / 10) as f64,
            source: Some("sensor".to_owned()),
        })?;
    }
    let query = HistoryQuery::new(m.clone(), "pm25", HistoryRange::All, 1000);
    assert_eq!(store.query(&query)?.len(), 3);
    assert_eq!(store.latest(&m)?.len(), 1);
    assert_eq!(store.prune(200)?, 1);
    Ok(())
}
