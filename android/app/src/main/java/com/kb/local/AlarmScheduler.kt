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
    private const val ID_MAX = 400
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

    fun scheduleReminders(ctx: Context, items: JSONArray?, notifyMinutes: Int) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        Notify.ensureChannel(ctx)
        for (i in 0 until ID_MAX) am.cancel(reminderPi(ctx, ID_BASE + i, null))
        Store.remindersJson = items?.toString() ?: "[]"
        if (notifyMinutes <= 0 || items == null) return
        var n = 0
        val now = System.currentTimeMillis()
        for (i in 0 until items.length()) {
            if (n >= ID_MAX) break
            val o = items.optJSONObject(i) ?: continue
            val ts = o.optLong("ts")
            if (ts <= now) continue
            val data = Intent().apply {
                putExtra("title", o.optString("title", "上课提醒"))
                putExtra("location", o.optString("location", ""))
                putExtra("note", o.optString("note", ""))
            }
            setAlarm(am, ts, reminderPi(ctx, ID_BASE + n, data))
            n++
        }
    }

    fun restoreReminders(ctx: Context) {
        try {
            val items = JSONArray(Store.remindersJson ?: "[]")
            val notify = Store.loadCfg().notify
            scheduleReminders(ctx, items, notify)
        } catch (_: Exception) {}
    }

    fun scheduleBackground(ctx: Context, intervalMin: Int) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(ctx, BackgroundRefreshReceiver::class.java)
        val p = PendingIntent.getBroadcast(ctx, BG_CODE, intent, piFlags())
        am.cancel(p)
        if (intervalMin <= 0) return
        val period = intervalMin * 60_000L
        val first = System.currentTimeMillis() + period
        try {
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP, first, period, p)
        } catch (e: Exception) {
            Logs.log(ctx, "ERR", "bg", "设置后台闹钟失败: ${e.message}")
        }
    }

    fun restoreBackground(ctx: Context) {
        scheduleBackground(ctx, Store.loadCfg().interval)
    }

    /** 每 10 分钟检查一次教务新消息（有账号时启用） */
    fun scheduleMessageCheck(ctx: Context, enabled: Boolean) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(ctx, MessageCheckReceiver::class.java)
        val p = PendingIntent.getBroadcast(ctx, MSG_CODE, intent, piFlags())
        am.cancel(p)
        if (!enabled) return
        val period = MessageCenter.POLL_MINUTES * 60_000L
        val first = System.currentTimeMillis() + period
        try {
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP, first, period, p)
            Logs.log(ctx, "INFO", "msg", "已调度消息定时检查：每 ${MessageCenter.POLL_MINUTES} 分钟")
        } catch (e: Exception) {
            Logs.log(ctx, "ERR", "msg", "调度消息检查失败: ${e.message}")
        }
    }

    fun restoreMessageCheck(ctx: Context) {
        val cfg = Store.loadCfg()
        scheduleMessageCheck(ctx, cfg.authed && cfg.loggedIn && cfg.cookie.isNotBlank())
    }

    private fun setAlarm(am: AlarmManager, ts: Long, p: PendingIntent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ts, p)
                else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ts, p)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ts, p)
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ts, p)
        }
    }
}
