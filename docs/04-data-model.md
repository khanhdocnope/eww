# 04 — Mô hình dữ liệu và contract JSON/SQL

## 1. Quy ước chung

- **ID**: UUIDv7 dạng chuỗi (time-ordered, sinh offline không trùng). `device_id` cũng là UUIDv7 tạo lần đầu cài đặt.
- **Thời gian**:
  - `*_utc_ms`: mili-giây Unix UTC (wall clock) — metadata, hiển thị, báo cáo.
  - `*_mono_ms`: mili-giây từ nguồn monotonic của thiết bị (Rust: boot-time/QPC; Android: `SystemClock.elapsedRealtime()`). Chỉ có ý nghĩa trên cùng thiết bị, cùng lần boot; không gửi để so sánh trực tiếp giữa hai máy.
- **Thời lượng**: mili-giây, hậu tố `_ms`.
- **Điểm**: số nguyên dương.
- **Schema version**: `schema_version = 1`; tăng khi thay đổi không tương thích ngược.
- **Nguồn sự thật**: DDL/JSON Schema/test vectors nằm trong `shared-schema/`; app nhúng bản sao khi build. Không sửa tay lệch nhau.

## 2. Snapshot phiên đang chạy (`SESSION_SNAPSHOT`)

Dùng cho heartbeat, join phiên, lưu `session_snapshots`. Đây là **hợp đồng chống lệch giờ**: người nhận dùng `remaining_ms` + monotonic của chính mình, không trừ `deadline_at_utc_ms` bằng wall clock.

```json
{
  "schema_version": 1,
  "type": "SESSION_SNAPSHOT",
  "session": {
    "id": "0195f0c2-7a10-7c3e-9d55-2f7b8f1a0c11",
    "task": "Học Rust",
    "state": "GRACE",
    "config": {
      "duration_ms": 1500000,
      "grace_period_ms": 30000,
      "warning_at_ms": 10000,
      "penalty_points": 5,
      "abandon_penalty_points": 20,
      "clean_return_ms": 5000,
      "allowed_targets": ["code.exe", "org.mozilla.firefox"]
    },
    "authority_device_id": "pc-office-01",
    "fencing_token": 1,
    "revision": 42,
    "started_at_utc_ms": 1798765432100,
    "deadline_at_utc_ms": 1798766932100,
    "issued_at_utc_ms": 1798765800000,
    "lease_expires_at_utc_ms": 1798765810000,
    "authority_monotonic_ms": 84512345,
    "remaining_ms": 1125000
  },
  "clock": { "measured_offset_ms": -230, "rtt_ms": 18 }
}
```

Quy tắc:

- `remaining_ms` do authority tính bằng `deadline_mono - now_mono` (kẹp `>= 0`), là trường chuẩn để follower đếm tiếp.
- `started_at_utc_ms`, `deadline_at_utc_ms` chỉ để hiển thị/audit; **không dùng để tính hết giờ** ở follower.
- `revision` tăng mỗi lần authority cập nhật state snapshot; `fencing_token` tăng khi đổi authority.
- Follower chỉ nhận snapshot có `(fencing_token, revision)` không thấp hơn bản đang giữ (cùng token thì revision phải cao hơn) và chưa hết lease.
- `clock` là thông tin tham khảo từ phép đo offset; không dùng để sửa `remaining_ms` ngoài việc lấy snapshot mới.

## 3. Event envelope (`EVENT_BATCH`)

Dùng cho `POST /v1/sync/push` (và tương đương cloud). Event là append-only.

