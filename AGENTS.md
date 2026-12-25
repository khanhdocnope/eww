# AGENTS.md — Local Focus Guard

Quy tắc bắt buộc cho mọi agent và người đóng góp làm việc trong repo này.

## 1. Ưu tiên và phạm vi

- Sản phẩm: **Local Focus Guard** — time-boxer có điểm phạt, khóa xao nhãng và báo cáo kỷ luật, chạy local-first trên **Windows 11** và **Android**.
- Thứ tự ưu tiên khi có mâu thuẫn: **yêu cầu mới nhất của người dùng > AGENTS.md > `docs/` > code hiện có**.
- Trạng thái hiện tại (12/2026): **MVP đã viết mã nguồn** cho shared contract (`shared-schema/`), desktop (Tauri v2 + Rust + Vanilla TS/Vite, gồm LAN hub cơ bản) và Android (Kotlin + Jetpack Compose, gồm LAN push client). Cloud, strict mode, mDNS/join/follower và hardening **chưa làm**. Trên máy AntiGem **không chạy build/test** (mục 2); GitHub Actions CI (`.github/workflows/ci.yml`) đã test + build pass lần đầu tại run `51790691779` (desktop Windows: 10 test Rust + `pnpm tauri build --no-bundle`; Android: `testDebugUnitTest` + `assembleDebug`). Kiểm thử thủ công/E2E trên PC và điện thoại thật vẫn chưa thực hiện — xem `docs/09-testing-and-verification.md` và `docs/10-roadmap-and-open-decisions.md`.
- Trước khi làm một hạng mục mới, đọc tài liệu liên quan trong `docs/`; nếu thay đổi contract (schema, state machine, sync, báo cáo) phải cập nhật tài liệu trong cùng thay đổi.

## 2. Quy tắc môi trường — KHÔNG BUILD, KHÔNG TEST TRÊN MÁY NÀY

Đây là quy tắc cứng, áp dụng cho mọi phiên làm việc trên thiết bị AntiGem này:

- **Không chạy `cargo` dưới bất kỳ hình thức nào**: không `cargo fetch`, `build`, `test`, `run`, `add`, `check`, `clippy`, `fmt --check`; không cài `rustup`, toolchain hoặc crate.
- **Không tải/cài dependency hay toolchain**: không `pnpm/npm/yarn install`, `gradle`, `sdkmanager`, `apt`, `pkg`, `pip`, `brew`; không clone submodule; không thao tác mạng để tải gói.
- **Không chạy test, build, lint hoặc emulator trên máy này** — kể cả test nhẹ, unit test viết bằng tay hay kiểm tra runtime của native app.
- **Không tạo lockfile** (`Cargo.lock`, `pnpm-lock.yaml`, ...) bằng cách chạy package manager. Nếu cần lockfile, người dùng sẽ tạo trên PC riêng.
- **Được phép**: đọc/ghi file, `ls`, `grep`, phân tích tĩnh, review code, viết tài liệu, viết test/vector/script để người dùng tự chạy ở nơi khác.
- Khi cần xác minh runtime: chỉ **ghi lệnh hoặc kế hoạch test** vào tài liệu/phản hồi; không tự thực thi.
- Khi báo cáo kết quả: nói rõ **"chưa chạy build/test"**; tuyệt đối không viết "test pass", "build thành công" nếu chưa thực thi thật.
- Không thêm script auto-install hoặc postinstall tải dependency.

## 3. Stack đã chốt

| Thành phần | Công nghệ | Ghi chú |
|---|---|---|
| Desktop | Tauri v2 + Rust, UI Vanilla TS + Vite | Backend sở hữu engine, SQLite, Win32, sync; không thêm React/Angular |
| Mobile | Kotlin + Jetpack Compose | Engine, DB, foreground service đều ở Kotlin; không dùng Dart cho enforcement |
| Nếu bắt buộc Flutter | Flutter chỉ làm UI | Engine/DB/service vẫn native Kotlin; không chuyển logic đếm giờ sang Dart |
| Shared contract | JSON Schema + DDL SQLite + JSON test vectors | Một nguồn sự thật trong `shared-schema/` |
| Sync | Offline-first; LAN hub trên desktop; cloud Supabase/REST tùy chọn | Không bắt buộc server để sử dụng app |

- **Không thêm thư viện nặng** (UI framework lớn, chart library, state framework nặng) nếu có thể giải quyết bằng thư viện chuẩn hoặc SVG/vector. Thêm dependency phải có lý do và được người dùng đồng ý.
- UI tối giản: nền `#050505` hoặc tông trầm, icon vector, ưu tiên OLED/pin.

## 4. Quy tắc kiến trúc

### 4.1 Thời gian

- Đếm giờ phiên chỉ dùng **monotonic clock** (Rust: `Instant`/QPC hoặc nguồn boot-time; Android: `SystemClock.elapsedRealtime()`).
- Wall clock (UTC ms) chỉ dùng để hiển thị, lưu metadata, báo cáo và đồng bộ chỉ dấu.
- Người nhận snapshot không trừ `deadline_at_utc_ms` bằng đồng hồ máy mình; luôn dùng `remaining_ms` + monotonic local như mô tả trong `docs/05-sync-protocol.md`.

### 4.2 State machine và điểm phạt

