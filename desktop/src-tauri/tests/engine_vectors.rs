use std::fs;
use std::path::PathBuf;

use local_focus_guard_lib::domain::{Engine, Offender, Phase, Policy};
use serde_json::Value;

fn shared_schema_path(relative: &str) -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../shared-schema")
        .join(relative)
}

fn parse_phase(raw: &str) -> Phase {
    match raw {
        "IDLE" => Phase::Idle,
        "RUNNING" => Phase::Running,
        "GRACE" => Phase::Grace,
        "PENALIZED" => Phase::Penalized,
        "ABANDONED" => Phase::Abandoned,
        "COMPLETED" => Phase::Completed,
        other => panic!("unknown phase in vector: {other}"),
    }
}

#[test]
fn engine_matches_shared_state_machine_vectors() {
    let path = shared_schema_path("test-vectors/state_machine_cases.json");
    let raw = fs::read_to_string(&path).expect("read state_machine_cases.json");
    let root: Value = serde_json::from_str(&raw).expect("parse state_machine_cases.json");
    let cases = root["cases"].as_array().expect("cases array");
    assert!(!cases.is_empty(), "expected non-empty vectors");

    for case in cases {
        let name = case["name"].as_str().unwrap_or("<unnamed>");
        let policy: Policy =
            serde_json::from_value(case["policy"].clone()).expect("parse policy in vector");
        let mut engine = Engine::start(policy, 0);
        let steps = case["steps"].as_array().expect("steps array");

        for (index, step) in steps.iter().enumerate() {
            let op = step["op"].as_str().expect("step.op");
            let at_ms = step["at_ms"].as_u64().expect("step.at_ms");
            let offending = step["offending"].as_str().map(|app_id| Offender {
                app_id: app_id.to_string(),
                app_label: Some(app_id.to_string()),
                window_title: None,
            });

            let effects = match op {
                "tick" => engine.tick(at_ms, offending),
                "abandon" => {
                    let confirmed = step["confirmed"].as_bool().unwrap_or(false);
                    engine.abandon(at_ms, confirmed)
                }
                other => panic!("{name} step {index}: unknown op {other}"),
            };

            let expect_phase = parse_phase(step["expect_phase"].as_str().expect("expect_phase"));
            assert_eq!(
                engine.phase, expect_phase,
                "{name} step {index} ({op}@{at_ms}): phase mismatch"
            );

            let actual_kinds: Vec<String> = effects.iter().map(|e| e.kind()).collect();
            let expect_kinds: Vec<String> =
                serde_json::from_value(step["expect_effects"].clone()).expect("expect_effects");
            assert_eq!(
                actual_kinds, expect_kinds,
                "{name} step {index} ({op}@{at_ms}): effects mismatch"
            );
        }
    }
}
