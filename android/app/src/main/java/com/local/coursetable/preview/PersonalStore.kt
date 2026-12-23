package com.local.coursetable.preview

import androidx.room.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

@Entity(primaryKeys = ["owner", "year", "code"])
internal data class SavedTerm(
    val owner: String, val year: Int, val code: Int, val payload: String,
    val updated: String, val attempted: Long
) {
    fun read(): Timetable {
        val obj = JSONObject(payload)
        val rows = obj.getJSONArray("rows")
        val times = parseTimes(obj.getJSONArray("times"))
        val courses = List(rows.length()) {
            val r = rows.getJSONArray(it)
            val weeks = r.getJSONArray(6)
            Course(r.getString(0), r.getString(1), r.getString(2), r.getInt(3), r.getInt(4),
                r.getInt(5), List(weeks.length(), weeks::getInt), r.optString(7, ""), r.optString(8, ""), r.optBoolean(9), r.optString(10, ""), r.optBoolean(11)).also { c ->
                require(c.dayOfWeek in 1..7 && c.startSection in 1..c.endSection && c.endSection <= times.last().endSection)
            }
        }
        val warnings = obj.getJSONArray("warnings")
        val start = obj.optString("start").takeIf { it.isNotEmpty() }?.let(LocalDate::parse)
        val dates = obj.optJSONObject("mondays") ?: JSONObject()
        val slots = obj.optJSONObject("official") ?: JSONObject()
        // 2.1.x stored only a manual date and six time blocks.
        val legacy = !obj.has("mondays")
        val custom = obj.optJSONArray("customTimes")?.let(::parseTimes)
            ?: times.takeIf { legacy && times != parseTimes(JSONArray(defaultTimes)) }
        return Timetable(start, schoolNow(), times, courses, List(warnings.length(), warnings::getString),
            dates.keys().asSequence().associate { it.toInt() to LocalDate.parse(dates.getString(it)) },
            slots.keys().asSequence().associateWith { parseTimes(slots.getJSONArray(it)) },
            obj.optBoolean("customStart", legacy && start != null), custom, obj.optString("syncedAt"), obj.optString("syncNote"),
            obj.optJSONArray("changes")?.let { List(it.length(), it::getString) }.orEmpty(),
            obj.optJSONArray("exams")?.let { list ->
                List(list.length()) { i -> list.getJSONArray(i).let { Exam(it.getString(0), it.getString(1), it.getString(2), it.getString(3)) } }
            }.orEmpty(), obj.optString("examsUpdated"), obj.optString("changesAt"))
    }
}

internal fun Timetable.encode(): String {
    val rows = JSONArray()
    for (c in courses) rows.put(JSONArray().put(c.name).put(c.teacher).put(c.room)
        .put(c.dayOfWeek).put(c.startSection).put(c.endSection).put(JSONArray(c.weeks)).put(c.campusId).put(c.campus).put(c.adjusted).put(c.classId).put(c.personal))
    fun encodeTimes(list: List<SectionTime>) = JSONArray().apply {
        for (t in list) put(JSONArray().put(t.startSection).put(t.endSection)
            .put(t.start.toString()).put(t.end.toString()))
    }
    val dates = JSONObject()
    mondays.forEach { (week, date) -> dates.put(week.toString(), date.toString()) }
    val slots = JSONObject()
    official.forEach { (id, list) -> slots.put(id, encodeTimes(list)) }
    return JSONObject().put("start", start?.toString().orEmpty()).put("rows", rows)
        .put("mondays", dates).put("official", slots).put("customStart", customStart)
        .put("customTimes", customTimes?.let(::encodeTimes)).put("syncedAt", syncedAt).put("syncNote", syncNote)
        .put("changes", JSONArray(changes)).put("changesAt", changesAt).put("examsUpdated", examsUpdated)
        .put("exams", JSONArray().apply { exams.forEach { put(JSONArray(listOf(it.name,it.time,it.room,it.note))) } })
        .put("times", encodeTimes(sectionTimes)).put("warnings", JSONArray(warnings)).toString()
}

internal fun shouldRefresh(updated: String, attempted: Long, today: LocalDate, now: Long) =
    updated != today.toString() && (attempted <= 0 || now < attempted || now - attempted >= 300_000)

@Entity
internal data class Active(@PrimaryKey val id: Int = 1, val owner: String, val year: Int,
    val code: Int, val encrypted: ByteArray?)

@Dao
internal interface PersonalDao {
    @Query("SELECT * FROM Active WHERE id=1") fun active(): Active?
    @Query("SELECT * FROM SavedTerm WHERE owner=:owner AND year=:year AND code=:code")
    fun find(owner: String, year: Int, code: Int): SavedTerm?
    @Query("SELECT year, code FROM SavedTerm WHERE owner=:owner ORDER BY year DESC, code DESC")
    fun list(owner: String): List<Term>
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun put(term: SavedTerm)
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun activate(row: Active)
    @Query("UPDATE SavedTerm SET attempted=:time WHERE owner=:owner AND year=:year AND code=:code")
    fun attempt(owner: String, year: Int, code: Int, time: Long)
    @Query("DELETE FROM Active") fun hide()
    @Query("UPDATE Active SET encrypted=NULL") fun expire()
    @Query("DELETE FROM SavedTerm") fun clear()
}

@Database(entities = [SavedTerm::class, Active::class], version = 1, exportSchema = false)
internal abstract class PersonalStore : RoomDatabase() {
    abstract fun dao(): PersonalDao
    companion object {
        @Volatile private var instance: PersonalStore? = null
        fun get(app: android.app.Application): PersonalStore = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(app, PersonalStore::class.java, "personal-v1.db")
                .build().also { instance = it }
        }
    }
}
