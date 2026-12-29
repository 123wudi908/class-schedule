package com.local.coursetable.preview

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import java.time.LocalDate

internal data class Appearance(val theme: Int, val teachers: Boolean)
internal val LocalTeachers = compositionLocalOf { true }
internal val LocalDark = compositionLocalOf { false }

internal fun editedTimes(blocks: List<SectionTime>, values: List<String>): List<SectionTime> {
    val times = JSONArray()
    blocks.forEachIndexed { i, block ->
        times.put(JSONArray().put(block.startSection).put(block.endSection)
            .put(values[i * 2]).put(values[i * 2 + 1]))
    }
    return parseTimes(times)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PreferencesPanel(state: ScheduleState, model: ScheduleViewModel) {
    val appearance by model.appearance.collectAsState()
    var screen by rememberSaveable { mutableStateOf("设置") }
    var expanded by rememberSaveable { mutableStateOf("") }
    val update by model.updates.latest.collectAsState()
    val daily by model.daily.collectAsState()
    val table = state.table
    fun back() { screen = "设置" }
    val close = { if (screen == "设置") model.dismiss() else back() }
    var date by rememberSaveable { mutableStateOf(table?.start?.toString().orEmpty()) }
    val monday = runCatching { LocalDate.parse(date) }.getOrNull()
    val validDate = date.isBlank() || monday?.dayOfWeek?.value == 1
    val blocks = table?.primaryTimes.orEmpty()
    fun fields(times: List<SectionTime>) = ArrayList(times.flatMap { listOf(it.start.toString(), it.end.toString()) })
    var values by rememberSaveable(blocks) { mutableStateOf(fields(blocks)) }
    val times = remember(values) { runCatching { editedTimes(blocks, values) }.getOrNull() }
    ModalBottomSheet(onDismissRequest = model::dismiss, containerColor = paper,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).imePadding().padding(bottom = 18.dp)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(screen, Modifier.weight(1f), fontSize = 23.sp, fontWeight = FontWeight.Bold)
                TextButton(onClick = close) { Text(if (screen == "设置") "关闭" else "返回") }
            }
            key(screen) {
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (screen) {
                    "清除本地数据" -> Text("将退出登录并删除本机所有账号的课表和学期设置。此操作不可撤销。")
                    "开学日" -> {
                        OutlinedTextField(date, { date = it }, singleLine = true,
                            label = { Text("第一周周一 YYYY-MM-DD") }, isError = !validDate)
                        Text(if (validDate) "留空恢复教务开学日" else "请填写有效的周一日期", color = if (validDate) muted else danger)
                    }
                    "本学期作息" -> {
                        Text("手动设置应用于本学期所有校区，使用 24 小时制", color = muted)
                        blocks.forEachIndexed { i, block ->
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(if (block.startSection == block.endSection) "第${block.startSection}节" else "${block.startSection}–${block.endSection}", Modifier.width(48.dp))
                                repeat(2) { j ->
                                    val k = i * 2 + j
                                    OutlinedTextField(values[k], { input ->
                                        values = ArrayList(values).apply { set(k, input) }
                                    }, Modifier.weight(1f), singleLine = true,
                                        label = { Text(if (j == 0) "开始" else "结束") })
                                }
                            }
                        }
                        if (times == null) Text("请检查时间格式、先后顺序和重叠时段", color = danger)
                        TextButton(onClick = { values = fields(blocks) }) { Text("撤销编辑") }
                    }
                    else -> {
                        val selectGroup: (String) -> Unit = { expanded = it }
                        SettingsGroup("课表显示", expanded, selectGroup) {
                            Row(Modifier.fillMaxWidth().background(soft, RoundedCornerShape(15.dp)).padding(4.dp)) {
                                listOf("跟随系统", "浅色", "深色").forEachIndexed { index, label ->
                                    val selected = appearance.theme == index
                                    Surface(onClick = { model.appearance(appearance.copy(theme = index)) },
                                        modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp),
                                        color = if (selected) paper else soft, shadowElevation = if (selected) 2.dp else 0.dp) {
                                        Box(Modifier.heightIn(min = 42.dp), contentAlignment = Alignment.Center) {
                                            Text(label, fontSize = 14.sp, color = if (selected) accent else muted)
                                        }
                                    }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("课程卡片显示教师", Modifier.weight(1f), fontSize = 15.sp)
                                Switch(appearance.teachers, { model.appearance(appearance.copy(teachers = it)) })
                            }
                        }
                        if (table != null) {
                            SettingsGroup("学期与作息", expanded, selectGroup) {
                                Column(Modifier.fillMaxWidth().background(soft, RoundedCornerShape(18.dp))) {
                                    val names = table.courses.map { it.campus.ifBlank { it.campusId } }
                                        .filter { it.isNotBlank() }.distinct().joinToString("、")
                                    SettingLine("校区", names.ifBlank { "未识别" }, false) {}
                                    SettingLine("周次范围", if (table.mondays.isEmpty()) "未同步" else "第 1–${table.mondays.keys.maxOrNull()} 周", false) {}
                                    val source = when {
                                        table.customTimes != null -> "自定义"
                                        table.campuses.isEmpty() || table.campuses.any { it !in table.official } -> "含默认值"
                                        else -> "教务"
                                    }
                                    SettingLine(if (table.customStart) "开学日 · 手动" else "开学日", table.start?.toString() ?: "未设置") { screen = "开学日" }
                                    SettingLine("本学期作息", "$source · ${blocks.size} 个时段") { screen = "本学期作息" }
                                }
                                if (table.canRestore)
                                    TextButton(onClick = model::restoreOfficial) { Text("恢复教务数据") }
                                listOfNotNull(table.calendarWarning, table.timingWarning, table.syncNote.takeIf { it.isNotBlank() })
                                    .forEach { Text(it, color = danger, fontSize = 13.sp) }
                                if (state.signedIn) TextButton(onClick = { state.term?.let { model.query(it, null) } }) { Text("立即同步") }
                                Text("更新于 ${state.updated} · " + if (state.signedIn) "已登录" else "离线查看",
                                    color = muted, fontSize = 12.sp)
                            }
                        }
                        SettingsGroup("同步管理", expanded, selectGroup) { SyncSettings(daily, model::setDaily) }
                        SettingsGroup("通知与桌面", expanded, selectGroup) { ReminderSettings() }
                        SettingsGroup("账号与数据", expanded, selectGroup) {
                            if (state.signedIn || table != null) {
                                SettingLine("退出登录并隐藏课表", "") { model.logout() }
                            }
                            TextButton(onClick = { screen = "清除本地数据" }) { Text("清除本地数据", color = danger) }
                        }
                        SettingsGroup("关于与更新", expanded, selectGroup, update?.let { "新版 v${it.version}" } ?: "v" + BuildConfig.VERSION_NAME) {
                            var history by rememberSaveable { mutableStateOf(false) }
                            SettingLine("本次更新", "v" + BuildConfig.VERSION_NAME) { history = true }
                            if (history) InstalledNotes { history = false }
                            if (BuildConfig.PHONE_TRIAL) {
                                Text("独立测试版",color=muted)
                            } else {
                                UpdateLine(model.updates)
                                val prefs = androidx.compose.ui.platform.LocalContext.current.options()
                                var auto by remember { mutableStateOf(prefs.getBoolean("autoUpdate",true)) }
                                Row(verticalAlignment=Alignment.CenterVertically) {
                                    Text("自动检查更新", Modifier.weight(1f), fontSize=15.sp)
                                    Switch(auto, { auto=it; model.updates.setAutomatic(it) })
                                }
                            }
                        }
                    }
                }
            }
            }
            if (screen != "设置") {
                val clear = screen == "清除本地数据"
                Button(onClick = {
                    when (screen) {
                        "清除本地数据" -> model.logout(true)
                        "本学期作息" -> times?.let(model::setTimes)
                        "开学日" -> model.setStart(monday)
                    }
                }, modifier = Modifier.padding(top = 16.dp).fillMaxWidth().heightIn(min = 50.dp),
                    shape = RoundedCornerShape(16.dp),
                    enabled = clear || if (screen == "开学日") validDate else times != null,
                    colors = ButtonDefaults.buttonColors(containerColor = if (clear) danger else accent)) {
                    Text(if (clear) "确认删除" else "保存")
                }
            }
        }
    }
}

