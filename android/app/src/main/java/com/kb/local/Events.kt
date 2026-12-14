package com.kb.local

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

data class EventInfo(
    val title: String,
    val location: String,
    val notes: String,
    val startMs: Long,
    val endMs: Long
)

object Events {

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
                out.add(EventInfo(
                    title = c.kcmc.ifBlank { "课程" },
                    location = c.cdmc,
                    notes = "教师:${c.xm} | 周次:${c.zcd} | ${s}-${e}节 | $uid",
                    startMs = start, endMs = end
                ))
            }
        }
        return out
    }

    /** 生成未来课前提醒（限制条数） */
    fun buildReminders(events: List<EventInfo>, minutes: Int): JSONArray {
        val arr = JSONArray()
        if (minutes <= 0) return arr
        val now = System.currentTimeMillis()
        val list = events.map { ev ->
            JSONObject()
                .put("ts", ev.startMs - minutes * 60000L)
                .put("title", ev.title)
                .put("location", ev.location)
                .put("note", ev.notes.split(" | ").firstOrNull() ?: "")
                .also { it.put("ts", ev.startMs - minutes * 60000L) }
        }.filter { (it.optLong("ts") > now) }
            .sortedBy { it.optLong("ts") }
            .take(120)
        for (o in list) arr.put(o)
        return arr
    }
}
