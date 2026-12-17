use super::{Personal, Term};
use rusqlite::{params, Connection, OptionalExtension, TransactionBehavior};
use std::path::Path;
use timetable_preview::Preview;

fn db(_: rusqlite::Error) -> String {
    "本地课表读写失败，请检查磁盘空间和权限".into()
}

pub(super) fn open(path: &Path) -> Result<Connection, String> {
    let conn = Connection::open(path).map_err(db)?;
    conn.execute_batch(
        "
        PRAGMA secure_delete=ON;
        CREATE TABLE IF NOT EXISTS timetable(
            owner TEXT NOT NULL, year INTEGER NOT NULL, term INTEGER NOT NULL,
            start TEXT, updated TEXT NOT NULL, payload TEXT NOT NULL,
            selected INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(owner,year,term)
        );
        CREATE UNIQUE INDEX IF NOT EXISTS active_term ON timetable(selected) WHERE selected=1;
    ",
    )
    .map_err(db)?;
    if !conn
        .prepare("SELECT * FROM timetable")
        .map_err(db)?
        .column_names()
        .contains(&"attempt")
    {
        conn.execute_batch("ALTER TABLE timetable ADD COLUMN attempt INTEGER")
            .map_err(db)?;
    }
    if !conn
        .prepare("SELECT * FROM timetable")
        .map_err(db)?
        .column_names()
        .contains(&"slots")
    {
        conn.execute_batch("ALTER TABLE timetable ADD COLUMN slots TEXT")
            .map_err(db)?;
    }
    Ok(conn)
}

