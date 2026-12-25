-- Fixture demo cố định cho báo cáo 7/30 ngày (không phụ thuộc "now").
-- Cửa sổ 7 ngày:  [1798166400000, 1798766400000)
-- Cửa sổ 30 ngày: [1796174400000, 1798766400000)
-- Khớp expected_report_7d.json và expected_report_30d.json.
PRAGMA foreign_keys = ON;

INSERT INTO devices(id, name, platform, created_at_utc_ms) VALUES
  ('windows-demo-01', 'PC-Demo', 'windows', 1798166400000),
  ('android-demo-01', 'Pixel-Demo', 'android', 1798166400000);

INSERT INTO sessions(id, task, platform, duration_ms, grace_period_ms, warning_at_ms,
                     penalty_points, abandon_penalty_points, clean_return_ms, allowed_targets_json,
                     authority_device_id, fencing_token, revision, state, started_at_utc_ms,
                     deadline_at_utc_ms, ended_at_utc_ms, end_reason, created_at_utc_ms) VALUES
  ('sess-win-1', 'Ôn Rust', 'windows', 600000, 30000, 10000, 5, 20, 5000, '["code.exe"]',
   'windows-demo-01', 1, 7, 'COMPLETED', 1798700000000, 1798700600000, 1798700600000, 'DEADLINE', 1798700000000),
  ('sess-win-2', 'Viết báo cáo', 'windows', 600000, 30000, 10000, 5, 20, 5000, '["code.exe"]',
   'windows-demo-01', 1, 1, 'ABANDONED', 1798740000000, 1798740600000, 1798740030000, 'EARLY_ABANDON', 1798740000000),
  ('sess-win-old', 'Đọc sách', 'windows', 60000, 30000, 10000, 5, 20, 5000, '[]',
   'windows-demo-01', 1, 1, 'COMPLETED', 1797000000000, 1797000060000, 1797000060000, 'DEADLINE', 1797000000000),
  ('sess-and-1', 'Đọc tài liệu', 'android', 300000, 30000, 10000, 5, 20, 5000, '["com.android.chrome"]',
   'android-demo-01', 1, 4, 'COMPLETED', 1798720000000, 1798720300000, 1798720300000, 'DEADLINE', 1798720000000),
  ('sess-and-2', 'Học từ vựng', 'android', 600000, 30000, 10000, 5, 20, 5000, '[]',
   'android-demo-01', 1, 1, 'ABANDONED', 1798730000000, 1798730600000, 1798730060000, 'EARLY_ABANDON', 1798730000000);

