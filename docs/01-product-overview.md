# 01 — Tổng quan sản phẩm

> **Trạng thái (12/2026):** MVP đã viết mã nguồn cho shared contract, desktop (Tauri v2 + Rust + Vanilla TS), Android (Kotlin + Compose) và LAN sync cơ bản (pair + push + active snapshot). **Chưa chạy build/test.** Cloud, strict mode, mDNS/join/follower chưa làm — xem `docs/10-roadmap-and-open-decisions.md`.

## 1. Bài toán

Người dùng muốn một công cụ tự kỷ luật khi học/làm việc: đặt mục tiêu trong một khoảng thời gian, bị cảnh báo và trừ điểm khi xao nhãng, và nhìn lại dữ liệu vài tuần gần đây để biết mình mất tập trung vì đâu.

Local Focus Guard chạy **local-first**: mọi tính năng cốt lõi hoạt động không cần tài khoản hay server. Đồng bộ LAN giữa PC và điện thoại là tiện ích; cloud chỉ là tùy chọn.

## 2. Mục tiêu sản phẩm

- Một phiên tập trung có cấu hình: `task`, `duration_minutes`, `grace_period_seconds` (mặc định 30), `penalty_points` (mặc định 5).
- Phát hiện hoạt động xao nhãng trên cả Windows và Android khi phiên đang chạy.
- Cảnh báo ở **giây thứ 10** kể từ khi bắt đầu xao nhãng; hết thời gian ân hạn thì ghi vi phạm, trừ điểm, và kéo người dùng về trạng thái tập trung (minimize cửa sổ / overlay Guard / toast / âm thanh).
- Kết thúc sớm phải xác nhận rõ ràng: phiên chuyển `ABANDONED` và bị trừ điểm kỷ luật.
- Báo cáo 7 ngày / 30 ngày:
  - tỉ lệ tập trung thực tế (%),
  - tổng điểm phạt,
  - top thủ phạm xao nhãng,
  - tách riêng Desktop, Android và tổng hợp chung.
- Đồng bộ trạng thái phiên đang chạy giữa PC và điện thoại mà không bị lệch giờ.
- Giao diện tối giản, dark mode (`#050505` hoặc tông trầm), ưu tiên icon vector, nhẹ máy (máy đích: Windows 11, 8 GB RAM, Intel HD 610; điện thoại Android tầm trung).

## 3. Ngoài phạm vi (non-goals)

- Không phải công cụ chống gian lận tuyệt đối: người dùng có thể tắt AccessibilityService, force-stop app, gỡ app, dùng máy khác. Đây là công cụ tự giác + trách nhiệm giải trình.
- Không keylog, không đọc nội dung màn hình, không đọc mật khẩu. Android chỉ xem package foreground; Windows chỉ xem tiến trình + tiêu đề cửa sổ.
- Không quản lý thiết bị kiểu MDM/Device Owner, không chặn gỡ cài đặt.
- Không iOS, macOS, Linux trong phạm vi hiện tại.
- Không bắt buộc tài khoản/cloud; không đồng bộ file, không backup đám mây mặc định.
- Không có mục tiêu social/gamification/phòng nhóm.

## 4. Stack đã chốt

| Phần | Lựa chọn | Lý do |
|---|---|---|
| Desktop | Tauri v2 + Rust; UI Vanilla TypeScript + Vite | Nhẹ, không framework UI nặng; Rust làm engine/DB/Win32/sync |
| Mobile | Kotlin + Jetpack Compose | Enforcement nằm ở foreground service/AccessibilityService native; tránh thêm runtime Flutter và bridge cho phần cốt lõi |
| Nếu cần Flutter | Flutter chỉ làm UI, Kotlin vẫn sở hữu engine/DB/service | Không đưa timer/enforcement vào Dart isolate |
| Shared | `shared-schema/`: JSON Schema, DDL SQLite, test vectors, fixtures | Một nguồn sự thật cho hai nền tảng |
| Sync | LAN hub trên desktop (HTTP cổng `47820` + mã ghép đôi; MVP nhập IP thủ công, **chưa có mDNS**); cloud Supabase/REST tùy chọn (chưa làm) | Offline-first, test local được không cần deploy |
| UI | Dark `#050505`, surface `#0D0D0F`, viền `#1C1C21`, chữ `#E8E8EA`, accent xanh `#7CFFB2`, cảnh báo `#FFB86B`, phạt `#FF5C5C` | Tiết kiệm pin/OLED, tương phản đủ |

