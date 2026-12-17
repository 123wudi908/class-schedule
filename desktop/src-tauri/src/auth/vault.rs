use super::client::{Jar, Session, LOGIN};
use std::{fs, io::ErrorKind, path::Path, sync::Arc};

#[cfg(windows)]
fn protect(bytes: &mut [u8], encrypt: bool) -> Result<Vec<u8>, ()> {
    use std::ptr::{null, null_mut};
    use windows_sys::Win32::{Foundation::LocalFree, Security::Cryptography::*};
    let input = CRYPT_INTEGER_BLOB {
        cbData: bytes.len().try_into().map_err(|_| ())?,
        pbData: bytes.as_mut_ptr(),
    };
    let mut out = CRYPT_INTEGER_BLOB::default();
    // DPAPI 默认绑定当前 Windows 用户。输入在调用期间有效，输出由 LocalFree 释放。
    unsafe {
        let ok = if encrypt {
            CryptProtectData(
                &input,
                null(),
                null(),
                null(),
                null(),
                CRYPTPROTECT_UI_FORBIDDEN,
                &mut out,
            )
        } else {
            CryptUnprotectData(
                &input,
                null_mut(),
                null(),
                null(),
                null(),
                CRYPTPROTECT_UI_FORBIDDEN,
                &mut out,
            )
        };
        if ok == 0 || out.pbData.is_null() {
            return Err(());
        }
        let buf = std::slice::from_raw_parts_mut(out.pbData, out.cbData as usize);
        let result = buf.to_vec();
        buf.fill(0);
        LocalFree(out.pbData.cast());
        Ok(result)
    }
}
#[cfg(not(windows))]
fn protect(_: &mut [u8], _: bool) -> Result<Vec<u8>, ()> {
    Err(())
}

pub(super) fn save(path: &Path, session: &Session) -> Result<(), ()> {
    let mut data = serde_json::to_vec(&session.ticket().ok_or(())?).map_err(|_| ())?;
    let blob = protect(&mut data, true);
    data.fill(0);
    let tmp = path.with_extension("tmp");
    fs::write(&tmp, blob?).map_err(|_| ())?;
    fs::rename(tmp, path).map_err(|_| ())
}
pub(super) fn load(path: &Path) -> Result<Option<Session>, ()> {
    let mut blob = match fs::read(path) {
        Err(e) if e.kind() == ErrorKind::NotFound => return Ok(None),
        other => other.map_err(|_| ())?,
    };
    let mut data = protect(&mut blob, false)?;
    let cookie = serde_json::from_slice::<cookie_store::Cookie<'static>>(&data);
    data.fill(0);
    let cookie = cookie.map_err(|_| ())?;
    let url = reqwest::Url::parse(LOGIN).map_err(|_| ())?;
    if cookie.name() != "CASTGC" || cookie.value().is_empty() {
        return Err(());
    }
    let jar = Arc::new(Jar::default());
    if !cookie.is_expired() {
        jar.0
            .lock()
            .map_err(|_| ())?
            .insert(cookie, &url)
            .map_err(|_| ())?;
    }
    Ok(Some(Session(jar)))
}
pub(super) fn clear(path: &Path) -> Result<(), ()> {
    for file in [path.to_owned(), path.with_extension("tmp")] {
        match fs::remove_file(file) {
            Err(e) if e.kind() != ErrorKind::NotFound => return Err(()),
            _ => (),
        }
    }
    Ok(())
}
