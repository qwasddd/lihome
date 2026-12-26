use zcontrol_core::{
    Command, DeviceKind, Discovery, Error, Frame, MacAddress, Setting, TimerSlot, parse_topic,
    sensor_topic, set_topic, state_topic, topic_root,
};

fn mac() -> MacAddress {
    MacAddress::parse("B0:F8:93:11:A9:CC").expect("valid test mac")
}

#[test]
fn mac_normalizes_case_and_separators() {
    assert_eq!(mac().as_str(), "b0f89311a9cc");
    assert_eq!(MacAddress::parse("b0f89311a9cc").expect("ok"), mac());
    assert!(matches!(
        MacAddress::parse("b0f89311a9c"),
        Err(Error::InvalidMac(_))
    ));
    assert!(matches!(
        MacAddress::parse("b0f89311a9cczz"),
        Err(Error::InvalidMac(_))
    ));
}

#[test]
fn mqtt_topics_follow_firmware_layout() {
    let m = mac();
    assert_eq!(topic_root(DeviceKind::Ztc1, &m), "device/ztc1/b0f89311a9cc");
    assert_eq!(set_topic(DeviceKind::Ztc1, &m), "device/ztc1/b0f89311a9cc/set");
    assert_eq!(state_topic(DeviceKind::Ztc1, &m), "device/ztc1/b0f89311a9cc/state");
    assert_eq!(sensor_topic(DeviceKind::Ztc1, &m), "device/ztc1/b0f89311a9cc/sensor");
    assert_eq!(
        parse_topic("device/zm1/b0f89311a9cc/sensor"),
        Some((DeviceKind::Zm1, m.clone(), zcontrol_core::protocol::TopicKind::Sensor))
    );
    assert_eq!(parse_topic("device/unknown/b0f89311a9cc/state"), None);
    assert_eq!(parse_topic("device/ztc1/b0f89311a9cc/extra/state"), None);
}

#[test]
fn plug_command_matches_wiki_example() -> Result<(), Error> {
    let m = mac();
    let on = Command::Plug { index: 0, on: true }.encode(&m, DeviceKind::Ztc1)?;
    assert_eq!(on["mac"], "b0f89311a9cc");
    assert_eq!(on["plug_0"]["on"], 1);
    assert!(on.get("cmd").is_none());

    let off = Command::Plug { index: 1, on: false }.encode(&m, DeviceKind::Ztc1)?;
    assert_eq!(off["plug_1"]["on"], 0);
    Ok(())
}

#[test]
fn whitelist_rejects_unsupported_commands_and_values() {
    let m = mac();
    assert!(matches!(
        Command::Plug { index: 0, on: true }.encode(&m, DeviceKind::Zm1),
        Err(Error::RejectedCommand(_))
    ));
    assert!(matches!(
        Command::Brightness(3).encode(&m, DeviceKind::Ztc1),
        Err(Error::RejectedCommand(_))
    ));
    assert!(matches!(
        Command::FanSpeed(2).encode(&m, DeviceKind::Zm1),
        Err(Error::RejectedCommand(_))
    ));
    assert!(matches!(
        Command::Plug { index: 6, on: true }.encode(&m, DeviceKind::Ztc1),
        Err(Error::RejectedCommand(_))
    ));
    assert!(matches!(
        Command::Plug { index: 2, on: true }.encode(&m, DeviceKind::Zdc1),
        Err(Error::RejectedCommand(_))
    ));
    assert!(matches!(
        Command::Query("cmd").encode(&m, DeviceKind::Ztc1),
        Err(Error::RejectedCommand(_))
    ));
    assert!(matches!(
        Command::PowerCalibration(f32::NAN).encode(&m, DeviceKind::Ztc1),
        Err(Error::RejectedCommand(_))
    ));
    assert!(matches!(
        Command::PlugName {
            index: 0,
            name: "x".repeat(33)
        }
        .encode(&m, DeviceKind::Ztc1),
        Err(Error::RejectedCommand(_))
    ));
}

