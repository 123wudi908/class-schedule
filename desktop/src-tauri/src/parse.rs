use super::*;
use serde_json::Value;
use std::collections::BTreeSet;

fn field<'a>(row: &'a Value, name: &str) -> Result<&'a str, String> {
    match &row[name] {
        Value::Null => Ok(""),
        Value::String(s) => Ok(s.trim()),
        _ => Err(format!("{name} 类型错误")),
    }
}

fn numeric(row: &Value, name: &str) -> Result<String, String> {
    match &row[name] {
        Value::Number(n) if n.is_u64() => Ok(n.to_string()),
        _ => Ok(field(row, name)?.to_owned()),
    }
}

fn number(s: &str, max: u32) -> Option<u32> {
    if !s.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    s.parse().ok().filter(|n| *n <= max)
}

fn interval(s: &str, max: u32) -> Option<(u32, u32)> {
    let (a, b) = s.split_once('-').unwrap_or((s, s));
    let (a, b) = (number(a, max)?, number(b, max)?);
    (a > 0 && a <= b).then_some((a, b))
}

fn weeks(row: &Value) -> Result<Vec<u32>, String> {
    let text = field(row, "zcd")?
        .replace(char::is_whitespace, "")
        .replace('（', "(")
        .replace('）', ")")
        .replace("(单周)", "(单)")
        .replace("(双周)", "(双)")
        .replace('，', ",");
    if text.is_empty() {
        let mask = number(&numeric(row, "oldzc")?, (1 << 30) - 1)
            .filter(|n| *n > 0)
            .ok_or("oldzc 无效")?;
        return Ok((1..=30).filter(|n| mask & (1 << (*n - 1)) != 0).collect());
    }
    let mut out = BTreeSet::new();
    for piece in text.split(',') {
        let (part, parity) = if let Some(s) = piece.strip_suffix("(单)") {
            (s, Some(1))
        } else if let Some(s) = piece.strip_suffix("(双)") {
            (s, Some(0))
        } else {
            (piece, None)
        };
        let (a, b) =
            interval(part.strip_suffix('周').unwrap_or(part), 30).ok_or("zcd 周次格式错误")?;
        let mut days = (a..=b)
            .filter(|w| parity.is_none_or(|p| *w % 2 == p))
            .peekable();
        if days.peek().is_none() {
            return Err("zcd 无有效周".into());
        }
        out.extend(days);
    }
    Ok(out.into_iter().collect())
}

fn sections(
    row: &Value,
    warnings: &mut Vec<String>,
    index: usize,
) -> Result<Vec<(u32, u32)>, String> {
    let old = numeric(row, "oldjc")?;
    let mask = if old.is_empty() {
        0
    } else {
        number(&old, 32767).ok_or("oldjc 节次掩码无效")?
    };
    let mut text = numeric(row, "jcs")?;
    if mask == 0 && text.is_empty() {
        text = numeric(row, "jcor")?;
    }
    let mut ranges = Vec::new();
    if !text.is_empty() {
        for piece in text
            .replace(char::is_whitespace, "")
            .replace('，', ",")
            .split(',')
        {
            ranges.push(
                interval(piece.strip_suffix('节').unwrap_or(piece), 15)
                    .ok_or("jcs/jcor 节次无效")?,
            );
        }
        ranges.sort();
        let mut merged: Vec<(u32, u32)> = Vec::new();
        for (a, b) in ranges {
            if let Some((_, end)) = merged.last_mut().filter(|(_, end)| a <= *end + 1) {
                *end = (*end).max(b);
            } else {
                merged.push((a, b));
            }
        }
        ranges = merged;
    }
    if mask == 0 {
        if ranges.is_empty() {
            return Err("缺少节次".into());
        }
        return Ok(ranges);
    }
    let mut runs = Vec::new();
    let mut i = 1;
    while i <= 15 {
        if mask & (1 << (i - 1)) == 0 {
            i += 1;
            continue;
        }
        let a = i;
        while i < 15 && mask & (1 << i) != 0 {
            i += 1;
        }
        runs.push((a, i));
        i += 1;
    }
    if !ranges.is_empty() && ranges != runs {
        warnings.push(format!("第 {index} 条的节次有差异，已采用 oldjc"));
    }
    Ok(runs)
}

pub(super) fn parse(raw: &Value, slots: &[Slot]) -> Result<(Vec<Course>, Vec<String>), String> {
    let rows = raw
        .get("kbList")
        .and_then(Value::as_array)
        .ok_or("缺少有效的 kbList")?;
    if raw.get("success") == Some(&Value::Bool(false)) || raw.get("error").is_some() {
        return Err("课表返回错误".into());
    }
    let mut courses: Vec<Course> = Vec::new();
    let mut keys = Vec::new();
    let mut warnings = Vec::new();
    for (i, row) in rows.iter().enumerate() {
        let name = field(row, "kcmc")?;
        if name.is_empty() {
            return Err(format!("第 {} 条缺少 kcmc", i + 1));
        }
        let teacher = field(row, "xm")?;
        let room = field(row, "cdmc")?;
        let day = number(&numeric(row, "xqj")?, 7)
            .filter(|n| *n > 0)
            .ok_or("xqj 星期无效")?;
        let ws = weeks(row)?;
        let adjusted = numeric(row, "jxbsftkbj")? == "1";
        let info = Info {
            campus: numeric(row, "xqh_id")?,
            campus_name: field(row, "xqmc")?.into(),
            adjusted,
            class_id: if adjusted {
                numeric(row, "jxb_id")?
            } else {
                String::new()
            },
            personal: false,
        };
        for (a, b) in sections(row, &mut warnings, i + 1)? {
            let key = (
                name,
                teacher,
                room,
                day,
                a,
                b,
                field(row, "jxbmc")?,
                numeric(row, "kch")?,
                info.clone(),
            );
            if let Some(j) = keys.iter().position(|k| k == &key) {
                let all = &mut courses[j].weeks;
                all.extend_from_slice(&ws);
                all.sort_unstable();
                all.dedup();
            } else {
                let end = &slots[slot_index(slots, b)?];
                let start = &slots[slot_index(slots, a)?];
                keys.push(key);
                courses.push(Course {
                    info: info.clone(),
                    id: keys.len() as i64,
                    name: name.into(),
                    teacher: teacher.into(),
                    room: room.into(),
                    day_of_week: day,
                    start_section: a,
                    end_section: b,
                    weeks: ws.clone(),
                    start_time: start.2.clone(),
                    end_time: end.3.clone(),
                });
            }
        }
    }
    Ok((courses, warnings))
}
