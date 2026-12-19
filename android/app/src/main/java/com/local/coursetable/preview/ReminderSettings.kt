package com.local.coursetable.preview

import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect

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
    var auto by remember { mutableStateOf(prefs.getBoolean("autoUpdate",true)) }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text("启动时检查更新", Modifier.weight(1f), fontSize=15.sp)
        Switch(auto, { auto=it; prefs.edit().putBoolean("autoUpdate",it).apply() })
    }
    var background by remember { mutableStateOf(prefs.getBoolean("background", false)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("后台同步课表 · 约每 6 小时", Modifier.weight(1f), fontSize = 15.sp)
        Switch(background, { background = context.configureSync(it) })
    }
    Text("通知与桌面", color = muted, fontSize = 13.sp)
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
        }
        if (prefs.getBoolean("alerts", false)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (n in listOf(5, 10, 15, 30)) {
                    FilterChip(prefs.getInt("lead", 10) == n, {
                        prefs.edit().putInt("lead", n).apply()
                        revision++
                        LessonReceiver.refresh(context)
                    }, { Text("$n 分钟") })
                }
            }
        }
        if (prefs.getBoolean("alerts", false) || prefs.getBoolean("exams", false)) {
            if (!exact && Build.VERSION.SDK_INT >= 31)
                TextButton(onClick = { settings(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) }) {
                    Text("允许精确提醒，减少延迟")
                }
        }
    }
    if (!allowed) TextButton(onClick = { settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }) {
        Text("系统通知未开启 · 前往设置")
    }
    Text("长按桌面添加「下一节课」或「今日课表」组件", color = muted, fontSize = 13.sp)
}
