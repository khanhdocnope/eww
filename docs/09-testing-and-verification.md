# 09 — Kiểm thử và xác minh

> **Trạng thái (12/2026): toàn bộ mã và test đã viết nhưng CHƯA chạy build/test.** Tài liệu này liệt kê test đã viết, cách người dùng tự chạy trên PC/thiết bị riêng, và checklist E2E thủ công.

## 1. Quy tắc môi trường (nhắc lại — bắt buộc)

Trên máy AntiGem hiện tại (nơi agent làm việc):

- **Không chạy `cargo`**, không tải crate/toolchain, không chạy `cargo test/build/run/check/clippy`.
- **Không chạy** `pnpm/npm install`, Gradle, emulator, adb test, unit test hoặc build native.
- **Không tải dependency** dưới mọi hình thức; không tạo lockfile bằng package manager.
- Agent chỉ viết code, tài liệu, test/vector/script; **tự review tĩnh** và ghi rõ “chưa chạy”.
- Mọi lệnh dưới đây chỉ là hướng dẫn để **người dùng tự chạy trên PC riêng** (có Rust/Node/Android SDK) khi muốn xác minh.

## 2. Tầng test và trạng thái

| Tầng | Ở đâu | Nội dung | Đã viết | Đã chạy? |
|---|---|---|---|---|
| Conformance vectors (state machine) | `shared-schema/test-vectors/state_machine_cases.json` (9 case) + `desktop/src-tauri/tests/engine_vectors.rs` + `mobile/.../domain/EngineVectorsTest.kt` | Cùng input → cùng phase/effects cho Rust & Kotlin | Có | **Chưa** |
| Conformance vectors (report) | `shared-schema/test-vectors/report_cases.json` (2 case: weighted overall + window clipping; empty input → tỉ lệ `null`) + `report_vectors.rs` + `ReportVectorsTest.kt` | Công thức báo cáo, kẹp cửa sổ, tie-break | Có | **Chưa** |
| Policy/IDs (Kotlin) | `PolicyTest.kt`, `IdsTest.kt` | Default, biên lỗi, `grace=0`; UUIDv7 version/variant | Có | **Chưa** |
| Persistence + LAN ingest (Rust) | `desktop/src-tauri/src/db/tests.rs` (5 test) | Seed fixtures khớp `expected_report_7d/30d`; dedupe `event_id` + `source_key` unique; projection violation/segment Android một lần; vòng đời phiên Android (started/phase/violation/segment/completed/abandoned) được materialize + báo cáo; reject device lạ / payload thiếu / session_id rỗng không để rác, phiên Android không bị coi là active local | Có | **Chưa** |
| Recovery anchor (Rust) | `desktop/src-tauri/src/app_state.rs` `#[cfg(test)] mod tests` (3 test) | Cùng boot dùng monotonic; khác boot fallback wall deadline; thiếu anchor/quá hạn/anchor phiên khác kẹp về 0 | Có | **Chưa** |
| Recovery/coordinator (Kotlin) | *(chưa có unit test riêng; phụ thuộc Android framework, chỉ test thủ công)* | — | Không | — |
| UI frontend (TS) | *(chưa có unit test)* | `pnpm build` chỉ kiểm tra type + bundle | Không | — |
| Contract/sync (Rust axum test) | *(chưa có test tự động cho `sync/lan.rs`)* | Pair dùng một lần, 401, push dedupe | Không | — |
| Manual E2E | Windows thật + Android thật/emulator | Checklist mục 5.3 | — | **Chưa** |
| Cloud test | — | Không áp dụng (cloud chưa triển khai) | — | — |

## 3. Test vectors dùng chung

### 3.1 `state_machine_cases.json` (9 case)

Mỗi case có `name`, `policy`, `steps`; mỗi step có `op` (`tick` hoặc `abandon`), `at_ms`, `offending` (chuỗi hoặc `null`), với `abandon` có thêm `confirmed`, và kỳ vọng `expect_phase` + `expect_effects` (mảng chuỗi như `"Warn"`, `"GuardOn"`, `"GuardOff"`, `"Minimize"`, `"Violation:<points>"`, `"Completed"`, `"Abandoned:<points>"`; ví dụ `"Violation:5"`, `"Abandoned:20"`).

