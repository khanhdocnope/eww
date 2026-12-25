# 02 — Kiến trúc

## 1. Sơ đồ thành phần

```text
┌──────────────────────── Windows 11 — Tauri v2 ─────────────────────────┐
│  WebView2 UI (Vanilla TS, SVG icons; 3 tab: Phiên / Báo cáo / Cài đặt) │
│      ▲ invoke / event (session state, report JSON, guard-event)        │
│  Rust app (một tiến trình chính)                                       │
│   ├─ GuardRunner  ──gọi──▶ Engine thuần (state machine)                │
│   ├─ Win32 adapter: foreground window, process list, minimize          │
│   ├─ Notifier: toast (tauri-plugin-notification); âm thanh WebAudio UI │
│   ├─ SQLite WAL: projections + session_events + sync_outbox            │
│   ├─ LAN Hub (axum): pair, active snapshot, push, time                 │
│   └─ CloudSync (tùy chọn — CHƯA LÀM ở MVP)                             │
└──────────────────────────────▲─────────────────────────────────────────┘
                               │ LAN HTTP (JSON)
┌──────────────────────────────┴──────── Android — Kotlin + Compose ─────┐
│  Compose UI (mỏng, 3 tab: Phiên / Báo cáo / Cài đặt)                   │
│   ├─ GuardCoordinator (singleton: Engine + ticker + SQLite + overlay)  │
│   ├─ FocusGuardService (foreground service: giữ tiến trình + notif)    │
│   ├─ FocusAccessibilityService (nguồn foreground realtime, tùy chọn)   │
│   ├─ UsageStatsProbe (nguồn foreground/fallback)                       │
│   ├─ GuardOverlay + Notification                                       │
│   ├─ SQLite WAL: projections + session_events + sync_outbox            │
│   ├─ LAN client: nhập IP thủ công + HTTP push tới desktop hub          │
│   └─ CloudSync (tùy chọn — CHƯA LÀM ở MVP)                             │
└────────────────────────────────────────────────────────────────────────┘
```

Đối chiếu với bản thiết kế đầu: `FocusGuardService` **không** sở hữu engine/DB; `GuardCoordinator` (singleton trong tiến trình, khoá bằng `Mutex` + coroutine `Dispatchers.IO`) mới sở hữu runtime, service chỉ giữ foreground notification. mDNS/NsdManager, join/follower, pull, heartbeat, cloud đều chưa có trong mã MVP.

## 2. Trách nhiệm từng khối

### 2.1 Pure domain engine (Rust & Kotlin)

- Nhận `State + now_mono_ms + Observation` (foreground app hợp lệ hay không, app nào).
- Trả danh sách `Effect`: `Warn`, `Violation`, `GuardOn/Off`, `Minimize`, `Completed`, `Abandoned`.
- Không đọc DB, không gọi OS, không lấy giờ hệ thống trực tiếp. Mọi phụ thuộc được truyền vào để test bằng fake clock.
- Sinh cùng kết quả trên cùng `state_machine_cases.json`.

### 2.2 Runner / service

- Nguồn nhịp: desktop thread 250 ms trong `guard/runner.rs` (probe foreground mỗi tick, không có `SetWinEventHook` — tránh phức tạp ban đầu); Android coroutine ticker 250 ms (`delay(250)`) trong `GuardCoordinator` trên `Dispatchers.IO`, sống cùng tiến trình app (chưa có exact alarm cho deadline).
- Đọc observation, gọi engine, thực thi effect:
  - `Violation`: trong một transaction ghi `session_events`, `violations`, `penalty_ledger`, outbox; sau đó mới thực hiện UI effect (guard/âm thanh).
  - `GuardOn/Off`: desktop phát `session-state`/`guard-event` cho UI + toast (chưa có tray/overlay riêng ở MVP); Android bật/tắt `GuardOverlay` + notification (tắt khi quay lại `RUNNING` hoặc phiên kết thúc).
  - `Minimize`: desktop gọi `ShowWindowAsync(SW_MINIMIZE)` và debounce 1 giây theo `app_id`; Android không tự minimize app khác — khi `PENALIZED` và còn xao nhãng: có quyền overlay thì hiện/giữ `GuardOverlay`, không có quyền overlay thì gọi `FocusAccessibilityService.goHome()` (throttle 2,5 giây) nếu Accessibility đang bật, còn lại chỉ notification + cảnh báo.