@Composable
internal fun SettingLine(title: String, value: String, enabled: Boolean = true, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = action)
        .padding(horizontal = 14.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 15.sp)
        Text(value + if (enabled) "  ›" else "", color = if (enabled) muted else accent, fontSize = 14.sp)
    }
}

@Composable
private fun SettingsGroup(
    title: String, expanded: String, selectGroup: (String) -> Unit,
    summary: String = "", content: @Composable ColumnScope.() -> Unit
) {
    // AndroidX SegmentedListItemWithExpansionSample, using the Material 3 1.3 ListItem API.
    // Disclosure actions follow compose-unstyled/composeunstyled-disclosure.
    val open = expanded == title
    val angle by animateFloatAsState(if (open) 180f else 0f, tween(200), label = "settingsChevron")
    Surface(shape = RoundedCornerShape(16.dp), color = soft) {
        Column {
            ListItem(
                modifier = Modifier.fillMaxWidth()
                    .semantics {
                        heading()
                        stateDescription = if (open) "已展开" else "已收起"
                        if (open) collapse { selectGroup(""); true }
                        else expand { selectGroup(title); true }
                    }
                    .clickable(role = Role.Button) { selectGroup(if (open) "" else title) },
                colors = ListItemDefaults.colors(containerColor = soft, trailingIconColor = muted),
                headlineContent = {
                    Text(title, fontWeight = FontWeight.SemiBold,
                        color = if (open) accent else LocalContentColor.current)
                },
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (summary.isNotEmpty()) Text(summary, color = muted)
                        Icon(Icons.Default.KeyboardArrowDown, null, Modifier.rotate(angle))
                    }
                }
            )
            AnimatedVisibility(
                visible = open,
                enter = expandVertically(tween(200), expandFrom = Alignment.Top),
                exit = shrinkVertically(tween(200), shrinkTowards = Alignment.Top)
            ) {
                Column(Modifier.fillMaxWidth().background(paper).padding(vertical = 8.dp, horizontal = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
            }
        }
    }
}
