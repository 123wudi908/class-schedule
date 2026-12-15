use super::{
    client::*,
    Phase::{self, *},
};
use base64::prelude::*;
use regex::Regex;
use reqwest::Url;
use std::{
    sync::LazyLock,
    time::{Duration, SystemTime, UNIX_EPOCH},
};
use tokio::time::{sleep, timeout};

const COMBINED: &str = "https://authserver.unn.edu.cn/authserver/combinedLogin.do?type=weixin";
const SERVICE: &str = "https://ehall.unn.edu.cn/login";
#[cfg(not(test))]
const GAP: Duration = Duration::from_millis(600);
#[cfg(test)]
const GAP: Duration = Duration::ZERO;

async fn request(
    net: &mut impl Transport,
    u: &Url,
    referer: Option<&str>,
    retry: bool,
) -> Result<Reply, Phase> {
    let mut result = net.get(u, referer).await;
    if retry && matches!(result, Err(NetworkError)) {
        sleep(GAP).await;
        result = net.get(u, referer).await;
    }
    let r = result?;
    match r.status {
        200 | 301 | 302 | 303 | 307 | 308 => Ok(r),
        401 | 403 => Err(Failed),
        _ => Err(ServerError),
    }
}
fn location(r: &Reply, base: &Url) -> Result<Url, Phase> {
    if r.status == 200 {
        return Err(Failed);
    }
    base.join(r.location.as_deref().ok_or(ServerError)?)
        .map_err(|_| ServerError)
}
fn value(u: &Url, name: &str) -> Result<String, Phase> {
    let mut values = u.query_pairs().filter(|(key, _)| key == name);
    let (_, v) = values.next().ok_or(Failed)?;
    if v.trim().is_empty() || values.next().is_some() {
        return Err(Failed);
    }
    Ok(v.into_owned())
}
fn body(r: Reply) -> Result<Vec<u8>, Phase> {
    if r.status != 200 {
        return Err(ServerError);
    }
    Ok(r.body)
}
async fn prepare(net: &mut impl Transport) -> Result<(String, String, String), Phase> {
    body(request(net, &url(LOGIN)?, None, true).await?)?;
    let u = url(COMBINED)?;
    let redirect = request(net, &u, None, true).await?;
    if redirect.status != 302 {
        return Err(ServerError);
    }
    let page = location(&redirect, &u)?;
    if !same_endpoint(&page, CONNECT) {
        return Err(Failed);
    }
    let state = value(&page, "state")?;
    if !same_endpoint(&url(&value(&page, "redirect_uri")?)?, CALLBACK) {
        return Err(Failed);
    }
    let html = body(request(net, &page, Some(LOGIN), true).await?)?;
    static UUID: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r#"connect/qrcode/([A-Za-z0-9_=-]{1,256})["'?<\s]"#).unwrap());
    let uuid = UUID
        .captures(&String::from_utf8_lossy(&html))
        .ok_or(ServerError)?[1]
        .to_owned();
    let image = url(&format!("https://open.weixin.qq.com/connect/qrcode/{uuid}"))?;
    let bytes = body(request(net, &image, None, true).await?)?;
    let format = if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        "png"
    } else if bytes.starts_with(b"\xff\xd8\xff") {
        "jpeg"
    } else {
        return Err(ServerError);
    };
    Ok((
        uuid,
        state,
        format!(
            "data:image/{format};base64,{}",
            BASE64_STANDARD.encode(bytes)
        ),
    ))
}

fn parse_poll(bytes: &[u8]) -> Result<(Phase, String), Phase> {
    static STATUS: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"\bwx_errcode\s*=\s*(\d+)\b").unwrap());
    static CODE: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r#"\bwx_code\s*=\s*['"]([A-Za-z0-9_-]+)['"]"#).unwrap());
    let text = std::str::from_utf8(bytes).map_err(|_| ServerError)?;
    let phase = match &STATUS.captures(text).ok_or(ServerError)?[1] {
        "408" => Waiting,
        "404" => Scanned,
        "402" => return Err(Expired),
        "403" => return Err(Cancelled),
        "405" => {
            return Ok((
                Authenticating,
                CODE.captures(text).ok_or(Failed)?[1].to_owned(),
            ))
        }
        _ => return Err(ServerError),
    };
    Ok((phase, String::new()))
}

async fn finish(net: &mut impl Transport, state: &str, code: &str) -> Result<Session, Phase> {
    let mut u = url(CALLBACK)?;
    u.query_pairs_mut()
        .append_pair("code", code)
        .append_pair("state", state);
    for _ in 0..10 {
        // 一次性回调不可自动重放。取得学校会话后不再访问业务页面。
        let r = request(net, &u, None, false).await?;
        if net.session().is_some() {
            let mut check = url(LOGIN)?;
            check.query_pairs_mut().append_pair("service", SERVICE);
            let response = request(net, &check, None, false).await?;
            let target = location(&response, &check)?;
            if !same_endpoint(&target, SERVICE) {
                return Err(Failed);
            }
            value(&target, "ticket")?;
            return net.session().ok_or(Failed);
        }
        let next = location(&r, &u)?;
        if next.origin() != url(LOGIN)?.origin()
            || !next.username().is_empty()
            || next.password().is_some()
            || !next.path().starts_with("/authserver/")
            || same_endpoint(&next, CALLBACK)
        {
            return Err(Failed);
        }
        u = next;
    }
    Err(Failed)
}

pub(super) async fn run(
    net: &mut impl Transport,
    mut publish: impl FnMut(Phase, Option<String>) -> bool,
) -> Result<Session, Phase> {
    let limit = if cfg!(test) {
        Duration::from_secs(1)
    } else {
        Duration::from_secs(55)
    };
    let (uuid, state, image) = timeout(limit, prepare(net))
        .await
        .map_err(|_| NetworkError)??;
    if !publish(Waiting, Some(image)) {
        return Err(Cancelled);
    }
    let code = timeout(Duration::from_secs(180), async {
        let mut last = Waiting;
        loop {
            let mut u = url(POLL)?;
            let stamp = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap_or_default()
                .as_millis()
                .to_string();
            u.query_pairs_mut()
                .append_pair("uuid", &uuid)
                .append_pair("_", &stamp);
            let raw = body(request(net, &u, Some(CONNECT), true).await?)?;
            let (phase, code) = parse_poll(&raw)?;
            if phase != last && phase != Waiting {
                if !publish(phase, None) {
                    return Err(Cancelled);
                }
                last = phase;
            }
            if phase == Authenticating {
                break Ok(code);
            }
            sleep(GAP).await;
        }
    })
    .await
    .map_err(|_| Expired)??;
    timeout(Duration::from_secs(45), finish(net, &state, &code))
        .await
        .map_err(|_| NetworkError)?
}
