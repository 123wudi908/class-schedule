mod client;
mod login;
#[cfg(test)]
mod tests;

use client::{Http, Session};
use serde::{Deserialize, Serialize};
use std::sync::{Arc, Mutex};
use Phase::*;

#[derive(Default, Copy, Clone, PartialEq, Eq, Debug, Serialize)]
pub enum Phase {
    #[default]
    Idle,
    Loading,
    Waiting,
    Scanned,
    Authenticating,
    Success,
    Expired,
    Cancelled,
    NetworkError,
    ServerError,
    Failed,
}
#[derive(Deserialize)]
pub enum Action {
    Start,
    Refresh,
    Read,
    Cancel,
    Logout,
}
#[derive(Serialize)]
pub struct Status {
    phase: Phase,
    image: Option<String>,
}

#[derive(Default)]
struct Flow {
    generation: u64,
    phase: Phase,
    image: Option<String>,
    session: Option<Session>,
    task: Option<tauri::async_runtime::JoinHandle<()>>,
}

impl Flow {
    fn stop(&mut self, phase: Phase) {
        self.generation += 1;
        if let Some(task) = self.task.take() {
            task.abort()
        }
        self.session = None;
        self.image = None;
        self.phase = phase;
    }

    fn start(&mut self, refresh: bool) -> Option<u64> {
        // 刷新时即使旧任务刚刚返回成功，也不能将它交给新弹窗。
        if !refresh
            && matches!(
                self.phase,
                Loading | Waiting | Scanned | Authenticating | Success
            )
        {
            return None;
        }
        self.stop(Loading);
        Some(self.generation)
    }

    fn update(&mut self, id: u64, phase: Phase, image: Option<String>) -> bool {
        if id != self.generation || !matches!(self.phase, Loading | Waiting | Scanned) {
            return false;
        }
        self.phase = phase;
        self.image = image;
        true
    }

    fn finish(&mut self, id: u64, result: Result<Session, Phase>) {
        if id != self.generation
            || !matches!(self.phase, Loading | Waiting | Scanned | Authenticating)
        {
            return;
        }
        self.task = None;
        self.image = None;
        match result {
            Ok(session) => {
                self.session = Some(session);
                self.phase = Success
            }
            Err(phase) => self.phase = phase,
        }
    }

    fn read(&mut self) -> Status {
        if self.session.as_ref().is_some_and(|s| !s.valid()) {
            self.stop(Idle)
        }
        Status {
            phase: self.phase,
            image: self.image.take(),
        }
    }
}

#[derive(Default)]
pub struct Auth(Arc<Mutex<Flow>>);
impl Auth {
    pub fn shutdown(&self) {
        if let Ok(mut flow) = self.0.lock() {
            flow.stop(Idle)
        }
    }

    fn action(&self, action: Action) -> Result<Status, ()> {
        let mut flow = self.0.lock().map_err(|_| ())?;
        match action {
            Action::Start | Action::Refresh => {
                if let Some(id) = flow.start(matches!(action, Action::Refresh)) {
                    let shared = self.0.clone();
                    flow.task = Some(tauri::async_runtime::spawn(async move {
                        // 瞬间关闭或连续换码时不向学校发送多余请求。
                        tokio::time::sleep(std::time::Duration::from_millis(250)).await;
                        let result = match Http::new() {
                            Ok(mut http) => {
                                login::run(&mut http, |phase, image| {
                                    shared.lock().is_ok_and(|mut f| f.update(id, phase, image))
                                })
                                .await
                            }
                            Err(error) => Err(error),
                        };
                        if let Ok(mut f) = shared.lock() {
                            f.finish(id, result)
                        }
                    }));
                }
            }
            Action::Cancel => flow.stop(Cancelled),
            Action::Logout => flow.stop(Idle),
            Action::Read => {}
        }
        Ok(flow.read())
    }
}
impl Drop for Auth {
    fn drop(&mut self) {
        self.shutdown()
    }
}
#[tauri::command]
pub fn login_action(state: tauri::State<'_, Auth>, action: Action) -> Result<Status, ()> {
    state.action(action)
}