-- sess-win-1 events
INSERT INTO session_events(event_id, session_id, device_id, seq, kind, occurred_at_utc_ms, device_monotonic_ms, payload_json) VALUES
  ('evt-win1-01', 'sess-win-1', 'windows-demo-01', 1, 'SESSION_STARTED', 1798700000000, 1000000,
   '{"platform":"windows","task":"Ôn Rust","started_at_utc_ms":1798700000000,"deadline_at_utc_ms":1798700600000}'),
  ('evt-win1-02', 'sess-win-1', 'windows-demo-01', 2, 'FOCUS_SEGMENT_RECORDED', 1798700200000, 1200000,
   '{"phase":"RUNNING","started_at_utc_ms":1798700000000,"ended_at_utc_ms":1798700200000}'),
  ('evt-win1-03', 'sess-win-1', 'windows-demo-01', 3, 'PHASE_CHANGED', 1798700200000, 1200000,
   '{"from":"RUNNING","to":"GRACE","at_utc_ms":1798700200000}'),
  ('evt-win1-04', 'sess-win-1', 'windows-demo-01', 4, 'FOCUS_SEGMENT_RECORDED', 1798700230000, 1230000,
   '{"phase":"GRACE","started_at_utc_ms":1798700200000,"ended_at_utc_ms":1798700230000}'),
  ('evt-win1-05', 'sess-win-1', 'windows-demo-01', 5, 'VIOLATION_RECORDED', 1798700230000, 1230000,
   '{"violation_id":"viol-win-1a","source_key":"violation:viol-win-1a","platform":"windows","platform_kind":"DISTRACTION","app_id":"youtube.exe","points":5}'),
  ('evt-win1-06', 'sess-win-1', 'windows-demo-01', 6, 'FOCUS_SEGMENT_RECORDED', 1798700260000, 1260000,
   '{"phase":"PENALIZED","started_at_utc_ms":1798700230000,"ended_at_utc_ms":1798700260000}'),
  ('evt-win1-07', 'sess-win-1', 'windows-demo-01', 7, 'PHASE_CHANGED', 1798700260000, 1260000,
   '{"from":"PENALIZED","to":"RUNNING","at_utc_ms":1798700260000}'),
  ('evt-win1-08', 'sess-win-1', 'windows-demo-01', 8, 'FOCUS_SEGMENT_RECORDED', 1798700400000, 1400000,
   '{"phase":"RUNNING","started_at_utc_ms":1798700260000,"ended_at_utc_ms":1798700400000}'),
  ('evt-win1-09', 'sess-win-1', 'windows-demo-01', 9, 'PHASE_CHANGED', 1798700400000, 1400000,
   '{"from":"RUNNING","to":"GRACE","at_utc_ms":1798700400000}'),
  ('evt-win1-10', 'sess-win-1', 'windows-demo-01', 10, 'FOCUS_SEGMENT_RECORDED', 1798700430000, 1430000,
   '{"phase":"GRACE","started_at_utc_ms":1798700400000,"ended_at_utc_ms":1798700430000}'),
  ('evt-win1-11', 'sess-win-1', 'windows-demo-01', 11, 'VIOLATION_RECORDED', 1798700430000, 1430000,
   '{"violation_id":"viol-win-1b","source_key":"violation:viol-win-1b","platform":"windows","platform_kind":"DISTRACTION","app_id":"discord.exe","points":5}'),
  ('evt-win1-12', 'sess-win-1', 'windows-demo-01', 12, 'FOCUS_SEGMENT_RECORDED', 1798700480000, 1480000,
   '{"phase":"PENALIZED","started_at_utc_ms":1798700430000,"ended_at_utc_ms":1798700480000}'),
  ('evt-win1-13', 'sess-win-1', 'windows-demo-01', 13, 'PHASE_CHANGED', 1798700480000, 1480000,
   '{"from":"PENALIZED","to":"RUNNING","at_utc_ms":1798700480000}'),
  ('evt-win1-14', 'sess-win-1', 'windows-demo-01', 14, 'FOCUS_SEGMENT_RECORDED', 1798700600000, 1600000,
   '{"phase":"RUNNING","started_at_utc_ms":1798700480000,"ended_at_utc_ms":1798700600000}'),
  ('evt-win1-15', 'sess-win-1', 'windows-demo-01', 15, 'SESSION_COMPLETED', 1798700600000, 1600000,
   '{"completed_at_utc_ms":1798700600000}');

INSERT INTO focus_segments(segment_id, session_id, device_id, platform, phase, started_at_utc_ms, ended_at_utc_ms, event_id) VALUES
  ('seg-win1-1', 'sess-win-1', 'windows-demo-01', 'windows', 'RUNNING', 1798700000000, 1798700200000, 'evt-win1-02'),
  ('seg-win1-2', 'sess-win-1', 'windows-demo-01', 'windows', 'GRACE', 1798700200000, 1798700230000, 'evt-win1-04'),
  ('seg-win1-3', 'sess-win-1', 'windows-demo-01', 'windows', 'PENALIZED', 1798700230000, 1798700260000, 'evt-win1-06'),
  ('seg-win1-4', 'sess-win-1', 'windows-demo-01', 'windows', 'RUNNING', 1798700260000, 1798700400000, 'evt-win1-08'),
  ('seg-win1-5', 'sess-win-1', 'windows-demo-01', 'windows', 'GRACE', 1798700400000, 1798700430000, 'evt-win1-10'),
  ('seg-win1-6', 'sess-win-1', 'windows-demo-01', 'windows', 'PENALIZED', 1798700430000, 1798700480000, 'evt-win1-12'),
  ('seg-win1-7', 'sess-win-1', 'windows-demo-01', 'windows', 'RUNNING', 1798700480000, 1798700600000, 'evt-win1-14');