#[test]
fn query_and_setting_frames() -> Result<(), Error> {
    let m = mac();
    let query = Command::Query("version").encode(&m, DeviceKind::Ztc1)?;
    assert_eq!(query, serde_json::json!({"mac": "b0f89311a9cc", "version": null}));

    let setting = Command::Setting(Setting {
        name: Some("客厅主排插".to_owned()),
        mqtt_uri: Some("mqtt.local".to_owned()),
        mqtt_port: Some(1883),
        ota_url: Some("http://192.168.43.119/fw.bin".to_owned()),
        ..Setting::default()
    })
    .encode(&m, DeviceKind::Ztc1)?;
    assert_eq!(setting["setting"]["mqtt_port"], 1883);
    assert_eq!(setting["setting"]["ota"], "http://192.168.43.119/fw.bin");

    let bad_ota = Command::Setting(Setting {
        ota_url: Some("http://user@host/fw.bin".to_owned()),
        ..Setting::default()
    })
    .encode(&m, DeviceKind::Ztc1);
    assert!(matches!(bad_ota, Err(Error::RejectedCommand(_))));
    Ok(())
}

#[test]
fn zm1_report_interval_is_encoded_and_validated() -> Result<(), Error> {
    let m = mac();
    let frame = Command::Interval(30).encode(&m, DeviceKind::Zm1)?;
    assert_eq!(
        frame,
        serde_json::json!({"mac": "b0f89311a9cc", "interval": 30})
    );
    // `null` queries the current value; the device answers with its stored interval.
    let query = Command::Query("interval").encode(&m, DeviceKind::Zm1)?;
    assert_eq!(
        query,
        serde_json::json!({"mac": "b0f89311a9cc", "interval": null})
    );

    assert!(matches!(
        Command::Interval(0).encode(&m, DeviceKind::Zm1),
        Err(Error::RejectedCommand(_))
    ));
    assert!(matches!(
        Command::Interval(3601).encode(&m, DeviceKind::Zm1),
        Err(Error::RejectedCommand(_))
    ));
    assert!(matches!(
        Command::Interval(30).encode(&m, DeviceKind::Ztc1),
        Err(Error::RejectedCommand(_))
    ));
    Ok(())
}

#[test]
fn timer_slot_requires_complete_valid_fields() -> Result<(), Error> {
    let m = mac();
    let slot = TimerSlot {
        plug: 0,
        index: 0,
        hour: 12,
        minute: 59,
        repeat: 127,
        action: true,
        on: true,
    };
    let frame = Command::Timer(slot).encode(&m, DeviceKind::Ztc1)?;
    let task = &frame["plug_0"]["setting"]["task_0"];
    assert_eq!(task["hour"], 12);
    assert_eq!(task["minute"], 59);
    assert_eq!(task["repeat"], 127);
    assert_eq!(task["action"], 1);
    assert_eq!(task["on"], 1);

    let invalid = TimerSlot {
        repeat: 128,
        ..slot
    };
    assert!(matches!(
        Command::Timer(invalid).encode(&m, DeviceKind::Ztc1),
        Err(Error::RejectedCommand(_))
    ));
    Ok(())
}

#[test]
fn frame_decode_flattens_telemetry() -> Result<(), Error> {
    let raw = r#"{
        "name":"zTC1_1234",
        "mac":"1234567890ab",
        "power":"4.2",
        "total_time":80396,
        "plug_0":{"name":"插口1","on":1},
        "version":"v1.3.0",
        "ip":"192.168.0.1",
        "setting":{"name":"zTC1"}
    }"#
    .as_bytes();
    let frame = Frame::decode(raw, DeviceKind::Ztc1)?;
    assert_eq!(frame.mac.as_str(), "1234567890ab");
    assert_eq!(frame.version.as_deref(), Some("v1.3.0"));
    let telemetry = frame.telemetry();
    assert_eq!(telemetry["power"], "4.2");
    assert_eq!(telemetry["total_time"], 80396);
    assert_eq!(telemetry["name"], "zTC1_1234");
    assert_eq!(telemetry["plug_0.on"], 1);
    assert!(!telemetry.contains_key("setting"));
    Ok(())
}

