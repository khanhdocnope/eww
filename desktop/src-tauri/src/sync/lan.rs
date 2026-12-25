use std::net::SocketAddr;
use std::sync::Arc;

use axum::extract::State;
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use serde::Deserialize;
use serde_json::{json, Value};
use uuid::Uuid;

use crate::app_state::{phase_str, AppState};
use crate::clock;
use crate::db::IngestOutcome;

pub const LAN_PORT: u16 = 47820;

fn unauthorized() -> Response {
    (
        StatusCode::UNAUTHORIZED,
        Json(json!({ "error": { "code": "UNAUTHORIZED", "message": "Cần ghép đôi hoặc token hợp lệ" } })),
    )
        .into_response()
}

fn check_auth(state: &AppState, headers: &HeaderMap) -> bool {
    let Some(raw) = headers.get("authorization").and_then(|v| v.to_str().ok()) else {
        return false;
    };
    let Some(token) = raw.strip_prefix("Bearer ") else {
        return false;
    };
    let Ok(tokens) = state.tokens.lock() else {
        return false;
    };
    tokens.contains(token)
}

#[derive(Deserialize)]
struct PairDevice {
    id: String,
    name: String,
    platform: String,
}

#[derive(Deserialize)]
struct PairRequest {
    code: String,
    device: PairDevice,
}

async fn pair(
    State(state): State<Arc<AppState>>,
    Json(req): Json<PairRequest>,
) -> Response {
    if req.device.platform != "android"
        || req.device.id.trim().is_empty()
        || req.device.name.trim().is_empty()
    {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": { "code": "VALIDATION_ERROR", "message": "platform phải là android; id/name không được rỗng" } })),
        )
            .into_response();
    }
    let valid = state
        .pair
        .lock()
        .map(|mut p| p.consume_if_valid(req.code.trim()))
        .unwrap_or(false);
    if !valid {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": { "code": "INVALID_CODE", "message": "Mã ghép đôi sai hoặc đã hết hạn" } })),
        )
            .into_response();
    }
    let token = Uuid::new_v4().to_string();
    if let Ok(mut tokens) = state.tokens.lock() {
        tokens.insert(token.clone());
    }
    let now = clock::now_utc_ms();
    if let Ok(db) = state.db.lock() {
        let _ = db.ensure_device(
            req.device.id.trim(),
            req.device.name.trim(),
            "android",
            now,
        );
    }
    Json(json!({
        "schema_version": 1,
        "device_token": token,
        "hub_device_id": state.device_id,
        "hub_name": state.device_name,
        "server_time_utc_ms": now
    }))
    .into_response()
}

async fn active(State(state): State<Arc<AppState>>, headers: HeaderMap) -> Response {
    if !check_auth(&state, &headers) {
        return unauthorized();
    }
    let now_mono = clock::monotonic_ms();
    let now_wall = clock::now_utc_ms();
    let rt = match state.runtime.lock() {
        Ok(g) => g,
        Err(_) => return StatusCode::INTERNAL_SERVER_ERROR.into_response(),
    };
    let Some(engine) = rt.engine.as_ref().filter(|e| e.is_active()) else {
        return StatusCode::NO_CONTENT.into_response();
    };
    let session_id = rt.session_id.clone().unwrap_or_default();
    let task = rt.task.clone().unwrap_or_default();
    let remaining_ms = engine.remaining_ms(now_mono);
    let deadline = rt.started_at_utc_ms + engine.policy.duration_ms as i64;
    Json(json!({
        "schema_version": 1,
        "type": "SESSION_SNAPSHOT",
        "session": {
            "id": session_id,
            "task": task,
            "state": phase_str(engine.phase),
            "config": {
                "duration_ms": engine.policy.duration_ms,
                "grace_period_ms": engine.policy.grace_period_ms,
                "warning_at_ms": engine.policy.warning_at_ms,
                "penalty_points": engine.policy.penalty_points,
                "abandon_penalty_points": engine.policy.abandon_penalty_points,
                "clean_return_ms": engine.policy.clean_return_ms,
                "allowed_targets": engine.policy.allowed_targets
            },
            "authority_device_id": state.device_id,
            "fencing_token": rt.fencing_token.max(1),
            "revision": rt.revision,
            "started_at_utc_ms": rt.started_at_utc_ms,
            "deadline_at_utc_ms": deadline,
            "issued_at_utc_ms": now_wall,
            "lease_expires_at_utc_ms": now_wall + 10_000,
            "authority_monotonic_ms": now_mono,
            "remaining_ms": remaining_ms
        },
        "clock": { "measured_offset_ms": 0.0, "rtt_ms": 0.0 }
    }))
    .into_response()
}