9 case hiện có:

1. `completed_at_deadline` — chạy bình thường → `COMPLETED` đúng deadline.
2. `return_before_warning_no_penalty` — xao nhãng < 10 s rồi quay lại → không warning, không phạt.
3. `warn_once_then_return` — xao nhãng 10–29 s rồi quay lại → đúng 1 warning, không phạt.
4. `penalty_once_after_grace_and_clean_return` — xao nhãng ≥ 30 s → đúng 1 violation 5 điểm, guard bật, `Minimize` mỗi tick khi còn xao nhãng; hợp lệ 5 s → về `RUNNING`.
5. `penalized_does_not_double_penalize_short_returns` — ở `PENALIZED`, hợp lệ < 5 s rồi xao nhãng lại → không phạt lặp.
6. `abandon_requires_confirmation` — abandon chưa xác nhận → không đổi; xác nhận → `ABANDONED` + điểm abandon.
7. `deadline_wins_over_grace` — hết giờ đúng lúc hết grace → `COMPLETED`, không tạo violation.
8. `zero_grace_penalizes_immediately` — `grace=0` → `["GuardOn", "Violation:5"]` ngay trong tick phát hiện xao nhãng.
9. `short_grace_warns_immediately` — `grace < 10s` → cảnh báo ngay khi vào grace, hết grace vẫn phạt.

Ghi chú: bất biến “đổi wall clock không làm đổi kết quả” đúng theo thiết kế kiểu dữ liệu (engine chỉ nhận `now_mono`); chưa có test riêng mô phỏng đổi wall clock ở runner. Case “deadline rơi giữa hai tick” được phủ bởi `completed_at_deadline` (tick vượt deadline trả `Completed`).

### 3.2 `report_cases.json` (2 case)

1. `weighted_overall_and_window_clipping` — `focus_rate` tính lại từ tổng ms (không lấy trung bình tỉ lệ), `penalty_points` cộng theo ledger, segments bị kẹp vào `[start, end)`, top offenders đúng thứ tự tie-break (kể cả `app_label` null → dùng `app_id`, rồi `platform`, `app_id`).
2. `empty_input_rates_are_null` — đầu vào rỗng → `focus_rate`, `completion_rate` là `null` (không chia cho 0), điểm 0, top offenders rỗng.

So sánh: số nguyên tuyệt đối; số thực so với dung sai (test Rust/Kotlin dùng tolerance nhỏ, xem file test).

### 3.3 Fixtures

- `seed_demo.sql`: tạo device + sessions + events + violations + ledger + segments cố định để test báo cáo và UI.
- `expected_report_7d.json`, `expected_report_30d.json`: kết quả mong đợi tương ứng seed, với `start_utc_ms`/`end_utc_ms` tường minh. Desktop test `seed_demo_matches_expected_7d_and_30d_reports` nạp seed vào SQLite in-memory, gọi `report_store` và so khớp fixture.
- Android test `ReportVectorsTest` đọc `test-vectors/report_cases.json` qua test resource (classpath trỏ vào `shared-schema/`), không đọc fixture 7/30 ngày (do biên ngày local khác UTC).
- Không hardcode thời gian “now” trong test; luôn truyền `start/end` tường minh.

## 4. Lệnh người dùng có thể chạy trên PC riêng (KHÔNG chạy ở đây)

Chỉ ghi để tham khảo; agent không thực thi. Repo **chưa có lockfile** (`Cargo.lock`, `pnpm-lock.yaml`) và **chưa có `gradlew`/wrapper jar** — người dùng sẽ tạo khi chạy lần đầu trên máy riêng.

