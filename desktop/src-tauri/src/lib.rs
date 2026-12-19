mod school;
pub use school::*;
mod parse;
mod store;
#[cfg(test)]
mod tests;

use chrono::{Datelike, Duration, NaiveDate, NaiveDateTime, NaiveTime};
use serde::{Deserialize, Serialize};
use std::path::Path;

pub type Slot = (u32, u32, String, String);
const DEMO: &str = include_str!("../../../shared/demo/demo.json");
const STAMP: &str = "%Y-%m-%dT%H:%M";

#[derive(Serialize, Deserialize, Debug, Clone)]
#[serde(rename_all = "camelCase")]
pub struct Course {
    id: i64,
    #[serde(default)]
    pub info: Info,
    name: String,
    teacher: String,
    room: String,
    day_of_week: u32,
    start_section: u32,
    end_section: u32,
    weeks: Vec<u32>,
    start_time: String,
    end_time: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Card {
    #[serde(flatten)]
    course: Course,
    start_row: usize,
    end_row: usize,
    column: usize,
    columns: usize,
    stack: bool,
    conflict: bool,
    ongoing: bool,
}

#[derive(Serialize)]
struct Next {
    id: i64,
    name: String,
    at: String,
    room: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Week {
    week: u32,
    current_week: Option<u32>,
    now: String,
    dates: Vec<Option<String>>,
    section_times: Vec<Slot>,
    courses: Vec<Card>,
    next: Option<Next>,
    warnings: Vec<String>,
}

#[derive(Clone)]
struct Schedule {
    meta: Meta,
    start: Option<NaiveDate>,
    now: NaiveDateTime,
    slots: Vec<Slot>,
    courses: Vec<Course>,
    warnings: Vec<String>,
}

#[derive(Clone)]
pub struct Preview(Schedule);

impl Preview {
    pub fn default_slots() -> Vec<Slot> {
        store::default_slots()
    }
    pub fn slots(&self) -> &[Slot] {
        &self.0.slots
    }
    pub fn set_slots(&mut self, slots: Vec<Slot>) -> Result<(), String> {
        validate_school_slots(&slots)?;
        self.0.meta.custom = Some(slots);
        self.retime()?;
        Ok(())
    }
    pub fn parse(raw: &serde_json::Value) -> Result<Self, String> {
        let slots = store::default_slots();
        let (courses, warnings) = parse::parse(raw, &slots)?;
        Ok(Self(Schedule {
            meta: Meta::default(),
            start: None,
            now: school_now(),
            slots,
            courses,
            warnings,
        }))
    }

