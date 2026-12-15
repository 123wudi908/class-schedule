# 课表查询 · 新版工程

本仓库为课表查询新版独立工程。M1 提供 Android 原生与 Windows Tauri 离线预览版。两端首次启动分别解析同一份虚构课表，随后读取独立的 SQLite 演示库。旧版和它的数据留在原处。可从 [GitHub Actions](https://github.com/123wudi908/class-schedule/actions) 手动构建。

先看 [M1 实测和待验项](docs/M1报告.md)、[构建与复验](docs/构建与复验.md) 和 [M2 实施计划](docs/M2计划.md)。演示时钟为第 7 周周三 10:45，选第 17 周可查看空周。需要改时间时编辑 [演示原始输入](shared/demo/demo.json) 的 now，重新构建后重置演示数据。

![桌面周课表](qa/screenshots/windows-release.png)

上图来自本机 Windows Release 原生窗口。另见用 Rust 导出数据离线渲染的[课程详情](qa/screenshots/detail.png)。

- [M0 报告与复验命令](docs/M0报告.md) · [M1 离线原型计划](docs/M1计划.md)
- [旧版架构、功能差异](docs/旧版分析.md) · [认证与教务协议](shared/protocol/教务流程.md)
- [统一模型、配置与业务规则](shared/schemas/模型与规则.md) · [合成样例](shared/cases/)
- [环境、旧包与性能](qa/环境与性能.md) · [双端云构建规划](.github/workflows/README.md)
- [Android](android/README.md) · [Windows](desktop/README.md)
- 原规划副本 [路线图](docs/superpowers/specs/2026-12-14-plan-a.md) · [基线清单](docs/superpowers/plans/2026-12-14-plan-a-baseline.md)

在本目录运行 `node --test qa/case.test.cjs qa/scenarios.test.cjs`，不需要 Python、网络或外部依赖。规划副本保留原始内容，里面的初始化步骤已经执行，无需重复。
