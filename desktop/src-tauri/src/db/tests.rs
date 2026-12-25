use super::*;
use crate::domain::report::Report;
use rusqlite::params;

const SEED_DEMO: &str = include_str!("../../../../shared-schema/fixtures/seed_demo.sql");
const EXPECTED_7D: &str = include_str!("../../../../shared-schema/fixtures/expected_report_7d.json");
const EXPECTED_30D: &str = include_str!("../../../../shared-schema/fixtures/expected_report_30d.json");

const START_7D: i64 = 1_798_166_400_000;
const END_7D: i64 = 1_798_766_400_000;
const START_30D: i64 = 1_796_174_400_000;

fn assert_opt_rate(actual: Option<f64>, expected: Option<f64>, label: &str) {
    match (actual, expected) {
        (None, None) => {}
        (Some(a), Some(e)) => assert!((a - e).abs() <= 1e-9, "{label}: {a} != {e}"),
        other => panic!("{label}: option mismatch {other:?}"),
    }
}

fn assert_report_close(actual: &Report, expected: &Report, label: &str) {
    assert_eq!(actual.schema_version, expected.schema_version, "{label} schema");
    assert_eq!(actual.window, expected.window, "{label} window");
    for (name, a, e) in [
        ("desktop", &actual.desktop, &expected.desktop),
        ("android", &actual.android, &expected.android),
        ("overall", &actual.overall, &expected.overall),
    ] {
        assert_eq!(a.focus_ms, e.focus_ms, "{label}.{name}.focus_ms");
        assert_eq!(a.grace_ms, e.grace_ms, "{label}.{name}.grace_ms");
        assert_eq!(a.penalized_ms, e.penalized_ms, "{label}.{name}.penalized_ms");
        assert_opt_rate(a.focus_rate, e.focus_rate, &format!("{label}.{name}.focus_rate"));
        assert_opt_rate(
            a.completion_rate,
            e.completion_rate,
            &format!("{label}.{name}.completion_rate"),
        );
        assert_eq!(a.penalty_points, e.penalty_points, "{label}.{name}.penalty_points");
        assert_eq!(a.completed, e.completed, "{label}.{name}.completed");
        assert_eq!(a.abandoned, e.abandoned, "{label}.{name}.abandoned");
        assert_eq!(a.top_offenders, e.top_offenders, "{label}.{name}.top_offenders");
    }
}

#[test]
fn seed_demo_matches_expected_7d_and_30d_reports() {
    let mut db = Db::open_in_memory().expect("open in-memory db");
    db.conn.execute_batch(SEED_DEMO).expect("apply seed_demo.sql");

    let expected_7d: Report = serde_json::from_str(EXPECTED_7D).expect("parse expected 7d");
    let actual_7d = db.report(7, START_7D, END_7D).expect("build 7d report");
    assert_report_close(&actual_7d, &expected_7d, "7d");

    let expected_30d: Report = serde_json::from_str(EXPECTED_30D).expect("parse expected 30d");
    let actual_30d = db.report(30, START_30D, END_7D).expect("build 30d report");
    assert_report_close(&actual_30d, &expected_30d, "30d");
}