```json
{
  "schema_version": 1,
  "batch_id": "0195f0c2-9d00-7000-8000-000000000001",
  "sender_device_id": "pixel-8",
  "sent_at_utc_ms": 1798765800123,
  "events": [
    {
      "event_id": "0195f0c2-9e20-7abc-8def-1234567890ab",
      "session_id": "0195f0c2-7a10-7c3e-9d55-2f7b8f1a0c11",
      "device_id": "pixel-8",
      "seq": 17,
      "kind": "VIOLATION_RECORDED",
      "occurred_at_utc_ms": 1798765799000,
      "device_monotonic_ms": 99887766,
      "payload": {
        "violation_id": "0195f0c2-9e10-7abc-8def-1234567890ab",
        "source_key": "violation:0195f0c2-9e10-7abc-8def-1234567890ab",
        "platform": "android",
        "platform_kind": "DISTRACTION",
        "app_id": "com.google.android.youtube",
        "app_label": "YouTube",
        "window_title": null,
        "episode_started_at_utc_ms": 1798765768988,
        "distraction_ms": 30012,
        "points": 5
      }
    }
  ]
}
```

### Các loại event (`kind`)

| `kind` | Payload chính | Trạng thái MVP | Ghi chú |
|---|---|---|---|
| `SESSION_STARTED` | `platform`, `task`, `config` (duration_ms, grace_period_ms, warning_at_ms, penalty_points, abandon_penalty_points, clean_return_ms, allowed_targets), `started_at_utc_ms`, `deadline_at_utc_ms` | **Có** | Authority phát; hub materialize projection `sessions` cho thiết bị đã pair |
| `PHASE_CHANGED` | `from`, `to` (`RUNNING`/`GRACE`/`PENALIZED`), `at_utc_ms` | **Có** | Ghi khi đổi pha thường (không ghi cho PENALIZED/COMPLETED vì đã có event riêng) |
| `VIOLATION_RECORDED` | `violation_id`, `source_key`, `platform`, `platform_kind`, `app_id`, `app_label`, `window_title`, `episode_started_at_utc_ms`, `distraction_ms`, `points` | **Có** | Một lần mỗi episode; kèm 1 bút toán ledger `reason = 'DISTRACTION'` |
| `FOCUS_SEGMENT_RECORDED` | `platform`, `phase`, `started_at_utc_ms`, `ended_at_utc_ms` | **Có** | Android xếp outbox LAN; desktop không đẩy segment local |
| `SESSION_COMPLETED` | `completed_at_utc_ms` | **Có** | Hết giờ |
| `SESSION_ABANDONED` | `violation_id`, `source_key` (`abandon:<session_id>`), `platform`, `platform_kind = 'ABANDON'`, `abandoned_at_utc_ms`, `points` | **Có** | Kết thúc sớm có xác nhận; kèm violation `ABANDON` + ledger `EARLY_ABANDON` |
| `SESSION_INTERRUPTED` | `recovered_phase`, `remaining_ms_at_recovery`, `kind` (`PROCESS_RESTART` / `REBOOT_OR_ANCHOR_MISSING`) | **Có** | Chỉ ghi local (`enqueue_lan = false`), không tự trừ điểm |
| `SESSION_JOINED` | device info, joined_at_utc_ms | Chưa | Thiết kế follower |
| `PEER_SNAPSHOT` | snapshot đầy đủ | Chưa | Thiết kế heartbeat |
| `PENALTY_APPLIED` | source_key, points, reason | Chưa | Có thể gộp trong violation event; DB vẫn dùng chung `source_key` |
| `CONFIG_UPDATED` | key/value/revision | Chưa | LWW theo revision |

Ghi chú triển khai: violation và bút toán điểm được ghi đồng thời trong một event `VIOLATION_RECORDED`/`SESSION_ABANDONED` (idempotent nhờ `event_id` + `source_key`); không có event `PENALTY_APPLIED` riêng ở MVP.

