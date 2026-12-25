use std::path::Path;

use rusqlite::{params, Connection, OptionalExtension, Row};
use serde_json::{json, Value};
use uuid::Uuid;

use crate::domain::{Phase, Policy};

mod report_store;
#[cfg(test)]
mod tests;

const DDL_0001: &str = include_str!("../../../../shared-schema/sql/0001_init.sql");
const DDL_0002: &str = include_str!("../../../../shared-schema/sql/0002_indexes.sql");

pub struct Db {
    pub(super) conn: Connection,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum IngestOutcome {
    Accepted,
    Duplicate,
    Rejected(String),
}

#[derive(Clone, Debug)]
pub struct SessionRow {
    pub id: String,
    pub task: String,
    pub platform: String,
    pub duration_ms: i64,
    pub grace_period_ms: i64,
    pub warning_at_ms: i64,
    pub penalty_points: i64,
    pub abandon_penalty_points: i64,
    pub clean_return_ms: i64,
    pub allowed_targets_json: String,
    pub authority_device_id: String,
    pub fencing_token: i64,
    pub revision: i64,
    pub state: String,
    pub started_at_utc_ms: i64,
    pub deadline_at_utc_ms: i64,
    pub ended_at_utc_ms: Option<i64>,
    pub end_reason: Option<String>,
    pub created_at_utc_ms: i64,
}

impl SessionRow {
    fn from_row(row: &Row<'_>) -> rusqlite::Result<Self> {
        Ok(Self {
            id: row.get(0)?,
            task: row.get(1)?,
            platform: row.get(2)?,
            duration_ms: row.get(3)?,
            grace_period_ms: row.get(4)?,
            warning_at_ms: row.get(5)?,
            penalty_points: row.get(6)?,
            abandon_penalty_points: row.get(7)?,
            clean_return_ms: row.get(8)?,
            allowed_targets_json: row.get(9)?,
            authority_device_id: row.get(10)?,
            fencing_token: row.get(11)?,
            revision: row.get(12)?,
            state: row.get(13)?,
            started_at_utc_ms: row.get(14)?,
            deadline_at_utc_ms: row.get(15)?,
            ended_at_utc_ms: row.get(16)?,
            end_reason: row.get(17)?,
            created_at_utc_ms: row.get(18)?,
        })
    }

    pub fn policy(&self) -> Policy {
        let allowed_targets: Vec<String> =
            serde_json::from_str(&self.allowed_targets_json).unwrap_or_default();
        Policy {
            duration_ms: self.duration_ms.max(1) as u64,
            grace_period_ms: self.grace_period_ms.max(0) as u64,
            warning_at_ms: self.warning_at_ms.max(0) as u64,
            penalty_points: self.penalty_points.max(1) as u32,
            abandon_penalty_points: self.abandon_penalty_points.max(1) as u32,
            clean_return_ms: self.clean_return_ms.max(0) as u64,
            allowed_targets,
        }
    }

    pub fn phase(&self) -> Phase {
        match self.state.as_str() {
            "RUNNING" => Phase::Running,
            "GRACE" => Phase::Grace,
            "PENALIZED" => Phase::Penalized,
            "ABANDONED" => Phase::Abandoned,
            "COMPLETED" => Phase::Completed,
            _ => Phase::Idle,
        }
    }
}

pub struct NewSession<'a> {
    pub id: &'a str,
    pub task: &'a str,
    pub platform: &'a str,
    pub policy: &'a Policy,
    pub authority_device_id: &'a str,
    pub started_at_utc_ms: i64,
    pub started_mono_ms: u64,
    pub deadline_at_utc_ms: i64,
    pub created_at_utc_ms: i64,
}

pub struct ViolationInput<'a> {
    pub session_id: &'a str,
    pub device_id: &'a str,
    pub platform: &'a str,
    pub app_id: &'a str,
    pub app_label: Option<&'a str>,
    pub window_title: Option<&'a str>,
    pub episode_started_at_utc_ms: i64,
    pub penalized_at_utc_ms: i64,
    pub distraction_ms: i64,
    pub points: i64,
    pub event_mono_ms: u64,
    pub new_revision: i64,
}

pub struct AbandonInput<'a> {
    pub session_id: &'a str,
    pub device_id: &'a str,
    pub platform: &'a str,
    pub started_at_utc_ms: i64,
    pub ended_at_utc_ms: i64,
    pub points: i64,
    pub event_mono_ms: u64,
    pub new_revision: i64,
}

