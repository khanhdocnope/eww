# 07 — Desktop Agent (Windows 11)

> **Trạng thái MVP:** mã nguồn đã viết trong `desktop/src-tauri/` + `desktop/src/`, **chưa build/chạy test**. Các mục đánh dấu *(chưa làm)* mới chỉ là thiết kế.

## 1. Thành phần

- **Tauri v2 shell** *(chưa có tray/single-instance/autostart)*: một cửa sổ chính 980×720 (min 820×600), `bundle.active = false` (chạy dev bằng `pnpm tauri dev`). Đóng cửa sổ sẽ thoát tiến trình; nếu đang có phiên, lần mở sau khôi phục theo mục 5.
- **Rust core** (`desktop/src-tauri/src/`):
  - `domain/`: `engine.rs`, `policy.rs`, `report.rs` — thuần, không I/O, không đọc giờ hệ thống.
  - `clock.rs`: `now_utc_ms()` (wall clock) và `monotonic_ms()` (`GetTickCount64` trên Windows; `Instant` neo lần đầu trên nền tảng khác để dev/test).
  - `db/`: mở SQLite, nhúng DDL từ `shared-schema/sql`, ghi event + projection + outbox trong transaction, `report_store.rs` nạp dữ liệu báo cáo, `ingest_remote_event` cho LAN hub.
  - `guard/runner.rs`: thread ticker 250 ms, thực thi effect, lưu anchor.
  - `platform/windows.rs`: Win32 adapter (chỉ biên dịch trên Windows; nền tảng khác có stub trả rỗng/`None`).
  - `platform/notify.rs`: toast qua `tauri-plugin-notification`.
  - `sync/lan.rs`: LAN hub `axum` (pair, active snapshot, push, time).
  - `app_state.rs`, `commands.rs`, `lib.rs`, `main.rs`: runtime, Tauri command, recovery lúc khởi động.
- **Win32 adapter** (đã viết):
  - foreground window: `GetForegroundWindow`, `GetWindowThreadProcessId`, `GetWindowTextW` (tiêu đề cắt còn 160 ký tự khi ghi violation), `QueryFullProcessImageNameW` (lấy basename exe);
  - process list cho allowlist: `CreateToolhelp32Snapshot` + `Process32FirstW/NextW` (`list_processes` trả tên exe lowercase, sort, dedup);
  - minimize: `ShowWindowAsync(hwnd, SW_MINIMIZE)`.
- **Âm thanh**: chưa có backend native; UI WebView phát tiếng bíp ngắn bằng WebAudio khi nhận `guard-event` (`warn`, `violation`, `completed`). Nếu WebView bị treo/không có focus thì có thể không nghe thấy; toast/notification và minimize vẫn hoạt động.
- **UI** (`desktop/src/main.ts`, Vanilla TS + Vite, không framework):
  - tab **Phiên học**: form mục tiêu, thời lượng, ân hạn, điểm phạt, điểm abandon, chọn allowlist từ danh sách tiến trình; ring timer SVG; nút kết thúc sớm kèm hộp thoại xác nhận (mặc định huỷ).
  - tab **Báo cáo**: 7/30 ngày, biên ngày theo múi giờ local của WebView (`start` = đầu ngày cách `days-1` ngày, `end` = đầu ngày mai); hiển thị tỉ lệ tập trung, tổng điểm, completed/abandoned, top offenders 3 khối Desktop/Android/Tổng hợp.
  - tab **Cài đặt & LAN**: mã ghép đôi 6 số + đếm ngược + nút tạo mã mới, thông tin thiết bị, ghi chú quyền riêng tư; chưa có mDNS/cloud/autostart hay xoá lịch sử.

## 2. Phát hiện foreground

