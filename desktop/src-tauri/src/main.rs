#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

fn main() {
    local_focus_guard_lib::run();
}
