#[path = "extras.rs"]
pub(super) mod extras;
use super::{Options, Term, EXPIRED};
use chrono::{Datelike, Local};
use dom_query::Document;
use reqwest::{header, Client, RequestBuilder, Response, Url};
use timetable_preview::Preview;
use tokio::time::{sleep, Duration};

const ENTRY: &str = "https://jw.unn.edu.cn/sso/jziotlogin";
const INDEX: &str = "https://jw.unn.edu.cn/xtgl/index_initMenu.html?jsdm=xs";
const PAGE: &str =
    "https://jw.unn.edu.cn/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N253508&layout=default";
const TABLE: &str = "https://jw.unn.edu.cn/kbcx/xskbcx_cxXsgrkb.html";
const OFFLINE: &str = "网络连接失败，请检查网络后重试";
pub(super) const TIMEOUT: &str = "教务请求超时，请稍后重试";
const SERVICE: &str = "教务系统暂不可用或正在维护";
const TERM: &str = "学校未提供可用的学年学期，请稍后重试";

fn transport(timeout: bool) -> String {
    if timeout { TIMEOUT } else { OFFLINE }.into()
}

async fn send(build: impl Fn() -> RequestBuilder, retry: bool) -> Result<Response, String> {
    let mut result = build().send().await;
    if retry
        && result
            .as_ref()
            .is_err_and(|e| e.is_connect() || e.is_timeout())
    {
        sleep(Duration::from_millis(500)).await;
        result = build().send().await
    }
    let r = result.map_err(|e| transport(e.is_timeout()))?;
    match r.status().as_u16() {
        200 | 301 | 302 | 303 | 307 | 308 => Ok(r),
        401 if r.url().host_str() == Some("authserver.unn.edu.cn") => Err(EXPIRED.into()),
        401 => Err(SERVICE.into()),
        403 => Err("学校未授权当前账号访问个人课表".into()),
        404 => Err("未找到教务课表服务".into()),
        _ => Err(SERVICE.into()),
    }
}
fn redirect(r: &Response) -> Result<Url, String> {
    let target = r
        .headers()
        .get(header::LOCATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|v| r.url().join(v).ok())
        .ok_or(SERVICE)?;
    if target.scheme() != "https"
        || target.port().is_some()
        || !target.username().is_empty()
        || target.password().is_some()
        || !matches!(
            (target.host_str(), target.path()),
            (Some("authserver.unn.edu.cn"), "/authserver/login")
                | (
                    Some("jw.unn.edu.cn"),
                    "/sso/jziotlogin"
                        | "/ticketlogin"
                        | "/xtgl/index_initMenu.html"
                        | "/xtgl/login_slogin.html"
                )
        )
    {
        return Err("学校认证跳转地址不受支持".into());
    }
    Ok(target)
}

async fn read(mut r: Response) -> Result<Vec<u8>, String> {
    if r.status().is_redirection() {
        let to = redirect(&r)?;
        return Err(if to.path().contains("login") {
            EXPIRED
        } else {
            SERVICE
        }
        .into());
    }
    let mut body = Vec::new();
    while let Some(part) = r.chunk().await.map_err(|e| transport(e.is_timeout()))? {
        if body.len() + part.len() > 4 * 1024 * 1024 {
            return Err("教务响应过大，已停止处理".into());
        }
        body.extend(part)
    }
    Ok(body)
}