- Ghi `focus_segments` khi pha đổi (đóng segment cũ, mở segment mới) và khi phiên kết thúc.
- Khôi phục phiên đang chạy từ DB khi khởi động lại tiến trình (xem `03` & `05`).

### 2.3 Lưu trữ local

- SQLite WAL, `busy_timeout`, `foreign_keys=ON`.
- Mỗi nền tảng có một chủ sở hữu DB:
  - Desktop: Rust (rusqlite hoặc tương đương).
  - Android: Kotlin (SQLiteOpenHelper hoặc tương đương); UI đọc qua repository/Flow.
- Domain tables là projection; `session_events` là log chuẩn để sync. Outbox lưu event chờ gửi.
- DDL nguồn: `shared-schema/sql/`. Desktop nhúng bằng `include_str!` lúc biên dịch; Android đưa `shared-schema/sql` vào asset và kiểm SHA-256 so với `BuildConfig.DDL_*_SHA256` sinh lúc build; test vectors đọc trực tiếp từ `shared-schema/test-vectors/`. Không sửa tay hai bản.

### 2.4 LAN Hub (desktop)

- Chỉ desktop chạy hub; Android là client. Nếu PC tắt, điện thoại vẫn chạy offline và đẩy sau (khi tiến trình Android còn sống và worker được `kick()`; outbox nằm trong SQLite nên không mất khi tắt app).
- HTTP nội bộ LAN, cổng cố định `47820`, bind `0.0.0.0:47820` (mọi interface của máy, kể cả Wi-Fi riêng; **không có lớp giới hạn subnet/firewall** — người dùng cần chỉ bật trên mạng tin cậy và tự chặn firewall nếu muốn). Ghép đôi bằng mã 6 chữ số hiển thị trên tab Cài đặt & LAN của PC, hết hạn 120 giây, dùng một lần (dùng thành công thì sinh mã mới) → trả bearer token.
- **MVP:** token chỉ lưu trong bộ nhớ tiến trình desktop (`Mutex<HashSet<String>>`), mất khi khởi động lại desktop → Android phải ghép đôi lại (khi hub trả `401`, `LanSync` chỉ backoff, không tự xoá cấu hình). Chưa có mDNS, pull/join/heartbeat/leave, danh sách thiết bị hay thu hồi token trong UI.
- Endpoint thực tế: `POST /v1/pair`, `GET /v1/session/active`, `POST /v1/sync/push`, `GET /v1/time` — xem `05-sync-protocol.md`.

### 2.5 Cloud adapter (tùy chọn)

- Supabase Postgres + REST (PostgREST) hoặc REST API tương đương; RLS bảo vệ dữ liệu theo user.
- Không nhúng service-role key vào app; chỉ dùng anon key + đăng nhập người dùng.
- Offline-first: cloud chỉ là đích thứ hai của outbox; không chặn UI khi mất mạng.

### 2.6 UI

- Desktop: TypeScript thuần + Vite; không React. Biểu đồ dùng SVG/CSS. Nhận state qua Tauri event/invoke.
- Android: Jetpack Compose; vector drawables; ring timer và bar chart vẽ bằng Canvas/Compose. Không thêm chart library nặng.

## 3. Luồng chính

### 3.1 Bắt đầu phiên trên desktop

