# Local Focus Guard — Android (Kotlin + Jetpack Compose)

> **Trạng thái:** mã nguồn MVP đã viết, **chưa chạy build/test** (máy AntiGem cấm build/test/tải dependency). Repo **chưa có `gradlew`, `gradle-wrapper.jar`, lockfile** — người dùng tạo wrapper bằng Android Studio hoặc `gradle wrapper` trên máy riêng.

Ứng dụng Android native (Kotlin + Jetpack Compose) cho Local Focus Guard: đếm giờ phiên, phát hiện app foreground ngoài allowlist, cảnh báo/overlay/trừ điểm, báo cáo 7/30 ngày, đẩy sự kiện lên LAN hub của desktop. Đặc tả chi tiết: [`../docs/08-android-client.md`](../docs/08-android-client.md).

## Yêu cầu (trên máy riêng)

- JDK 17.
- Android SDK Platform 35 + Build Tools (compileSdk/targetSdk 35, minSdk 29 = Android 10).
- Gradle 8.9 (distribution khai báo sẵn trong `gradle/wrapper/gradle-wrapper.properties`) hoặc Android Studio (AGP 8.7.3, Kotlin 2.0.21, Compose BOM 2024.12.01).
- Thiết bị Android 10+ hoặc emulator.

## Tạo wrapper, build & test (người dùng tự chạy — KHÔNG chạy trên máy AntiGem)

```bash
cd mobile

# Cách 1: có Gradle 8.9 trên máy
gradle wrapper                    # sinh gradlew, gradlew.bat, gradle/wrapper/gradle-wrapper.jar
./gradlew testDebugUnitTest       # JVM unit test: EngineVectorsTest, ReportVectorsTest, PolicyTest, IdsTest
./gradlew assembleDebug           # tạo APK debug (app/build/outputs/apk/debug/)
./gradlew installDebug            # cài lên thiết bị/emulator đang kết nối

# Cách 2: mở thư mục mobile/ bằng Android Studio, để IDE sync và tạo wrapper, sau đó dùng ./gradlew ...
```

Lần đầu Gradle sẽ tải plugin/dependency từ Google Maven + Maven Central (mạng cần thiết trên máy riêng; agent không tải). Ghi chú:

- Build script tính SHA-256 của `../shared-schema/sql/0001_init.sql` và `0002_indexes.sql` tại thời điểm build và nhúng thành `BuildConfig.DDL_0001_SHA256` / `DDL_0002_SHA256`; `shared-schema/sql` được đưa vào asset, `shared-schema/` được đưa vào test resources trên classpath (test đọc `test-vectors/state_machine_cases.json`, `test-vectors/report_cases.json`).
- Vì `assets.srcDir(../shared-schema/sql)` trỏ ra ngoài thư mục module, hãy giữ nguyên cấu trúc repo (`mobile/` và `shared-schema/` là thư mục anh em). Nếu Android Studio/Gradle báo lỗi đường dẫn asset, kiểm tra lại cấu trúc này.
- JVM test cần `org.json:json:20240303` (đã khai báo `testImplementation`).
- Không sửa `shared-schema/` trực tiếp trong `mobile/` (không có bản copy).

## Cấu trúc

```text
mobile/
├── settings.gradle.kts, build.gradle.kts, gradle.properties
├── gradle/wrapper/gradle-wrapper.properties      # chưa có gradlew / wrapper jar
└── app/
    ├── build.gradle.kts                           # asset DDL + SHA-256 + Compose + JUnit/org.json
    └── src/
        ├── main/AndroidManifest.xml
        ├── main/res/{drawable/ic_focus_guard.xml, values/{strings,themes}.xml, xml/accessibility_service_config.xml}
        ├── main/java/com/localfocusguard/app/
        │   ├── domain/     # Engine.kt, Policy.kt, Report.kt, Ids.kt (thuần JVM)
        │   ├── data/       # DbHelper.kt (SQLite WAL, asset DDL + SHA-256), FocusRepository.kt, Models.kt
        │   ├── guard/      # GuardCoordinator.kt, FocusGuardService.kt, GuardNotifier.kt, GuardState.kt
        │   ├── platform/   # FocusAccessibilityService.kt, UsageStatsProbe.kt, ForegroundProbe.kt, GuardOverlay.kt, Permissions.kt
        │   ├── sync/       # LanPrefs.kt, LanClient.kt, LanSync.kt
        │   └── ui/         # MainActivity.kt, GuardApp.kt, DashboardScreen.kt, ReportScreen.kt, SettingsScreen.kt, GuardComponents.kt, Theme.kt
        └── test/java/com/localfocusguard/app/domain/
            ├── EngineVectorsTest.kt   # đọc shared-schema/test-vectors/state_machine_cases.json
            ├── ReportVectorsTest.kt   # đọc shared-schema/test-vectors/report_cases.json
            ├── PolicyTest.kt
            └── IdsTest.kt
```

## Tính năng đã có trong mã