```bash
# Desktop — chuẩn bị (trên PC Windows có Rust MSVC + Node + pnpm + WebView2)
cd desktop
pnpm install                 # tạo pnpm-lock.yaml
pnpm build                   # tsc --noEmit && vite build
pnpm tauri dev               # chạy app desktop (cần thêm cargo tải crate lần đầu)
pnpm tauri build             # tùy chọn: hiện bundle.active=false nên chưa tạo installer

# Desktop — test Rust (chạy trong thư mục crate)
cd desktop/src-tauri
cargo test                   # engine_vectors, report_vectors, db::tests, app_state::tests
                             # (lần đầu tạo Cargo.lock và tải crate)

# Android — chuẩn bị (JDK 17 + Android SDK 35; Android Studio hoặc Gradle 8.9)
cd mobile
gradle wrapper               # tạo gradlew/gradlew.bat/gradle-wrapper.jar (repo chưa có)
                             # hoặc mở thư mục mobile/ bằng Android Studio để sync
./gradlew testDebugUnitTest  # JVM test: EngineVectorsTest, ReportVectorsTest, PolicyTest, IdsTest
./gradlew assembleDebug      # tạo APK debug
./gradlew installDebug       # cài lên thiết bị/emulator đang kết nối
```

Ghi chú:

- Chưa từng chạy các lệnh trên; không cam kết project build được cho tới khi người dùng chạy thử trên máy có toolchain. Nếu có lỗi biên dịch, sửa trên máy đó hoặc báo lại để agent sửa mã.
- Android test JVM cần `org.json:json` (đã khai báo `testImplementation`) vì lớp `org.json` trong Android SDK chỉ là stub khi chạy ngoài thiết bị.
- Desktop test `db/tests.rs` nhúng schema bằng `include_str!` trực tiếp từ `shared-schema/sql`, không cần copy file.

## 5. Test local không cần deploy server

### 5.1 LAN hub trên localhost

- Hub chạy ngay khi app desktop khởi động (không có chế độ dev riêng), bind `0.0.0.0:47820`; test bằng `curl` qua `http://127.0.0.1:47820`.
- Mở tab **Cài đặt & LAN** trên desktop để lấy mã 6 số (hết hạn 120 giây, dùng một lần).
- Android emulator: nhập hub `10.0.2.2:47820` (hoặc `http://10.0.2.2:47820`).
- Android thật qua USB: `adb reverse tcp:47820 tcp:47820` rồi nhập hub `127.0.0.1:47820` — không cần Wi-Fi.
- Ví dụ `curl` (chạy khi app desktop đang mở và sau khi đã ghép đôi để có token):

```bash
curl http://127.0.0.1:47820/v1/time
curl -X POST http://127.0.0.1:47820/v1/pair -H 'Content-Type: application/json' \
  -d '{"code":"<mã 6 số>","device":{"id":"android-demo","name":"Demo","platform":"android"}}'
# dùng token trả về:
curl http://127.0.0.1:47820/v1/session/active -H 'Authorization: Bearer <token>'
curl -X POST http://127.0.0.1:47820/v1/sync/push -H 'Authorization: Bearer <token>' \
  -H 'Content-Type: application/json' -d '{"schema_version":1,"batch_id":"b1","sender_device_id":"android-demo","sent_at_utc_ms":0,"events":[]}'
```

- Kịch bản cần thử (khi có thiết bị):
  1. Ghép đôi bằng mã 6 số; mã dùng lại lần 2 bị từ chối (`400 INVALID_CODE`).
  2. Bắt đầu phiên trên điện thoại đã ghép đôi → outbox đẩy lên hub; tab Báo cáo desktop thấy số liệu Android (completed/abandoned, top offenders, thời gian).
  3. Tắt mạng giữa phiên, tạo vi phạm trên điện thoại, bật mạng + bấm “Đẩy ngay” → event được đẩy bù, điểm chỉ cộng một lần.
  4. Gửi lặp cùng batch → hub trả `duplicates`, DB không nhân đôi.
  5. Đổi giờ điện thoại/PC ±5 phút → thời gian còn lại trên điện thoại không đổi (engine monotonic); timestamp hiển thị có thể lệch.
  6. Khởi động lại desktop → token mất, Android nhận `401` và chỉ backoff; bấm “Ngắt ghép đôi” rồi ghép lại.
  7. Kill app điện thoại giữa phiên rồi mở lại → khôi phục theo mô tả tài liệu 03/08 (có `SESSION_INTERRUPTED`, không tự trừ điểm).

### 5.2 Cloud

- **Chưa triển khai ở MVP** — không có mã nguồn, UI hay test cloud. Khi làm Phase 5: dùng mock HTTP server local để test outbox/retry/401/403/timeout; nếu muốn thử Supabase thật thì tạo project riêng, không nhập key vào repo.