INSERT INTO violations(id, session_id, device_id, platform, kind, app_id, app_label, window_title,
                      episode_started_at_utc_ms, penalized_at_utc_ms, distraction_ms, points, event_id) VALUES
  ('viol-win-1a', 'sess-win-1', 'windows-demo-01', 'windows', 'DISTRACTION', 'youtube.exe', 'YouTube',
   'YouTube - Video', 1798700200000, 1798700230000, 30000, 5, 'evt-win1-05'),
  ('viol-win-1b', 'sess-win-1', 'windows-demo-01', 'windows', 'DISTRACTION', 'discord.exe', 'Discord',
   'Discord', 1798700400000, 1798700430000, 30000, 5, 'evt-win1-11');

INSERT INTO penalty_ledger(entry_id, session_id, device_id, platform, violation_id, source_key, reason, points, occurred_at_utc_ms, event_id) VALUES
  ('led-win-1a', 'sess-win-1', 'windows-demo-01', 'windows', 'viol-win-1a', 'violation:viol-win-1a', 'DISTRACTION', 5, 1798700230000, 'evt-win1-05'),
  ('led-win-1b', 'sess-win-1', 'windows-demo-01', 'windows', 'viol-win-1b', 'violation:viol-win-1b', 'DISTRACTION', 5, 1798700430000, 'evt-win1-11');

-- sess-win-2 events
INSERT INTO session_events(event_id, session_id, device_id, seq, kind, occurred_at_utc_ms, device_monotonic_ms, payload_json) VALUES
  ('evt-win2-01', 'sess-win-2', 'windows-demo-01', 1, 'SESSION_STARTED', 1798740000000, 4100000,
   '{"platform":"windows","task":"Viết báo cáo","started_at_utc_ms":1798740000000,"deadline_at_utc_ms":1798740600000}'),
  ('evt-win2-02', 'sess-win-2', 'windows-demo-01', 2, 'FOCUS_SEGMENT_RECORDED', 1798740030000, 4130000,
   '{"phase":"RUNNING","started_at_utc_ms":1798740000000,"ended_at_utc_ms":1798740030000}'),
  ('evt-win2-03', 'sess-win-2', 'windows-demo-01', 3, 'SESSION_ABANDONED', 1798740030000, 4130000,
   '{"violation_id":"viol-win-2","source_key":"abandon:sess-win-2","points":20}');

INSERT INTO focus_segments(segment_id, session_id, device_id, platform, phase, started_at_utc_ms, ended_at_utc_ms, event_id) VALUES
  ('seg-win2-1', 'sess-win-2', 'windows-demo-01', 'windows', 'RUNNING', 1798740000000, 1798740030000, 'evt-win2-02');

INSERT INTO violations(id, session_id, device_id, platform, kind, app_id, app_label, window_title,
                      episode_started_at_utc_ms, penalized_at_utc_ms, distraction_ms, points, event_id) VALUES
  ('viol-win-2', 'sess-win-2', 'windows-demo-01', 'windows', 'ABANDON', NULL, NULL, NULL,
   1798740000000, 1798740030000, 30000, 20, 'evt-win2-03');

INSERT INTO penalty_ledger(entry_id, session_id, device_id, platform, violation_id, source_key, reason, points, occurred_at_utc_ms, event_id) VALUES
  ('led-win-2', 'sess-win-2', 'windows-demo-01', 'windows', 'viol-win-2', 'abandon:sess-win-2', 'EARLY_ABANDON', 20, 1798740030000, 'evt-win2-03');

