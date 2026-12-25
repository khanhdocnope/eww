use serde::{Deserialize, Serialize};

use super::policy::Policy;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Phase {
    Idle,
    Running,
    Grace,
    Penalized,
    Abandoned,
    Completed,
}

impl Phase {
    pub fn is_active(self) -> bool {
        matches!(self, Phase::Running | Phase::Grace | Phase::Penalized)
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Offender {
    pub app_id: String,
    #[serde(default)]
    pub app_label: Option<String>,
    #[serde(default)]
    pub window_title: Option<String>,
}

#[derive(Clone, Debug, PartialEq)]
pub enum Effect {
    Warn {
        offending: Offender,
        grace_left_ms: u64,
    },
    Violation {
        offending: Offender,
        distraction_ms: u64,
        points: u32,
    },
    Guard {
        on: bool,
    },
    Minimize {
        app_id: String,
    },
    Completed,
    Abandoned {
        points: u32,
    },
}

impl Effect {
    /// Chuỗi ổn định dùng cho test vector dùng chung với Kotlin.
    pub fn kind(&self) -> String {
        match self {
            Effect::Warn { .. } => "Warn".to_string(),
            Effect::Violation { points, .. } => format!("Violation:{points}"),
            Effect::Guard { on: true } => "GuardOn".to_string(),
            Effect::Guard { on: false } => "GuardOff".to_string(),
            Effect::Minimize { .. } => "Minimize".to_string(),
            Effect::Completed => "Completed".to_string(),
            Effect::Abandoned { points } => format!("Abandoned:{points}"),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
struct Episode {
    started_mono_ms: u64,
    offending: Offender,
    warned: bool,
}

/// State machine thuần. Không đọc giờ, DB hay OS.
#[derive(Clone, Debug)]
pub struct Engine {
    pub phase: Phase,
    pub policy: Policy,
    pub started_mono_ms: u64,
    pub deadline_mono_ms: u64,
    pub phase_started_mono_ms: u64,
    episode: Option<Episode>,
    compliant_since_mono_ms: Option<u64>,
}

impl Engine {
    pub fn start(policy: Policy, now_mono_ms: u64) -> Self {
        let deadline_mono_ms = now_mono_ms.saturating_add(policy.duration_ms);
        Self {
            phase: Phase::Running,
            policy,
            started_mono_ms: now_mono_ms,
            deadline_mono_ms,
            phase_started_mono_ms: now_mono_ms,
            episode: None,
            compliant_since_mono_ms: Some(now_mono_ms),
        }
    }

    pub fn is_active(&self) -> bool {
        self.phase.is_active()
    }

    /// Khôi phục phiên đang chạy sau khi tiến trình khởi động lại (đưa về RUNNING với thời gian còn lại).
    pub fn resume_running(policy: Policy, remaining_ms: u64, now_mono_ms: u64) -> Self {
        Self::resume_phase(policy, Phase::Running, remaining_ms, now_mono_ms)
    }

    /// Khôi phục phiên với phase đã lưu; episode đang dở không được khôi phục (bắt đầu lại ân hạn).
    pub fn resume_phase(
        policy: Policy,
        phase: Phase,
        remaining_ms: u64,
        now_mono_ms: u64,
    ) -> Self {
        let phase = if phase.is_active() { phase } else { Phase::Running };
        Self {
            phase,
            deadline_mono_ms: now_mono_ms.saturating_add(remaining_ms),
            started_mono_ms: now_mono_ms.saturating_sub(policy.duration_ms.saturating_sub(remaining_ms)),
            phase_started_mono_ms: now_mono_ms,
            policy,
            episode: None,
            compliant_since_mono_ms: if phase == Phase::Penalized { None } else { Some(now_mono_ms) },
        }
    }

    pub fn remaining_ms(&self, now_mono_ms: u64) -> u64 {
        self.deadline_mono_ms.saturating_sub(now_mono_ms)
    }

    pub fn active_offender(&self) -> Option<&Offender> {
        self.episode.as_ref().map(|e| &e.offending)
    }

    pub fn tick(&mut self, now_mono_ms: u64, offending: Option<Offender>) -> Vec<Effect> {
        let mut effects = Vec::new();

        if !self.phase.is_active() {
            return effects;
        }

        // Hết giờ luôn thắng mọi trạng thái xao nhãng đang dở.
        if now_mono_ms >= self.deadline_mono_ms {
            self.phase = Phase::Completed;
            self.episode = None;
            effects.push(Effect::Guard { on: false });
            effects.push(Effect::Completed);
            return effects;
        }

        match self.phase {
            Phase::Running => {
                if let Some(off) = offending {
                    if self.policy.grace_period_ms == 0 {
                        self.phase = Phase::Penalized;
                        self.phase_started_mono_ms = now_mono_ms;
                        self.episode = None;
                        self.compliant_since_mono_ms = None;
                        effects.push(Effect::Guard { on: true });
                        effects.push(Effect::Violation {
                            offending: off,
                            distraction_ms: 0,
                            points: self.policy.penalty_points,
                        });
                    } else {
                        let warn_now = self.policy.grace_period_ms < self.policy.warning_at_ms;
                        self.phase = Phase::Grace;
                        self.phase_started_mono_ms = now_mono_ms;
                        self.compliant_since_mono_ms = None;
                        self.episode = Some(Episode {
                            started_mono_ms: now_mono_ms,
                            offending: off.clone(),
                            warned: warn_now,
                        });
                        if warn_now {
                            effects.push(Effect::Warn {
                                offending: off,
                                grace_left_ms: self.policy.grace_period_ms,
                            });
                        }
                    }
                }
            }

            Phase::Grace => {
                let Some(off) = offending else {
                    self.phase = Phase::Running;
                    self.phase_started_mono_ms = now_mono_ms;
                    self.episode = None;
                    self.compliant_since_mono_ms = Some(now_mono_ms);
                    return effects;
                };

                let elapsed = now_mono_ms.saturating_sub(self.phase_started_mono_ms);
                let warn_at = self.policy.warning_at_ms.min(self.policy.grace_period_ms);
                let mut warn_effect = None;
                let mut violation = None;

                {
                    let ep = self.episode.get_or_insert_with(|| Episode {
                        started_mono_ms: self.phase_started_mono_ms,
                        offending: off.clone(),
                        warned: false,
                    });
                    ep.offending = off.clone();

                    if !ep.warned && elapsed >= warn_at {
                        ep.warned = true;
                        warn_effect = Some(Effect::Warn {
                            offending: off.clone(),
                            grace_left_ms: self
                                .policy
                                .grace_period_ms
                                .saturating_sub(elapsed),
                        });
                    }

                    if elapsed >= self.policy.grace_period_ms {
                        violation = Some(Effect::Violation {
                            offending: ep.offending.clone(),
                            distraction_ms: now_mono_ms.saturating_sub(ep.started_mono_ms),
                            points: self.policy.penalty_points,
                        });
                    }
                }

                if let Some(w) = warn_effect {
                    effects.push(w);
                }
                if let Some(v) = violation {
                    self.phase = Phase::Penalized;
                    self.phase_started_mono_ms = now_mono_ms;
                    self.episode = None;
                    self.compliant_since_mono_ms = None;
                    effects.push(Effect::Guard { on: true });
                    effects.push(v);
                }
            }

            Phase::Penalized => {
                if let Some(off) = offending {
                    self.compliant_since_mono_ms = None;
                    // Runner debounce theo app; engine chỉ phát ý định.
                    effects.push(Effect::Minimize { app_id: off.app_id });
                } else {
                    let since = match self.compliant_since_mono_ms {
                        Some(v) => v,
                        None => {
                            self.compliant_since_mono_ms = Some(now_mono_ms);
                            now_mono_ms
                        }
                    };
                    if now_mono_ms.saturating_sub(since) >= self.policy.clean_return_ms {
                        self.phase = Phase::Running;
                        self.phase_started_mono_ms = now_mono_ms;
                        self.compliant_since_mono_ms = Some(now_mono_ms);
                        effects.push(Effect::Guard { on: false });
                    }
                }
            }

            Phase::Idle | Phase::Abandoned | Phase::Completed => {}
        }

        effects
    }

    pub fn abandon(&mut self, now_mono_ms: u64, confirmed: bool) -> Vec<Effect> {
        if !confirmed || !self.phase.is_active() {
            return Vec::new();
        }
        self.phase = Phase::Abandoned;
        self.phase_started_mono_ms = now_mono_ms;
        self.episode = None;
        vec![
            Effect::Guard { on: false },
            Effect::Abandoned {
                points: self.policy.abandon_penalty_points,
            },
        ]
    }
}
