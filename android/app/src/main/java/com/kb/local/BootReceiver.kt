package com.kb.local

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            WidgetProvider.updateAll(context)
            AlarmScheduler.restoreReminders(context)
            AlarmScheduler.restoreBackground(context)
            AlarmScheduler.restoreMessageCheck(context)
            Logs.log(context, "INFO", "boot", "开机/升级恢复完成")
        }
    }
}
