//! Prints the same IPC payload as read_week, without touching the user's database.
use std::path::Path;

fn main() -> Result<(), String> {
    let week = std::env::args()
        .nth(1)
        .map(|w| w.parse::<u32>())
        .transpose()
        .map_err(|_| "请输入周数")?;
    let view = timetable_preview::read_week(Path::new(":memory:"), week, false)?;
    serde_json::to_writer(std::io::stdout(), &view).map_err(|err| err.to_string())
}
