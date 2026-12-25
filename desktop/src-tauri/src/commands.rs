use std::sync::Arc;

use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Emitter, State};
use uuid::Uuid;

use crate::app_state::{
    clear_anchor, save_anchor, AppState, OpenSegment, PairCode, SessionView,
};
use crate::clock;
use crate::db::{AbandonInput, NewSession};
use crate::domain::report::Report;
use crate::domain::{Effect, Engine, Policy};
use crate::sync::lan::LAN_PORT;

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StartSessionRequest {
    pub task: String,
    pub duration_minutes: u32,
    pub grace_period_seconds: Option<u32>,
    pub penalty_points: Option<u32>,
    pub abandon_penalty_points: Option<u32>,
    pub allowed_targets: Option<Vec<String>>,
}

#[derive(Debug, Serialize)]
pub struct LanInfo {
    pub code: String,
    pub expires_in_sec: u64,
    pub port: u16,
    pub paired_devices: usize,
}

fn current_view(state: &AppState) -> SessionView {
    let now_mono = clock::monotonic_ms();
    let now_wall = clock::now_utc_ms();
    match state.runtime.lock() {
        Ok(rt) => rt.view(now_mono, now_wall),
        Err(_) => crate::app_state::Runtime::empty_view(),
    }
}

#[tauri::command]
pub fn get_state(state: State<'_, Arc<AppState>>) -> SessionView {
    current_view(&state)
}

#[tauri::command]
pub fn start_session(
    app: AppHandle,
    state: State<'_, Arc<AppState>>,
    req: StartSessionRequest,
) -> Result<SessionView, String> {
    let task = req.task.trim().to_string();
    if task.is_empty() {
        return Err("Vui lòng nhập mục tiêu phiên học".into());
    }
    let policy = Policy::from_request(
        req.duration_minutes,
        req.grace_period_seconds.unwrap_or(30),
        req.penalty_points,
        req.abandon_penalty_points,
        req.allowed_targets.unwrap_or_default(),
    )?;
    let now_mono = clock::monotonic_ms();
    let now_wall = clock::now_utc_ms();
    let session_id = Uuid::now_v7().to_string();

    let mut rt = state
        .runtime
        .lock()
        .map_err(|_| "Không khoá được runtime".to_string())?;
    if rt.engine.as_ref().map_or(false, |e| e.is_active()) {
        return Err("Đang có phiên tập trung chạy. Hãy kết thúc phiên hiện tại trước.".into());
    }

    let new_session = NewSession {
        id: &session_id,
        task: &task,
        platform: "windows",
        policy: &policy,
        authority_device_id: &state.device_id,
        started_at_utc_ms: now_wall,
        started_mono_ms: now_mono,
        deadline_at_utc_ms: now_wall + policy.duration_ms as i64,
        created_at_utc_ms: now_wall,
    };

    {
        let mut db = state
            .db
            .lock()
            .map_err(|_| "Không khoá được cơ sở dữ liệu".to_string())?;
        db.start_session(&new_session)
            .map_err(|e| format!("Không thể bắt đầu phiên: {e}"))?;
    }

    rt.engine = Some(Engine::start(policy, now_mono));
    rt.session_id = Some(session_id);
    rt.task = Some(task);
    rt.started_at_utc_ms = now_wall;
    rt.phase_started_wall_ms = now_wall;
    rt.open_segment = Some(OpenSegment {
        phase: "RUNNING".into(),
        started_at_utc_ms: now_wall,
    });
    rt.revision = 0;
    rt.fencing_token = 1;
    rt.guard_on = false;
    rt.last_anchor_save_mono_ms = now_mono;
    if let Ok(db) = state.db.lock() {
        save_anchor(&db, &rt, now_mono, now_wall);
    }

    let view = rt.view(now_mono, now_wall);
    let _ = app.emit("session-state", &view);
    Ok(view)
}