1. UI gọi `start_session(task, duration_minutes, grace_period_seconds, penalty_points, allowed_targets)`.
2. Rust validate, tạo `session_id` UUIDv7, ghi `sessions` + `SESSION_STARTED` event, lưu anchor khôi phục, chuyển engine sang `RUNNING`, mở segment đầu tiên. (Desktop không đẩy event local vào outbox LAN ở MVP.)
3. `GuardRunner` bật ticker; lấy foreground window mỗi nhịp.
4. Khi phát hiện app ngoài allowlist: engine `RUNNING → GRACE`; sau 10 s (hoặc giới hạn grace) `Effect::Warn`; hết grace `Effect::Violation` + `GuardOn` + minimize.
5. Hết giờ: `COMPLETED`; đóng segment, ghi event, hiển thị kết quả.

### 3.2 Android

- `MainActivity` gọi `GuardCoordinator.ensureInitialized(context)` (lần đầu: mở DB, sinh `device_id` dạng `android-<uuidv7>`, khôi phục phiên nếu có, khởi tạo `LanSync`). Khi bắt đầu phiên, coordinator chạy ticker và yêu cầu `FocusGuardService.start()`; service chỉ là foreground service (`specialUse`) quan sát `GuardState.view` để cập nhật notification và tự dừng khi phiên không còn active.
- Nguồn foreground: `FocusAccessibilityService` cập nhật package mới nhất; nếu chưa bật Accessibility, dùng `UsageStatsProbe.queryEvents` cửa sổ gần nhất. Màn hình tắt/khóa → không có foreground (không tính xao nhãng). Nếu cả hai chưa có quyền: `MonitoringMode.NONE`, UI cảnh báo "giám sát hạn chế", phiên vẫn đếm giờ, không crash, không tự bật quyền.
- Khi hết grace: ghi vi phạm/điểm trong transaction; hiện overlay Guard nếu có quyền overlay; nếu không, gọi `goHome()` qua Accessibility (throttle 2,5 giây) hoặc chỉ notification + âm thanh cảnh báo. Nút "Quay lại phiên" trên overlay ẩn overlay và mở `MainActivity` (có thể bị Android 12+ chặn background activity start → fallback `goHome()`). Nếu người dùng quay lại app xao nhãng khi `PENALIZED`, overlay được hiện lại.
- Kết thúc sớm: hộp thoại xác nhận trong UI (mặc định huỷ) → `GuardCoordinator.abandonSession(confirmed = true)` ghi segment cuối + `ABANDONED` + bút toán điểm phạt.

### 3.3 Join phiên đang chạy (follow) — thiết kế, CHƯA triển khai ở MVP

> Trạng thái: hub đã có `GET /v1/session/active` trả snapshot phiên desktop đang chạy (cần bearer token), nhưng Android chưa có UI/logic join, chưa có `POST /v1/sessions/{id}/join`, heartbeat hay `fencing_token` update. Phần dưới là thiết kế đích.

- Điện thoại tìm hub LAN, gọi `GET /v1/session/active`; nếu có phiên đang chạy, người dùng chọn **Join** (không tự động).
- Nhận snapshot (`remaining_ms`, config, authority, fencing_token, revision); đặt `local_deadline_mono = now_mono + remaining_ms`.
- Máy follower vẫn tự phát hiện xao nhãng của chính nó và ghi violation events; đồng bộ event về authority/hub. Authority chỉ giữ đồng hồ phiên, không thay follower phán quyết foreground.
- Heartbeat snapshot 2 giây/lần; lease 10 giây. Chi tiết ở `05-sync-protocol.md`.

## 4. Mô hình dữ liệu & sự kiện (tóm tắt)

- `sessions`: projection trạng thái hiện tại của phiên.
- `session_events`: append-only, chứa mọi chuyển trạng thái/vi phạm/segment; dùng để sync và audit.
- `violations`: bản ghi vi phạm kèm app, thời lượng xao nhãng, điểm.
- `penalty_ledger`: bút toán điểm; `source_key UNIQUE` chống trừ trùng.
- `focus_segments`: đoạn thời gian theo pha để tính tỉ lệ tập trung.
- `session_snapshots`: snapshot mới nhất của phiên đang chạy (authority/follower).
- `sync_outbox`: event chờ gửi LAN/cloud, retry.
- Chi tiết DDL/JSON: `04-data-model.md`.

