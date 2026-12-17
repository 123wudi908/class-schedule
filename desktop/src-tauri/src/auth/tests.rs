use super::{client::*, *};
use reqwest::Url;
use std::{collections::VecDeque, time::Duration};
use tauri::async_runtime::block_on;

struct Fake {
    replies: VecDeque<Result<Reply, Phase>>,
    issued: bool,
    calls: usize,
    hang: bool,
}

fn ok(body: &[u8]) -> Result<Reply, Phase> {
    Ok(Reply {
        status: 200,
        body: body.to_vec(),
        location: None,
    })
}
fn redirect(to: &str) -> Result<Reply, Phase> {
    Ok(Reply {
        status: 302,
        body: vec![],
        location: Some(to.to_owned()),
    })
}
fn session() -> Session {
    let jar = Arc::new(Jar::default());
    jar.0
        .lock()
        .unwrap()
        .parse(
            "CASTGC=synthetic; Secure; Path=/authserver",
            &url(LOGIN).unwrap(),
        )
        .unwrap();
    Session(jar)
}
impl Transport for Fake {
    async fn get(&mut self, u: &Url, _: Option<&str>) -> Result<Reply, Phase> {
        self.calls += 1;
        if self.hang {
            std::future::pending::<()>().await
        }
        if same_endpoint(u, CALLBACK) {
            assert!(u.query_pairs().any(|(k, v)| k == "state" && v == "sample"));
            assert!(u.query_pairs().any(|(k, v)| k == "code" && v == "demo"));
            self.issued = true;
        }
        self.replies.pop_front().expect("出现额外请求")
    }
    fn session(&self) -> Option<Session> {
        self.issued.then(session)
    }
}
fn fake() -> Fake {
    Fake {
        issued: false,
        hang: false,
        calls: 0,
        replies: VecDeque::from([
            ok(b""),
            redirect(&format!("{CONNECT}?state=sample&redirect_uri={CALLBACK}")),
            ok(br#"<img src="/connect/qrcode/example">"#),
            ok(b"\xff\xd8\xff"),
            ok(b"wx_errcode=408;"),
            ok(b"window.wx_errcode=404;"),
            ok(b"wx_errcode=405;wx_code='demo';"),
            ok(b""),
            redirect("https://ehall.unn.edu.cn/login?ticket=placeholder"),
        ]),
    }
}
fn exercise(net: &mut Fake) -> (Vec<Phase>, Phase) {
    let mut stages = vec![Idle, Loading];
    let result = block_on(login::run(net, |p, image| {
        assert_eq!(p == Waiting, image.is_some());
        stages.push(p);
        true
    }));
    (stages, result.err().unwrap_or(Success))
}
#[test]
fn confirmation_then_stop() {
    let mut n = fake();
    assert_eq!(
        exercise(&mut n),
        (
            vec![Idle, Loading, Waiting, Scanned, Authenticating],
            Success
        )
    );
    assert_eq!(n.calls, 9);
}
#[test]
fn invalid_image() {
    let mut n = fake();
    n.replies[3] = ok(b"html");
    assert_eq!(exercise(&mut n).1, ServerError);
    assert_eq!(n.calls, 4)
}
#[test]
fn expired() {
    let mut n = fake();
    n.replies[4] = ok(b"wx_errcode=402;");
    assert_eq!(exercise(&mut n).1, Expired)
}
#[test]
fn phone_cancel() {
    let mut n = fake();
    n.replies[6] = ok(b"wx_errcode=403;");
    assert_eq!(exercise(&mut n).1, Cancelled);
    assert_eq!(n.calls, 7)
}
#[test]
fn network_retry_limit() {
    let mut n = fake();
    n.replies[4] = Err(NetworkError);
    n.replies[5] = Err(NetworkError);
    assert_eq!(exercise(&mut n).1, NetworkError);
    assert_eq!(n.calls, 6)
}
#[test]
fn transient_retry() {
    let mut n = fake();
    n.replies.push_front(Err(NetworkError));
    assert_eq!(exercise(&mut n).1, Success)
}
#[test]
fn timeout() {
    let mut n = fake();
    n.hang = true;
    assert_eq!(exercise(&mut n).1, NetworkError)
}
#[test]
fn maintenance() {
    let mut n = fake();
    n.replies[0].as_mut().unwrap().status = 503;
    assert_eq!(exercise(&mut n).1, ServerError)
}
#[test]
fn unknown_poll() {
    let mut n = fake();
    n.replies[4] = ok(b"other");
    assert_eq!(exercise(&mut n).1, ServerError)
}
#[test]
fn missing_code() {
    let mut n = fake();
    n.replies[6] = ok(b"wx_errcode=405;");
    assert_eq!(exercise(&mut n).1, Failed)
}
#[test]
fn callback_not_replayed() {
    let mut n = fake();
    n.replies[7] = Err(NetworkError);
    assert_eq!(exercise(&mut n).1, NetworkError);
    assert_eq!(n.calls, 8)
}
#[test]
fn restricted_redirects() {
    for target in [
        "http://open.weixin.qq.com/connect/qrconnect",
        "https://example.invalid/",
        "https://open.weixin.qq.com/connect/qrconnect?state=",
    ] {
        let mut n = fake();
        n.replies[1] = redirect(target);
        assert_eq!(exercise(&mut n).1, Failed);
        assert_eq!(n.calls, 2)
    }
    let mut n = fake();
    n.replies[8] = redirect("https://example.invalid/login?ticket=placeholder");
    assert_eq!(exercise(&mut n).1, Failed)
}
#[test]
fn cas_reject() {
    let mut n = fake();
    n.replies[8] = ok(b"login");
    assert_eq!(exercise(&mut n).1, Failed)
}
#[test]
fn duplicate_start() {
    let mut f = Flow::default();
    let id = f.start(false).unwrap();
    assert!(f.start(false).is_none());
    assert!(f.update(id, Waiting, Some("test".into())));
    assert!(f.start(false).is_none());
    assert!(f.read().image.is_some());
    assert!(f.read().image.is_none())
}
#[test]
fn stale_and_duplicate_completion() {
    let mut f = Flow::default();
    let old = f.start(false).unwrap();
    f.update(old, Waiting, Some("test".into()));
    let new = f.start(true).unwrap();
    assert!(f.read().image.is_none());
    assert!(!f.update(old, Scanned, None));
    f.finish(old, Ok(session()));
    assert_eq!(f.phase, Loading);
    f.finish(new, Ok(session()));
    f.finish(new, Err(Failed));
    assert_eq!(f.phase, Success);
    assert!(f.start(false).is_none());
    assert!(f.start(true).is_some());
    assert!(f.session.is_none());
    assert_eq!(f.phase, Loading)
}
#[test]
fn logout_clears_session() {
    let auth = Auth::default();
    {
        let mut f = auth.0.lock().unwrap();
        let id = f.start(false).unwrap();
        f.finish(id, Ok(session()));
        let json = serde_json::to_string(&f.read()).unwrap();
        assert_eq!(json, r#"{"generation":1,"phase":"Success","image":null}"#);
    }
    assert_eq!(auth.action(Action::Logout).unwrap().phase, Idle);
    assert!(auth.with_study(1, |_, _| Ok(())).is_err());
    assert!(auth.0.lock().unwrap().session.is_none())
}
fn cancellation(exit: bool) {
    let auth = Auth::default();
    let (tx, rx) = std::sync::mpsc::channel::<()>();
    let shared = auth.0.clone();
    let id = {
        let mut f = shared.lock().unwrap();
        let id = f.start(false).unwrap();
        f.task = Some(tauri::async_runtime::spawn(async move {
            let _guard = tx;
            std::future::pending::<()>().await
        }));
        id
    };
    if exit {
        auth.shutdown()
    } else {
        auth.action(Action::Cancel).unwrap();
    }
    assert!(matches!(
        rx.recv_timeout(Duration::from_secs(2)),
        Err(std::sync::mpsc::RecvTimeoutError::Disconnected)
    ));
    let mut f = shared.lock().unwrap();
    f.finish(id, Ok(session()));
    assert!(f.session.is_none());
    assert!(f.task.is_none());
}
#[test]
fn close_window() {
    cancellation(false)
}
#[test]
fn shutdown_in_flight() {
    cancellation(true)
}

#[test]
#[cfg(windows)]
fn protected_restore_logout() {
    let path = std::env::temp_dir().join(format!("synthetic-{}.dpapi", std::process::id()));
    let mut f = Flow::default();
    f.vault = Some(path.clone());
    let id = f.start(false).unwrap();
    f.finish(id, Ok(session()));
    assert_eq!(f.phase, Success);
    drop(f);
    assert!(!std::fs::read(&path)
        .unwrap()
        .windows(9)
        .any(|v| v == b"synthetic"));
    let auth = Auth::default();
    auth.0.lock().unwrap().vault = Some(path.clone());
    assert_eq!(auth.action(Action::Restore).unwrap().phase, Pending);
    assert!(auth.with_study(1, |_, s| Ok(s.valid())).unwrap());
    auth.action(Action::Logout).unwrap();
    assert!(!path.exists());
}

#[test]
#[cfg(windows)]
fn offline_keeps_ticket_expiry_removes_it() {
    let path = std::env::temp_dir().join(format!("offline-{}.dpapi", std::process::id()));
    vault::save(&path, &session()).unwrap();
    let auth = Auth::default();
    auth.0.lock().unwrap().vault = Some(path.clone());
    let id = auth.action(Action::Restore).unwrap().generation;
    let fail = |err: &str| auth.complete_request::<()>(id, |_, _| Err(err.to_string()));
    assert!(fail("网络连接失败").is_err());
    assert!(vault::load(&path).unwrap().unwrap().valid());
    assert!(fail(academic::EXPIRED).is_err());
    assert!(!path.exists());
    assert!(auth.with_study(id, |_, _| Ok(())).is_err());
}
