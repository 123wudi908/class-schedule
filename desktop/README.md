# Windows 预览版

Tauri 2、Rust、SQLite、TypeScript、HTML 与 CSS。界面通过 src/bridge.ts 调用 read_week、course_detail、reset_demo。Rust 负责日期、节次、冲突和下一课计算。使用系统 WebView2，正式构建嵌入静态资源。应用标识 cn.timetable.offline.preview，数据库位于应用本地数据目录的 demo.sqlite3。

左右键或箭头切周，Home 或“本周”返回，点课程卡片打开详情，Esc 关闭。重置演示只重新导入内置虚构课表。参见[构建与复验](../docs/构建与复验.md)。
