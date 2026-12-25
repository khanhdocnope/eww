use std::collections::HashSet;
use std::sync::Mutex;
use std::time::{Duration, Instant};

use serde::Serialize;
use serde_json::json;
use uuid::Uuid;

use crate::db::Db;
use crate::domain::{Engine, Phase};

/// Khoá `app_config` lưu anchor khôi phục phiên (mono + remaining + boot offset).
pub const ACTIVE_ANCHOR_KEY: &str = "active_anchor";
/// Sai lệch tối đa giữa boot offset đã lưu và hiện tại để coi là cùng một lần boot.
pub const SAME_BOOT_TOLERANCE_MS: i64 = 30_000;

#[derive(Clone, Debug)]
pub struct PairCode {
    pub code: String,
    pub expires_at: Instant,
}

impl PairCode {
    pub fn generate() -> Self {
        let n = (Uuid::new_v4().as_u128() % 1_000_000) as u32;
        Self {
            code: format!("{n:06}"),
            expires_at: Instant::now() + Duration::from_secs(120),
        }
    }

    pub fn expires_in_secs(&self) -> u64 {
        self.expires_at.saturating_duration_since(Instant::now()).as_secs()
    }

    pub fn is_valid(&self, code: &str) -> bool {
        self.expires_at > Instant::now() && self.code == code
    }

    /// Mã ghép đôi dùng một lần: nếu hợp lệ thì tiêu thụ và sinh mã mới ngay.
    pub fn consume_if_valid(&mut self, code: &str) -> bool {
        if self.is_valid(code) {
            *self = Self::generate();
            true
        } else {
            false
        }
    }
}

#[derive(Clone, Debug)]
pub struct OpenSegment {
    pub phase: String,
    pub started_at_utc_ms: i64,
}

#[derive(Default)]
pub struct Runtime {
    pub engine: Option<Engine>,
    pub session_id: Option<String>,
    pub task: Option<String>,
    pub started_at_utc_ms: i64,
    pub phase_started_wall_ms: i64,
    pub open_segment: Option<OpenSegment>,
    pub revision: i64,
    pub fencing_token: i64,
    pub guard_on: bool,
    pub last_anchor_save_mono_ms: u64,
}

/// Ghi anchor hiện tại của phiên đang chạy để lần khởi động sau khôi phục đúng thời gian.
/// Lỗi ghi config bị bỏ qua (sẽ thử lại ở tick sau); không ảnh hưởng vòng đếm giờ.
pub fn save_anchor(db: &Db, rt: &Runtime, now_mono: u64, now_wall: i64) {
    let (Some(engine), Some(session_id)) = (rt.engine.as_ref(), rt.session_id.as_ref()) else {
        return;
    };
    if !engine.is_active() {
        return;
    }
    let anchor = json!({
        "session_id": session_id,
        "mono_ms": now_mono,
        "remaining_ms": engine.remaining_ms(now_mono),
        "boot_utc_offset_ms": now_wall - now_mono as i64,
        "saved_at_utc_ms": now_wall
    });
    let _ = db.set_config(ACTIVE_ANCHOR_KEY, &anchor.to_string(), now_wall);
}

pub fn clear_anchor(db: &Db, now_wall: i64) {
    let _ = db.set_config(ACTIVE_ANCHOR_KEY, "null", now_wall);
}

/// Thời gian còn lại ước lượng khi khôi phục phiên sau khi tiến trình chết.
/// - Cùng lần boot (boot offset khớp trong ngưỡng): trừ đúng thời gian monotonic đã trôi qua.
/// - Khác lần boot/không có anchor: dùng wall deadline (chỉ là ước lượng).
pub fn recovery_remaining_ms(
    now_mono: u64,
    now_wall: i64,
    session_id: &str,
    deadline_at_utc_ms: i64,
    anchor: Option<&serde_json::Value>,
) -> (u64, bool) {
    let boot_offset = now_wall - now_mono as i64;
    let same_boot = anchor
        .and_then(|a| {
            let sid = a.get("session_id")?.as_str()?;
            let saved_offset = a.get("boot_utc_offset_ms")?.as_i64()?;
            Some(sid == session_id && (saved_offset - boot_offset).abs() <= SAME_BOOT_TOLERANCE_MS)
        })
        .unwrap_or(false);
    let remaining = if same_boot {
        let a = anchor.expect("anchor exists when same_boot");
        let saved_mono = a.get("mono_ms").and_then(|v| v.as_u64()).unwrap_or(now_mono);
        let saved_remaining = a.get("remaining_ms").and_then(|v| v.as_u64()).unwrap_or(0);
        saved_remaining.saturating_sub(now_mono.saturating_sub(saved_mono))
    } else {
        (deadline_at_utc_ms - now_wall).max(0) as u64
    };
    (remaining, same_boot)
}

pub struct AppState {
    pub db: Mutex<Db>,
    pub runtime: Mutex<Runtime>,
    pub device_id: String,
    pub device_name: String,
    pub pair: Mutex<PairCode>,
    pub tokens: Mutex<HashSet<String>>,
}

