# 03 — State machine và vòng đời phiên

## 1. Trạng thái

| Trạng thái | Ý nghĩa | Có đếm giờ? | Guard bật? |
|---|---|---|---|
| `IDLE` | Không có phiên đang chạy | Không | Không |
| `RUNNING` | Đang trong phiên, foreground hợp lệ | Có | Không |
| `GRACE` | Đã phát hiện xao nhãng, đang trong thời gian ân hạn | Có | Chưa (chỉ cảnh báo) |
| `PENALIZED` | Đã hết ân hạn: đã ghi vi phạm, trừ điểm | Có | Có |
| `ABANDONED` | Kết thúc sớm có xác nhận | Không | Không |
| `COMPLETED` | Hết giờ | Không | Không |

`IDLE` chỉ tồn tại trong bộ nhớ/engine trước khi có phiên; bảng `sessions` chỉ lưu các trạng thái từ `RUNNING` trở đi (phiên đã bắt đầu).

## 2. Chính sách (Policy)

```text
duration_ms              > 0            # thời lượng phiên; request: duration_minutes 1..=480
grace_period_ms          0..300000      # mặc định 30000; request: grace_period_seconds 0..=300
warning_at_ms            10000          # cảnh báo ở giây thứ 10
penalty_points           1..=10000      # mặc định 5
clean_return_ms          5000           # thời gian hợp lệ liên tục để thoát PENALIZED (MVP cố định)
abandon_penalty_points   1..=10000      # mặc định 20
allowed_targets          list<string>   # process name (Windows) / package (Android), lowercase, trim, sort + dedup
```

- Thời điểm cảnh báo thực tế: `warn_at = min(warning_at_ms, grace_period_ms)`.
- Nếu `grace_period_ms == 0`: vi phạm được ghi ngay trong cùng tick khi phát hiện xao nhãng (`RUNNING → PENALIZED`, `distraction_ms = 0`, effects `[GuardOn, Violation:<points>]` — ví dụ `["GuardOn", "Violation:5"]`, không qua `GRACE`).
- Nếu `grace_period_ms < 10s`: khi vào `GRACE` engine đánh dấu đã cảnh báo và trả `Warn` ngay trong tick đó (`grace_left_ms = grace_period_ms`); hết grace vẫn ghi vi phạm.
- `duration_ms = duration_minutes * 60_000`. `Policy.validate()` (Rust/Kotlin) kiểm tra các biên trên; `warning_at_ms`/`clean_return_ms` hiện lấy mặc định, chưa mở cấu hình từ UI.

## 3. Bảng chuyển trạng thái

| Từ | Sự kiện/Điều kiện | Sang | Hiệu ứng |
|---|---|---|---|
| `IDLE` | `start_session(policy)` | `RUNNING` | Tạo session, ghi `SESSION_STARTED`, mở segment `RUNNING`, bật ticker |
| `RUNNING` | Phát hiện foreground không hợp lệ | `GRACE` | Tạo episode (`started_mono_ms`, app), `warned = false`; đóng segment RUNNING, mở segment GRACE |
| `RUNNING` | Hết giờ (`now_mono >= deadline_mono`) | `COMPLETED` | Ghi `SESSION_COMPLETED`, đóng segment, guard off |
| `RUNNING` | Kết thúc sớm + xác nhận | `ABANDONED` | Ghi `SESSION_ABANDONED`, bút toán điểm abandon, guard off |
| `GRACE` | Foreground hợp lệ trở lại | `RUNNING` | Huỷ episode, không phạt; đóng segment GRACE, mở segment RUNNING |
| `GRACE` | Đã xao nhãng ≥ `warn_at` và chưa cảnh báo | `GRACE` | `Effect::Warn` một lần; đánh dấu `warned = true` |
| `GRACE` | `elapsed >= grace_period_ms` | `PENALIZED` | Ghi **một** violation + penalty; `GuardOn` + minimize/overlay + âm thanh; reset `compliant_since = null`; đóng GRACE, mở PENALIZED |
| `GRACE` | Hết giờ | `COMPLETED` | Hoàn thành phiên; không tạo vi phạm mới tại nhịp đó |
| `GRACE` | Kết thúc sớm + xác nhận | `ABANDONED` | Ghi abandon; episode hiện tại không tạo thêm violation |
| `PENALIZED` | Foreground vẫn xao nhãng | `PENALIZED` | Đóng băng `compliant_since = null`; phát `Minimize` (debounce ở runner); guard vẫn bật |
| `PENALIZED` | Foreground hợp lệ lần đầu | `PENALIZED` | Ghi nhận `compliant_since = now_mono_ms` |
| `PENALIZED` | Hợp lệ liên tục ≥ `clean_return_ms` | `RUNNING` | Guard off; kết thúc episode; đóng PENALIZED, mở RUNNING; episode mới có thể bị phạt tiếp |
| `PENALIZED` | Hết giờ | `COMPLETED` | Ghi completed; guard off |
| `PENALIZED` | Kết thúc sớm + xác nhận | `ABANDONED` | Ghi abandon; guard off |
| `ABANDONED`/`COMPLETED` | — | (kết thúc) | Không tự quay lại; phiên mới bắt đầu từ `IDLE`/tạo session mới |

