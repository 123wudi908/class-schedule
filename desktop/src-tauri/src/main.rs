#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::path::PathBuf;
use tauri::Manager;
use timetable_preview::{Course, Week};

fn database(app: &tauri::AppHandle) -> Result<PathBuf, String> {
    let dir = app
        .path()
        .app_local_data_dir()
        .map_err(|_| "无法定位预览版数据目录")?;
    std::fs::create_dir_all(&dir).map_err(|_| "无法创建预览版数据目录")?;
    Ok(dir.join("demo.sqlite3"))
}

#[tauri::command]
fn read_week(app: tauri::AppHandle, week: Option<u32>) -> Result<Week, String> {
    timetable_preview::read_week(&database(&app)?, week, false)
}

#[tauri::command]
fn course_detail(app: tauri::AppHandle, id: i64) -> Result<Course, String> {
    timetable_preview::course_detail(&database(&app)?, id)
}

#[tauri::command]
fn reset_demo(app: tauri::AppHandle) -> Result<Week, String> {
    timetable_preview::read_week(&database(&app)?, None, true)
}

fn main() {
    tauri::Builder::default()
        .invoke_handler(tauri::generate_handler![
            read_week,
            course_detail,
            reset_demo
        ])
        .run(tauri::generate_context!())
        .expect("无法启动课表查询预览版");
}