fn next_seq(conn: &Connection, session_id: &str, device_id: &str) -> rusqlite::Result<i64> {
    conn.query_row(
        "SELECT COALESCE(MAX(seq), 0) + 1 FROM session_events WHERE session_id = ?1 AND device_id = ?2",
        params![session_id, device_id],
        |row| row.get(0),
    )
}

fn append_event(
    conn: &Connection,
    session_id: &str,
    device_id: &str,
    kind: &str,
    occurred_at_utc_ms: i64,
    device_monotonic_ms: u64,
    payload: &Value,
    enqueue_lan: bool,
) -> rusqlite::Result<(String, i64)> {
    let event_id = Uuid::now_v7().to_string();
    let seq = next_seq(conn, session_id, device_id)?;
    conn.execute(
        "INSERT INTO session_events(event_id, session_id, device_id, seq, kind, occurred_at_utc_ms, device_monotonic_ms, payload_json)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
        params![
            event_id,
            session_id,
            device_id,
            seq,
            kind,
            occurred_at_utc_ms,
            device_monotonic_ms as i64,
            payload.to_string()
        ],
    )?;
    if enqueue_lan {
        conn.execute(
            "INSERT OR IGNORE INTO sync_outbox(event_id, target, next_attempt_at_utc_ms)
             VALUES (?1, 'lan', ?2)",
            params![event_id, occurred_at_utc_ms],
        )?;
    }
    Ok((event_id, seq))
}

impl Db {
    pub fn open(path: &Path) -> rusqlite::Result<Self> {
        if let Some(parent) = path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let conn = Connection::open(path)?;
        conn.execute_batch(DDL_0001)?;
        conn.execute_batch(DDL_0002)?;
        Ok(Self { conn })
    }

    #[cfg(test)]
    pub fn open_in_memory() -> rusqlite::Result<Self> {
        let conn = Connection::open_in_memory()?;
        conn.execute_batch(DDL_0001)?;
        conn.execute_batch(DDL_0002)?;
        Ok(Self { conn })
    }

    pub fn get_config(&self, key: &str) -> rusqlite::Result<Option<String>> {
        self.conn
            .query_row(
                "SELECT value_json FROM app_config WHERE key = ?1",
                params![key],
                |row| row.get(0),
            )
            .optional()
    }

    pub fn set_config(&self, key: &str, value: &str, now_utc_ms: i64) -> rusqlite::Result<()> {
        self.conn.execute(
            "INSERT INTO app_config(key, value_json, revision, updated_at_utc_ms)
             VALUES (?1, ?2, 1, ?3)
             ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json,
                 revision = app_config.revision + 1, updated_at_utc_ms = excluded.updated_at_utc_ms",
            params![key, value, now_utc_ms],
        )?;
        Ok(())
    }

    pub fn ensure_device(
        &self,
        id: &str,
        name: &str,
        platform: &str,
        now_utc_ms: i64,
    ) -> rusqlite::Result<()> {
        self.conn.execute(
            "INSERT OR IGNORE INTO devices(id, name, platform, created_at_utc_ms) VALUES (?1, ?2, ?3, ?4)",
            params![id, name, platform, now_utc_ms],
        )?;
        Ok(())
    }

    /// Phiên đang chạy do chính thiết bị này sở hữu (dùng cho recovery khi khởi động).
    /// Bỏ qua projection phiên của thiết bị khác (ví dụ phiên Android đã nhận qua LAN hub).
    pub fn active_session(&self, authority_device_id: &str) -> rusqlite::Result<Option<SessionRow>> {
        self.conn
            .query_row(
                "SELECT id, task, platform, duration_ms, grace_period_ms, warning_at_ms,
                        penalty_points, abandon_penalty_points, clean_return_ms, allowed_targets_json,
                        authority_device_id, fencing_token, revision, state, started_at_utc_ms,
                        deadline_at_utc_ms, ended_at_utc_ms, end_reason, created_at_utc_ms
                 FROM sessions
                 WHERE state IN ('RUNNING','GRACE','PENALIZED')
                   AND authority_device_id = ?1
                   AND platform = 'windows'
                 ORDER BY started_at_utc_ms DESC
                 LIMIT 1",
                params![authority_device_id],
                SessionRow::from_row,
            )
            .optional()
    }

