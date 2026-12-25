PRAGMA journal_mode = WAL;
PRAGMA foreign_keys = ON;
PRAGMA busy_timeout = 3000;

CREATE TABLE IF NOT EXISTS devices (
  id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  platform TEXT NOT NULL CHECK (platform IN ('windows','android')),
  created_at_utc_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS sessions (
  id TEXT PRIMARY KEY,
  task TEXT NOT NULL,
  platform TEXT NOT NULL CHECK (platform IN ('windows','android')),
  duration_ms INTEGER NOT NULL CHECK (duration_ms > 0),
  grace_period_ms INTEGER NOT NULL DEFAULT 30000 CHECK (grace_period_ms >= 0),
  warning_at_ms INTEGER NOT NULL DEFAULT 10000 CHECK (warning_at_ms >= 0),
  penalty_points INTEGER NOT NULL DEFAULT 5 CHECK (penalty_points > 0),
  abandon_penalty_points INTEGER NOT NULL DEFAULT 20 CHECK (abandon_penalty_points > 0),
  clean_return_ms INTEGER NOT NULL DEFAULT 5000 CHECK (clean_return_ms >= 0),
  allowed_targets_json TEXT NOT NULL DEFAULT '[]',
  authority_device_id TEXT NOT NULL REFERENCES devices(id),
  fencing_token INTEGER NOT NULL DEFAULT 1,
  revision INTEGER NOT NULL DEFAULT 0,
  state TEXT NOT NULL CHECK (state IN ('RUNNING','GRACE','PENALIZED','ABANDONED','COMPLETED')),
  started_at_utc_ms INTEGER NOT NULL,
  deadline_at_utc_ms INTEGER NOT NULL,
  ended_at_utc_ms INTEGER,
  end_reason TEXT,
  created_at_utc_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS session_events (
  event_id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL REFERENCES sessions(id),
  device_id TEXT NOT NULL REFERENCES devices(id),
  seq INTEGER NOT NULL,
  kind TEXT NOT NULL,
  occurred_at_utc_ms INTEGER NOT NULL,
  device_monotonic_ms INTEGER NOT NULL,
  payload_json TEXT NOT NULL,
  UNIQUE (session_id, device_id, seq)
);

CREATE TABLE IF NOT EXISTS violations (
  id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL REFERENCES sessions(id),
  device_id TEXT NOT NULL REFERENCES devices(id),
  platform TEXT NOT NULL CHECK (platform IN ('windows','android')),
  kind TEXT NOT NULL CHECK (kind IN ('DISTRACTION','ABANDON','PROCESS_DEATH')),
  app_id TEXT,
  app_label TEXT,
  window_title TEXT,
  episode_started_at_utc_ms INTEGER NOT NULL,
  penalized_at_utc_ms INTEGER NOT NULL,
  distraction_ms INTEGER NOT NULL CHECK (distraction_ms >= 0),
  points INTEGER NOT NULL CHECK (points > 0),
  event_id TEXT NOT NULL REFERENCES session_events(event_id)
);

CREATE TABLE IF NOT EXISTS penalty_ledger (
  entry_id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL REFERENCES sessions(id),
  device_id TEXT NOT NULL REFERENCES devices(id),
  platform TEXT NOT NULL CHECK (platform IN ('windows','android')),
  violation_id TEXT REFERENCES violations(id),
  source_key TEXT NOT NULL UNIQUE,
  reason TEXT NOT NULL,
  points INTEGER NOT NULL CHECK (points > 0),
  occurred_at_utc_ms INTEGER NOT NULL,
  event_id TEXT NOT NULL REFERENCES session_events(event_id)
);

CREATE TABLE IF NOT EXISTS focus_segments (
  segment_id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL REFERENCES sessions(id),
  device_id TEXT NOT NULL REFERENCES devices(id),
  platform TEXT NOT NULL CHECK (platform IN ('windows','android')),
  phase TEXT NOT NULL CHECK (phase IN ('RUNNING','GRACE','PENALIZED')),
  started_at_utc_ms INTEGER NOT NULL,
  ended_at_utc_ms INTEGER NOT NULL,
  event_id TEXT NOT NULL REFERENCES session_events(event_id),
  CHECK (ended_at_utc_ms >= started_at_utc_ms)
);

CREATE TABLE IF NOT EXISTS session_snapshots (
  session_id TEXT PRIMARY KEY REFERENCES sessions(id),
  authority_device_id TEXT NOT NULL,
  fencing_token INTEGER NOT NULL,
  revision INTEGER NOT NULL,
  phase TEXT NOT NULL,
  issued_at_utc_ms INTEGER NOT NULL,
  lease_expires_at_utc_ms INTEGER NOT NULL,
  authority_monotonic_ms INTEGER NOT NULL,
  remaining_ms INTEGER NOT NULL CHECK (remaining_ms >= 0),
  received_at_utc_ms INTEGER NOT NULL,
  received_monotonic_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS sync_outbox (
  event_id TEXT NOT NULL REFERENCES session_events(event_id),
  target TEXT NOT NULL CHECK (target IN ('lan','cloud')),
  attempts INTEGER NOT NULL DEFAULT 0,
  next_attempt_at_utc_ms INTEGER NOT NULL,
  last_error TEXT,
  delivered_at_utc_ms INTEGER,
  PRIMARY KEY (event_id, target)
);

CREATE TABLE IF NOT EXISTS app_config (
  key TEXT PRIMARY KEY,
  value_json TEXT NOT NULL,
  revision INTEGER NOT NULL DEFAULT 0,
  updated_at_utc_ms INTEGER NOT NULL
);
