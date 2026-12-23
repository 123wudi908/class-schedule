package com.local.coursetable.preview

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.*
import android.content.ComponentName
import android.content.Context
import android.os.Build
import kotlinx.coroutines.*
import java.time.LocalDateTime

data class Exam(val name: String, val time: String, val room: String, val note: String) {
    val at: LocalDateTime? get() = runCatching {
        val parts = Regex("""(\d{4})[-年/.](\d{1,2})[-月/.](\d{1,2}).*?(\d{1,2})[:：](\d{2})""")
            .find(time)?.groupValues?.drop(1)?.map(String::toInt) ?: return null
        LocalDateTime.of(parts[0], parts[1], parts[2], parts[3], parts[4])
    }.getOrNull()
}

private fun Course.description() = "$name · 周${"一二三四五六日"[dayOfWeek-1]} $startSection–$endSection 节 " +
    room + " " + weekText(weeks) + " " + teacher + " " + campus

internal fun Timetable.compareWith(prior: Timetable?): List<String> {
    if (prior == null) return emptyList()
    fun Timetable.items() = courses.filterNot { it.personal }.map { it.description() }.sorted()
    val before = prior.items().toMutableList()
    val added = items().filterNot { before.remove(it) }
    return before.map { "原  $it" } + added.map { "新  $it" }
}

// Only pair unambiguous matches. For multiple possible matches retain the original rows.
internal fun Timetable.changeDetails(prior: Timetable?): List<String> {
    if (prior == null) return emptyList()
    val before = prior.courses.filterNot { it.personal }.toMutableList()
    val added = courses.filterNot { it.personal }.filterNot { course ->
        val i = before.indexOfFirst { it.description() == course.description() }
        if (i >= 0) before.removeAt(i)
        i >= 0
    }.toMutableList()
    val result = mutableListOf<String>()
    for (old in before) {
        val new = added.singleOrNull { it.name == old.name && it.teacher == old.teacher }
        if (new == null || before.count { it.name == old.name && it.teacher == old.teacher } != 1) {
            result.add("原  " + old.description())
            continue
        }
        added.remove(new)
        fun Course.whenText() = weekday(dayOfWeek) + " $startSection–$endSection 节 · " + weekText(weeks)
        fun Course.whereText() = listOf(campus,room).filter { it.isNotBlank() }.joinToString(" ").ifEmpty { "待定" }
        val differences = mutableListOf(old.name)
        if (old.whenText() != new.whenText()) differences.add("时间  ${old.whenText()} → ${new.whenText()}")
        else differences.add(old.whenText())
        if (old.whereText() != new.whereText()) differences.add("地点  ${old.whereText()} → ${new.whereText()}")
        result.add(differences.joinToString("\n"))
    }
    return result + added.map { "新  " + it.description() }
}

internal fun Context.changesNotice(table: Timetable) {
    val manager = getSystemService(NotificationManager::class.java)
    if (!options().getBoolean("changes", false) || table.changes.isEmpty() || !manager.areNotificationsEnabled()) return
    if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
        NotificationChannel("changes", "课表变更", NotificationManager.IMPORTANCE_DEFAULT))
    runCatching { manager.notify(103, notice("changes", "课表有变更", table.changes.take(6).joinToString("\n")).build()) }
}

internal fun Context.configureSync(enabled: Boolean): Boolean {
    val jobs = getSystemService(JobScheduler::class.java)
    val ok = if (!enabled) { jobs.cancel(250); true } else runCatching {
        jobs.schedule(JobInfo.Builder(250, ComponentName(this, SyncJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
            .setPeriodic(6 * 60 * 60 * 1000L).build()) == JobScheduler.RESULT_SUCCESS
    }.getOrDefault(false)
    options().edit().putBoolean("background", enabled && ok).apply()
    return enabled && ok
}

class SyncJob : JobService() {
    private var running: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        running = CoroutineScope(Dispatchers.Main).launch {
            val retry = try {
                withTimeout(120000) { withContext(Dispatchers.IO) { synchronize() } }
                false
            } catch (_: TimeoutCancellationException) { true }
            catch (e: CancellationException) { throw e }
            catch (_: java.io.IOException) { true }
            catch (_: Exception) { false }
            jobFinished(params, retry)
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return true
    }

    private suspend fun synchronize() {
        if (foreground || !options().getBoolean("background", false)) return
        val db = PersonalStore.get(application)
        val dao = db.dao()
        val account = dao.active() ?: return
        val secret = account.encrypted ?: return
        val old = dao.find(account.owner, account.year, account.code) ?: return
        val previous = old.read()
        val http = SchoolHttp()
        if (!http.restore(SessionVault.open(old.owner, secret))) return
        val term = Term(old.year, old.code)
        if (!http.terms().contains(term)) return
        val raw = http.fetch(term, null, old.owner)
        if (raw.table.courses.isEmpty() && previous.courses.any { !it.personal }) return
        val table = http.enrich(raw, previous).table
        currentCoroutineContext().ensureActive()
        // A late response must never undo a logout, term switch or manual edit.
        db.runInTransaction {
            val current = dao.active() ?: return@runInTransaction
            if (!foreground && options().getBoolean("background", false) &&
                current.owner == old.owner && current.year == old.year && current.code == old.code &&
                secret.contentEquals(current.encrypted) && dao.find(old.owner,old.year,old.code) == old) {
                dao.put(old.copy(payload=table.encode(), updated=schoolNow().toLocalDate().toString(), attempted=0))
                if (table.compareWith(previous).isNotEmpty()) changesNotice(table)
                LessonReceiver.refresh(application)
            }
        }
    }

    companion object { @Volatile var foreground = false }
}