pub(super) fn hide(conn: &Connection) -> Result<(), String> {
    conn.execute("UPDATE timetable SET selected=0 WHERE selected=1", [])
        .map_err(db)?;
    Ok(())
}
fn read(conn: &Connection, owner: &str, t: Term) -> Result<Option<Personal>, String> {
    let row: Option<(Option<String>, String, String, Option<String>)> = conn
        .query_row(
            "SELECT start,updated,payload,slots FROM timetable WHERE owner=? AND year=? AND term=?",
            params![owner, t.year, t.term],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
        )
        .optional()
        .map_err(db)?;
    row.map(|(start, updated, payload, slots)| {
        let mut data = Preview::decode(&payload, start.as_deref())?;
        if let Some(raw) = slots {
            data.set_slots(serde_json::from_str(&raw).map_err(|_| "作息格式异常")?)?;
        }
        Ok(Personal {
            owner: owner.into(),
            term: t,
            updated,
            data,
        })
    })
    .transpose()
}
pub(super) fn restore(conn: &Connection) -> Result<Option<Personal>, String> {
    let key: Option<(String, Term)> = conn
        .query_row(
            "SELECT owner,year,term FROM timetable WHERE selected=1",
            [],
            |r| {
                Ok((
                    r.get(0)?,
                    Term {
                        year: r.get(1)?,
                        term: r.get(2)?,
                    },
                ))
            },
        )
        .optional()
        .map_err(db)?;
    match key {
        Some((o, t)) => read(conn, &o, t),
        None => Ok(None),
    }
}
pub(super) fn terms(conn: &Connection, owner: &str) -> Result<Vec<Term>, String> {
    let mut q = conn
        .prepare("SELECT year,term FROM timetable WHERE owner=? ORDER BY year DESC,term DESC")
        .map_err(db)?;
    let rows = q
        .query_map([owner], |r| {
            Ok(Term {
                year: r.get(0)?,
                term: r.get(1)?,
            })
        })
        .map_err(db)?;
    rows.collect::<rusqlite::Result<_>>().map_err(db)
}
pub(super) fn existing(conn: &Connection, p: &Personal) -> Result<Option<Personal>, String> {
    read(conn, &p.owner, p.term)
}
pub(super) fn select(conn: &mut Connection, owner: &str, t: Term) -> Result<Personal, String> {
    let tx = conn
        .transaction_with_behavior(TransactionBehavior::Immediate)
        .map_err(db)?;
    let p = read(&tx, owner, t)?.ok_or("本地没有该学期课表")?;
    hide(&tx)?;
    tx.execute(
        "UPDATE timetable SET selected=1 WHERE owner=? AND year=? AND term=?",
        params![owner, t.year, t.term],
    )
    .map_err(db)?;
    tx.commit().map_err(db)?;
    Ok(p)
}
pub(super) fn save(conn: &mut Connection, p: &Personal, confirm: bool) -> Result<(), String> {
    let tx = conn
        .transaction_with_behavior(TransactionBehavior::Immediate)
        .map_err(db)?;
    if !confirm && p.data.count() == 0 && existing(&tx, p)?.is_some_and(|v| v.data.count() > 0) {
        return Err("请先确认空课表".into());
    }
    hide(&tx)?;
    tx.execute(
        "INSERT INTO timetable(owner,year,term,start,updated,payload,selected)
        VALUES(?,?,?,?,?,?,1) ON CONFLICT(owner,year,term) DO UPDATE SET
        start=excluded.start,updated=excluded.updated,payload=excluded.payload,selected=1",
        params![
            p.owner,
            p.term.year,
            p.term.term,
            p.data.start(),
            p.updated,
            p.data.encode()?
        ],
    )
    .map_err(db)?;
    tx.commit().map_err(db)
}
pub(super) fn setting(conn: &Connection, p: &Personal, hours: bool) -> Result<(), String> {
    let (sql, value) = if hours {
        (
            "UPDATE timetable SET slots=? WHERE owner=? AND year=? AND term=? AND selected=1",
            Some(serde_json::to_string(p.data.slots()).map_err(|_| "作息保存失败")?),
        )
    } else {
        (
            "UPDATE timetable SET start=? WHERE owner=? AND year=? AND term=? AND selected=1",
            p.data.start(),
        )
    };
    let n = conn
        .execute(sql, params![value, p.owner, p.term.year, p.term.term])
        .map_err(db)?;
    if n != 1 {
        return Err("本地学期已切换，请重新打开".into());
    }
    Ok(())
}
pub(super) fn clear(conn: &mut Connection, p: &Personal) -> Result<Option<Personal>, String> {
    let tx = conn
        .transaction_with_behavior(TransactionBehavior::Immediate)
        .map_err(db)?;
    let n = tx
        .execute(
            "DELETE FROM timetable WHERE owner=? AND year=? AND term=? AND selected=1",
            params![p.owner, p.term.year, p.term.term],
        )
        .map_err(db)?;
    if n != 1 {
        return Err("本地学期已切换，请重新打开".into());
    }
    let next = if let Some(t) = terms(&tx, &p.owner)?.first() {
        tx.execute(
            "UPDATE timetable SET selected=1 WHERE owner=? AND year=? AND term=?",
            params![p.owner, t.year, t.term],
        )
        .map_err(db)?;
        read(&tx, &p.owner, *t)?
    } else {
        None
    };
    tx.commit().map_err(db)?;
    Ok(next)
}

// 自动刷新单独限频，失败不改变 updated。条件更新避免短时间重开重复拉取。
pub(super) fn claim(conn: &Connection, p: &Personal) -> Result<bool, String> {
    let now = chrono::Local::now();
    if p.updated.starts_with(&now.date_naive().to_string()) {
        return Ok(false);
    }
    let n = conn
        .execute(
            "UPDATE timetable SET attempt=?1 WHERE owner=?2 AND year=?3 AND term=?4
        AND selected=1 AND updated=?5 AND (attempt IS NULL OR attempt<=?1-300 OR attempt>?1)",
            params![
                now.timestamp(),
                p.owner,
                p.term.year,
                p.term.term,
                p.updated
            ],
        )
        .map_err(db)?;
    Ok(n == 1)
}