-- sess-win-old (chỉ nằm trong cửa sổ 30 ngày)
INSERT INTO session_events(event_id, session_id, device_id, seq, kind, occurred_at_utc_ms, device_monotonic_ms, payload_json) VALUES
  ('evt-winold-01', 'sess-win-old', 'windows-demo-01', 1, 'SESSION_STARTED', 1797000000000, 500000,
   '{"platform":"windows","task":"Đọc sách","started_at_utc_ms":1797000000000,"deadline_at_utc_ms":1797000060000}'),
  ('evt-winold-02', 'sess-win-old', 'windows-demo-01', 2, 'FOCUS_SEGMENT_RECORDED', 1797000060000, 506000,
   '{"phase":"RUNNING","started_at_utc_ms":1797000000000,"ended_at_utc_ms":1797000060000}'),
  ('evt-winold-03', 'sess-win-old', 'windows-demo-01', 3, 'SESSION_COMPLETED', 1797000060000, 506000,
   '{"completed_at_utc_ms":1797000060000}');

INSERT INTO focus_segments(segment_id, session_id, device_id, platform, phase, started_at_utc_ms, ended_at_utc_ms, event_id) VALUES
  ('seg-winold-1', 'sess-win-old', 'windows-demo-01', 'windows', 'RUNNING', 1797000000000, 1797000060000, 'evt-winold-02');

-- sess-and-1 events
INSERT INTO session_events(event_id, session_id, device_id, seq, kind, occurred_at_utc_ms, device_monotonic_ms, payload_json) VALUES
  ('evt-and1-01', 'sess-and-1', 'android-demo-01', 1, 'SESSION_STARTED', 1798720000000, 1000000,
   '{"platform":"android","task":"Đọc tài liệu","started_at_utc_ms":1798720000000,"deadline_at_utc_ms":1798720300000}'),
  ('evt-and1-02', 'sess-and-1', 'android-demo-01', 2, 'FOCUS_SEGMENT_RECORDED', 1798720170000, 1170000,
   '{"phase":"RUNNING","started_at_utc_ms":1798720000000,"ended_at_utc_ms":1798720170000}'),
  ('evt-and1-03', 'sess-and-1', 'android-demo-01', 3, 'PHASE_CHANGED', 1798720170000, 1170000,
   '{"from":"RUNNING","to":"GRACE","at_utc_ms":1798720170000}'),
  ('evt-and1-04', 'sess-and-1', 'android-demo-01', 4, 'FOCUS_SEGMENT_RECORDED', 1798720200000, 1200000,
   '{"phase":"GRACE","started_at_utc_ms":1798720170000,"ended_at_utc_ms":1798720200000}'),
  ('evt-and1-05', 'sess-and-1', 'android-demo-01', 5, 'VIOLATION_RECORDED', 1798720200000, 1200000,
   '{"violation_id":"viol-and-1","source_key":"violation:viol-and-1","platform":"android","platform_kind":"DISTRACTION","app_id":"com.google.android.youtube","points":5}'),
  ('evt-and1-06', 'sess-and-1', 'android-demo-01', 6, 'FOCUS_SEGMENT_RECORDED', 1798720240000, 1240000,
   '{"phase":"PENALIZED","started_at_utc_ms":1798720200000,"ended_at_utc_ms":1798720240000}'),
  ('evt-and1-07', 'sess-and-1', 'android-demo-01', 7, 'PHASE_CHANGED', 1798720240000, 1240000,
   '{"from":"PENALIZED","to":"RUNNING","at_utc_ms":1798720240000}'),
  ('evt-and1-08', 'sess-and-1', 'android-demo-01', 8, 'FOCUS_SEGMENT_RECORDED', 1798720300000, 1300000,
   '{"phase":"RUNNING","started_at_utc_ms":1798720240000,"ended_at_utc_ms":1798720300000}'),
  ('evt-and1-09', 'sess-and-1', 'android-demo-01', 9, 'SESSION_COMPLETED', 1798720300000, 1300000,
   '{"completed_at_utc_ms":1798720300000}');