    // 只序列化已规范化的课程，不保存原始响应、系统时间或身份信息。
    pub fn encode(&self) -> Result<String, String> {
        serde_json::to_string(&(&self.0.courses, &self.0.warnings, &self.0.meta))
            .map_err(|_| "课程保存失败".into())
    }
    pub fn decode(payload: &str, start: Option<&str>) -> Result<Self, String> {
        let (mut courses, warnings, meta): (Vec<Course>, Vec<String>, Meta) =
            serde_json::from_str(payload)
                .or_else(|_| {
                    serde_json::from_str::<(Vec<Course>, Vec<String>)>(payload).map(|(c, w)| {
                        (
                            c,
                            w,
                            Meta {
                                manual: start.is_some(),
                                ..Default::default()
                            },
                        )
                    })
                })
                .map_err(|_| "本地课表格式异常")?;
        let slots = store::default_slots();
        for (i, c) in courses.iter_mut().enumerate() {
            if c.id != i as i64 + 1
                || c.name.trim().is_empty()
                || !(1..=7).contains(&c.day_of_week)
                || c.start_section > c.end_section
                || c.weeks.is_empty()
                || c.weeks.iter().any(|w| !(1..=30).contains(w))
            {
                return Err("本地课程数据异常".into());
            }
            c.start_time = slots[slot_index(&slots, c.start_section)?].2.clone();
            c.end_time = slots[slot_index(&slots, c.end_section)?].3.clone();
        }
        let mut data = Self(Schedule {
            meta: Meta::default(),
            start: None,
            now: school_now(),
            slots,
            courses,
            warnings,
        });
        data.0.start = start_date(start)?;
        data.0.meta = meta;
        data.retime()?;
        Ok(data)
    }
    pub fn count(&self) -> usize {
        self.0.courses.len()
    }
    pub fn start(&self) -> Option<String> {
        self.0.start.map(|d| d.to_string())
    }
    pub fn set_start(&mut self, start: Option<&str>) -> Result<(), String> {
        let d = start_date(start)?;
        if d.is_some_and(|date| !(1900..=2200).contains(&date.year())) {
            return Err("请检查开学年份".into());
        }
        self.0.meta.manual = d.is_some();
        self.0.start = d.or_else(|| self.0.meta.monday(1));
        Ok(())
    }
    pub fn view(&mut self, week: Option<u32>) -> Result<Week, String> {
        self.0.now = school_now();
        let current = self.0.active_week();
        let week = week.filter(|w| *w <= self.0.meta.last());
        self.0
            .view(week.or(current.filter(|w| *w <= 30)).or(Some(1)))
    }
}

fn slot_index(slots: &[Slot], section: u32) -> Result<usize, String> {
    slots
        .iter()
        .position(|s| (s.0..=s.1).contains(&section))
        .ok_or_else(|| "作息未覆盖课程节次".into())
}

fn time(s: &str) -> Result<NaiveTime, String> {
    NaiveTime::parse_from_str(s, "%H:%M")
        .ok()
        .filter(|_| s.len() == 5)
        .ok_or_else(|| "作息时间格式错误".into())
}

fn validate_slots(slots: &[Slot]) -> Result<(), String> {
    let mut last = 0;
    let mut previous = NaiveTime::MIN;
    if slots.is_empty() {
        return Err("缺少作息".into());
    }
    for (a, b, start, end) in slots {
        let (from, to) = (time(start)?, time(end)?);
        if *a != last + 1 || a > b || *b > 15 || from >= to || previous > from {
            return Err("作息节次或时段有误".into());
        }
        last = *b;
        previous = to;
    }
    Ok(())
}

fn date(s: &str) -> Result<NaiveDate, String> {
    NaiveDate::parse_from_str(s, "%Y-%m-%d").map_err(|_| "日期格式错误".into())
}

fn start_date(s: Option<&str>) -> Result<Option<NaiveDate>, String> {
    let start = s.map(date).transpose()?;
    if start.is_some_and(|d| d.weekday() != chrono::Weekday::Mon) {
        return Err("开学日必须是周一".into());
    }
    Ok(start)
}

fn current_week(start: Option<NaiveDate>, today: NaiveDate) -> Option<u32> {
    let days = (today - start?).num_days();
    (days >= 0).then(|| (days / 7 + 1) as u32)
}

fn day_at(start: NaiveDate, week: u32, day: u32) -> NaiveDate {
    start + Duration::days(i64::from((week - 1) * 7 + day - 1))
}

impl Schedule {
    fn next_course(&self) -> Result<Option<Next>, String> {
        let Some(start) = self.start else {
            return Ok(None);
        };
        let mut earliest = None;
        let mut candidate = None;
        for course in &self.courses {
            let start_time = time(&course.start_time)?;
            for &week in &course.weeks {
                let at = self
                    .day(start, week, course.day_of_week)
                    .and_time(start_time);
                if at > self.now && earliest.is_none_or(|t| at < t) {
                    earliest = Some(at);
                    candidate = Some(Next {
                        id: course.id,
                        name: course.name.clone(),
                        room: course.room.clone(),
                        at: at.format(STAMP).to_string(),
                    });
                }
            }
        }
        Ok(candidate)
    }

