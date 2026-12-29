package com.local.coursetable.preview

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.DayOfWeek
import java.time.LocalDate

internal sealed interface SchoolDialog {
    class Progress(val hint: String, val qr: Bitmap? = null) : SchoolDialog
    class Problem(val hint: String) : SchoolDialog
    class Records(val title: String, val lines: List<String>) : SchoolDialog
    data object Preferences : SchoolDialog
    data object Settings : SchoolDialog
    data object ConfirmEmpty : SchoolDialog
}

internal data class ScheduleState(
    val table: Timetable? = null,
    val saved: List<Term> = emptyList(),
    val updated: String = "",
    val suggested: Term? = null,
    val week: Int = 1,
    val busy: Boolean = false,
    val error: String? = null,
    val signedIn: Boolean = false,
    val options: TermOptions? = null,
    val term: Term? = null,
    val dialog: SchoolDialog? = null
)

internal class ScheduleViewModel(application: Application) : AndroidViewModel(application) {
    val updates = UpdateMonitor(application, viewModelScope)
    private val mutable = MutableStateFlow(ScheduleState())
    val state = mutable.asStateFlow()
    private var session: SchoolHttp? = null
    private var owner: String? = null
    private var pending: PersonalSchedule? = null
    private var task: Job? = null
    private val network = Mutex()

    private val db = PersonalStore.get(application)
    private val dao = db.dao()
    private var cached: SavedTerm? = null
    private val prefs = application.getSharedPreferences("appearance", 0)
    private val _appearance = MutableStateFlow(Appearance(prefs.getInt("theme", 0), prefs.getBoolean("teachers", false)))
    val appearance = _appearance.asStateFlow()

    fun appearance(value: Appearance) {
        _appearance.value = value
        prefs.edit().putInt("theme", value.theme).putBoolean("teachers", value.teachers).apply()
    }

    private val _daily = MutableStateFlow(prefs.getBoolean("daily", true))
    val daily = _daily.asStateFlow()
    fun setDaily(enabled: Boolean) {
        _daily.value = enabled
        prefs.edit().putBoolean("daily", enabled).apply()
    }

    init {
        local {
            val active = withContext(Dispatchers.IO) { dao.active() }
            if (active != null) {
                val row = withContext(Dispatchers.IO) {
                    requireNotNull(dao.find(active.owner, active.year, active.code))
                }
                restoreRow(row)
                val http = withContext(Dispatchers.IO) {
                    runCatching {
                        val sealed = active.encrypted ?: return@runCatching null
                        SchoolHttp().takeIf { it.restore(SessionVault.open(active.owner, sealed)) }
                    }.getOrNull()
                }
                session = http
                mutable.value = mutable.value.copy(signedIn = http != null)
            }
        }
    }