    pub fn session_by_id(&self, id: &str) -> rusqlite::Result<Option<SessionRow>> {
        self.conn
            .query_row(
                "SELECT id, task, platform, duration_ms, grace_period_ms, warning_at_ms,
                        penalty_points, abandon_penalty_points, clean_return_ms, allowed_targets_json,
                        authority_device_id, fencing_token, revision, state, started_at_utc_ms,
                        deadline_at_utc_ms, ended_at_utc_ms, end_reason, created_at_utc_ms
                 FROM sessions WHERE id = ?1",
                params![id],
                SessionRow::from_row,
            )
            .optional()
    }

    pub fn start_session(&mut self, new: &NewSession<'_>) -> rusqlite::Result<()> {
        let tx = self.conn.transaction()?;
        let allowed_json = serde_json::to_string(&new.policy.allowed_targets).unwrap_or_else(|_| "[]".into());
        tx.execute(
            "INSERT INTO sessions(id, task, platform, duration_ms, grace_period_ms, warning_at_ms,
                                  penalty_points, abandon_penalty_points, clean_return_ms, allowed_targets_json,
                                  authority_device_id, fencing_token, revision, state, started_at_utc_ms,
                                  deadline_at_utc_ms, ended_at_utc_ms, end_reason, created_at_utc_ms)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, 1, 0, 'RUNNING', ?12, ?13, NULL, NULL, ?14)",
            params![
                new.id,
                new.task,
                new.platform,
                new.policy.duration_ms as i64,
                new.policy.grace_period_ms as i64,
                new.policy.warning_at_ms as i64,
                new.policy.penalty_points as i64,
                new.policy.abandon_penalty_points as i64,
                new.policy.clean_return_ms as i64,
                allowed_json,
                new.authority_device_id,
                new.started_at_utc_ms,
                new.deadline_at_utc_ms,
                new.created_at_utc_ms
            ],
        )?;
        let payload = json!({
            "platform": new.platform,
            "task": new.task,
            "config": {
                "duration_ms": new.policy.duration_ms,
                "grace_period_ms": new.policy.grace_period_ms,
                "warning_at_ms": new.policy.warning_at_ms,
                "penalty_points": new.policy.penalty_points,
                "abandon_penalty_points": new.policy.abandon_penalty_points,
                "clean_return_ms": new.policy.clean_return_ms,
                "allowed_targets": new.policy.allowed_targets
            },
            "started_at_utc_ms": new.started_at_utc_ms,
            "deadline_at_utc_ms": new.deadline_at_utc_ms
        });
        append_event(
            &tx,
            new.id,
            new.authority_device_id,
            "SESSION_STARTED",
            new.started_at_utc_ms,
            new.started_mono_ms,
            &payload,
            true,
        )?;
        tx.commit()
    }

    /// Đổi pha (GRACE/RUNNING) và append event PHASE_CHANGED.
    pub fn update_phase(
        &mut self,
        session_id: &str,
        device_id: &str,
        new_phase: &str,
        new_revision: i64,
        wall_ms: i64,
        mono_ms: u64,
        payload: &Value,
    ) -> rusqlite::Result<()> {
        let tx = self.conn.transaction()?;
        let changed = tx.execute(
            "UPDATE sessions SET state = ?1, revision = ?2
             WHERE id = ?3 AND state IN ('RUNNING','GRACE','PENALIZED')",
            params![new_phase, new_revision, session_id],
        )?;
        if changed != 1 {
            return Err(rusqlite::Error::QueryReturnedNoRows);
        }
        append_event(
            &tx,
            session_id,
            device_id,
            "PHASE_CHANGED",
            wall_ms,
            mono_ms,
            payload,
            true,
        )?;
        tx.commit()
    }

    pub fn record_violation(
        &mut self,
        input: &ViolationInput<'_>,
    ) -> rusqlite::Result<()> {
        let tx = self.conn.transaction()?;
        let violation_id = Uuid::now_v7().to_string();
        let source_key = format!("violation:{violation_id}");
        let payload = json!({
            "violation_id": violation_id,
            "source_key": source_key,
            "platform": input.platform,
            "platform_kind": "DISTRACTION",
            "app_id": input.app_id,
            "app_label": input.app_label,
            "window_title": input.window_title,
            "episode_started_at_utc_ms": input.episode_started_at_utc_ms,
            "distraction_ms": input.distraction_ms,
            "points": input.points
        });
        let (event_id, _seq) = append_event(
            &tx,
            input.session_id,
            input.device_id,
            "VIOLATION_RECORDED",
            input.penalized_at_utc_ms,
            input.event_mono_ms,
            &payload,
            true,
        )?;
        tx.execute(
            "INSERT INTO violations(id, session_id, device_id, platform, kind, app_id, app_label,
                                    window_title, episode_started_at_utc_ms, penalized_at_utc_ms,
                                    distraction_ms, points, event_id)
             VALUES (?1, ?2, ?3, ?4, 'DISTRACTION', ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)",
            params![
                violation_id,
                input.session_id,
                input.device_id,
                input.platform,
                input.app_id,
                input.app_label,
                input.window_title,
                input.episode_started_at_utc_ms,
                input.penalized_at_utc_ms,
                input.distraction_ms,
                input.points,
                event_id
            ],
        )?;
        tx.execute(
            "INSERT INTO penalty_ledger(entry_id, session_id, device_id, platform, violation_id,
                                        source_key, reason, points, occurred_at_utc_ms, event_id)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, 'DISTRACTION', ?7, ?8, ?9)",
            params![
                Uuid::now_v7().to_string(),
                input.session_id,
                input.device_id,
                input.platform,
                violation_id,
                source_key,
                input.points,
                input.penalized_at_utc_ms,
                event_id
            ],
        )?;
        let changed = tx.execute(
            "UPDATE sessions SET state = 'PENALIZED', revision = ?1
             WHERE id = ?2 AND state IN ('RUNNING','GRACE','PENALIZED')",
            params![input.new_revision, input.session_id],
        )?;
        if changed != 1 {
            return Err(rusqlite::Error::QueryReturnedNoRows);
        }
        tx.commit()
    }

    pub fn complete_session(
        &mut self,
        session_id: &str,
        device_id: &str,
        ended_at_utc_ms: i64,
        event_mono_ms: u64,
        new_revision: i64,
    ) -> rusqlite::Result<()> {
        let tx = self.conn.transaction()?;
        let changed = tx.execute(
            "UPDATE sessions SET state = 'COMPLETED', ended_at_utc_ms = ?1, end_reason = 'DEADLINE', revision = ?2
             WHERE id = ?3 AND state IN ('RUNNING','GRACE','PENALIZED')",
            params![ended_at_utc_ms, new_revision, session_id],
        )?;
        if changed != 1 {
            return Err(rusqlite::Error::QueryReturnedNoRows);
        }
        append_event(
            &tx,
            session_id,
            device_id,
            "SESSION_COMPLETED",
            ended_at_utc_ms,
            event_mono_ms,
            &json!({ "completed_at_utc_ms": ended_at_utc_ms }),
            true,
        )?;
        tx.commit()
    }

    pub fn abandon_session(
        &mut self,
        input: &AbandonInput<'_>,
    ) -> rusqlite::Result<()> {
        let tx = self.conn.transaction()?;
        let changed = tx.execute(
            "UPDATE sessions SET state = 'ABANDONED', ended_at_utc_ms = ?1, end_reason = 'EARLY_ABANDON', revision = ?2
             WHERE id = ?3 AND state IN ('RUNNING','GRACE','PENALIZED')",
            params![input.ended_at_utc_ms, input.new_revision, input.session_id],
        )?;
        if changed != 1 {
            return Err(rusqlite::Error::QueryReturnedNoRows);
        }
        let violation_id = Uuid::now_v7().to_string();
        let source_key = format!("abandon:{}", input.session_id);
        let payload = json!({
            "violation_id": violation_id,
            "source_key": source_key,
            "platform": input.platform,
            "platform_kind": "ABANDON",
            "abandoned_at_utc_ms": input.ended_at_utc_ms,
            "points": input.points
        });
        let (event_id, _seq) = append_event(
            &tx,
            input.session_id,
            input.device_id,
            "SESSION_ABANDONED",
            input.ended_at_utc_ms,
            input.event_mono_ms,
            &payload,
            true,
        )?;
        let distraction_ms = (input.ended_at_utc_ms - input.started_at_utc_ms).max(0);
        tx.execute(
            "INSERT INTO violations(id, session_id, device_id, platform, kind, app_id, app_label,
                                    window_title, episode_started_at_utc_ms, penalized_at_utc_ms,
                                    distraction_ms, points, event_id)
             VALUES (?1, ?2, ?3, ?4, 'ABANDON', NULL, NULL, NULL, ?5, ?6, ?7, ?8, ?9)",
            params![
                violation_id,
                input.session_id,
                input.device_id,
                input.platform,
                input.started_at_utc_ms,
                input.ended_at_utc_ms,
                distraction_ms,
                input.points,
                event_id
            ],
        )?;
        tx.execute(
            "INSERT INTO penalty_ledger(entry_id, session_id, device_id, platform, violation_id,
                                        source_key, reason, points, occurred_at_utc_ms, event_id)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, 'EARLY_ABANDON', ?7, ?8, ?9)",
            params![
                Uuid::now_v7().to_string(),
                input.session_id,
                input.device_id,
                input.platform,
                violation_id,
                source_key,
                input.points,
                input.ended_at_utc_ms,
                event_id
            ],
        )?;
        tx.commit()
    }

    #[allow(clippy::too_many_arguments)]
    pub fn insert_segment(
        &mut self,
        session_id: &str,
        device_id: &str,
        platform: &str,
        phase: &str,
        started_at_utc_ms: i64,
        ended_at_utc_ms: i64,
        event_mono_ms: u64,
    ) -> rusqlite::Result<()> {
        if ended_at_utc_ms <= started_at_utc_ms {
            return Ok(());
        }
        let tx = self.conn.transaction()?;
        let payload = json!({
            "platform": platform,
            "phase": phase,
            "started_at_utc_ms": started_at_utc_ms,
            "ended_at_utc_ms": ended_at_utc_ms
        });
        let (event_id, _seq) = append_event(
            &tx,
            session_id,
            device_id,
            "FOCUS_SEGMENT_RECORDED",
            ended_at_utc_ms,
            event_mono_ms,
            &payload,
            false,
        )?;
        tx.execute(
            "INSERT INTO focus_segments(segment_id, session_id, device_id, platform, phase,
                                        started_at_utc_ms, ended_at_utc_ms, event_id)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
            params![
                Uuid::now_v7().to_string(),
                session_id,
                device_id,
                platform,
                phase,
                started_at_utc_ms,
                ended_at_utc_ms,
                event_id
            ],
        )?;
        tx.commit()
    }

    /// Ghi nhận tiến trình bị kill/khởi động lại giữa phiên (append-only, không tự phạt).
    /// Projection `sessions` giữ nguyên trạng thái đang chạy để runner có thể khôi phục.
    pub fn record_interrupted(
        &mut self,
        session_id: &str,
        device_id: &str,
        at_utc_ms: i64,
        mono_ms: u64,
        payload: &Value,
    ) -> rusqlite::Result<()> {
        let tx = self.conn.transaction()?;
        append_event(
            &tx,
            session_id,
            device_id,
            "SESSION_INTERRUPTED",
            at_utc_ms,
            mono_ms,
            payload,
            false,
        )?;
        tx.commit()
    }

    /// Lưu event từ thiết bị khác qua LAN hub và chiếu vào projection báo cáo.
    /// Chỉ nhận khi phiên và thiết bị đã tồn tại (đã pair/join). Idempotent theo event_id;
    /// bút toán điểm vẫn được bảo vệ thêm bởi UNIQUE(source_key).
    #[allow(clippy::too_many_arguments)]
    pub fn ingest_remote_event(
        &mut self,
        event_id: &str,
        session_id: &str,
        device_id: &str,
        seq: i64,
        kind: &str,
        occurred_at_utc_ms: i64,
        device_monotonic_ms: i64,
        payload_json: &str,
    ) -> rusqlite::Result<IngestOutcome> {
        if event_id.trim().is_empty() || session_id.trim().is_empty() {
            return Ok(IngestOutcome::Rejected("INVALID_PAYLOAD".into()));
        }
        let payload: Value = match serde_json::from_str(payload_json) {
            Ok(v) => v,
            Err(_) => return Ok(IngestOutcome::Rejected("INVALID_PAYLOAD".into())),
        };
        let tx = self.conn.transaction()?;
        let device_platform: Option<String> = tx
            .query_row(
                "SELECT platform FROM devices WHERE id = ?1",
                params![device_id],
                |row| row.get(0),
            )
            .optional()?;
        let Some(device_platform) = device_platform else {
            return Ok(IngestOutcome::Rejected("DEVICE_NOT_FOUND".into()));
        };
        if kind == "SESSION_STARTED" {
            // Phiên local của thiết bị đã pair: hub tự tạo projection từ event SESSION_STARTED
            // để báo cáo desktop tổng hợp được dữ liệu Android. Không ghi đè nếu đã tồn tại.
            if !materialize_remote_session(
                &tx,
                session_id,
                device_id,
                &device_platform,
                occurred_at_utc_ms,
                &payload,
            )? {
                return Ok(IngestOutcome::Rejected("INVALID_PAYLOAD".into()));
            }
        } else {
            let session_exists: bool = tx.query_row(
                "SELECT EXISTS(SELECT 1 FROM sessions WHERE id = ?1)",
                params![session_id],
                |row| row.get(0),
            )?;
            if !session_exists {
                return Ok(IngestOutcome::Rejected("SESSION_NOT_FOUND".into()));
            }
        }

        let inserted = tx.execute(
            "INSERT OR IGNORE INTO session_events(event_id, session_id, device_id, seq, kind,
                                                  occurred_at_utc_ms, device_monotonic_ms, payload_json)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
            params![
                event_id,
                session_id,
                device_id,
                seq,
                kind,
                occurred_at_utc_ms,
                device_monotonic_ms,
                payload_json
            ],
        )?;
        if inserted == 0 {
            return Ok(IngestOutcome::Duplicate);
        }

        match kind {
            "PHASE_CHANGED" => {
                let to = payload.get("to").and_then(Value::as_str).unwrap_or("");
                if matches!(to, "RUNNING" | "GRACE" | "PENALIZED") {
                    tx.execute(
                        "UPDATE sessions SET state = ?1
                         WHERE id = ?2 AND state IN ('RUNNING','GRACE','PENALIZED')",
                        params![to, session_id],
                    )?;
                }
            }
            "SESSION_COMPLETED" => {
                let completed_at = payload
                    .get("completed_at_utc_ms")
                    .and_then(Value::as_i64)
                    .unwrap_or(occurred_at_utc_ms);
                tx.execute(
                    "UPDATE sessions SET state = 'COMPLETED', ended_at_utc_ms = ?1, end_reason = 'DEADLINE'
                     WHERE id = ?2 AND state IN ('RUNNING','GRACE','PENALIZED')",
                    params![completed_at, session_id],
                )?;
            }
            "SESSION_ABANDONED" => {
                let Some(violation_id) = payload
                    .get("violation_id")
                    .and_then(Value::as_str)
                    .filter(|s| !s.is_empty())
                else {
                    return Ok(IngestOutcome::Rejected("INVALID_PAYLOAD".into()));
                };
                let points = payload
                    .get("points")
                    .and_then(Value::as_i64)
                    .unwrap_or(0);
                if points <= 0 {
                    return Ok(IngestOutcome::Rejected("INVALID_PAYLOAD".into()));
                }
                let abandoned_at = payload
                    .get("abandoned_at_utc_ms")
                    .and_then(Value::as_i64)
                    .unwrap_or(occurred_at_utc_ms);
                let source_key = payload
                    .get("source_key")
                    .and_then(Value::as_str)
                    .filter(|s| !s.is_empty())
                    .map(str::to_string)
                    .unwrap_or_else(|| format!("abandon:{session_id}"));
                let platform = payload
                    .get("platform")
                    .and_then(Value::as_str)
                    .filter(|p| matches!(*p, "windows" | "android"))
                    .unwrap_or(device_platform.as_str());
                let started_at: i64 = tx.query_row(
                    "SELECT started_at_utc_ms FROM sessions WHERE id = ?1",
                    params![session_id],
                    |row| row.get(0),
                )?;
                let distraction_ms = (abandoned_at - started_at).max(0);
                tx.execute(
                    "INSERT OR IGNORE INTO violations(id, session_id, device_id, platform, kind,
                                                      app_id, app_label, window_title,
                                                      episode_started_at_utc_ms, penalized_at_utc_ms,
                                                      distraction_ms, points, event_id)
                     VALUES (?1, ?2, ?3, ?4, 'ABANDON', NULL, NULL, NULL, ?5, ?6, ?7, ?8, ?9)",
                    params![
                        violation_id,
                        session_id,
                        device_id,
                        platform,
                        started_at,
                        abandoned_at,
                        distraction_ms,
                        points,
                        event_id
                    ],
                )?;
                tx.execute(
                    "INSERT OR IGNORE INTO penalty_ledger(entry_id, session_id, device_id, platform,
                                                          violation_id, source_key, reason, points,
                                                          occurred_at_utc_ms, event_id)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, 'EARLY_ABANDON', ?7, ?8, ?9)",
                    params![
                        Uuid::now_v7().to_string(),
                        session_id,
                        device_id,
                        platform,
                        violation_id,
                        source_key,
                        points,
                        abandoned_at,
                        event_id
                    ],
                )?;
                tx.execute(
                    "UPDATE sessions SET state = 'ABANDONED', ended_at_utc_ms = ?1, end_reason = 'EARLY_ABANDON'
                     WHERE id = ?2 AND state IN ('RUNNING','GRACE','PENALIZED')",
                    params![abandoned_at, session_id],
                )?;
            }
            "VIOLATION_RECORDED" => {
                let Some(violation_id) = payload
                    .get("violation_id")
                    .and_then(Value::as_str)
                    .filter(|s| !s.is_empty())
                else {
                    return Ok(IngestOutcome::Rejected("INVALID_PAYLOAD".into()));
                };
                let source_key = payload
                    .get("source_key")
                    .and_then(Value::as_str)
                    .filter(|s| !s.is_empty())
                    .map(str::to_string)
                    .unwrap_or_else(|| format!("violation:{violation_id}"));
                let platform = payload
                    .get("platform")
                    .and_then(Value::as_str)
                    .filter(|p| matches!(*p, "windows" | "android"))
                    .unwrap_or(device_platform.as_str());
                let vkind = payload
                    .get("platform_kind")
                    .or_else(|| payload.get("kind"))
                    .and_then(Value::as_str)
                    .unwrap_or("DISTRACTION");
                let reason = match vkind {
                    "DISTRACTION" => "DISTRACTION",
                    "ABANDON" => "EARLY_ABANDON",
                    "PROCESS_DEATH" => "PROCESS_DEATH",
                    _ => return Ok(IngestOutcome::Rejected("INVALID_PAYLOAD".into())),
                };
                let points = payload
                    .get("points")
                    .and_then(Value::as_i64)
                    .unwrap_or(0);
                if points <= 0 {
                    return Ok(IngestOutcome::Rejected("INVALID_PAYLOAD".into()));
                }
                let distraction_ms = payload
                    .get("distraction_ms")
                    .and_then(Value::as_i64)
                    .unwrap_or(0)
                    .max(0);
                let episode_started = payload
                    .get("episode_started_at_utc_ms")
                    .and_then(Value::as_i64)
                    .unwrap_or(occurred_at_utc_ms);
                let app_id = payload.get("app_id").and_then(Value::as_str);
                let app_label = payload.get("app_label").and_then(Value::as_str);
                let window_title = payload.get("window_title").and_then(Value::as_str);

                tx.execute(
                    "INSERT OR IGNORE INTO violations(id, session_id, device_id, platform, kind,
                                                      app_id, app_label, window_title,
                                                      episode_started_at_utc_ms, penalized_at_utc_ms,
                                                      distraction_ms, points, event_id)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)",
                    params![
                        violation_id,
                        session_id,
                        device_id,
                        platform,
                        vkind,
                        app_id,
                        app_label,
                        window_title,
                        episode_started,
                        occurred_at_utc_ms,
                        distraction_ms,
                        points,
                        event_id
                    ],
                )?;
                tx.execute(
                    "INSERT OR IGNORE INTO penalty_ledger(entry_id, session_id, device_id, platform,
                                                          violation_id, source_key, reason, points,
                                                          occurred_at_utc_ms, event_id)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)",
                    params![
                        Uuid::now_v7().to_string(),
                        session_id,
                        device_id,
                        platform,
                        violation_id,
                        source_key,
                        reason,
                        points,
                        occurred_at_utc_ms,
                        event_id
                    ],
                )?;
                // Thiết bị ghi vi phạm đồng nghĩa phiên đã sang PENALIZED; không hạ trạng thái
                // nếu event đến trễ sau khi thiết bị đã quay lại RUNNING/COMPLETED.
                tx.execute(
                    "UPDATE sessions SET state = 'PENALIZED'
                     WHERE id = ?1 AND state IN ('RUNNING','GRACE')",
                    params![session_id],
                )?;
            }
            "FOCUS_SEGMENT_RECORDED" => {
                let phase = payload
                    .get("phase")
                    .and_then(Value::as_str)
                    .unwrap_or("");
                if !matches!(phase, "RUNNING" | "GRACE" | "PENALIZED") {
                    return Ok(IngestOutcome::Rejected("INVALID_PAYLOAD".into()));
                }
                let started = payload
                    .get("started_at_utc_ms")
                    .and_then(Value::as_i64)
                    .unwrap_or(occurred_at_utc_ms);
                let ended = payload
                    .get("ended_at_utc_ms")
                    .and_then(Value::as_i64)
                    .unwrap_or(occurred_at_utc_ms);
                if ended < started {
                    return Ok(IngestOutcome::Rejected("INVALID_PAYLOAD".into()));
                }
                let platform = payload
                    .get("platform")
                    .and_then(Value::as_str)
                    .filter(|p| matches!(*p, "windows" | "android"))
                    .unwrap_or(device_platform.as_str());
                let segment_id = payload
                    .get("segment_id")
                    .and_then(Value::as_str)
                    .filter(|s| !s.is_empty())
                    .map(str::to_string)
                    .unwrap_or_else(|| format!("seg:{event_id}"));
                tx.execute(
                    "INSERT OR IGNORE INTO focus_segments(segment_id, session_id, device_id, platform,
                                                          phase, started_at_utc_ms, ended_at_utc_ms, event_id)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
                    params![
                        segment_id,
                        session_id,
                        device_id,
                        platform,
                        phase,
                        started,
                        ended,
                        event_id
                    ],
                )?;
            }
            _ => {}
        }

        tx.commit()?;
        Ok(IngestOutcome::Accepted)
    }
}

