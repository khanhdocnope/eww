# shared-schema

Nguồn sự thật cho contract giữa desktop (Rust) và mobile (Kotlin). Khi đổi schema/DDL/vector phải cập nhật `docs/` và chạy lại test trên máy riêng (không chạy build/test trên máy AntiGem; xem `../AGENTS.md`).

- `sql/0001_init.sql`, `sql/0002_indexes.sql`: schema SQLite. Desktop nhúng trực tiếp bằng `include_str!` (biên dịch); Android đưa `sql/` vào asset và kiểm SHA-256 so với `BuildConfig.DDL_0001_SHA256` / `DDL_0002_SHA256` sinh lúc build. Không copy tay sang từng nền tảng.
- `json/*.schema.json`: 6 JSON Schema — `session`, `running-session` (snapshot phiên đang chạy), `violation`, `penalty-ledger`, `sync-envelope` (`EVENT_BATCH`), `report`.
- `test-vectors/state_machine_cases.json`: 9 case dùng chung cho engine Rust và Kotlin; effect được so theo chuỗi (`Warn`, `GuardOn`, `GuardOff`, `Minimize`, `Violation:<points>`, `Completed`, `Abandoned:<points>`). Đọc bởi `desktop/src-tauri/tests/engine_vectors.rs` và `mobile/.../domain/EngineVectorsTest.kt` (đường dẫn classpath `test-vectors/state_machine_cases.json`).
- `test-vectors/report_cases.json`: 2 case công thức báo cáo (kẹp cửa sổ + tỉ lệ tổng hợp có trọng số; đầu vào rỗng cho tỉ lệ `null`). Đọc bởi `desktop/src-tauri/tests/report_vectors.rs` và `mobile/.../domain/ReportVectorsTest.kt`.
- `fixtures/seed_demo.sql`, `expected_report_7d.json`, `expected_report_30d.json`: dữ liệu mẫu + báo cáo kỳ vọng với `start_utc_ms`/`end_utc_ms` tường minh (UTC); desktop test `db::tests::seed_demo_matches_expected_7d_and_30d_reports` kiểm tra khớp fixture.

Trạng thái: **đã viết, chưa chạy test** (toàn bộ repo chưa build/test). Chi tiết công thức và quy ước: `../docs/04-data-model.md`, `../docs/06-penalty-and-reporting.md`.
