mod cache;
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

#[derive(Clone)]
struct Personal {
    owner: String,
    term: Term,
    updated: String,
    data: Preview,
}
impl Personal {
    fn view(&mut self, week: Option<u32>, saved: Vec<Term>) -> Result<Answer, String> {
        Ok(Answer::View {
            saved,
            term: self.term,
            updated: self.updated.clone(),
            start: self.data.start(),
            count: self.data.count(),
            defaults: Preview::default_slots(),
            view: self.data.view(week)?,
        })
    }
}

#[derive(Default)]
pub struct State {
    pub path: std::path::PathBuf,
    db: Option<rusqlite::Connection>,
    http: Option<reqwest::Client>,
    options: Option<Options>,
    active: Option<AbortHandle>,
    resumed: bool,
    current: Option<Personal>,
    pending: Option<Personal>,
}

impl Drop for State {
    fn drop(&mut self) {
        self.cancel()
    }
}
impl State {
    fn db(&mut self) -> Result<&mut rusqlite::Connection, String> {
        if self.db.is_none() {
            if let Some(dir) = self.path.parent() {
                std::fs::create_dir_all(dir).map_err(|_| "无法创建应用数据目录")?;
            }
            self.db = Some(cache::open(&self.path)?);
        }
        Ok(self.db.as_mut().unwrap())
    }
    pub fn disconnect(&mut self) {
        self.cancel();
        self.resumed = false;
        self.http = None;
        self.options = None;
    }
    pub fn hide(&mut self) -> Result<(), String> {
        cache::hide(self.db()?)?;
        self.current = None;
        Ok(())
    }
    fn display(&mut self, week: Option<u32>) -> Result<Answer, String> {
        let Some(p) = &self.current else {
            return Ok(Answer::Empty);
        };
        let owner = p.owner.clone();
        let saved = cache::terms(self.db()?, &owner)?;
        self.current()?.view(week, saved)
    }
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
    fn stage(&mut self, mut p: Personal) -> Result<Answer, String> {
        if self
            .current
            .as_ref()
            .is_some_and(|old| old.owner != p.owner)
        {
            return Err("教务账号不一致，请退出后重新扫码".into());
        }
        let old = cache::existing(self.db()?, &p)?;
        if let Some(existing) = &old {
            p.data.set_slots(existing.data.slots().to_vec())?;
        }
        if p.data.start().is_none() {
            p.data
                .set_start(old.as_ref().and_then(|v| v.data.start()).as_deref())?;
        }
        // 重新扫码后只有教务响应验证了账号，才能重新展示该账号的旧课表。
        if self.current.is_none() && old.is_some() {
            self.current = Some(cache::select(self.db()?, &p.owner, p.term)?);
        }
        let confirm = p.data.count() == 0
            && (old.is_some_and(|v| v.data.count() > 0)
                || self.current.as_ref().is_some_and(|v| v.data.count() > 0));
        self.pending = Some(p);
        Ok(Answer::Ready { confirm })
    }
    fn apply(&mut self, confirm: bool, week: Option<u32>) -> Result<Answer, String> {
        let mut p = self.pending.take().ok_or(CANCEL)?;
        if !confirm
            && p.data.count() == 0
            && self.current.as_ref().is_some_and(|v| v.data.count() > 0)
        {
            return Err("请先确认空课表".into());
        }
        let mut saved = cache::terms(self.db()?, &p.owner)?;
        if !saved.contains(&p.term) {
            saved.insert(0, p.term)
        }
        let answer = p.view(week, saved)?;
        cache::save(self.db()?, &p, confirm)?;
        self.current = Some(p);
        Ok(answer)
    }
    fn local(&mut self, action: Action) -> Result<Answer, String> {
        if (self.active.is_some() || self.pending.is_some())
            && !matches!(action, Action::View { .. })
        {
            return Err("正在更新，请稍后再试".into());
        }
        match action {
            Action::Restore => self.current = cache::restore(self.db()?)?,
            Action::Select { term } => {
                let owner = self.current()?.owner.clone();
                self.current = Some(cache::select(self.db()?, &owner, term)?);
            }
            Action::Clear => {
                let p = self.current()?.clone();
                self.current = cache::clear(self.db()?, &p)?;
            }
            Action::View { week } => return self.display(week),
            Action::Slots { term, slots, week } => {
                let mut p = self.current()?.clone();
                if p.term != term {
                    return Err("学期已切换，请重新打开设置".into());
                }
                p.data.set_slots(slots)?;
                let result = p.view(Some(week), cache::terms(self.db()?, &p.owner)?)?;
                cache::setting(self.db()?, &p, true)?;
                self.current = Some(p);
                return Ok(result);
            }
            Action::Date { start } => {
                let mut p = self.current()?.clone();
                p.data.set_start(start.as_deref())?;
                cache::setting(self.db()?, &p, false)?;
                self.current = Some(p);
            }
            _ => return Err(CANCEL.into()),
        }
        self.display(None)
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
        let action = if matches!(action, Action::Resume) {
            if self.resumed {
                return Err(CANCEL.into());
            }
            self.resumed = true;
            match self.current.clone() {
                Some(p) if cache::claim(self.db()?, &p)? => Action::Fetch {
                    term: p.term,
                    start: p.data.start(),
                },
                _ => Action::Resume,
            }
        } else {
            action
        };
        let cold = self.options.is_none();
        if let Action::Fetch { term, .. } = &action {
            if cold && self.current.as_ref().map(|p| p.term) != Some(*term)
                || self.options.as_ref().is_some_and(|o| !o.supports(*term))
            {
                return Err("所选学期不可用，请重新选择".into());
            }
        }
        let task = tauri::async_runtime::spawn(async move {
            tokio::time::timeout(Duration::from_secs(50), async {
                match action {
                    Action::Resume => {
                        client::enter(&http).await?;
                        Ok(Loaded::Checked)
                    }
                    Action::Terms => Ok(Loaded::Terms(client::terms(&http).await?)),
                    Action::Fetch { term, start } => {
                        if cold && !client::terms(&http).await?.supports(term) {
                            return Err("所选学期不可用，请重新选择".into());
                        }
                        let (owner, mut data) = match client::fetch(&http, term).await {
                            Err(e) if e == EXPIRED => {
                                client::enter(&http).await?;
                                client::fetch(&http, term).await.map_err(|e| {
                                    if e == EXPIRED {
                                        "教务认证异常，请稍后再试".to_string()
                                    } else {
                                        e
                                    }
                                })?
                            }
                            other => other?,
                        };
                        data.set_start(start.as_deref())?;
                        Ok(Loaded::Fetched(Personal {
                            owner,
                            term,
                            data,
                            updated: chrono::Local::now().format("%Y-%m-%d %H:%M:%S").to_string(),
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
            Loaded::Checked => Ok(Answer::Checked),
            Loaded::Terms(options) => {
                self.options = Some(options.clone());
                Ok(Answer::Terms { options })
            }
            Loaded::Fetched(p) => self.stage(p),
        }
    }
}

enum Loaded {
    Checked,
    Terms(Options),
    Fetched(Personal),
}
#[derive(Deserialize)]
#[serde(tag = "kind")]
pub enum Action {
    Resume,
    Restore,
    Select {
        term: Term,
    },
    Clear,
    Terms,
    Fetch {
        term: Term,
        start: Option<String>,
    },
    Cancel,
    Apply {
        confirm: bool,
        week: Option<u32>,
    },
    View {
        week: Option<u32>,
    },
    Date {
        start: Option<String>,
    },
    Slots {
        term: Term,
        slots: Vec<timetable_preview::Slot>,
        week: u32,
    },
}
#[derive(Serialize)]
#[serde(tag = "kind")]
pub enum Answer {
    Checked,
    Empty,
    Terms {
        options: Options,
    },
    Ready {
        confirm: bool,
    },
    Cancelled,
    View {
        saved: Vec<Term>,
        term: Term,
        updated: String,
        start: Option<String>,
        count: usize,
        defaults: Vec<timetable_preview::Slot>,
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
        Action::Resume | Action::Terms | Action::Fetch { .. } => {
            let task = state.with_study(generation, |s, session| s.launch(session, action))?;
            let id = task.inner().id();
            let result = task.await.unwrap_or_else(|_| Err(CANCEL.into()));
            state.complete_request(generation, |s, _| s.complete(id, result))
        }
        Action::Restore
        | Action::View { .. }
        | Action::Date { .. }
        | Action::Slots { .. }
        | Action::Select { .. }
        | Action::Clear => state.local(generation, |s| s.local(action)),
        _ => state.with_study(generation, |s, _| match action {
            Action::Cancel => {
                s.cancel();
                Ok(Answer::Cancelled)
            }
            Action::Apply { confirm, week } => s.apply(confirm, week),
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
            owner: "sample".into(),
            term: Term {
                year: 2026,
                term: 3,
            },
            updated: String::new(),
            data: Preview::parse(&raw).unwrap(),
        }
    }
    #[test]
    fn custom_hours_survive_refresh_and_remain_local_to_term() {
        let mut s = State::default();
        let p = sample(json!({"kbList":[{"kcmc":"甲","xqj":1,"jcs":"1-4","zcd":"1周"}]}));
        let mut slots = p.data.slots().to_vec();
        s.stage(p.clone()).unwrap();
        s.apply(false, None).unwrap();
        slots[0].2 = "07:45".into();
        slots[1].3 = "11:55".into();
        let save = |slots| Action::Slots {
            term: p.term,
            slots,
            week: 1,
        };
        s.local(save(slots.clone())).unwrap();
        slots[0].3 = "10:30".into();
        assert!(s.local(save(slots)).is_err());
        s.stage(p.clone()).unwrap();
        s.apply(false, None).unwrap();
        for action in [Action::View { week: Some(1) }, Action::Restore] {
            let view = serde_json::to_value(s.local(action).unwrap()).unwrap();
            assert_eq!(view["view"]["sectionTimes"][0][2], "07:45");
        }
        let a = serde_json::to_value(s.display(Some(1)).unwrap()).unwrap();
        assert_eq!(a["view"]["courses"][0]["endTime"], "11:55");
        let mut other = p;
        other.term.term = 12;
        s.stage(other).unwrap();
        s.apply(false, None).unwrap();
        assert_eq!(s.current().unwrap().data.slots()[0].2, "08:20");
    }

    #[test]
    fn empty_needs_confirmation() {
        let mut state = State::default();
        state
            .stage(sample(
                json!({"kbList":[{"kcmc":"甲","xqj":1,"jcs":"1","zcd":"1周"}]}),
            ))
            .unwrap();
        state.apply(false, None).unwrap();
        assert!(matches!(
            state.stage(sample(json!({"kbList":[]}))),
            Ok(Answer::Ready { confirm: true })
        ));
        assert!(state.apply(false, None).is_err());
        assert_eq!(state.current().unwrap().data.count(), 1);
        state.stage(sample(json!({"kbList":[]}))).unwrap();
        state.apply(true, None).unwrap();
        assert_eq!(state.current().unwrap().data.count(), 0)
    }

    #[test]
    fn reopen_offline_and_rollback() {
        use chrono::{Datelike, Duration, Local};
        let today = Local::now().date_naive();
        let monday = today - Duration::days(today.weekday().num_days_from_monday() as i64 + 7);
        let path = std::env::temp_dir().join(format!(
            "schedule-{}-{}.sqlite3",
            std::process::id(),
            Local::now().timestamp_micros()
        ));
        let mut s = State::default();
        s.path = path.clone();
        assert!(matches!(s.local(Action::Restore), Ok(Answer::Empty)));
        let t = Term {
            year: today.year() as u32,
            term: 3,
        };
        let raw = json!({"xsxx":{"XH":"synthetic"},"kbList":[{"kcmc":"甲","xm":"教师","cdmc":"A1","xqj":today.weekday().number_from_monday(),"jcs":"1-2","zcd":"2-3周"}]});
        let (owner, data) = client::parse(raw.to_string().as_bytes(), t).unwrap();
        assert_ne!(owner, "synthetic");
        s.stage(Personal {
            owner,
            term: t,
            data,
            updated: "first".into(),
        })
        .unwrap();
        s.apply(false, None).unwrap();
        s.local(Action::Date {
            start: Some(monday.to_string()),
        })
        .unwrap();
        drop(s);
        let mut s = State::default();
        s.path = path.clone();
        let a = serde_json::to_value(s.local(Action::Restore).unwrap()).unwrap();
        assert_eq!(a["start"], monday.to_string());
        assert_eq!(a["view"]["week"], 2);
        assert_eq!(a["view"]["courses"][0]["teacher"], "教师");
        assert_eq!(a["view"]["courses"][0]["room"], "A1");
        assert_eq!(a["view"]["courses"][0]["weeks"], json!([2, 3]));
        assert_eq!(a["view"]["next"]["name"], "甲");
        s.disconnect();
        let b = serde_json::to_value(s.local(Action::View { week: Some(3) }).unwrap()).unwrap();
        assert_eq!(b["view"]["courses"][0]["name"], "甲");
        let mut replacement = s.current().unwrap().clone();
        replacement.updated = "second".into();
        s.stage(replacement).unwrap();
        s.db().unwrap().execute_batch("CREATE TEMP TRIGGER fail BEFORE INSERT ON timetable BEGIN SELECT RAISE(ABORT,'write'); END;").unwrap();
        assert!(s.apply(false, None).is_err());
        assert_eq!(s.current().unwrap().updated, "first");
        assert_eq!(
            cache::restore(s.db().unwrap()).unwrap().unwrap().updated,
            "first"
        );
        drop(s);
        std::fs::remove_file(path).unwrap();
    }

    #[test]
    fn isolated_selection_logout_and_clear() {
        let mut s = State::default();
        let mut p = sample(json!({"kbList":[{"kcmc":"甲","xqj":1,"jcs":"1","zcd":"1周"}]}));
        let first = p.term;
        p.data.set_start(Some("2026-09-07")).unwrap();
        s.stage(p.clone()).unwrap();
        s.apply(false, None).unwrap();
        p.term.term = 12;
        p.data.set_start(None).unwrap();
        s.stage(p.clone()).unwrap();
        s.apply(false, None).unwrap();
        assert!(s.current().unwrap().data.start().is_none());
        s.local(Action::Select { term: first }).unwrap();
        assert_eq!(s.current().unwrap().data.start().unwrap(), "2026-09-07");
        p.owner = "other".into();
        assert!(s.stage(p.clone()).is_err());
        s.hide().unwrap();
        assert!(matches!(s.local(Action::Restore), Ok(Answer::Empty)));
        s.stage(p).unwrap();
        s.apply(false, None).unwrap();
        assert!(s.local(Action::Select { term: first }).is_err());
        assert!(matches!(s.local(Action::Clear), Ok(Answer::Empty)));
        assert_eq!(cache::terms(s.db().unwrap(), "sample").unwrap().len(), 2);
    }

    #[test]
    fn daily_refresh_is_scoped_and_throttled() {
        let mut s = State::default();
        let mut p = sample(json!({"kbList":[]}));
        let today = chrono::Local::now().date_naive();
        p.updated = format!("{} 00:01:00", today);
        cache::save(s.db().unwrap(), &p, false).unwrap();
        assert!(!cache::claim(s.db().unwrap(), &p).unwrap());
        p.updated = format!("{} 23:59:59", today.pred_opt().unwrap());
        cache::save(s.db().unwrap(), &p, false).unwrap();
        assert!(cache::claim(s.db().unwrap(), &p).unwrap());
        assert!(!cache::claim(s.db().unwrap(), &p).unwrap());
        assert_eq!(
            cache::restore(s.db().unwrap()).unwrap().unwrap().updated,
            p.updated
        );
        let mut other = p.clone();
        other.term.term = 12;
        cache::save(s.db().unwrap(), &other, false).unwrap();
        assert!(cache::claim(s.db().unwrap(), &other).unwrap());
        other.owner = "another".into();
        cache::save(s.db().unwrap(), &other, false).unwrap();
        assert!(cache::claim(s.db().unwrap(), &other).unwrap());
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