Ghi chú: ở `GRACE`, nếu người dùng chuyển sang một app xao nhãng khác, episode vẫn tiếp diễn; `app` ghi nhận là app xao nhãng hiện tại/last offender tại thời điểm phạt (đề xuất lấy app gần nhất để báo cáo top thủ phạm có ý nghĩa).

## 4. Hiệu ứng (Effect)

```text
Warn { session_id, offending, grace_left_ms }
Violation { session_id, offending, distraction_ms, points, source_key }
Guard { on: bool }
Minimize { app_id, window_ref }        # desktop; Android dùng Guard
Completed { session_id }
Abandoned { session_id, points, source_key }
```

- Thứ tự effect trong một tick: `GRACE → PENALIZED` có thể gồm `Warn` (nếu chưa cảnh báo) rồi `GuardOn`, `Violation:<points>`; `RUNNING → PENALIZED` (grace = 0) gồm `GuardOn`, `Violation:<points>`; `RUNNING → GRACE` khi `grace < warning_at_ms` gồm `Warn` ngay trong tick đó; hết giờ gồm `GuardOff`, `Completed`.
- `Minimize { app_id }`: engine phát mỗi tick khi `PENALIZED` và vẫn xao nhãng; runner quyết định throttle (desktop 1 giây/app; Android: overlay nếu có quyền, nếu không thì Accessibility `GLOBAL_ACTION_HOME` throttle 2,5 giây).
- `Violation` xuất hiện đúng một lần cho mỗi episode khi `GRACE → PENALIZED`.
- `distraction_ms = now_mono_ms - episode.started_mono_ms` (thời gian trong episode, gồm cả grace).
- `source_key = "violation:" + violation_id` (sinh UUIDv7 khi vào `PENALIZED`). Unique trong `penalty_ledger`.
- `Abandoned`: `source_key = "abandon:" + session_id`; mỗi phiên tối đa một bút toán abandon.
- Runner phải thực hiện **ghi DB trước**, rồi mới thực thi `GuardOn`/âm thanh/minimize cho `Violation`, để không mất phạt nếu tiến trình chết ngay sau đó.
- Thứ tự hiển thị khi hết grace: ghi DB → âm thanh + toast/notification → guard on / minimize.

## 5. Pseudocode tick

```text
function tick(state, now_mono, offending?):
  if state.phase in {IDLE, ABANDONED, COMPLETED}: return []

  if now_mono >= state.deadline_mono:
     close_segment(state)
     state.phase = COMPLETED
     episode = null
     return [Guard(false), Completed(session_id)]

  case state.phase of
    RUNNING:
      if offending != null:
         open_segment(GRACE, start_at = wall_now)
         state.phase = GRACE
         state.phase_started_mono = now_mono
         episode = { started_mono: now_mono, app: offending, warned: false }
      return []

    GRACE:
      if offending == null:
         close_segment(GRACE); open_segment(RUNNING, start_at = wall_now)
         state.phase = RUNNING; episode = null
         return []
      episode.app = offending
      elapsed = now_mono - state.phase_started_mono
      effects = []
      if !episode.warned and elapsed >= min(warning_at_ms, grace_period_ms):
         episode.warned = true
         effects += Warn(grace_left_ms = max(0, grace_period_ms - elapsed))
      if elapsed >= grace_period_ms:
         close_segment(GRACE); open_segment(PENALIZED, start_at = wall_now)
         state.phase = PENALIZED
         compliant_since = null
         effects += Guard(true)
         effects += Violation(distraction_ms = now_mono - episode.started_mono)
         # Episode được coi là đã chốt; giữ app gần nhất cho tới khi về RUNNING
      return effects

    PENALIZED:
      if offending != null:
         compliant_since = null
         return [Minimize(offending.app)]     # runner debounce
      else:
         if compliant_since == null: compliant_since = now_mono
         if now_mono - compliant_since >= clean_return_ms:
            close_segment(PENALIZED); open_segment(RUNNING, start_at = wall_now)
            state.phase = RUNNING; episode = null
            return [Guard(false)]
         return []

function abandon(state, now_mono, confirmed):
  if !confirmed or state.phase not in {RUNNING, GRACE, PENALIZED}: return []
  close_segment(state)
  state.phase = ABANDONED; episode = null
  return [Guard(false), Abandoned(points = abandon_penalty_points)]
```

`wall_now` ở đây là mốc UTC ghi nhận cho segment; việc đếm thời gian vẫn dùng `now_mono`.

## 6. Trường hợp biên

