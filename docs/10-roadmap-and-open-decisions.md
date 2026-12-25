# 10 — Lộ trình triển khai và điểm cần chốt

## 1. Lộ trình và trạng thái thực tế (12/2026)

> Tất cả mã và test đã viết **chưa được biên dịch/chạy test** trên máy AntiGem; trạng thái “đã viết” chỉ có nghĩa là đã hoàn thành code + tự review tĩnh.

| Giai đoạn | Nội dung | Đầu ra | Trạng thái |
|---|---|---|---|
| **Phase 0** | Tài liệu kiến trúc, contract, quy tắc dự án | `AGENTS.md`, `README.md`, `docs/*.md` | **Đã viết** (đã cập nhật theo code thực tế) |
| **Phase 1** | Shared schema và test vectors | `shared-schema/sql/*.sql`, 6 JSON Schema, `state_machine_cases.json` (9 case), `report_cases.json` (2 case), fixtures | **Đã viết**, chưa chạy test |
| **Phase 2** | Desktop MVP | Tauri v2 + Rust: engine, Win32 foreground/minimize, toast, WebAudio beep, SQLite, GuardRunner, recovery anchor, UI Phiên/Báo cáo/Cài đặt & LAN (Vanilla TS) | **Đã viết**, chưa chạy build/test; thiếu tray/single-instance/autostart/audio native/cloud |
| **Phase 3** | Android MVP | Kotlin + Compose: engine thuần, `GuardCoordinator`, `FocusGuardService`, Accessibility/UsageStats probe, overlay, fallback Home, quyền + Pin & OEM, SQLite, UI 3 tab, recovery anchor | **Đã viết**, chưa chạy build/test; thiếu exact alarm, onboarding riêng, boot receiver |
| **Phase 4** | LAN sync (cơ bản) | Desktop hub: pair (mã 6 số dùng một lần), active snapshot, `POST /v1/sync/push` + dedupe + materialize Phiên Android, `/v1/time`; Android: pair + LAN outbox worker (push 50 event, backoff 2s→60s) | **Đã viết một phần**, chưa chạy test; **chưa có** pull, join/follower, heartbeat/lease, leave, mDNS/NsdManager, revoke/token bền |
| **Phase 5** | Cloud tùy chọn + hardening | Supabase adapter, RLS, strict mode, OEM nâng cao, đóng gói/code signing, tray/autostart, push thông báo | **Chưa bắt đầu** |

Nguyên tắc: mỗi giai đoạn chỉ bắt đầu khi contract liên quan đã rõ; không viết code trước tài liệu của phần đó. Trên máy AntiGem không build/test (xem `AGENTS.md`).

## 2. Chi tiết từng phase

### Phase 1 — Shared contract (đã viết)

- `sessions.platform` + các index (`0002_indexes.sql`).
- JSON Schema: `session`, `running-session`, `violation`, `penalty-ledger`, `sync-envelope`, `report`.
- Test vectors state machine (9 case) + report (2 case); fixtures `seed_demo.sql` + `expected_report_7d/30d.json`.
- Chưa có: script kiểm tra JSON Schema tự động, migration runner (chỉ chạy idempotent 2 file DDL).

### Phase 2 — Desktop MVP (đã viết)

- Engine thuần (`domain/engine.rs`, `policy.rs`, `report.rs`) + test vectors (`tests/engine_vectors.rs`, `tests/report_vectors.rs` — chưa chạy).
- `guard/runner.rs`: ticker 250 ms, debounce minimize 1 giây theo `app_id`, lưu anchor ≤ 5 giây/đổi pha.
- `platform/windows.rs`: foreground window, process list, `ShowWindowAsync(SW_MINIMIZE)`; `platform/notify.rs`: toast.
- SQLite repository (`db/mod.rs`, `db/report_store.rs`) nhúng DDL từ `shared-schema/sql`, transaction event + projection + outbox, test `db/tests.rs` (5 test — chưa chạy).
- Recovery anchor (`app_state.rs`, `lib.rs`) + 3 unit test (chưa chạy).
- UI Vanilla TS không framework (`desktop/src/main.ts`, `api.ts`, `types.ts`, `style.css`): 3 tab Phiên / Báo cáo / Cài đặt & LAN, ring timer SVG, WebAudio beep, xác nhận kết thúc sớm.
- **Chưa làm:** tray icon, single-instance, autostart, audio native, overlay Guard luôn nổi, PermissionCheck/onboarding riêng, xoá lịch sử, bundle/code signing (`bundle.active = false`), cloud.