- Engine là **hàm thuần**, nhận `(state, now_mono, observation)` và trả `Effect[]`; runner mới thực thi I/O.
- Trạng thái: `IDLE`, `RUNNING`, `GRACE`, `PENALIZED`, `ABANDONED`, `COMPLETED`.
- Mặc định: `grace_period_seconds = 30`, `penalty_points = 5`. Cảnh báo ở giây thứ 10 (giới hạn bởi grace); hết grace mới ghi vi phạm/trừ điểm.
- Mỗi episode xao nhãng chỉ trừ điểm **một lần**. Chỉ penalize lại sau khi đã hợp lệ liên tục `clean_return_ms` (mặc định 5000 ms).
- Logic Rust và Kotlin phải cho kết quả giống nhau trên cùng `shared-schema/test-vectors/state_machine_cases.json`.
- Không xoá/sửa điểm phạt đã ghi; nếu cần điều chỉnh, thêm bút toán mới có lý do (chưa làm ở MVP).

### 4.3 Dữ liệu và đồng bộ

- **Event-sourced**: mọi chuyển trạng thái ghi vào `session_events` (append-only, `event_id` UUIDv7); các bảng `sessions`, `violations`, `penalty_ledger`, `focus_segments` là projection.
- Outbox trong SQLite cho mọi event cần gửi LAN/cloud; retry exponential backoff + jitter; server dedupe theo `event_id`.
- Vi phạm/điểm phạt dedupe theo `source_key` (ví dụ `violation:<violation_id>`, `abandon:<session_id>`).
- Một phiên có **một authority device** giữ đồng hồ, bảo vệ bằng `fencing_token` + lease + `revision`. Hai thiết bị offline không được tự động gộp/xoá phiên.
- Schema SQL phải nhất quán với `docs/04-data-model.md`; không tự đổi tên cột/bảng hoặc bỏ ràng buộc `UNIQUE`/`CHECK` khi chưa cập nhật docs và test vectors.

### 4.4 Nền tảng

- **Windows**: không yêu cầu quyền admin cho luồng chính; bỏ qua cửa sổ hệ thống/guard; không can thiệp UAC/secure desktop. Mọi lỗi truy cập process phải được bắt và bỏ qua an toàn.
- **Android**: mọi tính năng phải **không crash khi thiếu quyền**. Trạng thái quyền được kiểm tra qua `Permissions.snapshot` + tab Cài đặt (`SettingsScreen`), cập nhật lại trong `GuardCoordinator.onPermissionsChanged()`; UsageStats là fallback khi Accessibility chưa bật. Không đọc nội dung cửa sổ (`canRetrieveWindowContent=false`), không keylog.
- Không dùng thủ thuật vượt giới hạn OS (Device Owner, ẩn app, tự cấp quyền, exploit OEM). Giới hạn phải ghi rõ trong docs.

### 4.5 Hiệu năng

- Desktop: poll foreground ~250–500 ms hoặc dùng WinEventHook; không render liên tục; CPU/RAM thấp trên máy 8 GB RAM / Intel HD 610.
- Android: foreground service nhẹ, không giữ wake lock vô hạn; dùng exact alarm tiết kiệm cho deadline nếu được phép.
- Báo cáo 7/30 ngày phải chạy bằng SQL index + tổng hợp trong bộ nhớ, không N+1.

## 5. Quy ước mã nguồn và tài liệu

- Tài liệu viết bằng tiếng Việt; tên file/thư mục/code dùng tiếng Anh, `snake_case` cho Rust/SQL, `PascalCase` cho Kotlin/Compose.
- Mỗi thư mục dự án có README ngắn khi bắt đầu code; đường dẫn thư mục theo `docs/02-architecture.md`.
- Không copy DDL/JSON Schema thủ công khác nhau giữa các nền tảng; dùng cơ chế nhúng/đồng bộ từ `shared-schema/` và có kiểm tra checksum khi implement.
- Test phải viết dưới dạng file test/vector/golden fixture; **không chạy** trên máy này (xem mục 2). Khi hoàn tất hạng mục, ghi chú rõ test nào đã viết và chưa chạy.
- Không tạo file memory cá nhân hoặc sửa thư mục memory; chỉ làm việc trong repo dự án.

## 6. Quy trình làm việc

1. Đọc `docs/` liên quan và yêu cầu người dùng.
2. Nếu yêu cầu mơ hồ hoặc đụng contract/quyền riêng tư: hỏi trước khi đoán.
3. Cập nhật tài liệu trước hoặc cùng lúc với code khi thay đổi hành vi/contract.
4. Viết code + test/vector; tự review tĩnh (không build, không test).
5. Báo cáo ngắn: file đã tạo/sửa, quyết định, phần chưa làm, và xác nhận **chưa chạy build/test**.
6. Việc người dùng cần chạy trên PC riêng (nếu có) ghi trong `docs/09-testing-and-verification.md` hoặc ghi chú bàn giao.

## 7. Những việc bị cấm

- Chạy/tải cargo, package manager, toolchain, dependency hoặc test trên máy này.
- Tự ý deploy cloud, tạo tài khoản, nhập API key hoặc gửi dữ liệu ra mạng.
- Ghi log nội dung gõ phím, mật khẩu, nội dung màn hình; đọc quá phạm vi tên tiến trình/tiêu đề cửa sổ/tên package cần thiết.
- Bỏ qua kiểm tra quyền Android hoặc để app crash khi thiếu quyền.
- Tuyên bố đã kiểm thử/build khi thực tế chưa chạy.
