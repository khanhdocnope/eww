# 08 — Mobile Client (Android, Kotlin + Compose)

> **Trạng thái MVP:** mã nguồn đã viết trong `mobile/app/` (Kotlin + Jetpack Compose), **chưa build/chạy test**. Các mục đánh dấu *(chưa làm)* mới chỉ là thiết kế. Package: `com.localfocusguard.app`; `minSdk 29`, `targetSdk 35`, `compileSdk 35`.

## 1. Thành phần

- **Compose UI** (`ui/`): `MainActivity` + `GuardApp` với thanh điều hướng dưới 3 tab: **Phiên** (`DashboardScreen`), **Báo cáo** (`ReportScreen`), **Cài đặt** (`SettingsScreen`). UI mỏng, không giữ logic đếm giờ; quan sát `GuardState.view` (StateFlow).
- **`GuardCoordinator`** (`guard/GuardCoordinator.kt`, singleton `object`): sở hữu engine Kotlin, ticker coroutine 250 ms (`delay(250)` trên `Dispatchers.IO`), SQLite (`DbHelper` + `FocusRepository`), overlay, LAN worker. Mọi thao tác ghi dùng `Mutex` + `withContext(Dispatchers.IO)`. Khởi tạo lười qua `ensureInitialized(context)` (gọi từ `MainActivity`/service).
- **`FocusGuardService`**: foreground service (`specialUse`) **không** sở hữu engine/DB — chỉ quan sát `GuardState.view` để cập nhật notification thường trực và tự `stopSelf()` khi phiên không còn active. Bắt đầu/dừng bởi coordinator; không giữ wake lock.
- **`FocusAccessibilityService`** (tùy chọn): nhận `TYPE_WINDOW_STATE_CHANGED` để biết package foreground gần như tức thời; `canRetrieveWindowContent=false`, không đọc text/nội dung. Có thể gọi `performGlobalAction(GLOBAL_ACTION_HOME)` khi được coordinator yêu cầu.
- **`UsageStatsProbe`** + **`ForegroundProbe`**: fallback khi Accessibility chưa bật; `UsageStatsManager.queryEvents` cửa sổ ngắn lấy event resumed gần nhất. Trả `null` khi màn hình tắt hoặc keyguard đang khóa (không tính xao nhãng). Nếu package foreground là chính app Guard nhưng UI Guard không hiển thị (`AppVisibility.isVisible == false`) và `guardOn`, trả lại package trước đó (`lastNonOwn`).
- **`GuardOverlay`**: `WindowManager` với `TYPE_APPLICATION_OVERLAY`, màn hình tối giản thông báo đã trừ điểm + nút **“Quay lại phiên”** (ẩn overlay và mở `MainActivity`; có thể bị Android 12+ chặn background activity start → fallback `goHome()`). Cần quyền overlay.
- **`GuardNotifier`**: notification channel + notification thường trực/vi phạm.
- **`Permissions`**: kiểm tra trạng thái quyền và mở đúng màn hình cài đặt; không crash/không loop khi thiếu quyền. Pin & OEM chỉ là hướng dẫn + nút mở màn hình cài đặt pin và màn hình hãng (nếu tồn tại).
- **`LanPrefs` + `LanClient` + `LanSync`**: ghép đôi và đẩy outbox lên LAN hub của desktop (chỉ `POST /v1/pair` và `POST /v1/sync/push`; xem mục 7).
- **`Data`**: `DbHelper` (SQLite WAL, `busy_timeout = 3000`, nạp DDL từ asset + kiểm SHA-256), `FocusRepository`, `Models`.
- **`Domain`**: `Engine.kt`, `Policy.kt`, `Report.kt`, `Ids.kt` — thuần Kotlin/JVM, không phụ thuộc Android, kiểm thử bằng JVM unit test.

## 2. Quyền và cách kiểm tra

