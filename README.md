# Local Focus Guard

Time-boxer có điểm phạt, khóa xao nhãng và báo cáo kỷ luật — chạy **offline-first**, đồng bộ giữa **Windows 11 (desktop)** và **Android (mobile)**.

> **Trạng thái (12/2026):** MVP đã viết mã nguồn cho shared contract, desktop (Tauri v2 + Rust + Vanilla TS/Vite), Android (Kotlin + Jetpack Compose) và LAN sync cơ bản (pair + push event + active snapshot). **Chưa chạy build/test** trên máy AntiGem này; chưa có `gradlew`/wrapper jar, lockfile hay commit git. Cloud sync, strict mode, mDNS/join/follower, tray/autostart desktop, exact alarm Android và đóng gói/code signing **chưa làm** (xem [`docs/10-roadmap-and-open-decisions.md`](docs/10-roadmap-and-open-decisions.md)).

## Mục tiêu ngắn gọn

- Bắt đầu phiên tập trung với `task`, thời lượng, thời gian ân hạn (mặc định 30 giây) và điểm phạt (mặc định 5 điểm).
- Cảnh báo ở giây thứ 10; hết ân hạn thì ghi vi phạm, trừ điểm và minimize/overlay để kéo người dùng về phiên học.
- Kết thúc sớm phải xác nhận, đánh dấu `ABANDONED` và trừ điểm kỷ luật (mặc định 20 điểm).
- Báo cáo 7 ngày / 30 ngày: tỉ lệ tập trung thực tế, tổng điểm phạt, top thủ phạm xao nhãng, tách Desktop / Android / tổng hợp.
- Đồng bộ LAN không cần server (desktop làm hub); cloud (Supabase/REST) là tùy chọn, chưa triển khai ở MVP.
- Giao diện tối giản, dark mode `#050505`, accent `#7cffb2`, icon vector, nhẹ máy.

## Cấu trúc repo

| Thư mục | Nội dung | README |
|---|---|---|
| [`shared-schema/`](shared-schema/README.md) | Nguồn sự thật: DDL SQLite (`sql/`), JSON Schema (`json/`), test vectors (`test-vectors/`), fixtures (`fixtures/`). Được nhúng trực tiếp khi build desktop (Rust `include_str!`) và Android (asset + kiểm tra SHA-256). | `shared-schema/README.md` |
| [`desktop/`](desktop/README.md) | Tauri v2 + Rust backend (`src-tauri/`) và UI Vanilla TS + Vite (`src/`): engine, SQLite, Win32 adapter, GuardRunner, LAN hub (`axum`), recovery anchor. | `desktop/README.md` |
| [`mobile/`](mobile/README.md) | Android Kotlin + Jetpack Compose (`app/`): engine thuần, `GuardCoordinator`, `FocusGuardService`, Accessibility/UsageStats probe, overlay, SQLite, LAN push client, UI 3 tab. | `mobile/README.md` |
| [`docs/`](docs/README.md) | Đặc tả hành vi và contract. Đọc theo thứ tự trong `docs/README.md`. | `docs/README.md` |

## Chạy và kiểm thử trên máy riêng (KHÔNG chạy trên máy AntiGem)

Mọi lệnh chỉ để tham khảo; agent không thực thi trên máy AntiGem. Chi tiết và checklist ở [`docs/09-testing-and-verification.md`](docs/09-testing-and-verification.md).

```bash
# Desktop: cần Rust (MSVC trên Windows), Node + pnpm, WebView2
cd desktop
pnpm install
pnpm build                      # tsc --noEmit && vite build
pnpm tauri dev                  # chạy app desktop
cd src-tauri && cargo test      # engine vectors, report vectors, DB tests

# Android: cần JDK 17, Android SDK 35; tạo Gradle wrapper trước (repo chưa có gradlew)
cd mobile
gradle wrapper                  # hoặc mở project bằng Android Studio để sync
./gradlew testDebugUnitTest     # JVM test: engine/report vectors, Policy, Ids
./gradlew assembleDebug         # hoặc installDebug khi có thiết bị/emulator
```

### CI trên GitHub Actions

Workflow [`.github/workflows/ci.yml`](.github/workflows/ci.yml) chạy trên push/PR vào `main` (và bấm tay):

- **Desktop (windows-latest):** `pnpm install` → `pnpm build` (type-check + Vite) → `cargo test` (engine vectors, report vectors, DB tests, recovery tests) → **chỉ khi test pass** mới `pnpm tauri build --no-bundle` và upload `local-focus-guard.exe`.
- **Android (ubuntu-latest):** cài JDK 17 + Android platform 35 → Gradle 8.9 `testDebugUnitTest` → **chỉ khi test pass** mới `assembleDebug` và upload `app-debug.apk`.

