package com.kb.local

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Notify.ensureChannel(context)
        val title = intent.getStringExtra("title")?.takeIf { it.isNotBlank() } ?: "上课提醒"
        val location = intent.getStringExtra("location") ?: ""
        val note = intent.getStringExtra("note") ?: ""
        val text = buildString {
            append("即将上课")
            if (note.isNotBlank()) append(" · ").append(note)
            if (location.isNotBlank()) append("\n地点：").append(location)
        }
        Notify.show(context, "📚 $title", text, (System.currentTimeMillis() % 100000).toInt())
        Logs.log(context, "INFO", "reminder", "发送课前提醒: $title")
    }
}
