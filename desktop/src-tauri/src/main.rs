#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod academic;
mod auth;
use std::sync::Mutex;
use tauri::Manager;
use timetable_preview::{Course, DemoSession, Week};

fn view(app: &tauri::AppHandle, week: Option<u32>, reset: bool) -> Result<Week, String> {
    let dir = app
        .path()
        .app_local_data_dir()
        .map_err(|_| "无法定位预览版数据目录")?;
    app.state::<Mutex<DemoSession>>()
        .lock()
        .map_err(|_| "课表状态异常")?
        .read(&dir.join("demo.sqlite3"), week, reset)
}

#[tauri::command]
fn read_week(app: tauri::AppHandle, week: Option<u32>) -> Result<Week, String> {
    view(&app, week, false)
}

#[tauri::command]
fn course_detail(state: tauri::State<'_, Mutex<DemoSession>>, id: i64) -> Result<Course, String> {
    state.lock().map_err(|_| "课表状态异常")?.detail(id)
}

#[tauri::command]
fn reset_demo(app: tauri::AppHandle) -> Result<Week, String> {
    view(&app, None, true)
}

fn main() {
    tauri::Builder::default()
        .manage(Mutex::new(DemoSession::default()))
        .manage(auth::Auth::default())
        .on_window_event(|window, event| {
            if matches!(event, tauri::WindowEvent::Destroyed) {
                window.state::<auth::Auth>().shutdown();
            }
        })
        .invoke_handler(tauri::generate_handler![
            auth::login_action,
            academic::academic,
            read_week,
            course_detail,
            reset_demo
        ])
        .run(tauri::generate_context!())
        .expect("无法启动课表查询预览版");
}