fn check_html(html: &str) -> Result<(), String> {
    if html.contains("正在维护") || html.contains("系统维护") {
        return Err(SERVICE.into());
    }
    if html.contains("统一身份认证登录")
        || html.contains("login_slogin")
        || Document::from(html)
            .select("input[type=password],form#casLoginForm,form#loginForm")
            .exists()
    {
        return Err(EXPIRED.into());
    }
    Ok(())
}
pub(super) async fn enter(client: &Client) -> Result<(), String> {
    let mut u = Url::parse(ENTRY).unwrap();
    for _ in 0..10 {
        // 正常 SSO 会经登录入口再次跳转。仅最终落到登录表单才判失效。
        let r = send(|| client.get(u.clone()), u.as_str() == ENTRY).await?;
        if r.status().is_redirection() {
            u = redirect(&r)?;
            continue;
        }
        if u.host_str() == Some("jw.unn.edu.cn") && u.path() == "/xtgl/index_initMenu.html" {
            return Ok(());
        }
        let body = read(r).await?;
        let html = String::from_utf8_lossy(&body);
        if let Err(e) = check_html(&html) {
            if e == EXPIRED && u.host_str() != Some("authserver.unn.edu.cn") {
                return Err(SERVICE.into());
            }
            return Err(e);
        }
        return Err("教务单点登录未完成，请核对学校授权".into());
    }
    Err("教务登录跳转次数过多".into())
}

fn options(html: &str) -> Result<Options, String> {
    let doc = Document::from(html);
    let values = |selector: &str, years: bool| {
        let mut choices = vec![];
        let mut marked = vec![];
        for item in doc.select(selector).iter() {
            let Some(v) = item.attr("value") else {
                continue;
            };
            let Ok(n) = v.trim().parse::<u32>() else {
                continue;
            };
            if item.has_attr("disabled")
                || if years {
                    !(1900..=2199).contains(&n)
                } else {
                    !matches!(n, 3 | 12)
                }
            {
                continue;
            }
            if !choices.contains(&n) {
                choices.push(n)
            }
            if item.has_attr("selected") {
                marked.push(n)
            }
        }
        (
            choices,
            if marked.len() == 1 {
                marked.first().copied()
            } else {
                None
            },
        )
    };
    let (years, y) = values("select#xnm option, select[name=xnm] option", true);
    let (terms, t) = values("select#xqm option, select[name=xqm] option", false);
    if years.is_empty() || terms.is_empty() {
        check_html(html)?;
        return Err(TERM.into());
    }
    let marked = y.zip(t).map(|(year, term)| Term { year, term });
    let today = Local::now();
    let year = today.year() as u32;
    // 只作提示。假期和学期交界不自动选中任何学期。
    let suggested = match today.month() {
        3..=6 => Some(Term {
            year: year - 1,
            term: 12,
        }),
        10..=12 => Some(Term { year, term: 3 }),
        _ => None,
    };
    Ok(Options {
        years,
        terms,
        marked,
        suggested,
    })
}
pub(super) async fn terms(client: &Client) -> Result<Options, String> {
    enter(client).await?;
    let result = read(send(|| client.get(PAGE).header(header::REFERER, INDEX), true).await?).await;
    result
        .and_then(|bytes| options(&String::from_utf8_lossy(&bytes)))
        .map_err(|e| if e == EXPIRED { SERVICE.into() } else { e })
}

