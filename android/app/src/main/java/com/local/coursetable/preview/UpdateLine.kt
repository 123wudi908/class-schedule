package com.local.coursetable.preview

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material3.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun UpdateLine(automatic: ApkRelease? = null, dismissed: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var release by remember { mutableStateOf<ApkRelease?>(null) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var stage by remember { mutableStateOf<DownloadStage?>(null) }
    var ready by remember { mutableStateOf<File?>(null) }
    val current = BuildConfig.VERSION_NAME
    LaunchedEffect(automatic) { if (automatic != null) release=automatic }
    fun allowed() = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()
    fun install(file: File) {
        try {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", file)
            context.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            status = "等待系统安装"
        } catch (_: Exception) {
            status = "无法打开安装程序"
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (allowed()) ready?.let { install(it) }
        else status = "需要允许安装应用"
    }
    fun run(message: String, action: suspend () -> Unit) {
        busy = true
        status = message
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: InvalidApk) { status = "安装包校验失败，请重试" }
            catch (_: Exception) { status = "连接失败，点击重试" }
            finally { stage = null; busy = false }
        }
    }
    if (automatic == null) SettingLine("检查更新", status.ifBlank { "v$current" }, enabled = !busy) {
        run("正在检查…") {
            val latest = checkUpdate()
            when {
                latest == null -> status = "暂无安卓版本"
                !latest.newerThan(current, BuildConfig.VERSION_CODE) -> status = "已是最新版本"
                else -> { release = latest; status = "" }
            }
        }
    }
    release?.let { latest ->
        fun close() { release = null; status = ""; ready = null; dismissed() }
        AlertDialog(onDismissRequest = { if (!busy) close() }, containerColor = paper,
            title = { Text("发现新版本 v" + latest.version) },
            text = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("当前 v$current  ·  " + "%.1f MB".format(latest.size / 1e6), color = muted)
                    Text(latest.notes.ifBlank { "本次发布未提供更新说明。" },
                        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()))
                    val active = stage
                    if (active != null) DownloadFeedback(active)
                    else if (status.isNotBlank()) Text(status, color = accent)
                }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { close() }) { Text("稍后") } },
            confirmButton = {
                Button(enabled = !busy, onClick = {
                    run("正在准备安装…") {
                        val file = ready?.takeIf { it.exists() } ?: downloadUpdate(context, latest) { stage = it }
                        ready = file
                        if (allowed()) install(file)
                        else {
                            status = "请允许安装应用"
                            permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + context.packageName)))
                        }
                    }
                }) { Text(if (busy) "处理中…" else if (ready == null) "下载并安装" else "安装") }
            })
    }
}

@Composable
internal fun InstalledNotes(close: () -> Unit) {
    val context = LocalContext.current
    val notes = remember { context.resources.openRawResource(R.raw.release_notes).bufferedReader().use { it.readText().substringAfter('\n').trim() } }
    AlertDialog(onDismissRequest = close, containerColor = paper,
        title = { Text("v${BuildConfig.VERSION_NAME} 更新说明") },
        text = { Text(notes, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = close) { Text("知道了") } })
}

@Composable
internal fun UpdateNotices(ready: Boolean) {
    val context = LocalContext.current
    val prefs = context.options()
    var pending by remember {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        mutableStateOf(info.lastUpdateTime > info.firstInstallTime &&
            prefs.getInt("notesSeen", 0) < BuildConfig.VERSION_CODE)
    }
    if (pending) {
        if (ready) InstalledNotes {
            prefs.edit().putInt("notesSeen", BuildConfig.VERSION_CODE).apply()
            pending = false
        }
    } else if (!BuildConfig.PHONE_TRIAL) StartupUpdate()
}

@Composable
private fun StartupUpdate() {
    val prefs = LocalContext.current.options()
    var release by remember { mutableStateOf<ApkRelease?>(null) }
    LaunchedEffect(Unit) {
        val date = schoolNow().toLocalDate().toString()
        if (!prefs.getBoolean("autoUpdate", true) || prefs.getString("checked", "") == date) return@LaunchedEffect
        try {
            val latest = checkUpdate() ?: return@LaunchedEffect
            if (latest.newerThan(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)) release = latest
            else prefs.edit().putString("checked",date).apply()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Silent check: manual retry remains available. */ }
    }
    release?.let { UpdateLine(it) {
        prefs.edit().putString("checked",schoolNow().toLocalDate().toString()).apply()
        release=null
    } }
}

@Composable
private fun DownloadFeedback(stage: DownloadStage) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (stage is DownloadStage.Receiving) {
            // AndroidX LinearProgressIndicatorSample: animate only the indicator, never the byte count.
            val progress = animateFloatAsState(
                targetValue = stage.bytes.toFloat() / stage.total,
                animationSpec = ProgressIndicatorDefaults.ProgressAnimationSpec,
                label = "apkDownload"
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("下载中 ${stage.percent}%", color = accent, style = MaterialTheme.typography.labelLarge)
                Text("%.1f / %.1f MB".format(stage.bytes / 1e6, stage.total / 1e6),
                    color = muted, style = MaterialTheme.typography.labelLarge)
            }
            LinearProgressIndicator(progress = { progress.value },
                modifier = Modifier.fillMaxWidth(), color = accent)
        } else {
            Text(when (stage) {
                DownloadStage.Connecting -> "正在连接下载服务器…"
                DownloadStage.Switching -> "正在切换到 GitHub…"
                else -> "正在校验安装包…"
            }, color = accent)
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = accent)
        }
    }
}