/// Tạo projection `sessions` cho phiên do thiết bị khác (đã pair) khởi tạo qua event SESSION_STARTED.
/// Trả `Ok(false)` nếu payload thiếu dữ liệu bắt buộc. Phiên đã tồn tại thì giữ nguyên (idempotent).
fn materialize_remote_session(
    tx: &rusqlite::Transaction<'_>,
    session_id: &str,
    device_id: &str,
    device_platform: &str,
    occurred_at_utc_ms: i64,
    payload: &Value,
) -> rusqlite::Result<bool> {
    let exists: bool = tx.query_row(
        "SELECT EXISTS(SELECT 1 FROM sessions WHERE id = ?1)",
        params![session_id],
        |row| row.get(0),
    )?;
    if exists {
        return Ok(true);
    }
    let Some(task) = payload
        .get("task")
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty())
    else {
        return Ok(false);
    };
    let Some(config) = payload.get("config").and_then(Value::as_object) else {
        return Ok(false);
    };
    let Some(duration_ms) = config.get("duration_ms").and_then(Value::as_i64).filter(|v| *v > 0) else {
        return Ok(false);
    };
    let Some(penalty_points) = config
        .get("penalty_points")
        .and_then(Value::as_i64)
        .filter(|v| *v > 0)
    else {
        return Ok(false);
    };
    let Some(abandon_points) = config
        .get("abandon_penalty_points")
        .and_then(Value::as_i64)
        .filter(|v| *v > 0)
    else {
        return Ok(false);
    };
    let grace_period_ms = config
        .get("grace_period_ms")
        .and_then(Value::as_i64)
        .unwrap_or(30_000)
        .max(0);
    let warning_at_ms = config
        .get("warning_at_ms")
        .and_then(Value::as_i64)
        .unwrap_or(10_000)
        .max(0);
    let clean_return_ms = config
        .get("clean_return_ms")
        .and_then(Value::as_i64)
        .unwrap_or(5_000)
        .max(0);
    let allowed_targets_json = config
        .get("allowed_targets")
        .and_then(Value::as_array)
        .map(|arr| {
            let targets: Vec<String> = arr
                .iter()
                .filter_map(Value::as_str)
                .map(|s| s.trim().to_lowercase())
                .filter(|s| !s.is_empty())
                .collect();
            serde_json::to_string(&targets).unwrap_or_else(|_| "[]".into())
        })
        .unwrap_or_else(|| "[]".into());
    let started_at = payload
        .get("started_at_utc_ms")
        .and_then(Value::as_i64)
        .unwrap_or(occurred_at_utc_ms);
    let deadline_at = payload
        .get("deadline_at_utc_ms")
        .and_then(Value::as_i64)
        .unwrap_or(started_at + duration_ms);
    tx.execute(
        "INSERT OR IGNORE INTO sessions(id, task, platform, duration_ms, grace_period_ms, warning_at_ms,
                                        penalty_points, abandon_penalty_points, clean_return_ms,
                                        allowed_targets_json, authority_device_id, fencing_token,
                                        revision, state, started_at_utc_ms, deadline_at_utc_ms,
                                        ended_at_utc_ms, end_reason, created_at_utc_ms)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, 1, 0, 'RUNNING', ?12, ?13, NULL, NULL, ?14)",
        params![
            session_id,
            task,
            device_platform,
            duration_ms,
            grace_period_ms,
            warning_at_ms,
            penalty_points,
            abandon_points,
            clean_return_ms,
            allowed_targets_json,
            device_id,
            started_at,
            deadline_at,
            occurred_at_utc_ms
        ],
    )?;
    Ok(true)
}