pub(super) fn parse(bytes: &[u8], term: Term) -> Result<(String, Preview), String> {
    let text = std::str::from_utf8(bytes)
        .map_err(|_| "课表响应编码异常")?
        .trim_start_matches('\u{feff}')
        .trim();
    if text.starts_with('<') {
        check_html(text)?;
        return Err("教务返回了网页，未收到课表数据".into());
    }
    let raw: serde_json::Value = serde_json::from_str(text).map_err(|_| "教务响应不是有效 JSON")?;
    if raw
        .get("success")
        .is_some_and(|v| v == false || v == "false")
        || raw.get("error").is_some()
    {
        return Err("教务系统拒绝了课表查询，请核对学期".into());
    }
    let rows = raw["kbList"].as_array().ok_or("教务响应缺少有效课程列表")?;
    for row in std::iter::once(&raw).chain(rows) {
        for (field, expected) in [("xnm", term.year), ("xqm", term.term)] {
            if let Some(v) = row.get(field).filter(|v| !v.is_null() && *v != "") {
                if v.as_u64() != Some(expected as u64)
                    && v.as_str() != Some(expected.to_string().as_str())
                {
                    return Err("返回课程的学期与所选学期不符".into());
                }
            }
        }
    }
    for (field, n) in [("XNM", term.year), ("XQM", term.term)] {
        let v = &raw["xsxx"][field];
        if !v.is_null()
            && *v != ""
            && v.as_u64() != Some(n.into())
            && v.as_str() != Some(&n.to_string())
        {
            return Err("返回的学生学期不符".into());
        }
    }
    let data = Preview::parse(&raw).map_err(|e| format!("课程数据异常，未替换课表：{e}"))?;
    let id = match &raw["xsxx"]["XH"] {
        serde_json::Value::String(s) => s.trim().to_owned(),
        v => v.as_u64().unwrap_or_default().to_string(),
    };
    if id == "0"
        || id.is_empty()
        || id.len() > 64
        || !id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
    {
        return Err("无法确认教务账号，未替换课表".into());
    }
    use sha2::{Digest, Sha256};
    let key = Sha256::digest(format!("jw.unn.edu.cn:{id}"))
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect();
    Ok((key, data))
}
pub(super) async fn fetch(client: &Client, term: Term) -> Result<(String, Preview), String> {
    // 只读本人课表。表单参数均为已核对的数字和固定值。
    let form = format!(
        "xnm={}&xqm={}&kzlx=ck&xsdm=&kclbdm=&kclxdm=",
        term.year, term.term
    );
    let res = send(
        || {
            client
                .post(TABLE)
                .header(header::REFERER, PAGE)
                .header("X-Requested-With", "XMLHttpRequest")
                .header(header::CONTENT_TYPE, "application/x-www-form-urlencoded")
                .body(form.clone())
        },
        true,
    )
    .await?;
    parse(&read(res).await?, term)
}

#[cfg(test)]
mod tests {
    use super::*;
    const T: Term = Term {
        year: 2026,
        term: 3,
    };
    #[test]
    fn school_options() {
        let o=options("<select id=xnm><option value=2025><option selected value='2026'></select><select id=xqm><option value=3 selected><option value=12><option value=16></select>").unwrap();
        assert_eq!(o.marked, Some(T));
        assert_eq!(o.terms, [3, 12]);
        assert!(!o.supports(Term { year: 2024, ..T }));
        assert!(options("<html>系统维护</html>").is_err());
    }
    #[test]
    fn guarded_responses() {
        assert_ne!(transport(true), transport(false));
        assert_eq!(
            parse(b"<form><input type=password></form>", T)
                .err()
                .unwrap(),
            EXPIRED
        );
        for data in [
            r#"{}"#,
            "invalid",
            r#"{"kbList":[{}]}"#,
            r#"{"kbList":[],"xnm":2025}"#,
            r#"{"success":false,"kbList":[]}"#,
        ] {
            assert!(parse(data.as_bytes(), T).is_err())
        }
        assert!(parse(br#"{"kbList":[]}"#, T).is_err());
        assert_eq!(
            parse(br#"{"xsxx":{"XH":"test"},"kbList":[]}"#, T)
                .unwrap()
                .1
                .count(),
            0
        );
    }
    #[test]
    fn normalized_personal_week() {
        let mut data: serde_json::Value =
            serde_json::from_str(include_str!("../../../../shared/cases/timetable.json")).unwrap();
        data["raw"]["xsxx"] = serde_json::json!({"XH":"test"});
        let (_, mut p) = parse(data["raw"].to_string().as_bytes(), T).unwrap();
        let w = serde_json::to_value(p.view(Some(2)).unwrap()).unwrap();
        assert!(w["next"].is_null() && w["dates"][0].is_null());
        assert_eq!(w["courses"].as_array().unwrap().len(), 4);
        assert!(p.set_start(Some("2026-12-22")).is_err());
        p.set_start(Some("2026-12-21")).unwrap();
        assert_eq!(
            serde_json::to_value(p.view(Some(2)).unwrap()).unwrap()["dates"][6],
            "2027-01-03"
        );
        let (_,p) = parse(
            r#"{"xsxx":{"XH":"test"},"kbList":[{"kcmc":"甲","xqj":7,"oldjc":5,"zcd":"1-6周(单)"}]}"#.as_bytes(),
            T,
        )
        .unwrap();
        assert_eq!(p.count(), 2)
    }
}