- **Engine Kotlin thuần** khớp Rust trên cùng test vectors: `RUNNING → GRACE → PENALIZED` (cảnh báo giây thứ 10, hết ân hạn 30s mặc định → trừ 5 điểm một lần mỗi episode), `PENALIZED` cần hợp lệ liên tục 5s để về `RUNNING`, kết thúc sớm cần xác nhận → `ABANDONED` + 20 điểm.
- **`GuardCoordinator`** (singleton): sở hữu engine, ticker coroutine 250 ms trên `Dispatchers.IO`, SQLite, anchor khôi phục, overlay, LAN worker. `FocusGuardService` chỉ là foreground service (`specialUse`) hiển thị notification trạng thái.
- **Phát hiện foreground**: `FocusAccessibilityService` (chỉ package, `canRetrieveWindowContent=false`) ưu tiên; fallback `UsageStatsProbe`; màn hình tắt/khóa → `null` (không tính xao nhãng). Ignore list: app Guard, SystemUI, permission controller/installer, launcher (HOME), IME.
- **Enforcement**: hết grace → ghi violation + ledger (transaction) + overlay “Quay lại phiên” (nếu có quyền overlay); không có quyền overlay → `goHome()` qua Accessibility (throttle 2,5 giây) nếu có; còn lại notification/cảnh báo. Thiếu hết quyền: phiên vẫn đếm giờ, không crash.
- **Khôi phục sau kill/reboot**: anchor `active_anchor` trong `app_config`; cùng boot → trừ theo `elapsedRealtime`, khác boot → `deadline_at_utc_ms - now`; ghi `SESSION_INTERRUPTED` (local), tiếp tục hoặc `COMPLETED` nếu quá hạn; không tự phạt.
- **SQLite**: DDL nhúng từ asset + verify SHA-256, WAL, `busy_timeout = 3000`, `foreign_keys = ON`; event-sourced với `session_events` + projections + `sync_outbox`.
- **UI Compose 3 tab**: Phiên (form mục tiêu/thời lượng/ân hạn/allowlist package, ring timer, cảnh báo giám sát hạn chế, nút kết thúc sớm có xác nhận), Báo cáo (7/30 ngày theo múi giờ local, tổng + Desktop/Android + top offenders), Cài đặt (4 quyền + Pin & OEM + Đồng bộ LAN + thiết bị/riêng tư).
- **LAN client**: nhập địa chỉ hub thủ công (tự thêm `http://` và `:47820` nếu thiếu) + mã 6 số → `POST /v1/pair`; worker `LanSync` đẩy outbox tối đa 50 event/lần qua `POST /v1/sync/push`, backoff 2s→60s + jitter, `kick()` khi có hoạt động mới hoặc bấm “Đẩy ngay”; “Ngắt ghép đôi” xoá cấu hình. Hỗ trợ `adb reverse tcp:47820 tcp:47820` → hub `127.0.0.1:47820`; emulator dùng `10.0.2.2:47820`.

## Quyền cần bật trên thiết bị

| Quyền | Mục đích | Thiếu thì sao |
|---|---|---|
| Usage Access (`PACKAGE_USAGE_STATS`) | Fallback phát hiện app foreground | Không phát hiện được nếu cũng không bật Accessibility |
| Accessibility | Phát hiện foreground realtime + fallback về Home khi không có overlay | Fallback UsageStats |
| Overlay (`SYSTEM_ALERT_WINDOW`) | Hiện màn hình chặn khi hết ân hạn | Dùng `goHome()` nếu có Accessibility; còn lại chỉ thông báo |
| Thông báo (`POST_NOTIFICATIONS`, Android 13+) | Hiện notification phiên/cảnh báo | Notification có thể bị ẩn |
| Pin / OEM | Giảm nguy cơ bị kill nền | Nút mở màn hình cài đặt tương ứng (không tự bật) |

Cấp Usage Access nhanh khi debug: `adb shell appops set com.localfocusguard.app GET_USAGE_STATS allow`.

## Giới hạn MVP (chưa làm)

- Chưa có exact alarm cho deadline, boot receiver hay WorkManager: tiến trình bị kill thì ticker dừng; mở lại app mới khôi phục và chạy tiếp (khoảng chết không có cảnh báo/vi phạm và không tính vào `focus_rate`).
- `LanSync` chỉ chạy khi được `kick()` trong tiến trình (không có worker tự khởi động lúc mở app/định kỳ); `401` chỉ backoff, không tự xoá cấu hình; chưa có mDNS/NsdManager, pull, join/follower, heartbeat, lease.
- Chưa có strict mode, cloud, xoá lịch sử, onboarding màn hình riêng (quyền nằm trong tab Cài đặt), biểu đồ nâng cao.
- `SESSION_INTERRUPTED` không đẩy LAN; báo cáo dùng biên ngày local (khác fixture UTC).
- Chưa có test instrumentation/Compose UI; chỉ có 4 file JVM unit test cho domain.

## Ghi chú an toàn

- Không keylog, không đọc nội dung màn hình (`canRetrieveWindowContent=false`), chỉ đọc package foreground.
- Không dùng Device Owner/MDM/exploit OEM; không tự bật/tắt cài đặt hệ thống.
- Không giữ wake lock; không hứa sống sót mọi OEM — cần test trên thiết bị thật.
