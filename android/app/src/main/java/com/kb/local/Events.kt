package com.kb.local

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class EventInfo(
    val title: String,
    val location: String,
    val notes: String,
    val startMs: Long,
    val endMs: Long,
    val teacher: String = "",
    val jc: String = "",
    val timeText: String = ""
)

object Events {

    /** 单次同步最多登记的提醒条数（课前 + 下课合计，留出余量避免触发系统单应用闹钟上限） */
    const val MAX_REMINDERS = 480

    /** 按周次展开整学期课程，供通知/日历使用 */
    fun buildEvents(
        courses: List<Course>,
        zcList: List<ZcWeek>,
        periods: Map<Int, Pair<String, String>>,
        studentNo: String
    ): List<EventInfo> {
        val uid = "MYKB_" + (studentNo.ifBlank { "kb" })
        val out = ArrayList<EventInfo>()
        for (row in zcList) {
            val startDate = row.startDate() ?: continue
            val startCal = Calendar.getInstance().apply {
                time = startDate
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            for (c in courses) {
                if (!weekMatch(c.zcd, row.zs)) continue
                val day = c.xqj
                if (day < 1 || day > 7) continue
                val (s, e) = jcRange(c.jcs)
                val st = periods[s]?.first ?: continue
                val et = periods[e]?.second ?: continue
                val d = (startCal.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, day - 1) }
                val sh = st.substringBefore(":").toIntOrNull() ?: continue
                val sm = st.substringAfter(":").substringBefore(":").toIntOrNull() ?: 0
                val eh = et.substringBefore(":").toIntOrNull() ?: continue
                val em = et.substringAfter(":").substringBefore(":").toIntOrNull() ?: 0
                val start = (d.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, sh); set(Calendar.MINUTE, sm) }.timeInMillis
                val end = (d.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, eh); set(Calendar.MINUTE, em) }.timeInMillis
                if (end <= start) continue
                out.add(EventInfo(
                    title = c.kcmc.ifBlank { "课程" },
                    location = c.cdmc,
                    notes = "教师:${c.xm} | 周次:${c.zcd} | ${s}-${e}节 | $uid",
                    startMs = start, endMs = end,
                    teacher = c.xm.trim(),
                    jc = "${s}-${e}节",
                    timeText = "$st-$et"
                ))
            }
        }
        return out
    }

    /**
     * 生成未来提醒（课前提醒 + 下课提醒），按触发时间排序，最多 MAX_REMINDERS 条。
     *
     *  - 课前：kind=before，ts = 上课时间 - minutes
     *  - 下课：kind=after，ts = 下课时间，附带下一节课（next*）的课程 / 时间 / 地点 / 教师
     */
    fun buildReminders(
        events: List<EventInfo>,
        minutes: Int,
        endNotify: Boolean = true,
        now: Long = System.currentTimeMillis()
    ): JSONArray {
        val arr = JSONArray()
        val sorted = events.filter { it.endMs > it.startMs }.sortedBy { it.startMs }
        if (sorted.isEmpty()) return arr
        // 去重：同一时间同一门课可能因数据重复出现多次
        val uniq = ArrayList<EventInfo>(sorted.size)
        for (ev in sorted) {
            val last = uniq.lastOrNull()
            if (last != null && last.startMs == ev.startMs && last.endMs == ev.endMs && last.title == ev.title) continue
            uniq.add(ev)
        }

        val pending = ArrayList<Pair<Long, JSONObject>>()
        if (minutes > 0) {
            for (ev in uniq) {
                val ts = ev.startMs - minutes * 60_000L
                if (ts <= now) continue
                val o = baseObj(ev).apply {
                    put("ts", ts)
                    put("kind", "before")
                    put("minutes", minutes)
                }
                pending.add(ts to o)
            }
        }
        if (endNotify) {
            for (i in uniq.indices) {
                val ev = uniq[i]
                val ts = ev.endMs
                if (ts <= now) continue
                val next = uniq.asSequence().drop(i + 1).firstOrNull { it.startMs >= ev.endMs }
                val o = baseObj(ev).apply {
                    put("ts", ts)
                    put("kind", "after")
                    put("end", ev.endMs)
                    if (next != null) {
                        put("nextTitle", next.title)
                        put("nextLocation", next.location)
                        put("nextTeacher", next.teacher)
                        put("nextJc", next.jc)
                        put("nextTime", next.timeText)
                        put("nextDay", dayLabel(ev.endMs, next.startMs))
                        put("nextStart", next.startMs)
                        put("nextEnd", next.endMs)
                    }
                }
                pending.add(ts to o)
            }
        }
        pending.sortBy { it.first }
        for ((_, o) in pending.take(MAX_REMINDERS)) arr.put(o)
        return arr
    }

    private fun baseObj(ev: EventInfo): JSONObject = JSONObject()
        .put("start", ev.startMs)
        .put("title", ev.title)
        .put("location", ev.location)
        .put("teacher", ev.teacher)
        .put("jc", ev.jc)
        .put("time", ev.timeText)

    /** 相对 fromMs 的日期标签：今天 / 明天 / 后天 / 周X / 12月20日 */
    fun dayLabel(fromMs: Long, toMs: Long): String {
        fun midnight(ms: Long): Long = Calendar.getInstance().apply {
            timeInMillis = ms
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val diff = Math.round((midnight(toMs) - midnight(fromMs)) / 86_400_000.0).toInt()
        return when {
            diff <= 0 -> "今天"
            diff == 1 -> "明天"
            diff == 2 -> "后天"
            diff in 3..6 -> {
                val cal = Calendar.getInstance().apply { timeInMillis = toMs }
                "周" + "一二三四五六日"[((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7)]
            }
            else -> SimpleDateFormat("M月d日", Locale.CHINA).format(Date(toMs))
        }
    }
}