#[tauri::command]
pub fn abandon_session(
    app: AppHandle,
    state: State<'_, Arc<AppState>>,
    confirmed: bool,
) -> Result<SessionView, String> {
    let now_mono = clock::monotonic_ms();
    let now_wall = clock::now_utc_ms();
    let mut rt = state
        .runtime
        .lock()
        .map_err(|_| "Không khoá được runtime".to_string())?;

    if !confirmed {
        return Ok(rt.view(now_mono, now_wall));
    }
    let Some(engine) = rt.engine.as_mut() else {
        return Err("Không có phiên đang chạy".into());
    };
    if !engine.is_active() {
        return Err("Không có phiên đang chạy".into());
    }
    let session_id = rt.session_id.clone().unwrap_or_default();
    if session_id.is_empty() {
        return Err("Thiếu mã phiên".into());
    }
    let old_engine = engine.clone();
    let effects = engine.abandon(now_mono, true);
    let points = effects
        .iter()
        .find_map(|e| match e {
            Effect::Abandoned { points } => Some(*points),
            _ => None,
        })
        .unwrap_or(engine.policy.abandon_penalty_points);

    let next_rev = rt.revision + 1;
    let open_segment = rt.open_segment.clone();
    let result = (|| -> Result<(), String> {
        let mut db = state
            .db
            .lock()
            .map_err(|_| "Không khoá được cơ sở dữ liệu".to_string())?;
        if let Some(open) = open_segment.as_ref() {
            db.insert_segment(
                &session_id,
                &state.device_id,
                "windows",
                &open.phase,
                open.started_at_utc_ms,
                now_wall,
                now_mono,
            )
            .map_err(|e| format!("Không ghi được segment: {e}"))?;
        }
        db.abandon_session(&AbandonInput {
            session_id: &session_id,
            device_id: &state.device_id,
            platform: "windows",
            started_at_utc_ms: rt.started_at_utc_ms,
            ended_at_utc_ms: now_wall,
            points: points as i64,
            event_mono_ms: now_mono,
            new_revision: next_rev,
        })
        .map_err(|e| format!("Không thể kết thúc sớm: {e}"))
    })();

    if let Err(err) = result {
        if let Some(eng) = rt.engine.as_mut() {
            *eng = old_engine;
        }
        return Err(err);
    }

    rt.open_segment = None;
    rt.phase_started_wall_ms = now_wall;
    rt.revision = next_rev;
    rt.guard_on = false;
    rt.last_anchor_save_mono_ms = 0;
    if let Ok(db) = state.db.lock() {
        clear_anchor(&db, now_wall);
    }
    let view = rt.view(now_mono, now_wall);
    let _ = app.emit("session-state", &view);
    let _ = app.emit(
        "guard-event",
        serde_json::json!({ "kind": "abandoned", "points": points }),
    );
    Ok(view)
}

#[tauri::command]
pub fn get_report(
    state: State<'_, Arc<AppState>>,
    days: u8,
    start_utc_ms: i64,
    end_utc_ms: i64,
) -> Result<Report, String> {
    if days != 7 && days != 30 {
        return Err("days chỉ nhận 7 hoặc 30".into());
    }
    if start_utc_ms >= end_utc_ms {
        return Err("Khoảng thời gian không hợp lệ".into());
    }
    let db = state
        .db
        .lock()
        .map_err(|_| "Không khoá được cơ sở dữ liệu".to_string())?;
    db.report(days, start_utc_ms, end_utc_ms)
        .map_err(|e| format!("Không tạo được báo cáo: {e}"))
}

#[tauri::command]
pub fn list_processes() -> Vec<String> {
    crate::platform::windows::list_processes()
}

fn lan_info(state: &AppState) -> Result<LanInfo, String> {
    let mut pair = state
        .pair
        .lock()
        .map_err(|_| "Không khoá được mã ghép đôi".to_string())?;
    if pair.expires_in_secs() == 0 {
        *pair = PairCode::generate();
    }
    let paired_devices = state.tokens.lock().map(|t| t.len()).unwrap_or(0);
    Ok(LanInfo {
        code: pair.code.clone(),
        expires_in_sec: pair.expires_in_secs(),
        port: LAN_PORT,
        paired_devices,
    })
}

#[tauri::command]
pub fn get_lan_info(state: State<'_, Arc<AppState>>) -> Result<LanInfo, String> {
    lan_info(&state)
}

#[tauri::command]
pub fn refresh_pair_code(state: State<'_, Arc<AppState>>) -> Result<LanInfo, String> {
    {
        let mut pair = state
            .pair
            .lock()
            .map_err(|_| "Không khoá được mã ghép đôi".to_string())?;
        *pair = PairCode::generate();
    }
    lan_info(&state)
}
