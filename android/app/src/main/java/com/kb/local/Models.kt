package com.kb.local

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 配置（不再内置任何 Cookie / 账号 / 课表） */
data class Cfg(
    var cookie: String = "",
    var xnm: String = "2026",
    var xqm: String = "3",
    var interval: Int = 30,
    /** 主动唤醒时机：true=按当前课表智能唤醒，false=固定间隔 */
    var smartWake: Boolean = true,
    var notify: Int = 10,
    /** 下课提醒：下课后通知下一节课的课程、时间与教室 */
    var endNotify: Boolean = true,
    var lock: Int = 0,
    var theme: String = "auto",
    var authed: Boolean = false,
    var loggedIn: Boolean = false,
    var onboarded: Boolean = false,
    var currentWeek: Int = 0,
    /** 系统日历可靠提醒：写入系统日历，由系统日历 App 到点提醒，穿透国产 ROM 对后台进程的冻结 */
    var calendarReminder: Boolean = false
)

data class ZcWeek(val zs: Int, val rq: String) {
    fun startDate(): Date? = rqDate(0)
    fun endDate(): Date? = rqDate(1)

    private fun rqDate(idx: Int): Date? {
        return try {
            val parts = rq.split("/")
            if (parts.size < 2) return null
            SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(parts[idx].trim())
        } catch (e: Exception) { null }
    }
}

data class Course(
    val kcmc: String,
    val xqj: Int,
    val jcs: String,
    val zcd: String,
    val xm: String,
    val cdmc: String,
    val xf: String,
    val khfsmc: String,
    val kclb: String
)

/** 解析 full JSON 中的 kbList */
fun parseCourses(fullJson: String?): List<Course> {
    if (fullJson.isNullOrBlank()) return emptyList()
    return try {
        val root = JSONObject(fullJson)
        val arr = root.optJSONArray("kbList") ?: return emptyList()
        val out = ArrayList<Course>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(Course(
                kcmc = o.optString("kcmc", ""),
                xqj = o.optString("xqj", "1").toIntOrNull() ?: 1,
                jcs = o.optString("jcs", ""),
                zcd = o.optString("zcd", ""),
                xm = o.optString("xm", ""),
                cdmc = o.optString("cdmc", ""),
                xf = o.optString("xf", ""),
                khfsmc = o.optString("khfsmc", ""),
                kclb = o.optString("kclb", "")
            ))
        }
        out
    } catch (e: Exception) { emptyList() }
}

fun parseZc(zcJson: String?): List<ZcWeek> {
    if (zcJson.isNullOrBlank()) return emptyList()
    return try {
        val arr = JSONArray(zcJson)
        val out = ArrayList<ZcWeek>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val zs = o.optString("zs", "").toIntOrNull() ?: continue
            out.add(ZcWeek(zs, o.optString("rq", "")))
        }
        out
    } catch (e: Exception) { emptyList() }
}

/** 周次匹配：支持 11-19周 / 4周,9-19周 / 9-11周(单) 等 */
fun weekMatch(zcd: String?, w: Int): Boolean {
    if (zcd.isNullOrEmpty()) return false
    val segs = zcd.split(",", "，")
    for (raw in segs) {
        val seg = raw.trim()
        if (seg.isEmpty()) continue
        val single = seg.contains("单")
        val double = seg.contains("双")
        val nums = Regex("\\d+").findAll(seg).map { it.value.toInt() }.toList()
        if (nums.isEmpty()) continue
        var a = nums[0]
        var b = if (nums.size > 1) nums[1] else nums[0]
        if (b < a) b = a
        for (n in a..b) {
            if (single && n % 2 == 0) continue
            if (double && n % 2 == 1) continue
            if (n == w) return true
        }
    }
    return false
}

/** 节次范围："1-2" -> 1..2；"3" -> 3..3 */
fun jcRange(jcs: String?): Pair<Int, Int> {
    val nums = Regex("\\d+").findAll(jcs ?: "").map { it.value.toInt() }.toList()
    if (nums.isEmpty()) return 99 to 99
    return if (nums.size > 1) nums[0] to nums[1] else nums[0] to nums[0]
}

fun jcStart(c: Course): Int = jcRange(c.jcs).first

