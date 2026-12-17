package com.kb.local

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat

/**
 * 前台常驻服务：保持进程活跃，避免国产 ROM（vivo / 小米 / OPPO / 华为）冻结后台后
 * 把闹钟广播积压到「打开应用」才投递——这正是"到点不提醒、一打开 APP 就提醒"的根因。
 *
 * 前台服务进程优先级高、不会被系统冻结，闹钟到点能即时投递给 Receiver 发出通知；
 * 常驻通知让用户随时看到"提醒守护中"，点击可进入应用，可在设置里关闭。
 */
class ReminderService : Service() {
    companion object {
        const val CHANNEL = "kb_guard"
        const val NOTIF_ID = 91010
        private const val PREF_NAME = "kb_guard_pref"
        private const val PREF_KEY = "on"

        fun isOn(ctx: Context): Boolean =
            ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getBoolean(PREF_KEY, true)

        fun setOn(ctx: Context, on: Boolean) {
            ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().putBoolean(PREF_KEY, on).apply()
            if (on) start(ctx) else stop(ctx)
        }

        fun start(ctx: Context) {
            if (!isOn(ctx)) return
            try {
                val i = Intent(ctx, ReminderService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
                else ctx.startService(i)
            } catch (e: Exception) {
                Logs.log(ctx, "WARN", "guard", "启动提醒守护服务失败: ${e.message}")
            }
        }

        fun stop(ctx: Context) {
            try { ctx.stopService(Intent(ctx, ReminderService::class.java)) } catch (_: Exception) {}
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startForeground(NOTIF_ID, buildNotification())
        // 服务启动（含被系统重建）时补登记闹钟，保证链路不中断
        try { AlarmScheduler.restoreReminders(this) } catch (_: Exception) {}
        // 立即扫描一次 + 每 10 秒轮询：不依赖系统闹钟广播，把到点未发的提醒补发出去
        pollHandler.post(pollTick)
        Logs.log(this, "INFO", "guard", "提醒守护服务已启动（前台常驻 + 10 秒轮询补发）")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
        try { nm?.notify(NOTIF_ID, buildNotification()) } catch (_: Exception) {}
        // 应用回到前台会再次 onStartCommand，立即补扫一次到点提醒
        try { ReminderDispatcher.pollCatchUp(this) } catch (_: Exception) {}
        // 被系统杀掉后自动重建（START_STICKY）
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        pollHandler.removeCallbacks(pollTick)
        Logs.log(this, "WARN", "guard", "提醒守护服务被停止（闹钟可能恢复为后台受限状态）")
        super.onDestroy()
    }

    private val pollHandler = Handler(Looper.getMainLooper())
    private val pollTick = object : Runnable {
        override fun run() {
            try { ReminderDispatcher.pollCatchUp(this@ReminderService) } catch (_: Exception) {}
            pollHandler.postDelayed(this, 10_000L)
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL) == null) {
                val ch = NotificationChannel(CHANNEL, "提醒守护", NotificationManager.IMPORTANCE_LOW)
                ch.description = "保持课表提醒准时，常驻不打扰"
                ch.setSound(null, null)
                ch.enableVibration(false)
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val pi = open?.let { PendingIntent.getActivity(this, 91110, it, flags) }
        val sub = try {
            val ts = Store.nextAlarmTs
            if (ts > System.currentTimeMillis()) "下次提醒 ${WakePlan.formatShort(ts)}" else "守护中 · 到点准时提醒"
        } catch (_: Exception) { "守护中 · 到点准时提醒" }
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_kb)
            .setContentTitle("课表提醒守护中")
            .setContentText(sub)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
        if (pi != null) b.setContentIntent(pi)
        return b.build()
    }
}