### Phase 3 — Android MVP (đã viết)

- Engine Kotlin thuần (`domain/Engine.kt`, `Policy.kt`, `Report.kt`, `Ids.kt`) + 4 file JVM test (chưa chạy).
- `GuardCoordinator` sở hữu engine/ticker/DB/overlay; `FocusGuardService` chỉ giữ foreground notification; `FocusAccessibilityService`, `UsageStatsProbe`, `ForegroundProbe`, `GuardOverlay` (nút “Quay lại phiên”), fallback `goHome()` throttle 2,5 giây.
- Quyền + hướng dẫn trong tab Cài đặt (Usage Access, Accessibility, Overlay, Thông báo, Pin & OEM); không crash khi thiếu quyền.
- SQLite (`DbHelper` asset DDL + SHA-256 + WAL + `busy_timeout = 3000`), `FocusRepository`; báo cáo 7/30 ngày theo biên ngày local; recovery anchor + `SESSION_INTERRUPTED` (không tự phạt).
- UI Compose 3 tab: Phiên, Báo cáo, Cài đặt.
- **Chưa làm:** exact alarm cho deadline, boot receiver, onboarding màn hình riêng, WorkManager/worker nền tự khởi động lại khi mở app, strict mode, cloud, biểu đồ nâng cao.

### Phase 4 — LAN sync (đã viết một phần)

- Desktop hub (`sync/lan.rs`, axum 0.7): `POST /v1/pair` (mã 6 số dùng một lần, hết hạn 120s), `GET /v1/session/active` (snapshot desktop hoặc 204, cần token), `POST /v1/sync/push` (accepted/duplicates/rejected; materialize projection phiên Android theo event), `GET /v1/time`; bind `0.0.0.0:47820`; token lưu trong RAM (mất khi restart).
- Android (`sync/LanPrefs.kt`, `LanClient.kt`, `LanSync.kt`): nhập IP thủ công + mã 6 số, chỉ gọi pair + push, outbox SQLite 50 event/batch, backoff 2s→60s + jitter, `kick()` từ coordinator/UI.
- **Chưa làm:** `GET /v1/sync/pull`, `POST /v1/sessions/{id}/join|heartbeat|leave`, follower mode trên Android, hiển thị phiên đang chạy trên PC để join, mDNS/NsdManager, lease/fencing thực sự, thu hồi token/revoke UI, token hub bền qua restart, kiểm tra `seq` liên tục, xử lý xung đột nhiều authority, test tự động cho hub.
- Cần thử local: localhost, `adb reverse`, đổi giờ, ngắt mạng, push trùng.

### Phase 5 — Cloud + hardening (chưa bắt đầu)

- `CloudSupabase` sau `SyncTransport` (chưa có interface này trong code), RLS, đăng nhập tùy chọn, không chặn offline.
- Strict mode cho process death; tray/single-instance/autostart desktop; exact alarm Android; code signing; bundle cài đặt; tài liệu phát hành.

## 3. Quyết định đã áp dụng (người dùng ngầm chấp nhận khi yêu cầu tiếp tục làm app)

| # | Câu hỏi | Đã áp dụng | Ghi chú |
|---|---|---|---|
| 1 | Mobile dùng Kotlin + Compose hay Flutter? | **Kotlin + Jetpack Compose** | Flutter chỉ dự phòng cho UI; enforcement vẫn Kotlin |
| 2 | Điểm kết thúc sớm (`abandon_penalty_points`) | **20 điểm**, cấu hình được mỗi phiên (1..=10000) | Hiển thị trong hộp thoại xác nhận |
| 3 | App bị kill/reboot giữa phiên có bị trừ điểm? | **Không tự trừ**; ghi `SESSION_INTERRUPTED`, khôi phục bằng anchor | Strict mode **chưa làm** |
| 4 | Khi `allowed_targets` rỗng | Mọi app trừ guard/hệ thống đều là xao nhãng; desktop hiển thị ghi chú xác nhận trước khi bắt đầu | Android: nhập danh sách package, rỗng = không app nào được phép |
| 5 | Khi máy ngủ/khóa màn hình | Android: không tính xao nhãng (probe trả `null`), timer tiếp tục; desktop: foreground `None` khi secure desktop/lock → không kết luận xao nhãng | Không có state `PAUSED` |
| 6 | App hệ thống/launcher/IME trên Android | Bỏ qua app Guard, SystemUI, permission controller/installer, launcher (HOME), IME đang bật + default IME; không ignore app thường | — |
| 7 | Cloud | Để Phase 5, mặc định tắt, **chưa triển khai** | — |
| 8 | Lưu tiêu đề cửa sổ desktop | Có, cắt còn **160 ký tự** khi ghi violation | Chỉ dùng cho báo cáo/vi phạm |
| 9 | Xoá lịch sử | Chỉ khi người dùng chủ động; **chưa có UI/logic ở MVP** | Cần tombstone nếu bật cloud |
| 10 | Phiên chạy song song PC + điện thoại | Device-time, báo cáo tách Desktop/Android rồi cộng tổng; `top_offenders` gom theo `(platform, app_id)` | — |
| 11 | Ngôn ngữ báo cáo | Tiếng Việt cho UI/docs; định danh/field tiếng Anh | — |

