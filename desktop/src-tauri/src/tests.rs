use super::*;
use serde_json::{json, Value};

const ODD: &str = include_str!("../../../shared/cases/odd-friday.json");
const TABLE: &str = include_str!("../../../shared/cases/timetable.json");

fn json_case(text: &str) -> Value {
    serde_json::from_str(text).unwrap()
}

fn fixture(text: &str) -> Value {
    let mut v = json_case(text);
    v["now"] = json!("2026-12-28T09:50");
    v
}

fn sample(v: &Value) -> Schedule {
    store::load(Path::new(":memory:"), &v.to_string(), false).unwrap()
}

#[test]
fn all_fields_from_shared_raw_persisted_in_order() {
    for text in [ODD, TABLE] {
        let v = fixture(text);
        let data = sample(&v);
        let fields: Vec<_> = data
            .courses
            .iter()
            .map(|c| {
                json!({
                    "name":c.name,"teacher":c.teacher,"room":c.room,"day_of_week":c.day_of_week,
                    "start_section":c.start_section,"end_section":c.end_section,"weeks":c.weeks
                })
            })
            .collect();
        assert_eq!(json!(fields), v["expected"]);
        assert_eq!(data.warnings.len(), usize::from(text == TABLE));
    }
}

#[test]
fn cross_year_visibility_and_conflicts() {
    for text in [ODD, TABLE] {
        let mut v = fixture(text);
        for check in json_case(text)["checks"].as_array().unwrap() {
            let d = check["date"].as_str().unwrap();
            v["now"] = json!(format!("{d}T09:50"));
            let week = sample(&v).view(None).unwrap();
            assert_eq!(json!(week.week), check["week"]);
            let day = date(d).unwrap().weekday().number_from_monday();
            assert_eq!(week.dates[day as usize - 1].as_deref(), Some(d));
            let today: Vec<_> = week
                .courses
                .iter()
                .filter(|c| c.course.day_of_week == day)
                .collect();
            if text == ODD {
                assert_eq!(json!(!week.courses.is_empty()), check["visible"]);
            } else {
                let names: Vec<_> = today.iter().map(|c| &c.course.name).collect();
                assert_eq!(json!(names), check["visible"]);
                let conflicts: Vec<_> = today
                    .iter()
                    .filter(|c| c.conflict)
                    .map(|c| &c.course.name)
                    .collect();
                let pairs = if conflicts.is_empty() {
                    json!([])
                } else {
                    json!([conflicts])
                };
                assert_eq!(pairs, check["conflicts"]);
            }
        }
    }
}

#[test]
fn next_and_breaks() {
    let mut v = fixture(TABLE);
    for check in json_case(TABLE)["nextChecks"].as_array().unwrap() {
        v["now"] = check["now"].clone();
        let next = sample(&v).next_course().unwrap();
        assert_eq!(
            json!(next.map(|n| json!({"name":n.name,"at":n.at}))),
            check["expected"]
        );
    }
    for (at, on) in [
        ("08:00", true),
        ("09:40", false),
        ("09:50", false),
        ("10:00", true),
        ("11:40", false),
    ] {
        v["now"] = json!(format!("2026-12-28T{at}"));
        let view = sample(&v).view(None).unwrap();
        let first = &view.courses[0];
        assert_eq!((first.start_row, first.end_row, first.ongoing), (0, 1, on));
        assert_eq!(view.courses[1].columns, 2);
        assert_ne!(view.courses[1].column, view.courses[2].column);
    }
}

#[test]
fn masks_merge_and_visual_overlap() {
    let mut v = fixture(TABLE);
    v["raw"]["kbList"] = json!([
        {"kcmc":" 课 ","xqj":1,"oldjc":5,"zcd":" 2-6 周（单），8周 "},
        {"kcmc":"课","xqj":1,"jcs":"1","oldzc":5},
        {"kcmc":"课","xqj":1,"jcs":"1","oldzc":5,"kch":"A"},
        {"kcmc":"课","xqj":1,"jcs":"1","oldzc":5,"jxbmc":"甲"},
        {"kcmc":"其他","xm":null,"xqj":1,"jcs":"2","oldzc":1}
    ]);
    let data = sample(&v);
    assert_eq!(data.courses.len(), 5);
    assert_eq!(data.courses[0].weeks, [1, 3, 5, 8]);
    assert_eq!(data.courses[0].end_section, 1);
    assert_eq!(data.courses[1].start_section, 3);
    let week = data.view(Some(1)).unwrap();
    assert!(week.courses[0].conflict);
    assert!(!week.courses[3].conflict);
    assert_eq!(week.courses[3].columns, 4);
}