#[test]
fn duplicate_event_id_is_idempotent_and_source_key_is_unique() {
    let mut db = Db::open_in_memory().expect("open in-memory db");
    let now = 1_000_000i64;
    db.ensure_device("win-test", "PC Test", "windows", now).unwrap();
    db.ensure_device("android-test", "Phone Test", "android", now).unwrap();

    let policy = Policy {
        duration_ms: 60_000,
        grace_period_ms: 30_000,
        warning_at_ms: 10_000,
        penalty_points: 5,
        abandon_penalty_points: 20,
        clean_return_ms: 5_000,
        allowed_targets: vec!["code.exe".into()],
    };
    db.start_session(&NewSession {
        id: "sess-test-1",
        task: "Test",
        platform: "windows",
        policy: &policy,
        authority_device_id: "win-test",
        started_at_utc_ms: now,
        started_mono_ms: 100,
        deadline_at_utc_ms: now + 60_000,
        created_at_utc_ms: now,
    })
    .unwrap();

    let first = db
        .ingest_remote_event(
            "evt-remote-1",
            "sess-test-1",
            "android-test",
            1,
            "PEER_SNAPSHOT",
            now + 100,
            12,
            "{}",
        )
        .unwrap();
    let duplicate = db
        .ingest_remote_event(
            "evt-remote-1",
            "sess-test-1",
            "android-test",
            1,
            "PEER_SNAPSHOT",
            now + 100,
            12,
            "{}",
        )
        .unwrap();
    assert_eq!(first, IngestOutcome::Accepted, "first remote event must be accepted");
    assert_eq!(duplicate, IngestOutcome::Duplicate, "duplicate event_id must be ignored");

    db.record_violation(&ViolationInput {
        session_id: "sess-test-1",
        device_id: "win-test",
        platform: "windows",
        app_id: "youtube.exe",
        app_label: Some("YouTube"),
        window_title: None,
        episode_started_at_utc_ms: now + 1_000,
        penalized_at_utc_ms: now + 31_000,
        distraction_ms: 30_000,
        points: 5,
        event_mono_ms: 31_100,
        new_revision: 1,
    })
    .unwrap();

    let (violation_id, source_key, event_id): (String, String, String) = db
        .conn
        .query_row(
            "SELECT violation_id, source_key, event_id FROM penalty_ledger WHERE reason = 'DISTRACTION'",
            [],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )
        .unwrap();
    assert!(source_key.starts_with("violation:"));
    let second_entry = db.conn.execute(
        "INSERT INTO penalty_ledger(entry_id, session_id, device_id, platform, violation_id,
                                   source_key, reason, points, occurred_at_utc_ms, event_id)
         VALUES ('ledger-dup', 'sess-test-1', 'win-test', 'windows', ?1, ?2, 'DISTRACTION', 5, ?3, ?4)",
        params![violation_id, source_key, now + 31_000, event_id],
    );
    assert!(second_entry.is_err(), "UNIQUE(source_key) must reject duplicate ledger entries");
}