| Quyền/năng lực | Manifest / API | Cách xin | Khi thiếu |
|---|---|---|---|
| Usage Access | `PACKAGE_USAGE_STATS` (khai báo manifest, cấp qua AppOps) | Mở `Settings.ACTION_USAGE_ACCESS_SETTINGS`; kiểm tra `AppOpsManager.OPSTR_GET_USAGE_STATS` | Không crash; tab Cài đặt hiện “chưa cấp”; không phát hiện xao nhãng trừ khi Accessibility đang bật |
| Accessibility | Service với `BIND_ACCESSIBILITY_SERVICE`, meta-data XML | Mở `Settings.ACTION_ACCESSIBILITY_SETTINGS`, người dùng tự bật | Fallback sang UsageStats; thiếu cả hai → `MonitoringMode.NONE`: phiên vẫn đếm giờ, chỉ đếm giờ, không phát hiện xao nhãng |
| Overlay | `SYSTEM_ALERT_WINDOW` | `Settings.ACTION_MANAGE_OVERLAY_PERMISSION` với URI package; kiểm tra `Settings.canDrawOverlays` | Không vẽ overlay; khi `PENALIZED` + còn xao nhãng sẽ gọi `goHome()` qua Accessibility (throttle 2,5 giây) nếu có, còn lại chỉ notification/cảnh báo; UI báo rõ giới hạn |
| Thông báo | `POST_NOTIFICATIONS` (Android 13+) | Runtime permission trong Cài đặt | Foreground service vẫn chạy nhưng notification có thể bị chặn; nhắc người dùng bật |
| Foreground service | `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_SPECIAL_USE` (Android 14+) | Không xin runtime; `foregroundServiceType="specialUse"` + property `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` | Không bắt đầu phiên nếu không thể chạy FGS; báo lỗi rõ (bọc try/catch khi `startForegroundService`) |
| Pin | `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Chỉ mở màn hình cài đặt pin (`openBatterySettings`), không tự ý đổi cài đặt | Cảnh báo OEM có thể kill nền |
| Exact alarm | *(chưa dùng)* `SCHEDULE_EXACT_ALARM` | — | **Chưa triển khai**; chỉ có ticker trong tiến trình; máy ngủ sâu/tiến trình chết thì không có thông báo đúng deadline cho tới khi mở lại app |
| Khởi động lại | *(chưa dùng)* `RECEIVE_BOOT_COMPLETED` | — | Không auto-resume; mở lại app sẽ khôi phục theo anchor + ghi `SESSION_INTERRUPTED` (mục 5) |
| Mạng | `INTERNET`, `ACCESS_NETWORK_STATE` | Không runtime | LAN không hoạt động; app vẫn chạy offline |

Quyền được kiểm tra lại khi quay lại app (`MainActivity.onResume` → `GuardCoordinator.onPermissionsChanged()`), không tự bật/tắt cài đặt hệ thống thay người dùng.

## 3. Manifest và service (tóm tắt)

- `FocusAccessibilityService`: permission `android.permission.BIND_ACCESSIBILITY_SERVICE`, `android:exported="false"`, intent-filter `android.accessibilityservice.AccessibilityService`, meta-data trỏ `res/xml/accessibility_service_config.xml`.
- `accessibility_service_config.xml`: `accessibilityEventTypes="typeWindowStateChanged"`, `accessibilityFeedbackType="feedbackGeneric"`, `notificationTimeout` ngắn, `canRetrieveWindowContent="false"`.
- `FocusGuardService`: `android:foregroundServiceType="specialUse"`, property `android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE`, notification channel riêng, notification ongoing.
- Bắt đầu/dừng service được gọi từ coordinator (thường khi `MainActivity` đang foreground); khi dừng phiên, service gọi `stopForeground(STOP_FOREGROUND_REMOVE)` + `stopSelf()`. `startForegroundService` từ nền có thể bị Android 12+ chặn — code bọc try/catch, không crash.
- Không dùng `AccessibilityService` để tự bấm/tự cấp quyền hay đọc nội dung; chỉ nhận package foreground và `performGlobalAction(GLOBAL_ACTION_HOME)` như fallback enforcement khi không có quyền overlay.

## 4. Vòng chạy của `GuardCoordinator`

- Khởi tạo (`ensureInitialized`): mở DB (asset DDL + kiểm SHA-256), đọc/tạo `device_id` (`android-<uuidv7>`, lưu SharedPreferences `focus_guard_prefs` key `device_id`), khởi tạo `LanSync.init(context, repository, deviceId)`, gọi `recoverLocked` nếu có phiên active.
- Bắt đầu phiên (`startSession`): validate form → `Engine.start(policy, nowMono)` → ghi transaction (`SESSION_STARTED` + projection + outbox LAN) → lưu anchor JSON `active_anchor` trong `app_config` → mở segment `RUNNING` → bật ticker 250 ms và xin chạy `FocusGuardService` → `LanSync.kick()`.
- Mỗi tick (`tickOnce` trên `Dispatchers.IO`):
  1. `nowMono = SystemClock.elapsedRealtime()`, `nowWall = System.currentTimeMillis()`.
  2. Lấy `PermissionState`; `MonitoringMode` = `ACCESSIBILITY` / `USAGE_STATS` / `NONE`.
  3. Probe foreground (Accessibility ưu tiên, fallback UsageStats); xác định offending: app không nằm trong `allowed_targets`, không thuộc ignore list, không phải app Guard.
  4. Gọi `Engine.tick(nowMono, offending)`; thực thi effects theo thứ tự: ghi DB trước (phase/segment/violation + ledger + outbox), rồi overlay/home/notification.
  5. Mỗi ≥ 5 giây hoặc khi đổi pha: lưu anchor; đóng/mở segment khi đổi pha; `LanSync.kick()` khi có event mới.
- Ignore list mặc định (`ForegroundProbe`): package của app Guard, `com.android.systemui`, permission controller/installer, launcher (HOME intent), IME đang bật + default IME. Không ignore ứng dụng thường (trình duyệt, mạng xã hội...).
- Enforcement khi `PENALIZED` và còn xao nhãng: có quyền overlay → hiện overlay (`GuardOverlay`), nếu người dùng quay lại app xao nhãng sau khi ẩn overlay, effect `Minimize` sẽ hiện lại overlay; không có quyền overlay → gọi `FocusAccessibilityService.goHome()` throttle 2,5 giây nếu Accessibility đang bật, còn lại chỉ notification + cảnh báo.
- Overlay dùng `FLAG_NOT_FOCUSABLE`-style cửa sổ phủ; nút **“Quay lại phiên”** ẩn overlay + mở `MainActivity` (bọc try/catch); không phải màn hình khóa bảo mật — người dùng vẫn có thể bấm Home/Recents hoặc gỡ overlay.
- Screen off / keyguard: probe trả `null` → không có offender; timer vẫn tiếp tục theo `elapsedRealtime`; mở khóa tick tiếp tục. Không có wake lock, không có exact alarm.
- Kết thúc sớm: Dashboard hiện hộp thoại xác nhận (mặc định “Tiếp tục tập trung”; nút xác nhận ghi rõ “Kết thúc sớm (-N điểm)”) → `abandonSession(confirmed = true)`: đóng segment hiện tại (nếu lỗi DB → hoàn tác engine), rồi `ABANDONED` + violation `ABANDON` + ledger `EARLY_ABANDON` + outbox trong transaction, xoá anchor, dừng ticker/overlay/service, `LanSync.kick()`. `confirmed = false` không đổi gì.
- Hết giờ (`completeLocked`): đóng segment, ghi `SESSION_COMPLETED`, xoá anchor, dừng ticker/overlay/service, `LanSync.kick()`.
- Mở lại app giữa phiên: UI đọc `GuardState.view`; coordinator là nguồn duy nhất, không tạo timer thứ hai.

## 5. Khôi phục sau kill/reboot (đã triển khai)

- Anchor `active_anchor` trong `app_config`: `{ session_id, mono_ms, remaining_ms, boot_utc_offset_ms, saved_at_utc_ms }`; ghi khi bắt đầu, mỗi ≤ 5 giây khi tick, mỗi lần đổi pha; xoá (`"null"`) khi `COMPLETED`/`ABANDONED`.
- `recoverLocked(nowMono, nowWall)` khi khởi tạo:
  - Cùng lần boot (anchor đúng `session_id` và `|saved_boot_offset - (nowWall - nowMono)| ≤ 30_000 ms`): `remaining = max(0, saved_remaining_ms - max(0, nowMono - saved_mono_ms))`.
  - Khác boot/thiếu anchor: `remaining = max(0, deadline_at_utc_ms - nowWall)` (ước lượng wall clock).
  - Luôn append `SESSION_INTERRUPTED` (`recovered_phase`, `remaining_ms_at_recovery`, `kind = PROCESS_RESTART | REBOOT_OR_ANCHOR_MISSING`), **không đẩy LAN** (`enqueueLan = false`).
  - `remaining == 0` → chốt `COMPLETED` + xoá anchor; ngược lại `Engine.resumePhase(policy, phase, remaining, nowMono)` — episode/`compliant_since` dở dang không khôi phục, guard bật khi `phase == PENALIZED`; mở segment mới từ thời điểm khôi phục; lưu anchor mới; chạy lại ticker + service.
- **Không tự phạt**; strict mode chưa có. Khoảng thời gian app chết không có segment nên không được tính vào `focus_rate`.
- Hệ quả: nếu tiến trình bị OEM kill giữa phiên, đồng hồ không chạy trong lúc chết (không có thông báo cảnh báo/vi phạm trong khoảng đó); mở lại app mới tính tiếp remaining và chạy tiếp. Đây là giới hạn đã biết ở MVP.

## 6. OEM kill background — thực tế và giảm thiểu

- Rủi ro: Xiaomi/HyperOS, OPPO/ColorOS, vivo, Samsung, Huawei... có thể kill tiến trình dù có foreground service; người dùng cũng có thể force-stop.
- Giảm thiểu đã có: foreground service + notification thường trực; khối **Pin & OEM** trong tab Cài đặt (giải thích + nút mở “Tối ưu pin” và “Cài đặt hãng” nếu màn hình tồn tại); ưu tiên AccessibilityService khi đã bật; không giữ wake lock; khôi phục bằng anchor + `SESSION_INTERRUPTED`.
- Không hứa “chạy 100% không bị kill trên mọi máy”; test trên thiết bị thật là bước bắt buộc. Không dùng thủ thuật Device Owner/MDM hay exploit OEM.

## 7. Đồng bộ LAN (Android — chỉ push)

- Người dùng nhập **địa chỉ hub** (ví dụ `192.168.1.10:47820`, `10.0.2.2:47820` cho emulator, `127.0.0.1:47820` khi `adb reverse`) + **mã 6 số** lấy từ tab “Cài đặt & LAN” của desktop. `LanPrefs.normalizeBaseUrl` tự thêm `http://` và cổng `47820` nếu thiếu.
- `LanSync.pair()` gọi `LanClient.pair` → `POST /v1/pair` (timeout 6 giây, `HttpURLConnection`), nhận token + `hubDeviceId`/`hubName`/`serverTimeUtcMs`, lưu vào SharedPreferences `focus_guard_lan` (riêng tư của app), rồi `kick()`.
- `LanSync` có một coroutine worker (khoá `Mutex`, `Dispatchers.IO`): mỗi vòng lấy tối đa **50 event** outbox LAN chưa gửi (`next_attempt_at_utc_ms <= now`), gửi `POST /v1/sync/push` kèm `Authorization: Bearer <token>`. Event accepted/duplicates → `markOutboxDelivered`; event rejected → `markOutboxFailed` +30 giây, lưu `rejected:<codes>`; lỗi mạng/`401` → `markOutboxFailed` +5 giây; backoff worker `2s → 4s → … → 60s` + jitter (0–750 ms). `runLoop` bọc `syncOnce()` trong try/catch (rethrow `CancellationException`).
- `kick()` được gọi khi: bắt đầu phiên, có event mới (phase/segment/violation/completed), kết thúc sớm, ghép đôi thành công, hoặc người dùng bấm “Đẩy ngay”. Tab Cài đặt hiển thị Hub, Hub device id, “Hàng đợi LAN còn N sự kiện chưa gửi”, nút “Đẩy ngay” và “Ngắt ghép đôi” (xoá cấu hình, dừng worker).
- Event được đưa vào outbox LAN: `SESSION_STARTED`, `PHASE_CHANGED`, `VIOLATION_RECORDED`, `FOCUS_SEGMENT_RECORDED` (khi đóng segment), `SESSION_COMPLETED`, `SESSION_ABANDONED`. **Không** đưa `SESSION_INTERRUPTED`.
- **Chưa có:** mDNS/NsdManager discovery (nhập IP thủ công), pull, join/follower, heartbeat, lease, UI chọn phiên đang chạy trên PC, WorkManager/worker tự chạy lúc khởi động (chỉ `kick()` khi có hoạt động trong app; outbox vẫn nằm trong SQLite nên mở app/`kick()` sau sẽ đẩy bù), tự xoá cấu hình khi `401` (chỉ backoff; người dùng bấm “Ngắt ghép đôi” rồi ghép lại), revoke token phía desktop (token desktop chỉ trong RAM).

