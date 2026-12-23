package com.local.coursetable.preview

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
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
            catch (_: InvalidApk) { status = "安装包或签名不匹配"; release = null }
            catch (_: Exception) { status = "连接失败，点击重试" }
            finally { busy = false }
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
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("当前 v$current  ·  " + "%.1f MB".format(latest.size / 1e6), color = muted)
                    Text(latest.notes.ifBlank { "本次发布未提供更新说明。" })
                    if (status.isNotBlank()) Text(status, color = accent)
                }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { close() }) { Text("稍后") } },
            confirmButton = {
                Button(enabled = !busy, onClick = {
                    run("正在下载…") {
                        val file = ready?.takeIf { it.exists() } ?: downloadUpdate(context, latest)
                        ready = file
                        if (allowed()) install(file)
                        else {
                            status = "请允许安装应用"
                            permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + context.packageName)))
                        }
                    }
                }) { Text(if (ready == null) "下载并安装" else "安装") }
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