#[test]
fn remote_android_violation_and_segment_are_projected_once() {
    let mut db = Db::open_in_memory().expect("open in-memory db");
    let now = 2_000_000i64;
    db.ensure_device("win-test", "PC Test", "windows", now).unwrap();
    db.ensure_device("android-test", "Phone Test", "android", now).unwrap();

    let policy = Policy {
        duration_ms: 300_000,
        grace_period_ms: 30_000,
        warning_at_ms: 10_000,
        penalty_points: 5,
        abandon_penalty_points: 20,
        clean_return_ms: 5_000,
        allowed_targets: vec![],
    };
    db.start_session(&NewSession {
        id: "sess-remote-1",
        task: "Học chung",
        platform: "windows",
        policy: &policy,
        authority_device_id: "win-test",
        started_at_utc_ms: now,
        started_mono_ms: 100,
        deadline_at_utc_ms: now + 300_000,
        created_at_utc_ms: now,
    })
    .unwrap();

    let violation_payload = serde_json::json!({
        "violation_id": "viol-and-remote-1",
        "source_key": "violation:viol-and-remote-1",
        "platform": "android",
        "platform_kind": "DISTRACTION",
        "app_id": "com.google.android.youtube",
        "app_label": "YouTube",
        "episode_started_at_utc_ms": now + 10_000,
        "distraction_ms": 30_000,
        "points": 5
    })
    .to_string();
    let first = db
        .ingest_remote_event(
            "evt-and-remote-1",
            "sess-remote-1",
            "android-test",
            1,
            "VIOLATION_RECORDED",
            now + 40_000,
            40_000,
            &violation_payload,
        )
        .unwrap();
    assert_eq!(first, IngestOutcome::Accepted);

    // Cùng source_key nhưng event_id khác: event thô được nhận, ledger không bị cộng lần 2.
    let duplicate_penalty = db
        .ingest_remote_event(
            "evt-and-remote-2",
            "sess-remote-1",
            "android-test",
            2,
            "VIOLATION_RECORDED",
            now + 40_001,
            40_001,
            &violation_payload,
        )
        .unwrap();
    assert_eq!(duplicate_penalty, IngestOutcome::Accepted);

    let segment_payload = serde_json::json!({
        "phase": "RUNNING",
        "platform": "android",
        "started_at_utc_ms": now + 40_000,
        "ended_at_utc_ms": now + 70_000
    })
    .to_string();
    let segment = db
        .ingest_remote_event(
            "evt-and-remote-3",
            "sess-remote-1",
            "android-test",
            3,
            "FOCUS_SEGMENT_RECORDED",
            now + 70_000,
            70_000,
            &segment_payload,
        )
        .unwrap();
    assert_eq!(segment, IngestOutcome::Accepted);

    let ledger_points: i64 = db
        .conn
        .query_row(
            "SELECT COALESCE(SUM(points), 0) FROM penalty_ledger WHERE platform = 'android'",
            [],
            |row| row.get(0),
        )
        .unwrap();
    assert_eq!(ledger_points, 5, "source_key must prevent double penalty");

    let violation_count: i64 = db
        .conn
        .query_row(
            "SELECT COUNT(*) FROM violations WHERE platform = 'android'",
            [],
            |row| row.get(0),
        )
        .unwrap();
    assert_eq!(violation_count, 1);

    let segment_count: i64 = db
        .conn
        .query_row(
            "SELECT COUNT(*) FROM focus_segments WHERE platform = 'android'",
            [],
            |row| row.get(0),
        )
        .unwrap();
    assert_eq!(segment_count, 1);

    let rejected = db
        .ingest_remote_event(
            "evt-and-remote-4",
            "sess-missing",
            "android-test",
            1,
            "VIOLATION_RECORDED",
            now + 80_000,
            80_000,
            &violation_payload,
        )
        .unwrap();
    assert_eq!(rejected, IngestOutcome::Rejected("SESSION_NOT_FOUND".into()));
}

