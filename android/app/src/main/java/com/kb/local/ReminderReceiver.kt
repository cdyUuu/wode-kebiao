package com.kb.local

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import org.json.JSONObject

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // 持有一段唤醒锁：即使设备处于 Doze / 后台，也保证有 CPU 时间把通知真正发出去
        var wl: PowerManager.WakeLock? = null
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            wl = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kb:reminder")?.apply {
                setReferenceCounted(false)
                @Suppress("WakelockTimeout")
                acquire(20_000L)
            }
        } catch (_: Exception) {}

        try {
            val test = intent.getBooleanExtra("test", false)
            val testTs = intent.getLongExtra("ts", 0L)
            if (test) {
                // 系统闹钟已触发测试，清空待触发标记，避免前台轮询再补发一次
                Store.pendingTest = ""
                Logs.log(context, "INFO", "alarm", "测试闹钟已触发（系统闹钟 → ReminderReceiver 链路正常）")
            }
            val o = JSONObject().apply {
                if (test) put("dedupKey", "test|$testTs")
                put("kind", intent.getStringExtra("kind") ?: "before")
                put("title", intent.getStringExtra("title") ?: "")
                put("location", intent.getStringExtra("location") ?: "")
                put("teacher", intent.getStringExtra("teacher") ?: "")
                put("jc", intent.getStringExtra("jc") ?: "")
                put("time", intent.getStringExtra("time") ?: "")
                put("start", intent.getLongExtra("start", 0L))
                put("end", intent.getLongExtra("end", 0L))
                put("minutes", intent.getIntExtra("minutes", 0))
                put("ts", intent.getLongExtra("ts", 0L))
                put("nid", intent.getIntExtra("nid", (System.currentTimeMillis() % 100000).toInt()))
                put("test", test)
                put("nextTitle", intent.getStringExtra("nextTitle") ?: "")
                put("nextLocation", intent.getStringExtra("nextLocation") ?: "")
                put("nextTeacher", intent.getStringExtra("nextTeacher") ?: "")
                put("nextJc", intent.getStringExtra("nextJc") ?: "")
                put("nextTime", intent.getStringExtra("nextTime") ?: "")
                put("nextDay", intent.getStringExtra("nextDay") ?: "")
            }
            ReminderDispatcher.fire(context, o, force = test)
        } finally {
            try { wl?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        }
        // 触发后补登记后续提醒（若前台轮询/系统闹钟任一通道触发，这里都会续上链条）
        try { AlarmScheduler.refillReminders(context) } catch (e: Exception) {
            Logs.log(context, "ERR", "alarm", "补登记后续提醒失败: ${e.message}")
        }
    }
}
