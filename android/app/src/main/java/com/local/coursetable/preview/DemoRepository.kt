package com.local.coursetable.preview

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.Callable

// The preview DB contains a single, isolated demo term. A metadata row also marks
// a successfully initialized but empty database, so empty imports are not retried.
@Entity
data class DemoConfig(
    @PrimaryKey val id: Int,
    val semesterStart: String?,
    val fixedNow: String,
    val times: String,
    val notices: String
)

@Entity
data class DemoCourse(
    @PrimaryKey val position: Int,
    val name: String,
    val teacher: String,
    val room: String,
    val dayOfWeek: Int,
    val startSection: Int,
    val endSection: Int
)

@Entity(
    primaryKeys = ["position", "week"],
    foreignKeys = [ForeignKey(
        entity = DemoCourse::class,
        parentColumns = ["position"],
        childColumns = ["position"],
        onDelete = ForeignKey.CASCADE
    )]
)
data class DemoWeek(val position: Int, val week: Int)

@Dao
interface DemoDao {
    @Query("SELECT * FROM DemoConfig WHERE id = 1")
    fun config(): DemoConfig?

    @Query("SELECT * FROM DemoCourse ORDER BY position")
    fun courses(): List<DemoCourse>

    @Query("SELECT * FROM DemoWeek ORDER BY position, week")
    fun weeks(): List<DemoWeek>

    @Query("DELETE FROM DemoCourse")
    fun clearCourses()

    @Query("DELETE FROM DemoConfig")
    fun clearConfig()

    @Insert fun insertConfig(config: DemoConfig)
    @Insert fun insertCourses(rows: List<DemoCourse>)
    @Insert fun insertWeeks(rows: List<DemoWeek>)
}

@Database(entities = [DemoConfig::class, DemoCourse::class, DemoWeek::class], version = 1, exportSchema = false)
abstract class DemoDatabase : RoomDatabase() {
    abstract fun dao(): DemoDao
}

private fun DemoDao.read(): Timetable? {
    val config = config() ?: return null
    val byCourse = weeks().groupBy({ it.position }, { it.week })
    val classes = courses().map {
        Course(it.name, it.teacher, it.room, it.dayOfWeek, it.startSection, it.endSection, byCourse.getValue(it.position))
    }
    val notices = JSONArray(config.notices)
    return Timetable(
        config.semesterStart?.let { LocalDate.parse(it) },
        LocalDateTime.parse(config.fixedNow),
        parseTimes(JSONArray(config.times)),
        classes,
        List(notices.length(), notices::getString)
    )
}

private fun DemoDao.replace(table: Timetable) {
    val times = JSONArray()
    for (block in table.sectionTimes) {
        times.put(JSONArray().put(block.startSection).put(block.endSection).put(block.start.toString()).put(block.end.toString()))
    }
    clearCourses()
    clearConfig()
    insertConfig(DemoConfig(1, table.start?.toString(), table.now.toString(), times.toString(), JSONArray(table.warnings).toString()))
    insertCourses(table.courses.mapIndexed { i, c ->
        DemoCourse(i, c.name, c.teacher, c.room, c.dayOfWeek, c.startSection, c.endSection)
    })
    insertWeeks(table.courses.flatMapIndexed { i, c -> c.weeks.map { DemoWeek(i, it) } })
}

internal fun DemoDatabase.openDemo(reset: Boolean, source: () -> JSONObject): Timetable =
    runInTransaction(Callable {
        val dao = dao()
        importDemo(dao.read(), reset, source, dao::replace)
    })

class DemoRepository(context: Context) {
    private val app = context.applicationContext

    fun load(): Timetable = open(false)
    fun reset(): Timetable = open(true)

    private fun open(reset: Boolean): Timetable {
        val db = Room.databaseBuilder(app, DemoDatabase::class.java, "demo-v1.db").build()
        return try {
            db.openDemo(reset) {
                app.assets.open("demo.json").bufferedReader().use { JSONObject(it.readText()) }
            }
        } finally {
            db.close()
        }
    }
}
