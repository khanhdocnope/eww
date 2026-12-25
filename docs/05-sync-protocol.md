# 05 — Đồng bộ và chống lệch giờ

## 1. Mục tiêu

- PC và điện thoại có thể cùng theo dõi một phiên tập trung mà không lệch đồng hồ.
- Offline vẫn dùng đầy đủ; khi có mạng thì bù event qua outbox.
- Không cần deploy server để test: desktop chạy LAN hub nội bộ; Android có thể nối qua LAN hoặc `adb reverse`.
- Cloud (Supabase/REST) chỉ là đích đồng bộ thêm, không phải điều kiện hoạt động.

## 2. Vai trò

| Vai trò | Ai | Trách nhiệm |
|---|---|---|
| Authority | Thiết bị bắt đầu phiên (hoặc được takeover có xác nhận) | Giữ đồng hồ phiên, phát snapshot + heartbeat, tăng `revision`/`fencing_token` khi cần |
| Follower | Thiết bị join phiên đang chạy | Đếm theo `remaining_ms` + monotonic local; tự phát hiện xao nhãng của máy mình; ghi violation/segment events và sync |
| LAN Hub | Desktop app (HTTP server nhúng) | Xác thực thiết bị đã ghép đôi, lưu/nhận event, dedupe, trả snapshot hiện tại, phân giải xung đột |
| Cloud | Supabase/REST (tùy chọn) | Lưu event/snapshot theo user; RLS; nhận batch từ outbox |

Mỗi thiết bị vẫn giữ SQLite riêng. Hub không phải nguồn sự thật duy nhất; nó là điểm hội tụ khi online.

## 3. Quy tắc thời gian (bắt buộc)

1. **Đếm giờ chỉ bằng monotonic.** Authority tính `remaining_ms = max(0, deadline_mono - now_mono)`.
2. **Follower không tính bằng wall clock.** Khi nhận snapshot:
   `local_deadline_mono = received_mono_ms + remaining_ms`.
   Mỗi snapshot mới được phép tái neo lại theo remaining mới; không cộng/trừ theo `deadline_at_utc_ms`.
3. **Wall clock chỉ để hiển thị/báo cáo.** `started_at_utc_ms`, `occurred_at_utc_ms` lấy từ đồng hồ thiết bị; có thể lệch vài trăm ms đến vài giây giữa PC/điện thoại, không ảnh hưởng đếm giờ.
4. **Đo offset kiểu NTP (tham khảo):** client gửi `t0`; server trả `t1` (nhận) và `t2` (gửi); client ghi `t3`. Offset ước lượng `((t1 - t0) + (t2 - t3)) / 2`, RTT `= (t3 - t0) - (t2 - t1)`. Lưu `clock_offset_ms`, `clock_rtt_ms` trong `session_snapshots`/`sync_peers` để hiển thị; không dùng để bắn timer.
5. **Heartbeat:** authority phát snapshot mỗi 2 giây khi phiên chạy; `lease_expires_at_utc_ms = issued_at + 10_000`. Follower nhận snapshot hợp lệ thì cập nhật `remaining_ms` + mốc nhận.
6. **Mất lease:** follower vẫn tiếp tục đếm theo `local_deadline_mono` đã neo; UI hiện “đang chờ kết nối lại”. Không tự phạt, không tự kết thúc phiên vì mất mạng. Takeover authority chỉ khi người dùng xác nhận; khi đó `fencing_token += 1`, authority cũ khi online lại sẽ thấy token cao hơn và nhường.
7. **Khôi phục sau khi tiến trình chết (đã triển khai ở cả desktop & Android):**

   - Mỗi thiết bị lưu anchor `active_anchor` trong `app_config` (desktop) / bảng `app_config` (Android): `{ session_id, mono_ms, remaining_ms, boot_utc_offset_ms, saved_at_utc_ms }`; lưu khi bắt đầu phiên, mỗi ≤ 5 giây, và mỗi lần đổi pha; xoá (ghi `"null"`) khi `COMPLETED`/`ABANDONED`.
   - Cùng lần boot (anchor đúng `session_id` và `|saved_boot_offset - now_boot_offset| ≤ 30_000 ms`, với `boot_offset = wall_now - mono_now`): `remaining = saved_remaining_ms - max(0, now_mono - saved_mono_ms)`, kẹp `>= 0`.
   - Khác lần boot/không có anchor: chỉ còn cách ước lượng `remaining = max(0, deadline_at_utc_ms - now_wall)` (chấp nhận sai số nếu người dùng đổi giờ hệ thống khi máy tắt).
   - Luôn append `SESSION_INTERRUPTED` (local, không đẩy LAN) với `recovered_phase`, `remaining_ms_at_recovery`, `kind = PROCESS_RESTART | REBOOT_OR_ANCHOR_MISSING`; nếu `remaining == 0` → chốt `COMPLETED` + xoá anchor; ngược lại khôi phục đúng phase đã lưu bằng `Engine.resume_phase` (episode/`compliant_since` dở dang không khôi phục; guard bật nếu `PENALIZED`), mở segment mới từ thời điểm khôi phục.
   - **Không tự trừ điểm**; strict mode chưa có.
   - Desktop chỉ khôi phục phiên có `authority_device_id = device_id` và `platform = 'windows'`; projection phiên Android nhận qua LAN không bị desktop "tiếp quản".
   - Đoạn thời gian tiến trình chết không có segment nên không được tính vào báo cáo `focus_rate`.

