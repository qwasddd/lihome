use zcontrol_core::{
    Command, Controller, DeviceKind, Discovery, Error, Frame, Inbound, MacAddress, TransportMode,
};

fn mac() -> MacAddress {
    MacAddress::parse("d0bae4618552").expect("valid mac")
}

#[test]
fn registry_and_pending_command() -> Result<(), Error> {
    let mut ctrl = Controller::new();
    assert_eq!(ctrl.mode(), TransportMode::Offline);
    let m = mac();

    let state = ctrl.register(m.clone(), DeviceKind::Ztc1, Some("客厅主排插".to_owned()));
    assert_eq!(state.name, "客厅主排插");
    assert!(!state.online);

    assert_eq!(
        ctrl.command_topic(&m)?,
        "device/ztc1/d0bae4618552/set"
    );
    let (topic, payload) = ctrl.pending_command(&m, Command::Plug { index: 2, on: true })?;
    assert_eq!(topic, "device/ztc1/d0bae4618552/set");
    assert_eq!(payload["plug_2"]["on"], 1);

    assert!(matches!(
        ctrl.pending_command(&MacAddress::parse("000000000001")?, Command::Restart),
        Err(Error::DeviceNotFound(_))
    ));
    Ok(())
}

#[test]
fn ingest_discovery_and_sensor_updates_state_and_history() -> Result<(), Error> {
    let mut ctrl = Controller::new();
    let m = mac();
    let discovered = ctrl.ingest(Inbound::Discovery(Discovery {
        mac: m.clone(),
        kind: DeviceKind::Ztc1,
        name: "zTC1_d0ba".to_owned(),
        ip: Some("192.168.1.42".to_owned()),
    }))?;
    assert_eq!(discovered, m);
    let device = ctrl.device(&m).expect("auto registered");
    assert!(device.online);
    assert_eq!(device.ip.as_deref(), Some("192.168.1.42"));
    assert_eq!(device.name, "斐讯智能排插 TC1");

    let sensor = br#"{"mac":"d0bae4618552","power":"4.2","total_time":80396}"#;
    ctrl.ingest(Inbound::Sensor(Frame::decode(sensor, DeviceKind::Ztc1)?))?;
    let powered = br#"{"mac":"d0bae4618552","power":"9.8","total_time":80400}"#;
    ctrl.ingest(Inbound::Sensor(Frame::decode(powered, DeviceKind::Ztc1)?))?;
    // Identical consecutive samples are deduplicated.
    ctrl.ingest(Inbound::Sensor(Frame::decode(powered, DeviceKind::Ztc1)?))?;

    let power = ctrl.history(&m, "power");
    assert_eq!(power.len(), 2);
    assert!((power[0].value - 4.2).abs() < f64::EPSILON);
    assert!((power[1].value - 9.8).abs() < f64::EPSILON);
    assert_eq!(ctrl.device(&m).expect("device").telemetry["power"], "9.8");
    assert_eq!(ctrl.history(&m, "temperature").len(), 0);
    Ok(())
}

#[tokio::test]
async fn offline_command_reports_transport_error_after_validation() -> Result<(), Error> {
    let mut ctrl = Controller::new();
    let m = mac();
    ctrl.register(m.clone(), DeviceKind::Ztc1, None);
    assert!(matches!(
        ctrl.command(&m, Command::Plug { index: 0, on: true }).await,
        Err(Error::Transport(_))
    ));
    // Capability check still runs before transport check.
    assert!(matches!(
        ctrl.command(&m, Command::Brightness(2)).await,
        Err(Error::RejectedCommand(_))
    ));
    // zM1 accepts `interval`; validation passes and only the absent transport fails.
    ctrl.register(m.clone(), DeviceKind::Zm1, None);
    assert!(matches!(
        ctrl.command(&m, Command::Interval(30)).await,
        Err(Error::Transport(_))
    ));
    assert!(matches!(
        ctrl.command(&m, Command::Interval(0)).await,
        Err(Error::RejectedCommand(_))
    ));
    Ok(())
}

#[test]
fn expire_stale_marks_silent_devices_offline() -> Result<(), Error> {
    let mut ctrl = Controller::new();
    let m = mac();
    ctrl.ingest(Inbound::Udp(Frame::decode(
        br#"{"mac":"d0bae4618552","power":"1.0"}"#,
        DeviceKind::Ztc1,
    )?))?;
    assert!(ctrl.device(&m).expect("device").online);
    assert_eq!(ctrl.expire_stale(600), 0);
    assert_eq!(ctrl.expire_stale(0), 1);
    assert!(!ctrl.device(&m).expect("device").online);
    assert_eq!(ctrl.remove(&m).expect("removed").mac, m);
    assert!(ctrl.devices().is_empty());
    assert!(ctrl.history(&m, "power").is_empty());
    Ok(())
}

