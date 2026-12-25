# 06 — Điểm phạt và báo cáo

## 1. Chính sách điểm phạt

| Sự kiện | Điểm | `source_key` | `reason` | `violation.kind` |
|---|---|---|---|---|
| Hết grace khi còn xao nhãng | `penalty_points` (mặc định 5) | `violation:<violation_id>` | `DISTRACTION` | `DISTRACTION` |
| Kết thúc sớm có xác nhận | `abandon_penalty_points` (mặc định 20) | `abandon:<session_id>` | `EARLY_ABANDON` | `ABANDON` |
| Process death / reboot (tùy chọn strict) | cấu hình | `death:<session_id>:<event_id>` | `PROCESS_DEATH` | `PROCESS_DEATH` |

Quy tắc:

- Mỗi episode xao nhãng tạo tối đa **một** violation + một bút toán ledger.
- Ghi điểm trong cùng transaction với `VIOLATION_RECORDED`; thực hiện trước khi hiện guard/âm thanh.
- Không sửa/xoá bút toán. Nếu sau này cần điều chỉnh, thêm bút toán âm có lý do (ngoài phạm vi MVP).
- Việc kết thúc sớm luôn cần xác nhận; nếu người dùng huỷ thì không có gì thay đổi.
- Mặc định **không tự phạt** process death/reboot vì Android OEM kill có thể xảy ra ngoài ý muốn; có setting “strict mode” phạt như abandon (xem tài liệu 10).
- Điểm phạt hiển thị trong hộp thoại xác nhận kết thúc sớm trước khi người dùng đồng ý.

## 2. Đoạn thời gian và tỉ lệ tập trung

Từ `focus_segments` của các phiên đã kết thúc trong cửa sổ báo cáo:

- `focus_ms` = tổng thời lượng segment pha `RUNNING`.
- `grace_ms` = tổng thời lượng segment pha `GRACE`.
- `penalized_ms` = tổng thời lượng segment pha `PENALIZED`.
- `active_ms = focus_ms + grace_ms + penalized_ms`.
- **Tỉ lệ tập trung thực tế** (`focus_rate`) = `focus_ms / active_ms` nếu `active_ms > 0`, ngược lại `null` (UI hiện `—`). Lưu dạng tỉ lệ `0..1` trong JSON, hiển thị phần trăm 1 chữ số thập phân.
- **Tỉ lệ hoàn thành phiên** (`completion_rate`) = `completed / (completed + abandoned)` (nếu mẫu > 0).
- Thời gian xao nhãng hiển thị thêm = `grace_ms + penalized_ms`.
- Vì đây là **device-time**, nếu một phiên chạy đồng thời trên PC và điện thoại thì tổng thời lượng là tổng của hai thiết bị; ghi chú rõ trong báo cáo “Tổng hợp = Desktop + Android (device-time)”.

`focus_rate` không tính thời gian phiên đã kết thúc trước đó; chỉ lấy các phiên có `ended_at_utc_ms` trong `[start_utc_ms, end_utc_ms)`; segment được kẹp theo cửa sổ. Điểm phạt lấy theo `penalty_ledger.occurred_at_utc_ms` trong cùng cửa sổ. Nếu một phiên kết thúc ngoài cửa sổ nhưng có bút toán trong cửa sổ, điểm vẫn được tính; các chỉ số có thể lệch nhau ở biên ngày một chút và điều này được chấp nhận (ghi rõ trong docs/test).

## 3. Cửa sổ báo cáo 7 ngày / 30 ngày

- UI tính `[start_utc_ms, end_utc_ms)` theo múi giờ local của người xem: `end = đầu ngày mai (local)`, `start = đầu ngày cách đây (days - 1) ngày` (ví dụ 7 ngày = hôm nay + 6 ngày trước).
- Với DST, luôn tính bằng thư viện ngày giờ của nền tảng tại thời điểm query; không tự cộng `days * 86_400_000`.
- Server/API chỉ nhận `start_utc_ms`, `end_utc_ms`; không nhận `tz_offset` cố định.
- Báo cáo gồm 3 khối: `desktop` (`platform = 'windows'`), `android` (`platform = 'android'`), `overall` (tổng hợp). Top offenders lấy top 10 mỗi khối.

## 4. Top thủ phạm xao nhãng

- Nguồn: `violations` có `kind = 'DISTRACTION'` và `penalized_at_utc_ms` trong cửa sổ, join với ledger để lấy điểm (hoặc dùng `violations.points` — bằng nhau theo thiết kế).
- Gom nhóm theo `(platform, app_id)`; bỏ qua violation có `app_id` rỗng/null. `app_label`: lấy giá trị không rỗng/null đầu tiên gặp được (nếu tất cả đều rỗng thì để `null`; khi so sánh sort coi như `app_id`).
- Trường mỗi dòng: `platform`, `app_id`, `app_label`, `count` (số vi phạm), `penalty_points` (= `SUM(points)` các violation DISTRACTION trong cửa sổ; nhất quán với ledger `reason = 'DISTRACTION'`), `distraction_ms`.
- **Sort (chốt, Rust và Kotlin giống nhau):** `penalty_points` giảm dần → `count` giảm dần → `distraction_ms` giảm dần → `key_label` tăng dần (`app_label` nếu không null/rỗng, ngược lại `app_id`) → `platform` tăng dần → `app_id` tăng dần (so sánh chuỗi byte/UTF-16 theo thứ tự từ điển của ngôn ngữ; dữ liệu `app_id`/`platform` đều ASCII lowercase). Lấy tối đa 10.
- Khối `overall` gom theo `(platform, app_id)` như `desktop`/`android` (không gộp hai nền tảng của cùng app), cộng tất cả rồi sort lại cùng comparator và lấy tối đa 10; UI overall hiển thị tên app kèm badge nền tảng.
- `completion_rate` mỗi khối = `completed / (completed + abandoned)` nếu mẫu > 0, ngược lại `null`.

