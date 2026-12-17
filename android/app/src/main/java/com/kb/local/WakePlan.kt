package com.kb.local

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 按当前课表生成后台「主动唤醒」时间点（后台刷新 / 教务消息检查共用）。
 *
 * 规则：
 *  - 有课日：第一节课前 25 分钟；每段课下课后 2 分钟；间隔较长的下一段课前 15 分钟；
 *            另在午间 12:30、下午 15:30、傍晚 17:45、晚间 20:30 兜底（落在上课时间内则跳过）
 *  - 无课日：09:00 / 13:00 / 17:30 / 21:00
 *  - 23:00–06:30 静默不唤醒（课前提醒仍由独立的精确闹钟按时触发）
 *  - 没有本地课表时返回 null，调用方回退到固定间隔
 */
object WakePlan {
    private const val QUIET_START_MIN = 23 * 60          // 23:00
    private const val QUIET_END_MIN = 6 * 60 + 30        // 06:30
    private const val MIN_GAP_MS = 20 * 60_000L          // 两个唤醒点至少间隔 20 分钟

    data class Point(val at: Long, val label: String)

    /** 取 now 之后的下一个唤醒点（最多向后找 4 天） */
    fun next(ctx: Context, now: Long = System.currentTimeMillis()): Point? {
        val courses = parseCourses(Store.fullJson)
        if (courses.isEmpty()) return null
        val zc = parseZc(Store.zcJson)
        val week = resolveWeek(zc)
        val periods = Store.loadPeriods()
        val base = Calendar.getInstance().apply { timeInMillis = now }
        for (offset in 0..3) {
            val day = (base.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, offset)
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            val pts = planForDay(day, week, courses, periods)
            val hit = pts.firstOrNull { it.at > now + 30_000L }
            if (hit != null) return hit
        }
        return null
    }

    /** 当前周次：优先按教学周历+今天日期推断，其次后台探测结果/上次记录 */
    fun resolveWeek(zc: List<ZcWeek> = parseZc(Store.zcJson)): Int {
        val inferred = inferWeekByToday(zc)
        if (inferred > 0) return inferred
        val bg = Store.bgWeek
        if (bg > 0) return bg
        val cfgWeek = Store.loadCfg().currentWeek
        return if (cfgWeek > 0) cfgWeek else 0
    }

    /** 某一天的唤醒点（按时间升序） */
    fun planForDay(
        dayStart: Calendar,
        week: Int,
        courses: List<Course>,
        periods: Map<Int, Pair<String, String>>
    ): List<Point> {
        val dow = ((dayStart.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1
        data class Slot(val start: Long, val end: Long, val name: String)
        val slots = ArrayList<Slot>()
        for (c in courses) {
            if (c.xqj != dow || !weekMatch(c.zcd, week)) continue
            val (s, e) = jcRange(c.jcs)
            val st = periods[s]?.first ?: continue
            val et = periods[e]?.second ?: continue
            val sh = st.substringBefore(":").toIntOrNull() ?: continue
            val sm = st.substringAfter(":").substringBefore(":").toIntOrNull() ?: 0
            val eh = et.substringBefore(":").toIntOrNull() ?: continue
            val em = et.substringAfter(":").substringBefore(":").toIntOrNull() ?: 0
            val start = (dayStart.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, sh); set(Calendar.MINUTE, sm) }.timeInMillis
            val end = (dayStart.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, eh); set(Calendar.MINUTE, em) }.timeInMillis
            if (end > start) slots.add(Slot(start, end, c.kcmc.ifBlank { "课程" }))
        }
        slots.sortBy { it.start }

        fun ts(h: Int, m: Int): Long =
            (dayStart.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m) }.timeInMillis

        val raw = ArrayList<Pair<Long, String>>()
        if (slots.isNotEmpty()) {
            var prevEnd = Long.MIN_VALUE
            for ((idx, s) in slots.withIndex()) {
                val gap = if (prevEnd == Long.MIN_VALUE) Long.MAX_VALUE else s.start - prevEnd
                // 当天第一节课前 25 分钟；午休/晚休后间隔 ≥ 90 分钟的课，课前 15 分钟再唤醒一次
                if (idx == 0) raw.add((s.start - 25 * 60_000L) to "第一节课前")
                else if (gap >= 90 * 60_000L) raw.add((s.start - 15 * 60_000L) to "课前 · ${s.name.take(8)}")
                // 每段课结束后 2 分钟：检查调课 / 新消息
                raw.add((s.end + 2 * 60_000L) to "下课后 · ${s.name.take(8)}")
                prevEnd = maxOf(prevEnd, s.end)
            }
            // 兜底锚点：落在大段上课时间内则跳过
            fun insideClass(at: Long) = slots.any { at >= it.start && at <= it.end }
            for ((t, label) in listOf(
                ts(12, 30) to "午间",
                ts(15, 30) to "下午",
                ts(17, 45) to "傍晚",
                ts(20, 30) to "晚间"
            )) {
                if (!insideClass(t)) raw.add(t to label)
            }
        } else {
            raw.add(ts(9, 0) to "无课日上午")
            raw.add(ts(13, 0) to "无课日午间")
            raw.add(ts(17, 30) to "无课日傍晚")
            raw.add(ts(21, 0) to "无课日晚间")
        }

        val out = ArrayList<Point>()
        for ((at, label) in raw.sortedBy { it.first }) {
            val c = Calendar.getInstance().apply { timeInMillis = at }
            val min = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
            if (min < QUIET_END_MIN || min >= QUIET_START_MIN) continue   // 夜间静默
            if (out.isNotEmpty() && at - out.last().at < MIN_GAP_MS) continue
            out.add(Point(at, label))
        }
        return out
    }

    /** 当天剩余唤醒点（设置页预览用） */
    fun restOfToday(ctx: Context, now: Long = System.currentTimeMillis()): List<Point> {
        val courses = parseCourses(Store.fullJson)
        if (courses.isEmpty()) return emptyList()
        val periods = Store.loadPeriods()
        val day = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        return planForDay(day, resolveWeek(), courses, periods).filter { it.at > now + 30_000L }
    }

    fun formatShort(at: Long, now: Long = System.currentTimeMillis()): String {
        val hm = SimpleDateFormat("HH:mm", Locale.US).format(Date(at))
        val diff = dayDiff(now, at)
        return when (diff) {
            0L -> "今天 $hm"
            1L -> "明天 $hm"
            else -> SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(at))
        }
    }

    private fun dayDiff(from: Long, to: Long): Long {
        fun midnight(ms: Long): Long = Calendar.getInstance().apply {
            timeInMillis = ms
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        return Math.round((midnight(to) - midnight(from)) / 86_400_000.0)
    }
}
