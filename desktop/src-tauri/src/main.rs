#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod academic;
mod auth;
use tauri::Manager;

fn main() {
    tauri::Builder::default()
        .setup(|app| {
            app.manage(auth::Auth::new(
                app.path().app_local_data_dir()?.join("schedule.sqlite3"),
            ));
            Ok(())
        })
        .on_window_event(|window, event| {
            if matches!(event, tauri::WindowEvent::Destroyed) {
                window.state::<auth::Auth>().shutdown();
            }
        })
        .invoke_handler(tauri::generate_handler![
            auth::login_action,
            academic::academic
        ])
        .run(tauri::generate_context!())
        .expect("无法启动课表查询预览版");
}