## 8. Báo cáo trên Android

- `loadReport(days)`: cửa sổ theo **múi giờ local** (`java.time.ZoneId.systemDefault()`): `start` = đầu ngày `today - (days - 1)`, `end` = đầu ngày mai; trả `Report` dựng bằng `domain/Report.kt` (cùng thuật toán với desktop).
- `FocusRepository.reportInput`: segments lọc qua `JOIN sessions` với `s.ended_at_utc_ms >= ? AND < ? AND s.state IN ('COMPLETED','ABANDONED')`; violations lọc `kind = 'DISTRACTION'`; ledger theo `occurred_at_utc_ms`; outcomes theo `sessions.ended_at_utc_ms`. Sau đó `buildSlice` kẹp từng segment vào `[start, end)`.
- Fixture `shared-schema/fixtures/expected_report_*.json` dùng `start_utc_ms`/`end_utc_ms` tường minh (UTC); UI thực tế dùng biên ngày local nên số liệu có thể khác fixture nếu múi giờ không phải UTC — test vector `report_cases.json` mới kiểm tra công thức với biên tường minh.

## 9. Kiểm thử thủ công (người dùng chạy trên thiết bị/emulator)

- Cài đặt sạch, chưa cấp quyền: mở app không crash; tab Cài đặt hiển thị đúng trạng thái 4 quyền; bắt đầu phiên vẫn chạy (chế độ chỉ đếm giờ) và hiển thị cảnh báo giám sát hạn chế.
- Cấp Usage Access (emulator debug: `adb shell appops set com.localfocusguard.app GET_USAGE_STATS allow`) hoặc bật Accessibility thủ công trong Settings.
- Chọn allowlist package (ví dụ ứng dụng ghi chú), mở app khác trong phiên → cảnh báo ở 10 s, overlay + trừ điểm ở 30 s (hoặc về Home nếu không có quyền overlay mà có Accessibility).
- Quay lại app hợp lệ trong grace → không phạt. Ở `PENALIZED`, quay lại hợp lệ đủ 5 s → tắt overlay/guard.
- Bấm “Quay lại phiên” trên overlay → về app Guard, overlay ẩn; mở lại app xao nhãng → overlay hiện lại.
- Ngắt mạng, chạy tiếp, bật mạng + bấm “Đẩy ngay” (hoặc thao tác trong phiên) → outbox đẩy bù, không trùng điểm trên desktop.
- Khóa màn hình 1 phút giữa phiên → không bị tính xao nhãng, timer vẫn đúng khi mở khóa.
- Force-stop app giữa phiên rồi mở lại → khôi phục phiên còn hạn/COMPLETED theo anchor, có `SESSION_INTERRUPTED`, không crash, không tự trừ điểm.
- (Khuyến nghị) test trên thiết bị thật với OEM của người dùng, theo dõi log pin và hành vi kill nền.
