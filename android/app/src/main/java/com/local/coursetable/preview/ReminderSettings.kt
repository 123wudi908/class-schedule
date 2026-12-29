package com.local.coursetable.preview

import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect

@Composable
internal fun SyncSettings(daily: Boolean, setDaily: (Boolean) -> Unit) {
    val context = LocalContext.current
    val prefs = context.options()
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text("每日自动刷新",Modifier.weight(1f))
        Switch(daily, setDaily)
    }
    var background by remember { mutableStateOf(prefs.getBoolean("background", false)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("后台同步课表 · 约每 6 小时", Modifier.weight(1f), fontSize = 15.sp)
        Switch(background, { background = context.configureSync(it) })
    }
    CalendarSetting()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReminderSettings() {
    val context = LocalContext.current
    val prefs = context.options()
    var pending by rememberSaveable { mutableStateOf("") }
    var allowed by remember { mutableStateOf(false) }
    var exact by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    fun save(key: String, on: Boolean) {
        prefs.edit().putBoolean(key, on).apply()
        revision++
        LessonReceiver.refresh(context)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        if (it && pending.isNotBlank()) save(pending, true)
        pending = ""
    }
    LifecycleResumeEffect(Unit) {
        allowed = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        exact = context.exactAllowed()
        onPauseOrDispose {}
    }
    fun settings(action: String) {
        runCatching { context.startActivity(Intent(action, Uri.parse("package:" + context.packageName))) }
    }
    key(revision) {
        for ((id, label) in listOf("pinned" to "通知栏课表", "alerts" to "上课提醒",
            "exams" to "考前 60 分钟提醒", "changes" to "课表变更提醒")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f))
                Switch(prefs.getBoolean(id, false), { on ->
                    if (on && !allowed && Build.VERSION.SDK_INT >= 33) {
                        pending = id
                        permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    } else save(id, on)
                })
            }
            if (id == "alerts" && prefs.getBoolean("alerts", false)) {
                Text("提前提醒", color = muted, fontSize = 13.sp)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    for (n in listOf(5, 10, 15, 30)) {
                        FilterChip(prefs.getInt("lead", 10) == n, {
                            prefs.edit().putInt("lead", n).apply()
                            revision++
                            LessonReceiver.refresh(context)
                        }, { Text("$n 分钟") })
                    }
                }
            }
        }
        if (prefs.getBoolean("pinned", false) || prefs.getBoolean("alerts", false) || prefs.getBoolean("exams", false)) {
            if (!exact && Build.VERSION.SDK_INT >= 31)
                TextButton(onClick = { settings(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) }) {
                    Text("允许精确提醒，减少延迟")
                }
        }
    }
    if (!allowed) TextButton(onClick = { settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }) {
        Text("系统通知未开启 · 前往设置")
    }
    var check by rememberSaveable { mutableStateOf(false) }
    SettingLine("后台运行检查", if (!allowed) "通知已关" else if (!exact) "可能延迟" else "测试") { check = true }
    if (check) {
        var report by remember { mutableStateOf("") }
        val manager = context.getSystemService(NotificationManager::class.java)
        val mutedChannel = Build.VERSION.SDK_INT >= 26 &&
            manager.getNotificationChannel("alert")?.importance == NotificationManager.IMPORTANCE_NONE
        val limited = Build.VERSION.SDK_INT >= 28 &&
            context.getSystemService(android.app.ActivityManager::class.java).isBackgroundRestricted
        fun stamp(key: String) = prefs.getString(key,null)?.replace('T',' ')?.drop(5) ?: "暂无"
        AlertDialog(onDismissRequest = { check=false }, title = { Text("后台运行检查") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("通知权限　" + if (!allowed || mutedChannel) "未开启" else "已开启")
                Text("精确提醒　" + if (exact) "已允许" else "可能延迟")
                Text("后台限制　" + if (limited) "已限制" else "未检测到系统限制")
                Text("下次提醒　" + if (prefs.getBoolean("alarmFailed", false)) "安排失败" else stamp("alarmNext"))
                Text("上次检查　" + stamp("alarmChecked"))
                TextButton(onClick = { settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }) { Text("系统应用设置") }
                if (!exact && Build.VERSION.SDK_INT >= 31) TextButton(onClick = {
                    settings(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                }) { Text("允许精确提醒") }
                for (mode in listOf(1,0)) TextButton(enabled=allowed && !mutedChannel, onClick={
                    report = runCatching {
                        context.testNotice(mode)
                        if (mode == 0) "已安排，可划掉应用等待通知。省电模式可能延迟。" else "已请求发送测试通知"
                    }.getOrDefault("测试失败，请检查系统设置")
                }) { Text(if (mode==1) "立即测试通知" else "2 分钟后测试") }
                TextButton(onClick={ LessonReceiver.refresh(context); report="已请求重新安排，请稍后重新查看" }) { Text("重新安排提醒") }
                if (report.isNotEmpty()) Text(report, color=muted)
            } }, confirmButton = { TextButton(onClick={ check=false }) { Text("完成") } })
    }
    Text("长按桌面添加「下一节课」或「今日课表」组件", color = muted, fontSize = 13.sp)
}