## 4. Giao thức LAN

> **Trạng thái MVP:** phần *đã có* gồm `POST /v1/pair`, `GET /v1/session/active`, `POST /v1/sync/push`, `GET /v1/time`; Android có client ghép đôi + đẩy outbox. Các mục đánh dấu *(thiết kế — chưa làm)* mới chỉ nằm trong tài liệu.

### 4.1 Ghép đôi (đã có)

- Desktop hiển thị mã 6 chữ số (tab "Cài đặt & LAN"), hết hạn 120 giây (đồng hồ monotonic), **dùng một lần**: `consume_if_valid` thành công thì sinh mã mới ngay; mã hết hạn thì `GET /v1/pair` lỗi `400 INVALID_CODE`.
- Android gọi `POST /v1/pair` với `{ "code": "123456", "device": { "id", "name", "platform": "android" } }`. Hub yêu cầu `platform == "android"` và `id`/`name` không rỗng, nếu không trả `400 VALIDATION_ERROR`.
- Hub trả `{ "schema_version": 1, "device_token", "hub_device_id", "hub_name", "server_time_utc_ms" }`; token dùng trong header `Authorization: Bearer <token>` cho các request sau. Hub lưu thiết bị vào bảng `devices` (`INSERT OR IGNORE`) để `ingest_remote_event` chấp nhận event của thiết bị này.
- **MVP:** token chỉ nằm trong bộ nhớ desktop (mất khi khởi động lại; chưa có thu hồi trong UI); Android lưu `{ baseUrl, token, hubDeviceId, hubName }` trong SharedPreferences `focus_guard_lan` (riêng tư trong app). Khi hub trả `401`, Android chỉ backoff và giữ cấu hình; người dùng bấm "Ngắt ghép đôi" rồi ghép đôi lại.
- **MVP:** chưa có mDNS `_focusguard._tcp.local`/NsdManager; người dùng nhập thủ công địa chỉ hub (ví dụ `192.168.1.10:47820`, hoặc `127.0.0.1:47820` khi dùng `adb reverse`, `10.0.2.2:47820` cho emulator). `LanPrefs.normalizeBaseUrl` tự thêm `http://` và cổng `47820` nếu thiếu.

### 4.2 Endpoint

