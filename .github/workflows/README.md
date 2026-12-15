# 双端云构建规划

仓库根为 next/。M1 已建立 [Android](android-debug.yml) 和 [Windows](windows-exe.yml) 两份手动工作流。下文保留 M0 规划，当前步骤和产物命名以 YAML 与[构建说明](../../docs/构建与复验.md)为准。仅手动触发，不发布 Release。

## 原有流程核对

旧安卓 .github/workflows/android-apk.yml 允许 workflow_dispatch，或 main 指定路径推送触发。Ubuntu 24.04、180 分钟，contents 与 actions 只读。checkout 后准备 Java 17、Python 3.12、Node 24。可输入 baseline_run_id 获取旧 APK。先跑 pip check、Python 单测、依赖检查和 Node 测试，再安装 Linux 构建依赖、Rust、Buildozer、Cython 0.29.34，执行 buildozer -v android debug。inspect_apk.py 核验元数据、资源及签名。只要构建步骤成功，即使后续核验失败也可能上传 course-table-android-apk，含 APK 和报告。下载时须看作业结论。桌面根目录未见对应工作流。

## 新工作流约定

两份 YAML 放在本目录，均用 workflow_dispatch、contents: read。先 checkout、准备 Node 24，在仓库根执行 `node --test qa/case.test.cjs qa/scenarios.test.cjs`。测试失败停止。工具版本随首个成功构建固定，保留 Wrapper 及依赖锁文件。以下为计划命令。

| 作业 | 环境、目录与步骤 | 成功时 upload-artifact 白名单 |
|---|---|---|
| android-debug.yml | Ubuntu，JDK 17 与兼容的 AGP、Gradle，按工程安装 SDK。在 android/ 执行 `./gradlew testDebugUnitTest` 和 `./gradlew assembleDebug`。提交标准 gradlew、gradlew.bat、wrapper JAR 和 properties，保留执行位 | android/app/build/outputs/apk/debug/app-debug.apk |
| windows-exe.yml | Windows x64，先确认 MSVC、SDK，准备 Rust MSVC。在 desktop/ 执行 `npm ci`、`cargo test --locked --manifest-path src-tauri/Cargo.toml`、`npm run tauri -- build --bundles nsis`，由构建配置先编译 TypeScript | desktop/src-tauri/target/release/bundle/nsis/*.exe |

安卓固定预览包名 com.local.coursetable.preview。建议首次 versionCode 1024203、versionName 2.0.0，下一次 1024204、2.0.1。每次更新在 app/build.gradle.kts 中将整数加一、显示版号递增，重跑同一提交沿用原版号。打包后读 APK 元数据与配置核对。仅用 Gradle 默认 debug 签名，不保存密钥、不比较签名。临时 runner 签名可能变化，升级可能被拒绝，旧 0.2.1 与 0.2.2 已有此记录。保留原应用与数据，不自动卸载。

Windows 使用独立应用标识、安装路径和数据目录，版本跟随显示版号。目标为未签名 NSIS 安装 EXE，不增加证书管理。首轮另在已有 WebView2 的离线机器测试安装和启动。

仅成功且找到指定产物时上传，名称含平台、版本和短提交号。禁止整目录上传、附带日志、缓存、凭据或个人数据。合成数据仅限测试和明确标注的 M1 离线演示构建，后续交付包排除。工作流进入独立仓库默认分支后，在 Actions 选平台 → Run workflow → 选分支 → 等待成功 → Artifacts 下载 ZIP 解压。无自动推送、无发布审批。