#[test]
fn frame_rejects_uppercase_or_missing_mac() {
    assert!(Frame::decode(br#"{"mac":"B0F89311A9CC"}"#, DeviceKind::Ztc1).is_err());
    assert!(Frame::decode(br#"{"power":"4.2"}"#, DeviceKind::Ztc1).is_err());
}

#[test]
fn discovery_roundtrip() -> Result<(), Error> {
    let reply = br#"{
        "name":"zTC1_1234","type":1,"type_name":"zTC1",
        "mac":"1234567890ab","ip":"192.168.0.1"
    }"#;
    let d = Discovery::decode(reply)?;
    assert_eq!(d.kind, DeviceKind::Ztc1);
    assert_eq!(d.name, "zTC1_1234");
    assert_eq!(d.ip.as_deref(), Some("192.168.0.1"));

    assert!(zcontrol_core::protocol::is_discovery_request(
        br#"{"cmd":"device report"}"#
    ));
    assert!(!zcontrol_core::protocol::is_discovery_request(reply));
    Ok(())
}

#[test]
fn s3_esphome_strip_speaks_zcontrol_dialect() -> Result<(), Error> {
    let m = MacAddress::parse("a4cf12ab34cd")?;
    let d = Discovery::decode(
        br#"{"type_name":"S3","mac":"a4cf12ab34cd","name":"S3 \u6392\u63d2","ip":"192.168.1.88"}"#,
    )?;
    assert_eq!(d.kind, DeviceKind::S3);
    assert_eq!(d.name, "S3 排插");
    assert_eq!(d.ip.as_deref(), Some("192.168.1.88"));

    assert_eq!(zcontrol_core::protocol::socket_count(DeviceKind::S3), 1);
    assert_eq!(set_topic(DeviceKind::S3, &m), "device/s3/a4cf12ab34cd/set");
    assert_eq!(
        parse_topic("device/s3/a4cf12ab34cd/state"),
        Some((DeviceKind::S3, m.clone(), zcontrol_core::protocol::TopicKind::State))
    );
    assert_eq!(
        Command::Plug { index: 0, on: true }.encode(&m, DeviceKind::S3)?,
        serde_json::json!({"mac": "a4cf12ab34cd", "plug_0": {"on": 1}})
    );
    assert!(matches!(
        Command::Plug { index: 1, on: true }.encode(&m, DeviceKind::S3),
        Err(Error::RejectedCommand(_))
    ));
    assert!(matches!(
        Command::Brightness(2).encode(&m, DeviceKind::S3),
        Err(Error::RejectedCommand(_))
    ));

    let frame = Frame::decode(
        br#"{"mac":"a4cf12ab34cd","plug_0":{"on":1},"power":35.5,"voltage":220.1,"current":0.16,"energy":12.3,"alarm_ln_reverse":0,"alarm_no_ground":1}"#,
        DeviceKind::S3,
    )?;
    let telemetry = frame.telemetry();
    assert_eq!(telemetry["plug_0.on"], 1);
    assert_eq!(telemetry["power"], 35.5);
    assert_eq!(telemetry["voltage"], 220.1);
    assert_eq!(telemetry["alarm_no_ground"], 1);
    Ok(())
}

#[test]
fn zm1_firmware_field_aliases_normalize_to_numeric_telemetry() -> Result<(), Error> {
    // Exact sensor format string observed in zM1 v0.1.4 ota.bin:
    // {"mac":"%s","temperature":"%d.%d","humidity":"%d.%d","formaldehyde":"%d.%02d","PM25":"%d"}
    let frame = Frame::decode(
        br#"{"mac":"b0f8931daaf3","temperature":"23.5","humidity":"46.0","formaldehyde":"0.03","PM25":"12"}"#,
        DeviceKind::Zm1,
    )?;
    let telemetry = frame.telemetry();
    assert_eq!(telemetry["pm25"], serde_json::json!(12.0));
    assert_eq!(telemetry["hcho"], serde_json::json!(0.03));
    assert_eq!(telemetry["temperature"], "23.5");
    assert!(!telemetry.contains_key("PM25"));
    assert!(!telemetry.contains_key("formaldehyde"));

    // Nested za1 linkage thresholds keep their original (x100) wire semantics.
    let linkage = Frame::decode(
        br#"{"mac":"b0f8931daaf3","za1":{"PM25":[3,4,5],"formaldehyde":[6,7,8]}}"#,
        DeviceKind::Zm1,
    )?;
    let nested = linkage.telemetry();
    assert_eq!(nested["za1.PM25"], serde_json::json!([3, 4, 5]));
    assert_eq!(nested["za1.formaldehyde"], serde_json::json!([6, 7, 8]));

    // Discovery reply may omit type_name and only carry type=4.
    let d = Discovery::decode(br#"{"name":"zM1_AAF3","type":4,"mac":"b0f8931daaf3","ip":"192.168.1.117"}"#)?;
    assert_eq!(d.kind, DeviceKind::Zm1);
    Ok(())
}