| Method + path | Mục đích | Trạng thái |
|---|---|---|
| `POST /v1/pair` | Ghép đôi, lấy token | **Đã có** |
| `GET /v1/session/active` | Trả snapshot phiên desktop đang chạy (`SESSION_SNAPSHOT` có `remaining_ms`, `lease_expires_at_utc_ms = now + 10s`, `clock` = 0) hoặc `204` nếu không có; cần Bearer token | **Đã có** (Android chưa dùng để join) |
| `POST /v1/sync/push` | Nhận batch event từ client; trả `{ schema_version, batch_id, accepted: [event_id], duplicates: [event_id], rejected: [{ event_id, code }], server_time_utc_ms }` | **Đã có** |
| `GET /v1/time` | Trả `server_time_utc_ms` + `server_mono_ms` (tham khảo) | **Đã có** |
| `GET /v1/sync/pull?since=<cursor>` | Lấy event mới hơn cursor | Thiết kế — chưa làm |
| `POST /v1/sessions/{id}/join` | Follower xin join, nhận snapshot | Thiết kế — chưa làm |
| `POST /v1/sessions/{id}/heartbeat` | Follower gửi trạng thái; `409` nếu token/revision cũ | Thiết kế — chưa làm |
| `POST /v1/sessions/{id}/leave` | Follower rời phiên | Thiết kế — chưa làm |

Quy ước: response thành công có `schema_version`; lỗi dùng `{ "error": { "code", "message" } }` với mã đang dùng: `INVALID_CODE`, `VALIDATION_ERROR`, `UNAUTHORIZED`. Hub bind `0.0.0.0:47820`; request đồng bộ đầu vào/ra dùng `Content-Type: application/json`.

### 4.3 Luồng join (thiết kế — chưa triển khai)

1. Android gọi `GET /v1/session/active`. Có phiên → hiển thị “Có phiên đang chạy trên <tên PC>: <task>, còn <mm:ss>. Tham gia?”.
2. Người dùng chọn tham gia → `POST /v1/sessions/{id}/join` → nhận snapshot.
3. Android lưu snapshot, tính `local_deadline_mono = received_mono + remaining_ms`, bật guard cho phiên ở chế độ follower.
4. Follower ghi event vi phạm/segment của chính nó vào outbox và push lên hub; hub lưu để báo cáo tổng hợp thấy.
5. Heartbeat: follower gọi định kỳ hoặc nhận snapshot mới từ hub kèm `remaining_ms`; nếu snapshot quá lease, hiển thị trạng thái chờ.

### 4.4 Xung đột (thiết kế — mới làm được dedupe)

| Tình huống | Xử lý | MVP |
|---|---|---|
| Hai event cùng `event_id` | Bỏ bản trùng (idempotent), trả vào `duplicates` | **Đã có** (`INSERT OR IGNORE` + `event_id` UNIQUE) |
| Cùng `source_key` bút toán điểm | `UNIQUE` chặn; bản đến sau bị bỏ qua | **Đã có** (hub dùng `INSERT OR IGNORE` cho ledger/violation) |
| Hai máy cùng bắt đầu phiên khi offline | Hub nhận cả hai event; trả `409 SESSION_CONFLICT` kèm snapshot; người dùng chọn join/bỏ một phiên; không tự xoá dữ liệu | Chưa có — hub hiện chấp nhận nhiều phiên trong projection `sessions`, mỗi phiên theo `authority_device_id` |
| Cấu hình khác nhau | LWW theo `revision` | Chưa có |
| Hai authority cùng tồn tại | Token thấp hơn bị từ chối; takeover phải tăng token + xác nhận người dùng | Chưa có; `fencing_token` hiện chỉ là metadata (`1`) |

## 5. Outbox và retry