#[derive(Clone, Debug, Serialize)]
pub struct SessionView {
    pub active: bool,
    pub phase: String,
    pub session_id: Option<String>,
    pub task: Option<String>,
    pub platform: String,
    pub started_at_utc_ms: Option<i64>,
    pub deadline_at_utc_ms: Option<i64>,
    pub remaining_ms: u64,
    pub elapsed_ms: u64,
    pub duration_ms: u64,
    pub grace_period_ms: u64,
    pub penalty_points: u32,
    pub abandon_penalty_points: u32,
    pub clean_return_ms: u64,
    pub allowed_targets: Vec<String>,
    pub guard_on: bool,
    pub revision: i64,
    pub guard_active: bool,
}

impl Runtime {
    pub fn empty_view() -> SessionView {
        SessionView {
            active: false,
            phase: "IDLE".into(),
            session_id: None,
            task: None,
            platform: "windows".into(),
            started_at_utc_ms: None,
            deadline_at_utc_ms: None,
            remaining_ms: 0,
            elapsed_ms: 0,
            duration_ms: 0,
            grace_period_ms: 30_000,
            penalty_points: 5,
            abandon_penalty_points: 20,
            clean_return_ms: 5_000,
            allowed_targets: Vec::new(),
            guard_on: false,
            revision: 0,
            guard_active: false,
        }
    }

    pub fn view(&self, now_mono_ms: u64, _now_utc_ms: i64) -> SessionView {
        let Some(engine) = self.engine.as_ref() else {
            return Self::empty_view();
        };
        let active = engine.is_active();
        let remaining = engine.remaining_ms(now_mono_ms);
        let duration_in_run = now_mono_ms.saturating_sub(engine.started_mono_ms);
        let elapsed = if active {
            duration_in_run.min(engine.policy.duration_ms)
        } else {
            engine.policy.duration_ms
        };
        let phase = phase_str(engine.phase);
        SessionView {
            active,
            phase: phase.to_string(),
            session_id: self.session_id.clone(),
            task: self.task.clone(),
            platform: "windows".into(),
            started_at_utc_ms: Some(self.started_at_utc_ms),
            deadline_at_utc_ms: Some(self.started_at_utc_ms + engine.policy.duration_ms as i64),
            remaining_ms: if active { remaining } else { 0 },
            elapsed_ms: elapsed,
            duration_ms: engine.policy.duration_ms,
            grace_period_ms: engine.policy.grace_period_ms,
            penalty_points: engine.policy.penalty_points,
            abandon_penalty_points: engine.policy.abandon_penalty_points,
            clean_return_ms: engine.policy.clean_return_ms,
            allowed_targets: engine.policy.allowed_targets.clone(),
            guard_on: self.guard_on,
            revision: self.revision,
            guard_active: active && engine.phase == Phase::Penalized,
        }
    }
}

pub fn phase_str(phase: Phase) -> &'static str {
    match phase {
        Phase::Idle => "IDLE",
        Phase::Running => "RUNNING",
        Phase::Grace => "GRACE",
        Phase::Penalized => "PENALIZED",
        Phase::Abandoned => "ABANDONED",
        Phase::Completed => "COMPLETED",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const BOOT_BASE: i64 = 1_700_000_000_000;

    fn anchor(mono_ms: u64, remaining_ms: u64, boot_offset_ms: i64) -> serde_json::Value {
        json!({
            "session_id": "sess-1",
            "mono_ms": mono_ms,
            "remaining_ms": remaining_ms,
            "boot_utc_offset_ms": boot_offset_ms,
            "saved_at_utc_ms": BOOT_BASE + mono_ms as i64
        })
    }

    #[test]
    fn recovery_uses_monotonic_elapsed_when_same_boot() {
        let now_mono = 130_000u64;
        let boot_offset = BOOT_BASE - 100_000i64;
        let now_wall = boot_offset + now_mono as i64;
        let a = anchor(100_000, 60_000, boot_offset);
        let (remaining, same_boot) =
            recovery_remaining_ms(now_mono, now_wall, "sess-1", BOOT_BASE + 60_000, Some(&a));
        assert!(same_boot);
        assert_eq!(remaining, 30_000);
    }

    #[test]
    fn recovery_falls_back_to_wall_deadline_when_boot_changed() {
        let now_mono = 12_000u64;
        let now_wall = BOOT_BASE + 15_000;
        // Boot offset cũ lệch xa (máy đã reboot): không tin monotonic anchor.
        let a = anchor(100_000, 60_000, BOOT_BASE - 100_000 - 500_000);
        let deadline = BOOT_BASE + 60_000;
        let (remaining, same_boot) =
            recovery_remaining_ms(now_mono, now_wall, "sess-1", deadline, Some(&a));
        assert!(!same_boot);
        assert_eq!(remaining, 45_000);
    }

    #[test]
    fn recovery_without_anchor_or_expired_clamps_to_zero() {
        let now_wall = BOOT_BASE + 90_000;
        let (remaining, same_boot) =
            recovery_remaining_ms(5_000, now_wall, "sess-1", BOOT_BASE + 60_000, None);
        assert!(!same_boot);
        assert_eq!(remaining, 0);

        // Anchor thuộc phiên khác cũng bị bỏ qua.
        let other = anchor(100_000, 60_000, now_wall - 5_000);
        let (remaining, same_boot) =
            recovery_remaining_ms(5_000, now_wall, "sess-other", BOOT_BASE + 200_000, Some(&other));
        assert!(!same_boot);
        assert_eq!(remaining, 110_000);
    }
}