Hub nhận event từ thiết bị đã pair qua `POST /v1/sync/push`:
- `event_id`/`session_id` rỗng hoặc payload không phải JSON → `Rejected("INVALID_PAYLOAD")`.
- Thiết bị chưa có trong `devices` → `Rejected("DEVICE_NOT_FOUND")`.
- `SESSION_STARTED` → tạo projection `sessions` (state `RUNNING`, `authority_device_id = device_id`, `platform = platform` của thiết bị) nếu chưa tồn tại; thiếu `task`/`config.duration_ms`/`penalty_points`/`abandon_penalty_points` → `Rejected("INVALID_PAYLOAD")` (transaction rollback, không lưu event).
- Event khác → yêu cầu session đã tồn tại (`SESSION_NOT_FOUND`); chèn `session_events` với `INSERT OR IGNORE` (trùng `event_id` → `Duplicate`, không áp projection lần nữa). Nếu insert thành công: `PHASE_CHANGED` cập nhật state (nếu đích hợp lệ và phiên còn active); `VIOLATION_RECORDED` chèn violation + ledger `INSERT OR IGNORE` rồi set `PENALIZED` nếu phiên đang `RUNNING/GRACE`; `SESSION_ABANDONED` chèn violation `ABANDON` + ledger `EARLY_ABANDON` + state `ABANDONED`; `SESSION_COMPLETED` → `COMPLETED`/`DEADLINE`; `FOCUS_SEGMENT_RECORDED` chèn segment (phase hợp lệ, `ended >= started`, id segment `seg:<event_id>` nếu thiếu); kind lạ vẫn lưu raw event và trả `Accepted`.
- Mọi nhánh `Rejected` trả về trước `tx.commit()` nên không để lại event/session rác.

### Report JSON (tóm tắt)

```json
{
  "schema_version": 1,
  "window": { "days": 7, "start_utc_ms": 1798166400000, "end_utc_ms": 1798766400000 },
  "overall": {
    "focus_ms": 0, "grace_ms": 0, "penalized_ms": 0,
    "focus_rate": 0.91, "completion_rate": 0.92,
    "penalty_points": 45, "completed": 12, "abandoned": 1,
    "top_offenders": []
  },
  "desktop": { "focus_ms": 0, "grace_ms": 0, "penalized_ms": 0, "focus_rate": 0.93, "completion_rate": 1.0, "penalty_points": 25, "completed": 7, "abandoned": 0, "top_offenders": [] },
  "android": { "focus_ms": 0, "grace_ms": 0, "penalized_ms": 0, "focus_rate": 0.88, "completion_rate": 0.8333333333333333, "penalty_points": 20, "completed": 5, "abandoned": 1, "top_offenders": [] }
}
```

`top_offenders` là mảng `{ platform, app_id, app_label, count, penalty_points, distraction_ms }`, tối đa 10 mỗi khối, sort theo: `penalty_points` giảm dần → `count` giảm dần → `distraction_ms` giảm dần → `app_label` (null/rỗng thì dùng `app_id`) tăng dần → `platform` tăng dần → `app_id` tăng dần. Chi tiết công thức ở `06-penalty-and-reporting.md`. JSON Schema đầy đủ nằm ở `shared-schema/json/report.schema.json` (cùng `session`, `running-session`, `violation`, `penalty-ledger`, `sync-envelope`).

## 4. SQLite DDL cốt lõi (`shared-schema/sql/0001_init.sql`)

```sql
PRAGMA journal_mode = WAL;
PRAGMA foreign_keys = ON;
PRAGMA busy_timeout = 3000;

CREATE TABLE devices (
  id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  platform TEXT NOT NULL CHECK (platform IN ('windows','android')),
  created_at_utc_ms INTEGER NOT NULL
);

CREATE TABLE sessions (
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

CREATE TABLE session_events (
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

CREATE TABLE violations (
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

CREATE TABLE penalty_ledger (
  entry_id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL REFERENCES sessions(id),
  device_id TEXT NOT NULL REFERENCES devices(id),
  platform TEXT NOT NULL CHECK (platform IN ('windows','android')),
  violation_id TEXT REFERENCES violations(id),
  source_key TEXT NOT NULL UNIQUE,   -- 'violation:<id>' | 'abandon:<session_id>'
  reason TEXT NOT NULL,              -- 'DISTRACTION' | 'EARLY_ABANDON' | 'PROCESS_DEATH'
  points INTEGER NOT NULL CHECK (points > 0),
  occurred_at_utc_ms INTEGER NOT NULL,
  event_id TEXT NOT NULL REFERENCES session_events(event_id)
);

CREATE TABLE focus_segments (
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

CREATE TABLE session_snapshots (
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

CREATE TABLE sync_outbox (
  event_id TEXT NOT NULL REFERENCES session_events(event_id),
  target TEXT NOT NULL CHECK (target IN ('lan','cloud')),
  attempts INTEGER NOT NULL DEFAULT 0,
  next_attempt_at_utc_ms INTEGER NOT NULL,
  last_error TEXT,
  delivered_at_utc_ms INTEGER,
  PRIMARY KEY (event_id, target)
);

CREATE TABLE app_config (
  key TEXT PRIMARY KEY,
  value_json TEXT NOT NULL,
  revision INTEGER NOT NULL DEFAULT 0,
  updated_at_utc_ms INTEGER NOT NULL
);
```

