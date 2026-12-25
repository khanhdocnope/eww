use std::fs;
use std::path::PathBuf;

use local_focus_guard_lib::domain::report::{build_report, Report, ReportInput, ReportSlice};
use serde_json::Value;

fn shared_schema_path(relative: &str) -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../shared-schema")
        .join(relative)
}

fn assert_opt_rate(actual: Option<f64>, expected: Option<f64>, label: &str) {
    match (actual, expected) {
        (None, None) => {}
        (Some(a), Some(e)) => {
            assert!(
                (a - e).abs() <= 1e-9,
                "{label}: actual {a} vs expected {e}"
            );
        }
        other => panic!("{label}: option mismatch {other:?}"),
    }
}

fn assert_slice_eq(actual: &ReportSlice, expected: &ReportSlice, label: &str) {
    assert_eq!(actual.focus_ms, expected.focus_ms, "{label}.focus_ms");
    assert_eq!(actual.grace_ms, expected.grace_ms, "{label}.grace_ms");
    assert_eq!(
        actual.penalized_ms, expected.penalized_ms,
        "{label}.penalized_ms"
    );
    assert_opt_rate(actual.focus_rate, expected.focus_rate, &format!("{label}.focus_rate"));
    assert_opt_rate(
        actual.completion_rate,
        expected.completion_rate,
        &format!("{label}.completion_rate"),
    );
    assert_eq!(
        actual.penalty_points, expected.penalty_points,
        "{label}.penalty_points"
    );
    assert_eq!(actual.completed, expected.completed, "{label}.completed");
    assert_eq!(actual.abandoned, expected.abandoned, "{label}.abandoned");
    assert_eq!(
        actual.top_offenders, expected.top_offenders,
        "{label}.top_offenders"
    );
}

fn assert_report_eq(actual: &Report, expected: &Report, label: &str) {
    assert_eq!(actual.schema_version, expected.schema_version, "{label}.schema_version");
    assert_eq!(actual.window, expected.window, "{label}.window");
    assert_slice_eq(&actual.desktop, &expected.desktop, &format!("{label}.desktop"));
    assert_slice_eq(&actual.android, &expected.android, &format!("{label}.android"));
    assert_slice_eq(&actual.overall, &expected.overall, &format!("{label}.overall"));
}

#[test]
fn report_matches_shared_vectors() {
    let path = shared_schema_path("test-vectors/report_cases.json");
    let raw = fs::read_to_string(&path).expect("read report_cases.json");
    let root: Value = serde_json::from_str(&raw).expect("parse report_cases.json");
    let cases = root["cases"].as_array().expect("cases array");
    assert!(!cases.is_empty(), "expected non-empty report vectors");

    for case in cases {
        let name = case["name"].as_str().unwrap_or("<unnamed>");
        let days = case["days"].as_u64().expect("days") as u8;
        let start = case["start_utc_ms"].as_i64().expect("start_utc_ms");
        let end = case["end_utc_ms"].as_i64().expect("end_utc_ms");
        let input: ReportInput =
            serde_json::from_value(case["input"].clone()).expect("parse report input");
        let expected: Report =
            serde_json::from_value(case["expected"].clone()).expect("parse expected report");
        let actual = build_report(days, start, end, &input);
        assert_report_eq(&actual, &expected, name);
    }
}
