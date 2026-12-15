# 方案 A 首阶段基线 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 固定旧版交付基线，建立可独立运行的首组业务样例，为离线原型提供输入和验收依据。

**Architecture:** 仅在 next/ 内建立新版工程，既有项目只读。Node 内置测试检查样例自洽，后续两端各自使用相同输入验证解析器。

**Tech Stack:** PowerShell、Git、Node.js 内置 test/assert、JSON。

**Spec:** [方案 A 双端升级路线图](../specs/2026-12-14-plan-a.md)，本清单只实施 M0，M1–M5 按路线图独立验收。

## Global Constraints

- 保留 Windows 1.1 源码和安卓 0.2.2（com.local.coursetable、1024202、arm64-v8a、最低 API 24）基线；根目录和安卓子仓库均不执行初始化或批量暂存。
- 仅用虚构样例，无真实账号、会话、私钥或课表。不运行会自动联网刷新的旧程序，不卸载现有应用。默认走并行安装。
- 命令均从 D:\课表查询小程序 执行。每个任务仅提交列出的文件，保留在本地。

---

## Task 1 记录能复现的基线

**Files:** 新建 `next/qa/baseline.txt`，从旧包和环境命令生成；只读 `android-dist/安卓0.2.2交付说明.md` 与 `app/__init__.py`。

**Interfaces:** 输入为两个已交付的二进制文件。输出为 UTF-8 文本，记录相对路径、字节数、SHA-256、安卓源码提交、迁移路线及工具可用性。

- [ ] 先执行以下检查。首次应提示缺少清单。若 next 已有内容先核对，不能覆盖已有工程。

```powershell
if (!(Test-Path next/qa/baseline.txt)) { throw '尚未建立基线' }
```

- [ ] 在空的新目录中初始化独立仓库并核验旧包。摘要不符时停止，保留文件并重新核对实际发行版本。

```powershell
git init next
New-Item -ItemType Directory -Path next/qa
$expected = [ordered]@{
  'dist/course-table.exe' = '1A0FD3EA33663BF2FEE35BEBEFC38013F7B39FE06B27E68D2088A367A66FCDDA'
  'android-dist/coursetable-0.2.2-arm64-v8a-debug.apk' = '45045B340FF9E4F6159DDDB48CE0CEA8C966B0331E8E760B5A0CC93265C0B769'
}
$rows = foreach ($file in $expected.Keys) {
  $hash = (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash
  if ($hash -ne $expected[$file]) { throw "版本变化 $file" }
  "$file $((Get-Item -LiteralPath $file).Length) $hash"
}
$rows += "Android HEAD $(git -C android-work/course-table-android rev-parse HEAD)"
$rows += 'Android preview com.local.coursetable.preview | keep old install'
$rows += 'Windows preview | separate app and data folder'
foreach ($name in 'node','cargo','rustc','java','javac','adb','cl.exe') {
  $rows += "$name on PATH = $([bool](Get-Command $name -ErrorAction SilentlyContinue))"
}
$rows | Set-Content -Encoding utf8 next/qa/baseline.txt
```

- [ ] 复核首条检查及下列输出。应看到 19469276 和 15937581 字节。若安卓 HEAD 与 fb413fd 不同，另记源码差异。PATH 缺项只代表当前终端找不到，安卓在 GitHub Actions 构建，不要求本机配置 SDK。

```powershell
Get-Content next/qa/baseline.txt
git -C android-work/course-table-android status --short
node --test recon/redesign/verify-frontend-regressions.js
if ($LASTEXITCODE -ne 0) { throw '桌面基线不通过' }
node --test android-work/course-table-android/tests/test-schedule-ui.cjs
if ($LASTEXITCODE -ne 0) { throw '安卓基线不通过' }
```

- [ ] 记录基线，旧仓库状态应与执行前一致。

```powershell
git -C next add -- qa/baseline.txt
git -C next commit -m "docs: record legacy packages and isolated preview strategy"
```

## Task 2 固定跨端课表样例

**Files:** 新建 `next/shared/cases/odd-friday.json` 和 `next/qa/case.test.cjs`。

**Interfaces:** raw 交给各端解析器，expected 按现有课程字段投影比较。checks 中的 date 按本地日历解释，visible 表示这一天是否有该课。固定课程为周五 3–4 节，仅第 1、3、5 周上课。

- [ ] 将下列测试放入 `next/qa/case.test.cjs`。

```js
const test = require('node:test')
const assert = require('node:assert/strict')
const x = require('../shared/cases/odd-friday.json')
test('oldjc and jcs agree even when jcor is broader', () => {
  const row = x.raw.kbList[0]
  const c = x.expected[0]
  const secs = Array.from({length: 12}, (_, i) => i + 1)
    .filter(n => Number(row.oldjc) & (1 << (n - 1)))
  assert.deepEqual(secs, [3, 4])
  assert.equal(row.jcs, '3-4')
  assert.equal(row.jcor, '1-4')
  assert.deepEqual([c.start_section, c.end_section], secs)
  assert.equal(c.day_of_week, Number(row.xqj))
  assert.deepEqual(c.weeks, [1, 3, 5])
})
test('fixed dates and expected visibility agree', () => {
  const c = x.expected[0]
  for (const {date, week, visible} of x.checks) {
    const days = (Date.parse(date) - Date.parse(x.start)) / 86400000
    assert.equal(Math.floor(days / 7) + 1, week)
    assert.equal(days % 7 + 1 === c.day_of_week && c.weeks.includes(week), visible)
  }
})
```

- [ ] 执行 `node --test next/qa/case.test.cjs`，首次应因找不到 odd-friday.json 失败。
- [ ] 创建 `next/shared/cases/`，写入以下 `odd-friday.json`。

```json
{
  "start": "2026-08-31",
  "raw": {"kbList": [
    {"kcmc":"模拟课","xm":"教师甲","cdmc":"A101","xqj":"5","day":"2",
     "oldjc":"12","jcs":"3-4","jcor":"1-4","zcd":"1-6周(单)"}
  ]},
  "expected": [
    {"name":"模拟课","teacher":"教师甲","room":"A101","day_of_week":5,
     "start_section":3,"end_section":4,"weeks":[1,3,5]}
  ],
  "checks": [
    {"date":"2026-09-04","week":1,"visible":true},
    {"date":"2026-09-11","week":2,"visible":false},
    {"date":"2026-09-18","week":3,"visible":true},
    {"date":"2026-09-21","week":4,"visible":false}
  ]
}
```

- [ ] 再运行 `node --test next/qa/case.test.cjs`，应有 2 项通过。该测试只验证样例内部一致性；M1 安卓和桌面各自解析 raw 并逐字段比对 expected 才算通过双端验收。
- [ ] 只提交这两个文件。

```powershell
git -C next add -- qa/case.test.cjs shared/cases/odd-friday.json
git -C next commit -m "test: specify odd-week course and section precedence"
```

## 交接

M0 交付后进入 M1。先让两个客户端离线展示这一门课，验收第 1、2、3 周的显示与隐藏，再补齐跨节、同节冲突和下一节课。登录与旧数据迁移按路线图独立推进。
