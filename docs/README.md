# Tài liệu Local Focus Guard

> **Trạng thái (12/2026):** MVP đã viết mã nguồn (shared contract, desktop Tauri v2 + Rust + Vanilla TS, Android Kotlin + Compose, LAN hub + push client cơ bản). **Toàn bộ chưa chạy build/test.** Các tài liệu dưới đây đã được cập nhật để đánh dấu rõ phần đã có trong mã so với phần chỉ là thiết kế (cloud, strict mode, join/follower, mDNS, tray/autostart, exact alarm...). Xem thêm `../desktop/README.md`, `../mobile/README.md`, `../shared-schema/README.md`.

Thư mục này là nguồn mô tả hành vi và contract của dự án. Thứ tự đọc đề xuất:

1. [`01-product-overview.md`](01-product-overview.md) — sản phẩm, phạm vi, thuật ngữ, mặc định.
2. [`02-architecture.md`](02-architecture.md) — kiến trúc tổng thể và cấu trúc thư mục thực tế.
3. [`03-state-machine.md`](03-state-machine.md) — state machine và các hiệu ứng bắt buộc.
4. [`04-data-model.md`](04-data-model.md) — JSON contract và SQLite DDL cốt lõi.
5. [`05-sync-protocol.md`](05-sync-protocol.md) — đồng bộ phiên đang chạy, đồng hồ, LAN/cloud, retry.
6. [`06-penalty-and-reporting.md`](06-penalty-and-reporting.md) — công thức phạt và báo cáo.
7. [`07-windows-agent.md`](07-windows-agent.md) — chi tiết nền tảng Windows.
8. [`08-android-client.md`](08-android-client.md) — chi tiết nền tảng Android.
9. [`09-testing-and-verification.md`](09-testing-and-verification.md) — test vector, test local, cách chạy trên PC riêng.
10. [`10-roadmap-and-open-decisions.md`](10-roadmap-and-open-decisions.md) — lộ trình và điểm cần chốt.

## Quy ước tài liệu

- Ngôn ngữ: tiếng Việt; tên định danh, trạng thái, field JSON giữ tiếng Anh.
- Thời lượng lưu trong DB/JSON: **mili-giây (`*_ms`)**; thời lượng cấu hình cho người dùng: giây/phút.
- Thời điểm: UTC mili-giây (`*_utc_ms`), trừ khi ghi rõ là monotonic.
- Trạng thái viết hoa: `IDLE`, `RUNNING`, `GRACE`, `PENALIZED`, `ABANDONED`, `COMPLETED`.
- Khi tài liệu và code lệch nhau: coi tài liệu là spec, sửa code hoặc cập nhật tài liệu trong cùng thay đổi. Quy tắc vận hành (đặc biệt lệnh cấm build/test) nằm ở [`../AGENTS.md`](../AGENTS.md).
