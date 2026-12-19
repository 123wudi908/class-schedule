use super::*;
use std::collections::{BTreeMap, BTreeSet};

pub fn school_now() -> NaiveDateTime {
    chrono::Utc::now().naive_utc() + Duration::hours(8)
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Default)]
#[serde(rename_all = "camelCase")]
pub struct Info {
    pub campus: String,
    pub campus_name: String,
    pub adjusted: bool,
    pub class_id: String,
    pub personal: bool,
}
#[derive(Clone, Serialize, Deserialize, Default, Debug)]
pub struct Exam {
    pub name: String,
    pub room: String,
    pub time: String,
    pub at: Option<String>,
    pub note: String,
}
#[derive(Clone, Serialize, Deserialize, Default)]
pub struct Meta {
    pub mondays: Vec<String>,
    pub official: BTreeMap<String, Vec<Slot>>,
    pub manual: bool,
    pub custom: Option<Vec<Slot>>,
    pub changes: Vec<String>,
    pub exams: Vec<Exam>,
    pub checked: String,
    pub note: String,
}
#[derive(Deserialize)]
pub struct Edit {
    pub id: i64,
    pub name: String,
    pub teacher: String,
    pub room: String,
    pub day: u32,
    pub first: u32,
    pub last: u32,
    pub weeks: Vec<u32>,
    pub campus: String,
}