    private fun local(block: suspend () -> Unit) {
        if (mutable.value.busy) return
        dismiss()
        mutable.value = mutable.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                block()
                LessonReceiver.refresh(getApplication<Application>())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutable.value = mutable.value.copy(error = "本地数据读写失败，请检查可用空间")
            } finally {
                mutable.value = mutable.value.copy(busy = false)
            }
        }
    }

    private suspend fun restoreRow(row: SavedTerm) {
        val (table, saved) = withContext(Dispatchers.IO) {
            row.read() to dao.list(row.owner)
        }
        owner = row.owner
        cached = row
        mutable.value = mutable.value.copy(table = table, week = table.currentWeek ?: 1,
            term = Term(row.year, row.code), saved = saved, updated = table.syncedAt.ifBlank { row.updated },
            suggested = mutable.value.options?.marked?.takeIf { Term(row.year, row.code).isBefore(it) })
    }

    fun switchTo(term: Term) {
        val account = owner ?: return
        local {
            val row = withContext(Dispatchers.IO) {
                val row = requireNotNull(dao.find(account, term.year, term.code))
                row.read()
                dao.activate(requireNotNull(dao.active()).copy(year = term.year, code = term.code))
                row
            }
            restoreRow(row)
        }
    }

    fun readBackgroundChanges() {
        val old = cached ?: return
        if (mutable.value.busy) return
        viewModelScope.launch {
            val row = withContext(Dispatchers.IO) { runCatching { dao.find(old.owner, old.year, old.code) }.getOrNull() }
            if (row != null && row.payload != old.payload && cached === old && !mutable.value.busy) {
                val table = runCatching { row.read() }.getOrNull() ?: return@launch
                cached = row
                mutable.value = mutable.value.copy(table=table, updated=table.syncedAt, week=mutable.value.week.coerceIn(1,table.lastWeek))
            }
        }
    }

    fun markChangesRead() {
        val table = mutable.value.table ?: return
        if (table.changes.isNotEmpty()) prefs.edit().putString("changesRead", changeKey(table)).apply()
    }

    private fun changeKey(table: Timetable) = "${owner?.hashCode()}/${mutable.value.term}/${table.changesAt}/${table.changes.hashCode()}"
    fun unread(table: Timetable) = table.changes.isNotEmpty() && prefs.getString("changesRead", null) != changeKey(table)

    fun preferences() {
        if (mutable.value.busy) return
        dismiss()
        show(SchoolDialog.Preferences)
    }

    fun autoRefresh() {
        val old = mutable.value
        val row = cached ?: return
        val term = old.term ?: return
        if (!_daily.value || old.busy || old.dialog != null || session == null || task?.isActive == true) return
        if (!shouldRefresh(if (old.table?.syncedAt.isNullOrEmpty()) "" else row.updated, row.attempted, schoolNow().toLocalDate(), System.currentTimeMillis())) return
        query(term, null, true)
    }

    fun selectWeek(week: Int) {
        val state = mutable.value
        if (!state.busy && week in 1..(state.table?.lastWeek ?: 30)) {
            mutable.value = state.copy(week = week)
        }
    }

    fun tick() {
        val old = mutable.value
        val table = old.table ?: return
        if (old.term == null) return
        val fresh = table.copy(now = schoolNow())
        val follow = old.week == (table.currentWeek ?: 1)
        mutable.value = old.copy(table = fresh, week = if (follow) fresh.currentWeek ?: 1 else old.week)
    }

    fun dismiss() {
        task?.cancel()
        pending = null
        mutable.value = mutable.value.copy(dialog = null)
    }

    fun logout(clear: Boolean = false) {
        local {
            withContext(Dispatchers.IO) {
                db.runInTransaction {
                    dao.hide()
                    if (clear) dao.clear()
                }
            }
            session = null
            owner = null
            cached = null
            mutable.value = ScheduleState()
        }
    }

    private fun show(dialog: SchoolDialog) {
        mutable.value = mutable.value.copy(dialog = dialog)
    }

    private fun runTask(hint: String, automatic: Boolean = false, action: suspend () -> Unit) {
        dismiss()
        if (!automatic) show(SchoolDialog.Progress(hint))
        task = viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                if (e is SchoolError && e.expired) {
                    withContext(Dispatchers.IO) { runCatching { dao.expire() } }
                    session = null
                    mutable.value = mutable.value.copy(signedIn = false, options = null)
                }
                val message = when (e) {
                    is SchoolError -> e.hint
                    is SocketTimeoutException -> "请求超时，请稍后重试"
                    is IOException -> "连接失败，请检查网络后重试"
                    else -> "$hint 失败（${e.javaClass.simpleName}）"
                }
                if (automatic) mutable.value = mutable.value.copy(error = message)
                else show(SchoolDialog.Problem(message))
            }
        }
    }

    fun openSchool() {
        val old = mutable.value
        if (old.busy) return
        if (old.options != null) {
            dismiss()
            return show(SchoolDialog.Settings)
        }
        runTask("正在获取微信二维码") {
            val http = session ?: SchoolHttp().also { fresh ->
                fresh.login { step ->
                    val bitmap = step.qr?.let { bytes ->
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                        if (bounds.outWidth !in 1..2048 || bounds.outHeight !in 1..2048)
                            throw SchoolError("二维码图片异常，请重试")
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            ?: throw SchoolError("二维码图片异常，请重试")
                    }
                    show(SchoolDialog.Progress(step.hint, bitmap))
                }
                // A new sign-in must never inherit the previous account's preview.
                if (old.term != null) {
                    withContext(Dispatchers.IO) { dao.hide() }
                    LessonReceiver.refresh(getApplication<Application>())
                    cached = null
                    mutable.value = ScheduleState()
                }
                owner = null
                session = fresh
                mutable.value = mutable.value.copy(signedIn = true)
            }
            show(SchoolDialog.Progress("正在读取教务学期"))
            val terms = schoolRequest { http.terms() }
            mutable.value = mutable.value.copy(options = terms)
            if (mutable.value.term == null && terms.marked != null) {
                query(terms.marked, null, known = terms)
            } else show(SchoolDialog.Settings)
        }
    }

    // Serialize requests on the same session even if a cancelled socket is still closing.
    private suspend fun <T : Any> schoolRequest(block: suspend () -> T): T =
        withTimeoutOrNull(50000) {
            network.withLock { withContext(Dispatchers.IO) { block() } }
        } ?: throw SchoolError("教务请求超时，请重试")

    fun query(term: Term, start: LocalDate?, automatic: Boolean = false, known: TermOptions? = null, resetDate: Boolean = false) {
        val http = session ?: return
        val old = mutable.value
        if (old.busy || (term != old.term && old.options?.contains(term) != true) ||
            (start != null && start.dayOfWeek != DayOfWeek.MONDAY)) return
        val expected = owner
        runTask("正在查询个人课表", automatic) {
            if (automatic) {
                val attempt = requireNotNull(cached).copy(attempted = System.currentTimeMillis())
                cached = attempt
                withContext(Dispatchers.IO) { dao.attempt(attempt.owner, attempt.year, attempt.code, attempt.attempted) }
            }
            val (fetched, options) = schoolRequest {
                if (!http.authenticated()) expired()
                val options = known ?: http.terms()
                (if (options.contains(term)) http.fetch(term, start, expected) else null) to options
            }
            mutable.value = mutable.value.copy(options = options, suggested = options.marked?.takeIf { it != term && term.isBefore(it) })
            if (fetched == null) throw SchoolError("教务系统未提供此学期，请重新选择")
            val previous = try {
                withContext(Dispatchers.IO) { dao.find(fetched.owner, term.year, term.code)?.read() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                throw SchoolError("已收到课表，本地缓存读取失败")
            }
            val result = network.withLock {
                withContext(Dispatchers.IO) { http.enrich(fetched, if (resetDate) previous?.copy(customStart=false) else previous, start) }
            }
            val table = result.table
            if (fetched.table.needsEmptyConfirmation(previous?.courses?.any { !it.personal } == true ||
                    old.table?.courses?.any { !it.personal } == true)) {
                if (automatic) {
                    mutable.value = mutable.value.copy(error = "教务返回空课表，已保留缓存。请手动刷新确认")
                } else {
                    pending = result
                    show(SchoolDialog.ConfirmEmpty)
                }
            } else save(result)
        }
    }

    fun confirmEmpty() { pending?.let { save(it) } }

    private fun save(result: PersonalSchedule) {
        val old = mutable.value
        val ticket = session?.snapshot()
        local {
            val term = result.term
            val (row, encrypted) = withContext(Dispatchers.IO) {
                val encrypted = runCatching { ticket?.let { SessionVault.seal(result.owner, it) } }.getOrNull()
                val row = SavedTerm(result.owner, term.year, term.code, result.table.encode(),
                    schoolNow().toLocalDate().toString(), 0)
                db.runInTransaction {
                    dao.put(row)
                    dao.activate(Active(owner = row.owner, year = row.year, code = row.code, encrypted = encrypted))
                }
                row to encrypted
            }
            restoreRow(row)
            if (old.term == term && old.table != null && result.table.compareWith(old.table).isNotEmpty())
                getApplication<Application>().changesNotice(result.table)
            val unchanged = old.term == term && old.table?.start == result.table.start
            mutable.value = mutable.value.copy(
                week = if (unchanged && old.week <= result.table.lastWeek) old.week else mutable.value.week,
                error = if (encrypted == null) "课表已保存，登录状态未保存" else null)
        }
    }

    private fun updateTable(table: Timetable, showExams: Boolean = false) {
        val row = cached ?: return
        local {
            val saved = withContext(Dispatchers.IO) { row.copy(payload = table.encode()).also { dao.put(it) } }
            cached = saved
            mutable.value = mutable.value.copy(table = table, week = if (table.start == mutable.value.table?.start) mutable.value.week else table.currentWeek ?: 1)
            if (showExams) show(SchoolDialog.Records("考试安排", table.exams.map { it.name + " · " + it.countdown(table) + "\n" + it.time + "  " + it.room }.ifEmpty { listOf("暂无考试") }))
        }
    }

    fun editPersonal(index: Int, course: Course?) {
        val table = mutable.value.table ?: return
        val items = table.courses.toMutableList()
        if (index < 0 && course != null) items.add(course)
        else if (items.getOrNull(index)?.personal == true) {
            if (course == null) items.removeAt(index) else items[index]=course
        } else return
        updateTable(table.copy(courses=items))
    }

    private fun extraQuery(action: suspend (SchoolHttp,Term,Timetable) -> Unit) {
        val http = session ?: return
        val table = mutable.value.table ?: return
        val term = mutable.value.term ?: return
        val account = owner ?: return
        runTask("正在查询教务信息") {
            schoolRequest {
                if (!http.authenticated()) expired()
                if (!http.terms().contains(term)) throw SchoolError("学期不可用")
                http.fetch(term, null, account)
            }
            action(http,term,table)
        }
    }

    fun queryExams() = extraQuery { http,term,table ->
        val exams = schoolRequest { http.exams(term) }
        if (exams.isEmpty() && table.exams.isNotEmpty()) throw SchoolError("查询结果为空，已保留原考试")
        val updated = table.copy(exams=exams, examsUpdated=schoolNow().toString().replace('T',' '))
        updateTable(updated, true)
    }

    fun adjustments(course: Course) = extraQuery { http,_,_ ->
        val lines = schoolRequest { http.adjustment(course.classId) }
        show(SchoolDialog.Records("调课详情", lines))
    }

    fun setTimes(times: List<SectionTime>) {
        val table = mutable.value.table ?: return
        updateTable(table.withSettings(table.customStart, table.start, times))
    }

    fun restoreOfficial() {
        val table = mutable.value.table ?: return
        val keepDate = table.customStart && table.mondays.isEmpty()
        val keepTimes = table.campuses.isEmpty() || table.campuses.any { it !in table.official }
        updateTable(table.withSettings(keepDate, table.start, table.customTimes.takeIf { keepTimes }))
    }

    fun setStart(start: LocalDate?) {
        if (start != null && start.dayOfWeek != DayOfWeek.MONDAY) return
        val table = mutable.value.table ?: return
        updateTable(table.withSettings(start != null, start, table.customTimes))
    }
}
