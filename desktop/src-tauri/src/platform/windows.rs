use std::mem::size_of;
use std::path::Path;

use serde::Serialize;
use windows::core::PWSTR;
use windows::Win32::Foundation::{CloseHandle, HANDLE};
use windows::Win32::System::Diagnostics::ToolHelp::{
    CreateToolhelp32Snapshot, Process32FirstW, Process32NextW, PROCESSENTRY32W, TH32CS_SNAPPROCESS,
};
use windows::Win32::System::Threading::{
    OpenProcess, QueryFullProcessImageNameW, PROCESS_NAME_WIN32, PROCESS_QUERY_LIMITED_INFORMATION,
};
use windows::Win32::UI::WindowsAndMessaging::{
    GetClassNameW, GetForegroundWindow, GetWindowTextW, GetWindowThreadProcessId, ShowWindowAsync,
    SW_MINIMIZE,
};

#[derive(Clone, Debug, Serialize)]
pub struct ForegroundWindow {
    pub hwnd: isize,
    pub pid: u32,
    pub exe: String,
    pub app_id: String,
    pub title: String,
}

fn process_path(pid: u32) -> Option<String> {
    unsafe {
        let handle: HANDLE = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid).ok()?;
        let mut buf = [0u16; 1024];
        let mut len = buf.len() as u32;
        let result = QueryFullProcessImageNameW(
            handle,
            PROCESS_NAME_WIN32,
            PWSTR(buf.as_mut_ptr()),
            &mut len,
        );
        let _ = CloseHandle(handle);
        result.ok()?;
        Some(String::from_utf16_lossy(&buf[..len as usize]))
    }
}

fn window_class(hwnd: windows::Win32::Foundation::HWND) -> String {
    unsafe {
        let mut buf = [0u16; 256];
        let len = GetClassNameW(hwnd, &mut buf);
        if len > 0 {
            String::from_utf16_lossy(&buf[..len as usize])
        } else {
            String::new()
        }
    }
}

/// Cửa sổ foreground hiện tại. Trả None nếu không xác định (secure desktop, tiến trình bảo vệ...).
pub fn foreground_window() -> Option<ForegroundWindow> {
    unsafe {
        let hwnd = GetForegroundWindow();
        if hwnd.0.is_null() {
            return None;
        }
        let mut pid = 0u32;
        GetWindowThreadProcessId(hwnd, Some(&mut pid));
        if pid == 0 {
            return None;
        }
        let mut title_buf = [0u16; 512];
        let title_len = GetWindowTextW(hwnd, &mut title_buf);
        let title = if title_len > 0 {
            String::from_utf16_lossy(&title_buf[..title_len as usize])
        } else {
            String::new()
        };
        let exe_path = process_path(pid).unwrap_or_default();
        let app_id = Path::new(&exe_path)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();
        if app_id.is_empty() {
            return None;
        }
        // explorer.exe cũng là app thường (File Explorer); chỉ bỏ qua các lớp shell.
        if app_id == "explorer.exe" {
            let class = window_class(hwnd);
            if matches!(
                class.as_str(),
                "Progman" | "WorkerW" | "Shell_TrayWnd" | "Shell_SecondaryTrayWnd"
            ) {
                return None;
            }
        }
        Some(ForegroundWindow {
            hwnd: hwnd.0 as isize,
            pid,
            exe: exe_path,
            app_id,
            title,
        })
    }
}

pub fn list_processes() -> Vec<String> {
    unsafe {
        let snapshot = match CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0) {
            Ok(h) => h,
            Err(_) => return Vec::new(),
        };
        let mut entry = PROCESSENTRY32W {
            dwSize: size_of::<PROCESSENTRY32W>() as u32,
            ..Default::default()
        };
        let mut names: Vec<String> = Vec::new();
        if Process32FirstW(snapshot, &mut entry).is_ok() {
            loop {
                let raw = &entry.szExeFile;
                let len = raw.iter().position(|&c| c == 0).unwrap_or(raw.len());
                let name = String::from_utf16_lossy(&raw[..len]).to_ascii_lowercase();
                if !name.is_empty() && !names.contains(&name) {
                    names.push(name);
                }
                if Process32NextW(snapshot, &mut entry).is_err() {
                    break;
                }
            }
        }
        let _ = CloseHandle(snapshot);
        names.sort();
        names
    }
}

pub fn minimize_window(hwnd: isize) {
    unsafe {
        let h = windows::Win32::Foundation::HWND(hwnd as *mut core::ffi::c_void);
        let _ = ShowWindowAsync(h, SW_MINIMIZE);
    }
}
