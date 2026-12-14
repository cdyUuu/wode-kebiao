package com.kb.local

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

object Notify {
    const val CHANNEL = "kb_class"
    const val MSG_CHANNEL = "kb_msg"

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val ch = NotificationChannel(CHANNEL, "上课提醒", NotificationManager.IMPORTANCE_HIGH)
            ch.description = "课程开始前提醒、课表更新与登录失效通知"
            ch.enableVibration(true)
            nm?.createNotificationChannel(ch)
            val mch = NotificationChannel(MSG_CHANNEL, "教务消息", NotificationManager.IMPORTANCE_HIGH)
            mch.description = "教务系统新消息（调课、补课提醒等）"
            mch.enableVibration(true)
            nm?.createNotificationChannel(mch)
        }
    }

    fun canNotify(ctx: Context): Boolean {
        return try { NotificationManagerCompat.from(ctx).areNotificationsEnabled() } catch (_: Exception) { false }
    }

    fun show(ctx: Context, title: String, text: String, id: Int = (System.currentTimeMillis() % 100000).toInt()) {
        ensureChannel(ctx)
        try {
            val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            var pi: PendingIntent? = null
            if (open != null) {
                open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                val flag = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
                pi = PendingIntent.getActivity(ctx, id, open, flag)
            }
            val b = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setAutoCancel(true)
            if (pi != null) b.setContentIntent(pi)
            NotificationManagerCompat.from(ctx).notify(id, b.build())
        } catch (e: SecurityException) {
            Logs.log(ctx, "WARN", "notify", "发送失败(无通知权限): ${e.message}")
        } catch (e: Exception) {
            Logs.log(ctx, "ERR", "notify", "发送异常: ${e.message}")
        }
    }

    /** 教务新消息通知：点击直接打开应用的消息列表 */
    fun showMessage(ctx: Context, title: String, text: String) {
        ensureChannel(ctx)
        try {
            val intent = Intent(ctx, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("open_messages", true)
            }
            val flag = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
            val pi = PendingIntent.getActivity(ctx, 92001, intent, flag)
            val b = NotificationCompat.Builder(ctx, MSG_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("📩 $title")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setContentIntent(pi)
            NotificationManagerCompat.from(ctx).notify(92001, b.build())
        } catch (e: SecurityException) {
            Logs.log(ctx, "WARN", "notify", "消息通知失败(无权限): ${e.message}")
        } catch (e: Exception) {
            Logs.log(ctx, "ERR", "notify", "消息通知异常: ${e.message}")
        }
    }

    /** 发送测试通知，返回是否成功（不含权限检查则返回 false + 原因） */
    fun test(ctx: Context): Pair<Boolean, String> {
        if (!canNotify(ctx)) return false to "通知权限未开启"
        ensureChannel(ctx)
        show(ctx, "🔔 通知测试", "如果你看到这条，说明通知链路正常", 90909)
        return true to ""
    }
}
