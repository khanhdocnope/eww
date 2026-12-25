use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct Policy {
    pub duration_ms: u64,
    pub grace_period_ms: u64,
    pub warning_at_ms: u64,
    pub penalty_points: u32,
    pub abandon_penalty_points: u32,
    pub clean_return_ms: u64,
    #[serde(default)]
    pub allowed_targets: Vec<String>,
}

impl Policy {
    pub const DEFAULT_WARNING_MS: u64 = 10_000;
    pub const DEFAULT_GRACE_MS: u64 = 30_000;
    pub const DEFAULT_PENALTY_POINTS: u32 = 5;
    pub const DEFAULT_ABANDON_POINTS: u32 = 20;
    pub const DEFAULT_CLEAN_RETURN_MS: u64 = 5_000;

    pub fn from_request(
        duration_minutes: u32,
        grace_period_seconds: u32,
        penalty_points: Option<u32>,
        abandon_penalty_points: Option<u32>,
        allowed_targets: Vec<String>,
    ) -> Result<Self, String> {
        if !(1..=480).contains(&duration_minutes) {
            return Err("duration_minutes phải trong khoảng 1..=480".into());
        }
        if grace_period_seconds > 300 {
            return Err("grace_period_seconds phải trong khoảng 0..=300".into());
        }
        let policy = Self {
            duration_ms: duration_minutes as u64 * 60_000,
            grace_period_ms: grace_period_seconds as u64 * 1_000,
            warning_at_ms: Self::DEFAULT_WARNING_MS,
            penalty_points: penalty_points.unwrap_or(Self::DEFAULT_PENALTY_POINTS),
            abandon_penalty_points: abandon_penalty_points.unwrap_or(Self::DEFAULT_ABANDON_POINTS),
            clean_return_ms: Self::DEFAULT_CLEAN_RETURN_MS,
            allowed_targets: normalize_targets(allowed_targets),
        };
        policy.validate()?;
        Ok(policy)
    }

    pub fn validate(&self) -> Result<(), String> {
        if self.duration_ms == 0 {
            return Err("duration_ms phải > 0".into());
        }
        if self.grace_period_ms > 300_000 {
            return Err("grace_period_ms tối đa 300000".into());
        }
        if self.penalty_points == 0 || self.penalty_points > 10_000 {
            return Err("penalty_points phải trong khoảng 1..=10000".into());
        }
        if self.abandon_penalty_points == 0 || self.abandon_penalty_points > 10_000 {
            return Err("abandon_penalty_points phải trong khoảng 1..=10000".into());
        }
        Ok(())
    }

    pub fn is_allowed(&self, process_name: &str) -> bool {
        let needle = process_name.to_ascii_lowercase();
        self.allowed_targets.iter().any(|t| t == &needle)
    }
}

pub fn normalize_targets(targets: Vec<String>) -> Vec<String> {
    let mut out: Vec<String> = targets
        .into_iter()
        .map(|t| t.trim().to_ascii_lowercase())
        .filter(|t| !t.is_empty())
        .collect();
    out.sort();
    out.dedup();
    out
}

/// Tên tiến trình bị bỏ qua mặc định trên desktop.
pub const IGNORED_WINDOWS_PROCESSES: &[&str] = &[
    "focusguard.exe",
    "local-focus-guard.exe",
    "searchhost.exe",
    "startmenuexperiencehost.exe",
    "shellexperiencehost.exe",
    "textinputhost.exe",
    "lockapp.exe",
];