#[derive(Deserialize)]
struct RemoteEvent {
    event_id: String,
    session_id: String,
    device_id: String,
    seq: i64,
    kind: String,
    occurred_at_utc_ms: i64,
    device_monotonic_ms: i64,
    payload: Value,
}

#[derive(Deserialize)]
struct EventBatch {
    batch_id: String,
    #[allow(dead_code)]
    sender_device_id: String,
    events: Vec<RemoteEvent>,
}

async fn push(
    State(state): State<Arc<AppState>>,
    headers: HeaderMap,
    Json(batch): Json<EventBatch>,
) -> Response {
    if !check_auth(&state, &headers) {
        return unauthorized();
    }
    let mut accepted: Vec<String> = Vec::new();
    let mut duplicates: Vec<String> = Vec::new();
    let mut rejected: Vec<Value> = Vec::new();
    let mut db = match state.db.lock() {
        Ok(g) => g,
        Err(_) => return StatusCode::INTERNAL_SERVER_ERROR.into_response(),
    };
    for ev in &batch.events {
        let payload = ev.payload.to_string();
        match db.ingest_remote_event(
            &ev.event_id,
            &ev.session_id,
            &ev.device_id,
            ev.seq,
            &ev.kind,
            ev.occurred_at_utc_ms,
            ev.device_monotonic_ms,
            &payload,
        ) {
            Ok(IngestOutcome::Accepted) => accepted.push(ev.event_id.clone()),
            Ok(IngestOutcome::Duplicate) => duplicates.push(ev.event_id.clone()),
            Ok(IngestOutcome::Rejected(code)) => rejected.push(json!({
                "event_id": ev.event_id,
                "code": code
            })),
            Err(err) => {
                eprintln!("ingest_remote_event failed: {err}");
                rejected.push(json!({
                    "event_id": ev.event_id,
                    "code": "INTERNAL_ERROR"
                }));
            }
        }
    }
    Json(json!({
        "schema_version": 1,
        "batch_id": batch.batch_id,
        "accepted": accepted,
        "duplicates": duplicates,
        "rejected": rejected,
        "server_time_utc_ms": clock::now_utc_ms()
    }))
    .into_response()
}

async fn time() -> Json<Value> {
    Json(json!({
        "schema_version": 1,
        "server_time_utc_ms": clock::now_utc_ms(),
        "server_mono_ms": clock::monotonic_ms()
    }))
}

pub async fn run(state: Arc<AppState>) {
    let app = Router::new()
        .route("/v1/pair", post(pair))
        .route("/v1/session/active", get(active))
        .route("/v1/sync/push", post(push))
        .route("/v1/time", get(time))
        .with_state(state);

    let addr: SocketAddr = ([0, 0, 0, 0], LAN_PORT).into();
    match tokio::net::TcpListener::bind(addr).await {
        Ok(listener) => {
            if let Err(err) = axum::serve(listener, app).await {
                eprintln!("LAN hub stopped: {err}");
            }
        }
        Err(err) => eprintln!("LAN hub bind {addr} failed: {err}"),
    }
}
