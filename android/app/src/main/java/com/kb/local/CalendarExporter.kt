package com.kb.local

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.CalendarContract
import java.util.TimeZone

data class ImportOutcome(
    val count: Int,
    val calendarName: String,
    val error: String? = null
)

object CalendarExporter {

    data class CalInfo(val id: Long, val name: String, val account: String, val primary: Boolean, val accountType: String = "")

    /** 可写入的系统日历列表：过滤生日/纪念日/倒数日等不适合放课表的日历，默认把本地日历排第一 */
    fun writableCalendars(ctx: Context): List<CalInfo> {
        val out = ArrayList<CalInfo>()
        try {
            val cr = ctx.contentResolver
            val proj = arrayOf(
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.IS_PRIMARY,
                CalendarContract.Calendars.ACCOUNT_TYPE
            )
            val sel = CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL + ">=? AND " +
                    CalendarContract.Calendars.VISIBLE + "=1"
            val args = arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString())
            cr.query(CalendarContract.Calendars.CONTENT_URI, proj, sel, args, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val name = c.getString(1)?.takeIf { it.isNotBlank() } ?: "系统日历"
                    val acct = c.getString(2) ?: ""
                    val primary = try { c.getInt(3) == 1 } catch (_: Exception) { false }
                    val type = c.getString(4) ?: ""
                    val lower = name.lowercase()
                    // 生日/纪念日/倒数日/智能助手等日历不能拿来放课表
                    val blocked = listOf(
                        "birthday", "anniversary", "days matter", "assistant",
                        "countdown", "holiday", "生日", "纪念日", "倒数", "节假日"
                    ).any { lower.contains(it) }
                    if (blocked) continue
                    out.add(CalInfo(id, name, acct, primary, type))
                }
            }
        } catch (_: Exception) {}
        fun rank(c: CalInfo): Int {
            val n = c.name.lowercase()
            return when {
                n.contains("local") || n.contains("本地") || c.accountType.equals(CalendarContract.ACCOUNT_TYPE_LOCAL, true) -> 0
                c.name == "我的课表" -> 0
                c.primary -> 1
                else -> 2
            }
        }
        out.sortWith(compareBy<CalInfo> { rank(it) }.thenBy { it.name })
        return out
    }

    /**
     * 把事件写入系统日历。
     * @param calendarId 目标系统日历 id；<=0 时自动选择主日历/第一个可写日历，没有则创建本地日历
     * @param deleteRanges 所选周次的日期范围（毫秒），只清除本应用此前写入这些范围内的旧事件
     */
    fun import(
        ctx: Context,
        events: List<EventInfo>,
        deleteRanges: List<Pair<Long, Long>> = emptyList(),
        calendarId: Long = -1L
    ): ImportOutcome {
        if (events.isEmpty()) return ImportOutcome(0, "", "没有可写入的课程")
        val cr: ContentResolver = ctx.contentResolver
        var targetId = calendarId
        var calName = ""
        var error: String? = null

        if (targetId <= 0) {
            val cals = writableCalendars(ctx)
            val pick = cals.firstOrNull()
            if (pick != null) {
                targetId = pick.id
                calName = pick.name
            }
        } else {
            calName = queryCalendarName(cr, targetId) ?: "系统日历"
        }

        if (targetId <= 0) {
            targetId = getOrCreateLocalCalendar(cr)
            if (targetId <= 0) return ImportOutcome(0, "", "未找到可写入的系统日历，且创建本地日历失败")
            calName = "我的课表"
        }

        // 去重：只删除本应用写入（DESCRIPTION 带 MYKB_ 标记）的事件，绝不动用户自己的日程
        try {
            val baseSel = CalendarContract.Events.CALENDAR_ID + "=? AND " +
                    CalendarContract.Events.DESCRIPTION + " LIKE ?"
            if (deleteRanges.isEmpty()) {
                cr.delete(CalendarContract.Events.CONTENT_URI, baseSel, arrayOf(targetId.toString(), "%MYKB_%"))
            } else {
                for ((from, to) in deleteRanges) {
                    // 先跨日历清理这些日期范围内本应用写的旧课表（包括之前误导入到生日/其它日历的），避免重复
                    try {
                        cr.delete(
                            CalendarContract.Events.CONTENT_URI,
                            CalendarContract.Events.DESCRIPTION + " LIKE ? AND " +
                                    CalendarContract.Events.DTSTART + ">=? AND " + CalendarContract.Events.DTSTART + "<=?",
                            arrayOf("%MYKB_%", from.toString(), to.toString())
                        )
                    } catch (_: Exception) {}
                    cr.delete(
                        CalendarContract.Events.CONTENT_URI,
                        baseSel + " AND " + CalendarContract.Events.DTSTART + ">=? AND " + CalendarContract.Events.DTSTART + "<=?",
                        arrayOf(targetId.toString(), "%MYKB_%", from.toString(), to.toString())
                    )
                }
            }
        } catch (e: Exception) {
            error = "清理旧日程失败：${e.message}"
        }

        val tz = TimeZone.getDefault().id
        var count = 0
        for (ev in events) {
            if (ev.startMs <= 0 || ev.endMs <= ev.startMs) continue
            val cv = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, targetId)
                put(CalendarContract.Events.TITLE, ev.title)
                put(CalendarContract.Events.EVENT_LOCATION, ev.location)
                put(CalendarContract.Events.DESCRIPTION, ev.notes)
                put(CalendarContract.Events.DTSTART, ev.startMs)
                put(CalendarContract.Events.DTEND, ev.endMs)
                put(CalendarContract.Events.EVENT_TIMEZONE, tz)
                put(CalendarContract.Events.ALL_DAY, 0)
                put(CalendarContract.Events.HAS_ALARM, 1)
            }
            try {
                val uri = cr.insert(CalendarContract.Events.CONTENT_URI, cv) ?: continue
                val eventId = uri.lastPathSegment?.toLongOrNull() ?: continue
                try {
                    val rem = ContentValues().apply {
                        put(CalendarContract.Reminders.EVENT_ID, eventId)
                        put(CalendarContract.Reminders.MINUTES, 10)
                        put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                    }
                    cr.insert(CalendarContract.Reminders.CONTENT_URI, rem)
                } catch (_: Exception) {}
                count++
            } catch (e: Exception) {
                error = "写入失败：${e.message}"
            }
        }

        // 写入后校验：确认目标日历里确实存在这些事件（避免“提示成功但实际没有”）
        if (count > 0) {
            val verified = verifyCount(cr, targetId, events)
            Logs.log(ctx, "INFO", "calendar", "写入「$calName」$count 条事件，日历内可查到 ${if (verified < 0) "校验查询失败" else "$verified 条"}" + (error?.let { "，错误：$it" } ?: ""))
            if (verified == 0) return ImportOutcome(0, calName, "写入后未在系统日历中查到，请检查系统日历权限/同步设置")
        } else {
            Logs.log(ctx, "ERR", "calendar", "导入失败：${error ?: "未知原因"}")
        }
        return ImportOutcome(count, calName, error)
    }

    /**
     * 可靠提醒专用：把未来 windowDays 天内的课程写成系统日历事件 + 提前 remindMinutes 分钟的系统提醒。
     * 由系统日历 App 到点触发通知，完全不依赖本 APP 进程，可穿透 vivo / 小米对后台进程的冻结。
     * 使用独立标记 MYKBR_ 与独立日历，不干扰用户手动导入的课表（MYKB_）。
     * @param remindMinutes 提前提醒分钟；<=0 时只写事件、不写提醒
     */
    fun syncReminderEvents(
        ctx: Context,
        events: List<EventInfo>,
        remindMinutes: Int,
        windowDays: Int = 21
    ): ImportOutcome {
        val cr: ContentResolver = ctx.contentResolver
        val now = System.currentTimeMillis()
        val until = now + windowDays * 24 * 3600_000L
        val future = events.filter { it.endMs > now && it.startMs <= until && it.startMs > 0 }
        if (future.isEmpty()) {
            // 没有未来课程时，仍要清理此前写入的旧提醒事件，避免残留
            try {
                cr.delete(
                    CalendarContract.Events.CONTENT_URI,
                    CalendarContract.Events.DESCRIPTION + " LIKE ?",
                    arrayOf("%MYKBR_%")
                )
            } catch (_: Exception) {}
            return ImportOutcome(0, "", "未来 ${windowDays} 天没有可提醒的课程")
        }

        var targetId = getOrCreateReminderCalendar(cr)
        if (targetId <= 0L) return ImportOutcome(0, "", "无法创建提醒日历，请检查系统日历权限")

        // 只清理本方法写入（DESCRIPTION 含 MYKBR_）的事件，绝不动用户自己的日程
        try {
            cr.delete(
                CalendarContract.Events.CONTENT_URI,
                CalendarContract.Events.DESCRIPTION + " LIKE ?",
                arrayOf("%MYKBR_%")
            )
        } catch (_: Exception) {}

        val tz = TimeZone.getDefault().id
        var count = 0
        var error: String? = null
        for (ev in future) {
            val cv = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, targetId)
                put(CalendarContract.Events.TITLE, "上课提醒 · ${ev.title}")
                put(CalendarContract.Events.EVENT_LOCATION, ev.location)
                val where = listOfNotNull(ev.timeText.takeIf { it.isNotBlank() }, ev.location.takeIf { it.isNotBlank() }).joinToString(" ")
                put(CalendarContract.Events.DESCRIPTION, "MYKBR_|${ev.teacher}|${ev.jc}|$where")
                put(CalendarContract.Events.DTSTART, ev.startMs)
                put(CalendarContract.Events.DTEND, ev.endMs)
                put(CalendarContract.Events.EVENT_TIMEZONE, tz)
                put(CalendarContract.Events.ALL_DAY, 0)
                put(CalendarContract.Events.HAS_ALARM, if (remindMinutes > 0) 1 else 0)
            }
            try {
                val uri = cr.insert(CalendarContract.Events.CONTENT_URI, cv) ?: continue
                val eventId = uri.lastPathSegment?.toLongOrNull() ?: continue
                if (remindMinutes > 0) {
                    try {
                        val rem = ContentValues().apply {
                            put(CalendarContract.Reminders.EVENT_ID, eventId)
                            put(CalendarContract.Reminders.MINUTES, remindMinutes)
                            put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                        }
                        cr.insert(CalendarContract.Reminders.CONTENT_URI, rem)
                    } catch (_: Exception) { error = "提醒写入失败，请检查系统日历权限" }
                }
                count++
            } catch (e: Exception) {
                error = "写入失败：${e.message}"
            }
        }
        Logs.log(ctx, "INFO", "calendar", "系统日历可靠提醒：写入未来 ${windowDays} 天 $count 条（提前 ${remindMinutes} 分钟）" + (error?.let { "，错误：$it" } ?: ""))
        return ImportOutcome(count, "系统日历提醒", error)
    }

    /** 返回 -1 表示查询本身失败（不据此判定写入失败） */
    private fun verifyCount(cr: ContentResolver, calId: Long, events: List<EventInfo>): Int {
        return try {
            val min = events.minOf { it.startMs }
            val max = events.maxOf { it.endMs }
            val sel = CalendarContract.Events.CALENDAR_ID + "=? AND " +
                    CalendarContract.Events.DTSTART + ">=? AND " + CalendarContract.Events.DTSTART + "<=?"
            cr.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(CalendarContract.Events._ID),
                sel,
                arrayOf(calId.toString(), min.toString(), max.toString()),
                null
            )?.use { it.count } ?: -1
        } catch (_: Exception) { -1 }
    }

    private fun queryCalendarName(cr: ContentResolver, id: Long): String? {
        return try {
            cr.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME),
                CalendarContract.Calendars._ID + "=?",
                arrayOf(id.toString()),
                null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Exception) { null }
    }

    /** 系统里没有任何可写日历时，才创建一个标准的本地日历（ACCOUNT_TYPE_LOCAL，系统日历可见） */
    private fun getOrCreateLocalCalendar(cr: ContentResolver): Long {
        val name = "我的课表"
        try {
            val sel = CalendarContract.Calendars.NAME + "=? AND " + CalendarContract.Calendars.ACCOUNT_TYPE + "=?"
            cr.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID),
                sel,
                arrayOf(name, CalendarContract.ACCOUNT_TYPE_LOCAL),
                null
            )?.use { c -> if (c.moveToFirst()) return c.getLong(0) }
        } catch (_: Exception) {
            return -1L
        }
        return try {
            val v = ContentValues().apply {
                put(CalendarContract.Calendars.NAME, name)
                put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, name)
                put(CalendarContract.Calendars.ACCOUNT_NAME, name)
                put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
                put(CalendarContract.Calendars.OWNER_ACCOUNT, name)
                put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
                put(CalendarContract.Calendars.VISIBLE, 1)
                put(CalendarContract.Calendars.SYNC_EVENTS, 1)
                put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF3B6EF5.toInt())
                put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, TimeZone.getDefault().id)
            }
            val uri = cr.insert(
                asSyncAdapter(CalendarContract.Calendars.CONTENT_URI, name, CalendarContract.ACCOUNT_TYPE_LOCAL), v
            )
            uri?.lastPathSegment?.toLongOrNull() ?: -1L
        } catch (_: Exception) { -1L }
    }

    /** 可靠提醒专用日历（与用户手动导入课表的本地日历分离） */
    private fun getOrCreateReminderCalendar(cr: ContentResolver): Long {
        val name = "课表提醒"
        try {
            val sel = CalendarContract.Calendars.NAME + "=? AND " + CalendarContract.Calendars.ACCOUNT_TYPE + "=?"
            cr.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID),
                sel,
                arrayOf(name, CalendarContract.ACCOUNT_TYPE_LOCAL),
                null
            )?.use { c -> if (c.moveToFirst()) return c.getLong(0) }
        } catch (_: Exception) {}
        return try {
            val v = ContentValues().apply {
                put(CalendarContract.Calendars.NAME, name)
                put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, name)
                put(CalendarContract.Calendars.ACCOUNT_NAME, name)
                put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
                put(CalendarContract.Calendars.OWNER_ACCOUNT, name)
                put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
                put(CalendarContract.Calendars.VISIBLE, 1)
                put(CalendarContract.Calendars.SYNC_EVENTS, 1)
                put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF2F53D6.toInt())
                put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, TimeZone.getDefault().id)
            }
            val uri = cr.insert(
                asSyncAdapter(CalendarContract.Calendars.CONTENT_URI, name, CalendarContract.ACCOUNT_TYPE_LOCAL), v
            )
            uri?.lastPathSegment?.toLongOrNull() ?: -1L
        } catch (_: Exception) { -1L }
    }

    private fun asSyncAdapter(uri: Uri, account: String, type: String): Uri =
        uri.buildUpon()
            .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, account)
            .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, type)
            .build()
}
