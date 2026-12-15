use super::Phase::{self, *};
use reqwest::{
    cookie::{CookieStore, Jar},
    header, redirect, Client, Url,
};
use std::{sync::Arc, time::Duration};

pub(super) const LOGIN: &str = "https://authserver.unn.edu.cn/authserver/login";
pub(super) const CONNECT: &str = "https://open.weixin.qq.com/connect/qrconnect";
pub(super) const CALLBACK: &str = "https://authserver.unn.edu.cn/authserver/callback";
pub(super) const POLL: &str = "https://long.open.weixin.qq.com/connect/l/qrconnect";

pub(super) fn url(s: &str) -> Result<Url, Phase> {
    Url::parse(s).map_err(|_| ServerError)
}

pub(super) fn same_endpoint(u: &Url, expected: &str) -> bool {
    u.username().is_empty()
        && u.password().is_none()
        && u.as_str().split(['?', '#']).next() == Some(expected)
}

pub(super) struct Reply {
    pub status: u16,
    pub location: Option<String>,
    pub body: Vec<u8>,
}

pub(super) trait Transport {
    async fn get(&mut self, u: &Url, referer: Option<&str>) -> Result<Reply, Phase>;
    fn session(&self) -> Option<Session>;
}

// 唯一跨越扫码任务生命周期的对象。仅保留 CAS 域的内存 Cookie。
pub(super) struct Session(pub Arc<Jar>);
impl Session {
    pub fn valid(&self) -> bool {
        let Some(cookies) = self.0.cookies(&Url::parse(LOGIN).unwrap()) else {
            return false;
        };
        cookies.to_str().is_ok_and(|s| {
            s.split(';').any(|p| {
                p.trim()
                    .strip_prefix("CASTGC=")
                    .is_some_and(|v| !v.is_empty())
            })
        })
    }
}

pub(super) struct Http {
    cas: Client,
    wechat: Client,
    jar: Arc<Jar>,
}

impl Http {
    pub fn new() -> Result<Self, Phase> {
        fn client(jar: Arc<Jar>) -> Result<Client, Phase> {
            Client::builder().https_only(true)
                .redirect(redirect::Policy::none()).referer(false)
                .cookie_provider(jar)
                .connect_timeout(Duration::from_secs(8))
                .timeout(Duration::from_secs(15))
                .user_agent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36")
                .build().map_err(|_|NetworkError)
        }
        let jar = Arc::new(Jar::default());
        Ok(Self {
            cas: client(jar.clone())?,
            wechat: client(Arc::new(Jar::default()))?,
            jar,
        })
    }
}

impl Transport for Http {
    fn session(&self) -> Option<Session> {
        let s = Session(self.jar.clone());
        s.valid().then_some(s)
    }
    async fn get(&mut self, u: &Url, referer: Option<&str>) -> Result<Reply, Phase> {
        let client = match u.host_str() {
            Some("authserver.unn.edu.cn") => &self.cas,
            Some("open.weixin.qq.com" | "long.open.weixin.qq.com") => &self.wechat,
            _ => return Err(Failed),
        };
        let mut req = client.get(u.clone());
        if let Some(r) = referer {
            req = req.header(header::REFERER, r)
        }
        if same_endpoint(u, POLL) {
            req = req.timeout(Duration::from_secs(35))
        }
        let mut resp = req.send().await.map_err(|_| NetworkError)?;
        let status = resp.status().as_u16();
        let location = resp
            .headers()
            .get(header::LOCATION)
            .and_then(|v| v.to_str().ok())
            .map(str::to_owned);
        let mut body = Vec::new();
        // 不读取登录页或回调正文。只有微信图像、页面及状态需要解析。
        if status == 200 && u.host_str() != Some("authserver.unn.edu.cn") {
            while let Some(chunk) = resp.chunk().await.map_err(|_| NetworkError)? {
                if body.len() + chunk.len() > 1024 * 1024 {
                    return Err(ServerError);
                }
                body.extend_from_slice(&chunk);
            }
        }
        Ok(Reply {
            status,
            location,
            body,
        })
    }
}