`0002_indexes.sql`:

```sql
CREATE INDEX idx_events_session ON session_events(session_id, occurred_at_utc_ms);
CREATE INDEX idx_events_device_seq ON session_events(device_id, seq);
CREATE INDEX idx_violations_session ON violations(session_id);
CREATE INDEX idx_violations_time ON violations(penalized_at_utc_ms);
CREATE INDEX idx_ledger_time ON penalty_ledger(occurred_at_utc_ms);
CREATE INDEX idx_ledger_platform_time ON penalty_ledger(platform, occurred_at_utc_ms);
CREATE INDEX idx_segments_session ON focus_segments(session_id);
CREATE INDEX idx_segments_platform ON focus_segments(platform, phase);
CREATE INDEX idx_outbox_due ON sync_outbox(target, delivered_at_utc_ms, next_attempt_at_utc_ms);
CREATE INDEX idx_sessions_end ON sessions(ended_at_utc_ms);
```

## 5. Quy tắc ghi dữ liệu

- Transaction ghi một sự kiện nghiệp vụ: append `session_events` → cập nhật projection (`sessions`, `violations`, `penalty_ledger`, `focus_segments`) → thêm `sync_outbox` cho LAN/cloud (nếu bật) → commit. Mọi câu `UPDATE` projection chính kiểm tra số dòng thay đổi `== 1`, sai thì trả lỗi và rollback.
- `session_events.seq`: tăng đơn điệu theo `(session_id, device_id)` bắt đầu từ 1 (`MAX(seq) + 1` trong transaction); dùng phát hiện thiếu event khi sync.
- `event_id` sinh một lần (UUIDv7), retry dùng lại đúng `event_id`.
- Xoá dữ liệu: chỉ qua chức năng “xoá lịch sử” do người dùng chủ động; **chưa có UI/logic xoá ở MVP**, cũng chưa có tombstone/epoch cho cloud.
- Khóa `app_config`: `device_id` (UUIDv7 desktop / `android-<uuidv7>` trên Android) và `active_anchor` (JSON anchor khôi phục phiên — xem `docs/03-state-machine.md` mục 6; khi không có phiên thì lưu `"null"`); Android lưu `device_id` trong SharedPreferences `focus_guard_prefs` và chỉ lưu anchor trong `app_config`.
- Nạp DDL: desktop dùng `include_str!` trực tiếp hai file `shared-schema/sql/*.sql` và chạy khi mở DB (câu lệnh đều `IF NOT EXISTS`); Android nhúng `shared-schema/sql` làm asset, kiểm tra SHA-256 của hai file so với `BuildConfig.DDL_*_SHA256` (sinh lúc build từ cùng file), bỏ qua các dòng `PRAGMA` trong script rồi tự đặt `PRAGMA foreign_keys = ON` + `PRAGMA busy_timeout = 3000` trong `onConfigure` và bật WAL bằng `setWriteAheadLoggingEnabled(true)`.
- Migration: thiết kế dùng `PRAGMA user_version`; **MVP chưa có cơ chế migration/version** — chỉ chạy idempotent `0001_init.sql` + `0002_indexes.sql` khi mở DB. Khi đổi schema phải thêm file migration và cập nhật cả hai nền tảng.
