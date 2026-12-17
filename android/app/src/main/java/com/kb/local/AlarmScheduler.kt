package com.kb.local

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

object AlarmScheduler {
    private const val ID_BASE = 10000
    private const val LEGACY_MAX = Events.MAX_REMINDERS
    /** 只登记最近的几条提醒，触发后由 ReminderReceiver 自动补下一条，避免厂商限制单应用闹钟数量 */
    private const val SCHEDULE_AHEAD = 8
    private const val TEST_CODE = 9997
    private const val BG_CODE = 9999
    private const val MSG_CODE = 9998

    private fun piFlags(): Int =
        PendingIntent.FLAG_UPDATE_CURRENT or
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)

    private fun reminderPi(ctx: Context, code: Int, data: Intent?): PendingIntent {
        val i = Intent(ctx, ReminderReceiver::class.java)
        if (data != null) i.putExtras(data)
        return PendingIntent.getBroadcast(ctx, code, i, piFlags())
    }

    private fun cancelRange(ctx: Context, am: AlarmManager, from: Int, to: Int) {
        for (i in from until to) am.cancel(reminderPi(ctx, ID_BASE + i, null))
    }

    /**
     * 保存完整提醒列表，并只向系统登记最近的 SCHEDULE_AHEAD 条未来提醒。
     * 每条提醒触发后 ReminderReceiver 会调用 refillReminders() 自动续下一条。
     */
    fun scheduleReminders(ctx: Context, items: JSONArray?, enabled: Boolean) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        Notify.ensureChannel(ctx)
        cancelRange(ctx, am, 0, SCHEDULE_AHEAD + 2)
        if (!Store.legacyAlarmsCleared) {
            // 升级后清理旧版本一次性登记的最多 480 个闹钟，避免重复提醒与占用系统配额
            cancelRange(ctx, am, SCHEDULE_AHEAD + 2, LEGACY_MAX)
            Store.legacyAlarmsCleared = true
            Logs.log(ctx, "INFO", "alarm", "已清理旧版本批量登记的提醒闹钟")
        }
        Store.remindersJson = items?.toString() ?: "[]"
        if (!enabled || items == null) {
            Store.reminderAlarmCount = 0
            Store.nextAlarmTs = 0L
            Logs.log(ctx, "INFO", "alarm", "提醒已关闭或暂无课表，未登记闹钟")
            return
        }
        scheduleAhead(ctx, am)
    }

    /** 提醒触发后补登记下一条/下几条；定期后台唤醒时也会调用，防止链路中断 */
    fun refillReminders(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        cancelRange(ctx, am, 0, SCHEDULE_AHEAD + 2)
        val cfg = Store.loadCfg()
        if (cfg.notify > 0 || cfg.endNotify) {
            scheduleAhead(ctx, am)
        } else {
            Store.reminderAlarmCount = 0
            Store.nextAlarmTs = 0L
        }
    }

    private fun scheduleAhead(ctx: Context, am: AlarmManager) {
        val items = try { JSONArray(Store.remindersJson ?: "[]") } catch (_: Exception) { JSONArray() }
        val now = System.currentTimeMillis()
        var n = 0
        var nextTs = 0L
        var failed = 0
        for (i in 0 until items.length()) {
            if (n >= SCHEDULE_AHEAD) break
            val o = items.optJSONObject(i) ?: continue
            val ts = o.optLong("ts")
            if (ts <= now) continue
            val data = buildExtras(o, 20000 + n, false)
            val p = reminderPi(ctx, ID_BASE + n, data)
            if (setAlarmSafe(ctx, am, ts, p)) {
                if (nextTs == 0L) nextTs = ts
                n++
            } else {
                failed++
                Logs.log(ctx, "ERR", "alarm", "登记提醒闹钟失败：${o.optString("title", "课程")} @ ${WakePlan.formatShort(ts, now)}")
            }
        }
        Store.reminderAlarmCount = n
        Store.nextAlarmTs = nextTs
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !canExact(am)) "AlarmClock 兜底" else "精确闹钟"
        if (n > 0) {
            Logs.log(ctx, "INFO", "alarm", "已登记提醒闹钟 $n 条（$mode），最近一次：${WakePlan.formatShort(nextTs, now)}")
        } else {
            Logs.log(ctx, "WARN", "alarm", "没有可登记的未来提醒（共 ${items.length()} 条，失败 $failed）")
        }
    }

    private fun buildExtras(o: JSONObject, nid: Int, test: Boolean): Intent = Intent().apply {
        putExtra("ts", o.optLong("ts", 0L))
        putExtra("kind", o.optString("kind", "before"))
        putExtra("title", o.optString("title", "上课提醒"))
        putExtra("location", o.optString("location", ""))
        putExtra("teacher", o.optString("teacher", ""))
        putExtra("jc", o.optString("jc", ""))
        putExtra("time", o.optString("time", ""))
        putExtra("start", o.optLong("start", 0L))
        putExtra("end", o.optLong("end", 0L))
        putExtra("minutes", o.optInt("minutes", 0))
        putExtra("nextTitle", o.optString("nextTitle", ""))
        putExtra("nextLocation", o.optString("nextLocation", ""))
        putExtra("nextTeacher", o.optString("nextTeacher", ""))
        putExtra("nextJc", o.optString("nextJc", ""))
        putExtra("nextTime", o.optString("nextTime", ""))
        putExtra("nextDay", o.optString("nextDay", ""))
        putExtra("nextStart", o.optLong("nextStart", 0L))
        putExtra("nid", nid)
        putExtra("test", test)
    }

    /** 登记一个 60 秒后触发的真实闹钟（内容取当前课表的下一条提醒），用于验证「系统闹钟→接收器→通知」整条链路 */
    fun scheduleTestAlarm(ctx: Context, item: JSONObject, delayMs: Long = 60_000L): Long {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return 0L
        Notify.ensureChannel(ctx)
        try { am.cancel(reminderPi(ctx, TEST_CODE, null)) } catch (_: Exception) {}
        val ts = System.currentTimeMillis() + delayMs
        val p = reminderPi(ctx, TEST_CODE, buildExtras(item, Notify.TEST_ID, true))
        // 记录待触发测试闹钟，让前台服务轮询也能兜底触发（不依赖被冻结的系统广播）
        val pending = JSONObject(item.toString()).apply {
            put("ts", ts)
            put("nid", Notify.TEST_ID)
            put("test", true)
            // 测试通知不带课表类型，用独立 key；带 ts 让 Receiver 与轮询去重一致
            put("kind", "test")
            put("dedupKey", "test|$ts")
        }
        Store.pendingTest = pending.toString()
        val ok = setAlarmSafe(ctx, am, ts, p)
        Logs.log(ctx, if (ok) "INFO" else "ERR", "alarm",
            if (ok) "已登记 ${delayMs / 1000} 秒后的测试闹钟：${item.optString("title", "提醒")} · ${WakePlan.formatShort(ts)}"
            else "测试闹钟登记失败")
        return if (ok) ts else 0L
    }

    fun restoreReminders(ctx: Context) {
        try {
            val items = JSONArray(Store.remindersJson ?: "[]")
            val cfg = Store.loadCfg()
            scheduleReminders(ctx, items, cfg.notify > 0 || cfg.endNotify)
        } catch (_: Exception) {}
    }

    /** 用本地缓存课表重新生成完整提醒列表并登记最近几条（后台唤醒/定期维护时调用，避免提醒列表耗尽） */
    fun rebuildFromStore(ctx: Context) {
        try {
            val cfg = Store.loadCfg()
            val courses = parseCourses(Store.fullJson)
            val zc = parseZc(Store.zcJson)
            if (courses.isEmpty() || zc.isEmpty()) return
            val events = Events.buildEvents(courses, zc, Store.loadPeriods(), "")
            val reminders = Events.buildReminders(events, if (cfg.notify > 0) cfg.notify else 0, cfg.endNotify)
            scheduleReminders(ctx, reminders, cfg.notify > 0 || cfg.endNotify)
        } catch (e: Exception) {
            Logs.log(ctx, "WARN", "alarm", "重建提醒列表失败: ${e.message}")
        }
    }

    /** 后台刷新：一次性闹钟，执行后由 Receiver 自行续期（比 repeating 在 Doze 下更可靠） */
    fun scheduleBackground(ctx: Context, intervalMin: Int) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(ctx, BackgroundRefreshReceiver::class.java)
        val p = PendingIntent.getBroadcast(ctx, BG_CODE, intent, piFlags())
        am.cancel(p)
        if (intervalMin <= 0) return
        val now = System.currentTimeMillis()
        val smart = if (Store.loadCfg().smartWake) WakePlan.next(ctx, now) else null
        val first = smart?.at ?: (now + intervalMin * 60_000L)
        val how = smart?.let { "按课表 · ${it.label}" } ?: "固定间隔 ${intervalMin} 分钟"
        try {
            setOneShot(am, first, p)
            Logs.log(ctx, "INFO", "bg", "下次后台刷新：${WakePlan.formatShort(first, now)}（$how）")
        } catch (e: Exception) {
            Logs.log(ctx, "ERR", "bg", "设置后台闹钟失败: ${e.message}")
        }
    }

    fun restoreBackground(ctx: Context) {
        scheduleBackground(ctx, Store.loadCfg().interval)
    }

    /** 教务消息检查（有账号时启用），按课表智能唤醒或固定 10 分钟；接收器执行后再次续期 */
    fun scheduleMessageCheck(ctx: Context, enabled: Boolean) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(ctx, MessageCheckReceiver::class.java)
        val p = PendingIntent.getBroadcast(ctx, MSG_CODE, intent, piFlags())
        am.cancel(p)
        if (!enabled) return
        val now = System.currentTimeMillis()
        val smart = if (Store.loadCfg().smartWake) WakePlan.next(ctx, now) else null
        val first = smart?.at ?: (now + MessageCenter.POLL_MINUTES * 60_000L)
        val how = smart?.let { "按课表 · ${it.label}" } ?: "固定 ${MessageCenter.POLL_MINUTES} 分钟"
        try {
            setOneShot(am, first, p)
            Logs.log(ctx, "INFO", "msg", "下次消息检查：${WakePlan.formatShort(first, now)}（$how）")
        } catch (e: Exception) {
            Logs.log(ctx, "ERR", "msg", "调度消息检查失败: ${e.message}")
        }
    }

    fun restoreMessageCheck(ctx: Context) {
        val cfg = Store.loadCfg()
        scheduleMessageCheck(ctx, cfg.authed && cfg.loggedIn && cfg.cookie.isNotBlank())
    }

    private fun canExact(am: AlarmManager): Boolean = try {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
    } catch (_: Exception) { false }

    /**
     * 提醒闹钟统一用 setAlarmClock：这是系统级"用户闹钟"，优先级最高、穿透 Doze 与国产 ROM 后台冻结，
     * 且不需要任何权限——正是解决"到点不响、打开 APP 才补发"的关键。
     * setExactAndAllowWhileIdle 在国产 ROM 上会被冻结到应用回前台，因此不再作为提醒的首选。
     */
    private fun setAlarmSafe(ctx: Context, am: AlarmManager, ts: Long, p: PendingIntent): Boolean {
        if (setAlarmClockSafe(ctx, am, ts, p)) return true
        // 极端兜底：AlarmClock 也失败时退回精确闹钟
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ts, p)
            } else {
                am.set(AlarmManager.RTC_WAKEUP, ts, p)
            }
            true
        } catch (_: Exception) { false }
    }

    private fun setAlarmClockSafe(ctx: Context, am: AlarmManager, ts: Long, p: PendingIntent): Boolean {
        return try {
            val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            val show = if (launch != null) {
                PendingIntent.getActivity(ctx, 91102, launch, piFlags())
            } else null
            val info = if (show != null) AlarmManager.AlarmClockInfo(ts, show) else AlarmManager.AlarmClockInfo(ts, null)
            am.setAlarmClock(info, p)
            true
        } catch (_: Exception) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ts, p)
                else am.set(AlarmManager.RTC_WAKEUP, ts, p)
                true
            } catch (_: Exception) { false }
        }
    }

    /** Doze 下也可触发的一次性闹钟：优先精确（已授权时），否则允许休眠唤醒的非精确闹钟 */
    private fun setOneShot(am: AlarmManager, ts: Long, p: PendingIntent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ts, p)
                    else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ts, p)
                } else {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ts, p)
                }
            } else {
                am.set(AlarmManager.RTC_WAKEUP, ts, p)
            }
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ts, p)
            else am.set(AlarmManager.RTC_WAKEUP, ts, p)
        }
    }
}
