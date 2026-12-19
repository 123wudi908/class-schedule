use super::*;
use rusqlite::{params, Connection, TransactionBehavior};
use serde_json::Value;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Demo {
    start: Option<String>,
    now: String,
    #[serde(default = "default_slots")]
    section_times: Vec<Slot>,
    raw: Value,
}

pub(super) fn default_slots() -> Vec<Slot> {
    [
        (1, 2, "08:20", "10:00"),
        (3, 4, "10:20", "12:00"),
        (5, 6, "14:30", "16:10"),
        (7, 8, "16:20", "18:00"),
        (9, 10, "19:00", "20:40"),
        (11, 12, "21:00", "22:40"),
    ]
    .into_iter()
    .map(|(a, b, start, end)| (a, b, start.into(), end.into()))
    .collect()
}

fn db(_: rusqlite::Error) -> String {
    "演示数据库读写失败，请检查磁盘空间和访问权限后重试".into()
}

fn import(tx: &Connection, input: &str) -> Result<(), String> {
    let demo: Demo = serde_json::from_str(input).map_err(|_| "演示配置或课表格式错误")?;
    start_date(demo.start.as_deref())?;
    validate_slots(&demo.section_times)?;
    let (courses, warnings) = parse::parse(&demo.raw, &demo.section_times)?;
    let slots = serde_json::to_string(&demo.section_times).map_err(|_| "作息保存失败")?;
    let notices = serde_json::to_string(&warnings).map_err(|_| "提醒保存失败")?;
    tx.execute_batch(
        "
        DELETE FROM course_week;
        DELETE FROM course;
        DELETE FROM demo;
    ",
    )
    .map_err(db)?;
    tx.execute(
        "INSERT INTO demo VALUES (1,?1,?2,?3,?4)",
        params![demo.start, demo.now, slots, notices],
    )
    .map_err(db)?;
    for c in courses {
        tx.execute(
            "INSERT INTO course (name,teacher,room,day_of_week,start_section,end_section)
            VALUES (?1,?2,?3,?4,?5,?6)",
            params![
                c.name,
                c.teacher,
                c.room,
                c.day_of_week,
                c.start_section,
                c.end_section
            ],
        )
        .map_err(db)?;
        let id = tx.last_insert_rowid();
        for week in c.weeks {
            tx.execute("INSERT INTO course_week VALUES (?1,?2)", params![id, week])
                .map_err(db)?;
        }
    }
    Ok(())
}

fn read(tx: &Connection) -> Result<Schedule, String> {
    let (start, now, times, notices): (Option<String>, String, String, String) = tx
        .query_row(
            "SELECT start,clock,slots,warnings FROM demo WHERE id=1",
            [],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
        )
        .map_err(db)?;
    let start = start_date(start.as_deref())?;
    let now = NaiveDateTime::parse_from_str(&now, STAMP).map_err(|_| "演示时钟格式错误")?;
    let slots: Vec<Slot> = serde_json::from_str(&times).map_err(|_| "作息读取失败")?;
    validate_slots(&slots)?;
    let warnings = serde_json::from_str(&notices).map_err(|_| "提醒读取失败")?;
    let mut courses = Vec::new();
    let mut query=tx.prepare("SELECT id,name,teacher,room,day_of_week,start_section,end_section FROM course ORDER BY id").map_err(db)?;
    let mut associations = tx
        .prepare("SELECT week FROM course_week WHERE course_id=?1 ORDER BY week")
        .map_err(db)?;
    let mut rows = query.query([]).map_err(db)?;
    while let Some(r) = rows.next().map_err(db)? {
        let id: i64 = r.get(0).map_err(db)?;
        let a = r.get(5).map_err(db)?;
        let b = r.get(6).map_err(db)?;
        let weeks: Vec<u32> = associations
            .query_map([id], |r| r.get(0))
            .map_err(db)?
            .collect::<rusqlite::Result<_>>()
            .map_err(db)?;
        if weeks.is_empty() {
            return Err("课程缺少关联周次".into());
        }
        courses.push(Course {
            info: Info::default(),
            id,
            name: r.get(1).map_err(db)?,
            teacher: r.get(2).map_err(db)?,
            room: r.get(3).map_err(db)?,
            day_of_week: r.get(4).map_err(db)?,
            start_section: a,
            end_section: b,
            weeks,
            start_time: slots[slot_index(&slots, a)?].2.clone(),
            end_time: slots[slot_index(&slots, b)?].3.clone(),
        });
    }
    Ok(Schedule {
        meta: Meta::default(),
        start,
        now,
        slots,
        courses,
        warnings,
    })
}

pub(super) fn load(path: &Path, input: &str, reset: bool) -> Result<Schedule, String> {
    let mut conn = Connection::open(path).map_err(db)?;
    conn.execute_batch("PRAGMA foreign_keys=ON").map_err(db)?;
    let tx = conn
        .transaction_with_behavior(TransactionBehavior::Immediate)
        .map_err(db)?;
    let version: i64 = tx
        .query_row("PRAGMA user_version", [], |r| r.get(0))
        .map_err(db)?;
    match version {
        0=>tx.execute_batch("
            CREATE TABLE demo(id INTEGER PRIMARY KEY CHECK(id=1),start TEXT,clock TEXT NOT NULL,slots TEXT NOT NULL,warnings TEXT NOT NULL);
            CREATE TABLE course(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL CHECK(length(name)>0),teacher TEXT NOT NULL,room TEXT NOT NULL,
                day_of_week INTEGER NOT NULL CHECK(day_of_week BETWEEN 1 AND 7),
                start_section INTEGER NOT NULL CHECK(start_section>=1),
                end_section INTEGER NOT NULL CHECK(end_section BETWEEN start_section AND 15)
            );
            CREATE TABLE course_week(
                course_id INTEGER NOT NULL REFERENCES course(id),week INTEGER NOT NULL CHECK(week BETWEEN 1 AND 30),
                PRIMARY KEY(course_id,week)
            );
            PRAGMA user_version=1;
        ").map_err(db)?,
        1=>(),
        _=>return Err("无法识别演示库版本，已停止写入".into())
    }
    if version == 0 || reset {
        import(&tx, input)?;
    }
    // 在提交前回读并校验，避免配置或时钟损坏时覆盖上次可用的数据。
    let schedule = read(&tx)?;
    tx.commit().map_err(db)?;
    Ok(schedule)
}
