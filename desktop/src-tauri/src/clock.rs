use std::time::{SystemTime, UNIX_EPOCH};

/// Wall clock UTC mili-giây — chỉ dùng metadata/hiển thị/báo cáo.
pub fn now_utc_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

/// Monotonic mili-giây dùng để đếm phiên.
/// Windows: GetTickCount64 (ms từ lần boot, ổn định giữa các tiến trình cùng boot).
/// Nền tảng khác: Instant neo lần đầu (chỉ phục vụ dev/test).
#[cfg(windows)]
pub fn monotonic_ms() -> u64 {
    unsafe { windows::Win32::System::SystemInformation::GetTickCount64() }
}

#[cfg(not(windows))]
pub fn monotonic_ms() -> u64 {
    use std::sync::OnceLock;
    use std::time::Instant;
    static START: OnceLock<Instant> = OnceLock::new();
    let start = START.get_or_init(Instant::now);
    start.elapsed().as_millis() as u64
}
