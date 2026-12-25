pub mod notify;

#[cfg(windows)]
pub mod windows;

#[cfg(not(windows))]
pub mod windows {
    use serde::Serialize;

    #[derive(Clone, Debug, Serialize)]
    pub struct ForegroundWindow {
        pub hwnd: isize,
        pub pid: u32,
        pub exe: String,
        pub app_id: String,
        pub title: String,
    }

    pub fn foreground_window() -> Option<ForegroundWindow> {
        None
    }

    pub fn list_processes() -> Vec<String> {
        Vec::new()
    }

    pub fn minimize_window(_hwnd: isize) {}
}
