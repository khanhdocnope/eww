# Local Focus Guard — Desktop (Windows 11)

> **Trạng thái:** mã nguồn MVP đã viết, **chưa chạy build/test** (máy AntiGem cấm build/test/tải dependency). Repo chưa có lockfile — người dùng tạo khi chạy lần đầu trên PC riêng.

Desktop agent dùng **Tauri v2 + Rust** cho backend (engine, SQLite, Win32, LAN hub) và **Vanilla TypeScript + Vite** cho UI (không React/framework UI). Đặc tả chi tiết: [`../docs/07-windows-agent.md`](../docs/07-windows-agent.md), [`../docs/02-architecture.md`](../docs/02-architecture.md).

## Yêu cầu (trên PC riêng)

- Windows 10/11 (Win32 adapter chỉ hoạt động trên Windows; nền tảng khác có stub để dev engine/DB).
- Rust stable (toolchain MSVC trên Windows) + WebView2 (có sẵn trên Windows 11).
- Node.js + pnpm.
- Windows Build Tools (MSVC) cho crate `rusqlite` (bundled) và `windows`.

## Chạy & kiểm thử (người dùng tự chạy — KHÔNG chạy trên máy AntiGem)

```bash
cd desktop

# Frontend + chạy app dev
pnpm install                 # tạo pnpm-lock.yaml
pnpm build                   # tsc --noEmit && vite build
pnpm tauri dev               # beforeDevCommand chạy `pnpm dev` (Vite cổng 1420), mở app Tauri

# Test Rust (engine vectors, report vectors, DB tests, recovery anchor tests)
cd src-tauri
cargo test                   # lần đầu tạo Cargo.lock và tải crate

# Tùy chọn: build bundle (hiện tauri.conf.json đặt bundle.active = false nên chưa tạo installer)
pnpm tauri build
```

Ghi chú: `desktop/` không có `src-tauri/Cargo.lock` và `pnpm-lock.yaml`; agent không được tạo bằng package manager. Mọi lệnh trên **chưa từng được chạy** — nếu gặp lỗi biên dịch, báo lại để sửa.

## Cấu trúc

```text
desktop/
├── package.json, vite.config.ts, tsconfig.json, index.html
├── src/
│   ├── main.ts        # UI 3 tab (Phiên / Báo cáo / Cài đặt & LAN), render bằng DOM thuần, WebAudio beep
│   ├── api.ts         # wrapper invoke() Tauri
│   ├── types.ts       # kiểu dữ liệu dùng chung với command Rust
│   └── style.css      # dark theme (#050505, accent #7cffb2)
└── src-tauri/
    ├── Cargo.toml, build.rs, tauri.conf.json
    ├── src/
    │   ├── main.rs              # entry point
    │   ├── lib.rs               # setup Tauri, recovery phiên lúc khởi động, spawn GuardRunner + LAN hub
    │   ├── app_state.rs         # Runtime, PairCode, anchor khôi phục (active_anchor) + unit tests
    │   ├── commands.rs          # Tauri commands (start/abandon/status/report/lan/pair...)
    │   ├── clock.rs             # wall clock UTC + monotonic clock
    │   ├── domain/              # engine.rs, policy.rs, report.rs, mod.rs (thuần, không I/O)
    │   ├── guard/runner.rs      # ticker 250 ms, effect, minimize debounce 1s, lưu anchor
    │   ├── platform/            # windows.rs (cfg windows + stub), notify.rs (toast)
    │   ├── db/                  # mod.rs (schema nhúng include_str!, ghi event/projection/outbox, ingest remote), report_store.rs, tests.rs
    │   └── sync/lan.rs          # axum hub: /v1/pair, /v1/session/active, /v1/sync/push, /v1/time
    └── tests/
        ├── engine_vectors.rs    # đọc shared-schema/test-vectors/state_machine_cases.json
        └── report_vectors.rs    # đọc shared-schema/test-vectors/report_cases.json
```

Schema SQLite không copy vào repo con: `db/mod.rs` dùng `include_str!("../../../shared-schema/sql/0001_init.sql")` và `0002_indexes.sql`; test vectors đọc trực tiếp từ `shared-schema/test-vectors/`.

