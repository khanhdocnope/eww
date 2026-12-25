use std::collections::HashMap;
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant};

use serde_json::json;
use tauri::{AppHandle, Emitter};

use crate::app_state::{clear_anchor, phase_str, save_anchor, AppState, OpenSegment};
use crate::clock;
use crate::db::ViolationInput;
use crate::domain::policy::IGNORED_WINDOWS_PROCESSES;
use crate::domain::{Effect, Offender, Phase};
use crate::platform::{notify, windows};

fn is_ignored_process(app_id: &str) -> bool {
    IGNORED_WINDOWS_PROCESSES.contains(&app_id)
}

fn emit_state(app: &AppHandle, rt: &crate::app_state::Runtime, now_mono: u64, now_wall: i64) {
    let _ = app.emit("session-state", rt.view(now_mono, now_wall));
}

pub fn spawn(app: AppHandle, state: Arc<AppState>) {
    thread::spawn(move || {
        let mut last_minimize: HashMap<String, Instant> = HashMap::new();

        loop {
            thread::sleep(Duration::from_millis(250));

            let now_mono = clock::monotonic_ms();
            let now_wall = clock::now_utc_ms();
            let fg = windows::foreground_window();

            let mut rt = match state.runtime.lock() {
                Ok(g) => g,
                Err(_) => continue,
            };

            let (old_phase, new_phase, effects, session_id) = {
                let Some(engine) = rt.engine.as_mut() else {
                    continue;
                };
                if !engine.is_active() {
                    continue;
                }
                let old = engine.phase;
                let offending = match &fg {
                    Some(w) => {
                        if is_ignored_process(&w.app_id) || engine.policy.is_allowed(&w.app_id) {
                            None
                        } else {
                            let title: String = w.title.chars().take(160).collect();
                            Some(Offender {
                                app_id: w.app_id.clone(),
                                app_label: Some(w.app_id.clone()),
                                window_title: if title.is_empty() { None } else { Some(title) },
                            })
                        }
                    }
                    None => None,
                };
                let effects = engine.tick(now_mono, offending);
                let new = engine.phase;
                (old, new, effects, rt.session_id.clone().unwrap_or_default())
            };

            if session_id.is_empty() {
                continue;
            }

            let mut db = match state.db.lock() {
                Ok(g) => g,
                Err(_) => continue,
            };

            if old_phase != new_phase {
                if let Some(open) = rt.open_segment.take() {
                    let _ = db.insert_segment(
                        &session_id,
                        &state.device_id,
                        "windows",
                        &open.phase,
                        open.started_at_utc_ms,
                        now_wall,
                        now_mono,
                    );
                }
                if new_phase.is_active() {
                    rt.open_segment = Some(OpenSegment {
                        phase: phase_str(new_phase).to_string(),
                        started_at_utc_ms: now_wall,
                    });
                }
                rt.phase_started_wall_ms = now_wall;

                // GRACE/RUNNING đổi trạng thái thường; PENALIZED do record_violation cập nhật;
                // COMPLETED do complete_session cập nhật.
                if matches!(new_phase, Phase::Grace | Phase::Running) {
                    let next_rev = rt.revision + 1;
                    let payload = json!({
                        "from": phase_str(old_phase),
                        "to": phase_str(new_phase),
                        "at_utc_ms": now_wall
                    });
                    if db
                        .update_phase(
                            &session_id,
                            &state.device_id,
                            phase_str(new_phase),
                            next_rev,
                            now_wall,
                            now_mono,
                            &payload,
                        )
                        .is_ok()
                    {
                        rt.revision = next_rev;
                    }
                }
            }

            for effect in effects {
                match effect {
                    Effect::Warn {
                        offending,
                        grace_left_ms,
                    } => {
                        let secs = (grace_left_ms + 999) / 1000;
                        let task = rt.task.clone().unwrap_or_else(|| "phiên học".into());
                        notify::toast(
                            &app,
                            "Focus Guard — sắp hết ân hạn",
                            &format!("Còn {} giây để quay lại: {}", secs, task),
                        );
                        let _ = app.emit(
                            "guard-event",
                            json!({
                                "kind": "warn",
                                "app_id": offending.app_id,
                                "grace_left_ms": grace_left_ms
                            }),
                        );
                    }

                    Effect::Violation {
                        offending,
                        distraction_ms,
                        points,
                    } => {
                        let next_rev = rt.revision + 1;
                        let episode_started = now_wall - distraction_ms as i64;
                        let input = ViolationInput {
                            session_id: &session_id,
                            device_id: &state.device_id,
                            platform: "windows",
                            app_id: &offending.app_id,
                            app_label: offending.app_label.as_deref(),
                            window_title: offending.window_title.as_deref(),
                            episode_started_at_utc_ms: episode_started,
                            penalized_at_utc_ms: now_wall,
                            distraction_ms: distraction_ms as i64,
                            points: points as i64,
                            event_mono_ms: now_mono,
                            new_revision: next_rev,
                        };
                        match db.record_violation(&input) {
                            Ok(()) => rt.revision = next_rev,
                            Err(err) => eprintln!("record_violation failed: {err}"),
                        }

                        notify::toast(
                            &app,
                            &format!("Focus Guard — trừ {points} điểm"),
                            &format!("Xao nhãng: {}. Quay lại phiên học!", offending.app_id),
                        );
                        let _ = app.emit(
                            "guard-event",
                            json!({
                                "kind": "violation",
                                "points": points,
                                "app_id": offending.app_id
                            }),
                        );

                        if let Some(w) = fg.as_ref() {
                            if w.app_id == offending.app_id {
                                windows::minimize_window(w.hwnd);
                                last_minimize.insert(offending.app_id.clone(), Instant::now());
                            }
                        }
                    }

                    Effect::Guard { on } => {
                        rt.guard_on = on;
                        let _ = app.emit("guard-event", json!({ "kind": "guard", "on": on }));
                    }

                    Effect::Minimize { app_id } => {
                        let due = last_minimize
                            .get(&app_id)
                            .map_or(true, |t| t.elapsed() >= Duration::from_secs(1));
                        if due {
                            if let Some(w) = fg.as_ref() {
                                if w.app_id == app_id {
                                    windows::minimize_window(w.hwnd);
                                    last_minimize.insert(app_id, Instant::now());
                                }
                            }
                        }
                    }

                    Effect::Completed => {
                        let next_rev = rt.revision + 1;
                        match db.complete_session(&session_id, &state.device_id, now_wall, now_mono, next_rev) {
                            Ok(()) => rt.revision = next_rev,
                            Err(err) => eprintln!("complete_session failed: {err}"),
                        }
                        rt.guard_on = false;
                        rt.last_anchor_save_mono_ms = 0;
                        clear_anchor(&db, now_wall);
                        notify::toast(&app, "Focus Guard — hoàn thành", "Bạn đã hoàn thành phiên học.");
                        let _ = app.emit("guard-event", json!({ "kind": "completed" }));
                    }

                    Effect::Abandoned { .. } => {
                        // Abandoned chỉ đến từ lệnh abandon_session, không từ tick.
                    }
                }
            }

            let still_active = rt.engine.as_ref().map_or(false, |e| e.is_active());
            if still_active
                && (old_phase != new_phase
                    || now_mono.saturating_sub(rt.last_anchor_save_mono_ms) >= 5_000)
            {
                save_anchor(&db, &rt, now_mono, now_wall);
                rt.last_anchor_save_mono_ms = now_mono;
            }

            if old_phase != new_phase {
                emit_state(&app, &rt, now_mono, now_wall);
            }
        }
    });
}
