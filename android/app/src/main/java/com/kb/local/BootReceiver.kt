package com.kb.local

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED
        ) {
            WidgetProvider.updateAll(context)
            // 前台守护服务：保持进程活跃，避免 ROM 冻结后台导致闹钟被延迟到打开应用才投递
            ReminderService.start(context)
            AlarmScheduler.restoreReminders(context)
            AlarmScheduler.restoreBackground(context)
            AlarmScheduler.restoreMessageCheck(context)
            Logs.log(context, "INFO", "boot", "开机/升级/时间变更恢复完成：$action")
        }
    }
}