#[test]
fn invalid_input_never_saves_partial_results() {
    let v = fixture(TABLE);
    let slots = sample(&v).slots;
    for entry in json_case(include_str!("../../../shared/cases/responses.json"))
        .as_array()
        .unwrap()
    {
        if let Some(raw) = entry.get("raw") {
            let result = parse::parse(raw, &slots);
            assert_eq!(result.is_err(), entry["expected"]["result"] == "invalid");
        }
    }
    for (key, bad) in [
        ("zcd", "1周,31周"),
        ("zcd", "2周(单)"),
        ("zcd", "1周,坏"),
        ("zcd", "4-1周"),
        ("oldjc", "32768"),
        ("jcs", "6-1"),
        ("jcs", "7-8"),
    ] {
        let mut raw = v["raw"].clone();
        raw["kbList"][1][key] = json!(bad);
        assert!(parse::parse(&raw, &slots).is_err());
    }
}

#[test]
fn missing_start_preterm_and_empty() {
    let mut v = fixture(ODD);
    v["now"] = json!("2026-08-30T12:00");
    assert_eq!(sample(&v).view(None).unwrap().current_week, None);
    v["start"] = Value::Null;
    let view = sample(&v).view(Some(3)).unwrap();
    assert!(view.next.is_none() && view.current_week.is_none());
    assert_eq!(view.courses.len(), 1);
    assert!(sample(&v).view(Some(30)).unwrap().courses.is_empty());
    v["raw"]["kbList"] = json!([]);
    assert!(sample(&v).view(Some(1)).unwrap().courses.is_empty());
}

#[test]
fn session_reuses_snapshot_and_replaces_it_only_on_success() {
    let folder = std::env::temp_dir().join(format!("demo-session-{}", std::process::id()));
    std::fs::create_dir(&folder).unwrap();
    let path = folder.join("demo.sqlite3");
    let mut session = DemoSession::default();
    let first = session.read(&path, None, false).unwrap();
    let id = first.courses[0].course.id;
    let saved = folder.join("saved");
    std::fs::rename(&path, &saved).unwrap();
    std::fs::create_dir(&path).unwrap();
    assert!(session.read(&path, None, true).is_err());
    for week in 1..=30 {
        let view = session.read(&path, Some(week), false).unwrap();
        assert_eq!(
            json!(view),
            json!(read_week(&saved, Some(week), false).unwrap())
        );
    }
    assert!(session.detail(id).is_ok());
    std::fs::remove_dir(&path).unwrap();
    std::fs::rename(&saved, &path).unwrap();
    session.read(&path, None, true).unwrap();
    assert!(session.detail(id).is_err());
    std::fs::remove_file(path).unwrap();
    std::fs::remove_dir(folder).unwrap();
}

#[test]
fn reopen_reset_and_rollback() {
    let path = std::env::temp_dir().join(format!(
        "timetable-test-{}-{}.sqlite",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos()
    ));
    let first = read_week(&path, None, false).unwrap();
    assert_eq!(first.week, 7);
    let id = first.courses[0].course.id;
    let mut bad = json_case(DEMO);
    bad["now"] = json!("bad");
    assert!(store::load(&path, &bad.to_string(), true).is_err());
    let reopened = store::load(&path, "invalid", false)
        .unwrap()
        .view(None)
        .unwrap();
    assert_eq!(json!(first), json!(reopened));
    assert_eq!(
        course_detail(&path, id).unwrap().name,
        first.courses[0].course.name
    );
    let reset = read_week(&path, None, true).unwrap();
    assert_eq!(first.courses.len(), reset.courses.len());
    assert!(course_detail(&path, id).is_err());
    rusqlite::Connection::open(&path)
        .unwrap()
        .execute_batch("PRAGMA user_version=2")
        .unwrap();
    assert!(read_week(&path, None, true).is_err());
    std::fs::remove_file(path).unwrap();
}

#[test]
fn demo_cards_and_next() {
    let view = read_week(Path::new(":memory:"), None, false).unwrap();
    assert_eq!(view.week, 7);
    assert_eq!(view.courses.len(), 21);
    assert_eq!(view.next.unwrap().name, "设计基础");
    let names = |pred: fn(&Card) -> bool| {
        view.courses
            .iter()
            .filter(|c| pred(c))
            .map(|c| c.course.name.as_str())
            .collect::<Vec<_>>()
    };
    assert_eq!(names(|c| c.ongoing), ["数据结构"]);
    assert_eq!(names(|c| c.conflict), ["创新实践", "摄影基础"]);
    assert!(read_week(Path::new(":memory:"), Some(17), false)
        .unwrap()
        .courses
        .is_empty());
}

#[test]
fn text_runs_and_invalid_responses() {
    let slots = sample(&fixture(TABLE)).slots;
    let mut raw = json!({"kbList":[
        {"kcmc":"课","xqj":1,"jcs":"1-2节，2-3节,4节","zcd":"1-4周（单周）","kch":12},
        {"kcmc":"课","xqj":1,"jcs":"1-4","zcd":"1-4周（双周）","kch":"12"}
    ]});
    let (courses, _) = parse::parse(&raw, &slots).unwrap();
    assert_eq!(courses.len(), 1);
    assert_eq!(courses[0].end_section, 4);
    assert_eq!(courses[0].weeks, [1, 2, 3, 4]);
    raw["error"] = Value::Null;
    assert!(parse::parse(&raw, &slots).is_err());
}