fun dowOfToday(): Int = ((Calendar.getInstance().get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1 // 1..7

fun inferCurrentWeek(zcList: List<ZcWeek>, stored: Int): Int {
    val now = Date()
    for (row in zcList) {
        val a = row.startDate() ?: continue
        val b = row.endDate() ?: continue
        val end = Calendar.getInstance().apply {
            time = b; set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59)
        }.time
        val start = Calendar.getInstance().apply {
            time = a; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }.time
        if (now >= start && now <= end) return row.zs
    }
    return if (stored > 0) stored else 1
}

/** 教务站内消息 */
data class JwMessage(
    val id: String,
    val title: String,
    val content: String,
    val time: String,
    val zjxx: String
)

/** 教学楼坐标（GCJ-02，高德坐标系） */
data class Building(val name: String, val lng: Double, val lat: Double)

val CAMPUS_BUILDINGS: List<Building> = listOf(
    Building("一教学楼", 113.10705230, 28.21416167),
    Building("二教学楼", 113.10653865, 28.21406241),
    Building("三教学楼", 113.10478985, 28.21417231)
)

/** 从教室名（如“三教614”“一教213”“二教学楼305”）识别所属教学楼 */
fun buildingOfRoom(cdmc: String): Building? {
    val s = cdmc.trim()
    if (s.isEmpty()) return null
    if (Regex("三教|三教学楼|3号?教学楼|3教").containsMatchIn(s)) return CAMPUS_BUILDINGS[2]
    if (Regex("二教|二教学楼|2号?教学楼|2教").containsMatchIn(s)) return CAMPUS_BUILDINGS[1]
    if (Regex("一教|一教学楼|1号?教学楼|1教").containsMatchIn(s)) return CAMPUS_BUILDINGS[0]
    return null
}

/** 仅按今天日期从教学周历推断周次，找不到返回 0（不依赖手机时钟正确与否作最终依据） */
fun inferWeekByToday(zcList: List<ZcWeek>): Int {
    val now = Date()
    for (row in zcList) {
        val a = row.startDate() ?: continue
        val b = row.endDate() ?: continue
        val end = Calendar.getInstance().apply {
            time = b; set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59)
        }.time
        val start = Calendar.getInstance().apply {
            time = a; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }.time
        if (now >= start && now <= end) return row.zs
    }
    return 0
}

fun weekRangeStr(zcList: List<ZcWeek>, w: Int): String {
    val row = zcList.firstOrNull { it.zs == w } ?: return ""
    return try {
        val parts = row.rq.split("/")
        if (parts.size < 2) "" else parts[0].takeLast(5) + " ~ " + parts[1].takeLast(5)
    } catch (e: Exception) { "" }
}

fun dateOfWeekDay(w: Int, zcList: List<ZcWeek>): Int {
    val row = zcList.firstOrNull { it.zs == w } ?: return 0
    return try {
        val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(row.rq.split("/")[0].trim())
        val cal = Calendar.getInstance(); cal.time = d
        cal.get(Calendar.DAY_OF_MONTH)
    } catch (e: Exception) { 0 }
}

/** 返回第 w 周周一到周日 7 天的「日」数字，自动处理跨月（如 9/28~10/4） */
fun weekDayDates(w: Int, zcList: List<ZcWeek>): IntArray {
    val row = zcList.firstOrNull { it.zs == w } ?: return IntArray(0)
    return try {
        val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(row.rq.split("/")[0].trim())
        val cal = Calendar.getInstance(); cal.time = d
        IntArray(7) { i ->
            (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, i) }.get(Calendar.DAY_OF_MONTH)
        }
    } catch (e: Exception) { IntArray(0) }
}

fun hm2min(s: String?): Int {
    return try {
        val p = (s ?: "00:00").split(":")
        (p[0].toIntOrNull() ?: 0) * 60 + (p.getOrNull(1)?.toIntOrNull() ?: 0)
    } catch (e: Exception) { 0 }
}

fun nowMinutes(): Int {
    val c = Calendar.getInstance()
    return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
}

fun todayString(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

/** 默认作息时间（学校统一节次时间，非账号数据） */
val DEFAULT_PERIODS: Map<Int, Pair<String, String>> = mapOf(
    1 to ("08:10" to "08:55"), 2 to ("09:00" to "09:45"),
    3 to ("10:10" to "10:55"), 4 to ("11:00" to "11:45"),
    5 to ("13:30" to "14:15"), 6 to ("14:20" to "15:05"),
    7 to ("15:20" to "16:05"), 8 to ("16:10" to "16:55"),
    9 to ("18:20" to "19:05"), 10 to ("19:10" to "19:55")
)

val PERIOD_ROWS = listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
