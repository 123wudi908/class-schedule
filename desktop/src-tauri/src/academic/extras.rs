use super::*;
use chrono::{Duration as Days, NaiveDate};
use serde_json::Value;
use timetable_preview::{validate_school_slots, validate_weeks, Exam, Slot};

fn value(v: &Value, k: &str) -> String {
    match &v[k] {
        Value::String(s) => s.trim().to_owned(),
        Value::Number(n) => n.to_string(),
        _ => String::new(),
    }
}
fn weeks(rows: &[Value]) -> Option<Vec<String>> {
    if !(1..=30).contains(&rows.len()) {
        return None;
    }
    let mut dates = vec![String::new(); rows.len()];
    for row in rows {
        let index = value(row, "zs").parse::<usize>().ok()?.checked_sub(1)?;
        let range = value(row, "rq");
        let (a, b) = range.split_once('/')?;
        let first = a.parse::<NaiveDate>().ok()?;
        if first.checked_add_signed(Days::days(6))? != b.parse::<NaiveDate>().ok()? {
            return None;
        }
        *dates.get_mut(index)? = a.to_owned();
    }
    validate_weeks(&dates).ok()?;
    Some(dates)
}
fn slots(rows: &[Value]) -> Option<Vec<Slot>> {
    if rows.len() != 12 {
        return None;
    }
    let mut times = Vec::new();
    for row in rows {
        let n = value(row, "jcmc").parse::<u32>().ok()?;
        times.push((n, n, value(row, "qssj"), value(row, "jssj")));
    }
    times.sort_by_key(|s| s.0);
    validate_school_slots(&times).ok()?;
    Some(times)
}
async fn post(client: &Client, path: &str, referer: &str, params: &str) -> Result<String, String> {
    let uri = format!("https://jw.unn.edu.cn/{path}");
    let res = send(
        || {
            client
                .post(&uri)
                .header(header::REFERER, referer)
                .header("X-Requested-With", "XMLHttpRequest")
                .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded")
                .body(params.to_owned())
        },
        false,
    )
    .await?;
    let bytes = read(res).await?;
    Ok(std::str::from_utf8(&bytes)
        .map_err(|_| "教务响应编码异常")?
        .trim_start_matches('\u{feff}')
        .trim()
        .to_owned())
}
async fn rows(client: &Client, path: &str, referer: &str, form: &str) -> Option<Vec<Value>> {
    let body = tokio::time::timeout(Duration::from_secs(6), post(client, path, referer, form))
        .await
        .ok()?
        .ok()?;
    serde_json::from_str(&body).ok()
}
pub(crate) async fn enrich(client: &Client, term: Term, data: &mut Preview) {
    let q = format!("xnm={}&xqm={}", term.year, term.term);
    let reference =
        "https://jw.unn.edu.cn/kbcx/xskbcxZccx_cxXskbcxIndex.html?gnmkdm=N2154&layout=default";
    let mut notes = vec![];
    match rows(client, "kbcx/xskbcxZccx_cxZcByXnxq.html", reference, &q)
        .await
        .and_then(|v| weeks(&v))
    {
        Some(dates) => data.meta_mut().mondays = dates,
        None => notes.push("本次未同步校历"),
    }
    for id in data.campuses() {
        if id.is_empty() {
            notes.push("部分课程未提供校区");
            continue;
        }
        let encoded: String = reqwest::Url::parse("https://jw.unn.edu.cn/")
            .unwrap()
            .query_pairs_mut()
            .append_pair("xqh_id", &id)
            .finish()
            .query()
            .unwrap()
            .into();
        match rows(
            client,
            "kbcx/xskbcx_cxRjc.html",
            PAGE,
            &format!("{q}&{encoded}"),
        )
        .await
        .and_then(|v| slots(&v))
        {
            Some(t) => {
                data.meta_mut().official.insert(id, t);
            }
            None => notes.push("部分作息未同步"),
        }
    }
    notes.dedup();
    data.meta_mut().note = notes.join(" · ");
}
fn exam(row: &Value, t: Term) -> Result<Exam, String> {
    let name = value(row, "kcmc");
    let time = value(row, "kssj");
    if name.is_empty()
        || time.is_empty()
        || [("xnm", t.year), ("xqm", t.term)]
            .iter()
            .any(|(k, n)| !value(row, k).is_empty() && value(row, k) != n.to_string())
    {
        return Err("考试信息不完整或学期不符".into());
    }
    let at = regex::Regex::new(r"(\d{4}-\d{2}-\d{2})[^\d]+(\d{1,2}:\d{2})")
        .unwrap()
        .captures(&time)
        .and_then(|c| {
            chrono::NaiveDateTime::parse_from_str(&format!("{}T{}", &c[1], &c[2]), "%Y-%m-%dT%H:%M")
                .ok()
        })
        .map(|d| d.format("%Y-%m-%dT%H:%M").to_string());
    let note = ["cdxqmc", "ksmc", "bz"]
        .map(|k| value(row, k))
        .into_iter()
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" · ");
    Ok(Exam {
        name,
        time,
        room: value(row, "cdmc"),
        at,
        note,
    })
}
pub(crate) async fn exams(client: &Client, t: Term) -> Result<Vec<Exam>, String> {
    let page = "https://jw.unn.edu.cn/kwgl/kscx_cxXsksxxIndex.html?gnmkdm=N358105&layout=default";
    let response =
        read(send(|| client.get(page).header(header::REFERER, INDEX), false).await?).await?;
    let html = String::from_utf8_lossy(&response);
    check_html(&html)?;
    if !html.contains("考试") {
        return Err("考试页面不可用".into());
    }
    let mut list = Vec::new();
    for p in 1..=10 {
        let form=format!("xnm={}&xqm={}&queryModel.showCount=100&queryModel.currentPage={p}&queryModel.sortName=&queryModel.sortOrder=asc",t.year,t.term);
        let text = post(
            client,
            "kwgl/kscx_cxXsksxxIndex.html?doType=query&gnmkdm=N358105",
            page,
            &form,
        )
        .await?;
        let json: Value = serde_json::from_str(&text).map_err(|_| "未收到考试列表")?;
        let count = value(&json, "totalResult")
            .parse::<usize>()
            .map_err(|_| "考试总数不明")?;
        let items = json["items"].as_array().ok_or("考试列表异常")?;
        for r in items {
            list.push(exam(r, t)?)
        }
        if list.len() == count {
            list.sort_by_key(|x| x.at.clone());
            return Ok(list);
        }
        if items.is_empty() || list.len() > count {
            break;
        }
    }
    Err("考试列表不完整，保留原记录".into())
}
fn records(body: &str) -> Result<Vec<String>, String> {
    let marker = regex::Regex::new(r"\b(?:var|let|const)\s+modelList\s*=\s*(?:eval\s*\(\s*)?")
        .unwrap()
        .find(body)
        .ok_or("暂无调课记录")?;
    let mut stream =
        serde_json::Deserializer::from_str(&body[marker.end()..]).into_iter::<Vec<Value>>();
    let data = stream
        .next()
        .and_then(Result::ok)
        .filter(|s| !s.is_empty())
        .ok_or("调课记录不完整")?;
    Ok(data
        .iter()
        .map(|r| {
            let line = |key: &str| {
                ["zcd", "xqj", "jc", "cdmc", "jsxm"]
                    .iter()
                    .map(|k| {
                        let v = value(r, &format!("{key}{k}"));
                        match *k {
                            "xqj" if v.parse::<u8>().is_ok() => format!("周{v}"),
                            "jc" if !v.is_empty() && !v.contains('节') => format!("{v}节"),
                            _ => v,
                        }
                    })
                    .filter(|s| !s.is_empty())
                    .collect::<Vec<_>>()
                    .join("  ")
            };
            format!(
                "{}\n原  {}\n现  {}\n{} {}",
                value(r, "tklxmc"),
                line("y"),
                line("x"),
                value(r, "tkyy"),
                value(r, "tksm")
            )
            .trim()
            .to_owned()
        })
        .collect())
}
pub(crate) async fn adjustment(client: &Client, id: String) -> Result<Vec<String>, String> {
    let mut uri = Url::parse(PAGE).unwrap();
    uri.set_query(None);
    uri.query_pairs_mut().append_pair("jxb_id", &id);
    records(
        &post(
            client,
            "kbdy/xskbdy_cxJxbtkjlView.html?gnmkdm=N253508",
            PAGE,
            uri.query().unwrap(),
        )
        .await?,
    )
}
#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    #[test]
    fn calendar() {
        assert_eq!(
            weeks(&[json!({"zs":"1","rq":"2026-08-31/2026-09-06"})]).unwrap(),
            ["2026-08-31"]
        );
        assert!(weeks(&[json!({"zs":"1","rq":"2026-08-31/2026-09-05"})]).is_none());
        assert!(slots(&[]).is_none());
    }
    #[test]
    fn school_details() {
        let e = exam(
            &json!({"kcmc":"示例","kssj":"2026-12-22(09:00-11:00)","xqm":"3"}),
            Term {
                year: 2026,
                term: 3,
            },
        )
        .unwrap();
        assert_eq!(e.at.unwrap(), "2026-12-22T09:00");
        assert!(records(
            r#"<script>var modelList = eval([{"ycdmc":"甲","xcdmc":"乙"}]);</script>"#
        )
        .unwrap()[0]
            .contains("现  乙"));
    }
}