#[test]
fn discovery_frame_is_broadcast_request() {
    assert_eq!(
        Controller::discovery_frame(),
        serde_json::json!({"cmd": "device report"})
    );
}

/// Regression: the Android app's background poll keeps a UDP socket bound on
/// 10181; scanning must reuse that socket instead of trying to bind it again.
#[tokio::test]
async fn discovery_reuses_bound_udp_socket() -> Result<(), Box<dyn std::error::Error>> {
    use std::time::Duration;
    use tokio::net::UdpSocket;

    let mut ctrl = Controller::with_udp().await?;
    let device = UdpSocket::bind(("0.0.0.0", 10182)).await?;

    ctrl.broadcast(&Controller::discovery_frame()).await?;
    let mut buf = [0_u8; 1024];
    let (len, from) = tokio::time::timeout(Duration::from_secs(3), device.recv_from(&mut buf))
        .await
        .expect("discovery broadcast arrives")?;
    assert_eq!(&buf[..len], br#"{"cmd":"device report"}"#);

    let reply = br#"{"name":"zTC1_1234","type":1,"type_name":"zTC1","mac":"1234567890ab","ip":"192.168.0.1"}"#;
    device.send_to(reply, from).await?;

    let inbound = tokio::time::timeout(Duration::from_secs(3), ctrl.next_inbound())
        .await
        .expect("discovery reply arrives")?;
    assert!(matches!(inbound, Inbound::Discovery(_)));
    assert_eq!(ctrl.devices().len(), 1);
    assert!(ctrl.devices()[0].online);
    Ok(())
}

#[test]
fn s3_telemetry_records_energy_and_meter_fields() -> Result<(), Error> {
    use serde_json::json;

    let mut ctrl = Controller::new();
    let m = MacAddress::parse("a4cf12ab34cd")?;
    ctrl.ingest(Inbound::Discovery(Discovery {
        mac: m.clone(),
        kind: DeviceKind::S3,
        name: "S3 排插".to_owned(),
        ip: Some("192.168.1.88".to_owned()),
    }))?;
    let state = ctrl.device(&m).expect("S3 registered");
    assert_eq!(state.kind, DeviceKind::S3);
    assert_eq!(state.name, "S3 智能排插");

    let report = br#"{"mac":"a4cf12ab34cd","plug_0":{"on":1},"power":35.5,"voltage":220.1,"current":0.16,"energy":12.3}"#;
    ctrl.ingest(Inbound::State(Frame::decode(report, DeviceKind::S3)?))?;
    let state = ctrl.device(&m).expect("S3 state");
    assert_eq!(state.telemetry["plug_0.on"], json!(1));
    assert_eq!(state.telemetry["power"], json!(35.5));
    assert_eq!(state.telemetry["voltage"], json!(220.1));
    assert_eq!(state.telemetry["current"], json!(0.16));
    assert_eq!(state.telemetry["energy"], json!(12.3));
    assert_eq!(ctrl.history(&m, "power").len(), 1);
    assert_eq!(ctrl.history(&m, "voltage").len(), 1);
    assert_eq!(ctrl.history(&m, "current").len(), 1);
    assert_eq!(ctrl.history(&m, "energy").len(), 1);
    Ok(())
}

#[test]
fn zm1_uses_canonical_display_name_and_records_air_quality_history() -> Result<(), Error> {
    let m = MacAddress::parse("b0f8931daaf3")?;
    let mut ctrl = Controller::new();
    ctrl.ingest(Inbound::Discovery(Discovery {
        mac: m.clone(),
        kind: DeviceKind::Zm1,
        name: "zM1_AAF3".to_owned(),
        ip: Some("192.168.1.117".to_owned()),
    }))?;
    assert_eq!(ctrl.device(&m).expect("zm1").name, "斐讯空气检测仪");

    let sensor = br#"{"mac":"b0f8931daaf3","temperature":"23.5","humidity":"46.0","formaldehyde":"0.03","PM25":"12"}"#;
    ctrl.ingest(Inbound::Sensor(Frame::decode(sensor, DeviceKind::Zm1)?))?;
    let state = ctrl.device(&m).expect("zm1 state");
    assert_eq!(state.name, "斐讯空气检测仪");
    assert_eq!(state.telemetry["pm25"], serde_json::json!(12.0));
    assert_eq!(state.telemetry["hcho"], serde_json::json!(0.03));
    assert_eq!(ctrl.history(&m, "pm25").len(), 1);
    assert_eq!(ctrl.history(&m, "hcho").len(), 1);

    // A user-customized name is not overwritten by the firmware default.
    ctrl.register(m.clone(), DeviceKind::Zm1, Some("卧室检测仪".to_owned()));
    ctrl.ingest(Inbound::Discovery(Discovery {
        mac: m.clone(),
        kind: DeviceKind::Zm1,
        name: "zM1_AAF3".to_owned(),
        ip: None,
    }))?;
    assert_eq!(ctrl.device(&m).expect("zm1").name, "卧室检测仪");
    Ok(())
}

#[test]
fn all_device_kinds_map_default_names_to_chinese_labels() -> Result<(), Error> {
    let kinds = [
        DeviceKind::Ztc1,
        DeviceKind::Zdc1,
        DeviceKind::Zm1,
        DeviceKind::Za1,
        DeviceKind::Zs7,
        DeviceKind::Zmops,
        DeviceKind::Zrgbw,
        DeviceKind::ButtonMate,
        DeviceKind::Zclock,
        DeviceKind::S3,
    ];
    for kind in kinds {
        let label = kind.display_name();
        assert!(!label.is_ascii(), "display name must be Chinese for {kind:?}");
        let firmware_default = format!("{}_{}", kind.code(), "ABCD");
        assert_eq!(kind.canonical_name(&firmware_default), label);
        assert_eq!(kind.canonical_name(""), label);
        // A user-customized label is preserved verbatim.
        assert_eq!(kind.canonical_name("客厅设备"), "客厅设备");
        let state = zcontrol_core::DeviceState::new(mac(), kind);
        assert_eq!(state.name, label);
    }
    assert_eq!(DeviceKind::Zclock.display_name(), "数码管时钟");
    assert_eq!(DeviceKind::Ztc1.display_name(), "斐讯智能排插 TC1");
    assert_eq!(DeviceKind::S3.display_name(), "S3 智能排插");
    Ok(())
}

#[test]
fn provisioning_guides_exist_for_every_device_kind() -> Result<(), Error> {
    let kinds = [
        DeviceKind::Ztc1,
        DeviceKind::Zdc1,
        DeviceKind::Zm1,
        DeviceKind::Za1,
        DeviceKind::Zs7,
        DeviceKind::Zmops,
        DeviceKind::Zrgbw,
        DeviceKind::ButtonMate,
        DeviceKind::Zclock,
        DeviceKind::S3,
    ];
    for kind in kinds {
        let guide = zcontrol_core::guide_for(kind);
        assert_eq!(guide.len(), 6, "guide length for {kind:?}");
        assert!(guide.iter().all(|step| !step.title.is_empty() && !step.detail.is_empty()));
        let text: String = guide.iter().map(|step| step.detail).collect();
        assert!(text.contains("192.168"), "{kind:?} guide should mention the portal");
    }
    // Firmware-specific hints ported from the original client.
    let ztc1: String = zcontrol_core::guide_for(DeviceKind::Ztc1)
        .iter()
        .map(|s| s.detail)
        .collect();
    assert!(ztc1.contains("zTC1_XXXX"));
    let zm1: String = zcontrol_core::guide_for(DeviceKind::Zm1)
        .iter()
        .map(|s| s.detail)
        .collect();
    assert!(zm1.contains("zM1_XXXX"));
    assert!(zm1.contains("15 秒"));
    let zs7: String = zcontrol_core::guide_for(DeviceKind::Zs7)
        .iter()
        .map(|s| s.detail)
        .collect();
    assert!(zs7.contains("zS7_XXXX"));
    let zclock: String = zcontrol_core::guide_for(DeviceKind::Zclock)
        .iter()
        .map(|s| s.detail)
        .collect();
    assert!(zclock.contains("zClock_XXXX"));
    let s3: String = zcontrol_core::guide_for(DeviceKind::S3)
        .iter()
        .map(|s| s.detail)
        .collect();
    assert!(s3.contains("10181"));
    assert_eq!(zcontrol_core::guide_for_code("zM1")?.len(), 6);
    assert_eq!(zcontrol_core::guide_for_code("s3")?.len(), 6);
    assert!(zcontrol_core::guide_for_code("nope").is_err());
    Ok(())
}