- Nhịp tick engine: 250 ms (`thread::sleep(250ms)`); probe foreground mỗi tick (chưa dùng `SetWinEventHook`).
- Chuẩn hoá tên tiến trình: basename của exe, lowercase, so khớp `allowed_targets` (ví dụ `code.exe`, `firefox.exe`). `allowed_targets` được trim, lowercase, sort + dedup.
- Cửa sổ không lấy được tên tiến trình (secure desktop/UAC, tiến trình bảo vệ, elevated): `foreground_window()` trả `None` → tick coi như **không xác định**, không kết luận xao nhãng, không crash.
- `explorer.exe` được xử lý riêng: nếu lớp cửa sổ là shell (`Progman`, `WorkerW`, `Shell_TrayWnd`, `Shell_SecondaryTrayWnd`) thì trả `None` (bỏ qua); File Explorer mở thư mục là cửa sổ bình thường (tính là app, không bị ignore).
- Danh sách tiến trình bỏ qua mặc định (`IGNORED_WINDOWS_PROCESSES`): `focusguard.exe`, `local-focus-guard.exe`, `searchhost.exe`, `startmenuexperiencehost.exe`, `shellexperiencehost.exe`, `textinputhost.exe`, `lockapp.exe`. Không dùng ignore class Win32 khác (không bỏ qua toàn bộ lớp như `ApplicationFrameWindow`...).
- Mỗi phiên người dùng chọn app cần dùng (`allowed_targets`); app ngoài danh sách là xao nhãng. Nếu danh sách rỗng: mọi tiến trình không bị ignore là xao nhãng; UI hiển thị ghi chú xác nhận khi allowlist rỗng trước khi bắt đầu.

## 3. Thực thi khi vi phạm

- `GRACE`: chỉ phát cảnh báo (toast + `guard-event` để UI bíp) một lần ở `min(10s, grace)`; không minimize.
- Khi hết grace (`PENALIZED`):
  1. Ghi DB (violation + ledger + event + outbox) trong **một transaction**, trước khi thực thi UI effect.
  2. Toast “Đã trừ X điểm” + phát `guard-event` (UI bíp âm thấp).
  3. Minimize cửa sổ xao nhãng hiện tại (`ShowWindowAsync`).
  4. Runner tiếp tục mỗi tick kiểm tra foreground; nếu vẫn là app xao nhãng, engine trả `Effect::Minimize { app_id }`; runner debounce **1 giây theo `app_id`** (chỉ minimize nếu cửa sổ foreground hiện tại đúng `app_id` đó) cho tới khi foreground hợp lệ hoặc hết giờ.
- Không có cửa sổ Guard riêng luôn nổi; trạng thái guard phản ánh qua UI (`guard_on`, `guard-event`) và toast.
- Toast có thể bị Windows Focus Assist/Do Not Disturb ẩn; vì vậy luôn kèm âm thanh WebAudio (khi WebView sống) và ghi nhận trạng thái trong UI. Không dùng toast làm cơ chế thực thi duy nhất.
- Hết giờ: `COMPLETED`, đóng segment, toast hoàn thành, xoá anchor, phát `guard-event` `completed`.

## 4. Quyền, cài đặt, giới hạn OS

| Mục | Ghi chú |
|---|---|
| Quyền chạy | Không cần admin cho luồng chính |
| Toast | Qua `tauri-plugin-notification`; Windows toast có thể cần AppUserModelID/shortcut khi đóng gói — kiểm tra trên máy thật; Focus Assist có thể chặn hiển thị |
| Tray / autostart | **Chưa làm** (không có tray icon, ẩn xuống tray hay autostart) |
| Single instance | **Chưa làm** (chưa có plugin single-instance; mở hai bản sẽ chạy hai tiến trình cùng ghi một DB — SQLite WAL + `busy_timeout = 3000` giảm lỗi khoá nhưng không được khuyến nghị) |
| WebView2 | Có sẵn trên Windows 11; nếu thiếu, installer cần hướng dẫn cài |
| Phân phối | Chưa có bundle/cài đặt/code signing (`bundle.active = false`) |
| Tiến trình elevated / UIPI | Không đọc được tên/không minimize được cửa sổ chạy quyền cao hơn (Task Manager, app admin) nếu agent không elevated. `foreground_window()` trả `None` hoặc minimize thất bại im lặng — không crash |
| UAC secure desktop, màn hình khóa | Không can thiệp; coi là thời gian không quan sát được (`None`) |
| Game fullscreen exclusive | Có thể không nhận toast/không minimize được; giới hạn đã biết |
| Sleep / hibernate | Timer tính theo nguồn boot-time/monotonic (`GetTickCount64`); máy ngủ thì thời gian vẫn trôi theo monotonic/boot-time, tỉnh dậy xử lý theo deadline hiện tại. Không đánh thức máy |
| Kill app / Task Manager | Người dùng có thể tắt agent; không phòng chống được — thiết kế cho tự kỷ luật; lần mở sau ghi `SESSION_INTERRUPTED` và khôi phục |
| Đổi giờ hệ thống | Không ảnh hưởng timer (chỉ monotonic); báo cáo dùng UTC đã lưu; recovery khác boot dùng wall deadline nên có thể lệch nếu đổi giờ lúc máy tắt |

