package com.kb.local

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.concurrent.Executors

/** 每 10 分钟检查教务新消息，有新消息发通知 */
class MessageCheckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ctx = context.applicationContext
        val pending = goAsync()
        Executors.newSingleThreadExecutor().execute {
            try {
                MessageCenter.checkInBackground(ctx)
            } catch (e: Exception) {
                Logs.log(ctx, "ERR", "msg", "后台消息检查异常: ${e.message}")
            } finally {
                pending.finish()
            }
        }
    }
}
