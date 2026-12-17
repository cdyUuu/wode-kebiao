package com.kb.local

import android.content.Context
import org.json.JSONObject

/**
 * 提醒发送统一出口：系统闹钟（ReminderReceiver）与前台服务轮询（ReminderService）共用。
 * 用 Store.markReminderFired("kind|ts") 去重，保证同一条提醒只发一次；
 * 这样即使 ROM 冻结了闹钟广播、由前台轮询补发，也不会重复打扰。
 */
object ReminderDispatcher {
    /** 轮询补发窗口：到点后 5 分钟内仍未发的提醒补发一次，超过则放弃，避免翻旧账 */
    private const val CATCHUP_WINDOW_MS = 5 * 60_000L

    fun key(o: JSONObject): String =
        o.optString("dedupKey").ifBlank { o.optString("kind", "before") + "|" + o.optLong("ts", 0L).toString() }

    /**
     * 尝试发送一条提醒（带去重）。返回 true=本次发出，false=已发过被跳过。
     * 系统闹钟与前台轮询都走这里，用同一个 dedupKey 去重；测试闹钟用独立 key，
     * 保证两个通道谁先到谁发、只响一次。
     */
    fun fire(ctx: Context, o: JSONObject, force: Boolean = false): Boolean {
        val ts = o.optLong("ts", 0L)
        // 过期的提醒不再补发（超过窗口），避免把很久以前的课也弹出来
        if (!force && ts > 0L && System.currentTimeMillis() - ts > CATCHUP_WINDOW_MS) return false
        // force 也做去重（键盘 dedupKey），测试闹钟两个通道只响一次；纯静默测试用 force 且不同 key
        if (!Store.markReminderFired(key(o))) {
            Logs.log(ctx, "INFO", "reminder", "提醒已发过，跳过重复：${o.optString("title", "")} @ ${o.optLong("ts")}")
            return false
        }
        val kind = o.optString("kind", "before")
        val title = o.optString("title", "").ifBlank { if (kind == "after") "本堂课" else "上课提醒" }
        val location = o.optString("location", "")
        val teacher = o.optString("teacher", "")
        val jc = o.optString("jc", "")
        val time = o.optString("time", "")
        val nid = o.optInt("nid", (System.currentTimeMillis() % 100000).toInt())
        val test = o.optBoolean("test", false)
        val ok: Boolean
        if (kind == "after") {
            ok = Notify.showEndReminder(
                ctx, title, location, teacher, jc, time,
                o.optString("nextTitle", ""), o.optString("nextLocation", ""),
                o.optString("nextTeacher", ""), o.optString("nextJc", ""),
                o.optString("nextTime", ""), o.optString("nextDay", ""),
                o.optLong("end", ts), nid, test
            )
            Logs.log(ctx, if (ok) "INFO" else "WARN", "reminder",
                if (ok) "发送下课提醒: $title → 下节课 ${o.optString("nextTitle", "").ifBlank { "无" }}"
                else "下课提醒未发送(权限/渠道受阻): $title")
        } else {
            ok = Notify.showReminder(
                ctx, title, location, teacher, jc, time,
                o.optInt("minutes", 0), o.optLong("start", 0L), nid, test
            )
            Logs.log(ctx, if (ok) "INFO" else "WARN", "reminder",
                if (ok) "发送课前提醒: $title $jc $time $location" else "课前提醒未发送(权限/渠道受阻): $title $jc")
        }
        val stamp = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date())
        Store.lastReminderFire = "$stamp ${if (test) "【测试闹钟】" else ""}$title · ${if (ok) "已发送通知" else "通知发送失败"}"
        return ok
    }

    /**
     * 前台服务轮询：扫描本地课表重建最近窗口内的提醒，把「到点了但还没发」的补发出去。
     * 不依赖系统闹钟广播，因此不受 ROM 冻结影响。返回补发条数。
     */
    fun pollCatchUp(ctx: Context): Int {
        val now = System.currentTimeMillis()
        var sent = 0

        // 1) 测试闹钟兜底：到点后用 force 发一次（测试每次都要有反馈，不受去重限制）
        val pendingTestStr = Store.pendingTest
        if (pendingTestStr.isNotBlank()) {
            try {
                val t = JSONObject(pendingTestStr)
                val tts = t.optLong("ts", 0L)
                if (tts > 0L && now >= tts && now - tts < 5 * 60_000L) {
                    Store.pendingTest = "" // 先清空，避免重复
                    if (fire(ctx, t, force = true)) {
                        sent++
                        Logs.log(ctx, "INFO", "guard", "前台轮询补发了到点的测试闹钟")
                    }
                } else if (tts > 0L && now - tts >= 5 * 60_000L) {
                    Store.pendingTest = "" // 超时丢弃
                }
            } catch (_: Exception) { Store.pendingTest = "" }
        }

        val cfg = Store.loadCfg()
        if (cfg.notify <= 0 && !cfg.endNotify) return sent
        val courses = parseCourses(Store.fullJson)
        if (courses.isEmpty()) return sent
        val events = Events.buildEvents(courses, parseZc(Store.zcJson), Store.loadPeriods(), "")
        if (events.isEmpty()) return sent
        // 把 now 往前推 CATCHUP_WINDOW，buildReminders 才会生成这段"刚过点"的提醒
        val reminders = Events.buildReminders(
            events, if (cfg.notify > 0) cfg.notify else 0, cfg.endNotify,
            now - CATCHUP_WINDOW_MS
        )
        for (i in 0 until reminders.length()) {
            val o = reminders.optJSONObject(i) ?: continue
            val ts = o.optLong("ts", 0L)
            if (ts > now) continue              // 未来的交给系统闹钟
            if (now - ts > CATCHUP_WINDOW_MS) continue
            if (fire(ctx, o, force = false)) sent++
        }
        if (sent > 0) Logs.log(ctx, "INFO", "guard", "前台轮询补发了 $sent 条到点提醒")
        return sent
    }
}