Logic state machine được viết ở cả Rust và Kotlin vì phần này nhỏ; hai bản phải vượt qua cùng bộ test vector. Nếu sau này phát sinh lệch hành vi, xem xét chia sẻ core qua FFI — chưa làm ở MVP.

## 5. Mặc định cấu hình

| Tham số | Mặc định | Ghi chú |
|---|---|---|
| `grace_period_seconds` | 30 | Cho phép 0–300; cấu hình mỗi phiên |
| `penalty_points` | 5 | Cho phép 1–10000; điểm trừ cho mỗi episode xao nhãng khi hết ân hạn |
| Cảnh báo | giây thứ 10 | `warning_at_ms = min(10_000, grace_period_ms)`; cố định 10 s ở MVP |
| `clean_return_ms` | 5000 | Phải hợp lệ liên tục 5 giây mới coi là quay lại tập trung; cố định ở MVP |
| `abandon_penalty_points` | 20 | Cho phép 1–10000; điểm trừ khi kết thúc sớm, hiển thị trong hộp thoại xác nhận |
| `duration_minutes` | 25 | Cho phép 1–480 phút (validate ở Policy) |
| `allowed_targets` | [] | Danh sách app/package được phép trong phiên; xem quy tắc bên dưới |

Quy tắc xác định xao nhãng: trong phiên, foreground app không nằm trong `allowed_targets` (và không thuộc danh sách hệ thống bị bỏ qua) thì là xao nhãng. App Guard, màn hình khóa, trình gõ bàn phím và hộp thoại hệ thống ngắn hạn được bỏ qua. Người dùng chọn app cần dùng khi bắt đầu phiên (trên desktop: tiến trình; trên Android: package). Chi tiết ở tài liệu nền tảng.

## 6. Thuật ngữ

| Thuật ngữ | Ý nghĩa |
|---|---|
| Session / phiên | Một khoảng thời gian tập trung có mục tiêu, đồng hồ đếm ngược và chính sách phạt |
| Episode xao nhãng | Chuỗi liên tục từ lúc foreground app vi phạm tới khi quay lại hợp lệ |
| Grace | Thời gian ân hạn trước khi ghi vi phạm |
| Violation | Bản ghi một vi phạm (xao nhãng, bỏ phiên, process death nếu bật strict) |
| Penalty ledger | Sổ bút toán điểm phạt, append-only, mỗi violation tối đa một bút toán |
| Authority | Thiết bị giữ đồng hồ chuẩn của phiên đang chạy |
| Follower | Thiết bị join phiên đang chạy, hiển thị/giám sát theo snapshot của authority |
| Focus segment | Đoạn thời gian liên tục ở một pha (`RUNNING`/`GRACE`/`PENALIZED`), dùng để tính tỉ lệ tập trung |
| Device-time | Thời gian đo theo từng thiết bị; tổng hợp báo cáo là tổng device-time, không phải wall-clock |

## 7. Nguyên tắc UX

- Trước khi cấp quyền Android: màn hình onboarding giải thích rõ từng quyền, trạng thái hiện tại, nút mở cài đặt, và điều gì xảy ra nếu bỏ qua. Không crash, không vòng lặp mở cài đặt.
- Bắt đầu phiên: một màn hình ngắn gọn — chọn mục tiêu, thời lượng, app được phép, xem trước mức phạt.
- Kết thúc sớm: hộp thoại xác nhận nêu rõ “sẽ đánh dấu ABANDONED và trừ X điểm”; mặc định nút huỷ.
- Khi bị phạt: toast/âm thanh + overlay/minimize; thông báo ngắn gọn, không mắng mỏ, không rung lắc màn hình.
- Báo cáo: mặc định 7 ngày; chuyển 30 ngày; luôn hiển thị khoảng thời gian và chú thích đơn vị (điểm, %, phút).