## 5. Truy vấn SQL tham khảo

```sql
-- 1) Điểm phạt theo nền tảng trong cửa sổ [start, end)
SELECT platform, SUM(points) AS points
FROM penalty_ledger
WHERE occurred_at_utc_ms >= :start AND occurred_at_utc_ms < :end
GROUP BY platform;

-- 2) Tỉ lệ tập trung theo nền tảng, phiên kết thúc trong cửa sổ
--    (segment được kẹp vào cửa sổ để tránh tràn ngày)
WITH clipped AS (
  SELECT s.platform, f.phase,
         MAX(0, MIN(f.ended_at_utc_ms, :end) - MAX(f.started_at_utc_ms, :start)) AS ms
  FROM focus_segments f
  JOIN sessions s ON s.id = f.session_id
  WHERE s.ended_at_utc_ms >= :start AND s.ended_at_utc_ms < :end
    AND s.state IN ('COMPLETED', 'ABANDONED')
)
SELECT platform,
       SUM(CASE WHEN phase = 'RUNNING' THEN ms ELSE 0 END) AS focus_ms,
       SUM(CASE WHEN phase IN ('GRACE', 'PENALIZED') THEN ms ELSE 0 END) AS distracted_ms
FROM clipped
GROUP BY platform;

-- 3) Số phiên completed/abandoned theo nền tảng
--    platform của phiên được lưu ở sessions.platform (nền tảng của authority device)
SELECT platform, state, COUNT(*) AS sessions
FROM sessions
WHERE ended_at_utc_ms >= :start AND ended_at_utc_ms < :end
  AND state IN ('COMPLETED', 'ABANDONED')
GROUP BY platform, state;

-- 4) Top thủ phạm xao nhãng theo nền tảng (tham khảo; app thực tế gom + sort trong bộ nhớ)
SELECT platform, app_id, MAX(NULLIF(app_label, '')) AS app_label,
       COUNT(*) AS count, SUM(points) AS penalty_points, SUM(distraction_ms) AS distraction_ms
FROM violations
WHERE kind = 'DISTRACTION'
  AND COALESCE(app_id, '') <> ''
  AND penalized_at_utc_ms >= :start AND penalized_at_utc_ms < :end
GROUP BY platform, app_id
ORDER BY penalty_points DESC, count DESC, distraction_ms DESC,
         COALESCE(MAX(NULLIF(app_label, '')), app_id) ASC,
         platform ASC, app_id ASC
LIMIT 10;
```

Truy vấn nạp dữ liệu báo cáo thực tế (giống nhau giữa `desktop/src-tauri/src/db/report_store.rs` và `FocusRepository.reportInput` của Android):
- segments: `JOIN sessions` với `sessions.ended_at_utc_ms >= start AND < end AND sessions.state IN ('COMPLETED','ABANDONED')`; sau đó `buildSlice` kẹp từng segment vào `[start, end)`.
- ledger: `penalty_ledger` có `occurred_at_utc_ms` trong `[start, end)`.
- violations: `kind = 'DISTRACTION'` và `penalized_at_utc_ms` trong `[start, end)`.
- outcomes: `sessions.state IN ('COMPLETED','ABANDONED')` có `ended_at_utc_ms` trong `[start, end)`.
- Fixtures `expected_report_7d.json`/`expected_report_30d.json` ứng với `seed_demo.sql` với `start_utc_ms`/`end_utc_ms` tường minh; test vectors `report_cases.json` kiểm tra thêm ca kẹp cửa sổ và ca đầu vào rỗng (tỉ lệ `null`).

## 6. Thuật toán tổng hợp (dùng chung Rust/Kotlin)

```text
build_report(start_ms, end_ms, days):
  rows = load_ended_sessions(start_ms, end_ms)
  segments = load_segments_for(rows)          # đã kẹp cửa sổ khi cộng
  ledger = load_ledger(start_ms, end_ms)
  violations = load_distraction_violations(start_ms, end_ms)

  for platform in [windows, android]:
     slice = summarize(platform, segments, ledger, violations, rows)
  overall = merge_slices([desktop, android])   # cộng ms/điểm/số phiên; focus_rate tính lại từ tổng ms
  return Report(window={days,start_ms,end_ms}, desktop, android, overall)

summarize(platform):
  focus, grace, pen = sum segments by phase
  active = focus + grace + pen
  focus_rate = active > 0 ? focus / active : null
  completed, abandoned = count sessions by state
  points = sum ledger.points
  top = group violations by (platform, app_id) -> sort -> top 10

merge_slices(slices):
  focus/grace/pen/points/completed/abandoned = cộng
  focus_rate = tính lại từ tổng focus và active (không trung bình các tỉ lệ)
  top = gộp theo (platform, app_id), sort lại, top 10
```

- Làm tròn: giữ `f64` khi tính, chỉ làm tròn khi hiển thị (`focus_rate * 100`, 1 chữ số thập phân).
- Kỳ vọng hiệu năng: 30 ngày dữ liệu cá nhân thường vài chục phiên, vài trăm segment/violation — query index + gom trong bộ nhớ là đủ; không cần cache phức tạp ở MVP.
- Test vectors `shared-schema/test-vectors/report_cases.json`: đầu vào là các bản ghi mẫu + khoảng thời gian, đầu ra là JSON báo cáo kỳ vọng; cả Rust và Kotlin phải cho kết quả giống nhau (so sánh số với dung sai 1e-9 cho tỉ lệ, số nguyên tuyệt đối cho ms/điểm/count).