### 5.3 Test trên máy thật (checklist E2E)

- **Windows**: xem cuối `07-windows-agent.md` mục 6.
- **Android**: xem cuối `08-android-client.md` mục 9.
- Kiểm tra thêm: mở app lần đầu chưa cấp quyền → không crash; tắt Accessibility giữa phiên → fallback UsageStats hoặc báo giới hạn, không crash; xoay màn hình/khoá máy không reset timer; báo cáo sau khi đổi ngày/múi giờ hiển thị đúng cửa sổ; mở hai bản desktop cùng lúc (chưa có single-instance) không làm hỏng DB.

## 6. Định nghĩa “hoàn thành” cho một hạng mục code

- Tài liệu liên quan đã cập nhật (nếu đổi contract/hành vi).
- Có test/vector/golden tương ứng được viết (kể cả khi chưa chạy).
- Đã tự review tĩnh: import, kiểu dữ liệu, transaction, quyền, trường hợp thiếu quyền/mất mạng.
- Báo cáo bàn giao ghi rõ: file đã tạo/sửa, phần chưa chạy build/test, và hướng dẫn để người dùng chạy xác minh trên PC riêng.
- **Không** tuyên bố “đã pass test/build” trên máy AntiGem.

## 7. GitHub Actions CI

Workflow `.github/workflows/ci.yml` (chạy trên runner của GitHub, không phải máy AntiGem) gồm 2 job song song, mỗi job test trước rồi mới build (bước build chỉ chạy nếu các bước test phía trên pass):

| Job | Runner | Các bước |
|---|---|---|
| `desktop` | `windows-latest` | checkout → Node 22 + pnpm 9 → `pnpm install --no-frozen-lockfile` → `pnpm build` → Rust stable MSVC → `cargo test` (trong `desktop/src-tauri`) → `pnpm tauri build --no-bundle` → upload artifact `desktop-windows` (`local-focus-guard.exe`) |
| `android` | `ubuntu-latest` | checkout → JDK 17 → Android SDK + platform 35 + build-tools 35.0.0 → Gradle 8.9 → `gradle testDebugUnitTest` (trong `mobile`) → `gradle assembleDebug` → upload artifact `android-debug-apk` (`app-debug.apk`) |

- Trigger: `push` và `pull_request` vào `main`, `workflow_dispatch`. Quyền `contents: read`.
- Repo chưa có `Cargo.lock`/`pnpm-lock.yaml`/`gradlew`; CI cài dependency trực tiếp bằng pnpm và Gradle 8.9 (không cần wrapper). Sau khi có lockfile, có thể đổi sang `--frozen-lockfile`/`--locked`.
- Trạng thái: **đã pass** tại run [`51790691779`](https://github.com/khanhdocnope/eww/actions/runs/51790691779) (commit `7092f40`):
  - Desktop: `cargo test` pass 10 test (8 unit trong lib: 5 DB/LAN ingest + 3 recovery; 1 `engine_vectors`; 1 `report_vectors`) → build release `local-focus-guard.exe` → artifact `desktop-windows`.
  - Android: `testDebugUnitTest` pass (6 test JVM: 4 file `EngineVectorsTest`, `ReportVectorsTest`, `PolicyTest`, `IdsTest`) → `assembleDebug` → artifact `android-debug-apk` (~8.6 MB).
- Các lỗi CI đã gặp và sửa trong quá trình đưa lên GitHub: setup-android gói `tools` không còn (đổi sang `packages: platform-tools`), TS18047 trong `main.ts`, thiếu `icons/icon.ico` cho Windows resource, `java.io.File` trong Kotlin DSL (`import java.io.File`), borrow `session_id` trong `abandon_session`, và fixture `expected_report_7d/30d.json` tính thiếu segment RUNNING 60 s của phiên Android bị bỏ ngang (đã sửa `android.focus_ms` 230000 → 290000; `overall.focus_ms` 7d 720000 → 780000, 30d 780000 → 840000).
- Lưu ý: CI chạy trên runner của GitHub, không chạy trên máy AntiGem; kịch bản thủ công/E2E bên dưới vẫn cần chạy trên PC Windows và điện thoại thật.
