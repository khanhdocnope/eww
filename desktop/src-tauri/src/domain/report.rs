use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct ReportWindow {
    pub days: u8,
    pub start_utc_ms: i64,
    pub end_utc_ms: i64,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct OffenderRow {
    pub platform: String,
    pub app_id: String,
    pub app_label: Option<String>,
    pub count: i64,
    pub penalty_points: i64,
    pub distraction_ms: i64,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct ReportSlice {
    pub focus_ms: i64,
    pub grace_ms: i64,
    pub penalized_ms: i64,
    pub focus_rate: Option<f64>,
    pub completion_rate: Option<f64>,
    pub penalty_points: i64,
    pub completed: i64,
    pub abandoned: i64,
    pub top_offenders: Vec<OffenderRow>,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct Report {
    pub schema_version: u8,
    pub window: ReportWindow,
    pub desktop: ReportSlice,
    pub android: ReportSlice,
    pub overall: ReportSlice,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct SegmentRow {
    pub platform: String,
    pub phase: String,
    pub started_at_utc_ms: i64,
    pub ended_at_utc_ms: i64,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct LedgerRow {
    pub platform: String,
    pub points: i64,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct ViolationRow {
    pub platform: String,
    pub app_id: String,
    pub app_label: Option<String>,
    pub distraction_ms: i64,
    pub points: i64,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct OutcomeRow {
    pub platform: String,
    pub state: String,
}

#[derive(Clone, Debug, Serialize, Deserialize, Default, PartialEq)]
pub struct ReportInput {
    pub segments: Vec<SegmentRow>,
    pub ledger: Vec<LedgerRow>,
    pub violations: Vec<ViolationRow>,
    pub outcomes: Vec<OutcomeRow>,
}

pub fn build_slice(
    platform: Option<&str>,
    start_utc_ms: i64,
    end_utc_ms: i64,
    input: &ReportInput,
) -> ReportSlice {
    let matches = |p: &str| platform.map_or(true, |want| want == p);

    let mut focus_ms = 0i64;
    let mut grace_ms = 0i64;
    let mut penalized_ms = 0i64;

    for seg in input.segments.iter().filter(|s| matches(&s.platform)) {
        let a = seg.started_at_utc_ms.max(start_utc_ms);
        let b = seg.ended_at_utc_ms.min(end_utc_ms);
        let ms = (b - a).max(0);
        match seg.phase.as_str() {
            "RUNNING" => focus_ms += ms,
            "GRACE" => grace_ms += ms,
            "PENALIZED" => penalized_ms += ms,
            _ => {}
        }
    }

    let active = focus_ms + grace_ms + penalized_ms;
    let focus_rate = (active > 0).then(|| focus_ms as f64 / active as f64);

    let penalty_points: i64 = input
        .ledger
        .iter()
        .filter(|l| matches(&l.platform))
        .map(|l| l.points)
        .sum();

    let mut completed = 0i64;
    let mut abandoned = 0i64;
    for row in input.outcomes.iter().filter(|o| matches(&o.platform)) {
        match row.state.as_str() {
            "COMPLETED" => completed += 1,
            "ABANDONED" => abandoned += 1,
            _ => {}
        }
    }
    let total_outcomes = completed + abandoned;
    let completion_rate = (total_outcomes > 0).then(|| completed as f64 / total_outcomes as f64);

    let mut grouped: BTreeMap<(String, String), OffenderRow> = BTreeMap::new();
    for v in input
        .violations
        .iter()
        .filter(|v| matches(&v.platform))
    {
        if v.app_id.is_empty() {
            continue;
        }
        let key = (v.platform.clone(), v.app_id.clone());
        let entry = grouped.entry(key).or_insert_with(|| OffenderRow {
            platform: v.platform.clone(),
            app_id: v.app_id.clone(),
            app_label: v.app_label.clone(),
            count: 0,
            penalty_points: 0,
            distraction_ms: 0,
        });
        entry.count += 1;
        entry.penalty_points += v.points;
        entry.distraction_ms += v.distraction_ms;
        if entry.app_label.as_deref().map_or(true, str::is_empty) {
            if let Some(label) = v.app_label.as_deref().filter(|l| !l.is_empty()) {
                entry.app_label = Some(label.to_string());
            }
        }
    }
    let mut top: Vec<OffenderRow> = grouped.into_values().collect();
    top.sort_by(|a, b| {
        b.penalty_points
            .cmp(&a.penalty_points)
            .then_with(|| b.count.cmp(&a.count))
            .then_with(|| b.distraction_ms.cmp(&a.distraction_ms))
            .then_with(|| {
                let al = a
                    .app_label
                    .as_deref()
                    .filter(|l| !l.is_empty())
                    .unwrap_or(&a.app_id);
                let bl = b
                    .app_label
                    .as_deref()
                    .filter(|l| !l.is_empty())
                    .unwrap_or(&b.app_id);
                al.cmp(bl)
                    .then_with(|| a.platform.cmp(&b.platform))
                    .then_with(|| a.app_id.cmp(&b.app_id))
            })
    });
    top.truncate(10);

    ReportSlice {
        focus_ms,
        grace_ms,
        penalized_ms,
        focus_rate,
        completion_rate,
        penalty_points,
        completed,
        abandoned,
        top_offenders: top,
    }
}

pub fn build_report(
    days: u8,
    start_utc_ms: i64,
    end_utc_ms: i64,
    input: &ReportInput,
) -> Report {
    Report {
        schema_version: 1,
        window: ReportWindow {
            days,
            start_utc_ms,
            end_utc_ms,
        },
        desktop: build_slice(Some("windows"), start_utc_ms, end_utc_ms, input),
        android: build_slice(Some("android"), start_utc_ms, end_utc_ms, input),
        overall: build_slice(None, start_utc_ms, end_utc_ms, input),
    }
}
