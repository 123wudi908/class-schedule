package com.local.coursetable.preview

import android.app.DatePickerDialog
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.DayOfWeek
import java.time.LocalDate

@Composable
internal fun SchoolPanel(state: ScheduleState, model: ScheduleViewModel) {
    val dialog = state.dialog ?: return
    if (dialog is SchoolDialog.Preferences) {
        PreferencesPanel(state, model)
        return
    }
    if (dialog is SchoolDialog.Settings) {
        TermSettings(state, state.options ?: return, model)
        return
    }
    AlertDialog(
        onDismissRequest = model::dismiss,
        containerColor = paper, shape = RoundedCornerShape(16.dp),
        title = { Text(if (dialog is SchoolDialog.Records) dialog.title else if (dialog is SchoolDialog.ConfirmEmpty) "该学期没有课程"
            else if (state.signedIn) "教务查询" else "微信登录", fontSize = 19.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (dialog) {
                    is SchoolDialog.Progress -> {
                        if (dialog.qr == null) CircularProgressIndicator(Modifier.size(28.dp))
                        else Image(dialog.qr.asImageBitmap(), "学校微信登录二维码", Modifier.size(208.dp))
                        Text(dialog.hint)
                        if (dialog.qr != null) Text("请用另一台设备上的微信扫一扫，并确认登录。请勿分享二维码。",
                            fontSize = 13.sp, color = muted)
                    }
                    is SchoolDialog.Records -> dialog.lines.forEach { Text(it, Modifier.fillMaxWidth()) }
                    is SchoolDialog.Problem -> Text(dialog.hint, color = danger)
                    SchoolDialog.ConfirmEmpty -> Text("教务系统返回了空课表。要用它替换当前课表吗？")
                    else -> Unit
                }
            }
        },
        dismissButton = {
            TextButton(onClick = model::dismiss) { Text(if (dialog is SchoolDialog.Problem || dialog is SchoolDialog.Records) "关闭" else "取消") }
        },
        confirmButton = {
            when (dialog) {
                SchoolDialog.ConfirmEmpty -> Button(onClick = model::confirmEmpty) { Text("替换课表") }
                is SchoolDialog.Problem -> TextButton(onClick = model::openSchool) {
                    Text(if (state.options != null) "选择学期" else "重试")
                }
                is SchoolDialog.Progress -> if (dialog.qr != null)
                    TextButton(onClick = model::openSchool) { Text("换一张") }
                else -> Unit
            }
        }
    )
}

@Composable
private fun TermSettings(state: ScheduleState, options: TermOptions, model: ScheduleViewModel) {
    val initial = state.term ?: options.marked
    var year by rememberSaveable { mutableStateOf(initial?.year) }
    var code by rememberSaveable { mutableStateOf(initial?.code) }
    val selected = year?.let { y -> code?.let { Term(y, it) } }
    val original = if (selected != null && selected == state.term) state.table?.start else null
    var date by rememberSaveable(year, code) { mutableStateOf(original?.toString()) }
    val start = date?.let { LocalDate.parse(it) }
    val valid = start == null || start.dayOfWeek == DayOfWeek.MONDAY
    var picking by rememberSaveable { mutableStateOf(false) }
    if (picking && selected != null) {
        val context = LocalContext.current
        DisposableEffect(selected) {
            val initialDate = start ?: if (selected.code == 3) LocalDate.of(selected.year, 9, 1)
                else LocalDate.of(selected.year + 1, 3, 1)
            val picker = DatePickerDialog(context, { _, y, m, d ->
                date = LocalDate.of(y, m + 1, d).toString()
            }, initialDate.year, initialDate.monthValue - 1, initialDate.dayOfMonth)
            picker.setOnDismissListener { picking = false }
            picker.show()
            onDispose { picker.setOnDismissListener(null); picker.dismiss() }
        }
    }
    AlertDialog(
        onDismissRequest = model::dismiss, containerColor = paper, shape = RoundedCornerShape(16.dp),
        title = { Text("学期设置", fontWeight = FontWeight.SemiBold, fontSize = 19.sp) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text(options.marked?.let { "学校当前选中 " + it.label } ?: "请手动选择学年和学期", color = muted)
                TermMenu(year?.let { "$it–" + (it + 1) + " 学年" } ?: "选择学年",
                    options.years, { "$it–" + (it + 1) }) { year = it }
                TermMenu(when (code) { 3 -> "第一学期"; 12 -> "第二学期"; else -> "选择学期" },
                    options.codes, { if (it == 3) "第一学期" else "第二学期" }) { code = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = selected != null, onClick = { picking = true }) {
                        Text("开学日  " + (date ?: "自动获取") + " ▾")
                    }
                    if (date != null) TextButton(onClick = { date = null }) { Text("清除") }
                }
                if (!valid) Text("请选择第一教学周的周一", color = danger)
                else if (start == null) Text("留空将自动获取第一教学周周一。", color = muted, fontSize = 13.sp)
                if (selected != null && selected == state.term && start != original && valid) {
                    TextButton(onClick = { model.setStart(start) }) { Text("仅更新开学日") }
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp), color = hairline)
                Text("已保存的手动设置优先。可在设置中恢复教务数据。", color = muted, fontSize = 13.sp)
                TextButton(onClick = { model.logout() }) { Text("退出登录", color = danger) }
            }
        },
        dismissButton = { TextButton(onClick = model::dismiss) { Text("关闭") } },
        confirmButton = {
            Button(enabled = selected != null && valid, onClick = { selected?.let { model.query(it, start.takeIf { start != original }, resetDate = start == null && original != null) } }) {
                Text("查询课表")
            }
        }
    )
}

@Composable
private fun TermMenu(label: String, items: List<Int>, text: (Int) -> String, select: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text("$label ▾") }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            items.forEach { item ->
                DropdownMenuItem(text = { Text(text(item)) }, onClick = { expanded = false; select(item) })
            }
        }
    }
}