#[test]
fn remote_android_session_lifecycle_is_materialized_and_reported() {
    let mut db = Db::open_in_memory().expect("open in-memory db");
    let now = 3_000_000i64;
    // Ghép đôi LAN ghi device trước; hub không nhận SESSION_STARTED từ device lạ.
    db.ensure_device("win-hub", "PC Hub", "windows", now).unwrap();
    db.ensure_device("android-phone", "Phone", "android", now).unwrap();

    let start_payload = serde_json::json!({
        "platform": "android",
        "task": "Ôn thi",
        "config": {
            "duration_ms": 300_000,
            "grace_period_ms": 30_000,
            "warning_at_ms": 10_000,
            "penalty_points": 5,
            "abandon_penalty_points": 20,
            "clean_return_ms": 5_000,
            "allowed_targets": ["com.android.notes"]
        },
        "started_at_utc_ms": now,
        "deadline_at_utc_ms": now + 300_000
    })
    .to_string();

    let started = db
        .ingest_remote_event(
            "evt-start-1",
            "sess-and-1",
            "android-phone",
            1,
            "SESSION_STARTED",
            now,
            1_000,
            &start_payload,
        )
        .unwrap();
    assert_eq!(started, IngestOutcome::Accepted);
    let duplicate_start = db
        .ingest_remote_event(
            "evt-start-1",
            "sess-and-1",
            "android-phone",
            1,
            "SESSION_STARTED",
            now,
            1_000,
            &start_payload,
        )
        .unwrap();
    assert_eq!(duplicate_start, IngestOutcome::Duplicate);

    let (state, platform, allowed): (String, String, String) = db
        .conn
        .query_row(
            "SELECT state, platform, allowed_targets_json FROM sessions WHERE id = 'sess-and-1'",
            [],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )
        .unwrap();
    assert_eq!(state, "RUNNING");
    assert_eq!(platform, "android");
    assert_eq!(allowed, "[\"com.android.notes\"]");

    let grace = db
        .ingest_remote_event(
            "evt-grace-1",
            "sess-and-1",
            "android-phone",
            2,
            "PHASE_CHANGED",
            now + 10_000,
            11_000,
            &serde_json::json!({ "from": "RUNNING", "to": "GRACE", "at_utc_ms": now + 10_000 })
                .to_string(),
        )
        .unwrap();
    assert_eq!(grace, IngestOutcome::Accepted);

    let violation = db
        .ingest_remote_event(
            "evt-viol-1",
            "sess-and-1",
            "android-phone",
            3,
            "VIOLATION_RECORDED",
            now + 40_000,
            41_000,
            &serde_json::json!({
                "violation_id": "viol-and-1",
                "source_key": "violation:viol-and-1",
                "platform": "android",
                "platform_kind": "DISTRACTION",
                "app_id": "com.google.android.youtube",
                "app_label": "YouTube",
                "window_title": null,
                "episode_started_at_utc_ms": now + 10_000,
                "distraction_ms": 30_000,
                "points": 5
            })
            .to_string(),
        )
        .unwrap();
    assert_eq!(violation, IngestOutcome::Accepted);

    let (state_after_violation,): (String,) = db
        .conn
        .query_row("SELECT state FROM sessions WHERE id = 'sess-and-1'", [], |row| {
            Ok((row.get(0)?,))
        })
        .unwrap();
    assert_eq!(state_after_violation, "PENALIZED");

    for (event_id, seq, kind, occurred, payload) in [
        (
            "evt-seg-1",
            4,
            "FOCUS_SEGMENT_RECORDED",
            now + 10_000,
            serde_json::json!({
                "platform": "android",
                "phase": "RUNNING",
                "started_at_utc_ms": now,
                "ended_at_utc_ms": now + 10_000
            }),
        ),
        (
            "evt-seg-2",
            5,
            "FOCUS_SEGMENT_RECORDED",
            now + 40_000,
            serde_json::json!({
                "platform": "android",
                "phase": "GRACE",
                "started_at_utc_ms": now + 10_000,
                "ended_at_utc_ms": now + 40_000
            }),
        ),
        (
            "evt-seg-3",
            6,
            "FOCUS_SEGMENT_RECORDED",
            now + 70_000,
            serde_json::json!({
                "platform": "android",
                "phase": "PENALIZED",
                "started_at_utc_ms": now + 40_000,
                "ended_at_utc_ms": now + 70_000
            }),
        ),
        (
            "evt-done-1",
            7,
            "SESSION_COMPLETED",
            now + 300_000,
            serde_json::json!({ "completed_at_utc_ms": now + 300_000 }),
        ),
    ] {
        let outcome = db
            .ingest_remote_event(
                event_id,
                "sess-and-1",
                "android-phone",
                seq,
                kind,
                occurred,
                occurred,
                &payload.to_string(),
            )
            .unwrap();
        assert_eq!(outcome, IngestOutcome::Accepted, "{kind} phải được nhận");
    }

    let report = db.report(7, now - 1_000, now + 600_000).unwrap();
    assert_eq!(report.android.focus_ms, 10_000);
    assert_eq!(report.android.grace_ms, 30_000);
    assert_eq!(report.android.penalized_ms, 30_000);
    assert_opt_rate(report.android.focus_rate, Some(10_000.0 / 70_000.0), "android.focus_rate");
    assert_eq!(report.android.penalty_points, 5);
    assert_eq!(report.android.completed, 1);
    assert_eq!(report.android.abandoned, 0);
    assert_eq!(report.android.top_offenders.len(), 1);
    assert_eq!(report.android.top_offenders[0].app_id, "com.google.android.youtube");
    assert_eq!(report.android.top_offenders[0].penalty_points, 5);
    assert_eq!(report.android.top_offenders[0].distraction_ms, 30_000);
    assert_eq!(report.desktop.penalty_points, 0);
    assert_eq!(report.desktop.focus_rate, None);
    assert_eq!(report.overall.penalty_points, 5);
    assert_eq!(report.overall.completed, 1);
}