## 4. Rủi ro chính và cách kiểm soát

| Rủi ro | Mức độ | Kiểm soát (thực tế trong code) |
|---|---|---|
| Android OEM kill nền / force-stop | Cao | Foreground service + hướng dẫn Pin & OEM + Accessibility ưu tiên + anchor recovery; không hứa tuyệt đối; phải test máy thật. Khoảng chết không có thông báo/không tính vi phạm |
| Lệch logic Rust/Kotlin | Trung bình | Cùng test vectors; engine nhỏ, thuần; đã đối chiếu thủ công, **chưa chạy test** |
| Lệch giờ PC/điện thoại | Cao nếu dùng wall clock | Engine chỉ nhận monotonic; snapshot dùng `remaining_ms`; recovery khác boot dùng wall deadline (ước lượng, ghi rõ) |
| Trùng điểm khi sync/retry | Trung bình | `event_id` UNIQUE + `INSERT OR IGNORE`, `source_key UNIQUE`, transaction; test Rust DB (chưa chạy) |
| Quá tải máy yếu (8 GB, HD 610) | Thấp–trung bình | Poll 250 ms, UI vanilla ít render, báo cáo SQL index + gộp trong bộ nhớ; không N+1 |
| Quyền Android bị thu hồi giữa phiên | Trung bình | `onPermissionsChanged` + kiểm tra mỗi tick, fallback, không crash |
| Bảo mật LAN hub | Trung bình | Bind `0.0.0.0:47820` (mọi interface, không lọc subnet — chỉ dùng mạng tin cậy + firewall), token RAM sau pairing, mã 6 số hết hạn 120s dùng một lần; **chưa có** revoke/UI quản lý thiết bị. Transport là HTTP thường trong LAN |
| Người dùng né bằng cách tắt agent/force-stop | Cao (bản chất) | Công cụ tự giác; ghi `SESSION_INTERRUPTED`; strict mode chưa có |
| Chưa build/test | Cao ở thời điểm bàn giao | Checklist test trên PC/thiết bị riêng (`docs/09`); agent sửa lỗi khi người dùng báo |

## 5. Việc chưa làm (để tránh phình phạm vi)

- Không làm app iOS/macOS/Linux (desktop có stub không phải Windows chỉ để dev/test engine/DB).
- Không làm tài khoản/đăng nhập bắt buộc, không làm đồng bộ nhiều người dùng/gia đình.
- Không làm chặn mạng, chặn website, proxy, DNS filter.
- Không dùng Device Owner/MDM, không chống gỡ cài đặt.
- Không làm biểu đồ nâng cao/cache báo cáo phức tạp ở MVP.
- Không tự động tải hoặc cập nhật bản thân (auto-update) ở MVP.

## 6. Bước kế tiếp

1. Người dùng chạy test/build trên PC/thiết bị riêng theo `docs/09` (desktop: `pnpm install`, `cargo test`, `pnpm tauri dev`; Android: tạo Gradle wrapper, `./gradlew testDebugUnitTest`, `assembleDebug`).
2. Báo lỗi biên dịch/runtime/logic (nếu có) để agent sửa; cập nhật docs nếu đổi hành vi.
3. Khi MVP ổn định: làm Phase 4 phần còn thiếu (join/follower, heartbeat/lease, pull, token bền + revoke) rồi Phase 5 (cloud, strict mode, tray/autostart/single-instance, exact alarm, đóng gói & code signing).