## 5. Cấu trúc thư mục thực tế (MVP)

```text
local-focus-guard/
├── AGENTS.md
├── README.md
├── docs/
├── shared-schema/
│   ├── README.md
│   ├── json/                 # session, running-session, violation, penalty-ledger, sync-envelope, report
│   ├── sql/                  # 0001_init.sql, 0002_indexes.sql
│   ├── test-vectors/         # state_machine_cases.json (9 case), report_cases.json (2 case)
│   └── fixtures/             # seed_demo.sql, expected_report_7d.json, expected_report_30d.json
├── desktop/
│   ├── README.md, package.json, vite.config.ts, tsconfig.json, index.html
│   ├── src/                  # main.ts, api.ts, types.ts, style.css (Vanilla TS, không framework)
│   └── src-tauri/
│       ├── Cargo.toml, build.rs, tauri.conf.json
│       ├── src/
│       │   ├── domain/       # engine.rs, policy.rs, report.rs, mod.rs (thuần, không I/O)
│       │   ├── guard/        # runner.rs (ticker 250 ms, effect, anchor)
│       │   ├── platform/     # windows.rs (cfg(windows)), notify.rs
│       │   ├── db/           # mod.rs (schema + ghi + ingest remote), report_store.rs, tests.rs
│       │   ├── sync/         # lan.rs (axum hub)
│       │   └── main.rs, lib.rs, commands.rs, app_state.rs, clock.rs
│       └── tests/            # engine_vectors.rs, report_vectors.rs
└── mobile/
    ├── README.md, settings.gradle.kts, build.gradle.kts, gradle.properties
    ├── gradle/wrapper/gradle-wrapper.properties   # chưa có gradlew / wrapper jar
    └── app/
        ├── build.gradle.kts  # nhúng shared-schema/sql làm asset, shared-schema làm test resources
        └── src/
            ├── main/AndroidManifest.xml
            ├── main/res/{drawable,values,xml}
            ├── main/java/com/localfocusguard/app/
            │   ├── ui/       # Theme, GuardComponents, GuardApp, DashboardScreen, ReportScreen, SettingsScreen, MainActivity
            │   ├── domain/   # Engine.kt, Policy.kt, Report.kt, Ids.kt (thuần JVM)
            │   ├── guard/    # GuardCoordinator, FocusGuardService, GuardNotifier, GuardState
            │   ├── platform/ # FocusAccessibilityService, UsageStatsProbe, ForegroundProbe, GuardOverlay, Permissions
            │   ├── data/     # DbHelper, FocusRepository, Models
            │   └── sync/     # LanPrefs, LanClient, LanSync
            └── test/java/com/localfocusguard/app/domain/  # EngineVectorsTest, ReportVectorsTest, PolicyTest, IdsTest
```

Chưa có: `desktop/src-tauri/src/sync/cloud*`, `mobile/.../sync/CloudSupabase*`, `LanDiscovery`/`NsdManager`, `OemBatteryGuide` riêng (đã gộp thành khối "Pin & OEM" trong `SettingsScreen`), script build/CI.

## 6. Ràng buộc phi chức năng

- **Nhẹ**: desktop không poll nhanh hơn 250 ms; UI chỉ render lại khi có event/sự kiện đổi trạng thái (chưa có tray ở MVP); Android không giữ wake lock (chưa dùng wake lock hay exact alarm).
- **Ổn định khi thiếu quyền**: mọi lỗi permission/OS được trả về trạng thái có cấu trúc; không crash.
- **Không mất dữ liệu**: ghi event + projection + outbox trong cùng transaction; startup replay/đối chiếu nếu cần.
- **Riêng tư**: không lưu nội dung cửa sổ/keystroke; chỉ lưu tên app/tiêu đề (có thể cắt ngắn) phục vụ báo cáo.
- **Có thể kiểm chứng offline**: toàn bộ luồng cốt lõi chạy với SQLite local; LAN test được bằng localhost/`adb reverse`; cloud không bắt buộc.
