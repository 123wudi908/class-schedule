package com.local.coursetable.preview

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow

private val permissions = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
private val calendarStatus = MutableStateFlow("")
private fun Context.canSync() = permissions.all { checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED }

@Composable
internal fun CalendarSetting() {
    val context = LocalContext.current
    val status by calendarStatus.collectAsState()
    var enabled by remember { mutableStateOf(context.options().getBoolean("calendar", false)) }
    var confirm by remember { mutableStateOf(false) }
    fun toggle(on: Boolean) {
        enabled = on
        context.options().edit().putBoolean("calendar", on).apply()
        LessonReceiver.refresh(context, rebuildCalendar = on)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (context.canSync()) toggle(true) else calendarStatus.value = "未获得日历权限"
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text("同步至系统日历", Modifier.weight(1f), fontSize=15.sp)
        Switch(enabled, { if (it) confirm=true else toggle(false) })
    }
    if (enabled || status.isNotBlank()) Text(status.ifBlank { "同步当前学期的课程" },color=muted,fontSize=13.sp)
    if (enabled) TextButton(onClick = {
        if (context.canSync()) {
            calendarStatus.value = "正在重新同步…"
            LessonReceiver.refresh(context, rebuildCalendar = true)
        } else launcher.launch(permissions)
    }) { Text("重新同步系统日历") }
    if (confirm) AlertDialog(onDismissRequest={confirm=false},containerColor=paper,
        title={Text("同步至系统日历")},
        text={Text("将当前学期写入独立的本地日历「课表查询」。切换学期时替换应用写入的课程，关闭同步或退出登录时清除。")},
        confirmButton={TextButton(onClick={
            confirm=false
            if (context.canSync()) toggle(true) else launcher.launch(permissions)
        }) {Text("继续")}},
        dismissButton={TextButton(onClick={confirm=false}) {Text("取消")}})
}

internal fun calendarNeedsWrite(old: String?, key: String?, force: Boolean) =
    key != old || (force && key != null)

internal fun Context.syncCalendar(row: SavedTerm?, table: Timetable?, force: Boolean = false) {
    val prefs = options()
    val enabled = prefs.getBoolean("calendar",false)
    val old = prefs.getString("calendarKey",null)
    if (!enabled && old == null) return
    if (!canSync()) {
        calendarStatus.value = "请在系统中开启日历权限，已有日程可能保留"
        return
    }
    val write = enabled && row != null && table?.start != null
    val key = if (write) listOf("periods-v2", row!!.owner,row.year,row.code,table!!.start,table.courses,
        table.sectionTimes,table.customStart,table.mondays,table.official,table.customTimes).hashCode().toString() else null
    if (!calendarNeedsWrite(old, key, force)) {
        calendarStatus.value = if (key != null) table?.calendarWarning ?: "已同步到「课表查询」" else if (enabled) "等待课表与开学日" else ""
        return
    }
    val account = packageName
    val type = CalendarContract.ACCOUNT_TYPE_LOCAL
    val provider = contentResolver
    val calendars = Calendars.CONTENT_URI.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER,"true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME,account)
        .appendQueryParameter(Calendars.ACCOUNT_TYPE,type).build()
    try {
        val id = provider.query(calendars, arrayOf(Calendars._ID),
            "account_type=? AND account_name=? AND name=?", arrayOf(type,account,"schedule"),null)
            ?.use { if (it.moveToFirst()) it.getLong(0) else null }
            ?: if (!write) null else ContentUris.parseId(requireNotNull(provider.insert(calendars,ContentValues().apply {
                put(Calendars.ACCOUNT_NAME,account)
                put(Calendars.ACCOUNT_TYPE,type)
                put(Calendars.NAME,"schedule")
                put(Calendars.CALENDAR_DISPLAY_NAME,"课表查询")
                put(Calendars.CALENDAR_COLOR,0xff345ee8.toInt())
                put(Calendars.CALENDAR_ACCESS_LEVEL,Calendars.CAL_ACCESS_OWNER)
                put(Calendars.OWNER_ACCOUNT,account)
                put(Calendars.CALENDAR_TIME_ZONE,schoolZone.id)
                put(Calendars.VISIBLE,1)
                put(Calendars.SYNC_EVENTS,1)
            })))
        if (id != null) {
            val ops = arrayListOf(ContentProviderOperation.newDelete(Events.CONTENT_URI)
                .withSelection("${Events.CALENDAR_ID}=? AND ${Events.CUSTOM_APP_PACKAGE}=?",arrayOf(id.toString(),packageName)).build())
            if (write) for (c in table.courses) for (w in c.weeks) {
                val day = table.date(w,c.dayOfWeek) ?: continue
                val times = table.slots(c)
                ops.add(ContentProviderOperation.newInsert(Events.CONTENT_URI)
                    .withValue(Events.CALENDAR_ID,id).withValue(Events.TITLE,c.name)
                    .withValue(Events.CUSTOM_APP_PACKAGE,packageName)
                    .withValue(Events.EVENT_LOCATION,c.room).withValue(Events.DESCRIPTION,c.teacher)
                    .withValue(Events.DTSTART,day.atTime(times.first().start).epoch())
                    .withValue(Events.DTEND,day.atTime(times.last().end).epoch())
                    .withValue(Events.EVENT_TIMEZONE,schoolZone.id).build())
            }
            provider.applyBatch(CalendarContract.AUTHORITY,ops)
        }
        prefs.edit().putString("calendarKey",key).apply()
        calendarStatus.value = when {
            write -> table?.calendarWarning ?: "已同步到「课表查询」"
            enabled -> "等待课表与开学日"
            else -> ""
        }
    } catch (_: Exception) {
        calendarStatus.value = "系统日历同步失败，请检查权限和本地日历支持"
    }
}
