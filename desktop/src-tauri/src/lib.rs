mod app_state;
mod clock;
mod commands;
mod db;
pub mod domain;
mod guard;
mod platform;
mod sync;

use std::collections::HashSet;
use std::sync::{Arc, Mutex};

use tauri::Manager;
use uuid::Uuid;

use app_state::{AppState, OpenSegment, PairCode, Runtime};

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_notification::init())
        .setup(|app| {
            let data_dir = app.path().app_data_dir()?;
            let db_path = data_dir.join("focusguard.db");
            let mut db = db::Db::open(&db_path)?;
            let now = clock::now_utc_ms();

            let device_id = match db.get_config("device_id")? {
                Some(v) if !v.is_empty() => v,
                _ => {
                    let id = Uuid::now_v7().to_string();
                    db.set_config("device_id", &id, now)?;
                    id
                }
            };
            let device_name = std::env::var("COMPUTERNAME").unwrap_or_else(|_| "Windows PC".into());
            db.ensure_device(&device_id, &device_name, "windows", now)?;

            let mut runtime = Runtime::default();
            let now_mono = clock::monotonic_ms();
            let now_wall = clock::now_utc_ms();
            if let Some(row) = db.active_session(&device_id)? {
                let anchor = db
                    .get_config(app_state::ACTIVE_ANCHOR_KEY)?
                    .and_then(|raw| serde_json::from_str::<serde_json::Value>(&raw).ok());
                let (remaining, same_boot) = app_state::recovery_remaining_ms(
                    now_mono,
                    now_wall,
                    &row.id,
                    row.deadline_at_utc_ms,
                    anchor.as_ref(),
                );
                let interrupted = serde_json::json!({
                    "recovered_phase": app_state::phase_str(row.phase()),
                    "remaining_ms_at_recovery": remaining,
                    "kind": if same_boot { "PROCESS_RESTART" } else { "REBOOT_OR_ANCHOR_MISSING" }
                });
                if let Err(err) =
                    db.record_interrupted(&row.id, &device_id, now_wall, now_mono, &interrupted)
                {
                    eprintln!("record_interrupted failed: {err}");
                }
                if remaining == 0 {
                    // Hết giờ trong lúc app không chạy: chốt COMPLETED (không tự phạt).
                    let next_rev = row.revision + 1;
                    if let Err(err) =
                        db.complete_session(&row.id, &device_id, now_wall, now_mono, next_rev)
                    {
                        eprintln!("complete_session during recovery failed: {err}");
                    }
                    app_state::clear_anchor(&db, now_wall);
                } else {
                    let policy = row.policy();
                    runtime.engine = Some(domain::Engine::resume_phase(
                        policy,
                        row.phase(),
                        remaining,
                        now_mono,
                    ));
                    runtime.open_segment = Some(OpenSegment {
                        phase: row.state.clone(),
                        started_at_utc_ms: now_wall,
                    });
                    runtime.started_at_utc_ms = row.started_at_utc_ms;
                    runtime.phase_started_wall_ms = now_wall;
                    runtime.revision = row.revision;
                    runtime.fencing_token = row.fencing_token;
                    runtime.guard_on = row.phase() == domain::Phase::Penalized;
                    runtime.session_id = Some(row.id);
                    runtime.task = Some(row.task);
                    runtime.last_anchor_save_mono_ms = now_mono;
                    app_state::save_anchor(&db, &runtime, now_mono, now_wall);
                }
            }

            let state = Arc::new(AppState {
                db: Mutex::new(db),
                runtime: Mutex::new(runtime),
                device_id,
                device_name,
                pair: Mutex::new(PairCode::generate()),
                tokens: Mutex::new(HashSet::new()),
            });
            app.manage(state.clone());
            guard::runner::spawn(app.handle().clone(), state.clone());
            tauri::async_runtime::spawn(sync::lan::run(state));
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            commands::get_state,
            commands::start_session,
            commands::abandon_session,
            commands::get_report,
            commands::list_processes,
            commands::get_lan_info,
            commands::refresh_pair_code
        ])
        .run(tauri::generate_context!())
        .expect("error while running Local Focus Guard");
}