    fn view(&self, requested: Option<u32>) -> Result<Week, String> {
        let current = self.active_week();
        let week = requested.or(current).unwrap_or(1);
        if !(1..=30).contains(&week) {
            return Err("请浏览第 1 至 30 周".into());
        }
        let dates = (1..=7)
            .map(|day| self.start.map(|s| self.day(s, week, day).to_string()))
            .collect();
        let mut cards = Vec::new();
        for c in &self.courses {
            if !c.weeks.contains(&week) {
                continue;
            }
            let start_row = slot_index(&self.slots, c.start_section)?;
            let end_row = slot_index(&self.slots, c.end_section)?;
            let mut ongoing = false;
            if current == Some(week) && self.now.weekday().number_from_monday() == c.day_of_week {
                for slot in self
                    .meta
                    .course_slots(c, &self.slots)
                    .iter()
                    .filter(|t| t.1 >= c.start_section && t.0 <= c.end_section)
                {
                    ongoing |= (time(&slot.2)?..time(&slot.3)?).contains(&self.now.time());
                }
            }
            cards.push(Card {
                course: c.clone(),
                start_row,
                end_row,
                column: 0,
                columns: 1,
                stack: false,
                conflict: false,
                ongoing,
            });
        }
        layout(&mut cards);
        Ok(Week {
            week,
            current_week: current,
            dates,
            courses: cards,
            now: self.now.format(STAMP).to_string(),
            next: self.next_course()?,
            section_times: self.slots.clone(),
            warnings: self.warnings.clone(),
        })
    }
}

// 对每个星期几的连续重叠组独立分栏。视觉重叠与实际节次冲突分开判断。
fn layout(cards: &mut [Card]) {
    let mut sorted: Vec<_> = cards.iter_mut().collect();
    sorted.sort_by_key(|c| {
        (
            c.course.day_of_week,
            c.start_row,
            std::cmp::Reverse(c.end_row),
        )
    });
    let mut rest = sorted.as_mut_slice();
    while !rest.is_empty() {
        let mut end = rest[0].end_row;
        let mut count = 1;
        while count < rest.len()
            && rest[count].course.day_of_week == rest[0].course.day_of_week
            && rest[count].start_row <= end
        {
            end = end.max(rest[count].end_row);
            count += 1;
        }
        let (group, tail) = rest.split_at_mut(count);
        let mut occupied = Vec::new();
        for i in 0..group.len() {
            let (prev, curr) = group.split_at_mut(i);
            let c = &mut curr[0];
            for p in prev {
                if p.course.end_section >= c.course.start_section
                    && c.course.end_section >= p.course.start_section
                {
                    p.conflict = true;
                    c.conflict = true;
                }
            }
            let col = occupied
                .iter()
                .position(|last| *last < c.start_row)
                .unwrap_or(occupied.len());
            if col == occupied.len() {
                occupied.push(c.end_row)
            } else {
                occupied[col] = c.end_row
            }
            c.column = col;
        }
        let stack = occupied.len() > 1 && group.iter().all(|c| c.start_row == c.end_row);
        for c in group {
            c.stack = stack;
            c.columns = occupied.len();
        }
        rest = tail;
    }
}

// 仅缓存当前窗口的演示快照，不持有连接。重置成功后整体替换。
#[derive(Default)]
pub struct DemoSession(Option<Schedule>);

impl DemoSession {
    pub fn read(&mut self, path: &Path, week: Option<u32>, reset: bool) -> Result<Week, String> {
        if reset || self.0.is_none() {
            if let Some(dir) = path.parent().filter(|d| !d.as_os_str().is_empty()) {
                std::fs::create_dir_all(dir).map_err(|_| "无法创建预览版数据目录")?;
            }
            self.0 = Some(store::load(path, DEMO, reset)?);
        }
        self.0.as_ref().unwrap().view(week)
    }

    pub fn detail(&self, id: i64) -> Result<Course, String> {
        self.0
            .as_ref()
            .and_then(|s| s.courses.iter().find(|c| c.id == id))
            .cloned()
            .ok_or_else(|| "课程已变更，请重新打开".into())
    }
}

pub fn read_week(path: &Path, week: Option<u32>, reset: bool) -> Result<Week, String> {
    DemoSession::default().read(path, week, reset)
}

#[cfg(test)]
fn course_detail(path: &Path, id: i64) -> Result<Course, String> {
    DemoSession(Some(store::load(path, DEMO, false)?)).detail(id)
}
