export type Phase = "IDLE" | "RUNNING" | "GRACE" | "PENALIZED" | "ABANDONED" | "COMPLETED";

export interface SessionView {
  active: boolean;
  phase: Phase;
  session_id: string | null;
  task: string | null;
  platform: string;
  started_at_utc_ms: number | null;
  deadline_at_utc_ms: number | null;
  remaining_ms: number;
  elapsed_ms: number;
  duration_ms: number;
  grace_period_ms: number;
  penalty_points: number;
  abandon_penalty_points: number;
  clean_return_ms: number;
  allowed_targets: string[];
  guard_on: boolean;
  revision: number;
  guard_active: boolean;
}

export interface StartRequest {
  task: string;
  durationMinutes: number;
  gracePeriodSeconds?: number;
  penaltyPoints?: number;
  abandonPenaltyPoints?: number;
  allowedTargets?: string[];
}

export interface OffenderRow {
  platform: "windows" | "android";
  app_id: string;
  app_label: string | null;
  count: number;
  penalty_points: number;
  distraction_ms: number;
}

export interface ReportSlice {
  focus_ms: number;
  grace_ms: number;
  penalized_ms: number;
  focus_rate: number | null;
  completion_rate: number | null;
  penalty_points: number;
  completed: number;
  abandoned: number;
  top_offenders: OffenderRow[];
}

export interface Report {
  schema_version: number;
  window: { days: 7 | 30; start_utc_ms: number; end_utc_ms: number };
  desktop: ReportSlice;
  android: ReportSlice;
  overall: ReportSlice;
}

export interface LanInfo {
  code: string;
  expires_in_sec: number;
  port: number;
  paired_devices: number;
}

export interface GuardEvent {
  kind: "warn" | "violation" | "guard" | "completed" | "abandoned";
  on?: boolean;
  points?: number;
  app_id?: string;
  grace_left_ms?: number;
}
