mod client;

use crate::auth::{http_client, Auth, Session};
use serde::{Deserialize, Serialize};
use std::time::Duration;
use timetable_preview::{Preview, Week};
use tokio::task::AbortHandle;

pub const EXPIRED: &str = "登录失效，请重新扫码";
const CANCEL: &str = "查询已取消";

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
pub struct Term {
    year: u32,
    term: u32,
}

#[derive(Serialize, Clone)]
pub struct Options {
    years: Vec<u32>,
    terms: Vec<u32>,
    marked: Option<Term>,
    suggested: Option<Term>,
}
impl Options {
    fn supports(&self, t: Term) -> bool {
        self.years.contains(&t.year) && self.terms.contains(&t.term)
    }
}

struct Personal {
    term: Term,
    updated: String,
    data: Preview,
}
impl Personal {
    fn view(&mut self, week: Option<u32>) -> Result<Answer, String> {
        Ok(Answer::View {
            term: self.term,
            updated: self.updated.clone(),
            start: self.data.start(),
            count: self.data.count(),
            view: self.data.view(week)?,
        })
    }
}

#[derive(Default)]
pub struct State {
    http: Option<reqwest::Client>,
    options: Option<Options>,
    active: Option<AbortHandle>,
    current: Option<Personal>,
    pending: Option<Personal>,
}

impl Drop for State {
    fn drop(&mut self) {
        self.cancel()
    }
}
impl State {
    fn cancel(&mut self) {
        if let Some(handle) = self.active.take() {
            handle.abort()
        }
        self.pending = None;
    }
    fn current(&mut self) -> Result<&mut Personal, String> {
        self.current
            .as_mut()
            .ok_or_else(|| "请先查询本人课表".to_string())
    }
    fn stage(&mut self, p: Personal) -> Answer {
        let confirm = p.data.count() == 0
            && self
                .current
                .as_ref()
                .is_some_and(|old| old.data.count() > 0);
        self.pending = Some(p);
        Answer::Ready { confirm }
    }
    fn apply(&mut self, allow_empty: bool, week: Option<u32>) -> Result<Answer, String> {
        let mut p = self.pending.take().ok_or(CANCEL)?;
        if !allow_empty
            && p.data.count() == 0
            && self
                .current
                .as_ref()
                .is_some_and(|old| old.data.count() > 0)
        {
            return Err("请先确认空课表".into());
        }
        let view = p.view(week)?;
        self.current = Some(p);
        Ok(view)
    }
    fn launch(
        &mut self,
        session: &Session,
        action: Action,
    ) -> Result<tauri::async_runtime::JoinHandle<Result<Loaded, String>>, String> {
        if self.active.is_some() {
            return Err("已有查询正在进行".into());
        }
        self.pending = None;
        if self.http.is_none() {
            self.http = Some(http_client(session.0.clone()).map_err(|_| "教务网络初始化失败")?)
        }
        let http = self.http.clone().unwrap();
        if let Action::Fetch { term, .. } = &action {
            if !self.options.as_ref().is_some_and(|o| o.supports(*term)) {
                return Err("所选学期不可用，请重新选择".into());
            }
        }
        let task = tauri::async_runtime::spawn(async move {
            tokio::time::timeout(Duration::from_secs(50), async {
                match action {
                    Action::Terms => Ok(Loaded::Terms(client::terms(&http).await?)),
                    Action::Fetch { term, start } => {
                        let mut data = client::fetch(&http, term).await?;
                        data.set_start(start.as_deref())?;
                        Ok(Loaded::Fetched(Personal {
                            term,
                            data,
                            updated: chrono::Local::now().format("%m-%d %H:%M").to_string(),
                        }))
                    }
                    _ => Err(CANCEL.into()),
                }
            })
            .await
            .map_err(|_| client::TIMEOUT)?
        });
        self.active = Some(task.inner().abort_handle());
        Ok(task)
    }
    fn complete(
        &mut self,
        id: tokio::task::Id,
        result: Result<Loaded, String>,
    ) -> Result<Answer, String> {
        if !self.active.as_ref().is_some_and(|a| a.id() == id) {
            return Err(CANCEL.into());
        }
        self.active = None;
        match result? {
            Loaded::Terms(options) => {
                self.options = Some(options.clone());
                Ok(Answer::Terms { options })
            }
            Loaded::Fetched(p) => Ok(self.stage(p)),
        }
    }
}

enum Loaded {
    Terms(Options),
    Fetched(Personal),
}
#[derive(Deserialize)]
#[serde(tag = "kind")]
pub enum Action {
    Terms,
    Fetch { term: Term, start: Option<String> },
    Cancel,
    Apply { confirm: bool, week: Option<u32> },
    View { week: Option<u32> },
    Date { start: Option<String> },
}
#[derive(Serialize)]
#[serde(tag = "kind")]
pub enum Answer {
    Terms {
        options: Options,
    },
    Ready {
        confirm: bool,
    },
    Cancelled,
    View {
        term: Term,
        updated: String,
        start: Option<String>,
        count: usize,
        view: Week,
    },
}
#[tauri::command]
pub async fn academic(
    state: tauri::State<'_, Auth>,
    generation: u64,
    action: Action,
) -> Result<Answer, String> {
    match action {
        Action::Terms | Action::Fetch { .. } => {
            let task = state.with_study(generation, |s, session| s.launch(session, action))?;
            let id = task.inner().id();
            let result = task.await.unwrap_or_else(|_| Err(CANCEL.into()));
            state.with_study(generation, |s, _| s.complete(id, result))
        }
        _ => state.with_study(generation, |s, _| match action {
            Action::Cancel => {
                s.cancel();
                Ok(Answer::Cancelled)
            }
            Action::Apply { confirm, week } => s.apply(confirm, week),
            Action::View { week } => s.current()?.view(week),
            Action::Date { start } => {
                let p = s.current()?;
                p.data.set_start(start.as_deref())?;
                p.view(None)
            }
            _ => Err(CANCEL.into()),
        }),
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    fn sample(raw: serde_json::Value) -> Personal {
        Personal {
            term: Term {
                year: 2026,
                term: 3,
            },
            updated: String::new(),
            data: Preview::parse(&raw).unwrap(),
        }
    }
    #[test]
    fn empty_needs_confirmation() {
        let mut state = State::default();
        state.stage(sample(
            json!({"kbList":[{"kcmc":"甲","xqj":1,"jcs":"1","zcd":"1周"}]}),
        ));
        state.apply(false, None).unwrap();
        assert!(matches!(
            state.stage(sample(json!({"kbList":[]}))),
            Answer::Ready { confirm: true }
        ));
        assert!(state.apply(false, None).is_err());
        assert_eq!(state.current().unwrap().data.count(), 1);
        state.stage(sample(json!({"kbList":[]})));
        state.apply(true, None).unwrap();
        assert_eq!(state.current().unwrap().data.count(), 0)
    }
    #[test]
    fn cancel_and_late_result() {
        let mut s = State::default();
        let task = tauri::async_runtime::spawn(std::future::pending::<()>());
        let id = task.inner().id();
        s.active = Some(task.inner().abort_handle());
        s.cancel();
        assert!(s
            .complete(id, Ok(Loaded::Fetched(sample(json!({"kbList":[]})))))
            .is_err());
        assert!(s.pending.is_none());
        assert!(tauri::async_runtime::block_on(task).is_err())
    }
}