#[test]
fn remote_session_started_rejects_unknown_device_and_invalid_payload() {
    let mut db = Db::open_in_memory().expect("open in-memory db");
    let now = 4_000_000i64;
    db.ensure_device("android-phone", "Phone", "android", now).unwrap();

    let payload = serde_json::json!({
        "platform": "android",
        "task": "Học",
        "config": {
            "duration_ms": 60_000,
            "grace_period_ms": 30_000,
            "warning_at_ms": 10_000,
            "penalty_points": 5,
            "abandon_penalty_points": 20,
            "clean_return_ms": 5_000
        },
        "started_at_utc_ms": now,
        "deadline_at_utc_ms": now + 60_000
    })
    .to_string();

    // Thiết bị chưa pair thì không được tạo phiên.
    let unknown = db
        .ingest_remote_event(
            "evt-unk-1",
            "sess-unk",
            "android-unknown",
            1,
            "SESSION_STARTED",
            now,
            1,
            &payload,
        )
        .unwrap();
    assert_eq!(unknown, IngestOutcome::Rejected("DEVICE_NOT_FOUND".into()));

    // Thiếu config: từ chối và rollback, không để lại session/event rác.
    let bad_payload = serde_json::json!({ "task": "Học" }).to_string();
    let invalid = db
        .ingest_remote_event(
            "evt-bad-1",
            "sess-bad",
            "android-phone",
            1,
            "SESSION_STARTED",
            now,
            1,
            &bad_payload,
        )
        .unwrap();
    assert_eq!(invalid, IngestOutcome::Rejected("INVALID_PAYLOAD".into()));

    // session_id rỗng cũng bị từ chối trước khi chạm DB.
    let empty_sid = db
        .ingest_remote_event(
            "evt-empty-1",
            "   ",
            "android-phone",
            1,
            "SESSION_STARTED",
            now,
            1,
            &payload,
        )
        .unwrap();
    assert_eq!(empty_sid, IngestOutcome::Rejected("INVALID_PAYLOAD".into()));

    let session_count: i64 = db
        .conn
        .query_row(
            "SELECT COUNT(*) FROM sessions WHERE id IN ('sess-unk','sess-bad','   ')",
            [],
            |row| row.get(0),
        )
        .unwrap();
    assert_eq!(session_count, 0);
    let event_count: i64 = db
        .conn
        .query_row(
            "SELECT COUNT(*) FROM session_events WHERE event_id IN ('evt-unk-1','evt-bad-1','evt-empty-1')",
            [],
            |row| row.get(0),
        )
        .unwrap();
    assert_eq!(event_count, 0);

    // Phiên Android hợp lệ được materialize nhưng không được coi là phiên local của hub
    // (recovery desktop không được tiếp quản đồng hồ của điện thoại).
    db.ensure_device("win-hub", "PC Hub", "windows", now).unwrap();
    let started = db
        .ingest_remote_event(
            "evt-ok-1",
            "sess-and-active",
            "android-phone",
            1,
            "SESSION_STARTED",
            now,
            1,
            &payload,
        )
        .unwrap();
    assert_eq!(started, IngestOutcome::Accepted);
    assert!(db.active_session("win-hub").unwrap().is_none());
    assert_eq!(
        db.active_session("android-phone").unwrap().map(|r| r.id),
        None,
        "chỉ phiên desktop mới dùng cho recovery desktop"
    );
    assert_eq!(
        db.session_by_id("sess-and-active").unwrap().map(|r| r.platform),
        Some("android".to_string())
    );
}