| Tình huống | Hành vi |
|---|---|
| Xao nhãng < 10 s rồi quay lại | Không cảnh báo, không phạt; về `RUNNING` |
| Xao nhãng từ 10 s đến < grace rồi quay lại | Đã cảnh báo một lần, không phạt; episode kết thúc |
| Hết grace đúng lúc hết giờ | Ưu tiên `COMPLETED`, không tạo violation mới trong nhịp đó |
| Alt-tab qua nhiều app xao nhãng | Một episode; ghi app xao nhãng gần nhất khi phạt |
| Quay lại app hợp lệ < 5 s rồi lại xao nhãng | Ở `PENALIZED`, reset `compliant_since`; không phạt lặp cho tới khi hợp lệ đủ 5 s |
| Người dùng bấm kết thúc sớm rồi huỷ xác nhận | Không đổi trạng thái, không trừ điểm |
| App bị kill giữa phiên (OS/OEM hoặc force-stop) | Khi khởi động lại: đọc phiên active local trong DB + anchor `active_anchor` (trong `app_config`: `session_id`, `mono_ms`, `remaining_ms`, `boot_utc_offset_ms`, `saved_at_utc_ms`; được lưu khi bắt đầu, mỗi ≤ 5 giây, và mỗi lần đổi pha; xoá khi COMPLETED/ABANDONED). Nếu cùng lần boot (lệch `boot_utc_offset_ms` ≤ 30 giây) thì `remaining = saved_remaining_ms - (now_mono - saved_mono_ms)`; nếu khác boot/thiếu anchor thì ước lượng `deadline_at_utc_ms - now_wall` (chỉ là ước lượng wall clock). Luôn append `SESSION_INTERRUPTED` (`recovered_phase`, `remaining_ms_at_recovery`, `kind = PROCESS_RESTART | REBOOT_OR_ANCHOR_MISSING`) rồi: quá deadline → `COMPLETED` + xoá anchor; còn hạn → khôi phục đúng phase đã lưu bằng `Engine.resume_phase` (episode dở dang/`compliant_since` **không** khôi phục; guard bật nếu phase là `PENALIZED`), mở segment mới từ thời điểm khôi phục. **Không tự phạt**; strict mode chưa có. Đoạn thời gian app không chạy không có segment nên không được tính vào `focus_rate`. Riêng desktop chỉ coi phiên có `authority_device_id = device_id` và `platform = 'windows'` là phiên local để khôi phục (bỏ qua projection phiên Android nhận qua LAN hub). |
| Đồng hồ wall bị đổi giờ | Không ảnh hưởng đếm giờ (monotonic); báo cáo vẫn dùng UTC đã lưu |
| Máy sleep / khóa màn hình | Timer tiếp tục theo monotonic/boot-time; không tự phạt chỉ vì khóa máy/sleep; việc phát hiện xao nhãng xảy ra khi có foreground hợp lệ để kiểm tra (xem tài liệu 07/08) |

## 7. Ghi nhận segment

- Mỗi lần đổi pha trong `{RUNNING, GRACE, PENALIZED}`: đóng segment hiện tại (`ended_at_utc_ms = wall_now`) và mở segment mới (`started_at_utc_ms = wall_now`).
- Khi phiên kết thúc (`COMPLETED`/`ABANDONED`) hoặc trước khi ghi event kết thúc: đóng segment cuối.
- Segment chỉ dùng cho báo cáo tỉ lệ tập trung; nguồn chuẩn để audit vẫn là `session_events`.
- Đồng bộ segment dưới dạng event `FOCUS_SEGMENT_RECORDED` (append-only, idempotent theo `event_id`). Android xếp event segment vào outbox LAN (`enqueueLan = true`) khi đóng segment; desktop (hub) không đẩy segment local vào outbox LAN ở MVP (`enqueue_lan = false`).
- Segment đang mở lúc tiến trình chết không được ghi nhận (không thể biết khoảng mất kết nối); sau khôi phục, segment mới bắt đầu từ thời điểm khôi phục.
- Khi kết thúc sớm: `abandon_session(confirmed = true)` đóng segment hiện tại (kiểm tra lỗi DB → hoàn tác engine nếu ghi thất bại) rồi mới ghi `ABANDONED` + ledger trong transaction.

## 8. Bất biến cần test

1. Mỗi episode → tối đa một `Violation`/`penalty_ledger` entry.
2. Mỗi phiên → tối đa một bút toán abandon.
3. `PENALIZED` không thể về `RUNNING` trước `clean_return_ms`.
4. Thời gian còn lại không phụ thuộc wall clock; đổi wall clock không đổi kết quả tick với cùng monotonic.
5. `COMPLETED` và `ABANDONED` là trạng thái cuối; không có effect phạt nào sau đó.
6. Tổng thời lượng segment của một phiên ≈ thời lượng phiên đã chạy (sai số do tick ≤ 1 nhịp).
7. Hết giờ luôn thắng grace: `now_mono >= deadline` trả `[GuardOff, Completed]`, không có `Violation` trong cùng tick.

Bộ `shared-schema/test-vectors/state_machine_cases.json` hiện có 9 case (xem `docs/09-testing-and-verification.md` mục 3.1) phủ các bất biến 1–7 trừ ca "đổi wall clock" (engine không nhận wall clock nên bất biến 4 đúng theo thiết kế kiểu dữ liệu; test riêng qua fake clock/unit test nếu bổ sung sau).
