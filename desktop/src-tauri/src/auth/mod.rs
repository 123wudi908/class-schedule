mod client;
mod login;
#[cfg(test)]
mod tests;

use crate::academic;
use client::Http;
pub(crate) use client::{client as http_client, Session};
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
    generation: u64,
    phase: Phase,
    image: Option<String>,
}

#[derive(Default)]
struct Flow {
    study: academic::State,
    generation: u64,
    phase: Phase,
    image: Option<String>,
    session: Option<Session>,
    task: Option<tauri::async_runtime::JoinHandle<()>>,
}

impl Flow {
    fn stop(&mut self, phase: Phase) {
        self.study.disconnect();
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
                if self.study.hide().is_err() {
                    self.phase = Failed;
                    return;
                }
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
            generation: self.generation,
            phase: self.phase,
            image: self.image.take(),
        }
    }
}

#[derive(Default)]
pub struct Auth(Arc<Mutex<Flow>>);
impl Auth {
    pub fn new(path: std::path::PathBuf) -> Self {
        let mut flow = Flow::default();
        flow.study.path = path;
        Self(Arc::new(Mutex::new(flow)))
    }
    pub fn local<T>(
        &self,
        generation: u64,
        f: impl FnOnce(&mut academic::State) -> Result<T, String>,
    ) -> Result<T, String> {
        let mut flow = self.0.lock().map_err(|_| "会话不可用")?;
        if (flow.session.is_some() && flow.generation != generation)
            || (flow.session.is_none() && generation != 0)
        {
            return Err("会话已切换".into());
        }
        f(&mut flow.study)
    }
    pub fn with_study<T>(
        &self,
        generation: u64,
        f: impl FnOnce(&mut academic::State, &Session) -> Result<T, String>,
    ) -> Result<T, String> {
        let mut flow = self.0.lock().map_err(|_| "会话不可用")?;
        if flow.generation != generation {
            return Err("会话已切换".into());
        }
        if flow.session.as_ref().is_some_and(|s| !s.valid()) {
            flow.stop(Idle);
            return Err(academic::EXPIRED.into());
        }
        let Flow { study, session, .. } = &mut *flow;
        let result = f(study, session.as_ref().ok_or("请先微信登录")?);
        if result
            .as_ref()
            .err()
            .is_some_and(|e| e == academic::EXPIRED)
        {
            flow.stop(Idle)
        }
        result
    }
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
            Action::Logout => {
                flow.study.hide().map_err(|_| ())?;
                flow.stop(Idle)
            }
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
