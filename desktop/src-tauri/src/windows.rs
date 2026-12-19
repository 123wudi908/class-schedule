use ::windows::{
    core::HSTRING,
    Data::Xml::Dom::XmlDocument,
    UI::Notifications::{ToastNotification, ToastNotificationManager},
};
use std::{fs::OpenOptions, io::Write, sync::Mutex};
use tauri::{
    menu::{Menu, MenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    AppHandle, LogicalSize, Manager, WebviewWindow,
};

fn open(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.show();
        let _ = w.unminimize();
        let _ = w.set_focus();
    }
}
pub fn tray(app: &tauri::App) -> tauri::Result<()> {
    let view = MenuItem::with_id(app, "view", "打开课表", true, None::<&str>)?;
    let quit = MenuItem::with_id(app, "quit", "退出", true, None::<&str>)?;
    let menu = Menu::with_items(app, &[&view, &quit])?;
    TrayIconBuilder::with_id("schedule")
        .icon(app.default_window_icon().unwrap().clone())
        .tooltip("课表查询")
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, e| match e.id().as_ref() {
            "view" => open(app),
            "quit" => app.exit(0),
            _ => {}
        })
        .on_tray_icon_event(|tray, e| {
            if matches!(
                e,
                TrayIconEvent::Click {
                    button: MouseButton::Left,
                    button_state: MouseButtonState::Up,
                    ..
                }
            ) {
                open(tray.app_handle())
            }
        })
        .build(app)?;
    Ok(())
}
#[tauri::command]
pub fn desktop_mode(window: WebviewWindow, mode: &str) -> Result<(), String> {
    static ORIGINAL: Mutex<Option<(tauri::PhysicalSize<u32>, bool)>> = Mutex::new(None);
    let change = || -> tauri::Result<()> {
        match mode {
            "tray" => window.hide()?,
            "mini" => {
                let mut saved = ORIGINAL.lock().unwrap();
                let max = window.is_maximized()?;
                if max {
                    window.unmaximize()?;
                }
                if saved.is_none() {
                    *saved = Some((window.inner_size()?, max));
                }
                window.set_min_size(Some(LogicalSize::new(320., 220.)))?;
                window.set_size(LogicalSize::new(370., 410.))?;
                window.set_always_on_top(true)?;
            }
            "week" => {
                window.set_always_on_top(false)?;
                window.set_min_size(Some(LogicalSize::new(760., 560.)))?;
                if let Some((size, max)) = ORIGINAL.lock().unwrap().take() {
                    window.set_size(size)?;
                    if max {
                        window.maximize()?;
                    }
                }
            }
            _ => {}
        }
        Ok(())
    };
    change().map_err(|_| "切换窗口失败".into())
}

#[tauri::command]
pub fn status_tip(app: AppHandle, text: String) {
    if let Some(icon) = app.tray_by_id("schedule") {
        let _ = icon.set_tooltip(Some(text.chars().take(60).collect::<String>()));
    }
}
#[tauri::command]
pub fn notify(title: String, body: String) -> Result<(), String> {
    let send = || -> ::windows::core::Result<()> {
        let escape = |s: String| {
            s.chars()
                .filter(|c| !c.is_control())
                .take(240)
                .collect::<String>()
                .replace('&', "&amp;")
                .replace('<', "&lt;")
                .replace('>', "&gt;")
        };
        let doc = XmlDocument::new()?;
        let xml = format!(
            r#"<toast><visual><binding template="ToastGeneric"><text>{}</text><text>{}</text></binding></visual></toast>"#,
            escape(title),
            escape(body)
        );
        doc.LoadXml(&HSTRING::from(xml))?;
        let toast = ToastNotification::CreateToastNotification(&doc)?;
        let notifier = ToastNotificationManager::CreateToastNotifierWithId(&HSTRING::from(
            "cn.timetable.offline.preview",
        ))?;
        notifier.Show(&toast)
    };
    send().map_err(|_| "未能发送通知，请检查 Windows 通知设置".into())
}
fn save(app: &AppHandle, filename: String, data: &[u8]) -> Result<String, String> {
    let path = app
        .path()
        .download_dir()
        .map_err(|_| "找不到下载文件夹")?
        .join(filename);
    let mut file = OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&path)
        .map_err(|_| "下载文件已存在或目录不可写")?;
    if file.write_all(data).and_then(|_| file.sync_all()).is_err() {
        drop(file);
        let _ = std::fs::remove_file(&path);
        return Err("保存失败".into());
    }
    Ok(path.to_string_lossy().into())
}
#[tauri::command]
pub async fn export_file(app: AppHandle, kind: String, content: String) -> Result<String, String> {
    use base64::{engine::general_purpose::STANDARD, Engine};
    if content.len() > 24 * 1024 * 1024 {
        return Err("导出文件过大".into());
    }
    let bytes = match kind.as_str() {
        "png" => STANDARD.decode(content).map_err(|_| "图片无效")?,
        "ics" if content.starts_with("BEGIN:VCALENDAR") => content.into_bytes(),
        _ => return Err("文件类型不支持".into()),
    };
    save(
        &app,
        format!(
            "课表-{}.{}",
            chrono::Local::now().format("%Y%m%d-%H%M%S"),
            kind
        ),
        &bytes,
    )
}