impl Meta {
    pub fn monday(&self, w: u32) -> Option<NaiveDate> {
        date(self.mondays.get(w.checked_sub(1)? as usize)?).ok()
    }
    pub fn last(&self) -> u32 {
        if self.mondays.is_empty() {
            30
        } else {
            self.mondays.len() as u32
        }
    }
    pub fn course_slots<'a>(&'a self, c: &Course, fallback: &'a [Slot]) -> &'a [Slot] {
        self.custom
            .as_ref()
            .or_else(|| self.official.get(&c.info.campus))
            .map(Vec::as_slice)
            .unwrap_or(fallback)
    }
}
impl Schedule {
    pub(super) fn day(&self, start: NaiveDate, w: u32, day: u32) -> NaiveDate {
        if !self.meta.manual {
            if let Some(mon) = self.meta.monday(w) {
                return mon + Duration::days((day - 1).into());
            }
        }
        day_at(start, w, day)
    }
    pub(super) fn active_week(&self) -> Option<u32> {
        let today = self.now.date();
        if self.meta.manual || self.meta.mondays.is_empty() {
            return current_week(self.start, today).filter(|w| *w <= self.meta.last());
        }
        (1..=self.meta.last()).find(|w| {
            self.meta
                .monday(*w)
                .is_some_and(|d| (0..7).contains(&(today - d).num_days()))
        })
    }
}
pub fn validate_school_slots(slots: &[Slot]) -> Result<(), String> {
    validate_slots(slots)?;
    if !matches!(slots.len(), 6 | 12)
        || slots
            .iter()
            .any(|t| t.1 - t.0 != 12 / slots.len() as u32 - 1)
    {
        return Err("作息须覆盖 12 节课".into());
    }
    Ok(())
}
pub fn validate_weeks(days: &[String]) -> Result<(), String> {
    if days.is_empty() || days.len() > 30 {
        return Err("周次不完整".into());
    }
    let mut last = None;
    for d in days {
        let day = start_date(Some(d))?.unwrap();
        if last.is_some_and(|l| day <= l) {
            return Err("周次顺序异常".into());
        }
        last = Some(day)
    }
    Ok(())
}
impl Preview {
    pub fn meta(&self) -> &Meta {
        &self.0.meta
    }
    pub fn meta_mut(&mut self) -> &mut Meta {
        &mut self.0.meta
    }
    pub fn courses(&self) -> &[Course] {
        &self.0.courses
    }
    pub fn campuses(&self) -> BTreeSet<String> {
        self.courses()
            .iter()
            .map(|c| c.info.campus.clone())
            .collect()
    }
    pub fn school_count(&self) -> usize {
        self.courses().iter().filter(|c| !c.info.personal).count()
    }
    pub fn class_id(&self, id: i64) -> Option<String> {
        self.courses()
            .iter()
            .find(|c| c.id == id && c.info.adjusted && !c.info.class_id.is_empty())
            .map(|c| c.info.class_id.clone())
    }
    fn summaries(&self) -> Vec<String> {
        self.courses()
            .iter()
            .filter(|c| !c.info.personal)
            .map(|c| {
                format!(
                    "{} · 周{} {}–{} 节 · {} {} · {} · 第{}周",
                    c.name,
                    c.day_of_week,
                    c.start_section,
                    c.end_section,
                    c.info.campus_name,
                    c.room,
                    c.teacher,
                    c.weeks
                        .iter()
                        .map(u32::to_string)
                        .collect::<Vec<_>>()
                        .join(",")
                )
            })
            .collect()
    }
    pub fn merge(&mut self, prior: Option<&Preview>) -> Result<(), String> {
        let mut changes = Vec::new();
        if let Some(old) = prior {
            let mut before = old.summaries();
            for item in self.summaries() {
                if let Some(i) = before.iter().position(|s| s == &item) {
                    before.remove(i);
                } else {
                    changes.push(format!("新 · {item}"))
                }
            }
            changes.extend(before.into_iter().map(|s| format!("原 · {s}")));
            let meta = &mut self.0.meta;
            for (id, times) in &old.meta().official {
                meta.official
                    .entry(id.clone())
                    .or_insert_with(|| times.clone());
            }
            if meta.mondays.is_empty() {
                meta.mondays = old.meta().mondays.clone();
            }
            meta.custom = old.meta().custom.clone();
            meta.exams = old.meta().exams.clone();
            meta.checked = old.meta().checked.clone();
            if !meta.manual && old.meta().manual {
                meta.manual = true;
                self.0.start = old.0.start;
            }
            self.0.courses.retain(|c| !c.info.personal);
            self.0
                .courses
                .extend(old.courses().iter().filter(|c| c.info.personal).cloned());
        }
        self.0.meta.changes = changes;
        if self
            .courses()
            .iter()
            .flat_map(|c| &c.weeks)
            .any(|w| *w > self.meta().last())
        {
            self.0.meta.mondays.clear();
            self.0.meta.note = "校历未覆盖所有周次".into();
        }
        if !self.meta().manual {
            self.0.start = self.meta().monday(1);
        }
        self.retime()
    }
    pub fn restore_official(&mut self) -> Result<(), String> {
        if !self.meta().mondays.is_empty() {
            self.set_start(None)?;
        }
        if !self.courses().is_empty()
            && self
                .campuses()
                .iter()
                .all(|c| self.meta().official.contains_key(c))
        {
            self.0.meta.custom = None;
        }
        self.retime()
    }
    pub fn edit(&mut self, id: i64, item: Option<Edit>) -> Result<(), String> {
        let pos = self
            .courses()
            .iter()
            .position(|c| c.id == id && c.info.personal);
        if id != 0 && pos.is_none() {
            return Err("仅可修改自定义课程".into());
        }
        if let Some(mut e) = item {
            e.weeks.sort_unstable();
            e.weeks.dedup();
            if e.id != id
                || e.name.trim().is_empty()
                || e.name.len() > 320
                || e.room.len() > 320
                || e.teacher.len() > 320
                || !(1..=7).contains(&e.day)
                || !(1..=12).contains(&e.first)
                || !(e.first..=12).contains(&e.last)
                || e.weeks.is_empty()
                || e.weeks
                    .iter()
                    .any(|w| !(1..=self.meta().last()).contains(w))
            {
                return Err("请检查课程名称、节次和周次".into());
            }
            let campus_name = self
                .courses()
                .iter()
                .find(|c| c.info.campus == e.campus)
                .map(|c| c.info.campus_name.clone())
                .unwrap_or_default();
            let course = Course {
                id,
                info: Info {
                    personal: true,
                    campus: e.campus,
                    campus_name,
                    ..Default::default()
                },
                name: e.name.trim().into(),
                teacher: e.teacher,
                room: e.room,
                day_of_week: e.day,
                start_section: e.first,
                end_section: e.last,
                weeks: e.weeks,
                start_time: String::new(),
                end_time: String::new(),
            };
            if let Some(i) = pos {
                self.0.courses[i] = course
            } else {
                self.0.courses.push(course)
            }
        } else if let Some(i) = pos {
            self.0.courses.remove(i);
        }
        self.retime()
    }
    pub fn retime(&mut self) -> Result<(), String> {
        let meta = &self.0.meta;
        if !meta.mondays.is_empty() {
            validate_weeks(&meta.mondays)?;
        }
        for times in meta.official.values().chain(&meta.custom) {
            validate_school_slots(times)?;
        }
        let fallback = store::default_slots();
        let primary = meta.custom.as_ref().or_else(|| {
            self.0
                .courses
                .first()
                .and_then(|c| meta.official.get(&c.info.campus))
        });
        let mixed = meta.custom.is_none() && self.campuses().len() > 1;
        self.0.slots = if mixed {
            fallback.clone()
        } else {
            match primary {
                Some(t) if t.len() == 12 => t
                    .chunks_exact(2)
                    .map(|p| (p[0].0, p[1].1, p[0].2.clone(), p[1].3.clone()))
                    .collect(),
                Some(t) => t.clone(),
                None => fallback.clone(),
            }
        };
        for (i, c) in self.0.courses.iter_mut().enumerate() {
            c.id = (i + 1) as i64;
            let times = meta.course_slots(c, &fallback);
            c.start_time = times[slot_index(times, c.start_section)?].2.clone();
            c.end_time = times[slot_index(times, c.end_section)?].3.clone();
        }
        Ok(())
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn sample() -> Preview {
        Preview::parse(&json!({"kbList":[{"kcmc":"示例","xqj":1,"jcs":"1-2","zcd":"1-2周","xqh_id":"3","xqmc":"校区","jxbsftkbj":"1","jxb_id":"example"}]})).unwrap()
    }
    #[test]
    fn campus_cache_and_break() {
        let mut p = sample();
        p.meta_mut().mondays = vec!["2026-08-31".into(), "2026-09-14".into()];
        let times = (1..=12)
            .map(|n| (n, n, format!("{:02}:10", 7 + n), format!("{:02}:50", 7 + n)))
            .collect();
        p.meta_mut().official.insert("3".into(), times);
        p.merge(None).unwrap();
        let mut p = Preview::decode(&p.encode().unwrap(), p.start().as_deref()).unwrap();
        assert_eq!(p.class_id(1).unwrap(), "example");
        p.0.now = date("2026-08-31").unwrap().and_hms_opt(9, 0, 0).unwrap();
        let v = p.0.view(Some(1)).unwrap();
        assert_eq!(v.section_times.len(), 6);
        assert_eq!(v.courses[0].course.end_time, "09:50");
        assert!(!v.courses[0].ongoing);
        p.0.now += Duration::days(7);
        assert_eq!(p.0.active_week(), None);
        assert_eq!(
            p.0.view(Some(2)).unwrap().dates[0].as_deref(),
            Some("2026-09-14")
        );
    }
    #[test]
    fn custom_course_and_legacy() {
        let p = sample();
        let payload = serde_json::to_string(&(p.courses(), Vec::<String>::new())).unwrap();
        let mut old = Preview::decode(&payload, Some("2026-08-31")).unwrap();
        assert!(old.meta().manual);
        assert!(old.edit(1, None).is_err());
        old.edit(
            0,
            Some(Edit {
                id: 0,
                name: "自习".into(),
                room: "".into(),
                teacher: "".into(),
                campus: "3".into(),
                day: 1,
                first: 1,
                last: 2,
                weeks: vec![1, 3],
            }),
        )
        .unwrap();
        let mut updated = sample();
        updated.merge(Some(&old)).unwrap();
        assert_eq!(updated.count(), 2);
        assert_eq!(updated.school_count(), 1);
        assert_eq!(updated.start(), old.start());
        assert!(updated.meta().changes.is_empty());
        updated.edit(2, None).unwrap();
        assert_eq!(updated.count(), 1);
    }
}