Trạng thái workflow: **đã chạy và pass** trên GitHub Actions tại run [`51790691779`](https://github.com/khanhdocnope/eww/actions/runs/51790691779) (commit `7092f40`): Desktop `cargo test` 10 test pass + build `local-focus-guard.exe`; Android `testDebugUnitTest` + `assembleDebug` pass. Artifact tải ở trang run (artifact `desktop-windows`, `android-debug-apk`). Lưu ý: CI chạy trên runner của GitHub, **không phải** trên máy AntiGem; kết quả test runtime/thủ công trên PC và điện thoại thật vẫn cần người dùng tự làm.

## Giới hạn MVP hiện tại (tóm tắt)

- **Chưa build/test:** mọi mã mới ở trạng thái "viết xong, tự review tĩnh"; lỗi biên dịch/runtime có thể còn.
- **Desktop:** không có tray icon/ẩn xuống tray, single-instance, autostart, code signing hay bundle cài đặt (`bundle.active = false`); âm thanh cảnh báo phát bằng WebAudio trong WebView (không có backend audio native); chưa có UI xoá lịch sử; chưa có strict mode.
- **Android:** chưa có exact alarm cho deadline, mDNS/NsdManager discovery hay WorkManager; tiến trình bị kill thì mất ticker cho tới khi mở lại app (khôi phục bằng anchor, ghi `SESSION_INTERRUPTED`, không tự phạt); LAN chỉ đẩy outbox khi tiến trình còn sống và có `kick()` (bắt đầu/kết thúc phiên, có event mới, ghép đôi, hoặc bấm "Đẩy ngay").
- **LAN:** hub desktop chỉ có `POST /v1/pair`, `GET /v1/session/active`, `POST /v1/sync/push`, `GET /v1/time`; bind `0.0.0.0:47820`; token chỉ lưu trong bộ nhớ (mất khi khởi động lại desktop, mất thì Android phải ghép đôi lại); chưa có pull/join/heartbeat/leave, phân giải xung đột hay thu hồi token.
- **Cloud:** chưa triển khai (outbox có cột `target` cho `lan`/`cloud` nhưng chỉ dùng `lan`).
- **Báo cáo:** biên ngày tính theo múi giờ local của người xem (desktop dùng JS `Date`, Android dùng `java.time`); fixtures/vectors dùng `start_utc_ms`/`end_utc_ms` tường minh.

## Tài liệu

Bắt đầu tại [`docs/README.md`](docs/README.md).

| Tài liệu | Nội dung |
|---|---|
| [`AGENTS.md`](AGENTS.md) | Quy tắc bắt buộc cho agent/người đóng góp, gồm lệnh cấm build/test trên máy này |
| [`docs/01-product-overview.md`](docs/01-product-overview.md) | Phạm vi, thuật ngữ, mặc định, quyết định stack |
| [`docs/02-architecture.md`](docs/02-architecture.md) | Kiến trúc, sơ đồ thành phần, cấu trúc thư mục thực tế |
| [`docs/03-state-machine.md`](docs/03-state-machine.md) | Vòng đời phiên, ân hạn, cảnh báo, hiệu ứng |
| [`docs/04-data-model.md`](docs/04-data-model.md) | JSON contract, SQLite DDL, quy ước ID/thời gian |
| [`docs/05-sync-protocol.md`](docs/05-sync-protocol.md) | Đồng bộ phiên đang chạy, chống lệch giờ, LAN/cloud, retry, trạng thái triển khai |
| [`docs/06-penalty-and-reporting.md`](docs/06-penalty-and-reporting.md) | Công thức điểm phạt và báo cáo 7/30 ngày |
| [`docs/07-windows-agent.md`](docs/07-windows-agent.md) | Hook Windows, quyền, giới hạn OS, trạng thái MVP |
| [`docs/08-android-client.md`](docs/08-android-client.md) | UsageStats, AccessibilityService, overlay, OEM kill, trạng thái MVP |
| [`docs/09-testing-and-verification.md`](docs/09-testing-and-verification.md) | Test đã viết, test vector, cách chạy trên PC riêng, checklist E2E |
| [`docs/10-roadmap-and-open-decisions.md`](docs/10-roadmap-and-open-decisions.md) | Lộ trình, quyết định đã áp dụng và việc còn thiếu |

## Quy tắc nhanh

- **Không chạy `cargo`, không tải dependency/toolchain, không chạy build/test trên máy AntiGem này.**
- Không copy DDL/JSON Schema thủ công khác nhau giữa các nền tảng; desktop và Android đều đọc trực tiếp từ `shared-schema/`.
- Thay đổi contract phải cập nhật `docs/`, shared schema và test vectors tương ứng.