- Mỗi event cần gửi có hàng trong `sync_outbox` cho `target = 'lan'` và/hoặc `'cloud'`. **MVP:** chỉ ghi `target = 'lan'`; `FOCUS_SEGMENT_RECORDED` trên Android được đưa vào outbox (desktop không đẩy segment local), `SESSION_INTERRUPTED` không đưa vào outbox.
- Trạng thái: `delivered_at_utc_ms IS NULL` là chưa gửi. Android chọn tối đa **50 event** mỗi batch theo `next_attempt_at_utc_ms <= now` (ưu tiên `occurred_at_utc_ms`, `seq`), gửi `POST /v1/sync/push` với envelope `EVENT_BATCH` (`schema_version`, `batch_id`, `sender_device_id`, `sent_at_utc_ms`, `events`).
- Khi hub trả `accepted` hoặc `duplicates`: `markOutboxDelivered` (set `delivered_at_utc_ms`). Event trong `rejected`: `markOutboxFailed` với `next_attempt_at_utc_ms = now + 30s`, `last_error = "rejected:<codes>"` (không chặn các event khác; batch dừng `hasMore` nếu có rejected).
- Lỗi mạng/HTTP khác (kể cả `401`): `markOutboxFailed` với `next_attempt_at = now + 5s` (chỉ tăng `attempts`, lưu `last_error`), worker backoff exponential `2s → 4s → … → 60s` + jitter `0..750 ms`. Thiết kế gốc 1s→5 phút/15 phút chưa dùng.
- Worker LAN trên Android là **một coroutine worker trong tiến trình** (`LanSync`, khoá `Mutex`, chạy trên `Dispatchers.IO`), không phải WorkManager. Nó được `kick()` khi: bắt đầu phiên, có segment/phase/violation/completed mới, kết thúc sớm, ghép đôi thành công, hoặc người dùng bấm "Đẩy ngay". Outbox nằm trong SQLite nên không mất khi tắt app; khi mở lại, lần `kick()` kế tiếp sẽ đẩy bù (chưa có worker tự chạy lúc khởi động hay định kỳ).
- Khi xoá/đổi thiết bị: outbox cục bộ vẫn giữ; đồng bộ theo thứ tự `seq` trong từng `(session_id, device_id)`. Hub hiện không kiểm tra tính liên tục của `seq` (chỉ lưu và dedupe theo `event_id`).

## 6. Cloud sync (tùy chọn — thiết kế, CHƯA triển khai)

- Supabase Postgres với các bảng tương ứng `sessions`, `session_events`, `violations`, `penalty_ledger`, `focus_segments`, `session_snapshots` (hoặc tối giản chỉ event log + view báo cáo).
- Xác thực người dùng bằng Supabase Auth; bật RLS theo `user_id`/`device_id`; không nhúng `service_role` key.
- Push event qua REST (PostgREST) với `Prefer: resolution=ignore-duplicates` hoặc RPC idempotent theo `event_id`.
- Snapshot phiên đang chạy: upsert theo `session_id` + kiểm tra `(fencing_token, revision)` phía server (RPC/transaction) để tránh ghi đè ngược.
- Pull event mới theo cursor `(occurred_at_utc_ms, event_id)` hoặc `updated_at`; áp dụng cùng quy tắc dedupe như LAN.
- Adapter cloud nằm sau interface `SyncTransport` để dễ thay bằng REST server khác.
- **MVP:** chưa có mã nguồn cloud, chưa có `SyncTransport`, chưa có UI đăng nhập hay nhập URL/key. UI Cài đặt chỉ ghi chú cloud sẽ bổ sung sau.

## 7. Kiểm thử đồng bộ không cần deploy

- Desktop hub tự chạy khi app desktop khởi động, bind `0.0.0.0:47820` (không có chế độ dev riêng); test bằng `curl` trên cùng máy qua `http://127.0.0.1:47820`.
- Android emulator: dùng `10.0.2.2:47820`; thiết bị thật qua USB: `adb reverse tcp:47820 tcp:47820` rồi nhập `http://127.0.0.1:47820`.
- Ca test bắt buộc (khi chạy trên máy riêng):
  - ghép đôi bằng mã 6 số (mã dùng một lần, hết hạn 120 giây);
  - bắt đầu phiên trên điện thoại khi đã ghép đôi → outbox được đẩy, báo cáo desktop tổng hợp thấy dữ liệu Android (session, violation, segment, completed/abandoned);
  - ngắt mạng giữa phiên rồi bật lại: event được gửi bù, không trùng điểm;
  - gửi lặp cùng batch: hub trả `duplicates`, DB không nhân đôi;
  - đổi giờ điện thoại ±5 phút: thời gian còn lại trên điện thoại không đổi (engine monotonic); timestamp báo cáo có thể lệch;
  - khởi động lại desktop: token mất → Android nhận `401`, backoff, cần ghép đôi lại;
  - (khi làm follower) join giữa phiên, hai phía hiển thị cùng thời gian còn lại; hai authority/takeover: token thấp bị từ chối.