INSERT INTO focus_segments(segment_id, session_id, device_id, platform, phase, started_at_utc_ms, ended_at_utc_ms, event_id) VALUES
  ('seg-and1-1', 'sess-and-1', 'android-demo-01', 'android', 'RUNNING', 1798720000000, 1798720170000, 'evt-and1-02'),
  ('seg-and1-2', 'sess-and-1', 'android-demo-01', 'android', 'GRACE', 1798720170000, 1798720200000, 'evt-and1-04'),
  ('seg-and1-3', 'sess-and-1', 'android-demo-01', 'android', 'PENALIZED', 1798720200000, 1798720240000, 'evt-and1-06'),
  ('seg-and1-4', 'sess-and-1', 'android-demo-01', 'android', 'RUNNING', 1798720240000, 1798720300000, 'evt-and1-08');

INSERT INTO violations(id, session_id, device_id, platform, kind, app_id, app_label, window_title,
                      episode_started_at_utc_ms, penalized_at_utc_ms, distraction_ms, points, event_id) VALUES
  ('viol-and-1', 'sess-and-1', 'android-demo-01', 'android', 'DISTRACTION', 'com.google.android.youtube', 'YouTube',
   NULL, 1798720170000, 1798720200000, 30000, 5, 'evt-and1-05');

INSERT INTO penalty_ledger(entry_id, session_id, device_id, platform, violation_id, source_key, reason, points, occurred_at_utc_ms, event_id) VALUES
  ('led-and-1', 'sess-and-1', 'android-demo-01', 'android', 'viol-and-1', 'violation:viol-and-1', 'DISTRACTION', 5, 1798720200000, 'evt-and1-05');

-- sess-and-2 events
INSERT INTO session_events(event_id, session_id, device_id, seq, kind, occurred_at_utc_ms, device_monotonic_ms, payload_json) VALUES
  ('evt-and2-01', 'sess-and-2', 'android-demo-01', 1, 'SESSION_STARTED', 1798730000000, 2100000,
   '{"platform":"android","task":"Học từ vựng","started_at_utc_ms":1798730000000,"deadline_at_utc_ms":1798730600000}'),
  ('evt-and2-02', 'sess-and-2', 'android-demo-01', 2, 'FOCUS_SEGMENT_RECORDED', 1798730060000, 2160000,
   '{"phase":"RUNNING","started_at_utc_ms":1798730000000,"ended_at_utc_ms":1798730060000}'),
  ('evt-and2-03', 'sess-and-2', 'android-demo-01', 3, 'SESSION_ABANDONED', 1798730060000, 2160000,
   '{"violation_id":"viol-and-2","source_key":"abandon:sess-and-2","points":20}');

INSERT INTO focus_segments(segment_id, session_id, device_id, platform, phase, started_at_utc_ms, ended_at_utc_ms, event_id) VALUES
  ('seg-and2-1', 'sess-and-2', 'android-demo-01', 'android', 'RUNNING', 1798730000000, 1798730060000, 'evt-and2-02');

INSERT INTO violations(id, session_id, device_id, platform, kind, app_id, app_label, window_title,
                      episode_started_at_utc_ms, penalized_at_utc_ms, distraction_ms, points, event_id) VALUES
  ('viol-and-2', 'sess-and-2', 'android-demo-01', 'android', 'ABANDON', NULL, NULL, NULL,
   1798730000000, 1798730060000, 60000, 20, 'evt-and2-03');

INSERT INTO penalty_ledger(entry_id, session_id, device_id, platform, violation_id, source_key, reason, points, occurred_at_utc_ms, event_id) VALUES
  ('led-and-2', 'sess-and-2', 'android-demo-01', 'android', 'viol-and-2', 'abandon:sess-and-2', 'EARLY_ABANDON', 20, 1798730060000, 'evt-and2-03');