## 5. Khôi phục sau crash/restart (desktop — đã triển khai)

- Khi khởi động (`lib.rs` setup), sau khi mở DB và xác định `device_id`: tìm phiên active **local** (`sessions.state IN ('RUNNING','GRACE','PENALIZED') AND authority_device_id = device_id AND platform = 'windows'`, mới nhất). Projection phiên Android nhận qua LAN không bị coi là phiên local.
- Anchor khôi phục: `app_config` key `active_anchor` = `{ session_id, mono_ms, remaining_ms, boot_utc_offset_ms, saved_at_utc_ms }`; ghi khi bắt đầu phiên (`commands.rs`), mỗi ≤ 5 giây và mỗi lần đổi pha (`runner.rs`), xoá (`"null"`) khi hoàn thành/kết thúc sớm.
- `app_state::recovery_remaining_ms`:
  - Cùng lần boot (anchor đúng `session_id` và `|saved_boot_offset - (now_wall - now_mono)| ≤ 30_000 ms`): `remaining = saved_remaining_ms - max(0, now_mono - saved_mono_ms)`.
  - Khác boot/không có anchor: `remaining = max(0, deadline_at_utc_ms - now_wall)` (chỉ là ước lượng wall clock).
- Luôn append `SESSION_INTERRUPTED` (local, không LAN) với `recovered_phase`, `remaining_ms_at_recovery`, `kind` (`PROCESS_RESTART` hoặc `REBOOT_OR_ANCHOR_MISSING`), rồi:
  - `remaining == 0`: `complete_session` (`COMPLETED`, `DEADLINE`) + xoá anchor.
  - `remaining > 0`: `Engine::resume_phase(policy, phase, remaining, now_mono)` — episode/`compliant_since` dở dang không khôi phục; `guard_on = (phase == PENALIZED)`; mở segment mới từ thời điểm khởi động lại; lưu anchor mới.
- **Không tự phạt**; strict mode chưa có. Đoạn thời gian app không chạy không có segment nên không được tính vào `focus_rate`.
- Unit test cho `recovery_remaining_ms` nằm trong `src/app_state.rs` (`#[cfg(test)] mod tests`: cùng boot, khác boot, thiếu anchor/quá hạn/anchor phiên khác).
- *(Chưa làm)*: thông báo UI nổi bật khi phiên được khôi phục/xảy ra interrupted; hiện chỉ append event và tiếp tục phiên (UI hiển thị trạng thái phiên đang chạy).

## 6. Kiểm thử thủ công (người dùng chạy trên PC riêng)

Các bước ghi trong `09-testing-and-verification.md`; tóm tắt:

- Chọn allowlist gồm Notepad/VS Code; mở app khác (ví dụ trình duyệt) → sau 10 s có cảnh báo, sau 30 s bị minimize + trừ 5 điểm.
- Quay lại app hợp lệ trong grace → không có violation. Ở `PENALIZED`, quay lại app hợp lệ 5 s → guard tắt; xao nhãng lại → bị phạt tiếp episode mới.
- Kết thúc sớm: huỷ hộp thoại không đổi gì; xác nhận → `ABANDONED`, trừ điểm abandon.
- Đổi giờ hệ thống khi phiên chạy → thời gian còn lại không nhảy.
- Kill tiến trình rồi mở lại → khôi phục đúng trạng thái/remaining (cùng boot) hoặc ghi `SESSION_INTERRUPTED` + tiếp tục/COMPLETED nếu quá hạn; không tự trừ điểm.
- Xem báo cáo 7/30 ngày khớp với dữ liệu seed (chạy `cargo test` để kiểm tra fixture).
- LAN: mở tab Cài đặt & LAN lấy mã 6 số; `curl http://127.0.0.1:47820/v1/time`; ghép đôi từ Android rồi chạy phiên điện thoại → báo cáo desktop thấy dữ liệu Android.