const REPO: &str = "123wudi908/class-schedule";
fn version(v: &str) -> Option<[u32; 3]> {
    v.split('.')
        .map(|x| x.parse::<u32>().ok())
        .collect::<Option<Vec<_>>>()?
        .try_into()
        .ok()
}
fn release(json: &serde_json::Value) -> Option<([u32; 3], String, String, u64)> {
    let mut best = None;
    let pat = regex::Regex::new(r"^course-table-(\d+\.\d+\.\d+)-x64-setup\.exe$").unwrap();
    for item in json.as_array()? {
        if item["draft"] != false || item["prerelease"] != false {
            continue;
        }
        let tag = item["tag_name"].as_str().unwrap_or_default();
        if !tag
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b))
        {
            continue;
        }
        for a in item["assets"].as_array().into_iter().flatten() {
            let name = a["name"].as_str().unwrap_or_default();
            let Some(v) = pat.captures(name).and_then(|c| version(&c[1])) else {
                continue;
            };
            let url = format!("https://github.com/{REPO}/releases/download/{tag}/{name}");
            let hash = a["digest"]
                .as_str()
                .and_then(|x| x.strip_prefix("sha256:"))
                .unwrap_or_default();
            let size = a["size"].as_u64().unwrap_or_default();
            if a["browser_download_url"] == url
                && hash.len() == 64
                && (1..=100_000_000).contains(&size)
                && best.as_ref().is_none_or(|(b, _, _, _)| v > *b)
            {
                best = Some((v, url, hash.to_owned(), size));
            }
        }
    }
    best
}
#[tauri::command]
pub async fn windows_update(app: AppHandle, download: Option<String>) -> Result<String, String> {
    use sha2::{Digest, Sha256};
    let err = "连接 GitHub 失败，请稍后重试";
    let http = reqwest::Client::builder()
        .https_only(true)
        .user_agent("course-table-windows")
        .timeout(std::time::Duration::from_secs(90))
        .build()
        .map_err(|_| err)?;
    let text = http
        .get(format!(
            "https://api.github.com/repos/{REPO}/releases?per_page=100"
        ))
        .timeout(std::time::Duration::from_secs(12))
        .send()
        .await
        .and_then(|r| r.error_for_status())
        .map_err(|_| err)?
        .bytes()
        .await
        .map_err(|_| err)?;
    let json = serde_json::from_slice(&text).map_err(|_| err)?;
    let (v, url, hash, size) = release(&json).ok_or("未找到可校验的 Windows 安装包")?;
    if v <= version(env!("CARGO_PKG_VERSION")).unwrap() {
        return Ok(String::new());
    }
    let name = format!("{}.{}.{}", v[0], v[1], v[2]);
    let Some(requested) = download else {
        return Ok(name);
    };
    if name != requested {
        return Err("版本已变化，请重新检查".into());
    }
    let mut res = http
        .get(&url)
        .send()
        .await
        .and_then(|r| r.error_for_status())
        .map_err(|_| err)?;
    let mut bytes = Vec::new();
    while let Some(part) = res.chunk().await.map_err(|_| err)? {
        if bytes.len() + part.len() > size as usize {
            return Err("安装包大小异常".into());
        }
        bytes.extend(part);
    }
    if bytes.len() != size as usize
        || Sha256::digest(&bytes)
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect::<String>()
            != hash
    {
        return Err("安装包校验失败".into());
    }
    save(&app, format!("course-table-{name}-x64-setup.exe"), &bytes)
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn windows_release_only() {
        let mut data = serde_json::json!([{"tag_name":"windows-v2.6.0","draft":false,"prerelease":false,"assets":[
        {"name":"course-table-2.6.0-x64-setup.exe","browser_download_url":"https://github.com/123wudi908/class-schedule/releases/download/windows-v2.6.0/course-table-2.6.0-x64-setup.exe","digest":format!("sha256:{}","1".repeat(64)),"size":3000000}
        ]}]);
        assert_eq!(release(&data).unwrap().0, [2, 6, 0]);
        data[0]["assets"][0]["browser_download_url"] = "https://example.org/fake.exe".into();
        assert!(release(&data).is_none());
    }
}
