package com.local.coursetable.preview

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ScheduleState(
    val table: Timetable? = null,
    val week: Int = 1,
    val busy: Boolean = false,
    val error: String? = null
)

class ScheduleViewModel(application: Application) : AndroidViewModel(application) {
    private val mutable = MutableStateFlow(ScheduleState())
    val state = mutable.asStateFlow()

    init {
        load()
    }

    fun load(reset: Boolean = false) {
        val old = mutable.value
        if (old.busy) return
        mutable.value = old.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val table = withContext(Dispatchers.IO) {
                    val repository = DemoRepository(getApplication<Application>())
                    if (reset) repository.reset() else repository.load()
                }
                mutable.value = ScheduleState(table, table.currentWeek ?: 1)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val error = if (reset) "重置失败，已保留原课表" else "无法读取演示课表"
                mutable.value = old.copy(error = error)
            }
        }
    }

    fun selectWeek(week: Int) {
        val state = mutable.value
        if (!state.busy && week in 1..maxOf(30, state.table?.currentWeek ?: 1)) {
            mutable.value = state.copy(week = week)
        }
    }
}