## Tính năng đã có trong mã

- **Engine thuần** Rust khớp state machine (`RUNNING`, `GRACE`, `PENALIZED`, `ABANDONED`, `COMPLETED`): cảnh báo giây thứ 10, hết ân hạn (mặc định 30s) trừ điểm (mặc định 5) một lần mỗi episode, quay lại hợp lệ liên tục 5s mới thoát `PENALIZED`, kết thúc sớm cần xác nhận và trừ 20 điểm. Cùng test vectors với Kotlin.
- **Win32 adapter**: foreground window (hwnd, pid, exe → `app_id` lowercase, title cắt 160 ký tự), danh sách tiến trình cho allowlist, minimize cửa sổ xao nhãng (`ShowWindowAsync(SW_MINIMIZE)`, debounce 1s theo `app_id`). Bỏ qua app Guard, shell desktop (`Progman`, `WorkerW`, taskbar) khi foreground là `explorer.exe`; File Explorer thường vẫn tính là app.
- **SQLite WAL** (event-sourced): `session_events` append-only + projections `sessions`, `violations`, `penalty_ledger`, `focus_segments` + `sync_outbox`; transaction; dedupe `event_id`; `source_key UNIQUE`.
- **Recovery**: anchor JSON `active_anchor` trong `app_config`, lưu khi bắt đầu, mỗi ≤ 5s và khi đổi pha; khởi động lại đọc phiên local (`platform = 'windows'`, `authority_device_id = device_id`), ghi `SESSION_INTERRUPTED`, khôi phục theo monotonic nếu cùng boot (lệch offset ≤ 30s) hoặc ước lượng `deadline_at_utc_ms - now`, quá hạn → `COMPLETED`; **không tự phạt**.
- **UI**: dark, 3 tab — Phiên (form, allowlist, ring timer SVG, xác nhận kết thúc sớm), Báo cáo (7/30 ngày, tổng hợp + Desktop + Android, top offenders), Cài đặt & LAN (mã ghép đôi 6 số + đếm ngược, device id, thông tin hub).
- **LAN hub** (`axum`, bind `0.0.0.0:47820`): ghép đôi mã 6 số hết hạn 120s dùng một lần → bearer token (lưu RAM); `GET /v1/session/active`; `POST /v1/sync/push` (accepted/duplicates/rejected; materialize phiên Android đã pair vào projection để báo cáo tổng hợp); `GET /v1/time`.
- **Thông báo**: toast qua `tauri-plugin-notification`; âm thanh bằng WebAudio trong WebView (`warn`, `violation`, `completed`).

## Giới hạn MVP (chưa làm)

- Không có tray icon/ẩn xuống tray, single-instance, autostart, bundle/installer (`bundle.active = false`), code signing.
- Không có audio native (âm thanh phát trong WebView; nếu WebView treo có thể không nghe).
- Không có overlay Guard luôn nổi trên desktop; chỉ toast + âm thanh + minimize.
- LAN: token chỉ trong RAM (mất khi khởi động lại app → Android phải ghép lại); chưa có `sync/pull`, join/follower, heartbeat, leave, mDNS, thu hồi token/danh sách thiết bị, giới hạn subnet/firewall; chưa có test tự động cho hub; desktop không đẩy event/segment local vào outbox LAN (chỉ nhận từ Android).
- Chưa có strict mode, chưa có UI xoá lịch sử, chưa có cloud sync.
- Chưa có migration DB (`user_version`); chỉ chạy idempotent 2 file DDL.
- UI báo cáo dùng biên ngày theo múi giờ local của WebView; fixtures `expected_report_*` dùng `start_utc_ms`/`end_utc_ms` tường minh.

## Ghi chú an toàn

- Không keylog, không đọc nội dung màn hình; chỉ đọc tên tiến trình + tiêu đề cửa sổ foreground (cắt 160 ký tự khi ghi violation).
- Không cần quyền admin cho luồng chính; cửa sổ elevated/UAC/secure desktop trả `None` và được bỏ qua an toàn.
- Hub LAN bind mọi interface (`0.0.0.0:47820`), HTTP thường không TLS — chỉ bật trên mạng tin cậy và cân nhắc chặn firewall.
